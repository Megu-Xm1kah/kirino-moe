package agy

import (
	"crypto/rand"
	"encoding/hex"
	"encoding/json"
	"errors"
	"net/http"
	"strconv"
	"strings"
)

// All state below belongs to one live session and is guarded by s.mu.
// A ticket is consumed at admission, even if the ACP write later fails.
type turnTracking struct {
	scope               string
	next, active, floor int64
}
type turnReceipt struct {
	ID         string `json:"id"`
	Scope      string `json:"scope"`
	Ticket     int64  `json:"ticket"`
	Prompt     int64  `json:"prompt"`
	Done       int64  `json:"done"`
	Reply      string `json:"reply,omitempty"`
	ReplySeq   int64  `json:"replySeq,omitempty"`
	StopReason string `json:"stopReason,omitempty"`
	Error      string `json:"error,omitempty"`
}

var errTurn = errors.New("AGY turn unavailable, cancelled or no longer owned")

func (m *Manager) invalidateTurns() {
	m.sessionsMu.Lock()
	var list []*session
	for _, s := range m.sessions {
		list = append(list, s)
	}
	m.sessionsMu.Unlock()
	for _, s := range list {
		s.mu.Lock()
		s.tracking = turnTracking{}
		s.mu.Unlock()
	}
}

func (s *session) ticket(id string) (turnReceipt, error) {
	if s.tracking.scope == "" {
		var b [16]byte
		if _, err := rand.Read(b[:]); err != nil {
			return turnReceipt{}, err
		}
		s.tracking = turnTracking{scope: hex.EncodeToString(b[:]), next: 1, floor: s.seq}
	}
	return turnReceipt{ID: id, Scope: s.tracking.scope, Ticket: s.tracking.next}, nil
}
func (s *session) validateTicket(r *turnReceipt) error {
	if r.Scope == "" || r.Scope != s.tracking.scope || r.Ticket != s.tracking.next || r.Ticket <= 0 || r.ID != s.info.ID {
		return errTurn
	}
	return nil
}
func (s *session) trackPrompt(r *turnReceipt) {
	s.tracking.active = 0
	s.tracking.next++
	if r != nil {
		r.Prompt = s.seq
		s.tracking.active = r.Ticket
		s.events[len(s.events)-1].turn = r.Ticket
	}
}
func (s *session) trackDone() {
	s.tracking.active = 0
}

// Never consult current busy state or the last session message. Only the
// contiguous interval bounded by this admission and its own finishPrompt counts.
func (s *session) turnResult(r turnReceipt) (turnReceipt, error) {
	if r.Scope == "" || r.Scope != s.tracking.scope || r.ID != s.info.ID || r.Ticket <= 0 || r.Prompt <= s.tracking.floor {
		return turnReceipt{}, errTurn
	}
	next := r.Prompt
	pending := s.tracking.active == r.Ticket
	var reply strings.Builder
	for _, e := range s.events {
		if e.Seq < next {
			continue
		}
		if e.Seq != next || e.turn != r.Ticket {
			return turnReceipt{}, errTurn
		}
		next++
		if e.Seq == r.Prompt {
			if e.Kind != "prompt" {
				return turnReceipt{}, errTurn
			}
			continue
		}
		switch e.Kind {
		case "prompt", "error", "exit":
			return turnReceipt{}, errTurn
		case "update":
			// Polls validate the cursor while running. Decode the transcript once
			// a terminal boundary exists, rather than on every streaming poll.
			if pending {
				continue
			}
			var u struct {
				SessionUpdate string
				Content       json.RawMessage
			}
			if json.Unmarshal(e.Data, &u) != nil || u.SessionUpdate == "user_message_chunk" {
				return turnReceipt{}, errTurn
			}
			if u.SessionUpdate == "agent_message_chunk" && len(u.Content) > 0 {
				var c struct{ Type, Text string }
				if json.Unmarshal(u.Content, &c) == nil && (c.Type == "" || c.Type == "text") && c.Text != "" {
					if r.ReplySeq == 0 {
						r.ReplySeq = e.Seq
					}
					reply.WriteString(c.Text)
				}
			}
		case "done":
			var d struct{ StopReason, Error string }
			if json.Unmarshal(e.Data, &d) != nil {
				return turnReceipt{}, errTurn
			}
			r.Done = e.Seq
			r.Reply = reply.String()
			r.StopReason = d.StopReason
			r.Error = d.Error
			return r, nil
		}
	}
	if next == r.Prompt || !pending || next != s.seq+1 {
		return turnReceipt{}, errTurn
	}
	return r, nil
}

func (m *Manager) turnsHTTP(w http.ResponseWriter, r *http.Request, id string) {
	w.Header().Set("Cache-Control", "no-store")
	result, err := m.readTurn(r, id)
	if err != nil {
		writeJSON(w, 200, map[string]any{"success": false, "error": err.Error()})
		return
	}
	writeJSON(w, 200, map[string]any{"success": true, "turn": result})
}
func (m *Manager) readTurn(r *http.Request, id string) (turnReceipt, error) {
	if !m.accountGate.TryRLock() {
		return turnReceipt{}, errTurn
	}
	defer m.accountGate.RUnlock()
	s := m.session(id)
	if s == nil {
		return turnReceipt{}, errTurn
	}
	s.mu.Lock()
	defer s.mu.Unlock()
	q := r.URL.Query()
	if len(q) == 0 {
		return s.ticket(id)
	}
	ticket, _ := strconv.ParseInt(q.Get("ticket"), 10, 64)
	prompt, _ := strconv.ParseInt(q.Get("prompt"), 10, 64)
	return s.turnResult(turnReceipt{ID: id, Scope: q.Get("scope"), Ticket: ticket, Prompt: prompt})
}
