package opencode

import (
	"bytes"
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"net/http"
	"os"
	"os/exec"
	"path/filepath"
	"sort"
	"strings"
	"time"
)

const (
	maxAutoConfigBackups = 10
	autoConfigBackupPref = "opencode.jsonc.auto-"
)

func (m *Manager) userOpencodeConfigPath() string {
	return filepath.Join(m.HomeDir, ".config", "opencode", "opencode.jsonc")
}

func (m *Manager) userOpencodeBackupDir() string {
	return filepath.Join(m.HomeDir, ".config", "opencode", "backup")
}

func (m *Manager) userPrivacyJSONPath() string {
	return filepath.Join(m.HomeDir, ".config", "opencode", "privacy.json")
}

func (m *Manager) privacyCtlPath() string {
	return filepath.Join(m.HomeDir, ".local", "bin", "privacyctl")
}

func (m *Manager) privacyGatewayBinPath() string {
	return filepath.Join(m.HomeDir, ".local", "bin", "privacy-gateway")
}

func isExecutableFile(path string) bool {
	st, err := os.Stat(path)
	if err != nil || st.IsDir() {
		return false
	}
	return st.Mode()&0111 != 0
}

func (m *Manager) privacyAvailable() bool {
	return isExecutableFile(m.privacyCtlPath()) && isExecutableFile(m.privacyGatewayBinPath())
}

func (m *Manager) readPrivacyLevels() map[string]string {
	out := map[string]string{}
	raw, err := os.ReadFile(m.userPrivacyJSONPath())
	if err != nil {
		return out
	}
	var parsed map[string]interface{}
	if err := json.Unmarshal(raw, &parsed); err != nil {
		return out
	}
	for pid, val := range parsed {
		switch v := val.(type) {
		case string:
			lvl := strings.ToLower(strings.TrimSpace(v))
			if lvl == "basic" || lvl == "balanced" || lvl == "strict" {
				out[pid] = lvl
			}
		case []interface{}:
			picked := ""
			for _, item := range v {
				s, ok := item.(string)
				if !ok {
					continue
				}
				lvl := strings.ToLower(strings.TrimSpace(s))
				if lvl == "balanced" {
					picked = lvl
					break
				}
				if lvl == "basic" || lvl == "strict" {
					picked = lvl
				}
			}
			if picked != "" {
				out[pid] = picked
			}
		}
	}
	return out
}

func (m *Manager) runPrivacyCtlSet(ctx context.Context, providerID, level string) error {
	ctl := m.privacyCtlPath()
	if !isExecutableFile(ctl) {
		return errors.New("privacyctl is not installed")
	}
	runCtx, cancel := context.WithTimeout(ctx, 20*time.Second)
	defer cancel()
	cmd := exec.CommandContext(runCtx, ctl, "set", providerID, level)
	cmd.Dir = m.HomeDir
	cmd.Env = append(os.Environ(), "HOME="+m.HomeDir)
	out, err := cmd.CombinedOutput()
	if err != nil {
		msg := strings.TrimSpace(string(out))
		if msg == "" {
			msg = err.Error()
		}
		return errors.New(msg)
	}
	return nil
}

// handlePrivacy serves GET|POST /api/opencode/privacy for the host this bridge runs on.
func (m *Manager) handlePrivacy(w http.ResponseWriter, r *http.Request) {
	switch r.Method {
	case http.MethodGet:
		writeJSON(w, http.StatusOK, map[string]interface{}{
			"success":   true,
			"available": m.privacyAvailable(),
			"levels":    m.readPrivacyLevels(),
		})
	case http.MethodPost:
		var body struct {
			ProviderID string `json:"provider_id"`
			Level      string `json:"level"`
		}
		if err := json.NewDecoder(http.MaxBytesReader(w, r.Body, 32*1024)).Decode(&body); err != nil {
			writeJSON(w, http.StatusOK, map[string]interface{}{"success": false, "error": "invalid request body"})
			return
		}
		pid := strings.TrimSpace(body.ProviderID)
		lvl := strings.ToLower(strings.TrimSpace(body.Level))
		if pid == "" {
			writeJSON(w, http.StatusOK, map[string]interface{}{"success": false, "error": "provider_id is required"})
			return
		}
		if lvl != "off" && lvl != "basic" && lvl != "balanced" && lvl != "strict" {
			writeJSON(w, http.StatusOK, map[string]interface{}{"success": false, "error": "invalid privacy level"})
			return
		}
		m.provMu.Lock()
		err := m.runPrivacyCtlSet(r.Context(), pid, lvl)
		m.provMu.Unlock()
		if err != nil {
			writeJSON(w, http.StatusOK, map[string]interface{}{"success": false, "error": err.Error()})
			return
		}
		writeJSON(w, http.StatusOK, map[string]interface{}{
			"success":   true,
			"available": m.privacyAvailable(),
			"levels":    m.readPrivacyLevels(),
		})
	default:
		writeJSON(w, http.StatusMethodNotAllowed, map[string]interface{}{"success": false, "error": "method not allowed"})
	}
}

