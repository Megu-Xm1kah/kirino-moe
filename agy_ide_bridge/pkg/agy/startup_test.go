package agy

import (
	"context"
	"errors"
	"net/http/httptest"
	"os"
	"path/filepath"
	"strings"
	"testing"
	"time"
)

func TestStartupWaitersKeepOwnFailure(t *testing.T) {
	a := &startAttempt{done: make(chan struct{})}
	results := make(chan error, 12)
	for i := 0; i < cap(results); i++ {
		go func() { _, err := a.wait(context.Background()); results <- err }()
	}
	ctx, cancel := context.WithCancel(context.Background())
	cancel()
	if _, err := a.wait(ctx); !errors.Is(err, context.Canceled) {
		t.Fatal(err)
	}
	failure := errors.New("failed initialization")
	a.err = failure
	close(a.done)
	for i := 0; i < cap(results); i++ {
		if err := <-results; err != failure {
			t.Fatalf("waiter saw %v", err)
		}
	}
}

func TestCancelledStarterLeavesSingleSlowInitialization(t *testing.T) {
	m, logPath := newTestManager(t)
	gate := filepath.Join(t.TempDir(), "ready")
	t.Setenv("AGY_FAKE_INIT_GATE", gate)
	ctx, cancel := context.WithTimeout(context.Background(), 10*time.Second)
	defer cancel()
	result := make(chan error, 1)
	go func() { _, err := m.Ensure(ctx); result <- err }()
	for {
		data, _ := os.ReadFile(logPath)
		if strings.Contains(string(data), "initialize ") {
			break
		}
		select {
		case err := <-result:
			t.Fatalf("early completion: %v", err)
		case <-ctx.Done():
			t.Fatal(ctx.Err())
		case <-time.After(time.Millisecond):
		}
	}
	if m.Running() {
		t.Fatal("published before initialize")
	}
	cancel()
	if err := <-result; !errors.Is(err, context.Canceled) {
		t.Fatal(err)
	}
	if err := os.WriteFile(gate, nil, 0600); err != nil {
		t.Fatal(err)
	}
	if _, err := m.Ensure(context.Background()); err != nil {
		t.Fatal(err)
	}
	if !m.Running() || logCount(t, logPath, "initialize") != 1 {
		t.Fatal("did not share startup")
	}
}

func TestStatusDuringInitializationAndTamper(t *testing.T) {
	path := filepath.Join(t.TempDir(), "agy")
	if err := os.WriteFile(path, []byte("fixture"), 0700); err != nil {
		t.Fatal(err)
	}
	digest, err := fileDigest(path)
	if err != nil {
		t.Fatal(err)
	}
	t.Setenv("AGY_SHA512", digest)
	m := NewManager(t.TempDir(), t.TempDir(), path)
	m.version = cachedVersion{path: path, digest: digest, version: "fixture"}
	m.proc = &process{exited: make(chan struct{})}
	m.starting = &startAttempt{done: make(chan struct{})}
	status := func() string { w := httptest.NewRecorder(); m.handleStatus(w); return w.Body.String() }
	if body := status(); !strings.Contains(body, `"running":false`) || !strings.Contains(body, `"version":"fixture"`) {
		t.Fatal(body)
	}
	m.starting = nil
	if body := status(); !strings.Contains(body, `"running":true`) {
		t.Fatal(body)
	}
	if err := os.WriteFile(path, []byte("changed"), 0700); err != nil {
		t.Fatal(err)
	}
	if body := status(); !strings.Contains(body, `"verified":false`) {
		t.Fatal(body)
	}
}
