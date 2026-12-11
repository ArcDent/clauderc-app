package clauderc.app.sessions

import androidx.compose.foundation.layout.width
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onChildren
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import clauderc.app.data.UiStyle
import clauderc.app.protocol.Account
import clauderc.app.protocol.UsageResponse
import clauderc.app.protocol.UsageWindow
import clauderc.app.protocol.Warmup
import clauderc.app.protocol.WarmupOutcome
import clauderc.app.protocol.WarmupResult
import clauderc.app.testing.machine
import clauderc.app.testing.sampleSessions
import clauderc.app.ui.components.AccountMetaRow
import clauderc.app.ui.components.SnackState
import clauderc.app.ui.components.WarmupUiState
import clauderc.app.ui.theme.Clauderc
import clauderc.app.ui.theme.ClaudercTheme
import java.time.Instant
import java.time.ZonedDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w390dp-h844dp")
class WarmupScreenTest {
    @get:Rule val compose = createComposeRule()

    private val account = Account("acc-1", "lin@example.com", "Max 5x")
    private val lastOk = WarmupResult(ZonedDateTime.now().withHour(22).withMinute(41).withSecond(0).toInstant(), WarmupOutcome.Sent)

    @Test fun usageSheetShowsAccountAndWarmupAndHidesBothWhenAccountAbsent() {
        val toggled = mutableListOf<String>()
        var usage by mutableStateOf(
            UsageResponse(
                available = true,
                fiveHour = UsageWindow(62.0, Instant.now().plusSeconds(3 * 3600)),
                sevenDay = UsageWindow(71.0, Instant.now().plusSeconds(4 * 86400)),
                fetchedAt = Instant.now(),
                account = account,
            ),
        )
        compose.setContent {
            ClaudercTheme(darkTheme = false, style = UiStyle.Tile) {
                SessionsScreen(
                    state = SessionsUiState(
                        machine = machine("m-1", "工作室 Mac mini"),
                        groups = groupSessions(sampleSessions, emptyMap()),
                        usage = usage,
                        warmup = WarmupUiState(local = Warmup(weekly = false, fiveHour = true, last = lastOk)),
                    ),
                    onRefresh = {}, onOpenChat = {}, onCreate = {}, onRename = { _, _ -> }, onStop = {}, onRemove = {},
                    onToggleWarmupWeekly = { toggled += "weekly" },
                    onToggleWarmupFiveHour = { toggled += "fiveHour" },
                )
            }
        }

        compose.onNodeWithTag("tileUsageCard").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("额度与用量").assertIsDisplayed()
        compose.onNodeWithText("lin@example.com").assertIsDisplayed()
        compose.onNodeWithText("Max 5x").assertIsDisplayed()
        compose.onNodeWithText("每周重置时预热").assertIsDisplayed()
        compose.onNodeWithText("5 小时到期时续上").assertIsDisplayed()
        compose.onNodeWithText("上次 22:41 成功").assertIsDisplayed()

        compose.onNodeWithTag("warmupSwitchWeekly").performClick()
        compose.onNodeWithTag("warmupSwitchFiveHour").performClick()
        assertEquals(listOf("weekly", "fiveHour"), toggled)

        usage = usage.copy(account = account.copy(plan = null))
        compose.onNodeWithText(account.email).assertIsDisplayed()
        compose.onNodeWithText("Max 5x").assertDoesNotExist()
        compose.onNodeWithTag("usageAccountRow").onChildren().assertCountEquals(2)
        compose.onNodeWithTag("warmupSwitchWeekly").assertIsDisplayed()
        compose.onNodeWithTag("warmupSwitchFiveHour").assertIsDisplayed()

        // When account is absent, neither the account row nor warmup controls are shown.
        usage = usage.copy(account = null)
        compose.waitForIdle()
        compose.onNodeWithTag("usageAccountRow").assertDoesNotExist()
        compose.onNodeWithTag("warmupControls").assertDoesNotExist()
    }

    @Test fun narrowAccountRowKeepsBothEmailAndLongPlanVisible() {
        val plan = "Very long plan name ".repeat(8)
        compose.setContent {
            ClaudercTheme(darkTheme = false, style = UiStyle.Tile) {
                AccountMetaRow(account.copy(plan = plan), Modifier.width(210.dp))
            }
        }
        for (text in listOf(account.email, plan)) {
            val tag = compose.onNodeWithText(text).assertIsDisplayed()
            assertTrue(tag.fetchSemanticsNode().boundsInRoot.width > 0f)
        }
    }

