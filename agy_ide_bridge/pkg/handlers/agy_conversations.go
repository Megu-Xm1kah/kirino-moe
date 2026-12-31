package handlers

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"gemini-server/pkg/agy"
	"io"
	"math"
	"net/http"
	"os/exec"
	"regexp"
	"strconv"
	"strings"
	"time"

	"gemini-server/pkg/procgroup"
)

var (
	conversationID    = regexp.MustCompile(`^[A-Za-z0-9_][A-Za-z0-9_-]*$`)
	conversationAge   = regexp.MustCompile(`^[1-9][0-9]*[hdw]$`)
	conversationTotal = regexp.MustCompile(`Saved conversations: ([0-9]+) \(total ([0-9.]+) ([KMGT]?B)\)`)
	conversationRow   = regexp.MustCompile(`^([A-Za-z0-9_-]+)\s+([0-9.]+)\s+([KMGT]?B)\s+(\d{4}-\d\d-\d\d \d\d:\d\d)\s+(\S+)\s*(.*)$`)
)

// The CLI prints rounded sizes, so byte counts are approximate.
func conversationBytes(amount, unit string) int64 {
	n, _ := strconv.ParseFloat(amount, 64)
	return int64(math.Round(n * math.Pow(1024, float64(strings.Index("BKMGT", unit[:1])))))
}

func conversationList(raw string) (map[string]any, error) {
	rows := []map[string]any{}
	total := conversationTotal.FindStringSubmatch(raw)
	if total == nil {
		if strings.TrimSpace(raw) == "No saved conversations." {
			return map[string]any{"success": true, "raw": raw, "totalBytes": 0, "conversations": rows}, nil
		}
		return nil, errors.New("unrecognized conversation list")
	}
	for _, line := range strings.Split(raw, "\n") {
		if m := conversationRow.FindStringSubmatch(strings.TrimSpace(line)); m != nil {
			rows = append(rows, map[string]any{"id": m[1], "sizeBytes": conversationBytes(m[2], m[3]), "modified": m[4], "status": m[5], "title": m[6]})
		}
	}
	if strconv.Itoa(len(rows)) != total[1] {
		return nil, fmt.Errorf("parsed %d of %s conversations", len(rows), total[1])
	}
	return map[string]any{"success": true, "raw": raw, "totalBytes": conversationBytes(total[2], total[3]), "conversations": rows}, nil
}

func (h *Handler) AgyConversationsHandler(w http.ResponseWriter, r *http.Request) {
	serveConversations(w, r, func(ctx context.Context, args ...string) (string, error) {
		bin, err := h.Agy.Binary()
		if err != nil {
			return "", err
		}
		cmd := agy.CommandContext(ctx, bin, args...)

		procgroup.HideConsole(cmd)
		out, err := cmd.Output()
		if exit, ok := err.(*exec.ExitError); ok {
			return "", fmt.Errorf("%w: %s", err, strings.TrimSpace(string(exit.Stderr)))
		}
		return string(out), err
	})
}

func serveConversations(w http.ResponseWriter, r *http.Request, run func(context.Context, ...string) (string, error)) {
	w.Header().Set("Content-Type", "application/json")
	enc := json.NewEncoder(w)
	fail := func(msg string) { enc.Encode(map[string]any{"success": false, "error": msg}) }
	action := strings.TrimPrefix(r.URL.Path, "/api/agy/conversations")
	args := []string{"conversations"}
	switch {
	case (action == "" || action == "/") && r.Method == "GET":
		args = append(args, "list", "--limit", "0")
	case (action == "/compact" || action == "/clean") && r.Method == "POST":
		var b struct {
			IDs           []string `json:"ids"`
			DryRun        bool     `json:"dryRun"`
			Undo          bool     `json:"undo"`
			DeleteBackups bool     `json:"deleteBackups"`
			OlderThan     string   `json:"olderThan"`
		}
		dec := json.NewDecoder(http.MaxBytesReader(w, r.Body, 1<<20))
		dec.DisallowUnknownFields()
		if dec.Decode(&b) != nil || dec.Decode(new(any)) != io.EOF || b.IDs == nil {
			fail("expected an object with an ids array")
			return
		}
		for _, id := range b.IDs {
			if !conversationID.MatchString(id) {
				fail("invalid conversation id")
				return
			}
		}
		args = append(args, action[1:], "--yes")
		if b.DryRun {
			args = append(args, "--dry-run")
		}
		if action == "/clean" {
			hasIDs, hasAge := len(b.IDs) > 0, b.OlderThan != ""
			if b.Undo || b.DeleteBackups || hasIDs == hasAge {
				fail("clean requires either ids or olderThan, never both")
				return
			}
			if b.OlderThan != "" {
				if !conversationAge.MatchString(b.OlderThan) {
					fail("invalid olderThan")
					return
				}
				args = append(args, "--older-than", b.OlderThan)
			}
		} else {
			if b.OlderThan != "" || b.Undo && (b.DeleteBackups || len(b.IDs) == 0) {
				fail("invalid compact options")
				return
			}
			if b.Undo {
				args = append(args, "--undo")
			}
			if b.DeleteBackups {
				args = append(args, "--delete-backups")
			}
		}
		args = append(args, b.IDs...)
	default:
		fail("unsupported conversation request")
		return
	}
	ctx, cancel := context.WithTimeout(r.Context(), 5*time.Minute)
	defer cancel()
	out, err := run(ctx, args...)
	if err != nil {
		fail(err.Error())
		return
	}
	if args[1] == "list" {
		result, err := conversationList(out)
		if err != nil {
			fail(err.Error())
			return
		}
		enc.Encode(result)
		return
	}
	enc.Encode(map[string]any{"success": true, "output": out})
}
