package dsh

import (
	"context"
	"crypto/rand"
	"encoding/hex"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"math/big"
	"net"
	"net/http"
	"net/url"
	"os"
	"path/filepath"
	"strings"
	"time"
)

// Plugins and browser access. dsh is built around plugins: a plugin is an npm package (a "bundle" brings a patch layer
// that adds its rows) installed into the profile with pnpm. The bridge does not re-implement that: it calls dsh's own
// plugin manager inside the running dsh (the companion plugin's plugins.* methods). Without dsh's hot reload (off in
// the SDK app) a change applies when dsh restarts, which the bridge does on dsh's next idle use (the profile is part of
// the start fingerprint), or at once with POST /restart.
//
//	GET  /api/dsh/plugins                          bundles (installed, shipped to switch on, offered) and plugin rows
//	POST /api/dsh/plugins/inspect {"spec"}         what an npm name / GitHub repo / tarball / path names, before installing
//	POST /api/dsh/plugins/install {"spec", "request_id"?, "registry"?, "approved_builds"?}
//	POST /api/dsh/plugins/cancel {"request_id"}
//	POST /api/dsh/plugins/bundle {"name", "enabled"}   switch a bundle on or off (shipped optional bundles included)
//	POST /api/dsh/plugins/plugin {"id", "enabled"}     switch one plugin row (entry id from the list)
//	POST /api/dsh/plugins/update {"name", "version", "spec"?, "request_id"?}
//	POST /api/dsh/plugins/remove {"name"}
//	GET  /api/dsh/plugins/versions?name=…
//	GET  /api/dsh/web[?session=ID]                  browser access: dsh's login link (opening that chat), see webLink
//
// Install and update progress comes live over /api/dsh/ws as bridge_live items {type: "plugin", event, request_id…}.

func (m *Manager) handlePlugins(w http.ResponseWriter, r *http.Request, action string) {
	var body struct {
		Spec           string   `json:"spec"`
		RequestID      string   `json:"request_id"`
		Registry       string   `json:"registry"`
		ApprovedBuilds []string `json:"approved_builds"`
		Name           string   `json:"name"`
		ID             string   `json:"id"`
		Enabled        *bool    `json:"enabled"`
		Version        string   `json:"version"`
	}
	if r.Method == http.MethodPost {
		if err := json.NewDecoder(http.MaxBytesReader(w, r.Body, 1<<16)).Decode(&body); err != nil && err != io.EOF {
			badRequest(w, "invalid JSON")
			return
		}
	}
	timeout := 2 * time.Minute
	var method string
	params := map[string]interface{}{}
	switch {
	case action == "" && r.Method == http.MethodGet:
		method = "plugins.list"
	case action == "versions" && r.Method == http.MethodGet:
		method, params["name"] = "plugins.versions", r.URL.Query().Get("name")
	case action == "inspect" && r.Method == http.MethodPost && strings.TrimSpace(body.Spec) != "":
		method, params["spec"] = "plugins.inspect", strings.TrimSpace(body.Spec)
		if body.Registry != "" {
			params["registry"] = body.Registry
		}
	case action == "install" && r.Method == http.MethodPost && strings.TrimSpace(body.Spec) != "":
		method, timeout = "plugins.install", 20*time.Minute
		params["spec"] = strings.TrimSpace(body.Spec)
		params["requestId"] = requestID(body.RequestID)
		if body.Registry != "" {
			params["registry"] = body.Registry
		}
		if len(body.ApprovedBuilds) > 0 {
			params["approvedBuilds"] = body.ApprovedBuilds
		}
	case action == "cancel" && r.Method == http.MethodPost && body.RequestID != "":
		method, params["requestId"] = "plugins.cancel", body.RequestID
	case action == "bundle" && r.Method == http.MethodPost && body.Name != "" && body.Enabled != nil:
		if isManagedBundle(body.Name) {
			fail(w, fmt.Errorf("%s is part of AntiGem's dsh setup (browser access switches the web app)", body.Name))
			return
		}
		if *body.Enabled && contains(otherAppBundles, body.Name) {
			fail(w, fmt.Errorf("%s is another dsh app, which cannot run next to AntiGem's", body.Name))
			return
		}
		method, params["name"], params["enabled"] = "plugins.setBundle", body.Name, *body.Enabled
	case action == "plugin" && r.Method == http.MethodPost && body.ID != "" && body.Enabled != nil:
		method, params["id"], params["enabled"] = "plugins.setPlugin", body.ID, *body.Enabled
	case action == "update" && r.Method == http.MethodPost && body.Name != "" && (body.Version != "" || body.Spec != ""):
		method, timeout = "plugins.update", 20*time.Minute
		params["name"], params["version"], params["requestId"] = body.Name, body.Version, requestID(body.RequestID)
		if body.Spec != "" {
			params["spec"] = body.Spec
		}
	case action == "remove" && r.Method == http.MethodPost && body.Name != "":
		if isManagedBundle(body.Name) {
			fail(w, fmt.Errorf("%s is part of AntiGem's dsh setup", body.Name))
			return
		}
		method, timeout, params["name"] = "plugins.remove", 10*time.Minute, body.Name
	default:
		badRequest(w, "unknown plugins request (see the routes in plugins.go)")
		return
	}
	if method == "plugins.list" && m.servePluginListCache(w) {
		return
	}
	ctx, cancel := context.WithTimeout(r.Context(), timeout)
	defer cancel()
	// the plugin manager lives in the running dsh
	if _, err := m.Ensure(ctx); err != nil {
		fail(w, err)
		return
	}
	res, err := m.control(ctx, method, params)
	if err == nil && method == "plugins.remove" && failureCode(res) == "stop-profile" {
		// without hot reload dsh removes no plugin that is loaded: switch it off, restart without it, remove
		res, err = m.removeLoadedBundle(ctx, body.Name)
	}
	if err != nil {
		fail(w, err)
		return
	}
	resp := map[string]interface{}{"success": true, "result": res}
	if id, ok := params["requestId"]; ok {
		resp["request_id"] = id
	}
	if method == "plugins.list" {
		resp["managed"] = []string{bundleBase, bundleWeb, bundleSDK}
		resp["unsupported"] = otherAppBundles
	}
	if p := m.liveProc(); p != nil {
		// dsh applies plugin changes when it restarts (no hot reload in the SDK app)
		resp["restart_pending"] = m.stale(p)
		if method == "plugins.list" && !m.stale(p) {
			m.savePluginListCache(res)
		}
	}
	writeJSON(w, http.StatusOK, resp)
}

