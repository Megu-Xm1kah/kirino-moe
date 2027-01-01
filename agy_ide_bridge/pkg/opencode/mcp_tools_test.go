package opencode

import (
	"database/sql"
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"testing"
)

func TestOpenCodeMcpToolsKeyVectors(t *testing.T) {
	remote := json.RawMessage(`{"type":"remote","url":"https://example.com/mcp","headers":{"X-Api-Key":"test"}}`)
	key, ok := openCodeMcpToolsKey(remote)
	if !ok || key != "mcp/tools/c209ba5ca8eae23a596d38af7260c3d628b477f5b98292c421d211bbfcb77a56" {
		t.Fatalf("remote key = %q, ok=%v", key, ok)
	}
	local := json.RawMessage(`{"type":"local","command":["/bin/echo","hi"]}`)
	key, ok = openCodeMcpToolsKey(local)
	if !ok || key != "mcp/tools/ad5be28ee844f6665fdf112074e4774ebd35c3fb5efb425704bce50ebbfab78d" {
		t.Fatalf("local key = %q, ok=%v", key, ok)
	}
}

func createOpenCodeToolsDB(t *testing.T, home string, key, value string) {
	t.Helper()
	path := filepath.Join(home, ".local", "share", "opencode", "opencode.db")
	if err := os.MkdirAll(filepath.Dir(path), 0700); err != nil {
		t.Fatal(err)
	}
	db, err := sql.Open("sqlite", path)
	if err != nil {
		t.Fatal(err)
	}
	defer db.Close()
	if _, err := db.Exec(`CREATE TABLE IF NOT EXISTS kv (key TEXT PRIMARY KEY, value TEXT NOT NULL)`); err != nil {
		t.Fatal(err)
	}
	if _, err := db.Exec(`INSERT OR REPLACE INTO kv (key, value) VALUES (?, ?)`, key, value); err != nil {
		t.Fatal(err)
	}
}

func TestOpenCodeMcpToolsReadsSQLiteCache(t *testing.T) {
	home := t.TempDir()
	m := NewManager(home, home, "")
	config := json.RawMessage(`{"type":"remote","url":"https://example.com/mcp","headers":{"X-Api-Key":"test"}}`)
	if err := os.MkdirAll(filepath.Dir(m.configPath()), 0700); err != nil {
		t.Fatal(err)
	}
	cfg := `{"mcp":{"servers":{"demo":` + string(config) + `}}}`
	if err := os.WriteFile(m.configPath(), []byte(cfg), 0600); err != nil {
		t.Fatal(err)
	}
	key, ok := openCodeMcpToolsKey(config)
	if !ok {
		t.Fatal("could not compute key")
	}
	value := `{"tools":[{"name":"zeta","description":"Z","inputSchema":{"type":"object","properties":{"x":{"type":"string"}}}},{"name":"alpha","description":"A","inputSchema":null}]}`
	createOpenCodeToolsDB(t, home, key, value)

	w := httptest.NewRecorder()
	m.ServeHTTP(w, httptest.NewRequest(http.MethodGet, "/api/opencode/mcp", nil))
	if w.Code != http.StatusOK {
		t.Fatalf("status = %d: %s", w.Code, w.Body.String())
	}
	var out struct {
		Success bool                         `json:"success"`
		Tools   map[string][]openCodeMcpTool `json:"tools"`
	}
	if err := json.Unmarshal(w.Body.Bytes(), &out); err != nil {
		t.Fatal(err)
	}
	tools := out.Tools["demo"]
	if !out.Success || len(tools) != 2 || tools[0].Name != "alpha" || tools[0].InputSchema != "{}" ||
		tools[1].Name != "zeta" || tools[1].Description != "Z" {
		t.Fatalf("response = %s", w.Body.String())
	}
	if !json.Valid([]byte(tools[1].InputSchema)) {
		t.Fatalf("zeta schema = %q", tools[1].InputSchema)
	}
}

func TestOpenCodeMcpToolsToleratesMissingAndMalformedDatabase(t *testing.T) {
	home := t.TempDir()
	m := NewManager(home, home, "")
	config := json.RawMessage(`{"type":"local","command":["/bin/echo","hi"]}`)
	if err := os.MkdirAll(filepath.Dir(m.mcpPath()), 0700); err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(m.mcpPath(), []byte(`{"demo":`+string(config)+`}`), 0600); err != nil {
		t.Fatal(err)
	}
	if got := m.mcpTools(); len(got) != 0 {
		t.Fatalf("missing DB tools = %+v", got)
	}
	key, _ := openCodeMcpToolsKey(config)
	createOpenCodeToolsDB(t, home, key, `{not json`)
	if got := m.mcpTools(); len(got) != 0 {
		t.Fatalf("malformed row tools = %+v", got)
	}
	// A missing table also yields an empty map, never an error.
	path := filepath.Join(home, ".local", "share", "opencode", "opencode.db")
	_ = os.Remove(path)
	db, err := sql.Open("sqlite", path)
	if err == nil {
		_, _ = db.Exec(`CREATE TABLE other (k TEXT)`)
		db.Close()
	}
	if got := m.mcpTools(); len(got) != 0 {
		t.Fatalf("missing table tools = %+v", got)
	}
}
