// Package providers is the bridge's unified provider registry: one
// <home>/.antigem/providers.json lists the model providers every harness can
// use, so adding or removing one is a config change instead of a rebuild.
//
// The registry never hands a secret back out. GET /api/providers returns only
// id, label, base_url, models and has_key; an api_key on disk (or the value of
// api_key_env) is read and written but never serialized into a response or a
// log line. It touches no other harness config: not OpenCode, Codex, DSH,
// Claude, AGY or fx.
package providers

import (
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net/http"
	"net/url"
	"os"
	"path/filepath"
	"regexp"
	"strings"
	"sync"
)

const (
	// maxRegistryBytes caps providers.json. It is a small config; the bridge
	// must never read an unbounded file into memory.
	maxRegistryBytes = 4 << 20
	registryFileName = "providers.json"
)

// providerIDPattern is the only shape a provider id may have. It becomes a
// path/query word and a config key, so a slash, a space or a leading dash can
// never get through.
var providerIDPattern = regexp.MustCompile(`^[a-zA-Z0-9][a-zA-Z0-9._-]{0,63}$`)

// envNamePattern is the shape of api_key_env / env_keys names.
var envNamePattern = regexp.MustCompile(`^[A-Za-z_][A-Za-z0-9_]*$`)

// Provider is one entry of providers.json. APIKey and APIKeyEnv are secrets
// (or name a secret) and must never be returned by an HTTP handler.
type Provider struct {
	ID        string   `json:"id"`
	Label     string   `json:"label,omitempty"`
	BaseURL   string   `json:"base_url"`
	APIKeyEnv string   `json:"api_key_env,omitempty"`
	APIKey    string   `json:"api_key,omitempty"`
	Models    []string `json:"models,omitempty"`
}

// registryFile is the on-disk document.
type registryFile struct {
	Providers []Provider `json:"providers"`
}

// publicProvider is what the app gets back: never a key or an env name, only
// whether a key is configured.
type publicProvider struct {
	ID      string   `json:"id"`
	Label   string   `json:"label"`
	BaseURL string   `json:"base_url"`
	Models  []string `json:"models"`
	HasKey  bool     `json:"has_key"`
}

// Registry serves the provider endpoints from <home>/.antigem/providers.json.
type Registry struct {
	homeDir string
	mu      sync.Mutex
}

// NewRegistry builds a registry rooted at homeDir.
func NewRegistry(homeDir string) *Registry {
	return &Registry{homeDir: homeDir}
}

// Path is the registry's config file.
func (r *Registry) Path() string {
	return filepath.Join(r.homeDir, ".antigem", registryFileName)
}

// hasKey reports whether a usable key is configured: one on disk, or the value
// api_key_env names in the environment. The value itself never leaves here.
func hasKey(p Provider) bool {
	if p.APIKey != "" {
		return true
	}
	return p.APIKeyEnv != "" && os.Getenv(p.APIKeyEnv) != ""
}

// validate checks an entry before it is listed or written.
func validate(p Provider) error {
	if !providerIDPattern.MatchString(p.ID) {
		return errors.New("invalid provider id: use 1-64 letters, digits, '.', '_' or '-', starting with a letter or digit")
	}
	if err := validateBaseURL(p.BaseURL); err != nil {
		return err
	}
	if p.APIKeyEnv != "" && !envNamePattern.MatchString(p.APIKeyEnv) {
		return errors.New("invalid api_key_env: expected an environment variable name")
	}
	for _, m := range p.Models {
		if strings.ContainsRune(m, 0) {
			return errors.New("invalid model name: contains a NUL byte")
		}
	}
	return nil
}

// validateBaseURL accepts https anywhere, and plain http only on loopback:
// a key must never travel unencrypted to a remote host.
func validateBaseURL(raw string) error {
	raw = strings.TrimSpace(raw)
	if raw == "" {
		return errors.New("base_url is required")
	}
	u, err := url.Parse(raw)
	if err != nil || u.Host == "" {
		return errors.New("invalid base_url")
	}
	if u.User != nil {
		return errors.New("base_url must not embed credentials")
	}
	if u.RawQuery != "" || u.ForceQuery {
		return errors.New("base_url must not contain a query string")
	}
	if u.Fragment != "" || u.RawFragment != "" {
		return errors.New("base_url must not contain a fragment")
	}
	switch {
	case u.Scheme == "https":
		return nil
	case u.Scheme == "http" && (u.Hostname() == "127.0.0.1" || u.Hostname() == "localhost"):
		return nil
	default:
		return errors.New("base_url must use https:// (or http://127.0.0.1 / http://localhost)")
	}
}

