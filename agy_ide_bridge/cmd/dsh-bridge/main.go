// Command dsh-bridge is the standalone Linux/desktop daemon for DeepSeek Harness
// (@deepseek-ai/dsh): it serves the same pkg/dsh HTTP + WebSocket API the phone bridge
// used to mount at /api/dsh/, so Kirino on Android can drive a dsh running on a Linux
// host (e.g. InstaBox) over HTTPS/WSS instead of a local one.
//
// The phone bridge (agy_ide_bridge/main.go) stays DSH-free; nothing here wires dsh
// into it. Authentication is required on every /api/dsh/ route; /health is the only
// unauthenticated endpoint and leaks nothing but {"ok":true,"service":"dsh-bridge"}.
package main

import (
	"bytes"
	"context"
	"crypto/subtle"
	"encoding/base64"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net"
	"net/http"
	"os"
	"os/signal"
	"path/filepath"
	"regexp"
	"strconv"
	"strings"
	"sync/atomic"
	"syscall"
	"time"

	"gemini-server/pkg/dsh"
	"gemini-server/pkg/security"
)

const usage = `Usage: dsh-bridge [flags]

Standalone DeepSeek Harness bridge daemon (see pkg/dsh for the /api/dsh/ routes).

Flags (env fallback in parentheses):
  --host <addr>       listen address (DSH_BRIDGE_HOST, default 127.0.0.1)
  --port <port>       listen port (DSH_BRIDGE_PORT, default 4196)
  --token <token>     required bearer token (DSH_BRIDGE_TOKEN); refuses to start without one
  --home <dir>        home dir for dsh state (DSH_BRIDGE_HOME, default $HOME)
  --workspace <dir>   workspace dir (DSH_BRIDGE_WORKSPACE, default /data/workspace if it
                      exists, else the home dir)
  --dsh-bin <path>    dsh executable to run instead of auto-discovery (DSH_BIN)
  --mcp-relay-host <addr>
                      loopback MCP relay listen host (DSH_MCP_RELAY_HOST, default 127.0.0.1)
  --mcp-relay-port <port>
                      loopback MCP relay listen port (DSH_MCP_RELAY_PORT, default 8767;
                      0 disables the local relay listener)

The MCP relay forwards allowlisted local calls (/chat, /kirino/...) to the phone
over GET /api/dsh/mcp-relay; GET /api/dsh/mcp-relay/status reports its state.

Authentication on /api/dsh/* accepts any of: "Authorization: Bearer <token>",
"X-Dsh-Token: <token>", the framed bridge header (a header named x-ag<token>_9qx,
as the bridge validates it, or "X-Ag-Token: <token>"), or "?token=<token>".
`

var errHelp = errors.New("help requested")

type config struct {
	host      string
	port      int
	token     string
	home      string
	workspace string
	dshBin    string

	// mcpRelayHost/mcpRelayPort are the loopback HTTP listener dsh calls to
	// reach the phone's MCP endpoints; port 0 disables that listener.
	mcpRelayHost string
	mcpRelayPort int
}

