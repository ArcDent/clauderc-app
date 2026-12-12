package chat

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"path/filepath"
	"regexp"
	"slices"
	"strconv"
	"strings"
	"time"
	"unicode/utf8"

	"clauderc/internal/agent"
	"clauderc/internal/agent/attach"
	"clauderc/internal/agent/discovery"
	"clauderc/internal/agent/transcript"
	"clauderc/internal/protocol"
)

// Screen timings of the operations that read the screen.
var (
	pickerTimeout = 10 * time.Second
	confirmWait   = 1500 * time.Millisecond
	redrawQuiet   = 400 * time.Millisecond
	redrawMax     = 4 * time.Second
)

// maxModePresses bounds Shift+Tab presses: the cycle has up to five modes.
const maxModePresses = 4

// opError is a failure with its protocol error code.
type opError struct {
	code protocol.ErrorCode
	msg  string
}

func (e *opError) Error() string { return e.msg }

// Errors shared by several methods. Their messages are shown on the phone
// as they are.
var (
	errBadRequest  = &opError{protocol.CodeInvalidParams, "请求内容格式不对"}
	errNoSessionID = &opError{protocol.CodeInvalidParams, "缺少会话 id"}
	errStopped     = &opError{protocol.CodeInvalidParams, "会话已停止，无法操作"}
)

// failWith maps an error to a response: opError keeps its code and
// message, an unknown session is sessionNotFound, anything else internal
// with a fixed message, as error texts from below are not for the phone.
func failWith(req protocol.Envelope, err error) protocol.Envelope {
	var op *opError
	switch {
	case errors.As(err, &op):
		return agent.Fail(req, op.code, op.msg)
	case errors.Is(err, errNotFound):
		return agent.Fail(req, protocol.CodeSessionNotFound, "找不到这个后台会话，可能已经被移除")
	case errors.Is(err, attach.ErrClosed):
		return agent.Fail(req, protocol.CodeInternal, "电脑上的会话接入断开了，请重试")
	case errors.Is(err, attach.ErrUnreliableScreen):
		return agent.Fail(req, protocol.CodeNotDelivered, "暂时无法确认电脑上的画面，操作没有完成")
	case errors.Is(err, attach.ErrScreenTooSmall):
		return agent.Fail(req, protocol.CodeNotDelivered, "电脑上的窗口太小，画面显示不全，请把窗口放大到至少 80 列、24 行再试")
	case errors.Is(err, context.DeadlineExceeded):
		return agent.Fail(req, protocol.CodeInternal, "操作超时，请稍后重试")
	case errors.Is(err, context.Canceled):
		return agent.Fail(req, protocol.CodeInternal, "操作已取消")
	default:
		return agent.Fail(req, protocol.CodeInternal, "目标机内部出错，请稍后重试")
	}
}

// decodeSession unmarshals a request body that names a session in
// sessionId and looks that session up.
func (h *Handler) decodeSession(ctx context.Context, req protocol.Envelope, v any, id *string) (discovery.Target, error) {
	if err := json.Unmarshal(req.Body, v); err != nil {
		return discovery.Target{}, errBadRequest
	}
	if *id == "" {
		return discovery.Target{}, errNoSessionID
	}
	return h.lookup(ctx, *id)
}

// withTerm runs fn as one operation on the running session's attach. The
// panels it opens meanwhile are its own (see Handler.driven).
func (h *Handler) withTerm(ctx context.Context, target discovery.Target, fn func(t *attach.Term) error) error {
	if !target.Running {
		return errStopped
	}
	conn, err := h.pool.Acquire(ctx, target.ID)
	if err != nil {
		return err
	}
	defer h.pool.Release(target.ID)
	return conn.Do(ctx, func(t *attach.Term) error {
		h.mu.Lock()
		h.driving[target.ID]++
		h.mu.Unlock()
		defer func() {
			h.mu.Lock()
			if h.driving[target.ID]--; h.driving[target.ID] == 0 {
				delete(h.driving, target.ID)
			}
			h.mu.Unlock()
		}()
		return fn(t)
	})
}

// driven reports whether an operation of withTerm runs on session id. An
// open chat's screen reads then take neither the panel it opens, such as
// the /model picker, for one left open, nor its /rewind for one made by
// hand.
func (h *Handler) driven(id string) bool {
	h.mu.Lock()
	defer h.mu.Unlock()
	return h.driving[id] > 0
}

var errScreenUnrecognized = &opError{protocol.CodeScreenUnrecognized, "认不出电脑上的界面，请在终端视图里处理"}

var errPendingChanged = &opError{protocol.CodePendingChanged, "待确认的内容已变化，请看最新的请求再回答"}

// errPoppedOp is a prompt or dialog that came up during an operation:
// nothing more is typed, not even the Esc that would deny it.
var errPoppedOp = &opError{protocol.CodeInvalidParams, "会话弹出了待确认，这次操作没有做完，请先处理它"}

// panelLeave bounds the Esc that closes a panel once the request is given up.
const panelLeave = 2 * time.Second

// closePanel presses Esc to close the panel an operation opened, even when
// the request was given up meanwhile.
func closePanel(t *attach.Term) error {
	lt, cancel := t.Detached(panelLeave)
	defer cancel()
	_, err := lt.SendIf(func(v attach.View) bool { return attach.PickerOpen(v.Text()) && !hasInputBox(v.Text()) }, attach.CancelKeys()[0])
	return err
}

var errPickerOpen = &opError{protocol.CodeInvalidParams, "电脑上开着模型选择界面，这时按回车会改掉默认模型；请先在电脑上关掉它再试"}

var errPickerNotClosed = &opError{protocol.CodeInternal, "电脑上的模型选择界面没有关上，请在终端视图里看一下"}

