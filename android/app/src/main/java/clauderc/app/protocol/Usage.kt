package clauderc.app.protocol

import java.time.Instant
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** Mirrors internal/protocol/usage.go. */
@Serializable
data class UsageWindow(
    /** Share of the limit used, 0–100. */
    val utilization: Double,
    @Serializable(with = InstantSerializer::class) val resetsAt: Instant? = null,
)

@Serializable
enum class UsageStale {
    @SerialName("expired") Expired,
    @SerialName("failed") Failed,
}

@Serializable
data class UsageGetRequest(val fresh: Boolean? = null)

/** The 5-hour and weekly limits of the machine's Claude login; nothing to show unless [available]. */
@Serializable
data class UsageResponse(
    val available: Boolean = false,
    val fiveHour: UsageWindow? = null,
    val sevenDay: UsageWindow? = null,
    @Serializable(with = InstantSerializer::class) val fetchedAt: Instant? = null,
    /** Set when the latest read failed; the windows, if any, are the last ones read. */
    val stale: UsageStale? = null,
    /** Claude login the windows belong to; null when the machine has no login to read. */
    val account: Account? = null,
)

/** The machine's Claude login; the phone groups machines by [id] and displays [email] and [plan]. Never put in logs or URLs. */
@Serializable
data class Account(
    /** Claude Code's oauthAccount.accountUuid. */
    val id: String,
    val email: String,
    /** Display name, e.g. "Max 5x" or "Pro"; null when unknown. */
    val plan: String? = null,
)

/** Machine switches and latest result for warmup.get and warmup.set; a haiku prompt with claude -p starts the next 5-hour window. */
@Serializable
data class Warmup(
    /** Warm up after the weekly limit resets. */
    val weekly: Boolean,
    /** Warm up when the 5-hour window expires. */
    val fiveHour: Boolean,
    /** Null before the first attempt. */
    val last: WarmupResult? = null,
)

/** Older agents ignore [only] and apply both switches. */
@Serializable
data class WarmupSetRequest(val weekly: Boolean, val fiveHour: Boolean, val only: String? = null)

/** Result of a warmup attempt; skipped means the new window already has usage. */
@Serializable
enum class WarmupOutcome {
    @SerialName("sent") Sent,
    @SerialName("skipped") Skipped,
    @SerialName("failed") Failed,
}

/** Why warmup failed: claude -p exceeded 2 minutes, or could not start or exited with an error. */
@Serializable
enum class WarmupFailure {
    @SerialName("timeout") Timeout,
    @SerialName("error") Error,
}

/** Latest warmup attempt and the 5-hour window it started. */
@Serializable
data class WarmupResult(
    @Serializable(with = InstantSerializer::class) val at: Instant,
    val outcome: WarmupOutcome,
    /** Set only when [outcome] is failed. */
    val failure: WarmupFailure? = null,
    /** Reset of this warmup's window, from rate_limit_event or fresh usage; null when unknown. */
    @Serializable(with = InstantSerializer::class) val fiveHourResetsAt: Instant? = null,
)
