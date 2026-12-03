package clauderc.app.settings

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.content.pm.SigningInfo
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import androidx.core.content.pm.PackageInfoCompat
import java.io.File
import java.security.MessageDigest

/**
 * Verifies a downloaded APK against this app's package name, expected versionCode, and signing
 * certificate set using [PackageManager.GET_SIGNING_CERTIFICATES].
 */
class AndroidApkVerifier(
    private val context: Context,
    private val readArchive: (File) -> PackageInfo? = {
        // Android 10 reads an APK file's certificates only when GET_SIGNATURES is asked for as well.
        @Suppress("DEPRECATION")
        context.packageManager.archiveInfoCompat(it.path, PackageManager.GET_SIGNING_CERTIFICATES or PackageManager.GET_SIGNATURES)
    },
    private val readInstalled: () -> PackageInfo? = {
        runCatching { context.packageManager.packageInfoCompat(context.packageName, PackageManager.GET_SIGNING_CERTIFICATES) }.getOrNull()
    },
) : ApkVerifier {
    override fun verify(apkFile: File, expectedVersionCode: Long): ApkVerifyResult {
        val archive = readArchive(apkFile) ?: return ApkVerifyResult.InvalidPackage
        if (archive.packageName != context.packageName) return ApkVerifyResult.InvalidPackage
        if (PackageInfoCompat.getLongVersionCode(archive) != expectedVersionCode) return ApkVerifyResult.InvalidPackage

        val installed = readInstalled() ?: return ApkVerifyResult.SignatureMismatch
        val archiveCerts = certSha256Set(archive.signingInfo)
        val installedCerts = certSha256Set(installed.signingInfo)
        if (archiveCerts.isEmpty() || archiveCerts != installedCerts) return ApkVerifyResult.SignatureMismatch
        return ApkVerifyResult.Ok
    }

    private fun certSha256Set(info: SigningInfo?): Set<String> {
        val signers = info?.apkContentsSigners ?: return emptySet()
        return signers.mapTo(HashSet(signers.size)) { sig ->
            MessageDigest.getInstance("SHA-256").digest(sig.toByteArray()).joinToString("") { "%02x".format(it) }
        }
    }
}

/** Real Android host for installed version lookup, install permission check, and system Intents. */
class AndroidUpdateHost(
    private val context: Context,
    private val launchIntent: (Intent) -> Unit = { context.startActivity(it) },
) : UpdateHost {
    override fun installedVersionCode(): Long =
        PackageInfoCompat.getLongVersionCode(context.packageManager.packageInfoCompat(context.packageName, 0))

    override fun canRequestPackageInstalls(): Boolean = context.packageManager.canRequestPackageInstalls()

    override fun archiveVersionCode(file: File): Long? = try {
        context.packageManager.archiveInfoCompat(file.path, 0)?.let(PackageInfoCompat::getLongVersionCode)
    } catch (_: RuntimeException) {
        null
    }

    override fun openUnknownSourcesSettings(): Boolean = open { unknownSourcesIntent(context) }
    override fun openApkInstaller(apkFile: File): Boolean = try {
        open { installApkIntent(context, apkFile) }
    } catch (_: IllegalArgumentException) {
        false
    }
    override fun openBrowser(url: String): Boolean = open {
        Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }

    override fun copyText(text: String) {
        context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("clauderc", text))
    }

    private inline fun open(intent: () -> Intent): Boolean = try {
        launchIntent(intent())
        true
    } catch (_: ActivityNotFoundException) {
        false
    } catch (_: SecurityException) {
        false
    }

    companion object {
        internal fun unknownSourcesIntent(context: Context): Intent =
            Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.fromParts("package", context.packageName, null))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

        internal fun installApkIntent(context: Context, apkFile: File): Intent {
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", apkFile)
            return Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        }
    }
}

private fun PackageManager.packageInfoCompat(packageName: String, flags: Int): PackageInfo =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        getPackageInfo(packageName, PackageManager.PackageInfoFlags.of(flags.toLong()))
    } else {
        @Suppress("DEPRECATION")
        getPackageInfo(packageName, flags)
    }

private fun PackageManager.archiveInfoCompat(path: String, flags: Int): PackageInfo? =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        getPackageArchiveInfo(path, PackageManager.PackageInfoFlags.of(flags.toLong()))
    } else {
        @Suppress("DEPRECATION")
        getPackageArchiveInfo(path, flags)
    }
