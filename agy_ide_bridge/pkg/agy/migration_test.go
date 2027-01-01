package agy

import (
	"archive/tar"
	"bytes"
	"compress/gzip"
	"context"
	"encoding/json"
	"fmt"
	"net/http/httptest"
	"os"
	"path/filepath"
	"strings"
	"testing"
	"time"

	"gemini-server/pkg/cloudmcp"
)

func TestReleaseIsolation(t *testing.T) {
	t.Setenv("AGY_SHA512", "")
	home := t.TempDir()
	legacy := filepath.Join(home, "agy")
	old := []byte("legacy framed executable")
	if err := os.WriteFile(legacy, old, 0700); err != nil {
		t.Fatal(err)
	}
	m := NewManager(home, home, legacy)
	// An explicitly configured operator binary is the trust root.
	if bin, err := m.Binary(); err != nil || bin != legacy {
		t.Fatalf("explicit operator binary rejected: %q %v", bin, err)
	}
	var data bytes.Buffer
	gz := gzip.NewWriter(&data)
	tw := tar.NewWriter(gz)
	if err := tw.WriteHeader(&tar.Header{Name: "antigravity", Size: 5, Typeflag: tar.TypeReg}); err != nil {
		t.Fatal(err)
	}
	if _, err := tw.Write([]byte("clean")); err != nil {
		t.Fatal(err)
	}
	if err := tw.Close(); err != nil {
		t.Fatal(err)
	}
	if err := gz.Close(); err != nil {
		t.Fatal(err)
	}
	if err := os.MkdirAll(m.storeDir(), 0700); err != nil {
		t.Fatal(err)
	}
	if err := publishRelease(m.storeDir(), &data); err != nil {
		t.Fatal(err)
	}
	// A managed receipt must not silently override an explicit operator path.
	if bin, err := NewManager(home, home, legacy).Binary(); err != nil || bin != legacy {
		t.Fatalf("explicit binary after install: %q %v", bin, err)
	}
	// But the legacy default --bin path yields to the managed receipt, so an
	// Android managed install keeps working when it passes that path.
	defaultBin := filepath.Join(home, ".local", "bin", "agy")
	if err := os.MkdirAll(filepath.Dir(defaultBin), 0700); err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(defaultBin, []byte("legacy default"), 0700); err != nil {
		t.Fatal(err)
	}
	bin, err := NewManager(home, home, defaultBin).Binary()
	if err != nil || bin == defaultBin || bin == legacy {
		t.Fatalf("restart: %q %v", bin, err)
	}
	if err := os.WriteFile(bin, []byte("dirty"), 0700); err != nil {
		t.Fatal(err)
	}
	if _, err := NewManager(home, home, "").Binary(); err == nil {
		t.Fatal("accepted modified release")
	}
	if _, err := NewManager(home, home, defaultBin).Binary(); err == nil {
		t.Fatal("accepted modified release via legacy default")
	}
	if got, err := os.ReadFile(legacy); err != nil || !bytes.Equal(got, old) {
		t.Fatal("changed legacy executable")
	}
}

func TestAllowedReleaseURL(t *testing.T) {
	base := strings.SplitN(strings.TrimPrefix(manifestBase, "https://"), "/", 2)[0]
	if base == "" {
		t.Fatal("empty manifest host")
	}
	if !allowedReleaseURL("https://" + base + "/release.tar.gz") {
		t.Fatal("same-host archive rejected")
	}
	if !allowedReleaseURL("https://storage.googleapis.com/antigravity-public/antigravity-cli/1.6.7-6098544143237120/android-arm/cli_android_arm64.tar.gz") {
		t.Fatal("official Android archive rejected")
	}
	for _, bad := range []string{
		"https://storage.googleapis.com/other/antigravity-cli/archive",
		"https://storage.googleapis.com/antigravity-public/antigravity-cli/../../other/archive",
		"https://storage.googleapis.com/antigravity-public/antigravity-cli/%2e%2e/archive",
		"https://example.com/release.tar.gz",
		"http://" + base + "/release.tar.gz",
		"https://user@" + base + "/release.tar.gz",
		"https://" + base + ".example.com/release.tar.gz",
		"",
		"not a url",
	} {
		if allowedReleaseURL(bad) {
			t.Fatalf("off-host archive accepted: %q", bad)
		}
	}
}

