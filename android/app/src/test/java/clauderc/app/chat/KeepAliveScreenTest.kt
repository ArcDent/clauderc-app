package clauderc.app.chat

import android.content.Context
import android.provider.Settings
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import clauderc.app.AppNoticeHost
import clauderc.app.ChatRoute
import clauderc.app.ClaudercNavHost
import clauderc.app.TermRoute
import clauderc.app.data.Fleet
import clauderc.app.data.UiStyle
import clauderc.app.navigateFrom
import clauderc.app.protocol.CacheTtl
import clauderc.app.protocol.ChatKeepAliveRequest
import clauderc.app.protocol.ChatKeepAliveResponse
import clauderc.app.protocol.ChatOpenResponse
import clauderc.app.protocol.ErrorCode
import clauderc.app.protocol.KeepAlive
import clauderc.app.protocol.KeepAliveAttempt
import clauderc.app.protocol.KeepAliveMode
import clauderc.app.protocol.KeepAliveSkip
import clauderc.app.protocol.MachinesListResponse
import clauderc.app.protocol.Method
import clauderc.app.protocol.ProtocolJson
import clauderc.app.protocol.SessionCache
import clauderc.app.protocol.SessionContext
import clauderc.app.protocol.SessionList
import clauderc.app.protocol.SessionState
import clauderc.app.sessions.InkListTab
import clauderc.app.sessions.SessionsScreen
import clauderc.app.sessions.SessionsUiState
import clauderc.app.sessions.SessionsViewModel
import clauderc.app.sessions.groupSessions
import clauderc.app.testing.FakeRelay
import clauderc.app.testing.decode
import clauderc.app.testing.machine
import clauderc.app.testing.profileNames
import clauderc.app.testing.sampleProfiles
import clauderc.app.testing.session
import clauderc.app.ui.components.CacheBarButton
import clauderc.app.ui.components.CacheClock
import clauderc.app.ui.components.LocalCacheNow
import clauderc.app.ui.components.SnackState
import clauderc.app.ui.theme.Clauderc
import clauderc.app.ui.theme.ClaudercTheme
import java.time.Instant
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w390dp-h844dp")
class KeepAliveScreenTest {
    @get:Rule val compose = createComposeRule()
    @get:Rule val tmp = TemporaryFolder()

    @Test fun sessionRowAndChatCountdownTickEveryMinuteExpireAndHideWithoutCache() {
        var nowMillis = Instant.parse("2026-12-08T10:00:00Z").toEpochMilli()
        val exp = Instant.ofEpochMilli(nowMillis + 150_000L) // 2m 30s
        val list = SessionList(
            sessions = listOf(
                session("s-cache", "有缓存", SessionState.Idle, "default").copy(cache = SessionCache(exp, CacheTtl.OneHour)),
                session("s-none", "无缓存", SessionState.Idle, "default"),
                session("s-work", "工作中", SessionState.Working, "default").copy(cache = SessionCache(exp, CacheTtl.OneHour)),
            ),
            profiles = sampleProfiles,
        )
        var showChat by mutableStateOf(false)
        compose.mainClock.autoAdvance = false
        compose.setContent {
            CompositionLocalProvider(LocalCacheNow provides { nowMillis }) {
                ClaudercTheme(darkTheme = false, style = UiStyle.Clear) {
                    if (!showChat) {
                        SessionsScreen(
                            state = SessionsUiState(machine("m-1", "Mac mini"), groupSessions(list, emptyMap())),
                            onRefresh = {}, onOpenChat = {}, onCreate = {}, onRename = { _, _ -> }, onStop = {}, onRemove = {},
                            initialInkTab = InkListTab.All,
                        )
                    } else {
                        ChatScreen(
                            state = ChatUiState(
                                session = session("s-cache", "有缓存", SessionState.Idle, "default"),
                                loading = false,
                                cache = SessionCache(exp, CacheTtl.OneHour),
                            ),
                            actions = ChatActions(),
                        )
                    }
                }
            }
        }
        compose.mainClock.advanceTimeBy(100)
        compose.onNodeWithText("2 分钟").assertIsDisplayed()
        compose.onNodeWithContentDescription("缓存 2 分钟").assertIsDisplayed()

        // 1 minute later: 1m 30s left -> 1 分钟.
        nowMillis += 60_000L
        compose.mainClock.advanceTimeBy(60_000L)
        compose.onNodeWithText("1 分钟").assertIsDisplayed()

        // Another minute later: 30s left -> 不到 1 分钟.
        nowMillis += 60_000L
        compose.mainClock.advanceTimeBy(60_000L)
        compose.onNodeWithText("不到 1 分钟").assertIsDisplayed()

        // Exact expiry (30s later): row badge collapses away after fade delay.
        nowMillis += 30_000L
        compose.mainClock.advanceTimeBy(31_000L)
        compose.onNodeWithText("不到 1 分钟").assertDoesNotExist()

        // Chat top bar: fresh countdown from 2m 30s -> 2 -> 1 -> <1 -> expired (empty text, still accessible).
        nowMillis = Instant.parse("2026-12-08T10:00:00Z").toEpochMilli()
        showChat = true
        compose.mainClock.advanceTimeBy(500)
        compose.onNodeWithTag("chatCacheButton").assertIsDisplayed()
        compose.onNodeWithText("2").assertIsDisplayed()
        compose.onNodeWithContentDescription("缓存 2 分钟").assertIsDisplayed()

        nowMillis += 60_000L
        compose.mainClock.advanceTimeBy(60_000L)
        compose.onNodeWithText("1").assertIsDisplayed()

        nowMillis += 60_000L
        compose.mainClock.advanceTimeBy(60_000L)
        compose.onNodeWithText("<1").assertIsDisplayed()

        nowMillis += 30_000L
        compose.mainClock.advanceTimeBy(31_000L)
        compose.onNodeWithContentDescription("缓存已过期").assertIsDisplayed()
        compose.onNodeWithText("<1").assertDoesNotExist()
    }

