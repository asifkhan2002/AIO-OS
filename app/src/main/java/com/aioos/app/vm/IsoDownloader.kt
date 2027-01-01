package com.aioos.app.vm

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import kotlin.coroutines.coroutineContext

data class DownloadedIsoResult(
    val uri: Uri,
    val fileName: String,
    val displayPath: String
)

object IsoDownloader {

    private fun openWithRedirects(startUrl: String): HttpURLConnection {
        var currentUrl = startUrl
        for (redirect in 0 until 8) {
            val c = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = false
                connectTimeout = 20_000
                readTimeout = 30_000
                setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 14) AIO-OS/1.0")
            }
            val code = c.responseCode
            if (code in 300..399) {
                val loc = c.getHeaderField("Location")
                c.disconnect()
                if (loc.isNullOrBlank()) throw IllegalStateException("Redirect missing Location")
                currentUrl = URL(URL(currentUrl), loc).toString()
            } else {
                return c
            }
        }
        throw IllegalStateException("Too many redirects")
    }

    private fun resolveLatestUrl(entry: LinuxIsoEntry): Pair<String, String> {
        val dirUrl = entry.directoryUrl ?: return Pair(entry.url, entry.fileName)
        val pattern = entry.filePattern ?: return Pair(entry.url, entry.fileName)
        val conn = openWithRedirects(dirUrl)
        val html = try {
            if (conn.responseCode !in 200..299) {
                throw IllegalStateException("HTTP ${conn.responseCode} listing $dirUrl")
            }
            conn.inputStream.bufferedReader().use { it.readText() }
        } finally {
            conn.disconnect()
        }
        val regex = Regex("href=[\"']([^\"']*?($pattern))[\"']", RegexOption.IGNORE_CASE)
        val matches = regex.findAll(html).map { it.groupValues[1] to it.groupValues[2] }.toList()
        val picked = matches.lastOrNull()
            ?: throw IllegalStateException("No matching ISO found on $dirUrl")
        val resolvedUrl = URL(URL(dirUrl), picked.first).toString()
        val fileName = picked.second.substringAfterLast('/')
        return Pair(resolvedUrl, fileName)
    }

    suspend fun download(
        context: Context,
        entry: LinuxIsoEntry,
        onProgress: (downloadedBytes: Long, totalBytes: Long) -> Unit
    ): Result<DownloadedIsoResult> = withContext(Dispatchers.IO) {
        runCatching {
            val (downloadUrl, resolvedFileName) = resolveLatestUrl(entry)
            downloadUrl(context, downloadUrl, resolvedFileName, onProgress).getOrThrow()
        }
    }

    suspend fun downloadUrl(
        context: Context,
        rawUrl: String,
        preferredFileName: String,
        onProgress: (downloadedBytes: Long, totalBytes: Long) -> Unit
    ): Result<DownloadedIsoResult> = withContext(Dispatchers.IO) {
        runCatching {
            val safeName = preferredFileName.ifBlank { "custom_os.iso" }.replace(Regex("[^a-zA-Z0-9._-]"), "_")
            val activeConn = openWithRedirects(rawUrl)
            try {
                val code = activeConn.responseCode
                if (code !in 200..299) {
                    throw IllegalStateException("HTTP $code from server")
                }
                val total = activeConn.contentLengthLong
                val buf = ByteArray(262144)

                // Save directly into Internal Storage/Download/AIO OS via MediaStore.Downloads
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    val values = ContentValues().apply {
                        put(MediaStore.MediaColumns.DISPLAY_NAME, safeName)
                        put(MediaStore.MediaColumns.MIME_TYPE, "application/octet-stream")
                        put(MediaStore.MediaColumns.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/AIO OS")
                        put(MediaStore.MediaColumns.IS_PENDING, 1)
                    }
                    val resolver = context.contentResolver
                    val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                    if (uri != null) {
                        var completed = false
                        try {
                            var downloaded = 0L
                            val outStream = resolver.openOutputStream(uri)
                                ?: throw IllegalStateException("Cannot open Download/AIO OS output stream")
                            outStream.use { os ->
                                activeConn.inputStream.use { inp ->
                                    while (true) {
                                        coroutineContext.ensureActive()
                                        val n = inp.read(buf)
                                        if (n < 0) break
                                        os.write(buf, 0, n)
                                        downloaded += n
                                        onProgress(downloaded, total)
                                    }
                                }
                            }
                            values.clear()
                            values.put(MediaStore.MediaColumns.IS_PENDING, 0)
                            resolver.update(uri, values, null, null)
                            completed = true
                            return@runCatching DownloadedIsoResult(
                                uri = uri,
                                fileName = safeName,
                                displayPath = "Download/AIO OS/$safeName"
                            )
                        } finally {
                            if (!completed) {
                                runCatching { resolver.delete(uri, null, null) }
                            }
                        }
                    }
                }

                // Fallback to app-specific Download/AIO OS folder
                val dir = File(context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: context.filesDir, "AIO OS")
                if (!dir.exists()) dir.mkdirs()
                val outFile = File(dir, safeName)
                val partFile = File(dir, "$safeName.part")
                var downloaded = 0L
                activeConn.inputStream.use { inp ->
                    FileOutputStream(partFile).use { fos ->
                        while (true) {
                            coroutineContext.ensureActive()
                            val n = inp.read(buf)
                            if (n < 0) break
                            fos.write(buf, 0, n)
                            downloaded += n
                            onProgress(downloaded, total)
                        }
                    }
                }
                if (outFile.exists()) outFile.delete()
                if (!partFile.renameTo(outFile)) {
                    partFile.copyTo(outFile, overwrite = true)
                    partFile.delete()
                }
                DownloadedIsoResult(
                    uri = Uri.fromFile(outFile),
                    fileName = safeName,
                    displayPath = outFile.absolutePath
                )
            } finally {
                activeConn.disconnect()
            }
        }
    }
}
