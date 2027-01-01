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

type releaseFixture struct {
	version       string
	archive       []byte
	archiveDigest string
	archiveURL    string
	manifestURL   string
	archiveCalls  int
}

func newReleaseFixture(t *testing.T, version, binary string) *releaseFixture {
	t.Helper()
	archive, digest := testReleaseArchive(t, binary)
	f := &releaseFixture{
		version: version, archive: archive, archiveDigest: digest,
		manifestURL: manifestBase + releasePlatform() + ".json",
		archiveURL:  "https://storage.googleapis.com/antigravity-public/antigravity-cli/test.tar.gz",
	}
	oldGET := releaseGET
	releaseGET = func(_ context.Context, url string) (io.ReadCloser, error) {
		switch url {
		case f.manifestURL:
			return io.NopCloser(strings.NewReader(fmt.Sprintf(
				`{"version":%q,"URL":%q,"SHA512":%q}`, f.version, f.archiveURL, f.archiveDigest))), nil
		case f.archiveURL:
			f.archiveCalls++
			return io.NopCloser(bytes.NewReader(f.archive)), nil
		default:
			return nil, errors.New("unexpected URL: " + url)
		}
	}
	t.Cleanup(func() { releaseGET = oldGET })
	return f
}

func releaseBinaryDigest(binary string) string {
	sum := sha512.Sum512([]byte(binary))
	return hex.EncodeToString(sum[:])
}

func TestInstallSkipsArchiveWhenReleaseCurrent(t *testing.T) {
	t.Setenv("AGY_SHA512", "")
	m := NewManager(t.TempDir(), t.TempDir(), "")
	f := newReleaseFixture(t, "1.6.7", "binary-v1")

	changed, err := m.install(context.Background())
	if err != nil || !changed || f.archiveCalls != 1 {
		t.Fatalf("first install = changed %v, err %v, archive calls %d", changed, err, f.archiveCalls)
	}
	meta, ok := readReleaseMetadata(m.releaseMetadataPath())
	if !ok || meta.Version != "1.6.7" || meta.ArchiveSHA512 != f.archiveDigest ||
		meta.BinarySHA512 != releaseBinaryDigest("binary-v1") {
		t.Fatalf("release metadata = %+v, ok=%v", meta, ok)
	}
	if fi, err := os.Stat(m.releaseMetadataPath()); err != nil || fi.Mode().Perm() != 0600 {
		t.Fatalf("release metadata file = %v, %v", fi, err)
	}
	changed, err = m.install(context.Background())
	if err != nil || changed || f.archiveCalls != 1 {
		t.Fatalf("current install = changed %v, err %v, archive calls %d", changed, err, f.archiveCalls)
	}
}

func TestInstallDoesNotSkipBrokenManagedStore(t *testing.T) {
	t.Setenv("AGY_SHA512", "")
	tests := []struct {
		name   string
		broken func(t *testing.T, m *Manager, meta releaseMetadata)
		fail   bool
	}{
		{
			name: "missing binary",
			broken: func(t *testing.T, m *Manager, meta releaseMetadata) {
				if err := os.Remove(filepath.Join(m.storeDir(), meta.BinarySHA512, "agy")); err != nil {
					t.Fatal(err)
				}
			},
		},
		{
			name: "corrupt binary",
			broken: func(t *testing.T, m *Manager, meta releaseMetadata) {
				path := filepath.Join(m.storeDir(), meta.BinarySHA512, "agy")
				if err := os.WriteFile(path, []byte("tampered"), 0700); err != nil {
					t.Fatal(err)
				}
			},
			fail: true,
		},
		{
			name: "missing release metadata",
			broken: func(t *testing.T, m *Manager, meta releaseMetadata) {
				if err := os.Remove(m.releaseMetadataPath()); err != nil {
					t.Fatal(err)
				}
			},
		},
		{
			name: "missing receipt",
			broken: func(t *testing.T, m *Manager, meta releaseMetadata) {
				if err := os.Remove(filepath.Join(m.storeDir(), "current")); err != nil {
					t.Fatal(err)
				}
			},
		},
		{
			name: "invalid receipt",
			broken: func(t *testing.T, m *Manager, meta releaseMetadata) {
				if err := os.WriteFile(filepath.Join(m.storeDir(), "current"), []byte("not-a-digest"), 0600); err != nil {
					t.Fatal(err)
				}
			},
		},
	}
	for _, tc := range tests {
		t.Run(tc.name, func(t *testing.T) {
			m := NewManager(t.TempDir(), t.TempDir(), "")
			f := newReleaseFixture(t, "1.6.7", "binary-v1")
			if changed, err := m.install(context.Background()); err != nil || !changed {
				t.Fatalf("initial install = changed %v, err %v", changed, err)
			}
			meta, ok := readReleaseMetadata(m.releaseMetadataPath())
			if !ok {
				t.Fatal("initial install wrote no metadata")
			}
			tc.broken(t, m, meta)
			changed, err := m.install(context.Background())
			if f.archiveCalls != 2 {
				t.Fatalf("archive calls = %d, want re-download", f.archiveCalls)
			}
			if tc.fail {
				if err == nil || !strings.Contains(err.Error(), "modified") || changed {
					t.Fatalf("corrupt binary install = changed %v, err %v", changed, err)
				}
				return
			}
			if err != nil || !changed {
				t.Fatalf("repair install = changed %v, err %v", changed, err)
			}
			if _, ok := readReleaseMetadata(m.releaseMetadataPath()); !ok {
				t.Fatal("repair install did not rewrite metadata")
			}
		})
	}
}

