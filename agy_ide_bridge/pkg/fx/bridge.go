// Package fx runs fx, the fx-ds ACP agent, for the app.
//
// The app talks to fx over one WebSocket: GET /api/fx/acp?provider=<id>,
// behind the bridge's token like every other route. Each connection starts one
// `fx-ds <provider> acp --ask` (plus the validated effort/fast/ultrafast flags)
// and relays it: every text frame is one raw ACP JSON-RPC object (JSON-RPC 2.0
// over stdio, one object per line), both ways. fx-ds picks the provider's base
// URL, model and key from ~/.fx and the app's config; the bridge reads only the
// provider ids and model names there (GET /api/fx/providers) and never logs or
// returns a key. The process and everything it started end when the connection
// does.
package fx

import (
	"bufio"
	"bytes"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net/http"
	"net/url"
	"os"
	"os/exec"
	"path/filepath"
	"regexp"
	"sort"
	"strings"
	"sync"
	"time"

	"github.com/gorilla/websocket"

	"gemini-server/pkg/config"
	"gemini-server/pkg/procgroup"
)

const (
	// providerNano and providerSail are the legacy names every app version may
	// ask for. nano is fx-ds's own alias for providerNanoTarget; any other
	// provider fx's config names is allowed too (see Manager.allowedProvider).
	providerNano       = "nano"
	providerSail       = "sail"
	providerNanoTarget = "nanogpt-custom"

	// maxFrame is the biggest ACP line relayed, each way: ACP messages can
	// carry whole files and pictures.
	maxFrame = 32 << 20
	// writeWait bounds one write to the app: a client that stopped reading
	// must not hold fx's output forever.
	writeWait = 30 * time.Second
	// stdinWriteWait bounds one write to fx's stdin: a child that stopped
	// reading must not hold the connection forever. A write that times out may
	// leave half an object in the pipe, so the connection ends.
	stdinWriteWait = 30 * time.Second

	// maxSettingsBytes caps fx's settings file: it is a small config, and the
	// bridge must never read an unbounded file into memory.
	maxSettingsBytes = 4 << 20
)

// terminateGrace is how long the process group gets at each step of a stop:
// after its stdin closes, after SIGTERM, before SIGKILL.
const terminateGrace = 4 * time.Second

var errFrameTooLarge = errors.New("ACP line is too large")

// effortLevels are the values --effort accepts. "auto" is the agent's own
// default, so it adds no flag.
var effortLevels = map[string]bool{
	"auto": true, "low": true, "medium": true, "high": true, "xhigh": true, "max": true,
}

// providerIDPattern is the only shape a provider may have: it becomes one argv
// word of fx-ds, so a slash, a space or a leading dash can never get through.
var providerIDPattern = regexp.MustCompile(`^[a-zA-Z0-9][a-zA-Z0-9._-]{0,63}$`)

// launchFlags are the optional launch flags of one connection, already
// validated. A nil bool means the query did not give it: no flag.
type launchFlags struct {
	effort    string
	fast      *bool
	ultrafast *bool
}

// parseLaunchFlags reads effort/fast/ultrafast from the query. Each is
// optional, but a value outside its allowlist (or a repeated one) is an
// error: nothing from a query reaches fx unchecked.
func parseLaunchFlags(q url.Values) (launchFlags, error) {
	var flags launchFlags
	if values, ok := q["effort"]; ok {
		if len(values) != 1 {
			return flags, errors.New("effort must be given once")
		}
		level := values[0]
		switch {
		case level == "" || level == "auto":
			// the agent's default: no flag
		case effortLevels[level]:
			flags.effort = level
		default:
			return flags, errors.New(`effort must be one of "auto", "low", "medium", "high", "xhigh" or "max"`)
		}
	}
	for _, name := range []string{"fast", "ultrafast"} {
		values, ok := q[name]
		if !ok {
			continue
		}
		if len(values) != 1 {
			return flags, fmt.Errorf("%s must be given once", name)
		}
		var value bool
		switch values[0] {
		case "true":
			value = true
		case "false":
			value = false
		default:
			return flags, fmt.Errorf(`%s must be "true" or "false"`, name)
		}
		if name == "fast" {
			flags.fast = &value
		} else {
			flags.ultrafast = &value
		}
	}
	return flags, nil
}

