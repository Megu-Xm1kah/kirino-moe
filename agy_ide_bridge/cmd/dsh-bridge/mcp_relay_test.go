package main

import (
	"bytes"
	"encoding/base64"
	"encoding/json"
	"fmt"
	"io"
	"net/http"
	"net/http/httptest"
	"strings"
	"sync"
	"testing"
	"time"

	"github.com/gorilla/websocket"

	"gemini-server/pkg/dsh"
)

type relayTestEnv struct {
	relay   *mcpRelay
	cfg     config
	mainURL string // dsh-bridge (WS endpoint + status), authenticated
	local   string // loopback relay listener (the handler dsh calls)
}

func newRelayTestEnv(t *testing.T) *relayTestEnv {
	return newRelayTestEnvOpts(t, time.Hour, 10*time.Second)
}

func newRelayTestEnvOpts(t *testing.T, pingInterval, requestTimeout time.Duration) *relayTestEnv {
	t.Helper()
	t.Setenv("PATH", "")
	home := t.TempDir()
	cfg := config{
		host: "127.0.0.1", port: 4196, token: testToken,
		home: home, workspace: home,
		mcpRelayHost: "127.0.0.1", mcpRelayPort: 8767,
	}
	relay := newMCPRelay(cfg)
	relay.pingInterval = pingInterval     // set before any server goroutine starts
	relay.requestTimeout = requestTimeout // ditto
	main := httptest.NewServer(newHandlerWithRelay(cfg, dsh.NewManager(home, home, ""), relay))
	t.Cleanup(main.Close)
	local := httptest.NewServer(relay)
	t.Cleanup(local.Close)
	return &relayTestEnv{relay: relay, cfg: cfg, mainURL: main.URL, local: local.URL}
}

// fakePhone is the phone app's side of the relay WebSocket.
type fakePhone struct {
	conn    *websocket.Conn
	writeMu sync.Mutex
}

func dialPhone(t *testing.T, env *relayTestEnv) *fakePhone {
	t.Helper()
	hdr := http.Header{}
	hdr.Set("Authorization", "Bearer "+testToken)
	conn, resp, err := websocket.DefaultDialer.Dial(wsTestURL(env)+"api/dsh/mcp-relay", hdr)
	if err != nil {
		status := 0
		if resp != nil {
			status = resp.StatusCode
		}
		t.Fatalf("dial relay ws: %v (status %d)", err, status)
	}
	t.Cleanup(func() { _ = conn.Close() })
	return &fakePhone{conn: conn}
}

func wsTestURL(env *relayTestEnv) string {
	return "ws" + strings.TrimPrefix(env.mainURL, "http") + "/"
}

func (p *fakePhone) send(v interface{}) {
	payload, err := json.Marshal(v)
	if err != nil {
		panic(err)
	}
	p.writeMu.Lock()
	defer p.writeMu.Unlock()
	_ = p.conn.SetWriteDeadline(time.Now().Add(5 * time.Second))
	_ = p.conn.WriteMessage(websocket.TextMessage, payload)
	_ = p.conn.SetWriteDeadline(time.Time{})
}

func (p *fakePhone) writeControl(messageType int, data []byte) error {
	p.writeMu.Lock()
	defer p.writeMu.Unlock()
	return p.conn.WriteControl(messageType, data, time.Now().Add(5*time.Second))
}

// serveLoop reads http_req frames and answers each with responder's frame
// (nil = stay silent). responder may itself spawn goroutines to answer
// out of order; send is mutex-serialized.
func (p *fakePhone) serveLoop(responder func(relayRequestFrame) *relayResponseFrame) {
	go func() {
		for {
			_, data, err := p.conn.ReadMessage()
			if err != nil {
				return
			}
			var frame relayRequestFrame
			if json.Unmarshal(data, &frame) != nil || frame.Type != "http_req" {
				continue
			}
			if rf := responder(frame); rf != nil {
				p.send(rf)
			}
		}
	}()
}

func (p *fakePhone) readFrame(timeout time.Duration) (relayRequestFrame, error) {
	_ = p.conn.SetReadDeadline(time.Now().Add(timeout))
	defer func() { _ = p.conn.SetReadDeadline(time.Time{}) }()
	_, data, err := p.conn.ReadMessage()
	if err != nil {
		return relayRequestFrame{}, err
	}
	var frame relayRequestFrame
	if err := json.Unmarshal(data, &frame); err != nil {
		return relayRequestFrame{}, err
	}
	return frame, nil
}

