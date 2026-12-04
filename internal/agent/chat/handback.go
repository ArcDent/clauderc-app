package chat

import (
	"context"
	"crypto/rand"
	"encoding/json"
	"errors"
	"log/slog"
	"maps"
	"os"
	"path/filepath"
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

type handbackState string

const (
	handbackPending handbackState = "pending"
	handbackLeft    handbackState = "left"
	handbackTaken   handbackState = "taken"
	handbackVoid    handbackState = "void"
)

type handback struct {
	protocol.Handback
	State         handbackState `json:"state"`
	SessionID     string        `json:"sessionId"`
	Mark          rewindMark    `json:"mark"`
	Input         string        `json:"input"`
	ClearClaim    string        `json:"clearClaim,omitempty"`
	Created       time.Time     `json:"created"`
	restored      bool
	restoredClaim bool // Only a claim already in the ledger at startup excludes other devices immediately.
	images        []protocol.ChatImageResponse
}

type handbacks struct {
	Prefix       string                     `json:"prefix"`
	Seq          uint64                     `json:"seq"`
	Offers       map[string][]*handback     `json:"offers"`
	Done         map[string]handbackOutcome `json:"done"`
	mu           sync.Mutex
	path         string
	writeBlocked bool // The unreadable ledger could not be moved aside.
	log          *slog.Logger
	saved        map[string]handbackImages
	now          func() time.Time
}

type handbackImages struct {
	session string
	until   time.Time
	ids     []protocol.HandbackImage
	data    []protocol.ChatImageResponse
}

type handbackOutcome struct {
	Session string        `json:"session"`
	Claim   string        `json:"claim"`
	State   handbackState `json:"state"`
	Partial bool          `json:"partial"`
	At      time.Time     `json:"at"`
	Removed string        `json:"removed,omitempty"` // User UUID hidden in chat, without rewinding the transcript.
}

var errSaveHandbacks = errors.New("save handbacks failed")

// loadHandbacks keeps the machine prefix even after all offers are gone.
func loadHandbacks(path string, log *slog.Logger) *handbacks {
	b := &handbacks{path: path, log: log, saved: make(map[string]handbackImages), now: time.Now}
	if path != "" {
		data, err := os.ReadFile(path)
		if err == nil {
			err = json.Unmarshal(data, b)
			if err == nil && b.Prefix != "" && b.Offers != nil && b.Done != nil {
				valid := true
				for _, offers := range b.Offers {
					for _, p := range offers {
						if p == nil {
							valid = false
						} else {
							p.restored = true
							p.restoredClaim = p.ClearClaim != ""
						}
					}
				}
				if valid {
					n := len(b.Done)
					b.expire()
					if n != len(b.Done) {
						b.saveLocked()
					}
					return b
				}
			}
			if err == nil {
				err = errors.New("invalid handback file")
			}
		}
		if !errors.Is(err, os.ErrNotExist) {
			backupErr := os.Rename(path, path+".bad")
			b.writeBlocked = backupErr != nil
			log.Error("load handbacks failed", "error", err, "backupError", backupErr)
		}
	}
	b.Prefix, b.Seq = rand.Text()+"-", 0
	b.Offers, b.Done = make(map[string][]*handback), make(map[string]handbackOutcome)
	b.saveLocked()
	return b
}

// saveLocked publishes the complete ledger by rename. Image bytes stay in memory.
func (b *handbacks) saveLocked() bool {
	if b.writeBlocked {
		return false
	}
	if b.path == "" {
		return true
	}
	data, err := json.Marshal(b)
	tmp := b.path + ".tmp"
	if err == nil {
		err = os.MkdirAll(filepath.Dir(b.path), 0700)
	}
	if err == nil {
		err = os.WriteFile(tmp, data, 0600)
	}
	if err == nil {
		err = os.Rename(tmp, b.path)
	}
	if err != nil {
		b.log.Error(errSaveHandbacks.Error(), "error", err)
	}
	return err == nil
}

func (b *handbacks) add(target discovery.Target, mark rewindMark, input, text string, images []protocol.Image) *protocol.Handback {
	p := &handback{State: handbackPending, SessionID: target.SessionID, Mark: mark, Input: input, Handback: protocol.Handback{Text: text}}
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
	count := 0
	for _, offers := range b.Offers {
		count += len(offers)
	}
	if count >= 20 {
		return nil
	}
	b.Seq++
	p.Created, p.ID = b.now(), b.Prefix+strconv.FormatUint(b.Seq, 10)
	prev := b.Offers[target.ID]
	b.Offers[target.ID] = append(prev, p)
	for _, old := range prev {
		if old.State == handbackPending {
			if b.finish(target.ID, old, handbackOutcome{State: handbackVoid}) {
				return &p.Handback
			}
			b.Offers[target.ID] = prev
			return nil
		}
	}
	if !b.saveLocked() {
		b.Offers[target.ID] = prev
		return nil
	}
	return &p.Handback
}

// finish records an outcome and drops the offer. b.mu must be held.
func (b *handbacks) finish(session string, p *handback, out handbackOutcome) bool {
	prev := b.Offers[session]
	left := slices.DeleteFunc(slices.Clone(prev), func(x *handback) bool { return x == p })
	if len(left) == 0 {
		delete(b.Offers, session)
	} else {
		b.Offers[session] = left
	}
	prevDone := b.Done
	b.Done = maps.Clone(prevDone)
	out.Session, out.At = session, b.now()
	b.Done[p.ID] = out
	b.expire()
	if !b.saveLocked() {
		b.Offers[session] = prev
		b.Done = prevDone
		return false
	}
	if out.State == handbackTaken && len(p.images) > 0 {
		b.saved[p.ID] = handbackImages{session, b.now().Add(10 * time.Minute), p.Images, p.images}
	}
	return true
}

// expire bounds claim history separately from the short-lived image bytes. b.mu must be held.
func (b *handbacks) expire() {
	now := b.now()
	for id, out := range b.Done {
		if !now.Before(out.At.Add(30 * 24 * time.Hour)) {
			delete(b.Done, id)
		}
	}
	if len(b.Done) > 1000 {
		ids := slices.SortedFunc(maps.Keys(b.Done), func(i, j string) int { return b.Done[i].At.Compare(b.Done[j].At) })
		for _, id := range ids[:len(ids)-1000] {
			delete(b.Done, id)
		}
	}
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
	for _, p := range b.Offers[session] {
		out = append(out, p.Handback)
	}
	return out
}

func (b *handbacks) image(session, id string) (protocol.ChatImageResponse, bool) {
	b.mu.Lock()
	defer b.mu.Unlock()
	b.expire()
	for _, p := range b.Offers[session] {
		for i, data := range p.images {
			if p.Images[i].ID == id {
				return data, true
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
	b.expire()
	switch {
	case !strings.HasPrefix(r.ID, b.Prefix):
		res.Result = protocol.HandbackUnknown
	default:
		res.Result = protocol.HandbackVoid
		if out := b.Done[r.ID]; out.State == handbackTaken && out.Session == r.SessionID && out.Claim == r.Claim {
			res.Result = protocol.HandbackTaken
			if out.Partial {
				res.Notice = "没能清空电脑上的输入框"
			}
		}
		for _, p := range b.Offers[r.SessionID] {
			if p.ID == r.ID {
				if p.restoredClaim && p.ClearClaim != r.Claim {
					return protocol.ChatHandbackResponse{Result: protocol.HandbackVoid}, handback{}
				}
				res.Result = protocol.HandbackPending
				return res, *p
			}
		}
	}
	return res, p
}

func (b *handbacks) decide(r protocol.ChatHandbackRequest, out handbackOutcome) (protocol.ChatHandbackResponse, bool) {
	b.mu.Lock()
	defer b.mu.Unlock()
	for _, p := range b.Offers[r.SessionID] {
		if p.ID == r.ID && (p.ClearClaim == "" || p.ClearClaim == r.Claim) {
			if out.State == handbackTaken {
				out.Claim = r.Claim
			}
			won := b.finish(r.SessionID, p, out)
			res, _ := b.statusLocked(r)
			return res, won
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
	lookup := func() (discovery.Target, error) {
		target, err := h.lookup(ctx, body.SessionID)
		if errors.Is(err, errNotFound) {
			return discovery.Target{ID: body.SessionID, SessionID: p.SessionID}, nil
		}
		return target, err
	}
	stopped := func(target discovery.Target) protocol.ChatHandbackResponse {
		if p.ClearClaim != "" && p.ClearClaim != body.Claim {
			return res
		}
		if p.State == handbackPending && !h.leaveStoppedInput(target) {
			return res
		}
		res, p = h.handbacks.status(body)
		if p.State == handbackLeft {
			return h.takeHandback(target, body, p, false, false)
		}
		return res
	}
	target, err := lookup()
	if err != nil {
		return failWith(req, err)
	}
	if !target.Running {
		return agent.Reply(req, stopped(target))
	}
	err = h.withTerm(ctx, target, func(t *attach.Term) error {
		res, p = h.handbacks.status(body)
		if p.ID == "" {
			return nil
		}
		if p.State == handbackPending && !body.Query {
			waitClearCooldown(t)
		}
		now, err := lookup()
		if err != nil {
			return err
		}
		if !now.Running {
			res = stopped(now)
			return nil
		}
		if p.State == handbackLeft {
			res = h.takeHandback(now, body, p, false, false)
			return nil
		}
		if (body.Query || p.ClearClaim != "") && body.Claim != p.ClearClaim {
			return nil
		}
		v, err := waitInput(t, errOffInput)
		if !body.Query && errors.Is(err, attach.ErrUnreliableScreen) {
			return err
		}
		f := openFollower(h.opts.Source.ClaudeDir, p.SessionID)
		if ctx.Err() != nil {
			return ctx.Err()
		}
		unchanged := now.SessionID == p.SessionID && f != nil && f.Pending(now.Blocked()) == nil
		if unchanged {
			if p.restored {
				unchanged = lastHandbackMessage(f, p.Mark.UUID)
			} else {
				unchanged = f.Last() == p.Mark.Last
			}
		}
		take := func(partial bool) {
			rewind := !p.restored || f.Last() == p.Mark.Last
			res = h.takeHandback(now, body, p, partial, rewind)
		}
		var empty, matches, partial bool
		var unknown bool
		check := func(v attach.View) bool {
			empty, matches, partial, unknown = false, false, false, false
			if err := inputError(v, errOffInput); err != nil {
				unknown = !knownPanel(v.Text())
				return false
			}
			box, _ := inputBox(v.Text())
			if box.bash || screenWorking(v.Text()) {
				return false
			}
			empty = box.empty() && p.ClearClaim == body.Claim
			matches = box.hidden == "" && box.body == p.Input
			partial = p.ClearClaim == body.Claim && !box.empty() && !matches
			return matches && time.Since(t.LastCtrlC()) >= clearCooldown
		}
		if body.Query {
			check(v)
			if unchanged && err == nil && (empty || partial) {
				take(partial)
			}
			return nil
		}
		if !unchanged {
			res, _ = h.handbacks.decide(body, handbackOutcome{State: handbackVoid})
			return nil
		}
		// Once Ctrl+C can go out, finish the claim even if its reply is lost.
		t, cancel := t.Detached(idleClearTimeout)
		defer cancel()
		sent := false
		if check(t.View()) {
			fresh := p.ClearClaim == ""
			if fresh && !h.handbacks.setClaim(body, "", body.Claim) {
				return nil
			}
			handed := false
			var sendErr error
			sent, sendErr = t.SendIf(func(v attach.View) bool {
				handed = check(v)
				return handed
			}, attach.ClearInputKeys()[0])
			// Once the check allows Ctrl+C, a disconnect or timeout cannot prove it was not written.
			if fresh && !handed && !h.handbacks.setClaim(body, body.Claim, "") {
				return nil
			}
			if sendErr != nil {
				return sendErr
			}
		}
		if unknown {
			return attach.ErrUnreliableScreen
		}
		if sent {
			changed := false
			empty = t.WaitFor(func(s string) bool {
				box, _ := inputBox(s)
				if box.closed && !box.bash {
					changed = changed || box.body != p.Input
					return box.empty()
				}
				return false
			}, time.Second)
			if !empty && !changed {
				if t.View().Unreliable {
					return attach.ErrUnreliableScreen
				}
				return errHandbackNotCleared
			}
		} else if !empty && !partial {
			if matches {
				return errHandbackNotCleared
			}
			res, _ = h.handbacks.decide(body, handbackOutcome{State: handbackVoid})
			return nil
		}
		take(!empty)
		return nil
	})
	if err != nil {
		return failWith(req, err)
	}
	return agent.Reply(req, res)
}

func (b *handbacks) setClaim(r protocol.ChatHandbackRequest, was, next string) bool {
	b.mu.Lock()
	defer b.mu.Unlock()
	for _, p := range b.Offers[r.SessionID] {
		if p.ID == r.ID && p.State == handbackPending && p.ClearClaim == was {
			p.ClearClaim = next
			if b.saveLocked() {
				return true
			}
			p.ClearClaim = was
		}
	}
	return false
}

// takeHandback saves the removal UUID with the result before publishing a chat change.
func (h *Handler) takeHandback(target discovery.Target, body protocol.ChatHandbackRequest, p handback, partial, rewind bool) protocol.ChatHandbackResponse {
	out := handbackOutcome{State: handbackTaken, Partial: partial}
	var seq int64
	if !rewind && (p.State != handbackLeft || !body.Query) && target.SessionID == p.SessionID {
		seq = handbackSeq(openFollower(h.opts.Source.ClaudeDir, target.SessionID), p.Mark.UUID)
		if seq != 0 {
			out.Removed = p.Mark.UUID
		}
	}
	res, won := h.handbacks.decide(body, out)
	if won {
		if rewind {
			h.rewound(target, p.Mark, true)
		} else if seq != 0 {
			h.removeHandback(target, seq)
		}
	}
	return res
}

func lastHandbackMessage(f *transcript.Follower, uuid string) bool {
	return handbackSeq(f, uuid) != 0
}

func handbackSeq(f *transcript.Follower, uuid string) int64 {
	for before := int64(0); f != nil; {
		items, more := f.Page(before, protocol.ChatPageSize)
		for _, it := range slices.Backward(items) {
			if it.Kind == protocol.ItemUser {
				if it.UUID == uuid {
					return it.Seq
				}
				return 0
			}
		}
		if !more {
			break
		}
		before = items[0].Seq
	}
	return 0
}

// leaveInput commits the matching offer before a send can clear the only copy in the input box.
func (h *Handler) leaveInput(target discovery.Target, box inputRegion) (*handback, bool) {
	b := h.handbacks
	b.mu.Lock()
	defer b.mu.Unlock()
	for _, p := range b.Offers[target.ID] {
		if p.State == handbackPending && p.SessionID == target.SessionID {
			if p.ClearClaim != "" && box.empty() {
				b.mu.Unlock()
				f := openFollower(h.opts.Source.ClaudeDir, p.SessionID)
				// An unreadable record is not evidence of a resend.
				valid := f == nil || lastHandbackMessage(f, p.Mark.UUID)
				b.mu.Lock()
				if p.State != handbackPending || !slices.Contains(b.Offers[target.ID], p) {
					return nil, true
				}
				if !valid {
					return nil, b.finish(target.ID, p, handbackOutcome{State: handbackVoid})
				}
			}
			if box.hidden != "" || box.bash || box.body != p.Input && !(p.ClearClaim != "" && box.empty()) {
				return nil, b.finish(target.ID, p, handbackOutcome{State: handbackVoid})
			}
			return p, b.setStateLocked(p, handbackLeft)
		}
	}
	return nil, true
}

func (b *handbacks) setStateLocked(p *handback, state handbackState) bool {
	was := p.State
	p.State = state
	if b.saveLocked() {
		return true
	}
	p.State = was
	return false
}

func (b *handbacks) undoLeft(id string, p *handback) bool {
	b.mu.Lock()
	defer b.mu.Unlock()
	return !slices.Contains(b.Offers[id], p) || b.setStateLocked(p, handbackPending)
}

func (h *Handler) leaveStoppedInput(target discovery.Target) bool {
	b := h.handbacks
	b.mu.Lock()
	i := slices.IndexFunc(b.Offers[target.ID], func(p *handback) bool { return p.State == handbackPending })
	if i < 0 {
		b.mu.Unlock()
		return true
	}
	p := b.Offers[target.ID][i]
	b.mu.Unlock()
	f := openFollower(h.opts.Source.ClaudeDir, target.SessionID)
	valid := p.SessionID == target.SessionID && (f == nil || lastHandbackMessage(f, p.Mark.UUID))
	b.mu.Lock()
	defer b.mu.Unlock()
	if p.State == handbackPending && slices.Contains(b.Offers[target.ID], p) {
		if valid {
			return b.setStateLocked(p, handbackLeft)
		}
		return b.finish(target.ID, p, handbackOutcome{State: handbackVoid})
	}
	return true
}
