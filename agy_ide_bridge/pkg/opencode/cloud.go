package opencode

// The cloud MCP adapter: one OpenCode harness for the /mcp/cloud server (package cloudmcp), backed by the same
// in-process `opencode serve` API the rest of this package talks to. The server owns MCP framing and the wait loop;
// this file only maps its Harness calls to the v2 HTTP API.

import (
	"context"
	"crypto/rand"
	"errors"
	"fmt"
	"net/http"
	"net/url"
	"sort"
	"strconv"
	"strings"
	"sync"
	"time"

	"gemini-server/pkg/cloudmcp"
)

// cloudAgent is this harness's name in cloudmcp tool arguments.
const cloudAgent = "opencode"

// permissionDecisions are the replies POST /session/{id}/permission/{requestID}/reply accepts.
var permissionDecisions = []string{"once", "always", "reject"}

// Cloud is the OpenCode adapter of the cloud MCP server. It holds only the Manager, which is safe for concurrent use.
type Cloud struct {
	m *Manager
}

var _ cloudmcp.Harness = (*Cloud)(nil)

// NewCloud makes the OpenCode adapter. m must be the bridge's OpenCode manager.
func NewCloud(m *Manager) *Cloud { return &Cloud{m: m} }

// Name is the agent name used in tool arguments.
func (c *Cloud) Name() string { return cloudAgent }

// List returns every session on this host, newest first, sub-agent sessions included (the app nests them under
// their chat). The API pages 200 sessions at a time and answers cursor.next until the last page, so every page is read.
func (c *Cloud) List(ctx context.Context) ([]cloudmcp.Session, error) {
	return listSessions(ctx, func(ctx context.Context, cursor string) (sessionPage, error) {
		path := "/api/session?limit=" + strconv.Itoa(sessionListPageSize)
		if cursor != "" {
			path += "&cursor=" + url.QueryEscape(cursor)
		}
		var res sessionPage
		if err := c.m.Call(ctx, http.MethodGet, path, nil, &res); err != nil {
			return sessionPage{}, err
		}
		return res, nil
	})
}

// New creates a session, in p.Workspace when one is given.
func (c *Cloud) New(ctx context.Context, p cloudmcp.NewParams) (cloudmcp.Session, error) {
	body := createSessionBody{}
	if workspace := strings.TrimSpace(p.Workspace); workspace != "" {
		body.Location = &locationRef{Directory: workspace}
	}
	if model := strings.TrimSpace(p.Model); model != "" {
		ref := modelRefFromString(model)
		ref.Variant = strings.TrimSpace(p.Effort)
		body.Model = &ref
	}
	var res struct {
		Data sessionInfo `json:"data"`
	}
	if err := c.m.Call(ctx, http.MethodPost, "/api/session", body, &res); err != nil {
		return cloudmcp.Session{}, err
	}
	if res.Data.ID == "" {
		return cloudmcp.Session{}, errors.New("opencode: session create returned no id")
	}
	// An effort is a model variant, and the create body carries it only with a model: when only an effort was
	// asked for, apply it to the model the new session got. The session exists already, so a failure returns it
	// (and names it in the error): a retry can use that id instead of creating a duplicate.
	if effort := strings.TrimSpace(p.Effort); effort != "" && body.Model == nil {
		created := sessionOf(res.Data)
		var ref modelRef
		if res.Data.Model != nil {
			ref = *res.Data.Model
		}
		if ref.ID == "" {
			return created, fmt.Errorf("opencode: session %s was created but effort %q cannot be applied: it has no model", res.Data.ID, effort)
		}
		ref.Variant = effort
		path := "/api/session/" + url.PathEscape(res.Data.ID) + "/model"
		if err := c.m.Call(ctx, http.MethodPost, path, modelBody{Model: ref}, nil); err != nil {
			return created, fmt.Errorf("opencode: session %s was created but setting effort %q failed: %w", res.Data.ID, effort, err)
		}
		res.Data.Model = &ref
	}
	// The title is applied after the create, as the app does (POST /session has no title in the body it sends).
	// Best effort: a title that cannot be saved must not lose the session that was made.
	if title := strings.TrimSpace(p.Title); title != "" {
		path := "/api/session/" + url.PathEscape(res.Data.ID)
		if err := c.m.Call(ctx, http.MethodPatch, path, map[string]string{"title": title}, nil); err == nil {
			res.Data.Title = title
		}
	}
	return sessionOf(res.Data), nil
}

