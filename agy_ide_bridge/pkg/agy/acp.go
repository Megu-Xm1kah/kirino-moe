package agy

// The ACP side of the manager: agy's sessions, the transcript the bridge keeps
// from session/update notifications, pending permission requests, and the
// operations both the cloud adapter and /api/agy use (list, new, prompt,
// status, messages, model, cancel, permission reply).

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"os"
	"path/filepath"
	"regexp"
	"sort"
	"strings"
	"sync"
	"time"

	"gemini-server/pkg/cloudmcp"
	"gemini-server/pkg/procgroup"
)

// agentName is this harness's name in cloudmcp tool arguments.
const agentName = "agy"

// replayQuiet bounds how long a session/load waits for the last replayed
// notification after its response (usage_update normally marks the end).
const replayQuiet = 2 * time.Second

// modelInfo is one entry of a session's available models.
type modelInfo struct {
	ModelID string `json:"modelId"`
	Name    string `json:"name"`
}

// configOption is one session config option (model, thought_level, mode).
type configOption struct {
	ID           string              `json:"id"`
	Name         string              `json:"name"`
	Category     string              `json:"category"`
	Type         string              `json:"type"`
	CurrentValue string              `json:"currentValue"`
	Options      []configOptionValue `json:"options"`
}

type configOptionValue struct {
	Value string `json:"value"`
	Name  string `json:"name"`
}

type modesResult struct {
	CurrentModeID  string     `json:"currentModeId"`
	AvailableModes []modeInfo `json:"availableModes"`
}

type modeInfo struct {
	ID   string `json:"id"`
	Name string `json:"name"`
}

type modelsResult struct {
	CurrentModelID  string      `json:"currentModelId"`
	AvailableModels []modelInfo `json:"availableModels"`
}

// sessionResult is what session/new, session/resume and session/load answer.
type sessionResult struct {
	SessionID     string         `json:"sessionId"`
	Modes         modesResult    `json:"modes"`
	Models        modelsResult   `json:"models"`
	ConfigOptions []configOption `json:"configOptions"`
}

// PermissionOption is one answer a permission request offers.
type PermissionOption struct {
	OptionID string `json:"optionId"`
	Name     string `json:"name"`
	Kind     string `json:"kind"`
}

// Permission is one pending session/request_permission.
type Permission struct {
	Request   json.RawMessage    `json:"request,omitempty"`
	Key       string             `json:"key"`
	SessionID string             `json:"session_id"`
	Tool      string             `json:"tool,omitempty"`
	Title     string             `json:"title,omitempty"`
	Options   []PermissionOption `json:"options"`

	Gen       int64
	rawID     json.RawMessage
	answering bool // guarded by session.mu
}

// session is one agy chat as the bridge knows it.
type session struct {
	replayGate  chan struct{}
	replay      *session // private transcript until session/load succeeds
	retryReplay bool
	closeReplay bool // cancelled load may still be emitting updates
	events      []event
	eventBytes  int
	seq         int64
	changed     chan struct{}
	truncated   bool
	turnDone    chan struct{}
	tracking    turnTracking
	mu          sync.Mutex

	info         cloudmcp.Session
	gen          int64 // process generation that loaded it
	modelMu      sync.Mutex
	modeMu       sync.Mutex
	choices      modelChoices
	modes        []modeInfo
	mode         string
	modeNotified bool // a current_mode_update arrived for this session/replay
	busy         bool
	lastErr      string
	stopReason   string
	perms        map[string]*Permission
	permOrder    []string

	messages       []cloudmcp.Message
	closedMessages int    // nonblank text rows before the last message
	openRole       string // consecutive chunks of this role join the last message
	loaded         bool   // its transcript is known (live turn or load replay)
	loading        bool
	loadDone       chan struct{}
	// mcpFP is the mcpServers() fingerprint this session was loaded with;
	// a mismatch means the process still holds stale MCP servers.
	mcpFP string
	// forkedUnreplayed marks a fork whose server-side history has not been
	// replayed here yet (fork may not stream it live).
	forkedUnreplayed bool

	contextUsed  int64
	contextLimit int64
}

// processGone forgets a dead process's turn and permission state.
func (s *session) processGone(gen int64) {
	s.mu.Lock()
	defer s.mu.Unlock()
	if s.gen != gen {
		return
	}
	s.gen = 0
	s.info.Model, s.info.Effort = "", ""
	s.choices = modelChoices{}
	s.modeNotified = false
	s.contextUsed, s.contextLimit = 0, 0
	if s.busy {
		s.lastErr = "agy exited"
		s.tracking.active = 0
		s.emitLocked("exit", s.lastErr)
	}
	s.busy = false
	s.openRole = ""
	s.perms = map[string]*Permission{}
	s.permOrder = nil
	s.loading = false
	if s.loadDone != nil {
		close(s.loadDone)
		s.loadDone = nil
	}
}

// isBusy reports whether the session is running a turn.
func (s *session) isBusy() bool {
	s.mu.Lock()
	defer s.mu.Unlock()
	return s.busy
}

func (s *session) addPermission(p *Permission) {
	s.mu.Lock()
	defer s.mu.Unlock()
	if s.perms == nil {
		s.perms = map[string]*Permission{}
	}
	if _, ok := s.perms[p.Key]; !ok {
		s.permOrder = append(s.permOrder, p.Key)
	}
	s.perms[p.Key] = p
	s.emitLocked("permission", p)
}

// appendChunk adds a message chunk, joining consecutive chunks of one role.
func (s *session) appendChunk(role, text string) {
	if text == "" {
		return
	}
	s.mu.Lock()
	defer s.mu.Unlock()
	s.appendChunkLocked(role, text)
}

func (s *session) appendChunkLocked(role, text string) {
	if text == "" {
		return
	}
	if s.openRole == role && len(s.messages) > 0 {
		s.messages[len(s.messages)-1].Text += text
		return
	}
	if n := len(s.messages); n > 0 && strings.TrimSpace(s.messages[n-1].Text) != "" {
		s.closedMessages++
	}
	s.messages = append(s.messages, cloudmcp.Message{Role: role, Text: text, Time: time.Now().UnixMilli()})
	s.openRole = role
	// A live chunk proves a replay (or a prompt, which only appends after
	// ensureHistory ran) reached this transcript.
	s.forkedUnreplayed = false
}

// applyOptionsLocked reads the model and thinking level out of a session answer.
func (s *session) applyOptionsLocked(res sessionResult) {
	s.choices.models, _ = modelsFromSessionResult(res)
	if res.Models.CurrentModelID != "" {
		s.setModelLocked(res.Models.CurrentModelID)
	}
	s.applyConfigLocked(res.ConfigOptions)
	s.applyModesLocked(res)
}

func (s *session) applyModesLocked(res sessionResult) {
	if len(res.Modes.AvailableModes) > 0 {
		seen := map[string]bool{}
		modes := make([]modeInfo, 0, len(res.Modes.AvailableModes))
		for _, md := range res.Modes.AvailableModes {
			id := strings.TrimSpace(md.ID)
			if id == "" || seen[id] {
				continue
			}
			seen[id] = true
			name := strings.TrimSpace(md.Name)
			if name == "" {
				name = id
			}
			modes = append(modes, modeInfo{ID: id, Name: name})
		}
		if len(modes) > 0 {
			s.modes = modes
		}
	}
	if current := strings.TrimSpace(res.Modes.CurrentModeID); current != "" {
		s.mode = current
	}
}

func (s *session) setModelLocked(id string) {
	if id != s.info.Model {
		s.info.Model, s.info.Effort = id, ""
	}
}

