package chat_test

import (
	"context"
	"encoding/json"
	"fmt"
	"os"
	"path/filepath"
	"strconv"
	"strings"
	"sync"
	"sync/atomic"
	"testing"
	"time"

	"clauderc/internal/agent"
	"clauderc/internal/agent/chat"
	"clauderc/internal/agent/fakeattach"
	"clauderc/internal/protocol"
)

// blockedOn makes the session blocked on a tool_use with the given input.
func (f *fixture) blockedOn(t *testing.T, id, name, input string) {
	t.Helper()
	f.appendTranscript(t, `{"type":"assistant","message":{"role":"assistant","content":[{"type":"tool_use","id":"`+id+`","name":"`+name+`","input":`+input+`}]}}`+"\n")
	f.setAgents(t, "waiting", "blocked", "7")
}

const (
	multiSelectInput = `{"questions":[{"question":"你喜欢哪些水果？","header":"水果","multiSelect":true,"options":[{"label":"苹果","description":""},{"label":"香蕉","description":""},{"label":"樱桃","description":""},{"label":"葡萄","description":""}]}]}`
	twoQuestionInput = `{"questions":[{"question":"你喜欢哪种颜色？","header":"颜色","multiSelect":false,"options":[{"label":"红","description":""},{"label":"绿","description":""},{"label":"蓝","description":""}]},` +
		`{"question":"你喜欢哪种动物？","header":"动物","multiSelect":false,"options":[{"label":"猫","description":""},{"label":"狗","description":""}]}]}`
)

func TestAnswerRejectsChangedPending(t *testing.T) {
	t.Parallel()
	f := newFixture(t, setup{})
	// Nothing pending at all.
	res := f.call(t, "c1", protocol.MethodChatAnswer, protocol.ChatAnswerRequest{SessionID: shortID, ToolUseID: "toolu_p1", Decision: protocol.DecisionAllow})
	if res.Error == nil || res.Error.Code != protocol.CodePendingChanged {
		t.Fatalf("idle session: error %+v", res.Error)
	}
	// A different prompt is pending now.
	f.blockedOn(t, "toolu_p2", "Bash", `{"command":"touch b.txt"}`)
	res = f.call(t, "c1", protocol.MethodChatAnswer, protocol.ChatAnswerRequest{SessionID: shortID, ToolUseID: "toolu_p1", Decision: protocol.DecisionAllow})
	if res.Error == nil || res.Error.Code != protocol.CodePendingChanged {
		t.Fatalf("other prompt: error %+v", res.Error)
	}
	if got := f.keyLog(); got != "" {
		t.Fatalf("keys sent: %q", got)
	}
}

func TestAnswerChecksHighlightedRow(t *testing.T) {
	t.Parallel()
	const prompt = "哪种水果？"
	const single = `{"questions":[{"question":"哪种水果？","options":[{"label":"苹果"},{"label":"香蕉和蓝莓的组合"}]}]}`
	q := prompt + "\n❯ 1. 苹果\n  2. 香蕉和蓝莓的组合\n  3. Type something."
	for _, tc := range []struct {
		name, after string
		ok          bool
	}{
		{"permission", editPrompt, false}, {"wrong row", q, false}, {"wrong label", prompt + "\n❯ 2. 桃子", false},
		{"wrong pending", prompt + "\n❯ 2. 香蕉和蓝莓的组合", false},
		{"wrapped", "│ 哪种\n│ 水果？\n│ ❯ 2. 香蕉和\n│ 蓝莓的组合", true},
		{"truncated", prompt + "\n❯ 2. 香蕉和蓝…", true},
	} {
		t.Run(tc.name, func(t *testing.T) {
			t.Parallel()
			change := `cat "$d/1"`
			if tc.name == "wrong pending" {
				change += `; printf '%s\n' '{"type":"assistant","message":{"role":"assistant","content":[{"type":"tool_use","id":"other","name":"Bash","input":{"command":"pwd"}}]}}' >> "$FAKE_ATTACH_TRANSCRIPT"`
			}
			f := newFixture(t, setup{opts: keyScreens(t, q, `B) `+change+` ;;`, tc.after)})
			f.blockedOn(t, "ask", "AskUserQuestion", single)
			r := f.call(t, "one", protocol.MethodChatAnswer, protocol.ChatAnswerRequest{SessionID: shortID, ToolUseID: "ask", Answers: []protocol.Answer{{Selected: []int{1}}}})
			want := down
			if tc.ok {
				want += "\r"
			}
			wantCode := protocol.CodeScreenUnrecognized
			if tc.name == "wrong pending" {
				wantCode = protocol.CodePendingChanged
			}
			if (r.Error == nil) != tc.ok || r.Error != nil && r.Error.Code != wantCode || f.keyLog() != want {
				t.Fatalf("response = %+v, keys = %q", r, f.keyLog())
			}
		})
	}
	t.Run("custom", func(t *testing.T) {
		t.Parallel()
		f := newFixture(t, setup{opts: keyScreens(t, q, `B) n=$((${n:-0}+1)); cat "$d/$n" ;; x) cat "$d/3" ;;`, prompt+"\n❯ 2. 香蕉和蓝莓的组合", prompt+"\n❯ 3. Type something.", prompt+"\n❯ 3. mix")})
		f.blockedOn(t, "ask", "AskUserQuestion", single)
		f.ok(t, "one", protocol.MethodChatAnswer, protocol.ChatAnswerRequest{SessionID: shortID, ToolUseID: "ask", Answers: []protocol.Answer{{Custom: "mix"}}})
		if f.keyLog() != down+down+"mix\r" {
			t.Fatal(f.keyLog())
		}
	})
	t.Run("already checked", func(t *testing.T) {
		t.Parallel()
		f := newFixture(t, setup{screen: questionScreen("你喜欢哪些水果？", "❯ 1. [✔] 苹果")})
		f.blockedOn(t, "ask", "AskUserQuestion", multiSelectInput)
		r := f.call(t, "one", protocol.MethodChatAnswer, protocol.ChatAnswerRequest{SessionID: shortID, ToolUseID: "ask", Answers: []protocol.Answer{{Selected: []int{0}}}})
		if r.Error == nil || r.Error.Code != protocol.CodeScreenUnrecognized || f.keyLog() != "" {
			t.Fatalf("response = %+v, keys = %q", r, f.keyLog())
		}
	})
	t.Run("review on cancel", func(t *testing.T) {
		t.Parallel()
		q1, q2, _ := answerScreens()
		f := newFixture(t, setup{opts: stepAttach(t, q1, q2, questionScreen("Review your answers", "  1. Submit answers", "❯ 2. Cancel"))})
		f.blockedOn(t, "ask", "AskUserQuestion", twoQuestionInput)
		r := f.call(t, "one", protocol.MethodChatAnswer, protocol.ChatAnswerRequest{SessionID: shortID, ToolUseID: "ask", Answers: []protocol.Answer{{Selected: []int{1}}, {Selected: []int{1}}}})
		if r.Error == nil || r.Error.Code != protocol.CodeScreenUnrecognized || f.keyLog() != down+"\r"+down+"\r" {
			t.Fatalf("response = %+v, keys = %q", r, f.keyLog())
		}
	})
}

func TestAnswerPermission(t *testing.T) {
	t.Parallel()
	for _, c := range []struct {
		decision protocol.Decision
		keys     string
	}{{protocol.DecisionAllow, "\r"}, {protocol.DecisionDeny, "\x1b"}} {
		f := newFixture(t, setup{screen: promptScreen})
		f.blockedOn(t, "toolu_p1", "Bash", `{"command":"touch marker.txt"}`)
		f.ok(t, "c1", protocol.MethodChatAnswer, protocol.ChatAnswerRequest{SessionID: shortID, ToolUseID: "toolu_p1", Decision: c.decision})
		if got := f.keyLog(); got != c.keys {
			t.Errorf("%s: keys %q, want %q", c.decision, got, c.keys)
		}
	}
}

func TestAnswerNumberedQuestion(t *testing.T) {
	t.Parallel()
	const q = "按什么顺序？\n1. 先备份\n2. 再发布"
	f := newFixture(t, setup{screen: q + "\n❯ 1. 确定"})
	f.blockedOn(t, "ask", "AskUserQuestion", fmt.Sprintf(`{"questions":[{"question":%q,"options":[{"label":"确定"}]}]}`, q))
	f.ok(t, "one", protocol.MethodChatAnswer, protocol.ChatAnswerRequest{SessionID: shortID, ToolUseID: "ask", Answers: []protocol.Answer{{Selected: []int{0}}}})
	if keys := f.keyLog(); keys != "\r" {
		t.Fatal(keys)
	}
}

