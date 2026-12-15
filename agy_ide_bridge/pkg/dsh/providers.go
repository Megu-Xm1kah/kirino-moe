package dsh

import (
	"bytes"
	"context"
	"encoding/json"
	"fmt"
	"io"
	"net/http"
	"net/url"
	"sort"
	"strings"
	"time"
)

// Custom providers in the editor: "Fetch models" reads an endpoint's model list and what each model can do, "Test"
// sends one short message the way dsh will, so a wrong URL, key, header or model id shows up before a chat.
//
// What a model can do comes from, first one that knows wins: the endpoint's list (OpenRouter's architecture and
// supported_parameters, Gemini's token limits and thinking flag, …), Ollama's /api/show, then the models.dev catalog by
// model id. The last two are OpenCode's (main wires them in), the same Codex's providers use.

// ModelCaps is what is known about one listed model (nil / 0 = not known); Detected names the sources.
type ModelCaps struct {
	Images, Reasoning, Tools *bool
	Context, Output          int64
	Detected                 string
}

// FetchedModel is one model an endpoint offers, filled in as far as it is known (the app shows it as a suggestion).
type FetchedModel struct {
	ID        string   `json:"id"`
	Name      string   `json:"name,omitempty"`
	Context   int64    `json:"context,omitempty"`
	MaxTokens int64    `json:"max_tokens,omitempty"`
	Images    bool     `json:"images,omitempty"`
	Reasoning bool     `json:"reasoning,omitempty"`
	Efforts   []string `json:"efforts,omitempty"`
	// NoTools: the endpoint says the model cannot call tools (dsh's agent needs them).
	NoTools  bool   `json:"no_tools,omitempty"`
	Detected string `json:"detected,omitempty"`
}

// providerRequest is what the editor sends: the provider as typed so far (not saved yet) and its key. An empty key
// is the saved one of the provider with that id.
type providerRequest struct {
	CustomProvider
	APIKey string `json:"api_key"`
	Model  string `json:"model"`
}

func (m *Manager) readProviderRequest(w http.ResponseWriter, r *http.Request) (CustomProvider, string, string, bool) {
	var req providerRequest
	if err := json.NewDecoder(http.MaxBytesReader(w, r.Body, 1<<20)).Decode(&req); err != nil {
		badRequest(w, `expected {"base_url", "api"?, "headers"?, "api_key"?, "id"?, "model"?}`)
		return CustomProvider{}, "", "", false
	}
	p := req.CustomProvider
	p.BaseURL = strings.TrimRight(strings.TrimSpace(p.BaseURL), "/")
	if !strings.HasPrefix(p.BaseURL, "http://") && !strings.HasPrefix(p.BaseURL, "https://") {
		fail(w, fmt.Errorf("the base URL must start with http:// or https://"))
		return CustomProvider{}, "", "", false
	}
	if _, ok := compatSwitches[p.api()]; !ok {
		fail(w, fmt.Errorf("unknown API %q", p.API))
		return CustomProvider{}, "", "", false
	}
	for k, v := range p.Headers {
		if !headerNameRe.MatchString(k) || strings.ContainsAny(v, "\r\n\x00") {
			fail(w, fmt.Errorf("header %q is not a valid HTTP header", k))
			return CustomProvider{}, "", "", false
		}
	}
	key := strings.TrimSpace(req.APIKey)
	if key == "" && p.ID != "" {
		key = m.cfg.load().Keys[customKeyEnv(p.ID)]
	}
	return p, key, strings.TrimSpace(req.Model), true
}

// authorize adds the key the way the provider's API takes it, then the provider's own headers (which may replace it).
func authorize(req *http.Request, p CustomProvider, key string) {
	if key != "" {
		switch p.api() {
		case APIAnthropic:
			req.Header.Set("x-api-key", key)
		case APIGemini:
			req.Header.Set("x-goog-api-key", key)
		default:
			req.Header.Set("Authorization", "Bearer "+key)
		}
	}
	if p.api() == APIAnthropic {
		req.Header.Set("anthropic-version", "2023-06-01")
	}
	for k, v := range p.Headers {
		req.Header.Set(k, v)
	}
}

