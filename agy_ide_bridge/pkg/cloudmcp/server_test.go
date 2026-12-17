package cloudmcp

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net/http"
	"net/http/httptest"
	"runtime"
	"strings"
	"sync"
	"sync/atomic"
	"testing"
	"time"
)

// fakeHarness is a Harness whose methods delegate to optional funcs, so each
// test sets only the behavior it cares about.
type fakeHarness struct {
	agent      string
	listFn     func(ctx context.Context) ([]Session, error)
	newFn      func(ctx context.Context, p NewParams) (Session, error)
	promptFn   func(ctx context.Context, id, text string) error
	statusFn   func(ctx context.Context, id string) (Status, error)
	messagesFn func(ctx context.Context, id string, limit, maxChars int) ([]Message, error)
	modelFn    func(ctx context.Context, id, model, effort string) (ModelResult, error)
}

func (f *fakeHarness) Name() string { return f.agent }

func (f *fakeHarness) List(ctx context.Context) ([]Session, error) {
	if f.listFn != nil {
		return f.listFn(ctx)
	}
	return nil, nil
}

func (f *fakeHarness) New(ctx context.Context, p NewParams) (Session, error) {
	if f.newFn != nil {
		return f.newFn(ctx, p)
	}
	return Session{ID: "new-1", Agent: f.agent, Title: p.Title, Directory: p.Workspace, Model: p.Model}, nil
}

func (f *fakeHarness) Prompt(ctx context.Context, id, text string) error {
	if f.promptFn != nil {
		return f.promptFn(ctx, id, text)
	}
	return nil
}

func (f *fakeHarness) Status(ctx context.Context, id string) (Status, error) {
	if f.statusFn != nil {
		return f.statusFn(ctx, id)
	}
	return Status{Session: Session{ID: id, Agent: f.agent}, State: "idle"}, nil
}

func (f *fakeHarness) Messages(ctx context.Context, id string, limit, maxChars int) ([]Message, error) {
	if f.messagesFn != nil {
		return f.messagesFn(ctx, id, limit, maxChars)
	}
	return nil, nil
}

func (f *fakeHarness) Model(ctx context.Context, id, model, effort string) (ModelResult, error) {
	if f.modelFn != nil {
		return f.modelFn(ctx, id, model, effort)
	}
	return ModelResult{ID: id, Model: model, Effort: effort}, nil
}

func post(t *testing.T, s *Server, body string) *httptest.ResponseRecorder {
	t.Helper()
	return postHeaders(t, s, body, "", "application/json")
}

// postHeaders POSTs a body with the given Origin and Content-Type; empty
// values leave the header unset.
func postHeaders(t *testing.T, s *Server, body, origin, contentType string) *httptest.ResponseRecorder {
	t.Helper()
	req := httptest.NewRequest(http.MethodPost, "/mcp/cloud", strings.NewReader(body))
	if origin != "" {
		req.Header.Set("Origin", origin)
	}
	if contentType != "" {
		req.Header.Set("Content-Type", contentType)
	}
	rec := httptest.NewRecorder()
	s.ServeHTTP(rec, req)
	return rec
}

func decodeResponse(t *testing.T, rec *httptest.ResponseRecorder) rpcResponse {
	t.Helper()
	ct := rec.Header().Get("Content-Type")
	if ct != "application/json" {
		t.Fatalf("Content-Type = %q, want application/json", ct)
	}
	var resp rpcResponse
	if err := json.Unmarshal(rec.Body.Bytes(), &resp); err != nil {
		t.Fatalf("decode response %q: %v", rec.Body.String(), err)
	}
	return resp
}

// request POSTs a JSON-RPC body and expects HTTP 200.
func request(t *testing.T, s *Server, body string) rpcResponse {
	t.Helper()
	rec := post(t, s, body)
	if rec.Code != http.StatusOK {
		t.Fatalf("status = %d, want 200; body %q", rec.Code, rec.Body.String())
	}
	return decodeResponse(t, rec)
}

// callToolResponse runs one tools/call and returns the raw JSON-RPC response.
func callToolResponse(t *testing.T, s *Server, name string, args interface{}) rpcResponse {
	t.Helper()
	params := map[string]interface{}{"name": name}
	if args != nil {
		params["arguments"] = args
	}
	body, err := json.Marshal(map[string]interface{}{"jsonrpc": "2.0", "id": 7, "method": "tools/call", "params": params})
	if err != nil {
		t.Fatal(err)
	}
	return request(t, s, string(body))
}

// callTool runs one tools/call and returns its MCP result.
func callTool(t *testing.T, s *Server, name string, args interface{}) *toolResult {
	t.Helper()
	resp := callToolResponse(t, s, name, args)
	if resp.Error != nil {
		t.Fatalf("tools/call %s: rpc error %d %s", name, resp.Error.Code, resp.Error.Message)
	}
	var res toolResult
	if err := json.Unmarshal(resp.Result, &res); err != nil {
		t.Fatalf("decode tool result: %v", err)
	}
	if len(res.Content) != 1 || res.Content[0].Type != "text" {
		t.Fatalf("unexpected content: %+v", res.Content)
	}
	return &res
}

func toolJSON(t *testing.T, res *toolResult, v interface{}) {
	t.Helper()
	if err := json.Unmarshal([]byte(res.Content[0].Text), v); err != nil {
		t.Fatalf("decode tool text %q: %v", res.Content[0].Text, err)
	}
}

type initResult struct {
	ProtocolVersion string                     `json:"protocolVersion"`
	Capabilities    map[string]json.RawMessage `json:"capabilities"`
	ServerInfo      struct {
		Name    string `json:"name"`
		Version string `json:"version"`
	} `json:"serverInfo"`
}

func initialize(t *testing.T, s *Server, version string) initResult {
	t.Helper()
	body := fmt.Sprintf(`{"jsonrpc":"2.0","id":1,"method":"initialize","params":{"protocolVersion":%q,"capabilities":{},"clientInfo":{"name":"test","version":"0"}}}`, version)
	resp := request(t, s, body)
	if resp.Error != nil {
		t.Fatalf("initialize: rpc error %d %s", resp.Error.Code, resp.Error.Message)
	}
	var out initResult
	if err := json.Unmarshal(resp.Result, &out); err != nil {
		t.Fatalf("decode initialize result: %v", err)
	}
	return out
}

