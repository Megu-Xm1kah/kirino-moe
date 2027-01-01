package agy

// The /api/agy HTTP surface: the bridge's own view of agy (status, start/stop)
// plus the session operations the cloud adapter uses, so a future app backend
// can drive agy over the same endpoint as /api/opencode.

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"math"
	"net/http"
	"strconv"
	"strings"
	"time"

	"gemini-server/pkg/cloudmcp"
	"gemini-server/pkg/procgroup"
)

// opTimeout bounds one HTTP operation: a cold agy start plus one ACP call.
const opTimeout = 2 * time.Minute

// maxBodyBytes caps a /api/agy request body.
const maxBodyBytes = 24 << 20

// ServeHTTP serves /api/agy and /api/agy/*.
func (m *Manager) ServeHTTP(w http.ResponseWriter, r *http.Request) {
	path := strings.TrimPrefix(r.URL.Path, "/api/agy")
	switch {
	case path == "/cli" || strings.HasPrefix(path, "/cli/"):
		m.cli(w, r, path)
	case path == "/status" && r.Method == http.MethodGet:
		m.handleStatus(w)
	case path == "/permissions" && r.Method == http.MethodPost:
		m.handlePermissions(w, r)
	case path == "/start" && r.Method == http.MethodPost:
		ctx, cancel := context.WithTimeout(r.Context(), opTimeout)
		defer cancel()
		if err := m.Start(ctx); err != nil {
			writeJSON(w, http.StatusOK, map[string]interface{}{"success": false, "error": err.Error()})
			return
		}
		writeJSON(w, http.StatusOK, map[string]interface{}{"success": true})
	case path == "/stop" && r.Method == http.MethodPost:
		m.StopProcessFlag()
		m.Stop()
		writeJSON(w, http.StatusOK, map[string]interface{}{"success": true})
	case path == "/models" && r.Method == http.MethodGet:
		ctx, cancel := context.WithTimeout(r.Context(), opTimeout)
		defer cancel()
		models, current, err := m.Models(ctx)
		if err != nil {
			writeJSON(w, http.StatusOK, map[string]interface{}{"success": false, "error": err.Error()})
			return
		}
		writeJSON(w, http.StatusOK, map[string]interface{}{"success": true, "models": models, "current": current})
	case path == "/usage" && r.Method == http.MethodGet:
		m.handleUsage(w, r)
	case path == "/sessions" && r.Method == http.MethodGet:
		m.handleList(w, r)
	case path == "/sessions" && r.Method == http.MethodPost:
		m.handleNew(w, r)
	case strings.HasPrefix(path, "/sessions/"):
		m.handleSession(w, r, strings.TrimPrefix(path, "/sessions/"))
	default:
		writeJSON(w, http.StatusNotFound, map[string]interface{}{"success": false, "error": "unknown endpoint: " + r.URL.Path})
	}
}

func (m *Manager) handleStatus(w http.ResponseWriter) {
	var digest string
	bin, verifyErr := m.resolveBinary(&digest)
	installed := verifyErr == nil
	problem := ""
	if verifyErr != nil {
		problem = verifyErr.Error()
	}
	version := ""
	if installed {
		version = m.versionFor(bin, digest)
	}
	m.mu.Lock()
	running := m.starting == nil && m.proc != nil && m.proc.alive()
	stopped := m.stopped
	m.mu.Unlock()
	writeJSON(w, http.StatusOK, map[string]interface{}{
		"success":   true,
		"installed": installed, "verified": installed, "error": problem,
		"running":         running,
		"stopped":         stopped,
		"skipPermissions": m.SkipPermissions(),
		"version":         version,
		"logs":            m.recentLogs(20),
	})
}

func (m *Manager) handlePermissions(w http.ResponseWriter, r *http.Request) {
	var body struct {
		SkipPermissions *bool `json:"skipPermissions"`
	}
	if !readJSON(w, r, &body) {
		return
	}
	if body.SkipPermissions == nil {
		writeJSON(w, http.StatusOK, map[string]interface{}{"success": false, "error": "skipPermissions is required"})
		return
	}
	m.SetSkipPermissions(*body.SkipPermissions)
	writeJSON(w, http.StatusOK, map[string]interface{}{"success": true, "skipPermissions": m.SkipPermissions()})
}

