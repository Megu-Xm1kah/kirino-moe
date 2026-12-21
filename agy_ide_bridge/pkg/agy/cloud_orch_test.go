package agy

import (
	"context"
	"fmt"
	"strings"
	"testing"

	"gemini-server/pkg/cloudmcp"
)

func TestOrchCloudName(t *testing.T) {
	if got := NewOrchCloud(&Manager{}).Name(); got != "agy" {
		t.Fatalf("Name() = %q, want agy", got)
	}
}

func TestOrchCloudStopCancelsTheTurn(t *testing.T) {
	m, _ := newTestManager(t)
	ctx := context.Background()
	orch := NewOrchCloud(m)
	sess, err := orch.New(ctx, cloudmcp.NewParams{})
	if err != nil {
		t.Fatal(err)
	}
	if err := orch.Prompt(ctx, sess.ID, "wait for the orchestrator"); err != nil {
		t.Fatal(err)
	}
	waitStatus(t, m, sess.ID, "running")
	if err := orch.Stop(ctx, sess.ID); err != nil {
		t.Fatal(err)
	}
	waitStatus(t, m, sess.ID, "idle")
	if !m.Running() {
		t.Fatal("stopping a turn must not stop agy")
	}
	// nothing runs any more: a second Stop must not claim it stopped something
	if err := orch.Stop(ctx, sess.ID); err == nil || !strings.Contains(err.Error(), "no turn is running") {
		t.Fatalf("Stop(idle) = %v, want a no-turn error", err)
	}
}

func TestOrchCloudStopUnknownSession(t *testing.T) {
	m, _ := newTestManager(t)
	err := NewOrchCloud(m).Stop(context.Background(), "no-such-session")
	if err == nil || !strings.Contains(err.Error(), "not found") {
		t.Fatalf("Stop(unknown) = %v, want a not-found error", err)
	}
}

func TestOrchCloudMessagesUsesTheReferenceDefaultLimit(t *testing.T) {
	m, _ := newTestManager(t)
	orch := NewOrchCloud(m)
	const id = "s-many"
	s := m.sessionFor(id)
	s.mu.Lock()
	for i := 0; i < 25; i++ {
		role := "assistant"
		if i%2 == 0 {
			role = "user"
		}
		s.appendChunkLocked(role, fmt.Sprintf("m%02d", i))
	}
	s.mu.Unlock()
	ctx := context.Background()
	capped, err := orch.Messages(ctx, id, 0, 0)
	if err != nil {
		t.Fatal(err)
	}
	if len(capped) != 20 {
		t.Fatalf("Messages(no limit) = %d messages, want the reference default of 20", len(capped))
	}
	if capped[len(capped)-1].Text != "m24" {
		t.Fatalf("Messages(no limit) ends at %q, want the newest m24", capped[len(capped)-1].Text)
	}
	all, err := orch.Messages(ctx, id, 30, 0)
	if err != nil {
		t.Fatal(err)
	}
	if len(all) != 25 {
		t.Fatalf("Messages(limit=30) = %d messages, want all 25", len(all))
	}
}
