//go:build e2e

package claude

import (
	"encoding/json"
	"strings"
	"testing"
	"time"

	"clauderc/internal/agent/transcript"
	"clauderc/internal/protocol"
)

func TestKeepAlive(t *testing.T) {
	if endpoint.url != "" {
		t.Skip("缓存自动续期回归需要账户登录")
	}
	s := launchIn(t, "keepalive", shortCache)
	var screen protocol.TermScreen
	s.x.must(t, protocol.MethodTermOpen, protocol.TermOpenRequest{SessionID: s.id}, &screen)
	defer s.x.call(t, protocol.MethodTermClose, protocol.TermCloseRequest{SessionID: s.id})
	savedAnswer := false
	checkScreen := func(sc protocol.TermScreen) {
		if sc.SessionID == s.id && !savedAnswer && strings.Contains(strings.Join(sc.Lines, "\n"), "f to fork") {
			saveScreenSample(t, s, "chat", "btw-answer-341", strings.Join(sc.Lines, "\n"))
			savedAnswer = true
		}
		if sc.SessionID == s.id && strings.Contains(strings.Join(sc.Lines, "\n"), "Resume this conversation?") {
			t.Error("终端出现了恢复会话确认框")
		}
	}
	checkScreen(screen)
	checkFrames := func() {
		s.x.mu.Lock()
		for _, e := range s.x.events {
			if e.Method == protocol.EventTermScreen {
				var sc protocol.TermScreen
				if json.Unmarshal(e.Body, &sc) == nil {
					checkScreen(sc)
				}
			}
		}
		s.x.mu.Unlock()
	}
	defer func() {
		checkFrames()
		// Only what the user sent counts: the loaded memory may mention /btw.
		for _, e := range s.entries() {
			if e["type"] == "user" && strings.Contains(text(e), "/btw") {
				t.Error("会话记录里出现了 /btw")
			}
		}
	}()
	replyUsage := func(since int) (map[string]any, map[string]any) {
		t.Helper()
		entries := s.entries()
		for i := len(entries) - 1; i >= since; i-- {
			e := entries[i]
			if e["type"] != "assistant" || e["isSidechain"] == true {
				continue
			}
			m, _ := e["message"].(map[string]any)
			if u, ok := m["usage"].(map[string]any); ok {
				return e, u
			}
		}
		t.Fatal("回复没有 usage")
		return nil, nil
	}
	first, u := replyUsage(0)
	if first["promptCacheRequested"] != "5m" {
		t.Fatalf("第一条回复的 promptCacheRequested = %v，预期 5m", first["promptCacheRequested"])
	}
	tokens := func(u map[string]any, key string) int { n, _ := u[key].(float64); return int(n) }
	prompt := tokens(u, "input_tokens") + tokens(u, "cache_creation_input_tokens") + tokens(u, "cache_read_input_tokens")
	if prompt <= 0 {
		t.Fatal("第一条回复没有提示 token")
	}
	tail, err := transcript.TailOf(s.path)
	if err != nil || tail.Cache == nil || tail.Cache.TTL != protocol.CacheTTL5m || tail.Cache.RequestAt.IsZero() {
		t.Fatalf("第一条回复的缓存 = %+v, %v", tail.Cache, err)
	}
	mark := s.mark()
	s.x.must(t, protocol.MethodChatKeepAlive, protocol.ChatKeepAliveRequest{SessionID: s.id, Mode: protocol.KeepAlive1h, LeadMinutes: 1}, nil)
	waitFor(t, 5*time.Minute, "自动续期发出并关闭回答框", func() bool {
		s.x.mu.Lock()
		defer s.x.mu.Unlock()
		for i := len(s.x.events) - 1; i >= 0; i-- {
			e := s.x.events[i]
			if e.Method != protocol.EventChatState {
				continue
			}
			var state protocol.ChatStateEvent
			if json.Unmarshal(e.Body, &state) != nil || state.SessionID != s.id {
				continue
			}
			c := state.Cache
			return c != nil && c.KeepAlive != nil && c.KeepAlive.Last != nil && c.KeepAlive.Last.Skipped == ""
		}
		return false
	})
	time.Sleep(time.Until(tail.Cache.RequestAt.Add(6*time.Minute + 30*time.Second)))
	// Another request during the wait would also explain a cache hit.
	for _, e := range s.entries()[mark:] {
		if e["isSidechain"] != true && (e["type"] == "assistant" || e["subtype"] == "away_summary") {
			t.Fatal("等待期间有其他缓存请求，不能判定是自动续期续上的")
		}
	}
	checkFrames()
	if t.Failed() {
		t.FailNow()
	}
	const msg = "只回复 SECOND"
	s.send(msg)
	i := s.waitUser(msg, mark, 15*time.Second)
	s.reply(i, 120*time.Second)
	_, u = replyUsage(i + 1)
	read := tokens(u, "cache_read_input_tokens")
	if read*10 < prompt*9 {
		t.Fatalf("第二条回复读缓存 %d token，不足上一次提示 %d token 的 90%%", read, prompt)
	}
}
