package opencode

import (
	"context"
	"encoding/json"
	"fmt"
	"io"
	"net/http"
	"net/url"
	"os"
	"regexp"
	"strconv"
	"strings"
	"time"
	"unicode"
)

var (
	machineName = regexp.MustCompile("^[A-Za-z0-9][A-Za-z0-9_.-]{0,127}$")
	ansiEscape  = regexp.MustCompile("\x1b\\[[0-?]*[ -/]*[@-~]")
	pairLink    = regexp.MustCompile("https?://[^\\s<>\"\\x00-\\x1f]+")
)

func safeArgument(s string) bool {
	return s != "" && !strings.HasPrefix(s, "-") && strings.IndexFunc(s, func(c rune) bool { return unicode.IsSpace(c) || unicode.IsControl(c) }) < 0
}

func validPairURL(s string) bool {
	u, err := url.Parse(s)
	return err == nil && safeArgument(s) && (strings.HasPrefix(s, "https://") || strings.HasPrefix(s, "http://")) && u.Hostname() != "" && u.User == nil
}

func (m *Manager) runFeature(ctx context.Context, args ...string) (string, error) {
	ctx, cancel := context.WithTimeout(ctx, 2*time.Minute)
	defer cancel()
	password := ""
	if (args[0] == "pair" || args[0] == "machine") && m.Running() {
		base, pw := m.target()
		password = pw
		args = append(args, "--server", base.String())
	}
	if m.featureCLI != nil {
		return m.featureCLI(ctx, args...)
	}
	bin, err := m.ResolveBinary()
	if err != nil {
		return "", err
	}
	cmd, err := m.command(ctx, bin, args...)
	if err != nil {
		return "", err
	}
	cmd.Dir = m.HomeDir
	if fi, e := os.Stat(m.WorkspaceDir); e == nil && fi.IsDir() {
		cmd.Dir = m.WorkspaceDir
	}
	cmd.Env = append(cmd.Env, "NO_COLOR=1", "OPENCODE_DISABLE_AUTOUPDATE=1")
	if password != "" {
		cmd.Env = append(cmd.Env, "OPENCODE_SERVER_PASSWORD="+password)
	}
	if _, err := os.Stat(m.configPath()); err == nil {
		cmd.Env = append(cmd.Env, "OPENCODE_CONFIG="+m.configPath())
	}
	cmd.WaitDelay = 2 * time.Second
	var stderr strings.Builder
	cmd.Stderr = &stderr
	stdout, err := cmd.Output()
	clean := func(s string) string { return strings.TrimSpace(ansiEscape.ReplaceAllString(s, "")) }
	if ctx.Err() != nil {
		return "", ctx.Err()
	}
	if err != nil {
		return "", fmt.Errorf("opencode: %w %s", err, clean(stderr.String()+string(stdout)))
	}
	if args[0] != "stats" {
		stdout = append(stdout, ("\n" + stderr.String())...)
	}
	return clean(string(stdout)), nil
}

func (m *Manager) reloadLive(ctx context.Context) error {
	ctx, cancel := context.WithTimeout(ctx, 10*time.Second)
	defer cancel()
	return m.callLive(ctx, "POST", "/api/location/reload", nil, nil)
}

func featureError(w http.ResponseWriter, status int, err error) {
	writeJSON(w, status, map[string]any{"success": false, "error": err.Error()})
}

func (m *Manager) serveFeature(w http.ResponseWriter, r *http.Request, path string) bool {
	method := "POST"
	switch path {
	case "/plugins", "/machines", "/stats":
		method = "GET"
	case "/reload", "/pair", "/plugins/add", "/plugins/check", "/plugins/update", "/plugins/remove", "/machines/add", "/machines/remove", "/machines/update":
	default:
		return false
	}
	w.Header().Set("Cache-Control", "no-store")
	if r.Method != method {
		w.Header().Set("Allow", method)
		featureError(w, 405, fmt.Errorf("expected %s", method))
		return true
	}
	ctx := r.Context()
	switch path {
	case "/stats":
		m.featureStats(w, r)
	case "/reload":
		if !m.Running() {
			writeJSON(w, 200, map[string]any{"success": true, "reloaded": false, "message": "OpenCode server is not running; config will load on next start"})
		} else if err := m.reloadLive(ctx); err != nil {
			featureError(w, 502, err)
		} else {
			writeJSON(w, 200, map[string]any{"success": true, "reloaded": true})
		}
	default:
		m.featureAction(w, r, path)
	}
	return true
}