func waitPickerClosed(ctx context.Context, t *attach.Term, confirm bool) error {
	deadline := time.Now().Add(confirmWait)
	if confirm {
		deadline = deadline.Add(confirmWait)
	}
	for {
		var dialog bool
		if !t.WaitFor(func(s string) bool {
			// A dialog quoted in the chat sits above the input box; the real one replaces it.
			dialog = attach.ConfirmOpen(s) && !hasInputBox(s)
			if dialog {
				return confirm
			}
			hooks := strings.Contains(s, "Running PreModelSwitch hooks") && !hasInputBox(s)
			return strings.TrimSpace(s) != "" && !attach.PickerOpen(s) && !hooks
		}, time.Until(deadline)) {
			break
		}
		if !dialog {
			return nil
		}
		sent, err := t.SendIf(func(v attach.View) bool {
			s := v.Text()
			return !hasInputBox(s) && !attach.PickerOpen(s) && attach.ConfirmSelected(s)
		}, attach.ConfirmKeys()[0])
		if err != nil {
			return err
		}
		if !sent {
			return errPickerNotClosed
		}
		confirm = false
	}
	if ctx.Err() != nil {
		_ = closePanel(t)
		return ctx.Err()
	}
	if t.View().Unreliable {
		return attach.ErrUnreliableScreen
	}
	return errPickerNotClosed
}

// checkNoPicker refuses an operation that ends in Enter while the /model
// picker is open, as someone on the computer may have left it: Enter on
// the list saves the default model in ~/.claude/settings.json.
func checkNoPicker(t *attach.Term) error {
	if attach.PickerOpen(t.Screen()) {
		return errPickerOpen
	}
	return nil
}

func (h *Handler) answer(ctx context.Context, req protocol.Envelope) protocol.Envelope {
	var body protocol.ChatAnswerRequest
	target, err := h.decodeSession(ctx, req, &body, &body.SessionID)
	if err != nil {
		return failWith(req, err)
	}
	// This request must not advance the chat push reader's file offset.
	var f *transcript.Follower
	currentPending := func() *protocol.Pending {
		if f == nil {
			f = openFollower(h.opts.Source.ClaudeDir, target.SessionID)
			if f == nil {
				return nil
			}
		} else if _, err := f.Poll(); err != nil {
			return nil
		}
		return f.Pending(target.Blocked())
	}
	p := currentPending()
	if p == nil && strings.HasPrefix(body.ToolUseID, dialogPrefix) && target.Blocked() {
		return h.answerDialog(ctx, req, target, body, currentPending)
	}
	if p == nil || p.ToolUseID != body.ToolUseID {
		return failWith(req, errPendingChanged)
	}
	groups, err := answerSteps(p, body)
	if err != nil {
		return failWith(req, err)
	}
	err = h.withTerm(ctx, target, func(t *attach.Term) error {
		// The prompt may have been answered on the computer meanwhile.
		if p := currentPending(); p == nil || p.ToolUseID != body.ToolUseID {
			return errPendingChanged
		}
		v := t.View()
		if v.Unreliable {
			return attach.ErrUnreliableScreen
		}
		if err := checkNoPicker(t); err != nil {
			return err
		}
		// The transcript keeps a permission prompt pending until the tool's
		// result is written, also while the tool runs once allowed on the
		// computer; only the screen tells the prompt is still up.
		screen := strings.Join(v.Lines, "\n")
		if strings.TrimSpace(screen) == "" {
			t.WaitFor(func(s string) bool { return strings.TrimSpace(s) != "" }, questionWait)
			if err := ctx.Err(); err != nil {
				return err
			}
			screen = t.Screen()
			if strings.TrimSpace(screen) == "" {
				return attach.ErrUnreliableScreen
			}
		}
		if !promptShown(screen) {
			return errPendingChanged
		}
		return typeAnswer(ctx, t, p.Questions, groups, func() bool {
			current := currentPending()
			return current != nil && current.ToolUseID == p.ToolUseID
		})
	})
	if err != nil {
		return failWith(req, err)
	}
	return agent.Reply(req, struct{}{})
}

// promptShown reports whether the screen shows a prompt rather than Claude
// Code's input box. A fresh `claude attach` to a session already blocked on a
// prompt leaves the cursor visible (Cursor=true) even after Ctrl+L (Claude
// Code 2.1.331), so chat.answer checks the screen layout instead of
// awayFromInput's hidden-cursor requirement.
func promptShown(screen string) bool {
	return strings.TrimSpace(screen) != "" && !hasInputBox(screen)
}

// questionWait bounds the wait for the next question of an answer to be
// drawn: a slow terminal still shows the one just answered for a while.
const questionWait = 3 * time.Second

// tabGoneWait is how long a missing tab bar must persist before WaitFor
// treats the prompt as closed rather than a mid-redraw clear frame.
const tabGoneWait = 400 * time.Millisecond

