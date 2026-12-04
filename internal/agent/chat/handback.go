package chat

import (
	"context"
	"crypto/rand"
	"encoding/json"
	"errors"
	"slices"
	"strconv"
	"strings"
	"sync"
	"time"

	"clauderc/internal/agent"
	"clauderc/internal/agent/attach"
	"clauderc/internal/agent/discovery"
	"clauderc/internal/agent/transcript"
	"clauderc/internal/protocol"
)

type handbackState uint8

const (
	handbackPending handbackState = iota
	handbackLeft
	handbackTaken
	handbackVoid
)

type handback struct {
	protocol.Handback
	state     handbackState
	sessionID string
	mark      rewindMark
	input     string
	images    []protocol.ChatImageResponse
}

type handbacks struct {
	mu     sync.Mutex
	prefix string
	seq    uint64
	offers map[string][]*handback
	done   map[string]handbackOutcome
	saved  map[string]handbackImages
	now    func() time.Time
}

type handbackImages struct {
	session string
	until   time.Time
	ids     []protocol.HandbackImage
	data    []protocol.ChatImageResponse
}

type handbackOutcome struct {
	session, claim string
	state          handbackState
	partial        bool
}

func newHandbacks() handbacks {
	return handbacks{prefix: rand.Text() + "-", offers: make(map[string][]*handback), done: make(map[string]handbackOutcome),
		saved: make(map[string]handbackImages), now: time.Now}
}

func (b *handbacks) add(target discovery.Target, mark rewindMark, input, text string, images []protocol.Image) *protocol.Handback {
	p := &handback{sessionID: target.SessionID, mark: mark, input: input, Handback: protocol.Handback{Text: text}}
	total := 0
	for _, im := range images {
		total += len(im.Original)
		if len(im.Original) == 0 || total > protocol.MaxImagesTotalBytes {
			return nil
		}
		p.Images = append(p.Images, protocol.HandbackImage{ID: im.ID, MediaType: im.OriginalMediaType})
		p.images = append(p.images, protocol.ChatImageResponse{MediaType: im.OriginalMediaType, Data: im.Original})
	}
	b.mu.Lock()
	defer b.mu.Unlock()
	b.expire()
	b.seq++
	p.ID = b.prefix + strconv.FormatUint(b.seq, 10)
	for _, old := range b.offers[target.ID] {
		if old.state == handbackPending {
			b.finish(target.ID, old, handbackVoid, "", false)
			break
		}
	}
	b.offers[target.ID] = append(b.offers[target.ID], p)
	return &p.Handback
}

// finish records an outcome and drops the offer. b.mu must be held.
func (b *handbacks) finish(session string, p *handback, state handbackState, claim string, partial bool) {
	left := slices.DeleteFunc(b.offers[session], func(x *handback) bool { return x == p })
	if len(left) == 0 {
		delete(b.offers, session)
	} else {
		b.offers[session] = left
	}
	b.done[p.ID] = handbackOutcome{session, claim, state, partial}
	b.expire()
	if state == handbackTaken && len(p.images) > 0 {
		b.saved[p.ID] = handbackImages{session, b.now().Add(10 * time.Minute), p.Images, p.images}
	}
}

// expire drops picture bytes without discarding the claim result. b.mu must be held.
func (b *handbacks) expire() {
	now := b.now()
	for id, im := range b.saved {
		if !now.Before(im.until) {
			delete(b.saved, id)
		}
	}
}

func (b *handbacks) list(session string) []protocol.Handback {
	b.mu.Lock()
	defer b.mu.Unlock()
	b.expire()
	var out []protocol.Handback
	for _, p := range b.offers[session] {
		out = append(out, p.Handback)
	}
	return out
}

func (b *handbacks) image(session, id string) (protocol.ChatImageResponse, bool) {
	b.mu.Lock()
	defer b.mu.Unlock()
	b.expire()
	for _, p := range b.offers[session] {
		for i, im := range p.Images {
			if im.ID == id {
				return p.images[i], true
			}
		}
	}
	for _, p := range b.saved {
		if p.session == session {
			for i, im := range p.ids {
				if im.ID == id {
					return p.data[i], true
				}
			}
		}
	}
	return protocol.ChatImageResponse{}, false
}

// status returns a snapshot of the offer if it still needs a decision.
func (b *handbacks) status(r protocol.ChatHandbackRequest) (protocol.ChatHandbackResponse, handback) {
	b.mu.Lock()
	defer b.mu.Unlock()
	return b.statusLocked(r)
}

func (b *handbacks) statusLocked(r protocol.ChatHandbackRequest) (res protocol.ChatHandbackResponse, p handback) {
	switch {
	case !strings.HasPrefix(r.ID, b.prefix):
		res.Result = protocol.HandbackUnknown
	default:
		res.Result = protocol.HandbackVoid
		if out := b.done[r.ID]; out.state == handbackTaken && out.session == r.SessionID && out.claim == r.Claim {
			res.Result = protocol.HandbackTaken
			if out.partial {
				res.Notice = "没能清空电脑上的输入框"
			}
		}
		for _, p := range b.offers[r.SessionID] {
			if p.ID == r.ID {
				res.Result = protocol.HandbackPending
				return res, *p
			}
		}
	}
	return res, p
}

