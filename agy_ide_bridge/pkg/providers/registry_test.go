package providers

import (
	"encoding/json"
	"fmt"
	"io"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"strings"
	"sync"
	"testing"
)

func newTestRegistry(t *testing.T) (*Registry, string) {
	t.Helper()
	home := t.TempDir()
	return NewRegistry(home), home
}

func writeRegistryFile(t *testing.T, home, body string) string {
	t.Helper()
	dir := filepath.Join(home, ".antigem")
	if err := os.MkdirAll(dir, 0o700); err != nil {
		t.Fatal(err)
	}
	path := filepath.Join(dir, registryFileName)
	if err := os.WriteFile(path, []byte(body), 0o600); err != nil {
		t.Fatal(err)
	}
	return path
}

func do(r *Registry, method, target string, body io.Reader) *httptest.ResponseRecorder {
	req := httptest.NewRequest(method, target, body)
	rec := httptest.NewRecorder()
	r.ServeHTTP(rec, req)
	return rec
}

func decodeBody(t *testing.T, rec *httptest.ResponseRecorder) map[string]interface{} {
	t.Helper()
	var out map[string]interface{}
	if err := json.Unmarshal(rec.Body.Bytes(), &out); err != nil {
		t.Fatalf("response is not JSON: %v (body %q)", err, rec.Body.String())
	}
	return out
}

func TestGetEmptyRegistry(t *testing.T) {
	r, _ := newTestRegistry(t)
	rec := do(r, http.MethodGet, "/api/providers", nil)
	if rec.Code != http.StatusOK {
		t.Fatalf("status = %d, want 200 (body %s)", rec.Code, rec.Body.String())
	}
	var out struct {
		Success   bool             `json:"success"`
		Providers []publicProvider `json:"providers"`
	}
	if err := json.Unmarshal(rec.Body.Bytes(), &out); err != nil {
		t.Fatal(err)
	}
	if !out.Success || out.Providers == nil || len(out.Providers) != 0 {
		t.Fatalf("got %+v, want success with an empty providers array", out)
	}
	if !strings.Contains(rec.Body.String(), `"providers":[]`) {
		t.Fatalf("empty registry must serialize as [], got %s", rec.Body.String())
	}
}

func TestGetNeverLeaksSecrets(t *testing.T) {
	r, home := newTestRegistry(t)
	t.Setenv("CORAL_KEY", "env-secret-value")
	writeRegistryFile(t, home, `{"providers":[{
		"id": "coralbricks",
		"label": "Coralbricks",
		"base_url": "https://coral.example/v1",
		"api_key": "sk-super-secret",
		"api_key_env": "CORAL_KEY",
		"models": ["coral/model-a"]
	}]}`)

	rec := do(r, http.MethodGet, "/api/providers", nil)
	if rec.Code != http.StatusOK {
		t.Fatalf("status = %d, want 200 (body %s)", rec.Code, rec.Body.String())
	}
	body := rec.Body.String()
	for _, leak := range []string{"sk-super-secret", "env-secret-value", "CORAL_KEY", `"api_key"`, `"api_key_env"`} {
		if strings.Contains(body, leak) {
			t.Fatalf("GET leaked %q: %s", leak, body)
		}
	}
	if !strings.Contains(body, `"has_key":true`) {
		t.Fatalf("GET must report has_key, got %s", body)
	}
}

func TestHasKeyFromEnvOnly(t *testing.T) {
	r, home := newTestRegistry(t)
	writeRegistryFile(t, home, `{"providers":[{
		"id": "coralbricks",
		"base_url": "https://coral.example/v1",
		"api_key_env": "CORAL_KEY"
	}]}`)

	t.Setenv("CORAL_KEY", "")
	body := do(r, http.MethodGet, "/api/providers", nil).Body.String()
	if !strings.Contains(body, `"has_key":false`) {
		t.Fatalf("an unset env var is no key, got %s", body)
	}
	t.Setenv("CORAL_KEY", "present")
	body = do(r, http.MethodGet, "/api/providers", nil).Body.String()
	if !strings.Contains(body, `"has_key":true`) {
		t.Fatalf("a set env var is a key, got %s", body)
	}
}

