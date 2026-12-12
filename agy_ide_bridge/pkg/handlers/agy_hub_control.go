package handlers

import (
	"net/http"
	"strings"
)

// AgyHubControlHandler: POST /api/agy/hub/{start|stop|restart}
// Controls the AGY hub alone, so the bridge and the other harnesses keep running. A stop stays
// (also across bridge restarts) until a start.
func (h *Handler) AgyHubControlHandler(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodPost {
		writeJSON(w, http.StatusMethodNotAllowed, map[string]interface{}{"success": false, "error": "POST only"})
		return
	}
	if h.HubManager == nil {
		writeJSON(w, http.StatusServiceUnavailable, map[string]interface{}{"success": false, "error": "no hub"})
		return
	}
	action := strings.TrimPrefix(r.URL.Path, "/api/agy/hub/")
	switch action {
	case "start":
		h.HubManager.SetStoppedByUser(false)
		if err := h.HubManager.Start(); err != nil {
			writeJSON(w, http.StatusOK, map[string]interface{}{"success": false, "error": err.Error()})
			return
		}
	case "stop":
		// only the hub: the bridge, OpenCode, Codex, DeepSeek Harness and Claude stay up
		h.HubManager.SetStoppedByUser(true)
		h.HubManager.StopProcess()
	case "restart":
		h.HubManager.SetStoppedByUser(false)
		h.HubManager.StopProcess()
		if err := h.HubManager.Start(); err != nil {
			writeJSON(w, http.StatusOK, map[string]interface{}{"success": false, "error": err.Error()})
			return
		}
	default:
		writeJSON(w, http.StatusNotFound, map[string]interface{}{"success": false, "error": "unknown hub action"})
		return
	}
	writeJSON(w, http.StatusOK, map[string]interface{}{"success": true})
}
