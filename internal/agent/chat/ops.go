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
const (
	pickerTimeout = 10 * time.Second
	confirmWait   = 1500 * time.Millisecond
	redrawQuiet   = 400 * time.Millisecond
	redrawMax     = 4 * time.Second
	// maxModePresses bounds Shift+Tab presses: the cycle has up to five modes.
	maxModePresses = 4
)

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

// currentPending reads the session's pending prompt from its transcript.
func (h *Handler) currentPending(target discovery.Target) *protocol.Pending {
	f := openFollower(h.opts.Source.ClaudeDir, target.SessionID)
	if f == nil {
		return nil
	}
	return f.Pending(target.Blocked())
}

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
	p := h.currentPending(target)
	if p == nil && strings.HasPrefix(body.ToolUseID, dialogPrefix) && target.Blocked() {
		return h.answerDialog(ctx, req, target, body)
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
		if p := h.currentPending(target); p == nil || p.ToolUseID != body.ToolUseID {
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
			current := h.currentPending(target)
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

func typeAnswer(ctx context.Context, t *attach.Term, questions []protocol.Question, groups [][]attach.Step, pending func() bool) error {
	for i, g := range groups {
		if len(groups) > 1 && !questionShown(t.Screen(), questions, i) {
			if i == 0 {
				if screen := t.Screen(); hasInputBox(screen) || questionTabs(strings.Split(screen, "\n")) >= 0 {
					return errPendingChanged
				}
			}
			var goneSince time.Time
			t.WaitFor(func(s string) bool {
				if questionShown(s, questions, i) || hasInputBox(s) {
					return true
				}
				if questionTabs(strings.Split(s, "\n")) < 0 {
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
			screen := t.Screen()
			if strings.TrimSpace(screen) == "" {
				return attach.ErrUnreliableScreen
			}
			if !questionShown(screen, questions, i) {
				return errPendingChanged
			}
		}
		for j, step := range g {
			// AnswerKeys ends each multi-select group with Right.
			leaveMulti := i < len(questions) && questions[i].MultiSelect && j == len(g)-1
			if step.AnswerRow == 0 && !leaveMulti {
				if err := t.Send([]attach.Step{step}); err != nil {
					return err
				}
				continue
			}
			if !pending() {
				return errPendingChanged
			}
			sent, err := t.SendIf(func(v attach.View) bool {
				if leaveMulti {
					return answerChecksShown(v.Text(), questions, i, g)
				}
				return answerRowShown(v.Text(), questions, i, step)
			}, step)
			if err != nil {
				return err
			}
			if !sent {
				return errPendingChanged
			}
		}
	}
	return nil
}

var answerOption = regexp.MustCompile(`^(❯\s*)?(\d+)\.\s*(.*)$`)

func questionLine(s string) string {
	return strings.TrimSpace(strings.TrimPrefix(strings.TrimSpace(s), "│"))
}

// answerChecksShown checks every numbered checkbox, including the custom row.
// Only steps that select an option or type a custom answer have an AnswerRow.
func answerChecksShown(screen string, questions []protocol.Question, i int, steps []attach.Step) bool {
	lines, ok := questionOptions(screen, questions, i)
	if !ok || !promptShown(screen) {
		return false
	}
	want := make([]bool, len(questions[i].Options)+1)
	for _, step := range steps {
		if step.AnswerRow > 0 {
			want[step.AnswerRow-1] = true
		}
	}
	seen := 0
	for n, line := range lines {
		row := answerOption.FindStringSubmatch(questionLine(line))
		if row == nil {
			continue
		}
		label, checked, ok := answerCheckbox(row[3])
		if !ok {
			continue
		}
		if seen == len(want) || row[2] != strconv.Itoa(seen+1) || checked != want[seen] {
			return false
		}
		if seen < len(questions[i].Options) && !answerLabelShown(label, questions[i].Options[seen].Label, lines[n+1:], false) {
			return false
		}
		seen++
	}
	return seen == len(want)
}

func answerCheckbox(label string) (string, bool, bool) {
	for _, mark := range []string{"[ ]", "☐", "[✔]", "☒", "☑"} {
		if text, ok := strings.CutPrefix(label, mark); ok {
			return text, mark != "[ ]" && mark != "☐", true
		}
	}
	return label, false, false
}

func answerRowShown(screen string, questions []protocol.Question, i int, step attach.Step) bool {
	if !promptShown(screen) {
		return false
	}
	lines, _ := questionOptions(screen, questions, i)
	for n, line := range lines {
		m := answerOption.FindStringSubmatch(questionLine(line))
		if m == nil || m[1] == "" {
			continue
		}
		if m[2] != strconv.Itoa(step.AnswerRow) {
			return false
		}
		label := m[3]
		if i == len(questions) {
			return label == step.AnswerLabel
		}
		if questions[i].MultiSelect {
			var checked, ok bool
			label, checked, ok = answerCheckbox(label)
			if !ok || checked {
				return false
			}
		}
		custom := step.AnswerRow > len(questions[i].Options)
		return answerLabelShown(label, step.AnswerLabel, lines[n+1:], custom)
	}
	return false
}

func answerLabelShown(label, expected string, rest []string, custom bool) bool {
	normalize := squash
	if custom {
		// A multi-select question draws "[ ] Type something" without the
		// period of a single-select one (Claude Code 2.1.336).
		normalize = func(s string) string { return strings.TrimSuffix(strings.TrimSpace(s), ".") }
	} else {
		label, _, _ = strings.Cut(strings.TrimSpace(label), "  ")
	}
	want := normalize(expected)
	shown := normalize(label)
	for _, next := range rest {
		if shown == want || strings.HasSuffix(shown, "…") {
			break
		}
		part := questionLine(next)
		if part == "" || answerOption.MatchString(part) || !strings.HasPrefix(want, shown) {
			break
		}
		shown += normalize(part)
	}
	if custom {
		return shown == want
	}
	shown = strings.TrimSuffix(shown, "…")
	return shown != "" && strings.HasPrefix(want, shown)
}

// reviewTitle heads the page that submits the answers (RESULTS.md).
const reviewTitle = "Review your answers"

// questionTabMaxWrap is the most continuation lines a wrapped question tab bar
// can span below the "←" line when 3-4 long headers exceed the screen width.
const questionTabMaxWrap = 3

// questionTabs is the index of the lowest line of the tab bar of a question
// prompt answered in more than one step, "← ☐ 颜色 ☐ 动物 ✔ Submit →"
// (RESULTS.md), or -1. When long headers wrap the tab bar across lines so
// Submit lands below "←", the index of the Submit line is returned.
func questionTabs(lines []string) int {
	for i := len(lines) - 1; i >= 0; i-- {
		l := questionLine(lines[i])
		if !strings.HasPrefix(l, "←") {
			continue
		}
		if strings.Contains(l, "Submit") {
			return i
		}
		if !strings.ContainsAny(l, "☐☒✔→") {
			continue
		}
		end := min(i+1+questionTabMaxWrap, len(lines))
		for j := i + 1; j < end; j++ {
			cont := questionLine(lines[j])
			if cont == "" || strings.HasPrefix(cont, "─") || strings.HasPrefix(cont, "❯") {
				break
			}
			if strings.Contains(cont, "Submit") {
				return j
			}
		}
	}
	return -1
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

// questionShown reports whether the screen shows, under the prompt's tab
// bar, question i of questions, or past the last one the review page.
// Spaces and leading "│" rails on wrapped lines are left out.
func questionShown(screen string, questions []protocol.Question, i int) bool {
	_, ok := questionOptions(screen, questions, i)
	return ok
}

func questionOptions(screen string, questions []protocol.Question, i int) ([]string, bool) {
	lines := strings.Split(screen, "\n")
	tabs := questionTabs(lines)
	if tabs < 0 && (len(questions) != 1 || questions[0].MultiSelect || i != 0) {
		return nil, false
	}
	want := reviewTitle
	if i < len(questions) {
		want = questions[i].Question
	}
	lines = lines[tabs+1:]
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
const interruptWait = 3 * time.Second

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
		if text, ok := strings.CutPrefix(strings.TrimSpace(line), "⎿"); ok && strings.HasPrefix(strings.TrimSpace(text), "Queued ·") {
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
		line = strings.TrimSpace(strings.TrimPrefix(strings.TrimSpace(line), "⎿"))
		if line == "Interrupted" || strings.HasPrefix(line, "Interrupted · ") {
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
