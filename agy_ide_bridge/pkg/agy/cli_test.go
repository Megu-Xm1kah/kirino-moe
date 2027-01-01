package agy

import (
	"bytes"
	"context"
	"errors"
	"net/http/httptest"
	"path/filepath"
	"strings"
	"testing"
)

func TestAccountAdmission(t *testing.T) {
	m := NewManager(t.TempDir(), t.TempDir(), "")
	defer m.StopAll()
	m.accountGate.Lock()
	err := m.Prompt(context.Background(), "s", "hello")
	_, startErr := m.Ensure(context.Background())
	m.accountGate.Unlock()
	if startErr == nil || !strings.Contains(startErr.Error(), "account change") {
		t.Fatalf("startup during login: %v", startErr)
	}
	if err == nil || !strings.Contains(err.Error(), "account change") {
		t.Fatalf("prompt during login: %v", err)
	}
	m.accountGate.RLock()
	defer m.accountGate.RUnlock()
	for _, kind := range []string{"login", "logout"} {
		w := httptest.NewRecorder()
		m.ServeHTTP(w, httptest.NewRequest("POST", "/api/agy/cli/"+kind, nil))
		if w.Code != 409 {
			t.Fatalf("%s during prompt admission: %d", kind, w.Code)
		}
	}
}

func TestGoogleLinkOnlyForInitiatingJob(t *testing.T) {
	dir := t.TempDir()
	m := NewManager(dir, dir, filepath.Join(dir, "absent"))
	m.job = cliJob{Kind: "login", ID: "one", Running: true}
	output := &loginOutput{manager: m}
	const link = "https://accounts.google.com/o/oauth2/v2/auth?client_id=demo"
	output.Write([]byte("private output\nhttps://accounts.google.com.example.org/o/oauth2/\n" + link))
	if m.job.URL != "" {
		t.Fatal("exposed incomplete or unrelated link")
	}
	output.Write([]byte("&state=test\x1b[0m\nprivate output"))
	if m.job.URL != link+"&state=test" {
		t.Fatal("missing complete authorization link")
	}
	for _, id := range []string{"", "other", "one"} {
		w := httptest.NewRecorder()
		m.ServeHTTP(w, httptest.NewRequest("GET", "/api/agy/cli?id="+id, nil))
		body := w.Body.String()
		if strings.Contains(body, "private output") || strings.Contains(body, "loginUrl") != (id == "one") ||
			w.Header().Get("Cache-Control") != "no-store" {
			t.Fatal("incorrect disclosure or caching of login output")
		}
	}
}

type codeInput struct{ bytes.Buffer }

func (*codeInput) Close() error { return nil }

type failingCodeInput struct{ closed bool }

func (*failingCodeInput) Write([]byte) (int, error) { return 0, errors.New("pipe closed") }
func (f *failingCodeInput) Close() error            { f.closed = true; return nil }

func TestLoginCodeIsSingleUseAndJobBound(t *testing.T) {
	m := NewManager("", "", "")
	input := &codeInput{}
	m.job = cliJob{Kind: "login", ID: "one", Running: true, URL: "https://accounts.google.com/o/oauth2/auth"}
	m.loginInput = input
	submit := func(payload string, want int) {
		t.Helper()
		w := httptest.NewRecorder()
		m.ServeHTTP(w, httptest.NewRequest("POST", "/api/agy/cli/login/code", strings.NewReader(payload)))
		if w.Code != want || strings.Contains(w.Body.String(), "demo") {
			t.Fatalf("unexpected authorization response %d", w.Code)
		}
	}
	submit(`{"id":"other","code":"demo"}`, 409)
	submit(`{"id":"one","code":"demo\nsecond"}`, 400)
	submit(`{"id":"one","code":"4/demo"}`, 200)
	submit(`{"id":"one","code":"4/demo"}`, 409)
	if input.String() != "4/demo\n" || m.job.URL != "" {
		t.Fatal("expected one line and cleared authorization URL")
	}
}

func TestFailedLoginCodeWriteStaysRetryable(t *testing.T) {
	m := NewManager("", "", "")
	input := &failingCodeInput{}
	const url = "https://accounts.google.com/o/oauth2/auth"
	m.job = cliJob{Kind: "login", ID: "one", Running: true, URL: url}
	m.loginInput = input
	w := httptest.NewRecorder()
	m.ServeHTTP(w, httptest.NewRequest("POST", "/api/agy/cli/login/code", strings.NewReader(`{"id":"one","code":"4/demo"}`)))
	if w.Code != 200 || !strings.Contains(w.Body.String(), `"success":false`) {
		t.Fatalf("unexpected failed-write response %d %s", w.Code, w.Body.String())
	}
	if input.closed || m.loginInput != input || m.job.URL != url || m.loginSubmitting {
		t.Fatal("failed write consumed the sign-in or closed its input")
	}
	// With a working pipe the same job and code can be submitted again.
	good := &codeInput{}
	m.loginInput = good
	w = httptest.NewRecorder()
	m.ServeHTTP(w, httptest.NewRequest("POST", "/api/agy/cli/login/code", strings.NewReader(`{"id":"one","code":"4/demo"}`)))
	if w.Code != 200 || !strings.Contains(w.Body.String(), `"success":true`) || good.String() != "4/demo\n" || m.job.URL != "" || m.loginInput != nil {
		t.Fatalf("retry after failure did not deliver: %d %s", w.Code, w.Body.String())
	}
}

func TestLoginStatusDoesNotReturnCLIOutput(t *testing.T) {
	m, _ := newTestManager(t)
	fakeAgyCLI(t, map[string]fakeCLIAnswer{
		"login --status": {out: "Signed in as user@example.com (Google OAuth).\nprivate output"},
	})
	w := httptest.NewRecorder()
	m.ServeHTTP(w, httptest.NewRequest("GET", "/api/agy/cli/login", nil))
	body := w.Body.String()
	if !strings.Contains(body, `"signedIn":true`) || !strings.Contains(body, "user@example.com") || strings.Contains(body, "private output") {
		t.Fatal("expected only the account and sign-in status")
	}
}
