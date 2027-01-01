package agy

import (
	"context"
	"encoding/json"
	"os"
	"path/filepath"
	"strings"
	"sync"
	"testing"
	"time"

	"gemini-server/pkg/cloudmcp"
)

func newArgvTestManager(t *testing.T) (*Manager, string, string) {
	t.Helper()
	t.Setenv("AGY_FAKE_ACP", "1")
	logPath := filepath.Join(t.TempDir(), "fake.log")
	t.Setenv("AGY_FAKE_LOG", logPath)
	argvPath := filepath.Join(t.TempDir(), "argv.log")
	t.Setenv("AGY_FAKE_ARGV", argvPath)
	t.Setenv("AGY_FAKE_REAL", os.Args[0])
	script := filepath.Join(t.TempDir(), "agy-wrap")
	content := "#!/bin/sh\nprintf '%s\\n' \"$*\" >> \"$AGY_FAKE_ARGV\"\nexec \"$AGY_FAKE_REAL\" -test.run=TestFakeACP\n"
	if err := os.WriteFile(script, []byte(content), 0700); err != nil {
		t.Fatal(err)
	}
	digest, err := fileDigest(script)
	if err != nil {
		t.Fatal(err)
	}
	t.Setenv("AGY_SHA512", digest)
	m := NewManager(t.TempDir(), t.TempDir(), script)
	m.IdleTimeout = 0
	t.Cleanup(m.StopAll)
	return m, argvPath, logPath
}

func TestStartupToggleUsesNewChildArgv(t *testing.T) {
	tests := []struct {
		name      string
		start     bool
		toggle    bool
		wantStart bool
		wantNext  bool
	}{
		{name: "enable during startup", start: false, toggle: true, wantStart: false, wantNext: true},
		{name: "disable during startup", start: true, toggle: false, wantStart: true, wantNext: false},
	}
	for _, tc := range tests {
		t.Run(tc.name, func(t *testing.T) {
			m, argvPath, logPath := newArgvTestManager(t)
			gate := filepath.Join(t.TempDir(), "ready")
			t.Setenv("AGY_FAKE_INIT_GATE", gate)
			if tc.start {
				m.SetSkipPermissions(true)
			}
			ctx := context.Background()
			result := make(chan error, 1)
			go func() {
				_, err := m.Ensure(ctx)
				result <- err
			}()
			deadline := time.Now().Add(5 * time.Second)
			for {
				data, _ := os.ReadFile(logPath)
				if strings.Contains(string(data), "initialize ") {
					break
				}
				if time.Now().After(deadline) {
					t.Fatal("startup did not reach initialize")
				}
				time.Sleep(5 * time.Millisecond)
			}
			m.SetSkipPermissions(tc.toggle)
			select {
			case err := <-result:
				if err == nil {
					t.Fatal("stale startup published a process")
				}
			case <-time.After(5 * time.Second):
				t.Fatal("startup did not fail after toggling skip-permissions")
			}
			if m.Running() {
				t.Fatal("stale agy process is still running")
			}
			if err := os.WriteFile(gate, nil, 0600); err != nil {
				t.Fatal(err)
			}
			if _, err := m.Ensure(ctx); err != nil {
				t.Fatal(err)
			}
			if !m.Running() {
				t.Fatal("next Ensure did not start agy")
			}
			data, err := os.ReadFile(argvPath)
			if err != nil {
				t.Fatal(err)
			}
			lines := strings.Split(strings.TrimSpace(string(data)), "\n")
			if len(lines) < 2 {
				t.Fatalf("argv log = %q, want both starts", data)
			}
			hasFlag := func(line string) bool { return strings.Contains(line, "--dangerously-skip-permissions") }
			if got := hasFlag(lines[0]); got != tc.wantStart {
				t.Fatalf("first child argv = %q, flag=%v, want %v", lines[0], got, tc.wantStart)
			}
			last := lines[len(lines)-1]
			if got := hasFlag(last); got != tc.wantNext {
				t.Fatalf("restarted child argv = %q, flag=%v, want %v", last, got, tc.wantNext)
			}
		})
	}
}

