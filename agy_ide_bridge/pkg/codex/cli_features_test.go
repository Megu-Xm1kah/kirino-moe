package codex

import (
	"context"
	"encoding/json"
	"net/http/httptest"
	"reflect"
	"strings"
	"testing"
)

func TestCLIFeatureRoutes(t *testing.T) {
	const fixture = `name stage enabled

agent_message_board                      under development  false
api_key_cyber_access_programs            stable             true
guardianv3.shadow_enabled                under development  false
`
	const body = `{"name":"a_B-2"}`
	const dottedBody = `{"name":"guardianv3.shadow_enabled"}`
	for _, tc := range []struct{ method, path, body, args, out, extra string }{
		{"GET", "doctor", "", "doctor --json", "{}", `{"report":{}}`},
		{"GET", "doctor?network_only=true", "", "doctor --json --network-only", "{}", `{"report":{}}`},
		{"GET", "doctor?network_only=1", "", "doctor --json --network-only", "{}", `{"report":{}}`},
		{"GET", "features", "", "features list", fixture, `{"features":[{"name":"agent_message_board","stage":"under development","enabled":false},{"name":"api_key_cyber_access_programs","stage":"stable","enabled":true},{"name":"guardianv3.shadow_enabled","stage":"under development","enabled":false}]}`},
		{"POST", "features/enable", body, "features enable a_B-2", "enabled", "{}"},
		{"POST", "features/enable", dottedBody, "features enable guardianv3.shadow_enabled", "enabled", "{}"},
		{"POST", "features/disable", body, "features disable a_B-2", "disabled", "{}"},
		{"POST", "features/disable", dottedBody, "features disable guardianv3.shadow_enabled", "disabled", "{}"},
		{"POST", "remote-control/start", "", "remote-control --json start", `{"ok":true}`, `{"result":{"ok":true}}`},
		{"POST", "remote-control/stop", "", "remote-control --json stop", "stopped", `{"result":null}`},
		{"POST", "remote-control/pair", "", "remote-control --json pair", `{"code":"abc"}`, `{"result":{"code":"abc"}}`},
	} {
		t.Run(tc.path, func(t *testing.T) {
			w := httptest.NewRecorder()
			r := httptest.NewRequest(tc.method, "/api/codex/"+tc.path, strings.NewReader(tc.body))
			new(Manager).serveHTTP(w, r, func(_ context.Context, args ...string) ([]byte, error) {
				if !reflect.DeepEqual(args, strings.Fields(tc.args)) {
					t.Fatalf("args %q", args)
				}
				return []byte(tc.out), nil
			})
			var got, want map[string]any
			if err := json.Unmarshal([]byte(tc.extra), &want); err != nil {
				t.Fatal(err)
			}
			want["success"] = true
			if !strings.HasPrefix(tc.path, "doctor") {
				want["output"] = tc.out
			}
			if w.Code != 200 || json.Unmarshal(w.Body.Bytes(), &got) != nil || !reflect.DeepEqual(got, want) {
				t.Fatalf("got %d %s want %v", w.Code, w.Body, want)
			}
		})
	}
}

func TestRejectFeatureInjection(t *testing.T) {
	for _, action := range []string{"enable", "disable"} {
		for _, name := range []string{"", "-x", "--help", ".", "..", ".foo", "foo.", "foo..bar", "a b", "a;b", "a/b", "a\n", "$(id)"} {
			body, _ := json.Marshal(map[string]string{"name": name})
			r := httptest.NewRequest("POST", "/api/codex/features/"+action, strings.NewReader(string(body)))
			w := httptest.NewRecorder()
			new(Manager).serveHTTP(w, r, func(context.Context, ...string) ([]byte, error) {
				t.Fatalf("ran CLI for %q", name)
				return nil, nil
			})
			if w.Code != 400 {
				t.Errorf("%q status %d", name, w.Code)
			}
		}
	}
}
