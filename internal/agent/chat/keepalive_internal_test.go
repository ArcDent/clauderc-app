package chat

import (
	"context"
	"errors"
	"fmt"
	"os"
	"path/filepath"
	"strings"
	"testing"
	"time"

	"clauderc/internal/agent/attach"
	"clauderc/internal/agent/discovery"
	"clauderc/internal/agent/fakeclaude"
	"clauderc/internal/agent/transcript"
	"clauderc/internal/protocol"
)

// The scripted write result models errors between observing a frame and writing a key.
type btwTestTerm struct {
	view  attach.View
	write func(attach.Step) (bool, error)
}

func (t *btwTestTerm) SendIf(ok func(attach.View) bool, s attach.Step) (bool, error) {
	if !ok(t.view) {
		return false, nil
	}
	return t.write(s)
}

func (t *btwTestTerm) WaitFor(ok func(string) bool, _ time.Duration) bool { return ok(t.view.Text()) }

func btwTestView(text string) attach.View {
	return attach.View{Lines: []string{"────────", "❯\u00a0" + text, "────────"}, Cursor: true, Row: 1, Col: 2}
}

func TestKeepAliveCloseRetriesOnlyUnwrittenEsc(t *testing.T) {
	for _, tc := range []struct {
		name    string
		sent    bool
		err     error
		calls   int
		success bool
	}{
		{"redraw", false, attach.ErrUnreliableScreen, 2, true}, {"no longer answer", false, nil, 1, false}, {"uncertain", false, context.Canceled, 1, false}, {"already written", true, attach.ErrUnreliableScreen, 1, false},
	} {
		t.Run(tc.name, func(t *testing.T) {
			term := &btwTestTerm{view: attach.View{Lines: []string{"c to copy · f to fork · Esc to close · ← for agents"}}}
			calls := 0
			term.write = func(s attach.Step) (bool, error) {
				calls++
				if string(s.Keys) != "\x1b" {
					t.Fatalf("key %q", s.Keys)
				}
				if calls == 1 {
					return tc.sent, tc.err
				}
				term.view = btwTestView("")
				return true, nil
			}
			err := closeBtw(term, time.Now().Add(time.Second))
			if calls != tc.calls || (err == nil) != tc.success {
				t.Fatalf("%d writes, err %v", calls, err)
			}
		})
	}
}

func TestKeepAliveEnterWriteUncertain(t *testing.T) {
	for _, tc := range []struct {
		name     string
		err      error
		possible bool
	}{{"canceled PTY write", context.Canceled, true}, {"redraw before write", attach.ErrUnreliableScreen, false}} {
		t.Run(tc.name, func(t *testing.T) {
			term := &btwTestTerm{view: btwTestView("")}
			term.write = func(s attach.Step) (bool, error) {
				if string(s.Keys) == "\r" {
					return false, tc.err
				}
				term.view = btwTestView(btwCommand)
				return true, nil
			}
			h := Handler{opts: Options{Now: time.Now}}
			_, step, possible, err := h.submitBtw(term, func() bool { return true })
			if !errors.Is(err, tc.err) || step != "enter" || possible != tc.possible {
				t.Fatalf("step %q, Enter possibly written %t, err %v", step, possible, err)
			}
		})
	}
}

func TestKeepAliveWrappedSuggestionAndCursor(t *testing.T) {
	for _, tc := range []struct {
		name, screen string
		send         bool
	}{
		{"wrapped dim suggestion", "\x1b[2m只回复\r\n FOUR\r\n\x1b[22m────────\x1b[2;3H", true},
		{"cursor on second row", "\r\n  \r\n────────\x1b[3;3H", false}, {"cursor past prompt", "    \r\n────────\x1b[2;7H", false},
	} {
		t.Run(tc.name, func(t *testing.T) {
			sc := attach.NewScreen(24, 80)
			sc.Write([]byte("────────\r\n❯\u00a0" + tc.screen))
			term := &btwTestTerm{view: sc.View()}
			writes := 0
			term.write = func(attach.Step) (bool, error) { writes++; term.view = btwTestView(btwCommand); return true, nil }
			h := Handler{opts: Options{Now: time.Now}}
			r, _, entered, err := h.submitBtw(term, func() bool { return true })
			if err != nil || entered != tc.send || tc.send && writes != 2 || !tc.send && (writes != 0 || r.Skipped != protocol.KeepAliveSkipInput) {
				t.Fatalf("writes=%d, entered=%t, attempt=%+v, err=%v", writes, entered, r, err)
			}
		})
	}
}