func TestCurrentModeUpdateLive(t *testing.T) {
	m, _ := newTestManager(t)
	ctx := context.Background()
	sess, err := m.New(ctx, cloudmcp.NewParams{})
	if err != nil {
		t.Fatal(err)
	}
	if _, mode := m.SessionModes(sess.ID); mode != "default" {
		t.Fatalf("mode before update = %q, want default", mode)
	}
	if err := m.Prompt(ctx, sess.ID, "mode-update"); err != nil {
		t.Fatal(err)
	}
	waitStatus(t, m, sess.ID, "idle")
	if _, mode := m.SessionModes(sess.ID); mode != "plan" {
		t.Fatalf("mode after current_mode_update = %q, want plan", mode)
	}
}

func TestCurrentModeUpdateDuringLoadReplay(t *testing.T) {
	t.Setenv("AGY_FAKE_LOAD_MODE_UPDATE", "1")
	m, _ := newTestManager(t)
	if _, err := m.Messages(context.Background(), "s-older", 10, 0); err != nil {
		t.Fatal(err)
	}
	if _, mode := m.SessionModes("s-older"); mode != "plan" {
		t.Fatalf("mode after replay current_mode_update = %q, want plan", mode)
	}
}

func TestApplyModesPreservesKnownModesWhenOmitted(t *testing.T) {
	var s session
	s.applyOptionsLocked(sessionResult{Modes: modesResult{
		CurrentModeID: "default",
		AvailableModes: []modeInfo{
			{ID: "default", Name: "Default"},
			{ID: "plan", Name: "Plan"},
		},
	}})
	s.applyOptionsLocked(sessionResult{})
	modes, mode := s.modes, s.mode
	if len(modes) != 2 || mode != "default" {
		t.Fatalf("modes wiped when omitted: %+v mode %q", modes, mode)
	}
	s.applyOptionsLocked(sessionResult{Modes: modesResult{CurrentModeID: "plan"}})
	if len(s.modes) != 2 || s.mode != "plan" {
		t.Fatalf("partial modes update = %+v mode %q", s.modes, s.mode)
	}
}

func TestSetModeRejectDoesNotChangeStoredMode(t *testing.T) {
	t.Setenv("AGY_FAKE_REJECT_MODE", "plan")
	m, logPath := newTestManager(t)
	ctx := context.Background()
	sess, err := m.New(ctx, cloudmcp.NewParams{})
	if err != nil {
		t.Fatal(err)
	}
	if _, err := m.SetMode(ctx, sess.ID, "plan"); err == nil || !strings.Contains(err.Error(), "mode rejected") {
		t.Fatalf("SetMode rejected = %v, want ACP rejection", err)
	}
	if _, mode := m.SessionModes(sess.ID); mode != "default" {
		t.Fatalf("stored mode after rejection = %q, want default", mode)
	}
	before := logCount(t, logPath, "session/set_mode")
	if _, err := m.SetMode(ctx, sess.ID, "bogus"); err == nil || !strings.Contains(err.Error(), "unknown mode") {
		t.Fatalf("SetMode unknown = %v, want unknown-mode rejection", err)
	}
	if after := logCount(t, logPath, "session/set_mode"); after != before {
		t.Fatalf("unknown mode reached agy: %d -> %d", before, after)
	}
}

func TestSetModeConcurrentCallsAreSerialized(t *testing.T) {
	t.Setenv("AGY_FAKE_SLOW_SET_MODE", "1")
	m, logPath := newTestManager(t)
	ctx := context.Background()
	sess, err := m.New(ctx, cloudmcp.NewParams{})
	if err != nil {
		t.Fatal(err)
	}
	var wg sync.WaitGroup
	errs := make(chan error, 2)
	for _, mode := range []string{"plan", "default"} {
		wg.Add(1)
		go func(mode string) {
			defer wg.Done()
			_, err := m.SetMode(ctx, sess.ID, mode)
			errs <- err
		}(mode)
	}
	wg.Wait()
	close(errs)
	for err := range errs {
		if err != nil {
			t.Fatal(err)
		}
	}
	if got := logCount(t, logPath, "session/set_mode"); got != 2 {
		t.Fatalf("session/set_mode calls = %d, want 2", got)
	}
	if _, mode := m.SessionModes(sess.ID); mode != "plan" && mode != "default" {
		t.Fatalf("unexpected final mode %q", mode)
	}
}

