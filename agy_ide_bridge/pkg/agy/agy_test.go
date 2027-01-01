package agy

import (
	"context"
	"encoding/json"
	"errors"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"strings"
	"testing"
	"time"

	"gemini-server/pkg/cloudmcp"
)

// newTestManager starts the fake ACP server (this test binary re-run with
// Manager.Args) and returns the manager plus the fake's request log path.
func newTestManager(t *testing.T) (*Manager, string) {
	t.Helper()
	t.Setenv("AGY_FAKE_ACP", "1")
	logPath := filepath.Join(t.TempDir(), "fake.log")
	t.Setenv("AGY_FAKE_LOG", logPath)
	m := NewManager(t.TempDir(), t.TempDir(), os.Args[0])
	var errDigest error
	pin, errDigest := fileDigest(os.Args[0])
	t.Setenv("AGY_SHA512", pin)
	if errDigest != nil {
		t.Fatal(errDigest)
	}
	m.Args = []string{"-test.run=TestFakeACP"}
	m.IdleTimeout = 0
	t.Cleanup(m.StopAll)
	return m, logPath
}

// waitStatus polls a session until it reports state, and fails after 5 s.
func waitStatus(t *testing.T, m *Manager, id, state string) cloudmcp.Status {
	t.Helper()
	deadline := time.Now().Add(5 * time.Second)
	var last cloudmcp.Status
	for time.Now().Before(deadline) {
		st, err := m.Status(context.Background(), id)
		if err != nil {
			t.Fatalf("Status(%s): %v", id, err)
		}
		last = st
		if st.State == state {
			return st
		}
		time.Sleep(20 * time.Millisecond)
	}
	t.Fatalf("session %s stayed %q, want %q", id, last.State, state)
	return last
}

func TestListReturnsSessionsNewestFirst(t *testing.T) {
	m, _ := newTestManager(t)
	list, err := m.List(context.Background())
	if err != nil {
		t.Fatal(err)
	}
	if len(list) != 2 {
		t.Fatalf("List() = %d sessions, want 2: %+v", len(list), list)
	}
	if list[0].ID != "s-newer" || list[1].ID != "s-older" {
		t.Fatalf("List() order = [%s %s], want [s-newer s-older]", list[0].ID, list[1].ID)
	}
	if list[0].Agent != "agy" || list[0].UpdatedAt <= list[1].UpdatedAt {
		t.Fatalf("List() entries = %+v, want agent agy and newer first", list)
	}
}

func TestNewPromptStatusMessages(t *testing.T) {
	m, _ := newTestManager(t)
	ctx := context.Background()
	dir := t.TempDir()
	sess, err := m.New(ctx, cloudmcp.NewParams{Workspace: dir})
	if err != nil {
		t.Fatal(err)
	}
	if sess.ID == "" || sess.Agent != "agy" || sess.Directory != dir {
		t.Fatalf("New() = %+v, want an agy session in %s", sess, dir)
	}
	if err := m.Prompt(ctx, sess.ID, "hello"); err != nil {
		t.Fatal(err)
	}
	if st, err := m.Status(ctx, sess.ID); err != nil || st.State != "running" {
		t.Fatalf("Status() right after Prompt = %+v, %v, want running", st, err)
	}
	waitStatus(t, m, sess.ID, "idle")
	msgs, err := m.Messages(ctx, sess.ID, 10, 0)
	if err != nil {
		t.Fatal(err)
	}
	if len(msgs) != 2 || msgs[0].Role != "user" || msgs[0].Text != "hello" || msgs[1].Role != "assistant" || msgs[1].Text != "echo: hello" {
		t.Fatalf("Messages() = %+v, want the user prompt and the merged assistant reply", msgs)
	}
}

func TestPromptRefusedWhileBusy(t *testing.T) {
	m, _ := newTestManager(t)
	ctx := context.Background()
	sess, err := m.New(ctx, cloudmcp.NewParams{})
	if err != nil {
		t.Fatal(err)
	}
	if err := m.Prompt(ctx, sess.ID, "wait for me"); err != nil {
		t.Fatal(err)
	}
	waitStatus(t, m, sess.ID, "running")
	if err := m.Prompt(ctx, sess.ID, "second"); err == nil || !strings.Contains(err.Error(), "already running") {
		t.Fatalf("second Prompt() = %v, want an already-running error", err)
	}
	if err := m.Cancel(ctx, sess.ID); err != nil {
		t.Fatal(err)
	}
	waitStatus(t, m, sess.ID, "idle")
}

