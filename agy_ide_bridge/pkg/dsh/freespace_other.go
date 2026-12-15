//go:build !unix

package dsh

// freeBytes: not measured on this OS (Windows); 0 means unknown, so the install does not refuse for lack of space.
func freeBytes(path string) uint64 { return 0 }
