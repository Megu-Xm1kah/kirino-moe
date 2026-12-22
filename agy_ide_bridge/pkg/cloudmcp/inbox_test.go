package cloudmcp

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"os"
	"path/filepath"
	"sort"
	"strings"
	"sync"
	"sync/atomic"
	"testing"
	"time"
)

// --- fakes -----------------------------------------------------------------

// inboxTestIndex is an in-memory ChatIndex for the callback and tracking tests.
type inboxTestIndex struct {
	mu   sync.Mutex
	recs map[string]ChatRecord
}

func newInboxTestIndex(recs ...ChatRecord) *inboxTestIndex {
	ix := &inboxTestIndex{recs: make(map[string]ChatRecord, len(recs))}
	for _, rec := range recs {
		ix.recs[rec.ID] = rec
	}
	return ix
}

func (ix *inboxTestIndex) Upsert(rec ChatRecord) error {
	ix.mu.Lock()
	defer ix.mu.Unlock()
	ix.recs[rec.ID] = rec
	return nil
}

func (ix *inboxTestIndex) Get(id string) (ChatRecord, bool) {
	ix.mu.Lock()
	defer ix.mu.Unlock()
	rec, ok := ix.recs[id]
	return rec, ok
}

func (ix *inboxTestIndex) List() []ChatRecord {
	ix.mu.Lock()
	out := make([]ChatRecord, 0, len(ix.recs))
	for _, rec := range ix.recs {
		out = append(out, rec)
	}
	ix.mu.Unlock()
	sort.Slice(out, func(i, j int) bool { return out[i].ID < out[j].ID })
	return out
}

func (ix *inboxTestIndex) Children(parent string) []ChatRecord {
	var out []ChatRecord
	for _, rec := range ix.List() {
		if rec.Parent == parent {
			out = append(out, rec)
		}
	}
	return out
}

func (ix *inboxTestIndex) Delete(id string) error {
	ix.mu.Lock()
	defer ix.mu.Unlock()
	delete(ix.recs, id)
	return nil
}

// inboxTestHarness is a Harness whose Status and Prompt behavior each test sets.
type inboxTestHarness struct {
	agent string

	mu          sync.Mutex
	statusFn    func(id string) (Status, error)
	promptFn    func(id, text string) error
	prompts     []string
	statusCalls int
}

func (h *inboxTestHarness) Name() string { return h.agent }

func (h *inboxTestHarness) List(context.Context) ([]Session, error) { return nil, nil }

func (h *inboxTestHarness) New(context.Context, NewParams) (Session, error) {
	return Session{ID: "new-1", Agent: h.agent}, nil
}

func (h *inboxTestHarness) Prompt(_ context.Context, id, text string) error {
	h.mu.Lock()
	h.prompts = append(h.prompts, text)
	fn := h.promptFn
	h.mu.Unlock()
	if fn != nil {
		return fn(id, text)
	}
	return nil
}

func (h *inboxTestHarness) Status(_ context.Context, id string) (Status, error) {
	h.mu.Lock()
	h.statusCalls++
	fn := h.statusFn
	h.mu.Unlock()
	if fn != nil {
		return fn(id)
	}
	return Status{Session: Session{ID: id, Agent: h.agent}, State: "idle"}, nil
}

func (h *inboxTestHarness) Messages(context.Context, string, int, int) ([]Message, error) {
	return nil, nil
}

func (h *inboxTestHarness) Model(_ context.Context, id, model, effort string) (ModelResult, error) {
	return ModelResult{ID: id, Model: model, Effort: effort}, nil
}

func (h *inboxTestHarness) setStatusFn(fn func(id string) (Status, error)) {
	h.mu.Lock()
	defer h.mu.Unlock()
	h.statusFn = fn
}

func (h *inboxTestHarness) setPromptFn(fn func(id, text string) error) {
	h.mu.Lock()
	defer h.mu.Unlock()
	h.promptFn = fn
}

func (h *inboxTestHarness) promptTexts() []string {
	h.mu.Lock()
	defer h.mu.Unlock()
	out := make([]string, len(h.prompts))
	copy(out, h.prompts)
	return out
}

func (h *inboxTestHarness) promptCount() int {
	h.mu.Lock()
	defer h.mu.Unlock()
	return len(h.prompts)
}

func (h *inboxTestHarness) statusCount() int {
	h.mu.Lock()
	defer h.mu.Unlock()
	return h.statusCalls
}

// inboxRacingIndex changes a record right after List returned it, i.e. between
// TrackStates' read and its write.
type inboxRacingIndex struct {
	*inboxTestIndex
	once      sync.Once
	afterList func()
}

func (ix *inboxRacingIndex) List() []ChatRecord {
	recs := ix.inboxTestIndex.List()
	ix.once.Do(ix.afterList)
	return recs
}

// inboxTestAckFailer wraps a real Inbox and fails the first n acks.
type inboxTestAckFailer struct {
	*Inbox
	mu    sync.Mutex
	fails int
	acks  int
}

func (f *inboxTestAckFailer) Ack(ids []string) (int, error) {
	f.mu.Lock()
	f.acks++
	fail := f.fails > 0
	if fail {
		f.fails--
	}
	f.mu.Unlock()
	if fail {
		return 0, errors.New("injected ack failure")
	}
	return f.Inbox.Ack(ids)
}

func (f *inboxTestAckFailer) ackCount() int {
	f.mu.Lock()
	defer f.mu.Unlock()
	return f.acks
}

// inboxTestAddFailer wraps a real Inbox and fails the first n adds.
type inboxTestAddFailer struct {
	*Inbox
	mu    sync.Mutex
	fails int
	adds  int
}

func (f *inboxTestAddFailer) Add(entry InboxEntry) (InboxEntry, error) {
	f.mu.Lock()
	f.adds++
	fail := f.fails > 0
	if fail {
		f.fails--
	}
	f.mu.Unlock()
	if fail {
		return InboxEntry{}, errors.New("injected add failure")
	}
	return f.Inbox.Add(entry)
}

