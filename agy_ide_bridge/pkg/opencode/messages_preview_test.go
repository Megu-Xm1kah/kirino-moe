package opencode

import (
	"encoding/json"
	"io"
	"net/http"
	"strings"
	"testing"
)

func TestPreviewMessages(t *testing.T) {
	big := strings.Repeat("file line\n", 3000)
	body, _ := json.Marshal(map[string]interface{}{"cursor": map[string]interface{}{"next": "n1"}, "data": []interface{}{
		map[string]interface{}{"id": "m1", "type": "assistant", "content": []interface{}{
			map[string]interface{}{"type": "text", "text": big},
			map[string]interface{}{"type": "tool", "id": "call1", "name": "read", "state": map[string]interface{}{
				"status": "completed", "input": map[string]interface{}{"filePath": "/x/y.go"},
				"content": []interface{}{map[string]interface{}{"type": "text", "text": big}}}},
		}}}})
	out := previewMessages(body)
	var got struct {
		Cursor struct {
			Next string `json:"next"`
		} `json:"cursor"`
		Data []struct {
			Content []map[string]interface{} `json:"content"`
		} `json:"data"`
	}
	if err := json.Unmarshal(out, &got); err != nil {
		t.Fatal(err)
	}
	if got.Data[0].Content[0]["text"] != big {
		t.Fatal("reply text must never be cut")
	}
	tool := got.Data[0].Content[1]
	state := tool["state"].(map[string]interface{})
	text := state["content"].([]interface{})[0].(map[string]interface{})["text"].(string)
	if !strings.Contains(text, " more ⋯") || tool["antigem_full_size"] == nil || state["input"].(map[string]interface{})["filePath"] != "/x/y.go" || state["status"] != "completed" {
		t.Fatal("tool part not cut as expected")
	}
	if got.Cursor.Next != "n1" {
		t.Fatal("cursor lost")
	}
	if !messageListPath.MatchString("/session/ses_1/message") || messageListPath.MatchString("/session/ses_1/message/msg_1") {
		t.Fatal("path match")
	}
}

func TestPreviewResponsePassesHugeBodyThrough(t *testing.T) {
	body := strings.Repeat("x", maxPreviewBody+10)
	for _, contentLength := range []int64{int64(len(body)), -1} {
		resp := &http.Response{
			StatusCode:    http.StatusOK,
			Header:        http.Header{},
			Body:          io.NopCloser(strings.NewReader(body)),
			ContentLength: contentLength,
		}
		if err := previewResponse(resp); err != nil {
			t.Fatal(err)
		}
		got, err := io.ReadAll(resp.Body)
		if err != nil {
			t.Fatal(err)
		}
		if string(got) != body {
			t.Fatalf("contentLength %d: body changed (%d bytes instead of %d)", contentLength, len(got), len(body))
		}
	}
}
