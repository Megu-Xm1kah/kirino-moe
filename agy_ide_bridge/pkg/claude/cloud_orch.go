package claude

// The cloud MCP adapter: Claude Code as one harness of the cloud orchestrator
// (package cloudmcp, docs/ORCH-CONTRACT.md). A chat is one of the CLI's own
// sessions: the transcript files are the list and the message source, the live
// Session processes carry the turns, and stopping a turn is the same
// interrupt control request the app writes.

import (
	"context"
	"crypto/rand"
	"encoding/json"
	"errors"
	"fmt"
	"os"
	"sort"
	"strings"
	"time"

	"gemini-server/pkg/cloudmcp"
)

const (
	// cloudAgentName is this harness's name in cloud_chat_* arguments.
	cloudAgentName = "claude"
	// cloudMessageLimit caps Messages when the caller gives no limit, like
	// the OpenCode reference adapter.
	cloudMessageLimit = 20
	// cloudHistoryMaxBytes bounds one Messages read: the newest whole turns
	// within it are kept, so a huge transcript is never read in full.
	cloudHistoryMaxBytes = 8 << 20
)

// OrchCloud adapts the Claude Code manager to cloudmcp.Harness. It is safe for
// concurrent use.
type OrchCloud struct {
	m *Manager
}

var (
	_ cloudmcp.Harness = (*OrchCloud)(nil)
	_ cloudmcp.Stopper = (*OrchCloud)(nil)
)

// NewOrchCloud returns the Claude Code adapter of the cloud MCP endpoint.
func NewOrchCloud(m *Manager) *OrchCloud { return &OrchCloud{m: m} }

// Name is the agent name used in tool arguments.
func (c *OrchCloud) Name() string { return cloudAgentName }

// List returns every Claude chat on this host, newest first, subagent chats
// included (read-only; the app nests them under their chat).
func (c *OrchCloud) List(ctx context.Context) ([]cloudmcp.Session, error) {
	if err := ctx.Err(); err != nil {
		return nil, err
	}
	models := c.sessionModels()
	sums := c.m.ListSessions()
	out := make([]cloudmcp.Session, 0, len(sums))
	for _, sum := range sums {
		out = append(out, cloudSessionOf(sum, models[sum.ID]))
	}
	sort.SliceStable(out, func(i, j int) bool { return out[i].UpdatedAt > out[j].UpdatedAt })
	return out, nil
}

// sessionModels is the saved model of every custom-provider chat, read once
// for a whole list (SessionModelRef reads the file per call).
func (c *OrchCloud) sessionModels() map[string]string {
	c.m.provMu.Lock()
	defer c.m.provMu.Unlock()
	return c.m.loadProvidersLocked().Sessions
}