// typeAnswer waits for page transitions, but never retries a key. Each question key is
// conditional on the layout and cursor in the frame used for the write.
func typeAnswer(ctx context.Context, t *attach.Term, questions []protocol.Question, groups [][]attach.Step, pending func() bool) error {
	if len(questions) == 0 { // Permission prompts have no question rows.
		return t.Send(groups[0])
	}
	mismatch := func(screen string) error {
		if hasInputBox(screen) || !pending() {
			return errPendingChanged
		}
		return errScreenUnrecognized
	}
	var summaries []string
	var layout questionLayout
	for i, g := range groups {
		read := func(s string) (questionPage, bool) {
			p, ok := readQuestion(s, questions, i, summaries)
			return p, ok && (i == 0 || p.layout == layout)
		}
		screen := t.Screen()
		page, ok := read(screen)
		if !ok && len(groups) > 1 {
			if _, tabs := questionTabs(strings.Split(screen, "\n"), questions); i == 0 && (hasInputBox(screen) || tabs >= 0) {
				return mismatch(screen)
			}
			var goneSince time.Time
			t.WaitFor(func(s string) bool {
				if _, ok := read(s); ok || hasInputBox(s) {
					return true
				}
				if _, tabs := questionTabs(strings.Split(s, "\n"), questions); tabs < 0 {
					if goneSince.IsZero() {
						goneSince = time.Now()
					}
					return time.Since(goneSince) >= tabGoneWait
				}
				goneSince = time.Time{}
				return false
			}, questionWait)
			if err := ctx.Err(); err != nil {
				return err
			}
			screen = t.Screen()
			if strings.TrimSpace(screen) == "" {
				return attach.ErrUnreliableScreen
			}
			page, ok = read(screen)
		}
		if !ok {
			return mismatch(screen)
		}
		layout = page.layout
		send := func(step attach.Step, check func(questionPage) bool) error {
			if !pending() {
				return errPendingChanged
			}
			sent, err := t.SendIf(func(v attach.View) bool {
				screen = v.Text()
				p, ok := read(screen)
				return ok && p.layout == layout && check(p)
			}, step)
			if err != nil {
				return err
			}
			if !sent {
				return mismatch(screen)
			}
			return nil
		}
		if i == len(questions) {
			return send(g[0], func(p questionPage) bool { return p.number == g[0].AnswerRow && p.label == g[0].AnswerLabel })
		}
		q := questions[i]
		chosen := make([]string, len(q.Options)+1) // indexed by option; the last row is free text
		for j, step := range g {
			row := step.AnswerRow
			direct := q.MultiSelect && layout == askSingle
			// Up leaves the text editor for a subsequent Right. When Submit is
			// below the editor, go straight down from the checked text row.
			leave := q.MultiSelect && j == len(g)-1 || direct && row == len(chosen) && chosen[row-1] != ""
			check := func(p questionPage) bool {
				checkBoxes := leave || q.MultiSelect && (p.layout == askTabs || p.layout == askSingle)
				return p.atRow(q, row, chosen) && (!checkBoxes || p.checksShown(q, chosen))
			}
			if leave && direct {
				// In Claude Code 2.1.341 the unnumbered Submit row sends the
				// answer directly. Right and a review Enter belong to the tabbed UI.
				for ; row <= len(chosen); row++ {
					step.Keys = attach.DownKeys()[0].Keys
					if err := send(step, check); err != nil {
						return err
					}
				}
				return send(attach.EnterKeys()[0], func(p questionPage) bool { return p.number == 0 && p.label == "Submit" && p.checksShown(q, chosen) })
			}
			if err := send(step, check); err != nil {
				return err
			}
			recordAnswer(chosen, step)
		}
		summaries = append(summaries, strings.Join(slices.DeleteFunc(chosen, func(s string) bool { return s == "" }), ", "))
	}
	return nil
}

// Keep the value sent for each row. Navigation has no label; Enter after
// typing a custom answer leaves the typed value unchanged.
func recordAnswer(chosen []string, step attach.Step) {
	if step.AnswerLabel == "" {
		return
	}
	if step.AnswerRow < len(chosen) {
		chosen[step.AnswerRow-1] = step.AnswerLabel
	} else if string(step.Keys) != "\r" {
		chosen[step.AnswerRow-1] = string(step.Keys)
	}
}

var answerOption = regexp.MustCompile(`^(❯\s*)?(\d+)\.\s*(.*)$`)

func questionLine(s string) string {
	return strings.TrimSpace(strings.TrimPrefix(strings.TrimSpace(s), "│"))
}

type questionLayout uint8

const (
	plainQuestion questionLayout = iota
	legacyTabs
	askSingle
	askTabs
)

type questionPage struct {
	layout         questionLayout
	lines          []string
	cursor, number int // line index and one-based option number; Submit/Next are unnumbered
	label          string
}

func answerCheckbox(label string) (string, bool, bool) {
	for _, mark := range []string{"[ ]", "☐", "[✔]", "☒", "☑"} {
		if text, ok := strings.CutPrefix(label, mark); ok {
			return text, mark != "[ ]" && mark != "☐", true
		}
	}
	return label, false, false
}

// matchAnswerLabel also returns the number of continuation lines it consumed.
func matchAnswerLabel(label, expected string, rest []string, custom bool) (int, bool) {
	normalize := squash
	if custom {
		normalize = strings.TrimSpace
	} else {
		label, _, _ = strings.Cut(strings.TrimSpace(label), "  ")
	}
	want := normalize(expected)
	shown := normalize(label)
	wrapped := 0
	for _, next := range rest {
		if shown == want || strings.HasSuffix(shown, "…") {
			break
		}
		part := questionLine(next)
		if part == "" || answerOption.MatchString(part) || !strings.HasPrefix(want, shown) {
			break
		}
		shown += normalize(part)
		wrapped++
	}
	if custom {
		return wrapped, shown == want
	}
	shown = strings.TrimSuffix(shown, "…")
	return wrapped, shown != "" && strings.HasPrefix(want, shown)
}

func matchQuestionRow(q protocol.Question, row int, label string, rest []string, chosen []string) (int, bool) {
	if q.MultiSelect {
		text, checked, ok := answerCheckbox(label)
		if !ok || checked != (chosen[row-1] != "") {
			return 0, false
		}
		label = text
	}
	if row <= len(q.Options) {
		return matchAnswerLabel(label, q.Options[row-1].Label, rest, false)
	}
	if chosen[row-1] != "" {
		return matchAnswerLabel(label, chosen[row-1], rest, true)
	}
	switch strings.TrimSpace(label) {
	case "Type something.", "Type something", "Type something else":
		return 0, true
	}
	return 0, false
}

func (p questionPage) atRow(q protocol.Question, row int, chosen []string) bool {
	if row != p.number {
		return false
	}
	_, ok := matchQuestionRow(q, row, p.label, p.lines[p.cursor+1:], chosen)
	return ok
}

