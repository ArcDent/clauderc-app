package chat

import (
	"context"
	"encoding/json"
	"errors"
	"maps"
	"os"
	"strings"
	"sync"
	"time"

	"clauderc/internal/agent"
	"clauderc/internal/agent/attach"
	"clauderc/internal/agent/discovery"
	"clauderc/internal/agent/transcript"
	"clauderc/internal/keyfile"
	"clauderc/internal/protocol"
)

const DefaultKeepAliveInterval = 15 * time.Second
const btwCommand = "/btw 只回复一个字：好"

type keepEntry struct {
	generation uint64 // distinguishes off followed by on during an attempt
	protocol.KeepAlive
	SessionID string    `json:"sessionId"`
	SentAt    time.Time `json:"sentAt,omitzero"`
	// LastBasis is the request time for a usage skip, or the expiry for a failed attempt.
	LastBasis time.Time `json:"lastBasis,omitzero"`
}

type keepAlives struct {
	mu      sync.Mutex
	path    string
	serial  uint64
	entries map[string]keepEntry
}

func loadKeepAlives(path string) *keepAlives {
	k := &keepAlives{path: path, entries: map[string]keepEntry{}}
	if path != "" {
		var entries map[string]keepEntry
		if b, err := os.ReadFile(path); err == nil && json.Unmarshal(b, &entries) == nil && entries != nil {
			k.entries = entries
		}
	}
	return k
}

func (k *keepAlives) get(id string) keepEntry {
	k.mu.Lock()
	defer k.mu.Unlock()
	return k.entries[id]
}

// SessionCache is the cache of session id as the phone is told it: c's
// request time or the last keep-alive sent, whichever is later, plus
// the TTL, with the session's keep-alive. Nil when c is nil.
func (h *Handler) SessionCache(id, sessionID string, c *transcript.Cache) *protocol.SessionCache {
	if c == nil {
		return nil
	}
	e := h.keeps.get(id)
	if e.SessionID != sessionID || e.Mode == "" {
		return c.Status(time.Time{}, nil)
	}
	return c.Status(e.SentAt, &e.KeepAlive)
}

func sameCache(a, b *protocol.SessionCache) bool {
	if a == nil || b == nil {
		return a == b
	}
	if a.TTL != b.TTL || !a.ExpiresAt.Equal(b.ExpiresAt) {
		return false
	}
	x, y := a.KeepAlive, b.KeepAlive
	if x == nil || y == nil {
		return x == y
	}
	if x.Mode != y.Mode || x.Ended != y.Ended || x.LeadMinutes != y.LeadMinutes || (x.Until == nil) != (y.Until == nil) || x.Until != nil && !x.Until.Equal(*y.Until) {
		return false
	}
	if x.Last == nil || y.Last == nil {
		return x.Last == y.Last
	}
	return x.Last.Skipped == y.Last.Skipped && x.Last.At.Equal(y.Last.At)
}

func (h *Handler) readCache(sid string) *transcript.Cache {
	path, err := transcript.Find(h.opts.Source.ClaudeDir, sid)
	if err != nil {
		return nil
	}
	tail, _ := transcript.TailOf(path)
	return tail.Cache
}

// Once an attempt has happened, remember it even on a disk error. A phone
// edit, in contrast, only takes effect if it can be saved.
func (h *Handler) editKeep(ctx context.Context, id string, attempt bool, edit func(keepEntry) (keepEntry, bool)) error {
	k := h.keeps
	k.mu.Lock()
	if err := ctx.Err(); err != nil {
		k.mu.Unlock()
		return err
	}
	cur := k.entries[id]
	e, ok := edit(cur)
	if !ok {
		// A repeated skip may advance its private request/expiry marker
		// without a new attempt to publish or save.
		if e != cur {
			k.entries[id] = e
		}
		k.mu.Unlock()
		return nil
	}
	if cur.SessionID != e.SessionID || (cur.Mode == protocol.KeepAliveOff) != (e.Mode == protocol.KeepAliveOff) {
		k.serial++
		e.generation = k.serial
	}
	next := maps.Clone(k.entries)
	if e.Mode == "" {
		delete(next, id)
	} else {
		next[id] = e
	}
	var err error
	if k.path != "" {
		var b []byte
		b, err = json.Marshal(next)
		if err == nil {
			err = keyfile.Write(k.path, b)
		}
	}
	if err == nil || attempt {
		k.entries = next
	}
	k.mu.Unlock()
	if err != nil {
		h.opts.Logger.Warn("keep-alive failed", "session", id, "step", "save")
		if !attempt {
			return err
		}
	}
	h.mu.Lock()
	s := h.chats[id]
	h.mu.Unlock()
	if s != nil {
		s.pushChanges()
	}
	if h.opts.CacheChanged != nil {
		h.opts.CacheChanged()
	}
	return err
}

