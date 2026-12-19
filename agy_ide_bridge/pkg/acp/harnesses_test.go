package acp

import (
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"strings"
	"testing"
)

func newTestLoader(t *testing.T) (*Loader, string) {
	t.Helper()
	home := t.TempDir()
	return NewLoader(home), home
}

func writeHarnessesFile(t *testing.T, home, body string) string {
	t.Helper()
	dir := filepath.Join(home, ".antigem")
	if err := os.MkdirAll(dir, 0o700); err != nil {
		t.Fatal(err)
	}
	path := filepath.Join(dir, harnessesFileName)
	if err := os.WriteFile(path, []byte(body), 0o600); err != nil {
		t.Fatal(err)
	}
	return path
}

func getHarnesses(l *Loader) *httptest.ResponseRecorder {
	rec := httptest.NewRecorder()
	l.ServeHTTP(rec, httptest.NewRequest(http.MethodGet, "/api/acp/harnesses", nil))
	return rec
}

func TestGetEmptyHarnesses(t *testing.T) {
	l, _ := newTestLoader(t)
	rec := getHarnesses(l)
	if rec.Code != http.StatusOK {
		t.Fatalf("status = %d, want 200 (body %s)", rec.Code, rec.Body.String())
	}
	if !strings.Contains(rec.Body.String(), `"harnesses":[]`) {
		t.Fatalf("empty list must serialize as [], got %s", rec.Body.String())
	}
}

func TestOversizedHarnessesFileRejected(t *testing.T) {
	l, home := newTestLoader(t)
	writeHarnessesFile(t, home, strings.Repeat("a", maxHarnessesBytes+1))

	if _, err := l.Load(); err == nil {
		t.Fatal("Load accepted a file over the cap")
	}
	if rec := getHarnesses(l); rec.Code != http.StatusInternalServerError {
		t.Fatalf("status = %d, want 500", rec.Code)
	}
}

func TestShellMetacharactersRejected(t *testing.T) {
	for _, command := range []string{
		"my-acp; rm -rf /",
		"my-acp && rm -rf /",
		"my-acp || true",
		"my acp",
		"$(whoami)",
		"`id`",
		"a|b",
		"a>b",
		"a<b",
		"a&b",
		"a\nb",
		"a\tb",
		"~/bin/acp",
		"a*b",
	} {
		h := Harness{ID: "h", Name: "H", Command: command}
		if err := h.Validate(); err == nil {
			t.Fatalf("command %q was accepted", command)
		}
	}
}

func TestPathTraversalRejected(t *testing.T) {
	for _, command := range []string{"../bin/acp", "/usr/../../bin/acp", "..", "bin/../acp"} {
		h := Harness{ID: "h", Name: "H", Command: command}
		if err := h.Validate(); err == nil {
			t.Fatalf("command %q was accepted", command)
		}
	}
}

func TestShellCommandRejected(t *testing.T) {
	for _, command := range []string{"sh", "bash", "/bin/sh", "/usr/bin/zsh", "dash"} {
		h := Harness{ID: "h", Name: "H", Command: command}
		if err := h.Validate(); err == nil {
			t.Fatalf("shell %q was accepted as a harness command", command)
		}
	}
}

func TestInvalidHarnessIDRejected(t *testing.T) {
	for _, id := range []string{"", "../evil", "has space", "-leading", strings.Repeat("a", 65), "a/b"} {
		h := Harness{ID: id, Name: "H", Command: "my-acp"}
		if err := h.Validate(); err == nil {
			t.Fatalf("id %q was accepted", id)
		}
	}
}

func TestInvalidEnvKeyRejected(t *testing.T) {
	for _, key := range []string{"MY-KEY", "1KEY", "MY KEY", ""} {
		h := Harness{ID: "h", Name: "H", Command: "my-acp", EnvKeys: []string{key}}
		if err := h.Validate(); err == nil {
			t.Fatalf("env key %q was accepted", key)
		}
	}
}

func TestInvalidEnvKeyNotEchoed(t *testing.T) {
	const secret = "super-secret-value"

	h := Harness{ID: "h", Name: "H", Command: "my-acp", EnvKeys: []string{"MY_KEY=" + secret}}
	err := h.Validate()
	if err == nil {
		t.Fatal("invalid env key was accepted")
	}
	if strings.Contains(err.Error(), secret) || strings.Contains(err.Error(), "MY_KEY") {
		t.Fatalf("validation error echoed env_keys input: %v", err)
	}

	// the HTTP error path must not echo it either
	l, home := newTestLoader(t)
	writeHarnessesFile(t, home, `{"harnesses":[{"id":"h","name":"H","command":"my-acp","env_keys":["MY_KEY=`+secret+`"]}]}`)
	rec := getHarnesses(l)
	if rec.Code != http.StatusInternalServerError {
		t.Fatalf("status = %d, want 500", rec.Code)
	}
	if body := rec.Body.String(); strings.Contains(body, secret) || strings.Contains(body, "MY_KEY") {
		t.Fatalf("HTTP error echoed env_keys input: %s", body)
	}
}

