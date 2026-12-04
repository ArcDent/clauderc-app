package clauderc.app.chat

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewModelScope
import clauderc.app.data.DraftStore
import clauderc.app.data.Fleet
import clauderc.app.net.ConnectionState
import clauderc.app.net.NotConnectedException
import clauderc.app.net.RemoteException
import clauderc.app.protocol.ChatHandbackRequest
import clauderc.app.protocol.ChatHandbackResponse
import clauderc.app.protocol.ChatImageRequest
import clauderc.app.protocol.ChatImageResponse
import clauderc.app.protocol.ChatInterruptResponse
import clauderc.app.protocol.ChatItem
import clauderc.app.protocol.ChatItemsEvent
import clauderc.app.protocol.ChatOpenResponse
import clauderc.app.protocol.ChatSendRequest
import clauderc.app.protocol.ErrorCode
import clauderc.app.protocol.Handback
import clauderc.app.protocol.HandbackImage
import clauderc.app.protocol.HandbackResult
import clauderc.app.protocol.ItemKind
import clauderc.app.protocol.Method
import clauderc.app.protocol.ProtocolJson
import clauderc.app.protocol.SessionState
import clauderc.app.testing.FakeRelay
import clauderc.app.testing.decode
import clauderc.app.testing.eventually
import java.util.Base64
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

@OptIn(ExperimentalCoroutinesApi::class)
class HandbackTest {
    @get:Rule val tmp = TemporaryFolder()
    private val dispatcher = UnconfinedTestDispatcher()
    private val relay = FakeRelay()
    private val notices = Channel<String>(Channel.UNLIMITED)
    private val pages = mutableListOf<ViewModelStore>()
    private val pageJobs = mutableListOf<Job>()
    private var appScope = CoroutineScope(dispatcher + Job())
    private var cache = ChatCache()
    private var disk = CoroutineScope(Dispatchers.IO + Job())
    private lateinit var drafts: DraftStore
    private val file get() = tmp.root.resolve("drafts.preferences_pb")
    private val original = Handback("boot-1", "写一篇文章")
    private val pictures = original.copy(images = listOf(HandbackImage("jpg", "image/jpeg"), HandbackImage("png", "image/png")))
    private val item = ChatItem(1, ItemKind.USER, text = original.text)
    private val jpeg = byteArrayOf(-1, -40, -1)
    private val png = byteArrayOf(-119, 80, 78, 71)

    @Before fun setUp() {
        Dispatchers.setMain(dispatcher)
        drafts = openStore()
        open(items = listOf(item))
        offer(original)
        answer(HandbackResult.TAKEN)
    }

    @After fun tearDown() {
        pages.forEach { it.clear() }
        appScope.cancel()
        // A page woken by the draft store on another thread must not outlive the main dispatcher.
        runBlocking { pageJobs.joinAll() }
        disk.cancel()
        Dispatchers.resetMain()
    }

    private fun openStore(file: java.io.File = this.file) = DraftStore(PreferenceDataStoreFactory.create(scope = disk, produceFile = { file }))

