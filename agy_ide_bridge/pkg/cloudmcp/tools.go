package cloudmcp

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"log"
	"sort"
	"strings"
	"time"
	"unicode/utf8"
)

// Message and response-size caps for cloud_chat_messages.
const (
	defaultMessageLimit  = 10
	defaultMessageChars  = 4000
	maxMessageLimit      = 200
	maxMessageChars      = 100000
	maxMessagesTextBytes = 1 << 20
)

// toolDef is one MCP tool description returned by tools/list.
type toolDef struct {
	Name        string                 `json:"name"`
	Description string                 `json:"description"`
	InputSchema map[string]interface{} `json:"inputSchema"`
}

// toolDefinitions returns exactly the cloud_chat_* tools, in a stable order.
func toolDefinitions() []toolDef {
	return []toolDef{
		{
			Name:        "cloud_chat_list",
			Description: "List every chat on this host across all harnesses, newest first.",
			InputSchema: objectSchema(nil, nil),
		},
		{
			Name:        "cloud_chat_new",
			Description: "Create a chat on a harness and return it.",
			InputSchema: objectSchema(map[string]interface{}{
				"agent":     agentProp(),
				"workspace": stringProp("working directory for the new chat"),
				"model":     stringProp("model id to start with"),
				"effort":    stringProp("reasoning effort for the model"),
				"title":     stringProp("chat title"),
				"parent":    stringProp("parent chat id, for an orchestrated child chat"),
			}, []string{"agent"}),
		},
		{
			Name:        "cloud_chat_prompt",
			Description: "Send a prompt to a chat, optionally waiting for it to settle.",
			InputSchema: objectSchema(map[string]interface{}{
				"id":    stringProp("chat id"),
				"agent": agentProp(),
				"text":  stringProp("prompt text"),
				"wait":  boolProp("wait until the chat stops running (default false)", false),
			}, []string{"id", "agent", "text"}),
		},
		{
			Name:        "cloud_chat_status",
			Description: "Report a chat's state and what it is waiting on.",
			InputSchema: objectSchema(map[string]interface{}{
				"id":    stringProp("chat id"),
				"agent": agentProp(),
			}, []string{"id", "agent"}),
		},
		{
			Name:        "cloud_chat_messages",
			Description: "Return a chat's latest messages, oldest first.",
			InputSchema: objectSchema(map[string]interface{}{
				"id":        stringProp("chat id"),
				"agent":     agentProp(),
				"limit":     intProp("maximum number of messages (default 10, max 200)", defaultMessageLimit),
				"max_chars": intProp("maximum characters per message (default 4000, max 100000)", defaultMessageChars),
			}, []string{"id", "agent"}),
		},
		{
			Name:        "cloud_chat_model",
			Description: "Switch a chat's model and optional reasoning effort.",
			InputSchema: objectSchema(map[string]interface{}{
				"id":     stringProp("chat id"),
				"agent":  agentProp(),
				"model":  stringProp("model id"),
				"effort": stringProp("reasoning effort"),
			}, []string{"id", "agent", "model"}),
		},
		{
			Name:        "cloud_chat_stop",
			Description: "Stop a chat's current turn when its harness supports it.",
			InputSchema: objectSchema(map[string]interface{}{
				"id":    stringProp("chat id"),
				"agent": agentProp(),
			}, []string{"id", "agent"}),
		},
		{
			Name:        "cloud_chat_children",
			Description: "List the chats recorded under a parent chat, newest first.",
			InputSchema: objectSchema(map[string]interface{}{
				"id":    stringProp("parent chat id"),
				"agent": agentProp(),
			}, []string{"id"}),
		},
		{
			Name:        "cloud_inbox_list",
			Description: "List callback inbox entries, newest first.",
			InputSchema: objectSchema(map[string]interface{}{
				"parent":        stringProp("only entries waiting for this orchestrator chat"),
				"include_acked": boolProp("include entries already delivered (default false)", false),
			}, nil),
		},
		{
			Name:        "cloud_inbox_read",
			Description: "Read one inbox entry without marking it.",
			InputSchema: objectSchema(map[string]interface{}{
				"id": stringProp("inbox entry id"),
			}, []string{"id"}),
		},
		{
			Name:        "cloud_inbox_ack",
			Description: "Mark inbox entries as delivered.",
			InputSchema: objectSchema(map[string]interface{}{
				"ids": stringArrayProp("inbox entry ids"),
			}, []string{"ids"}),
		},
	}
}