func (p questionPage) checksShown(q protocol.Question, chosen []string) bool {
	seen := 0
	for n, line := range p.lines {
		m := answerOption.FindStringSubmatch(questionLine(line))
		if m == nil {
			continue
		}
		if _, _, ok := answerCheckbox(m[3]); !ok {
			continue
		}
		seen++
		if seen > len(chosen) || m[2] != strconv.Itoa(seen) {
			return false
		}
		wrapped, ok := matchQuestionRow(q, seen, m[3], p.lines[n+1:], chosen)
		if !ok {
			return false
		}
		if seen == len(chosen) && (p.layout == askSingle || p.layout == askTabs) {
			// In 2.1.341 the button follows the last line of the free-text answer.
			button := n + 1 + wrapped
			if button >= len(p.lines) || p.number == 0 && p.cursor != button {
				return false
			}
			leave := strings.TrimSpace(strings.TrimPrefix(questionLine(p.lines[button]), "❯"))
			if leave != "Submit" && !(p.layout == askTabs && leave == "Next") {
				return false
			}
		}
	}
	return seen == len(chosen)
}

// reviewTitle heads the page that submits the answers (RESULTS.md).
const reviewTitle = "Review your answers"

// questionTabMaxWrap is the most continuation lines a wrapped question tab bar
// can span below the "←" line when 3-4 long headers exceed the screen width.
const questionTabMaxWrap = 3

// questionTabs returns the last line of the tab bar. Long legacy tabs can
// wrap Submit onto a continuation line. Claude Code 2.1.341 puts Ask under
// the panel rule and uses a middle dot instead of tabs for one question.
func questionTabs(lines []string, qs []protocol.Question) (questionLayout, int) {
	for i := len(lines) - 1; i >= 0; i-- {
		l := questionLine(lines[i])
		if strings.HasPrefix(l, "Ask ") && i > 0 && strings.HasPrefix(lines[i-1], "─") && strings.Trim(lines[i-1], "─ ") == "" {
			if len(qs) == 1 && l == "Ask · "+qs[0].Header {
				return askSingle, i
			}
			if len(qs) > 1 && strings.HasPrefix(l, "Ask  ") {
				for j := i; j < min(i+1+questionTabMaxWrap, len(lines)); j++ {
					line := questionLine(lines[j])
					if line == "" {
						break
					}
					if !strings.HasSuffix(line, "Submit") {
						continue
					}
					if matchAskHeaders(strings.TrimPrefix(strings.TrimSpace(strings.Join(lines[i:j+1], " ")), "Ask"), qs) {
						return askTabs, j
					}
					break
				}
			}
			// Do not treat an unfamiliar Ask panel as an untabbed single-select.
			return plainQuestion, i
		}
		if !strings.HasPrefix(l, "←") || !strings.ContainsAny(l, "☐☒✔→") {
			continue
		}
		hasArrow, hasSubmit := false, false
		for j := i; j < min(i+1+questionTabMaxWrap, len(lines)); j++ {
			line := questionLine(lines[j])
			if line == "" || strings.HasPrefix(line, "─") || strings.HasPrefix(line, "❯") {
				break
			}
			hasArrow = hasArrow || strings.HasSuffix(line, "→")
			hasSubmit = hasSubmit || slices.Contains(strings.Fields(line), "Submit")
			if hasArrow && hasSubmit {
				return legacyTabs, j
			}
		}
	}
	return plainQuestion, -1
}

// Claude Code 2.1.341 shortens long headers with a trailing ellipsis.
// Match the full header first: the header itself may contain spaces or colons.
func cutAskHeader(line, header, sep string) (string, bool) {
	if rest, ok := strings.CutPrefix(line, header+sep); ok && header != "…" {
		return rest, true
	}
	prefix, rest, ok := strings.Cut(line, "…"+sep)
	return rest, ok && prefix != "" && strings.HasPrefix(header, prefix)
}

func matchAskHeaders(tabs string, qs []protocol.Question) bool {
	for _, q := range qs {
		rest, ok := cutAskHeader(strings.TrimSpace(tabs), q.Header, " ")
		if !ok {
			return false
		}
		tabs = strings.TrimPrefix(rest, "✔")
	}
	return strings.TrimSpace(tabs) == "Submit"
}

// stripQuestionLines joins lines while removing the leading "│" rail Claude
// Code prepends to every line of a wrapped or multi-line question (2.1.331).
func stripQuestionLines(lines []string) string {
	var b strings.Builder
	for _, l := range lines {
		b.WriteString(questionLine(l))
	}
	return b.String()
}

func afterQuestion(lines []string, want string) ([]string, bool) {
	want = squash(stripQuestionLines(strings.Split(want, "\n")))
	for start := range lines {
		line := squash(questionLine(lines[start]))
		if line == "" || !strings.HasPrefix(want, line) {
			continue
		}
		rest := want[len(line):]
		end := start + 1
		for rest != "" && end < len(lines) {
			var ok bool
			rest, ok = strings.CutPrefix(rest, squash(questionLine(lines[end])))
			if !ok {
				break
			}
			end++
		}
		if rest == "" {
			return lines[end:], true
		}
	}
	return nil, false
}

// The 2.1.341 review pads short headers and wraps long answers. Consume
// exactly the expected answers before checking the two numbered actions.
func reviewLines(lines []string, qs []protocol.Question, answers []string) ([]string, bool) {
	lines = slices.DeleteFunc(lines, func(s string) bool { return strings.TrimSpace(s) == "" })
	if len(qs) != len(answers) {
		return nil, false
	}
	for i, q := range qs {
		if len(lines) == 0 {
			return nil, false
		}
		part, ok := cutAskHeader(strings.TrimSpace(lines[0]), q.Header, ": ")
		if !ok {
			return nil, false
		}
		want := squash(answers[i])
		for {
			want, ok = strings.CutPrefix(want, squash(part))
			if !ok {
				return nil, false
			}
			lines = lines[1:]
			if want == "" {
				break
			}
			if len(lines) == 0 {
				return nil, false
			}
			part = lines[0]
		}
	}
	return lines, len(lines) >= 2 && questionLine(lines[0]) == "❯ 1. Submit answers" && questionLine(lines[1]) == "2. Cancel"
}

