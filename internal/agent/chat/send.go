package chat

import (
	"bytes"
	"context"
	"crypto/rand"
	"encoding/hex"
	"encoding/json"
	"errors"
	"fmt"
	"os"
	"path/filepath"
	"regexp"
	"slices"
	"strings"
	"time"

	"clauderc/internal/agent"
	"clauderc/internal/agent/attach"
	"clauderc/internal/agent/discovery"
	"clauderc/internal/agent/transcript"
	"clauderc/internal/protocol"
)

// UploadMaxAge is how long uploaded pictures are kept (design D7).
const UploadMaxAge = 24 * time.Hour

// imageExt maps the picture types chat.send accepts to file extensions.
var imageExt = map[string]string{"image/png": ".png", "image/jpeg": ".jpg"}

// uploadName matches the names saveImages gives uploads: 16 random bytes
// in hex plus an extension of imageExt. Only such files are cleaned up.
var uploadName = regexp.MustCompile(`^[0-9a-f]{32}\.(png|jpg)$`)

func (h *Handler) send(ctx context.Context, req protocol.Envelope) protocol.Envelope {
	var body protocol.ChatSendRequest
	if err := json.Unmarshal(req.Body, &body); err != nil {
		return failWith(req, errBadRequest)
	}
	// Cleaned first, so the checks see what will be typed.
	body.Text = attach.CleanText(body.Text)
	if msg := checkMessage(body); msg != "" {
		return agent.Fail(req, protocol.CodeInvalidParams, msg)
	}
	dedupKey := ""
	if body.ClientReqID != "" {
		dedupKey = body.SessionID + "\x00" + body.ClientReqID
	}
	res, err := h.sendDedup.Do(ctx, dedupKey, func() (protocol.ChatSendResponse, error) {
		return h.sendOnce(ctx, body)
	})
	if err != nil {
		return failWith(req, err)
	}
	return agent.Reply(req, res)
}

func (h *Handler) sendOnce(ctx context.Context, body protocol.ChatSendRequest) (protocol.ChatSendResponse, error) {
	target, err := h.lookup(ctx, body.SessionID)
	if err != nil {
		return protocol.ChatSendResponse{}, err
	}
	if instruction, ok := h.forkHere(target, body); ok {
		if err := h.opts.Forker.Fork(ctx, target.ID, instruction); err != nil {
			return protocol.ChatSendResponse{}, err
		}
		return protocol.ChatSendResponse{}, nil
	}
	if !target.Running {
		if h.opts.Waker == nil {
			return protocol.ChatSendResponse{}, errStopped
		}
		if !h.leaveStoppedInput(target) {
			return protocol.ChatSendResponse{}, errSaveHandbacks
		}
		if err := h.opts.Waker.Wake(ctx, target.SessionID, h.hold); err != nil {
			// A Waker failure with a protocol code, such as a working
			// directory that is gone, tells the phone why.
			var pe *protocol.Error
			if errors.As(err, &pe) {
				return protocol.ChatSendResponse{}, &opError{pe.Code, "唤醒会话失败：" + pe.Message}
			}
			return protocol.ChatSendResponse{}, &opError{protocol.CodeInternal, "唤醒会话失败，请稍后重试"}
		}
	}
	paths, err := h.saveImages(body.Images)
	if err != nil {
		return protocol.ChatSendResponse{}, &opError{protocol.CodeInternal, "保存图片失败"}
	}
	conn, err := h.pool.Acquire(ctx, target.ID)
	if err != nil {
		return protocol.ChatSendResponse{}, &opError{protocol.CodeInternal, "接入会话失败，请稍后重试"}
	}
	defer h.pool.Release(target.ID)
	unlock, err := h.lockSession(ctx, h.sending, target.ID)
	if err != nil {
		return protocol.ChatSendResponse{}, err
	}
	defer unlock()

	if transcript.IsPanelCommand(body.Text) && len(paths) == 0 {
		queued, err := h.sendPanel(ctx, target, conn, strings.TrimSpace(body.Text))
		return protocol.ChatSendResponse{Queued: queued}, err
	}

	w := &watch{claudeDir: h.opts.Source.ClaudeDir, sessionID: target.SessionID}
	w.f = openFollower(w.claudeDir, w.sessionID)
	steps := attach.SendKeys(body.Text, paths, h.opts.ImageWait)
	err = conn.Do(ctx, func(t *attach.Term) error {
		if err := h.prepareSend(t, target); err != nil {
			return err
		}
		return inputWriteError(sendInputKeys(t, steps, errPopped))
	})
	if err != nil {
		return protocol.ChatSendResponse{}, err
	}
	var checkClear func() bool
	if commandName(body.Text) == "/clear" {
		checkClear = func() bool {
			updated, err := h.lookup(ctx, body.SessionID)
			return err == nil && updated.SessionID != "" && updated.SessionID != target.SessionID
		}
	}
	ok, queued, unknown := w.wait(ctx, body.Text, h.opts.DeliveryTimeout, checkClear)
	if unknown {
		return protocol.ChatSendResponse{}, &opError{protocol.CodeInvalidParams, fmt.Sprintf("会话不认识 %s 这个命令", commandName(body.Text))}
	}
	if !ok && strings.HasPrefix(strings.TrimSpace(body.Text), "/") {
		ok = tookCommand(ctx, conn, body.Text)
	}
	if !ok {
		return protocol.ChatSendResponse{}, &opError{protocol.CodeNotDelivered, fmt.Sprintf("消息发出后 %g 秒内没有出现在会话里，可能没有送达", h.opts.DeliveryTimeout.Seconds())}
	}
	return protocol.ChatSendResponse{Queued: queued}, nil
}

