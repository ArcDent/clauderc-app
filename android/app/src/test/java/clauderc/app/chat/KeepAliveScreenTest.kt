package clauderc.app.chat

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.test.ext.junit.runners.AndroidJUnit4
import clauderc.app.data.Fleet
import clauderc.app.data.UiStyle
import clauderc.app.protocol.CacheTtl
import clauderc.app.protocol.ChatOpenResponse
import clauderc.app.protocol.KeepAlive
import clauderc.app.protocol.KeepAliveAttempt
import clauderc.app.protocol.KeepAliveMode
import clauderc.app.protocol.KeepAliveSkip
import clauderc.app.protocol.MachinesListResponse
import clauderc.app.protocol.Method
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
import clauderc.app.testing.machine
import clauderc.app.testing.profileNames
import clauderc.app.testing.sampleProfiles
import clauderc.app.testing.session
import clauderc.app.ui.components.LocalCacheNow
import clauderc.app.ui.theme.Clauderc
import clauderc.app.ui.theme.ClaudercTheme
import java.time.Instant
import kotlin.math.abs
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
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
        compose.onNodeWithText("5 分钟缓存的会话不能保活").assertIsDisplayed()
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
        compose.onNodeWithText("保活").assertIsDisplayed()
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
        compose.onNodeWithText("5 分钟缓存的会话不能保活").assertIsDisplayed()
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
        for (look in UiStyle.entries) {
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
}
