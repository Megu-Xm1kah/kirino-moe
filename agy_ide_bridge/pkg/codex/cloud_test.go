package codex

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"os"
	"os/exec"
	"reflect"
	"strings"
	"sync"
	"testing"
	"time"

	"gemini-server/pkg/cloudmcp"
)

func TestName(t *testing.T) {
	if got := NewCloud(nil).Name(); got != "codex" {
		t.Fatalf("Name() = %q", got)
	}
}

func TestSessionsFromList(t *testing.T) {
	tests := []struct {
		name string
		raw  string
		want []cloudmcp.Session
	}{
		{
			name: "newest first, titled by name then preview",
			raw: `{"data":[
				{"id":"old","preview":"first line\nsecond line","model":"gpt-5","cwd":"/a","createdAt":100,"updatedAt":200},
				{"id":"new","name":"Named chat","preview":"ignored","model":"gpt-5-mini","cwd":"/b","createdAt":100,"updatedAt":300}
			],"nextCursor":null}`,
			want: []cloudmcp.Session{
				{ID: "new", Agent: "codex", Title: "Named chat", Directory: "/b", Model: "gpt-5-mini", UpdatedAt: 300000},
				{ID: "old", Agent: "codex", Title: "first line", Directory: "/a", Model: "gpt-5", UpdatedAt: 200000},
			},
		},
		{
			name: "empty page",
			raw:  `{"data":[]}`,
			want: []cloudmcp.Session{},
		},
		{
			name: "bad json",
			raw:  `not json`,
			want: nil,
		},
	}
	for _, tt := range tests {
		t.Run(tt.name, func(t *testing.T) {
			got := sessionsFromList(json.RawMessage(tt.raw))
			if !reflect.DeepEqual(got, tt.want) {
				t.Fatalf("sessionsFromList() = %#v, want %#v", got, tt.want)
			}
		})
	}
}

// TestListReportsABadPage: a malformed thread/list answer is an error, never an empty (partial) list. `{}` matters:
// it decodes without error, so only a check of the data field catches it.
func TestListReportsABadPage(t *testing.T) {
	for _, answer := range []string{`[]`, `{}`, `{"data":null}`} {
		t.Run(answer, func(t *testing.T) {
			c, _ := newFakeCloud(t, func(method string, params json.RawMessage) (json.RawMessage, *RPCError) {
				return json.RawMessage(answer), nil
			})
			done := make(chan struct{})
			var got []cloudmcp.Session
			var err error
			go func() {
				got, err = c.List(context.Background())
				close(done)
			}()
			select {
			case <-done:
			case <-time.After(5 * time.Second):
				t.Fatal("List() did not return")
			}
			if err == nil {
				t.Fatalf("List() = %#v, want an error for a malformed page", got)
			}
		})
	}
}

// TestMessagesReportsABadPage: a malformed second turn page is an error, not a silent end of the history. `{}`
// matters: it decodes without error, so only a check of the data field catches it.
func TestMessagesReportsABadPage(t *testing.T) {
	for _, answer := range []string{`{}`, `{"data":null}`, `{"data":5}`} {
		t.Run(answer, func(t *testing.T) {
			calls := 0
			c, _ := newFakeCloud(t, func(method string, params json.RawMessage) (json.RawMessage, *RPCError) {
				calls++
				if calls == 1 {
					return json.RawMessage(`{"data":[{"startedAt":2,"items":[{"type":"reasoning","text":"hmm"}]}],"nextCursor":"older"}`), nil
				}
				return json.RawMessage(answer), nil
			})
			done := make(chan struct{})
			var msgs []cloudmcp.Message
			var err error
			go func() {
				msgs, err = c.Messages(context.Background(), "t1", 5, 0)
				close(done)
			}()
			select {
			case <-done:
			case <-time.After(5 * time.Second):
				t.Fatal("Messages() did not return")
			}
			if err == nil {
				t.Fatalf("Messages() = %#v, want an error for a malformed page", msgs)
			}
		})
	}
}

func TestListThreads(t *testing.T) {
	sess := func(id string, updated int64) cloudmcp.Session {
		return cloudmcp.Session{ID: id, Agent: "codex", UpdatedAt: updated}
	}
	page := func(next string, sessions ...cloudmcp.Session) threadPage {
		return threadPage{Sessions: sessions, Next: next}
	}
	many := func(n int, sessions []cloudmcp.Session) []cloudmcp.Session {
		out := make([]cloudmcp.Session, 0, n*len(sessions))
		for i := 0; i < n; i++ {
			out = append(out, sessions...)
		}
		return out
	}
	hundred := make([]cloudmcp.Session, 0, 100)
	for i := 1; i <= 100; i++ {
		hundred = append(hundred, sess(fmt.Sprintf("s%d", i), 1))
	}
	endless := page("again", sess("s", 1))
	hundredPage := page("again", hundred...)

	tests := []struct {
		name      string
		pages     map[string]threadPage
		errAt     string // the cursor whose fetch fails
		want      []cloudmcp.Session
		wantCalls int
		wantErr   bool
	}{
		{
			name:      "one page",
			pages:     map[string]threadPage{"": page("", sess("a", 10), sess("b", 20))},
			want:      []cloudmcp.Session{sess("b", 20), sess("a", 10)},
			wantCalls: 1,
		},
		{
			name:      "two pages, newest first overall",
			pages:     map[string]threadPage{"": page("c2", sess("b", 20)), "c2": page("", sess("c", 30), sess("a", 10))},
			want:      []cloudmcp.Session{sess("c", 30), sess("b", 20), sess("a", 10)},
			wantCalls: 2,
		},
		{
			name:      "empty next cursor ends the list",
			pages:     map[string]threadPage{"": page("", sess("a", 10))},
			want:      []cloudmcp.Session{sess("a", 10)},
			wantCalls: 1,
		},
		{
			name:      "cap reached: 20 pages",
			pages:     map[string]threadPage{"": endless, "again": endless},
			want:      many(threadListMaxPages, endless.Sessions),
			wantCalls: threadListMaxPages,
		},
		{
			name:      "cap reached: 1000 sessions",
			pages:     map[string]threadPage{"": hundredPage, "again": hundredPage},
			want:      many(threadListMaxSessions/len(hundred), hundred),
			wantCalls: threadListMaxSessions / len(hundred),
		},
		{
			name:      "error on the second page, no partial list",
			pages:     map[string]threadPage{"": page("c2", sess("b", 20))},
			errAt:     "c2",
			wantErr:   true,
			wantCalls: 2,
		},
	}
	for _, tt := range tests {
		t.Run(tt.name, func(t *testing.T) {
			calls := 0
			fetch := func(_ context.Context, cursor string) (threadPage, error) {
				calls++
				if tt.errAt != "" && cursor == tt.errAt {
					return threadPage{}, errors.New("page failed")
				}
				p, ok := tt.pages[cursor]
				if !ok {
					t.Fatalf("fetch asked for unknown cursor %q", cursor)
				}
				return p, nil
			}
			got, err := listThreads(context.Background(), fetch)
			if (err != nil) != tt.wantErr {
				t.Fatalf("listThreads() error = %v, wantErr %v", err, tt.wantErr)
			}
			if tt.wantErr {
				if got != nil {
					t.Fatalf("a failed page must not return a partial list, got %#v", got)
				}
				return
			}
			if calls != tt.wantCalls {
				t.Fatalf("fetch called %d times, want %d", calls, tt.wantCalls)
			}
			if !reflect.DeepEqual(got, tt.want) {
				t.Fatalf("listThreads() = %d sessions, want %d", len(got), len(tt.want))
			}
		})
	}
}

