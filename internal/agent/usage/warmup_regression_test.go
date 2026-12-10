package usage

import (
	"context"
	"fmt"
	"net/http"
	"os"
	"os/exec"
	"path/filepath"
	"slices"
	"strconv"
	"strings"
	"syscall"
	"testing"
	"time"

	"clauderc/internal/protocol"
)

func newManualWarmup(t *testing.T) *warmupFixture {
	t.Helper()
	return newWarmupFixture(t, func(o *Options) { o.WarmupInterval = time.Hour })
}

func (f *warmupFixture) checkDue(t *testing.T) *protocol.WarmupResult {
	t.Helper()
	f.now.Store(f.reset.Add(time.Minute + time.Second).UnixNano())
	f.h.checkWarmup(context.Background())
	return f.get(t).Last
}

func (f *warmupFixture) noFiveHour(week time.Time) {
	f.mu.Lock()
	defer f.mu.Unlock()
	f.body = fmt.Sprintf(`{"seven_day":{"utilization":0,"resets_at":%q}}`, week.Format(time.RFC3339))
}

func TestWarmupStripsSubscriptionOverrides(t *testing.T) {
	blocked := []string{"ANTHROPIC_API_KEY", "ANTHROPIC_AUTH_TOKEN", "ANTHROPIC_BASE_URL", "OTHER_BASE_URL", "CLAUDE_CODE_USE_BEDROCK", "CLAUDE_CODE_USE_VERTEX"}
	for _, name := range blocked {
		t.Setenv(name, "test-only-override")
	}
	t.Setenv("CLAUDERC_WARMUP_KEEP", "kept")
	f := newManualWarmup(t)
	f.h.Get(context.Background())
	f.set(t, false, true)
	f.usage(0, f.next, f.next.Add(7*24*time.Hour))
	if last := f.checkDue(t); last == nil || last.Outcome != protocol.WarmupSent {
		t.Fatalf("last = %+v", last)
	}
	call := f.calls(t)[0]
	for _, name := range blocked {
		if slices.Contains(call.EnvNames, name) {
			t.Errorf("subscription override inherited: %s", name)
		}
	}
	if call.KeepValue != "kept" {
		t.Fatal("unrelated environment was removed")
	}
}

func TestWarmupNoLoginDoesNotLaunch(t *testing.T) {
	f := newManualWarmup(t)
	f.h.Get(context.Background())
	f.set(t, false, true)
	f.loggedOut.Store(true)
	last := f.checkDue(t)
	if last == nil || last.Outcome != protocol.WarmupFailed || last.Failure != protocol.WarmupError || len(f.calls(t)) != 0 {
		t.Fatalf("logged-out warmup = %+v", last)
	}
}

func TestWarmupWaitsForResetDelayAndNewWindow(t *testing.T) {
	f := newManualWarmup(t)
	f.h.Get(context.Background())
	f.set(t, false, true)
	f.now.Store(f.reset.Add(time.Minute - time.Nanosecond).UnixNano())
	f.h.checkWarmup(context.Background())
	if f.hits.Load() != 1 || f.get(t).Last != nil {
		t.Fatal("warmup ran before the one-minute delay")
	}
	for _, old := range []time.Time{f.reset, f.reset.Add(-time.Second)} {
		f.usage(10, old, f.next.Add(7*24*time.Hour))
		f.now.Store(f.reset.Add(time.Minute + time.Second).UnixNano())
		f.h.checkWarmup(context.Background())
		if f.get(t).Last != nil || len(f.calls(t)) != 0 {
			t.Fatal("old window was sent or marked skipped")
		}
	}
	f.usage(0, f.next, f.next.Add(7*24*time.Hour))
	f.h.checkWarmup(context.Background())
	if last := f.get(t).Last; last == nil || last.Outcome != protocol.WarmupSent {
		t.Fatalf("new window = %+v", last)
	}
}