func TestCancelStopsTurnNotProcess(t *testing.T) {
	m, _ := newTestManager(t)
	ctx := context.Background()
	sess, err := m.New(ctx, cloudmcp.NewParams{})
	if err != nil {
		t.Fatal(err)
	}
	if err := m.Prompt(ctx, sess.ID, "wait for the cancel"); err != nil {
		t.Fatal(err)
	}
	waitStatus(t, m, sess.ID, "running")
	if err := m.Cancel(ctx, sess.ID); err != nil {
		t.Fatal(err)
	}
	waitStatus(t, m, sess.ID, "idle")
	if !m.Running() {
		t.Fatal("a cancelled turn must not stop agy")
	}
	// the same session is usable again
	if err := m.Prompt(ctx, sess.ID, "again"); err != nil {
		t.Fatal(err)
	}
	waitStatus(t, m, sess.ID, "idle")
}

func TestPermissionWaitingAndReply(t *testing.T) {
	m, _ := newTestManager(t)
	ctx := context.Background()
	sess, err := m.New(ctx, cloudmcp.NewParams{})
	if err != nil {
		t.Fatal(err)
	}
	if err := m.Prompt(ctx, sess.ID, "perm please"); err != nil {
		t.Fatal(err)
	}
	st := waitStatus(t, m, sess.ID, "waiting")
	if st.WaitingOn != "echo hi" {
		t.Fatalf("waiting on %q, want the tool call title", st.WaitingOn)
	}
	if len(st.Options) != 2 || st.Options[0] != "Allow" || st.Options[1] != "Deny" {
		t.Fatalf("options = %v, want [Allow Deny]", st.Options)
	}
	s := m.session(sess.ID)
	s.mu.Lock()
	key := s.permOrder[0]
	s.mu.Unlock()
	if err := m.ReplyPermission(ctx, sess.ID, key, "allow"); err != nil {
		t.Fatal(err)
	}
	if err := m.ReplyPermission(ctx, sess.ID, key, "allow"); err == nil {
		t.Fatal("a second reply to the same permission must fail")
	}
	waitStatus(t, m, sess.ID, "idle")
	msgs, err := m.Messages(ctx, sess.ID, 10, 0)
	if err != nil {
		t.Fatal(err)
	}
	last := msgs[len(msgs)-1]
	if last.Role != "assistant" || !strings.Contains(last.Text, "permission: allow") {
		t.Fatalf("last message = %+v, want the permission answer", last)
	}
}

func TestMessagesLoadsHistory(t *testing.T) {
	m, _ := newTestManager(t)
	ctx := context.Background()
	msgs, err := m.Messages(ctx, "s-older", 10, 0)
	if err != nil {
		t.Fatal(err)
	}
	if len(msgs) != 2 || msgs[0].Role != "user" || msgs[0].Text != "hello from history" ||
		msgs[1].Role != "assistant" || msgs[1].Text != "hi from history" {
		t.Fatalf("Messages() from a load replay = %+v", msgs)
	}
	one, err := m.Messages(ctx, "s-older", 1, 0)
	if err != nil {
		t.Fatal(err)
	}
	if len(one) != 1 || one[0].Text != "hi from history" {
		t.Fatalf("Messages(limit=1) = %+v, want only the newest", one)
	}
	cut, err := m.Messages(ctx, "s-older", 10, 5)
	if err != nil {
		t.Fatal(err)
	}
	if cut[0].Text != "hell…" || cut[1].Text != "hi f…" {
		t.Fatalf("Messages(maxChars=5) = %+v, want 5-rune cuts", cut)
	}
}

func TestModelSwitch(t *testing.T) {
	m, logPath := newTestManager(t)
	ctx := context.Background()
	sess, err := m.New(ctx, cloudmcp.NewParams{})
	if err != nil {
		t.Fatal(err)
	}
	res, err := m.Model(ctx, sess.ID, "fake-model", "high")
	if err != nil {
		t.Fatal(err)
	}
	if res.ID != sess.ID || res.Model != "fake-model" || res.Effort != "high" {
		t.Fatalf("Model() = %+v", res)
	}
	log, err := os.ReadFile(logPath)
	if err != nil {
		t.Fatal(err)
	}
	for _, want := range []string{"session/set_model", `"modelId":"fake-model"`, "session/set_config_option", `"configId":"thought_level"`, `"value":"high"`} {
		if !strings.Contains(string(log), want) {
			t.Errorf("the ACP log does not contain %q:\n%s", want, log)
		}
	}
	if _, err := m.Model(ctx, sess.ID, "", ""); err == nil {
		t.Fatal("Model() without a model or effort must fail")
	}
}

