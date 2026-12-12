package usage

import (
	"context"
	"encoding/json"
	"fmt"
	"io"
	"log/slog"
	"net/http"
	"os"
	"os/exec"
	"path/filepath"
	"slices"
	"strconv"
	"strings"
	"sync"
	"sync/atomic"
	"syscall"
	"testing"
	"time"

	"clauderc/internal/agent"
	"clauderc/internal/agent/config"
	"clauderc/internal/protocol"
)

type warmupLog struct {
	mu sync.Mutex
	strings.Builder
}

func (l *warmupLog) Write(p []byte) (int, error) {
	l.mu.Lock()
	defer l.mu.Unlock()
	return l.Builder.Write(p)
}

func (l *warmupLog) text() string {
	l.mu.Lock()
	defer l.mu.Unlock()
	return l.Builder.String()
}

type warmupCall struct {
	Args             []string
	Cwd              string
	Settings         json.RawMessage
	Entries          int
	EnrollKeyPresent bool
	EnvNames         []string
	KeepValue        string
}

// The wrapper re-executes this test binary; no real Claude or login is used.
func TestWarmupClaudeProcess(t *testing.T) {
	dir := os.Getenv("CLAUDERC_WARMUP_FAKE")
	if dir == "" {
		return
	}
	if os.Getenv("CLAUDERC_WARMUP_CHILD") == "1" {
		if alive, err := os.OpenFile(filepath.Join(dir, "child.alive"), os.O_WRONLY|syscall.O_NONBLOCK, 0); err == nil {
			defer alive.Close()
		}
		_ = os.WriteFile(filepath.Join(dir, "child.pid"), []byte(strconv.Itoa(os.Getpid())), 0o600)
		for {
			_ = os.WriteFile(filepath.Join(dir, "heartbeat"), []byte(strconv.FormatInt(time.Now().UnixNano(), 10)), 0o600)
			time.Sleep(10 * time.Millisecond)
		}
	}
	args := os.Args
	for i, a := range args {
		if a == "--" {
			args = args[i+1:]
			break
		}
	}
	cwd, _ := os.Getwd()
	var settings []byte
	for i, arg := range args {
		if arg == "--settings" && i+1 < len(args) {
			var err error
			settings, err = os.ReadFile(args[i+1])
			if err != nil {
				os.Exit(4)
			}
		}
	}
	entries, _ := os.ReadDir(cwd)
	call := warmupCall{Args: args, Cwd: cwd, Settings: settings, Entries: len(entries), EnrollKeyPresent: os.Getenv(config.EnrollKeyEnv) != ""}
	for _, kv := range os.Environ() {
		name, _, _ := strings.Cut(kv, "=")
		call.EnvNames = append(call.EnvNames, name)
	}
	call.KeepValue = os.Getenv("CLAUDERC_WARMUP_KEEP")
	file, err := os.OpenFile(filepath.Join(dir, "calls.jsonl"), os.O_CREATE|os.O_APPEND|os.O_WRONLY, 0o600)
	if err != nil {
		os.Exit(2)
	}
	_ = json.NewEncoder(file).Encode(call)
	_ = file.Close()
	mode, _ := os.ReadFile(filepath.Join(dir, "mode"))
	if string(mode) == "wait" {
		for i := 0; i < 500; i++ {
			if _, err := os.Stat(filepath.Join(dir, "release")); err == nil {
				break
			}
			time.Sleep(10 * time.Millisecond)
		}
		mode = nil
	}
	switch string(mode) {
	case "hang", "parent-exit":
		child := exec.Command(os.Args[0], "-test.run=^TestWarmupClaudeProcess$")
		child.Env = append(os.Environ(), "CLAUDERC_WARMUP_CHILD=1")
		child.Stdout, child.Stderr = os.Stdout, os.Stderr
		if err := child.Start(); err != nil {
			os.Exit(3)
		}
		if string(mode) == "parent-exit" {
			for i := 0; i < 200; i++ {
				if b, _ := os.ReadFile(filepath.Join(dir, "heartbeat")); len(b) > 0 {
					os.Exit(0)
				}
				time.Sleep(5 * time.Millisecond)
			}
			os.Exit(3)
		}
		_ = child.Wait()
		os.Exit(3)
	case "error":
		fmt.Fprintln(os.Stderr, "person@example.com")
		os.Exit(1)
	case "no-event":
		fmt.Println(`{"type":"result","result":"你好"}`)
	default:
		fmt.Println(`{"type":"assistant","message":{"content":"你好"}}`)
		fmt.Printf("{\"type\":\"rate_limit_event\",\"rate_limit_info\":{\"unifiedWindows\":{\"five_hour\":{\"utilization\":0.31,\"resetsAt\":%s}}}}\n", os.Getenv("CLAUDERC_WARMUP_RESET"))
	}
	os.Exit(0)
}