func (s *session) applyConfigLocked(options []configOption) {
	for _, o := range options {
		if o.ID == "model" {
			if len(o.Options) > 0 {
				s.choices.config = o.Options
			}
			if o.CurrentValue != "" {
				s.setModelLocked(o.CurrentValue)
			}
		}
	}
	for _, o := range options {
		if o.ID == "thought_level" {
			if len(o.Options) > 0 {
				s.choices.levels = o.Options
			}
			s.info.Effort = o.CurrentValue
		}
	}
}

// --- manager helpers ---------------------------------------------------------------------------

// sessionFor returns the session with id, creating a stub the first time it is
// seen (a notification can arrive before the call that names it).
func (m *Manager) sessionFor(id string) *session {
	m.sessionsMu.Lock()
	defer m.sessionsMu.Unlock()
	s := m.sessions[id]
	if s == nil {
		s = &session{
			info:  cloudmcp.Session{ID: id, Agent: agentName},
			perms: map[string]*Permission{},
		}
		m.sessions[id] = s
	}
	return s
}

// session returns the session with id, or nil when nothing was seen of it.
func (m *Manager) session(id string) *session {
	m.sessionsMu.Lock()
	defer m.sessionsMu.Unlock()
	return m.sessions[id]
}

func (m *Manager) sessionList() []*session {
	m.sessionsMu.Lock()
	defer m.sessionsMu.Unlock()
	out := make([]*session, 0, len(m.sessions))
	for _, s := range m.sessions {
		out = append(out, s)
	}
	return out
}

func (m *Manager) procForGen(gen int64) *process {
	m.mu.Lock()
	defer m.mu.Unlock()
	if m.proc != nil && m.proc.gen == gen && m.proc.alive() {
		return m.proc
	}
	return nil
}

const modelsCacheTTL = 24 * time.Hour

// modelsNow is the clock used by model catalog cache expiry; a variable so
// tests can advance time deterministically.
var modelsNow = time.Now

// beforeModelsCacheWrite runs under modelsCacheMu before a disk write; a
// variable so tests can pause a writer against clearModelsCache.
var beforeModelsCacheWrite func()

type modelsCacheFile struct {
	Models  []modelInfo `json:"models"`
	Current string      `json:"current"`
	SavedAt int64       `json:"savedAt"` // unix milliseconds
}

func (m *Manager) modelsCachePath() string {
	return filepath.Join(m.storeDir(), "models.json")
}

func (m *Manager) modelsCacheFreshLocked(now int64) bool {
	if len(m.models) == 0 || m.modelsAt <= 0 {
		return false
	}
	age := now - m.modelsAt
	return age >= 0 && age <= modelsCacheTTL.Milliseconds()
}

func (m *Manager) readModelsCache() ([]modelInfo, string, bool) {
	m.modelsCacheMu.Lock()
	defer m.modelsCacheMu.Unlock()
	models, current, _, ok := m.readModelsCacheLocked()
	return models, current, ok
}

func (m *Manager) readModelsCacheLocked() ([]modelInfo, string, int64, bool) {
	if m.HomeDir == "" {
		return nil, "", 0, false
	}
	data, err := os.ReadFile(m.modelsCachePath())
	if err != nil {
		return nil, "", 0, false
	}
	var cached modelsCacheFile
	if json.Unmarshal(data, &cached) != nil || len(cached.Models) == 0 || cached.SavedAt <= 0 {
		return nil, "", 0, false
	}
	age := modelsNow().Sub(time.UnixMilli(cached.SavedAt))
	if age < 0 || age > modelsCacheTTL {
		return nil, "", 0, false
	}
	seen := map[string]bool{}
	models := make([]modelInfo, 0, len(cached.Models))
	for _, md := range cached.Models {
		id := strings.TrimSpace(md.ModelID)
		if id == "" || seen[id] {
			continue
		}
		seen[id] = true
		name := strings.TrimSpace(md.Name)
		if name == "" {
			name = id
		}
		models = append(models, modelInfo{ModelID: id, Name: name})
	}
	if len(models) == 0 {
		return nil, "", 0, false
	}
	return models, strings.TrimSpace(cached.Current), cached.SavedAt, true
}

func (m *Manager) writeModelsCacheLocked(models []modelInfo, current string, savedAt int64) error {
	if m.HomeDir == "" || len(models) == 0 {
		return nil
	}
	if savedAt <= 0 {
		savedAt = modelsNow().UnixMilli()
	}
	path := m.modelsCachePath()
	dir := filepath.Dir(path)
	if err := os.MkdirAll(dir, 0700); err != nil {
		return err
	}
	data, err := json.Marshal(modelsCacheFile{
		Models: models, Current: current, SavedAt: savedAt,
	})
	if err != nil {
		return err
	}
	f, err := os.CreateTemp(dir, "models-*.tmp")
	if err != nil {
		return err
	}
	name := f.Name()
	defer os.Remove(name)
	if err := f.Chmod(0600); err != nil {
		f.Close()
		return err
	}
	if _, err := f.Write(data); err != nil {
		f.Close()
		return err
	}
	if err := f.Close(); err != nil {
		return err
	}
	return os.Rename(name, path)
}

func (m *Manager) clearModelsCache() {
	m.modelsCacheMu.Lock()
	defer m.modelsCacheMu.Unlock()
	m.clearModelsCacheLocked()
}

func (m *Manager) clearModelsCacheLocked() {
	m.mu.Lock()
	m.models = nil
	m.currentModel = ""
	m.modelsAt = 0
	m.mu.Unlock()
	if m.HomeDir != "" {
		_ = os.Remove(m.modelsCachePath())
	}
}

// cachedModels returns a fresh in-memory catalog, else loads the disk cache.
func (m *Manager) cachedModels() ([]modelInfo, string) {
	m.modelsCacheMu.Lock()
	defer m.modelsCacheMu.Unlock()
	now := modelsNow().UnixMilli()
	m.mu.Lock()
	if m.modelsCacheFreshLocked(now) {
		models := append([]modelInfo(nil), m.models...)
		current := m.currentModel
		m.mu.Unlock()
		return models, current
	}
	m.models = nil
	m.currentModel = ""
	m.modelsAt = 0
	m.mu.Unlock()
	models, current, savedAt, ok := m.readModelsCacheLocked()
	if !ok {
		return nil, ""
	}
	m.mu.Lock()
	if !m.modelsCacheFreshLocked(modelsNow().UnixMilli()) {
		m.models = append([]modelInfo(nil), models...)
		m.currentModel = current
		m.modelsAt = savedAt
	}
	models = append([]modelInfo(nil), m.models...)
	current = m.currentModel
	m.mu.Unlock()
	return models, current
}

// rememberModels keeps the model catalog a session answered, for /api/agy/models.
func (m *Manager) rememberModels(models []modelInfo, current string) {
	if len(models) == 0 && current == "" {
		return
	}
	m.modelsCacheMu.Lock()
	defer m.modelsCacheMu.Unlock()
	now := modelsNow().UnixMilli()
	m.mu.Lock()
	if len(models) > 0 {
		m.models = append([]modelInfo(nil), models...)
		m.modelsAt = now
	} else if !m.modelsCacheFreshLocked(now) {
		// A current-model update must not revive an expired catalog.
		m.models = nil
		m.modelsAt = 0
	}
	if current != "" {
		m.currentModel = current
	}
	cachedModels := append([]modelInfo(nil), m.models...)
	cachedCurrent := m.currentModel
	savedAt := m.modelsAt
	m.mu.Unlock()
	if len(cachedModels) > 0 {
		if beforeModelsCacheWrite != nil {
			beforeModelsCacheWrite()
		}
		_ = m.writeModelsCacheLocked(cachedModels, cachedCurrent, savedAt)
	}
}

