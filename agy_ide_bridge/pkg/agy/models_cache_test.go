package agy

import (
	"context"
	"encoding/json"
	"os"
	"path/filepath"
	"strings"
	"testing"
	"time"
)

func TestModelsUsesMemoryAndDiskCacheWithoutStartingAGY(t *testing.T) {
	home := t.TempDir()
	m := NewManager(home, t.TempDir(), "")
	m.rememberModels([]modelInfo{{ModelID: "cached-model", Name: "Cached Model"}}, "cached-model")

	models, current, err := m.Models(context.Background())
	if err != nil || len(models) != 1 || models[0].ModelID != "cached-model" || current != "cached-model" {
		t.Fatalf("Models() from memory cache = %+v %q %v", models, current, err)
	}
	path := m.modelsCachePath()
	fi, err := os.Stat(path)
	if err != nil {
		t.Fatal(err)
	}
	if fi.Mode().Perm() != 0600 {
		t.Fatalf("models cache mode = %o, want 0600", fi.Mode().Perm())
	}

	// A fresh manager reads the disk cache without needing a binary or starting AGY.
	m2 := NewManager(home, t.TempDir(), "")
	models, current, err = m2.Models(context.Background())
	if err != nil || len(models) != 1 || models[0].ModelID != "cached-model" || current != "cached-model" {
		t.Fatalf("Models() from disk cache = %+v %q %v", models, current, err)
	}
}

func TestModelsIgnoresCorruptAndExpiredCache(t *testing.T) {
	home := t.TempDir()
	m := NewManager(home, t.TempDir(), "")
	if err := os.MkdirAll(filepath.Dir(m.modelsCachePath()), 0700); err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(m.modelsCachePath(), []byte("{bad json"), 0600); err != nil {
		t.Fatal(err)
	}
	if _, _, ok := m.readModelsCache(); ok {
		t.Fatal("corrupt models cache was accepted")
	}
	expired, err := json.Marshal(modelsCacheFile{
		Models:  []modelInfo{{ModelID: "old-model", Name: "Old"}},
		Current: "old-model",
		SavedAt: time.Now().Add(-modelsCacheTTL - time.Hour).UnixMilli(),
	})
	if err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(m.modelsCachePath(), expired, 0600); err != nil {
		t.Fatal(err)
	}
	if _, _, ok := m.readModelsCache(); ok {
		t.Fatal("expired models cache was accepted")
	}
}

func TestClearModelsCacheRemovesMemoryAndDisk(t *testing.T) {
	m := NewManager(t.TempDir(), t.TempDir(), "")
	m.rememberModels([]modelInfo{{ModelID: "cached-model", Name: "Cached Model"}}, "cached-model")
	m.clearModelsCache()
	if models, current := m.AvailableModels(); len(models) != 0 || current != "" {
		t.Fatalf("memory cache not cleared: %+v %q", models, current)
	}
	if _, err := os.Stat(m.modelsCachePath()); !os.IsNotExist(err) {
		t.Fatalf("models cache file still present: %v", err)
	}
}

func TestModelsExpiresMemoryAndLoadedDiskCache(t *testing.T) {
	fixed := time.Date(2026, 1, 2, 3, 4, 5, 0, time.UTC)
	oldNow := modelsNow
	modelsNow = func() time.Time { return fixed }
	t.Cleanup(func() { modelsNow = oldNow })

	home := t.TempDir()
	m := NewManager(home, t.TempDir(), "")
	m.rememberModels([]modelInfo{{ModelID: "cached-model", Name: "Cached Model"}}, "cached-model")
	m2 := NewManager(home, t.TempDir(), "")
	if models, current := m2.cachedModels(); len(models) != 1 || current != "cached-model" {
		t.Fatalf("disk cache did not load into memory: %+v %q", models, current)
	}
	fixed = fixed.Add(modelsCacheTTL + time.Hour)
	if models, current := m.cachedModels(); len(models) != 0 || current != "" {
		t.Fatalf("expired memory cache returned: %+v %q", models, current)
	}
	if models, current := m2.cachedModels(); len(models) != 0 || current != "" {
		t.Fatalf("expired loaded disk cache returned: %+v %q", models, current)
	}
	if models, current := m.AvailableModels(); len(models) != 0 || current != "" {
		t.Fatalf("expired AvailableModels returned: %+v %q", models, current)
	}
}

