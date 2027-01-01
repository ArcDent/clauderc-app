package chat

import (
	"context"
	"time"

	"clauderc/internal/agent"
	"clauderc/internal/agent/attach"
	"clauderc/internal/agent/transcript"
	"clauderc/internal/protocol"
)

const sendNowWait = 8 * time.Second

func (h *Handler) sendNow(ctx context.Context, req protocol.Envelope) protocol.Envelope {
	var body protocol.ChatSendNowRequest
	target, err := h.decodeSession(ctx, req, &body, &body.SessionID)
	if err != nil {
		return failWith(req, err)
	}
	if !target.Running {
		return failWith(req, errStopped)
	}
	var res protocol.ChatSendNowResponse
	if target.Blocked() || target.SessionState(false) != protocol.StateWorking {
		res.Sent = !target.Blocked()
		return agent.Reply(req, res)
	}
	unlock, err := h.lockSession(ctx, h.sending, target.ID)
	if err != nil {
		return failWith(req, err)
	}
	defer unlock()

	f := openFollower(h.opts.Source.ClaudeDir, target.SessionID)
	err = h.withTerm(ctx, target, func(t *attach.Term) error {
		now, err := h.lookup(ctx, target.ID)
		if err != nil {
			return err
		}
		if !now.Running {
			return errStopped
		}
		if now.Blocked() {
			return nil
		}
		if now.SessionID != target.SessionID || now.SessionState(false) != protocol.StateWorking {
			res.Sent = true
			return nil
		}
		v, err := waitInput(t, errPoppedOp)
		if err != nil {
			return err
		}
		if f == nil {
			f = openFollower(h.opts.Source.ClaudeDir, now.SessionID)
		} else if _, err := f.Poll(); err != nil {
			return err
		}
		var queued []transcript.Item
		if f != nil {
			queued = f.Queued()
		}
		through := sendNowThrough(queued, body.Through)
		if through == 0 {
			res.Sent = len(queued) != 0 || !screenQueued(v.Text())
			return nil
		}
		if err := ctx.Err(); err != nil {
			return err
		}
		// Keep the chord and the delivery check together even if the phone disconnects.
		keys := attach.SendNowKeys()
		t, cancel := t.Detached(keys[0].Wait + sendNowWait)
		defer cancel()
		for _, key := range keys {
			sent, err := pressInput(t, key, errPoppedOp, func(v attach.View) bool {
				return screenQueued(v.Text()) && !knownPanel(v.Text())
			})
			if err != nil || !sent {
				return err
			}
		}
		res.Sent = t.WaitFor(func(string) bool {
			if _, err := f.Poll(); err != nil {
				return false
			}
			for _, it := range f.Queued() {
				if it.Kind == protocol.ItemUser && it.Seq <= through {
					return false
				}
			}
			return true
		}, sendNowWait)
		return nil
	})
	if err != nil && err != errPoppedOp && err != errPickerOpen {
		return failWith(req, err)
	}
	return agent.Reply(req, res)
}

// sendNowThrough returns the seq of the last message one press sends, or 0
// when none up to limit waits any longer. The press sends the messages
// before the first slash command. Blanks in front of them are commands the
// phone may not show: those run first, and the messages follow on their own.
// Seqs increase, so the last one stands for the whole batch even when new
// messages arrive while we wait.
func sendNowThrough(queued []transcript.Item, limit int64) int64 {
	var last transcript.Item
	for _, it := range queued {
		if it.Kind != protocol.ItemUser {
			continue // A "!" command already ran.
		}
		if it.Seq > limit || it.QueuedBlank() && last.Seq != 0 && !last.QueuedBlank() {
			break
		}
		last = it
	}
	return last.Seq
}
