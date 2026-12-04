package chat

import (
	"strings"
	"testing"

	"clauderc/internal/agent/attach"
	"clauderc/internal/protocol"
)

// TestAnswerRowShownMultiSelectCustom: the custom row of a multi-select
// question, as Claude Code 2.1.336 draws it, has no period.
func TestAnswerRowShownMultiSelectCustom(t *testing.T) {
	t.Parallel()
	screen := strings.Join([]string{
		"────────────────────────────────────────",
		"←  ☒ 蔬菜  ✔ Submit  →",
		"你喜欢哪些蔬菜？",
		"  1. [✔] 白菜",
		"         白菜",
		"  2. [ ] 萝卜",
		"         萝卜",
		"  3. [✔] 茄子",
		"         茄子",
		"❯ 4. [ ] Type something",
		"     Submit",
		"────────────────────────────────────────",
		"  5. Chat about this",
		"Enter to select · ↑/↓ to navigate · ctrl+g to edit in Vim · Esc to cancel",
	}, "\n")
	questions := []protocol.Question{{Question: "你喜欢哪些蔬菜？", MultiSelect: true,
		Options: []protocol.Option{{Label: "白菜"}, {Label: "萝卜"}, {Label: "茄子"}}}}
	if !answerRowShown(screen, questions, 0, attach.Step{AnswerRow: 4, AnswerLabel: "Type something."}) {
		t.Fatal("the custom row without a period was not recognized")
	}
	if answerRowShown(strings.Replace(screen, "[ ] Type something", "[ ] Type somewhere", 1), questions, 0, attach.Step{AnswerRow: 4, AnswerLabel: "Type something."}) {
		t.Fatal("another label passed for the custom row")
	}
	steps, err := attach.AnswerKeys(questions, []protocol.Answer{{Selected: []int{0, 2}, Custom: "土豆"}})
	if err != nil {
		t.Fatal(err)
	}
	if answerChecksShown(screen, questions, 0, steps[0]) || !answerChecksShown(strings.Replace(screen, "[ ] Type something", "☑ 土豆", 1), questions, 0, steps[0]) {
		t.Fatal("leaving the question must require the checked custom row")
	}

}