func TestInitializeNegotiation(t *testing.T) {
	s := NewServer()
	for _, version := range []string{"2024-11-05", "2025-03-26", "2025-06-18"} {
		got := initialize(t, s, version)
		if got.ProtocolVersion != version {
			t.Errorf("protocolVersion = %q, want %q", got.ProtocolVersion, version)
		}
		if tools, ok := got.Capabilities["tools"]; !ok || string(tools) != "{}" {
			t.Errorf("capabilities.tools = %s, want {}", tools)
		}
		if got.ServerInfo.Name != "kirino-cloud" || got.ServerInfo.Version != "1.0.0" {
			t.Errorf("serverInfo = %+v", got.ServerInfo)
		}
	}
	if got := initialize(t, s, "1999-01-01"); got.ProtocolVersion != "2025-06-18" {
		t.Errorf("unsupported version negotiated to %q, want 2025-06-18", got.ProtocolVersion)
	}
}

func TestPing(t *testing.T) {
	resp := request(t, NewServer(), `{"jsonrpc":"2.0","id":1,"method":"ping"}`)
	if resp.Error != nil {
		t.Fatalf("ping error: %+v", resp.Error)
	}
	if string(resp.Result) != "{}" {
		t.Fatalf("ping result = %s, want {}", resp.Result)
	}
}

func TestNotification(t *testing.T) {
	s := NewServer()
	for _, body := range []string{
		`{"jsonrpc":"2.0","method":"notifications/initialized"}`,
		`{"jsonrpc":"2.0","method":"notifications/cancelled","params":{"requestId":1}}`,
		`{"jsonrpc":"2.0","method":"no/such/notification"}`,
	} {
		rec := post(t, s, body)
		if rec.Code != http.StatusAccepted {
			t.Errorf("%s: status = %d, want 202", body, rec.Code)
		}
		if rec.Body.Len() != 0 {
			t.Errorf("%s: body = %q, want empty", body, rec.Body.String())
		}
	}
}

func TestToolsList(t *testing.T) {
	resp := request(t, NewServer(), `{"jsonrpc":"2.0","id":1,"method":"tools/list"}`)
	if resp.Error != nil {
		t.Fatalf("tools/list error: %+v", resp.Error)
	}
	var out struct {
		Tools []toolDef `json:"tools"`
	}
	if err := json.Unmarshal(resp.Result, &out); err != nil {
		t.Fatalf("decode tools: %v", err)
	}
	want := []string{"cloud_chat_list", "cloud_chat_new", "cloud_chat_prompt", "cloud_chat_status", "cloud_chat_messages", "cloud_chat_model"}
	if len(out.Tools) != len(want) {
		t.Fatalf("got %d tools, want %d: %+v", len(out.Tools), len(want), out.Tools)
	}
	for i, name := range want {
		if out.Tools[i].Name != name {
			t.Errorf("tool %d = %q, want %q", i, out.Tools[i].Name, name)
		}
		if out.Tools[i].Description == "" {
			t.Errorf("%s has no description", name)
		}
		if out.Tools[i].InputSchema["type"] != "object" {
			t.Errorf("%s inputSchema type = %v, want object", name, out.Tools[i].InputSchema["type"])
		}
	}
}

func TestToolCalls(t *testing.T) {
	var gotNew NewParams
	var gotPrompt string
	var gotLimit, gotMaxChars int
	statusCalls := 0
	oc := &fakeHarness{
		agent: "opencode",
		listFn: func(context.Context) ([]Session, error) {
			return []Session{{ID: "s1", Agent: "opencode", Title: "one"}}, nil
		},
		newFn: func(_ context.Context, p NewParams) (Session, error) {
			gotNew = p
			return Session{ID: "n1", Agent: "opencode", Title: p.Title, Model: p.Model}, nil
		},
		promptFn: func(_ context.Context, id, text string) error {
			gotPrompt = id + ":" + text
			return nil
		},
		statusFn: func(_ context.Context, id string) (Status, error) {
			statusCalls++
			return Status{Session: Session{ID: id, Agent: "opencode"}, State: "waiting", WaitingOn: "approval", Options: []string{"yes", "no"}}, nil
		},
		messagesFn: func(_ context.Context, _ string, limit, maxChars int) ([]Message, error) {
			gotLimit, gotMaxChars = limit, maxChars
			return []Message{{Role: "user", Text: "hi"}}, nil
		},
		modelFn: func(_ context.Context, id, model, effort string) (ModelResult, error) {
			return ModelResult{ID: id, Model: model, Effort: effort}, nil
		},
	}
	s := NewServer(oc)

	t.Run("list", func(t *testing.T) {
		res := callTool(t, s, "cloud_chat_list", nil)
		if res.IsError {
			t.Fatalf("isError: %s", res.Content[0].Text)
		}
		var out struct {
			Sessions []Session `json:"sessions"`
		}
		toolJSON(t, res, &out)
		if len(out.Sessions) != 1 || out.Sessions[0].ID != "s1" {
			t.Fatalf("sessions = %+v", out.Sessions)
		}
	})

	t.Run("list empty is an array", func(t *testing.T) {
		res := callTool(t, NewServer(), "cloud_chat_list", nil)
		if !strings.Contains(res.Content[0].Text, `"sessions":[]`) {
			t.Fatalf("text = %s, want sessions:[]", res.Content[0].Text)
		}
	})

	t.Run("new", func(t *testing.T) {
		res := callTool(t, s, "cloud_chat_new", map[string]interface{}{
			"agent": "opencode", "workspace": "/w", "model": "m1", "effort": "high", "title": "T",
		})
		if res.IsError {
			t.Fatalf("isError: %s", res.Content[0].Text)
		}
		want := NewParams{Workspace: "/w", Model: "m1", Effort: "high", Title: "T"}
		if gotNew != want {
			t.Fatalf("NewParams = %+v, want %+v", gotNew, want)
		}
		var sess Session
		toolJSON(t, res, &sess)
		if sess.ID != "n1" || sess.Title != "T" || sess.Model != "m1" {
			t.Fatalf("session = %+v", sess)
		}
	})

	t.Run("prompt without wait", func(t *testing.T) {
		before := statusCalls
		res := callTool(t, s, "cloud_chat_prompt", map[string]interface{}{"id": "x", "agent": "opencode", "text": "hello"})
		if res.IsError {
			t.Fatalf("isError: %s", res.Content[0].Text)
		}
		if gotPrompt != "x:hello" {
			t.Fatalf("prompt = %q", gotPrompt)
		}
		if statusCalls-before != 1 {
			t.Fatalf("status calls = %d, want exactly 1", statusCalls-before)
		}
		var out struct {
			Submitted bool   `json:"submitted"`
			Status    Status `json:"status"`
		}
		toolJSON(t, res, &out)
		if !out.Submitted || out.Status.State != "waiting" || out.Status.WaitingOn != "approval" {
			t.Fatalf("prompt result = %+v", out)
		}
	})

	t.Run("status", func(t *testing.T) {
		res := callTool(t, s, "cloud_chat_status", map[string]interface{}{"id": "x", "agent": "opencode"})
		var st Status
		toolJSON(t, res, &st)
		if st.ID != "x" || st.State != "waiting" || len(st.Options) != 2 {
			t.Fatalf("status = %+v", st)
		}
	})

	t.Run("messages defaults", func(t *testing.T) {
		res := callTool(t, s, "cloud_chat_messages", map[string]interface{}{"id": "x", "agent": "opencode"})
		if gotLimit != 10 || gotMaxChars != 4000 {
			t.Fatalf("limit, maxChars = %d, %d; want 10, 4000", gotLimit, gotMaxChars)
		}
		var out struct {
			Messages []Message `json:"messages"`
		}
		toolJSON(t, res, &out)
		if len(out.Messages) != 1 || out.Messages[0].Text != "hi" {
			t.Fatalf("messages = %+v", out.Messages)
		}
	})

	t.Run("messages explicit", func(t *testing.T) {
		callTool(t, s, "cloud_chat_messages", map[string]interface{}{"id": "x", "agent": "opencode", "limit": 3, "max_chars": 100})
		if gotLimit != 3 || gotMaxChars != 100 {
			t.Fatalf("limit, maxChars = %d, %d; want 3, 100", gotLimit, gotMaxChars)
		}
	})

	t.Run("model", func(t *testing.T) {
		res := callTool(t, s, "cloud_chat_model", map[string]interface{}{"id": "x", "agent": "opencode", "model": "m2", "effort": "low"})
		var mr ModelResult
		toolJSON(t, res, &mr)
		if mr != (ModelResult{ID: "x", Model: "m2", Effort: "low"}) {
			t.Fatalf("model result = %+v", mr)
		}
	})
}