type warmupFixture struct {
	h         *Handler
	opts      Options
	now       atomic.Int64
	hits      atomic.Int32
	expired   atomic.Bool
	loggedOut atomic.Bool
	mu        sync.Mutex
	body      string
	logs      warmupLog
	fakeDir   string
	reset     time.Time
	next      time.Time
}

func newWarmupFixture(t *testing.T, customize ...func(*Options)) *warmupFixture {
	t.Helper()
	f := &warmupFixture{fakeDir: t.TempDir()}
	start := time.Date(2026, 12, 10, 9, 0, 0, 0, time.UTC)
	f.now.Store(start.UnixNano())
	f.reset, f.next = start.Add(time.Minute), start.Add(5*time.Hour)
	f.usage(10, f.reset, start.Add(7*24*time.Hour))
	t.Setenv("CLAUDERC_WARMUP_FAKE", f.fakeDir)
	t.Setenv("GORACE", "atexit_sleep_ms=0")
	t.Setenv("CLAUDERC_WARMUP_RESET", strconv.FormatInt(f.next.Unix(), 10))
	binary, err := os.Executable()
	if err != nil {
		t.Fatal(err)
	}
	claude := filepath.Join(f.fakeDir, "claude")
	if err := os.WriteFile(claude, []byte("#!/bin/sh\nexec "+strconv.Quote(binary)+" -test.run=^TestWarmupClaudeProcess$ -- \"$@\"\n"), 0o700); err != nil {
		t.Fatal(err)
	}
	f.opts = Options{
		ClaudeDir: t.TempDir(), ClaudePath: claude,
		WarmupDir:      filepath.Join(t.TempDir(), "warmup"),
		WarmupFile:     filepath.Join(t.TempDir(), "warmup.json"),
		WarmupInterval: 10 * time.Millisecond,
		WarmupSettings: func() ([]byte, error) { return []byte(`{"disableAllHooks":false,"theme":"dark"}`), nil },
		Now:            func() time.Time { return time.Unix(0, f.now.Load()).UTC() },
		Credential: func(context.Context) (Credential, error) {
			if f.loggedOut.Load() {
				return Credential{}, ErrNoLogin
			}
			cred := Credential{AccessToken: token}
			if f.expired.Load() {
				cred.ExpiresAt = start.Add(-time.Second)
			}
			return cred, nil
		},
		Endpoint: "https://usage.test",
		HTTPClient: &http.Client{Transport: roundTripFunc(func(r *http.Request) (*http.Response, error) {
			f.hits.Add(1)
			f.mu.Lock()
			body := f.body
			f.mu.Unlock()
			return &http.Response{StatusCode: http.StatusOK, Header: make(http.Header), Body: io.NopCloser(strings.NewReader(body))}, nil
		})},
		Logger: slog.New(slog.NewTextHandler(&f.logs, nil)),
	}
	for _, change := range customize {
		change(&f.opts)
	}
	f.h = New(f.opts)
	t.Cleanup(func() { f.h.Close() })
	return f
}

