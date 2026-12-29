package transcript

import (
	"os"
	"path/filepath"
	"testing"
)

func TestParseTranscriptRejectsOversizeLine(t *testing.T) {
	p := filepath.Join(t.TempDir(), "transcript.jsonl")
	if err := os.WriteFile(p, make([]byte, (10<<20)+1), 0600); err != nil {
		t.Fatal(err)
	}
	if msgs, err := ParseTranscript(p, "chat", ""); err == nil || msgs != nil {
		t.Fatal("returned partial transcript")
	}
}