// lockSession waits for the operation under way on session id in table
// (h.sending or h.autoResuming), or for ctx to end, and returns what lets
// the next one go.
func (h *Handler) lockSession(ctx context.Context, table map[string]chan struct{}, id string) (func(), error) {
	h.mu.Lock()
	ch := table[id]
	if ch == nil {
		ch = make(chan struct{}, 1)
		table[id] = ch
	}
	h.mu.Unlock()
	select {
	case ch <- struct{}{}:
		return func() { <-ch }, nil
	case <-ctx.Done():
		return nil, ctx.Err()
	}
}

// forkHere reports whether the agent forks the session itself for a
// /fork in body, and with what instruction: Claude Code refuses /fork in
// a session launched with --setting-sources (2.1.329), as the account
// login is.
func (h *Handler) forkHere(target discovery.Target, body protocol.ChatSendRequest) (string, bool) {
	if h.opts.Forker == nil || len(body.Images) > 0 || commandName(body.Text) != "/fork" {
		return "", false
	}
	t, ok := h.opts.Source.SessionTemplate(target.ID)
	if !ok || !slices.Contains(t.Flags, "--setting-sources") {
		return "", false
	}
	return strings.TrimSpace(strings.TrimPrefix(strings.TrimSpace(body.Text), "/fork")), true
}

// panelTyped is how long a panel command may take to show in the input
// after it was pasted.
var panelTyped = 2 * time.Second

// sendPanel sends one of transcript.PanelCommands. Claude Code records it
// only once its panel closes, so the screen tells: the command must show in
// the input box before Enter, and be gone from it after: its panel open in
// place of the box, or the box empty when the command was queued, which its
// enqueue record then confirms.
func (h *Handler) sendPanel(ctx context.Context, target discovery.Target, conn *attach.Conn, cmd string) (queued bool, err error) {
	steps := attach.SendKeys(cmd, nil, 0)
	f := openFollower(h.opts.Source.ClaudeDir, target.SessionID)
	err = conn.Do(ctx, func(t *attach.Term) error {
		if err := h.prepareSend(t, target); err != nil {
			return err
		}
		if err := sendInputKeys(t, steps[:len(steps)-1], errPopped); err != nil {
			return inputWriteError(err)
		}
		if _, err := waitInput(t, errPopped); err != nil {
			return err
		}
		notTyped := &opError{protocol.CodeNotDelivered, "命令没有出现在会话的输入框里，没有发出"}
		if !t.WaitFor(func(sc string) bool { return inInput(sc, cmd) }, panelTyped) {
			if _, err := waitInput(t, errPopped); err != nil {
				return err
			}
			return notTyped
		}
		sent, err := pressInput(t, steps[len(steps)-1], errPopped, func(v attach.View) bool { return inInput(v.Text(), cmd) })
		if err != nil {
			return inputWriteError(err)
		}
		if !sent {
			return notTyped
		}
		if !t.WaitFor(func(sc string) bool { return inputTook(sc, cmd) }, h.opts.DeliveryTimeout) {
			return &opError{protocol.CodeNotDelivered, fmt.Sprintf("命令按下回车后 %g 秒内还留在输入框里，可能没有送达", h.opts.DeliveryTimeout.Seconds())}
		}
		if f == nil || target.SessionState(false) != protocol.StateWorking {
			return nil
		}
		before := f.QueuedCommands()
		t.WaitFor(func(sc string) bool {
			if _, err := f.Poll(); err == nil {
				queued = f.QueuedCommands() > before
			}
			return queued || !hasInputBox(sc)
		}, panelTyped)
		return nil
	})
	return queued, err
}

