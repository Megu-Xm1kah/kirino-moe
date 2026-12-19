// Package fx runs fx, the fx-ds ACP agent, for the app.
//
// The app talks to fx over one WebSocket: GET /api/fx/acp?provider=<id>,
// behind the bridge's token like every other route. Each connection starts one
// `fx-ds <provider> acp --ask` (plus the validated effort/fast/ultrafast flags)
// and relays it: every text frame is one raw ACP JSON-RPC object (JSON-RPC 2.0
// over stdio, one object per line), both ways. fx-ds picks the provider's base
// URL, model and key from ~/.fx and the app's config; the bridge reads only the
// provider ids and model names there (GET /api/fx/providers) and never logs or
// returns a key. The process and everything it started end when the connection
// does.
package fx

import (
	"bufio"
	"bytes"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net/http"
	"net/url"
	"os"
	"os/exec"
	"path/filepath"
	"regexp"
	"sort"
	"strconv"
	"strings"
	"sync"
	"time"

	"github.com/gorilla/websocket"

	"gemini-server/pkg/config"
	"gemini-server/pkg/procgroup"
)

const (
	// providerNano and providerSail are the legacy names every app version may
	// ask for. nano is fx-ds's own alias for providerNanoTarget; any other
	// provider fx's config names is allowed too (see Manager.allowedProvider).
	providerNano       = "nano"
	providerSail       = "sail"
	providerNanoTarget = "nanogpt-custom"

	// maxFrame is the biggest ACP line relayed, each way: ACP messages can
	// carry whole files and pictures.
	maxFrame = 32 << 20
	// writeWait bounds one write to the app: a client that stopped reading
	// must not hold fx's output forever.
	writeWait = 30 * time.Second
	// stdinWriteWait bounds one write to fx's stdin: a child that stopped
	// reading must not hold the connection forever. A write that times out may
	// leave half an object in the pipe, so the connection ends.
	stdinWriteWait = 30 * time.Second

	// maxSettingsBytes caps fx's settings file: it is a small config, and the
	// bridge must never read an unbounded file into memory.
	maxSettingsBytes = 4 << 20
)

// terminateGrace is how long the process group gets at each step of a stop:
// after its stdin closes, after SIGTERM, before SIGKILL.
const terminateGrace = 4 * time.Second

var errFrameTooLarge = errors.New("ACP line is too large")

// legacyEffortLevels are the values --effort accepts when no config on this
// machine declares any level for the provider (an old fx settings file and no
// OpenCode config). Once a provider's models declare their own levels (fx
// settings reasoning_efforts, or the OpenCode config fx-ds translates), those
// levels alone are accepted: the list is per model, never static. "auto" is
// the agent's own default, so it adds no flag.
var legacyEffortLevels = []string{"low", "medium", "high", "xhigh", "max"}

// effortTokenPattern is the shape of one reasoning level name (the query
// value and every configured level must match it to reach fx).
var effortTokenPattern = regexp.MustCompile(`^[A-Za-z][A-Za-z0-9_-]{0,31}$`)

// modelIDPattern is the shape of a model id in the optional model parameter:
// plugin ids carry slashes, dots and a :thinking suffix, never spaces or a
// leading dash. Membership in the provider's configured models is checked
// separately; anything else is ignored, never passed through unchecked.
var modelIDPattern = regexp.MustCompile(`^[A-Za-z0-9][A-Za-z0-9._:/-]{0,255}$`)

// effortRank orders the known level names for display; a level outside the
// table keeps its config position after them.
var effortRank = map[string]int{
	"none": 0, "minimal": 1, "low": 2, "medium": 3, "high": 4, "xhigh": 5, "max": 6,
}

// orderLevels returns the levels deduped (first wins), capped at fx's 16, in
// canonical rank order with config order breaking ties.
func orderLevels(levels []string) []string {
	seen := make(map[string]bool, len(levels))
	out := make([]string, 0, len(levels))
	for _, level := range levels {
		level = strings.TrimSpace(level)
		if level == "" || seen[level] || !effortTokenPattern.MatchString(level) {
			continue
		}
		seen[level] = true
		out = append(out, level)
	}
	// stable rank sort (insertion order kept inside one rank)
	rank := func(level string) int {
		if r, ok := effortRank[strings.ToLower(level)]; ok {
			return r
		}
		return 50
	}
	for i := 1; i < len(out); i++ {
		for j := i; j > 0 && rank(out[j-1]) > rank(out[j]); j-- {
			out[j-1], out[j] = out[j], out[j-1]
		}
	}
	if len(out) > 16 {
		out = out[:16]
	}
	return out
}

// providerIDPattern is the only shape a provider may have: it becomes one argv
// word of fx-ds, so a slash, a space or a leading dash can never get through.
var providerIDPattern = regexp.MustCompile(`^[a-zA-Z0-9][a-zA-Z0-9._-]{0,63}$`)

