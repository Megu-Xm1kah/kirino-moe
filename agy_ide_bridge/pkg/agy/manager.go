// Package agy runs the Antigravity CLI (agy) for the bridge and adapts it to
// the cloud MCP endpoint.
//
// agy 1.6.0 speaks the Agent Client Protocol (ACP), JSON-RPC 2.0 over stdio:
// one `agy acp` process serves every session, with session/new, session/list,
// session/load, session/resume, session/close, session/fork, session/prompt,
// session/cancel, session/set_model, session/set_mode, session/set_config_option
// and session/update notifications (agent and user message chunks, tool calls,
// usage, config options). The bridge is the ACP client: it starts the process on
// demand, owns the sessions it drives, answers session/request_permission, and
// turns a caller's cancellation into session/cancel, never into a kill of the
// shared process.
package agy

import (
	"bufio"
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"os"
	"os/exec"
	"path/filepath"
	"strings"
	"sync"
	"sync/atomic"
	"time"

	"gemini-server/pkg/procgroup"
)

const (
	// acpSubcommand is the agy subcommand that serves ACP over stdio.
	acpSubcommand = "acp"
	// startTimeout bounds one process start, from spawn to the initialize answer.
	startTimeout = 90 * time.Second
	// defaultIdleTimeout stops the process after it has been idle this long.
	defaultIdleTimeout = 30 * time.Minute
	// maxLogLines is how many lifecycle lines the status keeps.
	maxLogLines = 200
	// terminateGrace is how long a stopped process gets to exit before SIGTERM,
	// and again before SIGKILL.
	terminateGrace = 4 * time.Second
)

// stdinWriteTimeout bounds one JSON-RPC write to agy's stdin: a child that
// stops reading must not block a handler (and the /mcp/cloud request deadline)
// forever. A variable so tests can shorten it.
var stdinWriteTimeout = 30 * time.Second

// reaperInterval is how often the idle reaper looks at the process; a variable
// so tests can shorten it.
var reaperInterval = time.Minute

// RPCError is a JSON-RPC error answered by agy.
type RPCError struct {
	Code    int             `json:"code"`
	Message string          `json:"message"`
	Data    json.RawMessage `json:"data,omitempty"`
}

func (e *RPCError) Error() string { return fmt.Sprintf("agy: %s (code %d)", e.Message, e.Code) }

type rpcResult struct {
	result json.RawMessage
	err    error
}

// wireMessage is one JSON-RPC message on the ACP stream.
type wireMessage struct {
	ID     json.RawMessage `json:"id,omitempty"`
	Method string          `json:"method,omitempty"`
	Params json.RawMessage `json:"params,omitempty"`
	Result json.RawMessage `json:"result,omitempty"`
	Error  *RPCError       `json:"error,omitempty"`
}

// process is one running `agy acp`.
type process struct {
	gen    int64
	cmd    *exec.Cmd
	stdin  io.WriteCloser
	exited chan struct{}
	// dead: a write stalled, so the stream may hold half a JSON line and the
	// process must not be reused.
	dead atomic.Bool
	// skipPermissions is the flag value this process was started with.
	skipPermissions bool

	ctx    context.Context // ends when the process is stopped
	cancel context.CancelFunc

	writeMu sync.Mutex

	mu      sync.Mutex
	nextID  int64
	calls   map[int64]chan rpcResult
	loaded  map[string]bool // sessions created or resumed in this process
	started time.Time
}

func (p *process) alive() bool {
	if p.dead.Load() {
		return false
	}
	select {
	case <-p.exited:
		return false
	default:
		return true
	}
}

func (p *process) isLoaded(id string) bool {
	p.mu.Lock()
	defer p.mu.Unlock()
	return p.loaded[id]
}

func (p *process) markLoaded(id string) {
	p.mu.Lock()
	p.loaded[id] = true
	p.mu.Unlock()
}

func (p *process) loadedIDs() []string {
	p.mu.Lock()
	defer p.mu.Unlock()
	ids := make([]string, 0, len(p.loaded))
	for id := range p.loaded {
		ids = append(ids, id)
	}
	return ids
}

