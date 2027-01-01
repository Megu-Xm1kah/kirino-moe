package agy

// A fake ACP server for the manager tests: the test binary re-runs itself as
// `-test.run=TestFakeACP` (Manager.Args) with AGY_FAKE_ACP=1, and this file
// speaks just enough ACP over stdin/stdout to exercise the client.

import (
	"bufio"
	"encoding/json"
	"fmt"
	"io"
	"os"
	"strings"
	"sync"
	"testing"
	"time"
)

// TestFakeACP is the fake ACP server when the manager starts it as a child,
// and a skipped test otherwise.
func TestFakeACP(t *testing.T) {
	if os.Getenv("AGY_FAKE_ACP") != "1" {
		t.Skip("the fake ACP server runs only as a child process")
	}
	fakeACPMain(os.Stdin, os.Stdout)
	// The test framework prints "PASS" on stdout when the test returns, and
	// stdout is the JSON-RPC stream: leave without letting it.
	os.Exit(0)
}

type fakeACP struct {
	out    io.Writer
	logTo  string
	writeM sync.Mutex

	mu          sync.Mutex
	seq         int
	cancels     map[string]chan struct{}
	perms       map[string]chan string
	sessions    map[string]bool
	partialSent bool
}

func fakeACPMain(in io.Reader, out io.Writer) {
	s := &fakeACP{
		out:      out,
		logTo:    os.Getenv("AGY_FAKE_LOG"),
		cancels:  map[string]chan struct{}{},
		perms:    map[string]chan string{},
		sessions: map[string]bool{},
	}
	rd := bufio.NewReader(in)
	for {
		line, err := rd.ReadBytes('\n')
		if len(line) > 0 {
			s.handle(line)
		}
		if err != nil {
			if gate := os.Getenv("AGY_FAKE_EXIT_GATE"); gate != "" {
				deadline := time.Now().Add(5 * time.Second)
				for time.Now().Before(deadline) {
					if _, err := os.Stat(gate); err == nil {
						break
					}
					time.Sleep(time.Millisecond)
				}
			}
			return
		}
	}
}

func (s *fakeACP) log(format string, args ...interface{}) {
	if s.logTo == "" {
		return
	}
	f, err := os.OpenFile(s.logTo, os.O_APPEND|os.O_CREATE|os.O_WRONLY, 0o644)
	if err != nil {
		return
	}
	defer f.Close()
	fmt.Fprintf(f, format+"\n", args...)
}

func (s *fakeACP) send(v interface{}) {
	b, err := json.Marshal(v)
	if err != nil {
		return
	}
	s.writeM.Lock()
	defer s.writeM.Unlock()
	_, _ = s.out.Write(append(b, '\n'))
}

func (s *fakeACP) reply(id string, result interface{}) {
	s.send(map[string]interface{}{"jsonrpc": "2.0", "id": json.RawMessage(id), "result": result})
}

func (s *fakeACP) replyErr(id string, code int, message string) {
	s.send(map[string]interface{}{"jsonrpc": "2.0", "id": json.RawMessage(id), "error": map[string]interface{}{"code": code, "message": message}})
}

func (s *fakeACP) update(sessionID string, update map[string]interface{}) {
	s.send(map[string]interface{}{
		"jsonrpc": "2.0", "method": "session/update",
		"params": map[string]interface{}{"sessionId": sessionID, "update": update},
	})
}

func fakeModels() map[string]interface{} {
	return map[string]interface{}{
		"currentModelId":  "fake-model",
		"availableModels": []map[string]string{{"modelId": "fake-model", "name": "Fake Model"}},
	}
}

func fakeModes() map[string]interface{} {
	return map[string]interface{}{
		"currentModeId": "default",
		"availableModes": []map[string]string{
			{"id": "default", "name": "Default"},
			{"id": "plan", "name": "Plan"},
		},
	}
}