// launchFlags are the optional launch flags of one connection. effort holds
// the level in the casing the provider's config declares (resolved by
// resolveLaunchFlags); effortRaw is the query value before that resolution.
// model is the resolved model to launch ("" = fx's own default). A nil bool
// means the query did not give it: no flag.
type launchFlags struct {
	model     string
	effort    string
	effortRaw string
	fast      *bool
	ultrafast *bool
}

// parseLaunchFlags reads model/effort/fast/ultrafast from the query and checks
// shapes only (given once, safe tokens). Whether the effort level exists for
// the chosen model is decided against the provider's configured levels in
// resolveLaunchFlags, because the answer is per model, not static.
func parseLaunchFlags(q url.Values) (launchFlags, error) {
	var flags launchFlags
	if values, ok := q["model"]; ok {
		if len(values) != 1 {
			return flags, errors.New("model must be given once")
		}
		if values[0] != "" && !modelIDPattern.MatchString(values[0]) {
			return flags, errors.New("model is not a valid model id")
		}
		flags.model = values[0]
	}
	if values, ok := q["effort"]; ok {
		if len(values) != 1 {
			return flags, errors.New("effort must be given once")
		}
		level := values[0]
		switch {
		case level == "" || level == "auto":
			// the agent's default: no flag
		case effortTokenPattern.MatchString(level):
			flags.effortRaw = level
		default:
			return flags, errors.New("effort must be a level name such as \"low\" or \"auto\"")
		}
	}
	for _, name := range []string{"fast", "ultrafast"} {
		values, ok := q[name]
		if !ok {
			continue
		}
		if len(values) != 1 {
			return flags, fmt.Errorf("%s must be given once", name)
		}
		var value bool
		switch values[0] {
		case "true":
			value = true
		case "false":
			value = false
		default:
			return flags, fmt.Errorf(`%s must be "true" or "false"`, name)
		}
		if name == "fast" {
			flags.fast = &value
		} else {
			flags.ultrafast = &value
		}
	}
	return flags, nil
}

// providerInfoFor finds a provider entry by launch id: nano is the legacy
// alias of nanogpt-custom, so both names find that one entry.
func providerInfoFor(providers map[string]fxProviderInfo, id string) (fxProviderInfo, bool) {
	if info, ok := providers[id]; ok {
		return info, true
	}
	if id == providerNano {
		info, ok := providers[providerNanoTarget]
		return info, ok
	}
	return fxProviderInfo{}, false
}

// resolveLaunchFlags settles the model and effort of one connection against
// the provider's configured models and levels (fx settings merged with the
// OpenCode config). A model the provider does not name is ignored (a saved
// choice from the other machine must never fail the connection); the effort
// is then checked against the model that will actually run: the resolved
// model, else the provider's saved default, else any level the provider
// declares. Only a provider no config names falls back to the legacy list.
func resolveLaunchFlags(flags launchFlags, providers map[string]fxProviderInfo, provider string) (launchFlags, error) {
	info, known := providerInfoFor(providers, provider)
	model := ""
	if flags.model != "" {
		switch {
		case !known || len(info.Models) == 0:
			model = flags.model // no configured list to check against: the shape check is the gate
		default:
			for _, candidate := range info.Models {
				if candidate == flags.model {
					model = flags.model
					break
				}
			}
		}
	}
	flags.model = model
	if flags.effortRaw == "" {
		return flags, nil
	}
	// the levels the model that will run offers
	effective := model
	if effective == "" && known && len(info.Models) > 0 {
		effective = info.Models[0]
	}
	var levels []string
	configured := false
	if known {
		if lv, ok := info.ModelEfforts[effective]; ok && effective != "" {
			levels, configured = lv, true
		} else {
			seen := map[string]bool{}
			for _, modelID := range info.Models {
				for _, level := range info.ModelEfforts[modelID] {
					if !seen[level] {
						seen[level] = true
						levels = append(levels, level)
					}
				}
			}
			configured = len(levels) > 0
		}
	}
	if !configured {
		// no config declares levels for this provider (or none at all)
		if known && len(info.Models) > 0 {
			return flags, fmt.Errorf("effort %q is not offered by provider %s: its models declare no reasoning levels (use auto)", flags.effortRaw, provider)
		}
		for _, level := range legacyEffortLevels {
			if flags.effortRaw == level {
				flags.effort = level
				return flags, nil
			}
		}
		return flags, fmt.Errorf("effort must be one of \"auto\", %s", strings.Join(quotedLevels(legacyEffortLevels), ", "))
	}
	for _, level := range levels {
		if strings.EqualFold(level, flags.effortRaw) {
			flags.effort = level
			return flags, nil
		}
	}
	if len(levels) == 0 {
		return flags, fmt.Errorf("effort %q is not offered by model %s: it declares no reasoning levels (use auto)", flags.effortRaw, effective)
	}
	return flags, fmt.Errorf("effort %q is not offered by model %s: use one of \"auto\", %s", flags.effortRaw, effective, strings.Join(quotedLevels(levels), ", "))
}

