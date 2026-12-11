// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.settings.updates

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.widget.Toast
import helium314.keyboard.latin.R
import helium314.keyboard.latin.utils.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * Downloads the APK of a new release and hands it to the system installer.
 * Android only installs it as an update if it has the same package name and is signed with the same key as the
 * installed app, so a release signed with another key (or a debug build) can't replace this app.
 */
object AppUpdateInstaller {
    private const val TAG = "AppUpdateInstaller"
    private const val ACTION_INSTALL_RESULT = "helium314.keyboard.latin.action.APP_UPDATE_INSTALL_RESULT"
    private const val MAX_APK_BYTES = 200L * 1024 * 1024

    sealed interface Result {
        data object Started : Result // the system installer takes over, the user confirms there
        data object NeedsInstallPermission : Result // the user was sent to the "install unknown apps" settings
        class Failed(val message: String) : Result
    }

    private fun isTrustedHost(host: String?): Boolean {
        val h = host?.lowercase() ?: return false
        return h == "github.com" || h.endsWith(".github.com") || h.endsWith(".githubusercontent.com")
    }

    /** Downloads [apkUrl] and starts the install. [onProgress] gets 0..1, or -1 if the size is unknown. */
    suspend fun downloadAndInstall(context: Context, apkUrl: String, onProgress: (Float) -> Unit): Result {
        val appContext = context.applicationContext
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !appContext.packageManager.canRequestPackageInstalls()) {
            val intent = Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${appContext.packageName}"))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            appContext.startActivity(intent)
            return Result.NeedsInstallPermission
        }
        val apk = File(appContext.cacheDir, "updates/update.apk")
        return try {
            withContext(Dispatchers.IO) {
                download(apkUrl, apk, onProgress)
                verify(appContext, apk)?.let { return@withContext Result.Failed(it) }
                install(appContext, apk)
                Result.Started
            }
        } catch (e: Exception) {
            Log.w(TAG, "update failed", e)
            apk.delete()
            Result.Failed(e.message ?: e.javaClass.simpleName)
        }
    }

    private fun download(apkUrl: String, target: File, onProgress: (Float) -> Unit) {
        require(apkUrl.startsWith("https://") && isTrustedHost(URL(apkUrl).host)) { "untrusted download URL" }
        target.parentFile?.mkdirs()
        target.delete()
        val conn = URL(apkUrl).openConnection() as HttpURLConnection
        try {
            conn.connectTimeout = 15000
            conn.readTimeout = 30000
            conn.instanceFollowRedirects = true
            conn.setRequestProperty("User-Agent", "LeanType-Android")
            conn.connect()
            check(conn.responseCode == 200) { "HTTP ${conn.responseCode}" }
            check(conn.url.protocol == "https" && isTrustedHost(conn.url.host)) { "download was redirected to an untrusted host" }
            val total = conn.contentLengthLong
            check(total <= MAX_APK_BYTES) { "file too large" }
            var done = 0L
            conn.inputStream.use { input ->
                target.outputStream().use { out ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        done += n
                        check(done <= MAX_APK_BYTES) { "file too large" }
                        onProgress(if (total > 0) done.toFloat() / total else -1f)
                    }
                }
            }
            check(total <= 0 || done == total) { "download incomplete" }
        } finally {
            conn.disconnect()
        }
    }

    /** @return an error message, or null if the APK is a newer version of this app */
    private fun verify(context: Context, apk: File): String? {
        val pm = context.packageManager
        val info = pm.getPackageArchiveInfo(apk.absolutePath, 0) ?: return "the downloaded file is not a valid APK"
        if (info.packageName != context.packageName)
            return "this release is for ${info.packageName}, but this app is ${context.packageName}. Install the release APK once manually."
        val installed = pm.getPackageInfo(context.packageName, 0)
        val newCode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) info.longVersionCode else @Suppress("DEPRECATION") info.versionCode.toLong()
        val oldCode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) installed.longVersionCode else @Suppress("DEPRECATION") installed.versionCode.toLong()
        if (newCode <= oldCode) return "the downloaded version ($newCode) is not newer than the installed one ($oldCode)"
        return null
    }

    private fun install(context: Context, apk: File) {
        val installer = context.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
        params.setAppPackageName(context.packageName)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S)
            params.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
        val sessionId = installer.createSession(params)
        installer.openSession(sessionId).use { session ->
            apk.inputStream().use { input ->
                session.openWrite("update.apk", 0, apk.length()).use { out ->
                    input.copyTo(out)
                    session.fsync(out)
                }
            }
            val intent = Intent(ACTION_INSTALL_RESULT).setPackage(context.packageName)
            // the system adds the status extras to this intent, so it has to be mutable from Android 12
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0
            val pending = PendingIntent.getBroadcast(context, sessionId, intent, flags)
            session.commit(pending.intentSender)
        }
    }

    /** Receives the result of the install session: asks the user to confirm, or reports a failure. */
    class InstallResultReceiver : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
                PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                    @Suppress("DEPRECATION")
                    val confirm = intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT) ?: return
                    context.startActivity(confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                }
                PackageInstaller.STATUS_SUCCESS -> Unit // the app is restarted by the system
                else -> {
                    val msg = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE) ?: "status $status"
                    Log.w(TAG, "install failed: $msg")
                    Toast.makeText(context, context.getString(R.string.updates_install_failed, msg), Toast.LENGTH_LONG).show()
                }
            }
        }
    }
}
