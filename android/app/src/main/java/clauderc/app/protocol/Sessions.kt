package clauderc.app.protocol

import java.time.Instant
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** Mirrors internal/protocol/sessions.go. */
@Serializable
enum class SessionState {
    @SerialName("working") Working,
    @SerialName("idle") Idle,
    @SerialName("pending") Pending,
    @SerialName("stopped") Stopped,
}

@Serializable
enum class ProfileKind {
    @SerialName("default") Default,
    @SerialName("endpoint") Endpoint,
    @SerialName("other") Other,
}

/** For endpoint profiles the id is the API host itself. */
@Serializable
data class Profile(
    val id: String,
    val kind: ProfileKind = ProfileKind.Other,
    /** What a new session in this profile starts with, from its most recent session; null when none. */
    val models: Map<ModelTier, String>? = null,
)

@Serializable
data class Session(
    val id: String,
    val name: String = "",
    val cwd: String = "",
    val state: SessionState = SessionState.Idle,
    val profileId: String = "",
    @Serializable(with = InstantSerializer::class) val lastActiveAt: Instant,
    /** How full the context window was after the last reply; null before the first. */
    val context: SessionContext? = null,
    /** Claude Code's own reading of the session, passed through: working, blocked, done or failed; null when none. Blocked while [state] is not pending means it asked for a reply. */
    val jobState: String? = null,
    /** The one-line progress Claude Code keeps beside [jobState]; null when none. */
    val detail: String? = null,
    /** Subagents of a running session that still run, in start order; null when none. */
    val agents: List<Subagent>? = null,
    /** Directory the session is listed under: a worktree session's original checkout. Null from older agents; use [cwd]. */
    val dir: String? = null,
    /** Git branch of the session's last transcript entry; null outside a git repository. */
    val branch: String? = null,
    /** Set while the session works in a git worktree. */
    val worktree: SessionWorktree? = null,
    /** Short id of the session this one was forked from with /fork; null when not a fork. */
    val forkOf: String? = null,
    /** Prompt cache with Anthropic; null when the transcript shows no cache write. */
    val cache: SessionCache? = null,
)

/** The git worktree a session works in; git methods take [path] as cwd. */
@Serializable
data class SessionWorktree(val name: String, val path: String)

@Serializable
data class SessionContext(val usedTokens: Int, val windowTokens: Int)

/** Claude Code's promptCacheRequested value. */
@Serializable
enum class CacheTtl {
    @SerialName("1h") OneHour,
    @SerialName("5m") FiveMinutes,
}

/** Prompt cache expiry and keep-alive state; the phone counts down to [expiresAt]. */
@Serializable
data class SessionCache(
    /** Later of the last session request and agent keep-alive, plus [ttl]. */
    @Serializable(with = InstantSerializer::class) val expiresAt: Instant,
    val ttl: CacheTtl,
    /** Null when keep-alive has never been enabled. */
    val keepAlive: KeepAlive? = null,
)

/** How long keep-alive stays on. */
@Serializable
enum class KeepAliveMode {
    @SerialName("off") Off,
    @SerialName("1h") OneHour,
    @SerialName("3h") ThreeHours,
    @SerialName("8h") EightHours,
    @SerialName("always") Always,
}

/** A session's keep-alive setting and latest scheduled attempt. */
@Serializable
data class KeepAlive(
    val mode: KeepAliveMode,
    /** Minutes before cache expiry to send, 1 to 50. */
    val leadMinutes: Int,
    /** Timed modes turn off here; null for always and off. */
    @Serializable(with = InstantSerializer::class) val until: Instant? = null,
    /** Null before the first scheduled attempt. */
    val last: KeepAliveAttempt? = null,
    /** Why the agent turned it off; only set with off, never when the phone turned it off. */
    val ended: KeepAliveEnd? = null,
)

/** The result of a scheduled keep-alive; [skipped] is null when sent. */
@Serializable
data class KeepAliveAttempt(
    @Serializable(with = InstantSerializer::class) val at: Instant,
    val skipped: KeepAliveSkip? = null,
)

/** Why a scheduled keep-alive was not sent. */
@Serializable
enum class KeepAliveSkip {
    @SerialName("input") Input,
    @SerialName("blocked") Blocked,
    @SerialName("usage") Usage,
    @SerialName("failed") Failed,
}

/** Why the agent turned keep-alive off. */
@Serializable
enum class KeepAliveEnd {
    @SerialName("timeUp") TimeUp,
    @SerialName("stopped") Stopped,
    @SerialName("limit") Limit,
}

/** [background] marks a phone that only watches for sessions waiting for the user; see internal/protocol/sessions.go. */
@Serializable
data class SessionsSubscribeRequest(val background: Boolean? = null)

@Serializable
data class SessionList(
    val sessions: List<Session> = emptyList(),
    val profiles: List<Profile> = emptyList(),
    val rev: Long? = null,
)

/** One model setting of a new session, each backed by one environment variable of Claude Code. */
@Serializable
enum class ModelTier {
    @SerialName("main") Main,
    @SerialName("default") Default,
    @SerialName("opus") Opus,
    @SerialName("sonnet") Sonnet,
    @SerialName("haiku") Haiku,
    @SerialName("fable") Fable,
    @SerialName("subagent") Subagent,
}

/** Starts on an existing profile's endpoint ([preset]), a custom one ([baseUrl] and [apiKey] both set) or the account login (none of them). */
@Serializable
data class SessionCreateRequest(
    val cwd: String,
    val name: String? = null,
    /** [Profile.id] whose endpoint the new session reuses; 「api.anthropic.com」 is the account login. [baseUrl], [apiKey] and [fromSession] stay null then. */
    val preset: String? = null,
    val baseUrl: String? = null,
    val apiKey: String? = null,
    /** Model of each tier, written as in its environment variable, e.g. 「claude-opus-5-5[1M]」; tiers left out keep the machine's default. */
    val models: Map<ModelTier, String>? = null,
    /** Short id of an existing session whose own flags and environment the new one copies; the three above stay null then. */
    val fromSession: String? = null,
    val prompt: String? = null,
    /** Say yes to Claude Code's trust prompt for [cwd] first when it is untrusted; null leaves it out. */
    val trust: Boolean? = null,
    /** Start the session in a new git worktree of [cwd] by this name; letters, digits, 「.」「_」「-」 only. */
    val worktree: String? = null,
    /** Deduplicates retries within 10 minutes on the agent. */
    val clientReqId: String? = null,
)

@Serializable
data class SessionCreateResponse(val sessionId: String)

@Serializable
data class SessionIdRequest(val sessionId: String)

/** Forgets a launch profile that no session uses. */
@Serializable
data class ProfileForgetRequest(val profileId: String)

@Serializable
data class DirsRecentResponse(val dirs: List<String> = emptyList())
