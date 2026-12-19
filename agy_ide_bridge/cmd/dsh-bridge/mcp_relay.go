package main

// Reverse MCP relay: dsh on this host calls Kirino's phone-local MCP endpoints
// (loopback HTTP on --mcp-relay-host:--mcp-relay-port) and the daemon forwards
// each request over the phone's already-authenticated WebSocket to
// GET /api/dsh/mcp-relay, so no SSH tunnel is needed.
//
// Frame schema (JSON text frames, one object per WebSocket message):
//
//	request  (daemon -> phone): {"type":"http_req","id":"<unique>","method":"POST",
//	                              "path":"/kirino/dsh","query":"a=1&b=2",
//	                              "headers":{"Content-Type":"application/json"},
//	                              "body_b64":"<base64 body>"}
//	response (phone -> daemon): {"type":"http_res","id":"<same id>","status":200,
//	                              "headers":{"Content-Type":"application/json"},
//	                              "body_b64":"<base64 body>"}
//	error    (phone -> daemon): {"type":"http_err","id":"<same id>","error":"..."}
//	ping     (phone -> daemon): {"type":"ping"}   -> daemon replies {"type":"pong"}
//	pong     (phone -> daemon): {"type":"pong"}   (accepted, ignored)
//
// The daemon also sends WebSocket protocol ping frames every pingInterval
// (default 25s) so reverse proxies do not drop the idle connection.

import (
	"context"
	"crypto/rand"
	"encoding/base64"
	"encoding/hex"
	"encoding/json"
	"io"
	"net/http"
	"path"
	"strconv"
	"strings"
	"sync"
	"sync/atomic"
	"time"

	"github.com/gorilla/websocket"
)

const (
	defaultMCPRelayHost = "127.0.0.1"
	defaultMCPRelayPort = 8767

	// maxRelayBody caps a relayed request body read from the local caller.
	maxRelayBody = 16 << 20 // 16 MiB
	// defaultRelayTimeout caps one phone round-trip.
	defaultRelayTimeout = 120 * time.Second
	// defaultPingInterval is how often the daemon pings the phone over the WS.
	defaultPingInterval = 25 * time.Second
	// relayWriteTimeout bounds a single WebSocket write.
	relayWriteTimeout = 10 * time.Second
	// relayReadDeadline is extended by every pong / received frame.
	relayReadDeadline = 90 * time.Second
)

var relayUpgrader = websocket.Upgrader{
	CheckOrigin:     func(r *http.Request) bool { return true },
	ReadBufferSize:  64 << 10,
	WriteBufferSize: 64 << 10,
}

// relayRequestFrame is daemon -> phone. Headers are single joined values.
type relayRequestFrame struct {
	Type    string            `json:"type"`
	ID      string            `json:"id"`
	Method  string            `json:"method"`
	Path    string            `json:"path"`
	Query   string            `json:"query"`
	Headers map[string]string `json:"headers"`
	BodyB64 string            `json:"body_b64"`
}

// relayResponseFrame is phone -> daemon (http_res or http_err).
type relayResponseFrame struct {
	Type    string            `json:"type"`
	ID      string            `json:"id"`
	Status  int               `json:"status,omitempty"`
	Headers map[string]string `json:"headers,omitempty"`
	BodyB64 string            `json:"body_b64,omitempty"`
	Error   string            `json:"error,omitempty"`
}

type relayPingFrame struct {
	Type string `json:"type"`
}

// relayResponse is a resolved pending request, delivered on its channel exactly once.
type relayResponse struct {
	status  int
	headers map[string]string
	body    []byte
	errMsg  string
	isErr   bool
}

// relayConn is one phone WebSocket and the requests in flight over it. Pending
// requests live on the connection (not the relay) so that a disconnect or
// replacement fails exactly the requests sent over that socket.
type relayConn struct {
	conn *websocket.Conn

	writeMu sync.Mutex // serializes every write on conn (frames, pongs, pings)

	mu      sync.Mutex
	pending map[string]chan relayResponse
	closed  bool

	closeOnce sync.Once
	done      chan struct{} // closed by close()
}

func newRelayConn(conn *websocket.Conn) *relayConn {
	return &relayConn{
		conn:    conn,
		pending: make(map[string]chan relayResponse),
		done:    make(chan struct{}),
	}
}

func (c *relayConn) addPending(id string, ch chan relayResponse) bool {
	c.mu.Lock()
	defer c.mu.Unlock()
	if c.closed {
		return false
	}
	c.pending[id] = ch
	return true
}

