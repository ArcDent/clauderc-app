package clauderc.app.settings

import android.system.ErrnoException
import android.system.OsConstants
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.security.MessageDigest
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response

internal const val DEFAULT_API_BASE = "https://api.github.com"
internal const val DEFAULT_RELEASES_PAGE = "https://github.com/ArcDent/clauderc-app/releases"
internal const val DEFAULT_RELEASE_PAGE_PREFIX = "https://github.com/ArcDent/clauderc-app/"
internal const val DEFAULT_DOWNLOAD_PREFIX = "https://github.com/ArcDent/clauderc-app/releases/download/"
private const val LATEST_RELEASE_PATH = "/repos/ArcDent/clauderc-app/releases/latest"
private const val ACCEPT_GITHUB_JSON = "application/vnd.github+json"
private const val USER_AGENT = "clauderc-android"
private const val PENDING_MAX_AGE_MILLIS = 10 * 60 * 1000L
private const val VERIFIED_MAX_AGE_MILLIS = 10 * 60 * 1000L

private val UpdateJson = Json { ignoreUnknownKeys = true }
private val TagRegex = Regex("""^v([0-9]+)\.([0-9]{1,2})\.([0-9]{1,2})(?:-([0-9A-Za-z.-]+))?$""")
private val TrailingDigits = Regex("""[0-9]+$""")

enum class UpdatePhase { Idle, Checking, Available, Downloading, Verifying, Interrupted, BadHash, BadSig }

data class ReleaseInfo(
    val tag: String,
    val version: String,
    val versionCode: Long,
    val assetName: String,
    val downloadUrl: String,
    val size: Long,
    val sha256: String?,
    val checksumsUrl: String?,
    val releasePageUrl: String,
)

enum class UpdateBannerAction(val label: String) {
    OpenReleases("打开发布页"), Retry("重试"), Redownload("重新下载"),
    RetryInstall("重试"), RetryVerify("重试"),
}

data class UpdateBanner(
    val message: String,
    val action: UpdateBannerAction,
    val actionUrl: String? = null,
    val serial: Int = 1,
)

data class UpdateState(
    val phase: UpdatePhase = UpdatePhase.Idle,
    val release: ReleaseInfo? = null,
    val progress: Float = 0f,
    val banner: UpdateBanner? = null,
) {
    val isBusy: Boolean get() = phase == UpdatePhase.Checking || phase == UpdatePhase.Downloading || phase == UpdatePhase.Verifying
    val isExpanded: Boolean get() = release != null && phase != UpdatePhase.Idle && phase != UpdatePhase.Checking
}

enum class ApkVerifyResult { Ok, InvalidPackage, SignatureMismatch }

fun interface ApkVerifier {
    fun verify(apkFile: File, expectedVersionCode: Long): ApkVerifyResult
}

interface UpdateHost {
    fun installedVersionCode(): Long
    fun canRequestPackageInstalls(): Boolean
    fun archiveVersionCode(file: File): Long?
    fun openUnknownSourcesSettings(): Boolean
    fun openApkInstaller(apkFile: File): Boolean
    fun openBrowser(url: String): Boolean
    fun copyText(text: String)
}

@Serializable
private data class GitHubRelease(
    @SerialName("tag_name") val tagName: String,
    @SerialName("html_url") val htmlUrl: String? = null,
    val assets: List<GitHubAsset> = emptyList(),
)

@Serializable
private data class GitHubAsset(
    val name: String,
    val size: Long = 0L,
    @SerialName("browser_download_url") val browserDownloadUrl: String = "",
    val digest: String? = null,
)

/** Matches `.github/workflows/release.yml`: MMmmpp + 99 for releases, or trailing prerelease number capped at 98. */
internal fun parseTagVersionCode(tag: String): Long? {
    val m = TagRegex.matchEntire(tag) ?: return null
    val major = m.groupValues[1].toLongOrNull()?.takeIf { it <= 99_999_999L } ?: return null
    val minor = m.groupValues[2].toLong()
    val patch = m.groupValues[3].toLong()
    val pre = m.groupValues[4]
    val suffix = if (pre.isEmpty()) 99L else TrailingDigits.find(pre)?.value?.let { it.toLongOrNull()?.coerceAtMost(98L) ?: 98L } ?: 0L
    return ((major * 100L + minor) * 100L + patch) * 100L + suffix
}