func (m *Manager) handleFetchModels(w http.ResponseWriter, r *http.Request) {
	p, key, _, ok := m.readProviderRequest(w, r)
	if !ok {
		return
	}
	ctx, cancel := context.WithTimeout(r.Context(), 45*time.Second)
	defer cancel()
	models, err := m.fetchModels(ctx, p, key)
	if err != nil {
		fail(w, err)
		return
	}
	writeJSON(w, http.StatusOK, map[string]interface{}{"success": true, "models": models})
}

// fetchModels lists an endpoint's models with what each one can do.
func (m *Manager) fetchModels(ctx context.Context, p CustomProvider, key string) ([]FetchedModel, error) {
	listURL := p.rootURL() + "/models"
	switch p.api() {
	case APIAnthropic:
		listURL = p.rootURL() + "/v1/models?limit=1000"
	case APIGemini:
		listURL += "?pageSize=1000"
	}
	req, err := http.NewRequestWithContext(ctx, http.MethodGet, listURL, nil)
	if err != nil {
		return nil, err
	}
	req.Header.Set("Accept", "application/json")
	authorize(req, p, key)
	resp, err := http.DefaultClient.Do(req)
	if err != nil {
		return nil, fmt.Errorf("could not reach %s: %w", p.BaseURL, err)
	}
	defer resp.Body.Close()
	data, _ := io.ReadAll(io.LimitReader(resp.Body, 32<<20))
	if resp.StatusCode/100 != 2 {
		return nil, fmt.Errorf("HTTP %d from %s: %s", resp.StatusCode, strings.SplitN(listURL, "?", 2)[0], truncate(strings.TrimSpace(string(data)), 300))
	}
	entries, native, err := modelEntries(data)
	if err != nil {
		return nil, fmt.Errorf("%s/models: %w", p.BaseURL, err)
	}
	if len(entries) == 0 {
		return nil, fmt.Errorf("%s/models lists no models", p.BaseURL)
	}
	var own map[string]ModelCaps // what the list itself says, read here (Gemini's shape is its own)
	if p.api() == APIGemini {
		entries, own = geminiEntries(entries)
	}

	var described []ModelCaps
	if m.DescribeModels != nil {
		described = m.DescribeModels(ctx, entries)
	}
	var ollama map[string]ModelCaps
	if m.OllamaCaps != nil && (p.api() == APIChatCompletions || p.api() == APIResponses) {
		ollama = m.OllamaCaps(ctx, p.BaseURL, key, entries, native)
	}

	out := make([]FetchedModel, 0, len(entries))
	seen := map[string]bool{}
	for i, e := range entries {
		id := strOf(e["id"])
		if id == "" || seen[id] {
			continue
		}
		seen[id] = true
		md := FetchedModel{ID: id}
		for _, k := range []string{"display_name", "displayName", "name"} {
			if n := strOf(e[k]); n != "" && n != id {
				md.Name = n
				break
			}
		}
		var c ModelCaps
		var from []string
		if oc, ok := own[id]; ok && fillCaps(&c, oc) {
			from = append(from, "endpoint")
		}
		if oc, ok := ollama[id]; ok && fillCaps(&c, oc) {
			from = append(from, "ollama")
		}
		if i < len(described) && fillCaps(&c, described[i]) {
			from = append(from, described[i].Detected)
		}
		if ollama != nil {
			// Ollama runs a model with a smaller context than the catalog's maximum
			c.Context, c.Output = 0, 0
		}
		efforts := effortsOf(e)
		if len(efforts) > 0 && !strings.Contains(strings.Join(from, " "), "endpoint") {
			from = append([]string{"endpoint"}, from...)
		}
		md.Context, md.MaxTokens = c.Context, c.Output
		md.Images = c.Images != nil && *c.Images
		md.Reasoning = len(efforts) > 0 || c.Reasoning != nil && *c.Reasoning
		md.NoTools = c.Tools != nil && !*c.Tools
		if md.Reasoning {
			if len(efforts) == 0 {
				efforts = []string{"low", "medium", "high"}
			}
			md.Efforts = efforts
		}
		md.Detected = strings.Join(dedupe(from), " + ")
		out = append(out, md)
	}
	sort.SliceStable(out, func(i, j int) bool { return strings.ToLower(out[i].ID) < strings.ToLower(out[j].ID) })
	return out, nil
}

