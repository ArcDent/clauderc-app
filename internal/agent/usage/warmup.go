package usage

import (
	"bytes"
	"context"
	"encoding/json"
	"errors"
	"os"
	"os/exec"
	"path/filepath"
	"slices"
	"strings"
	"syscall"
	"time"

	"clauderc/internal/agent"
	"clauderc/internal/agent/config"
	"clauderc/internal/keyfile"
	"clauderc/internal/protocol"
)

var warmupTimeout = 2 * time.Minute

const warmupRefreshInterval = 15 * time.Minute

type warmupTrigger struct {
	fiveHour, weekly bool
	reset            time.Time
	// idle allows starting a window when the periodic read found none active.
	idle bool
}

func (w warmupState) handled(reset *time.Time) bool {
	return reset != nil && w.Last != nil && !w.Last.At.Before(*reset)
}

type warmupState struct {
	protocol.Warmup
	FiveHourReset *time.Time `json:"fiveHourReset,omitempty"`
	SevenDayReset *time.Time `json:"sevenDayReset,omitempty"`
}

func (h *Handler) loadWarmup() {
	var state warmupState
	if b, err := os.ReadFile(h.opts.WarmupFile); err == nil && json.Unmarshal(b, &state) == nil {
		h.warmup = state
		if state.Last != nil {
			h.warmupChecked = state.Last.At
		}
	}
}

// saveWarmup needs h.mu; a failed phone edit leaves the previous state intact.
func (h *Handler) saveWarmup(state warmupState) error {
	if h.opts.WarmupFile == "" {
		return nil
	}
	b, err := json.Marshal(state)
	if err != nil {
		return err
	}
	if err := os.MkdirAll(filepath.Dir(h.opts.WarmupFile), 0o700); err != nil {
		return err
	}
	file, err := os.CreateTemp(filepath.Dir(h.opts.WarmupFile), ".warmup-*")
	if err != nil {
		return err
	}
	defer os.Remove(file.Name())
	if _, err = file.Write(b); err == nil {
		err = file.Chmod(0o600)
	}
	if closeErr := file.Close(); err == nil {
		err = closeErr
	}
	if err == nil {
		err = os.Rename(file.Name(), h.opts.WarmupFile)
	}
	return err
}

func (h *Handler) setWarmup(ctx context.Context, req protocol.Envelope) protocol.Envelope {
	var body protocol.WarmupSetRequest
	if json.Unmarshal(req.Body, &body) != nil {
		return agent.Fail(req, protocol.CodeInvalidParams, agent.BadRequestMessage)
	}
	if body.Weekly || body.FiveHour {
		cred, err := h.opts.Credential(ctx)
		if err != nil || (len(cred.Scopes) > 0 && !slices.Contains(cred.Scopes, "user:profile")) {
			return agent.Fail(req, protocol.CodeInvalidParams, "目标机没有登录 Claude 账号，不能预热")
		}
	}
	h.mu.Lock()
	defer h.mu.Unlock()
	next := h.warmup
	next.Weekly, next.FiveHour = body.Weekly, body.FiveHour
	if err := h.saveWarmup(next); err != nil {
		h.opts.Logger.Warn("warm-up settings could not be saved")
		return agent.Fail(req, protocol.CodeInternal, "保存设定失败，请在目标机上查看日志")
	}
	h.warmup = next
	return agent.Reply(req, next.Warmup)
}

func (h *Handler) rememberWindows(u protocol.UsageResponse) bool {
	before := h.warmup
	now := h.opts.Now()
	update := func(current **time.Time, next *protocol.UsageWindow) {
		// A phone read must leave a missed reset for the scheduler to handle.
		if next != nil && next.ResetsAt != nil && (*current == nil || now.Before(**current) || h.warmup.handled(*current)) {
			*current = next.ResetsAt
		}
	}
	update(&h.warmup.FiveHourReset, u.FiveHour)
	update(&h.warmup.SevenDayReset, u.SevenDay)
	return !sameReset(before.FiveHourReset, h.warmup.FiveHourReset) || !sameReset(before.SevenDayReset, h.warmup.SevenDayReset)
}

func sameReset(a, b *time.Time) bool {
	return a == b || a != nil && b != nil && a.Equal(*b)
}

func (h *Handler) persistWarmup() {
	if err := h.saveWarmup(h.warmup); err != nil {
		h.opts.Logger.Warn("warm-up state could not be saved")
	}
}

// Close stops the scheduler and any warm-up process group it is running.
func (h *Handler) Close() {
	h.stopWarmup()
	<-h.warmupDone
}