// Prompt sends text into a session as a user message.
func (c *Cloud) Prompt(ctx context.Context, id, text string) error {
	// The API takes a message id (nullable); the app always makes one in OpenCode's own format, so the queued
	// prompt sorts with the stored messages.
	body := promptBody{ID: newMessageID(), Text: text}
	return c.m.Call(ctx, http.MethodPost, "/api/session/"+url.PathEscape(id)+"/prompt", body, nil)
}

// Status reports a session's state, what it waits on, and its context window.
func (c *Cloud) Status(ctx context.Context, id string) (cloudmcp.Status, error) {
	info, err := c.session(ctx, id)
	if err != nil {
		return cloudmcp.Status{}, err
	}
	// What the session waits on (approvals, questions). A failure here only loses that detail, not the status.
	var perms struct {
		Data []permissionRequest `json:"data"`
	}
	_ = c.m.Call(ctx, http.MethodGet, "/api/session/"+url.PathEscape(id)+"/permission", nil, &perms)
	var forms struct {
		Data []formInfo `json:"data"`
	}
	_ = c.m.Call(ctx, http.MethodGet, "/api/session/"+url.PathEscape(id)+"/form", nil, &forms)
	st := statusOf(info, perms.Data, forms.Data)
	st.ContextUsed, st.ContextLimit = c.contextUsage(ctx, id)
	return st, nil
}

// contextUsage reads how full the session's context window is (the same call the app makes for its context chip).
// The endpoint is the only source of context usage: the session's token totals are cumulative usage over every
// turn, not what the window holds now, so they are no fallback. A read that fails stays unknown.
func (c *Cloud) contextUsage(ctx context.Context, id string) (used, limit int64) {
	var res struct {
		Data struct {
			EstimatedTotal int64 `json:"estimatedTotal"`
			Window         struct {
				Limit int64 `json:"limit"`
			} `json:"window"`
		} `json:"data"`
	}
	path := "/api/experimental/session/" + url.PathEscape(id) + "/context/usage?topItems=1"
	if err := c.m.Call(ctx, http.MethodGet, path, nil, &res); err != nil {
		return 0, 0
	}
	return res.Data.EstimatedTotal, res.Data.Window.Limit
}

// The message API caps one page at 200; one Messages call reads at most 10 pages.
const (
	maxMessagePageSize  = 200
	messageListMaxPages = 10
)

// Messages returns the newest messages, oldest first, each text cut to maxChars (0 = whole). A page holds raw
// messages (tool steps, markers), so older pages are read until limit text messages are collected: the newest page
// alone can hold no text at all, and a page boundary can fall inside a turn.
func (c *Cloud) Messages(ctx context.Context, id string, limit, maxChars int) ([]cloudmcp.Message, error) {
	if limit <= 0 {
		limit = 20
	}
	// A full page whatever limit is: a page of raw messages is mostly steps and markers, so a page as small
	// as limit would spend the page cap without finding one line of text.
	pageSize := maxMessagePageSize
	out := []cloudmcp.Message{}
	cursor := ""
	for pages := 0; pages < messageListMaxPages; pages++ {
		var res struct {
			Data   []messageInfo `json:"data"`
			Cursor struct {
				Next string `json:"next"`
			} `json:"cursor"`
		}
		// The cursor already carries the order: the API rejects "cursor cannot be combined with order",
		// so order is only sent for the first page.
		path := "/api/session/" + url.PathEscape(id) + "/message?limit=" + strconv.Itoa(pageSize)
		if cursor != "" {
			path += "&cursor=" + url.QueryEscape(cursor)
		} else {
			path += "&order=desc"
		}
		if err := c.m.Call(ctx, http.MethodGet, path, nil, &res); err != nil {
			return nil, err
		}
		// the page is newest first; its mapped messages are oldest first, so they go before what was read already
		out = append(messagesOf(res.Data, maxChars), out...)
		if len(out) >= limit || res.Cursor.Next == "" {
			break
		}
		cursor = res.Cursor.Next
	}
	if len(out) > limit {
		out = out[len(out)-limit:]
	}
	return out, nil
}

