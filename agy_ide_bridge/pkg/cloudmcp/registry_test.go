package cloudmcp

import (
	"bytes"
	"encoding/json"
	"errors"
	"fmt"
	"io/fs"
	"os"
	"path/filepath"
	"slices"
	"strings"
	"sync"
	"testing"
)

func openTestRegistry(t *testing.T) (*Registry, string) {
	t.Helper()
	path := filepath.Join(t.TempDir(), "state", "registry.json")
	r, err := OpenRegistry(path)
	if err != nil {
		t.Fatalf("OpenRegistry(%q): %v", path, err)
	}
	return r, path
}

func mustUpsert(t *testing.T, r *Registry, rec ChatRecord) {
	t.Helper()
	if err := r.Upsert(rec); err != nil {
		t.Fatalf("Upsert(%+v): %v", rec, err)
	}
}

func recordIDs(records []ChatRecord) []string {
	ids := make([]string, len(records))
	for i, rec := range records {
		ids[i] = rec.ID
	}
	return ids
}

func TestRegistryMissingFile(t *testing.T) {
	r, path := openTestRegistry(t)
	if got := r.List(); len(got) != 0 {
		t.Fatalf("List() = %v, want empty", got)
	}
	if _, ok := r.Get("ses_x"); ok {
		t.Fatal("Get on an empty registry found a record")
	}
	if got := r.Children("ses_x"); len(got) != 0 {
		t.Fatalf("Children() = %v, want empty", got)
	}
	if _, err := os.Stat(path); !errors.Is(err, fs.ErrNotExist) {
		t.Fatalf("opening the registry created %s (stat err = %v)", path, err)
	}
}

func TestRegistryEmptyPath(t *testing.T) {
	if _, err := OpenRegistry(""); err == nil {
		t.Fatal("OpenRegistry(\"\") = nil error, want an error")
	}
}

func TestRegistryUpsertGetList(t *testing.T) {
	r, _ := openTestRegistry(t)
	mustUpsert(t, r, ChatRecord{ID: "ses_a", Agent: "opencode", Title: "a", UpdatedAt: 100})
	mustUpsert(t, r, ChatRecord{ID: "ses_b", Agent: "codex", UpdatedAt: 300})
	mustUpsert(t, r, ChatRecord{ID: "ses_c", Agent: "dsh", UpdatedAt: 200})

	got, ok := r.Get("ses_b")
	if !ok || got.Agent != "codex" || got.UpdatedAt != 300 {
		t.Fatalf("Get(ses_b) = %+v, %v", got, ok)
	}
	if _, ok := r.Get("ses_missing"); ok {
		t.Fatal("Get(ses_missing) found a record")
	}

	want := []string{"ses_b", "ses_c", "ses_a"} // newest updated_at first
	if ids := recordIDs(r.List()); !slices.Equal(ids, want) {
		t.Fatalf("List() ids = %v, want %v", ids, want)
	}
}

func TestRegistryUpsertReplaces(t *testing.T) {
	r, _ := openTestRegistry(t)
	mustUpsert(t, r, ChatRecord{ID: "ses_a", Agent: "opencode", Title: "old", State: "running", UpdatedAt: 1})
	mustUpsert(t, r, ChatRecord{ID: "ses_a", Agent: "opencode", Title: "new", State: "idle", UpdatedAt: 2})

	got, ok := r.Get("ses_a")
	if !ok || got.Title != "new" || got.State != "idle" || got.UpdatedAt != 2 {
		t.Fatalf("Get after replace = %+v, %v", got, ok)
	}
	if n := len(r.List()); n != 1 {
		t.Fatalf("List() has %d records after replacing one, want 1", n)
	}
	if err := r.Upsert(ChatRecord{}); err == nil {
		t.Fatal("Upsert with an empty id = nil error, want an error")
	}
}