func (h *Handler) warmupLoop(ctx context.Context) {
	defer close(h.warmupDone)
	tick := time.NewTicker(h.opts.WarmupInterval)
	defer tick.Stop()
	for {
		select {
		case <-ctx.Done():
			return
		case <-tick.C:
			h.checkWarmup(ctx)
		}
	}
}

func (h *Handler) checkWarmup(ctx context.Context) {
	h.mu.Lock()
	if ctx.Err() != nil || !h.warmup.Weekly && !h.warmup.FiveHour {
		h.mu.Unlock()
		return
	}
	now := h.opts.Now()
	needsRefresh := func(on bool, reset *time.Time) bool {
		return on && (reset == nil || !now.Before(*reset) && h.warmup.handled(reset))
	}
	pollFive := needsRefresh(h.warmup.FiveHour, h.warmup.FiveHourReset)
	poll := (pollFive || needsRefresh(h.warmup.Weekly, h.warmup.SevenDayReset)) &&
		(h.warmupChecked.IsZero() || now.Sub(h.warmupChecked) >= warmupRefreshInterval)
	if poll {
		h.warmupChecked = now
	}
	h.mu.Unlock()
	var u protocol.UsageResponse
	if poll {
		u = h.get(ctx, true)
	}
	h.mu.Lock()
	if ctx.Err() != nil {
		h.mu.Unlock()
		return
	}
	now = h.opts.Now()
	due := func(on bool, reset *time.Time) bool {
		return on && reset != nil && now.Sub(*reset) >= time.Minute && !h.warmup.handled(reset)
	}
	trigger := warmupTrigger{
		fiveHour: due(h.warmup.FiveHour, h.warmup.FiveHourReset),
		weekly:   due(h.warmup.Weekly, h.warmup.SevenDayReset),
	}
	if trigger.fiveHour {
		trigger.reset = *h.warmup.FiveHourReset
	}
	if trigger.weekly && h.warmup.SevenDayReset.After(trigger.reset) {
		trigger.reset = *h.warmup.SevenDayReset
	}
	if poll && pollFive && h.warmup.FiveHour && !futureWindow(u.FiveHour, now) {
		trigger.fiveHour, trigger.idle, trigger.reset = true, true, now
	}
	h.mu.Unlock()
	if trigger.fiveHour || trigger.weekly {
		h.runWarmup(ctx, now, trigger)
	}
}

func futureWindow(w *protocol.UsageWindow, now time.Time) bool {
	return w != nil && w.ResetsAt != nil && w.ResetsAt.After(now)
}

func (h *Handler) warmupEnabled(trigger warmupTrigger) bool {
	h.mu.Lock()
	defer h.mu.Unlock()
	return trigger.fiveHour && h.warmup.FiveHour || trigger.weekly && h.warmup.Weekly
}

func (h *Handler) runWarmup(ctx context.Context, now time.Time, trigger warmupTrigger) {
	if ctx.Err() != nil {
		return
	}
	u := h.get(ctx, true)
	if ctx.Err() != nil || !h.warmupEnabled(trigger) {
		return
	}
	last := &protocol.WarmupResult{At: now.UTC(), Outcome: protocol.WarmupSent}
	switch {
	case !u.Available && u.Stale == "":
		last.Outcome, last.Failure = protocol.WarmupFailed, protocol.WarmupError
	case u.Stale == "" && !trigger.idle && u.FiveHour != nil && u.FiveHour.ResetsAt != nil && !u.FiveHour.ResetsAt.After(trigger.reset):
		// The endpoint still reports the old window; check again next tick.
		return
	case u.Stale == "" && futureWindow(u.FiveHour, trigger.reset) && u.FiveHour.Utilization > 0:
		last.Outcome = protocol.WarmupSkipped
	default:
		out, failure, abandoned := h.sendWarmup(ctx, trigger)
		if abandoned || ctx.Err() != nil {
			return
		}
		if failure != "" {
			last.Outcome, last.Failure = protocol.WarmupFailed, failure
		} else {
			last.FiveHourResetsAt = warmupReset(out)
			if last.FiveHourResetsAt == nil {
				u = h.get(ctx, true)
				if u.Stale == "" && u.FiveHour != nil {
					last.FiveHourResetsAt = u.FiveHour.ResetsAt
				}
			}
		}
	}
	h.mu.Lock()
	defer h.mu.Unlock()
	if ctx.Err() != nil {
		return
	}
	h.warmup.Last = last
	if u.Stale == "" {
		h.rememberWindows(u)
	}
	if last.FiveHourResetsAt != nil {
		h.warmup.FiveHourReset = last.FiveHourResetsAt
	}
	h.warmupChecked = h.opts.Now()
	// Reads started before the prompt finished must not refill the cache.
	h.generation++
	h.asked = time.Time{}
	h.persistWarmup()
	switch last.Outcome {
	case protocol.WarmupSent:
		h.opts.Logger.Info("warm-up sent")
	case protocol.WarmupSkipped:
		h.opts.Logger.Info("warm-up skipped")
	case protocol.WarmupFailed:
		h.opts.Logger.Warn("warm-up failed", "failure", last.Failure)
	}
}