var upgrader = websocket.Upgrader{
	ReadBufferSize:  64 << 10,
	WriteBufferSize: 64 << 10,
	CheckOrigin:     checkOrigin,
}

// checkOrigin lets in the app (OkHttp sends no Origin) and pages served by the
// bridge itself (same host), never a website or a WebView page from somewhere else.
func checkOrigin(r *http.Request) bool {
	origin := r.Header.Get("Origin")
	if origin == "" {
		return true
	}
	u, err := url.Parse(origin)
	return err == nil && u.Host != "" && strings.EqualFold(u.Host, r.Host)
}

// Manager serves /api/fx/. BinPath is the fx-ds executable; "" finds it from
// $FX_DS_BIN, ~/.local/bin or PATH.
type Manager struct {
	HomeDir      string
	WorkspaceDir string
	BinPath      string
	// TerminateGrace overrides terminateGrace (tests use a short one).
	TerminateGrace time.Duration

	mu       sync.Mutex
	sessions map[*session]struct{}
}

func NewManager(homeDir, workspaceDir string) *Manager {
	return &Manager{HomeDir: homeDir, WorkspaceDir: workspaceDir, sessions: map[*session]struct{}{}}
}

// fxProviderInfo is one provider as /api/fx/providers lists it. Nothing else
// from the settings file (a base URL, an auth env, a key) is ever included.
type fxProviderInfo struct {
	ID     string   `json:"id"`
	Label  string   `json:"label"`
	Models []string `json:"models"`
}

// fxSettings is the part of ~/.fx/settings.json the bridge reads. Every other
// field (auth, headers, keys) is dropped by encoding/json.
type fxSettings struct {
	Providers map[string]struct {
		ModelMetadata map[string]json.RawMessage `json:"model_metadata"`
	} `json:"providers"`
	Models map[string]string `json:"models"`
}

// settingsPath is fx's own settings file: $FX_HOME/settings.json when set, else
// <home>/.fx/settings.json (the same file fx-ds reads).
func (m *Manager) settingsPath() string {
	dir := strings.TrimSpace(os.Getenv("FX_HOME"))
	if dir == "" {
		if m.HomeDir == "" {
			return ""
		}
		dir = filepath.Join(m.HomeDir, ".fx")
	}
	return filepath.Join(dir, "settings.json")
}

// readSettings reads fx's settings file, at most maxSettingsBytes of it. A
// missing, unreadable, oversized or malformed file is an empty config (a
// partially decoded one is discarded too): the legacy providers still work.
func (m *Manager) readSettings() fxSettings {
	none := fxSettings{}
	path := m.settingsPath()
	if path == "" {
		return none
	}
	f, err := os.Open(path)
	if err != nil {
		return none
	}
	defer func() { _ = f.Close() }()
	// one byte past the cap tells an oversized file apart from one exactly at it
	raw, err := io.ReadAll(io.LimitReader(f, maxSettingsBytes+1))
	if err != nil || len(raw) > maxSettingsBytes {
		return none
	}
	settings := fxSettings{}
	if err := json.Unmarshal(raw, &settings); err != nil {
		return none
	}
	return settings
}

// configuredProviders maps every provider fx's config names to its models. An
// id /api/fx/acp would refuse (it could never run) is left out.
func (m *Manager) configuredProviders() map[string]fxProviderInfo {
	settings := m.readSettings()
	providers := make(map[string]fxProviderInfo, len(settings.Providers))
	for id, p := range settings.Providers {
		if !providerIDPattern.MatchString(id) {
			continue
		}
		models := make([]string, 0, len(p.ModelMetadata)+1)
		seen := make(map[string]bool, len(p.ModelMetadata)+1)
		add := func(model string) {
			model = strings.TrimSpace(model)
			if model == "" || seen[model] {
				return
			}
			seen[model] = true
			models = append(models, model)
		}
		// the saved default first (what fx runs when no model is picked), then the rest
		add(settings.Models[id])
		names := make([]string, 0, len(p.ModelMetadata))
		for model := range p.ModelMetadata {
			names = append(names, model)
		}
		sort.Strings(names)
		for _, model := range names {
			add(model)
		}
		providers[id] = fxProviderInfo{ID: id, Label: id, Models: models}
	}
	return providers
}