func TestClearModelsCacheSerializesWithRemember(t *testing.T) {
	m := NewManager(t.TempDir(), t.TempDir(), "")
	started := make(chan struct{})
	release := make(chan struct{})
	oldHook := beforeModelsCacheWrite
	beforeModelsCacheWrite = func() {
		close(started)
		<-release
	}
	t.Cleanup(func() { beforeModelsCacheWrite = oldHook })

	writeDone := make(chan struct{})
	go func() {
		m.rememberModels([]modelInfo{{ModelID: "cached-model", Name: "Cached Model"}}, "cached-model")
		close(writeDone)
	}()
	<-started
	clearDone := make(chan struct{})
	go func() {
		m.clearModelsCache()
		close(clearDone)
	}()
	select {
	case <-clearDone:
		t.Fatal("clearModelsCache bypassed an in-progress cache write")
	case <-time.After(50 * time.Millisecond):
	}
	close(release)
	<-writeDone
	select {
	case <-clearDone:
	case <-time.After(5 * time.Second):
		t.Fatal("clearModelsCache did not finish after the write")
	}
	if models, current := m.AvailableModels(); len(models) != 0 || current != "" {
		t.Fatalf("cache survived a clear after the write: %+v %q", models, current)
	}
	if _, err := os.Stat(m.modelsCachePath()); !os.IsNotExist(err) {
		t.Fatalf("models cache file survived clear: %v", err)
	}
}

func TestModelsRefusesDuringAccountChange(t *testing.T) {
	m := NewManager(t.TempDir(), t.TempDir(), "")
	m.rememberModels([]modelInfo{{ModelID: "cached-model", Name: "Cached Model"}}, "cached-model")
	calls := 0
	oldCLI := runAgyModelsCLI
	runAgyModelsCLI = func(context.Context, string) ([]modelInfo, string, error) {
		calls++
		return []modelInfo{{ModelID: "cli-model", Name: "CLI Model"}}, "", nil
	}
	t.Cleanup(func() { runAgyModelsCLI = oldCLI })

	m.accountGate.Lock()
	models, current, err := m.Models(context.Background())
	m.accountGate.Unlock()
	if err == nil || !strings.Contains(err.Error(), "account change in progress") {
		t.Fatalf("Models during account change = %+v %q %v, want account-change error", models, current, err)
	}
	if len(models) != 0 || current != "" || calls != 0 {
		t.Fatalf("Models read cache/CLI during account change: %+v %q calls=%d", models, current, calls)
	}
	models, current, err = m.Models(context.Background())
	if err != nil || len(models) != 1 || models[0].ModelID != "cached-model" || current != "cached-model" {
		t.Fatalf("Models after account change = %+v %q %v", models, current, err)
	}
	if calls != 0 {
		t.Fatalf("CLI fallback called %d times despite cached catalog", calls)
	}
}

func TestSuccessfulInstallAndUpdateClearModelsCache(t *testing.T) {
	oldInstall := runAgyInstallJob
	t.Cleanup(func() { runAgyInstallJob = oldInstall })
	for _, kind := range []string{"install", "update"} {
		t.Run(kind, func(t *testing.T) {
			m, _ := newTestManager(t)
			ctx := context.Background()
			if _, err := m.Ensure(ctx); err != nil {
				t.Fatal(err)
			}
			m.rememberModels([]modelInfo{{ModelID: "cached-model", Name: "Cached Model"}}, "cached-model")
			if _, err := os.Stat(m.modelsCachePath()); err != nil {
				t.Fatalf("cache file missing before %s: %v", kind, err)
			}
			runAgyInstallJob = func(context.Context, *Manager) (bool, error) { return true, nil }
			cancelCtx, cancel := context.WithCancel(ctx)
			m.runJob(cancelCtx, cancel, kind)
			if m.Running() {
				t.Fatalf("%s did not stop AGY after a real change", kind)
			}
			if models, current := m.AvailableModels(); len(models) != 0 || current != "" {
				t.Fatalf("%s left memory cache: %+v %q", kind, models, current)
			}
			if _, err := os.Stat(m.modelsCachePath()); !os.IsNotExist(err) {
				t.Fatalf("%s left disk cache: %v", kind, err)
			}
			if m.job.Message != "updated" {
				t.Fatalf("%s job message = %q, want updated", kind, m.job.Message)
			}
		})
	}
}
