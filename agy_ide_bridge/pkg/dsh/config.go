package dsh

import (
	"encoding/json"
	"errors"
	"fmt"
	"os"
	"path/filepath"
	"regexp"
	"sort"
	"strings"
	"sync"
)

// layout is where the bridge keeps DeepSeek Harness. Everything the bridge owns lives under ~/.local/share/dsh; dsh's
// own data (chats, attachments, skills) stays in ~/.dsh and is never touched by install, update or remove.
//
//	versions/<version>/      `pnpm add @deepseek-ai/dsh@<version>` folder (only one version is kept)
//	versions/.<v>.partial/   an install in progress, renamed into place only when it is complete and checked
//	current -> versions/<v>  the version in use
//	antigem/                 files the bridge writes for dsh: preload with the Android fixes, install check,
//	                         companion plugin, profile patch, control socket
//	pnpm-store/, pnpm-cache/ pnpm's package store and metadata cache while installing (deleted afterwards)
//	npm-cache/               npm's cache of installs made before pnpm (deleted on the next install)
//	config.json              provider, model, API keys (0600), custom providers, MCP servers
type layout struct{ root string }

func (l layout) versionsDir() string        { return filepath.Join(l.root, "versions") }
func (l layout) versionDir(v string) string { return filepath.Join(l.root, "versions", v) }
func (l layout) stageDir(v string) string   { return filepath.Join(l.root, "versions", "."+v+".partial") }
func (l layout) current() string            { return filepath.Join(l.root, "current") }
func (l layout) rtDir() string              { return filepath.Join(l.root, "antigem") }
func (l layout) npmCache() string           { return filepath.Join(l.root, "npm-cache") }
func (l layout) pnpmStore() string          { return filepath.Join(l.root, "pnpm-store") }
func (l layout) pnpmCache() string          { return filepath.Join(l.root, "pnpm-cache") }
func (l layout) preload() string            { return filepath.Join(l.rtDir(), "preload.cjs") }
func (l layout) checkScript() string        { return filepath.Join(l.rtDir(), "antigem-check.cjs") }
func (l layout) configFile() string         { return filepath.Join(l.root, "config.json") }
func (l layout) metaFile() string           { return filepath.Join(l.root, "meta.json") }
func (l layout) patchFile() string          { return filepath.Join(l.rtDir(), "antigem.patch.yml") }
func (l layout) pluginFile() string         { return filepath.Join(l.rtDir(), "antigem-dsh-control.mjs") }
func (l layout) controlSocket() string      { return filepath.Join(l.rtDir(), "ctl.sock") }

// binJS is dsh's CLI entry inside a version folder.
func binJS(versionDir string) string {
	return filepath.Join(versionDir, "node_modules", "@deepseek-ai", "dsh", "lib", "bin.js")
}

// installedVersion is the dsh version `current` points to ("" when none is installed).
func (l layout) installedVersion() string {
	target, err := os.Readlink(l.current())
	if err != nil {
		return ""
	}
	v := filepath.Base(target)
	if _, err := os.Stat(binJS(l.versionDir(v))); err != nil {
		return ""
	}
	return v
}

// switchCurrent points `current` at a version folder in one rename, so a running start never sees it missing.
func (l layout) switchCurrent(version string) error {
	tmp := l.current() + ".new"
	_ = os.Remove(tmp)
	if err := os.Symlink(filepath.Join("versions", version), tmp); err != nil {
		return err
	}
	return os.Rename(tmp, l.current())
}

func writeFileAtomic(path string, data []byte, perm os.FileMode) error {
	if err := os.MkdirAll(filepath.Dir(path), 0o755); err != nil {
		return err
	}
	tmp := path + ".tmp"
	if err := os.WriteFile(tmp, data, perm); err != nil {
		return err
	}
	if err := os.Chmod(tmp, perm); err != nil {
		_ = os.Remove(tmp)
		return err
	}
	return os.Rename(tmp, path)
}

