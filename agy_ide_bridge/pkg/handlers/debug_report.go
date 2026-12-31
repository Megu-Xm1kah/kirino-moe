package handlers

import (
	"bytes"
	"context"
	"fmt"
	"io"
	"net"
	"net/http"
	"os"
	"path/filepath"
	"regexp"
	"runtime"
	"sort"
	"strconv"
	"strings"
	"sync"
	"time"

	"gemini-server/pkg/buildinfo"
	"gemini-server/pkg/security"
)

// GET /api/debug/report: everything the app's Settings → Troubleshoot page shows about this bridge, read when the page
// asks (never in the background). It only reads: files, /proc, the hub's own GetStatus (read-only), and, with net=1,
// a HEAD request to a few public hosts. Nothing is written, started or stopped.
//
//	net=1      check DNS + HTTPS to the hosts the agents use
//	log=N      last N lines of this run's log (default 400, at most 3000)
//
// The security token, the framed header name and the hub's CSRF value never appear in the answer (they are masked).

const (
	debugLogDefault = 400
	debugLogMax     = 3000
	debugLineMaxLen = 2000
	debugMaxProcs   = 80
)

var debugANSI = regexp.MustCompile(`\x1b\[[0-9;?]*[ -/]*[@-~]|\x1b\][^\x07]*\x07|\r`)

// a secret in a URL's query or fragment: agy prints its web page as http://localhost:<port>/#t=<token>
var debugURLSecret = regexp.MustCompile(`([#?&](?:t|token|key|auth|access_token|code)=)[^&\s#"']+`)

func (h *Handler) DebugReportHandler(w http.ResponseWriter, r *http.Request) {
	q := r.URL.Query()
	logLines := debugLogDefault
	if v, err := strconv.Atoi(q.Get("log")); err == nil && v >= 0 {
		logLines = v
	}
	if logLines > debugLogMax {
		logLines = debugLogMax
	}

	mask := h.debugMasker("")

	resp := map[string]interface{}{"success": true, "report_version": 1, "time_ms": time.Now().UnixMilli()}
	resp["bridge"] = h.debugBridgeInfo(mask)
	resp["system"] = debugSystemInfo(h.homeDir())

	procs := debugListProcs()
	resp["processes"] = debugInterestingProcs(procs, mask)

	ports := map[string]interface{}{}
	if h.Cfg != nil {
		ports["bridge"] = debugDial(h.Cfg.Port)
	}
	resp["ports"] = ports

	if q.Get("net") == "1" {
		resp["net"] = debugNetChecks(h.AgentsOff)
	}
	resp["log"] = h.debugLogs(logLines, mask)
	writeJSON(w, http.StatusOK, resp)
}

func (h *Handler) homeDir() string {
	if h.Cfg != nil && h.Cfg.HomeDir != "" {
		return h.Cfg.HomeDir
	}
	home, _ := os.UserHomeDir()
	return home
}

// debugMasker hides the token, the framed header name and the hub's CSRF value in any text.
func (h *Handler) debugMasker(csrf string) func(string) string {
	var pairs []string
	if h.SecToken != "" {
		framed := security.BuildFramedHeader(h.SecToken)
		pairs = append(pairs, framed, "<framed-header>", strings.ToLower(framed), "<framed-header>")
		if len(strings.TrimSpace(h.SecToken)) >= 6 {
			pairs = append(pairs, h.SecToken, "<token>")
		}
	}
	if len(csrf) >= 6 {
		pairs = append(pairs, csrf, "<csrf>")
	}
	rep := strings.NewReplacer(pairs...)
	return func(s string) string { return debugURLSecret.ReplaceAllString(rep.Replace(s), "${1}<hidden>") }
}

func debugMaskLines(lines []string, mask func(string) string, keep int) []string {
	if len(lines) > keep {
		lines = lines[len(lines)-keep:]
	}
	out := make([]string, 0, len(lines))
	for _, l := range lines {
		l = debugANSI.ReplaceAllString(l, "")
		if len(l) > debugLineMaxLen {
			l = l[:debugLineMaxLen] + "…"
		}
		out = append(out, mask(l))
	}
	return out
}

// ---- the bridge itself ----

