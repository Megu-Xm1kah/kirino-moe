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
	t.Setenv("XDG_DATA_HOME", "")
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
	t.Setenv("XDG_DATA_HOME", "")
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

func TestCanonicalJSONEdgeCases(t *testing.T) {
	// U+2028 (line separator) and U+2029 (paragraph separator) must stay literal, matching JS JSON.stringify.
	got, ok := canonicalJSON(map[string]interface{}{"s": "a\u2028b\u2029c"})
	want := "{\"s\":\"a\u2028b\u2029c\"}"
	if !ok || got != want {
		t.Fatalf("U+2028/U+2029 canonical = %q, want %q", got, want)
	}

	// UTF-16 code unit ordering: U+10000 encodes as surrogate pair [0xD800, 0xDC00],
	// which sorts BEFORE U+E000 [0xE000] in UTF-16 (JS), whereas UTF-8 sorts U+E000 before U+10000.
	got, ok = canonicalJSON(map[string]interface{}{
		"\uE000":     1,
		"\U00010000": 2,
	})
	want = "{\"\U00010000\":2,\"\uE000\":1}"
	if !ok || got != want {
		t.Fatalf("UTF-16 key order canonical = %q, want %q", got, want)
	}

	// Empty-string cwd must be preserved as "" rather than coerced to null.
	withEmptyCwd := json.RawMessage(`{"type":"local","command":["/bin/echo"],"cwd":""}`)
	withNullCwd := json.RawMessage(`{"type":"local","command":["/bin/echo"],"cwd":null}`)
	withAbsentCwd := json.RawMessage(`{"type":"local","command":["/bin/echo"]}`)
	kEmpty, ok1 := openCodeMcpToolsKey(withEmptyCwd)
	kNull, ok2 := openCodeMcpToolsKey(withNullCwd)
	kAbsent, ok3 := openCodeMcpToolsKey(withAbsentCwd)
	if !ok1 || !ok2 || !ok3 {
		t.Fatalf("keys ok = %v %v %v", ok1, ok2, ok3)
	}
	if kNull != kAbsent {
		t.Fatalf("null cwd key %q != absent cwd key %q", kNull, kAbsent)
	}
	if kEmpty == kNull {
		t.Fatalf("empty-string cwd key %q must differ from null cwd key", kEmpty)
	}
}

func TestParseOpenCodeConfigServersMergesLayers(t *testing.T) {
	payload := []byte(`[
		{"type":"other","info":{"mcp":{"servers":{"ignored":{"type":"remote","url":"https://ignored.example"}}}}},
		{"type":"document","path":"/home/u/.config/opencode/opencode.jsonc","info":{"mcp":{"servers":{"tinyfish":{"type":"remote","url":"https://user.example/mcp"},"shared":{"type":"remote","url":"https://old.example/mcp"}}}}},
		{"type":"document","path":"/tmp/opencode.json","info":{"mcp":{"servers":{"shared":{"type":"remote","url":"https://new.example/mcp"},"antigem_team":{"type":"local","command":["/bin/echo"]}}}}}
	]`)
	servers := parseOpenCodeConfigServers(payload)
	if len(servers) != 3 {
		t.Fatalf("len(servers) = %d, want 3: %+v", len(servers), servers)
	}
	if _, ok := servers["ignored"]; ok {
		t.Fatalf("non-document entry should be ignored")
	}
	if string(servers["tinyfish"]) != `{"type":"remote","url":"https://user.example/mcp"}` {
		t.Fatalf("tinyfish = %s", servers["tinyfish"])
	}
	if string(servers["shared"]) != `{"type":"remote","url":"https://new.example/mcp"}` {
		t.Fatalf("shared should be overridden by later layer, got %s", servers["shared"])
	}
	if string(servers["antigem_team"]) != `{"type":"local","command":["/bin/echo"]}` {
		t.Fatalf("antigem_team = %s", servers["antigem_team"])
	}
}

func TestOpenCodeDBPathAndXDG(t *testing.T) {
	home := t.TempDir()
	xdg := t.TempDir()
	m := NewManager(home, home, "")

	// Empty XDG_DATA_HOME falls back to HomeDir/.local/share/opencode/opencode.db.
	t.Setenv("XDG_DATA_HOME", "")
	wantFallback := filepath.Join(home, ".local", "share", "opencode", "opencode.db")
	if got := m.openCodeDBPath(); got != wantFallback {
		t.Fatalf("fallback dbPath = %q, want %q", got, wantFallback)
	}

	// Non-empty XDG_DATA_HOME overrides HomeDir and is used by mcpTools().
	t.Setenv("XDG_DATA_HOME", xdg)
	wantXDG := filepath.Join(xdg, "opencode", "opencode.db")
	if got := m.openCodeDBPath(); got != wantXDG {
		t.Fatalf("XDG dbPath = %q, want %q", got, wantXDG)
	}

	config := json.RawMessage(`{"type":"remote","url":"https://example.com/mcp"}`)
	if err := os.MkdirAll(filepath.Dir(m.configPath()), 0700); err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(m.configPath(), []byte(`{"mcp":{"servers":{"xdg_srv":`+string(config)+`}}}`), 0600); err != nil {
		t.Fatal(err)
	}
	key, ok := openCodeMcpToolsKey(config)
	if !ok {
		t.Fatal("could not compute key")
	}
	if err := os.MkdirAll(filepath.Dir(wantXDG), 0700); err != nil {
		t.Fatal(err)
	}
	db, err := sql.Open("sqlite", wantXDG)
	if err != nil {
		t.Fatal(err)
	}
	if _, err := db.Exec(`CREATE TABLE kv (key TEXT PRIMARY KEY, value TEXT NOT NULL)`); err != nil {
		db.Close()
		t.Fatal(err)
	}
	if _, err := db.Exec(`INSERT INTO kv (key, value) VALUES (?, ?)`, key, `{"tools":[{"name":"ping","description":"P","inputSchema":{}}]}`); err != nil {
		db.Close()
		t.Fatal(err)
	}
	db.Close()

	got := m.mcpTools()
	if len(got["xdg_srv"]) != 1 || got["xdg_srv"][0].Name != "ping" {
		t.Fatalf("XDG mcpTools = %+v", got)
	}
}

