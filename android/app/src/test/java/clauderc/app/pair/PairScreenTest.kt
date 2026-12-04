package clauderc.app.pair

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.test.ext.junit.runners.AndroidJUnit4
import clauderc.app.data.UiStyle
import clauderc.app.protocol.PairResponse
import clauderc.app.ui.theme.ClaudercMotion
import clauderc.app.ui.theme.ClaudercTheme
import clauderc.app.ui.theme.LightColors
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The scan page opens its camera only once it has slid in, its scan line crosses in 3.6s, and each refusal has its own sheet. */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w390dp-h844dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PairScreenTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private val motion = ClaudercMotion()

    @Test fun cameraWaitsForTheFadeIn() {
        var opened = false
        compose.mainClock.autoAdvance = false
        compose.setContent {
            ClaudercTheme(darkTheme = false) {
                PairScreen(PairUiState.Scanning, {}, {}, scanner = { m, _ ->
                    opened = true
                    Box(m)
                })
            }
        }
        compose.mainClock.advanceTimeBy(motion.durM / 2L)
        assertFalse("the camera opened while the page was still sliding in", opened)
        compose.mainClock.advanceTimeBy(motion.durM.toLong())
        assertTrue("the camera never opened", opened)
    }

    @Test fun scanLineTakesLongerToCross() {
        compose.mainClock.autoAdvance = false
        compose.setContent { ClaudercTheme(darkTheme = false) { PairScreen(PairUiState.Scanning, {}, {}, scanner = { m, _ -> Box(m) }) } }
        val box = compose.onNodeWithTag("viewfinder").fetchSemanticsNode().boundsInRoot
        val d = compose.density.density
        // The line starts 10dp down and travels 220dp: its bottom place is 230dp down the finder.
        val bottom = Offset(box.center.x, box.top + 230.5f * d)
        val black = LightColors.camera.toArgb()

        compose.mainClock.advanceTimeBy(2_600)
        assertEquals("at the old 2.6s the line has not reached the bottom yet", black, shot().at(bottom))
        compose.mainClock.advanceTimeBy(1_000 + 16)
        assertNotEquals("at 3.6s the line is at the bottom", black, shot().at(bottom))
    }

    @Test fun aRedeemedCodeSaysItWasPairedAndAnInvalidOneKeepsItsText() {
        var state by mutableStateOf<PairUiState>(PairUiState.Redeemed)
        compose.setContent { ClaudercTheme(darkTheme = false) { PairScreen(state, {}, {}, scanner = { m, _ -> Box(m) }) } }
        compose.onNodeWithText("二维码已经用过").assertIsDisplayed()
        compose.onNodeWithText("请在目标机上重新生成一个。").assertIsDisplayed()

        state = PairUiState.Used
        compose.onNodeWithText("二维码无效").assertIsDisplayed()
        compose.onNodeWithText("它可能已经被用过，每个二维码只能用一次。").assertIsDisplayed()
        compose.onNodeWithText("二维码已经用过").assertDoesNotExist()
    }

    @Test fun rotatingWhilePairMorphPanelClosesStillReportsSuccessOnce() {
        val gate = CompletableDeferred<PairResult>()
        val appScope = CoroutineScope(Dispatchers.Unconfined + Job())
        val notices = mutableListOf<String>()
        var open by mutableStateOf(true)
        var scan: ((String) -> Unit)? = null
        try {
            compose.setContent {
                ClaudercTheme(darkTheme = false, style = UiStyle.Ink) {
                    if (open) {
                        val store = remember { ViewModelStore() }
                        DisposableEffect(store) { onDispose { store.clear() } }
                        val vm = remember(store) {
                            ViewModelProvider(
                                store,
                                object : ViewModelProvider.Factory {
                                    @Suppress("UNCHECKED_CAST")
                                    override fun <T : ViewModel> create(modelClass: Class<T>): T = PairViewModel(
                                        api = { _, _ -> gate.await() },
                                        deviceName = "Pixel 9",
                                        onPaired = {},
                                        appScope = appScope,
                                        onNotice = { notices += it },
                                    ) as T
                                },
                            )[PairViewModel::class.java]
                        }
                        val state by vm.state.collectAsState()
                        PairMorphPanel(
                            state = state,
                            onScanned = vm::onScanned,
                            onRescan = vm::rescan,
                            onDismiss = { open = false },
                            onClosing = vm::leave,
                            onSuccessWhileClosing = vm::reportSuccessWhileClosing,
                            onDone = {
                                vm.reportSuccessWhileClosing()
                                open = false
                            },
                            scanner = { m, cb -> scan = cb; Box(m) },
                        )
                    }
                }
            }
            compose.waitUntil(5_000) { scan != null }
            compose.mainClock.autoAdvance = false
            compose.runOnUiThread { scan!!.invoke("clauderc://pair?relay=wss://relay.example.com&code=9f2c") }
            compose.mainClock.advanceTimeByFrame()
            gate.complete(PairResult.Paired(PairResponse("d-1", "t-1")))
            compose.mainClock.advanceTimeBy(100)
            // Panel is still closing; rotating destroys the activity and clears the panel's ViewModelStore.
            compose.onNodeWithTag("inkPairMorph").assertExists()
            assertTrue("notice has not fired yet before panel finishes closing", notices.isEmpty())
            compose.activityRule.scenario.recreate()
            compose.waitUntil(5_000) { notices.isNotEmpty() }
            assertEquals(listOf("已配对 relay.example.com"), notices)
        } finally {
            compose.mainClock.autoAdvance = true
            appScope.cancel()
        }
    }

    private fun shot(): ImageBitmap = compose.onRoot().captureToImage()

    private fun ImageBitmap.at(p: Offset): Int {
        val px = IntArray(1)
        readPixels(px, startX = p.x.toInt(), startY = p.y.toInt(), width = 1, height = 1)
        return px[0]
    }
}
