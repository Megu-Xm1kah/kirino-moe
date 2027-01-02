//go:build unix

package security

import (
	"errors"
	"os"
	"syscall"
)

// mapFile maps the first size bytes of f, shared (writes reach the file); read-only unless writable. Unix (Linux,
// Android, macOS): the in-place patch the bridge has always used.
func mapFile(f *os.File, size int, writable bool) ([]byte, error) {
	prot := syscall.PROT_READ
	if writable {
		prot |= syscall.PROT_WRITE
	}
	return syscall.Mmap(int(f.Fd()), 0, size, prot, syscall.MAP_SHARED)
}

func unmapFile(data []byte) { _ = syscall.Munmap(data) }

// isTextBusy: Linux refuses to open a running program for writing (ETXTBSY).
func isTextBusy(err error) bool { return errors.Is(err, syscall.ETXTBSY) }