// --- providers -----------------------------------------------------------------------------------

// Provider is a model route dsh can use with an API key: `deepseek-official` is dsh's own DeepSeek adapter, the rest
// are routes of pi-ai (dsh-llm-pi-ai), which reads the key from the environment variable named here. The ids and
// variables are pi-ai's own (its env-api-keys.js).
type Provider struct {
	ID           string `json:"id"`
	Name         string `json:"name"`
	Env          string `json:"env"`
	DefaultModel string `json:"default_model,omitempty"`
	KeyURL       string `json:"key_url,omitempty"`
}

// Providers is what the app offers. Model lists come from the running dsh (GET /models). Not here: pi-ai routes that
// need more than a key (Azure, Bedrock, Vertex, Cloudflare's account id, GitHub Copilot's and Codex's sign-in).
var Providers = []Provider{
	{ID: "deepseek-official", Name: "DeepSeek", Env: "DEEPSEEK_API_KEY", DefaultModel: "deepseek-flash", KeyURL: "https://platform.deepseek.com/api_keys"},
	{ID: "openrouter", Name: "OpenRouter", Env: "OPENROUTER_API_KEY", DefaultModel: "deepseek/deepseek-v4-flash", KeyURL: "https://openrouter.ai/keys"},
	{ID: "openai", Name: "OpenAI", Env: "OPENAI_API_KEY", KeyURL: "https://platform.openai.com/api-keys"},
	{ID: "anthropic", Name: "Anthropic", Env: "ANTHROPIC_API_KEY", KeyURL: "https://console.anthropic.com/settings/keys"},
	{ID: "google", Name: "Google Gemini", Env: "GEMINI_API_KEY", KeyURL: "https://aistudio.google.com/apikey"},
	{ID: "xai", Name: "xAI", Env: "XAI_API_KEY", KeyURL: "https://console.x.ai"},
	{ID: "groq", Name: "Groq", Env: "GROQ_API_KEY", KeyURL: "https://console.groq.com/keys"},
	{ID: "mistral", Name: "Mistral", Env: "MISTRAL_API_KEY", KeyURL: "https://console.mistral.ai/api-keys"},
	{ID: "zai", Name: "Z.ai", Env: "ZAI_API_KEY", KeyURL: "https://z.ai/manage-apikey/apikey-list"},
	{ID: "zai-coding-cn", Name: "Z.ai Coding (China)", Env: "ZAI_CODING_CN_API_KEY"},
	{ID: "moonshotai", Name: "Moonshot AI", Env: "MOONSHOT_API_KEY", KeyURL: "https://platform.moonshot.ai/console/api-keys"},
	{ID: "moonshotai-cn", Name: "Moonshot AI (China)", Env: "MOONSHOT_API_KEY"},
	{ID: "kimi-coding", Name: "Kimi Coding", Env: "KIMI_API_KEY"},
	{ID: "minimax", Name: "MiniMax", Env: "MINIMAX_API_KEY"},
	{ID: "minimax-cn", Name: "MiniMax (China)", Env: "MINIMAX_CN_API_KEY"},
	{ID: "together", Name: "Together AI", Env: "TOGETHER_API_KEY", KeyURL: "https://api.together.ai/settings/api-keys"},
	{ID: "fireworks", Name: "Fireworks", Env: "FIREWORKS_API_KEY", KeyURL: "https://fireworks.ai/account/api-keys"},
	{ID: "cerebras", Name: "Cerebras", Env: "CEREBRAS_API_KEY", KeyURL: "https://cloud.cerebras.ai"},
	{ID: "nvidia", Name: "NVIDIA", Env: "NVIDIA_API_KEY", KeyURL: "https://build.nvidia.com"},
	{ID: "huggingface", Name: "Hugging Face", Env: "HF_TOKEN", KeyURL: "https://huggingface.co/settings/tokens"},
	{ID: "baseten", Name: "Baseten", Env: "BASETEN_API_KEY"},
	{ID: "vercel-ai-gateway", Name: "Vercel AI Gateway", Env: "AI_GATEWAY_API_KEY"},
	{ID: "opencode", Name: "OpenCode Zen", Env: "OPENCODE_API_KEY"},
	{ID: "xiaomi", Name: "Xiaomi MiMo", Env: "XIAOMI_API_KEY"},
}

