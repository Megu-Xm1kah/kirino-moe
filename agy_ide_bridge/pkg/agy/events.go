package agy

import (
	"context"
	"encoding/base64"
	"encoding/json"
	"errors"
	"net/http"
	"strconv"
	"strings"
	"time"
)

type event struct {
	turn          int64           // internal only, never populated by ACP history replay
	Seq           int64           `json:"seq"`
	Kind          string          `json:"kind"`
	Data          json.RawMessage `json:"data"`
	HistoryBefore int             `json:"historyBefore"`
}

func (s *session) emitLocked(kind string, value any) {
	data, err := json.Marshal(value)
	if err != nil {
		return
	}
	if s.seq == 0 {
		s.seq = time.Now().UnixMicro()
	}
	s.seq++
	// Only complete rows preceding the current message are safe to prepend
	// when eviction leaves the client in the middle of a streamed chunk.
	s.events = append(s.events, event{Seq: s.seq, Kind: kind, Data: data, HistoryBefore: s.closedMessages, turn: s.tracking.active})
	s.eventBytes += len(data)
	for len(s.events) > 1 && (len(s.events) > 8192 || s.eventBytes > 32<<20) {
		s.eventBytes -= len(s.events[0].Data)
		s.events[0] = event{}
		s.events = s.events[1:]
		s.truncated = true
	}
	if s.changed != nil {
		close(s.changed)
		s.changed = nil
	}
}

func (m *Manager) eventsHTTP(ctx context.Context, w http.ResponseWriter, r *http.Request, id string) {
	after, err := parseCursor(r.URL.Query().Get("after"))
	if err != nil || after < 0 {
		writeJSON(w, 400, map[string]any{"success": false, "error": "invalid cursor"})
		return
	}
	if err = m.ensureHistory(ctx, id, m.sessionFor(id)); err != nil {
		writeJSON(w, 200, map[string]any{"success": false, "error": err.Error()})
		return
	}
	s := m.sessionFor(id)
	wait := min(25, max(0, queryInt(r, "wait", 0)))
	limit := min(512, max(1, queryInt(r, "limit", 200)))
	s.mu.Lock()
	if wait > 0 && after == s.seq {
		if s.changed == nil {
			s.changed = make(chan struct{})
		}
		changed := s.changed
		s.mu.Unlock()
		select {
		case <-ctx.Done():
			return
		case <-time.After(time.Duration(wait) * time.Second):
		case <-changed:
		}
		s.mu.Lock()
	}
	reset := after > s.seq || after != 0 && len(s.events) > 0 && after < s.events[0].Seq-1
	if reset {
		after = 0
	}
	rows := []event{}
	size := 0
	for _, e := range s.events {
		if e.Seq <= after {
			continue
		}
		rows = append(rows, e)
		after = e.Seq
		size += len(e.Data)
		if len(rows) >= limit || size >= 2<<20 {
			break
		}
	}
	result := map[string]any{"success": true, "events": rows, "next": after, "more": after < s.seq, "reset": reset, "truncated": s.truncated, "busy": s.busy, "stopReason": s.stopReason, "lastError": s.lastErr}
	s.mu.Unlock()
	result["permissions"] = m.PendingPermissions(id)
	writeJSON(w, 200, result)
}

func parseCursor(raw string) (int64, error) {
	if raw == "" {
		return 0, nil
	}
	return strconv.ParseInt(raw, 10, 64)
}

type promptBody struct {
	Scope       string            `json:"scope"`
	Ticket      int64             `json:"ticket"`
	Text        string            `json:"text"`
	Attachments []json.RawMessage `json:"attachments"`
}

func (b promptBody) blocks() ([]any, error) {
	blocks := []any{}
	if strings.TrimSpace(b.Text) != "" {
		blocks = append(blocks, map[string]string{"type": "text", "text": b.Text})
	}
	for _, raw := range b.Attachments {
		var c struct {
			Type, Data, MimeType, URI, Name string
			Resource                        struct {
				URI        string
				Text, Blob *string
			}
		}
		if json.Unmarshal(raw, &c) != nil {
			return nil, errors.New("invalid ACP attachment")
		}
		switch c.Type {
		case "image", "audio":
			if c.Data == "" || !strings.HasPrefix(c.MimeType, c.Type+"/") {
				return nil, errors.New("missing data or invalid mimeType")
			}
			if _, err := base64.StdEncoding.DecodeString(c.Data); err != nil {
				return nil, errors.New("invalid attachment base64")
			}
		case "resource_link":
			if c.URI == "" || c.Name == "" {
				return nil, errors.New("resource link needs uri and name")
			}
		case "resource":
			if c.Resource.URI == "" || (c.Resource.Text == nil) == (c.Resource.Blob == nil) {
				return nil, errors.New("resource needs uri and either text or blob")
			}
			if c.Resource.Blob != nil {
				if _, err := base64.StdEncoding.DecodeString(*c.Resource.Blob); err != nil {
					return nil, errors.New("invalid resource base64")
				}
			}
		default:
			return nil, errors.New("unsupported ACP attachment")
		}
		blocks = append(blocks, raw)
	}
	if len(blocks) == 0 {
		return nil, errors.New("text or attachments required")
	}
	return blocks, nil
}

// Steering interrupts the current turn and waits for its actual completion
// before issuing a new prompt. Never submit two prompts concurrently.
func (m *Manager) interrupt(ctx context.Context, id string, s *session) error {
	s.mu.Lock()
	done, busy := s.turnDone, s.busy
	s.mu.Unlock()
	if !busy {
		return nil
	}
	if err := m.Cancel(ctx, id); err != nil {
		return err
	}
	select {
	case <-done:
		return nil
	case <-ctx.Done():
		return ctx.Err()
	}
}
