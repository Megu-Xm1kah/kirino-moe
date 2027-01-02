package hub

import (
	"bytes"
	"encoding/json"
	"fmt"
	"io"
	"net"
	"net/http"
	"net/http/cookiejar"
	"net/http/httptest"
	"net/url"
	"strings"
	"testing"

	"github.com/gorilla/websocket"

	"gemini-server/pkg/security"
)

const testCsrf = "11111111-2222-3333-4444-555555555555"

// fakeHub acts like a patched agy hub: it answers only requests carrying the framed header with the real value.
func fakeHub(t *testing.T, framed string) (port string, seen chan string) {
	seen = make(chan string, 16)
	up := websocket.Upgrader{CheckOrigin: func(*http.Request) bool { return true }}
	mux := http.NewServeMux()
	mux.HandleFunc("/connect-websocket", func(w http.ResponseWriter, r *http.Request) {
		seen <- "ws-origin=" + r.Header.Get("Origin")
		c, err := up.Upgrade(w, r, nil)
		if err != nil {
			return
		}
		defer c.Close()
		for {
			kind, msg, err := c.ReadMessage()
			if err != nil {
				return
			}
			_ = c.WriteMessage(kind, msg)
		}
	})
	mux.HandleFunc("/", func(w http.ResponseWriter, r *http.Request) {
		if r.URL.Path == "/" {
			w.Header().Set("Content-Type", "text/html; charset=utf-8")
			w.Header().Set(security.DefaultHeader, testCsrf)
			fmt.Fprintf(w, `<script>window.__APP_CONFIG__ = {"productName":"x","csrfToken":"%s"};</script>`, testCsrf)
			return
		}
		if r.URL.Path == "/static/artifacts/a.png" {
			seen <- "csrf-query=" + r.URL.Query().Get("csrf")
			return
		}
		if r.Header.Get(framed) != testCsrf || r.Header.Get(security.DefaultHeader) != "" {
			http.Error(w, "missing CSRF token", http.StatusUnauthorized)
			return
		}
		if strings.Contains(r.Header.Get("Cookie"), webCookieName) {
			http.Error(w, "proxy cookie leaked", http.StatusBadRequest)
			return
		}
		seen <- "origin=" + r.Header.Get("Origin")
		_, _ = w.Write([]byte("rpc ok"))
	})
	l, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	srv := &http.Server{Handler: mux}
	go srv.Serve(l)
	t.Cleanup(func() { srv.Close() })
	return fmt.Sprint(l.Addr().(*net.TCPAddr).Port), seen
}