func TestWarmupRefreshesNextResetWithoutPhone(t *testing.T) {
	for _, weekly := range []bool{false, true} {
		t.Run(fmt.Sprintf("weekly=%t", weekly), func(t *testing.T) {
			f := newManualWarmup(t)
			f.h.opts.TTL = time.Hour
			f.usage(0, f.reset, f.reset)
			f.h.Get(context.Background())
			f.set(t, weekly, !weekly)
			f.noFiveHour(f.reset)
			writeAccount(t, filepath.Join(f.fakeDir, "mode"), "error")
			first := f.checkDue(t)
			if first == nil || first.Outcome != protocol.WarmupFailed {
				t.Fatalf("first = %+v", first)
			}
			hits := f.hits.Load()
			nextReset := first.At.Add(time.Hour)
			f.usage(0, nextReset, nextReset)
			f.now.Store(first.At.Add(15*time.Minute - time.Nanosecond).UnixNano())
			f.h.checkWarmup(context.Background())
			if f.hits.Load() != hits {
				t.Fatal("refreshed before fifteen minutes")
			}
			f.now.Store(first.At.Add(15 * time.Minute).UnixNano())
			f.h.checkWarmup(context.Background())
			if f.hits.Load() != hits+1 || !f.get(t).Last.At.Equal(first.At) {
				t.Fatal("next reset refresh ran an extra warmup")
			}
			writeAccount(t, filepath.Join(f.fakeDir, "mode"), "")
			f.usage(0, nextReset.Add(5*time.Hour), nextReset.Add(7*24*time.Hour))
			f.now.Store(nextReset.Add(time.Minute).UnixNano())
			f.h.checkWarmup(context.Background())
			if last := f.get(t).Last; last.Outcome != protocol.WarmupSent || !last.At.After(first.At) {
				t.Fatalf("next warmup = %+v", last)
			}
		})
	}
}

func TestWarmupStartsIdleFiveHourWindowOnRefresh(t *testing.T) {
	for _, missing := range []bool{true, false} {
		t.Run(fmt.Sprintf("missing=%t", missing), func(t *testing.T) {
			f := newManualWarmup(t)
			f.h.Get(context.Background())
			f.set(t, false, true)
			f.noFiveHour(f.next.Add(7 * 24 * time.Hour))
			writeAccount(t, filepath.Join(f.fakeDir, "mode"), "error")
			first := f.checkDue(t)
			if first == nil || first.Outcome != protocol.WarmupFailed {
				t.Fatalf("first = %+v", first)
			}
			if !missing {
				f.usage(20, f.reset, f.next.Add(7*24*time.Hour))
			}
			writeAccount(t, filepath.Join(f.fakeDir, "mode"), "")
			f.now.Store(first.At.Add(15 * time.Minute).UnixNano())
			f.h.checkWarmup(context.Background())
			if last := f.get(t).Last; last.Outcome != protocol.WarmupSent || !last.At.After(first.At) {
				t.Fatalf("idle warmup = %+v", last)
			}
			if len(f.calls(t)) != 2 {
				t.Fatal("idle window was not started on refresh")
			}
		})
	}
}

func TestWarmupPollsUnknownWeeklyResetEveryFifteenMinutes(t *testing.T) {
	f := newManualWarmup(t)
	f.h.opts.TTL = time.Hour
	f.mu.Lock()
	f.body = `{"seven_day":{"utilization":0}}`
	f.mu.Unlock()
	f.set(t, true, false)
	f.h.checkWarmup(context.Background())
	first := f.opts.Now()
	if f.hits.Load() != 1 || f.get(t).Last != nil {
		t.Fatal("unknown weekly reset should only read usage")
	}
	f.now.Store(first.Add(15*time.Minute - time.Nanosecond).UnixNano())
	f.h.checkWarmup(context.Background())
	if f.hits.Load() != 1 {
		t.Fatal("unknown reset polled too early")
	}
	f.noFiveHour(first.Add(time.Hour))
	f.now.Store(first.Add(15 * time.Minute).UnixNano())
	f.h.checkWarmup(context.Background())
	if f.hits.Load() != 2 || f.get(t).Last != nil {
		t.Fatal("unknown weekly reset was not refreshed without sending")
	}
}