func objectSchema(props map[string]interface{}, required []string) map[string]interface{} {
	if props == nil {
		props = map[string]interface{}{}
	}
	schema := map[string]interface{}{"type": "object", "properties": props}
	if len(required) > 0 {
		schema["required"] = required
	}
	return schema
}

func agentProp() map[string]interface{} {
	return map[string]interface{}{
		"type":        "string",
		"enum":        []string{"opencode", "codex", "dsh", "agy", "claude", "fx"},
		"description": "harness hosting the chat",
	}
}

func stringProp(desc string) map[string]interface{} {
	return map[string]interface{}{"type": "string", "description": desc}
}

func boolProp(desc string, def bool) map[string]interface{} {
	return map[string]interface{}{"type": "boolean", "description": desc, "default": def}
}

func intProp(desc string, def int) map[string]interface{} {
	return map[string]interface{}{"type": "integer", "description": desc, "default": def}
}

func stringArrayProp(desc string) map[string]interface{} {
	return map[string]interface{}{
		"type":        "array",
		"items":       map[string]interface{}{"type": "string"},
		"description": desc,
	}
}

// toolContent and toolResult are the MCP tools/call result shape.
type toolContent struct {
	Type string `json:"type"`
	Text string `json:"text"`
}

type toolResult struct {
	Content []toolContent `json:"content"`
	IsError bool          `json:"isError,omitempty"`
}

func textResult(v interface{}) *toolResult {
	raw, err := json.Marshal(v)
	if err != nil {
		return errorText("cannot encode result: %v", err)
	}
	return &toolResult{Content: []toolContent{{Type: "text", Text: string(raw)}}}
}

func errorText(format string, args ...interface{}) *toolResult {
	return &toolResult{
		Content: []toolContent{{Type: "text", Text: fmt.Sprintf(format, args...)}},
		IsError: true,
	}
}

type newArgs struct {
	Agent     string `json:"agent"`
	Workspace string `json:"workspace"`
	Model     string `json:"model"`
	Effort    string `json:"effort"`
	Title     string `json:"title"`
	Parent    string `json:"parent"`
}

type promptArgs struct {
	ID    string `json:"id"`
	Agent string `json:"agent"`
	Text  string `json:"text"`
	Wait  bool   `json:"wait"`
}

type statusArgs struct {
	ID    string `json:"id"`
	Agent string `json:"agent"`
}

type messagesArgs struct {
	ID       string `json:"id"`
	Agent    string `json:"agent"`
	Limit    int    `json:"limit"`
	MaxChars int    `json:"max_chars"`
}

type modelArgs struct {
	ID     string `json:"id"`
	Agent  string `json:"agent"`
	Model  string `json:"model"`
	Effort string `json:"effort"`
}

type stopArgs struct {
	ID    string `json:"id"`
	Agent string `json:"agent"`
}

type childrenArgs struct {
	ID    string `json:"id"`
	Agent string `json:"agent"`
}

type inboxListArgs struct {
	Parent       string `json:"parent"`
	IncludeAcked bool   `json:"include_acked"`
}

type inboxReadArgs struct {
	ID string `json:"id"`
}

type inboxAckArgs struct {
	IDs []string `json:"ids"`
}

