// Package acp is the bridge's generic ACP harness loader: <home>/.antigem/harnesses.json
// describes ACP-speaking CLI harnesses, so plugging in a new one is a config
// entry instead of a Kotlin/Go/UI change and a new APK.
//
// A harness entry is data, never a shell line. The command is validated to a
// narrow argv word, and any process built here is exec.Command with argv
// (never sh -c). GET /api/acp/harnesses resolves the command with
// exec.LookPath and reports only id, name and whether it is installed: no env
// value is ever executed, logged or returned.
package acp

import (
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net/http"
	"os"
	"os/exec"
	"path/filepath"
	"regexp"
	"strings"
)

const (
	// maxHarnessesBytes caps harnesses.json: a small config, read bounded.
	maxHarnessesBytes = 1 << 20
	harnessesFileName = "harnesses.json"
)

var (
	// harnessIDPattern is the only shape a harness id may have.
	harnessIDPattern = regexp.MustCompile(`^[a-zA-Z0-9][a-zA-Z0-9._-]{0,63}$`)
	// commandPattern is the only shape a command may have: one argv word, either
	// a bare name or a path. Whitespace and every shell metacharacter are out.
	commandPattern = regexp.MustCompile(`^[A-Za-z0-9._/+-]+$`)
	// envNamePattern is the shape of each env_keys entry.
	envNamePattern = regexp.MustCompile(`^[A-Za-z_][A-Za-z0-9_]*$`)
)

// Harness is one entry of harnesses.json.
type Harness struct {
	ID           string   `json:"id"`
	Name         string   `json:"name"`
	Command      string   `json:"command"`
	Args         []string `json:"args,omitempty"`
	ProvidersCmd []string `json:"providers_cmd,omitempty"`
	EnvKeys      []string `json:"env_keys,omitempty"`
}

// harnessesFile is the on-disk document.
type harnessesFile struct {
	Harnesses []Harness `json:"harnesses"`
}

// publicHarness is what the app gets back: no command, args or env names.
type publicHarness struct {
	ID        string `json:"id"`
	Name      string `json:"name"`
	Installed bool   `json:"installed"`
}

// Loader serves the harness endpoints from <home>/.antigem/harnesses.json.
type Loader struct {
	homeDir string
}

// NewLoader builds a loader rooted at homeDir.
func NewLoader(homeDir string) *Loader {
	return &Loader{homeDir: homeDir}
}

// Path is the loader's config file.
func (l *Loader) Path() string {
	return filepath.Join(l.homeDir, ".antigem", harnessesFileName)
}

// Validate rejects anything that could smuggle a shell word, a traversal or an
// odd env name into a future launch.
func (h Harness) Validate() error {
	if !harnessIDPattern.MatchString(h.ID) {
		return errors.New("invalid harness id: use 1-64 letters, digits, '.', '_' or '-', starting with a letter or digit")
	}
	if strings.TrimSpace(h.Name) == "" {
		return errors.New("harness name is required")
	}
	if err := validateCommand(h.Command); err != nil {
		return err
	}
	for _, a := range append(append([]string{}, h.Args...), h.ProvidersCmd...) {
		if strings.ContainsRune(a, 0) {
			return errors.New("invalid argument: contains a NUL byte")
		}
	}
	for _, key := range h.EnvKeys {
		if !envNamePattern.MatchString(key) {
			// never echo the entry: a mistaken "KEY=value" would leak the value
			return errors.New("invalid env key: expected an environment variable name")
		}
	}
	return nil
}

// shellCommands are never a harness command: accepting one would let args turn
// the loader into `sh -c`, which it must never be.
var shellCommands = map[string]bool{
	"sh": true, "bash": true, "zsh": true, "dash": true, "ksh": true,
	"csh": true, "tcsh": true, "fish": true, "ash": true,
}