// parseConfig resolves flags over env over defaults. getenv is os.Getenv in
// production and a stub in tests.
func parseConfig(args []string, getenv func(string) string) (config, error) {
	cfg := config{
		host: getenv("DSH_BRIDGE_HOST"),
		home: getenv("DSH_BRIDGE_HOME"),
	}
	if cfg.host == "" {
		cfg.host = "127.0.0.1"
	}
	portStr := getenv("DSH_BRIDGE_PORT")
	cfg.token = getenv("DSH_BRIDGE_TOKEN")
	cfg.workspace = getenv("DSH_BRIDGE_WORKSPACE")
	cfg.dshBin = getenv("DSH_BIN")
	cfg.mcpRelayHost = getenv("DSH_MCP_RELAY_HOST")
	mcpRelayPortStr := getenv("DSH_MCP_RELAY_PORT")

	for i := 0; i < len(args); i++ {
		arg := args[i]
		name, value, hasValue := strings.Cut(strings.TrimLeft(arg, "-"), "=")
		switch name {
		case "h", "help":
			return cfg, errHelp
		case "host", "port", "token", "home", "workspace", "dsh-bin", "mcp-relay-host", "mcp-relay-port":
			if !hasValue {
				if i+1 >= len(args) {
					return cfg, fmt.Errorf("flag --%s needs a value", name)
				}
				i++
				value = args[i]
			}
			switch name {
			case "host":
				cfg.host = value
			case "port":
				portStr = value
			case "token":
				cfg.token = value
			case "home":
				cfg.home = value
			case "workspace":
				cfg.workspace = value
			case "dsh-bin":
				cfg.dshBin = value
			case "mcp-relay-host":
				cfg.mcpRelayHost = value
			case "mcp-relay-port":
				mcpRelayPortStr = value
			}
		default:
			return cfg, fmt.Errorf("unknown flag %q (see --help)", arg)
		}
	}

	cfg.token = strings.TrimSpace(cfg.token)
	if cfg.token == "" {
		return cfg, errors.New("--token is required (or set DSH_BRIDGE_TOKEN): refusing to start without authentication")
	}
	if portStr == "" {
		portStr = "4196"
	}
	port, err := strconv.Atoi(strings.TrimSpace(portStr))
	if err != nil || port < 0 || port > 65535 {
		return cfg, fmt.Errorf("invalid --port %q", portStr)
	}
	cfg.port = port
	if mcpRelayPortStr == "" {
		mcpRelayPortStr = strconv.Itoa(defaultMCPRelayPort)
	}
	mcpRelayPort, err := strconv.Atoi(strings.TrimSpace(mcpRelayPortStr))
	if err != nil || mcpRelayPort < 0 || mcpRelayPort > 65535 {
		return cfg, fmt.Errorf("invalid --mcp-relay-port %q", mcpRelayPortStr)
	}
	cfg.mcpRelayPort = mcpRelayPort
	if cfg.mcpRelayHost = strings.TrimSpace(cfg.mcpRelayHost); cfg.mcpRelayHost == "" {
		cfg.mcpRelayHost = defaultMCPRelayHost
	}
	if cfg.host = strings.TrimSpace(cfg.host); cfg.host == "" {
		return cfg, errors.New("--host must not be empty")
	}
	if cfg.home == "" {
		cfg.home = getenv("HOME")
	}
	if cfg.home == "" {
		home, err := os.UserHomeDir()
		if err != nil || home == "" {
			return cfg, errors.New("cannot determine home dir: pass --home or set DSH_BRIDGE_HOME")
		}
		cfg.home = home
	}
	if cfg.workspace == "" {
		if fi, err := os.Stat("/data/workspace"); err == nil && fi.IsDir() {
			cfg.workspace = "/data/workspace"
		} else {
			cfg.workspace = cfg.home
		}
	}
	cfg.dshBin = strings.TrimSpace(cfg.dshBin)
	return cfg, nil
}

// --- authentication ---------------------------------------------------------

// tokenMatches is the constant-time token comparison used for every credential form.
func tokenMatches(candidate, token string) bool {
	candidate = strings.TrimSpace(candidate)
	if candidate == "" || token == "" {
		return false
	}
	return subtle.ConstantTimeCompare([]byte(candidate), []byte(token)) == 1
}

// framedVariants are the header names that encode token the way the bridge does:
// the literal x-ag<token>_9qx, the bridge's own BuildFramedHeader (which truncates
// to/pads the 12-char bridge token), and the Android client's variant (truncate to
// 12, pad with '0'). The legacy 12-char forms apply only to tokens of at most 12
// chars: for a longer token only the full-token form matches, so a 12-char
// truncated prefix of it is never accepted.
func framedVariants(token string) []string {
	if len(token) > 12 {
		return []string{strings.ToLower("x-ag" + token + "_9qx")}
	}
	short := token
	padded := short + strings.Repeat("0", 12-len(short))
	seen := map[string]bool{}
	var out []string
	for _, v := range []string{
		"x-ag" + token + "_9qx",
		security.BuildFramedHeader(token),
		"x-ag" + padded + "_9qx",
	} {
		lv := strings.ToLower(strings.TrimSpace(v))
		if lv != "" && !seen[lv] {
			seen[lv] = true
			out = append(out, lv)
		}
	}
	return out
}

