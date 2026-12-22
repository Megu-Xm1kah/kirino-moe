package codex

// Codex adapter for the native cloud MCP endpoint (pkg/cloudmcp): the cloud_chat_* tools over the same in-process
// app-server calls this package already makes for the app.

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"path"
	"sort"
	"strings"
	"sync"
	"time"

	"gemini-server/pkg/cloudmcp"
)

// Cloud adapts this host's Codex app-server to cloudmcp.Harness. It is safe for concurrent use.
type Cloud struct {
	m *Manager

	mu       sync.Mutex
	settings map[string]turnChoice     // thread id → model/effort the MCP client last set
	usage    map[string]contextReading // thread id → newest context reading seen in the event buffer
	usageSeq int64                     // first event seq not scanned yet

	spawnMu    sync.Mutex
	spawnCache map[string]spawnEntry // parent thread id → spawned threads, kept briefly
}

// turnChoice is what the MCP client last asked a thread to run with; Prompt repeats it on the turn when known.
type turnChoice struct{ model, effort string }

type contextReading struct{ used, limit int64 }

// NewCloud returns the Codex adapter of one manager.
func NewCloud(m *Manager) *Cloud {
	return &Cloud{m: m, settings: map[string]turnChoice{}, usage: map[string]contextReading{}, spawnCache: map[string]spawnEntry{}}
}

func (c *Cloud) Name() string { return "codex" }

// List returns the Codex threads on this host, newest first, spawned subagent threads included
// (thread/list, as the app's sidebar asks, plus the per-parent reads the app also does). thread/list
// pages 100 threads at a time and answers nextCursor until the last page, so every page is read.
func (c *Cloud) List(ctx context.Context) ([]cloudmcp.Session, error) {
	tops, err := listThreads(ctx, func(ctx context.Context, cursor string) (threadPage, error) {
		params := map[string]interface{}{"limit": threadListPageSize, "sortKey": "updated_at"}
		if cursor != "" {
			params["cursor"] = cursor
		}
		raw, err := json.Marshal(params)
		if err != nil {
			return threadPage{}, err
		}
		res, err := c.m.Call(ctx, "thread/list", raw)
		if err != nil {
			return threadPage{}, err
		}
		return pageFromList(res)
	})
	if err != nil {
		return nil, err
	}
	return mergeSpawned(ctx, tops, c.spawned)
}

// spawnQueriesPerList bounds the app-server reads one List makes for spawned threads (cached
// parents are free): thread/list answers them only per parent, so without a bound a host with many
// threads would cost one round trip per thread on every list.
const spawnQueriesPerList = 64

// The spawn cache keeps those per-parent answers for a short while, bounded in size and age: List
// runs often, and a spawned thread that appears later shows up once its parent's entry expires.
const (
	spawnCacheTTL = 30 * time.Second
	spawnCacheMax = 256
)

// spawnEntry is one parent's cached spawn answer.
type spawnEntry struct {
	children []cloudmcp.Session
	at       time.Time
}

// mergeSpawned adds the threads the listed ones spawned, breadth first. thread/list answers a
// spawned thread only when the call names its parent (the app lists the open chat's that way), so
// each thread is asked at most once and only app-server reads (fetched) count against
// spawnQueriesPerList; duplicates are dropped and the result stays newest first. A parent the
// app-server refuses contributes nothing, any other error fails the list: a partial list is never
// returned (the same rule as List's thread pages).
func mergeSpawned(ctx context.Context, tops []cloudmcp.Session, spawn func(context.Context, string) ([]cloudmcp.Session, bool, error)) ([]cloudmcp.Session, error) {
	out := append([]cloudmcp.Session(nil), tops...)
	seen := make(map[string]bool, len(out))
	for _, s := range out {
		seen[s.ID] = true
	}
	queries := 0
	for i := 0; i < len(out) && len(out) < threadListMaxSessions; i++ {
		if queries >= spawnQueriesPerList {
			break
		}
		if err := ctx.Err(); err != nil {
			return nil, err
		}
		children, fetched, err := spawn(ctx, out[i].ID)
		if fetched {
			queries++
		}
		if err != nil {
			if refusedParent(err) {
				continue
			}
			return nil, err
		}
		for _, child := range children {
			if child.ID == "" || seen[child.ID] || len(out) >= threadListMaxSessions {
				continue
			}
			if child.Parent == "" {
				// the query named the parent, so the answer belongs to it even without the field
				child.Parent = parentOf(child.ID, out[i].ID)
			}
			seen[child.ID] = true
			out = append(out, child)
		}
	}
	sort.SliceStable(out, func(i, j int) bool { return out[i].UpdatedAt > out[j].UpdatedAt })
	return out, nil
}

