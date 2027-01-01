package agy

import (
	"context"
	"encoding/json"
	"errors"
	"io"
	"net/http"
	"os"
	"os/exec"
	"path/filepath"
	"regexp"
	"strings"
	"sync"
	"time"

	"gemini-server/pkg/procgroup"
)

type cliJob struct {
	ID       string `json:"id,omitempty"`
	Kind     string `json:"kind,omitempty"`
	Running  bool   `json:"running"`
	Error    string `json:"error,omitempty"`
	URL      string `json:"loginUrl,omitempty"`
	ExitCode int    `json:"exitCode"`
	Message  string `json:"message,omitempty"`
}

func (m *Manager) cli(w http.ResponseWriter, r *http.Request, path string) {
	w.Header().Set("Cache-Control", "no-store")
	if path == "/cli/login/code" && r.Method == "POST" {
		var body struct{ ID, Code string }
		if json.NewDecoder(http.MaxBytesReader(w, r.Body, 4096)).Decode(&body) != nil || len(body.Code) > 2048 || !loginCode.MatchString(body.Code) {
			writeJSON(w, 400, map[string]any{"success": false, "error": "invalid authorization code"})
			return
		}
		m.cliMu.Lock()
		input := m.loginInput
		if input == nil || m.loginSubmitting || m.job.ID != body.ID || m.job.URL == "" {
			m.cliMu.Unlock()
			writeJSON(w, 409, map[string]any{"success": false, "error": "no matching sign-in"})
			return
		}
		// Consume the sign-in only after the write succeeds: a failed or
		// lost submit must stay retryable against the still-waiting CLI.
		m.loginSubmitting = true
		m.cliMu.Unlock()
		_, err := io.WriteString(input, body.Code+"\n")
		m.cliMu.Lock()
		m.loginSubmitting = false
		if err == nil && m.loginInput == input && m.job.ID == body.ID {
			m.loginInput = nil
			m.job.URL = ""
		}
		m.cliMu.Unlock()
		if err == nil {
			input.Close()
			writeJSON(w, 200, map[string]any{"success": true})
		} else {
			writeJSON(w, 200, map[string]any{"success": false, "error": "could not deliver the authorization code"})
		}
		return
	}
	if path == "/cli/login/cancel" && r.Method == "POST" {
		m.cliMu.Lock()
		if m.cancelLogin != nil && m.job.ID == r.URL.Query().Get("id") {
			m.cancelLogin()
		}
		m.cliMu.Unlock()
		writeJSON(w, 200, map[string]any{"success": true})
		return
	}
	if path == "/cli" && r.Method == "GET" {
		m.cliMu.Lock()
		job := m.job
		known := m.cliKnown
		snapInstalled, snapPath, snapVersion := m.cliInstalled, m.cliPath, m.cliVersion
		m.cliMu.Unlock()
		if job.ID != r.URL.Query().Get("id") {
			job.URL = ""
		}
		// Polling an active CLI job must not hash the executable or run --version each second.
		if job.Running {
			if !known {
				m.versionMu.Lock()
				cached := m.version
				m.versionMu.Unlock()
				if cached.version != "" && cachedBinaryPresent(m, cached) {
					snapInstalled, snapPath, snapVersion = true, cached.path, cached.version
				}
			}
			result := map[string]any{
				"success": true, "job": job, "installSupported": m.installSupported(),
				"installed": snapInstalled, "verified": snapInstalled, "path": snapPath, "version": snapVersion,
			}
			writeJSON(w, 200, result)
			return
		}
		var digest string
		bin, err := m.resolveBinary(&digest)
		version := ""
		if err == nil {
			version = m.versionFor(bin, digest)
		}
		m.cliMu.Lock()
		m.cliKnown = true
		m.cliInstalled = err == nil
		m.cliPath = bin
		m.cliVersion = version
		m.cliMu.Unlock()
		result := map[string]any{"success": true, "installed": err == nil, "verified": err == nil, "installSupported": m.installSupported(), "path": bin, "job": job, "version": version}
		if err != nil {
			result["error"] = err.Error()
		}
		writeJSON(w, 200, result)
		return
	}
	if path == "/cli/login" && r.Method == "GET" {
		bin, err := m.binary()
		if err != nil {
			writeJSON(w, 200, map[string]any{"success": false, "error": err.Error()})
			return
		}
		ctx, cancel := context.WithTimeout(r.Context(), 20*time.Second)
		defer cancel()
		out, e := runAgyCLI(ctx, bin, "login", "--status")
		account := parseAgyAccount(out)
		var exit *exec.ExitError
		signedOut := errors.As(e, &exit) && exit.ExitCode() == 1
		writeJSON(w, 200, map[string]any{"success": e == nil || signedOut, "signedIn": e == nil, "account": account})
		return
	}
	if r.Method != "POST" || (path != "/cli/install" && path != "/cli/update" && path != "/cli/login" && path != "/cli/logout") {
		writeJSON(w, 404, map[string]any{"success": false, "error": "unknown CLI operation"})
		return
	}
	account := path == "/cli/login" || path == "/cli/logout"
	if account {
		locked := m.accountGate.TryLock()
		if !locked || m.busy() {
			if locked {
				m.accountGate.Unlock()
			}
			writeJSON(w, 409, map[string]any{"success": false, "error": "Finish AGY replies before changing accounts"})
			return
		}
	}
	m.cliMu.Lock()
	if m.job.Running {
		m.cliMu.Unlock()
		if account {
			m.accountGate.Unlock()
		}
		writeJSON(w, 409, map[string]any{"success": false, "error": "CLI job in progress"})
		return
	}
	job := cliJob{ID: time.Now().UTC().Format(time.RFC3339Nano), Kind: path[len("/cli/"):], Running: true, ExitCode: -1}
	ctx, cancel := context.WithTimeout(context.Background(), 10*time.Minute)
	if job.Kind == "login" {
		m.cancelLogin = cancel
	}
	m.job = job
	m.cliMu.Unlock()
	if account {
		m.invalidateTurns()
		m.clearModelsCache()
	}
	go func() {
		if account {
			defer m.accountGate.Unlock()
		}
		m.runJob(ctx, cancel, job.Kind)
	}()
	writeJSON(w, 200, map[string]any{"success": true, "job": job})
}