func TestAnswerCustomBeforeTyping(t *testing.T) {
	t.Parallel()
	const question = "怎么命名？"
	const form = `{"questions":[{"question":"怎么命名？","options":[{"label":"默认"}]}]}`
	const first = question + "\n❯ 1. 默认\n  2. Type something."
	const editing = question + "\n  1. 默认\n❯ 2. Type something."
	for _, tc := range []struct {
		name, after string
		ok          bool
	}{{"permission", editPrompt, false}, {"wrong row", first, false}, {"wrong pending", editing, false}, {"double space", editing, true}, {"spaces removed", editing, false}} {
		t.Run(tc.name, func(t *testing.T) {
			t.Parallel()
			draw := `cat "$d/1"`
			if tc.name == "wrong pending" {
				draw += `; printf '%s\n' '{"type":"assistant","message":{"role":"assistant","content":[{"type":"tool_use","id":"other","name":"Bash","input":{"command":"pwd"}}]}}' >> "$FAKE_ATTACH_TRANSCRIPT"`
			}
			shown := "a  b"
			if tc.name == "spaces removed" {
				shown = "ab"
			}
			f := newFixture(t, setup{opts: keyScreens(t, first, `B) `+draw+` ;; b) cat "$d/2" ;;`, tc.after, question+"\n❯ 2. "+shown)})
			f.blockedOn(t, "ask", "AskUserQuestion", form)
			r := f.call(t, "one", protocol.MethodChatAnswer, protocol.ChatAnswerRequest{SessionID: shortID, ToolUseID: "ask", Answers: []protocol.Answer{{Custom: "a  b"}}})
			want := down
			if tc.ok {
				want += "a  b\r"
			}
			if tc.name == "spaces removed" {
				want += "a  b"
			}
			wantCode := protocol.CodeScreenUnrecognized
			if tc.name == "wrong pending" {
				wantCode = protocol.CodePendingChanged
			}
			if (r.Error == nil) != tc.ok || r.Error != nil && r.Error.Code != wantCode || f.keyLog() != want {
				t.Fatalf("response=%+v keys=%q", r, f.keyLog())
			}
		})
	}
}

func TestAnswerChecksAllSelectionsBeforeRight(t *testing.T) {
	t.Parallel()
	for _, apple := range []string{"☐", "☒"} {
		t.Run(apple, func(t *testing.T) {
			t.Parallel()
			fruit := func(row string) string {
				return questionScreen("你喜欢哪些水果？", "1. "+apple+" 苹果", "       苹果", "❯ 2. "+row+" 香蕉", "       香蕉", "3. [ ] 樱桃", "4. [ ] 葡萄", "5. [ ] Type something")
			}
			_, _, review := answerScreens()
			f := newFixture(t, setup{opts: keyScreens(t, questionScreen("你喜欢哪些水果？", "❯ 1. [ ] 苹果"), `B) cat "$d/3" ;; "$(printf '\r')") cat "$d/1" ;; C) cat "$d/2" ;;`, fruit("☑"), review, fruit("[ ]"))})
			f.blockedOn(t, "ask", "AskUserQuestion", multiSelectInput)
			res := f.call(t, "one", protocol.MethodChatAnswer, protocol.ChatAnswerRequest{SessionID: shortID, ToolUseID: "ask", Answers: []protocol.Answer{{Selected: []int{1}}}})
			want := down + "\r"
			if apple == "☐" {
				want += "\x1b[C\r"
				if res.Error != nil {
					t.Fatal(res.Error)
				}
			} else if res.Error == nil || res.Error.Code != protocol.CodeScreenUnrecognized {
				t.Fatalf("error = %+v", res.Error)
			}
			if got := f.keyLog(); got != want {
				t.Fatalf("keys = %q, want %q", got, want)
			}
		})
	}
}

func TestAnswerQuestions(t *testing.T) {
	t.Parallel()
	cases := []struct {
		name, input string
		answers     []protocol.Answer
		keys        string
	}{
		// RESULTS.md multi_select: 2nd and 4th option.
		{"multi select", multiSelectInput, []protocol.Answer{{Selected: []int{1, 3}}}, "\x1b[B\r\x1b[B\x1b[B\r\x1b[C\r"},
		// RESULTS.md multi_question: 2nd option of each question.
		{"two questions", twoQuestionInput, []protocol.Answer{{Selected: []int{1}}, {Selected: []int{1}}}, "\x1b[B\r\x1b[B\r\r"},
	}
	for _, c := range cases {
		q1, q2, review := answerScreens()
		opts := stepAttach(t, q1, q2, review)
		if c.name == "multi select" {
			fruit := func(row string) string { return questionScreen("你喜欢哪些水果？", row) }
			opts = keyScreens(t, fruit("❯ 1. [ ] 苹果"), `B|"$(printf '\r')"|C) n=$((${n:-0}+1)); [ ! -f "$d/$n" ] || cat "$d/$n" ;;`, fruit("❯ 2. [ ] 香蕉"), fruit("❯ 2. [✔] 香蕉"), fruit("❯ 3. [ ] 樱桃"), fruit("❯ 4. [ ] 葡萄"), fruit("1. [ ] 苹果\n2. [✔] 香蕉\n3. [ ] 樱桃\n❯ 4. [✔] 葡萄\n5. [ ] Type something"), review)
		}
		f := newFixture(t, setup{opts: opts})
		f.blockedOn(t, "toolu_q1", "AskUserQuestion", c.input)
		f.ok(t, "c1", protocol.MethodChatAnswer, protocol.ChatAnswerRequest{SessionID: shortID, ToolUseID: "toolu_q1", Answers: c.answers})
		if got := f.keyLog(); got != c.keys {
			t.Errorf("%s: keys %q, want %q", c.name, got, c.keys)
		}
	}

	f := newFixture(t, setup{})
	f.blockedOn(t, "toolu_q1", "AskUserQuestion", twoQuestionInput)
	for _, bad := range []protocol.ChatAnswerRequest{
		{SessionID: shortID, ToolUseID: "toolu_q1", Answers: []protocol.Answer{{Selected: []int{1}}}},
		{SessionID: shortID, ToolUseID: "toolu_q1", Decision: protocol.DecisionAllow},
	} {
		res := f.call(t, "c1", protocol.MethodChatAnswer, bad)
		if res.Error == nil || res.Error.Code != protocol.CodeInvalidParams {
			t.Errorf("answer %+v: error %+v", bad, res.Error)
		}
	}
	if got := f.keyLog(); got != "" {
		t.Fatalf("keys sent for bad answers: %q", got)
	}
}

// Esc only goes out while the session works: in a dialog or a pending
// prompt it would close or deny something else.
func TestInterrupt(t *testing.T) {
	t.Parallel()
	f := newFixture(t, setup{status: "busy", state: "working", attachEnv: []string{fakeattach.BusyEnv()}})
	f.ok(t, "c1", protocol.MethodChatInterrupt, protocol.ChatInterruptRequest{SessionID: shortID})
	if got := f.keyLog(); got != "\x1b" {
		t.Fatalf("working session: keys %q", got)
	}

	f = newFixture(t, setup{})
	f.ok(t, "c1", protocol.MethodChatInterrupt, protocol.ChatInterruptRequest{SessionID: shortID})
	f.blockedOn(t, "toolu_p1", "Bash", `{"command":"touch marker.txt"}`)
	f.ok(t, "c1", protocol.MethodChatInterrupt, protocol.ChatInterruptRequest{SessionID: shortID})
	if got := f.keyLog(); got != "" {
		t.Fatalf("idle and pending sessions: keys %q", got)
	}
}

// With the /model picker open on the computer, an Enter typed from the
// phone would land on the list and save the default model (RESULTS.md),
// so chat.send and chat.answer refuse without typing anything.
func TestEnterRefusedWhilePickerOpen(t *testing.T) {
	t.Parallel()
	f := newFixture(t, setup{replay: "picker"})
	res := f.call(t, "c1", protocol.MethodChatSend, protocol.ChatSendRequest{SessionID: shortID, Text: "你好"})
	if res.Error == nil || res.Error.Code != protocol.CodeInvalidParams || !strings.Contains(res.Error.Message, "选择界面") {
		t.Errorf("send: error %+v, want invalidParams about the picker", res.Error)
	}
	f.blockedOn(t, "toolu_p1", "Bash", `{"command":"touch marker.txt"}`)
	res = f.call(t, "c1", protocol.MethodChatAnswer, protocol.ChatAnswerRequest{SessionID: shortID, ToolUseID: "toolu_p1", Decision: protocol.DecisionAllow})
	if res.Error == nil || res.Error.Code != protocol.CodeInvalidParams || !strings.Contains(res.Error.Message, "选择界面") {
		t.Errorf("answer: error %+v, want invalidParams about the picker", res.Error)
	}
	if got := f.keyLog(); got != "" {
		t.Fatalf("keys sent with the picker open: %q", got)
	}
}

