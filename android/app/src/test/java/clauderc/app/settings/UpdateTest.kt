package clauderc.app.settings

import android.content.ActivityNotFoundException
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.Signature
import android.content.pm.SigningInfo
import android.provider.Settings
import android.system.ErrnoException
import android.system.OsConstants
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.click
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import clauderc.app.data.Appearance
import clauderc.app.data.UiStyle
import clauderc.app.ui.theme.ClaudercTheme
import java.io.File
import java.io.IOException
import java.nio.file.FileSystemException
import java.nio.file.Files
import java.security.MessageDigest
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import mockwebserver3.SocketEffect
import okhttp3.OkHttpClient
import okhttp3.tls.HeldCertificate
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w390dp-h844dp")
class UpdateTest {
    @get:Rule val temp = TemporaryFolder()
    @get:Rule val compose = createComposeRule()

    private lateinit var server: MockWebServer
    private lateinit var client: OkHttpClient
    private lateinit var scope: CoroutineScope
    private lateinit var updatesDir: File

    private val apkBytes = "fake-signed-clauderc-apk-payload".toByteArray()
    private val apkSha256 = MessageDigest.getInstance("SHA-256").digest(apkBytes).joinToString("") { "%02x".format(it) }

    private class FakeHost(
        var versionCode: Long = 1L,
        var canInstall: Boolean = true,
    ) : UpdateHost {
        val installedApks = mutableListOf<File>()
        val openedUrls = mutableListOf<String>()
        var settingsOpened = 0
        var beforeInstall: (File) -> Unit = {}

        override fun installedVersionCode(): Long = versionCode
        override fun canRequestPackageInstalls(): Boolean = canInstall
        override fun openUnknownSourcesSettings(): Boolean { settingsOpened++; return true }
        override fun openApkInstaller(apkFile: File): Boolean {
            beforeInstall(apkFile)
            return installedApks.add(apkFile)
        }
        override fun openBrowser(url: String): Boolean = openedUrls.add(url)
        override fun copyText(text: String) = error("Browser opened")
    }

    private class MemoryPendingStore : PendingUpdateStore {
        private var pending: PendingUpdate? = null
        private var verified: VerifiedUpdate? = null
        override fun load() = pending
        override fun save(value: PendingUpdate?) { pending = value }
        override fun loadVerified() = verified
        override fun saveVerified(value: VerifiedUpdate?) { verified = value }
    }

    @Before fun setUp() {
        // FileProvider keeps the folder of the first test in this JVM, and each test has its own.
        FileProvider::class.java.getDeclaredField("sCache").apply { isAccessible = true }.let { (it.get(null) as MutableMap<*, *>).clear() }
        server = MockWebServer()
        server.start()
        client = OkHttpClient.Builder().build()
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        updatesDir = temp.newFolder("updates")
    }

    @After fun tearDown() {
        scope.cancel()
        server.close()
    }

    private fun controller(
        host: UpdateHost = FakeHost(),
        verifier: ApkVerifier = ApkVerifier { _, _ -> ApkVerifyResult.Ok },
        toasts: MutableList<String> = mutableListOf(),
        apiBase: String = server.url("/").toString().trimEnd('/'),
        downloadPrefix: String = server.url("/releases/download/").toString(),
        nowMillis: Long = 1_700_000_000_000L,
        clock: () -> Long = { nowMillis },
        store: PendingUpdateStore = MemoryPendingStore(),
        foreground: Boolean = true,
        io: CoroutineDispatcher = Dispatchers.IO,
        main: CoroutineDispatcher = Dispatchers.Default,
        createDirectories: (File) -> Unit = { Files.createDirectories(it.toPath()) },
    ) = UpdateController(
        http = client,
        scope = scope,
        updatesDir = updatesDir,
        verifier = verifier,
        host = host,
        pendingUpdateStore = store,
        onToast = { toasts += it },
        apiBaseUrl = apiBase,
        allowedDownloadPrefix = downloadPrefix,
        clockMillis = clock,
        ioDispatcher = io,
        mainDispatcher = main,
        createDirectories = createDirectories,
    ).also { if (foreground) it.onResume() }

    private fun releaseJson(
        tag: String = "v1.3.7",
        htmlUrl: String = "https://github.com/ArcDent/clauderc-app/releases/tag/$tag",
        assetsJson: String = apkAssetJson(),
    ) = """{"tag_name":"$tag","html_url":"$htmlUrl","assets":[$assetsJson]}"""

    private fun apkAssetJson(
        name: String = "clauderc-1.3.7.apk",
        url: String = server.url("/releases/download/v1.3.7/$name").toString(),
        size: Int = apkBytes.size,
        digest: String? = "sha256:$apkSha256",
    ): String {
        val d = if (digest != null) ""","digest":"$digest"""" else ""
        return """{"name":"$name","size":$size,"browser_download_url":"$url"$d}"""
    }

    private suspend fun UpdateController.awaitState(predicate: (UpdateState) -> Boolean): UpdateState =
        withTimeout(5_000) { state.first(predicate) }

    @Test fun versionTagConversionMatchesReleaseWorkflow() {
        assertEquals(1020399L, parseTagVersionCode("v1.2.3"))
        assertEquals(1030799L, parseTagVersionCode("v1.3.7"))
        assertEquals(1020301L, parseTagVersionCode("v1.2.3-beta.1"))
        assertEquals(1020300L, parseTagVersionCode("v1.2.3-beta"))
        assertEquals(1020398L, parseTagVersionCode("v1.2.3-rc.120"))
        assertNull(parseTagVersionCode("1.2.3"))
        assertNull(parseTagVersionCode("v1.100.0"))
        assertNull(parseTagVersionCode("nightly"))
    }

    @Test fun betaInstallDetectsNewerReleaseAndSendsExpectedHeaders() = runBlocking {
        server.enqueue(MockResponse.Builder().code(200).body(releaseJson()).build())
        val host = FakeHost(versionCode = 1L) // 1.0.0-beta default versionCode
        val c = controller(host = host)

        c.check()
        val s = c.awaitState { it.phase == UpdatePhase.Available }

        assertEquals("1.3.7", s.release?.version)
        assertEquals(1030799L, s.release?.versionCode)
        assertNull(s.banner)
        val req = server.takeRequest()
        assertEquals("/repos/ArcDent/clauderc-app/releases/latest", req.target)
        assertEquals("application/vnd.github+json", req.headers["Accept"])
        assertEquals("clauderc-android", req.headers["User-Agent"])
    }

    private suspend fun UpdateController.awaitIdleWithToast(toasts: List<String>): UpdateState = withTimeout(5_000) {
        // The toast callback runs after Idle and does not emit another state.
        while (toasts.isEmpty()) delay(10)
        state.first { it.phase == UpdatePhase.Idle }
    }

    @Test fun sameVersionShowsAlreadyLatestToast() = runBlocking {
        server.enqueue(MockResponse.Builder().code(200).body(releaseJson("v1.3.7")).build())
        val toasts = CopyOnWriteArrayList<String>()
        val c = controller(host = FakeHost(versionCode = 1030799L), toasts = toasts)

        c.check()
        val s = c.awaitIdleWithToast(toasts)

        assertNull(s.release)
        assertNull(s.banner)
        assertEquals(listOf("已是最新版本"), toasts)
    }

    @Test fun newerPrereleaseAndHigherTestBuildShowNewerThanReleaseToast() = runBlocking {
        for (installed in listOf(1040001L, 9999999L)) {
            server.enqueue(MockResponse.Builder().code(200).body(releaseJson("v1.3.7")).build())
            val toasts = CopyOnWriteArrayList<String>()
            val c = controller(host = FakeHost(versionCode = installed), toasts = toasts)

            c.check()
            c.awaitIdleWithToast(toasts)
            assertEquals(listOf("已装的版本比最新正式版还新"), toasts)
        }
    }

    @Test fun debugOnlyNoApkBadTagAndForeignUrlRefuseDownload() = runBlocking {
        val cases = listOf(
            releaseJson(assetsJson = apkAssetJson(name = "clauderc-1.3.7-debug.apk")),
            releaseJson(assetsJson = ""),
            releaseJson(tag = "bad-tag", htmlUrl = "https://evil.example.com/release"),
            releaseJson(assetsJson = apkAssetJson(url = "https://evil.example.com/clauderc-1.3.7.apk")),
        )
        for ((index, json) in cases.withIndex()) {
            server.enqueue(MockResponse.Builder().code(200).body(json).build())
            val host = FakeHost(versionCode = 1L)
            val c = controller(host = host)

            c.check()
            val s = c.awaitState { it.phase == UpdatePhase.Idle && it.banner != null }

            assertNull(s.release)
            assertEquals("这个版本没有可安装的正式包", s.banner?.message)
            assertEquals(UpdateBannerAction.OpenReleases, s.banner?.action)
            c.onBannerAction()
            val expectedPage = if (index == 2) DEFAULT_RELEASES_PAGE else "https://github.com/ArcDent/clauderc-app/releases/tag/v1.3.7"
            assertEquals(listOf(expectedPage), host.openedUrls)
        }
    }