// callTool dispatches one tools/call. A malformed params envelope, an unknown
// tool name or bad arguments are protocol errors (-32602); only failures while
// executing a tool (unknown agent, harness error) come back as a result with
// isError set.
func (s *Server) callTool(ctx context.Context, raw json.RawMessage) (*toolResult, *rpcError) {
	var p struct {
		Name      string          `json:"name"`
		Arguments json.RawMessage `json:"arguments"`
	}
	if err := decodeParams(raw, &p); err != nil {
		return nil, invalidParams(err)
	}
	if p.Name == "" {
		return nil, &rpcError{Code: codeInvalidParams, Message: "invalid params: name is required"}
	}
	if len(p.Arguments) > 0 {
		var probe map[string]json.RawMessage
		if err := json.Unmarshal(p.Arguments, &probe); err != nil || probe == nil {
			return nil, &rpcError{Code: codeInvalidParams, Message: "invalid params: arguments must be an object"}
		}
	}
	switch p.Name {
	case "cloud_chat_list":
		return s.listTool(ctx), nil
	case "cloud_chat_new":
		var a newArgs
		if rpcErr := decodeToolArgs(p.Arguments, &a); rpcErr != nil {
			return nil, rpcErr
		}
		if a.Agent == "" {
			return nil, missingArg("agent")
		}
		return s.newTool(ctx, a), nil
	case "cloud_chat_prompt":
		var a promptArgs
		if rpcErr := decodeToolArgs(p.Arguments, &a); rpcErr != nil {
			return nil, rpcErr
		}
		if a.ID == "" {
			return nil, missingArg("id")
		}
		if a.Agent == "" {
			return nil, missingArg("agent")
		}
		if a.Text == "" {
			return nil, missingArg("text")
		}
		return s.promptTool(ctx, a), nil
	case "cloud_chat_status":
		var a statusArgs
		if rpcErr := decodeToolArgs(p.Arguments, &a); rpcErr != nil {
			return nil, rpcErr
		}
		if a.ID == "" {
			return nil, missingArg("id")
		}
		if a.Agent == "" {
			return nil, missingArg("agent")
		}
		return s.statusTool(ctx, a), nil
	case "cloud_chat_messages":
		var a messagesArgs
		if rpcErr := decodeToolArgs(p.Arguments, &a); rpcErr != nil {
			return nil, rpcErr
		}
		if a.ID == "" {
			return nil, missingArg("id")
		}
		if a.Agent == "" {
			return nil, missingArg("agent")
		}
		return s.messagesTool(ctx, a), nil
	case "cloud_chat_model":
		var a modelArgs
		if rpcErr := decodeToolArgs(p.Arguments, &a); rpcErr != nil {
			return nil, rpcErr
		}
		if a.ID == "" {
			return nil, missingArg("id")
		}
		if a.Agent == "" {
			return nil, missingArg("agent")
		}
		if a.Model == "" {
			return nil, missingArg("model")
		}
		return s.modelTool(ctx, a), nil
	case "cloud_chat_stop":
		var a stopArgs
		if rpcErr := decodeToolArgs(p.Arguments, &a); rpcErr != nil {
			return nil, rpcErr
		}
		if a.ID == "" {
			return nil, missingArg("id")
		}
		if a.Agent == "" {
			return nil, missingArg("agent")
		}
		return s.stopTool(ctx, a), nil
	case "cloud_chat_children":
		var a childrenArgs
		if rpcErr := decodeToolArgs(p.Arguments, &a); rpcErr != nil {
			return nil, rpcErr
		}
		if a.ID == "" {
			return nil, missingArg("id")
		}
		return s.childrenTool(a), nil
	case "cloud_inbox_list":
		var a inboxListArgs
		if rpcErr := decodeToolArgs(p.Arguments, &a); rpcErr != nil {
			return nil, rpcErr
		}
		return s.inboxListTool(a), nil
	case "cloud_inbox_read":
		var a inboxReadArgs
		if rpcErr := decodeToolArgs(p.Arguments, &a); rpcErr != nil {
			return nil, rpcErr
		}
		if a.ID == "" {
			return nil, missingArg("id")
		}
		return s.inboxReadTool(a), nil
	case "cloud_inbox_ack":
		var a inboxAckArgs
		if rpcErr := decodeToolArgs(p.Arguments, &a); rpcErr != nil {
			return nil, rpcErr
		}
		if a.IDs == nil {
			return nil, missingArg("ids")
		}
		return s.inboxAckTool(a), nil
	default:
		return nil, &rpcError{Code: codeInvalidParams, Message: "invalid params: unknown tool: " + p.Name}
	}
}

// decodeToolArgs decodes one tool's arguments, turning malformed JSON or wrong
// field types into an invalid-params error.
func decodeToolArgs(raw json.RawMessage, v interface{}) *rpcError {
	if err := decodeParams(raw, v); err != nil {
		return invalidParams(err)
	}
	return nil
}