func TestWebProxy(t *testing.T) {
	secToken := "abcdefghijkl"
	framed := security.BuildFramedHeader(secToken)
	hubPort, seen := fakeHub(t, framed)

	mgr := NewHubManager(hubPort, t.TempDir(), t.TempDir(), secToken, "/nonexistent/agy")
	mgr.csrfToken = testCsrf
	dir := t.TempDir()
	p := NewWebProxy(dir)
	p.Attach(mgr)
	defer p.Close()

	api := func(method, path, body string) map[string]interface{} {
		rec := httptest.NewRecorder()
		p.ServeHTTP(rec, httptest.NewRequest(method, path, strings.NewReader(body)))
		var out map[string]interface{}
		if err := json.Unmarshal(rec.Body.Bytes(), &out); err != nil {
			t.Fatalf("%s %s: %v (%s)", method, path, err, rec.Body.String())
		}
		return out
	}

	if out := api("GET", "/api/agy/web?cascade=abc", ""); out["success"] != false || out["web_enabled"] != false {
		t.Fatalf("off: %v", out)
	}
	if out := api("POST", "/api/agy/web/settings", `{"enabled":true}`); out["success"] != true {
		t.Fatalf("enable: %v", out)
	}
	if out := api("GET", "/api/agy/web?cascade=../x", ""); out["success"] != false {
		t.Fatalf("bad id accepted: %v", out)
	}
	out := api("GET", "/api/agy/web?cascade=abc-123", "")
	if out["success"] != true {
		t.Fatalf("link: %v", out)
	}
	link := out["url"].(string)
	base := fmt.Sprintf("http://127.0.0.1:%d", int(out["port"].(float64)))

	plain := &http.Client{}
	// no cookie: refused, nothing reaches the hub
	if resp, err := plain.Get(base + "/"); err != nil || resp.StatusCode != http.StatusUnauthorized {
		t.Fatalf("no cookie: %v %v", resp, err)
	}
	// wrong Host (DNS rebinding)
	req, _ := http.NewRequest("GET", base+"/", nil)
	req.Host = "evil.example:80"
	if resp, err := plain.Do(req); err != nil || resp.StatusCode != http.StatusForbidden {
		t.Fatalf("bad host: %v %v", resp, err)
	}

	jar, _ := cookiejar.New(nil)
	c := &http.Client{Jar: jar}
	resp, err := c.Get(link)
	if err != nil {
		t.Fatal(err)
	}
	body, _ := io.ReadAll(resp.Body)
	if resp.StatusCode != 200 || !strings.Contains(string(body), `location.replace("/c/abc-123")`) {
		t.Fatalf("login: %d %s", resp.StatusCode, body)
	}
	// the link works once
	if resp, _ := plain.Get(link); resp.StatusCode != http.StatusUnauthorized {
		t.Fatalf("second use of the link: %d", resp.StatusCode)
	}

	// the page: placeholder instead of the real value, no CSRF response header
	resp, err = c.Get(base + "/")
	if err != nil {
		t.Fatal(err)
	}
	body, _ = io.ReadAll(resp.Body)
	if strings.Contains(string(body), testCsrf) || !strings.Contains(string(body), webPlaceholder) || resp.Header.Get(security.DefaultHeader) != "" {
		t.Fatalf("page leaks the token: %s %v", body, resp.Header)
	}

	// an RPC with the web UI's header and the placeholder reaches the hub renamed, Origin rewritten
	req, _ = http.NewRequest("POST", base+"/exa.language_server_pb.LanguageServerService/Ping", strings.NewReader("{}"))
	req.Header.Set(security.DefaultHeader, webPlaceholder)
	req.Header.Set("Origin", base)
	resp, err = c.Do(req)
	if err != nil {
		t.Fatal(err)
	}
	body, _ = io.ReadAll(resp.Body)
	if resp.StatusCode != 200 || string(body) != "rpc ok" {
		t.Fatalf("rpc: %d %s", resp.StatusCode, body)
	}
	if got := <-seen; got != "origin=http://127.0.0.1:"+hubPort {
		t.Fatalf("origin at hub: %s", got)
	}
	// another site's Origin
	req, _ = http.NewRequest("POST", base+"/x", strings.NewReader("{}"))
	req.Header.Set("Origin", "https://evil.example")
	if resp, _ := c.Do(req); resp.StatusCode != http.StatusForbidden {
		t.Fatalf("foreign origin: %d", resp.StatusCode)
	}

	// artifact link with the placeholder in the query
	if _, err := c.Get(base + "/static/artifacts/a.png?csrf=" + webPlaceholder); err != nil {
		t.Fatal(err)
	}
	if got := <-seen; got != "csrf-query="+testCsrf {
		t.Fatalf("artifact query: %s", got)
	}

	// WebSocket: the start frame's header renamed with the real value
	hdr := http.Header{"Origin": {base}}
	u := jar.Cookies(mustURL(base))
	for _, ck := range u {
		hdr.Add("Cookie", ck.Name+"="+ck.Value)
	}
	ws, _, err := websocket.DefaultDialer.Dial(strings.Replace(base, "http", "ws", 1)+"/connect-websocket", hdr)
	if err != nil {
		t.Fatal(err)
	}
	if got := <-seen; got != "ws-origin=http://127.0.0.1:"+hubPort {
		t.Fatalf("ws origin at hub: %s", got)
	}
	start := `{"id":1,"procedure":"/x/Y","headers":{"Content-Type":["application/json"],"x-codeium-csrf-token":["antigem-proxy"]},"payload":{"text":"headers <b>"}}`
	if err := ws.WriteMessage(websocket.TextMessage, []byte(start)); err != nil {
		t.Fatal(err)
	}
	_, echo, err := ws.ReadMessage()
	if err != nil {
		t.Fatal(err)
	}
	var frame struct {
		Headers map[string][]string `json:"headers"`
		Payload struct{ Text string } `json:"payload"`
	}
	if err := json.Unmarshal(echo, &frame); err != nil {
		t.Fatal(err)
	}
	if frame.Headers[framed][0] != testCsrf || frame.Headers[security.DefaultHeader] != nil || frame.Payload.Text != "headers <b>" {
		t.Fatalf("ws frame: %s", echo)
	}
	data := []byte(`{"id":1,"payload":{"a":1}}`)
	_ = ws.WriteMessage(websocket.TextMessage, data)
	if _, echo, _ = ws.ReadMessage(); !bytes.Equal(echo, data) {
		t.Fatalf("data frame changed: %s", echo)
	}

	// off: the socket and the port close, old cookies stop working
	if out := api("POST", "/api/agy/web/settings", `{"enabled":false}`); out["enabled"] != false {
		t.Fatalf("disable: %v", out)
	}
	if _, _, err := ws.ReadMessage(); err == nil {
		t.Fatal("socket still open after turning off")
	}
	if _, err := c.Get(base + "/"); err == nil {
		t.Fatal("proxy still listening after turning off")
	}
	_ = api("POST", "/api/agy/web/settings", `{"enabled":true}`)
	if resp, err := c.Get(base + "/"); err != nil || resp.StatusCode != http.StatusUnauthorized {
		t.Fatalf("old cookie after off/on: %v %v", resp, err)
	}
}

func mustURL(s string) *url.URL { u, _ := url.Parse(s); return u }