func TestWarmupPhoneReadPreservesPendingReset(t *testing.T) {
	f := newManualWarmup(t)
	f.usage(0, f.reset, f.reset)
	f.h.Get(context.Background())
	f.set(t, true, true)
	f.usage(0, f.next, f.next.Add(7*24*time.Hour))
	f.now.Store(f.reset.Add(30 * time.Second).UnixNano())
	f.h.Get(context.Background())
	if last := f.checkDue(t); last == nil || last.Outcome != protocol.WarmupSent {
		t.Fatalf("phone read erased pending reset: %+v", last)
	}
}

func TestWarmupTurningOffBeforeLaunchAbandons(t *testing.T) {
	for _, stage := range []string{"usage", "settings"} {
		t.Run(stage, func(t *testing.T) {
			f := newManualWarmup(t)
			f.h.Get(context.Background())
			f.set(t, true, true)
			f.usage(0, f.next, f.next.Add(7*24*time.Hour))
			entered, release := make(chan struct{}), make(chan struct{})
			if stage == "usage" {
				transport := f.h.opts.HTTPClient.Transport
				f.h.opts.HTTPClient.Transport = roundTripFunc(func(r *http.Request) (*http.Response, error) {
					close(entered)
					<-release
					return transport.RoundTrip(r)
				})
			} else {
				f.h.opts.WarmupSettings = func() ([]byte, error) { close(entered); <-release; return []byte(`{}`), nil }
			}
			f.now.Store(f.reset.Add(time.Minute + time.Second).UnixNano())
			done := make(chan struct{})
			go func() { defer close(done); f.h.checkWarmup(context.Background()) }()
			<-entered
			// Weekly stays enabled, but only the five-hour switch triggered this attempt.
			f.set(t, true, false)
			close(release)
			<-done
			if f.get(t).Last != nil || len(f.calls(t)) != 0 {
				t.Fatal("disabled trigger was sent or recorded")
			}
		})
	}
}

func TestWarmupCloseAbandonsWithoutResultOrSave(t *testing.T) {
	for _, stage := range []string{"usage", "settings", "running"} {
		t.Run(stage, func(t *testing.T) {
			f := newWarmupFixture(t)
			f.h.Get(context.Background())
			entered := make(chan struct{})
			if stage == "usage" {
				f.h.opts.HTTPClient.Transport = roundTripFunc(func(r *http.Request) (*http.Response, error) {
					close(entered)
					<-r.Context().Done()
					return nil, r.Context().Err()
				})
			} else if stage == "settings" {
				release := make(chan struct{})
				f.h.opts.WarmupSettings = func() ([]byte, error) { close(entered); <-release; return []byte(`{}`), nil }
				go func() { <-entered; f.h.stopWarmup(); close(release) }()
			} else {
				writeAccount(t, filepath.Join(f.fakeDir, "mode"), "hang")
			}
			f.set(t, false, true)
			before, err := os.ReadFile(f.opts.WarmupFile)
			if err != nil {
				t.Fatal(err)
			}
			f.usage(0, f.next, f.opts.Now().Add(7*24*time.Hour))
			f.now.Store(f.reset.Add(time.Minute + time.Second).UnixNano())
			if stage == "running" {
				deadline := time.Now().Add(5 * time.Second)
				for time.Now().Before(deadline) {
					if b, _ := os.ReadFile(filepath.Join(f.fakeDir, "heartbeat")); len(b) > 0 {
						close(entered)
						break
					}
					time.Sleep(5 * time.Millisecond)
				}
			}
			select {
			case <-entered:
			case <-time.After(5 * time.Second):
				t.Fatal("warmup did not reach close point")
			}
			f.h.Close()
			after, err := os.ReadFile(f.opts.WarmupFile)
			if err != nil {
				t.Fatal(err)
			}
			if f.get(t).Last != nil || string(before) != string(after) || strings.Contains(f.logs.text(), "warm-up failed") {
				t.Fatalf("shutdown recorded warmup: %s", f.logs.text())
			}
			if stage != "running" && len(f.calls(t)) != 0 {
				t.Fatal("shutdown launched Claude")
			}
		})
	}
}

