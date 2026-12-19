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
	"clauderc/internal/agent/fakeattach"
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

func TestPermissionModePollAfterPrompt(t *testing.T) {
	t.Parallel()
	// The request's command quotes a mode name, but hides the status line.
	prompt := strings.Replace(editPrompt, " Edit file", " Edit file\n  ⏵⏵ bypass permissions on", 1)
	opts := keyScreens(t, inputScreen+"\n  ⏸ manual mode on",
		`Z) n=$((${n:-0}+1)); cat "$d/$n" ;; "$(printf '\r')") cat "$d/3" ;;`,
		inputScreen+"\n  ⏵⏵ accept edits on", prompt, inputScreen+"\n  ⏸ plan mode on")
	f := newFixture(t, setup{opts: opts})
	f.ok(t, "c1", protocol.MethodChatOpen, protocol.ChatOpenRequest{SessionID: shortID})
	res := f.call(t, "c1", protocol.MethodChatSetPermissionMode, protocol.ChatSetPermissionModeRequest{SessionID: shortID, Mode: protocol.PermissionAuto})
	if res.Error == nil || res.Error.Message != "会话弹出了待确认，这次操作没有做完，请先处理它" {
		t.Fatalf("mode change error: %+v", res.Error)
	}
	if got := strings.Count(f.keyLog(), "\x1b[Z"); got != 2 {
		t.Fatalf("sent %d Shift+Tab keys, want two", got)
	}
	f.openTerm(t, "term")
	f.ok(t, "term", protocol.MethodTermKey, protocol.TermKeyRequest{SessionID: shortID, Key: protocol.TermKeyEnter})
	f.nextState(t, 10*time.Second, func(s protocol.ChatStateEvent) bool {
		if s.PermissionMode == protocol.PermissionBypass || s.PermissionMode == protocol.PermissionAuto {
			t.Errorf("reported mode %q without its status line", s.PermissionMode)
		}
		return s.PermissionMode == protocol.PermissionPlan
	})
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
		offered, canceled         bool
	}{
		{"wrapped", msg, previous + "❯ " + msg + "\n" + box(""), previous + box("帮我看看这个报错，\n  找出终端模拟器没画出输入框的原因"), true, false},
		{"clipped", msg, box(""), box("帮我看看这个报错，找出终端模拟器没画出输入框…"), true, false},
		{"suggestion", msg, suggestionScreen + "\x1b[4;1H  esc to interrupt\x1b[2;3H", box(msg), true, false},
		{"collapsed paste", multiline, box(""), box("[Pasted text #1 +13 lines]"), true, false},
		{"canceled", msg, box(""), box(msg), true, true},
		{"after output", msg, box(""), "❯ " + msg + "\n⏺ output\n" + marker + box(""), false, false},
		{"existing draft", msg, box("my draft"), box(msg), false, false},
		{"different content", msg, box(""), box("帮我看看另一个报错"), false, false},
	} {
		t.Run(c.name, func(t *testing.T) {
			t.Parallel()
			s := running()
			before := c.before
			if c.name != "suggestion" {
				before += "\n  ⏸ manual mode on · ← for agents · esc to interrupt"
			}
			s.opts = keyScreens(t, before, `"$(printf '\033')") sleep 0.15; cat "$d/1" ;;`, c.after)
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
			if c.name == "after output" && time.Since(timeStart) > 2*time.Second {
				t.Errorf("normal interrupt took %v", time.Since(timeStart))
			}
			var res protocol.ChatInterruptResponse
			if err := json.Unmarshal(r.Body, &res); err != nil {
				t.Fatal(err)
			}
			if res.Restored != "" || (res.Handback != nil) != c.offered || c.offered && (res.Handback.ID == "" || res.Handback.Text != c.text) {
				t.Errorf("interrupt = %+v, handback = %+v, want offer = %v", res, res.Handback, c.offered)
			}
			items := open("c2").Items
			hasMessage := slices.ContainsFunc(items, func(it protocol.ChatItem) bool { return it.Kind == protocol.ItemUser && it.Text == c.text })
			if !hasMessage {
				t.Error("chat.open lost the message before confirmation")
			}
			if got := strings.ReplaceAll(f.keyLog(), "\f", ""); got != "\x1b" {
				t.Errorf("typed %q, want only Esc", got)
			}
			if c.offered && !slices.ContainsFunc(f.openTerm(t, "term").Lines, func(line string) bool { return strings.HasPrefix(line, "❯ ") && line != "❯ " }) {
				t.Error("input box was cleared before confirmation")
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

func TestSendRecognizesScrolledInput(t *testing.T) {
	t.Parallel()
	frame, err := os.ReadFile("testdata/input-scrolled.txt")
	if err != nil {
		t.Fatal(err)
	}
	for _, tc := range []struct {
		name, screen, want string
	}{
		{"input", string(frame), ""},
		{"conversation", strings.Replace(string(frame), "  行17", "not an indented input row", 1), "会话停在面板或对话框上，先在终端里关掉再发"},
	} {
		t.Run(tc.name, func(t *testing.T) {
			// The fake computer clears the draft on a clear key and records the
			// message when it receives Enter.
			f := newFixture(t, setup{opts: keyScreens(t, tc.screen,
				`"$(printf '\025')"|"$(printf '\003')") cat "$d/1" ;; "$(printf '\r')") printf '%s\n' '{"type":"user","message":{"role":"user","content":"继续"}}' >> "$FAKE_ATTACH_TRANSCRIPT" ;;`, inputScreen)})
			res := f.call(t, "c1", protocol.MethodChatSend, protocol.ChatSendRequest{SessionID: shortID, Text: "继续"})
			if tc.want == "" {
				if res.Error != nil {
					t.Fatal(res.Error)
				}
			} else if res.Error == nil || res.Error.Message != tc.want || f.keyLog() != "" {
				t.Fatalf("response = %+v, keys = %q", res.Error, f.keyLog())
			}
		})
	}
}

func TestSendWaitsForScrolledLowerRule(t *testing.T) {
	t.Parallel()
	f := newFixture(t, setup{screen: "─── ↑ 16 more ───\n  行17\n  行18"})
	r := f.call(t, "one", protocol.MethodChatSend, protocol.ChatSendRequest{SessionID: shortID, Text: "继续"})
	if r.Error == nil || r.Error.Message != "暂时无法确认电脑上的画面，操作没有完成" || f.keyLog() != "" {
		t.Fatalf("error = %+v, keys = %q", r.Error, f.keyLog())
	}
}

func TestInputOperationsWaitForFrame(t *testing.T) {
	t.Parallel()
	for _, op := range []struct {
		method protocol.Method
		body   any
		key    string
	}{
		{protocol.MethodChatSend, protocol.ChatSendRequest{SessionID: shortID, Text: "继续"}, "\r"},
		{protocol.MethodChatInterrupt, protocol.ChatInterruptRequest{SessionID: shortID}, "\x1b"},
		{protocol.MethodChatSetPermissionMode, protocol.ChatSetPermissionModeRequest{SessionID: shortID, Mode: protocol.PermissionAcceptEdits}, "\x1b[Z"},
		{protocol.MethodChatSetModel, protocol.ChatSetModelRequest{SessionID: shortID, Model: "Opus 5.5"}, "s"},
	} {
		for _, recoverFrame := range []bool{true, false} {
			t.Run(fmt.Sprintf("%s/recover=%t", op.method, recoverFrame), func(t *testing.T) {
				t.Parallel()
				s := running()
				if op.method == protocol.MethodChatInterrupt {
					s.attachEnv = []string{fakeattach.BusyEnv()}
				}
				s.opts = func(o *chat.Options) {
					o.Attach.Quiet = 20 * time.Millisecond
					fake := o.Attach.Command
					o.Attach.Command = func(id string) []string {
						script := `stty raw -echo; printf '\033[?2026h'; `
						if recoverFrame {
							script += `sleep 0.2; printf '\033[?2026l'; exec "$@"`
						} else {
							script += `printf '\033[9999;1Hbad\033[?2026l'; exec cat > "$FAKE_ATTACH_LOG"`
						}
						return append([]string{"/bin/sh", "-c", script, "sh"}, fake(id)...)
					}
				}
				f := newFixture(t, s)
				start := time.Now()
				res := f.call(t, "c1", op.method, op.body)
				if recoverFrame {
					if res.Error != nil || !strings.Contains(f.keyLog(), op.key) {
						t.Fatalf("response = %+v, keys = %q", res.Error, f.keyLog())
					}
					return
				}
				if elapsed := time.Since(start); elapsed < 500*time.Millisecond {
					t.Errorf("returned after %v, want at least 500ms to let the frame finish", elapsed)
				}
				if res.Error == nil || res.Error.Code != protocol.CodeNotDelivered || res.Error.Message != "暂时无法确认电脑上的画面，操作没有完成" || f.keyLog() != "" {
					t.Fatalf("response = %+v, keys = %q", res.Error, f.keyLog())
				}
			})
		}
	}
}

func TestSendOverGraySuggestion(t *testing.T) {
	t.Parallel()
	gray := strings.Replace(suggestionScreen, "\x1b[2m", "\x1b[38;5;240m", 1)
	box := func(text string) string { return "\x1b[39m" + strings.Replace(inputScreen, "❯ ", "❯ "+text, 1) }
	for _, name := range []string{"text", "image"} {
		t.Run(name, func(t *testing.T) {
			t.Parallel()
			msg := protocol.ChatSendRequest{SessionID: shortID, Text: "继续"}
			content := msg.Text
			var screens []string
			if name == "image" {
				msg.Images = []protocol.Image{{MediaType: "image/png", Data: []byte("\x89PNG fake")}}
				screens = append(screens, box("[Image #1]"))
				content = "[Image #1] " + msg.Text
			}
			// Each bracketed paste ends on the second '~'. Clear keys leave the suggestion in place.
			opts := keyScreens(t, gray, `"~") n=$((${n:-0}+1)); [ $((n % 2)) -eq 0 ] && cat "$d/$((n / 2))" ;;
				"$(printf '\r')") printf '%s' '`+userLine(content)+`' >> "$FAKE_ATTACH_TRANSCRIPT" ;;`, append(screens, box(content))...)
			f := newFixture(t, setup{opts: opts})
			f.ok(t, "c1", protocol.MethodChatSend, msg)
			want := "\x1b[200~" + msg.Text + "\x1b[201~\r"
			if name == "image" {
				files, err := os.ReadDir(f.uploads)
				if err != nil || len(files) != 1 {
					t.Fatalf("uploads = %v, %v", files, err)
				}
				want = "\x1b[200~" + filepath.Join(f.uploads, files[0].Name()) + "\x1b[201~\x1b[200~ " + msg.Text + "\x1b[201~\r"
			}
			if got := f.keyLog(); got != want {
				t.Errorf("keys = %q, want %q", got, want)
			}
			log, err := os.ReadFile(f.transcript)
			if err != nil || !strings.HasSuffix(string(log), userLine(content)) {
				t.Errorf("missing user message %q, read error: %v", content, err)
			}
		})
	}
}

func TestSendClearsComputerDraft(t *testing.T) {
	t.Parallel()
	const paste = "\x1b[200~继续\x1b[201~\r"
	for _, tc := range []struct {
		name, draft, keys string
		busy, stuck       bool
	}{
		{"30 lines", strings.Repeat("旧草稿\n", 29) + "第30行", "\x03" + paste, false, false},
		{"working", "旧草稿\n第二行", "\x15\x15\x15" + paste, true, false},
		{"bash", "! ls", "\x03\x7f" + paste, false, false},
		{"empty bash", "!", "\x7f" + paste, false, false},
		{"empty", "", paste, false, false},
		{"unchanged", "旧草稿", "\x03\x15\x15\x15", false, true},
	} {
		t.Run(tc.name, func(t *testing.T) {
			t.Parallel()
			s := setup{attachEnv: []string{fakeattach.InputEnv(tc.draft)}}
			if tc.busy {
				s.status, s.state = "busy", "working"
				s.attachEnv = append(s.attachEnv, fakeattach.BusyEnv(), fakeattach.DeliverEnv("enqueue"))
			}
			if tc.stuck {
				s.attachEnv = append(s.attachEnv, fakeattach.RewindStickyEnv())
			}
			f := newFixture(t, s)
			res := f.call(t, "c1", protocol.MethodChatSend, protocol.ChatSendRequest{SessionID: shortID, Text: "继续"})
			if tc.stuck {
				if res.Error == nil || res.Error.Code != protocol.CodeNotDelivered || res.Error.Message != "电脑输入框没能清空，消息没有发出" {
					t.Fatalf("error = %+v, want clear failure", res.Error)
				}
			} else {
				var sent protocol.ChatSendResponse
				if res.Error != nil || json.Unmarshal(res.Body, &sent) != nil || sent.Queued != tc.busy {
					t.Fatalf("response = %s, error = %+v", res.Body, res.Error)
				}
				sc := strings.Join(f.openTerm(t, "term").Lines, "\n")
				if !strings.Contains(sc, "\n❯\u00a0\n") || tc.busy && !strings.Contains(sc, "esc to interrupt") {
					t.Fatalf("screen after send = %q", sc)
				}
			}
			if got := f.keyLog(); got != tc.keys {
				t.Errorf("keys = %q, want %q", got, tc.keys)
			}
			log, err := os.ReadFile(f.transcript)
			if err != nil {
				t.Fatal(err)
			}
			last := strings.TrimSuffix(string(log), "\n")
			last = last[strings.LastIndexByte(last, '\n')+1:]
			want := `"content":"继续"`
			if tc.stuck && strings.Contains(last, "继续") || !tc.stuck && !strings.Contains(last, want) {
				t.Errorf("last record = %s", last)
			}
		})
	}
}

func TestSendWaitsBetweenClearKeys(t *testing.T) {
	t.Parallel()
	const text = "继续"
	draft := strings.Replace(inputScreen, "❯\u00a0", "❯\u00a0旧草稿", 1)
	opts := keyScreens(t, draft, `"$(printf '\003')") cat "$d/1" ;; "$(printf '\r')") cat "$d/0"; printf '%s\n' '{"type":"user","message":{"role":"user","content":"继续"}}' >> "$FAKE_ATTACH_TRANSCRIPT" ;;`, inputScreen)
	f := newFixture(t, setup{opts: opts})
	body := protocol.ChatSendRequest{SessionID: shortID, Text: text}
	f.ok(t, "c1", protocol.MethodChatSend, body)
	start := time.Now()
	f.ok(t, "c1", protocol.MethodChatSend, body)
	if time.Since(start) < 2500*time.Millisecond {
		t.Error("second send did not wait for the Ctrl+C cooldown")
	}
	if got, want := f.keyLog(), strings.Repeat("\x03\x1b[200~继续\x1b[201~\r", 2); got != want {
		t.Errorf("keys = %q, want %q", got, want)
	}
}

func TestSendAfterCancelledPaste(t *testing.T) {
	t.Parallel()
	for _, text := range []string{"next message", "/mcp"} {
		t.Run(text, func(t *testing.T) {
			t.Parallel()
			gate := filepath.Join(t.TempDir(), "read")
			f := newFixture(t, setup{opts: shellAttach(`printf '────────\r\n❯\302\240\r\n────────'; dd bs=1 count=1 >> "$FAKE_ATTACH_LOG" 2>/dev/null; while [ ! -f '` + gate + `' ]; do sleep 0.02; done; (sleep 0.15; printf '\033[2J\033[H────────\r\n❯\302\240previous\r\n────────') & exec cat >> "$FAKE_ATTACH_LOG"`)})
			ctx, cancel := context.WithTimeout(context.Background(), 5*time.Second)
			defer cancel()
			done := make(chan protocol.Envelope, 1)
			go func() {
				done <- f.h.Handle(ctx, req("old", "one", protocol.MethodChatSend, protocol.ChatSendRequest{SessionID: shortID, Text: strings.Repeat("a", 128<<10)}))
			}()
			if !waitLoggedKey(ctx, f.keys, "\x1b") {
				t.Fatal("old paste did not start")
			}
			cancel()
			<-done
			timer := time.AfterFunc(300*time.Millisecond, func() { _ = os.WriteFile(gate, nil, 0600) })
			defer timer.Stop()
			r := f.call(t, "two", protocol.MethodChatSend, protocol.ChatSendRequest{SessionID: shortID, Text: text})
			keys := f.keyLog()
			if r.Error == nil || r.Error.Code != protocol.CodeNotDelivered || strings.Contains(keys, text) || strings.Contains(keys, "\r") {
				t.Fatalf("error = %+v, tail = %q", r.Error, keys[max(0, len(keys)-100):])
			}
		})
	}
}

func TestQuotedTerminalHints(t *testing.T) {
	t.Parallel()
	t.Run("recorded status line", func(t *testing.T) {
		t.Parallel()
		b, err := os.ReadFile("testdata/working-start.txt")
		if err != nil {
			t.Fatal(err)
		}
		f := newFixture(t, setup{status: "busy", state: "working", opts: keyScreens(t, strings.ReplaceAll(string(b), "esc to interrupt", ""), `"$(printf '\033')") cat "$d/1" ;;`, handbackInput("原话"))})
		f.offer(t, "p1", "原话")
		if f.keyLog() != esc {
			t.Fatalf("keys = %q", f.keyLog())
		}
	})
	t.Run("interrupt in restored text", func(t *testing.T) {
		t.Parallel()
		f := handbackScreenFixture(t, "解释 esc to interrupt", inputScreen)
		p := f.offer(t, "p1", "解释 esc to interrupt")
		if got := f.handbackResult(t, p.ID, "one", false); got.Result != protocol.HandbackTaken {
			t.Fatal(got)
		}
	})
	for _, tc := range []struct {
		name, screen string
		ok           bool
	}{
		{"quote only", "⏵⏵ bypass permissions on\n" + inputScreen, false}, {"actual mode", "⏵⏵ bypass permissions on\n" + inputScreen + "\n ⏸ plan mode on", true}, {"no input", "⏸ plan mode on", false},
	} {
		t.Run(tc.name, func(t *testing.T) {
			t.Parallel()
			f := newFixture(t, setup{screen: tc.screen})
			r := f.call(t, "one", protocol.MethodChatSetPermissionMode, protocol.ChatSetPermissionModeRequest{SessionID: shortID, Mode: protocol.PermissionPlan})
			if (r.Error == nil) != tc.ok || strings.Contains(f.keyLog(), "\x1b[Z") {
				t.Fatalf("response = %+v, keys = %q", r, f.keyLog())
			}
		})
	}
}
