package clauderc.app.watch

import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.channels.Channel
import clauderc.app.ui.components.SnackState
import clauderc.app.tabSnack
import clauderc.app.chatBack
import clauderc.app.Selection
import androidx.compose.ui.Modifier
import androidx.compose.runtime.remember
import androidx.compose.foundation.clickable
import clauderc.app.OpenTapped
import clauderc.app.HomeRoute
import clauderc.app.ChatRoute
import androidx.navigation.toRoute
import androidx.navigation.compose.rememberNavController
import androidx.navigation.compose.composable
import androidx.navigation.compose.NavHost
import androidx.navigation.NavHostController
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.material3.Text
import androidx.activity.compose.setContent
import android.Manifest
import android.app.Activity
import android.app.AlarmManager
import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.content.Intent
import android.content.pm.PackageManager
import android.provider.Settings
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isSelected
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import clauderc.app.AppContainer
import clauderc.app.ClaudercApp
import clauderc.app.MainActivity
import clauderc.app.MainTab
import clauderc.app.data.Credential
import clauderc.app.data.SecretCipher
import clauderc.app.machines.PendingEntry
import clauderc.app.protocol.SessionState
import clauderc.app.testing.session
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

private object Plain : SecretCipher {
    override fun encrypt(plain: ByteArray) = plain
    override fun decrypt(sealed: ByteArray) = sealed
}

/** 「等你时通知」 on the phone: the notifications, the service behind them, the tap and the switch in 设置. */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w390dp-h844dp")
class WaitAlertsTest {
    @get:Rule val compose = createEmptyComposeRule()

    private val app = ApplicationProvider.getApplicationContext<Application>() as ClaudercApp
    private val manager = app.getSystemService(NotificationManager::class.java)
    private val shadow = shadowOf(app)
    private lateinit var container: AppContainer
    private var activity: ActivityScenario<MainActivity>? = null

    @Before fun pair() {
        // The app's own cannot read what is paired here, and would clear up after a phone without a pairing.
        app.container.scope.cancel()
        container = AppContainer(app, Plain)
        app.container = container
        shadow.grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        // Nothing listens there; the phone stays paired all the same.
        runBlocking { container.credentials.add(Credential("wss://127.0.0.1:9", "d", "t")) }
    }

    @After fun forget() {
        activity?.close()
        runBlocking {
            container.waitAlerts.set(false)
            container.credentials.clear()
        }
    }

    private fun until(what: String, done: () -> Boolean) {
        val end = System.nanoTime() + 5_000_000_000
        while (!done()) {
            check(System.nanoTime() < end) { what }
            ShadowLooper.idleMainLooper()
            Thread.sleep(10)
        }
    }

    private fun entry(id: String, name: String, state: SessionState = SessionState.Pending, detail: String? = null) =
        PendingEntry("m-1", "工作室 Mac mini", session(id, name, state, "default").copy(detail = detail, jobState = if (state == SessionState.Idle) "blocked" else null))

    private fun posted(id: String): Notification? = manager.activeNotifications.singleOrNull { it.tag == "m-1/$id" }?.notification
    private fun Notification.text(key: String) = extras.getCharSequence(key)?.toString()

    // ---- the notifications ----

    @Test fun aNotificationNamesTheSessionAndWhatItWaitsFor() {
        val n = container.notifications
        n.show(entry("a", "修复重连", detail = "Bash: go test ./...\n"), named = true)
        n.show(entry("b", "周报", SessionState.Idle), named = false)
        val a = posted("a")!!
        assertEquals("修复重连", a.text(Notification.EXTRA_TITLE))
        assertEquals("待确认 · Bash: go test ./...", a.text(Notification.EXTRA_TEXT))
        assertEquals("工作室 Mac mini", a.text(Notification.EXTRA_SUB_TEXT))
        assertEquals(NotificationManager.IMPORTANCE_HIGH, manager.getNotificationChannel(a.channelId).importance)
        val b = posted("b")!!
        assertEquals("等你回复", b.text(Notification.EXTRA_TEXT))
        assertNull("one machine needs no name", b.text(Notification.EXTRA_SUB_TEXT))
        assertEquals(setOf("m-1/a", "m-1/b"), n.shown())

        n.show(entry("a", "修复重连", SessionState.Idle, "要不要合并"), named = false)
        assertEquals("the same one again", 2, manager.activeNotifications.size)
        assertEquals("等你回复 · 要不要合并", posted("a")!!.text(Notification.EXTRA_TEXT))
        n.drop("m-1/a")
        assertEquals(setOf("m-1/b"), n.shown())
        // Opening the app takes them all down.
        container.watch.setForeground(true)
        assertEquals(emptySet<String>(), n.shown())
    }

