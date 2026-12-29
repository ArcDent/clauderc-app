package app

import (
	"os"
	"testing"
)

func TestDetectOSFrom(t *testing.T) {
	const (
		etc = "/etc/os-release"
		lib = "/usr/lib/os-release"
	)
	type files map[string]string
	for _, tc := range []struct {
		name, goos string
		env        map[string]string
		files      files
		want       string
	}{
		{"macOS", "darwin", nil, nil, "macos"},
		{"Windows", "windows", nil, nil, "windows"},
		{"unknown OS", "freebsd", nil, nil, ""},
		{"WSL distro", "linux", map[string]string{"WSL_DISTRO_NAME": "Ubuntu"}, files{etc: "ID=ubuntu"}, "wsl"},
		{"WSL interop", "linux", map[string]string{"WSL_INTEROP": "/run/WSL/1_interop"}, nil, "wsl"},
		{"WSL kernel", "linux", nil, files{"/proc/sys/kernel/osrelease": "5.15-WSL2", etc: "ID=ubuntu"}, "wsl"},
		{"WSL version", "linux", nil, files{"/proc/version": "Linux version 4.4.0-Microsoft (Microsoft@Microsoft.com)", etc: "ID=debian"}, "wsl"},
		{"native builder host with wsl substring and osrelease", "linux", nil, files{"/proc/sys/kernel/osrelease": "6.12.0", "/proc/version": "Linux version 6.12.0 (builder@awslinux) (gcc 14)", etc: "ID=debian"}, "debian"},
		{"native builder host with wsl substring fallback", "linux", nil, files{"/proc/version": "Linux version 6.12.0 (builder@awslinux) (gcc 14)", etc: "ID=debian"}, "debian"},
		{"ubuntu", "linux", map[string]string{"WSL_INTEROP": "  "}, files{etc: "\n# ID=arch\n ID = \"Ubuntu\" \n", lib: "ID=debian"}, "ubuntu"},
		{"debian", "linux", nil, files{lib: "ID='DEBIAN'"}, "debian"},
		{"empty etc os-release falls back to usr lib", "linux", nil, files{etc: "", lib: "ID=debian"}, "debian"},
		{"etc os-release without ID falls back to usr lib", "linux", nil, files{etc: "PRETTY_NAME=\"Debian\"\nID_LIKE=debian\n", lib: "ID=debian"}, "debian"},
		{"arch", "linux", nil, files{etc: "ID=arch"}, "arch"},
		{"archlinux", "linux", nil, files{etc: "ID=archlinux"}, "arch"},
		{"archarm", "linux", nil, files{etc: "ID=archarm"}, "arch"},
		{"fedora", "linux", nil, files{etc: "ID=fedora"}, "fedora"},
		{"centos", "linux", nil, files{etc: "ID=centos"}, "centos"},
		{"rocky", "linux", nil, files{etc: "ID=rocky"}, "rocky"},
		{"alpine", "linux", nil, files{etc: "ID=alpine"}, "alpine"},
		{"nixos", "linux", nil, files{etc: "ID=nixos"}, "nixos"},
		{"opensuse", "linux", nil, files{etc: "ID=opensuse"}, "opensuse"},
		{"opensuse-tumbleweed", "linux", nil, files{etc: "ID=opensuse-tumbleweed"}, "opensuse"},
		{"sles", "linux", nil, files{etc: "ID=sles"}, "opensuse"},
		{"manjaro", "linux", nil, files{etc: "ID=manjaro"}, "manjaro"},
		{"manjaro-arm", "linux", nil, files{etc: "ID=manjaro-arm"}, "manjaro"},
		{"mint", "linux", nil, files{etc: "ID=mint"}, "mint"},
		{"linuxmint", "linux", nil, files{etc: "ID=linuxmint"}, "mint"},
		{"unknown distro", "linux", nil, files{etc: "ID=gentoo"}, "linux"},
		{"missing ID", "linux", nil, files{etc: "ID_LIKE=debian"}, "linux"},
		{"missing files", "linux", nil, nil, "linux"},
	} {
		t.Run(tc.name, func(t *testing.T) {
			getenv := func(key string) string { return tc.env[key] }
			readFile := func(path string) ([]byte, error) {
				if tc.want == "wsl" && (path == etc || path == lib) {
					t.Fatalf("read %s before detecting WSL", path)
				}
				data, ok := tc.files[path]
				if !ok {
					return nil, os.ErrNotExist
				}
				return []byte(data), nil
			}
			if got := detectOSFrom(tc.goos, getenv, readFile); got != tc.want {
				t.Fatalf("detectOSFrom = %q, want %q", got, tc.want)
			}
		})
	}
}
