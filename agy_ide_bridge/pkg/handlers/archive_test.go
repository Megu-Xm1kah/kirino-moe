package handlers

import (
	"archive/zip"
	"bytes"
	"errors"
	"io"
	"os"
	"path/filepath"
	"testing"
)

func testConversationZIP(t *testing.T, files map[string]string) *zip.Reader {
	t.Helper()
	var buf bytes.Buffer
	w := zip.NewWriter(&buf)
	for name, data := range files {
		f, err := w.Create(name)
		if err != nil {
			t.Fatal(err)
		}
		if _, err = f.Write([]byte(data)); err != nil {
			t.Fatal(err)
		}
	}
	if err := w.Close(); err != nil {
		t.Fatal(err)
	}
	r, err := zip.NewReader(bytes.NewReader(buf.Bytes()), int64(buf.Len()))
	if err != nil {
		t.Fatal(err)
	}
	return r
}

func TestLegacyLargeStoredArchive(t *testing.T) {
	base := t.TempDir()
	f, err := os.CreateTemp(base, "legacy-*")
	if err != nil {
		t.Fatal(err)
	}
	defer f.Close()
	w := zip.NewWriter(f)
	entry, err := w.CreateHeader(&zip.FileHeader{Name: "conversations/chat.db", Method: zip.Store})
	if err != nil {
		t.Fatal(err)
	}
	block := make([]byte, 1<<20)
	for i := 0; i < 65; i++ {
		if _, err := entry.Write(block); err != nil {
			t.Fatal(err)
		}
	}
	if err := w.Close(); err != nil {
		t.Fatal(err)
	}
	size, err := f.Seek(0, io.SeekEnd)
	if err != nil || size <= 64<<20 || size > archiveLimit {
		t.Fatalf("archive size %d: %v", size, err)
	}
	z, err := zip.NewReader(f, size)
	if err != nil {
		t.Fatal(err)
	}
	title := ""
	if err := restoreArchive(z, "chat", filepath.Join(base, "brain"), base, false, &title, func() error { return nil }); err != nil {
		t.Fatal(err)
	}
	info, err := os.Stat(filepath.Join(base, "conversations", "chat.db"))
	if err != nil || info.Size() != 65<<20 {
		t.Fatalf("incomplete restore: %v", err)
	}
}

func TestArchiveConflictBeforeCorruptDeflate(t *testing.T) {
	var buf bytes.Buffer
	w := zip.NewWriter(&buf)
	entry, err := w.Create("conversations/chat.db")
	if err != nil {
		t.Fatal(err)
	}
	if _, err := io.WriteString(entry, "payload"); err != nil {
		t.Fatal(err)
	}
	if err := w.Close(); err != nil {
		t.Fatal(err)
	}
	z, err := zip.NewReader(bytes.NewReader(buf.Bytes()), int64(buf.Len()))
	if err != nil {
		t.Fatal(err)
	}
	offset, err := z.File[0].DataOffset()
	if err != nil {
		t.Fatal(err)
	}
	buf.Bytes()[offset] = 7 // reserved DEFLATE block type
	base := t.TempDir()
	brain := filepath.Join(base, "brain")
	if err := os.MkdirAll(filepath.Join(brain, "chat"), 0755); err != nil {
		t.Fatal(err)
	}
	title := ""
	finish := func() error { return nil }
	if err := restoreArchive(z, "chat", brain, base, false, &title, finish); !errors.Is(err, existingChat) || title != "chat" {
		t.Fatalf("expected conflict, got %v and %q", err, title)
	}
	if _, err := os.Stat(filepath.Join(base, "conversations")); !os.IsNotExist(err) {
		t.Fatal("staged before confirmation")
	}
	if err := restoreArchive(z, "chat", brain, base, true, &title, finish); !errors.Is(err, invalidArchive) {
		t.Fatalf("corrupt input misclassified: %v", err)
	}
}

