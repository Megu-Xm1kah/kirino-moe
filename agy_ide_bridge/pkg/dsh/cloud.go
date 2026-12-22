package dsh

// The cloud MCP adapter: DSH as one harness the native /mcp/cloud endpoint can drive
// (cloud_chat_list/new/prompt/status/messages/model, see pkg/cloudmcp). Everything goes through
// what the bridge already has: SDK calls through Manager.Call, the chat list and transcripts
// read from disk, statuses and approvals from the in-process event state, and model switches
// through the companion plugin's control socket.

import (
	"context"
	"crypto/rand"
	"encoding/json"
	"errors"
	"fmt"
	"sort"
	"strings"
	"sync"
	"time"

	"gemini-server/pkg/cloudmcp"
)

// Cloud adapts the DSH manager to cloudmcp.Harness.
type Cloud struct {
	m       *Manager
	created idSet // chats New made that dsh has not listed yet
}

var _ cloudmcp.Harness = (*Cloud)(nil)

// NewCloud returns the DSH adapter for the cloud MCP endpoint.
func NewCloud(m *Manager) *Cloud { return &Cloud{m: m} }

// maxCreatedIDs caps the pending set: a chat dsh never persists would otherwise stay forever.
const maxCreatedIDs = 64

// idSet is a small mutex-guarded set of chat ids, bounded to maxCreatedIDs with FIFO eviction.
type idSet struct {
	mu    sync.Mutex
	ids   map[string]bool
	order []string // insertion order, oldest first
}

func (s *idSet) add(id string) {
	s.mu.Lock()
	defer s.mu.Unlock()
	if s.ids == nil {
		s.ids = map[string]bool{}
	}
	if s.ids[id] {
		return
	}
	s.ids[id] = true
	s.order = append(s.order, id)
	if len(s.order) > maxCreatedIDs {
		oldest := s.order[0]
		s.order = s.order[1:]
		delete(s.ids, oldest)
	}
}

func (s *idSet) has(id string) bool {
	s.mu.Lock()
	defer s.mu.Unlock()
	return s.ids[id]
}

func (s *idSet) remove(id string) {
	s.mu.Lock()
	defer s.mu.Unlock()
	if !s.ids[id] {
		return
	}
	delete(s.ids, id)
	for i, v := range s.order {
		if v == id {
			s.order = append(s.order[:i], s.order[i+1:]...)
			break
		}
	}
}

// Name is the agent name the cloud_chat_* tools use for DSH.
func (c *Cloud) Name() string { return "dsh" }

// List returns every chat on disk, newest first (it does not need dsh running).
func (c *Cloud) List(ctx context.Context) ([]cloudmcp.Session, error) {
	infos, err := c.m.ListSessions()
	if err != nil {
		return nil, err
	}
	out := make([]cloudmcp.Session, 0, len(infos))
	for _, info := range infos {
		out = append(out, cloudSession(info))
	}
	sort.SliceStable(out, func(i, j int) bool { return out[i].UpdatedAt > out[j].UpdatedAt })
	return out, nil
}

