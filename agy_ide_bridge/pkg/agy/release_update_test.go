package agy

import (
	"archive/tar"
	"bytes"
	"compress/gzip"
	"context"
	"crypto/sha512"
	"encoding/hex"
	"errors"
	"fmt"
	"io"
	"net/http/httptest"
	"os"
	"path/filepath"
	"strings"
	"testing"
)

func testReleaseArchive(t *testing.T, binary string) ([]byte, string) {
	t.Helper()
	var data bytes.Buffer
	gz := gzip.NewWriter(&data)
	tw := tar.NewWriter(gz)
	if err := tw.WriteHeader(&tar.Header{Name: "antigravity", Size: int64(len(binary)), Typeflag: tar.TypeReg}); err != nil {
		t.Fatal(err)
	}
	if _, err := tw.Write([]byte(binary)); err != nil {
		t.Fatal(err)
	}
	if err := tw.Close(); err != nil {
		t.Fatal(err)
	}
	if err := gz.Close(); err != nil {
		t.Fatal(err)
	}
	sum := sha512.Sum512(data.Bytes())
	return data.Bytes(), hex.EncodeToString(sum[:])
}

func TestInstallSkipsArchiveWhenVersionMatches(t *testing.T) {
	t.Setenv("AGY_SHA512", "")
	m := NewManager(t.TempDir(), t.TempDir(), "")
	if err := os.MkdirAll(m.storeDir(), 0700); err != nil {
		t.Fatal(err)
	}
	current := strings.Repeat("a", 128)
	if err := os.WriteFile(filepath.Join(m.storeDir(), "current"), []byte(current), 0600); err != nil {
		t.Fatal(err)
	}
	installedPath := filepath.Join(m.storeDir(), current, "agy")
	m.version = cachedVersion{path: installedPath, digest: current, version: "1.6.7"}
	manifestURL := manifestBase + releasePlatform() + ".json"
	archiveURL := "https://storage.googleapis.com/antigravity-public/antigravity-cli/test.tar.gz"
	archiveCalls := 0
	oldGET := releaseGET
	releaseGET = func(_ context.Context, url string) (io.ReadCloser, error) {
		if url == manifestURL {
			return io.NopCloser(strings.NewReader(fmt.Sprintf(
				`{"version":"1.6.7","URL":%q,"SHA512":%q}`, archiveURL, strings.Repeat("c", 128)))), nil
		}
		archiveCalls++
		return nil, errors.New("archive must not be downloaded when current")
	}
	t.Cleanup(func() { releaseGET = oldGET })

	changed, err := m.install(context.Background())
	if err != nil || changed || archiveCalls != 0 {
		t.Fatalf("install current = changed %v, err %v, archive calls %d", changed, err, archiveCalls)
	}
}

func TestInstallDownloadsWhenInstalledVersionDiffers(t *testing.T) {
	t.Setenv("AGY_SHA512", "")
	m := NewManager(t.TempDir(), t.TempDir(), "")
	if err := os.MkdirAll(m.storeDir(), 0700); err != nil {
		t.Fatal(err)
	}
	oldDigest := strings.Repeat("b", 128)
	if err := os.WriteFile(filepath.Join(m.storeDir(), "current"), []byte(oldDigest), 0600); err != nil {
		t.Fatal(err)
	}
	installedPath := filepath.Join(m.storeDir(), oldDigest, "agy")
	m.version = cachedVersion{path: installedPath, digest: oldDigest, version: "1.6.6"}
	archive, archiveDigest := testReleaseArchive(t, "newbinary")
	manifestURL := manifestBase + releasePlatform() + ".json"
	archiveURL := "https://storage.googleapis.com/antigravity-public/antigravity-cli/test.tar.gz"
	archiveCalls := 0
	oldGET := releaseGET
	releaseGET = func(_ context.Context, url string) (io.ReadCloser, error) {
		switch url {
		case manifestURL:
			return io.NopCloser(strings.NewReader(fmt.Sprintf(
				`{"version":"1.6.7","URL":%q,"SHA512":%q}`, archiveURL, archiveDigest))), nil
		case archiveURL:
			archiveCalls++
			return io.NopCloser(bytes.NewReader(archive)), nil
		default:
			return nil, errors.New("unexpected URL: " + url)
		}
	}
	t.Cleanup(func() { releaseGET = oldGET })

	changed, err := m.install(context.Background())
	if err != nil || !changed || archiveCalls != 1 {
		t.Fatalf("install changed = changed %v, err %v, archive calls %d", changed, err, archiveCalls)
	}
	sum := sha512.Sum512([]byte("newbinary"))
	binaryDigest := hex.EncodeToString(sum[:])
	receipt, err := os.ReadFile(filepath.Join(m.storeDir(), "current"))
	if err != nil || string(receipt) != binaryDigest {
		t.Fatalf("receipt = %q, %v, want %s", receipt, err, binaryDigest)
	}
	if data, err := os.ReadFile(filepath.Join(m.storeDir(), binaryDigest, "agy")); err != nil || string(data) != "newbinary" {
		t.Fatalf("installed binary = %q, %v", data, err)
	}
}