// On the recorded input screen a message is typed as usual.
func TestEnterAllowedOnPromptScreen(t *testing.T) {
	t.Parallel()
	f := newFixture(t, setup{replay: "mode-default2"})
	// The replay does not write the transcript, so delivery is not seen.
	res := f.call(t, "c1", protocol.MethodChatSend, protocol.ChatSendRequest{SessionID: shortID, Text: "你好"})
	if res.Error == nil || res.Error.Code != protocol.CodeNotDelivered {
		t.Errorf("send: error %+v, want notDelivered after typing", res.Error)
	}
	if got, want := f.keyLog(), "\x1b[200~你好\x1b[201~\r"; got != want {
		t.Fatalf("keys %q, want %q", got, want)
	}
}

const openPicker = "\x1b[200~/model\x1b[201~\r"

func TestModels(t *testing.T) {
	t.Parallel()
	f := newFixture(t, setup{})
	var res protocol.ChatModelsResponse
	if err := json.Unmarshal(f.ok(t, "c1", protocol.MethodChatModels, protocol.ChatModelsRequest{SessionID: shortID}), &res); err != nil {
		t.Fatal(err)
	}
	// The fake shows the picker recorded from Claude Code 2.1.323, where
	// two entries share a name.
	want := []protocol.ModelOption{
		{ID: "Default (recommended)", Label: "Default (recommended)", Description: "Use the default model (currently deepseek-v4.1-flash[1m]) · Set by ANTHROPIC_DEFAULT_MODEL"},
		{ID: "Opus 5.5", Label: "Opus 5.5", Description: "Custom Opus model (claude-opus-5-5[1M])"},
		{ID: "gpt-6-astra-cc-format[1M]", Label: "gpt-6-astra-cc-format[1M]", Description: "Custom Fable model"},
		{ID: "deepseek-v4.1-flash[1M]#4", Label: "deepseek-v4.1-flash[1M]", Description: "Custom Sonnet model (1M context)"},
		{ID: "glm-5.3-flash[1M]", Label: "glm-5.3-flash[1M]", Description: "Custom Haiku model"},
		{ID: "deepseek-v4.1-flash[1M]#6", Label: "deepseek-v4.1-flash[1M]", Description: "Custom model", Current: true},
	}
	if len(res.Models) != len(want) {
		t.Fatalf("models = %+v", res.Models)
	}
	for i := range want {
		if res.Models[i] != want[i] {
			t.Errorf("model %d = %+v, want %+v", i, res.Models[i], want[i])
		}
	}
	if got := f.keyLog(); got != openPicker+"\x1b" {
		t.Fatalf("keys %q, want the picker opened and left with Esc", got)
	}
}

func TestModelOpsLeaveComputerDraftAlone(t *testing.T) {
	t.Parallel()
	const want = "电脑上的输入框里有还没发出去的字，清空以后再切模型"
	for _, c := range []struct{ name, text string }{
		{"one line", "电脑草稿"},
		{"two lines", "电脑草稿\n第二行"},
		{"30 lines", strings.Repeat("电脑草稿\n", 29) + "第30行"},
		{"bash", "! ls -la"},
		{"empty bash", "!"},
	} {
		for _, op := range []struct {
			method protocol.Method
			body   any
		}{
			{protocol.MethodChatModels, protocol.ChatModelsRequest{SessionID: shortID}},
			{protocol.MethodChatSetModel, protocol.ChatSetModelRequest{SessionID: shortID, Model: "Opus 5.5"}},
		} {
			t.Run(c.name+"/"+string(op.method), func(t *testing.T) {
				t.Parallel()
				f := newFixture(t, setup{attachEnv: []string{fakeattach.InputEnv(c.text)}})
				r := f.call(t, "c1", op.method, op.body)
				if got := f.keyLog(); r.Error == nil || r.Error.Code != protocol.CodeRewindFailed || r.Error.Message != want || got != "" {
					t.Errorf("error = %+v, keys = %q; want draft error and no keys", r.Error, got)
				}
			})
		}
	}
}

func TestModelScreenChanges(t *testing.T) {
	t.Parallel()
	for _, tc := range []struct{ name, keys string }{
		{"edit", strings.TrimSuffix(openPicker, "\r")}, {"cursor", openPicker + up + esc},
		{"no", openPicker + up + "s"}, {"other model", openPicker + up + "s\r"}, {"sticky", openPicker + up + "s"},
	} {
		t.Run(tc.name, func(t *testing.T) {
			t.Parallel()
			f := newFixture(t, setup{attachEnv: []string{"FAKE_ATTACH_MODEL_CHANGE=" + tc.name}})
			r := f.call(t, "one", protocol.MethodChatSetModel, protocol.ChatSetModelRequest{SessionID: shortID, Model: "glm-5.3-flash[1M]"})
			if (r.Error == nil) != (tc.name == "other model") || f.keyLog() != tc.keys {
				t.Fatalf("response = %+v, keys = %q, want %q", r, f.keyLog(), tc.keys)
			}
			if tc.name == "sticky" && r.Error.Message != "电脑上的模型选择界面没有关上，请在终端视图里看一下" {
				t.Fatal(r.Error)
			}
		})
	}
}

func TestSetModelCurrentConfirmation(t *testing.T) {
	t.Parallel()
	const label = "Default (recommended)"
	const picker = "Select model\n❯ 1. " + label + "\n\ns to use this session only"
	const yes = "Switch model?\n❯ 1. Yes, switch to " + label + "\n  2. No"
	const hooks = "Running PreModelSwitch hooks"
	for _, tc := range []struct {
		name, screen string
		ok, late     bool
	}{
		{"latest No", yes + "\nSwitch model?\n  1. Yes, switch to Default\n❯ 2. No", false, false},
		{"picker below old Yes", yes + "\n" + picker, false, false},
		{"default display name", "Switch model?\n❯ 1. Yes, switch to Sonnet 5.5\n  2. No", true, false},
		{"hooks stuck", hooks, false, false}, {"confirm after hooks", hooks, true, true},
	} {
		t.Run(tc.name, func(t *testing.T) {
			t.Parallel()
			draw := `cat "$d/3"`
			if tc.late {
				draw += `; sleep 2.2; cat "$d/4"`
			}
			f := newFixture(t, setup{opts: keyScreens(t, inputScreen, `l) cat "$d/1" ;; "$(printf '\r')") if [ -z "$opened" ]; then opened=1;cat "$d/2";else cat "$d/0";fi ;; s) `+draw+` ;;`, handbackInput("/model"), picker, tc.screen, yes)})
			r := f.call(t, "one", protocol.MethodChatSetModel, protocol.ChatSetModelRequest{SessionID: shortID, Model: label})
			keys := openPicker + "s"
			if tc.ok {
				keys += "\r"
			}
			if (r.Error == nil) != tc.ok || r.Error != nil && r.Error.Message != "电脑上的模型选择界面没有关上，请在终端视图里看一下" || f.keyLog() != keys {
				t.Fatalf("response=%+v keys=%q", r, f.keyLog())
			}
		})
	}
}

func TestSetModelIgnoresAQuotedConfirmation(t *testing.T) {
	t.Parallel()
	const label = "Default (recommended)"
	const picker = "Select model\n❯ 1. " + label + "\n\ns to use this session only"
	quoted := "Switch model?\n❯ 1. Yes, switch to " + label + "\n  2. No\n" + inputScreen
	f := newFixture(t, setup{opts: keyScreens(t, inputScreen, `l) cat "$d/1" ;; "$(printf '\r')") cat "$d/2" ;; s) cat "$d/3" ;;`, handbackInput("/model"), picker, quoted)})
	r := f.call(t, "one", protocol.MethodChatSetModel, protocol.ChatSetModelRequest{SessionID: shortID, Model: label})
	if r.Error != nil || f.keyLog() != openPicker+"s" {
		t.Fatalf("response=%+v keys=%q, want success without Enter", r, f.keyLog())
	}
}

func TestModelsAllowsOnlyASuggestion(t *testing.T) {
	t.Parallel()
	picker := "   Select model\n\n   ❯ 1. Opus 5.5\n\n   Enter to set as default · s to use this session only · Esc to cancel"
	f := newFixture(t, setup{opts: keyScreens(t, suggestionScreen, `l) cat "$d/2" ;; "$(printf '\r')") opened=1; cat "$d/1" ;; "$(printf '\033')") [ -n "$opened" ] && cat "$d/0" ;;`, picker, handbackInput("/model"))})
	var res protocol.ChatModelsResponse
	if err := json.Unmarshal(f.ok(t, "c1", protocol.MethodChatModels, protocol.ChatModelsRequest{SessionID: shortID}), &res); err != nil {
		t.Fatal(err)
	}
	if len(res.Models) != 1 || res.Models[0].ID != "Opus 5.5" {
		t.Errorf("models = %+v, want Opus 5.5", res.Models)
	}
	if got := f.keyLog(); got != openPicker+"\x1b" {
		t.Errorf("keys %q, want the picker opened and closed without clearing input", got)
	}
}

