package agy

// The ACP side of the manager: agy's sessions, the transcript the bridge keeps
// from session/update notifications, pending permission requests, and the
// operations both the cloud adapter and /api/agy use (list, new, prompt,
// status, messages, model, cancel, permission reply).

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"sort"
	"strings"
	"sync"
	"time"

	"gemini-server/pkg/cloudmcp"
)

// agentName is this harness's name in cloudmcp tool arguments.
const agentName = "agy"

// replayQuiet bounds how long a session/load waits for the last replayed
// notification after its response (usage_update normally marks the end).
const replayQuiet = 2 * time.Second

// modelInfo is one entry of a session's available models.
type modelInfo struct {
	ModelID string `json:"modelId"`
	Name    string `json:"name"`
}

// configOption is one session config option (model, thought_level, mode).
type configOption struct {
	ID           string              `json:"id"`
	Name         string              `json:"name"`
	Category     string              `json:"category"`
	Type         string              `json:"type"`
	CurrentValue string              `json:"currentValue"`
	Options      []configOptionValue `json:"options"`
}

type configOptionValue struct {
	Value string `json:"value"`
	Name  string `json:"name"`
}

type modelsResult struct {
	CurrentModelID  string      `json:"currentModelId"`
	AvailableModels []modelInfo `json:"availableModels"`
}

// sessionResult is what session/new, session/resume and session/load answer.
type sessionResult struct {
	SessionID     string         `json:"sessionId"`
	Models        modelsResult   `json:"models"`
	ConfigOptions []configOption `json:"configOptions"`
}

// PermissionOption is one answer a permission request offers.
type PermissionOption struct {
	OptionID string `json:"optionId"`
	Name     string `json:"name"`
	Kind     string `json:"kind"`
}

// Permission is one pending session/request_permission.
type Permission struct {
	Key       string             `json:"key"`
	SessionID string             `json:"session_id"`
	Tool      string             `json:"tool,omitempty"`
	Title     string             `json:"title,omitempty"`
	Options   []PermissionOption `json:"options"`

	Gen   int64
	rawID json.RawMessage
}

// session is one agy chat as the bridge knows it.
type session struct {
	mu sync.Mutex

	info       cloudmcp.Session
	gen        int64 // process generation that loaded it
	effort     string
	busy       bool
	lastErr    string
	stopReason string
	perms      map[string]*Permission
	permOrder  []string

	messages []cloudmcp.Message
	openRole string // consecutive chunks of this role join the last message
	loaded   bool   // its transcript is known (live turn or load replay)
	loading  bool
	loadDone chan struct{}

	contextUsed  int64
	contextLimit int64
}

// processGone forgets a dead process's turn and permission state.
func (s *session) processGone(gen int64) {
	s.mu.Lock()
	defer s.mu.Unlock()
	if s.gen != gen {
		return
	}
	if s.busy {
		s.lastErr = "agy exited"
	}
	s.busy = false
	s.openRole = ""
	s.perms = map[string]*Permission{}
	s.permOrder = nil
	s.loading = false
	if s.loadDone != nil {
		close(s.loadDone)
		s.loadDone = nil
	}
}

func (s *session) addPermission(p *Permission) {
	s.mu.Lock()
	defer s.mu.Unlock()
	if s.perms == nil {
		s.perms = map[string]*Permission{}
	}
	if _, ok := s.perms[p.Key]; !ok {
		s.permOrder = append(s.permOrder, p.Key)
	}
	s.perms[p.Key] = p
}

// appendChunk adds a message chunk, joining consecutive chunks of one role.
func (s *session) appendChunk(role, text string) {
	if text == "" {
		return
	}
	s.mu.Lock()
	defer s.mu.Unlock()
	s.appendChunkLocked(role, text)
}

func (s *session) appendChunkLocked(role, text string) {
	if text == "" {
		return
	}
	if s.openRole == role && len(s.messages) > 0 {
		s.messages[len(s.messages)-1].Text += text
		return
	}
	s.messages = append(s.messages, cloudmcp.Message{Role: role, Text: text, Time: time.Now().UnixMilli()})
	s.openRole = role
}