// Load reads the registry, at most maxRegistryBytes of it. A missing file is
// an empty registry. An oversized, unreadable or malformed file is an error,
// and a partially decoded document is discarded.
func (r *Registry) Load() ([]Provider, error) {
	r.mu.Lock()
	defer r.mu.Unlock()
	return r.load()
}

func (r *Registry) load() ([]Provider, error) {
	f, err := os.Open(r.Path())
	if errors.Is(err, os.ErrNotExist) {
		return nil, nil
	}
	if err != nil {
		return nil, err
	}
	defer func() { _ = f.Close() }()

	// one byte past the cap tells an oversized file apart from one exactly at it
	raw, err := io.ReadAll(io.LimitReader(f, maxRegistryBytes+1))
	if err != nil {
		return nil, err
	}
	if len(raw) > maxRegistryBytes {
		return nil, fmt.Errorf("providers.json exceeds %d bytes", maxRegistryBytes)
	}
	if len(strings.TrimSpace(string(raw))) == 0 {
		return nil, nil
	}

	var doc registryFile
	if err := json.Unmarshal(raw, &doc); err != nil {
		// doc may hold a partial decode; it is dropped with the error
		return nil, fmt.Errorf("providers.json: %w", err)
	}
	seen := make(map[string]bool, len(doc.Providers))
	for _, p := range doc.Providers {
		if err := validate(p); err != nil {
			return nil, fmt.Errorf("providers.json: provider %q: %w", p.ID, err)
		}
		if seen[p.ID] {
			return nil, fmt.Errorf("providers.json: duplicate provider id %q", p.ID)
		}
		seen[p.ID] = true
	}
	return doc.Providers, nil
}

// Save atomically replaces the registry (temp file in the same directory,
// 0600, then rename). It keeps secrets already in the list untouched.
func (r *Registry) Save(list []Provider) error {
	r.mu.Lock()
	defer r.mu.Unlock()
	return r.save(list)
}

func (r *Registry) save(list []Provider) error {
	for _, p := range list {
		if err := validate(p); err != nil {
			return err
		}
	}
	data, err := json.MarshalIndent(registryFile{Providers: list}, "", "  ")
	if err != nil {
		return err
	}
	data = append(data, '\n')
	if len(data) > maxRegistryBytes {
		return fmt.Errorf("providers.json would exceed %d bytes", maxRegistryBytes)
	}

	path := r.Path()
	dir := filepath.Dir(path)
	if err := os.MkdirAll(dir, 0o700); err != nil {
		return err
	}
	tmp, err := os.CreateTemp(dir, ".providers-*.tmp")
	if err != nil {
		return err
	}
	tmpName := tmp.Name()
	defer func() { _ = os.Remove(tmpName) }() // no-op after a successful rename
	if err := tmp.Chmod(0o600); err != nil {
		_ = tmp.Close()
		return err
	}
	if _, err := tmp.Write(data); err != nil {
		_ = tmp.Close()
		return err
	}
	if err := tmp.Close(); err != nil {
		return err
	}
	return os.Rename(tmpName, path)
}

// sameEndpoint reports whether two base_url values name the same endpoint:
// the same scheme, host (with port) and path. A key belongs to one endpoint.
func sameEndpoint(a, b string) bool {
	ua, errA := url.Parse(strings.TrimSpace(a))
	ub, errB := url.Parse(strings.TrimSpace(b))
	if errA != nil || errB != nil {
		return strings.TrimSpace(a) == strings.TrimSpace(b)
	}
	return ua.Scheme == ub.Scheme && ua.Host == ub.Host && ua.EscapedPath() == ub.EscapedPath()
}

// Upsert replaces the provider with the same id, or appends it, and returns
// the committed entry in its public shape from inside the lock. A request that
// carries neither api_key nor api_key_env keeps the stored secret when the
// endpoint is unchanged, so editing a label or model list cannot silently erase
// a key; a changed base_url drops it instead, so an old key is never sent to a
// new host.
func (r *Registry) Upsert(p Provider) (publicProvider, error) {
	p.ID = strings.TrimSpace(p.ID)
	p.BaseURL = strings.TrimSpace(p.BaseURL)
	if err := validate(p); err != nil {
		return publicProvider{}, err
	}
	r.mu.Lock()
	defer r.mu.Unlock()

	list, err := r.load()
	if err != nil {
		return publicProvider{}, err
	}
	replaced := false
	for i := range list {
		if list[i].ID != p.ID {
			continue
		}
		if p.APIKey == "" && p.APIKeyEnv == "" && sameEndpoint(list[i].BaseURL, p.BaseURL) {
			p.APIKey = list[i].APIKey
			p.APIKeyEnv = list[i].APIKeyEnv
		}
		list[i] = p
		replaced = true
		break
	}
	if !replaced {
		list = append(list, p)
	}
	if err := r.save(list); err != nil {
		return publicProvider{}, err
	}
	return public(p), nil
}

