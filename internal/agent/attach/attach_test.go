package attach_test

import (
	"bytes"
	"context"
	"errors"
	"fmt"
	"os"
	"path/filepath"
	"strings"
	"sync"
	"syscall"
	"testing"
	"time"

	"clauderc/internal/agent/attach"
	"clauderc/internal/agent/fakeattach"
)

// envNamesFile makes the fake attach write the names, never the values,
// of its environment variables to the named file before it starts.
const envNamesFile = "ATTACH_TEST_ENV_NAMES"

func TestMain(m *testing.M) {
	if path := os.Getenv(envNamesFile); path != "" {
		var names []string
		for _, kv := range os.Environ() {
			name, _, _ := strings.Cut(kv, "=")
			names = append(names, name)
		}
		if err := os.WriteFile(path, []byte(strings.Join(names, "\n")), 0o600); err != nil {
			os.Exit(1)
		}
	}
	fakeattach.RunIfFake()
	os.Exit(m.Run())
}

// newPool returns a pool whose attach command is the fake; it records the
// bytes it receives in the returned log file.
func newPool(t *testing.T, linger time.Duration, env ...string) (*attach.Pool, string) {
	t.Helper()
	log := filepath.Join(t.TempDir(), "keys.log")
	p := attach.NewPool(attach.Options{
		Command: func(id string) []string { return fakeattach.Command(id) },
		Env:     append(fakeattach.Env(log), env...),
		Linger:  linger,
	})
	t.Cleanup(p.Close)
	return p, log
}

// waitLog waits until the fake has logged something containing want and
// returns the whole log.
func waitLog(t *testing.T, log, want string) string {
	t.Helper()
	deadline := time.Now().Add(5 * time.Second)
	for {
		b, _ := os.ReadFile(log)
		if strings.Contains(string(b), want) {
			return string(b)
		}
		if time.Now().After(deadline) {
			t.Fatalf("log %q never contained %q", b, want)
		}
		time.Sleep(20 * time.Millisecond)
	}
}

func TestReadyAfterQuietOutput(t *testing.T) {
	// The fake prints for 1 second after it starts, then goes quiet.
	p, log := newPool(t, time.Minute, fakeattach.NoiseEnv(time.Second))
	start := time.Now()
	c, err := p.Acquire(context.Background(), "abc12345")
	if err != nil {
		t.Fatal(err)
	}
	took := time.Since(start)
	if took < 1400*time.Millisecond || took > 4*time.Second {
		t.Fatalf("ready after %v, want about 1s of output plus 500ms of quiet", took)
	}
	// The fake asked for the cursor position at start; the pool answered.
	waitLog(t, log, "\x1b[1;1R")
	if err := c.Send(context.Background(), attach.AllowKeys()); err != nil {
		t.Fatal(err)
	}
	waitLog(t, log, "\x1b[1;1R\r")
	p.Release("abc12345")
}

func TestConcurrentSendsAreSerialized(t *testing.T) {
	p, log := newPool(t, time.Minute)
	c, err := p.Acquire(context.Background(), "abc12345")
	if err != nil {
		t.Fatal(err)
	}
	defer p.Release("abc12345")
	seq := func(tag string) []attach.Step {
		return []attach.Step{
			{Keys: []byte("<" + tag), Wait: 150 * time.Millisecond},
			{Keys: []byte(tag + ">")},
		}
	}
	var wg sync.WaitGroup
	for _, tag := range []string{"A", "B", "C"} {
		wg.Add(1)
		go func() {
			defer wg.Done()
			if err := c.Send(context.Background(), seq(tag)); err != nil {
				t.Error(err)
			}
		}()
	}
	wg.Wait()
	got := waitLog(t, log, ">")
	deadline := time.Now().Add(3 * time.Second)
	for strings.Count(got, ">") < 3 && time.Now().Before(deadline) {
		time.Sleep(20 * time.Millisecond)
		b, _ := os.ReadFile(log)
		got = string(b)
	}
	got = got[strings.Index(got, "<"):]
	for _, tag := range []string{"A", "B", "C"} {
		if !strings.Contains(got, "<"+tag+tag+">") {
			t.Fatalf("sends interleaved: %q", got)
		}
	}
}

