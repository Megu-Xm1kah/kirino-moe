package agy

import (
	"encoding/json"
	"os"
	"path/filepath"
	"sort"
	"strings"
)

// mcpFingerprint is the canonical form of one mcpServers() answer, stored
// per loaded session so a later config change (a server added or revoked)
// can be detected and applied by closing and resuming the session.
func mcpFingerprint(servers []any) string {
	raw, err := json.Marshal(servers)
	if err != nil {
		return ""
	}
	return string(raw)
}

func pairs(values map[string]string) []map[string]string {
	keys := make([]string, 0, len(values))
	for k := range values {
		keys = append(keys, k)
	}
	sort.Strings(keys)
	out := make([]map[string]string, 0, len(keys))
	for _, k := range keys {
		out = append(out, map[string]string{"name": k, "value": values[k]})
	}
	return out
}

// Only forward configured entries that ACP can represent without losing
// constraints. Keep scoped relay URLs and headers exactly as configured.
// AGY itself owns any entries with native-only options (tool filters, cwd).
func (m *Manager) mcpServers() []any {
	out := []any{}
	if m.HomeDir == "" {
		return out
	}
	var data []byte
	for _, dir := range []string{"config", "antigravity"} {
		raw, err := os.ReadFile(filepath.Join(m.HomeDir, ".gemini", dir, "mcp_config.json"))
		if os.IsNotExist(err) {
			continue
		}
		if err != nil {
			return out
		}
		if strings.TrimSpace(string(raw)) != "" {
			data = raw
			break
		}
	}
	var cfg struct{ MCPServers map[string]json.RawMessage }
	if json.Unmarshal(data, &cfg) != nil {
		return out
	}
	names := []string{}
	for name := range cfg.MCPServers {
		names = append(names, name)
	}
	sort.Strings(names)
	for _, name := range names {
		var spec struct {
			Disabled                      bool
			Enabled                       *bool
			Command, ServerURL, URL, Type string
			Args                          []string
			Env, Headers                  map[string]string
		}
		dec := json.NewDecoder(strings.NewReader(string(cfg.MCPServers[name])))
		dec.DisallowUnknownFields()
		if dec.Decode(&spec) != nil || spec.Disabled || spec.Enabled != nil && !*spec.Enabled || name == "" {
			continue
		}
		url := spec.ServerURL
		if url == "" {
			url = spec.URL
		}
		if url != "" && spec.Command == "" && (strings.HasPrefix(url, "https://") || strings.HasPrefix(url, "http://")) {
			typ := spec.Type
			if typ == "" {
				typ = "http"
			}
			if typ == "http" || typ == "sse" {
				out = append(out, map[string]any{"name": name, "type": typ, "url": url, "headers": pairs(spec.Headers)})
			}
		} else if url == "" && spec.Command != "" && (spec.Type == "" || spec.Type == "stdio") {
			if spec.Args == nil {
				spec.Args = []string{}
			}
			out = append(out, map[string]any{"name": name, "command": spec.Command, "args": spec.Args, "env": pairs(spec.Env)})
		}
	}
	return out
}