// applyOptionsLocked reads the model and thinking level out of a session answer.
func (s *session) applyOptionsLocked(res sessionResult) {
	if res.Models.CurrentModelID != "" {
		s.info.Model = res.Models.CurrentModelID
	}
	s.applyConfigLocked(res.ConfigOptions)
}

func (s *session) applyConfigLocked(options []configOption) {
	for _, o := range options {
		switch o.ID {
		case "model":
			if o.CurrentValue != "" {
				s.info.Model = o.CurrentValue
			}
		case "thought_level":
			s.effort = o.CurrentValue
		}
	}
}

// --- manager helpers ---------------------------------------------------------------------------

// sessionFor returns the session with id, creating a stub the first time it is
// seen (a notification can arrive before the call that names it).
func (m *Manager) sessionFor(id string) *session {
	m.sessionsMu.Lock()
	defer m.sessionsMu.Unlock()
	s := m.sessions[id]
	if s == nil {
		s = &session{
			info:  cloudmcp.Session{ID: id, Agent: agentName},
			perms: map[string]*Permission{},
		}
		m.sessions[id] = s
	}
	return s
}

// session returns the session with id, or nil when nothing was seen of it.
func (m *Manager) session(id string) *session {
	m.sessionsMu.Lock()
	defer m.sessionsMu.Unlock()
	return m.sessions[id]
}

func (m *Manager) sessionList() []*session {
	m.sessionsMu.Lock()
	defer m.sessionsMu.Unlock()
	out := make([]*session, 0, len(m.sessions))
	for _, s := range m.sessions {
		out = append(out, s)
	}
	return out
}

func (m *Manager) procForGen(gen int64) *process {
	m.mu.Lock()
	defer m.mu.Unlock()
	if m.proc != nil && m.proc.gen == gen && m.proc.alive() {
		return m.proc
	}
	return nil
}

// rememberModels keeps the model catalog a session answered, for /api/agy/models.
func (m *Manager) rememberModels(models []modelInfo, current string) {
	if len(models) == 0 && current == "" {
		return
	}
	m.mu.Lock()
	defer m.mu.Unlock()
	if len(models) > 0 {
		m.models = append([]modelInfo(nil), models...)
	}
	if current != "" {
		m.currentModel = current
	}
}

// AvailableModels is the last model catalog agy answered.
func (m *Manager) AvailableModels() ([]modelInfo, string) {
	m.mu.Lock()
	defer m.mu.Unlock()
	return append([]modelInfo(nil), m.models...), m.currentModel
}

// --- operations ---------------------------------------------------------------------------------

// List returns every agy session on this host, newest first.
func (m *Manager) List(ctx context.Context) ([]cloudmcp.Session, error) {
	p, err := m.Ensure(ctx)
	if err != nil {
		return nil, err
	}
	raw, err := m.call(ctx, p, "session/list", map[string]interface{}{})
	if err != nil {
		return nil, err
	}
	var res struct {
		Sessions []struct {
			SessionID string `json:"sessionId"`
			Cwd       string `json:"cwd"`
			Title     string `json:"title"`
			UpdatedAt string `json:"updatedAt"`
		} `json:"sessions"`
	}
	if err := json.Unmarshal(raw, &res); err != nil {
		return nil, fmt.Errorf("agy: reading session/list: %w", err)
	}
	out := make([]cloudmcp.Session, 0, len(res.Sessions))
	for _, item := range res.Sessions {
		if item.SessionID == "" {
			continue
		}
		s := m.sessionFor(item.SessionID)
		s.mu.Lock()
		s.info.Agent = agentName
		s.info.Title = item.Title
		s.info.Directory = item.Cwd
		if at := parseTime(item.UpdatedAt); at > 0 {
			s.info.UpdatedAt = at
		}
		out = append(out, s.info)
		s.mu.Unlock()
	}
	sort.SliceStable(out, func(i, j int) bool { return out[i].UpdatedAt > out[j].UpdatedAt })
	return out, nil
}