func TestSessionFromThread(t *testing.T) {
	tests := []struct {
		name string
		raw  string
		want cloudmcp.Session
		ok   bool
	}{
		{
			name: "updatedAt wins over createdAt",
			raw:  `{"id":"t1","name":"Title","model":"m","cwd":"/w","createdAt":10,"updatedAt":20}`,
			want: cloudmcp.Session{ID: "t1", Agent: "codex", Title: "Title", Directory: "/w", Model: "m", UpdatedAt: 20000},
			ok:   true,
		},
		{
			name: "createdAt when updatedAt is missing",
			raw:  `{"id":"t2","preview":"hi","createdAt":10}`,
			want: cloudmcp.Session{ID: "t2", Agent: "codex", Title: "hi", UpdatedAt: 10000},
			ok:   true,
		},
		{
			name: "spawned thread carries parentThreadId",
			raw:  `{"id":"t3","parentThreadId":"t1","createdAt":10}`,
			want: cloudmcp.Session{ID: "t3", Agent: "codex", Parent: "t1", UpdatedAt: 10000},
			ok:   true,
		},
		{
			name: "spawn source names the parent",
			raw:  `{"id":"t4","source":{"subAgent":{"thread_spawn":{"parent_thread_id":"t2"}}},"createdAt":10}`,
			want: cloudmcp.Session{ID: "t4", Agent: "codex", Parent: "t2", UpdatedAt: 10000},
			ok:   true,
		},
		{
			name: "blank or self parent is none",
			raw:  `{"id":"t5","parentThreadId":" t5 ","createdAt":10}`,
			want: cloudmcp.Session{ID: "t5", Agent: "codex", UpdatedAt: 10000},
			ok:   true,
		},
		{name: "no id", raw: `{"name":"x"}`},
		{name: "bad json", raw: `[`},
	}
	for _, tt := range tests {
		t.Run(tt.name, func(t *testing.T) {
			got, ok := sessionFromThread(json.RawMessage(tt.raw))
			if ok != tt.ok || !reflect.DeepEqual(got, tt.want) {
				t.Fatalf("sessionFromThread() = %#v, %v; want %#v, %v", got, ok, tt.want, tt.ok)
			}
		})
	}
}

func TestSessionFromThreadResult(t *testing.T) {
	raw := json.RawMessage(`{"thread":{"id":"t1","cwd":"/w","updatedAt":5},"model":"gpt-5","modelProvider":"openai"}`)
	got, ok := sessionFromThreadResult(raw)
	want := cloudmcp.Session{ID: "t1", Agent: "codex", Directory: "/w", Model: "gpt-5", UpdatedAt: 5000}
	if !ok || !reflect.DeepEqual(got, want) {
		t.Fatalf("sessionFromThreadResult() = %#v, %v; want %#v, true", got, ok, want)
	}
	if _, ok := sessionFromThreadResult(json.RawMessage(`{"thread":null}`)); ok {
		t.Fatal("null thread should not map")
	}
}

// TestMergeSpawned: subagent threads fetched per parent join the list once, stay linked to their
// parent, and their own children follow breadth first; top-level threads stay parentless.
func TestMergeSpawned(t *testing.T) {
	tops := []cloudmcp.Session{
		{ID: "p1", Agent: "codex", UpdatedAt: 30},
		{ID: "p2", Agent: "codex", UpdatedAt: 20},
	}
	spawned := map[string][]cloudmcp.Session{
		"p1": {
			{ID: "c1", Agent: "codex", Parent: "p1", UpdatedAt: 40},
			{ID: "p1", Agent: "codex", UpdatedAt: 30}, // a server that lists the parent anyway
		},
		"p2": {{ID: "c2", Agent: "codex", UpdatedAt: 10}}, // no parent field: the query names it
		"c1": {{ID: "g1", Agent: "codex", Parent: "c1", UpdatedAt: 50}},
	}
	var asked []string
	got, err := mergeSpawned(context.Background(), tops, func(_ context.Context, parent string) ([]cloudmcp.Session, bool, error) {
		asked = append(asked, parent)
		return spawned[parent], true, nil
	})
	if err != nil {
		t.Fatal(err)
	}
	want := []string{"g1", "c1", "p1", "p2", "c2"}
	if len(got) != len(want) {
		t.Fatalf("mergeSpawned() = %+v, want %v", got, want)
	}
	for i, id := range want {
		if got[i].ID != id {
			t.Fatalf("session %d = %q, want %q (all: %+v)", i, got[i].ID, id, got)
		}
	}
	byID := map[string]cloudmcp.Session{}
	for _, s := range got {
		byID[s.ID] = s
	}
	if byID["p1"].Parent != "" || byID["p2"].Parent != "" {
		t.Fatalf("a top-level thread got a parent: %+v", byID)
	}
	if byID["c1"].Parent != "p1" || byID["c2"].Parent != "p2" || byID["g1"].Parent != "c1" {
		t.Fatalf("spawned threads lost their parent: %+v", byID)
	}
	if len(asked) != 5 {
		t.Fatalf("asked %v, want each thread once", asked)
	}
}

// TestMergeSpawnedBudgetAndErrors: cached answers cost nothing against the per-list budget, an
// app-server refusal for one parent is skipped, any other error fails the list, and a canceled
// context stops it.
func TestMergeSpawnedBudgetAndErrors(t *testing.T) {
	many := make([]cloudmcp.Session, spawnQueriesPerList+10)
	for i := range many {
		many[i] = cloudmcp.Session{ID: fmt.Sprintf("t%d", i)}
	}
	fetched := 0
	got, err := mergeSpawned(context.Background(), many, func(_ context.Context, parent string) ([]cloudmcp.Session, bool, error) {
		if parent == "t0" {
			return nil, false, nil // cached: not an app-server read
		}
		fetched++
		return nil, true, nil
	})
	if err != nil {
		t.Fatal(err)
	}
	if fetched != spawnQueriesPerList {
		t.Fatalf("app-server reads = %d, want the cap %d", fetched, spawnQueriesPerList)
	}
	if len(got) != len(many) {
		t.Fatalf("mergeSpawned() = %d sessions, want the %d listed ones", len(got), len(many))
	}

	one := []cloudmcp.Session{{ID: "p"}}
	got, err = mergeSpawned(context.Background(), one, func(context.Context, string) ([]cloudmcp.Session, bool, error) {
		return nil, true, &RPCError{Code: -32600, Message: "not a thread id"}
	})
	if err != nil || len(got) != 1 {
		t.Fatalf("refused parent: %v, %v; want the list kept", got, err)
	}

	if _, err := mergeSpawned(context.Background(), one, func(context.Context, string) ([]cloudmcp.Session, bool, error) {
		return nil, true, errors.New("app-server gone")
	}); err == nil || !strings.Contains(err.Error(), "app-server gone") {
		t.Fatalf("real error = %v, want it returned", err)
	}

	ctx, cancel := context.WithCancel(context.Background())
	cancel()
	if _, err := mergeSpawned(ctx, one, func(context.Context, string) ([]cloudmcp.Session, bool, error) {
		t.Fatal("spawn called after the context was canceled")
		return nil, true, nil
	}); !errors.Is(err, context.Canceled) {
		t.Fatalf("canceled context = %v, want context.Canceled", err)
	}
}

