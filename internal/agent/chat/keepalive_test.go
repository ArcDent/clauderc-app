package chat_test

import (
	"context"
	"encoding/json"
	"fmt"
	"os"
	"path/filepath"
	"strings"
	"sync/atomic"
	"testing"
	"time"

	"clauderc/internal/agent/chat"
	"clauderc/internal/agent/fakeattach"
	"clauderc/internal/agent/transcript"
	"clauderc/internal/protocol"
)

const command = "/btw 只回复一个字：好"

var requested = time.Date(2026, 12, 9, 10, 0, 0, 0, time.UTC)

type keepFixture struct {
	*fixture
	clock   *clock
	changes atomic.Int32
}

func newKeepFixture(t *testing.T, s setup) *keepFixture {
	t.Helper()
	f := &keepFixture{clock: newClock(requested)}
	extra := s.opts
	s.opts = func(o *chat.Options) {
		o.Now = f.clock.now
		o.KeepAliveInterval = 80 * time.Millisecond
		o.CacheChanged = func() { f.changes.Add(1) }
		if extra != nil {
			extra(o)
		}
	}
	s.attachEnv = append(s.attachEnv, fakeattach.BtwEnv())
	f.fixture = newFixture(t, s)
	return f
}

func (f *keepFixture) replyAt(t *testing.T, at time.Time, ttl protocol.CacheTTL) {
	t.Helper()
	f.appendTranscript(t, fmt.Sprintf(`{"type":"user","timestamp":%q,"message":{"content":"question"}}
{"type":"assistant","timestamp":%q,"promptCacheRequested":%q,"message":{"usage":{"cache_creation_input_tokens":42},"content":[{"type":"text","text":"ok"}]}}
`, at.Format(time.RFC3339), at.Add(time.Second).Format(time.RFC3339), ttl))
}

func (f *keepFixture) set(t *testing.T, mode protocol.KeepAliveMode, lead int) *protocol.SessionCache {
	t.Helper()
	var res protocol.ChatKeepAliveResponse
	if err := json.Unmarshal(f.ok(t, "phone", protocol.MethodChatKeepAlive, protocol.ChatKeepAliveRequest{SessionID: shortID, Mode: mode, LeadMinutes: lead}), &res); err != nil || res.Cache == nil {
		t.Fatalf("cache = %+v, %v", res.Cache, err)
	}
	return res.Cache
}

func (f *keepFixture) cache() *protocol.SessionCache {
	return f.h.SessionCache(shortID, sessionID, &transcript.Cache{RequestAt: requested, TTL: protocol.CacheTTL1h})
}

func (f *keepFixture) await(t *testing.T, cond func(*protocol.KeepAlive) bool) *protocol.SessionCache {
	t.Helper()
	deadline := time.Now().Add(8 * time.Second)
	for {
		c := f.cache()
		if c.KeepAlive != nil && cond(c.KeepAlive) {
			return c
		}
		if time.Now().After(deadline) {
			t.Fatalf("keep-alive = %+v; keys = %q", c.KeepAlive, f.keyLog())
		}
		time.Sleep(20 * time.Millisecond)
	}
}

func skipped(reason protocol.KeepAliveSkip) func(*protocol.KeepAlive) bool {
	return func(k *protocol.KeepAlive) bool { return k.Last != nil && k.Last.Skipped == reason }
}

func (f *keepFixture) screen(t *testing.T) string {
	t.Helper()
	var sc protocol.TermScreen
	if err := json.Unmarshal(f.ok(t, "phone", protocol.MethodTermOpen, protocol.TermOpenRequest{SessionID: shortID}), &sc); err != nil {
		t.Fatal(err)
	}
	return strings.Join(sc.Lines, "\n")
}

