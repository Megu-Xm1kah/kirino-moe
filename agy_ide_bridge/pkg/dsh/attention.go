package dsh

import (
	"encoding/json"
	"errors"
	"path"
	"strings"

	"gemini-server/pkg/attention"
)

// What dsh tells the app's attention feed (package attention; the app's notifications, in-app banner and floating pet):
// approvals, questions and plan reviews waiting in a chat, the step a chat is on, and how its turns end. Read from the
// lines the bridge already receives, nothing is polled. Subagent chats are left out (their parent chat reports).

// attnState is what the feed needs between events (evMu).
type attnState struct {
	final    map[string]string // chat → the latest answer text of the running turn
	children map[string]bool   // subagent chats
}

// dshQuestion is one question of a user-question/ask request.
type dshQuestion struct {
	ID          string `json:"id"`
	Header      string `json:"header"`
	Question    string `json:"question"`
	Detail      string `json:"detail"`
	MultiSelect bool   `json:"multiSelect"`
	MultiSnake  bool   `json:"multi_select"`
	Options     []struct {
		Label string `json:"label"`
	} `json:"options"`
	Intent struct {
		Kind    string `json:"kind"`
		Approve string `json:"approve"`
	} `json:"intent"`
}

func questionsOf(params json.RawMessage) []dshQuestion {
	var p struct {
		Questions []dshQuestion `json:"questions"`
	}
	_ = json.Unmarshal(params, &p)
	return p.Questions
}

// attnRequestLocked: [req] (an approval, a question or a plan review) now waits for the user. evMu is held.
func (m *Manager) attnRequestLocked(req *PendingRequest) {
	if req.SessionID == "" || m.attn.children[req.SessionID] {
		return
	}
	it := attention.Item{ID: req.Key, Kind: attention.Approval}
	switch req.Method {
	case "approval/request":
		var p struct {
			ToolName string          `json:"toolName"`
			Reason   string          `json:"reason"`
			Input    json.RawMessage `json:"input"`
		}
		_ = json.Unmarshal(req.Params, &p)
		it.Tool, it.Detail = p.ToolName, p.Reason
		_, it.Text = stepOf(p.ToolName, string(p.Input))
		if it.Text == "" {
			it.Text, it.Detail = p.ToolName, ""
			if it.Text == "" {
				it.Text = p.Reason
			}
		}
	case "user-question/ask":
		qs := questionsOf(req.Params)
		if len(qs) == 0 {
			return
		}
		q := qs[0]
		it.Kind, it.Text = attention.Question, firstNonEmpty(q.Question, q.Header)
		if q.Intent.Kind == "plan-review" {
			// the plan itself is what the user approves
			it.Kind, it.Text = attention.Plan, firstNonEmpty(q.Detail, q.Question)
		} else if len(qs) == 1 && !q.MultiSelect && !q.MultiSnake && len(q.Options) >= 2 && len(q.Options) <= 4 {
			// a simple question can be answered from the notification or the pet
			for _, o := range q.Options {
				if o.Label == "" {
					it.Options = nil
					break
				}
				it.Options = append(it.Options, o.Label)
			}
		}
	default:
		return
	}
	attention.Default().AddWaiting(attention.DSH, req.SessionID, it)
}

// attnEventLocked reads one session event of chat [sid]. evMu is held.
func (m *Manager) attnEventLocked(sid, typ string, data json.RawMessage) {
	if sid == "" {
		return
	}
	if typ == "subagent/descriptor" {
		// a subagent chat's first event
		m.attn.children[sid] = true
	}
	if m.attn.children[sid] {
		return
	}
	feed := attention.Default()
	switch typ {
	case "turn/start":
		delete(m.attn.final, sid)
		feed.TurnStarted(attention.DSH, sid)
	case "tool/call":
		var d struct {
			Name      string `json:"name"`
			Arguments string `json:"arguments"`
		}
		if json.Unmarshal(data, &d) == nil && d.Name != "" {
			if kind, text := stepOf(d.Name, d.Arguments); kind != "" {
				feed.SetStep(attention.DSH, sid, kind, text)
			}
		}
	case "assistant/message":
		var d struct {
			Message struct {
				Content []struct {
					Type string `json:"type"`
					Text string `json:"text"`
				} `json:"content"`
			} `json:"message"`
		}
		if json.Unmarshal(data, &d) == nil {
			var b strings.Builder
			for _, c := range d.Message.Content {
				if c.Type == "text" {
					b.WriteString(c.Text)
				}
			}
			if t := strings.TrimSpace(b.String()); t != "" {
				m.attn.final[sid] = attention.Clip(t)
			}
		}
	case "turn/end":
		var d struct {
			Reason struct {
				Kind  string `json:"kind"`
				Error struct {
					Message string `json:"message"`
				} `json:"error"`
			} `json:"reason"`
		}
		_ = json.Unmarshal(data, &d)
		state, why := attention.Done, ""
		switch d.Reason.Kind {
		case "aborted":
			state = attention.Stopped
		case "error":
			state, why = attention.Failed, d.Reason.Error.Message
		}
		final := m.attn.final[sid]
		delete(m.attn.final, sid)
		feed.TurnEnded(attention.DSH, sid, state, final, why)
	}
}

