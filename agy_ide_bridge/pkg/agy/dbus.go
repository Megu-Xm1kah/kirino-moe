package agy

import (
	"bufio"
	"os"
	"os/exec"
	"path/filepath"
	"strings"
	"sync"
	"time"

	"gemini-server/pkg/procgroup"
)

const (
	dbusStartTimeout    = 2 * time.Second
	dbusShutdownTimeout = 500 * time.Millisecond
)

var (
	busMu   sync.Mutex
	busCmd  *exec.Cmd
	busAddr string
	busDone chan struct{}
)

func findDBusDaemon() string {
	if p, err := exec.LookPath("dbus-daemon"); err == nil {
		return p
	}
	if prefix := os.Getenv("PREFIX"); prefix != "" {
		candidate := filepath.Join(prefix, "bin", "dbus-daemon")
		if info, err := os.Stat(candidate); err == nil && !info.IsDir() {
			return candidate
		}
	}
	return ""
}

// EnsureSessionBus ensures at most one shared session dbus-daemon is running
// when DBUS_SESSION_BUS_ADDRESS is unset. It returns the bus address, or ""
// if dbus-daemon is unavailable or fails to start.
func EnsureSessionBus() string {
	if addr := strings.TrimSpace(os.Getenv("DBUS_SESSION_BUS_ADDRESS")); addr != "" {
		return addr
	}

	busMu.Lock()
	defer busMu.Unlock()

	if busCmd != nil && busDone != nil {
		select {
		case <-busDone:
			busCmd = nil
			busAddr = ""
			busDone = nil
		default:
			if busAddr != "" {
				return busAddr
			}
		}
	}

	if addr := strings.TrimSpace(os.Getenv("DBUS_SESSION_BUS_ADDRESS")); addr != "" {
		return addr
	}

	bin := findDBusDaemon()
	if bin == "" {
		return ""
	}

	cmd := exec.Command(bin, "--session", "--nofork", "--nopidfile", "--print-address=1")
	procgroup.Setup(cmd)

	stdout, err := cmd.StdoutPipe()
	if err != nil {
		return ""
	}

	if err := cmd.Start(); err != nil {
		return ""
	}

	type readResult struct {
		addr string
		err  error
	}
	ch := make(chan readResult, 1)
	go func() {
		scanner := bufio.NewScanner(stdout)
		if scanner.Scan() {
			ch <- readResult{addr: strings.TrimSpace(scanner.Text())}
			return
		}
		ch <- readResult{err: scanner.Err()}
	}()

	var addr string
	timer := time.NewTimer(dbusStartTimeout)
	defer timer.Stop()

	select {
	case res := <-ch:
		if res.err != nil || res.addr == "" {
			procgroup.Terminate(cmd.Process.Pid, true)
			_ = cmd.Wait()
			return ""
		}
		addr = res.addr
	case <-timer.C:
		procgroup.Terminate(cmd.Process.Pid, true)
		_ = cmd.Wait()
		return ""
	}

	done := make(chan struct{})
	busCmd = cmd
	busAddr = addr
	busDone = done

	go func(c *exec.Cmd, d chan struct{}, managedAddr string) {
		_ = c.Wait()
		close(d)
		busMu.Lock()
		if busCmd == c {
			busCmd = nil
			busAddr = ""
			busDone = nil
			if os.Getenv("DBUS_SESSION_BUS_ADDRESS") == managedAddr {
				_ = os.Unsetenv("DBUS_SESSION_BUS_ADDRESS")
			}
		}
		busMu.Unlock()
	}(cmd, done, addr)

	_ = os.Setenv("DBUS_SESSION_BUS_ADDRESS", addr)
	return addr
}

// ShutdownSessionBus terminates the managed dbus-daemon process group if one
// is running. It is safe to call multiple times or when no daemon was started.
func ShutdownSessionBus() {
	busMu.Lock()
	cmd := busCmd
	done := busDone
	managedAddr := busAddr
	busCmd = nil
	busAddr = ""
	busDone = nil
	if managedAddr != "" && os.Getenv("DBUS_SESSION_BUS_ADDRESS") == managedAddr {
		_ = os.Unsetenv("DBUS_SESSION_BUS_ADDRESS")
	}
	busMu.Unlock()

	if cmd == nil || cmd.Process == nil {
		return
	}

	pid := cmd.Process.Pid
	procgroup.Terminate(pid, false)

	if done == nil {
		return
	}

	timer := time.NewTimer(dbusShutdownTimeout)
	defer timer.Stop()

	select {
	case <-done:
	case <-timer.C:
		procgroup.Terminate(pid, true)
		<-done
	}
}