func TestRegistryChildren(t *testing.T) {
	r, _ := openTestRegistry(t)
	mustUpsert(t, r, ChatRecord{ID: "ses_p", UpdatedAt: 10})
	mustUpsert(t, r, ChatRecord{ID: "ses_c1", Parent: "ses_p", UpdatedAt: 30})
	mustUpsert(t, r, ChatRecord{ID: "ses_c2", Parent: "ses_p", UpdatedAt: 20})
	mustUpsert(t, r, ChatRecord{ID: "ses_c3", Parent: "ses_p", UpdatedAt: 20}) // ties ses_c2
	mustUpsert(t, r, ChatRecord{ID: "ses_g", Parent: "ses_c1", UpdatedAt: 99})
	mustUpsert(t, r, ChatRecord{ID: "ses_u", UpdatedAt: 50})

	// Direct children only, newest first, equal timestamps by id.
	if ids, want := recordIDs(r.Children("ses_p")), []string{"ses_c1", "ses_c2", "ses_c3"}; !slices.Equal(ids, want) {
		t.Fatalf("Children(ses_p) = %v, want %v", ids, want)
	}
	if ids, want := recordIDs(r.Children("ses_c1")), []string{"ses_g"}; !slices.Equal(ids, want) {
		t.Fatalf("Children(ses_c1) = %v, want %v", ids, want)
	}
	// A parent that is not in the registry still filters by id.
	if got := r.Children("ses_ghost"); got == nil || len(got) != 0 {
		t.Fatalf("Children(ses_ghost) = %v, want an empty non-nil slice", got)
	}
	// Roots have no parent.
	if ids, want := recordIDs(r.Children("")), []string{"ses_u", "ses_p"}; !slices.Equal(ids, want) {
		t.Fatalf("Children(\"\") = %v, want %v", ids, want)
	}
	if got := r.List(); len(got) != 6 {
		t.Fatalf("Children changed the store: List() has %d records, want 6", len(got))
	}
}

func TestRegistryResultsAreCopies(t *testing.T) {
	r, _ := openTestRegistry(t)
	mustUpsert(t, r, ChatRecord{ID: "ses_p", Title: "parent", UpdatedAt: 1})
	mustUpsert(t, r, ChatRecord{ID: "ses_c", Parent: "ses_p", Title: "child", UpdatedAt: 2})

	list := r.List()
	for i := range list {
		list[i].Title = "mutated"
	}
	children := r.Children("ses_p")
	children[0].Title = "mutated"

	if got, _ := r.Get("ses_p"); got.Title != "parent" {
		t.Fatalf("mutating a List result changed the store: %+v", got)
	}
	if got, _ := r.Get("ses_c"); got.Title != "child" {
		t.Fatalf("mutating a Children result changed the store: %+v", got)
	}
}

func TestRegistryDelete(t *testing.T) {
	r, path := openTestRegistry(t)
	mustUpsert(t, r, ChatRecord{ID: "ses_p", UpdatedAt: 1})
	mustUpsert(t, r, ChatRecord{ID: "ses_c", Parent: "ses_p", UpdatedAt: 2})

	if err := r.Delete("ses_c"); err != nil {
		t.Fatalf("Delete(ses_c): %v", err)
	}
	if _, ok := r.Get("ses_c"); ok {
		t.Fatal("deleted record is still in the registry")
	}
	if err := r.Delete("ses_missing"); err != nil {
		t.Fatalf("Delete(unknown) = %v, want a no-op", err)
	}
	if got := r.Children("ses_p"); len(got) != 0 {
		t.Fatalf("Children after delete = %v, want empty", got)
	}

	reopened, err := OpenRegistry(path)
	if err != nil {
		t.Fatalf("OpenRegistry after delete: %v", err)
	}
	if _, ok := reopened.Get("ses_c"); ok {
		t.Fatal("deleted record came back after reopen")
	}
	if _, ok := reopened.Get("ses_p"); !ok {
		t.Fatal("parent disappeared after deleting the child")
	}
}

