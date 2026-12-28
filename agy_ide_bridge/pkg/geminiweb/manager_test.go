package geminiweb

import (
	"bufio"
	"encoding/json"
	"fmt"
	"io"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"slices"
	"strings"
	"sync"
	"sync/atomic"
	"testing"
	"time"
)

type fixture struct {
	forced atomic.Bool
	*Manager
	online        atomic.Bool
	starts, stops atomic.Int32
	timers        chan func()
	finish        chan struct{}
}

func setup(t *testing.T) *fixture {
	f := &fixture{timers: make(chan func(), 32), finish: make(chan struct{})}
	s := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if !f.online.Load() {
			w.WriteHeader(503)
			return
		}
		switch r.URL.Path {
		case "/health":
			return
		case "/events":
			w.Header().Set("Content-Type", "text/event-stream")
			fmt.Fprint(w, "data: hello\n\n")
			w.(http.Flusher).Flush()
			select {
			case <-f.finish:
			case <-r.Context().Done():
			}
		default:
			fmt.Fprint(w, r.RequestURI+" "+r.Header.Get("X-Test"))
		}
	}))
	t.Cleanup(s.Close)
	home := t.TempDir()
	write := func(path, data string) {
		t.Helper()
		if err := os.MkdirAll(filepath.Dir(path), 0700); err != nil {
			t.Fatal(err)
		}
		if err := os.WriteFile(path, []byte(data), 0600); err != nil {
			t.Fatal(err)
		}
	}
	write(filepath.Join(home, ".config", "gemini-web-api.env"), "# ignored=x\n\n GEMINI_API_HOST = '127.0.0.1'\nGEMINI_API_PORT=\""+strings.Split(s.URL, ":")[2]+"\"\nTEST_VALUE='a=b'\n")
	f.Manager = NewManager(home)
	if f.target != s.URL || !slices.Contains(f.env, "TEST_VALUE=a=b") {
		t.Fatal("env parsing")
	}
	write(f.python(), "")
	write(filepath.Join(f.appDir, "main.py"), "")
	f.start = func() (*child, error) {
		f.starts.Add(1)
		f.online.Store(true)
		done := make(chan struct{})
		return &child{done, func(force bool) {
			f.forced.Store(force)
			f.stops.Add(1)
			f.online.Store(false)
			close(done)
		}}, nil
	}
	f.after = func(d time.Duration, cb func()) *time.Timer {
		if d != 15*time.Minute {
			t.Error("wrong timeout")
		}
		f.timers <- cb
		timer := time.NewTimer(time.Hour)
		timer.Stop()
		return timer
	}
	return f
}

func (f *fixture) request(method, path string) *httptest.ResponseRecorder {
	w := httptest.NewRecorder()
	r := httptest.NewRequest(method, prefix+path, nil)
	r.Header.Set("X-Test", "ok")
	f.ServeHTTP(w, r)
	return w
}

func TestStatusAndMissingVenv(t *testing.T) {
	f := setup(t)
	var status map[string]any
	w := f.request("GET", "/status")
	if json.Unmarshal(w.Body.Bytes(), &status) != nil || status["installed"] != true || status["running"] != false || status["managed"] != false || status["target"] != f.target || status["idle_timeout_seconds"] != float64(900) || f.starts.Load() != 0 {
		t.Fatal("unexpected status")
	}
	if err := os.Remove(f.python()); err != nil {
		t.Fatal(err)
	}
	w = f.request("GET", "/models")
	if w.Code != 503 || !json.Valid(w.Body.Bytes()) || f.starts.Load() != 0 {
		t.Fatal("missing venv")
	}
}