    @Test fun chatWithoutCacheHidesTopBarButton() {
        compose.setContent {
            ClaudercTheme(darkTheme = false, style = UiStyle.Tile) {
                ChatScreen(
                    state = ChatUiState(session = session("s-none", "无缓存", SessionState.Idle, "default"), loading = false, cache = null),
                    actions = ChatActions(),
                )
            }
        }
        compose.onNodeWithTag("chatCacheButton").assertDoesNotExist()
    }

    @Test fun fiveMinuteCacheShowsToastAndDoesNotOpenPanel() {
        val now = Instant.parse("2026-12-08T10:00:00Z")
        compose.setContent {
            CompositionLocalProvider(LocalCacheNow provides { now.toEpochMilli() }) {
                ClaudercTheme(darkTheme = false, style = UiStyle.Tile) {
                    ChatScreen(
                        state = ChatUiState(
                            session = session("s-5m", "退避说明", SessionState.Idle, "default"),
                            loading = false,
                            cache = SessionCache(now.plusSeconds(4 * 60), CacheTtl.FiveMinutes),
                        ),
                        actions = ChatActions(),
                    )
                }
            }
        }
        compose.onNodeWithTag("chatCacheButton").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("5 分钟缓存的会话不能自动续期").assertIsDisplayed()
        compose.onNodeWithTag("keepAlivePanel").assertDoesNotExist()
    }

    @Test fun keepAlivePanelControlsModeLeadAndOmitsEndTimeForAlways() {
        val now = Instant.parse("2026-12-08T10:00:00Z")
        val calls = mutableListOf<Pair<KeepAliveMode, Int?>>()
        var cache by mutableStateOf(SessionCache(now.plusSeconds(46 * 60), CacheTtl.OneHour))

        compose.setContent {
            CompositionLocalProvider(LocalCacheNow provides { now.toEpochMilli() }) {
                ClaudercTheme(darkTheme = false, style = UiStyle.Clear) {
                    ChatScreen(
                        state = ChatUiState(
                            session = session("s-1h", "工具视图重写", SessionState.Idle, "default"),
                            loading = false,
                            cache = cache,
                        ),
                        actions = ChatActions(
                            onKeepAlive = { mode, lead ->
                                val nextLead = lead ?: cache.keepAlive?.leadMinutes ?: 5
                                calls += mode to nextLead
                                cache = cache.copy(
                                    keepAlive = KeepAlive(
                                        mode = mode,
                                        leadMinutes = nextLead,
                                        until = if (mode == KeepAliveMode.ThreeHours) now.plusSeconds(3 * 3600) else null,
                                    ),
                                )
                            },
                            onStepKeepAliveLead = { delta ->
                                val cur = cache.keepAlive ?: return@ChatActions
                                val nextLead = (cur.leadMinutes + delta).coerceIn(1, 50)
                                calls += cur.mode to nextLead
                                cache = cache.copy(keepAlive = cur.copy(leadMinutes = nextLead))
                            },
                        ),
                    )
                }
            }
        }

        compose.onNodeWithTag("chatCacheButton").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("缓存自动续期").assertIsDisplayed()
        assertEquals(
            "缓存还剩 46 分钟",
            compose.onNodeWithTag("keepAliveLeft").fetchSemanticsNode().config[SemanticsProperties.Text].joinToString("") { it.text },
        )
        compose.onNodeWithTag("keepAliveLeadRow").assertDoesNotExist()

        // Picking 3h defaults to 5 minutes lead and expands the lead row.
        compose.onNodeWithTag("keepMode:ThreeHours").performClick()
        compose.waitForIdle()
        assertEquals(KeepAliveMode.ThreeHours to 5, calls.last())
        compose.onNodeWithText("5 分钟").assertIsDisplayed()

        // Stepping down to 1 disables the minus button.
        repeat(4) {
            compose.onNodeWithTag("keepLeadMinus").performClick()
            compose.waitForIdle()
        }
        assertEquals(KeepAliveMode.ThreeHours to 1, calls.last())
        compose.onNodeWithTag("keepLeadMinus").assertIsNotEnabled()

        // Switching to Always hides the "HH:MM 关" suffix.
        compose.onNodeWithTag("keepMode:Always").performClick()
        compose.waitForIdle()
        val noteText = compose.onNodeWithTag("keepAliveNote").fetchSemanticsNode()
            .config[androidx.compose.ui.semantics.SemanticsProperties.Text]
            .joinToString("") { it.text }
        assertTrue(noteText, noteText.contains("下次 "))
        assertFalse(noteText, noteText.contains(" 关"))

        compose.onNodeWithTag("keepAliveDone").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("keepAlivePanel").assertDoesNotExist()
    }

    @Test fun keepAlivePanelClosesWithToastWhenCacheTurnsFiveMinutes() {
        val now = Instant.parse("2026-12-08T10:00:00Z")
        var cache by mutableStateOf(SessionCache(now.plusSeconds(46 * 60), CacheTtl.OneHour))
        compose.setContent {
            CompositionLocalProvider(LocalCacheNow provides { now.toEpochMilli() }) {
                ClaudercTheme(darkTheme = false, style = UiStyle.Tile) {
                    ChatScreen(
                        state = ChatUiState(
                            session = session("s-1h", "工具视图重写", SessionState.Idle, "default"),
                            loading = false,
                            cache = cache,
                        ),
                        actions = ChatActions(),
                    )
                }
            }
        }

        compose.onNodeWithTag("chatCacheButton").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("keepAlivePanel").assertIsDisplayed()

        // Cache switches to 5m while the panel is open: panel closes and toast appears.
        cache = SessionCache(now.plusSeconds(4 * 60), CacheTtl.FiveMinutes)
        compose.waitForIdle()
        compose.onNodeWithTag("keepAlivePanel").assertDoesNotExist()
        compose.onNodeWithText("5 分钟缓存的会话不能自动续期").assertIsDisplayed()
    }

