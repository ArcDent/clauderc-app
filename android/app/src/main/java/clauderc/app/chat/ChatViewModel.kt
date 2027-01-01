package clauderc.app.chat

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import clauderc.app.data.DraftStore
import clauderc.app.data.Fleet
import clauderc.app.data.HandbackRecord
import clauderc.app.net.ConnectionState
import clauderc.app.net.Relay
import clauderc.app.net.RemoteException
import clauderc.app.net.call
import clauderc.app.protocol.Answer
import clauderc.app.protocol.AutoResume
import clauderc.app.protocol.CacheTtl
import clauderc.app.protocol.ChatAutoResumeRequest
import clauderc.app.protocol.ChatAutoResumeResponse
import clauderc.app.protocol.ChatAnswerRequest
import clauderc.app.protocol.ChatCloseRequest
import clauderc.app.protocol.ChatCommandsResponse
import clauderc.app.protocol.ChatHandbackRequest
import clauderc.app.protocol.ChatHandbackResponse
import clauderc.app.protocol.ChatImageRequest
import clauderc.app.protocol.ChatImageResponse
import clauderc.app.protocol.ChatInterruptResponse
import clauderc.app.protocol.ChatItem
import clauderc.app.protocol.ChatKeepAliveRequest
import clauderc.app.protocol.ChatKeepAliveResponse
import clauderc.app.protocol.ChatRewindRequest
import clauderc.app.protocol.ChatRewindResponse
import clauderc.app.protocol.RewindRestore
import clauderc.app.protocol.ChatItemsEvent
import clauderc.app.protocol.ChatLimits
import clauderc.app.protocol.ChatModelsResponse
import clauderc.app.protocol.ChatOpenRequest
import clauderc.app.protocol.ChatOpenResponse
import clauderc.app.protocol.ChatPendingEvent
import clauderc.app.protocol.ChatTask
import clauderc.app.protocol.ChatTasksEvent
import clauderc.app.protocol.ChatSendNowRequest
import clauderc.app.protocol.ChatSendNowResponse
import clauderc.app.protocol.ChatSendRequest
import clauderc.app.protocol.ChatSendResponse
import clauderc.app.protocol.ChatSetModelRequest
import clauderc.app.protocol.ChatSetPermissionModeRequest
import clauderc.app.protocol.ChatStateEvent
import clauderc.app.protocol.ChatToolOutputRequest
import clauderc.app.protocol.Command
import clauderc.app.protocol.Decision
import clauderc.app.protocol.Empty
import clauderc.app.protocol.ErrorCode
import clauderc.app.protocol.Handback
import clauderc.app.protocol.HandbackResult
import clauderc.app.protocol.Image
import clauderc.app.protocol.ItemKind
import clauderc.app.protocol.KeepAlive
import clauderc.app.protocol.KeepAliveMode
import clauderc.app.protocol.Limit
import clauderc.app.protocol.Method
import clauderc.app.protocol.ModelOption
import clauderc.app.protocol.Pending
import clauderc.app.protocol.ProtocolJson
import clauderc.app.protocol.Session
import clauderc.app.protocol.SessionCache
import clauderc.app.protocol.SessionCreateRequest
import clauderc.app.protocol.SessionCreateResponse
import clauderc.app.protocol.SessionIdRequest
import clauderc.app.protocol.SessionState
import clauderc.app.protocol.ToolImage
import clauderc.app.protocol.ToolResult
import clauderc.app.sessions.CREATE_SESSION_TIMEOUT_MILLIS
import clauderc.app.ui.components.DEFAULT_KEEP_ALIVE_LEAD_MINUTES
import java.io.IOException
import java.time.Instant
import java.util.Base64
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

private val attachmentIds = AtomicLong()

/** A picture waiting in the composer, already resized and re-encoded as JPEG; [id] identifies it even as earlier ones are removed. */
class Attachment(val name: String, val jpeg: ByteArray, val id: Long = attachmentIds.incrementAndGet())

/** A picture as chat.image brought it: its bytes and the media type the agent named, which saving it goes by. */
class WholeImage(val bytes: ByteArray, val mediaType: String)

/** The pictures' size together, which [ChatLimits.MAX_IMAGES_TOTAL_BYTES] bounds. */
val List<Attachment>.bytes: Long get() = sumOf { it.jpeg.size.toLong() }

/** The leading pictures that fit under [ChatLimits.MAX_IMAGES_TOTAL_BYTES] together. */
private fun List<Attachment>.fitting(): List<Attachment> {
    var total = 0L
    return takeWhile { total += it.jpeg.size; total <= ChatLimits.MAX_IMAGES_TOTAL_BYTES }
}

/**
 * A message this phone sent that the transcript has not shown yet; drawn faded under the
 * last item. Only items after [afterSeq] can be its delivery. [queued] is set once the agent
 * says it waits in Claude Code's queue, as a slash command does: the transcript only shows
 * it when it runs. [delivered] is set once chat.send says the transcript shows it.
 */
data class Outgoing(
    val id: Long,
    val text: String,
    val attachments: List<Attachment>,
    val afterSeq: Long,
    val queued: Boolean = false,
    val delivered: Boolean = false,
    /** True while sent before chat.open brought the session's tip seq; anchored once that snapshot arrives. */
    val beforeOpen: Boolean = false,
    /** True when the connection dropped or timed out mid-send; reconciled on the next chat.open snapshot. */
    val uncertain: Boolean = false,
    /** True when sent from the composer and backed by DraftStore. */
    val draft: Boolean = true,
    /** Stable per-send id for agent-side deduplication. */
    val clientReqId: String = java.util.UUID.randomUUID().toString(),
    /** Starting a turn from idle must not move its bubble into the queue when the state changes. */
    val sentWhileWorking: Boolean = false,
)

/** A send that failed; [out] goes back to the composer unless the transcript showed it meanwhile. */
data class SendFailure(val message: String, val out: Outgoing?)

/**
 * Text put back into the composer; [id] tells two restores of the same text apart.
 * [replace] replaces whatever was typed (a rewind); [append] adds to what is already there (a failed send or an interrupted message).
 */
data class Restore(
    val id: Long,
    val text: String,
    val replace: Boolean = false,
    val append: Boolean = false,
    val initialText: String = "",
    val applyDraft: (suspend ((Restore) -> String?) -> Unit)? = null,
)

private fun appendDraft(text: String, fragment: String): String = when {
    fragment.isBlank() -> text
    text.isBlank() -> fragment
    else -> "$text\n$fragment"
}

internal data class DraftPart(val text: String, val prepend: Boolean = false) {
    fun applyTo(base: String) = if (prepend) appendDraft(text, base) else appendDraft(base, text)
}

private fun removeKeptText(draft: String, kept: String): String = when {
    draft.trim() == kept.trim() -> ""
    draft.trimStart().startsWith("${kept.trim()}\n") -> draft.trimStart().substring(kept.trim().length + 1)
    else -> draft
}

/** Drops the outgoing messages that [delivered] user items or slash command rows show, oldest first. */
fun settleOutgoing(outgoing: List<Outgoing>, delivered: List<ChatItem>): List<Outgoing> {
    val shown = matchOutgoing(outgoing, delivered).map { it.first.id }.toSet()
    return if (shown.isEmpty()) outgoing else outgoing.filter { it.id !in shown }
}

/**
 * The list keys of [delivered] items that show an outgoing message: the outgoing bubble's own key,
 * so the bubble turns into the transcript's item in place instead of one fading out and another in.
 */
fun deliveredKeys(
    outgoing: List<Outgoing>, delivered: List<ChatItem>, leaving: List<QueueMessage> = emptyList(),
): Map<Long, String> {
    val keys = mutableMapOf<Long, String>()
    if (leaving.isNotEmpty()) {
        // Those leaving the queue go first: a later identical send must not take an earlier one's key.
        val pending = leaving.toMutableList()
        for (item in delivered.sortedBy { it.seq }) {
            val hit = pending.firstOrNull { it.matches(item) } ?: continue
            pending.remove(hit)
            keys[item.seq] = hit.key
        }
    }
    val rest = if (keys.isEmpty()) delivered else delivered.filterNot { it.seq in keys }
    for ((out, item) in matchOutgoing(outgoing, rest)) keys[item.seq] = outgoingKey(out)
    return keys
}

/** The list key of an outgoing bubble. */
fun outgoingKey(o: Outgoing) = "out-${o.id}"

/** A queued record and its local original share one place, even if the push beats chat.send. */
data class QueueMessage(val item: ChatItem?, val local: Outgoing?) {
    val key = local?.let(::outgoingKey) ?: "queue-${item!!.seq}"
    val ready = local == null || local.queued
    val pictures = local?.attachments?.size?.takeIf { it > 0 } ?: item?.images.orEmpty().size
    val command = if (item == null) local!!.text.startsWith('/') else item.text.isNullOrBlank() && item.images.isNullOrEmpty()
    val text = when {
        local != null -> if (local.attachments.isEmpty()) local.text else withoutImagePlaceholders(local.text)
        else -> withoutImagePlaceholders(item?.text.orEmpty()).ifEmpty { if (item?.images.isNullOrEmpty()) "[图片]" else "" }
    }

    fun matches(next: ChatItem): Boolean = when {
        next.queued == true || next.seq <= (item?.seq ?: local!!.afterSeq) -> false
        command -> when {
            next.tool?.let(::isCommand) == true -> next.tool.summary.endsWith(text)
            else -> next.kind == ItemKind.USER && next.text == text
        }
        next.kind != ItemKind.USER -> false
        else -> withoutImagePlaceholders(next.text.orEmpty()) == withoutImagePlaceholders((local?.text ?: item?.text).orEmpty())
    }
}

private val Outgoing.mayWait get() = queued || sentWhileWorking

private fun ChatItem.inQueue() = kind == ItemKind.USER && queued == true

/** The messages waiting in the queue. A blank record that is no command of this phone's may be another session's, so it is left out. */
internal fun queueMessages(items: List<ChatItem>, outgoing: List<Outgoing>): List<QueueMessage> {
    val records = items.filter { it.inQueue() }.sortedBy { it.seq }
    val waiting = outgoing.filter { !it.delivered }.toMutableList()
    return buildList {
        for (item in records) {
            val raw = item.text.orEmpty().trim()
            val blank = raw.isEmpty() && item.images.isNullOrEmpty()
            val pictures = item.images?.takeIf { it.isNotEmpty() }?.size ?: imagePlaceholders.find(raw)?.value.orEmpty().count { it == '[' }
            val local = waiting.firstOrNull { out ->
                item.seq > out.afterSeq && when {
                    // A blank is no proof that a command whose answer was lost got there.
                    blank -> out.mayWait && !out.uncertain && out.text.startsWith('/')
                    out.attachments.isEmpty() -> raw == out.text
                    else -> (pictures == 0 || pictures == out.attachments.size) &&
                        withoutImagePlaceholders(raw) == withoutImagePlaceholders(out.text)
                }
            }
            if (local != null) waiting.remove(local)
            if (local != null || !blank) add(QueueMessage(item, local))
        }
        waiting.filter { it.mayWait }.forEach { add(QueueMessage(null, it)) }
    }
}

/** What one press of 立即发送 sends: the messages before the first slash command, or that command alone. */
internal fun firstBatch(queue: List<QueueMessage>): List<QueueMessage> = queue.takeWhile { !it.command }.ifEmpty { queue.take(1) }

/** The seq that batch ends with; null while a message in the queue is unconfirmed or its record is on its way. */
internal fun sendThrough(queue: List<QueueMessage>): Long? = firstBatch(queue).lastOrNull()?.item?.seq.takeIf { queue.all { it.ready } }

private val imagePlaceholders = Regex("""(?:\[Image #[1-9][0-9]*\]\s*)*""")

private fun withoutImagePlaceholders(text: String): String = imagePlaceholders.replaceFirst(text.trimStart(), "").trim()

private val Outgoing.pictureOnly: Boolean
    get() = attachments.isNotEmpty() && withoutImagePlaceholders(text).isEmpty()