func TestLastReleaseEndsAttachAfterLinger(t *testing.T) {
	p, _ := newPool(t, 300*time.Millisecond)
	ctx := context.Background()
	c1, err := p.Acquire(ctx, "abc12345")
	if err != nil {
		t.Fatal(err)
	}
	// A second holder, then both leave; a quick return keeps the attach.
	if _, err := p.Acquire(ctx, "abc12345"); err != nil {
		t.Fatal(err)
	}
	p.Release("abc12345")
	p.Release("abc12345")
	time.Sleep(100 * time.Millisecond)
	c2, err := p.Acquire(ctx, "abc12345")
	if err != nil {
		t.Fatal(err)
	}
	if c2 != c1 {
		t.Fatal("re-acquiring within the linger time started a new attach")
	}
	time.Sleep(500 * time.Millisecond)
	if fakeattach.Gone(c1.PID()) {
		t.Fatal("attach ended while still held")
	}
	p.Release("abc12345")
	waitGone(t, c1.PID(), "attach process still running 3s after the last release")
	c3, err := p.Acquire(ctx, "abc12345")
	if err != nil {
		t.Fatal(err)
	}
	if c3 == c1 {
		t.Fatal("got the ended attach back")
	}
	p.Release("abc12345")
}

// waitGone waits up to 3 seconds for process pid to be gone.
func waitGone(t *testing.T, pid int, msg string) {
	t.Helper()
	deadline := time.Now().Add(3 * time.Second)
	for !fakeattach.Gone(pid) {
		if time.Now().After(deadline) {
			t.Fatal(msg)
		}
		time.Sleep(20 * time.Millisecond)
	}
}

// openFDs counts the test process's open file descriptors.
func openFDs(t *testing.T) int {
	t.Helper()
	entries, err := os.ReadDir("/dev/fd")
	if err != nil {
		t.Fatal(err)
	}
	return len(entries)
}

// The enrollment key must not reach claude through the attach's inherited
// environment. Only variable names are compared, never values.
func TestEnrollKeyNotInherited(t *testing.T) {
	t.Setenv("CLAUDERC_ENROLL_KEY", "dummy-for-test")
	names := filepath.Join(t.TempDir(), "env-names")
	p, _ := newPool(t, time.Minute, envNamesFile+"="+names)
	if _, err := p.Acquire(context.Background(), "abc12345"); err != nil {
		t.Fatal(err)
	}
	defer p.Release("abc12345")
	b, err := os.ReadFile(names)
	if err != nil {
		t.Fatal(err)
	}
	got := map[string]bool{}
	for _, n := range strings.Split(string(b), "\n") {
		got[n] = true
	}
	if got["CLAUDERC_ENROLL_KEY"] {
		t.Error("CLAUDERC_ENROLL_KEY was passed to the attach process")
	}
	// The rest of the environment is still inherited.
	for _, n := range []string{"PATH", "TERM", envNamesFile} {
		if !got[n] {
			t.Errorf("%s missing from the attach environment", n)
		}
	}
}

// An attach whose process ended on its own is started again under the
// same hold: the old pseudo-terminal is closed right away, and the new
// process still ends once the last holder has been gone for the linger
// time.
func TestRestartedAttachClosesOldAndLingers(t *testing.T) {
	p, _ := newPool(t, 300*time.Millisecond)
	ctx := context.Background()
	c1, err := p.Acquire(ctx, "abc12345") // held, as by an open chat
	if err != nil {
		t.Fatal(err)
	}
	fds := openFDs(t)
	if err := syscall.Kill(c1.PID(), syscall.SIGKILL); err != nil {
		t.Fatal(err)
	}
	waitGone(t, c1.PID(), "killed attach process still there")
	c2, err := p.Acquire(ctx, "abc12345")
	if err != nil {
		t.Fatal(err)
	}
	if c2 == c1 || c2.PID() == c1.PID() {
		t.Fatal("the ended attach was handed out again")
	}
	if n := openFDs(t); n > fds {
		t.Errorf("%d open files after the restart, %d before: the old pseudo-terminal was left open", n, fds)
	}
	p.Release("abc12345")
	p.Release("abc12345")
	waitGone(t, c2.PID(), "restarted attach still running 3s after the last release")
}