func providerByID(id string) *Provider {
	for i := range Providers {
		if Providers[i].ID == id {
			return &Providers[i]
		}
	}
	return nil
}

// API types a custom provider can speak (the protocols dsh-llm-pi-ai serves for a declared route).
const (
	APIChatCompletions = "openai-completions"   // POST {base}/chat/completions: Sail, vLLM, LM Studio, Ollama, LiteLLM, most gateways
	APIResponses       = "openai-responses"     // POST {base}/responses
	APIAnthropic       = "anthropic-messages"   // POST {root}/v1/messages (x-api-key); the base may be typed with or without /v1
	APIGemini          = "google-generative-ai" // POST {base}/models/{model}:streamGenerateContent (x-goog-api-key)
)

// CustomProvider is an endpoint the user adds (base URL, key, models), declared to dsh as a pi-ai route. Every model
// id works, listed or not: the defaults describe the ones that are not listed.
type CustomProvider struct {
	ID      string `json:"id"`
	Name    string `json:"name"`
	BaseURL string `json:"base_url"`
	API     string `json:"api,omitempty"` // default openai-completions
	// Headers are sent with every request (a gateway's own key header, OpenRouter's HTTP-Referer, …).
	Headers map[string]string `json:"headers,omitempty"`
	// Compat are pi-ai's switches for endpoints that differ from the API they copy (per API type, see compatSwitches).
	Compat map[string]interface{} `json:"compat,omitempty"`
	Models []CustomModel          `json:"models"`
	// DefaultContext / DefaultMaxTokens / DefaultImages describe models that are not listed.
	DefaultContext   int  `json:"default_context,omitempty"`
	DefaultMaxTokens int  `json:"default_max_tokens,omitempty"`
	DefaultImages    bool `json:"default_images,omitempty"`
	// CacheRetention: none | short | long (prompt caching where the API has it).
	CacheRetention string `json:"cache_retention,omitempty"`
	// TimeoutSec ends a request after this long; IdleTimeoutSec ends a reply whose stream sent nothing for this long.
	TimeoutSec     int `json:"timeout_sec,omitempty"`
	IdleTimeoutSec int `json:"idle_timeout_sec,omitempty"`
}

// CustomModel is one model of a custom provider. Efforts are pi-ai thinking levels (off, minimal, low, medium, high,
// xhigh, max); each is sent under its own name ("off" as "none") unless EffortValues names what this endpoint wants.
type CustomModel struct {
	ID           string            `json:"id"`
	Name         string            `json:"name,omitempty"`
	Context      int               `json:"context,omitempty"`
	MaxTokens    int               `json:"max_tokens,omitempty"`
	Images       bool              `json:"images,omitempty"`
	Efforts      []string          `json:"efforts,omitempty"`
	EffortValues map[string]string `json:"effort_values,omitempty"`
}

// customKeyEnv is the variable a custom provider's key reaches dsh through.
func customKeyEnv(id string) string {
	return "ANTIGEM_DSH_KEY_" + strings.ToUpper(strings.ReplaceAll(id, "-", "_"))
}

// noKeyValue stands in for the key of a custom provider saved without one (a local server): pi-ai's clients need some
// key, and a server that wants none ignores it.
const noKeyValue = "no-key"

