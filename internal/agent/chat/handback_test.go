package chat_test

import (
	"context"
	"encoding/base64"
	"encoding/json"
	"fmt"
	"os"
	"path/filepath"
	"runtime"
	"slices"
	"strings"
	"syscall"
	"testing"
	"time"

	"clauderc/internal/agent/chat"
	"clauderc/internal/agent/fakeattach"
	"clauderc/internal/agent/fakeclaude"
	"clauderc/internal/protocol"
)

func handbackUser(uuid, text string) string {
	return fmt.Sprintf(`{"type":"user","uuid":%q,"message":{"role":"user","content":%q}}`+"\n", uuid, text)
}

func response[T any](t *testing.T, b []byte) (res T) {
	t.Helper()
	if err := json.Unmarshal(b, &res); err != nil {
		t.Fatal(err)
	}
	return res
}

func (f *fixture) interrupt(t *testing.T) protocol.ChatInterruptResponse {
	t.Helper()
	return response[protocol.ChatInterruptResponse](t, f.ok(t, "c1", protocol.MethodChatInterrupt, protocol.ChatInterruptRequest{SessionID: shortID}))
}

func TestInterruptTwiceOnlySendsOneEscape(t *testing.T) {
	t.Parallel()
	f := newFixture(t, setup{status: "busy", state: "working", attachEnv: []string{fakeattach.BusyEnv()}})
	f.interrupt(t)
	f.interrupt(t)
	if got := f.keyLog(); got != "\x1b" {
		t.Fatalf("keys = %q, want one Esc even while the session list still says working", got)
	}
}

func TestInterruptDoesNotSendEscapeForNewTurn(t *testing.T) {
	t.Parallel()
	starting, release := make(chan struct{}), make(chan struct{})
	f := newFixture(t, setup{status: "busy", state: "working", attachEnv: []string{fakeattach.BusyEnv()}, opts: func(o *chat.Options) {
		command := o.Attach.Command
		o.Attach.Command = func(id string) []string {
			close(starting)
			<-release
			return command(id)
		}
	}})
	f.appendTranscript(t, handbackUser("u1", "这回合"))
	done := make(chan protocol.Envelope, 1)
	go func() {
		done <- f.h.Handle(context.Background(), req("interrupt", "c1", protocol.MethodChatInterrupt, protocol.ChatInterruptRequest{SessionID: shortID}))
	}()
	select {
	case <-starting:
	case <-time.After(3 * time.Second):
		close(release)
		t.Fatal("interrupt did not start attaching")
	}
	f.appendTranscript(t, handbackUser("u2", "下一回合"))
	close(release)
	r := <-done
	if r.Error != nil || string(r.Body) != "{}" || strings.Contains(f.keyLog(), "\x1b") {
		t.Fatalf("interrupt = %s, error = %+v, keys = %q", r.Body, r.Error, f.keyLog())
	}
}

const workingFooter = "\n  ⏸ manual mode on · ← for agents · esc to interrupt"

func handbackInput(text string) string {
	return strings.Replace(inputScreen, "❯ ", "❯ "+text, 1)
}

func TestInterruptWaitsForTheUserRecord(t *testing.T) {
	t.Parallel()
	const words = "新的一回合"
	for _, c := range []struct {
		name          string
		first, writes bool
	}{
		{"late record", false, true}, {"new session first message", true, true}, {"no record within three seconds", true, false},
	} {
		t.Run(c.name, func(t *testing.T) {
			t.Parallel()
			onEsc := `"$(printf '\033')") cat "$d/1"`
			if c.writes {
				onEsc += `; sleep 1; printf '%s\n' '` + strings.TrimSpace(handbackUser("late", words)) + `' >> "$FAKE_ATTACH_TRANSCRIPT"`
			}
			f := newFixture(t, setup{status: "busy", state: "working", opts: keyScreens(t,
				"❯ "+words+"\n✶ Pouncing…\n"+inputScreen+workingFooter, onEsc+` ;;`, handbackInput(words))})
			if c.first {
				if err := os.Remove(f.transcript); err != nil {
					t.Fatal(err)
				}
			}
			if res := f.interrupt(t); (res.Handback != nil) != c.writes || res.Handback != nil && res.Handback.Text != words {
				t.Fatalf("handback = %+v, want offer = %t", res.Handback, c.writes)
			}
			if !slices.Contains(f.openTerm(t, "term").Lines, "❯ "+words) {
				t.Fatal("interrupted text did not stay in the input box")
			}
		})
	}
}

func handbackImageRecord(uuid, text string, images ...[]byte) string {
	blocks := []string{fmt.Sprintf(`{"type":"text","text":%q}`, text)}
	for _, im := range images {
		blocks = append(blocks, fmt.Sprintf(`{"type":"image","source":{"type":"base64","media_type":"image/png","data":%q}}`, base64.StdEncoding.EncodeToString(im)))
	}
	return fmt.Sprintf(`{"type":"user","uuid":%q,"message":{"role":"user","content":[%s]}}`+"\n", uuid, strings.Join(blocks, ","))
}

func TestInterruptOffersOriginalImages(t *testing.T) {
	t.Parallel()
	const words = "写这两张图的颜色"
	for _, c := range []struct {
		name, text string
		images     [][]byte
		want       bool
	}{
		{"with image prefix in record", "[Image #1] [Image #2] " + words, [][]byte{[]byte("png1"), []byte("png2")}, true},
		{"without image prefix in record", words, [][]byte{[]byte("png1"), []byte("png2")}, true},
		{"missing original", words, [][]byte{[]byte("png1"), nil}, false},
		{"over total limit", words, [][]byte{make([]byte, 6<<20), make([]byte, 6<<20)}, false},
	} {
		t.Run(c.name, func(t *testing.T) {
			t.Parallel()
			const shown = "[Image #1]  [Image #2]   " + words
			f := newFixture(t, setup{status: "busy", state: "working", opts: keyScreens(t,
				"❯ "+shown+"\n  ⎿  [Image #1]\n\n✶ Pouncing…\n"+inputScreen+workingFooter,
				`"$(printf '\033')") cat "$d/1" ;;`, handbackInput(shown))})
			f.appendTranscript(t, handbackImageRecord("with-images", c.text, c.images...))
			res := f.interrupt(t)
			if (res.Handback != nil) != c.want || res.Restored != "" {
				t.Fatalf("handback = %+v, want offer = %t", res.Handback, c.want)
			}
			if c.want {
				want := []protocol.HandbackImage{{ID: "usr-with-images.0", MediaType: "image/png"}, {ID: "usr-with-images.1", MediaType: "image/png"}}
				if res.Handback.Text != words || !slices.Equal(res.Handback.Images, want) {
					t.Fatalf("handback = %+v, want %q with %+v", res.Handback, words, want)
				}
			}
			if got := f.keyLog(); got != "\x1b" {
				t.Fatalf("keys = %q, want only Esc", got)
			}
		})
	}
}

