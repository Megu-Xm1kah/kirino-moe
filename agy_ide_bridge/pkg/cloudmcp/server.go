package cloudmcp

import (
	"bytes"
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"mime"
	"net/http"
	"net/url"
	"strings"
	"time"
)

// supportedProtocols are the MCP protocol versions this server speaks, oldest
// first. The newest is the fallback when a client asks for an unknown version.
var supportedProtocols = []string{"2024-11-05", "2025-03-26", "2025-06-18"}

const (
	defaultProtocolVersion = "2025-06-18"
	serverName             = "kirino-cloud"
	serverVersion          = "1.0.0"
	maxBodyBytes           = 4 << 20
	defaultPollInterval    = 500 * time.Millisecond
	defaultWaitTimeout     = 120 * time.Second
	// startupAllowance bounds the harness work around the wait loop in one MCP
	// request: a cold start, prompt submission and margin for a slow harness.
	// ServeHTTP derives its request deadline as waitTimeout plus this.
	startupAllowance = 3 * time.Minute
	// requestDeadlineMessage is reported when the request deadline expires
	// before a tool confirms any side effect.
	requestDeadlineMessage = "request deadline exceeded: the harness did not respond in time"
)

// JSON-RPC error codes.
const (
	codeParseError     = -32700
	codeInvalidRequest = -32600
	codeMethodNotFound = -32601
	codeInvalidParams  = -32602
	codeInternalError  = -32603
)

// Server is the harness-agnostic MCP endpoint. It is stateless: every POST is
// a complete JSON-RPC exchange and Mcp-Session-Id is ignored.
type Server struct {
	harnesses map[string]Harness
	order     []string
	// index and inbox are the optional orchestration stores behind the
	// registry and inbox tools; nil means the daemon runs without them and
	// those tools degrade with an explicit error.
	index ChatIndex
	inbox MessageInbox
	// pollInterval and waitTimeout bound the wait loop of cloud_chat_prompt;
	// tests shorten them.
	pollInterval time.Duration
	waitTimeout  time.Duration
}

// NewServer returns a Server dispatching to the given harnesses. A harness
// whose Name repeats an earlier one replaces it.
func NewServer(harnesses ...Harness) *Server {
	s := &Server{
		harnesses:    make(map[string]Harness, len(harnesses)),
		pollInterval: defaultPollInterval,
		waitTimeout:  defaultWaitTimeout,
	}
	for _, h := range harnesses {
		if h == nil {
			continue
		}
		name := h.Name()
		if _, ok := s.harnesses[name]; !ok {
			s.order = append(s.order, name)
		}
		s.harnesses[name] = h
	}
	return s
}

// SetOrchestration installs the durable registry and inbox behind the
// orchestration tools. Both may be nil: the registry tools then report an empty
// result and the inbox tools an explicit unsupported error. Call it before the
// server starts serving.
func (s *Server) SetOrchestration(index ChatIndex, inbox MessageInbox) {
	s.index = index
	s.inbox = inbox
}

// rpcMessage is one JSON-RPC 2.0 request or notification.
type rpcMessage struct {
	JSONRPC string          `json:"jsonrpc"`
	ID      json.RawMessage `json:"id"`
	Method  string          `json:"method"`
	Params  json.RawMessage `json:"params"`
}

// rpcResponse is one JSON-RPC 2.0 response. ID keeps the request id bytes
// untouched; a missing id marshals as null.
type rpcResponse struct {
	JSONRPC string          `json:"jsonrpc"`
	ID      json.RawMessage `json:"id"`
	Result  json.RawMessage `json:"result,omitempty"`
	Error   *rpcError       `json:"error,omitempty"`
}

type rpcError struct {
	Code    int    `json:"code"`
	Message string `json:"message"`
}