/** Pairs each outgoing message with the [delivered] user item or slash command row that shows it, oldest first. */
private fun matchOutgoing(
    outgoing: List<Outgoing>,
    delivered: List<ChatItem>,
    matchUncertainPictures: Boolean = false,
): List<Pair<Outgoing, ChatItem>> {
    if (outgoing.isEmpty()) return emptyList()
    val left = outgoing.toMutableList()
    val matched = mutableListOf<Pair<Outgoing, ChatItem>>()
    for (item in delivered) {
        if (item.inQueue()) continue
        val user = item.kind == ItemKind.USER
        val shown = when {
            user && !item.images.isNullOrEmpty() -> withoutImagePlaceholders(item.text.orEmpty())
            user -> item.text.orEmpty().trim()
            item.tool != null && isCommand(item.tool) -> squeezeBang(item.tool.summary.trim())
            else -> continue
        }
        val hit = left.firstOrNull { o ->
            !o.beforeOpen && item.seq > o.afterSeq && when {
                o.pictureOnly -> (o.delivered || o.queued || matchUncertainPictures && o.uncertain) && user &&
                    item.images?.size == o.attachments.size && shown.isEmpty()
                user -> {
                    val typed = if (o.attachments.isEmpty()) o.text else withoutImagePlaceholders(o.text)
                    shown == squeezeBang(typed)
                }
                else -> shown.endsWith(squeezeBang(o.text))
            }
        }
        if (hit != null) {
            left.remove(hit)
            matched += hit to item
        }
    }
    return matched
}

/** A "!" command without the space after the "!": its row says "! ls" whether "!ls" or "! ls" was sent. */
private fun squeezeBang(text: String): String = if (text.startsWith("!")) "!" + text.drop(1).trimStart() else text

/** What a chat page showed last time, so reopening it draws at once while chat.open catches up. Memory only. */
class ChatCache(private val capacity: Int = 8) {
    /** [workingSinceMillis] keeps the 「工作中」 count going when the page is opened again. */
    data class Entry(
        val items: List<ChatItem>,
        val hasMore: Boolean,
        val state: SessionState,
        val model: String,
        val permissionMode: String,
        val workingSinceMillis: Long? = null,
    )

    private val entries = object : LinkedHashMap<String, Entry>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Entry>?) = size > capacity
    }

    @Synchronized fun get(key: String): Entry? = entries[key]

    @Synchronized fun put(key: String, entry: Entry) {
        entries[key] = entry
    }

    /** One session's messages the transcript has not shown yet, and failed sends no page has reported. */
    class Outbox {
        val outgoing = MutableStateFlow<List<Outgoing>>(emptyList())
        val failed = MutableStateFlow<List<SendFailure>>(emptyList())
        val switchingMode = MutableStateFlow(false)
        val draftLock = Mutex()
        @Volatile internal var draftPage: ChatViewModel? = null
        /** The current non-cleared page for state updates and rollbacks even while paused on the back stack. */
        @Volatile internal var livePage: ChatViewModel? = null
        /** The page currently in the foreground; null sends setting failures straight to onNotice. */
        @Volatile internal var activePage: ChatViewModel? = null
        internal var unsaved: String? = null
        internal var saving: Job? = null
        internal var draftBase = ""
        internal val draftParts = mutableListOf<DraftPart>()
        internal var draftEdits = 0L
        internal var returnedImages = emptyList<Attachment>()
        internal var reservedHandbackBytes = 0L

        // Queued edits share a rollback value only with edits from the same page and limit window.
        internal class Confirmed<T>(var value: T)

        /**
         * Counts newer chat state a page applied from a push or chat.open. The agent pushes a setting
         * before replying, so a reply that arrives after one of these may be older than what the page has.
         */
        internal var statePushes = 0L

        internal data class AutoResumeOp(
            val seq: Long,
            val on: Boolean,
            val text: String,
            val resetsAt: Instant,
            val confirmed: Confirmed<AutoResume?>,
            val onNotice: (String) -> Unit,
        )

        /** Serializes chat.autoResume requests on appScope so queued changes finish after leaving the page. */
        internal val resumeOps = Channel<AutoResumeOp>(Channel.UNLIMITED)
        internal var resumeSeq = 0L
        internal var resumeSettled = 0L
        private var resumeRunner: Job? = null

        internal data class KeepAliveOp(
            val seq: Long,
            val mode: KeepAliveMode,
            val leadMinutes: Int?,
            val confirmed: Confirmed<KeepAlive?>,
            val onNotice: (String) -> Unit,
        )

        /** Serializes chat.keepAlive requests on appScope so queued changes finish after leaving the page. */
        internal val keepAliveOps = Channel<KeepAliveOp>(Channel.UNLIMITED)
        internal var keepAliveSeq = 0L
        internal var keepAliveSettled = 0L
        private var keepAliveRunner: Job? = null

        internal fun ensureResumeRunner(appScope: CoroutineScope, relay: Relay, machineId: String, sessionId: String) {
            if (resumeRunner?.isActive == true) return
            resumeRunner = appScope.launch(Dispatchers.Main.immediate) {
                for (op in resumeOps) {
                    if (op.seq != resumeSeq) continue
                    try {
                        val pushesAtSend = statePushes
                        val res = relay.call(
                            Method.CHAT_AUTO_RESUME, machineId, ChatAutoResumeRequest(sessionId, op.on, op.text.takeIf { op.on }),
                            ChatAutoResumeRequest.serializer(), ChatAutoResumeResponse.serializer(),
                        )
                        val fresh = statePushes == pushesAtSend
                        if (fresh) op.confirmed.value = res.limit?.takeIf { it.resetsAt == op.resetsAt }?.autoResume
                        val latest = op.seq == resumeSeq
                        if (latest) resumeSettled = op.seq
                        livePage?.takeUnless { it.cleared }?.onAutoResumeSuccess(op.resetsAt, res.limit, latest, fresh)
                    } catch (e: Exception) {
                        if (e is CancellationException && e !is TimeoutCancellationException) throw e
                        if (op.seq == resumeSeq) {
                            resumeSettled = op.seq
                            val reason = when {
                                e is TimeoutCancellationException -> "目标机没有回应，自动发送设置可能没保存"
                                e is RemoteException && e.code == ErrorCode.UNKNOWN_METHOD -> "这台目标机的程序还不支持自动发送"
                                e is RemoteException -> e.message?.ifEmpty { null } ?: "设置自动发送失败"
                                else -> "设置自动发送失败：${e.message}"
                            }
                            val live = livePage?.takeUnless { it.cleared }
                            val suppressed = live?.rollbackAutoResume(op.seq, op.resetsAt, reason) == false
                            if (!suppressed) {
                                val page = activePage?.takeUnless { it.cleared }
                                if (page == null) op.onNotice(reason) else page.showSettingFailure(reason)
                            }
                        }
                    }
                }
            }
        }

        internal fun ensureKeepAliveRunner(appScope: CoroutineScope, relay: Relay, machineId: String, sessionId: String) {
            if (keepAliveRunner?.isActive == true) return
            keepAliveRunner = appScope.launch(Dispatchers.Main.immediate) {
                for (op in keepAliveOps) {
                    if (op.seq != keepAliveSeq) continue
                    try {
                        val pushesAtSend = statePushes
                        val res = relay.call(
                            Method.CHAT_KEEP_ALIVE, machineId, ChatKeepAliveRequest(sessionId, op.mode, op.leadMinutes),
                            ChatKeepAliveRequest.serializer(), ChatKeepAliveResponse.serializer(),
                        )
                        val fresh = statePushes == pushesAtSend
                        if (fresh) op.confirmed.value = res.cache?.keepAlive
                        val latest = op.seq == keepAliveSeq
                        if (latest) keepAliveSettled = op.seq
                        livePage?.takeUnless { it.cleared }?.onKeepAliveSuccess(res.cache, latest, fresh)
                    } catch (e: Exception) {
                        if (e is CancellationException && e !is TimeoutCancellationException) throw e
                        if (op.seq == keepAliveSeq) {
                            keepAliveSettled = op.seq
                            val reason = when {
                                e is TimeoutCancellationException -> "目标机没有回应，缓存自动续期的设置可能没保存"
                                e is RemoteException && e.code == ErrorCode.UNKNOWN_METHOD -> "这台目标机的程序还不支持缓存自动续期"
                                e is RemoteException -> e.message?.ifEmpty { null } ?: "设置缓存自动续期失败"
                                else -> "设置缓存自动续期失败：${e.message}"
                            }
                            livePage?.takeUnless { it.cleared }?.rollbackKeepAlive(op.seq, op.confirmed.value)
                            val page = activePage?.takeUnless { it.cleared }
                            if (page == null) op.onNotice(reason) else page.showSettingFailure(reason)
                        }
                    }
                }
            }
        }

        /** Under [draftLock], records the fragments applied and the text the composer now shows. */
        internal fun consumed(partCount: Int, text: String) {
            draftParts.subList(0, partCount).clear()
            unsaved = text
        }

        internal val sending = LinkedHashMap<String, Outgoing>()
        internal var keptDraft: Outgoing? = null
        internal val handbackLock = Mutex()
        internal val finishedHandbacks = HashSet<String>()
        private val localImages = HashMap<String, WholeImage>()

        @Synchronized fun putLocalImages(map: Map<String, WholeImage>) {
            localImages.putAll(map)
        }

        @Synchronized fun localImagesSnapshot(): Map<String, WholeImage> = HashMap(localImages)
    }

    private val outboxes = HashMap<String, Outbox>()
    private val ids = AtomicLong()

    /** Outlives the chat page, as the send does, and is never evicted. */
    @Synchronized fun outbox(key: String): Outbox = outboxes.getOrPut(key) { Outbox() }

    /** Outgoing ids are unique across pages, so a reopened page never reuses a pending message's id. */
    fun nextId(): Long = ids.incrementAndGet()

    companion object {
        /** Items kept per session; older ones are fetched again when scrolled to. */
        const val KEEP = 100
    }
}

data class ChatUiState(
    val session: Session? = null,
    /** False when the machine is offline or the relay is unreachable; the page turns read-only. */
    val online: Boolean = true,
    val offlineText: String = "",
    val loading: Boolean = true,
    val items: List<ChatItem> = emptyList(),
    val hasMore: Boolean = false,
    val loadingOlder: Boolean = false,
    /** Loading an older page failed: the top of the list offers a retry instead of a spinner. */
    val olderFailed: Boolean = false,
    val state: SessionState = SessionState.Idle,
    val model: String = "",
    val permissionMode: String = "",
    val switchingMode: Boolean = false,
    val pending: Pending? = null,
    /** An answer to [pending] is on its way: the panel is closed, but may yet come back. */
    val answering: Boolean = false,
    val commands: List<Command> = emptyList(),
    /** Null until requested; empty with [modelsError] when the agent cannot list them. */
    val models: List<ModelOption>? = null,
    val modelsError: String? = null,
    val workingSinceMillis: Long? = null,
    /** A short centered note under the last item, e.g. 「已中断」. */
    val notice: String? = null,
    val waking: Boolean = false,
    /** chat.rewind is on its way: 「正在回溯…」 under the last item. */
    val rewinding: Boolean = false,
    val attachments: List<Attachment> = emptyList(),
    val attachError: String? = null,
    val sending: Boolean = false,
    val sendingNow: Boolean = false,
    /** List keys of the messages that left the queue last, oldest first. */
    val deliveredBatch: List<String> = emptyList(),
    /** Messages sent from this phone that the transcript has not shown yet, oldest first. */
    val outgoing: List<Outgoing> = emptyList(),
    /** List keys of items that took over an outgoing bubble, by seq; see [deliveredKeys]. */
    val keys: Map<Long, String> = emptyMap(),
    val restore: Restore? = null,
    /** Whole results of tool calls that came cut to 8 KB, fetched with chat.toolOutput, by tool_use id. */
    val fullResults: Map<String, ToolResult> = emptyMap(),
    /** The tool_use ids whose whole result is on its way. */
    val fetchingResults: Set<String> = emptySet(),
    /** Sent originals and pictures fetched for the viewer, by picture id. */
    val wholeImages: Map<String, WholeImage> = emptyMap(),
    val fetchingImages: Set<String> = emptySet(),
    /** Pictures chat.image could not bring; opening one again tries again. */
    val failedImages: Set<String> = emptySet(),
    /** Pictures on their way into the gallery, by picture id; another tap on one writes nothing. */
    val savingImages: Set<String> = emptySet(),
    /** Pictures saved while the viewer showed them: their button stays a tick until the viewer closes. */
    val savedImages: Set<String> = emptySet(),
    /** True while the session is blocked on a panel or dialog the agent does not know; the page offers the terminal. */
    val unknownDialog: Boolean = false,
    /** Claude Code's status line while it works, e.g. 「Whirring… (20s · ↓ 2.4k tokens)」; null falls back to 「工作中 · N 秒」. */
    val activity: String? = null,
    /** The reply Claude Code has drawn on the computer's screen and not written yet, drawn under the last item. */
    val partial: PartialReply? = null,
    /** False until chat.open answered; replies that come in before then were already there and are not typed out. */
    val opened: Boolean = true,
    /** The plan usage limit the session waits out, with what the agent is to send once it is lifted. */
    val limit: Limit? = null,
    /** The session's Claude Code task list, shown over the input; empty when it has none. */
    val tasks: List<ChatTask> = emptyList(),
    /** The text to send once the limit is lifted, as typed; it follows the agent's setting when that changes. */
    val resumeText: String = RESUME_TEXT,
    /** True while session.create starts a session in a new worktree of this session's directory. */
    val creatingWorktree: Boolean = false,
    /** Why the last session.create from here failed, shown in the worktree dialog. */
    val worktreeError: String? = null,
    /** The session's prompt cache and keep-alive state; null when unavailable or for a subagent. */
    val cache: SessionCache? = session?.cache,
    val stopping: Boolean = false,
) {
    val queue get() = queueMessages(items, outgoing)
    val showSendNow get() = online && state == SessionState.Working && !stopping && pending == null && !answering && !unknownDialog
}

