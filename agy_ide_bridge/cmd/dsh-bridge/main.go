// Command dsh-bridge is the standalone Linux/desktop daemon for DeepSeek Harness
// (@deepseek-ai/dsh): it serves the same pkg/dsh HTTP + WebSocket API the phone bridge
// used to mount at /api/dsh/, so Kirino on Android can drive a dsh running on a Linux
// host (e.g. InstaBox) over HTTPS/WSS instead of a local one.
//
// The phone bridge (agy_ide_bridge/main.go) stays DSH-free; nothing here wires dsh
// into it. It also mounts pkg/opencode (/api/opencode/) and pkg/codex (/api/codex/)
// so one remote endpoint serves all three harnesses. Authentication is required on
// every /api/dsh/, /api/opencode/ and /api/codex/ route; /health is the only
// unauthenticated endpoint and leaks nothing but {"ok":true,"service":"dsh-bridge",
// "harnesses":["dsh","opencode","codex"]}.
package main

import (
	"bufio"
	"bytes"
	"compress/gzip"
	"context"
	"crypto/sha256"
	"crypto/subtle"
	"encoding/base64"
	"encoding/hex"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"log"
	"net"
	"net/http"
	"os"
	"os/signal"
	"path/filepath"
	"regexp"
	"sort"
	"strconv"
	"strings"
	"sync"
	"sync/atomic"
	"syscall"
	"time"

	"gemini-server/pkg/acp"
	"gemini-server/pkg/agy"
	"gemini-server/pkg/claude"
	"gemini-server/pkg/cloudmcp"
	"gemini-server/pkg/codex"
	bridgecfg "gemini-server/pkg/config"
	"gemini-server/pkg/dsh"
	"gemini-server/pkg/fx"
	"gemini-server/pkg/handlers"
	"gemini-server/pkg/opencode"
	"gemini-server/pkg/providers"
	"gemini-server/pkg/security"
)

const usage = `Usage: dsh-bridge [flags]

Standalone bridge daemon for DeepSeek Harness (/api/dsh/), OpenCode
(/api/opencode/) and Codex (/api/codex/) on a Linux host.

Flags (env fallback in parentheses):
  --host <addr>       listen address (DSH_BRIDGE_HOST, default 127.0.0.1)
  --port <port>       listen port (DSH_BRIDGE_PORT, default 4196)
  --token <token>     required bearer token (DSH_BRIDGE_TOKEN); refuses to start without one
  --home <dir>        home dir for dsh state (DSH_BRIDGE_HOME, default $HOME)
  --workspace <dir>   workspace dir (DSH_BRIDGE_WORKSPACE, default /data/workspace if it
                      exists, else the home dir)
  --dsh-bin <path>    dsh executable to run instead of auto-discovery (DSH_BIN)
  --agy-bin <path>    agy executable to run instead of auto-discovery (AGY_BIN)
  --mcp-relay-host <addr>
                      loopback MCP relay listen host (DSH_MCP_RELAY_HOST, default 127.0.0.1)
  --mcp-relay-port <port>
                      loopback MCP relay listen port (DSH_MCP_RELAY_PORT, default 8767;
                      0 disables the local relay listener)
  --cloud-mcp-port <port>
                      loopback /mcp/cloud MCP listen port (DSH_CLOUD_MCP_PORT, default 8768;
                      0 disables the local cloud MCP listener)

The MCP relay forwards allowlisted local calls (/chat, /kirino/...) to the phone
over GET /api/dsh/mcp-relay; GET /api/dsh/mcp-relay/status reports its state.
The /mcp/cloud endpoint on 127.0.0.1 serves the cloud_chat_* MCP tools, which let
the harnesses on this host orchestrate each other over loopback.

Authentication on /api/dsh/*, /api/opencode/* and /api/codex/* accepts any of: "Authorization: Bearer <token>",
"X-Dsh-Token: <token>", the framed bridge header (a header named x-ag<token>_9qx,
as the bridge validates it, or "X-Ag-Token: <token>"), or "?token=<token>".
`

var errHelp = errors.New("help requested")

const (
	// defaultCloudMCPPort is the loopback /mcp/cloud listener port; 0 disables it.
	defaultCloudMCPPort = 8768
	// cloudMCPHost is fixed: the /mcp/cloud endpoint is loopback-only, never 0.0.0.0.
	cloudMCPHost = "127.0.0.1"
)

