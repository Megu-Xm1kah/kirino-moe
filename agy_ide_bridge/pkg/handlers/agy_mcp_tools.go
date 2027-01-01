package handlers

import (
	"encoding/json"
	"net/http"
	"os"
	"path/filepath"
	"sort"
	"strings"
)

type agyToolInfo struct {
	Name        string `json:"name"`
	Description string `json:"description"`
	InputSchema string `json:"inputSchema"`
}

type agyMcpServerConfig struct {
	EnabledTools  *[]string `json:"enabledTools"`
	DisabledTools []string  `json:"disabledTools"`
}

type agyMcpConfig struct {
	McpServers map[string]agyMcpServerConfig `json:"mcpServers"`
}

func agyHome(h *Handler) string {
	if h != nil && h.Cfg != nil && strings.TrimSpace(h.Cfg.HomeDir) != "" {
		return h.Cfg.HomeDir
	}
	home, _ := os.UserHomeDir()
	return home
}

func readAgyMcpConfig(home string) (map[string]agyMcpServerConfig, error) {
	paths := []string{
		filepath.Join(home, ".gemini", "config", "mcp_config.json"),
		filepath.Join(home, ".gemini", "antigravity", "mcp_config.json"),
	}
	for _, path := range paths {
		data, err := os.ReadFile(path)
		if err != nil || strings.TrimSpace(string(data)) == "" {
			continue
		}
		var cfg agyMcpConfig
		if err := json.Unmarshal(data, &cfg); err != nil {
			return nil, err
		}
		if cfg.McpServers == nil {
			cfg.McpServers = map[string]agyMcpServerConfig{}
		}
		return cfg.McpServers, nil
	}
	return map[string]agyMcpServerConfig{}, nil
}

func agyToolListed(list []string, name string) bool {
	for _, item := range list {
		if strings.TrimSpace(item) == name {
			return true
		}
	}
	return false
}

func agyToolAllowed(name string, cfg agyMcpServerConfig) bool {
	if cfg.EnabledTools != nil && !agyToolListed(*cfg.EnabledTools, name) {
		return false
	}
	return !agyToolListed(cfg.DisabledTools, name)
}

func readAgyServerTools(home, server string) []agyToolInfo {
	dirs := []string{
		filepath.Join(home, ".gemini", "antigravity-cli", "mcp", server),
		filepath.Join(home, ".gemini", "antigravity", "mcp", server),
	}
	for _, dir := range dirs {
		entries, err := os.ReadDir(dir)
		if err != nil {
			continue
		}
		var tools []agyToolInfo
		for _, entry := range entries {
			if entry.IsDir() || !strings.HasSuffix(strings.ToLower(entry.Name()), ".json") {
				continue
			}
			data, err := os.ReadFile(filepath.Join(dir, entry.Name()))
			if err != nil {
				continue
			}
			var raw struct {
				Name        string          `json:"name"`
				Description string          `json:"description"`
				Parameters  json.RawMessage `json:"parameters"`
			}
			if json.Unmarshal(data, &raw) != nil {
				continue
			}
			name := strings.TrimSpace(raw.Name)
			if name == "" {
				name = strings.TrimSuffix(entry.Name(), filepath.Ext(entry.Name()))
			}
			if name == "" {
				continue
			}
			schema := "{}"
			if len(raw.Parameters) > 0 && strings.TrimSpace(string(raw.Parameters)) != "null" {
				schema = string(raw.Parameters)
			}
			tools = append(tools, agyToolInfo{
				Name: name, Description: raw.Description, InputSchema: schema,
			})
		}
		if len(tools) == 0 {
			continue
		}
		sort.Slice(tools, func(i, j int) bool { return tools[i].Name < tools[j].Name })
		seen := map[string]bool{}
		out := make([]agyToolInfo, 0, len(tools))
		for _, tool := range tools {
			if seen[tool.Name] {
				continue
			}
			seen[tool.Name] = true
			out = append(out, tool)
		}
		return out
	}
	return []agyToolInfo{}
}

func (h *Handler) AgyMcpToolsHandler(w http.ResponseWriter, r *http.Request) {
	w.Header().Set("Access-Control-Allow-Origin", "*")
	if r.Method == http.MethodOptions {
		w.WriteHeader(http.StatusOK)
		return
	}
	if r.Method != http.MethodGet {
		writeJSON(w, http.StatusMethodNotAllowed, map[string]interface{}{"success": false, "error": "GET only"})
		return
	}
	home := agyHome(h)
	servers, err := readAgyMcpConfig(home)
	if err != nil {
		writeJSON(w, http.StatusOK, map[string]interface{}{"success": false, "error": "invalid AGY MCP configuration"})
		return
	}
	tools := make(map[string][]agyToolInfo, len(servers))
	for name, cfg := range servers {
		all := readAgyServerTools(home, name)
		filtered := make([]agyToolInfo, 0, len(all))
		for _, tool := range all {
			if agyToolAllowed(tool.Name, cfg) {
				filtered = append(filtered, tool)
			}
		}
		tools[name] = filtered
	}
	writeJSON(w, http.StatusOK, map[string]interface{}{"success": true, "tools": tools})
}
