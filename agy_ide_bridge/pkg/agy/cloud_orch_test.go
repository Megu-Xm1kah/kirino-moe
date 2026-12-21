package agy

import (
	"context"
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
}

func TestOrchCloudStopUnknownSession(t *testing.T) {
	m, _ := newTestManager(t)
	orch := NewOrchCloud(m)
	// a running process is needed for Cancel to get past its process check
	if _, err := orch.List(context.Background()); err != nil {
		t.Fatal(err)
	}
	err := orch.Stop(context.Background(), "no-such-session")
	if err == nil || !strings.Contains(err.Error(), "not found") {
		t.Fatalf("Stop(unknown) = %v, want a not-found error", err)
	}
}

func TestOrchCloudMessagesUsesTheReferenceDefaultLimit(t *testing.T) {
	m, _ := newTestManager(t)
	ctx := context.Background()
	orch := NewOrchCloud(m)
	sess, err := orch.New(ctx, cloudmcp.NewParams{})
	if err != nil {
		t.Fatal(err)
	}
	if err := orch.Prompt(ctx, sess.ID, "hello"); err != nil {
		t.Fatal(err)
	}
	waitStatus(t, m, sess.ID, "idle")
	all, err := orch.Messages(ctx, sess.ID, 0, 0)
	if err != nil {
		t.Fatal(err)
	}
	if len(all) != 2 || all[0].Role != "user" || all[1].Role != "assistant" {
		t.Fatalf("Messages(no limit) = %+v, want the two messages", all)
	}
	one, err := orch.Messages(ctx, sess.ID, 1, 0)
	if err != nil {
		t.Fatal(err)
	}
	if len(one) != 1 || one[0].Role != "assistant" {
		t.Fatalf("Messages(limit=1) = %+v, want only the newest", one)
	}
}