func (h *Handler) keepAlive(ctx context.Context, req protocol.Envelope) protocol.Envelope {
	var b protocol.ChatKeepAliveRequest
	if json.Unmarshal(req.Body, &b) != nil || b.SessionID == "" {
		return failWith(req, errBadRequest)
	}
	unlock, err := h.lockSession(ctx, h.autoResuming, b.SessionID)
	if err != nil {
		return failWith(req, err)
	}
	defer unlock()
	var sid string
	var c *transcript.Cache
	// Turning off an existing entry does not depend on discovery or on
	// being able to read its transcript.
	existingOff := b.Mode == protocol.KeepAliveOff && h.keeps.get(b.SessionID).Mode != ""
	if !existingOff {
		target, err := h.lookup(ctx, b.SessionID)
		if err != nil {
			return failWith(req, err)
		}
		sid = target.SessionID
		c = h.readCache(sid)
		if b.Mode != protocol.KeepAliveOff {
			switch {
			case !target.Running:
				return agent.Fail(req, protocol.CodeInvalidParams, "会话已停止，不能自动续期")
			case c == nil:
				return agent.Fail(req, protocol.CodeInvalidParams, "这个会话还没有提示缓存，不能自动续期")
			case c.TTL == protocol.CacheTTL5m && !h.opts.KeepAliveShortCache:
				return agent.Fail(req, protocol.CodeInvalidParams, "5 分钟缓存的会话不能自动续期")
			}
			switch b.Mode {
			case protocol.KeepAlive1h, protocol.KeepAlive3h, protocol.KeepAlive8h, protocol.KeepAliveAlways:
			default:
				return failWith(req, errBadRequest)
			}
			if b.LeadMinutes < 1 || b.LeadMinutes > 50 {
				return agent.Fail(req, protocol.CodeInvalidParams, "提前量要在 1 到 50 分钟之间")
			}
		}
	}
	err = h.editKeep(ctx, b.SessionID, false, func(e keepEntry) (keepEntry, bool) {
		if b.Mode == protocol.KeepAliveOff {
			if e.Mode == "" {
				return e, false
			}
			e.Until = nil
		} else {
			if e.SessionID != sid {
				e = keepEntry{SessionID: sid}
			}
			e.LeadMinutes = b.LeadMinutes
			if b.Mode != e.Mode {
				e.Until = nil
				if b.Mode != protocol.KeepAliveAlways {
					d, _ := time.ParseDuration(string(b.Mode))
					until := h.opts.Now().UTC().Add(d)
					e.Until = &until
				}
			}
		}
		e.Mode, e.Ended = b.Mode, ""
		return e, true
	})
	if err != nil {
		return agent.Fail(req, protocol.CodeInternal, "保存设定失败，请在目标机上查看日志")
	}
	if existingOff {
		if target, err := h.lookup(ctx, b.SessionID); err == nil {
			sid = target.SessionID
			c = h.readCache(sid)
		}
	}
	return agent.Reply(req, protocol.ChatKeepAliveResponse{Cache: h.SessionCache(b.SessionID, sid, c)})
}

// Each enabled session checks independently. An unanswered /btw must not
// make other sessions miss their own renewal window.
func (h *Handler) keepAliveLoop(ctx context.Context) {
	defer close(h.keepDone)
	tick := time.NewTicker(h.opts.KeepAliveInterval)
	defer tick.Stop()
	watches := map[string]*keepWatch{}
	for {
		select {
		case <-ctx.Done():
			return
		case <-tick.C:
		}
		h.keepRound(ctx, watches)
	}
}

func (h *Handler) keepRound(ctx context.Context, watches map[string]*keepWatch) {
	h.keeps.mu.Lock()
	entries := maps.Clone(h.keeps.entries)
	h.keeps.mu.Unlock()
	for id, w := range watches {
		if _, ok := entries[id]; !ok && w.mu.TryLock() {
			delete(watches, id)
			w.mu.Unlock()
		}
	}
	enabled := false
	for _, e := range entries {
		if e.Mode != protocol.KeepAliveOff {
			enabled = true
			break
		}
	}
	if !enabled {
		return
	}
	listCtx, cancel := context.WithTimeout(ctx, stateTimeout)
	targets, err := h.opts.Source.Targets(listCtx)
	cancel()
	var live map[string]discovery.Target
	if err == nil {
		live = make(map[string]discovery.Target, len(targets))
		for _, t := range targets {
			live[t.ID] = t
		}
	}
	for id, e := range entries {
		w := watches[id]
		if w == nil {
			w = &keepWatch{}
			watches[id] = w
		}
		if !w.mu.TryLock() {
			continue
		}
		h.bg.Go(func() { defer w.mu.Unlock(); h.checkKeep(ctx, id, e, live, w) })
	}
}

