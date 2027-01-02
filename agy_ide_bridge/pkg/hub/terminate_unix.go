//go:build unix

package hub

import (
	"fmt"
	"os/exec"
	"syscall"
)

// askHubTreeToStop sends SIGTERM to the hub's process group (the process alone when it has none) and returns the group
// id, 0 when unknown. Unix (Linux, Android, macOS): this is the code terminateHubProcess always ran there.
func askHubTreeToStop(cmd *exec.Cmd, pid int) int {
	pgid, err := syscall.Getpgid(pid)
	if err == nil {
		_ = syscall.Kill(-pgid, syscall.SIGTERM)
		return pgid
	}
	_ = cmd.Process.Signal(syscall.SIGTERM)
	return 0
}

// killHubTree ends what is left of the hub after it ignored SIGTERM: its group, itself, its children and an agy hub
// behind the Android x86_64 launcher (agy_linux_build.go: agy.va39).
func killHubTree(cmd *exec.Cmd, pid, pgid int) {
	if pgid > 0 {
		_ = syscall.Kill(-pgid, syscall.SIGKILL)
	}
	_ = cmd.Process.Kill()
	_ = exec.Command("pkill", "-9", "-P", fmt.Sprintf("%d", pid)).Run()
	if !OnlyOwnHub && pgid > 0 {
		// only inside the hub's own process group: another window's (or another bridge's) agy hub must never be hit
		_ = exec.Command("pkill", "-9", "-g", fmt.Sprintf("%d", pgid), "-f", `agy(\.va39)? --hub`).Run()
	}
}
