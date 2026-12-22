package opencode

// Tests of the cloud adapter: the v2 JSON shapes (Session.Info, Session.Message.Info, Permission.Request,
// Form.Info) to the cloudmcp contract, and the adapter's calls against a fake HTTP API. No opencode server is
// started: the API is an httptest server.

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net/http"
	"net/http/httptest"
	"net/url"
	"os/exec"
	"reflect"
	"strconv"
	"strings"
	"sync"
	"testing"

	"gemini-server/pkg/cloudmcp"
)

// fromJSON decodes one inline fixture into a v2 API shape.
func fromJSON[T any](t *testing.T, raw string) T {
	t.Helper()
	var v T
	if raw != "" {
		if err := json.Unmarshal([]byte(raw), &v); err != nil {
			t.Fatalf("fixture %s: %v", raw, err)
		}
	}
	return v
}

func TestSessionOf(t *testing.T) {
	tests := []struct {
		name string
		in   string
		want cloudmcp.Session
	}{
		{
			name: "full session",
			in:   `{"id":"ses_1","title":"Fix the build","model":{"id":"gpt-5","providerID":"openai","variant":"high"},"time":{"created":1,"updated":1700000000123},"location":{"directory":"/data/workspace"}}`,
			want: cloudmcp.Session{ID: "ses_1", Agent: "opencode", Title: "Fix the build", Directory: "/data/workspace", Model: "openai/gpt-5", UpdatedAt: 1700000000123},
		},
		{
			name: "no model, no title, no directory",
			in:   `{"id":"ses_2","time":{"created":5,"updated":7}}`,
			want: cloudmcp.Session{ID: "ses_2", Agent: "opencode", UpdatedAt: 7},
		},
		{
			name: "sub-agent session carries its parent",
			in:   `{"id":"ses_child","parentID":"ses_parent","time":{"created":1,"updated":3}}`,
			want: cloudmcp.Session{ID: "ses_child", Agent: "opencode", Parent: "ses_parent", UpdatedAt: 3},
		},
		{
			name: "blank or self parent is none",
			in:   `{"id":"ses_self","parentID":" ses_self ","time":{"updated":4}}`,
			want: cloudmcp.Session{ID: "ses_self", Agent: "opencode", UpdatedAt: 4},
		},
		{
			name: "model without a provider keeps its id",
			in:   `{"id":"ses_3","model":{"id":"local-model"},"time":{"created":1,"updated":2}}`,
			want: cloudmcp.Session{ID: "ses_3", Agent: "opencode", Model: "local-model", UpdatedAt: 2},
		},
	}
	for _, tt := range tests {
		t.Run(tt.name, func(t *testing.T) {
			if got := sessionOf(fromJSON[sessionInfo](t, tt.in)); !reflect.DeepEqual(got, tt.want) {
				t.Errorf("sessionOf() = %+v, want %+v", got, tt.want)
			}
		})
	}
}