// The plugin list comes from the running dsh, and starting dsh takes 10–25 s. The last list read is kept with the
// profile it was read from; while dsh is not running (or is about to restart with new settings) the same profile's
// list is answered at once with "cached": true, and dsh starts in the background for the page's changes and its next
// (live) read.

func (l layout) pluginListCache() string { return filepath.Join(l.rtDir(), "plugins-list.json") }

type pluginListCache struct {
	Profile string          `json:"profile"`
	Result  json.RawMessage `json:"result"`
}

// pluginListKey is what the list depends on: the dsh version and the profile (bundles, plugins, their switches).
func (m *Manager) pluginListKey() string { return m.Version() + "\x00" + m.profileState(m.cfg.load()) }

func (m *Manager) savePluginListCache(res json.RawMessage) {
	if len(res) == 0 {
		return
	}
	b, err := json.Marshal(pluginListCache{Profile: m.pluginListKey(), Result: res})
	if err == nil {
		_ = writeIfChanged(m.l.pluginListCache(), b, 0o600)
	}
}

// servePluginListCache answers GET /plugins from the cache when dsh would have to start first; false when it did not.
func (m *Manager) servePluginListCache(w http.ResponseWriter) bool {
	if p := m.liveProc(); p != nil && (!m.stale(p) || m.busy()) {
		return false
	}
	b, err := os.ReadFile(m.l.pluginListCache())
	if err != nil {
		return false
	}
	var c pluginListCache
	if json.Unmarshal(b, &c) != nil || len(c.Result) == 0 || c.Profile != m.pluginListKey() {
		return false
	}
	go func() {
		ctx, cancel := context.WithTimeout(context.Background(), startTimeout)
		defer cancel()
		if _, err := m.Ensure(ctx); err != nil {
			m.addLog("starting dsh for the plugin list: " + err.Error())
		}
	}()
	writeJSON(w, http.StatusOK, map[string]interface{}{
		"success": true, "result": c.Result, "cached": true, "starting": true,
		"managed": []string{bundleBase, bundleWeb, bundleSDK}, "unsupported": otherAppBundles,
	})
	return true
}

// failureCode is result.error.code of a plugin manager change that failed ("" otherwise).
func failureCode(res json.RawMessage) string {
	var r struct {
		Application string `json:"application"`
		Error       struct {
			Code string `json:"code"`
		} `json:"error"`
	}
	if json.Unmarshal(res, &r) != nil || r.Application != "failed" {
		return ""
	}
	return r.Error.Code
}

