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
	read := func(s string) questionPage {
		t.Helper()
		p, ok := readQuestion(s, questions, 0, nil)
		if !ok {
			t.Fatal("question not recognized")
		}
		return p
	}
	chosen := []string{"白菜", "", "茄子", ""}
	if !read(screen).atRow(questions[0], 4, chosen) {
		t.Fatal("the custom row without a period was not recognized")
	}
	if read(strings.Replace(screen, "[ ] Type something", "[ ] Type somewhere", 1)).atRow(questions[0], 4, chosen) {
		t.Fatal("another label passed for the custom row")
	}
	groups, err := attach.AnswerKeys(questions, []protocol.Answer{{Selected: []int{0, 2}, Custom: "土豆"}})
	if err != nil {
		t.Fatal(err)
	}
	clear(chosen)
	for _, step := range groups[0] {
		recordAnswer(chosen, step)
	}
	if read(screen).checksShown(questions[0], chosen) || !read(strings.Replace(screen, "[ ] Type something", "☑ 土豆", 1)).checksShown(questions[0], chosen) {
		t.Fatal("leaving the question must require the checked custom row")
	}
}

func TestAskHeaderBoundaries341(t *testing.T) {
	qs := []protocol.Question{{Header: "long header"}, {Header: "next"}}
	for _, shown := range []string{"long", "…", "wrong…"} {
		if matchAskHeaders(shown+" ✔   next   Submit", qs) {
			t.Errorf("accepted tab %q", shown)
		}
		if _, ok := reviewLines([]string{shown + ":  yes", "next:  no", "❯ 1. Submit answers", "2. Cancel"}, qs, []string{"yes", "no"}); ok {
			t.Errorf("accepted summary header %q", shown)
		}
	}
	if _, ok := reviewLines([]string{"long header:yes", "next: no", "❯ 1. Submit answers", "2. Cancel"}, qs, []string{"yes", "no"}); ok {
		t.Error("accepted summary without a space after the colon")
	}
}
