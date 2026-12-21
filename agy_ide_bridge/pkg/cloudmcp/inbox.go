package cloudmcp

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"io/fs"
	"os"
	"path/filepath"
	"sort"
	"sync"
	"time"
)

// Inbox is the daemon's durable queue of callbacks for orchestrator chats: one
// JSON file of InboxEntry records, loaded once and rewritten atomically on
// every change. It implements MessageInbox and is safe for concurrent use.
type Inbox struct {
	mu      sync.Mutex
	path    string
	entries []InboxEntry
}

// inboxFile is the on-disk inbox document. The object wrapper leaves room to
// grow the format without breaking existing files.
type inboxFile struct {
	Entries []InboxEntry `json:"entries"`
}

// OpenInbox loads the inbox stored at path. A missing file is an empty inbox;
// a file that is not a valid inbox document is an error naming the path.
func OpenInbox(path string) (*Inbox, error) {
	in := &Inbox{path: path, entries: []InboxEntry{}}
	raw, err := os.ReadFile(path)
	if err != nil {
		if errors.Is(err, fs.ErrNotExist) {
			return in, nil
		}
		return nil, fmt.Errorf("inbox: read %s: %w", path, err)
	}
	var f inboxFile
	if err := json.Unmarshal(raw, &f); err != nil {
		return nil, fmt.Errorf("inbox: %s: corrupt JSON: %w", path, err)
	}
	if f.Entries != nil {
		in.entries = f.Entries
	}
	return in, nil
}

// Add stores one callback and returns the stored entry. A missing ID is
// generated (cb_<unixnano>, with a counter suffix on collision) and a missing
// CreatedAt is set to now; an explicit ID or timestamp is kept as given. The
// stored entry always has Acked=false, and the inbox file is rewritten before
// Add returns: on a write error nothing is stored.
func (in *Inbox) Add(entry InboxEntry) (InboxEntry, error) {
	in.mu.Lock()
	defer in.mu.Unlock()
	if entry.ID == "" {
		entry.ID = in.nextIDLocked()
	}
	if entry.CreatedAt == 0 {
		entry.CreatedAt = inboxNowMillis()
	}
	entry.Acked = false
	in.entries = append(in.entries, entry)
	if err := in.saveLocked(); err != nil {
		in.entries = in.entries[:len(in.entries)-1]
		return InboxEntry{}, fmt.Errorf("inbox: %s: %w", in.path, err)
	}
	return entry, nil
}

// List returns the stored entries newest first, optionally filtered to one
// parent and to unacked entries. parent "" means every parent. The result is
// always a fresh slice, never nil.
func (in *Inbox) List(parent string, includeAcked bool) []InboxEntry {
	in.mu.Lock()
	entries := make([]InboxEntry, len(in.entries))
	copy(entries, in.entries)
	in.mu.Unlock()

	out := make([]InboxEntry, 0, len(entries))
	// Walk backwards so entries with an equal CreatedAt keep the newest-added
	// first, then sort by timestamp for entries added with explicit times.
	for i := len(entries) - 1; i >= 0; i-- {
		entry := entries[i]
		if parent != "" && entry.Parent != parent {
			continue
		}
		if !includeAcked && entry.Acked {
			continue
		}
		out = append(out, entry)
	}
	sort.SliceStable(out, func(i, j int) bool { return out[i].CreatedAt > out[j].CreatedAt })
	return out
}

// Unacked returns the not yet delivered entries newest first; parent "" means
// every parent.
func (in *Inbox) Unacked(parent string) []InboxEntry {
	return in.List(parent, false)
}

// Ack marks the given entries delivered and reports how many were newly
// marked. It is idempotent: already acked and unknown ids count nothing. The
// inbox file is only rewritten when something changed.
func (in *Inbox) Ack(ids []string) (int, error) {
	if len(ids) == 0 {
		return 0, nil
	}
	wanted := make(map[string]struct{}, len(ids))
	for _, id := range ids {
		wanted[id] = struct{}{}
	}

	in.mu.Lock()
	defer in.mu.Unlock()
	var changed []int
	for i := range in.entries {
		if _, ok := wanted[in.entries[i].ID]; !ok || in.entries[i].Acked {
			continue
		}
		in.entries[i].Acked = true
		changed = append(changed, i)
	}
	if len(changed) == 0 {
		return 0, nil
	}
	if err := in.saveLocked(); err != nil {
		for _, i := range changed {
			in.entries[i].Acked = false
		}
		return 0, fmt.Errorf("inbox: %s: %w", in.path, err)
	}
	return len(changed), nil
}

// nextIDLocked returns an unused cb_ id. The nanosecond timestamp keeps ids
// sortable and unique across restarts; the counter settles two Adds that land
// in the same nanosecond, or a clock that moved backwards onto an old id.
func (in *Inbox) nextIDLocked() string {
	base := time.Now().UnixNano()
	id := fmt.Sprintf("cb_%d", base)
	for n := 1; in.hasIDLocked(id); n++ {
		id = fmt.Sprintf("cb_%d_%d", base, n)
	}
	return id
}