// A write into a terminal nobody reads blocks; closing the attach must not
// wait for it.
func TestCloseWhileWriteBlocked(t *testing.T) {
	p := attach.NewPool(attach.Options{
		Command: func(string) []string { return []string{"/bin/sh", "-c", "stty raw -echo; exec sleep 600"} },
		Quiet:   100 * time.Millisecond,
	})
	c, err := p.Acquire(context.Background(), "abc12345")
	if err != nil {
		p.Close()
		t.Fatal(err)
	}
	sent := make(chan error, 1)
	go func() {
		sent <- c.Send(context.Background(), []attach.Step{{Keys: bytes.Repeat([]byte("x"), 1<<20)}})
	}()
	select {
	case err := <-sent:
		t.Fatalf("1 MB went into a terminal nobody reads: %v", err)
	case <-time.After(500 * time.Millisecond):
	}
	closed := make(chan struct{})
	go func() {
		p.Close()
		close(closed)
	}()
	select {
	case <-closed:
	case <-time.After(3 * time.Second):
		t.Fatal("Close blocked behind a stuck write")
	}
	if !fakeattach.Gone(c.PID()) {
		t.Errorf("process %d still exists after Close", c.PID())
	}
}

// A program that asks for the cursor position again and again without
// reading its input fills the terminal's input buffer with the answers.
// Answering must not stop the output from being read, or the program
// blocks on its output and the attach hangs.
func TestOutputReadWhileInputBlocked(t *testing.T) {
	p := attach.NewPool(attach.Options{
		Command: func(string) []string {
			return []string{"/bin/sh", "-c", `stty raw -echo; i=0; while [ $i -lt 3000 ]; do printf '\033[6n'; i=$((i+1)); done; printf 'all-printed'; exec sleep 600`}
		},
		Quiet:        300 * time.Millisecond,
		ReadyTimeout: 2 * time.Second,
	})
	t.Cleanup(p.Close)
	c, err := p.Acquire(context.Background(), "abc12345")
	if err != nil {
		t.Fatal(err)
	}
	defer p.Release("abc12345")
	var printed bool
	_ = c.Do(context.Background(), func(term *attach.Term) error {
		printed = term.WaitFor(func(s string) bool { return strings.Contains(s, "all-printed") }, 3*time.Second)
		return nil
	})
	if !printed {
		t.Fatal("output stopped being read while cursor answers waited for the input buffer")
	}
}

// Canceling a Send while another operation (e.g. rewind) holds the operation
// lock returns promptly and never types the canceled keys afterwards.
func TestCancelWhileWaitingForOpsLock(t *testing.T) {
	p, log := newPool(t, time.Minute)
	c, err := p.Acquire(context.Background(), "abc12345")
	if err != nil {
		t.Fatal(err)
	}
	defer p.Release("abc12345")

	entered := make(chan struct{})
	release := make(chan struct{})
	doDone := make(chan error, 1)
	go func() {
		doDone <- c.Do(context.Background(), func(term *attach.Term) error {
			close(entered)
			<-release
			return nil
		})
	}()
	<-entered

	ctx, cancel := context.WithCancel(context.Background())
	sendDone := make(chan error, 1)
	go func() {
		sendDone <- c.Send(ctx, []attach.Step{{Keys: []byte("SHOULD_NEVER_BE_TYPED")}})
	}()
	time.Sleep(50 * time.Millisecond)
	start := time.Now()
	cancel()
	select {
	case err := <-sendDone:
		if !errors.Is(err, context.Canceled) {
			t.Fatalf("Send returned %v, want context.Canceled", err)
		}
		if d := time.Since(start); d > 300*time.Millisecond {
			t.Fatalf("canceled Send took %v to return", d)
		}
	case <-time.After(time.Second):
		t.Fatal("Send did not return promptly after cancel while waiting for ops lock")
	}

	close(release)
	if err := <-doDone; err != nil {
		t.Fatal(err)
	}
	// Type a marker after the lock is released and ensure the canceled keys never arrived.
	if err := c.Send(context.Background(), []attach.Step{{Keys: []byte("AFTER_MARKER")}}); err != nil {
		t.Fatal(err)
	}
	got := waitLog(t, log, "AFTER_MARKER")
	if strings.Contains(got, "SHOULD_NEVER_BE_TYPED") {
		t.Fatalf("canceled keys were typed into the terminal: %q", got)
	}
}