func TestListSessions(t *testing.T) {
	info := func(id string, updated int64) sessionInfo {
		return sessionInfo{ID: id, Time: sessionTime{Updated: updated}}
	}
	page := func(next string, items ...sessionInfo) sessionPage {
		p := sessionPage{Data: items}
		p.Cursor.Next = next
		return p
	}
	many := func(n int, items []sessionInfo) []cloudmcp.Session {
		out := make([]cloudmcp.Session, 0, n*len(items))
		for i := 0; i < n; i++ {
			for _, s := range items {
				out = append(out, sessionOf(s))
			}
		}
		return out
	}
	hundred := make([]sessionInfo, 0, 100)
	for i := 1; i <= 100; i++ {
		hundred = append(hundred, info(fmt.Sprintf("ses_%d", i), 1))
	}
	endless := page("again", info("ses_s", 1))
	hundredPage := page("again", hundred...)

	tests := []struct {
		name      string
		pages     map[string]sessionPage
		errAt     string // the cursor whose fetch fails
		want      []cloudmcp.Session
		wantCalls int
		wantErr   bool
	}{
		{
			name:      "one page",
			pages:     map[string]sessionPage{"": page("", info("ses_b", 20), info("ses_a", 10))},
			want:      []cloudmcp.Session{sessionOf(info("ses_b", 20)), sessionOf(info("ses_a", 10))},
			wantCalls: 1,
		},
		{
			name:      "two pages, newest first overall",
			pages:     map[string]sessionPage{"": page("n2", info("ses_b", 20)), "n2": page("", info("ses_c", 30), info("ses_a", 10))},
			want:      []cloudmcp.Session{sessionOf(info("ses_c", 30)), sessionOf(info("ses_b", 20)), sessionOf(info("ses_a", 10))},
			wantCalls: 2,
		},
		{
			name:      "empty next cursor ends the list",
			pages:     map[string]sessionPage{"": page("", info("ses_a", 10))},
			want:      []cloudmcp.Session{sessionOf(info("ses_a", 10))},
			wantCalls: 1,
		},
		{
			name:      "entries without an id are dropped",
			pages:     map[string]sessionPage{"": page("", info("", 99), info("ses_a", 10))},
			want:      []cloudmcp.Session{sessionOf(info("ses_a", 10))},
			wantCalls: 1,
		},
		{
			name:      "cap reached: 20 pages",
			pages:     map[string]sessionPage{"": endless, "again": endless},
			want:      many(sessionListMaxPages, endless.Data),
			wantCalls: sessionListMaxPages,
		},
		{
			name:      "cap reached: 1000 sessions",
			pages:     map[string]sessionPage{"": hundredPage, "again": hundredPage},
			want:      many(sessionListMaxSessions/len(hundred), hundred),
			wantCalls: sessionListMaxSessions / len(hundred),
		},
		{
			name:      "error on the second page, no partial list",
			pages:     map[string]sessionPage{"": page("n2", info("ses_b", 20))},
			errAt:     "n2",
			wantErr:   true,
			wantCalls: 2,
		},
	}
	for _, tt := range tests {
		t.Run(tt.name, func(t *testing.T) {
			calls := 0
			fetch := func(_ context.Context, cursor string) (sessionPage, error) {
				calls++
				if tt.errAt != "" && cursor == tt.errAt {
					return sessionPage{}, errors.New("page failed")
				}
				p, ok := tt.pages[cursor]
				if !ok {
					t.Fatalf("fetch asked for unknown cursor %q", cursor)
				}
				return p, nil
			}
			got, err := listSessions(context.Background(), fetch)
			if (err != nil) != tt.wantErr {
				t.Fatalf("listSessions() error = %v, wantErr %v", err, tt.wantErr)
			}
			if tt.wantErr {
				if got != nil {
					t.Fatalf("a failed page must not return a partial list, got %#v", got)
				}
				return
			}
			if calls != tt.wantCalls {
				t.Fatalf("fetch called %d times, want %d", calls, tt.wantCalls)
			}
			if !reflect.DeepEqual(got, tt.want) {
				t.Fatalf("listSessions() = %d sessions, want %d", len(got), len(tt.want))
			}
		})
	}
}

