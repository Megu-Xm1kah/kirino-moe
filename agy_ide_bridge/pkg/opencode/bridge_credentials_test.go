package opencode

import (
	"net/http"
	"net/http/httptest"
	"net/url"
	"os/exec"
	"strconv"
	"testing"
)

// The dsh-bridge credentials a remote client sends (X-Dsh-Token header, ?token=
// query parameter, Authorization bearer for the bridge) must never reach the
// OpenCode server the bridge proxies to: the proxy strips them and sets its own
// basic auth instead.
func TestProxyStripsBridgeCredentials(t *testing.T) {
	var gotDshToken, gotDirectory, gotPath string
	var hasToken bool
	var user, password string
	var hasAuth bool
	upstream := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		gotDshToken = r.Header.Get("X-Dsh-Token")
		hasToken = r.URL.Query().Has("token")
		gotDirectory = r.URL.Query().Get("directory")
		gotPath = r.URL.Path
		user, password, hasAuth = r.BasicAuth()
		w.WriteHeader(http.StatusOK)
		_, _ = w.Write([]byte(`{"ok":true}`))
	}))
	defer upstream.Close()
	u, err := url.Parse(upstream.URL)
	if err != nil {
		t.Fatal(err)
	}
	port, err := strconv.Atoi(u.Port())
	if err != nil {
		t.Fatal(err)
	}

	m := &Manager{
		HomeDir:      t.TempDir(),
		WorkspaceDir: t.TempDir(),
		port:         port,
		password:     "upstream-secret",
		// a fake live process: Ensure() sees it running and never starts a real server
		cmd:    &exec.Cmd{},
		exited: make(chan struct{}),
	}

	req := httptest.NewRequest(http.MethodGet, "/api/opencode/x/session?token=bridge-secret&directory=/some/dir", nil)
	req.Header.Set("X-Dsh-Token", "bridge-secret")
	req.Header.Set("Authorization", "Bearer bridge-secret")
	rec := httptest.NewRecorder()
	m.proxy(rec, req, "/session")
	if rec.Code != http.StatusOK {
		t.Fatalf("proxy status = %d (%s)", rec.Code, rec.Body.String())
	}
	if gotDshToken != "" {
		t.Errorf("upstream saw X-Dsh-Token %q, want stripped", gotDshToken)
	}
	if hasToken {
		t.Error("upstream saw a token query parameter, want stripped")
	}
	if !hasAuth || user != "opencode" || password != "upstream-secret" {
		t.Errorf("upstream basic auth = %q/%q (present=%v), want the proxy's own opencode credentials", user, password, hasAuth)
	}
	if gotDirectory != "/some/dir" || gotPath != "/api/session" {
		t.Errorf("upstream request = %s?directory=%s, want /api/session?directory=/some/dir (other params untouched)", gotPath, gotDirectory)
	}
}