// New creates an ACP session, in p.Workspace (the manager's workspace when
// empty), and applies the requested model and effort.
func (m *Manager) New(ctx context.Context, p cloudmcp.NewParams) (cloudmcp.Session, error) {
	proc, err := m.Ensure(ctx)
	if err != nil {
		return cloudmcp.Session{}, err
	}
	cwd := strings.TrimSpace(p.Workspace)
	if cwd == "" {
		cwd = m.WorkspaceDir
	}
	if cwd == "" {
		cwd = m.HomeDir
	}
	raw, err := m.call(ctx, proc, "session/new", map[string]interface{}{"cwd": cwd, "mcpServers": []interface{}{}})
	if err != nil {
		return cloudmcp.Session{}, err
	}
	var res sessionResult
	if err := json.Unmarshal(raw, &res); err != nil {
		return cloudmcp.Session{}, fmt.Errorf("agy: reading session/new: %w", err)
	}
	if res.SessionID == "" {
		return cloudmcp.Session{}, errors.New("agy: session/new returned no session id")
	}
	s := m.sessionFor(res.SessionID)
	s.mu.Lock()
	s.gen = proc.gen
	s.info = cloudmcp.Session{ID: res.SessionID, Agent: agentName, Directory: cwd, UpdatedAt: time.Now().UnixMilli()}
	if title := strings.TrimSpace(p.Title); title != "" {
		s.info.Title = title
	}
	s.applyOptionsLocked(res)
	s.mu.Unlock()
	proc.markLoaded(res.SessionID)
	m.rememberModels(res.Models.AvailableModels, res.Models.CurrentModelID)

	model, effort := strings.TrimSpace(p.Model), strings.TrimSpace(p.Effort)
	if model != "" || effort != "" {
		if _, err := m.Model(ctx, res.SessionID, model, effort); err != nil {
			s.mu.Lock()
			out := s.info
			s.mu.Unlock()
			return out, fmt.Errorf("agy: session %s was created but setting model %q effort %q failed: %w", res.SessionID, model, effort, err)
		}
	}
	s.mu.Lock()
	out := s.info
	s.mu.Unlock()
	return out, nil
}

// Prompt starts one turn in a session and returns once it was sent: the turn
// itself runs in the background and Status reports it. A second prompt on a
// running session is refused.
func (m *Manager) Prompt(ctx context.Context, id, text string) error {
	if strings.TrimSpace(text) == "" {
		return errors.New("agy: the prompt text is empty")
	}
	proc, err := m.Ensure(ctx)
	if err != nil {
		return err
	}
	s, err := m.ensureActive(ctx, proc, id)
	if err != nil {
		return err
	}
	s.mu.Lock()
	if s.busy {
		s.mu.Unlock()
		return fmt.Errorf("agy: session %s is already running a turn", id)
	}
	s.busy = true
	s.lastErr = ""
	s.stopReason = ""
	s.gen = proc.gen
	s.appendChunkLocked("user", text)
	done := make(chan struct{})
	s.mu.Unlock()

	ch, callID, err := m.startCall(ctx, proc, "session/prompt", map[string]interface{}{
		"sessionId": id,
		"prompt":    []map[string]string{{"type": "text", "text": text}},
	})
	if err != nil {
		s.mu.Lock()
		s.busy = false
		s.openRole = ""
		s.lastErr = err.Error()
		close(done)
		s.mu.Unlock()
		return err
	}
	go m.finishPrompt(proc, s, ch, callID, done)
	return nil
}

// finishPrompt consumes one session/prompt answer and settles the session.
func (m *Manager) finishPrompt(proc *process, s *session, ch <-chan rpcResult, callID int64, done chan struct{}) {
	defer proc.finishCall(callID)
	var lastErr string
	select {
	case r := <-ch:
		if r.err != nil {
			lastErr = r.err.Error()
		} else {
			var res struct {
				StopReason string `json:"stopReason"`
			}
			_ = json.Unmarshal(r.result, &res)
			s.mu.Lock()
			s.stopReason = res.StopReason
			s.mu.Unlock()
		}
	case <-proc.ctx.Done():
		lastErr = "agy stopped"
	case <-proc.exited:
		lastErr = "agy exited"
	}
	s.mu.Lock()
	if lastErr != "" && s.busy {
		s.lastErr = lastErr
	}
	s.busy = false
	s.openRole = ""
	s.perms = map[string]*Permission{}
	s.permOrder = nil
	close(done)
	s.mu.Unlock()
}

