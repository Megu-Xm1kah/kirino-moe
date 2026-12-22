package dsh

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"os"
	"path/filepath"
	"reflect"
	"strings"
	"testing"
	"time"

	"gemini-server/pkg/cloudmcp"
)

func TestCloudSession(t *testing.T) {
	tests := []struct {
		name string
		in   SessionInfo
		want cloudmcp.Session
	}{
		{
			name: "full",
			in:   SessionInfo{ID: "session-1", Title: "Fix the build", Cwd: "/data/workspace", Provider: "deepseek", Model: "deepseek-chat", UpdatedAt: 42},
			want: cloudmcp.Session{ID: "session-1", Agent: "dsh", Title: "Fix the build", Directory: "/data/workspace", Model: "deepseek/deepseek-chat", UpdatedAt: 42},
		},
		{
			name: "no model",
			in:   SessionInfo{ID: "session-2"},
			want: cloudmcp.Session{ID: "session-2", Agent: "dsh"},
		},
		{
			name: "subagent chat carries its parent",
			in:   SessionInfo{ID: "session-child", ParentSession: "session-parent", UpdatedAt: 43},
			want: cloudmcp.Session{ID: "session-child", Agent: "dsh", Parent: "session-parent", UpdatedAt: 43},
		},
		{
			name: "blank or self parent is none",
			in:   SessionInfo{ID: "session-self", ParentSession: " session-self "},
			want: cloudmcp.Session{ID: "session-self", Agent: "dsh"},
		},
		{
			name: "provider without a model",
			in:   SessionInfo{ID: "session-3", Provider: "deepseek"},
			want: cloudmcp.Session{ID: "session-3", Agent: "dsh"},
		},
	}
	for _, tt := range tests {
		t.Run(tt.name, func(t *testing.T) {
			if got := cloudSession(tt.in); !reflect.DeepEqual(got, tt.want) {
				t.Fatalf("cloudSession(%+v) = %+v, want %+v", tt.in, got, tt.want)
			}
		})
	}
}

func TestCloudStatus(t *testing.T) {
	tests := []struct {
		name      string
		setup     func(t *testing.T, c *Cloud) string
		wantState string
		wantErr   string
	}{
		{
			name: "list error is returned",
			setup: func(t *testing.T, c *Cloud) string {
				t.Setenv("DSH_HOME", "[") // an unclosed class: filepath.Glob fails
				return "session-any"
			},
			wantErr: filepath.ErrBadPattern.Error(),
		},
		{
			name:    "unknown id",
			setup:   func(t *testing.T, c *Cloud) string { return "session-unknown" },
			wantErr: `dsh: chat "session-unknown" not found`,
		},
		{
			name: "known on disk",
			setup: func(t *testing.T, c *Cloud) string {
				const id = "session-known"
				writeLog(t, filepath.Join(chatDir(c.m.HomeDir, id), "session.v4.jsonl.zstd"), chatLog(id, ""), false)
				return id
			},
			wantState: "idle",
		},
		{
			name: "known but not yet persisted",
			setup: func(t *testing.T, c *Cloud) string {
				s, err := c.New(context.Background(), cloudmcp.NewParams{})
				if err != nil {
					t.Fatal(err)
				}
				return s.ID
			},
			wantState: "idle",
		},
	}
	for _, tt := range tests {
		t.Run(tt.name, func(t *testing.T) {
			c := NewCloud(NewManager(t.TempDir(), "", ""))
			id := tt.setup(t, c)
			st, err := c.Status(context.Background(), id)
			if tt.wantErr != "" {
				if err == nil || !strings.Contains(err.Error(), tt.wantErr) {
					t.Fatalf("Status(%q) error = %v, want %q", id, err, tt.wantErr)
				}
				return
			}
			if err != nil {
				t.Fatalf("Status(%q): %v", id, err)
			}
			if st.ID != id || st.Agent != "dsh" || st.State != tt.wantState {
				t.Fatalf("Status(%q) = %+v, want state %q", id, st, tt.wantState)
			}
		})
	}
}

// TestCloudStatusClearsCreated: once dsh lists a chat New made, it is no longer treated as new.
func TestCloudStatusClearsCreated(t *testing.T) {
	home := t.TempDir()
	c := NewCloud(NewManager(home, "", ""))
	s, err := c.New(context.Background(), cloudmcp.NewParams{})
	if err != nil {
		t.Fatal(err)
	}
	log := filepath.Join(chatDir(home, s.ID), "session.v4.jsonl.zstd")
	writeLog(t, log, chatLog(s.ID, ""), false)
	if _, err := c.Status(context.Background(), s.ID); err != nil {
		t.Fatalf("listed chat: %v", err)
	}
	if err := os.Remove(log); err != nil {
		t.Fatal(err)
	}
	if _, err := c.Status(context.Background(), s.ID); err == nil {
		t.Fatal("a chat dsh no longer lists is still treated as new")
	}
}