func TestRegistryReopen(t *testing.T) {
	r, path := openTestRegistry(t)
	want := []ChatRecord{
		{ID: "ses_p", Agent: "opencode", Workspace: "/data/workspace/x", Title: "parent", State: "running", UpdatedAt: 100},
		{ID: "ses_c", Agent: "codex", Parent: "ses_p", State: "idle", UpdatedAt: 200},
		{ID: "ses_d", Agent: "dsh", Parent: "ses_p", State: "error", Model: "gpt-5", UpdatedAt: 150},
	}
	for _, rec := range want {
		mustUpsert(t, r, rec)
	}

	reopened, err := OpenRegistry(path)
	if err != nil {
		t.Fatalf("OpenRegistry: %v", err)
	}
	for _, w := range want {
		got, ok := reopened.Get(w.ID)
		if !ok || got != w {
			t.Fatalf("after reopen Get(%s) = %+v, %v; want %+v", w.ID, got, ok, w)
		}
	}
	if ids, wantIDs := recordIDs(reopened.Children("ses_p")), []string{"ses_c", "ses_d"}; !slices.Equal(ids, wantIDs) {
		t.Fatalf("after reopen Children(ses_p) = %v, want %v", ids, wantIDs)
	}

	// A reopened registry keeps writing: delete one, add one, reopen again.
	if err := reopened.Delete("ses_c"); err != nil {
		t.Fatalf("Delete after reopen: %v", err)
	}
	mustUpsert(t, reopened, ChatRecord{ID: "ses_e", Parent: "ses_p", UpdatedAt: 300})
	again, err := OpenRegistry(path)
	if err != nil {
		t.Fatalf("second OpenRegistry: %v", err)
	}
	if _, ok := again.Get("ses_c"); ok {
		t.Fatal("deleted record came back after the second reopen")
	}
	if _, ok := again.Get("ses_e"); !ok {
		t.Fatal("record written after reopen is missing after the second reopen")
	}
}

func TestRegistryTwoInstances(t *testing.T) {
	path := filepath.Join(t.TempDir(), "registry.json")
	a, err := OpenRegistry(path)
	if err != nil {
		t.Fatalf("OpenRegistry (a): %v", err)
	}
	b, err := OpenRegistry(path)
	if err != nil {
		t.Fatalf("OpenRegistry (b): %v", err)
	}

	// Each instance opened before the other's writes: without the locked
	// reload the second write would drop the first record.
	mustUpsert(t, a, ChatRecord{ID: "ses_a", Title: "a", UpdatedAt: 1})
	mustUpsert(t, b, ChatRecord{ID: "ses_b", Title: "b", UpdatedAt: 2})
	mustUpsert(t, a, ChatRecord{ID: "ses_c", Title: "c", UpdatedAt: 3})

	if _, ok := a.Get("ses_b"); !ok {
		t.Fatal("instance a lost instance b's record")
	}
	if _, ok := b.Get("ses_a"); !ok {
		t.Fatal("instance b lost instance a's record")
	}
	reopened, err := OpenRegistry(path)
	if err != nil {
		t.Fatalf("OpenRegistry: %v", err)
	}
	if ids, want := recordIDs(reopened.List()), []string{"ses_c", "ses_b", "ses_a"}; !slices.Equal(ids, want) {
		t.Fatalf("reopened ids = %v, want %v", ids, want)
	}
}

func TestRegistryFileOnDiskIsJSON(t *testing.T) {
	r, path := openTestRegistry(t)
	mustUpsert(t, r, ChatRecord{ID: "ses_z", Agent: "dsh", UpdatedAt: 1})
	mustUpsert(t, r, ChatRecord{ID: "ses_a", Agent: "opencode", Parent: "ses_z", UpdatedAt: 2})

	data, err := os.ReadFile(path)
	if err != nil {
		t.Fatalf("ReadFile: %v", err)
	}
	if !json.Valid(data) {
		t.Fatalf("registry file is not valid JSON:\n%s", data)
	}
	var file registryFile
	if err := json.Unmarshal(data, &file); err != nil {
		t.Fatalf("Unmarshal registry file: %v", err)
	}
	if file.Version != registryVersion {
		t.Fatalf("version = %d, want %d", file.Version, registryVersion)
	}
	if file.Records == nil {
		t.Fatal("records key is missing")
	}
	if ids, want := recordIDs(*file.Records), []string{"ses_a", "ses_z"}; !slices.Equal(ids, want) {
		t.Fatalf("records on disk = %v, want sorted %v", ids, want)
	}
	var raw map[string]any
	if err := json.Unmarshal(data, &raw); err != nil {
		t.Fatalf("Unmarshal into a generic object: %v", err)
	}
	if _, ok := raw["records"].([]any); !ok {
		t.Fatalf("records is %T, want a JSON array", raw["records"])
	}

	// Atomic writes leave no temp files behind.
	leftovers, err := filepath.Glob(filepath.Join(filepath.Dir(path), ".registry-*.tmp"))
	if err != nil {
		t.Fatalf("Glob: %v", err)
	}
	if len(leftovers) != 0 {
		t.Fatalf("temp files left in the registry directory: %v", leftovers)
	}

	// The store is private to its user.
	for _, tc := range []struct {
		path string
		want os.FileMode
	}{
		{path, 0o600},
		{path + ".lock", 0o600},
		{filepath.Dir(path), 0o700},
	} {
		info, err := os.Stat(tc.path)
		if err != nil {
			t.Fatalf("Stat(%s): %v", tc.path, err)
		}
		if got := info.Mode().Perm(); got != tc.want {
			t.Fatalf("%s mode = %v, want %v", tc.path, got, tc.want)
		}
	}
}