    // ---- the service ----

    private fun nextStart(): String? = shadow.nextStartedService?.component?.shortClassName

    @Test fun theServiceRunsWhileTheSwitchIsOnAndTheAppHasBeenOnScreen() {
        container.watch.setForeground(true)
        until("not stopped") { shadow.nextStoppedService != null }
        assertNull("it is off by default", nextStart())
        runBlocking { container.waitAlerts.set(true) }
        until("not started") { nextStart() == ".watch.WatchService" }
        ShadowLooper.idleMainLooper()
        Thread.sleep(100)
        while (shadow.nextStoppedService != null || nextStart() != null) Unit
        runBlocking { container.waitAlerts.set(false) }
        until("not stopped") { shadow.nextStoppedService != null }
        assertNull(nextStart())
    }

    @Test fun theServiceShowsItselfAndLooksAfterItsConnection() {
        val service = Robolectric.buildService(WatchService::class.java).create()
        assertEquals(android.app.Service.START_STICKY, service.get().onStartCommand(null, 0, 1))
        assertEquals(WATCH_ID, shadowOf(service.get()).lastForegroundNotificationId)
        val alarms = shadowOf(app.getSystemService(AlarmManager::class.java))
        assertEquals(1, alarms.scheduledAlarms.size)
        assertTrue(alarms.scheduledAlarms.single().isAllowWhileIdle)
        service.destroy()
        assertEquals("no more looking once it is off", 0, alarms.scheduledAlarms.size)
    }

    private fun receive(action: String) {
        WatchReceiver().also { r ->
            app.registerReceiver(r, android.content.IntentFilter(action), android.content.Context.RECEIVER_NOT_EXPORTED)
            app.sendBroadcast(Intent(action).setPackage(app.packageName))
            ShadowLooper.idleMainLooper()
            app.unregisterReceiver(r)
        }
    }

    @Test fun aRestartBringsTheServiceBackOnlyWhenItIsOn() {
        receive(Intent.ACTION_BOOT_COMPLETED)
        Thread.sleep(300)
        assertNull(nextStart())
        runBlocking { container.waitAlerts.set(true) }
        for (action in listOf(Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED)) {
            while (nextStart() != null) Unit
            receive(action)
            until("not started by $action") { nextStart() == ".watch.WatchService" }
        }
        // Turned off in the system there is nobody to tell: what runs is ended.
        shadowOf(manager).setNotificationsEnabled(false)
        while (nextStart() != null || shadow.nextStoppedService != null) Unit
        receive(NotificationManager.ACTION_NOTIFICATION_CHANNEL_BLOCK_STATE_CHANGED)
        until("not stopped") { shadow.nextStoppedService != null }
        assertNull(nextStart())
    }

    @Test fun losingTheLastPairingTakesTheNotificationsAlong() {
        runBlocking { container.waitAlerts.set(true) }
        container.notifications.show(entry("a", "修复重连"), named = false)
        assertEquals(setOf("m-1/a"), container.notifications.shown())
        runBlocking { container.credentials.clear() }
        until("still there") { container.notifications.shown().isEmpty() }
    }

    // ---- the tap ----

    private fun tap(id: String): Intent = shadowOf(posted(id)!!.contentIntent).savedIntent

    private fun back() = activity!!.onActivity { it.onBackPressedDispatcher.onBackPressed() }

    @Test fun aTapOpensTheSessionFromAColdStart() {
        container.notifications.show(entry("a", "修复重连"), named = false)
        activity = ActivityScenario.launch(tap("a"))
        until("not opened") { compose.waitForIdle(); container.opening.value == null && container.selection.machineId.value == "m-1" }
        compose.onNodeWithTag("inkChatIsland").assertExists()
        back()
        compose.waitForIdle()
        compose.onNodeWithTag("inkChatIsland").assertDoesNotExist()
        compose.onNode(hasText("会话") and isSelected()).assertIsDisplayed()
        assertEquals(Lifecycle.State.RESUMED, activity!!.state)
    }