// localCall POSTs to the loopback relay listener.
func localCall(t *testing.T, env *relayTestEnv, path string, body []byte, headers map[string]string) (int, http.Header, []byte) {
	t.Helper()
	req, err := http.NewRequest(http.MethodPost, env.local+path, bytes.NewReader(body))
	if err != nil {
		t.Fatal(err)
	}
	for k, v := range headers {
		req.Header.Set(k, v)
	}
	client := &http.Client{Timeout: 15 * time.Second}
	resp, err := client.Do(req)
	if err != nil {
		t.Fatalf("POST %s: %v", path, err)
	}
	defer resp.Body.Close()
	data, err := io.ReadAll(resp.Body)
	if err != nil {
		t.Fatal(err)
	}
	return resp.StatusCode, resp.Header, data
}

func relayStatus(t *testing.T, env *relayTestEnv, authed bool) (int, map[string]interface{}) {
	t.Helper()
	req, err := http.NewRequest(http.MethodGet, env.mainURL+"/api/dsh/mcp-relay/status", nil)
	if err != nil {
		t.Fatal(err)
	}
	if authed {
		req.Header.Set("Authorization", "Bearer "+testToken)
	}
	resp, err := http.DefaultClient.Do(req)
	if err != nil {
		t.Fatal(err)
	}
	defer resp.Body.Close()
	var body map[string]interface{}
	_ = json.NewDecoder(resp.Body).Decode(&body)
	return resp.StatusCode, body
}

func waitForStatus(t *testing.T, env *relayTestEnv, connected bool) map[string]interface{} {
	t.Helper()
	deadline := time.Now().Add(3 * time.Second)
	for {
		code, body := relayStatus(t, env, true)
		if code == http.StatusOK && body["connected"] == connected {
			return body
		}
		if time.Now().After(deadline) {
			t.Fatalf("status never became connected=%v (last %d %v)", connected, code, body)
		}
		time.Sleep(20 * time.Millisecond)
	}
}

func b64(s string) string { return base64.StdEncoding.EncodeToString([]byte(s)) }

func TestRelayOffline503(t *testing.T) {
	env := newRelayTestEnv(t)
	code, _, body := localCall(t, env, "/kirino/dsh", []byte(`{"jsonrpc":"2.0"}`), nil)
	if code != http.StatusServiceUnavailable {
		t.Fatalf("offline status = %d, want 503 (%s)", code, body)
	}
	if !strings.Contains(string(body), "phone_mcp_relay_offline") {
		t.Fatalf("offline body = %s", body)
	}
	code, _, _ = func() (int, http.Header, []byte) {
		req, _ := http.NewRequest(http.MethodGet, env.local+"/chat", nil)
		resp, err := http.DefaultClient.Do(req)
		if err != nil {
			t.Fatal(err)
		}
		defer resp.Body.Close()
		data, _ := io.ReadAll(resp.Body)
		return resp.StatusCode, resp.Header, data
	}()
	if code != http.StatusServiceUnavailable {
		t.Fatalf("offline GET /chat = %d, want 503", code)
	}
}

func TestRelayDisallowedPath403(t *testing.T) {
	env := newRelayTestEnv(t)
	phone := dialPhone(t, env)
	var hits atomicInt32
	phone.serveLoop(func(relayRequestFrame) *relayResponseFrame {
		hits.add(1)
		return &relayResponseFrame{Type: "http_res", Status: 200, BodyB64: b64("should not happen")}
	})
	for _, p := range []string{"/etc/passwd", "/api/dsh/status", "/kirino", "/chatx", "/kirino/../etc/passwd", "/"} {
		code, _, body := localCall(t, env, p, []byte("x"), nil)
		if code != http.StatusForbidden {
			t.Errorf("POST %s = %d, want 403 (%s)", p, code, body)
		}
	}
	if n := hits.get(); n != 0 {
		t.Fatalf("phone was called %d times for disallowed paths", n)
	}
}

