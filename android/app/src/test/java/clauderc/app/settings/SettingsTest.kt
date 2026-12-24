package clauderc.app.settings

import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.hasAnyAncestor
import clauderc.app.ui.components.SnackState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import clauderc.app.protocol.SessionList
import clauderc.app.sessions.groupSessions
import clauderc.app.testing.machine
import clauderc.app.testing.sampleSessions
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.hasSetTextAction
import androidx.activity.ComponentActivity
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isSelected
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import clauderc.app.ClaudercApp
import clauderc.app.MainActivity
import clauderc.app.data.AccentChoice
import clauderc.app.data.Appearance
import clauderc.app.data.Credential
import clauderc.app.data.CredentialStore
import clauderc.app.data.SecretCipher
import clauderc.app.data.ThemeMode
import clauderc.app.net.RelayHub
import clauderc.app.testing.FakeRelay
import clauderc.app.testing.mount
import clauderc.app.testing.recreateDuringClose
import clauderc.app.ui.theme.ClaudercTheme
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import clauderc.app.ui.theme.DarkColors
import clauderc.app.ui.theme.LightColors
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The 设置 tab in the real app: light/dark, accents, animation, and connection/pairing. */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w390dp-h844dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SettingsTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    private val theme get() = (compose.activity.application as ClaudercApp).container.theme
    private val swatchNames = AccentChoice.entries.map { it.label }

    private fun resetLook() {
        runBlocking {
            theme.setMode(ThemeMode.System)
            theme.setAccent(AccentChoice.Default)
        }
    }

    @Before fun startAtDefaults() {
        resetLook()
        waitFor("还没有目标机")
    }

    @After fun backToDefaults() {
        resetLook()
    }

    private fun waitFor(text: String) =
        compose.waitUntil(5_000) { compose.onAllNodes(hasText(text)).fetchSemanticsNodes().isNotEmpty() }

    private fun openSettings() {
        compose.onNodeWithText("设置").performClick()
        waitFor("深浅色")
    }

    private fun pick(label: String) {
        compose.onNodeWithText(label).performClick()
        waitForSelection(hasText(label))
    }

    private fun waitForSelection(option: SemanticsMatcher) {
        // The reveal only starts animating once the saved appearance reaches the UI.
        compose.waitUntil(5_000) { compose.onAllNodes(option and isSelected()).fetchSemanticsNodes().isNotEmpty() }
        compose.waitForIdle()
    }

    private val tabs = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab)
    private val swatches = SemanticsMatcher("is a swatch") { node ->
        node.config.getOrNull(SemanticsProperties.ContentDescription)?.any { it in swatchNames } == true
    }

    private fun backgroundPixel(): Int {
        val image = compose.onRoot().captureToImage()
        val px = IntArray(1)
        val at = with(compose.density) { 9.dp.toPx() }.toInt()
        image.readPixels(px, startX = at, startY = at, width = 1, height = 1)
        return px[0]
    }

    @Test fun settingsKeepTheThreeTabs() {
        compose.onAllNodes(tabs).assertCountEquals(3)
        openSettings()
        compose.onAllNodes(tabs).assertCountEquals(3)
    }

    @Test fun lightAndDarkRetintTheApp() {
        openSettings()
        compose.onNodeWithText("外观").assertIsDisplayed()
        compose.onNodeWithText("点缀色").assertIsDisplayed()

        pick("浅色")
        compose.waitUntil("light background", 5_000) { backgroundPixel() == LightColors.bg.toArgb() }

        pick("深色")
        compose.waitUntil("dark background", 5_000) { backgroundPixel() == DarkColors.bg.toArgb() }
    }

    @Config(sdk = [30])
    @Test fun noWallpaperAccentBeforeAndroid12() {
        openSettings()
        compose.onAllNodes(swatches).assertCountEquals(9)
        compose.onAllNodes(hasContentDescription("跟随壁纸")).assertCountEquals(0)
    }

    @Test fun wallpaperAccentFollowsTheSystemColours() {
        openSettings()
        compose.onAllNodes(swatches).assertCountEquals(10)
        compose.onNodeWithContentDescription("跟随壁纸").performClick()
        waitForSelection(hasContentDescription("跟随壁纸"))
        assertEquals(AccentChoice.Wallpaper, runBlocking { theme.appearance.first().accent })
        val expected = dynamicLightColorScheme(compose.activity).primary.toArgb()
        // The Wallpaper swatch itself renders the system dynamic primary colour.
        val px = IntArray(1)
        compose.waitUntil("跟随壁纸 swatch colour", 5_000) {
            val swatch = compose.onNodeWithContentDescription("跟随壁纸").captureToImage()
            swatch.readPixels(px, startX = swatch.width / 2, startY = swatch.height / 3, width = 1, height = 1)
            px[0] == expected
        }
        assertEquals(expected, px[0])
    }

    @Test fun animationSectionIsRemovedFromSettings() {
        openSettings()
        compose.onNodeWithText("连接").performScrollTo().assertIsDisplayed()
        compose.onAllNodes(hasText("总是播放加载动画")).assertCountEquals(0)
        compose.onAllNodes(hasText("动画")).assertCountEquals(0)
    }

    @Test fun inkSettingsNamesTheAccentAndMorphsItsPanelsFromTheRows() {
        openSettings()
        compose.onNodeWithText("外观").assertIsDisplayed()
        compose.onNodeWithText("深浅色").assertIsDisplayed()
        // Three equal parts across the page, and ten colours in two lines of five.
        val modes = listOf("跟随系统", "浅色", "深色").map { compose.onNodeWithText(it).fetchSemanticsNode().boundsInRoot.width }
        assertEquals(modes[0], modes[1], 1f)
        assertEquals(modes[0], modes[2], 1f)
        compose.onNodeWithTag("inkSwatches").performScrollTo()
        compose.onAllNodes(swatches).assertCountEquals(10)
        val lines = compose.onAllNodes(swatches).fetchSemanticsNodes().groupBy { it.boundsInRoot.top }
        assertEquals(listOf(5, 5), lines.values.map { it.size })
        compose.onNodeWithText(AccentChoice.Default.label).assertIsDisplayed()
        compose.onNode(hasContentDescription(AccentChoice.Yellow.label)).performClick()
        waitForSelection(hasContentDescription(AccentChoice.Yellow.label))
        compose.onNodeWithText(AccentChoice.Yellow.label).assertIsDisplayed()

        // At the end of the page every row stands clear of the bar at the bottom.
        repeat(3) { compose.onRoot().performTouchInput { swipeUp() } }
        compose.waitForIdle()

        // Tapping 中转服务器 opens live relay status morph panel.
        compose.onNodeWithTag("settingsRelayRow").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("尚未配对目标机").assertIsDisplayed()
        compose.onNodeWithTag("morphScrim").performClick()
        compose.waitForIdle()

        // Tapping 关于 opens about morph panel.
        compose.onNodeWithTag("settingsAboutRow").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("关于 clauderc").assertIsDisplayed()
        compose.onNodeWithTag("morphScrim").performClick()
        compose.waitForIdle()

        // Tapping 配对新的目标机 morphs open PairMorphPanel.
        compose.onNodeWithTag("settingsPairRow").performClick()
        waitFor("扫描配对二维码")
        compose.onNodeWithTag("inkPairMorph").assertIsDisplayed()
    }

    @Test fun connectionSectionShowsRelayStatusAndOpensPairing() {
        openSettings()
        compose.onNodeWithText("连接").performScrollTo().assertIsDisplayed()
        compose.onNode(hasText("中转服务器") and hasText("未配对")).performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("settingsPairRow").performClick()
        waitFor("扫描配对二维码")
        compose.onNodeWithText("扫描配对二维码").assertIsDisplayed()
    }

    @Test fun picksSurviveRecreatingTheActivity() {
        openSettings()
        pick("深色")
        compose.onNodeWithContentDescription("绿色").performClick()
        waitForSelection(hasContentDescription("绿色"))
        assertEquals(AccentChoice.Green, runBlocking { theme.appearance.first().accent })

        compose.activityRule.scenario.recreate()
        waitFor("深浅色")
        compose.onNodeWithText("深色").assertIsSelected()
        compose.onNodeWithContentDescription("绿色").assertIsSelected()
    }
}

