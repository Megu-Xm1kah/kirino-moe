package hub

// Browser access to agy's own web UI (the hub serves it at its port). The bridge patches agy so the hub only accepts
// the app's secret header name, but the web UI's JS (stored compressed inside agy, never patched) always sends
// `x-codeium-csrf-token`, so a patched hub refuses it. WebProxy is a small reverse proxy on its own loopback port that
// renames that header (in HTTP requests and inside the hub WebSocket's JSON frames) and adds the hub's real CSRF value.
//
// Since the proxy adds the secret header itself, it must not be open to every app on the device: it only answers a
// browser holding its cookie. The cookie comes from a one-time login link the app gets from the bridge API
// (GET /api/agy/web), so only the app can hand it out. The real CSRF value never reaches the browser: the page gets a
// placeholder, which the proxy swaps back in the places the web UI sends it (header, `?csrf=` artifact links,
// `csrfToken` cookie).
//
// Bridge API (behind the bridge's own auth):
//
//	GET  /api/agy/web[?cascade=ID]   login link opening that chat (/c/<ID>) or the web UI's home
//	GET  /api/agy/web/settings       {enabled, port}
//	POST /api/agy/web/settings       {"enabled": bool}: on picks/keeps the port and starts it; off stops it and
//	                                 signs out every browser (new cookie key)

import (
	"bytes"
	"context"
	"crypto/hmac"
	"crypto/rand"
	"crypto/sha256"
	"crypto/subtle"
	"encoding/base64"
	"encoding/hex"
	"encoding/json"
	"errors"
	"fmt"
	"html"
	"io"
	"log"
	"math/big"
	"net"
	"net/http"
	"net/http/httputil"
	"net/url"
	"os"
	"path/filepath"
	"regexp"
	"strconv"
	"strings"
	"sync"
	"time"

	"github.com/gorilla/websocket"

	"gemini-server/pkg/security"
)

const (
	webCookieName   = "antigem_agy_web"
	webCookieMaxAge = 30 * 24 * time.Hour
	webLoginTTL     = 2 * time.Minute
	webLoginPath    = "/__antigem/login"
	// webPlaceholder is the CSRF value the browser sees instead of the hub's real one
	webPlaceholder = "antigem-proxy"
	// webMaxHTML caps an HTML page the proxy rewrites in memory (the hub's index page is ~4 KB)
	webMaxHTML = 8 << 20
	// webSocketWriteWait bounds one relayed WebSocket frame write
	webSocketWriteWait = 10 * time.Second
)

var (
	cascadeIDRe  = regexp.MustCompile(`^[A-Za-z0-9_-]{1,100}$`)
	pageCsrfRe   = regexp.MustCompile(`("csrfToken"\s*:\s*")[^"]*(")`)
	errWebNoHub  = errors.New("Antigravity is turned off in the app")
	errWebOff    = errors.New("browser access for Antigravity is off (turn it on in Settings → Antigravity)")
	errWebNoPort = errors.New("no free port for browser access")
)

// webConfig is saved in ~/.antigem_bridge/agy_web.json (0600).
type webConfig struct {
	Enabled bool `json:"enabled"`
	// Port: picked once and kept, the browser's cookie is bound to it
	Port int `json:"port"`
	// CookieKey signs the login cookie (hex); a new one signs out every browser
	CookieKey string `json:"cookie_key"`
}

// WebProxy serves agy's web UI to a logged-in browser through the bridge. Attach it to the hub manager before use.
type WebProxy struct {
	file string

	mu      sync.Mutex
	cfg     webConfig
	mgr     *HubManager
	srv     *http.Server
	logins  map[string]webLogin
	sockets map[*websocket.Conn]struct{}
}

type webLogin struct {
	cascade string
	expires time.Time
}