var (
	// dsh refuses other route ids for its credential records
	customIDRe = regexp.MustCompile(`^[a-z][a-z0-9-]{0,31}$`)
	// what pi-ai lets a profile set per API type (its COMPAT_GATES "offer" switches; Gemini takes none)
	compatSwitches = map[string]map[string]bool{
		APIChatCompletions: {"supportsStore": true, "supportsDeveloperRole": true, "supportsReasoningEffort": true,
			"supportsUsageInStreaming": true, "supportsFinishReason": true, "maxTokensField": true, "requiresToolResultName": true,
			"requiresAssistantAfterToolResult": true, "requiresThinkingAsText": true, "requiresReasoningContentOnAssistantMessages": true,
			"thinkingFormat": true, "chatTemplateKwargs": true, "chatTemplateArgs": true, "supportsThinkingTokenBudget": true,
			"thinkingTokenBudgetField": true, "vllmPriority": true, "supportsStrictMode": true, "cacheControlFormat": true,
			"supportsLongCacheRetention": true},
		APIResponses: {"supportsDeveloperRole": true, "supportsMaxOutputTokens": true, "supportsStrictMode": true, "supportsLongCacheRetention": true},
		APIAnthropic: {"supportsEagerToolInputStreaming": true, "supportsLongCacheRetention": true, "supportsCacheControlOnTools": true,
			"supportsTemperature": true, "forceAdaptiveThinking": true, "allowEmptySignature": true, "supportsStrictTools": true},
		APIGemini: {},
	}
	thinkingLevels = map[string]bool{"off": true, "minimal": true, "low": true, "medium": true, "high": true, "xhigh": true, "max": true}
	// a header pi-ai can put on a request (Fetch's rules: a token name, a single-line value)
	headerNameRe = regexp.MustCompile("^[!#$%&'*+.^_`|~0-9A-Za-z-]+$")
)

func (p CustomProvider) api() string {
	if p.API == "" {
		return APIChatCompletions
	}
	return p.API
}

// rootURL is the base URL the way dsh's clients take it. OpenAI-style and Gemini bases include the version path
// (…/v1, …/v1beta); the Anthropic SDK adds /v1/messages itself, so an Anthropic base typed with /v1 (as most docs
// show it) loses it here: both forms work.
func (p CustomProvider) rootURL() string {
	base := strings.TrimRight(strings.TrimSpace(p.BaseURL), "/")
	if p.api() == APIAnthropic {
		base = strings.TrimSuffix(base, "/v1")
	}
	return base
}

func validateCustomProviders(list []CustomProvider) error {
	seen := map[string]bool{}
	for _, p := range list {
		if !customIDRe.MatchString(p.ID) {
			return fmt.Errorf("custom provider id %q: use lowercase letters, digits and - (up to 32, starting with a letter)", p.ID)
		}
		if providerByID(p.ID) != nil || seen[p.ID] {
			return fmt.Errorf("the provider id %q is already used", p.ID)
		}
		seen[p.ID] = true
		if !strings.HasPrefix(p.BaseURL, "http://") && !strings.HasPrefix(p.BaseURL, "https://") {
			return fmt.Errorf("custom provider %s needs an http(s) base URL", p.ID)
		}
		if strings.ContainsAny(p.BaseURL, "?#") {
			return fmt.Errorf("custom provider %s: the base URL cannot have a query (?…) or a fragment (#…)", p.ID)
		}
		switches, ok := compatSwitches[p.api()]
		if !ok {
			return fmt.Errorf("custom provider %s: unknown API %q (use %s, %s, %s or %s)", p.ID, p.API, APIChatCompletions, APIResponses, APIAnthropic, APIGemini)
		}
		for k := range p.Compat {
			if !switches[k] {
				return fmt.Errorf("custom provider %s: the %s API has no setting %q", p.ID, p.api(), k)
			}
		}
		for k, v := range p.Headers {
			if !headerNameRe.MatchString(k) || strings.ContainsAny(v, "\r\n\x00") {
				return fmt.Errorf("custom provider %s: header %q is not a valid HTTP header", p.ID, k)
			}
		}
		switch p.CacheRetention {
		case "", "none", "short", "long":
		default:
			return fmt.Errorf("custom provider %s: cache retention must be none, short or long", p.ID)
		}
		if p.DefaultContext < 0 || p.DefaultMaxTokens < 0 || p.TimeoutSec < 0 || p.IdleTimeoutSec < 0 {
			return fmt.Errorf("custom provider %s has a negative limit", p.ID)
		}
		if len(p.Models) == 0 {
			return fmt.Errorf("custom provider %s needs at least one model", p.ID)
		}
		models := map[string]bool{}
		for _, m := range p.Models {
			if strings.TrimSpace(m.ID) == "" || models[m.ID] {
				return fmt.Errorf("custom provider %s: model ids must be set and different", p.ID)
			}
			models[m.ID] = true
			if m.Context < 0 || m.MaxTokens < 0 {
				return fmt.Errorf("custom provider %s: model %s has a negative limit", p.ID, m.ID)
			}
			for _, e := range m.Efforts {
				if !thinkingLevels[e] {
					return fmt.Errorf("custom provider %s: model %s: unknown effort %q", p.ID, m.ID, e)
				}
			}
			for lvl, v := range m.EffortValues {
				if !thinkingLevels[lvl] || strings.TrimSpace(v) == "" {
					return fmt.Errorf("custom provider %s: model %s: effort value %q → %q", p.ID, m.ID, lvl, v)
				}
			}
		}
	}
	return nil
}