// stripJSONC removes // and /* */ comments and trailing commas outside quoted strings.
func stripJSONC(raw string) string {
	var noComments strings.Builder
	noComments.Grow(len(raw))
	inStr := false
	escaped := false
	for i := 0; i < len(raw); {
		c := raw[i]
		if inStr {
			noComments.WriteByte(c)
			if escaped {
				escaped = false
			} else if c == '\\' {
				escaped = true
			} else if c == '"' {
				inStr = false
			}
			i++
			continue
		}
		if c == '"' {
			inStr = true
			noComments.WriteByte(c)
			i++
		} else if c == '/' && i+1 < len(raw) && raw[i+1] == '/' {
			i += 2
			for i < len(raw) && raw[i] != '\n' && raw[i] != '\r' {
				i++
			}
		} else if c == '/' && i+1 < len(raw) && raw[i+1] == '*' {
			i += 2
			for i+1 < len(raw) && !(raw[i] == '*' && raw[i+1] == '/') {
				i++
			}
			if i+2 <= len(raw) {
				i += 2
			} else {
				i = len(raw)
			}
		} else {
			noComments.WriteByte(c)
			i++
		}
	}

	cleaned := noComments.String()
	var out strings.Builder
	out.Grow(len(cleaned))
	inStr = false
	escaped = false
	for i := 0; i < len(cleaned); {
		c := cleaned[i]
		if inStr {
			out.WriteByte(c)
			if escaped {
				escaped = false
			} else if c == '\\' {
				escaped = true
			} else if c == '"' {
				inStr = false
			}
			i++
			continue
		}
		if c == '"' {
			inStr = true
			out.WriteByte(c)
			i++
		} else if c == ',' {
			j := i + 1
			for j < len(cleaned) && (cleaned[j] == ' ' || cleaned[j] == '\t' || cleaned[j] == '\n' || cleaned[j] == '\r') {
				j++
			}
			if j < len(cleaned) && (cleaned[j] == '}' || cleaned[j] == ']') {
				i++
			} else {
				out.WriteByte(c)
				i++
			}
		} else {
			out.WriteByte(c)
			i++
		}
	}
	return out.String()
}

func parseJSONObject(raw string) (map[string]interface{}, error) {
	dec := json.NewDecoder(strings.NewReader(stripJSONC(raw)))
	dec.UseNumber()
	var obj map[string]interface{}
	if err := dec.Decode(&obj); err != nil {
		return nil, err
	}
	if obj == nil {
		return nil, errors.New("expected a JSON object")
	}
	return obj, nil
}

func marshalPrettyJSON(v interface{}) (string, error) {
	var buf bytes.Buffer
	enc := json.NewEncoder(&buf)
	enc.SetEscapeHTML(false)
	enc.SetIndent("", "  ")
	if err := enc.Encode(v); err != nil {
		return "", err
	}
	return strings.TrimRight(buf.String(), "\n"), nil
}

func (m *Manager) readUserOpencodeRoot() (map[string]interface{}, error) {
	raw, err := os.ReadFile(m.userOpencodeConfigPath())
	if err != nil {
		return nil, err
	}
	return parseJSONObject(string(raw))
}

func atomicWritePrivateBytes(path string, content []byte) error {
	if err := os.MkdirAll(filepath.Dir(path), 0700); err != nil {
		return err
	}
	tmp := fmt.Sprintf("%s.tmp.%d", path, time.Now().UnixNano())
	if err := os.WriteFile(tmp, content, 0600); err != nil {
		return err
	}
	if err := os.Rename(tmp, path); err != nil {
		_ = os.Remove(tmp)
		return err
	}
	return nil
}

