package agy

import (
	"context"
	"os"
	"os/exec"
	"path/filepath"
	"runtime"
	"strings"
)

const androidX64 = runtime.GOOS == "android" && runtime.GOARCH == "amd64"

func releasePlatform() string {
	if androidX64 {
		return "linux_amd64"
	}
	return runtime.GOOS + "_" + runtime.GOARCH
}

// CommandContext takes a path already verified by Manager.Binary. On Android
// x64 use the app loader directly instead of executing a launcher script.
func CommandContext(ctx context.Context, bin string, args ...string) *exec.Cmd {
	env := append(os.Environ(), "AGY_CLI_DISABLE_AUTO_UPDATE=1")
	hasDBus := false
	for _, entry := range env {
		if strings.HasPrefix(entry, "DBUS_SESSION_BUS_ADDRESS=") && len(entry) > len("DBUS_SESSION_BUS_ADDRESS=") {
			hasDBus = true
			break
		}
	}
	if !hasDBus {
		if addr := EnsureSessionBus(); addr != "" {
			env = append(env, "DBUS_SESSION_BUS_ADDRESS="+addr)
		}
	}
	if androidX64 && bin != "" {
		prefix := os.Getenv("PREFIX")
		if prefix == "" {
			home, _ := os.UserHomeDir()
			prefix = filepath.Join(filepath.Dir(home), "usr")
		}
		lib := filepath.Join(prefix, "glibc", "lib")
		args = append([]string{"--library-path", lib, bin}, args...)
		bin = filepath.Join(lib, "ld-linux-x86-64.so.2")
		filtered := env[:0]
		for _, entry := range env {
			if !strings.HasPrefix(entry, "LD_PRELOAD=") {
				filtered = append(filtered, entry)
			}
		}
		env = append(filtered, "LD_AUDIT="+filepath.Join(lib, "libantigem_sigsys.so"))
	}
	cmd := exec.CommandContext(ctx, bin, args...)
	cmd.Env = env
	return cmd
}