func missingArg(name string) *rpcError {
	return &rpcError{Code: codeInvalidParams, Message: "invalid params: missing required argument: " + name}
}

func invalidParams(err error) *rpcError {
	return &rpcError{Code: codeInvalidParams, Message: "invalid params: " + err.Error()}
}

// agent resolves a tool's agent argument to its harness.
func (s *Server) agent(name string) (Harness, error) {
	if name == "" {
		return nil, errors.New("missing required argument: agent")
	}
	h, ok := s.harnesses[name]
	if !ok {
		return nil, fmt.Errorf("unknown agent: %s", name)
	}
	return h, nil
}

// listTool calls List on every harness; a failing harness is reported in
// "errors" without dropping the sessions of the others.
func (s *Server) listTool(ctx context.Context) *toolResult {
	out := struct {
		Sessions []Session         `json:"sessions"`
		Errors   map[string]string `json:"errors,omitempty"`
	}{Sessions: []Session{}}
	for _, name := range s.order {
		sessions, err := s.harnesses[name].List(ctx)
		if err != nil {
			if out.Errors == nil {
				out.Errors = map[string]string{}
			}
			out.Errors[name] = err.Error()
			continue
		}
		out.Sessions = append(out.Sessions, sessions...)
	}
	// Harnesses return their own sessions newest first; merge them into one
	// newest-first list. Sessions without a timestamp sort last, stably.
	sort.SliceStable(out.Sessions, func(i, j int) bool {
		a, b := out.Sessions[i].UpdatedAt, out.Sessions[j].UpdatedAt
		if a == 0 {
			return false
		}
		if b == 0 {
			return true
		}
		return a > b
	})
	s.mergeParents(out.Sessions)
	return textResult(out)
}

// mergeParents records the parent each harness reports for a listed chat in
// the orchestration registry: cloud_chat_new is not the only way a chat gets a
// parent, since a harness can spawn a subagent itself, and the tree must show
// those under it too. An existing record only gains a parent it lacks - its
// state, title, model and updated_at stay as they are - and a chat the registry
// does not know yet is added with an unknown state (empty: nobody read its
// status) so the tree is complete. A known parent is never overwritten or
// cleared, and only a changed record is upserted, so a list that changes
// nothing writes nothing.
func (s *Server) mergeParents(sessions []Session) {
	if s.index == nil {
		return
	}
	for _, sess := range sessions {
		parent := strings.TrimSpace(sess.Parent)
		if sess.ID == "" || parent == "" || parent == sess.ID {
			continue
		}
		rec, known := s.index.Get(sess.ID)
		if known {
			if rec.Parent != "" {
				continue
			}
			updated := rec
			updated.Parent = parent
			// Re-read right before the write: a concurrent status refresh, prompt
			// or cloud_chat_new may have moved the record on since Get returned it
			// (inbox.go's TrackStates skips the same way).
			if current, ok := s.index.Get(sess.ID); !ok || current != rec {
				continue
			}
			rec = updated
		} else {
			rec = ChatRecord{
				ID:        sess.ID,
				Agent:     sess.Agent,
				Workspace: sess.Directory,
				Parent:    parent,
				Title:     sess.Title,
				UpdatedAt: sess.UpdatedAt,
				Model:     sess.Model,
			}
			if rec.UpdatedAt == 0 {
				rec.UpdatedAt = time.Now().UnixMilli()
			}
			// A concurrent cloud_chat_new may have indexed the chat meanwhile: its record wins.
			if _, ok := s.index.Get(sess.ID); ok {
				continue
			}
		}
		if err := s.index.Upsert(rec); err != nil {
			log.Printf("cloudmcp: registry parent %s: %v", sess.ID, err)
		}
	}
}