func readQuestion(screen string, qs []protocol.Question, i int, summaries []string) (questionPage, bool) {
	var p questionPage
	if !promptShown(screen) {
		return p, false
	}
	lines := strings.Split(screen, "\n")
	layout, tabs := questionTabs(lines, qs)
	if layout == plainQuestion && (tabs >= 0 || len(qs) != 1 || qs[0].MultiSelect || i != 0) {
		return p, false
	}
	lines = lines[tabs+1:]
	var ok bool
	switch {
	case i < len(qs):
		lines, ok = afterQuestion(lines, qs[i].Question)
	case layout == legacyTabs:
		lines, ok = afterQuestion(lines, reviewTitle)
	case layout == askTabs:
		lines, ok = reviewLines(lines, qs, summaries)
	}
	if !ok {
		return p, false
	}
	p = questionPage{layout: layout, lines: lines, cursor: -1}
	for n, line := range lines {
		text := questionLine(line)
		label := strings.TrimSpace(strings.TrimPrefix(text, "❯"))
		if !strings.HasPrefix(text, "❯") {
			continue
		}
		if m := answerOption.FindStringSubmatch(text); m != nil {
			p.number, _ = strconv.Atoi(m[2])
			p.label = m[3]
		} else if label == "Submit" || label == "Next" {
			p.label = label
		} else {
			continue // A description can quote a shell prompt.
		}
		if p.cursor >= 0 {
			return p, false
		}
		p.cursor = n
	}
	return p, p.cursor >= 0
}

// answerErrors words the reasons attach.AnswerKeys refuses answers.
var answerErrors = []struct {
	err error
	msg string
}{
	{attach.ErrAnswerCount, "回答的题数和提问的题数不一致"},
	{attach.ErrOptionRange, "选的选项不存在"},
	{attach.ErrNoAnswer, "有题目还没回答"},
	{attach.ErrSingleAnswer, "单选题只能选一个答案"},
}

// answerSteps returns the keys of an answer in groups (see
// attach.AnswerKeys); a permission prompt takes one.
func answerSteps(p *protocol.Pending, body protocol.ChatAnswerRequest) ([][]attach.Step, error) {
	badDecision := &opError{protocol.CodeInvalidParams, "权限请求只能选允许或拒绝"}
	if p.Kind == protocol.PendingPermission {
		switch {
		case len(body.Answers) > 0:
			return nil, badDecision
		case body.Decision == protocol.DecisionAllow:
			return [][]attach.Step{attach.AllowKeys()}, nil
		case body.Decision == protocol.DecisionDeny:
			return [][]attach.Step{attach.DenyKeys()}, nil
		}
		return nil, badDecision
	}
	if body.Decision != "" {
		return nil, &opError{protocol.CodeInvalidParams, "提问要选选项或填写回答，不能选允许或拒绝"}
	}
	groups, err := attach.AnswerKeys(p.Questions, body.Answers)
	if err != nil {
		for _, a := range answerErrors {
			if errors.Is(err, a.err) {
				return nil, &opError{protocol.CodeInvalidParams, a.msg}
			}
		}
		return nil, err
	}
	return groups, nil
}

// interruptWait is how long the message may take to come back after Esc.
var interruptWait = 3 * time.Second

// interrupt sends Esc only while the session works and shows its input.
// Before any output, Claude Code can return the message instead of recording
// an interruption. The device can claim it after saving its text and images.
func (h *Handler) interrupt(ctx context.Context, req protocol.Envelope) protocol.Envelope {
	var body protocol.ChatInterruptRequest
	target, err := h.decodeSession(ctx, req, &body, &body.SessionID)
	if err != nil {
		return failWith(req, err)
	}
	var res protocol.ChatInterruptResponse
	if target.SessionState(false) != protocol.StateWorking {
		return agent.Reply(req, res)
	}
	f := openFollower(h.opts.Source.ClaudeDir, target.SessionID)
	if f != nil && f.Pending(target.Blocked()) != nil {
		return agent.Reply(req, res)
	}
	clicked := lastInterruptUser(f)
	err = h.withTerm(ctx, target, func(t *attach.Term) error {
		now, err := h.lookup(ctx, target.ID)
		if err != nil {
			return err
		}
		if now.SessionID != target.SessionID || now.SessionState(false) != protocol.StateWorking {
			return nil
		}
		if _, err := waitInput(t, errPoppedOp); err != nil {
			return err
		}
		latest := openFollower(h.opts.Source.ClaudeDir, target.SessionID)
		if latest != nil && latest.Pending(now.Blocked()) != nil ||
			f != nil && !sameInterruptUser(clicked, lastInterruptUser(latest)) {
			return nil
		}
		if err := ctx.Err(); err != nil {
			return err
		}
		// A lost response must not stop us from recording the offer.
		t, cancel := t.Detached(interruptWait)
		defer cancel()
		var before attach.View
		sent, err := pressInput(t, attach.InterruptKeys()[0], errPoppedOp, func(v attach.View) bool {
			before = v
			return screenWorking(v.Text())
		})
		if err != nil || !sent {
			return err
		}
		if !inputEmpty(before.Text()) || interruptQueued(before.Text(), latest) {
			t.WaitFor(func(s string) bool { return !screenWorking(s) }, interruptWait)
			return nil
		}
		res = h.findHandback(t, target, latest, before)
		return nil
	})
	if err != nil {
		return failWith(req, err)
	}
	return agent.Reply(req, res)
}