// providerList is /api/fx/providers: the configured providers plus the legacy
// nano and sail names every app version knows. nano carries its configured
// provider's models (nanogpt-custom) when there is one. Sorted, so two reads of
// the same config agree.
func (m *Manager) providerList() []fxProviderInfo {
	providers := m.configuredProviders()
	if _, ok := providers[providerNano]; !ok {
		models := []string{}
		if target, ok := providers[providerNanoTarget]; ok {
			models = append(models, target.Models...)
		}
		providers[providerNano] = fxProviderInfo{ID: providerNano, Label: providerNano, Models: models}
	}
	if _, ok := providers[providerSail]; !ok {
		providers[providerSail] = fxProviderInfo{ID: providerSail, Label: providerSail, Models: []string{}}
	}
	ids := make([]string, 0, len(providers))
	for id := range providers {
		ids = append(ids, id)
	}
	sort.Strings(ids)
	list := make([]fxProviderInfo, 0, len(ids))
	for _, id := range ids {
		list = append(list, providers[id])
	}
	return list
}

// allowedProvider: the exact legacy names always, any other only when fx's
// config names it exactly (ids are case-sensitive, so a configured "Others"
// is never reached as "others") and its shape is safe for fx-ds's argv.
func (m *Manager) allowedProvider(id string) bool {
	if id == providerNano || id == providerSail {
		return true
	}
	if !providerIDPattern.MatchString(id) {
		return false
	}
	_, ok := m.configuredProviders()[id]
	return ok
}

// ResolveBinary finds fx-ds: BinPath, $FX_DS_BIN, <home>/.local/bin, then PATH.
// An explicit BinPath or $FX_DS_BIN that does not exist resolves to "", never
// to some other fx-ds.
func (m *Manager) ResolveBinary() string {
	if m.BinPath != "" {
		return config.SafeLookPath(m.BinPath)
	}
	if env := strings.TrimSpace(os.Getenv("FX_DS_BIN")); env != "" {
		return config.SafeLookPath(env)
	}
	if m.HomeDir != "" {
		p := filepath.Join(m.HomeDir, ".local", "bin", "fx-ds")
		if fi, err := os.Stat(p); err == nil && !fi.IsDir() {
			return p
		}
	}
	return config.SafeLookPath("fx-ds")
}

// ServeHTTP routes /api/fx/.
//
//	GET /api/fx/acp?provider=<id>[&effort=<level>][&fast=true|false][&ultrafast=true|false]
//	    WebSocket: one ACP process per connection
//	GET /api/fx/providers
//	    The providers fx's config names, with their models (never a key)
func (m *Manager) ServeHTTP(w http.ResponseWriter, r *http.Request) {
	path := strings.TrimSuffix(strings.TrimPrefix(r.URL.Path, "/api/fx"), "/")
	switch path {
	case "/acp":
		m.serveACP(w, r)
	case "/providers":
		m.serveProviders(w, r)
	default:
		writeJSON(w, http.StatusNotFound, map[string]interface{}{"success": false, "error": "unknown fx endpoint"})
	}
}

// serveProviders lists fx's providers for the app's pickers. Only ids, labels
// and model names leave the bridge: keys, base URLs and headers stay on disk.
//
//	GET /api/fx/providers
func (m *Manager) serveProviders(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodGet {
		w.Header().Set("Allow", http.MethodGet)
		writeJSON(w, http.StatusMethodNotAllowed, map[string]interface{}{"success": false, "error": "GET only"})
		return
	}
	writeJSON(w, http.StatusOK, map[string]interface{}{"success": true, "providers": m.providerList()})
}

// StopAll ends every running connection and its process. The bridge calls it
// when it shuts down: the processes run in their own process groups, so they
// would outlive the bridge otherwise.
func (m *Manager) StopAll() {
	m.mu.Lock()
	list := make([]*session, 0, len(m.sessions))
	for s := range m.sessions {
		list = append(list, s)
	}
	m.mu.Unlock()
	var wg sync.WaitGroup
	for _, s := range list {
		wg.Add(1)
		go func(s *session) {
			defer wg.Done()
			s.shutdown()
		}(s)
	}
	wg.Wait()
}