func (h *Handler) debugBridgeInfo(mask func(string) string) map[string]interface{} {
	exe, _ := os.Executable()
	info := map[string]interface{}{
		"version":    buildinfo.Version(),
		"pid":        os.Getpid(),
		"ppid":       os.Getppid(),
		"uid":        os.Getuid(),
		"uptime_s":   int(time.Since(startTime).Seconds()),
		"os":         runtime.GOOS,
		"arch":       runtime.GOARCH,
		"go":         runtime.Version(),
		"executable": exe,
		"home":       h.homeDir(),
		"run_log":    h.RunLogPath,
		"agents_off": h.AgentsOff,
		"token_set":  h.SecToken != "",
		"proxy_hdrs": security.TrustProxyHeaders,
	}
	if h.Cfg != nil {
		info["bind"] = h.Cfg.Bind
		info["port"] = h.Cfg.Port
		info["workspace"] = h.Cfg.WorkspaceDir
		info["agy_data_dir"] = h.Cfg.AppDataDir
	}
	args := make([]string, 0, len(h.StartArgs))
	for i, a := range h.StartArgs {
		if i > 0 && (h.StartArgs[i-1] == "--token" || h.StartArgs[i-1] == "-t") {
			a = "<token>"
		}
		args = append(args, mask(a))
	}
	info["args"] = args

	env := map[string]string{}
	for _, k := range []string{"HOME", "PREFIX", "PATH", "TMPDIR", "SHELL", "LANG", "LD_PRELOAD", "LD_LIBRARY_PATH",
		"ANDROID_DATA", "ANDROID_ROOT", "TERMUX_VERSION", "TERMUX_APP__PACKAGE_NAME",
		"HTTP_PROXY", "HTTPS_PROXY", "NO_PROXY", "ALL_PROXY", "http_proxy", "https_proxy", "no_proxy", "all_proxy"} {
		if v, ok := os.LookupEnv(k); ok {
			if strings.Contains(strings.ToLower(k), "proxy") {
				v = debugHideUserinfo(v)
			}
			env[k] = mask(v)
		}
	}
	info["env"] = env
	return info
}

var debugUserinfo = regexp.MustCompile(`(://)[^/@\s]+@`)

func debugHideUserinfo(s string) string { return debugUserinfo.ReplaceAllString(s, "${1}<user>@") }

func debugSystemInfo(home string) map[string]interface{} {
	out := map[string]interface{}{}
	if total, free := fsDiskSpace(home); total > 0 {
		out["home_disk_total_mb"] = total >> 20
		out["home_disk_free_mb"] = free >> 20
	}
	if data, err := os.ReadFile("/proc/meminfo"); err == nil {
		for _, line := range strings.Split(string(data), "\n") {
			f := strings.Fields(line)
			if len(f) >= 2 && (f[0] == "MemTotal:" || f[0] == "MemAvailable:" || f[0] == "SwapFree:") {
				if kb, err := strconv.ParseInt(f[1], 10, 64); err == nil {
					out[strings.ToLower(strings.TrimSuffix(f[0], ":"))+"_mb"] = kb >> 10
				}
			}
		}
	}
	if data, err := os.ReadFile("/proc/sys/kernel/osrelease"); err == nil {
		out["kernel"] = strings.TrimSpace(string(data))
	}
	if data, err := os.ReadFile("/proc/loadavg"); err == nil {
		out["loadavg"] = strings.TrimSpace(string(data))
	}
	return out
}

func debugDial(port string) map[string]interface{} {
	if port == "" {
		return map[string]interface{}{"open": false, "error": "no port"}
	}
	t0 := time.Now()
	c, err := net.DialTimeout("tcp", net.JoinHostPort("127.0.0.1", port), 800*time.Millisecond)
	ms := time.Since(t0).Milliseconds()
	if err != nil {
		return map[string]interface{}{"port": port, "open": false, "ms": ms, "error": err.Error()}
	}
	_ = c.Close()
	return map[string]interface{}{"port": port, "open": true, "ms": ms}
}

// ---- processes (this user's; Android shows only those) ----

type debugProc struct {
	Pid    int      `json:"pid"`
	PPid   int      `json:"ppid"`
	AgeS   int64    `json:"age_s"`
	RssMB  int64    `json:"rss_mb"`
	Args   string   `json:"args"`
	Exe    string   `json:"exe,omitempty"`
	argv   []string // not masked, not sent
	exeRaw string
}