func TestKeepAliveRoundListsOnceAndDropsReplacedSessions(t *testing.T) {
	dir := t.TempDir()
	cmd, log := fakeclaude.Command(t, dir)
	h := New(Options{Source: discovery.Source{ClaudeDir: dir, ClaudePath: cmd}, KeepAliveInterval: time.Hour})
	defer h.Close()
	if err := os.WriteFile(filepath.Join(dir, "agents.json"), []byte(`[{"id":"on","sessionId":"new-on","kind":"background","pid":7,"status":"idle"},{"id":"off","sessionId":"new-off","kind":"background","pid":8,"status":"idle"}]`), 0600); err != nil {
		t.Fatal(err)
	}
	c := transcript.Cache{RequestAt: time.Now(), TTL: protocol.CacheTTL1h}
	for id, mode := range map[string]protocol.KeepAliveMode{"on": protocol.KeepAliveAlways, "off": protocol.KeepAliveOff} {
		h.keeps.entries[id] = keepEntry{SessionID: "old-" + id, SentAt: c.RequestAt.Add(time.Hour), KeepAlive: protocol.KeepAlive{Mode: mode}}
		cache := h.SessionCache(id, "new-"+id, &c)
		if cache.KeepAlive != nil || !cache.ExpiresAt.Equal(c.RequestAt.Add(time.Hour)) {
			t.Fatalf("replacement inherited %+v", cache)
		}
	}
	h.keepRound(context.Background(), map[string]*keepWatch{})
	h.bg.Wait()
	if len(h.keeps.entries) != 0 {
		t.Fatalf("old entries remain: %v", h.keeps.entries)
	}
	if calls := fakeclaude.Calls(t, log); len(calls) != 1 {
		t.Fatalf("list calls: %v", calls)
	}
}

func TestKeepAliveRoundOnlyOff(t *testing.T) {
	dir := t.TempDir()
	cmd, log := fakeclaude.Command(t, dir)
	h := New(Options{Source: discovery.Source{ClaudeDir: dir, ClaudePath: cmd}, KeepAliveInterval: time.Hour})
	defer h.Close()
	h.keeps.entries["off"] = keepEntry{KeepAlive: protocol.KeepAlive{Mode: protocol.KeepAliveOff}}
	h.keepRound(t.Context(), map[string]*keepWatch{})
	h.bg.Wait()
	if calls := fakeclaude.Calls(t, log); len(calls) != 0 || h.keeps.get("off").Mode != protocol.KeepAliveOff {
		t.Fatalf("off-only round: calls %v, entries %v", calls, h.keeps.entries)
	}
}

func TestKeepAliveConfirmedAfterEnterError(t *testing.T) {
	t.Parallel()
	gate := filepath.Join(t.TempDir(), "answer")
	const draw = `printf '\033[2J\033[H────────\r\n❯\302\240%s\r\n────────\033[2;3H' `
	script := `stty raw -echo; ` + draw + `''; ` + fmt.Sprintf(`head -c %d >/dev/null; `, len(attach.SendKeys(btwCommand, nil, 0)[0].Keys)) + draw + `'` + btwCommand + `'; ` +
		fmt.Sprintf(`while [ ! -f %q ]; do sleep .02; done; `, gate) + `printf '\033[2J\033[H好\r\nc to copy · f to fork · Esc to close'; head -c 1 >/dev/null; ` + fmt.Sprintf(`rm %q; `, gate) + draw + `''; exec cat >/dev/null`
	pool := attach.NewPool(attach.Options{Command: func(string) []string { return []string{"/bin/sh", "-c", script} }})
	defer pool.Close()
	conn, err := pool.Acquire(t.Context(), "session")
	if err != nil {
		t.Fatal(err)
	}
	defer pool.Release("session")
	enterAt := time.Now().UTC()
	checks := 0
	h := Handler{opts: Options{Now: func() time.Time {
		if checks < 2 {
			return enterAt.Add(-time.Minute)
		}
		if _, err := os.Stat(gate); err == nil {
			return enterAt
		}
		return enterAt.Add(time.Minute)
	}}}
	writeCtx, cancel := context.WithCancel(t.Context())
	defer cancel()
	err = conn.Do(writeCtx, func(term *attach.Term) error {
		r, step, err := h.sendBtw(t.Context(), term, func() bool {
			checks++
			if checks == 2 {
				cancel() // The guarded Enter write reports cancellation, but the answer appears.
				if err := os.WriteFile(gate, nil, 0600); err != nil {
					t.Fatal(err)
				}
			}
			return true
		})
		if err != nil || step != "" || r.Skipped != "" || !r.At.Equal(enterAt) || !inputEmpty(term.Screen()) {
			t.Fatalf("attempt %+v, step %q, err %v", r, step, err)
		}
		return nil
	})
	if err != nil {
		t.Fatal(err)
	}
}