func quotedLevels(levels []string) []string {
	out := make([]string, len(levels))
	for i, level := range levels {
		out[i] = strconv.Quote(level)
	}
	return out
}

var upgrader = websocket.Upgrader{
	ReadBufferSize:  64 << 10,
	WriteBufferSize: 64 << 10,
	CheckOrigin:     checkOrigin,
}

// checkOrigin lets in the app (OkHttp sends no Origin) and pages served by the
// bridge itself (same host), never a website or a WebView page from somewhere else.
func checkOrigin(r *http.Request) bool {
	origin := r.Header.Get("Origin")
	if origin == "" {
		return true
	}
	u, err := url.Parse(origin)
	return err == nil && u.Host != "" && strings.EqualFold(u.Host, r.Host)
}

// Manager serves /api/fx/. BinPath is the fx-ds executable; "" finds it from
// $FX_DS_BIN, ~/.local/bin or PATH.
type Manager struct {
	HomeDir      string
	WorkspaceDir string
	BinPath      string
	// TerminateGrace overrides terminateGrace (tests use a short one).
	TerminateGrace time.Duration

	mu       sync.Mutex
	sessions map[*session]struct{}
}

func NewManager(homeDir, workspaceDir string) *Manager {
	return &Manager{HomeDir: homeDir, WorkspaceDir: workspaceDir, sessions: map[*session]struct{}{}}
}

// fxProviderInfo is one provider as /api/fx/providers lists it. Nothing else
// from the settings file (a base URL, an auth env, a key, an effort request
// fragment) is ever included: ModelEfforts carries level names only, one
// entry per model (an empty list when the model offers no levels).
type fxProviderInfo struct {
	ID           string              `json:"id"`
	Label        string              `json:"label"`
	Models       []string            `json:"models"`
	ModelEfforts map[string][]string `json:"model_efforts,omitempty"`
}

// fxSettings is the part of ~/.fx/settings.json the bridge reads. Every other
// field (auth, headers, keys) is dropped by encoding/json.
type fxSettings struct {
	Providers map[string]struct {
		ModelMetadata map[string]struct {
			ReasoningEfforts json.RawMessage `json:"reasoning_efforts"`
		} `json:"model_metadata"`
	} `json:"providers"`
	Models map[string]string `json:"models"`
}

// orderedLevelNames reads the keys of one reasoning_efforts object in file
// order (the levels fx offers for a model, each mapped to a request fragment
// the bridge never forwards). Anything malformed reads as no levels.
func orderedLevelNames(raw json.RawMessage) []string {
	if len(raw) == 0 {
		return nil
	}
	dec := json.NewDecoder(bytes.NewReader(raw))
	tok, err := dec.Token()
	if err != nil {
		return nil
	}
	if delim, ok := tok.(json.Delim); !ok || delim != '{' {
		return nil
	}
	var names []string
	for dec.More() {
		keyTok, err := dec.Token()
		if err != nil {
			return nil
		}
		key, _ := keyTok.(string)
		var skip json.RawMessage
		if err := dec.Decode(&skip); err != nil {
			return nil
		}
		names = append(names, key)
	}
	return orderLevels(names)
}

// settingsPath is fx's own settings file: $FX_HOME/settings.json when set, else
// <home>/.fx/settings.json (the same file fx-ds reads).
func (m *Manager) settingsPath() string {
	dir := strings.TrimSpace(os.Getenv("FX_HOME"))
	if dir == "" {
		if m.HomeDir == "" {
			return ""
		}
		dir = filepath.Join(m.HomeDir, ".fx")
	}
	return filepath.Join(dir, "settings.json")
}

// readSettings reads fx's settings file, at most maxSettingsBytes of it. A
// missing, unreadable, oversized or malformed file is an empty config (a
// partially decoded one is discarded too): the legacy providers still work.
func (m *Manager) readSettings() fxSettings {
	none := fxSettings{}
	path := m.settingsPath()
	if path == "" {
		return none
	}
	f, err := os.Open(path)
	if err != nil {
		return none
	}
	defer func() { _ = f.Close() }()
	// one byte past the cap tells an oversized file apart from one exactly at it
	raw, err := io.ReadAll(io.LimitReader(f, maxSettingsBytes+1))
	if err != nil || len(raw) > maxSettingsBytes {
		return none
	}
	settings := fxSettings{}
	if err := json.Unmarshal(raw, &settings); err != nil {
		return none
	}
	return settings
}

