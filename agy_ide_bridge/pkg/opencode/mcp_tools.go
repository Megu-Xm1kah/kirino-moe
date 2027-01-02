package opencode

import (
	"bytes"
	"context"
	"crypto/sha256"
	"database/sql"
	"encoding/hex"
	"encoding/json"
	"fmt"
	"net/url"
	"os"
	"path/filepath"
	"sort"
	"strings"
	"time"
	"unicode/utf16"

	_ "modernc.org/sqlite"
)

type openCodeMcpTool struct {
	Name        string `json:"name"`
	Description string `json:"description"`
	InputSchema string `json:"inputSchema"`
}

// openCodeMcpToolsKey computes OpenCode's cache key for one MCP server config.
func openCodeMcpToolsKey(raw json.RawMessage) (string, bool) {
	var cfg struct {
		Type        string                 `json:"type"`
		URL         string                 `json:"url"`
		Headers     map[string]interface{} `json:"headers"`
		Command     []string               `json:"command"`
		Cwd         *string                `json:"cwd"`
		Environment map[string]interface{} `json:"environment"`
		Codemode    *bool                  `json:"codemode"`
	}
	if json.Unmarshal(raw, &cfg) != nil {
		return "", false
	}
	var obj map[string]interface{}
	if cfg.Type == "remote" {
		var headers interface{}
		if len(cfg.Headers) > 0 {
			headers = cfg.Headers
		}
		codemode := true
		if cfg.Codemode != nil {
			codemode = *cfg.Codemode
		}
		obj = map[string]interface{}{
			"workspaceID": nil,
			"type":        "remote",
			"url":         cfg.URL,
			"credential":  nil,
			"headers":     headers,
			"codemode":    codemode,
			"timeout":     nil,
			"protocol":    nil,
			"oauth":       nil,
			"disabled":    nil,
			"pool":        nil,
		}
	} else {
		var cwd, environment interface{}
		if cfg.Cwd != nil {
			cwd = *cfg.Cwd
		}
		if len(cfg.Environment) > 0 {
			environment = cfg.Environment
		}
		obj = map[string]interface{}{
			"workspaceID": nil,
			"type":        "local",
			"command":     cfg.Command,
			"cwd":         cwd,
			"environment": environment,
			"timeout":     nil,
			"protocol":    nil,
			"disabled":    nil,
			"pool":        nil,
			"codemode":    nil,
		}
	}
	canonical, ok := canonicalJSON(obj)
	if !ok {
		return "", false
	}
	sum := sha256.Sum256([]byte(canonical))
	return "mcp/tools/" + hex.EncodeToString(sum[:]), true
}

func lessUTF16(a, b string) bool {
	ua := utf16.Encode([]rune(a))
	ub := utf16.Encode([]rune(b))
	n := len(ua)
	if len(ub) < n {
		n = len(ub)
	}
	for i := 0; i < n; i++ {
		if ua[i] != ub[i] {
			return ua[i] < ub[i]
		}
	}
	return len(ua) < len(ub)
}

func jsQuoteString(buf *bytes.Buffer, s string) {
	buf.WriteByte('"')
	for _, r := range s {
		switch r {
		case '"':
			buf.WriteString(`\"`)
		case '\\':
			buf.WriteString(`\\`)
		case '\b':
			buf.WriteString(`\b`)
		case '\f':
			buf.WriteString(`\f`)
		case '\n':
			buf.WriteString(`\n`)
		case '\r':
			buf.WriteString(`\r`)
		case '\t':
			buf.WriteString(`\t`)
		default:
			if r < 0x20 {
				fmt.Fprintf(buf, `\u%04x`, r)
			} else {
				buf.WriteRune(r)
			}
		}
	}
	buf.WriteByte('"')
}

func writeCanonicalJSON(buf *bytes.Buffer, v interface{}) bool {
	switch val := v.(type) {
	case nil:
		buf.WriteString("null")
		return true
	case bool:
		if val {
			buf.WriteString("true")
		} else {
			buf.WriteString("false")
		}
		return true
	case string:
		jsQuoteString(buf, val)
		return true
	case []string:
		if val == nil {
			buf.WriteString("null")
			return true
		}
		buf.WriteByte('[')
		for i, item := range val {
			if i > 0 {
				buf.WriteByte(',')
			}
			jsQuoteString(buf, item)
		}
		buf.WriteByte(']')
		return true
	case []interface{}:
		if val == nil {
			buf.WriteString("null")
			return true
		}
		buf.WriteByte('[')
		for i, item := range val {
			if i > 0 {
				buf.WriteByte(',')
			}
			if !writeCanonicalJSON(buf, item) {
				return false
			}
		}
		buf.WriteByte(']')
		return true
	case map[string]interface{}:
		if val == nil {
			buf.WriteString("null")
			return true
		}
		keys := make([]string, 0, len(val))
		for k := range val {
			keys = append(keys, k)
		}
		sort.Slice(keys, func(i, j int) bool { return lessUTF16(keys[i], keys[j]) })
		buf.WriteByte('{')
		for i, k := range keys {
			if i > 0 {
				buf.WriteByte(',')
			}
			jsQuoteString(buf, k)
			buf.WriteByte(':')
			if !writeCanonicalJSON(buf, val[k]) {
				return false
			}
		}
		buf.WriteByte('}')
		return true
	default:
		b, err := json.Marshal(val)
		if err != nil {
			return false
		}
		buf.Write(b)
		return true
	}
}