func (m *Manager) add(s *session) {
	m.mu.Lock()
	m.sessions[s] = struct{}{}
	m.mu.Unlock()
}

func (m *Manager) remove(s *session) {
	m.mu.Lock()
	delete(m.sessions, s)
	m.mu.Unlock()
}

func (m *Manager) serveACP(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodGet {
		w.Header().Set("Allow", http.MethodGet)
		writeJSON(w, http.StatusMethodNotAllowed, map[string]interface{}{"success": false, "error": "GET only"})
		return
	}
	// Strict: a safe id that is the legacy names or one fx's config names now,
	// never an arbitrary string passed to fx-ds.
	providers := r.URL.Query()["provider"]
	if len(providers) != 1 || !m.allowedProvider(providers[0]) {
		writeJSON(w, http.StatusBadRequest, map[string]interface{}{
			"success": false, "error": `provider must be "nano", "sail" or a provider in fx's config`,
		})
		return
	}
	provider := providers[0]

	// Optional launch flags: strict allowlists, never a pass-through.
	flags, err := parseLaunchFlags(r.URL.Query())
	if err != nil {
		writeJSON(w, http.StatusBadRequest, map[string]interface{}{"success": false, "error": err.Error()})
		return
	}

	cmd, err := m.command(provider, flags)
	if err != nil {
		writeJSON(w, http.StatusServiceUnavailable, map[string]interface{}{"success": false, "error": err.Error()})
		return
	}

	conn, err := upgrader.Upgrade(w, r, nil)
	if err != nil {
		return
	}
	defer func() { _ = conn.Close() }()
	// The HTTP server's read/write timeouts survive the hijack; a chat socket lives much longer.
	_ = conn.UnderlyingConn().SetDeadline(time.Time{})
	conn.SetReadLimit(maxFrame)

	s := &session{conn: conn, cmd: cmd, done: make(chan struct{}), grace: m.TerminateGrace}
	if s.grace <= 0 {
		s.grace = terminateGrace
	}
	if err := s.start(); err != nil {
		closeWith(conn, websocket.CloseInternalServerErr, "fx could not start")
		return
	}
	m.add(s)
	defer m.remove(s)
	defer s.shutdown()

	s.relay()
}

// command builds `fx-ds <provider> acp --ask` plus the validated launch flags.
// Direct argv, never a shell.
func (m *Manager) command(provider string, flags launchFlags) (*exec.Cmd, error) {
	bin := m.ResolveBinary()
	if bin == "" {
		return nil, errors.New("fx-ds not found (put it in ~/.local/bin, set FX_DS_BIN, or install it)")
	}
	args := []string{provider, "acp", "--ask"}
	if flags.effort != "" {
		args = append(args, "--effort", flags.effort)
	}
	if flags.fast != nil {
		if *flags.fast {
			args = append(args, "--fast")
		} else {
			args = append(args, "--no-fast")
		}
	}
	if flags.ultrafast != nil {
		if *flags.ultrafast {
			args = append(args, "--ultrafast")
		} else {
			args = append(args, "--no-ultrafast")
		}
	}
	cmd := exec.Command(bin, args...)
	if interp := scriptInterpreter(bin); interp != "" {
		// The script's #! names an interpreter this machine does not have:
		// run it with the same program from PATH.
		cmd = exec.Command(interp, append([]string{bin}, args...)...)
	}
	dir := m.WorkspaceDir
	if fi, err := os.Stat(dir); dir == "" || err != nil || !fi.IsDir() {
		dir = m.HomeDir
	}
	if dir != "" {
		cmd.Dir = dir
	}
	cmd.Env = m.env()
	// Its own process group: fx-ds starts fx as a child, so a stop must reach both.
	procgroup.Setup(cmd)
	return cmd, nil
}