func (in *Inbox) hasIDLocked(id string) bool {
	for i := range in.entries {
		if in.entries[i].ID == id {
			return true
		}
	}
	return false
}

// saveLocked rewrites the inbox file atomically; the caller holds in.mu.
func (in *Inbox) saveLocked() error {
	entries := in.entries
	if entries == nil {
		entries = []InboxEntry{}
	}
	data, err := json.MarshalIndent(inboxFile{Entries: entries}, "", "  ")
	if err != nil {
		return err
	}
	return inboxWriteAtomic(in.path, append(data, '\n'))
}

// inboxWriteAtomic replaces path with data in one step: a temp file in the
// same directory is written, synced and renamed over path, so a reader or a
// crash never sees a half-written inbox.
func inboxWriteAtomic(path string, data []byte) error {
	dir := filepath.Dir(path)
	if err := os.MkdirAll(dir, 0o700); err != nil {
		return err
	}
	tmp, err := os.CreateTemp(dir, ".inbox-*.tmp")
	if err != nil {
		return err
	}
	tmpName := tmp.Name()
	defer os.Remove(tmpName) // no-op after a successful rename
	if _, err := tmp.Write(data); err != nil {
		tmp.Close()
		return err
	}
	if err := tmp.Sync(); err != nil {
		tmp.Close()
		return err
	}
	if err := tmp.Close(); err != nil {
		return err
	}
	return os.Rename(tmpName, path)
}

func inboxNowMillis() int64 { return time.Now().UnixMilli() }

// inboxInterval clamps a caller-provided loop period to something usable.
func inboxInterval(every time.Duration) time.Duration {
	if every <= 0 {
		return time.Second
	}
	return every
}

// inboxSleep waits d or until ctx is done, reporting whether the wait finished.
func inboxSleep(ctx context.Context, d time.Duration) bool {
	timer := time.NewTimer(d)
	defer timer.Stop()
	select {
	case <-timer.C:
		return true
	case <-ctx.Done():
		return false
	}
}

// callbackState is the per-entry bookkeeping of one RunCallbacks loop:
// attempts and retryAt implement the small backoff, sent remembers entries
// whose prompt reached the parent but whose ack did not, so a slow disk can
// never make the callback prompt twice.
type callbackState struct {
	attempts map[string]int
	retryAt  map[string]time.Time
	sent     map[string]bool
}

// RunCallbacks delivers inbox callbacks into their parent orchestrator chats
// until ctx is done. Each pass reads the unacked entries, resolves the parent's
// harness and prompts the parent only while it is idle, then acks the entry.
// Busy parents, unknown records or harnesses and prompt errors stay unacked and
// are retried later with a small per-entry backoff.
func RunCallbacks(ctx context.Context, index ChatIndex, inbox MessageInbox, lookup HarnessLookup, every time.Duration) {
	if index == nil || inbox == nil || lookup == nil {
		return
	}
	every = inboxInterval(every)
	state := &callbackState{
		attempts: make(map[string]int),
		retryAt:  make(map[string]time.Time),
		sent:     make(map[string]bool),
	}
	for {
		if ctx.Err() != nil {
			return
		}
		runCallbacksPass(ctx, index, inbox, lookup, every, state)
		if !inboxSleep(ctx, every) {
			return
		}
	}
}

// runCallbacksPass delivers what it can in one pass over the unacked entries.
func runCallbacksPass(ctx context.Context, index ChatIndex, inbox MessageInbox, lookup HarnessLookup, every time.Duration, state *callbackState) {
	pending := inbox.Unacked("")
	state.prune(pending)
	// The inbox lists newest first, but callbacks are a queue: deliver the
	// oldest entry first so a conversation is replayed in order.
	sort.SliceStable(pending, func(i, j int) bool { return pending[i].CreatedAt < pending[j].CreatedAt })

	now := time.Now()
	prompted := make(map[string]bool) // parents already prompted this pass
	for _, entry := range pending {
		if ctx.Err() != nil {
			return
		}
		if at, ok := state.retryAt[entry.ID]; ok && now.Before(at) {
			continue
		}
		if state.sent[entry.ID] {
			// The prompt is already delivered; only the ack is missing.
			state.ack(inbox, entry.ID)
			continue
		}
		rec, ok := index.Get(entry.Parent)
		if !ok {
			state.fail(entry.ID, every)
			continue
		}
		h, ok := lookup(rec.Agent)
		if !ok || h == nil {
			state.fail(entry.ID, every)
			continue
		}
		if prompted[rec.ID] {
			continue
		}
		st, err := h.Status(ctx, rec.ID)
		if err != nil {
			state.fail(entry.ID, every)
			continue
		}
		if st.State != "idle" {
			state.fail(entry.ID, every)
			continue
		}
		agent := ""
		if child, ok := index.Get(entry.ChatID); ok {
			agent = child.Agent
		}
		if err := h.Prompt(ctx, rec.ID, callbackText(entry, agent)); err != nil {
			state.fail(entry.ID, every)
			continue
		}
		prompted[rec.ID] = true
		state.sent[entry.ID] = true
		state.ack(inbox, entry.ID)
	}
}