// usageTimeout bounds one usage fetch: two short CLI calls.
const usageTimeout = 30 * time.Second

// usageTTL is how long a successful usage answer is reused; a variable so
// tests can expire it.
var usageTTL = time.Minute

// usageWindow is one quota window: how much is left and when it resets.
type usageWindow struct {
	RemainingPercent int     `json:"remainingPercent"`
	ResetsAt         *string `json:"resetsAt"` // null when the CLI gave no time
}

// usageGroup is one group of quota windows, e.g. "Gemini Models".
type usageGroup struct {
	Title    string                 `json:"title"`
	FiveHour *usageWindow           `json:"fiveHour,omitempty"`
	Weekly   *usageWindow           `json:"weekly,omitempty"`
	Limits   map[string]usageWindow `json:"limits,omitempty"` // unknown limit titles, kept raw
}

// usageResponse is GET /api/agy/usage.
type usageResponse struct {
	Success bool         `json:"success"`
	Account string       `json:"account,omitempty"`
	Groups  []usageGroup `json:"groups,omitempty"`
	Error   string       `json:"error,omitempty"`
}

func (m *Manager) handleUsage(w http.ResponseWriter, r *http.Request) {
	ctx, cancel := context.WithTimeout(r.Context(), usageTimeout)
	defer cancel()
	if r.URL.Query().Get("force") == "true" {
		m.usageMu.Lock()
		m.usageAt = time.Time{}
		m.usageMu.Unlock()
	}
	writeJSON(w, http.StatusOK, m.Usage(ctx))
}

// Usage returns agy's account and quota windows, reusing a fresh answer.
func (m *Manager) Usage(ctx context.Context) usageResponse {
	m.usageMu.Lock()
	cached, at := m.usage, m.usageAt
	m.usageMu.Unlock()
	if cached.Success && time.Since(at) < usageTTL {
		return cached
	}
	ctx, cancel := context.WithTimeout(ctx, usageTimeout)
	defer cancel()
	res := m.fetchUsage(ctx)
	if res.Success {
		m.usageMu.Lock()
		m.usage, m.usageAt = res, time.Now()
		m.usageMu.Unlock()
	}
	return res
}

// fetchUsage asks the CLI who is signed in and what is left of the quota.
func (m *Manager) fetchUsage(ctx context.Context) usageResponse {
	bin, err := m.binary()
	if err != nil {
		return usageResponse{Error: err.Error()}
	}
	var account string
	var groups []usageGroup
	if out, e := runAgyCLI(ctx, bin, "usage", "--json"); e == nil {
		account, groups = parseUsageJSON([]byte(out))
	}
	if len(groups) > 0 && account != "" {
		return usageResponse{Success: true, Account: account, Groups: groups}
	}
	loginOut, err := runAgyCLI(ctx, bin, "login", "--status")
	if err != nil {
		return usageResponse{Error: "agy login --status: " + err.Error()}
	}
	if len(groups) > 0 {
		return usageResponse{Success: true, Account: parseAgyAccount(loginOut), Groups: groups}
	}
	usageOut, err := runAgyCLI(ctx, bin, "usage")
	if err != nil {
		return usageResponse{Error: "agy usage: " + err.Error()}
	}
	groups, err = parseAgyUsage(usageOut)
	if err != nil {
		return usageResponse{Error: err.Error()}
	}
	return usageResponse{Success: true, Account: parseAgyAccount(loginOut), Groups: groups}
}

