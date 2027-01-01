//go:build e2e

package claude

import (
	"fmt"
	"slices"
	"testing"
	"time"

	"clauderc/internal/protocol"
)

func TestQueueSendNow(t *testing.T) {
	const name = "queue_send_now"
	ws := workspace(t, name)
	s := start(t, name, plain, ws, false, map[protocol.ModelTier]string{protocol.ModelMain: "claude-haiku-5-5"})
	open := func() (res protocol.ChatOpenResponse) {
		t.Helper()
		s.x.must(t, protocol.MethodChatOpen, protocol.ChatOpenRequest{SessionID: s.id}, &res)
		return res
	}
	sendNow := func(last string) (res protocol.ChatSendNowResponse) {
		t.Helper()
		var through int64
		for _, it := range open().Items {
			if it.Queued && it.Text == last {
				through = it.Seq
			}
		}
		s.x.must(t, protocol.MethodChatSendNow, protocol.ChatSendNowRequest{SessionID: s.id, Through: through}, &res)
		return res
	}
	first := fmt.Sprintf(longTask, "海")
	m := s.mark()
	s.send(first)
	s.waitUser(first, m, 20*time.Second)
	waitFor(t, 90*time.Second, "长文开始输出", func() bool {
		res := open()
		return res.State == protocol.StateWorking && res.Partial != ""
	})
	const second, third = "只回复 SECOND", "只回复 THIRD"
	for _, text := range []string{second, third} {
		var res protocol.ChatSendResponse
		s.x.must(t, protocol.MethodChatSend, protocol.ChatSendRequest{SessionID: s.id, Text: text}, &res)
		if !res.Queued {
			t.Fatalf("%q 没有排队", text)
		}
	}
	if !sendNow(third).Sent {
		t.Fatal("立即发送后，目标机没有确认送达")
	}
	waitFor(t, 10*time.Second, "半截回复后按顺序出现两条已送达的消息", func() bool {
		var prompt, partial, a, b int64
		for _, it := range open().Items {
			if it.Queued {
				return false
			}
			switch it.Kind {
			case protocol.ItemAssistant:
				if prompt != 0 && a == 0 && it.Text != "" {
					partial = it.Seq
				}
			case protocol.ItemUser:
				switch it.Text {
				case first:
					prompt = it.Seq
				case second:
					a = it.Seq
				case third:
					b = it.Seq
				}
			}
		}
		return prompt > 0 && prompt < partial && partial < a && a < b
	})

	// Messages behind a slash command stay: one press sends only those before it.
	s.waitIdle(60 * time.Second)
	again := fmt.Sprintf(longTask, "山")
	m = s.mark()
	s.send(again)
	s.waitUser(again, m, 20*time.Second)
	waitFor(t, 90*time.Second, "第二篇长文开始输出", func() bool {
		res := open()
		return res.State == protocol.StateWorking && res.Partial != ""
	})
	before, after := fmt.Sprintf(longTask, "河"), "只回复 FOURTH"
	for _, text := range []string{before, "/context", after} {
		var res protocol.ChatSendResponse
		s.x.must(t, protocol.MethodChatSend, protocol.ChatSendRequest{SessionID: s.id, Text: text}, &res)
		if !res.Queued {
			t.Fatalf("%q 没有排队", text)
		}
	}
	if !sendNow(before).Sent {
		t.Fatal("夹着命令时，目标机没有确认命令前面那条送达")
	}
	var waiting []string
	for _, it := range open().Items {
		if it.Queued {
			waiting = append(waiting, it.Text)
		}
	}
	if !slices.Equal(waiting, []string{"", after}) {
		t.Fatalf("还在排队的是 %q，应当只剩命令和它后面那条", waiting)
	}

	// Now the command is in front, as one queued on the computer would be:
	// it runs, and the message behind it follows on its own.
	waitFor(t, 90*time.Second, "第三篇长文开始输出", func() bool {
		res := open()
		return res.State == protocol.StateWorking && res.Partial != ""
	})
	if !sendNow(after).Sent {
		t.Fatal("命令排在最前面时，后面那条没有跟着送达")
	}
}
