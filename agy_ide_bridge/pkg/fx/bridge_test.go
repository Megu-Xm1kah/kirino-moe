package fx

import (
	"bufio"
	"encoding/json"
	"errors"
	"io"
	"net/http"
	"net/http/httptest"
	"os"
	"os/exec"
	"path/filepath"
	"strings"
	"testing"
	"time"

	"github.com/gorilla/websocket"
)

// fakeFxDs writes an executable shell script standing in for fx-ds.
func fakeFxDs(t *testing.T, body string) string {
	t.Helper()
	sh, err := exec.LookPath("sh")
	if err != nil {
		t.Skip("sh is not available")
	}
	path := filepath.Join(t.TempDir(), "fx-ds")
	if err := os.WriteFile(path, []byte("#!"+sh+"\n"+body), 0o755); err != nil {
		t.Fatal(err)
	}
	return path
}

func testServer(t *testing.T, m *Manager) *httptest.Server {
	t.Helper()
	srv := httptest.NewServer(m)
	t.Cleanup(srv.Close)
	return srv
}

func wsURL(srv *httptest.Server, query string) string {
	return "ws" + strings.TrimPrefix(srv.URL, "http") + "/api/fx/acp" + query
}

func dial(t *testing.T, srv *httptest.Server, query string, header http.Header) *websocket.Conn {
	t.Helper()
	conn, resp, err := websocket.DefaultDialer.Dial(wsURL(srv, query), header)
	if err != nil {
		t.Fatalf("dial %q: %v (response %v)", query, err, resp)
	}
	t.Cleanup(func() { _ = conn.Close() })
	return conn
}

func waitFile(t *testing.T, path string, timeout time.Duration) []byte {
	t.Helper()
	deadline := time.Now().Add(timeout)
	for {
		if b, err := os.ReadFile(path); err == nil && len(b) > 0 {
			return b
		}
		if time.Now().After(deadline) {
			t.Fatalf("%s was not written within %s", path, timeout)
		}
		time.Sleep(20 * time.Millisecond)
	}
}

// writeFxSettings puts fx's own settings file in a test home.
func writeFxSettings(t *testing.T, home, body string) {
	t.Helper()
	t.Setenv("FX_HOME", "")
	dir := filepath.Join(home, ".fx")
	if err := os.MkdirAll(dir, 0o700); err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(filepath.Join(dir, "settings.json"), []byte(body), 0o600); err != nil {
		t.Fatal(err)
	}
}

