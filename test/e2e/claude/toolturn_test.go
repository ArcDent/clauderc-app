//go:build e2e

package claude

import (
	"encoding/json"
	"fmt"
	"os"
	"path/filepath"
	"strings"
	"testing"
	"time"
	"unicode"

	"clauderc/internal/protocol"
)

func TestToolTurnPartial(t *testing.T) {
	ws := workspace(t, "toolturn")
	if err := os.WriteFile(filepath.Join(ws, "a.txt"), []byte("hello\n"), 0o644); err != nil {
		t.Fatal(err)
	}
	s := launchAt(t, "toolturn", plain, ws, false)
	var sc protocol.TermScreen
	s.x.must(t, protocol.MethodTermOpen, protocol.TermOpenRequest{SessionID: s.id}, &sc)
	defer s.x.call(t, protocol.MethodTermClose, protocol.TermCloseRequest{SessionID: s.id})
	s.x.must(t, protocol.MethodChatOpen, protocol.ChatOpenRequest{SessionID: s.id}, nil)
	seenScreens := map[string]bool{}
	sample := func(lines []string) {
		if os.Getenv("CLAUDERC_E2E_SAVE_SAMPLES") != "1" {
			return
		}
		screen := strings.Join(lines, "\n")
		tool := false
		for _, word := range []string{"⎿", "shell command", "pattern", " file", "Glob(", "Grep(", "Read(", "Bash(", "Update(", "Write("} {
			tool = tool || strings.Contains(screen, word)
		}
		// Timers tick every second; one sample per drawing of the turn is enough.
		key := toolRegion(lines)
		if !tool || seenScreens[key] {
			return
		}
		seenScreens[key] = true
		saveScreenSample(t, s, "chat", fmt.Sprintf("tool-341-e2e-%03d", len(seenScreens)), screen)
	}
	totalPartials := 0
	for round, msg := range []string{
		"先回复一句“我先找找。”，然后依次用 Glob 工具找 *.txt、用 Grep 工具搜 hello、用 Read 工具读 a.txt、用 Bash 运行 sleep 4，这几次调用之间不要说话，最后用一句话总结",
		"用 Edit 工具把 a.txt 里的 hello 改成 bye，然后只回复 好了",
	} {
		mark := s.mark()
		s.x.mu.Lock()
		seen := len(s.x.events)
		s.x.mu.Unlock()
		var partials []string
		collect := func() {
			s.x.mu.Lock()
			events := append([]protocol.Envelope(nil), s.x.events[seen:]...)
			seen = len(s.x.events)
			s.x.mu.Unlock()
			for _, e := range events {
				switch e.Method {
				case protocol.EventChatState:
					var state protocol.ChatStateEvent
					if json.Unmarshal(e.Body, &state) == nil && state.SessionID == s.id && state.Partial != "" {
						partials = append(partials, state.Partial)
					}
				case protocol.EventTermScreen:
					var screen protocol.TermScreen
					if json.Unmarshal(e.Body, &screen) == nil && screen.SessionID == s.id {
						sample(screen.Lines)
					}
				}
			}
		}
		s.send(msg)
		tick := time.NewTicker(100 * time.Millisecond)
		approved := map[string]bool{}
		done := time.Time{}
		for deadline := time.Now().Add(3 * time.Minute); ; <-tick.C {
			var res protocol.ChatOpenResponse
			s.x.must(t, protocol.MethodChatOpen, protocol.ChatOpenRequest{SessionID: s.id}, &res)
			if res.Partial != "" {
				partials = append(partials, res.Partial)
			}
			s.x.must(t, protocol.MethodTermOpen, protocol.TermOpenRequest{SessionID: s.id}, &sc)
			sample(sc.Lines)
			collect()
			if p := res.Pending; p != nil && p.Kind == protocol.PendingPermission && !approved[p.ToolUseID] {
				s.x.must(t, protocol.MethodChatAnswer, protocol.ChatAnswerRequest{SessionID: s.id, ToolUseID: p.ToolUseID, Decision: protocol.DecisionAllow}, nil)
				approved[p.ToolUseID] = true
			}
			if s.mark() > mark && s.lastIs("assistant") && s.unanswered() == "" && (res.State == protocol.StateIdle || res.State == protocol.StatePending && res.Pending == nil) {
				if done.IsZero() {
					done = time.Now()
				}
				if time.Since(done) >= time.Second {
					break
				}
			} else {
				done = time.Time{}
			}
			if time.Now().After(deadline) {
				tick.Stop()
				t.Fatalf("第 %d 轮工具调用未结束", round+1)
			}
		}
		tick.Stop()
		collect()
		totalPartials += len(partials)
		at := s.waitUser(msg, mark, 15*time.Second)
		var replies []string
		tool, result, replyAfterTool := false, false, false
		for _, e := range s.entries()[at+1:] {
			result = result || len(blocks(e, "tool_result")) > 0
			if e["type"] != "assistant" || e["isApiErrorMessage"] == true {
				continue
			}
			tool = tool || len(blocks(e, "tool_use")) > 0
			for _, b := range blocks(e, "text") {
				body, _ := b["text"].(string)
				if body != "" {
					replies = append(replies, toolTurnText(body))
					replyAfterTool = replyAfterTool || tool && result
				}
			}
		}
		if !tool || !replyAfterTool {
			t.Fatalf("第 %d 轮有工具调用=%v，工具返回后有回复=%v", round+1, tool, replyAfterTool)
		}
		for _, partial := range partials {
			flat, matched := toolTurnText(partial), false
			for _, reply := range replies {
				matched = matched || strings.HasPrefix(reply, flat)
			}
			if !matched {
				t.Errorf("第 %d 轮半截回复 %q 不是本轮任何一段 assistant 文字的前缀", round+1, partial)
			}
		}
		t.Logf("第 %d 轮收集了 %d 条非空半截回复", round+1, len(partials))
	}
	if totalPartials == 0 {
		t.Error("两轮都没有收集到非空半截回复")
	}
}

// The transcript, not tool labels on screen, is the source of reply text.
func toolTurnText(text string) string {
	return strings.Map(func(r rune) rune {
		// The screen draws Markdown, so `code` shows without its backticks.
		if unicode.IsSpace(r) || unicode.IsPunct(r) || unicode.IsSymbol(r) {
			return -1
		}
		return r
	}, text)
}

// toolRegion is the screen between the last prompt and the status line, with
// numbers dropped, so a ticking timer does not make a new sample.
func toolRegion(lines []string) string {
	start := 0
	for i, l := range lines {
		if strings.HasPrefix(l, "❯ ") && (i == 0 || !strings.HasPrefix(lines[i-1], "─")) {
			start = i
		}
	}
	var region []string
	for _, l := range lines[start:] {
		if r := []rune(strings.TrimSpace(l)); strings.HasPrefix(l, "─") || len(r) > 1 && strings.ContainsRune(spinnerGlyphs, r[0]) && r[1] == ' ' {
			break
		}
		region = append(region, strings.Map(func(r rune) rune {
			if unicode.IsDigit(r) {
				return -1
			}
			return r
		}, l))
	}
	return strings.Join(region, "\n")
}
