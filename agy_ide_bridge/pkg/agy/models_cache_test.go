package agy

import (
	"context"
	"encoding/json"
	"os"
	"path/filepath"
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