// refusedParent reports the app-server error for a parentThreadId it will not list: -32600
// (invalid request), the code the app also avoids by asking only about real thread ids.
func refusedParent(err error) bool {
	var rpc *RPCError
	return errors.As(err, &rpc) && rpc.Code == -32600
}

// spawned is the threads parent spawned: from the cache when fresh, else one page of thread/list
// (the call answers them only when it names the parent), stored for the next list. fetched reports
// the app-server read, so a caller's budget only pays for real calls. One page caps a parent with
// very many subagents.
func (c *Cloud) spawned(ctx context.Context, parent string) (children []cloudmcp.Session, fetched bool, err error) {
	if kids, ok := c.cachedSpawned(parent); ok {
		return kids, false, nil
	}
	raw, err := json.Marshal(map[string]interface{}{
		"limit": threadListPageSize, "sortKey": "updated_at", "parentThreadId": parent,
	})
	if err != nil {
		return nil, true, err
	}
	res, err := c.m.Call(ctx, "thread/list", raw)
	if err != nil {
		return nil, true, err
	}
	page, err := pageFromList(res)
	if err != nil {
		return nil, true, err
	}
	c.storeSpawned(parent, page.Sessions)
	return page.Sessions, true, nil
}

// cachedSpawned is a fresh cache entry's copy (none when missing or expired).
func (c *Cloud) cachedSpawned(parent string) ([]cloudmcp.Session, bool) {
	c.spawnMu.Lock()
	defer c.spawnMu.Unlock()
	e, ok := c.spawnCache[parent]
	if !ok || time.Since(e.at) > spawnCacheTTL {
		return nil, false
	}
	return append([]cloudmcp.Session(nil), e.children...), true
}

// storeSpawned caches one parent's answer, dropping expired entries and then the oldest one to stay
// bounded.
func (c *Cloud) storeSpawned(parent string, children []cloudmcp.Session) {
	c.spawnMu.Lock()
	defer c.spawnMu.Unlock()
	if len(c.spawnCache) >= spawnCacheMax {
		var oldest string
		var oldestAt time.Time
		for id, e := range c.spawnCache {
			if time.Since(e.at) > spawnCacheTTL {
				delete(c.spawnCache, id)
				continue
			}
			if oldest == "" || e.at.Before(oldestAt) {
				oldest, oldestAt = id, e.at
			}
		}
		if len(c.spawnCache) >= spawnCacheMax && oldest != "" {
			delete(c.spawnCache, oldest)
		}
	}
	c.spawnCache[parent] = spawnEntry{children: append([]cloudmcp.Session(nil), children...), at: time.Now()}
}