func TestStatusOf(t *testing.T) {
	tests := []struct {
		name       string
		session    string
		perms      string
		forms      string
		wantState  string
		wantWait   string
		wantOption []string
	}{
		{
			name:      "turn running, never idle",
			session:   `{"id":"ses_1","time":{"created":1,"updated":2,"busy":10}}`,
			wantState: "running",
		},
		{
			name:      "turn running after an earlier idle",
			session:   `{"id":"ses_1","time":{"created":1,"updated":20,"busy":20,"idle":10}}`,
			wantState: "running",
		},
		{
			name:      "idle after the turn",
			session:   `{"id":"ses_1","outcome":"succeeded","time":{"created":1,"updated":20,"busy":10,"idle":20}}`,
			wantState: "idle",
		},
		{
			name:      "never prompted",
			session:   `{"id":"ses_1","time":{"created":1,"updated":2}}`,
			wantState: "idle",
		},
		{
			name:      "last turn failed",
			session:   `{"id":"ses_1","outcome":"failed","time":{"created":1,"updated":20,"busy":10,"idle":20}}`,
			wantState: "error",
		},
		{
			name:      "interrupted is not an error",
			session:   `{"id":"ses_1","outcome":"interrupted","time":{"created":1,"updated":20,"busy":10,"idle":20}}`,
			wantState: "idle",
		},
		{
			name:      "a running turn after a failed one is running",
			session:   `{"id":"ses_1","outcome":"failed","time":{"created":1,"updated":30,"busy":30,"idle":20}}`,
			wantState: "running",
		},
		{
			name:       "permission waiting",
			session:    `{"id":"ses_1","time":{"created":1,"updated":2,"busy":1}}`,
			perms:      `[{"id":"per_1","sessionID":"ses_1","action":"shell","resources":["rm -rf build"]}]`,
			wantState:  "waiting",
			wantWait:   "shell: rm -rf build",
			wantOption: []string{"once", "always", "reject"},
		},
		{
			name:       "permission message wins",
			session:    `{"id":"ses_1","time":{"created":1,"updated":2}}`,
			perms:      `[{"id":"per_1","sessionID":"ses_1","action":"edit","resources":["/a.go"],"message":"May I edit a.go?"}]`,
			wantState:  "waiting",
			wantWait:   "May I edit a.go?",
			wantOption: []string{"once", "always", "reject"},
		},
		{
			name:       "question form waiting",
			session:    `{"id":"ses_1","time":{"created":1,"updated":2}}`,
			forms:      `[{"id":"frm_1","sessionID":"ses_1","title":"Questions","metadata":{"kind":"question"},"fields":[{"key":"file","title":"File","description":"Which file?","type":"string","options":[{"value":"a","label":"A"},{"value":"b","label":"B"}]},{"key":"more","title":"Anything else?","type":"boolean"}]}]`,
			wantState:  "waiting",
			wantWait:   "Which file?",
			wantOption: []string{"A", "B", "Yes", "No"},
		},
		{
			name:      "plain form waiting shows the field title",
			session:   `{"id":"ses_1","time":{"created":1,"updated":2}}`,
			forms:     `[{"id":"frm_2","sessionID":"ses_1","title":"Setup","fields":[{"key":"dir","title":"Directory","type":"string"}]}]`,
			wantState: "waiting",
			wantWait:  "Directory",
		},
		{
			name:       "waiting wins over running",
			session:    `{"id":"ses_1","time":{"created":1,"updated":2,"busy":2}}`,
			perms:      `[{"id":"per_1","sessionID":"ses_1","action":"webfetch","resources":["https://example.com"]}]`,
			wantState:  "waiting",
			wantWait:   "webfetch: https://example.com",
			wantOption: []string{"once", "always", "reject"},
		},
	}
	for _, tt := range tests {
		t.Run(tt.name, func(t *testing.T) {
			got := statusOf(fromJSON[sessionInfo](t, tt.session), fromJSON[[]permissionRequest](t, tt.perms), fromJSON[[]formInfo](t, tt.forms))
			if got.State != tt.wantState {
				t.Errorf("State = %q, want %q", got.State, tt.wantState)
			}
			if got.WaitingOn != tt.wantWait {
				t.Errorf("WaitingOn = %q, want %q", got.WaitingOn, tt.wantWait)
			}
			if !reflect.DeepEqual(got.Options, tt.wantOption) {
				t.Errorf("Options = %v, want %v", got.Options, tt.wantOption)
			}
			if got.ID != "ses_1" || got.Agent != "opencode" {
				t.Errorf("embedded session = %+v, want ses_1/opencode", got.Session)
			}
		})
	}
}