func TestProvidersEndpointListsConfigWithoutSecrets(t *testing.T) {
	home := t.TempDir()
	writeFxSettings(t, home, `{
  "providers": {
    "sail": {
      "protocol": "openai-chat-completions",
      "base_url": "https://api.sailresearch.com/v1",
      "auth": {"type": "bearer", "env": "PING_KEY"},
      "api_key": "sk-sail-secret",
      "model_metadata": {"deepseek-ai/DeepSeek-V4.1-Flash-1214": {"context_window": 65536}}
    },
    "nanogpt-custom": {
      "base_url": "https://nano-gpt.com/api/v1",
      "apiKey": "sk-nano-secret",
      "headers": {"X-Provider": {"env": "ROUTE"}},
      "model_metadata": {"deepseek/deepseek-v4.1-flash-1214:thinking": {"context_window": 65536}}
    },
    "coralbricks": {
      "base_url": "https://coral.example/v1",
      "api_key": "sk-coral-secret",
      "model_metadata": {
        "coral/model-a": {"reasoning_efforts": {"low": {"reasoning_effort": "low", "fragment_secret": "sk-fragment-secret"}, "high": {"reasoning_effort": "high"}}},
        "coral/model-b": {}
      }
    }
  },
  "models": {
    "nanogpt-custom": "deepseek/deepseek-v4.1-flash-1214:thinking",
    "coralbricks": "coral/model-b"
  }
}`)
	m := NewManager(home, "")
	srv := testServer(t, m)

	resp, err := http.Get(srv.URL + "/api/fx/providers")
	if err != nil {
		t.Fatal(err)
	}
	body, _ := io.ReadAll(resp.Body)
	_ = resp.Body.Close()
	if resp.StatusCode != http.StatusOK {
		t.Fatalf("status = %d, want 200 (body %s)", resp.StatusCode, body)
	}
	var answer struct {
		Success   bool `json:"success"`
		Providers []struct {
			ID           string              `json:"id"`
			Label        string              `json:"label"`
			Models       []string            `json:"models"`
			ModelEfforts map[string][]string `json:"model_efforts"`
		} `json:"providers"`
	}
	if err := json.Unmarshal(body, &answer); err != nil {
		t.Fatalf("body %s: %v", body, err)
	}
	if !answer.Success {
		t.Fatalf("success = false: %s", body)
	}
	byID := map[string][]string{}
	effortsByID := map[string]map[string][]string{}
	ids := make([]string, 0, len(answer.Providers))
	for _, p := range answer.Providers {
		ids = append(ids, p.ID)
		if p.Label != p.ID {
			t.Errorf("%s: label = %q, want its id", p.ID, p.Label)
		}
		byID[p.ID] = p.Models
		effortsByID[p.ID] = p.ModelEfforts
	}
	// per-model levels in config order; a model without levels knows it ([]), never a guess
	if got := strings.Join(effortsByID["coralbricks"]["coral/model-a"], ","); got != "low,high" {
		t.Errorf("coralbricks model-a efforts = %q", got)
	}
	if lv, ok := effortsByID["coralbricks"]["coral/model-b"]; !ok || len(lv) != 0 {
		t.Errorf("coralbricks model-b efforts = %v (present %v), want known-empty", lv, ok)
	}
	// the configured providers, the legacy names, one entry each, stable order
	wantIDs := []string{"coralbricks", "nano", "nanogpt-custom", "sail"}
	if strings.Join(ids, ",") != strings.Join(wantIDs, ",") {
		t.Fatalf("ids = %v, want %v", ids, wantIDs)
	}
	if got := strings.Join(byID["coralbricks"], ","); got != "coral/model-b,coral/model-a" {
		t.Errorf("coralbricks models = %q (default first, then sorted)", got)
	}
	// nano is the legacy alias of nanogpt-custom: same models, real count
	if got := strings.Join(byID["nano"], ","); got != strings.Join(byID["nanogpt-custom"], ",") || len(byID["nano"]) != 1 {
		t.Errorf("nano models = %v, nanogpt-custom = %v", byID["nano"], byID["nanogpt-custom"])
	}
	if len(byID["sail"]) != 1 {
		t.Errorf("sail models = %v, want 1", byID["sail"])
	}
	// a key, a base URL or a header name must never reach the app
	for _, secret := range []string{"sk-sail-secret", "sk-nano-secret", "sk-coral-secret", "sk-fragment-secret", "fragment_secret", "api_key", "apiKey", "base_url", "coral.example", "PING_KEY", "X-Provider"} {
		if strings.Contains(string(body), secret) {
			t.Errorf("the answer leaks %q: %s", secret, body)
		}
	}
}

func TestOversizedSettingsAreIgnored(t *testing.T) {
	home := t.TempDir()
	t.Setenv("FX_HOME", "")
	dir := filepath.Join(home, ".fx")
	if err := os.MkdirAll(dir, 0o700); err != nil {
		t.Fatal(err)
	}
	// valid JSON, one byte past the cap: only the size check can reject it
	body := `{"providers":{"coralbricks":{"model_metadata":{}}},"padding":"` +
		strings.Repeat("a", maxSettingsBytes) + `"}`
	if err := os.WriteFile(filepath.Join(dir, "settings.json"), []byte(body), 0o600); err != nil {
		t.Fatal(err)
	}
	m := NewManager(home, "")
	srv := testServer(t, m)

	resp, err := http.Get(srv.URL + "/api/fx/providers")
	if err != nil {
		t.Fatal(err)
	}
	answer, _ := io.ReadAll(resp.Body)
	_ = resp.Body.Close()
	if resp.StatusCode != http.StatusOK {
		t.Fatalf("status = %d, want 200", resp.StatusCode)
	}
	if strings.Contains(string(answer), "coralbricks") {
		t.Fatalf("the oversized config was parsed: %s", answer)
	}
	for _, id := range []string{`"id":"nano"`, `"id":"sail"`} {
		if !strings.Contains(string(answer), id) {
			t.Errorf("body %s lacks %s", answer, id)
		}
	}
	// and a provider only that file named cannot run
	acp, err := http.Get(srv.URL + "/api/fx/acp?provider=coralbricks")
	if err != nil {
		t.Fatal(err)
	}
	_ = acp.Body.Close()
	if acp.StatusCode != http.StatusBadRequest {
		t.Fatalf("acp status = %d, want 400", acp.StatusCode)
	}
}