func (f *inboxTestAddFailer) addCount() int {
	f.mu.Lock()
	defer f.mu.Unlock()
	return f.adds
}

// --- helpers ---------------------------------------------------------------

func mustOpenInbox(t *testing.T, path string) *Inbox {
	t.Helper()
	in, err := OpenInbox(path)
	if err != nil {
		t.Fatalf("OpenInbox(%s): %v", path, err)
	}
	return in
}

func inboxTestLookup(harnesses ...Harness) HarnessLookup {
	byAgent := make(map[string]Harness, len(harnesses))
	for _, h := range harnesses {
		byAgent[h.Name()] = h
	}
	return func(agent string) (Harness, bool) {
		h, ok := byAgent[agent]
		return h, ok
	}
}

// inboxRun runs a background loop and stops it at test cleanup.
func inboxRun(t *testing.T, fn func(ctx context.Context)) {
	t.Helper()
	ctx, cancel := context.WithCancel(context.Background())
	done := make(chan struct{})
	go func() {
		defer close(done)
		fn(ctx)
	}()
	t.Cleanup(func() {
		cancel()
		select {
		case <-done:
		case <-time.After(5 * time.Second):
			t.Error("background loop did not stop after cancel")
		}
	})
}

// inboxEventually waits for cond to hold, polling quickly.
func inboxEventually(t *testing.T, timeout time.Duration, what string, cond func() bool) {
	t.Helper()
	deadline := time.Now().Add(timeout)
	for time.Now().Before(deadline) {
		if cond() {
			return
		}
		time.Sleep(2 * time.Millisecond)
	}
	t.Fatalf("timed out after %s waiting for %s", timeout, what)
}

// --- inbox store tests -----------------------------------------------------

func TestInboxAddListAck(t *testing.T) {
	in := mustOpenInbox(t, filepath.Join(t.TempDir(), "inbox.json"))

	got, err := in.Add(InboxEntry{ChatID: "ses_child", Parent: "ses_parent", Kind: "finished", Summary: "done", Acked: true})
	if err != nil {
		t.Fatalf("Add: %v", err)
	}
	if !strings.HasPrefix(got.ID, "cb_") {
		t.Errorf("generated id = %q, want cb_ prefix", got.ID)
	}
	if got.CreatedAt == 0 {
		t.Error("CreatedAt was not filled")
	}
	if got.Acked {
		t.Error("Add stored Acked=true, want false")
	}

	list := in.List("", true)
	if len(list) != 1 || list[0] != got {
		t.Fatalf("List = %+v, want the stored entry %+v", list, got)
	}
	if unacked := in.Unacked(""); len(unacked) != 1 {
		t.Fatalf("Unacked = %d entries, want 1", len(unacked))
	}

	n, err := in.Ack([]string{got.ID})
	if err != nil || n != 1 {
		t.Fatalf("Ack = %d, %v; want 1, nil", n, err)
	}
	n, err = in.Ack([]string{got.ID, "cb_unknown"})
	if err != nil || n != 0 {
		t.Fatalf("second Ack = %d, %v; want 0, nil (idempotent)", n, err)
	}
	if unacked := in.Unacked(""); len(unacked) != 0 {
		t.Fatalf("Unacked after ack = %d entries, want 0", len(unacked))
	}
	if all := in.List("", true); len(all) != 1 || !all[0].Acked {
		t.Fatalf("List after ack = %+v, want one acked entry", all)
	}
}

func TestInboxReopen(t *testing.T) {
	path := filepath.Join(t.TempDir(), "inbox.json")
	in := mustOpenInbox(t, path)
	a, err := in.Add(InboxEntry{ChatID: "a", Parent: "p1"})
	if err != nil {
		t.Fatal(err)
	}
	b, err := in.Add(InboxEntry{ChatID: "b", Parent: "p1"})
	if err != nil {
		t.Fatal(err)
	}
	if _, err := in.Ack([]string{a.ID}); err != nil {
		t.Fatal(err)
	}

	reopened := mustOpenInbox(t, path)
	all := reopened.List("p1", true)
	if len(all) != 2 {
		t.Fatalf("after reopen List = %d entries, want 2", len(all))
	}
	acked := map[string]bool{}
	for _, entry := range all {
		acked[entry.ID] = entry.Acked
	}
	if !acked[a.ID] {
		t.Errorf("entry %s lost its ack across reopen", a.ID)
	}
	if acked[b.ID] {
		t.Errorf("entry %s came back acked", b.ID)
	}
	if unacked := reopened.Unacked("p1"); len(unacked) != 1 || unacked[0].ID != b.ID {
		t.Fatalf("Unacked after reopen = %+v, want only %s", unacked, b.ID)
	}
}

func TestInboxMissingFile(t *testing.T) {
	in, err := OpenInbox(filepath.Join(t.TempDir(), "does-not-exist.json"))
	if err != nil {
		t.Fatalf("OpenInbox(missing): %v", err)
	}
	if list := in.List("", true); list == nil || len(list) != 0 {
		t.Fatalf("List on empty inbox = %#v, want empty non-nil slice", list)
	}
}

func TestInboxCorruptFile(t *testing.T) {
	path := filepath.Join(t.TempDir(), "inbox.json")
	if err := os.WriteFile(path, []byte("{not json"), 0o600); err != nil {
		t.Fatal(err)
	}
	_, err := OpenInbox(path)
	if err == nil {
		t.Fatal("OpenInbox(corrupt) = nil error")
	}
	if !strings.Contains(err.Error(), path) {
		t.Fatalf("error %q does not name the path %q", err, path)
	}
}