type config struct {
	host      string
	port      int
	token     string
	home      string
	workspace string
	dshBin    string
	agyBin    string

	// mcpRelayHost/mcpRelayPort are the loopback HTTP listener dsh calls to
	// reach the phone's MCP endpoints; port 0 disables that listener.
	mcpRelayHost string
	mcpRelayPort int

	// cloudMCPPort is the loopback /mcp/cloud MCP listener; 0 disables it.
	cloudMCPPort int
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
	cfg.agyBin = getenv("AGY_BIN")
	cfg.mcpRelayHost = getenv("DSH_MCP_RELAY_HOST")
	mcpRelayPortStr := getenv("DSH_MCP_RELAY_PORT")
	cloudMCPPortStr := getenv("DSH_CLOUD_MCP_PORT")

	for i := 0; i < len(args); i++ {
		arg := args[i]
		name, value, hasValue := strings.Cut(strings.TrimLeft(arg, "-"), "=")
		switch name {
		case "h", "help":
			return cfg, errHelp
		case "host", "port", "token", "home", "workspace", "dsh-bin", "agy-bin", "mcp-relay-host", "mcp-relay-port", "cloud-mcp-port":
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
			case "agy-bin":
				cfg.agyBin = value
			case "mcp-relay-host":
				cfg.mcpRelayHost = value
			case "mcp-relay-port":
				mcpRelayPortStr = value
			case "cloud-mcp-port":
				cloudMCPPortStr = value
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
	if cloudMCPPortStr == "" {
		cloudMCPPortStr = strconv.Itoa(defaultCloudMCPPort)
	}
	cloudMCPPort, err := strconv.Atoi(strings.TrimSpace(cloudMCPPortStr))
	if err != nil || cloudMCPPort < 0 || cloudMCPPort > 65535 {
		return cfg, fmt.Errorf("invalid --cloud-mcp-port %q", cloudMCPPortStr)
	}
	cfg.cloudMCPPort = cloudMCPPort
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
	cfg.agyBin = strings.TrimSpace(cfg.agyBin)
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

// gzipMiddleware compresses JSON and text responses when the client accepts gzip.
//
// WebSocket upgrades (an Upgrade header) and server-sent event streams are passed
// through untouched: they need the raw connection (http.Hijacker) and a flush per
// event. Every other request goes through the wrapper below (which keeps
// http.Hijacker and http.Flusher working) so a compressible response always carries
// Vary: Accept-Encoding, whether or not this client accepts gzip; the compression
// itself is gated on Accept-Encoding and only committed on the first non-empty body
// write (an empty answer never advertises an encoding it does not carry).
func gzipMiddleware(next http.Handler) http.Handler {
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if r.Header.Get("Upgrade") != "" ||
			strings.Contains(strings.ToLower(r.Header.Get("Accept")), "text/event-stream") {
			next.ServeHTTP(w, r)
			return
		}
		gw := &gzipResponseWriter{ResponseWriter: w, method: r.Method, acceptGzip: acceptsGzip(r)}
		defer gw.Close()
		next.ServeHTTP(gw, r)
	})
}

// acceptsGzip parses Accept-Encoding: only a gzip entry with a quality above zero
// counts ("gzip;q=0", "q=0.0", "q=0.00" and "q=0.000" all mean no gzip).
func acceptsGzip(r *http.Request) bool {
	for _, part := range strings.Split(r.Header.Get("Accept-Encoding"), ",") {
		fields := strings.Split(strings.TrimSpace(part), ";")
		if !strings.EqualFold(strings.TrimSpace(fields[0]), "gzip") {
			continue
		}
		q := 1.0
		for _, p := range fields[1:] {
			p = strings.TrimSpace(p)
			if !strings.HasPrefix(strings.ToLower(p), "q=") {
				continue
			}
			v, err := strconv.ParseFloat(strings.TrimSpace(p[2:]), 64)
			if err != nil {
				return false
			}
			q = v
		}
		return q > 0
	}
	return false
}

// compressibleContentType: JSON, XML, JavaScript and text (SSE excluded: it is streamed).
func compressibleContentType(ct string) bool {
	mt := strings.ToLower(strings.TrimSpace(strings.SplitN(ct, ";", 2)[0]))
	switch {
	case mt == "application/json", strings.HasSuffix(mt, "+json"),
		mt == "application/xml", strings.HasSuffix(mt, "+xml"),
		mt == "application/javascript", mt == "application/xhtml+xml":
		return true
	case strings.HasPrefix(mt, "text/"):
		return mt != "text/event-stream"
	}
	return false
}

// gzipResponseWriter compresses a response body only when it is compressible, and
// always forwards Flush and Hijack to the wrapped writer. WriteHeader only records
// the status (and adds Vary); the real header is sent on the first non-empty Write,
// so Content-Encoding: gzip is never advertised for an empty body.
type gzipResponseWriter struct {
	http.ResponseWriter
	method     string
	acceptGzip bool
	gz         *gzip.Writer
	status     int
	decided    bool // the handler called WriteHeader
	sent       bool // the wrapped writer got the header
	varyDone   bool
	compress   bool
}

func (w *gzipResponseWriter) WriteHeader(code int) {
	// informational responses (103 Early Hints) go through and keep the final one open
	if code >= 100 && code < 200 {
		w.ResponseWriter.WriteHeader(code)
		return
	}
	if w.decided {
		return
	}
	w.decided = true
	w.status = code
	// a cache must key on Accept-Encoding whenever the type is one we may compress,
	// even for the responses left plain (HEAD, 204/304/206, an already encoded body)
	w.addVary()
}

// addVary names Accept-Encoding once on a compressible response.
func (w *gzipResponseWriter) addVary() {
	if w.varyDone || !compressibleContentType(w.Header().Get("Content-Type")) {
		return
	}
	w.varyDone = true
	w.Header().Add("Vary", "Accept-Encoding")
}

// canCompress: a body-bearing response we may gzip. HEAD, 204, 304, 206 and a body
// the handler already encoded are never compressed.
func (w *gzipResponseWriter) canCompress() bool {
	if !w.acceptGzip || w.method == http.MethodHead || w.Header().Get("Content-Encoding") != "" {
		return false
	}
	if !compressibleContentType(w.Header().Get("Content-Type")) {
		return false
	}
	if !w.decided {
		return true // the first write is a 200
	}
	switch w.status {
	case http.StatusNoContent, http.StatusNotModified, http.StatusPartialContent:
		return false
	}
	return w.status >= 200
}

// sendHeader forwards the recorded header once, optionally committing to gzip.
func (w *gzipResponseWriter) sendHeader(compress bool) {
	if w.sent {
		return
	}
	w.addVary()
	w.sent = true
	w.compress = compress
	if compress {
		w.Header().Del("Content-Length")
		w.Header().Set("Content-Encoding", "gzip")
	}
	status := w.status
	if !w.decided {
		status = http.StatusOK
	}
	w.ResponseWriter.WriteHeader(status)
}

func (w *gzipResponseWriter) Write(p []byte) (int, error) {
	if len(p) == 0 {
		// an empty write never commits a gzip header
		return 0, nil
	}
	if !w.sent {
		// nothing set the type: let net/http's sniffing see the real body first, so a
		// picture or an event stream is never compressed as text
		if w.Header().Get("Content-Type") == "" {
			w.Header().Set("Content-Type", http.DetectContentType(p))
		}
		w.sendHeader(w.canCompress())
	}
	if !w.compress {
		return w.ResponseWriter.Write(p)
	}
	if w.gz == nil {
		w.gz = gzip.NewWriter(w.ResponseWriter)
	}
	return w.gz.Write(p)
}

// Flush empties the gzip buffer (when compressing) then the underlying writer.
func (w *gzipResponseWriter) Flush() {
	if !w.sent {
		if !w.decided {
			w.decided = true
			w.status = http.StatusOK
		}
		// no body yet: send the header plain, never with an empty gzip stream promised
		w.sendHeader(false)
	}
	if w.gz != nil {
		_ = w.gz.Flush()
	}
	if f, ok := w.ResponseWriter.(http.Flusher); ok {
		f.Flush()
	}
}

// Hijack keeps WebSocket upgrades (and any raw connection use) working.
func (w *gzipResponseWriter) Hijack() (net.Conn, *bufio.ReadWriter, error) {
	hj, ok := w.ResponseWriter.(http.Hijacker)
	if !ok {
		return nil, nil, http.ErrNotSupported
	}
	return hj.Hijack()
}

// Close finishes the gzip stream (the middleware defers it) and forwards a header
// the handler wrote but never followed with a body; a plain response is untouched.
func (w *gzipResponseWriter) Close() error {
	if !w.sent && w.decided {
		w.sendHeader(false)
	}
	if w.gz == nil {
		return nil
	}
	err := w.gz.Close()
	w.gz = nil
	return err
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
	_ = json.NewEncoder(w).Encode(map[string]interface{}{"ok": true, "service": "dsh-bridge", "harnesses": []string{"dsh", "opencode", "codex"}})
}

// newHandler mounts /health (no auth) and every pkg/dsh route under /api/dsh/
// behind the auth middleware. The /api/dsh path itself is registered too so a
// bare /api/dsh reaches the manager (its unknown-endpoint 404) instead of a
// ServeMux redirect to /api/dsh/. OpenCode and Codex managers are built from
// cfg (home/workspace; their binaries resolve from $OPENCODE_BIN/$CODEX_BIN,
// PATH, then the usual install folders, as on the phone bridge).
func newHandler(cfg config, mgr *dsh.Manager) http.Handler {
	return newHandlerWithManagers(cfg, mgr,
		opencode.NewManager(cfg.home, cfg.workspace, ""),
		codex.NewManager(cfg.home, cfg.workspace, ""),
		newMCPRelay(cfg))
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

// maxRemapBodyBytes caps a request body the workspace-remap middlewares read
// whole in order to rewrite it.
const maxRemapBodyBytes = 64 << 20

func writeBodyReadError(w http.ResponseWriter, status int, msg string) {
	w.Header().Set("Content-Type", "application/json")
	w.WriteHeader(status)
	_ = json.NewEncoder(w).Encode(map[string]string{"error": msg})
}

// readRemapBody reads the whole request body, capped at maxRemapBodyBytes+1
// bytes: an oversized body answers 413 and a read error answers 400 (ok=false:
// the response is written and the caller must return without forwarding a
// partial or corrupt body).
func readRemapBody(w http.ResponseWriter, r *http.Request) ([]byte, bool) {
	raw, err := io.ReadAll(io.LimitReader(r.Body, maxRemapBodyBytes+1))
	if err != nil {
		writeBodyReadError(w, http.StatusBadRequest, "failed to read request body")
		return nil, false
	}
	if int64(len(raw)) > maxRemapBodyBytes {
		writeBodyReadError(w, http.StatusRequestEntityTooLarge, "request body too large")
		return nil, false
	}
	return raw, true
}

// rpcWorkspaceMiddleware rewrites missing phone-local paths in
// POST /api/dsh/rpc {"method":"session/working-directory/set"} to the remote workspace.
func rpcWorkspaceMiddleware(workspace string, next http.Handler) http.Handler {
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if r.Method == http.MethodPost && r.URL.Path == "/api/dsh/rpc" && r.Body != nil {
			raw, ok := readRemapBody(w, r)
			if !ok {
				return
			}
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
		next.ServeHTTP(w, r)
	})
}

// openCodeWorkspaceMiddleware rewrites missing phone-local paths in the
// x-opencode-directory header (matched case-insensitively), the ?directory=
// query parameter, and in POST JSON bodies' "directory" and location.directory
// fields (session creation/import) to the remote workspace (see
// remapWorkingDir). Paths that already exist on this host pass through untouched.
func openCodeWorkspaceMiddleware(workspace string, next http.Handler) http.Handler {
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		var values []string
		for key, vals := range r.Header {
			if strings.EqualFold(key, "x-opencode-directory") {
				values = append(values, vals...)
				delete(r.Header, key)
			}
		}
		if len(values) > 0 {
			for i, v := range values {
				if strings.TrimSpace(v) != "" {
					values[i] = remapWorkingDir(workspace, v)
				}
			}
			r.Header.Set("X-Opencode-Directory", values[0])
			for _, v := range values[1:] {
				r.Header.Add("X-Opencode-Directory", v)
			}
		}
		if q := r.URL.Query(); q.Has("directory") {
			changed := false
			vals := q["directory"]
			for i, v := range vals {
				if strings.TrimSpace(v) == "" {
					continue
				}
				if mapped := remapWorkingDir(workspace, v); mapped != v {
					vals[i] = mapped
					changed = true
				}
			}
			if changed {
				q["directory"] = vals
				r.URL.RawQuery = q.Encode()
			}
		}
		if r.Method == http.MethodPost && r.Body != nil {
			raw, ok := readRemapBody(w, r)
			if !ok {
				return
			}
			if updated, changed := remapOpenCodeBody(workspace, raw); changed {
				raw = updated
			}
			r.Body = io.NopCloser(bytes.NewReader(raw))
			r.ContentLength = int64(len(raw))
		}
		next.ServeHTTP(w, r)
	})
}