// When a terminal stops reading stdin so a large paste blocks, canceling ctx
// returns promptly without typing Enter and still emits pasteEnd once the
// terminal drains input.
func TestCancelBlockedPasteReturnsAndSendsPasteEnd(t *testing.T) {
	dir := t.TempDir()
	trigger := filepath.Join(dir, "go")
	log := filepath.Join(dir, "keys.log")
	p := attach.NewPool(attach.Options{
		Command: func(string) []string {
			return []string{"/bin/sh", "-c", `stty raw -echo; printf ready; while [ ! -f "$1" ]; do sleep 0.02; done; exec cat > "$2"`, "sh", trigger, log}
		},
		Quiet:        100 * time.Millisecond,
		ReadyTimeout: time.Second,
	})
	t.Cleanup(p.Close)
	c, err := p.Acquire(context.Background(), "abc12345")
	if err != nil {
		t.Fatal(err)
	}
	defer p.Release("abc12345")

	ctx, cancel := context.WithCancel(context.Background())
	sendDone := make(chan error, 1)
	go func() {
		sendDone <- c.Send(ctx, attach.SendKeys(strings.Repeat("a", 64<<10), nil, 0))
	}()
	// The child is not reading input, so the paste blocks on the PTY buffer.
	select {
	case err := <-sendDone:
		t.Fatalf("64 KB paste did not block when terminal was not reading: %v", err)
	case <-time.After(600 * time.Millisecond):
	}

	start := time.Now()
	cancel()
	select {
	case err := <-sendDone:
		if !errors.Is(err, context.Canceled) {
			t.Fatalf("Send returned %v, want context.Canceled", err)
		}
		if d := time.Since(start); d > 300*time.Millisecond {
			t.Fatalf("canceled blocked paste took %v to return", d)
		}
	case <-time.After(time.Second):
		t.Fatal("blocked paste did not return promptly after cancel")
	}

	// A later key cannot check its condition until the canceled write drains.
	nextCtx, nextCancel := context.WithTimeout(context.Background(), 100*time.Millisecond)
	defer nextCancel()
	if err := c.Do(nextCtx, func(term *attach.Term) error {
		sent, err := term.SendIf(func(attach.View) bool {
			t.Error("checked the screen while the previous write was still blocked")
			return true
		}, attach.EnterKeys()[0])
		if sent || !errors.Is(err, context.DeadlineExceeded) {
			t.Errorf("SendIf = %v, %v, want false, deadline exceeded", sent, err)
		}
		return nil
	}); err != nil {
		t.Fatal(err)
	}

	// Let the terminal start draining stdin; pasteEnd must close the bracketed paste, with no Enter.
	if err := os.WriteFile(trigger, []byte("go"), 0o600); err != nil {
		t.Fatal(err)
	}
	got := waitLog(t, log, "\x1b[201~")
	if !strings.Contains(got, "\x1b[200~") {
		t.Fatalf("log missing pasteStart: %q", got[:min(32, len(got))])
	}
	if !strings.HasSuffix(got, "\x1b[201~") {
		t.Fatalf("log does not end with pasteEnd: %q", got[max(0, len(got)-32):])
	}
	if strings.Contains(got, "\r") {
		t.Fatalf("canceled paste still sent Enter")
	}
}

func TestCanceledPasteEcho(t *testing.T) {
	t.Parallel()
	for _, busy := range []bool{false, true} {
		t.Run(fmt.Sprintf("busy=%t", busy), func(t *testing.T) {
			t.Parallel()
			dir := t.TempDir()
			log := filepath.Join(dir, "keys")
			release := filepath.Join(dir, "quiet")
			output := `sleep 0.2;printf old`
			if busy {
				output = `while [ ! -e "$2" ]; do printf '\rworking'; sleep 0.1; done; printf '\rold    '`
			}
			p := attach.NewPool(attach.Options{Command: func(string) []string {
				return []string{"/bin/sh", "-c", `stty raw -echo;printf ready;dd bs=1 count=15 of="$1" 2>/dev/null; ` + output + `; exec cat >> "$1"`, "sh", log, release}
			}})
			t.Cleanup(p.Close)
			c, err := p.Acquire(context.Background(), "test")
			if err != nil {
				t.Fatal(err)
			}
			defer p.Release("test")
			ctx, cancel := context.WithCancel(context.Background())
			defer cancel()
			done := make(chan error, 1)
			go func() {
				st := attach.SendKeys("old", nil, 0)[0]
				st.Wait = time.Minute
				done <- c.Send(ctx, []attach.Step{st})
			}()
			waitLog(t, log, "\x1b[201~")
			cancel()
			if err := <-done; !errors.Is(err, context.Canceled) {
				t.Fatal(err)
			}
			press := func() error {
				return c.Do(context.Background(), func(term *attach.Term) error {
					sent, err := term.SendIf(func(v attach.View) bool { return !strings.Contains(v.Text(), "old") }, attach.EnterKeys()[0])
					if sent {
						t.Error("typed Enter before the paste echo settled")
					}
					return err
				})
			}
			err = press()
			if busy {
				if !errors.Is(err, attach.ErrUnreliableScreen) {
					t.Fatalf("noisy screen: %v", err)
				}
				if err := os.WriteFile(release, nil, 0600); err != nil {
					t.Fatal(err)
				}
				err = press()
			}
			if err != nil {
				t.Fatal(err)
			}
			if got := waitLog(t, log, "\x1b[201~"); strings.Contains(got, "\r") {
				t.Fatalf("keys=%q", got)
			}
		})
	}
}

