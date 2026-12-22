package claude

import (
	"bufio"
	"context"
	"encoding/json"
	"os"
	"os/exec"
	"path/filepath"
	"strings"
	"testing"

	"gemini-server/pkg/cloudmcp"
)

// newCloudTestManager is a manager over a temp home, without the reaper loops
// (the same shape the transcript tests use).
func newCloudTestManager(t *testing.T) *Manager {
	t.Helper()
	return &Manager{HomeDir: t.TempDir(), DefaultCwd: t.TempDir(), sessions: map[string]*Session{}}
}

// writeCloudTranscript writes one chat transcript where FindTranscript looks.
func writeCloudTranscript(t *testing.T, m *Manager, id string, lines ...string) string {
	t.Helper()
	dir := filepath.Join(m.ProjectsDir(), "-tmp-project")
	if err := os.MkdirAll(dir, 0o755); err != nil {
		t.Fatal(err)
	}
	path := filepath.Join(dir, id+".jsonl")
	if err := os.WriteFile(path, []byte(strings.Join(lines, "\n")+"\n"), 0o600); err != nil {
		t.Fatal(err)
	}
	return path
}

// newFakeLiveSession registers a session that looks live: a non-nil process and a pipe
// as stdin, so what the adapter writes can be read back without spawning anything.
func newFakeLiveSession(t *testing.T, m *Manager, id string) (*Session, *os.File) {
	t.Helper()
	r, w, err := os.Pipe()
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { _ = r.Close(); _ = w.Close() })
	s := &Session{ID: id, mgr: m, stdin: w, cmd: &exec.Cmd{}, subs: map[*subscriber]struct{}{}}
	m.sessions[id] = s
	return s, r
}

// readFrame reads one NDJSON line written to the fake session's stdin.
func readFrame(t *testing.T, r *os.File) map[string]interface{} {
	t.Helper()
	line, err := bufio.NewReader(r).ReadString('\n')
	if err != nil {
		t.Fatal(err)
	}
	var frame map[string]interface{}
	if err := json.Unmarshal([]byte(line), &frame); err != nil {
		t.Fatalf("frame is not JSON: %s", line)
	}
	return frame
}

const cloudTestSessionID = "11111111-2222-3333-4444-555555555555"

func TestOrchCloudListMapsTranscripts(t *testing.T) {
	m := newCloudTestManager(t)
	writeCloudTranscript(t, m, cloudTestSessionID,
		`{"type":"user","uuid":"u1","cwd":"/work/x","timestamp":"2026-01-02T10:00:00Z","message":{"role":"user","content":"fix the tests"}}`,
	)
	list, err := NewOrchCloud(m).List(context.Background())
	if err != nil {
		t.Fatal(err)
	}
	if len(list) != 1 {
		t.Fatalf("List() = %+v, want one chat", list)
	}
	s := list[0]
	if s.ID != cloudTestSessionID || s.Agent != "claude" || s.Title != "fix the tests" || s.Directory != "/work/x" || s.UpdatedAt == 0 {
		t.Fatalf("List() entry = %+v", s)
	}
}

// TestCloudSessionOfParent: a subagent summary keeps its parent chat; a top-level
// one stays parentless, and a blank or self parent is none.
func TestCloudSessionOfParent(t *testing.T) {
	child := cloudSessionOf(SessionSummary{ID: "agent-abc", ParentID: cloudTestSessionID, Title: "sub"}, "")
	if child.Parent != cloudTestSessionID {
		t.Fatalf("child parent = %q, want %q", child.Parent, cloudTestSessionID)
	}
	top := cloudSessionOf(SessionSummary{ID: cloudTestSessionID}, "")
	if top.Parent != "" {
		t.Fatalf("top-level parent = %q, want none", top.Parent)
	}
	for _, sum := range []SessionSummary{
		{ID: "agent-blank", ParentID: "  "},
		{ID: "agent-self", ParentID: " agent-self "},
	} {
		if got := cloudSessionOf(sum, ""); got.Parent != "" {
			t.Errorf("%s parent = %q, want none", sum.ID, got.Parent)
		}
	}
}