// TestSpawnCache: stored answers are served until they expire, and the cache stays bounded.
func TestSpawnCache(t *testing.T) {
	c := NewCloud(nil)
	child := cloudmcp.Session{ID: "c1", Parent: "p1"}
	c.storeSpawned("p1", []cloudmcp.Session{child})
	got, ok := c.cachedSpawned("p1")
	if !ok || len(got) != 1 || got[0] != child {
		t.Fatalf("cachedSpawned() = %+v, %v; want the stored child", got, ok)
	}
	// the cached copy is not shared with the caller
	got[0].Parent = "mutated"
	if again, _ := c.cachedSpawned("p1"); again[0].Parent != "p1" {
		t.Fatal("cachedSpawned returned the cache's own slice")
	}
	// expired entries are not served
	c.spawnMu.Lock()
	c.spawnCache["p1"] = spawnEntry{children: []cloudmcp.Session{child}, at: time.Now().Add(-spawnCacheTTL - time.Second)}
	c.spawnMu.Unlock()
	if _, ok := c.cachedSpawned("p1"); ok {
		t.Fatal("an expired entry was served")
	}
	for i := 0; i < spawnCacheMax*2; i++ {
		c.storeSpawned(fmt.Sprintf("p%d", i), nil)
	}
	c.spawnMu.Lock()
	size := len(c.spawnCache)
	c.spawnMu.Unlock()
	if size > spawnCacheMax {
		t.Fatalf("spawn cache holds %d entries, want <= %d", size, spawnCacheMax)
	}
}

func TestStatusFromThread(t *testing.T) {
	thread := func(status string) json.RawMessage {
		return json.RawMessage(`{"thread":{"id":"t1","name":"Chat","model":"m","cwd":"/w","createdAt":10,"updatedAt":20,"status":{"type":"` + status + `"}}}`)
	}
	base := cloudmcp.Status{Session: cloudmcp.Session{ID: "t1", Agent: "codex", Title: "Chat", Directory: "/w", Model: "m", UpdatedAt: 20000}}
	tests := []struct {
		name    string
		raw     json.RawMessage
		pending []*PendingRequest
		want    cloudmcp.Status
		ok      bool
	}{
		{name: "active is running", raw: thread("active"), want: withState(base, "running"), ok: true},
		{name: "idle", raw: thread("idle"), want: withState(base, "idle"), ok: true},
		{name: "notLoaded is idle", raw: thread("notLoaded"), want: withState(base, "idle"), ok: true},
		{name: "systemError is error", raw: thread("systemError"), want: withState(base, "error"), ok: true},
		{
			name: "a command approval waits",
			raw:  thread("active"),
			pending: []*PendingRequest{{
				Key: "r1", Method: "item/commandExecution/requestApproval", ThreadID: "t1",
				Params: json.RawMessage(`{"threadId":"t1","command":["bash","-lc","go test ./..."],"reason":"check"}`),
			}},
			want: withWait(base, "run: go test ./... (check)", []string{"approve", "deny"}),
			ok:   true,
		},
		{
			name: "a question waits with its options",
			raw:  thread("active"),
			pending: []*PendingRequest{{
				Key: "r2", Method: "item/tool/requestUserInput", ThreadID: "t1",
				Params: json.RawMessage(`{"threadId":"t1","questions":[{"question":"Pick one","options":[{"label":"A"},{"label":"B"}]}]}`),
			}},
			want: withWait(base, "Pick one", []string{"A", "B"}),
			ok:   true,
		},
		{
			name: "an old approval is matched by conversationId",
			raw:  thread("active"),
			pending: []*PendingRequest{{
				Key: "r3", Method: "execCommandApproval",
				Params: json.RawMessage(`{"conversationId":"t1","command":"ls -la"}`),
			}},
			want: withWait(base, "run: ls -la", []string{"approve", "deny"}),
			ok:   true,
		},
		{
			name: "another thread's request does not wait here",
			raw:  thread("active"),
			pending: []*PendingRequest{{
				Key: "r4", Method: "execCommandApproval", ThreadID: "other", Params: json.RawMessage(`{"command":"ls"}`),
			}},
			want: withState(base, "running"),
			ok:   true,
		},
		{name: "no thread", raw: json.RawMessage(`{"thread":null}`)},
		{name: "bad json", raw: json.RawMessage(`{`)},
	}
	for _, tt := range tests {
		t.Run(tt.name, func(t *testing.T) {
			got, ok := statusFromThread(tt.raw, tt.pending)
			if ok != tt.ok || !reflect.DeepEqual(got, tt.want) {
				t.Fatalf("statusFromThread() = %#v, %v; want %#v, %v", got, ok, tt.want, tt.ok)
			}
		})
	}
}

func withState(s cloudmcp.Status, state string) cloudmcp.Status {
	s.State = state
	return s
}

func withWait(s cloudmcp.Status, waitingOn string, options []string) cloudmcp.Status {
	s.State, s.WaitingOn, s.Options = "waiting", waitingOn, options
	return s
}

func TestWaitingFromRequest(t *testing.T) {
	tests := []struct {
		name        string
		req         *PendingRequest
		wantText    string
		wantOptions []string
	}{
		{
			name:     "file change names the file",
			req:      &PendingRequest{Method: "applyPatchApproval", Params: json.RawMessage(`{"fileChanges":{"/w/src/main.go":"@@ diff"}}`)},
			wantText: "edit main.go", wantOptions: []string{"approve", "deny"},
		},
		{
			name:     "elicitation shows its message",
			req:      &PendingRequest{Method: "mcpServer/elicitation/request", Params: json.RawMessage(`{"message":"Allow the MCP server?"}`)},
			wantText: "Allow the MCP server?", wantOptions: []string{"approve", "deny"},
		},
		{
			name:     "unknown method falls back to its name",
			req:      &PendingRequest{Method: "some/approval"},
			wantText: "some/approval",
		},
	}
	for _, tt := range tests {
		t.Run(tt.name, func(t *testing.T) {
			text, options := waitingFromRequest(tt.req)
			if text != tt.wantText || !reflect.DeepEqual(options, tt.wantOptions) {
				t.Fatalf("waitingFromRequest() = %q, %v; want %q, %v", text, options, tt.wantText, tt.wantOptions)
			}
		})
	}
}

