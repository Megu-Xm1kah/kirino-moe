package agy

import (
	"fmt"
	"os"
	"path/filepath"
	"runtime"
	"strings"
	"sync"
	"testing"
)

func resetSessionBusForTest(t *testing.T) {
	t.Helper()
	ShutdownSessionBus()
	oldEnv, hadEnv := os.LookupEnv("DBUS_SESSION_BUS_ADDRESS")
	_ = os.Unsetenv("DBUS_SESSION_BUS_ADDRESS")
	t.Cleanup(func() {
		ShutdownSessionBus()
		if hadEnv {
			_ = os.Setenv("DBUS_SESSION_BUS_ADDRESS", oldEnv)
		} else {
			_ = os.Unsetenv("DBUS_SESSION_BUS_ADDRESS")
		}
	})
}

func writeFakeDBusDaemon(t *testing.T, dir, countFile, addr string) {
	t.Helper()
	scriptPath := filepath.Join(dir, "dbus-daemon")
	script := fmt.Sprintf(`#!/bin/sh
echo "$$" >> %q
echo %q
trap 'exit 0' TERM INT
while :; do
  sleep 1
done
`, countFile, addr)
	if err := os.WriteFile(scriptPath, []byte(script), 0o755); err != nil {
		t.Fatalf("write fake dbus-daemon: %v", err)
	}
}

func TestEnsureSessionBusRespectsExistingEnv(t *testing.T) {
	if runtime.GOOS == "windows" {
		t.Skip("shell stub test is unix-only")
	}
	resetSessionBusForTest(t)

	dir := t.TempDir()
	countFile := filepath.Join(dir, "spawns")
	writeFakeDBusDaemon(t, dir, countFile, "unix:path=/tmp/fake")
	t.Setenv("PATH", dir+string(os.PathListSeparator)+os.Getenv("PATH"))
	t.Setenv("DBUS_SESSION_BUS_ADDRESS", "unix:path=/already-set")

	got := EnsureSessionBus()
	if got != "unix:path=/already-set" {
		t.Fatalf("got %q, want %q", got, "unix:path=/already-set")
	}
	if _, err := os.Stat(countFile); !os.IsNotExist(err) {
		t.Fatalf("expected fake dbus-daemon not to be spawned")
	}
}

func TestEnsureSessionBusSingleDaemonAndShutdown(t *testing.T) {
	if runtime.GOOS == "windows" {
		t.Skip("shell stub test is unix-only")
	}
	resetSessionBusForTest(t)

	dir := t.TempDir()
	countFile := filepath.Join(dir, "spawns")
	wantAddr := "unix:path=" + filepath.Join(dir, "bus.sock")
	writeFakeDBusDaemon(t, dir, countFile, wantAddr)
	t.Setenv("PATH", dir+string(os.PathListSeparator)+os.Getenv("PATH"))

	const workers = 8
	results := make([]string, workers)
	var wg sync.WaitGroup
	wg.Add(workers)
	for i := 0; i < workers; i++ {
		go func(idx int) {
			defer wg.Done()
			results[idx] = EnsureSessionBus()
		}(i)
	}
	wg.Wait()

	for i, got := range results {
		if got != wantAddr {
			t.Fatalf("worker %d got %q, want %q", i, got, wantAddr)
		}
	}

	raw, err := os.ReadFile(countFile)
	if err != nil {
		t.Fatalf("read count file: %v", err)
	}
	lines := strings.Fields(string(raw))
	if len(lines) != 1 {
		t.Fatalf("expected 1 spawned daemon, got %d (%q)", len(lines), string(raw))
	}

	ShutdownSessionBus()
	if got := os.Getenv("DBUS_SESSION_BUS_ADDRESS"); got != "" {
		t.Fatalf("expected DBUS_SESSION_BUS_ADDRESS to be unset after shutdown, got %q", got)
	}
	ShutdownSessionBus() // idempotent

	// Verify a subsequent EnsureSessionBus() starts a fresh daemon.
	if got := EnsureSessionBus(); got != wantAddr {
		t.Fatalf("restart got %q, want %q", got, wantAddr)
	}
	raw, err = os.ReadFile(countFile)
	if err != nil {
		t.Fatalf("read count file after restart: %v", err)
	}
	lines = strings.Fields(string(raw))
	if len(lines) != 2 {
		t.Fatalf("expected 2 total spawned daemons after restart, got %d (%q)", len(lines), string(raw))
	}
}