func TestProvidersEndpointWithoutConfigKeepsLegacyNames(t *testing.T) {
	m := NewManager(t.TempDir(), "")
	srv := testServer(t, m)
	resp, err := http.Get(srv.URL + "/api/fx/providers")
	if err != nil {
		t.Fatal(err)
	}
	body, _ := io.ReadAll(resp.Body)
	_ = resp.Body.Close()
	if resp.StatusCode != http.StatusOK {
		t.Fatalf("status = %d, want 200", resp.StatusCode)
	}
	for _, id := range []string{`"id":"nano"`, `"id":"sail"`, `"success":true`} {
		if !strings.Contains(string(body), id) {
			t.Errorf("body %s lacks %s", body, id)
		}
	}
}

// writeOpenCodeConfig puts an OpenCode config (with comments and a trailing
// comma, like the real one) in a test home.
func writeOpenCodeConfig(t *testing.T, home, body string) {
	t.Helper()
	dir := filepath.Join(home, ".config", "opencode")
	if err := os.MkdirAll(dir, 0o700); err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(filepath.Join(dir, "opencode.jsonc"), []byte(body), 0o600); err != nil {
		t.Fatal(err)
	}
}

func TestOpenCodeConfigFillsProvidersAndLevels(t *testing.T) {
	home := t.TempDir()
	t.Setenv("FX_HOME", "")
	// no ~/.fx/settings.json at all: the provider exists only in the OpenCode
	// config fx-ds translates, and must still list with its levels
	writeOpenCodeConfig(t, home, `{
  // a comment the reader must survive
  "providers": {
    "voight": {
      "name": "Voight",
      "settings": {"baseURL": "https://gateway.voight.xyz/v1", "apiKey": "{file:~/.secrets/voight.key}"},
      "models": {
        "qwen3.8-27b": {
          "modelID": "qwen/qwen3.8-27b",
          "capabilities": {"tools": true, "input": ["text"], "reasoning": {"supported": true, "effort": ["low", "medium", "xhigh"]}},
        },
      },
    },
    "emptyprov": {
      "settings": {"baseURL": "https://empty.example/v1"},
      "models": {}
    },
    "nobase": {
      "models": {"m1": {"capabilities": {"reasoning": {"supported": true, "effort": ["low"]}}}}
    }
  },
}`)
	m := NewManager(home, "")
	srv := testServer(t, m)

	resp, err := http.Get(srv.URL + "/api/fx/providers")
	if err != nil {
		t.Fatal(err)
	}
	body, _ := io.ReadAll(resp.Body)
	_ = resp.Body.Close()
	if !strings.Contains(string(body), `"id":"voight"`) || !strings.Contains(string(body), `"qwen/qwen3.8-27b":["low","medium","xhigh"]`) {
		t.Fatalf("providers = %s, want voight with its model levels", body)
	}
	for _, secret := range []string{"voight.key", "gateway.voight.xyz", "baseURL"} {
		if strings.Contains(string(body), secret) {
			t.Errorf("the answer leaks %q: %s", secret, body)
		}
	}
	// filler-only providers fx could never run are not listed at all
	for _, junk := range []string{`"emptyprov"`, `"nobase"`} {
		if strings.Contains(string(body), junk) {
			t.Errorf("the answer lists the unusable provider %s: %s", junk, body)
		}
	}

	// launch resolution against those levels
	argsFile := filepath.Join(t.TempDir(), "args")
	t.Setenv("FX_TEST_ARGS", argsFile)
	m.BinPath = fakeFxDs(t, `printf '%s\n' "$@" > "$FX_TEST_ARGS"
while IFS= read -r line; do :; done
`)
	cases := []struct {
		name   string
		query  string
		status int
		want   string
	}{
		{"model and level", "?provider=voight&model=qwen/qwen3.8-27b&effort=low", http.StatusOK, "voight\nacp\n--ask\n--model\nqwen/qwen3.8-27b\n--effort\nlow\n"},
		{"level casing canonicalized", "?provider=voight&effort=XHIGH", http.StatusOK, "voight\nacp\n--ask\n--effort\nxhigh\n"},
		{"level the model rejects", "?provider=voight&model=qwen/qwen3.8-27b&effort=high", http.StatusBadRequest, ""},
		{"unknown model ignored", "?provider=voight&model=some/stale-model&effort=medium", http.StatusOK, "voight\nacp\n--ask\n--effort\nmedium\n"},
		{"duplicate model", "?provider=voight&model=a&model=b", http.StatusBadRequest, ""},
		{"bad model shape", "?provider=voight&model=bad%20id", http.StatusBadRequest, ""},
	}
	for _, tc := range cases {
		t.Run(tc.name, func(t *testing.T) {
			if tc.status == http.StatusOK {
				_ = dial(t, srv, tc.query, nil).Close()
				if args := string(waitFile(t, argsFile, 5*time.Second)); args != tc.want {
					t.Fatalf("launcher args = %q, want %q", args, tc.want)
				}
				_ = os.Remove(argsFile)
				return
			}
			resp, err := http.Get(srv.URL + "/api/fx/acp" + tc.query)
			if err != nil {
				t.Fatal(err)
			}
			_ = resp.Body.Close()
			if resp.StatusCode != tc.status {
				t.Fatalf("status = %d, want %d", resp.StatusCode, tc.status)
			}
		})
	}
}

