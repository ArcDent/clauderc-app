package clauderc.app.chat

import android.content.Context
import android.graphics.Bitmap
import android.provider.Settings
import androidx.activity.BackEventCompat
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedDispatcher
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.activity.compose.setContent
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeRight
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.lifecycle.viewModelScope
import clauderc.app.data.Fleet
import clauderc.app.data.UiStyle
import clauderc.app.protocol.ChatImageRequest
import clauderc.app.protocol.ChatImageResponse
import clauderc.app.protocol.ChatItem
import clauderc.app.protocol.ChatOpenResponse
import clauderc.app.protocol.Image
import clauderc.app.protocol.ItemKind
import clauderc.app.protocol.Method
import clauderc.app.protocol.ProtocolJson
import clauderc.app.protocol.SessionState
import clauderc.app.protocol.ToolCall
import clauderc.app.protocol.ToolImage
import clauderc.app.protocol.ToolResult
import clauderc.app.testing.FakeRelay
import clauderc.app.testing.decode
import clauderc.app.testing.session
import clauderc.app.ui.theme.ClaudercTheme
import java.io.ByteArrayOutputStream
import java.util.Base64
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w390dp-h844dp")
class ImageViewerTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private fun png(w: Int, h: Int): Pair<String, ByteArray> {
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).apply { eraseColor(android.graphics.Color.rgb(40, 120, 160)) }
        val bytes = ByteArrayOutputStream().also { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
        return Base64.getEncoder().encodeToString(bytes) to bytes
    }

    private fun toolImg(id: String, name: String, w: Int = 1200, h: Int = 800): Pair<ToolImage, ByteArray> {
        val (b64, bytes) = png(120, 120 * h / w)
        return ToolImage(id, "image/png", name = name, width = w, height = h, size = 120_000, thumb = b64) to bytes
    }

    private fun sampleImages(count: Int = 3, start: Int = 0): Pair<ViewerImages, Map<String, ByteArray>> {
        val map = LinkedHashMap<String, ByteArray>()
        val items = List(count) { i ->
            val (img, bytes) = toolImg("img-$i", "pic-$i.png")
            map[img.id] = bytes
            Viewing(img, from = null)
        }
        return ViewerImages(items, start) to map
    }

    private fun baseChat(items: List<ChatItem>, outgoing: List<Outgoing> = emptyList()) = ChatUiState(
        session = session("s-img", "看图测试", SessionState.Idle, "default"),
        loading = false, items = items, outgoing = outgoing, hasMore = false,
    )

    @Test fun pureGestureFormulasMatchMockupCfg() {
        assertEquals(0f, rubberBand(0f, 390f, 0.32f), 1e-4f)
        assertEquals((100f * 0.32f * 390f) / (390f + 0.32f * 100f), rubberBand(100f, 390f, 0.32f), 1e-3f)
        assertEquals(2.5f, dampPinchScale(2.5f), 1e-4f)
        assertTrue(dampPinchScale(0.5f) in 0.75f..0.95f)
        assertTrue(dampPinchScale(6f) in 4.1f..5.0f)

        assertFalse(shouldCommitEdgeClose(100f, 390f, 0.1f, 1f))
        assertTrue(shouldCommitEdgeClose(137f, 390f, 0f, 1f))
        assertFalse(shouldCommitEdgeClose(16f, 390f, 0.8f, 1f))
        assertTrue(shouldCommitEdgeClose(20f, 390f, 0.55f, 1f))

        assertEquals(1, swipeTargetIndex(1, 3, -100f, 390f, -0.1f, 1f))
        assertEquals(2, swipeTargetIndex(1, 3, -120f, 390f, 0f, 1f))
        assertEquals(0, swipeTargetIndex(1, 3, 20f, 390f, 0.5f, 1f))
        assertEquals(0, swipeTargetIndex(0, 3, 200f, 390f, 1.0f, 1f))
        assertEquals(2, swipeTargetIndex(2, 3, -200f, 390f, -1.0f, 1f))
        assertEquals(280, closeDurationMs(1f))
        assertEquals(140, closeDurationMs(0.5f))
        assertEquals(110, closeDurationMs(0.1f))
    }

    @Test fun singleTapOnPictureOrBackdropKeepsViewerAndControlsVisible() {
        val (images, whole) = sampleImages(2)
        var closed = 0
        compose.setContent {
            ClaudercTheme(darkTheme = false) {
                ImageViewer(images, wholeOf = { whole[it] }, failedOf = { false }, onClosed = { closed++ })
            }
        }
        compose.waitForIdle()
        compose.onNodeWithTag("viewerFrame").performTouchInput { click(center) }
        compose.onNodeWithTag("imageViewer").performTouchInput { click(Offset(width * 0.5f, height * 0.9f)) }
        compose.waitForIdle()
        assertEquals(0, closed)
        compose.onNodeWithTag("imageViewer").assertIsDisplayed()
        compose.onNodeWithContentDescription("关闭").assertIsDisplayed()
        compose.onNodeWithContentDescription("保存到相册").assertIsDisplayed()
        compose.onNodeWithText("pic-0.png").assertIsDisplayed()
    }

    @Test fun pinchZoomsBouncesToRangeAndCooldownBlocksLeftoverFinger() {
        val (images, whole) = sampleImages(3, start = 1)
        val state = ViewerState(images.items.size, images.startIndex)
        var closed = 0
        compose.setContent {
            ClaudercTheme(darkTheme = false) {
                ImageViewer(images, wholeOf = { whole[it] }, failedOf = { false }, onClosed = { closed++ }, state = state)
            }
        }
        compose.waitForIdle()

        // Pinch apart past 4x: damped while held, then lift finger 0 and drag finger 1 (cooldown blocks pan/swipe/exit).
        compose.onNodeWithTag("imageViewer").performTouchInput {
            val cx = width * 0.5f; val cy = height * 0.5f
            down(0, Offset(cx - 20f, cy)); down(1, Offset(cx + 20f, cy))
            advanceEventTime(16)
            updatePointerTo(0, Offset(cx - 130f, cy)); updatePointerTo(1, Offset(cx + 130f, cy)); move()
        }
        assertTrue("over-zoomed past 4x while held: ${state.scale}", state.scale > 4f)
        val panBefore = state.panX
        compose.onNodeWithTag("imageViewer").performTouchInput {
            advanceEventTime(16); up(0)
            advanceEventTime(16); updatePointerTo(1, Offset(10f, height * 0.5f)); move()
            advanceEventTime(16); up(1)
        }
        compose.waitForIdle()
        assertEquals(4f, state.scale, 0.01f)
        assertEquals(1, state.index)
        assertEquals(0, closed)
        assertTrue(kotlin.math.abs(state.panX - panBefore) < 1f)

        // Pinch together below 1x: damped while held, rebounds to 1x on release.
        compose.onNodeWithTag("imageViewer").performTouchInput {
            val cx = width * 0.5f; val cy = height * 0.5f
            down(0, Offset(cx - 140f, cy)); down(1, Offset(cx + 140f, cy))
            advanceEventTime(16)
            updatePointerTo(0, Offset(cx - 12f, cy)); updatePointerTo(1, Offset(cx + 12f, cy)); move()
        }
        assertTrue("pinched below 1x while held: ${state.scale}", state.scale < 1f)
        compose.onNodeWithTag("imageViewer").performTouchInput { advanceEventTime(16); up(0); up(1) }
        compose.waitForIdle()
        assertEquals(1f, state.scale, 0.01f)
        assertEquals(0f, state.panX, 0.5f)
        assertEquals(0f, state.panY, 0.5f)
    }

    @Test fun middleSwipeSwitchesPicturesAndReboundsAtEndsWithoutClosing() {
        val (images, whole) = sampleImages(3, start = 0)
        val state = ViewerState(images.items.size, images.startIndex)
        var closed = 0
        compose.setContent {
            ClaudercTheme(darkTheme = false) {
                ImageViewer(images, wholeOf = { whole[it] }, failedOf = { false }, onClosed = { closed++ }, state = state)
            }
        }
        compose.waitForIdle()

        // First picture: swipe right rebounds; middle swipe left steps 0 -> 1 -> 2.
        compose.onNodeWithTag("imageViewer").performTouchInput { swipeRight(startX = width * 0.3f, endX = width * 0.8f, durationMillis = 200) }
        compose.waitForIdle()
        assertEquals(0, state.index)

        compose.onNodeWithTag("imageViewer").performTouchInput { swipeLeft(startX = width * 0.7f, endX = width * 0.2f, durationMillis = 200) }
        compose.waitForIdle()
        assertEquals(1, state.index)
        compose.onNodeWithText("pic-1.png").assertIsDisplayed()

        compose.onNodeWithTag("imageViewer").performTouchInput { swipeLeft(startX = width * 0.7f, endX = width * 0.2f, durationMillis = 200) }
        compose.waitForIdle()
        assertEquals(2, state.index)

        // Last picture: middle swipe left rebounds and does NOT close; swipe right goes back to 1.
        compose.onNodeWithTag("imageViewer").performTouchInput { swipeLeft(startX = width * 0.7f, endX = width * 0.2f, durationMillis = 200) }
        compose.waitForIdle()
        assertEquals(2, state.index)
        assertEquals(0, closed)

        compose.onNodeWithTag("imageViewer").performTouchInput { swipeRight(startX = width * 0.3f, endX = width * 0.8f, durationMillis = 200) }
        compose.waitForIdle()
        assertEquals(1, state.index)
        assertEquals(0, closed)
    }

    @Test fun zoomedSingleFingerPansThenOverflowsIntoNextPictureAndResetsZoom() {
        val (images, whole) = sampleImages(2, start = 0)
        val state = ViewerState(images.items.size, images.startIndex)
        compose.setContent {
            ClaudercTheme(darkTheme = false) {
                ImageViewer(images, wholeOf = { whole[it] }, failedOf = { false }, onClosed = {}, state = state)
            }
        }
        compose.waitForIdle()

        compose.onNodeWithTag("imageViewer").performTouchInput {
            val cx = width * 0.5f; val cy = height * 0.5f
            down(0, Offset(cx - 40f, cy)); down(1, Offset(cx + 40f, cy))
            advanceEventTime(16)
            updatePointerTo(0, Offset(cx - 80f, cy)); updatePointerTo(1, Offset(cx + 80f, cy)); move()
            advanceEventTime(16); up(0); up(1)
        }
        compose.waitForIdle()
        assertEquals(2f, state.scale, 0.1f)

        // Pan within bounds stays on slide 0.
        compose.onNodeWithTag("imageViewer").performTouchInput { swipeLeft(startX = width * 0.6f, endX = width * 0.4f, durationMillis = 300) }
        compose.waitForIdle()
        assertEquals(0, state.index)
        assertTrue(state.panX < -30f)

        // Dragging past horizontal edge overflows into slide 1 and resets scale to 1.
        compose.onNodeWithTag("imageViewer").performTouchInput { swipeLeft(startX = width * 0.85f, endX = width * 0.05f, durationMillis = 200) }
        compose.waitForIdle()
        assertEquals(1, state.index)
        assertEquals(1f, state.scale, 0.01f)
        assertEquals(0f, state.panX, 0.5f)
    }

    @Test fun verticalOverPanDampsAndBouncesBack() {
        val state = ViewerState(count = 2, startIndex = 0).apply {
            stageW = 390f; stageH = 740f; density = 1f; baseW = 390f; baseH = 220f
            morph = 1f; scale = 2f
        }
        state.onPointerDown(0L, 195f, 370f, 0L)
        state.onPointerMove(0L, 195f, 390f, 16L) { null }
        state.onPointerMove(0L, 195f, 510f, 32L) { null }
        assertEquals(ViewerMode.Pan, state.mode)
        assertEquals(rubberBand(120f, 740f, ViewerConfig.PAN_VERT_DAMP), state.panY, 0.01f)
        val anim = state.onPointerUp(0L, 195f, 48L)
        assertTrue(anim is ViewerAnim.BounceZoomPan && anim.toPanY == 0f)
    }

    private fun gestureState() = ViewerState(count = 4).apply {
        updateGeometry(390f, 740f, Size(390f, 740f), 1f)
        morph = 1f
    }

    @Test fun rapidSwipesUseOnlyTheNewFingerTravel() {
        for (distance in listOf(40f, 60f, 120f)) for (remaining in listOf(.60f, .45f, .26f, .17f, .11f)) {
            val state = gestureState()
            fun flick(at: Long) {
                state.onPointerDown(1, 250f, 300f, at)
                state.onPointerMove(1, 250f - distance, 300f, at + 32) { null }
                state.onPointerUp(1, 250f - distance, at + 48)
            }
            flick(0)
            assertEquals(1, state.index)
            state.trackOff *= remaining
            flick(96)
            assertEquals("$distance dp, $remaining left", 2, state.index)
            state.onPointerDown(1, 250f, 300f, 160)
            state.onPointerMove(1, 240f, 300f, 200) { null }
            assertTrue(state.onPointerUp(1, 240f, 240) is ViewerAnim.SettleTrack)
            assertEquals("a slow short drag stays put", 2, state.index)
        }
    }

    @Test fun panSwipeAndTapFinishAnInterruptedZoomBounce() {
        for (startScale in listOf(5f, .8f)) for (move in listOf(false, true)) {
            val state = gestureState().apply { scale = startScale; panY = 2200f }
            state.onPointerDown(1, 260f, 300f, 0)
            val x = if (move) 240f else 260f
            if (move) state.onPointerMove(1, x, 300f, 60) { null }
            val release = state.onPointerUp(1, x, 90)
            val zoom = when (release) {
                is ViewerAnim.SettleTrack -> release.zoomPan
                is ViewerAnim.BounceZoomPan -> release
                else -> null
            }
            val target = checkNotNull(zoom)
            assertEquals(if (startScale > 1f) 4f else 1f, target.toScale, .001f)
            assertEquals(if (startScale > 1f) 1110f else 0f, target.toPanY, .001f)
            assertEquals(0, state.index)
        }
    }

    @Test fun aThirdFingerDoesNotReplaceOrEndEitherPinchFinger() {
        val state = gestureState()
        state.onPointerDown(1, 120f, 300f, 0)
        state.onPointerDown(2, 220f, 300f, 0)
        state.onPointerDown(3, 275f, 400f, 4)
        state.onPointerMove(3, 290f, 400f, 8) { null }
        assertEquals(1f, state.scale, .001f)
        assertNull(state.onPointerUp(3, 290f, 12))
        assertEquals(ViewerMode.Pinch, state.mode)
        state.onPointerMove(2, 320f, 300f, 16) { null }
        assertEquals(2f, state.scale, .001f)
        state.onPointerUp(2, 320f, 20)
        assertEquals(ViewerMode.PinchCooldown, state.mode)
    }

    @Test fun receivingTheOriginalReboundsPanAndUpdatesTheHeldDragAnchor() {
        val state = gestureState()
        state.onPointerDown(1, 145f, 300f, 0)
        state.onPointerDown(2, 245f, 300f, 0)
        state.onPointerMove(1, 45f, 550f, 16) { null }
        state.onPointerMove(2, 345f, 550f, 16) { null }
        state.onPointerUp(2, 345f, 20)
        state.onPointerUp(1, 45f, 20)
        assertTrue(state.panY > 200f)
        state.onPointerDown(3, 195f, 340f, 30)
        state.onPointerMove(3, 195f, 360f, 46) { null }
        state.updateGeometry(390f, 740f, Size(390f, 240f), 1f)
        assertEquals(0f, state.panY, .001f)
        state.onPointerMove(3, 185f, 360f, 62) { null }
        assertEquals(0f, state.panY, .001f)
        assertEquals(-10f, state.panX, .001f)
    }

    @Test fun rightEdgeReboundAndExitAndLeftEdgeAndBackCloseOnce() {
        val (images, whole) = sampleImages(2, start = 0)
        val state = ViewerState(images.items.size, images.startIndex)
        var closed = 0
        var dispatcher: OnBackPressedDispatcher? = null
        compose.setContent {
            dispatcher = LocalOnBackPressedDispatcherOwner.current!!.onBackPressedDispatcher
            ClaudercTheme(darkTheme = false) {
                ImageViewer(images, wholeOf = { whole[it] }, failedOf = { false }, onClosed = { closed++ }, state = state)
            }
        }
        compose.waitForIdle()

        // Halfway right-edge drag rebounds and stays on slide 0.
        compose.onNodeWithTag("imageViewer").performTouchInput {
            val cy = height * 0.5f
            down(Offset(width - 6f, cy))
            repeat(5) { step -> advanceEventTime(40); moveTo(Offset(width - 6f - (step + 1) * 16f, cy)) }
            advanceEventTime(120); up()
        }
        compose.waitForIdle()
        assertEquals(0, closed)
        assertEquals(0, state.index)
        assertEquals(1f, state.morph, 0.01f)

        // Predictive back halfway then cancel preserves the zoomed pose.
        val back = dispatcher!!
        compose.runOnUiThread {
            state.scale = 3f; state.panX = 180f
            back.dispatchOnBackStarted(BackEventCompat(0f, 400f, 0f, BackEventCompat.EDGE_RIGHT))
            back.dispatchOnBackProgressed(BackEventCompat(120f, 400f, 0.45f, BackEventCompat.EDGE_RIGHT))
        }
        compose.waitForIdle()
        assertEquals(0.55f, state.morph, 0.02f)
        compose.runOnUiThread { back.dispatchOnBackCancelled() }
        compose.waitForIdle()
        assertEquals(1f, state.morph, 0.01f)
        assertEquals(3f, state.scale, 0.01f)
        assertEquals(180f, state.panX, 0.01f)
        assertEquals(0, closed)

        // Right-edge drag past 35% closes once; a simultaneous back press does not double-close.
        compose.runOnUiThread { state.resetZoom() }
        compose.onNodeWithTag("imageViewer").performTouchInput { swipeLeft(startX = width - 6f, endX = width * 0.3f, durationMillis = 200) }
        compose.runOnUiThread { back.onBackPressed() }
        compose.waitForIdle()
        assertEquals(1, closed)
    }

    @Test fun cancellingPredictiveBackDuringZoomBounceFinishesTheBounce() {
        val (images, whole) = sampleImages(start = 1)
        val state = ViewerState(images.items.size, images.startIndex)
        lateinit var back: OnBackPressedDispatcher
        var closed = 0
        compose.mainClock.autoAdvance = false
        compose.setContent {
            back = LocalOnBackPressedDispatcherOwner.current!!.onBackPressedDispatcher
            ClaudercTheme(darkTheme = false) {
                ImageViewer(images, wholeOf = { whole[it] }, failedOf = { false }, onClosed = { closed++ }, state = state)
            }
        }
        compose.mainClock.advanceTimeBy(350)
        for (progress in listOf(.4f, .0005f)) {
            compose.runOnUiThread { state.resetZoom() }
            compose.onNodeWithTag("imageViewer").performTouchInput {
                val cx = width * .5f; val cy = height * .5f
                down(0, Offset(cx - 20f, cy)); down(1, Offset(cx + 20f, cy))
                advanceEventTime(16)
                updatePointerTo(0, Offset(cx - 130f, cy)); updatePointerTo(1, Offset(cx + 130f, cy)); move()
                advanceEventTime(16); up(0); up(1)
            }
            assertTrue(state.scale > 4f)
            val event = BackEventCompat(0f, 400f, progress, BackEventCompat.EDGE_RIGHT)
            compose.runOnUiThread {
                back.dispatchOnBackStarted(event)
                back.dispatchOnBackProgressed(event)
            }
            compose.mainClock.advanceTimeByFrame()
            assertEquals(1f - progress, state.morph, .0001f)
            compose.runOnUiThread { back.dispatchOnBackCancelled() }
            compose.mainClock.advanceTimeBy(350)
            assertEquals(4f, state.scale, .001f)
            assertEquals(1f, state.morph, .0001f)
            assertEquals(1, state.index)
            assertEquals(0, closed)
        }
    }

    @OptIn(ExperimentalTestApi::class)
    @Test fun accessibilityActionsAndArrowKeysExposeOnlyTheCurrentPicture() {
        val (images, whole) = sampleImages()
        compose.setContent {
            ClaudercTheme(darkTheme = false) {
                ImageViewer(images, wholeOf = { whole[it] }, failedOf = { false }, onClosed = {})
            }
        }
        fun actions(index: Int, labels: List<String>, pick: String? = null) {
            val current = compose.onNodeWithContentDescription("pic-$index.png")
            current.assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
            current.assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "${index + 1} / 3"))
            val available = current.fetchSemanticsNode().config[SemanticsActions.CustomActions]
            assertEquals(labels, available.map { it.label })
            compose.onAllNodes(hasContentDescription("pic-", substring = true), useUnmergedTree = true).assertCountEquals(1)
            if (pick != null) compose.runOnIdle { assertTrue(available.single { it.label == pick }.action()) }
        }
        actions(0, listOf("下一张"), "下一张")
        actions(1, listOf("上一张", "下一张"))
        val viewer = compose.onNodeWithTag("imageViewer")
        viewer.performKeyInput { pressKey(Key.DirectionRight) }
        actions(2, listOf("上一张"))
        viewer.performKeyInput { pressKey(Key.DirectionLeft) }
        actions(1, listOf("上一张", "下一张"), "上一张")
        actions(0, listOf("下一张"))
    }

    @Test fun leftEdgeSwipeAndPredictiveAndLegacyBackCloseOnce() {
        // Left-edge swipe right closes once.
        val (images1, whole1) = sampleImages(2, start = 0)
        var closedLeft = 0
        var mode by mutableStateOf(0)
        var closedPred = 0
        var closedLegacy = 0
        val zoomed = ViewerState(1)
        var dispatcher: OnBackPressedDispatcher? = null
        compose.setContent {
            dispatcher = LocalOnBackPressedDispatcherOwner.current!!.onBackPressedDispatcher
            ClaudercTheme(darkTheme = false) {
                when (mode) {
                    0 -> ImageViewer(images1, wholeOf = { whole1[it] }, failedOf = { false }, onClosed = { closedLeft++ })
                    1 -> ImageViewer(sampleImages(1).first, wholeOf = { null }, failedOf = { false }, onClosed = { closedPred++ }, state = zoomed)
                    else -> ImageViewer(sampleImages(1).first, wholeOf = { null }, failedOf = { false }, onClosed = { closedLegacy++ })
                }
            }
        }
        compose.waitForIdle()
        compose.onNodeWithTag("imageViewer").performTouchInput { swipeRight(startX = 6f, endX = width * 0.7f, durationMillis = 200) }
        compose.waitForIdle()
        assertEquals(1, closedLeft)

        // Predictive back commit closes once.
        compose.runOnUiThread { mode = 1 }
        compose.waitForIdle()
        val back = dispatcher!!
        compose.runOnUiThread {
            zoomed.scale = 3f; zoomed.panX = 150f; zoomed.panY = -50f
            back.dispatchOnBackStarted(BackEventCompat(0f, 400f, 0f, BackEventCompat.EDGE_RIGHT))
            back.dispatchOnBackProgressed(BackEventCompat(160f, 400f, 0.5f, BackEventCompat.EDGE_RIGHT))
            back.onBackPressed()
        }
        compose.waitForIdle()
        assertEquals(1, closedPred)
        assertEquals(1f, zoomed.scale, 0.001f)

        // Legacy non-predictive back press closes once.
        compose.runOnUiThread { mode = 2 }
        compose.waitForIdle()
        compose.runOnUiThread { back.onBackPressed() }
        compose.waitForIdle()
        assertEquals(1, closedLegacy)
    }

    @Test fun rapidSwipesOnlyFetchAfterADwellAndReleaseDistantOriginals() {
        val (sample, _) = sampleImages(20)
        val items = sample.items.mapIndexed { i, entry ->
            ChatItem(i + 1L, ItemKind.TOOL, tool = ToolCall("tool-$i", "Read", result = ToolResult(images = listOf(entry.image))))
        }
        val (data, bytes) = png(120, 80)
        val first = CompletableDeferred<Unit>()
        val relay = FakeRelay().apply {
            respond(Method.CHAT_OPEN, ChatOpenResponse.serializer(), ChatOpenResponse(items = items))
            on(Method.CHAT_IMAGE) { req ->
                if (req.decode(ChatImageRequest.serializer()).id == "img-0") first.await()
                ProtocolJson.encodeToJsonElement(ChatImageResponse.serializer(), ChatImageResponse("image/png", data))
            }
        }
        val scope = CoroutineScope(Dispatchers.Unconfined + Job())
        val cache = ChatCache()
        val local = WholeImage(bytes, "image/png")
        cache.outbox("m-1/s-img").putLocalImages(mapOf("sent-image" to local))
        val vm = ChatViewModel("m-1", "s-img", relay, Fleet(relay, scope), scope, cache = cache, background = Dispatchers.Unconfined)
        fun asked() = relay.sent(Method.CHAT_IMAGE).map { it.decode(ChatImageRequest.serializer()).id }
        var open by mutableStateOf(true)
        try {
            compose.mainClock.autoAdvance = false
            compose.setContent {
                val state by vm.state.collectAsState()
                ClaudercTheme(darkTheme = false) {
                    if (open) ChatImageViewer(sample, state, ChatActions(onImage = vm::loadImage, onViewer = vm::viewImage), onClosed = { open = false })
                }
            }
            val viewer = compose.onNodeWithTag("imageViewer")
            fun swipe() {
                viewer.performTouchInput { swipeLeft(startX = width * .7f, endX = width * .2f, durationMillis = 64) }
                compose.mainClock.advanceTimeByFrame()
            }
            compose.mainClock.advanceTimeBy(208)
            assertEquals(emptyList<String>(), asked())
            compose.mainClock.advanceTimeBy(112)
            assertEquals(listOf("img-0"), asked())

            repeat(3) {
                swipe()
                compose.mainClock.advanceTimeBy(320)
            }
            assertEquals(setOf("sent-image", "img-2", "img-3"), vm.state.value.wholeImages.keys)
            compose.runOnIdle { first.complete(Unit) }
            compose.waitUntil(5_000) { "img-0" !in vm.state.value.fetchingImages }
            assertEquals(setOf("sent-image", "img-2", "img-3"), vm.state.value.wholeImages.keys)

            viewer.performTouchInput { swipeRight(startX = width * .3f, endX = width * .8f, durationMillis = 64) }
            compose.mainClock.advanceTimeByFrame()
            assertEquals(setOf("sent-image", "img-2", "img-3"), vm.state.value.wholeImages.keys)
            repeat(17) { swipe() }
            assertEquals(listOf("img-0", "img-1", "img-2", "img-3"), asked())
            compose.mainClock.advanceTimeBy(320)
            compose.onNodeWithText("pic-19.png").assertIsDisplayed()
            assertEquals(listOf("img-0", "img-1", "img-2", "img-3", "img-19"), asked())
            assertEquals(setOf("sent-image", "img-19"), vm.state.value.wholeImages.keys)
            compose.onNodeWithContentDescription("关闭").performClick()
            compose.mainClock.advanceTimeBy(400)
            assertEquals(mapOf("sent-image" to local), vm.state.value.wholeImages)
        } finally {
            vm.viewModelScope.cancel()
            scope.cancel()
        }
    }

    @Test fun legacyOriginalIsDecodedAgainOnlyAfterLeavingItsNeighbors() {
        val items = (1L..4L).map { seq -> ChatItem(seq, ItemKind.USER, images = listOf(Image("image/png", png(80, 60).first))) }
        val images = ViewerImages(collectChatImages(items))
        val saved = mutableListOf<ByteArray?>()
        compose.setContent {
            ClaudercTheme(darkTheme = false) {
                ImageViewer(images, wholeOf = { null }, failedOf = { false }, onClosed = {}, onSave = { _, bytes -> saved += bytes })
            }
        }
        val viewer = compose.onNodeWithTag("imageViewer")
        val save = compose.onNodeWithContentDescription("保存到相册")
        fun saveCurrent() {
            waitForSave()
            save.assertIsEnabled().performClick()
        }
        fun left() = viewer.performTouchInput { swipeLeft(startX = width * .7f, endX = width * .2f, durationMillis = 200) }
        fun right() = viewer.performTouchInput { swipeRight(startX = width * .3f, endX = width * .8f, durationMillis = 200) }
        saveCurrent()
        left(); right()
        saveCurrent()
        left(); left(); right(); right()
        saveCurrent()
        assertTrue(saved[0] === saved[1])
        assertTrue(saved[0] !== saved[2])
        assertTrue(saved[0]!!.contentEquals(saved[2]!!))
    }

    @Test fun chatRestoresTheThirdPictureAfterActivityRecreation() = restoresTheThirdPicture(agent = false)

    @Test fun subagentRestoresTheThirdPictureAfterActivityRecreation() = restoresTheThirdPicture(agent = true)

    private fun restoresTheThirdPicture(agent: Boolean) {
        val (sample, _) = sampleImages()
        val row = ChatItem(71, ItemKind.TOOL, uuid = "image-row", tool = ToolCall("read", "Read", result = ToolResult(images = sample.items.map { it.image })))
        val loaded = baseChat(listOf(row))
        val loading = loaded.copy(items = emptyList(), loading = true, opened = false)
        var state by mutableStateOf(loaded)
        val actions = ChatActions()
        val scenario = compose.activityRule.scenario
        fun mount() = scenario.onActivity { activity ->
            activity.setContent {
                ClaudercTheme(darkTheme = false) {
                    if (agent) AgentScreen(state, AgentHeader("检查截图", "Explore"), actions) else ChatScreen(state, actions)
                }
            }
        }
        mount()
        compose.onAllNodesWithTag("toolThumb")[0].performClick()
        val viewer = hasTestTag("imageViewer")
        val third = compose.onNode(hasText("pic-2.png") and hasAnyAncestor(viewer), useUnmergedTree = true)
        repeat(2) {
            compose.onNode(viewer).performTouchInput { swipeLeft(startX = width * .7f, endX = width * .2f, durationMillis = 200) }
        }
        third.assertIsDisplayed()

        scenario.recreate()
        state = loading
        mount()
        compose.onNode(viewer).assertDoesNotExist()
        compose.runOnUiThread { state = loaded }
        third.assertIsDisplayed()

        scenario.recreate()
        state = loading
        mount()
        compose.onNode(viewer).assertDoesNotExist()
        compose.runOnUiThread { state = loaded.copy(items = emptyList()) }
        compose.onNode(viewer).assertDoesNotExist()
        compose.runOnUiThread { state = loaded }
        compose.onNode(viewer).assertDoesNotExist()
    }

    @Test fun switchingFetchesNewOriginalUpdatesOnViewerAndKeepsSaveStatePerPicture() {
        val (imgA, bytesA) = toolImg("t-a.0", "first.png")
        val (imgB, bytesB) = toolImg("t-b.0", "second.png")
        val itemA = ChatItem(1, ItemKind.TOOL, tool = ToolCall("t-a", "Read", "读取 first.png", buildJsonObject { put("file_path", "/p/first.png") }, ToolResult(images = listOf(imgA.copy(name = null)))))
        val itemB = ChatItem(2, ItemKind.TOOL, tool = ToolCall("t-b", "Read", "读取 second.png", buildJsonObject { put("file_path", "/p/second.png") }, ToolResult(images = listOf(imgB.copy(name = null)))))
        val asked = mutableListOf<String>()
        val viewed = mutableListOf<String?>()
        val savedIds = mutableListOf<String>()
        var state by mutableStateOf(baseChat(listOf(itemA, itemB)).copy(wholeImages = mapOf(imgA.id to WholeImage(bytesA, "image/png"))))
        val actions = ChatActions(
            onImage = { id -> asked += id; state = state.copy(fetchingImages = state.fetchingImages + id) },
            onViewer = { id, _ -> viewed += id },
            onSaveImage = { img, _ -> savedIds += img.id; state = state.copy(savedImages = state.savedImages + img.id) },
        )
        compose.setContent { ClaudercTheme(darkTheme = false) { ChatScreen(state, actions) } }
        compose.waitForIdle()

        compose.onAllNodesWithTag("toolThumb")[1].performClick()
        compose.waitForIdle()
        compose.onNode(hasText("first.png") and hasAnyAncestor(hasTestTag("imageViewer")), useUnmergedTree = true).assertIsDisplayed()
        assertEquals(emptyList<String>(), asked)
        assertEquals(listOf("t-a.0"), viewed)

        // Swipe left to second picture: fetches t-b.0 on demand, onViewer follows.
        compose.onNodeWithTag("imageViewer").performTouchInput { swipeLeft(startX = width * 0.7f, endX = width * 0.2f, durationMillis = 200) }
        compose.mainClock.advanceTimeBy(300)
        compose.waitForIdle()
        assertEquals(listOf("t-b.0"), asked)
        assertEquals(listOf("t-a.0", "t-b.0"), viewed)
        compose.onNodeWithText("正在取原图").assertIsDisplayed()

        // Deliver second picture and save it; save state stays per-picture across switches.
        compose.runOnUiThread {
            state = state.copy(fetchingImages = emptySet(), wholeImages = state.wholeImages + (imgB.id to WholeImage(bytesB, "image/png")))
        }
        waitForSave()
        val saveBtn = compose.onNodeWithContentDescription("保存到相册")
        saveBtn.assertIsEnabled().performClick()
        compose.waitForIdle()
        assertEquals(listOf("t-b.0"), savedIds)
        saveBtn.assertIsNotEnabled().assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "已保存"))

        compose.onNodeWithTag("imageViewer").performTouchInput { swipeRight(startX = width * 0.3f, endX = width * 0.8f, durationMillis = 200) }
        compose.waitForIdle()
        saveBtn.assertIsEnabled().assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.StateDescription))

        compose.onNodeWithTag("imageViewer").performTouchInput { swipeLeft(startX = width * 0.7f, endX = width * 0.2f, durationMillis = 200) }
        compose.waitForIdle()
        saveBtn.assertIsNotEnabled().assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "已保存"))

        compose.onNodeWithContentDescription("关闭").performClick()
        compose.waitForIdle()
        assertEquals(null, viewed.last())
    }

    @Test fun offscreenThumbFadesOutAndViewportClipAndPlateRadiusWork() {
        val spots = ThumbSpots().apply { viewportTop = 100f; viewportBottom = 700f }
        val (img, _) = toolImg("spot-1", "spot.png")
        val (viewerImgs, whole) = sampleImages(1, start = 0)
        val viewerState = ViewerState(1, 0)
        var style by mutableStateOf(UiStyle.Clear)
        var showViewer by mutableStateOf(false)
        compose.setContent {
            ClaudercTheme(darkTheme = false, style = style) {
                CompositionLocalProvider(LocalThumbSpots provides spots) {
                    if (showViewer) ImageViewer(viewerImgs, wholeOf = { whole[it] }, failedOf = { false }, onClosed = {}, state = viewerState)
                    else ToolThumb(img, 120.dp, 0.5f, onOpen = {})
                }
            }
        }
        compose.waitForIdle()
        spots.viewportTop = 0f; spots.viewportBottom = Float.POSITIVE_INFINITY
        val clearSpot = spots.find("spot-1", marginPx = 8f)
        assertNotNull(clearSpot)
        assertTrue(clearSpot!!.radiusPx > 0f)
        spots.viewportTop = clearSpot.rect.bottom + 4f
        assertNull("covered by top bar", spots.find("spot-1", marginPx = 8f))
        spots.viewportTop = 0f; spots.viewportBottom = clearSpot.rect.top - 4f
        assertNull("covered by dock", spots.find("spot-1", marginPx = 8f))

        spots.viewportBottom = Float.POSITIVE_INFINITY
        compose.runOnUiThread { style = UiStyle.Plate }
        compose.waitForIdle()
        assertEquals(0f, spots.find("spot-1", marginPx = 8f)!!.radiusPx, 0.001f)

        // Viewer closing on an unregistered (offscreen) image fades out with morphThumb == null.
        compose.runOnUiThread { showViewer = true }
        compose.waitForIdle()
        compose.mainClock.autoAdvance = false
        compose.onNodeWithContentDescription("关闭").performClick()
        compose.mainClock.advanceTimeBy(100)
        assertTrue(viewerState.closing)
        assertNull(viewerState.morphThumb)
        compose.mainClock.advanceTimeBy(400)
        assertEquals(0f, viewerState.morph, 0.01f)
    }

    @Test fun animationsDisabledSnapsOpenAndCloseImmediately() {
        val resolver = ApplicationProvider.getApplicationContext<Context>().contentResolver
        val prev = Settings.Global.getFloat(resolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
        Settings.Global.putFloat(resolver, Settings.Global.ANIMATOR_DURATION_SCALE, 0f)
        try {
            val (images, whole) = sampleImages(2)
            val state = ViewerState(2, 0)
            var closed = 0
            compose.mainClock.autoAdvance = false
            compose.setContent {
                ClaudercTheme(darkTheme = false) {
                    ImageViewer(images, wholeOf = { whole[it] }, failedOf = { false }, onClosed = { closed++ }, state = state)
                }
            }
            compose.waitForIdle()
            assertEquals(1f, state.morph, 0.001f)
            compose.onNodeWithContentDescription("关闭").performClick()
            compose.waitForIdle()
            assertEquals(1, closed)
            assertEquals(0f, state.morph, 0.001f)
        } finally {
            Settings.Global.putFloat(resolver, Settings.Global.ANIMATOR_DURATION_SCALE, prev)
        }
    }

    @Test fun imageListOrderScopeSnapshotStabilityAndAgentScreen() {
        val (uLocalB64, _) = png(80, 60)
        val (uRemoteB64, _) = png(90, 60)
        val (readImg, _) = toolImg("toolu_R.0", "ignored")
        val (showImg, _) = toolImg("show-1234", "hero.png")
        val items = listOf(
            ChatItem(1, ItemKind.USER, text = "用户图", images = listOf(Image("image/png", uLocalB64), Image("image/jpeg", uRemoteB64, id = "usr-1.1", width = 640, height = 480, size = 40_000)), uuid = "u-1"),
            ChatItem(2, ItemKind.USER, text = "无uuid图", images = listOf(Image("image/png", uLocalB64))),
            ChatItem(3, ItemKind.TOOL, tool = ToolCall("toolu_R", "Read", "读取 arch.png", buildJsonObject { put("file_path", "/docs/arch.png") }, ToolResult(images = listOf(readImg.copy(name = null))))),
            ChatItem(4, ItemKind.TOOL, tool = ToolCall("toolu_S", "Bash", "运行 clauderc show hero.png", buildJsonObject { put("command", "clauderc show hero.png") }, ToolResult(images = listOf(showImg)))),
        )
        val collected = collectChatImages(items)
        assertEquals(listOf("msg:u-1.0", "usr-1.1", "msg:2.0", "toolu_R.0", "show-1234"), collected.map { it.image.id })
        assertEquals(uLocalB64, collected[0].local)
        assertNull(collected[0].image.width)
        assertNull(collected[1].local)
        assertEquals("arch.png", collected[3].image.name)
        assertEquals("hero.png", collected[4].image.name)

        // Missing id falls back to single clicked image.
        val orphan = Viewing(ToolImage("orphan", "image/png"), null)
        val fallback = viewerImages(items, orphan)
        assertEquals(listOf("orphan"), fallback.items.map { it.image.id })
        assertEquals(0, fallback.startIndex)

        // AgentScreen uses its own items, excludes outgoing, and keeps its snapshot when items arrive mid-view.
        val (ag1, agBytes1) = toolImg("ag-1.0", "a1.png")
        val (ag2, agBytes2) = toolImg("ag-2.0", "a2.png")
        val (ag3, _) = toolImg("ag-3.0", "a3.png")
        var agentState by mutableStateOf(
            baseChat(
                listOf(
                    ChatItem(1, ItemKind.TOOL, tool = ToolCall("ag-1", "Read", "读取 a1.png", buildJsonObject { put("file_path", "/a1.png") }, ToolResult(images = listOf(ag1)))),
                    ChatItem(2, ItemKind.TOOL, tool = ToolCall("ag-2", "Read", "读取 a2.png", buildJsonObject { put("file_path", "/a2.png") }, ToolResult(images = listOf(ag2)))),
                ),
                outgoing = listOf(Outgoing(1L, "sending", listOf(Attachment("out.jpg", agBytes1)), afterSeq = 2L)),
            ).copy(wholeImages = mapOf(ag1.id to WholeImage(agBytes1, "image/png"), ag2.id to WholeImage(agBytes2, "image/png"))),
        )
        compose.setContent { ClaudercTheme(darkTheme = false) { AgentScreen(agentState, AgentHeader("检查截图", "Explore"), ChatActions()) } }
        compose.waitForIdle()
        compose.onAllNodesWithTag("toolThumb")[1].performClick()
        compose.waitForIdle()
        compose.onNode(hasText("a1.png") and hasAnyAncestor(hasTestTag("imageViewer")), useUnmergedTree = true).assertIsDisplayed()

        compose.runOnUiThread {
            agentState = agentState.copy(items = agentState.items + ChatItem(3, ItemKind.TOOL, tool = ToolCall("ag-3", "Read", "读取 a3.png", buildJsonObject { put("file_path", "/a3.png") }, ToolResult(images = listOf(ag3)))))
        }
        compose.waitForIdle()
        compose.onNodeWithTag("imageViewer").performTouchInput { swipeLeft(startX = width * 0.7f, endX = width * 0.2f, durationMillis = 200) }
        compose.waitForIdle()
        compose.onNode(hasText("a2.png") and hasAnyAncestor(hasTestTag("imageViewer")), useUnmergedTree = true).assertIsDisplayed()
        compose.onNodeWithTag("imageViewer").performTouchInput { swipeLeft(startX = width * 0.7f, endX = width * 0.2f, durationMillis = 200) }
        compose.waitForIdle()
        compose.onNode(hasText("a2.png") and hasAnyAncestor(hasTestTag("imageViewer")), useUnmergedTree = true).assertIsDisplayed()
    }

    @Test fun theSecondOccurrenceSwipesForwardAndClosesIntoItsOwnThumbnail() {
        val (a, _) = toolImg("repeated", "a.png")
        val (b, _) = toolImg("b", "b.png")
        val (c, _) = toolImg("c", "c.png")
        val items = listOf(a, b, a, c).mapIndexed { i, img ->
            ChatItem((i + 1).toLong(), ItemKind.TOOL, tool = ToolCall("tool-$i", "Read", result = ToolResult(images = listOf(img))))
        }
        val collected = collectChatImages(items)
        val spots = ThumbSpots()
        var opened by mutableStateOf<ViewerImages?>(null)
        var viewer: ViewerState? = null
        compose.setContent {
            ClaudercTheme(darkTheme = false) {
                CompositionLocalProvider(LocalThumbSpots provides spots) {
                    androidx.compose.foundation.layout.Box {
                        androidx.compose.foundation.layout.Column {
                            collected.forEach { entry ->
                                ToolThumb(entry.image, 64.dp, .25f, { opened = viewerImages(items, it) }, place = entry.place)
                            }
                        }
                        opened?.let { images ->
                            val state = androidx.compose.runtime.remember(images) { ViewerState(images.items.size, images.startIndex) }
                            viewer = state
                            ImageViewer(images, wholeOf = { null }, failedOf = { false }, onClosed = {}, state = state)
                        }
                    }
                }
            }
        }
        compose.onAllNodesWithTag("toolThumb")[2].performClick()
        compose.waitForIdle()
        assertEquals(2, viewer!!.index)
        val imageViewer = compose.onNodeWithTag("imageViewer")
        imageViewer.performTouchInput { swipeLeft(startX = width * .7f, endX = width * .2f, durationMillis = 200) }
        assertEquals(3, viewer!!.index)
        imageViewer.performTouchInput { swipeRight(startX = width * .2f, endX = width * .7f, durationMillis = 200) }
        compose.waitForIdle()
        assertEquals(2, viewer!!.index)
        val second = checkNotNull(spots.find("3#0"))
        assertTrue(second != spots.find("1#0"))
        compose.mainClock.autoAdvance = false
        compose.onNodeWithContentDescription("关闭").performClick()
        assertEquals(second, viewer!!.morphThumb)
    }

    @Test fun corruptOriginalShowsAnErrorAndDoesNotStopOtherPicturesFromSaving() {
        val (images, whole) = sampleImages(2)
        val saved = mutableListOf<String>()
        val bytes = whole + ("img-0" to byteArrayOf(1, 2, 3))
        compose.setContent {
            ClaudercTheme(darkTheme = false) {
                ImageViewer(images, wholeOf = { bytes[it] }, failedOf = { false }, onClosed = {}, onSave = { entry, _ -> saved += entry.image.id })
            }
        }
        val save = compose.onNodeWithContentDescription("保存到相册")
        compose.waitUntil(5_000) { compose.onAllNodes(hasText("图片打不开")).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("图片打不开").assertIsDisplayed()
        compose.onNodeWithText("正在取原图").assertDoesNotExist()
        save.assertIsNotEnabled().performClick()
        assertTrue(saved.isEmpty())

        compose.onNodeWithTag("imageViewer").performTouchInput { swipeLeft(startX = width * .7f, endX = width * .2f, durationMillis = 200) }
        waitForSave()
        compose.onNodeWithText("图片打不开").assertDoesNotExist()
        save.assertIsEnabled().performClick()
        assertEquals(listOf("img-1"), saved)
    }

    private fun waitForSave() {
        compose.waitUntil(5_000) {
            compose.onAllNodes(hasContentDescription("保存到相册") and SemanticsMatcher.keyNotDefined(SemanticsProperties.Disabled))
                .fetchSemanticsNodes().isNotEmpty()
        }
    }

    @Test fun legacyViewerDecodesPastTheThumbnailAndSavesTheOriginalBytes() {
        val (data, original) = png(6144, 1024)
        val thumbnail = Bitmap.createBitmap(384, 64, Bitmap.Config.ARGB_8888).asImageBitmap()
        val msg = ChatItem(1, ItemKind.USER, images = listOf(Image("image/png", data)))
        val entry = userViewing(msg, 0, msg.images!!.single(), bitmap = thumbnail)
        val saved = mutableListOf<ByteArray?>()
        compose.setContent {
            ClaudercTheme(darkTheme = false) {
                ImageViewer(ViewerImages(listOf(entry)), wholeOf = { error("no numbered original") }, failedOf = { false },
                    onClosed = {}, onSave = { _, bytes -> saved += bytes })
            }
        }
        waitForSave()
        compose.onNodeWithText("3072 × 512", substring = true).assertIsDisplayed()
        compose.onNodeWithContentDescription("保存到相册").performClick()
        assertTrue(original.contentEquals(checkNotNull(saved.single())))
    }

    @Test fun legacyImagesDecodeOnlyWhenSelectedAndKeepTheirBytesAcrossVisits() {
        val (valid, original) = png(80, 60)
        val item = ChatItem(1, ItemKind.USER, images = listOf(Image("image/png", valid), Image("image/png", "!! corrupt !!")))
        val items = collectChatImages(listOf(item))
        assertEquals(listOf(null, null), items.map { it.image.width })
        val saved = mutableListOf<ByteArray?>()
        val images = ViewerImages(items)
        compose.setContent {
            ClaudercTheme(darkTheme = false) {
                ImageViewer(images, wholeOf = { error("legacy images have no remote original") }, failedOf = { false },
                    onClosed = {}, onSave = { _, bytes -> saved += bytes })
            }
        }
        val viewer = compose.onNodeWithTag("imageViewer")
        val save = compose.onNodeWithContentDescription("保存到相册")
        waitForSave()
        compose.onNodeWithText("80 × 60", substring = true).assertIsDisplayed()
        compose.onNodeWithText("图片取不到").assertDoesNotExist()
        save.performClick()
        assertTrue(original.contentEquals(checkNotNull(saved.single())))
        viewer.performTouchInput { swipeLeft(startX = width * .7f, endX = width * .2f, durationMillis = 200) }
        compose.waitUntil(5_000) { compose.onAllNodes(hasText("图片打不开")).fetchSemanticsNodes().isNotEmpty() }
        save.assertIsNotEnabled()
        viewer.performTouchInput { swipeRight(startX = width * .2f, endX = width * .7f, durationMillis = 200) }
        save.performClick()
        assertEquals(2, saved.size)
        assertTrue("revisiting does not decode the original again", saved[0] === saved[1])
    }
}