func TestKeepAliveSendsAndRestoresSchedule(t *testing.T) {
	t.Parallel()
	file := filepath.Join(t.TempDir(), "keepalive.json")
	var opts chat.Options
	f := newKeepFixture(t, setup{opts: func(o *chat.Options) { o.KeepAliveFile = file; opts = *o }})
	f.replyAt(t, requested, protocol.CacheTTL1h)
	f.ok(t, "phone", protocol.MethodChatOpen, protocol.ChatOpenRequest{SessionID: shortID})
	f.waitKeys(t, "\x0c") // Wait for the open chat's initial redraw.
	f.set(t, protocol.KeepAliveAlways, 5)
	due := requested.Add(55 * time.Minute)
	f.clock.set(due.Add(-time.Second))
	if strings.Contains(f.keyLog(), command) {
		t.Fatal("sent early")
	}
	f.clock.set(due)
	var state protocol.ChatStateEvent
	for {
		e := f.nextEvent(t, protocol.EventChatState, 8*time.Second)
		if err := json.Unmarshal(e.Body, &state); err != nil {
			t.Fatal(err)
		}
		if c := state.Cache; c != nil && c.KeepAlive != nil && skipped("")(c.KeepAlive) {
			break
		}
	}
	if !state.Cache.ExpiresAt.Equal(due.Add(time.Hour)) || !state.Cache.KeepAlive.Last.At.Equal(due) {
		t.Fatalf("after sending = %+v", state.Cache)
	}
	if keys := f.keyLog(); !strings.HasSuffix(keys, "\x1b[200~"+command+"\x1b[201~\r\x1b") || strings.Count(keys, command) != 1 {
		t.Fatalf("unexpected keys around /btw: %q", keys)
	}
	if sc := f.screen(t); !strings.Contains(sc, "❯\u00a0\n") || strings.Contains(sc, "Esc to close") {
		t.Fatalf("answer was not closed onto empty input: %q", sc)
	}
	if f.changes.Load() != 2 {
		t.Fatalf("list refreshes = %d, want enable and send", f.changes.Load())
	}
	f.h.Close()
	if fi, err := os.Stat(file); err != nil || fi.Mode().Perm() != 0600 {
		t.Fatalf("saved settings: %v, %v", fi, err)
	}
	f.h = chat.New(opts)
	t.Cleanup(f.h.Close)
	c := f.cache()
	if !c.ExpiresAt.Equal(due.Add(time.Hour)) || c.KeepAlive.Mode != protocol.KeepAliveAlways || c.KeepAlive.Until != nil || !c.KeepAlive.Last.At.Equal(due) {
		t.Fatalf("restart: %+v", c)
	}
	f.clock.set(due.Add(55*time.Minute - time.Second))
	if n := strings.Count(f.keyLog(), command); n != 1 {
		t.Fatalf("%d sends before second renewal", n)
	}
	next := due.Add(55 * time.Minute)
	f.clock.set(next)
	f.await(t, func(k *protocol.KeepAlive) bool { return skipped("")(k) && k.Last.At.Equal(next) })
	off := f.set(t, protocol.KeepAliveOff, 0).KeepAlive
	if off.Mode != protocol.KeepAliveOff || off.Until != nil || off.Ended != "" || !off.Last.At.Equal(next) {
		t.Fatalf("off: %+v", off)
	}
}

func TestKeepAliveWaitsForIdle(t *testing.T) {
	t.Parallel()
	f := newKeepFixture(t, setup{status: "busy", state: "working"})
	f.replyAt(t, requested, protocol.CacheTTL1h)
	f.set(t, protocol.KeepAliveAlways, 5)
	f.clock.set(requested.Add(55 * time.Minute))
	if keys := f.keyLog(); keys != "" || f.cache().KeepAlive.Last != nil {
		t.Fatalf("attempt while working: %q", keys)
	}
	f.setAgents(t, "idle", "done", "7")
	f.await(t, skipped(""))
}

func TestKeepAliveLeavesUserInputAndPanelsAlone(t *testing.T) {
	t.Parallel()
	for _, tc := range []struct {
		name, env, want string
		skip            protocol.KeepAliveSkip
	}{
		{"draft", fakeattach.InputEnv("电脑上的草稿"), "❯\u00a0电脑上的草稿", protocol.KeepAliveSkipInput},
		{"prompt", fakeattach.PermissionEnv(), "Do you want to proceed?", protocol.KeepAliveSkipBlocked},
		{"busy screen", fakeattach.BusyEnv(), "esc to interrupt", ""},
	} {
		t.Run(tc.name, func(t *testing.T) {
			t.Parallel()
			f := newKeepFixture(t, setup{attachEnv: []string{tc.env}})
			f.replyAt(t, requested, protocol.CacheTTL1h)
			f.set(t, protocol.KeepAliveAlways, 5)
			sc := f.screen(t)
			if !strings.Contains(sc, tc.want) {
				t.Fatalf("initial screen: %q", sc)
			}
			f.clock.set(requested.Add(55 * time.Minute))
			if tc.skip != "" {
				f.await(t, skipped(tc.skip))
			} else {
				time.Sleep(350 * time.Millisecond)
				if f.cache().KeepAlive.Last != nil {
					t.Fatal("attempt while working")
				}
			}
			if keys := f.keyLog(); keys != "" {
				t.Fatalf("keys = %q", keys)
			}
			if sc := f.screen(t); !strings.Contains(sc, tc.want) {
				t.Fatalf("screen changed: %q", sc)
			}
		})
	}
}