func TestInboxAtomicFile(t *testing.T) {
	dir := t.TempDir()
	path := filepath.Join(dir, "inbox.json")
	in := mustOpenInbox(t, path)
	first, err := in.Add(InboxEntry{ChatID: "a", Parent: "p"})
	if err != nil {
		t.Fatal(err)
	}
	if _, err := in.Ack([]string{first.ID}); err != nil {
		t.Fatal(err)
	}
	if _, err := in.Add(InboxEntry{ChatID: "b", Parent: "p"}); err != nil {
		t.Fatal(err)
	}

	names, err := os.ReadDir(dir)
	if err != nil {
		t.Fatal(err)
	}
	if len(names) != 1 || names[0].Name() != "inbox.json" {
		got := make([]string, len(names))
		for i, n := range names {
			got[i] = n.Name()
		}
		t.Fatalf("directory holds %v, want only inbox.json (no temp leftovers)", got)
	}

	raw, err := os.ReadFile(path)
	if err != nil {
		t.Fatal(err)
	}
	var f inboxFile
	if err := json.Unmarshal(raw, &f); err != nil {
		t.Fatalf("inbox file is not valid JSON: %v\n%s", err, raw)
	}
	if len(f.Entries) != 2 || !f.Entries[0].Acked || f.Entries[1].Acked {
		t.Fatalf("inbox file entries = %+v, want first acked and second unacked", f.Entries)
	}
}

func TestInboxWriteFailureKeepsMemory(t *testing.T) {
	base := t.TempDir()
	sub := filepath.Join(base, "sub")
	in := mustOpenInbox(t, filepath.Join(sub, "inbox.json"))
	// A regular file where the inbox directory should be makes the atomic
	// write fail even when the test runs as root.
	if err := os.WriteFile(sub, []byte("not a directory"), 0o600); err != nil {
		t.Fatal(err)
	}
	if _, err := in.Add(InboxEntry{ChatID: "a", Parent: "p"}); err == nil {
		t.Fatal("Add with unwritable path = nil error")
	}
	if list := in.List("", true); len(list) != 0 {
		t.Fatalf("failed Add left %d entries in memory, want 0", len(list))
	}

	if err := os.Remove(sub); err != nil {
		t.Fatal(err)
	}
	if _, err := in.Add(InboxEntry{ChatID: "b", Parent: "p"}); err != nil {
		t.Fatalf("Add after fixing the path: %v", err)
	}
	if list := in.List("", true); len(list) != 1 {
		t.Fatalf("List after retry = %d entries, want 1", len(list))
	}
}

func TestInboxParentFilterAndOrder(t *testing.T) {
	in := mustOpenInbox(t, filepath.Join(t.TempDir(), "inbox.json"))
	add := func(chat, parent string, created int64) InboxEntry {
		t.Helper()
		entry, err := in.Add(InboxEntry{ChatID: chat, Parent: parent, CreatedAt: created})
		if err != nil {
			t.Fatal(err)
		}
		return entry
	}
	a1 := add("a1", "p1", 100)
	b1 := add("b1", "p2", 200)
	a2 := add("a2", "p1", 300)

	got := in.List("p1", true)
	if len(got) != 2 || got[0].ID != a2.ID || got[1].ID != a1.ID {
		t.Fatalf("List(p1) = %+v, want [a2 a1] newest first", got)
	}
	all := in.List("", true)
	if len(all) != 3 || all[0].ID != a2.ID || all[1].ID != b1.ID || all[2].ID != a1.ID {
		t.Fatalf("List(all) = %+v, want [a2 b1 a1]", all)
	}
	if _, err := in.Ack([]string{b1.ID}); err != nil {
		t.Fatal(err)
	}
	if unacked := in.Unacked(""); len(unacked) != 2 || unacked[0].ID != a2.ID || unacked[1].ID != a1.ID {
		t.Fatalf("Unacked = %+v, want [a2 a1]", unacked)
	}
	if none := in.List("nope", true); none == nil || len(none) != 0 {
		t.Fatalf("List(unknown parent) = %#v, want empty non-nil slice", none)
	}
}

func TestInboxUniqueIDs(t *testing.T) {
	in := mustOpenInbox(t, filepath.Join(t.TempDir(), "inbox.json"))
	seen := make(map[string]bool)
	for i := 0; i < 200; i++ {
		entry, err := in.Add(InboxEntry{ChatID: fmt.Sprintf("c%d", i)})
		if err != nil {
			t.Fatal(err)
		}
		if seen[entry.ID] {
			t.Fatalf("duplicate generated id %q", entry.ID)
		}
		seen[entry.ID] = true
	}
	list := in.List("", true)
	if len(list) != 200 {
		t.Fatalf("List = %d entries, want 200", len(list))
	}
	if list[0].ChatID != "c199" {
		t.Fatalf("newest first: first = %q, want c199", list[0].ChatID)
	}
}

// --- callback delivery tests -----------------------------------------------

