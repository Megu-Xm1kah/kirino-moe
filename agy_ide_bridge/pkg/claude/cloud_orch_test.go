package claude

import (
	"context"
	"encoding/json"
	"os"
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

func TestOrchCloudStatusWaiting(t *testing.T) {
	m := newCloudTestManager(t)
	orch := NewOrchCloud(m)
	s := m.Session(cloudTestSessionID)

	s.mu.Lock()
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

func TestCloudPromptFrame(t *testing.T) {
	line, err := cloudPromptFrame("uuid-1", "hello")
	if err != nil {
		t.Fatal(err)
	}
	var f struct {
		UUID    string `json:"uuid"`
		Type    string `json:"type"`
		Message struct {
			Role    string `json:"role"`
			Content []struct {
				Type string `json:"type"`
				Text string `json:"text"`
			} `json:"content"`
		} `json:"message"`
	}
	if err := json.Unmarshal(line, &f); err != nil {
		t.Fatal(err)
	}
	if f.UUID != "uuid-1" || f.Type != "user" || f.Message.Role != "user" ||
		len(f.Message.Content) != 1 || f.Message.Content[0].Type != "text" || f.Message.Content[0].Text != "hello" {
		t.Fatalf("frame = %s", line)
	}
}

func TestOrchCloudNewCreatesAnIdleSession(t *testing.T) {
	m := newCloudTestManager(t)
	res, err := NewOrchCloud(m).New(context.Background(), cloudmcp.NewParams{Workspace: "/work/x", Model: "claude-x", Effort: "low"})
	if err != nil {
		t.Fatal(err)
	}
	if !sessionIDRe.MatchString(res.ID) || res.Agent != "claude" || res.Directory != "/work/x" {
		t.Fatalf("New() = %+v", res)
	}
	s := m.Existing(res.ID)
	if s == nil {
		t.Fatal("New() must register the session")
	}
	s.mu.Lock()
	defer s.mu.Unlock()
	if s.opts.Cwd != "/work/x" || s.opts.Model != "claude-x" || s.opts.Effort != "low" {
		t.Fatalf("spawn options = %+v", s.opts)
	}
}

func TestOrchCloudModelConfiguresTheSession(t *testing.T) {
	m := newCloudTestManager(t)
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
	if err := orch.Stop(context.Background(), "no-such-chat"); err == nil || !strings.Contains(err.Error(), "not running") {
		t.Fatalf("Stop(unknown) = %v, want a not-running error", err)
	}
	m.Session(cloudTestSessionID)
	if err := orch.Stop(context.Background(), cloudTestSessionID); err == nil || !strings.Contains(err.Error(), "not running") {
		t.Fatalf("Stop(idle) = %v, want a not-running error", err)
	}
}