// Stop interrupts the session's running turn (the same call the app's stop button makes).
func (c *Cloud) Stop(ctx context.Context, id string) error {
	return c.m.Call(ctx, http.MethodPost, "/api/session/"+url.PathEscape(id)+"/interrupt", nil, nil)
}

// Model switches a session's model and optional reasoning effort (OpenCode calls the effort a variant).
func (c *Cloud) Model(ctx context.Context, id, model, effort string) (cloudmcp.ModelResult, error) {
	ref := modelRefFromString(strings.TrimSpace(model))
	ref.Variant = strings.TrimSpace(effort)
	body := modelBody{Model: ref}
	if err := c.m.Call(ctx, http.MethodPost, "/api/session/"+url.PathEscape(id)+"/model", body, nil); err != nil {
		return cloudmcp.ModelResult{}, err
	}
	return modelResultOf(id, ref), nil
}

// session reads one session.
func (c *Cloud) session(ctx context.Context, id string) (sessionInfo, error) {
	var res struct {
		Data sessionInfo `json:"data"`
	}
	if err := c.m.Call(ctx, http.MethodGet, "/api/session/"+url.PathEscape(id), nil, &res); err != nil {
		return sessionInfo{}, err
	}
	if res.Data.ID == "" {
		return sessionInfo{}, fmt.Errorf("opencode: session %q not found", id)
	}
	return res.Data, nil
}

// ------------------------------------------------------------------ JSON shapes of the v2 API

// sessionInfo is Session.Info (GET /api/session, /api/session/{id}). The same object is in every list item.
type sessionInfo struct {
	ID       string      `json:"id"`
	ParentID string      `json:"parentID"`
	Agent    string      `json:"agent"`
	Model    *modelRef   `json:"model"`
	Tokens   *tokenUsage `json:"tokens"`
	// Outcome of the last turn: "succeeded", "failed" or "interrupted" (absent while one runs, or before any).
	Outcome  string      `json:"outcome"`
	Time     sessionTime `json:"time"`
	Title    string      `json:"title"`
	Location locationRef `json:"location"`
}

// sessionPage is one GET /api/session answer: a page of sessions and the cursor of the next page.
type sessionPage struct {
	Data   []sessionInfo `json:"data"`
	Cursor struct {
		Next string `json:"next"`
	} `json:"cursor"`
}

// modelRef is Model.Ref: {id, providerID, variant}; variant is OpenCode's reasoning effort.
type modelRef struct {
	ID         string `json:"id"`
	ProviderID string `json:"providerID,omitempty"`
	Variant    string `json:"variant,omitempty"`
}

// tokenUsage is TokenUsage.Info, the session's totals.
type tokenUsage struct {
	Input     int64 `json:"input"`
	Output    int64 `json:"output"`
	Reasoning int64 `json:"reasoning"`
	Cache     struct {
		Read  int64 `json:"read"`
		Write int64 `json:"write"`
	} `json:"cache"`
}

// sessionTime is Session.Info.time: created/updated in unix ms, busy when the last turn started, idle when it ended.
type sessionTime struct {
	Created  int64 `json:"created"`
	Updated  int64 `json:"updated"`
	Busy     int64 `json:"busy"`
	Idle     int64 `json:"idle"`
	Archived int64 `json:"archived"`
}

// locationRef is Location.PublicRef.
type locationRef struct {
	Directory string `json:"directory"`
}

// createSessionBody is the writable part of session.create.
type createSessionBody struct {
	Location *locationRef `json:"location,omitempty"`
	Model    *modelRef    `json:"model,omitempty"`
}