internal fun parseSha256Sums(text: String, fileName: String): String? {
    for (raw in text.lineSequence()) {
        val line = raw.trim()
        val sep = line.indexOfFirst { it == ' ' || it == '\t' }
        if (sep != 64) continue
        val hash = line.substring(0, 64)
        if (!hash.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }) continue
        val name = line.substring(sep).trimStart(' ', '\t').removePrefix("*").removePrefix("./")
        if (name == fileName) return hash.lowercase()
    }
    return null
}

internal fun sha256Hex(file: File): String {
    val digest = MessageDigest.getInstance("SHA-256")
    val buf = ByteArray(16 * 1024)
    file.inputStream().use { input ->
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            digest.update(buf, 0, n)
        }
    }
    return digest.digest().joinToString("") { "%02x".format(it) }
}

internal fun rateLimitMessage(retryAfter: String?, rateLimitReset: String?, nowMillis: Long): String {
    retryAfter?.trim()?.toLongOrNull()?.let { sec ->
        val mins = if (sec <= 0L) 1L else (sec + 59L) / 60L
        return "GitHub 暂时限流，约 $mins 分钟后再试"
    }
    rateLimitReset?.trim()?.toLongOrNull()?.let { resetSec ->
        val waitMs = resetSec * 1000L - nowMillis
        val mins = if (waitMs <= 0L) 1L else (waitMs + 59_999L) / 60_000L
        return "GitHub 暂时限流，约 $mins 分钟后再试"
    }
    return "GitHub 暂时限流，稍后再试"
}

/**
 * Checks GitHub Releases, downloads and verifies the release APK, and hands it off to Android's
 * package installer. Runs on the app-wide [scope] so downloads survive leaving Settings.
 */