func TestListPartialFailure(t *testing.T) {
	ok := &fakeHarness{agent: "opencode", listFn: func(context.Context) ([]Session, error) {
		return []Session{{ID: "a", Agent: "opencode"}}, nil
	}}
	bad := &fakeHarness{agent: "codex", listFn: func(context.Context) ([]Session, error) {
		return nil, errors.New("boom")
	}}
	res := callTool(t, NewServer(ok, bad), "cloud_chat_list", nil)
	var out struct {
		Sessions []Session         `json:"sessions"`
		Errors   map[string]string `json:"errors"`
	}
	toolJSON(t, res, &out)
	if len(out.Sessions) != 1 || out.Sessions[0].ID != "a" {
		t.Fatalf("sessions = %+v", out.Sessions)
	}
	if out.Errors["codex"] != "boom" {
		t.Fatalf("errors = %+v", out.Errors)
	}
}

func TestToolDispatchInvalidParams(t *testing.T) {
	s := NewServer(&fakeHarness{agent: "opencode"})
	cases := []struct {
		name string
		args interface{}
		want string
	}{
		{"cloud_nope", nil, "unknown tool"},
		{"cloud_chat_status", map[string]interface{}{"id": "x"}, "missing required argument: agent"},
		{"cloud_chat_prompt", map[string]interface{}{"id": "x", "agent": "opencode"}, "missing required argument: text"},
		{"cloud_chat_prompt", map[string]interface{}{"id": 5, "agent": "opencode", "text": "hi"}, "invalid params"},
		{"cloud_chat_messages", map[string]interface{}{"id": "x", "agent": "opencode", "limit": "many"}, "invalid params"},
		{"cloud_chat_model", map[string]interface{}{"id": "x", "agent": "opencode"}, "missing required argument: model"},
	}
	for _, c := range cases {
		resp := callToolResponse(t, s, c.name, c.args)
		if resp.Error == nil || resp.Error.Code != codeInvalidParams {
			t.Errorf("%s %v: error = %+v, want code %d", c.name, c.args, resp.Error, codeInvalidParams)
			continue
		}
		if !strings.Contains(resp.Error.Message, c.want) {
			t.Errorf("%s %v: message = %q, want %q", c.name, c.args, resp.Error.Message, c.want)
		}
	}
}

func TestUnknownAgentIsToolError(t *testing.T) {
	s := NewServer(&fakeHarness{agent: "opencode"})
	res := callTool(t, s, "cloud_chat_status", map[string]interface{}{"id": "x", "agent": "claude"})
	if !res.IsError || !strings.Contains(res.Content[0].Text, "unknown agent") {
		t.Fatalf("result = %+v, want isError with unknown agent", res)
	}
}

func TestPromptStatusFailureIsNotToolError(t *testing.T) {
	h := &fakeHarness{
		agent: "opencode",
		statusFn: func(context.Context, string) (Status, error) {
			return Status{}, errors.New("status unavailable")
		},
	}
	res := callTool(t, NewServer(h), "cloud_chat_prompt", map[string]interface{}{"id": "x", "agent": "opencode", "text": "hi"})
	if res.IsError {
		t.Fatalf("isError = true: %s", res.Content[0].Text)
	}
	var out struct {
		Submitted   bool   `json:"submitted"`
		StatusError string `json:"status_error"`
	}
	toolJSON(t, res, &out)
	if !out.Submitted || out.StatusError != "status unavailable" {
		t.Fatalf("result = %+v", out)
	}
}