// ServeHTTP serves the MCP endpoint. Only POST is allowed; the server is
// stateless, so there is no GET SSE stream and nothing to DELETE.
func (s *Server) ServeHTTP(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodPost {
		w.Header().Set("Allow", "POST")
		w.WriteHeader(http.StatusMethodNotAllowed)
		return
	}

	// The MCP transport spec requires Origin validation (DNS-rebinding
	// protection) and JSON for POST bodies.
	if !allowedOrigin(r) {
		writeError(w, http.StatusForbidden, nil, codeInvalidRequest, "forbidden: Origin header is not allowed")
		return
	}
	if !jsonContentType(r) {
		writeError(w, http.StatusUnsupportedMediaType, nil, codeInvalidRequest, "unsupported media type: Content-Type must be application/json")
		return
	}

	body, err := io.ReadAll(http.MaxBytesReader(w, r.Body, maxBodyBytes))
	if err != nil {
		var tooLarge *http.MaxBytesError
		if errors.As(err, &tooLarge) {
			writeError(w, http.StatusRequestEntityTooLarge, nil, codeInvalidRequest, "request body exceeds 4 MiB")
			return
		}
		writeError(w, http.StatusBadRequest, nil, codeParseError, "cannot read request body")
		return
	}
	if !json.Valid(body) {
		writeError(w, http.StatusBadRequest, nil, codeParseError, "parse error: body is not valid JSON")
		return
	}

	var msg rpcMessage
	if err := json.Unmarshal(body, &msg); err != nil {
		writeError(w, http.StatusBadRequest, nil, codeInvalidRequest, "invalid request: "+err.Error())
		return
	}
	if msg.JSONRPC != "2.0" || msg.Method == "" {
		writeError(w, http.StatusBadRequest, nil, codeInvalidRequest, `invalid request: jsonrpc must be "2.0" and method is required`)
		return
	}

	// No id means a notification: acknowledge it and never reply. An explicit
	// null id is not a notification: MCP only allows string or number ids.
	if msg.ID == nil {
		w.WriteHeader(http.StatusAccepted)
		return
	}
	if !validID(msg.ID) {
		writeError(w, http.StatusBadRequest, nil, codeInvalidRequest, "invalid request: id must be a string or number")
		return
	}

	// Bound the whole exchange: the cloud_chat_prompt wait can take
	// waitTimeout, and the harness work around it (cold start, prompt
	// submission) needs startupAllowance. The HTTP write timeout does not
	// cancel a handler, so a nonresponsive harness needs this explicit
	// deadline to abort the manager calls it is blocked in.
	ctx, cancel := context.WithTimeout(r.Context(), s.waitTimeout+startupAllowance)
	defer cancel()

	result, rpcErr := s.handle(ctx, &msg)
	// A deadline is only an error when the tool did not confirm a side effect:
	// a delivered prompt must reach the client as a result, or it would retry
	// and send the prompt twice.
	if errors.Is(ctx.Err(), context.DeadlineExceeded) && !confirmedSubmission(result) {
		writeError(w, http.StatusOK, msg.ID, codeInternalError, requestDeadlineMessage)
		return
	}
	if rpcErr != nil {
		writeError(w, http.StatusOK, msg.ID, rpcErr.Code, rpcErr.Message)
		return
	}
	raw, err := json.Marshal(result)
	if err != nil {
		writeError(w, http.StatusOK, msg.ID, codeInternalError, "internal error: "+err.Error())
		return
	}
	writeJSON(w, http.StatusOK, rpcResponse{JSONRPC: "2.0", ID: msg.ID, Result: raw})
}

// confirmedSubmission reports whether a tools/call result confirms that the
// tool's side effect already happened: cloud_chat_prompt's result with
// submitted set. Such a result survives the request deadline, because an error
// would make the client retry and deliver the prompt twice.
func confirmedSubmission(result interface{}) bool {
	res, ok := result.(*toolResult)
	if !ok || res == nil || res.IsError || len(res.Content) != 1 {
		return false
	}
	var out promptStatus
	if err := json.Unmarshal([]byte(res.Content[0].Text), &out); err != nil {
		return false
	}
	return out.Submitted
}

// handle runs one request method and returns its result or a JSON-RPC error.
func (s *Server) handle(ctx context.Context, msg *rpcMessage) (interface{}, *rpcError) {
	switch msg.Method {
	case "initialize":
		return initializeResult(msg.Params)
	case "ping":
		return map[string]interface{}{}, nil
	case "tools/list":
		return map[string]interface{}{"tools": toolDefinitions()}, nil
	case "tools/call":
		return s.callTool(ctx, msg.Params)
	default:
		return nil, &rpcError{Code: codeMethodNotFound, Message: "method not found: " + msg.Method}
	}
}

func initializeResult(raw json.RawMessage) (interface{}, *rpcError) {
	var p struct {
		ProtocolVersion string `json:"protocolVersion"`
	}
	if err := decodeParams(raw, &p); err != nil {
		return nil, &rpcError{Code: codeInvalidParams, Message: "invalid params: " + err.Error()}
	}
	version := defaultProtocolVersion
	for _, v := range supportedProtocols {
		if v == p.ProtocolVersion {
			version = p.ProtocolVersion
			break
		}
	}
	return map[string]interface{}{
		"protocolVersion": version,
		"capabilities":    map[string]interface{}{"tools": map[string]interface{}{}},
		"serverInfo":      map[string]string{"name": serverName, "version": serverVersion},
	}, nil
}

// decodeParams unmarshals optional JSON-RPC params into v. Absent params
// leave v untouched.
func decodeParams(raw json.RawMessage, v interface{}) error {
	if len(raw) == 0 {
		return nil
	}
	return json.Unmarshal(raw, v)
}

// statusResult is Status plus the wait loop's timeout marker.
type statusResult struct {
	Status
	TimedOut bool `json:"timed_out,omitempty"`
}