func parseUsageJSON(data []byte) (string, []usageGroup) {
	var payload struct {
		Account string
		Groups  []usageGroup
		Usage   json.RawMessage
	}
	if json.Unmarshal(data, &payload) == nil {
		if len(payload.Groups) > 0 {
			for _, g := range payload.Groups {
				if g.Title == "" || g.Weekly == nil && g.FiveHour == nil && len(g.Limits) == 0 {
					return "", nil
				}
			}
			return payload.Account, payload.Groups
		}
		data = payload.Usage
	}
	var rows []struct {
		Group, Limit string
		Remaining    *int   `json:"remaining_percentage"`
		Reset        string `json:"reset_time"`
	}
	if json.Unmarshal(data, &rows) != nil {
		return "", nil
	}
	var groups []usageGroup
	index := make(map[string]int)
	for _, row := range rows {
		if row.Group == "" || row.Limit == "" || row.Remaining == nil {
			return "", nil
		}
		w := usageWindow{RemainingPercent: *row.Remaining}
		if row.Reset != "" {
			w.ResetsAt = &row.Reset
		}
		groups = addUsageWindow(groups, index, row.Group, row.Limit, w)
	}
	return payload.Account, groups
}

// runAgyCLI runs one agy CLI command, bounded by ctx; a variable so tests can
// fake the CLI.
var runAgyCLI = func(ctx context.Context, bin string, args ...string) (string, error) {
	cmd := CommandContext(ctx, bin, args...)
	procgroup.HideConsole(cmd)

	var out strings.Builder
	cmd.Stdout = &out
	if err := cmd.Run(); err != nil {
		return "", fmt.Errorf("agy %s: %w", strings.Join(args, " "), err)
	}
	return out.String(), nil
}

// parseAgyAccount reads the email from "Signed in as <email> (Google OAuth)."
func parseAgyAccount(out string) string {
	const prefix = "Signed in as "
	for _, raw := range strings.Split(out, "\n") {
		line := strings.TrimSpace(ansiEscape.ReplaceAllString(raw, ""))
		i := strings.Index(line, prefix)
		if i < 0 {
			continue
		}
		rest := line[i+len(prefix):]
		if j := strings.IndexAny(rest, " \t("); j >= 0 {
			rest = rest[:j]
		}
		return strings.TrimSpace(rest)
	}
	return ""
}

// parseAgyUsage reads `agy usage` lines
// "<group>\t<limit name>\t<percent>%\t<reset ISO>". Unknown limit names keep
// their raw title under Limits; a missing reset time stays null.
func parseAgyUsage(out string) ([]usageGroup, error) {
	var groups []usageGroup
	index := map[string]int{}
	for _, raw := range strings.Split(out, "\n") {
		line := strings.TrimSpace(ansiEscape.ReplaceAllString(raw, ""))
		if line == "" {
			continue
		}
		fields := strings.Split(line, "\t")
		if len(fields) < 3 {
			continue // a header or status line, not a quota line
		}
		groupTitle := strings.TrimSpace(fields[0])
		limitTitle := strings.TrimSpace(fields[1])
		percent, ok := parsePercent(fields[2])
		if groupTitle == "" || limitTitle == "" || !ok {
			continue
		}
		window := usageWindow{RemainingPercent: percent}
		if len(fields) > 3 {
			if reset := strings.TrimSpace(fields[3]); reset != "" {
				window.ResetsAt = &reset
			}
		}
		groups = addUsageWindow(groups, index, groupTitle, limitTitle, window)
	}
	if len(groups) == 0 {
		return nil, errors.New("agy usage listed no quota windows")
	}
	return groups, nil
}

func addUsageWindow(groups []usageGroup, index map[string]int, groupTitle, limitTitle string, window usageWindow) []usageGroup {
	gi, ok := index[groupTitle]
	if !ok {
		gi = len(groups)
		index[groupTitle] = gi
		groups = append(groups, usageGroup{Title: groupTitle})
	}
	g := &groups[gi]
	switch normalizeLimit(limitTitle) {
	case "fiveHour":
		g.FiveHour = &window
	case "weekly":
		g.Weekly = &window
	default:
		if g.Limits == nil {
			g.Limits = map[string]usageWindow{}
		}
		g.Limits[limitTitle] = window
	}
	return groups
}

// normalizeLimit maps agy's limit titles to the contract's fields; anything
// else keeps its raw title.
func normalizeLimit(title string) string {
	t := strings.ToLower(title)
	switch {
	case strings.Contains(t, "five hour") || strings.Contains(t, "5 hour") || strings.Contains(t, "5h"):
		return "fiveHour"
	case strings.Contains(t, "weekly") || strings.Contains(t, "week"):
		return "weekly"
	}
	return ""
}

