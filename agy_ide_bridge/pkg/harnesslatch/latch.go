// Package harnesslatch is the "stopped by the user" marker of a harness.
package harnesslatch

import (
	"os"
	"path/filepath"
)

// Latch is a marker file. While it exists the harness stays stopped: no
// automatic start (warmup, first message, proxy call) brings it back, and only
// an explicit Start clears it. It lives on disk, so it survives app and bridge
// restarts.
type Latch struct{ Path string }

// Stopped reports whether the marker exists.
func (l Latch) Stopped() bool {
	if l.Path == "" {
		return false
	}
	_, err := os.Stat(l.Path)
	return err == nil
}

// Set writes or removes the marker.
func (l Latch) Set(stopped bool) {
	if l.Path == "" {
		return
	}
	if stopped {
		if err := os.MkdirAll(filepath.Dir(l.Path), 0o755); err == nil {
			_ = os.WriteFile(l.Path, []byte("stopped by the user\n"), 0o644)
		}
		return
	}
	_ = os.Remove(l.Path)
}