func (f *warmupFixture) assertChildStopped(t *testing.T) {
	t.Helper()
	pidBytes, err := os.ReadFile(filepath.Join(f.fakeDir, "child.pid"))
	if err != nil {
		t.Fatal(err)
	}
	pid, _ := strconv.Atoi(string(pidBytes))
	before, err := os.ReadFile(filepath.Join(f.fakeDir, "heartbeat"))
	if err != nil {
		t.Fatal(err)
	}
	time.Sleep(60 * time.Millisecond)
	after, _ := os.ReadFile(filepath.Join(f.fakeDir, "heartbeat"))
	if string(before) != string(after) {
		_ = syscall.Kill(pid, syscall.SIGKILL)
		t.Fatal("child survived after the main process exited")
	}
}

func TestWarmupExitedParentStillKillsDescendants(t *testing.T) {
	was := warmupTimeout
	warmupTimeout = 500 * time.Millisecond
	t.Cleanup(func() { warmupTimeout = was })
	f := newManualWarmup(t)
	writeAccount(t, filepath.Join(f.fakeDir, "mode"), "parent-exit")
	f.h.Get(context.Background())
	f.set(t, false, true)
	f.usage(0, f.next, f.next.Add(7*24*time.Hour))
	last := f.checkDue(t)
	f.assertChildStopped(t)
	if last == nil || last.Outcome != protocol.WarmupFailed || last.Failure != protocol.WarmupTimeout {
		t.Fatalf("last = %+v", last)
	}
}

func TestWarmupRelativeDirUsesAbsolutePaths(t *testing.T) {
	f := newManualWarmup(t)
	cwd, err := os.Getwd()
	if err != nil {
		t.Fatal(err)
	}
	relative, err := filepath.Rel(cwd, f.opts.WarmupDir)
	if err != nil {
		t.Fatal(err)
	}
	f.h.opts.WarmupDir = relative
	f.h.Get(context.Background())
	f.set(t, false, true)
	f.usage(0, f.next, f.next.Add(7*24*time.Hour))
	if last := f.checkDue(t); last == nil || last.Outcome != protocol.WarmupSent {
		t.Fatalf("relative dir warmup = %+v", last)
	}
	call := f.calls(t)[0]
	for i, arg := range call.Args {
		if arg == "--settings" && !filepath.IsAbs(call.Args[i+1]) {
			t.Fatal("settings path is relative")
		}
	}
	if !filepath.IsAbs(call.Cwd) {
		t.Fatal("working directory is relative")
	}
}

func TestWarmupSettingsReplaceSymlinkSafely(t *testing.T) {
	f := newManualWarmup(t)
	target := filepath.Join(t.TempDir(), "unrelated.json")
	writeAccount(t, target, `{"untouched":true}`)
	if err := os.Chmod(target, 0o644); err != nil {
		t.Fatal(err)
	}
	path := filepath.Join(f.opts.WarmupDir, "settings.json")
	if err := os.MkdirAll(f.opts.WarmupDir, 0o700); err != nil {
		t.Fatal(err)
	}
	if err := os.Symlink(target, path); err != nil {
		t.Fatal(err)
	}
	f.h.Get(context.Background())
	f.set(t, false, true)
	f.usage(0, f.next, f.next.Add(7*24*time.Hour))
	if last := f.checkDue(t); last == nil || last.Outcome != protocol.WarmupSent {
		t.Fatalf("last = %+v", last)
	}
	if b, _ := os.ReadFile(target); string(b) != `{"untouched":true}` {
		t.Fatal("settings symlink target was overwritten")
	}
	info, err := os.Lstat(path)
	if err != nil || !info.Mode().IsRegular() || info.Mode().Perm() != 0o600 {
		t.Fatalf("settings copy is not a private regular file: %v %v", info, err)
	}
}