func TestKeepAliveEnds(t *testing.T) {
	t.Parallel()
	for _, end := range []protocol.KeepAliveEnd{protocol.KeepAliveEndTimeUp, protocol.KeepAliveEndStopped, protocol.KeepAliveEndLimit} {
		t.Run(string(end), func(t *testing.T) {
			t.Parallel()
			var wakes atomic.Int32
			f := newKeepFixture(t, setup{opts: func(o *chat.Options) {
				o.Waker = wakeFunc(func(context.Context, string, func(context.Context, string) (func(), error)) error {
					wakes.Add(1)
					return nil
				})
			}})
			f.replyAt(t, requested, protocol.CacheTTL1h)
			first := f.set(t, protocol.KeepAlive1h, 5)
			f.clock.set(requested.Add(time.Minute))
			edit := f.set(t, protocol.KeepAlive1h, 10)
			if !first.KeepAlive.Until.Equal(*edit.KeepAlive.Until) || !edit.KeepAlive.Until.Equal(requested.Add(time.Hour)) {
				t.Fatal("editing lead changed Until")
			}
			switch end {
			case protocol.KeepAliveEndTimeUp:
				f.clock.set(*edit.KeepAlive.Until)
			case protocol.KeepAliveEndStopped:
				f.setAgents(t, "idle", "done", "null")
			case protocol.KeepAliveEndLimit:
				f.appendTranscript(t, limitLine(denverLimit))
			}
			f.await(t, func(k *protocol.KeepAlive) bool {
				return k.Mode == protocol.KeepAliveOff && k.Ended == end && k.Until == nil
			})
			if wakes.Load() != 0 || f.keyLog() != "" {
				t.Fatal("ended session was woken or typed into")
			}
		})
	}
}

func TestKeepAliveExpiredWaitsForNewReply(t *testing.T) {
	t.Parallel()
	f := newKeepFixture(t, setup{})
	f.replyAt(t, requested, protocol.CacheTTL1h)
	f.set(t, protocol.KeepAliveAlways, 5)
	next := requested.Add(24 * time.Hour)
	f.clock.set(next)
	if keys := f.keyLog(); keys != "" || f.cache().KeepAlive.Last != nil || f.cache().KeepAlive.Mode != protocol.KeepAliveAlways {
		t.Fatalf("expired cache: keys %q, keep %+v", keys, f.cache().KeepAlive)
	}
	f.replyAt(t, next, protocol.CacheTTL1h)
	f.clock.set(next.Add(55 * time.Minute))
	f.await(t, skipped(""))
}

func TestKeepAliveUsageWaitsForNewRequest(t *testing.T) {
	t.Parallel()
	var calls atomic.Int32
	f := newKeepFixture(t, setup{opts: func(o *chat.Options) {
		o.Usage = func(context.Context) protocol.UsageResponse {
			pct := 90.0
			if calls.Add(1) == 1 {
				pct = 91
			}
			reset := requested.Add(5 * time.Hour)
			return protocol.UsageResponse{FiveHour: &protocol.UsageWindow{Utilization: pct, ResetsAt: &reset}}
		}
	}})
	f.replyAt(t, requested, protocol.CacheTTL1h)
	f.set(t, protocol.KeepAlive3h, 5)
	due := requested.Add(55 * time.Minute)
	f.clock.set(due)
	c := f.await(t, skipped(protocol.KeepAliveSkipUsage))
	if c.KeepAlive.Mode != protocol.KeepAlive3h || !c.KeepAlive.Until.Equal(requested.Add(3*time.Hour)) || f.keyLog() != "" || calls.Load() != 1 {
		t.Fatalf("usage skip: %+v, reads %d", c.KeepAlive, calls.Load())
	}
	f.replyAt(t, due, protocol.CacheTTL1h)
	f.clock.set(due.Add(55 * time.Minute))
	f.await(t, skipped(""))
}