// framedNameMatches reports whether a header name (or an X-Ag-Token value carrying
// one) is a framed form of token, compared in constant time.
func framedNameMatches(candidate, token string) bool {
	lv := strings.ToLower(strings.TrimSpace(candidate))
	if lv == "" {
		return false
	}
	for _, variant := range framedVariants(token) {
		if subtle.ConstantTimeCompare([]byte(lv), []byte(variant)) == 1 {
			return true
		}
	}
	return false
}

// authorized accepts any of the credential forms a bridge client can send:
// Bearer token, X-Dsh-Token, the framed header (name encodes the token and must
// carry a non-empty value, as pkg/security.AuthMiddleware requires, or an
// X-Ag-Token header carrying the token / framed name), or ?token= for clients
// that cannot set headers on a WebSocket upgrade.
func authorized(r *http.Request, token string) bool {
	if tokenMatches(r.Header.Get("X-Dsh-Token"), token) {
		return true
	}
	if auth := r.Header.Get("Authorization"); len(auth) > len("Bearer ") && strings.EqualFold(auth[:len("Bearer ")], "Bearer ") {
		if tokenMatches(auth[len("Bearer "):], token) {
			return true
		}
	}
	if v := r.Header.Get("X-Ag-Token"); tokenMatches(v, token) || framedNameMatches(v, token) {
		return true
	}
	for name, values := range r.Header {
		nonEmpty := false
		for _, v := range values {
			if strings.TrimSpace(v) != "" {
				nonEmpty = true
				break
			}
		}
		if nonEmpty && framedNameMatches(name, token) {
			return true
		}
	}
	return tokenMatches(r.URL.Query().Get("token"), token)
}

func authMiddleware(token string, next http.Handler) http.Handler {
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if !authorized(r, token) {
			w.Header().Set("Content-Type", "application/json")
			w.Header().Set("WWW-Authenticate", "Bearer")
			w.WriteHeader(http.StatusUnauthorized)
			_ = json.NewEncoder(w).Encode(map[string]string{
				"error":   "unauthorized",
				"message": "Missing or invalid dsh-bridge token",
			})
			return
		}
		next.ServeHTTP(w, r)
	})
}

// --- wiring -----------------------------------------------------------------

// maxUploadBodyBytes caps the whole JSON request body (base64 inflates the file by ~4/3).
const maxUploadBodyBytes = 32 << 20

var (
	uploadSeq      atomic.Uint64
	uploadBaseRe   = regexp.MustCompile(`[^a-zA-Z0-9_-]`)
	uploadExtRe    = regexp.MustCompile(`[^a-z0-9.]`)
	uploadImageExt = map[string]bool{".jpg": true, ".jpeg": true, ".png": true, ".gif": true, ".webp": true, ".svg": true}
)

// uploadRequest mirrors the phone bridge's models.UploadRequest (pkg/handlers UploadHandler).
type uploadRequest struct {
	Filename    string `json:"filename"`
	Base64Data  string `json:"base64Data"`
	ProjectPath string `json:"projectPath,omitempty"`
}

// uploadResponse mirrors the phone bridge's models.ChatAttachment JSON shape.
type uploadResponse struct {
	ID        string `json:"id"`
	Name      string `json:"name"`
	SavedName string `json:"savedName"`
	Path      string `json:"path"`
	IsImage   bool   `json:"isImage"`
	Size      int    `json:"size"`
	URL       string `json:"url"`
}

func writeUploadJSON(w http.ResponseWriter, status int, v interface{}) {
	w.Header().Set("Content-Type", "application/json")
	w.WriteHeader(status)
	_ = json.NewEncoder(w).Encode(v)
}

// uploadProjectRel resolves the requested project as a path relative to the workspace root: the project
// only when it lands inside the workspace, "." otherwise (traversal attempts included). The caller still
// stats and writes through os.Root, which rejects symlink escapes the lexical check cannot see.
func uploadProjectRel(absWs, projectPath string) string {
	if strings.TrimSpace(projectPath) == "" {
		return "."
	}
	cand := projectPath
	if !filepath.IsAbs(cand) {
		cand = filepath.Join(absWs, cand)
	}
	candAbs, err := filepath.Abs(filepath.Clean(cand))
	if err != nil {
		return "."
	}
	rel, err := filepath.Rel(absWs, candAbs)
	if err != nil || rel == ".." || strings.HasPrefix(rel, ".."+string(filepath.Separator)) {
		return "."
	}
	return rel
}