func (m *Manager) createOpencodeConfigBackup() (string, error) {
	src := m.userOpencodeConfigPath()
	raw, err := os.ReadFile(src)
	if err != nil {
		if errors.Is(err, os.ErrNotExist) {
			return "", nil
		}
		return "", err
	}
	dir := m.userOpencodeBackupDir()
	if err := os.MkdirAll(dir, 0700); err != nil {
		return "", err
	}
	name := autoConfigBackupPref + time.Now().Format("20060102-150405.000")
	dst := filepath.Join(dir, name)
	if err := os.WriteFile(dst, raw, 0600); err != nil {
		return "", err
	}
	entries, err := os.ReadDir(dir)
	if err == nil {
		type bfile struct {
			name string
			mod  time.Time
		}
		var autos []bfile
		for _, e := range entries {
			if e.IsDir() || !strings.HasPrefix(e.Name(), autoConfigBackupPref) {
				continue
			}
			if info, err := e.Info(); err == nil {
				autos = append(autos, bfile{name: e.Name(), mod: info.ModTime()})
			}
		}
		sort.Slice(autos, func(i, j int) bool { return autos[i].mod.After(autos[j].mod) })
		for i := maxAutoConfigBackups; i < len(autos); i++ {
			_ = os.Remove(filepath.Join(dir, autos[i].name))
		}
	}
	return name, nil
}