func (b *handbacks) decide(r protocol.ChatHandbackRequest, state handbackState, partial bool) (protocol.ChatHandbackResponse, bool) {
	b.mu.Lock()
	defer b.mu.Unlock()
	for _, p := range b.offers[r.SessionID] {
		if p.ID == r.ID {
			claim := ""
			if state == handbackTaken {
				claim = r.Claim
			}
			b.finish(r.SessionID, p, state, claim, partial)
			res, _ := b.statusLocked(r)
			return res, true
		}
	}
	res, _ := b.statusLocked(r)
	return res, false
}

var errHandbackNotCleared = &opError{protocol.CodeNotDelivered, "电脑输入框没能清空，原话还在那里"}

func (h *Handler) claimHandback(ctx context.Context, req protocol.Envelope) protocol.Envelope {
	var body protocol.ChatHandbackRequest
	if err := json.Unmarshal(req.Body, &body); err != nil || body.SessionID == "" || body.ID == "" || body.Claim == "" {
		return failWith(req, errBadRequest)
	}
	res, p := h.handbacks.status(body)
	if p.ID == "" {
		return agent.Reply(req, res)
	}
	if p.state == handbackLeft && body.Query {
		res, _ = h.handbacks.decide(body, handbackTaken, false)
		return agent.Reply(req, res)
	}
	target, err := h.lookup(ctx, body.SessionID)
	if err != nil {
		return failWith(req, err)
	}
	if !target.Running {
		h.handbacks.leaveInput(target, "", true, true)
		res, p = h.handbacks.status(body)
		if p.state == handbackLeft {
			res = h.takeLeft(target, body, p)
		}
		return agent.Reply(req, res)
	}
	if body.Query {
		if p.state == handbackLeft {
			res = h.takeLeft(target, body, p)
		}
		return agent.Reply(req, res)
	}
	err = h.withTerm(ctx, target, func(t *attach.Term) error {
		res, p = h.handbacks.status(body)
		if p.ID == "" {
			return nil
		}
		now, err := h.lookup(ctx, target.ID)
		if err != nil {
			return err
		}
		if !now.Running {
			h.handbacks.leaveInput(now, "", true, true)
			res, p = h.handbacks.status(body)
		}
		if p.state == handbackLeft {
			res = h.takeLeft(now, body, p)
			return nil
		}
		if p.ID == "" {
			return nil
		}
		_, err = waitInput(t, errOffInput)
		if errors.Is(err, attach.ErrUnreliableScreen) {
			return err
		}
		f := openFollower(h.opts.Source.ClaudeDir, p.sessionID)
		if ctx.Err() != nil {
			return ctx.Err()
		}
		v := t.View()
		if v.Unreliable {
			return attach.ErrUnreliableScreen
		}
		box, _ := inputBox(v.Text())
		if err != nil || inputError(v, errOffInput) != nil || !box.closed || box.bash || box.hidden != "" || box.body != p.input || screenWorking(v.Text()) ||
			now.SessionID != p.sessionID || f == nil || f.Pending(now.Blocked()) != nil || f.Last() != p.mark.last {
			res, _ = h.handbacks.decide(body, handbackVoid, false)
			return nil
		}
		// Once Ctrl+C can go out, finish the claim even if its reply is lost.
		t, cancel := t.Detached(idleClearTimeout)
		defer cancel()
		lastCtrlC := t.LastCtrlC()
		empty, changed := clearInputSteps(t, time.Now().Add(idleClearTimeout), &box)
		if lastCtrlC.Equal(t.LastCtrlC()) {
			v := t.View()
			if v.Unreliable {
				return attach.ErrUnreliableScreen
			}
			if after, _ := inputBox(v.Text()); box != after || screenWorking(v.Text()) {
				res, _ = h.handbacks.decide(body, handbackVoid, false)
				return nil
			}
		}
		if !empty && !changed {
			if t.View().Unreliable {
				return attach.ErrUnreliableScreen
			}
			return errHandbackNotCleared
		}
		h.rewound(now, p.mark, handbackPending)
		res, _ = h.handbacks.decide(body, handbackTaken, !empty)
		return nil
	})
	if err != nil {
		return failWith(req, err)
	}
	return agent.Reply(req, res)
}

func (h *Handler) takeLeft(target discovery.Target, body protocol.ChatHandbackRequest, p handback) protocol.ChatHandbackResponse {
	res, won := h.handbacks.decide(body, handbackTaken, false)
	if won && !body.Query && target.SessionID == p.sessionID {
		h.rewound(target, p.mark, handbackLeft)
	}
	return res
}

func lastHandbackMessage(f *transcript.Follower, uuid string) bool {
	items, _ := f.Page(0, 1)
	return len(items) == 1 && items[0].UUID == uuid && items[0].Kind == protocol.ItemUser
}

// leaveInput reports whether a send's input holds a pending offer.
func (b *handbacks) leaveInput(target discovery.Target, input string, cleared, stopped bool) bool {
	b.mu.Lock()
	defer b.mu.Unlock()
	for _, p := range b.offers[target.ID] {
		if p.state == handbackPending && p.sessionID == target.SessionID {
			if !stopped && input != p.input {
				b.finish(target.ID, p, handbackVoid, "", false)
				return false
			}
			if cleared {
				p.state = handbackLeft
				if len(b.offers[target.ID]) > 3 {
					b.finish(target.ID, b.offers[target.ID][0], handbackVoid, "", false)
				}
			}
			return true
		}
	}
	return false
}