func TestCallbackText(t *testing.T) {
	details := func(id string) string {
		return "Details: chat_status with id " + id + "; continue: chat_prompt with id " + id + "."
	}
	tests := []struct {
		name      string
		entry     InboxEntry
		child     ChatRecord
		waitingOn string
		want      string
	}{
		{
			name:  "settled child",
			entry: InboxEntry{ChatID: "ses_child", Parent: "ses_parent", Kind: "finished", Summary: "ignored"},
			child: ChatRecord{ID: "ses_child", Agent: "opencode", Title: "Fix the tests", State: "idle"},
			want: "[from opencode chat ses_child] [callback] settled: Fix the tests\n" +
				"chat: ses_child\nstatus: idle\n" + details("ses_child"),
		},
		{
			name:  "error child",
			entry: InboxEntry{ChatID: "ses_child", Parent: "ses_parent", Kind: "error", Summary: "boom"},
			child: ChatRecord{ID: "ses_child", Agent: "codex", Title: "Broken", State: "error"},
			want: "[from codex chat ses_child] [callback] settled: Broken\n" +
				"chat: ses_child\nstatus: error\n" + details("ses_child"),
		},
		{
			name:      "waiting child",
			entry:     InboxEntry{ChatID: "ses_child", Parent: "ses_parent", Kind: "waiting"},
			child:     ChatRecord{ID: "ses_child", Agent: "claude", Title: "Deploy", State: "waiting"},
			waitingOn: "approval \"bash\"\rsecond line",
			want: "[from claude chat ses_child] [callback] settled: Deploy\n" +
				"chat: ses_child\nstatus: waiting\nwaiting: approval \"bash\" second line\n" + details("ses_child"),
		},
		{
			name:  "waiting child without a reason has no waiting line",
			entry: InboxEntry{ChatID: "ses_child", Kind: "waiting"},
			child: ChatRecord{ID: "ses_child", Agent: "agy", State: "waiting"},
			want: "[from agy chat ses_child] [callback] settled: ses_child\n" +
				"chat: ses_child\nstatus: waiting\n" + details("ses_child"),
		},
		{
			name:  "multi-line title is one line",
			entry: InboxEntry{ChatID: "ses_child", Kind: "finished"},
			child: ChatRecord{ID: "ses_child", Agent: "opencode", Title: "Fix\r\nthe\ttests", State: "idle"},
			want: "[from opencode chat ses_child] [callback] settled: Fix the tests\n" +
				"chat: ses_child\nstatus: idle\n" + details("ses_child"),
		},
		{
			name:  "missing child record is inferred from the id",
			entry: InboxEntry{ChatID: "ses_child", Kind: "finished"},
			want: "[from opencode chat ses_child] [callback] settled: ses_child\n" +
				"chat: ses_child\nstatus: idle\n" + details("ses_child"),
		},
		{
			name:  "unknown agent is inferred from the id",
			entry: InboxEntry{ChatID: "thr_child", Kind: "finished"},
			child: ChatRecord{ID: "thr_child", Agent: "mystery"},
			want: "[from codex chat thr_child] [callback] settled: thr_child\n" +
				"chat: thr_child\nstatus: idle\n" + details("thr_child"),
		},
		{
			name:  "uuid id is codex",
			entry: InboxEntry{ChatID: "01234567-89ab-cdef-0123-456789abcdef", Kind: "error"},
			want: "[from codex chat 01234567-89ab-cdef-0123-456789abcdef] [callback] settled: 01234567-89ab-cdef-0123-456789abcdef\n" +
				"chat: 01234567-89ab-cdef-0123-456789abcdef\nstatus: error\n" + details("01234567-89ab-cdef-0123-456789abcdef"),
		},
		{
			name:  "unknown id falls back to a known token",
			entry: InboxEntry{ChatID: "chat-1234", Kind: "finished"},
			want: "[from opencode chat chat-1234] [callback] settled: chat-1234\n" +
				"chat: chat-1234\nstatus: idle\n" + details("chat-1234"),
		},
		{
			name:      "long waiting reason is capped",
			entry:     InboxEntry{ChatID: "ses_child", Kind: "waiting"},
			child:     ChatRecord{ID: "ses_child", Agent: "dsh", State: "waiting"},
			waitingOn: strings.Repeat("x", 400),
			want: "[from dsh chat ses_child] [callback] settled: ses_child\n" +
				"chat: ses_child\nstatus: waiting\nwaiting: " + strings.Repeat("x", 300) + "\n" + details("ses_child"),
		},
	}
	for _, tt := range tests {
		t.Run(tt.name, func(t *testing.T) {
			if got := callbackText(tt.entry, tt.child, tt.waitingOn); got != tt.want {
				t.Fatalf("callbackText = %q, want %q", got, tt.want)
			}
			if strings.Contains(callbackText(tt.entry, tt.child, tt.waitingOn), "latest reply:") {
				t.Fatal("callbackText faked a latest reply line")
			}
		})
	}
}

func TestCallbackCapUTF16(t *testing.T) {
	// 299 ASCII units then an emoji (2 UTF-16 units): the emoji crosses the cap.
	if got, want := callbackCapUTF16(strings.Repeat("a", 299)+"😀tail", 300), strings.Repeat("a", 299); got != want {
		t.Fatalf("cap = %q, want the surrogate pair dropped (%q)", got, want)
	}
	// 298 ASCII units then the emoji: exactly 300 units, the emoji fits.
	if got, want := callbackCapUTF16(strings.Repeat("a", 298)+"😀tail", 300), strings.Repeat("a", 298)+"😀"; got != want {
		t.Fatalf("cap = %q, want %q", got, want)
	}
	if got := callbackCapUTF16("short", 300); got != "short" {
		t.Fatalf("cap under the limit = %q, want the input", got)
	}
}

func TestRunCallbacksDeliversToIdleParent(t *testing.T) {
	in := mustOpenInbox(t, filepath.Join(t.TempDir(), "inbox.json"))
	ix := newInboxTestIndex(
		ChatRecord{ID: "ses_parent", Agent: "opencode", State: "idle"},
		ChatRecord{ID: "ses_child", Agent: "codex", Parent: "ses_parent"},
	)
	h := &inboxTestHarness{agent: "opencode"}
	if _, err := in.Add(InboxEntry{ChatID: "ses_child", Parent: "ses_parent", Kind: "finished", Summary: "reply done"}); err != nil {
		t.Fatal(err)
	}

	inboxRun(t, func(ctx context.Context) {
		RunCallbacks(ctx, ix, in, inboxTestLookup(h), 2*time.Millisecond)
	})

	inboxEventually(t, 2*time.Second, "one prompt", func() bool { return h.promptCount() == 1 })
	inboxEventually(t, 2*time.Second, "the callback to be acked", func() bool { return len(in.Unacked("")) == 0 })

	want := "[from codex chat ses_child] [callback] settled: ses_child\n" +
		"chat: ses_child\nstatus: idle\n" +
		"Details: chat_status with id ses_child; continue: chat_prompt with id ses_child."
	if got := h.promptTexts()[0]; got != want {
		t.Fatalf("prompt = %q, want %q", got, want)
	}
	inboxEventually(t, 2*time.Second, "the parent record to be marked running", func() bool {
		rec, ok := ix.Get("ses_parent")
		return ok && rec.State == "running"
	})
}