func TestMessagesFromTurns(t *testing.T) {
	raw := json.RawMessage(`{"data":[
		{"id":"turn3","startedAt":300,"status":"completed","items":[
			{"id":"u3","type":"userMessage","content":[{"type":"text","text":"third"}],"startedAtMs":300000},
			{"id":"a3","type":"agentMessage","text":"answer three"}
		]},
		{"id":"turn2","startedAt":200,"items":[
			{"id":"u2","type":"userMessage","content":[{"type":"text","text":"second"}]},
			{"id":"r2","type":"reasoning","summary":["thinking"]},
			{"id":"c2","type":"commandExecution","command":"ls"},
			{"id":"a2","type":"agentMessage","text":"answer two"}
		]},
		{"id":"turn1","startedAt":100,"items":[
			{"id":"u1","type":"userMessage","content":[{"type":"text","text":"first"}]},
			{"id":"a1","type":"agentMessage","text":"answer one"}
		]}
	]}`)
	all := []cloudmcp.Message{
		{Role: "user", Text: "first", Time: 100000},
		{Role: "assistant", Text: "answer one", Time: 100000},
		{Role: "user", Text: "second", Time: 200000},
		{Role: "assistant", Text: "answer two", Time: 200000},
		{Role: "user", Text: "third", Time: 300000},
		{Role: "assistant", Text: "answer three", Time: 300000},
	}
	tests := []struct {
		name     string
		limit    int
		maxChars int
		want     []cloudmcp.Message
	}{
		{name: "every message, oldest first", limit: 0, want: all},
		{name: "the latest ones only", limit: 2, want: all[4:]},
		{name: "cut to maxChars", limit: 0, maxChars: 4,
			want: []cloudmcp.Message{
				{Role: "user", Text: "fir…", Time: 100000},
				{Role: "assistant", Text: "ans…", Time: 100000},
				{Role: "user", Text: "sec…", Time: 200000},
				{Role: "assistant", Text: "ans…", Time: 200000},
				{Role: "user", Text: "thi…", Time: 300000},
				{Role: "assistant", Text: "ans…", Time: 300000},
			}},
	}
	for _, tt := range tests {
		t.Run(tt.name, func(t *testing.T) {
			got := messagesFromTurns(raw, tt.limit, tt.maxChars)
			if !reflect.DeepEqual(got, tt.want) {
				t.Fatalf("messagesFromTurns() = %#v, want %#v", got, tt.want)
			}
		})
	}
	if got := messagesFromTurns(json.RawMessage(`bad`), 5, 5); got != nil {
		t.Fatalf("bad json should map to nil, got %#v", got)
	}
}

// TestMessagesPagesUntilEnoughText: one turn page can hold no user/assistant text (tool traffic, reasoning), so
// older pages are read until limit messages are collected; a page that already has enough ends the walk.
func TestMessagesPagesUntilEnoughText(t *testing.T) {
	c, f := newFakeCloud(t, func(method string, params json.RawMessage) (json.RawMessage, *RPCError) {
		var p map[string]interface{}
		_ = json.Unmarshal(params, &p)
		if p["cursor"] == nil {
			return json.RawMessage(`{"data":[{"startedAt":2,"items":[{"type":"reasoning","text":"hmm"}]}],"nextCursor":"older"}`), nil
		}
		return json.RawMessage(`{"data":[{"startedAt":1,"items":[{"type":"userMessage","content":[{"type":"text","text":"one"}]}]}],"nextCursor":null}`), nil
	})
	msgs, err := c.Messages(context.Background(), "t1", 5, 0)
	if err != nil {
		t.Fatal(err)
	}
	if len(msgs) != 1 || msgs[0].Text != "one" {
		t.Fatalf("Messages() = %#v, want the older page's message", msgs)
	}
	if n := countRequests(f, "thread/turns/list"); n != 2 {
		t.Fatalf("thread/turns/list sent %d times, want 2", n)
	}

	c2, f2 := newFakeCloud(t, func(method string, params json.RawMessage) (json.RawMessage, *RPCError) {
		return json.RawMessage(`{"data":[{"startedAt":1,"items":[{"type":"userMessage","content":[{"type":"text","text":"one"}]}]}],"nextCursor":"older"}`), nil
	})
	if msgs, err := c2.Messages(context.Background(), "t1", 1, 0); err != nil || len(msgs) != 1 {
		t.Fatalf("Messages() = %#v, %v", msgs, err)
	}
	if n := countRequests(f2, "thread/turns/list"); n != 1 {
		t.Fatalf("thread/turns/list sent %d times, want 1 once enough text was read", n)
	}
}

func TestMessageFromItem(t *testing.T) {
	tests := []struct {
		name string
		raw  string
		want cloudmcp.Message
		ok   bool
	}{
		{
			name: "agent content parts when text is missing",
			raw:  `{"type":"agentMessage","content":[{"type":"output_text","text":"hello "},{"type":"output_text","text":"world"}]}`,
			want: cloudmcp.Message{Role: "assistant", Text: "hello \nworld"},
			ok:   true,
		},
		{
			name: "internal AgentMessage shape",
			raw:  `{"type":"AgentMessage","text":"hi"}`,
			want: cloudmcp.Message{Role: "assistant", Text: "hi"},
			ok:   true,
		},
		{name: "reasoning is dropped", raw: `{"type":"reasoning","text":"why"}`},
		{name: "empty user message is dropped", raw: `{"type":"userMessage","content":[]}`},
	}
	for _, tt := range tests {
		t.Run(tt.name, func(t *testing.T) {
			got, ok := messageFromItem(json.RawMessage(tt.raw), 0)
			if ok != tt.ok || !reflect.DeepEqual(got, tt.want) {
				t.Fatalf("messageFromItem() = %#v, %v; want %#v, %v", got, ok, tt.want, tt.ok)
			}
		})
	}
}

func TestClipText(t *testing.T) {
	tests := []struct {
		in       string
		maxChars int
		want     string
	}{
		{in: "short", maxChars: 10, want: "short"},
		{in: "exactly", maxChars: 7, want: "exactly"},
		{in: "abcdef", maxChars: 4, want: "abc…"},
		{in: "abcdef", maxChars: 1, want: "a"},
		{in: "héllo wörld", maxChars: 4, want: "hél…"},
		{in: "unchanged", maxChars: 0, want: "unchanged"},
	}
	for _, tt := range tests {
		if got := clipText(tt.in, tt.maxChars); got != tt.want {
			t.Fatalf("clipText(%q, %d) = %q, want %q", tt.in, tt.maxChars, got, tt.want)
		}
	}
}