// Manager owns the agy process, its ACP sessions and the bridge's agy state.
// It is safe for concurrent use.
type Manager struct {
	// Readers cover prompt admission until session.busy takes over.
	accountGate sync.RWMutex
	cliMu       sync.Mutex
	job         cliJob
	cancelLogin context.CancelFunc
	loginInput  io.WriteCloser
	// loginSubmitting guards one in-flight code write (guarded by cliMu).
	loginSubmitting bool
	HomeDir         string
	WorkspaceDir    string
	// BinPath is the --agy-bin flag: an existing agy executable instead of
	// auto-discovery (PATH, then ~/.local/bin/agy).
	BinPath string
	// Nonempty Args override the default ACP arguments.
	// Tests run a fake ACP server through it.
	// DisableProcessPerSession omits --process-per-session so one agy acp
	// process serves every session.
	Args                     []string
	DisableProcessPerSession bool
	// last CLI status snapshot (guarded by cliMu)
	cliKnown     bool
	cliInstalled bool
	cliPath      string
	cliVersion   string
	// IdleTimeout stops the process after it has been idle this long; <= 0
	// keeps it until Stop.
	IdleTimeout time.Duration

	mu        sync.Mutex
	proc      *process
	gen       int64
	starting  *startAttempt
	stopping  chan struct{} // non-nil while a retired process is still exiting
	versionMu sync.Mutex
	logs      []string
	version   cachedVersion
	stopped   bool // the user stopped it: nothing starts it again until Start
	// skipPermissions appends --dangerously-skip-permissions to acpArgs.
	skipPermissions bool // guarded by mu
	// the model catalog the last session answer carried (for /api/agy/models)
	models        []modelInfo
	currentModel  string
	modelsAt      int64 // unix milliseconds when the memory catalog was verified
	modelsCacheMu sync.Mutex
	modelsMu      sync.Mutex // one catalog fetch at a time (it may create a session)
	// the last successful CLI usage answer, reused for usageTTL
	usageMu sync.Mutex
	usage   usageResponse
	usageAt time.Time

	sessionsMu sync.Mutex
	sessions   map[string]*session

	lastUse    atomic.Int64 // unix nanos of the last call or update
	reaperOnce sync.Once
	done       chan struct{}
	closeOnce  sync.Once
}

type startAttempt struct {
	done    chan struct{}
	proc    *process
	err     error
	stopped bool // protected by Manager.mu
	stale   bool // protected by Manager.mu: skipPermissions changed during startup
}

func (a *startAttempt) wait(ctx context.Context) (*process, error) {
	select {
	case <-ctx.Done():
		return nil, ctx.Err()
	case <-a.done:
		if a.err != nil {
			return nil, a.err
		}
		if !a.proc.alive() {
			return nil, errors.New("agy exited during startup")
		}
		return a.proc, nil
	}
}

type cachedVersion struct {
	path, digest string
	version      string
}

// NewManager returns the agy manager of one bridge. homeDir locates agy when
// binPath is empty, workspaceDir is where new sessions run.
func NewManager(homeDir, workspaceDir, binPath string) *Manager {
	binPath = strings.TrimSpace(binPath)
	// the app passes paths like "~/.local/bin/agy" quoted, so the shell does not expand the tilde
	if binPath == "~" || strings.HasPrefix(binPath, "~/") {
		binPath = filepath.Join(homeDir, strings.TrimPrefix(binPath, "~"))
	}
	return &Manager{
		HomeDir:      homeDir,
		WorkspaceDir: workspaceDir,
		BinPath:      binPath,
		IdleTimeout:  defaultIdleTimeout,
		sessions:     map[string]*session{},
		done:         make(chan struct{}),
	}
}

// binary is the agy executable: the configured one, else agy on PATH, else
// ~/.local/bin/agy.
func (m *Manager) discover() (string, error) {
	if m.BinPath != "" {
		if fi, err := os.Stat(m.BinPath); err == nil && !fi.IsDir() {
			return m.BinPath, nil
		}
		return "", fmt.Errorf("agy: %q is not an executable", m.BinPath)
	}
	if bin, err := exec.LookPath("agy"); err == nil {
		return bin, nil
	}
	if m.HomeDir != "" {
		bin := filepath.Join(m.HomeDir, ".local", "bin", "agy")
		if fi, err := os.Stat(bin); err == nil && !fi.IsDir() {
			return bin, nil
		}
	}
	return "", errors.New("agy is not installed: pass --agy-bin, set AGY_BIN, or put agy on PATH")
}