func TestKeepAliveRefuses(t *testing.T) {
	t.Parallel()
	f := newKeepFixture(t, setup{})
	reject := func(mode protocol.KeepAliveMode, lead int, want string) {
		t.Helper()
		res := f.call(t, "phone", protocol.MethodChatKeepAlive, protocol.ChatKeepAliveRequest{SessionID: shortID, Mode: mode, LeadMinutes: lead})
		if res.Error == nil || res.Error.Code != protocol.CodeInvalidParams || res.Error.Message != want {
			t.Fatalf("error = %+v; want invalidParams %q", res.Error, want)
		}
	}
	reject(protocol.KeepAlive1h, 5, "这个会话还没有提示缓存，不能自动续期")
	f.replyAt(t, requested, protocol.CacheTTL5m)
	reject(protocol.KeepAlive1h, 5, "5 分钟缓存的会话不能自动续期")
	f.replyAt(t, requested, protocol.CacheTTL1h)
	for _, lead := range []int{0, 51} {
		reject(protocol.KeepAlive1h, lead, "提前量要在 1 到 50 分钟之间")
	}
	reject("9h", 5, "请求内容格式不对")
	f.setAgents(t, "idle", "done", "null")
	reject(protocol.KeepAliveAlways, 5, "会话已停止，不能自动续期")
}

// A draft appeared while the answer was closing. It is neither evidence of
// a successful renewal nor the agent's text to erase.
func TestKeepAliveCloseFailsWithoutEmptyInput(t *testing.T) {
	t.Parallel()
	const draw = `printf '\033[2J\033[H────────\r\n❯\302\240%s\r\n────────\033[2;3H'`
	paste := "\x1b[200~" + command + "\x1b[201~"
	script := draw + ` ''; head -c ` + fmt.Sprint(len(paste)) + ` >> "$FAKE_ATTACH_LOG"; ` + draw + ` '` + command + `'; head -c 1 >> "$FAKE_ATTACH_LOG"; printf '\033[2J\033[H好\r\nc to copy · f to fork · Esc to close · ← for agents'; head -c 1 >> "$FAKE_ATTACH_LOG"; ` + draw + ` '电脑上的草稿'; exec cat >> "$FAKE_ATTACH_LOG"`
	f := newKeepFixture(t, setup{opts: shellAttach(script)})
	f.replyAt(t, requested, protocol.CacheTTL1h)
	f.set(t, protocol.KeepAliveAlways, 5)
	f.clock.set(requested.Add(55 * time.Minute))
	c := f.await(t, skipped(protocol.KeepAliveSkipFailed))
	if !c.ExpiresAt.Equal(requested.Add(time.Hour)) || c.KeepAlive.Mode != protocol.KeepAliveAlways {
		t.Fatalf("failed attempt renewed or stopped cache: %+v", c)
	}
	if keys := f.keyLog(); keys != paste+"\r\x1b" || !skipped(protocol.KeepAliveSkipFailed)(f.cache().KeepAlive) {
		t.Fatalf("unexpected retry or draft cleanup: %q", keys)
	}
}

func TestKeepAliveOffNeedsOnlyStoredEntry(t *testing.T) {
	t.Parallel()
	for _, kind := range []string{"stopped", "short", "no transcript", "not listed"} {
		t.Run(kind, func(t *testing.T) {
			t.Parallel()
			f := newKeepFixture(t, setup{opts: func(o *chat.Options) { o.KeepAliveInterval = time.Hour }})
			f.replyAt(t, requested, protocol.CacheTTL1h)
			f.set(t, protocol.KeepAlive1h, 5)
			switch kind {
			case "stopped":
				f.setAgents(t, "idle", "done", "null")
			case "short":
				f.replyAt(t, requested.Add(time.Minute), protocol.CacheTTL5m)
			case "no transcript":
				if err := os.Remove(f.transcript); err != nil {
					t.Fatal(err)
				}
			case "not listed":
				f.writeAgents(t, "agents.json")
			}
			var res protocol.ChatKeepAliveResponse
			if err := json.Unmarshal(f.ok(t, "phone", protocol.MethodChatKeepAlive, protocol.ChatKeepAliveRequest{SessionID: shortID, Mode: protocol.KeepAliveOff}), &res); err != nil {
				t.Fatal(err)
			}
			k := f.cache().KeepAlive
			if k == nil || k.Mode != protocol.KeepAliveOff || k.Until != nil || k.Ended != "" {
				t.Fatalf("off: %+v", k)
			}
			if (res.Cache == nil) != (kind == "no transcript" || kind == "not listed") {
				t.Fatalf("reply cache = %+v", res.Cache)
			}
		})
	}
}