// openCodeConfig is the part of ~/.config/opencode/opencode.jsonc the bridge
// reads as a gap filler. fx-ds translates this same file into fx's settings
// on every launch (providers, model ids, limits, reasoning levels), but only
// for the provider being launched: before a provider's first launch its fx
// entry is missing or stale, so the bridge unions this config underneath the
// fx settings. No key, base URL or header is ever read out of it here.
type openCodeConfig struct {
	Providers map[string]struct {
		// only presence matters: a filler provider without an endpoint can
		// never run, so it is not listed. The value itself never leaves here.
		Settings struct {
			BaseURL string `json:"baseURL"`
		} `json:"settings"`
		Models map[string]struct {
			ModelID      string `json:"modelID"`
			Capabilities struct {
				Reasoning struct {
					Supported bool     `json:"supported"`
					Effort    []string `json:"effort"`
				} `json:"reasoning"`
			} `json:"capabilities"`
			Variants []struct {
				Settings struct {
					ReasoningEffort string `json:"reasoningEffort"`
				} `json:"settings"`
			} `json:"variants"`
		} `json:"models"`
	} `json:"providers"`
}

// readOpenCodeConfig reads the OpenCode config under the same size cap as fx
// settings. A missing or malformed file is an empty config.
func (m *Manager) readOpenCodeConfig() openCodeConfig {
	none := openCodeConfig{}
	if m.HomeDir == "" {
		return none
	}
	f, err := os.Open(filepath.Join(m.HomeDir, ".config", "opencode", "opencode.jsonc"))
	if err != nil {
		return none
	}
	defer func() { _ = f.Close() }()
	raw, err := io.ReadAll(io.LimitReader(f, maxSettingsBytes+1))
	if err != nil || len(raw) > maxSettingsBytes {
		return none
	}
	cfg := openCodeConfig{}
	if err := json.Unmarshal(stripJSONC(raw), &cfg); err != nil {
		return none
	}
	return cfg
}

// stripJSONC removes // and /* */ comments and trailing commas outside
// strings, so plain encoding/json can read a .jsonc config.
func stripJSONC(raw []byte) []byte {
	out := make([]byte, 0, len(raw))
	pendingComma := false
	emit := func(b byte) {
		if pendingComma {
			out = append(out, ',')
			pendingComma = false
		}
		out = append(out, b)
	}
	inString := false
	for i := 0; i < len(raw); i++ {
		c := raw[i]
		if inString {
			emit(c)
			if c == '\\' && i+1 < len(raw) {
				i++
				emit(raw[i])
			} else if c == '"' {
				inString = false
			}
			continue
		}
		switch {
		case c == '"':
			emit(c)
			inString = true
		case c == ',':
			pendingComma = true
		case c == '}' || c == ']':
			pendingComma = false // a trailing comma before the closer is dropped
			out = append(out, c)
		case c == '/' && i+1 < len(raw) && raw[i+1] == '/':
			for i < len(raw) && raw[i] != '\n' {
				i++
			}
			i-- // the loop's i++ lands on (not past) the newline check below
			if i+1 < len(raw) && raw[i+1] == '\n' {
				// keep the newline as whitespace; handled next iteration
			}
		case c == '/' && i+1 < len(raw) && raw[i+1] == '*':
			i += 2
			for i+1 < len(raw) && !(raw[i] == '*' && raw[i+1] == '/') {
				i++
			}
			i++ // consume the closing slash together with the loop increment
		case c == ' ' || c == '\t' || c == '\r' || c == '\n':
			out = append(out, c)
		default:
			emit(c)
		}
	}
	return out
}

