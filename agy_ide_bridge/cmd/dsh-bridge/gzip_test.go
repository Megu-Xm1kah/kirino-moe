package main

import (
	"bufio"
	"compress/gzip"
	"fmt"
	"io"
	"net"
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"
	"time"
)

// gzipTestServer runs h behind the gzip middleware.
func gzipTestServer(t *testing.T, h http.Handler) *httptest.Server {
	t.Helper()
	s := httptest.NewServer(gzipMiddleware(h))
	t.Cleanup(s.Close)
	return s
}

// getRaw sends req without the transport's own transparent gzip (so the headers and
// body the server sent are visible as they are).
func getRaw(t *testing.T, req *http.Request) *http.Response {
	t.Helper()
	resp, err := (&http.Client{Transport: &http.Transport{DisableCompression: true}}).Do(req)
	if err != nil {
		t.Fatalf("request failed: %v", err)
	}
	t.Cleanup(func() { _ = resp.Body.Close() })
	return resp
}

func gunzip(t *testing.T, body io.Reader) string {
	t.Helper()
	zr, err := gzip.NewReader(body)
	if err != nil {
		t.Fatalf("body is not gzip: %v", err)
	}
	defer zr.Close()
	b, err := io.ReadAll(zr)
	if err != nil {
		t.Fatalf("reading gzip body: %v", err)
	}
	return string(b)
}

func TestGzipJSONResponse(t *testing.T) {
	const body = `{"ok":true,"message":"hello"}`
	srv := gzipTestServer(t, http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		w.Header().Set("Content-Type", "application/json")
		_, _ = io.WriteString(w, body)
	}))
	req, _ := http.NewRequest(http.MethodGet, srv.URL, nil)
	req.Header.Set("Accept-Encoding", "gzip")
	resp := getRaw(t, req)

	if got := resp.Header.Get("Content-Encoding"); got != "gzip" {
		t.Fatalf("Content-Encoding = %q, want gzip", got)
	}
	if got := resp.Header.Get("Vary"); !strings.Contains(got, "Accept-Encoding") {
		t.Errorf("Vary = %q, want it to name Accept-Encoding", got)
	}
	if got := gunzip(t, resp.Body); got != body {
		t.Errorf("body = %q, want %q", got, body)
	}
}

func TestGzipPlainWithoutAcceptEncoding(t *testing.T) {
	const body = `{"ok":true}`
	srv := gzipTestServer(t, http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		w.Header().Set("Content-Type", "application/json")
		_, _ = io.WriteString(w, body)
	}))
	req, _ := http.NewRequest(http.MethodGet, srv.URL, nil)
	resp := getRaw(t, req)

	if got := resp.Header.Get("Content-Encoding"); got != "" {
		t.Fatalf("Content-Encoding = %q, want none", got)
	}
	// a client that does not accept gzip still gets Vary, so caches keep the two answers apart
	if got := resp.Header.Get("Vary"); !strings.Contains(got, "Accept-Encoding") {
		t.Errorf("Vary = %q, want Accept-Encoding even without gzip", got)
	}
	b, _ := io.ReadAll(resp.Body)
	if string(b) != body {
		t.Errorf("body = %q, want %q", b, body)
	}
}

func TestGzipFlusherPreserved(t *testing.T) {
	srv := gzipTestServer(t, http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		f, ok := w.(http.Flusher)
		if !ok {
			t.Error("the response writer lost http.Flusher")
			return
		}
		w.Header().Set("Content-Type", "text/plain; charset=utf-8")
		_, _ = io.WriteString(w, "first")
		f.Flush()
		_, _ = io.WriteString(w, "second")
	}))
	req, _ := http.NewRequest(http.MethodGet, srv.URL, nil)
	req.Header.Set("Accept-Encoding", "gzip")
	resp := getRaw(t, req)

	if got := resp.Header.Get("Content-Encoding"); got != "gzip" {
		t.Fatalf("Content-Encoding = %q, want gzip (text is compressed)", got)
	}
	if got := gunzip(t, resp.Body); got != "firstsecond" {
		t.Errorf("body = %q, want firstsecond", got)
	}
}

func TestGzipSSEPassthrough(t *testing.T) {
	srv := gzipTestServer(t, http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		f, ok := w.(http.Flusher)
		if !ok {
			t.Error("the response writer lost http.Flusher")
			return
		}
		w.Header().Set("Content-Type", "text/event-stream")
		_, _ = io.WriteString(w, "data: one\n\n")
		f.Flush()
	}))
	req, _ := http.NewRequest(http.MethodGet, srv.URL, nil)
	req.Header.Set("Accept-Encoding", "gzip")
	req.Header.Set("Accept", "text/event-stream")
	resp := getRaw(t, req)

	if got := resp.Header.Get("Content-Encoding"); got != "" {
		t.Fatalf("Content-Encoding = %q, want none for an event stream", got)
	}
	b, _ := io.ReadAll(resp.Body)
	if string(b) != "data: one\n\n" {
		t.Errorf("body = %q, want the streamed event", b)
	}
}