// cloudSessionOf maps one sidebar entry to the cloud contract. Parent is the
// chat or subagent that started this one (subagent transcripts carry it).
func cloudSessionOf(sum SessionSummary, model string) cloudmcp.Session {
	return cloudmcp.Session{
		ID:        sum.ID,
		Agent:     cloudAgentName,
		Parent:    parentOf(sum.ID, sum.ParentID),
		Title:     sum.Title,
		Directory: sum.Cwd,
		Model:     model,
		UpdatedAt: sum.UpdatedAt,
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

// New makes a chat id and its spawn options; Claude has no create call, so the
// first prompt starts it (spawnLocked passes --session-id=<id>). The title is
// not stored: Claude keeps titles in the transcript that first turn writes.
func (c *OrchCloud) New(ctx context.Context, p cloudmcp.NewParams) (cloudmcp.Session, error) {
	if err := ctx.Err(); err != nil {
		return cloudmcp.Session{}, err
	}
	id, err := newCloudID()
	if err != nil {
		return cloudmcp.Session{}, err
	}
	s := c.m.Session(id)
	s.Configure(SpawnOptions{
		Cwd:    strings.TrimSpace(p.Workspace),
		Model:  strings.TrimSpace(p.Model),
		Effort: strings.TrimSpace(p.Effort),
	})
	// read back what the session will spawn with: Configure normalizes (e.g. "default" clears a value).
	s.mu.Lock()
	opts := s.opts
	s.mu.Unlock()
	return cloudmcp.Session{
		ID:        id,
		Agent:     cloudAgentName,
		Directory: opts.Cwd,
		Model:     opts.Model,
		UpdatedAt: time.Now().UnixMilli(),
	}, nil
}

// Prompt sends text as the user message the app writes, so the CLI replays it
// like any other prompt.
func (c *OrchCloud) Prompt(ctx context.Context, id, text string) error {
	if err := ctx.Err(); err != nil {
		return err
	}
	if strings.TrimSpace(text) == "" {
		return errors.New("claude: the prompt text is empty")
	}
	// A known chat only: Session(id) would make a session for any id and spawn a
	// process for it. A transcript without a live session is the legit resume path.
	if !c.knownChat(id) {
		return notFound(id)
	}
	uuid, err := newCloudID()
	if err != nil {
		return err
	}
	line, err := cloudPromptFrame(uuid, id, text)
	if err != nil {
		return err
	}
	return c.m.Session(id).Write(line)
}

// knownChat reports whether id names a chat the bridge knows: a session it holds
// (New's or one being run) or a transcript on disk (a chat to resume).
func (c *OrchCloud) knownChat(id string) bool {
	return c.m.Existing(id) != nil || c.m.FindTranscript(id) != ""
}

// notFound is the contract's error for an unknown chat.
func notFound(id string) error { return fmt.Errorf("not_found: %s", id) }

// cloudPromptFrame is one ClaudeUserMessage (the app's protocol): a user
// message with one text block, its chat, and no parent tool call.
func cloudPromptFrame(uuid, sessionID, text string) ([]byte, error) {
	return json.Marshal(map[string]interface{}{
		"uuid": uuid,
		"message": map[string]interface{}{
			"role":    "user",
			"content": []map[string]string{{"type": "text", "text": text}},
		},
		"type":               "user",
		"session_id":         sessionID,
		"parent_tool_use_id": nil,
	})
}

// Status reports the chat's state: a pending approval or question is
// "waiting", a turn in flight is "running", the last turn's failure is
// "error", else "idle".
func (c *OrchCloud) Status(ctx context.Context, id string) (cloudmcp.Status, error) {
	if err := ctx.Err(); err != nil {
		return cloudmcp.Status{}, err
	}
	st := cloudmcp.Status{Session: cloudmcp.Session{ID: id, Agent: cloudAgentName}}
	found := false
	s := c.m.Existing(id)
	if s != nil {
		found = true
		s.mu.Lock()
		st.Directory = s.opts.Cwd
		st.Model = s.opts.Model
		if !s.lastActivity.IsZero() {
			st.UpdatedAt = s.lastActivity.UnixMilli()
		}
		s.mu.Unlock()
	}
	if info, ok := c.transcriptSession(id); ok {
		found = true
		model := st.Model // a live session knows the model it runs; the transcript does not
		st.Session = info
		if model != "" {
			st.Model = model
		}
	}
	if !found {
		return cloudmcp.Status{}, fmt.Errorf("claude: chat %q not found", id)
	}
	if s == nil {
		st.State = "idle"
		return st, nil
	}
	s.mu.Lock()
	defer s.mu.Unlock()
	if req, ok := pendingAttentionLocked(s); ok {
		st.State = "waiting"
		st.WaitingOn, st.Options = cloudWaiting(req)
		return st, nil
	}
	switch {
	case s.pendingTurns > 0:
		st.State = "running"
	case s.attn.failed || s.exitErr != "":
		// attn is wiped when the process exits; exitErr keeps a crashed or failed turn visible.
		st.State = "error"
	default:
		st.State = "idle"
	}
	return st, nil
}

// transcriptSession summarizes a chat's transcript file, when it has one
// (a subagent's own transcript included).
func (c *OrchCloud) transcriptSession(id string) (cloudmcp.Session, bool) {
	path := c.m.FindTranscript(id)
	sidechain := false
	if path == "" {
		path = c.m.findSubagentTranscript(id)
		sidechain = path != ""
	}
	if path == "" {
		return cloudmcp.Session{}, false
	}
	fi, err := os.Stat(path)
	if err != nil {
		return cloudmcp.Session{}, false
	}
	sum, ok := summarizeFile(path, fi.Size(), sidechain)
	sum.ID = id
	sum.UpdatedAt = fi.ModTime().UnixMilli()
	if !ok {
		return cloudmcp.Session{ID: id, Agent: cloudAgentName, UpdatedAt: sum.UpdatedAt}, true
	}
	return cloudSessionOf(sum, ""), true
}

// pendingAttentionLocked is one pending approval or question, if any. Requests
// are picked by sorted id so the choice is stable (the map keeps no order).
func pendingAttentionLocked(s *Session) (attnRequest, bool) {
	if len(s.attn.pending) == 0 {
		return attnRequest{}, false
	}
	keys := make([]string, 0, len(s.attn.pending))
	for k := range s.attn.pending {
		keys = append(keys, k)
	}
	sort.Strings(keys)
	return s.attn.pending[keys[0]], true
}

// cloudWaiting words a pending approval or question: what it waits on and the
// answers it offers.
func cloudWaiting(req attnRequest) (string, []string) {
	if req.question != "" {
		return req.question, questionOptions(req.input)
	}
	if _, text := claudeStep(req.toolName, req.input); text != "" {
		return text, []string{"allow", "deny"}
	}
	if req.toolName != "" {
		return req.toolName, []string{"allow", "deny"}
	}
	return "approval requested", []string{"allow", "deny"}
}

// questionOptions are the labels of a simple AskUserQuestion's choices.
func questionOptions(raw json.RawMessage) []string {
	questions, _ := inputMap(raw)["questions"].([]interface{})
	if len(questions) == 0 {
		return nil
	}
	q, _ := questions[0].(map[string]interface{})
	opts, _ := q["options"].([]interface{})
	var out []string
	for _, o := range opts {
		if om, ok := o.(map[string]interface{}); ok {
			if label := str(om, "label"); label != "" {
				out = append(out, label)
			}
		}
	}
	return out
}

// Messages returns the latest text messages, oldest first, each cut to
// maxChars (0 = whole). Finding the main chain scans the transcript once but
// keeps only line positions (bounded memory, the same read the history
// endpoint does); cloudHistoryMaxBytes bounds what is then decoded, and the
// decode loop stops when ctx does.
func (c *OrchCloud) Messages(ctx context.Context, id string, limit, maxChars int) ([]cloudmcp.Message, error) {
	if err := ctx.Err(); err != nil {
		return nil, err
	}
	if limit <= 0 {
		limit = cloudMessageLimit
	}
	plan, err := c.m.planHistory(id, 0, nil)
	if err != nil {
		return nil, err
	}
	if len(plan.lines) == 0 {
		return []cloudmcp.Message{}, nil
	}
	plan.tail(cloudHistoryMaxBytes, -1)
	out := []cloudmcp.Message{}
	err = plan.each(func(raw []byte) error {
		if err := ctx.Err(); err != nil {
			return err
		}
		out = append(out, cloudMessagesOf(raw, maxChars)...)
		return nil
	})
	if err != nil {
		return nil, err
	}
	if len(out) > limit {
		out = out[len(out)-limit:]
	}
	return out, nil
}

// cloudMessagesOf maps one transcript entry to the text messages it carries:
// the user's prompt or the assistant's text blocks. Tool calls, tool results
// and the CLI's meta lines are left out.
func cloudMessagesOf(raw []byte, maxChars int) []cloudmcp.Message {
	var l transcriptLine
	if json.Unmarshal(raw, &l) != nil || l.IsMeta || (l.Type != "user" && l.Type != "assistant") {
		return nil
	}
	var msg struct {
		Content json.RawMessage `json:"content"`
	}
	if json.Unmarshal(l.Message, &msg) != nil {
		return nil
	}
	text := contentText(msg.Content)
	if strings.TrimSpace(text) == "" {
		return nil
	}
	return []cloudmcp.Message{{Role: l.Type, Text: cutCloudText(text, maxChars), Time: cloudTime(l.Timestamp)}}
}

// contentText joins the text blocks of a message's content; a user message's
// tool results are not text and are skipped.
func contentText(raw json.RawMessage) string {
	var s string
	if json.Unmarshal(raw, &s) == nil {
		return s
	}
	var blocks []struct {
		Type string `json:"type"`
		Text string `json:"text"`
	}
	if json.Unmarshal(raw, &blocks) != nil {
		return ""
	}
	var parts []string
	for _, b := range blocks {
		if b.Type == "text" && strings.TrimSpace(b.Text) != "" {
			parts = append(parts, b.Text)
		}
	}
	return strings.Join(parts, "\n\n")
}

// cloudTime reads a transcript timestamp as unix milliseconds (0 when bad).
func cloudTime(ts string) int64 {
	t, err := time.Parse(time.RFC3339Nano, strings.TrimSpace(ts))
	if err != nil {
		return 0
	}
	return t.UnixMilli()
}

// cutCloudText shortens s to maxChars runes (0 or less: whole).
func cutCloudText(s string, maxChars int) string {
	if maxChars <= 0 {
		return s
	}
	r := []rune(s)
	if len(r) <= maxChars {
		return s
	}
	return string(r[:maxChars])
}

// Model switches the chat's model and reasoning effort. They are launch flags,
// so a live idle process is restarted to apply them now; a running turn keeps
// its process and the next prompt uses the new settings.
func (c *OrchCloud) Model(ctx context.Context, id, model, effort string) (cloudmcp.ModelResult, error) {
	if err := ctx.Err(); err != nil {
		return cloudmcp.ModelResult{}, err
	}
	model, effort = strings.TrimSpace(model), strings.TrimSpace(effort)
	if model == "" && effort == "" {
		return cloudmcp.ModelResult{}, errors.New("claude: a model or an effort is required")
	}
	if !c.knownChat(id) {
		return cloudmcp.ModelResult{}, notFound(id)
	}
	s := c.m.Session(id)
	s.Configure(SpawnOptions{Model: model, Effort: effort})
	if st := s.State(); st.Live && !st.Busy {
		s.Restart()
	}
	s.mu.Lock()
	defer s.mu.Unlock()
	return cloudmcp.ModelResult{ID: id, Model: s.opts.Model, Effort: s.opts.Effort}, nil
}

// Stop interrupts the chat's running turn with the control request the app
// sends; the process stays up and the chat keeps its history. It fails when
// there is no running turn, so cloud_chat_stop reports stopped:false.
func (c *OrchCloud) Stop(ctx context.Context, id string) error {
	if err := ctx.Err(); err != nil {
		return err
	}
	s := c.m.Existing(id)
	if s == nil {
		return notFound(id)
	}
	requestID, err := newCloudID()
	if err != nil {
		return err
	}
	line, err := json.Marshal(map[string]interface{}{
		"type":       "control_request",
		"request_id": requestID,
		"request":    map[string]string{"subtype": "interrupt"},
	})
	if err != nil {
		return err
	}
	// Under the session lock: the process can exit between a check and the write, and Write would
	// then start a fresh one. An interrupt only ever goes to a live turn.
	s.mu.Lock()
	defer s.mu.Unlock()
	if s.cmd == nil || s.stdin == nil {
		return fmt.Errorf("claude: chat %s is not running", id)
	}
	if s.pendingTurns == 0 && len(s.attn.pending) == 0 {
		return fmt.Errorf("claude: no turn is running in chat %s", id)
	}
	return s.writeLocked(line)
}

// newCloudID makes a random UUID v4: the shape of Claude chat, message and
// control request ids.
func newCloudID() (string, error) {
	var b [16]byte
	if _, err := rand.Read(b[:]); err != nil {
		return "", err
	}
	b[6] = b[6]&0x0f | 0x40 // version 4
	b[8] = b[8]&0x3f | 0x80 // variant 10
	return fmt.Sprintf("%x-%x-%x-%x-%x", b[0:4], b[4:6], b[6:8], b[8:10], b[10:16]), nil
}