// configuredProviders maps every provider either config names to its models
// and per-model reasoning levels: fx's settings first (they are what fx
// runs), then the OpenCode config underneath for providers and models fx-ds
// has not translated yet. An id /api/fx/acp would refuse (it could never run)
// is left out.
func (m *Manager) configuredProviders() map[string]fxProviderInfo {
	settings := m.readSettings()
	providers := make(map[string]fxProviderInfo, len(settings.Providers))
	add := func(info *fxProviderInfo, seen map[string]bool, model string) {
		model = strings.TrimSpace(model)
		if model == "" || seen[model] {
			return
		}
		seen[model] = true
		info.Models = append(info.Models, model)
		if info.ModelEfforts == nil {
			info.ModelEfforts = map[string][]string{}
		}
		if _, ok := info.ModelEfforts[model]; !ok {
			info.ModelEfforts[model] = []string{}
		}
	}
	for id, p := range settings.Providers {
		if !providerIDPattern.MatchString(id) {
			continue
		}
		info := fxProviderInfo{ID: id, Label: id, Models: []string{}, ModelEfforts: map[string][]string{}}
		seen := map[string]bool{}
		// the saved default first (what fx runs when no model is picked), then the rest
		add(&info, seen, settings.Models[id])
		names := make([]string, 0, len(p.ModelMetadata))
		for model := range p.ModelMetadata {
			names = append(names, model)
		}
		sort.Strings(names)
		for _, model := range names {
			add(&info, seen, model)
			info.ModelEfforts[model] = orderedLevelNames(p.ModelMetadata[model].ReasoningEfforts)
		}
		providers[id] = info
	}
	// the OpenCode config fills every gap fx-ds has not translated yet
	for id, ocp := range m.readOpenCodeConfig().Providers {
		if !providerIDPattern.MatchString(id) {
			continue
		}
		info, ok := providers[id]
		if !ok {
			info = fxProviderInfo{ID: id, Label: id, Models: []string{}, ModelEfforts: map[string][]string{}}
		}
		seen := make(map[string]bool, len(info.Models))
		for _, model := range info.Models {
			seen[model] = true
		}
		// resolved ids, sorted: a config read must not depend on map order
		type ocModel struct {
			id     string
			levels []string
		}
		var models []ocModel
		for key, model := range ocp.Models {
			modelID := strings.TrimSpace(model.ModelID)
			if modelID == "" {
				modelID = key
			}
			modelID = strings.TrimSpace(modelID)
			if modelID == "" {
				continue
			}
			var levels []string
			if model.Capabilities.Reasoning.Supported {
				levels = append(levels, model.Capabilities.Reasoning.Effort...)
			}
			for _, variant := range model.Variants {
				if variant.Settings.ReasoningEffort != "" {
					levels = append(levels, variant.Settings.ReasoningEffort)
				}
			}
			models = append(models, ocModel{id: modelID, levels: orderLevels(levels)})
		}
		sort.Slice(models, func(i, j int) bool { return models[i].id < models[j].id })
		if _, already := providers[id]; !already && (len(models) == 0 || strings.TrimSpace(ocp.Settings.BaseURL) == "") {
			continue // a filler-only provider fx could never run (no model or no endpoint)
		}
		for _, model := range models {
			add(&info, seen, model.id)
			merged := append(append([]string{}, info.ModelEfforts[model.id]...), model.levels...)
			info.ModelEfforts[model.id] = orderLevels(merged)
		}
		providers[id] = info
	}
	return providers
}

// providerList is /api/fx/providers: the configured providers plus the legacy
// nano and sail names every app version knows. nano carries its configured
// provider's models (nanogpt-custom) when there is one. Sorted, so two reads of
// the same config agree.
func (m *Manager) providerList() []fxProviderInfo {
	providers := m.configuredProviders()
	if _, ok := providers[providerNano]; !ok {
		models := []string{}
		var efforts map[string][]string
		if target, ok := providers[providerNanoTarget]; ok {
			models = append(models, target.Models...)
			efforts = target.ModelEfforts
		}
		providers[providerNano] = fxProviderInfo{ID: providerNano, Label: providerNano, Models: models, ModelEfforts: efforts}
	}
	if _, ok := providers[providerSail]; !ok {
		providers[providerSail] = fxProviderInfo{ID: providerSail, Label: providerSail, Models: []string{}}
	}
	ids := make([]string, 0, len(providers))
	for id := range providers {
		ids = append(ids, id)
	}
	sort.Strings(ids)
	list := make([]fxProviderInfo, 0, len(ids))
	for _, id := range ids {
		list = append(list, providers[id])
	}
	return list
}

// allowedProvider: the exact legacy names always, any other only when fx's
// config names it exactly (ids are case-sensitive, so a configured "Others"
// is never reached as "others") and its shape is safe for fx-ds's argv.
func (m *Manager) allowedProvider(id string) bool {
	return allowedProviderIn(m.configuredProviders(), id)
}

func allowedProviderIn(providers map[string]fxProviderInfo, id string) bool {
	if id == providerNano || id == providerSail {
		return true
	}
	if !providerIDPattern.MatchString(id) {
		return false
	}
	_, ok := providers[id]
	return ok
}

// ResolveBinary finds fx-ds: BinPath, $FX_DS_BIN, <home>/.local/bin, then PATH.
// An explicit BinPath or $FX_DS_BIN that does not exist resolves to "", never
// to some other fx-ds.
func (m *Manager) ResolveBinary() string {
	if m.BinPath != "" {
		return config.SafeLookPath(m.BinPath)
	}
	if env := strings.TrimSpace(os.Getenv("FX_DS_BIN")); env != "" {
		return config.SafeLookPath(env)
	}
	if m.HomeDir != "" {
		p := filepath.Join(m.HomeDir, ".local", "bin", "fx-ds")
		if fi, err := os.Stat(p); err == nil && !fi.IsDir() {
			return p
		}
	}
	return config.SafeLookPath("fx-ds")
}