func debugListProcs() []debugProc {
	entries, err := os.ReadDir("/proc")
	if err != nil {
		return nil
	}
	uptime := debugUptime()
	page := int64(os.Getpagesize())
	uid := os.Getuid()
	var out []debugProc
	for _, e := range entries {
		pid, err := strconv.Atoi(e.Name())
		if err != nil {
			continue
		}
		raw, err := os.ReadFile(filepath.Join("/proc", e.Name(), "cmdline"))
		if err != nil || len(raw) == 0 {
			continue // other users' processes and kernel threads
		}
		if !debugSameUser(e.Name(), uid) {
			continue
		}
		argv := strings.Split(strings.TrimRight(string(raw), "\x00"), "\x00")
		p := debugProc{Pid: pid, argv: argv, Args: strings.Join(argv, " ")}
		if stat, err := os.ReadFile(filepath.Join("/proc", e.Name(), "stat")); err == nil {
			s := string(stat)
			if i := strings.LastIndexByte(s, ')'); i > 0 {
				f := strings.Fields(s[i+1:])
				if len(f) > 19 {
					p.PPid, _ = strconv.Atoi(f[1])
					if st, err := strconv.ParseFloat(f[19], 64); err == nil && uptime > 0 {
						p.AgeS = int64(uptime - st/100)
					}
				}
			}
		}
		if statm, err := os.ReadFile(filepath.Join("/proc", e.Name(), "statm")); err == nil {
			if f := strings.Fields(string(statm)); len(f) > 1 {
				if pages, err := strconv.ParseInt(f[1], 10, 64); err == nil {
					p.RssMB = pages * page >> 20
				}
			}
		}
		if exe, err := os.Readlink(filepath.Join("/proc", e.Name(), "exe")); err == nil {
			p.exeRaw = exe
			p.Exe = exe
		}
		out = append(out, p)
	}
	sort.Slice(out, func(i, j int) bool { return out[i].Pid < out[j].Pid })
	return out
}

// debugUptime is the seconds since boot: /proc/uptime, or (Android does not let apps read it) this process's start tick
// in /proc/self/stat plus how long this process has run.
func debugUptime() float64 {
	if data, err := os.ReadFile("/proc/uptime"); err == nil {
		if f := strings.Fields(string(data)); len(f) > 0 {
			if v, err := strconv.ParseFloat(f[0], 64); err == nil && v > 0 {
				return v
			}
		}
	}
	if stat, err := os.ReadFile("/proc/self/stat"); err == nil {
		s := string(stat)
		if i := strings.LastIndexByte(s, ')'); i > 0 {
			if f := strings.Fields(s[i+1:]); len(f) > 19 {
				if st, err := strconv.ParseFloat(f[19], 64); err == nil {
					return st/100 + time.Since(startTime).Seconds()
				}
			}
		}
	}
	return 0
}

var debugProcWords = []string{"agy", "antigravity", "claude", "opencode", "codex", "node", "bun", "language_server", "bridge"}

// debugSameUser: the process runs as [uid] (its /proc/<pid>/status "Uid:" line, real uid first).
func debugSameUser(pid string, uid int) bool {
	data, err := os.ReadFile(filepath.Join("/proc", pid, "status"))
	if err != nil {
		return false
	}
	for _, line := range strings.Split(string(data), "\n") {
		if strings.HasPrefix(line, "Uid:") {
			f := strings.Fields(line)
			return len(f) > 1 && f[1] == strconv.Itoa(uid)
		}
	}
	return false
}

// debugInterestingProcs: this bridge's children (and theirs) and anything that looks like an agent, masked.
func debugInterestingProcs(procs []debugProc, mask func(string) string) []debugProc {
	parent := map[int]int{}
	for _, p := range procs {
		parent[p.Pid] = p.PPid
	}
	self := os.Getpid()
	isDescendant := func(pid int) bool {
		for i := 0; i < 64 && pid > 1; i++ {
			if pid == self {
				return true
			}
			pid = parent[pid]
		}
		return false
	}
	var out []debugProc
	for _, p := range procs {
		lower := strings.ToLower(p.Args)
		keep := p.Pid == self || isDescendant(p.Pid)
		for _, w := range debugProcWords {
			if !keep && strings.Contains(lower, w) {
				keep = true
			}
		}
		if !keep {
			continue
		}
		c := p
		c.Args = mask(debugMaskTokenArg(p.argv))
		if len(c.Args) > 400 {
			c.Args = c.Args[:400] + "…"
		}
		out = append(out, c)
		if len(out) >= debugMaxProcs {
			break
		}
	}
	return out
}

// debugMaskTokenArg joins argv with the value after --token / -t hidden (another bridge's token is not ours to mask).
func debugMaskTokenArg(argv []string) string {
	parts := make([]string, len(argv))
	for i, a := range argv {
		if i > 0 && (argv[i-1] == "--token" || argv[i-1] == "-t") {
			a = "<token>"
		}
		parts[i] = a
	}
	return strings.Join(parts, " ")
}

type debugNetTarget struct{ Name, URL, Agent string }

var debugNetTargets = []debugNetTarget{
	{"Internet (Google)", "https://www.gstatic.com/generate_204", ""},
	{"Antigravity (Google Cloud Code)", "https://cloudcode-pa.googleapis.com/", "antigravity"},
	{"Claude (Anthropic)", "https://api.anthropic.com/", "claude"},
	{"Codex (OpenAI)", "https://api.openai.com/", "codex"},
	{"OpenCode (models.dev)", "https://models.dev/", "opencode"},
	{"GitHub", "https://api.github.com/", ""},
}