// tookCommand reports whether the screen shows that Claude Code took the
// slash command cmd though its record has not shown up, as /compact is
// written only once the compaction is done: by the rule of sendPanel, cmd
// is gone from the input box, and the status line of a working session
// is up.
func tookCommand(ctx context.Context, conn *attach.Conn, cmd string) bool {
	took := false
	_ = conn.Do(ctx, func(t *attach.Term) error {
		screen := t.Screen()
		i, _ := statusLine(strings.Split(screen, "\n"))
		took = i >= 0 && inputTook(screen, strings.TrimSpace(cmd))
		return nil
	})
	return took
}

// inInput reports whether Claude Code's input box holds exactly cmd.
func inInput(screen, cmd string) bool {
	text, ok := inputText(screen)
	return ok && text == cmd
}

func inputTook(screen, cmd string) bool {
	text, full := inputText(screen)
	if full {
		return text != cmd
	}
	return !hasInputBox(screen)
}

// inputText requires the whole input, not just the visible tail.
func inputText(screen string) (string, bool) {
	box, ok := inputBox(screen)
	if !ok || !box.closed || box.hidden != "" {
		return "", false
	}
	lines := strings.Split(box.body, "\n")
	for i, line := range lines {
		lines[i] = strings.TrimSpace(line)
	}
	return strings.TrimRight(strings.Join(lines, "\n"), "\n"), true
}

type inputRegion struct {
	body, hidden string
	bash, closed bool
	top, bottom  int
}

func (b inputRegion) empty() bool {
	return b.closed && b.hidden == "" && strings.TrimSpace(b.body) == ""
}

var scrolledInput = regexp.MustCompile(`(?i)^─+ ↑ ([0-9]+) more ─+`)

func inputBox(screen string) (inputRegion, bool) {
	lines := strings.Split(screen, "\n")
	for i := len(lines) - 2; i >= 0; i-- {
		if !strings.HasPrefix(lines[i], "─") {
			continue
		}
		if match := scrolledInput.FindStringSubmatch(lines[i]); match != nil {
			end := i + 1
			for end < len(lines) && (lines[end] == "" || strings.HasPrefix(lines[end], "  ")) {
				end++
			}
			if end == len(lines) || end > i+1 && strings.Trim(lines[end], "─") == "" {
				return inputRegion{body: strings.Join(lines[i+1:end], "\n"), hidden: match[1], closed: end < len(lines), top: i, bottom: end}, true
			}
			continue
		}
		first := lines[i+1]
		prompt, rest, _ := strings.Cut(first, "\u00a0")
		if prompt != "❯" && prompt != "!" {
			continue
		}
		end := i + 2
		for end < len(lines) && (lines[end] == "" || strings.Trim(lines[end], "─") != "") {
			end++
		}
		body := strings.Join(append([]string{strings.ReplaceAll(rest, "\u00a0", " ")}, lines[i+2:end]...), "\n")
		return inputRegion{body: body, bash: prompt == "!", closed: end < len(lines), top: i, bottom: end}, true
	}
	return inputRegion{}, false
}

var (
	errOffInput        = &opError{protocol.CodeInvalidParams, "会话停在面板或对话框上，先在终端里关掉再发"}
	errInputNotCleared = &opError{protocol.CodeNotDelivered, "电脑输入框没能清空，消息没有发出"}
	// errPopped is a prompt or dialog that came up while a message was
	// typed: Enter is not pressed, and the message stays in the input box
	// under it.
	errPopped = &opError{protocol.CodeInvalidParams, "会话弹出了待确认，消息没有发出"}
)

func (h *Handler) prepareSend(t *attach.Term, target discovery.Target) error {
	v, err := waitInput(t, errOffInput)
	if err != nil {
		return err
	}
	deadline := clearInputDeadline(v.Text())
	box, _ := inputBox(v.Text())
	clear := t
	offer, saved := h.leaveInput(target, box)
	if !saved {
		return errSaveHandbacks
	}
	if offer != nil {
		// If the original is cleared, keep its offer even if the send is canceled.
		var cancel context.CancelFunc
		clear, cancel = t.Detached(time.Until(deadline))
		defer cancel()
	}
	if !clearInput(clear, deadline, nil) {
		if offer != nil && !h.handbacks.undoLeft(target.ID, offer) {
			return errSaveHandbacks
		}
		return errInputNotCleared
	}
	return nil
}