func TestStripJSONC(t *testing.T) {
	var got struct {
		A string `json:"a"`
		B []int  `json:"b"`
	}
	if err := json.Unmarshal(stripJSONC([]byte(`{"a": "x,//not comment", /* gone */ "b": [1, 2,],}`)), &got); err != nil {
		t.Fatalf("stripJSONC output is not JSON: %v", err)
	}
	if got.A != "x,//not comment" || len(got.B) != 2 || got.B[1] != 2 {
		t.Fatalf("stripJSONC decoded = %+v", got)
	}
}

func TestConfiguredProviderRunsOnAcp(t *testing.T) {
	home := t.TempDir()
	writeFxSettings(t, home, `{"providers":{"coralbricks":{"model_metadata":{"coral/model-a":{}}},"a.b-c_d":{"model_metadata":{}},"Others":{"model_metadata":{}}}}`)
	argsFile := filepath.Join(t.TempDir(), "args")
	t.Setenv("FX_TEST_ARGS", argsFile)
	m := NewManager(home, "")
	m.BinPath = fakeFxDs(t, `printf '%s\n' "$@" > "$FX_TEST_ARGS"
while IFS= read -r line; do :; done
`)
	srv := testServer(t, m)
	// a configured id keeps its exact case all the way to fx-ds's argv
	for _, provider := range []string{"coralbricks", "a.b-c_d", "Others"} {
		_ = dial(t, srv, "?provider="+provider, nil).Close()
		if args := string(waitFile(t, argsFile, 5*time.Second)); args != provider+"\nacp\n--ask\n" {
			t.Fatalf("%s: launcher args = %q", provider, args)
		}
		_ = os.Remove(argsFile)
	}
}

func TestProviderIDIsStrict(t *testing.T) {
	home := t.TempDir()
	writeFxSettings(t, home, `{"providers":{"coralbricks":{"model_metadata":{}},"Others":{"model_metadata":{}}}}`)
	m := NewManager(home, "")
	srv := testServer(t, m)
	for _, query := range []string{
		"?provider=",
		"?provider=other",
		"?provider=NANO",
		// ids are case-sensitive: "Others" is configured, "others" and "OTHERS" are not
		"?provider=others",
		"?provider=OTHERS",
		"?provider=--flag",
		"?provider=../etc",
		"?provider=bad%20id",
		"?provider=nano%2F..%2Fetc",
		"?provider=-leading",
		"?provider=" + strings.Repeat("a", 65),
		"?provider=coralbricks&provider=sail",
	} {
		resp, err := http.Get(srv.URL + "/api/fx/acp" + query)
		if err != nil {
			t.Fatal(err)
		}
		body, _ := io.ReadAll(resp.Body)
		_ = resp.Body.Close()
		if resp.StatusCode != http.StatusBadRequest {
			t.Errorf("%q: status %d, want 400 (body %s)", query, resp.StatusCode, body)
		}
		if !strings.Contains(string(body), "provider") {
			t.Errorf("%q: body %s", query, body)
		}
	}
}

