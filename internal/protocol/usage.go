package protocol

import "time"

// UsageWindow is one plan limit of the machine's Claude login.
type UsageWindow struct {
	// Utilization is the share of the limit used, 0–100.
	Utilization float64 `json:"utilization"`
	// ResetsAt is when the window starts over; absent when unknown.
	ResetsAt *time.Time `json:"resetsAt,omitempty"`
}

// UsageStale says why the numbers in a UsageResponse are not fresh.
type UsageStale string

const (
	// UsageExpired: the Claude login on the machine has expired; Claude Code
	// renews it the next time it talks to Anthropic.
	UsageExpired UsageStale = "expired"
	// UsageFailed: reading the usage failed for another reason, such as the
	// network or Anthropic refusing the request.
	UsageFailed UsageStale = "failed"
)

// UsageGetRequest asks for the machine's current usage.
type UsageGetRequest struct {
	// Fresh bypasses the one-minute cache and reads usage again.
	Fresh bool `json:"fresh,omitempty"`
}

// UsageResponse answers usage.get: the 5-hour and weekly limits of the
// Claude subscription the machine is logged in with.
type UsageResponse struct {
	// Available is false when the machine has no Claude subscription login
	// to read; the other fields are empty then.
	Available bool         `json:"available"`
	FiveHour  *UsageWindow `json:"fiveHour,omitempty"`
	SevenDay  *UsageWindow `json:"sevenDay,omitempty"`
	// FetchedAt is when the windows were read; absent when never read.
	FetchedAt *time.Time `json:"fetchedAt,omitempty"`
	// Stale is set when the latest read failed; the windows, if any, are
	// the last ones read successfully.
	Stale UsageStale `json:"stale,omitempty"`
	// Account is the Claude login the windows belong to; absent when the
	// machine has no login to read.
	Account *Account `json:"account,omitempty"`
}

// Account is the machine's Claude login. The phone groups machines by ID
// and displays Email and Plan; the agent keeps it out of logs and URLs.
type Account struct {
	ID    string `json:"id"`             // Claude Code's oauthAccount.accountUuid
	Email string `json:"email"`          // the login's email address
	Plan  string `json:"plan,omitempty"` // display name, e.g. "Max 5x" or "Pro"; absent when unknown
}

// Warmup is the machine's switches and latest result, returned by warmup.get
// and warmup.set. The agent sends a haiku prompt with claude -p to start
// the next 5-hour window immediately.
type Warmup struct {
	Weekly   bool          `json:"weekly"`         // warm up after the weekly limit resets
	FiveHour bool          `json:"fiveHour"`       // warm up when the 5-hour window expires
	Last     *WarmupResult `json:"last,omitempty"` // absent before the first attempt
}

// WarmupSetRequest changes the warmup switches with warmup.set.
type WarmupSetRequest struct {
	Weekly   bool `json:"weekly"`   // warm up after the weekly limit resets
	FiveHour bool `json:"fiveHour"` // warm up when the 5-hour window expires
	// Only selects "weekly" or "fiveHour"; omit it to set both switches.
	Only string `json:"only,omitempty"`
}

// WarmupOutcome is the result of a warmup attempt.
type WarmupOutcome string

const (
	WarmupSent    WarmupOutcome = "sent"
	WarmupSkipped WarmupOutcome = "skipped" // the new window already has usage; no prompt was sent
	WarmupFailed  WarmupOutcome = "failed"
)

// WarmupFailure is why a warmup attempt failed.
type WarmupFailure string

const (
	WarmupTimeout WarmupFailure = "timeout" // claude -p was killed after not finishing in 2 minutes
	WarmupError   WarmupFailure = "error"   // claude -p could not start or exited with an error
)

// WarmupResult is the latest warmup attempt and the window it started.
type WarmupResult struct {
	At      time.Time     `json:"at"`      // when the warmup was attempted
	Outcome WarmupOutcome `json:"outcome"` // the attempt's result
	// Failure is present only with WarmupFailed; absent otherwise.
	Failure WarmupFailure `json:"failure,omitempty"`
	// FiveHourResetsAt is when the window started by this warmup resets,
	// from claude's rate_limit_event or a fresh usage read; absent when unknown.
	FiveHourResetsAt *time.Time `json:"fiveHourResetsAt,omitempty"`
}