func TestInterruptDoesNotOfferQueuedOrHiddenText(t *testing.T) {
	t.Parallel()
	for _, c := range []struct {
		name, before, after, text, notice string
	}{
		{"queued", "❯ 原话\n\n❯ 排队第二条\n  ⎿  Queued · ctrl+x ctrl+s to send now\n\n✶ Pouncing…\n",
			"❯ 原话\n  ⎿  Interrupted · What should Claude do instead?\n\n❯ 排队第二条\n\n✶ Osmosing…\n" + inputScreen + workingFooter, "原话", ""},
		{"hidden first line", "", "─── ↑ 16 more ───\n  中间一行\n  原话\n────────", strings.Repeat("很长的一行\n", 16) + "中间一行\n原话", "原话太长，留在电脑输入框里"},
	} {
		t.Run(c.name, func(t *testing.T) {
			t.Parallel()
			onEsc := `"$(printf '\033')") cat "$d/1"`
			if c.name == "queued" {
				onEsc += `; printf '%s\n' '{"type":"user","uuid":"queued","parentUuid":"current","message":{"role":"user","content":"排队第二条"}}' >> "$FAKE_ATTACH_TRANSCRIPT"`
			}
			f := newFixture(t, setup{status: "busy", state: "working", opts: keyScreens(t,
				c.before+inputScreen+workingFooter, onEsc+` ;;`, c.after)})
			f.appendTranscript(t, handbackUser("current", c.text))
			if c.name == "queued" {
				f.appendTranscript(t, `{"type":"queue-operation","operation":"enqueue","content":"排队第二条"}`+"\n")
			}
			if res := f.interrupt(t); res.Handback != nil || res.Notice != c.notice {
				t.Fatalf("interrupt = %+v, want notice %q and no handback", res, c.notice)
			}
			if got := f.keyLog(); got != "\x1b" {
				t.Fatalf("keys = %q, want only Esc", got)
			}
			if c.name == "queued" {
				if opened := f.openChat(t, "two", ""); !slices.ContainsFunc(opened.Items, func(it protocol.ChatItem) bool {
					return it.UUID == "queued" && it.Text == "排队第二条" && !it.Queued
				}) {
					t.Fatal("the queued message did not stay in chat and start its own turn")
				}
			}
		})
	}
}

func (f *fixture) handbackResult(t *testing.T, id, claim string, query bool) protocol.ChatHandbackResponse {
	t.Helper()
	return response[protocol.ChatHandbackResponse](t, f.ok(t, claim, protocol.MethodChatHandback,
		protocol.ChatHandbackRequest{SessionID: shortID, ID: id, Claim: claim, Query: query}))
}

func (f *fixture) offer(t *testing.T, uuid, text string) protocol.Handback {
	t.Helper()
	f.appendTranscript(t, handbackUser(uuid, text))
	return f.offered(t)
}

func (f *fixture) offered(t *testing.T) protocol.Handback {
	t.Helper()
	r := f.interrupt(t)
	if r.Handback == nil {
		t.Fatalf("no offer; response = %+v", r)
	}
	return *r.Handback
}

func (f *fixture) openChat(t *testing.T, client, agentID string) protocol.ChatOpenResponse {
	t.Helper()
	return response[protocol.ChatOpenResponse](t, f.ok(t, client, protocol.MethodChatOpen, protocol.ChatOpenRequest{SessionID: shortID, AgentID: agentID}))
}

func (f *fixture) computerKey(t *testing.T) {
	t.Helper()
	f.ok(t, "term", protocol.MethodTermKey, protocol.TermKeyRequest{SessionID: shortID, Key: "1"})
}

func handbackScreenFixture(t *testing.T, shown, clear string, next ...string) *fixture {
	t.Helper()
	return newFixture(t, setup{status: "busy", state: "working", opts: keyScreens(t, inputScreen+workingFooter,
		`"$(printf '\033')") cat "$d/1" ;; "$(printf '\003')") cat "$d/2" ;; 1) cat "$d/3" ;;`,
		append([]string{handbackInput(shown), clear}, next...)...)})
}

func TestHandbackPendingQueryLeavesInput(t *testing.T) {
	t.Parallel()
	f := handbackScreenFixture(t, "原话", inputScreen)
	p := f.offer(t, "p1", "原话")
	if got := f.handbackResult(t, p.ID, "one", true); got.Result != protocol.HandbackPending || f.keyLog() != "\x1b" {
		t.Fatalf("query = %+v, keys = %q", got, f.keyLog())
	}
}

func TestHandbackLateClear(t *testing.T) {
	t.Parallel()
	for _, next := range []string{"retry", "query", "send", "send after resend", "stopped", "replacement", "new record"} {
		t.Run(next, func(t *testing.T) {
			t.Parallel()
			f := newFixture(t, setup{status: "busy", state: "working", opts: keyScreens(t, inputScreen+workingFooter,
				`"$(printf '\033')") cat "$d/1" ;; "$(printf '\003')") sleep 1.3; cat "$d/2" ;; "$(printf '\r')") printf '%s\n' '`+strings.TrimSpace(handbackUser("p2", "继续"))+`' >> "$FAKE_ATTACH_TRANSCRIPT" ;;`, handbackInput("原话"), inputScreen)})
			p := f.offer(t, "p1", "原话")
			r := f.call(t, "one", protocol.MethodChatHandback, protocol.ChatHandbackRequest{SessionID: shortID, ID: p.ID, Claim: "one"})
			if r.Error == nil || r.Error.Code != protocol.CodeNotDelivered {
				t.Fatalf("first claim = %+v", r)
			}
			f.waitTermLine(t, "❯ ")
			want := protocol.HandbackTaken
			switch next {
			case "retry":
				if got := f.handbackResult(t, p.ID, "two", false); got.Result != protocol.HandbackPending {
					t.Errorf("other claim = %+v", got)
				}
			case "send", "send after resend":
				if next == "send after resend" {
					f.appendTranscript(t, handbackUser("desktop", "原话"))
					want = protocol.HandbackVoid
				}
				f.ok(t, "two", protocol.MethodChatSend, protocol.ChatSendRequest{SessionID: shortID, Text: "继续"})
			case "stopped":
				f.setAgents(t, "idle", "done", "null")
			case "replacement":
				f.writeAgents(t, "agents.json", f.agent(shortID, "replacement", "idle", "done", "7"))
				want = protocol.HandbackVoid
			case "new record":
				f.appendTranscript(t, handbackUser("p2", "电脑重发"))
				want = protocol.HandbackVoid
			}
			if next == "send" || next == "stopped" {
				if got := f.handbackResult(t, p.ID, "two", true); got.Result != protocol.HandbackPending {
					t.Errorf("other claimant = %+v", got)
				}
			}
			if next == "new record" || next == "replacement" {
				if got := f.handbackResult(t, p.ID, "one", true); got.Result != protocol.HandbackPending {
					t.Errorf("uncertain query = %+v", got)
				}
			}
			if got := f.handbackResult(t, p.ID, "one", next == "query"); got.Result != want || strings.Count(f.keyLog(), "\x03") != 1 {
				t.Fatalf("claim = %+v, keys = %q", got, f.keyLog())
			}
		})
	}
}

