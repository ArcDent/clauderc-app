package protocol

import "time"

// SessionState is the displayed state of a background session (design D5).
type SessionState string

const (
	StateWorking SessionState = "working"
	StateIdle    SessionState = "idle"
	StatePending SessionState = "pending"
	StateStopped SessionState = "stopped"
)

// ProfileKind tells how a launch profile was identified (design D5).
type ProfileKind string

const (
	// ProfileDefault: launched without --settings.
	ProfileDefault ProfileKind = "default"
	// ProfileEndpoint: launched with --settings pointing at an API host.
	ProfileEndpoint ProfileKind = "endpoint"
	// ProfileOther: launch flags missing or unreadable; cannot create sessions.
	ProfileOther ProfileKind = "other"
)

// Profile is one launch profile group on a machine. Profiles seen only in
// past job records are listed too, unless they were forgotten.
type Profile struct {
	// ID is stable per machine: "default", "other", or for ProfileEndpoint
	// the ANTHROPIC_BASE_URL host itself.
	ID   string      `json:"id"`
	Kind ProfileKind `json:"kind"`
	// Models is what a new session in this profile starts with, taken from
	// the profile's most recent session; tiers without a value are left
	// out, and so is the whole field when there is none. Model names are
	// not credentials.
	Models map[ModelTier]string `json:"models,omitempty"`
}

// Session is one background session.
type Session struct {
	ID    string       `json:"id"`
	Name  string       `json:"name"`
	Cwd   string       `json:"cwd"`
	State SessionState `json:"state"`
	// ProfileID references Profile.ID.
	ProfileID    string    `json:"profileId"`
	LastActiveAt time.Time `json:"lastActiveAt"`
	// Context is how full the context window was after the last reply;
	// absent before the first reply.
	Context *SessionContext `json:"context,omitempty"`
	// JobState is Claude Code's own reading of the session, as its agent
	// view shows it, passed through: working, blocked, done or failed.
	// Blocked with State not pending means the session asked the user for
	// a reply (a "needs input:" line). Absent when claude reports none.
	JobState string `json:"jobState,omitempty"`
	// Detail is the one-line progress Claude Code keeps beside JobState,
	// e.g. the question of a session that needs a reply; absent when none.
	Detail string `json:"detail,omitempty"`
	// Agents are the subagents of a running session that still run, in
	// the order they were started; absent when none.
	Agents []Subagent `json:"agents,omitempty"`
	// Dir is the directory the session is listed under: for a session in a
	// git worktree the checkout the worktree was made from, else Cwd.
	// Older agents leave it out; use Cwd then.
	Dir string `json:"dir,omitempty"`
	// Branch is the git branch of the session's last transcript entry, or
	// the worktree's branch until the transcript is read; absent outside a
	// git repository.
	Branch string `json:"branch,omitempty"`
	// Worktree is set while the session works in a git worktree.
	Worktree *SessionWorktree `json:"worktree,omitempty"`
	// ForkOf is the short id of the session this one was forked from with
	// /fork; absent for a session that is not a fork.
	ForkOf string `json:"forkOf,omitempty"`
	// Cache is the session's prompt cache with Anthropic; absent when its
	// transcript shows no cache write, e.g. on a route that only reads.
	Cache *SessionCache `json:"cache,omitempty"`
}

// SessionWorktree is the git worktree a session works in.
type SessionWorktree struct {
	// Name is the worktree's directory name under .claude/worktrees.
	Name string `json:"name"`
	// Path is the worktree's absolute path; git methods take it as cwd.
	Path string `json:"path"`
}

// SessionContext is the context window use of a session.
type SessionContext struct {
	// UsedTokens is the prompt size of the last reply: input plus cache
	// reads and writes.
	UsedTokens int `json:"usedTokens"`
	// WindowTokens is the model's context window.
	WindowTokens int `json:"windowTokens"`
}

// CacheTTL is Claude Code's promptCacheRequested value.
type CacheTTL string

const (
	CacheTTL1h CacheTTL = "1h"
	CacheTTL5m CacheTTL = "5m"
)

// SessionCache is the session's prompt cache and keep-alive state.
type SessionCache struct {
	// ExpiresAt is the later of the session's last request and the agent's
	// last keep-alive, plus TTL; the phone counts down to it.
	ExpiresAt time.Time `json:"expiresAt"`
	// TTL is the prompt cache's lifetime.
	TTL CacheTTL `json:"ttl"`
	// KeepAlive is the agent's keep-alive state for this session; absent
	// when keep-alive has never been enabled.
	KeepAlive *KeepAlive `json:"keepAlive,omitempty"`
}

// KeepAliveMode is how long keep-alive stays on.
type KeepAliveMode string

const (
	KeepAliveOff    KeepAliveMode = "off"
	KeepAlive1h     KeepAliveMode = "1h"
	KeepAlive3h     KeepAliveMode = "3h"
	KeepAlive8h     KeepAliveMode = "8h"
	KeepAliveAlways KeepAliveMode = "always"
)

// KeepAlive is a session's keep-alive setting and latest attempt.
type KeepAlive struct {
	// Mode is how long keep-alive stays on, or off.
	Mode KeepAliveMode `json:"mode"`
	// LeadMinutes is how many minutes before ExpiresAt to send, 1 to 50.
	LeadMinutes int `json:"leadMinutes"`
	// Until is when a timed mode turns off; absent for always and off.
	Until *time.Time `json:"until,omitempty"`
	// Last is the latest scheduled attempt; absent before the first.
	Last *KeepAliveAttempt `json:"last,omitempty"`
	// Ended is why the agent turned keep-alive off; only set with off,
	// and absent when the phone turned it off.
	Ended KeepAliveEnd `json:"ended,omitempty"`
}

