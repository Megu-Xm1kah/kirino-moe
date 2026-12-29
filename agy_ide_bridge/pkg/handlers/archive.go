package handlers

import (
	"archive/zip"
	"bufio"
	"encoding/json"
	"errors"
	"fmt"
	"gemini-server/pkg/transcript"
	"io"
	"log"
	"os"
	"path/filepath"
	"strings"
	"sync"
	"syscall"
)

const (
	archiveLimit  = 1 << 30
	manifestLimit = 1 << 20
	expandedLimit = 2 << 30
	entryLimit    = 10000
)

var archiveMu sync.Mutex
var invalidArchive = errors.New("invalid or oversized conversation archive")
var existingChat = errors.New("conversation exists")

func readSmall(path string) ([]byte, error) {
	f, err := os.Open(path)
	if err != nil {
		return nil, err
	}
	b, err := io.ReadAll(io.LimitReader(f, manifestLimit+1))
	if err = errors.Join(err, f.Close()); err != nil {
		return nil, err
	}
	if len(b) > manifestLimit {
		return nil, invalidArchive
	}
	return b, nil
}

func archiveTitle(dir, id string) (string, error) {
	b, err := readSmall(filepath.Join(dir, "custom_title.txt"))
	if err != nil && !os.IsNotExist(err) {
		return "", err
	}
	if t := strings.TrimSpace(string(b)); t != "" {
		return t, nil
	}
	f, err := os.Open(filepath.Join(dir, ".system_generated", "logs", "transcript.jsonl"))
	if err == nil {
		sc := bufio.NewScanner(f)
		sc.Buffer(make([]byte, 65536), 10<<20)
		var title string
		for sc.Scan() {
			var step struct{ Type, Content string }
			if json.Unmarshal(sc.Bytes(), &step) == nil && step.Type == "USER_INPUT" {
				title = transcript.ExtractPromptText(step.Content)
				if title != "" {
					if rs := []rune(title); len(rs) > 36 {
						title = string(rs[:36]) + "..."
					}
					break
				}
			}
		}
		if err := sc.Err(); err != nil {
			log.Printf("Archive title scan failed, using conversation ID: %v", err)
			title = ""
		}
		if err := f.Close(); err != nil {
			return "", err
		}
		if title != "" {
			return title, nil
		}
	} else if !os.IsNotExist(err) {
		return "", err
	}
	return id[:min(8, len(id))], nil
}

func buildArchive(dst io.Writer, dir, db, ann string, manifest []byte) error {
	zw := zip.NewWriter(dst)
	remaining := int64(expandedLimit)
	count := 1
	add := func(path, name string, info os.FileInfo) error {
		count++
		if count > entryLimit || (!info.IsDir() && !info.Mode().IsRegular()) || strings.Contains(name, "\\") {
			return invalidArchive
		}
		header, err := zip.FileInfoHeader(info)
		if err != nil {
			return err
		}
		header.Name = name
		if info.IsDir() {
			header.Name += "/"
		} else {
			header.Method = zip.Deflate
		}
		w, err := zw.CreateHeader(header)
		if err != nil || info.IsDir() {
			return err
		}
		f, err := os.Open(path)
		if err != nil {
			return err
		}
		n, err := io.Copy(w, io.LimitReader(f, remaining+1))
		if err = errors.Join(err, f.Close()); err != nil {
			return err
		}
		remaining -= n
		if remaining < 0 || n != info.Size() {
			return invalidArchive
		}
		return nil
	}
	if len(manifest) > manifestLimit {
		return invalidArchive
	}
	w, err := zw.Create("manifest.json")
	if err != nil {
		return err
	}
	if _, err = w.Write(manifest); err != nil {
		return err
	}
	found := false
	for _, p := range []string{db, db + "-shm", db + "-wal", ann} {
		info, err := os.Lstat(p)
		if os.IsNotExist(err) {
			continue
		}
		if err != nil {
			return err
		}
		if !info.Mode().IsRegular() {
			return invalidArchive
		}
		if p == db {
			found = true
		}
		if !found && p != ann {
			continue
		}
		prefix := "conversations/"
		if p == ann {
			prefix = "annotations/"
		}
		if err := add(p, prefix+filepath.Base(p), info); err != nil {
			return err
		}
	}
	info, err := os.Lstat(dir)
	if err == nil {
		if !info.IsDir() {
			return invalidArchive
		}
		err = filepath.Walk(dir, func(path string, fi os.FileInfo, e error) error {
			if e != nil {
				return e
			}
			rel, e := filepath.Rel(filepath.Dir(dir), path)
			if e != nil {
				return e
			}
			if !fi.IsDir() {
				found = true
			}
			return add(path, "brain/"+filepath.ToSlash(rel), fi)
		})
		if err != nil {
			return err
		}
	} else if !os.IsNotExist(err) {
		return err
	}
	if !found {
		return os.ErrNotExist
	}
	return zw.Close()
}

