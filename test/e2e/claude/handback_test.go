//go:build e2e

package claude

import (
	"bytes"
	"fmt"
	"image/color"
	"slices"
	"strings"
	"testing"
	"time"

	"clauderc/internal/agent/attach"
	"clauderc/internal/protocol"
)

const interruptMarker = "[Request interrupted by user]"

func interruptBeforeOutput(t *testing.T, name, msg string, send func(*session)) (*session, protocol.ChatInterruptResponse) {
	t.Helper()
	for range 2 {
		s := launch(t, name)
		m := s.mark()
		send(s)
		u := -1
		waitFor(t, 15*time.Second, "原话写进会话记录", func() bool {
			u = slices.IndexFunc(s.entries()[m:], func(e map[string]any) bool {
				if e["type"] != "user" || e["isMeta"] == true || isToolResult(e) {
					return false
				}
				return text(e) == msg || len(blocks(e, "image")) > 0 && strings.HasSuffix(text(e), msg)
			})
			return u >= 0
		})
		late := func() bool {
			return slices.ContainsFunc(s.entries()[m+u+1:], func(e map[string]any) bool {
				return e["type"] == "assistant" || e["type"] == "user" && text(e) == interruptMarker
			})
		}
		waitFor(t, 30*time.Second, "工作中或已经输出", func() bool { return s.state() == protocol.StateWorking || late() })
		if late() {
			t.Log("按 Esc 前模型已经输出")
			continue
		}
		var res protocol.ChatInterruptResponse
		s.x.must(t, protocol.MethodChatInterrupt, protocol.ChatInterruptRequest{SessionID: s.id}, &res)
		waitFor(t, 10*time.Second, "中断后空闲", func() bool { return s.state() == protocol.StateIdle })
		if res.Handback != nil || res.Notice != "" {
			return s, res
		}
		// The output or marker can reach the file just after the session goes idle.
		for until := time.Now().Add(time.Second); !late() && time.Now().Before(until); {
			time.Sleep(100 * time.Millisecond)
		}
		if !late() {
			return s, res
		}
		t.Log("Esc 到达前模型已经输出")
	}
	t.Skip("两个新会话都在 Esc 到达前已有模型输出，未能复现早中断")
	return nil, protocol.ChatInterruptResponse{}
}

func hasChatUser(s *session, msg string) bool {
	s.t.Helper()
	return slices.ContainsFunc(s.users(), func(it protocol.ChatItem) bool { return it.Text == msg })
}

func confirmHandback(t *testing.T, s *session, id string) {
	t.Helper()
	var res protocol.ChatHandbackResponse
	s.x.must(t, protocol.MethodChatHandback, protocol.ChatHandbackRequest{SessionID: s.id, ID: id, Claim: "e2e-handback"}, &res)
	if res.Result != protocol.HandbackTaken || res.Notice != "" {
		t.Fatalf("确认交还返回 %+v，want taken 且没有提示", res)
	}
	s.term(t, 15*time.Second, func(term *attach.Term) { requireEmptyPrompt(t, term) })
}

func requireEmptyPrompt(t *testing.T, term *attach.Term) {
	t.Helper()
	if !term.WaitFor(func(sc string) bool {
		rows, hidden := draftRows(sc)
		return hidden == 0 && squeeze(strings.Join(rows, "")) == "❯"
	}, 5*time.Second) {
		t.Fatalf("终端输入框未清空：\n%s", term.Screen())
	}
}