// promptBody is session.prompt's body; files, agents, skills, delivery and resume are left at their defaults.
type promptBody struct {
	ID   string `json:"id,omitempty"`
	Text string `json:"text"`
}

// modelBody is session.switchModel's body.
type modelBody struct {
	Model modelRef `json:"model"`
}

// permissionRequest is Permission.Request (GET /api/session/{id}/permission).
type permissionRequest struct {
	ID        string   `json:"id"`
	SessionID string   `json:"sessionID"`
	Action    string   `json:"action"`
	Resources []string `json:"resources"`
	Save      []string `json:"save"`
	Message   string   `json:"message"`
}

// formInfo is Form.Info (GET /api/session/{id}/form).
type formInfo struct {
	ID        string                 `json:"id"`
	SessionID string                 `json:"sessionID"`
	Title     string                 `json:"title"`
	Metadata  map[string]interface{} `json:"metadata"`
	Fields    []formField            `json:"fields"`
}

// formField is one Form.Field (string, number, integer, boolean, multiselect or external).
type formField struct {
	Key         string       `json:"key"`
	Title       string       `json:"title"`
	Description string       `json:"description"`
	Type        string       `json:"type"`
	Placeholder string       `json:"placeholder"`
	Hidden      bool         `json:"hidden"`
	Options     []formOption `json:"options"`
}

// formOption is Form.Option.
type formOption struct {
	Value       string `json:"value"`
	Label       string `json:"label"`
	Description string `json:"description"`
}

// messageInfo is the part of Session.Message.Info the cloud tools use: the type, the time, a user message's text
// and an assistant step's content parts.
type messageInfo struct {
	ID      string        `json:"id"`
	Type    string        `json:"type"`
	Text    string        `json:"text"`
	Time    messageTime   `json:"time"`
	Content []contentPart `json:"content"`
}

type messageTime struct {
	Created int64 `json:"created"`
}

// contentPart is one entry of an assistant message's content: text, reasoning or tool.
type contentPart struct {
	Type string `json:"type"`
	Text string `json:"text"`
}

// ------------------------------------------------------------------ pure mappings (tested in cloud_test.go)

// GET /api/session pages 200 sessions at a time; List stops after 1000 sessions or 20 pages, whichever comes
// first, so a server that never clears its cursor cannot loop forever.
const (
	sessionListPageSize    = 200
	sessionListMaxSessions = 1000
	sessionListMaxPages    = 20
)

// listSessions reads session pages, following cursor.next until it is empty, and returns every session newest
// first. A failed page is an error, never a partial list. Hard safety cap: 1000 sessions or 20 pages, whichever
// comes first.
func listSessions(ctx context.Context, fetch func(context.Context, string) (sessionPage, error)) ([]cloudmcp.Session, error) {
	out := []cloudmcp.Session{}
	cursor := ""
	for pages := 0; pages < sessionListMaxPages; pages++ {
		page, err := fetch(ctx, cursor)
		if err != nil {
			return nil, err
		}
		out = append(out, sessionsOf(page.Data)...)
		if page.Cursor.Next == "" || len(out) >= sessionListMaxSessions {
			break
		}
		cursor = page.Cursor.Next
	}
	if len(out) > sessionListMaxSessions {
		out = out[:sessionListMaxSessions]
	}
	sort.SliceStable(out, func(i, j int) bool { return out[i].UpdatedAt > out[j].UpdatedAt })
	return out, nil
}

// sessionsOf maps a page's Session.Info entries to the cloud contract, dropping entries without an id.
func sessionsOf(items []sessionInfo) []cloudmcp.Session {
	out := make([]cloudmcp.Session, 0, len(items))
	for _, s := range items {
		if s.ID != "" {
			out = append(out, sessionOf(s))
		}
	}
	return out
}