func TestRunCallbacksWaitingChildText(t *testing.T) {
	in := mustOpenInbox(t, filepath.Join(t.TempDir(), "inbox.json"))
	ix := newInboxTestIndex(
		ChatRecord{ID: "ses_parent", Agent: "opencode", State: "idle"},
		ChatRecord{ID: "ses_child", Agent: "claude", Parent: "ses_parent", Title: "Deploy", State: "waiting"},
	)
	parent := &inboxTestHarness{agent: "opencode"}
	child := &inboxTestHarness{agent: "claude"}
	child.setStatusFn(func(id string) (Status, error) {
		return Status{Session: Session{ID: id, Agent: "claude"}, State: "waiting", WaitingOn: "approval \"bash\""}, nil
	})
	if _, err := in.Add(InboxEntry{ChatID: "ses_child", Parent: "ses_parent", Kind: "waiting"}); err != nil {
		t.Fatal(err)
	}

	inboxRun(t, func(ctx context.Context) {
		RunCallbacks(ctx, ix, in, inboxTestLookup(parent, child), 2*time.Millisecond)
	})

	inboxEventually(t, 2*time.Second, "one prompt", func() bool { return parent.promptCount() == 1 })
	inboxEventually(t, 2*time.Second, "the callback to be acked", func() bool { return len(in.Unacked("")) == 0 })

	want := "[from claude chat ses_child] [callback] settled: Deploy\n" +
		"chat: ses_child\nstatus: waiting\nwaiting: approval \"bash\"\n" +
		"Details: chat_status with id ses_child; continue: chat_prompt with id ses_child."
	if got := parent.promptTexts()[0]; got != want {
		t.Fatalf("prompt = %q, want %q", got, want)
	}
}

func TestRunCallbacksWaitingKindText(t *testing.T) {
	in := mustOpenInbox(t, filepath.Join(t.TempDir(), "inbox.json"))
	ix := newInboxTestIndex(
		ChatRecord{ID: "ses_parent", Agent: "opencode", State: "idle"},
		ChatRecord{ID: "ses_child", Agent: "claude", Parent: "ses_parent", Title: "Deploy"},
	)
	parent := &inboxTestHarness{agent: "opencode"}
	child := &inboxTestHarness{agent: "claude"}
	child.setStatusFn(func(id string) (Status, error) {
		return Status{Session: Session{ID: id, Agent: "claude"}, State: "waiting", WaitingOn: "question \"db?\""}, nil
	})
	// The record has no state yet: the status line comes from the entry kind,
	// and the waiting reason must still be fetched for it.
	if _, err := in.Add(InboxEntry{ChatID: "ses_child", Parent: "ses_parent", Kind: "waiting"}); err != nil {
		t.Fatal(err)
	}

	inboxRun(t, func(ctx context.Context) {
		RunCallbacks(ctx, ix, in, inboxTestLookup(parent, child), 2*time.Millisecond)
	})

	inboxEventually(t, 2*time.Second, "one prompt", func() bool { return parent.promptCount() == 1 })
	inboxEventually(t, 2*time.Second, "the callback to be acked", func() bool { return len(in.Unacked("")) == 0 })

	want := "[from claude chat ses_child] [callback] settled: Deploy\n" +
		"chat: ses_child\nstatus: waiting\nwaiting: question \"db?\"\n" +
		"Details: chat_status with id ses_child; continue: chat_prompt with id ses_child."
	if got := parent.promptTexts()[0]; got != want {
		t.Fatalf("prompt = %q, want %q", got, want)
	}
}

func TestRunCallbacksBusyParentRetried(t *testing.T) {
	in := mustOpenInbox(t, filepath.Join(t.TempDir(), "inbox.json"))
	ix := newInboxTestIndex(ChatRecord{ID: "ses_parent", Agent: "opencode", State: "running"})
	h := &inboxTestHarness{agent: "opencode"}
	var busy atomic.Bool
	busy.Store(true)
	h.setStatusFn(func(id string) (Status, error) {
		state := "idle"
		if busy.Load() {
			state = "running"
		}
		return Status{Session: Session{ID: id, Agent: "opencode"}, State: state}, nil
	})
	if _, err := in.Add(InboxEntry{ChatID: "ses_child", Parent: "ses_parent", Kind: "finished", Summary: "done"}); err != nil {
		t.Fatal(err)
	}

	inboxRun(t, func(ctx context.Context) {
		RunCallbacks(ctx, ix, in, inboxTestLookup(h), 2*time.Millisecond)
	})

	time.Sleep(30 * time.Millisecond)
	if n := h.promptCount(); n != 0 {
		t.Fatalf("prompted a busy parent %d times, want 0", n)
	}
	if n := len(in.Unacked("")); n != 1 {
		t.Fatalf("busy parent: %d unacked entries, want 1", n)
	}

	busy.Store(false)
	inboxEventually(t, 2*time.Second, "delivery once the parent is idle", func() bool { return h.promptCount() == 1 })
	inboxEventually(t, 2*time.Second, "the callback to be acked", func() bool { return len(in.Unacked("")) == 0 })
}