// AvailableModels is the last model catalog agy answered.
func (m *Manager) AvailableModels() ([]modelInfo, string) {
	m.modelsCacheMu.Lock()
	defer m.modelsCacheMu.Unlock()
	now := modelsNow().UnixMilli()
	m.mu.Lock()
	defer m.mu.Unlock()
	if !m.modelsCacheFreshLocked(now) {
		m.models = nil
		m.currentModel = ""
		m.modelsAt = 0
		return nil, ""
	}
	return append([]modelInfo(nil), m.models...), m.currentModel
}

// SessionModes returns the modes a session advertised and its current mode.
func (m *Manager) SessionModes(id string) ([]modeInfo, string) {
	s := m.session(id)
	if s == nil {
		return []modeInfo{}, ""
	}
	s.mu.Lock()
	defer s.mu.Unlock()
	return append([]modeInfo{}, s.modes...), s.mode
}

// modelsFromSessionResult reads a session answer's model catalog: the models
// field, else the model config option (ACP builds have used both).
func modelsFromSessionResult(res sessionResult) ([]modelInfo, string) {
	list := res.Models.AvailableModels
	current := res.Models.CurrentModelID
	if len(list) == 0 {
		for _, o := range res.ConfigOptions {
			if o.ID != "model" && o.Category != "model" {
				continue
			}
			if current == "" {
				current = o.CurrentValue
			}
			for _, v := range o.Options {
				list = append(list, modelInfo{ModelID: v.Value, Name: v.Name})
			}
			break
		}
	}
	seen := map[string]bool{}
	out := make([]modelInfo, 0, len(list))
	for _, md := range list {
		id := strings.TrimSpace(md.ModelID)
		if id == "" || seen[id] {
			continue
		}
		seen[id] = true
		name := strings.TrimSpace(md.Name)
		if name == "" {
			name = id
		}
		out = append(out, modelInfo{ModelID: id, Name: name})
	}
	return out, current
}

// Models returns agy's model catalog and current model. A cached catalog
// (memory or disk, at most a day old) answers immediately without starting
// AGY. Otherwise ACP supplies it from a real session load/resume/new, with the
// agy CLI as fallback; when that fails too, the error says why.
func (m *Manager) Models(ctx context.Context) ([]modelInfo, string, error) {
	if !m.accountGate.TryRLock() {
		return nil, "", errors.New("agy: account change in progress")
	}
	defer m.accountGate.RUnlock()
	m.modelsMu.Lock()
	defer m.modelsMu.Unlock()

	if cached, current := m.cachedModels(); len(cached) > 0 {
		return cached, current, nil
	}
	models, current, acpErr := m.modelsFromACP(ctx)
	if acpErr != nil && strings.Contains(acpErr.Error(), "account change in progress") {
		return nil, "", acpErr
	}
	if len(models) > 0 {
		m.rememberModels(models, current)
		return models, current, nil
	}
	cliModels, cliErr := m.modelsFromCLI(ctx)
	if len(cliModels) > 0 {
		m.rememberModels(cliModels, "")
		return cliModels, "", nil
	}
	// A catalog an earlier session answered is still better than nothing.
	if cached, cachedCurrent := m.AvailableModels(); len(cached) > 0 {
		return cached, cachedCurrent, nil
	}
	if acpErr == nil {
		acpErr = errors.New("no session listed any models")
	}
	if cliErr != nil {
		acpErr = fmt.Errorf("%v; %w", acpErr, cliErr)
	}
	return nil, "", fmt.Errorf("agy: no models available: %w", acpErr)
}

// modelsFromACP reads the catalog from a session: one already loaded here,
// else the newest saved one (including history), else a new one.
func (m *Manager) modelsFromACP(ctx context.Context) ([]modelInfo, string, error) {
	p, err := m.Ensure(ctx)
	if err != nil {
		return nil, "", err
	}
	if cached, current := m.AvailableModels(); len(cached) > 0 && m.anyIdleLoaded(p) {
		return cached, current, nil
	}
	if list, err := m.List(ctx); err == nil {
		for _, item := range list {
			if p.isLoaded(item.ID) {
				continue // loaded with no catalog: resuming it again would not add one
			}
			if s := m.session(item.ID); s != nil && s.isBusy() {
				continue
			}
			if models, current, err := m.resumeModels(ctx, p, item.ID); err == nil && len(models) > 0 {
				return models, current, nil
			}
		}
	}
	return m.newProbeSession(ctx, p)
}

// anyIdleLoaded reports whether a session of p is loaded and not running.
func (m *Manager) anyIdleLoaded(p *process) bool {
	for _, id := range p.loadedIDs() {
		if s := m.session(id); s != nil && !s.isBusy() {
			return true
		}
	}
	return false
}

// resumeModels attaches to a saved session and reads the catalog it answers.
func (m *Manager) resumeModels(ctx context.Context, p *process, id string) ([]modelInfo, string, error) {
	if _, err := m.ensureActive(ctx, p, id); err != nil {
		return nil, "", err
	}
	models, current := m.AvailableModels()
	return models, current, nil
}

// newProbeSession creates one session to read the catalog when nothing saved
// exists; it stays and later calls reuse it.
func (m *Manager) newProbeSession(ctx context.Context, p *process) ([]modelInfo, string, error) {
	cwd := m.sessionDir()
	servers := m.mcpServers()
	raw, err := m.call(ctx, p, "session/new", map[string]interface{}{"cwd": cwd, "mcpServers": servers})
	if err != nil {
		return nil, "", err
	}
	var res sessionResult
	if err := json.Unmarshal(raw, &res); err != nil {
		return nil, "", fmt.Errorf("agy: reading session/new: %w", err)
	}
	if res.SessionID == "" {
		return nil, "", errors.New("agy: session/new returned no session id")
	}
	p.markLoaded(res.SessionID)
	s := m.sessionFor(res.SessionID)
	s.mu.Lock()
	s.mcpFP = mcpFingerprint(servers)
	s.gen = p.gen
	s.info = cloudmcp.Session{ID: res.SessionID, Agent: agentName, Directory: cwd, UpdatedAt: time.Now().UnixMilli()}
	s.applyOptionsLocked(res)
	s.mu.Unlock()
	models, current := modelsFromSessionResult(res)
	m.rememberModels(models, current)
	if len(models) == 0 {
		return nil, "", errors.New("agy: session/new listed no models")
	}
	return models, current, nil
}

// runAgyModelsCLI runs `agy models`; a variable so tests can fake the CLI.
var runAgyModelsCLI = func(ctx context.Context, bin string) ([]modelInfo, string, error) {
	cmd := CommandContext(ctx, bin, "models")

	procgroup.HideConsole(cmd)
	cmd.Stdin = nil
	var out, errOut strings.Builder
	cmd.Stdout = &out
	cmd.Stderr = &errOut
	runErr := cmd.Run()
	if models := parseModelsCLI(out.String()); len(models) > 0 {
		return models, "", nil
	}
	if line := cliProblemLine(out.String() + "\n" + errOut.String()); line != "" {
		return nil, "", errors.New(line)
	}
	if runErr != nil {
		return nil, "", fmt.Errorf("agy models: %w", runErr)
	}
	return nil, "", errors.New("agy models listed no models")
}

// modelsFromCLI asks the agy CLI itself when no ACP session could be read.
func (m *Manager) modelsFromCLI(ctx context.Context) ([]modelInfo, error) {
	bin, err := m.binary()
	if err != nil {
		return nil, err
	}
	ctx, cancel := context.WithTimeout(ctx, 30*time.Second)
	defer cancel()
	models, _, err := runAgyModelsCLI(ctx, bin)
	return models, err
}