func canonicalJSON(v interface{}) (string, bool) {
	var buf bytes.Buffer
	if !writeCanonicalJSON(&buf, v) {
		return "", false
	}
	return buf.String(), true
}

func compactSchema(raw json.RawMessage) string {
	if len(raw) == 0 || strings.TrimSpace(string(raw)) == "null" {
		return "{}"
	}
	var buf bytes.Buffer
	if err := json.Compact(&buf, raw); err != nil {
		return "{}"
	}
	return buf.String()
}

func parseOpenCodeTools(value []byte) ([]openCodeMcpTool, bool) {
	var payload struct {
		Tools []struct {
			Name        string          `json:"name"`
			Description string          `json:"description"`
			InputSchema json.RawMessage `json:"inputSchema"`
		} `json:"tools"`
	}
	if json.Unmarshal(value, &payload) != nil {
		return nil, false
	}
	seen := map[string]bool{}
	tools := make([]openCodeMcpTool, 0, len(payload.Tools))
	for _, t := range payload.Tools {
		name := strings.TrimSpace(t.Name)
		if name == "" || seen[name] {
			continue
		}
		seen[name] = true
		tools = append(tools, openCodeMcpTool{
			Name: name, Description: t.Description, InputSchema: compactSchema(t.InputSchema),
		})
	}
	sort.Slice(tools, func(i, j int) bool { return tools[i].Name < tools[j].Name })
	return tools, true
}

type openCodePermissionRule struct {
	Action   string `json:"action"`
	Resource string `json:"resource"`
	Effect   string `json:"effect"`
}

type openCodeConfigEntry struct {
	Type string `json:"type"`
	Info struct {
		Mcp struct {
			Servers map[string]json.RawMessage `json:"servers"`
		} `json:"mcp"`
		Permissions []openCodePermissionRule `json:"permissions"`
	} `json:"info"`
}

func parseOpenCodeConfig(data []byte) (map[string]json.RawMessage, []openCodePermissionRule) {
	var entries []openCodeConfigEntry
	if err := json.Unmarshal(data, &entries); err != nil {
		return nil, nil
	}
	merged := map[string]json.RawMessage{}
	var rules []openCodePermissionRule
	for _, entry := range entries {
		if entry.Type != "document" {
			continue
		}
		for name, raw := range entry.Info.Mcp.Servers {
			if len(raw) == 0 || strings.TrimSpace(string(raw)) == "null" {
				continue
			}
			merged[name] = raw
		}
		rules = append(rules, entry.Info.Permissions...)
	}
	return merged, rules
}

func parseOpenCodeConfigServers(data []byte) map[string]json.RawMessage {
	servers, _ := parseOpenCodeConfig(data)
	return servers
}

func parseOpenCodeConfigFile(data []byte, isJSONC bool) (map[string]json.RawMessage, []openCodePermissionRule) {
	if isJSONC {
		data = stripJSONC(data)
	}
	var cfg struct {
		Mcp struct {
			Servers map[string]json.RawMessage `json:"servers"`
		} `json:"mcp"`
		Permissions []openCodePermissionRule `json:"permissions"`
	}
	if json.Unmarshal(data, &cfg) != nil {
		return nil, nil
	}
	return cfg.Mcp.Servers, cfg.Permissions
}

func (m *Manager) mcpConfigForTools() (map[string]json.RawMessage, []openCodePermissionRule) {
	if m.Running() {
		ctx, cancel := context.WithTimeout(context.Background(), 3*time.Second)
		var raw json.RawMessage
		err := m.callLive(ctx, "GET", "/api/config", nil, &raw)
		cancel()
		if err == nil && len(raw) > 0 {
			if live, rules := parseOpenCodeConfig(raw); len(live) > 0 {
				return live, rules
			}
		}
	}
	merged := map[string]json.RawMessage{}
	var rules []openCodePermissionRule
	if strings.TrimSpace(m.HomeDir) != "" {
		jsoncPath := filepath.Join(m.HomeDir, ".config", "opencode", "opencode.jsonc")
		if data, err := os.ReadFile(jsoncPath); err == nil {
			servers, r := parseOpenCodeConfigFile(data, true)
			for name, raw := range servers {
				if len(raw) == 0 || strings.TrimSpace(string(raw)) == "null" {
					continue
				}
				merged[name] = raw
			}
			rules = append(rules, r...)
		}
	}
	if data, err := os.ReadFile(m.configPath()); err == nil {
		servers, r := parseOpenCodeConfigFile(data, false)
		for name, raw := range servers {
			if len(raw) == 0 || strings.TrimSpace(string(raw)) == "null" {
				continue
			}
			merged[name] = raw
		}
		rules = append(rules, r...)
	}
	if len(merged) == 0 {
		if servers, err := m.loadMcp(); err == nil && servers != nil {
			return servers, rules
		}
	}
	return merged, rules
}