func TestScopedMCP(t *testing.T) {
	m := NewManager(t.TempDir(), "", "")
	dir := filepath.Join(m.HomeDir, ".gemini", "config")
	if err := os.MkdirAll(dir, 0700); err != nil {
		t.Fatal(err)
	}
	config := `{"mcpServers":{"a":{"serverUrl":"http://localhost/kirino/agy","headers":{"X-Scope":"agy"}},"b":{"command":"b","disabled":true},"c":{"command":"c","excludeTools":["x"]},"d":{"command":"d","env":{"MODE":"read"}}}}`
	if err := os.WriteFile(filepath.Join(dir, "mcp_config.json"), []byte(config), 0600); err != nil {
		t.Fatal(err)
	}
	servers := m.mcpServers()
	raw, _ := json.Marshal(servers)
	if len(servers) != 2 || !bytes.Contains(raw, []byte("/kirino/agy")) || !bytes.Contains(raw, []byte("X-Scope")) || !bytes.Contains(raw, []byte("MODE")) {
		t.Fatalf("bad MCP mapping %s", raw)
	}
}

func TestEventPagesAndUnknownUpdates(t *testing.T) {
	m := NewManager("", "", "")
	s := m.sessionFor("a")
	s.loaded = true
	for _, kind := range []string{"agent_thought_chunk", "tool_call_update", "plan", "future"} {
		m.handleSessionUpdate(json.RawMessage(fmt.Sprintf(`{"sessionId":"a","update":{"sessionUpdate":%q,"extra":{"v":42}}}`, kind)))
	}
	var after int64
	for i := 0; i < 2; i++ {
		req := httptest.NewRequest("GET", fmt.Sprintf("/api/agy/sessions/a/events?limit=2&after=%d", after), nil)
		w := httptest.NewRecorder()
		m.ServeHTTP(w, req)
		var page struct {
			Events []event
			Next   int64
			More   bool
		}
		if json.Unmarshal(w.Body.Bytes(), &page) != nil || len(page.Events) != 2 || page.Next <= after || page.More != (i == 0) || !bytes.Contains(page.Events[1].Data, []byte("42")) {
			t.Fatal(w.Body.String())
		}
		after = page.Next
	}
}

func TestLiveEventAndCursorReset(t *testing.T) {
	m := NewManager("", "", "")
	s := m.sessionFor("live")
	s.loaded = true
	s.emitLocked("prompt", "one")
	after := s.seq
	w := httptest.NewRecorder()
	done := make(chan struct{})
	go func() {
		defer close(done)
		m.ServeHTTP(w, httptest.NewRequest("GET", fmt.Sprintf("/api/agy/sessions/live/events?after=%d&wait=10", after), nil))
	}()
	deadline := time.Now().Add(2 * time.Second)
	for {
		s.mu.Lock()
		if s.changed != nil {
			s.emitLocked("done", "end_turn")
			s.mu.Unlock()
			break
		}
		s.mu.Unlock()
		if time.Now().After(deadline) {
			t.Fatal("poll did not subscribe")
		}
		time.Sleep(time.Millisecond)
	}
	select {
	case <-done:
	case <-time.After(2 * time.Second):
		t.Fatal("poll missed event")
	}
	if !strings.Contains(w.Body.String(), "end_turn") || strings.Contains(w.Body.String(), "prompt") {
		t.Fatal(w.Body.String())
	}
	w = httptest.NewRecorder()
	m.ServeHTTP(w, httptest.NewRequest("GET", "/api/agy/sessions/live/events?after=1", nil))
	if !strings.Contains(w.Body.String(), `"reset":true`) {
		t.Fatal(w.Body.String())
	}
}