func (f *warmupFixture) usage(used float64, five, week time.Time) {
	f.mu.Lock()
	defer f.mu.Unlock()
	f.body = fmt.Sprintf(`{"five_hour":{"utilization":%g,"resets_at":%q},"seven_day":{"utilization":5,"resets_at":%q}}`, used, five.Format(time.RFC3339), week.Format(time.RFC3339))
}

func warmupRequest(method protocol.Method, body string) protocol.Envelope {
	return protocol.Envelope{V: protocol.Version, Kind: protocol.KindRequest, ID: "w1", Method: method, Body: json.RawMessage(body)}
}

func (f *warmupFixture) set(t *testing.T, weekly, five bool) protocol.Warmup {
	t.Helper()
	res := f.h.Handle(context.Background(), warmupRequest(protocol.MethodWarmupSet, fmt.Sprintf(`{"weekly":%t,"fiveHour":%t}`, weekly, five)))
	if res.Error != nil {
		t.Fatalf("warmup.set: %+v", res.Error)
	}
	var got protocol.Warmup
	if err := json.Unmarshal(res.Body, &got); err != nil {
		t.Fatal(err)
	}
	if got.Weekly != weekly || got.FiveHour != five {
		t.Fatalf("set switches = %+v", got)
	}
	return got
}

func (f *warmupFixture) get(t *testing.T) protocol.Warmup {
	t.Helper()
	res := f.h.Handle(context.Background(), warmupRequest(protocol.MethodWarmupGet, `{}`))
	if res.Error != nil {
		t.Fatalf("warmup.get: %+v", res.Error)
	}
	var got protocol.Warmup
	if err := json.Unmarshal(res.Body, &got); err != nil {
		t.Fatal(err)
	}
	return got
}

func (f *warmupFixture) due(t *testing.T) *protocol.WarmupResult {
	t.Helper()
	f.now.Store(f.reset.Add(time.Minute + time.Second).UnixNano())
	return f.waitLast(t)
}

func (f *warmupFixture) waitLast(t *testing.T) *protocol.WarmupResult {
	t.Helper()
	deadline := time.Now().Add(5 * time.Second)
	for time.Now().Before(deadline) {
		if got := f.get(t).Last; got != nil && !got.At.Before(f.opts.Now()) {
			return got
		}
		time.Sleep(5 * time.Millisecond)
	}
	t.Fatal("warmup did not finish")
	return nil
}

func (f *warmupFixture) calls(t *testing.T) []warmupCall {
	t.Helper()
	raw, err := os.ReadFile(filepath.Join(f.fakeDir, "calls.jsonl"))
	if os.IsNotExist(err) {
		return nil
	}
	if err != nil {
		t.Fatal(err)
	}
	var calls []warmupCall
	for _, line := range strings.Split(strings.TrimSpace(string(raw)), "\n") {
		var call warmupCall
		if err := json.Unmarshal([]byte(line), &call); err != nil {
			t.Fatal(err)
		}
		calls = append(calls, call)
	}
	return calls
}

func TestWarmupDueWithinTwoMinutes(t *testing.T) {
	f := newWarmupFixture(t)
	f.h.Get(context.Background())
	f.set(t, false, true)
	f.usage(0, f.next, f.next.Add(7*24*time.Hour))
	last := f.due(t)
	if last.Outcome != protocol.WarmupSent || last.At.Before(f.reset) || last.At.Sub(f.reset) > 2*time.Minute {
		t.Fatalf("last = %+v", last)
	}
	if last.FiveHourResetsAt == nil || !last.FiveHourResetsAt.Equal(f.next) {
		t.Fatalf("new reset = %v", last.FiveHourResetsAt)
	}
	time.Sleep(40 * time.Millisecond)
	if calls := f.calls(t); len(calls) != 1 {
		t.Fatalf("sent %d prompts", len(calls))
	}
	f.assertFreshUsage(t)
	if !strings.Contains(f.logs.text(), "warm-up sent") {
		t.Fatal("success log missing")
	}
}