func manifestInfo(z *zip.Reader) (string, string, error) {
	var m struct {
		ID    string `json:"conversation_id"`
		Title string
	}
	seen := false
	for _, f := range z.File {
		if f.Name != "manifest.json" {
			continue
		}
		if seen || f.UncompressedSize64 > manifestLimit {
			return "", "", invalidArchive
		}
		seen = true
		r, err := f.Open()
		if err != nil {
			return "", "", invalidArchive
		}
		b, err := io.ReadAll(io.LimitReader(r, manifestLimit+1))
		if errors.Join(err, r.Close()) != nil || len(b) > manifestLimit || json.Unmarshal(b, &m) != nil {
			return "", "", invalidArchive
		}
	}
	return m.ID, m.Title, nil
}

type archivePart struct {
	live, stage, backup string
	saved, installed    bool
}

// Each rename stays on the destination filesystem. Retain backups if rollback itself fails.
func installArchive(parts []*archivePart, replace bool, finish func() error) (err error) {
	for _, p := range parts {
		_, e := os.Lstat(p.live)
		if e == nil && !replace {
			return existingChat
		}
		if e != nil && !os.IsNotExist(e) {
			return e
		}
	}
	defer func() {
		if err == nil {
			return
		}
		for i := len(parts) - 1; i >= 0; i-- {
			p := parts[i]
			if p.installed {
				err = errors.Join(err, os.Rename(p.live, p.stage))
			}
			if p.saved {
				if e := os.Rename(p.backup, p.live); e != nil {
					err = errors.Join(err, fmt.Errorf("backup retained at %s: %w", p.backup, e))
				} else {
					p.saved = false
				}
			}
		}
	}()
	for _, p := range parts {
		if replace {
			e := os.Rename(p.live, p.backup)
			if e == nil {
				p.saved = true
			} else if !os.IsNotExist(e) {
				return e
			}
		}
		if _, e := os.Lstat(p.stage); os.IsNotExist(e) {
			continue
		} else if e != nil {
			return e
		}
		if err = os.Rename(p.stage, p.live); err != nil {
			return err
		}
		p.installed = true
	}
	return finish()
}

// Only errors from the compressed source indicate bad input. Keep disk write
// failures separate so that a full destination still produces a server error.
type archiveSource struct{ io.Reader }

func (s archiveSource) Read(b []byte) (int, error) {
	n, err := s.Reader.Read(b)
	var disk *os.PathError
	if err != nil && err != io.EOF && !errors.As(err, &disk) {
		err = errors.Join(invalidArchive, err)
	}
	return n, err
}

func stagingError(err error) error {
	if errors.Is(err, syscall.ENOTDIR) || errors.Is(err, syscall.EISDIR) || errors.Is(err, os.ErrExist) {
		return errors.Join(invalidArchive, err)
	}
	return err
}