func TestOversizedFileRejected(t *testing.T) {
	r, home := newTestRegistry(t)
	writeRegistryFile(t, home, strings.Repeat("a", maxRegistryBytes+1))

	if _, err := r.Load(); err == nil {
		t.Fatal("Load accepted a file over the cap")
	}
	rec := do(r, http.MethodGet, "/api/providers", nil)
	if rec.Code != http.StatusInternalServerError {
		t.Fatalf("status = %d, want 500", rec.Code)
	}
}

func TestOversizedRequestBodyRejected(t *testing.T) {
	r, _ := newTestRegistry(t)
	big := `{"id":"x","base_url":"https://x","label":"` + strings.Repeat("a", maxRegistryBytes) + `"}`
	rec := do(r, http.MethodPost, "/api/providers", strings.NewReader(big))
	if rec.Code != http.StatusRequestEntityTooLarge {
		t.Fatalf("status = %d, want 413 (body %s)", rec.Code, rec.Body.String())
	}
}

func TestInvalidIDRejected(t *testing.T) {
	r, _ := newTestRegistry(t)
	for _, id := range []string{"", "../evil", "has space", "-leading", strings.Repeat("a", 65), "sla/sh"} {
		body := `{"id":"` + id + `","base_url":"https://example.com"}`
		rec := do(r, http.MethodPost, "/api/providers", strings.NewReader(body))
		if rec.Code != http.StatusBadRequest {
			t.Fatalf("id %q: status = %d, want 400 (body %s)", id, rec.Code, rec.Body.String())
		}
	}
	if list, err := r.Load(); err != nil || len(list) != 0 {
		t.Fatalf("a rejected request wrote the registry: %v %v", list, err)
	}
}

func TestInvalidURLRejected(t *testing.T) {
	r, _ := newTestRegistry(t)
	for _, u := range []string{
		"",
		"ftp://example.com",
		"http://example.com",
		"https://",
		"https://user:pass@example.com",
		"not a url",
	} {
		p := Provider{ID: "p", BaseURL: u}
		if _, err := r.Upsert(p); err == nil {
			t.Fatalf("base_url %q was accepted", u)
		}
	}
}

func TestLocalURLsAccepted(t *testing.T) {
	r, _ := newTestRegistry(t)
	for _, u := range []string{"https://example.com/v1", "http://127.0.0.1:8080", "http://localhost:1234/v1"} {
		body := `{"id":"local","base_url":"` + u + `"}`
		rec := do(r, http.MethodPost, "/api/providers", strings.NewReader(body))
		if rec.Code != http.StatusOK {
			t.Fatalf("base_url %q: status = %d, want 200 (body %s)", u, rec.Code, rec.Body.String())
		}
	}
}

func TestUpsertDeleteRoundTrip(t *testing.T) {
	r, home := newTestRegistry(t)

	rec := do(r, http.MethodPost, "/api/providers", strings.NewReader(
		`{"id":"coralbricks","label":"Coralbricks","base_url":"https://coral.example/v1","api_key":"sk-secret","models":["m1"]}`))
	if rec.Code != http.StatusOK {
		t.Fatalf("upsert: status = %d (body %s)", rec.Code, rec.Body.String())
	}
	path := filepath.Join(home, ".antigem", registryFileName)
	if fi, err := os.Stat(path); err != nil {
		t.Fatal(err)
	} else if perm := fi.Mode().Perm(); perm != 0o600 {
		t.Fatalf("providers.json mode = %o, want 600", perm)
	}

	// an update without a key keeps the stored one
	rec = do(r, http.MethodPost, "/api/providers", strings.NewReader(
		`{"id":"coralbricks","label":"Coral v2","base_url":"https://coral.example/v1","models":["m1","m2"]}`))
	if rec.Code != http.StatusOK {
		t.Fatalf("update: status = %d (body %s)", rec.Code, rec.Body.String())
	}
	body := do(r, http.MethodGet, "/api/providers", nil).Body.String()
	if !strings.Contains(body, `"label":"Coral v2"`) || !strings.Contains(body, `"has_key":true`) {
		t.Fatalf("update lost data or key: %s", body)
	}
	raw, err := os.ReadFile(path)
	if err != nil {
		t.Fatal(err)
	}
	if !strings.Contains(string(raw), "sk-secret") {
		t.Fatal("an update without a key erased the stored key")
	}

	// a second provider, then delete the first
	if rec := do(r, http.MethodPost, "/api/providers", strings.NewReader(
		`{"id":"other","base_url":"https://other.example"}`)); rec.Code != http.StatusOK {
		t.Fatalf("second upsert: status = %d", rec.Code)
	}
	if rec := do(r, http.MethodDelete, "/api/providers?id=coralbricks", nil); rec.Code != http.StatusOK {
		t.Fatalf("delete: status = %d (body %s)", rec.Code, rec.Body.String())
	}
	body = do(r, http.MethodGet, "/api/providers", nil).Body.String()
	if strings.Contains(body, "coralbricks") || !strings.Contains(body, `"id":"other"`) {
		t.Fatalf("delete left the wrong registry: %s", body)
	}
	if rec := do(r, http.MethodDelete, "/api/providers?id=coralbricks", nil); rec.Code != http.StatusNotFound {
		t.Fatalf("second delete: status = %d, want 404", rec.Code)
	}
}