func TestContextUsageFromFrame(t *testing.T) {
	tests := []struct {
		name     string
		frame    string
		wantID   string
		wantUsed int64
		wantLim  int64
		ok       bool
	}{
		{
			name:     "bridge line with totalTokens",
			frame:    `{"type":"bridge_line","seq":7,"data":{"method":"thread/tokenUsage/updated","params":{"threadId":"t1","tokenUsage":{"last":{"inputTokens":100,"cachedInputTokens":10,"outputTokens":20,"totalTokens":120},"modelContextWindow":200000}}}}`,
			wantID:   "t1",
			wantUsed: 120,
			wantLim:  200000,
			ok:       true,
		},
		{
			name:     "raw notification, used from input plus output",
			frame:    `{"method":"thread/tokenUsage/updated","params":{"threadId":"t2","tokenUsage":{"last":{"inputTokens":30,"outputTokens":5}}}}`,
			wantID:   "t2",
			wantUsed: 35,
			ok:       true,
		},
		{
			name:  "another method",
			frame: `{"type":"bridge_line","seq":8,"data":{"method":"turn/started","params":{"threadId":"t1"}}}`,
		},
		{name: "malformed", frame: `{`},
	}
	for _, tt := range tests {
		t.Run(tt.name, func(t *testing.T) {
			id, used, limit, ok := contextUsageFromFrame([]byte(tt.frame))
			if ok != tt.ok || id != tt.wantID || used != tt.wantUsed || limit != tt.wantLim {
				t.Fatalf("contextUsageFromFrame() = %q, %d, %d, %v; want %q, %d, %d, %v",
					id, used, limit, ok, tt.wantID, tt.wantUsed, tt.wantLim, tt.ok)
			}
		})
	}
}

func TestThreadStartParams(t *testing.T) {
	tests := []struct {
		name      string
		p         cloudmcp.NewParams
		workspace string
		want      map[string]interface{}
	}{
		{
			name:      "model and workspace",
			p:         cloudmcp.NewParams{Workspace: "/ignored", Model: "gpt-5", Effort: "high"},
			workspace: "/w",
			want: map[string]interface{}{
				"cwd": "/w", "model": "gpt-5", "approvalPolicy": "on-request", "sandbox": "workspace-write", "serviceName": "AntiGem",
			},
		},
		{
			name:      "no model, no workspace",
			p:         cloudmcp.NewParams{},
			workspace: "",
			want: map[string]interface{}{
				"approvalPolicy": "on-request", "sandbox": "workspace-write", "serviceName": "AntiGem",
			},
		},
	}
	for _, tt := range tests {
		t.Run(tt.name, func(t *testing.T) {
			got := threadStartParams(tt.p, tt.workspace)
			if !reflect.DeepEqual(got, tt.want) {
				t.Fatalf("threadStartParams() = %#v, want %#v", got, tt.want)
			}
			if _, has := got["effort"]; has {
				t.Fatalf("effort is a per-turn setting, not a thread one: %#v", got)
			}
		})
	}
}

func TestTurnStartParams(t *testing.T) {
	input := []map[string]interface{}{{"type": "text", "text": "hello", "text_elements": []interface{}{}}}
	tests := []struct {
		name   string
		model  string
		effort string
		want   map[string]interface{}
	}{
		{
			name: "minimal",
			want: map[string]interface{}{"threadId": "t1", "input": input},
		},
		{
			name:  "model and effort when known",
			model: "gpt-5", effort: "high",
			want: map[string]interface{}{"threadId": "t1", "input": input, "model": "gpt-5", "effort": "high"},
		},
	}
	for _, tt := range tests {
		t.Run(tt.name, func(t *testing.T) {
			got := turnStartParams("t1", "hello", tt.model, tt.effort)
			if !reflect.DeepEqual(got, tt.want) {
				t.Fatalf("turnStartParams() = %#v, want %#v", got, tt.want)
			}
		})
	}
}

func TestSettingsParams(t *testing.T) {
	if got, want := settingsParams("t1", "m", "high"), map[string]interface{}{"threadId": "t1", "model": "m", "effort": "high"}; !reflect.DeepEqual(got, want) {
		t.Fatalf("settingsParams() = %#v, want %#v", got, want)
	}
	if got, want := settingsParams("t1", "m", ""), map[string]interface{}{"threadId": "t1", "model": "m"}; !reflect.DeepEqual(got, want) {
		t.Fatalf("settingsParams() = %#v, want %#v", got, want)
	}
}

func TestContextUsageScansOnlyNewEvents(t *testing.T) {
	m := &Manager{}
	c := NewCloud(m)
	m.events = []event{{seq: 1, frame: []byte(`{"method":"thread/tokenUsage/updated","params":{"threadId":"t1","tokenUsage":{"last":{"totalTokens":10},"modelContextWindow":100}}}`)}}
	if used, limit := c.contextUsage("t1"); used != 10 || limit != 100 {
		t.Fatalf("contextUsage(t1) = %d, %d; want 10, 100", used, limit)
	}
	m.events = append(m.events, event{seq: 2, frame: []byte(`{"method":"thread/tokenUsage/updated","params":{"threadId":"t2","tokenUsage":{"last":{"totalTokens":20}}}}`)})
	if used, limit := c.contextUsage("t2"); used != 20 || limit != 0 {
		t.Fatalf("contextUsage(t2) = %d, %d; want 20, 0", used, limit)
	}
	// t1's reading stays cached after the buffer moved on
	if used, limit := c.contextUsage("t1"); used != 10 || limit != 100 {
		t.Fatalf("contextUsage(t1) after scan = %d, %d; want 10, 100", used, limit)
	}
}

// TestContextUsageConcurrent runs scans while the event buffer grows: every field a scan touches (usageSeq and the
// cached readings) must stay under one lock. Fails under -race if usageSeq is read and written under different ones.
func TestContextUsageConcurrent(t *testing.T) {
	m := &Manager{}
	c := NewCloud(m)
	frame := func(i int64) []byte {
		return []byte(fmt.Sprintf(`{"method":"thread/tokenUsage/updated","params":{"threadId":"t%d","tokenUsage":{"last":{"totalTokens":%d}}}}`, i%4, i))
	}
	m.events = []event{{seq: 1, frame: frame(1)}}
	var wg sync.WaitGroup
	for g := 0; g < 8; g++ {
		wg.Add(1)
		go func(g int) {
			defer wg.Done()
			for i := 0; i < 100; i++ {
				c.contextUsage(fmt.Sprintf("t%d", g%4))
			}
		}(g)
	}
	wg.Add(1)
	go func() {
		defer wg.Done()
		for i := int64(2); i < 100; i++ {
			m.evMu.Lock()
			m.events = append(m.events, event{seq: i, frame: frame(i)})
			m.evMu.Unlock()
		}
	}()
	wg.Wait()
}

// fakeRequest is one JSON-RPC request the fake app-server received.
type fakeRequest struct {
	method string
	params json.RawMessage
}