func (s *Server) newTool(ctx context.Context, a newArgs) *toolResult {
	h, err := s.agent(a.Agent)
	if err != nil {
		return errorText("%v", err)
	}
	session, err := h.New(ctx, NewParams{Workspace: a.Workspace, Model: a.Model, Effort: a.Effort, Title: a.Title, Parent: a.Parent})
	if err != nil {
		return errorText("%v", err)
	}
	if s.index == nil || session.ID == "" {
		return textResult(session)
	}
	var state string
	if st, err := h.Status(ctx, session.ID); err == nil {
		state = contractState(st.State)
	}
	rec := ChatRecord{
		ID:        session.ID,
		Agent:     firstNonEmpty(session.Agent, a.Agent),
		Workspace: firstNonEmpty(session.Directory, a.Workspace),
		Parent:    firstNonEmpty(a.Parent, session.Parent),
		Title:     firstNonEmpty(session.Title, a.Title),
		State:     state,
		UpdatedAt: time.Now().UnixMilli(),
		Model:     firstNonEmpty(session.Model, a.Model),
	}
	// Upsert replaces the whole record: keep what this call did not report
	// again, or a re-create would drop the tree link and the known state.
	if old, ok := s.index.Get(rec.ID); ok {
		rec.Parent = firstNonEmpty(rec.Parent, old.Parent)
		rec.Title = firstNonEmpty(rec.Title, old.Title)
		rec.Model = firstNonEmpty(rec.Model, old.Model)
		rec.State = firstNonEmpty(rec.State, old.State)
	}
	if err := s.index.Upsert(rec); err != nil {
		// The chat exists on the harness: return it with the registry error
		// instead of losing it. isError stays false: a retry would create a
		// duplicate chat.
		return textResult(newResult{Session: session, Note: "registry: " + err.Error()})
	}
	return textResult(session)
}

// newResult is cloud_chat_new's result when the created chat could not be
// indexed: the session is kept, with a note about the registry failure.
type newResult struct {
	Session
	Note string `json:"note,omitempty"`
}

// promptStatus is the non-wait cloud_chat_prompt result. A failed status read
// after a successful prompt is reported here instead of as a tool error, so a
// client does not retry and duplicate the prompt.
type promptStatus struct {
	Submitted   bool    `json:"submitted"`
	Status      *Status `json:"status,omitempty"`
	StatusError string  `json:"status_error,omitempty"`
}

// waitResult is the wait cloud_chat_prompt result: the settled status (or the
// last one seen at the wait timeout), its timeout marker and submitted, so a
// confirmed prompt survives the request deadline just like the non-wait result.
type waitResult struct {
	statusResult
	Submitted bool `json:"submitted,omitempty"`
}

func (s *Server) promptTool(ctx context.Context, a promptArgs) *toolResult {
	h, err := s.agent(a.Agent)
	if err != nil {
		return errorText("%v", err)
	}
	if err := h.Prompt(ctx, a.ID, a.Text); err != nil {
		return errorText("%v", err)
	}
	if !a.Wait {
		st, err := h.Status(ctx, a.ID)
		if err != nil {
			return textResult(promptStatus{Submitted: true, StatusError: err.Error()})
		}
		s.refreshRecord(a.Agent, a.ID, st)
		return textResult(promptStatus{Submitted: true, Status: &st})
	}
	st, timedOut, err := s.wait(ctx, h, a.ID)
	if err != nil {
		// The prompt is already delivered; a status failure must not look
		// retryable or the client may send the prompt again.
		return textResult(promptStatus{Submitted: true, StatusError: err.Error()})
	}
	s.refreshRecord(a.Agent, a.ID, st)
	return textResult(waitResult{statusResult: statusResult{Status: st, TimedOut: timedOut}, Submitted: true})
}

func (s *Server) statusTool(ctx context.Context, a statusArgs) *toolResult {
	h, err := s.agent(a.Agent)
	if err != nil {
		return errorText("%v", err)
	}
	st, err := h.Status(ctx, a.ID)
	if err != nil {
		return errorText("%v", err)
	}
	s.refreshRecord(a.Agent, a.ID, st)
	return textResult(st)
}