// ServeHTTP routes /api/fx/.
//
//	GET /api/fx/acp?provider=<id>[&model=<id>][&effort=<level>][&fast=true|false][&ultrafast=true|false]
//	    WebSocket: one ACP process per connection. model and effort are
//	    optional launch choices, validated against the provider's configured
//	    models and per-model levels (an unknown model is ignored; an effort
//	    the running model does not offer is a 400 naming its levels).
//	GET /api/fx/providers
//	    The providers fx's config names, with their models and per-model
//	    reasoning levels (never a key, a fragment or a base URL)
func (m *Manager) ServeHTTP(w http.ResponseWriter, r *http.Request) {
	path := strings.TrimSuffix(strings.TrimPrefix(r.URL.Path, "/api/fx"), "/")
	switch path {
	case "/acp":
		m.serveACP(w, r)
	case "/providers":
		m.serveProviders(w, r)
	default:
		writeJSON(w, http.StatusNotFound, map[string]interface{}{"success": false, "error": "unknown fx endpoint"})
	}
}

// serveProviders lists fx's providers for the app's pickers. Only ids, labels,
// model names and reasoning level names leave the bridge: keys, base URLs,
// headers and effort request fragments stay on disk.
//
//	GET /api/fx/providers
func (m *Manager) serveProviders(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodGet {
		w.Header().Set("Allow", http.MethodGet)
		writeJSON(w, http.StatusMethodNotAllowed, map[string]interface{}{"success": false, "error": "GET only"})
		return
	}
	writeJSON(w, http.StatusOK, map[string]interface{}{"success": true, "providers": m.providerList()})
}

// StopAll ends every running connection and its process. The bridge calls it
// when it shuts down: the processes run in their own process groups, so they
// would outlive the bridge otherwise.
func (m *Manager) StopAll() {
	m.mu.Lock()
	list := make([]*session, 0, len(m.sessions))
	for s := range m.sessions {
		list = append(list, s)
	}
	m.mu.Unlock()
	var wg sync.WaitGroup
	for _, s := range list {
		wg.Add(1)
		go func(s *session) {
			defer wg.Done()
			s.shutdown()
		}(s)
	}
	wg.Wait()
}

func (m *Manager) add(s *session) {
	m.mu.Lock()
	m.sessions[s] = struct{}{}
	m.mu.Unlock()
}

func (m *Manager) remove(s *session) {
	m.mu.Lock()
	delete(m.sessions, s)
	m.mu.Unlock()
}

func (m *Manager) serveACP(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodGet {
		w.Header().Set("Allow", http.MethodGet)
		writeJSON(w, http.StatusMethodNotAllowed, map[string]interface{}{"success": false, "error": "GET only"})
		return
	}
	// Strict: a safe id that is the legacy names or one fx's config names now,
	// never an arbitrary string passed to fx-ds. One config read serves the
	// provider check, the model resolution and the effort validation.
	configured := m.configuredProviders()
	providers := r.URL.Query()["provider"]
	if len(providers) != 1 || !allowedProviderIn(configured, providers[0]) {
		writeJSON(w, http.StatusBadRequest, map[string]interface{}{
			"success": false, "error": `provider must be "nano", "sail" or a provider in fx's config`,
		})
		return
	}
	provider := providers[0]

	// Optional launch flags: strict shapes, then model/effort resolution
	// against this provider's configured models and levels, never a pass-through.
	flags, err := parseLaunchFlags(r.URL.Query())
	if err == nil {
		flags, err = resolveLaunchFlags(flags, configured, provider)
	}
	if err != nil {
		writeJSON(w, http.StatusBadRequest, map[string]interface{}{"success": false, "error": err.Error()})
		return
	}

	cmd, err := m.command(provider, flags)
	if err != nil {
		writeJSON(w, http.StatusServiceUnavailable, map[string]interface{}{"success": false, "error": err.Error()})
		return
	}

	conn, err := upgrader.Upgrade(w, r, nil)
	if err != nil {
		return
	}
	defer func() { _ = conn.Close() }()
	// The HTTP server's read/write timeouts survive the hijack; a chat socket lives much longer.
	_ = conn.UnderlyingConn().SetDeadline(time.Time{})
	conn.SetReadLimit(maxFrame)

	s := &session{conn: conn, cmd: cmd, done: make(chan struct{}), grace: m.TerminateGrace}
	if s.grace <= 0 {
		s.grace = terminateGrace
	}
	if err := s.start(); err != nil {
		closeWith(conn, websocket.CloseInternalServerErr, "fx could not start")
		return
	}
	m.add(s)
	defer m.remove(s)
	defer s.shutdown()

	s.relay()
}