func TestInterruptQueued(t *testing.T) {
	s := launch(t, "interrupt_queued")
	m := s.mark()
	first := fmt.Sprintf(longTask, "河")
	s.send(first)
	u1 := s.waitUser(first, m, 15*time.Second)
	waitFor(t, 30*time.Second, "第一条消息在处理", func() bool { return s.state() == protocol.StateWorking })
	const second = "第二条消息：只回复 QUEUED_OK"
	var sent protocol.ChatSendResponse
	s.x.must(t, protocol.MethodChatSend, protocol.ChatSendRequest{SessionID: s.id, Text: second}, &sent)
	if !sent.Queued {
		t.Fatal("第二条消息没有排队")
	}
	saveSessionScreen(t, s, "chat", "interrupt-queued-message-341")
	var res protocol.ChatInterruptResponse
	s.x.must(t, protocol.MethodChatInterrupt, protocol.ChatInterruptRequest{SessionID: s.id}, &res)
	if res.Handback != nil {
		t.Errorf("有排队消息时不应交还原话：%+v", res.Handback)
	}
	waitFor(t, 10*time.Second, "中断后第二条消息留在聊天里", func() bool { return hasChatUser(s, second) })
	interrupted := s.waitUser(interruptMarker, u1+1, 15*time.Second)
	saveSessionScreen(t, s, "chat", "interrupt-queued-marker-341")
	u2 := s.waitUser(second, interrupted+1, 30*time.Second)
	if r := s.reply(u2, 120*time.Second); !strings.Contains(r, "QUEUED_OK") {
		t.Errorf("第二条消息的回复 %q 不含 QUEUED_OK", r)
	}
	waitFor(t, 10*time.Second, "聊天里保留已处理的第二条消息", func() bool {
		return slices.ContainsFunc(s.users(), func(it protocol.ChatItem) bool { return it.Text == second && !it.Queued })
	})
}

func TestInterruptImage(t *testing.T) {
	const msg = "不要用工具，写一篇 2000 字文章讲这张图的颜色"
	const media = "image/jpeg"
	data := jpegOf(color.RGBA{255, 0, 0, 255})
	s, res := interruptBeforeOutput(t, "interrupt_image", msg, func(s *session) {
		s.x.must(t, protocol.MethodChatSend, protocol.ChatSendRequest{SessionID: s.id, Text: msg,
			Images: []protocol.Image{{MediaType: media, Data: data}}}, nil)
	})
	offer := res.Handback
	if offer == nil || offer.Text != msg || len(offer.Images) != 1 {
		t.Fatalf("交还内容 %+v，want %q 和一张图", offer, msg)
	}
	im := offer.Images[0]
	if im.ID == "" || im.MediaType != media {
		t.Fatalf("交还图片 %+v，want 非空 ID 和 %s", im, media)
	}
	checkImage := func(stage string) {
		t.Helper()
		var got protocol.ChatImageResponse
		s.x.must(t, protocol.MethodChatImage, protocol.ChatImageRequest{SessionID: s.id, ID: im.ID}, &got)
		if got.MediaType != media || !bytes.Equal(got.Data, data) {
			t.Errorf("%s取回的图类型 %q、大小 %d 字节，want 原始 JPEG（%d 字节）", stage, got.MediaType, len(got.Data), len(data))
		}
	}
	checkImage("确认前")
	confirmHandback(t, s, offer.ID)
	for _, it := range s.users() {
		if strings.HasSuffix(it.Text, msg) {
			t.Fatal("确认交还后，聊天里仍有带图原话")
		}
	}
	checkImage("确认后")
}

func TestInterruptLongText(t *testing.T) {
	msg := "请" + strings.Repeat("写一篇两千字的文章不要使用任何工具，", 22)
	s, res := interruptBeforeOutput(t, "interrupt_long", msg, func(s *session) { s.send(msg) })
	if res.Handback == nil || res.Handback.Text != msg {
		t.Fatalf("交还内容 %+v，want 完整原话 %q", res.Handback, msg)
	}
	s.term(t, 15*time.Second, func(term *attach.Term) {
		if !term.WaitFor(func(sc string) bool {
			rows, hidden := draftRows(sc)
			return hidden == 0 && len(rows) > 1 && squeeze(strings.Join(rows, "")) == "❯"+squeeze(msg)
		}, 5*time.Second) {
			t.Fatalf("确认交还前，终端输入框里没有完整的长段原话：\n%s", term.Screen())
		}
	})
	confirmHandback(t, s, res.Handback.ID)
}