    @Test fun aTapOpensTheSessionWhenTheAppIsOpenElsewhere() {
        container.notifications.show(entry("a", "修复重连"), named = false)
        container.notifications.show(entry("b", "周报"), named = false)
        val a = tap("a")
        val b = tap("b")
        assertFalse("each has its own", a.data == b.data)
        activity = ActivityScenario.launch(MainActivity::class.java)
        container.selection.tab.value = MainTab.Settings
        container.selection.selectMachine("m-2")
        compose.waitForIdle()
        for (target in listOf(a, b)) {
            activity!!.onActivity { callNewIntent(it, target) }
            until("not opened") { compose.waitForIdle(); container.opening.value == null }
            assertEquals("m-1", container.selection.machineId.value)
            compose.onNodeWithTag("inkChatIsland").assertExists()
        }
        // One step back from the second one, not through the first.
        back()
        compose.waitForIdle()
        compose.onNodeWithTag("inkChatIsland").assertDoesNotExist()
        assertEquals(MainTab.Sessions, container.selection.tab.value)
    }

    @Test fun aTapClosesThePanelOfTheRoundButton() {
        container.notifications.show(entry("a", "修复重连"), named = false)
        val a = tap("a")
        activity = ActivityScenario.launch(MainActivity::class.java)
        compose.waitForIdle()
        compose.onNodeWithContentDescription("换目标机").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("添加目标机").assertIsDisplayed()
        activity!!.onActivity { callNewIntent(it, a) }
        until("not opened") { compose.waitForIdle(); container.opening.value == null }
        compose.onNodeWithTag("inkChatIsland").assertExists()
        compose.onNodeWithText("添加目标机").assertDoesNotExist()
    }

    /** Chat b was jumped to from chat a, which stays under it. */
    @Test fun backLeadsToTheListEvenFromAChatThatWasJumpedTo() {
        lateinit var nav: NavHostController
        val pages = mutableMapOf<String, String>()
        activity = ActivityScenario.launch(MainActivity::class.java)
        activity!!.onActivity {
            it.setContent {
                nav = rememberNavController()
                OpenTapped(container, nav) {}
                NavHost(nav, startDestination = HomeRoute) {
                    composable<HomeRoute> { Text("列表") }
                    composable<ChatRoute> {
                        pages[it.toRoute<ChatRoute>().sessionId] = it.id
                        Text("聊天 " + it.toRoute<ChatRoute>().sessionId, Modifier.clickable(onClick = chatBack(nav, it)))
                    }
                }
            }
        }
        compose.waitForIdle()
        compose.runOnIdle {
            nav.navigate(ChatRoute("m-1", "a"))
            nav.navigate(ChatRoute("m-1", "b", jumped = true))
        }
        compose.waitForIdle()
        val page = pages["b"]
        fun open() {
            container.opening.value = ChatTarget("m-1", "b")
            until("not opened") { compose.waitForIdle(); container.opening.value == null }
            compose.waitForIdle()
            compose.onNodeWithText("聊天 b").assertIsDisplayed()
        }
        open()
        assertEquals("the page and its subscription stay", page, pages["b"])
        compose.onNodeWithText("聊天 b").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("列表").assertIsDisplayed()

        // The same for the system's back.
        compose.runOnIdle {
            nav.navigate(ChatRoute("m-1", "a"))
            nav.navigate(ChatRoute("m-1", "b", jumped = true))
        }
        compose.waitForIdle()
        open()
        activity!!.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        compose.waitForIdle()
        compose.onNodeWithText("列表").assertIsDisplayed()
    }

    /** 会话 and 设置 are both there while one gives way to the other. */
    @Test fun aMessageDuringTheSwitchShowsOnTheTabThatStays() {
        val messages = Channel<String>(Channel.BUFFERED)
        val selection = Selection().apply { tab.value = MainTab.Settings }
        lateinit var leaving: SnackState
        lateinit var staying: SnackState
        activity = ActivityScenario.launch(MainActivity::class.java)
        activity!!.onActivity {
            it.setContent {
                val flow = remember { messages.receiveAsFlow() }
                leaving = tabSnack(selection, flow, MainTab.Settings)
                staying = tabSnack(selection, flow, MainTab.Sessions)
            }
        }
        compose.waitForIdle()
        selection.tab.value = MainTab.Sessions
        compose.waitForIdle()
        messages.trySend("预热没存上")
        compose.waitForIdle()
        assertEquals("预热没存上", staying.message)
        assertNull(leaving.message)
    }

