package agy

import (
	"archive/tar"
	"compress/gzip"
	"context"
	"crypto/sha512"
	"encoding/hex"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net/http"
	"net/url"
	"os"
	"path/filepath"
	"runtime"
	"strings"
)

// Install into a separate store. Never run, repair or overwrite a legacy installation.
func (m *Manager) storeDir() string { return filepath.Join(m.HomeDir, ".antigem_bridge", "agy-acp") }

func fileDigest(path string) (string, error) {
	fi, err := os.Stat(path)
	if err != nil {
		return "", err
	}
	if !fi.Mode().IsRegular() || runtime.GOOS != "windows" && fi.Mode().Perm()&0111 == 0 {
		return "", errors.New("agy: expected a regular executable")
	}
	f, err := os.Open(path)
	if err != nil {
		return "", err
	}
	defer f.Close()
	h := sha512.New()
	if _, err = io.Copy(h, f); err != nil {
		return "", err
	}
	return hex.EncodeToString(h.Sum(nil)), nil
}

// Binary gates all consumers including plugin and conversation commands.
func (m *Manager) Binary() (string, error) { return m.binary() }

// isDefaultLegacyBin reports whether BinPath is just the legacy default
// location (~/.local/bin/agy), as older launch commands pass it via --bin,
// rather than a deliberately chosen operator path.
func (m *Manager) isDefaultLegacyBin() bool {
	if m.BinPath == "" || m.HomeDir == "" {
		return false
	}
	p := m.BinPath
	if p == "~" || strings.HasPrefix(p, "~/") {
		p = filepath.Join(m.HomeDir, strings.TrimPrefix(p, "~"))
	}
	for _, name := range []string{"agy", "agy.exe"} {
		if filepath.Clean(p) == filepath.Clean(filepath.Join(m.HomeDir, ".local", "bin", name)) {
			return true
		}
	}
	return false
}

// explicitBin reports whether the operator deliberately configured a
// non-default executable (--agy-bin / AGY_BIN). Such a path is the trust
// root: it is used as configured (still hash-pinned when AGY_SHA512 is set),
// while auto-discovered binaries stay behind the fail-closed gate below.
func (m *Manager) explicitBin() bool {
	return m.BinPath != "" && !m.isDefaultLegacyBin()
}

func (m *Manager) binary() (string, error) {
	return m.resolveBinary(nil)
}

// Return the digest already computed during verification to status callers.
func (m *Manager) resolveBinary(digest *string) (string, error) {
	bin, err := m.discover()
	want := strings.TrimSpace(os.Getenv("AGY_SHA512"))
	// A managed receipt wins over auto-discovery and over the legacy default
	// --bin path (so the phone's managed install keeps working), but it must
	// not silently override a deliberately configured operator binary.
	if !m.explicitBin() && want == "" && m.HomeDir != "" {
		receipt, e := os.ReadFile(filepath.Join(m.storeDir(), "current"))
		if e == nil {
			want = strings.TrimSpace(string(receipt))
			if _, e = hex.DecodeString(want); e != nil || len(want) != 128 {
				return "", errors.New("agy: invalid release receipt")
			}
			bin, err = filepath.Join(m.storeDir(), want, "agy"), nil
		}
	}
	if err != nil {
		return "", err
	}
	path, e := filepath.Abs(bin)
	if e != nil {
		return "", e
	}
	got, e := fileDigest(path)
	if e != nil {
		return "", e
	}
	if digest != nil {
		*digest = got
	}
	if m.explicitBin() {
		if want == "" || strings.EqualFold(got, want) {
			return path, nil
		}
		return "", errors.New("agy: unverified or modified executable left untouched. Install a verified release or set AGY_SHA512 from a trusted official executable")
	}
	if want != "" && strings.EqualFold(got, want) {
		return path, nil
	}
	return "", errors.New("agy: unverified or modified executable left untouched. Install a verified release or set AGY_SHA512 from a trusted official executable")
}

// installSupported reports whether the in-bridge verified install can run on
// this configuration. Windows, externally pinned (AGY_SHA512) and
// operator-configured binaries are managed outside the bridge instead.
func (m *Manager) installSupported() bool {
	return m.HomeDir != "" && runtime.GOOS != "windows" && os.Getenv("AGY_SHA512") == "" && !m.explicitBin()
}

const manifestBase = "https://antigravity-cli-auto-updater-974169037036.us-central1.run.app/manifests/"

var releaseGET = func(ctx context.Context, url string) (io.ReadCloser, error) {
	req, err := http.NewRequestWithContext(ctx, "GET", url, nil)
	if err != nil {
		return nil, err
	}
	if req.URL.Scheme != "https" {
		return nil, errors.New("agy: expected HTTPS release URL")
	}
	// Keep redirects on the original host and within the allowed release paths.
	initialHost := req.URL.Host
	client := http.Client{CheckRedirect: func(r *http.Request, via []*http.Request) error {
		if !allowedReleaseURL(r.URL.String()) || !strings.EqualFold(r.URL.Host, initialHost) || len(via) > 5 {
			return errors.New("agy: invalid release redirect")
		}
		return nil
	}}
	resp, err := client.Do(req)
	if err != nil {
		return nil, err
	}
	if resp.StatusCode != 200 {
		resp.Body.Close()
		return nil, fmt.Errorf("agy: release server returned %s", resp.Status)
	}
	return resp.Body, nil
}

