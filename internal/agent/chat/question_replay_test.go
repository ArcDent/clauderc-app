package chat_test

import (
	"fmt"
	"os"
	"strings"
	"testing"

	"clauderc/internal/protocol"
)

func questionFrame(t *testing.T, name string) string {
	t.Helper()
	raw, err := os.ReadFile("testdata/ask-" + name + ".txt")
	if err != nil {
		t.Fatal(err)
	}
	return strings.TrimSuffix(string(raw), "\n")
}

// Each Enter, arrow or completed 紫 advances the test terminal by one frame.
// Compare the entire byte log independently of those redraws.
func replayAnswer(t *testing.T, input string, answers []protocol.Answer, frames []string, wantKeys string, wantCode protocol.ErrorCode) {
	t.Helper()
	const advance = `B|C|A|"$(printf '\r')"|"$(printf '\253')") n=$((${n:-0}+1)); [ ! -f "$d/$n" ] || cat "$d/$n" ;;`
	f := newFixture(t, setup{opts: keyScreens(t, frames[0], advance, frames[1:]...)})
	f.blockedOn(t, "ask", "AskUserQuestion", input)
	r := f.call(t, "one", protocol.MethodChatAnswer, protocol.ChatAnswerRequest{SessionID: shortID, ToolUseID: "ask", Answers: answers})
	if wantCode == "" && r.Error != nil || wantCode != "" && (r.Error == nil || r.Error.Code != wantCode) || f.keyLog() != wantKeys {
		t.Fatalf("error = %+v, keys = %q; want code %q, keys %q", r.Error, f.keyLog(), wantCode, wantKeys)
	}
	if wantCode == protocol.CodeScreenUnrecognized && r.Error.Message != "认不出电脑上的界面，请在终端视图里处理" {
		t.Fatal(r.Error)
	}
}

func TestAnswerSingleMultiSelectReplay(t *testing.T) {
	t.Parallel()
	for _, version := range []string{"337", "341"} {
		t.Run(version, func(t *testing.T) {
			t.Parallel()
			frame := func(name string) string { return questionFrame(t, version+"-single"+name) }
			both := frame("-both")
			frames := []string{frame(""), frame("-apple"), strings.Replace(both, "[✔] 香蕉", "[ ] 香蕉", 1), both}
			keys := "\r" + down + "\r"
			if version == "337" {
				frames = append(frames, frame("-review"))
				keys += "\x1b[C\r"
			} else {
				for _, n := range []string{"3", "4", "5"} {
					frames = append(frames, frame("-row"+n))
				}
				frames = append(frames, frame("-submit"))
				keys += strings.Repeat(down, 4) + "\r"
			}
			answers := []protocol.Answer{{Selected: []int{0, 1}}}
			replayAnswer(t, multiSelectInput, answers, frames, keys, "")
			if version == "341" {
				// A Down not taken must not turn into Enter on the custom checkbox.
				frames[len(frames)-1] = frame("-row5")
				replayAnswer(t, multiSelectInput, answers, frames, strings.TrimSuffix(keys, "\r"), protocol.CodeScreenUnrecognized)
			}
		})
	}
}

const fruitQuestion = `{"header":"水果","question":"你喜欢哪些水果？","multiSelect":true,"options":[{"label":"苹果"},{"label":"香蕉"}]}`
const colorQuestion = `{"header":"颜色","question":"你喜欢哪种颜色？","options":[{"label":"红"},{"label":"绿"}]}`
const mixedInput = `{"questions":[` + fruitQuestion + `,` + colorQuestion + `]}`

