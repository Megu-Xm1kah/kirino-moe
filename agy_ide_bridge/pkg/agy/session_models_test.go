package agy

import (
	"bufio"
	"context"
	"encoding/json"
	"io"
	"os"
	"path/filepath"
	"strings"
	"sync"
	"testing"
	"time"
)

func TestSessionModelsPersistenceRoundTrip(t *testing.T) {
	home := t.TempDir()
	m1 := NewManager(Options{HomeDir: home})

	m1.saveSessionModel("", "gemini-helium-low", "low")
	m1.saveSessionModel("empty-both", "", "")
	m1.saveSessionModel("sess-1", "gemini-helium-low", "low")
	m1.saveSessionModel("sess-2", "gemini-4-neon-high", "high")

	if _, _, ok := m1.savedSessionModel("empty-both"); ok {
		t.Fatal("expected empty model and effort not to be persisted")
	}

	m2 := NewManager(Options{HomeDir: home})
	model, effort, ok := m2.savedSessionModel("sess-1")
	if !ok {
		t.Fatal("expected sess-1 to be restored from disk")
	}
	if model != "gemini-helium-low" || effort != "low" {
		t.Fatalf("got (%q, %q), want (gemini-helium-low, low)", model, effort)
	}

	model2, effort2, ok := m2.savedSessionModel("sess-2")
	if !ok || model2 != "gemini-4-neon-high" || effort2 != "high" {
		t.Fatalf("got (%q, %q, %v), want (gemini-4-neon-high, high, true)", model2, effort2, ok)
	}
}

func TestTranscriptLastModel(t *testing.T) {
	home := t.TempDir()
	sessionID := "abc-123"
	logDir := filepath.Join(home, ".gemini", "antigravity-cli", "brain", sessionID, ".system_generated", "logs")
	if err := os.MkdirAll(logDir, 0o700); err != nil {
		t.Fatal(err)
	}
	longContent := strings.Repeat("x", 120*1024)
	lines := []string{
		`{"type":"USER_INPUT","content":"` + longContent + `"}`,
		`{"type":"PLANNER_RESPONSE","model":"gemini-4-neon-high","content":"first"}`,
		`{"type":"PLANNER_RESPONSE","model":"","content":"ignored-empty"}`,
		`{"type":"TOOL_RESULT","model":"should-ignore-non-planner"}`,
		`{"type":"PLANNER_RESPONSE","model":"gemini-helium-low","content":"last"}`,
	}
	logPath := filepath.Join(logDir, "transcript_full.jsonl")
	if err := os.WriteFile(logPath, []byte(strings.Join(lines, "\n")+"\n"), 0o600); err != nil {
		t.Fatal(err)
	}

	if got := transcriptLastModel(home, sessionID); got != "gemini-helium-low" {
		t.Fatalf("transcriptLastModel = %q, want gemini-helium-low", got)
	}

	for _, bad := range []string{"", " ", "../evil", "a/b", `a\b`, "foo..bar"} {
		if got := transcriptLastModel(home, bad); got != "" {
			t.Fatalf("transcriptLastModel(%q) = %q, want empty", bad, got)
		}
	}
}