func TestHandbackUnrecognizedFrame(t *testing.T) {
	t.Parallel()
	f := handbackScreenFixture(t, "原话", inputScreen, "────────")
	p := f.offer(t, "p1", "原话")
	f.openTerm(t, "term")
	f.computerKey(t)
	f.waitTermLine(t, "────────")
	r := f.call(t, "one", protocol.MethodChatHandback, protocol.ChatHandbackRequest{SessionID: shortID, ID: p.ID, Claim: "one"})
	if r.Error == nil || r.Error.Message != "暂时无法确认电脑上的画面，操作没有完成" || f.handbackResult(t, p.ID, "one", true).Result != protocol.HandbackPending || strings.Contains(f.keyLog(), "\x03") {
		t.Fatalf("response=%+v keys=%q", r, f.keyLog())
	}
}

const handbackNotification = `{"type":"user","uuid":"notice","parentUuid":"p1","origin":{"kind":"task-notification"},"message":{"role":"user","content":"<task-notification>\n<status>completed</status>\n<summary>后台通知</summary>\n</task-notification>"}}` + "\n"

func TestHandbackStoppedKeepsLaterItems(t *testing.T) {
	t.Parallel()
	var opts chat.Options
	f := newFixture(t, setup{status: "busy", state: "working", opts: func(o *chat.Options) {
		keyScreens(t, inputScreen+workingFooter, `"$(printf '\033')") cat "$d/1" ;;`, handbackInput("原话"))(o)
		o.HandbacksFile = filepath.Join(t.TempDir(), "handbacks.json")
		opts = *o
	}})
	p := f.offer(t, "p1", "原话")
	f.appendTranscript(t, handbackNotification)
	before := f.openChat(t, "one", "")
	items := before.Items
	if len(items) < 2 || items[len(items)-2].UUID != "p1" || items[len(items)-1].Text != "后台通知" {
		t.Fatalf("missing original or notice: %+v", items)
	}
	f.setAgents(t, "idle", "done", "null")
	if got := f.handbackResult(t, p.ID, "one", false); got.Result != protocol.HandbackTaken {
		t.Fatal(got)
	}
	ev := response[protocol.ChatItemsEvent](t, f.nextEvent(t, protocol.EventChatItems, 3*time.Second).Body)
	if len(ev.Items) != 1 || ev.Items[0].Seq != items[len(items)-2].Seq || ev.Items[0].Kind != protocol.ItemRemoved {
		t.Fatalf("removed = %+v", ev.Items)
	}
	f.ok(t, "one", protocol.MethodChatClose, protocol.ChatCloseRequest{SessionID: shortID, SubID: before.SubID})
	checkChat := func() {
		after := f.openChat(t, "two", "").Items
		if len(after) == 0 || slices.ContainsFunc(after, func(it protocol.ChatItem) bool { return it.UUID == "p1" }) || after[len(after)-1].Text != "后台通知" {
			t.Fatalf("reopened = %+v", after)
		}
	}
	checkChat()
	f.h.Close()
	f.h = chat.New(opts)
	t.Cleanup(f.h.Close)
	checkChat()
}

func TestHandbackClearWriteOutlivesDeadline(t *testing.T) {
	if runtime.GOOS != "darwin" {
		t.Skip("requires the Darwin raw PTY input queue size")
	}
	t.Parallel()
	gate := filepath.Join(t.TempDir(), "read")
	f := newFixture(t, setup{status: "busy", state: "working", opts: keyScreens(t, inputScreen+workingFooter, `"$(printf '\033')") cat "$d/1";while [ ! -f '`+gate+`' ];do sleep 0.02;done;dd bs=1 count=1022 of=/dev/null 2>/dev/null ;; "$(printf '\003')") cat "$d/2" ;;`, handbackInput("原话"), inputScreen)})
	p := f.offer(t, "p1", "原话")
	f.openTerm(t, "term")
	fillHandbackInputQueue(t, f)
	r := f.call(t, "one", protocol.MethodChatHandback, protocol.ChatHandbackRequest{SessionID: shortID, ID: p.ID, Claim: "one"})
	if r.Error == nil || r.Error.Message != "操作超时，请稍后重试" {
		t.Fatalf("write did not time out: %+v", r)
	}
	if err := os.WriteFile(gate, nil, 0600); err != nil {
		t.Fatal(err)
	}
	f.waitTermLine(t, "❯ ")
	if got := f.handbackResult(t, p.ID, "one", false); got.Result != protocol.HandbackTaken || strings.Count(f.keyLog(), "\x03") != 1 {
		t.Fatalf("claim=%+v keys=%q", got, f.keyLog())
	}
}

// Darwin accepts 1022 raw input bytes before the next master write blocks.
func fillHandbackInputQueue(t *testing.T, f *fixture) {
	t.Helper()
	ctx, cancel := context.WithTimeout(context.Background(), 5*time.Second)
	defer cancel()
	key := req("key", "term", protocol.MethodTermKey, protocol.TermKeyRequest{SessionID: shortID, Key: "1"})
	for range 1022 {
		if r := f.h.Handle(ctx, key); r.Error != nil {
			t.Fatal(r.Error)
		}
	}
}

func TestHandbackClosedWriteKeepsClaim(t *testing.T) {
	if runtime.GOOS != "darwin" {
		t.Skip("requires the Darwin raw PTY input queue size")
	}
	t.Parallel()
	path := filepath.Join(t.TempDir(), "handbacks.json")
	f := newFixture(t, setup{status: "busy", state: "working", opts: func(o *chat.Options) {
		// Exit with Ctrl+C waiting on the full PTY input queue.
		keyScreens(t, inputScreen+workingFooter, `"$(printf '\033')") cat "$d/1"; while ! grep -q '"clearClaim":"one"' '`+path+`'; do sleep 0.02; done; sleep 0.3; (trap '' HUP; sleep 1) & exit 0 ;;`, handbackInput("原话"))(o)
		o.HandbacksFile = path
	}})
	p := f.offer(t, "p1", "原话")
	f.openTerm(t, "term")
	fillHandbackInputQueue(t, f)
	r := f.call(t, "one", protocol.MethodChatHandback, protocol.ChatHandbackRequest{SessionID: shortID, ID: p.ID, Claim: "one"})
	// Closing the slave wakes both the process waiter (ErrClosed) and the PTY writer.
	// Either error can reach SendIf first; neither proves the key was not sent.
	if r.Error == nil || r.Error.Code != protocol.CodeInternal || (r.Error.Message != "电脑上的会话接入断开了，请重试" && r.Error.Message != "目标机内部出错，请稍后重试") {
		t.Fatalf("expected disconnect during write: %+v", r)
	}
	t.Logf("blocked write on disconnect: %v", r.Error)
	data, err := os.ReadFile(path)
	if err != nil {
		t.Fatal(err)
	}
	if !strings.Contains(string(data), `"clearClaim":"one"`) {
		t.Fatal("disconnected write released the claim")
	}
}

func TestHandbackQueryDuringConfirm(t *testing.T) {
	t.Parallel()
	f := newFixture(t, setup{status: "busy", state: "working", opts: keyScreens(t, inputScreen+workingFooter,
		`"$(printf '\033')") cat "$d/1" ;; "$(printf '\003')") sleep 0.65; cat "$d/2" ;;`, handbackInput("原话"), inputScreen)})
	p := f.offer(t, "p1", "原话")
	body := protocol.ChatHandbackRequest{SessionID: shortID, ID: p.ID, Claim: "one"}
	done := make(chan protocol.Envelope, 1)
	go func() {
		done <- f.h.Handle(context.Background(), req("confirm", "one", protocol.MethodChatHandback, body))
	}()
	f.waitKeys(t, "\x03")
	got := f.handbackResult(t, p.ID, "one", true)
	if r := <-done; r.Error != nil || got.Result != protocol.HandbackTaken {
		t.Fatalf("confirm = %+v, query = %+v", r, got)
	}
}