// callbackText is the prompt injected into a parent chat for one callback.
func callbackText(e InboxEntry, agent string) string {
	return "[kirino callback] " + e.Kind + ": " + e.Summary + "\nchat: " + e.ChatID + "\nagent: " + agent
}

// fail records one unsuccessful attempt and backs the entry off.
func (s *callbackState) fail(id string, every time.Duration) {
	s.attempts[id]++
	s.retryAt[id] = time.Now().Add(inboxRetryDelay(every, s.attempts[id]))
}

// ack clears an entry's bookkeeping once the inbox accepted the ack. On error
// the entry stays in sent: the next pass retries the ack, never the prompt.
func (s *callbackState) ack(inbox MessageInbox, id string) {
	if _, err := inbox.Ack([]string{id}); err != nil {
		return
	}
	delete(s.sent, id)
	delete(s.attempts, id)
	delete(s.retryAt, id)
}

// prune drops bookkeeping for entries that are no longer pending, so a
// long-running loop does not grow with every callback ever seen.
func (s *callbackState) prune(pending []InboxEntry) {
	keep := make(map[string]struct{}, len(pending))
	for _, entry := range pending {
		keep[entry.ID] = struct{}{}
	}
	for id := range s.attempts {
		if _, ok := keep[id]; !ok {
			delete(s.attempts, id)
			delete(s.retryAt, id)
		}
	}
	for id := range s.sent {
		if _, ok := keep[id]; !ok {
			delete(s.sent, id)
		}
	}
}

// inboxRetryDelay is the exponential backoff of one failing entry: every,
// 2*every, 4*every, then capped at 8*every.
func inboxRetryDelay(every time.Duration, failures int) time.Duration {
	shift := failures - 1
	if shift < 0 {
		shift = 0
	}
	if shift > 3 {
		shift = 3
	}
	return every * time.Duration(1<<shift)
}

// TrackStates keeps the registry in step with the harnesses until ctx is done.
// Each pass polls every running or waiting chat, stores its new state, and when
// a chat settles to idle or error queues exactly one callback for its parent.
func TrackStates(ctx context.Context, index ChatIndex, inbox MessageInbox, lookup HarnessLookup, every time.Duration) {
	if index == nil || inbox == nil || lookup == nil {
		return
	}
	every = inboxInterval(every)
	settled := make(map[string]bool) // chat id + "|" + settled state, queued once
	for {
		if ctx.Err() != nil {
			return
		}
		runTrackStatesPass(ctx, index, inbox, lookup, settled)
		if !inboxSleep(ctx, every) {
			return
		}
	}
}

// runTrackStatesPass polls and updates the chats that are still in flight.
func runTrackStatesPass(ctx context.Context, index ChatIndex, inbox MessageInbox, lookup HarnessLookup, settled map[string]bool) {
	for _, rec := range index.List() {
		if ctx.Err() != nil {
			return
		}
		if rec.State != "running" && rec.State != "waiting" {
			continue
		}
		h, ok := lookup(rec.Agent)
		if !ok || h == nil {
			continue
		}
		st, err := h.Status(ctx, rec.ID)
		if err != nil {
			continue
		}
		switch st.State {
		case "running", "waiting", "idle", "error":
		default:
			// Empty or unknown: keep the record as it is and poll again.
			continue
		}

		// Queue the settle callback before recording the settled state: if
		// the inbox write fails, the record stays running and is retried
		// instead of losing the callback.
		if (st.State == "idle" || st.State == "error") && rec.Parent != "" {
			key := rec.ID + "|" + st.State
			if !settled[key] {
				kind := "finished"
				if st.State == "error" {
					kind = "error"
				}
				entry := InboxEntry{
					ChatID:  rec.ID,
					Parent:  rec.Parent,
					Kind:    kind,
					Summary: inboxSettleSummary(rec, st.State),
				}
				if _, err := inbox.Add(entry); err != nil {
					continue
				}
				settled[key] = true
			}
		}

		updated := rec
		updated.State = st.State
		updated.UpdatedAt = inboxNowMillis()
		if err := index.Upsert(updated); err != nil {
			continue
		}
	}
}

// inboxSettleSummary is the short human line of a settle callback.
func inboxSettleSummary(rec ChatRecord, state string) string {
	title := rec.Title
	if title == "" {
		title = rec.ID
	}
	return title + ": " + state
}