// scriptInterpreter returns the program to run a script with when its #!
// interpreter is missing here (Android has no /usr/bin/env), else "".
func scriptInterpreter(bin string) string {
	f, err := os.Open(bin)
	if err != nil {
		return ""
	}
	defer func() { _ = f.Close() }()
	head := make([]byte, 256)
	n, _ := f.Read(head)
	line := string(head[:n])
	if !strings.HasPrefix(line, "#!") {
		return ""
	}
	if i := strings.IndexByte(line, '\n'); i >= 0 {
		line = line[:i]
	}
	fields := strings.Fields(strings.TrimPrefix(line, "#!"))
	if len(fields) == 0 {
		return ""
	}
	if fi, err := os.Stat(fields[0]); err == nil && !fi.IsDir() {
		return "" // the shebang works
	}
	// #!/usr/bin/env python3 -> python3; #!/usr/bin/python3 -> python3
	if filepath.Base(fields[0]) == "env" {
		if len(fields) < 2 {
			return ""
		}
		return config.SafeLookPath(fields[1])
	}
	return config.SafeLookPath(filepath.Base(fields[0]))
}

// env is the bridge's environment plus a TMPDIR when it has none: fx-ds makes
// its Android shell shim in $TMPDIR and fails without it.
func (m *Manager) env() []string {
	env := os.Environ()
	if os.Getenv("TMPDIR") != "" {
		return env
	}
	dir := ""
	if prefix := os.Getenv("PREFIX"); prefix != "" {
		if p := filepath.Join(prefix, "tmp"); isDir(p) {
			dir = p
		}
	}
	if dir == "" {
		if p := os.TempDir(); isDir(p) {
			dir = p
		}
	}
	if dir == "" {
		return env
	}
	return append(env, "TMPDIR="+dir)
}

func isDir(path string) bool {
	fi, err := os.Stat(path)
	return err == nil && fi.IsDir()
}

// session is one WebSocket connection and its fx process.
type session struct {
	conn *websocket.Conn
	cmd  *exec.Cmd

	stdin  io.WriteCloser
	stdout *os.File
	stderr *os.File

	done     chan struct{}
	once     sync.Once
	waitDone chan struct{}
	grace    time.Duration
}

// start runs the command with pipes of our own (not cmd.StdoutPipe): cmd.Wait
// must not close the read ends under the relay.
func (s *session) start() error {
	inR, inW, err := os.Pipe()
	if err != nil {
		return err
	}
	outR, outW, err := os.Pipe()
	if err != nil {
		_ = inR.Close()
		_ = inW.Close()
		return err
	}
	errR, errW, err := os.Pipe()
	if err != nil {
		_ = inR.Close()
		_ = inW.Close()
		_ = outR.Close()
		_ = outW.Close()
		return err
	}
	s.cmd.Stdin, s.cmd.Stdout, s.cmd.Stderr = inR, outW, errW
	if err := s.cmd.Start(); err != nil {
		for _, f := range []*os.File{inR, inW, outR, outW, errR, errW} {
			_ = f.Close()
		}
		return err
	}
	// The child owns these ends now.
	_ = inR.Close()
	_ = outW.Close()
	_ = errW.Close()
	s.stdin, s.stdout, s.stderr = inW, outR, errR
	s.waitDone = make(chan struct{})
	go func() {
		_ = s.cmd.Wait()
		close(s.waitDone)
	}()
	return nil
}

// shutdown ends the connection and the process group, bounded at each step.
// It is safe to call more than once and from StopAll.
func (s *session) shutdown() {
	s.once.Do(func() {
		close(s.done)
		_ = s.stdin.Close()
		pid := 0
		if s.cmd.Process != nil {
			pid = s.cmd.Process.Pid
		}
		wait := func(d time.Duration) bool {
			select {
			case <-s.waitDone:
				return true
			case <-time.After(d):
				return false
			}
		}
		// fx-ds is a launcher: it waits on fx, so the wait above can be on the
		// launcher while fx still runs. The group ends everything.
		if !wait(s.grace) && pid > 0 {
			procgroup.Terminate(pid, false)
			if !wait(s.grace) {
				procgroup.Terminate(pid, true)
				<-s.waitDone
			}
		}
		if pid > 0 {
			// Whatever the launcher or fx left behind (shells, MCP servers).
			procgroup.Terminate(pid, true)
		}
		_ = s.stdout.Close()
		_ = s.stderr.Close()
		_ = s.conn.Close()
	})
}

