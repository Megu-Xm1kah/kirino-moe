package codex

import (
	"context"
	"encoding/json"
	"io"
	"net/http"
	"regexp"
	"strings"
	"time"
)

type cliCommandRunner func(context.Context, ...string) ([]byte, error)

func (m *Manager) runCLICommand(ctx context.Context, args ...string) ([]byte, error) {
	bin, err := m.ResolveBinary()
	if err != nil {
		return nil, err
	}
	cmd := m.command(ctx, bin, args...)
	cmd.Dir = m.WorkspaceDir
	return cmd.Output()
}

var featureName = regexp.MustCompile(`^[a-zA-Z0-9_][a-zA-Z0-9_-]*(\.[a-zA-Z0-9_][a-zA-Z0-9_-]*)*$`)

type cliFeature struct {
	Name    string `json:"name"`
	Stage   string `json:"stage"`
	Enabled bool   `json:"enabled"`
}

func parseFeatures(output string) []cliFeature {
	features := []cliFeature{}
	for _, line := range strings.Split(output, "\n") {
		fields := strings.Fields(line)
		if len(fields) < 3 || !featureName.MatchString(fields[0]) {
			continue
		}
		last := len(fields) - 1
		if fields[last] != "true" && fields[last] != "false" {
			continue
		}
		features = append(features, cliFeature{fields[0], strings.Join(fields[1:last], " "), fields[last] == "true"})
	}
	return features
}

func handleCLIAction(w http.ResponseWriter, r *http.Request, run cliCommandRunner, group, action string) {
	args := []string{group, action}
	if group == "remote-control" {
		args = []string{group, "--json", action}
	} else if action != "list" {
		var body struct {
			Name string `json:"name"`
		}
		data, err := io.ReadAll(http.MaxBytesReader(w, r.Body, 4096))
		if err != nil || json.Unmarshal(data, &body) != nil || !featureName.MatchString(body.Name) {
			writeJSON(w, http.StatusBadRequest, map[string]any{"success": false, "error": "Invalid feature name"})
			return
		}
		args = append(args, body.Name)
	}
	ctx, cancel := context.WithTimeout(r.Context(), 45*time.Second)
	defer cancel()
	out, err := run(ctx, args...)
	resp := map[string]any{"success": err == nil, "output": string(out)}
	switch {
	case err != nil:
		resp["error"] = err.Error()
	case group == "remote-control":
		resp["result"] = nil
		if json.Valid(out) {
			resp["result"] = json.RawMessage(out)
		}
	case action == "list":
		resp["features"] = parseFeatures(string(out))
	}
	writeJSON(w, http.StatusOK, resp)
}