// New makes a chat id, sets its working directory and model, and returns it without starting a
// turn: dsh has no create call, the first SDK call on the id creates the chat.
func (c *Cloud) New(ctx context.Context, p cloudmcp.NewParams) (cloudmcp.Session, error) {
	id, err := newSessionID()
	if err != nil {
		return cloudmcp.Session{}, err
	}
	model := strings.TrimSpace(p.Model)
	effort := strings.TrimSpace(p.Effort)
	if effort != "" && model == "" {
		return cloudmcp.Session{}, errors.New("dsh: an effort needs a model")
	}
	workspace := strings.TrimSpace(p.Workspace)
	if workspace != "" {
		params, err := json.Marshal(map[string]string{"sessionId": id, "path": workspace})
		if err != nil {
			return cloudmcp.Session{}, err
		}
		if _, err := c.m.Call(ctx, "session/working-directory/set", params); err != nil {
			return cloudmcp.Session{}, fmt.Errorf("dsh: set the working directory: %w", err)
		}
	}
	if model != "" {
		if _, err := c.setModel(ctx, id, model, effort); err != nil {
			return cloudmcp.Session{}, err
		}
	}
	title := strings.TrimSpace(p.Title)
	if title != "" {
		// the app's own title, as /api/dsh/sessions/{id}/rename stores it (best effort: the chat exists)
		_ = c.m.meta.update(func(mt *chatMeta) { mt.Titles[id] = title })
	}
	c.created.add(id)
	return cloudmcp.Session{
		ID:        id,
		Agent:     "dsh",
		Title:     title,
		Directory: workspace,
		Model:     model,
		UpdatedAt: time.Now().UnixMilli(),
	}, nil
}

// Prompt sends text into a chat; waiting for it to settle is the MCP server's job.
func (c *Cloud) Prompt(ctx context.Context, id, text string) error {
	if err := checkSessionID(id); err != nil {
		return err
	}
	params, err := json.Marshal(map[string]interface{}{
		"sessionId":     id,
		"contentBlocks": []map[string]string{{"type": "text", "text": text}},
	})
	if err != nil {
		return err
	}
	_, err = c.m.Call(ctx, "session/query", params)
	return err
}

// Status reports the chat's state: a pending approval or question is "waiting", else what dsh's
// session status says. An id dsh does not list is an error, except a chat New made that dsh has
// not persisted yet, which is "idle".
func (c *Cloud) Status(ctx context.Context, id string) (cloudmcp.Status, error) {
	if err := checkSessionID(id); err != nil {
		return cloudmcp.Status{}, err
	}
	st := cloudmcp.Status{Session: cloudmcp.Session{ID: id, Agent: "dsh"}}
	infos, err := c.m.ListSessions()
	if err != nil {
		return cloudmcp.Status{}, err
	}
	listed := false
	for _, info := range infos {
		if info.ID != id {
			continue
		}
		listed = true
		st.Session = cloudSession(info)
		if info.Context != nil {
			st.ContextUsed, st.ContextLimit = info.Context.Tokens, info.Context.Window
		}
		break
	}
	if listed {
		c.created.remove(id)
	} else if !c.created.has(id) {
		return cloudmcp.Status{}, fmt.Errorf("dsh: chat %q not found", id)
	}
	for _, req := range c.m.PendingRequests() {
		if req.SessionID != id {
			continue
		}
		st.State = "waiting"
		st.WaitingOn, st.Options = cloudWaiting(req)
		return st, nil
	}
	st.State = cloudState(c.m.sessionStatuses()[id])
	return st, nil
}

// Messages returns the latest messages of a chat, oldest first, each text cut to maxChars.
func (c *Cloud) Messages(ctx context.Context, id string, limit, maxChars int) ([]cloudmcp.Message, error) {
	if err := checkSessionID(id); err != nil {
		return nil, err
	}
	tail := limit
	if tail < 0 {
		tail = 0
	}
	tr, err := c.m.ReadTranscript(ctx, id, tail, 0, -1, -1)
	if err != nil {
		return nil, err
	}
	out := cloudMessages(tr.Events, maxChars)
	if limit > 0 && len(out) > limit {
		out = out[len(out)-limit:]
	}
	return out, nil
}

// Model switches a chat's model ("provider/model") and optional reasoning effort.
func (c *Cloud) Model(ctx context.Context, id, model, effort string) (cloudmcp.ModelResult, error) {
	if err := checkSessionID(id); err != nil {
		return cloudmcp.ModelResult{}, err
	}
	return c.setModel(ctx, id, model, effort)
}