func TestMessagesOf(t *testing.T) {
	tests := []struct {
		name     string
		in       string
		maxChars int
		want     []cloudmcp.Message
	}{
		{
			name: "user and assistant text, oldest first",
			in: `[
				{"id":"m4","type":"assistant","time":{"created":40},"content":[{"type":"text","text":"second part"},{"type":"reasoning","text":"thinking"},{"type":"text","text":"first part"}]},
				{"id":"m3","type":"user","time":{"created":30},"text":"third"},
				{"id":"m2","type":"assistant","time":{"created":20},"content":[{"type":"tool","id":"t1","name":"shell"}]},
				{"id":"m1","type":"user","time":{"created":10},"text":"first"}
			]`,
			want: []cloudmcp.Message{
				{Role: "user", Text: "first", Time: 10},
				{Role: "user", Text: "third", Time: 30},
				{Role: "assistant", Text: "second part\n\nfirst part", Time: 40},
			},
		},
		{
			name: "markers and empty texts are dropped",
			in: `[
				{"id":"m4","type":"idle","time":{"created":40},"outcome":"succeeded"},
				{"id":"m3","type":"assistant","time":{"created":30},"content":[{"type":"text","text":"   "}]},
				{"id":"m2","type":"system","time":{"created":20},"text":"note"},
				{"id":"m1","type":"user","time":{"created":10},"text":"hi"}
			]`,
			want: []cloudmcp.Message{{Role: "user", Text: "hi", Time: 10}},
		},
		{
			name:     "texts are cut to maxChars",
			in:       `[{"id":"m1","type":"user","time":{"created":1},"text":"hello world"}]`,
			maxChars: 5,
			want:     []cloudmcp.Message{{Role: "user", Text: "hello", Time: 1}},
		},
		{
			name: "empty page",
			in:   `[]`,
			want: []cloudmcp.Message{},
		},
	}
	for _, tt := range tests {
		t.Run(tt.name, func(t *testing.T) {
			got := messagesOf(fromJSON[[]messageInfo](t, tt.in), tt.maxChars)
			if !reflect.DeepEqual(got, tt.want) {
				t.Errorf("messagesOf() = %+v, want %+v", got, tt.want)
			}
		})
	}
}

func TestCutText(t *testing.T) {
	tests := []struct {
		in   string
		max  int
		want string
	}{
		{"hello", 0, "hello"},
		{"hello", -1, "hello"},
		{"hello", 10, "hello"},
		{"hello", 2, "he"},
		{"héllo", 4, "héll"},
		{"héllo", 1, "h"},
	}
	for _, tt := range tests {
		if got := cutText(tt.in, tt.max); got != tt.want {
			t.Errorf("cutText(%q, %d) = %q, want %q", tt.in, tt.max, got, tt.want)
		}
	}
}

func TestModelRefFromString(t *testing.T) {
	tests := []struct {
		in   string
		want modelRef
	}{
		{"savant/subq-savant-1.4", modelRef{ID: "subq-savant-1.4", ProviderID: "savant"}},
		{"openrouter/anthropic/claude", modelRef{ID: "anthropic/claude", ProviderID: "openrouter"}},
		{"solo-model", modelRef{ID: "solo-model"}},
		{"", modelRef{}},
		{" provider/model ", modelRef{ID: "model", ProviderID: "provider"}},
	}
	for _, tt := range tests {
		if got := modelRefFromString(tt.in); got != tt.want {
			t.Errorf("modelRefFromString(%q) = %+v, want %+v", tt.in, got, tt.want)
		}
	}
}

func TestModelResultOf(t *testing.T) {
	tests := []struct {
		name string
		id   string
		in   modelRef
		want cloudmcp.ModelResult
	}{
		{
			name: "id is the chat id, not the model id",
			id:   "ses_1",
			in:   modelRef{ID: "gpt-5", ProviderID: "openai", Variant: "high"},
			want: cloudmcp.ModelResult{ID: "ses_1", Model: "openai/gpt-5", Effort: "high"},
		},
		{
			name: "model without provider or variant",
			id:   "ses_2",
			in:   modelRef{ID: "local-model"},
			want: cloudmcp.ModelResult{ID: "ses_2", Model: "local-model"},
		},
	}
	for _, tt := range tests {
		t.Run(tt.name, func(t *testing.T) {
			got := modelResultOf(tt.id, tt.in)
			if got != tt.want {
				t.Errorf("modelResultOf() = %+v, want %+v", got, tt.want)
			}
			if got.ID != tt.id {
				t.Errorf("ID = %q, want the chat id %q", got.ID, tt.id)
			}
		})
	}
}