/**
 * A reply drawn on the computer's screen and not yet in the transcript. [key] is its bubble's list key: the
 * reply's item takes it over once written, so the bubble carries on typing in place. Only a reply after
 * [afterSeq] can be it.
 */
data class PartialReply(val text: String, val key: String, val afterSeq: Long)

/**
 * chat.state's [partial] on top of what the page shows. The agent reads the screen and the transcript
 * apart, so right after the reply is written it may send it once more: a partial that begins the
 * current turn's latest reply is that echo and is dropped.
 */
fun nextPartial(old: PartialReply?, partial: String?, items: List<ChatItem>, newKey: () -> String): PartialReply? {
    if (partial.isNullOrEmpty()) return old
    if (writtenAlready(items, partial)) return null
    return old?.copy(text = partial) ?: PartialReply(partial, newKey(), items.lastOrNull()?.seq ?: 0)
}

/**
 * The first reply among [new] that came after [partial] started and before the next user message: it
 * takes over the partial's bubble. A reply of a later turn is not the one the partial was showing.
 */
fun takeOver(partial: PartialReply?, new: List<ChatItem>): ChatItem? = partial?.let { p ->
    new.asSequence().filter { it.seq > p.afterSeq }.takeWhile { !it.startsTurn() }.firstOrNull { it.kind == ItemKind.ASSISTANT }
}

/** True when [new] holds a user message sent after [partial] started: the turn it was showing is over. */
fun turnChanged(partial: PartialReply?, new: List<ChatItem>): Boolean =
    partial != null && new.any { it.seq > partial.afterSeq && it.startsTurn() }

/** A user message that started a turn; one still in Claude Code's queue has not. */
private fun ChatItem.startsTurn() = kind == ItemKind.USER && queued != true

/** True when the latest reply since the last user message begins with [partial], ignoring markdown and spacing. */
private fun writtenAlready(items: List<ChatItem>, partial: String): Boolean {
    val reply = items.subList(items.indexOfLast { it.startsTurn() } + 1, items.size).lastOrNull { it.kind == ItemKind.ASSISTANT } ?: return false
    val written = letters(reply.text.orEmpty())
    val drawn = letters(partial).take(40)
    return drawn.isNotEmpty() && written.startsWith(drawn)
}

/** The letters and digits of [s]: the screen draws markdown as plain text and wraps lines its own way. */
private fun letters(s: String): String = s.filter { it.isLetterOrDigit() }

/** Only the item kinds the phone knows how to draw; anything else (thinking and so on) is dropped. */
private val shownKinds = setOf(ItemKind.USER, ItemKind.ASSISTANT, ItemKind.TOOL, ItemKind.NOTICE, ItemKind.INTERRUPTED)

/** Merges items by seq: a later item with the same seq replaces the earlier one, and a removed one deletes it. */
fun mergeItems(old: List<ChatItem>, new: List<ChatItem>): List<ChatItem> {
    val bySeq = LinkedHashMap<Long, ChatItem>()
    for (item in old + new) {
        when (item.kind) {
            ItemKind.REMOVED -> bySeq.remove(item.seq)
            in shownKinds -> bySeq[item.seq] = item
        }
    }
    return bySeq.values.sortedBy { it.seq }
}

/**
 * [mergeItems] for an event on top of what the page shows. While a reply streams in, everything new
 * comes after [shown], which is already merged, so it is appended without re-sorting the transcript.
 */
fun mergeNewer(shown: List<ChatItem>, new: List<ChatItem>): List<ChatItem> {
    val last = shown.lastOrNull()?.seq ?: Long.MIN_VALUE
    val newer = new.firstOrNull()?.let { it.seq > last } != false && new.zipWithNext().all { (a, b) -> a.seq < b.seq }
    return if (newer) shown + new.filter { it.kind in shownKinds } else mergeItems(shown, new)
}