// sessionDir is where a new ACP session runs: the workspace, else the home.
func (m *Manager) sessionDir() string {
	dir := m.WorkspaceDir
	if fi, err := os.Stat(dir); dir == "" || err != nil || !fi.IsDir() {
		dir = m.HomeDir
	}
	return dir
}

// Installed reports whether a runnable agy exists.
func (m *Manager) Installed() bool {
	_, err := m.binary()
	return err == nil
}

// Version is `agy --version`, cached while the executable is unchanged.
func (m *Manager) Version() string {
	var digest string
	bin, err := m.resolveBinary(&digest)
	if err != nil {
		return ""
	}
	return m.versionFor(bin, digest)
}

func (m *Manager) versionFor(bin, digest string) string {
	m.versionMu.Lock()
	defer m.versionMu.Unlock()
	c := m.version
	if c.version != "" && c.path == bin && c.digest == digest {
		return c.version
	}
	ctx, cancel := context.WithTimeout(context.Background(), 20*time.Second)
	defer cancel()
	cmd := CommandContext(ctx, bin, "--version")

	out, err := cmd.Output()
	if err != nil {
		return ""
	}
	v := strings.TrimSpace(string(out))
	if i := strings.IndexByte(v, '\n'); i >= 0 {
		v = strings.TrimSpace(v[:i])
	}
	m.version = cachedVersion{path: bin, digest: digest, version: v}
	return v
}

// --- process lifecycle -------------------------------------------------------------------------

func (m *Manager) liveProc() *process {
	m.mu.Lock()
	defer m.mu.Unlock()
	if m.proc != nil && m.proc.alive() && m.starting == nil {
		return m.proc
	}
	return nil
}

// Running reports whether agy is up and initialized.
func (m *Manager) Running() bool { return m.liveProc() != nil }

// SkipPermissions reports whether agy starts with --dangerously-skip-permissions.
func (m *Manager) SkipPermissions() bool {
	m.mu.Lock()
	defer m.mu.Unlock()
	return m.skipPermissions
}

// SetSkipPermissions updates the process-wide auto-approve setting under the
// process lifecycle lock. A running agy is removed from service and stopped
// (without the user-stop latch); an in-flight start is marked stale so it
// cannot publish a process with the old argv. A fresh process started after
// the swap is never stopped here.
func (m *Manager) SetSkipPermissions(enabled bool) {
	m.mu.Lock()
	if m.skipPermissions == enabled {
		m.mu.Unlock()
		return
	}
	m.skipPermissions = enabled
	if a := m.starting; a != nil {
		a.stale = true
	}
	p := m.proc
	var marker chan struct{}
	if p != nil {
		m.proc = nil
		if m.stopping == nil {
			marker = make(chan struct{})
			m.stopping = marker
		}
	}
	m.mu.Unlock()
	if p != nil && p.alive() {
		m.stopProcess(p)
	}
	if marker != nil {
		m.mu.Lock()
		if m.stopping == marker {
			m.stopping = nil
		}
		m.mu.Unlock()
		close(marker)
	}
}

func (m *Manager) touch() { m.lastUse.Store(time.Now().UnixNano()) }

func (m *Manager) addLog(line string) {
	line = time.Now().Format("15:04:05.0 ") + line
	m.mu.Lock()
	defer m.mu.Unlock()
	m.logs = append(m.logs, line)
	if len(m.logs) > maxLogLines {
		m.logs = m.logs[len(m.logs)-maxLogLines:]
	}
}

func (m *Manager) recentLogs(n int) []string {
	m.mu.Lock()
	defer m.mu.Unlock()
	if len(m.logs) <= n {
		return append([]string(nil), m.logs...)
	}
	return append([]string(nil), m.logs[len(m.logs)-n:]...)
}