func TestShutdownDuringStream(t *testing.T) {
	f := setup(t)
	front := httptest.NewServer(f)
	defer front.Close()
	defer close(f.finish)
	client := &http.Client{Timeout: 3 * time.Second}
	resp, err := client.Get(front.URL + prefix + "/events")
	if err != nil {
		t.Fatal(err)
	}
	defer resp.Body.Close()
	if resp.StatusCode != 200 {
		t.Fatal(resp.StatusCode)
	}
	f.Stop()
	if f.stops.Load() != 0 {
		t.Fatal("ordinary stop interrupted stream")
	}
	f.Shutdown()
	if !f.forced.Load() || f.stops.Load() != 1 || f.online.Load() {
		t.Fatal("shutdown did not force stop synchronously")
	}
	f.Shutdown()
	if f.request("GET", "/models").Code != 503 || f.starts.Load() != 1 || f.stops.Load() != 1 {
		t.Fatal("shutdown was not terminal")
	}
}

func TestAddressValidation(t *testing.T) {
	for _, tc := range []struct{ host, port, target string }{
		{"0.0.0.0", "65536", "127.0.0.1:8100"},
		{"example.org", "0", "127.0.0.1:8100"},
		{"localhost", "invalid", "localhost:8100"},
		{"::1", "65535", "[::1]:65535"},
		{"127.0.0.1", "1", "127.0.0.1:1"},
	} {
		home := t.TempDir()
		dir := filepath.Join(home, ".config")
		if err := os.Mkdir(dir, 0700); err != nil {
			t.Fatal(err)
		}
		data := "GEMINI_API_HOST=" + tc.host + "\nGEMINI_API_PORT=" + tc.port
		if err := os.WriteFile(filepath.Join(dir, "gemini-web-api.env"), []byte(data), 0600); err != nil {
			t.Fatal(err)
		}
		m := NewManager(home)
		if m.target != "http://"+tc.target {
			t.Errorf("expected %s", tc.target)
		}
	}
}

func TestConcurrentStartAndStop(t *testing.T) {
	f := setup(t)
	gate := make(chan struct{})
	var wg sync.WaitGroup
	for range 12 {
		wg.Go(func() {
			<-gate
			w := f.request("GET", "/models?q=a%2Bb&n=2")
			if w.Code != 200 || w.Body.String() != "/models?q=a%2Bb&n=2 ok" {
				t.Error("proxy mismatch")
			}
		})
	}
	close(gate)
	wg.Wait()
	if f.starts.Load() != 1 {
		t.Error("expected one start")
	}
	w := f.request("POST", "/stop")
	if strings.TrimSpace(w.Body.String()) != "{\"stopped\":true}" || f.stops.Load() != 1 {
		t.Error("stop failed")
	}
}

func TestExternal(t *testing.T) {
	f := setup(t)
	f.online.Store(true)
	if f.request("GET", "/models").Code != 200 {
		t.Fatal("external proxy")
	}
	f.Stop()
	if len(f.timers) != 0 || f.starts.Load() != 0 || f.stops.Load() != 0 {
		t.Fatal("external lifecycle changed")
	}
}

func TestStreamIdle(t *testing.T) {
	f := setup(t)
	if f.request("GET", "/models").Code != 200 {
		t.Fatal("startup")
	}
	stale := <-f.timers
	front := httptest.NewServer(f)
	defer front.Close()
	client := &http.Client{Timeout: 3 * time.Second}
	resp, err := client.Get(front.URL + prefix + "/events")
	if err != nil {
		t.Fatal(err)
	}
	defer resp.Body.Close()
	line, err := bufio.NewReader(resp.Body).ReadString('\n')
	if err != nil || line != "data: hello\n" {
		t.Fatal("first event did not flush")
	}
	stale()
	f.request("GET", "/models")
	if len(f.timers) != 0 || f.stops.Load() != 0 {
		t.Fatal("idle during stream")
	}
	close(f.finish)
	if _, err = io.Copy(io.Discard, resp.Body); err != nil {
		t.Fatal(err)
	}
	select {
	case fire := <-f.timers:
		stale()
		if f.stops.Load() != 0 {
			t.Fatal("stale timer")
		}
		fire()
		if f.stops.Load() != 1 {
			t.Fatal("idle stop")
		}
	case <-time.After(time.Second):
		t.Fatal("missing idle timer")
	}
}