// piAiRoute is a custom provider as dsh-llm-pi-ai's profile declares it.
func (p CustomProvider) piAiRoute() map[string]interface{} {
	name := p.Name
	if name == "" {
		name = p.ID
	}
	route := map[string]interface{}{"displayName": name, "apiKeyEnv": customKeyEnv(p.ID), "api": p.api(), "baseURL": p.rootURL()}
	if len(p.Compat) > 0 {
		route["compat"] = p.Compat
	}
	if len(p.Headers) > 0 {
		route["headers"] = p.Headers
	}
	if p.DefaultContext > 0 {
		route["defaultContextWindow"] = p.DefaultContext
	}
	if p.DefaultMaxTokens > 0 {
		route["defaultMaxTokens"] = p.DefaultMaxTokens
	}
	if p.DefaultImages {
		route["defaultInput"] = []string{"text", "image"}
	}
	if p.CacheRetention != "" {
		route["cacheRetention"] = p.CacheRetention
	}
	if p.TimeoutSec > 0 {
		route["timeoutMs"] = p.TimeoutSec * 1000
	}
	if p.IdleTimeoutSec > 0 {
		route["streamIdleTimeoutMs"] = p.IdleTimeoutSec * 1000
	}
	var models []map[string]interface{}
	for _, m := range p.Models {
		e := map[string]interface{}{"id": m.ID, "name": m.ID}
		if m.Name != "" {
			e["name"] = m.Name
		}
		if m.Context > 0 {
			e["contextWindow"] = m.Context
		}
		if m.MaxTokens > 0 {
			e["maxTokens"] = m.MaxTokens
		}
		if m.Images {
			e["input"] = []string{"text", "image"}
		} else {
			e["input"] = []string{"text"}
		}
		if len(m.Efforts) > 0 {
			efforts := map[string]string{}
			for _, lvl := range m.Efforts {
				wire := lvl
				if lvl == "off" {
					wire = "none"
				}
				if v := m.EffortValues[lvl]; v != "" {
					wire = v
				}
				efforts[lvl] = wire
			}
			e["reasoningEfforts"] = efforts
		}
		models = append(models, e)
	}
	route["models"] = models
	return route
}

// --- MCP servers ---------------------------------------------------------------------------------