func (h *Handler) findHandback(t *attach.Term, target discovery.Target, f *transcript.Follower, before attach.View) (res protocol.ChatInterruptResponse) {
	previous, _ := interruptMarkers(before.Lines)
	// Poll and inspect the screen together: the draft can appear before
	// Claude Code creates or appends to the transcript.
	t.WaitFor(func(string) bool {
		if f == nil {
			f = openFollower(h.opts.Source.ClaudeDir, target.SessionID)
		} else if _, err := f.Poll(); err != nil {
			return true
		}
		v := t.View()
		if v.Unreliable {
			return false
		}
		screen := v.Text()
		if interruptQueued(screen, f) {
			return true
		}
		prompt := interruptPrompt(f)
		lines := v.Lines
		n, latest := interruptMarkers(lines)
		flat := squash(prompt.Text)
		// An older marker can become the last one when the early interrupt
		// removes the latest prompt from above the input box.
		if latest && (n > previous || flat != "" && screenUserCount(lines, flat) >= max(1, screenUserCount(before.Lines, flat))) {
			return true
		}
		box, ok := inputBox(screen)
		if prompt.UUID == "" || !ok || !box.closed || box.empty() || box.bash || screenWorking(screen) {
			return false
		}
		text, loggedImages := stripImagePrefix(prompt.Text)
		if box.hidden != "" {
			if tail := squash(box.body); tail != "" && strings.HasSuffix(squash(text), tail) {
				res.Notice = "原话太长，留在电脑输入框里"
				return true
			}
			return false
		}
		shown, shownImages := stripImagePrefix(box.body)
		if !restoredTextMatches(shown, text) && !(shownImages > 0 && shown == "" && text == "") {
			return false
		}
		if shownImages == len(prompt.Images) && loggedImages <= shownImages {
			res.Handback = h.handbacks.add(target, rewindMark{prompt.UUID, f.Last()}, box.body, text, prompt.Images)
		}
		return true
	}, interruptWait)
	return res
}

func interruptQueued(screen string, f *transcript.Follower) bool {
	for _, line := range strings.Split(screen, "\n") {
		if text, ok := strings.CutPrefix(strings.TrimSpace(line), "⎿"); ok && strings.HasPrefix(strings.ToLower(strings.TrimSpace(text)), "queued ·") {
			return true
		}
	}
	if f != nil {
		items, _ := f.Page(0, protocol.ChatPageSize)
		return slices.ContainsFunc(items, func(it transcript.Item) bool { return it.Queued })
	}
	return false
}

func lastInterruptUser(f *transcript.Follower) transcript.Item {
	return findInterruptUser(f, false)
}

func sameInterruptUser(a, b transcript.Item) bool {
	return a.Seq == b.Seq && a.UUID == b.UUID && a.Text == b.Text
}

// interruptPrompt finds the last sent user message if no output follows it.
func interruptPrompt(f *transcript.Follower) transcript.Item {
	return findInterruptUser(f, true)
}

func findInterruptUser(f *transcript.Follower, noOutput bool) transcript.Item {
	if f != nil {
		for before := int64(0); ; {
			items, more := f.Page(before, protocol.ChatPageSize)
			for _, it := range slices.Backward(items) {
				switch it.Kind {
				case protocol.ItemAssistant, protocol.ItemTool, protocol.ItemInterrupted:
					if noOutput {
						return transcript.Item{}
					}
				case protocol.ItemUser:
					if !it.Queued {
						return it
					}
				}
			}
			if !more {
				break
			}
			before = items[0].Seq
		}
	}
	return transcript.Item{}
}

func interruptMarkers(lines []string) (n int, latest bool) {
	current := true
	for _, line := range slices.Backward(lines[:inputRule(lines)]) {
		if strings.HasPrefix(line, "❯") {
			current = false
		}
		// 2.1.341 marks it with "∷" instead of "⎿".
		line = strings.TrimSpace(strings.TrimLeft(strings.TrimSpace(line), "⎿∷"))
		if strings.EqualFold(line, "Interrupted") || strings.HasPrefix(strings.ToLower(line), "interrupted · ") {
			n++
			latest = latest || current
		}
	}
	return n, latest
}

var pasteSummary = regexp.MustCompile(`^\[Pastedtext#[1-9][0-9]*\+([0-9]+)lines\]$`)

var imagePrefix = regexp.MustCompile(`^\[Image #[1-9][0-9]*\]`)

func stripImagePrefix(text string) (string, int) {
	n := 0
	for text = strings.TrimSpace(text); ; n++ {
		prefix := imagePrefix.FindString(text)
		if prefix == "" {
			return text, n
		}
		text = strings.TrimSpace(text[len(prefix):])
	}
}

func restoredTextMatches(input, message string) bool {
	shown, full := squash(input), squash(message)
	if shown == "" {
		return false
	}
	if shown == full {
		return true
	}
	if m := pasteSummary.FindStringSubmatch(shown); m != nil {
		return m[1] == strconv.Itoa(strings.Count(message, "\n"))
	}
	// A long prompt may be clipped. Without an ellipsis, don't match a
	// short fragment that could be an unrelated draft.
	if strings.HasSuffix(shown, "…") && restoredQuote(shown, full) {
		return true
	}
	if tail, clipped := strings.CutPrefix(shown, "…"); clipped && tail != "" {
		return strings.HasSuffix(full, tail)
	}
	return utf8.RuneCountInString(shown) >= 24 && (strings.HasPrefix(full, shown) || strings.HasSuffix(full, shown))
}

