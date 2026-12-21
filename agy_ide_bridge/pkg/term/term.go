// Package term runs shells in pseudo terminals for the browser version of AntiGem (antigem-web): its Terminal panel.
// A session lives in the bridge, so it keeps running while the page reloads or closes; a page that comes back
// reattaches and gets the recent output again. Nothing else uses these routes (the app has its own terminal), so they
// change nothing for the phone or VS Code.
//
// Routes (behind the bridge's token, like every other route):
//
//	GET  /api/term/ws?id=<id>&cwd=<dir>&cols=<n>&rows=<n>  WebSocket: attaches to session <id>, or starts it
//	GET  /api/term/list                                     {"sessions":[...]}
//	POST /api/term/kill {"id":"..."}                        ends the shell and forgets the session
//
// On the socket: binary frames are the terminal's bytes (both ways). Text frames are JSON:
// page → bridge {"type":"resize","cols":n,"rows":n} | {"type":"kill"};
// bridge → page {"type":"ready",...} once (then the recent output as one binary frame when it reattached),
// {"type":"exit","code":n} when the shell ends.
package term

import (
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net/http"
	"net/url"
	"os"
	"path/filepath"
	"regexp"
	"sort"
	"strconv"
	"strings"
	"sync"
	"time"

	"github.com/gorilla/websocket"
)

const (
	// output kept for a page that reattaches
	scrollbackMax = 512 << 10
	// a page that does not read for this long is dropped (its terminal then reconnects)
	writeWait = 10 * time.Second
	// an ended session nobody looks at is forgotten after this
	exitedKeep  = 10 * time.Minute
	maxSessions = 64
)

var idRe = regexp.MustCompile(`^[A-Za-z0-9_-]{1,64}$`)

// proc is a shell in a pseudo terminal (pty_unix.go, pty_windows.go).
type proc interface {
	io.ReadWriter
	Resize(cols, rows int) error
	// Wait returns the exit code once the shell has ended.
	Wait() int
	// Kill ends the shell (and what it started); Close frees the terminal.
	Kill()
	Close() error
	Pid() int
}

type client struct {
	conn *websocket.Conn
	out  chan frame
	done chan struct{}
	once sync.Once
}

type frame struct {
	binary bool
	data   []byte
}

func (c *client) close() {
	c.once.Do(func() {
		close(c.done)
		_ = c.conn.Close()
	})
}

// send queues a frame, waiting while the page is slow (the shell then waits too, like a real terminal); a page that
// does not read at all is dropped.
func (c *client) send(f frame) {
	// fast path: no timer allocation when the queue has room
	select {
	case c.out <- f:
		return
	case <-c.done:
		return
	default:
	}
	t := time.NewTimer(writeWait)
	defer t.Stop()
	select {
	case c.out <- f:
	case <-c.done:
	case <-t.C:
		c.close()
	}
}

// queueLocked is send for a caller that holds the session lock: it must never wait on a full
// channel forever, because a writeLoop that already died would then wedge the whole session.
func (c *client) queueLocked(f frame) bool {
	select {
	case c.out <- f:
		return true
	case <-c.done:
		return false
	default:
	}
	t := time.NewTimer(writeWait)
	defer t.Stop()
	select {
	case c.out <- f:
		return true
	case <-c.done:
		return false
	case <-t.C:
		c.close()
		return false
	}
}

// Session is one shell.
type Session struct {
	ID      string
	Cwd     string
	Shell   string
	Created time.Time

	p proc

	mu       sync.Mutex
	scroll   scrollback
	clients  map[*client]struct{}
	exited   bool
	exitCode int
	exitedAt time.Time
}

// scrollback keeps the last scrollbackMax bytes of output in a ring: once full, new bytes overwrite
// the oldest ones instead of copying the kept part into a new slice on every chunk.
type scrollback struct {
	buf     []byte
	head    int // next write position; the oldest byte once buf is full
	wrapped bool
}