func TestArchiveOversizeTitleFallback(t *testing.T) {
	dir := t.TempDir()
	logs := filepath.Join(dir, ".system_generated", "logs")
	if err := os.MkdirAll(logs, 0755); err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(filepath.Join(logs, "transcript.jsonl"), make([]byte, (10<<20)+1), 0600); err != nil {
		t.Fatal(err)
	}
	if title, err := archiveTitle(dir, "123456789"); err != nil || title != "12345678" {
		t.Fatalf("title %q, error %v", title, err)
	}
}

func TestArchiveReplaceRollback(t *testing.T) {
	base := t.TempDir()
	brain := filepath.Join(base, "brain")
	db := filepath.Join(base, "conversations", "chat.db")
	if err := os.MkdirAll(filepath.Dir(db), 0755); err != nil {
		t.Fatal(err)
	}
	for _, p := range []string{db, db + "-wal"} {
		if err := os.WriteFile(p, []byte("old"), 0600); err != nil {
			t.Fatal(err)
		}
	}
	z := testConversationZIP(t, map[string]string{"conversations/chat.db": "new", "brain/chat/custom_title.txt": "title"})
	title := ""
	if err := restoreArchive(z, "chat", brain, base, false, &title, func() error { return nil }); !errors.Is(err, existingChat) {
		t.Fatal(err)
	}
	failure := errors.New("summary unavailable")
	err := restoreArchive(z, "chat", brain, base, true, &title, func() error {
		b, e := os.ReadFile(db)
		if e != nil || string(b) != "new" {
			t.Errorf("replacement missing: %v", e)
		}
		return failure
	})
	if !errors.Is(err, failure) {
		t.Fatal(err)
	}
	for _, p := range []string{db, db + "-wal"} {
		b, e := os.ReadFile(p)
		if e != nil || string(b) != "old" {
			t.Fatalf("rollback %s: %v", p, e)
		}
	}
	if _, e := os.Stat(filepath.Join(brain, "chat")); !os.IsNotExist(e) {
		t.Fatal("new brain left behind")
	}
	if err := restoreArchive(z, "chat", brain, base, true, &title, func() error { return nil }); err != nil {
		t.Fatal(err)
	}
	if _, e := os.Stat(db + "-wal"); !os.IsNotExist(e) {
		t.Fatal("stale WAL")
	}
	var buf bytes.Buffer
	if err := buildArchive(&buf, filepath.Join(brain, "chat"), db, filepath.Join(base, "annotations", "chat.pbtxt"), []byte("{}")); err != nil {
		t.Fatal(err)
	}
	if _, err := zip.NewReader(bytes.NewReader(buf.Bytes()), int64(buf.Len())); err != nil {
		t.Fatal(err)
	}
}

func TestArchiveRequiresPayload(t *testing.T) {
	for _, name := range []string{"manifest.json", "annotations/chat.pbtxt", "conversations/chat.db-wal", "brain/chat/../other/file", "conversations/other.db"} {
		base := t.TempDir()
		title := ""
		z := testConversationZIP(t, map[string]string{name: "{}"})
		if err := restoreArchive(z, "chat", filepath.Join(base, "brain"), base, true, &title, func() error { return nil }); !errors.Is(err, invalidArchive) {
			t.Errorf("%s: %v", name, err)
		}
	}
}

type failedArchiveWriter struct{}

func (failedArchiveWriter) Write([]byte) (int, error) { return 0, os.ErrPermission }
func TestArchivePropagatesZipCloseError(t *testing.T) {
	base := t.TempDir()
	db := filepath.Join(base, "chat.db")
	if err := os.WriteFile(db, []byte("data"), 0600); err != nil {
		t.Fatal(err)
	}
	if err := buildArchive(failedArchiveWriter{}, filepath.Join(base, "chat"), db, filepath.Join(base, "chat.pbtxt"), []byte("{}")); !errors.Is(err, os.ErrPermission) {
		t.Fatal(err)
	}
}