// Cache the transcript reading, not the expiry: a /btw updates the latter
// without changing a byte in the transcript.
type keepWatch struct {
	mu               sync.Mutex
	path             string
	size             int64
	mod              time.Time
	cache            *transcript.Cache
	limited, pending bool
}

func (w *keepWatch) read(dir, sid string) bool {
	path, err := transcript.Find(dir, sid)
	if err != nil {
		return false
	}
	fi, err := os.Stat(path)
	if err != nil {
		return false
	}
	if path == w.path && fi.Size() == w.size && fi.ModTime().Equal(w.mod) {
		return true
	}
	t, err := transcript.ReadFile(path)
	if err != nil {
		return false
	}
	tail, err := transcript.TailOf(path)
	if err != nil {
		return false
	}
	w.path, w.size, w.mod = path, fi.Size(), fi.ModTime()
	w.cache, w.limited, w.pending = tail.Cache, t.Info().Limit != nil, t.Pending(true) != nil
	return true
}

func (e keepEntry) sameRun(cur keepEntry) bool {
	return cur.SessionID == e.SessionID && cur.generation == e.generation && cur.Mode != "" && (cur.Mode == protocol.KeepAliveOff) == (e.Mode == protocol.KeepAliveOff)
}

func (h *Handler) checkKeep(ctx context.Context, id string, e keepEntry, live map[string]discovery.Target, w *keepWatch) {
	// The previous check may have finished while this round read the list.
	cur := h.keeps.get(id)
	if !e.sameRun(cur) {
		return
	}
	e = cur
	update := func(edit func(keepEntry) (keepEntry, bool)) {
		_ = h.editKeep(ctx, id, true, func(cur keepEntry) (keepEntry, bool) {
			if !e.sameRun(cur) {
				return cur, false
			}
			return edit(cur)
		})
	}
	target, ok := live[id]
	if live != nil && (!ok || target.SessionID != e.SessionID) {
		update(func(keepEntry) (keepEntry, bool) { return keepEntry{}, true })
		return
	}
	if e.Mode == protocol.KeepAliveOff {
		return
	}
	end := func(reason protocol.KeepAliveEnd) {
		update(func(cur keepEntry) (keepEntry, bool) {
			if reason == protocol.KeepAliveEndTimeUp && (cur.Until == nil || h.opts.Now().Before(*cur.Until)) {
				return cur, false
			}
			cur.Mode, cur.Until, cur.Ended = protocol.KeepAliveOff, nil, reason
			return cur, true
		})
	}
	switch {
	case e.Until != nil && !h.opts.Now().Before(*e.Until):
		end(protocol.KeepAliveEndTimeUp)
		return
	case live == nil:
		return
	case !target.Running:
		end(protocol.KeepAliveEndStopped)
		return
	case !w.read(h.opts.Source.ClaudeDir, e.SessionID):
		return
	case w.limited:
		end(protocol.KeepAliveEndLimit)
		return
	}
	c := h.SessionCache(id, e.SessionID, w.cache)
	now := h.opts.Now()
	if c == nil || c.TTL == protocol.CacheTTL5m && !h.opts.KeepAliveShortCache {
		return
	}
	if !now.Before(c.ExpiresAt) || now.Before(c.ExpiresAt.Add(-time.Duration(e.LeadMinutes)*time.Minute)) {
		return
	}
	if target.SessionState(target.Blocked() && w.pending) == protocol.StateWorking {
		return
	}
	if e.Last != nil {
		switch e.Last.Skipped {
		case protocol.KeepAliveSkipFailed:
			if e.LastBasis.Equal(c.ExpiresAt) {
				return
			}
		case protocol.KeepAliveSkipUsage:
			if !w.cache.RequestAt.After(e.LastBasis) {
				return
			}
		}
	}
	var result protocol.KeepAliveAttempt
	step := ""
	if h.opts.Usage != nil {
		usage := h.opts.Usage(ctx)
		if u := usage.FiveHour; usage.Stale == "" && u != nil && u.ResetsAt != nil && u.ResetsAt.After(h.opts.Now()) && u.Utilization > 90 {
			result.At, result.Skipped = h.opts.Now().UTC(), protocol.KeepAliveSkipUsage
		}
	}
	if result.Skipped == "" {
		release, err := h.lockSession(ctx, h.sending, id)
		if err != nil {
			return
		}
		defer release()
		// A phone send or usage lookup may have taken time. Attaching
		// to a stopped session would wake it, so check again first.
		target, err = h.lookup(ctx, id)
		if err != nil || !target.Running || target.SessionID != e.SessionID || target.SessionState(target.Blocked() && w.pending) == protocol.StateWorking {
			return
		}
		due := func() bool {
			now := h.opts.Now()
			cur := h.keeps.get(id)
			return e.sameRun(cur) && now.Before(c.ExpiresAt) && !now.Before(c.ExpiresAt.Add(-time.Duration(cur.LeadMinutes)*time.Minute)) && (cur.Until == nil || now.Before(*cur.Until))
		}
		if !due() {
			return
		}
		err = h.withTerm(ctx, target, func(t *attach.Term) error {
			if !w.read(h.opts.Source.ClaudeDir, e.SessionID) || w.limited {
				return nil
			}
			latest := h.SessionCache(id, e.SessionID, w.cache)
			if latest == nil || !latest.ExpiresAt.Equal(c.ExpiresAt) || !due() {
				return nil
			}
			if target.Blocked() && w.pending {
				result.At, result.Skipped = h.opts.Now().UTC(), protocol.KeepAliveSkipBlocked
				return nil
			}
			var sendErr error
			result, step, sendErr = h.sendBtw(ctx, t, due)
			return sendErr
		})
		if err != nil {
			if ctx.Err() != nil || step == "paste" && errors.Is(err, attach.ErrUnreliableScreen) {
				return
			}
			if step == "" {
				step = "attach"
			}
			result.At, result.Skipped = h.opts.Now().UTC(), protocol.KeepAliveSkipFailed
		}
		if result.At.IsZero() {
			return
		}
	}
	recorded := false
	update(func(cur keepEntry) (keepEntry, bool) {
		switch result.Skipped {
		case "":
			cur.SentAt = result.At
		case protocol.KeepAliveSkipUsage:
			cur.LastBasis = w.cache.RequestAt
		case protocol.KeepAliveSkipFailed:
			cur.LastBasis = c.ExpiresAt
		}
		if result.Skipped != "" && cur.Last != nil && cur.Last.Skipped == result.Skipped && result.At.Sub(cur.Last.At) < time.Minute {
			return cur, false
		}
		cur.Last = &result
		recorded = true
		return cur, true
	})
	if !recorded {
		return
	}
	switch result.Skipped {
	case "":
		h.opts.Logger.Info("keep-alive sent", "session", id)
	case protocol.KeepAliveSkipFailed:
		h.opts.Logger.Warn("keep-alive failed", "session", id, "step", step)
	default:
		h.opts.Logger.Info("keep-alive skipped", "session", id, "reason", result.Skipped)
	}
}