// ansiEscape matches terminal color sequences in CLI output.
var ansiEscape = regexp.MustCompile(`\x1b\[[0-9;]*[A-Za-z]`)

// parseModelsCLI reads `agy models` output: one "id<TAB>Display Name" line per
// model. Unknown lines are skipped, never guessed at.
func parseModelsCLI(out string) []modelInfo {
	seen := map[string]bool{}
	var models []modelInfo
	for _, raw := range strings.Split(out, "\n") {
		line := strings.TrimSpace(ansiEscape.ReplaceAllString(raw, ""))
		if line == "" {
			continue
		}
		low := strings.ToLower(line)
		if strings.HasPrefix(low, "fetching ") || strings.HasPrefix(low, "available models") ||
			strings.HasPrefix(low, "error") || strings.Contains(low, "sign in") || strings.HasPrefix(low, "usage") {
			continue
		}
		line = strings.TrimLeft(line, "-*• ")
		fields := strings.Fields(line)
		if len(fields) == 0 {
			continue
		}
		id := fields[0]
		if !looksLikeModelID(id) || seen[id] {
			continue
		}
		seen[id] = true
		name := strings.TrimSpace(strings.TrimPrefix(line, id))
		name = strings.TrimSpace(strings.TrimLeft(name, "-\t: "))
		if name == "" {
			name = id
		}
		models = append(models, modelInfo{ModelID: id, Name: name})
	}
	return models
}

// looksLikeModelID accepts agy's ids (lowercase letters, digits, . _ - @ : / +)
// and rejects display names, which are capitalized and contain spaces.
func looksLikeModelID(s string) bool {
	if s == "" || s != strings.ToLower(s) {
		return false
	}
	for _, r := range s {
		if r >= 'a' && r <= 'z' || r >= '0' && r <= '9' || strings.ContainsRune("._-@:/+", r) {
			continue
		}
		return false
	}
	return true
}

// cliProblemLine is the first line of CLI output that explains why it listed
// nothing (the sign-in notice, an error), skipping startup noise.
func cliProblemLine(out string) string {
	for _, raw := range strings.Split(out, "\n") {
		line := strings.TrimSpace(ansiEscape.ReplaceAllString(raw, ""))
		if line == "" || strings.HasPrefix(line, "Fetching available models") || strings.Contains(line, "logging before google.Init") {
			continue
		}
		low := strings.ToLower(line)
		if strings.HasPrefix(low, "error") || strings.Contains(low, "sign in") {
			return line
		}
	}
	return ""
}

// --- operations ---------------------------------------------------------------------------------

// List returns every agy session on this host, newest first.
func (m *Manager) List(ctx context.Context) ([]cloudmcp.Session, error) {
	p, err := m.Ensure(ctx)
	if err != nil {
		return nil, err
	}
	raw, err := m.call(ctx, p, "session/list", map[string]interface{}{})
	if err != nil {
		return nil, err
	}
	var res struct {
		Sessions []struct {
			SessionID string `json:"sessionId"`
			Cwd       string `json:"cwd"`
			Title     string `json:"title"`
			UpdatedAt string `json:"updatedAt"`
		} `json:"sessions"`
	}
	if err := json.Unmarshal(raw, &res); err != nil {
		return nil, fmt.Errorf("agy: reading session/list: %w", err)
	}
	out := make([]cloudmcp.Session, 0, len(res.Sessions))
	for _, item := range res.Sessions {
		if item.SessionID == "" {
			continue
		}
		s := m.sessionFor(item.SessionID)
		s.mu.Lock()
		s.info.Agent = agentName
		s.info.Title = item.Title
		s.info.Directory = item.Cwd
		if at := parseTime(item.UpdatedAt); at > 0 {
			s.info.UpdatedAt = at
		}
		out = append(out, s.snapshotLocked())
		s.mu.Unlock()
	}
	sort.SliceStable(out, func(i, j int) bool { return out[i].UpdatedAt > out[j].UpdatedAt })
	return out, nil
}

func (m *Manager) acpArgs() []string {
	m.mu.Lock()
	skipPermissions := m.skipPermissions
	m.mu.Unlock()
	return m.acpArgsFor(skipPermissions)
}

func (m *Manager) acpArgsFor(skipPermissions bool) []string {
	if len(m.Args) > 0 {
		return m.Args
	}
	args := []string{acpSubcommand}
	if !m.DisableProcessPerSession {
		args = append(args, "--process-per-session")
	}
	if skipPermissions {
		args = append(args, "--dangerously-skip-permissions")
	}
	return args
}

// Fork creates a loaded copy in the source session's workspace.
func (m *Manager) Fork(ctx context.Context, sessionID string) (string, error) {
	if strings.TrimSpace(sessionID) == "" {
		return "", errors.New("session id is required")
	}
	proc, err := m.Ensure(ctx)
	if err != nil {
		return "", err
	}
	cwd := m.WorkspaceDir
	if src := m.session(sessionID); src != nil {
		src.mu.Lock()
		if src.info.Directory != "" {
			cwd = src.info.Directory
		}
		src.mu.Unlock()
	}
	if cwd == "" {
		cwd = m.HomeDir
	}
	servers := m.mcpServers()
	raw, err := m.call(ctx, proc, "session/fork", map[string]any{"sessionId": sessionID, "cwd": cwd, "mcpServers": servers})
	if err != nil {
		return "", err
	}
	var res sessionResult
	if err = json.Unmarshal(raw, &res); err != nil {
		return "", err
	}
	if strings.TrimSpace(res.SessionID) == "" || res.SessionID == sessionID {
		return "", errors.New("agy: fork returned no new session id")
	}
	s := m.sessionFor(res.SessionID)
	s.mu.Lock()
	s.gen = proc.gen
	s.mcpFP = mcpFingerprint(servers)
	// The fork carries the source history server-side. Unless agy already
	// replayed it live into this transcript, ensureHistory must load it.
	s.forkedUnreplayed = len(s.messages) == 0
	s.info = cloudmcp.Session{ID: res.SessionID, Agent: agentName, Directory: cwd, UpdatedAt: time.Now().UnixMilli()}
	s.applyOptionsLocked(res)
	s.mu.Unlock()
	proc.markLoaded(res.SessionID)
	return res.SessionID, nil
}

// New creates an ACP session, in p.Workspace (the manager's workspace when
// empty), and applies the requested model and effort.
func (m *Manager) New(ctx context.Context, p cloudmcp.NewParams) (cloudmcp.Session, error) {
	proc, err := m.Ensure(ctx)
	if err != nil {
		return cloudmcp.Session{}, err
	}
	cwd := strings.TrimSpace(p.Workspace)
	if cwd == "" {
		cwd = m.WorkspaceDir
	}
	if cwd == "" {
		cwd = m.HomeDir
	}
	servers := m.mcpServers()
	raw, err := m.call(ctx, proc, "session/new", map[string]interface{}{"cwd": cwd, "mcpServers": servers})
	if err != nil {
		return cloudmcp.Session{}, err
	}
	var res sessionResult
	if err := json.Unmarshal(raw, &res); err != nil {
		return cloudmcp.Session{}, fmt.Errorf("agy: reading session/new: %w", err)
	}
	if res.SessionID == "" {
		return cloudmcp.Session{}, errors.New("agy: session/new returned no session id")
	}
	s := m.sessionFor(res.SessionID)
	s.mu.Lock()
	s.mcpFP = mcpFingerprint(servers)
	s.gen = proc.gen
	s.info = cloudmcp.Session{ID: res.SessionID, Agent: agentName, Directory: cwd, UpdatedAt: time.Now().UnixMilli()}
	if title := strings.TrimSpace(p.Title); title != "" {
		s.info.Title = title
	}
	s.applyOptionsLocked(res)
	s.mu.Unlock()
	proc.markLoaded(res.SessionID)
	m.rememberModels(modelsFromSessionResult(res))

	model, effort := strings.TrimSpace(p.Model), strings.TrimSpace(p.Effort)
	if model != "" || effort != "" {
		if _, err := m.Model(ctx, res.SessionID, model, effort); err != nil {
			s.mu.Lock()
			out := s.info
			s.mu.Unlock()
			return out, fmt.Errorf("agy: session %s was created but setting model %q effort %q failed: %w", res.SessionID, model, effort, err)
		}
	}
	s.mu.Lock()
	out := s.snapshotLocked()
	s.mu.Unlock()
	if out.Model != "" || out.Effort != "" {
		m.saveSessionModel(res.SessionID, out.Model, out.Effort)
	}
	return out, nil
}