func TestGzipWebSocketUpgradePreserved(t *testing.T) {
	done := make(chan error, 1)
	srv := gzipTestServer(t, http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if r.Header.Get("Upgrade") != "websocket" {
			done <- fmt.Errorf("handler did not see the upgrade")
			return
		}
		hj, ok := w.(http.Hijacker)
		if !ok {
			done <- fmt.Errorf("the response writer lost http.Hijacker")
			return
		}
		conn, buf, err := hj.Hijack()
		if err != nil {
			done <- err
			return
		}
		defer conn.Close()
		_, _ = buf.WriteString("HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\n\r\n")
		_ = buf.Flush()
		done <- nil
	}))

	addr := strings.TrimPrefix(srv.URL, "http://")
	conn, err := net.Dial("tcp", addr)
	if err != nil {
		t.Fatalf("dial: %v", err)
	}
	defer conn.Close()
	_, _ = fmt.Fprintf(conn, "GET / HTTP/1.1\r\nHost: %s\r\nConnection: Upgrade\r\nUpgrade: websocket\r\nAccept-Encoding: gzip\r\n\r\n", addr)
	br := bufio.NewReader(conn)
	status, err := br.ReadString('\n')
	if err != nil {
		t.Fatalf("reading the answer: %v", err)
	}
	if !strings.Contains(status, "101") {
		t.Fatalf("status line = %q, want a 101 upgrade", status)
	}
	for {
		line, err := br.ReadString('\n')
		if err != nil || line == "\r\n" {
			break
		}
		if strings.Contains(strings.ToLower(line), "content-encoding") {
			t.Errorf("an upgrade answer must not be gzipped, got header %q", line)
		}
	}
	select {
	case err := <-done:
		if err != nil {
			t.Fatal(err)
		}
	case <-time.After(5 * time.Second):
		t.Fatal("the upgrade handler did not finish")
	}
}

func TestAcceptsGzipQValues(t *testing.T) {
	cases := map[string]bool{
		"gzip":         true,
		"GZIP":         true,
		"gzip;q=0.5":   true,
		"gzip; q=1":    true,
		"br, gzip":     true,
		"gzip;q=0":     false,
		"gzip;q=0.0":   false,
		"gzip;q=0.00":  false,
		"gzip;q=0.000": false,
		"br":           false,
	}
	for enc, want := range cases {
		r := httptest.NewRequest(http.MethodGet, "/", nil)
		if enc != "" {
			r.Header.Set("Accept-Encoding", enc)
		}
		if got := acceptsGzip(r); got != want {
			t.Errorf("acceptsGzip(%q) = %v, want %v", enc, got, want)
		}
	}
}

// A response with a compressible type but no body must stay plain (and still Vary).
func TestGzipEmptyResponseIsPlain(t *testing.T) {
	srv := gzipTestServer(t, http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		w.Header().Set("Content-Type", "application/json")
		w.WriteHeader(http.StatusOK)
	}))
	req, _ := http.NewRequest(http.MethodGet, srv.URL, nil)
	req.Header.Set("Accept-Encoding", "gzip")
	resp := getRaw(t, req)

	if got := resp.Header.Get("Content-Encoding"); got != "" {
		t.Fatalf("Content-Encoding = %q, want none for an empty body", got)
	}
	if got := resp.Header.Get("Vary"); !strings.Contains(got, "Accept-Encoding") {
		t.Errorf("Vary = %q, want Accept-Encoding", got)
	}
	b, _ := io.ReadAll(resp.Body)
	if len(b) != 0 {
		t.Errorf("body = %q, want empty", b)
	}
}

func TestGzipSkipsHeadAndBodylessStatuses(t *testing.T) {
	t.Run("HEAD", func(t *testing.T) {
		srv := gzipTestServer(t, http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
			w.Header().Set("Content-Type", "application/json")
			_, _ = io.WriteString(w, `{"ok":true}`)
		}))
		req, _ := http.NewRequest(http.MethodHead, srv.URL, nil)
		req.Header.Set("Accept-Encoding", "gzip")
		resp := getRaw(t, req)
		if got := resp.Header.Get("Content-Encoding"); got != "" {
			t.Fatalf("HEAD Content-Encoding = %q, want none", got)
		}
		if got := resp.Header.Get("Vary"); !strings.Contains(got, "Accept-Encoding") {
			t.Errorf("HEAD Vary = %q, want Accept-Encoding", got)
		}
	})

	for _, code := range []int{http.StatusNoContent, http.StatusNotModified, http.StatusPartialContent} {
		t.Run(fmt.Sprintf("status %d", code), func(t *testing.T) {
			srv := gzipTestServer(t, http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
				w.Header().Set("Content-Type", "application/json")
				w.WriteHeader(code)
				if code == http.StatusPartialContent {
					_, _ = io.WriteString(w, `{"part":true}`)
				}
			}))
			req, _ := http.NewRequest(http.MethodGet, srv.URL, nil)
			req.Header.Set("Accept-Encoding", "gzip")
			resp := getRaw(t, req)
			if got := resp.Header.Get("Content-Encoding"); got != "" {
				t.Fatalf("status %d Content-Encoding = %q, want none", code, got)
			}
			if code == http.StatusPartialContent {
				b, _ := io.ReadAll(resp.Body)
				if string(b) != `{"part":true}` {
					t.Errorf("body = %q, want the plain partial body", b)
				}
			}
		})
	}
}

func TestGzipSkipsAnAlreadyEncodedBody(t *testing.T) {
	const body = "already encoded"
	srv := gzipTestServer(t, http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		w.Header().Set("Content-Type", "text/plain")
		w.Header().Set("Content-Encoding", "br")
		_, _ = io.WriteString(w, body)
	}))
	req, _ := http.NewRequest(http.MethodGet, srv.URL, nil)
	req.Header.Set("Accept-Encoding", "gzip")
	resp := getRaw(t, req)

	if got := resp.Header.Get("Content-Encoding"); got != "br" {
		t.Fatalf("Content-Encoding = %q, want the handler's br", got)
	}
	b, _ := io.ReadAll(resp.Body)
	if string(b) != body {
		t.Errorf("body = %q, want %q", b, body)
	}
}
