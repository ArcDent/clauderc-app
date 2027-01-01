package chat_test

import (
	"context"
	"testing"
	"time"

	"clauderc/internal/agent/chat"
	"clauderc/internal/protocol"
)

const (
	queuedA     = `{"type":"queue-operation","operation":"enqueue","content":"A"}` + "\n"
	queuedB     = `{"type":"queue-operation","operation":"enqueue","content":"B"}` + "\n"
	queuedSlash = `{"type":"queue-operation","operation":"enqueue"}` + "\n"
	dequeued    = `{"type":"queue-operation","operation":"dequeue"}` + "\n"
	queueMarker = "  ⎿  Queued · ctrl+x ctrl+s to send now\n"
)

func TestSendNowWaitsForBatchAfterDisconnect(t *testing.T) {
	t.Parallel()
	for _, c := range []struct {
		name    string
		through int64
		queue   string
		first   string
		last    string
	}{
		{"messages before command", 62, queuedA + queuedB + queuedSlash + queuedA, dequeued + dequeued + assistantLine("半截回复") + userLine("A"), userLine("B")},
		{"command alone", 61, queuedSlash + queuedA, "", dequeued},
		{"absorbed", 61, queuedA, "", `{"type":"queue-operation","operation":"remove","content":"A","reason":"absorbed_mid_turn"}` + "\n"},
		{"behind a command the phone does not show", 62, queuedSlash + queuedA, dequeued, dequeued + userLine("A")},
	} {
		t.Run(c.name, func(t *testing.T) {
			t.Parallel()
			s := running()
			s.screen = queueMarker + handbackInput("电脑草稿") + workingFooter
			f := newFixture(t, s)
			f.appendTranscript(t, c.queue)
			ctx, cancel := context.WithTimeout(t.Context(), 4*time.Second)
			defer cancel()
			done := make(chan protocol.Envelope, 1)
			go func() {
				done <- f.h.Handle(ctx, req("now", "c1", protocol.MethodChatSendNow, protocol.ChatSendNowRequest{SessionID: shortID, Through: c.through}))
			}()
			if !waitLoggedKey(ctx, f.keys, "\x18\x13") {
				t.Fatalf("keys = %q", f.keyLog())
			}
			cancel()
			f.appendTranscript(t, c.first)
			select {
			case res := <-done:
				t.Fatalf("returned before delivery: %s, %v", res.Body, res.Error)
			case <-time.After(200 * time.Millisecond):
			}
			f.appendTranscript(t, c.last)
			res := <-done
			if res.Error != nil || string(res.Body) != `{"sent":true}` || f.keyLog() != "\x18\x13" {
				t.Fatalf("sendNow = %s, %v, keys = %q", res.Body, res.Error, f.keyLog())
			}
		})
	}
}

func TestSendNowUnconfirmed(t *testing.T) {
	t.Parallel()
	s := running()
	s.screen = queueMarker + inputScreen
	f := newFixture(t, s)
	f.appendTranscript(t, queuedA+dequeued)
	res := f.ok(t, "c1", protocol.MethodChatSendNow, protocol.ChatSendNowRequest{SessionID: shortID, Through: 61})
	if keys := f.keyLog(); string(res) != `{}` || keys != "\x18\x13" {
		t.Fatalf("sendNow = %s, keys = %q", res, keys)
	}
}

func TestSendNowWithoutKeys(t *testing.T) {
	t.Parallel()
	for _, c := range []struct{ name, status, state, screen, queue, want string }{
		{"idle", "idle", "done", queueMarker + inputScreen, queuedA, `{"sent":true}`},
		{"empty", "busy", "working", inputScreen, "", `{"sent":true}`},
		{"blocked", "waiting", "blocked", queueMarker + inputScreen, queuedA, `{}`},
		{"prompt", "busy", "working", queueMarker + editPrompt, queuedA, `{}`},
		{"no marker", "busy", "working", "Queued · ctrl+x ctrl+s\n" + inputScreen, queuedA, `{}`},
		{"no record", "busy", "working", queueMarker + inputScreen, "", `{}`},
		{"already gone, a later batch waits", "busy", "working", queueMarker + inputScreen, queuedA + dequeued + userLine("A") + queuedSlash + queuedB, `{"sent":true}`},
	} {
		t.Run(c.name, func(t *testing.T) {
			t.Parallel()
			f := newFixture(t, setup{status: c.status, state: c.state, screen: c.screen})
			f.appendTranscript(t, c.queue)
			res := f.ok(t, "c1", protocol.MethodChatSendNow, protocol.ChatSendNowRequest{SessionID: shortID, Through: 61})
			if keys := f.keyLog(); string(res) != c.want || keys != "" {
				t.Fatalf("sendNow = %s, keys = %q", res, keys)
			}
		})
	}
}

func TestSendNowRechecksAfterAttach(t *testing.T) {
	t.Parallel()
	s := running()
	s.screen = queueMarker + inputScreen
	var f *fixture
	s.opts = func(o *chat.Options) {
		command := o.Attach.Command
		o.Attach.Command = func(id string) []string {
			f.setAgents(t, "waiting", "blocked", "7")
			return command(id)
		}
	}
	f = newFixture(t, s)
	f.appendTranscript(t, queuedA)
	res := f.ok(t, "c1", protocol.MethodChatSendNow, protocol.ChatSendNowRequest{SessionID: shortID, Through: 61})
	if keys := f.keyLog(); string(res) != `{}` || keys != "" {
		t.Fatalf("sendNow = %s, keys = %q", res, keys)
	}
}

func TestSendWaitsForSendNow(t *testing.T) {
	t.Parallel()
	s := running()
	s.screen = queueMarker + inputScreen
	f := newFixture(t, s)
	f.appendTranscript(t, queuedA)
	ctx, cancel := context.WithTimeout(t.Context(), 10*time.Second)
	defer cancel()
	now, sent := make(chan protocol.Envelope, 1), make(chan protocol.Envelope, 1)
	go func() {
		now <- f.h.Handle(ctx, req("now", "c1", protocol.MethodChatSendNow, protocol.ChatSendNowRequest{SessionID: shortID, Through: 61}))
	}()
	if !waitLoggedKey(ctx, f.keys, "\x18\x13") {
		t.Fatalf("keys = %q", f.keyLog())
	}
	go func() {
		sent <- f.h.Handle(ctx, req("send", "c1", protocol.MethodChatSend, protocol.ChatSendRequest{SessionID: shortID, Text: "B"}))
	}()
	time.Sleep(300 * time.Millisecond)
	if keys := f.keyLog(); keys != "\x18\x13" {
		t.Fatalf("chat.send typed while chat.sendNow waited: %q", keys)
	}
	f.appendTranscript(t, dequeued+userLine("A"))
	if res := <-now; string(res.Body) != `{"sent":true}` {
		t.Fatalf("sendNow = %s, %v", res.Body, res.Error)
	}
	for f.keyLog() == "\x18\x13" && ctx.Err() == nil {
		time.Sleep(20 * time.Millisecond)
	}
	if ctx.Err() != nil {
		t.Fatal("chat.send never got its turn")
	}
	cancel()
	<-sent
}
