package main

import (
	"context"
	"encoding/json"
	"errors"
	"net"
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"
	"time"

	"gemini-server/pkg/codex"
	"gemini-server/pkg/dsh"
	"gemini-server/pkg/opencode"
)

// cloudMCPTestHandler builds the /mcp/cloud handler the daemon mounts on its
// loopback listener. initialize and tools/list never touch a harness, so the
// managers are never started.
func cloudMCPTestHandler(t *testing.T) http.Handler {
	t.Helper()
	t.Setenv("PATH", "")
	t.Setenv("OPENCODE_BIN", "")
	t.Setenv("CODEX_BIN", "")
	home := t.TempDir()
	return newCloudMCPHandler(
		testToken,
		dsh.NewManager(home, home, ""),
		opencode.NewManager(home, home, ""),
		codex.NewManager(home, home, ""),
	)
}

// postMCP is main_test.go's do with a JSON-RPC body, decoding the response.
func postMCP(t *testing.T, h http.Handler, body string) map[string]interface{} {
	t.Helper()
	req := httptest.NewRequest(http.MethodPost, "/mcp/cloud", strings.NewReader(body))
	req.Header.Set("Content-Type", "application/json")
	req.Header.Set("Authorization", "Bearer "+testToken)
	rec := httptest.NewRecorder()
	h.ServeHTTP(rec, req)
	if rec.Code != http.StatusOK {
		t.Fatalf("POST /mcp/cloud = %d, want 200 (%s)", rec.Code, rec.Body.String())
	}
	var resp map[string]interface{}
	if err := json.Unmarshal(rec.Body.Bytes(), &resp); err != nil {
		t.Fatalf("response is not JSON: %v (%s)", err, rec.Body.String())
	}
	return resp
}

func TestCloudMCPInitializeAndToolsList(t *testing.T) {
	h := cloudMCPTestHandler(t)

	initResp := postMCP(t, h, `{"jsonrpc":"2.0","id":1,"method":"initialize","params":{"protocolVersion":"2025-06-18","capabilities":{},"clientInfo":{"name":"test","version":"1"}}}`)
	result, _ := initResp["result"].(map[string]interface{})
	info, _ := result["serverInfo"].(map[string]interface{})
	if info["name"] != "kirino-cloud" {
		t.Fatalf("initialize serverInfo = %v, want name kirino-cloud", result["serverInfo"])
	}

	listResp := postMCP(t, h, `{"jsonrpc":"2.0","id":2,"method":"tools/list"}`)
	result, _ = listResp["result"].(map[string]interface{})
	tools, _ := result["tools"].([]interface{})
	want := []string{
		"cloud_chat_list", "cloud_chat_new", "cloud_chat_prompt",
		"cloud_chat_status", "cloud_chat_messages", "cloud_chat_model",
	}
	if len(tools) != len(want) {
		t.Fatalf("tools/list returned %d tools, want %d: %v", len(tools), len(want), tools)
	}
	for i, raw := range tools {
		tool, _ := raw.(map[string]interface{})
		if tool["name"] != want[i] {
			t.Errorf("tool %d = %v, want %q", i, tool["name"], want[i])
		}
	}
}

func TestParseConfigCloudMCPPort(t *testing.T) {
	env := func(m map[string]string) func(string) string {
		return func(k string) string { return m[k] }
	}
	base := map[string]string{"DSH_BRIDGE_TOKEN": "x", "HOME": "/home/test"}

	cfg, err := parseConfig(nil, env(base))
	if err != nil {
		t.Fatal(err)
	}
	if cfg.cloudMCPPort != defaultCloudMCPPort {
		t.Fatalf("default cloudMCPPort = %d, want %d", cfg.cloudMCPPort, defaultCloudMCPPort)
	}

	cfg, err = parseConfig([]string{"--cloud-mcp-port=9000"}, env(base))
	if err != nil {
		t.Fatal(err)
	}
	if cfg.cloudMCPPort != 9000 {
		t.Fatalf("--cloud-mcp-port = %d, want 9000", cfg.cloudMCPPort)
	}

	withEnv := map[string]string{"DSH_BRIDGE_TOKEN": "x", "HOME": "/home/test", "DSH_CLOUD_MCP_PORT": "9001"}
	cfg, err = parseConfig(nil, env(withEnv))
	if err != nil {
		t.Fatal(err)
	}
	if cfg.cloudMCPPort != 9001 {
		t.Fatalf("DSH_CLOUD_MCP_PORT = %d, want 9001", cfg.cloudMCPPort)
	}
	// the flag wins over the env var
	cfg, err = parseConfig([]string{"--cloud-mcp-port", "9002"}, env(withEnv))
	if err != nil {
		t.Fatal(err)
	}
	if cfg.cloudMCPPort != 9002 {
		t.Fatalf("flag over env = %d, want 9002", cfg.cloudMCPPort)
	}

	cfg, err = parseConfig([]string{"--cloud-mcp-port=0"}, env(base))
	if err != nil {
		t.Fatal(err)
	}
	if cfg.cloudMCPPort != 0 {
		t.Fatalf("0 must disable the listener, got %d", cfg.cloudMCPPort)
	}

	for _, bad := range []string{"--cloud-mcp-port=abc", "--cloud-mcp-port=99999", "--cloud-mcp-port=-1"} {
		if _, err := parseConfig([]string{bad}, env(base)); err == nil {
			t.Errorf("%s must be refused", bad)
		}
	}
}

