package cloudmcp

import (
	"encoding/json"
	"errors"
	"fmt"
	"io/fs"
	"os"
	"path/filepath"
	"sort"
	"sync"
	"syscall"
)

// registryVersion is the only on-disk format version Registry reads or writes.
const registryVersion = 1

// registryFile is the JSON document stored at the registry path. Records is a
// pointer so reading can tell a missing (or null) "records" key from an empty
// array.
type registryFile struct {
	Version int           `json:"version"`
	Records *[]ChatRecord `json:"records"`
}

// Registry is the daemon's durable index of orchestrated chats: the parent /
// child tree and orchestration state that the harnesses' own session stores do
// not keep. It implements ChatIndex.
//
// On-disk format: one JSON object at the path given to OpenRegistry, written
// atomically (temp file in the same directory, then rename over the target):
//
//	{"version":1,"records":[
//	  {"id":"ses_abc","agent":"opencode","parent":"ses_parent","state":"running","updated_at":1766000000000}
//	]}
//
// Records are keyed by id and written sorted by id. The version must be 1 and
// "records" must be present: anything else - another version, a missing key,
// invalid JSON - is an error naming the path, never a silent reset. A missing
// file is an empty registry. The file is written 0600 and its directory is
// created 0700.
//
// Several Registry values (or processes) may share one path: every mutation
// takes an advisory flock on path+".lock", re-reads the file, applies the change
// and writes it back, so concurrent writers do not lose each other's updates.
// Reads (Get, List, Children) serve this instance's last loaded state and do not
// take the lock, so they can lag another writer until the next mutation here.
//
// Records are returned by value and the slices from List and Children are fresh
// copies, so callers cannot mutate the store through them. Every change rewrites
// the whole file; pruning old records is left to the caller. The zero value is
// not usable: call OpenRegistry.
type Registry struct {
	mu      sync.Mutex
	path    string
	records map[string]ChatRecord
	// rename swaps the freshly written temp file into place. It is os.Rename
	// in production; tests replace it to exercise a failed write.
	rename func(oldpath, newpath string) error
}

var _ ChatIndex = (*Registry)(nil)

// OpenRegistry opens the registry stored at path, creating an empty one in
// memory when the file does not exist yet. A file that is not a version 1
// registry is an error that names the path; it is never discarded.
func OpenRegistry(path string) (*Registry, error) {
	if path == "" {
		return nil, errors.New("registry: empty path")
	}
	records, err := readRegistry(path)
	if err != nil {
		return nil, err
	}
	return &Registry{path: path, records: records, rename: os.Rename}, nil
}

// readRegistry parses the registry file at path. A missing file is an empty
// registry; anything that is not a version 1 document with a records array is
// an error naming the path.
func readRegistry(path string) (map[string]ChatRecord, error) {
	data, err := os.ReadFile(path)
	if err != nil {
		if errors.Is(err, fs.ErrNotExist) {
			return make(map[string]ChatRecord), nil
		}
		return nil, fmt.Errorf("registry: read %s: %w", path, err)
	}
	var file registryFile
	if err := json.Unmarshal(data, &file); err != nil {
		return nil, fmt.Errorf("registry: parse %s: %w", path, err)
	}
	if file.Version != registryVersion {
		return nil, fmt.Errorf("registry: parse %s: unsupported version %d", path, file.Version)
	}
	if file.Records == nil {
		return nil, fmt.Errorf("registry: parse %s: missing records", path)
	}
	records := make(map[string]ChatRecord, len(*file.Records))
	for _, rec := range *file.Records {
		if rec.ID == "" {
			return nil, fmt.Errorf("registry: parse %s: record with empty id", path)
		}
		if _, dup := records[rec.ID]; dup {
			return nil, fmt.Errorf("registry: parse %s: duplicate chat id %q", path, rec.ID)
		}
		records[rec.ID] = rec
	}
	return records, nil
}

// Upsert stores rec under its id, replacing the whole previous record (to
// refresh one field, Get it, change it and Upsert it back), and rewrites the
// file atomically. On a write error memory and file are left unchanged.
func (r *Registry) Upsert(rec ChatRecord) error {
	if rec.ID == "" {
		return errors.New("registry: chat id is empty")
	}
	r.mu.Lock()
	defer r.mu.Unlock()
	return r.mutate(func(records map[string]ChatRecord) bool {
		if prev, ok := records[rec.ID]; ok && prev == rec {
			return false
		}
		records[rec.ID] = rec
		return true
	})
}

// Get returns the record with id, or false when it is unknown.
func (r *Registry) Get(id string) (ChatRecord, bool) {
	r.mu.Lock()
	defer r.mu.Unlock()
	rec, ok := r.records[id]
	return rec, ok
}

// List returns every record, newest updated_at first, ties broken by id.
func (r *Registry) List() []ChatRecord {
	r.mu.Lock()
	defer r.mu.Unlock()
	out := make([]ChatRecord, 0, len(r.records))
	for _, rec := range r.records {
		out = append(out, rec)
	}
	sortNewestFirst(out)
	return out
}