// uploadHandler is POST /api/upload (authenticated): the phone bridge's file-upload shape, saving safely
// under <workspace>/.gemini/attachments (or the in-workspace projectPath's own .gemini/attachments). All
// directory creation and the file write go through os.Root on the workspace, so symlinks inside it
// (.gemini, attachments, the project dir) can never redirect a write outside the workspace.
func uploadHandler(workspace string) http.HandlerFunc {
	return func(w http.ResponseWriter, r *http.Request) {
		if r.Method != http.MethodPost {
			writeUploadJSON(w, http.StatusMethodNotAllowed, map[string]string{"error": "Method not allowed"})
			return
		}
		var req uploadRequest
		dec := json.NewDecoder(http.MaxBytesReader(w, r.Body, maxUploadBodyBytes))
		if err := dec.Decode(&req); err != nil {
			var tooLarge *http.MaxBytesError
			if errors.As(err, &tooLarge) {
				writeUploadJSON(w, http.StatusRequestEntityTooLarge, map[string]string{"error": "upload too large"})
				return
			}
			writeUploadJSON(w, http.StatusBadRequest, map[string]string{"error": "filename and base64Data are required"})
			return
		}
		if req.Filename == "" || req.Base64Data == "" {
			writeUploadJSON(w, http.StatusBadRequest, map[string]string{"error": "filename and base64Data are required"})
			return
		}
		decoded, err := base64.StdEncoding.DecodeString(req.Base64Data)
		if err != nil {
			writeUploadJSON(w, http.StatusBadRequest, map[string]string{"error": "Invalid base64 payload"})
			return
		}
		if len(decoded) > maxUploadBodyBytes {
			writeUploadJSON(w, http.StatusRequestEntityTooLarge, map[string]string{"error": "upload too large"})
			return
		}
		wsDir := workspace
		if wsDir == "" {
			wsDir = "."
		}
		absWs, err := filepath.Abs(wsDir)
		if err != nil {
			writeUploadJSON(w, http.StatusInternalServerError, map[string]string{"error": err.Error()})
			return
		}
		root, err := os.OpenRoot(absWs)
		if err != nil {
			writeUploadJSON(w, http.StatusInternalServerError, map[string]string{"error": err.Error()})
			return
		}
		defer func() { _ = root.Close() }()
		relProject := uploadProjectRel(absWs, req.ProjectPath)
		if relProject != "." {
			// honor the project only when it is an existing directory in the root (Root.Stat also fails
			// on a symlink that escapes the workspace)
			if fi, err := root.Stat(relProject); err != nil || !fi.IsDir() {
				relProject = "."
			}
		}
		attachmentsRel := filepath.Join(relProject, ".gemini", "attachments")
		if err := root.MkdirAll(attachmentsRel, 0o755); err != nil {
			writeUploadJSON(w, http.StatusInternalServerError, map[string]string{"error": err.Error()})
			return
		}
		name := filepath.Base(req.Filename)
		ext := uploadExtRe.ReplaceAllString(strings.ToLower(filepath.Ext(name)), "")
		base := uploadBaseRe.ReplaceAllString(strings.TrimSuffix(name, filepath.Ext(name)), "_")
		if base == "" {
			base = "file"
		}
		uniqueName := fmt.Sprintf("%s_%d_%d%s", base, time.Now().UnixMilli(), uploadSeq.Add(1), ext)
		targetRel := filepath.Join(attachmentsRel, uniqueName)
		targetPath := filepath.Join(absWs, targetRel)
		f, err := root.Create(targetRel)
		if err != nil {
			writeUploadJSON(w, http.StatusInternalServerError, map[string]string{"error": err.Error()})
			return
		}
		_, writeErr := f.Write(decoded)
		closeErr := f.Close()
		if writeErr != nil || closeErr != nil {
			_ = root.Remove(targetRel)
			err := writeErr
			if err == nil {
				err = closeErr
			}
			writeUploadJSON(w, http.StatusInternalServerError, map[string]string{"error": err.Error()})
			return
		}
		writeUploadJSON(w, http.StatusOK, uploadResponse{
			ID:        fmt.Sprintf("att_%d", time.Now().UnixMilli()),
			Name:      req.Filename,
			SavedName: uniqueName,
			Path:      targetPath,
			IsImage:   uploadImageExt[ext],
			Size:      len(decoded),
			URL:       "/attachments/" + uniqueName,
		})
	}
}

