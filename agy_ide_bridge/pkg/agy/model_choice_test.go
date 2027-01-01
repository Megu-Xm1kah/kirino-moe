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
	s.recordChoice(s.gen, []byte(`{"configOptions":[{"id":"thought_level","currentValue":"medium"}]}`), "", "low")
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

func TestChoiceGeneration(t *testing.T) {
	s := &session{gen: 3, contextUsed: 16, contextLimit: 100}
	s.choices.config = []configOptionValue{{Value: "neon"}}
	s.choices.levels = []configOptionValue{{Value: "medium"}}
	if model, level, err := s.choices.request("neon-medium", ""); err != nil || model != "neon" || level != "medium" {
		t.Fatal(model, level, err)
	}
	s.recordChoice(3, nil, "neon", "medium")
	s.processGone(2)
	if s.info.Model != "neon" || s.info.Effort != "medium" {
		t.Fatal("old exit cleared current session")
	}
	s.processGone(3)
	if s.recordChoice(3, nil, "neon", "low") || s.info.Model != "" || s.info.Effort != "" || s.contextLimit != 0 {
		t.Fatal("dead process retained session identity")
	}
}