// KeepAliveAttempt is the result of a scheduled keep-alive.
type KeepAliveAttempt struct {
	// At is when the scheduled keep-alive was attempted.
	At time.Time `json:"at"`
	// Skipped is why no keep-alive was sent; absent when sent.
	Skipped KeepAliveSkip `json:"skipped,omitempty"`
}

// KeepAliveSkip is why a scheduled keep-alive was not sent.
type KeepAliveSkip string

const (
	KeepAliveSkipInput   KeepAliveSkip = "input"   // the session's input box on the computer has text
	KeepAliveSkipBlocked KeepAliveSkip = "blocked" // a pending confirmation or dialog blocks the screen
	// KeepAliveSkipUsage: 5-hour usage exceeds 90%; keep-alive stays on
	// and the next attempt is scheduled after a new session reply.
	KeepAliveSkipUsage KeepAliveSkip = "usage"
	// KeepAliveSkipFailed: no /btw reply appeared, or closing it did not
	// return the screen to an empty input box.
	KeepAliveSkipFailed KeepAliveSkip = "failed"
)

// KeepAliveEnd is why the agent turned keep-alive off.
type KeepAliveEnd string

const (
	KeepAliveEndTimeUp  KeepAliveEnd = "timeUp"  // Until was reached
	KeepAliveEndStopped KeepAliveEnd = "stopped" // the session stopped
	KeepAliveEndLimit   KeepAliveEnd = "limit"   // the session is stuck on a usage limit
)

// SessionsSubscribeRequest asks for the session list and its changes.
type SessionsSubscribeRequest struct {
	// Background marks a phone that is not on screen and only watches for
	// sessions that start or stop waiting for the user: it gets
	// sessions.changed for those alone, and while every subscriber is one
	// the agent reads the list less often.
	Background bool `json:"background,omitempty"`
}

// SessionList answers sessions.subscribe and is the body of sessions.changed.
type SessionList struct {
	Sessions []Session `json:"sessions"`
	Profiles []Profile `json:"profiles"`
	// Rev increases with every change pushed by the agent; a phone drops a
	// response or event with a smaller Rev than one it already applied.
	Rev int64 `json:"rev,omitempty"`
}

// SessionCreateRequest starts a background session (design D8) on one of
// three endpoints: an existing profile's (Preset), a custom one (BaseURL
// and APIKey both set), or the account login (neither). Every setting
// other than the endpoint and Models is the target machine's own.
type SessionCreateRequest struct {
	Cwd  string `json:"cwd"`
	Name string `json:"name,omitempty"`
	// Preset is the Profile.ID whose endpoint the new session reuses;
	// "api.anthropic.com" means the account login. BaseURL, APIKey and
	// FromSession must then be empty.
	Preset string `json:"preset,omitempty"`
	// BaseURL is the http or https address of a custom endpoint.
	BaseURL string `json:"baseUrl,omitempty"`
	// APIKey is the custom endpoint's key; the agent keeps it in a file
	// and never puts it on a command line.
	APIKey string `json:"apiKey,omitempty"`
	// Models names the model of each tier, written as in the tier's
	// environment variable, e.g. "claude-opus-5-5[1M]"; a tier left out
	// keeps the target machine's default, also with a Preset.
	Models map[ModelTier]string `json:"models,omitempty"`
	// FromSession, the short id of an existing session, launches with that
	// session's own flags and environment instead; BaseURL, APIKey and
	// Models must then be empty.
	FromSession string `json:"fromSession,omitempty"`
	// Prompt is the optional first message.
	Prompt string `json:"prompt,omitempty"`
	// Trust answers yes to Claude Code's trust prompt for Cwd when the
	// launch finds the directory untrusted, then launches again; without
	// it such a launch fails with CodeNotTrusted.
	Trust bool `json:"trust,omitempty"`
	// Worktree, when set, starts the session in a new git worktree of Cwd
	// by that name (claude -w); letters, digits, ".", "_" and "-" only.
	Worktree string `json:"worktree,omitempty"`
	// ClientReqID, when set, deduplicates retries within 10 minutes on the agent.
	ClientReqID string `json:"clientReqId,omitempty"`
}

// ModelTier is one model setting of a new session, each backed by one
// environment variable of Claude Code.
type ModelTier string

const (
	ModelMain     ModelTier = "main"     // ANTHROPIC_MODEL
	ModelDefault  ModelTier = "default"  // ANTHROPIC_DEFAULT_MODEL
	ModelOpus     ModelTier = "opus"     // ANTHROPIC_DEFAULT_OPUS_MODEL
	ModelSonnet   ModelTier = "sonnet"   // ANTHROPIC_DEFAULT_SONNET_MODEL
	ModelHaiku    ModelTier = "haiku"    // ANTHROPIC_DEFAULT_HAIKU_MODEL
	ModelFable    ModelTier = "fable"    // ANTHROPIC_DEFAULT_FABLE_MODEL
	ModelSubagent ModelTier = "subagent" // CLAUDE_CODE_SUBAGENT_MODEL
)

// SessionCreateResponse answers session.create.
type SessionCreateResponse struct {
	SessionID string `json:"sessionId"`
}

// SessionStopRequest stops a running session.
type SessionStopRequest struct {
	SessionID string `json:"sessionId"`
}

// SessionRemoveRequest removes a stopped session from the list.
type SessionRemoveRequest struct {
	SessionID string `json:"sessionId"`
}

// ProfileForgetRequest asks the agent to forget a launch profile that no
// session uses any more (design D5).
type ProfileForgetRequest struct {
	ProfileID string `json:"profileId"`
}

// DirsRecentResponse answers dirs.recent: existing working directories,
// most recently used first, at most 20.
type DirsRecentResponse struct {
	Dirs []string `json:"dirs"`
}