// NewWebProxy reads the saved settings from dir (the bridge's private folder, ~/.antigem_bridge).
func NewWebProxy(dir string) *WebProxy {
	p := &WebProxy{file: filepath.Join(dir, "agy_web.json"), logins: map[string]webLogin{}, sockets: map[*websocket.Conn]struct{}{}}
	if b, err := os.ReadFile(p.file); err == nil {
		_ = json.Unmarshal(b, &p.cfg)
	}
	return p
}

// DefaultWebProxyDir is the bridge's private folder (where the security token lives too).
func DefaultWebProxyDir() string {
	home, err := os.UserHomeDir()
	if err != nil || home == "" {
		home = "/data/data/com.termux/files/home"
	}
	return filepath.Join(home, ".antigem_bridge")
}

// Attach links the hub manager and starts the proxy when browser access was left on.
func (p *WebProxy) Attach(mgr *HubManager) {
	p.mu.Lock()
	defer p.mu.Unlock()
	p.mgr = mgr
	if p.cfg.Enabled && !mgr.Disabled {
		if err := p.startLocked(); err != nil {
			log.Printf("[AGY Web] could not start browser access: %v", err)
		}
	}
}

// Close stops the proxy (bridge shutdown); the setting stays as it is.
func (p *WebProxy) Close() {
	p.mu.Lock()
	defer p.mu.Unlock()
	p.stopLocked()
}

func (p *WebProxy) saveLocked() error {
	b, err := json.MarshalIndent(p.cfg, "", "  ")
	if err != nil {
		return err
	}
	_ = os.MkdirAll(filepath.Dir(p.file), 0o700)
	if err := os.WriteFile(p.file, append(b, '\n'), 0o600); err != nil {
		return err
	}
	_ = os.Chmod(p.file, 0o600)
	return nil
}

func newCookieKey() string {
	b := make([]byte, 32)
	_, _ = rand.Read(b)
	return hex.EncodeToString(b)
}

// startLocked listens on the saved port (a new one when it is taken: the browser then logs in again).
func (p *WebProxy) startLocked() error {
	if p.srv != nil {
		return nil
	}
	if p.cfg.CookieKey == "" {
		p.cfg.CookieKey = newCookieKey()
	}
	var l net.Listener
	var err error
	if p.cfg.Port != 0 {
		l, err = net.Listen("tcp", fmt.Sprintf("127.0.0.1:%d", p.cfg.Port))
	}
	if l == nil {
		port := pickAgyWebPort()
		if port == 0 {
			return errWebNoPort
		}
		if l, err = net.Listen("tcp", fmt.Sprintf("127.0.0.1:%d", port)); err != nil {
			return err
		}
		p.cfg.Port = port
	}
	if err := p.saveLocked(); err != nil {
		log.Printf("[AGY Web] could not save settings: %v", err)
	}
	srv := &http.Server{Handler: http.HandlerFunc(p.serveProxy), ReadHeaderTimeout: 20 * time.Second}
	p.srv = srv
	go func() {
		if err := srv.Serve(l); err != nil && !errors.Is(err, http.ErrServerClosed) {
			log.Printf("[AGY Web] proxy stopped: %v", err)
		}
	}()
	log.Printf("[AGY Web] browser access on http://127.0.0.1:%d", p.cfg.Port)
	return nil
}

// stopLocked closes the listener, open requests and the WebSockets (Close does not reach hijacked connections).
func (p *WebProxy) stopLocked() {
	if p.srv != nil {
		_ = p.srv.Close()
		p.srv = nil
	}
	for c := range p.sockets {
		_ = c.Close()
	}
	p.sockets = map[*websocket.Conn]struct{}{}
	p.logins = map[string]webLogin{}
}

// pickAgyWebPort finds a free loopback port.
func pickAgyWebPort() int {
	for i := 0; i < 50; i++ {
		n, err := rand.Int(rand.Reader, big.NewInt(900))
		if err != nil {
			break
		}
		port := 39100 + int(n.Int64())
		if l, err := net.Listen("tcp", fmt.Sprintf("127.0.0.1:%d", port)); err == nil {
			_ = l.Close()
			return port
		}
	}
	if l, err := net.Listen("tcp", "127.0.0.1:0"); err == nil {
		port := l.Addr().(*net.TCPAddr).Port
		_ = l.Close()
		return port
	}
	return 0
}