func TestWarmupSkipsWindowWithUsage(t *testing.T) {
	f := newWarmupFixture(t)
	f.h.opts.TTL = 2 * time.Minute
	f.now.Store(f.reset.Add(-time.Second).UnixNano())
	f.usage(0, f.reset, f.next.Add(7*24*time.Hour))
	f.h.Get(context.Background())
	f.set(t, false, true)
	f.usage(12, f.next, f.next.Add(7*24*time.Hour))
	last := f.due(t)
	if last.Outcome != protocol.WarmupSkipped || len(f.calls(t)) != 0 || f.hits.Load() != 2 {
		t.Fatalf("last = %+v, HTTP reads = %d", last, f.hits.Load())
	}
	if !strings.Contains(f.logs.text(), "warm-up skipped") {
		t.Fatal("skip log missing")
	}
	f.assertFreshUsage(t)
}

func TestWarmupExpiredTokenStillSends(t *testing.T) {
	f := newWarmupFixture(t)
	f.h.Get(context.Background())
	f.expired.Store(true)
	f.set(t, false, true)
	if last := f.due(t); last.Outcome != protocol.WarmupSent || len(f.calls(t)) != 1 {
		t.Fatalf("expired login: %+v", last)
	}
	if f.hits.Load() != 1 {
		t.Fatalf("expired token sent to endpoint: %d reads", f.hits.Load())
	}
}

func TestWarmupWithoutRateLimitEventReadsUsageAgain(t *testing.T) {
	f := newWarmupFixture(t)
	writeAccount(t, filepath.Join(f.fakeDir, "mode"), "no-event")
	f.h.Get(context.Background())
	f.set(t, false, true)
	f.usage(0, f.next, f.next.Add(7*24*time.Hour))
	last := f.due(t)
	if last.Outcome != protocol.WarmupSent || last.FiveHourResetsAt == nil || !last.FiveHourResetsAt.Equal(f.next) {
		t.Fatalf("last = %+v", last)
	}
	if f.hits.Load() != 3 {
		t.Fatalf("HTTP reads = %d, want initial, pre-send and fallback", f.hits.Load())
	}
}

func (f *warmupFixture) assertFreshUsage(t *testing.T) {
	t.Helper()
	hits := f.hits.Load()
	res := f.h.Handle(context.Background(), warmupRequest(protocol.MethodUsageGet, `{}`))
	if res.Error != nil || f.hits.Load() != hits+1 {
		t.Fatalf("first usage.get reused cache: %+v, reads %d -> %d", res.Error, hits, f.hits.Load())
	}
	f.h.Get(context.Background())
	if f.hits.Load() != hits+1 {
		t.Fatal("subsequent usage.get did not reuse new cache")
	}
}

func TestWarmupSleepMissedResetIsHandledOnWake(t *testing.T) {
	f := newWarmupFixture(t)
	f.h.Get(context.Background())
	f.set(t, false, true)
	wake := f.reset.Add(10 * time.Hour)
	f.next = wake.Add(5 * time.Hour)
	f.usage(0, f.next, wake.Add(7*24*time.Hour))
	t.Setenv("CLAUDERC_WARMUP_RESET", strconv.FormatInt(f.next.Unix(), 10))
	f.now.Store(wake.UnixNano())
	if last := f.waitLast(t); last.Outcome != protocol.WarmupSent || !last.At.Equal(wake) {
		t.Fatalf("last = %+v", last)
	}
	time.Sleep(40 * time.Millisecond)
	if len(f.calls(t)) != 1 {
		t.Fatal("missed reset handled more than once")
	}
}

func TestWarmupBothSwitchesDueSendOnce(t *testing.T) {
	f := newWarmupFixture(t)
	f.usage(0, f.reset, f.reset)
	f.h.Get(context.Background())
	f.set(t, true, true)
	f.usage(0, f.next, f.next.Add(7*24*time.Hour))
	if last := f.due(t); last.Outcome != protocol.WarmupSent {
		t.Fatalf("last = %+v", last)
	}
	time.Sleep(40 * time.Millisecond)
	if calls := f.calls(t); len(calls) != 1 {
		t.Fatalf("sent %d prompts for simultaneous resets", len(calls))
	}
}

