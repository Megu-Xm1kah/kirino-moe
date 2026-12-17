package agy

// The cloud MCP adapter: agy as one harness the native /mcp/cloud endpoint can
// drive (cloud_chat_list/new/prompt/status/messages/model, see pkg/cloudmcp).
// The server owns MCP framing and the wait loop; this adapter only maps its
// Harness calls to the ACP session operations in acp.go.

import (
	"context"

	"gemini-server/pkg/cloudmcp"
)

// Cloud adapts the agy manager to cloudmcp.Harness. It is safe for concurrent use.
type Cloud struct {
	m *Manager
}

var _ cloudmcp.Harness = (*Cloud)(nil)

// NewCloud returns the agy adapter for the cloud MCP endpoint.
func NewCloud(m *Manager) *Cloud { return &Cloud{m: m} }

// Name is the agent name used in tool arguments.
func (c *Cloud) Name() string { return agentName }

// List returns every agy session on this host, newest first.
func (c *Cloud) List(ctx context.Context) ([]cloudmcp.Session, error) {
	return c.m.List(ctx)
}

// New creates a session and applies the requested workspace, model and effort.
func (c *Cloud) New(ctx context.Context, p cloudmcp.NewParams) (cloudmcp.Session, error) {
	return c.m.New(ctx, p)
}

// Prompt sends text into a session; the turn runs in the background and Status
// reports it.
func (c *Cloud) Prompt(ctx context.Context, id, text string) error {
	return c.m.Prompt(ctx, id, text)
}

// Status reports the session's state and, while waiting, what it waits on.
func (c *Cloud) Status(ctx context.Context, id string) (cloudmcp.Status, error) {
	return c.m.Status(ctx, id)
}

// Messages returns the latest messages, oldest first.
func (c *Cloud) Messages(ctx context.Context, id string, limit, maxChars int) ([]cloudmcp.Message, error) {
	return c.m.Messages(ctx, id, limit, maxChars)
}

// Model switches the session's model and optional reasoning effort.
func (c *Cloud) Model(ctx context.Context, id, model, effort string) (cloudmcp.ModelResult, error) {
	return c.m.Model(ctx, id, model, effort)
}