// remapOpenCodeBody rewrites the "directory" and location.directory string
// fields of a JSON request body (session creation/import), reporting the
// updated body and whether any field changed. Other fields pass through as
// raw JSON; a body that is not a JSON object comes back untouched.
func remapOpenCodeBody(workspace string, raw []byte) ([]byte, bool) {
	var obj map[string]json.RawMessage
	if json.Unmarshal(raw, &obj) != nil || obj == nil {
		return raw, false
	}
	field := func(m map[string]json.RawMessage, key string) bool {
		v, ok := m[key]
		if !ok {
			return false
		}
		var s string
		if json.Unmarshal(v, &s) != nil || strings.TrimSpace(s) == "" {
			return false
		}
		mapped := remapWorkingDir(workspace, s)
		if mapped == s {
			return false
		}
		b, err := json.Marshal(mapped)
		if err != nil {
			return false
		}
		m[key] = b
		return true
	}
	changed := field(obj, "directory")
	if lv, ok := obj["location"]; ok {
		var loc map[string]json.RawMessage
		if json.Unmarshal(lv, &loc) == nil && loc != nil && field(loc, "directory") {
			if b, err := json.Marshal(loc); err == nil {
				obj["location"] = b
				changed = true
			}
		}
	}
	if !changed {
		return raw, false
	}
	updated, err := json.Marshal(obj)
	if err != nil {
		return raw, false
	}
	return updated, true
}

