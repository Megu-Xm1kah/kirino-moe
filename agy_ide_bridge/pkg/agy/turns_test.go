package agy

import (
	"context"
	"encoding/json"
	"fmt"
	"net/http/httptest"
	"strings"
	"testing"

	"gemini-server/pkg/cloudmcp"
)

func TestTrackedHTTPIdenticalTurnsAndReplay(t *testing.T) {
	m, _ := newTestManager(t)
	chat, err := m.New(context.Background(), cloudmcp.NewParams{Workspace: t.TempDir()})
	if err != nil {
		t.Fatal(err)
	}
	request := func(method, path, body string, ok bool) turnReceipt {
		t.Helper()
		w := httptest.NewRecorder()
		r := httptest.NewRequest(method, "/sessions/"+chat.ID+"/"+path, strings.NewReader(body))
		m.handleSession(w, r, strings.TrimPrefix(r.URL.Path, "/sessions/"))
		var result struct {
			Success bool
			Turn    turnReceipt
		}
		if w.Code != 200 || json.Unmarshal(w.Body.Bytes(), &result) != nil || result.Success != ok {
			t.Fatalf("%s %s: %s", method, path, w.Body)
		}
		return result.Turn
	}
	send := func() turnReceipt {
		ticket := request("GET", "turns", "", true)
		body := fmt.Sprintf(`{"scope":%q,"ticket":%d,"text":"hello"}`, ticket.Scope, ticket.Ticket)
		receipt := request("POST", "turns/prompt", body, true)
		if receipt.Prompt <= 0 || receipt.Ticket != ticket.Ticket || receipt.Scope != ticket.Scope || receipt.ID != chat.ID {
			t.Fatal(receipt)
		}
		waitStatus(t, m, chat.ID, "idle")
		request("POST", "turns/prompt", body, false)
		return receipt
	}
	read := func(r turnReceipt, ok bool) turnReceipt {
		return request("GET", fmt.Sprintf("turns?scope=%s&ticket=%d&prompt=%d", r.Scope, r.Ticket, r.Prompt), "", ok)
	}
	a, b := send(), send()
	first, second := read(a, true), read(b, true)
	if first.Reply != "echo: hello" || second.Reply != first.Reply || first.Done >= second.Prompt || first.Done <= first.Prompt || second.Done <= second.Prompt || first.Ticket == second.Ticket {
		t.Fatalf("%+v %+v", first, second)
	}
	a.Ticket = b.Ticket
	read(a, false)
	if err := m.Cancel(context.Background(), chat.ID); err != nil {
		t.Fatal(err)
	}
	read(b, false)
	retried := send()
	if retried.Prompt <= second.Done || read(retried, true).Reply != "echo: hello" {
		t.Fatal("retry did not receive an independent interval")
	}
	m.invalidateTurns()
	read(retried, false)
	if request("GET", "turns", "", true).Scope == b.Scope {
		t.Fatal("reused account scope")
	}
}

func TestTrackedApprovalKeepsItsCompletion(t *testing.T) {
	m, _ := newTestManager(t)
	ctx := context.Background()
	chat, err := m.New(ctx, cloudmcp.NewParams{})
	if err != nil {
		t.Fatal(err)
	}
	s := m.session(chat.ID)
	s.mu.Lock()
	r, err := s.ticket(chat.ID)
	s.mu.Unlock()
	if err != nil {
		t.Fatal(err)
	}
	loser := r
	send := func(ticket *turnReceipt) error {
		return m.submitPrompt(ctx, chat.ID, "perm", []any{map[string]string{"type": "text", "text": "perm"}}, false, ticket)
	}
	if err := send(&r); err != nil {
		t.Fatal(err)
	}
	waitStatus(t, m, chat.ID, "waiting")
	if err := send(&loser); err == nil || err.Error() != "agy: session "+chat.ID+" is already running a turn" {
		t.Fatalf("expected busy rejection, got %v", err)
	}
	s.mu.Lock()
	key := s.permOrder[0]
	pending, err := s.turnResult(r)
	s.mu.Unlock()
	if err != nil || pending != r {
		t.Fatalf("premature result: %+v %v", pending, err)
	}
	if err := m.ReplyPermission(ctx, chat.ID, key, "allow"); err != nil {
		t.Fatal(err)
	}
	waitStatus(t, m, chat.ID, "idle")
	if err := m.Prompt(ctx, chat.ID, "unrelated"); err != nil {
		t.Fatal(err)
	}
	waitStatus(t, m, chat.ID, "idle")
	s.mu.Lock()
	result, err := s.turnResult(r)
	s.mu.Unlock()
	if err != nil || result.Done <= r.Prompt || !strings.HasSuffix(result.Reply, "permission: allow") {
		t.Fatalf("wrong completion: %+v %v", result, err)
	}
}