// New starts a Codex thread in p.Workspace (the manager's workspace when empty).
func (c *Cloud) New(ctx context.Context, p cloudmcp.NewParams) (cloudmcp.Session, error) {
	workspace := strings.TrimSpace(p.Workspace)
	if workspace == "" {
		workspace = c.m.WorkspaceDir
	}
	params, err := json.Marshal(threadStartParams(p, workspace))
	if err != nil {
		return cloudmcp.Session{}, err
	}
	res, err := c.m.Call(ctx, "thread/start", params)
	if err != nil {
		return cloudmcp.Session{}, err
	}
	sess, ok := sessionFromThreadResult(res)
	if !ok {
		return cloudmcp.Session{}, fmt.Errorf("codex: thread/start returned no thread")
	}
	if sess.UpdatedAt == 0 {
		sess.UpdatedAt = time.Now().UnixMilli()
	}
	if sess.Directory == "" {
		sess.Directory = workspace
	}
	if p.Model != "" {
		c.remember(sess.ID, p.Model, "")
	}
	// thread/start takes no effort: set it (with the model) on the new thread so the thread keeps it.
	if p.Effort != "" {
		model := p.Model
		if model == "" {
			model = sess.Model
		}
		raw, err := json.Marshal(settingsParams(sess.ID, model, p.Effort))
		if err != nil {
			return cloudmcp.Session{}, err
		}
		if _, err := c.m.Call(ctx, "thread/settings/update", raw); err != nil {
			return cloudmcp.Session{}, fmt.Errorf("codex: setting effort %q on thread %s: %w", p.Effort, sess.ID, err)
		}
		c.remember(sess.ID, model, p.Effort)
		if model != "" {
			sess.Model = model
		}
	}
	// Codex has no title at thread/start: name the thread afterwards, best effort (thread/name/set is the app's rename).
	if title := strings.TrimSpace(p.Title); title != "" {
		if raw, err := json.Marshal(map[string]interface{}{"threadId": sess.ID, "name": title}); err == nil {
			if _, err := c.m.Call(ctx, "thread/name/set", raw); err == nil {
				sess.Title = title
			}
		}
	}
	return sess, nil
}

// Prompt starts one turn with the text as the app's text input item.
func (c *Cloud) Prompt(ctx context.Context, id, text string) error {
	model, effort := c.remembered(id)
	params, err := json.Marshal(turnStartParams(id, text, model, effort))
	if err != nil {
		return err
	}
	_, err = c.m.Call(ctx, "turn/start", params)
	return err
}

// Status reads the thread's state, a pending approval or question, and the last context reading.
func (c *Cloud) Status(ctx context.Context, id string) (cloudmcp.Status, error) {
	params, err := json.Marshal(map[string]string{"threadId": id})
	if err != nil {
		return cloudmcp.Status{}, err
	}
	res, err := c.m.Call(ctx, "thread/read", params)
	if err != nil {
		return cloudmcp.Status{}, err
	}
	st, ok := statusFromThread(res, c.m.PendingRequests())
	if !ok {
		return cloudmcp.Status{}, fmt.Errorf("codex: thread %s not found in thread/read answer", id)
	}
	st.ContextUsed, st.ContextLimit = c.contextUsage(id)
	return st, nil
}

// turnListMaxPages caps one Messages call: a thread is read page by page until enough text messages are read.
const turnListMaxPages = 10

// Messages returns the latest user and assistant texts of a thread, oldest first. One turn page can hold only
// tool traffic or reasoning, so older pages are read until limit messages are collected (or the thread's start).
func (c *Cloud) Messages(ctx context.Context, id string, limit, maxChars int) ([]cloudmcp.Message, error) {
	if limit <= 0 {
		limit = 20
	}
	turnLimit := limit
	if turnLimit < 10 {
		turnLimit = 10
	}
	if turnLimit > 100 {
		turnLimit = 100
	}
	out := []cloudmcp.Message{}
	cursor := ""
	for pages := 0; pages < turnListMaxPages; pages++ {
		params := map[string]interface{}{
			"threadId": id, "limit": turnLimit, "itemsView": "full", "sortDirection": "desc",
		}
		if cursor != "" {
			params["cursor"] = cursor
		}
		raw, err := json.Marshal(params)
		if err != nil {
			return nil, err
		}
		res, err := c.m.Call(ctx, "thread/turns/list", raw)
		if err != nil {
			return nil, err
		}
		page, next, err := turnsPage(res, maxChars)
		if err != nil {
			return nil, err
		}
		// each page is older than the one before: its messages go first.
		out = append(page, out...)
		if len(out) >= limit || next == "" {
			break
		}
		cursor = next
	}
	if len(out) > limit {
		out = out[len(out)-limit:]
	}
	return out, nil
}