func TestWarmupIdleNeedsFreshUsage(t *testing.T) {
	for _, failAt := range []int{1, 2} {
		t.Run(fmt.Sprintf("read=%d", failAt), func(t *testing.T) {
			f := newManualWarmup(t)
			f.noFiveHour(f.next)
			f.set(t, false, true)
			transport := f.h.opts.HTTPClient.Transport
			f.h.opts.HTTPClient.Transport = roundTripFunc(func(r *http.Request) (*http.Response, error) {
				if int(f.hits.Load())+1 == failAt {
					return nil, fmt.Errorf("usage unavailable")
				}
				return transport.RoundTrip(r)
			})
			f.h.checkWarmup(t.Context())
			if f.get(t).Last != nil || len(f.calls(t)) != 0 {
				t.Fatal("unreadable usage was taken as an idle window")
			}
		})
	}
}

func TestWarmupFirstPollJustAfterReset(t *testing.T) {
	f := newManualWarmup(t)
	f.set(t, false, true)
	f.now.Store(f.reset.Add(time.Minute - time.Nanosecond).UnixNano())
	f.h.checkWarmup(t.Context())
	if f.hits.Load() != 1 || f.get(t).Last != nil || len(f.calls(t)) != 0 {
		t.Fatal("first poll bypassed the reset delay")
	}
	f.usage(0, f.next, f.next.Add(7*24*time.Hour))
	f.now.Store(f.reset.Add(time.Minute).UnixNano())
	f.h.checkWarmup(t.Context())
	f.h.checkWarmup(t.Context())
	if last := f.get(t).Last; last == nil || last.Outcome != protocol.WarmupSent || len(f.calls(t)) != 1 {
		t.Fatalf("after reset delay: %+v", last)
	}
}

func TestWarmupOldResetStopsRetrying(t *testing.T) {
	f := newManualWarmup(t)
	f.h.Get(t.Context())
	f.set(t, false, true)
	writeAccount(t, filepath.Join(f.fakeDir, "mode"), "no-event")
	f.now.Store(f.reset.Add(5*time.Minute - time.Second).UnixNano())
	f.h.checkWarmup(t.Context())
	if last := f.get(t).Last; last != nil || len(f.calls(t)) != 0 {
		t.Fatalf("sent before five minutes: %+v", last)
	}
	sentAt := f.reset.Add(5 * time.Minute)
	f.now.Store(sentAt.UnixNano())
	f.h.checkWarmup(t.Context())
	if last := f.get(t).Last; last == nil || last.Outcome != protocol.WarmupSent || len(f.calls(t)) != 1 {
		t.Fatalf("old reset blocked warmup: %+v", last)
	}
	hits := f.hits.Load()
	f.now.Store(sentAt.Add(30 * time.Second).UnixNano())
	f.h.checkWarmup(t.Context())
	if f.hits.Load() != hits {
		t.Fatal("handled reset still forces a preflight every tick")
	}
	f.now.Store(sentAt.Add(warmupRefreshInterval).UnixNano())
	f.h.checkWarmup(t.Context())
	if f.hits.Load() != hits+1 || len(f.calls(t)) != 1 {
		t.Fatal("periodic refresh retriggered the same reset")
	}
}

func TestWarmupAccountOwnsPendingResets(t *testing.T) {
	for _, legacy := range []bool{false, true} {
		t.Run(fmt.Sprintf("legacy=%t", legacy), func(t *testing.T) {
			f := newManualWarmup(t)
			path := filepath.Join(f.opts.ClaudeDir, ".claude.json")
			if !legacy {
				writeAccount(t, path, `{"oauthAccount":{"accountUuid":"first"}}`)
			}
			f.usage(0, f.reset, f.reset)
			f.h.Get(t.Context())
			f.set(t, true, true)
			f.h.Close()
			f.h = New(f.opts)
			writeAccount(t, path, `{"oauthAccount":{"accountUuid":"second"}}`)
			week := f.next.Add(7 * 24 * time.Hour)
			f.usage(0, f.next, week)
			if legacy {
				f.now.Store(f.reset.Add(30 * time.Second).UnixNano())
				f.h.Get(t.Context())
			}
			last := f.checkDue(t)
			if legacy {
				if last == nil || last.Outcome != protocol.WarmupSent || len(f.calls(t)) != 1 {
					t.Fatalf("reset from legacy file lost: %+v", last)
				}
			} else if last != nil || len(f.calls(t)) != 0 {
				t.Fatalf("new account ran previous account's warmup: %+v", last)
			}
			f.h.Close()
			f.h = New(f.opts)
			w := f.h.warmup
			if w.Account != "second" || !sameReset(w.FiveHourReset, &f.next) || !sameReset(w.SevenDayReset, &week) {
				t.Fatalf("new account and resets not persisted: %+v", w)
			}
		})
	}
}