func fakeConfigOptions() []map[string]interface{} {
	return []map[string]interface{}{
		{"id": "model", "name": "Model", "category": "model", "type": "select", "currentValue": "fake-model",
			"options": []map[string]string{{"value": "fake-model", "name": "Fake Model"}}},
		{"id": "thought_level", "name": "Thinking Level", "category": "thought_level", "type": "select",
			"currentValue": "medium", "options": []map[string]string{{"value": "low"}, {"value": "medium"}, {"value": "high"}}},
	}
}

// fakeSessionResult is what session/new, resume and load answer: models and
// config options, or only the config options with AGY_FAKE_NO_MODEL_STATE=1.
func fakeSessionResult(sid string) map[string]interface{} {
	res := map[string]interface{}{"sessionId": sid, "configOptions": fakeConfigOptions()}
	if os.Getenv("AGY_FAKE_NO_MODEL_STATE") != "1" {
		res["models"] = fakeModels()
	}
	if os.Getenv("AGY_FAKE_NO_MODES") != "1" {
		res["modes"] = fakeModes()
	}
	return res
}

func (s *fakeACP) handle(line []byte) {
	var msg struct {
		ID     json.RawMessage `json:"id"`
		Method string          `json:"method"`
		Params json.RawMessage `json:"params"`
		Result json.RawMessage `json:"result"`
	}
	if json.Unmarshal(line, &msg) != nil {
		return
	}
	id := string(msg.ID)
	hasID := id != "" && id != "null"
	idKey := strings.Trim(id, `"`)
	if msg.Method == "" {
		if !hasID {
			return
		}
		// a reply to a server→client request (the permission answer)
		s.mu.Lock()
		ch := s.perms[idKey]
		s.mu.Unlock()
		if ch == nil {
			return
		}
		var res struct {
			Outcome struct {
				OptionID string `json:"optionId"`
			} `json:"outcome"`
		}
		_ = json.Unmarshal(msg.Result, &res)
		select {
		case ch <- res.Outcome.OptionID:
		default:
		}
		return
	}
	s.log("%s %s", msg.Method, string(msg.Params))
	switch msg.Method {
	case "initialize":
		if gate := os.Getenv("AGY_FAKE_INIT_GATE"); gate != "" {
			deadline := time.Now().Add(10 * time.Second)
			for time.Now().Before(deadline) {
				if _, err := os.Stat(gate); err == nil {
					break
				}
				time.Sleep(time.Millisecond)
			}
		}
		s.reply(id, map[string]interface{}{
			"protocolVersion": 1,
			"agentCapabilities": map[string]interface{}{
				"loadSession": true,
				"sessionCapabilities": map[string]interface{}{
					"list": map[string]interface{}{}, "load": map[string]interface{}{},
					"resume": map[string]interface{}{}, "close": map[string]interface{}{},
				},
			},
		})
	case "session/new", "session/fork":
		if os.Getenv("AGY_FAKE_AUTH_ERR") == "1" {
			s.replyErr(id, -32000, "Authentication required")
			return
		}
		s.mu.Lock()
		s.seq++
		sid := fmt.Sprintf("s-%d", s.seq)
		s.sessions[sid] = true
		s.mu.Unlock()
		s.reply(id, fakeSessionResult(sid))
		s.update(sid, map[string]interface{}{"sessionUpdate": "usage_update", "used": 0, "size": 1000})
	case "session/list":
		if os.Getenv("AGY_FAKE_SLOW_LIST") == "1" {
			time.Sleep(500 * time.Millisecond)
		}
		if os.Getenv("AGY_FAKE_NO_SESSIONS") == "1" {
			s.reply(id, map[string]interface{}{"sessions": []map[string]interface{}{}})
			return
		}
		s.reply(id, map[string]interface{}{"sessions": []map[string]interface{}{
			{"sessionId": "s-older", "cwd": "/w", "title": "older", "updatedAt": "2026-01-01T10:00:00Z"},
			{"sessionId": "s-newer", "cwd": "/w", "title": "newer", "updatedAt": "2026-01-02T10:00:00Z"},
		}})
	case "session/resume":
		if os.Getenv("AGY_FAKE_AUTH_ERR") == "1" {
			s.replyErr(id, -32000, "Authentication required")
			return
		}
		var p struct {
			SessionID string `json:"sessionId"`
		}
		_ = json.Unmarshal(msg.Params, &p)
		s.reply(id, fakeSessionResult(p.SessionID))
	case "session/load":
		if os.Getenv("AGY_FAKE_AUTH_ERR") == "1" {
			s.replyErr(id, -32000, "Authentication required")
			return
		}
		var p struct {
			SessionID string `json:"sessionId"`
		}
		_ = json.Unmarshal(msg.Params, &p)
		if p.SessionID == "cancel-once" && !s.partialSent {
			s.partialSent = true
			s.reply(id, fakeSessionResult(p.SessionID))
			s.update(p.SessionID, map[string]interface{}{"sessionUpdate": "user_message_chunk",
				"content": map[string]string{"type": "text", "text": "interrupted"}})
			return
		}
		if p.SessionID == "partial-once" && !s.partialSent {
			s.partialSent = true
			s.update(p.SessionID, map[string]interface{}{"sessionUpdate": "user_message_chunk",
				"content": map[string]string{"type": "text", "text": "abandoned"}})
			s.replyErr(id, -32001, "partial replay")
			return
		}
		s.reply(id, fakeSessionResult(p.SessionID))
		go func() {
			time.Sleep(30 * time.Millisecond)
			if os.Getenv("AGY_FAKE_LOAD_MODE_UPDATE") == "1" {
				s.update(p.SessionID, map[string]interface{}{"sessionUpdate": "current_mode_update", "currentModeId": "plan"})
			}
			s.update(p.SessionID, map[string]interface{}{"sessionUpdate": "user_message_chunk",
				"content": map[string]string{"type": "text", "text": "hello from history"}})
			s.update(p.SessionID, map[string]interface{}{"sessionUpdate": "agent_message_chunk",
				"content": map[string]string{"type": "text", "text": "hi from history"}})
			s.update(p.SessionID, map[string]interface{}{"sessionUpdate": "usage_update", "used": 42, "size": 1000})
		}()
	case "session/prompt":
		var p struct {
			SessionID string `json:"sessionId"`
			Prompt    []struct {
				Text string `json:"text"`
			} `json:"prompt"`
		}
		_ = json.Unmarshal(msg.Params, &p)
		text := ""
		if len(p.Prompt) > 0 {
			text = p.Prompt[0].Text
		}
		var cancel chan struct{}
		if strings.Contains(text, "wait") {
			// register before the turn starts, so a cancel sent right after the
			// prompt is not lost
			cancel = make(chan struct{}, 1)
			s.mu.Lock()
			s.cancels[p.SessionID] = cancel
			s.mu.Unlock()
		}
		go s.runTurn(id, p.SessionID, text, cancel)
	case "session/cancel":
		var p struct {
			SessionID string `json:"sessionId"`
		}
		_ = json.Unmarshal(msg.Params, &p)
		s.mu.Lock()
		ch := s.cancels[p.SessionID]
		s.mu.Unlock()
		if ch != nil {
			select {
			case ch <- struct{}{}:
			default:
			}
		}
	case "session/set_model":
		if os.Getenv("AGY_FAKE_NO_SET_MODEL") == "1" {
			s.replyErr(id, -32601, "method not found: session/set_model")
			return
		}
		var p struct {
			ModelID string `json:"modelId"`
		}
		_ = json.Unmarshal(msg.Params, &p)
		s.reply(id, map[string]interface{}{})
		s.update("", map[string]interface{}{"sessionUpdate": "config_option_update", "configOptions": fakeConfigOptions()})
	case "session/set_mode":
		var p struct {
			SessionID string `json:"sessionId"`
			ModeID    string `json:"modeId"`
		}
		_ = json.Unmarshal(msg.Params, &p)
		if os.Getenv("AGY_FAKE_SLOW_SET_MODE") == "1" {
			time.Sleep(50 * time.Millisecond)
		}
		if reject := os.Getenv("AGY_FAKE_REJECT_MODE"); reject != "" && p.ModeID == reject {
			s.replyErr(id, -32000, "mode rejected")
			return
		}
		s.reply(id, map[string]interface{}{})
	case "session/set_config_option":
		var choice struct{ ConfigID, Value string }
		_ = json.Unmarshal(msg.Params, &choice)
		options := fakeConfigOptions()
		for _, o := range options {
			if o["id"] == choice.ConfigID {
				o["currentValue"] = choice.Value
			}
		}
		s.reply(id, map[string]interface{}{"configOptions": options})
	case "session/close":
		if os.Getenv("AGY_FAKE_CLOSE_MISSING") == "1" {
			s.replyErr(id, -32000, "Session not found")
			return
		}
		s.reply(id, map[string]interface{}{})
	default:
		if hasID {
			s.replyErr(id, -32601, "method not found: "+msg.Method)
		}
	}
}