// setModel is the /api/dsh/model path: make sure dsh runs and owns the chat (a new chat gets its
// folder from a working-directory read, without a turn), then select the model over the control
// socket.
func (c *Cloud) setModel(ctx context.Context, id, model, effort string) (cloudmcp.ModelResult, error) {
	provider, name := splitModelID(model)
	if provider == "" || name == "" {
		return cloudmcp.ModelResult{}, fmt.Errorf("dsh: model %q is not provider/model", model)
	}
	p, err := c.m.Ensure(ctx)
	if err != nil {
		return cloudmcp.ModelResult{}, err
	}
	if err := c.m.ensureLoaded(ctx, p, id, false); err != nil {
		return cloudmcp.ModelResult{}, err
	}
	if c.m.sessionDir(id) == "" {
		params, err := json.Marshal(map[string]string{"sessionId": id})
		if err != nil {
			return cloudmcp.ModelResult{}, err
		}
		if _, err := c.m.Call(ctx, "session/working-directory/get", params); err != nil {
			return cloudmcp.ModelResult{}, err
		}
	}
	params := map[string]string{"sessionId": id, "provider": provider, "model": name}
	if effort = strings.TrimSpace(effort); effort != "" {
		params["reasoningEffort"] = effort
	}
	if _, err := c.m.control(ctx, "setModel", params); err != nil {
		return cloudmcp.ModelResult{}, err
	}
	return cloudmcp.ModelResult{ID: id, Model: provider + "/" + name, Effort: effort}, nil
}

// --- pure mapping helpers ------------------------------------------------------------------------

// cloudSession maps one chat list entry. Parent is the chat that spawned this
// one (dsh's parentSession, set for subagent chats).
func cloudSession(info SessionInfo) cloudmcp.Session {
	return cloudmcp.Session{
		ID:        info.ID,
		Agent:     "dsh",
		Parent:    parentOf(info.ID, info.ParentSession),
		Title:     info.Title,
		Directory: info.Cwd,
		Model:     cloudModelID(info.Provider, info.Model),
		UpdatedAt: info.UpdatedAt,
	}
}

// parentOf is a chat's parent id, normalized: surrounding space dropped, and blank or the chat itself
// means none (a chat is never nested under itself).
func parentOf(id, parent string) string {
	parent = strings.TrimSpace(parent)
	if parent == "" || parent == id {
		return ""
	}
	return parent
}

// cloudModelID is the app's "provider/model" id ("" when one side is missing).
func cloudModelID(provider, model string) string {
	provider, model = strings.TrimSpace(provider), strings.TrimSpace(model)
	if provider == "" || model == "" {
		return ""
	}
	return provider + "/" + model
}

// splitModelID splits "provider/model" at the first "/"; without one the whole id is the model.
func splitModelID(id string) (string, string) {
	id = strings.TrimSpace(id)
	if i := strings.IndexByte(id, '/'); i >= 0 {
		return strings.TrimSpace(id[:i]), strings.TrimSpace(id[i+1:])
	}
	return "", id
}

// cloudState maps dsh's session status to the MCP state. dsh reports "running" and "idle";
// anything else is idle unless it names an error.
func cloudState(status string) string {
	switch strings.ToLower(strings.TrimSpace(status)) {
	case "running":
		return "running"
	case "waiting":
		return "waiting"
	case "error", "failed":
		return "error"
	default:
		return "idle"
	}
}

// cloudWaiting words a pending approval or question: what it waits on and the options to answer.
func cloudWaiting(req *PendingRequest) (string, []string) {
	switch req.Method {
	case "approval/request":
		var p struct {
			ToolName string `json:"toolName"`
			Reason   string `json:"reason"`
		}
		_ = json.Unmarshal(req.Params, &p)
		on := strings.TrimSpace(p.ToolName)
		reason := strings.TrimSpace(p.Reason)
		switch {
		case on != "" && reason != "":
			on += ": " + reason
		case on == "":
			on = reason
		}
		if on == "" {
			on = req.Method
		}
		return on, []string{"approve", "deny"}
	case "user-question/ask":
		qs := questionsOf(req.Params)
		if len(qs) == 0 {
			return "", nil
		}
		q := qs[0]
		on := firstNonEmpty(q.Question, q.Header)
		if q.Intent.Kind == "plan-review" {
			on = firstNonEmpty(q.Detail, on)
		}
		var options []string
		for _, o := range q.Options {
			if o.Label != "" {
				options = append(options, o.Label)
			}
		}
		return on, options
	}
	return "", nil
}