    @Test fun anOldTapFromTheRecentAppsOpensNothing() {
        container.notifications.show(entry("a", "修复重连"), named = false)
        assertEquals(ChatTarget("m-1", "a"), tap("a").chatTarget())
        assertNull(tap("a").addFlags(Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY).chatTarget())
        assertNull(Intent(Intent.ACTION_MAIN).chatTarget())
    }

    // ---- the switch ----

    private fun row() = compose.onNodeWithTag("settingsWaitAlertsRow").performScrollTo()

    private fun settings() {
        activity = ActivityScenario.launch(MainActivity::class.java)
        container.selection.tab.value = MainTab.Settings
        until("no row") { compose.waitForIdle(); runCatching { row().assertExists() }.isSuccess }
    }

    private fun saved() = runBlocking { container.waitAlerts.on.first() }

    /** The next page of the system opened; asking for a permission is one of its own. */
    private fun startedAction(): String? = generateSequence { shadow.nextStartedActivity?.action }.firstOrNull { !it.endsWith("REQUEST_PERMISSIONS") }

    @Test fun theSwitchIsOffUntilTurnedOnAndThenAsksForTheBatteryExemption() {
        settings()
        while (startedAction() != null) Unit
        row().assertIsOff().performClick()
        until("not saved") { saved() }
        until("not on") { compose.waitForIdle(); runCatching { row().assertIsOn() }.isSuccess }
        assertEquals(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, startedAction())
        // Turned off in the system meanwhile: seen as off on the way back.
        shadowOf(manager).setNotificationsEnabled(false)
        activity!!.moveToState(Lifecycle.State.STARTED).moveToState(Lifecycle.State.RESUMED)
        compose.waitForIdle()
        row().assertIsOff()
        row().performClick()
        compose.waitForIdle()
        assertEquals("only the system's settings help now", Settings.ACTION_APP_NOTIFICATION_SETTINGS, startedAction())
    }

    /** The system's answer to the permission it was just asked for. */
    private fun answer(granted: Boolean) {
        activity!!.onActivity {
            val asked = shadowOf(it).lastRequestedPermission
            assertEquals(listOf(Manifest.permission.POST_NOTIFICATIONS), asked.requestedPermissions.toList())
            if (granted) {
                shadow.grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
                shadowOf(manager).setNotificationsEnabled(true)
            }
            // The dialog is gone; else the activity turns the next request down by itself.
            Activity::class.java.getDeclaredField("mHasCurrentPermissionsRequest").apply { isAccessible = true }.setBoolean(it, false)
            it.onRequestPermissionsResult(asked.requestCode, asked.requestedPermissions, intArrayOf(if (granted) PackageManager.PERMISSION_GRANTED else PackageManager.PERMISSION_DENIED))
        }
        compose.waitForIdle()
    }

    @Test fun withoutThePermissionTheSwitchStaysOffAndSaysSo() {
        shadow.denyPermissions(Manifest.permission.POST_NOTIFICATIONS)
        shadowOf(manager).setNotificationsEnabled(false)
        val packages = shadowOf(app.packageManager)
        settings()
        while (startedAction() != null) Unit

        packages.setShouldShowRequestPermissionRationale(Manifest.permission.POST_NOTIFICATIONS, true)
        row().performClick()
        answer(granted = false)
        row().assertIsOff()
        compose.onNodeWithText("没有通知权限，开不了").assertExists()
        assertFalse(saved())
        assertNull(startedAction())

        // Refused for good: the system answers without asking anybody, so its settings open.
        packages.setShouldShowRequestPermissionRationale(Manifest.permission.POST_NOTIFICATIONS, false)
        row().performClick()
        answer(granted = false)
        assertEquals(Settings.ACTION_APP_NOTIFICATION_SETTINGS, startedAction())
        assertFalse(saved())

        row().performClick()
        answer(granted = true)
        until("not saved") { saved() }
        until("not on") { compose.waitForIdle(); runCatching { row().assertIsOn() }.isSuccess }
    }
}

private fun callNewIntent(activity: MainActivity, intent: Intent) {
    val m = Activity::class.java.getDeclaredMethod("onNewIntent", Intent::class.java)
    m.isAccessible = true
    m.invoke(activity, intent)
}