func TestRunCallbacksUnknownParentNotAcked(t *testing.T) {
	in := mustOpenInbox(t, filepath.Join(t.TempDir(), "inbox.json"))
	ix := newInboxTestIndex()
	h := &inboxTestHarness{agent: "opencode"}
	if _, err := in.Add(InboxEntry{ChatID: "ses_child", Parent: "ses_missing", Kind: "finished"}); err != nil {
		t.Fatal(err)
	}

	inboxRun(t, func(ctx context.Context) {
		RunCallbacks(ctx, ix, in, inboxTestLookup(h), 2*time.Millisecond)
	})

	time.Sleep(20 * time.Millisecond)
	if n := h.promptCount(); n != 0 {
		t.Fatalf("prompted %d times for an unknown parent, want 0", n)
	}
	if n := len(in.Unacked("")); n != 1 {
		t.Fatalf("unknown parent: %d unacked entries, want 1 (retried)", n)
	}
}

func TestRunCallbacksPromptErrorRetried(t *testing.T) {
	in := mustOpenInbox(t, filepath.Join(t.TempDir(), "inbox.json"))
	ix := newInboxTestIndex(ChatRecord{ID: "ses_parent", Agent: "opencode", State: "idle"})
	h := &inboxTestHarness{agent: "opencode"}
	var calls atomic.Int32
	h.setPromptFn(func(id, text string) error {
		if calls.Add(1) == 1 {
			return errors.New("harness busy")
		}
		return nil
	})
	if _, err := in.Add(InboxEntry{ChatID: "ses_child", Parent: "ses_parent", Kind: "finished"}); err != nil {
		t.Fatal(err)
	}

	inboxRun(t, func(ctx context.Context) {
		RunCallbacks(ctx, ix, in, inboxTestLookup(h), 2*time.Millisecond)
	})

	inboxEventually(t, 2*time.Second, "a retry after the failed prompt", func() bool { return h.promptCount() == 2 })
	inboxEventually(t, 2*time.Second, "the callback to be acked", func() bool { return len(in.Unacked("")) == 0 })
}

// --- state tracking tests --------------------------------------------------

func TestTrackStatesQueuesOneEntryPerSettle(t *testing.T) {
	in := mustOpenInbox(t, filepath.Join(t.TempDir(), "inbox.json"))
	ix := newInboxTestIndex(
		ChatRecord{ID: "ses_parent", Agent: "opencode", State: "idle"},
		ChatRecord{ID: "ses_child", Agent: "opencode", Parent: "ses_parent", Title: "Fix tests", State: "running"},
	)
	h := &inboxTestHarness{agent: "opencode"}
	var state atomic.Value
	state.Store("running")
	h.setStatusFn(func(id string) (Status, error) {
		return Status{Session: Session{ID: id, Agent: "opencode"}, State: state.Load().(string)}, nil
	})

	inboxRun(t, func(ctx context.Context) {
		TrackStates(ctx, ix, in, inboxTestLookup(h), 2*time.Millisecond)
	})

	time.Sleep(30 * time.Millisecond)
	if n := len(in.List("", true)); n != 0 {
		t.Fatalf("running chat queued %d callbacks, want 0", n)
	}

	state.Store("idle")
	inboxEventually(t, 2*time.Second, "the settled registry record", func() bool {
		rec, ok := ix.Get("ses_child")
		return ok && rec.State == "idle"
	})
	inboxEventually(t, 2*time.Second, "one callback", func() bool { return len(in.List("", true)) == 1 })

	// Keep the loop running: a settle must never be queued twice.
	time.Sleep(30 * time.Millisecond)
	entries := in.List("", true)
	if len(entries) != 1 {
		t.Fatalf("after settling twice: %d callbacks, want exactly 1", len(entries))
	}
	entry := entries[0]
	if entry.Kind != "finished" || entry.ChatID != "ses_child" || entry.Parent != "ses_parent" {
		t.Fatalf("entry = %+v, want finished callback from ses_child to ses_parent", entry)
	}
	if !strings.Contains(entry.Summary, "Fix tests") || !strings.Contains(entry.Summary, "idle") {
		t.Fatalf("summary = %q, want it to mention the title and state", entry.Summary)
	}
	if rec, _ := ix.Get("ses_child"); rec.UpdatedAt == 0 {
		t.Fatal("settled record has UpdatedAt=0")
	}
}

func TestTrackStatesErrorKind(t *testing.T) {
	in := mustOpenInbox(t, filepath.Join(t.TempDir(), "inbox.json"))
	ix := newInboxTestIndex(
		ChatRecord{ID: "ses_parent", Agent: "opencode"},
		ChatRecord{ID: "ses_child", Agent: "opencode", Parent: "ses_parent", Title: "Broken", State: "waiting"},
	)
	h := &inboxTestHarness{agent: "opencode"}
	h.setStatusFn(func(id string) (Status, error) {
		return Status{Session: Session{ID: id, Agent: "opencode"}, State: "error"}, nil
	})

	inboxRun(t, func(ctx context.Context) {
		TrackStates(ctx, ix, in, inboxTestLookup(h), 2*time.Millisecond)
	})

	inboxEventually(t, 2*time.Second, "an error callback", func() bool { return len(in.List("ses_parent", true)) == 1 })
	entry := in.List("ses_parent", true)[0]
	if entry.Kind != "error" {
		t.Fatalf("kind = %q, want error", entry.Kind)
	}
	if !strings.Contains(entry.Summary, "Broken") {
		t.Fatalf("summary = %q, want the chat title", entry.Summary)
	}
}

func TestTrackStatesSkipsRecordsWithoutParent(t *testing.T) {
	in := mustOpenInbox(t, filepath.Join(t.TempDir(), "inbox.json"))
	ix := newInboxTestIndex(ChatRecord{ID: "ses_root", Agent: "opencode", State: "running"})
	h := &inboxTestHarness{agent: "opencode"}

	inboxRun(t, func(ctx context.Context) {
		TrackStates(ctx, ix, in, inboxTestLookup(h), 2*time.Millisecond)
	})

	inboxEventually(t, 2*time.Second, "the root record to settle", func() bool {
		rec, ok := ix.Get("ses_root")
		return ok && rec.State == "idle"
	})
	if n := len(in.List("", true)); n != 0 {
		t.Fatalf("parentless settle queued %d callbacks, want 0", n)
	}
}