func restoreArchive(z *zip.Reader, id, brain, base string, replace bool, title *string, finish func() error) (err error) {
	var parts []*archivePart
	defer func() {
		for _, p := range parts {
			if err == nil || !p.saved {
				os.RemoveAll(filepath.Dir(p.stage))
			}
		}
	}()
	names := []string{"brain/" + id, "conversations/" + id + ".db", "conversations/" + id + ".db-shm", "conversations/" + id + ".db-wal", "annotations/" + id + ".pbtxt"}
	targets := make([]string, len(names))
	for i, name := range names {
		live := filepath.Join(base, name)
		if i == 0 {
			live = filepath.Join(brain, id)
		}
		targets[i] = live
		if !replace {
			if _, e := os.Lstat(live); e == nil {
				if *title == "" {
					*title = id[:min(8, len(id))]
				}
				return existingChat
			} else if !os.IsNotExist(e) {
				return e
			}
		}
	}
	for _, live := range targets {
		parent := filepath.Dir(live)
		if err := os.MkdirAll(parent, 0755); err != nil {
			return err
		}
		dir, e := os.MkdirTemp(parent, ".restore-")
		if e != nil {
			return e
		}
		parts = append(parts, &archivePart{live: live, stage: filepath.Join(dir, "new"), backup: filepath.Join(dir, "old")})
	}
	remaining := int64(expandedLimit)
	seen := map[string]bool{}
	payload, db, sidecar := false, false, false
	for _, f := range z.File {
		name := strings.TrimSuffix(f.Name, "/")
		if name == "manifest.json" && f.Name == name {
			continue
		}
		if !filepath.IsLocal(name) || filepath.Clean(name) != name || strings.ContainsAny(name, "\\\x00") || seen[name] {
			return invalidArchive
		}
		seen[name] = true
		isDir := f.FileInfo().IsDir()
		// Legacy exports stored the target bytes with symlink mode. Extract
		// these as ordinary files only, never create a link.
		if !isDir && !f.Mode().IsRegular() && f.Mode().Type() != os.ModeSymlink {
			return invalidArchive
		}
		var dest string
		if strings.HasPrefix(name, names[0]+"/") {
			dest = filepath.Join(parts[0].stage, strings.TrimPrefix(name, names[0]+"/"))
		} else {
			for i, n := range names {
				if n == name {
					if (i == 0) != isDir {
						return invalidArchive
					}
					dest = parts[i].stage
					break
				}
			}
		}
		if dest == "" {
			continue
		}
		if isDir {
			if f.UncompressedSize64 != 0 {
				return invalidArchive
			}
			if err := os.MkdirAll(dest, 0755); err != nil {
				return stagingError(err)
			}
			continue
		}
		if f.UncompressedSize64 > uint64(remaining) {
			return invalidArchive
		}
		if err := os.MkdirAll(filepath.Dir(dest), 0755); err != nil {
			return stagingError(err)
		}
		mode := f.Mode().Perm()
		if mode == 0 || f.Mode().Type() == os.ModeSymlink {
			mode = 0644
		}
		out, e := os.OpenFile(dest, os.O_CREATE|os.O_EXCL|os.O_WRONLY, mode)
		if e != nil {
			return stagingError(e)
		}
		r, e := f.Open()
		if e != nil {
			return errors.Join(invalidArchive, e, out.Close())
		}
		n, e := io.Copy(out, io.LimitReader(archiveSource{r}, remaining+1))
		if e = errors.Join(e, r.Close(), out.Close()); e != nil {
			return e
		}
		remaining -= n
		if remaining < 0 || uint64(n) != f.UncompressedSize64 {
			return invalidArchive
		}
		if name == names[1] {
			if n == 0 {
				return invalidArchive
			}
			db = true
		}
		if name == names[2] || name == names[3] {
			sidecar = true
		}
		if strings.HasPrefix(name, names[0]+"/") && n > 0 {
			payload = true
		}
	}
	if !db && (!payload || sidecar) {
		return invalidArchive
	}
	if *title == "" {
		t, e := archiveTitle(parts[0].stage, id)
		if e != nil {
			return e
		}
		*title = t
	}
	return installArchive(parts, replace, finish)
}