// The guard is skipped on an unreliable frame, as in attach.Conn.
type btwRedrawTerm struct{ *btwTestTerm }

func (t btwRedrawTerm) SendIf(ok func(attach.View) bool, s attach.Step) (bool, error) {
	if string(s.Keys) == "\r" {
		return false, attach.ErrUnreliableScreen
	}
	return t.btwTestTerm.SendIf(ok, s)
}

func TestKeepAliveLeadShortenedBeforeEnter(t *testing.T) {
	for _, tc := range []struct {
		name string
		echo bool
	}{{"echo missing", false}, {"redraw at Enter", true}} {
		for _, stillDue := range []bool{false, true} {
			t.Run(fmt.Sprintf("%s/due=%t", tc.name, stillDue), func(t *testing.T) {
				base := &btwTestTerm{view: btwTestView("")}
				base.write = func(attach.Step) (bool, error) {
					if tc.echo {
						base.view = btwTestView(btwCommand)
					}
					return true, nil
				}
				checks := 0
				h := Handler{opts: Options{Now: time.Now}}
				r, step, possible, err := h.submitBtw(btwRedrawTerm{base}, func() bool { checks++; return checks == 1 || stillDue })
				if step != "enter" || possible || (err == nil) == stillDue || !stillDue && !r.At.IsZero() {
					t.Fatalf("attempt %+v, step %q, possible %t, err %v", r, step, possible, err)
				}
			})
		}
	}
}

func TestKeepAliveAnswerClosedFirst(t *testing.T) {
	for _, tc := range []struct {
		name, input string
		ok          bool
	}{{"empty input", "", true}, {"draft typed", "草稿", false}} {
		t.Run(tc.name, func(t *testing.T) {
			term := &btwTestTerm{view: btwTestView(tc.input), write: func(attach.Step) (bool, error) {
				t.Error("key sent without an answer on screen")
				return true, nil
			}}
			if err := closeBtw(term, time.Now().Add(time.Second)); (err == nil) != tc.ok {
				t.Fatalf("err %v", err)
			}
		})
	}
}

// The paste is drawn while the clear waits for it.
type btwLateTerm struct {
	*btwTestTerm
	late attach.View
}

func (t btwLateTerm) WaitFor(ok func(string) bool, d time.Duration) bool {
	t.view = t.late
	return t.btwTestTerm.WaitFor(ok, d)
}

func TestKeepAliveClearWaitsForLatePaste(t *testing.T) {
	for _, tc := range []struct {
		name, late string
		cleared    bool
	}{{"our command", btwCommand, true}, {"other draft", "别的草稿", false}} {
		t.Run(tc.name, func(t *testing.T) {
			base := &btwTestTerm{view: btwTestView("")}
			var keys []string
			base.write = func(s attach.Step) (bool, error) {
				keys = append(keys, string(s.Keys))
				base.view = btwTestView("")
				return true, nil
			}
			clearBtw(func(time.Duration) (btwLateTerm, context.CancelFunc) {
				return btwLateTerm{base, btwTestView(tc.late)}, func() {}
			})
			want := []string{}
			if tc.cleared {
				want = append(want, string(attach.ClearLineKeys()[0].Keys))
			}
			if fmt.Sprint(keys) != fmt.Sprint(want) {
				t.Fatalf("keys %q, want %q", keys, want)
			}
		})
	}
}

func TestKeepAliveLeadShortenedWhileClearing(t *testing.T) {
	t.Parallel()
	const draw = `printf '\033[2J\033[H────────\r\n❯\302\240%s\r\n────────\033[2;3H' `
	// The paste is read but never drawn: Enter is not written and the clear finds nothing to remove.
	script := `stty raw -echo; ` + draw + `''; ` + fmt.Sprintf(`head -c %d >/dev/null; `, len(attach.SendKeys(btwCommand, nil, 0)[0].Keys)) + `exec cat >/dev/null`
	pool := attach.NewPool(attach.Options{Command: func(string) []string { return []string{"/bin/sh", "-c", script} }})
	defer pool.Close()
	conn, err := pool.Acquire(t.Context(), "session")
	if err != nil {
		t.Fatal(err)
	}
	defer pool.Release("session")
	checks := 0
	h := Handler{opts: Options{Now: time.Now}}
	err = conn.Do(t.Context(), func(term *attach.Term) error {
		// Still due at the paste and when the echo times out; the lead time moves back while clearing.
		r, step, err := h.sendBtw(t.Context(), term, func() bool { checks++; return checks <= 2 })
		if err != nil || !r.At.IsZero() || step != "enter" || checks != 3 {
			t.Fatalf("attempt %+v, step %q, err %v, %d checks", r, step, err, checks)
		}
		return nil
	})
	if err != nil {
		t.Fatal(err)
	}
}