// readLog is the fake ACP server's request log.
func readLog(t *testing.T, path string) string {
	t.Helper()
	b, err := os.ReadFile(path)
	if err != nil {
		t.Fatal(err)
	}
	return string(b)
}

// logCount counts the requests of one ACP method in the fake's log.
func logCount(t *testing.T, path, method string) int {
	t.Helper()
	n := 0
	for _, line := range strings.Split(readLog(t, path), "\n") {
		if strings.HasPrefix(line, method+" ") {
			n++
		}
	}
	return n
}

func TestModelsLoadsTheNewestSession(t *testing.T) {
	m, logPath := newTestManager(t)
	models, current, err := m.Models(context.Background())
	if err != nil {
		t.Fatal(err)
	}
	if len(models) != 1 || models[0].ModelID != "fake-model" || models[0].Name != "Fake Model" || current != "fake-model" {
		t.Fatalf("Models() = %+v %q, want the fake catalog", models, current)
	}
	// the second call answers from the loaded session
	if _, _, err := m.Models(context.Background()); err != nil {
		t.Fatal(err)
	}
	if n := logCount(t, logPath, "session/load"); n != 1 {
		t.Fatalf("loaded %d times, want once:\n%s", n, readLog(t, logPath))
	}
	if n := logCount(t, logPath, "session/new"); n != 0 {
		t.Fatalf("created %d sessions, want none:\n%s", n, readLog(t, logPath))
	}
}

func TestModelsCreatesOneProbeSession(t *testing.T) {
	m, logPath := newTestManager(t)
	t.Setenv("AGY_FAKE_NO_SESSIONS", "1")
	for i := 0; i < 2; i++ {
		models, current, err := m.Models(context.Background())
		if err != nil {
			t.Fatal(err)
		}
		if len(models) != 1 || models[0].ModelID != "fake-model" || current != "fake-model" {
			t.Fatalf("Models() = %+v %q", models, current)
		}
	}
	if n := logCount(t, logPath, "session/new"); n != 1 {
		t.Fatalf("created %d sessions, want one:\n%s", n, readLog(t, logPath))
	}
}

func TestModelsReadsTheModelConfigOption(t *testing.T) {
	m, _ := newTestManager(t)
	t.Setenv("AGY_FAKE_NO_SESSIONS", "1")
	t.Setenv("AGY_FAKE_NO_MODEL_STATE", "1")
	models, current, err := m.Models(context.Background())
	if err != nil {
		t.Fatal(err)
	}
	if len(models) != 1 || models[0].ModelID != "fake-model" || models[0].Name != "Fake Model" || current != "fake-model" {
		t.Fatalf("Models() from config options = %+v %q", models, current)
	}
}

func TestModelsFallsBackToTheCLI(t *testing.T) {
	m, _ := newTestManager(t)
	t.Setenv("AGY_FAKE_NO_SESSIONS", "1")
	t.Setenv("AGY_FAKE_AUTH_ERR", "1")
	old := runAgyModelsCLI
	runAgyModelsCLI = func(context.Context, string) ([]modelInfo, string, error) {
		return []modelInfo{{ModelID: "cli-model", Name: "CLI Model"}}, "", nil
	}
	t.Cleanup(func() { runAgyModelsCLI = old })
	models, current, err := m.Models(context.Background())
	if err != nil {
		t.Fatal(err)
	}
	if len(models) != 1 || models[0].ModelID != "cli-model" || current != "" {
		t.Fatalf("Models() from the CLI = %+v %q", models, current)
	}
}

func TestModelsReportsWhyNothingListed(t *testing.T) {
	m, _ := newTestManager(t)
	t.Setenv("AGY_FAKE_NO_SESSIONS", "1")
	t.Setenv("AGY_FAKE_AUTH_ERR", "1")
	old := runAgyModelsCLI
	runAgyModelsCLI = func(context.Context, string) ([]modelInfo, string, error) {
		return nil, "", errors.New("Please sign in to view available models")
	}
	t.Cleanup(func() { runAgyModelsCLI = old })
	_, _, err := m.Models(context.Background())
	if err == nil || !strings.Contains(err.Error(), "no models available") || !strings.Contains(err.Error(), "sign in") {
		t.Fatalf("Models() error = %v, want a clear no-models error", err)
	}
}