// Ensure starts agy when it is not running and waits until it has answered
// initialize. Concurrent callers share one start.
func (m *Manager) Ensure(ctx context.Context) (*process, error) {
	if err := ctx.Err(); err != nil {
		return nil, err
	}
	m.reaperOnce.Do(func() { go m.reaper() })
	m.touch()
	m.mu.Lock()
	for {
		if m.stopped {
			m.mu.Unlock()
			return nil, errors.New("agy is stopped: start it first")
		}
		if wait := m.stopping; wait != nil {
			m.mu.Unlock()
			select {
			case <-wait:
				m.mu.Lock()
				continue
			case <-ctx.Done():
				return nil, ctx.Err()
			}
		}
		break
	}
	if a := m.starting; a != nil {
		m.mu.Unlock()
		return a.wait(ctx)
	}
	if m.proc != nil && m.proc.alive() {
		p := m.proc
		m.mu.Unlock()
		return p, nil
	}
	// Background catalog and session reads can also start ACP. Never
	// wait for accountGate under mu: account retirement needs mu.
	if !m.accountGate.TryRLock() {
		m.mu.Unlock()
		return nil, errors.New("agy: account change in progress")
	}
	a := &startAttempt{done: make(chan struct{})}
	m.starting = a
	m.mu.Unlock()

	// Each caller can leave independently. The shared start owns the account
	// read lock until initialization has settled.
	go func() {
		p, err := m.start(a)
		m.mu.Lock()
		if a.stopped && err == nil {
			err = errors.New("agy stopped during startup")
		}
		if a.stale && err == nil {
			err = errors.New("agy: skip-permissions changed during startup")
		}
		a.proc, a.err = p, err
		m.starting = nil
		m.accountGate.RUnlock()
		close(a.done)
		m.mu.Unlock()
		if err == nil {
			m.addLog("ready")
		}
	}()
	return a.wait(ctx)
}

// Start clears a user stop and makes sure agy runs.
func (m *Manager) Start(ctx context.Context) error {
	if err := ctx.Err(); err != nil {
		return err
	}
	m.mu.Lock()
	m.stopped = false
	m.mu.Unlock()
	_, err := m.Ensure(ctx)
	return err
}

// StopProcessFlag marks the manager stopped by the user, so nothing starts it
// again until Start. It does not stop the process itself.
func (m *Manager) StopProcessFlag() {
	m.mu.Lock()
	m.stopped = true
	m.mu.Unlock()
}

func (m *Manager) start(a *startAttempt) (*process, error) {
	bin, err := m.binary()
	if err != nil {
		return nil, err
	}
	m.mu.Lock()
	skipPermissions := m.skipPermissions
	m.mu.Unlock()
	cmd := CommandContext(context.Background(), bin, m.acpArgsFor(skipPermissions)...)
	dir := m.WorkspaceDir
	if fi, err := os.Stat(dir); dir == "" || err != nil || !fi.IsDir() {
		dir = m.HomeDir
	}
	cmd.Dir = dir
	procgroup.Setup(cmd)
	procgroup.HideConsole(cmd)

	stdin, err := cmd.StdinPipe()
	if err != nil {
		return nil, err
	}
	stdout, err := cmd.StdoutPipe()
	if err != nil {
		return nil, err
	}
	stderr, err := cmd.StderrPipe()
	if err != nil {
		return nil, err
	}
	m.mu.Lock()
	stale := a.stopped || m.stopped || a.stale || m.skipPermissions != skipPermissions
	stoppedOnly := !a.stale && m.skipPermissions == skipPermissions
	if stale {
		m.mu.Unlock()
		stdin.Close()
		stdout.Close()
		stderr.Close()
		if stoppedOnly {
			return nil, errors.New("agy stopped during startup")
		}
		return nil, errors.New("agy: skip-permissions changed during startup")
	}
	if err := cmd.Start(); err != nil {
		m.mu.Unlock()
		return nil, fmt.Errorf("starting agy: %w", err)
	}

	pctx, pcancel := context.WithCancel(context.Background())
	m.gen++
	p := &process{
		gen: m.gen, cmd: cmd, stdin: stdin, exited: make(chan struct{}),
		ctx: pctx, cancel: pcancel, calls: map[int64]chan rpcResult{},
		loaded: map[string]bool{}, started: time.Now(), skipPermissions: skipPermissions,
	}
	m.proc = p
	m.mu.Unlock()
	m.addLog(fmt.Sprintf("starting agy acp (pid %d)", cmd.Process.Pid))

	go func() { _, _ = io.Copy(io.Discard, stderr) }()
	readerDone := make(chan struct{})
	go func() {
		defer close(readerDone)
		m.readLoop(p, stdout)
	}()
	go func() {
		<-readerDone
		_ = cmd.Wait()
		close(p.exited)
		m.onExit(p)
	}()

	ctx, cancel := context.WithTimeout(context.Background(), startTimeout)
	defer cancel()
	params := map[string]interface{}{
		"protocolVersion": 1,
		// agy runs its own tools; the bridge serves no client fs or terminal.
		"clientCapabilities": map[string]interface{}{
			"fs":       map[string]bool{"readTextFile": false, "writeTextFile": false},
			"terminal": false,
		},
		"clientInfo": map[string]string{"name": "AntiGem dsh-bridge", "version": "1.0.0"},
	}
	if _, err := m.call(ctx, p, "initialize", params); err != nil {
		m.stopProcess(p)
		if logs := m.recentLogs(4); len(logs) > 0 {
			return nil, fmt.Errorf("agy did not start: %v (%s)", err, strings.Join(logs, " | "))
		}
		return nil, fmt.Errorf("agy did not start: %w", err)
	}
	m.addLog(fmt.Sprintf("agy started in %.1f s", time.Since(p.started).Seconds()))
	return p, nil
}

