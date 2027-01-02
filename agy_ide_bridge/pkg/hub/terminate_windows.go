//go:build windows

package hub

import (
	"os/exec"

	"gemini-server/pkg/procgroup"
)

// askHubTreeToStop: Windows has no SIGTERM for a console program started without a console, so the tree is ended at
// once with taskkill /T (procgroup.Terminate); the group id is the hub's pid.
func askHubTreeToStop(cmd *exec.Cmd, pid int) int {
	procgroup.Terminate(pid, false)
	return pid
}

// killHubTree makes sure the hub and its children are gone.
func killHubTree(cmd *exec.Cmd, pid, pgid int) {
	procgroup.Terminate(pid, true)
	_ = cmd.Process.Kill()
}
