package opencode

import (
	"net/http"
	"os"
	"path/filepath"
	"testing"
)

func TestPrivacyStatusAndConfigBlocksLifecycle(t *testing.T) {
	home := t.TempDir()
	cfgDir := filepath.Join(home, ".config", "opencode")
	if err := os.MkdirAll(cfgDir, 0700); err != nil {
		t.Fatal(err)
	}
	sample := `{
  // comment with https://example.com
  "providers": {
    "demo": {
      "name": "Demo",
      "settings": { "baseURL": "https://api.example.com/v1", },
      "models": {
        "m1": { "name": "Model One" },
        "m2": { "name": "Model Two" },
      },
    },
  },
}`
	if err := os.WriteFile(filepath.Join(cfgDir, "opencode.jsonc"), []byte(sample), 0600); err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(filepath.Join(cfgDir, "privacy.json"), []byte(`{"demo":"basic"}`), 0600); err != nil {
		t.Fatal(err)
	}

	m := NewManager(home, home, "")

	// Privacy GET
	res := doJSON(t, m, http.MethodGet, "/api/opencode/privacy", "")
	if res["success"] != true || res["available"] != false {
		t.Fatalf("unexpected privacy status: %#v", res)
	}
	levels, _ := res["levels"].(map[string]interface{})
	if levels["demo"] != "basic" {
		t.Fatalf("expected demo=basic, got %#v", levels)
	}

	// Config blocks index
	res = doJSON(t, m, http.MethodGet, "/api/opencode/config-blocks", "")
	if res["success"] != true {
		t.Fatalf("config-blocks index failed: %#v", res)
	}
	pIDs, _ := res["provider_ids"].([]interface{})
	mKeys, _ := res["model_keys"].([]interface{})
	if len(pIDs) != 1 || pIDs[0] != "demo" || len(mKeys) != 2 {
		t.Fatalf("unexpected index: %#v", res)
	}

	// Read single model block
	res = doJSON(t, m, http.MethodGet, "/api/opencode/config-blocks?provider_id=demo&model_id=m1", "")
	if res["success"] != true || res["json"] == "" {
		t.Fatalf("read model block failed: %#v", res)
	}

	// Edit model block
	res = doJSON(t, m, http.MethodPut, "/api/opencode/config-blocks", `{"provider_id":"demo","model_id":"m1","json":"{\"name\":\"Model One Edited\"}"}`)
	if res["success"] != true {
		t.Fatalf("save model block failed: %#v", res)
	}
	if b, _ := res["backup"].(string); b == "" {
		t.Fatalf("expected backup name on edit")
	}

	// Delete model block
	res = doJSON(t, m, http.MethodDelete, "/api/opencode/config-blocks", `{"provider_id":"demo","model_id":"m2"}`)
	if res["success"] != true {
		t.Fatalf("delete model block failed: %#v", res)
	}
	delBackup, _ := res["backup"].(string)
	if delBackup == "" {
		t.Fatalf("expected backup name on delete")
	}

	// Verify m2 is gone
	res = doJSON(t, m, http.MethodGet, "/api/opencode/config-blocks", "")
	if mKeys, _ := res["model_keys"].([]interface{}); len(mKeys) != 1 {
		t.Fatalf("expected 1 model after delete, got %#v", mKeys)
	}

	// Restore backup brings m2 back
	res = doJSON(t, m, http.MethodPost, "/api/opencode/config-blocks/restore", `{"backup":"`+delBackup+`"}`)
	if res["success"] != true {
		t.Fatalf("restore failed: %#v", res)
	}
	res = doJSON(t, m, http.MethodGet, "/api/opencode/config-blocks", "")
	if mKeys, _ := res["model_keys"].([]interface{}); len(mKeys) != 2 {
		t.Fatalf("expected 2 models after restore, got %#v", mKeys)
	}

	// Reject path traversal in restore
	res = doJSON(t, m, http.MethodPost, "/api/opencode/config-blocks/restore", `{"backup":"../opencode.jsonc"}`)
	if res["success"] != false {
		t.Fatalf("expected traversal rejection, got %#v", res)
	}
}
