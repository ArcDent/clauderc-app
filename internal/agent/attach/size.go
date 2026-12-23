package attach

import (
	"os"
	"syscall"

	"github.com/creack/pty"
)

// terminalSize reads the rows and columns of the terminal device at path,
// zeros when it cannot be read or is larger than Screen can hold.
func terminalSize(path string) (int, int) {
	if path == "" {
		return 0, 0
	}
	// O_NOCTTY keeps the background agent from acquiring a controlling terminal.
	f, err := os.OpenFile(path, os.O_RDONLY|syscall.O_NOCTTY|syscall.O_NONBLOCK, 0)
	if err != nil {
		return 0, 0
	}
	// Holding the device open would prevent hangup when the session exits.
	defer f.Close()
	rows, cols, err := pty.Getsize(f)
	if err != nil || rows == 0 || cols == 0 || rows > maxRows || cols > maxCols {
		return 0, 0
	}
	return rows, cols
}
