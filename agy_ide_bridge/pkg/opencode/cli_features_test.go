package opencode

import (
	"context"
	"encoding/json"
	"net"
	"net/http"
	"net/http/httptest"
	"os/exec"
	"strings"
	"sync/atomic"
	"testing"
)

func featureRequest(t *testing.T, m *Manager, path, body string, status int) map[string]any {
	t.Helper()
	method := "POST"
	if body == "GET" {
		method = "GET"
		body = ""
	}
	w := httptest.NewRecorder()
	m.ServeHTTP(w, httptest.NewRequest(method, "/api/opencode/"+path, strings.NewReader(body)))
	var res map[string]any
	if w.Code != status || json.Unmarshal(w.Body.Bytes(), &res) != nil || res["success"] != (status == 200) {
		t.Fatalf("%s: %d %s", path, w.Code, w.Body.String())
	}
	return res
}

func TestFeatureOffline(t *testing.T) {
	var got string
	m := &Manager{featureCLI: func(ctx context.Context, args ...string) (string, error) {
		got = strings.Join(args, " ")
		if args[0] == "stats" {
			return "{\"count\":7}", nil
		}
		return "one\n\n two", nil
	}}
	if featureRequest(t, m, "reload", "", 200)["reloaded"] != false {
		t.Fatal("unexpected reload")
	}
	for _, tc := range []struct{ path, body, want string }{
		{"plugins", "GET", "plugin list"},
		{"plugins/add", "{\"pkg\":\"@org/pkg@1\"}", "plugin add @org/pkg@1"},
		{"plugins/remove", "{\"pkg\":\"pkg\"}", "plugin remove pkg"},
		{"plugins/check", "", "plugin check"},
		{"plugins/update", "{}", "plugin update"},
		{"machines", "GET", "machine list"},
		{"machines/add", "{\"name\":\"lab-1\"}", "machine add lab-1"},
		{"machines/remove", "{\"name\":\"lab-1\"}", "machine remove lab-1"},
		{"machines/update", "", "machine update"},
		{"machines/update", "{\"name\":\"lab\"}", "machine update lab"},
		{"pair", "{\"remote\":true}", "pair --remote --yes"},
		{"pair", "{\"url\":\"https://example.org\",\"remote\":true}", "pair --url https://example.org"},
		{"stats?days=0&project=.", "GET", "stats --json --full --standalone --days 0 --project ."},
	} {
		got = ""
		res := featureRequest(t, m, tc.path, tc.body, 200)
		if got != tc.want {
			t.Errorf("got %q want %q", got, tc.want)
		}
		switch tc.path {
		case "plugins", "machines":
			if len(res[tc.path].([]any)) != 2 {
				t.Fatal(res)
			}
		}
		if strings.HasPrefix(tc.path, "stats") && (res["source"] != "cli" || res["data"].(map[string]any)["count"] != float64(7)) {
			t.Fatal(res)
		}
	}
}

func TestFeatureValidation(t *testing.T) {
	m := &Manager{featureCLI: func(context.Context, ...string) (string, error) { t.Fatal("unexpected command"); return "", nil }}
	for _, tc := range []struct{ path, body string }{
		{"plugins/add", "{}"}, {"plugins/remove", "{\"pkg\":\"--help\"}"}, {"plugins/update", "{\"pkg\":\"a b\"}"}, {"plugins/add", "{\"pkg\":\"x\\u0000\"}"},
		{"machines/add", "{\"name\":\"../x\"}"}, {"machines/update", "{\"name\":\"--all\"}"}, {"machines/remove", "{}"},
		{"pair", "{\"url\":\"file:///x\"}"}, {"pair", "{\"url\":\"http://x\\n--remote\"}"},
		{"stats?days=-1", "GET"}, {"stats?days=x", "GET"}, {"stats?project=--help", "GET"},
	} {
		featureRequest(t, m, tc.path, tc.body, 400)
	}
	featureRequest(t, m, "reload", "GET", 405)
}

func TestFeatureLive(t *testing.T) {
	var reloads atomic.Int32
	s := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if u, p, _ := r.BasicAuth(); u != "opencode" || p != "test" {
			t.Error("bad auth")
		}
		switch r.Method + " " + r.URL.Path {
		case "POST /api/location/reload":
			reloads.Add(1)
		case "GET /api/experimental/session/stats":
			q := r.URL.Query()
			if q.Get("from") == "" || q.Get("project") != "a&b" {
				t.Error(q)
			}
			w.Write([]byte("{\"count\":3}"))
		default:
			t.Error(r.URL.Path)
		}
	}))
	defer s.Close()
	m := &Manager{cmd: &exec.Cmd{}, exited: make(chan struct{}), password: "test", port: s.Listener.Addr().(*net.TCPAddr).Port}
	m.featureCLI = func(ctx context.Context, args ...string) (string, error) {
		switch strings.Join(args, " ") {
		case "plugin update foo":
			return "ok", nil
		case "pair --server " + s.URL:
			return "browser https://example.org/a\napp http://localhost/b", nil
		default:
			t.Fatal(args)
			return "", nil
		}
	}
	if featureRequest(t, m, "reload", "", 200)["reloaded"] != true {
		t.Fatal("missing reload")
	}
	featureRequest(t, m, "plugins/update", "{\"pkg\":\"foo\"}", 200)
	if reloads.Load() != 2 {
		t.Fatal(reloads.Load())
	}
	if len(featureRequest(t, m, "pair", "{}", 200)["links"].([]any)) != 2 {
		t.Fatal("links")
	}
	if featureRequest(t, m, "stats?days=3&project=a%26b", "GET", 200)["source"] != "server" {
		t.Fatal("source")
	}
}
