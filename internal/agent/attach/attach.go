// Package attach keeps hidden `claude attach <id>` processes in
// pseudo-terminals and types into them (design D7, ADR 0002): it encodes
// each chat operation as keys, serializes the operations per session, and
// reads the screen back through a small terminal emulator.
//
// Screen content is never logged.
package attach

import (
	"bytes"
	"context"
	"errors"
	"os"
	"os/exec"
	"sync"
	"sync/atomic"
	"syscall"
	"time"

	"github.com/creack/pty"

	"clauderc/internal/agent/config"
)

// Terminal geometry and limits of design D7.
const (
	Rows    = 40
	Cols    = 120
	MinRows = 24
	MinCols = 80
	// DefaultQuiet is how long the output must stay quiet before the
	// attach counts as ready.
	DefaultQuiet = 500 * time.Millisecond
	// DefaultReadyTimeout caps the wait for readiness; typing starts then
	// anyway.
	DefaultReadyTimeout = 6 * time.Second
	// DefaultLinger is how long an attach outlives its last holder.
	DefaultLinger = 5 * time.Minute
	// writeChunk is the most written to the terminal at once, small enough
	// to fit under macOS's 1 KB PTY input queue so a blocked paste cancels
	// cleanly and still sends pasteEnd.
	writeChunk = 512
)

// ErrClosed is returned when the attach process has ended.
var ErrClosed = errors.New("attach: process ended")

var ErrUnreliableScreen = errors.New("attach: screen is unreliable")
var ErrScreenTooSmall = errors.New("attach: screen is too small")

// Options configures a Pool.
type Options struct {
	// Command returns the argv that attaches to session id, normally
	// {claude_path, "attach", id}.
	Command func(id string) []string
	// Terminal returns the device path of the terminal session id runs in,
	// empty when unknown. The attach takes its size over: Claude Code lays a
	// session out for the client that attached last, on the computer too.
	Terminal func(id string) string
	// Env is added to the agent's own environment, before TERM.
	Env []string
	// Quiet, ReadyTimeout and Linger default to the constants above.
	Quiet        time.Duration
	ReadyTimeout time.Duration
	Linger       time.Duration
}

// Pool shares one attach per session among its holders and ends it Linger
// after the last holder released it.
type Pool struct {
	opts Options

	mu      sync.Mutex
	entries map[string]*entry
	closed  bool
}

// entry is the one attach of a session. Holds count against the entry, not
// against a process: when the process ends on its own, the next Acquire
// starts a new one in the same entry.
type entry struct {
	refs  int
	timer *time.Timer
	run   *run
}

// run is one start of the attach process.
type run struct {
	ready chan struct{} // closed once conn or err is set
	conn  *Conn
	err   error
}

// usable reports whether r is starting or runs; p.mu must be held.
func (r *run) usable() bool {
	select {
	case <-r.ready:
		return r.err == nil && !r.conn.ended()
	default:
		return true
	}
}

// NewPool returns a Pool; call Close when done.
func NewPool(opts Options) *Pool {
	if opts.Quiet <= 0 {
		opts.Quiet = DefaultQuiet
	}
	if opts.ReadyTimeout <= 0 {
		opts.ReadyTimeout = DefaultReadyTimeout
	}
	if opts.Linger <= 0 {
		opts.Linger = DefaultLinger
	}
	return &Pool{opts: opts, entries: map[string]*entry{}}
}

// Acquire returns the ready attach of session id, starting it when there
// is none or its process has ended. Every successful Acquire must be
// paired with a Release.
func (p *Pool) Acquire(ctx context.Context, id string) (*Conn, error) {
	p.mu.Lock()
	if p.closed {
		p.mu.Unlock()
		return nil, ErrClosed
	}
	e := p.entries[id]
	if e == nil {
		e = &entry{}
		p.entries[id] = e
	}
	var stale *Conn
	reused := e.run != nil && e.run.usable()
	if !reused {
		if e.run != nil {
			stale = e.run.conn
		}
		e.run = &run{ready: make(chan struct{})}
		go p.start(e.run, id)
	}
	r := e.run
	e.refs++
	if e.timer != nil {
		e.timer.Stop()
		e.timer = nil
	}
	p.mu.Unlock()
	if stale != nil {
		// Its process is gone; this frees the pseudo-terminal.
		stale.Close()
	}

	select {
	case <-r.ready:
	case <-ctx.Done():
		p.Release(id)
		return nil, ctx.Err()
	}
	if r.err != nil {
		p.Release(id)
		return nil, r.err
	}
	if reused && p.opts.Terminal != nil {
		// The attach outlives a stop and wake of the session, which then runs
		// in another terminal; the old path may be some other window's by now.
		r.conn.setTerminal(p.opts.Terminal(id))
	}
	return r.conn, nil
}