func TestModelSwitchFallsBackToTheConfigOption(t *testing.T) {
	m, logPath := newTestManager(t)
	t.Setenv("AGY_FAKE_NO_SET_MODEL", "1")
	sess, err := m.New(context.Background(), cloudmcp.NewParams{})
	if err != nil {
		t.Fatal(err)
	}
	res, err := m.Model(context.Background(), sess.ID, "fake-model", "")
	if err != nil {
		t.Fatal(err)
	}
	if res.Model != "fake-model" {
		t.Fatalf("Model() = %+v", res)
	}
	log := readLog(t, logPath)
	for _, want := range []string{"session/set_model", "session/set_config_option", `"configId":"model"`} {
		if !strings.Contains(log, want) {
			t.Errorf("the ACP log does not contain %q:\n%s", want, log)
		}
	}
}

func TestParseModelsCLI(t *testing.T) {
	out := "Fetching available models...\n" +
		"gemini-4-neon-high\tGemini 4 Neon (High)\n" +
		"claude-opus-5-5-low\tClaude Opus 5.5 (Low)\n" +
		"Error: Please sign in to view available models.\n"
	models := parseModelsCLI(out)
	if len(models) != 2 || models[0].ModelID != "gemini-4-neon-high" || models[0].Name != "Gemini 4 Neon (High)" ||
		models[1].ModelID != "claude-opus-5-5-low" || models[1].Name != "Claude Opus 5.5 (Low)" {
		t.Fatalf("parseModelsCLI() = %+v", models)
	}
	if got := parseModelsCLI("Fetching available models...\nError: Please sign in\n"); len(got) != 0 {
		t.Fatalf("parseModelsCLI(error output) = %+v, want none", got)
	}
}

// fakeCLIAnswer is one faked agy CLI answer.
type fakeCLIAnswer struct {
	out string
	err error
}

// fakeAgyCLI replaces the CLI runner and returns how many commands ran.
func fakeAgyCLI(t *testing.T, answers map[string]fakeCLIAnswer) *int {
	t.Helper()
	calls := 0
	old := runAgyCLI
	runAgyCLI = func(_ context.Context, _ string, args ...string) (string, error) {
		calls++
		a, ok := answers[strings.Join(args, " ")]
		if !ok {
			return "", errors.New("unexpected agy command: " + strings.Join(args, " "))
		}
		return a.out, a.err
	}
	t.Cleanup(func() { runAgyCLI = old })
	return &calls
}

func TestForkAndArgs(t *testing.T) {
	m, _ := newTestManager(t)
	ctx := context.Background()
	s, err := m.New(ctx, cloudmcp.NewParams{})
	if err != nil {
		t.Fatal(err)
	}
	id, err := m.Fork(ctx, s.ID)
	if err != nil || id == s.ID || m.session(id) == nil || !m.liveProc().isLoaded(id) {
		t.Fatal(id, err)
	}
	w := httptest.NewRecorder()
	m.ServeHTTP(w, httptest.NewRequest("POST", "/api/agy/sessions/"+id+"/fork", nil))
	if !strings.Contains(w.Body.String(), `"success":true`) {
		t.Fatal(w.Body.String())
	}
	var real Manager
	if strings.Join(real.acpArgs(), " ") != "acp --process-per-session" {
		t.Fatal(real.acpArgs())
	}
	real.DisableProcessPerSession = true
	if strings.Join(real.acpArgs(), " ") != "acp" {
		t.Fatal(real.acpArgs())
	}
}

func TestUsageJSON(t *testing.T) {
	m, _ := newTestManager(t)
	calls := fakeAgyCLI(t, map[string]fakeCLIAnswer{"usage --json": {out: `{"account":"me","usage":[{"group":"Models","limit":"Weekly","remaining_percentage":43}]}`}})
	r := m.Usage(context.Background())
	if !r.Success || r.Account != "me" || *calls != 1 || len(r.Groups) != 1 || r.Groups[0].Weekly == nil || r.Groups[0].Weekly.RemainingPercent != 43 {
		t.Fatal(r)
	}
}