// sessionOf maps Session.Info to the cloud contract. Agent is the harness, so a mixed list says where each chat lives.
// Parent is the session that spawned this one (a sub-agent chat), so the app can nest it under its chat.
func sessionOf(s sessionInfo) cloudmcp.Session {
	return cloudmcp.Session{
		ID:        s.ID,
		Agent:     cloudAgent,
		Parent:    parentOf(s.ID, s.ParentID),
		Title:     s.Title,
		Directory: s.Location.Directory,
		Model:     modelRefString(s.Model),
		UpdatedAt: s.Time.Updated,
	}
}

// parentOf is a session's parent id, normalized: surrounding space dropped, and blank or the session
// itself means none (a chat is never nested under itself).
func parentOf(id, parent string) string {
	parent = strings.TrimSpace(parent)
	if parent == "" || parent == id {
		return ""
	}
	return parent
}

// modelRefString is Model.Ref as "provider/model" (just the id when the provider is unknown).
func modelRefString(m *modelRef) string {
	if m == nil || m.ID == "" {
		return ""
	}
	if m.ProviderID == "" {
		return m.ID
	}
	return m.ProviderID + "/" + m.ID
}

// modelRefFromString splits "provider/model" at the first "/" (the model id may itself contain slashes).
func modelRefFromString(s string) modelRef {
	provider, id, ok := strings.Cut(strings.TrimSpace(s), "/")
	if !ok {
		return modelRef{ID: provider}
	}
	return modelRef{ID: id, ProviderID: provider}
}

// modelResultOf is a model switch's reply: the chat id, the model as "provider/model", and the variant as effort.
func modelResultOf(id string, ref modelRef) cloudmcp.ModelResult {
	return cloudmcp.ModelResult{ID: id, Model: modelRefString(&ref), Effort: ref.Variant}
}

// statusOf derives the state from the session plus what waits for an answer. A turn that started after the last
// idle marker is running (time.busy > time.idle); a pending approval or question is waiting, whatever the turn does;
// the last turn's outcome says whether it ended in an error.
func statusOf(s sessionInfo, perms []permissionRequest, forms []formInfo) cloudmcp.Status {
	st := cloudmcp.Status{Session: sessionOf(s)}
	switch {
	case len(perms) > 0:
		st.State = "waiting"
		st.WaitingOn = permissionPrompt(perms[0])
		st.Options = append([]string(nil), permissionDecisions...)
	case len(forms) > 0:
		st.State = "waiting"
		st.WaitingOn = formPrompt(forms[0])
		st.Options = formOptions(forms[0])
	case s.running():
		st.State = "running"
	case s.Outcome == "failed":
		st.State = "error"
	default:
		st.State = "idle"
	}
	return st
}

// running reports a turn in progress: one started after the last time the session went idle (or never yet idle).
func (s sessionInfo) running() bool {
	return s.Time.Busy > 0 && (s.Time.Idle == 0 || s.Time.Busy > s.Time.Idle)
}

// permissionPrompt words a pending approval: why it was asked, else the action and its first resource.
func permissionPrompt(p permissionRequest) string {
	if msg := strings.TrimSpace(p.Message); msg != "" {
		return msg
	}
	action := strings.TrimSpace(p.Action)
	if len(p.Resources) > 0 {
		if res := strings.TrimSpace(p.Resources[0]); res != "" {
			if action == "" {
				return res
			}
			return action + ": " + res
		}
	}
	if action == "" {
		return "permission requested"
	}
	return action
}

// isQuestionForm: a form from OpenCode's question tool, whose field descriptions are the questions.
func isQuestionForm(f formInfo) bool {
	if f.Metadata == nil {
		return false
	}
	kind, _ := f.Metadata["kind"].(string)
	return kind == "question"
}

// formPrompt is the first thing a pending form asks: for a question form the question (the field's description,
// its title being the short header), else the field's title.
func formPrompt(f formInfo) string {
	question := isQuestionForm(f)
	for _, field := range f.Fields {
		if field.Hidden {
			continue
		}
		if question {
			if s := firstNonEmpty(field.Description, field.Title, field.Key); s != "" {
				return s
			}
		} else if s := firstNonEmpty(field.Title, field.Description, field.Key); s != "" {
			return s
		}
	}
	return f.Title
}