func TestLoadHistoryRestoresModelFromTranscript(t *testing.T) {
	home := t.TempDir()
	sessionID := "restore-sess"
	logDir := filepath.Join(home, ".gemini", "antigravity-cli", "brain", sessionID, ".system_generated", "logs")
	if err := os.MkdirAll(logDir, 0o700); err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(
		filepath.Join(logDir, "transcript_full.jsonl"),
		[]byte(`{"type":"PLANNER_RESPONSE","model":"gemini-helium-low"}`+"\n"),
		0o600,
	); err != nil {
		t.Fatal(err)
	}

	clientR, serverW := io.Pipe()
	serverR, clientW := io.Pipe()
	t.Cleanup(func() {
		_ = clientR.Close()
		_ = clientW.Close()
		_ = serverR.Close()
		_ = serverW.Close()
	})

	var mu sync.Mutex
	var setModelCalls []string
	var currentModel = "gemini-4-neon-high"

	p := &process{
		gen:     1,
		stdin:   clientW,
		done:    make(chan struct{}),
		pending: map[int64]chan rpcResponse{},
		loaded:  map[string]bool{},
	}
	m := NewManager(Options{HomeDir: home, WorkspaceDir: home})
	m.proc = p

	// Client reader loop forwarding RPC responses into p.pending.
	go func() {
		rd := bufio.NewReader(clientR)
		for {
			line, err := rd.ReadBytes('\n')
			if err != nil {
				return
			}
			var msg struct {
				ID     *int64          `json:"id"`
				Result json.RawMessage `json:"result"`
				Error  *RPCError       `json:"error"`
			}
			if json.Unmarshal(line, &msg) != nil || msg.ID == nil {
				continue
			}
			p.mu.Lock()
			ch := p.pending[*msg.ID]
			delete(p.pending, *msg.ID)
			p.mu.Unlock()
			if ch != nil {
				ch <- rpcResponse{result: msg.Result, err: msg.Error}
			}
		}
	}()

	// Stub ACP server loop.
	go func() {
		rd := bufio.NewReader(serverR)
		for {
			line, err := rd.ReadBytes('\n')
			if err != nil {
				return
			}
			var req struct {
				ID     int64           `json:"id"`
				Method string          `json:"method"`
				Params json.RawMessage `json:"params"`
			}
			if json.Unmarshal(line, &req) != nil {
				continue
			}
			var result interface{}
			switch req.Method {
			case "session/load":
				// Signal end of replay right away via usage_update notification.
				notif, _ := json.Marshal(map[string]interface{}{
					"jsonrpc": "2.0",
					"method":  "session/update",
					"params": map[string]interface{}{
						"sessionId": sessionID,
						"update":    map[string]interface{}{"sessionUpdate": "usage_update"},
					},
				})
				_, _ = serverW.Write(append(notif, '\n'))
				result = map[string]interface{}{
					"sessionId": sessionID,
					"models": map[string]interface{}{
						"currentModelId": "gemini-4-neon-high",
						"availableModels": []map[string]string{
							{"modelId": "gemini-4-neon-high", "name": "Neon High"},
							{"modelId": "gemini-helium-low", "name": "Helium Low"},
						},
					},
				}
			case "session/set_model":
				var params struct {
					ModelID string `json:"modelId"`
				}
				_ = json.Unmarshal(req.Params, &params)
				mu.Lock()
				setModelCalls = append(setModelCalls, params.ModelID)
				currentModel = params.ModelID
				mu.Unlock()
				result = map[string]interface{}{
					"models": map[string]interface{}{
						"currentModelId": params.ModelID,
					},
				}
			default:
				result = map[string]interface{}{}
			}
			resp, _ := json.Marshal(map[string]interface{}{
				"jsonrpc": "2.0",
				"id":      req.ID,
				"result":  result,
			})
			_, _ = serverW.Write(append(resp, '\n'))
		}
	}()

	s := m.sessionFor(sessionID)
	ctx, cancel := context.WithTimeout(context.Background(), 5*time.Second)
	defer cancel()
	if err := m.loadHistory(ctx, sessionID, s); err != nil {
		t.Fatalf("loadHistory failed: %v", err)
	}

	mu.Lock()
	calls := append([]string(nil), setModelCalls...)
	gotServerModel := currentModel
	mu.Unlock()
	if len(calls) != 1 || calls[0] != "gemini-helium-low" {
		t.Fatalf("session/set_model calls = %v, want [gemini-helium-low]", calls)
	}
	if gotServerModel != "gemini-helium-low" {
		t.Fatalf("server model = %q, want gemini-helium-low", gotServerModel)
	}

	status, err := m.Status(ctx, sessionID)
	if err != nil {
		t.Fatalf("Status failed: %v", err)
	}
	if status.Model != "gemini-helium-low" {
		t.Fatalf("Status().Model = %q, want gemini-helium-low", status.Model)
	}
}