func debugNetChecks(agentsOff []string) []map[string]interface{} {
	off := map[string]bool{}
	for _, a := range agentsOff {
		off[a] = true
	}
	var targets []debugNetTarget
	for _, t := range debugNetTargets {
		if t.Agent == "" || !off[t.Agent] {
			targets = append(targets, t)
		}
	}
	out := make([]map[string]interface{}, len(targets))
	var wg sync.WaitGroup
	for i, t := range targets {
		wg.Add(1)
		go func(i int, t debugNetTarget) {
			defer wg.Done()
			out[i] = debugNetCheck(t)
		}(i, t)
	}
	wg.Wait()
	return out
}

func debugNetCheck(t debugNetTarget) map[string]interface{} {
	res := map[string]interface{}{"name": t.Name, "url": t.URL}
	host := strings.TrimPrefix(strings.TrimPrefix(t.URL, "https://"), "http://")
	if i := strings.IndexByte(host, '/'); i >= 0 {
		host = host[:i]
	}
	ctx, cancel := context.WithTimeout(context.Background(), 6*time.Second)
	defer cancel()
	t0 := time.Now()
	ips, err := net.DefaultResolver.LookupHost(ctx, host)
	res["dns_ms"] = time.Since(t0).Milliseconds()
	if err != nil {
		res["ok"] = false
		res["error"] = "DNS: " + err.Error()
		return res
	}
	res["dns_answers"] = len(ips)
	client := &http.Client{
		Timeout:       10 * time.Second,
		Transport:     &http.Transport{Proxy: http.ProxyFromEnvironment, TLSHandshakeTimeout: 8 * time.Second},
		CheckRedirect: func(*http.Request, []*http.Request) error { return http.ErrUseLastResponse },
	}
	req, _ := http.NewRequest(http.MethodHead, t.URL, nil)
	req.Header.Set("User-Agent", "AntiGem-Troubleshoot")
	t1 := time.Now()
	resp, err := client.Do(req)
	res["http_ms"] = time.Since(t1).Milliseconds()
	if err != nil {
		res["ok"] = false
		res["error"] = err.Error()
		return res
	}
	resp.Body.Close()
	res["status"] = resp.StatusCode
	res["ok"] = resp.StatusCode < 500
	return res
}

// ---- logs ----

func (h *Handler) debugLogs(lines int, mask func(string) string) map[string]interface{} {
	out := map[string]interface{}{"file": h.RunLogPath}
	if h.RunLogPath != "" && lines > 0 {
		out["lines"] = debugMaskLines(debugTail(h.RunLogPath, lines), mask, lines)
	}
	// how the run before this one ended (a crash or a kill shows there)
	if h.RunLogPath != "" {
		files, _ := filepath.Glob(filepath.Join(filepath.Dir(h.RunLogPath), "agy-ide-bridge_*.log"))
		sort.Strings(files)
		var recent []string
		for i := len(files) - 1; i >= 0 && len(recent) < 6; i-- {
			if fi, err := os.Stat(files[i]); err == nil {
				recent = append(recent, fmt.Sprintf("%s (%d KB)", filepath.Base(files[i]), fi.Size()>>10))
			}
		}
		out["recent_files"] = recent
		current := filepath.Clean(h.RunLogPath)
		for i := len(files) - 1; i >= 0; i-- {
			if filepath.Clean(files[i]) < current {
				out["previous_file"] = filepath.Base(files[i])
				out["previous_lines"] = debugMaskLines(debugTail(files[i], 60), mask, 60)
				break
			}
		}
	}
	return out
}

// debugTail returns the last [n] lines of a text file, reading at most its last 1 MB.
func debugTail(path string, n int) []string {
	f, err := os.Open(path)
	if err != nil {
		return []string{"(could not read: " + err.Error() + ")"}
	}
	defer f.Close()
	fi, err := f.Stat()
	if err != nil {
		return nil
	}
	const maxRead = 1 << 20
	start := int64(0)
	if fi.Size() > maxRead {
		start = fi.Size() - maxRead
	}
	if _, err := f.Seek(start, io.SeekStart); err != nil {
		return nil
	}
	data, _ := io.ReadAll(f)
	if start > 0 {
		if i := bytes.IndexByte(data, '\n'); i >= 0 {
			data = data[i+1:]
		}
	}
	lines := strings.Split(strings.TrimRight(string(data), "\n"), "\n")
	if len(lines) > n {
		lines = lines[len(lines)-n:]
	}
	return lines
}