// handleConfigBlocks serves GET|PUT|DELETE /api/opencode/config-blocks and POST /api/opencode/config-blocks/restore.
func (m *Manager) handleConfigBlocks(w http.ResponseWriter, r *http.Request, sub string) {
	if sub == "restore" && r.Method == http.MethodPost {
		var body struct {
			Backup string `json:"backup"`
		}
		if err := json.NewDecoder(http.MaxBytesReader(w, r.Body, 16*1024)).Decode(&body); err != nil {
			writeJSON(w, http.StatusOK, map[string]interface{}{"success": false, "error": "invalid request body"})
			return
		}
		name := strings.TrimSpace(body.Backup)
		if name == "" || filepath.Base(name) != name || strings.Contains(name, "..") {
			writeJSON(w, http.StatusOK, map[string]interface{}{"success": false, "error": "invalid backup name"})
			return
		}
		m.provMu.Lock()
		defer m.provMu.Unlock()
		src := filepath.Join(m.userOpencodeBackupDir(), name)
		raw, err := os.ReadFile(src)
		if err != nil {
			writeJSON(w, http.StatusOK, map[string]interface{}{"success": false, "error": err.Error()})
			return
		}
		if _, err := parseJSONObject(string(raw)); err != nil {
			writeJSON(w, http.StatusOK, map[string]interface{}{"success": false, "error": "backup is invalid JSON: " + err.Error()})
			return
		}
		if err := atomicWritePrivateBytes(m.userOpencodeConfigPath(), raw); err != nil {
			writeJSON(w, http.StatusOK, map[string]interface{}{"success": false, "error": err.Error()})
			return
		}
		writeJSON(w, http.StatusOK, map[string]interface{}{"success": true})
		return
	}
	if sub != "" {
		writeJSON(w, http.StatusNotFound, map[string]interface{}{"success": false, "error": "unknown config-blocks endpoint"})
		return
	}

	switch r.Method {
	case http.MethodGet:
		pid := strings.TrimSpace(r.URL.Query().Get("provider_id"))
		mid := strings.TrimSpace(r.URL.Query().Get("model_id"))
		root, err := m.readUserOpencodeRoot()
		if err != nil {
			if errors.Is(err, os.ErrNotExist) && pid == "" {
				writeJSON(w, http.StatusOK, map[string]interface{}{
					"success":      true,
					"provider_ids": []string{},
					"model_keys":   []string{},
				})
				return
			}
			writeJSON(w, http.StatusOK, map[string]interface{}{"success": false, "error": err.Error()})
			return
		}
		providers, _ := root["providers"].(map[string]interface{})
		if pid == "" {
			pIDs := make([]string, 0, len(providers))
			mKeys := make([]string, 0)
			for pKey, pVal := range providers {
				pObj, ok := pVal.(map[string]interface{})
				if !ok {
					continue
				}
				pIDs = append(pIDs, pKey)
				if models, ok := pObj["models"].(map[string]interface{}); ok {
					for mKey := range models {
						mKeys = append(mKeys, pKey+"/"+mKey)
					}
				}
			}
			sort.Strings(pIDs)
			sort.Strings(mKeys)
			writeJSON(w, http.StatusOK, map[string]interface{}{
				"success":      true,
				"provider_ids": pIDs,
				"model_keys":   mKeys,
			})
			return
		}
		pObj, ok := providers[pid].(map[string]interface{})
		if !ok {
			writeJSON(w, http.StatusOK, map[string]interface{}{"success": false, "error": "provider not found in opencode.jsonc"})
			return
		}
		var target interface{} = pObj
		if mid != "" {
			models, ok := pObj["models"].(map[string]interface{})
			if !ok {
				writeJSON(w, http.StatusOK, map[string]interface{}{"success": false, "error": "provider has no models block"})
				return
			}
			mObj, ok := models[mid]
			if !ok {
				writeJSON(w, http.StatusOK, map[string]interface{}{"success": false, "error": "model not found in opencode.jsonc"})
				return
			}
			target = mObj
		}
		pretty, err := marshalPrettyJSON(target)
		if err != nil {
			writeJSON(w, http.StatusOK, map[string]interface{}{"success": false, "error": err.Error()})
			return
		}
		writeJSON(w, http.StatusOK, map[string]interface{}{"success": true, "json": pretty})

	case http.MethodPut:
		var body struct {
			ProviderID string `json:"provider_id"`
			ModelID    string `json:"model_id"`
			JSON       string `json:"json"`
		}
		if err := json.NewDecoder(http.MaxBytesReader(w, r.Body, 2*1024*1024)).Decode(&body); err != nil {
			writeJSON(w, http.StatusOK, map[string]interface{}{"success": false, "error": "invalid request body"})
			return
		}
		pid := strings.TrimSpace(body.ProviderID)
		mid := strings.TrimSpace(body.ModelID)
		if pid == "" {
			writeJSON(w, http.StatusOK, map[string]interface{}{"success": false, "error": "provider_id is required"})
			return
		}
		parsedBlock, err := parseJSONObject(body.JSON)
		if err != nil {
			writeJSON(w, http.StatusOK, map[string]interface{}{"success": false, "error": err.Error()})
			return
		}
		m.provMu.Lock()
		defer m.provMu.Unlock()
		root, err := m.readUserOpencodeRoot()
		if err != nil {
			writeJSON(w, http.StatusOK, map[string]interface{}{"success": false, "error": err.Error()})
			return
		}
		providers, ok := root["providers"].(map[string]interface{})
		if !ok {
			writeJSON(w, http.StatusOK, map[string]interface{}{"success": false, "error": "no providers object in opencode.jsonc"})
			return
		}
		if mid == "" {
			if _, exists := providers[pid]; !exists {
				writeJSON(w, http.StatusOK, map[string]interface{}{"success": false, "error": "provider not found in opencode.jsonc"})
				return
			}
			backupName, err := m.createOpencodeConfigBackup()
			if err != nil {
				writeJSON(w, http.StatusOK, map[string]interface{}{"success": false, "error": err.Error()})
				return
			}
			providers[pid] = parsedBlock
			pretty, err := marshalPrettyJSON(root)
			if err != nil {
				writeJSON(w, http.StatusOK, map[string]interface{}{"success": false, "error": err.Error()})
				return
			}
			if err := atomicWritePrivateBytes(m.userOpencodeConfigPath(), []byte(pretty+"\n")); err != nil {
				writeJSON(w, http.StatusOK, map[string]interface{}{"success": false, "error": err.Error()})
				return
			}
			writeJSON(w, http.StatusOK, map[string]interface{}{"success": true, "backup": backupName})
			return
		}
		pObj, ok := providers[pid].(map[string]interface{})
		if !ok {
			writeJSON(w, http.StatusOK, map[string]interface{}{"success": false, "error": "provider not found in opencode.jsonc"})
			return
		}
		models, ok := pObj["models"].(map[string]interface{})
		if !ok {
			writeJSON(w, http.StatusOK, map[string]interface{}{"success": false, "error": "provider has no models block"})
			return
		}
		if _, exists := models[mid]; !exists {
			writeJSON(w, http.StatusOK, map[string]interface{}{"success": false, "error": "model not found in opencode.jsonc"})
			return
		}
		backupName, err := m.createOpencodeConfigBackup()
		if err != nil {
			writeJSON(w, http.StatusOK, map[string]interface{}{"success": false, "error": err.Error()})
			return
		}
		models[mid] = parsedBlock
		pretty, err := marshalPrettyJSON(root)
		if err != nil {
			writeJSON(w, http.StatusOK, map[string]interface{}{"success": false, "error": err.Error()})
			return
		}
		if err := atomicWritePrivateBytes(m.userOpencodeConfigPath(), []byte(pretty+"\n")); err != nil {
			writeJSON(w, http.StatusOK, map[string]interface{}{"success": false, "error": err.Error()})
			return
		}
		writeJSON(w, http.StatusOK, map[string]interface{}{"success": true, "backup": backupName})

	case http.MethodDelete:
		var body struct {
			ProviderID string `json:"provider_id"`
			ModelID    string `json:"model_id"`
		}
		if err := json.NewDecoder(http.MaxBytesReader(w, r.Body, 32*1024)).Decode(&body); err != nil {
			writeJSON(w, http.StatusOK, map[string]interface{}{"success": false, "error": "invalid request body"})
			return
		}
		pid := strings.TrimSpace(body.ProviderID)
		mid := strings.TrimSpace(body.ModelID)
		if pid == "" {
			writeJSON(w, http.StatusOK, map[string]interface{}{"success": false, "error": "provider_id is required"})
			return
		}
		m.provMu.Lock()
		defer m.provMu.Unlock()
		if mid == "" && m.privacyAvailable() {
			if _, protected := m.readPrivacyLevels()[pid]; protected {
				_ = m.runPrivacyCtlSet(r.Context(), pid, "off")
			}
		}
		root, err := m.readUserOpencodeRoot()
		if err != nil {
			writeJSON(w, http.StatusOK, map[string]interface{}{"success": false, "error": err.Error()})
			return
		}
		providers, ok := root["providers"].(map[string]interface{})
		if !ok {
			writeJSON(w, http.StatusOK, map[string]interface{}{"success": false, "error": "no providers object in opencode.jsonc"})
			return
		}
		if mid == "" {
			if _, exists := providers[pid]; !exists {
				writeJSON(w, http.StatusOK, map[string]interface{}{"success": false, "error": "provider not found in opencode.jsonc"})
				return
			}
			backupName, err := m.createOpencodeConfigBackup()
			if err != nil {
				writeJSON(w, http.StatusOK, map[string]interface{}{"success": false, "error": err.Error()})
				return
			}
			delete(providers, pid)
			pretty, err := marshalPrettyJSON(root)
			if err != nil {
				writeJSON(w, http.StatusOK, map[string]interface{}{"success": false, "error": err.Error()})
				return
			}
			if err := atomicWritePrivateBytes(m.userOpencodeConfigPath(), []byte(pretty+"\n")); err != nil {
				writeJSON(w, http.StatusOK, map[string]interface{}{"success": false, "error": err.Error()})
				return
			}
			writeJSON(w, http.StatusOK, map[string]interface{}{"success": true, "backup": backupName})
			return
		}
		pObj, ok := providers[pid].(map[string]interface{})
		if !ok {
			writeJSON(w, http.StatusOK, map[string]interface{}{"success": false, "error": "provider not found in opencode.jsonc"})
			return
		}
		models, ok := pObj["models"].(map[string]interface{})
		if !ok {
			writeJSON(w, http.StatusOK, map[string]interface{}{"success": false, "error": "provider has no models block"})
			return
		}
		if _, exists := models[mid]; !exists {
			writeJSON(w, http.StatusOK, map[string]interface{}{"success": false, "error": "model not found in opencode.jsonc"})
			return
		}
		backupName, err := m.createOpencodeConfigBackup()
		if err != nil {
			writeJSON(w, http.StatusOK, map[string]interface{}{"success": false, "error": err.Error()})
			return
		}
		delete(models, mid)
		pretty, err := marshalPrettyJSON(root)
		if err != nil {
			writeJSON(w, http.StatusOK, map[string]interface{}{"success": false, "error": err.Error()})
			return
		}
		if err := atomicWritePrivateBytes(m.userOpencodeConfigPath(), []byte(pretty+"\n")); err != nil {
			writeJSON(w, http.StatusOK, map[string]interface{}{"success": false, "error": err.Error()})
			return
		}
		writeJSON(w, http.StatusOK, map[string]interface{}{"success": true, "backup": backupName})

	default:
		writeJSON(w, http.StatusMethodNotAllowed, map[string]interface{}{"success": false, "error": "method not allowed"})
	}
}
