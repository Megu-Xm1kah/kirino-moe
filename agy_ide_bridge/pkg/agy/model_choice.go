package agy

import (
	"encoding/json"
	"fmt"
	"strings"

	"gemini-server/pkg/cloudmcp"
)

// Keep capabilities local to the session that advertised them. A manager-wide
// catalog can come from a different process or account.
type modelChoices struct {
	models []modelInfo
	config []configOptionValue
	levels []configOptionValue
}

func hasChoice(options []configOptionValue, id string) bool {
	for _, option := range options {
		if option.Value == id {
			return true
		}
	}
	return false
}

func (c modelChoices) listed(id string) bool {
	for _, model := range c.models {
		if model.ModelID == id {
			return true
		}
	}
	return hasChoice(c.config, id)
}

func (c modelChoices) split(id string) (string, string) {
	if i := strings.LastIndexByte(id, '-'); i > 0 && c.listed(id) {
		base, level := id[:i], id[i+1:]
		if base != "" && hasChoice(c.levels, level) {
			return base, level
		}
	}
	return id, ""
}

func (c modelChoices) request(model, effort string) (string, string, error) {
	base, level := c.split(model)
	if level != "" {
		if effort != "" && effort != level {
			return "", "", fmt.Errorf("agy: model %q conflicts with effort %q", model, effort)
		}
		effort = level
		if hasChoice(c.config, base) && !hasChoice(c.config, model) {
			model = base
		}
	}
	return model, effort, nil
}

func (s *session) snapshotLocked() cloudmcp.Session {
	info := s.info
	if info.Model != "" && info.Effort != "" {
		base, _ := s.choices.split(info.Model)
		info.Model = base
		if variant := base + "-" + info.Effort; s.choices.listed(variant) {
			info.Model = variant
		}
	}
	return info
}

// Empty setter results acknowledge the requested value. Returned ACP
// configuration takes precedence, including a normalized model ID.
func (s *session) recordChoice(raw json.RawMessage, model, effort string) {
	var result sessionResult
	_ = json.Unmarshal(raw, &result)
	s.mu.Lock()
	defer s.mu.Unlock()
	if model != "" {
		s.setModelLocked(model)
	}
	if effort != "" {
		s.info.Effort = effort
	}
	if result.Models.CurrentModelID != "" {
		s.setModelLocked(result.Models.CurrentModelID)
	}
	s.applyConfigLocked(result.ConfigOptions)
}
