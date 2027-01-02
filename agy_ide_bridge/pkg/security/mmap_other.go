//go:build !unix

package security

import (
	"errors"
	"os"
)

// mapFile: no mmap here (Windows); the callers fall back to reading the file, patching it in memory and writing it
// back. (The VS Code extension runs the bridge with --no-agy-patch, so agy is not patched on a desktop anyway.)
func mapFile(f *os.File, size int, writable bool) ([]byte, error) {
	return nil, errors.New("memory mapping is not used on this OS")
}

func unmapFile(data []byte) {}

func isTextBusy(err error) bool { return false }