func TestModelsReportsPickerStillOpen(t *testing.T) {
	t.Parallel()
	f := newFixture(t, setup{opts: keyScreens(t, inputScreen, `l) cat "$d/1" ;; "$(printf '\r')") cat "$d/2" ;;`, handbackInput("/model"), "Select model\n❯ 1. Opus\n\ns to use this session only")})
	r := f.call(t, "one", protocol.MethodChatModels, protocol.ChatModelsRequest{SessionID: shortID})
	if r.Error == nil || r.Error.Message != "电脑上的模型选择界面没有关上，请在终端视图里看一下" || f.keyLog() != openPicker+esc {
		t.Fatalf("response = %+v, keys = %q", r, f.keyLog())
	}
}

func TestSetModelUsesSessionOnlyKey(t *testing.T) {
	t.Parallel()
	cases := []struct {
		name    string
		env     []string
		model   string
		keys    string
		errCode protocol.ErrorCode
	}{
		// Cursor starts on entry 6; Opus 5.5 is entry 2.
		{"with confirmation", []string{fakeattach.ConfirmEnv()}, "Opus 5.5", openPicker + "\x1b[A\x1b[A\x1b[A\x1b[A" + "s" + "\r", ""},
		{"without confirmation", nil, "glm-5.3-flash[1M]", openPicker + "\x1b[A" + "s", ""},
		{"unknown model", nil, "sonnet", openPicker + "\x1b", protocol.CodeInvalidParams},
	}
	for _, c := range cases {
		f := newFixture(t, setup{attachEnv: c.env})
		res := f.call(t, "c1", protocol.MethodChatSetModel, protocol.ChatSetModelRequest{SessionID: shortID, Model: c.model})
		if c.errCode == "" && res.Error != nil || c.errCode != "" && (res.Error == nil || res.Error.Code != c.errCode) {
			t.Errorf("%s: error %+v, want %q", c.name, res.Error, c.errCode)
		}
		got := f.keyLog()
		if got != c.keys {
			t.Errorf("%s: keys %q, want %q", c.name, got, c.keys)
		}
		if strings.Contains(got, "/model ") || strings.Contains(got, "/model"+c.model) {
			t.Errorf("%s: /model sent with an argument: %q", c.name, got)
		}
		// Between opening the picker and s there is no Enter.
		if picked, _, ok := strings.Cut(strings.TrimPrefix(got, openPicker), "s"); ok && strings.Contains(picked, "\r") {
			t.Errorf("%s: Enter pressed on the list: %q", c.name, got)
		}
	}
}

func TestSetPermissionMode(t *testing.T) {
	t.Parallel()
	cases := []struct {
		name    string
		env     []string
		mode    protocol.PermissionMode
		keys    string
		errCode protocol.ErrorCode
	}{
		{"already there", nil, protocol.PermissionDefault, "\x0c", ""},
		{"two steps", nil, protocol.PermissionPlan, "\x0c\x1b[Z\x0c\x1b[Z\x0c", ""},
		{"never reached", []string{fakeattach.ModesEnv("default")}, protocol.PermissionAuto, "\x0c" + strings.Repeat("\x1b[Z\x0c", 4), protocol.CodeInternal},
		{"bypass, screen never changes", []string{fakeattach.ModesEnv("default")}, protocol.PermissionBypass, "\x0c" + strings.Repeat("\x1b[Z\x0c", 4), protocol.CodeInternal},
		{"bypass not in the cycle", nil, protocol.PermissionBypass, "\x0c" + strings.Repeat("\x1b[Z\x0c", 4), protocol.CodeInvalidParams},
		{"dontAsk", nil, "dontAsk", "", protocol.CodeInvalidParams},
	}
	for _, c := range cases {
		f := newFixture(t, setup{attachEnv: c.env})
		res := f.call(t, "c1", protocol.MethodChatSetPermissionMode, protocol.ChatSetPermissionModeRequest{SessionID: shortID, Mode: c.mode})
		if c.errCode == "" && res.Error != nil || c.errCode != "" && (res.Error == nil || res.Error.Code != c.errCode) {
			t.Errorf("%s: error %+v, want %q", c.name, res.Error, c.errCode)
		}
		if got := f.keyLog(); got != c.keys {
			t.Errorf("%s: keys %q, want %q", c.name, got, c.keys)
		}
	}
}

// With an attach the status line, not the transcript, gives the mode.
func TestPermissionModeFromScreen(t *testing.T) {
	t.Parallel()
	f := newFixture(t, setup{})
	f.ok(t, "c1", protocol.MethodChatOpen, protocol.ChatOpenRequest{SessionID: shortID})
	f.ok(t, "c1", protocol.MethodChatSetPermissionMode, protocol.ChatSetPermissionModeRequest{SessionID: shortID, Mode: protocol.PermissionAcceptEdits})
	deadline := time.After(3 * time.Second)
	for {
		e := f.nextEvent(t, protocol.EventChatState, 3*time.Second)
		var ev protocol.ChatStateEvent
		if err := json.Unmarshal(e.Body, &ev); err != nil {
			t.Fatal(err)
		}
		if ev.PermissionMode == protocol.PermissionAcceptEdits {
			return
		}
		select {
		case <-deadline:
			t.Fatalf("no chat.state with acceptEdits; last %s", e.Body)
		default:
		}
	}
}

// A chat.state the poll worked out with the old mode does not reach the
// phone after the one chat.setPermissionMode pushes: the phone's last
// chat.state has the new mode.
func TestSwitchedModeIsThePhonesLastState(t *testing.T) {
	t.Parallel()
	var armed atomic.Bool
	held, switched := make(chan struct{}, 1), make(chan struct{})
	var once sync.Once
	f := newFixture(t, setup{opts: func(o *chat.Options) {
		push := o.Push
		o.Push = agent.PusherFunc(func(e protocol.Envelope) {
			var ev protocol.ChatStateEvent
			state := e.Method == protocol.EventChatState && json.Unmarshal(e.Body, &ev) == nil
			// The poll's push of the old mode waits until the switch's
			// went out, or long enough for the switch to get there.
			if state && ev.State == protocol.StateWorking && ev.PermissionMode == protocol.PermissionDefault && armed.CompareAndSwap(true, false) {
				held <- struct{}{}
				select {
				case <-switched:
				case <-time.After(3 * time.Second):
				}
			}
			push.Push(e)
			if state && ev.PermissionMode == protocol.PermissionAcceptEdits {
				once.Do(func() { close(switched) })
			}
		})
	}})
	f.ok(t, "c1", protocol.MethodChatOpen, protocol.ChatOpenRequest{SessionID: shortID})
	armed.Store(true)
	f.setAgents(t, "busy", "working", "7")
	select {
	case <-held:
	case <-time.After(5 * time.Second):
		t.Fatal("the poll pushed no working state")
	}
	f.ok(t, "c1", protocol.MethodChatSetPermissionMode, protocol.ChatSetPermissionModeRequest{SessionID: shortID, Mode: protocol.PermissionAcceptEdits})
	time.Sleep(500 * time.Millisecond)
	var last protocol.ChatStateEvent
	for len(f.events) > 0 {
		if e := <-f.events; e.Method == protocol.EventChatState {
			if err := json.Unmarshal(e.Body, &last); err != nil {
				t.Fatal(err)
			}
		}
	}
	if last.PermissionMode != protocol.PermissionAcceptEdits {
		t.Fatalf("last chat.state = %+v, want acceptEdits", last.ChatStatus)
	}
}

