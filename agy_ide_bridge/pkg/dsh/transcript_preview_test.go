package dsh

import (
	"encoding/json"
	"strings"
	"testing"
)

func TestPreviewResultEvent(t *testing.T) {
	var lines []interface{}
	for i := 1; i <= 1000; i++ {
		lines = append(lines, map[string]interface{}{"number": i, "text": "some code here"})
	}
	big := strings.Repeat("some code here\n", 1000)
	raw, _ := json.Marshal(map[string]interface{}{"type": "tool/result", "seq": 7, "data": map[string]interface{}{
		"callId":  "c1",
		"message": map[string]interface{}{"toolCallId": "c1", "content": []interface{}{map[string]interface{}{"type": "text", "text": big}}},
		"meta":    map[string]interface{}{"path": "/a/b.go", "lines": lines},
	}})
	out := previewResultEvent(raw)
	var got struct {
		Seq  int `json:"seq"`
		Data struct {
			Message struct {
				Content []struct {
					Text string `json:"text"`
				} `json:"content"`
			} `json:"message"`
			Meta struct {
				Path  string                   `json:"path"`
				Lines []map[string]interface{} `json:"lines"`
			} `json:"meta"`
		} `json:"data"`
		FullSize int64 `json:"antigem_full_size"`
	}
	if err := json.Unmarshal(out, &got); err != nil {
		t.Fatal(err)
	}
	if got.Seq != 7 || got.Data.Meta.Path != "/a/b.go" || got.FullSize == 0 {
		t.Fatalf("seq %d path %q size %d", got.Seq, got.Data.Meta.Path, got.FullSize)
	}
	if len(got.Data.Meta.Lines) != 171 || got.Data.Meta.Lines[0]["number"] != float64(1) || !strings.Contains(got.Data.Meta.Lines[150]["text"].(string), "830 more lines") {
		t.Fatalf("lines: %d", len(got.Data.Meta.Lines))
	}
	if !strings.Contains(got.Data.Message.Content[0].Text, " more ⋯") {
		t.Fatal("content not cut")
	}
	// other events and small results are left as they are
	msg := json.RawMessage(`{"type":"assistant/message","seq":1,"data":{"text":"` + strings.Repeat("x", 9000) + `"}}`)
	if string(previewResultEvent(msg)) != string(msg) {
		t.Fatal("a reply changed")
	}
}