func TestUsageParsesTheCLI(t *testing.T) {
	m, _ := newTestManager(t)
	fakeAgyCLI(t, map[string]fakeCLIAnswer{
		"login --status": {out: "Signed in as user@example.com (Google OAuth).\n"},
		"usage": {out: "Gemini Models\tWeekly Limit Remaining\t10%\t2026-12-18T23:31:52Z\n" +
			"Gemini Models\tFive Hour Limit Remaining\t99%\t2026-12-18T03:42:54Z\n" +
			"Claude and GPT models\tWeekly Limit Remaining\t96%\t2026-12-18T23:32:49Z\n" +
			"Claude and GPT models\tFive Hour Limit Remaining\t100%\t\n"},
	})
	res := m.Usage(context.Background())
	if !res.Success || res.Account != "user@example.com" || len(res.Groups) != 2 {
		t.Fatalf("Usage() = %+v, want two groups for user@example.com", res)
	}
	g := res.Groups[0]
	if g.Title != "Gemini Models" || g.FiveHour == nil || g.FiveHour.RemainingPercent != 99 ||
		g.FiveHour.ResetsAt == nil || *g.FiveHour.ResetsAt != "2026-12-18T03:42:54Z" {
		t.Fatalf("five-hour window = %+v", g.FiveHour)
	}
	if g.Weekly == nil || g.Weekly.RemainingPercent != 10 || g.Weekly.ResetsAt == nil {
		t.Fatalf("weekly window = %+v", g.Weekly)
	}
	missing := res.Groups[1].FiveHour
	if missing == nil || missing.RemainingPercent != 100 || missing.ResetsAt != nil {
		t.Fatalf("missing reset time = %+v, want null", missing)
	}
	if b, _ := json.Marshal(missing); !strings.Contains(string(b), `"resetsAt":null`) {
		t.Fatalf("missing reset time marshals as %s, want resetsAt null", b)
	}
}

func TestUsageKeepsUnknownLimitTitles(t *testing.T) {
	m, _ := newTestManager(t)
	fakeAgyCLI(t, map[string]fakeCLIAnswer{
		"login --status": {out: "Signed in as user@example.com (Google OAuth).\n"},
		"usage":          {out: "Mystery Group\tDaily Limit Remaining\t42%\t\n"},
	})
	res := m.Usage(context.Background())
	if !res.Success || len(res.Groups) != 1 || res.Groups[0].Title != "Mystery Group" {
		t.Fatalf("Usage() = %+v", res)
	}
	w, ok := res.Groups[0].Limits["Daily Limit Remaining"]
	if !ok || w.RemainingPercent != 42 || w.ResetsAt != nil {
		t.Fatalf("unknown limit = %+v", res.Groups[0].Limits)
	}
}

func TestUsageReportsACLIFailure(t *testing.T) {
	m, _ := newTestManager(t)
	fakeAgyCLI(t, map[string]fakeCLIAnswer{
		"login --status": {out: "Signed in as user@example.com (Google OAuth).\n"},
		"usage":          {err: errors.New("quota backend is unavailable")},
	})
	res := m.Usage(context.Background())
	if res.Success || !strings.Contains(res.Error, "agy usage") || !strings.Contains(res.Error, "quota backend is unavailable") {
		t.Fatalf("Usage() = %+v, want a clear agy usage error", res)
	}
}

func TestUsageCachesASuccess(t *testing.T) {
	m, _ := newTestManager(t)
	calls := fakeAgyCLI(t, map[string]fakeCLIAnswer{
		"login --status": {out: "Signed in as user@example.com (Google OAuth).\n"},
		"usage":          {out: "Gemini Models\tFive Hour Limit Remaining\t99%\t\n"},
	})
	oldTTL := usageTTL
	usageTTL = time.Minute
	t.Cleanup(func() { usageTTL = oldTTL })
	for i := 0; i < 2; i++ {
		if res := m.Usage(context.Background()); !res.Success {
			t.Fatalf("Usage() = %+v", res)
		}
	}
	if *calls != 3 {
		t.Fatalf("ran %d CLI commands, want 3 (JSON probe, login and text usage)", *calls)
	}
	usageTTL = 0
	if res := m.Usage(context.Background()); !res.Success {
		t.Fatalf("Usage() after expiry = %+v", res)
	}
	if *calls != 6 {
		t.Fatalf("ran %d CLI commands after expiry, want 6", *calls)
	}
}

func TestHTTPUsage(t *testing.T) {
	m, _ := newTestManager(t)
	fakeAgyCLI(t, map[string]fakeCLIAnswer{
		"login --status": {out: "Signed in as user@example.com (Google OAuth).\n"},
		"usage":          {out: "Gemini Models\tFive Hour Limit Remaining\t99%\t2026-12-18T03:42:54Z\n"},
	})
	srv := httptest.NewServer(m)
	defer srv.Close()
	res, err := http.Get(srv.URL + "/api/agy/usage")
	if err != nil {
		t.Fatal(err)
	}
	defer res.Body.Close()
	var out usageResponse
	if err := json.NewDecoder(res.Body).Decode(&out); err != nil {
		t.Fatal(err)
	}
	if !out.Success || out.Account != "user@example.com" || len(out.Groups) != 1 || out.Groups[0].FiveHour == nil {
		t.Fatalf("GET /api/agy/usage = %+v", out)
	}
}