func TestOrchCloudMessagesTextOnlyOldestFirst(t *testing.T) {
	m := newCloudTestManager(t)
	writeCloudTranscript(t, m, cloudTestSessionID,
		`{"type":"user","uuid":"u1","message":{"role":"user","content":"first prompt"}}`,
		`{"type":"assistant","uuid":"a1","parentUuid":"u1","message":{"role":"assistant","content":[{"type":"tool_use","name":"Bash"}]}}`,
		`{"type":"user","uuid":"r1","parentUuid":"a1","message":{"role":"user","content":[{"type":"tool_result","tool_use_id":"t1","content":"ok"}]}}`,
		`{"type":"assistant","uuid":"a2","parentUuid":"r1","message":{"role":"assistant","content":[{"type":"text","text":"the answer"}]}}`,
		`{"type":"user","uuid":"u2","parentUuid":"a2","isMeta":true,"message":{"role":"user","content":"hidden"}}`,
	)
	ctx := context.Background()
	orch := NewOrchCloud(m)
	msgs, err := orch.Messages(ctx, cloudTestSessionID, 0, 0)
	if err != nil {
		t.Fatal(err)
	}
	if len(msgs) != 2 || msgs[0].Role != "user" || msgs[0].Text != "first prompt" ||
		msgs[1].Role != "assistant" || msgs[1].Text != "the answer" {
		t.Fatalf("Messages() = %+v, want the prompt and the answer", msgs)
	}
	cut, err := orch.Messages(ctx, cloudTestSessionID, 0, 5)
	if err != nil {
		t.Fatal(err)
	}
	if len(cut) != 2 || cut[0].Text != "first" || cut[1].Text != "the a" {
		t.Fatalf("Messages(maxChars=5) = %+v, want rune cuts", cut)
	}
	one, err := orch.Messages(ctx, cloudTestSessionID, 1, 0)
	if err != nil {
		t.Fatal(err)
	}
	if len(one) != 1 || one[0].Text != "the answer" {
		t.Fatalf("Messages(limit=1) = %+v, want only the newest", one)
	}
}

func TestOrchCloudMessagesCutsByRune(t *testing.T) {
	m := newCloudTestManager(t)
	writeCloudTranscript(t, m, cloudTestSessionID,
		`{"type":"assistant","uuid":"a1","message":{"role":"assistant","content":[{"type":"text","text":"héllo🦄"}]}}`,
	)
	msgs, err := NewOrchCloud(m).Messages(context.Background(), cloudTestSessionID, 0, 3)
	if err != nil {
		t.Fatal(err)
	}
	if len(msgs) != 1 || msgs[0].Text != "hél" {
		t.Fatalf("Messages(maxChars=3) = %+v, want three runes, not three bytes", msgs)
	}
}

func TestOrchCloudStatusWaiting(t *testing.T) {
	m := newCloudTestManager(t)
	orch := NewOrchCloud(m)
	s := m.Session(cloudTestSessionID)

	s.mu.Lock()
	s.pendingTurns = 1 // the approval must win over a running turn
	s.attnLineLocked("control_request", "", []byte(`{"type":"control_request","request_id":"r1","request":{"subtype":"can_use_tool","tool_name":"Bash","input":{"command":"go test ./..."},"tool_use_id":"t1"}}`))
	s.mu.Unlock()
	st, err := orch.Status(context.Background(), cloudTestSessionID)
	if err != nil {
		t.Fatal(err)
	}
	if st.State != "waiting" || st.WaitingOn != "go test ./..." || len(st.Options) != 2 {
		t.Fatalf("Status() = %+v, want waiting on the Bash command", st)
	}

	s.mu.Lock()
	s.attn.pending = nil
	s.attnLineLocked("control_request", "", []byte(`{"type":"control_request","request_id":"q1","request":{"subtype":"can_use_tool","tool_name":"AskUserQuestion","input":{"questions":[{"question":"Which database?","multiSelect":false,"options":[{"label":"SQLite"},{"label":"Postgres"}]}]},"tool_use_id":"t2"}}`))
	s.mu.Unlock()
	st, err = orch.Status(context.Background(), cloudTestSessionID)
	if err != nil {
		t.Fatal(err)
	}
	if st.State != "waiting" || st.WaitingOn != "Which database?" || strings.Join(st.Options, ",") != "SQLite,Postgres" {
		t.Fatalf("Status() = %+v, want the question and its options", st)
	}
}