func TestWaitStatusFailureIsNotToolError(t *testing.T) {
	prompts := 0
	h := &fakeHarness{
		agent: "opencode",
		promptFn: func(context.Context, string, string) error {
			prompts++
			return nil
		},
		statusFn: func(context.Context, string) (Status, error) {
			return Status{}, errors.New("status unavailable")
		},
	}
	s := NewServer(h)
	s.pollInterval = time.Millisecond
	s.waitTimeout = time.Second

	res := callTool(t, s, "cloud_chat_prompt", map[string]interface{}{"id": "x", "agent": "opencode", "text": "hi", "wait": true})
	if res.IsError {
		t.Fatalf("isError = true: %s", res.Content[0].Text)
	}
	var out struct {
		Submitted   bool   `json:"submitted"`
		StatusError string `json:"status_error"`
	}
	toolJSON(t, res, &out)
	if !out.Submitted || out.StatusError != "status unavailable" {
		t.Fatalf("result = %+v", out)
	}
	if prompts != 1 {
		t.Fatalf("prompts = %d, want 1", prompts)
	}
}

func TestHarnessErrorIsToolError(t *testing.T) {
	h := &fakeHarness{agent: "opencode", promptFn: func(context.Context, string, string) error {
		return errors.New("prompt failed")
	}}
	res := callTool(t, NewServer(h), "cloud_chat_prompt", map[string]interface{}{"id": "x", "agent": "opencode", "text": "hi"})
	if !res.IsError || !strings.Contains(res.Content[0].Text, "prompt failed") {
		t.Fatalf("result = %+v", res)
	}
}

func TestJSONRPCErrors(t *testing.T) {
	s := NewServer()
	cases := []struct {
		name       string
		body       string
		httpStatus int
		code       int
		id         string
	}{
		{"parse error", `{"jsonrpc":`, http.StatusBadRequest, codeParseError, "null"},
		{"invalid request", `[1,2]`, http.StatusBadRequest, codeInvalidRequest, "null"},
		{"missing jsonrpc", `{"id":1,"method":"ping"}`, http.StatusBadRequest, codeInvalidRequest, "null"},
		{"unknown method", `{"jsonrpc":"2.0","id":"m1","method":"no/such"}`, http.StatusOK, codeMethodNotFound, `"m1"`},
		{"missing tool name", `{"jsonrpc":"2.0","id":2,"method":"tools/call","params":{}}`, http.StatusOK, codeInvalidParams, "2"},
		{"arguments not object", `{"jsonrpc":"2.0","id":3,"method":"tools/call","params":{"name":"cloud_chat_list","arguments":[]}}`, http.StatusOK, codeInvalidParams, "3"},
		{"arguments null", `{"jsonrpc":"2.0","id":4,"method":"tools/call","params":{"name":"cloud_chat_list","arguments":null}}`, http.StatusOK, codeInvalidParams, "4"},
	}
	for _, c := range cases {
		t.Run(c.name, func(t *testing.T) {
			rec := post(t, s, c.body)
			if rec.Code != c.httpStatus {
				t.Fatalf("status = %d, want %d; body %q", rec.Code, c.httpStatus, rec.Body.String())
			}
			resp := decodeResponse(t, rec)
			if resp.Error == nil || resp.Error.Code != c.code {
				t.Fatalf("error = %+v, want code %d", resp.Error, c.code)
			}
			if string(resp.ID) != c.id {
				t.Fatalf("id = %s, want %s", resp.ID, c.id)
			}
		})
	}
}

func TestIDPreservation(t *testing.T) {
	s := NewServer()
	for _, id := range []string{`"chat-1"`, `42`, `-7`, `0`, `12345678901234567890`} {
		rec := post(t, s, fmt.Sprintf(`{"jsonrpc":"2.0","id":%s,"method":"ping"}`, id))
		if rec.Code != http.StatusOK {
			t.Fatalf("id %s: status = %d", id, rec.Code)
		}
		var raw map[string]json.RawMessage
		if err := json.Unmarshal(rec.Body.Bytes(), &raw); err != nil {
			t.Fatalf("id %s: decode: %v", id, err)
		}
		if string(raw["id"]) != id {
			t.Fatalf("id = %s, want %s", raw["id"], id)
		}
	}
}

func TestIDTypeRejection(t *testing.T) {
	s := NewServer()
	for _, id := range []string{`null`, `true`, `false`, `{}`, `[]`, `{"a":1}`, `-3.5`, `1.0`, `0.5`, `1e3`, `-2E-4`} {
		rec := post(t, s, fmt.Sprintf(`{"jsonrpc":"2.0","id":%s,"method":"ping"}`, id))
		if rec.Code != http.StatusBadRequest {
			t.Errorf("id %s: status = %d, want 400; body %q", id, rec.Code, rec.Body.String())
			continue
		}
		resp := decodeResponse(t, rec)
		if resp.Error == nil || resp.Error.Code != codeInvalidRequest {
			t.Errorf("id %s: error = %+v, want code %d", id, resp.Error, codeInvalidRequest)
		}
		if string(resp.ID) != "null" {
			t.Errorf("id %s: response id = %s, want null", id, resp.ID)
		}
	}
}

func TestWaitSettles(t *testing.T) {
	states := []string{"running", "running", "running", "running", "idle"}
	calls := 0
	h := &fakeHarness{agent: "opencode", statusFn: func(_ context.Context, id string) (Status, error) {
		state := states[len(states)-1]
		if calls < len(states) {
			state = states[calls]
		}
		calls++
		return Status{Session: Session{ID: id, Agent: "opencode"}, State: state}, nil
	}}
	s := NewServer(h)
	s.pollInterval = time.Millisecond
	s.waitTimeout = time.Second

	res := callTool(t, s, "cloud_chat_prompt", map[string]interface{}{"id": "x", "agent": "opencode", "text": "hi", "wait": true})
	var out map[string]interface{}
	toolJSON(t, res, &out)
	if out["state"] != "idle" {
		t.Fatalf("state = %v, want idle", out["state"])
	}
	if _, ok := out["timed_out"]; ok {
		t.Fatalf("timed_out present: %v", out)
	}
	if calls != 5 {
		t.Fatalf("status calls = %d, want 5", calls)
	}
}

func TestWaitTimeout(t *testing.T) {
	h := &fakeHarness{agent: "opencode", statusFn: func(_ context.Context, id string) (Status, error) {
		return Status{Session: Session{ID: id, Agent: "opencode"}, State: "running"}, nil
	}}
	s := NewServer(h)
	s.pollInterval = 2 * time.Millisecond
	s.waitTimeout = 20 * time.Millisecond

	start := time.Now()
	res := callTool(t, s, "cloud_chat_prompt", map[string]interface{}{"id": "x", "agent": "opencode", "text": "hi", "wait": true})
	elapsed := time.Since(start)
	var out map[string]interface{}
	toolJSON(t, res, &out)
	if out["timed_out"] != true {
		t.Fatalf("timed_out = %v, want true", out["timed_out"])
	}
	if out["state"] != "running" {
		t.Fatalf("state = %v, want running", out["state"])
	}
	if elapsed < 20*time.Millisecond {
		t.Fatalf("elapsed = %v, want >= 20ms", elapsed)
	}
}