// validateCommand keeps a command to one argv word with no traversal.
func validateCommand(command string) error {
	if command == "" {
		return errors.New("harness command is required")
	}
	if strings.Contains(command, "..") {
		return errors.New("invalid command: path traversal is not allowed")
	}
	if !commandPattern.MatchString(command) {
		return errors.New("invalid command: whitespace and shell metacharacters are not allowed")
	}
	if strings.HasPrefix(command, "-") {
		return errors.New("invalid command: must not start with '-'")
	}
	if shellCommands[filepath.Base(command)] {
		return errors.New("invalid command: a shell is not a harness")
	}
	return nil
}

// NewCommand builds the harness process as argv, never through a shell.
func (h Harness) NewCommand() (*exec.Cmd, error) {
	if err := h.Validate(); err != nil {
		return nil, err
	}
	return exec.Command(h.Command, h.Args...), nil
}

// Installed resolves the command on PATH (or as a path) without executing it.
func (h Harness) Installed() bool {
	if h.Validate() != nil {
		return false
	}
	_, err := exec.LookPath(h.Command)
	return err == nil
}

// Load reads the harness list, at most maxHarnessesBytes of it. A missing file
// is an empty list. An oversized, unreadable, malformed or duplicate-id file is
// an error, and a partially decoded document is discarded.
func (l *Loader) Load() ([]Harness, error) {
	f, err := os.Open(l.Path())
	if errors.Is(err, os.ErrNotExist) {
		return nil, nil
	}
	if err != nil {
		return nil, err
	}
	defer func() { _ = f.Close() }()

	// one byte past the cap tells an oversized file apart from one exactly at it
	raw, err := io.ReadAll(io.LimitReader(f, maxHarnessesBytes+1))
	if err != nil {
		return nil, err
	}
	if len(raw) > maxHarnessesBytes {
		return nil, fmt.Errorf("harnesses.json exceeds %d bytes", maxHarnessesBytes)
	}
	if len(strings.TrimSpace(string(raw))) == 0 {
		return nil, nil
	}

	var doc harnessesFile
	if err := json.Unmarshal(raw, &doc); err != nil {
		// doc may hold a partial decode; it is dropped with the error
		return nil, fmt.Errorf("harnesses.json: %w", err)
	}
	seen := make(map[string]bool, len(doc.Harnesses))
	for _, h := range doc.Harnesses {
		if err := h.Validate(); err != nil {
			return nil, fmt.Errorf("harnesses.json: harness %q: %w", h.ID, err)
		}
		if seen[h.ID] {
			return nil, fmt.Errorf("harnesses.json: duplicate harness id %q", h.ID)
		}
		seen[h.ID] = true
	}
	return doc.Harnesses, nil
}

// ServeHTTP serves GET /api/acp/harnesses:
//
//	{"success":true,"harnesses":[{id,name,installed}]}
//
// installed comes from exec.LookPath, so nothing is run. No command, args, env
// name or env value is returned.
func (l *Loader) ServeHTTP(w http.ResponseWriter, req *http.Request) {
	if req.Method != http.MethodGet {
		w.Header().Set("Allow", http.MethodGet)
		writeJSON(w, http.StatusMethodNotAllowed, map[string]interface{}{"success": false, "error": "GET only"})
		return
	}
	list, err := l.Load()
	if err != nil {
		writeJSON(w, http.StatusInternalServerError, map[string]interface{}{"success": false, "error": err.Error()})
		return
	}
	out := make([]publicHarness, 0, len(list))
	for _, h := range list {
		out = append(out, publicHarness{ID: h.ID, Name: h.Name, Installed: h.Installed()})
	}
	writeJSON(w, http.StatusOK, map[string]interface{}{"success": true, "harnesses": out})
}

func writeJSON(w http.ResponseWriter, code int, v interface{}) {
	w.Header().Set("Content-Type", "application/json")
	w.WriteHeader(code)
	_ = json.NewEncoder(w).Encode(v)
}
