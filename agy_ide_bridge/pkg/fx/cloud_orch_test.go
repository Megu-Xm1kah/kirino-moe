package fx

import (
	"context"
	"strings"
	"testing"

	"gemini-server/pkg/cloudmcp"
)

func TestOrchCloudName(t *testing.T) {
	if got := NewOrchCloud(&Manager{}).Name(); got != "fx" {
		t.Fatalf("Name() = %q, want fx", got)
	}
}

// The fx bridge keeps no addressable chats, so every operation must fail fast
// with the contract's unsupported error instead of hanging or panicking.
func TestOrchCloudReportsUnsupported(t *testing.T) {
	orch := NewOrchCloud(&Manager{})
	ctx := context.Background()
	errs := map[string]error{}
	_, errs["list"] = orch.List(ctx)
	_, errs["new"] = orch.New(ctx, cloudmcp.NewParams{})
	errs["prompt"] = orch.Prompt(ctx, "chat-1", "hello")
	_, errs["status"] = orch.Status(ctx, "chat-1")
	_, errs["messages"] = orch.Messages(ctx, "chat-1", 10, 100)
	_, errs["model"] = orch.Model(ctx, "chat-1", "some-model", "")
	for name, err := range errs {
		if err == nil {
			t.Fatalf("%s: want an unsupported error", name)
		}
		if got := err.Error(); !strings.HasPrefix(got, "unsupported: fx cannot ") {
			t.Fatalf("%s error = %q, want the unsupported prefix", name, got)
		}
	}
}