// Model switches the thread's model (thread/settings/update) and its effort when the app-server takes it there.
func (c *Cloud) Model(ctx context.Context, id, model, effort string) (cloudmcp.ModelResult, error) {
	params, err := json.Marshal(settingsParams(id, model, effort))
	if err != nil {
		return cloudmcp.ModelResult{}, err
	}
	_, err = c.m.Call(ctx, "thread/settings/update", params)
	if err != nil {
		// Only an app-server that does not know the `effort` field gets the model alone; any other error is real.
		if effort == "" || model == "" || !effortUnsupported(err) {
			return cloudmcp.ModelResult{}, err
		}
		retry, err2 := json.Marshal(settingsParams(id, model, ""))
		if err2 != nil {
			return cloudmcp.ModelResult{}, err
		}
		if _, err2 = c.m.Call(ctx, "thread/settings/update", retry); err2 != nil {
			return cloudmcp.ModelResult{}, err2
		}
		c.rememberModel(id, model)
		return cloudmcp.ModelResult{ID: id, Model: model}, nil
	}
	if model != "" && effort == "" {
		// A model-only switch drops the effort: the new model has its own default, and replaying the old
		// effort with it would be stale.
		c.rememberModel(id, model)
	} else {
		c.remember(id, model, effort)
	}
	return cloudmcp.ModelResult{ID: id, Model: model, Effort: effort}, nil
}

// effortUnsupported reports whether app-server's error says the effort field itself is unknown or unsupported.
// Only field-level errors count: a bad effort value ("invalid effort value", "unknown effort 'ultra'") is a real
// failure and must be reported instead of retried without the effort.
func effortUnsupported(err error) bool {
	msg := strings.ToLower(err.Error())
	if !strings.Contains(msg, "effort") {
		return false
	}
	// A value error names the field too, so it is checked first: never retry when the value is the problem.
	for _, word := range []string{"invalid", "value", "not allowed"} {
		if strings.Contains(msg, word) {
			return false
		}
	}
	if !strings.Contains(msg, "field") && !strings.Contains(msg, "parameter") {
		return false
	}
	for _, word := range []string{"unknown", "unsupported", "not supported", "unrecognized", "unexpected"} {
		if strings.Contains(msg, word) {
			return true
		}
	}
	return false
}

func (c *Cloud) remember(id, model, effort string) {
	c.mu.Lock()
	defer c.mu.Unlock()
	s := c.settings[id]
	if model != "" {
		s.model = model
	}
	if effort != "" {
		s.effort = effort
	}
	c.settings[id] = s
}

func (c *Cloud) remembered(id string) (model, effort string) {
	c.mu.Lock()
	defer c.mu.Unlock()
	s := c.settings[id]
	return s.model, s.effort
}

// rememberModel records a model switch the thread took without an effort: the old effort no longer applies.
func (c *Cloud) rememberModel(id, model string) {
	c.mu.Lock()
	defer c.mu.Unlock()
	c.settings[id] = turnChoice{model: model}
}

// contextUsage reads the newest thread/tokenUsage/updated event of thread id from the bridge's event buffer.
// Only events since the last scan are parsed, so polling Status stays cheap.
func (c *Cloud) contextUsage(id string) (used, limit int64) {
	c.mu.Lock()
	seq := c.usageSeq
	c.mu.Unlock()
	c.m.evMu.Lock()
	from := len(c.m.events)
	for i, ev := range c.m.events {
		if ev.seq >= seq {
			from = i
			break
		}
	}
	fresh := append([]event(nil), c.m.events[from:]...)
	c.m.evMu.Unlock()
	c.mu.Lock()
	for _, ev := range fresh {
		if ev.seq < c.usageSeq {
			continue
		}
		if tid, u, l, ok := contextUsageFromFrame(ev.frame); ok {
			c.usage[tid] = contextReading{used: u, limit: l}
		}
		c.usageSeq = ev.seq + 1
	}
	r := c.usage[id]
	c.mu.Unlock()
	return r.used, r.limit
}

// --- pure mappings (tested without a Codex process) ---------------------------------------------