// cloudContentBlock is one block of a message's content.
type cloudContentBlock struct {
	Type string `json:"type"`
	Text string `json:"text"`
}

// cloudLogEvent is the part of a session log event the message list reads.
type cloudLogEvent struct {
	Type string `json:"type"`
	Time int64  `json:"time"`
	Data struct {
		Source struct {
			Kind string `json:"kind"`
		} `json:"source"`
		Content []cloudContentBlock `json:"content"`
		Message struct {
			Content []cloudContentBlock `json:"content"`
		} `json:"message"`
	} `json:"data"`
}

// user message kinds that are dsh notices, not what the user wrote (the app shows them as cards).
var cloudNoticeKinds = map[string]bool{"subagent-settled": true, "tool-jobs": true, "plan-mode": true}

// cloudMessages maps transcript events to text messages: the user's prompts and the model's
// replies, oldest first. Tool traffic, notices and injected context are left out.
func cloudMessages(events []json.RawMessage, maxChars int) []cloudmcp.Message {
	var out []cloudmcp.Message
	for _, raw := range events {
		var ev cloudLogEvent
		if json.Unmarshal(raw, &ev) != nil {
			continue
		}
		var role, text string
		switch ev.Type {
		case "user/message":
			kind := ev.Data.Source.Kind
			// an older dsh logged no source: those are the user's own messages
			if cloudNoticeKinds[kind] || (kind != "" && kind != "user") {
				continue
			}
			role, text = "user", cloudText(ev.Data.Content)
		case "assistant/message":
			role, text = "assistant", cloudText(ev.Data.Message.Content)
		default:
			continue
		}
		if text = strings.TrimSpace(text); text == "" {
			continue
		}
		out = append(out, cloudmcp.Message{Role: role, Text: cutChars(text, maxChars), Time: ev.Time})
	}
	return out
}

// cloudText joins the text blocks of a content array.
func cloudText(blocks []cloudContentBlock) string {
	var parts []string
	for _, b := range blocks {
		if b.Type == "text" && strings.TrimSpace(b.Text) != "" {
			parts = append(parts, b.Text)
		}
	}
	return strings.Join(parts, "\n")
}

// cutChars cuts s to maxChars characters (runes), marking the cut with "…"; maxChars <= 0 keeps it.
func cutChars(s string, maxChars int) string {
	if maxChars <= 0 {
		return s
	}
	r := []rune(s)
	if len(r) <= maxChars {
		return s
	}
	if maxChars == 1 {
		return "…"
	}
	return string(r[:maxChars-1]) + "…"
}

// --- ids -----------------------------------------------------------------------------------------

// newSessionID makes a root chat id in dsh's format, "session-<uuid>" (sessionIDRe).
func newSessionID() (string, error) {
	var b [16]byte
	if _, err := rand.Read(b[:]); err != nil {
		return "", err
	}
	b[6] = b[6]&0x0f | 0x40 // version 4
	b[8] = b[8]&0x3f | 0x80 // variant 10
	return fmt.Sprintf("session-%x-%x-%x-%x-%x", b[0:4], b[4:6], b[6:8], b[8:10], b[10:16]), nil
}

// checkSessionID refuses ids dsh could not own (path separators and the like).
func checkSessionID(id string) error {
	if !sessionIDRe.MatchString(id) {
		return fmt.Errorf("dsh: invalid session id %q", id)
	}
	return nil
}