func TestNewMessageID(t *testing.T) {
	const hexDigits = "0123456789abcdef"
	a, b := newMessageID(), newMessageID()
	if a == b {
		t.Fatalf("two ids are the same: %q", a)
	}
	for _, id := range []string{a, b} {
		// msg_ + 12 hex + 14 base62
		if len(id) != len("msg_")+12+14 || !strings.HasPrefix(id, "msg_") {
			t.Fatalf("id %q is not msg_ + 12 hex + 14 base62", id)
		}
		for _, r := range id[len("msg_") : len("msg_")+12] {
			if !strings.ContainsRune(hexDigits, r) {
				t.Errorf("id %q: %q is not a hex digit", id, r)
			}
		}
		for _, r := range id[len("msg_")+12:] {
			if !strings.ContainsRune(base62, r) {
				t.Errorf("id %q: %q is not base62", id, r)
			}
		}
	}
}

// ------------------------------------------------------------------ calls against a fake API

// fakeCloud points a Cloud at an httptest server standing in for `opencode serve`: a live exited channel makes
// the manager look running, so Manager.Call goes straight to the server instead of starting a process.
func fakeCloud(t *testing.T, h http.HandlerFunc) *Cloud {
	t.Helper()
	srv := httptest.NewServer(h)
	t.Cleanup(srv.Close)
	u, err := url.Parse(srv.URL)
	if err != nil {
		t.Fatal(err)
	}
	port, err := strconv.Atoi(u.Port())
	if err != nil {
		t.Fatal(err)
	}
	m := NewManager(t.TempDir(), t.TempDir(), "")
	m.port = port
	m.cmd = &exec.Cmd{}
	m.exited = make(chan struct{})
	return NewCloud(m)
}

// apiLog records the requests a fake API saw, safely across the server's goroutine.
type apiLog struct {
	mu    sync.Mutex
	calls []string
}

func (l *apiLog) add(r *http.Request) {
	body, _ := io.ReadAll(r.Body)
	call := r.Method + " " + r.URL.RequestURI()
	if len(body) > 0 {
		call += " " + string(body)
	}
	l.mu.Lock()
	defer l.mu.Unlock()
	l.calls = append(l.calls, call)
}

func (l *apiLog) all() []string {
	l.mu.Lock()
	defer l.mu.Unlock()
	return append([]string(nil), l.calls...)
}

func TestListReturnsSubAgentSessions(t *testing.T) {
	log := &apiLog{}
	c := fakeCloud(t, func(w http.ResponseWriter, r *http.Request) {
		log.add(r)
		if r.URL.Path != "/api/session" {
			http.NotFound(w, r)
			return
		}
		fmt.Fprint(w, `{"data":[
			{"id":"ses_root","time":{"created":1,"updated":20}},
			{"id":"ses_child","parentID":"ses_root","time":{"created":2,"updated":10}}
		],"cursor":{}}`)
	})
	got, err := c.List(context.Background())
	if err != nil {
		t.Fatal(err)
	}
	if len(got) != 2 || got[0].ID != "ses_root" || got[1].ID != "ses_child" {
		t.Fatalf("List() = %+v, want the chat and the sub-agent session under it", got)
	}
	for _, call := range log.all() {
		if strings.Contains(call, "parentID") {
			t.Fatalf("List asked for top-level chats only: %q", call)
		}
	}
}

func TestStatusContextUsage(t *testing.T) {
	tests := []struct {
		name      string
		session   string
		usage     string
		usageCode int
		wantUsed  int64
		wantLimit int64
	}{
		{
			name:      "the endpoint answers without token totals",
			session:   `{"data":{"id":"ses_1","time":{"created":1,"updated":2}}}`,
			usage:     `{"data":{"estimatedTotal":1200,"window":{"limit":200000}}}`,
			usageCode: http.StatusOK,
			wantUsed:  1200,
			wantLimit: 200000,
		},
		{
			name:      "the window limit survives a zero estimate",
			session:   `{"data":{"id":"ses_1","time":{"created":1,"updated":2}}}`,
			usage:     `{"data":{"estimatedTotal":0,"window":{"limit":128000}}}`,
			usageCode: http.StatusOK,
			wantLimit: 128000,
		},
		{
			name:      "a failed read is unknown, not the session's cumulative totals",
			session:   `{"data":{"id":"ses_1","tokens":{"input":900,"output":100},"time":{"created":1,"updated":2}}}`,
			usage:     `{"error":"no context usage"}`,
			usageCode: http.StatusInternalServerError,
		},
	}
	for _, tt := range tests {
		t.Run(tt.name, func(t *testing.T) {
			c := fakeCloud(t, func(w http.ResponseWriter, r *http.Request) {
				switch r.URL.Path {
				case "/api/session/ses_1":
					fmt.Fprint(w, tt.session)
				case "/api/experimental/session/ses_1/context/usage":
					w.WriteHeader(tt.usageCode)
					fmt.Fprint(w, tt.usage)
				default:
					fmt.Fprint(w, `{"data":[]}`)
				}
			})
			st, err := c.Status(context.Background(), "ses_1")
			if err != nil {
				t.Fatal(err)
			}
			if st.ContextUsed != tt.wantUsed || st.ContextLimit != tt.wantLimit {
				t.Fatalf("context = %d/%d, want %d/%d", st.ContextUsed, st.ContextLimit, tt.wantUsed, tt.wantLimit)
			}
		})
	}
}