func TestSetSkipPermissionsWaitsForOldProcessExit(t *testing.T) {
	m, logPath := newTestManager(t)
	exitGate := filepath.Join(t.TempDir(), "exit")
	t.Setenv("AGY_FAKE_EXIT_GATE", exitGate)
	ctx := context.Background()
	if _, err := m.Ensure(ctx); err != nil {
		t.Fatal(err)
	}
	old := m.liveProc()
	if old == nil {
		t.Fatal("agy did not start")
	}
	oldGen := old.gen
	toggled := make(chan struct{})
	go func() {
		m.SetSkipPermissions(true)
		close(toggled)
	}()
	deadline := time.Now().Add(5 * time.Second)
	for {
		m.mu.Lock()
		stopping := m.stopping != nil
		m.mu.Unlock()
		if stopping {
			break
		}
		if time.Now().After(deadline) {
			t.Fatal("SetSkipPermissions did not mark the old process as stopping")
		}
		time.Sleep(time.Millisecond)
	}
	type ensureResult struct {
		p   *process
		err error
	}
	ensured := make(chan ensureResult, 1)
	go func() {
		p, err := m.Ensure(ctx)
		ensured <- ensureResult{p: p, err: err}
	}()
	select {
	case r := <-ensured:
		t.Fatalf("Ensure returned while the old process was still exiting: %+v, %v", r.p, r.err)
	case <-time.After(200 * time.Millisecond):
	}
	if n := logCount(t, logPath, "initialize"); n != 1 {
		t.Fatalf("initialize calls while old process was exiting = %d, want 1", n)
	}
	if err := os.WriteFile(exitGate, nil, 0600); err != nil {
		t.Fatal(err)
	}
	select {
	case <-toggled:
	case <-time.After(5 * time.Second):
		t.Fatal("SetSkipPermissions did not finish")
	}
	var r ensureResult
	select {
	case r = <-ensured:
	case <-time.After(5 * time.Second):
		t.Fatal("Ensure did not start after the old process exited")
	}
	if r.err != nil {
		t.Fatal(r.err)
	}
	if r.p == nil || r.p.gen == oldGen {
		t.Fatalf("restarted process = %+v, old gen %d", r.p, oldGen)
	}
	if n := logCount(t, logPath, "initialize"); n != 2 {
		t.Fatalf("initialize calls after restart = %d, want 2", n)
	}
}

func TestStaleProcessNotificationIsIgnored(t *testing.T) {
	m := NewManager(t.TempDir(), t.TempDir(), "")
	s := m.sessionFor("s-1")
	s.mu.Lock()
	s.gen = 2
	s.mode = "default"
	s.modes = []modeInfo{{ID: "default", Name: "Default"}, {ID: "plan", Name: "Plan"}}
	s.mu.Unlock()
	params := json.RawMessage(`{"sessionId":"s-1","update":{"sessionUpdate":"current_mode_update","currentModeId":"plan"}}`)
	m.handleSessionUpdateFrom(1, params)
	if _, mode := m.SessionModes("s-1"); mode != "default" {
		t.Fatalf("stale notification changed mode to %q", mode)
	}
	m.handleSessionUpdateFrom(2, params)
	if _, mode := m.SessionModes("s-1"); mode != "plan" {
		t.Fatalf("current generation notification mode = %q, want plan", mode)
	}
}

func TestCloseResetsSessionProcessState(t *testing.T) {
	m := NewManager(t.TempDir(), t.TempDir(), "")
	s := m.sessionFor("s-1")
	s.mu.Lock()
	s.gen = 7
	s.modeNotified = true
	s.modes = []modeInfo{{ID: "default", Name: "Default"}}
	s.mode = "default"
	s.mu.Unlock()
	if err := m.Close(context.Background(), "s-1"); err != nil {
		t.Fatal(err)
	}
	s.mu.Lock()
	gen, notified, modes, mode := s.gen, s.modeNotified, s.modes, s.mode
	s.mu.Unlock()
	if gen != 0 || notified || len(modes) != 0 || mode != "" {
		t.Fatalf("Close left gen=%d notified=%v modes=%v mode=%q", gen, notified, modes, mode)
	}
}
