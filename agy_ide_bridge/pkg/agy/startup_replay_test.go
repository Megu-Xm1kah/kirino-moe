package agy

import (
	"context"
	"errors"
	"testing"
	"time"
)

func TestPartialReplayRetriesWithoutDuplicating(t *testing.T) {
	m, _ := newTestManager(t)
	ctx := context.Background()
	if _, err := m.Messages(ctx, "partial-once", 0, 0); err == nil {
		t.Fatal("expected failed load")
	}
	s := m.sessionFor("partial-once")
	s.mu.Lock()
	leaked := len(s.messages) != 0 || len(s.events) != 0 || s.loaded
	s.mu.Unlock()
	if leaked {
		t.Fatal("published a partial replay")
	}
	rows, err := m.Messages(ctx, "partial-once", 0, 0)
	if err != nil || len(rows) != 2 || rows[0].Text != "hello from history" || rows[1].Text != "hi from history" {
		t.Fatalf("%+v %v", rows, err)
	}
}

func TestCancelledReplayClosesBeforeRetry(t *testing.T) {
	t.Run("closed", checkCancelledReplay)
	t.Run("never registered", func(t *testing.T) {
		t.Setenv("AGY_FAKE_CLOSE_MISSING", "1")
		checkCancelledReplay(t)
	})
}

func checkCancelledReplay(t *testing.T) {
	m, path := newTestManager(t)
	ctx, cancel := context.WithTimeout(context.Background(), 10*time.Second)
	defer cancel()
	s := m.sessionFor("cancel-once")
	result := make(chan error, 1)
	go func() { _, err := m.Messages(ctx, "cancel-once", 0, 0); result <- err }()
	for {
		s.mu.Lock()
		received := s.replay != nil && len(s.replay.messages) > 0
		s.mu.Unlock()
		if received {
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
	cancel()
	if err := <-result; !errors.Is(err, context.Canceled) {
		t.Fatal(err)
	}
	rows, err := m.Messages(context.Background(), "cancel-once", 0, 0)
	if err != nil || len(rows) != 2 || rows[0].Text != "hello from history" || logCount(t, path, "session/close") != 1 {
		t.Fatalf("unexpected retry: %+v %v", rows, err)
	}
}

func TestReplayCancellation(t *testing.T) {
	s := &session{replayGate: make(chan struct{}, 1)}
	s.replayGate <- struct{}{}
	ctx, cancel := context.WithCancel(context.Background())
	cancel()
	if err := new(Manager).ensureHistory(ctx, "x", s); !errors.Is(err, context.Canceled) {
		t.Fatal(err)
	}
	if err := s.waitReplay(ctx, make(chan struct{}), &session{}, time.Hour); !errors.Is(err, context.Canceled) {
		t.Fatal(err)
	}
}

func TestRepeatedPromptBoundary(t *testing.T) {
	s := new(session)
	s.appendChunkLocked("user", "again")
	s.appendChunkLocked("assistant", "first")
	s.appendChunkLocked("assistant", " answer")
	s.appendChunkLocked("user", "again")
	s.emitLocked("prompt", nil)
	if got := s.events[0].HistoryBefore; got != 2 {
		t.Fatalf("prefix=%d", got)
	}
}
