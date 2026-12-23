//go:build e2e

package claude

import (
	"context"
	"image/color"
	"os"
	"os/exec"
	"path/filepath"
	"strings"
	"testing"
	"time"

	"clauderc/internal/agent/attach"
	"clauderc/internal/protocol"
)

// TestSendOverSuggestion: the input suggestion, which the light theme draws
// in gray instead of dim, does not keep a message or a picture from being
// sent.
func TestSendOverSuggestion(t *testing.T) {
	ws := workspace(t, "suggestion")
	dir := filepath.Join(ws, ".claude")
	if err := os.MkdirAll(dir, 0o755); err != nil {
		t.Fatalf("创建会话设置目录失败：%v", err)
	}
	if err := os.WriteFile(filepath.Join(dir, "settings.local.json"), []byte(`{"theme":"light"}`), 0o644); err != nil {
		t.Fatalf("写入浅色主题设置失败：%v", err)
	}
	s := launchAt(t, "suggestion", lightTheme, ws, false)
	s.turn("只回复 ONE")
	s.turn("只回复 TWO")
	s.turn("只回复 THREE")

	pool := attach.NewPool(attach.Options{Command: func(id string) []string { return []string{s.x.src.ClaudePath, "attach", id} }})
	defer pool.Close()
	ctx, cancel := context.WithTimeout(t.Context(), 10*time.Second)
	defer cancel()
	observer, err := pool.Acquire(ctx, s.id)
	if err != nil {
		t.Fatalf("无法启动聊天旁观终端：%v", err)
	}
	defer pool.Release(s.id)
	waitSuggestion := func(retries ...string) {
		t.Helper()
		for attempt := 0; ; attempt++ {
			deadline := time.Now().Add(20 * time.Second)
			for {
				v := observer.View()
				if v.Cursor && v.Col == 2 {
					if rest, ok := strings.CutPrefix(v.Lines[v.Row], "❯ "); ok && strings.TrimSpace(rest) != "" {
						t.Logf("输入建议：%s", v.Lines[v.Row])
						return
					}
				}
				if time.Now().After(deadline) {
					if attempt == len(retries) {
						t.Fatalf("20 秒内没有出现输入建议，旁观终端最后几行：\n%s", tail(strings.Join(v.Lines, "\n"), 8))
					}
					s.turn(retries[attempt])
					break
				}
				time.Sleep(100 * time.Millisecond)
			}
		}
	}
	waitSuggestion("只回复 ALPHA", "只回复 BRAVO")
	if raw, err := exec.Command(s.x.src.ClaudePath, "logs", s.id).Output(); err != nil || strings.Contains(string(raw), "❯\u00a0\x1b[2m") {
		t.Fatalf("输入建议仍是暗淡画法，浅色主题没有生效：%v", err)
	}
	s.turn("只回复 FOUR")
	waitSuggestion("只回复 CHARLIE", "只回复 DELTA")
	m := s.mark()
	const msg = "只回复 FIVE"
	s.x.must(t, protocol.MethodChatSend, protocol.ChatSendRequest{SessionID: s.id, Text: msg,
		Images: []protocol.Image{{MediaType: "image/jpeg", Data: jpegOf(color.RGBA{255, 0, 0, 255})}}}, nil)
	waitFor(t, 20*time.Second, "带 image 块的用户消息「只回复 FIVE」", func() bool {
		for _, e := range s.entries()[m:] {
			if e["type"] == "user" && strings.HasSuffix(text(e), msg) && len(blocks(e, "image")) > 0 {
				return true
			}
		}
		return false
	})
}