// openPicker runs /model only on an empty input and reads the picker.
// On an open picker or prompt, Enter would save the default model or allow the prompt.
// Once /model went out, Esc closes the picker even if the request was
// given up, unless another prompt has taken its place.
func openPicker(ctx context.Context, t *attach.Term) ([]attach.PickerItem, error) {
	if _, err := waitInput(t, errOffInput); err != nil {
		return nil, err
	}
	keys := attach.OpenModelPickerKeys()
	sent, err := pressInput(t, keys[0], errOffInput, func(v attach.View) bool {
		return inputEmpty(v.Text())
	})
	if err != nil {
		return nil, err
	}
	if !sent {
		return nil, rewindFailed("电脑上的输入框里有还没发出去的字，清空以后再切模型")
	}
	fail := func(err error) ([]attach.PickerItem, error) {
		if cerr := closePanel(t); cerr != nil {
			return nil, cerr
		}
		return nil, err
	}
	// No Esc for a prompt that came up meanwhile: it would deny it.
	if _, err := waitInput(t, errPoppedOp); err != nil {
		return nil, err
	}
	sent, err = pressInput(t, keys[1], errPoppedOp, func(v attach.View) bool {
		box, _ := inputBox(v.Text())
		return !box.bash && box.hidden == "" && box.body == "/model"
	})
	if err != nil {
		if errors.Is(err, context.Canceled) || errors.Is(err, context.DeadlineExceeded) {
			return fail(err)
		}
		return nil, err
	}
	if !sent {
		return nil, rewindFailed("电脑上的输入框里有还没发出去的字，清空以后再切模型")
	}
	found := t.WaitFor(func(s string) bool {
		_, ok := attach.ParsePicker(s)
		return ok && attach.PickerOpen(s)
	}, pickerTimeout)
	if err := ctx.Err(); err != nil {
		return fail(err)
	}
	if !found {
		return fail(&opError{protocol.CodeInternal, "电脑上的模型选择界面没有出现，已取消"})
	}
	t.WaitQuiet(redrawQuiet, redrawMax)
	if err := ctx.Err(); err != nil {
		return fail(err)
	}
	items, ok := attach.ParsePicker(t.Screen())
	if !ok {
		return fail(&opError{protocol.CodeInternal, "读不出模型选择界面的内容，已取消"})
	}
	return items, nil
}

// modelIDs names each picker entry by its label; entries sharing a label
// get "#<number>" appended so the id stays unique.
func modelIDs(items []attach.PickerItem) []string {
	count := map[string]int{}
	for _, it := range items {
		count[it.Label]++
	}
	ids := make([]string, len(items))
	for i, it := range items {
		ids[i] = it.Label
		if count[it.Label] > 1 {
			ids[i] += "#" + strconv.Itoa(it.Number)
		}
	}
	return ids
}

func (h *Handler) models(ctx context.Context, req protocol.Envelope) protocol.Envelope {
	var body protocol.ChatModelsRequest
	target, err := h.decodeSession(ctx, req, &body, &body.SessionID)
	if err != nil {
		return failWith(req, err)
	}
	var models []protocol.ModelOption
	err = h.withTerm(ctx, target, func(t *attach.Term) error {
		items, err := openPicker(ctx, t)
		if err != nil {
			return err
		}
		ids := modelIDs(items)
		models = make([]protocol.ModelOption, len(items))
		for i, it := range items {
			models[i] = protocol.ModelOption{ID: ids[i], Label: it.Label, Description: it.Description, Current: it.Current}
		}
		if err := closePanel(t); err != nil {
			return err
		}
		return waitPickerClosed(ctx, t, false)
	})
	if err != nil {
		return failWith(req, err)
	}
	return agent.Reply(req, protocol.ChatModelsResponse{Models: models})
}

// setModel picks the model in the /model picker with s, "this session
// only". Neither /model <name> nor Enter on the list is used: both save
// the model as the default in ~/.claude/settings.json.
func (h *Handler) setModel(ctx context.Context, req protocol.Envelope) protocol.Envelope {
	var body protocol.ChatSetModelRequest
	target, err := h.decodeSession(ctx, req, &body, &body.SessionID)
	if err != nil {
		return failWith(req, err)
	}
	if body.Model == "" {
		return agent.Fail(req, protocol.CodeInvalidParams, "缺少要切换的模型")
	}
	err = h.withTerm(ctx, target, func(t *attach.Term) error {
		items, err := openPicker(ctx, t)
		if err != nil {
			return err
		}
		var from, to int
		for i, id := range modelIDs(items) {
			if id == body.Model {
				to = items[i].Number
			}
			if items[i].Cursor {
				from = items[i].Number
			}
		}
		if to == 0 || from == 0 {
			if cerr := closePanel(t); cerr != nil {
				return cerr
			}
			if to == 0 {
				return &opError{protocol.CodeInvalidParams, "模型列表里没有这个模型，已取消"}
			}
			return &opError{protocol.CodeInternal, "找不到模型选择界面的光标位置，已取消"}
		}
		at := func(s string) (int, bool) {
			if !attach.PickerOpen(s) || hasInputBox(s) {
				return 0, false
			}
			current, ok := attach.ParsePicker(s)
			if !ok || len(current) != len(items) {
				return 0, false
			}
			cursor := 0
			for i, row := range current {
				if row.Number != items[i].Number || row.Label != items[i].Label || row.Description != items[i].Description {
					return 0, false
				}
				if row.Cursor {
					cursor = row.Number
				}
			}
			return cursor, cursor != 0
		}
		cursorErr := &opError{protocol.CodeInternal, "找不到模型选择界面的光标位置，已取消"}
		keys := attach.PickModelKeys(from, to)
		delta := 1
		if to < from {
			delta = -1
		}
		deadline := time.Now().Add(pickerTimeout)
		for _, key := range keys[:len(keys)-1] {
			if err := move(t, key, at, from, from+delta, deadline, false); err != nil {
				_ = closePanel(t)
				if _, ok := err.(moveError); ok {
					return cursorErr
				}
				return err
			}
			from += delta
		}
		sent, err := t.SendIf(func(v attach.View) bool { n, ok := at(v.Text()); return ok && n == to }, keys[len(keys)-1])
		if err != nil || !sent {
			_ = closePanel(t)
			if err != nil {
				return err
			}
			return cursorErr
		}
		return waitPickerClosed(ctx, t, true)
	})
	if err != nil {
		return failWith(req, err)
	}
	return agent.Reply(req, struct{}{})
}

// switchableModes are the modes of the Shift+Tab cycle (design D7).
// Bypass is in the cycle only when enabled at session launch. Otherwise,
// cycling to bypass returns to the starting mode and reports an error.
var switchableModes = map[protocol.PermissionMode]bool{
	protocol.PermissionDefault:     true,
	protocol.PermissionAcceptEdits: true,
	protocol.PermissionPlan:        true,
	protocol.PermissionAuto:        true,
	protocol.PermissionBypass:      true,
}