// parsePercent reads "99%" as 99.
func parsePercent(s string) (int, bool) {
	s = strings.TrimSpace(strings.TrimSuffix(strings.TrimSpace(s), "%"))
	v, err := strconv.ParseFloat(s, 64)
	if err != nil {
		return 0, false
	}
	return int(math.Round(v)), true
}

func (m *Manager) handleList(w http.ResponseWriter, r *http.Request) {
	ctx, cancel := context.WithTimeout(r.Context(), opTimeout)
	defer cancel()
	sessions, err := m.List(ctx)
	if err != nil {
		writeJSON(w, http.StatusOK, map[string]interface{}{"success": false, "error": err.Error()})
		return
	}
	writeJSON(w, http.StatusOK, map[string]interface{}{"success": true, "sessions": sessions})
}

func (m *Manager) handleNew(w http.ResponseWriter, r *http.Request) {
	var p cloudmcp.NewParams
	if !readJSON(w, r, &p) {
		return
	}
	ctx, cancel := context.WithTimeout(r.Context(), opTimeout)
	defer cancel()
	sess, err := m.New(ctx, p)
	if err != nil {
		writeJSON(w, http.StatusOK, map[string]interface{}{"success": false, "error": err.Error(), "session": sess})
		return
	}
	writeJSON(w, http.StatusOK, map[string]interface{}{"success": true, "session": sess})
}

// handleSession serves /sessions/{id}[/{action}].
func (m *Manager) handleSession(w http.ResponseWriter, r *http.Request, rest string) {
	id, action, _ := strings.Cut(rest, "/")
	if id == "" {
		writeJSON(w, http.StatusBadRequest, map[string]interface{}{"success": false, "error": "session id is required"})
		return
	}
	ctx, cancel := context.WithTimeout(r.Context(), opTimeout)
	defer cancel()
	switch {
	case action == "" && r.Method == http.MethodGet:
		st, err := m.Status(ctx, id)
		if err != nil {
			writeJSON(w, http.StatusOK, map[string]interface{}{"success": false, "error": err.Error()})
			return
		}
		modes, mode := m.SessionModes(id)
		writeJSON(w, http.StatusOK, map[string]interface{}{"success": true, "status": st, "permissions": m.PendingPermissions(id), "modes": modes, "mode": mode})
	case action == "fork" && r.Method == http.MethodPost:
		fork, err := m.Fork(ctx, id)
		if err != nil {
			writeJSON(w, http.StatusOK, map[string]any{"success": false, "error": err.Error()})
			return
		}
		writeJSON(w, http.StatusOK, map[string]any{"success": true, "id": fork})
	case action == "events" && r.Method == "GET":
		m.eventsHTTP(ctx, w, r, id)
	case action == "turns" && r.Method == "GET":
		m.turnsHTTP(w, r, id)
	case (action == "prompt" || action == "steer" || action == "turns/prompt") && r.Method == "POST":
		var body promptBody
		if !readJSON(w, r, &body) {
			return
		}
		blocks, err := body.blocks()
		if err != nil {
			writeJSON(w, http.StatusBadRequest, map[string]interface{}{"success": false, "error": err.Error()})
			return
		}
		var receipt *turnReceipt
		if action == "turns/prompt" {
			receipt = &turnReceipt{ID: id, Scope: body.Scope, Ticket: body.Ticket}
		}
		if err := m.submitPrompt(ctx, id, body.Text, blocks, action == "steer", receipt); err != nil {
			writeJSON(w, http.StatusOK, map[string]interface{}{"success": false, "error": err.Error()})
			return
		}
		if receipt != nil {
			writeJSON(w, 200, map[string]any{"success": true, "turn": receipt})
			return
		}
		writeJSON(w, http.StatusOK, map[string]interface{}{"success": true})
	case action == "cancel" && r.Method == http.MethodPost:
		if err := m.Cancel(ctx, id); err != nil {
			writeJSON(w, http.StatusOK, map[string]interface{}{"success": false, "error": err.Error()})
			return
		}
		writeJSON(w, http.StatusOK, map[string]interface{}{"success": true})
	case action == "messages" && r.Method == http.MethodGet:
		limit, maxChars := queryInt(r, "limit", 20), queryInt(r, "maxChars", 4000)
		messages, err := m.Messages(ctx, id, limit, maxChars)
		if err != nil {
			writeJSON(w, http.StatusOK, map[string]interface{}{"success": false, "error": err.Error()})
			return
		}
		writeJSON(w, http.StatusOK, map[string]interface{}{"success": true, "messages": messages})
	case action == "model" && r.Method == http.MethodPost:
		var body struct {
			Model  string `json:"model"`
			Effort string `json:"effort"`
		}
		if !readJSON(w, r, &body) {
			return
		}
		res, err := m.Model(ctx, id, body.Model, body.Effort)
		if err != nil {
			writeJSON(w, http.StatusOK, map[string]interface{}{"success": false, "error": err.Error()})
			return
		}
		writeJSON(w, http.StatusOK, map[string]interface{}{"success": true, "result": res})
	case action == "mode" && r.Method == http.MethodPost:
		var body struct {
			ModeID string `json:"modeId"`
		}
		if !readJSON(w, r, &body) {
			return
		}
		mode, err := m.SetMode(ctx, id, body.ModeID)
		if err != nil {
			writeJSON(w, http.StatusOK, map[string]interface{}{"success": false, "error": err.Error()})
			return
		}
		writeJSON(w, http.StatusOK, map[string]interface{}{"success": true, "mode": mode})
	case action == "permission" && r.Method == http.MethodPost:
		var body struct {
			Key      string `json:"key"`
			Option   string `json:"option"`
			OptionID string `json:"optionId"`
		}
		if !readJSON(w, r, &body) {
			return
		}
		if body.Key == "" {
			writeJSON(w, http.StatusBadRequest, map[string]interface{}{"success": false, "error": "key is required"})
			return
		}
		option := body.OptionID
		if option == "" {
			option = body.Option
		}
		if err := m.ReplyPermission(ctx, id, body.Key, option); err != nil {
			writeJSON(w, http.StatusOK, map[string]interface{}{"success": false, "error": err.Error()})
			return
		}
		writeJSON(w, http.StatusOK, map[string]interface{}{"success": true})
	case action == "close" && r.Method == http.MethodPost:
		if err := m.Close(ctx, id); err != nil {
			writeJSON(w, http.StatusOK, map[string]interface{}{"success": false, "error": err.Error()})
			return
		}
		writeJSON(w, http.StatusOK, map[string]interface{}{"success": true})
	default:
		writeJSON(w, http.StatusNotFound, map[string]interface{}{"success": false, "error": fmt.Sprintf("unknown endpoint: %s %s", r.Method, r.URL.Path)})
	}
}