// McpServer is one MCP server mounted into every dsh chat (dsh-mcp-client); its tools are named mcp__<name>__<tool>.
type McpServer struct {
	Name      string            `json:"name"`
	Transport string            `json:"transport"` // stdio | streamable-http
	Command   string            `json:"command,omitempty"`
	Args      []string          `json:"args,omitempty"`
	Env       map[string]string `json:"env,omitempty"`
	Cwd       string            `json:"cwd,omitempty"`
	URL       string            `json:"url,omitempty"`
	Headers   map[string]string `json:"headers,omitempty"`
	Disabled  bool              `json:"disabled,omitempty"`
}

var mcpNameRe = regexp.MustCompile(`^[A-Za-z0-9_-]{1,32}$`)

func validateMcp(list []McpServer) error {
	seen := map[string]bool{}
	for _, s := range list {
		if !mcpNameRe.MatchString(s.Name) {
			return errors.New("MCP server names may only use letters, digits, - and _ (up to 32): " + s.Name)
		}
		if seen[s.Name] {
			return errors.New("two MCP servers are named " + s.Name)
		}
		seen[s.Name] = true
		switch s.Transport {
		case "stdio":
			if strings.TrimSpace(s.Command) == "" {
				return errors.New("MCP server " + s.Name + " needs a command")
			}
		case "streamable-http":
			if !strings.HasPrefix(s.URL, "http://") && !strings.HasPrefix(s.URL, "https://") {
				return errors.New("MCP server " + s.Name + " needs an http(s) URL")
			}
		default:
			return errors.New("MCP server " + s.Name + ": transport must be stdio or streamable-http")
		}
	}
	return nil
}

// mcpClientConfig is a server as the dsh-mcp-client plugin's config.
func (s McpServer) mcpClientConfig() map[string]interface{} {
	conf := map[string]interface{}{"serverName": s.Name, "transport": s.Transport}
	if s.Transport == "stdio" {
		conf["command"] = s.Command
		if len(s.Args) > 0 {
			conf["args"] = s.Args
		}
		if len(s.Env) > 0 {
			conf["env"] = s.Env
		}
		if s.Cwd != "" {
			conf["cwd"] = s.Cwd
		}
	} else {
		conf["url"] = s.URL
		if len(s.Headers) > 0 {
			conf["headers"] = s.Headers
		}
	}
	return conf
}

// --- settings ------------------------------------------------------------------------------------

// Config is what the app sets for dsh (kept by the bridge in config.json, applied when dsh starts).
type Config struct {
	Provider        string            `json:"provider"`
	Model           string            `json:"model"`
	ReasoningEffort string            `json:"reasoning_effort,omitempty"`
	MaxTokens       int               `json:"max_tokens,omitempty"`
	Keys            map[string]string `json:"keys,omitempty"` // env var → secret
	CustomProviders []CustomProvider  `json:"custom_providers,omitempty"`
	Mcp             []McpServer       `json:"mcp,omitempty"`
	// ModelTitles: chat titles written by the model (one small extra request per chat); off = dsh's first-prompt title
	ModelTitles *bool `json:"model_titles,omitempty"`
	// IdleStopMinutes: stop dsh (~300 MB) after this long without a running chat; 0 = keep it running
	IdleStopMinutes *int `json:"idle_stop_minutes,omitempty"`
	// Web: dsh also serves its browser UI (same process, same chats) on 127.0.0.1:WebPort, behind dsh's own login.
	Web bool `json:"web,omitempty"`
	// WebPort is picked once when browser access is first turned on and kept, so the browser's login cookie (bound
	// to host:port) stays valid across dsh restarts.
	WebPort int `json:"web_port,omitempty"`
}

const (
	defaultMaxTokens       = 32768
	defaultIdleStopMinutes = 30
)

