package fx

// The cloud MCP adapter for fx. The fx bridge is a per-connection ACP relay
// (bridge.go): it starts one fx-ds per app WebSocket, forwards frames both
// ways, and keeps no session index, transcript or per-chat handle. Nothing an
// orchestrator addresses a chat by therefore exists on this side, so every
// operation reports the contract's "unsupported" error instead of hanging or
// failing the daemon. When the bridge grows a durable fx chat store, this
// adapter maps onto it.

import (
	"context"
	"fmt"

	"gemini-server/pkg/cloudmcp"
)

// cloudAgentName is this harness's name in cloud_chat_* arguments.
const cloudAgentName = "fx"

// OrchCloud is fx's cloudmcp.Harness. It holds the manager so a future
// primitive can be reached, and answers that nothing is addressable today.
type OrchCloud struct {
	m *Manager
}

var _ cloudmcp.Harness = (*OrchCloud)(nil)

// NewOrchCloud returns the fx adapter of the cloud MCP endpoint.
func NewOrchCloud(m *Manager) *OrchCloud { return &OrchCloud{m: m} }

// Name is the agent name used in tool arguments.
func (c *OrchCloud) Name() string { return cloudAgentName }

// unsupported is the contract's error for a harness feature that does not
// exist: it says what and why, and never waits.
func (c *OrchCloud) unsupported(what string) error {
	return fmt.Errorf("unsupported: fx cannot %s: the fx bridge relays one ACP connection at a time and keeps no chat index, transcript or handle", what)
}

// List cannot list chats: fx sessions exist only while an app connection is open, without a bridge-side id.
func (c *OrchCloud) List(ctx context.Context) ([]cloudmcp.Session, error) {
	return nil, c.unsupported("list chats")
}

// New cannot create a chat: one needs an app WebSocket to relay to.
func (c *OrchCloud) New(ctx context.Context, p cloudmcp.NewParams) (cloudmcp.Session, error) {
	return cloudmcp.Session{}, c.unsupported("create chats")
}

// Prompt cannot address a chat: the bridge keeps no handle to write a frame to.
func (c *OrchCloud) Prompt(ctx context.Context, id, text string) error {
	return c.unsupported("prompt chats")
}

// Status cannot read a chat: the bridge forwards ACP frames without keeping their state.
func (c *OrchCloud) Status(ctx context.Context, id string) (cloudmcp.Status, error) {
	return cloudmcp.Status{}, c.unsupported("read chat status")
}

// Messages cannot read a chat: fx transcripts live in the app, not in the bridge.
func (c *OrchCloud) Messages(ctx context.Context, id string, limit, maxChars int) ([]cloudmcp.Message, error) {
	return nil, c.unsupported("read chat messages")
}

// Model cannot switch a chat's model: there is no chat to address.
func (c *OrchCloud) Model(ctx context.Context, id, model, effort string) (cloudmcp.ModelResult, error) {
	return cloudmcp.ModelResult{}, c.unsupported("switch chat models")
}