func TestCommands(t *testing.T) {
	t.Parallel()
	// The session's folder holds a skill kept from the model, a symlinked
	// skill, a command in a subfolder and a skill the user cannot run; the
	// user's own folder (the fake ~/.claude) repeats a listed skill.
	cwd := t.TempDir()
	write := func(path, body string) {
		t.Helper()
		if err := os.MkdirAll(filepath.Dir(path), 0o700); err != nil {
			t.Fatal(err)
		}
		if err := os.WriteFile(path, []byte(body), 0o600); err != nil {
			t.Fatal(err)
		}
	}
	write(filepath.Join(cwd, ".claude", "skills", "batch-commit", "SKILL.md"), "---\nname: batch-commit\ndisable-model-invocation: true\ndescription: 分批提交\n---\n\n# batch-commit\n")
	elsewhere := filepath.Join(t.TempDir(), "todolist")
	write(filepath.Join(elsewhere, "SKILL.md"), "---\nname: todolist\ndescription: >\n  轻量工作流\n  写清单\n---\n")
	if err := os.Symlink(elsewhere, filepath.Join(cwd, ".claude", "skills", "todolist")); err != nil {
		t.Fatal(err)
	}
	write(filepath.Join(cwd, ".claude", "commands", "opsx", "apply.md"), "---\ndescription: \"实现变更\"\n---\nbody\n")
	write(filepath.Join(cwd, ".claude", "skills", "helper", "SKILL.md"), "---\nname: helper\nuser-invocable: false\ndescription: 只给模型用\n---\n")

	f := newFixture(t, setup{cwd: cwd})
	write(filepath.Join(f.sample, "skills", "matt-tdd", "SKILL.md"), "---\nname: matt-tdd\ndescription: 本地描述\n---\n")
	f.appendTranscript(t, `{"type":"attachment","attachment":{"type":"skill_listing","content":"- matt-tdd: Test-driven development.\n- init: Initialize a new CLAUDE.md file","names":["matt-tdd","init"]}}`+"\n")
	var res protocol.ChatCommandsResponse
	if err := json.Unmarshal(f.ok(t, "c1", protocol.MethodChatCommands, protocol.ChatCommandsRequest{SessionID: shortID}), &res); err != nil {
		t.Fatal(err)
	}
	count := map[string]int{}
	desc := map[string]string{}
	for _, c := range res.Commands {
		count[c.Name]++
		desc[c.Name] = c.Description
	}
	for _, name := range []string{"model", "compact", "init", "matt-tdd", "batch-commit", "todolist", "opsx:apply"} {
		if count[name] != 1 {
			t.Errorf("%q listed %d times", name, count[name])
		}
	}
	if count["helper"] != 0 {
		t.Errorf("a skill marked user-invocable: false is listed")
	}
	want := map[string]string{"matt-tdd": "Test-driven development.", "batch-commit": "分批提交", "todolist": "轻量工作流 写清单", "opsx:apply": "实现变更"}
	for name, d := range want {
		if desc[name] != d {
			t.Errorf("%s description %q, want %q", name, desc[name], d)
		}
	}
}

// A session launched with --setting-sources without "user", as the
// account login was before it added the user's skills back through
// --add-dir, cannot run the user's own skills and commands, so they are
// not offered; the project's and the plugins' still are.
func TestCommandsFollowSettingSources(t *testing.T) {
	t.Parallel()
	write := func(path, body string) {
		t.Helper()
		if err := os.MkdirAll(filepath.Dir(path), 0o700); err != nil {
			t.Fatal(err)
		}
		if err := os.WriteFile(path, []byte(body), 0o600); err != nil {
			t.Fatal(err)
		}
	}
	linked := filepath.Join(t.TempDir(), "user-skills")
	for _, c := range []struct {
		name               string
		flags              []string
		personal, userCmds bool
	}{
		{"plain", []string{"--model", "opus"}, true, true},
		{"no user settings", []string{"--setting-sources", "project,local", "--settings", "/x.json"}, false, false},
		{"skills added back", []string{"--setting-sources", "project,local", "--settings", "/x.json", "--add-dir", linked}, true, false},
	} {
		t.Run(c.name, func(t *testing.T) {
			cwd := t.TempDir()
			write(filepath.Join(cwd, ".claude", "skills", "batch-commit", "SKILL.md"), "---\nname: batch-commit\ndescription: 分批提交\n---\n")
			f := newFixture(t, setup{cwd: cwd})
			write(filepath.Join(f.sample, "skills", "personal", "SKILL.md"), "---\nname: personal\ndisable-model-invocation: true\ndescription: 个人技能\n---\n")
			write(filepath.Join(f.sample, "commands", "mine.md"), "---\ndescription: 个人命令\n---\nbody\n")
			demo := filepath.Join(f.sample, "plugins", "cache", "mk", "demo", "1.0.0")
			write(filepath.Join(demo, "commands", "run.md"), "---\ndescription: 运行演示\n---\nbody\n")
			write(filepath.Join(f.sample, "settings.json"), `{"enabledPlugins":{"demo@mk":true}}`)
			write(filepath.Join(f.sample, "plugins", "installed_plugins.json"), `{"version":2,"plugins":{"demo@mk":[{"scope":"user","installPath":"`+demo+`"}]}}`)
			if err := os.MkdirAll(filepath.Join(linked, ".claude"), 0o700); err != nil {
				t.Fatal(err)
			}
			_ = os.Remove(filepath.Join(linked, ".claude", "skills"))
			if err := os.Symlink(filepath.Join(f.sample, "skills"), filepath.Join(linked, ".claude", "skills")); err != nil {
				t.Fatal(err)
			}
			job, _ := json.Marshal(map[string]any{"respawnFlags": c.flags, "cwd": cwd})
			write(filepath.Join(f.sample, "jobs", shortID, "state.json"), string(job))

			var res protocol.ChatCommandsResponse
			if err := json.Unmarshal(f.ok(t, "c1", protocol.MethodChatCommands, protocol.ChatCommandsRequest{SessionID: shortID}), &res); err != nil {
				t.Fatal(err)
			}
			got := map[string]bool{}
			for _, cmd := range res.Commands {
				got[cmd.Name] = true
			}
			want := map[string]bool{"batch-commit": true, "demo:run": true, "personal": c.personal, "mine": c.userCmds}
			for name, listed := range want {
				if got[name] != listed {
					t.Errorf("%s listed = %v, want %v", name, got[name], listed)
				}
			}
		})
	}
}

func TestMethodsListsAllChatMethods(t *testing.T) {
	t.Parallel()
	h := chat.New(chat.Options{})
	defer h.Close()
	want := map[protocol.Method]bool{
		protocol.MethodChatOpen: true, protocol.MethodChatClose: true, protocol.MethodChatSend: true, protocol.MethodChatSendNow: true,
		protocol.MethodChatAnswer: true, protocol.MethodChatInterrupt: true, protocol.MethodChatModels: true,
		protocol.MethodChatHandback: true, protocol.MethodChatKeepAlive: true,
		protocol.MethodChatSetModel: true, protocol.MethodChatSetPermissionMode: true, protocol.MethodChatCommands: true,
		protocol.MethodChatToolOutput: true, protocol.MethodChatImage: true, protocol.MethodChatAutoResume: true, protocol.MethodChatRewind: true,
		protocol.MethodTermOpen: true, protocol.MethodTermKey: true, protocol.MethodTermClose: true,
	}
	got := h.Methods()
	if len(got) != len(want) {
		t.Fatalf("Methods = %v", got)
	}
	for _, m := range got {
		if !want[m] {
			t.Fatalf("Methods = %v", got)
		}
	}
}

// With the /model picker already open on the computer, the Enter after
// /model would land on the list and save the default model (RESULTS.md),
// so chat.models and chat.setModel refuse without typing anything.
func TestModelOpsRefusedWhilePickerOpen(t *testing.T) {
	t.Parallel()
	f := newFixture(t, setup{replay: "picker"})
	want := "电脑上开着模型选择界面，这时按回车会改掉默认模型；请先在电脑上关掉它再试"
	for _, c := range []struct {
		method protocol.Method
		body   any
	}{
		{protocol.MethodChatModels, protocol.ChatModelsRequest{SessionID: shortID}},
		{protocol.MethodChatSetModel, protocol.ChatSetModelRequest{SessionID: shortID, Model: "Opus 5.5"}},
	} {
		res := f.call(t, "c1", c.method, c.body)
		if res.Error == nil || res.Error.Code != protocol.CodeInvalidParams || res.Error.Message != want {
			t.Errorf("%s: error %+v, want invalidParams %q", c.method, res.Error, want)
		}
	}
	if got := f.keyLog(); got != "" {
		t.Fatalf("keys sent with the picker open: %q", got)
	}
}

func TestModelsDoesNotEscapeWhenPickerNeverShows(t *testing.T) {
	t.Parallel()
	f := newFixture(t, setup{opts: keyScreens(t, inputScreen, `l) cat "$d/1" ;; "$(printf '\r')") cat "$d/0" ;;`, handbackInput("/model"))})
	res := f.call(t, "c1", protocol.MethodChatModels, protocol.ChatModelsRequest{SessionID: shortID})
	if res.Error == nil || res.Error.Message != "电脑上的模型选择界面没有出现，已取消" {
		t.Errorf("error %+v", res.Error)
	}
	if got := f.keyLog(); got != openPicker {
		t.Fatalf("keys %q, want only /model and Enter", got)
	}
}