// The last return value says the attempt was abandoned, not failed.
func (h *Handler) sendWarmup(ctx context.Context, trigger warmupTrigger) ([]byte, protocol.WarmupFailure, bool) {
	if ctx.Err() != nil {
		return nil, "", true
	}
	settings := map[string]json.RawMessage{}
	if h.opts.WarmupSettings != nil {
		b, err := h.opts.WarmupSettings()
		if ctx.Err() != nil || !h.warmupEnabled(trigger) {
			return nil, "", true
		}
		if err != nil || json.Unmarshal(b, &settings) != nil || settings == nil {
			return nil, protocol.WarmupError, false
		}
	}
	settings["disableAllHooks"] = json.RawMessage("true")
	b, err := json.Marshal(settings)
	if err != nil {
		return nil, protocol.WarmupError, false
	}
	if h.opts.WarmupDir == "" {
		return nil, protocol.WarmupError, false
	}
	root, err := filepath.Abs(h.opts.WarmupDir)
	if err != nil {
		return nil, protocol.WarmupError, false
	}
	path := filepath.Join(root, "settings.json")
	if ctx.Err() != nil {
		return nil, "", true
	}
	if err := keyfile.Write(path, b); err != nil {
		return nil, protocol.WarmupError, false
	}
	dir := filepath.Join(root, "cwd")
	if ctx.Err() != nil {
		return nil, "", true
	}
	if err := os.MkdirAll(dir, 0o700); err != nil {
		return nil, protocol.WarmupError, false
	}
	if entries, err := os.ReadDir(dir); err != nil || len(entries) != 0 {
		return nil, protocol.WarmupError, false
	}
	runCtx, cancel := context.WithTimeout(ctx, warmupTimeout)
	defer cancel()
	cmd := exec.CommandContext(runCtx, h.opts.ClaudePath, "-p", "--model", "haiku", "--no-session-persistence", "--tools", "", "--strict-mcp-config",
		"--setting-sources", "project,local", "--settings", path, "--output-format", "stream-json", "--verbose", "--", "你好")
	cmd.Dir, cmd.Env = dir, warmupEnviron()
	cmd.SysProcAttr = &syscall.SysProcAttr{Setpgid: true}
	cmd.Cancel = func() error { return syscall.Kill(-cmd.Process.Pid, syscall.SIGKILL) }
	cmd.WaitDelay = time.Second
	if ctx.Err() != nil || !h.warmupEnabled(trigger) {
		return nil, "", true
	}
	out, err := cmd.Output()
	// The parent may have exited while descendants still hold its pipes.
	if cmd.Process != nil {
		_ = syscall.Kill(-cmd.Process.Pid, syscall.SIGKILL)
	}
	if ctx.Err() != nil {
		return nil, "", true
	}
	if errors.Is(runCtx.Err(), context.DeadlineExceeded) {
		return nil, protocol.WarmupTimeout, false
	}
	if err != nil {
		return nil, protocol.WarmupError, false
	}
	return out, "", false
}

func warmupEnviron() []string {
	var env []string
	for _, kv := range config.Environ() {
		name, _, _ := strings.Cut(kv, "=")
		if name != "ANTHROPIC_API_KEY" && name != "ANTHROPIC_AUTH_TOKEN" && !strings.HasSuffix(name, "_BASE_URL") && !strings.HasPrefix(name, "CLAUDE_CODE_USE_") {
			env = append(env, kv)
		}
	}
	return env
}

func warmupReset(out []byte) *time.Time {
	var reset *time.Time
	for _, line := range bytes.Split(out, []byte{'\n'}) {
		var event struct {
			Type string `json:"type"`
			Info struct {
				Windows struct {
					FiveHour struct {
						ResetsAt int64 `json:"resetsAt"`
					} `json:"five_hour"`
				} `json:"unifiedWindows"`
			} `json:"rate_limit_info"`
		}
		if json.Unmarshal(line, &event) == nil && event.Type == "rate_limit_event" && event.Info.Windows.FiveHour.ResetsAt > 0 {
			t := time.Unix(event.Info.Windows.FiveHour.ResetsAt, 0).UTC()
			reset = &t
		}
	}
	return reset
}