class ChatViewModel(
    private val machineId: String,
    private val sessionId: String,
    private val relay: Relay,
    private val fleet: Fleet,
    /** Outlives the view model so chat.close still goes out when the page closes. */
    private val appScope: CoroutineScope,
    private val now: () -> Long = System::currentTimeMillis,
    private val compress: (ByteArray) -> ByteArray = { ImageCompressor.compress(it) },
    private val cache: ChatCache = ChatCache(),
    /** Where responses and events are decoded, off the main thread. */
    private val background: CoroutineContext = Dispatchers.Default,
    /** Set for a subagent's page: its transcript, read only, with no commands to fetch. */
    private val agentId: String? = null,
    /** Where the composer's unsent text is kept; null keeps none. */
    private val drafts: DraftStore? = null,
    /** Where the viewer saves pictures; null saves nothing. */
    private val saver: ImageSaver? = null,
    /** Reports the outcome of an app-scoped operation that finished after the page closed. */
    private val onNotice: (String) -> Unit = {},
) : ViewModel() {
    private val cacheKey = "$machineId/$sessionId" + agentId?.let { "/$it" }.orEmpty()
    private val outbox = cache.outbox(cacheKey)
    private val compressing = Mutex()

    private val _state = MutableStateFlow(
        (
            cache.get(cacheKey)?.let { c ->
                ChatUiState(
                    loading = false, items = c.items, hasMore = c.hasMore, state = c.state, model = c.model, permissionMode = c.permissionMode,
                    workingSinceMillis = c.workingSinceMillis,
                )
            } ?: ChatUiState()
        ).let { s ->
            val out = outbox.outgoing.value
            s.copy(
                outgoing = out,
                switchingMode = outbox.switchingMode.value,
                waking = s.state == SessionState.Stopped && out.any { !it.delivered && !it.queued },
                opened = false,
                wholeImages = outbox.localImagesSnapshot(),
                cache = null,
                stopping = sessionId in fleet.stopping.value[machineId].orEmpty(),
            )
        },
    )
    val state: StateFlow<ChatUiState> = _state.asStateFlow()

    private val _messages = Channel<String>(Channel.BUFFERED)
    val messages: Flow<String> = _messages.receiveAsFlow()

    private val _created = Channel<String>(Channel.BUFFERED)
    /** Emits the id of a session started in a new worktree from here, once the agent has started it. */
    val created: Flow<String> = _created.receiveAsFlow()

    private val _rewindFailed = Channel<String>(Channel.BUFFERED)
    /** Emits the failure reason when chat.rewind ends with REWIND_FAILED so the UI can open the terminal on the main thread. */
    val rewindFailed: Flow<String> = _rewindFailed.receiveAsFlow()

    /** The wait before a text typed while the auto-send is on goes to the agent. */
    private var resuming: Job? = null
    private var resumePageSeq = 0L
    private var keepAlivePageSeq = 0L
    private var confirmedAutoResume = ChatCache.Outbox.Confirmed<AutoResume?>(null)
    private val confirmedKeepAlive = ChatCache.Outbox.Confirmed<KeepAlive?>(null)
    private data class ResumeFailure(val resetsAt: Instant, val reason: String)
    private var deferredResumeFailure: ResumeFailure? = null
    /** The composer text of the last auto-send change when the user had not edited it; null when they had. */
    private var untouchedResumeText: String? = null
    private var lastSessionCache: SessionCache? = null

    /** The tool_use id this phone just answered, so its own answer is not reported as handled elsewhere. */
    private var answered: String? = null

    /** Counts what the agent said about the panel, by chat.pending or chat.open; a refused answer defers to anything newer. */
    private var pendingNews = 0L

    /** True while chat.interrupt is on its way; another tap sends nothing. */
    @Volatile private var interrupting = false

    /** Versioned item pushes received while the latest chat.open is outstanding. */
    private var openingItems: MutableList<ChatItemsEvent>? = null

    /** Last seen agent connection id; a change means the agent reconnected without an offline event. */
    private var lastConnId: String? = null

    /** Highest rev applied per stream; reset whenever the machine reconnects so a fresh agent session starts from 1. */
    private var itemsRev = 0L
    private var stateRev = 0L
    private var pendingRev = 0L
    private var tasksRev = 0L
    /** An in-flight mode switch can outlive the connection that supplied its revision. */
    private var stateRevEpoch = 0L

    /** Invalidates older pages requested before a reset or a fresh snapshot. */
    private var resetEpoch = 0L

    /** Subscription id returned by the latest chat.open, echoed in chat.close on leave. */
    @Volatile private var subId: String? = null

    private var initialDraft: String? = null

    /** The picture the viewer shows, or null; read where a save ends, off the main thread. */
    @Volatile private var viewing: String? = null
    private var viewerImageIds: Set<String>? = null

    /** True once the page has closed; app-scoped completions report through [onNotice] instead of [_messages]. */
    @Volatile internal var cleared = false

    init {
        if (agentId == null) {
            outbox.livePage = this
            outbox.activePage = this
            viewModelScope.launch {
                outbox.draftLock.withLock {
                    outbox.draftPage = this@ChatViewModel
                    val stored = draftBase()
                    val keptSend = drafts?.keptSend(machineId, sessionId)
                    val waitingForHandback = keptSend?.let { id -> drafts.handbacks(machineId, sessionId).firstOrNull { it.localSend == id } }
                    val text = if (waitingForHandback == null || outbox.keptDraft != null || outbox.unsaved != null) stored
                        else removeKeptText(stored, waitingForHandback.text)
                    initialDraft = text.takeIf {
                        it.isNotBlank() && outbox.outgoing.value.none { out -> out.text == it.trim() } && outbox.failed.value.isEmpty()
                    }
                    showDraftParts()
                }
            }
        }
        viewModelScope.launch {
            fleet.stopping
                .map { sessionId in it[machineId].orEmpty() }
                .distinctUntilChanged()
                .collect { stopping -> _state.update { it.copy(stopping = stopping) } }
        }
        viewModelScope.launch { outbox.switchingMode.collect { switching -> _state.update { it.copy(switchingMode = switching) } } }
        viewModelScope.launch { outbox.outgoing.collect { o -> _state.update { it.copy(outgoing = o) } } }
        viewModelScope.launch {
            outbox.failed.filter { it.isNotEmpty() }.collect {
                for (f in outbox.failed.getAndUpdate { emptyList() }) takeBack(f)
            }
        }
        viewModelScope.launch {
            combine(relay.stateOf(machineId), fleet.machines, fleet.sessions) { conn, machines, sessions -> Triple(conn, machines, sessions) }
                .collect { (conn, machines, sessions) ->
                    val machine = machines?.firstOrNull { it.id == machineId }
                    val session = sessions[machineId]?.sessions?.firstOrNull { it.id == sessionId }
                    val online = conn == ConnectionState.Connected && machine?.online != false
                    val text = when {
                        conn != ConnectionState.Connected -> "没有连上中转服务器"
                        machine != null && !machine.online -> "已离线 · 最后在线 ${clauderc.app.ui.TimeText.clock(machine.lastSeenAt)}"
                        else -> ""
                    }
                    val connId = machine?.connId?.takeIf { it.isNotEmpty() }
                    val connChanged = online && connId != null && lastConnId != null && connId != lastConnId
                    if (online && connId != null) lastConnId = connId
                    val reopen = (online && !_state.value.online) || connChanged
                    val applySessionCache = agentId == null && session != null && session.cache != lastSessionCache
                    if (agentId == null && session != null) lastSessionCache = session.cache
                    _state.update {
                        val updated = it.copy(session = session ?: it.session, online = online, offlineText = text)
                        if (applySessionCache) updated.withCache(session.cache) else updated
                    }
                    if (reopen) {
                        resetRevs()
                        subId = null
                        open()
                    } else if (online && !_state.value.opened && openingItems == null) {
                        open()
                    }
                }
        }
        viewModelScope.launch {
            relay.events
                .filter { it.machine == machineId && it.body != null }
                .map(::decodeEvent)
                .flowOn(background)
                .collect { e ->
                    when (e) {
                        is ChatItemsEvent -> {
                            val rev = e.rev ?: 0L
                            // Don't settle a send against an item a later push may remove.
                            val replay = openingItems?.takeIf { rev > 0L }
                            replay?.add(e)
                            if (rev > 0L && rev < itemsRev) return@collect
                            if (rev > 0L) itemsRev = rev
                            applyItems(e, reconcile = replay == null)
                        }
                        is ChatPendingEvent -> {
                            val rev = e.rev ?: 0L
                            if (rev > 0L && rev < pendingRev) return@collect
                            if (rev > 0L) pendingRev = rev
                            onPending(e.pending)
                        }
                        is ChatTasksEvent -> {
                            val rev = e.rev ?: 0L
                            if (rev > 0L && rev < tasksRev) return@collect
                            if (rev > 0L) tasksRev = rev
                            _state.update { it.copy(tasks = e.tasks) }
                        }
                        is ChatStateEvent -> {
                            val rev = e.rev ?: 0L
                            if (rev > 0L && rev < stateRev) return@collect
                            val newerPush = rev > stateRev
                            if (newerPush) {
                                stateRev = rev
                                outbox.statePushes++
                            }
                            _state.update {
                                applyStatus(it, e.state, e.model, e.permissionMode)
                                    .copy(unknownDialog = e.unknownDialog == true)
                                    .withScreen(e.state, e.activity, e.partial)
                                    .withLimit(e.limit, newerPush)
                                    .withCache(e.cache, newerPush)
                            }
                        }
                    }
                }
        }
    }

    private fun applyItems(e: ChatItemsEvent, reconcile: Boolean) {
        if (e.reset == true) {
            resetEpoch++
            val fresh = mergeItems(emptyList(), e.items)
            val before = if (!reconcile) emptyList() else outbox.outgoing.getAndUpdate { o ->
                settleOutgoing(o.map { it.copy(afterSeq = 0L) }, fresh)
            }
            val localImgs = rememberSentImages(before, fresh)
            _state.update {
                it.copy(
                    items = fresh,
                    hasMore = false,
                    olderFailed = false,
                    fullResults = emptyMap(),
                    fetchingResults = emptySet(),
                    wholeImages = it.wholeImages + localImgs,
                    notice = null,
                    partial = null,
                    outgoing = outbox.outgoing.value,
                    keys = deliveredKeys(before, fresh), deliveredBatch = emptyList(),
                )
            }
        } else {
            val previous = _state.value
            val queue = previous.queue
            val removed = e.items.filter { it.kind == ItemKind.REMOVED }.associateBy { it.seq }
            val leaving = queue.filter { it.item?.seq in removed }
            val paired = queue.filter { it.item != null }.mapNotNull { it.local?.id }.toSet()
            val available = if (reconcile) outbox.outgoing.value.filterNot { it.id in paired } else emptyList()
            val keys = deliveredKeys(available, e.items, leaving)
            // Only a command that starts to run leaves before its row comes; the others that leave alone were taken back.
            val sent = queue.filter { it.key in keys.values || it in leaving && it.command && removed.getValue(it.item!!.seq).returned != true }
            val before = if (!reconcile) emptyList() else outbox.outgoing.getAndUpdate { o ->
                o.mapNotNull { out ->
                    when {
                        outgoingKey(out) in keys.values -> null
                        sent.any { it.local?.id == out.id } -> out.copy(queued = false, delivered = true)
                        leaving.any { it.local?.id == out.id } -> null
                        else -> out
                    }
                }
            }
            val settled = before.filter { outgoingKey(it) in keys.values }
            settled.filter { it.uncertain }.forEach(::clearSettledDraft)
            val own = settled.map(::outgoingKey)
            val localImgs = rememberSentImages(settled, e.items.filter { keys[it.seq] in own })
            _state.update {
                val taker = takeOver(it.partial, e.items)
                it.copy(
                    items = mergeNewer(it.items, e.items), notice = null,
                    outgoing = outbox.outgoing.value,
                    wholeImages = it.wholeImages + localImgs,
                    keys = it.keys + keys + listOfNotNull(taker?.let { t -> t.seq to it.partial!!.key }),
                    deliveredBatch = if (sent.isEmpty()) it.deliveredBatch else sent.map { m -> m.key },
                    partial = if (taker != null || turnChanged(it.partial, e.items)) null else it.partial,
                )
            }
        }
    }

    private fun replayItems(snapshot: List<ChatItem>, events: List<ChatItemsEvent>): List<ChatItem> =
        events.fold(snapshot) { items, event -> mergeNewer(if (event.reset == true) emptyList() else items, event.items) }

    /** The decoded event for this session, or null; runs on [background]. A subagent's events carry its id; the session's own none. */
    private fun decodeEvent(env: clauderc.app.protocol.Envelope): Any? {
        val body = env.body ?: return null
        return when (env.method) {
            Method.CHAT_ITEMS -> decode(body, ChatItemsEvent.serializer())?.takeIf { it.sessionId == sessionId && it.agentId == agentId }
            Method.CHAT_PENDING -> decode(body, ChatPendingEvent.serializer())?.takeIf { it.sessionId == sessionId && agentId == null }
            Method.CHAT_TASKS -> decode(body, ChatTasksEvent.serializer())?.takeIf { it.sessionId == sessionId && agentId == null }
            Method.CHAT_STATE -> decode(body, ChatStateEvent.serializer())?.takeIf { it.sessionId == sessionId && it.agentId == agentId }
            else -> null
        }
    }

    private fun <T> decode(body: kotlinx.serialization.json.JsonElement, s: kotlinx.serialization.KSerializer<T>): T? =
        runCatching { ProtocolJson.decodeFromJsonElement(s, body) }.getOrNull()

    private fun applyStatus(s: ChatUiState, state: SessionState, model: String, mode: String) = s.copy(
        state = state,
        model = model.ifEmpty { s.model },
        permissionMode = mode.ifEmpty { s.permissionMode },
        workingSinceMillis = if (state == SessionState.Working) s.workingSinceMillis ?: now() else null,
        waking = s.waking && state == SessionState.Stopped,
    )

    /** What the computer's screen shows while the session works: the status line and the reply drawn so far. */
    private fun ChatUiState.withScreen(state: SessionState, activity: String?, partial: String?): ChatUiState {
        val working = state == SessionState.Working
        return copy(
            activity = activity?.takeIf { working && it.isNotEmpty() },
            partial = if (working) nextPartial(this.partial, partial, items) { "partial-${this@ChatViewModel.cache.nextId()}" } else null,
        )
    }

    /** The agent's [limit]; a text the agent is newly set to send replaces what was typed unless the user has unsent edits or a toggle in flight. */
    private fun ChatUiState.withLimit(limit: Limit?, newerPush: Boolean = false): ChatUiState {
        if (this.limit?.resetsAt != limit?.resetsAt) {
            confirmedAutoResume = ChatCache.Outbox.Confirmed(limit?.autoResume)
            resumePageSeq = 0L
            deferredResumeFailure = null
        }
        val pagePending = resumePageSeq > outbox.resumeSettled
        if (!pagePending || newerPush) confirmedAutoResume.value = limit?.autoResume
        val keepPending = (pagePending || resuming?.isActive == true) && limit != null && this.limit?.resetsAt == limit.resetsAt
        val effective = if (keepPending) limit.copy(autoResume = this.limit.autoResume) else limit
        val set = effective?.autoResume?.text
        return copy(
            limit = effective,
            resumeText = if (!keepPending && set != null && set != this.limit?.autoResume?.text) set else resumeText,
        )
    }

    /** The agent's [cache]; preserves an optimistic keep-alive setting while a chat.keepAlive call is in flight. */
    private fun ChatUiState.withCache(cache: SessionCache?, newerPush: Boolean = false): ChatUiState {
        if (agentId != null) return this
        val pagePending = keepAlivePageSeq > outbox.keepAliveSettled
        if (!pagePending || newerPush || cache == null || cache.ttl == CacheTtl.FiveMinutes) confirmedKeepAlive.value = cache?.keepAlive
        val effective = if (pagePending && cache != null && cache.ttl != CacheTtl.FiveMinutes && this.cache != null) {
            cache.copy(keepAlive = this.cache.keepAlive)
        } else {
            cache
        }
        return copy(cache = effective)
    }

    private fun onPending(p: Pending?) {
        val old = _state.value.pending
        if (p == null && old != null && old.toolUseId != answered) {
            _messages.trySend("已在电脑上处理")
        }
        pendingNews++
        _state.update { it.copy(pending = p) }
    }

    private fun resetRevs() {
        stateRevEpoch++
        itemsRev = 0L
        stateRev = 0L
        pendingRev = 0L
        tasksRev = 0L
    }

    private fun open() {
        val events = mutableListOf<ChatItemsEvent>()
        openingItems = events
        val firstAtOpen = _state.value.items.firstOrNull()?.seq
        val openEpoch = stateRevEpoch
        viewModelScope.launch {
            try {
                val res = withContext(background) {
                    relay.call(Method.CHAT_OPEN, machineId, ChatOpenRequest(sessionId, agentId = agentId), ChatOpenRequest.serializer(), ChatOpenResponse.serializer())
                }
                val handbacks = res.handbacks.orEmpty()
                val savedHandbacks = if (agentId == null && drafts != null) outbox.draftLock.withLock {
                    drafts.handbacks(machineId, sessionId)
                } else emptyList()
                if (openingItems !== events) return@launch
                val pendingHandbackTexts = handbacks.map { it.text } + savedHandbacks.map { it.text }
                if (!res.subId.isNullOrEmpty()) subId = res.subId
                val rev = res.rev ?: 0L
                val itemsFresh = rev == 0L || rev >= itemsRev
                val stateFresh = rev == 0L || rev >= stateRev
                val pendingFresh = rev == 0L || rev >= pendingRev
                val tasksFresh = rev == 0L || rev >= tasksRev
                if (rev > 0L) {
                    if (itemsFresh) itemsRev = rev
                    if (stateFresh) {
                        stateRev = rev
                        outbox.statePushes++
                    }
                    if (pendingFresh) pendingRev = rev
                    if (tasksFresh) tasksRev = rev
                }
                val raw = mergeItems(emptyList(), res.items)
                val newer = if (rev == 0L) emptyList() else events.filter { it.rev!! > rev }.sortedBy { it.rev }
                val reset = newer.any { it.reset == true }
                val snap = replayItems(raw, newer)
                // A delivered message missing from the page came before it, e.g. while the page was closed.
                // Anchor pre-open sends before replay so a new push can settle them but an item in the raw snapshot cannot.
                // An uncertain send (disconnected mid-flight) is settled if present here, or returned to the composer if absent.
                val tip = raw.lastOrNull()?.seq ?: 0L
                val olderCutoff = raw.firstOrNull()?.seq?.takeIf { !reset && res.hasMore }
                val removedOlderPage = olderCutoff != null && firstAtOpen != null && firstAtOpen < olderCutoff &&
                    newer.isNotEmpty() && events.none { it.reset == true }
                val uncertainFound = mutableListOf<Outgoing>()
                val uncertainLost = mutableListOf<Outgoing>()
                fun atSnapshot(item: Outgoing): Outgoing = when {
                    // After a reset the snapshot's tip belongs to the old transcript.
                    item.beforeOpen -> item.copy(afterSeq = if (reset) 0L else maxOf(item.afterSeq, tip), beforeOpen = false)
                    reset -> item.copy(afterSeq = 0L)
                    else -> item
                }
                val before = outbox.outgoing.getAndUpdate { o ->
                    uncertainFound.clear()
                    uncertainLost.clear()
                    // A picture-only row can settle a lost reply, but cannot identify the device's original bytes.
                    val anchored = o.map(::atSnapshot)
                    val waiting = queueMessages(snap, anchored).filter { it.item != null }.mapNotNull { it.local?.id }.toSet()
                    val matched = matchOutgoing(anchored.filterNot { it.id in waiting }, snap, matchUncertainPictures = true).map { it.first.id }.toSet()
                    buildList {
                        for (item in o) {
                            when {
                                item.id in waiting && item.uncertain -> {
                                    uncertainFound += item
                                    add(atSnapshot(item).copy(queued = true, uncertain = false))
                                }
                                item.id in matched -> if (item.uncertain) uncertainFound += item
                                item.uncertain && item.text.isNotEmpty() && item.text in pendingHandbackTexts -> add(atSnapshot(item))
                                item.uncertain -> uncertainLost += item
                                item.delivered && !item.beforeOpen -> Unit
                                // It left the queue while the page was away: a command may be running, anything else was taken back.
                                item.queued && !item.beforeOpen && item.id !in waiting && (olderCutoff == null || item.afterSeq >= olderCutoff - 1) ->
                                    if (item.text.startsWith('/')) add(atSnapshot(item).copy(queued = false, delivered = true))
                                else -> add(atSnapshot(item))
                            }
                        }
                    }
                }.map(::atSnapshot)
                uncertainFound.forEach(::clearSettledDraft)
                val settled = before.filterNot { out -> outbox.outgoing.value.any { it.id == out.id } }
                val localImgs = rememberSentImages(settled, snap)
                if (pendingFresh) pendingNews++
                resetEpoch++
                _state.update {
                    val older = if (olderCutoff != null) it.items.filter { item -> item.seq < olderCutoff } else emptyList()
                    val nextItems = if (older.isEmpty()) snap else replayItems(mergeItems(older, raw), newer)
                    val nextHasMore = when {
                        reset -> false
                        older.isNotEmpty() || removedOlderPage -> it.hasMore
                        else -> res.hasMore
                    }
                    // A reply written, or a new turn started, while the page was away ends the old partial;
                    // the screen's partial is then judged against the items the snapshot brings.
                    val taker = takeOver(it.partial, snap)
                    val current = it.copy(
                        items = nextItems,
                        partial = if (taker != null || turnChanged(it.partial, snap)) null else it.partial,
                        keys = it.keys + listOfNotNull(taker?.let { t -> t.seq to it.partial!!.key }),
                    )
                    val withStatus = if (stateFresh) {
                        applyStatus(current, res.state, res.model, res.permissionMode)
                            .copy(unknownDialog = res.unknownDialog == true)
                            .withScreen(res.state, res.activity, res.partial)
                            // The snapshot is newer than the session list a pending edit started from.
                            .withLimit(res.limit, newerPush = true)
                            .withCache(res.cache, newerPush = true)
                    } else {
                        current
                    }
                    withStatus.copy(
                        loading = false,
                        opened = true,
                        items = nextItems,
                        hasMore = nextHasMore,
                        olderFailed = false,
                        pending = if (pendingFresh) res.pending else it.pending,
                        tasks = if (tasksFresh) (if (agentId == null) res.tasks.orEmpty() else emptyList()) else it.tasks,
                        wholeImages = it.wholeImages + localImgs,
                        outgoing = outbox.outgoing.value,
                        keys = current.keys + deliveredKeys(settled, snap),
                        deliveredBatch = emptyList(),
                    )
                }
                openingItems = null
                for (lost in uncertainLost) {
                    fail(lost, "消息没有送到，请重试", alreadyRemoved = true)
                }
                retryHandbacks(handbacks)
            } catch (e: RemoteException) {
                if (openEpoch != stateRevEpoch) return@launch
                if (e.code == ErrorCode.SESSION_NOT_FOUND) retryHandbacks(sessionMissing = true)
                val transient = e.code == ErrorCode.MACHINE_OFFLINE || e.code == ErrorCode.MACHINE_BUSY || e.code == ErrorCode.TIMEOUT
                _state.update { it.copy(loading = false, opened = if (transient) it.opened else true) }
                _messages.send(e.message ?: "打不开这个会话")
            } catch (e: Exception) {
                if (e is CancellationException && e !is TimeoutCancellationException) throw e
                // Network-like failures leave the chat unopened so reconnecting opens again.
                if (openEpoch != stateRevEpoch) return@launch
                _state.update { it.copy(loading = false) }
            } finally {
                if (openingItems === events) {
                    openingItems = null
                    if (events.isNotEmpty() && !cleared) {
                        applyItems(ChatItemsEvent(sessionId, replayItems(emptyList(), events.sortedBy { it.rev }), reset = events.any { it.reset == true }), reconcile = true)
                    }
                }
            }
            if (!_state.value.opened || agentId != null) return@launch
            runCatching {
                relay.call(Method.CHAT_COMMANDS, machineId, SessionIdRequest(sessionId), SessionIdRequest.serializer(), ChatCommandsResponse.serializer())
            }.onSuccess { r -> _state.update { it.copy(commands = r.commands) } }
        }
    }

    fun loadOlder() {
        val s = _state.value
        if (!s.opened || !s.hasMore || s.loadingOlder || s.items.isEmpty() || !s.online) return
        val epoch = resetEpoch
        _state.update { it.copy(loadingOlder = true, olderFailed = false) }
        viewModelScope.launch {
            val res = runCatching {
                withContext(background) {
                    relay.call(Method.CHAT_OPEN, machineId, ChatOpenRequest(sessionId, before = s.items.first().seq, agentId = agentId), ChatOpenRequest.serializer(), ChatOpenResponse.serializer())
                }
            }.getOrNull()
            _state.update {
                if (resetEpoch != epoch) it.copy(loadingOlder = false, olderFailed = false)
                else if (res == null) it.copy(loadingOlder = false, olderFailed = true)
                else it.copy(loadingOlder = false, olderFailed = false, items = mergeItems(res.items, it.items), hasMore = res.hasMore)
            }
        }
    }

    /**
     * Shows the message at once as a faded bubble and clears the composer; the bubble
     * gives way to the transcript's own item. A failed send takes the bubble back and
     * returns its text and pictures to the composer. The send and its bubble outlive the
     * page: one that fails after the page closed is reported by the next page of this session.
     */
    fun send(text: String): Boolean = send(text, command = false)

    /**
     * Sends `/fork` with [instruction], if any, as the composer would, leaving the composer's pictures and
     * the draft alone. The fork starts as a background session of its own; the page stays on this one.
     */
    fun fork(instruction: String): Boolean = send("/fork ${instruction.trim()}".trim(), command = true)

    /** [command] is a message from a dialog, not the composer: it takes no pictures and keeps no draft. */
    private fun send(text: String, command: Boolean): Boolean {
        val s = _state.value
        val images = if (command) emptyList() else s.attachments
        // While a rewind is under way the text would land in Claude Code's /rewind panel.
        if (!s.online || s.sending || s.rewinding || (text.isBlank() && images.isEmpty())) return false
        val stopped = s.state == SessionState.Stopped
        val out = Outgoing(
            cache.nextId(), text.trim(), images, afterSeq = s.items.lastOrNull()?.seq ?: 0,
            beforeOpen = !s.opened, draft = !command, sentWhileWorking = s.state == SessionState.Working,
        )
        outbox.outgoing.update { it + out }
        _state.update {
            it.copy(
                sending = true, waking = stopped, notice = null, outgoing = outbox.outgoing.value,
                attachments = if (command) it.attachments else emptyList(), attachError = if (command) it.attachError else null,
            )
        }
        val job = appScope.launch(start = CoroutineStart.UNDISPATCHED) { deliver(out, text, wake = stopped) }
        viewModelScope.launch {
            job.join()
            _state.update { it.copy(sending = false) }
        }
        return true
    }

    private suspend fun deliver(out: Outgoing, text: String, wake: Boolean) {
        try {
            outbox.draftLock.withLock {
                if (out.draft) {
                    // Until delivery is known, keep the sent text separate from any unapplied fragments.
                    outbox.saving?.cancel()
                    outbox.unsaved = null
                    outbox.keptDraft = out.copy(text = text)
                    initialDraft = null
                    if (_state.value.restore?.applyDraft != null) showDraftParts()
                    writeDraft("")
                }
            }
            val handbacks = retryHandbacks()
            if (handbacks != null) withTimeoutOrNull(5_000) { handbacks.join() }
            val images = withContext(background) { out.attachments.map { Image("image/jpeg", Base64.getEncoder().encodeToString(it.jpeg)) } }
            outbox.draftLock.withLock { outbox.sending[out.clientReqId] = out }
            val res = relay.call(
                Method.CHAT_SEND, machineId, ChatSendRequest(sessionId, text, images.ifEmpty { null }, clientReqId = out.clientReqId), ChatSendRequest.serializer(), ChatSendResponse.serializer(),
                timeoutMillis = SEND_IMAGES_TIMEOUT_MILLIS.takeIf { images.isNotEmpty() || wake },
            )
            outbox.draftLock.withLock {
                if (outbox.sending.remove(out.clientReqId) == null) return
                val queued = res.queued == true
                // A photo alone can settle after the acknowledgement, but cannot identify local bytes.
                outbox.outgoing.update { list ->
                    list.mapNotNull {
                        when {
                            it.id != out.id -> it
                            it.delivered -> it
                            else -> {
                                val ack = it.copy(queued = queued, delivered = !queued, uncertain = false)
                                if (ack.pictureOnly && !queued) settleOutgoing(listOf(ack), _state.value.items).singleOrNull() else ack
                            }
                        }
                    }
                }
                clearKeptDraft(out.clientReqId)
            }
        } catch (e: RemoteException) {
            if (e.code == ErrorCode.MACHINE_OFFLINE) {
                markUncertain(out, reopenIfOnline = false)
            } else {
                fail(out, e.message ?: "发送失败")
            }
        } catch (e: TimeoutCancellationException) {
            markUncertain(out, reopenIfOnline = true)
        } catch (e: IOException) {
            markUncertain(out, reopenIfOnline = false)
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            fail(out, "发送失败：${e.message}")
        }
    }

    /** Leaves the bubble pending confirmation without restoring the composer; the next chat.open snapshot decides its fate. */
    private fun markUncertain(out: Outgoing, reopenIfOnline: Boolean) {
        outbox.outgoing.update { o -> o.map { if (it.id == out.id) it.copy(uncertain = true) else it } }
        _state.update { it.copy(waking = false) }
        if (reopenIfOnline && _state.value.online && openingItems == null) open()
    }

    /** Pairs outgoing attachments with the agent-assigned ids in delivered items so opening them uses local bytes without chat.image. */
    private fun rememberSentImages(outgoing: List<Outgoing>, delivered: List<ChatItem>): Map<String, WholeImage> {
        val added = LinkedHashMap<String, WholeImage>()
        for ((o, item) in matchOutgoing(outgoing, delivered)) {
            if (o.pictureOnly || o.attachments.isEmpty() || item.images.isNullOrEmpty()) continue
            item.images.forEachIndexed { idx, img ->
                val id = img.id
                if (id != null && idx < o.attachments.size) {
                    added[id] = WholeImage(o.attachments[idx].jpeg, "image/jpeg")
                }
            }
        }
        if (added.isNotEmpty()) outbox.putLocalImages(added)
        return added
    }

    private fun clearSettledDraft(out: Outgoing) {
        appScope.launch(start = CoroutineStart.UNDISPATCHED) {
            outbox.draftLock.withLock {
                outbox.sending.remove(out.clientReqId)
                clearKeptDraft(out.clientReqId)
            }
        }
    }

    private suspend fun clearKeptDraft(reqId: String) {
        if (outbox.keptDraft?.clientReqId == reqId) {
            val base = draftBase()
            outbox.keptDraft = null
            writeDraft(base)
        }
    }

    private suspend fun fail(out: Outgoing, message: String, alreadyRemoved: Boolean = false) {
        outbox.draftLock.withLock {
            if (outbox.sending.remove(out.clientReqId) == null) return
            val local = alreadyRemoved || outbox.outgoing.getAndUpdate { o -> o.filter { it.id != out.id } }.any { it.id == out.id }
            if (local && out.draft && drafts != null && agentId == null) {
                val base = draftBase()
                if (outbox.keptDraft?.clientReqId == out.clientReqId) outbox.keptDraft = null
                mergeDraft(base, out.text, out.attachments)
                outbox.failed.update { it + SendFailure(message, null) }
            } else {
                clearKeptDraft(out.clientReqId)
                outbox.failed.update { it + SendFailure(message, out.takeIf { local }) }
            }
        }
    }

    private fun takeBack(f: SendFailure) {
        val out = f.out
        _state.update { s ->
            val nextRestore = if (out != null && out.text.isNotEmpty()) {
                val prev = s.restore
                val text = appendDraft(prev?.takeUnless { it.replace }?.text.orEmpty(), out.text)
                Restore(cache.nextId(), text, append = true)
            } else {
                s.restore
            }
            s.copy(
                waking = false,
                attachments = if (out != null) (out.attachments + s.attachments).fitting() else s.attachments,
                restore = nextRestore,
            )
        }
        _messages.trySend(f.message)
    }

    /** Each answer names the panel it was tapped on, by [toolUseId]. */
    fun allow(toolUseId: String) = answer(ChatAnswerRequest(sessionId, toolUseId, decision = Decision.ALLOW))

    fun deny(toolUseId: String) = answer(ChatAnswerRequest(sessionId, toolUseId, decision = Decision.DENY))

    fun answerQuestions(toolUseId: String, answers: List<Answer>) = answer(ChatAnswerRequest(sessionId, toolUseId, answers = answers))

    /**
     * Sends nothing when the tapped panel is no longer the session's request: it is already giving way to the new one.
     * Closes the panel at once; a refused answer brings it back unless the agent said anything about the panel meanwhile.
     */
    private fun answer(req: ChatAnswerRequest) {
        val asked = _state.value.pending?.takeIf { it.toolUseId == req.toolUseId } ?: return
        answered = req.toolUseId
        val seen = pendingNews
        _state.update { if (it.pending?.toolUseId == req.toolUseId) it.copy(pending = null, answering = true) else it }
        fun putBack() = _state.update { (if (it.pending == null && pendingNews == seen) it.copy(pending = asked) else it).copy(answering = false) }
        viewModelScope.launch {
            try {
                // Multi-question prompts with options, custom input and terminal redraw waits can exceed the default 30s.
                relay.call(
                    Method.CHAT_ANSWER,
                    machineId,
                    req,
                    ChatAnswerRequest.serializer(),
                    Empty.serializer(),
                    timeoutMillis = ANSWER_TIMEOUT_MILLIS,
                )
                _state.update { it.copy(answering = false) }
            } catch (e: RemoteException) {
                putBack()
                val text = when {
                    e.code == ErrorCode.PENDING_CHANGED && e.message?.contains("回答到一半") == true -> e.message!!
                    e.code == ErrorCode.PENDING_CHANGED -> "这个请求已经变了，看一下新的内容"
                    e.code == ErrorCode.SCREEN_UNRECOGNIZED -> e.message.orEmpty().ifBlank { "认不出电脑上的界面，请在终端视图里处理" }
                    else -> e.message ?: "回答失败"
                }
                _messages.send(text)
            } catch (e: Exception) {
                putBack()
                _messages.send("回答失败：${e.message}")
            }
        }
    }

    /** Fetches the whole result of a tool call cut to 8 KB, when its row opens; a failure is reported and the row stays as it was. */
    fun loadToolOutput(toolUseId: String) {
        val s = _state.value
        if (toolUseId in s.fullResults || toolUseId in s.fetchingResults) return
        if (!s.online) {
            _messages.trySend("离线时取不到全文")
            return
        }
        _state.update { it.copy(fetchingResults = it.fetchingResults + toolUseId) }
        viewModelScope.launch {
            val res = runCatching {
                withContext(background) {
                    relay.call(Method.CHAT_TOOL_OUTPUT, machineId, ChatToolOutputRequest(sessionId, toolUseId), ChatToolOutputRequest.serializer(), ToolResult.serializer())
                }
            }
            _state.update { s ->
                s.copy(
                    fetchingResults = s.fetchingResults - toolUseId,
                    fullResults = res.getOrNull()?.let { s.fullResults + (toolUseId to it) } ?: s.fullResults,
                )
            }
            res.exceptionOrNull()?.let { _messages.send((it as? RemoteException)?.message ?: "取不到全文") }
        }
    }

    /** Fetches a picture for the viewer, once; a failure marks it so the viewer can say so. */
    fun loadImage(id: String) {
        val s = _state.value
        if (viewerImageIds?.contains(id) == false || id in s.wholeImages || id in s.fetchingImages) return
        if (!s.online) {
            _state.update { it.copy(failedImages = it.failedImages + id) }
            return
        }
        _state.update { it.copy(fetchingImages = it.fetchingImages + id, failedImages = it.failedImages - id) }
        viewModelScope.launch {
            val whole = runCatching {
                fetchImage(id)
            }.getOrNull()
            _state.update { s ->
                val keep = viewerImageIds?.contains(id) != false
                s.copy(
                    fetchingImages = s.fetchingImages - id,
                    wholeImages = if (keep && whole != null && id !in s.wholeImages) s.wholeImages + (id to whole) else s.wholeImages,
                    failedImages = if (keep && whole == null) s.failedImages + id else s.failedImages,
                )
            }
        }
    }

    private suspend fun fetchImage(id: String): WholeImage = withContext(background) {
        val res = relay.call(Method.CHAT_IMAGE, machineId, ChatImageRequest(sessionId, id, agentId), ChatImageRequest.serializer(), ChatImageResponse.serializer())
        WholeImage(Base64.getDecoder().decode(res.data), res.mediaType)
    }

    /** Drops viewer downloads outside [nearby], leaving the chat's sent originals alone. */
    fun viewImage(id: String?, nearby: Set<String> = setOfNotNull(id)) {
        viewing = id
        viewerImageIds = nearby
        val sent = outbox.localImagesSnapshot()
        _state.update { s ->
            s.copy(
                wholeImages = s.wholeImages.filterKeys { it in nearby || it in sent },
                failedImages = s.failedImages.intersect(nearby),
                savedImages = if (id == null) emptySet() else s.savedImages,
            )
        }
    }

    /**
     * Saves [image] into the gallery as it came, from [local] bytes when the phone has them, else the ones chat.image
     * brought, in the format chat.image named. It runs on the app's scope, the saver writing on the IO threads, so
     * leaving the page does not stop it. A tap while it saves, or after it saved with the viewer still open, writes
     * nothing. Saved with the viewer open, on it or on another picture, its button has the tick and that is all; saved
     * after the viewer closed, the snackbar says so. A failure always does.
     */
    fun saveImage(image: ToolImage, local: ByteArray? = null) {
        val id = image.id
        val whole = _state.value.wholeImages[id]
        val bytes = local ?: whole?.bytes ?: return
        val saver = saver ?: return
        val before = _state.getAndUpdate { if (id in it.savingImages || id in it.savedImages) it else it.copy(savingImages = it.savingImages + id) }
        if (id in before.savingImages || id in before.savedImages) return
        appScope.launch {
            val ok = runCatching { saver.save(bytes, image.name, whole?.mediaType ?: image.mediaType) }.isSuccess
            val shown = viewing != null
            _state.update { it.copy(savingImages = it.savingImages - id, savedImages = if (ok && shown) it.savedImages + id else it.savedImages) }
            when {
                !ok -> _messages.trySend("保存失败")
                !shown -> _messages.trySend("已保存到相册")
            }
        }
    }

    fun sendNow() {
        val s = _state.value
        val through = sendThrough(s.queue)
        if (!s.showSendNow || s.sendingNow || through == null) return
        _state.update { it.copy(sendingNow = true) }
        viewModelScope.launch {
            val failed = "没能立即发送，还在排队"
            try {
                val response = relay.call(
                    Method.CHAT_SEND_NOW, machineId, ChatSendNowRequest(sessionId, through),
                    ChatSendNowRequest.serializer(), ChatSendNowResponse.serializer(),
                )
                if (response.sent != true) _messages.send(failed)
            } catch (e: Exception) {
                if (e is CancellationException && e !is TimeoutCancellationException) throw e
                _messages.send(if (e is RemoteException && e.code == ErrorCode.UNKNOWN_METHOD) "这台目标机的程序还不支持立即发送" else failed)
            } finally {
                _state.update { it.copy(sendingNow = false) }
            }
        }
    }

    fun interrupt() {
        if (interrupting || _state.value.sendingNow) return
        interrupting = true
        _state.update { it.copy(notice = INTERRUPTED) }
        appScope.launch {
            try {
                val res = relay.call(Method.CHAT_INTERRUPT, machineId, SessionIdRequest(sessionId), SessionIdRequest.serializer(), ChatInterruptResponse.serializer())
                if (res.handback != null) {
                    retryHandbacks(listOf(res.handback))
                } else if (!res.restored.isNullOrBlank()) {
                    outbox.draftLock.withLock {
                        val local = matchingSend(res.restored)
                        val base = settleHandback(local, res.restored)
                        mergeDraft(base, res.restored, emptyList())
                        showHandback()
                    }
                }
                res.notice?.takeIf { it.isNotBlank() }?.let(::reportHandback)
            } catch (e: Exception) {
                if (e is CancellationException && e !is TimeoutCancellationException) throw e
                _state.update { if (it.notice == INTERRUPTED) it.copy(notice = null) else it }
                val reason = "中断失败：${e.message}"
                if (cleared) onNotice(reason) else _messages.send(reason)
            } finally {
                interrupting = false
            }
        }
    }

    private fun retryHandbacks(announced: List<Handback> = emptyList(), sessionMissing: Boolean = false): Job? {
        val store = drafts ?: return null
        if (agentId != null) return null
        return appScope.launch(start = CoroutineStart.UNDISPATCHED) {
            if (announced.isNotEmpty()) outbox.draftLock.withLock {
                for (handback in announced) {
                    if (handback.id in outbox.finishedHandbacks) continue
                    store.putHandback(
                        machineId, sessionId,
                        HandbackRecord(handback.id, UUID.randomUUID().toString(), handback.text, handback.images.orEmpty(), matchingSend(handback.text)),
                    )
                }
            }
            outbox.handbackLock.withLock {
                val records = outbox.draftLock.withLock { store.handbacks(machineId, sessionId) }
                for (record in records) {
                    confirmHandback(store, record, sessionMissing)
                }
            }
        }
    }

    private suspend fun matchingSend(text: String): String? {
        if (text.isBlank()) return null
        return outbox.outgoing.value.lastOrNull {
            it.text == text.trim() && (it.delivered || it.queued || it.uncertain || it.clientReqId in outbox.sending)
        }?.clientReqId ?: outbox.sending.values.lastOrNull { it.text == text.trim() }?.clientReqId
            ?: drafts?.keptSend(machineId, sessionId)?.takeIf {
                outbox.keptDraft == null && outbox.unsaved == null && removeKeptText(draftBase(), text) != draftBase()
            }
    }

    private suspend fun confirmHandback(store: DraftStore, record: HandbackRecord, sessionMissing: Boolean) {
        val local = outbox.draftLock.withLock {
            (outbox.sending[record.localSend] ?: outbox.outgoing.value.firstOrNull { it.clientReqId == record.localSend })?.attachments.orEmpty()
        }
        val bytes = outbox.localImagesSnapshot()
        val images = record.images.mapIndexedNotNull { index, image ->
            try {
                val whole = bytes[image.id] ?: run {
                    if (record.text.isNotBlank()) local.getOrNull(index)?.let { return@mapIndexedNotNull it }
                    fetchImage(image.id)
                }
                val jpeg = if (whole.mediaType == "image/jpeg") whole.bytes else compressing.withLock { withContext(background) { compress(whole.bytes) } }
                Attachment(image.id, jpeg)
            } catch (e: Exception) {
                if (e is CancellationException && e !is TimeoutCancellationException) throw e
                null
            }
        }
        val reserved = outbox.draftLock.withLock {
            val all = outbox.draftPage?.state?.value?.attachments.orEmpty() + outbox.returnedImages + images
            if (all.fitting().size != all.size) {
                reportHandback("附件放不下，原话还在电脑上，删掉一些附件后重新打开会话")
                false
            } else {
                outbox.reservedHandbackBytes = images.bytes
                true
            }
        }
        if (!reserved) return
        val query = images.size != record.images.size
        try {
            if (sessionMissing) {
                confirmMissingHandback(store, record, images)
                return
            }
            repeat(4) { attempt ->
                val result = try {
                    requestHandback(record, query)
                } catch (e: RemoteException) {
                    if (query || e.code != ErrorCode.INTERNAL && e.code != ErrorCode.NOT_DELIVERED) throw e
                    val status = requestHandback(record, query = true)
                    if (status.result == HandbackResult.PENDING) {
                        if (attempt < 3) delay(2_000)
                        return@repeat
                    }
                    status
                }
                finishHandback(store, record, images, result)
                return
            }
            reportHandback("未确认交还，可重新打开会话核对")
        } catch (e: RemoteException) {
            when (e.code) {
                ErrorCode.SESSION_NOT_FOUND -> confirmMissingHandback(store, record, images)
                ErrorCode.UNKNOWN_METHOD -> finishHandback(store, record, images, ChatHandbackResponse(HandbackResult.UNKNOWN))
            }
        } catch (_: TimeoutCancellationException) {
        } catch (_: IOException) {
        } finally {
            outbox.draftLock.withLock { outbox.reservedHandbackBytes = 0 }
        }
    }

    // The agent can still own the claim result after the session disappears.
    private suspend fun confirmMissingHandback(store: DraftStore, record: HandbackRecord, images: List<Attachment>) {
        val result = try {
            requestHandback(record, query = false)
        } catch (e: RemoteException) {
            if (e.code != ErrorCode.SESSION_NOT_FOUND && e.code != ErrorCode.UNKNOWN_METHOD) return
            ChatHandbackResponse(HandbackResult.UNKNOWN)
        } catch (_: TimeoutCancellationException) {
            return
        } catch (_: IOException) {
            return
        }
        finishHandback(store, record, images, result)
    }

    private suspend fun requestHandback(record: HandbackRecord, query: Boolean): ChatHandbackResponse = relay.call(
        Method.CHAT_HANDBACK, machineId, ChatHandbackRequest(sessionId, record.id, record.claim, query.takeIf { it }),
        ChatHandbackRequest.serializer(), ChatHandbackResponse.serializer(),
    )

    private suspend fun finishHandback(store: DraftStore, record: HandbackRecord, images: List<Attachment>, res: ChatHandbackResponse) {
        when (res.result) {
            HandbackResult.TAKEN, HandbackResult.UNKNOWN -> outbox.draftLock.withLock {
                val base = settleHandback(record.localSend, record.text)
                val part = DraftPart(record.text)
                if (store.mergeHandback(machineId, sessionId, record.id, draftWithNewPart(base, part), outbox.keptDraft?.clientReqId)) {
                    outbox.finishedHandbacks += record.id
                    outbox.reservedHandbackBytes = 0
                    addDraftPart(base, part, images)
                    showHandback()
                    if (images.size < record.images.size) reportHandback("图没能找回")
                }
            }
            HandbackResult.VOID -> outbox.draftLock.withLock {
                val reqId = record.localSend
                val ownsDraft = reqId != null && (outbox.keptDraft?.clientReqId == reqId || store.keptSend(machineId, sessionId) == reqId)
                val base = settleHandback(reqId, record.text)
                if (ownsDraft) {
                    store.mergeHandback(machineId, sessionId, record.id, draftWithParts(base), outbox.keptDraft?.clientReqId)
                    outbox.draftBase = base
                    outbox.draftPage?.showDraftParts()
                } else {
                    store.removeHandback(machineId, sessionId, record.id)
                }
                outbox.finishedHandbacks += record.id
                reportHandback("这条原话已经处理过了")
            }
            HandbackResult.PENDING -> reportHandback("原话还在电脑输入框里")
        }
        res.notice?.takeIf { it.isNotBlank() }?.let(::reportHandback)
    }

    private suspend fun settleHandback(reqId: String?, text: String): String {
        val base = draftBase()
        if (reqId == null) return base
        outbox.sending.remove(reqId)
        outbox.outgoing.update { list -> list.filterNot { it.clientReqId == reqId } }
        if (outbox.keptDraft?.clientReqId == reqId) {
            outbox.keptDraft = null
            return base
        }
        // On restart, distinguish the retained send from independently typed text with the same words.
        if (outbox.unsaved != null || outbox.draftParts.isNotEmpty() || drafts?.keptSend(machineId, sessionId) != reqId) return base
        val remaining = removeKeptText(base, text)
        if (remaining != base && outbox.draftPage?.initialDraft == base) outbox.draftPage?.initialDraft = remaining
        return remaining
    }

    private fun reportHandback(text: String) {
        val page = outbox.draftPage?.takeUnless { it.cleared }
        if (page == null) onNotice(text) else page._messages.trySend(text)
    }

    fun loadModels() {
        _state.update { it.copy(models = null, modelsError = null) }
        viewModelScope.launch {
            try {
                val res = relay.call(Method.CHAT_MODELS, machineId, SessionIdRequest(sessionId), SessionIdRequest.serializer(), ChatModelsResponse.serializer())
                _state.update { it.copy(models = res.models) }
            } catch (e: RemoteException) {
                _state.update {
                    it.copy(models = emptyList(), modelsError = if (e.code == ErrorCode.UNKNOWN_METHOD) "这台目标机的程序还不支持切换模型" else e.message)
                }
            } catch (e: Exception) {
                _state.update { it.copy(models = emptyList(), modelsError = "读不到模型列表") }
            }
        }
    }

    /** Shows the picked model at once; chat.state later brings the transcript's model id. */
    fun setModel(option: ModelOption) {
        val before = _state.value
        val label = option.label.ifEmpty { option.id }
        val request = ChatSetModelRequest(sessionId, option.id)
        _state.update { s -> s.copy(model = label, models = s.models?.map { it.copy(current = it.id == option.id) }) }
        appScope.launch(Dispatchers.Main.immediate) {
            try {
                relay.call(Method.CHAT_SET_MODEL, machineId, request, ChatSetModelRequest.serializer(), Empty.serializer())
            } catch (e: Exception) {
                if (e is CancellationException && e !is TimeoutCancellationException) throw e
                val reason = "切换模型失败：${e.message}"
                if (cleared) {
                    onNotice(reason)
                } else {
                    _state.update { s -> if (s.model == label) s.copy(model = before.model, models = before.models) else s }
                    _messages.send(reason)
                }
            }
        }
    }

    /**
     * Rewinds the session to before the user's message [item] through Claude Code's /rewind panel,
     * taking back what [restore] names. Taking the conversation back puts the message into the composer
     * in place of what is there; the agent takes the messages away itself. The snackbar shows what the
     * agent says went wrong after a rewind, and why one failed, while [rewindFailed] tells the page to
     * open the terminal view on the main thread to look or do it by hand.
     */
    fun rewind(item: ChatItem, restore: String) {
        val uuid = item.uuid ?: return
        if (_state.value.rewinding || !_state.value.online) return
        _state.update { it.copy(rewinding = true) }
        appScope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                val sentDraft = if (restore == RewindRestore.CODE) null else outbox.draftLock.withLock {
                    draftBase() to outbox.draftEdits
                }
                val res = relay.call(
                    Method.CHAT_REWIND, machineId, ChatRewindRequest(sessionId, uuid, restore),
                    ChatRewindRequest.serializer(), ChatRewindResponse.serializer(), timeoutMillis = CHAT_REWIND_TIMEOUT_MILLIS,
                )
                if (sentDraft != null) outbox.draftLock.withLock {
                    val base = draftBase()
                    val unchanged = base == sentDraft.first && outbox.draftEdits == sentDraft.second
                    mergeDraft(if (unchanged) "" else base, item.text.orEmpty(), emptyList(), prepend = true)
                }
                _state.update { it.copy(rewinding = false) }
                val note = when {
                    res.notice != null -> res.notice
                    restore == RewindRestore.CODE -> "代码已回到这条消息之前"
                    cleared -> "已回溯，原消息已放进草稿"
                    else -> null
                }
                if (note != null) {
                    if (cleared) onNotice(note) else _messages.send(note)
                }
            } catch (e: Exception) {
                if (e is CancellationException && e !is TimeoutCancellationException) throw e
                val reason = "没能回溯：${e.message}"
                _state.update { it.copy(rewinding = false) }
                if (cleared) {
                    onNotice(reason)
                } else {
                    _messages.send(reason)
                    if (e is RemoteException && e.code == ErrorCode.REWIND_FAILED) _rewindFailed.send(reason)
                }
            }
        }
    }

    fun setPermissionMode(mode: String) {
        if (!outbox.switchingMode.compareAndSet(expect = false, update = true)) return
        val request = ChatSetPermissionModeRequest(sessionId, mode)
        val sentRev = stateRev
        val sentEpoch = stateRevEpoch
        appScope.launch(Dispatchers.Main.immediate) {
            try {
                relay.call(Method.CHAT_SET_PERMISSION_MODE, machineId, request, ChatSetPermissionModeRequest.serializer(), Empty.serializer())
                if (!cleared && stateRevEpoch == sentEpoch && stateRev == sentRev) {
                    _state.update { it.copy(permissionMode = request.mode) }
                }
            } catch (e: Exception) {
                if (e is CancellationException && e !is TimeoutCancellationException) throw e
                val reason = "切换权限模式失败：${e.message}"
                if (cleared) onNotice(reason) else _messages.send(reason)
            } finally {
                outbox.switchingMode.value = false
            }
        }
    }

    /**
     * Checks the original's size before compressing and the total after; [read] loads the original bytes.
     * Pictures are compressed one at a time, as a big photo decodes to tens of MB, and so keep the order they were picked in.
     */
    fun addImage(name: String, sizeBytes: Long, read: suspend () -> ByteArray) {
        if (sizeBytes > ChatLimits.MAX_IMAGE_BYTES) {
            _state.update { it.copy(attachError = "$name 有 ${"%.1f".format(sizeBytes / 1048576.0)} MB，超过 10 MB，没有添加") }
            return
        }
        viewModelScope.launch {
            val jpeg = runCatching { compressing.withLock { withContext(background) { compress(read()) } } }.getOrNull()
            outbox.draftLock.withLock {
                val reserved = outbox.returnedImages.bytes + outbox.reservedHandbackBytes
                _state.update {
                    when {
                        jpeg == null -> it.copy(attachError = "$name 读不出来，没有添加")
                        it.attachments.bytes + reserved + jpeg.size > ChatLimits.MAX_IMAGES_TOTAL_BYTES ->
                            it.copy(attachError = "图片加起来超过 ${ChatLimits.MAX_IMAGES_TOTAL_BYTES shr 20} MB，$name 没有添加")
                        else -> it.copy(attachments = it.attachments + Attachment(name, jpeg), attachError = null)
                    }
                }
            }
        }
    }

    fun removeImage(id: Long) = _state.update { s -> s.copy(attachments = s.attachments.filter { it.id != id }, attachError = null) }

    /** Registers or unregisters this page as foreground so failures use onNotice while paused on the back stack. */
    internal fun setForeground(foreground: Boolean) {
        if (agentId != null) return
        if (foreground) {
            if (!cleared) outbox.activePage = this
        } else {
            if (outbox.activePage === this) outbox.activePage = null
        }
    }

    /**
     * Turns on or off the message the agent sends once the usage limit is lifted, with the typed text. The
     * switch moves at once and goes back if the agent refuses.
     */
    fun setAutoResume(on: Boolean) {
        val s = _state.value
        val limit = s.limit ?: return
        val text = s.resumeText.trim()
        if (!s.online || (on && text.isEmpty())) return
        resuming?.cancel()
        deferredResumeFailure = null
        val seq = ++outbox.resumeSeq
        resumePageSeq = seq
        untouchedResumeText = text.takeIf { it == limit.autoResume?.text }
        _state.update { it.copy(limit = limit.copy(autoResume = if (on) AutoResume(text, limit.resetsAt.plusSeconds(RESUME_DELAY_SECONDS)) else null)) }
        outbox.resumeOps.trySend(ChatCache.Outbox.AutoResumeOp(seq, on, text, limit.resetsAt, confirmedAutoResume, onNotice))
        outbox.ensureResumeRunner(appScope, relay, machineId, sessionId)
    }

    internal fun onAutoResumeSuccess(resetsAt: Instant, limit: Limit?, latest: Boolean, fresh: Boolean) {
        if (_state.value.limit?.resetsAt != resetsAt || (!latest && resumePageSeq <= outbox.resumeSettled)) return
        if (fresh && (limit == null || limit.resetsAt == resetsAt)) confirmedAutoResume.value = limit?.autoResume
        if (latest && resuming?.isActive != true) {
            // A stale reply is replaced by what the newer state confirmed.
            _state.update { it.withLimit(if (fresh) limit else it.limit?.copy(autoResume = confirmedAutoResume.value)) }
        }
    }

    internal fun rollbackAutoResume(seq: Long, resetsAt: Instant, reason: String): Boolean {
        // Only undo optimistic state that this page instance itself displayed.
        if (resumePageSeq != seq || _state.value.limit?.resetsAt != resetsAt) return true
        if (resuming?.isActive == true) {
            deferredResumeFailure = ResumeFailure(resetsAt, reason)
            return false
        }
        val confirmed = confirmedAutoResume.value
        _state.update {
            // Only the switch failed: show the text the agent will send instead of the one kept during the request.
            val keptText = untouchedResumeText != null && it.resumeText.trim() == untouchedResumeText
            it.copy(
                limit = it.limit?.copy(autoResume = confirmed),
                resumeText = if (keptText && confirmed != null) confirmed.text else it.resumeText,
            )
        }
        return true
    }

    internal suspend fun showSettingFailure(reason: String) {
        _messages.send(reason)
    }

    /** The text to send once the limit is lifted was edited; while the auto-send is on, it goes to the agent once typing pauses. */
    fun typedResume(text: String) {
        _state.update { it.copy(resumeText = text) }
        resuming?.cancel()
        if (text.isBlank()) {
            deferredResumeFailure?.takeIf { it.resetsAt == _state.value.limit?.resetsAt }?.let { failure ->
                deferredResumeFailure = null
                _state.update { it.copy(limit = it.limit?.copy(autoResume = confirmedAutoResume.value)) }
                if (outbox.activePage === this) viewModelScope.launch { showSettingFailure(failure.reason) }
                else onNotice(failure.reason)
            }
            return
        }
        if (_state.value.limit?.autoResume == null) return
        resuming = viewModelScope.launch {
            delay(DRAFT_SAVE_MILLIS)
            setAutoResume(true)
        }
    }

    /**
     * Changes the session's cache keep-alive mode or lead time. Shows the new choice at once,
     * sends chat.keepAlive in order, drops stale replies and rolls back with the agent's error on failure.
     */
    fun setKeepAlive(mode: KeepAliveMode, leadMinutes: Int? = null) {
        val s = _state.value
        val current = s.cache ?: return
        if (!s.online || agentId != null || current.ttl == CacheTtl.FiveMinutes) return
        val curKeep = current.keepAlive
        val curMode = curKeep?.mode ?: KeepAliveMode.Off
        val curLead = curKeep?.leadMinutes?.takeIf { it in 1..50 } ?: DEFAULT_KEEP_ALIVE_LEAD_MINUTES
        val lead = (leadMinutes ?: curLead).coerceIn(1, 50)
        if (curMode == mode && (mode == KeepAliveMode.Off || curLead == lead)) return
        val seq = ++outbox.keepAliveSeq
        keepAlivePageSeq = seq
        val until = when {
            mode == KeepAliveMode.Off || mode == KeepAliveMode.Always -> null
            mode == curMode && curKeep?.until != null -> curKeep.until
            else -> Instant.ofEpochMilli(now() + keepAliveHours(mode) * 3_600_000L)
        }
        val nextKeep = KeepAlive(
            mode = mode,
            leadMinutes = lead,
            until = until,
            last = curKeep?.last,
            ended = null,
        )
        _state.update { it.copy(cache = current.copy(keepAlive = nextKeep)) }
        outbox.keepAliveOps.trySend(ChatCache.Outbox.KeepAliveOp(seq, mode, if (mode == KeepAliveMode.Off) null else lead, confirmedKeepAlive, onNotice))
        outbox.ensureKeepAliveRunner(appScope, relay, machineId, sessionId)
    }

    internal fun onKeepAliveSuccess(cache: SessionCache?, latest: Boolean, fresh: Boolean) {
        val shown = _state.value.cache ?: return
        if (shown.ttl == CacheTtl.FiveMinutes || (!latest && keepAlivePageSeq <= outbox.keepAliveSettled)) return
        if (fresh) confirmedKeepAlive.value = cache?.keepAlive
        // A stale reply is replaced by what the newer state confirmed.
        if (latest) _state.update { it.withCache(if (fresh) cache else it.cache?.copy(keepAlive = confirmedKeepAlive.value)) }
    }

    internal fun rollbackKeepAlive(seq: Long, rollback: KeepAlive?) {
        // Only undo optimistic state that this page instance itself displayed.
        if (keepAlivePageSeq != seq) return
        _state.update { cur ->
            val shown = cur.cache ?: return@update cur
            if (shown.ttl == CacheTtl.FiveMinutes) cur
            else cur.copy(cache = shown.copy(keepAlive = rollback))
        }
    }

    /** Steps keep-alive lead minutes by [delta] against the latest pending state so rapid taps accumulate. */
    fun stepKeepAliveLead(delta: Int) {
        val current = _state.value.cache ?: return
        val curKeep = current.keepAlive ?: return
        if (curKeep.mode == KeepAliveMode.Off) return
        val curLead = curKeep.leadMinutes.takeIf { it in 1..50 } ?: DEFAULT_KEEP_ALIVE_LEAD_MINUTES
        val nextLead = (curLead + delta).coerceIn(1, 50)
        if (nextLead == curLead) return
        setKeepAlive(curKeep.mode, nextLead)
    }

    private fun keepAliveHours(mode: KeepAliveMode): Long = when (mode) {
        KeepAliveMode.OneHour -> 1L
        KeepAliveMode.ThreeHours -> 3L
        KeepAliveMode.EightHours -> 8L
        else -> 0L
    }

    /**
     * Starts a session in a new git worktree [name] of the directory this session is listed under, with this
     * session's own launch flags and environment and [prompt] as its first message; [created] then brings its id.
     */
    fun createWorktree(name: String, prompt: String) {
        val s = _state.value
        val session = s.session ?: return
        if (!s.online || s.creatingWorktree) return
        if (!WORKTREE_NAME.matches(name)) {
            _state.update { it.copy(worktreeError = WORKTREE_NAME_RULE) }
            return
        }
        _state.update { it.copy(creatingWorktree = true, worktreeError = null) }
        appScope.launch {
            val request = SessionCreateRequest(
                fromSession = session.id,
                cwd = session.dir ?: session.cwd,
                prompt = prompt.trim().ifEmpty { null },
                worktree = name,
                clientReqId = java.util.UUID.randomUUID().toString(),
            )
            try {
                val res = relay.call(
                    Method.SESSION_CREATE, machineId, request, SessionCreateRequest.serializer(), SessionCreateResponse.serializer(),
                    timeoutMillis = CREATE_SESSION_TIMEOUT_MILLIS,
                )
                fleet.refresh(machineId)
                _state.update { it.copy(creatingWorktree = false) }
                if (cleared) onNotice("新 worktree 会话已启动") else _created.send(res.sessionId)
            } catch (e: RemoteException) {
                val msg = e.message ?: "新建失败"
                _state.update { it.copy(creatingWorktree = false, worktreeError = msg) }
                if (cleared) onNotice(msg)
            } catch (e: Exception) {
                val msg = "新建失败：${e.message}"
                _state.update { it.copy(creatingWorktree = false, worktreeError = msg) }
                if (cleared) onNotice(msg)
            }
        }
    }

    /** The worktree dialog closed or its name changed: its last failure goes. */
    fun clearWorktreeError() = _state.update { it.copy(worktreeError = null) }

    /** The composer's text changed: kept as the draft once typing pauses for half a second. */
    fun typed(text: String) {
        if (drafts == null || agentId != null) return
        appScope.launch(start = CoroutineStart.UNDISPATCHED) {
            outbox.draftLock.withLock {
                // A newer page of this session that has closed leaves the draft to the page it uncovered.
                if (outbox.draftPage == null && !cleared) outbox.draftPage = this@ChatViewModel
                if (outbox.draftPage !== this@ChatViewModel) return@withLock
                outbox.unsaved = text
                outbox.draftEdits++
                val uncovered = outbox.draftParts.isNotEmpty() && _state.value.restore == null
                if (initialDraft != null || uncovered) {
                    initialDraft = null
                    showDraftParts()
                }
                saveDraftAfter(DRAFT_SAVE_MILLIS)
            }
        }
    }

    /** The composer has dealt with the [Restore] of [id]: it goes, so the page shown again does not put it back. */
    fun restored(id: Long) = _state.update { if (it.restore?.id == id) it.copy(restore = null) else it }

    // All draft helpers below run under draftLock. The persisted text includes parts the UI has not applied yet.
    private suspend fun draftBase(): String = outbox.unsaved ?: when {
        outbox.keptDraft != null || outbox.draftParts.isNotEmpty() -> outbox.draftBase
        else -> drafts?.draft(machineId, sessionId)?.first().orEmpty()
    }

    private fun draftWithParts(base: String, parts: List<DraftPart> = outbox.draftParts) =
        appendDraft(outbox.keptDraft?.text.orEmpty(), parts.fold(base) { text, part -> part.applyTo(text) })

    private suspend fun writeDraft(base: String) {
        drafts?.set(machineId, sessionId, draftWithParts(base), keptSend = outbox.keptDraft?.clientReqId)
        outbox.draftBase = base
    }

    private suspend fun flushDraft() {
        val text = outbox.unsaved ?: return
        writeDraft(text)
        outbox.unsaved = null
    }

    private fun saveDraftAfter(millis: Long) {
        outbox.saving?.cancel()
        outbox.saving = appScope.launch {
            delay(millis)
            outbox.draftLock.withLock { flushDraft() }
        }
    }

    private suspend fun mergeDraft(base: String, text: String, images: List<Attachment>, prepend: Boolean = false) {
        val part = DraftPart(text, prepend)
        drafts?.set(machineId, sessionId, draftWithNewPart(base, part), keptSend = outbox.keptDraft?.clientReqId)
        addDraftPart(base, part, images)
    }

    private fun draftWithNewPart(base: String, part: DraftPart) = draftWithParts(base, outbox.draftParts + part)

    private fun addDraftPart(base: String, part: DraftPart, images: List<Attachment>) {
        outbox.draftBase = base
        outbox.unsaved = null
        outbox.saving?.cancel()
        if (part.text.isNotBlank() || part.prepend) outbox.draftParts += part
        outbox.returnedImages += images
        val page = outbox.draftPage
        if (page != null && !page.cleared) {
            page.showDraftParts()
        } else {
            val all = outbox.returnedImages
            outbox.returnedImages = all.fitting()
            if (outbox.returnedImages.size < all.size) reportHandback("图没能找回")
        }
    }

    private fun showDraftParts() {
        if (cleared) return
        val parts = outbox.draftParts.toList()
        val initial = initialDraft.orEmpty()
        val restore = if (initial.isBlank() && parts.isEmpty()) null else {
            val id = cache.nextId()
            val replace = parts.any { it.prepend }
            fun rewoundText() = parts.fold(outbox.unsaved ?: outbox.draftBase) { text, part -> part.applyTo(text) }
            val text = when {
                replace -> rewoundText()
                parts.isNotEmpty() -> parts.joinToString("\n") { it.text }
                else -> initial
            }
            Restore(id, text, replace = replace, append = parts.isNotEmpty() && !replace, initialText = initial) { apply ->
                outbox.draftLock.withLock {
                    if (cleared || outbox.draftPage !== this || _state.value.restore?.id != id) return@withLock
                    val current = _state.value.restore!!
                    val text = apply(if (replace) current.copy(text = rewoundText()) else current)
                    initialDraft = null
                    _state.update { it.copy(restore = null) }
                    if (text != null) {
                        outbox.consumed(parts.size, text)
                        saveDraftAfter(0)
                    }
                }
            }
        }
        val images = outbox.returnedImages
        outbox.returnedImages = emptyList()
        _state.update { s ->
            val all = s.attachments + images
            val fitting = all.fitting()
            s.copy(restore = restore, attachments = fitting, attachError = if (fitting.size < all.size) "图没能找回" else s.attachError)
        }
    }

    private fun showHandback() {
        val page = outbox.draftPage?.takeUnless { it.cleared }
        page?._state?.update { if (it.notice == INTERRUPTED) it.copy(notice = null) else it }
        if (page == null) onNotice("已中断，原消息已放进草稿")
    }

    override fun onCleared() {
        cleared = true
        if (outbox.livePage === this) outbox.livePage = null
        if (outbox.activePage === this) outbox.activePage = null
        // Leaving the page keeps what was typed in the last half second too.
        appScope.launch(start = CoroutineStart.UNDISPATCHED) {
            outbox.draftLock.withLock {
                if (outbox.draftPage === this@ChatViewModel) {
                    outbox.draftPage = null
                    flushDraft()
                }
            }
        }
        val s = _state.value
        if (s.items.isNotEmpty()) {
            val kept = s.items.takeLast(ChatCache.KEEP)
            cache.put(cacheKey, ChatCache.Entry(kept, s.hasMore || kept.size < s.items.size, s.state, s.model, s.permissionMode, s.workingSinceMillis))
        }
        val closeSubId = subId
        appScope.launch {
            runCatching { relay.call(Method.CHAT_CLOSE, machineId, ChatCloseRequest(sessionId, agentId, closeSubId), ChatCloseRequest.serializer(), Empty.serializer()) }
        }
    }
}