// modelEntries reads a model list in the shapes endpoints use: OpenAI/Anthropic {"data":[…]}, Gemini and Ollama
// {"models":[…]}, a bare array, or plain ids. native: Ollama's own /api/tags shape.
func modelEntries(data []byte) ([]map[string]interface{}, bool, error) {
	var doc interface{}
	if err := json.Unmarshal(data, &doc); err != nil {
		return nil, false, fmt.Errorf("the model list is not JSON")
	}
	var arr []interface{}
	native := false
	switch t := doc.(type) {
	case []interface{}:
		arr = t
	case map[string]interface{}:
		for _, k := range []string{"data", "models", "items", "result"} {
			if a, ok := t[k].([]interface{}); ok {
				arr = a
				break
			}
		}
	}
	var out []map[string]interface{}
	for _, it := range arr {
		switch t := it.(type) {
		case map[string]interface{}:
			id := strOf(t["id"])
			if id == "" {
				id = strOf(t["model"])
				if id != "" && t["digest"] != nil {
					native = true // Ollama's /api/tags
				}
			}
			if id == "" {
				id = strOf(t["name"])
			}
			if id != "" {
				t["id"] = id
				out = append(out, t)
			}
		case string:
			if s := strings.TrimSpace(t); s != "" {
				out = append(out, map[string]interface{}{"id": s})
			}
		}
	}
	return out, native, nil
}

// geminiEntries keeps the models that generate text, with ids without "models/", and what Gemini's list says about
// each (token limits, thinking).
func geminiEntries(in []map[string]interface{}) ([]map[string]interface{}, map[string]ModelCaps) {
	out := make([]map[string]interface{}, 0, len(in))
	own := map[string]ModelCaps{}
	for _, e := range in {
		if methods, ok := e["supportedGenerationMethods"].([]interface{}); ok {
			generates := false
			for _, mth := range methods {
				if s := strOf(mth); s == "generateContent" || s == "streamGenerateContent" {
					generates = true
				}
			}
			if !generates {
				continue
			}
		}
		id := strings.TrimPrefix(strOf(e["id"]), "models/")
		e["id"] = id
		c := ModelCaps{Detected: "endpoint"}
		if n, ok := e["inputTokenLimit"].(float64); ok {
			c.Context = int64(n)
		}
		if n, ok := e["outputTokenLimit"].(float64); ok {
			c.Output = int64(n)
		}
		if b, ok := e["thinking"].(bool); ok {
			c.Reasoning = &b
		}
		own[id] = c
		out = append(out, e)
	}
	return out, own
}

func fillCaps(c *ModelCaps, o ModelCaps) bool {
	added := false
	if c.Images == nil && o.Images != nil {
		c.Images, added = o.Images, true
	}
	if c.Reasoning == nil && o.Reasoning != nil {
		c.Reasoning, added = o.Reasoning, true
	}
	if c.Tools == nil && o.Tools != nil {
		c.Tools, added = o.Tools, true
	}
	if c.Context == 0 && o.Context > 0 {
		c.Context = o.Context
	}
	if c.Output == 0 && o.Output > 0 {
		c.Output = o.Output
	}
	return added && o.Detected != ""
}

func dedupe(in []string) []string {
	seen := map[string]bool{}
	var out []string
	for _, s := range in {
		for _, part := range strings.Split(s, " + ") {
			if part != "" && !seen[part] {
				seen[part] = true
				out = append(out, part)
			}
		}
	}
	return out
}

func strOf(v interface{}) string {
	s, _ := v.(string)
	return strings.TrimSpace(s)
}