func (c *relayConn) removePending(id string) {
	c.mu.Lock()
	delete(c.pending, id)
	c.mu.Unlock()
}

// resolve delivers resp to the waiter for id, if still pending.
func (c *relayConn) resolve(id string, resp relayResponse) {
	c.mu.Lock()
	ch, ok := c.pending[id]
	if ok {
		delete(c.pending, id)
	}
	c.mu.Unlock()
	if ok {
		ch <- resp // buffered 1; only the map owner sends
	}
}

// failAll wakes every pending waiter with a 502 error and marks the conn closed.
func (c *relayConn) failAll(msg string) {
	c.mu.Lock()
	if c.closed {
		c.mu.Unlock()
		return
	}
	c.closed = true
	waiters := make([]chan relayResponse, 0, len(c.pending))
	for _, ch := range c.pending {
		waiters = append(waiters, ch)
	}
	c.pending = make(map[string]chan relayResponse)
	c.mu.Unlock()
	for _, ch := range waiters {
		ch <- relayResponse{isErr: true, errMsg: msg}
	}
}

// close fails pending requests first (so HTTP callers wake with 502 at once),
// then closes the socket. Idempotent.
func (c *relayConn) close() {
	c.closeOnce.Do(func() {
		c.failAll("phone_mcp_relay_disconnected")
		close(c.done)
		_ = c.conn.Close()
	})
}

func (c *relayConn) isClosed() bool {
	c.mu.Lock()
	defer c.mu.Unlock()
	return c.closed
}

// writeJSON serializes one frame; concurrent callers never interleave.
func (c *relayConn) writeJSON(v interface{}) error {
	payload, err := json.Marshal(v)
	if err != nil {
		return err
	}
	return c.writeMessage(payload)
}

func (c *relayConn) writeMessage(payload []byte) error {
	c.writeMu.Lock()
	defer c.writeMu.Unlock()
	_ = c.conn.SetWriteDeadline(time.Now().Add(relayWriteTimeout))
	err := c.conn.WriteMessage(websocket.TextMessage, payload)
	_ = c.conn.SetWriteDeadline(time.Time{})
	return err
}

func (c *relayConn) writeControl(messageType int, data []byte) error {
	c.writeMu.Lock()
	defer c.writeMu.Unlock()
	return c.conn.WriteControl(messageType, data, time.Now().Add(relayWriteTimeout))
}

// mcpRelay holds the (at most one) active phone connection plus relay settings.
type mcpRelay struct {
	host string
	port int

	// Tunables; tests shrink these before starting servers.
	requestTimeout time.Duration
	pingInterval   time.Duration

	mu     sync.Mutex
	cur    *relayConn
	closed bool

	seq atomic.Uint64 // fallback id source if crypto/rand fails
}

func newMCPRelay(cfg config) *mcpRelay {
	host := cfg.mcpRelayHost
	if host == "" {
		host = defaultMCPRelayHost
	}
	return &mcpRelay{
		host:           host,
		port:           cfg.mcpRelayPort,
		requestTimeout: defaultRelayTimeout,
		pingInterval:   defaultPingInterval,
	}
}

func (r *mcpRelay) connected() bool {
	r.mu.Lock()
	defer r.mu.Unlock()
	return r.cur != nil && !r.cur.isClosed()
}

// Close shuts the relay down: no new registrations, the active phone socket is
// closed and its pending requests fail with 502.
func (r *mcpRelay) Close() {
	r.mu.Lock()
	if r.closed {
		r.mu.Unlock()
		return
	}
	r.closed = true
	cur := r.cur
	r.cur = nil
	r.mu.Unlock()
	if cur != nil {
		cur.close()
	}
}

// register makes c the active connection, closing and replacing any previous
// one (its pending requests fail via its own reader exit / close). Returns
// false when the relay is shut down.
func (r *mcpRelay) register(c *relayConn) bool {
	r.mu.Lock()
	if r.closed {
		r.mu.Unlock()
		return false
	}
	old := r.cur
	r.cur = c
	r.mu.Unlock()
	if old != nil {
		old.close()
	}
	return true
}

func (r *mcpRelay) unregister(c *relayConn) {
	r.mu.Lock()
	if r.cur == c {
		r.cur = nil
	}
	r.mu.Unlock()
}