// ---- bridge API ----

func webJSON(w http.ResponseWriter, code int, v interface{}) {
	w.Header().Set("Content-Type", "application/json")
	w.WriteHeader(code)
	_ = json.NewEncoder(w).Encode(v)
}

// ServeHTTP answers /api/agy/web and /api/agy/web/settings.
func (p *WebProxy) ServeHTTP(w http.ResponseWriter, r *http.Request) {
	switch strings.TrimSuffix(r.URL.Path, "/") {
	case "/api/agy/web":
		if r.Method != http.MethodGet {
			http.Error(w, "Method not allowed", http.StatusMethodNotAllowed)
			return
		}
		p.handleLink(w, r)
	case "/api/agy/web/settings":
		switch r.Method {
		case http.MethodGet:
			p.mu.Lock()
			on, port := p.cfg.Enabled, p.cfg.Port
			p.mu.Unlock()
			webJSON(w, http.StatusOK, map[string]interface{}{"success": true, "enabled": on, "port": port})
		case http.MethodPost:
			p.handleSettings(w, r)
		default:
			http.Error(w, "Method not allowed", http.StatusMethodNotAllowed)
		}
	default:
		http.NotFound(w, r)
	}
}

func (p *WebProxy) handleSettings(w http.ResponseWriter, r *http.Request) {
	var body struct {
		Enabled *bool `json:"enabled"`
	}
	if err := json.NewDecoder(io.LimitReader(r.Body, 4096)).Decode(&body); err != nil || body.Enabled == nil {
		webJSON(w, http.StatusBadRequest, map[string]interface{}{"success": false, "error": `expected {"enabled": true|false}`})
		return
	}
	p.mu.Lock()
	defer p.mu.Unlock()
	if *body.Enabled {
		p.cfg.Enabled = true
		if p.mgr != nil && p.mgr.Disabled {
			_ = p.saveLocked()
			webJSON(w, http.StatusOK, map[string]interface{}{"success": false, "enabled": true, "port": p.cfg.Port, "error": errWebNoHub.Error()})
			return
		}
		if err := p.startLocked(); err != nil {
			p.cfg.Enabled = false
			_ = p.saveLocked()
			webJSON(w, http.StatusOK, map[string]interface{}{"success": false, "enabled": false, "error": err.Error()})
			return
		}
	} else {
		p.cfg.Enabled = false
		p.stopLocked()
		// signs out every browser that logged in
		p.cfg.CookieKey = newCookieKey()
		if err := p.saveLocked(); err != nil {
			log.Printf("[AGY Web] could not save settings: %v", err)
		}
		log.Printf("[AGY Web] browser access off")
	}
	webJSON(w, http.StatusOK, map[string]interface{}{"success": true, "enabled": p.cfg.Enabled, "port": p.cfg.Port})
}