func TestContextCancellationKeepsProcess(t *testing.T) {
	m, _ := newTestManager(t)
	t.Setenv("AGY_FAKE_SLOW_LIST", "1")
	ctx, cancel := context.WithTimeout(context.Background(), 100*time.Millisecond)
	defer cancel()
	if _, err := m.List(ctx); !errors.Is(err, context.DeadlineExceeded) && !errors.Is(err, context.Canceled) {
		t.Fatalf("List() with an expiring context = %v, want a context error", err)
	}
	if !m.Running() {
		t.Fatal("a caller cancellation must not stop a healthy agy")
	}
	if _, err := m.List(context.Background()); err != nil {
		t.Fatalf("List() after the cancellation = %v, want the process to keep serving", err)
	}
}

func TestWriteStopsOnStalledStdin(t *testing.T) {
	old := stdinWriteTimeout
	stdinWriteTimeout = 100 * time.Millisecond
	t.Cleanup(func() { stdinWriteTimeout = old })

	pr, pw, err := os.Pipe()
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { _ = pr.Close() })
	p := &process{stdin: pw, exited: make(chan struct{}), calls: map[int64]chan rpcResult{}}
	m := NewManager(t.TempDir(), t.TempDir(), "")
	start := time.Now()
	err = m.write(context.Background(), p, strings.Repeat("x", 1<<20))
	if err == nil || !strings.Contains(err.Error(), "stalled") {
		t.Fatalf("write() error = %v, want a stall error", err)
	}
	if elapsed := time.Since(start); elapsed > 5*time.Second {
		t.Fatalf("write() took %s, want it bounded", elapsed)
	}
	if p.alive() {
		t.Fatal("the process is still alive after a stalled write")
	}
}

func TestWriteSkipsDoneContext(t *testing.T) {
	pr, pw, err := os.Pipe()
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { _ = pr.Close() })
	p := &process{stdin: pw, exited: make(chan struct{}), calls: map[int64]chan rpcResult{}}
	m := NewManager(t.TempDir(), t.TempDir(), "")
	ctx, cancel := context.WithCancel(context.Background())
	cancel()
	if err := m.write(ctx, p, strings.Repeat("x", 1<<20)); !errors.Is(err, context.Canceled) {
		t.Fatalf("write() with a done context = %v, want context.Canceled", err)
	}
	if p.dead.Load() {
		t.Fatal("a caller cancellation must not mark the process dead")
	}
}

func TestHTTPRoutes(t *testing.T) {
	m, _ := newTestManager(t)
	srv := httptest.NewServer(m)
	defer srv.Close()
	get := func(path string) map[string]interface{} {
		t.Helper()
		res, err := http.Get(srv.URL + path)
		if err != nil {
			t.Fatal(err)
		}
		defer res.Body.Close()
		var out map[string]interface{}
		if err := json.NewDecoder(res.Body).Decode(&out); err != nil {
			t.Fatalf("%s is not JSON: %v", path, err)
		}
		return out
	}
	if out := get("/api/agy/status"); out["success"] != true || out["installed"] != true {
		t.Fatalf("GET /api/agy/status = %v", out)
	}
	if out := get("/api/agy/sessions"); out["success"] != true {
		t.Fatalf("GET /api/agy/sessions = %v", out)
	}
	if out := get("/api/agy/models"); out["success"] != true || out["current"] != "fake-model" {
		t.Fatalf("GET /api/agy/models = %v", out)
	}
	// a session action on an id agy does not know is a harness error, not a crash
	if out := get("/api/agy/sessions/s-older"); out["success"] != true {
		t.Fatalf("GET /api/agy/sessions/s-older = %v", out)
	}
	res, err := http.Get(srv.URL + "/api/agy/nope")
	if err != nil {
		t.Fatal(err)
	}
	res.Body.Close()
	if res.StatusCode != http.StatusNotFound {
		t.Fatalf("GET /api/agy/nope = %d, want 404", res.StatusCode)
	}
}