// fakeCodex answers Manager.Call in-process: calls are written to a pipe, decoded, answered by fn and fed back
// through handleLine, so Cloud is tested without a Codex binary.
type fakeCodex struct {
	mu   sync.Mutex
	sent []fakeRequest
}

func (f *fakeCodex) requests() []fakeRequest {
	f.mu.Lock()
	defer f.mu.Unlock()
	return append([]fakeRequest(nil), f.sent...)
}

func newFakeCloud(t *testing.T, fn func(method string, params json.RawMessage) (json.RawMessage, *RPCError)) (*Cloud, *fakeCodex) {
	t.Helper()
	m := NewManager(t.TempDir(), t.TempDir(), "")
	pr, pw := io.Pipe()
	// a fake live process: Ensure() sees it running and never starts a real app-server
	p := &process{gen: 1, cmd: &exec.Cmd{}, stdin: pw, exited: make(chan struct{}), calls: map[int64]chan rpcResult{}}
	m.proc = p
	f := &fakeCodex{}
	go func() {
		dec := json.NewDecoder(pr)
		for {
			var msg wireMessage
			if err := dec.Decode(&msg); err != nil {
				return
			}
			if msg.Method == "" {
				continue
			}
			f.mu.Lock()
			f.sent = append(f.sent, fakeRequest{method: msg.Method, params: msg.Params})
			f.mu.Unlock()
			if len(msg.ID) == 0 || string(msg.ID) == "null" {
				continue
			}
			res, rpcErr := fn(msg.Method, msg.Params)
			reply := map[string]interface{}{"id": msg.ID}
			if rpcErr != nil {
				reply["error"] = rpcErr
			} else {
				if res == nil {
					res = json.RawMessage(`{}`)
				}
				reply["result"] = res
			}
			line, err := json.Marshal(reply)
			if err != nil {
				return
			}
			m.handleLine(p, line)
		}
	}()
	t.Cleanup(func() { _ = pw.Close() })
	return NewCloud(m), f
}

// paramsOf decodes the params of the last request with method.
func paramsOf(t *testing.T, f *fakeCodex, method string) map[string]interface{} {
	t.Helper()
	var raw json.RawMessage
	found := false
	for _, r := range f.requests() {
		if r.method == method {
			raw, found = r.params, true
		}
	}
	if !found {
		t.Fatalf("no %s request was sent: %#v", method, f.requests())
	}
	var p map[string]interface{}
	if err := json.Unmarshal(raw, &p); err != nil {
		t.Fatalf("%s params %s: %v", method, raw, err)
	}
	return p
}

func countRequests(f *fakeCodex, method string) int {
	n := 0
	for _, r := range f.requests() {
		if r.method == method {
			n++
		}
	}
	return n
}

func TestNewAppliesEffort(t *testing.T) {
	c, f := newFakeCloud(t, func(method string, params json.RawMessage) (json.RawMessage, *RPCError) {
		if method == "thread/start" {
			return json.RawMessage(`{"thread":{"id":"t1","cwd":"/w","updatedAt":5},"model":"default"}`), nil
		}
		return json.RawMessage(`{}`), nil
	})
	got, err := c.New(context.Background(), cloudmcp.NewParams{Model: "gpt-5", Effort: "high", Title: "Chat"})
	if err != nil {
		t.Fatal(err)
	}
	if got.Model != "gpt-5" {
		t.Fatalf("Session.Model = %q, want the applied model gpt-5", got.Model)
	}
	want := map[string]interface{}{"threadId": "t1", "model": "gpt-5", "effort": "high"}
	if p := paramsOf(t, f, "thread/settings/update"); !reflect.DeepEqual(p, want) {
		t.Fatalf("thread/settings/update params = %#v, want %#v", p, want)
	}
	if model, effort := c.remembered("t1"); model != "gpt-5" || effort != "high" {
		t.Fatalf("remembered() = %q %q, want gpt-5 high", model, effort)
	}
}

func TestNewReportsEffortUpdateError(t *testing.T) {
	c, _ := newFakeCloud(t, func(method string, params json.RawMessage) (json.RawMessage, *RPCError) {
		switch method {
		case "thread/start":
			return json.RawMessage(`{"thread":{"id":"t1"}}`), nil
		case "thread/settings/update":
			return nil, &RPCError{Code: -32602, Message: "no effort here"}
		}
		return json.RawMessage(`{}`), nil
	})
	if _, err := c.New(context.Background(), cloudmcp.NewParams{Effort: "high"}); err == nil {
		t.Fatal("New() must report a failed thread/settings/update")
	}
}

func TestModelRetriesWithoutUnsupportedEffort(t *testing.T) {
	c, f := newFakeCloud(t, func(method string, params json.RawMessage) (json.RawMessage, *RPCError) {
		switch method {
		case "thread/resume":
			return json.RawMessage(`{"thread":{"id":"t1"}}`), nil
		case "thread/settings/update":
			var p map[string]interface{}
			_ = json.Unmarshal(params, &p)
			if _, has := p["effort"]; has {
				return nil, &RPCError{Code: -32602, Message: `unknown field "effort"`}
			}
		}
		return json.RawMessage(`{}`), nil
	})
	got, err := c.Model(context.Background(), "t1", "gpt-5", "high")
	if err != nil {
		t.Fatal(err)
	}
	if got.Model != "gpt-5" || got.Effort != "" {
		t.Fatalf("Model() = %#v, want the model alone", got)
	}
	if n := countRequests(f, "thread/settings/update"); n != 2 {
		t.Fatalf("thread/settings/update sent %d times, want the effort call then the model-only retry", n)
	}
	if model, effort := c.remembered("t1"); model != "gpt-5" || effort != "" {
		t.Fatalf("remembered() = %q %q, want gpt-5 and no stale effort", model, effort)
	}
}

func TestModelKeepsOtherErrors(t *testing.T) {
	c, f := newFakeCloud(t, func(method string, params json.RawMessage) (json.RawMessage, *RPCError) {
		switch method {
		case "thread/resume":
			return json.RawMessage(`{"thread":{"id":"t1"}}`), nil
		case "thread/settings/update":
			return nil, &RPCError{Code: -32602, Message: "model gpt-5 not found"}
		}
		return json.RawMessage(`{}`), nil
	})
	_, err := c.Model(context.Background(), "t1", "gpt-5", "high")
	var rpcErr *RPCError
	if !errors.As(err, &rpcErr) || rpcErr.Message != "model gpt-5 not found" {
		t.Fatalf("Model() error = %v, want the app-server's own error unchanged", err)
	}
	if n := countRequests(f, "thread/settings/update"); n != 1 {
		t.Fatalf("thread/settings/update sent %d times, want no retry for another error", n)
	}
	if model, effort := c.remembered("t1"); model != "" || effort != "" {
		t.Fatalf("a failed switch must not be cached: %q %q", model, effort)
	}
}