func TestMalformedFileDiscarded(t *testing.T) {
	r, home := newTestRegistry(t)
	writeRegistryFile(t, home, `{"providers":[{"id":"ok","base_url":"https://x"},`)

	list, err := r.Load()
	if err == nil {
		t.Fatal("Load accepted truncated JSON")
	}
	if list != nil {
		t.Fatalf("a partial decode leaked out: %+v", list)
	}
}

func TestDuplicateIDsRejectedOnLoad(t *testing.T) {
	r, home := newTestRegistry(t)
	writeRegistryFile(t, home, `{"providers":[
		{"id":"dup","base_url":"https://a"},
		{"id":"dup","base_url":"https://b"}
	]}`)
	if _, err := r.Load(); err == nil {
		t.Fatal("Load accepted duplicate provider ids")
	}
}

func TestMethodNotAllowed(t *testing.T) {
	r, _ := newTestRegistry(t)
	for _, method := range []string{http.MethodPut, http.MethodPatch} {
		rec := do(r, method, "/api/providers", nil)
		if rec.Code != http.StatusMethodNotAllowed {
			t.Fatalf("%s: status = %d, want 405", method, rec.Code)
		}
	}
}

func TestOtherHarnessConfigsUntouched(t *testing.T) {
	r, home := newTestRegistry(t)
	others := map[string]string{
		filepath.Join(home, ".fx", "settings.json"):        `{"providers":{"fx":{"api_key":"fx-secret"}}}`,
		filepath.Join(home, ".claude", "settings.json"):    `{"claude":true}`,
		filepath.Join(home, ".codex", "config.toml"):       `model = "x"`,
		filepath.Join(home, ".opencode", "providers.json"): `{"opencode":true}`,
		filepath.Join(home, ".dsh", "config.json"):         `{"dsh":true}`,
	}
	for path, body := range others {
		if err := os.MkdirAll(filepath.Dir(path), 0o700); err != nil {
			t.Fatal(err)
		}
		if err := os.WriteFile(path, []byte(body), 0o600); err != nil {
			t.Fatal(err)
		}
	}
	if rec := do(r, http.MethodPost, "/api/providers", strings.NewReader(
		`{"id":"p","base_url":"https://p.example"}`)); rec.Code != http.StatusOK {
		t.Fatalf("upsert: status = %d", rec.Code)
	}
	if rec := do(r, http.MethodDelete, "/api/providers?id=p", nil); rec.Code != http.StatusOK {
		t.Fatalf("delete: status = %d", rec.Code)
	}
	for path, want := range others {
		got, err := os.ReadFile(path)
		if err != nil {
			t.Fatalf("%s changed: %v", path, err)
		}
		if string(got) != want {
			t.Fatalf("%s changed: %q", path, got)
		}
	}
}

func TestOversizedSerializedRegistryRejected(t *testing.T) {
	r, home := newTestRegistry(t)
	path := writeRegistryFile(t, home, `{"providers":[{"id":"keep","base_url":"https://keep.example"}]}`)
	before, err := os.ReadFile(path)
	if err != nil {
		t.Fatal(err)
	}

	huge := Provider{ID: "big", BaseURL: "https://big.example", Label: strings.Repeat("a", maxRegistryBytes)}
	if err := r.Save([]Provider{huge}); err == nil {
		t.Fatal("Save accepted a serialized registry over the cap")
	}

	after, err := os.ReadFile(path)
	if err != nil {
		t.Fatal(err)
	}
	if string(after) != string(before) {
		t.Fatalf("a rejected save changed providers.json: %q", after)
	}
}