    @Test fun countdownPausesBelowStartedAndRefreshesImmediatelyOnStart() {
        var nowMillis = Instant.parse("2026-12-08T10:00:00Z").toEpochMilli()
        val exp = Instant.ofEpochMilli(nowMillis + 330_000L) // 5m 30s
        val owner = object : LifecycleOwner {
            val registry = LifecycleRegistry(this)
            override val lifecycle: Lifecycle get() = registry
        }
        compose.runOnUiThread { owner.registry.currentState = Lifecycle.State.STARTED }
        compose.mainClock.autoAdvance = false
        compose.setContent {
            CompositionLocalProvider(
                LocalLifecycleOwner provides owner,
                LocalCacheNow provides { nowMillis },
            ) {
                ClaudercTheme(darkTheme = false, style = UiStyle.Clear) {
                    ChatScreen(
                        state = ChatUiState(
                            session = session("s-lc", "生命周期", SessionState.Idle, "default"),
                            loading = false,
                            cache = SessionCache(exp, CacheTtl.OneHour),
                        ),
                        actions = ChatActions(),
                    )
                }
            }
        }
        compose.mainClock.advanceTimeBy(100)
        compose.onNodeWithText("5").assertIsDisplayed()

        nowMillis += 60_000L
        compose.mainClock.advanceTimeBy(60_000L)
        compose.onNodeWithText("4").assertIsDisplayed()

        // Drop below STARTED (background/screen off): clock stops ticking even as time passes.
        compose.runOnUiThread { owner.registry.currentState = Lifecycle.State.CREATED }
        compose.mainClock.advanceTimeBy(100)
        nowMillis += 120_000L
        compose.mainClock.advanceTimeBy(120_000L)
        compose.onNodeWithText("4").assertIsDisplayed()

        // Return to STARTED: refreshes immediately without waiting another minute.
        compose.runOnUiThread { owner.registry.currentState = Lifecycle.State.STARTED }
        compose.mainClock.advanceTimeBy(100)
        compose.onNodeWithText("2").assertIsDisplayed()
    }

    private fun textLayout(node: androidx.compose.ui.test.SemanticsNodeInteraction): TextLayoutResult {
        val out = mutableListOf<TextLayoutResult>()
        node.fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action!!.invoke(out)
        return out.first()
    }

    @Test fun keepAliveFirstLineShowsAllThreeFormatsWithOnlyValueSemiBold() {
        val now = Instant.parse("2026-12-08T10:00:00Z")
        var cache by mutableStateOf(SessionCache(now.plusSeconds(46 * 60), CacheTtl.OneHour))
        compose.setContent {
            CompositionLocalProvider(LocalCacheNow provides { now.toEpochMilli() }) {
                ClaudercTheme(darkTheme = false, style = UiStyle.Clear) {
                    ChatScreen(
                        state = ChatUiState(
                            session = session("s-1h", "工具视图重写", SessionState.Idle, "default"),
                            loading = false,
                            cache = cache,
                        ),
                        actions = ChatActions(),
                    )
                }
            }
        }
        compose.onNodeWithTag("chatCacheButton").performClick()
        compose.waitForIdle()

        val cases = listOf(
            Triple(now.plusSeconds(46 * 60), "缓存还剩 ", "46 分钟"),
            Triple(now.plusSeconds(35), "缓存还剩", "不到 1 分钟"),
            Triple(now.minusSeconds(10), "缓存", "已过期"),
        )
        for ((exp, expectedPrefix, expectedValue) in cases) {
            compose.runOnUiThread { cache = SessionCache(exp, CacheTtl.OneHour) }
            compose.waitForIdle()
            val full = compose.onNodeWithTag("keepAliveLeft").fetchSemanticsNode()
                .config[SemanticsProperties.Text].joinToString("") { it.text }
            assertEquals(expectedPrefix + expectedValue, full)

            val prefixLayout = textLayout(compose.onNodeWithTag("keepAliveLeftPrefix", useUnmergedTree = true))
            val valueLayout = textLayout(compose.onNode(hasText(expectedValue) and hasAnyAncestor(hasTestTag("keepAliveLeftValue")), useUnmergedTree = true))
            assertEquals(expectedPrefix, prefixLayout.layoutInput.text.text)
            assertEquals(13.5.sp, prefixLayout.layoutInput.style.fontSize)
            assertNotEquals(FontWeight.SemiBold, prefixLayout.layoutInput.style.fontWeight)
            assertEquals(expectedValue, valueLayout.layoutInput.text.text)
            assertEquals(13.5.sp, valueLayout.layoutInput.style.fontSize)
            assertEquals(FontWeight.SemiBold, valueLayout.layoutInput.style.fontWeight)
        }
    }

    @Test fun inkChatControlPanelTitleMatchesSheetHead() {
        var headline = 0.sp
        compose.setContent {
            ClaudercTheme(darkTheme = true, style = UiStyle.Ink) {
                headline = Clauderc.fontSizes.headline
                ChatScreen(
                    state = ChatUiState(
                        session = session("s-ink", "工具视图重写", SessionState.Idle, "default").copy(branch = "dev"),
                        loading = false,
                        model = "claude-opus-5-5",
                        permissionMode = "default",
                    ),
                    actions = ChatActions(),
                )
            }
        }
        compose.onNodeWithTag("inkChatCtlPill").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("inkChatCtlPanel").assertIsDisplayed()
        val layout = textLayout(compose.onNode(hasText("工具视图重写") and hasAnyAncestor(hasTestTag("inkChatCtlPanel")), useUnmergedTree = true))
        assertEquals(headline, layout.layoutInput.style.fontSize)
        assertEquals(FontWeight.SemiBold, layout.layoutInput.style.fontWeight)
    }