// ensureActive makes a saved session usable in the current process (a cheap
// session/resume, no history replay).
func (m *Manager) ensureActive(ctx context.Context, p *process, id string) (*session, error) {
	id = strings.TrimSpace(id)
	if id == "" {
		return nil, errors.New("agy: session id is required")
	}
	s := m.sessionFor(id)
	if p.isLoaded(id) {
		return s, nil
	}
	s.mu.Lock()
	dir := s.info.Directory
	s.mu.Unlock()
	if dir == "" {
		dir = m.WorkspaceDir
	}
	if dir == "" {
		dir = m.HomeDir
	}
	raw, err := m.call(ctx, p, "session/resume", map[string]interface{}{"sessionId": id, "cwd": dir, "mcpServers": []interface{}{}})
	if err != nil {
		return nil, err
	}
	p.markLoaded(id)
	var res sessionResult
	_ = json.Unmarshal(raw, &res)
	s.mu.Lock()
	s.gen = p.gen
	s.applyOptionsLocked(res)
	s.info.Agent = agentName
	if s.info.Directory == "" {
		s.info.Directory = dir
	}
	s.mu.Unlock()
	m.rememberModels(res.Models.AvailableModels, res.Models.CurrentModelID)
	return s, nil
}

// Status reports a session's state: waiting on a permission, running a turn,
// the last turn's error, or idle.
func (m *Manager) Status(ctx context.Context, id string) (cloudmcp.Status, error) {
	s := m.session(id)
	if s == nil {
		if _, err := m.Ensure(ctx); err != nil {
			return cloudmcp.Status{}, err
		}
		if _, err := m.List(ctx); err != nil {
			return cloudmcp.Status{}, err
		}
		if s = m.session(id); s == nil {
			return cloudmcp.Status{}, fmt.Errorf("agy: session %q not found", id)
		}
	}
	s.mu.Lock()
	defer s.mu.Unlock()
	st := cloudmcp.Status{
		Session:      s.info,
		ContextUsed:  s.contextUsed,
		ContextLimit: s.contextLimit,
	}
	switch {
	case len(s.perms) > 0 && len(s.permOrder) > 0:
		perm := s.perms[s.permOrder[0]]
		st.State = "waiting"
		st.WaitingOn = perm.Title
		if st.WaitingOn == "" {
			st.WaitingOn = "permission requested"
		}
		for _, o := range perm.Options {
			st.Options = append(st.Options, o.Name)
		}
	case s.busy:
		st.State = "running"
	case s.lastErr != "":
		st.State = "error"
	default:
		st.State = "idle"
	}
	return st, nil
}

// Messages returns the latest messages, oldest first, each text cut to
// maxChars. A session with no live transcript is loaded once, which replays
// its history as session/update notifications.
func (m *Manager) Messages(ctx context.Context, id string, limit, maxChars int) ([]cloudmcp.Message, error) {
	s := m.sessionFor(id)
	s.mu.Lock()
	need := len(s.messages) == 0 && !s.loaded
	s.mu.Unlock()
	if need {
		if err := m.loadHistory(ctx, id, s); err != nil {
			return nil, err
		}
	}
	s.mu.Lock()
	msgs := append([]cloudmcp.Message(nil), s.messages...)
	s.mu.Unlock()
	out := make([]cloudmcp.Message, 0, len(msgs))
	for _, msg := range msgs {
		if strings.TrimSpace(msg.Text) == "" {
			continue
		}
		msg.Text = cutText(msg.Text, maxChars)
		out = append(out, msg)
	}
	if limit > 0 && len(out) > limit {
		out = out[len(out)-limit:]
	}
	return out, nil
}