// TestCloudCreatedCap: the pending set keeps at most maxCreatedIDs ids, evicting the oldest.
func TestCloudCreatedCap(t *testing.T) {
	var s idSet
	for i := 0; i < maxCreatedIDs; i++ {
		s.add(fmt.Sprintf("session-%d", i))
	}
	if len(s.ids) != maxCreatedIDs || len(s.order) != maxCreatedIDs {
		t.Fatalf("after %d adds: %d ids, order %d; want %d", maxCreatedIDs, len(s.ids), len(s.order), maxCreatedIDs)
	}
	if !s.has("session-0") {
		t.Fatal("session-0 missing before the cap is exceeded")
	}
	s.add("session-over")
	if s.has("session-0") {
		t.Fatal("the oldest id was not evicted")
	}
	if !s.has("session-1") || !s.has("session-over") {
		t.Fatal("eviction removed more than the oldest id")
	}
	if len(s.ids) != maxCreatedIDs || len(s.order) != maxCreatedIDs {
		t.Fatalf("over the cap: %d ids, order %d; want %d", len(s.ids), len(s.order), maxCreatedIDs)
	}
	// Re-adding an id neither grows the set nor evicts anything.
	s.add("session-over")
	if len(s.ids) != maxCreatedIDs || len(s.order) != maxCreatedIDs {
		t.Fatalf("duplicate add: %d ids, order %d; want %d", len(s.ids), len(s.order), maxCreatedIDs)
	}
	// Removing an id keeps the order in step, so the next adds evict the real oldest.
	s.remove("session-1")
	s.add("session-next")
	s.add("session-next2")
	if s.has("session-2") {
		t.Fatal("session-2 was not evicted as the oldest")
	}
	if len(s.ids) != maxCreatedIDs || len(s.order) != maxCreatedIDs {
		t.Fatalf("after remove and add: %d ids, order %d; want %d", len(s.ids), len(s.order), maxCreatedIDs)
	}
}

func TestCloudMessages(t *testing.T) {
	const (
		user         = `{"type":"user/message","seq":1,"time":1000,"data":{"id":"u1","source":{"kind":"user"},"content":[{"type":"text","text":"hello"},{"type":"text","text":"world"}]}}`
		userNoSource = `{"type":"user/message","seq":2,"time":2000,"data":{"id":"u2","content":[{"type":"text","text":"from an older dsh"}]}}`
		notice       = `{"type":"user/message","seq":3,"time":3000,"data":{"source":{"kind":"plan-mode"},"content":[{"type":"text","text":"plan mode on"}]}}`
		contextKind  = `{"type":"user/message","seq":4,"time":4000,"data":{"source":{"kind":"runtime-context"},"content":[{"type":"text","text":"cwd: /"}]}}`
		assistant    = `{"type":"assistant/message","seq":5,"time":5000,"data":{"message":{"content":[{"type":"reasoning","text":"thinking"},{"type":"text","text":"the answer"},{"type":"tool-call","id":"c1","name":"bash"}]}}}`
		toolOnly     = `{"type":"assistant/message","seq":6,"time":6000,"data":{"message":{"content":[{"type":"tool-call","id":"c2","name":"read"}]}}}`
		turnStart    = `{"type":"turn/start","seq":7,"time":7000,"data":{"turn":1}}`
		broken       = `{"type":`
	)
	tests := []struct {
		name     string
		events   []string
		maxChars int
		want     []cloudmcp.Message
	}{
		{
			name:   "user and assistant",
			events: []string{user, assistant},
			want: []cloudmcp.Message{
				{Role: "user", Text: "hello\nworld", Time: 1000},
				{Role: "assistant", Text: "the answer", Time: 5000},
			},
		},
		{
			name:   "a message without a source is the user's",
			events: []string{userNoSource},
			want:   []cloudmcp.Message{{Role: "user", Text: "from an older dsh", Time: 2000}},
		},
		{
			name:   "notices, context and non-messages are skipped",
			events: []string{notice, contextKind, turnStart, toolOnly, broken},
			want:   nil,
		},
		{
			name:     "each text is cut to maxChars",
			events:   []string{user, assistant},
			maxChars: 4,
			want: []cloudmcp.Message{
				{Role: "user", Text: "hel…", Time: 1000},
				{Role: "assistant", Text: "the…", Time: 5000},
			},
		},
	}
	for _, tt := range tests {
		t.Run(tt.name, func(t *testing.T) {
			events := make([]json.RawMessage, len(tt.events))
			for i, e := range tt.events {
				events[i] = json.RawMessage(e)
			}
			if got := cloudMessages(events, tt.maxChars); !reflect.DeepEqual(got, tt.want) {
				t.Fatalf("cloudMessages() = %+v, want %+v", got, tt.want)
			}
		})
	}
}