func TestAnswerMixedReplay341(t *testing.T) {
	t.Parallel()
	for _, name := range []string{"submit", "wrong summary", "cancel"} {
		t.Run(name, func(t *testing.T) {
			t.Parallel()
			frame := func(name string) string { return questionFrame(t, "341-mixed"+name) }
			review := frame("-review")
			keys := "\r\x1b[C" + down + down + "紫\r"
			code := protocol.CodeScreenUnrecognized
			switch name {
			case "submit":
				keys += "\r"
				code = ""
			case "wrong summary":
				review = strings.Replace(review, "水果:  苹果", "水果:  香蕉", 1)
			case "cancel":
				review = strings.NewReplacer("❯ 1. Submit answers", "  1. Submit answers", "  2. Cancel", "❯ 2. Cancel").Replace(review)
			}
			color := frame("-color")
			green := strings.NewReplacer("❯ 1. 红", "  1. 红", "  2. 绿", "❯ 2. 绿").Replace(color)
			replayAnswer(t, mixedInput, []protocol.Answer{{Selected: []int{0}}, {Custom: "紫"}}, []string{frame(""), frame("-checked"), color, green, frame("-other"), frame("-typed"), review}, keys, code)
		})
	}
}

func TestAnswerTwoSingleReplay341(t *testing.T) {
	t.Parallel()
	input := strings.Replace(twoQuestionInput, `,{"label":"蓝","description":""}`, "", 1)
	replayAnswer(t, input, []protocol.Answer{{Selected: []int{0}}, {Selected: []int{0}}}, []string{questionFrame(t, "341-two-first"), questionFrame(t, "341-two-second"), questionFrame(t, "341-two-review")}, "\r\r\r", "")
}

func TestAnswerUnrecognizedScreenSendsNoKeys(t *testing.T) {
	t.Parallel()
	single := questionFrame(t, "341-single")
	for name, screen := range map[string]string{
		"quoted hints":         "● 提示文字如下：\n  Ask · 水果\n  Submit\n  enter to confirm",
		"wrong header":         strings.Replace(single, "Ask · 水果", "Ask · 其他", 1),
		"missing Submit row":   strings.Replace(single, "       Submit", "       Confirm", 1),
		"unknown custom label": strings.Replace(single, "Type something else", "Type something elsewhere", 1),
	} {
		t.Run(name, func(t *testing.T) {
			t.Parallel()
			replayAnswer(t, multiSelectInput, []protocol.Answer{{Selected: []int{1}}}, []string{screen}, "", protocol.CodeScreenUnrecognized)
		})
	}
}

// The free-text checkbox stays selected after leaving its editor. Tabbed
// questions need Up before Right; direct Submit is one Down from that row.
func TestAnswerMultiSelectCustom341(t *testing.T) {
	t.Parallel()
	for _, direct := range []bool{false, true} {
		name := "tabbed"
		if direct {
			name = "direct"
		}
		t.Run(name, func(t *testing.T) {
			t.Parallel()
			frame := func(name string) string {
				s := questionFrame(t, "341-mixed"+name)
				if direct {
					s = strings.NewReplacer("Ask  水果   颜色   Submit", "Ask · 水果", "Ask  水果 ✔   颜色   Submit", "Ask · 水果", "       Next", "       Submit", " · ←/→ to switch", "").Replace(s)
				}
				return s
			}
			apple := frame("-checked")
			cursor := func(s, from, to string) string {
				return strings.NewReplacer("❯ "+from, "  "+from, "  "+to, "❯ "+to).Replace(s)
			}
			banana := cursor(apple, "1. [✔]", "2. [ ]")
			edit := cursor(banana, "2. [ ]", "3. [ ]")
			typed := strings.Replace(edit, "[ ] Type something else", "[✔] 紫", 1)
			frames := []string{frame(""), apple, banana, edit, typed}
			input := mixedInput
			answers := []protocol.Answer{{Selected: []int{0}, Custom: "紫"}}
			keys := "\r" + down + down + "紫"
			if direct {
				input = `{"questions":[` + fruitQuestion + `]}`
				submit := cursor(typed, "3. [✔]", "   Submit")
				frames = append(frames, submit)
				keys += down + "\r"
			} else {
				review := strings.NewReplacer("水果:  苹果", "水果:  苹果, 紫", "颜色:  紫", "颜色:  红").Replace(frame("-review"))
				frames = append(frames, cursor(typed, "3. [✔]", "2. [ ]"), frame("-color"), review)
				answers = append(answers, protocol.Answer{Selected: []int{0}})
				keys += "\x1b[A\x1b[C\r\r"
			}
			replayAnswer(t, input, answers, frames, keys, "")
		})
	}
}

