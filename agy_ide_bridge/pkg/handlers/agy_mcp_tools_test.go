package handlers

import (
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"testing"

	"gemini-server/pkg/config"
)

func writeAgyTool(t *testing.T, path, body string) {
	t.Helper()
	if err := os.MkdirAll(filepath.Dir(path), 0700); err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(path, []byte(body), 0600); err != nil {
		t.Fatal(err)
	}
}

func TestAgyMcpToolsFiltersAndReadsCache(t *testing.T) {
	home := t.TempDir()
	writeAgyTool(t, filepath.Join(home, ".gemini", "config", "mcp_config.json"), `{
		"mcpServers": {
			"tinyfish": {"enabledTools": ["search", "fetch_content"]},
			"alltools": {"disabledTools": ["blocked"]},
			"nocache": {},
			"fallback": {"enabledTools": ["legacy_tool"]}
		}
	}`)
	base := filepath.Join(home, ".gemini", "antigravity-cli", "mcp")
	writeAgyTool(t, filepath.Join(base, "tinyfish", "search.json"),
		`{"name":"search","description":"Search the web","parameters":{"type":"object","properties":{"q":{"type":"string"}}}}`)
	writeAgyTool(t, filepath.Join(base, "tinyfish", "fetch_content.json"),
		`{"description":"Fetch a page","parameters":{"type":"object"}}`)
	writeAgyTool(t, filepath.Join(base, "tinyfish", "old_tool.json"),
		`{"name":"old_tool","description":"Filtered out","parameters":{}}`)
	writeAgyTool(t, filepath.Join(base, "tinyfish", "broken.json"), `{not json`)
	writeAgyTool(t, filepath.Join(base, "tinyfish", "note.txt"), `ignored`)
	writeAgyTool(t, filepath.Join(base, "alltools", "blocked.json"), `{"name":"blocked"}`)
	writeAgyTool(t, filepath.Join(base, "alltools", "allowed.json"), `{"name":"allowed","parameters":{"type":"object"}}`)
	writeAgyTool(t, filepath.Join(home, ".gemini", "antigravity", "mcp", "fallback", "legacy_tool.json"),
		`{"name":"legacy_tool","description":"Fallback cache","parameters":{}}`)

	h := NewHandler(&config.Config{HomeDir: home}, nil)
	w := httptest.NewRecorder()
	h.AgyMcpToolsHandler(w, httptest.NewRequest("GET", "/api/mcp/agy-tools", nil))
	if w.Code != http.StatusOK {
		t.Fatalf("status = %d: %s", w.Code, w.Body.String())
	}
	var out struct {
		Success bool                     `json:"success"`
		Tools   map[string][]agyToolInfo `json:"tools"`
	}
	if err := json.Unmarshal(w.Body.Bytes(), &out); err != nil {
		t.Fatal(err)
	}
	if !out.Success {
		t.Fatalf("response = %s", w.Body.String())
	}
	tiny := out.Tools["tinyfish"]
	if len(tiny) != 2 || tiny[0].Name != "fetch_content" || tiny[1].Name != "search" {
		t.Fatalf("tinyfish tools = %+v", tiny)
	}
	if tiny[1].Description != "Search the web" || tiny[1].InputSchema == "" ||
		!json.Valid([]byte(tiny[1].InputSchema)) {
		t.Fatalf("search tool = %+v", tiny[1])
	}
	if tiny[0].Description != "Fetch a page" {
		t.Fatalf("filename fallback name/description = %+v", tiny[0])
	}
	all := out.Tools["alltools"]
	if len(all) != 1 || all[0].Name != "allowed" {
		t.Fatalf("alltools = %+v", all)
	}
	if no, ok := out.Tools["nocache"]; !ok || len(no) != 0 {
		t.Fatalf("nocache = %+v, present=%v", no, ok)
	}
	fb := out.Tools["fallback"]
	if len(fb) != 1 || fb[0].Name != "legacy_tool" || fb[0].Description != "Fallback cache" {
		t.Fatalf("fallback tools = %+v", fb)
	}
}

func TestAgyMcpToolsSkipsMalformedAndUsesLegacyConfig(t *testing.T) {
	home := t.TempDir()
	writeAgyTool(t, filepath.Join(home, ".gemini", "antigravity", "mcp_config.json"),
		`{"mcpServers":{"srv":{"enabledTools":["good"]}}}`)
	dir := filepath.Join(home, ".gemini", "antigravity-cli", "mcp", "srv")
	writeAgyTool(t, filepath.Join(dir, "bad.json"), `[1,2,3]`)
	writeAgyTool(t, filepath.Join(dir, "good.json"), `{"name":"good","parameters":null}`)
	if err := os.MkdirAll(filepath.Join(dir, "folder.json"), 0700); err != nil {
		t.Fatal(err)
	}
	h := NewHandler(&config.Config{HomeDir: home}, nil)
	w := httptest.NewRecorder()
	h.AgyMcpToolsHandler(w, httptest.NewRequest("GET", "/api/mcp/agy-tools", nil))
	var out struct {
		Success bool                     `json:"success"`
		Tools   map[string][]agyToolInfo `json:"tools"`
	}
	if err := json.Unmarshal(w.Body.Bytes(), &out); err != nil {
		t.Fatal(err)
	}
	if !out.Success || len(out.Tools["srv"]) != 1 || out.Tools["srv"][0].Name != "good" ||
		out.Tools["srv"][0].InputSchema != "{}" {
		t.Fatalf("response = %s", w.Body.String())
	}
}