    @Test fun latestReleaseWithOnlyDebugApkRemovesPreviousInstallButton() = runBlocking {
        val c = controller()
        server.enqueue(MockResponse.Builder().body(releaseJson()).build())
        c.check()
        var state by mutableStateOf(c.awaitState { it.phase == UpdatePhase.Available })
        compose.setContent {
            ClaudercTheme(darkTheme = false, style = UiStyle.Plate) {
                UpdateRow(state, c::check, c::download, c::cancel, c::retry)
            }
        }
        compose.onNodeWithText("下载安装").assertIsDisplayed()

        val debugApk = apkAssetJson(name = "clauderc-1.3.8-debug.apk")
        server.enqueue(MockResponse.Builder().body(releaseJson("v1.3.8", assetsJson = debugApk)).build())
        c.check()
        state = c.awaitState { it.banner != null }
        compose.onNodeWithText("下载安装").assertDoesNotExist()
        assertNull(state.release)
        assertEquals("这个版本没有可安装的正式包", state.banner?.message)
    }

    @Test fun rateLimitOfflineAndMalformedContentReportExactReasons() = runBlocking {
        val now = 1_700_000_000_000L

        // retry-after = 61s -> ceil = 2 minutes
        server.enqueue(MockResponse.Builder().code(429).addHeader("retry-after", "61").build())
        val c1 = controller(nowMillis = now)
        c1.check()
        assertEquals("GitHub 暂时限流，约 2 分钟后再试", c1.awaitState { it.banner != null }.banner?.message)

        // x-ratelimit-reset 5 minutes ahead -> 5 minutes
        val resetSec = (now / 1000L) + 250L
        server.enqueue(MockResponse.Builder().code(403).addHeader("x-ratelimit-reset", resetSec.toString()).addHeader("x-ratelimit-remaining", "0").build())
        val c2 = controller(nowMillis = now)
        c2.check()
        assertEquals("GitHub 暂时限流，约 5 分钟后再试", c2.awaitState { it.banner != null }.banner?.message)

        // rate limit with no retry headers
        server.enqueue(MockResponse.Builder().code(429).build())
        val c3 = controller(nowMillis = now)
        c3.check()
        assertEquals("GitHub 暂时限流，稍后再试", c3.awaitState { it.banner != null }.banner?.message)

        // malformed body & non-2xx HTTP
        server.enqueue(MockResponse.Builder().code(200).body("not-json").build())
        val c4 = controller()
        c4.check()
        assertEquals("GitHub 返回了看不懂的内容", c4.awaitState { it.banner != null }.banner?.message)

        server.enqueue(MockResponse.Builder().code(400).build())
        val c5 = controller()
        c5.check()
        assertEquals("GitHub 返回了看不懂的内容", c5.awaitState { it.banner != null }.banner?.message)

        // offline (unreachable local port)
        val dead = MockWebServer().apply { start() }
        val deadUrl = dead.url("/").toString().trimEnd('/')
        dead.close()
        val c6 = controller(apiBase = deadUrl)
        c6.check()
        val offlineState = c6.awaitState { it.banner != null }
        assertEquals("连不上 GitHub", offlineState.banner?.message)
        assertEquals(UpdateBannerAction.OpenReleases, offlineState.banner?.action)
    }

    @Test fun validDownloadCleansOldFilesVerifiesAndOpensInstaller() = runBlocking {
        val stale = File(updatesDir, "old.apk").apply { writeText("old") }
        server.enqueue(MockResponse.Builder().code(200).body(releaseJson()).build())
        server.enqueue(MockResponse.Builder().code(200).body(String(apkBytes)).build())
        val host = FakeHost(versionCode = 1L)
        val toasts = mutableListOf<String>()
        val c = controller(host = host, toasts = toasts)

        c.check()
        c.awaitState { it.phase == UpdatePhase.Available }
        c.download()
        c.awaitState { host.installedApks.isNotEmpty() && it.phase == UpdatePhase.Available }

        assertFalse(stale.exists())
        assertEquals(1, host.installedApks.size)
        assertEquals("clauderc-1.3.7.apk", host.installedApks.single().name)
        assertTrue(host.installedApks.single().exists())
        assertTrue("returning from installer shows no success toast", toasts.isEmpty())
    }

    private suspend fun UpdateController.checkAndDownload() {
        server.enqueue(MockResponse.Builder().body(releaseJson()).build())
        server.enqueue(MockResponse.Builder().body(String(apkBytes)).build())
        check()
        awaitState { it.phase == UpdatePhase.Available }
        download()
        awaitState { it.phase == UpdatePhase.Available }
    }

    @Test fun savedPackageSurvivesControllerRestartAndAutomaticallyOpensOnce() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val store = PrefsPendingUpdateStore(context)
        val now = 1_700_000_000_000L
        controller(store = store, foreground = false).checkAndDownload()
        val file = updatesDir.walk().single { it.extension == "apk" }
        val saved = VerifiedUpdate("1.3.7", 1030799L, file.path, apkSha256, now, opened = false)
        val restoredStore = PrefsPendingUpdateStore(context)
        assertEquals(saved, restoredStore.loadVerified())

