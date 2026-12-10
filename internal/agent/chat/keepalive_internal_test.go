package chat

import (
	"context"
	"errors"
	"os"
	"path/filepath"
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