// threadStartParams is the thread/start body: the app's defaults for its "auto" mode (ask before leaving the
// project, workspace sandbox) plus the caller's model. Effort is a per-turn setting (turn/start), not a thread
// setting, so NewParams.Effort is ignored here.
func threadStartParams(p cloudmcp.NewParams, workspace string) map[string]interface{} {
	out := map[string]interface{}{
		"approvalPolicy": "on-request",
		"sandbox":        "workspace-write",
		"serviceName":    "AntiGem",
	}
	if workspace != "" {
		out["cwd"] = workspace
	}
	if p.Model != "" {
		out["model"] = p.Model
	}
	return out
}

// turnStartParams is the turn/start body: the text in the app's text input shape, and the model/effort only when known.
func turnStartParams(id, text, model, effort string) map[string]interface{} {
	out := map[string]interface{}{
		"threadId": id,
		"input": []map[string]interface{}{{
			"type": "text", "text": text, "text_elements": []interface{}{},
		}},
	}
	if model != "" {
		out["model"] = model
	}
	if effort != "" {
		out["effort"] = effort
	}
	return out
}

// settingsParams is the thread/settings/update body: the thread, the model, and the effort when asked.
func settingsParams(id, model, effort string) map[string]interface{} {
	out := map[string]interface{}{"threadId": id}
	if model != "" {
		out["model"] = model
	}
	if effort != "" {
		out["effort"] = effort
	}
	return out
}

// thread/list pages 100 threads at a time; List stops after 1000 threads or 20 pages, whichever comes first, so a
// server that never clears its cursor cannot loop forever.
const (
	threadListPageSize    = 100
	threadListMaxSessions = 1000
	threadListMaxPages    = 20
)

// threadPage is one thread/list answer: its sessions and the cursor of the next page ("" on the last).
type threadPage struct {
	Sessions []cloudmcp.Session
	Next     string
}

// listThreads reads thread/list page by page, following nextCursor until it is empty, and returns every session
// newest first. A failed page is an error, never a partial list. Hard safety cap: 1000 sessions or 20 pages,
// whichever comes first.
func listThreads(ctx context.Context, fetch func(context.Context, string) (threadPage, error)) ([]cloudmcp.Session, error) {
	out := []cloudmcp.Session{}
	cursor := ""
	for pages := 0; pages < threadListMaxPages; pages++ {
		page, err := fetch(ctx, cursor)
		if err != nil {
			return nil, err
		}
		out = append(out, page.Sessions...)
		if page.Next == "" || len(out) >= threadListMaxSessions {
			break
		}
		cursor = page.Next
	}
	if len(out) > threadListMaxSessions {
		out = out[:threadListMaxSessions]
	}
	sort.SliceStable(out, func(i, j int) bool { return out[i].UpdatedAt > out[j].UpdatedAt })
	return out, nil
}

// pageFromList maps one thread/list answer ({data: [thread…], nextCursor}) to its sessions, newest first, and the
// cursor of the next page ("" on the last). A malformed answer is an error: treating it as an empty last page would
// silently return a partial list.
func pageFromList(raw json.RawMessage) (threadPage, error) {
	var page struct {
		Data       *[]json.RawMessage `json:"data"`
		NextCursor string             `json:"nextCursor"`
	}
	if err := json.Unmarshal(raw, &page); err != nil {
		return threadPage{}, fmt.Errorf("codex: reading a thread/list page: %w", err)
	}
	if page.Data == nil {
		return threadPage{}, fmt.Errorf("codex: thread/list answer has no data")
	}
	out := make([]cloudmcp.Session, 0, len(*page.Data))
	for _, t := range *page.Data {
		if s, ok := sessionFromThread(t); ok {
			out = append(out, s)
		}
	}
	sort.SliceStable(out, func(i, j int) bool { return out[i].UpdatedAt > out[j].UpdatedAt })
	return threadPage{Sessions: out, Next: page.NextCursor}, nil
}

// sessionsFromList maps a thread/list answer ({data: [thread…]}) to sessions, newest first (none when it is malformed).
func sessionsFromList(raw json.RawMessage) []cloudmcp.Session {
	page, err := pageFromList(raw)
	if err != nil {
		return nil
	}
	return page.Sessions
}