// The script acknowledges Enter in the key log but waits for the test to release the answer.
func heldBtw(t *testing.T, unreliable bool) (*keepFixture, func()) {
	t.Helper()
	gate := filepath.Join(t.TempDir(), "draw")
	wait := fmt.Sprintf(`while [ ! -f %q ]; do sleep .05; done; `, gate)
	file := filepath.Join(t.TempDir(), "keep.json")
	const input = `printf '\033[2J\033[H────────\r\n❯\302\240%s\r\n────────\033[2;3H' `
	script := input + `''; `
	if unreliable {
		script += `printf '\033[?2026h\033[43;1Hx'; ` + wait + `printf '\033[?2026l'; ` + input + `''; `
	}
	paste := "\x1b[200~" + command + "\x1b[201~"
	script += fmt.Sprintf(`head -c %d >> "$FAKE_ATTACH_LOG"; `, len(paste)) + input + `'` + command + `'; head -c 1 >> "$FAKE_ATTACH_LOG"; `
	if !unreliable {
		script += wait
	}
	script += `printf '\033[2J\033[H好\r\nc to copy · f to fork · Esc to close · ← for agents'; head -c 1 >> "$FAKE_ATTACH_LOG"; ` + input + `''; exec cat >> "$FAKE_ATTACH_LOG"`
	var checks atomic.Int32
	f := newKeepFixture(t, setup{opts: func(o *chat.Options) {
		o.KeepAliveFile = file
		shellAttach(script)(o)
		if unreliable {
			o.Usage = func(context.Context) protocol.UsageResponse { checks.Add(1); return protocol.UsageResponse{} }
		}
	}})
	f.replyAt(t, requested, protocol.CacheTTL1h)
	f.set(t, protocol.KeepAlive1h, 5)
	f.clock.set(requested.Add(55 * time.Minute))
	release := func() {
		if err := os.WriteFile(gate, nil, 0600); err != nil {
			t.Error(err)
		}
	}
	if unreliable {
		deadline := time.Now().Add(6 * time.Second)
		for checks.Load() < 2 {
			if time.Now().After(deadline) {
				release()
				t.Fatal("the unreliable frame was not retried")
			}
			time.Sleep(20 * time.Millisecond)
		}
	} else {
		f.waitKeys(t, paste+"\r")
	}
	return f, release
}

func TestKeepAliveEditDuringAnswer(t *testing.T) {
	t.Parallel()
	for _, mode := range []protocol.KeepAliveMode{protocol.KeepAlive3h, protocol.KeepAliveOff} {
		t.Run(string(mode), func(t *testing.T) {
			t.Parallel()
			f, release := heldBtw(t, false)
			defer release()
			ctx, cancel := context.WithTimeout(context.Background(), 2*time.Second)
			defer cancel()
			if res := f.h.Handle(ctx, req("auto", "phone", protocol.MethodChatAutoResume, protocol.ChatAutoResumeRequest{SessionID: shortID})); res.Error != nil {
				t.Fatal(res.Error)
			}
			res := f.h.Handle(ctx, req("edit", "phone", protocol.MethodChatKeepAlive, protocol.ChatKeepAliveRequest{SessionID: shortID, Mode: mode, LeadMinutes: 10}))
			if res.Error != nil {
				t.Fatal(res.Error)
			}
			release()
			f.waitKeys(t, "\r\x1b")
			if mode != protocol.KeepAliveOff {
				c := f.await(t, skipped(""))
				k := c.KeepAlive
				if k.Mode != mode || k.LeadMinutes != 10 || !k.Until.Equal(f.clock.now().Add(3*time.Hour)) || !c.ExpiresAt.Equal(f.clock.now().Add(time.Hour)) {
					t.Fatalf("merged = %+v", c)
				}
			} else {
				f.h.Close()
				c := f.cache()
				if c.KeepAlive.Mode != mode || c.KeepAlive.Last != nil || !c.ExpiresAt.Equal(requested.Add(time.Hour)) {
					t.Fatalf("late result after off = %+v", c)
				}
			}
		})
	}
}