func TestRelayRoundTrip(t *testing.T) {
	env := newRelayTestEnv(t)
	phone := dialPhone(t, env)
	got := make(chan relayRequestFrame, 4)
	phone.serveLoop(func(frame relayRequestFrame) *relayResponseFrame {
		got <- frame
		return &relayResponseFrame{
			Type:   "http_res",
			ID:     frame.ID,
			Status: 201,
			Headers: map[string]string{
				"Content-Type": "application/json",
				"X-Phone":      "kirino",
			},
			BodyB64: b64(`{"from":"phone","echo":` + string(mustB64Decode(frame.BodyB64)) + `}`),
		}
	})

	for _, tc := range []struct {
		path string
		body string
	}{
		{"/kirino/dsh?foo=bar&x=1", `{"jsonrpc":"2.0","method":"ping"}`},
		{"/chat", "hello chat"},
		{"/kirino/dsh/extra", "nested"},
		{"/chat/session-1", "chat subpath"},
	} {
		code, header, body := localCall(t, env, tc.path, []byte(tc.body), map[string]string{
			"Content-Type": "application/json",
			"X-Multi":      "a, b",
		})
		var frame relayRequestFrame
		select {
		case frame = <-got:
		case <-time.After(3 * time.Second):
			t.Fatalf("%s: phone never received the request", tc.path)
		}
		if frame.Type != "http_req" || frame.ID == "" {
			t.Errorf("%s: frame = %+v", tc.path, frame)
		}
		if frame.Method != http.MethodPost {
			t.Errorf("%s: method = %q, want POST", tc.path, frame.Method)
		}
		wantPath := tc.path
		if i := strings.Index(wantPath, "?"); i >= 0 {
			wantPath = wantPath[:i]
			if frame.Query != "foo=bar&x=1" {
				t.Errorf("%s: query = %q, want foo=bar&x=1", tc.path, frame.Query)
			}
		}
		if frame.Path != wantPath {
			t.Errorf("%s: path = %q, want %q", tc.path, frame.Path, wantPath)
		}
		if frame.Headers["Content-Type"] != "application/json" || frame.Headers["X-Multi"] != "a, b" {
			t.Errorf("%s: headers = %v", tc.path, frame.Headers)
		}
		if decoded := mustB64DecodeRaw(frame.BodyB64); string(decoded) != tc.body {
			t.Errorf("%s: body = %q, want %q", tc.path, decoded, tc.body)
		}
		if code != 201 {
			t.Fatalf("%s: caller status = %d, want 201 (%s)", tc.path, code, body)
		}
		if header.Get("X-Phone") != "kirino" || !strings.Contains(header.Get("Content-Type"), "application/json") {
			t.Errorf("%s: caller headers = %v", tc.path, header)
		}
		if !strings.Contains(string(body), `"from":"phone"`) {
			t.Errorf("%s: caller body = %s", tc.path, body)
		}
	}
}

func mustB64Decode(s string) []byte {
	b, err := base64.StdEncoding.DecodeString(s)
	if err != nil {
		panic(err)
	}
	// echo bodies that are JSON objects stay valid; plain text becomes "echo":"raw"
	if len(b) > 0 && b[0] == '{' {
		return b
	}
	return []byte(strconvQuote(string(b)))
}

func strconvQuote(s string) string {
	q, _ := json.Marshal(s)
	return string(q)
}

func TestRelayConcurrentMultiplex(t *testing.T) {
	env := newRelayTestEnv(t)
	phone := dialPhone(t, env)
	const n = 12
	phone.serveLoop(func(frame relayRequestFrame) *relayResponseFrame {
		go func(f relayRequestFrame) {
			body := string(mustB64DecodeRaw(f.BodyB64))
			var idx int
			_, _ = fmt.Sscanf(body, "req-%d", &idx)
			// answer in reverse order so responses interleave out of order
			time.Sleep(time.Duration(n-idx) * 15 * time.Millisecond)
			phone.send(relayResponseFrame{
				Type:    "http_res",
				ID:      f.ID,
				Status:  200,
				Headers: map[string]string{"X-Req": body},
				BodyB64: b64("resp:" + body),
			})
		}(frame)
		return nil
	})

	results := make(chan string, n)
	for i := 0; i < n; i++ {
		go func(i int) {
			body := fmt.Sprintf("req-%02d", i)
			code, header, respBody := localCall(t, env, "/kirino/dsh", []byte(body), nil)
			if code != 200 || string(respBody) != "resp:"+body || header.Get("X-Req") != body {
				results <- fmt.Sprintf("req-%02d: code=%d body=%q x-req=%q", i, code, respBody, header.Get("X-Req"))
				return
			}
			results <- "ok"
		}(i)
	}
	for i := 0; i < n; i++ {
		select {
		case r := <-results:
			if r != "ok" {
				t.Fatal(r)
			}
		case <-time.After(10 * time.Second):
			t.Fatal("concurrent calls did not all resolve")
		}
	}
}

func mustB64DecodeRaw(s string) []byte {
	b, err := base64.StdEncoding.DecodeString(s)
	if err != nil {
		panic(err)
	}
	return b
}