// sessionFromThreadResult maps a thread/start answer ({thread, model, modelProvider}).
func sessionFromThreadResult(raw json.RawMessage) (cloudmcp.Session, bool) {
	var r struct {
		Thread json.RawMessage `json:"thread"`
		Model  string          `json:"model"`
	}
	if json.Unmarshal(raw, &r) != nil {
		return cloudmcp.Session{}, false
	}
	s, ok := sessionFromThread(r.Thread)
	if ok && s.Model == "" {
		s.Model = r.Model
	}
	return s, ok
}

// sessionFromThread maps one app-server thread object. updatedAt/createdAt are epoch seconds on the wire.
// A spawned subagent thread names its parent as parentThreadId, or inside source.subAgent.thread_spawn
// (the same two fields the app reads); Parent carries it so the chat tree can nest it.
func sessionFromThread(raw json.RawMessage) (cloudmcp.Session, bool) {
	var t struct {
		ID             string `json:"id"`
		Name           string `json:"name"`
		Preview        string `json:"preview"`
		Model          string `json:"model"`
		Cwd            string `json:"cwd"`
		CreatedAt      int64  `json:"createdAt"`
		UpdatedAt      int64  `json:"updatedAt"`
		ParentThreadID string `json:"parentThreadId"`
		Source         struct {
			SubAgent struct {
				ThreadSpawn struct {
					ParentThreadID string `json:"parent_thread_id"`
				} `json:"thread_spawn"`
			} `json:"subAgent"`
		} `json:"source"`
	}
	if json.Unmarshal(raw, &t) != nil || strings.TrimSpace(t.ID) == "" {
		return cloudmcp.Session{}, false
	}
	updated := t.UpdatedAt
	if updated == 0 {
		updated = t.CreatedAt
	}
	parent := parentOf(t.ID, t.ParentThreadID)
	if parent == "" {
		parent = parentOf(t.ID, t.Source.SubAgent.ThreadSpawn.ParentThreadID)
	}
	s := cloudmcp.Session{
		ID:        t.ID,
		Agent:     "codex",
		Parent:    parent,
		Title:     threadTitle(t.Name, t.Preview),
		Directory: t.Cwd,
		Model:     t.Model,
	}
	if updated > 0 {
		s.UpdatedAt = updated * 1000
	}
	return s, true
}

// parentOf is a thread's parent id, normalized: surrounding space dropped, and blank or the thread
// itself means none (a chat is never nested under itself).
func parentOf(id, parent string) string {
	parent = strings.TrimSpace(parent)
	if parent == "" || parent == id {
		return ""
	}
	return parent
}

// threadTitle: the thread's name, else the first line of its preview.
func threadTitle(name, preview string) string {
	for _, s := range []string{name, preview} {
		s = firstLine(s)
		if s == "" {
			continue
		}
		if r := []rune(s); len(r) > 80 {
			s = string(r[:79]) + "…"
		}
		return s
	}
	return ""
}

func firstLine(s string) string {
	for _, line := range strings.Split(s, "\n") {
		if line = strings.TrimSpace(line); line != "" {
			return line
		}
	}
	return ""
}

// statusFromThread maps a thread/read answer ({thread: {…, status: {type}}}) plus its pending requests.
func statusFromThread(raw json.RawMessage, pending []*PendingRequest) (cloudmcp.Status, bool) {
	var read struct {
		Thread json.RawMessage `json:"thread"`
	}
	if json.Unmarshal(raw, &read) != nil || len(read.Thread) == 0 || string(read.Thread) == "null" {
		return cloudmcp.Status{}, false
	}
	sess, ok := sessionFromThread(read.Thread)
	if !ok {
		return cloudmcp.Status{}, false
	}
	var th struct {
		Status struct {
			Type string `json:"type"`
		} `json:"status"`
	}
	_ = json.Unmarshal(read.Thread, &th)
	st := cloudmcp.Status{Session: sess}
	switch th.Status.Type {
	case "active":
		st.State = "running"
	case "systemError":
		st.State = "error"
	default: // idle, notLoaded
		st.State = "idle"
	}
	if waiting := pendingFor(pending, sess.ID); len(waiting) > 0 {
		st.State = "waiting"
		st.WaitingOn, st.Options = waitingFromRequest(waiting[0])
	}
	return st, true
}