func (s *fakeACP) runTurn(id, sid, text string, cancel chan struct{}) {
	if strings.Contains(text, "mode-update") {
		s.update(sid, map[string]interface{}{"sessionUpdate": "current_mode_update", "currentModeId": "plan"})
		s.reply(id, map[string]string{"stopReason": "end_turn"})
		return
	}
	if strings.Contains(text, "perm") {
		s.update(sid, map[string]interface{}{"sessionUpdate": "agent_message_chunk",
			"content": map[string]string{"type": "text", "text": "checking permission"}})
		ch := make(chan string, 1)
		s.mu.Lock()
		s.perms["perm-1"] = ch
		s.mu.Unlock()
		s.send(map[string]interface{}{
			"jsonrpc": "2.0", "id": "perm-1", "method": "session/request_permission",
			"params": map[string]interface{}{
				"sessionId": sid,
				"toolCall":  map[string]interface{}{"toolCallId": "call-1", "name": "run_command", "title": "echo hi", "kind": "execute"},
				"options": []map[string]string{
					{"optionId": "allow", "name": "Allow", "kind": "allow_once"},
					{"optionId": "deny", "name": "Deny", "kind": "reject_once"},
				},
			},
		})
		answer := <-ch
		s.update(sid, map[string]interface{}{"sessionUpdate": "agent_message_chunk",
			"content": map[string]string{"type": "text", "text": "permission: " + answer}})
		s.reply(id, map[string]string{"stopReason": "end_turn"})
		return
	}
	if strings.Contains(text, "wait") {
		s.update(sid, map[string]interface{}{"sessionUpdate": "agent_message_chunk",
			"content": map[string]string{"type": "text", "text": "waiting for cancel"}})
		select {
		case <-cancel:
			s.reply(id, map[string]string{"stopReason": "cancelled"})
		case <-time.After(10 * time.Second):
			s.reply(id, map[string]string{"stopReason": "end_turn"})
		}
		s.mu.Lock()
		delete(s.cancels, sid)
		s.mu.Unlock()
		return
	}
	s.update(sid, map[string]interface{}{"sessionUpdate": "agent_message_chunk",
		"content": map[string]string{"type": "text", "text": "echo: "}})
	time.Sleep(100 * time.Millisecond)
	s.update(sid, map[string]interface{}{"sessionUpdate": "agent_message_chunk",
		"content": map[string]string{"type": "text", "text": text}})
	s.update(sid, map[string]interface{}{"sessionUpdate": "usage_update", "used": 10, "size": 1000})
	s.reply(id, map[string]string{"stopReason": "end_turn"})
}