func TestRelayMidFlightDisconnectFails502(t *testing.T) {
	env := newRelayTestEnv(t)
	phone := dialPhone(t, env)
	got := make(chan relayRequestFrame, 1)
	go func() {
		frame, err := phone.readFrame(5 * time.Second)
		if err == nil {
			got <- frame
		}
	}()

	type result struct {
		code int
		body []byte
	}
	resultCh := make(chan result, 1)
	go func() {
		code, _, body := localCall(t, env, "/kirino/dsh", []byte("in flight"), nil)
		resultCh <- result{code, body}
	}()

	select {
	case <-got:
	case <-time.After(5 * time.Second):
		t.Fatal("phone never received the in-flight request")
	}
	_ = phone.conn.Close() // disconnect without responding

	select {
	case r := <-resultCh:
		if r.code != http.StatusBadGateway {
			t.Fatalf("mid-flight disconnect caller = %d, want 502 (%s)", r.code, r.body)
		}
	case <-time.After(5 * time.Second):
		t.Fatal("pending request was not failed after disconnect")
	}
}

func TestRelayHTTPErrorFrame502(t *testing.T) {
	env := newRelayTestEnv(t)
	phone := dialPhone(t, env)
	phone.serveLoop(func(frame relayRequestFrame) *relayResponseFrame {
		return &relayResponseFrame{Type: "http_err", ID: frame.ID, Error: "phone boom"}
	})
	code, _, body := localCall(t, env, "/chat", []byte("x"), nil)
	if code != http.StatusBadGateway || !strings.Contains(string(body), "phone boom") {
		t.Fatalf("http_err caller = %d (%s), want 502 with the phone error", code, body)
	}
}

func TestRelayReconnectReplacesAndStatus(t *testing.T) {
	env := newRelayTestEnv(t)

	if code, _ := relayStatus(t, env, false); code != http.StatusUnauthorized {
		t.Fatalf("unauthenticated status = %d, want 401", code)
	}
	body := waitForStatus(t, env, false)
	if body["host"] != "127.0.0.1" || body["port"] != float64(8767) {
		t.Fatalf("status host/port = %v/%v, want 127.0.0.1/8767", body["host"], body["port"])
	}
	// unauthenticated WS upgrade is rejected too
	hdr := http.Header{}
	hdr.Set("Authorization", "Bearer wrong")
	if _, resp, err := websocket.DefaultDialer.Dial(wsTestURL(env)+"api/dsh/mcp-relay", hdr); err == nil || resp == nil || resp.StatusCode != http.StatusUnauthorized {
		t.Fatalf("unauthenticated ws dial err=%v resp=%v, want 401", err, resp)
	}

	phone1 := dialPhone(t, env)
	waitForStatus(t, env, true)

	phone2 := dialPhone(t, env)
	// the server closes phone1's socket when phone2 replaces it
	_ = phone1.conn.SetReadDeadline(time.Now().Add(3 * time.Second))
	if _, _, err := phone1.conn.ReadMessage(); err == nil {
		t.Fatal("replaced phone1 connection was not closed by the server")
	}
	waitForStatus(t, env, true)

	// the replacement connection serves calls
	phone2.serveLoop(func(frame relayRequestFrame) *relayResponseFrame {
		return &relayResponseFrame{Type: "http_res", ID: frame.ID, Status: 200, BodyB64: b64("via phone2")}
	})
	code, _, respBody := localCall(t, env, "/chat", []byte("x"), nil)
	if code != 200 || string(respBody) != "via phone2" {
		t.Fatalf("call via replacement phone = %d (%s)", code, respBody)
	}

	_ = phone2.conn.Close()
	waitForStatus(t, env, false)
}

func TestRelayJSONPingPong(t *testing.T) {
	env := newRelayTestEnv(t)
	phone := dialPhone(t, env)
	phone.send(relayPingFrame{Type: "ping"})
	_ = phone.conn.SetReadDeadline(time.Now().Add(3 * time.Second))
	_, data, err := phone.conn.ReadMessage()
	if err != nil {
		t.Fatal(err)
	}
	var frame relayPingFrame
	if err := json.Unmarshal(data, &frame); err != nil || frame.Type != "pong" {
		t.Fatalf("expected pong, got %s (%v)", data, err)
	}
}

