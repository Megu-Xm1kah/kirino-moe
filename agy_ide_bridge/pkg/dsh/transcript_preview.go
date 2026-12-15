package dsh

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"

	"gemini-server/pkg/preview"
)

// Previews of big tool results in a transcript page (GET /transcript?…&preview=1, the app's chat screen): a
// tool/result event's long texts (its content, an edit's old and new text) are cut, and its long lists (a read's
// lines, a search's matches, a glob's paths) keep their first and last entries (package preview); the event gets
// "antigem_full_size". An opened card reads the event whole (GET /event?session=&seq=). What a closed card shows (the
// path, the url, the operation, the status code) is never cut.

var resultSkip = map[string]bool{"type": true, "toolCallId": true, "callId": true, "path": true, "url": true,
	"operation": true, "statusCode": true, "attachment": true, "data": true, "mimeType": true}

// previewResultEvent is a tool/result event with its big parts cut (raw itself when nothing is cut).
func previewResultEvent(raw json.RawMessage) json.RawMessage {
	if len(raw) < preview.Min {
		return raw
	}
	var ev map[string]interface{}
	if preview.Decode(raw, &ev) != nil || ev == nil || ev["type"] != "tool/result" {
		return raw
	}
	d, _ := ev["data"].(map[string]interface{})
	if d == nil {
		return raw
	}
	var cut int64
	changed := false
	if meta, ok := d["meta"].(map[string]interface{}); ok {
		if lines, ok := meta["lines"].([]interface{}); ok {
			if nl, c := preview.CutArray(lines, func(n int) interface{} {
				return map[string]interface{}{"text": fmt.Sprintf("⋯ %d more lines ⋯", n)}
			}); c {
				meta["lines"] = nl
				cut += int64(len(lines))
				changed = true
			}
		}
		if paths, ok := meta["paths"].([]interface{}); ok {
			if np, c := preview.CutArray(paths, func(n int) interface{} { return fmt.Sprintf("⋯ %d more ⋯", n) }); c {
				meta["paths"] = np
				cut += int64(len(paths))
				changed = true
			}
		}
		if files, ok := meta["files"].([]interface{}); ok {
			for _, f := range files {
				fo, _ := f.(map[string]interface{})
				if m, ok := fo["matches"].([]interface{}); ok {
					if nm, c := preview.CutArray(m, func(n int) interface{} {
						return map[string]interface{}{"line": fmt.Sprintf("⋯ %d more matches ⋯", n)}
					}); c {
						fo["matches"] = nm
						cut += int64(len(m))
						changed = true
					}
				}
			}
		}
	}
	if _, c := preview.Cut(d, &cut, resultSkip); c {
		changed = true
	}
	if !changed {
		return raw
	}
	ev[preview.FullSizeKey] = cut
	out, err := preview.Encode(ev)
	if err != nil {
		return raw
	}
	return out
}

// previewTranscript cuts the tool results of a page (see previewResultEvent).
func previewTranscript(t *Transcript) {
	for i, ev := range t.Events {
		t.Events[i] = previewResultEvent(ev)
	}
}

// ReadEvent is the event with log seq [seq] of chat id, whole (nil: none).
func (m *Manager) ReadEvent(ctx context.Context, id string, seq int64) (json.RawMessage, error) {
	dir := m.sessionDir(id)
	if dir == "" {
		return nil, errors.New("this chat does not exist in dsh")
	}
	log := logFile(dir)
	if log == "" {
		return nil, errors.New("this chat has no log")
	}
	var found json.RawMessage
	err := readLog(log, func(line []byte) bool {
		if ctx.Err() != nil {
			return false
		}
		var head struct {
			Seq *int64 `json:"seq"`
		}
		if json.Unmarshal(line, &head) == nil && head.Seq != nil && *head.Seq == seq {
			found = append(json.RawMessage(nil), line...)
			return false
		}
		return true
	})
	return found, err
}