func TestHandbackStoppedAfterResend(t *testing.T) {
	t.Parallel()
	f := handbackScreenFixture(t, "原话", inputScreen)
	p := f.offer(t, "p1", "原话")
	f.appendTranscript(t, handbackUser("p2", "原话"))
	f.setAgents(t, "idle", "done", "null")
	if got := f.handbackResult(t, p.ID, "one", false); got.Result != protocol.HandbackVoid || f.keyLog() != "\x1b" {
		t.Fatalf("claim = %+v, keys = %q", got, f.keyLog())
	}
}

func TestHalfInputFrame(t *testing.T) {
	t.Parallel()
	for _, op := range []string{"claim", "send"} {
		for _, complete := range []bool{false, true} {
			t.Run(fmt.Sprintf("%s/complete=%t", op, complete), func(t *testing.T) {
				t.Parallel()
				draw := `cat "$d/2"`
				var resume *os.File
				if complete {
					gate := filepath.Join(t.TempDir(), "resume")
					if err := syscall.Mkfifo(gate, 0600); err != nil {
						t.Fatal(err)
					}
					var err error
					resume, err = os.OpenFile(gate, os.O_RDWR, 0)
					if err != nil {
						t.Fatal(err)
					}
					t.Cleanup(func() { resume.Close() })
					// Start the recovery delay only after the agent has observed the half frame.
					draw += `; read -r ready < '` + gate + `'; sleep 0.3; cat "$d/1"`
				}
				f := newFixture(t, setup{status: "busy", state: "working", attachEnv: []string{"half="}, opts: keyScreens(t, inputScreen+workingFooter,
					`"$(printf '\033')") cat "$d/1" ;; 1) if [ -z "$half" ]; then half=1; `+draw+`; fi ;; "$(printf '\003')") cat "$d/3" ;; "$(printf '\r')") printf '%s\n' '`+strings.TrimSpace(handbackUser("p2", "继续"))+`' >> "$FAKE_ATTACH_TRANSCRIPT" ;;`, handbackInput("原话"), strings.TrimSuffix(handbackInput("原话"), "\n────────"), inputScreen)})
				p := f.offer(t, "p1", "原话")
				f.openTerm(t, "term")
				f.computerKey(t)
				for end := time.Now().Add(3 * time.Second); ; {
					e := f.nextEvent(t, protocol.EventTermScreen, time.Until(end))
					screen := response[protocol.TermScreen](t, e.Body)
					if screen.Lines[0] == "────────" && screen.Lines[1] == "❯\u00a0原话" && screen.Lines[2] == "" {
						break
					}
				}
				if complete {
					if _, err := resume.WriteString("ready\n"); err != nil {
						t.Fatal(err)
					}
				}
				var r protocol.Envelope
				if op == "send" {
					r = f.call(t, "two", protocol.MethodChatSend, protocol.ChatSendRequest{SessionID: shortID, Text: "继续"})
				} else {
					r = f.call(t, "one", protocol.MethodChatHandback, protocol.ChatHandbackRequest{SessionID: shortID, ID: p.ID, Claim: "one"})
				}
				if complete {
					if r.Error != nil || !strings.Contains(f.keyLog(), "\x03") {
						t.Fatalf("response = %+v, keys = %q", r, f.keyLog())
					}
				} else if r.Error == nil || r.Error.Message != "暂时无法确认电脑上的画面，操作没有完成" || f.keyLog() != "\x1b1" || f.handbackResult(t, p.ID, "one", true).Result != protocol.HandbackPending {
					t.Fatalf("response = %+v, keys = %q", r, f.keyLog())
				}
			})
		}
	}
}

func TestHandbackChecksAfterCooldown(t *testing.T) {
	t.Parallel()
	for name, change := range map[string]string{"record": `printf '%s\n' '` + strings.TrimSpace(handbackUser("p2", "新消息")) + `' >> "$FAKE_ATTACH_TRANSCRIPT"`, "input": `cat "$d/2"`} {
		t.Run(name, func(t *testing.T) {
			t.Parallel()
			f := newFixture(t, setup{status: "busy", state: "working", opts: keyScreens(t, inputScreen+workingFooter,
				`"$(printf '\033')") cat "$d/1" ;; "$(printf '\003')") sleep 1.7; `+change+` ;;`, handbackInput("原话"), handbackInput("电脑编辑"))})
			p := f.offer(t, "p1", "原话")
			r := f.call(t, "one", protocol.MethodChatHandback, protocol.ChatHandbackRequest{SessionID: shortID, ID: p.ID, Claim: "one"})
			if r.Error == nil {
				t.Fatal("first clear unexpectedly succeeded")
			}
			want := protocol.ChatHandbackResponse{Result: protocol.HandbackVoid}
			if name == "input" {
				want = protocol.ChatHandbackResponse{Result: protocol.HandbackTaken, Notice: "没能清空电脑上的输入框"}
			}
			if got := f.handbackResult(t, p.ID, "one", false); got != want || strings.Count(f.keyLog(), "\x03") != 1 {
				t.Fatalf("claim = %+v, want %+v, keys = %q", got, want, f.keyLog())
			}
		})
	}
}

func TestHandbackPendingConfirm(t *testing.T) {
	t.Parallel()
	f := handbackScreenFixture(t, "原话", inputScreen)
	p := f.offer(t, "p1", "原话")
	f.openChat(t, "one", "")
	if got := f.handbackResult(t, p.ID, "one", false); got.Result != protocol.HandbackTaken || got.Notice != "" {
		t.Fatalf("confirm = %+v", got)
	}
	if keys := strings.ReplaceAll(f.keyLog(), "\f", ""); keys != "\x1b\x03" || !slices.Contains(f.openTerm(t, "term").Lines, "❯ ") {
		t.Fatalf("keys = %q; input should be empty after one Ctrl+C", keys)
	}
	f.nextItems(t, func(it protocol.ChatItem) bool { return it.Seq == 61 && it.Kind == protocol.ItemRemoved })
	if r := f.openChat(t, "two", ""); slices.ContainsFunc(r.Items, func(it protocol.ChatItem) bool { return it.Text == "原话" }) {
		t.Fatal("removed message is still in the opened chat")
	}
	for _, c := range []struct {
		name  string
		claim string
		query bool
		want  protocol.HandbackResult
	}{
		{"taken confirm same claim", "one", false, protocol.HandbackTaken},
		{"taken query same claim", "one", true, protocol.HandbackTaken},
		{"taken confirm other claim", "two", false, protocol.HandbackVoid},
		{"taken query other claim", "two", true, protocol.HandbackVoid},
	} {
		t.Run(c.name, func(t *testing.T) {
			if got := f.handbackResult(t, p.ID, c.claim, c.query); got.Result != c.want {
				t.Fatalf("result = %+v, want %s", got, c.want)
			}
		})
	}
}