// command builds `fx-ds <provider> acp --ask` plus the validated launch flags.
// Direct argv, never a shell.
func (m *Manager) command(provider string, flags launchFlags) (*exec.Cmd, error) {
	bin := m.ResolveBinary()
	if bin == "" {
		return nil, errors.New("fx-ds not found (put it in ~/.local/bin, set FX_DS_BIN, or install it)")
	}
	args := []string{provider, "acp", "--ask"}
	if flags.model != "" {
		args = append(args, "--model", flags.model)
	}
	if flags.effort != "" {
		args = append(args, "--effort", flags.effort)
	}
	if flags.fast != nil {
		if *flags.fast {
			args = append(args, "--fast")
		} else {
			args = append(args, "--no-fast")
		}
	}
	if flags.ultrafast != nil {
		if *flags.ultrafast {
			args = append(args, "--ultrafast")
		} else {
			args = append(args, "--no-ultrafast")
		}
	}
	cmd := exec.Command(bin, args...)
	if interp := scriptInterpreter(bin); interp != "" {
		// The script's #! names an interpreter this machine does not have:
		// run it with the same program from PATH.
		cmd = exec.Command(interp, append([]string{bin}, args...)...)
	}
	dir := m.WorkspaceDir
	if fi, err := os.Stat(dir); dir == "" || err != nil || !fi.IsDir() {
		dir = m.HomeDir
	}
	if dir != "" {
		cmd.Dir = dir
	}
	cmd.Env = m.env()
	// Its own process group: fx-ds starts fx as a child, so a stop must reach both.
	procgroup.Setup(cmd)
	return cmd, nil
}

// scriptInterpreter returns the program to run a script with when its #!
// interpreter is missing here (Android has no /usr/bin/env), else "".
func scriptInterpreter(bin string) string {
	f, err := os.Open(bin)
	if err != nil {
		return ""
	}
	defer func() { _ = f.Close() }()
	head := make([]byte, 256)
	n, _ := f.Read(head)
	line := string(head[:n])
	if !strings.HasPrefix(line, "#!") {
		return ""
	}
	if i := strings.IndexByte(line, '\n'); i >= 0 {
		line = line[:i]
	}
	fields := strings.Fields(strings.TrimPrefix(line, "#!"))
	if len(fields) == 0 {
		return ""
	}
	if fi, err := os.Stat(fields[0]); err == nil && !fi.IsDir() {
		return "" // the shebang works
	}
	// #!/usr/bin/env python3 -> python3; #!/usr/bin/python3 -> python3
	if filepath.Base(fields[0]) == "env" {
		if len(fields) < 2 {
			return ""
		}
		return config.SafeLookPath(fields[1])
	}
	return config.SafeLookPath(filepath.Base(fields[0]))
}

// env is the bridge's environment plus a TMPDIR when it has none: fx-ds makes
// its Android shell shim in $TMPDIR and fails without it.
func (m *Manager) env() []string {
	env := os.Environ()
	if os.Getenv("TMPDIR") != "" {
		return env
	}
	dir := ""
	if prefix := os.Getenv("PREFIX"); prefix != "" {
		if p := filepath.Join(prefix, "tmp"); isDir(p) {
			dir = p
		}
	}
	if dir == "" {
		if p := os.TempDir(); isDir(p) {
			dir = p
		}
	}
	if dir == "" {
		return env
	}
	return append(env, "TMPDIR="+dir)
}

func isDir(path string) bool {
	fi, err := os.Stat(path)
	return err == nil && fi.IsDir()
}

// session is one WebSocket connection and its fx process.
type session struct {
	conn *websocket.Conn
	cmd  *exec.Cmd

	stdin  io.WriteCloser
	stdout *os.File
	stderr *os.File

	done     chan struct{}
	once     sync.Once
	waitDone chan struct{}
	grace    time.Duration
}

// start runs the command with pipes of our own (not cmd.StdoutPipe): cmd.Wait
// must not close the read ends under the relay.
func (s *session) start() error {
	inR, inW, err := os.Pipe()
	if err != nil {
		return err
	}
	outR, outW, err := os.Pipe()
	if err != nil {
		_ = inR.Close()
		_ = inW.Close()
		return err
	}
	errR, errW, err := os.Pipe()
	if err != nil {
		_ = inR.Close()
		_ = inW.Close()
		_ = outR.Close()
		_ = outW.Close()
		return err
	}
	s.cmd.Stdin, s.cmd.Stdout, s.cmd.Stderr = inR, outW, errW
	if err := s.cmd.Start(); err != nil {
		for _, f := range []*os.File{inR, inW, outR, outW, errR, errW} {
			_ = f.Close()
		}
		return err
	}
	// The child owns these ends now.
	_ = inR.Close()
	_ = outW.Close()
	_ = errW.Close()
	s.stdin, s.stdout, s.stderr = inW, outR, errR
	s.waitDone = make(chan struct{})
	go func() {
		_ = s.cmd.Wait()
		close(s.waitDone)
	}()
	return nil
}