func TestModelOnlySwitchClearsEffort(t *testing.T) {
	c, f := newFakeCloud(t, func(method string, params json.RawMessage) (json.RawMessage, *RPCError) {
		if method == "thread/resume" {
			return json.RawMessage(`{"thread":{"id":"t1"}}`), nil
		}
		return json.RawMessage(`{}`), nil
	})
	c.remember("t1", "gpt-5", "high")
	got, err := c.Model(context.Background(), "t1", "gpt-5-mini", "")
	if err != nil {
		t.Fatal(err)
	}
	if got.Model != "gpt-5-mini" || got.Effort != "" {
		t.Fatalf("Model() = %#v, want the new model with no effort", got)
	}
	if p := paramsOf(t, f, "thread/settings/update"); p["model"] != "gpt-5-mini" {
		t.Fatalf("thread/settings/update params = %#v, want the new model", p)
	}
	if model, effort := c.remembered("t1"); model != "gpt-5-mini" || effort != "" {
		t.Fatalf("remembered() = %q %q, want gpt-5-mini and no stale effort", model, effort)
	}
	// Prompt must not replay the old effort with the new model.
	if err := c.Prompt(context.Background(), "t1", "hi"); err != nil {
		t.Fatal(err)
	}
	p := paramsOf(t, f, "turn/start")
	if p["model"] != "gpt-5-mini" {
		t.Fatalf("turn/start params = %#v, want the new model", p)
	}
	if _, has := p["effort"]; has {
		t.Fatalf("turn/start replayed a stale effort: %#v", p)
	}
}

func TestEffortUnsupported(t *testing.T) {
	tests := []struct {
		name string
		err  error
		want bool
	}{
		// field-level errors: the effort field itself is unknown, so the model-only retry is right
		{name: "unknown field", err: errors.New(`unknown field "effort"`), want: true},
		{name: "unsupported parameter", err: errors.New("unsupported parameter: effort"), want: true},
		{name: "unexpected field", err: errors.New("unexpected field effort"), want: true},
		{name: "unrecognized field", err: errors.New(`unrecognized field "effort"`), want: true},
		{name: "field is unknown", err: errors.New("field 'effort' is unknown"), want: true},
		// value errors: the field is known, the value is not, so the failure must be reported
		{name: "invalid effort value", err: errors.New("invalid effort value"), want: false},
		{name: "unknown effort value", err: errors.New(`unknown effort "ultra"`), want: false},
		{name: "effort not allowed", err: errors.New(`effort "ultra" is not allowed`), want: false},
		{name: "invalid value for the effort parameter", err: errors.New("invalid value for parameter effort"), want: false},
		// not about the effort field
		{name: "another field", err: errors.New(`unknown field "model"`), want: false},
		{name: "another failure", err: errors.New("model gpt-5 not found"), want: false},
	}
	for _, tt := range tests {
		t.Run(tt.name, func(t *testing.T) {
			if got := effortUnsupported(tt.err); got != tt.want {
				t.Fatalf("effortUnsupported(%q) = %v, want %v", tt.err, got, tt.want)
			}
		})
	}
}

func TestModelKeepsInvalidEffortError(t *testing.T) {
	c, f := newFakeCloud(t, func(method string, params json.RawMessage) (json.RawMessage, *RPCError) {
		switch method {
		case "thread/resume":
			return json.RawMessage(`{"thread":{"id":"t1"}}`), nil
		case "thread/settings/update":
			return nil, &RPCError{Code: -32602, Message: `unknown effort "ultra"`}
		}
		return json.RawMessage(`{}`), nil
	})
	_, err := c.Model(context.Background(), "t1", "gpt-5", "ultra")
	var rpcErr *RPCError
	if !errors.As(err, &rpcErr) || rpcErr.Message != `unknown effort "ultra"` {
		t.Fatalf("Model() error = %v, want the app-server's own error unchanged", err)
	}
	if n := countRequests(f, "thread/settings/update"); n != 1 {
		t.Fatalf("thread/settings/update sent %d times, want no retry for a bad effort value", n)
	}
}

func TestRememberAndForgot(t *testing.T) {
	c := NewCloud(nil)
	if model, effort := c.remembered("t1"); model != "" || effort != "" {
		t.Fatalf("a new adapter knows nothing: %q %q", model, effort)
	}
	c.remember("t1", "m1", "")
	c.remember("t1", "", "high")
	if model, effort := c.remembered("t1"); model != "m1" || effort != "high" {
		t.Fatalf("remembered() = %q %q, want m1 high", model, effort)
	}
}

// testProcess is a live process whose stdin is a pipe the test controls.
func testProcess(t *testing.T) (*process, *os.File) {
	t.Helper()
	pr, pw, err := os.Pipe()
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { _ = pr.Close() })
	return &process{stdin: pw, exited: make(chan struct{}), calls: map[int64]chan rpcResult{}}, pr
}

// TestWriteStopsOnStalledStdin: a child that stops reading stdin must not block a handler forever. The write gives up
// at the deadline, marks the process dead (a half-written line cannot be trusted) and stops it.
func TestWriteStopsOnStalledStdin(t *testing.T) {
	old := stdinWriteTimeout
	stdinWriteTimeout = 100 * time.Millisecond
	t.Cleanup(func() { stdinWriteTimeout = old })

	p, _ := testProcess(t)
	m := NewManager(t.TempDir(), t.TempDir(), "")
	start := time.Now()
	err := m.write(context.Background(), p, strings.Repeat("x", 1<<20)) // more than a 64 KiB pipe buffer
	if err == nil || !strings.Contains(err.Error(), "stalled") {
		t.Fatalf("write() error = %v, want a stall error", err)
	}
	if elapsed := time.Since(start); elapsed > 5*time.Second {
		t.Fatalf("write() took %s, want it bounded by the deadline", elapsed)
	}
	if p.alive() {
		t.Fatal("the process is still alive after a stalled write")
	}
}

// TestWriteSkipsDoneContext: nothing is written once the caller's context is done.
func TestWriteSkipsDoneContext(t *testing.T) {
	old := stdinWriteTimeout
	stdinWriteTimeout = 100 * time.Millisecond
	t.Cleanup(func() { stdinWriteTimeout = old })

	p, _ := testProcess(t)
	m := NewManager(t.TempDir(), t.TempDir(), "")
	ctx, cancel := context.WithCancel(context.Background())
	cancel()
	// larger than the pipe buffer: had it written, it would have blocked and failed with a stall
	if err := m.write(ctx, p, strings.Repeat("x", 1<<20)); !errors.Is(err, context.Canceled) {
		t.Fatalf("write() with a done context = %v, want context.Canceled", err)
	}
	if p.dead.Load() {
		t.Fatal("a caller cancellation must not mark the process dead")
	}
}

// fillPipe fills p's stdin pipe so the next write cannot put a single byte in.
func fillPipe(t *testing.T, p *process) {
	t.Helper()
	f := p.stdin.(*os.File)
	_ = f.SetWriteDeadline(time.Now().Add(50 * time.Millisecond))
	_, _ = f.Write(make([]byte, 8<<20))
	_ = f.SetWriteDeadline(time.Time{})
}