func TestHTTPModelsReportsAnError(t *testing.T) {
	m, _ := newTestManager(t)
	t.Setenv("AGY_FAKE_NO_SESSIONS", "1")
	t.Setenv("AGY_FAKE_AUTH_ERR", "1")
	old := runAgyModelsCLI
	runAgyModelsCLI = func(context.Context, string) ([]modelInfo, string, error) {
		return nil, "", errors.New("no CLI models")
	}
	t.Cleanup(func() { runAgyModelsCLI = old })
	srv := httptest.NewServer(m)
	defer srv.Close()
	res, err := http.Get(srv.URL + "/api/agy/models")
	if err != nil {
		t.Fatal(err)
	}
	defer res.Body.Close()
	var out map[string]interface{}
	if err := json.NewDecoder(res.Body).Decode(&out); err != nil {
		t.Fatal(err)
	}
	if out["success"] != false {
		t.Fatalf("GET /api/agy/models = %v, want success false", out)
	}
	if msg, _ := out["error"].(string); !strings.Contains(msg, "no models available") {
		t.Fatalf("error = %q, want the no-models reason", msg)
	}
}

func TestSkipPermissionsArgv(t *testing.T) {
	var m Manager
	if m.SkipPermissions() {
		t.Fatal("skipPermissions must default to false")
	}
	if got := strings.Join(m.acpArgs(), " "); got != "acp --process-per-session" {
		t.Fatal(got)
	}
	m.DisableProcessPerSession = true
	if got := strings.Join(m.acpArgs(), " "); got != "acp" {
		t.Fatal(got)
	}
	m.DisableProcessPerSession = false
	m.SetSkipPermissions(true)
	if !m.SkipPermissions() {
		t.Fatal("skipPermissions was not enabled")
	}
	if got := strings.Join(m.acpArgs(), " "); got != "acp --process-per-session --dangerously-skip-permissions" {
		t.Fatal(got)
	}
	m.SetSkipPermissions(false)
	if got := strings.Join(m.acpArgs(), " "); got != "acp --process-per-session" {
		t.Fatal(got)
	}
}

func TestHTTPPermissionsRestartsProcess(t *testing.T) {
	m, _ := newTestManager(t)
	ctx := context.Background()
	sess, err := m.New(ctx, cloudmcp.NewParams{})
	if err != nil {
		t.Fatal(err)
	}
	proc := m.liveProc()
	if proc == nil {
		t.Fatal("agy is not running after New")
	}
	gen := proc.gen
	getJSON := func(path string) map[string]interface{} {
		t.Helper()
		w := httptest.NewRecorder()
		m.ServeHTTP(w, httptest.NewRequest("GET", path, nil))
		var out map[string]interface{}
		if err := json.Unmarshal(w.Body.Bytes(), &out); err != nil {
			t.Fatalf("GET %s is not JSON: %v", path, err)
		}
		return out
	}
	postJSON := func(path, body string) map[string]interface{} {
		t.Helper()
		w := httptest.NewRecorder()
		m.ServeHTTP(w, httptest.NewRequest("POST", path, strings.NewReader(body)))
		var out map[string]interface{}
		if err := json.Unmarshal(w.Body.Bytes(), &out); err != nil {
			t.Fatalf("POST %s is not JSON: %v", path, err)
		}
		return out
	}
	if st := getJSON("/api/agy/status"); st["skipPermissions"] != false {
		t.Fatalf("GET /api/agy/status = %v, want skipPermissions false", st)
	}
	if out := postJSON("/api/agy/permissions", `{"skipPermissions":true}`); out["success"] != true || out["skipPermissions"] != true {
		t.Fatalf("POST /api/agy/permissions = %v", out)
	}
	st := getJSON("/api/agy/status")
	if st["skipPermissions"] != true || st["running"] != false || st["stopped"] != false {
		t.Fatalf("status after changing permissions = %v, want stopped process without the user-stop latch", st)
	}
	if _, err := m.List(ctx); err != nil {
		t.Fatal(err)
	}
	proc2 := m.liveProc()
	if proc2 == nil || proc2.gen == gen {
		t.Fatalf("next call did not start a new agy process: old gen %d, new proc %+v", gen, proc2)
	}
	if err := m.Prompt(ctx, sess.ID, "after restart"); err != nil {
		t.Fatal(err)
	}
	waitStatus(t, m, sess.ID, "idle")
	if out := postJSON("/api/agy/permissions", `{"skipPermissions":false}`); out["success"] != true || out["skipPermissions"] != false {
		t.Fatalf("POST /api/agy/permissions false = %v", out)
	}
}