// Children returns the direct children of parent (records whose Parent is
// exactly parent), newest updated_at first, ties broken by id. Children("")
// returns the root records, those without a parent.
func (r *Registry) Children(parent string) []ChatRecord {
	r.mu.Lock()
	defer r.mu.Unlock()
	out := make([]ChatRecord, 0)
	for _, rec := range r.records {
		if rec.Parent == parent {
			out = append(out, rec)
		}
	}
	sortNewestFirst(out)
	return out
}

// Delete removes id and rewrites the file atomically. Deleting an unknown id
// is a no-op. Children of a deleted record keep their parent link. On a write
// error memory and file are left unchanged.
func (r *Registry) Delete(id string) error {
	r.mu.Lock()
	defer r.mu.Unlock()
	return r.mutate(func(records map[string]ChatRecord) bool {
		if _, ok := records[id]; !ok {
			return false
		}
		delete(records, id)
		return true
	})
}

// mutate applies fn to a fresh read of the file while holding the file lock,
// then writes the result back atomically. fn reports whether anything changed.
// r.records is replaced only after the write succeeds, so a failed mutation
// leaves memory and disk untouched.
func (r *Registry) mutate(fn func(map[string]ChatRecord) bool) error {
	return r.withFileLock(func() error {
		records, err := readRegistry(r.path)
		if err != nil {
			return err
		}
		if fn(records) {
			if err := r.write(records); err != nil {
				return err
			}
		}
		r.records = records
		return nil
	})
}

// withFileLock runs fn while holding an exclusive advisory lock on
// path+".lock", so Registry values or processes sharing a path serialize their
// read-modify-write cycles. The kernel drops the lock if the process dies.
func (r *Registry) withFileLock(fn func() error) error {
	dir := filepath.Dir(r.path)
	if err := os.MkdirAll(dir, 0o700); err != nil {
		return fmt.Errorf("registry: write %s: %w", r.path, err)
	}
	lf, err := os.OpenFile(r.path+".lock", os.O_CREATE|os.O_RDWR, 0o600)
	if err != nil {
		return fmt.Errorf("registry: lock %s: %w", r.path, err)
	}
	defer lf.Close()
	if err := flock(int(lf.Fd()), syscall.LOCK_EX); err != nil {
		return fmt.Errorf("registry: lock %s: %w", r.path, err)
	}
	defer flock(int(lf.Fd()), syscall.LOCK_UN)
	return fn()
}

// flock is syscall.Flock retried on EINTR.
func flock(fd, how int) error {
	for {
		err := syscall.Flock(fd, how)
		if !errors.Is(err, syscall.EINTR) {
			return err
		}
	}
}

// write saves records atomically: a 0600 temp file in the same directory,
// fsynced, then renamed over the target. The caller holds the file lock.
func (r *Registry) write(records map[string]ChatRecord) error {
	sorted := make([]ChatRecord, 0, len(records))
	for _, rec := range records {
		sorted = append(sorted, rec)
	}
	sort.Slice(sorted, func(i, j int) bool { return sorted[i].ID < sorted[j].ID })
	data, err := json.MarshalIndent(registryFile{Version: registryVersion, Records: &sorted}, "", "  ")
	if err != nil {
		return fmt.Errorf("registry: encode: %w", err)
	}
	data = append(data, '\n')

	dir := filepath.Dir(r.path)
	tmp, err := os.CreateTemp(dir, ".registry-*.tmp")
	if err != nil {
		return fmt.Errorf("registry: write %s: %w", r.path, err)
	}
	tmpName := tmp.Name()
	defer func() {
		if tmpName != "" {
			tmp.Close()
			os.Remove(tmpName)
		}
	}()
	if _, err := tmp.Write(data); err != nil {
		return fmt.Errorf("registry: write %s: %w", r.path, err)
	}
	if err := tmp.Sync(); err != nil {
		return fmt.Errorf("registry: write %s: %w", r.path, err)
	}
	if err := tmp.Close(); err != nil {
		return fmt.Errorf("registry: write %s: %w", r.path, err)
	}
	if err := r.rename(tmpName, r.path); err != nil {
		return fmt.Errorf("registry: write %s: %w", r.path, err)
	}
	tmpName = "" // renamed: nothing left to clean up
	// Fsync the directory so the rename itself survives a crash. Best effort:
	// the rename already guarantees readers see either the old or the new file.
	if d, err := os.Open(dir); err == nil {
		_ = d.Sync()
		_ = d.Close()
	}
	return nil
}

// sortNewestFirst orders records by UpdatedAt descending, then ID ascending so
// equal timestamps are stable.
func sortNewestFirst(records []ChatRecord) {
	sort.Slice(records, func(i, j int) bool {
		if records[i].UpdatedAt != records[j].UpdatedAt {
			return records[i].UpdatedAt > records[j].UpdatedAt
		}
		return records[i].ID < records[j].ID
	})
}
