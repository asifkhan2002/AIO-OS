package com.aioos.app.vm

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.core.content.FileProvider
import com.aioos.app.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL

data class AppUpdateInfo(
    val latestVersion: String,
    val currentVersion: String,
    val releaseNotes: String,
    val apkDownloadUrl: String,
    val apkName: String,
    val apkSizeBytes: Long
)

object UpdateChecker {

    private const val RELEASES_API =
        "https://api.github.com/repos/asifkhan2002/AIO-OS/releases/latest"

    suspend fun checkForUpdate(): Result<AppUpdateInfo?> = withContext(Dispatchers.IO) {
        runCatching {
            val conn = (URL(RELEASES_API).openConnection() as HttpURLConnection).apply {
                connectTimeout = 8000
                readTimeout = 8000
                setRequestProperty("Accept", "application/vnd.github+json")
                setRequestProperty("User-Agent", "AIO-OS-Android/${BuildConfig.VERSION_NAME}")
            }
            val code = conn.responseCode
            if (code == 404) return@runCatching null // No releases published yet
            if (code == 403 || code == 429) {
                return@runCatching checkViaWebRedirect()
            }
            if (code !in 200..299) error("GitHub API returned HTTP $code")

            val json = JSONObject(conn.inputStream.bufferedReader().readText())
            val tag = json.optString("tag_name", "").removePrefix("v").trim()
            if (tag.isEmpty()) return@runCatching null

            val current = BuildConfig.VERSION_NAME.removePrefix("v").trim()
            if (!isNewerVersion(tag, current)) {
                return@runCatching null
            }

            val assets = json.optJSONArray("assets") ?: return@runCatching null
            var apkUrl: String? = null
            var apkName = "AIO-OS-v$tag.apk"
            var apkSize = 0L
            for (i in 0 until assets.length()) {
                val asset = assets.getJSONObject(i)
                val name = asset.optString("name", "")
                if (name.endsWith(".apk", ignoreCase = true)) {
                    apkUrl = asset.optString("browser_download_url")
                    apkName = name
                    apkSize = asset.optLong("size", 0L)
                    break
                }
            }
            if (apkUrl.isNullOrEmpty()) return@runCatching null

            AppUpdateInfo(
                latestVersion = tag,
                currentVersion = current,
                releaseNotes = json.optString("body", "").ifBlank { "New release available." },
                apkDownloadUrl = apkUrl,
                apkName = apkName,
                apkSizeBytes = apkSize
            )
        }
    }

    private fun checkViaWebRedirect(): AppUpdateInfo? {
        val conn = (URL("https://github.com/asifkhan2002/AIO-OS/releases/latest").openConnection() as HttpURLConnection).apply {
            instanceFollowRedirects = false
            connectTimeout = 8000
            readTimeout = 8000
            setRequestProperty("User-Agent", "AIO-OS-Android/${BuildConfig.VERSION_NAME}")
        }
        val location = conn.getHeaderField("Location") ?: return null
        val tagWithV = location.substringAfterLast("/tag/").substringBefore("?").trim()
        val tag = tagWithV.removePrefix("v").trim()
        if (tag.isEmpty()) return null
        val current = BuildConfig.VERSION_NAME.removePrefix("v").trim()
        if (!isNewerVersion(tag, current)) return null
        val apkName = "AIO-OS-v$tag.apk"
        return AppUpdateInfo(
            latestVersion = tag,
            currentVersion = current,
            releaseNotes = "Latest release v$tag (fetched via GitHub Releases).",
            apkDownloadUrl = "https://github.com/asifkhan2002/AIO-OS/releases/download/v$tag/$apkName",
            apkName = apkName,
            apkSizeBytes = 0L
        )
    }

    suspend fun downloadAndInstall(
        context: Context,
        update: AppUpdateInfo,
        onProgress: (Float) -> Unit
    ): Result<Boolean> = withContext(Dispatchers.IO) {
        runCatching {
            val outFile = File(context.cacheDir, "update.apk")
            if (outFile.exists()) outFile.delete()

            val conn = (URL(update.apkDownloadUrl).openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = true
                connectTimeout = 15000
                readTimeout = 30000
                setRequestProperty("User-Agent", "AIO-OS-Android/${BuildConfig.VERSION_NAME}")
            }
            if (conn.responseCode !in 200..299) {
                error("Download failed: HTTP ${conn.responseCode}")
            }

            val total = conn.contentLengthLong.takeIf { it > 0 } ?: update.apkSizeBytes.coerceAtLeast(1L)
            var downloaded = 0L
            conn.inputStream.use { input ->
                FileOutputStream(outFile).use { output ->
                    val buf = ByteArray(65536)
                    while (true) {
                        val n = input.read(buf)
                        if (n <= 0) break
                        output.write(buf, 0, n)
                        downloaded += n
                        onProgress((downloaded.toDouble() / total.toDouble()).toFloat().coerceIn(0f, 1f))
                    }
                }
            }

            withContext(Dispatchers.Main) {
                triggerApkInstall(context, outFile)
            }
            true
        }
    }

    fun triggerApkInstall(context: Context, apkFile: File) {
        if (!context.packageManager.canRequestPackageInstalls()) {
            val permIntent = Intent(
                Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                Uri.parse("package:${context.packageName}")
            ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(permIntent)
            return
        }
        val uri = FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            apkFile
        )
        val installIntent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(installIntent)
    }

    internal fun isNewerVersion(latest: String, current: String): Boolean {
        val lParts = latest.split(".").mapNotNull { it.toIntOrNull() }
        val cParts = current.split(".").mapNotNull { it.toIntOrNull() }
        val maxLen = maxOf(lParts.size, cParts.size)
        for (i in 0 until maxLen) {
            val l = lParts.getOrElse(i) { 0 }
            val c = cParts.getOrElse(i) { 0 }
            if (l > c) return true
            if (l < c) return false
        }
        return false
    }
}
