package chat_test

import (
	"context"
	"encoding/json"
	"fmt"
	"os"
	"path/filepath"
	"slices"
	"strconv"
	"strings"
	"testing"
	"time"

	"clauderc/internal/agent/chat"
	"clauderc/internal/protocol"
)

const editPrompt = "\x1b[?25h────────\n Edit file\n\n Do you want to make this edit?\n────────\n❯ 1. Yes\n  2. Yes, allow all edits during this session (shift+tab)\n  3. No"
const suggestionScreen = "────────\r\x1b[1B\x1b[39m❯ \x1b[2m只回复 FOUR\r\x1b[1B\x1b[22m\x1b[38;5;244m────────\x1b[2;3H"

// keyScreens draws a new screen on each of the named bytes, after logging it.
func keyScreens(t *testing.T, first, transitions string, next ...string) func(*chat.Options) {
	t.Helper()
	dir := t.TempDir()
	for i, screen := range append([]string{first}, next...) {
		if err := os.WriteFile(filepath.Join(dir, strconv.Itoa(i)), []byte("\x1b[2J\x1b[H"+strings.ReplaceAll(screen, "\n", "\r\n")), 0600); err != nil {
			t.Fatal(err)
		}
	}
	return shellAttach(`d='` + dir + `'; cat "$d/0"; while :; do c=$(dd bs=1 count=1 2>/dev/null); [ -z "$c" ] && exit; printf '%s' "$c" >> "$FAKE_ATTACH_LOG"; case "$c" in ` + transitions + ` esac; done`)
}

func TestKeysNeedInputBox(t *testing.T) {
	t.Parallel()
	mode := protocol.ChatSetPermissionModeRequest{SessionID: shortID, Mode: protocol.PermissionAcceptEdits}
	msg := protocol.ChatSendRequest{SessionID: shortID, Text: "你好"}
	t.Run("visible cursor on edit permission", func(t *testing.T) {
		f := newFixture(t, setup{screen: editPrompt})
		if term := f.openTerm(t, "term"); !term.Cursor {
			t.Fatal("the fake edit prompt has no visible cursor")
		}
		if res := f.call(t, "c1", protocol.MethodChatSetPermissionMode, mode); res.Error == nil {
			t.Error("mode change accepted on edit permission prompt")
		}
		if res := f.call(t, "c1", protocol.MethodChatSend, msg); res.Error == nil {
			t.Error("send accepted on edit permission prompt")
		}
		if got := f.keyLog(); got != "" {
			t.Fatalf("typed %q, want no keys", got)
		}
	})
	t.Run("input box", func(t *testing.T) {
		f := newFixture(t, setup{})
		f.ok(t, "c1", protocol.MethodChatSetPermissionMode, mode)
		f.ok(t, "c1", protocol.MethodChatSend, msg)
	})
	t.Run("edit permission appears after first shift-tab", func(t *testing.T) {
		f := newFixture(t, setup{opts: keyScreens(t, inputScreen+"\n  ⏸ manual mode on", `Z) cat "$d/1" ;;`, editPrompt)})
		res := f.call(t, "c1", protocol.MethodChatSetPermissionMode, mode)
		if res.Error == nil || res.Error.Message != "会话弹出了待确认，这次操作没有做完，请先处理它" {
			t.Errorf("mode change error: %+v", res.Error)
		}
		if got := f.keyLog(); got != "\f\x1b[Z" {
			t.Fatalf("typed %q, want only the initial redraw and first Shift+Tab", got)
		}
	})
}

func TestPermissionModeFailureReportsActual(t *testing.T) {
	t.Parallel()
	f := newFixture(t, setup{opts: keyScreens(t, inputScreen+"\n  ⏵⏵ auto mode on", `Z) sleep 0.15; cat "$d/1" ;;`, inputScreen+"\n  ⏵⏵ bypass permissions on")})
	f.ok(t, "c1", protocol.MethodChatOpen, protocol.ChatOpenRequest{SessionID: shortID})
	f.nextState(t, 3*time.Second, func(s protocol.ChatStateEvent) bool { return s.PermissionMode == protocol.PermissionAuto })
	ctx, cancel := context.WithTimeout(context.Background(), 5*time.Second)
	defer cancel()
	done := make(chan protocol.Envelope, 1)
	go func() {
		done <- f.h.Handle(ctx, req("mode", "c1", protocol.MethodChatSetPermissionMode, protocol.ChatSetPermissionModeRequest{SessionID: shortID, Mode: protocol.PermissionDefault}))
	}()
	if !waitLoggedKey(ctx, f.keys, "\x1b[Z") {
		t.Fatal("Shift+Tab was not sent")
	}

	cancel()
	if res := <-done; res.Error == nil || res.Error.Message != "操作已取消" {
		t.Fatalf("mode change error: %+v", res.Error)
	}
	if len(f.events) == 0 {
		t.Fatal("cancelled mode change did not publish the actual mode")
	}
	f.nextState(t, 50*time.Millisecond, func(s protocol.ChatStateEvent) bool { return s.PermissionMode == protocol.PermissionBypass })
	if got := f.keyLog(); strings.Count(got, "\x1b[Z") != 1 {
		t.Fatalf("typed %q, want one Shift+Tab", got)
	}
}