// stepOf words a dsh tool call for the feed: a step kind ("run", "read", "edit", "search", "web", "agent", "plan",
// "tool") and what it works on.
func stepOf(name, arguments string) (string, string) {
	var a map[string]interface{}
	_ = json.Unmarshal([]byte(arguments), &a)
	arg := func(keys ...string) string {
		for _, k := range keys {
			if v, ok := a[k].(string); ok && strings.TrimSpace(v) != "" {
				return strings.TrimSpace(v)
			}
		}
		return ""
	}
	file := func() string {
		if f := arg("file_path", "path"); f != "" {
			return path.Base(f)
		}
		return ""
	}
	switch {
	case name == "bash" || name == "job_output" || name == "job_kill":
		return "run", arg("command", "description", "job_id")
	case name == "read" || name == "read_image":
		return "read", file()
	case name == "write" || name == "edit" || name == "apply_patch":
		return "edit", file()
	case name == "grep" || name == "glob":
		return "search", arg("pattern")
	case name == "web_fetch" || name == "web_search":
		return "web", arg("url", "query")
	case name == "subagent" || name == "wait_agent" || name == "send_message":
		return "agent", arg("description", "name", "message")
	case name == "todo_write" || name == "exit_plan_mode":
		return "plan", ""
	case name == "ask_user_question":
		return "", "" // the question itself waits as an item
	case strings.HasPrefix(name, "mcp__"):
		// mcp__<server>__<tool>
		parts := strings.SplitN(strings.TrimPrefix(name, "mcp__"), "__", 2)
		if len(parts) == 2 {
			return "tool", parts[0] + " · " + parts[1]
		}
		return "tool", name
	}
	return "tool", name
}

func firstNonEmpty(values ...string) string {
	for _, v := range values {
		if strings.TrimSpace(v) != "" {
			return strings.TrimSpace(v)
		}
	}
	return ""
}

// AnswerAttention answers a waiting item from outside the chat (a notification, the floating pet), with the same
// answers the chat screen sends: approvals approve or deny, a simple question takes one of its options, a plan review
// approves the plan or keeps planning (deny, its message sent as the note).
func (m *Manager) AnswerAttention(a attention.Answer) error {
	m.evMu.Lock()
	req, ok := m.pending[a.ItemID]
	m.evMu.Unlock()
	if !ok {
		return errors.New("this request was already answered or has expired")
	}
	var result interface{}
	switch req.Method {
	case "approval/request":
		if a.Action == "answer" {
			return errors.New("approve or deny this request")
		}
		outcome := "rejected"
		if a.Action == "approve" {
			outcome = "allowed-once"
		}
		result = map[string]string{"outcome": outcome}
	case "user-question/ask":
		qs := questionsOf(req.Params)
		if len(qs) == 0 {
			return errors.New("open the chat to answer this question")
		}
		q := qs[0]
		label := ""
		if q.Intent.Kind == "plan-review" {
			switch a.Action {
			case "approve":
				label = firstNonEmpty(q.Intent.Approve, optionLabel(q, 0))
			case "deny":
				for _, o := range q.Options {
					if o.Label != q.Intent.Approve {
						label = o.Label
						break
					}
				}
			}
		} else if a.Action == "answer" && len(qs) == 1 {
			for _, o := range q.Options {
				if o.Label == a.Answer {
					label = o.Label
				}
			}
		}
		if label == "" {
			return errors.New("open the chat to answer this question")
		}
		answer := map[string]interface{}{"id": q.ID, "selected": []string{label}}
		if note := strings.TrimSpace(a.Message); note != "" {
			answer["custom"] = note
		}
		result = map[string]interface{}{"answers": []interface{}{answer}}
	default:
		return errors.New("open the chat to answer this request")
	}
	raw, err := json.Marshal(result)
	if err != nil {
		return err
	}
	return m.ReplyRequest(a.ItemID, raw, nil)
}

func optionLabel(q dshQuestion, i int) string {
	if i < len(q.Options) {
		return q.Options[i].Label
	}
	return ""
}