func TestInterruptHiddenText(t *testing.T) {
	const chunk = "写一篇两千字的文章不要使用任何工具，"
	const last = "这就是全部要求。"
	const repeats = 80
	msg := strings.Repeat(chunk, repeats) + last
	s, res := interruptBeforeOutput(t, "interrupt_hidden", msg, func(s *session) {
		s.term(t, 30*time.Second, func(term *attach.Term) {
			requireEmptyPrompt(t, term)
			// Type one unbroken paragraph so Claude Code cannot fold a multiline paste.
			var keys []attach.Step
			for range repeats {
				keys = append(keys, attach.Step{Keys: []byte(chunk), Wait: 40 * time.Millisecond})
			}
			if err := term.Send(append(keys, attach.Step{Keys: []byte(last)})); err != nil {
				t.Fatal(err)
			}
			if !term.WaitFor(func(sc string) bool {
				rows, _ := draftRows(sc)
				body := squeeze(strings.Join(rows, ""))
				return strings.HasSuffix(body, last) || strings.Contains(body, "[Pastedtext#")
			}, 5*time.Second) {
				t.Fatalf("终端输入框里没有写入长段文字：\n%s", term.Screen())
			}
			rows, hidden := draftRows(term.Screen())
			if n := len(rows) + hidden; n < 20 || hidden == 0 {
				t.Skipf("原话实际占 %d 行，其中 %d 行被遮住，需要至少 20 行且首行被遮住", n, hidden)
			}
			if err := term.Send([]attach.Step{{Keys: []byte("\r")}}); err != nil {
				t.Fatal(err)
			}
			// Keep this attach open until Claude Code has taken Enter.
			requireEmptyPrompt(t, term)
		})
	})
	if res.Handback != nil || res.Notice != "原话太长，留在电脑输入框里" {
		t.Errorf("中断回包 %+v，want 不交还并提示「原话太长，留在电脑输入框里」", res)
	}
	waitFor(t, 10*time.Second, "聊天里保留长段原话", func() bool { return hasChatUser(s, msg) })
	s.term(t, 15*time.Second, func(term *attach.Term) {
		if !term.WaitFor(func(sc string) bool {
			rows, hidden := draftRows(sc)
			return hidden > 0 && hidden+len(rows) >= 20 && strings.HasSuffix(squeeze(strings.Join(rows, "")), last)
		}, 5*time.Second) {
			t.Fatalf("终端输入框里没有保留长段原话：\n%s", term.Screen())
		}
	})
}

// draftRows reads the displayed rows between the two input rules and the hidden row count.
func draftRows(screen string) (rows []string, hidden int) {
	lines := strings.Split(screen, "\n")
	bottom := -1
	for i, line := range slices.Backward(lines) {
		if !strings.HasPrefix(line, "─") {
			continue
		}
		if bottom == -1 {
			if strings.TrimRight(line, "─ ") == "" {
				bottom = i
			}
			continue
		}
		_, _ = fmt.Sscanf(strings.TrimLeft(line, "─"), " ↑ %d more", &hidden)
		return lines[i+1 : bottom], hidden
	}
	return nil, 0
}

