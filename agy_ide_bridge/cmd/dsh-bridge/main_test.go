package main

import (
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"

	"gemini-server/pkg/dsh"
	"gemini-server/pkg/security"
)

const testToken = "test-token-1234567890" // deliberately not a 12-char bridge token

func testHandler(t *testing.T) http.Handler {
	t.Helper()
	// Installed() counts an external dsh on PATH; keep status deterministic.
	t.Setenv("PATH", "")
	home := t.TempDir()
	cfg := config{host: "127.0.0.1", port: 4196, token: testToken, home: home, workspace: home}
	return newHandler(cfg, dsh.NewManager(home, home, ""))
}

func do(h http.Handler, method, target string, headers map[string]string) *httptest.ResponseRecorder {
	req := httptest.NewRequest(method, target, nil)
	for k, v := range headers {
		req.Header.Set(k, v)
	}
	rec := httptest.NewRecorder()
	h.ServeHTTP(rec, req)
	return rec
}

func TestHealthWithoutAuth(t *testing.T) {
	rec := do(testHandler(t), http.MethodGet, "/health", nil)
	if rec.Code != http.StatusOK {
		t.Fatalf("health status = %d, want 200 (%s)", rec.Code, rec.Body.String())
	}
	body := rec.Body.String()
	if !strings.Contains(body, `"ok":true`) || !strings.Contains(body, `"service":"dsh-bridge"`) {
		t.Fatalf("health body = %s", body)
	}
	if strings.Contains(body, testToken) {
		t.Fatalf("health leaks the token: %s", body)
	}
}

func TestUnauthenticatedDSHRoutesRejected(t *testing.T) {
	h := testHandler(t)
	for _, tc := range []struct {
		name    string
		target  string
		headers map[string]string
	}{
		{"no credentials", "/api/dsh/status", nil},
		{"wrong bearer", "/api/dsh/status", map[string]string{"Authorization": "Bearer wrong"}},
		{"wrong x-dsh-token", "/api/dsh/status", map[string]string{"X-Dsh-Token": "wrong"}},
		{"wrong x-ag-token", "/api/dsh/status", map[string]string{"X-Ag-Token": "wrong"}},
		{"wrong framed header", "/api/dsh/status", map[string]string{"x-agwrongtoken0_9qx": "true"}},
		{"framed header without value", "/api/dsh/status", map[string]string{"x-ag" + testToken + "_9qx": ""}},
		{"wrong query token", "/api/dsh/status?token=wrong", nil},
		{"ws without credentials", "/api/dsh/ws", nil},
	} {
		rec := do(h, http.MethodGet, tc.target, tc.headers)
		if rec.Code != http.StatusUnauthorized {
			t.Errorf("%s: status = %d, want 401 (%s)", tc.name, rec.Code, rec.Body.String())
		}
	}
}

func TestAcceptedCredentialsReachManager(t *testing.T) {
	h := testHandler(t)
	for _, tc := range []struct {
		name    string
		target  string
		headers map[string]string
	}{
		{"bearer", "/api/dsh/status", map[string]string{"Authorization": "Bearer " + testToken}},
		{"bearer lowercase scheme", "/api/dsh/status", map[string]string{"Authorization": "bearer " + testToken}},
		{"x-dsh-token", "/api/dsh/status", map[string]string{"X-Dsh-Token": testToken}},
		{"x-ag-token value", "/api/dsh/status", map[string]string{"X-Ag-Token": testToken}},
		{"x-ag-token framed value", "/api/dsh/status", map[string]string{"X-Ag-Token": "x-ag" + testToken + "_9qx"}},
		{"framed header name (full token)", "/api/dsh/status", map[string]string{"x-ag" + testToken + "_9qx": "true"}},
		{"framed header name (bridge build)", "/api/dsh/status", map[string]string{security.BuildFramedHeader(testToken): "true"}},
		{"query token", "/api/dsh/status?token=" + testToken, nil},
	} {
		rec := do(h, http.MethodGet, tc.target, tc.headers)
		if rec.Code != http.StatusOK {
			t.Errorf("%s: status = %d, want 200 (%s)", tc.name, rec.Code, rec.Body.String())
			continue
		}
		if !strings.Contains(rec.Body.String(), `"pinned_version"`) && !strings.Contains(rec.Body.String(), `"success":true`) {
			t.Errorf("%s: body is not the dsh status: %s", tc.name, rec.Body.String())
		}
	}
}