// codexWorkspaceMiddleware rewrites missing phone-local paths to the remote
// workspace (see remapWorkingDir): in POST /api/codex/rpc, the params fields
// cwd, workingDirectory and workspace (strings, e.g. thread/start) and cwds
// (string array, e.g. skills/list), and in the ?cwd=, ?workingDirectory= and
// ?workspace= query parameters on any /api/codex/ route. Paths that already
// exist on this host pass through untouched.
func codexWorkspaceMiddleware(workspace string, next http.Handler) http.Handler {
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if q := r.URL.Query(); len(q) > 0 {
			changed := false
			for _, key := range []string{"cwd", "workingDirectory", "workspace"} {
				vals, ok := q[key]
				if !ok {
					continue
				}
				for i, v := range vals {
					if strings.TrimSpace(v) == "" {
						continue
					}
					if mapped := remapWorkingDir(workspace, v); mapped != v {
						vals[i] = mapped
						changed = true
					}
				}
				q[key] = vals
			}
			if changed {
				r.URL.RawQuery = q.Encode()
			}
		}
		if r.Method == http.MethodPost && r.URL.Path == "/api/codex/rpc" && r.Body != nil {
			raw, ok := readRemapBody(w, r)
			if !ok {
				return
			}
			if updated, changed := remapCodexRPCBody(workspace, raw); changed {
				raw = updated
			}
			r.Body = io.NopCloser(bytes.NewReader(raw))
			r.ContentLength = int64(len(raw))
		}
		next.ServeHTTP(w, r)
	})
}

// remapCodexRPCBody rewrites the path fields of a codex RPC envelope's params
// (see codexWorkspaceMiddleware), reporting the updated body and whether any
// field changed. Other params pass through as raw JSON, untouched.
func remapCodexRPCBody(workspace string, raw []byte) ([]byte, bool) {
	var env map[string]json.RawMessage
	if json.Unmarshal(raw, &env) != nil {
		return raw, false
	}
	paramsRaw, ok := env["params"]
	if !ok || len(paramsRaw) == 0 || string(paramsRaw) == "null" {
		return raw, false
	}
	var params map[string]json.RawMessage
	if json.Unmarshal(paramsRaw, &params) != nil {
		return raw, false
	}
	changed := false
	for _, key := range []string{"cwd", "workingDirectory", "workspace"} {
		v, ok := params[key]
		if !ok {
			continue
		}
		var s string
		if json.Unmarshal(v, &s) != nil || strings.TrimSpace(s) == "" {
			continue
		}
		if mapped := remapWorkingDir(workspace, s); mapped != s {
			if b, err := json.Marshal(mapped); err == nil {
				params[key] = b
				changed = true
			}
		}
	}
	if v, ok := params["cwds"]; ok {
		var list []string
		if json.Unmarshal(v, &list) == nil {
			cwdsChanged := false
			for i, s := range list {
				if strings.TrimSpace(s) == "" {
					continue
				}
				if mapped := remapWorkingDir(workspace, s); mapped != s {
					list[i] = mapped
					cwdsChanged = true
				}
			}
			if cwdsChanged {
				if b, err := json.Marshal(list); err == nil {
					params["cwds"] = b
					changed = true
				}
			}
		}
	}
	if !changed {
		return raw, false
	}
	pb, err := json.Marshal(params)
	if err != nil {
		return raw, false
	}
	env["params"] = pb
	updated, err := json.Marshal(env)
	if err != nil {
		return raw, false
	}
	return updated, true
}

// newHandlerWithRelay is newHandler with an explicit relay, so serve() can run
// the loopback listener against the same relay the WebSocket endpoint feeds.
// The exact /api/dsh/mcp-relay* patterns win over the /api/dsh/ subtree in
// ServeMux, so the manager never sees them.
func newHandlerWithRelay(cfg config, mgr *dsh.Manager, relay *mcpRelay) http.Handler {
	return newHandlerWithManagers(cfg, mgr,
		opencode.NewManager(cfg.home, cfg.workspace, ""),
		codex.NewManager(cfg.home, cfg.workspace, ""),
		relay)
}

// newHandlerWithManagers is newHandlerWithRelay with explicit OpenCode and
// Codex managers, so serve() can stop the exact processes it mounted. A nil
// OpenCode/Codex manager answers 503 (its route stays mounted and authed).
// The exact /api/dsh/mcp-relay* patterns win over the /api/dsh/ subtree in
// ServeMux, so the dsh manager never sees them.
func newHandlerWithManagers(cfg config, mgr *dsh.Manager, openCodeMgr *opencode.Manager, codexMgr *codex.Manager, relay *mcpRelay) http.Handler {
	return newHandlerWithAgy(cfg, mgr, openCodeMgr, codexMgr, agy.NewManager(cfg.home, cfg.workspace, cfg.agyBin), relay)
}

// newHandlerWithAgy is newHandlerWithManagers with the agy manager explicit, so
// serve() can stop the exact process it mounted.
func newHandlerWithAgy(cfg config, mgr *dsh.Manager, openCodeMgr *opencode.Manager, codexMgr *codex.Manager, agyMgr *agy.Manager, relay *mcpRelay) http.Handler {
	return newHandlerWithFx(cfg, mgr, openCodeMgr, codexMgr, agyMgr, fx.NewManager(cfg.home, cfg.workspace), relay)
}