// append adds p, dropping the oldest bytes once the buffer is full.
func (r *scrollback) append(p []byte) {
	if len(r.buf) < scrollbackMax {
		room := scrollbackMax - len(r.buf)
		if len(p) <= room {
			r.buf = append(r.buf, p...)
			return
		}
		r.buf = append(r.buf, p[:room]...)
		p = p[room:]
	}
	for len(p) > 0 {
		n := copy(r.buf[r.head:], p)
		r.head = (r.head + n) % len(r.buf)
		p = p[n:]
		r.wrapped = true
	}
}

func (r *scrollback) len() int { return len(r.buf) }

// bytes returns the kept output, oldest first.
func (r *scrollback) bytes() []byte {
	var out []byte
	if r.head == 0 {
		out = r.buf
	} else {
		out = make([]byte, 0, len(r.buf))
		out = append(out, r.buf[r.head:]...)
		out = append(out, r.buf[:r.head]...)
	}
	if !r.wrapped {
		return out
	}
	// start the kept part at a line start (a cut inside an escape sequence prints garbage on replay)
	limit := len(out)
	if limit > 4096 {
		limit = 4096
	}
	for i := 0; i < limit; i++ {
		if out[i] == '\n' {
			return out[i+1:]
		}
	}
	return out
}

func (s *Session) info() map[string]any {
	s.mu.Lock()
	defer s.mu.Unlock()
	return map[string]any{
		"id":       s.ID,
		"cwd":      s.Cwd,
		"shell":    s.Shell,
		"pid":      s.p.Pid(),
		"created":  s.Created.UnixMilli(),
		"exited":   s.exited,
		"exitCode": s.exitCode,
		"clients":  len(s.clients),
	}
}

func (s *Session) readLoop() {
	chunk := make([]byte, 32<<10)
	for {
		n, err := s.p.Read(chunk)
		if n > 0 {
			data := append([]byte(nil), chunk[:n]...)
			s.mu.Lock()
			s.scroll.append(data)
			clients := s.clientList()
			s.mu.Unlock()
			for _, c := range clients {
				c.send(frame{binary: true, data: data})
			}
		}
		if err != nil {
			break
		}
	}
	code := s.p.Wait()
	s.mu.Lock()
	s.exited = true
	s.exitCode = code
	s.exitedAt = time.Now()
	clients := s.clientList()
	s.mu.Unlock()
	msg, _ := json.Marshal(map[string]any{"type": "exit", "code": code})
	for _, c := range clients {
		c.send(frame{data: msg})
	}
	_ = s.p.Close()
}

// clientList: callers hold s.mu.
func (s *Session) clientList() []*client {
	out := make([]*client, 0, len(s.clients))
	for c := range s.clients {
		out = append(out, c)
	}
	return out
}

// Manager keeps the sessions.
type Manager struct {
	mu       sync.Mutex
	sessions map[string]*Session
}

var Default = &Manager{sessions: map[string]*Session{}}

func (m *Manager) get(id string) *Session {
	m.mu.Lock()
	defer m.mu.Unlock()
	return m.sessions[id]
}

func (m *Manager) start(id, cwd string, cols, rows int) (*Session, error) {
	m.mu.Lock()
	defer m.mu.Unlock()
	if s := m.sessions[id]; s != nil {
		return s, nil
	}
	m.sweepLocked()
	if len(m.sessions) >= maxSessions {
		return nil, fmt.Errorf("too many terminals (%d): close some first", maxSessions)
	}
	shell, args := defaultShell()
	p, err := startProc(shell, args, cwd, termEnv(), cols, rows)
	if err != nil {
		return nil, err
	}
	s := &Session{ID: id, Cwd: cwd, Shell: shell, Created: time.Now(), p: p, clients: map[*client]struct{}{}}
	m.sessions[id] = s
	go s.readLoop()
	// a program the shell left running in the background can keep the terminal open after the shell has ended: once
	// the shell is gone and its last output read, close the terminal so the session ends too
	go func() {
		p.Wait()
		time.Sleep(300 * time.Millisecond)
		_ = p.Close()
	}()
	return s, nil
}

// sweepLocked forgets ended sessions nobody has looked at for a while.
func (m *Manager) sweepLocked() {
	for id, s := range m.sessions {
		s.mu.Lock()
		old := s.exited && len(s.clients) == 0 && time.Since(s.exitedAt) > exitedKeep
		s.mu.Unlock()
		if old {
			delete(m.sessions, id)
		}
	}
}