func (m *Manager) onExit(p *process) {
	p.cancel()
	p.mu.Lock()
	calls := p.calls
	p.calls = map[int64]chan rpcResult{}
	p.mu.Unlock()
	for _, ch := range calls {
		select {
		case ch <- rpcResult{err: errors.New("agy exited")}:
		default: // the response was already delivered; the waiter will drain it
		}
	}
	m.sessionsMu.Lock()
	sessions := make([]*session, 0, len(m.sessions))
	for _, s := range m.sessions {
		sessions = append(sessions, s)
	}
	m.sessionsMu.Unlock()
	for _, s := range sessions {
		s.processGone(p.gen)
	}
	errText := ""
	if st := p.cmd.ProcessState; st != nil && !st.Success() {
		errText = st.String()
		if logs := m.recentLogs(3); len(logs) > 0 {
			errText += ": " + strings.Join(logs, " | ")
		}
	}
	if errText != "" {
		m.addLog("agy exited: " + errText)
	} else {
		m.addLog("agy exited")
	}
}

// stopProcess ends agy: running turns are cancelled first, then its stdin is
// closed (the ACP server exits on EOF), then the process group is terminated,
// then killed. Every step is bounded.
func (m *Manager) stopProcess(p *process) {
	if p == nil || p.cmd.Process == nil {
		return
	}
	if p.alive() {
		m.cancelBusy(p, 3*time.Second)
	}
	p.cancel()
	_ = p.stdin.Close()
	select {
	case <-p.exited:
	case <-time.After(3 * time.Second):
	}
	pgid := p.cmd.Process.Pid
	procgroup.Terminate(pgid, false)
	select {
	case <-p.exited:
	case <-time.After(terminateGrace):
		procgroup.Terminate(pgid, true)
		<-p.exited
	}
}

// cancelBusy asks every running turn of p to stop, bounded by wait.
func (m *Manager) cancelBusy(p *process, wait time.Duration) {
	ctx, cancel := context.WithTimeout(context.Background(), wait)
	defer cancel()
	for _, s := range m.sessionList() {
		s.mu.Lock()
		busy, gen := s.busy, s.gen
		s.mu.Unlock()
		if !busy || gen != p.gen {
			continue
		}
		_ = m.notify(ctx, p, "session/cancel", map[string]string{"sessionId": s.info.ID})
	}
}

// Stop ends agy and everything it started. Running turns end with it.
func (m *Manager) Stop() {
	m.mu.Lock()
	if m.starting != nil {
		m.starting.stopped = true
	}
	p := m.proc
	m.mu.Unlock()
	m.stopProcess(p)
}

// StopAll is called when the bridge shuts down: it stops agy and the reaper.
func (m *Manager) StopAll() {
	m.Stop()
	m.closeOnce.Do(func() { close(m.done) })
}

// busy reports whether any session is running a turn or waiting for a reply.
func (m *Manager) busy() bool {
	for _, s := range m.sessionList() {
		s.mu.Lock()
		b := s.busy || len(s.perms) > 0
		s.mu.Unlock()
		if b {
			return true
		}
	}
	return false
}

// reaper stops agy after it has been idle for IdleTimeout: no running turn, no
// permission waiting, no call from the bridge. The next use starts it again.
func (m *Manager) reaper() {
	t := time.NewTicker(reaperInterval)
	defer t.Stop()
	for {
		select {
		case <-m.done:
			return
		case <-t.C:
		}
		p := m.liveProc()
		if p == nil {
			continue
		}
		if m.IdleTimeout <= 0 || m.busy() {
			m.touch()
			continue
		}
		if time.Since(time.Unix(0, m.lastUse.Load())) >= m.IdleTimeout {
			m.addLog(fmt.Sprintf("idle for %s: stopping agy (it starts again on its next use)", m.IdleTimeout))
			m.stopProcess(p)
		}
	}
}

