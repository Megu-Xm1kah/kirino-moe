package agy

import "testing"

func TestSessionChoice(t *testing.T) {
	var s session
	s.applyOptionsLocked(sessionResult{
		Models: modelsResult{AvailableModels: []modelInfo{{ModelID: "neon-low"}, {ModelID: "neon-medium"}}},
		ConfigOptions: []configOption{
			{ID: "thought_level", CurrentValue: "low", Options: []configOptionValue{{Value: "low"}, {Value: "medium"}}},
			{ID: "model", CurrentValue: "neon", Options: []configOptionValue{{Value: "neon"}}},
		},
	})
	if got := s.snapshotLocked(); got.Model != "neon-low" || got.Effort != "low" {
		t.Fatal(got)
	}
	model, level, err := s.choices.request("neon-medium", "")
	if err != nil || model != "neon" || level != "medium" {
		t.Fatal(model, level, err)
	}
	if _, _, err := s.choices.request("neon-medium", "low"); err == nil {
		t.Fatal("conflicting request accepted")
	}
	s.recordChoice([]byte(`{"configOptions":[{"id":"thought_level","currentValue":"medium"}]}`), "", "low")
	if got := s.snapshotLocked(); got.Model != "neon-medium" || got.Effort != "medium" {
		t.Fatal(got)
	}
	s.applyConfigLocked([]configOption{{ID: "model", CurrentValue: "other"}})
	if got := s.snapshotLocked(); got.Model != "other" || got.Effort != "" {
		t.Fatal(got)
	}
	if model, level, _ := s.choices.request("other-medium", ""); model != "other-medium" || level != "" {
		t.Fatal("invented a level for an unknown model")
	}
}
