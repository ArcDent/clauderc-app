//go:build e2e

package claude

import (
	"encoding/json"
	"fmt"
	"io"
	"os"
	"os/exec"
	"path/filepath"
	"slices"
	"strconv"
	"strings"
	"sync"
	"syscall"
	"testing"
	"time"

	"github.com/creack/pty"

	"clauderc/internal/protocol"
)

// sessionTTY is the terminal Claude Code runs session id in.
func sessionTTY(t *testing.T, claudeDir, id string) string {
	t.Helper()
	files, err := filepath.Glob(filepath.Join(claudeDir, "sessions", "*.json"))
	if err != nil {
		t.Fatal(err)
	}
	for _, f := range files {
		var rec struct {
			PID   int    `json:"pid"`
			JobID string `json:"jobId"`
		}
		raw, err := os.ReadFile(f)
		if err != nil || json.Unmarshal(raw, &rec) != nil || rec.JobID != id {
			continue
		}
		out, _ := exec.Command("ps", "-o", "tty=", "-p", strconv.Itoa(rec.PID)).Output()
		if tty := strings.TrimSpace(string(out)); tty != "" && !strings.HasPrefix(tty, "?") {
			return "/dev/" + tty
		}
	}
	t.Fatalf("找不到会话 %s 的终端", id)
	return ""
}

// TestAttachKeepsComputerSize: a chat opened on the phone, a message sent
// from it and leaving it all keep the size of the window that has the
// session open on the computer; resizing that window still works.
func TestAttachKeepsComputerSize(t *testing.T) {
	useQuestionEndpoint(t, map[string]any{})
	s := launch(t, "computer_size")
	tty := sessionTTY(t, s.x.src.ClaudeDir, s.id)
	size := func() string {
		// O_NOCTTY: the test must not take the session's terminal over.
		f, err := os.OpenFile(tty, os.O_RDONLY|syscall.O_NOCTTY|syscall.O_NONBLOCK, 0)
		if err != nil {
			return err.Error()
		}
		defer f.Close()
		ws, err := pty.GetsizeFull(f)
		if err != nil {
			return err.Error()
		}
		return fmt.Sprintf("%dx%d", ws.Cols, ws.Rows)
	}
	// The computer opens the session while no phone has it open.
	s.x.must(t, protocol.MethodChatClose, protocol.ChatCloseRequest{SessionID: s.id}, nil)
	time.Sleep(3 * time.Second)

	cmd := exec.Command(s.x.src.ClaudePath, "attach", s.id)
	cmd.Env = append(cmd.Environ(), "TERM=xterm-256color")
	window, err := pty.StartWithSize(cmd, &pty.Winsize{Rows: 37, Cols: 136})
	if err != nil {
		t.Fatal(err)
	}
	go io.Copy(io.Discard, window)
	t.Cleanup(func() {
		_ = cmd.Process.Kill()
		_ = window.Close()
		_ = cmd.Wait()
	})
	waitFor(t, 10*time.Second, "会话按电脑窗口的 136×37 排版", func() bool { return size() == "136x37" })

	// Sample all along: a size that changes back is seen on the computer too.
	var seen []string
	done := make(chan struct{})
	var sampling sync.WaitGroup
	sampling.Go(func() {
		for tick := time.NewTicker(50 * time.Millisecond); ; {
			select {
			case <-done:
				tick.Stop()
				return
			case <-tick.C:
				if now := size(); !slices.Contains(seen, now) {
					seen = append(seen, now)
				}
			}
		}
	})
	s.x.must(t, protocol.MethodChatOpen, protocol.ChatOpenRequest{SessionID: s.id}, nil)
	var screen protocol.TermScreen
	s.x.must(t, protocol.MethodTermOpen, protocol.TermOpenRequest{SessionID: s.id}, &screen)
	if len(screen.Lines) != 37 {
		t.Errorf("手机的终端视图有 %d 行，want 37", len(screen.Lines))
	}
	s.x.must(t, protocol.MethodTermClose, protocol.TermCloseRequest{SessionID: s.id}, nil)
	mark := s.mark()
	const message = "手机发一句"
	s.send(message)
	s.waitUser(message, mark, 15*time.Second)
	s.waitIdle(20 * time.Second)
	s.x.must(t, protocol.MethodChatClose, protocol.ChatCloseRequest{SessionID: s.id}, nil)
	time.Sleep(3 * time.Second) // past the attach's linger
	close(done)
	sampling.Wait()
	if !slices.Equal(seen, []string{"136x37"}) {
		t.Errorf("手机打开会话期间，电脑上的尺寸出现过 %v，want 一直是 136x37", seen)
	}

	s.x.must(t, protocol.MethodChatOpen, protocol.ChatOpenRequest{SessionID: s.id}, nil)
	time.Sleep(3 * time.Second) // the attach is up
	if err := pty.Setsize(window, &pty.Winsize{Rows: 45, Cols: 150}); err != nil {
		t.Fatal(err)
	}
	waitFor(t, 10*time.Second, "会话跟着电脑窗口变成 150×45", func() bool { return size() == "150x45" })
}
