package com.colamusic.update

import android.app.DownloadManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Environment
import androidx.core.content.FileProvider
import com.colamusic.BuildConfig
import com.colamusic.core.common.Logx
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Checks api.github.com/repos/redblack168/cola-music/releases/latest and
 * surfaces an [UpdateInfo] when the remote version is newer than the
 * installed one. Users can tap "立即下载" to pull the release APK via
 * DownloadManager; the completion receiver opens the system package
 * installer on the downloaded file.
 */
@Singleton
class UpdateChecker @Inject constructor(
    @ApplicationContext private val context: Context,
) {

    // Dedicated plain client — shared Hilt-provided clients carry Subsonic /
    // Plex / Emby auth interceptors we don't want firing on github.com.
    private val http: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .callTimeout(30, TimeUnit.SECONDS)
        .build()

    suspend fun check(): UpdateResult = withContext(Dispatchers.IO) {
        val req = Request.Builder()
            .url("https://api.github.com/repos/$REPO/releases/latest")
            .header("Accept", "application/vnd.github+json")
            .header("User-Agent", "cola-music/${BuildConfig.VERSION_NAME}")
            .build()
        val body = runCatching {
            http.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) null else resp.body?.string()
            }
        }.getOrNull() ?: return@withContext UpdateResult.Error("无法连接 GitHub")

        val root = runCatching { JSONObject(body) }.getOrElse {
            Logx.w("update", "parse failed: ${it.message}")
            return@withContext UpdateResult.Error("解析失败")
        }
        val tag = root.optString("tag_name").orEmpty()
        val notes = root.optString("body").orEmpty()
        val htmlUrl = root.optString("html_url").orEmpty()
        // Match APK asset to the installed build flavor so debug-track installs
        // (com.colamusic.debug, separate from 0.4.8's com.colamusic) update in-place
        // on either `*debug*.apk` or plain `Cola-Music-X.Y.Z.apk` (non-release),
        // while release builds continue to require a non-debug APK.
        val assets = root.optJSONArray("assets")
        val apkAssets = buildList {
            if (assets != null) {
                for (i in 0 until assets.length()) {
                    val a = assets.getJSONObject(i)
                    val n = a.optString("name")
                    val u = a.optString("browser_download_url")
                    if (n.endsWith(".apk", ignoreCase = true) && u.isNotBlank()) {
                        add(ApkAsset(name = n, downloadUrl = u))
                    }
                }
            }
        }
        val selected = selectApkAsset(apkAssets, isDebugBuild = BuildConfig.DEBUG)
        val apkUrl = selected?.downloadUrl
        val apkName = selected?.name

        val latest = tag.removePrefix("v").trim()
        val current = BuildConfig.VERSION_NAME
        Logx.i("update", "latest=$latest current=$current apk=$apkUrl")

        if (latest.isEmpty() || !isNewer(latest, current) || apkUrl == null || apkName == null) {
            return@withContext UpdateResult.UpToDate(current)
        }
        UpdateResult.Available(
            UpdateInfo(
                latestVersion = latest,
                currentVersion = current,
                notes = notes.take(2000),
                apkUrl = apkUrl,
                apkName = apkName,
                htmlUrl = htmlUrl,
            )
        )
    }

    private val prefs by lazy {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    }

    /** Kicks a DownloadManager job. Returns the queued download id. */
    fun download(info: UpdateInfo): Long {
        val baseDir = context.getExternalFilesDir(null)
            ?: throw IllegalStateException("External storage unavailable for update download")
        val dir = File(baseDir, "updates").apply { mkdirs() }
        dir.listFiles { f -> f.name.endsWith(".apk") }?.forEach { runCatching { it.delete() } }

        // Sanitize apkName to a bare filename to prevent path traversal from remote JSON.
        val safeName = File(info.apkName).name.takeIf { it.endsWith(".apk", ignoreCase = true) }
            ?: "cola-music-${info.latestVersion}.apk"
        val target = File(dir, safeName)

        val dm = context.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
        val req = DownloadManager.Request(Uri.parse(info.apkUrl))
            .setTitle("可乐音乐 ${info.latestVersion}")
            .setDescription("下载更新中")
            .setMimeType("application/vnd.android.package-archive")
            .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
            .setDestinationUri(Uri.fromFile(target))
            .setAllowedOverMetered(true)
            .addRequestHeader("Accept", "application/vnd.android.package-archive,*/*;q=0.8")
            .addRequestHeader("Cache-Control", "no-cache")
        val id = dm.enqueue(req)
        prefs.edit().putLong(KEY_PENDING_DOWNLOAD_ID, id).apply()
        return id
    }

    fun consumeExpectedDownloadId(receivedId: Long): Boolean {
        val expected = prefs.getLong(KEY_PENDING_DOWNLOAD_ID, -1L)
        if (expected < 0L || expected != receivedId) return false
        prefs.edit().remove(KEY_PENDING_DOWNLOAD_ID).apply()
        return true
    }

    fun buildInstallIntent(apkFile: File): Intent {
        val uri: Uri = FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            apkFile,
        )
        return Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION
        }
    }

    /** Called by [UpdateInstallReceiver] on ACTION_DOWNLOAD_COMPLETE. */
    fun openInstall(apkFile: File) {
        val install = buildInstallIntent(apkFile)
        // Always post a tappable notification so Android 10+ background activity
        // restrictions never strand the user if the app is backgrounded.
        runCatching {
            val pi = android.app.PendingIntent.getActivity(
                context,
                INSTALL_NOTIF_ID,
                install,
                android.app.PendingIntent.FLAG_IMMUTABLE or android.app.PendingIntent.FLAG_UPDATE_CURRENT,
            )
            val nm = context.getSystemService(android.app.NotificationManager::class.java)
            val notif = androidx.core.app.NotificationCompat.Builder(context, com.colamusic.ColaApp.CHANNEL_UPDATES)
                .setSmallIcon(com.colamusic.core.player.R.drawable.ic_notification)
                .setContentTitle("可乐音乐更新已就绪")
                .setContentText("点击安装新版本")
                .setContentIntent(pi)
                .setAutoCancel(true)
                .setPriority(androidx.core.app.NotificationCompat.PRIORITY_HIGH)
                .build()
            nm?.notify(INSTALL_NOTIF_ID, notif)
        }
        // Best-effort direct launch when foregrounded.
        runCatching { context.startActivity(install) }
    }

    internal data class ApkAsset(val name: String, val downloadUrl: String)

    companion object {
        private const val REPO = "redblack168/cola-music"
        private const val PREFS_NAME = "cola_updater"
        private const val KEY_PENDING_DOWNLOAD_ID = "pending_download_id"
        private const val INSTALL_NOTIF_ID = 2001

        internal fun selectApkAsset(assets: List<ApkAsset>, isDebugBuild: Boolean): ApkAsset? {
            val apks = assets.filter { it.name.endsWith(".apk", ignoreCase = true) && it.downloadUrl.isNotBlank() }
            if (apks.isEmpty()) return null
            if (isDebugBuild) {
                // On the com.colamusic.debug track (0.4.14+), prefer a debug-labeled APK if present,
                // otherwise accept a neutral APK (e.g. Cola-Music-0.4.15.apk) that is not labeled release.
                return apks.firstOrNull { it.name.contains("debug", ignoreCase = true) }
                    ?: apks.firstOrNull { !it.name.contains("release", ignoreCase = true) }
            }
            return apks.firstOrNull {
                it.name.contains("release", ignoreCase = true) && !it.name.contains("debug", ignoreCase = true)
            } ?: apks.firstOrNull { !it.name.contains("debug", ignoreCase = true) }
        }

        internal fun isNewer(remote: String, current: String): Boolean {
            val r = parseVersion(remote)
            val c = parseVersion(current)
            for (i in 0 until maxOf(r.size, c.size)) {
                val rv = r.getOrElse(i) { 0 }
                val cv = c.getOrElse(i) { 0 }
                if (rv != cv) return rv > cv
            }
            return false
        }

        private fun parseVersion(v: String): List<Int> =
            v.split('.', '-').mapNotNull { it.toIntOrNull() }
    }
}

sealed class UpdateResult {
    data class Available(val info: UpdateInfo) : UpdateResult()
    data class UpToDate(val version: String) : UpdateResult()
    data class Error(val message: String) : UpdateResult()
}

data class UpdateInfo(
    val latestVersion: String,
    val currentVersion: String,
    val notes: String,
    val apkUrl: String,
    val apkName: String,
    val htmlUrl: String,
)