func TestProvidersEndpointIsGetOnly(t *testing.T) {
	m := NewManager(t.TempDir(), "")
	srv := testServer(t, m)
	resp, err := http.Post(srv.URL+"/api/fx/providers", "application/json", nil)
	if err != nil {
		t.Fatal(err)
	}
	_ = resp.Body.Close()
	if resp.StatusCode != http.StatusMethodNotAllowed {
		t.Fatalf("POST status = %d, want 405", resp.StatusCode)
	}
}

func TestProviderIsStrict(t *testing.T) {
	m := NewManager(t.TempDir(), "")
	srv := testServer(t, m)
	for _, query := range []string{
		"", "?provider=", "?provider=other", "?provider=NANO",
		"?provider=nano%3Bid", "?provider=nano&provider=sail",
	} {
		resp, err := http.Get(srv.URL + "/api/fx/acp" + query)
		if err != nil {
			t.Fatal(err)
		}
		body, _ := io.ReadAll(resp.Body)
		_ = resp.Body.Close()
		if resp.StatusCode != http.StatusBadRequest {
			t.Errorf("%q: status %d, want 400", query, resp.StatusCode)
		}
		if !strings.Contains(string(body), "provider") {
			t.Errorf("%q: body %s", query, body)
		}
	}
}

func TestGetOnly(t *testing.T) {
	m := NewManager(t.TempDir(), "")
	srv := testServer(t, m)
	resp, err := http.Post(srv.URL+"/api/fx/acp?provider=nano", "application/json", nil)
	if err != nil {
		t.Fatal(err)
	}
	_ = resp.Body.Close()
	if resp.StatusCode != http.StatusMethodNotAllowed {
		t.Fatalf("POST status = %d, want 405", resp.StatusCode)
	}
}

func TestUnknownEndpoint(t *testing.T) {
	m := NewManager(t.TempDir(), "")
	srv := testServer(t, m)
	resp, err := http.Get(srv.URL + "/api/fx/nope")
	if err != nil {
		t.Fatal(err)
	}
	_ = resp.Body.Close()
	if resp.StatusCode != http.StatusNotFound {
		t.Fatalf("status = %d, want 404", resp.StatusCode)
	}
}

func TestMissingBinary(t *testing.T) {
	m := NewManager(t.TempDir(), "")
	m.BinPath = filepath.Join(t.TempDir(), "missing")
	srv := testServer(t, m)
	resp, err := http.Get(srv.URL + "/api/fx/acp?provider=nano")
	if err != nil {
		t.Fatal(err)
	}
	_ = resp.Body.Close()
	if resp.StatusCode != http.StatusServiceUnavailable {
		t.Fatalf("status = %d, want 503", resp.StatusCode)
	}
}

func TestOriginValidation(t *testing.T) {
	m := NewManager(t.TempDir(), "")
	m.BinPath = fakeFxDs(t, "while IFS= read -r line; do :; done\n")
	srv := testServer(t, m)

	// The app sends no Origin; a page served by the bridge is the same host.
	_ = dial(t, srv, "?provider=nano", nil).Close()
	_ = dial(t, srv, "?provider=nano", http.Header{"Origin": []string{srv.URL}}).Close()

	conn, resp, err := websocket.DefaultDialer.Dial(wsURL(srv, "?provider=nano"),
		http.Header{"Origin": []string{"https://evil.example"}})
	if err == nil {
		_ = conn.Close()
		t.Fatal("a foreign origin was accepted")
	}
	if resp == nil || resp.StatusCode != http.StatusForbidden {
		t.Fatalf("foreign origin: response %v, want 403", resp)
	}
}