func TestTrackedToolTurnKeepsCallback(t *testing.T) {
	m := &Manager{sessions: map[string]*session{}}
	s := m.sessionFor("chat")
	r, err := s.ticket("chat")
	if err != nil {
		t.Fatal(err)
	}
	s.emitLocked("prompt", "use a tool")
	s.trackPrompt(&r)
	s.emitLocked("update", map[string]interface{}{
		"sessionUpdate": "tool_call",
		"toolCallId":    "call-1",
		"title":         "run command",
	})
	s.emitLocked("update", map[string]interface{}{
		"sessionUpdate": "tool_call_update",
		"toolCallId":    "call-1",
		"status":        "completed",
		"content": []map[string]interface{}{
			{"type": "content", "content": map[string]string{"type": "text", "text": "TOOL_CALLBACK_OK"}},
		},
	})
	s.emitLocked("update", map[string]interface{}{
		"sessionUpdate": "agent_message_chunk",
		"content":       map[string]string{"type": "text", "text": "final reply"},
	})
	s.emitLocked("done", map[string]string{"stopReason": "end_turn"})
	s.trackDone()
	result, err := s.turnResult(r)
	if err != nil {
		t.Fatalf("tool turn rejected: %v", err)
	}
	if result.Done == 0 || result.Reply != "final reply" || result.ReplySeq == 0 {
		t.Fatalf("tool turn completion = %+v", result)
	}
}

func TestTrackedCompletionRequiresAnUnbrokenLiveInterval(t *testing.T) {
	for _, fault := range []string{"cancel", "exit", "missing", "replay", "foreign", "error", "gap", "wrong-done", "no-done", "evicted"} {
		t.Run(fault, func(t *testing.T) {
			m := &Manager{sessions: map[string]*session{}}
			s := m.sessionFor("chat")
			r, err := s.ticket("chat")
			if err != nil {
				t.Fatal(err)
			}
			s.emitLocked("prompt", "same")
			s.trackPrompt(&r)
			if got, err := s.turnResult(r); err != nil || got.Done != 0 {
				t.Fatal(got, err)
			}
			s.emitLocked("update", map[string]string{"sessionUpdate": "usage_update"})
			if fault == "cancel" {
				s.tracking.active = 0
			}
			if fault == "exit" {
				s.emitLocked("exit", "stopped")
			}
			if fault == "foreign" {
				s.emitLocked("prompt", "same")
			}
			if fault == "gap" {
				s.seq++
			}
			if fault == "error" {
				s.emitLocked("error", "failed")
			}
			s.emitLocked("done", map[string]string{"stopReason": "end_turn"})
			s.trackDone()
			switch fault {
			case "evicted":
				s.events = s.events[1:]
			case "missing":
				s.events = append(s.events[:1], s.events[2:]...)
			case "replay":
				s.events[1].turn = 0
			case "wrong-done":
				s.events[len(s.events)-1].turn++
			case "no-done":
				s.events = s.events[:len(s.events)-1]
			}
			if got, err := s.turnResult(r); err == nil {
				t.Fatalf("accepted %s: %+v", fault, got)
			}
		})
	}
}

func TestTrackedTerminalErrorAndCancel(t *testing.T) {
	for _, tc := range []struct {
		name       string
		done       map[string]string
		wantReason string
		wantErr    string
	}{
		{
			name:       "cancelled",
			done:       map[string]string{"stopReason": "cancelled"},
			wantReason: "cancelled",
		},
		{
			name:       "error",
			done:       map[string]string{"stopReason": "error", "error": "quota exceeded"},
			wantReason: "error",
			wantErr:    "quota exceeded",
		},
	} {
		t.Run(tc.name, func(t *testing.T) {
			m := &Manager{sessions: map[string]*session{}}
			s := m.sessionFor("chat")
			r, err := s.ticket("chat")
			if err != nil {
				t.Fatal(err)
			}
			s.emitLocked("prompt", "hello")
			s.trackPrompt(&r)
			s.emitLocked("done", tc.done)
			s.trackDone()
			got, err := s.turnResult(r)
			if err != nil {
				t.Fatalf("turnResult(%s) err = %v", tc.name, err)
			}
			if got.Done <= r.Prompt || got.StopReason != tc.wantReason || got.Error != tc.wantErr {
				t.Fatalf("got = %+v, want reason=%q err=%q", got, tc.wantReason, tc.wantErr)
			}
		})
	}
}