// formOptions collects the answers a form offers: option labels, Yes/No for booleans, without duplicates.
func formOptions(f formInfo) []string {
	var out []string
	add := func(v string) {
		v = strings.TrimSpace(v)
		if v == "" {
			return
		}
		for _, o := range out {
			if o == v {
				return
			}
		}
		out = append(out, v)
	}
	for _, field := range f.Fields {
		if field.Hidden {
			continue
		}
		for _, o := range field.Options {
			add(firstNonEmpty(o.Label, o.Value))
		}
		if field.Type == "boolean" {
			add("Yes")
			add("No")
		}
	}
	return out
}

// messagesOf keeps user prompts and assistant text, newest-first in, oldest-first out, each text cut to maxChars.
// Assistant steps without text (pure tool calls) and the idle / system / synthetic markers are dropped.
func messagesOf(items []messageInfo, maxChars int) []cloudmcp.Message {
	out := make([]cloudmcp.Message, 0, len(items))
	for _, m := range items {
		var text string
		switch m.Type {
		case "user":
			text = m.Text
		case "assistant":
			var parts []string
			for _, p := range m.Content {
				if p.Type == "text" && strings.TrimSpace(p.Text) != "" {
					parts = append(parts, p.Text)
				}
			}
			text = strings.Join(parts, "\n\n")
		default:
			continue
		}
		if strings.TrimSpace(text) == "" {
			continue
		}
		out = append(out, cloudmcp.Message{Role: m.Type, Text: cutText(text, maxChars), Time: m.Time.Created})
	}
	// the page came newest first (order=desc): the contract wants oldest first.
	for i, j := 0, len(out)-1; i < j; i, j = i+1, j-1 {
		out[i], out[j] = out[j], out[i]
	}
	return out
}

// cutText shortens s to maxChars characters (0 or less: whole). Counted in runes, so a cut never splits one.
func cutText(s string, maxChars int) string {
	if maxChars <= 0 {
		return s
	}
	r := []rune(s)
	if len(r) <= maxChars {
		return s
	}
	return string(r[:maxChars])
}

// firstNonEmpty is the first value that is not blank.
func firstNonEmpty(values ...string) string {
	for _, v := range values {
		if strings.TrimSpace(v) != "" {
			return strings.TrimSpace(v)
		}
	}
	return ""
}

// ------------------------------------------------------------------ ids

// The clock and counter of newMessageID, and the id alphabet (OpenCode's).
var (
	messageIDMu      sync.Mutex
	messageIDLastMs  int64
	messageIDCounter uint64
)

const base62 = "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz"

// newMessageID makes an id in OpenCode's own format ("msg_" + 12 hex digits of time + 14 random base62
// characters), mirroring the app's newId: message ids sort oldest first.
func newMessageID() string {
	now := time.Now().UnixMilli()
	messageIDMu.Lock()
	if now != messageIDLastMs {
		messageIDLastMs, messageIDCounter = now, 0
	}
	messageIDCounter++
	counter := messageIDCounter
	messageIDMu.Unlock()

	value := uint64(now)*0x1000 + counter
	var hexPart [12]byte
	const hexDigits = "0123456789abcdef"
	for i := 0; i < 6; i++ {
		b := byte(value >> (uint(5-i) * 8))
		hexPart[i*2], hexPart[i*2+1] = hexDigits[b>>4], hexDigits[b&0xf]
	}
	return "msg_" + string(hexPart[:]) + randomBase62(14)
}

// randomBase62 is n random characters of OpenCode's id alphabet.
func randomBase62(n int) string {
	buf := make([]byte, n)
	if _, err := rand.Read(buf); err != nil {
		for i := range buf {
			buf[i] = byte(time.Now().UnixNano() >> (uint(i%8) * 8))
		}
	}
	for i, b := range buf {
		buf[i] = base62[int(b)%len(base62)]
	}
	return string(buf)
}