// effortsOf reads the reasoning levels a list entry says its model takes, as pi-ai levels.
func effortsOf(d map[string]interface{}) []string {
	obj := func(v interface{}) map[string]interface{} {
		o, _ := v.(map[string]interface{})
		return o
	}
	rs := obj(d["reasoning"])
	for _, v := range []interface{}{rs["supported_efforts"], rs["efforts"], d["supported_reasoning_efforts"], d["reasoning_efforts"],
		d["supported_reasoning_levels"], d["supportedReasoningEfforts"], obj(d["capabilities"])["reasoning_efforts"]} {
		arr, _ := v.([]interface{})
		seen := map[string]bool{}
		for _, x := range arr {
			s := strOf(x)
			if o := obj(x); o != nil {
				for _, k := range []string{"effort", "reasoningEffort", "id", "name"} {
					if s = strOf(o[k]); s != "" {
						break
					}
				}
			}
			s = strings.ToLower(s)
			if s == "none" {
				s = "off"
			}
			if thinkingLevels[s] {
				seen[s] = true
			}
		}
		if len(seen) > 0 {
			var out []string
			for _, lvl := range []string{"off", "minimal", "low", "medium", "high", "xhigh", "max"} {
				if seen[lvl] {
					out = append(out, lvl)
				}
			}
			return out
		}
	}
	return nil
}

// --- connection test -----------------------------------------------------------------------------

// ProviderTestResult is the answer of a connection test.
type ProviderTestResult struct {
	OK        bool   `json:"ok"`
	Status    int    `json:"status,omitempty"`
	LatencyMs int64  `json:"latency_ms,omitempty"`
	Model     string `json:"model,omitempty"`
	Reply     string `json:"reply,omitempty"`
	Error     string `json:"error,omitempty"`
	Hint      string `json:"hint,omitempty"`
	URL       string `json:"url,omitempty"`
}

func (m *Manager) handleTestProvider(w http.ResponseWriter, r *http.Request) {
	p, key, model, ok := m.readProviderRequest(w, r)
	if !ok {
		return
	}
	if model == "" && len(p.Models) > 0 {
		model = p.Models[0].ID
	}
	writeJSON(w, http.StatusOK, map[string]interface{}{"success": true, "result": testProvider(r.Context(), p, key, model)})
}

// testProvider sends one short message to the model through the provider's API, with the provider's URL, key and
// headers, as dsh will.
func testProvider(ctx context.Context, p CustomProvider, key, model string) ProviderTestResult {
	res := ProviderTestResult{Model: model}
	if model == "" {
		res.Error = "add a model first (the test sends one short message to it)"
		return res
	}
	if key == "" {
		key = noKeyValue
	}
	const prompt = "Reply with the single word: ok"
	var body interface{}
	switch p.api() {
	case APIResponses:
		res.URL = p.BaseURL + "/responses"
		body = map[string]interface{}{"model": model, "input": prompt, "stream": false}
	case APIAnthropic:
		res.URL = p.rootURL() + "/v1/messages"
		body = map[string]interface{}{"model": model, "max_tokens": 64, "messages": []map[string]string{{"role": "user", "content": prompt}}}
	case APIGemini:
		res.URL = p.BaseURL + "/models/" + url.PathEscape(model) + ":generateContent"
		body = map[string]interface{}{"contents": []map[string]interface{}{{"role": "user", "parts": []map[string]string{{"text": prompt}}}}}
	default:
		res.URL = p.BaseURL + "/chat/completions"
		body = map[string]interface{}{"model": model, "messages": []map[string]string{{"role": "user", "content": prompt}}, "stream": false}
	}
	ctx, cancel := context.WithTimeout(ctx, 90*time.Second)
	defer cancel()
	payload, _ := json.Marshal(body)
	req, err := http.NewRequestWithContext(ctx, http.MethodPost, res.URL, bytes.NewReader(payload))
	if err != nil {
		res.Error = err.Error()
		return res
	}
	req.Header.Set("Content-Type", "application/json")
	authorize(req, p, key)
	start := time.Now()
	resp, err := http.DefaultClient.Do(req)
	res.LatencyMs = time.Since(start).Milliseconds()
	if err != nil {
		res.Error = err.Error()
		res.Hint = "Cannot reach the server: check the base URL and the connection."
		return res
	}
	defer resp.Body.Close()
	data, _ := io.ReadAll(io.LimitReader(resp.Body, 2<<20))
	res.Status = resp.StatusCode
	if resp.StatusCode/100 == 2 {
		reply, ok := replyText(p.api(), data)
		if !ok {
			res.Error = "HTTP " + fmt.Sprint(resp.StatusCode) + " but not an answer of the " + p.api() + " API: " + truncate(strings.TrimSpace(string(data)), 200)
			res.Hint = "Check the API type and the base URL (" + baseURLAdvice(p.api()) + ")."
			return res
		}
		res.OK, res.Reply = true, truncate(strings.TrimSpace(reply), 200)
		return res
	}
	res.Error = fmt.Sprintf("HTTP %d: %s", resp.StatusCode, errorMessage(data))
	lower := strings.ToLower(res.Error)
	keyProblem := strings.Contains(lower, "api key") || strings.Contains(lower, "api-key") || strings.Contains(lower, "api_key") || strings.Contains(lower, "unauthorized")
	switch {
	case keyProblem || resp.StatusCode == 401 || resp.StatusCode == 403:
		res.Hint = "The key was refused: check the key, and any header the provider needs."
	case resp.StatusCode == 404:
		res.Hint = "Not found: dsh calls " + res.URL + ". Check the base URL (" + baseURLAdvice(p.api()) + "), the API type and the model id."
	case resp.StatusCode == 400 || resp.StatusCode == 422:
		res.Hint = "The provider rejected the request: check the model id."
	case resp.StatusCode == 429:
		res.Hint = "Rate limited or out of credit."
	}
	return res
}

