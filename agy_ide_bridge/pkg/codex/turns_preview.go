package codex

import (
	"encoding/json"

	"gemini-server/pkg/preview"
)

// Previews of big tool outputs in a thread/turns/list answer (POST /rpc?preview=1, the app's chat screen): long
// strings of tool items (a command's output, a file change's diffs, an MCP result) are cut (package preview) and the
// item gets "antigem_full_size". An opened card reads the turn's items whole (thread/items/list). Replies, reasoning
// and prompts are never cut; neither is what a closed card shows (the command, the paths).

var previewItemTypes = map[string]bool{"commandExecution": true, "fileChange": true, "mcpToolCall": true, "dynamicToolCall": true, "functionCallOutput": true}

var previewSkip = map[string]bool{"id": true, "type": true, "status": true, "command": true, "commandActions": true, "name": true,
	"path": true, "cwd": true, "server": true, "tool": true}

func previewTurns(res json.RawMessage) json.RawMessage {
	if len(res) < preview.Min {
		return res
	}
	var page map[string]interface{}
	if preview.Decode(res, &page) != nil || page == nil {
		return res
	}
	turns, _ := page["data"].([]interface{})
	changed := false
	for _, t := range turns {
		turn, _ := t.(map[string]interface{})
		items, _ := turn["items"].([]interface{})
		for _, it := range items {
			item, _ := it.(map[string]interface{})
			if item == nil || !previewItemTypes[asString(item["type"])] {
				continue
			}
			var cut int64
			if _, c := preview.Cut(item, &cut, previewSkip); c {
				item[preview.FullSizeKey] = cut
				changed = true
			}
		}
	}
	if !changed {
		return res
	}
	out, err := preview.Encode(page)
	if err != nil {
		return res
	}
	return out
}

func asString(v interface{}) string {
	s, _ := v.(string)
	return s
}