// The answer can cover the input without repainting the status line below it.
// Claude Code 2.1.341 writes the hint as "esc to close".
func btwAnswer(screen string) bool {
	for line := range strings.SplitSeq(screen, "\n") {
		line = strings.ToLower(line)
		if strings.Contains(line, "esc to close") && strings.Contains(line, "f to fork") {
			return true
		}
	}
	return false
}

func btwPanel(screen string) bool { return btwAnswer(screen) || knownPanel(screen) }

// btwTerminal is the two guarded operations used to submit and dismiss /btw.
type btwTerminal interface {
	SendIf(func(attach.View) bool, attach.Step) (bool, error)
	WaitFor(func(string) bool, time.Duration) bool
}

func btwTyped(v attach.View) bool {
	s := v.Text()
	box, ok := inputBox(s)
	return ok && box.closed && !box.bash && box.hidden == "" && box.body == btwCommand && !btwPanel(s) && !screenWorking(s)
}

func (h *Handler) sendBtw(ctx context.Context, t *attach.Term, due func() bool) (protocol.KeepAliveAttempt, string, error) {
	_, _ = waitInput(t, errOffInput)
	r, step, possible, err := h.submitBtw(t, due)
	if !possible {
		if step == "enter" {
			clearBtw(t.Detached)
			// The lead time may also have moved back while clearing.
			if err != nil && !due() {
				return protocol.KeepAliveAttempt{}, step, nil
			}
		}
		return r, step, err
	}
	// Enter may already have reached Claude even when the PTY write was canceled.
	// From here on only a confirmed answer can receive a key.
	finish, cancel := t.Detached(65 * time.Second)
	defer cancel()
	stop := context.AfterFunc(ctx, func() { time.AfterFunc(3*time.Second, cancel) })
	defer stop()
	if !finish.WaitFor(btwAnswer, time.Minute) {
		if err != nil {
			return r, step, err
		}
		return r, "answer", errors.New("answer not shown")
	}
	deadline := time.Now().Add(5 * time.Second)
	closing, stopClose := finish.WithDeadline(deadline)
	defer stopClose()
	if closeErr := closeBtw(closing, deadline); closeErr != nil {
		return r, "close", closeErr
	}
	return r, "", nil
}