// handleLink gives a one-time login link (valid webLoginTTL) that opens the chat in the web UI.
func (p *WebProxy) handleLink(w http.ResponseWriter, r *http.Request) {
	cascade := r.URL.Query().Get("cascade")
	if cascade != "" && !cascadeIDRe.MatchString(cascade) {
		webJSON(w, http.StatusBadRequest, map[string]interface{}{"success": false, "error": "invalid cascade id"})
		return
	}
	p.mu.Lock()
	defer p.mu.Unlock()
	if p.mgr == nil || p.mgr.Disabled {
		webJSON(w, http.StatusOK, map[string]interface{}{"success": false, "web_enabled": p.cfg.Enabled, "error": errWebNoHub.Error()})
		return
	}
	if !p.cfg.Enabled {
		webJSON(w, http.StatusOK, map[string]interface{}{"success": false, "web_enabled": false, "error": errWebOff.Error()})
		return
	}
	if err := p.startLocked(); err != nil {
		webJSON(w, http.StatusOK, map[string]interface{}{"success": false, "web_enabled": true, "error": err.Error()})
		return
	}
	if !p.mgr.hubPortOpen() {
		webJSON(w, http.StatusOK, map[string]interface{}{"success": false, "web_enabled": true, "hub_online": false,
			"error": "the Antigravity hub is not running"})
		return
	}
	now := time.Now()
	for k, v := range p.logins {
		if now.After(v.expires) {
			delete(p.logins, k)
		}
	}
	b := make([]byte, 32)
	if _, err := rand.Read(b); err != nil {
		webJSON(w, http.StatusInternalServerError, map[string]interface{}{"success": false, "error": err.Error()})
		return
	}
	t := base64.RawURLEncoding.EncodeToString(b)
	p.logins[t] = webLogin{cascade: cascade, expires: now.Add(webLoginTTL)}
	link := fmt.Sprintf("http://127.0.0.1:%d%s?t=%s", p.cfg.Port, webLoginPath, t)
	webJSON(w, http.StatusOK, map[string]interface{}{"success": true, "web_enabled": true, "hub_online": true,
		"url": link, "port": p.cfg.Port, "expires_in": int(webLoginTTL.Seconds())})
}

// ---- the proxy ----

func (p *WebProxy) cookieValue(expires time.Time, key string) string {
	exp := strconv.FormatInt(expires.Unix(), 10)
	mac := hmac.New(sha256.New, []byte(key))
	mac.Write([]byte("agy-web|" + exp))
	return exp + "." + base64.RawURLEncoding.EncodeToString(mac.Sum(nil))
}

func (p *WebProxy) cookieOK(r *http.Request, key string) bool {
	c, err := r.Cookie(webCookieName)
	if err != nil {
		return false
	}
	exp, _, ok := strings.Cut(c.Value, ".")
	if !ok {
		return false
	}
	n, err := strconv.ParseInt(exp, 10, 64)
	if err != nil || time.Now().Unix() > n {
		return false
	}
	want := p.cookieValue(time.Unix(n, 0), key)
	return subtle.ConstantTimeCompare([]byte(want), []byte(c.Value)) == 1
}

func webPage(w http.ResponseWriter, code int, title, text string) {
	w.Header().Set("Content-Type", "text/html; charset=utf-8")
	w.Header().Set("Cache-Control", "no-store")
	w.WriteHeader(code)
	_, _ = fmt.Fprintf(w, `<!doctype html><html><head><meta charset="utf-8"><meta name="viewport" content="width=device-width, initial-scale=1">`+
		`<title>%s</title></head><body style="font-family:sans-serif;padding:24px;max-width:520px;margin:auto">`+
		`<h2>%s</h2><p>%s</p></body></html>`, html.EscapeString(title), html.EscapeString(title), html.EscapeString(text))
}

func (p *WebProxy) serveProxy(w http.ResponseWriter, r *http.Request) {
	p.mu.Lock()
	port, key, mgr := p.cfg.Port, p.cfg.CookieKey, p.mgr
	p.mu.Unlock()

	// DNS rebinding: only our own address
	own := strconv.Itoa(port)
	if r.Host != "127.0.0.1:"+own && r.Host != "localhost:"+own {
		http.Error(w, "Forbidden", http.StatusForbidden)
		return
	}
	// another website in the same browser
	if o := r.Header.Get("Origin"); o != "" && o != "http://"+r.Host {
		http.Error(w, "Forbidden", http.StatusForbidden)
		return
	}

	if r.URL.Path == webLoginPath {
		p.serveLogin(w, r, key)
		return
	}
	if !p.cookieOK(r, key) {
		webPage(w, http.StatusUnauthorized, "Open this from AntiGem",
			"This page shows your Antigravity chats. Open it with the Browser chip in an Antigravity chat in AntiGem.")
		return
	}
	if mgr == nil {
		webPage(w, http.StatusBadGateway, "Antigravity is not running", "Start the Antigravity hub in AntiGem and reload this page.")
		return
	}
	csrf := mgr.CurrentCsrf()
	if csrf == "" && mgr.hubPortOpen() {
		csrf = mgr.FetchCsrfToken()
	}
	header := security.DefaultHeader
	if mgr.SecurityToken != "" && !mgr.NoPatch {
		header = security.BuildFramedHeader(mgr.SecurityToken)
	}
	hubHost := "127.0.0.1:" + mgr.HubPort

	if websocket.IsWebSocketUpgrade(r) {
		p.serveSocket(w, r, hubHost, header, csrf)
		return
	}
	p.serveHTTP(w, r, hubHost, header, csrf)
}