func TestOrchCloudStatusStates(t *testing.T) {
	m := newCloudTestManager(t)
	orch := NewOrchCloud(m)
	ctx := context.Background()
	if _, err := orch.Status(ctx, "no-such-chat"); err == nil {
		t.Fatal("Status(unknown) must fail")
	}
	s := m.Session(cloudTestSessionID)
	if st, err := orch.Status(ctx, cloudTestSessionID); err != nil || st.State != "idle" {
		t.Fatalf("Status(idle) = %+v, %v", st, err)
	}
	s.mu.Lock()
	s.pendingTurns = 1
	s.mu.Unlock()
	if st, err := orch.Status(ctx, cloudTestSessionID); err != nil || st.State != "running" {
		t.Fatalf("Status(running) = %+v, %v", st, err)
	}
	s.mu.Lock()
	s.pendingTurns = 0
	s.attn.failed = true
	s.mu.Unlock()
	if st, err := orch.Status(ctx, cloudTestSessionID); err != nil || st.State != "error" {
		t.Fatalf("Status(error) = %+v, %v", st, err)
	}
}

// A failed turn whose process then exits must stay "error": attn is wiped at the
// exit, exitErr is what Status reads afterwards.
func TestOrchCloudStatusReportsAFailedExit(t *testing.T) {
	m := newCloudTestManager(t)
	s := m.Session(cloudTestSessionID)
	s.mu.Lock()
	s.exitErr = "claude exited with code 1"
	s.mu.Unlock()
	st, err := NewOrchCloud(m).Status(context.Background(), cloudTestSessionID)
	if err != nil {
		t.Fatal(err)
	}
	if st.State != "error" {
		t.Fatalf("Status() = %+v, want error from the failed exit", st)
	}
}

func TestExitError(t *testing.T) {
	cases := []struct {
		quiet   bool
		code    int
		errText string
		want    string
	}{
		{true, 130, "signal: interrupt", ""}, // stopped on purpose (restart)
		{false, 0, "", ""},                   // clean exit
		{false, 1, "boom", "boom"},           // the CLI's own stderr
		{false, 2, "", "claude exited with code 2"},
	}
	for _, c := range cases {
		if got := exitError(c.quiet, c.code, c.errText); got != c.want {
			t.Fatalf("exitError(%v, %d, %q) = %q, want %q", c.quiet, c.code, c.errText, got, c.want)
		}
	}
}

func TestOrchCloudPromptWritesAUserFrame(t *testing.T) {
	m := newCloudTestManager(t)
	_, r := newFakeLiveSession(t, m, cloudTestSessionID)
	if err := NewOrchCloud(m).Prompt(context.Background(), cloudTestSessionID, "hello"); err != nil {
		t.Fatal(err)
	}
	f := readFrame(t, r)
	if f["type"] != "user" || f["session_id"] != cloudTestSessionID {
		t.Fatalf("frame = %v, want a user message of the chat", f)
	}
	if _, carried := f["parent_tool_use_id"]; !carried || f["parent_tool_use_id"] != nil {
		t.Fatalf("frame must carry parent_tool_use_id null like the app: %v", f)
	}
	if uuid, _ := f["uuid"].(string); !sessionIDRe.MatchString(uuid) {
		t.Fatalf("uuid = %q, want a v4 UUID", uuid)
	}
	msg, _ := f["message"].(map[string]interface{})
	if msg["role"] != "user" {
		t.Fatalf("message = %v", msg)
	}
	content, _ := msg["content"].([]interface{})
	if len(content) != 1 {
		t.Fatalf("content = %v", content)
	}
	block, _ := content[0].(map[string]interface{})
	if block["type"] != "text" || block["text"] != "hello" {
		t.Fatalf("block = %v", block)
	}
}

func TestOrchCloudStopWritesAnInterrupt(t *testing.T) {
	m := newCloudTestManager(t)
	s, r := newFakeLiveSession(t, m, cloudTestSessionID)
	s.mu.Lock()
	s.pendingTurns = 1
	s.mu.Unlock()
	if err := NewOrchCloud(m).Stop(context.Background(), cloudTestSessionID); err != nil {
		t.Fatal(err)
	}
	f := readFrame(t, r)
	if f["type"] != "control_request" {
		t.Fatalf("frame = %v, want a control request", f)
	}
	if id, _ := f["request_id"].(string); !sessionIDRe.MatchString(id) {
		t.Fatalf("request_id = %q, want a v4 UUID", id)
	}
	req, _ := f["request"].(map[string]interface{})
	if req["subtype"] != "interrupt" {
		t.Fatalf("request = %v, want the interrupt subtype", req)
	}
}

