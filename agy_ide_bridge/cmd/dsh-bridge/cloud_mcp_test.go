package main

import (
	"context"
	"encoding/json"
	"errors"
	"net"
	"net/http"
	"net/http/httptest"
	"path/filepath"
	"strings"
	"testing"
	"time"

	"gemini-server/pkg/cloudmcp"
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
		"cloud_chat_stop", "cloud_chat_children",
		"cloud_inbox_list", "cloud_inbox_read", "cloud_inbox_ack",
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

// toolResultText returns content[0].text of a tools/call response and fails on a
// tool error or a malformed envelope.
func toolResultText(t *testing.T, resp map[string]interface{}) string {
	t.Helper()
	result, _ := resp["result"].(map[string]interface{})
	if isErr, _ := result["isError"].(bool); isErr {
		t.Fatalf("tool returned an error: %v", result)
	}
	content, _ := result["content"].([]interface{})
	first, _ := content[0].(map[string]interface{})
	text, _ := first["text"].(string)
	return text
}

// TestCloudMCPOrchestrationTools drives the registry and inbox tools through the
// MCP handler with the real durable stores (lane C over lanes A and B).
func TestCloudMCPOrchestrationTools(t *testing.T) {
	dir := t.TempDir()
	index, err := cloudmcp.OpenRegistry(filepath.Join(dir, "registry.json"))
	if err != nil {
		t.Fatal(err)
	}
	inbox, err := cloudmcp.OpenInbox(filepath.Join(dir, "inbox.json"))
	if err != nil {
		t.Fatal(err)
	}
	for _, rec := range []cloudmcp.ChatRecord{
		{ID: "ses_parent", Agent: "opencode", State: "idle", UpdatedAt: 1},
		{ID: "ses_child", Agent: "opencode", Parent: "ses_parent", Title: "child", State: "idle", UpdatedAt: 2},
	} {
		if err := index.Upsert(rec); err != nil {
			t.Fatal(err)
		}
	}
	entry, err := inbox.Add(cloudmcp.InboxEntry{ChatID: "ses_child", Parent: "ses_parent", Kind: "finished", Summary: "done"})
	if err != nil {
		t.Fatal(err)
	}
	h := newCloudMCPHandlerWithOrch(testToken, nil, index, inbox)

	childrenText := toolResultText(t, postMCP(t, h, `{"jsonrpc":"2.0","id":3,"method":"tools/call","params":{"name":"cloud_chat_children","arguments":{"id":"ses_parent"}}}`))
	var children struct {
		Children []cloudmcp.ChatRecord `json:"children"`
	}
	if err := json.Unmarshal([]byte(childrenText), &children); err != nil {
		t.Fatal(err)
	}
	if len(children.Children) != 1 || children.Children[0].ID != "ses_child" || children.Children[0].Parent != "ses_parent" {
		t.Fatalf("cloud_chat_children = %s, want the child under its parent", childrenText)
	}

	listText := toolResultText(t, postMCP(t, h, `{"jsonrpc":"2.0","id":4,"method":"tools/call","params":{"name":"cloud_inbox_list","arguments":{}}}`))
	var list struct {
		Entries []cloudmcp.InboxEntry `json:"entries"`
	}
	if err := json.Unmarshal([]byte(listText), &list); err != nil {
		t.Fatal(err)
	}
	if len(list.Entries) != 1 || list.Entries[0].ID != entry.ID {
		t.Fatalf("cloud_inbox_list = %s, want the queued entry", listText)
	}

	ackText := toolResultText(t, postMCP(t, h, `{"jsonrpc":"2.0","id":5,"method":"tools/call","params":{"name":"cloud_inbox_ack","arguments":{"ids":["`+entry.ID+`"]}}}`))
	if ackText != `{"acked":1}` {
		t.Fatalf("cloud_inbox_ack = %s, want {\"acked\":1}", ackText)
	}
	if left := inbox.Unacked(""); len(left) != 0 {
		t.Fatalf("inbox still has %d unacked entries after the ack", len(left))
	}
}

// TestCloudOrchSyncEndpoint covers the app's snapshot/ack endpoint (lane F).
func TestCloudOrchSyncEndpoint(t *testing.T) {
	dir := t.TempDir()
	index, err := cloudmcp.OpenRegistry(filepath.Join(dir, "registry.json"))
	if err != nil {
		t.Fatal(err)
	}
	inbox, err := cloudmcp.OpenInbox(filepath.Join(dir, "inbox.json"))
	if err != nil {
		t.Fatal(err)
	}
	if err := index.Upsert(cloudmcp.ChatRecord{ID: "ses_child", Agent: "opencode", Parent: "ses_parent", State: "running", UpdatedAt: 7}); err != nil {
		t.Fatal(err)
	}
	entry, err := inbox.Add(cloudmcp.InboxEntry{ChatID: "ses_child", Parent: "ses_parent", Kind: "finished", Summary: "done"})
	if err != nil {
		t.Fatal(err)
	}
	h := cloudOrchHandler(index, inbox)

	rec := httptest.NewRecorder()
	h.ServeHTTP(rec, httptest.NewRequest(http.MethodGet, "/api/cloud-orch/snapshot", nil))
	if rec.Code != http.StatusOK {
		t.Fatalf("GET snapshot = %d (%s)", rec.Code, rec.Body.String())
	}
	var snap struct {
		Now      int64                 `json:"now"`
		Registry []cloudmcp.ChatRecord `json:"registry"`
		Inbox    []cloudmcp.InboxEntry `json:"inbox"`
	}
	if err := json.Unmarshal(rec.Body.Bytes(), &snap); err != nil {
		t.Fatalf("snapshot is not JSON: %v (%s)", err, rec.Body.String())
	}
	if snap.Now == 0 || len(snap.Registry) != 1 || snap.Registry[0].ID != "ses_child" || len(snap.Inbox) != 1 || snap.Inbox[0].ID != entry.ID {
		t.Fatalf("snapshot = %s, want one record and one inbox entry", rec.Body.String())
	}

	rec = httptest.NewRecorder()
	h.ServeHTTP(rec, httptest.NewRequest(http.MethodPost, "/api/cloud-orch/ack", strings.NewReader(`{"ids":["`+entry.ID+`"]}`)))
	if rec.Code != http.StatusOK || rec.Body.String() != "{\"acked\":1}\n" {
		t.Fatalf("POST ack = %d %s, want 200 {\"acked\":1}", rec.Code, rec.Body.String())
	}
	if left := inbox.Unacked(""); len(left) != 0 {
		t.Fatalf("inbox still has %d unacked entries after the ack", len(left))
	}

	rec = httptest.NewRecorder()
	h.ServeHTTP(rec, httptest.NewRequest(http.MethodPost, "/api/cloud-orch/ack", strings.NewReader(`{}`)))
	if rec.Code != http.StatusBadRequest {
		t.Fatalf("POST ack without ids = %d, want 400", rec.Code)
	}

	rec = httptest.NewRecorder()
	h.ServeHTTP(rec, httptest.NewRequest(http.MethodGet, "/api/cloud-orch/other", nil))
	if rec.Code != http.StatusNotFound {
		t.Fatalf("GET unknown = %d, want 404", rec.Code)
	}
}

// TestCloudOrchRouteRequiresAuth mounts the app sync on the real daemon mux:
// unauthenticated 401, authenticated 200, absent when the stores are not open.
func TestCloudOrchRouteRequiresAuth(t *testing.T) {
	dir := t.TempDir()
	index, err := cloudmcp.OpenRegistry(filepath.Join(dir, "registry.json"))
	if err != nil {
		t.Fatal(err)
	}
	inbox, err := cloudmcp.OpenInbox(filepath.Join(dir, "inbox.json"))
	if err != nil {
		t.Fatal(err)
	}
	cfg := config{token: testToken, home: t.TempDir(), workspace: t.TempDir()}
	h := newHandlerWithFx(cfg, nil, nil, nil, nil, nil, nil, cloudOrchStores{index: index, inbox: inbox})

	rec := httptest.NewRecorder()
	h.ServeHTTP(rec, httptest.NewRequest(http.MethodGet, "/api/cloud-orch/snapshot", nil))
	if rec.Code != http.StatusUnauthorized {
		t.Fatalf("unauthenticated snapshot = %d, want 401 (%s)", rec.Code, rec.Body.String())
	}
	req := httptest.NewRequest(http.MethodGet, "/api/cloud-orch/snapshot", nil)
	req.Header.Set("Authorization", "Bearer "+testToken)
	rec = httptest.NewRecorder()
	h.ServeHTTP(rec, req)
	if rec.Code != http.StatusOK {
		t.Fatalf("authenticated snapshot = %d, want 200 (%s)", rec.Code, rec.Body.String())
	}

	// without the stores the route is not mounted at all
	plain := newHandlerWithFx(cfg, nil, nil, nil, nil, nil, nil)
	req = httptest.NewRequest(http.MethodGet, "/api/cloud-orch/snapshot", nil)
	req.Header.Set("Authorization", "Bearer "+testToken)
	rec = httptest.NewRecorder()
	plain.ServeHTTP(rec, req)
	if rec.Code != http.StatusNotFound {
		t.Fatalf("snapshot without stores = %d, want 404", rec.Code)
	}
}