class UpdateController(
    private val http: OkHttpClient,
    private val scope: CoroutineScope,
    private val updatesDir: File,
    private val verifier: ApkVerifier,
    private val host: UpdateHost,
    private val pendingUpdateStore: PendingUpdateStore,
    private val onToast: (String) -> Unit = {},
    private val apiBaseUrl: String = DEFAULT_API_BASE,
    private val allowedDownloadPrefix: String = DEFAULT_DOWNLOAD_PREFIX,
    private val allowedReleasePagePrefix: String = DEFAULT_RELEASE_PAGE_PREFIX,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val mainDispatcher: CoroutineDispatcher = Dispatchers.Main,
    private val clockMillis: () -> Long = System::currentTimeMillis,
    private val createDirectories: (File) -> Unit = { Files.createDirectories(it.toPath()) },
) {
    private val _state = MutableStateFlow(UpdateState())
    val state: StateFlow<UpdateState> = _state.asStateFlow()

    private val lock = Any()
    private var generation = 0
    private var activeJob: Job? = null
    private var resumed = false
    private var awaitingPermissionDeparture = false
    private var staleRelease = false
    private var pendingApk: PendingApk? = null
    private var verifiedUpdate = pendingUpdateStore.loadVerified()
    private val activeDownloads = mutableSetOf<File>()

    fun check(): Unit = synchronized(lock) {
        if (_state.value.isBusy) return
        startCheck()
    }

    private fun startCheck(downloadMinVersion: Long? = null) {
        val token = ++generation
        _state.update { it.copy(phase = UpdatePhase.Checking, progress = 0f, banner = null) }
        activeJob = scope.launch(start = CoroutineStart.LAZY) {
            if (downloadMinVersion == null) withContext(ioDispatcher) { pendingUpdateStore.save(null) }
            runCheck(token, downloadMinVersion)
        }
        activeJob?.start()
    }

    fun download() {
        if (state.value.phase == UpdatePhase.BadHash) redownload()
        else startDownloadOrRequestPermission()
    }

    fun retry() = startDownloadOrRequestPermission()

    fun cancel() {
        synchronized(lock) {
            if (_state.value.phase != UpdatePhase.Downloading) return
            generation++
            activeJob?.cancel()
            _state.update { it.copy(phase = UpdatePhase.Available, progress = 0f, banner = null) }
        }
    }

    fun onPause() = synchronized(lock) {
        resumed = false
        awaitingPermissionDeparture = false
    }

    fun onBlur() = synchronized(lock) { awaitingPermissionDeparture = false }

    fun onFocus() = resumePendingUpdate()

    fun onResume() {
        synchronized(lock) { resumed = true }
        resumePendingUpdate()
        resumeVerifiedUpdate()
    }

    private fun resumePendingUpdate() {
        synchronized(lock) { if (!resumed || awaitingPermissionDeparture) return }
        val pending = pendingUpdateStore.load() ?: return
        pendingUpdateStore.save(null)
        if (clockMillis() - pending.savedAtMillis !in 0L..PENDING_MAX_AGE_MILLIS ||
            !host.canRequestPackageInstalls() || host.installedVersionCode() >= pending.versionCode
        ) return
        synchronized(lock) {
            if (_state.value.isBusy) return
            val release = _state.value.release
            when {
                release == null -> startCheck(pending.versionCode)
                release.versionCode == pending.versionCode -> startDownload(release)
            }
        }
    }

    private fun resumeVerifiedUpdate() {
        val saved = synchronized(lock) {
            if (_state.value.isBusy) return
            verifiedUpdate ?: return
        }
        if (host.installedVersionCode() >= saved.versionCode) {
            discardVerified(saved)
        } else if (!saved.opened && clockMillis() - saved.verifiedAtMillis in 0L until VERIFIED_MAX_AGE_MILLIS &&
            host.canRequestPackageInstalls()
        ) {
            synchronized(lock) {
                if (!_state.value.isBusy && verifiedUpdate == saved) startSavedInstall(saved)
            }
        }
    }

    private fun startSavedInstall(saved: VerifiedUpdate) {
        val token = ++generation
        _state.update { it.copy(phase = UpdatePhase.Verifying, progress = 1f, banner = null) }
        activeJob = scope.launch { if (!installVerified(token, saved)) finishVerification(token) }
    }

    fun dismissBanner() = synchronized(lock) { _state.update { it.copy(banner = null) } }

    fun onBannerAction() {
        val banner = synchronized(lock) {
            val current = _state.value.banner ?: return
            dismissBanner()
            current
        }
        when (banner.action) {
            UpdateBannerAction.OpenReleases -> openReleasePage(banner.actionUrl ?: DEFAULT_RELEASES_PAGE)
            UpdateBannerAction.RetryInstall -> {
                if (state.value.release != null) download()
                else if (host.canRequestPackageInstalls()) synchronized(lock) {
                    val saved = verifiedUpdate ?: return
                    if (!_state.value.isBusy) startSavedInstall(saved)
                }
            }
            UpdateBannerAction.Redownload -> redownload()
            UpdateBannerAction.Retry, UpdateBannerAction.RetryVerify -> retry()
        }
    }

    private fun redownload() = synchronized(lock) {
        if (!_state.value.isBusy) startCheck(host.installedVersionCode() + 1L)
    }

    private fun openReleasePage(url: String) {
        if (!host.openBrowser(url)) {
            host.copyText(url)
            onToast("没有能打开网页的应用，发布页地址已复制")
        }
    }

    private fun startDownloadOrRequestPermission() {
        val release = synchronized(lock) {
            if (_state.value.isBusy) return
            val current = _state.value.release ?: return
            if (staleRelease) {
                startCheck(host.installedVersionCode() + 1L)
                return
            }
            current
        }
        if (!host.canRequestPackageInstalls()) {
            requestInstallPermission(release)
            return
        }
        pendingUpdateStore.save(null)
        synchronized(lock) {
            if (!_state.value.isBusy && _state.value.release == release) startDownload(release)
        }
    }

    private fun requestInstallPermission(release: ReleaseInfo) {
        if (pendingUpdateStore.load() != null) return
        synchronized(lock) {
            awaitingPermissionDeparture = true
            _state.update { it.copy(phase = UpdatePhase.Available, release = release, progress = 0f, banner = null) }
        }
        pendingUpdateStore.save(PendingUpdate(release.versionCode, clockMillis()))
        if (!host.openUnknownSourcesSettings()) {
            pendingUpdateStore.save(null)
            synchronized(lock) { awaitingPermissionDeparture = false }
            onToast("打不开授权页，请到系统设置里允许 clauderc 安装应用")
        }
    }

    private fun startDownload(release: ReleaseInfo) {
        val token = ++generation
        val saved = verifiedUpdate?.takeIf { it.versionCode == release.versionCode }
        val downloaded = pendingApk?.takeIf { it.versionCode == release.versionCode }
        val reuse = saved != null || downloaded != null
        _state.update {
            it.copy(
                phase = if (reuse) UpdatePhase.Verifying else UpdatePhase.Downloading,
                release = release, progress = if (reuse) 1f else 0f, banner = null,
            )
        }
        activeJob = scope.launch(start = CoroutineStart.LAZY) {
            if (!reuse) {
                runDownloadAndVerify(token, release)
                return@launch
            }
            val expected = try {
                resolveExpectedSha256(release)
            } catch (e: IOException) {
                showChecksumFailure(token, e)
                return@launch
            }
            if (downloaded != null) {
                if (verifyDownload(token, release, downloaded.file, expected, fromCache = true)) return@launch
            } else if (saved != null) {
                if (!saved.sha256.equals(expected, ignoreCase = true)) {
                    withContext(ioDispatcher) { discardVerified(saved) }
                    if (expected == null) {
                        showBadHash(token)
                        return@launch
                    }
                } else if (installVerified(token, saved, redownloadIfInvalid = true)) return@launch
            }
            updateIfCurrent(token) { it.copy(phase = UpdatePhase.Downloading, progress = 0f) }
            runDownloadAndVerify(token, release.copy(sha256 = expected))
        }
        activeJob?.start()
    }

    private suspend fun runCheck(token: Int, downloadMinVersion: Long?) {
        val req = Request.Builder()
            .url(apiBaseUrl.trimEnd('/') + LATEST_RELEASE_PATH)
            .header("Accept", ACCEPT_GITHUB_JSON)
            .header("User-Agent", USER_AGENT)
            .build()
        try {
            executeCancellable(req) { res ->
                if (res.code == 200) handleReleaseJson(token, res.body.string(), downloadMinVersion)
                else checkFailed(token, res.rateLimitReason() ?: when (res.code) {
                    403 -> "GitHub 拒绝了访问"
                    404 -> "还没有正式版"
                    in 500..599 -> "GitHub 暂时不可用"
                    else -> "GitHub 返回了看不懂的内容"
                })
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: IOException) {
            checkFailed(token, "连不上 GitHub")
        }
    }

    private fun checkFailed(token: Int, message: String, url: String = DEFAULT_RELEASES_PAGE) =
        showBanner(token, null, message, UpdateBannerAction.OpenReleases, url, keepRelease = true)

    private fun Response.rateLimitReason(): String? {
        if (code != 429 && code != 403) return null
        val retryAfter = header("retry-after")
        val exhausted = header("x-ratelimit-remaining")?.trim() == "0"
        if (code == 403 && retryAfter == null && !exhausted &&
            !body.string().contains("secondary rate limit", ignoreCase = true)
        ) return null
        val reset = if (exhausted || code == 429) header("x-ratelimit-reset") else null
        return rateLimitMessage(retryAfter, reset, clockMillis())
    }

    private suspend fun handleReleaseJson(token: Int, body: String, downloadMinVersion: Long?) {
        val gh = try {
            UpdateJson.decodeFromString(GitHubRelease.serializer(), body)
        } catch (_: SerializationException) {
            checkFailed(token, "GitHub 返回了看不懂的内容")
            return
        }
        val pageUrl = gh.htmlUrl?.takeIf { it.startsWith(allowedReleasePagePrefix) } ?: DEFAULT_RELEASES_PAGE
        val remoteCode = parseTagVersionCode(gh.tagName)
        if (remoteCode == null) {
            checkFailed(token, "这个版本没有可安装的正式包", pageUrl)
            return
        }
        val installedCode = host.installedVersionCode()
        val obsolete = synchronized(lock) {
            verifiedUpdate?.takeIf { it.versionCode <= installedCode || it.versionCode < remoteCode }
        }
        if (obsolete != null) discardVerified(obsolete)
        val obsoleteDownload = synchronized(lock) {
            pendingApk?.takeIf { it.versionCode < remoteCode }?.also { pendingApk = null }
        }
        obsoleteDownload?.file?.parentFile?.deleteRecursively()
        if (remoteCode <= installedCode) {
            if (updateIfCurrent(token) { it.copy(phase = UpdatePhase.Idle, release = null, progress = 0f, banner = null) }) {
                onToast(if (remoteCode == installedCode) "已是最新版本" else "已装的版本比最新正式版还新")
            }
            return
        }
        val apk = gh.assets.firstOrNull { a ->
            a.name.startsWith("clauderc-") && a.name.endsWith(".apk") && !a.name.endsWith("-debug.apk") &&
                '/' !in a.name && '\\' !in a.name && ".." !in a.name && a.browserDownloadUrl.startsWith(allowedDownloadPrefix)
        }
        if (apk == null) {
            showBanner(token, UpdatePhase.Idle, "这个版本没有可安装的正式包", UpdateBannerAction.OpenReleases, pageUrl)
            return
        }
        val info = ReleaseInfo(
            tag = gh.tagName,
            version = gh.tagName.removePrefix("v"),
            versionCode = remoteCode,
            assetName = apk.name,
            downloadUrl = apk.browserDownloadUrl,
            size = apk.size,
            sha256 = apk.digest?.takeIf { it.startsWith("sha256:") }?.removePrefix("sha256:")?.lowercase(),
            checksumsUrl = gh.assets.firstOrNull { it.name == "SHA256SUMS" && it.browserDownloadUrl.startsWith(allowedDownloadPrefix) }?.browserDownloadUrl,
            releasePageUrl = pageUrl,
        )
        val replaced = synchronized(lock) {
            verifiedUpdate?.takeIf {
                it.versionCode == info.versionCode && !info.sha256.isNullOrEmpty() && !it.sha256.equals(info.sha256, ignoreCase = true)
            }
        }
        if (replaced != null) discardVerified(replaced)
        synchronized(lock) {
            if (generation != token) return
            staleRelease = false
            if (downloadMinVersion == null || info.versionCode < downloadMinVersion) {
                _state.update { it.copy(phase = UpdatePhase.Available, release = info, progress = 0f, banner = null) }
                return
            }
            if (host.canRequestPackageInstalls()) {
                startDownload(info)
                return
            }
        }
        withContext(mainDispatcher) { requestInstallPermission(info) }
    }

    private fun unusedUpdateFiles(): List<File> {
        val entries = updatesDir.listFiles().orEmpty()
        return synchronized(lock) {
            val savedDir = verifiedUpdate?.let { File(it.path).parentFile }
            entries.filter { it !in activeDownloads && it != savedDir && it != pendingApk?.file?.parentFile }
        }
    }

    suspend fun cleanUpOnStart() = withContext(ioDispatcher) {
        unusedUpdateFiles().forEach { it.deleteRecursively() }
    }

    private suspend fun runDownloadAndVerify(token: Int, release: ReleaseInfo) {
        val dir = File(updatesDir, UUID.randomUUID().toString())
        val apkFile = File(dir, release.assetName)
        synchronized(lock) { activeDownloads += dir }
        try {
            if (!downloadApk(token, release, apkFile)) return
            if (!updateIfCurrent(token) { it.copy(phase = UpdatePhase.Verifying, progress = 1f) }) {
                dir.deleteRecursively()
                return
            }
            val expected = try {
                resolveExpectedSha256(release)
            } catch (e: IOException) {
                synchronized(lock) {
                    if (generation != token) return
                    pendingApk = PendingApk(release.versionCode, apkFile)
                    showChecksumFailure(token, e)
                }
                return
            }
            verifyDownload(token, release, apkFile, expected)
        } finally {
            synchronized(lock) { activeDownloads -= dir }
        }
    }

    private suspend fun downloadApk(token: Int, release: ReleaseInfo, apkFile: File): Boolean {
        val dir = checkNotNull(apkFile.parentFile)
        val partFile = File(dir, "${release.assetName}.part")
        try {
            withContext(ioDispatcher) {
                val stale = unusedUpdateFiles()
                kotlin.coroutines.coroutineContext.ensureActive()
                stale.forEach { it.deleteRecursively() }
                createDirectories(dir)
            }
            val req = Request.Builder().url(release.downloadUrl).header("User-Agent", USER_AGENT).build()
            executeCancellable(req) { res ->
                res.rateLimitReason()?.let { throw RateLimited(it) }
                if (!res.isSuccessful) throw IOException("HTTP ${res.code}")
                val contentLength = res.body.contentLength()
                val total = if (contentLength > 0L) contentLength else release.size
                val buf = ByteArray(16 * 1024)
                var downloaded = 0L
                var lastPct = -1
                res.body.byteStream().use { input ->
                    partFile.outputStream().use { output ->
                        while (true) {
                            kotlin.coroutines.coroutineContext.ensureActive()
                            val n = input.read(buf)
                            if (n < 0) break
                            output.write(buf, 0, n)
                            downloaded += n
                            if (total > 0L) {
                                val frac = (downloaded.toFloat() / total.toFloat()).coerceIn(0f, 1f)
                                val pct = (frac * 100f).toInt()
                                if (pct != lastPct) { lastPct = pct; updateIfCurrent(token) { it.copy(progress = frac) } }
                            }
                        }
                    }
                }
                if (contentLength > 0L && downloaded != contentLength) throw IOException("truncated")
                if (!partFile.renameTo(apkFile)) throw IOException("rename failed")
            }
            return true
        } catch (e: CancellationException) {
            dir.deleteRecursively()
            throw e
        } catch (e: IOException) {
            dir.deleteRecursively()
            val limited = e as? RateLimited
            val message = limited?.message ?: if (e.isNoSpace()) "手机空间不足" else "下载中断"
            val action = if (limited == null) UpdateBannerAction.Retry else UpdateBannerAction.OpenReleases
            showBanner(token, UpdatePhase.Interrupted, message, action, limited?.let { release.releasePageUrl }, keepRelease = true, keepProgress = true)
            return false
        }
    }

    private fun IOException.isNoSpace(): Boolean = generateSequence<Throwable>(this) { it.cause }.any {
        (it is ErrnoException && it.errno == OsConstants.ENOSPC) ||
            it.message?.let { text -> "ENOSPC" in text || text.contains("No space left", ignoreCase = true) } == true
    }

    private suspend fun verifyDownload(
        token: Int, release: ReleaseInfo, apkFile: File, expected: String?, fromCache: Boolean = false,
    ): Boolean {
        try {
            val actual = withContext(ioDispatcher) { sha256Hex(apkFile) }
            if (expected == null || !actual.equals(expected, ignoreCase = true)) {
                if (fromCache && expected != null) {
                    markReleaseStale(token)
                    apkFile.parentFile?.deleteRecursively()
                    clearPendingApk(apkFile)
                    return false
                }
                failBadHash(token, apkFile)
                return true
            }
            val result = try {
                withContext(ioDispatcher) { verifier.verify(apkFile, release.versionCode) }
            } catch (e: RuntimeException) {
                if (e is CancellationException) throw e
                ApkVerifyResult.InvalidPackage
            }
            when (result) {
                ApkVerifyResult.InvalidPackage -> { failBadHash(token, apkFile); return true }
                ApkVerifyResult.SignatureMismatch -> {
                    markReleaseStale(token)
                    apkFile.parentFile?.deleteRecursively()
                    clearPendingApk(apkFile)
                    showBanner(
                        token, UpdatePhase.BadSig,
                        "安装包的签名不一致",
                        UpdateBannerAction.OpenReleases, release.releasePageUrl, keepRelease = true,
                    )
                    return true
                }
                ApkVerifyResult.Ok -> Unit
            }
            val saved = VerifiedUpdate(release.version, release.versionCode, apkFile.path, expected, clockMillis(), opened = false)
            withContext(ioDispatcher) {
                val previous = synchronized(lock) { verifiedUpdate }
                saveVerified(saved)
                if (previous != null && previous.path != saved.path) File(previous.path).parentFile?.deleteRecursively()
                clearPendingApk(apkFile)
            }
            synchronized(lock) {
                if (!resumed) {
                    finishVerification(token)
                    return true
                }
            }
            installVerified(token, saved, justDownloaded = true)
        } catch (_: IOException) {
            failBadHash(token, apkFile)
        }
        return true
    }

    private fun showChecksumFailure(token: Int, e: IOException) {
        val message = (e as? RateLimited)?.message ?: "取不到校验清单"
        showBanner(token, UpdatePhase.Available, message, UpdateBannerAction.RetryVerify, keepRelease = true)
    }

    private fun saveVerified(value: VerifiedUpdate?) {
        pendingUpdateStore.saveVerified(value)
        synchronized(lock) { verifiedUpdate = value }
    }

    private fun discardVerified(saved: VerifiedUpdate) {
        saveVerified(null)
        File(saved.path).parentFile?.deleteRecursively()
    }

    // A missing cached file is a cache miss. A file lost during fresh verification fails the check.
    private suspend fun installVerified(
        token: Int, saved: VerifiedUpdate, justDownloaded: Boolean = false, redownloadIfInvalid: Boolean = false,
    ): Boolean {
        val file = File(saved.path)
        val matches = withContext(ioDispatcher) {
            if (!justDownloaded && !file.isFile) {
                discardVerified(saved)
                return@withContext null
            }
            val valid = try { sha256Hex(file).equals(saved.sha256, ignoreCase = true) } catch (_: IOException) { false }
            if (!valid) {
                discardVerified(saved)
                if (redownloadIfInvalid) {
                    markReleaseStale(token)
                    return@withContext null
                }
                showBadHash(token)
            }
            valid
        }
        if (matches == null) return false
        if (!matches) return true
        withContext(mainDispatcher) {
            if (synchronized(lock) { resumed }) {
                if (!saved.opened) saveVerified(saved.copy(opened = true))
                if (!host.openApkInstaller(file)) {
                    showBanner(token, null, "打不开安装界面", UpdateBannerAction.RetryInstall, keepRelease = true)
                    return@withContext
                }
            }
            finishVerification(token)
        }
        return true
    }

    private fun finishVerification(token: Int) {
        updateIfCurrent(token) {
            it.copy(phase = if (it.release == null) UpdatePhase.Idle else UpdatePhase.Available, progress = 0f, banner = null)
        }
    }

    private suspend fun resolveExpectedSha256(release: ReleaseInfo): String? {
        if (!release.sha256.isNullOrEmpty()) return release.sha256
        val sumsUrl = release.checksumsUrl ?: return null
        val req = Request.Builder().url(sumsUrl).header("User-Agent", USER_AGENT).build()
        val text = executeCancellable(req) { res ->
            res.rateLimitReason()?.let { throw RateLimited(it) }
            if (res.code != 200) throw IOException("HTTP ${res.code}")
            res.body.string()
        }
        return parseSha256Sums(text, release.assetName)
    }

    private fun failBadHash(token: Int, apkFile: File) {
        apkFile.parentFile?.deleteRecursively()
        clearPendingApk(apkFile)
        showBadHash(token)
    }

    private fun clearPendingApk(file: File) = synchronized(lock) {
        if (pendingApk?.file == file) pendingApk = null
    }

    private fun showBadHash(token: Int) {
        markReleaseStale(token)
        showBanner(token, UpdatePhase.BadHash, "安装包校验不过，已删除", UpdateBannerAction.Redownload, keepRelease = true)
    }

    private fun markReleaseStale(token: Int): Unit = synchronized(lock) {
        if (generation == token) staleRelease = true
    }

    private inline fun updateIfCurrent(token: Int, transform: (UpdateState) -> UpdateState): Boolean = synchronized(lock) {
        if (generation != token) return false
        _state.update(transform)
        true
    }

    private fun showBanner(
        token: Int,
        phase: UpdatePhase?,
        message: String,
        action: UpdateBannerAction,
        actionUrl: String? = null,
        keepRelease: Boolean = false,
        keepProgress: Boolean = false,
    ) {
        updateIfCurrent(token) { cur ->
            cur.copy(
                phase = phase ?: if (cur.release == null) UpdatePhase.Idle else UpdatePhase.Available,
                release = if (keepRelease) cur.release else null,
                progress = if (keepProgress) cur.progress else 0f,
                banner = UpdateBanner(message, action, actionUrl, (cur.banner?.serial ?: 0) + 1),
            )
        }
    }

    private suspend fun <T> executeCancellable(request: Request, block: suspend (Response) -> T): T =
        withContext(ioDispatcher) {
            val call = http.newCall(request)
            // A blocked read does not notice cancellation; closing the call wakes it.
            val watcher = launch(start = CoroutineStart.UNDISPATCHED) {
                try {
                    awaitCancellation()
                } finally {
                    call.cancel()
                }
            }
            try {
                call.execute().use { block(it) }
            } catch (e: IOException) {
                if (!isActive) throw CancellationException("Cancelled", e)
                throw e
            } finally {
                watcher.cancel()
            }
        }

    private class PendingApk(val versionCode: Long, val file: File)
    private class RateLimited(message: String) : IOException(message)
}
