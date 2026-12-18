package main

import (
	"net/http"
	"os"
	"strings"
	"testing"
)

// The fx route is mounted behind the same token as the other harnesses.
func TestFxRouteWiring(t *testing.T) {
	exe, err := os.Executable()
	if err != nil {
		t.Fatal(err)
	}
	// Any executable will do: the request never upgrades, so nothing starts.
	t.Setenv("FX_DS_BIN", exe)
	h := testHandler(t)

	if rec := do(h, http.MethodGet, "/api/fx/acp?provider=nano", nil); rec.Code != http.StatusUnauthorized {
		t.Fatalf("without credentials: status = %d, want 401", rec.Code)
	}

	// Authenticated but not an upgrade: gorilla answers 400, not 401/404,
	// proving the request reached the fx manager.
	rec := do(h, http.MethodGet, "/api/fx/acp?provider=nano&token="+testToken, nil)
	if rec.Code == http.StatusUnauthorized || rec.Code == http.StatusNotFound {
		t.Fatalf("with token: status = %d, want the manager's upgrade error", rec.Code)
	}

	// The provider is checked by the manager before any upgrade.
	rec = do(h, http.MethodGet, "/api/fx/acp?provider=other&token="+testToken, nil)
	if rec.Code != http.StatusBadRequest || !strings.Contains(rec.Body.String(), "provider") {
		t.Fatalf("bad provider: status = %d, body = %s", rec.Code, rec.Body.String())
	}
}