func (r *mcpRelay) current() *relayConn {
	r.mu.Lock()
	defer r.mu.Unlock()
	if r.closed || r.cur == nil || r.cur.isClosed() {
		return nil
	}
	return r.cur
}

func (r *mcpRelay) newID() string {
	var b [16]byte
	if _, err := rand.Read(b[:]); err == nil {
		return hex.EncodeToString(b[:])
	}
	return "relay-" + strconv.FormatUint(r.seq.Add(1), 10)
}

// --- phone-facing WebSocket ---------------------------------------------------

// serveWS is GET /api/dsh/mcp-relay (already authenticated by the mux wrapper).
func (r *mcpRelay) serveWS(w http.ResponseWriter, req *http.Request) {
	conn, err := relayUpgrader.Upgrade(w, req, nil)
	if err != nil {
		return
	}
	c := newRelayConn(conn)
	// Pongs for our protocol pings go through the same write mutex as frames;
	// any pong (protocol or JSON) extends the read deadline.
	conn.SetPingHandler(func(appData string) error {
		return c.writeControl(websocket.PongMessage, []byte(appData))
	})
	conn.SetPongHandler(func(string) error {
		return conn.SetReadDeadline(time.Now().Add(relayReadDeadline))
	})
	if !r.register(c) {
		c.close()
		return
	}
	defer func() {
		r.unregister(c)
		c.close()
	}()

	_ = conn.SetReadDeadline(time.Now().Add(relayReadDeadline))
	go r.pingLoop(c)

	for {
		_, data, err := conn.ReadMessage()
		if err != nil {
			return
		}
		_ = conn.SetReadDeadline(time.Now().Add(relayReadDeadline))
		r.handlePhoneMessage(c, data)
	}
}

func (r *mcpRelay) pingLoop(c *relayConn) {
	interval := r.pingInterval
	if interval <= 0 {
		interval = defaultPingInterval
	}
	ticker := time.NewTicker(interval)
	defer ticker.Stop()
	for {
		select {
		case <-c.done:
			return
		case <-ticker.C:
			if err := c.writeControl(websocket.PingMessage, nil); err != nil {
				c.close()
				return
			}
		}
	}
}

func (r *mcpRelay) handlePhoneMessage(c *relayConn, data []byte) {
	var probe struct {
		Type string `json:"type"`
	}
	if err := json.Unmarshal(data, &probe); err != nil {
		return
	}
	switch probe.Type {
	case "ping":
		_ = c.writeJSON(relayPingFrame{Type: "pong"})
	case "pong":
		// keepalive answer; read deadline already extended by the read loop
	case "http_res":
		var frame relayResponseFrame
		if err := json.Unmarshal(data, &frame); err != nil || frame.ID == "" {
			return
		}
		var body []byte
		if frame.BodyB64 != "" {
			decoded, err := base64.StdEncoding.DecodeString(frame.BodyB64)
			if err != nil {
				c.resolve(frame.ID, relayResponse{isErr: true, errMsg: "phone_mcp_relay_bad_response"})
				return
			}
			body = decoded
		}
		c.resolve(frame.ID, relayResponse{status: frame.Status, headers: frame.Headers, body: body})
	case "http_err":
		var frame relayResponseFrame
		if err := json.Unmarshal(data, &frame); err != nil || frame.ID == "" {
			return
		}
		msg := frame.Error
		if msg == "" {
			msg = "phone_mcp_relay_error"
		}
		c.resolve(frame.ID, relayResponse{isErr: true, errMsg: msg})
	}
}

// statusHandler is GET /api/dsh/mcp-relay/status (already authenticated).
func (r *mcpRelay) statusHandler(w http.ResponseWriter, req *http.Request) {
	w.Header().Set("Content-Type", "application/json")
	_ = json.NewEncoder(w).Encode(map[string]interface{}{
		"connected": r.connected(),
		"host":      r.host,
		"port":      r.port,
	})
}

// --- local loopback HTTP -> phone ----------------------------------------------

// relayPathAllowed is the allowlist for paths dsh may reach on the phone.
func relayPathAllowed(p string) bool {
	return p == "/chat" || strings.HasPrefix(p, "/chat/") ||
		p == "/kirino/dsh" || strings.HasPrefix(p, "/kirino/")
}

var hopByHopHeaders = map[string]bool{
	"Connection":          true,
	"Keep-Alive":          true,
	"Proxy-Connection":    true,
	"Proxy-Authenticate":  true,
	"Proxy-Authorization": true,
	"Te":                  true,
	"Trailer":             true,
	"Transfer-Encoding":   true,
	"Upgrade":             true,
}