func selectSecondRow(s string) string {
	return strings.NewReplacer("❯ 1. ", "  1. ", "    2. ", "  ❯ 2. ").Replace(s)
}

func TestAnswerLongStemAlignedReview341(t *testing.T) {
	t.Parallel()
	const q1 = "这是一个完全不包含换行符但是故意写得非常非常长超过一百二十列终端宽度的中文问题用来测试自动折行的时候是不是也会加上竖线或者出现匹配失败的情况你觉得会怎样呢？"
	const q2 = "第二题也很长同样超过一百二十列终端宽度用来确认切题后自动折行是不是也能在屏幕上被正确识别出来而不会误报题目已经变化了？"
	const input = `{"questions":[{"header":"长题干","question":"` + q1 + `","options":[{"label":"会"},{"label":"不会"}]},{"header":"确认","question":"` + q2 + `","options":[{"label":"能"},{"label":"不能"}]}]}`
	second := "────\n  Ask  长题干 ✔   确认   Submit\n\n  " + q2 + "\n  ❯ 1. 能\n    2. 不能\n    3. Type something else"
	replayAnswer(t, input, []protocol.Answer{{Selected: []int{0}}, {Selected: []int{1}}}, []string{questionFrame(t, "341-long-stem-first"), second, selectSecondRow(second), questionFrame(t, "341-long-stem-review")}, "\r"+down+"\r\r", "")
}

func TestAnswerShortenedHeaders341(t *testing.T) {
	t.Parallel()
	cases := []struct {
		header, tab, question, a, b string
		pick                        int
	}{
		{"非常长的数据库迁移与历史兼容策略标题一", "非常长的数据库迁移…", "第一题选什么？", "A", "B", 0},
		{"非常长的手机端离线缓存与断线重连策略二", "非常长的手机端离线…", "第二题选什么？", "C", "D", 1},
		{"非常长的权限确认等待超时与重绘检测三", "非常长的权限确认等待…", "第三题选什么？", "E", "F", 0},
		{"非常长的日志脱敏终端快照调试输出方案四", "非常长的日志脱敏终端…", "第四题选什么？", "G", "H", 1},
	}
	first := questionFrame(t, "341-shortened-tabs-first")
	var inputs, frames []string
	var answers []protocol.Answer
	// Only the first page was captured. Leave room for status ticks on the
	// 120-column terminal when building the subsequent pages.
	var tabs []string
	for _, tc := range cases {
		tabs = append(tabs, tc.tab)
	}
	bar := func() string { return "────\n  Ask  " + strings.Join(tabs, "   ") + "   Submit\n\n" }
	for i, tc := range cases {
		inputs = append(inputs, fmt.Sprintf(`{"header":%q,"question":%q,"options":[{"label":%q},{"label":%q}]}`, tc.header, tc.question, tc.a, tc.b))
		answers = append(answers, protocol.Answer{Selected: []int{tc.pick}})
		page := bar() + "  " + tc.question + "\n  ❯ 1. " + tc.a + "\n    2. " + tc.b + "\n    3. Type something else"
		if i == 0 {
			page = first
		}
		frames = append(frames, page)
		if tc.pick == 1 {
			frames = append(frames, selectSecondRow(page))
		}
		tabs[i] += " ✔"
	}
	review := bar() + "  非常长的数据库迁移与历…: A\n  非常长的手机端离线缓存与断线重连策略二: D\n  非常长的权限确认等待超…: E\n  非常长的日志脱敏终端快…: H\n\n  ❯ 1. Submit answers\n    2. Cancel"
	replayAnswer(t, `{"questions":[`+strings.Join(inputs, ",")+`]}`, answers, append(frames, review), "\r"+down+"\r\r"+down+"\r\r", "")
}

