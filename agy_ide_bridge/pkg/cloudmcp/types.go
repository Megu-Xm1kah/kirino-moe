// Package cloudmcp serves the native /mcp/cloud MCP endpoint inside dsh-bridge:
// a small JSON-RPC MCP server (initialize, ping, tools/list, tools/call) whose
// tools let the harnesses on this host orchestrate each other over loopback,
// without the phone relay.
//
// The server is harness-agnostic. Each harness (opencode, codex, dsh, agy,
// claude) supplies a Harness adapter; the server owns the MCP framing, tool
// schemas, dispatch and the bounded wait loop.
package cloudmcp

import "context"

// Harness adapts one local harness to the cloud_chat_* MCP tools.
// Implementations must be safe for concurrent use.
type Harness interface {
	// Name is the agent name used in tool arguments: "opencode", "codex",
	// "dsh", "agy" or "claude".
	Name() string
	// List returns every session on this host, newest first.
	List(ctx context.Context) ([]Session, error)
	// New creates a session and returns it.
	New(ctx context.Context, p NewParams) (Session, error)
	// Prompt sends text into a session. Waiting for it to settle is the
	// server's job (Status is polled), not the adapter's.
	Prompt(ctx context.Context, id, text string) error
	// Status reports the session's state and, while waiting, what it waits on.
	Status(ctx context.Context, id string) (Status, error)
	// Messages returns the latest messages, oldest first (newest last).
	Messages(ctx context.Context, id string, limit, maxChars int) ([]Message, error)
	// Model switches the session's model and optional reasoning effort.
	Model(ctx context.Context, id, model, effort string) (ModelResult, error)
}

// Session is one chat on a harness.
type Session struct {
	ID        string `json:"id"`
	Agent     string `json:"agent"`
	Parent    string `json:"parent,omitempty"` // parent chat id when the harness knows it
	Title     string `json:"title,omitempty"`
	Directory string `json:"directory,omitempty"`
	Model     string `json:"model,omitempty"`
	Effort    string `json:"effort,omitempty"`
	UpdatedAt int64  `json:"updated_at,omitempty"` // unix ms
}

// NewParams are the optional arguments of cloud_chat_new.
type NewParams struct {
	Workspace string `json:"workspace,omitempty"`
	Model     string `json:"model,omitempty"`
	Effort    string `json:"effort,omitempty"`
	Title     string `json:"title,omitempty"`
	Parent    string `json:"parent,omitempty"`
}

// Status is one session's state. State is "running", "waiting", "idle" or "error";
// WaitingOn and Options describe an approval or question while State is "waiting".
type Status struct {
	Session
	State        string   `json:"state"`
	WaitingOn    string   `json:"waiting_on,omitempty"`
	Options      []string `json:"options,omitempty"`
	ContextUsed  int64    `json:"context_used,omitempty"`
	ContextLimit int64    `json:"context_limit,omitempty"`
}

// Message is one transcript entry, text only.
type Message struct {
	Role string `json:"role"`
	Text string `json:"text"`
	Time int64  `json:"time,omitempty"` // unix ms
}

// ModelResult reports a model switch.
type ModelResult struct {
	ID     string `json:"id"`
	Model  string `json:"model"`
	Effort string `json:"effort,omitempty"`
}