// shutdown ends the connection and the process group, bounded at each step.
// It is safe to call more than once and from StopAll.
func (s *session) shutdown() {
	s.once.Do(func() {
		close(s.done)
		_ = s.stdin.Close()
		pid := 0
		if s.cmd.Process != nil {
			pid = s.cmd.Process.Pid
		}
		wait := func(d time.Duration) bool {
			select {
			case <-s.waitDone:
				return true
			case <-time.After(d):
				return false
			}
		}
		// fx-ds is a launcher: it waits on fx, so the wait above can be on the
		// launcher while fx still runs. The group ends everything.
		if !wait(s.grace) && pid > 0 {
			procgroup.Terminate(pid, false)
			if !wait(s.grace) {
				procgroup.Terminate(pid, true)
				<-s.waitDone
			}
		}
		if pid > 0 {
			// Whatever the launcher or fx left behind (shells, MCP servers).
			procgroup.Terminate(pid, true)
		}
		_ = s.stdout.Close()
		_ = s.stderr.Close()
		_ = s.conn.Close()
	})
}

// relay pumps the socket and the process until either side ends.
func (s *session) relay() {
	frames := make(chan []byte, 64)
	outputDone := make(chan struct{})
	go s.readOutput(frames, outputDone)
	go s.drainStderr()
	go s.writeOutput(frames)

	// fx ended: flush what its stdout still holds, then end the socket so the
	// reader below returns too.
	go func() {
		<-s.waitDone
		select {
		case <-outputDone:
		case <-time.After(time.Second):
			_ = s.conn.Close()
		}
	}()

	s.readInput()
}

// readOutput turns fx's stdout into frames: one JSON-RPC object per line.
// Anything else on stdout (a launcher's banner, a stray log line) is dropped,
// so the app only ever sees ACP.
func (s *session) readOutput(frames chan<- []byte, done chan<- struct{}) {
	defer close(done)
	defer close(frames)
	rd := bufio.NewReaderSize(s.stdout, 64<<10)
	for {
		line, err := readLine(rd, maxFrame)
		if obj := bytes.TrimSpace(line); len(obj) > 0 && isJSONObject(obj) {
			select {
			case frames <- append([]byte(nil), obj...):
			case <-s.done:
				return
			}
		}
		if err != nil {
			return
		}
	}
}

// drainStderr empties fx's stderr and drops it: it can quote provider keys and
// request details, and must reach neither the bridge log nor the app.
func (s *session) drainStderr() {
	_, _ = io.Copy(io.Discard, s.stderr)
}

// writeOutput is the only writer of the socket (gorilla allows one).
func (s *session) writeOutput(frames <-chan []byte) {
	for frame := range frames {
		_ = s.conn.SetWriteDeadline(time.Now().Add(writeWait))
		if err := s.conn.WriteMessage(websocket.TextMessage, frame); err != nil {
			_ = s.conn.Close()
			return
		}
	}
	closeWith(s.conn, websocket.CloseGoingAway, "fx acp ended")
	_ = s.conn.Close()
}

// readInput passes the app's frames to fx's stdin: text frames only, each one
// JSON-RPC object.
func (s *session) readInput() {
	for {
		kind, msg, err := s.conn.ReadMessage()
		if err != nil {
			return
		}
		if kind != websocket.TextMessage {
			closeWith(s.conn, websocket.CloseUnsupportedData, "ACP messages are text frames")
			return
		}
		obj := bytes.TrimSpace(msg)
		if !isJSONObject(obj) {
			closeWith(s.conn, websocket.ClosePolicyViolation, "one JSON-RPC object per frame")
			return
		}
		if f, ok := s.stdin.(*os.File); ok {
			_ = f.SetWriteDeadline(time.Now().Add(stdinWriteWait))
		}
		if _, err := s.stdin.Write(append(obj, '\n')); err != nil {
			return
		}
	}
}

// readLine reads one newline-terminated line, at most max bytes, without the
// newline. A longer line is errFrameTooLarge; the rest of the data comes with
// its error at end of file.
func readLine(rd *bufio.Reader, max int) ([]byte, error) {
	var line []byte
	for {
		chunk, err := rd.ReadSlice('\n')
		if len(line)+len(chunk) > max {
			return nil, errFrameTooLarge
		}
		line = append(line, chunk...)
		if err == bufio.ErrBufferFull {
			continue
		}
		return bytes.TrimSuffix(line, []byte("\n")), err
	}
}

// isJSONObject: exactly one JSON object, the shape of every ACP message.
func isJSONObject(b []byte) bool {
	return len(b) > 0 && b[0] == '{' && json.Valid(b)
}

func closeWith(conn *websocket.Conn, code int, reason string) {
	_ = conn.WriteControl(websocket.CloseMessage, websocket.FormatCloseMessage(code, reason), time.Now().Add(time.Second))
}

func writeJSON(w http.ResponseWriter, code int, v interface{}) {
	w.Header().Set("Content-Type", "application/json")
	w.WriteHeader(code)
	_ = json.NewEncoder(w).Encode(v)
}