// serveLogin trades a one-time link for the cookie. The page then moves on by script: a redirect would still count
// as the cross-site navigation that opened the link, and the SameSite=Strict cookie would not be sent with it.
func (p *WebProxy) serveLogin(w http.ResponseWriter, r *http.Request, key string) {
	t := r.URL.Query().Get("t")
	p.mu.Lock()
	login, ok := p.logins[t]
	if ok {
		delete(p.logins, t)
	}
	p.mu.Unlock()
	if !ok || t == "" || time.Now().After(login.expires) {
		if p.cookieOK(r, key) {
			// an old link opened again by a logged-in browser: just go to the web UI
			login = webLogin{}
		} else {
			webPage(w, http.StatusUnauthorized, "This link has expired",
				"Open the page again with the Browser chip in an Antigravity chat in AntiGem.")
			return
		}
	} else {
		expires := time.Now().Add(webCookieMaxAge)
		http.SetCookie(w, &http.Cookie{Name: webCookieName, Value: p.cookieValue(expires, key), Path: "/",
			Expires: expires, MaxAge: int(webCookieMaxAge.Seconds()), HttpOnly: true, SameSite: http.SameSiteStrictMode})
	}
	target := "/"
	if login.cascade != "" {
		target = "/c/" + login.cascade
	}
	js, _ := json.Marshal(target)
	w.Header().Set("Content-Type", "text/html; charset=utf-8")
	w.Header().Set("Cache-Control", "no-store")
	w.Header().Set("Referrer-Policy", "no-referrer")
	_, _ = fmt.Fprintf(w, `<!doctype html><html><head><meta charset="utf-8"><title>Antigravity</title></head><body>`+
		`<script>location.replace(%s)</script><noscript><a href="%s">Open Antigravity</a></noscript></body></html>`,
		js, html.EscapeString(target))
}

// hubRequestHeaders turns the browser's request headers into the hub's: our cookie out, the CSRF header renamed with
// the real value, Origin set to the hub's own (agy checks it), no Referer.
func hubRequestHeaders(h http.Header, hubHost, header, csrf string) {
	h.Del(security.DefaultHeader)
	h.Del(header)
	if csrf != "" {
		h[header] = []string{csrf}
	}
	if h.Get("Origin") != "" {
		h.Set("Origin", "http://"+hubHost)
	}
	h.Del("Referer")
	// cookies: drop ours, the web UI's csrfToken cookie gets the real value
	if cookies := (&http.Request{Header: h}).Cookies(); len(cookies) > 0 {
		var kept []string
		for _, c := range cookies {
			switch c.Name {
			case webCookieName:
				continue
			case "csrfToken":
				if csrf != "" {
					c.Value = csrf
				}
			}
			kept = append(kept, c.Name+"="+c.Value)
		}
		h.Del("Cookie")
		if len(kept) > 0 {
			h.Set("Cookie", strings.Join(kept, "; "))
		}
	}
}