func TestWaitTimeoutWhilePollBlocked(t *testing.T) {
	h := &fakeHarness{agent: "opencode", statusFn: func(ctx context.Context, id string) (Status, error) {
		<-ctx.Done()
		return Status{}, ctx.Err()
	}}
	s := NewServer(h)
	s.pollInterval = time.Millisecond
	s.waitTimeout = 30 * time.Millisecond

	start := time.Now()
	res := callTool(t, s, "cloud_chat_prompt", map[string]interface{}{"id": "x", "agent": "opencode", "text": "hi", "wait": true})
	elapsed := time.Since(start)
	if res.IsError {
		t.Fatalf("isError = true: %s", res.Content[0].Text)
	}
	var out map[string]interface{}
	toolJSON(t, res, &out)
	if out["timed_out"] != true {
		t.Fatalf("timed_out = %v, want true", out["timed_out"])
	}
	// The first poll never returned a status: identity comes from the request
	// and the state is explicitly unavailable instead of empty.
	if out["id"] != "x" || out["agent"] != "opencode" {
		t.Fatalf("identity = %v/%v, want x/opencode", out["id"], out["agent"])
	}
	if out["state"] != "unknown" {
		t.Fatalf("state = %v, want unknown", out["state"])
	}
	if elapsed < 30*time.Millisecond || elapsed > 5*time.Second {
		t.Fatalf("elapsed = %v, want the wait budget, not an error path", elapsed)
	}
}

func TestWaitRequestCancellation(t *testing.T) {
	started := make(chan struct{}, 1)
	h := &fakeHarness{agent: "opencode", statusFn: func(ctx context.Context, id string) (Status, error) {
		select {
		case started <- struct{}{}:
		default:
		}
		<-ctx.Done()
		return Status{}, ctx.Err()
	}}
	s := NewServer(h)
	s.pollInterval = time.Millisecond
	s.waitTimeout = time.Minute

	ctx, cancel := context.WithCancel(context.Background())
	done := make(chan error, 1)
	go func() {
		_, _, err := s.wait(ctx, h, "x")
		done <- err
	}()
	<-started
	cancel()
	select {
	case err := <-done:
		if !errors.Is(err, context.Canceled) {
			t.Fatalf("err = %v, want context.Canceled", err)
		}
	case <-time.After(5 * time.Second):
		t.Fatal("wait did not return after cancellation")
	}
}

func TestMethodNotAllowed(t *testing.T) {
	s := NewServer()
	for _, method := range []string{http.MethodGet, http.MethodDelete} {
		req := httptest.NewRequest(method, "/mcp/cloud", nil)
		rec := httptest.NewRecorder()
		s.ServeHTTP(rec, req)
		if rec.Code != http.StatusMethodNotAllowed {
			t.Errorf("%s: status = %d, want 405", method, rec.Code)
		}
		if allow := rec.Header().Get("Allow"); allow != "POST" {
			t.Errorf("%s: Allow = %q, want POST", method, allow)
		}
	}
}

func TestBodyLimit(t *testing.T) {
	rec := post(t, NewServer(), strings.Repeat("a", maxBodyBytes+1))
	if rec.Code != http.StatusRequestEntityTooLarge {
		t.Fatalf("status = %d, want 413", rec.Code)
	}
	resp := decodeResponse(t, rec)
	if resp.Error == nil || resp.Error.Code != codeInvalidRequest {
		t.Fatalf("error = %+v, want %d", resp.Error, codeInvalidRequest)
	}
}

func TestOriginValidation(t *testing.T) {
	s := NewServer()
	body := `{"jsonrpc":"2.0","id":1,"method":"ping"}`
	cases := []struct {
		origin string
		host   string
		want   int
	}{
		{"", "", http.StatusOK},
		{"http://example.com", "", http.StatusForbidden}, // not loopback, even as r.Host
		{"http://localhost:5173", "", http.StatusOK},
		{"https://127.0.0.1:8443", "", http.StatusOK},
		{"http://[::1]:9000", "", http.StatusOK},
		// DNS rebinding: a forged Host that matches the Origin must not help.
		{"http://evil.example", "evil.example", http.StatusForbidden},
		{"http://evil.example", "localhost", http.StatusForbidden},
		{"ftp://localhost", "", http.StatusForbidden},
		{"null", "", http.StatusForbidden},
		{"file:///tmp/x", "", http.StatusForbidden},
	}
	for _, c := range cases {
		req := httptest.NewRequest(http.MethodPost, "/mcp/cloud", strings.NewReader(body))
		if c.host != "" {
			req.Host = c.host
		}
		if c.origin != "" {
			req.Header.Set("Origin", c.origin)
		}
		req.Header.Set("Content-Type", "application/json")
		rec := httptest.NewRecorder()
		s.ServeHTTP(rec, req)
		if rec.Code != c.want {
			t.Errorf("origin %q host %q: status = %d, want %d; body %q", c.origin, c.host, rec.Code, c.want, rec.Body.String())
			continue
		}
		if c.want == http.StatusForbidden {
			resp := decodeResponse(t, rec)
			if resp.Error == nil || resp.Error.Code != codeInvalidRequest {
				t.Errorf("origin %q: error = %+v, want code %d", c.origin, resp.Error, codeInvalidRequest)
			}
		}
	}
}

func TestContentTypeValidation(t *testing.T) {
	s := NewServer()
	body := `{"jsonrpc":"2.0","id":1,"method":"ping"}`
	cases := []struct {
		contentType string
		want        int
	}{
		{"application/json", http.StatusOK},
		{"application/json; charset=utf-8", http.StatusOK},
		{"", http.StatusUnsupportedMediaType},
		{"text/plain", http.StatusUnsupportedMediaType},
		{"application/jsonx", http.StatusUnsupportedMediaType},
	}
	for _, c := range cases {
		rec := postHeaders(t, s, body, "", c.contentType)
		if rec.Code != c.want {
			t.Errorf("content type %q: status = %d, want %d; body %q", c.contentType, rec.Code, c.want, rec.Body.String())
			continue
		}
		if c.want == http.StatusUnsupportedMediaType {
			resp := decodeResponse(t, rec)
			if resp.Error == nil || resp.Error.Code != codeInvalidRequest {
				t.Errorf("content type %q: error = %+v, want code %d", c.contentType, resp.Error, codeInvalidRequest)
			}
		}
	}
}