func (p *Pool) start(r *run, id string) {
	c, err := open(p.opts, id)
	p.mu.Lock()
	r.conn, r.err = c, err
	p.mu.Unlock()
	close(r.ready)
}

// Release drops one hold on session id's attach and, when it was the last
// one, schedules the attach's end.
func (p *Pool) Release(id string) {
	p.mu.Lock()
	defer p.mu.Unlock()
	e := p.entries[id]
	if e == nil || e.refs == 0 {
		return
	}
	e.refs--
	if e.refs > 0 || e.timer != nil {
		return
	}
	e.timer = time.AfterFunc(p.opts.Linger, func() {
		p.mu.Lock()
		if p.entries[id] != e || e.refs > 0 {
			p.mu.Unlock()
			return
		}
		delete(p.entries, id)
		r := e.run
		p.mu.Unlock()
		r.close()
	})
}

// close waits for r's start and ends its process.
func (r *run) close() {
	<-r.ready
	if r.conn != nil {
		r.conn.Close()
	}
}

// Close ends every attach; later Acquires fail.
func (p *Pool) Close() {
	p.mu.Lock()
	p.closed = true
	entries := p.entries
	p.entries = map[string]*entry{}
	for _, e := range entries {
		if e.timer != nil {
			e.timer.Stop()
		}
	}
	p.mu.Unlock()
	for _, e := range entries {
		e.run.close()
	}
}

// writeReq is one chunk sent to the PTY writer goroutine. state coordinates
// cancellation atomically: 0=running, 1=written, 2=canceled.
type writeReq struct {
	data      []byte
	done      chan error
	state     *atomic.Int32
	pasteTail bool // send pasteEnd if caller cancels before this write completes
	ctrlC     bool
}

// Conn is one attach process.
type Conn struct {
	cmd      *exec.Cmd
	ptmx     *os.File
	done     chan struct{}
	terminal string // the session's own, under mu
	// replies wakes the goroutine that answers cursor position queries.
	replies chan struct{}

	ops           chan struct{} // 1-slot semaphore serializing operations, cancelable via ctx
	lastSend      time.Time     // under ops, the last keys typed by hand
	writeSem      chan struct{} // 1-slot semaphore serializing multi-chunk writes
	writes        chan writeReq // serialized PTY writes, allowing ctx cancellation while blocked
	pasteCanceled bool          // under writeSem, until the next guarded write sees the echo settle

	mu        sync.Mutex
	screen    *Screen
	lastOut   time.Time
	lastCtrlC atomic.Pointer[time.Time]

	closeOnce sync.Once
}

// childEnv is the agent's environment without the enrollment key, plus
// extra and TERM.
func childEnv(extra []string) []string {
	return append(append(config.Environ(), extra...), "TERM=xterm-256color")
}

func open(opts Options, id string) (*Conn, error) {
	var terminal string
	if opts.Terminal != nil {
		terminal = opts.Terminal(id)
	}
	return start(opts.Command(id), "", terminal, opts.Env, opts.Quiet, opts.ReadyTimeout)
}

// start runs argv in dir (the agent's own when empty) in a new terminal, as
// large as the session's when that is known, and waits until its output stays
// quiet for quiet, at most ready.
func start(argv []string, dir, terminal string, env []string, quiet, ready time.Duration) (*Conn, error) {
	cmd := exec.Command(argv[0], argv[1:]...)
	cmd.Dir = dir
	cmd.Env = childEnv(env)
	rows, cols := terminalSize(terminal)
	// 200x50 is what a session has before any client opened it, too wide for
	// the phone's terminal view.
	if rows == 0 || cols == 200 && rows == 50 {
		rows, cols = Rows, Cols
	}
	ptmx, err := pty.StartWithSize(cmd, &pty.Winsize{Rows: uint16(rows), Cols: uint16(cols)})
	if err != nil {
		return nil, err
	}
	c := &Conn{
		cmd:      cmd,
		ptmx:     ptmx,
		done:     make(chan struct{}),
		replies:  make(chan struct{}, 1),
		ops:      make(chan struct{}, 1),
		writeSem: make(chan struct{}, 1),
		writes:   make(chan writeReq),
		terminal: terminal,
		screen:   NewScreen(rows, cols),
		lastOut:  time.Now(),
	}
	go func() {
		_ = cmd.Wait()
		close(c.done)
	}()
	go c.pump()
	go c.writeLoop()
	go c.answerCursor()
	c.waitQuiet(context.Background(), quiet, ready)
	return c, nil
}