func TestRelayAndLauncherArgs(t *testing.T) {
	for _, provider := range []string{"nano", "sail"} {
		t.Run(provider, func(t *testing.T) {
			argsFile := filepath.Join(t.TempDir(), "args")
			t.Setenv("FX_TEST_ARGS", argsFile)
			m := NewManager(t.TempDir(), "")
			m.BinPath = fakeFxDs(t, `printf '%s\n' "$@" > "$FX_TEST_ARGS"
while IFS= read -r line; do
  printf '%s\n' "$line"
done
`)
			conn := dial(t, testServer(t, m), "?provider="+provider, nil)

			frame := `{"jsonrpc":"2.0","id":1,"method":"initialize","params":{}}`
			if err := conn.WriteMessage(websocket.TextMessage, []byte(frame)); err != nil {
				t.Fatal(err)
			}
			_ = conn.SetReadDeadline(time.Now().Add(10 * time.Second))
			_, got, err := conn.ReadMessage()
			if err != nil {
				t.Fatal(err)
			}
			if string(got) != frame {
				t.Fatalf("relayed frame = %s, want %s", got, frame)
			}
			if args := string(waitFile(t, argsFile, 5*time.Second)); args != provider+"\nacp\n--ask\n" {
				t.Fatalf("launcher args = %q", args)
			}
		})
	}
}

func TestLaunchFlagsAreForwarded(t *testing.T) {
	for _, tc := range []struct {
		name  string
		query string
		want  string
	}{
		{"none", "?provider=nano", "nano\nacp\n--ask\n"},
		{"effort", "?provider=nano&effort=high", "nano\nacp\n--ask\n--effort\nhigh\n"},
		{"effort auto", "?provider=nano&effort=auto", "nano\nacp\n--ask\n"},
		{"effort empty", "?provider=nano&effort=", "nano\nacp\n--ask\n"},
		{"fast", "?provider=sail&fast=true", "sail\nacp\n--ask\n--fast\n"},
		{"no fast", "?provider=nano&fast=false", "nano\nacp\n--ask\n--no-fast\n"},
		{"ultrafast", "?provider=nano&ultrafast=true", "nano\nacp\n--ask\n--ultrafast\n"},
		{"no ultrafast", "?provider=nano&ultrafast=false", "nano\nacp\n--ask\n--no-ultrafast\n"},
		{"all", "?provider=nano&effort=max&fast=true&ultrafast=false",
			"nano\nacp\n--ask\n--effort\nmax\n--fast\n--no-ultrafast\n"},
	} {
		t.Run(tc.name, func(t *testing.T) {
			argsFile := filepath.Join(t.TempDir(), "args")
			t.Setenv("FX_TEST_ARGS", argsFile)
			m := NewManager(t.TempDir(), "")
			m.BinPath = fakeFxDs(t, `printf '%s\n' "$@" > "$FX_TEST_ARGS"
while IFS= read -r line; do :; done
`)
			_ = dial(t, testServer(t, m), tc.query, nil).Close()
			if args := string(waitFile(t, argsFile, 5*time.Second)); args != tc.want {
				t.Fatalf("launcher args = %q, want %q", args, tc.want)
			}
		})
	}
}

func TestLaunchFlagsAreStrict(t *testing.T) {
	m := NewManager(t.TempDir(), "")
	srv := testServer(t, m)
	for _, query := range []string{
		"?provider=nano&effort=extreme",
		"?provider=nano&effort=High",
		"?provider=nano&effort=high&effort=low",
		"?provider=nano&fast=1",
		"?provider=nano&fast=yes",
		"?provider=nano&fast=TRUE",
		"?provider=nano&fast=true&fast=false",
		"?provider=nano&ultrafast=",
	} {
		resp, err := http.Get(srv.URL + "/api/fx/acp" + query)
		if err != nil {
			t.Fatal(err)
		}
		body, _ := io.ReadAll(resp.Body)
		_ = resp.Body.Close()
		if resp.StatusCode != http.StatusBadRequest {
			t.Errorf("%q: status %d, want 400 (body %s)", query, resp.StatusCode, body)
		}
	}
}

func TestNonJSONStdoutIsDropped(t *testing.T) {
	m := NewManager(t.TempDir(), "")
	m.BinPath = fakeFxDs(t, `printf 'launcher noise\n'
printf '{"jsonrpc":"2.0","method":"ready"}\n'
while IFS= read -r line; do :; done
`)
	conn := dial(t, testServer(t, m), "?provider=nano", nil)
	_ = conn.SetReadDeadline(time.Now().Add(10 * time.Second))
	_, got, err := conn.ReadMessage()
	if err != nil {
		t.Fatal(err)
	}
	if string(got) != `{"jsonrpc":"2.0","method":"ready"}` {
		t.Fatalf("first frame = %s, want the ACP object only", got)
	}
}