func TestWarmupWeeklyReset(t *testing.T) {
	f := newWarmupFixture(t)
	f.usage(0, f.next, f.reset)
	f.h.Get(context.Background())
	f.set(t, true, false)
	if last := f.due(t); last.Outcome != protocol.WarmupSent {
		t.Fatalf("last = %+v", last)
	}
}

func TestWarmupLearnsUnknownReset(t *testing.T) {
	f := newWarmupFixture(t)
	f.set(t, false, true)
	deadline := time.Now().Add(time.Second)
	for f.hits.Load() == 0 && time.Now().Before(deadline) {
		time.Sleep(5 * time.Millisecond)
	}
	if f.hits.Load() != 1 {
		t.Fatalf("usage reads = %d", f.hits.Load())
	}
	f.usage(0, f.next, f.next.Add(7*24*time.Hour))
	if last := f.due(t); last.Outcome != protocol.WarmupSent {
		t.Fatalf("last = %+v", last)
	}
}

type manualWarmupDeadline struct{ context.Context }

// A deadline reports DeadlineExceeded through Err, not just through Cause.
func (d manualWarmupDeadline) Err() error { return context.Cause(d.Context) }

func TestWarmupTimeoutKillsProcessGroup(t *testing.T) {
	was := warmupDeadline
	expire := make(chan context.CancelCauseFunc, 1)
	warmupDeadline = func(ctx context.Context) (context.Context, context.CancelFunc) {
		run, cancel := context.WithCancelCause(ctx)
		expire <- cancel
		return manualWarmupDeadline{run}, func() { cancel(nil) }
	}
	t.Cleanup(func() { warmupDeadline = was })
	f := newWarmupFixture(t)
	path := filepath.Join(f.fakeDir, "child.alive")
	if err := syscall.Mkfifo(path, 0o600); err != nil {
		t.Fatal(err)
	}
	// NewFile lets the explicitly nonblocking FIFO use read deadlines on Darwin.
	fd, err := syscall.Open(path, os.O_RDONLY|syscall.O_NONBLOCK|syscall.O_CLOEXEC, 0)
	if err != nil {
		t.Fatal(err)
	}
	alive := os.NewFile(uintptr(fd), path)
	defer alive.Close()
	writeAccount(t, filepath.Join(f.fakeDir, "mode"), "hang")
	f.h.Get(context.Background())
	f.set(t, false, true)
	f.usage(0, f.next, f.next.Add(7*24*time.Hour))
	f.now.Store(f.reset.Add(time.Minute + time.Second).UnixNano())
	var pid int
	for deadline := time.Now().Add(5 * time.Second); ; time.Sleep(5 * time.Millisecond) {
		child, _ := os.ReadFile(filepath.Join(f.fakeDir, "child.pid"))
		beat, _ := os.ReadFile(filepath.Join(f.fakeDir, "heartbeat"))
		pid, _ = strconv.Atoi(string(child))
		if pid > 0 && len(beat) > 0 {
			break
		}
		if time.Now().After(deadline) {
			t.Fatal("fake child did not publish its pid and first heartbeat")
		}
	}
	select {
	case cancel := <-expire:
		cancel(context.DeadlineExceeded)
	default:
		t.Fatal("child started without a controllable deadline")
	}
	last := f.waitLast(t)
	if last.Outcome != protocol.WarmupFailed || last.Failure != protocol.WarmupTimeout {
		t.Fatalf("last = %+v", last)
	}
	if err := alive.SetReadDeadline(time.Now().Add(5 * time.Second)); err != nil {
		t.Fatal(err)
	}
	if _, err := alive.Read(make([]byte, 1)); err != io.EOF {
		_ = syscall.Kill(pid, syscall.SIGKILL)
		t.Fatal("timeout left a child in the process group running")
	}
	if !strings.Contains(f.logs.text(), "warm-up failed") || !strings.Contains(f.logs.text(), "failure=timeout") {
		t.Fatal("timeout log missing")
	}
	f.assertFreshUsage(t)
}

