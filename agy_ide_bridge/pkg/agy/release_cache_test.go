package agy

import (
	"os"
	"path/filepath"
	"strings"
	"testing"
	"time"
)

const testUnverifiedError = "agy: unverified or modified executable left untouched. Install a verified release or set AGY_SHA512 from a trusted official executable"

func writeExecutableAt(t *testing.T, path, content string, mtime time.Time) {
	t.Helper()
	if err := os.WriteFile(path, []byte(content), 0700); err != nil {
		t.Fatal(err)
	}
	if err := os.Chtimes(path, mtime, mtime); err != nil {
		t.Fatal(err)
	}
}

func newDigestCacheManager(t *testing.T, path, want string) *Manager {
	t.Helper()
	t.Setenv("AGY_SHA512", want)
	return NewManager(t.TempDir(), t.TempDir(), path)
}

func TestResolveBinaryReusesCachedDigest(t *testing.T) {
	path := filepath.Join(t.TempDir(), "agy")
	stamp := time.Unix(1700000000, 0)
	writeExecutableAt(t, path, "first", stamp)
	want, err := fileDigest(path)
	if err != nil {
		t.Fatal(err)
	}
	m := newDigestCacheManager(t, path, want)
	var got string
	if bin, err := m.resolveBinary(&got); err != nil || got != want || bin != path {
		t.Fatalf("resolveBinary = %q, %q, %v", bin, got, err)
	}
	// Same size and mtime, different content: a cached answer proves no rehash.
	writeExecutableAt(t, path, "other", stamp)
	var again string
	if _, err := m.resolveBinary(&again); err != nil || again != want {
		t.Fatalf("cached resolveBinary = %q, %v, want old digest %s", again, err, want)
	}
}

func TestResolveBinaryInvalidatesOnMetadataChange(t *testing.T) {
	t.Run("mtime", func(t *testing.T) {
		path := filepath.Join(t.TempDir(), "agy")
		stamp := time.Unix(1700000000, 0)
		writeExecutableAt(t, path, "first", stamp)
		want, err := fileDigest(path)
		if err != nil {
			t.Fatal(err)
		}
		m := newDigestCacheManager(t, path, want)
		if _, err := m.resolveBinary(nil); err != nil {
			t.Fatal(err)
		}
		writeExecutableAt(t, path, "other", stamp.Add(time.Minute))
		newDigest, err := fileDigest(path)
		if err != nil {
			t.Fatal(err)
		}
		var got string
		if _, err := m.resolveBinary(&got); err == nil || err.Error() != testUnverifiedError {
			t.Fatalf("resolveBinary error = %v, want the unchanged verification error", err)
		}
		if got != newDigest || got == want {
			t.Fatalf("digest = %q, want fresh %q", got, newDigest)
		}
	})
	t.Run("size", func(t *testing.T) {
		path := filepath.Join(t.TempDir(), "agy")
		stamp := time.Unix(1700000000, 0)
		writeExecutableAt(t, path, "first", stamp)
		want, err := fileDigest(path)
		if err != nil {
			t.Fatal(err)
		}
		m := newDigestCacheManager(t, path, want)
		if _, err := m.resolveBinary(nil); err != nil {
			t.Fatal(err)
		}
		writeExecutableAt(t, path, "longer-content", stamp)
		newDigest, err := fileDigest(path)
		if err != nil {
			t.Fatal(err)
		}
		var got string
		if _, err := m.resolveBinary(&got); err == nil || err.Error() != testUnverifiedError {
			t.Fatalf("resolveBinary error = %v, want the unchanged verification error", err)
		}
		if got != newDigest || got == want {
			t.Fatalf("digest = %q, want fresh %q", got, newDigest)
		}
	})
}

func TestResolveBinaryExpiresDigestCache(t *testing.T) {
	path := filepath.Join(t.TempDir(), "agy")
	stamp := time.Unix(1700000000, 0)
	writeExecutableAt(t, path, "first", stamp)
	want, err := fileDigest(path)
	if err != nil {
		t.Fatal(err)
	}
	m := newDigestCacheManager(t, path, want)
	if _, err := m.resolveBinary(nil); err != nil {
		t.Fatal(err)
	}
	writeExecutableAt(t, path, "other", stamp)
	newDigest, err := fileDigest(path)
	if err != nil {
		t.Fatal(err)
	}
	m.digestMu.Lock()
	entry, ok := m.digestCache[path]
	if !ok {
		m.digestMu.Unlock()
		t.Fatal("digest was not cached")
	}
	entry.verifiedAt = time.Now().Add(-digestCacheTTL - time.Second)
	m.digestCache[path] = entry
	m.digestMu.Unlock()

	var got string
	if _, err := m.resolveBinary(&got); err == nil || err.Error() != testUnverifiedError {
		t.Fatalf("resolveBinary error = %v, want the unchanged verification error", err)
	}
	if got != newDigest || got == want {
		t.Fatalf("digest = %q, want fresh %q after TTL expiry", got, newDigest)
	}
}

func TestResolveBinaryVerificationFailureUnchanged(t *testing.T) {
	path := filepath.Join(t.TempDir(), "agy")
	writeExecutableAt(t, path, "first", time.Unix(1700000000, 0))
	actual, err := fileDigest(path)
	if err != nil {
		t.Fatal(err)
	}
	wrong := strings.Repeat("0", 128)
	if wrong == actual {
		t.Fatal("unexpected digest collision")
	}
	m := newDigestCacheManager(t, path, wrong)
	var got string
	if _, err := m.resolveBinary(&got); err == nil || err.Error() != testUnverifiedError {
		t.Fatalf("resolveBinary error = %v, want the unchanged verification error", err)
	}
	if got != actual {
		t.Fatalf("digest = %q, want the computed %q", got, actual)
	}
	// A subsequent matching pin works on the same cached file.
	t.Setenv("AGY_SHA512", actual)
	if _, err := m.resolveBinary(&got); err != nil || got != actual {
		t.Fatalf("resolveBinary with corrected pin = %q, %v", got, err)
	}
}

func TestResolveBinaryDoesNotCacheErrors(t *testing.T) {
	path := filepath.Join(t.TempDir(), "agy")
	if err := os.WriteFile(path, []byte("fixture"), 0600); err != nil {
		t.Fatal(err)
	}
	m := newDigestCacheManager(t, path, strings.Repeat("a", 128))
	if _, err := m.resolveBinary(nil); err == nil || err.Error() != "agy: expected a regular executable" {
		t.Fatalf("resolveBinary error = %v, want the executable error", err)
	}
	if err := os.Chmod(path, 0700); err != nil {
		t.Fatal(err)
	}
	actual, err := fileDigest(path)
	if err != nil {
		t.Fatal(err)
	}
	t.Setenv("AGY_SHA512", actual)
	if _, err := m.resolveBinary(nil); err != nil {
		t.Fatalf("resolveBinary after fixing the executable = %v", err)
	}
}