// newHandlerWithFx is newHandlerWithAgy with the fx manager explicit: fx runs
// one process per WebSocket connection, so serve() stops the ones it mounted.
// orch is optional: when given with its stores set, the app's cloud orchestration
// sync (/api/cloud-orch/) is mounted too.
func newHandlerWithFx(cfg config, mgr *dsh.Manager, openCodeMgr *opencode.Manager, codexMgr *codex.Manager, agyMgr *agy.Manager, fxMgr *fx.Manager, relay *mcpRelay, orch ...cloudOrchStores) http.Handler {
	mux := http.NewServeMux()
	mux.HandleFunc("/health", healthHandler)
	authed := authMiddleware(cfg.token, rpcWorkspaceMiddleware(cfg.workspace, mgr))
	mux.Handle("/api/dsh", authed)
	mux.Handle("/api/dsh/", authed)
	mux.Handle("/api/dsh/mcp-relay", authMiddleware(cfg.token, http.HandlerFunc(relay.serveWS)))
	mux.Handle("/api/dsh/mcp-relay/status", authMiddleware(cfg.token, http.HandlerFunc(relay.statusHandler)))
	var openCodeHandler http.Handler = http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		w.Header().Set("Content-Type", "application/json")
		w.WriteHeader(http.StatusServiceUnavailable)
		_ = json.NewEncoder(w).Encode(map[string]interface{}{"success": false, "error": "opencode is not available"})
	})
	if openCodeMgr != nil {
		openCodeHandler = openCodeMgr
	}
	openCodeAuthed := authMiddleware(cfg.token, openCodeWorkspaceMiddleware(cfg.workspace, openCodeHandler))
	mux.Handle("/api/opencode", openCodeAuthed)
	mux.Handle("/api/opencode/", openCodeAuthed)
	var codexHandler http.Handler = http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		w.Header().Set("Content-Type", "application/json")
		w.WriteHeader(http.StatusServiceUnavailable)
		_ = json.NewEncoder(w).Encode(map[string]interface{}{"success": false, "error": "codex is not available"})
	})
	if codexMgr != nil {
		codexHandler = codexMgr
	}
	codexAuthed := authMiddleware(cfg.token, codexWorkspaceMiddleware(cfg.workspace, codexHandler))
	mux.Handle("/api/codex", codexAuthed)
	mux.Handle("/api/codex/", codexAuthed)
	var agyHandler http.Handler = http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		w.Header().Set("Content-Type", "application/json")
		w.WriteHeader(http.StatusServiceUnavailable)
		_ = json.NewEncoder(w).Encode(map[string]interface{}{"success": false, "error": "agy is not available"})
	})
	if agyMgr != nil {
		agyHandler = agyMgr
	}
	agyAuthed := authMiddleware(cfg.token, agyHandler)
	mux.Handle("/api/agy", agyAuthed)
	mux.Handle("/api/agy/", agyAuthed)
	// fx: the fx-ds ACP agent, one process per WebSocket connection at /api/fx/acp
	var fxHandler http.Handler = http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		w.Header().Set("Content-Type", "application/json")
		w.WriteHeader(http.StatusServiceUnavailable)
		_ = json.NewEncoder(w).Encode(map[string]interface{}{"success": false, "error": "fx is not available"})
	})
	if fxMgr != nil {
		fxHandler = fxMgr
	}
	fxAuthed := authMiddleware(cfg.token, fxHandler)
	mux.Handle("/api/fx", fxAuthed)
	mux.Handle("/api/fx/", fxAuthed)
	// unified provider registry and generic ACP harness loader: both read
	// <home>/.antigem/*.json and never return a key or an env value
	providerRegistry := providers.NewRegistry(cfg.home)
	mux.Handle("/api/providers", authMiddleware(cfg.token, providerRegistry))
	mux.Handle("/api/providers/", authMiddleware(cfg.token, providerRegistry))
	harnessLoader := acp.NewLoader(cfg.home)
	mux.Handle("/api/acp/harnesses", authMiddleware(cfg.token, harnessLoader))
	mux.Handle("/api/acp/harnesses/", authMiddleware(cfg.token, harnessLoader))
	// file attachments for the chats (the phone bridge's /api/upload shape; DshBridgeClient.upload reads "path")
	mux.Handle("/api/upload", authMiddleware(cfg.token, uploadHandler(cfg.workspace)))
	mux.Handle("/api/workspaces", authMiddleware(cfg.token, workspacesHandler(cfg.workspace)))
	// agent file delivery: stream a file under /data/ (confined with os.OpenRoot) with its SHA-256 in a header
	mux.Handle("/api/cloud-pull", authMiddleware(cfg.token, cloudPullHandler()))
	// the app's pull of the cloud orchestration registry and inbox (and its acks)
	if len(orch) > 0 && orch[0].index != nil && orch[0].inbox != nil {
		mux.Handle("/api/cloud-orch/", authMiddleware(cfg.token, cloudOrchHandler(orch[0].index, orch[0].inbox)))
	}
	// the Files screen's /api/fs/* explorer (the phone bridge's handlers, on this host's home/workspace):
	// the fs handlers resolve "~"/defaults through os.UserHomeDir, so align $HOME with the daemon's home
	if cfg.home != "" {
		_ = os.Setenv("HOME", cfg.home)
	}
	fsHandler := handlers.NewHandler(&bridgecfg.Config{
		HomeDir:         cfg.home,
		WorkspaceDir:    cfg.workspace,
		ProjectsBaseDir: cfg.workspace,
	}, nil)
	for pattern, handler := range map[string]http.HandlerFunc{
		"/api/fs/browse":       fsHandler.FsBrowseHandler,
		"/api/fs/mkdir":        fsHandler.FsMkdirHandler,
		"/api/fs/roots":        fsHandler.FsRootsHandler,
		"/api/fs/stat":         fsHandler.FsStatHandler,
		"/api/fs/new":          fsHandler.FsNewHandler,
		"/api/fs/rename":       fsHandler.FsRenameHandler,
		"/api/fs/chmod":        fsHandler.FsChmodHandler,
		"/api/fs/transfer":     fsHandler.FsTransferHandler,
		"/api/fs/delete":       fsHandler.FsDeleteHandler,
		"/api/fs/compress":     fsHandler.FsCompressHandler,
		"/api/fs/extract":      fsHandler.FsExtractHandler,
		"/api/fs/archive/list": fsHandler.FsArchiveListHandler,
		"/api/fs/search":       fsHandler.FsSearchHandler,
		"/api/fs/raw":          fsHandler.FsRawHandler,
		"/api/fs/upload":       fsHandler.FsUploadHandler,
	} {
		mux.Handle(pattern, authMiddleware(cfg.token, handler))
	}
	return gzipMiddleware(mux)
}

// workspacesHandler is GET /api/workspaces (authenticated): the workspace root first, then its immediate
// non-hidden subdirectories sorted alphabetically (a symlinked directory counts only when it resolves to a
// directory still inside the workspace, so the list never points outside it).
func workspacesHandler(workspace string) http.HandlerFunc {
	return func(w http.ResponseWriter, r *http.Request) {
		if r.Method != http.MethodGet {
			writeUploadJSON(w, http.StatusMethodNotAllowed, map[string]string{"error": "Method not allowed"})
			return
		}
		directories := []string{workspace}
		wsResolved, wsErr := filepath.EvalSymlinks(workspace)
		if wsErr != nil {
			wsResolved, _ = filepath.Abs(workspace)
		}
		if entries, err := os.ReadDir(workspace); err == nil {
			var subs []string
			for _, e := range entries {
				name := e.Name()
				if strings.HasPrefix(name, ".") {
					continue
				}
				isDir := e.IsDir()
				if !isDir && e.Type()&os.ModeSymlink != 0 {
					resolved, err := filepath.EvalSymlinks(filepath.Join(workspace, name))
					if err != nil {
						continue
					}
					rel, err := filepath.Rel(wsResolved, resolved)
					if err != nil || rel == ".." || strings.HasPrefix(rel, ".."+string(filepath.Separator)) {
						continue
					}
					if fi, err := os.Stat(resolved); err != nil || !fi.IsDir() {
						continue
					}
					isDir = true
				}
				if isDir {
					subs = append(subs, filepath.Join(workspace, name))
				}
			}
			sort.Strings(subs)
			directories = append(directories, subs...)
		}
		w.Header().Set("Content-Type", "application/json")
		w.WriteHeader(http.StatusOK)
		_ = json.NewEncoder(w).Encode(map[string]interface{}{"success": true, "workspace": workspace, "directories": directories})
	}
}