// loadHistory replays a saved session into its transcript, bounded by ctx and
// by replayQuiet after the load answer.
func (m *Manager) loadHistory(ctx context.Context, id string, s *session) error {
	p, err := m.Ensure(ctx)
	if err != nil {
		return err
	}
	if p.isLoaded(id) {
		// Active, but the transcript was lost with an earlier process: nothing
		// replays a live session, so report what is known instead of hanging.
		s.mu.Lock()
		s.loaded = true
		s.mu.Unlock()
		return nil
	}
	s.mu.Lock()
	if s.busy {
		s.mu.Unlock()
		return nil
	}
	done := make(chan struct{})
	s.loading = true
	s.loadDone = done
	dir := s.info.Directory
	s.mu.Unlock()
	if dir == "" {
		dir = m.WorkspaceDir
	}
	if dir == "" {
		dir = m.HomeDir
	}
	raw, err := m.call(ctx, p, "session/load", map[string]interface{}{"sessionId": id, "cwd": dir, "mcpServers": []interface{}{}})
	s.mu.Lock()
	s.loading = false
	if s.loadDone == done {
		s.loadDone = nil
	}
	s.openRole = ""
	s.loaded = err == nil
	s.mu.Unlock()
	if err != nil {
		return err
	}
	p.markLoaded(id)
	var res sessionResult
	_ = json.Unmarshal(raw, &res)
	s.mu.Lock()
	if s.gen != p.gen {
		s.gen = p.gen
		s.applyOptionsLocked(res)
	}
	s.mu.Unlock()
	m.rememberModels(res.Models.AvailableModels, res.Models.CurrentModelID)
	// The replay's notifications arrive around the response; usage_update marks the end.
	timer := time.NewTimer(replayQuiet)
	defer timer.Stop()
	select {
	case <-done:
	case <-timer.C:
	case <-ctx.Done():
	}
	return nil
}

// Model switches a session's model and optional reasoning effort
// (thought_level).
func (m *Manager) Model(ctx context.Context, id, model, effort string) (cloudmcp.ModelResult, error) {
	model, effort = strings.TrimSpace(model), strings.TrimSpace(effort)
	if model == "" && effort == "" {
		return cloudmcp.ModelResult{}, errors.New("agy: a model or an effort is required")
	}
	p, err := m.Ensure(ctx)
	if err != nil {
		return cloudmcp.ModelResult{}, err
	}
	s, err := m.ensureActive(ctx, p, id)
	if err != nil {
		return cloudmcp.ModelResult{}, err
	}
	if model != "" {
		if _, err := m.call(ctx, p, "session/set_model", map[string]string{"sessionId": id, "modelId": model}); err != nil {
			return cloudmcp.ModelResult{}, err
		}
	}
	if effort != "" {
		if _, err := m.call(ctx, p, "session/set_config_option", map[string]string{"sessionId": id, "configId": "thought_level", "value": effort}); err != nil {
			return cloudmcp.ModelResult{}, err
		}
	}
	s.mu.Lock()
	if model != "" {
		s.info.Model = model
	}
	if effort != "" {
		s.effort = effort
	}
	res := cloudmcp.ModelResult{ID: id, Model: s.info.Model, Effort: s.effort}
	s.mu.Unlock()
	return res, nil
}

// Cancel asks a running turn to stop (session/cancel); agy answers the prompt
// with stopReason "cancelled". It never kills the shared process.
func (m *Manager) Cancel(ctx context.Context, id string) error {
	p := m.liveProc()
	if p == nil {
		return errors.New("agy is not running")
	}
	if m.session(id) == nil {
		return fmt.Errorf("agy: session %q not found", id)
	}
	ctx, cancel := context.WithTimeout(ctx, 10*time.Second)
	defer cancel()
	return m.notify(ctx, p, "session/cancel", map[string]string{"sessionId": id})
}

// ReplyPermission answers a pending session/request_permission with one of its
// option ids ("cancelled" or an empty id cancels the request).
func (m *Manager) ReplyPermission(ctx context.Context, sessionID, key, optionID string) error {
	s := m.session(sessionID)
	if s == nil {
		return fmt.Errorf("agy: session %q not found", sessionID)
	}
	s.mu.Lock()
	perm := s.perms[key]
	if perm == nil {
		s.mu.Unlock()
		return errors.New("agy: this permission request was already answered or has expired")
	}
	delete(s.perms, key)
	for i, k := range s.permOrder {
		if k == key {
			s.permOrder = append(s.permOrder[:i], s.permOrder[i+1:]...)
			break
		}
	}
	s.mu.Unlock()
	p := m.procForGen(perm.Gen)
	if p == nil {
		return errors.New("agy restarted; the permission request is gone")
	}
	var result interface{}
	if strings.TrimSpace(optionID) == "" || optionID == "cancelled" {
		result = map[string]interface{}{"outcome": map[string]string{"outcome": "cancelled"}}
	} else {
		result = map[string]interface{}{"outcome": map[string]string{"outcome": "selected", "optionId": optionID}}
	}
	ctx, cancel := context.WithTimeout(ctx, 10*time.Second)
	defer cancel()
	return m.write(ctx, p, map[string]interface{}{"jsonrpc": "2.0", "id": perm.rawID, "result": result})
}

