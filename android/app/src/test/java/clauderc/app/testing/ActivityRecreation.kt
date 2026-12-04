package clauderc.app.testing

import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.Composable
import androidx.compose.ui.test.junit4.AndroidComposeTestRule
import androidx.test.ext.junit.rules.ActivityScenarioRule

internal fun AndroidComposeTestRule<ActivityScenarioRule<ComponentActivity>, ComponentActivity>.mount(
    content: @Composable () -> Unit,
) {
    activityRule.scenario.onActivity { it.setContent(content = content) }
    waitForIdle()
}

internal fun AndroidComposeTestRule<ActivityScenarioRule<ComponentActivity>, ComponentActivity>.recreateDuringClose() {
    try {
        mainClock.advanceTimeBy(100)
        activityRule.scenario.recreate()
    } finally {
        mainClock.autoAdvance = true
    }
}