// promptScreen is a permission prompt: no input box, the cursor hidden.
const promptScreen = "\x1b[?25l Bash command\n\n   rm -rf build\n\n Do you want to proceed?\n ❯ 1. Yes\n   2. No"

// On a permission prompt the keys of the model and mode operations would
// answer it: /model's Enter allows it, Shift+Tab allows all edits.
func TestModelAndModeOpsRefusedOnAPrompt(t *testing.T) {
	t.Parallel()
	s := running()
	s.screen = promptScreen
	f := newFixture(t, s)
	want := "会话停在面板或对话框上，先在终端里关掉再发"
	for _, c := range []struct {
		method protocol.Method
		body   any
	}{
		{protocol.MethodChatModels, protocol.ChatModelsRequest{SessionID: shortID}},
		{protocol.MethodChatSetModel, protocol.ChatSetModelRequest{SessionID: shortID, Model: "Opus 5.5"}},
		{protocol.MethodChatSetPermissionMode, protocol.ChatSetPermissionModeRequest{SessionID: shortID, Mode: protocol.PermissionPlan}},
	} {
		res := f.call(t, "c1", c.method, c.body)
		if res.Error == nil || res.Error.Code != protocol.CodeInvalidParams || res.Error.Message != want {
			t.Errorf("%s: error %+v, want invalidParams %q", c.method, res.Error, want)
		}
	}
	if got := f.keyLog(); got != "" {
		t.Fatalf("keys sent on the prompt: %q", got)
	}
}

// A prompt that comes up while /model is typed gets neither its Enter nor
// the Esc that would deny it.
func TestModelsStopsWhenAPromptComesUp(t *testing.T) {
	t.Parallel()
	prompt := `\033[2J\033[H\033[?25l Bash command\r\n\r\n Do you want to proceed?\r\n ❯ 1. Yes\r\n   2. No`
	s := running()
	s.opts = shellAttach(`printf '────────\r\n❯\302\240\r\n────────\033[2;3H'; n=0; while :; do c=$(dd bs=1 count=1 2>/dev/null); [ -z "$c" ] && exit; printf '%s' "$c" >> "$FAKE_ATTACH_LOG"; if [ "$c" = "~" ]; then n=$((n+1)); [ $n -eq 2 ] && printf '` + prompt + `'; fi; done`)
	f := newFixture(t, s)
	res := f.call(t, "c1", protocol.MethodChatModels, protocol.ChatModelsRequest{SessionID: shortID})
	if res.Error == nil || res.Error.Message != "会话弹出了待确认，这次操作没有做完，请先处理它" {
		t.Errorf("error %+v", res.Error)
	}
	if got := f.keyLog(); got != strings.TrimSuffix(openPicker, "\r") {
		t.Fatalf("keys %q, want /model typed and nothing after it", got)
	}
}

// A request given up while the picker is open still closes it with Esc:
// left open, an Enter on the computer would save the default model.
func TestModelsClosesThePickerWhenGivenUp(t *testing.T) {
	t.Parallel()
	f := newFixture(t, setup{})
	ctx, cancel := context.WithTimeout(context.Background(), 5*time.Second)
	defer cancel()
	go func() {
		if waitLoggedKey(ctx, f.keys, openPicker) {
			// Well inside the redraw quiet the picker is read after, so the
			// read cannot finish first.
			time.Sleep(20 * time.Millisecond)
			cancel()
		}
	}()
	res := f.h.Handle(ctx, req("r-models", "c1", protocol.MethodChatModels, protocol.ChatModelsRequest{SessionID: shortID}))
	if res.Error == nil || res.Error.Message != "操作已取消" {
		t.Errorf("error = %+v, want the cancellation reported", res.Error)
	}
	if got := f.keyLog(); got != openPicker+"\x1b" {
		t.Fatalf("keys %q, want the picker opened and closed with Esc", got)
	}
}

// questionScreen is a question prompt answered in more than one step, the
// cursor hidden: its tab bar, then lines.
func questionScreen(lines ...string) string {
	return "\x1b[?25l────────\n ← ☐ 颜色  ☐ 动物  ✔ Submit →\n\n " + strings.Join(lines, "\n ") + "\n\n Enter to select · Esc to cancel"
}

// inputScreen is the input box, the cursor showing.
const inputScreen = "\x1b[?25h────────\n❯ \n────────"

// stepAttach draws screens[0], and at each Enter the next screen while
// there is one; received bytes go to the key log.
func stepAttach(t *testing.T, screens ...string) func(*chat.Options) {
	t.Helper()
	return slowStepAttach(t, 0, screens...)
}

// slowStepAttach is stepAttach drawing each next screen only delay after
// its Enter, as a slow terminal does.
func slowStepAttach(t *testing.T, delay time.Duration, screens ...string) func(*chat.Options) {
	t.Helper()
	dir := t.TempDir()
	for i, s := range screens {
		if err := os.WriteFile(filepath.Join(dir, strconv.Itoa(i)), []byte("\x1b[2J\x1b[H"+strings.ReplaceAll(s, "\n", "\r\n")), 0o600); err != nil {
			t.Fatal(err)
		}
	}
	draw := `cat "$d/$i"`
	if delay > 0 {
		draw = fmt.Sprintf(`sleep %.3f; %s`, delay.Seconds(), draw)
	}
	return shellAttach(`d='` + dir + `'; cr=$(printf '\r'); i=0; cat "$d/0"; while :; do c=$(dd bs=1 count=1 2>/dev/null); [ -z "$c" ] && exit; printf '%s' "$c" >> "$FAKE_ATTACH_LOG"; if [ "$c" = "$cr" ]; then i=$((i+1)); [ -f "$d/$i" ] && { ` + draw + `; }; elif [ "$c" = B ]; then sed 's/❯ 1\./  1./;s/  2\./❯ 2./' "$d/$i"; fi; done`)
}

// A prompt that comes up while chat.interrupt waits for the terminal would
// take its Esc as a denial: the screen is looked at once the terminal is
// held.
func TestInterruptLooksAtTheScreenWithTheTerminal(t *testing.T) {
	t.Parallel()
	prompt := `\033[2J\033[H\033[?25l Bash command\r\n\r\n Do you want to proceed?\r\n ❯ 1. Yes\r\n   2. No`
	s := running()
	// The prompt comes up as the paste of a message ends, on its second ~.
	s.opts = shellAttach(`printf '────────\r\n❯\302\240\r\n────────\033[2;3H'; n=0; while :; do c=$(dd bs=1 count=1 2>/dev/null); [ -z "$c" ] && exit; printf '%s' "$c" >> "$FAKE_ATTACH_LOG"; if [ "$c" = "~" ]; then n=$((n+1)); [ $n -eq 2 ] && printf '` + prompt + `'; fi; done`)
	f := newFixture(t, s)
	sent := make(chan protocol.Envelope, 1)
	go func() {
		sent <- f.h.Handle(context.Background(), req("r-send", "c1", protocol.MethodChatSend, protocol.ChatSendRequest{SessionID: shortID, Text: "hi"}))
	}()
	// The message holds the terminal while its pasted text is drawn.
	ctx, cancel := context.WithTimeout(context.Background(), 4*time.Second)
	defer cancel()
	if !waitLoggedKey(ctx, f.keys, "\x1b[200~") {
		t.Fatal("send did not start pasting")
	}
	res := f.call(t, "c1", protocol.MethodChatInterrupt, protocol.ChatInterruptRequest{SessionID: shortID})
	if res.Error == nil || res.Error.Message != "会话弹出了待确认，这次操作没有做完，请先处理它" {
		t.Errorf("interrupt: error %+v, want the prompt reported", res.Error)
	}
	if res := <-sent; res.Error == nil || res.Error.Message != "会话弹出了待确认，消息没有发出" {
		t.Errorf("send: error %+v", res.Error)
	}
	if got := f.keyLog(); got != "\x1b[200~hi\x1b[201~" {
		t.Fatalf("keys %q, want the message typed and no Esc", got)
	}
}

// Allowed on the computer, a tool runs while the transcript still has it
// pending; the prompt is gone from the screen, and a denial from the phone
// would interrupt the tool: no key goes out.
func TestAnswerAfterThePromptLeftTheScreen(t *testing.T) {
	t.Parallel()
	f := newFixture(t, setup{screen: inputScreen})
	f.blockedOn(t, "toolu_p1", "Bash", `{"command":"sleep 30"}`)
	res := f.call(t, "c1", protocol.MethodChatAnswer, protocol.ChatAnswerRequest{SessionID: shortID, ToolUseID: "toolu_p1", Decision: protocol.DecisionDeny})
	if res.Error == nil || res.Error.Code != protocol.CodePendingChanged {
		t.Errorf("error %+v, want pendingChanged", res.Error)
	}
	if got := f.keyLog(); got != "" {
		t.Fatalf("keys %q, want none", got)
	}
}