// The cloud MCP server must bound slow clients and leave room for the 120 s
// wait of cloud_chat_prompt (pkg/cloudmcp's defaultWaitTimeout) plus the
// startup/submission work around it. The write deadline is armed before the
// body is read, so the read budget counts against it too.
func TestCloudMCPServerTimeouts(t *testing.T) {
	srv := newCloudMCPServer(8768, http.NewServeMux(), context.Background())
	if srv.Addr != "127.0.0.1:8768" {
		t.Fatalf("Addr = %q, want loopback-only 127.0.0.1:8768", srv.Addr)
	}
	for name, got := range map[string]time.Duration{
		"ReadHeaderTimeout": srv.ReadHeaderTimeout,
		"ReadTimeout":       srv.ReadTimeout,
		"WriteTimeout":      srv.WriteTimeout,
		"IdleTimeout":       srv.IdleTimeout,
	} {
		if got <= 0 {
			t.Errorf("%s = %v, want a positive timeout", name, got)
		}
	}
	if srv.ReadTimeout != cloudMCPReadTimeout {
		t.Errorf("ReadTimeout = %v, want %v", srv.ReadTimeout, cloudMCPReadTimeout)
	}
	// The write deadline covers the body read (bounded by ReadTimeout) and then
	// the handler's deadline, so the margin is only real when all of them fit.
	if min := cloudMCPReadTimeout + cloudMCPWaitBudget + cloudMCPStartupAllowance + cloudMCPWriteMargin; srv.WriteTimeout < min {
		t.Errorf("WriteTimeout = %v, must cover the read timeout, the MCP wait budget, the startup/submission allowance and the write margin (%v)", srv.WriteTimeout, min)
	}
	if srv.MaxHeaderBytes <= 0 {
		t.Errorf("MaxHeaderBytes = %d, want a positive cap", srv.MaxHeaderBytes)
	}
}

// Shutdown must cancel the context of a request already in flight (so it stops
// driving a manager) and wait for its handler to return.
func TestShutdownCloudMCPCancelsInFlight(t *testing.T) {
	started := make(chan struct{})
	finished := make(chan error, 1)
	handler := http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		close(started)
		<-r.Context().Done()
		finished <- r.Context().Err()
	})
	base, cancel := context.WithCancel(context.Background())
	srv := newCloudMCPServer(0, handler, base)
	ln, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	go func() { _ = srv.Serve(ln) }()

	req, err := http.NewRequest(http.MethodPost, "http://"+ln.Addr().String()+"/mcp/cloud", strings.NewReader("{}"))
	if err != nil {
		t.Fatal(err)
	}
	go func() {
		if resp, err := http.DefaultClient.Do(req); err == nil {
			_ = resp.Body.Close()
		}
	}()
	select {
	case <-started:
	case <-time.After(5 * time.Second):
		t.Fatal("request never reached the handler")
	}

	shutdownCloudMCP(srv, cancel, 5*time.Second)
	select {
	case err := <-finished:
		if !errors.Is(err, context.Canceled) {
			t.Fatalf("in-flight request context error = %v, want context.Canceled", err)
		}
	case <-time.After(5 * time.Second):
		t.Fatal("in-flight request was not cancelled and drained by shutdown")
	}
}