// cloudPullHandler is GET /api/cloud-pull?path=<remote_path> (authenticated): streams one regular file from
// under /data/ to the caller. The path is resolved through os.OpenRoot("/data"), so "..", absolute escapes
// and symlinks pointing outside /data are refused by the root itself; folders are refused too. The body's
// SHA-256 is computed first and sent as X-Content-Sha256 so the client can verify what it stored.
func cloudPullHandler() http.HandlerFunc {
	return func(w http.ResponseWriter, r *http.Request) {
		if r.Method != http.MethodGet {
			writeUploadJSON(w, http.StatusMethodNotAllowed, map[string]string{"error": "Method not allowed"})
			return
		}
		p := strings.TrimSpace(r.URL.Query().Get("path"))
		if !strings.HasPrefix(p, "/data/") {
			writeUploadJSON(w, http.StatusBadRequest, map[string]string{"error": "path must be an absolute path under /data/"})
			return
		}
		rel := strings.TrimPrefix(p, "/data/")
		if rel == "" {
			writeUploadJSON(w, http.StatusBadRequest, map[string]string{"error": "path names a folder, not a file"})
			return
		}
		for _, seg := range strings.Split(rel, "/") {
			if seg == ".." {
				writeUploadJSON(w, http.StatusBadRequest, map[string]string{"error": "path must not contain \"..\" segments"})
				return
			}
		}
		root, err := os.OpenRoot("/data")
		if err != nil {
			writeUploadJSON(w, http.StatusInternalServerError, map[string]string{"error": err.Error()})
			return
		}
		defer func() { _ = root.Close() }()
		f, err := root.OpenFile(rel, os.O_RDONLY|syscall.O_NONBLOCK, 0)
		if err != nil {
			writeUploadJSON(w, http.StatusNotFound, map[string]string{"error": err.Error()})
			return
		}
		defer func() { _ = f.Close() }()
		fi, err := f.Stat()
		if err != nil {
			writeUploadJSON(w, http.StatusInternalServerError, map[string]string{"error": err.Error()})
			return
		}
		if !fi.Mode().IsRegular() {
			writeUploadJSON(w, http.StatusBadRequest, map[string]string{"error": "path is not a regular file"})
			return
		}
		h := sha256.New()
		if _, err := io.Copy(h, f); err != nil {
			writeUploadJSON(w, http.StatusInternalServerError, map[string]string{"error": err.Error()})
			return
		}
		if _, err := f.Seek(0, io.SeekStart); err != nil {
			writeUploadJSON(w, http.StatusInternalServerError, map[string]string{"error": err.Error()})
			return
		}
		w.Header().Set("X-Content-Sha256", hex.EncodeToString(h.Sum(nil)))
		w.Header().Set("Content-Type", "application/octet-stream")
		w.Header().Set("Content-Length", strconv.FormatInt(fi.Size(), 10))
		w.WriteHeader(http.StatusOK)
		_, _ = io.Copy(w, f)
	}
}

func serve(ctx context.Context, cfg config, mgr *dsh.Manager) error {
	return serveWithManagers(ctx, cfg, mgr,
		opencode.NewManager(cfg.home, cfg.workspace, ""),
		codex.NewManager(cfg.home, cfg.workspace, ""))
}

// cloudHarnesses adapts the daemon's harness managers to the cloud MCP server:
// an orchestrator on this host can drive every one of them.
func cloudHarnesses(mgr *dsh.Manager, openCodeMgr *opencode.Manager, codexMgr *codex.Manager,
	agyMgr *agy.Manager, claudeMgr *claude.Manager, fxMgr *fx.Manager) []cloudmcp.Harness {
	return []cloudmcp.Harness{
		opencode.NewCloud(openCodeMgr),
		codex.NewCloud(codexMgr),
		dsh.NewCloud(mgr),
		agy.NewOrchCloud(agyMgr),
		claude.NewOrchCloud(claudeMgr),
		fx.NewOrchCloud(fxMgr),
	}
}

// cloudOrchStores are the daemon's durable orchestration stores. The MCP tools,
// the app's sync endpoint and the callback loops share ONE instance each: the
// stores have no cross-instance locking.
type cloudOrchStores struct {
	index cloudmcp.ChatIndex
	inbox cloudmcp.MessageInbox
}

// openCloudOrchStores opens <home>/.antigem/cloud-orch/{registry,inbox}.json. A
// store that cannot be opened is disabled (logged) instead of failing the
// daemon: the chat tools keep working without orchestration.
func openCloudOrchStores(home string) cloudOrchStores {
	dir := filepath.Join(home, ".antigem", "cloud-orch")
	index, err := cloudmcp.OpenRegistry(filepath.Join(dir, "registry.json"))
	if err != nil {
		log.Printf("cloud orchestration registry disabled: %v", err)
		return cloudOrchStores{}
	}
	inbox, err := cloudmcp.OpenInbox(filepath.Join(dir, "inbox.json"))
	if err != nil {
		log.Printf("cloud orchestration inbox disabled: %v", err)
		return cloudOrchStores{}
	}
	return cloudOrchStores{index: index, inbox: inbox}
}

