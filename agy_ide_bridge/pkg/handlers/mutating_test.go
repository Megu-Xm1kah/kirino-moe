package handlers

import (
	"net/http"
	"os"
	"path/filepath"
	"testing"

	"gemini-server/pkg/models"
)

func TestFileDeleteHandlerRefusesProtected(t *testing.T) {
	h, dir := fsTestHandler(t)
	home := filepath.Join(dir, "home")
	for _, p := range []string{"~", "/", home, filepath.Dir(home)} {
		res := fsCall(t, h.FileDeleteHandler, "POST", "/", models.FileOpReq{Path: p})
		if res["_status"].(float64) != http.StatusForbidden {
			t.Fatalf("%q must be refused, got %v", p, res)
		}
	}
	if _, err := os.Stat(home); err != nil {
		t.Fatalf("home was deleted: %v", err)
	}
}

func TestFileSaveAndPatchOnProtectedPaths(t *testing.T) {
	h, dir := fsTestHandler(t)
	home := filepath.Join(dir, "home")
	for _, p := range []string{"~", "/"} {
		res := fsCall(t, h.FileSaveHandler, "POST", "/", models.FileSaveReq{Path: p, Content: "x"})
		if res["_status"].(float64) < 400 {
			t.Fatalf("save to %q must fail, got %v", p, res)
		}
		res = fsCall(t, h.FilePatchHandler, "POST", "/", models.FilePatchReq{Path: p, StartLine: 1, EndLine: 1, Replacement: "x"})
		if res["_status"].(float64) < 400 {
			t.Fatalf("patch to %q must fail, got %v", p, res)
		}
	}
	if _, err := os.Stat(home); err != nil {
		t.Fatalf("home disappeared: %v", err)
	}

	f := filepath.Join(dir, "note.txt")
	write(t, f, "one\ntwo\n")
	if res := fsCall(t, h.FileSaveHandler, "POST", "/", models.FileSaveReq{Path: f, Content: "one\ntwo\n"}); res["success"] != true {
		t.Fatalf("save failed: %v", res)
	}
	if res := fsCall(t, h.FilePatchHandler, "POST", "/", models.FilePatchReq{Path: f, StartLine: 2, EndLine: 2, Replacement: "three"}); res["success"] != true {
		t.Fatalf("patch failed: %v", res)
	}
	if b, _ := os.ReadFile(f); string(b) != "one\nthree\n" {
		t.Fatalf("patch content: %q", b)
	}
}
