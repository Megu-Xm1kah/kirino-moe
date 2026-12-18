package plugins

import (
	"context"
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"strings"
	"testing"
)

// fx loads the user's skills from $FX_HOME/skills (~/.fx/skills by default).
func TestFxSkills(t *testing.T) {
	a, home := newTestSkills(t, nil)
	t.Setenv("FX_HOME", "")
	if dir, err := a.skillsDir("fx"); err != nil || dir != filepath.Join(home, ".fx", "skills") {
		t.Fatalf("skillsDir(fx) = %q, %v; want %q", dir, err, filepath.Join(home, ".fx", "skills"))
	}

	profile := filepath.Join(t.TempDir(), "profile")
	t.Setenv("FX_HOME", profile)
	dir, err := a.skillsDir("fx")
	if err != nil || dir != filepath.Join(profile, "skills") {
		t.Fatalf("skillsDir(fx) with FX_HOME = %q, %v", dir, err)
	}
	skill := filepath.Join(dir, "hello")
	if err := os.MkdirAll(skill, 0o755); err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(filepath.Join(skill, skillFile), []byte(skillMD("Hello", "Says hi")), 0o644); err != nil {
		t.Fatal(err)
	}

	srv := httptest.NewServer(a)
	defer srv.Close()
	resp, err := http.Get(srv.URL + "/?agent=fx")
	if err != nil {
		t.Fatal(err)
	}
	defer resp.Body.Close()
	var body struct {
		Success bool   `json:"success"`
		Dir     string `json:"dir"`
		Skills  []struct {
			ID          string `json:"id"`
			Name        string `json:"name"`
			Description string `json:"description"`
			Enabled     bool   `json:"enabled"`
		} `json:"skills"`
	}
	if err := json.NewDecoder(resp.Body).Decode(&body); err != nil {
		t.Fatal(err)
	}
	if !body.Success || body.Dir != dir {
		t.Fatalf("list = %+v, want dir %q", body, dir)
	}
	if len(body.Skills) != 1 || body.Skills[0].ID != "hello" || body.Skills[0].Name != "Hello" ||
		body.Skills[0].Description != "Says hi" || !body.Skills[0].Enabled {
		t.Fatalf("skills = %+v", body.Skills)
	}

	// No fake switch: fx's settings schema has none, so the bridge says so instead of "Unknown agent".
	err = a.setEnabled(context.Background(), "fx", "hello", false)
	if err == nil || !strings.Contains(err.Error(), "no per-skill switch") {
		t.Fatalf("setEnabled(fx) = %v", err)
	}
}