func TestWaitForIgnoresSuggestion(t *testing.T) {
	p := attach.NewPool(attach.Options{Command: func(string) []string {
		return []string{"/bin/sh", "-c", `stty raw -echo; printf '────────\r\n❯\302\240\033[2msuggested text\033[22m\r\n────────\033[2;3H'; exec cat >/dev/null`}
	}})
	t.Cleanup(p.Close)
	ctx := context.Background()
	c, err := p.Acquire(ctx, "demo")
	if err != nil {
		t.Fatal(err)
	}
	defer p.Release("demo")
	if !strings.Contains(strings.Join(c.View().Lines, "\n"), "suggested text") {
		t.Fatal("terminal view lost the suggestion")
	}
	if err := c.Do(ctx, func(term *attach.Term) error {
		if !term.WaitFor(func(screen string) bool {
			return strings.Contains(screen, "❯\u00a0\n────────") && !strings.Contains(screen, "suggested text")
		}, 100*time.Millisecond) {
			t.Fatal("WaitFor did not see an empty input box")
		}
		return nil
	}); err != nil {
		t.Fatal(err)
	}
}

// Send returns before its keys are redrawn, so an operation right after it
// must not start on the screen from before them.
func TestDoWaitsForKeysTypedByHand(t *testing.T) {
	p, _ := newPool(t, time.Minute)
	ctx := context.Background()
	c, err := p.Acquire(ctx, "demo")
	if err != nil {
		t.Fatal(err)
	}
	defer p.Release("demo")
	typed := time.Now()
	if err := c.Send(ctx, []attach.Step{{Keys: []byte("1")}}); err != nil {
		t.Fatal(err)
	}
	if err := c.Do(ctx, func(*attach.Term) error {
		if gap := time.Since(typed); gap < 500*time.Millisecond {
			t.Errorf("operation started %v after the key, want at least 500ms", gap)
		}
		return nil
	}); err != nil {
		t.Fatal(err)
	}
}

func TestSendIfSkipsKeys(t *testing.T) {
	p, log := newPool(t, time.Minute)
	ctx := context.Background()
	c, err := p.Acquire(ctx, "demo")
	if err != nil {
		t.Fatal(err)
	}
	defer p.Release("demo")
	if err := c.Do(ctx, func(term *attach.Term) error {
		sent, err := term.SendIf(func(v attach.View) bool {
			return strings.Contains(v.Text(), "Select model")
		}, attach.EnterKeys()[0])
		if err != nil || sent {
			t.Fatalf("SendIf = %v, %v, want false, nil", sent, err)
		}
		return term.Send(attach.RedrawKeys())
	}); err != nil {
		t.Fatal(err)
	}
	if got := waitLog(t, log, "\f"); got != "\x1b[1;1R\f" {
		t.Fatalf("keys = %q, want only the cursor reply and redraw", got)
	}
}