var (
	// cursorQuery is the terminal's "report cursor position" request.
	cursorQuery = []byte("\x1b[6n")
	// cursorReply is the fixed position given back (design D7).
	cursorReply = []byte("\x1b[1;1R")
)

// pump reads the output into the screen. It never writes: a write can
// block while the program does not read its input, and the program may be
// waiting for its output to be read.
func (c *Conn) pump() {
	buf := make([]byte, 32<<10)
	for {
		n, err := c.ptmx.Read(buf)
		if n > 0 {
			chunk := buf[:n]
			c.mu.Lock()
			c.readRows()
			c.screen.Write(chunk)
			c.lastOut = time.Now()
			c.mu.Unlock()
			if bytes.Contains(chunk, cursorQuery) {
				select {
				case c.replies <- struct{}{}:
				default: // an answer is already due
				}
			}
		}
		if err != nil {
			return
		}
	}
}

// answerCursor answers cursor position queries until the process ends.
func (c *Conn) answerCursor() {
	for {
		select {
		case <-c.done:
			return
		case <-c.replies:
			_, _ = c.sendStep(context.Background(), Step{Keys: cursorReply}, false, nil)
		}
	}
}

// writeLoop performs the blocking PTY writes on a single goroutine so callers
// can cancel via ctx without deadlocking and a canceled paste still ends with
// pasteEnd as soon as the PTY accepts input again.
func (c *Conn) writeLoop() {
	for {
		select {
		case <-c.done:
			return
		case req := <-c.writes:
			if req.done == nil {
				continue // a writer waiting for the previous write to drain
			}
			n, err := c.ptmx.Write(req.data)
			if req.ctrlC && bytes.Contains(req.data[:n], keyCtrlC) {
				now := time.Now()
				c.lastCtrlC.Store(&now)
			}
			if req.state != nil && !req.state.CompareAndSwap(0, 1) {
				if err == nil && req.pasteTail {
					_, _ = c.ptmx.Write(pasteEnd)
				}
			}
			req.done <- err
		}
	}
}

func (c *Conn) lock(ctx context.Context, sem chan<- struct{}) error {
	if err := ctx.Err(); err != nil {
		return err
	}
	select {
	case sem <- struct{}{}:
		return nil
	case <-ctx.Done():
		return ctx.Err()
	case <-c.done:
		return ErrClosed
	}
}

func (c *Conn) unlockOps() { <-c.ops }

func (c *Conn) unlockWrite() { <-c.writeSem }

func (c *Conn) sendPasteEnd() {
	req := writeReq{data: pasteEnd, done: make(chan error, 1)}
	select {
	case c.writes <- req:
	case <-c.done:
	}
}

// The caller holds writeSem. The screen lock must be released before the
// PTY write: a blocked write still needs pump to run.
func (c *Conn) writeIf(ctx context.Context, b []byte, checkScreen bool, cond func(View) bool) (bool, error) {
	if checkScreen {
		if _, err := c.canWrite(nil); err != nil {
			return false, err
		}
	}
	if cond != nil {
		// A canceled caller releases writeSem before its PTY write returns.
		select {
		case c.writes <- writeReq{}:
		case <-ctx.Done():
			return false, ctx.Err()
		case <-c.done:
			return false, ErrClosed
		}
		if c.pasteCanceled {
			quiet := c.waitQuiet(ctx, DefaultQuiet, DefaultReadyTimeout, time.Now())
			if ctx.Err() != nil {
				return false, ctx.Err()
			}
			if !quiet {
				return false, ErrUnreliableScreen
			}
			c.pasteCanceled = false
		}
		ok, err := c.canWrite(cond)
		if !ok || err != nil {
			return false, err
		}
	}
	err := c.writeLocked(ctx, b)
	if err != nil && ctx.Err() != nil && bytes.HasPrefix(b, pasteStart) {
		c.pasteCanceled = true
	}
	return err == nil, err
}