func TestWarmupAllEnvironmentFiltered(t *testing.T) {
	const marker = "WARMUP_TEST_BASE_URL"
	if os.Getenv(marker) == "filtered" {
		if env := warmupEnviron(); env == nil || len(env) != 0 {
			t.Fatalf("filtered environment = %#v, want non-nil empty slice", env)
		}
		return
	}
	cmd := exec.Command(os.Args[0], "-test.run=^TestWarmupAllEnvironmentFiltered$")
	cmd.Env = []string{marker + "=filtered"}
	if out, err := cmd.CombinedOutput(); err != nil {
		t.Fatalf("isolated environment: %s: %v", out, err)
	}
}

func TestWarmupSwitchAtProcessStart(t *testing.T) {
	f := newManualWarmup(t)
	trigger := warmupTrigger{fiveHour: true}
	for _, off := range []bool{true, false} {
		f.set(t, false, true)
		if !f.h.warmupEnabled(trigger) {
			t.Fatal("preflight did not pass")
		}
		cmd := exec.Command(f.opts.ClaudePath, "-p")
		cmd.Env = []string{"CLAUDERC_WARMUP_FAKE=" + f.fakeDir}
		if off {
			f.set(t, false, false)
		}
		allowed, err := f.h.startWarmup(t.Context(), trigger, func() error {
			if f.h.mu.TryLock() {
				f.h.mu.Unlock()
				t.Fatal("switch can change between the final check and Start")
			}
			return cmd.Start()
		})
		if allowed == off || err != nil {
			t.Fatalf("off=%t: allowed=%t, err=%v", off, allowed, err)
		}
		if off {
			if cmd.Process != nil || len(f.calls(t)) != 0 {
				t.Fatal("disabled warmup started")
			}
		} else if err := cmd.Wait(); err != nil || len(f.calls(t)) != 1 {
			t.Fatalf("enabled warmup did not run: %v", err)
		}
	}
}

func (f *warmupFixture) state() warmupState {
	f.h.mu.Lock()
	defer f.h.mu.Unlock()
	return f.h.warmup
}

func TestWarmupNewAccountWhenUsageUnreadable(t *testing.T) {
	for _, mode := range []string{"expired token", "unreadable login"} {
		t.Run(mode, func(t *testing.T) {
			f := newManualWarmup(t)
			path := filepath.Join(f.opts.ClaudeDir, ".claude.json")
			writeAccount(t, path, `{"oauthAccount":{"accountUuid":"first"}}`)
			f.h.Get(t.Context())
			f.set(t, false, true)
			writeAccount(t, path, `{"oauthAccount":{"accountUuid":"second"}}`)
			if mode == "expired token" {
				f.expired.Store(true)
			} else {
				f.h.opts.Credential = func(context.Context) (Credential, error) { return Credential{}, fmt.Errorf("login unreadable") }
			}
			if last := f.checkDue(t); last != nil || len(f.calls(t)) != 0 {
				t.Fatalf("previous account's reset ran on the new login: %+v", last)
			}
			if w := f.state(); w.Account != "second" || w.FiveHourReset != nil || w.SevenDayReset != nil {
				t.Fatalf("failed read did not record the new account: %+v", w)
			}
		})
	}
}