func healthHandler(w http.ResponseWriter, r *http.Request) {
	w.Header().Set("Content-Type", "application/json")
	w.WriteHeader(http.StatusOK)
	_ = json.NewEncoder(w).Encode(map[string]interface{}{"ok": true, "service": "dsh-bridge"})
}

// newHandler mounts /health (no auth) and every pkg/dsh route under /api/dsh/
// behind the auth middleware. The /api/dsh path itself is registered too so a
// bare /api/dsh reaches the manager (its unknown-endpoint 404) instead of a
// ServeMux redirect to /api/dsh/.
func newHandler(cfg config, mgr *dsh.Manager) http.Handler {
	return newHandlerWithRelay(cfg, mgr, newMCPRelay(cfg))
}

// remapWorkingDir resolves a requested working directory on the remote host.
// If the path already exists as a directory, it is kept as-is. Otherwise
// (for example, an Android phone path like /data/user/0/.../projects/foo),
// it falls back to <workspace>/<basename> if that directory exists, else <workspace>.
func remapWorkingDir(workspace, requested string) string {
	p := strings.TrimSpace(requested)
	if p != "" {
		if fi, err := os.Stat(p); err == nil && fi.IsDir() {
			return p
		}
		if base := filepath.Base(filepath.Clean(p)); base != "" && base != "." && base != "/" {
			cand := filepath.Join(workspace, base)
			if fi, err := os.Stat(cand); err == nil && fi.IsDir() {
				return cand
			}
		}
	}
	return workspace
}

// rpcWorkspaceMiddleware rewrites missing phone-local paths in
// POST /api/dsh/rpc {"method":"session/working-directory/set"} to the remote workspace.
func rpcWorkspaceMiddleware(workspace string, next http.Handler) http.Handler {
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if r.Method == http.MethodPost && r.URL.Path == "/api/dsh/rpc" && r.Body != nil {
			raw, err := io.ReadAll(io.LimitReader(r.Body, 64<<20))
			if err == nil {
				var env map[string]json.RawMessage
				var method string
				if json.Unmarshal(raw, &env) == nil && json.Unmarshal(env["method"], &method) == nil &&
					method == "session/working-directory/set" && len(env["params"]) > 0 {
					var params map[string]interface{}
					if json.Unmarshal(env["params"], &params) == nil {
						if p, ok := params["path"].(string); ok {
							mapped := remapWorkingDir(workspace, p)
							if mapped != p {
								params["path"] = mapped
								if pb, err := json.Marshal(params); err == nil {
									env["params"] = pb
									if updated, err := json.Marshal(env); err == nil {
										raw = updated
									}
								}
							}
						}
					}
				}
				r.Body = io.NopCloser(bytes.NewReader(raw))
				r.ContentLength = int64(len(raw))
			}
		}
		next.ServeHTTP(w, r)
	})
}

// newHandlerWithRelay is newHandler with an explicit relay, so serve() can run
// the loopback listener against the same relay the WebSocket endpoint feeds.
// The exact /api/dsh/mcp-relay* patterns win over the /api/dsh/ subtree in
// ServeMux, so the manager never sees them.
func newHandlerWithRelay(cfg config, mgr *dsh.Manager, relay *mcpRelay) http.Handler {
	mux := http.NewServeMux()
	mux.HandleFunc("/health", healthHandler)
	authed := authMiddleware(cfg.token, rpcWorkspaceMiddleware(cfg.workspace, mgr))
	mux.Handle("/api/dsh", authed)
	mux.Handle("/api/dsh/", authed)
	mux.Handle("/api/dsh/mcp-relay", authMiddleware(cfg.token, http.HandlerFunc(relay.serveWS)))
	mux.Handle("/api/dsh/mcp-relay/status", authMiddleware(cfg.token, http.HandlerFunc(relay.statusHandler)))
	// file attachments for the chats (the phone bridge's /api/upload shape; DshBridgeClient.upload reads "path")
	mux.Handle("/api/upload", authMiddleware(cfg.token, uploadHandler(cfg.workspace)))
	return mux
}

