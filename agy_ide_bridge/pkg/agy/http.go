package agy

// The /api/agy HTTP surface: the bridge's own view of agy (status, start/stop)
// plus the session operations the cloud adapter uses, so a future app backend
// can drive agy over the same endpoint as /api/opencode.

import (
	"context"
	"encoding/json"
	"fmt"
	"io"
	"net/http"
	"strconv"
	"strings"
	"time"

	"gemini-server/pkg/cloudmcp"
)

// opTimeout bounds one HTTP operation: a cold agy start plus one ACP call.
const opTimeout = 2 * time.Minute

// maxBodyBytes caps a /api/agy request body.
const maxBodyBytes = 1 << 20

// ServeHTTP serves /api/agy and /api/agy/*.
func (m *Manager) ServeHTTP(w http.ResponseWriter, r *http.Request) {
	path := strings.TrimPrefix(r.URL.Path, "/api/agy")
	switch {
	case path == "/status" && r.Method == http.MethodGet:
		m.handleStatus(w)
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
	installed := m.Installed()
	version := ""
	if installed {
		version = m.Version()
	}
	m.mu.Lock()
	running := m.proc != nil && m.proc.alive()
	stopped := m.stopped
	m.mu.Unlock()
	writeJSON(w, http.StatusOK, map[string]interface{}{
		"success":   true,
		"installed": installed,
		"running":   running,
		"stopped":   stopped,
		"version":   version,
		"logs":      m.recentLogs(20),
	})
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
		writeJSON(w, http.StatusOK, map[string]interface{}{"success": true, "status": st, "permissions": m.PendingPermissions(id)})
	case action == "prompt" && r.Method == http.MethodPost:
		var body struct {
			Text string `json:"text"`
		}
		if !readJSON(w, r, &body) {
			return
		}
		if strings.TrimSpace(body.Text) == "" {
			writeJSON(w, http.StatusBadRequest, map[string]interface{}{"success": false, "error": "text is required"})
			return
		}
		if err := m.Prompt(ctx, id, body.Text); err != nil {
			writeJSON(w, http.StatusOK, map[string]interface{}{"success": false, "error": err.Error()})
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