func TestHandbackConfirmSurvivesLostResponse(t *testing.T) {
	t.Parallel()
	f := newFixture(t, setup{status: "busy", state: "working", opts: keyScreens(t, inputScreen+workingFooter,
		`"$(printf '\033')") cat "$d/1" ;; "$(printf '\003')") sleep 0.2; cat "$d/2" ;;`,
		handbackInput("原话"), inputScreen)})
	p := f.offer(t, "p1", "原话")
	ctx, cancel := context.WithTimeout(context.Background(), 4*time.Second)
	defer cancel()
	done := make(chan protocol.Envelope, 1)
	go func() {
		done <- f.h.Handle(ctx, req("confirm", "one", protocol.MethodChatHandback,
			protocol.ChatHandbackRequest{SessionID: shortID, ID: p.ID, Claim: "one"}))
	}()
	if !waitLoggedKey(ctx, f.keys, "\x03") {
		t.Fatal("confirmation did not send Ctrl+C")
	}
	cancel()
	<-done
	if got := f.handbackResult(t, p.ID, "one", true); got.Result != protocol.HandbackTaken || f.keyLog() != "\x1b\x03" {
		t.Fatalf("query after disconnect = %+v, keys = %q", got, f.keyLog())
	}
}

func (f *fixture) nextItems(t *testing.T, match func(protocol.ChatItem) bool) {
	t.Helper()
	deadline := time.Now().Add(3 * time.Second)
	for time.Now().Before(deadline) {
		e := f.nextEvent(t, protocol.EventChatItems, time.Until(deadline))
		if ev := response[protocol.ChatItemsEvent](t, e.Body); slices.ContainsFunc(ev.Items, match) {
			return
		}
	}
	t.Fatal("no matching chat.items event")
}

func TestHandbackPendingRejectsChangedInputOrTurn(t *testing.T) {
	t.Parallel()
	multi := strings.Repeat("第一行\n", 9) + "最后一行"
	for _, c := range []struct {
		name, text, shown, changed string
	}{
		{"computer edited text", "原话", "原话", "原话加字"},
		{"same line count paste", multi, "[Pasted text #2 +9 lines]", "[Pasted text #3 +9 lines]"},
		{"new record without screen change", "原话", "原话", ""},
	} {
		t.Run(c.name, func(t *testing.T) {
			t.Parallel()
			f := handbackScreenFixture(t, c.shown, inputScreen, handbackInput(c.changed))
			p := f.offer(t, "p1", c.text)
			if c.changed != "" {
				f.openTerm(t, "term")
				f.computerKey(t)
				f.waitTermLine(t, "❯ "+c.changed)
			} else {
				f.appendTranscript(t, `{"type":"user","uuid":"p2","parentUuid":"p1","message":{"role":"user","content":"新话"}}`+"\n")
			}
			if got := f.handbackResult(t, p.ID, "one", false); got.Result != protocol.HandbackVoid {
				t.Fatalf("pending confirm = %+v, want void", got)
			}
			for _, cell := range []struct {
				name  string
				query bool
			}{{"void confirm", false}, {"void query", true}} {
				t.Run(cell.name, func(t *testing.T) {
					if got := f.handbackResult(t, p.ID, "one", cell.query); got.Result != protocol.HandbackVoid {
						t.Fatalf("void status = %+v", got)
					}
				})
			}
			if strings.Contains(f.keyLog(), "\x03") || !slices.ContainsFunc(f.openChat(t, "one", "").Items, func(it protocol.ChatItem) bool { return it.Text == c.text }) {
				t.Fatal("mismatched confirm cleared the input or removed the message")
			}
		})
	}
}

func (f *fixture) waitTermLine(t *testing.T, want string) {
	t.Helper()
	for end := time.Now().Add(3 * time.Second); time.Now().Before(end); time.Sleep(20 * time.Millisecond) {
		if slices.Contains(f.openTerm(t, "term").Lines, want) {
			return
		}
	}
	t.Fatalf("terminal never drew %q", want)
}

func TestHandbackClearOutcomes(t *testing.T) {
	t.Parallel()
	for _, c := range []struct {
		name, clear string
	}{
		{"unchanged", handbackInput("原话")},
		{"only partially cleared", handbackInput("原")},
		{"unreliable before confirm", "\x1b[?2026h\x1b[9999;1Hbad\x1b[?2026l"},
	} {
		t.Run(c.name, func(t *testing.T) {
			t.Parallel()
			f := handbackScreenFixture(t, "原话", c.clear, c.clear)
			p := f.offer(t, "p1", "原话")
			if c.name == "unreliable before confirm" {
				f.openTerm(t, "term")
				f.computerKey(t)
			}
			r := f.call(t, "one", protocol.MethodChatHandback, protocol.ChatHandbackRequest{SessionID: shortID, ID: p.ID, Claim: "one"})
			switch c.name {
			case "only partially cleared":
				if r.Error != nil {
					t.Fatal(r.Error)
				}
				if got := response[protocol.ChatHandbackResponse](t, r.Body); got.Result != protocol.HandbackTaken || got.Notice != "没能清空电脑上的输入框" {
					t.Fatalf("partially cleared confirm = %+v", got)
				}
			case "unchanged", "unreliable before confirm":
				want := "电脑输入框没能清空，原话还在那里"
				if c.name == "unreliable before confirm" {
					want = "暂时无法确认电脑上的画面，操作没有完成"
				}
				if r.Error == nil || r.Error.Code != protocol.CodeNotDelivered || r.Error.Message != want {
					t.Fatalf("confirm error = %+v, want %q", r.Error, want)
				}
				if got := f.handbackResult(t, p.ID, "one", true); got.Result != protocol.HandbackPending {
					t.Fatalf("query = %+v, want pending", got)
				}
			}
			wantKeys := 1
			if c.name == "unreliable before confirm" {
				wantKeys = 0
			}
			if got := strings.Count(f.keyLog(), "\x03"); got != wantKeys || strings.Contains(f.keyLog(), "\x15") {
				t.Fatalf("keys = %q, want %d Ctrl+C and no Ctrl+U", f.keyLog(), wantKeys)
			}
		})
	}
}

func TestHandbackMissingIDChecksPrefix(t *testing.T) {
	t.Parallel()
	var opts chat.Options
	f := newFixture(t, setup{status: "busy", state: "working", opts: func(o *chat.Options) {
		keyScreens(t, inputScreen+workingFooter, `"$(printf '\033')") cat "$d/1" ;;`, handbackInput("原话"))(o)
		o.HandbacksFile = filepath.Join(t.TempDir(), "handbacks.json")
		opts = *o
	}})
	p := f.offer(t, "p1", "原话")
	f.h.Close()
	h := chat.New(opts)
	t.Cleanup(h.Close)
	for id, want := range map[string]protocol.HandbackResult{strings.TrimSuffix(p.ID, "1") + "0": protocol.HandbackVoid, "foreign-1": protocol.HandbackUnknown} {
		for _, query := range []bool{false, true} {
			r := h.Handle(context.Background(), req("old-id", "one", protocol.MethodChatHandback,
				protocol.ChatHandbackRequest{SessionID: shortID, ID: id, Claim: "one", Query: query}))
			if r.Error != nil || response[protocol.ChatHandbackResponse](t, r.Body).Result != want {
				t.Fatalf("%s: new Handler got %s, error %+v", id, r.Body, r.Error)
			}
		}
	}
	if len(fakeclaude.Calls(t, f.claudeLog)) != 2 {
		t.Fatal("old id should not require reading a session")
	}
}