// Prompt starts one turn in a session and returns once it was sent: the turn
// itself runs in the background and Status reports it. A second prompt on a
// running session is refused.
func (m *Manager) Prompt(ctx context.Context, id, text string) error {
	if strings.TrimSpace(text) == "" {
		return errors.New("agy: the prompt text is empty")
	}
	return m.prompt(ctx, id, text, []any{map[string]string{"type": "text", "text": text}}, false)
}
func (m *Manager) prompt(ctx context.Context, id, text string, blocks []any, steer bool) error {
	return m.submitPrompt(ctx, id, text, blocks, steer, nil)
}

func (m *Manager) submitPrompt(ctx context.Context, id, text string, blocks []any, steer bool, receipt *turnReceipt) error {
	if !m.accountGate.TryRLock() {
		return fmt.Errorf("agy: account change in progress")
	}
	defer m.accountGate.RUnlock()
	proc, err := m.Ensure(ctx)
	if err != nil {
		return err
	}
	s := m.sessionFor(id)
	if receipt != nil {
		s.mu.Lock()
		if s.busy && receipt.Scope == s.tracking.scope && receipt.Scope != "" && receipt.Ticket > 0 && receipt.Ticket < s.tracking.next {
			// Another admission won between the receiver ticket and POST.
			err = fmt.Errorf("agy: session %s is already running a turn", id)
		} else {
			err = s.validateTicket(receipt)
		}
		s.mu.Unlock()
		if err != nil {
			return err
		}
	}
	if steer {
		if err = m.interrupt(ctx, id, s); err != nil {
			return err
		}
	}

	if _, err = m.ensureActive(ctx, proc, id); err != nil {
		return err
	}
	s.mu.Lock()
	if s.busy {
		s.mu.Unlock()
		return fmt.Errorf("agy: session %s is already running a turn", id)
	}
	if receipt != nil {
		if err := s.validateTicket(receipt); err != nil {
			s.mu.Unlock()
			return err
		}
	}
	s.busy = true
	s.lastErr = ""
	s.stopReason = ""
	s.gen = proc.gen
	s.appendChunkLocked("user", text)
	s.emitLocked("prompt", blocks)
	s.trackPrompt(receipt)
	done := make(chan struct{})
	s.turnDone = done
	s.mu.Unlock()

	ch, callID, err := m.startCall(ctx, proc, "session/prompt", map[string]interface{}{
		"sessionId": id,
		"prompt":    blocks,
	})
	if err != nil {
		s.mu.Lock()
		s.busy = false
		s.openRole = ""
		s.lastErr = err.Error()
		s.emitLocked("error", s.lastErr)
		s.tracking.active = 0
		close(done)
		s.mu.Unlock()
		return err
	}
	go m.finishPrompt(proc, s, ch, callID, done)
	return nil
}

// finishPrompt consumes one session/prompt answer and settles the session.
func (m *Manager) finishPrompt(proc *process, s *session, ch <-chan rpcResult, callID int64, done chan struct{}) {
	defer proc.finishCall(callID)
	var lastErr, stop string
	select {
	case r := <-ch:
		if r.err != nil {
			lastErr = r.err.Error()
		} else {
			var res struct {
				StopReason string `json:"stopReason"`
			}
			_ = json.Unmarshal(r.result, &res)
			stop = res.StopReason
		}
	case <-proc.ctx.Done():
		lastErr = "agy stopped"
	case <-proc.exited:
		lastErr = "agy exited"
	}
	s.mu.Lock()
	if s.turnDone != done {
		s.mu.Unlock()
		close(done)
		return
	}
	s.stopReason = stop
	s.emitLocked("done", map[string]string{"stopReason": stop, "error": lastErr})
	s.trackDone()
	if lastErr != "" && s.busy {
		s.lastErr = lastErr
	}
	s.busy = false
	s.openRole = ""
	s.perms = map[string]*Permission{}
	s.permOrder = nil
	close(done)
	s.mu.Unlock()
}

// ensureActive makes a saved session usable in the current process (a cheap
// session/resume when history is already available).
func (m *Manager) ensureActive(ctx context.Context, p *process, id string) (*session, error) {
	id = strings.TrimSpace(id)
	if id == "" {
		return nil, errors.New("agy: session id is required")
	}
	s := m.sessionFor(id)
	if err := m.ensureHistory(ctx, id, s); err != nil {
		return nil, err
	}
	servers := m.mcpServers()
	fp := mcpFingerprint(servers)
	if p.isLoaded(id) {
		// MCP servers are read only when a session is loaded: if the
		// configuration changed since (a server added or revoked), close
		// and resume so the process drops the stale set. A running turn
		// keeps its servers until it ends; the next prompt rotates it.
		s.mu.Lock()
		stale := s.mcpFP != "" && s.mcpFP != fp
		busy := s.busy
		s.mu.Unlock()
		if !stale || busy {
			return s, nil
		}
		if _, err := m.call(ctx, p, "session/close", map[string]string{"sessionId": id}); err != nil {
			return nil, fmt.Errorf("agy: closing session to apply MCP changes: %w", err)
		}
		p.mu.Lock()
		delete(p.loaded, id)
		p.mu.Unlock()
	}
	s.mu.Lock()
	dir := s.info.Directory
	s.mu.Unlock()
	if dir == "" {
		dir = m.WorkspaceDir
	}
	if dir == "" {
		dir = m.HomeDir
	}
	raw, err := m.call(ctx, p, "session/resume", map[string]interface{}{"sessionId": id, "cwd": dir, "mcpServers": servers})
	if err != nil {
		return nil, err
	}
	p.markLoaded(id)
	var res sessionResult
	_ = json.Unmarshal(raw, &res)
	s.mu.Lock()
	s.mcpFP = fp
	s.gen = p.gen
	s.choices = modelChoices{}
	s.info.Model, s.info.Effort = "", ""
	s.applyOptionsLocked(res)
	s.info.Agent = agentName
	if s.info.Directory == "" {
		s.info.Directory = dir
	}
	s.mu.Unlock()
	m.rememberModels(modelsFromSessionResult(res))
	m.restoreSessionModel(ctx, p, s, id)
	return s, nil
}