func TestInstallUpdatesWhenVersionDiffers(t *testing.T) {
	t.Setenv("AGY_SHA512", "")
	m := NewManager(t.TempDir(), t.TempDir(), "")
	f := newReleaseFixture(t, "1.6.6", "binary-v1")
	if changed, err := m.install(context.Background()); err != nil || !changed {
		t.Fatalf("install 1.6.6 = changed %v, err %v", changed, err)
	}
	f.version = "1.6.7"
	f.archive, f.archiveDigest = testReleaseArchive(t, "binary-v2")
	changed, err := m.install(context.Background())
	if err != nil || !changed || f.archiveCalls != 2 {
		t.Fatalf("install 1.6.7 = changed %v, err %v, archive calls %d", changed, err, f.archiveCalls)
	}
	meta, ok := readReleaseMetadata(m.releaseMetadataPath())
	if !ok || meta.Version != "1.6.7" || meta.ArchiveSHA512 != f.archiveDigest ||
		meta.BinarySHA512 != releaseBinaryDigest("binary-v2") {
		t.Fatalf("updated metadata = %+v, ok=%v", meta, ok)
	}
	changed, err = m.install(context.Background())
	if err != nil || changed || f.archiveCalls != 2 {
		t.Fatalf("current 1.6.7 install = changed %v, err %v, archive calls %d", changed, err, f.archiveCalls)
	}
}

func TestInstallUpdatesWhenSameVersionHasNewArchiveDigest(t *testing.T) {
	t.Setenv("AGY_SHA512", "")
	m := NewManager(t.TempDir(), t.TempDir(), "")
	f := newReleaseFixture(t, "1.6.7", "binary-v1")
	if changed, err := m.install(context.Background()); err != nil || !changed {
		t.Fatalf("install v1 = changed %v, err %v", changed, err)
	}
	f.archive, f.archiveDigest = testReleaseArchive(t, "binary-v2")
	changed, err := m.install(context.Background())
	if err != nil || !changed || f.archiveCalls != 2 {
		t.Fatalf("install changed manifest = changed %v, err %v, archive calls %d", changed, err, f.archiveCalls)
	}
	meta, ok := readReleaseMetadata(m.releaseMetadataPath())
	if !ok || meta.ArchiveSHA512 != f.archiveDigest ||
		meta.BinarySHA512 != releaseBinaryDigest("binary-v2") {
		t.Fatalf("metadata after changed manifest = %+v, ok=%v", meta, ok)
	}
	changed, err = m.install(context.Background())
	if err != nil || changed || f.archiveCalls != 2 {
		t.Fatalf("repeat install = changed %v, err %v, archive calls %d", changed, err, f.archiveCalls)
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

func TestCliPollRunningJobUnknownSnapshotChecksManagedTarget(t *testing.T) {
	t.Setenv("AGY_SHA512", "")
	m := NewManager(t.TempDir(), t.TempDir(), "")
	digest := strings.Repeat("a", 128)
	target := filepath.Join(m.storeDir(), digest, "agy")
	m.version = cachedVersion{path: target, digest: digest, version: "9.9.9"}
	m.cliMu.Lock()
	m.job = cliJob{ID: "job-1", Kind: "update", Running: true, ExitCode: -1}
	m.cliMu.Unlock()
	get := func() string {
		w := httptest.NewRecorder()
		m.ServeHTTP(w, httptest.NewRequest("GET", "/api/agy/cli?id=job-1", nil))
		return w.Body.String()
	}
	if body := get(); strings.Contains(body, `"installed":true`) || strings.Contains(body, `"version":"9.9.9"`) {
		t.Fatalf("missing managed target reported installed: %s", body)
	}
	if err := os.MkdirAll(filepath.Dir(target), 0700); err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(target, []byte("fixture"), 0700); err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(filepath.Join(m.storeDir(), "current"), []byte(digest), 0600); err != nil {
		t.Fatal(err)
	}
	body := get()
	if !strings.Contains(body, `"installed":true`) || !strings.Contains(body, `"version":"9.9.9"`) ||
		!strings.Contains(body, `"path":"`+target+`"`) {
		t.Fatalf("present managed target not reported: %s", body)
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