func TestRegistryEmptyFileShape(t *testing.T) {
	r, path := openTestRegistry(t)
	mustUpsert(t, r, ChatRecord{ID: "ses_a", UpdatedAt: 1})
	if err := r.Delete("ses_a"); err != nil {
		t.Fatalf("Delete: %v", err)
	}
	if got := r.List(); got == nil || len(got) != 0 {
		t.Fatalf("List() after deleting everything = %v, want an empty non-nil slice", got)
	}
	data, err := os.ReadFile(path)
	if err != nil {
		t.Fatalf("ReadFile: %v", err)
	}
	var file registryFile
	if err := json.Unmarshal(data, &file); err != nil {
		t.Fatalf("Unmarshal: %v", err)
	}
	if file.Version != registryVersion {
		t.Fatalf("version = %d, want %d", file.Version, registryVersion)
	}
	if file.Records == nil || len(*file.Records) != 0 {
		t.Fatalf("records after deleting everything = %v, want []", file.Records)
	}
}

func TestRegistryCorruptFile(t *testing.T) {
	cases := []struct {
		name string
		data string
	}{
		{"garbage", "{not json"},
		{"empty", ""},
		{"null", "null"},
		{"empty object", "{}"},
		{"wrong shape", `[{"id":"ses_a"}]`},
		{"negative version", `{"version":-1}`},
		{"missing version", `{"records":[]}`},
		{"missing records", `{"version":1}`},
		{"null records", `{"version":1,"records":null}`},
		{"future version", `{"version":99,"records":[]}`},
		{"duplicate id", `{"version":1,"records":[{"id":"ses_a"},{"id":"ses_a"}]}`},
		{"empty id", `{"version":1,"records":[{"id":""}]}`},
	}
	for _, tc := range cases {
		t.Run(tc.name, func(t *testing.T) {
			path := filepath.Join(t.TempDir(), "registry.json")
			if err := os.WriteFile(path, []byte(tc.data), 0o600); err != nil {
				t.Fatalf("WriteFile: %v", err)
			}
			r, err := OpenRegistry(path)
			if err == nil {
				t.Fatalf("OpenRegistry on a corrupt file = %+v, nil; want an error", r)
			}
			if !strings.Contains(err.Error(), path) {
				t.Fatalf("error %q does not name the path %q", err, path)
			}
			if !strings.Contains(err.Error(), "registry:") {
				t.Fatalf("error %q does not carry the registry: prefix", err)
			}
			// Corrupt data is reported, never discarded.
			data, readErr := os.ReadFile(path)
			if readErr != nil {
				t.Fatalf("ReadFile after failed open: %v", readErr)
			}
			if string(data) != tc.data {
				t.Fatalf("failed open rewrote the file:\n got %q\nwant %q", data, tc.data)
			}
		})
	}
}

func TestRegistryMutationKeepsCorruptFile(t *testing.T) {
	r, path := openTestRegistry(t)
	mustUpsert(t, r, ChatRecord{ID: "ses_a", UpdatedAt: 1})

	corrupt := []byte(`{"version":1}`) // valid JSON, not a registry
	if err := os.WriteFile(path, corrupt, 0o600); err != nil {
		t.Fatalf("WriteFile: %v", err)
	}
	if err := r.Upsert(ChatRecord{ID: "ses_b", UpdatedAt: 2}); err == nil {
		t.Fatal("Upsert over a corrupt file = nil error, want an error")
	}
	if err := r.Delete("ses_a"); err == nil {
		t.Fatal("Delete over a corrupt file = nil error, want an error")
	}
	data, err := os.ReadFile(path)
	if err != nil {
		t.Fatalf("ReadFile: %v", err)
	}
	if !bytes.Equal(data, corrupt) {
		t.Fatalf("corrupt file was rewritten:\n got %q\nwant %q", data, corrupt)
	}
}