func (p *WebProxy) serveHTTP(w http.ResponseWriter, r *http.Request, hubHost, header, csrf string) {
	rp := &httputil.ReverseProxy{
		Rewrite: func(pr *httputil.ProxyRequest) {
			pr.Out.URL.Scheme = "http"
			pr.Out.URL.Host = hubHost
			pr.Out.Host = hubHost
			hubRequestHeaders(pr.Out.Header, hubHost, header, csrf)
			// artifact links carry the CSRF value in the query
			if q := pr.Out.URL.Query(); q.Has("csrf") && csrf != "" {
				q.Set("csrf", csrf)
				pr.Out.URL.RawQuery = q.Encode()
			}
			// answers come back uncompressed (loopback) so the CSRF value in pages can be replaced; the web UI also
			// fetches its page again by script (no text/html Accept) to refresh the value
			pr.Out.Header.Del("Accept-Encoding")
		},
		FlushInterval: -1,
		ModifyResponse: func(resp *http.Response) error {
			return hideCsrf(resp, header, csrf)
		},
		ErrorHandler: func(w http.ResponseWriter, r *http.Request, err error) {
			log.Printf("[AGY Web] %s %s: %v", r.Method, r.URL.Path, err)
			webPage(w, http.StatusBadGateway, "Antigravity is not running", "Start the Antigravity hub in AntiGem and reload this page.")
		},
	}
	rp.ServeHTTP(w, r)
}

// hideCsrf keeps the hub's real CSRF value (and the secret header name) out of what the browser gets.
func hideCsrf(resp *http.Response, header, csrf string) error {
	resp.Header.Del(security.DefaultHeader)
	resp.Header.Del(header)
	if cookies := resp.Header.Values("Set-Cookie"); len(cookies) > 0 {
		resp.Header.Del("Set-Cookie")
		for _, c := range cookies {
			if csrf != "" {
				c = strings.ReplaceAll(c, csrf, webPlaceholder)
			}
			resp.Header.Add("Set-Cookie", c)
		}
	}
	if csrf == "" || resp.Header.Get("Content-Encoding") != "" {
		return nil
	}
	ct := resp.Header.Get("Content-Type")
	isPage := strings.HasPrefix(ct, "text/html")
	isAuth := resp.Request != nil && resp.Request.URL.Path == "/auth" && strings.HasPrefix(ct, "application/json")
	if !isPage && !isAuth {
		return nil
	}
	body, err := io.ReadAll(io.LimitReader(resp.Body, webMaxHTML+1))
	_ = resp.Body.Close()
	if err != nil {
		return err
	}
	if len(body) > webMaxHTML {
		return errors.New("page too large to pass through")
	}
	if isPage {
		body = pageCsrfRe.ReplaceAll(body, []byte("${1}"+webPlaceholder+"${2}"))
	}
	body = bytes.ReplaceAll(body, []byte(csrf), []byte(webPlaceholder))
	resp.Body = io.NopCloser(bytes.NewReader(body))
	resp.ContentLength = int64(len(body))
	resp.Header.Set("Content-Length", strconv.Itoa(len(body)))
	return nil
}

var webUpgrader = websocket.Upgrader{
	ReadBufferSize:  32 << 10,
	WriteBufferSize: 32 << 10,
	// the Origin was checked in serveProxy
	CheckOrigin: func(*http.Request) bool { return true },
}