func TestKeepAliveCloseWhileWaitingForAnswer(t *testing.T) {
	t.Parallel()
	for _, answer := range []bool{false, true} {
		t.Run(fmt.Sprintf("answer=%t", answer), func(t *testing.T) {
			t.Parallel()
			f, release := heldBtw(t, false)
			defer release()
			closed := make(chan struct{})
			start := time.Now()
			go func() { f.h.Close(); close(closed) }()
			if answer {
				time.Sleep(150 * time.Millisecond)
				release()
			}
			select {
			case <-closed:
			case <-time.After(4500 * time.Millisecond):
				t.Fatalf("Close still waiting after %s", time.Since(start))
			}
			keys, err := os.ReadFile(f.keys)
			want := "\x1b[200~" + command + "\x1b[201~\r"
			if answer {
				want += "\x1b"
			}
			if err != nil || string(keys) != want || f.cache().KeepAlive.Last != nil || f.changes.Load() != 1 {
				t.Fatalf("shutdown: keys %q, changes %d, err %v", keys, f.changes.Load(), err)
			}
		})
	}
}

func TestKeepAliveUsageIgnoresOldWindow(t *testing.T) {
	t.Parallel()
	future := requested.Add(5 * time.Hour)
	past := requested.Add(55 * time.Minute)
	for _, tc := range []struct {
		name  string
		stale protocol.UsageStale
		reset *time.Time
	}{{"stale", protocol.UsageFailed, &future}, {"reset", "", &past}, {"unknown reset", "", nil}} {
		t.Run(tc.name, func(t *testing.T) {
			t.Parallel()
			f := newKeepFixture(t, setup{opts: func(o *chat.Options) {
				o.Usage = func(context.Context) protocol.UsageResponse {
					return protocol.UsageResponse{Stale: tc.stale, FiveHour: &protocol.UsageWindow{Utilization: 99, ResetsAt: tc.reset}}
				}
			}})
			f.replyAt(t, requested, protocol.CacheTTL1h)
			f.set(t, protocol.KeepAliveAlways, 5)
			f.clock.set(requested.Add(55 * time.Minute))
			f.await(t, skipped(""))
		})
	}
}

func TestKeepAliveRepeatedSkipWaitsAMinute(t *testing.T) {
	t.Parallel()
	for _, tc := range []struct {
		env    string
		reason protocol.KeepAliveSkip
	}{{fakeattach.InputEnv("草稿"), protocol.KeepAliveSkipInput}, {fakeattach.PermissionEnv(), protocol.KeepAliveSkipBlocked}} {
		t.Run(string(tc.reason), func(t *testing.T) {
			t.Parallel()
			file := filepath.Join(t.TempDir(), "keep.json")
			f := newKeepFixture(t, setup{attachEnv: []string{tc.env}, opts: func(o *chat.Options) { o.KeepAliveFile = file }})
			f.replyAt(t, requested, protocol.CacheTTL1h)
			f.set(t, protocol.KeepAliveAlways, 5)
			due := requested.Add(55 * time.Minute)
			f.clock.set(due)
			f.await(t, skipped(tc.reason))
			before, err := os.Stat(file)
			if err != nil {
				t.Fatal(err)
			}
			f.clock.set(due.Add(59 * time.Second))
			time.Sleep(800 * time.Millisecond)
			after, err := os.Stat(file)
			if err != nil || !os.SameFile(before, after) || !f.cache().KeepAlive.Last.At.Equal(due) || f.changes.Load() != 2 {
				t.Fatalf("unchanged reason wrote again: %v, refreshes=%d", err, f.changes.Load())
			}
			f.clock.set(due.Add(time.Minute))
			f.await(t, func(k *protocol.KeepAlive) bool {
				return skipped(tc.reason)(k) && k.Last.At.Equal(due.Add(time.Minute))
			})
		})
	}
}