func TestAnswerWrappedSummary341(t *testing.T) {
	t.Parallel()
	const apple, banana = "保留当前数据库里的所有历史记录", "继续支持旧版客户端的离线缓存"
	labels := strings.NewReplacer("苹果", apple, "香蕉", banana)
	frame := func(s string) string { return labels.Replace(questionFrame(t, "341-mixed"+s)) }
	first, checked := frame(""), frame("-checked")
	second := selectSecondRow(checked)
	both := strings.Replace(second, "[ ] "+banana, "[✔] "+banana, 1)
	review := strings.NewReplacer("水果:  苹果", "水果:   "+apple+",\n         继续支持旧版\n         客户端的离线缓存", "颜色:  紫", "颜色: 红").Replace(questionFrame(t, "341-mixed-review"))
	for _, tc := range []struct {
		name, review, finalKey string
		code                   protocol.ErrorCode
	}{
		{"matches", review, "\r", ""},
		{"wrong continuation", strings.Replace(review, "离线缓存", "在线缓存", 1), "", protocol.CodeScreenUnrecognized},
	} {
		t.Run(tc.name, func(t *testing.T) {
			t.Parallel()
			replayAnswer(t, labels.Replace(mixedInput), []protocol.Answer{{Selected: []int{0, 1}}, {Selected: []int{0}}}, []string{first, checked, second, both, frame("-color"), tc.review}, "\r"+down+"\r\x1b[C\r"+tc.finalKey, tc.code)
		})
	}
}

func TestAnswerWrappedCustom341(t *testing.T) {
	t.Parallel()
	first := "────\n  Ask · 水果\n\n  你喜欢哪些水果？\n  ❯ 1. [ ] 苹果\n    2. [ ] 香蕉\n    3. [ ] Type something else\n       Submit"
	second := selectSecondRow(first)
	edit := strings.NewReplacer("❯ 2.", "  2.", "  3.", "❯ 3.").Replace(second)
	typed := strings.Replace(edit, "[ ] Type something else", "[✔] indigo\n           紫", 1)
	submit := strings.NewReplacer("❯ 3.", "  3.", "       Submit", "  ❯    Submit").Replace(typed)
	for _, tc := range []struct {
		name, typed, submit, afterText string
		code                           protocol.ErrorCode
	}{
		{"matches", typed, submit, down + "\r", ""},
		{"wrong text", strings.Replace(typed, "紫", "红", 1), submit, "", protocol.CodeScreenUnrecognized},
		{"misplaced cursor", typed, strings.Replace(submit, "  ❯    Submit", "       Submit\n  ❯    Submit", 1), down, protocol.CodeScreenUnrecognized},
	} {
		t.Run(tc.name, func(t *testing.T) {
			t.Parallel()
			replayAnswer(t, `{"questions":[`+fruitQuestion+`]}`, []protocol.Answer{{Custom: "indigo紫"}}, []string{first, second, edit, tc.typed, tc.submit}, down+down+"indigo紫"+tc.afterText, tc.code)
		})
	}
}

func TestAnswerDescriptionWithPrompt341(t *testing.T) {
	t.Parallel()
	screen := "你喜欢哪种颜色？\n  ❯ 1. 红\n       ❯ npm test\n    2. 绿"
	for _, tc := range []struct {
		name, screen, keys string
		code               protocol.ErrorCode
	}{
		{"example in description", screen, "\r", ""},
		{"two option cursors", strings.Replace(screen, "    2. 绿", "  ❯ 2. 绿", 1), "", protocol.CodeScreenUnrecognized},
	} {
		t.Run(tc.name, func(t *testing.T) {
			t.Parallel()
			replayAnswer(t, `{"questions":[`+colorQuestion+`]}`, []protocol.Answer{{Selected: []int{0}}}, []string{tc.screen}, tc.keys, tc.code)
		})
	}
}