func TestNewAppliesEffortWithoutModel(t *testing.T) {
	log := &apiLog{}
	c := fakeCloud(t, func(w http.ResponseWriter, r *http.Request) {
		log.add(r)
		switch r.URL.Path {
		case "/api/session":
			fmt.Fprint(w, `{"data":{"id":"ses_1","model":{"id":"default","providerID":"prov"},"time":{"created":1,"updated":2}}}`)
		case "/api/session/ses_1/model":
			w.WriteHeader(http.StatusNoContent)
		default:
			http.NotFound(w, r)
		}
	})
	got, err := c.New(context.Background(), cloudmcp.NewParams{Effort: "high"})
	if err != nil {
		t.Fatal(err)
	}
	want := modelRef{ID: "default", ProviderID: "prov", Variant: "high"}
	var switched modelBody
	found := false
	for _, call := range log.all() {
		rest, ok := strings.CutPrefix(call, "POST /api/session/ses_1/model ")
		if !ok {
			continue
		}
		found = true
		if err := json.Unmarshal([]byte(rest), &switched); err != nil {
			t.Fatalf("model body %q: %v", rest, err)
		}
	}
	if !found {
		t.Fatal("New did not switch the new session's model to apply the effort")
	}
	if switched.Model != want {
		t.Fatalf("model switch = %+v, want %+v", switched.Model, want)
	}
	if got.Model != "prov/default" {
		t.Fatalf("Session.Model = %q, want prov/default", got.Model)
	}
}

func TestNewKeepsSessionOnEffortError(t *testing.T) {
	log := &apiLog{}
	var mu sync.Mutex
	modelCalls := 0
	c := fakeCloud(t, func(w http.ResponseWriter, r *http.Request) {
		log.add(r)
		switch r.URL.Path {
		case "/api/session":
			fmt.Fprint(w, `{"data":{"id":"ses_1","model":{"id":"default","providerID":"prov"}}}`)
		case "/api/session/ses_1/model":
			mu.Lock()
			modelCalls++
			first := modelCalls == 1
			mu.Unlock()
			if first {
				http.Error(w, "unknown variant", http.StatusBadRequest)
				return
			}
			w.WriteHeader(http.StatusNoContent)
		default:
			http.NotFound(w, r)
		}
	})
	got, err := c.New(context.Background(), cloudmcp.NewParams{Effort: "ultra"})
	if err == nil {
		t.Fatal("New() must report a failed effort switch")
	}
	if got.ID != "ses_1" {
		t.Fatalf("New() on error = %+v, want the created session ses_1 kept reachable", got)
	}
	if !strings.Contains(err.Error(), "ses_1") {
		t.Fatalf("error %q does not name the created session", err)
	}
	// Retrying on the id the error names must not create the session again.
	if _, err := c.Model(context.Background(), got.ID, "prov/default", "high"); err != nil {
		t.Fatal(err)
	}
	creates := 0
	for _, call := range log.all() {
		if strings.HasPrefix(call, "POST /api/session ") || call == "POST /api/session" {
			creates++
		}
	}
	if creates != 1 {
		t.Fatalf("created %d sessions, want one: %v", creates, log.all())
	}
}

