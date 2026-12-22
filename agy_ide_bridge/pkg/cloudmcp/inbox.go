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
	"strings"
	"sync"
	"time"
)

// Inbox is the daemon's durable queue of callbacks for orchestrator chats: one
// JSON file of InboxEntry records, loaded once and rewritten atomically on
// every change. It implements MessageInbox and is safe for concurrent use.
//
// Acked entries are kept as history, but only the newest inboxMaxAcked of them:
// Add prunes older acked entries, so the file cannot grow forever.
type Inbox struct {
	mu      sync.Mutex
	path    string
	entries []InboxEntry
}

// inboxMaxAcked caps the acked history kept in the inbox file. It is a var so
// tests can shrink it.
var inboxMaxAcked = 1000

// inboxFile is the on-disk inbox document. The object wrapper leaves room to
// grow the format without breaking existing files.
type inboxFile struct {
	Entries []InboxEntry `json:"entries"`
}

// OpenInbox loads the inbox stored at path. A missing file is an empty inbox;
// a file that is not a valid inbox document is an error naming the path.
func OpenInbox(path string) (*Inbox, error) {
	if path == "" {
		return nil, errors.New("inbox: empty path")
	}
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
	// Keep the pre-add entries for rollback: pruning below rewrites the slice
	// in place, so trimming the appended entry would not restore it.
	before := append([]InboxEntry(nil), in.entries...)
	in.entries = append(in.entries, entry)
	in.pruneAckedLocked()
	if err := in.saveLocked(); err != nil {
		in.entries = before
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

// pruneAckedLocked drops the oldest acked entries beyond inboxMaxAcked, so
// the history cap bounds the file. Unacked entries are never dropped.
func (in *Inbox) pruneAckedLocked() {
	kept := 0
	for i := len(in.entries) - 1; i >= 0; i-- {
		if !in.entries[i].Acked {
			continue
		}
		kept++
		if kept > inboxMaxAcked {
			in.entries = append(in.entries[:i], in.entries[i+1:]...)
		}
	}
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
	if err := os.Rename(tmpName, path); err != nil {
		return err
	}
	// Sync the directory too: the rename itself must survive a crash, not
	// just the file contents.
	dirHandle, err := os.Open(dir)
	if err != nil {
		return err
	}
	defer dirHandle.Close()
	return dirHandle.Sync()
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
// are retried later with a small per-entry backoff. A successful prompt marks
// the parent record running, so TrackStates can follow the callback turn too.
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
	// The inbox lists newest first, but callbacks are a queue. Reverse back to
	// insertion order, then sort by time: equal timestamps stay FIFO.
	for i, j := 0, len(pending)-1; i < j; i, j = i+1, j-1 {
		pending[i], pending[j] = pending[j], pending[i]
	}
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
		child := ChatRecord{ID: entry.ChatID}
		if c, ok := index.Get(entry.ChatID); ok {
			child = c
		}
		waitingOn := ""
		if callbackStatus(child, entry.Kind) == "waiting" {
			if ch, ok := lookup(child.Agent); ok && ch != nil {
				if cst, err := ch.Status(ctx, child.ID); err == nil {
					waitingOn = cst.WaitingOn
				}
			}
		}
		if err := h.Prompt(ctx, rec.ID, callbackText(entry, child, waitingOn)); err != nil {
			state.fail(entry.ID, every)
			continue
		}
		prompted[rec.ID] = true
		state.sent[entry.ID] = true
		// The callback starts a turn in the parent: record it as running so
		// TrackStates can follow that turn and report its own settle upward.
		if parent, ok := index.Get(rec.ID); ok && parent.State != "running" {
			parent.State = "running"
			parent.UpdatedAt = inboxNowMillis()
			_ = index.Upsert(parent)
		}
		state.ack(inbox, entry.ID)
	}
}

// callbackText is the prompt injected into a parent chat for one callback. It
// mirrors the phone's callback structure exactly, as ChatMcp.callbackPrompt
// writes it and AgentPromptView parses it:
//
//	[from <agent> chat <id>] [callback] settled: <title>
//	chat: <id>
//	status: <state>
//	waiting: <waiting_on>
//	Details: chat_status with id <id>; continue: chat_prompt with id <id>.
//
// The waiting line only appears for a waiting child, and the optional
// "latest reply:" line is never written: the daemon has no reply text here and
// must not fake one.
func callbackText(e InboxEntry, child ChatRecord, waitingOn string) string {
	chatID := child.ID
	if chatID == "" {
		chatID = e.ChatID
	}
	title := strings.Join(strings.Fields(child.Title), " ")
	if title == "" {
		title = chatID
	}
	status := callbackStatus(child, e.Kind)
	var b strings.Builder
	b.WriteString("[from " + callbackAgent(child, chatID) + " chat " + chatID + "] [callback] settled: " + title)
	b.WriteString("\nchat: " + chatID)
	b.WriteString("\nstatus: " + status)
	if status == "waiting" {
		if reason := callbackWaitingOn(waitingOn); reason != "" {
			b.WriteString("\nwaiting: " + reason)
		}
	}
	b.WriteString("\nDetails: chat_status with id " + chatID + "; continue: chat_prompt with id " + chatID + ".")
	return b.String()
}

// callbackStatus is the status line of a callback: the child record's state
// when it has one, else what the entry kind says happened to the chat.
func callbackStatus(child ChatRecord, kind string) string {
	if child.State != "" {
		return child.State
	}
	switch kind {
	case "finished":
		return "idle"
	case "error":
		return "error"
	case "waiting":
		return "waiting"
	default:
		return kind
	}
}

// callbackHarnesses are the sender tokens the phone's callback parser knows
// (AgentPromptView.HARNESS_NAMES). Anything else renders as a plain message.
var callbackHarnesses = map[string]bool{
	"agy": true, "codex": true, "opencode": true, "claude": true, "dsh": true, "fx": true,
}

// callbackAgent is the harness token of the sender tag: the child's recorded
// agent when the phone knows it, else inferred from the chat id the way
// ChatMcp.agentOfId does it. The last resort is a token the phone knows, so a
// callback always renders as one.
func callbackAgent(child ChatRecord, chatID string) string {
	agent := strings.ToLower(strings.TrimSpace(child.Agent))
	if agent == "antigravity" {
		agent = "agy"
	}
	if callbackHarnesses[agent] {
		return agent
	}
	id := strings.ToLower(chatID)
	switch {
	case strings.HasPrefix(id, "ses_"):
		return "opencode"
	case strings.HasPrefix(id, "thr_"):
		return "codex"
	case strings.HasPrefix(id, "agent-"):
		return "claude"
	case strings.HasPrefix(id, "dsh_"), strings.HasPrefix(id, "session-"):
		return "dsh"
	case strings.HasPrefix(id, "fxl_"):
		return "fx"
	case callbackUUID(id):
		return "codex"
	}
	return "opencode"
}

// callbackUUID mirrors the phone's loose UUID rule for an unlisted chat:
// exactly 36 characters of hex digits and dashes.
func callbackUUID(id string) bool {
	if len(id) != 36 {
		return false
	}
	for _, r := range id {
		if (r < '0' || r > '9') && (r < 'a' || r > 'f') && r != '-' {
			return false
		}
	}
	return true
}

// callbackWaitingOn is the waiting reason as one short line: whitespace is
// flattened (a lone \r separates lines for the phone) and the result is capped
// like the phone's take(300), in UTF-16 code units and never mid surrogate pair.
func callbackWaitingOn(waitingOn string) string {
	line := strings.Join(strings.Fields(waitingOn), " ")
	return strings.TrimSpace(callbackCapUTF16(line, 300))
}

// callbackCapUTF16 returns s cut to at most n UTF-16 code units, backing off so
// a surrogate pair is never split (Kotlin's String.take counts UTF-16 units).
func callbackCapUTF16(s string, n int) string {
	units := 0
	for i, r := range s {
		width := 1
		if r > 0xFFFF {
			width = 2
		}
		if units+width > n {
			return s[:i]
		}
		units += width
	}
	return s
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
// Each pass polls every running or waiting chat and stores its new state only
// when it actually changed. When a chat settles to idle or error, exactly one
// callback is queued for its parent: a settle is remembered per chat and state
// and forgotten once the chat is seen running or waiting again, so every turn
// reports once, and an entry already queued for the same chat and kind is
// adopted instead of duplicated (a crash between the two writes).
func TrackStates(ctx context.Context, index ChatIndex, inbox MessageInbox, lookup HarnessLookup, every time.Duration) {
	if index == nil || inbox == nil || lookup == nil {
		return
	}
	every = inboxInterval(every)
	settled := make(map[string]bool) // chat id + "|" + settled state, queued once per turn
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

		if st.State == "running" || st.State == "waiting" {
			// The chat is live again (a new turn or a retry): the next settle
			// is a new event and must be queued again.
			delete(settled, rec.ID+"|idle")
			delete(settled, rec.ID+"|error")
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
				if hasQueuedCallback(inbox, rec.Parent, rec.ID, kind) {
					// A crash between the inbox write and the registry write
					// leaves the entry queued with the record still running:
					// adopt it instead of queueing the settle twice.
					settled[key] = true
				} else {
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
		}

		if st.State == rec.State {
			// Nothing changed: do not touch the registry, so UpdatedAt keeps
			// meaning "last change" and an idle poll costs no fsync.
			continue
		}
		// Re-read right before the write: a concurrent prompt or status
		// refresh may have moved the record on since List returned it.
		current, ok := index.Get(rec.ID)
		if !ok || current != rec {
			continue
		}
		updated := rec
		updated.State = st.State
		updated.UpdatedAt = inboxNowMillis()
		if err := index.Upsert(updated); err != nil {
			continue
		}
	}
}

// hasQueuedCallback reports whether an unacked entry for the same child and
// kind already waits for the parent, i.e. the settle is already in the inbox.
func hasQueuedCallback(inbox MessageInbox, parent, chatID, kind string) bool {
	for _, entry := range inbox.Unacked(parent) {
		if entry.ChatID == chatID && entry.Kind == kind {
			return true
		}
	}
	return false
}

// inboxSettleSummary is the short human line of a settle callback.
func inboxSettleSummary(rec ChatRecord, state string) string {
	title := rec.Title
	if title == "" {
		title = rec.ID
	}
	return title + ": " + state
}