// pendingFor keeps the requests that belong to thread id (by threadId, or conversationId in the old methods).
func pendingFor(reqs []*PendingRequest, id string) []*PendingRequest {
	var out []*PendingRequest
	for _, r := range reqs {
		if r != nil && requestThreadID(r) == id {
			out = append(out, r)
		}
	}
	return out
}

func requestThreadID(req *PendingRequest) string {
	if req.ThreadID != "" {
		return req.ThreadID
	}
	var p struct {
		ConversationID string `json:"conversationId"`
	}
	_ = json.Unmarshal(req.Params, &p)
	return p.ConversationID
}

// waitingFromRequest describes what a pending approval or question waits for and the answers it offers.
func waitingFromRequest(req *PendingRequest) (waitingOn string, options []string) {
	var p map[string]interface{}
	_ = json.Unmarshal(req.Params, &p)
	switch req.Method {
	case "item/commandExecution/requestApproval", "execCommandApproval":
		waitingOn, options = "run: "+commandText(p["command"]), []string{"approve", "deny"}
	case "item/fileChange/requestApproval", "applyPatchApproval":
		waitingOn, options = "edit files", []string{"approve", "deny"}
		if fc, ok := p["fileChanges"].(map[string]interface{}); ok {
			for f := range fc {
				waitingOn = "edit " + path.Base(f)
				break
			}
		}
	case "item/permissions/requestApproval":
		waitingOn, options = "grant permissions", []string{"approve", "deny"}
	case "item/tool/requestUserInput":
		waitingOn, options = questionOf(p)
	case "mcpServer/elicitation/request":
		waitingOn, options = str(p, "message"), []string{"approve", "deny"}
	}
	if reason := str(p, "reason"); reason != "" {
		waitingOn = strings.TrimSpace(waitingOn + " (" + reason + ")")
	}
	waitingOn = strings.TrimSpace(waitingOn)
	if waitingOn == "" {
		waitingOn = req.Method
	}
	return waitingOn, options
}

// questionOf reads the first question of a requestUserInput request: its text and its choice labels.
func questionOf(p map[string]interface{}) (string, []string) {
	qs, _ := p["questions"].([]interface{})
	if len(qs) == 0 {
		return "", nil
	}
	q, _ := qs[0].(map[string]interface{})
	text := str(q, "question", "header")
	opts, _ := q["options"].([]interface{})
	var labels []string
	for _, o := range opts {
		switch v := o.(type) {
		case string:
			if v != "" {
				labels = append(labels, v)
			}
		case map[string]interface{}:
			if l := str(v, "label", "title", "value"); l != "" {
				labels = append(labels, l)
			}
		}
	}
	return text, labels
}

// turnEntry is one turn of a thread/turns/list page.
type turnEntry struct {
	StartedAt int64             `json:"startedAt"`
	Items     []json.RawMessage `json:"items"`
}

// turnsPage maps a thread/turns/list answer (newest turn first) to user/assistant messages, oldest first, each text
// cut to maxChars, and returns the cursor of the older page ("" on the last). A malformed answer is an error: it
// must not end the pagination silently, or an incomplete history would look complete.
func turnsPage(raw json.RawMessage, maxChars int) ([]cloudmcp.Message, string, error) {
	var page struct {
		Data       *[]turnEntry `json:"data"`
		NextCursor string       `json:"nextCursor"`
	}
	if err := json.Unmarshal(raw, &page); err != nil {
		return nil, "", fmt.Errorf("codex: reading a thread/turns/list page: %w", err)
	}
	if page.Data == nil {
		return nil, "", fmt.Errorf("codex: thread/turns/list answer has no data")
	}
	var out []cloudmcp.Message
	for i := len(*page.Data) - 1; i >= 0; i-- {
		t := (*page.Data)[i]
		for _, item := range t.Items {
			msg, ok := messageFromItem(item, maxChars)
			if !ok {
				continue
			}
			if msg.Time == 0 && t.StartedAt != 0 {
				msg.Time = t.StartedAt * 1000 // turns carry epoch seconds, items startedAtMs
			}
			out = append(out, msg)
		}
	}
	return out, page.NextCursor, nil
}