func TestMessagesPagesForText(t *testing.T) {
	log := &apiLog{}
	toolStep := func(id string, created int) string {
		return fmt.Sprintf(`{"id":%q,"type":"assistant","time":{"created":%d},"content":[{"type":"tool","id":"t-%s","name":"shell"}]}`, id, created, id)
	}
	newest := strings.Join([]string{toolStep("m4", 40), toolStep("m3", 30), toolStep("m2", 20)}, ",")
	c := fakeCloud(t, func(w http.ResponseWriter, r *http.Request) {
		log.add(r)
		if r.URL.Path != "/api/session/ses_1/message" {
			http.NotFound(w, r)
			return
		}
		if r.URL.Query().Get("cursor") == "" {
			fmt.Fprintf(w, `{"data":[%s],"cursor":{"next":"older"}}`, newest)
			return
		}
		fmt.Fprint(w, `{"data":[
			{"id":"a2","type":"assistant","time":{"created":200},"content":[{"type":"text","text":"answer"}]},
			{"id":"u1","type":"user","time":{"created":100},"text":"question"}
		],"cursor":{}}`)
	})
	got, err := c.Messages(context.Background(), "ses_1", 3, 0)
	if err != nil {
		t.Fatal(err)
	}
	want := []cloudmcp.Message{
		{Role: "user", Text: "question", Time: 100},
		{Role: "assistant", Text: "answer", Time: 200},
	}
	if !reflect.DeepEqual(got, want) {
		t.Fatalf("Messages() = %+v, want %+v", got, want)
	}
	if calls := log.all(); len(calls) != 2 {
		t.Fatalf("message list read %d pages, want the newest then one older: %v", len(calls), calls)
	}
}

func TestMessagesFindsTextBehindToolSteps(t *testing.T) {
	// Newest first: ten tool-only steps, then the user message that started the turn.
	queue := make([]string, 0, 11)
	for i := 0; i < 10; i++ {
		queue = append(queue, fmt.Sprintf(`{"id":"m%d","type":"assistant","time":{"created":%d},"content":[{"type":"tool","id":"t%d","name":"shell"}]}`, i, 50-i, i))
	}
	queue = append(queue, `{"id":"u1","type":"user","time":{"created":10},"text":"question"}`)
	var mu sync.Mutex
	c := fakeCloud(t, func(w http.ResponseWriter, r *http.Request) {
		if r.URL.Path != "/api/session/ses_1/message" {
			http.NotFound(w, r)
			return
		}
		// Honor the requested page size, so a limit-sized page really holds only tool steps.
		mu.Lock()
		n, _ := strconv.Atoi(r.URL.Query().Get("limit"))
		page := queue
		if n > 0 && n < len(page) {
			page = page[:n]
		}
		queue = queue[len(page):]
		next := len(queue) > 0
		mu.Unlock()
		if next {
			fmt.Fprintf(w, `{"data":[%s],"cursor":{"next":"more"}}`, strings.Join(page, ","))
			return
		}
		fmt.Fprintf(w, `{"data":[%s],"cursor":{}}`, strings.Join(page, ","))
	})
	got, err := c.Messages(context.Background(), "ses_1", 1, 0)
	if err != nil {
		t.Fatal(err)
	}
	want := []cloudmcp.Message{{Role: "user", Text: "question", Time: 10}}
	if !reflect.DeepEqual(got, want) {
		t.Fatalf("Messages() = %+v, want the user message behind the tool steps", got)
	}
}

func TestMessagesStopsOnEndlessCursor(t *testing.T) {
	log := &apiLog{}
	c := fakeCloud(t, func(w http.ResponseWriter, r *http.Request) {
		log.add(r)
		if r.URL.Path != "/api/session/ses_1/message" {
			http.NotFound(w, r)
			return
		}
		fmt.Fprint(w, `{"data":[{"id":"m1","type":"assistant","time":{"created":1},"content":[{"type":"tool","id":"t","name":"shell"}]}],"cursor":{"next":"again"}}`)
	})
	if _, err := c.Messages(context.Background(), "ses_1", 5, 0); err != nil {
		t.Fatal(err)
	}
	if calls := log.all(); len(calls) != messageListMaxPages {
		t.Fatalf("read %d pages of an endless cursor, want the cap %d", len(calls), messageListMaxPages)
	}
}
