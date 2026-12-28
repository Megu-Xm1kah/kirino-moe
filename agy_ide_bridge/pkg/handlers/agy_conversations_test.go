package handlers

import (
	"context"
	"net/http/httptest"
	"strings"
	"testing"
)

func TestConversationRoutes(t *testing.T) {
	for _, tc := range []struct{ route, body, want string }{
		{"", "", "list --limit 0"},
		{"/clean", `{"ids":[],"olderThan":"2w","dryRun":true}`, "clean --yes --dry-run --older-than 2w"},
		{"/compact", `{"ids":["a-b_1"],"undo":true}`, "compact --yes --undo a-b_1"},
		{"/compact", `{"ids":[],"deleteBackups":true,"dryRun":true}`, "compact --yes --dry-run --delete-backups"},
		{"/clean", `{"ids":["--help"]}`, ""},
		{"/clean", `{"ids":[],"olderThan":"--yes"}`, ""},
		{"/clean", `{"ids":["abc"],"olderThan":"2w"}`, ""},
		{"/clean", `{"ids":[]}`, ""},
		{"/compact", `{"ids":["a/b"]}`, ""},
	} {
		method := "POST"
		if tc.route == "" {
			method = "GET"
		}
		w := httptest.NewRecorder()
		called := false
		serveConversations(w, httptest.NewRequest(method, "/api/agy/conversations"+tc.route, strings.NewReader(tc.body)), func(_ context.Context, args ...string) (string, error) {
			called = true
			if strings.Join(args, " ") != "conversations "+tc.want {
				t.Fatal(args)
			}
			return "Saved conversations: 1 (total 1.5 MB)\nabc  1.5 MB  2026-12-15 01:32  idle  My title", nil
		})
		if called != (tc.want != "") || strings.Contains(w.Body.String(), `"success":true`) != called || method == "GET" && !strings.Contains(w.Body.String(), `"totalBytes":1572864`) {
			t.Fatal(tc, w.Body.String())
		}
	}
}