func TestRegistryWriteErrorRollsBack(t *testing.T) {
	r, path := openTestRegistry(t)
	mustUpsert(t, r, ChatRecord{ID: "ses_a", Title: "kept", UpdatedAt: 1})
	before, err := os.ReadFile(path)
	if err != nil {
		t.Fatalf("ReadFile: %v", err)
	}

	// Works as root too: the failure is injected, not a permission.
	r.rename = func(string, string) error { return errors.New("injected rename failure") }

	if err := r.Upsert(ChatRecord{ID: "ses_b", Title: "new", UpdatedAt: 2}); err == nil {
		t.Fatal("Upsert with a failing rename = nil error, want an error")
	}
	if _, ok := r.Get("ses_b"); ok {
		t.Fatal("failed Upsert kept the new record in memory")
	}
	if err := r.Delete("ses_a"); err == nil {
		t.Fatal("Delete with a failing rename = nil error, want an error")
	}
	if got, ok := r.Get("ses_a"); !ok || got.Title != "kept" {
		t.Fatalf("failed Delete changed memory: %+v, %v", got, ok)
	}

	after, err := os.ReadFile(path)
	if err != nil {
		t.Fatalf("ReadFile after failed writes: %v", err)
	}
	if !bytes.Equal(before, after) {
		t.Fatalf("failed writes changed the file:\n got %q\nwant %q", after, before)
	}
	leftovers, err := filepath.Glob(filepath.Join(filepath.Dir(path), ".registry-*.tmp"))
	if err != nil {
		t.Fatalf("Glob: %v", err)
	}
	if len(leftovers) != 0 {
		t.Fatalf("failed writes left temp files behind: %v", leftovers)
	}
}

func TestRegistryConcurrentAccess(t *testing.T) {
	r, path := openTestRegistry(t)
	r2, err := OpenRegistry(path)
	if err != nil {
		t.Fatalf("OpenRegistry (second instance): %v", err)
	}
	const (
		writers   = 8
		perWriter = 10
		doomed    = 20
	)
	for i := 0; i < doomed; i++ {
		mustUpsert(t, r, ChatRecord{ID: fmt.Sprintf("ses_old_%02d", i), UpdatedAt: int64(i)})
	}

	var wg sync.WaitGroup
	errs := make(chan error, writers+1)
	for w := 0; w < writers; w++ {
		wg.Add(1)
		go func(w int) {
			defer wg.Done()
			reg := r
			if w%2 == 1 {
				reg = r2 // half the writers use the other instance
			}
			for i := 0; i < perWriter; i++ {
				id := fmt.Sprintf("ses_%d_%02d", w, i)
				if err := reg.Upsert(ChatRecord{ID: id, Agent: "opencode", UpdatedAt: int64(i)}); err != nil {
					errs <- err
					return
				}
				_, _ = reg.Get(id)
				_ = reg.List()
				_ = reg.Children("")
			}
		}(w)
	}
	wg.Add(1)
	go func() {
		defer wg.Done()
		for i := 0; i < doomed; i++ {
			if err := r.Delete(fmt.Sprintf("ses_old_%02d", i)); err != nil {
				errs <- err
				return
			}
		}
	}()
	wg.Wait()
	close(errs)
	for err := range errs {
		t.Fatalf("concurrent access: %v", err)
	}

	want := writers * perWriter
	if got := len(r.List()); got != want {
		t.Fatalf("List() has %d records, want %d", got, want)
	}
	reopened, err := OpenRegistry(path)
	if err != nil {
		t.Fatalf("OpenRegistry after concurrent writes: %v", err)
	}
	if got := len(reopened.List()); got != want {
		t.Fatalf("reopened registry has %d records, want %d", got, want)
	}
	for i := 0; i < doomed; i++ {
		if _, ok := reopened.Get(fmt.Sprintf("ses_old_%02d", i)); ok {
			t.Fatalf("deleted record ses_old_%02d survived", i)
		}
	}
}