// messagesFromTurns maps one page and keeps the last limit messages (none when the page is malformed).
func messagesFromTurns(raw json.RawMessage, limit, maxChars int) []cloudmcp.Message {
	out, _, _ := turnsPage(raw, maxChars)
	if limit > 0 && len(out) > limit {
		out = out[len(out)-limit:]
	}
	return out
}

// messageFromItem keeps a userMessage or agentMessage as text (tool calls, reasoning and the rest are dropped).
func messageFromItem(raw json.RawMessage, maxChars int) (cloudmcp.Message, bool) {
	var it struct {
		Type        string            `json:"type"`
		Text        string            `json:"text"`
		Content     []json.RawMessage `json:"content"`
		StartedAtMs int64             `json:"startedAtMs"`
	}
	if json.Unmarshal(raw, &it) != nil {
		return cloudmcp.Message{}, false
	}
	var role string
	switch it.Type {
	case "userMessage":
		role = "user"
	case "agentMessage", "AgentMessage":
		role = "assistant"
	default:
		return cloudmcp.Message{}, false
	}
	text := it.Text
	if role == "user" || text == "" {
		if parts := contentText(it.Content); parts != "" {
			text = parts
		}
	}
	if strings.TrimSpace(text) == "" {
		return cloudmcp.Message{}, false
	}
	return cloudmcp.Message{Role: role, Text: clipText(text, maxChars), Time: it.StartedAtMs}, true
}

// contentText joins the text parts of a message content array (plain strings or {type, text} objects).
func contentText(parts []json.RawMessage) string {
	var texts []string
	for _, raw := range parts {
		var s string
		if json.Unmarshal(raw, &s) == nil {
			if s != "" {
				texts = append(texts, s)
			}
			continue
		}
		var p struct {
			Type string `json:"type"`
			Text string `json:"text"`
		}
		if json.Unmarshal(raw, &p) != nil || p.Text == "" {
			continue
		}
		switch p.Type {
		case "text", "Text", "input_text", "output_text", "inputText", "outputText":
			texts = append(texts, p.Text)
		}
	}
	return strings.Join(texts, "\n")
}

// clipText keeps at most maxChars runes; a cut is marked with an ellipsis that counts toward maxChars.
// maxChars <= 0 keeps the text whole.
func clipText(s string, maxChars int) string {
	if maxChars <= 0 {
		return s
	}
	r := []rune(s)
	if len(r) <= maxChars {
		return s
	}
	if maxChars == 1 {
		return string(r[:1])
	}
	return string(r[:maxChars-1]) + "…"
}

// contextUsageFromFrame reads one bridge event frame and, for a thread/tokenUsage/updated notification, returns the
// thread id, the context used and the model's context window (the app reads the same fields).
func contextUsageFromFrame(frame []byte) (threadID string, used, limit int64, ok bool) {
	msg := frame
	var outer struct {
		Data json.RawMessage `json:"data"`
	}
	if json.Unmarshal(frame, &outer) == nil && len(outer.Data) > 0 {
		msg = outer.Data
	}
	var n struct {
		Method string `json:"method"`
		Params struct {
			ThreadID   string `json:"threadId"`
			TokenUsage struct {
				Last struct {
					InputTokens  int64 `json:"inputTokens"`
					OutputTokens int64 `json:"outputTokens"`
					TotalTokens  int64 `json:"totalTokens"`
				} `json:"last"`
				ModelContextWindow int64 `json:"modelContextWindow"`
			} `json:"tokenUsage"`
		} `json:"params"`
	}
	if json.Unmarshal(msg, &n) != nil || n.Method != "thread/tokenUsage/updated" || n.Params.ThreadID == "" {
		return "", 0, 0, false
	}
	t := n.Params.TokenUsage.Last
	used = t.TotalTokens
	if used == 0 {
		used = t.InputTokens + t.OutputTokens
	}
	limit = n.Params.TokenUsage.ModelContextWindow
	if used == 0 && limit == 0 {
		return "", 0, 0, false
	}
	return n.Params.ThreadID, used, limit, true
}