func (m *Manager) runJob(ctx context.Context, cancel context.CancelFunc, kind string) {
	defer cancel()
	go func() {
		select {
		case <-m.done:
			cancel()
		case <-ctx.Done():
		}
	}()
	var err error
	var changed bool
	if kind == "login" || kind == "logout" {
		var bin string
		bin, err = m.binary()
		if err == nil {
			args := []string{kind}
			if kind == "login" {
				args = append(args, "--no-browser")
			}
			cmd := CommandContext(ctx, bin, args...)
			procgroup.HideConsole(cmd)
			if kind == "login" {
				output := &loginOutput{manager: m}
				cmd.Stdout = output
				cmd.Stderr = output
				m.cliMu.Lock()
				m.loginInput, err = cmd.StdinPipe()
				m.cliMu.Unlock()
			}
			if err == nil {
				err = cmd.Run()
			}
		}
		changed = err == nil
	} else {
		changed, err = runAgyInstallJob(ctx, m)
	}
	if err == nil && changed {
		m.usageMu.Lock()
		m.usageAt = time.Time{}
		m.usageMu.Unlock()
		// Retire the previous account or binary before reopening admission.
		m.Stop()
		// Old-account or old-binary catalogs must not survive the change.
		m.clearModelsCache()
	}
	m.cliMu.Lock()
	defer m.cliMu.Unlock()
	m.cancelLogin = nil
	m.loginSubmitting = false
	m.loginInput = nil
	m.job.Running = false
	m.job.URL = ""
	m.job.ExitCode = 0
	m.job.Message = ""
	if err != nil {
		m.job.ExitCode = 1
		m.job.Error = "AGY " + kind + " failed"
	} else if kind == "install" || kind == "update" {
		if changed {
			m.job.Message = "updated"
		} else {
			m.job.Message = "up_to_date"
		}
	}
}

var loginCode = regexp.MustCompile(`^[A-Za-z0-9._~+/=-]+$`)

// cachedBinaryPresent is a cheap polling check: the cached target still exists
// and, for a managed path, the current receipt still names its digest.
func cachedBinaryPresent(m *Manager, cached cachedVersion) bool {
	fi, err := os.Stat(cached.path)
	if err != nil || !fi.Mode().IsRegular() {
		return false
	}
	rel, err := filepath.Rel(m.storeDir(), cached.path)
	if err != nil || rel == ".." || strings.HasPrefix(rel, ".."+string(filepath.Separator)) {
		return true
	}
	receipt, err := os.ReadFile(filepath.Join(m.storeDir(), "current"))
	return err == nil && strings.EqualFold(strings.TrimSpace(string(receipt)), cached.digest)
}

// runAgyInstallJob is a variable so tests can fake install/update completion.
var runAgyInstallJob = func(ctx context.Context, m *Manager) (bool, error) {
	return m.install(ctx)
}

// Only surface the Google authorization link, never the rest of the login output.
var authLink = regexp.MustCompile(`(https://accounts[.]google[.]com/o/oauth2/[^\s\x1b]+)[\s\x1b]`)

type loginOutput struct {
	mu      sync.Mutex
	manager *Manager
	tail    []byte
}

func (o *loginOutput) Write(p []byte) (int, error) {
	o.mu.Lock()
	defer o.mu.Unlock()
	o.tail = append(o.tail, p...)
	if len(o.tail) > 16384 {
		o.tail = o.tail[len(o.tail)-16384:]
	}
	if match := authLink.FindSubmatch(o.tail); match != nil {
		o.tail = nil
		o.manager.cliMu.Lock()
		o.manager.job.URL = string(match[1])
		o.manager.cliMu.Unlock()
	}
	return len(p), nil
}