func TestWarmupFailureRecordsReason(t *testing.T) {
	for _, mode := range []string{"error", "cannot-start"} {
		t.Run(mode, func(t *testing.T) {
			f := newWarmupFixture(t)
			if mode == "cannot-start" {
				f.h.opts.ClaudePath = filepath.Join(f.fakeDir, "missing-claude")
			} else {
				writeAccount(t, filepath.Join(f.fakeDir, "mode"), mode)
			}
			f.h.Get(context.Background())
			f.set(t, false, true)
			f.usage(0, f.next, f.next.Add(7*24*time.Hour))
			last := f.due(t)
			if last.Outcome != protocol.WarmupFailed || last.Failure != protocol.WarmupError {
				t.Fatalf("last = %+v", last)
			}
			if log := f.logs.text(); !strings.Contains(log, "warm-up failed") || !strings.Contains(log, "failure=error") || strings.Contains(log, "person@example.com") {
				t.Fatalf("failure log = %s", log)
			}
			f.assertFreshUsage(t)
			time.Sleep(40 * time.Millisecond)
			if len(f.calls(t)) > 1 {
				t.Fatal("failed reset was retried")
			}
		})
	}
}

func TestWarmupRestoresSwitchesResultAndResets(t *testing.T) {
	f := newWarmupFixture(t)
	f.h.Get(context.Background())
	f.set(t, true, true)
	f.usage(0, f.next, f.next.Add(7*24*time.Hour))
	last := f.due(t)
	f.h.Close()
	info, err := os.Stat(f.opts.WarmupFile)
	if err != nil || info.Mode().Perm() != 0o600 {
		t.Fatalf("warmup file permissions: %v %v", info, err)
	}
	f.h = New(f.opts)
	got := f.get(t)
	if !got.Weekly || !got.FiveHour || got.Last == nil || !got.Last.At.Equal(last.At) || got.Last.Outcome != protocol.WarmupSent || got.Last.FiveHourResetsAt == nil || !got.Last.FiveHourResetsAt.Equal(f.next) {
		t.Fatalf("restored = %+v", got)
	}
	time.Sleep(40 * time.Millisecond)
	if len(f.calls(t)) != 1 {
		t.Fatal("restart repeated the handled reset")
	}
	// A restored next reset must work even without another phone usage.get.
	f.usage(0, f.next.Add(5*time.Hour), f.next.Add(7*24*time.Hour))
	f.now.Store(f.next.Add(time.Minute + time.Second).UnixNano())
	if next := f.waitLast(t); !next.At.After(last.At) {
		t.Fatalf("next reset was not restored: %+v", next)
	}
	if len(f.calls(t)) != 2 {
		t.Fatal("restored five-hour reset did not fire")
	}
}

func TestWarmupUnreadableFileStartsOff(t *testing.T) {
	f := newWarmupFixture(t)
	f.h.Close()
	writeAccount(t, f.opts.WarmupFile, `{"weekly":true,"fiveHour":"invalid"}`)
	f.h = New(f.opts)
	if got := f.get(t); got.Weekly || got.FiveHour || got.Last != nil {
		t.Fatalf("unreadable state = %+v", got)
	}
}