// refreshRecord updates an indexed chat's state after a status read. Only the
// contract's four states are stored (a timed-out wait's "unknown" is not), the
// timestamp moves only when the state actually changed, and a store failure is
// logged instead of hiding the tool's own result.
func (s *Server) refreshRecord(agent, id string, st Status) {
	if s.index == nil || id == "" {
		return
	}
	state := contractState(st.State)
	if state == "" {
		return
	}
	rec, ok := s.index.Get(id)
	if !ok || rec.State == state {
		return
	}
	rec.State = state
	if rec.Agent == "" {
		rec.Agent = firstNonEmpty(st.Agent, agent)
	}
	rec.UpdatedAt = time.Now().UnixMilli()
	if err := s.index.Upsert(rec); err != nil {
		log.Printf("cloudmcp: registry refresh %s: %v", id, err)
	}
}

// contractState returns state when it is one of the states the orchestration
// contract defines and "" otherwise, so a wait timeout's "unknown" is never
// persisted.
func contractState(state string) string {
	switch state {
	case "running", "waiting", "idle", "error":
		return state
	}
	return ""
}

func (s *Server) messagesTool(ctx context.Context, a messagesArgs) *toolResult {
	h, err := s.agent(a.Agent)
	if err != nil {
		return errorText("%v", err)
	}
	limit, maxChars := a.Limit, a.MaxChars
	if limit <= 0 {
		limit = defaultMessageLimit
	}
	if limit > maxMessageLimit {
		limit = maxMessageLimit
	}
	if maxChars <= 0 {
		maxChars = defaultMessageChars
	}
	if maxChars > maxMessageChars {
		maxChars = maxMessageChars
	}
	messages, err := h.Messages(ctx, a.ID, limit, maxChars)
	if err != nil {
		return errorText("%v", err)
	}
	if messages == nil {
		messages = []Message{}
	}
	messages, truncated := fitMessages(messages, maxMessagesTextBytes)
	return textResult(messagesResult{Messages: messages, Truncated: truncated})
}

// messagesResult is the cloud_chat_messages payload.
type messagesResult struct {
	Messages  []Message `json:"messages"`
	Truncated bool      `json:"truncated,omitempty"`
}

// marshalMessages serializes the messages result exactly as it is returned.
func marshalMessages(messages []Message, truncated bool) []byte {
	raw, err := json.Marshal(messagesResult{Messages: messages, Truncated: truncated})
	if err != nil {
		// Message holds only strings and an int64, which always marshal.
		return nil
	}
	return raw
}

// fitMessages keeps the newest messages while the SERIALIZED result fits
// budget and reports whether anything was dropped or cut. Counting encoded
// bytes rather than raw text accounts for JSON escaping. The oldest entries go
// first; when even the newest message alone is too big, its text is truncated.
// Each message is encoded once up front and the sizes are accumulated, so a
// maximum-size request never re-marshals growing slices.
func fitMessages(messages []Message, budget int) ([]Message, bool) {
	if len(messages) == 0 {
		return messages, false
	}
	sizes := make([]int, len(messages))
	total := 0
	for i := range messages {
		raw, err := json.Marshal(messages[i])
		if err != nil {
			// Message holds only strings and an int64, which always marshal.
			return messages, false
		}
		sizes[i] = len(raw)
		total += sizes[i]
	}
	// size is the serialized length of a messagesResult holding n messages
	// whose encoded lengths sum to total: the empty-result envelope, the
	// messages, their separating commas and, when truncated, the marker.
	envelope := len(marshalMessages([]Message{}, false))
	truncatedEnvelope := len(marshalMessages([]Message{}, true))
	size := func(total, n int, truncated bool) int {
		if n == 0 {
			if truncated {
				return truncatedEnvelope
			}
			return envelope
		}
		env := envelope
		if truncated {
			env = truncatedEnvelope
		}
		return env + total + n - 1
	}
	if size(total, len(messages), false) <= budget {
		return messages, false
	}
	start := 0
	for start < len(messages)-1 && size(total, len(messages)-start, true) > budget {
		total -= sizes[start]
		start++
	}
	kept := messages[start:]
	if size(total, len(kept), true) <= budget {
		return kept, true
	}
	// Not even the newest message fits: keep the longest prefix of its text
	// whose serialized result fits.
	last := kept[len(kept)-1]
	lo, hi := 0, len(last.Text)
	for lo < hi {
		mid := (lo + hi + 1) / 2
		last.Text = truncateUTF8(kept[len(kept)-1].Text, mid)
		raw, err := json.Marshal(last)
		if err == nil && size(len(raw), 1, true) <= budget {
			lo = mid
		} else {
			hi = mid - 1
		}
	}
	last.Text = truncateUTF8(kept[len(kept)-1].Text, lo)
	return []Message{last}, true
}