func (c *Conn) canWrite(cond func(View) bool) (bool, error) {
	c.mu.Lock()
	defer c.mu.Unlock()
	c.screen.expireFrame(time.Now())
	if c.screen.unreliable() {
		return false, ErrUnreliableScreen
	}
	c.readRows()
	if width, height := c.screen.size(); width < MinCols || height < MinRows {
		return false, ErrScreenTooSmall
	}
	return cond == nil || cond(c.screen.currentView()), nil
}

func (c *Conn) setTerminal(path string) {
	c.mu.Lock()
	defer c.mu.Unlock()
	c.terminal = path
}

// readRows tells the screen how high the session's terminal is now; c.mu
// must be held.
func (c *Conn) readRows() { c.screen.sessionRows, _ = terminalSize(c.terminal) }

// writeLocked writes in chunks. A paste cut short is still ended with
// pasteEnd so the input does not stay in paste mode.
func (c *Conn) writeLocked(ctx context.Context, b []byte) error {
	isPaste := bytes.HasPrefix(b, pasteStart)
	for off := 0; off < len(b); off += writeChunk {
		if c.ended() {
			return ErrClosed
		}
		if err := ctx.Err(); err != nil {
			if off > 0 && isPaste {
				c.sendPasteEnd()
			}
			return err
		}
		end := min(off+writeChunk, len(b))
		chunk := b[off:end]
		moreAfter := end < len(b)
		var state atomic.Int32
		req := writeReq{data: chunk, done: make(chan error, 1), state: &state, pasteTail: isPaste && moreAfter, ctrlC: !isPaste}
		select {
		case c.writes <- req:
		case <-ctx.Done():
			if off > 0 && isPaste {
				c.sendPasteEnd()
			}
			return ctx.Err()
		case <-c.done:
			return ErrClosed
		}
		select {
		case err := <-req.done:
			if err != nil {
				return err
			}
		case <-ctx.Done():
			if !state.CompareAndSwap(0, 2) {
				// writeLoop already finished this chunk before noticing cancel.
				if err := <-req.done; err == nil && isPaste && moreAfter {
					c.sendPasteEnd()
				}
			}
			return ctx.Err()
		case <-c.done:
			return ErrClosed
		}
	}
	return nil
}

// waitQuiet waits until no output arrived for quiet, at most max.
func (c *Conn) waitQuiet(ctx context.Context, quiet, max time.Duration, sinceDrain ...time.Time) bool {
	deadline := time.Now().Add(max)
	for time.Now().Before(deadline) {
		c.mu.Lock()
		since := time.Since(c.lastOut)
		c.mu.Unlock()
		if len(sinceDrain) > 0 {
			since = min(since, time.Since(sinceDrain[0]))
		}
		if since >= quiet {
			return true
		}
		if c.ended() {
			return false
		}
		select {
		case <-ctx.Done():
			return false
		case <-time.After(20 * time.Millisecond):
		}
	}
	return false
}

// Send types steps, one operation at a time per attach; waiting for the
// operation lock honors ctx cancellation. These are the keys typed by hand.
func (c *Conn) Send(ctx context.Context, steps []Step) error {
	if err := c.lock(ctx, c.ops); err != nil {
		return err
	}
	defer c.unlockOps()
	err := c.send(ctx, steps, false)
	if err == nil {
		c.lastSend = time.Now()
	}
	return err
}

func (c *Conn) send(ctx context.Context, steps []Step, checkScreen bool) error {
	for _, st := range steps {
		if _, err := c.sendStep(ctx, st, checkScreen, nil); err != nil {
			return err
		}
	}
	return nil
}

func (c *Conn) sendStep(ctx context.Context, st Step, checkScreen bool, cond func(View) bool) (bool, error) {
	if err := c.lock(ctx, c.writeSem); err != nil {
		return false, err
	}
	sent, err := c.writeIf(ctx, st.Keys, checkScreen, cond)
	paste := bytes.HasPrefix(st.Keys, pasteStart)
	if paste {
		defer c.unlockWrite()
	} else {
		c.unlockWrite()
	}
	if sent && st.Wait > 0 {
		select {
		case <-ctx.Done():
			if paste {
				c.pasteCanceled = true
			}
			return true, ctx.Err()
		case <-c.done:
			return true, ErrClosed
		case <-time.After(st.Wait):
		}
	}
	return sent, err
}