// possible is false only if Enter was definitely not written.
func (h *Handler) submitBtw(t btwTerminal, due func() bool) (r protocol.KeepAliveAttempt, step string, possible bool, err error) {
	r = protocol.KeepAliveAttempt{At: h.opts.Now().UTC(), Skipped: protocol.KeepAliveSkipBlocked}
	keys := attach.SendKeys(btwCommand, nil, 0)
	pasteAllowed := false
	sent, err := t.SendIf(func(v attach.View) bool {
		sc := v.Text()
		if btwPanel(sc) {
			return false
		}
		if !due() || screenWorking(sc) {
			r = protocol.KeepAliveAttempt{}
			return false
		}
		box, ok := inputBox(sc)
		if !ok || !box.closed {
			return false
		}
		if box.bash || !box.empty() || v.Cursor && (v.Row != box.top+1 || v.Col > 2) {
			r.Skipped = protocol.KeepAliveSkipInput
			return false
		}
		pasteAllowed = true
		return true
	}, keys[0])
	// A failed write after the guard may still leave the paste in the input.
	if pasteAllowed && err != nil {
		return r, "enter", false, err
	}
	if !sent {
		return r, "paste", false, err
	}
	// Enter was not written; a lead time moved back meanwhile withdraws the round.
	notSent := func(err error) (protocol.KeepAliveAttempt, string, bool, error) {
		if !due() {
			return protocol.KeepAliveAttempt{}, "enter", false, nil
		}
		return r, "enter", false, err
	}
	if !t.WaitFor(func(s string) bool { return inInput(s, btwCommand) }, panelTyped) {
		return notSent(errors.New("command not shown"))
	}
	r = protocol.KeepAliveAttempt{}
	withdrawn := false
	sent, err = t.SendIf(func(v attach.View) bool {
		withdrawn = !due()
		if withdrawn || !btwTyped(v) {
			return false
		}
		r.At = h.opts.Now().UTC()
		return true
	}, keys[1])
	if withdrawn {
		return r, "enter", false, nil
	}
	if err != nil {
		if sent || !r.At.IsZero() && !(errors.Is(err, attach.ErrUnreliableScreen) || errors.Is(err, attach.ErrScreenTooSmall)) {
			return r, "enter", true, err
		}
		return notSent(err)
	}
	if !sent {
		return notSent(errors.New("command not submitted"))
	}
	return r, "", true, nil
}

// A late echo must leave the clear key its own quiet period after a canceled paste.
func clearBtw[T btwTerminal](detach func(time.Duration) (T, context.CancelFunc)) {
	echo, stopEcho := detach(panelLeave)
	shown := echo.WaitFor(func(s string) bool { return inInput(s, btwCommand) }, panelLeave)
	stopEcho()
	if !shown {
		return
	}
	key, stopKey := detach(panelLeave)
	defer stopKey()
	_, _ = sendBtwKey(key, btwTyped, attach.ClearLineKeys()[0], time.Now().Add(panelLeave))
}

func sendBtwKey(t btwTerminal, guard func(attach.View) bool, key attach.Step, deadline time.Time) (bool, error) {
	for time.Now().Before(deadline) {
		sent, err := t.SendIf(guard, key)
		if !sent && errors.Is(err, attach.ErrUnreliableScreen) && t.WaitFor(func(string) bool { return true }, time.Until(deadline)) {
			continue
		}
		return sent, err
	}
	return false, context.DeadlineExceeded
}

func closeBtw(t btwTerminal, deadline time.Time) error {
	_, err := sendBtwKey(t, func(v attach.View) bool { return btwAnswer(v.Text()) }, attach.CancelKeys()[0], deadline)
	if err != nil && !errors.Is(err, attach.ErrScreenTooSmall) {
		return err
	}
	// With no Esc sent, someone closed the answer first; an empty input still confirms it.
	if t.WaitFor(func(s string) bool { return !btwPanel(s) && inputEmpty(s) }, time.Until(deadline)) {
		return nil
	}
	if err != nil {
		return err
	}
	return errors.New("answer did not close onto empty input")
}
