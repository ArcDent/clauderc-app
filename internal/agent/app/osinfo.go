package app

import (
	"os"
	"runtime"
	"strings"
)

func detectOS() string {
	return detectOSFrom(runtime.GOOS, os.Getenv, os.ReadFile)
}

func detectOSFrom(goos string, getenv func(string) string, readFile func(string) ([]byte, error)) string {
	switch goos {
	case "darwin":
		return "macos"
	case "windows":
		return "windows"
	case "linux":
		// Check WSL first because os-release identifies the guest distribution.
		if strings.TrimSpace(getenv("WSL_DISTRO_NAME")) != "" || strings.TrimSpace(getenv("WSL_INTEROP")) != "" {
			return "wsl"
		}
		if hasWSLKernel(readFile) {
			return "wsl"
		}
		for _, path := range []string{"/etc/os-release", "/usr/lib/os-release"} {
			data, err := readFile(path)
			if err != nil {
				continue
			}
			if distro, ok := linuxDistro(string(data)); ok {
				return distro
			}
		}
		return "linux"
	default:
		return ""
	}
}

func hasWSLKernel(readFile func(string) ([]byte, error)) bool {
	if data, err := readFile("/proc/sys/kernel/osrelease"); err == nil {
		if release := strings.TrimSpace(string(data)); release != "" {
			return isWSLRelease(release)
		}
	}
	data, err := readFile("/proc/version")
	if err != nil {
		return false
	}
	// Only inspect the kernel release token after "Linux version " so builder
	// hostnames like "(builder@awslinux)" cannot trigger a false WSL match.
	fields := strings.Fields(string(data))
	if len(fields) >= 3 && strings.EqualFold(fields[0], "linux") && strings.EqualFold(fields[1], "version") {
		return isWSLRelease(fields[2])
	}
	return false
}

func isWSLRelease(release string) bool {
	r := strings.ToLower(release)
	return strings.Contains(r, "microsoft") || strings.Contains(r, "wsl")
}

func linuxDistro(release string) (string, bool) {
	for line := range strings.Lines(release) {
		key, value, ok := strings.Cut(line, "=")
		if !ok || strings.TrimSpace(key) != "ID" {
			continue
		}
		id := strings.TrimSpace(value)
		if len(id) >= 2 && (id[0] == '"' || id[0] == '\'') && id[len(id)-1] == id[0] {
			id = strings.TrimSpace(id[1 : len(id)-1])
		}
		id = strings.ToLower(id)
		if id == "" {
			return "", false
		}
		switch id {
		case "ubuntu", "debian", "arch", "fedora", "centos", "rocky", "alpine", "nixos", "mint":
			return id, true
		case "archlinux", "archarm":
			return "arch", true
		case "sles":
			return "opensuse", true
		case "linuxmint":
			return "mint", true
		}
		family, _, _ := strings.Cut(id, "-")
		if family == "opensuse" || family == "manjaro" {
			return family, true
		}
		return "linux", true
	}
	return "", false
}