    @Test fun plateExpiredBarCountdownFillsSolidOnlyWhenWarning() {
        val now = Instant.parse("2026-12-08T10:00:00Z")
        var cache by mutableStateOf(SessionCache(now.minusSeconds(60), CacheTtl.OneHour))
        var fg = Color.Unspecified
        var bg = Color.Unspecified
        compose.setContent {
            CompositionLocalProvider(LocalCacheNow provides { now.toEpochMilli() }) {
                ClaudercTheme(darkTheme = false, style = UiStyle.Plate) {
                    fg = Clauderc.colors.fg
                    bg = Clauderc.colors.bg
                    ChatScreen(
                        state = ChatUiState(
                            session = session("s-plate", "印版测试", SessionState.Idle, "default"),
                            loading = false,
                            cache = cache,
                        ),
                        actions = ChatActions(),
                    )
                }
            }
        }

        fun centerPixel(): Color {
            compose.waitForIdle()
            val px = compose.onNodeWithTag("chatCacheButton").captureToImage().toPixelMap()
            return px[px.width / 2, px.height / 2]
        }

        // Expired with keep-alive off -> warn is true -> solid ink square fills the center.
        assertEquals("expired warn fills solid ink", fg, centerPixel())

        // Expired with keep-alive on and last skipped -> warn is true -> still solid ink.
        compose.runOnUiThread {
            cache = SessionCache(
                now.minusSeconds(60),
                CacheTtl.OneHour,
                keepAlive = KeepAlive(KeepAliveMode.Always, 5, last = KeepAliveAttempt(now.minusSeconds(120), KeepAliveSkip.Input)),
            )
        }
        assertEquals("expired skipped warn fills solid ink", fg, centerPixel())

        // Expired with keep-alive on and no skip -> warn is false -> hollow dashed square.
        compose.runOnUiThread {
            cache = SessionCache(
                now.minusSeconds(60),
                CacheTtl.OneHour,
                keepAlive = KeepAlive(KeepAliveMode.Always, 5, last = KeepAliveAttempt(now.minusSeconds(120))),
            )
        }
        assertEquals("expired keep-alive ok stays hollow", bg, centerPixel())
    }