// cloudOrchHandler serves the app's sync of the orchestration stores:
//
//	GET  /api/cloud-orch/snapshot -> {"now":<ms>,"registry":[ChatRecord...],"inbox":[InboxEntry...]}
//	POST /api/cloud-orch/ack      {"ids":["cb_1"]} -> {"acked":1}
//
// The app merges by id; an ack claims only entries it has stored.
func cloudOrchHandler(index cloudmcp.ChatIndex, inbox cloudmcp.MessageInbox) http.Handler {
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		w.Header().Set("Content-Type", "application/json")
		switch {
		case r.Method == http.MethodGet && r.URL.Path == "/api/cloud-orch/snapshot":
			records := index.List()
			if records == nil {
				records = []cloudmcp.ChatRecord{}
			}
			entries := inbox.Unacked("")
			if entries == nil {
				entries = []cloudmcp.InboxEntry{}
			}
			_ = json.NewEncoder(w).Encode(map[string]interface{}{
				"now":      time.Now().UnixMilli(),
				"registry": records,
				"inbox":    entries,
			})
		case r.Method == http.MethodPost && r.URL.Path == "/api/cloud-orch/ack":
			var body struct {
				IDs []string `json:"ids"`
			}
			dec := json.NewDecoder(io.LimitReader(r.Body, 1<<20))
			var trailing interface{}
			if err := dec.Decode(&body); err != nil || len(body.IDs) == 0 || dec.Decode(&trailing) != io.EOF {
				w.WriteHeader(http.StatusBadRequest)
				_ = json.NewEncoder(w).Encode(map[string]string{"error": "bad_request: a JSON body {\"ids\":[...]} is required"})
				return
			}
			n, err := inbox.Ack(body.IDs)
			if err != nil {
				w.WriteHeader(http.StatusInternalServerError)
				_ = json.NewEncoder(w).Encode(map[string]string{"error": err.Error()})
				return
			}
			_ = json.NewEncoder(w).Encode(map[string]int{"acked": n})
		default:
			w.WriteHeader(http.StatusNotFound)
			_ = json.NewEncoder(w).Encode(map[string]string{"error": "not_found: " + r.URL.Path})
		}
	})
}

// newCloudMCPHandler mounts exactly /mcp/cloud: the native MCP endpoint the
// harnesses on this host call over loopback to orchestrate each other. The
// adapters wrap the managers the daemon already runs; nothing here starts a
// harness. No orchestration stores: tests of tools/list.
func newCloudMCPHandler(token string, mgr *dsh.Manager, openCodeMgr *opencode.Manager, codexMgr *codex.Manager) http.Handler {
	return newCloudMCPHandlerWithOrch(
		token,
		cloudHarnesses(mgr, openCodeMgr, codexMgr, agy.NewManager("", "", ""), claude.NewManager("", "", ""), fx.NewManager("", "")),
		nil, nil,
	)
}

// newCloudMCPHandlerWithOrch is newCloudMCPHandler with explicit harness
// adapters and the optional durable stores (the same instances the sync
// endpoint and the callback loops use).
func newCloudMCPHandlerWithOrch(token string, harnesses []cloudmcp.Harness, index cloudmcp.ChatIndex, inbox cloudmcp.MessageInbox) http.Handler {
	mux := http.NewServeMux()
	server := cloudmcp.NewServer(harnesses...)
	if index != nil || inbox != nil {
		server.SetOrchestration(index, inbox)
	}
	mux.Handle("/mcp/cloud", authMiddleware(token, server))
	return mux
}

// cloudMCPWaitBudget is the bounded wait of cloud_chat_prompt; the HTTP write
// timeout must leave room for it plus the reply. It duplicates
// defaultWaitTimeout in pkg/cloudmcp and must stay in sync with it (cmd may
// import pkg, never the reverse).
const cloudMCPWaitBudget = 120 * time.Second

// cloudMCPStartupAllowance covers the work around that wait in a single tool
// call: an OpenCode cold start (up to ~45 s), prompt submission, and margin for
// a slow harness, so the write timeout cannot expire before the wait budget.
// It duplicates startupAllowance in pkg/cloudmcp and must stay in sync with it.
const cloudMCPStartupAllowance = 180 * time.Second

// cloudMCPWriteMargin is extra write time past the handler's request deadline,
// so a timed-out handler can still write its error response: the write deadline
// starts before the handler runs (body read, routing), not when it starts
// waiting.
const cloudMCPWriteMargin = 30 * time.Second

// cloudMCPReadTimeout bounds reading one request, headers and body. The HTTP
// write deadline is armed when the headers are read, before the body, while the
// MCP request deadline starts inside the handler: the body read therefore eats
// into the write margin and must be added to the write budget.
const cloudMCPReadTimeout = 30 * time.Second

// newCloudMCPServer builds the loopback /mcp/cloud server. baseCtx is the parent
// of every request context, so cancelling it aborts in-flight MCP calls.
func newCloudMCPServer(port int, handler http.Handler, baseCtx context.Context) *http.Server {
	return &http.Server{
		Addr:    net.JoinHostPort(cloudMCPHost, strconv.Itoa(port)),
		Handler: handler,
		BaseContext: func(net.Listener) context.Context {
			return baseCtx
		},
		ReadHeaderTimeout: 10 * time.Second,
		// Small JSON bodies: slow clients must not hold a connection forever.
		ReadTimeout: cloudMCPReadTimeout,
		// One cloud_chat_prompt call can span an OpenCode cold start (~45 s),
		// prompt submission and the full cloudMCPWaitBudget wait, so the
		// handler's request deadline is the wait budget plus
		// cloudMCPStartupAllowance. The write deadline is armed before the body
		// is read, so WriteTimeout must exceed that deadline by the read budget
		// and cloudMCPWriteMargin or the timeout error response can never be
		// written.
		WriteTimeout:   cloudMCPReadTimeout + cloudMCPWaitBudget + cloudMCPStartupAllowance + cloudMCPWriteMargin,
		IdleTimeout:    120 * time.Second,
		MaxHeaderBytes: 64 << 10,
	}
}

// shutdownCloudMCP quiesces the /mcp/cloud server: it cancels the contexts of
// in-flight requests first (so no handler keeps driving a manager), then stops
// accepting new ones and waits up to grace for the handlers to return.
// Connections still open after that are force-closed.
func shutdownCloudMCP(srv *http.Server, cancel context.CancelFunc, grace time.Duration) {
	cancel()
	ctx, cancelShutdown := context.WithTimeout(context.Background(), grace)
	defer cancelShutdown()
	if err := srv.Shutdown(ctx); err != nil {
		_ = srv.Close()
	}
}

