package opencode

import (
	"bytes"
	"io"
	"net/http"
	"regexp"
	"strconv"

	"gemini-server/pkg/preview"
)

// Previews of big tool outputs in a session's message list (GET /session/{id}/message?antigem_preview=1, the app's
// chat screen): long strings of tool parts (a command's output, a read file, an edit's texts) are cut (package
// preview) and the part gets "antigem_full_size". An opened card reads its message whole
// (GET /session/{id}/message/{messageID}, OpenCode's own). Text and reasoning parts are never cut; neither is what a
// closed card shows (the command, the paths, the status).

var messageListPath = regexp.MustCompile(`^/session/[^/]+/message$`)

var toolPartSkip = map[string]bool{"id": true, "type": true, "status": true, "name": true, "command": true,
	"filePath": true, "path": true, "pattern": true, "url": true, "description": true, "title": true}

// previewMessages is a message list answer with its long tool part strings cut (body itself when nothing is cut).
func previewMessages(body []byte) []byte {
	if len(body) < preview.Min {
		return body
	}
	var page map[string]interface{}
	if preview.Decode(body, &page) != nil || page == nil {
		return body
	}
	msgs, _ := page["data"].([]interface{})
	changed := false
	for _, m := range msgs {
		msg, _ := m.(map[string]interface{})
		content, _ := msg["content"].([]interface{})
		for _, c := range content {
			part, _ := c.(map[string]interface{})
			if part == nil || part["type"] != "tool" {
				continue
			}
			var cut int64
			if _, ch := preview.Cut(part, &cut, toolPartSkip); ch {
				part[preview.FullSizeKey] = cut
				changed = true
			}
		}
	}
	if !changed {
		return body
	}
	out, err := preview.Encode(page)
	if err != nil {
		return body
	}
	return out
}

// maxPreviewBody is the most a message list may weigh before the preview gives up: it is passed
// through untouched instead of being read, decoded and re-encoded in memory.
const maxPreviewBody = 16 << 20

// readCloser pairs a reconstructed reader with the original body's Close.
type readCloser struct {
	io.Reader
	io.Closer
}

// previewResponse cuts a message list answer passing through the proxy (only a plain, successful JSON answer).
func previewResponse(resp *http.Response) error {
	if resp.StatusCode != http.StatusOK || resp.Header.Get("Content-Encoding") != "" {
		return nil
	}
	if resp.ContentLength > maxPreviewBody {
		return nil
	}
	raw, err := io.ReadAll(io.LimitReader(resp.Body, maxPreviewBody+1))
	if err != nil {
		resp.Body.Close()
		return err
	}
	if len(raw) > maxPreviewBody {
		// too big to preview: what was read plus the rest of the stream goes out untouched
		resp.Body = readCloser{io.MultiReader(bytes.NewReader(raw), resp.Body), resp.Body}
		return nil
	}
	resp.Body.Close()
	out := previewMessages(raw)
	resp.Body = io.NopCloser(bytes.NewReader(out))
	resp.ContentLength = int64(len(out))
	resp.Header.Set("Content-Length", strconv.Itoa(len(out)))
	return nil
}