func TestHandbackRestart(t *testing.T) {
	t.Parallel()
	for _, mode := range []string{"pending", "reserved before key", "reserved and cleared", "write failure", "left after send", "missing session", "newer user"} {
		t.Run(mode, func(t *testing.T) {
			t.Parallel()
			var opts chat.Options
			path := filepath.Join(t.TempDir(), "handbacks.json")
			keys := `"$(printf '\033')") cat "$d/1" ;; "$(printf '\003')") cat "$d/2" ;; "$(printf '\r')") printf '%s\n' '{"type":"user","uuid":"next","parentUuid":"p1","message":{"role":"user","content":"继续"}}' >> "$FAKE_ATTACH_TRANSCRIPT" ;;`
			if mode == "left after send" {
				// Capture exactly what a restart could read at the first clearing key.
				keys = strings.Replace(keys, `cat "$d/2"`, `cp '`+path+`' '`+path+`.at-clear'; cat "$d/2"`, 1)
			}
			shown := "原话"
			if mode == "pending" {
				shown = "[Image #1] 原话"
			}
			f := newFixture(t, setup{status: "busy", state: "working", opts: func(o *chat.Options) {
				keyScreens(t, inputScreen+workingFooter, keys, handbackInput(shown), inputScreen)(o)
				o.HandbacksFile = path
				opts = *o
			}})
			restart := func(screen string) {
				f.h.Close()
				keyScreens(t, screen, keys, handbackInput(shown), inputScreen)(&opts)
				f.h = chat.New(opts)
				t.Cleanup(f.h.Close)
			}
			var p protocol.Handback
			if mode == "pending" {
				f.appendTranscript(t, handbackImageRecord("p1", "原话", []byte("original PNG")))
				p = f.offered(t)
				data, err := os.ReadFile(path)
				if err != nil || strings.Contains(string(data), base64.StdEncoding.EncodeToString([]byte("original PNG"))) {
					t.Fatalf("image bytes saved or file unreadable: %v", err)
				}
				f.appendTranscript(t, handbackNotification)
			} else {
				p = f.offer(t, "p1", "原话")
			}
			screen := handbackInput(shown)
			winner := "one"
			switch mode {
			case "reserved before key", "reserved and cleared":
				if !chat.RecordHandbackClaim(f.h, shortID, p.ID, winner) {
					t.Fatal("reservation failed")
				}
				if mode == "reserved and cleared" {
					screen = inputScreen
				}
			case "write failure":
				if err := os.Mkdir(path+".tmp", 0700); err != nil {
					t.Fatal(err)
				}
				if got := f.handbackResult(t, p.ID, winner, false); got.Result != protocol.HandbackPending || f.keyLog() != "\x1b" {
					t.Fatalf("claim = %+v, keys = %q", got, f.keyLog())
				}
				if err := os.Remove(path + ".tmp"); err != nil {
					t.Fatal(err)
				}
				winner = "two"
			case "left after send":
				f.ok(t, "two", protocol.MethodChatSend, protocol.ChatSendRequest{SessionID: shortID, Text: "继续"})
				screen = inputScreen
				opts.HandbacksFile = path + ".at-clear"
			case "missing session":
				f.writeAgents(t, "agents.json")
			case "newer user":
				f.appendTranscript(t, handbackUser("p2", "电脑重发"))
			}
			restart(screen)
			if mode != "missing session" {
				offers := f.openChat(t, "open", "").Handbacks
				if len(offers) != 1 || offers[0].ID != p.ID || offers[0].Text != p.Text || !slices.Equal(offers[0].Images, p.Images) {
					t.Fatalf("offers = %+v", offers)
				}
			}
			if mode == "pending" {
				im := response[protocol.ChatImageResponse](t, f.ok(t, "one", protocol.MethodChatImage, protocol.ChatImageRequest{SessionID: shortID, ID: p.Images[0].ID}))
				if string(im.Data) != "original PNG" {
					t.Fatal("original image not recovered from transcript")
				}
			}
			if mode == "reserved before key" || mode == "reserved and cleared" {
				for _, query := range []bool{true, false} {
					if got := f.handbackResult(t, p.ID, "other", query); got.Result != protocol.HandbackVoid {
						t.Fatalf("foreign claim after restart (query %t): %+v", query, got)
					}
				}
			}
			before := strings.Count(f.keyLog(), "\x03")
			want := protocol.HandbackTaken
			if mode == "newer user" {
				want = protocol.HandbackVoid
			}
			if got := f.handbackResult(t, p.ID, winner, false); got.Result != want {
				t.Fatal(got)
			}
			keysSent := 0
			if mode == "pending" || mode == "reserved before key" || mode == "write failure" {
				keysSent = 1
			}
			if strings.Count(f.keyLog(), "\x03") != before+keysSent {
				t.Fatalf("keys = %q", f.keyLog())
			}
			restart(inputScreen)
			if got := f.handbackResult(t, p.ID, winner, false); got.Result != want {
				t.Fatal(got)
			}
			if got := f.handbackResult(t, p.ID, "other", false); got.Result != protocol.HandbackVoid {
				t.Fatal(got)
			}
		})
	}
}

func TestHandbackStoppedSession(t *testing.T) {
	t.Parallel()
	for _, c := range []struct {
		name  string
		query bool
	}{{"left confirm", false}, {"left query", true}} {
		t.Run(c.name, func(t *testing.T) {
			t.Parallel()
			f := handbackScreenFixture(t, "原话", inputScreen)
			p := f.offer(t, "p1", "原话")
			f.setAgents(t, "idle", "done", "null")
			if got := f.handbackResult(t, p.ID, "one", c.query); got.Result != protocol.HandbackTaken || f.keyLog() != "\x1b" {
				t.Fatalf("left claim = %+v, keys = %q", got, f.keyLog())
			}
			r := f.openChat(t, "one", "")
			hasMsg := slices.ContainsFunc(r.Items, func(it protocol.ChatItem) bool { return it.UUID == "p1" })
			if hasMsg != c.query {
				t.Fatalf("chat.open has p1 = %t, want %t (only a confirmation rewinds)", hasMsg, c.query)
			}
		})
	}
}

