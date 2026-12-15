package dsh

import (
	"encoding/json"
	"errors"
	"io"
	"net/http"
	"os"
	"path/filepath"
	"sort"
	"strings"
	"sync"
)

// Approvals: how much a dsh chat may do before it asks. dsh has no sandbox on Android, so its own policy asks almost
// never; the companion plugin gates tool calls itself (controlPluginJS, tools/pre-execute) and dsh's own approval
// request carries the question to the app. The bridge keeps the modes in antigem/approvals.json, which the plugin reads
// again whenever the file changed, so a switch applies to the next tool call without a restart:
//
//	{"default": "ask", "sessions": {"session-…": "full"}, "allow": {"session-…": ["bash"]}}
//
// Modes: "ask" (asks before commands, file changes, web access, MCP tools and anything else that is not a read or a
// search), "edits" (file changes run without asking), "full" (nothing asks). "allow" holds the tools a chat's user
// allowed for the rest of that chat. A subagent's chat follows its root chat.
//
//	GET  /api/dsh/approvals          the file's content (default "ask" when it was never written)
//	POST /api/dsh/approvals {"default"?, "session_id"?, "mode"?, "allow_tool"?, "reset_allow"?}

const (
	ApprovalAsk   = "ask"
	ApprovalEdits = "edits"
	ApprovalFull  = "full"
)

// Approvals is antigem/approvals.json.
type Approvals struct {
	Default  string              `json:"default"`
	Sessions map[string]string   `json:"sessions"`
	Allow    map[string][]string `json:"allow"`
}

func validApprovalMode(m string) bool { return m == ApprovalAsk || m == ApprovalEdits || m == ApprovalFull }

func (l layout) approvalsFile() string { return filepath.Join(l.rtDir(), "approvals.json") }

var approvalsMu sync.Mutex

// loadApprovals reads the file; a missing or broken one is the default (ask, nothing per chat).
func (m *Manager) loadApprovals() Approvals {
	a := Approvals{}
	if b, err := os.ReadFile(m.l.approvalsFile()); err == nil {
		_ = json.Unmarshal(b, &a)
	}
	if !validApprovalMode(a.Default) {
		a.Default = ApprovalAsk
	}
	if a.Sessions == nil {
		a.Sessions = map[string]string{}
	}
	if a.Allow == nil {
		a.Allow = map[string][]string{}
	}
	return a
}

func (m *Manager) saveApprovals(a Approvals) error {
	b, err := json.MarshalIndent(a, "", "  ")
	if err != nil {
		return err
	}
	return writeFileAtomic(m.l.approvalsFile(), append(b, '\n'), 0o600)
}

// approvalChange is one POST /api/dsh/approvals.
type approvalChange struct {
	Default    string `json:"default"`
	SessionID  string `json:"session_id"`
	Mode       string `json:"mode"`
	AllowTool  string `json:"allow_tool"`
	ResetAllow bool   `json:"reset_allow"`
}

// applyApprovalChange changes the stored modes and returns the new state.
func (m *Manager) applyApprovalChange(c approvalChange) (Approvals, error) {
	approvalsMu.Lock()
	defer approvalsMu.Unlock()
	a := m.loadApprovals()
	sid := strings.TrimSpace(c.SessionID)
	if c.Default != "" {
		if !validApprovalMode(c.Default) {
			return a, errors.New("unknown approval mode " + c.Default)
		}
		a.Default = c.Default
	}
	if c.Mode != "" || c.AllowTool != "" || c.ResetAllow {
		if sid == "" {
			return a, errors.New("session_id is needed")
		}
	}
	if c.Mode != "" {
		if !validApprovalMode(c.Mode) {
			return a, errors.New("unknown approval mode " + c.Mode)
		}
		a.Sessions[sid] = c.Mode
	}
	if c.ResetAllow {
		delete(a.Allow, sid)
	}
	if t := strings.TrimSpace(c.AllowTool); t != "" {
		list := a.Allow[sid]
		found := false
		for _, x := range list {
			found = found || x == t
		}
		if !found {
			list = append(list, t)
			sort.Strings(list)
			a.Allow[sid] = list
		}
	}
	return a, m.saveApprovals(a)
}

// forgetApprovals drops deleted chats from the file.
func (m *Manager) forgetApprovals(ids []string) {
	approvalsMu.Lock()
	defer approvalsMu.Unlock()
	if _, err := os.Stat(m.l.approvalsFile()); err != nil {
		return
	}
	a := m.loadApprovals()
	changed := false
	for _, id := range ids {
		if _, ok := a.Sessions[id]; ok {
			delete(a.Sessions, id)
			changed = true
		}
		if _, ok := a.Allow[id]; ok {
			delete(a.Allow, id)
			changed = true
		}
	}
	if changed {
		_ = m.saveApprovals(a)
	}
}

func (m *Manager) handleApprovals(w http.ResponseWriter, r *http.Request) {
	switch r.Method {
	case http.MethodGet:
		approvalsMu.Lock()
		a := m.loadApprovals()
		approvalsMu.Unlock()
		writeJSON(w, http.StatusOK, map[string]interface{}{"success": true, "approvals": a})
	case http.MethodPost:
		var c approvalChange
		if err := json.NewDecoder(http.MaxBytesReader(w, r.Body, 1<<14)).Decode(&c); err != nil && err != io.EOF {
			badRequest(w, "invalid JSON")
			return
		}
		a, err := m.applyApprovalChange(c)
		if err != nil {
			fail(w, err)
			return
		}
		writeJSON(w, http.StatusOK, map[string]interface{}{"success": true, "approvals": a})
	default:
		badRequest(w, "GET or POST")
	}
}