func TestFilterOpenCodeToolsByPermissions(t *testing.T) {
	tools := []openCodeMcpTool{
		{Name: "fetch_content"},
		{Name: "search"},
		{Name: "run_agent"},
	}
	rules := []openCodePermissionRule{
		{Action: "tinyfish_*", Resource: "*", Effect: "deny"},
		{Action: "tinyfish_search", Resource: "*", Effect: "allow"},
		{Action: "tinyfish_fetch_content", Resource: "*", Effect: "allow"},
	}
	got := filterOpenCodeToolsByPermissions("tinyfish", tools, rules)
	if len(got) != 2 || got[0].Name != "fetch_content" || got[1].Name != "search" {
		t.Fatalf("filtered tinyfish tools = %+v", got)
	}
}

func TestOpenCodeActionNormalizationAndWildcard(t *testing.T) {
	if got := normalizeOpenCodeMcpSegment("context 7") + "_" + normalizeOpenCodeMcpSegment("resolve.library/id"); got != "context_7_resolve_library_id" {
		t.Fatalf("normalized action = %q", got)
	}
	if !wildcardMatch("mcp-atlassian_*", normalizeOpenCodeMcpSegment("mcp-atlassian")+"_"+normalizeOpenCodeMcpSegment("get_issue")) {
		t.Fatalf("hyphenated wildcard did not match")
	}
	if !wildcardMatch("srv_foo?bar", "srv_fooxbar") || wildcardMatch("srv_foo?bar", "srv_foobar") {
		t.Fatalf("? wildcard matching failed")
	}
}

func TestOpenCodeOfflineFallbackJSONCAndMergeOrder(t *testing.T) {
	t.Setenv("XDG_DATA_HOME", "")
	home := t.TempDir()
	m := NewManager(home, home, "")
	jsoncPath := filepath.Join(home, ".config", "opencode", "opencode.jsonc")
	if err := os.MkdirAll(filepath.Dir(jsoncPath), 0700); err != nil {
		t.Fatal(err)
	}
	srv := json.RawMessage(`{"type":"remote","url":"https://example.com/mcp"}`)
	jsonc := `{
		// user comment
		"mcp": {
			"servers": {
				"tinyfish": ` + string(srv) + `,
			},
		},
		"permissions": [
			{"action": "tinyfish_*", "resource": "*", "effect": "deny"},
			{"action": "tinyfish_search", "resource": "*", "effect": "allow"},
		],
	}`
	if err := os.WriteFile(jsoncPath, []byte(jsonc), 0600); err != nil {
		t.Fatal(err)
	}
	if err := os.MkdirAll(filepath.Dir(m.configPath()), 0700); err != nil {
		t.Fatal(err)
	}
	cfg := `{"permissions":[{"action":"tinyfish_search","resource":"*","effect":"deny"},{"action":"tinyfish_fetch_content","resource":"*","effect":"allow"}]}`
	if err := os.WriteFile(m.configPath(), []byte(cfg), 0600); err != nil {
		t.Fatal(err)
	}
	key, _ := openCodeMcpToolsKey(srv)
	createOpenCodeToolsDB(t, home, key, `{"tools":[{"name":"search"},{"name":"fetch_content"},{"name":"other"}]}`)

	got := m.mcpTools()
	if len(got["tinyfish"]) != 1 || got["tinyfish"][0].Name != "fetch_content" {
		t.Fatalf("merged offline mcpTools = %+v", got)
	}
}

func TestOpenCodeMcpToolsExcludesTurnedOffServers(t *testing.T) {
	t.Setenv("XDG_DATA_HOME", "")
	home := t.TempDir()
	m := NewManager(home, home, "")
	srv := json.RawMessage(`{"type":"remote","url":"https://example.com/mcp"}`)
	if err := os.MkdirAll(filepath.Dir(m.configPath()), 0700); err != nil {
		t.Fatal(err)
	}
	cfg := `{"mcp":{"servers":{"demo":` + string(srv) + `}}}`
	if err := os.WriteFile(m.configPath(), []byte(cfg), 0600); err != nil {
		t.Fatal(err)
	}
	if err := m.setTurnedOff(t.Context(), "mcp", "demo", true); err != nil {
		t.Fatal(err)
	}
	key, _ := openCodeMcpToolsKey(srv)
	createOpenCodeToolsDB(t, home, key, `{"tools":[{"name":"ping"}]}`)

	if got := m.mcpTools(); len(got) != 0 {
		t.Fatalf("turnedOff server should be excluded, got %+v", got)
	}
}