func TestUnverifiedCLIStatus(t *testing.T) {
	t.Setenv("AGY_SHA512", "")
	dir := t.TempDir()
	// Auto-discovered at the default location with no receipt or pin: the
	// fail-closed gate must still refuse it. (An explicitly configured
	// non-default path is the operator's trust root instead.)
	path := filepath.Join(dir, ".local", "bin", "agy")
	if err := os.MkdirAll(filepath.Dir(path), 0700); err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(path, []byte("old"), 0700); err != nil {
		t.Fatal(err)
	}
	m := NewManager(dir, dir, "")
	for _, route := range []string{"/cli", "/status"} {
		w := httptest.NewRecorder()
		m.ServeHTTP(w, httptest.NewRequest("GET", "/api/agy"+route, nil))
		if !strings.Contains(w.Body.String(), `"verified":false`) || !strings.Contains(w.Body.String(), "left untouched") {
			t.Fatal(w.Body.String())
		}
	}
}

func TestSteerWithAttachment(t *testing.T) {
	m, _ := newTestManager(t)
	ctx := context.Background()
	sess, err := m.New(ctx, cloudmcp.NewParams{})
	if err != nil {
		t.Fatal(err)
	}
	if err = m.Prompt(ctx, sess.ID, "wait"); err != nil {
		t.Fatal(err)
	}
	w := httptest.NewRecorder()
	m.ServeHTTP(w, httptest.NewRequest("POST", "/api/agy/sessions/"+sess.ID+"/steer", strings.NewReader(`{"text":"next","attachments":[{"type":"image","data":"YWJj","mimeType":"image/png"}]}`)))
	if !strings.Contains(w.Body.String(), `"success":true`) {
		t.Fatal(w.Body.String())
	}
	waitStatus(t, m, sess.ID, "idle")
	s := m.session(sess.ID)
	s.mu.Lock()
	defer s.mu.Unlock()
	raw, _ := json.Marshal(s.events)
	if !bytes.Contains(raw, []byte("cancelled")) || !bytes.Contains(raw, []byte("image/png")) {
		t.Fatal(string(raw))
	}
}

func TestFailedPermissionWriteRemainsPending(t *testing.T) {
	m := NewManager("", "", "")
	r, w, err := os.Pipe()
	if err != nil {
		t.Fatal(err)
	}
	defer r.Close()
	w.Close()
	m.proc = &process{stdin: w}
	s := m.sessionFor("a")
	s.addPermission(&Permission{Key: "k", rawID: json.RawMessage("1")})
	for i := 0; i < 2; i++ {
		if err := m.ReplyPermission(context.Background(), "a", "k", "cancelled"); err == nil {
			t.Fatal("closed pipe accepted permission")
		}
		if len(m.PendingPermissions("a")) != 1 {
			t.Fatal("failed write consumed permission")
		}
	}
	raw, _ := json.Marshal(s.events)
	if bytes.Contains(raw, []byte("permission_resolved")) {
		t.Fatal("failed write emitted resolution")
	}
}

func TestRejectInvalidPermissionAndAttachment(t *testing.T) {
	m := NewManager("", "", "")
	s := m.sessionFor("a")
	s.addPermission(&Permission{Key: "k", Options: []PermissionOption{{OptionID: "deny"}}})
	if m.ReplyPermission(context.Background(), "a", "k", "allow") == nil || len(m.PendingPermissions("a")) != 1 {
		t.Fatal("invalid option consumed permission")
	}
	b := promptBody{Attachments: []json.RawMessage{json.RawMessage(`{"type":"image","mimeType":"image/png","data":"!!!!"}`)}}
	if _, err := b.blocks(); err == nil {
		t.Fatal("accepted bad base64")
	}
}