    @Test fun sessionRowWithoutCountdownPlacesContextAndTimeOnSecondLine() {
        val list = SessionList(
            sessions = listOf(
                session("s-plain", "无倒计时会话", SessionState.Idle, "default", minutesAgo = 5, context = SessionContext(370_000, 1_000_000)),
            ),
            profiles = sampleProfiles,
        )
        var style by mutableStateOf(UiStyle.Tile)
        compose.setContent {
            ClaudercTheme(darkTheme = false, style = style) {
                SessionsScreen(
                    state = SessionsUiState(machine("m-1", "工作室 Mac mini"), groupSessions(list, emptyMap())),
                    onRefresh = {}, onOpenChat = {}, onCreate = {}, onRename = { _, _ -> }, onStop = {}, onRemove = {},
                    initialInkTab = InkListTab.All,
                )
            }
        }
        for (look in UiStyle.entries - UiStyle.Ink) {
            compose.runOnUiThread { style = look }
            compose.waitForIdle()
            val title = compose.onNodeWithText("无倒计时会话", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
            val state = compose.onNodeWithText("空闲", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
            val meta = compose.onNode(hasText("上下文 37% · ", substring = true), useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
            assertTrue("$look: meta sits below title (${meta.top} vs ${title.bottom})", meta.top >= title.bottom)
            assertTrue(
                "$look: meta aligns with state line (${meta.center.y} vs ${state.center.y} / ${title.center.y})",
                abs(meta.center.y - state.center.y) < abs(meta.center.y - title.center.y),
            )
            assertTrue("$look: meta sits right of state (${meta.left} vs ${state.right})", meta.left >= state.right)
        }
    }

    @Test fun tileAndClearTopBarSubtitleKeepsTwelveDpSpacingWithCountdown() {
        val now = Instant.parse("2026-12-08T10:00:00Z")
        var style by mutableStateOf(UiStyle.Tile)
        compose.setContent {
            CompositionLocalProvider(LocalCacheNow provides { now.toEpochMilli() }) {
                ClaudercTheme(darkTheme = false, style = style) {
                    ChatScreen(
                        state = ChatUiState(
                            session = session("s-bar", "顶栏间距", SessionState.Idle, "default", context = SessionContext(420_000, 1_000_000)),
                            loading = false,
                            model = "claude-opus-5-5",
                            permissionMode = "default",
                            cache = SessionCache(now.plusSeconds(46 * 60), CacheTtl.OneHour),
                        ),
                        actions = ChatActions(),
                    )
                }
            }
        }
        val expectedPx = with(compose.density) { 12.dp.toPx() }
        for (look in listOf(UiStyle.Tile, UiStyle.Clear)) {
            compose.runOnUiThread { style = look }
            compose.waitForIdle()
            val mode = compose.onNodeWithTag("chatModeButton", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
            val ctx = compose.onNodeWithText("上下文 42%", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
            val gap = ctx.left - mode.right
            assertTrue("$look: expected ~12dp (${expectedPx}px) gap, got ${gap}px", abs(gap - expectedPx) <= 2f)
        }
    }

    @Test fun stoppingFromSessionsHidesChatTopBarCountdownUntilStopFinishes() {
        val now = Instant.parse("2026-12-08T10:00:00Z")
        val targetCache = SessionCache(now.plusSeconds(40 * 60), CacheTtl.OneHour)
        val target = session("s-idle", "要停止的会话", SessionState.Idle, "default").copy(cache = targetCache)
        val stopGate = CompletableDeferred<Unit>()
        val scope = CoroutineScope(Dispatchers.Main.immediate + Job())
        val storeScope = CoroutineScope(Dispatchers.IO + Job())
        try {
            val relay = FakeRelay().apply {
                respond(Method.MACHINES_LIST, MachinesListResponse.serializer(), MachinesListResponse(listOf(machine("m-1", "Mac mini"))))
                respond(Method.SESSIONS_SUBSCRIBE, SessionList.serializer(), SessionList(listOf(target), sampleProfiles))
                respond(Method.CHAT_OPEN, ChatOpenResponse.serializer(), ChatOpenResponse(state = SessionState.Idle, cache = targetCache))
                on(Method.SESSION_STOP) {
                    stopGate.await()
                    JsonObject(emptyMap())
                }
            }
            val fleet = Fleet(relay, scope)
            val sessionsVm = SessionsViewModel("m-1", fleet, relay, profileNames(tmp.root, storeScope))
            sessionsVm.stop(target)

            val chatVm = ChatViewModel("m-1", target.id, relay, fleet, scope, background = Dispatchers.Unconfined)
            compose.setContent {
                val state by chatVm.state.collectAsState()
                CompositionLocalProvider(LocalCacheNow provides { now.toEpochMilli() }) {
                    ClaudercTheme(darkTheme = false, style = UiStyle.Clear) {
                        ChatScreen(state = state, actions = ChatActions())
                    }
                }
            }
            compose.waitForIdle()
            assertTrue(chatVm.state.value.stopping)
            compose.onNodeWithTag("chatCacheButton").assertDoesNotExist()

            stopGate.complete(Unit)
            compose.waitUntil(5_000) { !chatVm.state.value.stopping }
            compose.waitForIdle()
            compose.onNodeWithTag("chatCacheButton").assertIsDisplayed()
        } finally {
            scope.cancel()
            storeScope.cancel()
        }
    }

    @Test fun leavingChatToTermReportsKeepAliveFailureImmediatelyViaNotice() {
        val now = Instant.parse("2026-12-08T10:00:00Z")
        val targetCache = SessionCache(now.plusSeconds(46 * 60), CacheTtl.OneHour)
        val failGate = CompletableDeferred<Unit>()
        val notices = Channel<String>(Channel.BUFFERED)
        val scope = CoroutineScope(Dispatchers.Main.immediate + Job())
        try {
            val relay = FakeRelay().apply {
                respond(Method.MACHINES_LIST, MachinesListResponse.serializer(), MachinesListResponse(listOf(machine("m-1", "Mac mini"))))
                respond(Method.SESSIONS_SUBSCRIBE, SessionList.serializer(), SessionList(listOf(session("s-need", "自动续期会话", SessionState.Idle, "default")), sampleProfiles))
                respond(Method.CHAT_OPEN, ChatOpenResponse.serializer(), ChatOpenResponse(state = SessionState.Idle, cache = targetCache))
                on(Method.CHAT_KEEP_ALIVE) {
                    failGate.await()
                    throw clauderc.app.net.RemoteException(ErrorCode.INVALID_PARAMS, "会话已经停止，不能自动续期")
                }
            }
            val fleet = Fleet(relay, scope)
            val chatCache = ChatCache()
            var createdVm: ChatViewModel? = null
            compose.setContent {
                CompositionLocalProvider(LocalCacheNow provides { now.toEpochMilli() }) {
                    ClaudercTheme(darkTheme = false, style = UiStyle.Clear) {
                        val nav = rememberNavController()
                        AppNoticeHost(nav, remember { notices.receiveAsFlow() }) {
                            ClaudercNavHost(nav, startDestination = ChatRoute("m-1", "s-need")) {
                                composable<ChatRoute> { entry ->
                                    val vm = viewModel {
                                        ChatViewModel(
                                            "m-1", "s-need", relay, fleet, scope,
                                            now = { now.toEpochMilli() }, cache = chatCache,
                                            background = Dispatchers.Unconfined, onNotice = { notices.trySend(it) },
                                        )
                                    }
                                    LifecycleResumeEffect(vm) {
                                        vm.setForeground(true)
                                        onPauseOrDispose { vm.setForeground(false) }
                                    }
                                    createdVm = vm
                                    val state by vm.state.collectAsState()
                                    val snack = remember { SnackState() }
                                    LaunchedEffect(vm) { vm.messages.collect { snack.show(it) } }
                                    ChatScreen(
                                        state = state,
                                        snack = snack,
                                        actions = ChatActions(
                                            onKeepAlive = vm::setKeepAlive,
                                            onOpenTerm = { nav.navigateFrom(entry, TermRoute("m-1", "s-need")) },
                                        ),
                                    )
                                }
                                composable<TermRoute> {
                                    Text("终端页")
                                }
                            }
                        }
                    }
                }
            }
            compose.waitUntil(5_000) { createdVm?.state?.value?.cache != null }
            compose.onNodeWithTag("chatCacheButton").performClick()
            compose.waitForIdle()
            compose.onNodeWithTag("keepMode:ThreeHours").performClick()
            compose.onNodeWithTag("keepAliveDone").performClick()
            compose.waitForIdle()

            // Immediately navigate to terminal so ChatRoute stays paused on the back stack.
            compose.onNodeWithContentDescription("打开终端").performClick()
            compose.waitForIdle()
            compose.onNodeWithText("终端页").assertIsDisplayed()

            // Failure lands while on terminal: notice pops up immediately and backgrounded ChatViewModel rolls back.
            compose.runOnUiThread { failGate.complete(Unit) }
            compose.waitForIdle()
            compose.onNodeWithText("会话已经停止，不能自动续期").assertIsDisplayed()
            assertEquals(null, createdVm?.state?.value?.cache?.keepAlive)
        } finally {
            scope.cancel()
        }
    }

    @Test fun tappingOneHourThenOffBeforeRecompositionSendsOff() {
        val now = Instant.parse("2026-12-08T10:00:00Z")
        val targetCache = SessionCache(now.plusSeconds(46 * 60), CacheTtl.OneHour)
        val gates = mutableListOf<CompletableDeferred<Unit>>()
        val sent = mutableListOf<ChatKeepAliveRequest>()
        val scope = CoroutineScope(Dispatchers.Main.immediate + Job())
        try {
            val relay = FakeRelay().apply {
                respond(Method.MACHINES_LIST, MachinesListResponse.serializer(), MachinesListResponse(listOf(machine("m-1", "Mac mini"))))
                respond(Method.SESSIONS_SUBSCRIBE, SessionList.serializer(), SessionList(listOf(session("s-need", "自动续期会话", SessionState.Idle, "default")), sampleProfiles))
                respond(Method.CHAT_OPEN, ChatOpenResponse.serializer(), ChatOpenResponse(state = SessionState.Idle, cache = targetCache))
                on(Method.CHAT_KEEP_ALIVE) { req ->
                    val decoded = req.decode(ChatKeepAliveRequest.serializer())
                    sent += decoded
                    val gate = CompletableDeferred<Unit>()
                    gates += gate
                    gate.await()
                    val out = targetCache.copy(keepAlive = KeepAlive(decoded.mode, decoded.leadMinutes ?: 5))
                    ProtocolJson.encodeToJsonElement(ChatKeepAliveResponse.serializer(), ChatKeepAliveResponse(out))
                }
            }
            val fleet = Fleet(relay, scope)
            val vm = ChatViewModel("m-1", "s-need", relay, fleet, scope, now = { now.toEpochMilli() }, background = Dispatchers.Unconfined)
            compose.setContent {
                val state by vm.state.collectAsState()
                CompositionLocalProvider(LocalCacheNow provides { now.toEpochMilli() }) {
                    ClaudercTheme(darkTheme = false, style = UiStyle.Clear) {
                        ChatScreen(
                            state = state,
                            actions = ChatActions(onKeepAlive = vm::setKeepAlive, onStepKeepAliveLead = vm::stepKeepAliveLead),
                        )
                    }
                }
            }
            compose.waitUntil(5_000) { vm.state.value.cache != null }
            compose.onNodeWithTag("chatCacheButton").performClick()
            compose.waitForIdle()

            // Fire both clicks in the same frame before recomposition while Off still looks selected.
            val oneHourClick = compose.onNodeWithTag("keepMode:OneHour").fetchSemanticsNode().config[SemanticsActions.OnClick].action!!
            val offClick = compose.onNodeWithTag("keepMode:Off").fetchSemanticsNode().config[SemanticsActions.OnClick].action!!
            compose.runOnUiThread {
                oneHourClick.invoke()
                offClick.invoke()
            }
            compose.runOnUiThread { gates[0].complete(Unit) }
            compose.runOnUiThread { gates[1].complete(Unit) }
            compose.waitForIdle()

            assertEquals(listOf(KeepAliveMode.OneHour, KeepAliveMode.Off), sent.map { it.mode })
            assertEquals(KeepAliveMode.Off, vm.state.value.cache?.keepAlive?.mode)
        } finally {
            scope.cancel()
        }
    }

    @Test fun keepAlivePanelWakesUnderOneMinuteWhenAlignedToMinute() {
        val base = Instant.parse("2026-12-08T10:00:00Z").toEpochMilli()
        val exp = Instant.ofEpochMilli(base + 120_000L) // exact 2 minutes
        compose.mainClock.autoAdvance = false
        compose.setContent {
            CompositionLocalProvider(LocalCacheNow provides { base + compose.mainClock.currentTime }) {
                ClaudercTheme(darkTheme = false, style = UiStyle.Clear) {
                    ChatScreen(
                        state = ChatUiState(
                            session = session("s-exact", "整分倒计时", SessionState.Idle, "default"),
                            loading = false,
                            cache = SessionCache(exp, CacheTtl.OneHour),
                        ),
                        actions = ChatActions(),
                    )
                }
            }
        }
        compose.mainClock.advanceTimeBy(100)
        compose.onNodeWithTag("chatCacheButton").performClick()
        compose.mainClock.advanceTimeBy(500)
        assertEquals(
            "缓存还剩 2 分钟",
            compose.onNodeWithTag("keepAliveLeft").fetchSemanticsNode().config[SemanticsProperties.Text].joinToString("") { it.text },
        )

        // Past the 60s mark (59s remaining): the extra under-minute wake switches to 不到 1 分钟 instead of holding 1 分钟 until expiry.
        compose.mainClock.advanceTimeBy(60_400L) // currentTime = 61_000 (59s left)
        assertEquals(
            "缓存还剩不到 1 分钟",
            compose.onNodeWithTag("keepAliveLeft").fetchSemanticsNode().config[SemanticsProperties.Text].joinToString("") { it.text },
        )

        compose.mainClock.advanceTimeBy(60_000L) // currentTime = 121_000 (expired)
        assertEquals(
            "缓存已过期",
            compose.onNodeWithTag("keepAliveLeft").fetchSemanticsNode().config[SemanticsProperties.Text].joinToString("") { it.text },
        )
    }

    @Test fun workingSessionShowsTopBarCacheAndWorkingSheetButHidesRowBadgeAndStopping() {
        val now = Instant.parse("2026-12-08T10:00:00Z")
        val workingCache = SessionCache(
            expiresAt = now.plusSeconds(46 * 60),
            ttl = CacheTtl.OneHour,
            keepAlive = KeepAlive(
                mode = KeepAliveMode.ThreeHours,
                leadMinutes = 5,
                until = now.plusSeconds(3 * 3600),
                last = KeepAliveAttempt(now.minusSeconds(6 * 60)),
            ),
        )
        val list = SessionList(
            sessions = listOf(
                session("s-work", "修复重连", SessionState.Working, "default").copy(cache = workingCache),
            ),
            profiles = sampleProfiles,
        )
        var showChat by mutableStateOf(false)
        var stopping by mutableStateOf(false)
        var cache by mutableStateOf(workingCache)
        compose.setContent {
            CompositionLocalProvider(LocalCacheNow provides { now.toEpochMilli() }) {
                ClaudercTheme(darkTheme = false, style = UiStyle.Clear) {
                    if (!showChat) {
                        SessionsScreen(
                            state = SessionsUiState(machine("m-1", "Mac mini"), groupSessions(list, emptyMap())),
                            onRefresh = {}, onOpenChat = {}, onCreate = {}, onRename = { _, _ -> }, onStop = {}, onRemove = {},
                            initialInkTab = InkListTab.All,
                        )
                    } else {
                        ChatScreen(
                            state = ChatUiState(
                                session = session("s-work", "修复重连", SessionState.Working, "default"),
                                state = SessionState.Working,
                                stopping = stopping,
                                loading = false,
                                cache = cache,
                            ),
                            actions = ChatActions(),
                        )
                    }
                }
            }
        }
        // Session list working row still has no cache countdown.
        compose.onNodeWithText("46 分钟").assertDoesNotExist()
        compose.onNodeWithContentDescription("缓存 46 分钟").assertDoesNotExist()

        // Working chat top bar shows the cache button without minutes text.
        showChat = true
        compose.waitForIdle()
        compose.onNodeWithTag("chatCacheButton").assertIsDisplayed()
        compose.onNodeWithContentDescription("Claude 工作中，回复结束后开始倒计时").assertIsDisplayed()
        compose.onNodeWithText("46").assertDoesNotExist()

        // Tapping opens the working keep-alive sheet with working first line and no 「下次」 in the note.
        compose.onNodeWithTag("chatCacheButton").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("keepAlivePanel").assertIsDisplayed()
        compose.onNodeWithText("缓存自动续期").assertIsDisplayed()
        assertEquals(
            "工作中，回复结束后开始倒计时",
            compose.onNodeWithTag("keepAliveLeft").fetchSemanticsNode().config[SemanticsProperties.Text].joinToString("") { it.text },
        )
        val workLayout = textLayout(compose.onNodeWithTag("keepAliveWorking", useUnmergedTree = true))
        val boldSpan = workLayout.layoutInput.text.spanStyles.single { it.item.fontWeight == FontWeight.SemiBold }
        assertEquals(0, boldSpan.start)
        assertEquals(3, boldSpan.end)
        val noteText = compose.onNodeWithTag("keepAliveNote").fetchSemanticsNode()
            .config[SemanticsProperties.Text].joinToString("") { it.text }
        assertTrue(noteText, noteText.contains("上次 "))
        assertTrue(noteText, noteText.contains("已续上"))
        assertTrue(noteText, noteText.contains(" 关"))
        assertFalse(noteText, noteText.contains("下次"))

        // Close sheet, check 5m working toast, and verify stopping hides the button.
        compose.onNodeWithTag("keepAliveDone").performClick()
        compose.waitForIdle()
        cache = SessionCache(now.plusSeconds(4 * 60), CacheTtl.FiveMinutes)
        compose.waitForIdle()
        compose.onNodeWithTag("chatCacheButton").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("5 分钟缓存的会话不能自动续期").assertIsDisplayed()
        compose.onNodeWithTag("keepAlivePanel").assertDoesNotExist()

        stopping = true
        compose.waitForIdle()
        compose.onNodeWithTag("chatCacheButton").assertDoesNotExist()
    }

    @Test fun inkWorkingCacheDrawsSpinningArcOnlyWhenAnimationsEnabled() {
        val resolver = ApplicationProvider.getApplicationContext<Context>().contentResolver
        val setting = Settings.Global.ANIMATOR_DURATION_SCALE
        val previous = Settings.Global.getFloat(resolver, setting, 1f)
        val now = Instant.parse("2026-12-08T10:00:00Z")
        val clock = CacheClock(now.toEpochMilli(), now.toEpochMilli())
        val cache = SessionCache(now.plusSeconds(60 * 60), CacheTtl.OneHour)
        var style by mutableStateOf(UiStyle.Ink)
        var dark by mutableStateOf(true)
        var working by mutableStateOf(true)
        var version by mutableStateOf(0)
        var fg = Color.Unspecified
        val scale = 3f
        compose.mainClock.autoAdvance = false
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(scale)) {
                key(version) {
                    ClaudercTheme(darkTheme = dark, style = style) {
                        fg = Clauderc.colors.fg
                        CacheBarButton(cache = cache, clock = clock, onClick = {}, working = working)
                    }
                }
            }
        }
        fun nearFg(c: Color): Boolean =
            abs(c.red - fg.red) < 0.05f && abs(c.green - fg.green) < 0.05f && abs(c.blue - fg.blue) < 0.05f
        fun ringSamples(): List<Color> {
            val px = compose.onNodeWithTag("chatCacheButton").captureToImage().toPixelMap()
            val cx = px.width / 2f
            val cy = px.height / 2f
            val r = 10.5f * scale
            // Index 0 starts at 12 o'clock (-90°) and steps clockwise in 16 increments.
            return (0 until 16).map { i ->
                val a = -PI / 2.0 + i * 2.0 * PI / 16.0
                val x = (cx + r * cos(a)).roundToInt().coerceIn(0, px.width - 1)
                val y = (cy + r * sin(a)).roundToInt().coerceIn(0, px.height - 1)
                px[x, y]
            }
        }
        fun ringBrightAngles(): Set<Int> = ringSamples().mapIndexedNotNull { i, c -> i.takeIf { nearFg(c) } }.toSet()
        fun shot() = compose.onNodeWithTag("chatCacheButton").captureToImage().asAndroidBitmap()

        try {
            Settings.Global.putFloat(resolver, setting, 1f)
            compose.mainClock.advanceTimeBy(400)
            val at400 = ringBrightAngles()
            assertTrue("expected partial 24% bright arc on dimmed ring, got ${at400.size}/16 bright: $at400", at400.size in 3..5)
            val first = shot()
            compose.mainClock.advanceTimeBy(400) // quarter turn of 1.6s -> shifts clockwise by 4/16
            val at800 = ringBrightAngles()
            assertFalse("Ink working arc should rotate over 400ms", first.sameAs(shot()))
            assertTrue("expected bright arc to advance clockwise from $at400 to $at800", at800 != at400 && at800.size in 3..5)

            // Leaving working fades the arc out while keeping it spinning clockwise (not snapping back to 12 o'clock).
            compose.runOnUiThread { working = false }
            compose.mainClock.advanceTimeBy(80)
            val fading = ringSamples()
            val brightestFading = fading.indices.maxBy { fading[it].red }
            assertTrue(
                "expected fading arc to stay past 6 o'clock (indices 8..13) instead of snapping to top, brightest=$brightestFading",
                brightestFading in 8..13,
            )

            // Turning animations off removes the spinning arc and restores full ring opacity.
            Settings.Global.putFloat(resolver, setting, 0f)
            compose.runOnUiThread {
                working = true
                version++
            }
            compose.mainClock.advanceTimeByFrame()
            compose.mainClock.advanceTimeBy(100)
            val brightNoAnim = ringBrightAngles().size
            assertEquals("reduced motion should draw the full ring at opacity 1", 16, brightNoAnim)
            val staticFirst = shot()
            compose.mainClock.advanceTimeBy(400)
            assertTrue("reduced motion should not animate the working ring", staticFirst.sameAs(shot()))

            // Non-Ink styles do not draw the spinning arc even with animations on.
            Settings.Global.putFloat(resolver, setting, 1f)
            compose.runOnUiThread {
                style = UiStyle.Tile
                dark = false
                working = true
                version++
            }
            compose.mainClock.autoAdvance = true
            compose.waitForIdle()
            compose.mainClock.autoAdvance = false
            val tileFirst = shot()
            compose.mainClock.advanceTimeBy(400)
            val tileSecond = shot()
            assertEquals(120, tileFirst.width)
            assertTrue(
                "Tile working ring should stay static (${tileFirst.width}x${tileFirst.height} vs ${tileSecond.width}x${tileSecond.height})",
                tileFirst.sameAs(tileSecond),
            )
        } finally {
            Settings.Global.putFloat(resolver, setting, previous)
        }
    }

    @Test fun inkWorkingCacheArrowRidesTheSpinningArcEnd() {
        val resolver = ApplicationProvider.getApplicationContext<Context>().contentResolver
        val setting = Settings.Global.ANIMATOR_DURATION_SCALE
        val previous = Settings.Global.getFloat(resolver, setting, 1f)
        val now = Instant.parse("2026-12-08T10:00:00Z")
        val clock = CacheClock(now.toEpochMilli(), now.toEpochMilli())
        val cache = SessionCache(now.plusSeconds(60 * 60), CacheTtl.OneHour, keepAlive = KeepAlive(KeepAliveMode.Always, 5))
        var style by mutableStateOf(UiStyle.Ink)
        var dark by mutableStateOf(true)
        var working by mutableStateOf(true)
        var version by mutableStateOf(0)
        var fg = Color.Unspecified
        val scale = 4f
        compose.mainClock.autoAdvance = false
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(scale)) {
                key(version) {
                    ClaudercTheme(darkTheme = dark, style = style) {
                        fg = Clauderc.colors.fg
                        CacheBarButton(cache = cache, clock = clock, onClick = {}, working = working)
                    }
                }
            }
        }
        fun nearFg(c: Color): Boolean =
            abs(c.red - fg.red) < 0.05f && abs(c.green - fg.green) < 0.05f && abs(c.blue - fg.blue) < 0.05f
        fun gap(a: Double, b: Double): Double {
            val d = abs(a - b).mod(360.0)
            return minOf(d, 360.0 - d)
        }
        // Degrees clockwise from 12 o'clock, every 2°, where the pixel [radius] dp from the ring centre is ink-bright.
        fun bright(radius: Float): Set<Int> {
            val px = compose.onNodeWithTag("chatCacheButton").captureToImage().toPixelMap()
            val cx = px.width / 2f
            val cy = px.height / 2f
            return (0 until 360 step 2).filter { deg ->
                val a = Math.toRadians(deg - 90.0)
                val x = (cx + radius * scale * cos(a)).roundToInt().coerceIn(0, px.width - 1)
                val y = (cy + radius * scale * sin(a)).roundToInt().coerceIn(0, px.height - 1)
                nearFg(px[x, y])
            }.toSet()
        }
        // The arrowhead pokes out past the ring stroke (radius 10.5, 1dp each side); its outer part centres about 2.5° behind the point it marks.
        fun arrowAt(): Double {
            val out = bright(12.3f)
            assertTrue("no arrowhead outside the ring", out.isNotEmpty())
            val mean = Math.toDegrees(atan2(out.sumOf { sin(Math.toRadians(it.toDouble())) }, out.sumOf { cos(Math.toRadians(it.toDouble())) })).mod(360.0)
            out.forEach { assertTrue("second arrowhead at $it° besides the one at $mean°: ${out.sorted()}", gap(it.toDouble(), mean) < 12.0) }
            return mean + 2.5
        }
        // The spinning arc's trailing end; the arrowhead only covers its clockwise end.
        fun arcTail(): Int {
            val ring = bright(10.5f)
            val tails = ring.filter { (it - 2).mod(360) !in ring }
            assertEquals("expected one bright arc on the dimmed ring, got $ring", 1, tails.size)
            return tails.single()
        }
        fun assertRides(at: String): Double {
            val head = arcTail() + 360.0 * 0.24
            val arrow = arrowAt()
            assertTrue("$at: arrowhead at $arrow° should sit on the arc's clockwise end at ${head.mod(360.0)}°", gap(arrow, head) < 8.0)
            return arrow
        }
        fun shot() = compose.onNodeWithTag("chatCacheButton").captureToImage().asAndroidBitmap()

        try {
            Settings.Global.putFloat(resolver, setting, 1f)
            compose.mainClock.advanceTimeBy(400)
            val first = assertRides("at 400ms")
            compose.mainClock.advanceTimeBy(400)
            val second = assertRides("at 800ms")
            assertTrue("arrowhead should travel a quarter turn in 400ms: $first° -> $second°", gap(second, first + 90.0) < 12.0)

            // Once the reply ends the riding arrowhead fades out and the 12 o'clock one comes back, then nothing moves.
            compose.runOnUiThread { working = false }
            compose.mainClock.advanceTimeBy(600)
            assertTrue("arrowhead should be back at 12 o'clock", gap(arrowAt(), 0.0) < 8.0)
            val settled = shot()
            compose.mainClock.advanceTimeBy(400)
            assertTrue("settled ring should stay still", settled.sameAs(shot()))

            // Reduced motion keeps the arrowhead at 12 o'clock while working.
            Settings.Global.putFloat(resolver, setting, 0f)
            compose.runOnUiThread {
                working = true
                version++
            }
            compose.mainClock.advanceTimeByFrame()
            compose.mainClock.advanceTimeBy(100)
            assertTrue("reduced motion should keep the arrowhead at 12 o'clock", gap(arrowAt(), 0.0) < 8.0)

            // Other styles do not spin, so the arrowhead stays at 12 o'clock.
            Settings.Global.putFloat(resolver, setting, 1f)
            compose.runOnUiThread {
                style = UiStyle.Tile
                dark = false
                version++
            }
            compose.mainClock.autoAdvance = true
            compose.waitForIdle()
            compose.mainClock.autoAdvance = false
            compose.mainClock.advanceTimeBy(600)
            assertTrue("Tile working ring should keep the arrowhead at 12 o'clock", gap(arrowAt(), 0.0) < 8.0)
        } finally {
            Settings.Global.putFloat(resolver, setting, previous)
        }
    }
}