func serveWithManagers(ctx context.Context, cfg config, mgr *dsh.Manager, openCodeMgr *opencode.Manager, codexMgr *codex.Manager) error {
	relay := newMCPRelay(cfg)
	agyMgr := agy.NewManager(cfg.home, cfg.workspace, cfg.agyBin)
	fxMgr := fx.NewManager(cfg.home, cfg.workspace)
	claudeMgr := claude.NewManager(cfg.home, cfg.workspace, "")
	// one set of harness adapters, shared by the MCP tools and the callback loops
	harnesses := cloudHarnesses(mgr, openCodeMgr, codexMgr, agyMgr, claudeMgr, fxMgr)
	harnessByName := make(map[string]cloudmcp.Harness, len(harnesses))
	for _, h := range harnesses {
		harnessByName[h.Name()] = h
	}
	lookup := func(agent string) (cloudmcp.Harness, bool) {
		h, ok := harnessByName[agent]
		return h, ok
	}
	// the durable registry/inbox shared by the tools, the app sync endpoint and the
	// callback loops; a broken store is logged and orchestration stays off
	orch := openCloudOrchStores(cfg.home)
	orchCtx, orchCancel := context.WithCancel(ctx)
	defer orchCancel() // also on the early returns below; shutdown cancels it too (idempotent)
	srv := &http.Server{
		Addr:              net.JoinHostPort(cfg.host, strconv.Itoa(cfg.port)),
		Handler:           newHandlerWithFx(cfg, mgr, openCodeMgr, codexMgr, agyMgr, fxMgr, relay, orch),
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
	var cloudSrv *http.Server
	var cloudLn net.Listener
	var cloudCancel context.CancelFunc
	if cfg.cloudMCPPort > 0 {
		cloudBaseCtx, cancel := context.WithCancel(context.Background())
		cloudCancel = cancel
		cloudSrv = newCloudMCPServer(cfg.cloudMCPPort, newCloudMCPHandlerWithOrch(cfg.token, harnesses, orch.index, orch.inbox), cloudBaseCtx)
		cloudLn, err = net.Listen("tcp", cloudSrv.Addr)
		if err != nil {
			cancel()
			_ = ln.Close()
			if relayLn != nil {
				_ = relayLn.Close()
			}
			return err
		}
	}
	// Child callbacks: track the registry's running chats and deliver queued callbacks
	// to their orchestrator once it is idle. Both stop with orchCtx at shutdown,
	// joined there before the harness managers are stopped.
	var orchWG sync.WaitGroup
	if orch.index != nil && orch.inbox != nil {
		orchWG.Add(2)
		go func() {
			defer orchWG.Done()
			cloudmcp.TrackStates(orchCtx, orch.index, orch.inbox, lookup, 5*time.Second)
		}()
		go func() {
			defer orchWG.Done()
			cloudmcp.RunCallbacks(orchCtx, orch.index, orch.inbox, lookup, 5*time.Second)
		}()
	}
	errCh := make(chan error, 1)
	go func() { errCh <- srv.Serve(ln) }()
	var relayErrCh chan error
	if relaySrv != nil {
		relayErrCh = make(chan error, 1)
		go func() { relayErrCh <- relaySrv.Serve(relayLn) }()
	}
	var cloudErrCh chan error
	if cloudSrv != nil {
		cloudErrCh = make(chan error, 1)
		go func() { cloudErrCh <- cloudSrv.Serve(cloudLn) }()
	}

	// shutdown quiesces the /mcp/cloud listener first: no new requests are
	// accepted and in-flight ones are cancelled and drained, so none of them can
	// Ensure (restart) a harness subprocess while it is being stopped. Then it
	// stops the dsh, OpenCode and Codex subprocesses, closes the phone relay
	// socket (its pending local requests fail with 502), and drains the HTTP
	// servers.
	shutdown := func() {
		// the callback loops first: they read through the harness managers. Join them
		// (bounded: a harness call may ignore the cancel) before any manager stops.
		orchCancel()
		orchDone := make(chan struct{})
		go func() {
			orchWG.Wait()
			close(orchDone)
		}()
		select {
		case <-orchDone:
		case <-time.After(5 * time.Second):
		}
		if cloudSrv != nil {
			shutdownCloudMCP(cloudSrv, cloudCancel, 5*time.Second)
		}
		if mgr != nil {
			mgr.StopAll()
		}
		if openCodeMgr != nil {
			openCodeMgr.StopAll()
		}
		if codexMgr != nil {
			codexMgr.StopAll()
		}
		if agyMgr != nil {
			agyMgr.StopAll()
		}
		if claudeMgr != nil {
			claudeMgr.StopAll()
		}
		fxMgr.StopAll()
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
		if cloudErrCh != nil {
			<-cloudErrCh
		}
		return nil
	case err := <-errCh:
		shutdown()
		if relayErrCh != nil {
			<-relayErrCh
		}
		if cloudErrCh != nil {
			<-cloudErrCh
		}
		if errors.Is(err, http.ErrServerClosed) {
			return nil
		}
		return err
	case err := <-relayErrCh:
		shutdown()
		<-errCh
		if cloudErrCh != nil {
			<-cloudErrCh
		}
		if errors.Is(err, http.ErrServerClosed) {
			return nil
		}
		return err
	case err := <-cloudErrCh:
		shutdown()
		<-errCh
		if relayErrCh != nil {
			<-relayErrCh
		}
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
	openCodeMgr := opencode.NewManager(cfg.home, cfg.workspace, "")
	codexMgr := codex.NewManager(cfg.home, cfg.workspace, "")
	fmt.Printf("dsh-bridge listening on http://%s (home=%s workspace=%s)\n",
		net.JoinHostPort(cfg.host, strconv.Itoa(cfg.port)), cfg.home, cfg.workspace)
	if cfg.mcpRelayPort > 0 {
		fmt.Printf("dsh-bridge mcp relay listening on http://%s\n",
			net.JoinHostPort(cfg.mcpRelayHost, strconv.Itoa(cfg.mcpRelayPort)))
	}
	if cfg.cloudMCPPort > 0 {
		fmt.Printf("dsh-bridge cloud mcp listening on http://%s/mcp/cloud\n",
			net.JoinHostPort(cloudMCPHost, strconv.Itoa(cfg.cloudMCPPort)))
	}
	if err := serveWithManagers(ctx, cfg, mgr, openCodeMgr, codexMgr); err != nil {
		fmt.Fprintf(os.Stderr, "dsh-bridge: %v\n", err)
		return 1
	}
	return 0
}

func main() {
	os.Exit(runMain(os.Args[1:], os.Getenv))
}