func TestSendIfDoesNotBlockScreenReads(t *testing.T) {
	dir := t.TempDir()
	p := attach.NewPool(attach.Options{Command: func(string) []string {
		return []string{"/bin/sh", "-c", `stty raw -echo; printf ready;
			while [ ! -f "$1/output" ]; do sleep 0.02; done
			dd if=/dev/zero bs=4096 count=32 2>/dev/null | tr '\000' ' '
			printf '\033[2J\033[Houtput drained'
			while [ ! -f "$1/input" ]; do sleep 0.02; done
			exec cat >/dev/null`, "sh", dir}
	}})
	t.Cleanup(p.Close)
	c, err := p.Acquire(context.Background(), "demo")
	if err != nil {
		t.Fatal(err)
	}
	defer p.Release("demo")
	ctx, cancel := context.WithTimeout(context.Background(), 2*time.Second)
	defer cancel()
	checked := make(chan struct{})
	done := make(chan error, 1)
	go func() {
		done <- c.Do(ctx, func(term *attach.Term) error {
			_, err := term.SendIf(func(v attach.View) bool {
				close(checked)
				return strings.Contains(v.Text(), "ready")
			}, attach.Step{Keys: bytes.Repeat([]byte{'x'}, 64<<10)})
			return err
		})
	}()
	select {
	case <-checked:
	case <-ctx.Done():
		t.Fatal("SendIf never checked the screen")
	}
	if err := os.WriteFile(filepath.Join(dir, "output"), nil, 0600); err != nil {
		t.Fatal(err)
	}
	// Read output while the child still isn't accepting input.
	drained := make(chan struct{})
	go func() {
		for ctx.Err() == nil {
			if strings.Contains(c.View().Text(), "output drained") {
				close(drained)
				return
			}
			time.Sleep(10 * time.Millisecond)
		}
	}()
	select {
	case <-drained:
	case err := <-done:
		t.Fatalf("SendIf returned %v before the child read input", err)
	case <-ctx.Done():
		t.Fatal("screen reader could not drain the output")
	}
	if err := os.WriteFile(filepath.Join(dir, "input"), nil, 0600); err != nil {
		t.Fatal(err)
	}
	if err := <-done; err != nil {
		t.Fatal(err)
	}
}

func TestCtrlCRecordedForManualAndConditionalWrites(t *testing.T) {
	p, log := newPool(t, time.Minute, fakeattach.BusyEnv(), fakeattach.InputEnv("draft"))
	ctx := context.Background()
	c, err := p.Acquire(ctx, "demo")
	if err != nil {
		t.Fatal(err)
	}
	defer p.Release("demo")
	start := time.Now()
	if err := c.Send(ctx, attach.ClearInputKeys()); err != nil {
		t.Fatal(err)
	}
	if err := c.Do(ctx, func(term *attach.Term) error {
		manual := term.LastCtrlC()
		if manual.Before(start) {
			t.Fatalf("last Ctrl+C = %v, want the manual key", manual)
		}
		if !term.WaitFor(func(s string) bool {
			return !strings.Contains(s, "esc to interrupt") && strings.Contains(s, "draft")
		}, time.Second) {
			t.Fatal("first Ctrl+C did not interrupt the turn and preserve the draft")
		}
		if sent, err := term.SendIf(func(v attach.View) bool { return strings.Contains(v.Text(), "draft") }, attach.ClearInputKeys()[0]); !sent || err != nil {
			t.Fatalf("SendIf = %v, %v", sent, err)
		}
		if !term.LastCtrlC().After(manual) {
			t.Fatal("SendIf did not record Ctrl+C")
		}
		return nil
	}); err != nil {
		t.Fatal(err)
	}
	waitLog(t, log, "\x03\x03")
	waitGone(t, c.PID(), "second Ctrl+C did not detach")
}

func TestFakeAttachAppendsPastesAndClearsOneLine(t *testing.T) {
	path := filepath.Join(t.TempDir(), "transcript.jsonl")
	if err := os.WriteFile(path, nil, 0600); err != nil {
		t.Fatal(err)
	}
	p, _ := newPool(t, time.Minute, fakeattach.TranscriptEnv(path)...)
	ctx := context.Background()
	c, err := p.Acquire(ctx, "demo")
	if err != nil {
		t.Fatal(err)
	}
	defer p.Release("demo")
	if err := c.Do(ctx, func(term *attach.Term) error {
		if err := term.Send([]attach.Step{{Keys: []byte("\x1b[200~first\x1b[201~\x1b[200~ second\nlast\x1b[201~\x15\x15")}}); err != nil {
			return err
		}
		if !term.WaitFor(func(s string) bool {
			return strings.Contains(s, "❯\u00a0first second\n\n") && !strings.Contains(s, "last")
		}, time.Second) {
			t.Fatalf("one display line should have been cleared: %q", term.Screen())
		}
		return term.Send(attach.EnterKeys())
	}); err != nil {
		t.Fatal(err)
	}
	waitLog(t, path, `"content":"first second"`)
}