// wait polls a session until it leaves "running" or the wait timeout passes.
// It returns the last status, whether the timeout hit, and any status error.
// Each Status call gets a context bounded by the remaining wait budget, so a
// blocked poll is interrupted when the budget runs out; request cancellation
// still surfaces as an error. Only expiry of that poll context counts as a
// timeout: a harness's own deadline (its HTTP client timeout) also wraps
// context.DeadlineExceeded and must surface as its error instead. The last
// status starts from the request identity so a first-poll timeout still names
// the session it waited on.
func (s *Server) wait(ctx context.Context, h Harness, id string) (Status, bool, error) {
	deadline := time.Now().Add(s.waitTimeout)
	last := Status{Session: Session{ID: id, Agent: h.Name()}}
	for {
		remaining := time.Until(deadline)
		if remaining <= 0 {
			return timedOutStatus(last), true, nil
		}
		pollCtx, cancel := context.WithTimeout(ctx, remaining)
		st, err := h.Status(pollCtx, id)
		pollExpired := errors.Is(pollCtx.Err(), context.DeadlineExceeded)
		cancel()
		if err != nil {
			if ctxErr := ctx.Err(); ctxErr != nil {
				return Status{}, false, waitContextError(ctxErr)
			}
			if pollExpired {
				return timedOutStatus(last), true, nil
			}
			return Status{}, false, err
		}
		if st.ID == "" {
			st.ID = id
		}
		if st.Agent == "" {
			st.Agent = h.Name()
		}
		last = st
		if st.State != "running" {
			return st, false, nil
		}
		remaining = time.Until(deadline)
		if remaining <= 0 {
			return timedOutStatus(last), true, nil
		}
		delay := s.pollInterval
		if delay > remaining {
			delay = remaining
		}
		timer := time.NewTimer(delay)
		select {
		case <-timer.C:
		case <-ctx.Done():
			timer.Stop()
			return Status{}, false, waitContextError(ctx.Err())
		}
	}
}

// timedOutStatus returns a last known status with an explicit State when no
// poll ever reported one, so a timeout never comes back with an empty field.
func timedOutStatus(st Status) Status {
	if st.State == "" {
		st.State = "unknown"
	}
	return st
}

// waitContextError describes why the request context ended during a wait. A
// request deadline is named as such: after a delivered prompt it becomes the
// result's status_error, not a bare error the caller would retry. A plain
// cancellation stays context.Canceled.
func waitContextError(err error) error {
	if errors.Is(err, context.DeadlineExceeded) {
		return fmt.Errorf("request deadline exceeded: %w", err)
	}
	return err
}

// allowedOrigin reports whether the request may proceed: an absent Origin is
// fine (non-browser clients), a present one must name a loopback host over
// http or https. r.Host is deliberately ignored: it is client-controlled, so
// matching it would accept a DNS-rebinding request whose forged Host equals
// its Origin.
func allowedOrigin(r *http.Request) bool {
	origin := r.Header.Get("Origin")
	if origin == "" {
		return true
	}
	u, err := url.Parse(origin)
	if err != nil || u.Host == "" {
		return false
	}
	if u.Scheme != "http" && u.Scheme != "https" {
		return false
	}
	switch strings.ToLower(u.Hostname()) {
	case "localhost", "127.0.0.1", "::1":
		return true
	}
	return false
}

// jsonContentType reports whether the POST body is declared as JSON. Media
// type parameters such as "; charset=utf-8" are accepted.
func jsonContentType(r *http.Request) bool {
	mediaType, _, err := mime.ParseMediaType(r.Header.Get("Content-Type"))
	return err == nil && strings.EqualFold(mediaType, "application/json")
}

// validID reports whether a JSON-RPC id is a string or an INTEGER, the only id
// types MCP allows: a numeric id must be written without a fraction or
// exponent. An absent id (nil) is a notification and never gets here.
func validID(raw json.RawMessage) bool {
	raw = bytes.TrimSpace(raw)
	if len(raw) == 0 {
		return false
	}
	switch c := raw[0]; {
	case c == '"':
		return true
	case c == '-' || (c >= '0' && c <= '9'):
		return isInteger(raw)
	default:
		return false
	}
}

// isInteger reports whether raw matches ^-?(0|[1-9][0-9]*)$: the JSON numbers
// JSON-RPC and MCP accept as integer ids. Fractions and exponents do not match.
func isInteger(raw []byte) bool {
	if len(raw) > 0 && raw[0] == '-' {
		raw = raw[1:]
	}
	if len(raw) == 0 {
		return false
	}
	if raw[0] == '0' {
		return len(raw) == 1
	}
	for _, c := range raw {
		if c < '0' || c > '9' {
			return false
		}
	}
	return true
}

func writeError(w http.ResponseWriter, status int, id json.RawMessage, code int, message string) {
	writeJSON(w, status, rpcResponse{JSONRPC: "2.0", ID: id, Error: &rpcError{Code: code, Message: message}})
}

func writeJSON(w http.ResponseWriter, status int, v interface{}) {
	w.Header().Set("Content-Type", "application/json")
	w.WriteHeader(status)
	_ = json.NewEncoder(w).Encode(v)
}