func TestTwelveCharTokenFramedHeader(t *testing.T) {
	// The bridge's own tokens are 12 chars: BuildFramedHeader(token) is then exactly
	// x-ag<token>_9qx, and that header (value "true", as the app sends) must pass.
	home := t.TempDir()
	t.Setenv("PATH", "")
	cfg := config{host: "127.0.0.1", port: 4196, token: "abcdefghijkl", home: home, workspace: home}
	h := newHandler(cfg, dsh.NewManager(home, home, ""))
	rec := do(h, http.MethodGet, "/api/dsh/status", map[string]string{security.BuildFramedHeader("abcdefghijkl"): "true"})
	if rec.Code != http.StatusOK {
		t.Fatalf("12-char framed header: status = %d (%s)", rec.Code, rec.Body.String())
	}
}

// The WebSocket route is mounted: authenticated but not an upgrade, gorilla
// answers 400 (not 401/404), proving the request reached serveWS.
func TestWebSocketRouteWiring(t *testing.T) {
	h := testHandler(t)
	rec := do(h, http.MethodGet, "/api/dsh/ws?token="+testToken, nil)
	if rec.Code == http.StatusUnauthorized || rec.Code == http.StatusNotFound {
		t.Fatalf("ws with token: status = %d, want the manager's upgrade error", rec.Code)
	}
	rec = do(h, http.MethodGet, "/api/dsh/nope", map[string]string{"Authorization": "Bearer " + testToken})
	if rec.Code != http.StatusNotFound {
		t.Fatalf("unknown dsh route: status = %d, want 404 from the manager", rec.Code)
	}
}

func TestParseConfig(t *testing.T) {
	env := func(m map[string]string) func(string) string {
		return func(k string) string { return m[k] }
	}
	if _, err := parseConfig(nil, env(map[string]string{"HOME": "/home/test"})); err == nil {
		t.Fatal("empty token must be refused")
	}
	cfg, err := parseConfig(nil, env(map[string]string{
		"DSH_BRIDGE_TOKEN": "env-token", "HOME": "/home/test",
	}))
	if err != nil {
		t.Fatal(err)
	}
	if cfg.host != "127.0.0.1" || cfg.port != 4196 || cfg.token != "env-token" || cfg.home != "/home/test" {
		t.Fatalf("defaults: %+v", cfg)
	}
	if cfg.workspace != cfg.home {
		if _, err := parseConfig([]string{"--token=x"}, env(map[string]string{"HOME": "/home/test"})); err != nil {
			t.Fatal(err)
		}
		t.Fatalf("workspace should fall back to home (no /data/workspace): %+v", cfg)
	}
	cfg, err = parseConfig(
		[]string{"--host=0.0.0.0", "--port", "5001", "--token", "flag-token", "--home=/srv/home", "--workspace", "/srv/ws"},
		env(nil),
	)
	if err != nil {
		t.Fatal(err)
	}
	if cfg.host != "0.0.0.0" || cfg.port != 5001 || cfg.token != "flag-token" || cfg.home != "/srv/home" || cfg.workspace != "/srv/ws" {
		t.Fatalf("flags: %+v", cfg)
	}
	if _, err := parseConfig([]string{"--bogus=1"}, env(map[string]string{"DSH_BRIDGE_TOKEN": "x"})); err == nil {
		t.Fatal("unknown flag must be refused")
	}
	if _, err := parseConfig([]string{"--port=99999", "--token=x"}, env(nil)); err == nil {
		t.Fatal("out-of-range port must be refused")
	}
}