// Kill ends a session's shell and forgets it.
func (m *Manager) Kill(id string) bool {
	m.mu.Lock()
	s := m.sessions[id]
	delete(m.sessions, id)
	m.mu.Unlock()
	if s == nil {
		return false
	}
	s.p.Kill()
	s.mu.Lock()
	clients := s.clientList()
	s.mu.Unlock()
	for _, c := range clients {
		c.close()
	}
	return true
}

// KillAll ends every shell (the bridge is stopping).
func (m *Manager) KillAll() {
	m.mu.Lock()
	ids := make([]string, 0, len(m.sessions))
	for id := range m.sessions {
		ids = append(ids, id)
	}
	m.mu.Unlock()
	for _, id := range ids {
		m.Kill(id)
	}
}

// termEnv is the bridge's environment for a colour terminal.
func termEnv() []string {
	env := make([]string, 0, len(os.Environ())+3)
	for _, kv := range os.Environ() {
		k := kv
		if i := strings.IndexByte(kv, '='); i >= 0 {
			k = kv[:i]
		}
		switch strings.ToUpper(k) {
		case "TERM", "COLORTERM", "TERM_PROGRAM", "TERM_PROGRAM_VERSION":
			continue
		}
		env = append(env, kv)
	}
	return append(env, "TERM=xterm-256color", "COLORTERM=truecolor", "TERM_PROGRAM=AntiGem")
}

func homeDir() string {
	if h, err := os.UserHomeDir(); err == nil {
		return h
	}
	return "/"
}

// workDir: the asked folder when it exists (~ expanded), else the home folder.
func workDir(dir string) string {
	if dir == "~" || strings.HasPrefix(dir, "~/") {
		dir = filepath.Join(homeDir(), strings.TrimPrefix(dir, "~"))
	}
	if dir != "" {
		if st, err := os.Stat(dir); err == nil && st.IsDir() {
			return dir
		}
	}
	return homeDir()
}

// ------------------------------------------------------------------------------------------------ HTTP

var upgrader = websocket.Upgrader{
	ReadBufferSize:  32 << 10,
	WriteBufferSize: 32 << 10,
	// antigem-web's server connects without an Origin; a page served by the bridge itself is the same host
	CheckOrigin: func(r *http.Request) bool {
		origin := r.Header.Get("Origin")
		if origin == "" {
			return true
		}
		u, err := url.Parse(origin)
		return err == nil && strings.EqualFold(u.Host, r.Host)
	},
}

func atoi(s string, def, lo, hi int) int {
	n, err := strconv.Atoi(s)
	if err != nil {
		return def
	}
	if n < lo {
		return lo
	}
	if n > hi {
		return hi
	}
	return n
}