// removeLoadedBundle removes a bundle whose plugins run: off, restart without it, then remove. A running reply is
// never cut off for it: the bundle stays switched off and the removal is left for later.
func (m *Manager) removeLoadedBundle(ctx context.Context, name string) (json.RawMessage, error) {
	if _, err := m.control(ctx, "plugins.setBundle", map[string]interface{}{"name": name, "enabled": false}); err != nil {
		return nil, err
	}
	if m.busy() {
		return nil, fmt.Errorf("%s is switched off; remove it again when no reply is running (DeepSeek Harness has to restart without it first)", name)
	}
	m.Stop()
	if _, err := m.Ensure(ctx); err != nil {
		return nil, err
	}
	return m.control(ctx, "plugins.remove", map[string]interface{}{"name": name})
}

func requestID(given string) string {
	if given = strings.TrimSpace(given); given != "" {
		return given
	}
	b := make([]byte, 8)
	_, _ = rand.Read(b)
	return "antigem-" + hex.EncodeToString(b)
}

// --- browser access ------------------------------------------------------------------------------

// otherAppBundles are dsh's other app surfaces (their own stdin/stdout protocol or one-shot runner): switched on
// next to the SDK app they would fight over stdin/stdout.
var otherAppBundles = []string{"@deepseek-ai/dsh-acp-app", "@deepseek-ai/dsh-headless", "@deepseek-ai/dsh-sdk-minimal"}

func contains(list []string, s string) bool {
	for _, x := range list {
		if x == s {
			return true
		}
	}
	return false
}

// errWebOff: browser access is turned off in the settings.
var errWebOff = errors.New("browser access is off (turn it on in DeepSeek Harness's settings)")

// handleWeb answers GET /web[?session=ID] with dsh's login link: opened in a browser on this device it logs in with
// dsh's signed cookie (bound to 127.0.0.1:<port>, so it lasts across dsh restarts) and, with a session, opens that chat.
func (m *Manager) handleWeb(w http.ResponseWriter, r *http.Request) {
	cfg := m.cfg.load()
	session := r.URL.Query().Get("session")
	if session != "" && !sessionIDRe.MatchString(session) {
		badRequest(w, "invalid session id")
		return
	}
	if !cfg.Web || cfg.WebPort == 0 {
		writeJSON(w, http.StatusOK, map[string]interface{}{"success": false, "web_enabled": false, "error": errWebOff.Error()})
		return
	}
	ctx, cancel := context.WithTimeout(r.Context(), startTimeout)
	defer cancel()
	p, err := m.Ensure(ctx)
	if err != nil {
		fail(w, err)
		return
	}
	if m.stale(p) {
		// browser access was turned on while a reply runs: dsh restarts with it once the chat is idle (or now with
		// POST /restart, which stops the running reply)
		writeJSON(w, http.StatusOK, map[string]interface{}{"success": false, "web_enabled": true, "restart_required": true,
			"error": "DeepSeek Harness has to restart to turn on browser access; it does when no reply is running"})
		return
	}
	res, err := m.control(ctx, "webUrl", nil)
	if err != nil {
		fail(w, err)
		return
	}
	var link struct {
		URL    string `json:"url"`
		Origin string `json:"origin"`
	}
	if json.Unmarshal(res, &link) != nil || link.URL == "" {
		fail(w, errors.New("dsh gave no browser link"))
		return
	}
	writeJSON(w, http.StatusOK, map[string]interface{}{"success": true, "web_enabled": true, "url": webLink(link.URL, session),
		"origin": link.Origin, "port": cfg.WebPort})
}

// webLink adds the chat to open to dsh's login link (as a fragment: it never reaches a server and survives the login
// redirect; the chat-link plugin reads it in the browser).
func webLink(login, session string) string {
	if session == "" {
		return login
	}
	u, err := url.Parse(login)
	if err != nil {
		return login
	}
	u.Fragment = "antigem-session=" + session
	return u.String()
}

// pickWebPort finds a free loopback port for browser access (kept once chosen: the login cookie is bound to it).
func pickWebPort() int {
	for i := 0; i < 50; i++ {
		n, err := rand.Int(rand.Reader, big.NewInt(900))
		if err != nil {
			break
		}
		port := 38100 + int(n.Int64())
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
	return 38180
}
