package agy

import (
	"context"
	"net/http"
	"regexp"
	"sync"
	"time"

	"gemini-server/pkg/procgroup"
)

type cliJob struct {
	Kind     string `json:"kind,omitempty"`
	Running  bool   `json:"running"`
	Error    string `json:"error,omitempty"`
	URL      string `json:"loginUrl,omitempty"`
	ExitCode int    `json:"exitCode"`
}

func (m *Manager) cli(w http.ResponseWriter, r *http.Request, path string) {
	if path == "/cli" && r.Method == "GET" {
		m.cliMu.Lock()
		job := m.job
		m.cliMu.Unlock()
		bin, err := m.binary()
		result := map[string]any{"success": true, "installed": err == nil, "verified": err == nil, "path": bin, "job": job, "version": ""}
		if err != nil {
			result["error"] = err.Error()
		} else {
			result["version"] = m.Version()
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
		writeJSON(w, 200, map[string]any{"success": e == nil, "signedIn": account != "", "account": account})
		return
	}
	if r.Method != "POST" || (path != "/cli/install" && path != "/cli/update" && path != "/cli/login") {
		writeJSON(w, 404, map[string]any{"success": false, "error": "unknown CLI operation"})
		return
	}
	m.cliMu.Lock()
	if m.job.Running {
		m.cliMu.Unlock()
		writeJSON(w, 409, map[string]any{"success": false, "error": "CLI job in progress"})
		return
	}
	job := cliJob{Kind: path[len("/cli/"):], Running: true, ExitCode: -1}
	m.job = job
	m.cliMu.Unlock()
	go m.runJob(job.Kind)
	writeJSON(w, 200, map[string]any{"success": true, "job": job})
}

func (m *Manager) runJob(kind string) {
	ctx, cancel := context.WithTimeout(context.Background(), 10*time.Minute)
	defer cancel()
	go func() {
		select {
		case <-m.done:
			cancel()
		case <-ctx.Done():
		}
	}()
	var err error
	if kind == "login" {
		var bin string
		bin, err = m.binary()
		if err == nil {
			cmd := CommandContext(ctx, bin, "login")

			procgroup.HideConsole(cmd)
			output := &loginOutput{manager: m}
			cmd.Stdout = output
			cmd.Stderr = output
			err = cmd.Run()
		}
	} else {
		err = m.install(ctx)
	}
	if err == nil {
		m.usageMu.Lock()
		m.usageAt = time.Time{}
		m.usageMu.Unlock()
		if !m.busy() {
			m.Stop()
		}
	}
	m.cliMu.Lock()
	defer m.cliMu.Unlock()
	m.job.Running = false
	m.job.URL = ""
	m.job.ExitCode = 0
	if err != nil {
		m.job.ExitCode = 1
		m.job.Error = err.Error()
	}
}

// Only surface the Google authorization link, never the rest of the login output.
var authLink = regexp.MustCompile("https://accounts[.]google[.]com/[^\\s\\x1b]+")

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
	if url := authLink.Find(o.tail); url != nil {
		o.manager.cliMu.Lock()
		o.manager.job.URL = string(url)
		o.manager.cliMu.Unlock()
	}
	return len(p), nil
}