// Delete removes the provider with id. It reports whether one was there.
func (r *Registry) Delete(id string) (bool, error) {
	id = strings.TrimSpace(id)
	if !providerIDPattern.MatchString(id) {
		return false, errors.New("invalid provider id")
	}
	r.mu.Lock()
	defer r.mu.Unlock()

	list, err := r.load()
	if err != nil {
		return false, err
	}
	kept := list[:0]
	found := false
	for _, p := range list {
		if p.ID == id {
			found = true
			continue
		}
		kept = append(kept, p)
	}
	if !found {
		return false, nil
	}
	return true, r.save(kept)
}

// public maps an entry to its safe HTTP shape.
func public(p Provider) publicProvider {
	models := make([]string, len(p.Models))
	copy(models, p.Models)
	return publicProvider{
		ID:      p.ID,
		Label:   p.Label,
		BaseURL: p.BaseURL,
		Models:  models,
		HasKey:  hasKey(p),
	}
}

// ServeHTTP serves /api/providers:
//
//	GET    -> {"success":true,"providers":[{id,label,base_url,models,has_key}]}
//	POST   -> upsert one provider (JSON body, same shape as providers.json)
//	DELETE -> ?id=<id> removes one provider
//
// No response ever contains an api_key, an api_key_env name or its value.
func (r *Registry) ServeHTTP(w http.ResponseWriter, req *http.Request) {
	switch req.Method {
	case http.MethodGet:
		r.serveList(w)
	case http.MethodPost:
		r.serveUpsert(w, req)
	case http.MethodDelete:
		r.serveDelete(w, req)
	default:
		w.Header().Set("Allow", "GET, POST, DELETE")
		writeJSON(w, http.StatusMethodNotAllowed, map[string]interface{}{"success": false, "error": "GET, POST or DELETE"})
	}
}

func (r *Registry) serveList(w http.ResponseWriter) {
	list, err := r.Load()
	if err != nil {
		writeJSON(w, http.StatusInternalServerError, map[string]interface{}{"success": false, "error": err.Error()})
		return
	}
	out := make([]publicProvider, 0, len(list))
	for _, p := range list {
		out = append(out, public(p))
	}
	writeJSON(w, http.StatusOK, map[string]interface{}{"success": true, "providers": out})
}

func (r *Registry) serveUpsert(w http.ResponseWriter, req *http.Request) {
	raw, err := io.ReadAll(io.LimitReader(req.Body, maxRegistryBytes+1))
	if err != nil {
		writeJSON(w, http.StatusBadRequest, map[string]interface{}{"success": false, "error": "failed to read request body"})
		return
	}
	if len(raw) > maxRegistryBytes {
		writeJSON(w, http.StatusRequestEntityTooLarge, map[string]interface{}{"success": false, "error": "request body too large"})
		return
	}
	var p Provider
	if err := json.Unmarshal(raw, &p); err != nil {
		writeJSON(w, http.StatusBadRequest, map[string]interface{}{"success": false, "error": "invalid provider JSON"})
		return
	}
	p.ID = strings.TrimSpace(p.ID)
	p.BaseURL = strings.TrimSpace(p.BaseURL)
	if err := validate(p); err != nil {
		writeJSON(w, http.StatusBadRequest, map[string]interface{}{"success": false, "error": err.Error()})
		return
	}
	committed, err := r.Upsert(p)
	if err != nil {
		writeJSON(w, http.StatusInternalServerError, map[string]interface{}{"success": false, "error": err.Error()})
		return
	}
	writeJSON(w, http.StatusOK, map[string]interface{}{"success": true, "provider": committed})
}

func (r *Registry) serveDelete(w http.ResponseWriter, req *http.Request) {
	id := req.URL.Query().Get("id")
	if !providerIDPattern.MatchString(strings.TrimSpace(id)) {
		writeJSON(w, http.StatusBadRequest, map[string]interface{}{"success": false, "error": "invalid provider id"})
		return
	}
	found, err := r.Delete(id)
	if err != nil {
		writeJSON(w, http.StatusInternalServerError, map[string]interface{}{"success": false, "error": err.Error()})
		return
	}
	if !found {
		writeJSON(w, http.StatusNotFound, map[string]interface{}{"success": false, "error": "provider not found"})
		return
	}
	writeJSON(w, http.StatusOK, map[string]interface{}{"success": true})
}

func writeJSON(w http.ResponseWriter, code int, v interface{}) {
	w.Header().Set("Content-Type", "application/json")
	w.WriteHeader(code)
	_ = json.NewEncoder(w).Encode(v)
}
