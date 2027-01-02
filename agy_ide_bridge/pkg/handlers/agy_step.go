package handlers

import (
	"bufio"
	"bytes"
	"encoding/binary"
	"errors"
	"fmt"
	"io"
	"net/http"
	"strconv"
	"strings"
	"time"

	"gemini-server/pkg/security"
)

// One Antigravity step at full detail, for the app (GET /api/agy/step?cascade=<id>&index=<n>).
//
// The app's live stream uses the hub's PROD_UI verbosity, which leaves out an edit's diff, a read file's text and a
// picture's data. A card the user opens asks for its one step. The hub can only send the steps from an offset to the
// end of the chat (GetCascadeTrajectoryStepsRequest has no limit), which for an early step of a long chat is most of
// it. The bridge runs next to the hub: it reads that reply here, over localhost, and sends the phone only what it
// asked for, so the phone downloads one step instead of the rest of the chat.
//
// The answer is a GetCascadeTrajectoryStepsResponse (protobuf) with at most two steps: the reply's first step (the
// hub starts the list at the offset) and the step at the index (a hub that ignored the offset sends every step). The
// app keeps the one that is the step it has.

const (
	agyStepsMethod = "/exa.language_server_pb.LanguageServerService/GetCascadeTrajectorySteps"
	// one step larger than this (a huge file read) is not sent: the app falls back to reading it from the hub itself
	maxAgyStepBytes = 32 << 20
)

var errAgyStepTooBig = errors.New("step too large")

// AgyStepHandler answers GET /api/agy/step (see above).
func (h *Handler) AgyStepHandler(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodGet {
		writeJSON(w, http.StatusMethodNotAllowed, map[string]interface{}{"success": false, "error": "GET only"})
		return
	}
	cascade := strings.TrimSpace(r.URL.Query().Get("cascade"))
	index, err := strconv.Atoi(r.URL.Query().Get("index"))
	if cascade == "" || len(cascade) > 200 || err != nil || index < 0 {
		writeJSON(w, http.StatusBadRequest, map[string]interface{}{"success": false, "error": "cascade and index needed"})
		return
	}
	if h.HubManager == nil || h.HubManager.HubPort == "" {
		writeJSON(w, http.StatusServiceUnavailable, map[string]interface{}{"success": false, "error": "no hub"})
		return
	}

	// the hub's CSRF value under the header the app uses (as the debug probe does)
	csrf := h.HubManager.CurrentCsrf()
	if csrf == "" {
		csrf = h.HubManager.FetchCsrfToken()
	}
	if csrf == "" {
		csrf = "true"
	}
	header := security.DefaultHeader
	if strings.TrimSpace(h.SecToken) != "" && !h.HubManager.NoPatch {
		header = security.BuildFramedHeader(h.SecToken)
	}

	req, err := http.NewRequestWithContext(r.Context(), http.MethodPost,
		"http://127.0.0.1:"+h.HubManager.HubPort+agyStepsMethod, bytes.NewReader(agyStepsRequest(cascade, index)))
	if err != nil {
		writeJSON(w, http.StatusInternalServerError, map[string]interface{}{"success": false, "error": err.Error()})
		return
	}
	req.Header.Set("Content-Type", "application/proto")
	req.Header.Set("Connect-Protocol-Version", "1")
	req.Header.Set(header, csrf)
	resp, err := (&http.Client{Timeout: 90 * time.Second}).Do(req)
	if err != nil {
		writeJSON(w, http.StatusBadGateway, map[string]interface{}{"success": false, "error": err.Error()})
		return
	}
	defer resp.Body.Close()
	if resp.StatusCode != http.StatusOK || !strings.HasPrefix(resp.Header.Get("Content-Type"), "application/proto") {
		writeJSON(w, http.StatusBadGateway, map[string]interface{}{"success": false, "error": fmt.Sprintf("hub answered %d %s", resp.StatusCode, resp.Header.Get("Content-Type"))})
		return
	}
	out, err := pickAgySteps(bufio.NewReaderSize(resp.Body, 64<<10), index)
	if err != nil {
		writeJSON(w, http.StatusBadGateway, map[string]interface{}{"success": false, "error": err.Error()})
		return
	}
	w.Header().Set("Content-Type", "application/x-protobuf")
	w.Header().Set("Cache-Control", "no-store")
	w.WriteHeader(http.StatusOK)
	_, _ = w.Write(out)
}

// agyStepsRequest is a GetCascadeTrajectoryStepsRequest in protobuf: cascade_id (1) and step_offset (2). The
// verbosity is left unset: the hub's default is the full step.
func agyStepsRequest(cascade string, offset int) []byte {
	b := make([]byte, 0, len(cascade)+16)
	b = binary.AppendUvarint(b, 1<<3|2)
	b = binary.AppendUvarint(b, uint64(len(cascade)))
	b = append(b, cascade...)
	if offset > 0 {
		b = binary.AppendUvarint(b, 2<<3|0)
		b = binary.AppendUvarint(b, uint64(offset))
	}
	return b
}

// pickAgySteps reads a GetCascadeTrajectoryStepsResponse (field 1: repeated Step) and returns one holding only its
// first step and, for index > 0, its step at index. The others are skipped as they are read, never held; reading
// stops once both are there.
func pickAgySteps(r *bufio.Reader, index int) ([]byte, error) {
	var out []byte
	n := 0
	for {
		if n > 0 && n > index {
			return out, nil
		}
		key, err := binary.ReadUvarint(r)
		if err == io.EOF {
			return out, nil
		}
		if err != nil {
			return nil, err
		}
		var size uint64
		switch key & 7 {
		case 0:
			if _, err := binary.ReadUvarint(r); err != nil {
				return nil, err
			}
			continue
		case 1:
			size = 8
		case 5:
			size = 4
		case 2:
			if size, err = binary.ReadUvarint(r); err != nil {
				return nil, err
			}
		default:
			return nil, fmt.Errorf("unexpected wire type %d", key&7)
		}
		if key>>3 != 1 || key&7 != 2 {
			if _, err := io.CopyN(io.Discard, r, int64(size)); err != nil {
				return nil, err
			}
			continue
		}
		if n == 0 || n == index {
			if size > maxAgyStepBytes {
				return nil, errAgyStepTooBig
			}
			step := make([]byte, size)
			if _, err := io.ReadFull(r, step); err != nil {
				return nil, err
			}
			out = binary.AppendUvarint(out, key)
			out = binary.AppendUvarint(out, size)
			out = append(out, step...)
		} else if _, err := io.CopyN(io.Discard, r, int64(size)); err != nil {
			return nil, err
		}
		n++
	}
}