func TestInboxEmptyPath(t *testing.T) {
	if _, err := OpenInbox(""); err == nil {
		t.Fatal("OpenInbox(\"\") = nil error")
	}
}

func TestInboxEqualTimestampOrder(t *testing.T) {
	in := mustOpenInbox(t, filepath.Join(t.TempDir(), "inbox.json"))
	for _, chat := range []string{"a", "b", "c"} {
		if _, err := in.Add(InboxEntry{ChatID: chat, CreatedAt: 500}); err != nil {
			t.Fatal(err)
		}
	}
	list := in.List("", true)
	if len(list) != 3 || list[0].ChatID != "c" || list[1].ChatID != "b" || list[2].ChatID != "a" {
		t.Fatalf("List = %+v, want [c b a] (newest added first on equal timestamps)", list)
	}
}

func TestInboxPrunesAckedHistory(t *testing.T) {
	old := inboxMaxAcked
	inboxMaxAcked = 2
	t.Cleanup(func() { inboxMaxAcked = old })

	in := mustOpenInbox(t, filepath.Join(t.TempDir(), "inbox.json"))
	for i := 0; i < 3; i++ {
		entry, err := in.Add(InboxEntry{ChatID: fmt.Sprintf("c%d", i)})
		if err != nil {
			t.Fatal(err)
		}
		if _, err := in.Ack([]string{entry.ID}); err != nil {
			t.Fatal(err)
		}
	}
	// Pruning happens on Add: this one trims the oldest acked entry.
	if _, err := in.Add(InboxEntry{ChatID: "new"}); err != nil {
		t.Fatal(err)
	}
	all := in.List("", true)
	acked := 0
	for _, entry := range all {
		if entry.Acked {
			acked++
			if entry.ChatID == "c0" {
				t.Fatalf("oldest acked entry survived: %+v", all)
			}
		}
	}
	if len(all) != 3 || acked != 2 {
		t.Fatalf("List = %+v, want 2 acked + 1 unacked", all)
	}
}

func TestRunCallbacksEqualTimestampFIFO(t *testing.T) {
	in := mustOpenInbox(t, filepath.Join(t.TempDir(), "inbox.json"))
	ix := newInboxTestIndex(
		ChatRecord{ID: "ses_p1", Agent: "opencode", State: "idle"},
		ChatRecord{ID: "ses_p2", Agent: "opencode", State: "idle"},
	)
	h := &inboxTestHarness{agent: "opencode"}
	for _, e := range []InboxEntry{
		{ChatID: "ses_c1", Parent: "ses_p1", Kind: "finished", Summary: "one", CreatedAt: 500},
		{ChatID: "ses_c2", Parent: "ses_p2", Kind: "finished", Summary: "two", CreatedAt: 500},
	} {
		if _, err := in.Add(e); err != nil {
			t.Fatal(err)
		}
	}

	inboxRun(t, func(ctx context.Context) {
		RunCallbacks(ctx, ix, in, inboxTestLookup(h), 2*time.Millisecond)
	})

	inboxEventually(t, 2*time.Second, "both callbacks", func() bool { return h.promptCount() == 2 })
	texts := h.promptTexts()
	if !strings.Contains(texts[0], "chat: ses_c1") || !strings.Contains(texts[1], "chat: ses_c2") {
		t.Fatalf("prompt order = %q, want FIFO ses_c1 then ses_c2", texts)
	}
}

func TestRunCallbacksAckFailureAfterPrompt(t *testing.T) {
	real := mustOpenInbox(t, filepath.Join(t.TempDir(), "inbox.json"))
	failer := &inboxTestAckFailer{Inbox: real, fails: 1}
	ix := newInboxTestIndex(ChatRecord{ID: "ses_parent", Agent: "opencode", State: "idle"})
	h := &inboxTestHarness{agent: "opencode"}
	if _, err := real.Add(InboxEntry{ChatID: "ses_child", Parent: "ses_parent", Kind: "finished"}); err != nil {
		t.Fatal(err)
	}

	inboxRun(t, func(ctx context.Context) {
		RunCallbacks(ctx, ix, failer, inboxTestLookup(h), 2*time.Millisecond)
	})

	inboxEventually(t, 2*time.Second, "the ack to be retried", func() bool { return failer.ackCount() >= 2 })
	inboxEventually(t, 2*time.Second, "the callback to be acked", func() bool { return len(real.Unacked("")) == 0 })
	if n := h.promptCount(); n != 1 {
		t.Fatalf("prompted %d times after a failed ack, want exactly 1", n)
	}
}

func TestTrackStatesSecondSettleQueued(t *testing.T) {
	in := mustOpenInbox(t, filepath.Join(t.TempDir(), "inbox.json"))
	ix := newInboxTestIndex(
		ChatRecord{ID: "ses_parent", Agent: "opencode"},
		ChatRecord{ID: "ses_child", Agent: "opencode", Parent: "ses_parent", Title: "Fix tests", State: "running"},
	)
	h := &inboxTestHarness{agent: "opencode"}
	var state atomic.Value
	state.Store("running")
	h.setStatusFn(func(id string) (Status, error) {
		return Status{Session: Session{ID: id, Agent: "opencode"}, State: state.Load().(string)}, nil
	})

	inboxRun(t, func(ctx context.Context) {
		TrackStates(ctx, ix, in, inboxTestLookup(h), 2*time.Millisecond)
	})

	state.Store("idle")
	inboxEventually(t, 2*time.Second, "the first settle", func() bool { return len(in.List("", true)) == 1 })

	// The orchestrator consumed the first callback, then prompted the chat
	// again: a new turn, running again, settling a second time.
	entries := in.List("", true)
	if _, err := in.Ack([]string{entries[0].ID}); err != nil {
		t.Fatal(err)
	}
	rec, ok := ix.Get("ses_child")
	if !ok {
		t.Fatal("child record disappeared")
	}
	rec.State = "running"
	rec.UpdatedAt = 1234
	if err := ix.Upsert(rec); err != nil {
		t.Fatal(err)
	}
	state.Store("running")
	calls := h.statusCount()
	inboxEventually(t, 2*time.Second, "the chat to be polled again", func() bool { return h.statusCount() > calls })
	time.Sleep(20 * time.Millisecond) // let the pass see running and clear the settle mark
	state.Store("idle")

	inboxEventually(t, 2*time.Second, "the second settle", func() bool { return len(in.List("", true)) == 2 })
}