func (m *Manager) featureAction(w http.ResponseWriter, r *http.Request, path string) {
	group, action, _ := strings.Cut(path[1:], "/")
	var input struct {
		Pkg, Name, URL string
		Remote         bool
	}
	if r.Method == "POST" && action != "check" {
		dec := json.NewDecoder(http.MaxBytesReader(w, r.Body, 16384))
		dec.DisallowUnknownFields()
		err := dec.Decode(&input)
		if !(err == io.EOF && action == "update") && (err != nil || dec.Decode(new(any)) != io.EOF) {
			featureError(w, 400, fmt.Errorf("invalid request body"))
			return
		}
	}
	args := []string{"pair"}
	if group == "pair" {
		if input.URL != "" {
			if !validPairURL(input.URL) {
				featureError(w, 400, fmt.Errorf("invalid url"))
				return
			}
			args = append(args, "--url", input.URL)
		} else if input.Remote {
			args = append(args, "--remote", "--yes")
		}
	} else {
		if action == "" {
			action = "list"
		}
		args = []string{strings.TrimSuffix(group, "s"), action}
		if action != "list" && action != "check" {
			value := input.Pkg
			valid := safeArgument(value)
			if group == "machines" {
				value = input.Name
				valid = machineName.MatchString(value)
			}
			if valid {
				args = append(args, value)
			} else if group == "machines" && action == "update" && value == "" {
				args = append(args, "--all")
			} else if action != "update" || value != "" {
				featureError(w, 400, fmt.Errorf("invalid package or machine name"))
				return
			}
		}
	}
	out, err := m.runFeature(r.Context(), args...)
	if err != nil {
		featureError(w, 502, err)
		return
	}
	res := map[string]any{"success": true, "output": out}
	switch {
	case group == "pair":
		res["links"] = append([]string{}, pairLink.FindAllString(out, -1)...)
	case action == "list":
		pluginTable := false
		ids := []string{}
		items := []map[string]string{}
		for _, line := range strings.Split(ansiEscape.ReplaceAllString(out, ""), "\n") {
			display := strings.TrimSpace(line)
			fields := strings.Fields(display)
			if len(fields) == 0 {
				continue
			}
			id := fields[0]
			if group == "machines" {
				if !machineName.MatchString(id) || len(fields) < 2 {
					continue
				}
				switch fields[1] {
				case "online", "offline", "unpaired", "incompatible":
				default:
					continue
				}
			} else if strings.EqualFold(strings.Join(fields, " "), "ID VERSION SOURCE") {
				pluginTable = true
				continue
			} else if !pluginTable || !safeArgument(id) || len(fields) < 3 ||
				!strings.HasPrefix(display[len(id):], "  ") {
				continue
			}
			ids = append(ids, id)
			items = append(items, map[string]string{"id": id, "display": display})
		}
		res[group], res["items"] = ids, items
	case group == "plugins" && action != "check":
		m.reloadQuietly(r.Context())
	}
	writeJSON(w, 200, res)
}

func (m *Manager) featureStats(w http.ResponseWriter, r *http.Request) {
	q, err := url.ParseQuery(r.URL.RawQuery)
	if err != nil || len(q["days"]) > 1 || len(q["project"]) > 1 {
		featureError(w, 400, fmt.Errorf("invalid query"))
		return
	}
	params := url.Values{"tools": {"detail"}}
	args := []string{"stats", "--json", "--full", "--standalone"}
	if q.Get("days") == "" {
		args = append(args, "--all")
	} else {
		days, e := strconv.ParseUint(q.Get("days"), 10, 63)
		if e != nil || days > (1<<63-1)/86400000 {
			featureError(w, 400, fmt.Errorf("invalid days"))
			return
		}
		args = append(args, "--days", q.Get("days"))
		now := time.Now()
		offsetDays := 0
		if days > 1 {
			offsetDays = int(days - 1)
		}
		from := time.Date(now.Year(), now.Month(), now.Day(), 0, 0, 0, 0, now.Location()).AddDate(0, 0, -offsetDays).UnixMilli()
		params.Set("from", strconv.FormatInt(from, 10))
	}
	if project := q.Get("project"); project != "" {
		if !safeArgument(project) {
			featureError(w, 400, fmt.Errorf("invalid project"))
			return
		}
		args = append(args, "--project", project)
		params.Set("project", project)
	}
	var data json.RawMessage
	source := "server"
	if m.Running() {
		err = m.callLive(r.Context(), "GET", "/api/experimental/session/stats?"+params.Encode(), nil, &data)
	} else {
		source = "cli"
		var out string
		out, err = m.runFeature(r.Context(), args...)
		data = json.RawMessage(out)
	}
	if err == nil && !json.Valid(data) {
		err = fmt.Errorf("invalid stats JSON")
	}
	if err != nil {
		featureError(w, 502, err)
		return
	}
	writeJSON(w, 200, map[string]any{"success": true, "source": source, "data": data})
}
