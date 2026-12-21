package agy

// The orchestration adapter: agy as one harness of the cloud orchestrator
// (package cloudmcp, docs/ORCH-CONTRACT.md). cloud.go's Cloud already maps
// every cloud_chat_* call to the ACP manager, so this file only adds what
// orchestration needs beyond it: stopping one chat's turn (the optional
// cloudmcp.Stopper) and the reference adapter's default message limit.

import (
	"context"
	"fmt"

	"gemini-server/pkg/cloudmcp"
)

// orchMessageLimit caps Messages when the caller gives no limit, like the
// OpenCode reference adapter.
const orchMessageLimit = 20

// OrchCloud is Cloud plus Stop: the agy harness the orchestrator drives.
type OrchCloud struct {
	*Cloud
}

var (
	_ cloudmcp.Harness = (*OrchCloud)(nil)
	_ cloudmcp.Stopper = (*OrchCloud)(nil)
)

// NewOrchCloud returns the orchestration adapter of one agy manager.
func NewOrchCloud(m *Manager) *OrchCloud { return &OrchCloud{Cloud: NewCloud(m)} }

// Stop asks the chat's running turn to end (ACP session/cancel). The shared
// agy process stays up for the other chats. It fails when no turn is running,
// so cloud_chat_stop reports stopped:false instead of a false success.
func (c *OrchCloud) Stop(ctx context.Context, id string) error {
	s := c.m.session(id)
	if s == nil {
		return fmt.Errorf("agy: session %q not found", id)
	}
	s.mu.Lock()
	busy := s.busy
	s.mu.Unlock()
	if !busy {
		return fmt.Errorf("agy: no turn is running in session %s", id)
	}
	return c.m.Cancel(ctx, id)
}

// Messages returns the latest messages like Cloud, with the reference
// adapter's limit when the caller gives none.
func (c *OrchCloud) Messages(ctx context.Context, id string, limit, maxChars int) ([]cloudmcp.Message, error) {
	if limit <= 0 {
		limit = orchMessageLimit
	}
	return c.Cloud.Messages(ctx, id, limit, maxChars)
}