func TestKeepAliveAnswerHintCase(t *testing.T) {
	for _, hint := range []string{"c to copy · f to fork · Esc to close · ← for agents", "c to copy · f to fork · esc to close · ← for agents"} {
		if !btwAnswer("好\n" + hint) {
			t.Errorf("answer not recognized: %q", hint)
		}
	}
	if btwAnswer("esc to interrupt") {
		t.Error("status line taken as an answer")
	}
}

func TestKeepAliveCanceledPasteCleanup(t *testing.T) {
	for _, tc := range []struct {
		name, shown  string
		allow, clear bool
		echoDelay    string
	}{
		{"our paste", btwCommand, true, true, ""}, {"another draft", "another draft", true, false, ""}, {"guard refused", btwCommand, false, false, ""},
		{"echo near timeout", btwCommand, true, true, "sleep 1.7; "},
	} {
		t.Run(tc.name, func(t *testing.T) {
			dir := t.TempDir()
			gate, keys := filepath.Join(dir, "draw"), filepath.Join(dir, "keys")
			const draw = `printf '\033[2J\033[H────────\r\n❯\302\240%s\r\n────────\033[2;3H' `
			script := `stty raw -echo; ` + draw + `''; ` + fmt.Sprintf(`while [ ! -f %q ]; do sleep .01; done; `, gate) + tc.echoDelay + draw + fmt.Sprintf(`'%s'; exec cat >%q`, tc.shown, keys)
			pool := attach.NewPool(attach.Options{Command: func(string) []string { return []string{"/bin/sh", "-c", script} }})
			defer pool.Close()
			conn, err := pool.Acquire(t.Context(), "session")
			if err != nil {
				t.Fatal(err)
			}
			defer pool.Release("session")
			ctx, cancel := context.WithCancel(t.Context())
			defer cancel()
			h := Handler{opts: Options{Now: time.Now}}
			err = conn.Do(ctx, func(term *attach.Term) error {
				_, step, err := h.sendBtw(ctx, term, func() bool {
					cancel() // The write returns canceled after the screen was checked.
					if err := os.WriteFile(gate, nil, 0600); err != nil {
						t.Fatal(err)
					}
					return tc.allow
				})
				if tc.allow && (!errors.Is(err, context.Canceled) || step != "enter") || !tc.allow && (err != nil || step != "paste") {
					t.Fatalf("step %q, err %v", step, err)
				}
				return nil
			})
			if err != nil {
				t.Fatal(err)
			}
			// This byte follows any cleanup and makes the absence of a clear observable.
			if err := conn.Send(t.Context(), []attach.Step{{Keys: []byte{'\t'}}}); err != nil {
				t.Fatal(err)
			}
			want := "\t"
			if tc.clear {
				want = string(attach.ClearLineKeys()[0].Keys) + want
			}
			for deadline := time.Now().Add(2 * time.Second); ; time.Sleep(5 * time.Millisecond) {
				b, _ := os.ReadFile(keys)
				if strings.HasSuffix(string(b), "\t") || time.Now().After(deadline) {
					if string(b) != want {
						t.Fatalf("keys %q, want %q", b, want)
					}
					break
				}
			}
		})
	}
}

type btwSmallTerm struct{ *btwTestTerm }

func (t btwSmallTerm) SendIf(ok func(attach.View) bool, s attach.Step) (bool, error) {
	if t.view.Width < attach.MinCols {
		return false, attach.ErrScreenTooSmall
	}
	return t.btwTestTerm.SendIf(ok, s)
}

func TestKeepAliveCloseOnSmallScreen(t *testing.T) {
	for _, input := range []string{"", "draft"} {
		view := btwTestView(input)
		view.Width = attach.MinCols - 1
		term := btwSmallTerm{&btwTestTerm{view: view, write: func(attach.Step) (bool, error) {
			t.Fatal("wrote a key on a small terminal")
			return false, nil
		}}}
		err := closeBtw(term, time.Now().Add(time.Second))
		if input == "" && err != nil || input != "" && !errors.Is(err, attach.ErrScreenTooSmall) {
			t.Fatalf("input %q: %v", input, err)
		}
	}
}