func TestTrackStatesAdoptsQueuedCallback(t *testing.T) {
	in := mustOpenInbox(t, filepath.Join(t.TempDir(), "inbox.json"))
	queued, err := in.Add(InboxEntry{ChatID: "ses_child", Parent: "ses_parent", Kind: "finished", Summary: "queued before the crash"})
	if err != nil {
		t.Fatal(err)
	}
	ix := newInboxTestIndex(
		ChatRecord{ID: "ses_parent", Agent: "opencode"},
		ChatRecord{ID: "ses_child", Agent: "opencode", Parent: "ses_parent", State: "running"},
	)
	h := &inboxTestHarness{agent: "opencode"}

	inboxRun(t, func(ctx context.Context) {
		TrackStates(ctx, ix, in, inboxTestLookup(h), 2*time.Millisecond)
	})

	inboxEventually(t, 2*time.Second, "the record to settle", func() bool {
		rec, ok := ix.Get("ses_child")
		return ok && rec.State == "idle"
	})
	time.Sleep(20 * time.Millisecond)
	entries := in.List("", true)
	if len(entries) != 1 || entries[0].ID != queued.ID {
		t.Fatalf("inbox = %+v, want the pre-existing entry adopted, not duplicated", entries)
	}
}

func TestTrackStatesKeepsConcurrentRecordChange(t *testing.T) {
	in := mustOpenInbox(t, filepath.Join(t.TempDir(), "inbox.json"))
	base := newInboxTestIndex(
		ChatRecord{ID: "ses_child", Agent: "opencode", Parent: "ses_parent", State: "running", UpdatedAt: 100},
	)
	ix := &inboxRacingIndex{inboxTestIndex: base}
	ix.afterList = func() {
		// A concurrent prompt/status refresh lands between List and Upsert.
		_ = base.Upsert(ChatRecord{ID: "ses_child", Agent: "opencode", Parent: "ses_parent", State: "idle", UpdatedAt: 999})
	}
	h := &inboxTestHarness{agent: "opencode"}
	h.setStatusFn(func(id string) (Status, error) {
		return Status{Session: Session{ID: id, Agent: "opencode"}, State: "waiting"}, nil
	})

	inboxRun(t, func(ctx context.Context) {
		TrackStates(ctx, ix, in, inboxTestLookup(h), 2*time.Millisecond)
	})

	inboxEventually(t, 2*time.Second, "the first poll", func() bool { return h.statusCount() >= 1 })
	time.Sleep(20 * time.Millisecond)
	rec, ok := base.Get("ses_child")
	if !ok || rec.State != "idle" || rec.UpdatedAt != 999 {
		t.Fatalf("record = %+v, want the concurrent idle refresh preserved", rec)
	}
}

func TestTrackStatesSkipsUnchangedRecord(t *testing.T) {
	in := mustOpenInbox(t, filepath.Join(t.TempDir(), "inbox.json"))
	ix := newInboxTestIndex(ChatRecord{ID: "ses_child", Agent: "opencode", State: "running", UpdatedAt: 123})
	h := &inboxTestHarness{agent: "opencode"}
	h.setStatusFn(func(id string) (Status, error) {
		return Status{Session: Session{ID: id, Agent: "opencode"}, State: "running"}, nil
	})

	inboxRun(t, func(ctx context.Context) {
		TrackStates(ctx, ix, in, inboxTestLookup(h), 2*time.Millisecond)
	})

	inboxEventually(t, 2*time.Second, "several unchanged polls", func() bool { return h.statusCount() >= 3 })
	rec, _ := ix.Get("ses_child")
	if rec.UpdatedAt != 123 {
		t.Fatalf("UpdatedAt = %d after unchanged polls, want 123", rec.UpdatedAt)
	}

	h.setStatusFn(func(id string) (Status, error) {
		return Status{Session: Session{ID: id, Agent: "opencode"}, State: "idle"}, nil
	})
	inboxEventually(t, 2*time.Second, "the state change", func() bool {
		rec, ok := ix.Get("ses_child")
		return ok && rec.State == "idle" && rec.UpdatedAt != 123
	})
}

func TestTrackStatesAddFailureRetried(t *testing.T) {
	real := mustOpenInbox(t, filepath.Join(t.TempDir(), "inbox.json"))
	failer := &inboxTestAddFailer{Inbox: real, fails: 1}
	ix := newInboxTestIndex(
		ChatRecord{ID: "ses_parent", Agent: "opencode"},
		ChatRecord{ID: "ses_child", Agent: "opencode", Parent: "ses_parent", State: "running"},
	)
	h := &inboxTestHarness{agent: "opencode"}

	inboxRun(t, func(ctx context.Context) {
		TrackStates(ctx, ix, failer, inboxTestLookup(h), 2*time.Millisecond)
	})

	inboxEventually(t, 2*time.Second, "the callback after the failed add", func() bool { return len(real.List("", true)) == 1 })
	inboxEventually(t, 2*time.Second, "the record to settle", func() bool {
		rec, ok := ix.Get("ses_child")
		return ok && rec.State == "idle"
	})
	if n := failer.addCount(); n < 2 {
		t.Fatalf("Add calls = %d, want the failed add retried", n)
	}
}