/** Verifies the paired relay status and 「清除全部配对」 confirmation flow in SettingsScreen. */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w390dp-h844dp")
class ConnectionSettingsTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    @get:Rule val tmp = org.junit.rules.TemporaryFolder()

    @Test fun pairedRelayShowsConnectedAndClearAllAsksBeforeClearing() {
        var cleared = 0
        compose.setContent {
            clauderc.app.ui.theme.ClaudercTheme(darkTheme = false) {
                SettingsScreen(
                    look = clauderc.app.data.Appearance(),
                    wallpaperAvailable = false,
                    onMode = { _, _ -> },
                    onAccent = { _, _ -> },
                    relays = listOf(clauderc.app.net.RelayLink("wss://relay.example.com", "relay.example.com", clauderc.app.net.ConnectionState.Connected)),
                    onClearAll = { cleared++ },
                )
            }
        }
        compose.onNodeWithText("relay.example.com").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("已连接").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("settingsClearPairingsRow").performScrollTo().performClick()
        compose.onNodeWithText("清除全部配对？").assertIsDisplayed()
        assertEquals(0, cleared)
        compose.onNodeWithText("清除").performClick()
        compose.waitForIdle()
        assertEquals(1, cleared)
    }

    /** The pill's panel offers what the one on the 会话 tab does: with several profiles a list first, with one its name at once. */
    @Test fun theMachinePanelRenamesTheProfiles() {
        var names by mutableStateOf(mapOf("api.anthropic.com" to "官方"))
        var list by mutableStateOf(sampleSessions)
        var m by mutableStateOf(machine("m-1", "工作室 Mac mini"))
        val saved = mutableListOf<Pair<String, String?>>()
        compose.setContent {
            ClaudercTheme(darkTheme = false) {
                SettingsScreen(
                    Appearance(), false, { _, _ -> }, { _, _ -> }, machine = m, groups = groupSessions(list, names),
                    onRenameProfile = { id, name -> saved += id to name; names = names + (id to name!!) },
                )
            }
        }
        compose.onNodeWithTag("inkMachinePill").performClick()
        compose.onNodeWithText("管理启动档位名").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("官方").performClick()
        compose.waitForIdle()
        compose.onNode(hasSetTextAction()).performTextReplacement("公司账号")
        compose.onNodeWithText("保存").performClick()
        compose.waitForIdle()
        assertEquals(listOf<Pair<String, String?>>("api.anthropic.com" to "公司账号"), saved)
        compose.onNodeWithTag("inkMachinePill").performClick()
        compose.onNodeWithText("管理启动档位名").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("公司账号").assertIsDisplayed()

        // Another machine takes over: the names shown were the old one's.
        m = machine("m-2", "MacBook Pro")
        compose.waitForIdle()
        compose.onNodeWithText("公司账号").assertDoesNotExist()

        // Nothing to rename: the panel does not offer it.
        list = SessionList(emptyList(), emptyList())
        compose.onNodeWithTag("inkMachinePill").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("inkStatusPanel").assertIsDisplayed()
        compose.onNodeWithText("管理启动档位名").assertDoesNotExist()
    }

    /** What the machine panel's switches have to say shows over the panel, and on the page once that is shut. */
    @Test fun theMachinePanelSaysWhatWentWrong() {
        val snack = SnackState()
        compose.setContent {
            ClaudercTheme(darkTheme = false) {
                SettingsScreen(Appearance(), false, { _, _ -> }, { _, _ -> }, machine = machine("m-1", "工作室 Mac mini"), snack = snack)
            }
        }
        snack.show("预热没存上")
        compose.onNodeWithText("预热没存上").assertIsDisplayed()
        compose.onNodeWithTag("inkMachinePill").performClick()
        compose.waitForIdle()
        snack.show("还在读取")
        compose.onNode(hasText("还在读取") and hasAnyAncestor(isDialog())).assertIsDisplayed()
    }

    @Test fun clearingAllPairingsSurvivesImmediateRotation() {
        val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
        val cipher = object : SecretCipher {
            override fun encrypt(plain: ByteArray) = plain
            override fun decrypt(sealed: ByteArray) = sealed
        }
        val credentials = CredentialStore(PreferenceDataStoreFactory.create(scope = scope, produceFile = { tmp.root.resolve("credentials.preferences_pb") }), cipher)
        val lines = java.util.concurrent.CopyOnWriteArrayList<FakeRelay>()
        val hub = RelayHub(scope) { FakeRelay().also { lines += it } }
        scope.launch { credentials.credentials.collect(hub::setCredentials) }
        try {
            val allowClear = CompletableDeferred<Unit>()
            val clears = java.util.concurrent.atomic.AtomicInteger()
            fun mount() = compose.mount {
                val links by hub.links.collectAsState()
                ClaudercTheme(darkTheme = false) {
                    SettingsScreen(
                        Appearance(), false, { _, _ -> }, { _, _ -> },
                        relays = links,
                        onClearAll = {
                            scope.launch {
                                clears.incrementAndGet()
                                allowClear.await()
                                credentials.clear()
                            }
                        },
                    )
                }
            }
            runBlocking {
                credentials.add(Credential("wss://relay-a.example.com", "d-1", "t-1"))
                credentials.add(Credential("wss://relay-b.example.com", "d-2", "t-2"))
            }
            compose.waitUntil(5_000) { hub.links.value.size == 2 }
            mount()
            for (button in listOf("取消", "清除")) {
                compose.onNodeWithTag("settingsClearPairingsRow").performScrollTo().performClick()
                compose.onNodeWithText("清除全部配对？").assertIsDisplayed()
                compose.mainClock.autoAdvance = false
                compose.onNodeWithText(button).performClick()
                compose.recreateDuringClose()
                mount()
                if (button == "取消") {
                    assertEquals("cancel keeps credentials", 2, runBlocking { credentials.all().size })
                    assertEquals(0, clears.get())
                }
            }
            allowClear.complete(Unit)
            compose.waitUntil("both relays disconnected", 5_000) { hub.links.value.isEmpty() }
            assertEquals(0, runBlocking { credentials.all().size })
            assertEquals(1, clears.get())
            compose.waitUntil(5_000) { lines.takeLast(2).all { it.closed } }
        } finally {
            compose.mainClock.autoAdvance = true
            scope.cancel()
        }
    }
}