func TestHandbackSendClearsOriginalOrVoidsChangedInput(t *testing.T) {
	t.Parallel()
	const enter = `"$(printf '\r')") printf '%s\n' '{"type":"user","uuid":"next","parentUuid":"p1","message":{"role":"user","content":"继续"}}' >> "$FAKE_ATTACH_TRANSCRIPT" ;;`
	for _, c := range []struct {
		name, clear string
		changed     bool
		want        protocol.HandbackResult
	}{
		{"another device sends before confirmation", inputScreen, false, protocol.HandbackTaken},
		{"computer edited before send", inputScreen, true, protocol.HandbackVoid},
		{"send failed to clear original", handbackInput("原话"), false, protocol.HandbackPending},
	} {
		t.Run(c.name, func(t *testing.T) {
			t.Parallel()
			var opts chat.Options
			f := newFixture(t, setup{status: "busy", state: "working", opts: func(o *chat.Options) {
				keyScreens(t, inputScreen+workingFooter,
					`"$(printf '\033')") cat "$d/1" ;; "$(printf '\003')") cat "$d/2" ;; 1) cat "$d/3" ;; `+enter,
					handbackInput("原话"), c.clear, handbackInput("电脑编辑过"))(o)
				o.HandbacksFile = filepath.Join(t.TempDir(), "handbacks.json")
				opts = *o
			}})
			p := f.offer(t, "p1", "原话")
			if c.changed {
				f.openTerm(t, "term")
				f.computerKey(t)
				f.waitTermLine(t, "❯ 电脑编辑过")
			}
			r := f.call(t, "two", protocol.MethodChatSend, protocol.ChatSendRequest{SessionID: shortID, Text: "继续"})
			if c.want == protocol.HandbackPending {
				if r.Error == nil || r.Error.Code != protocol.CodeNotDelivered || strings.Contains(f.keyLog(), "继续") {
					t.Fatalf("failed clear returned %+v, keys = %q", r.Error, f.keyLog())
				}
				f.h.Close()
				f.h = chat.New(opts)
				t.Cleanup(f.h.Close)
			} else if r.Error != nil {
				t.Fatal(r.Error)
			}
			if got := f.handbackResult(t, p.ID, "one", c.want == protocol.HandbackPending); got.Result != c.want {
				t.Fatalf("handback = %+v, want %s", got, c.want)
			}
			if c.want == protocol.HandbackTaken {
				items := f.openChat(t, "one", "").Items
				if len(items) < 2 || items[len(items)-2].Text != "原话" || items[len(items)-1].Text != "继续" || strings.Count(f.keyLog(), "\x03") != 1 {
					t.Fatalf("send and later claim changed the transcript or typed again: %q", f.keyLog())
				}
			}
		})
	}
}

func TestHandbackSendSaveFailureKeepsInput(t *testing.T) {
	t.Parallel()
	path := filepath.Join(t.TempDir(), "handbacks.json")
	f := newFixture(t, setup{status: "busy", state: "working", opts: func(o *chat.Options) {
		keyScreens(t, inputScreen+workingFooter, `"$(printf '\033')") cat "$d/1" ;; "$(printf '\003')") cat "$d/2" ;;`, handbackInput("原话"), inputScreen)(o)
		o.HandbacksFile = path
	}})
	p := f.offer(t, "p1", "原话")
	if err := os.Mkdir(path+".tmp", 0700); err != nil {
		t.Fatal(err)
	}
	r := f.call(t, "two", protocol.MethodChatSend, protocol.ChatSendRequest{SessionID: shortID, Text: "继续"})
	if r.Error == nil || r.Error.Code != protocol.CodeInternal || f.keyLog() != "\x1b" {
		t.Fatalf("send = %+v, keys = %q", r, f.keyLog())
	}
	if err := os.Remove(path + ".tmp"); err != nil {
		t.Fatal(err)
	}
	if got := f.handbackResult(t, p.ID, "one", true); got.Result != protocol.HandbackPending {
		t.Fatalf("failed left transition = %+v", got)
	}
}

func TestHandbackRetryAfterPartialSaveFailure(t *testing.T) {
	t.Parallel()
	for _, query := range []bool{false, true} {
		t.Run(fmt.Sprintf("query=%t", query), func(t *testing.T) {
			t.Parallel()
			path := filepath.Join(t.TempDir(), "handbacks.json")
			f := newFixture(t, setup{status: "busy", state: "working", opts: func(o *chat.Options) {
				keyScreens(t, inputScreen+workingFooter, `"$(printf '\033')") cat "$d/1" ;; "$(printf '\003')") mkdir '`+path+`.tmp'; cat "$d/2" ;;`, handbackInput("原话"), handbackInput("原"))(o)
				o.HandbacksFile = path
			}})
			p := f.offer(t, "p1", "原话")
			if got := f.handbackResult(t, p.ID, "one", false); got.Result != protocol.HandbackPending {
				t.Fatalf("result during write failure = %+v", got)
			}
			if err := os.Remove(path + ".tmp"); err != nil {
				t.Fatal(err)
			}
			got := f.handbackResult(t, p.ID, "one", query)
			if got.Result != protocol.HandbackTaken || got.Notice != "没能清空电脑上的输入框" || f.keyLog() != "\x1b\x03" {
				t.Fatalf("retry = %+v, keys = %q", got, f.keyLog())
			}
		})
	}
}

func TestHandbackDueSendClearsOriginal(t *testing.T) {
	t.Parallel()
	clock := newClock(limitHit)
	screens := keyScreens(t, inputScreen+workingFooter,
		`"$(printf '\033')") cat "$d/1" ;; "$(printf '\003')") cat "$d/2" ;; "$(printf '\r')") printf '%s\n' '`+strings.TrimSpace(userLine("继续"))+`' >> "$FAKE_ATTACH_TRANSCRIPT" ;;`,
		handbackInput("原话"), inputScreen)
	f := newFixture(t, setup{status: "busy", state: "working", opts: func(o *chat.Options) {
		screens(o)
		resumeOpts(clock, "", nil)(o)
	}})
	p := f.offer(t, "p1", "原话")
	f.appendTranscript(t, limitLine(denverLimit))
	f.setResume(t, true, "继续")
	clock.set(limitResets.Add(time.Minute))
	f.waitKeys(t, "\x03\x1b[200~继续\x1b[201~\r")
	if got := f.handbackResult(t, p.ID, "one", true); got.Result != protocol.HandbackTaken {
		t.Fatalf("claim after auto-resume = %+v", got)
	}
}

func TestHandbackSendWakesStoppedSession(t *testing.T) {
	t.Parallel()
	waker := &fakeWaker{}
	f := newFixture(t, setup{status: "busy", state: "working", opts: func(o *chat.Options) {
		keyScreens(t, inputScreen+workingFooter,
			`"$(printf '\033')") cat "$d/1" ;; 1) cat "$d/2" ;; "$(printf '\r')") printf '%s\n' '`+strings.TrimSpace(userLine("继续"))+`' >> "$FAKE_ATTACH_TRANSCRIPT" ;;`,
			handbackInput("原话"), inputScreen)(o)
		o.Waker = waker
	}})
	p := f.offer(t, "p1", "原话")
	f.openTerm(t, "term")
	f.setAgents(t, "idle", "done", "null")
	waker.wake = func() error {
		f.setAgents(t, "idle", "done", "7")
		f.computerKey(t)
		f.waitTermLine(t, "❯ ")
		return nil
	}
	f.ok(t, "two", protocol.MethodChatSend, protocol.ChatSendRequest{SessionID: shortID, Text: "继续"})
	if got := f.handbackResult(t, p.ID, "one", false); got.Result != protocol.HandbackTaken || strings.Contains(f.keyLog(), "\x03") {
		t.Fatalf("claim after wake = %+v, keys = %q", got, f.keyLog())
	}
}