// Status reports a session's state: waiting on a permission, running a turn,
// the last turn's error, or idle.
func (m *Manager) Status(ctx context.Context, id string) (cloudmcp.Status, error) {
	s := m.session(id)
	if s == nil {
		if _, err := m.Ensure(ctx); err != nil {
			return cloudmcp.Status{}, err
		}
		if _, err := m.List(ctx); err != nil {
			return cloudmcp.Status{}, err
		}
		if s = m.session(id); s == nil {
			return cloudmcp.Status{}, fmt.Errorf("agy: session %q not found", id)
		}
	}
	s.mu.Lock()
	defer s.mu.Unlock()
	st := cloudmcp.Status{
		Session:      s.snapshotLocked(),
		ContextUsed:  s.contextUsed,
		ContextLimit: s.contextLimit,
	}
	switch {
	case len(s.perms) > 0 && len(s.permOrder) > 0:
		perm := s.perms[s.permOrder[0]]
		st.State = "waiting"
		st.WaitingOn = perm.Title
		if st.WaitingOn == "" {
			st.WaitingOn = "permission requested"
		}
		for _, o := range perm.Options {
			st.Options = append(st.Options, o.Name)
		}
	case s.busy:
		st.State = "running"
	case s.lastErr != "":
		st.State = "error"
	default:
		st.State = "idle"
	}
	return st, nil
}

// Messages returns the latest messages, oldest first, each text cut to
// maxChars. A session with no live transcript is loaded once, which replays
// its history as session/update notifications.
func (m *Manager) Messages(ctx context.Context, id string, limit, maxChars int) ([]cloudmcp.Message, error) {
	s := m.sessionFor(id)
	if err := m.ensureHistory(ctx, id, s); err != nil {
		return nil, err
	}
	s.mu.Lock()
	msgs := append([]cloudmcp.Message(nil), s.messages...)
	s.mu.Unlock()
	out := make([]cloudmcp.Message, 0, len(msgs))
	for _, msg := range msgs {
		if strings.TrimSpace(msg.Text) == "" {
			continue
		}
		msg.Text = cutText(msg.Text, maxChars)
		out = append(out, msg)
	}
	if limit > 0 && len(out) > limit {
		out = out[len(out)-limit:]
	}
	return out, nil
}

func (m *Manager) ensureHistory(ctx context.Context, id string, s *session) error {
	s.mu.Lock()
	if s.replayGate == nil {
		s.replayGate = make(chan struct{}, 1)
	}
	gate := s.replayGate
	s.mu.Unlock()
	select {
	case gate <- struct{}{}:
		defer func() { <-gate }()
	case <-ctx.Done():
		return ctx.Err()
	}
	if err := ctx.Err(); err != nil {
		return err
	}
	s.mu.Lock()
	need := s.retryReplay || (!s.loaded && len(s.messages) == 0)
	s.mu.Unlock()
	if need {
		return m.loadHistory(ctx, id, s)
	}
	return nil
}

// loadHistory replays a saved session into its transcript, bounded by ctx and
// by replayQuiet after the load answer.
func (m *Manager) loadHistory(ctx context.Context, id string, s *session) error {
	p, err := m.Ensure(ctx)
	if err != nil {
		return err
	}
	s.mu.Lock()
	closePrevious := s.closeReplay && s.gen == p.gen
	s.mu.Unlock()
	if closePrevious {
		// ACP updates have no request ID. Fence an interrupted stream before
		// admitting notifications to a new replay on the same process.
		if _, err := m.call(ctx, p, "session/close", map[string]string{"sessionId": id}); err != nil {
			var rpc *RPCError
			if !errors.As(err, &rpc) || ctx.Err() != nil {
				return fmt.Errorf("agy: closing interrupted replay: %w", err)
			}
			// An early cancellation can precede registration. Only an explicit
			// absence is equivalent to a successful close.
			switch strings.ToLower(strings.TrimSpace(rpc.Message)) {
			case "session not found", "session not open", "session is not open":
			default:
				return fmt.Errorf("agy: closing interrupted replay: %w", err)
			}
		}
		s.mu.Lock()
		s.closeReplay = false
		s.mu.Unlock()
		p.mu.Lock()
		delete(p.loaded, id)
		p.mu.Unlock()
	}
	if p.isLoaded(id) {
		// Active, but the transcript was lost with an earlier process: nothing
		// replays a live session, so report what is known instead of hanging.
		// A fork is different: its history exists server-side and was never
		// replayed here, so fall through to session/load below.
		s.mu.Lock()
		replayFork := s.retryReplay || (s.forkedUnreplayed && len(s.messages) == 0)
		s.mu.Unlock()
		if !replayFork {
			s.mu.Lock()
			s.loaded = true
			s.mu.Unlock()
			return nil
		}
	}
	s.mu.Lock()
	if s.busy {
		s.mu.Unlock()
		return nil
	}
	done := make(chan struct{})
	s.gen = p.gen
	s.loading = true
	s.loadDone = done
	stage := &session{info: s.info, contextUsed: s.contextUsed, contextLimit: s.contextLimit,
		events: append([]event(nil), s.events...), seq: s.seq, truncated: s.truncated, eventBytes: s.eventBytes,
		modes: append([]modeInfo(nil), s.modes...), mode: s.mode}
	stage.info.Model, stage.info.Effort = "", ""
	s.replay = stage
	dir := s.info.Directory
	s.mu.Unlock()
	if dir == "" {
		dir = m.WorkspaceDir
	}
	if dir == "" {
		dir = m.HomeDir
	}
	servers := m.mcpServers()
	serversFP := mcpFingerprint(servers)
	raw, err := m.call(ctx, p, "session/load", map[string]interface{}{"sessionId": id, "cwd": dir, "mcpServers": servers})
	if err == nil {
		err = s.waitReplay(ctx, done, stage, replayQuiet)
	}
	var res sessionResult
	_ = json.Unmarshal(raw, &res)
	s.mu.Lock()
	if err == nil {
		err = ctx.Err()
	}
	if err == nil && (!s.loading || s.replay != stage || !p.alive()) {
		err = errors.New("agy: session closed during replay")
	}
	s.replay, s.loadDone, s.loading = nil, nil, false
	s.retryReplay = err != nil
	s.closeReplay = errors.Is(err, context.Canceled) || errors.Is(err, context.DeadlineExceeded)
	if err != nil {
		s.mu.Unlock()
		return err
	}

	s.messages, s.openRole = stage.messages, ""
	s.closedMessages = stage.closedMessages
	s.events, s.seq, s.eventBytes, s.truncated = stage.events, stage.seq, stage.eventBytes, stage.truncated
	s.contextUsed, s.contextLimit = stage.contextUsed, stage.contextLimit
	s.info.Title, s.info.UpdatedAt = stage.info.Title, stage.info.UpdatedAt
	s.info.Model, s.info.Effort, s.choices = stage.info.Model, stage.info.Effort, stage.choices
	s.loaded, s.forkedUnreplayed, s.mcpFP = true, false, serversFP
	s.applyOptionsLocked(res)
	if stage.modeNotified {
		s.mode = stage.mode
	}
	if s.changed != nil {
		close(s.changed)
		s.changed = nil
	}
	s.mu.Unlock()
	p.markLoaded(id)
	m.rememberModels(modelsFromSessionResult(res))
	m.restoreSessionModel(ctx, p, s, id)
	return nil
}