func TestWarmupLegacyRecordChecksAccountAtLaunch(t *testing.T) {
	f := newManualWarmup(t)
	f.h.Get(t.Context())
	f.set(t, false, true)
	path := filepath.Join(f.opts.ClaudeDir, ".claude.json")
	writeAccount(t, path, `{"oauthAccount":{"accountUuid":"first"}}`)
	f.usage(0, f.next, f.next.Add(7*24*time.Hour))
	settings := f.h.opts.WarmupSettings
	f.h.opts.WarmupSettings = func() ([]byte, error) {
		// The login switches while the warmup settings are prepared.
		writeAccount(t, path, `{"oauthAccount":{"accountUuid":"second"}}`)
		f.now.Store(f.reset.Add(3 * time.Minute).UnixNano())
		f.h.Get(context.Background())
		return settings()
	}
	if last := f.checkDue(t); last != nil || len(f.calls(t)) != 0 {
		t.Fatalf("warmup launched on the switched login: %+v", last)
	}
}

func TestWarmupReadOvertakenByWarmupKeepsAccount(t *testing.T) {
	f := newManualWarmup(t)
	path := filepath.Join(f.opts.ClaudeDir, ".claude.json")
	writeAccount(t, path, `{"oauthAccount":{"accountUuid":"first"}}`)
	f.h.Get(t.Context())
	f.set(t, false, true)
	f.usage(0, f.next, f.next.Add(7*24*time.Hour))
	writeAccount(t, filepath.Join(f.fakeDir, "mode"), "wait")
	f.now.Store(f.reset.Add(time.Minute + time.Second).UnixNano())
	done := make(chan struct{})
	go func() {
		defer close(done)
		f.h.checkWarmup(context.Background())
	}()
	for deadline := time.Now().Add(5 * time.Second); len(f.calls(t)) == 0; time.Sleep(5 * time.Millisecond) {
		if time.Now().After(deadline) {
			t.Fatal("warmup did not start")
		}
	}
	// A phone read for the new login is still in flight when the warmup finishes.
	writeAccount(t, path, `{"oauthAccount":{"accountUuid":"second"}}`)
	gate, asked := make(chan struct{}), make(chan struct{})
	transport := f.h.opts.HTTPClient.Transport
	f.h.opts.HTTPClient.Transport = roundTripFunc(func(r *http.Request) (*http.Response, error) {
		close(asked)
		<-gate
		return transport.RoundTrip(r)
	})
	f.now.Store(f.reset.Add(3 * time.Minute).UnixNano())
	read := make(chan struct{})
	go func() {
		defer close(read)
		f.h.Get(context.Background())
	}()
	<-asked
	writeAccount(t, filepath.Join(f.fakeDir, "release"), "")
	<-done
	close(gate)
	<-read
	if w := f.state(); w.Account != "second" || w.Last != nil {
		t.Fatalf("overtaken read lost the new account: %+v", w)
	}
}

func TestWarmupWindowEndsDuringPreflight(t *testing.T) {
	f := newManualWarmup(t)
	end := f.reset.Add(time.Hour)
	f.usage(10, end, f.reset)
	f.h.Get(t.Context())
	f.set(t, true, false)
	transport := f.h.opts.HTTPClient.Transport
	f.h.opts.HTTPClient.Transport = roundTripFunc(func(r *http.Request) (*http.Response, error) {
		f.now.Store(end.Add(2 * time.Second).UnixNano())
		return transport.RoundTrip(r)
	})
	f.now.Store(end.Add(-2 * time.Second).UnixNano())
	f.h.checkWarmup(t.Context())
	if last := f.get(t).Last; last == nil || last.Outcome != protocol.WarmupSent || len(f.calls(t)) != 1 {
		t.Fatalf("window that ended during the preflight was taken as active: %+v", last)
	}
}

func TestWarmupNewAccountIgnoresPreviousResult(t *testing.T) {
	f := newManualWarmup(t)
	path := filepath.Join(f.opts.ClaudeDir, ".claude.json")
	writeAccount(t, path, `{"oauthAccount":{"accountUuid":"first"}}`)
	f.h.Get(t.Context())
	f.set(t, false, true)
	f.usage(0, f.next, f.next.Add(7*24*time.Hour))
	first := f.checkDue(t)
	if first == nil || first.Outcome != protocol.WarmupSent {
		t.Fatalf("first account: %+v", first)
	}
	// The second account's window ended before that warmup, and the endpoint still reports it.
	writeAccount(t, path, `{"oauthAccount":{"accountUuid":"second"}}`)
	ended := f.reset.Add(-30 * time.Minute)
	f.usage(10, ended, ended.Add(7*24*time.Hour))
	f.now.Store(first.At.Add(2 * time.Minute).UnixNano())
	f.h.Get(t.Context())
	if last := f.get(t).Last; last != nil {
		t.Fatalf("previous account's result still shown: %+v", last)
	}
	f.h.checkWarmup(t.Context())
	if last := f.get(t).Last; last == nil || last.Outcome != protocol.WarmupSent || len(f.calls(t)) != 2 {
		t.Fatalf("new account's ended window was taken as handled: %+v", last)
	}
}