// --- JSON-RPC ----------------------------------------------------------------------------------

// write sends one JSON-RPC message to p's stdin. It gives up when ctx is done,
// and bounds the write itself: a child that stops reading stdin would
// otherwise block the caller forever, past any request deadline.
func (m *Manager) write(ctx context.Context, p *process, v interface{}) error {
	b, err := json.Marshal(v)
	if err != nil {
		return err
	}
	if err := ctx.Err(); err != nil {
		return err
	}
	if err := p.lockWrite(ctx); err != nil {
		return err
	}
	defer p.writeMu.Unlock()
	// The lock can be won only after ctx ended (lockWrite races Done with the
	// lock): write nothing then.
	if err := ctx.Err(); err != nil {
		return err
	}
	if !p.alive() {
		return errors.New("agy is not running")
	}
	line := append(b, '\n')
	f, ok := p.stdin.(*os.File)
	if !ok {
		_, err = p.stdin.Write(line)
		return err
	}
	deadline := time.Now().Add(stdinWriteTimeout)
	callerBound := false
	if d, ok := ctx.Deadline(); ok && d.Before(deadline) {
		deadline, callerBound = d, true
	}
	start := time.Now()
	_ = f.SetWriteDeadline(deadline)
	// A canceled ctx must also stop a write already blocked on a full pipe:
	// move the deadline to now when ctx ends, and wait for that before
	// clearing it again, or a late callback could leave an expired deadline.
	deadlineSet := make(chan struct{})
	stopWatch := context.AfterFunc(ctx, func() {
		defer close(deadlineSet)
		_ = f.SetWriteDeadline(time.Now())
	})
	n, err := f.Write(line)
	if !stopWatch() {
		<-deadlineSet
	}
	_ = f.SetWriteDeadline(time.Time{})
	if errors.Is(err, os.ErrDeadlineExceeded) {
		if n == 0 && (callerBound || ctx.Err() != nil) {
			// Nothing reached the pipe: the stream is intact, keep the process.
			if cerr := ctx.Err(); cerr != nil {
				return cerr
			}
			return err
		}
		// A timed-out write can leave half a JSON line in the pipe: the stream
		// can no longer be trusted, so mark the process dead and stop it.
		p.dead.Store(true)
		_ = p.stdin.Close()
		if p.cmd != nil && p.cmd.Process != nil {
			procgroup.Terminate(p.cmd.Process.Pid, true)
		}
		return fmt.Errorf("agy stopped reading stdin: write stalled for %s", time.Since(start).Round(time.Millisecond))
	}
	return err
}

// lockWrite takes the stdin write lock, giving up when ctx is done first.
func (p *process) lockWrite(ctx context.Context) error {
	if p.writeMu.TryLock() {
		return nil
	}
	locked := make(chan struct{})
	go func() {
		p.writeMu.Lock()
		close(locked)
	}()
	select {
	case <-locked:
		return nil
	case <-ctx.Done():
		go func() {
			<-locked
			p.writeMu.Unlock()
		}()
		return ctx.Err()
	}
}

// startCall registers one request, writes it, and returns the channel its
// answer arrives on. The caller must consume the channel and then finishCall.
func (m *Manager) startCall(ctx context.Context, p *process, method string, params interface{}) (<-chan rpcResult, int64, error) {
	ch := make(chan rpcResult, 1)
	p.mu.Lock()
	p.nextID++
	id := p.nextID
	p.calls[id] = ch
	p.mu.Unlock()
	msg := map[string]interface{}{"jsonrpc": "2.0", "id": id, "method": method}
	if params != nil {
		msg["params"] = params
	}
	if err := m.write(ctx, p, msg); err != nil {
		p.finishCall(id)
		return nil, 0, err
	}
	return ch, id, nil
}

// finishCall drops a request's slot; the answer (if any) stays in the channel.
func (p *process) finishCall(id int64) {
	p.mu.Lock()
	delete(p.calls, id)
	p.mu.Unlock()
}