// Screen returns the current screen text without waiting for an
// operation in progress.
func (c *Conn) Screen() string {
	return c.View().Text()
}

// View returns the current screen and cursor without waiting for an
// operation in progress.
func (c *Conn) View() View {
	c.mu.Lock()
	defer c.mu.Unlock()
	c.readRows()
	return c.screen.View()
}

// Ended reports whether the attach process has exited.
func (c *Conn) Ended() bool { return c.ended() }

func (c *Conn) ended() bool {
	select {
	case <-c.done:
		return true
	default:
		return false
	}
}

// Close ends the attach process; the session itself keeps running.
func (c *Conn) Close() {
	c.closeOnce.Do(func() {
		_ = c.cmd.Process.Signal(syscall.SIGTERM)
		select {
		case <-c.done:
		case <-time.After(time.Second):
			_ = c.cmd.Process.Kill()
			<-c.done
		}
		// Not under writeMu: a write may be stuck, and closing an
		// os.File concurrently with it is safe.
		_ = c.ptmx.Close()
	})
}

// Do runs fn as one operation: no other Send or Do on this attach runs
// until it returns; waiting for the operation lock honors ctx cancellation.
func (c *Conn) Do(ctx context.Context, fn func(t *Term) error) error {
	if err := c.lock(ctx, c.ops); err != nil {
		return err
	}
	defer c.unlockOps()
	// Send returns before its keys are redrawn. Without the pause automatic
	// keys leave each other, fn would act on the screen from before them.
	if left := keyWait - time.Since(c.lastSend); left > 0 {
		select {
		case <-ctx.Done():
			return ctx.Err()
		case <-c.done:
			return ErrClosed
		case <-time.After(left):
		}
	}
	return fn(&Term{c: c, ctx: ctx})
}

// Term is the attach as seen inside Do.
type Term struct {
	c   *Conn
	ctx context.Context
}

// Send types automatic steps only while the screen is reliable and large enough.
func (t *Term) Send(steps []Step) error { return t.c.send(t.ctx, steps, true) }

// SendIf checks cond on the latest reliable view before typing one step.
// cond runs under the screen lock and must not call back into the terminal.
func (t *Term) SendIf(cond func(View) bool, step Step) (bool, error) {
	return t.c.sendStep(t.ctx, step, true, cond)
}

// LastCtrlC is the last Ctrl+C written to this attach, including manual keys.
func (t *Term) LastCtrlC() time.Time {
	if at := t.c.lastCtrlC.Load(); at != nil {
		return *at
	}
	return time.Time{}
}

// WithDeadline bounds part of an operation without dropping cancellation.
func (t *Term) WithDeadline(deadline time.Time) (*Term, context.CancelFunc) {
	ctx, cancel := context.WithDeadline(t.ctx, deadline)
	return &Term{c: t.c, ctx: ctx}, cancel
}

// Detached is the attach as the steps that close a panel see it: they go
// on when the request is given up, so the panel is not left open on the
// computer, for at most d.
func (t *Term) Detached(d time.Duration) (*Term, context.CancelFunc) {
	ctx, cancel := context.WithTimeout(context.WithoutCancel(t.ctx), d)
	return &Term{c: t.c, ctx: ctx}, cancel
}

// Screen returns text for automatic operations, or empty if unreliable.
func (t *Term) Screen() string {
	v := t.View()
	if v.Unreliable {
		return ""
	}
	return v.Text()
}

// View returns the current screen and cursor.
func (t *Term) View() View { return t.c.View() }

// WaitQuiet waits until no output arrived for quiet, at most max.
func (t *Term) WaitQuiet(quiet, max time.Duration) { t.c.waitQuiet(t.ctx, quiet, max) }

// WaitFor waits up to timeout until cond holds for the screen.
func (t *Term) WaitFor(cond func(screen string) bool, timeout time.Duration) bool {
	deadline := time.Now().Add(timeout)
	for {
		v := t.View()
		if !v.Unreliable && cond(v.Text()) {
			return true
		}
		left := time.Until(deadline)
		if left <= 0 {
			return false
		}
		select {
		case <-t.ctx.Done():
			return false
		case <-t.c.done:
			return false
		case <-time.After(min(left, 50*time.Millisecond)):
		}
	}
}