    private fun page(cache: ChatCache = this.cache, drafts: DraftStore = this.drafts): Pair<ViewModelStore, ChatViewModel> {
        val store = ViewModelStore().also { pages += it }
        val vm = ViewModelProvider(store, object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T = ChatViewModel(
                "m", "s", relay, Fleet(relay, appScope), appScope, cache = cache, background = dispatcher, drafts = drafts,
                compress = { check(it.contentEquals(png)); jpeg }, onNotice = { notices.trySend(it) },
            ) as T
        })[ChatViewModel::class.java]
        pageJobs += vm.viewModelScope.coroutineContext[Job]!!
        return store to vm
    }

    private suspend fun restartApp() {
        appScope.coroutineContext[Job]!!.cancelAndJoin()
        pages.forEach { it.clear() }
        disk.coroutineContext[Job]!!.cancelAndJoin()
        appScope = CoroutineScope(dispatcher + Job())
        disk = CoroutineScope(Dispatchers.IO + Job())
        cache = ChatCache()
        drafts = openStore()
    }

    private fun open(vararg handbacks: Handback, items: List<ChatItem> = emptyList(), state: SessionState = SessionState.Idle) =
        relay.respond(Method.CHAT_OPEN, ChatOpenResponse.serializer(), ChatOpenResponse(items = items, state = state, handbacks = handbacks.toList()))

    private fun offer(handback: Handback) =
        relay.respond(Method.CHAT_INTERRUPT, ChatInterruptResponse.serializer(), ChatInterruptResponse(handback = handback))

    private fun result(value: String, notice: String? = null) =
        ProtocolJson.encodeToJsonElement(ChatHandbackResponse.serializer(), ChatHandbackResponse(value, notice))

    private fun answer(value: String) = relay.on(Method.CHAT_HANDBACK) { result(value) }

    private fun image(mediaType: String, bytes: ByteArray) = ProtocolJson.encodeToJsonElement(
        ChatImageResponse.serializer(), ChatImageResponse(mediaType, Base64.getEncoder().encodeToString(bytes)),
    )

    private fun serveImages() = relay.on(Method.CHAT_IMAGE) {
        if (it.decode(ChatImageRequest.serializer()).id == "jpg") image("image/jpeg", jpeg) else image("image/png", png)
    }

    private fun claims() = relay.sent(Method.CHAT_HANDBACK).map { it.decode(ChatHandbackRequest.serializer()) }
    private suspend fun draft(text: String) = eventually { drafts.draft("m", "s").first { it == text } }
    private suspend fun restore(vm: ChatViewModel, text: String) = eventually { vm.state.first { it.restore?.text == text } }
    private suspend fun message(vm: ChatViewModel) = eventually { vm.messages.first() }
    private suspend fun until(check: () -> Boolean) = eventually { while (!check()) kotlinx.coroutines.yield() }

    @Test fun textIsJournaledBeforeConfirmAndTheTranscriptWaitsForRemoved() = runTest(dispatcher) {
        val confirm = CompletableDeferred<Unit>()
        relay.on(Method.CHAT_HANDBACK) { confirm.await(); result(HandbackResult.TAKEN) }
        val (_, vm) = page()
        vm.interrupt()
        until { claims().size == 1 }
        assertEquals(original.text, drafts.handbacks("m", "s").single().text)
        assertTrue(drafts.drafts("m").first().isEmpty())
        assertNull(claims().single().query)
        assertNull(vm.state.value.restore)
        confirm.complete(Unit)
        assertEquals(original.text, draft(original.text))
        assertTrue(drafts.handbacks("m", "s").isEmpty())
        assertEquals(listOf(item), vm.state.value.items)
        relay.event(Method.CHAT_ITEMS, "m", ChatItemsEvent.serializer(), ChatItemsEvent("s", listOf(ChatItem(1, ItemKind.REMOVED))))
        assertTrue(eventually { vm.state.first { it.items.isEmpty() } }.items.isEmpty())
    }

    @Test fun picturesAreFetchedAndPngCompressedBeforeConfirmWithoutFillingTheViewerCache() = runTest(dispatcher) {
        offer(pictures)
        serveImages()
        val (_, vm) = page()
        vm.interrupt()
        val s = restore(vm, original.text)
        assertEquals(2, s.attachments.size)
        assertTrue(s.attachments.all { it.jpeg.contentEquals(jpeg) })
        assertTrue(s.wholeImages.isEmpty())
        assertNull(claims().single().query)
        assertEquals(listOf(Method.CHAT_IMAGE, Method.CHAT_IMAGE, Method.CHAT_HANDBACK), relay.requests.map { it.method }.filter {
            it == Method.CHAT_IMAGE || it == Method.CHAT_HANDBACK
        })
    }

    @Test fun oneMissingPictureQueriesAndLeavesPendingTextOnTheComputer() = runTest(dispatcher) {
        offer(pictures)
        relay.on(Method.CHAT_IMAGE) {
            if (it.decode(ChatImageRequest.serializer()).id == "jpg") image("image/jpeg", jpeg)
            else throw RemoteException(ErrorCode.INTERNAL, "图片找不到")
        }
        answer(HandbackResult.PENDING)
        val (_, vm) = page()
        vm.interrupt()
        assertEquals("原话还在电脑输入框里", message(vm))
        assertEquals(true, claims().single().query)
        assertTrue(drafts.handbacks("m", "s").isEmpty())
        assertEquals("", drafts.draft("m", "s").first())
        assertTrue(vm.state.value.attachments.isEmpty())
        assertEquals(listOf(item), vm.state.value.items)
    }

    @Test fun disconnectAfterInterruptFindsTheOfferOnReopen() = runTest(dispatcher) {
        relay.on(Method.CHAT_INTERRUPT) { throw NotConnectedException() }
        val (_, vm) = page()
        eventually { vm.state.first { it.opened } }
        vm.interrupt()
        relay.state.value = ConnectionState.Waiting(1, 0)
        eventually { vm.state.first { !it.online } }
        assertEquals("", drafts.draft("m", "s").first())
        assertTrue(claims().isEmpty())
        open(original, items = listOf(item))
        relay.state.value = ConnectionState.Connected
        assertEquals(original.text, restore(vm, original.text).restore?.text)
        assertEquals(original.text, draft(original.text))
        assertEquals(1, claims().size)
        assertEquals("中断失败：没有连上中转服务器", message(vm))
    }

    @Test fun thePageUnderAClosedOneOfTheSameSessionGoesOnWithTheDraft() = runTest(dispatcher) {
        val confirm = CompletableDeferred<Unit>()
        relay.on(Method.CHAT_HANDBACK) { confirm.await(); result(HandbackResult.TAKEN) }
        val (under, first) = page()
        val (over, vm) = page()
        vm.interrupt()
        until { claims().size == 1 }
        over.clear()
        confirm.complete(Unit)
        draft(original.text)
        first.typed("甲")
        restore(first, original.text)
        under.clear()
        draft("甲\n${original.text}")
    }

    @Test fun reopeningDuringConfirmationKeepsNewTypingAndDoesNotConfirmTwice() = runTest(dispatcher) {
        val confirm = CompletableDeferred<Unit>()
        relay.on(Method.CHAT_HANDBACK) { confirm.await(); result(HandbackResult.TAKEN) }
        val (first, vm) = page()
        vm.interrupt()
        until { claims().size == 1 }
        first.clear()
        open(original)
        val (second, again) = page()
        again.typed("甲")
        confirm.complete(Unit)
        restore(again, original.text)
        again.typed("甲乙")
        second.clear()
        assertEquals("甲乙\n写一篇文章", draft("甲乙\n写一篇文章"))
        val (_, reopened) = page()
        val r = restore(reopened, original.text).restore!!
        assertEquals("甲乙", r.initialText)
        r.applyDraft!!.invoke { "${it.initialText}\n${it.text}" }
        assertNull(reopened.state.value.restore)
        assertEquals(1, claims().size)
        assertEquals("甲乙\n写一篇文章", drafts.draft("m", "s").first())
    }

    @Test fun aResultWhileAwayReportsGloballyAndKeepsPicturesForTheNextPage() = runTest(dispatcher) {
        val confirm = CompletableDeferred<Unit>()
        offer(pictures)
        serveImages()
        relay.on(Method.CHAT_HANDBACK) { confirm.await(); result(HandbackResult.TAKEN) }
        val (store, vm) = page()
        vm.interrupt()
        until { claims().size == 1 }
        store.clear()
        confirm.complete(Unit)
        assertEquals("已中断，原消息已放进草稿", eventually { notices.receive() })
        val (_, again) = page()
        assertEquals(2, restore(again, original.text).attachments.size)
        assertEquals(1, claims().size)
    }

    @Test fun changedComputerInputLeavesTheDeviceDraftAlone() = runTest(dispatcher) {
        answer(HandbackResult.VOID)
        drafts.set("m", "s", "手机上写了一句")
        val (_, vm) = page()
        vm.interrupt()
        assertEquals("原话还在电脑输入框里", message(vm))
        assertEquals("手机上写了一句", drafts.draft("m", "s").first())
        assertEquals(listOf(item), vm.state.value.items)
        assertTrue(drafts.handbacks("m", "s").isEmpty())
    }

    @Test fun twoDevicesUseDifferentClaimsAndOnlyTheWinnerGetsTheText() = runTest(dispatcher) {
        val other = openStore(tmp.root.resolve("other.preferences_pb"))
        other.set("m", "s", "另一台正在打字")
        val winner = CompletableDeferred<String>()
        relay.on(Method.CHAT_HANDBACK) {
            val claim = it.decode(ChatHandbackRequest.serializer()).claim
            winner.complete(claim)
            result(if (claim == winner.await()) HandbackResult.TAKEN else HandbackResult.VOID)
        }
        open(original)
        val (_, a) = page()
        eventually { winner.await() }
        val (_, b) = page(ChatCache(), other)
        restore(a, original.text)
        assertEquals("原话还在电脑输入框里", message(b))
        assertEquals("另一台正在打字", other.draft("m", "s").first())
        assertEquals(2, claims().map { it.claim }.distinct().size)
    }

    @Test fun restartAfterAConfirmedReplyWasLostUsesTheSameClaimAndKeepsTextWithoutTheMissingPicture() = runTest(dispatcher) {
        offer(pictures)
        serveImages()
        relay.on(Method.CHAT_HANDBACK) { throw NotConnectedException() }
        val (_, vm) = page()
        vm.interrupt()
        until { claims().size == 1 }
        val first = claims().single()
        assertNull(first.query)
        restartApp()
        open()
        relay.fail(Method.CHAT_IMAGE, ErrorCode.INTERNAL)
        answer(HandbackResult.TAKEN)
        val (_, again) = page()
        assertEquals("图没能找回", message(again))
        assertEquals(first.claim, claims().last().claim)
        assertEquals(true, claims().last().query)
        assertEquals(original.text, drafts.draft("m", "s").first())
        assertTrue(drafts.handbacks("m", "s").isEmpty())
    }

    @Test fun restartBeforeConfirmWithAnUnavailablePictureOnlyQueries() = runTest(dispatcher) {
        offer(pictures)
        val fetching = CompletableDeferred<Unit>()
        relay.on(Method.CHAT_IMAGE) { fetching.await(); image("image/jpeg", jpeg) }
        val (_, vm) = page()
        vm.interrupt()
        until { relay.sent(Method.CHAT_IMAGE).isNotEmpty() }
        val claim = drafts.handbacks("m", "s").single().claim
        assertTrue(claims().isEmpty())
        restartApp()
        open(pictures, items = listOf(item))
        relay.fail(Method.CHAT_IMAGE, ErrorCode.INTERNAL)
        answer(HandbackResult.PENDING)
        val (_, again) = page()
        assertEquals("原话还在电脑输入框里", message(again))
        assertEquals(claim, claims().single().claim)
        assertEquals(true, claims().single().query)
        assertEquals("", drafts.draft("m", "s").first())
        assertEquals(listOf(item), again.state.value.items)
    }

    @Test fun restartAfterALocalSendKeepsOneCopyAndDoesNotConsumeIndependentlyTypedText() = runTest(dispatcher) {
        val send = CompletableDeferred<Unit>()
        val confirmed = CompletableDeferred<Unit>()
        relay.on(Method.CHAT_SEND) { send.await(); kotlinx.serialization.json.JsonObject(emptyMap()) }
        relay.on(Method.CHAT_HANDBACK) { throw NotConnectedException() }
        val (_, vm) = page()
        assertTrue(vm.send(original.text))
        until { relay.sent(Method.CHAT_SEND).isNotEmpty() }
        vm.interrupt()
        until { claims().size == 1 }
        restartApp()
        relay.on(Method.CHAT_HANDBACK) { confirmed.await(); result(HandbackResult.TAKEN) }
        val (_, again) = page()
        until { claims().size == 2 }
        assertNull(again.state.value.restore)
        again.typed(original.text)
        confirmed.complete(Unit)
        assertEquals("写一篇文章\n写一篇文章", draft("写一篇文章\n写一篇文章"))
    }

    @Test fun aFailedClearQueriesPendingAndRetriesThreeTimesTwoSecondsApart() = runTest(dispatcher) {
        val attempts = mutableListOf<Long>()
        relay.on(Method.CHAT_HANDBACK) {
            if (it.decode(ChatHandbackRequest.serializer()).query == true) result(HandbackResult.PENDING)
            else {
                attempts += testScheduler.currentTime
                if (attempts.size < 4) throw RemoteException(ErrorCode.INTERNAL, "没能清空电脑上的输入框")
                result(HandbackResult.TAKEN, "没能清空电脑上的输入框")
            }
        }
        val (_, vm) = page()
        eventually { vm.state.first { it.opened } }
        vm.interrupt()
        assertEquals("没能清空电脑上的输入框", vm.messages.first())
        assertEquals(listOf(2_000L, 2_000L, 2_000L), attempts.zipWithNext { a, b -> b - a })
        assertEquals(original.text, draft(original.text))
    }

    @Test fun successiveInterruptsKeepTheOlderRecordEvenWhenOpenOnlyAdvertisesTheNewOne() = runTest(dispatcher) {
        relay.on(Method.CHAT_HANDBACK) { throw NotConnectedException() }
        val (_, vm) = page()
        until { relay.sent(Method.CHAT_COMMANDS).isNotEmpty() }
        vm.interrupt()
        until { claims().size == 1 }
        val old = claims().first()
        val next = Handback("boot-2", "再写一封信")
        open(next)
        answer(HandbackResult.TAKEN)
        relay.state.value = ConnectionState.Waiting(1, 0)
        eventually { vm.state.first { !it.online } }
        relay.state.value = ConnectionState.Connected
        assertEquals("写一篇文章\n再写一封信", draft("写一篇文章\n再写一封信"))
        assertEquals(listOf(old, old), claims().filter { it.id == old.id })
        assertEquals(1, claims().count { it.id == next.id })
        assertTrue(drafts.handbacks("m", "s").isEmpty())
    }

    @Test fun aSecondInterruptCanBeSentWhileTheFirstConfirmationIsStillInFlight() = runTest(dispatcher) {
        val first = CompletableDeferred<Unit>()
        val next = Handback("boot-2", "第二段原话")
        relay.on(Method.CHAT_HANDBACK) {
            if (it.decode(ChatHandbackRequest.serializer()).id == original.id) first.await()
            result(HandbackResult.TAKEN)
        }
        val (_, vm) = page()
        vm.interrupt()
        until { claims().size == 1 }
        offer(next)
        vm.interrupt()
        until { relay.sent(Method.CHAT_INTERRUPT).size == 2 }
        eventually {
            while (drafts.handbacks("m", "s").size < 2) kotlinx.coroutines.yield()
        }
        assertEquals(listOf(original.id), claims().map { it.id })
        first.complete(Unit)
        assertEquals("写一篇文章\n第二段原话", draft("写一篇文章\n第二段原话"))
        assertEquals(listOf(original.id, next.id), claims().map { it.id })
    }

    @Test fun aStoppedSessionCanReturnPendingTextBeforeTheNextMessageWakesIt() = runTest(dispatcher) {
        open(state = SessionState.Stopped)
        relay.on(Method.CHAT_HANDBACK) { throw NotConnectedException() }
        val (_, vm) = page()
        vm.interrupt()
        until { claims().size == 1 }
        eventually { vm.state.first { it.opened && it.state == SessionState.Stopped } }
        answer(HandbackResult.TAKEN)
        assertTrue(vm.send("继续"))
        assertEquals(original.text, draft(original.text))
        until { relay.sent(Method.CHAT_SEND).isNotEmpty() }
        assertEquals(SEND_IMAGES_TIMEOUT_MILLIS, relay.sent(Method.CHAT_SEND).single().timeoutMillis)
        assertEquals("继续", relay.sent(Method.CHAT_SEND).single().decode(ChatSendRequest.serializer()).text)
    }

    @Test fun anotherDeviceCanHaveTakenTheOldRecordEvenWhenANewOneIsOffered() = runTest(dispatcher) {
        relay.on(Method.CHAT_HANDBACK) { throw NotConnectedException() }
        val (_, vm) = page()
        vm.interrupt()
        until { claims().size == 1 }
        val next = Handback("boot-2", "下一段原话")
        open(next)
        relay.on(Method.CHAT_HANDBACK) {
            result(if (it.decode(ChatHandbackRequest.serializer()).id == original.id) HandbackResult.VOID else HandbackResult.TAKEN)
        }
        val (_, again) = page()
        assertEquals("原话还在电脑输入框里", message(again))
        assertEquals(next.text, draft(next.text))
        assertTrue(drafts.handbacks("m", "s").isEmpty())
    }

    @Test fun oldAgentAndStoppedOrMissingSessionStillPreserveTheOriginalBeforeSending() = runTest(dispatcher) {
        for (code in listOf(ErrorCode.UNKNOWN_METHOD, ErrorCode.SESSION_NOT_FOUND)) {
            val offered = Handback("record-$code", "原话 $code")
            offer(offered)
            open(state = if (code == ErrorCode.SESSION_NOT_FOUND) SessionState.Stopped else SessionState.Idle)
            relay.on(Method.CHAT_HANDBACK) { throw NotConnectedException() }
            val (store, vm) = page()
            vm.interrupt()
            until { claims().any { it.id == offered.id } }
            relay.fail(Method.CHAT_HANDBACK, code)
            assertTrue(vm.send("继续"))
            val previous = if (code == ErrorCode.SESSION_NOT_FOUND) "原话 ${ErrorCode.UNKNOWN_METHOD}\n" else ""
            assertEquals("$previous${offered.text}", draft("$previous${offered.text}"))
            eventually { vm.state.first { !it.sending } }
            assertEquals("继续", relay.sent(Method.CHAT_SEND).last().decode(ChatSendRequest.serializer()).text)
            assertTrue(drafts.handbacks("m", "s").isEmpty())
            store.clear()
        }
    }

    @Test fun sendWaitsAtMostFiveSecondsForAnOutstandingHandback() = runTest(dispatcher) {
        val confirm = CompletableDeferred<Unit>()
        val sentAt = CompletableDeferred<Long>()
        relay.on(Method.CHAT_HANDBACK) { confirm.await(); result(HandbackResult.TAKEN) }
        relay.on(Method.CHAT_SEND) {
            sentAt.complete(testScheduler.currentTime)
            kotlinx.serialization.json.JsonObject(emptyMap())
        }
        val (_, vm) = page()
        vm.interrupt()
        until { claims().size == 1 }
        val start = testScheduler.currentTime
        assertTrue(vm.send("继续"))
        assertEquals(5_000L, sentAt.await() - start)
        confirm.complete(Unit)
        assertEquals(original.text, draft(original.text))
        assertEquals(1, claims().size)
    }

    @Test fun applyingHandbackDoesNotClearTheNextSendBeforeItsReply() = runTest(dispatcher) {
        val confirm = CompletableDeferred<Unit>()
        val sent = CompletableDeferred<Unit>()
        relay.on(Method.CHAT_HANDBACK) { confirm.await(); result(HandbackResult.TAKEN) }
        relay.on(Method.CHAT_SEND) { sent.await(); kotlinx.serialization.json.JsonObject(emptyMap()) }
        val (_, vm) = page()
        vm.interrupt()
        until { claims().isNotEmpty() }
        assertTrue(vm.send("继续"))
        draft("继续")
        confirm.complete(Unit)
        val r = restore(vm, original.text).restore!!
        r.applyDraft!!.invoke { it.text }
        vm.typed("写一篇文章\n草稿")
        advanceTimeBy(DRAFT_SAVE_MILLIS + 1)
        until { relay.sent(Method.CHAT_SEND).isNotEmpty() }
        assertEquals("继续\n写一篇文章\n草稿", eventually { drafts.draft("m", "s").first { it.endsWith("草稿") } })
        sent.complete(Unit)
        eventually { vm.state.first { !it.sending } }
        assertEquals("写一篇文章\n草稿", drafts.draft("m", "s").first())
    }

    @Test fun lateSuccessfulAndNotDeliveredRepliesCannotUndoHandbackOfTheFirstSend() = runTest(dispatcher) {
        for (notDelivered in listOf(false, true)) {
            val handback = Handback("first-$notDelivered", "第一条 $notDelivered", listOf(HandbackImage("original-photo", "image/jpeg")))
            open()
            offer(handback)
            val gate = CompletableDeferred<Unit>()
            relay.on(Method.CHAT_SEND) {
                gate.await()
                if (notDelivered) throw RemoteException(ErrorCode.NOT_DELIVERED, "没送达")
                kotlinx.serialization.json.JsonObject(emptyMap())
            }
            val (store, vm) = page()
            vm.addImage("local.png", png.size.toLong()) { png }
            eventually { vm.state.first { it.attachments.isNotEmpty() } }
            assertTrue(vm.send(handback.text))
            until { relay.sent(Method.CHAT_SEND).any { it.decode(ChatSendRequest.serializer()).text == handback.text } }
            vm.interrupt()
            val s = restore(vm, handback.text)
            assertTrue(s.attachments.single().jpeg.contentEquals(jpeg))
            s.restore!!.applyDraft!!.invoke { it.text }
            gate.complete(Unit)
            eventually { vm.state.first { !it.sending } }
            assertEquals(handback.text, drafts.draft("m", "s").first())
            assertTrue(vm.state.value.outgoing.isEmpty())
            assertNull(vm.state.value.restore)
            store.clear()
        }
        assertTrue(relay.sent(Method.CHAT_IMAGE).isEmpty())
    }

    @Test fun longOriginalWithNoticeIsNotMovedAndLegacyRestoredStillAppends() = runTest(dispatcher) {
        relay.respond(Method.CHAT_INTERRUPT, ChatInterruptResponse.serializer(), ChatInterruptResponse(notice = "原话还在电脑输入框里"))
        val (_, vm) = page()
        vm.typed("先补一句")
        vm.interrupt()
        assertEquals("原话还在电脑输入框里", message(vm))
        assertEquals(listOf(item), vm.state.value.items)
        assertNull(vm.state.value.restore)
        assertTrue(claims().isEmpty())
        relay.respond(Method.CHAT_INTERRUPT, ChatInterruptResponse.serializer(), ChatInterruptResponse(restored = original.text))
        vm.interrupt()
        assertEquals("先补一句\n写一篇文章", draft("先补一句\n写一篇文章"))
    }
}
