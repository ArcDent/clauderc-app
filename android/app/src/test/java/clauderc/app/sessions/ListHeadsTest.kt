package clauderc.app.sessions

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import androidx.compose.ui.unit.width
import androidx.test.ext.junit.runners.AndroidJUnit4
import clauderc.app.Selection
import clauderc.app.protocol.SessionState
import clauderc.app.protocol.Subagent
import clauderc.app.testing.machine
import clauderc.app.testing.sampleProfiles
import clauderc.app.testing.session
import clauderc.app.ui.theme.ClaudercTheme
import clauderc.app.ui.theme.LightColors
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w360dp-h800dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ListHeadsTest {
    @get:Rule val compose = createComposeRule()
    private val root = session("a", "原会话", SessionState.Stopped, "default", cwd = "/one")
    private val other = root.copy(id = "b", name = "另一条", cwd = "/two")
    private val group = SessionGroup(sampleProfiles.first(), "官方", false, null, listOf(root, other))
    private var groups by mutableStateOf(listOf(group))
    private var filter by mutableStateOf<String?>(null)
    private var saves = 0

    private fun show(tab: InkListTab = InkListTab.All, scale: Float = 1f) {
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, scale)) {
                ClaudercTheme(darkTheme = false) {
                    Box(Modifier.fillMaxSize().background(LightColors.bg)) {
                        SessionsScreen(SessionsUiState(machine("m", "电脑"), groups), {}, {}, {}, { _, _ -> }, {}, {},
                            onToggle = { saves++ }, onToggleDir = { _, _ -> saves++ }, initialInkTab = tab,
                            dirFilter = filter, onSelectDirFilter = { filter = it })
                    }
                }
            }
        }
    }

    private fun text(s: String) = compose.onNodeWithText(s, useUnmergedTree = true).getUnclippedBoundsInRoot()
    private fun middle(s: String) = (text(s).top + text(s).bottom) / 2

    @Test fun threeColumnsAndFourDistances() {
        groups = listOf(group.copy(foldedDirs = setOf("/one", "/two"))) + sampleProfiles.drop(1).take(2).map {
            SessionGroup(it, it.id, true, null, emptyList())
        }
        show()
        assertEquals(24f, text("官方").left.value, 1f)
        val folder = compose.onNodeWithTag("folder:/one", true).getUnclippedBoundsInRoot()
        assertEquals(35f, ((folder.left + folder.right) / 2).value, 1f)
        assertEquals(50f, text("one").left.value, 1f)
        assertEquals(44f, (middle("one") - middle("官方")).value, 1f)
        assertEquals(52f, (middle("two") - middle("one")).value, 1f)
        assertEquals(78f, (middle("api.anthropic.com") - middle("two")).value, 1f)
        assertEquals(60f, (middle("anyrouter.top") - middle("api.anthropic.com")).value, 1f)
    }

    @Config(qualifiers = "w430dp-h800dp")
    @Test fun folderAndBackgroundTradePlacesWithTheStack() {
        show()
        assertEquals(text("one").left, text("原会话").left)
        assertEquals(376f, compose.onNodeWithTag("dirCount:/one", true).getUnclippedBoundsInRoot().right.value, 1f)
        val card = compose.onNodeWithTag("sessionCard:a", true).getUnclippedBoundsInRoot()
        assertEquals(7f, (card.top - text("one").bottom).value, 1f)
        val y = with(compose.density) { middle("one").roundToPx() }
        fun pixel(x: Int) = compose.onRoot().captureToImage().toPixelMap()[with(compose.density) { x.dp.roundToPx() }, y]
        assertEquals(LightColors.bg, pixel(22))
        assertEquals(LightColors.bg, pixel(35))
        compose.onNodeWithText("one").performClick()
        compose.onNodeWithTag("sessionRow:a").assertDoesNotExist()
        assertEquals(LightColors.session, pixel(22))
        assertEquals(LightColors.fg2, pixel(35))
    }

    @Test fun outerAndInnerCornersFollowVisibleFamilies() {
        groups = listOf(group.copy(sessions = listOf(root, root.copy(id = "x"), root.copy(id = "y"), other)))
        show()
        val pixels = compose.onRoot().captureToImage().toPixelMap()
        fun corners(id: String, top: Int, bottom: Int) {
            val b = compose.onNodeWithTag("sessionCard:$id", true).fetchSemanticsNode().boundsInRoot
            // At 3.5dp from each edge the point lies inside an 8dp corner, outside a 16dp one.
            for (x in listOf(b.left.toInt() + 3, b.right.toInt() - 4)) {
                assertEquals(if (top == 16) LightColors.bg else LightColors.session, pixels[x, b.top.toInt() + 3])
                assertEquals(if (bottom == 16) LightColors.bg else LightColors.session, pixels[x, b.bottom.toInt() - 4])
            }
        }
        corners("a", 16, 8); corners("x", 8, 8); corners("y", 8, 16); corners("b", 16, 16)
    }

    @Test fun largerTextKeepsFamilySpacingAndOnlyHiddenForksNeedTheExtraDot() {
        val fork = root.copy(id = "f", name = "子会话", state = SessionState.Pending, forkOf = root.id)
        val family = group.copy(sessions = listOf(root, fork, other.copy(cwd = root.cwd)))
        groups = listOf(family)
        show(scale = 1.3f)
        fun bottom(id: String) = compose.onNodeWithTag("rowSub:$id", true).getUnclippedBoundsInRoot().bottom
        val dot = compose.onNode(hasContentDescription("已停止") and hasAnyAncestor(hasTestTag("sessionRow:a")), true).getUnclippedBoundsInRoot()
        assertEquals(35f, ((dot.left + dot.right) / 2).value, 1f)
        assertEquals(middle("原会话").value, ((dot.top + dot.bottom) / 2).value, 1f)
        assertEquals(16f, (text("子会话").top - bottom("a")).value, 1f)
        assertEquals(32f, (text("另一条").top - bottom("f")).value, 1f)
        assertEquals(7f, (compose.onNodeWithTag("sessionCard:a", true).getUnclippedBoundsInRoot().top - text("one").bottom).value, 1f)
        compose.onNodeWithTag("forkWait:a", true).assertDoesNotExist()
        groups = listOf(family.copy(foldedForks = setOf("a")))
        compose.onNodeWithTag("forkWait:a", true).assertIsDisplayed()
    }

    @Test fun agentDashesMoveOnlyWhileTheForkTreeIsVisible() {
        val parent = root.copy(state = SessionState.Working, agents = listOf(Subagent("agent", "Explore", "检查目录", running = true)))
        val family = group.copy(sessions = listOf(parent, other.copy(cwd = root.cwd, forkOf = root.id)))
        groups = listOf(family)
        show()
        val x = compose.onNodeWithTag("treeLine:a", true).fetchSemanticsNode().boundsInRoot.left.toInt()
        fun dashOffset(): Int {
            val image = compose.onRoot().captureToImage().toPixelMap()
            val y = compose.onNodeWithTag("agentRows", true).fetchSemanticsNode().boundsInRoot.top.toInt()
            return (0..8).first { dx -> (0..6).map { dy -> image[x + dx, y + dy] }.distinct().size > 1 }
        }
        assertEquals(6, dashOffset())
        groups = listOf(family.copy(foldedForks = setOf("a")))
        assertEquals(0, dashOffset())
    }

    @Test fun tappingTheProfileCountsOnlyShownRowsOfTheSelectedDirectory() {
        val pending = root.copy(state = SessionState.Pending, branch = "main")
        groups = listOf(group.copy(sessions = listOf(pending, pending.copy(id = "x", branch = "dev"), other), branchFilters = mapOf("/one" to "main")))
        filter = "/one"
        show()
        compose.onNodeWithText("官方").performClick()
        compose.onNode(hasText("官方") and hasText("1 个会话") and hasText("1 个等你")).assertIsDisplayed()
        compose.onNodeWithText("one").assertDoesNotExist()
    }

    @Test fun selectingOpensOnceAndClearingRestoresBothFoldsWithoutWriting() {
        groups = listOf(group.copy(collapsed = true, foldedDirs = setOf("/one")))
        show()
        compose.onNodeWithText("one").assertDoesNotExist()
        filter = "/one"
        compose.onNodeWithText("原会话").assertIsDisplayed()
        compose.onNodeWithText("one").performClick()
        compose.onNodeWithText("原会话").assertDoesNotExist()
        compose.onNodeWithContentDescription("清除目录筛选").performClick()
        compose.onNodeWithText("one").assertDoesNotExist()
        assertEquals(0, saves)
        compose.onNodeWithText("官方").performClick()
        compose.onNodeWithText("one").assertIsDisplayed()
        compose.onNodeWithText("原会话").assertDoesNotExist()
    }

    @Test fun aTitleFoldedUnderAFilterStaysSoUntilAnotherDirectoryIsPicked() {
        val selection = Selection()
        selection.openSessionDir("/one")
        var here by mutableStateOf(true)
        compose.setContent {
            ClaudercTheme(darkTheme = false) {
                if (here) SessionsScreen(SessionsUiState(machine("m", "电脑"), groups), {}, {}, {}, { _, _ -> }, {}, {},
                    onToggleDir = { _, _ -> saves++ }, initialInkTab = InkListTab.All,
                    dirFilter = selection.sessionDir.collectAsState().value, onSelectDirFilter = selection::pickSessionDir,
                    dirFolds = selection.sessionDirFolds.collectAsState().value, onDirFold = selection::foldInDir)
            }
        }
        fun leaveAndReturn() {
            here = false
            compose.waitForIdle()
            here = true
        }
        compose.onNodeWithText("one").performClick()
        compose.onNodeWithText("原会话").assertDoesNotExist()
        leaveAndReturn()
        compose.onNodeWithText("one").assertIsDisplayed()
        compose.onNodeWithText("原会话").assertDoesNotExist()
        compose.onNodeWithText("one").performClick()
        leaveAndReturn()
        compose.onNodeWithText("原会话").assertIsDisplayed()

        compose.onNodeWithText("one").performClick()
        selection.pickSessionDir("/two")
        compose.onNodeWithText("另一条").assertIsDisplayed()
        selection.pickSessionDir("/one")
        compose.onNodeWithText("原会话").assertIsDisplayed()
        assertEquals(0, saves)
    }

    @Test fun emptyActiveCountAndButtonFollowTheFilter() {
        filter = "/one"
        show(InkListTab.Active)
        compose.onNodeWithText("查看全部 1 个会话").assertIsDisplayed()
        groups = listOf(group.copy(sessions = listOf(other)))
        compose.onNodeWithText("查看全部", substring = true).assertDoesNotExist()
        compose.onNodeWithText("当前没有活跃的会话").assertIsDisplayed()
    }

    @Test fun removingTheLastMatchDoesNotReleaseTheFilter() {
        filter = "/one"
        show()
        compose.onNodeWithText("原会话").assertIsDisplayed()
        groups = listOf(group.copy(sessions = listOf(other)))
        compose.onNodeWithText("只看 one（0 个会话）").assertIsDisplayed()
        compose.onNodeWithText("没有会话").assertIsDisplayed()
        compose.onNodeWithText("另一条").assertDoesNotExist()
    }

    @Test fun firstTitleTapClosesOnlyTheSwipeAndTheBranchOpensItsOwnMenu() {
        groups = listOf(group.copy(sessions = listOf(root.copy(branch = "x"))))
        show()
        compose.onNodeWithTag("sessionRow:a").performTouchInput { swipeLeft() }
        compose.onNodeWithTag("swipeAction").assertIsDisplayed()
        val button = compose.onNodeWithTag("swipeButton", true).getUnclippedBoundsInRoot()
        assertEquals(42.dp, button.width); assertEquals(42.dp, button.height)
        compose.onNodeWithText("one").performClick()
        compose.onNodeWithTag("swipeAction").assertDoesNotExist()
        compose.onNodeWithText("原会话").assertIsDisplayed()
        assertEquals(0, saves)

        val branch = compose.onNodeWithText("x")
        val bounds = branch.getUnclippedBoundsInRoot()
        assertTrue(bounds.width >= 48.dp && bounds.height >= 48.dp)
        branch.performClick()
        compose.onNodeWithText("one 的分支").assertIsDisplayed()
        assertEquals(0, saves)
    }
}