// truncateUTF8 cuts s to at most max bytes without splitting a rune.
func truncateUTF8(s string, max int) string {
	if len(s) <= max {
		return s
	}
	for max > 0 && !utf8.RuneStart(s[max]) {
		max--
	}
	return s[:max]
}

func (s *Server) modelTool(ctx context.Context, a modelArgs) *toolResult {
	h, err := s.agent(a.Agent)
	if err != nil {
		return errorText("%v", err)
	}
	res, err := h.Model(ctx, a.ID, a.Model, a.Effort)
	if err != nil {
		return errorText("%v", err)
	}
	return textResult(res)
}

// stopTimeout bounds cloud_chat_stop's harness calls, so a hung harness cannot
// hold the whole request to its deadline after the stop already succeeded.
const stopTimeout = 5 * time.Second

// stopResult is cloud_chat_stop's payload. State is the chat's status after the
// stop when it could be read; Note explains a degraded outcome.
type stopResult struct {
	ID      string `json:"id"`
	Agent   string `json:"agent"`
	Stopped bool   `json:"stopped"`
	State   string `json:"state,omitempty"`
	Note    string `json:"note,omitempty"`
}

func (s *Server) stopTool(ctx context.Context, a stopArgs) *toolResult {
	h, err := s.agent(a.Agent)
	if err != nil {
		return errorText("%v", err)
	}
	stopper, ok := h.(Stopper)
	if !ok {
		return textResult(stopResult{ID: a.ID, Agent: a.Agent, Note: fmt.Sprintf("unsupported: %s cannot stop chats", a.Agent)})
	}
	ctx, cancel := context.WithTimeout(ctx, stopTimeout)
	defer cancel()
	if err := stopper.Stop(ctx, a.ID); err != nil {
		return errorText("stop %s (%s): %v", a.ID, a.Agent, err)
	}
	out := stopResult{ID: a.ID, Agent: a.Agent, Stopped: true}
	if st, err := h.Status(ctx, a.ID); err != nil {
		out.Note = "stopped, but status unavailable: " + err.Error()
	} else {
		out.State = st.State
	}
	return textResult(out)
}

func (s *Server) childrenTool(a childrenArgs) *toolResult {
	out := struct {
		Children []ChatRecord `json:"children"`
	}{Children: []ChatRecord{}}
	if s.index == nil {
		return textResult(out)
	}
	for _, rec := range s.index.Children(a.ID) {
		if a.Agent != "" && rec.Agent != a.Agent {
			continue
		}
		out.Children = append(out.Children, rec)
	}
	return textResult(out)
}

func (s *Server) inboxListTool(a inboxListArgs) *toolResult {
	if s.inbox == nil {
		return errorText("unsupported: orchestration store not configured")
	}
	out := struct {
		Entries []InboxEntry `json:"entries"`
	}{Entries: s.inbox.List(a.Parent, a.IncludeAcked)}
	if out.Entries == nil {
		out.Entries = []InboxEntry{}
	}
	return textResult(out)
}

func (s *Server) inboxReadTool(a inboxReadArgs) *toolResult {
	if s.inbox == nil {
		return errorText("unsupported: orchestration store not configured")
	}
	for _, entry := range s.inbox.List("", true) {
		if entry.ID == a.ID {
			return textResult(entry)
		}
	}
	return errorText("not_found: %s", a.ID)
}

func (s *Server) inboxAckTool(a inboxAckArgs) *toolResult {
	if s.inbox == nil {
		return errorText("unsupported: orchestration store not configured")
	}
	acked, err := s.inbox.Ack(a.IDs)
	if err != nil {
		// The store prefixes its own errors ("inbox: ...").
		return errorText("%v", err)
	}
	return textResult(struct {
		Acked int `json:"acked"`
	}{Acked: acked})
}

// firstNonEmpty returns the first non-empty value.
func firstNonEmpty(values ...string) string {
	for _, v := range values {
		if v != "" {
			return v
		}
	}
	return ""
}