// readMode redraws the screen and reads the mode from the status line.
func readMode(t *attach.Term) (protocol.PermissionMode, bool, error) {
	if err := sendInputKeys(t, attach.RedrawKeys(), errPoppedOp); err != nil {
		return "", false, err
	}
	t.WaitQuiet(redrawQuiet, redrawMax)
	v, err := waitInput(t, errPoppedOp)
	if err != nil {
		return "", false, err
	}
	mode, ok := readScreenMode(v)
	return mode, ok, nil
}

func readScreenMode(v attach.View) (protocol.PermissionMode, bool) {
	// A prompt can hide the status line while still showing text that names a mode.
	box, _ := inputBox(v.Text())
	if v.Unreliable || !box.closed {
		return "", false
	}
	return attach.ParseMode(strings.Join(v.Lines[box.bottom+1:], "\n"))
}

func (h *Handler) setPermissionMode(ctx context.Context, req protocol.Envelope) protocol.Envelope {
	var body protocol.ChatSetPermissionModeRequest
	target, err := h.decodeSession(ctx, req, &body, &body.SessionID)
	if err != nil {
		return failWith(req, err)
	}
	if !switchableModes[body.Mode] {
		return agent.Fail(req, protocol.CodeInvalidParams, "这个权限模式不能从设备切换")
	}
	err = h.withTerm(ctx, target, func(t *attach.Term) (opErr error) {
		if _, err := waitInput(t, errOffInput); err != nil {
			return err
		}
		var beforePress string
		defer func() {
			if opErr != nil && beforePress != "" {
				// The last Shift+Tab may have landed even if its wait was canceled.
				t, cancel := t.Detached(redrawMax)
				defer cancel()
				if errors.Is(opErr, context.Canceled) || errors.Is(opErr, context.DeadlineExceeded) {
					t.WaitFor(func(screen string) bool { return screen != beforePress }, time.Second)
				}
				t.WaitQuiet(redrawQuiet, redrawMax)
				if mode, ok := readScreenMode(t.View()); ok {
					h.setScreenMode(target.ID, mode)
				}
			}
		}()
		// start is the first mode read; moved is set once another mode shows,
		// so a press the screen has not caught up with is not a full cycle.
		var start protocol.PermissionMode
		moved := false
		for presses := 0; ; presses++ {
			mode, ok, err := readMode(t)
			if err := ctx.Err(); err != nil {
				return err
			}
			if err != nil {
				return err
			}
			if !ok {
				return attach.ErrUnreliableScreen
			}
			if mode == body.Mode {
				h.setScreenMode(target.ID, mode)
				return nil
			}
			if start != "" && mode != start {
				moved = true
			}
			cycled := moved && mode == start
			if cycled && body.Mode == protocol.PermissionBypass {
				return &opError{protocol.CodeInvalidParams, "这个会话启动时没开 bypass，切不过去"}
			}
			if cycled || presses == maxModePresses {
				return &opError{protocol.CodeInternal, fmt.Sprintf("按了 %d 次切换键仍没到目标权限模式", presses)}
			}
			if start == "" {
				start = mode
			}
			// Shift+Tab on a permission prompt for an edit allows all
			// edits for the session.
			if _, err := waitInput(t, errPoppedOp); err != nil {
				return err
			}
			sent, err := pressInput(t, attach.CycleModeKeys()[0], errPoppedOp, func(v attach.View) bool {
				beforePress = v.Text()
				now, ok := readScreenMode(v)
				return ok && now == mode
			})
			if err != nil {
				return err
			}
			if !sent {
				return attach.ErrUnreliableScreen
			}
		}
	})
	if err != nil {
		return failWith(req, err)
	}
	return agent.Reply(req, struct{}{})
}

func (h *Handler) commands(ctx context.Context, req protocol.Envelope) protocol.Envelope {
	var body protocol.ChatCommandsRequest
	target, err := h.decodeSession(ctx, req, &body, &body.SessionID)
	if err != nil {
		return failWith(req, err)
	}
	var skills []protocol.Command
	if f := openFollower(h.opts.Source.ClaudeDir, target.SessionID); f != nil {
		skills = f.Info().Skills
	}
	var flags []string
	if t, ok := h.opts.Source.SessionTemplate(target.ID); ok {
		flags = t.Flags
	}
	userSkills, userCommands := userSources(flags, h.opts.Source.ClaudeDir)
	local := transcript.LocalCommands(h.opts.Source.ClaudeDir, target.Cwd, userSkills, userCommands)
	return agent.Reply(req, protocol.ChatCommandsResponse{Commands: transcript.Commands(skills, local)})
}

// userSources tells whether a session launched with flags loads the
// skills and the commands under claudeDir. --setting-sources without
// "user" leaves both out, as for the account login, which adds the skills
// back with an --add-dir whose .claude/skills leads to them.
func userSources(flags []string, claudeDir string) (skills, commands bool) {
	i := slices.Index(flags, "--setting-sources")
	if i < 0 || i+1 >= len(flags) || slices.Contains(strings.Split(flags[i+1], ","), "user") {
		return true, true
	}
	want, err := filepath.EvalSymlinks(filepath.Join(claudeDir, "skills"))
	if err != nil {
		return false, false
	}
	for j, f := range flags {
		if f != "--add-dir" || j+1 >= len(flags) {
			continue
		}
		if got, err := filepath.EvalSymlinks(filepath.Join(flags[j+1], ".claude", "skills")); err == nil && got == want {
			return true, false
		}
	}
	return false, false
}

// setScreenMode records the mode read from the status line of session id
// for its open chat, which then reports it.
func (h *Handler) setScreenMode(id string, mode protocol.PermissionMode) {
	h.mu.Lock()
	s := h.chats[id]
	h.mu.Unlock()
	if s == nil {
		return
	}
	s.mu.Lock()
	s.screenMode = mode
	s.mu.Unlock()
	s.pushChanges()
}
