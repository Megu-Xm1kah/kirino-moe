package cloudmcp

import "context"

// Orchestration types shared by the daemon's cloud MCP server and its stores.
// Frozen by docs/ORCH-CONTRACT.md (Phase 0): lanes implement against them,
// nobody edits this file without the orchestrator.

// ChatRecord is one orchestrated chat in the daemon's durable registry: the
// index and the parent/child tree over the harnesses' own transcripts.
type ChatRecord struct {
	ID        string `json:"id"`
	Agent     string `json:"agent"`
	Workspace string `json:"workspace,omitempty"`
	Parent    string `json:"parent,omitempty"`
	Title     string `json:"title,omitempty"`
	State     string `json:"state,omitempty"` // running | waiting | idle | error
	UpdatedAt int64  `json:"updated_at"`      // unix ms
	Model     string `json:"model,omitempty"`
}

// InboxEntry is one callback waiting for an orchestrator chat.
type InboxEntry struct {
	ID        string `json:"id"`
	ChatID    string `json:"chat_id"`
	Parent    string `json:"parent"`
	Kind      string `json:"kind"` // finished | waiting | error
	Summary   string `json:"summary"`
	CreatedAt int64  `json:"created_at"` // unix ms
	Acked     bool   `json:"acked"`
}

// ChatIndex is the durable index of cloud chats (*Registry implements it).
type ChatIndex interface {
	Upsert(rec ChatRecord) error
	Get(id string) (ChatRecord, bool)
	List() []ChatRecord
	Children(parent string) []ChatRecord
	Delete(id string) error
}

// MessageInbox is the durable queue of callbacks for orchestrator chats
// (*Inbox implements it).
type MessageInbox interface {
	Add(entry InboxEntry) (InboxEntry, error)
	List(parent string, includeAcked bool) []InboxEntry
	Unacked(parent string) []InboxEntry
	Ack(ids []string) (int, error)
}

// Stopper is implemented by harness adapters that can stop one chat's turn.
// It is optional on purpose: a harness without it reports that in
// cloud_chat_stop instead of failing the daemon.
type Stopper interface {
	Stop(ctx context.Context, id string) error
}

// HarnessLookup resolves an agent name to its harness adapter.
type HarnessLookup func(agent string) (Harness, bool)