// relay pumps the socket and the process until either side ends.
func (s *session) relay() {
	frames := make(chan []byte, 64)
	outputDone := make(chan struct{})
	go s.readOutput(frames, outputDone)
	go s.drainStderr()
	go s.writeOutput(frames)

	// fx ended: flush what its stdout still holds, then end the socket so the
	// reader below returns too.
	go func() {
		<-s.waitDone
		select {
		case <-outputDone:
		case <-time.After(time.Second):
			_ = s.conn.Close()
		}
	}()

	s.readInput()
}

// readOutput turns fx's stdout into frames: one JSON-RPC object per line.
// Anything else on stdout (a launcher's banner, a stray log line) is dropped,
// so the app only ever sees ACP.
func (s *session) readOutput(frames chan<- []byte, done chan<- struct{}) {
	defer close(done)
	defer close(frames)
	rd := bufio.NewReaderSize(s.stdout, 64<<10)
	for {
		line, err := readLine(rd, maxFrame)
		if obj := bytes.TrimSpace(line); len(obj) > 0 && isJSONObject(obj) {
			select {
			case frames <- append([]byte(nil), obj...):
			case <-s.done:
				return
			}
		}
		if err != nil {
			return
		}
	}
}

// drainStderr empties fx's stderr and drops it: it can quote provider keys and
// request details, and must reach neither the bridge log nor the app.
func (s *session) drainStderr() {
	_, _ = io.Copy(io.Discard, s.stderr)
}

// writeOutput is the only writer of the socket (gorilla allows one).
func (s *session) writeOutput(frames <-chan []byte) {
	for frame := range frames {
		_ = s.conn.SetWriteDeadline(time.Now().Add(writeWait))
		if err := s.conn.WriteMessage(websocket.TextMessage, frame); err != nil {
			_ = s.conn.Close()
			return
		}
	}
	closeWith(s.conn, websocket.CloseGoingAway, "fx acp ended")
	_ = s.conn.Close()
}

// readInput passes the app's frames to fx's stdin: text frames only, each one
// JSON-RPC object.
func (s *session) readInput() {
	for {
		kind, msg, err := s.conn.ReadMessage()
		if err != nil {
			return
		}
		if kind != websocket.TextMessage {
			closeWith(s.conn, websocket.CloseUnsupportedData, "ACP messages are text frames")
			return
		}
		obj := bytes.TrimSpace(msg)
		if !isJSONObject(obj) {
			closeWith(s.conn, websocket.ClosePolicyViolation, "one JSON-RPC object per frame")
			return
		}
		if f, ok := s.stdin.(*os.File); ok {
			_ = f.SetWriteDeadline(time.Now().Add(stdinWriteWait))
		}
		if _, err := s.stdin.Write(append(obj, '\n')); err != nil {
			return
		}
	}
}

// readLine reads one newline-terminated line, at most max bytes, without the
// newline. A longer line is errFrameTooLarge; the rest of the data comes with
// its error at end of file.
func readLine(rd *bufio.Reader, max int) ([]byte, error) {
	var line []byte
	for {
		chunk, err := rd.ReadSlice('\n')
		if len(line)+len(chunk) > max {
			return nil, errFrameTooLarge
		}
		line = append(line, chunk...)
		if err == bufio.ErrBufferFull {
			continue
		}
		return bytes.TrimSuffix(line, []byte("\n")), err
	}
}

// isJSONObject: exactly one JSON object, the shape of every ACP message.
func isJSONObject(b []byte) bool {
	return len(b) > 0 && b[0] == '{' && json.Valid(b)
}

func closeWith(conn *websocket.Conn, code int, reason string) {
	_ = conn.WriteControl(websocket.CloseMessage, websocket.FormatCloseMessage(code, reason), time.Now().Add(time.Second))
}

func writeJSON(w http.ResponseWriter, code int, v interface{}) {
	w.Header().Set("Content-Type", "application/json")
	w.WriteHeader(code)
	_ = json.NewEncoder(w).Encode(v)
}