// PendingPermissions returns a session's unanswered permission requests,
// oldest first, so an app can show and answer them.
func (m *Manager) PendingPermissions(id string) []Permission {
	s := m.session(id)
	if s == nil {
		return nil
	}
	s.mu.Lock()
	defer s.mu.Unlock()
	out := make([]Permission, 0, len(s.permOrder))
	for _, key := range s.permOrder {
		if p := s.perms[key]; p != nil {
			out = append(out, *p)
		}
	}
	return out
}

// Close ends a session in the running process (it stays on disk).
func (m *Manager) Close(ctx context.Context, id string) error {
	p := m.liveProc()
	if p == nil {
		return nil
	}
	if s := m.session(id); s != nil {
		s.mu.Lock()
		busy := s.busy
		s.mu.Unlock()
		if busy {
			return errors.New("agy: the session is running a turn")
		}
	}
	if _, err := m.call(ctx, p, "session/close", map[string]string{"sessionId": id}); err != nil {
		return err
	}
	p.mu.Lock()
	delete(p.loaded, id)
	p.mu.Unlock()
	return nil
}

// handleSessionUpdate folds one session/update notification into its session.
func (m *Manager) handleSessionUpdate(params json.RawMessage) {
	var prm struct {
		SessionID string          `json:"sessionId"`
		Update    json.RawMessage `json:"update"`
	}
	if json.Unmarshal(params, &prm) != nil || prm.SessionID == "" {
		return
	}
	var head struct {
		SessionUpdate string `json:"sessionUpdate"`
	}
	if json.Unmarshal(prm.Update, &head) != nil {
		return
	}
	s := m.sessionFor(prm.SessionID)
	switch head.SessionUpdate {
	case "user_message_chunk", "agent_message_chunk":
		var u struct {
			Content struct {
				Type string `json:"type"`
				Text string `json:"text"`
			} `json:"content"`
		}
		_ = json.Unmarshal(prm.Update, &u)
		if u.Content.Type != "" && u.Content.Type != "text" {
			return
		}
		role := "user"
		if head.SessionUpdate == "agent_message_chunk" {
			role = "assistant"
		}
		s.appendChunk(role, u.Content.Text)
	case "usage_update":
		var u struct {
			Used int64 `json:"used"`
			Size int64 `json:"size"`
		}
		_ = json.Unmarshal(prm.Update, &u)
		s.mu.Lock()
		s.contextUsed, s.contextLimit = u.Used, u.Size
		if s.loadDone != nil {
			close(s.loadDone)
			s.loadDone = nil
		}
		s.mu.Unlock()
	case "session_info_update":
		var u struct {
			Title string `json:"title"`
		}
		_ = json.Unmarshal(prm.Update, &u)
		if title := strings.TrimSpace(u.Title); title != "" {
			s.mu.Lock()
			s.info.Title = title
			s.info.UpdatedAt = time.Now().UnixMilli()
			s.mu.Unlock()
		}
	case "config_option_update":
		var u struct {
			ConfigOptions []configOption `json:"configOptions"`
		}
		_ = json.Unmarshal(prm.Update, &u)
		s.mu.Lock()
		s.applyConfigLocked(u.ConfigOptions)
		s.mu.Unlock()
	}
}

// --- pure helpers --------------------------------------------------------------------------------

// rawIDString is a JSON-RPC id for display and lookup: a string id unquoted,
// any other id as its raw JSON.
func rawIDString(raw json.RawMessage) string {
	var s string
	if json.Unmarshal(raw, &s) == nil {
		return s
	}
	return string(raw)
}

// parseTime reads agy's RFC3339 timestamps as unix milliseconds (0 when bad).
func parseTime(s string) int64 {
	t, err := time.Parse(time.RFC3339, strings.TrimSpace(s))
	if err != nil {
		return 0
	}
	return t.UnixMilli()
}

// cutText shortens s to maxChars runes, marking the cut with "…"; maxChars <=
// 0 keeps it whole.
func cutText(s string, maxChars int) string {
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