func TestRelayProtocolPing(t *testing.T) {
	env := newRelayTestEnvOpts(t, 50*time.Millisecond, 10*time.Second)
	phone := dialPhone(t, env)
	seen := make(chan struct{}, 10)
	phone.conn.SetPingHandler(func(appData string) error {
		seen <- struct{}{}
		return phone.writeControl(websocket.PongMessage, []byte(appData))
	})
	// gorilla only invokes the ping handler while reading; drain messages.
	go func() {
		for {
			if _, _, err := phone.conn.ReadMessage(); err != nil {
				return
			}
		}
	}()
	select {
	case <-seen:
	case <-time.After(3 * time.Second):
		t.Fatal("no protocol ping frame received from the relay")
	}
}

func TestRelayTimeout504(t *testing.T) {
	env := newRelayTestEnvOpts(t, time.Hour, 200*time.Millisecond)
	phone := dialPhone(t, env)
	phone.serveLoop(func(relayRequestFrame) *relayResponseFrame { return nil }) // never answers
	code, _, body := localCall(t, env, "/kirino/dsh", []byte("slow"), nil)
	if code != http.StatusGatewayTimeout {
		t.Fatalf("timeout caller = %d, want 504 (%s)", code, body)
	}
}

func TestRelayBodyTooLarge413(t *testing.T) {
	env := newRelayTestEnv(t)
	big := bytes.Repeat([]byte("a"), maxRelayBody+1)
	code, _, _ := localCall(t, env, "/kirino/dsh", big, nil)
	if code != http.StatusRequestEntityTooLarge {
		t.Fatalf("oversized body = %d, want 413", code)
	}
}

func TestSingleValueHeadersStripsHopByHop(t *testing.T) {
	h := http.Header{
		"Connection":        {"keep-alive"},
		"Transfer-Encoding": {"chunked"},
		"Upgrade":           {"websocket"},
		"X-Multi":           {"a", "b"},
		"Content-Type":      {"application/json"},
	}
	out := singleValueHeaders(h)
	if len(out) != 2 || out["X-Multi"] != "a, b" || out["Content-Type"] != "application/json" {
		t.Fatalf("singleValueHeaders = %v", out)
	}
}

func TestParseConfigRelayFlags(t *testing.T) {
	env := func(m map[string]string) func(string) string {
		return func(k string) string { return m[k] }
	}
	cfg, err := parseConfig(nil, env(map[string]string{"DSH_BRIDGE_TOKEN": "t", "HOME": "/home/x"}))
	if err != nil {
		t.Fatal(err)
	}
	if cfg.mcpRelayHost != "127.0.0.1" || cfg.mcpRelayPort != 8767 {
		t.Fatalf("relay defaults = %q:%d, want 127.0.0.1:8767", cfg.mcpRelayHost, cfg.mcpRelayPort)
	}
	cfg, err = parseConfig(nil, env(map[string]string{
		"DSH_BRIDGE_TOKEN": "t", "HOME": "/home/x",
		"DSH_MCP_RELAY_HOST": "0.0.0.0", "DSH_MCP_RELAY_PORT": "9999",
	}))
	if err != nil {
		t.Fatal(err)
	}
	if cfg.mcpRelayHost != "0.0.0.0" || cfg.mcpRelayPort != 9999 {
		t.Fatalf("relay env = %q:%d", cfg.mcpRelayHost, cfg.mcpRelayPort)
	}
	cfg, err = parseConfig(
		[]string{"--mcp-relay-host=127.0.0.2", "--mcp-relay-port", "0"},
		env(map[string]string{"DSH_BRIDGE_TOKEN": "t", "HOME": "/home/x"}),
	)
	if err != nil {
		t.Fatal(err)
	}
	if cfg.mcpRelayHost != "127.0.0.2" || cfg.mcpRelayPort != 0 {
		t.Fatalf("relay flags = %q:%d, want 127.0.0.2:0 (disabled)", cfg.mcpRelayHost, cfg.mcpRelayPort)
	}
	if _, err := parseConfig([]string{"--mcp-relay-port=99999"}, env(map[string]string{"DSH_BRIDGE_TOKEN": "t"})); err == nil {
		t.Fatal("out-of-range relay port must be refused")
	}
	if _, err := parseConfig([]string{"--mcp-relay-port=-1"}, env(map[string]string{"DSH_BRIDGE_TOKEN": "t"})); err == nil {
		t.Fatal("negative relay port must be refused")
	}
}

// atomicInt32 is a tiny mutex-guarded counter for the disallowed-path test.
type atomicInt32 struct {
	mu sync.Mutex
	n  int32
}

func (a *atomicInt32) add(d int32) { a.mu.Lock(); a.n += d; a.mu.Unlock() }
func (a *atomicInt32) get() int32  { a.mu.Lock(); defer a.mu.Unlock(); return a.n }