func TestListMergedNewestFirst(t *testing.T) {
	a := &fakeHarness{agent: "opencode", listFn: func(context.Context) ([]Session, error) {
		return []Session{{ID: "a1", UpdatedAt: 100}, {ID: "a2"}}, nil
	}}
	b := &fakeHarness{agent: "codex", listFn: func(context.Context) ([]Session, error) {
		return []Session{{ID: "b1", UpdatedAt: 300}, {ID: "b2", UpdatedAt: 200}}, nil
	}}
	res := callTool(t, NewServer(a, b), "cloud_chat_list", nil)
	var out struct {
		Sessions []Session `json:"sessions"`
	}
	toolJSON(t, res, &out)
	want := []string{"b1", "b2", "a1", "a2"}
	if len(out.Sessions) != len(want) {
		t.Fatalf("sessions = %+v, want %v", out.Sessions, want)
	}
	for i, id := range want {
		if out.Sessions[i].ID != id {
			t.Fatalf("session %d = %q, want %q (all: %+v)", i, out.Sessions[i].ID, id, out.Sessions)
		}
	}
}

func TestMessagesCapsAndBudget(t *testing.T) {
	var gotLimit, gotMaxChars int
	var msgs []Message
	h := &fakeHarness{agent: "opencode", messagesFn: func(_ context.Context, _ string, limit, maxChars int) ([]Message, error) {
		gotLimit, gotMaxChars = limit, maxChars
		return msgs, nil
	}}
	s := NewServer(h)

	callTool(t, s, "cloud_chat_messages", map[string]interface{}{"id": "x", "agent": "opencode", "limit": 1000, "max_chars": 1000000})
	if gotLimit != maxMessageLimit || gotMaxChars != maxMessageChars {
		t.Fatalf("limit, maxChars = %d, %d; want %d, %d", gotLimit, gotMaxChars, maxMessageLimit, maxMessageChars)
	}

	// 8 messages of 200 KiB: only the newest 5 fit the 1 MiB text budget.
	msgs = make([]Message, 8)
	for i := range msgs {
		msgs[i] = Message{Role: "assistant", Text: strings.Repeat("x", 200<<10), Time: int64(i + 1)}
	}
	type messagesOut struct {
		Messages  []Message `json:"messages"`
		Truncated bool      `json:"truncated"`
	}
	res := callTool(t, s, "cloud_chat_messages", map[string]interface{}{"id": "x", "agent": "opencode"})
	var out messagesOut
	toolJSON(t, res, &out)
	if !out.Truncated || len(out.Messages) != 5 {
		t.Fatalf("truncated = %v, messages = %d; want true, 5", out.Truncated, len(out.Messages))
	}
	if out.Messages[0].Time != 4 || out.Messages[4].Time != 8 {
		t.Fatalf("kept times = %d..%d, want 4..8", out.Messages[0].Time, out.Messages[4].Time)
	}

	// Escaping counts: 6 messages of 150 KiB of quotes are 900 KiB of raw text
	// but ~1.8 MiB once serialized, so the budget must drop the oldest ones.
	msgs = make([]Message, 6)
	for i := range msgs {
		msgs[i] = Message{Role: "assistant", Text: strings.Repeat(`"`, 150<<10), Time: int64(i + 1)}
	}
	res = callTool(t, s, "cloud_chat_messages", map[string]interface{}{"id": "x", "agent": "opencode"})
	toolJSON(t, res, &out)
	if len(res.Content[0].Text) > maxMessagesTextBytes {
		t.Fatalf("serialized payload = %d bytes, want <= %d", len(res.Content[0].Text), maxMessagesTextBytes)
	}
	if !out.Truncated || len(out.Messages) == 0 || len(out.Messages) >= len(msgs) {
		t.Fatalf("truncated = %v, messages = %d; want true, 1..%d", out.Truncated, len(out.Messages), len(msgs)-1)
	}
	if out.Messages[len(out.Messages)-1].Time != int64(len(msgs)) {
		t.Fatalf("newest message dropped: times end at %d", out.Messages[len(out.Messages)-1].Time)
	}

	// One message whose escaped form alone exceeds the budget is truncated.
	msgs = []Message{{Role: "assistant", Text: strings.Repeat(`"`, 1<<20), Time: 1}}
	res = callTool(t, s, "cloud_chat_messages", map[string]interface{}{"id": "x", "agent": "opencode"})
	toolJSON(t, res, &out)
	if len(res.Content[0].Text) > maxMessagesTextBytes {
		t.Fatalf("serialized payload = %d bytes, want <= %d", len(res.Content[0].Text), maxMessagesTextBytes)
	}
	if !out.Truncated || len(out.Messages) != 1 {
		t.Fatalf("truncated = %v, messages = %d; want true, 1", out.Truncated, len(out.Messages))
	}
	if got, want := out.Messages[0].Text, strings.Repeat(`"`, 1<<20); len(got) >= len(want) || !strings.HasPrefix(want, got) {
		t.Fatalf("newest text is not a truncated prefix: %d bytes", len(got))
	}
}