// serveSocket relays a WebSocket (the web UI's /connect-websocket, voice) to the hub. Frames from the browser that
// start a call carry their headers inside the JSON: the CSRF one is renamed there.
func (p *WebProxy) serveSocket(w http.ResponseWriter, r *http.Request, hubHost, header, csrf string) {
	h := r.Header.Clone()
	for _, k := range []string{"Upgrade", "Connection", "Sec-Websocket-Key", "Sec-Websocket-Version",
		"Sec-Websocket-Extensions", "Sec-Websocket-Protocol", "Host", "Content-Length"} {
		h.Del(k)
	}
	hubRequestHeaders(h, hubHost, header, csrf)
	u := url.URL{Scheme: "ws", Host: hubHost, Path: r.URL.Path, RawQuery: r.URL.RawQuery}
	dialer := websocket.Dialer{HandshakeTimeout: 15 * time.Second, Subprotocols: websocket.Subprotocols(r),
		ReadBufferSize: 32 << 10, WriteBufferSize: 32 << 10}
	ctx, cancel := context.WithTimeout(r.Context(), 15*time.Second)
	hubConn, resp, err := dialer.DialContext(ctx, u.String(), h)
	cancel()
	if err != nil {
		code := http.StatusBadGateway
		if resp != nil {
			code = resp.StatusCode
		}
		log.Printf("[AGY Web] WebSocket %s: %v", r.URL.Path, err)
		http.Error(w, "the Antigravity hub refused the connection", code)
		return
	}
	var respHeader http.Header
	if sp := hubConn.Subprotocol(); sp != "" {
		respHeader = http.Header{"Sec-Websocket-Protocol": {sp}}
	}
	browser, err := webUpgrader.Upgrade(w, r, respHeader)
	if err != nil {
		_ = hubConn.Close()
		return
	}

	p.mu.Lock()
	if p.srv == nil {
		// browser access was turned off meanwhile
		p.mu.Unlock()
		_ = browser.Close()
		_ = hubConn.Close()
		return
	}
	p.sockets[browser] = struct{}{}
	p.sockets[hubConn] = struct{}{}
	p.mu.Unlock()
	defer func() {
		p.mu.Lock()
		delete(p.sockets, browser)
		delete(p.sockets, hubConn)
		p.mu.Unlock()
		_ = browser.Close()
		_ = hubConn.Close()
	}()

	done := make(chan struct{}, 2)
	go func() {
		relaySocket(hubConn, browser, func(b []byte) []byte { return renameFrameCsrf(b, header, csrf) })
		done <- struct{}{}
	}()
	go func() {
		relaySocket(browser, hubConn, nil)
		done <- struct{}{}
	}()
	<-done
}

// relaySocket copies messages from src to dst until one side closes, passing the close code on.
func relaySocket(dst, src *websocket.Conn, rewrite func([]byte) []byte) {
	for {
		kind, msg, err := src.ReadMessage()
		if err != nil {
			code, text := websocket.CloseNormalClosure, ""
			var ce *websocket.CloseError
			if errors.As(err, &ce) {
				code, text = ce.Code, ce.Text
				if code == websocket.CloseNoStatusReceived || code == websocket.CloseAbnormalClosure || code == websocket.CloseTLSHandshake {
					code = websocket.CloseNormalClosure
				}
			}
			_ = dst.WriteControl(websocket.CloseMessage, websocket.FormatCloseMessage(code, text), time.Now().Add(time.Second))
			return
		}
		if kind == websocket.TextMessage && rewrite != nil {
			msg = rewrite(msg)
		}
		// a frozen browser tab or an idle hub must not pin both relay goroutines and sockets forever
		_ = dst.SetWriteDeadline(time.Now().Add(webSocketWriteWait))
		if err := dst.WriteMessage(kind, msg); err != nil {
			return
		}
	}
}

// renameFrameCsrf rewrites a call's start frame {"headers":{"x-codeium-csrf-token":[…]},…}: the CSRF header gets the
// hub's secret name and real value. Other frames pass unchanged (the payload stays raw JSON).
func renameFrameCsrf(msg []byte, header, csrf string) []byte {
	if !bytes.Contains(msg, []byte(`"headers"`)) {
		return msg
	}
	var frame map[string]json.RawMessage
	if json.Unmarshal(msg, &frame) != nil {
		return msg
	}
	raw, ok := frame["headers"]
	if !ok {
		return msg
	}
	var headers map[string]json.RawMessage
	if json.Unmarshal(raw, &headers) != nil {
		return msg
	}
	had := false
	for k := range headers {
		if strings.EqualFold(k, security.DefaultHeader) || strings.EqualFold(k, header) {
			delete(headers, k)
			had = true
		}
	}
	if !had && csrf == "" {
		return msg
	}
	if csrf != "" {
		v, _ := json.Marshal([]string{csrf})
		headers[header] = v
	}
	nh, err := json.Marshal(headers)
	if err != nil {
		return msg
	}
	frame["headers"] = nh
	out, err := json.Marshal(frame)
	if err != nil {
		return msg
	}
	return out
}