func TestBaseURLQueryFragmentUserinfoRejected(t *testing.T) {
	r, home := newTestRegistry(t)
	for _, u := range []string{
		"https://example.com/v1?key=secret",
		"https://example.com/v1?",
		"https://example.com/v1#fragment",
		"https://user:pass@example.com/v1",
	} {
		if _, err := r.Upsert(Provider{ID: "p", BaseURL: u}); err == nil {
			t.Fatalf("base_url %q was accepted", u)
		}
	}

	// the same check runs when an existing file is loaded
	writeRegistryFile(t, home, `{"providers":[{"id":"p","base_url":"https://example.com/v1?key=secret"}]}`)
	if _, err := r.Load(); err == nil {
		t.Fatal("Load accepted a base_url with a query string")
	}
}

func TestBaseURLChangeDropsStoredCredentials(t *testing.T) {
	const seed = `{"providers":[{"id":"p","base_url":"https://old.example/v1","api_key":"sk-old","api_key_env":"OLD_KEY"}]}`
	for _, tc := range []struct {
		name         string
		next         string
		wantContains []string
		wantAbsent   []string
	}{
		{
			name:         "unchanged endpoint keeps the key",
			next:         `{"id":"p","base_url":"https://old.example/v1","label":"edit"}`,
			wantContains: []string{"sk-old", "OLD_KEY"},
		},
		{
			name:       "new host drops the key",
			next:       `{"id":"p","base_url":"https://new.example/v1"}`,
			wantAbsent: []string{"sk-old", "OLD_KEY"},
		},
		{
			name:       "new port drops the key",
			next:       `{"id":"p","base_url":"https://old.example:8443/v1"}`,
			wantAbsent: []string{"sk-old", "OLD_KEY"},
		},
		{
			name:       "new path drops the key",
			next:       `{"id":"p","base_url":"https://old.example/v2"}`,
			wantAbsent: []string{"sk-old", "OLD_KEY"},
		},
		{
			name:         "replacement credentials are kept",
			next:         `{"id":"p","base_url":"https://new.example/v1","api_key":"sk-new"}`,
			wantContains: []string{"sk-new"},
			wantAbsent:   []string{"sk-old", "OLD_KEY"},
		},
	} {
		t.Run(tc.name, func(t *testing.T) {
			r, home := newTestRegistry(t)
			path := writeRegistryFile(t, home, seed)
			if rec := do(r, http.MethodPost, "/api/providers", strings.NewReader(tc.next)); rec.Code != http.StatusOK {
				t.Fatalf("status = %d, want 200 (body %s)", rec.Code, rec.Body.String())
			}
			raw, err := os.ReadFile(path)
			if err != nil {
				t.Fatal(err)
			}
			for _, want := range tc.wantContains {
				if !strings.Contains(string(raw), want) {
					t.Fatalf("providers.json lost %q: %s", want, raw)
				}
			}
			for _, absent := range tc.wantAbsent {
				if strings.Contains(string(raw), absent) {
					t.Fatalf("providers.json still has %q: %s", absent, raw)
				}
			}
		})
	}
}

func TestUpsertReturnsCommittedProvider(t *testing.T) {
	r, _ := newTestRegistry(t)
	const workers = 16
	var wg sync.WaitGroup
	for i := 0; i < workers; i++ {
		wg.Add(1)
		go func(i int) {
			defer wg.Done()
			label := fmt.Sprintf("label-%d", i)
			got, err := r.Upsert(Provider{ID: "same", BaseURL: "https://same.example", Label: label})
			if err != nil {
				t.Errorf("worker %d: %v", i, err)
				return
			}
			if got.ID != "same" || got.Label != label {
				t.Errorf("worker %d got %+v, want its own entry (label %q)", i, got, label)
			}
		}(i)
	}
	wg.Wait()
}

func TestSameEndpointDistinguishesEscapedPath(t *testing.T) {
	if sameEndpoint("https://api.example.com/a%2Fb", "https://api.example.com/a/b") {
		t.Fatalf("expected encoded slash path to differ from decoded slash path")
	}
	if !sameEndpoint("https://api.example.com/v1", "https://api.example.com/v1") {
		t.Fatalf("expected identical endpoints to match")
	}
}