func TestMessagesBudgetLargeInput(t *testing.T) {
	// 60 messages of 100 KiB: the budget keeps only the newest few. Measuring
	// TotalAlloc catches a budget loop that re-marshals growing slices, which
	// would allocate hundreds of MiB here instead of a linear few.
	const n = 60
	msgs := make([]Message, n)
	for i := range msgs {
		msgs[i] = Message{Role: "assistant", Text: strings.Repeat("x", 100<<10), Time: int64(i + 1)}
	}

	var before, after runtime.MemStats
	runtime.GC()
	runtime.ReadMemStats(&before)
	kept, truncated := fitMessages(msgs, maxMessagesTextBytes)
	runtime.ReadMemStats(&after)

	if !truncated {
		t.Fatal("truncated = false, want true")
	}
	if len(kept) == 0 || len(kept) >= n {
		t.Fatalf("kept %d of %d messages, want newest few", len(kept), n)
	}
	if kept[len(kept)-1].Time != n {
		t.Fatalf("newest message dropped: last kept time = %d, want %d", kept[len(kept)-1].Time, n)
	}
	if got := len(marshalMessages(kept, true)); got > maxMessagesTextBytes {
		t.Fatalf("serialized kept result = %d bytes, want <= %d", got, maxMessagesTextBytes)
	}
	// The next older message must not fit either, or the cut dropped too much.
	if next := n - len(kept) - 1; next >= 0 {
		if got := len(marshalMessages(msgs[next:], true)); got <= maxMessagesTextBytes {
			t.Fatalf("kept %d messages (%d bytes with one more), want the largest fitting suffix", len(kept), got)
		}
	}
	if allocated := after.TotalAlloc - before.TotalAlloc; allocated > 64<<20 {
		t.Fatalf("fitMessages allocated %d bytes, want linear encoding (<= %d)", allocated, 64<<20)
	}
}

func TestRequestContextDeadline(t *testing.T) {
	var seen time.Duration
	h := &fakeHarness{agent: "opencode", statusFn: func(ctx context.Context, id string) (Status, error) {
		dl, ok := ctx.Deadline()
		if !ok {
			t.Fatal("harness context has no deadline")
		}
		seen = time.Until(dl)
		return Status{Session: Session{ID: id, Agent: "opencode"}, State: "idle"}, nil
	}}
	s := NewServer(h)
	s.waitTimeout = 30 * time.Second

	callTool(t, s, "cloud_chat_status", map[string]interface{}{"id": "x", "agent": "opencode"})
	want := s.waitTimeout + startupAllowance
	if seen < want-time.Second || seen > want {
		t.Fatalf("harness deadline = %v, want ~%v (waitTimeout + startupAllowance)", seen, want)
	}
}

func TestRequestDeadlineCancelsBlockedHarness(t *testing.T) {
	h := &fakeHarness{agent: "opencode", statusFn: func(ctx context.Context, id string) (Status, error) {
		if _, ok := ctx.Deadline(); !ok {
			t.Error("harness context has no deadline")
		}
		<-ctx.Done()
		return Status{}, ctx.Err()
	}}
	s := NewServer(h)

	body := `{"jsonrpc":"2.0","id":1,"method":"tools/call","params":{"name":"cloud_chat_status","arguments":{"id":"x","agent":"opencode"}}}`
	req := httptest.NewRequest(http.MethodPost, "/mcp/cloud", strings.NewReader(body))
	req.Header.Set("Content-Type", "application/json")
	ctx, cancel := context.WithTimeout(context.Background(), 20*time.Millisecond)
	defer cancel()
	req = req.WithContext(ctx)
	rec := httptest.NewRecorder()

	start := time.Now()
	s.ServeHTTP(rec, req)
	if elapsed := time.Since(start); elapsed > 5*time.Second {
		t.Fatalf("ServeHTTP took %v, want the request deadline to cancel the harness call", elapsed)
	}
	resp := decodeResponse(t, rec)
	if resp.Error == nil {
		t.Fatalf("response = %+v, want a JSON-RPC deadline error", resp)
	}
	if !strings.Contains(strings.ToLower(resp.Error.Message), "deadline") {
		t.Fatalf("error message = %q, want it to name the deadline", resp.Error.Message)
	}
}

// postWithTimeout POSTs a body whose request context expires after timeout,
// simulating the request deadline while a harness call is blocked.
func postWithTimeout(t *testing.T, s *Server, body string, timeout time.Duration) *httptest.ResponseRecorder {
	t.Helper()
	req := httptest.NewRequest(http.MethodPost, "/mcp/cloud", strings.NewReader(body))
	req.Header.Set("Content-Type", "application/json")
	ctx, cancel := context.WithTimeout(context.Background(), timeout)
	t.Cleanup(cancel)
	req = req.WithContext(ctx)
	rec := httptest.NewRecorder()
	s.ServeHTTP(rec, req)
	return rec
}

func TestRequestDeadlineAfterSubmissionKeepsResult(t *testing.T) {
	prompts := 0
	h := &fakeHarness{
		agent: "opencode",
		promptFn: func(context.Context, string, string) error {
			prompts++
			return nil
		},
		statusFn: func(ctx context.Context, id string) (Status, error) {
			<-ctx.Done()
			return Status{}, ctx.Err()
		},
	}
	s := NewServer(h)
	s.pollInterval = time.Millisecond
	s.waitTimeout = time.Minute

	body := `{"jsonrpc":"2.0","id":1,"method":"tools/call","params":{"name":"cloud_chat_prompt","arguments":{"id":"x","agent":"opencode","text":"hi","wait":true}}}`
	rec := postWithTimeout(t, s, body, 20*time.Millisecond)
	if rec.Code != http.StatusOK {
		t.Fatalf("status = %d, want 200; body %q", rec.Code, rec.Body.String())
	}
	resp := decodeResponse(t, rec)
	if resp.Error != nil {
		t.Fatalf("error = %+v, want the submitted result, not -32603", resp.Error)
	}
	var res toolResult
	if err := json.Unmarshal(resp.Result, &res); err != nil {
		t.Fatalf("decode tool result: %v", err)
	}
	var out struct {
		Submitted   bool   `json:"submitted"`
		StatusError string `json:"status_error"`
	}
	if err := json.Unmarshal([]byte(res.Content[0].Text), &out); err != nil {
		t.Fatalf("decode tool text %q: %v", res.Content[0].Text, err)
	}
	if !out.Submitted {
		t.Fatalf("submitted = false: %s", res.Content[0].Text)
	}
	if !strings.Contains(out.StatusError, "request deadline exceeded") {
		t.Fatalf("status_error = %q, want it to name the request deadline", out.StatusError)
	}
	if prompts != 1 {
		t.Fatalf("prompts = %d, want 1", prompts)
	}
}