func TestSendWithTallDraft(t *testing.T) {
	s := launch(t, "send_tall_draft")
	m := s.mark()
	const msg = "只回复 DRAFT_OK"
	s.term(t, 30*time.Second, func(term *attach.Term) {
		requireEmptyPrompt(t, term)
		// Ctrl+J adds a line without sending or folding the draft as a paste.
		var keys []attach.Step
		for i := 1; i <= 30; i++ {
			keys = append(keys, attach.Step{Keys: []byte(fmt.Sprintf("草稿第%d行\x0a", i)), Wait: 40 * time.Millisecond})
		}
		if err := term.Send(keys); err != nil {
			t.Fatal(err)
		}
		if !term.WaitFor(func(sc string) bool {
			rows, hidden := draftRows(sc)
			return hidden > 0 && hidden+len(rows) >= 30 && strings.HasSuffix(squeeze(strings.Join(rows, "")), "草稿第30行")
		}, 5*time.Second) {
			t.Fatalf("没有写入 30 行草稿：\n%s", term.Screen())
		}
		s.send(msg)
		requireEmptyPrompt(t, term)
	})
	s.waitUser(msg, m, 15*time.Second)
	if got := transcriptUsers(s, m); !slices.Equal(got, []string{msg}) {
		t.Errorf("会话新增用户消息 %q，want 只有 %q", got, msg)
	}
}

func TestSendInBashMode(t *testing.T) {
	s := launch(t, "send_bash_mode")
	m := s.mark()
	const msg = "只回复 BASH_OK"
	s.term(t, 30*time.Second, func(term *attach.Term) {
		requireEmptyPrompt(t, term)
		if err := term.Send([]attach.Step{{Keys: []byte("!"), Wait: 700 * time.Millisecond}, {Keys: []byte("ls")}}); err != nil {
			t.Fatal(err)
		}
		if !term.WaitFor(func(sc string) bool {
			rows, _ := draftRows(sc)
			return squeeze(strings.Join(rows, "")) == "!ls"
		}, 5*time.Second) {
			t.Fatalf("终端输入框没有进入 bash 模式并显示 ls：\n%s", term.Screen())
		}
		s.send(msg)
		requireEmptyPrompt(t, term)
	})
	s.waitIdle(120 * time.Second)
	if got := transcriptUsers(s, m); !slices.Equal(got, []string{msg}) {
		t.Errorf("会话新增用户消息 %q，want 只有 %q", got, msg)
	}
	for _, e := range s.entries()[m:] {
		if e["type"] == "user" && strings.HasPrefix(text(e), "<bash-") {
			t.Errorf("会话记录出现了 shell 命令或输出：%q", text(e))
		}
	}
}

func TestModelsWithDraft(t *testing.T) {
	s := launch(t, "models_with_draft")
	m := s.mark()
	s.term(t, 30*time.Second, func(term *attach.Term) {
		requireEmptyPrompt(t, term)
		if err := term.Send([]attach.Step{{Keys: []byte("第一行草稿\x0a"), Wait: 40 * time.Millisecond}, {Keys: []byte("第二行草稿")}}); err != nil {
			t.Fatal(err)
		}
		if !term.WaitFor(func(sc string) bool {
			rows, _ := draftRows(sc)
			return len(rows) == 2 && squeeze(rows[0]) == "❯第一行草稿" && strings.TrimSpace(rows[1]) == "第二行草稿"
		}, 5*time.Second) {
			t.Fatalf("终端输入框里没有两行草稿：\n%s", term.Screen())
		}
		before, _ := draftRows(term.Screen())
		_, err := s.x.call(t, protocol.MethodChatModels, protocol.ChatModelsRequest{SessionID: s.id})
		if err == nil || err.Message != "电脑上的输入框里有还没发出去的字，清空以后再切模型" {
			t.Errorf("读取模型列表返回 %+v，want 草稿未清空的提示", err)
		}
		term.WaitQuiet(200*time.Millisecond, time.Second)
		after, _ := draftRows(term.Screen())
		if !slices.Equal(after, before) {
			t.Errorf("读取模型列表后输入框是 %q，want 保留 %q", after, before)
		}
	})
	if got := transcriptUsers(s, m); len(got) != 0 {
		t.Errorf("读取模型列表发出了用户消息：%q", got)
	}
}

func transcriptUsers(s *session, since int) []string {
	var users []string
	for _, e := range s.entries()[since:] {
		if e["type"] == "user" && e["isMeta"] != true && !isToolResult(e) {
			users = append(users, text(e))
		}
	}
	return users
}