func TestAnswerUnreliableScreen(t *testing.T) {
	t.Parallel()
	f := newFixture(t, setup{screen: "\x1b[?1049h\x1b[201;1H"})
	f.blockedOn(t, "toolu_p1", "Bash", `{"command":"echo hi"}`)
	res := f.call(t, "c1", protocol.MethodChatAnswer, protocol.ChatAnswerRequest{SessionID: shortID, ToolUseID: "toolu_p1", Decision: protocol.DecisionAllow})
	if res.Error == nil || res.Error.Code != protocol.CodeNotDelivered || f.keyLog() != "" {
		t.Fatalf("answer: error = %+v, keys = %q", res.Error, f.keyLog())
	}
}

// A computer window smaller than 80×24 may cut a panel short: the answer is
// refused with the reason, and no key goes out.
func TestAnswerScreenTooSmall(t *testing.T) {
	t.Parallel()
	rule := strings.Repeat("─", 100)
	f := newFixture(t, setup{screen: "\x1b[?1049h\x1b[1;1H" + rule + "\x1b[3;1HDo you want to proceed?\x1b[5;1H❯ 1. Yes\x1b[20;1H"})
	f.blockedOn(t, "toolu_p1", "Bash", `{"command":"echo hi"}`)
	res := f.call(t, "c1", protocol.MethodChatAnswer, protocol.ChatAnswerRequest{SessionID: shortID, ToolUseID: "toolu_p1", Decision: protocol.DecisionAllow})
	if res.Error == nil || res.Error.Code != protocol.CodeNotDelivered || !strings.Contains(res.Error.Message, "窗口太小") || f.keyLog() != "" {
		t.Fatalf("answer: error = %+v, keys = %q", res.Error, f.keyLog())
	}
}

// Answers to more than one question go question by question, each looked
// for on the screen first: one closed elsewhere would leave the rest of the
// keys to the input box or to whatever came up.
func TestAnswerLooksForEachQuestion(t *testing.T) {
	t.Parallel()
	q1, q2, review := answerScreens()
	const changed = "待确认的内容已变化，请看最新的请求再回答"
	const unknown = "认不出电脑上的界面，请在终端视图里处理"
	cases := []struct {
		name    string
		screens []string
		keys    string
		err     string
	}{
		{"each question shows", []string{q1, q2, review}, "\x1b[B\r\x1b[B\r\r", ""},
		{"second question missing", []string{q1}, "\x1b[B\r", unknown},
		// Answered on the computer meanwhile: the input box gets no key.
		{"prompt closed", []string{q1, inputScreen}, "\x1b[B\r", changed},
		// A permission prompt that came up gets no key, not even Esc.
		{"another prompt", []string{q1, promptScreen}, "\x1b[B\r", unknown},
		// Moved on to the second question on the computer: nothing typed.
		{"first question gone", []string{q2}, "", unknown},
	}
	for _, c := range cases {
		t.Run(c.name, func(t *testing.T) {
			s := setup{opts: stepAttach(t, c.screens...)}
			f := newFixture(t, s)
			f.blockedOn(t, "toolu_q1", "AskUserQuestion", twoQuestionInput)
			res := f.call(t, "c1", protocol.MethodChatAnswer, protocol.ChatAnswerRequest{SessionID: shortID, ToolUseID: "toolu_q1",
				Answers: []protocol.Answer{{Selected: []int{1}}, {Selected: []int{1}}}})
			if c.err == "" && res.Error != nil || c.err != "" && (res.Error == nil || res.Error.Message != c.err) {
				t.Errorf("error %+v, want %q", res.Error, c.err)
			}
			if got := f.keyLog(); got != c.keys {
				t.Errorf("keys %q, want %q", got, c.keys)
			}
		})
	}
}

// answerScreens are the two questions of twoQuestionInput and the review
// page after them.
func answerScreens() (q1, q2, review string) {
	return questionScreen("你喜欢哪种颜色？", "❯ 1. 红", "  2. 绿", "  3. 蓝"),
		questionScreen("你喜欢哪种动物？", "❯ 1. 猫", "  2. 狗"),
		questionScreen("Review your answers", "● 你喜欢哪种颜色？ → 绿", "● 你喜欢哪种动物？ → 狗", "❯ 1. Submit answers", "  2. Cancel")
}

// A slow terminal draws the next question a while after the keys of the
// one before. Wait for that redraw without pressing a key. Returning to
// the input box ends the wait immediately.
func TestAnswerWaitsForTheNextQuestion(t *testing.T) {
	t.Parallel()
	q1, q2, review := answerScreens()
	cases := []struct {
		name     string
		delay    time.Duration
		screens  []string
		keys     string
		err      string
		min, max time.Duration
	}{
		{"drawn late", 1500 * time.Millisecond, []string{q1, q2, review},
			"\x1b[B\r\x1b[B\r\r", "", 3 * time.Second, 0},
		{"never drawn", 0, []string{q1},
			"\x1b[B\r", "认不出电脑上的界面，请在终端视图里处理", 3 * time.Second, 0},
		{"unreliable redraw", 0, []string{q1, "\x1b[?1049h\x1b[201;1H"},
			"\x1b[B\r", "暂时无法确认电脑上的画面，操作没有完成", 3 * time.Second, 0},
		// Sending the first answer takes about 1 second. Allow for scheduling
		// delays, but stay below the 4 seconds a full 3-second wait would take.
		{"prompt closed", 0, []string{q1, inputScreen},
			"\x1b[B\r", "待确认的内容已变化，请看最新的请求再回答", 0, 3500 * time.Millisecond},
	}
	for _, c := range cases {
		t.Run(c.name, func(t *testing.T) {
			t.Parallel()
			f := newFixture(t, setup{opts: slowStepAttach(t, c.delay, c.screens...)})
			f.blockedOn(t, "toolu_q1", "AskUserQuestion", twoQuestionInput)
			start := time.Now()
			res := f.call(t, "c1", protocol.MethodChatAnswer, protocol.ChatAnswerRequest{SessionID: shortID, ToolUseID: "toolu_q1",
				Answers: []protocol.Answer{{Selected: []int{1}}, {Selected: []int{1}}}})
			took := time.Since(start)
			if c.err == "" && res.Error != nil || c.err != "" && (res.Error == nil || res.Error.Message != c.err) {
				t.Errorf("error %+v, want %q", res.Error, c.err)
			}
			if c.name == "unreliable redraw" && (res.Error == nil || res.Error.Code != protocol.CodeNotDelivered) {
				t.Errorf("error %+v, want notDelivered", res.Error)
			}
			if got := f.keyLog(); got != c.keys {
				t.Errorf("keys %q, want %q", got, c.keys)
			}
			if took < c.min || c.max > 0 && took > c.max {
				t.Errorf("took %v, want between %v and %v", took, c.min, c.max)
			}
		})
	}
}

