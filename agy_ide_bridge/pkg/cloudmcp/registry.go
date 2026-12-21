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
)

// registryVersion is the on-disk format version written by Registry.
const registryVersion = 1

// registryFile is the JSON document stored at the registry path.
type registryFile struct {
	Version int          `json:"version"`
	Records []ChatRecord `json:"records"`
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
// Records are keyed by id and written sorted by id. A missing file is an empty
// registry; a file that does not parse is an error naming the path, never a
// silent reset. The parent directory is created on the first write.
//
// Registry is safe for concurrent use. Records are returned by value and the
// slices from List and Children are fresh copies, so callers cannot mutate the
// store through them. The zero value is not usable: call OpenRegistry.
type Registry struct {
	mu      sync.Mutex
	path    string
	records map[string]ChatRecord
}

// OpenRegistry opens the registry stored at path, creating an empty one in
// memory when the file does not exist yet. A corrupt file is an error that
// names the path; it is never discarded.
func OpenRegistry(path string) (*Registry, error) {
	if path == "" {
		return nil, errors.New("registry: empty path")
	}
	r := &Registry{path: path, records: make(map[string]ChatRecord)}
	data, err := os.ReadFile(path)
	if err != nil {
		if errors.Is(err, fs.ErrNotExist) {
			return r, nil
		}
		return nil, fmt.Errorf("registry: read %s: %w", path, err)
	}
	var file registryFile
	if err := json.Unmarshal(data, &file); err != nil {
		return nil, fmt.Errorf("registry: parse %s: %w", path, err)
	}
	if file.Version > registryVersion {
		return nil, fmt.Errorf("registry: parse %s: unsupported version %d", path, file.Version)
	}
	for _, rec := range file.Records {
		if rec.ID == "" {
			return nil, fmt.Errorf("registry: parse %s: record with empty id", path)
		}
		if _, dup := r.records[rec.ID]; dup {
			return nil, fmt.Errorf("registry: parse %s: duplicate chat id %q", path, rec.ID)
		}
		r.records[rec.ID] = rec
	}
	return r, nil
}

// Upsert stores rec under its id, replacing any previous record with the same
// id, and rewrites the file atomically. On a write error the in-memory state is
// rolled back to match the file.
func (r *Registry) Upsert(rec ChatRecord) error {
	if rec.ID == "" {
		return errors.New("registry: chat id is empty")
	}
	r.mu.Lock()
	defer r.mu.Unlock()
	prev, existed := r.records[rec.ID]
	r.records[rec.ID] = rec
	if err := r.saveLocked(); err != nil {
		if existed {
			r.records[rec.ID] = prev
		} else {
			delete(r.records, rec.ID)
		}
		return err
	}
	return nil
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
// is a no-op. Children of a deleted record keep their parent link.
func (r *Registry) Delete(id string) error {
	r.mu.Lock()
	defer r.mu.Unlock()
	prev, existed := r.records[id]
	if !existed {
		return nil
	}
	delete(r.records, id)
	if err := r.saveLocked(); err != nil {
		r.records[id] = prev
		return err
	}
	return nil
}

// saveLocked writes the whole registry atomically. The caller holds r.mu, so
// concurrent writers cannot rename stale snapshots over each other.
func (r *Registry) saveLocked() error {
	records := make([]ChatRecord, 0, len(r.records))
	for _, rec := range r.records {
		records = append(records, rec)
	}
	sort.Slice(records, func(i, j int) bool { return records[i].ID < records[j].ID })
	data, err := json.MarshalIndent(registryFile{Version: registryVersion, Records: records}, "", "  ")
	if err != nil {
		return fmt.Errorf("registry: encode: %w", err)
	}
	data = append(data, '\n')

	dir := filepath.Dir(r.path)
	if err := os.MkdirAll(dir, 0o755); err != nil {
		return fmt.Errorf("registry: write %s: %w", r.path, err)
	}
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
	if err := os.Chmod(tmpName, 0o644); err != nil {
		return fmt.Errorf("registry: write %s: %w", r.path, err)
	}
	if err := os.Rename(tmpName, r.path); err != nil {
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