func TestInstallDoesNotNoOpUnsupportedExternalConfig(t *testing.T) {
	t.Setenv("AGY_SHA512", strings.Repeat("a", 128))
	m := NewManager(t.TempDir(), t.TempDir(), "")
	oldGET := releaseGET
	releaseGET = func(context.Context, string) (io.ReadCloser, error) {
		t.Fatal("unsupported install fetched the manifest")
		return nil, nil
	}
	t.Cleanup(func() { releaseGET = oldGET })
	changed, err := m.install(context.Background())
	if err == nil || changed {
		t.Fatalf("unsupported install = changed %v, err %v", changed, err)
	}
}

func TestRunJobUpToDateLeavesAGYAndCache(t *testing.T) {
	m, _ := newTestManager(t)
	ctx := context.Background()
	if _, err := m.Ensure(ctx); err != nil {
		t.Fatal(err)
	}
	m.rememberModels([]modelInfo{{ModelID: "cached-model", Name: "Cached Model"}}, "cached-model")
	oldInstall := runAgyInstallJob
	runAgyInstallJob = func(context.Context, *Manager) (bool, error) { return false, nil }
	t.Cleanup(func() { runAgyInstallJob = oldInstall })

	cancelCtx, cancel := context.WithCancel(ctx)
	m.runJob(cancelCtx, cancel, "update")
	if !m.Running() {
		t.Fatal("no-change update stopped AGY")
	}
	if models, current := m.AvailableModels(); len(models) != 1 || current != "cached-model" {
		t.Fatalf("no-change update cleared models: %+v %q", models, current)
	}
	if m.job.Message != "up_to_date" || m.job.ExitCode != 0 || m.job.Running {
		t.Fatalf("no-change update job = %+v", m.job)
	}
}

func TestRunJobLoginAndLogoutStillStopAndClearOnSuccess(t *testing.T) {
	t.Setenv("AGY_SHA512", "")
	script := filepath.Join(t.TempDir(), "agy")
	if err := os.WriteFile(script, []byte("#!/bin/sh\nexit 0\n"), 0700); err != nil {
		t.Fatal(err)
	}
	for _, kind := range []string{"login", "logout"} {
		t.Run(kind, func(t *testing.T) {
			m := NewManager(t.TempDir(), t.TempDir(), script)
			t.Cleanup(m.StopAll)
			m.rememberModels([]modelInfo{{ModelID: "cached-model", Name: "Cached Model"}}, "cached-model")
			cancelCtx, cancel := context.WithCancel(context.Background())
			m.runJob(cancelCtx, cancel, kind)
			if models, current := m.AvailableModels(); len(models) != 0 || current != "" {
				t.Fatalf("%s left models cache: %+v %q", kind, models, current)
			}
			if m.job.ExitCode != 0 || m.job.Error != "" || m.job.Message != "" {
				t.Fatalf("%s job = %+v", kind, m.job)
			}
		})
	}
}

func TestCliPollDuringRunningJobUsesCachedSnapshot(t *testing.T) {
	path := filepath.Join(t.TempDir(), "agy")
	if err := os.WriteFile(path, []byte("fixture"), 0700); err != nil {
		t.Fatal(err)
	}
	digest, err := fileDigest(path)
	if err != nil {
		t.Fatal(err)
	}
	t.Setenv("AGY_SHA512", digest)
	abs, err := filepath.Abs(path)
	if err != nil {
		t.Fatal(err)
	}
	m := NewManager(t.TempDir(), t.TempDir(), path)
	m.version = cachedVersion{path: abs, digest: digest, version: "1.2.3"}

	w := httptest.NewRecorder()
	m.ServeHTTP(w, httptest.NewRequest("GET", "/api/agy/cli", nil))
	if body := w.Body.String(); !strings.Contains(body, `"version":"1.2.3"`) || !strings.Contains(body, `"installed":true`) {
		t.Fatalf("initial GET /api/agy/cli = %s", body)
	}
	if err := os.Remove(path); err != nil {
		t.Fatal(err)
	}
	for _, kind := range []string{"update", "install"} {
		m.cliMu.Lock()
		m.job = cliJob{ID: "job-1", Kind: kind, Running: true, ExitCode: -1}
		m.cliMu.Unlock()
		w = httptest.NewRecorder()
		m.ServeHTTP(w, httptest.NewRequest("GET", "/api/agy/cli?id=job-1", nil))
		body := w.Body.String()
		if !strings.Contains(body, `"running":true`) || !strings.Contains(body, `"version":"1.2.3"`) ||
			!strings.Contains(body, `"installed":true`) || !strings.Contains(body, `"path":"`+abs+`"`) ||
			strings.Contains(body, `"error"`) {
			t.Fatalf("GET /api/agy/cli during running %s job = %s", kind, body)
		}
	}
}