// restoreSessionModel restores a session's persisted or transcript-derived
// model/effort after session/load or session/resume. Must be called without s.mu held.
func (m *Manager) restoreSessionModel(ctx context.Context, p *process, s *session, id string) {
	wantModel, wantEffort, ok := m.savedSessionModel(id)
	if !ok {
		wantModel = transcriptLastModel(m.HomeDir, id)
		wantEffort = ""
	}
	if wantModel == "" && wantEffort == "" {
		return
	}
	s.mu.Lock()
	curModel, curEffort := s.info.Model, s.info.Effort
	s.mu.Unlock()
	if (wantModel == "" || wantModel == curModel) && (wantEffort == "" || wantEffort == curEffort) {
		return
	}
	s.modelMu.Lock()
	defer s.modelMu.Unlock()
	s.mu.Lock()
	reqModel, reqEffort, reqErr := s.choices.request(wantModel, wantEffort)
	s.mu.Unlock()
	if reqErr != nil {
		return
	}
	if reqModel != "" {
		rawModel, setErr := m.call(ctx, p, "session/set_model", map[string]string{"sessionId": id, "modelId": reqModel})
		if setErr != nil {
			rawModel, setErr = m.call(ctx, p, "session/set_config_option", map[string]string{"sessionId": id, "configId": "model", "value": reqModel})
		}
		if setErr == nil {
			s.recordChoice(p.gen, rawModel, reqModel, "")
		}
	}
	if reqEffort != "" {
		rawEffort, setErr := m.call(ctx, p, "session/set_config_option", map[string]string{"sessionId": id, "configId": "thought_level", "value": reqEffort})
		if setErr == nil {
			s.recordChoice(p.gen, rawEffort, "", reqEffort)
		}
	}
}

// Servers without usage_update get a full idle interval after the latest
// notification, even when large replays span several intervals.
func (s *session) waitReplay(ctx context.Context, done <-chan struct{}, stage *session, quiet time.Duration) error {
	for {
		s.mu.Lock()
		if stage.changed == nil {
			stage.changed = make(chan struct{})
		}
		changed := stage.changed
		s.mu.Unlock()
		timer := time.NewTimer(quiet)
		select {
		case <-done:
			timer.Stop()
			return ctx.Err()
		case <-ctx.Done():
			timer.Stop()
			return ctx.Err()
		case <-changed:
			timer.Stop()
		case <-timer.C:
			select {
			case <-changed:
				continue
			default:
				return ctx.Err()
			}
		}
	}
}

// Model switches a session's model and optional reasoning effort
// (thought_level).
func (m *Manager) Model(ctx context.Context, id, model, effort string) (cloudmcp.ModelResult, error) {
	model, effort = strings.TrimSpace(model), strings.TrimSpace(effort)
	if model == "" && effort == "" {
		return cloudmcp.ModelResult{}, errors.New("agy: a model or an effort is required")
	}
	p, err := m.Ensure(ctx)
	if err != nil {
		return cloudmcp.ModelResult{}, err
	}
	s, err := m.ensureActive(ctx, p, id)
	if err != nil {
		return cloudmcp.ModelResult{}, err
	}
	s.modelMu.Lock()
	defer s.modelMu.Unlock()
	s.mu.Lock()
	model, effort, err = s.choices.request(model, effort)
	s.mu.Unlock()
	if err != nil {
		return cloudmcp.ModelResult{}, err
	}
	if model != "" {
		raw, err := m.call(ctx, p, "session/set_model", map[string]string{"sessionId": id, "modelId": model})
		if err != nil {
			// Some ACP builds offer the model as a config option instead of
			// session/set_model; both address the same choice.
			raw, err = m.call(ctx, p, "session/set_config_option", map[string]string{"sessionId": id, "configId": "model", "value": model})
			if err != nil {
				return cloudmcp.ModelResult{}, err
			}
		}
		if !s.recordChoice(p.gen, raw, model, "") {
			return cloudmcp.ModelResult{}, errors.New("agy: session changed during model switch")
		}
		m.rememberModels(nil, model)
	}
	if effort != "" {
		raw, err := m.call(ctx, p, "session/set_config_option", map[string]string{"sessionId": id, "configId": "thought_level", "value": effort})
		if err != nil {
			return cloudmcp.ModelResult{}, err
		}
		if !s.recordChoice(p.gen, raw, "", effort) {
			return cloudmcp.ModelResult{}, errors.New("agy: session changed during effort switch")
		}
	}
	s.mu.Lock()
	info := s.snapshotLocked()
	current := s.gen == p.gen
	s.mu.Unlock()
	if !current {
		return cloudmcp.ModelResult{}, errors.New("agy: session changed during model switch")
	}
	if effort != "" && info.Effort != effort {
		return cloudmcp.ModelResult{}, fmt.Errorf("agy: requested effort %q, session reports %q", effort, info.Effort)
	}
	res := cloudmcp.ModelResult{ID: id, Model: info.Model, Effort: info.Effort}
	m.saveSessionModel(id, res.Model, res.Effort)
	return res, nil
}

// SetMode switches a session's ACP mode through session/set_mode.
func (m *Manager) SetMode(ctx context.Context, id, modeID string) (string, error) {
	id, modeID = strings.TrimSpace(id), strings.TrimSpace(modeID)
	if id == "" {
		return "", errors.New("agy: session id is required")
	}
	if modeID == "" {
		return "", errors.New("agy: mode id is required")
	}
	p, err := m.Ensure(ctx)
	if err != nil {
		return "", err
	}
	s, err := m.ensureActive(ctx, p, id)
	if err != nil {
		return "", err
	}
	s.modeMu.Lock()
	defer s.modeMu.Unlock()
	s.mu.Lock()
	if s.gen != p.gen {
		s.mu.Unlock()
		return "", errors.New("agy: session changed during mode switch")
	}
	known := len(s.modes) > 0
	valid := false
	for _, md := range s.modes {
		if md.ID == modeID {
			valid = true
			break
		}
	}
	s.mu.Unlock()
	if known && !valid {
		return "", fmt.Errorf("agy: unknown mode %q", modeID)
	}
	if _, err := m.call(ctx, p, "session/set_mode", map[string]string{"sessionId": id, "modeId": modeID}); err != nil {
		return "", err
	}
	if m.session(id) != s {
		return "", errors.New("agy: session changed during mode switch")
	}
	s.mu.Lock()
	if s.gen != p.gen {
		s.mu.Unlock()
		return "", errors.New("agy: session changed during mode switch")
	}
	s.mode = modeID
	s.mu.Unlock()
	return modeID, nil
}

// Cancel asks a running turn to stop (session/cancel); agy answers the prompt
// with stopReason "cancelled". It never kills the shared process.
func (m *Manager) Cancel(ctx context.Context, id string) error {
	p := m.liveProc()
	if p == nil {
		return errors.New("agy is not running")
	}
	s := m.session(id)
	if s == nil {
		return fmt.Errorf("agy: session %q not found", id)
	}
	s.mu.Lock()
	s.tracking.active = 0
	s.tracking.next++
	s.tracking.floor = s.seq
	s.mu.Unlock()
	ctx, cancel := context.WithTimeout(ctx, 10*time.Second)
	defer cancel()
	if err := m.notify(ctx, p, "session/cancel", map[string]string{"sessionId": id}); err != nil {
		return err
	}
	for _, perm := range m.PendingPermissions(id) {
		if perm.Gen == p.gen {
			_ = m.ReplyPermission(ctx, id, perm.Key, "cancelled")
		}
	}
	return nil
}

