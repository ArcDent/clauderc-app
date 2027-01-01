package clauderc.app.chat

import android.content.Context
import android.provider.Settings
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHasNoClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import clauderc.app.protocol.ChatItem
import clauderc.app.protocol.ItemKind
import clauderc.app.protocol.SessionState
import clauderc.app.ui.theme.ClaudercTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w360dp-h844dp")
class QueueGroupTest {
    @get:Rule val compose = createComposeRule()

    private fun queued(seq: Long, text: String? = "安排 $seq") = ChatItem(seq, ItemKind.USER, text = text, queued = true)
    private val history = (1L..20L).map { ChatItem(it, ItemKind.ASSISTANT, text = "上文 $it") }
    private var state by mutableStateOf(ChatUiState(loading = false, state = SessionState.Working, items = history))
    private var sends = 0

    private fun show(vararg more: ChatItem) {
        state = state.copy(items = history + more)
        compose.setContent { ClaudercTheme(darkTheme = false) { ChatScreen(state, ChatActions(onSendNow = { sends++ })) } }
        compose.waitForIdle()
    }

    private fun bounds(text: String) = compose.onNodeWithText(text).fetchSemanticsNode().boundsInRoot
    private fun tag(name: String) = compose.onNodeWithTag(name, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
    private fun px(dp: Int) = with(compose.density) { dp.dp.toPx() }

    private fun deliver(count: Int) {
        val sent = state.queue.take(count)
        val next = sent.map { it.item!!.copy(seq = it.item.seq + 100, queued = false) }
        state = state.copy(
            items = state.items.filterNot { row -> sent.any { it.item == row } } + next,
            deliveredBatch = sent.map { it.key }, keys = state.keys + next.zip(sent).associate { (row, old) -> row.seq to old.key },
        )
        Snapshot.sendApplyNotifications()
    }

    @Test fun oneShortBubbleFollowsTheReplyAndReservesTheCaptionBeforeAcknowledgement() {
        val out = Outgoing(1, "在这儿", emptyList(), 20, sentWhileWorking = true)
        state = state.copy(outgoing = listOf(out))
        show()
        val bottom = bounds(out.text).bottom
        compose.onNodeWithText("立即发送").assertDoesNotExist()
        compose.onNodeWithText("排队中").assertDoesNotExist()
        state = state.copy(outgoing = listOf(out.copy(queued = true)))
        compose.onNodeWithText("排队中").assertHasNoClickAction()
        assertEquals(bottom, bounds(out.text).bottom, 1f)
        compose.onNodeWithText("立即发送").assertIsNotEnabled()
        state = state.copy(items = history + queued(21, out.text) + ChatItem(22, ItemKind.ASSISTANT, text = "仍在输出"))
        compose.onNodeWithText("立即发送").assertIsEnabled().performClick()
        assertEquals(1, sends)
        assertTrue(bounds("仍在输出").bottom < bounds(out.text).top)
        assertEquals(bottom, bounds(out.text).bottom, 1f)
    }

    @Test fun aSingleLongBubbleUnfoldsAndTheBottomDoesNotMove() {
        val long = "第一行\n第二行\n第三行\n第四行\n第五行"
        show(queued(21, long))
        val short = bounds(long)
        compose.onNodeWithContentDescription("排队中，展开").performClick()
        compose.onNodeWithContentDescription("排队中，收起").assertIsDisplayed()
        assertTrue(bounds(long).height > short.height)
        assertEquals(short.bottom, bounds(long).bottom, 1f)
    }

    @Test fun threeBubblesStayExpandedOnAppendAndPartialDelivery() {
        state = state.copy(outgoing = listOf(Outgoing(1, "/compact", emptyList(), 20, queued = true)))
        show(queued(21), queued(22, null), queued(23))
        compose.onNodeWithText("安排 21").assertDoesNotExist()
        val before = bounds("安排 23")
        compose.onNodeWithText("3 条排队中 · 先发 1 条").performClick()
        compose.onNodeWithText("/compact").assertIsDisplayed()
        assertEquals(before.bottom, bounds("安排 23").bottom, 1f)
        state = state.copy(items = state.items + queued(24))
        compose.onNodeWithText("安排 21").assertIsDisplayed()
        compose.onNodeWithText("安排 24").assertIsDisplayed()
        deliver(1)
        compose.onNodeWithContentDescription("3 条排队中 · 先发 1 条，收起").assertIsDisplayed()
        val rows = compose.onAllNodesWithTag("userBubble", useUnmergedTree = true).fetchSemanticsNodes().map { it.boundsInRoot }.sortedBy { it.top }
        assertEquals(4, rows.size)
        assertEquals(px(16), rows[1].top - rows[0].bottom, 1f)
        assertEquals(px(8), rows[2].top - rows[1].bottom, 1f)
        compose.onNodeWithText("3 条排队中 · 先发 1 条").performClick()
        compose.onNodeWithText("安排 21").assertIsDisplayed()
        compose.onNodeWithText("/compact").assertDoesNotExist()
    }

    @Test fun aBlankRecordFromTheComputerIsNeitherShownNorCounted() {
        show(queued(21, null))
        compose.onNodeWithTag("queueGroup").assertDoesNotExist()
        state = state.copy(items = state.items + queued(22))
        compose.onNodeWithText("排队中").assertIsDisplayed()
        compose.onNodeWithText("安排 22").assertIsDisplayed()
    }

    @Test fun onlyTheActionDisappearsWhenConfirmationIsNeededOfflineOrStopped() {
        show(queued(21), queued(22))
        val work = state
        for (blocked in listOf(work.copy(state = SessionState.Pending), work.copy(online = false), work.copy(state = SessionState.Stopped))) {
            state = blocked
            compose.onNodeWithText("立即发送").assertDoesNotExist()
            compose.onNodeWithText("2 条排队中").assertIsEnabled()
        }
        state = work.copy(outgoing = listOf(Outgoing(1, "等回执", emptyList(), 22, sentWhileWorking = true)))
        compose.onNodeWithText("立即发送").assertIsNotEnabled()
        assertFalse(SemanticsProperties.StateDescription in compose.onNodeWithText("立即发送").fetchSemanticsNode().config)
        compose.onNodeWithText("2 条排队中").assertIsEnabled()
        compose.onNodeWithText("中断").assertIsEnabled()
    }

    @Test fun theSpinnerWaitsAndDoesNotShiftTheButtons() {
        show(queued(21), queued(22))
        val left = bounds("2 条排队中").left
        val right = bounds("立即发送").left
        compose.mainClock.autoAdvance = false
        state = state.copy(sendingNow = true)
        Snapshot.sendApplyNotifications()
        compose.mainClock.advanceTimeBy(200)
        compose.onNodeWithText("立即发送").assertIsNotEnabled()
        compose.onNodeWithText("中断").assertIsNotEnabled()
        compose.onNodeWithText("2 条排队中").assertIsNotEnabled()
        compose.onNodeWithTag("queueSpinner", true).assertDoesNotExist()
        assertEquals("正在发送", compose.onNodeWithText("立即发送").fetchSemanticsNode().config[SemanticsProperties.StateDescription])
        compose.mainClock.advanceTimeBy(280)
        assertEquals(px(12), tag("queueSpinner").width, 1f)
        assertEquals(left, bounds("2 条排队中").left, 1f)
        assertEquals(right, bounds("立即发送").left, 1f)
    }

    @Test fun foldedPicturesShowThreeThumbnailsAndTheRemainingCount() {
        val images = List(5) { Attachment("图$it.jpg", byteArrayOf(0)) }
        state = state.copy(outgoing = listOf(Outgoing(1, "", images, 21, queued = true)))
        show(queued(21))
        compose.onNodeWithText("+2").assertIsDisplayed()
        compose.onAllNodesWithTag("userPicture").assertCountEquals(3).fetchSemanticsNodes().forEach {
            assertEquals(px(44), it.boundsInRoot.width, 1f)
        }
    }

    @Test fun fivePicturesTakeTwoLinesAndEachOneOpensQueuedUnfoldedAndDelivered() {
        fun fits() {
            val tiles = compose.onAllNodesWithTag("userPicture").assertCountEquals(5).fetchSemanticsNodes()
            val at = tiles.map { it.boundsInRoot }
            assertEquals(listOf(3, 2), at.groupBy { it.top }.values.map { it.size })
            assertTrue(at.all { it.left >= px(16) && it.right <= px(344) + 1f && it.width == it.height && it.width > px(80) })
            assertTrue(tiles.all { SemanticsActions.OnClick in it.config })
        }
        val images = List(5) { Attachment("图$it.jpg", byteArrayOf(0)) }
        state = state.copy(outgoing = listOf(Outgoing(1, "", images, 20, queued = true)))
        show(queued(21, "[Image #1] [Image #2] [Image #3] [Image #4] [Image #5]"))
        fits()
        val photo = clauderc.app.protocol.Image("image/jpeg", "AA==")
        state = state.copy(items = history + ChatItem(22, ItemKind.USER, images = List(5) { photo.copy(id = "p$it") }), outgoing = emptyList())
        fits()
        state = state.copy(items = history + queued(23), outgoing = listOf(Outgoing(2, "", images, 23, queued = true)))
        compose.onAllNodesWithTag("userPicture").assertCountEquals(3)
        val folded = compose.onNodeWithText("2 条排队中").fetchSemanticsNode().boundsInRoot
        compose.onNodeWithText("2 条排队中").performClick()
        fits()
        assertEquals("the caption stays put", folded.top, compose.onNodeWithText("2 条排队中").fetchSemanticsNode().boundsInRoot.top, 1f)
    }

    @Test fun deliveryUnfoldsOnceAndTheFirstReplyUsesTheFortyDpSpace() {
        show(queued(21), queued(22), queued(23))
        compose.mainClock.autoAdvance = false
        val bottom = bounds("安排 23").bottom
        val old = bounds("上文 20").top
        deliver(3)
        compose.mainClock.advanceTimeByFrame()
        compose.onNodeWithTag("queueGroup").assertDoesNotExist()
        assertEquals(bottom, bounds("安排 23").bottom, 1f)
        assertEquals(px(40), tag("queueSpace").height, 1f)
        compose.mainClock.advanceTimeBy(64)
        assertTrue(bounds("上文 20").top < old)
        assertEquals(bottom, bounds("安排 23").bottom, 1f)
        state = state.copy(items = state.items + ChatItem(124, ItemKind.ASSISTANT, text = "答复"))
        Snapshot.sendApplyNotifications()
        compose.mainClock.advanceTimeByFrame()
        assertEquals(bottom, bounds("安排 23").bottom, 1f)
        compose.mainClock.advanceTimeBy(320)
        assertEquals(0f, tag("queueSpace").height, 1f)
        compose.onNodeWithText("答复").assertIsDisplayed()
        assertTrue(bounds("安排 23").bottom <= bottom)
    }

    @Test fun theCaptionSpaceClosesWhenWorkEndsAndDoesNotReopen() {
        show(queued(21))
        deliver(1)
        assertEquals(px(40), tag("queueSpace").height, 1f)
        state = state.copy(state = SessionState.Idle)
        assertEquals(0f, tag("queueSpace").height, 1f)
        state = state.copy(state = SessionState.Working)
        assertEquals(0f, tag("queueSpace").height, 1f)
    }

    @Test fun aDisconnectAndANewSendBothClearTheReservedSpace() {
        show(queued(21))
        deliver(1)
        assertEquals(px(40), tag("queueSpace").height, 1f)
        state = state.copy(online = false)
        compose.onNodeWithTag("queueSpace", true).assertDoesNotExist()
        state = state.copy(online = true, items = state.items + queued(122))
        compose.onNodeWithText("排队中").assertIsDisplayed()
        deliver(1)
        assertEquals(px(40), tag("queueSpace").height, 1f)
        state = state.copy(sending = true, outgoing = listOf(Outgoing(1, "再说一句", emptyList(), 222, sentWhileWorking = true)))
        compose.onNodeWithTag("queueSpace", true).assertDoesNotExist()
        compose.onNodeWithText("再说一句").assertIsDisplayed()
    }

    @Test fun changesBelowTheReadingPositionDoNotMoveItOrReplayOnReturn() {
        show(queued(21), queued(22))
        compose.onNodeWithTag("chatList").performScrollToIndex(7)
        val top = bounds("上文 14").top
        deliver(2)
        assertEquals(top, bounds("上文 14").top, 1f)
        compose.onNodeWithTag("chatList").performScrollToIndex(0)
        compose.onNodeWithTag("queueSpace", true).assertDoesNotExist()
        compose.onNodeWithText("安排 22").assertIsDisplayed()
    }

    @Test fun disablingSystemAnimationsSettlesExpansionAndDeliveryInOneFrame() {
        val resolver = ApplicationProvider.getApplicationContext<Context>().contentResolver
        val setting = Settings.Global.ANIMATOR_DURATION_SCALE
        val old = Settings.Global.getFloat(resolver, setting, 1f)
        try {
            Settings.Global.putFloat(resolver, setting, 0f)
            show(queued(21), queued(22), queued(23))
            compose.mainClock.autoAdvance = false
            compose.onNodeWithText("3 条排队中").performClick()
            compose.mainClock.advanceTimeByFrame()
            compose.onNodeWithText("安排 21").assertIsDisplayed()
            deliver(3)
            compose.mainClock.advanceTimeByFrame()
            compose.onNodeWithTag("queueSpace", true).assertDoesNotExist()
            compose.onNodeWithText("安排 23").assertIsDisplayed()
        } finally {
            Settings.Global.putFloat(resolver, setting, old)
        }
    }
}