// TestRequestDeadlineAfterWaitKeepsResult covers a wait that settles
// successfully only once the request deadline has already expired: the result
// is a confirmed submission, so it must be written as submitted+status instead
// of being replaced by -32603.
func TestRequestDeadlineAfterWaitKeepsResult(t *testing.T) {
	prompts := 0
	h := &fakeHarness{
		agent: "opencode",
		promptFn: func(context.Context, string, string) error {
			prompts++
			return nil
		},
		statusFn: func(ctx context.Context, id string) (Status, error) {
			// Block until the request context expires, then report idle: the
			// wait succeeds with the deadline already gone.
			<-ctx.Done()
			return Status{Session: Session{ID: id, Agent: "opencode"}, State: "idle"}, nil
		},
	}
	s := NewServer(h)
	s.pollInterval = time.Millisecond
	s.waitTimeout = time.Minute

	body := `{"jsonrpc":"2.0","id":1,"method":"tools/call","params":{"name":"cloud_chat_prompt","arguments":{"id":"x","agent":"opencode","text":"hi","wait":true}}}`
	rec := postWithTimeout(t, s, body, 20*time.Millisecond)
	if rec.Code != http.StatusOK {
		t.Fatalf("status = %d, want 200; body %q", rec.Code, rec.Body.String())
	}
	resp := decodeResponse(t, rec)
	if resp.Error != nil {
		t.Fatalf("error = %+v, want the submitted wait result, not -32603", resp.Error)
	}
	var res toolResult
	if err := json.Unmarshal(resp.Result, &res); err != nil {
		t.Fatalf("decode tool result: %v", err)
	}
	var out struct {
		Submitted bool   `json:"submitted"`
		State     string `json:"state"`
	}
	if err := json.Unmarshal([]byte(res.Content[0].Text), &out); err != nil {
		t.Fatalf("decode tool text %q: %v", res.Content[0].Text, err)
	}
	if !out.Submitted {
		t.Fatalf("submitted = false: %s", res.Content[0].Text)
	}
	if out.State != "idle" {
		t.Fatalf("state = %q, want idle", out.State)
	}
	if prompts != 1 {
		t.Fatalf("prompts = %d, want 1", prompts)
	}
}

func TestRequestDeadlineBeforeSubmissionIsError(t *testing.T) {
	h := &fakeHarness{agent: "opencode", promptFn: func(ctx context.Context, id, text string) error {
		<-ctx.Done()
		return ctx.Err()
	}}
	s := NewServer(h)

	body := `{"jsonrpc":"2.0","id":1,"method":"tools/call","params":{"name":"cloud_chat_prompt","arguments":{"id":"x","agent":"opencode","text":"hi","wait":true}}}`
	start := time.Now()
	rec := postWithTimeout(t, s, body, 20*time.Millisecond)
	if elapsed := time.Since(start); elapsed > 5*time.Second {
		t.Fatalf("ServeHTTP took %v, want the request deadline to cancel the harness call", elapsed)
	}
	resp := decodeResponse(t, rec)
	if resp.Error == nil || resp.Error.Code != codeInternalError {
		t.Fatalf("error = %+v, want code %d", resp.Error, codeInternalError)
	}
	if resp.Result != nil {
		t.Fatalf("result = %s, want no result without a confirmed submission", resp.Result)
	}
	if !strings.Contains(strings.ToLower(resp.Error.Message), "deadline") {
		t.Fatalf("error message = %q, want it to name the deadline", resp.Error.Message)
	}
}

func TestWaitUpstreamDeadlineIsNotWaitTimeout(t *testing.T) {
	h := &fakeHarness{agent: "opencode", statusFn: func(context.Context, string) (Status, error) {
		// A harness's own HTTP client timeout also wraps DeadlineExceeded.
		return Status{}, fmt.Errorf("opencode: %w", context.DeadlineExceeded)
	}}
	s := NewServer(h)
	s.pollInterval = time.Millisecond
	s.waitTimeout = time.Minute

	_, timedOut, err := s.wait(context.Background(), h, "x")
	if timedOut {
		t.Fatal("timedOut = true for an upstream deadline, want false")
	}
	if !errors.Is(err, context.DeadlineExceeded) {
		t.Fatalf("err = %v, want the upstream DeadlineExceeded", err)
	}

	// Through the tool: the deadline is reported as a status error, not as a
	// timed-out wait (which would tell the client the chat is still running).
	res := callTool(t, s, "cloud_chat_prompt", map[string]interface{}{"id": "x", "agent": "opencode", "text": "hi", "wait": true})
	var out struct {
		Submitted   bool   `json:"submitted"`
		TimedOut    bool   `json:"timed_out"`
		StatusError string `json:"status_error"`
	}
	toolJSON(t, res, &out)
	if out.TimedOut {
		t.Fatal("timed_out = true for an upstream deadline, want false")
	}
	if !out.Submitted || !strings.Contains(out.StatusError, "deadline exceeded") {
		t.Fatalf("result = %+v, want submitted with the upstream error", out)
	}
}

func TestConcurrentToolCalls(t *testing.T) {
	var calls int64
	h := &fakeHarness{agent: "opencode", statusFn: func(_ context.Context, id string) (Status, error) {
		atomic.AddInt64(&calls, 1)
		return Status{Session: Session{ID: id, Agent: "opencode"}, State: "idle"}, nil
	}}
	ts := httptest.NewServer(NewServer(h))
	defer ts.Close()

	const n = 32
	body := `{"jsonrpc":"2.0","id":1,"method":"tools/call","params":{"name":"cloud_chat_status","arguments":{"id":"x","agent":"opencode"}}}`
	var wg sync.WaitGroup
	errs := make(chan error, n)
	for i := 0; i < n; i++ {
		wg.Add(1)
		go func() {
			defer wg.Done()
			resp, err := http.Post(ts.URL, "application/json", strings.NewReader(body))
			if err != nil {
				errs <- err
				return
			}
			defer resp.Body.Close()
			raw, err := io.ReadAll(resp.Body)
			if err != nil {
				errs <- err
				return
			}
			if resp.StatusCode != http.StatusOK {
				errs <- fmt.Errorf("status %d: %s", resp.StatusCode, raw)
				return
			}
			var out rpcResponse
			if err := json.Unmarshal(raw, &out); err != nil {
				errs <- err
				return
			}
			if out.Error != nil {
				errs <- fmt.Errorf("rpc error: %+v", out.Error)
			}
		}()
	}
	wg.Wait()
	close(errs)
	for err := range errs {
		t.Error(err)
	}
	if got := atomic.LoadInt64(&calls); got != n {
		t.Fatalf("status calls = %d, want %d", got, n)
	}
}