// waitInput waits for a complete input frame without typing. missing says
// whether the operation has already started typing.
func waitInput(t *attach.Term, missing error) (attach.View, error) {
	t.WaitFor(func(screen string) bool {
		if box, ok := inputBox(screen); ok {
			return box.closed
		}
		return knownPanel(screen)
	}, 500*time.Millisecond)
	v := t.View()
	return v, inputError(v, missing)
}

func knownPanel(screen string) bool {
	if attach.PickerOpen(screen) || attach.RewindShown(screen) || attach.ConfirmOpen(screen) {
		return true
	}
	_, dialog := attach.ParseDialog(screen)
	return dialog
}

func inputError(v attach.View, missing error) error {
	box, ok := inputBox(v.Text())
	switch {
	case v.Unreliable || ok && !box.closed:
		return attach.ErrUnreliableScreen
	case attach.PickerOpen(v.Text()):
		return errPickerOpen
	case !ok:
		return missing
	}
	return nil
}

func pressInput(t *attach.Term, step attach.Step, missing error, cond func(attach.View) bool) (bool, error) {
	var screenErr error
	sent, err := t.SendIf(func(v attach.View) bool {
		screenErr = inputError(v, missing)
		return screenErr == nil && (cond == nil || cond(v))
	}, step)
	if err != nil {
		return sent, err
	}
	return sent, screenErr
}

// sendInputKeys checks again between writes: a prompt that came up while
// typing would take the next key, including the Enter that accepts it.
func sendInputKeys(t *attach.Term, steps []attach.Step, popped error) error {
	for i, step := range steps {
		if _, err := waitInput(t, popped); err != nil {
			return err
		}
		var err error
		if i == 0 && bytes.HasPrefix(step.Keys, []byte("\x1b[200~")) {
			var sent bool
			sent, err = pressInput(t, step, popped, func(v attach.View) bool { return inputEmpty(v.Text()) })
			if err == nil && !sent {
				return errInputNotCleared
			}
		} else if string(step.Keys) == "\r" {
			_, err = pressInput(t, step, popped, nil)
		} else {
			err = t.Send(steps[i : i+1])
		}
		if err != nil {
			return err
		}
	}
	return nil
}

func inputWriteError(err error) error {
	if err == nil || err == errPopped || err == errInputNotCleared || err == errPickerOpen || errors.Is(err, attach.ErrUnreliableScreen) || errors.Is(err, attach.ErrScreenTooSmall) {
		return err
	}
	return &opError{protocol.CodeInternal, "向会话输入消息失败，请重试"}
}

// checkMessage validates a chat.send body and returns why it is refused.
func checkMessage(b protocol.ChatSendRequest) string {
	switch {
	case b.SessionID == "":
		return errNoSessionID.msg
	case strings.TrimSpace(b.Text) == "" && len(b.Images) == 0:
		return "消息是空的"
	case isModelCommand(b.Text):
		return msgModelCommand
	}
	total := 0
	for _, im := range b.Images {
		if _, ok := imageExt[im.MediaType]; !ok {
			return "只支持 PNG 和 JPEG 图片"
		}
		if len(im.Data) == 0 || len(im.Data) > protocol.MaxImageBytes {
			return fmt.Sprintf("图片不能为空，也不能超过 %d MB", protocol.MaxImageBytes>>20)
		}
		total += len(im.Data)
	}
	if total > protocol.MaxImagesTotalBytes {
		return fmt.Sprintf("图片加起来不能超过 %d MB", protocol.MaxImagesTotalBytes>>20)
	}
	return ""
}

// msgModelCommand is shown on the phone when a typed message is /model.
const msgModelCommand = "不能直接发送 /model，它会改掉电脑上所有新会话的默认模型；请用切换模型入口"

// isModelCommand reports whether text runs /model. With an argument it
// saves the model as the default in ~/.claude/settings.json; bare, it
// opens the picker, where the next Enter does the same (RESULTS.md).
// Surrounding whitespace is ignored and case too, to stay on the safe
// side of how Claude Code matches command names.
func isModelCommand(text string) bool {
	fields := strings.Fields(text)
	return len(fields) > 0 && strings.EqualFold(fields[0], "/model")
}

func (h *Handler) uploadDir() (string, error) {
	if h.opts.UploadDir != "" {
		return h.opts.UploadDir, nil
	}
	home, err := os.UserHomeDir()
	if err != nil {
		return "", err
	}
	return filepath.Join(home, ".cache", "clauderc", "uploads"), nil
}