// WSHandler: GET /api/term/ws
func WSHandler(w http.ResponseWriter, r *http.Request) {
	q := r.URL.Query()
	id := q.Get("id")
	if !idRe.MatchString(id) {
		http.Error(w, "id: letters, digits, - and _ only", http.StatusBadRequest)
		return
	}
	cols := atoi(q.Get("cols"), 80, 2, 1000)
	rows := atoi(q.Get("rows"), 24, 1, 500)
	created := false
	s := Default.get(id)
	if s == nil {
		var err error
		s, err = Default.start(id, workDir(q.Get("cwd")), cols, rows)
		if err != nil {
			http.Error(w, err.Error(), http.StatusInternalServerError)
			return
		}
		created = true
	}
	conn, err := upgrader.Upgrade(w, r, nil)
	if err != nil {
		return
	}
	c := &client{conn: conn, out: make(chan frame, 64), done: make(chan struct{})}
	go writeLoop(c)

	s.mu.Lock()
	ready, _ := json.Marshal(map[string]any{
		"type": "ready", "id": s.ID, "pid": s.p.Pid(), "shell": s.Shell, "cwd": s.Cwd,
		"created": created, "exited": s.exited, "exitCode": s.exitCode,
	})
	initial := []frame{{data: ready}}
	if !created && s.scroll.len() > 0 {
		initial = append(initial, frame{binary: true, data: append([]byte(nil), s.scroll.bytes()...)})
	}
	if s.exited {
		msg, _ := json.Marshal(map[string]any{"type": "exit", "code": s.exitCode})
		initial = append(initial, frame{data: msg})
	}
	// queued before the client joins s.clients, so the ready/replay/exit frames stay first
	// (and queueLocked never blocks on the empty channel of a new client)
	ok := true
	for _, f := range initial {
		if ok = c.queueLocked(f); !ok {
			break
		}
	}
	if ok {
		s.clients[c] = struct{}{}
	}
	exited := s.exited
	s.mu.Unlock()
	if !ok {
		c.close()
		return
	}
	if !created && !exited {
		// this page's size from now on
		_ = s.p.Resize(cols, rows)
	}

	defer func() {
		s.mu.Lock()
		delete(s.clients, c)
		s.mu.Unlock()
		c.close()
	}()
	conn.SetReadLimit(8 << 20)
	for {
		kind, data, err := conn.ReadMessage()
		if err != nil {
			return
		}
		if kind == websocket.BinaryMessage {
			if _, err := s.p.Write(data); err != nil && !errors.Is(err, os.ErrClosed) {
				// the shell has ended: input has nowhere to go
				continue
			}
			continue
		}
		var msg struct {
			Type string `json:"type"`
			Cols int    `json:"cols"`
			Rows int    `json:"rows"`
			Data string `json:"data"`
		}
		if json.Unmarshal(data, &msg) != nil {
			continue
		}
		switch msg.Type {
		case "resize":
			if msg.Cols > 1 && msg.Rows > 0 && msg.Cols <= 1000 && msg.Rows <= 500 {
				_ = s.p.Resize(msg.Cols, msg.Rows)
			}
		case "input":
			_, _ = s.p.Write([]byte(msg.Data))
		case "kill":
			Default.Kill(s.ID)
			return
		}
	}
}

func writeLoop(c *client) {
	ping := time.NewTicker(30 * time.Second)
	defer ping.Stop()
	for {
		select {
		case f := <-c.out:
			_ = c.conn.SetWriteDeadline(time.Now().Add(writeWait))
			kind := websocket.TextMessage
			if f.binary {
				kind = websocket.BinaryMessage
			}
			if err := c.conn.WriteMessage(kind, f.data); err != nil {
				c.close()
				drain(c)
				return
			}
		case <-ping.C:
			_ = c.conn.SetWriteDeadline(time.Now().Add(writeWait))
			if err := c.conn.WriteMessage(websocket.PingMessage, nil); err != nil {
				c.close()
				drain(c)
				return
			}
		case <-c.done:
			drain(c)
			return
		}
	}
}

// drain drops the frames still queued for a client that is gone, so nothing waits on a channel
// nobody will read again.
func drain(c *client) {
	for {
		select {
		case <-c.out:
		default:
			return
		}
	}
}

func writeJSON(w http.ResponseWriter, code int, v any) {
	w.Header().Set("Content-Type", "application/json")
	w.WriteHeader(code)
	_ = json.NewEncoder(w).Encode(v)
}

// ListHandler: GET /api/term/list
func ListHandler(w http.ResponseWriter, r *http.Request) {
	Default.mu.Lock()
	Default.sweepLocked()
	list := make([]*Session, 0, len(Default.sessions))
	for _, s := range Default.sessions {
		list = append(list, s)
	}
	Default.mu.Unlock()
	sort.Slice(list, func(i, j int) bool { return list[i].Created.Before(list[j].Created) })
	out := make([]map[string]any, 0, len(list))
	for _, s := range list {
		out = append(out, s.info())
	}
	writeJSON(w, http.StatusOK, map[string]any{"sessions": out})
}

// KillHandler: POST /api/term/kill {"id":"..."}
func KillHandler(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodPost {
		writeJSON(w, http.StatusMethodNotAllowed, map[string]string{"error": "POST only"})
		return
	}
	var req struct {
		ID string `json:"id"`
	}
	if err := json.NewDecoder(io.LimitReader(r.Body, 4096)).Decode(&req); err != nil || req.ID == "" {
		writeJSON(w, http.StatusBadRequest, map[string]string{"error": "id required"})
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{"success": true, "found": Default.Kill(req.ID)})
}
