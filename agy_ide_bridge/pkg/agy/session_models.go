package agy

import (
	"bufio"
	"bytes"
	"encoding/json"
	"io"
	"os"
	"path/filepath"
	"strings"
	"sync"
)

type sessionModelEntry struct {
	Model  string `json:"model"`
	Effort string `json:"effort"`
}

// sessionModelsMu guards reads/writes to session_models.json across Manager calls.
var sessionModelsMu sync.Mutex

func (m *Manager) sessionModelsPath() string {
	return filepath.Join(filepath.Dir(m.modelsCachePath()), "session_models.json")
}

func (m *Manager) saveSessionModel(id, model, effort string) {
	id = strings.TrimSpace(id)
	model = strings.TrimSpace(model)
	effort = strings.TrimSpace(effort)
	if id == "" || (model == "" && effort == "") {
		return
	}
	if m.HomeDir == "" {
		return
	}

	sessionModelsMu.Lock()
	defer sessionModelsMu.Unlock()

	path := m.sessionModelsPath()
	entries := readSessionModelsFile(path)
	if entries == nil {
		entries = map[string]sessionModelEntry{}
	}
	entries[id] = sessionModelEntry{Model: model, Effort: effort}
	data, err := json.MarshalIndent(entries, "", "  ")
	if err != nil {
		return
	}
	dir := filepath.Dir(path)
	if err := os.MkdirAll(dir, 0o700); err != nil {
		return
	}
	tmp, err := os.CreateTemp(dir, "session_models.*.tmp")
	if err != nil {
		return
	}
	tmpPath := tmp.Name()
	ok := false
	defer func() {
		if !ok {
			_ = os.Remove(tmpPath)
		}
	}()
	if _, err := tmp.Write(data); err != nil {
		_ = tmp.Close()
		return
	}
	if err := tmp.Chmod(0o600); err != nil {
		_ = tmp.Close()
		return
	}
	if err := tmp.Close(); err != nil {
		return
	}
	if err := os.Rename(tmpPath, path); err != nil {
		return
	}
	ok = true
}

func (m *Manager) savedSessionModel(id string) (model, effort string, ok bool) {
	id = strings.TrimSpace(id)
	if id == "" || m.HomeDir == "" {
		return "", "", false
	}
	sessionModelsMu.Lock()
	defer sessionModelsMu.Unlock()

	entries := readSessionModelsFile(m.sessionModelsPath())
	entry, found := entries[id]
	if !found || (entry.Model == "" && entry.Effort == "") {
		return "", "", false
	}
	return entry.Model, entry.Effort, true
}

func readSessionModelsFile(path string) map[string]sessionModelEntry {
	data, err := os.ReadFile(path)
	if err != nil {
		return nil
	}
	var entries map[string]sessionModelEntry
	if err := json.Unmarshal(data, &entries); err != nil {
		return nil
	}
	return entries
}

// transcriptLastModel scans agy's transcript_full.jsonl for the last
// PLANNER_RESPONSE entry with a non-empty model field.
func transcriptLastModel(homeDir, sessionID string) string {
	homeDir = strings.TrimSpace(homeDir)
	sessionID = strings.TrimSpace(sessionID)
	if homeDir == "" || sessionID == "" {
		return ""
	}
	if strings.Contains(sessionID, "/") || strings.Contains(sessionID, "\\") || strings.Contains(sessionID, "..") {
		return ""
	}
	path := filepath.Join(homeDir, ".gemini", "antigravity-cli", "brain", sessionID, ".system_generated", "logs", "transcript_full.jsonl")
	f, err := os.Open(path)
	if err != nil {
		return ""
	}
	defer f.Close()

	reader := bufio.NewReaderSize(f, 64*1024)
	var lastModel string
	for {
		line, err := reader.ReadBytes('\n')
		trimmed := bytes.TrimSpace(line)
		if len(trimmed) > 0 {
			var row struct {
				Type  string `json:"type"`
				Model string `json:"model"`
			}
			if json.Unmarshal(trimmed, &row) == nil && row.Type == "PLANNER_RESPONSE" {
				if m := strings.TrimSpace(row.Model); m != "" {
					lastModel = m
				}
			}
		}
		if err != nil {
			if err == io.EOF {
				break
			}
			return lastModel
		}
	}
	return lastModel
}