func normalizeOpenCodeMcpSegment(s string) string {
	var b strings.Builder
	b.Grow(len(s))
	for _, r := range s {
		if (r >= 'a' && r <= 'z') || (r >= 'A' && r <= 'Z') || (r >= '0' && r <= '9') || r == '_' || r == '-' {
			b.WriteRune(r)
		} else {
			b.WriteByte('_')
		}
	}
	return b.String()
}

func wildcardMatch(pattern, value string) bool {
	p := []rune(pattern)
	v := []rune(value)
	pi, vi := 0, 0
	starIdx := -1
	matchIdx := 0
	for vi < len(v) {
		if pi < len(p) && (p[pi] == '?' || p[pi] == v[vi]) {
			pi++
			vi++
		} else if pi < len(p) && p[pi] == '*' {
			starIdx = pi
			matchIdx = vi
			pi++
		} else if starIdx != -1 {
			pi = starIdx + 1
			matchIdx++
			vi = matchIdx
		} else {
			return false
		}
	}
	for pi < len(p) && p[pi] == '*' {
		pi++
	}
	return pi == len(p)
}

func filterOpenCodeToolsByPermissions(server string, tools []openCodeMcpTool, rules []openCodePermissionRule) []openCodeMcpTool {
	if len(rules) == 0 || len(tools) == 0 {
		return tools
	}
	prefix := normalizeOpenCodeMcpSegment(server) + "_"
	out := make([]openCodeMcpTool, 0, len(tools))
	for _, t := range tools {
		action := prefix + normalizeOpenCodeMcpSegment(t.Name)
		lastEffect := ""
		for _, rule := range rules {
			if wildcardMatch(rule.Action, action) && wildcardMatch(rule.Resource, "*") {
				lastEffect = strings.ToLower(strings.TrimSpace(rule.Effect))
			}
		}
		if lastEffect == "deny" {
			continue
		}
		out = append(out, t)
	}
	return out
}

func (m *Manager) openCodeDBPath() string {
	if xdg := strings.TrimSpace(os.Getenv("XDG_DATA_HOME")); xdg != "" {
		return filepath.Join(xdg, "opencode", "opencode.db")
	}
	if strings.TrimSpace(m.HomeDir) == "" {
		return ""
	}
	return filepath.Join(m.HomeDir, ".local", "share", "opencode", "opencode.db")
}

func openCodeReadOnlyDSN(path string) string {
	u := url.URL{Scheme: "file", Path: filepath.ToSlash(path)}
	q := u.Query()
	q.Set("mode", "ro")
	q.Add("_pragma", "busy_timeout(5000)")
	u.RawQuery = q.Encode()
	return u.String()
}

func (m *Manager) mcpTools() map[string][]openCodeMcpTool {
	result := map[string][]openCodeMcpTool{}
	servers, rules := m.mcpConfigForTools()
	off := m.turnedOff("mcp")
	dbPath := m.openCodeDBPath()
	if len(servers) == 0 || dbPath == "" {
		return result
	}
	if fi, err := os.Stat(dbPath); err != nil || fi.IsDir() {
		return result
	}
	db, err := sql.Open("sqlite", openCodeReadOnlyDSN(dbPath))
	if err != nil {
		return result
	}
	defer db.Close()
	db.SetMaxOpenConns(1)
	ctx, cancel := context.WithTimeout(context.Background(), 3*time.Second)
	defer cancel()
	_, _ = db.ExecContext(ctx, "PRAGMA busy_timeout=5000")
	_, _ = db.ExecContext(ctx, "PRAGMA query_only=ON")

	for name, raw := range servers {
		if off[name] {
			continue
		}
		key, ok := openCodeMcpToolsKey(raw)
		if !ok {
			continue
		}
		var value string
		if err := db.QueryRowContext(ctx, "SELECT value FROM kv WHERE key = ?", key).Scan(&value); err != nil {
			continue
		}
		tools, ok := parseOpenCodeTools([]byte(value))
		if !ok {
			continue
		}
		tools = filterOpenCodeToolsByPermissions(name, tools, rules)
		if len(tools) > 0 {
			result[name] = tools
		}
	}
	return result
}