        val host = FakeHost()
        val restored = controller(host, store = restoredStore, foreground = false, nowMillis = now + 300_000)
        restored.cleanUpOnStart()
        assertTrue(file.exists())
        assertNull(restored.state.value.release)
        host.beforeInstall = { assertEquals(saved.copy(opened = true), restoredStore.loadVerified()) }
        restored.onResume()
        restored.awaitState { it.phase == UpdatePhase.Idle }
        restored.onResume()
        assertEquals(listOf(file), host.installedApks)
        assertEquals(2, server.requestCount)
    }

    @Test fun dayOldPackageIsNotOpenedAutomaticallyButCanBeInstalledWithoutDownload() = runBlocking {
        val store = MemoryPendingStore()
        controller(store = store, foreground = false).checkAndDownload()
        val host = FakeHost()
        val c = controller(host, store = store, nowMillis = 1_700_086_400_000L)
        assertEquals(UpdatePhase.Idle, c.state.value.phase)
        assertTrue(host.installedApks.isEmpty())
        server.enqueue(MockResponse.Builder().body(releaseJson()).build())
        c.check()
        c.awaitState { it.phase == UpdatePhase.Available }
        c.download()
        c.awaitState { it.phase == UpdatePhase.Available }
        assertEquals(File(checkNotNull(store.loadVerified()).path), host.installedApks.single())
        assertEquals(3, server.requestCount)
    }

    @Test fun backgroundVerificationLeavesInstallButtonAvailableAfterElevenMinutes() = runBlocking {
        var now = 1_700_000_000_000L
        val host = FakeHost()
        val c = controller(host, foreground = false, clock = { now })
        c.checkAndDownload()
        now += 660_000L
        c.onResume()
        assertEquals(UpdatePhase.Available, c.state.value.phase)
        assertTrue(host.installedApks.isEmpty())
        assertEquals(2, server.requestCount)
    }

    @Test fun clockRollbackDoesNotAutomaticallyOpenVerifiedApk() = runBlocking {
        val now = 1_700_000_000_000L
        val store = MemoryPendingStore()
        controller(store = store, foreground = false, nowMillis = now).checkAndDownload()

        val host = FakeHost()
        val c = controller(host, store = store, nowMillis = now - 1L, foreground = false)
        c.onResume()
        assertEquals(UpdatePhase.Idle, c.state.value.phase)
        assertTrue(host.installedApks.isEmpty())
    }

    @Test fun cancelledInstallerDoesNotReopenUntilTappingInstallAgain() = runBlocking {
        val store = MemoryPendingStore()
        val host = FakeHost()
        val c = controller(host, store = store)
        c.checkAndDownload()
        val file = host.installedApks.single()
        c.onPause()
        c.onResume()
        assertEquals(listOf(file), host.installedApks)
        assertTrue(file.exists())
        assertEquals(true, store.loadVerified()?.opened)
        c.download()
        c.awaitState { it.phase == UpdatePhase.Available }
        assertEquals(listOf(file, file), host.installedApks)
        assertEquals(2, server.requestCount)
    }

    @Test fun checkingNewerReleaseDeletesSavedPackageAndDownloadsNewVersion() = runBlocking {
        val store = MemoryPendingStore()
        val host = FakeHost()
        val c = controller(host, store = store)
        c.checkAndDownload()
        val old = host.installedApks.single()
        val name = "clauderc-1.4.0.apk"
        server.enqueue(MockResponse.Builder().body(releaseJson("v1.4.0", assetsJson = apkAssetJson(name))).build())
        server.enqueue(MockResponse.Builder().body(String(apkBytes)).build())
        c.check()
        c.awaitState { it.phase == UpdatePhase.Available }
        assertFalse(old.parentFile!!.exists())
        assertNull(store.loadVerified())
        c.download()
        c.awaitState { it.phase == UpdatePhase.Available }
        assertEquals(name, host.installedApks.last().name)
        assertEquals(4, server.requestCount)
    }

    @Test fun checkingChangedDigestForSameVersionPreventsAutomaticInstallOfSavedApk() = runBlocking {
        val host = FakeHost()
        val c = controller(host, foreground = false)
        c.checkAndDownload()
        val old = updatesDir.walk().single { it.extension == "apk" }

        val sumsUrl = server.url("/releases/download/v1.3.7/SHA256SUMS")
        val assets = apkAssetJson(digest = null) + "," + """{"name":"SHA256SUMS","browser_download_url":"$sumsUrl"}"""
        server.enqueue(MockResponse.Builder().body(releaseJson(assetsJson = assets)).build())
        c.check()
        c.awaitState { it.phase == UpdatePhase.Available }
        assertEquals(3, server.requestCount)
        assertTrue(old.exists())

        val replacedApk = apkAssetJson(digest = "sha256:${"0".repeat(64)}")
        server.enqueue(MockResponse.Builder().body(releaseJson(assetsJson = replacedApk)).build())
        c.check()
        c.awaitState { it.phase == UpdatePhase.Available }
        assertFalse(old.exists())
        c.onResume()
        assertEquals(UpdatePhase.Available, c.state.value.phase)
        assertTrue(host.installedApks.isEmpty())
        assertEquals(4, server.requestCount)
    }

    @Test fun replacedSameVersionDownloadDiscardsVerifiedApkEvenWhenDigestComesFromChecksumList() = runBlocking {
        val replacement = "replacement APK for v1.3.7"
        val hash = MessageDigest.getInstance("SHA-256").digest(replacement.toByteArray()).joinToString("") { "%02x".format(it) }
        val sumsUrl = server.url("/releases/download/v1.3.7/SHA256SUMS")
        val sumsAsset = """{"name":"SHA256SUMS","browser_download_url":"$sumsUrl"}"""
        for (digest in listOf("sha256:$hash", null)) {
            val host = FakeHost()
            val c = controller(host)
            c.checkAndDownload()
            val old = host.installedApks.single()
            val requestCount = server.requestCount
            val assets = apkAssetJson(size = replacement.length, digest = digest) + "," + sumsAsset
            server.enqueue(MockResponse.Builder().body(releaseJson(assetsJson = assets)).build())
            if (digest == null) server.enqueue(MockResponse.Builder().body("$hash  ${old.name}\n").build())
            server.enqueue(MockResponse.Builder().body(replacement).build())

            c.check()
            c.awaitState { it.phase == UpdatePhase.Available }
            c.download()
            c.awaitState { !it.isBusy }

            assertFalse(old.exists())
            assertEquals(2, host.installedApks.size)
            assertEquals(replacement, host.installedApks.last().readText())
            assertEquals(requestCount + if (digest == null) 3 else 2, server.requestCount)
        }
    }

    @Test fun installedOrAlteredPackageIsRemovedAndMissingFileCanBeDownloadedAgain() = runBlocking {
        for (change in listOf("installed", "altered", "missing")) {
            val store = MemoryPendingStore()
            val host = FakeHost()
            val c = controller(host, store = store)
            c.checkAndDownload()
            val file = host.installedApks.single()
            when (change) {
                "installed" -> {
                    host.versionCode = 1030799L
                    c.onPause(); c.onResume()
                }
                "altered" -> {
                    file.writeText("altered")
                    server.enqueue(MockResponse.Builder().code(500).build())
                    c.download()
                    c.awaitState { it.phase == UpdatePhase.Interrupted }
                }
                "missing" -> {
                    assertTrue(file.delete())
                    server.enqueue(MockResponse.Builder().code(500).build())
                    c.download()
                    c.awaitState { it.phase == UpdatePhase.Interrupted }
                }
            }
            assertFalse(file.parentFile!!.exists())
            assertNull(store.loadVerified())
            assertEquals(listOf(file), host.installedApks)
        }
        assertEquals(8, server.requestCount)
    }

    @Test fun redownloadAfterRestartChecksReleaseAndWaitsForInstallPermission() = runBlocking {
        val store = MemoryPendingStore()
        controller(store = store, foreground = false).checkAndDownload()
        val corrupt = updatesDir.walk().single { it.extension == "apk" }
        corrupt.writeText("corrupt")
        repeat(2) { assertNotNull(server.takeRequest(5, TimeUnit.SECONDS)) }

        val host = FakeHost()
        val settingsOpened = CountDownLatch(1)
        val c = controller(object : UpdateHost by host {
            override fun openUnknownSourcesSettings() = host.openUnknownSourcesSettings().also { settingsOpened.countDown() }
        }, store = store, foreground = false)
        c.onResume()
        val failed = c.awaitState { it.banner != null }
        assertEquals(UpdateBannerAction.Redownload, failed.banner?.action)
        assertNull(failed.release)
        assertFalse(corrupt.exists())

        host.canInstall = false
        server.enqueue(MockResponse.Builder().body(releaseJson()).build())
        c.onBannerAction()
        assertTrue(settingsOpened.await(5, TimeUnit.SECONDS))
        assertEquals("/repos/ArcDent/clauderc-app/releases/latest", server.takeRequest(5, TimeUnit.SECONDS)?.target)
        assertEquals(3, server.requestCount)
        assertTrue(host.installedApks.isEmpty())

        server.enqueue(MockResponse.Builder().body(String(apkBytes)).build())
        c.onPause()
        host.canInstall = true
        c.onResume()
        c.awaitState { it.phase == UpdatePhase.Available && host.installedApks.isNotEmpty() }
        assertEquals("/releases/download/v1.3.7/clauderc-1.3.7.apk", server.takeRequest(5, TimeUnit.SECONDS)?.target)
        assertTrue(host.installedApks.single().readBytes().contentEquals(apkBytes))
    }

    @Test fun redownloadWithKnownReleaseChecksLatestBeforeRequestingApk() = runBlocking {
        val latestPath = "/repos/ArcDent/clauderc-app/releases/latest"
        val oldApk = apkAssetJson(digest = "sha256:${"0".repeat(64)}")
        val newApkPath = "/releases/download/v1.3.8/clauderc-1.3.8.apk"
        val newApk = apkAssetJson(name = "clauderc-1.3.8.apk", url = server.url(newApkPath).toString())
        for (fromBanner in listOf(true, false)) {
            val host = FakeHost()
            val c = controller(host)
            server.enqueue(MockResponse.Builder().body(releaseJson(assetsJson = oldApk)).build())
            server.enqueue(MockResponse.Builder().body(String(apkBytes)).build())
            c.check()
            c.awaitState { it.phase == UpdatePhase.Available }
            c.download()
            val failed = c.awaitState { it.phase == UpdatePhase.BadHash }
            assertEquals("1.3.7", failed.release?.version)
            repeat(2) { assertNotNull(server.takeRequest(5, TimeUnit.SECONDS)) }

            server.enqueue(MockResponse.Builder().body(releaseJson("v1.3.8", assetsJson = newApk)).build())
            server.enqueue(MockResponse.Builder().body(String(apkBytes)).build())
            if (fromBanner) c.onBannerAction() else c.download()
            assertEquals(latestPath, server.takeRequest(5, TimeUnit.SECONDS)?.target)
            assertEquals(newApkPath, server.takeRequest(5, TimeUnit.SECONDS)?.target)
            c.awaitState { it.phase == UpdatePhase.Available }
            assertEquals("clauderc-1.3.8.apk", host.installedApks.single().name)
        }
    }

    @Test fun failedRecheckAfterBadApkChecksAgainBeforeDownloading() = runBlocking {
        val latestPath = "/repos/ArcDent/clauderc-app/releases/latest"
        val apkPath = "/releases/download/v1.3.7/clauderc-1.3.7.apk"
        val badApk = apkAssetJson(digest = "sha256:${"0".repeat(64)}")
        val host = FakeHost()
        val c = controller(host)
        server.enqueue(MockResponse.Builder().body(releaseJson(assetsJson = badApk)).build())
        server.enqueue(MockResponse.Builder().body(String(apkBytes)).build())
        c.check()
        c.awaitState { it.phase == UpdatePhase.Available }
        c.download()
        c.awaitState { it.phase == UpdatePhase.BadHash }
        assertEquals(latestPath, server.takeRequest(5, TimeUnit.SECONDS)?.target)
        assertEquals(apkPath, server.takeRequest(5, TimeUnit.SECONDS)?.target)

        server.enqueue(MockResponse.Builder().code(502).build())
        c.onBannerAction()
        val failed = c.awaitState { it.phase == UpdatePhase.Available && it.banner != null }
        assertEquals("GitHub 暂时不可用", failed.banner?.message)
        assertEquals(latestPath, server.takeRequest(5, TimeUnit.SECONDS)?.target)
        assertEquals(3, server.requestCount)
        assertTrue(host.installedApks.isEmpty())

        server.enqueue(MockResponse.Builder().body(releaseJson()).build())
        server.enqueue(MockResponse.Builder().body(String(apkBytes)).build())
        c.dismissBanner()
        c.download()
        assertEquals(latestPath, server.takeRequest(5, TimeUnit.SECONDS)?.target)
        assertEquals(apkPath, server.takeRequest(5, TimeUnit.SECONDS)?.target)
        c.awaitState { it.phase == UpdatePhase.Available }
        assertTrue(host.installedApks.single().readBytes().contentEquals(apkBytes))

        c.download()
        c.awaitState { it.phase == UpdatePhase.Available && host.installedApks.size == 2 }
        assertEquals(5, server.requestCount)
    }

    @Test fun badSignatureAndInvalidPackageAlsoRecheckBeforeDownloading() = runBlocking {
        val latestPath = "/repos/ArcDent/clauderc-app/releases/latest"
        val apkPath = "/releases/download/v1.3.7/clauderc-1.3.7.apk"
        for ((result, phase, digest) in listOf(
            Triple(ApkVerifyResult.SignatureMismatch, UpdatePhase.BadSig, "sha256:$apkSha256"),
            Triple(ApkVerifyResult.InvalidPackage, UpdatePhase.BadHash, "sha256:$apkSha256"),
            Triple(ApkVerifyResult.Ok, UpdatePhase.BadHash, null),
        )) {
            val c = controller(verifier = { _, _ -> result })
            server.enqueue(MockResponse.Builder().body(releaseJson(assetsJson = apkAssetJson(digest = digest))).build())
            server.enqueue(MockResponse.Builder().body(String(apkBytes)).build())
            c.check()
            c.awaitState { it.phase == UpdatePhase.Available }
            c.download()
            c.awaitState { it.phase == phase }
            assertEquals(latestPath, server.takeRequest(5, TimeUnit.SECONDS)?.target)
            assertEquals(apkPath, server.takeRequest(5, TimeUnit.SECONDS)?.target)

            server.enqueue(MockResponse.Builder().code(502).build())
            c.check()
            c.awaitState { it.phase == UpdatePhase.Available && it.banner != null }
            assertEquals(latestPath, server.takeRequest(5, TimeUnit.SECONDS)?.target)

            server.enqueue(MockResponse.Builder().code(502).build())
            c.dismissBanner()
            c.download()
            assertEquals(latestPath, server.takeRequest(5, TimeUnit.SECONDS)?.target)
            val failed = c.awaitState { it.phase == UpdatePhase.Available && it.banner != null }
            assertEquals("GitHub 暂时不可用", failed.banner?.message)
        }
        assertEquals(12, server.requestCount)
    }

    @Test fun permissionAndVerifiedRecordsCanBeSavedAndClearedIndependently() {
        val store = PrefsPendingUpdateStore(ApplicationProvider.getApplicationContext<Context>())
        val permission = PendingUpdate(1030799L, 12L)
        val verified = VerifiedUpdate("1.3.7", 1030799L, "update.apk", apkSha256, 34L, opened = false)
        store.save(permission)
        store.saveVerified(verified)
        assertEquals(permission, store.load())
        store.save(null)
        assertEquals(verified, store.loadVerified())
        store.save(permission)
        store.saveVerified(null)
        assertEquals(permission, store.load())
        assertNull(store.loadVerified())
    }

    @Test fun pauseBeforeInstallerHandoffDefersItUntilNextResume() = runBlocking {
        val handoffs = Channel<Runnable>(1)
        val main = object : CoroutineDispatcher() {
            override fun dispatch(context: CoroutineContext, block: Runnable) { check(handoffs.trySend(block).isSuccess) }
        }
        val host = FakeHost()
        val c = controller(host, main = main)
        server.enqueue(MockResponse.Builder().body(releaseJson()).build())
        server.enqueue(MockResponse.Builder().body(String(apkBytes)).build())
        c.check(); c.awaitState { it.phase == UpdatePhase.Available }; c.download()
        val handoff = withTimeout(5_000) { handoffs.receive() }
        c.onPause()
        handoff.run()
        assertEquals(UpdatePhase.Available, c.state.value.phase)
        assertTrue(host.installedApks.isEmpty())
        c.onResume(); c.onResume()
        withTimeout(5_000) { handoffs.receive() }.run()
        c.awaitState { it.phase == UpdatePhase.Available }
        c.onResume()
        assertEquals(1, host.installedApks.size)
    }

    @Test fun externalActivityFailuresCopyOrRetryWithoutDownloadingAgain() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        updatesDir = File(context.filesDir, "updates/host-test")
        var canInstall = false
        var installerAttempts = 0
        val androidHost = AndroidUpdateHost(context) { intent ->
            when {
                intent.action == Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES -> throw SecurityException()
                intent.type == "application/vnd.android.package-archive" -> {
                    if (++installerAttempts <= 2) throw ActivityNotFoundException()
                }
                else -> throw ActivityNotFoundException()
            }
        }
        val host = object : UpdateHost by androidHost {
            override fun installedVersionCode() = 1L
            override fun canRequestPackageInstalls() = canInstall
        }
        val toasts = mutableListOf<String>()
        val store = MemoryPendingStore()
        val c = controller(host, toasts = toasts, store = store)
        server.enqueue(MockResponse.Builder().code(404).build())
        c.check(); c.awaitState { it.banner != null }; c.onBannerAction()
        val clip = context.getSystemService(ClipboardManager::class.java).primaryClip
        assertEquals(DEFAULT_RELEASES_PAGE, clip?.getItemAt(0)?.text?.toString())
        assertEquals("没有能打开网页的应用，发布页地址已复制", toasts.last())

        server.enqueue(MockResponse.Builder().body(releaseJson()).build())
        c.check(); c.awaitState { it.phase == UpdatePhase.Available }; c.download()
        assertEquals("打不开授权页，请到系统设置里允许 clauderc 安装应用", toasts.last())
        assertEquals(UpdatePhase.Available, c.state.value.phase)
        assertNull(store.load())

        canInstall = true
        c.onResume()
        server.enqueue(MockResponse.Builder().body(String(apkBytes)).build())
        c.download()
        val failed = c.awaitState { it.banner != null }
        assertEquals(UpdatePhase.Available, failed.phase)
        assertEquals(UpdateBanner("打不开安装界面", UpdateBannerAction.RetryInstall), failed.banner)
        assertTrue(updatesDir.walk().any { it.isFile && it.extension == "apk" })
        c.onBannerAction()
        c.awaitState { it.banner != null }
        c.dismissBanner()
        c.download()
        c.awaitState { it.phase == UpdatePhase.Available }
        assertEquals(3, installerAttempts)
        assertEquals(3, server.requestCount)
    }

    @Test fun finalHashIoFailureAndArchiveParserExceptionAllowRedownload() = runBlocking {
        val host = FakeHost()
        val attempts = AtomicInteger()
        val c = controller(host, verifier = { file, _ ->
            when (attempts.incrementAndGet()) {
                1 -> throw IllegalStateException("archive parser failed")
                2 -> check(file.delete())
            }
            ApkVerifyResult.Ok
        })
        repeat(3) {
            server.enqueue(MockResponse.Builder().body(releaseJson()).build())
            server.enqueue(MockResponse.Builder().body(String(apkBytes)).build())
        }
        c.check(); c.awaitState { it.phase == UpdatePhase.Available }; c.download()
        repeat(2) {
            val s = c.awaitState { it.phase == UpdatePhase.BadHash }
            assertEquals("安装包校验不过，已删除", s.banner?.message)
            assertEquals(UpdateBannerAction.Redownload, s.banner?.action)
            assertTrue(host.installedApks.isEmpty())
            c.onBannerAction()
        }
        c.awaitState { it.phase == UpdatePhase.Available }
        assertEquals(1, host.installedApks.size)
    }

    @Test fun cancellingAStalledDownloadLetsTheNextOneStartAtOnceAfterChecking() = runBlocking {
        server.enqueue(MockResponse.Builder().code(200).body(releaseJson()).build())
        server.enqueue(MockResponse.Builder().code(200).body("half").setHeader("Content-Length", apkBytes.size.toString()).onResponseBody(SocketEffect.Stall).build())
        server.enqueue(MockResponse.Builder().body(releaseJson()).build())
        server.enqueue(MockResponse.Builder().code(200).body(String(apkBytes)).build())
        val host = FakeHost()
        val c = controller(host = host)

        c.check()
        c.awaitState { it.phase == UpdatePhase.Available }
        c.download()
        server.takeRequest()
        server.takeRequest()
        val part = withTimeout(5_000) {
            var file = updatesDir.walk().firstOrNull { it.extension == "part" }
            while (file == null) { delay(10); file = updatesDir.walk().firstOrNull { it.extension == "part" } }
            file
        }
        c.cleanUpOnStart()
        assertTrue(part.exists())
        c.cancel()
        c.check()
        c.awaitState { it.phase == UpdatePhase.Available }
        c.download()
        c.awaitState { host.installedApks.isNotEmpty() && it.phase == UpdatePhase.Available }
        assertEquals(1, host.installedApks.size)
    }

    @Test fun repeatedCancellationKeepsSavedApkUntilReplacementIsVerified() = runBlocking {
        val stalled = List(2) { CountDownLatch(1) }
        val finish = CountDownLatch(1)
        val transfers = AtomicInteger()
        client = client.newBuilder().addInterceptor { chain ->
            val response = chain.proceed(chain.request())
            if (chain.request().url.encodedPath.endsWith(".apk")) {
                val attempt = transfers.incrementAndGet()
                if (attempt in 2..3) {
                    stalled[attempt - 2].countDown()
                    try { finish.await(10, TimeUnit.SECONDS) } finally { response.close() }
                    throw IOException("cancelled transfer finishing")
                }
            }
            response
        }.build()
        val host = FakeHost()
        val c = controller(host)
        server.enqueue(MockResponse.Builder().body(releaseJson()).build())
        server.enqueue(MockResponse.Builder().body(String(apkBytes)).build())
        c.check(); c.awaitState { it.phase == UpdatePhase.Available }; c.download()
        c.awaitState { it.phase == UpdatePhase.Available }
        val first = host.installedApks.single()
        server.enqueue(MockResponse.Builder().body(releaseJson("v1.3.6", assetsJson = apkAssetJson("clauderc-1.3.6.apk"))).build())
        c.check(); c.awaitState { it.phase == UpdatePhase.Available }
        try {
            for (started in stalled) {
                server.enqueue(MockResponse.Builder().body("not the installed file").build())
                c.download()
                assertTrue(started.await(5, TimeUnit.SECONDS))
                assertTrue(first.readBytes().contentEquals(apkBytes))
                c.cancel()
            }
            server.enqueue(MockResponse.Builder().body(String(apkBytes)).build())
            c.download()
            c.awaitState { it.phase == UpdatePhase.Available }
            assertEquals(2, host.installedApks.size)
            assertFalse(first.exists())
            assertTrue(first.parentFile != host.installedApks.last().parentFile)
        } finally {
            finish.countDown()
        }
    }

    @Test fun startupCleanupDeletesUntrackedApksRegardlessOfVersion() = runBlocking {
        fun stored(dir: String, name: String, text: String) = File(updatesDir, "$dir/$name").apply {
            parentFile?.mkdirs(); writeText(text)
        }
        val partial = stored("partial", "update.apk.part", "5")
        val unknown = stored("unknown", "update.apk", "broken")
        val older = stored("older", "update.apk", "2")
        val same = stored("same", "update.apk", "3")
        val newer = stored("newer", "update.apk", "4")
        val empty = File(updatesDir, "empty").apply { mkdirs() }
        controller(FakeHost(versionCode = 3)).cleanUpOnStart()
        assertTrue(listOf(partial, unknown, older, same, newer).all { !it.exists() && it.parentFile?.exists() == false })
        assertFalse(empty.exists())
    }

    @Test fun fallsBackToSha256SumsWhenAssetDigestMissing() = runBlocking {
        val sumsUrl = server.url("/releases/download/v1.3.7/SHA256SUMS").toString()
        val assets = apkAssetJson(digest = null) + "," +
            """{"name":"SHA256SUMS","size":128,"browser_download_url":"$sumsUrl"}"""
        server.enqueue(MockResponse.Builder().code(200).body(releaseJson(assetsJson = assets)).build())
        server.enqueue(MockResponse.Builder().code(200).body(String(apkBytes)).build())
        server.enqueue(MockResponse.Builder().code(200).body("$apkSha256  clauderc-1.3.7.apk\n").build())
        val host = FakeHost(versionCode = 1L)
        val c = controller(host = host)

        c.check()
        c.awaitState { it.phase == UpdatePhase.Available }
        c.download()
        c.awaitState { host.installedApks.isNotEmpty() && it.phase == UpdatePhase.Available }

        assertEquals(1, host.installedApks.size)
    }

    @Test fun unavailableChecksumListKeepsApkAndRetryOnlyFetchesList() = runBlocking {
        val sumsUrl = server.url("/releases/download/v1.3.7/SHA256SUMS")
        val assets = apkAssetJson(digest = null) + "," + """{"name":"SHA256SUMS","browser_download_url":"$sumsUrl"}"""
        val host = FakeHost()
        val c = controller(host)
        repeat(2) { attempt ->
            server.enqueue(MockResponse.Builder().body(releaseJson(assetsJson = assets)).build())
            server.enqueue(MockResponse.Builder().body(String(apkBytes)).build())
            server.enqueue(MockResponse.Builder().code(503).build())
            c.check(); c.awaitState { it.phase == UpdatePhase.Available }; c.download()
            val failed = c.awaitState { it.banner != null }
            assertEquals(UpdatePhase.Available, failed.phase)
            assertEquals(UpdateBanner("取不到校验清单", UpdateBannerAction.Retry), failed.banner)
            val file = updatesDir.walk().single { it.isFile && it.extension == "apk" && it !in host.installedApks }
            assertTrue(file.readBytes().contentEquals(apkBytes))
            assertTrue(host.installedApks.isEmpty())
            repeat(3) { assertNotNull(server.takeRequest(5, TimeUnit.SECONDS)) }
            val name = if (attempt == 0) "other.apk" else file.name
            if (attempt != 0) {
                c.dismissBanner()
                server.enqueue(MockResponse.Builder().body(releaseJson(assetsJson = assets)).build())
                c.check(); c.awaitState { it.phase == UpdatePhase.Available }
                assertEquals("/repos/ArcDent/clauderc-app/releases/latest", server.takeRequest(5, TimeUnit.SECONDS)?.target)
            }
            server.enqueue(MockResponse.Builder().body("$apkSha256  $name\n").build())
            if (attempt == 0) c.onBannerAction() else c.download()
            val s = c.awaitState { it.phase != UpdatePhase.Verifying }
            assertEquals(sumsUrl.encodedPath, server.takeRequest(5, TimeUnit.SECONDS)?.target)
            assertEquals(if (attempt == 0) 4 else 9, server.requestCount)
            if (attempt == 0) {
                assertEquals(UpdatePhase.BadHash, s.phase)
                assertFalse(file.exists())
            } else {
                assertEquals(UpdatePhase.Available, s.phase)
                assertEquals(listOf(file), host.installedApks)
            }
        }
    }

    @Test fun replacedSameVersionDownloadDiscardsApkWaitingForChecksumList() = runBlocking {
        val sumsUrl = server.url("/releases/download/v1.3.7/SHA256SUMS")
        val assets = apkAssetJson(digest = null) + "," + """{"name":"SHA256SUMS","browser_download_url":"$sumsUrl"}"""
        val host = FakeHost()
        val c = controller(host)
        server.enqueue(MockResponse.Builder().body(releaseJson(assetsJson = assets)).build())
        server.enqueue(MockResponse.Builder().body("old APK").build())
        server.enqueue(MockResponse.Builder().code(503).build())
        c.check()
        c.awaitState { it.phase == UpdatePhase.Available }
        c.download()
        assertEquals(UpdateBannerAction.Retry, c.awaitState { it.banner != null }.banner?.action)
        c.cleanUpOnStart()
        val old = updatesDir.walk().single { it.extension == "apk" }

        server.enqueue(MockResponse.Builder().body(releaseJson(assetsJson = assets)).build())
        server.enqueue(MockResponse.Builder().body("$apkSha256  ${old.name}\n").build())
        server.enqueue(MockResponse.Builder().body(String(apkBytes)).build())
        c.check()
        c.awaitState { it.phase == UpdatePhase.Available }
        c.download()
        c.awaitState { !it.isBusy }

        assertFalse(old.exists())
        assertTrue(host.installedApks.single().readBytes().contentEquals(apkBytes))
        assertEquals(6, server.requestCount)
    }

    @Test fun badHashMissingChecksumsBadPackageBadSignatureAndTamperDeleteFileAndBlockInstall() = runBlocking {
        // 1. SHA-256 mismatch
        server.enqueue(MockResponse.Builder().code(200).body(releaseJson(assetsJson = apkAssetJson(digest = "sha256:${"0".repeat(64)}"))).build())
        server.enqueue(MockResponse.Builder().code(200).body(String(apkBytes)).build())
        val h1 = FakeHost()
        val c1 = controller(host = h1)
        c1.check(); c1.awaitState { it.phase == UpdatePhase.Available }
        c1.download()
        val s1 = c1.awaitState { it.phase == UpdatePhase.BadHash }
        assertEquals("安装包校验不过，已删除", s1.banner?.message)
        assertEquals(UpdateBannerAction.Redownload, s1.banner?.action)
        assertTrue(h1.installedApks.isEmpty())
        assertTrue(updatesDir.listFiles().orEmpty().isEmpty())

        // 2. Neither digest nor SHA256SUMS
        server.enqueue(MockResponse.Builder().code(200).body(releaseJson(assetsJson = apkAssetJson(digest = null))).build())
        server.enqueue(MockResponse.Builder().code(200).body(String(apkBytes)).build())
        val h2 = FakeHost()
        val c2 = controller(host = h2)
        c2.check(); c2.awaitState { it.phase == UpdatePhase.Available }
        c2.download()
        assertEquals(UpdatePhase.BadHash, c2.awaitState { it.phase == UpdatePhase.BadHash }.phase)
        assertTrue(h2.installedApks.isEmpty())
        assertTrue(updatesDir.listFiles().orEmpty().isEmpty())

        // 3. Invalid package / versionCode mismatch
        server.enqueue(MockResponse.Builder().code(200).body(releaseJson()).build())
        server.enqueue(MockResponse.Builder().code(200).body(String(apkBytes)).build())
        val h3 = FakeHost()
        val c3 = controller(host = h3, verifier = { _, _ -> ApkVerifyResult.InvalidPackage })
        c3.check(); c3.awaitState { it.phase == UpdatePhase.Available }
        c3.download()
        val s3 = c3.awaitState { it.phase == UpdatePhase.BadHash }
        assertEquals("安装包校验不过，已删除", s3.banner?.message)
        assertTrue(h3.installedApks.isEmpty())
        assertTrue(updatesDir.listFiles().orEmpty().isEmpty())

        // 4. Signature mismatch
        server.enqueue(MockResponse.Builder().code(200).body(releaseJson()).build())
        server.enqueue(MockResponse.Builder().code(200).body(String(apkBytes)).build())
        val h4 = FakeHost()
        val c4 = controller(host = h4, verifier = { _, _ -> ApkVerifyResult.SignatureMismatch })
        c4.check(); c4.awaitState { it.phase == UpdatePhase.Available }
        c4.download()
        val s4 = c4.awaitState { it.phase == UpdatePhase.BadSig }
        assertEquals("安装包的签名不一致", s4.banner?.message)
        assertEquals(UpdateBannerAction.OpenReleases, s4.banner?.action)
        assertTrue(h4.installedApks.isEmpty())
        assertTrue(updatesDir.listFiles().orEmpty().isEmpty())

        // 5. File tampered between verifier and installer launch
        server.enqueue(MockResponse.Builder().code(200).body(releaseJson()).build())
        server.enqueue(MockResponse.Builder().code(200).body(String(apkBytes)).build())
        val h5 = FakeHost()
        val c5 = controller(host = h5, verifier = { f, _ -> f.writeText("tampered"); ApkVerifyResult.Ok })
        c5.check(); c5.awaitState { it.phase == UpdatePhase.Available }
        c5.download()
        assertEquals(UpdatePhase.BadHash, c5.awaitState { it.phase == UpdatePhase.BadHash }.phase)
        assertTrue(h5.installedApks.isEmpty())
        assertTrue(updatesDir.listFiles().orEmpty().isEmpty())
    }

    @Test fun unknownSourcesPermissionFlowResumesDownloadOnlyWhenGranted() = runBlocking {
        server.enqueue(MockResponse.Builder().code(200).body(releaseJson()).build())
        server.enqueue(MockResponse.Builder().code(200).body(String(apkBytes)).build())
        val host = FakeHost(versionCode = 1L, canInstall = false)
        val c = controller(host = host)

        c.check()
        c.awaitState { it.phase == UpdatePhase.Available }

        // First tap without permission -> opens settings, stays Available
        c.download()
        assertEquals(1, host.settingsOpened)
        assertEquals(UpdatePhase.Available, c.state.value.phase)

        // Resume while still ungranted -> stays Available, no download
        c.onPause()
        c.onResume()
        assertEquals(UpdatePhase.Available, c.state.value.phase)
        assertEquals(1, server.requestCount)

        // Second tap -> settings opened -> user grants -> onResume starts download and installs
        c.download()
        assertEquals(2, host.settingsOpened)
        c.onPause()
        host.canInstall = true
        c.onResume()
        c.awaitState { host.installedApks.isNotEmpty() && it.phase == UpdatePhase.Available }
        assertEquals(1, host.installedApks.size)
    }

    @Test fun splitScreenPermissionGrantStartsDownloadWhenWindowRegainsFocus() = runBlocking {
        val host = FakeHost(canInstall = false)
        val store = MemoryPendingStore()
        val c = controller(host, store = store)
        server.enqueue(MockResponse.Builder().body(releaseJson()).build())
        server.enqueue(MockResponse.Builder().body(String(apkBytes)).build())
        c.check(); c.awaitState { it.phase == UpdatePhase.Available }; c.download()
        c.onFocus()
        assertNotNull(store.load())
        assertEquals(1, server.requestCount)

        c.onBlur()
        host.canInstall = true
        c.onFocus()
        c.awaitState { it.phase == UpdatePhase.Available }
        assertNull(store.load())
        assertEquals(1, host.installedApks.size)
        assertEquals(2, server.requestCount)
    }

    @Test fun closingPermissionWindowInSplitScreenLetsInstallOpenItAgain() = runBlocking {
        val host = FakeHost(canInstall = false)
        val store = MemoryPendingStore()
        val c = controller(host, store = store)
        server.enqueue(MockResponse.Builder().body(releaseJson()).build())
        c.check(); c.awaitState { it.phase == UpdatePhase.Available }; c.download()
        c.onFocus()
        c.download()
        assertEquals(1, host.settingsOpened)
        c.onBlur(); c.onFocus()
        assertNull(store.load())
        c.download()
        assertEquals(2, host.settingsOpened)
        assertEquals(1, server.requestCount)
    }

    @Test fun savedPackageStillRequiresPermissionBeforeOpeningInstaller() = runBlocking {
        val host = FakeHost()
        val c = controller(host)
        c.checkAndDownload()
        host.canInstall = false
        c.download()
        assertEquals(1, host.settingsOpened)
        assertEquals(1, host.installedApks.size)
        c.onPause()
        host.canInstall = true
        c.onResume()
        c.awaitState { it.phase == UpdatePhase.Available }
        assertEquals(2, host.installedApks.size)
        assertEquals(2, server.requestCount)
    }

    @Test fun persistedPermissionRequestIsConsumedOnceAfterControllerRestart() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val now = 1_700_000_000_000L
        val cases = listOf(FakeHost(), FakeHost(canInstall = false), FakeHost(), FakeHost(versionCode = 1030799L))
        for ((i, host) in cases.withIndex()) {
            val requestsBefore = server.requestCount
            val store = PrefsPendingUpdateStore(context)
            val original = controller(FakeHost(canInstall = false), nowMillis = now, store = store)
            server.enqueue(MockResponse.Builder().body(releaseJson()).build())
            original.check(); original.awaitState { it.phase == UpdatePhase.Available }; original.download()
            assertEquals(PendingUpdate(1030799L, now), store.load())
            val restored = PrefsPendingUpdateStore(context)
            val c = controller(host, nowMillis = now + if (i == 2) 600_001 else 0, store = restored, foreground = false)
            if (i == 0) {
                server.enqueue(MockResponse.Builder().body(releaseJson(tag = "v1.3.8")).build())
                server.enqueue(MockResponse.Builder().body(String(apkBytes)).build())
            }
            c.onResume(); c.onResume()
            assertNull(restored.load())
            if (i == 0) {
                val s = c.awaitState { it.phase == UpdatePhase.Available }
                assertEquals("1.3.8", s.release?.version)
                assertEquals(1, host.installedApks.size)
            } else {
                assertEquals(UpdatePhase.Idle, c.state.value.phase)
                assertTrue(host.installedApks.isEmpty())
            }
            c.onResume()
            assertEquals(requestsBefore + if (i == 0) 3 else 1, server.requestCount)
        }
    }

    @Test fun clockRollbackDoesNotResumeDownloadAfterPermissionGrant() = runBlocking {
        val now = 1_700_000_000_000L
        val store = MemoryPendingStore().apply { save(PendingUpdate(1030799L, now)) }
        val host = FakeHost()
        val c = controller(host, store = store, nowMillis = now - 1L, foreground = false)

        c.onResume()
        assertEquals(UpdatePhase.Idle, c.state.value.phase)
        assertEquals(0, server.requestCount)
        assertTrue(host.installedApks.isEmpty())
    }

    @Test fun failedChecksKeepReleaseAndDownloadFailuresKeepRetryAction() = runBlocking {
        var diskError: IOException? = null
        client = client.newBuilder().addInterceptor { chain ->
            if (chain.request().url.encodedPath.endsWith(".apk")) diskError?.let { throw it }
            chain.proceed(chain.request())
        }.build()
        val host = FakeHost()
        val c = controller(host)
        server.enqueue(MockResponse.Builder().body(releaseJson()).build())
        c.check()
        val release = c.awaitState { it.phase == UpdatePhase.Available }.release
        for ((code, reason) in listOf(403 to "GitHub 拒绝了访问", 404 to "还没有正式版", 502 to "GitHub 暂时不可用")) {
            server.enqueue(MockResponse.Builder().code(code).addHeader("x-ratelimit-reset", "1700000060").build())
            c.check()
            val s = c.awaitState { it.phase == UpdatePhase.Available && it.banner != null }
            assertEquals(UpdatePhase.Available, s.phase)
            assertEquals(release, s.release)
            assertEquals(reason, s.banner?.message)
        }
        for (code in listOf(429, 403)) {
            server.enqueue(MockResponse.Builder().code(code).addHeader("retry-after", "60").build())
            c.download()
            val s = c.awaitState { it.phase == UpdatePhase.Interrupted }
            assertEquals(release, s.release)
            assertEquals("GitHub 暂时限流，约 1 分钟后再试", s.banner?.message)
            assertEquals(UpdateBannerAction.OpenReleases, s.banner?.action)
            val count = server.requestCount
            c.onBannerAction()
            assertEquals(release?.releasePageUrl, host.openedUrls.last())
            assertEquals(count, server.requestCount)
        }
        for (cause in listOf(ErrnoException("write", OsConstants.ENOSPC), IOException("No space left on device"))) {
            diskError = IOException("unable to write", cause)
            c.download()
            val s = c.awaitState { it.phase == UpdatePhase.Interrupted }
            assertEquals(release, s.release)
            assertEquals("手机空间不足", s.banner?.message)
            assertEquals(UpdateBannerAction.Retry, s.banner?.action)
        }
    }

    @Test fun outOfSpaceCreatingDownloadDirectoryIsReportedBeforeRequestingApk() = runBlocking {
        for (reason in listOf("ENOSPC", "No space left on device")) {
            val c = controller(createDirectories = { throw FileSystemException(it.path, null, reason) })
            server.enqueue(MockResponse.Builder().body(releaseJson()).build())
            c.check(); c.awaitState { it.phase == UpdatePhase.Available }; c.download()
            val failed = c.awaitState { it.phase == UpdatePhase.Interrupted }
            assertEquals(UpdateBanner("手机空间不足", UpdateBannerAction.Retry), failed.banner)
        }
        assertEquals(2, server.requestCount)
    }

    @Test fun checksumRateLimitKeepsDownloadedApkAndRetryOnlyFetchesChecksumList() = runBlocking {
        val sumsUrl = server.url("/releases/download/v1.3.7/SHA256SUMS")
        val assets = apkAssetJson(digest = null) + "," + """{"name":"SHA256SUMS","browser_download_url":"$sumsUrl"}"""
        for (code in listOf(429, 403)) {
            val host = FakeHost()
            val c = controller(host)
            server.enqueue(MockResponse.Builder().body(releaseJson(assetsJson = assets)).build())
            server.enqueue(MockResponse.Builder().body(String(apkBytes)).build())
            server.enqueue(MockResponse.Builder().code(code).addHeader("retry-after", "61").build())
            c.check(); c.awaitState { it.phase == UpdatePhase.Available }; c.download()
            val failed = c.awaitState { it.banner != null }
            assertEquals(UpdateBanner("GitHub 暂时限流，约 2 分钟后再试", UpdateBannerAction.Retry), failed.banner)
            val file = updatesDir.walk().single { it.extension == "apk" }
            assertTrue(file.readBytes().contentEquals(apkBytes))
            repeat(3) { assertNotNull(server.takeRequest(5, TimeUnit.SECONDS)) }
            server.enqueue(MockResponse.Builder().body("$apkSha256  ${file.name}\n").build())
            c.onBannerAction()
            c.awaitState { it.phase == UpdatePhase.Available }
            assertEquals(sumsUrl.encodedPath, server.takeRequest(5, TimeUnit.SECONDS)?.target)
            assertEquals(listOf(file), host.installedApks)
        }
        assertEquals(8, server.requestCount)
    }

    @Test fun secondaryRateLimitWithoutRetryTimeDoesNotUsePrimaryResetHeader() = runBlocking {
        server.enqueue(MockResponse.Builder().code(403)
            .addHeader("x-ratelimit-remaining", "12").addHeader("x-ratelimit-reset", "1700000300")
            .body("""{"message":"You have exceeded a secondary rate limit."}""").build())
        val c = controller()
        c.check()
        assertEquals("GitHub 暂时限流，稍后再试", c.awaitState { it.banner != null }.banner?.message)
    }

    @Test fun recheckingClearsPreviousBannerBeforeTheResponseArrives() = runBlocking {
        server.enqueue(MockResponse.Builder().code(404).build())
        val c = controller()
        c.check()
        c.awaitState { it.banner != null }
        server.enqueue(MockResponse.Builder().onResponseBody(SocketEffect.Stall).body(releaseJson()).build())
        c.check()
        assertEquals(UpdatePhase.Checking, c.state.value.phase)
        assertNull(c.state.value.banner)
    }

    @Test fun cancelAndInterruptRetryAndDuplicateClicks() = runBlocking {
        val checkStarted = CountDownLatch(1)
        val releaseCheck = CountDownLatch(1)
        val dlStarted = CountDownLatch(1)
        val releaseDl = CountDownLatch(1)
        var dlAttempt = 0

        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when (request.target) {
                "/repos/ArcDent/clauderc-app/releases/latest" -> {
                    checkStarted.countDown()
                    releaseCheck.await(5, TimeUnit.SECONDS)
                    MockResponse.Builder().code(200).body(releaseJson()).build()
                }
                else -> {
                    dlAttempt++
                    when (dlAttempt) {
                        1 -> {
                            dlStarted.countDown()
                            releaseDl.await(5, TimeUnit.SECONDS)
                            MockResponse.Builder().code(200).body(String(apkBytes)).build()
                        }
                        2 -> MockResponse.Builder().code(500).body("boom").build()
                        else -> MockResponse.Builder().code(200).body(String(apkBytes)).build()
                    }
                }
            }
        }

        val host = FakeHost(versionCode = 1L)
        val c = controller(host = host)

        // Rapid duplicate check() only fires one request
        c.check()
        assertTrue(checkStarted.await(5, TimeUnit.SECONDS))
        c.check()
        c.check()
        releaseCheck.countDown()
        c.awaitState { it.phase == UpdatePhase.Available }
        assertEquals(1, server.requestCount)

        // Duplicate download() during Downloading fires only once; cancel returns to Available
        c.download()
        assertTrue(dlStarted.await(5, TimeUnit.SECONDS))
        c.download()
        c.cancel()
        releaseDl.countDown()
        assertEquals(UpdatePhase.Available, c.state.value.phase)
        assertEquals(0f, c.state.value.progress)
        assertNull(c.state.value.banner)
        assertEquals(1, dlAttempt)

        // Interrupted download -> banner + retry succeeds
        c.download()
        val interrupted = c.awaitState { it.phase == UpdatePhase.Interrupted }
        assertEquals("下载中断", interrupted.banner?.message)
        assertEquals(UpdateBannerAction.Retry, interrupted.banner?.action)
        assertTrue(host.installedApks.isEmpty())

        c.retry()
        c.awaitState { host.installedApks.isNotEmpty() && it.phase == UpdatePhase.Available }
        assertEquals(1, host.installedApks.size)
    }

    @Test fun androidApkVerifierChecksPackageVersionCodeAndSignaturesAndHostBuildsIntents() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val apkFile = File(File(context.filesDir, "updates").apply { mkdirs() }, "clauderc-1.3.7.apk").apply { writeBytes(apkBytes) }

        val certGood = HeldCertificate.Builder().commonName("clauderc-good").build().certificate
        val certBad = HeldCertificate.Builder().commonName("clauderc-bad").build().certificate
        val sigGood = Signature(certGood.encoded)
        val sigBad = Signature(certBad.encoded)
        fun signingInfoOf(active: Array<Signature>, history: Array<Signature>? = null) = SigningInfo().apply {
            Shadows.shadowOf(this).setSignatures(active)
            if (history != null) Shadows.shadowOf(this).setPastSigningCertificates(history)
        }
        val installed = PackageInfo().apply {
            packageName = context.packageName
            signingInfo = signingInfoOf(arrayOf(sigGood))
        }
        fun archive(pkg: String, code: Long, info: SigningInfo): PackageInfo = PackageInfo().apply {
            packageName = pkg
            longVersionCode = code
            signingInfo = info
        }
        var currentArchive: PackageInfo? = null
        val verifier = AndroidApkVerifier(context, readArchive = { currentArchive }, readInstalled = { installed })

        currentArchive = archive("other.pkg", 1030799L, signingInfoOf(arrayOf(sigGood)))
        assertEquals(ApkVerifyResult.InvalidPackage, verifier.verify(apkFile, 1030799L))

        currentArchive = archive(context.packageName, 1030700L, signingInfoOf(arrayOf(sigGood)))
        assertEquals(ApkVerifyResult.InvalidPackage, verifier.verify(apkFile, 1030799L))

        currentArchive = archive(context.packageName, 1030799L, signingInfoOf(arrayOf(sigBad)))
        assertEquals(ApkVerifyResult.SignatureMismatch, verifier.verify(apkFile, 1030799L))

        // Key rotation history is not given special treatment; active signer sets must be equal.
        currentArchive = archive(context.packageName, 1030799L, signingInfoOf(arrayOf(sigBad), arrayOf(sigGood, sigBad)))
        assertEquals(ApkVerifyResult.SignatureMismatch, verifier.verify(apkFile, 1030799L))

        currentArchive = archive(context.packageName, 1030799L, signingInfoOf(arrayOf(sigGood)))
        assertEquals(ApkVerifyResult.Ok, verifier.verify(apkFile, 1030799L))

        // Verify AndroidUpdateHost builds exact system Intents
        val installIntent = AndroidUpdateHost.installApkIntent(context, apkFile)
        assertEquals(Intent.ACTION_VIEW, installIntent.action)
        assertEquals("application/vnd.android.package-archive", installIntent.type)
        assertNotNull(installIntent.data)
        assertEquals("content", installIntent.data?.scheme)
        assertTrue(installIntent.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
        assertTrue(installIntent.flags and Intent.FLAG_ACTIVITY_NEW_TASK != 0)

        val permIntent = AndroidUpdateHost.unknownSourcesIntent(context)
        assertEquals(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, permIntent.action)
        assertEquals("package:${context.packageName}", permIntent.data?.toString())
        assertTrue(permIntent.flags and Intent.FLAG_ACTIVITY_NEW_TASK != 0)
        for (e in listOf(ActivityNotFoundException(), SecurityException())) {
            val host = AndroidUpdateHost(context) { throw e }
            assertFalse(host.openUnknownSourcesSettings())
            assertFalse(host.openApkInstaller(apkFile))
            assertFalse(host.openBrowser(DEFAULT_RELEASES_PAGE))
        }
        assertFalse(AndroidUpdateHost(context) { error("Outside FileProvider") }.openApkInstaller(File(temp.root, "outside.apk")))
    }

    @Test fun allFourStylesRenderUpdateRowAndControls() {
        val sampleRelease = ReleaseInfo(
            tag = "v1.5.0",
            version = "1.5.0",
            versionCode = 1050099L,
            assetName = "clauderc-1.5.0.apk",
            downloadUrl = "https://github.com/ArcDent/clauderc-app/releases/download/v1.5.0/clauderc-1.5.0.apk",
            size = 1024L,
            sha256 = apkSha256,
            checksumsUrl = null,
            releasePageUrl = DEFAULT_RELEASES_PAGE,
        )
        var style by mutableStateOf(UiStyle.Tile)
        var state by mutableStateOf(UpdateState())
        var clicks = 0

        compose.setContent {
            ClaudercTheme(darkTheme = false, style = style) {
                SettingsScreen(
                    look = Appearance(style = style),
                    cardAccent = null,
                    wallpaperAvailable = false,
                    onStyle = { _, _ -> },
                    onMode = { _, _ -> },
                    onAccent = { _, _ -> },
                    updateState = state,
                    onCheckUpdate = { clicks++ },
                    onDownloadUpdate = { clicks += 10 },
                    onCancelUpdate = { clicks += 100 },
                    onRetryUpdate = { clicks += 1000 },
                )
            }
        }

        for (s in UiStyle.entries) {
            style = s
            compose.waitForIdle()
            compose.onNodeWithTag("settingsUpdateRow").performScrollTo().assertIsDisplayed()
            compose.onNodeWithText("检查更新").assertIsDisplayed()
        }

        compose.onNodeWithTag("settingsUpdateRow").performScrollTo().performClick()
        assertEquals(1, clicks)

        state = UpdateState(phase = UpdatePhase.Available, release = sampleRelease)
        compose.waitForIdle()
        compose.onNodeWithText("1.5.0").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("updateDownload").performScrollTo().performClick()
        assertEquals(11, clicks)

        state = UpdateState(phase = UpdatePhase.Downloading, release = sampleRelease, progress = 0.42f)
        compose.waitForIdle()
        compose.onNodeWithText("42%").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("updateCancel").performScrollTo().performClick()
        assertEquals(111, clicks)

        state = UpdateState(
            phase = UpdatePhase.Interrupted,
            release = sampleRelease,
            progress = 0.54f,
            banner = UpdateBanner("下载中断", UpdateBannerAction.Retry),
        )
        compose.waitForIdle()
        compose.onNodeWithTag("updateBanner").assertIsDisplayed()
        compose.onNodeWithTag("updateRetry").performScrollTo().performClick()
        assertEquals(1111, clicks)
        compose.onNodeWithContentDescription("关闭").assertIsDisplayed()

        state = UpdateState(phase = UpdatePhase.Verifying, release = sampleRelease, progress = 1f)
        compose.waitForIdle()
        compose.onNodeWithText("正在校验").performScrollTo().assertIsDisplayed()
    }

    @Test fun screenReaderGetsOneProgressValueAndOnlyTheVerifyingLabel() {
        val release = ReleaseInfo("v1.3.7", "1.3.7", 1030799L, "clauderc-1.3.7.apk", "", 0, null, null, DEFAULT_RELEASES_PAGE)
        var state by mutableStateOf(UpdateState(UpdatePhase.Downloading, release, progress = 0.4f))
        compose.setContent {
            ClaudercTheme(darkTheme = false, style = UiStyle.Plate) {
                UpdateRow(state, {}, {}, {}, {})
            }
        }
        val hidden = SemanticsMatcher.keyIsDefined(SemanticsProperties.HideFromAccessibility)
        val progress = SemanticsMatcher.keyIsDefined(SemanticsProperties.ProgressBarRangeInfo)
        val percentDescription = SemanticsMatcher("announces 40% in the row state") {
            it.config.getOrElse(SemanticsProperties.StateDescription) { "" }.contains("40%")
        }
        compose.onAllNodes(progress and !hidden, useUnmergedTree = true).assertCountEquals(1)
        compose.onNode(progress and !hidden, useUnmergedTree = true)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.ProgressBarRangeInfo, ProgressBarRangeInfo(0.4f, 0f..1f)))
        compose.onAllNodes((hasText("40%") or percentDescription) and !hidden, useUnmergedTree = true).assertCountEquals(0)

        state = state.copy(phase = UpdatePhase.Verifying, progress = 1f)
        val verifyingDescription = SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "正在校验")
        compose.onAllNodes((hasText("正在校验") or verifyingDescription) and !hidden, useUnmergedTree = true).assertCountEquals(1)
        compose.onAllNodes(SemanticsMatcher("announces the spinner") {
            "加载中" in it.config.getOrElse(SemanticsProperties.ContentDescription) { emptyList() }
        } and !hidden, useUnmergedTree = true).assertCountEquals(0)
    }

    @Test fun changedErrorTextIsAnnouncedByTheLiveRegion() {
        var banner by mutableStateOf(UpdateBanner("下载中断", UpdateBannerAction.Retry))
        compose.setContent {
            ClaudercTheme(darkTheme = false, style = UiStyle.Tile) {
                UpdateBannerOverlay(banner, {}, {}, 0.dp, 0.dp)
            }
        }
        val live = SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Assertive)
        val text = compose.onNode(live, useUnmergedTree = true)
        text.assert(hasText("下载中断"))
        banner = banner.copy(message = "手机空间不足")
        text.assert(hasText("手机空间不足"))
    }

    @Test fun clicksOnTheErrorCardStayOnTheCard() {
        var style by mutableStateOf(UiStyle.Tile)
        var behind = 0
        var actions = 0
        compose.setContent {
            ClaudercTheme(darkTheme = false, style = style) {
                Box(Modifier.fillMaxSize()) {
                    Box(Modifier.fillMaxSize().clickable { behind++ })
                    UpdateBannerOverlay(UpdateBanner("安装包的签名不一致", UpdateBannerAction.OpenReleases), { actions++ }, {}, 52.dp, 92.dp)
                }
            }
        }
        for ((i, s) in UiStyle.entries.withIndex()) {
            style = s
            compose.onNodeWithText("安装包的签名不一致").performClick()
            compose.onNodeWithTag("updateBanner").performTouchInput { click(Offset(2f, centerY)) }
            compose.onNodeWithTag("updateBannerAction").performClick()
            assertEquals("$s", 0, behind)
            assertEquals("$s", i + 1, actions)
        }
    }

    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Config(qualifiers = "w360dp-h800dp-xhdpi")
    @Test fun twiceTheFontSizeLeavesNothingCutOffInTheUpdateRow() {
        val release = ReleaseInfo("v1.3.10-beta.1", "1.3.10-beta.1", 1031001L, "clauderc.apk", "", 0, null, null, DEFAULT_RELEASES_PAGE)
        var style by mutableStateOf(UiStyle.Tile)
        var state by mutableStateOf(UpdateState())
        compose.setContent {
            BigFont {
                ClaudercTheme(darkTheme = false, style = style) {
                    Box(Modifier.padding(horizontal = 16.dp)) { UpdateRow(state, {}, {}, {}, {}) }
                }
            }
        }
        for (s in UiStyle.entries) {
            style = s
            state = UpdateState(UpdatePhase.Available, release)
            assertShownWhole("1.3.10-beta.1")
            assertShownWhole("下载安装")
            assertTappable(compose.onNodeWithTag("updateDownload"))
            state = UpdateState(UpdatePhase.Downloading, release, progress = 1f)
            assertShownWhole("100%")
            assertTappable(compose.onNodeWithTag("updateCancel"))
            compose.onNodeWithTag("updateProgress").assertIsDisplayed().assertWidthIsAtLeast(200.dp)
            state = UpdateState(UpdatePhase.Interrupted, release, progress = 0.54f)
            assertShownWhole("54%")
            assertShownWhole("重试")
            assertTappable(compose.onNodeWithTag("updateRetry"))
            compose.onNodeWithTag("updateProgress").assertIsDisplayed().assertWidthIsAtLeast(200.dp)
            state = UpdateState(UpdatePhase.Verifying, release, progress = 1f)
            assertShownWhole("正在校验")
        }
    }

    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Config(qualifiers = "w720dp-h360dp-land-xhdpi")
    @Test fun theErrorCardKeepsItsButtonsOnALandscapeScreen() {
        var style by mutableStateOf(UiStyle.Tile)
        var banner by mutableStateOf(UpdateBanner("下载中断", UpdateBannerAction.Retry))
        compose.setContent {
            BigFont {
                ClaudercTheme(darkTheme = false, style = style) {
                    SettingsScreen(
                        look = Appearance(style = style), cardAccent = null, wallpaperAvailable = false,
                        onStyle = { _, _ -> }, onMode = { _, _ -> }, onAccent = { _, _ -> },
                        updateState = UpdateState(banner = banner),
                    )
                }
            }
        }
        for (s in UiStyle.entries) {
            style = s
            for (message in listOf("下载中断", "安装包的签名不一致", "打不开安装界面，请稍后重试。".repeat(12))) {
                banner = UpdateBanner(message, UpdateBannerAction.OpenReleases)
                val card = compose.onNodeWithTag("updateBanner").assertIsDisplayed().getBoundsInRoot()
                assertTrue("$s $card", card.bottom <= 360.dp - 64.dp && card.left >= 0.dp && card.right <= 720.dp)
                for (button in listOf(compose.onNodeWithTag("updateBannerAction"), compose.onNodeWithContentDescription("关闭"))) {
                    assertTappable(button)
                    val b = button.getBoundsInRoot()
                    assertTrue("$s $b in $card", b.top >= card.top && b.bottom <= card.bottom && b.right <= card.right)
                }
            }
        }
    }

    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Test fun aShortErrorCardIsOnlyAsWideAsItsText() {
        compose.setContent {
            ClaudercTheme(darkTheme = false, style = UiStyle.Ink) {
                UpdateBannerOverlay(UpdateBanner("下载中断", UpdateBannerAction.Retry), {}, {}, 66.dp, 92.dp)
            }
        }
        val card = compose.onNodeWithTag("updateBanner").getBoundsInRoot()
        assertTrue("$card", card.right - card.left < 260.dp)
        assertEquals(195f, (card.left + card.right).value / 2, 1f)
    }

    @Composable
    private fun BigFont(content: @Composable () -> Unit) {
        val density = LocalDensity.current
        CompositionLocalProvider(LocalDensity provides Density(density.density, 2f), content = content)
    }

    private fun assertShownWhole(text: String) {
        val node = compose.onNodeWithText(text, useUnmergedTree = true).assertIsDisplayed()
        val layouts = mutableListOf<TextLayoutResult>()
        node.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
        val layout = layouts.single()
        assertFalse("$text is too tall", layout.didOverflowHeight)
        assertTrue("$text is cut off", (0 until layout.lineCount).all { layout.getLineRight(it) - layout.getLineLeft(it) <= layout.size.width + 1f && !layout.isLineEllipsized(it) })
    }

    private fun assertTappable(node: SemanticsNodeInteraction) {
        node.assertIsDisplayed().assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp)
    }
}