func TestInterruptBeforeOutput(t *testing.T) {
	t.Parallel()
	const msg = "帮我看看这个报错，找出终端模拟器没画出输入框的原因"
	multiline := strings.Repeat("请逐行检查这段很长的输出\n", 13) + "最后一行"
	box := func(text string) string { return strings.Replace(inputScreen, "❯ ", "❯ "+text, 1) }
	const marker = "  ⎿  Interrupted · What should Claude do instead?\n"
	const previous = "❯ 之前的问题\n" + marker
	for _, c := range []struct {
		name, text, before, after string
		restored, canceled, stuck bool
	}{
		{"wrapped", msg, previous + "❯ " + msg + "\n" + box(""), previous + box("帮我看看这个报错，\n 找出终端模拟器没画出输入框的原因"), true, false, false},
		{"clipped", msg, box(""), box("帮我看看这个报错，找出终端模拟器没画出输入框…"), true, false, false},
		{"suggestion", msg, suggestionScreen, box(msg), true, false, false},
		{"collapsed paste", multiline, box(""), box("[Pasted text #1 +13 lines]"), true, false, false},
		{"canceled", msg, box(""), box(msg), true, true, false},
		{"clear changes nothing", msg, box(""), box(msg), true, false, true},
		{"after output", msg, box(""), "❯ " + msg + "\n⏺ output\n" + marker + box(""), false, false, false},
		{"existing draft", msg, box("my draft"), box(msg), false, false, false},
		{"different content", msg, box(""), box("帮我看看另一个报错"), false, false, false},
	} {
		t.Run(c.name, func(t *testing.T) {
			t.Parallel()
			s := running()
			onEsc := `"$(printf '\033')") sleep 0.15; cat "$d/1" ;; `
			afterClear := box("")
			if c.stuck {
				afterClear = c.after + "\n  ⏸ manual mode on"
			}
			s.opts = keyScreens(t, c.before, onEsc+`"$(printf '\177')") cat "$d/2" ;;`, c.after, afterClear)
			f := newFixture(t, s)
			f.appendTranscript(t, fmt.Sprintf(`{"type":"user","uuid":"current-prompt","message":{"role":"user","content":%q}}`+"\n", c.text))
			open := func(client string) (res protocol.ChatOpenResponse) {
				t.Helper()
				if err := json.Unmarshal(f.ok(t, client, protocol.MethodChatOpen, protocol.ChatOpenRequest{SessionID: shortID}), &res); err != nil {
					t.Fatal(err)
				}
				return res
			}
			open("c1")
			timeStart := time.Now()
			ctx, cancel := context.WithTimeout(context.Background(), 8*time.Second)
			defer cancel()
			if c.canceled {
				go func() {
					if waitLoggedKey(ctx, f.keys, "\x1b") {
						cancel()
					}
				}()
			}
			r := f.h.Handle(ctx, req("interrupt", "c1", protocol.MethodChatInterrupt, protocol.ChatInterruptRequest{SessionID: shortID}))
			if r.Error != nil {
				t.Fatal(r.Error)
			}
			if c.name == "after output" && time.Since(timeStart) > time.Second {
				t.Errorf("normal interrupt took %v", time.Since(timeStart))
			}
			var res protocol.ChatInterruptResponse
			if err := json.Unmarshal(r.Body, &res); err != nil {
				t.Fatal(err)
			}
			var want string
			keys := "\x1b"
			if c.restored {
				want = c.text
				keys += "\x15\x7f"
			}
			if res.Restored != want {
				t.Errorf("restored = %q, want %q", res.Restored, want)
			}
			items := open("c2").Items
			hasMessage := slices.ContainsFunc(items, func(it protocol.ChatItem) bool { return it.Kind == protocol.ItemUser && it.Text == c.text })
			if hasMessage == c.restored {
				t.Errorf("chat.open has the message = %v, want %v", hasMessage, !c.restored)
			}
			if got := strings.ReplaceAll(f.keyLog(), "\f", ""); got != keys {
				t.Errorf("typed %q, want %q", got, keys)
			}
			if c.restored && !c.stuck && !slices.Contains(f.openTerm(t, "term").Lines, "❯ ") {
				t.Error("input box was not cleared")
			}
		})
	}
}

func waitLoggedKey(ctx context.Context, log, key string) bool {
	for ctx.Err() == nil {
		b, _ := os.ReadFile(log)
		if strings.Contains(string(b), key) {
			return true
		}
		time.Sleep(5 * time.Millisecond)
	}
	return false
}