// ReplyPermission answers a pending session/request_permission with one of its
// option ids ("cancelled" or an empty id cancels the request).
func (m *Manager) ReplyPermission(ctx context.Context, sessionID, key, optionID string) error {
	s := m.session(sessionID)
	if s == nil {
		return fmt.Errorf("agy: session %q not found", sessionID)
	}
	s.mu.Lock()
	perm := s.perms[key]
	if perm == nil {
		s.mu.Unlock()
		return errors.New("agy: this permission request was already answered or has expired")
	}
	if optionID != "" && optionID != "cancelled" {
		valid := false
		for _, o := range perm.Options {
			if o.OptionID == optionID {
				valid = true
				break
			}
		}
		if !valid {
			s.mu.Unlock()
			return errors.New("agy: invalid permission option")
		}
	}
	if perm.answering {
		s.mu.Unlock()
		return errors.New("agy: permission reply in progress")
	}
	perm.answering = true
	defer func() {
		s.mu.Lock()
		perm.answering = false
		s.mu.Unlock()
	}()
	s.mu.Unlock()
	p := m.procForGen(perm.Gen)
	if p == nil {
		return errors.New("agy restarted; the permission request is gone")
	}
	var result interface{}
	if strings.TrimSpace(optionID) == "" || optionID == "cancelled" {
		result = map[string]interface{}{"outcome": map[string]string{"outcome": "cancelled"}}
	} else {
		result = map[string]interface{}{"outcome": map[string]string{"outcome": "selected", "optionId": optionID}}
	}
	ctx, cancel := context.WithTimeout(ctx, 10*time.Second)
	defer cancel()
	if err := m.write(ctx, p, map[string]interface{}{"jsonrpc": "2.0", "id": perm.rawID, "result": result}); err != nil {
		return err
	}
	s.mu.Lock()
	defer s.mu.Unlock()
	if s.perms[key] == perm {
		delete(s.perms, key)
		for i, k := range s.permOrder {
			if k == key {
				s.permOrder = append(s.permOrder[:i], s.permOrder[i+1:]...)
				break
			}
		}
		s.emitLocked("permission_resolved", map[string]string{"key": key, "optionId": optionID})
	}
	return nil
}

// PendingPermissions returns a session's unanswered permission requests,
// oldest first, so an app can show and answer them.
func (m *Manager) PendingPermissions(id string) []Permission {
	s := m.session(id)
	if s == nil {
		return nil
	}
	s.mu.Lock()
	defer s.mu.Unlock()
	out := make([]Permission, 0, len(s.permOrder))
	for _, key := range s.permOrder {
		if p := s.perms[key]; p != nil {
			out = append(out, *p)
		}
	}
	return out
}

// Close ends a session in the running process (it stays on disk) and drops
// the bridge's local state for it, so a long-lived bridge does not keep
// every closed transcript in memory. A later use reloads it from agy.
func (m *Manager) Close(ctx context.Context, id string) error {
	s := m.session(id)
	if s != nil {
		s.modeMu.Lock()
		defer s.modeMu.Unlock()
		s.mu.Lock()
		busy := s.busy
		s.mu.Unlock()
		if busy {
			return errors.New("agy: the session is running a turn")
		}
	}
	if p := m.liveProc(); p != nil {
		if _, err := m.call(ctx, p, "session/close", map[string]string{"sessionId": id}); err != nil {
			return err
		}
		p.mu.Lock()
		delete(p.loaded, id)
		p.mu.Unlock()
	}
	m.sessionsMu.Lock()
	if m.sessions[id] == s {
		delete(m.sessions, id)
	}
	m.sessionsMu.Unlock()
	if s != nil {
		s.mu.Lock()
		s.messages = nil
		s.closedMessages = 0
		s.events = nil
		s.tracking = turnTracking{}
		s.eventBytes = 0
		s.truncated = false
		s.perms = map[string]*Permission{}
		s.permOrder = nil
		s.loaded = false
		s.loading = false
		s.replay = nil
		s.forkedUnreplayed = false
		s.mcpFP = ""
		s.modes, s.mode = nil, ""
		s.gen = 0
		s.modeNotified = false
		s.openRole = ""
		if s.loadDone != nil {
			close(s.loadDone)
			s.loadDone = nil
		}
		if s.changed != nil {
			close(s.changed)
			s.changed = nil
		}
		s.mu.Unlock()
	}
	return nil
}

// handleSessionUpdate folds one session/update notification into its session.
func (m *Manager) handleSessionUpdate(params json.RawMessage) {
	m.handleSessionUpdateFrom(0, params)
}

func (m *Manager) handleSessionUpdateFrom(gen int64, params json.RawMessage) {
	var prm struct {
		SessionID string          `json:"sessionId"`
		Update    json.RawMessage `json:"update"`
	}
	if json.Unmarshal(params, &prm) != nil || prm.SessionID == "" {
		return
	}
	var head struct {
		SessionUpdate string `json:"sessionUpdate"`
	}
	if json.Unmarshal(prm.Update, &head) != nil {
		return
	}
	s := m.sessionFor(prm.SessionID)
	s.mu.Lock()
	defer s.mu.Unlock()
	owner := s
	if gen != 0 && owner.gen != 0 && owner.gen != gen {
		// A late notification from a retired process must not mutate a
		// session now owned by a newer process.
		return
	}
	if s.replay != nil {
		s = s.replay
	} else if s.retryReplay {
		// Ignore late notifications from an abandoned replay.
		return
	}
	// Record the text boundary after folding the chunk, under the same lock.
	defer s.emitLocked("update", prm.Update)
	switch head.SessionUpdate {
	case "user_message_chunk", "agent_message_chunk":
		var u struct {
			Content struct {
				Type string `json:"type"`
				Text string `json:"text"`
			} `json:"content"`
		}
		_ = json.Unmarshal(prm.Update, &u)
		if u.Content.Type != "" && u.Content.Type != "text" {
			return
		}
		role := "user"
		if head.SessionUpdate == "agent_message_chunk" {
			role = "assistant"
		}
		s.appendChunkLocked(role, u.Content.Text)
	case "usage_update":
		var u struct {
			Used int64 `json:"used"`
			Size int64 `json:"size"`
		}
		_ = json.Unmarshal(prm.Update, &u)
		s.contextUsed, s.contextLimit = u.Used, u.Size
		if owner.loadDone != nil {
			close(owner.loadDone)
			owner.loadDone = nil
		}
	case "session_info_update":
		var u struct {
			Title string `json:"title"`
		}
		_ = json.Unmarshal(prm.Update, &u)
		if title := strings.TrimSpace(u.Title); title != "" {
			s.info.Title = title
			s.info.UpdatedAt = time.Now().UnixMilli()
		}
	case "config_option_update":
		var u struct {
			ConfigOptions []configOption `json:"configOptions"`
		}
		_ = json.Unmarshal(prm.Update, &u)
		s.applyConfigLocked(u.ConfigOptions)
	case "current_mode_update":
		var u struct {
			CurrentModeID string `json:"currentModeId"`
		}
		_ = json.Unmarshal(prm.Update, &u)
		if id := strings.TrimSpace(u.CurrentModeID); id != "" {
			s.mode = id
			s.modeNotified = true
		}
	}
}

// --- pure helpers --------------------------------------------------------------------------------

// rawIDString is a JSON-RPC id for display and lookup: a string id unquoted,
// any other id as its raw JSON.
func rawIDString(raw json.RawMessage) string {
	var s string
	if json.Unmarshal(raw, &s) == nil {
		return s
	}
	return string(raw)
}

// parseTime reads agy's RFC3339 timestamps as unix milliseconds (0 when bad).
func parseTime(s string) int64 {
	t, err := time.Parse(time.RFC3339, strings.TrimSpace(s))
	if err != nil {
		return 0
	}
	return t.UnixMilli()
}

// cutText shortens s to maxChars runes, marking the cut with "…"; maxChars <=
// 0 keeps it whole.
func cutText(s string, maxChars int) string {
	if maxChars <= 0 {
		return s
	}
	r := []rune(s)
	if len(r) <= maxChars {
		return s
	}
	if maxChars == 1 {
		return "…"
	}
	return string(r[:maxChars-1]) + "…"
}
