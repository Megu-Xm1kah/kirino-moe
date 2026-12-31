package handlers

import (
	"testing"
)

func TestDebugMaskerHidesSecrets(t *testing.T) {
	h := &Handler{SecToken: "abcdefghijkl"}
	mask := h.debugMasker("csrf-value-123")
	in := "x-agabcdefghijkl_9qx abcdefghijkl csrf-value-123"
	if out := mask(in); out != "<framed-header> <token> <csrf>" {
		t.Fatalf("got %q", out)
	}
	if out := mask("Open in your browser: http://localhost:1239/#t=54cabc12 and ?token=x&a=1"); out != "Open in your browser: http://localhost:1239/#t=<hidden> and ?token=<hidden>&a=1" {
		t.Fatalf("got %q", out)
	}
}