func TestCloudState(t *testing.T) {
	tests := []struct{ in, want string }{
		{"running", "running"},
		{"idle", "idle"},
		{"waiting", "waiting"},
		{"error", "error"},
		{"failed", "error"},
		{" Running ", "running"},
		{"", "idle"},
		{"something new", "idle"},
	}
	for _, tt := range tests {
		if got := cloudState(tt.in); got != tt.want {
			t.Errorf("cloudState(%q) = %q, want %q", tt.in, got, tt.want)
		}
	}
}

func TestCloudWaiting(t *testing.T) {
	tests := []struct {
		name     string
		method   string
		params   string
		wantOn   string
		wantOpts []string
	}{
		{
			name:     "approval",
			method:   "approval/request",
			params:   `{"toolName":"bash","reason":"runs a command","input":{}}`,
			wantOn:   "bash: runs a command",
			wantOpts: []string{"approve", "deny"},
		},
		{
			name:     "approval without a tool",
			method:   "approval/request",
			params:   `{"reason":"needs it"}`,
			wantOn:   "needs it",
			wantOpts: []string{"approve", "deny"},
		},
		{
			name:     "approval without anything",
			method:   "approval/request",
			params:   `{}`,
			wantOn:   "approval/request",
			wantOpts: []string{"approve", "deny"},
		},
		{
			name:     "question",
			method:   "user-question/ask",
			params:   `{"questions":[{"id":"q1","header":"Pick","question":"Which one?","options":[{"label":"A"},{"label":"B"}]}]}`,
			wantOn:   "Which one?",
			wantOpts: []string{"A", "B"},
		},
		{
			name:     "plan review",
			method:   "user-question/ask",
			params:   `{"questions":[{"question":"Plan?","detail":"the plan itself","intent":{"kind":"plan-review"},"options":[{"label":"Approve"}]}]}`,
			wantOn:   "the plan itself",
			wantOpts: []string{"Approve"},
		},
		{
			name:   "question without questions",
			method: "user-question/ask",
			params: `{}`,
		},
	}
	for _, tt := range tests {
		t.Run(tt.name, func(t *testing.T) {
			req := &PendingRequest{Method: tt.method, Params: json.RawMessage(tt.params)}
			on, opts := cloudWaiting(req)
			if on != tt.wantOn || !reflect.DeepEqual(opts, tt.wantOpts) {
				t.Fatalf("cloudWaiting() = %q, %v; want %q, %v", on, opts, tt.wantOn, tt.wantOpts)
			}
		})
	}
}

func TestSplitModelID(t *testing.T) {
	tests := []struct {
		in        string
		wantProv  string
		wantModel string
	}{
		{"deepseek/deepseek-chat", "deepseek", "deepseek-chat"},
		{"openrouter/meta/llama", "openrouter", "meta/llama"},
		{"chat", "", "chat"},
		{" deepseek/chat ", "deepseek", "chat"},
	}
	for _, tt := range tests {
		p, m := splitModelID(tt.in)
		if p != tt.wantProv || m != tt.wantModel {
			t.Errorf("splitModelID(%q) = %q, %q; want %q, %q", tt.in, p, m, tt.wantProv, tt.wantModel)
		}
	}
}

func TestNewSessionID(t *testing.T) {
	a, err := newSessionID()
	if err != nil {
		t.Fatal(err)
	}
	if !strings.HasPrefix(a, "session-") || !sessionIDRe.MatchString(a) {
		t.Fatalf("newSessionID() = %q, not a root chat id", a)
	}
	b, err := newSessionID()
	if err != nil {
		t.Fatal(err)
	}
	if a == b {
		t.Fatalf("two ids are the same: %q", a)
	}
}

func TestCutChars(t *testing.T) {
	tests := []struct {
		in   string
		max  int
		want string
	}{
		{"hello", 0, "hello"},
		{"hello", 10, "hello"},
		{"hello", 4, "hel…"},
		{"hello", 1, "…"},
		{"héllo", 3, "hé…"}, // runes, not bytes
	}
	for _, tt := range tests {
		if got := cutChars(tt.in, tt.max); got != tt.want {
			t.Errorf("cutChars(%q, %d) = %q, want %q", tt.in, tt.max, got, tt.want)
		}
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