func TestHandbackTwoDevicesOpenAndRaceToConfirm(t *testing.T) {
	t.Parallel()
	f := handbackScreenFixture(t, "原话", inputScreen)
	p := f.offer(t, "p1", "原话")
	for _, client := range []string{"one", "two"} {
		opened := f.openChat(t, client, "")
		if len(opened.Handbacks) != 1 || opened.Handbacks[0].ID != p.ID {
			t.Fatalf("%s opened with handbacks %+v", client, opened.Handbacks)
		}
	}
	results := make(chan protocol.Envelope, 2)
	for _, client := range []string{"one", "two"} {
		go func() {
			results <- f.h.Handle(context.Background(), req(client, client, protocol.MethodChatHandback,
				protocol.ChatHandbackRequest{SessionID: shortID, ID: p.ID, Claim: client}))
		}()
	}
	var got []protocol.HandbackResult
	for range 2 {
		r := <-results
		if r.Error != nil {
			t.Fatal(r.Error)
		}
		got = append(got, response[protocol.ChatHandbackResponse](t, r.Body).Result)
	}
	slices.Sort(got)
	if !slices.Equal(got, []protocol.HandbackResult{protocol.HandbackTaken, protocol.HandbackVoid}) || strings.Count(f.keyLog(), "\x03") != 1 {
		t.Fatalf("claims = %v, keys = %q", got, f.keyLog())
	}
	if got := f.openChat(t, "three", "").Handbacks; len(got) != 0 {
		t.Fatalf("open returned taken handback %+v", got)
	}
}

func TestHandbackImagesSurviveRemovalForTenMinutes(t *testing.T) {
	t.Parallel()
	clock := newClock(time.Now())
	f := handbackScreenFixture(t, "[Image #1] 原话", inputScreen)
	chat.SetHandbackClock(f.h, clock.now)
	f.appendTranscript(t, handbackImageRecord("p1", "原话", []byte("original PNG")))
	p := f.offered(t)
	image := protocol.ChatImageRequest{SessionID: shortID, ID: p.Images[0].ID}
	if got := f.handbackResult(t, p.ID, "one", false); got.Result != protocol.HandbackTaken {
		t.Fatalf("confirm = %+v", got)
	}
	start := clock.now()
	clock.set(start.Add(10*time.Minute - time.Second))
	got := response[protocol.ChatImageResponse](t, f.ok(t, "one", protocol.MethodChatImage, image))
	if got.MediaType != "image/png" || string(got.Data) != "original PNG" {
		t.Fatalf("image after removal = %+v", got)
	}
	clock.set(start.Add(10 * time.Minute))
	if r := f.call(t, "one", protocol.MethodChatImage, image); r.Error == nil || r.Error.Code != protocol.CodeNotFound {
		t.Fatalf("expired image response = %s, error %+v", r.Body, r.Error)
	}
	if got := f.handbackResult(t, p.ID, "one", true); got.Result != protocol.HandbackTaken {
		t.Fatalf("expiry changed claim status: %+v", got)
	}
}

func TestHandbackImageStillHasSingleImageLimit(t *testing.T) {
	t.Parallel()
	f := handbackScreenFixture(t, "[Image #1] 原话", inputScreen)
	f.appendTranscript(t, handbackImageRecord("p1", "原话", make([]byte, protocol.MaxImageBytes+1)))
	p := f.offered(t)
	r := f.call(t, "one", protocol.MethodChatImage, protocol.ChatImageRequest{SessionID: shortID, ID: p.Images[0].ID})
	if r.Error == nil || r.Error.Code != protocol.CodeInvalidParams || r.Error.Message != "图片太大，超过 10 MB，设备上看不了" {
		t.Fatalf("image = %s, error %+v", r.Body, r.Error)
	}
}

func TestHandbackOpenSubagentDoesNotOffer(t *testing.T) {
	t.Parallel()
	f := handbackScreenFixture(t, "原话", inputScreen)
	f.addSubagents(t)
	f.offer(t, "p1", "原话")
	if got := f.openChat(t, "one", goAgent).Handbacks; len(got) != 0 {
		t.Fatalf("subagent open returned handbacks %+v", got)
	}
}

func handbackRounds(t *testing.T) *fixture {
	t.Helper()
	return newFixture(t, setup{status: "busy", state: "working", opts: keyScreens(t, inputScreen+workingFooter,
		`"$(printf '\033')") cat "$d/1" ;; "$(printf '\003')") cat "$d/2" ;; 1) cat "$d/0" ;; "$(printf '\r')") printf '%s\n' '`+strings.TrimSpace(userLine("继续"))+`' >> "$FAKE_ATTACH_TRANSCRIPT" ;;`,
		handbackInput("原话"), inputScreen)})
}

func (f *fixture) nextHandbackRound(t *testing.T) {
	t.Helper()
	f.computerKey(t)
	f.waitTermLine(t, strings.TrimPrefix(workingFooter, "\n"))
}

func TestHandbackOpenKeepsAllFourLeft(t *testing.T) {
	t.Parallel()
	f := handbackRounds(t)
	f.openTerm(t, "term")
	var want []string
	for i := range 4 {
		if i > 0 {
			f.nextHandbackRound(t)
		}
		p := f.offer(t, fmt.Sprintf("p%d", i), "原话")
		want = append(want, p.ID)
		f.ok(t, "two", protocol.MethodChatSend, protocol.ChatSendRequest{SessionID: shortID, Text: "继续"})
	}
	var got []string
	for _, p := range f.openChat(t, "one", "").Handbacks {
		got = append(got, p.ID)
	}
	if !slices.Equal(got, want) {
		t.Fatalf("open has %v, want %v", got, want)
	}
	for _, id := range want {
		if r := f.handbackResult(t, id, "one", false); r.Result != protocol.HandbackTaken {
			t.Fatalf("claim %s = %+v", id, r)
		}
	}
}

func TestHandbackNewOfferLeavesOlderResultsAndUnclaimed(t *testing.T) {
	t.Parallel()
	f := handbackRounds(t)
	f.openTerm(t, "term")
	old := f.offer(t, "p1", "原话")
	f.ok(t, "two", protocol.MethodChatSend, protocol.ChatSendRequest{SessionID: shortID, Text: "继续"})
	f.nextHandbackRound(t)
	second := f.offer(t, "p2", "原话")
	if got := f.handbackResult(t, second.ID, "two", false); got.Result != protocol.HandbackTaken {
		t.Fatalf("second device claim = %+v", got)
	}
	f.nextHandbackRound(t)
	third := f.offer(t, "p3", "原话")
	f.nextHandbackRound(t)
	fourth := f.offer(t, "p4", "原话")
	got := f.openChat(t, "one", "").Handbacks
	if len(got) != 2 || got[0].ID != old.ID || got[1].ID != fourth.ID {
		t.Fatalf("open returned %+v, want only oldest unclaimed and newest pending", got)
	}
	if r := f.handbackResult(t, third.ID, "one", true); r.Result != protocol.HandbackVoid {
		t.Fatalf("superseded pending = %+v", r)
	}
	if r := f.handbackResult(t, second.ID, "one", false); r.Result != protocol.HandbackVoid {
		t.Fatalf("another device trying the already taken ID = %+v", r)
	}
	if r := f.handbackResult(t, second.ID, "two", true); r.Result != protocol.HandbackTaken {
		t.Fatalf("original claimant retrying old ID = %+v", r)
	}
	if r := f.handbackResult(t, old.ID, "one", false); r.Result != protocol.HandbackTaken {
		t.Fatalf("claim for oldest unclaimed offer = %+v", r)
	}
}
