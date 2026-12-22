package com.ahmed.khatwa

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.FileProvider
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

/** Compare dotted versions: negative if a<b, 0 if equal, positive if a>b. */
fun compareVersions(a: String, b: String): Int {
    val pa = a.removePrefix("v").split(".").map { it.filter(Char::isDigit).toIntOrNull() ?: 0 }
    val pb = b.removePrefix("v").split(".").map { it.filter(Char::isDigit).toIntOrNull() ?: 0 }
    for (i in 0 until maxOf(pa.size, pb.size)) {
        val d = (pa.getOrElse(i) { 0 }) - (pb.getOrElse(i) { 0 })
        if (d != 0) return d
    }
    return 0
}

/**
 * Auto-update: checks GitHub releases only.
 * No financial, account, SMS, or personal data is sent.
 */
object Update {
    const val CURRENT_VERSION = "2.1.0"
    const val WEBPAGE_URL = "https://ghidan1.github.io/khatwa/"
    private const val API = "https://api.github.com/repos/Ghidan1/khatwa/releases/latest"
    const val DOWNLOAD_URL =
        "https://github.com/Ghidan1/khatwa/releases/latest/download/Khatwa.apk"
    private const val CHANNEL = "khatwa_updates"
    private const val PREFS = "khatwa_prefs"

    data class Release(val version: String, val notes: String, val downloadUrl: String = DOWNLOAD_URL)

    sealed class CheckResult {
        data class Available(val release: Release) : CheckResult()
        object UpToDate : CheckResult()
        object Failed : CheckResult()
    }

    enum class InstallResult { STARTED, NEEDS_PERMISSION, FAILED }

    fun isAutoUpdateEnabled(ctx: Context): Boolean =
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean("auto_update", true)

    fun setAutoUpdateEnabled(ctx: Context, enabled: Boolean) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putBoolean("auto_update", enabled).apply()
    }

    suspend fun check(ctx: Context): CheckResult {
        val release = withContext(Dispatchers.IO) {
            var conn: HttpURLConnection? = null
            try {
                conn = (URL(API).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 8000
                    readTimeout = 8000
                    setRequestProperty("Accept", "application/vnd.github+json")
                }
                if (conn.responseCode !in 200..299) return@withContext null
                val text = conn.inputStream.bufferedReader().use { it.readText() }
                val json = JSONObject(text)
                var apkUrl = DOWNLOAD_URL
                val assets = json.optJSONArray("assets")
                if (assets != null) {
                    for (i in 0 until assets.length()) {
                        val asset = assets.optJSONObject(i) ?: continue
                        if (asset.optString("name").endsWith(".apk")) {
                            apkUrl = asset.optString("browser_download_url", apkUrl)
                            break
                        }
                    }
                }
                Release(
                    json.optString("tag_name").removePrefix("v"),
                    json.optString("body"),
                    apkUrl
                )
            } catch (_: Exception) {
                null
            } finally {
                conn?.disconnect()
            }
        } ?: return CheckResult.Failed

        if (release.version.isBlank() || compareVersions(release.version, CURRENT_VERSION) <= 0) {
            return CheckResult.UpToDate
        }
        val prefs = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (prefs.getString("notified_update", null) != release.version) {
            notify(ctx, release)
            prefs.edit().putString("notified_update", release.version).apply()
        }
        return CheckResult.Available(release)
    }

    /** Download the APK inside the app with progress, then open Android installer. */
    suspend fun downloadAndInstall(
        ctx: Context,
        release: Release,
        onProgress: (Int) -> Unit
    ): InstallResult {
        if (!ctx.packageManager.canRequestPackageInstalls()) {
            runCatching {
                ctx.startActivity(
                    Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${ctx.packageName}"))
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            }
            return InstallResult.NEEDS_PERMISSION
        }

        val file = withContext(Dispatchers.IO) {
            var conn: HttpURLConnection? = null
            try {
                val dir = File(ctx.cacheDir, "updates").apply { mkdirs() }
                val out = File(dir, "Khatwa.apk")
                conn = (URL(release.downloadUrl).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 15000
                    readTimeout = 30000
                    instanceFollowRedirects = true
                }
                if (conn.responseCode !in 200..299) return@withContext null
                val total = conn.contentLengthLong
                conn.inputStream.use { input ->
                    out.outputStream().use { output ->
                        val buffer = ByteArray(64 * 1024)
                        var done = 0L
                        var read: Int
                        var lastPct = -1
                        while (input.read(buffer).also { read = it } > 0) {
                            output.write(buffer, 0, read)
                            done += read
                            if (total > 0) {
                                val pct = (done * 100 / total).toInt().coerceIn(0, 100)
                                if (pct != lastPct) {
                                    lastPct = pct
                                    withContext(Dispatchers.Main) { onProgress(pct) }
                                }
                            }
                        }
                    }
                }
                out
            } catch (_: Exception) {
                null
            } finally {
                conn?.disconnect()
            }
        } ?: return InstallResult.FAILED

        val uri = FileProvider.getUriForFile(ctx, "com.ahmed.khatwa.files", file)
        val install = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return if (runCatching { ctx.startActivity(install); true }.getOrDefault(false)) {
            InstallResult.STARTED
        } else {
            InstallResult.FAILED
        }
    }

    private fun notify(ctx: Context, release: Release) {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CHANNEL) == null) {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL, "Khatwa — التحديثات", NotificationManager.IMPORTANCE_DEFAULT)
            )
        }
        val arabic = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString("lang", "ar") != "en"
        val open = PendingIntent.getActivity(
            ctx,
            6262,
            Intent(ctx, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notification = NotificationCompat.Builder(ctx, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_khatwa)
            .setContentTitle(if (arabic) "في تحديث جديد لـKhatwa 🎉" else "Khatwa update available 🎉")
            .setContentText(
                if (arabic) "النسخة ${release.version} جاهزة، افتح Khatwa وحمّلها"
                else "Version ${release.version} is ready — open Khatwa to download"
            )
            .setAutoCancel(true)
            .setContentIntent(open)
            .build()
        try {
            NotificationManagerCompat.from(ctx).notify(6262, notification)
        } catch (e: SecurityException) {
            // Notification permission not granted; in-app dialog still works.
        }
    }
}