// call makes one request and waits for its answer, bounded by ctx.
func (m *Manager) call(ctx context.Context, p *process, method string, params interface{}) (json.RawMessage, error) {
	ch, id, err := m.startCall(ctx, p, method, params)
	if err != nil {
		return nil, err
	}
	defer p.finishCall(id)
	select {
	case r := <-ch:
		return r.result, r.err
	case <-ctx.Done():
		return nil, ctx.Err()
	case <-p.exited:
		return nil, errors.New("agy exited")
	}
}

// notify sends one JSON-RPC notification (no id, no answer).
func (m *Manager) notify(ctx context.Context, p *process, method string, params interface{}) error {
	msg := map[string]interface{}{"jsonrpc": "2.0", "method": method}
	if params != nil {
		msg["params"] = params
	}
	return m.write(ctx, p, msg)
}

func (m *Manager) readLoop(p *process, r io.Reader) {
	rd := bufio.NewReaderSize(r, 1<<20)
	for {
		line, err := rd.ReadBytes('\n')
		if len(line) > 0 {
			m.handleLine(p, line)
		}
		if err != nil {
			return
		}
	}
}

func (m *Manager) handleLine(p *process, line []byte) {
	line = []byte(strings.TrimSpace(string(line)))
	if len(line) == 0 {
		return
	}
	var msg wireMessage
	if err := json.Unmarshal(line, &msg); err != nil {
		m.addLog("ignored non-JSON ACP output")
		return
	}
	hasID := len(msg.ID) > 0 && string(msg.ID) != "null"
	switch {
	case msg.Method != "" && hasID:
		m.onServerRequest(p, msg)
	case msg.Method != "":
		m.onNotification(p, msg)
	case hasID:
		var id int64
		if json.Unmarshal(msg.ID, &id) != nil {
			return
		}
		p.mu.Lock()
		ch := p.calls[id]
		p.mu.Unlock()
		if ch == nil {
			return
		}
		if msg.Error != nil {
			ch <- rpcResult{err: msg.Error}
		} else {
			ch <- rpcResult{result: msg.Result}
		}
	}
}

// onServerRequest answers an agent→client request: permission requests go to
// the session (the app answers them), anything else is declined at once.
func (m *Manager) onServerRequest(p *process, msg wireMessage) {
	if msg.Method != "session/request_permission" {
		ctx, cancel := context.WithTimeout(context.Background(), 5*time.Second)
		_ = m.write(ctx, p, map[string]interface{}{
			"jsonrpc": "2.0", "id": msg.ID,
			"error": map[string]interface{}{"code": -32601, "message": "not supported by AntiGem: " + msg.Method},
		})
		cancel()
		return
	}
	m.touch()
	var prm struct {
		SessionID string `json:"sessionId"`
		ToolCall  struct {
			ToolCallID string          `json:"toolCallId"`
			Name       string          `json:"name"`
			Title      string          `json:"title"`
			Kind       string          `json:"kind"`
			RawInput   json.RawMessage `json:"rawInput"`
		} `json:"toolCall"`
		Options []struct {
			OptionID string `json:"optionId"`
			Name     string `json:"name"`
			Kind     string `json:"kind"`
		} `json:"options"`
	}
	_ = json.Unmarshal(msg.Params, &prm)
	s := m.sessionFor(prm.SessionID)
	perm := &Permission{
		Key:       fmt.Sprintf("%d:%s", p.gen, rawIDString(msg.ID)),
		Request:   append(json.RawMessage(nil), msg.Params...),
		SessionID: prm.SessionID,
		Tool:      prm.ToolCall.Name,
		Title:     prm.ToolCall.Title,
		Gen:       p.gen,
		rawID:     append(json.RawMessage(nil), msg.ID...),
	}
	if perm.Title == "" {
		perm.Title = perm.Tool
	}
	for _, o := range prm.Options {
		perm.Options = append(perm.Options, PermissionOption{OptionID: o.OptionID, Name: o.Name, Kind: o.Kind})
	}
	s.addPermission(perm)
}

// onNotification records ACP notifications; session/update is the only one the
// bridge reads.
func (m *Manager) onNotification(p *process, msg wireMessage) {
	m.touch()
	if msg.Method == "session/update" {
		m.handleSessionUpdateFrom(p.gen, msg.Params)
	}
}

// truncate cuts s to n bytes, marking the cut.