// Claude Code 2.1.331 realities verified against the live CLI:
//   - a fresh attach to an already-blocked prompt leaves the cursor visible
//     (Cursor=true, no \x1b[?25l),
//   - multi-line or wrapped questions get a leading "│ " on every line,
//   - 3-4 long headers wrap the tab bar so Submit sits on the next line, and
//   - a brief clear-screen redraw between questions must not abort WaitFor.
func TestAnswerClaude21331Screens(t *testing.T) {
	t.Parallel()
	t.Run("fresh attach visible cursor on single question", func(t *testing.T) {
		t.Parallel()
		// No \x1b[?25l: cursor stays visible as on a fresh `claude attach`.
		screen := "────────\n ☐ 颜色\n\n 你喜欢哪种颜色？\n\n ❯ 1. 红\n   2. 绿\n   3. 蓝\n   4. Type something.\n────────\n   5. Chat about this\n Enter to select · ↑/↓ to navigate · Esc to cancel"
		f := newFixture(t, setup{opts: stepAttach(t, screen)})
		f.blockedOn(t, "toolu_q1", "AskUserQuestion", `{"questions":[{"question":"你喜欢哪种颜色？","header":"颜色","multiSelect":false,"options":[{"label":"红"},{"label":"绿"},{"label":"蓝"}]}]}`)
		f.ok(t, "c1", protocol.MethodChatAnswer, protocol.ChatAnswerRequest{SessionID: shortID, ToolUseID: "toolu_q1", Answers: []protocol.Answer{{Selected: []int{1}}}})
		if got := f.keyLog(); got != "\x1b[B\r" {
			t.Errorf("keys %q, want %q", got, "\x1b[B\r")
		}
	})

	t.Run("fresh attach visible cursor on permission prompt", func(t *testing.T) {
		t.Parallel()
		screen := " Bash command\n\n   echo hi\n\n Do you want to proceed?\n ❯ 1. Yes\n   2. No"
		f := newFixture(t, setup{screen: screen})
		f.blockedOn(t, "toolu_p1", "Bash", `{"command":"echo hi"}`)
		f.ok(t, "c1", protocol.MethodChatAnswer, protocol.ChatAnswerRequest{SessionID: shortID, ToolUseID: "toolu_p1", Decision: protocol.DecisionAllow})
		if got := f.keyLog(); got != "\r" {
			t.Errorf("keys %q, want %q", got, "\r")
		}
	})

	t.Run("wrapped multiline question with rail and wrapped tab bar", func(t *testing.T) {
		t.Parallel()
		q1Text := "针对 `store.go` 的 **SQLite** 迁移：\n第一行说明包含 `v1 -> v2` 细节，且超过终端宽度自动折行？"
		q2Text := "失败时是否回滚备份？"
		input := fmt.Sprintf(`{"questions":[{"question":%q,"header":"非常长的数据库迁移与历史兼容策略标题一","multiSelect":false,"options":[{"label":"方案一"},{"label":"方案二"}]},{"question":%q,"header":"非常长的失败回滚与数据保护策略标题二","multiSelect":false,"options":[{"label":"是"},{"label":"否"}]}]}`, q1Text, q2Text)
		q1 := "────────\n←  ☐ 非常长的数据库迁移与历史 ☒ 非常长的失败回滚与数据保护 ✔       →\n  兼容…                      策略…                      Submit\n\n│ 针对 `store.go` 的 **SQLite** 迁移：\n│ 第一行说明包含 `v1 -> v2`\n│ 细节，且超过终端宽度自动折行？\n\n❯ 1. 方案一\n  2. 方案二"
		q2 := "────────\n←  ☒ 非常长的数据库迁移与历史 ☐ 非常长的失败回滚与数据保护 ✔       →\n  兼容…                      策略…                      Submit\n\n│ 失败时是否\n│ 回滚备份？\n\n❯ 1. 是\n  2. 否"
		review := "────────\n←  ☒ 非常长的数据库迁移与历史 ☒ 非常长的失败回滚与数据保护 ✔       →\n  兼容…                      策略…                      Submit\n\nReview your answers\n❯ 1. Submit answers\n  2. Cancel"
		frame := func(page string) string {
			return "\x1b[?1049h\x1b[?2026h\x1b[31;1H" + strings.Replace(page, "────────", strings.Repeat("─", 127), 1) + "\x1b[43;1H\x1b[?2026l"
		}
		f := newFixture(t, setup{opts: stepAttach(t, frame(q1), frame(q2), frame(review))})
		f.blockedOn(t, "toolu_q1", "AskUserQuestion", input)
		f.ok(t, "c1", protocol.MethodChatAnswer, protocol.ChatAnswerRequest{
			SessionID: shortID, ToolUseID: "toolu_q1",
			Answers: []protocol.Answer{{Selected: []int{0}}, {Selected: []int{1}}},
		})
		if got := f.keyLog(); got != "\r\x1b[B\r\r" {
			t.Errorf("keys %q, want %q", got, "\r\x1b[B\r\r")
		}
	})

	t.Run("mid-redraw blank frame between questions", func(t *testing.T) {
		t.Parallel()
		q1, q2, review := answerScreens()
		dir := t.TempDir()
		for i, s := range []string{q1, q2, review} {
			if err := os.WriteFile(filepath.Join(dir, strconv.Itoa(i)), []byte("\x1b[2J\x1b[H"+strings.ReplaceAll(s, "\n", "\r\n")), 0o600); err != nil {
				t.Fatal(err)
			}
		}
		// Clears the screen on Enter, pauses 150ms (shorter than tabGoneWait), then draws the next page.
		opts := shellAttach(`d='` + dir + `'; cr=$(printf '\r'); i=0; cat "$d/0"; while :; do c=$(dd bs=1 count=1 2>/dev/null); [ -z "$c" ] && exit; printf '%s' "$c" >> "$FAKE_ATTACH_LOG"; if [ "$c" = "$cr" ]; then i=$((i+1)); if [ -f "$d/$i" ]; then printf '\033[2J\033[H'; sleep 0.15; cat "$d/$i"; fi; elif [ "$c" = B ]; then sed 's/❯ 1\./  1./;s/  2\./❯ 2./' "$d/$i"; fi; done`)
		f := newFixture(t, setup{opts: opts})
		f.blockedOn(t, "toolu_q1", "AskUserQuestion", twoQuestionInput)
		f.ok(t, "c1", protocol.MethodChatAnswer, protocol.ChatAnswerRequest{
			SessionID: shortID, ToolUseID: "toolu_q1",
			Answers: []protocol.Answer{{Selected: []int{1}}, {Selected: []int{1}}},
		})
		if got := f.keyLog(); got != "\x1b[B\r\x1b[B\r\r" {
			t.Errorf("keys %q, want %q", got, "\x1b[B\r\x1b[B\r\r")
		}
	})
}

// The /model picker chat.setModel opens is its own, not a panel left open:
// an open chat does not tell the phone the session stopped on a panel,
// however long the picker shows.
func TestSetModelPickerIsNoPanelLeftOpen(t *testing.T) {
	t.Parallel()
	frames := []string{handbackInput("/model")}
	for cursor := 10; cursor >= 1; cursor-- {
		picker := "\x1b[?25l   Select model\n\n"
		for i := 1; i <= 10; i++ {
			mark := " "
			if i == cursor {
				mark = "❯"
			}
			picker += fmt.Sprintf("   %s %d. Model %d  Custom model\n", mark, i, i)
		}
		frames = append(frames, picker+"\n   Enter to set as default · s to use this session only · Esc to cancel\n")
	}
	s := running()
	// Enter opens the picker, s closes it.
	s.opts = keyScreens(t, inputScreen, `l) cat "$d/1" ;; "$(printf '\r')") n=2; cat "$d/2" ;; A) n=$((n+1)); cat "$d/$n" ;; s) cat "$d/0" ;;`, frames...)
	f := newFixture(t, s)
	f.ok(t, "c1", protocol.MethodChatOpen, protocol.ChatOpenRequest{SessionID: shortID})
	start := time.Now()
	// Nine rows up from the cursor: the picker shows about 5 seconds.
	f.ok(t, "c1", protocol.MethodChatSetModel, protocol.ChatSetModelRequest{SessionID: shortID, Model: "Model 1"})
	if took := time.Since(start); took < 5*time.Second {
		t.Fatalf("setModel took %v, want the picker open about 5 s", took)
	}
	if got := f.keyLog(); !strings.Contains(got, strings.Repeat("\x1b[A", 9)+"s") {
		t.Fatalf("keys %q, want Model 1 picked", got)
	}
	for {
		e, ok := f.maybeEvent(protocol.EventChatState, time.Second)
		if !ok {
			break
		}
		var ev protocol.ChatStateEvent
		if err := json.Unmarshal(e.Body, &ev); err != nil {
			t.Fatal(err)
		}
		if ev.UnknownDialog {
			t.Fatalf("chat.state told of a panel left open: %s", e.Body)
		}
	}
}

func TestAnswerReadsTranscriptFromStartOnce(t *testing.T) {
	t.Parallel()
	// After the first read, change the old id in place without moving the
	// append offset. A second full read would now reject this answer.
	const script = `p="$FAKE_ATTACH_TRANSCRIPT"; sed 's/"id":"ask"/"id":"old"/' "$p" > "$p.test" && cat "$p.test" > "$p" || exit 1
n=1
while :; do
  printf '\033[2J\033[HNumber?\r\n❯ %s. %s' "$n" "$n"
  c=$(dd bs=1 count=1 2>/dev/null); [ -n "$c" ] || exit; printf '%s' "$c" >> "$FAKE_ATTACH_LOG"
  if [ "$c" = B ]; then n=$((n+1)); printf '{}\n' >> "$p"; fi
done`
	f := newFixture(t, setup{opts: shellAttach(script)})
	f.blockedOn(t, "ask", "AskUserQuestion", `{"questions":[{"question":"Number?","options":[{"label":"1"},{"label":"2"},{"label":"3"}]}]}`)
	f.ok(t, "one", protocol.MethodChatAnswer, protocol.ChatAnswerRequest{SessionID: shortID, ToolUseID: "ask", Answers: []protocol.Answer{{Selected: []int{2}}}})
	b, err := os.ReadFile(f.transcript)
	if err != nil {
		t.Fatal(err)
	}
	if !strings.Contains(string(b), `"id":"old"`) || !strings.HasSuffix(string(b), "{}\n{}\n") || f.keyLog() != down+down+"\r" {
		t.Fatalf("prefix marker, appended records or key log missing; keys = %q", f.keyLog())
	}
}