func isHopByHop(name string) bool {
	return hopByHopHeaders[http.CanonicalHeaderKey(name)]
}

// singleValueHeaders joins multi-value headers with ", " and drops hop-by-hop ones.
func singleValueHeaders(h http.Header) map[string]string {
	out := make(map[string]string, len(h))
	for name, values := range h {
		if isHopByHop(name) {
			continue
		}
		out[name] = strings.Join(values, ", ")
	}
	return out
}

func writeRelayError(w http.ResponseWriter, status int, code string) {
	w.Header().Set("Content-Type", "application/json")
	w.WriteHeader(status)
	_ = json.NewEncoder(w).Encode(map[string]string{"error": code})
}

// ServeHTTP is the loopback relay listener: it forwards allowlisted requests
// to the phone and returns the phone's response verbatim (status/headers/body).
func (r *mcpRelay) ServeHTTP(w http.ResponseWriter, req *http.Request) {
	// Browser-originated requests (Origin or Fetch Metadata present) are refused:
	// a web page must never reach the phone through the loopback relay.
	if req.Header.Get("Origin") != "" || req.Header.Get("Sec-Fetch-Site") != "" {
		writeRelayError(w, http.StatusForbidden, "phone_mcp_relay_cross_origin_forbidden")
		return
	}
	p := req.URL.Path
	if !relayPathAllowed(p) || !relayPathAllowed(path.Clean(p)) {
		writeRelayError(w, http.StatusForbidden, "phone_mcp_relay_path_forbidden")
		return
	}
	timeout := r.requestTimeout
	if timeout <= 0 {
		timeout = defaultRelayTimeout
	}
	ctx, cancel := context.WithTimeout(req.Context(), timeout)
	defer cancel()

	var body []byte
	if req.Body != nil {
		read, err := io.ReadAll(io.LimitReader(req.Body, maxRelayBody+1))
		if err != nil {
			writeRelayError(w, http.StatusBadRequest, "phone_mcp_relay_bad_request")
			return
		}
		if len(read) > maxRelayBody {
			writeRelayError(w, http.StatusRequestEntityTooLarge, "phone_mcp_relay_body_too_large")
			return
		}
		body = read
	}

	// One retry only covers the race where the snapshot connection was just
	// replaced by a reconnect before the request could register on it.
	var conn *relayConn
	var ch chan relayResponse
	var id string
	for attempt := 0; attempt < 2; attempt++ {
		conn = r.current()
		if conn == nil {
			writeRelayError(w, http.StatusServiceUnavailable, "phone_mcp_relay_offline")
			return
		}
		id = r.newID()
		ch = make(chan relayResponse, 1)
		if conn.addPending(id, ch) {
			break
		}
		conn = nil // closed between snapshot and registration; retry or fail below
	}
	if conn == nil {
		writeRelayError(w, http.StatusBadGateway, "phone_mcp_relay_disconnected")
		return
	}
	defer conn.removePending(id)

	frame := relayRequestFrame{
		Type:    "http_req",
		ID:      id,
		Method:  req.Method,
		Path:    p,
		Query:   req.URL.RawQuery,
		Headers: singleValueHeaders(req.Header),
		BodyB64: base64.StdEncoding.EncodeToString(body),
	}
	if err := conn.writeJSON(frame); err != nil {
		writeRelayError(w, http.StatusBadGateway, "phone_mcp_relay_disconnected")
		return
	}

	select {
	case <-ctx.Done():
		writeRelayError(w, http.StatusGatewayTimeout, "phone_mcp_relay_timeout")
	case resp := <-ch:
		if resp.isErr {
			msg := resp.errMsg
			if msg == "" {
				msg = "phone_mcp_relay_error"
			}
			writeRelayError(w, http.StatusBadGateway, msg)
			return
		}
		if resp.status < 100 || resp.status > 999 {
			writeRelayError(w, http.StatusBadGateway, "phone_mcp_relay_bad_response")
			return
		}
		for name, value := range resp.headers {
			// Content-Length is recomputed by net/http from the body written;
			// a stale phone value would corrupt the local response.
			if isHopByHop(name) || strings.EqualFold(name, "Content-Length") {
				continue
			}
			w.Header().Set(name, value)
		}
		w.WriteHeader(resp.status)
		if len(resp.body) > 0 {
			_, _ = w.Write(resp.body)
		}
	}
}