func TestOrchCloudUnknownChat(t *testing.T) {
	m := newCloudTestManager(t)
	orch := NewOrchCloud(m)
	ctx := context.Background()
	if err := orch.Prompt(ctx, "no-such-chat", "hi"); err == nil || !strings.HasPrefix(err.Error(), "not_found: ") {
		t.Fatalf("Prompt(unknown) = %v, want not_found", err)
	}
	if _, err := orch.Model(ctx, "no-such-chat", "claude-x", ""); err == nil || !strings.HasPrefix(err.Error(), "not_found: ") {
		t.Fatalf("Model(unknown) = %v, want not_found", err)
	}
	if m.Existing("no-such-chat") != nil {
		t.Fatal("Prompt/Model must not fabricate a session")
	}
}

// A chat that exists only as a transcript is the legit resume path: Model must
// accept it (and not spawn anything).
func TestOrchCloudModelOnATranscriptOnlyChat(t *testing.T) {
	m := newCloudTestManager(t)
	writeCloudTranscript(t, m, cloudTestSessionID,
		`{"type":"user","uuid":"u1","message":{"role":"user","content":"hi"}}`,
	)
	res, err := NewOrchCloud(m).Model(context.Background(), cloudTestSessionID, "claude-x", "high")
	if err != nil {
		t.Fatalf("Model on a transcript-only chat: %v", err)
	}
	if res.Model != "claude-x" || res.Effort != "high" {
		t.Fatalf("Model() = %+v", res)
	}
}

func TestOrchCloudNewCreatesAnIdleSession(t *testing.T) {
	m := newCloudTestManager(t)
	orch := NewOrchCloud(m)
	ctx := context.Background()
	res, err := orch.New(ctx, cloudmcp.NewParams{Workspace: "/work/x", Model: "claude-x", Effort: "low"})
	if err != nil {
		t.Fatal(err)
	}
	if !sessionIDRe.MatchString(res.ID) || res.Agent != "claude" || res.Directory != "/work/x" || res.Model != "claude-x" {
		t.Fatalf("New() = %+v", res)
	}
	s := m.Existing(res.ID)
	if s == nil {
		t.Fatal("New() must register the session")
	}
	s.mu.Lock()
	if s.opts.Cwd != "/work/x" || s.opts.Model != "claude-x" || s.opts.Effort != "low" {
		t.Fatalf("spawn options = %+v", s.opts)
	}
	s.mu.Unlock()
	// Configure's normalization is echoed, not the raw request.
	def, err := orch.New(ctx, cloudmcp.NewParams{Model: "default", Effort: "default"})
	if err != nil {
		t.Fatal(err)
	}
	if def.Model != "" {
		t.Fatalf("New(default) model = %q, want it cleared", def.Model)
	}
}

func TestOrchCloudModelConfiguresTheSession(t *testing.T) {
	m := newCloudTestManager(t)
	m.Session("chat-1") // a chat the bridge already knows (New made it, or it is running)
	res, err := NewOrchCloud(m).Model(context.Background(), "chat-1", "claude-sonnet-4-5", "high")
	if err != nil {
		t.Fatal(err)
	}
	if res.ID != "chat-1" || res.Model != "claude-sonnet-4-5" || res.Effort != "high" {
		t.Fatalf("Model() = %+v", res)
	}
	s := m.Existing("chat-1")
	s.mu.Lock()
	defer s.mu.Unlock()
	if s.opts.Model != "claude-sonnet-4-5" || s.opts.Effort != "high" {
		t.Fatalf("spawn options = %+v", s.opts)
	}
}

func TestOrchCloudStopWithoutAProcess(t *testing.T) {
	m := newCloudTestManager(t)
	orch := NewOrchCloud(m)
	if err := orch.Stop(context.Background(), "no-such-chat"); err == nil || !strings.HasPrefix(err.Error(), "not_found: ") {
		t.Fatalf("Stop(unknown) = %v, want not_found", err)
	}
	m.Session(cloudTestSessionID)
	if err := orch.Stop(context.Background(), cloudTestSessionID); err == nil || !strings.Contains(err.Error(), "not running") {
		t.Fatalf("Stop(idle) = %v, want a not-running error", err)
	}
}

func TestOrchCloudStopRefusesAnIdleProcess(t *testing.T) {
	m := newCloudTestManager(t)
	newFakeLiveSession(t, m, cloudTestSessionID)
	if err := NewOrchCloud(m).Stop(context.Background(), cloudTestSessionID); err == nil || !strings.Contains(err.Error(), "no turn is running") {
		t.Fatalf("Stop(idle process) = %v, want a no-turn error", err)
	}
}