// baseURLAdvice is what a base URL of each API usually looks like.
func baseURLAdvice(api string) string {
	switch api {
	case APIAnthropic:
		return "like https://api.anthropic.com, with or without /v1"
	case APIGemini:
		return "like https://generativelanguage.googleapis.com/v1beta"
	}
	return "it usually ends in /v1"
}

// replyText finds the model's text in an answer of each API.
func replyText(api string, data []byte) (string, bool) {
	var doc map[string]interface{}
	if json.Unmarshal(data, &doc) != nil {
		return "", false
	}
	texts := func(list interface{}, field string) string {
		arr, _ := list.([]interface{})
		var b strings.Builder
		for _, x := range arr {
			if o, ok := x.(map[string]interface{}); ok {
				b.WriteString(strOf(o[field]))
			}
		}
		return b.String()
	}
	switch api {
	case APIResponses:
		if s := strOf(doc["output_text"]); s != "" {
			return s, true
		}
		out, ok := doc["output"].([]interface{})
		var b strings.Builder
		for _, it := range out {
			if o, _ := it.(map[string]interface{}); o != nil {
				b.WriteString(texts(o["content"], "text"))
			}
		}
		return b.String(), ok || doc["object"] == "response"
	case APIAnthropic:
		_, ok := doc["content"].([]interface{})
		return texts(doc["content"], "text"), ok
	case APIGemini:
		cands, ok := doc["candidates"].([]interface{})
		var b strings.Builder
		for _, c := range cands {
			if o, _ := c.(map[string]interface{}); o != nil {
				if content, _ := o["content"].(map[string]interface{}); content != nil {
					b.WriteString(texts(content["parts"], "text"))
				}
			}
		}
		return b.String(), ok
	default:
		choices, ok := doc["choices"].([]interface{})
		var b strings.Builder
		for _, c := range choices {
			if o, _ := c.(map[string]interface{}); o != nil {
				if msg, _ := o["message"].(map[string]interface{}); msg != nil {
					b.WriteString(strOf(msg["content"]))
				}
			}
		}
		return b.String(), ok
	}
}

// errorMessage is the message inside an error answer ({"error":{"message"}}, {"error":"…"}, {"message"}), else the body.
func errorMessage(data []byte) string {
	var doc struct {
		Error   json.RawMessage `json:"error"`
		Message string          `json:"message"`
	}
	if json.Unmarshal(data, &doc) == nil {
		var obj struct {
			Message string `json:"message"`
		}
		if json.Unmarshal(doc.Error, &obj) == nil && obj.Message != "" {
			return obj.Message
		}
		var s string
		if json.Unmarshal(doc.Error, &s) == nil && s != "" {
			return s
		}
		if doc.Message != "" {
			return doc.Message
		}
	}
	return truncate(strings.TrimSpace(string(data)), 300)
}