func TestKeepAliveUnreliablePasteLeavesNoAttempt(t *testing.T) {
	t.Parallel()
	f, release := heldBtw(t, true)
	defer release()
	if f.cache().KeepAlive.Last != nil || f.changes.Load() != 1 || f.keyLog() != "" {
		t.Fatal("an unreliable frame recorded an attempt or received input")
	}
	release()
	f.await(t, skipped(""))
}

const drawKeepInput = `printf '\033[2J\033[H────────\r\n❯\302\240%s\r\n────────\033[2;3H' `

func TestKeepAliveSmallerLeadAfterPaste(t *testing.T) {
	t.Parallel()
	gate := filepath.Join(t.TempDir(), "show-paste")
	paste := "\x1b[200~" + command + "\x1b[201~"
	readPaste := fmt.Sprintf(`head -c %d >> "$FAKE_ATTACH_LOG"; `, len(paste))
	readKey := `head -c 1 >> "$FAKE_ATTACH_LOG"; `
	script := drawKeepInput + `''; ` + readPaste + fmt.Sprintf(`while [ ! -f %q ]; do sleep .02; done; `, gate) +
		drawKeepInput + `'` + command + `'; ` + readKey + drawKeepInput + `''; ` + readPaste + drawKeepInput + `'` + command + `'; ` + readKey +
		`printf '\033[2J\033[H好\r\nc to copy · f to fork · Esc to close'; ` + readKey + drawKeepInput + `''; exec cat >> "$FAKE_ATTACH_LOG"`
	file := filepath.Join(t.TempDir(), "keep.json")
	f := newKeepFixture(t, setup{opts: func(o *chat.Options) {
		o.KeepAliveFile = file
		shellAttach(script)(o)
	}})
	f.replyAt(t, requested, protocol.CacheTTL1h)
	f.set(t, protocol.KeepAliveAlways, 5)
	f.clock.set(requested.Add(55 * time.Minute))
	f.waitKeys(t, paste)
	f.set(t, protocol.KeepAliveAlways, 1)
	if err := os.WriteFile(gate, nil, 0600); err != nil {
		t.Fatal(err)
	}
	f.waitKeys(t, paste+"\x15")
	if c := f.cache(); c.KeepAlive.Last != nil || !c.ExpiresAt.Equal(requested.Add(time.Hour)) {
		t.Fatalf("withdrawn attempt changed cache: %+v", c)
	}
	due := requested.Add(59 * time.Minute)
	f.clock.set(due)
	c := f.await(t, skipped(""))
	if !c.KeepAlive.Last.At.Equal(due) || f.changes.Load() != 3 || f.keyLog() != paste+"\x15"+paste+"\r\x1b" {
		t.Fatalf("retry: last %+v, changes %d, keys %q", c.KeepAlive.Last, f.changes.Load(), f.keyLog())
	}
	b, err := os.ReadFile(file)
	if err != nil || strings.Contains(string(b), `"lastBasis"`) {
		t.Fatalf("withdrawal saved a failure marker: %s, %v", b, err)
	}
}

func TestKeepAliveClearAfterRedraw(t *testing.T) {
	t.Parallel()
	for _, text := range []string{command, command + " 草稿"} {
		t.Run(text, func(t *testing.T) {
			t.Parallel()
			paste := "\x1b[200~" + command + "\x1b[201~"
			// The incomplete frame outlasts the wait for the paste to appear.
			script := drawKeepInput + `''; ` + fmt.Sprintf(`head -c %d >> "$FAKE_ATTACH_LOG"; `, len(paste)) +
				`printf '\033[?2026h\033[43;1Hx'; sleep 3; printf '\033[?2026l'; ` + drawKeepInput + `'` + text + `'; exec cat >> "$FAKE_ATTACH_LOG"`
			f := newKeepFixture(t, setup{opts: shellAttach(script)})
			f.replyAt(t, requested, protocol.CacheTTL1h)
			f.set(t, protocol.KeepAliveAlways, 5)
			f.clock.set(requested.Add(55 * time.Minute))
			f.await(t, skipped(protocol.KeepAliveSkipFailed))
			want := paste
			if text == command {
				want += "\x15"
			}
			if keys := f.keyLog(); keys != want {
				t.Fatalf("keys = %q, want %q", keys, want)
			}
		})
	}
}
