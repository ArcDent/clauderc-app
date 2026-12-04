package chat

import "time"

// SetHandbackClock sets the clock used for keeping original images.
func SetHandbackClock(h *Handler, now func() time.Time) {
	h.handbacks.mu.Lock()
	defer h.handbacks.mu.Unlock()
	h.handbacks.now = now
}

// SetRewindTotal sets the time limit of a rewind up to its last Enter for
// a test and returns what puts it back.
func SetRewindTotal(d time.Duration) (restore func()) {
	was := rewindTotal
	rewindTotal = d
	return func() { rewindTotal = was }
}

// SetBeforeRewindTerm runs fn between a rewind's checks and taking the
// terminal, and returns what puts it back.
func SetBeforeRewindTerm(fn func()) (restore func()) {
	was := beforeRewindTerm
	beforeRewindTerm = fn
	return func() { beforeRewindTerm = was }
}
