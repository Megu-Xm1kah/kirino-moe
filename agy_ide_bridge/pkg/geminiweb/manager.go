package geminiweb

import (
	"bufio"
	"context"
	"encoding/json"
	"net"
	"net/http"
	"net/http/httputil"
	"net/url"
	"os"
	"os/exec"
	"path/filepath"
	"strconv"
	"strings"
	"sync"
	"time"

	"gemini-server/pkg/procgroup"
)

const prefix = "/api/gemini-web"

type child struct {
	done chan struct{}
	stop func(force bool)
}

type Manager struct {
	appDir, target string
	env            []string
	idleTimeout    time.Duration
	start          func() (*child, error)
	after          func(time.Duration, func()) *time.Timer
	proxy          http.Handler

	mu       sync.Mutex
	process  *child
	inFlight int
	pending  bool
	closed   bool
	timer    *time.Timer
}

func NewManager(home string) *Manager {
	m := &Manager{appDir: filepath.Join(home, "projects", "gemini-web-api"), idleTimeout: 15 * time.Minute, after: time.AfterFunc, env: os.Environ()}
	host, port := "127.0.0.1", "8100"
	if f, err := os.Open(filepath.Join(home, ".config", "gemini-web-api.env")); err == nil {
		defer f.Close()
		scanner := bufio.NewScanner(f)
		for scanner.Scan() {
			line := strings.TrimSpace(scanner.Text())
			k, v, ok := strings.Cut(line, "=")
			k = strings.TrimSpace(k)
			if !ok || k == "" || strings.HasPrefix(k, "#") {
				continue
			}
			v = strings.TrimSpace(v)
			if len(v) >= 2 && (v[0] == '"' || v[0] == 39) && v[len(v)-1] == v[0] {
				v = v[1 : len(v)-1]
			}
			switch k {
			case "GEMINI_API_HOST":
				if v != "127.0.0.1" && v != "localhost" && v != "::1" {
					v = "127.0.0.1"
				}
				host = v
			case "GEMINI_API_PORT":
				if n, err := strconv.ParseUint(v, 10, 16); err != nil || n == 0 {
					v = "8100"
				} else {
					v = strconv.Itoa(int(n))
				}
				port = v
			default:
				m.env = append(m.env, k+"="+v)
			}
		}
	}
	m.env = append(m.env, "GEMINI_API_HOST="+host, "GEMINI_API_PORT="+port)
	u := &url.URL{Scheme: "http", Host: net.JoinHostPort(host, port)}
	m.target = u.String()
	m.start = m.spawn
	p := httputil.NewSingleHostReverseProxy(u)
	p.FlushInterval = -1
	p.ErrorHandler = func(w http.ResponseWriter, _ *http.Request, _ error) { unavailable(w) }
	m.proxy = http.StripPrefix(prefix, p)
	return m
}

func (m *Manager) python() string { return filepath.Join(m.appDir, ".venv", "bin", "python") }
func (m *Manager) installed() bool {
	for _, path := range []string{m.python(), filepath.Join(m.appDir, "main.py")} {
		if info, err := os.Stat(path); err != nil || !info.Mode().IsRegular() {
			return false
		}
	}
	return true
}

func (m *Manager) spawn() (*child, error) {
	cmd := exec.Command(m.python(), "main.py")
	cmd.Dir, cmd.Env = m.appDir, m.env
	procgroup.Setup(cmd)
	if err := cmd.Start(); err != nil {
		return nil, err
	}
	done := make(chan struct{})
	go func() { _ = cmd.Wait(); close(done) }()
	return &child{done, func(force bool) {
		procgroup.Terminate(cmd.Process.Pid, force)
		select {
		case <-done:
		case <-time.After(3 * time.Second):
			procgroup.Terminate(cmd.Process.Pid, true)
			<-done
		}
	}}, nil
}

var probe = http.Client{Timeout: time.Second, CheckRedirect: func(*http.Request, []*http.Request) error { return http.ErrUseLastResponse }}