func TestWarmupCommandUsesIsolatedAccountSettings(t *testing.T) {
	t.Setenv(config.EnrollKeyEnv, "test-only-enroll-key")
	f := newWarmupFixture(t)
	f.h.Get(context.Background())
	f.set(t, false, true)
	f.usage(0, f.next, f.next.Add(7*24*time.Hour))
	f.due(t)
	calls := f.calls(t)
	if len(calls) != 1 {
		t.Fatalf("calls = %+v", calls)
	}
	call := calls[0]
	want := []string{"-p", "--model", "haiku", "--no-session-persistence", "--tools", "", "--strict-mcp-config", "--setting-sources", "project,local", "--settings", filepath.Join(f.opts.WarmupDir, "settings.json"), "--output-format", "stream-json", "--verbose", "--", "你好"}
	if !slices.Equal(call.Args, want) {
		t.Fatalf("args = %q, want %q", call.Args, want)
	}
	cwd, _ := filepath.EvalSymlinks(filepath.Join(f.opts.WarmupDir, "cwd"))
	if call.Cwd != cwd || call.Entries != 0 || call.EnrollKeyPresent {
		t.Fatalf("execution context = %+v", call)
	}
	var settings map[string]any
	if err := json.Unmarshal(call.Settings, &settings); err != nil {
		t.Fatal(err)
	}
	if settings["disableAllHooks"] != true || settings["theme"] != "dark" {
		t.Fatalf("settings = %s", call.Settings)
	}
	info, err := os.Stat(filepath.Join(f.opts.WarmupDir, "settings.json"))
	if err != nil || info.Mode().Perm() != 0o600 {
		t.Fatalf("settings permissions: %v %v", info, err)
	}
}

func TestWarmupRequiresLoginOnlyWhenEnabling(t *testing.T) {
	f := newWarmupFixture(t)
	f.set(t, true, true)
	f.loggedOut.Store(true)
	for _, body := range []string{`{"weekly":true}`, `{"fiveHour":true}`, `{"weekly":true,"only":"weekly"}`, `{"fiveHour":true,"only":"fiveHour"}`} {
		res := f.h.Handle(context.Background(), warmupRequest(protocol.MethodWarmupSet, body))
		if res.Error == nil || res.Error.Code != protocol.CodeInvalidParams || res.Error.Message != "目标机没有登录 Claude 账号，不能预热" {
			t.Fatalf("set without login = %+v", res.Error)
		}
	}
	f.set(t, false, false)
}

func TestWarmupSetSaveFailureKeepsPreviousSwitches(t *testing.T) {
	f := newWarmupFixture(t)
	if err := os.MkdirAll(f.opts.WarmupFile, 0o700); err != nil {
		t.Fatal(err)
	}
	res := f.h.Handle(context.Background(), warmupRequest(protocol.MethodWarmupSet, `{"weekly":true,"fiveHour":true}`))
	if res.Error == nil || res.Error.Code != protocol.CodeInternal || res.Error.Message != "保存设定失败，请在目标机上查看日志" {
		t.Fatalf("save failure = %+v", res.Error)
	}
	if got := f.get(t); got.Weekly || got.FiveHour {
		t.Fatalf("unsaved switches took effect: %+v", got)
	}
}

func TestWarmupSetOnly(t *testing.T) {
	f := newWarmupFixture(t)
	for _, tc := range []struct {
		body      string
		want      protocol.Warmup
		loggedOut bool
	}{
		{`{"weekly":true,"fiveHour":true,"only":""}`, protocol.Warmup{Weekly: true, FiveHour: true}, false},
		{`{"weekly":false,"fiveHour":false,"only":"fiveHour"}`, protocol.Warmup{Weekly: true}, true},
		{`{"weekly":false,"fiveHour":true,"only":"weekly"}`, protocol.Warmup{}, true},
	} {
		f.loggedOut.Store(tc.loggedOut)
		res := f.h.Handle(t.Context(), warmupRequest(protocol.MethodWarmupSet, tc.body))
		var got protocol.Warmup
		if res.Error != nil || json.Unmarshal(res.Body, &got) != nil || got != tc.want || f.get(t) != tc.want {
			t.Fatalf("set %s: %s, %v; want %+v", tc.body, res.Body, res.Error, tc.want)
		}
	}
	res := f.h.Handle(t.Context(), warmupRequest(protocol.MethodWarmupSet, `{"only":"daily"}`))
	if res.Error == nil || res.Error.Code != protocol.CodeInvalidParams || res.Error.Message != agent.BadRequestMessage {
		t.Fatalf("invalid selector: %v", res.Error)
	}
}