private const val INTERRUPTED = "已中断"

/** How long typing pauses before the composer's text is kept as the draft. */
const val DRAFT_SAVE_MILLIS = 500L

/** What the agent sends once a usage limit is lifted, unless changed. */
const val RESUME_TEXT = "继续"

/** The agent sends a minute after the reset, so the message does not land on its edge and get refused. */
private const val RESUME_DELAY_SECONDS = 60L

/** Answering a multi-question prompt with custom text and terminal redraws can take longer than the default 30s. */
const val ANSWER_TIMEOUT_MILLIS = 90_000L

/** A message with pictures waits longer: up to 11 MB to upload, and the agent pastes each picture with a pause. */
const val SEND_IMAGES_TIMEOUT_MILLIS = 120_000L

/** How long chat.rewind may take: the agent gives a rewind 90 s up to its last Enter, then clears the input box. */
const val CHAT_REWIND_TIMEOUT_MILLIS = 120_000L

/** A worktree name session.create takes, as the agent checks it. */
val WORKTREE_NAME = Regex("^[A-Za-z0-9_][A-Za-z0-9._-]{0,63}$")

const val WORKTREE_NAME_RULE = "只能用字母、数字、点、横线和下划线，不能以点或横线开头"

/** The name the worktree dialog suggests: 「wt-」 and the month, day, hour and minute, e.g. 「wt-1119-1530」. */
fun worktreeName(now: java.time.LocalDateTime): String = "wt-%02d%02d-%02d%02d".format(now.monthValue, now.dayOfMonth, now.hour, now.minute)