func TestWarmupAccountSwitchDuringRun(t *testing.T) {
	f := newManualWarmup(t)
	path := filepath.Join(f.opts.ClaudeDir, ".claude.json")
	writeAccount(t, path, `{"oauthAccount":{"accountUuid":"first"}}`)
	f.h.Get(t.Context())
	f.set(t, false, true)
	f.usage(0, f.next, f.next.Add(7*24*time.Hour))
	writeAccount(t, filepath.Join(f.fakeDir, "mode"), "wait")
	f.now.Store(f.reset.Add(time.Minute + time.Second).UnixNano())
	done := make(chan struct{})
	go func() {
		defer close(done)
		f.h.checkWarmup(context.Background())
	}()
	for deadline := time.Now().Add(5 * time.Second); len(f.calls(t)) == 0; time.Sleep(5 * time.Millisecond) {
		if time.Now().After(deadline) {
			t.Fatal("warmup did not start")
		}
	}
	writeAccount(t, path, `{"oauthAccount":{"accountUuid":"second"}}`)
	later := f.next.Add(time.Hour)
	f.usage(0, later, later.Add(7*24*time.Hour))
	f.now.Store(f.reset.Add(3 * time.Minute).UnixNano())
	f.h.Get(t.Context())
	writeAccount(t, filepath.Join(f.fakeDir, "release"), "")
	<-done
	if w := f.state(); w.Account != "second" || w.Last != nil || !sameReset(w.FiveHourReset, &later) {
		t.Fatalf("finished warmup wrote back the previous account: %+v", w)
	}
}

func TestWarmupWeeklyAfterFiveHourWindowEnded(t *testing.T) {
	f := newManualWarmup(t)
	f.usage(10, f.reset.Add(30*time.Second), f.reset)
	f.h.Get(t.Context())
	f.set(t, true, false)
	// The machine slept through the weekly reset and the five-hour window that ended just after it.
	f.now.Store(f.reset.Add(6 * time.Hour).UnixNano())
	f.h.checkWarmup(t.Context())
	if last := f.get(t).Last; last == nil || last.Outcome != protocol.WarmupSent || len(f.calls(t)) != 1 {
		t.Fatalf("ended five-hour window was taken as active: %+v", last)
	}
}

func TestWarmupFailedPollKeepsDueReset(t *testing.T) {
	f := newManualWarmup(t)
	f.noFiveHour(f.reset)
	f.h.Get(t.Context())
	f.set(t, true, true)
	f.expired.Store(true)
	if last := f.checkDue(t); last == nil || last.Outcome != protocol.WarmupSent || len(f.calls(t)) != 1 {
		t.Fatalf("due weekly warmup waited for a readable poll: %+v", last)
	}
}

func TestWarmupDueResetNotMergedIntoIdle(t *testing.T) {
	f := newManualWarmup(t)
	f.noFiveHour(f.reset)
	f.h.Get(t.Context())
	f.set(t, true, true)
	transport := f.h.opts.HTTPClient.Transport
	f.h.opts.HTTPClient.Transport = roundTripFunc(func(r *http.Request) (*http.Response, error) {
		if f.hits.Load() == 2 {
			return nil, fmt.Errorf("usage unavailable")
		}
		return transport.RoundTrip(r)
	})
	if last := f.checkDue(t); last == nil || last.Outcome != protocol.WarmupSent || len(f.calls(t)) != 1 {
		t.Fatalf("failed preflight dropped the due weekly warmup: %+v", last)
	}
}