func TestStderrIsNotRelayed(t *testing.T) {
	m := NewManager(t.TempDir(), "")
	m.BinPath = fakeFxDs(t, `printf 'TOP-SECRET-KEY\n' >&2
while IFS= read -r line; do
  printf '%s\n' "$line"
done
`)
	conn := dial(t, testServer(t, m), "?provider=nano", nil)
	frame := `{"jsonrpc":"2.0","id":1,"method":"ping"}`
	if err := conn.WriteMessage(websocket.TextMessage, []byte(frame)); err != nil {
		t.Fatal(err)
	}
	_ = conn.SetReadDeadline(time.Now().Add(10 * time.Second))
	if _, got, err := conn.ReadMessage(); err != nil || string(got) != frame {
		t.Fatalf("relayed = %s, %v", got, err)
	}
	// Nothing else may follow: stderr would arrive as a second frame.
	_ = conn.SetReadDeadline(time.Now().Add(250 * time.Millisecond))
	if _, extra, err := conn.ReadMessage(); err == nil {
		t.Fatalf("an extra frame arrived: %s", extra)
	}
}

func TestBadFramesAreRefused(t *testing.T) {
	for _, tc := range []struct {
		name  string
		kind  int
		frame string
		code  int
	}{
		{"binary", websocket.BinaryMessage, "\x01\x02", websocket.CloseUnsupportedData},
		{"not JSON", websocket.TextMessage, `{"jsonrpc":`, websocket.ClosePolicyViolation},
		{"JSON array", websocket.TextMessage, `[1]`, websocket.ClosePolicyViolation},
		{"JSON scalar", websocket.TextMessage, `"x"`, websocket.ClosePolicyViolation},
		{"two objects", websocket.TextMessage, `{"a":1}{"b":2}`, websocket.ClosePolicyViolation},
	} {
		t.Run(tc.name, func(t *testing.T) {
			m := NewManager(t.TempDir(), "")
			m.BinPath = fakeFxDs(t, "while IFS= read -r line; do :; done\n")
			conn := dial(t, testServer(t, m), "?provider=nano", nil)
			if err := conn.WriteMessage(tc.kind, []byte(tc.frame)); err != nil {
				t.Fatal(err)
			}
			_ = conn.SetReadDeadline(time.Now().Add(10 * time.Second))
			if _, _, err := conn.ReadMessage(); !websocket.IsCloseError(err, tc.code) {
				t.Fatalf("read error = %v, want close %d", err, tc.code)
			}
		})
	}
}

func TestChildExitEndsTheSocket(t *testing.T) {
	m := NewManager(t.TempDir(), "")
	m.BinPath = fakeFxDs(t, `printf '{"jsonrpc":"2.0","method":"ready"}\n'`)
	conn := dial(t, testServer(t, m), "?provider=nano", nil)
	_ = conn.SetReadDeadline(time.Now().Add(10 * time.Second))
	if _, _, err := conn.ReadMessage(); err != nil {
		t.Fatal(err)
	}
	if _, _, err := conn.ReadMessage(); !websocket.IsCloseError(err, websocket.CloseGoingAway) {
		t.Fatalf("read after the child exited = %v, want close %d", err, websocket.CloseGoingAway)
	}
}

// The launcher starts fx as its child, so a disconnect must signal the whole
// process group, not only the process the bridge started.
func TestDisconnectEndsTheProcessGroup(t *testing.T) {
	sh, err := exec.LookPath("sh")
	if err != nil {
		t.Skip("sh is not available")
	}
	dir := t.TempDir()
	marker := filepath.Join(dir, "term")
	t.Setenv("FX_TEST_MARKER", marker)

	child := filepath.Join(dir, "child")
	if err := os.WriteFile(child, []byte("#!"+sh+"\ntrap 'printf term > \"$FX_TEST_MARKER\"; exit 0' TERM\nsleep 300\n"), 0o755); err != nil {
		t.Fatal(err)
	}
	t.Setenv("FX_TEST_CHILD", child)

	m := NewManager(t.TempDir(), "")
	m.TerminateGrace = 100 * time.Millisecond
	m.BinPath = fakeFxDs(t, `trap 'wait' TERM
"$FX_TEST_CHILD" &
printf '{"jsonrpc":"2.0","method":"ready"}\n'
wait
`)
	conn := dial(t, testServer(t, m), "?provider=nano", nil)
	_ = conn.SetReadDeadline(time.Now().Add(10 * time.Second))
	if _, _, err := conn.ReadMessage(); err != nil {
		t.Fatal(err)
	}
	_ = conn.Close()

	// The child only writes it when the group receives SIGTERM.
	waitFile(t, marker, 5*time.Second)
}