func queryInt(r *http.Request, name string, def int) int {
	v := strings.TrimSpace(r.URL.Query().Get(name))
	if v == "" {
		return def
	}
	n, err := strconv.Atoi(v)
	if err != nil {
		return def
	}
	return n
}

// readJSON reads a JSON body into v, answering 400 itself on failure.
func readJSON(w http.ResponseWriter, r *http.Request, v interface{}) bool {
	raw, err := io.ReadAll(io.LimitReader(r.Body, maxBodyBytes+1))
	if err != nil {
		writeJSON(w, http.StatusBadRequest, map[string]interface{}{"success": false, "error": "cannot read the request body"})
		return false
	}
	if len(raw) > maxBodyBytes {
		writeJSON(w, http.StatusRequestEntityTooLarge, map[string]interface{}{"success": false, "error": "request body too large"})
		return false
	}
	if len(strings.TrimSpace(string(raw))) == 0 {
		return true // an empty body means "no arguments"
	}
	if err := json.Unmarshal(raw, v); err != nil {
		writeJSON(w, http.StatusBadRequest, map[string]interface{}{"success": false, "error": "invalid JSON: " + err.Error()})
		return false
	}
	return true
}

func writeJSON(w http.ResponseWriter, status int, v interface{}) {
	w.Header().Set("Content-Type", "application/json")
	w.WriteHeader(status)
	_ = json.NewEncoder(w).Encode(v)
}