func TestInstalledCheck(t *testing.T) {
	dir := t.TempDir()
	bin := filepath.Join(dir, "my-acp")
	if err := os.WriteFile(bin, []byte("#!/bin/sh\n"), 0o755); err != nil {
		t.Fatal(err)
	}
	if h := (Harness{ID: "h", Name: "H", Command: bin}); !h.Installed() {
		t.Fatal("an existing executable is not reported installed")
	}
	if h := (Harness{ID: "h", Name: "H", Command: filepath.Join(dir, "missing")}); h.Installed() {
		t.Fatal("a missing command is reported installed")
	}
	// an invalid command is never resolved
	if h := (Harness{ID: "h", Name: "H", Command: "sh; rm"}); h.Installed() {
		t.Fatal("an invalid command is reported installed")
	}
}

func TestDuplicateIDRejected(t *testing.T) {
	l, home := newTestLoader(t)
	writeHarnessesFile(t, home, `{"harnesses":[
		{"id":"dup","name":"A","command":"a"},
		{"id":"dup","name":"B","command":"b"}
	]}`)
	if _, err := l.Load(); err == nil {
		t.Fatal("Load accepted duplicate harness ids")
	}
}

func TestEnvValuesNeverReturned(t *testing.T) {
	l, home := newTestLoader(t)
	t.Setenv("MY_API_KEY", "env-secret-value")
	writeHarnessesFile(t, home, `{"harnesses":[{
		"id": "my-acp",
		"name": "My ACP",
		"command": "my-acp-cli",
		"args": ["acp"],
		"providers_cmd": ["providers"],
		"env_keys": ["MY_API_KEY"]
	}]}`)

	rec := getHarnesses(l)
	if rec.Code != http.StatusOK {
		t.Fatalf("status = %d, want 200 (body %s)", rec.Code, rec.Body.String())
	}
	body := rec.Body.String()
	for _, leak := range []string{"env-secret-value", "MY_API_KEY", "my-acp-cli", `"args"`, `"env_keys"`} {
		if strings.Contains(body, leak) {
			t.Fatalf("GET leaked %q: %s", leak, body)
		}
	}
	var out struct {
		Success   bool            `json:"success"`
		Harnesses []publicHarness `json:"harnesses"`
	}
	if err := json.Unmarshal(rec.Body.Bytes(), &out); err != nil {
		t.Fatal(err)
	}
	if !out.Success || len(out.Harnesses) != 1 || out.Harnesses[0].ID != "my-acp" || out.Harnesses[0].Name != "My ACP" {
		t.Fatalf("unexpected response: %+v", out)
	}
}

func TestNewCommandIsArgvOnly(t *testing.T) {
	h := Harness{ID: "h", Name: "H", Command: "my-acp", Args: []string{"acp", "--flag", "a;b"}}
	cmd, err := h.NewCommand()
	if err != nil {
		t.Fatal(err)
	}
	want := []string{"my-acp", "acp", "--flag", "a;b"}
	if len(cmd.Args) != len(want) {
		t.Fatalf("argv = %q, want %q", cmd.Args, want)
	}
	for i := range want {
		if cmd.Args[i] != want[i] {
			t.Fatalf("argv = %q, want %q", cmd.Args, want)
		}
	}
	if cmd.Args[0] == "sh" || cmd.Args[0] == "bash" {
		t.Fatalf("command went through a shell: %q", cmd.Args)
	}
}

func TestMethodNotAllowed(t *testing.T) {
	l, _ := newTestLoader(t)
	rec := httptest.NewRecorder()
	l.ServeHTTP(rec, httptest.NewRequest(http.MethodPost, "/api/acp/harnesses", strings.NewReader("{}")))
	if rec.Code != http.StatusMethodNotAllowed {
		t.Fatalf("status = %d, want 405", rec.Code)
	}
}

func TestMalformedHarnessesFileDiscarded(t *testing.T) {
	l, home := newTestLoader(t)
	writeHarnessesFile(t, home, `{"harnesses":[{"id":"ok","name":"OK","command":"ok"},`)
	list, err := l.Load()
	if err == nil {
		t.Fatal("Load accepted truncated JSON")
	}
	if list != nil {
		t.Fatalf("a partial decode leaked out: %+v", list)
	}
}