func TestSessionModesAndSetMode(t *testing.T) {
	m, logPath := newTestManager(t)
	ctx := context.Background()
	sess, err := m.New(ctx, cloudmcp.NewParams{})
	if err != nil {
		t.Fatal(err)
	}
	getSession := func() ([]modeInfo, string) {
		t.Helper()
		w := httptest.NewRecorder()
		m.ServeHTTP(w, httptest.NewRequest("GET", "/api/agy/sessions/"+sess.ID, nil))
		var out struct {
			Success bool       `json:"success"`
			Modes   []modeInfo `json:"modes"`
			Mode    string     `json:"mode"`
		}
		if err := json.Unmarshal(w.Body.Bytes(), &out); err != nil {
			t.Fatalf("GET session is not JSON: %v", err)
		}
		if !out.Success {
			t.Fatalf("GET session = %s", w.Body.String())
		}
		return out.Modes, out.Mode
	}
	modes, mode := getSession()
	if len(modes) != 2 || modes[0].ID != "default" || modes[0].Name != "Default" ||
		modes[1].ID != "plan" || modes[1].Name != "Plan" || mode != "default" {
		t.Fatalf("GET session modes = %+v mode %q", modes, mode)
	}
	postMode := func(modeID string) map[string]interface{} {
		t.Helper()
		w := httptest.NewRecorder()
		m.ServeHTTP(w, httptest.NewRequest("POST", "/api/agy/sessions/"+sess.ID+"/mode",
			strings.NewReader(`{"modeId":"`+modeID+`"}`)))
		var out map[string]interface{}
		if err := json.Unmarshal(w.Body.Bytes(), &out); err != nil {
			t.Fatalf("POST mode is not JSON: %v", err)
		}
		return out
	}
	if out := postMode("plan"); out["success"] != true || out["mode"] != "plan" {
		t.Fatalf("POST mode plan = %v", out)
	}
	log := readLog(t, logPath)
	for _, want := range []string{"session/set_mode", `"modeId":"plan"`, `"sessionId":"` + sess.ID + `"`} {
		if !strings.Contains(log, want) {
			t.Errorf("the ACP log does not contain %q:\n%s", want, log)
		}
	}
	if _, mode := getSession(); mode != "plan" {
		t.Fatalf("stored mode = %q, want plan", mode)
	}
	before := logCount(t, logPath, "session/set_mode")
	if out := postMode("bogus"); out["success"] != false || !strings.Contains(out["error"].(string), "unknown mode") {
		t.Fatalf("POST unknown mode = %v, want rejection", out)
	}
	if after := logCount(t, logPath, "session/set_mode"); after != before {
		t.Fatalf("unknown mode reached agy: set_mode calls %d -> %d", before, after)
	}
}

func TestSessionModesMissingTolerated(t *testing.T) {
	t.Setenv("AGY_FAKE_NO_MODES", "1")
	m, _ := newTestManager(t)
	ctx := context.Background()
	sess, err := m.New(ctx, cloudmcp.NewParams{})
	if err != nil {
		t.Fatal(err)
	}
	w := httptest.NewRecorder()
	m.ServeHTTP(w, httptest.NewRequest("GET", "/api/agy/sessions/"+sess.ID, nil))
	body := w.Body.String()
	if !strings.Contains(body, `"modes":[]`) || !strings.Contains(body, `"mode":""`) {
		t.Fatalf("GET session without advertised modes = %s, want empty modes and mode", body)
	}
	// With no advertised list, the bridge leaves validation to agy.
	w = httptest.NewRecorder()
	m.ServeHTTP(w, httptest.NewRequest("POST", "/api/agy/sessions/"+sess.ID+"/mode",
		strings.NewReader(`{"modeId":"plan"}`)))
	if !strings.Contains(w.Body.String(), `"success":true`) || !strings.Contains(w.Body.String(), `"mode":"plan"`) {
		t.Fatalf("POST mode without advertised modes = %s", w.Body.String())
	}
}

func TestParseTimeAndCutText(t *testing.T) {
	if got := parseTime("2026-01-02T03:04:05Z"); got != time.Date(2026, 1, 2, 3, 4, 5, 0, time.UTC).UnixMilli() {
		t.Fatalf("parseTime = %d", got)
	}
	if got := parseTime("not a time"); got != 0 {
		t.Fatalf("parseTime(bad) = %d, want 0", got)
	}
	if got := cutText("hello", 10); got != "hello" {
		t.Fatalf("cutText = %q", got)
	}
	if got := cutText("hello", 4); got != "hel…" {
		t.Fatalf("cutText = %q", got)
	}
	if got := cutText("hello", 1); got != "…" {
		t.Fatalf("cutText = %q", got)
	}
}
