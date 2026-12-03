package clauderc.app.settings

import android.system.ErrnoException
import android.system.OsConstants
import java.io.File
import java.io.IOException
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
) {
    private val _state = MutableStateFlow(UpdateState())
    val state: StateFlow<UpdateState> = _state.asStateFlow()

    private val lock = Any()
    private var generation = 0
    private var activeJob: Job? = null
    private var resumed = false
    private var installing = false
    private var pendingApk: PendingApk? = null
    private var lastHandedOff: File? = null
    private val activeDownloads = mutableSetOf<File>()

    fun check(): Unit = synchronized(lock) {
        if (_state.value.isBusy) return
        pendingUpdateStore.save(null)
        startCheck()
    }

    private fun startCheck(downloadMinVersion: Long? = null) {
        val token = ++generation
        activeJob?.cancel()
        _state.update { it.copy(phase = UpdatePhase.Checking, progress = 0f) }
        activeJob = scope.launch(start = CoroutineStart.LAZY) { runCheck(token, downloadMinVersion) }
        activeJob?.start()
    }

    fun download() = startDownloadOrRequestPermission()
    fun retry() = startDownloadOrRequestPermission()

    fun cancel() {
        synchronized(lock) {
            if (_state.value.phase != UpdatePhase.Downloading) return
            generation++
            activeJob?.cancel()
            _state.update { it.copy(phase = UpdatePhase.Available, progress = 0f, banner = null) }
        }
    }

    fun onPause() = synchronized(lock) { resumed = false }

    fun onResume(): Unit = synchronized(lock) {
        resumed = true
        installReady()
        val pending = pendingUpdateStore.load() ?: return
        pendingUpdateStore.save(null)
        if (clockMillis() - pending.savedAtMillis > PENDING_MAX_AGE_MILLIS ||
            !host.canRequestPackageInstalls() || host.installedVersionCode() >= pending.versionCode || _state.value.isBusy
        ) return
        val release = _state.value.release
        when {
            release == null -> startCheck(pending.versionCode)
            release.versionCode == pending.versionCode -> startDownload(release)
            else -> Unit
        }
    }

    fun dismissBanner() = synchronized(lock) { _state.update { it.copy(banner = null) } }

    fun onBannerAction(): Unit = synchronized(lock) {
        val banner = _state.value.banner ?: return
        dismissBanner()
        when (banner.action) {
            UpdateBannerAction.OpenReleases -> openReleasePage(banner.actionUrl ?: DEFAULT_RELEASES_PAGE)
            UpdateBannerAction.Retry, UpdateBannerAction.Redownload -> startDownloadOrRequestPermission()
            UpdateBannerAction.RetryInstall, UpdateBannerAction.RetryVerify -> {
                val apk = pendingApk ?: return
                val release = _state.value.release ?: return
                if (_state.value.isBusy) return
                _state.update { it.copy(phase = UpdatePhase.Verifying, progress = 1f) }
                if (banner.action == UpdateBannerAction.RetryInstall) installReady()
                else {
                    val token = generation
                    activeJob = scope.launch { verifyDownload(token, release, apk.file) }
                }
            }
        }
    }

    private fun openReleasePage(url: String) {
        if (!host.openBrowser(url)) {
            host.copyText(url)
            onToast("没有能打开网页的应用，发布页地址已复制")
        }
    }

    private fun startDownloadOrRequestPermission(): Unit = synchronized(lock) {
        val cur = _state.value
        val release = cur.release ?: return
        if (cur.isBusy) return
        if (!host.canRequestPackageInstalls()) {
            if (pendingUpdateStore.load() != null) return
            pendingUpdateStore.save(PendingUpdate(release.versionCode, clockMillis()))
            _state.update { it.copy(phase = UpdatePhase.Available, progress = 0f, banner = null) }
            if (!host.openUnknownSourcesSettings()) {
                pendingUpdateStore.save(null)
                onToast("打不开授权页，请到系统设置里允许 clauderc 安装应用")
            }
            return
        }
        pendingUpdateStore.save(null)
        startDownload(release)
    }

    private fun startDownload(release: ReleaseInfo) {
        val token = ++generation
        pendingApk = null
        _state.update { it.copy(phase = UpdatePhase.Downloading, release = release, progress = 0f, banner = null) }
        activeJob = scope.launch(start = CoroutineStart.LAZY) { runDownloadAndVerify(token, release) }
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
        val retryAfter = header("retry-after")
        if (code != 429 && (code != 403 || (retryAfter == null && header("x-ratelimit-remaining")?.trim() != "0"))) return null
        return rateLimitMessage(retryAfter, header("x-ratelimit-reset"), clockMillis())
    }

    private fun handleReleaseJson(token: Int, body: String, downloadMinVersion: Long?) {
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
            checkFailed(token, "这个版本没有可安装的正式包", pageUrl)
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
        synchronized(lock) {
            if (generation != token) return
            if (downloadMinVersion != null && info.versionCode >= downloadMinVersion) startDownload(info)
            else _state.update { it.copy(phase = UpdatePhase.Available, release = info, progress = 0f, banner = null) }
        }
    }

    // Take the snapshot under lock so a new download can't create a directory in it.
    private fun unusedUpdateFiles(): List<File> =
        updatesDir.listFiles().orEmpty().filter { it !in activeDownloads && it != lastHandedOff && it != pendingApk?.file?.parentFile }

    suspend fun cleanUpOnStart() = withContext(ioDispatcher) {
        val installed = host.installedVersionCode()
        val stale = synchronized(lock) { unusedUpdateFiles() }
        for (entry in stale) {
            for (file in entry.walkBottomUp()) {
                if (file.isDirectory || file.extension == "part" || (host.archiveVersionCode(file) ?: installed) <= installed) {
                    file.delete()
                }
            }
        }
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
            verifyDownload(token, release, apkFile)
        } finally {
            synchronized(lock) { activeDownloads -= dir }
        }
    }

    private suspend fun downloadApk(token: Int, release: ReleaseInfo, apkFile: File): Boolean {
        val dir = checkNotNull(apkFile.parentFile)
        val partFile = File(dir, "${release.assetName}.part")
        try {
            withContext(ioDispatcher) {
                val stale = synchronized(lock) { if (token == generation) unusedUpdateFiles() else emptyList() }
                stale.forEach { it.deleteRecursively() }
                dir.mkdirs()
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

    private suspend fun verifyDownload(token: Int, release: ReleaseInfo, apkFile: File) {
        try {
            val expected = try {
                resolveExpectedSha256(release)
            } catch (_: IOException) {
                synchronized(lock) {
                    if (generation != token) return
                    pendingApk = PendingApk(apkFile)
                    showBanner(token, UpdatePhase.Available, "取不到校验清单", UpdateBannerAction.RetryVerify, keepRelease = true)
                }
                return
            }
            val actual = withContext(ioDispatcher) { sha256Hex(apkFile) }
            if (expected == null || !actual.equals(expected, ignoreCase = true)) {
                failBadHash(token, apkFile)
                return
            }
            val result = try {
                withContext(ioDispatcher) { verifier.verify(apkFile, release.versionCode) }
            } catch (e: RuntimeException) {
                if (e is CancellationException) throw e
                ApkVerifyResult.InvalidPackage
            }
            when (result) {
                ApkVerifyResult.InvalidPackage -> { failBadHash(token, apkFile); return }
                ApkVerifyResult.SignatureMismatch -> {
                    apkFile.parentFile?.deleteRecursively()
                    synchronized(lock) { if (generation == token) pendingApk = null }
                    showBanner(
                        token, UpdatePhase.BadSig,
                        "安装包的签名和已装的不一样，装不上。卸载重装会清掉全部配对",
                        UpdateBannerAction.OpenReleases, release.releasePageUrl, keepRelease = true,
                    )
                    return
                }
                ApkVerifyResult.Ok -> Unit
            }
            synchronized(lock) {
                if (generation != token) return
                pendingApk = PendingApk(apkFile, expected)
                installReady()
            }
        } catch (e: CancellationException) {
            apkFile.parentFile?.deleteRecursively()
            throw e
        } catch (_: IOException) {
            failBadHash(token, apkFile)
        }
    }

    private fun installReady() {
        val apk = pendingApk ?: return
        val expected = apk.sha256 ?: return
        if (!resumed || installing || _state.value.phase != UpdatePhase.Verifying) return
        val token = generation
        installing = true
        scope.launch(ioDispatcher) {
            val matches = try {
                sha256Hex(apk.file).equals(expected, ignoreCase = true)
            } catch (_: IOException) {
                false
            }
            if (!matches) {
                synchronized(lock) {
                    installing = false
                    failBadHash(token, apk.file)
                }
            } else withContext(mainDispatcher) {
                synchronized(lock) {
                    installing = false
                    if (!resumed || generation != token) return@withContext
                    if (host.openApkInstaller(apk.file)) {
                        lastHandedOff = apk.file.parentFile
                        pendingApk = null
                        _state.update { it.copy(phase = UpdatePhase.Available, progress = 0f, banner = null) }
                    } else {
                        showBanner(token, UpdatePhase.Available, "打不开安装界面", UpdateBannerAction.RetryInstall, keepRelease = true)
                    }
                }
            }
        }
    }

    private suspend fun resolveExpectedSha256(release: ReleaseInfo): String? {
        if (release.sha256 != null) return release.sha256
        val sumsUrl = release.checksumsUrl ?: return null
        val req = Request.Builder().url(sumsUrl).header("User-Agent", USER_AGENT).build()
        val text = executeCancellable(req) { res ->
            if (res.code != 200) throw IOException("HTTP ${res.code}")
            res.body.string()
        }
        return parseSha256Sums(text, release.assetName)
    }

    private fun failBadHash(token: Int, apkFile: File) = synchronized(lock) {
        apkFile.parentFile?.deleteRecursively()
        if (generation == token) pendingApk = null
        showBanner(token, UpdatePhase.BadHash, "安装包校验不过，已删除", UpdateBannerAction.Redownload, keepRelease = true)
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

    private class PendingApk(val file: File, val sha256: String? = null)
    private class RateLimited(message: String) : IOException(message)
}