// saveImages removes stale uploads, then writes each picture to a new
// file readable only by the agent's user and returns the paths.
func (h *Handler) saveImages(images []protocol.Image) ([]string, error) {
	dir, err := h.uploadDir()
	if err != nil {
		return nil, err
	}
	removeOld(dir, time.Now().Add(-UploadMaxAge))
	if len(images) == 0 {
		return nil, nil
	}
	if err := os.MkdirAll(dir, 0o700); err != nil {
		return nil, err
	}
	var paths []string
	for _, im := range images {
		var rnd [16]byte
		if _, err := rand.Read(rnd[:]); err != nil {
			return nil, err
		}
		p := filepath.Join(dir, hex.EncodeToString(rnd[:])+imageExt[im.MediaType])
		f, err := os.OpenFile(p, os.O_CREATE|os.O_EXCL|os.O_WRONLY, 0o600)
		if err != nil {
			return nil, err
		}
		_, werr := f.Write(im.Data)
		if cerr := f.Close(); werr == nil {
			werr = cerr
		}
		if werr != nil {
			return nil, werr
		}
		paths = append(paths, p)
	}
	return paths, nil
}

// removeOld deletes uploads in dir last modified before cutoff; files it
// did not write are left alone.
func removeOld(dir string, cutoff time.Time) {
	entries, err := os.ReadDir(dir)
	if err != nil {
		return
	}
	for _, e := range entries {
		if !uploadName.MatchString(e.Name()) {
			continue
		}
		info, err := e.Info()
		if err != nil || !info.Mode().IsRegular() || !info.ModTime().Before(cutoff) {
			continue
		}
		_ = os.Remove(filepath.Join(dir, e.Name()))
	}
}

// watch looks for a sent message in what the transcript gains after it
// was created.
type watch struct {
	claudeDir, sessionID string
	f                    *transcript.Follower
}

// commandName is the first word of a slash command, slash included.
func commandName(text string) string {
	fields := strings.Fields(text)
	if len(fields) == 0 {
		return ""
	}
	return fields[0]
}

// wait reports whether text showed up within timeout, as a user item,
// queued or not, or for a slash command as a command item or as an
// enqueue record without text, which is how Claude Code queues one; and
// whether it waits in the queue. unknown is true, at once, when Claude
// Code turns the slash command down as unknown.
func (w *watch) wait(ctx context.Context, text string, timeout time.Duration, checkClear func() bool) (ok, queued, unknown bool) {
	deadline := time.Now().Add(timeout)
	nextClear := time.Now().Add(500 * time.Millisecond)
	command := strings.HasPrefix(strings.TrimSpace(text), "/")
	commands, unknowns := 0, 0
	if w.f != nil {
		commands = w.f.QueuedCommands()
		unknowns = len(w.f.UnknownCommands())
	}
	for {
		var items []transcript.Item
		if w.f == nil {
			// The transcript did not exist yet: everything in it is new.
			if w.f = openFollower(w.claudeDir, w.sessionID); w.f != nil {
				items, _ = w.f.Page(0, int(^uint(0)>>1))
			}
		} else {
			items, _ = w.f.Poll()
		}
		for _, it := range items {
			if delivered(it, text) {
				return true, it.Queued, false
			}
		}
		if command && w.f != nil {
			if w.f.QueuedCommands() > commands {
				return true, true, false
			}
			if names := w.f.UnknownCommands(); len(names) > unknowns && slices.Contains(names[unknowns:], commandName(text)) {
				return false, false, true
			}
		}
		if checkClear != nil && !time.Now().Before(nextClear) {
			if checkClear() {
				return true, false, false
			}
			nextClear = time.Now().Add(500 * time.Millisecond)
		}
		if time.Now().After(deadline) {
			if checkClear != nil && checkClear() {
				return true, false, false
			}
			return false, false, false
		}
		select {
		case <-ctx.Done():
			return false, false, false
		case <-time.After(100 * time.Millisecond):
		}
	}
}

func delivered(it transcript.Item, text string) bool {
	text = strings.TrimSpace(text)
	switch it.Kind {
	case protocol.ItemUser:
		if it.QueuedBlank() {
			return false
		}
		return strings.HasSuffix(strings.TrimSpace(it.Text), text)
	case transcript.ItemCommand:
		if it.Command == nil {
			return false
		}
		if line, ok := strings.CutPrefix(text, "!"); ok {
			return it.Command.Name == "!" && it.Command.Args == strings.TrimSpace(line)
		}
		name, _, _ := strings.Cut(text, " ")
		return strings.HasPrefix(text, "/") && it.Command.Name == name
	}
	return false
}