func serve(ctx context.Context, cfg config, mgr *dsh.Manager) error {
	relay := newMCPRelay(cfg)
	srv := &http.Server{
		Addr:              net.JoinHostPort(cfg.host, strconv.Itoa(cfg.port)),
		Handler:           newHandlerWithRelay(cfg, mgr, relay),
		ReadHeaderTimeout: 10 * time.Second,
	}
	ln, err := net.Listen("tcp", srv.Addr)
	if err != nil {
		return err
	}
	var relaySrv *http.Server
	var relayLn net.Listener
	if cfg.mcpRelayPort > 0 {
		relaySrv = &http.Server{
			Addr:              net.JoinHostPort(cfg.mcpRelayHost, strconv.Itoa(cfg.mcpRelayPort)),
			Handler:           relay,
			ReadHeaderTimeout: 10 * time.Second,
		}
		relayLn, err = net.Listen("tcp", relaySrv.Addr)
		if err != nil {
			_ = ln.Close()
			return err
		}
	}
	errCh := make(chan error, 1)
	go func() { errCh <- srv.Serve(ln) }()
	var relayErrCh chan error
	if relaySrv != nil {
		relayErrCh = make(chan error, 1)
		go func() { relayErrCh <- relaySrv.Serve(relayLn) }()
	}

	// shutdown stops the dsh subprocess, closes the phone relay socket (its
	// pending local requests fail with 502), then drains both HTTP servers.
	shutdown := func() {
		mgr.StopAll()
		relay.Close()
		if relaySrv != nil {
			shutdownCtx, cancel := context.WithTimeout(context.Background(), 5*time.Second)
			_ = relaySrv.Shutdown(shutdownCtx)
			cancel()
		}
		shutdownCtx, cancel := context.WithTimeout(context.Background(), 5*time.Second)
		defer cancel()
		_ = srv.Shutdown(shutdownCtx)
	}

	select {
	case <-ctx.Done():
		// Stop the dsh subprocess first (its sockets/files close with it), then
		// drain HTTP so in-flight answered requests finish.
		shutdown()
		<-errCh // http.ErrServerClosed
		if relayErrCh != nil {
			<-relayErrCh
		}
		return nil
	case err := <-errCh:
		shutdown()
		if relayErrCh != nil {
			<-relayErrCh
		}
		if errors.Is(err, http.ErrServerClosed) {
			return nil
		}
		return err
	case err := <-relayErrCh:
		shutdown()
		<-errCh
		if errors.Is(err, http.ErrServerClosed) {
			return nil
		}
		return err
	}
}

func runMain(args []string, getenv func(string) string) int {
	cfg, err := parseConfig(args, getenv)
	if errors.Is(err, errHelp) {
		fmt.Fprint(os.Stderr, usage)
		return 0
	}
	if err != nil {
		fmt.Fprintf(os.Stderr, "dsh-bridge: %v\n", err)
		return 2
	}
	ctx, stop := signal.NotifyContext(context.Background(), os.Interrupt, syscall.SIGTERM)
	defer stop()
	mgr := dsh.NewManager(cfg.home, cfg.workspace, cfg.dshBin)
	fmt.Printf("dsh-bridge listening on http://%s (home=%s workspace=%s)\n",
		net.JoinHostPort(cfg.host, strconv.Itoa(cfg.port)), cfg.home, cfg.workspace)
	if cfg.mcpRelayPort > 0 {
		fmt.Printf("dsh-bridge mcp relay listening on http://%s\n",
			net.JoinHostPort(cfg.mcpRelayHost, strconv.Itoa(cfg.mcpRelayPort)))
	}
	if err := serve(ctx, cfg, mgr); err != nil {
		fmt.Fprintf(os.Stderr, "dsh-bridge: %v\n", err)
		return 1
	}
	return 0
}

func main() {
	os.Exit(runMain(os.Args[1:], os.Getenv))
}