func (m *Manager) healthy(ctx context.Context) bool {
	req, err := http.NewRequestWithContext(ctx, "GET", m.target+"/health", nil)
	if err != nil {
		return false
	}
	resp, err := probe.Do(req)
	if err != nil {
		return false
	}
	resp.Body.Close()
	return resp.StatusCode == 200
}

// All lifecycle transitions run under mu. Never hold it while streaming.
func (m *Manager) reap() {
	if m.process != nil {
		select {
		case <-m.process.done:
			m.process = nil
			m.pending = false
		default:
		}
	}
}

func (m *Manager) acquire() bool {
	m.mu.Lock()
	defer m.mu.Unlock()
	m.reap()
	if m.closed || m.pending {
		return false
	}
	if m.process == nil && !m.healthy(context.Background()) {
		if !m.installed() {
			return false
		}
		c, err := m.start()
		if err != nil {
			return false
		}
		m.process = c
		ctx, cancel := context.WithTimeout(context.Background(), 20*time.Second)
		defer cancel()
		for !m.healthy(ctx) {
			select {
			case <-c.done:
				m.process = nil
				return false
			case <-ctx.Done():
				m.stopLocked()
				return false
			case <-time.After(100 * time.Millisecond):
			}
		}
	}
	if m.timer != nil {
		m.timer.Stop()
		m.timer = nil
	}
	m.inFlight++
	return true
}

func (m *Manager) release() {
	m.mu.Lock()
	defer m.mu.Unlock()
	m.inFlight--
	if m.inFlight != 0 || m.process == nil {
		return
	}
	if m.pending {
		m.stopLocked()
		return
	}
	var timer *time.Timer
	timer = m.after(m.idleTimeout, func() {
		m.mu.Lock()
		defer m.mu.Unlock()
		if m.timer == timer && m.inFlight == 0 {
			m.stopLocked()
		}
	})
	m.timer = timer
}

func (m *Manager) stopLocked() {
	if m.timer != nil {
		m.timer.Stop()
		m.timer = nil
	}
	m.reap()
	if m.process == nil {
		return
	}
	if !m.closed && m.inFlight > 0 {
		m.pending = true
		return
	}
	m.process.stop(m.closed)
	m.process = nil
	m.pending = false
}

// Shutdown permanently disables startup and force-stops any managed process.
func (m *Manager) Shutdown() {
	m.mu.Lock()
	defer m.mu.Unlock()
	m.closed = true
	m.stopLocked()
}

func (m *Manager) Stop() {
	m.mu.Lock()
	defer m.mu.Unlock()
	m.stopLocked()
}

func unavailable(w http.ResponseWriter) {
	w.Header().Set("Content-Type", "application/json")
	w.WriteHeader(http.StatusServiceUnavailable)
	_ = json.NewEncoder(w).Encode(map[string]string{"error": "Gemini Web API unavailable"})
}

func (m *Manager) ServeHTTP(w http.ResponseWriter, r *http.Request) {
	switch {
	case r.Method == "GET" && r.URL.Path == prefix+"/status":
		m.mu.Lock()
		m.reap()
		managed := m.process != nil
		m.mu.Unlock()
		w.Header().Set("Content-Type", "application/json")
		_ = json.NewEncoder(w).Encode(map[string]any{"installed": m.installed(), "running": m.healthy(r.Context()), "managed": managed, "target": m.target, "idle_timeout_seconds": int(m.idleTimeout.Seconds())})
	case r.Method == "POST" && r.URL.Path == prefix+"/stop":
		m.Stop()
		w.Header().Set("Content-Type", "application/json")
		_ = json.NewEncoder(w).Encode(map[string]bool{"stopped": true})
	default:
		if !m.acquire() {
			unavailable(w)
			return
		}
		defer m.release()
		m.proxy.ServeHTTP(w, r)
	}
}