// TestWriteCallerDeadlineKeepsProcess: a caller deadline that expires before a byte was written leaves the stream
// intact, so the process must stay alive for the next request.
func TestWriteCallerDeadlineKeepsProcess(t *testing.T) {
	p, _ := testProcess(t)
	m := NewManager(t.TempDir(), t.TempDir(), "")
	fillPipe(t, p)
	ctx, cancel := context.WithTimeout(context.Background(), 100*time.Millisecond)
	defer cancel()
	// the write deadline and the context timer expire together, so either deadline error may surface first
	if err := m.write(ctx, p, "hello"); !errors.Is(err, context.DeadlineExceeded) && !errors.Is(err, os.ErrDeadlineExceeded) {
		t.Fatalf("write() = %v, want a deadline error", err)
	}
	if p.dead.Load() || !p.alive() {
		t.Fatal("a caller deadline with nothing written must not stop the process")
	}
}

// TestWriteCallerDeadlineMidWriteStops: once bytes may have reached the pipe, even the caller's deadline cannot save
// the process: the stream may hold half a line.
func TestWriteCallerDeadlineMidWriteStops(t *testing.T) {
	p, _ := testProcess(t)
	m := NewManager(t.TempDir(), t.TempDir(), "")
	ctx, cancel := context.WithTimeout(context.Background(), 100*time.Millisecond)
	defer cancel()
	err := m.write(ctx, p, strings.Repeat("x", 1<<20)) // more than a 64 KiB pipe buffer
	if err == nil || !strings.Contains(err.Error(), "stalled") {
		t.Fatalf("write() error = %v, want a stall error", err)
	}
	if p.alive() {
		t.Fatal("a half-written line must stop the process")
	}
}

// TestWriteCancelStopsStalledStdin: a canceled caller context stops a write already blocked on a full pipe (not
// only one that has not started), keeps the process (nothing was written) and clears the deadline for the next one.
func TestWriteCancelStopsStalledStdin(t *testing.T) {
	old := stdinWriteTimeout
	stdinWriteTimeout = 10 * time.Second
	t.Cleanup(func() { stdinWriteTimeout = old })

	p, pr := testProcess(t)
	m := NewManager(t.TempDir(), t.TempDir(), "")
	fillPipe(t, p)
	ctx, cancel := context.WithCancel(context.Background())
	done := make(chan error, 1)
	go func() { done <- m.write(ctx, p, strings.Repeat("x", 1<<20)) }()
	time.Sleep(50 * time.Millisecond) // let it block on the full pipe
	cancel()
	select {
	case err := <-done:
		if !errors.Is(err, context.Canceled) {
			t.Fatalf("write() after cancel = %v, want context.Canceled", err)
		}
	case <-time.After(2 * time.Second):
		t.Fatal("write() did not stop after the context was canceled")
	}
	if p.dead.Load() || !p.alive() {
		t.Fatal("a canceled write with nothing written must not stop the process")
	}
	// the deadline is cleared: once the pipe drains, the next write goes through
	go func() { _, _ = io.Copy(io.Discard, pr) }()
	if err := m.write(context.Background(), p, "next"); err != nil {
		t.Fatalf("write() after a canceled one = %v, want it to work", err)
	}
}

// lateCancel is a context the test drives: Done never fires, so lockWrite's lock case always wins, and Err reports
// Canceled only once the test arms it. That makes "the lock was won after the caller gave up" deterministic: the
// check before the lock sees nil, the check after it sees Canceled.
type lateCancel struct {
	first chan struct{} // closed when the pre-lock check ran
	armed chan struct{} // closed by the test to report Canceled
}

func newLateCancel() *lateCancel {
	return &lateCancel{first: make(chan struct{}), armed: make(chan struct{})}
}

func (c *lateCancel) Deadline() (time.Time, bool) { return time.Time{}, false }
func (c *lateCancel) Done() <-chan struct{}       { return nil }
func (c *lateCancel) Value(any) any               { return nil }
func (c *lateCancel) Err() error {
	select {
	case <-c.first:
		select {
		case <-c.armed:
			return context.Canceled
		default:
			return nil
		}
	default:
		close(c.first)
		return nil
	}
}

// TestWriteQueuedAfterCancelWritesNothing: a write whose caller gave up while it waited for the lock must not be
// sent once the lock frees, even though the lock case wins the race.
func TestWriteQueuedAfterCancelWritesNothing(t *testing.T) {
	p, pr := testProcess(t)
	m := NewManager(t.TempDir(), t.TempDir(), "")
	p.writeMu.Lock()
	ctx := newLateCancel()
	done := make(chan error, 1)
	go func() { done <- m.write(ctx, p, "hello") }()
	<-ctx.first // the pre-lock check passed: the write is (or will be) queued on the lock
	close(ctx.armed)
	p.writeMu.Unlock()
	select {
	case err := <-done:
		if !errors.Is(err, context.Canceled) {
			t.Fatalf("write() = %v, want context.Canceled", err)
		}
	case <-time.After(2 * time.Second):
		t.Fatal("write() did not return")
	}
	_ = pr.SetReadDeadline(time.Now().Add(50 * time.Millisecond))
	buf := make([]byte, 64)
	if n, _ := pr.Read(buf); n > 0 {
		t.Fatalf("a canceled write delivered %q", buf[:n])
	}
}

// TestWriteQueuedPastDeadline: a write queued behind a blocked one gives up at its own deadline instead of waiting
// for the first writer to finish.
func TestWriteQueuedPastDeadline(t *testing.T) {
	old := stdinWriteTimeout
	stdinWriteTimeout = 10 * time.Second
	t.Cleanup(func() { stdinWriteTimeout = old })

	p, pr := testProcess(t)
	m := NewManager(t.TempDir(), t.TempDir(), "")
	fillPipe(t, p)
	done := make(chan struct{})
	go func() {
		defer close(done)
		_ = m.write(context.Background(), p, "first")
	}()
	// wait until the first writer holds the write lock (blocked on the full pipe)
	for i := 0; ; i++ {
		if !p.writeMu.TryLock() {
			break
		}
		p.writeMu.Unlock()
		if i == 1000 {
			t.Fatal("the first writer never took the write lock")
		}
		time.Sleep(time.Millisecond)
	}
	ctx, cancel := context.WithTimeout(context.Background(), 100*time.Millisecond)
	defer cancel()
	start := time.Now()
	err := m.write(ctx, p, "second")
	elapsed := time.Since(start)
	if !errors.Is(err, context.DeadlineExceeded) {
		t.Fatalf("queued write() = %v, want context.DeadlineExceeded", err)
	}
	if elapsed > 2*time.Second {
		t.Fatalf("queued write took %s, want it bounded by its own deadline", elapsed)
	}
	_ = pr.Close() // unblock the first writer
	select {
	case <-done:
	case <-time.After(5 * time.Second):
		t.Fatal("the first writer did not return")
	}
}