func TestIsJSONObject(t *testing.T) {
	for _, tc := range []struct {
		in   string
		want bool
	}{
		{`{}`, true},
		{`{"jsonrpc":"2.0","id":1}`, true},
		{` [] `, false},
		{`null`, false},
		{`"x"`, false},
		{`{"a":1}{"b":2}`, false},
		{`{"a":`, false},
		{``, false},
	} {
		if got := isJSONObject([]byte(tc.in)); got != tc.want {
			t.Errorf("isJSONObject(%q) = %v, want %v", tc.in, got, tc.want)
		}
	}
}

func TestReadLineLimit(t *testing.T) {
	rd := bufio.NewReaderSize(strings.NewReader("{\"a\":1}\n{\"b\":2}\n"), 8)
	for _, want := range []string{`{"a":1}`, `{"b":2}`} {
		line, err := readLine(rd, 64)
		if err != nil || string(line) != want {
			t.Fatalf("readLine = %q, %v; want %q", line, err, want)
		}
	}
	if _, err := readLine(rd, 64); !errors.Is(err, io.EOF) {
		t.Fatalf("readLine at end = %v, want EOF", err)
	}

	long := bufio.NewReaderSize(strings.NewReader(strings.Repeat("x", 100)+"\n"), 16)
	if _, err := readLine(long, 64); !errors.Is(err, errFrameTooLarge) {
		t.Fatalf("long line = %v, want errFrameTooLarge", err)
	}
}

func TestScriptInterpreter(t *testing.T) {
	sh, err := exec.LookPath("sh")
	if err != nil {
		t.Skip("sh is not available")
	}
	write := func(body string) string {
		t.Helper()
		path := filepath.Join(t.TempDir(), "script")
		if err := os.WriteFile(path, []byte(body), 0o755); err != nil {
			t.Fatal(err)
		}
		return path
	}

	if got := scriptInterpreter(write("#!/nonexistent/env sh\nexit 0\n")); filepath.Base(got) != filepath.Base(sh) {
		t.Fatalf("missing shebang interpreter: got %q, want sh", got)
	}
	if got := scriptInterpreter(write("#!" + sh + "\nexit 0\n")); got != "" {
		t.Fatalf("working shebang: got fallback %q, want none", got)
	}
	if got := scriptInterpreter(write("not a script\n")); got != "" {
		t.Fatalf("plain file: got fallback %q, want none", got)
	}
}

// A launcher whose #! interpreter is missing still runs (the phone has no /usr/bin/env).
func TestRelayThroughMissingShebang(t *testing.T) {
	if _, err := exec.LookPath("sh"); err != nil {
		t.Skip("sh is not available")
	}
	argsFile := filepath.Join(t.TempDir(), "args")
	t.Setenv("FX_TEST_ARGS", argsFile)
	path := filepath.Join(t.TempDir(), "fx-ds")
	body := "#!/nonexistent/env sh\n" + `printf '%s\n' "$@" > "$FX_TEST_ARGS"
while IFS= read -r line; do
  printf '%s\n' "$line"
done
`
	if err := os.WriteFile(path, []byte(body), 0o755); err != nil {
		t.Fatal(err)
	}
	m := NewManager(t.TempDir(), "")
	m.BinPath = path
	conn := dial(t, testServer(t, m), "?provider=nano", nil)

	frame := `{"jsonrpc":"2.0","id":9,"method":"initialize"}`
	if err := conn.WriteMessage(websocket.TextMessage, []byte(frame)); err != nil {
		t.Fatal(err)
	}
	_ = conn.SetReadDeadline(time.Now().Add(10 * time.Second))
	if _, got, err := conn.ReadMessage(); err != nil || string(got) != frame {
		t.Fatalf("relayed = %s, %v", got, err)
	}
	if args := string(waitFile(t, argsFile, 5*time.Second)); args != "nano\nacp\n--ask\n" {
		t.Fatalf("launcher args = %q", args)
	}
}