    @Test fun inkStatusPanelShowsPeerLockWithoutBorrowingLocalLast() {
        val snack = SnackState()
        val toggled = mutableListOf<String>()
        compose.setContent {
            ClaudercTheme(darkTheme = true, style = UiStyle.Ink) {
                SessionsScreen(
                    state = SessionsUiState(
                        machine = machine("m-2", "MacBook Pro"),
                        groups = groupSessions(sampleSessions, emptyMap()),
                        usage = UsageResponse(
                            available = true,
                            fiveHour = UsageWindow(62.0),
                            sevenDay = UsageWindow(71.0),
                            account = account,
                        ),
                        warmup = WarmupUiState(
                            local = Warmup(weekly = false, fiveHour = false, last = lastOk),
                            peerMachineName = "工作室 Mac mini",
                            peerWarmup = Warmup(weekly = false, fiveHour = true, last = null),
                        ),
                    ),
                    onRefresh = {}, onOpenChat = {}, onCreate = {}, onRename = { _, _ -> }, onStop = {}, onRemove = {},
                    snack = snack,
                    onToggleWarmupFiveHour = {
                        toggled += "fiveHour"
                        snack.show("已在 工作室 Mac mini 开着")
                    },
                )
            }
        }

        compose.onNodeWithTag("inkMachinePill").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("lin@example.com").assertIsDisplayed()
        compose.onNodeWithText("Max 5x").assertIsDisplayed()
        // Peer has no last record: only shows 「在 工作室 Mac mini 上开着」, never borrows local's 22:41.
        compose.onNodeWithText("在 工作室 Mac mini 上开着").assertIsDisplayed()
        compose.onNodeWithText("上次 22:41 成功", substring = true).assertDoesNotExist()

        compose.onNodeWithTag("warmupSwitchFiveHour").performClick()
        compose.waitForIdle()
        assertEquals(listOf("fiveHour"), toggled)
        compose.onNodeWithText("已在 工作室 Mac mini 开着").assertIsDisplayed()
    }

    @Test fun clashShowsLocalSwitchesInAccentAndFallsBackToPeerAfterTurningOff() {
        val snack = SnackState()
        var warmup by mutableStateOf(
            WarmupUiState(
                local = Warmup(weekly = false, fiveHour = true, last = lastOk),
                peerMachineName = "工作室 Mac mini",
                peerWarmup = Warmup(weekly = true, fiveHour = false, last = null),
            ),
        )
        var accent = Color.Unspecified
        var fg2 = Color.Unspecified
        compose.setContent {
            ClaudercTheme(darkTheme = false, style = UiStyle.Tile) {
                accent = Clauderc.colors.accent
                fg2 = Clauderc.colors.fg2
                SessionsScreen(
                    state = SessionsUiState(
                        machine = machine("m-2", "MacBook Pro"),
                        groups = groupSessions(sampleSessions, emptyMap()),
                        usage = UsageResponse(
                            available = true,
                            fiveHour = UsageWindow(62.0),
                            sevenDay = UsageWindow(71.0),
                            account = account,
                        ),
                        warmup = warmup,
                    ),
                    onRefresh = {}, onOpenChat = {}, onCreate = {}, onRename = { _, _ -> }, onStop = {}, onRemove = {},
                    snack = snack,
                    onToggleWarmupWeekly = {
                        if (warmup.local?.weekly == true) warmup = warmup.copy(local = warmup.local!!.copy(weekly = false))
                        else snack.show("已在 工作室 Mac mini 开着")
                    },
                    onToggleWarmupFiveHour = {
                        if (warmup.local?.fiveHour == true) warmup = warmup.copy(local = warmup.local!!.copy(fiveHour = false))
                        else snack.show("已在 工作室 Mac mini 开着")
                    },
                )
            }
        }

        fun noteColor(text: String): Color {
            val out = mutableListOf<TextLayoutResult>()
            compose.onNode(hasText(text) and hasAnyAncestor(hasTestTag("warmupNote")), useUnmergedTree = true)
                .fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action!!.invoke(out)
            return out.first().layoutInput.style.color
        }

        compose.onNodeWithTag("tileUsageCard").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("warmupSwitchWeekly").assertIsOff()
        compose.onNodeWithTag("warmupSwitchFiveHour").assertIsOn()
        compose.onNodeWithText("在 工作室 Mac mini 上也开着，只能留一台 · 上次 22:41 成功").assertIsDisplayed()
        assertEquals(accent, noteColor("在 工作室 Mac mini 上也开着，只能留一台 · 上次 22:41 成功"))

        // Tapping the switch that is off locally shows the peer toast.
        compose.onNodeWithTag("warmupSwitchWeekly").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("已在 工作室 Mac mini 开着").assertIsDisplayed()

        // Turning off the only active local switch returns to the peer-only away view.
        compose.onNodeWithTag("warmupSwitchFiveHour").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("warmupSwitchWeekly").assertIsOn()
        compose.onNodeWithTag("warmupSwitchFiveHour").assertIsOff()
        compose.onNodeWithText("在 工作室 Mac mini 上开着").assertIsDisplayed()
        assertEquals(fg2, noteColor("在 工作室 Mac mini 上开着"))
    }
}
