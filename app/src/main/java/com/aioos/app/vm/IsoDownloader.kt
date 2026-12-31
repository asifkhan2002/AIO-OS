package com.aioos.app.vm

import android.content.Context
import android.os.Environment
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import kotlin.coroutines.coroutineContext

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
    ): Result<File> = withContext(Dispatchers.IO) {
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
    ): Result<File> = withContext(Dispatchers.IO) {
        runCatching {
            val dir = context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: context.filesDir
            if (!dir.exists()) dir.mkdirs()
            val safeName = preferredFileName.ifBlank { "custom_os.iso" }.replace(Regex("[^a-zA-Z0-9._-]"), "_")
            val outFile = File(dir, safeName)
            val partFile = File(dir, "$safeName.part")

            val activeConn = openWithRedirects(rawUrl)
            try {
                val code = activeConn.responseCode
                if (code !in 200..299) {
                    throw IllegalStateException("HTTP $code from server")
                }
                val total = activeConn.contentLengthLong
                var downloaded = 0L
                val buf = ByteArray(65536)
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
                outFile
            } finally {
                activeConn.disconnect()
            }
        }
    }
}