func (c *Config) normalize() {
	if c.Provider == "" {
		c.Provider = "deepseek-official"
	}
	if c.Model == "" {
		if p := providerByID(c.Provider); p != nil {
			c.Model = p.DefaultModel
		} else if cp := c.custom(c.Provider); cp != nil && len(cp.Models) > 0 {
			c.Model = cp.Models[0].ID
		}
	}
	if c.MaxTokens <= 0 {
		c.MaxTokens = defaultMaxTokens
	}
	if c.Keys == nil {
		c.Keys = map[string]string{}
	}
}

func (c Config) custom(id string) *CustomProvider {
	for i := range c.CustomProviders {
		if c.CustomProviders[i].ID == id {
			return &c.CustomProviders[i]
		}
	}
	return nil
}

func (c Config) modelTitles() bool { return c.ModelTitles == nil || *c.ModelTitles }

func (c Config) idleStopMinutes() int {
	if c.IdleStopMinutes == nil {
		return defaultIdleStopMinutes
	}
	return *c.IdleStopMinutes
}

// keyEnv is the variable that carries a provider's API key ("" for an unknown provider).
func (c Config) keyEnv(provider string) string {
	if p := providerByID(provider); p != nil {
		return p.Env
	}
	if c.custom(provider) != nil {
		return customKeyEnv(provider)
	}
	return ""
}

// startEnv is what a dsh start gets in its environment besides the bridge's own: the saved keys, and the placeholder
// for custom providers saved without one.
func (c Config) startEnv() []string {
	keys := make([]string, 0, len(c.Keys))
	for k := range c.Keys {
		keys = append(keys, k)
	}
	sort.Strings(keys)
	out := make([]string, 0, len(keys)+len(c.CustomProviders))
	for _, k := range keys {
		if v := c.Keys[k]; v != "" {
			out = append(out, k+"="+v)
		}
	}
	for _, p := range c.CustomProviders {
		if env := customKeyEnv(p.ID); c.Keys[env] == "" && os.Getenv(env) == "" {
			out = append(out, env+"="+noKeyValue)
		}
	}
	return out
}

// hasKey: the provider's key is set in the app or in the bridge's environment.
func (c Config) hasKey(provider string) bool {
	env := c.keyEnv(provider)
	return env != "" && (c.Keys[env] != "" || os.Getenv(env) != "")
}

type configStore struct {
	mu   sync.Mutex
	path string
}

func (s *configStore) load() Config {
	s.mu.Lock()
	defer s.mu.Unlock()
	var c Config
	if b, err := os.ReadFile(s.path); err == nil {
		_ = json.Unmarshal(b, &c)
	}
	c.normalize()
	return c
}

func (s *configStore) save(c Config) error {
	s.mu.Lock()
	defer s.mu.Unlock()
	c.normalize()
	b, err := json.MarshalIndent(c, "", "  ")
	if err != nil {
		return err
	}
	// holds API keys
	return writeFileAtomic(s.path, b, 0o600)
}

// publicConfig is the config as the app sees it: keys are reported by name, never sent back.
func publicConfig(c Config) map[string]interface{} {
	set := []string{}
	for k, v := range c.Keys {
		if v != "" {
			set = append(set, k)
		}
	}
	sort.Strings(set)
	custom := c.CustomProviders
	if custom == nil {
		custom = []CustomProvider{}
	}
	mcp := c.Mcp
	if mcp == nil {
		mcp = []McpServer{}
	}
	keyEnvs := map[string]string{}
	for _, p := range c.CustomProviders {
		keyEnvs[p.ID] = customKeyEnv(p.ID)
	}
	return map[string]interface{}{
		"provider":          c.Provider,
		"model":             c.Model,
		"reasoning_effort":  c.ReasoningEffort,
		"max_tokens":        c.MaxTokens,
		"keys_set":          set,
		"custom_providers":  custom,
		"custom_key_envs":   keyEnvs,
		"mcp":               mcp,
		"model_titles":      c.modelTitles(),
		"idle_stop_minutes": c.idleStopMinutes(),
		"web":               c.Web,
		"web_port":          c.WebPort,
		"providers":         Providers,
	}
}