// Google publishes manifests on Cloud Run and archives in a public GCS bucket.
func allowedReleaseURL(rawurl string) bool {
	u, err := url.Parse(rawurl)
	if err != nil || u.Scheme != "https" || u.User != nil || u.Host == "" {
		return false
	}
	base, err := url.Parse(manifestBase)
	if err == nil && strings.EqualFold(u.Host, base.Host) {
		return true
	}
	return strings.EqualFold(u.Host, "storage.googleapis.com") &&
		strings.HasPrefix(u.Path, "/antigravity-public/antigravity-cli/") &&
		u.EscapedPath() == u.Path && !strings.Contains(u.Path, "..")
}

func (m *Manager) install(ctx context.Context) (bool, error) {
	if !m.installSupported() {
		return false, errors.New("agy: use an externally installed release with a trusted AGY_SHA512 on this configuration")
	}
	body, err := releaseGET(ctx, manifestBase+releasePlatform()+".json")
	if err != nil {
		return false, err
	}
	var manifest struct{ URL, SHA512, Version string }
	err = json.NewDecoder(io.LimitReader(body, 1<<20)).Decode(&manifest)
	body.Close()
	if _, e := hex.DecodeString(manifest.SHA512); err != nil || e != nil || len(manifest.SHA512) != 128 {
		return false, errors.New("agy: invalid release manifest")
	}
	if !allowedReleaseURL(manifest.URL) {
		return false, errors.New("agy: untrusted release archive location")
	}
	if version := strings.TrimSpace(manifest.Version); version != "" &&
		strings.TrimSpace(m.currentManagedVersion()) == version {
		return false, nil
	}
	archive, err := releaseGET(ctx, manifest.URL)
	if err != nil {
		return false, err
	}
	defer archive.Close()
	dir := m.storeDir()
	if err = os.MkdirAll(dir, 0700); err != nil {
		return false, err
	}
	tmp, err := os.CreateTemp(dir, "archive-")
	if err != nil {
		return false, err
	}
	defer os.Remove(tmp.Name())
	defer tmp.Close()
	h := sha512.New()
	if _, err = io.Copy(io.MultiWriter(tmp, h), io.LimitReader(archive, 512<<20)); err != nil {
		return false, err
	}
	if !strings.EqualFold(hex.EncodeToString(h.Sum(nil)), manifest.SHA512) {
		return false, errors.New("agy: release archive checksum mismatch")
	}
	if _, err = tmp.Seek(0, 0); err != nil {
		return false, err
	}
	if err = publishRelease(dir, tmp); err != nil {
		return false, err
	}
	return true, nil
}

// currentManagedVersion returns the verified installation's version when it is
// a managed release (storeDir receipt), else "". It reuses the cached version
// for the same verified digest before hashing/running the binary.
func (m *Manager) currentManagedVersion() string {
	receipt, err := os.ReadFile(filepath.Join(m.storeDir(), "current"))
	if err != nil {
		return ""
	}
	digest := strings.TrimSpace(string(receipt))
	if _, err := hex.DecodeString(digest); err != nil || len(digest) != 128 {
		return ""
	}
	path := filepath.Join(m.storeDir(), digest, "agy")
	m.versionMu.Lock()
	cached := m.version
	m.versionMu.Unlock()
	if cached.version != "" && cached.path == path && strings.EqualFold(cached.digest, digest) {
		return cached.version
	}
	got, err := fileDigest(path)
	if err != nil || !strings.EqualFold(got, digest) {
		return ""
	}
	return m.versionFor(path, digest)
}

func publishRelease(dir string, archive io.Reader) error {
	gz, err := gzip.NewReader(archive)
	if err != nil {
		return err
	}
	defer gz.Close()
	tr := tar.NewReader(gz)
	for {
		header, e := tr.Next()
		if e != nil {
			return fmt.Errorf("agy: no executable in archive: %w", e)
		}
		if header.Typeflag == tar.TypeReg && (header.Name == "antigravity" || header.Name == "agy") && header.Size > 0 && header.Size <= 1<<30 {
			break
		}
	}
	f, err := os.CreateTemp(dir, "binary-")
	if err != nil {
		return err
	}
	defer os.Remove(f.Name())
	hash := sha512.New()
	_, err = io.Copy(io.MultiWriter(f, hash), tr)
	if err == nil {
		err = f.Chmod(0700)
	}
	closeErr := f.Close()
	if err != nil {
		return err
	}
	if closeErr != nil {
		return closeErr
	}
	digest := hex.EncodeToString(hash.Sum(nil))
	dest := filepath.Join(dir, digest)
	if err = os.MkdirAll(dest, 0700); err != nil {
		return err
	}
	target := filepath.Join(dest, "agy")
	if _, err = os.Lstat(target); os.IsNotExist(err) {
		if err = os.Rename(f.Name(), target); err != nil {
			return err
		}
	}
	if got, e := fileDigest(target); e != nil || got != digest {
		return errors.New("agy: existing managed release has been modified, left untouched")
	}
	receipt, err := os.CreateTemp(dir, "current-")
	if err != nil {
		return err
	}
	defer os.Remove(receipt.Name())
	_, err = receipt.WriteString(digest)
	closeErr = receipt.Close()
	if err != nil {
		return err
	}
	if closeErr != nil {
		return closeErr
	}
	return os.Rename(receipt.Name(), filepath.Join(dir, "current"))
}
