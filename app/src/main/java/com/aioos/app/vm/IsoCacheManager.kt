package com.aioos.app.vm

import android.content.Context
import android.net.Uri
import android.os.StatFs
import android.provider.OpenableColumns
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest

object IsoCacheManager {

    private fun cacheDir(context: Context): File =
        File(context.filesDir, "iso_cache").apply { if (!exists()) mkdirs() }

    /**
     * Copies a SAF content:// ISO into fast internal storage (filesDir/iso_cache/)
     * to eliminate Android Binder/FUSE I/O latency during OS installation.
     * Returns null if caching is skipped (e.g. already a file:// path or insufficient internal space).
     */
    suspend fun ensureCachedIso(
        context: Context,
        uriString: String,
        onStatus: (String) -> Unit
    ): File? = withContext(Dispatchers.IO) {
        val uri = Uri.parse(uriString)
        if (uri.scheme == "file") {
            val f = File(uri.path ?: return@withContext null)
            return@withContext if (f.exists()) f else null
        }

        var sizeBytes = -1L
        var displayName = "cached.iso"
        runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    val nameIdx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    val sizeIdx = c.getColumnIndex(OpenableColumns.SIZE)
                    if (nameIdx >= 0) displayName = c.getString(nameIdx) ?: displayName
                    if (sizeIdx >= 0 && !c.isNull(sizeIdx)) sizeBytes = c.getLong(sizeIdx)
                }
            }
        }

        val key = sha256Short("${uriString}_$sizeBytes")
        val safeName = displayName.replace(Regex("[^a-zA-Z0-9._-]"), "_")
        val target = File(cacheDir(context), "${key}_$safeName")
        val tmp = File(cacheDir(context), "${key}_$safeName.part")

        if (target.exists() && (sizeBytes <= 0 || target.length() == sizeBytes)) {
            onStatus("Using cached internal ISO: ${target.name} (${target.length() / (1024 * 1024)} MB)")
            return@withContext target
        }

        val stat = StatFs(context.filesDir.absolutePath)
        val freeBytes = stat.availableBlocksLong * stat.blockSizeLong
        val required = if (sizeBytes > 0) sizeBytes + (1024L * 1024L * 1024L) else (2L * 1024L * 1024L * 1024L)
        if (freeBytes < required) {
            onStatus("ISO cache skipped: need ${required / (1024 * 1024)} MB free internal storage (have ${freeBytes / (1024 * 1024)} MB). Using SAF FD.")
            return@withContext null
        }

        onStatus("Caching ISO to fast internal storage (${if (sizeBytes > 0) "${sizeBytes / (1024 * 1024)} MB" else "streaming"})...")
        val ok = runCatching {
            if (tmp.exists()) tmp.delete()
            val inp = context.contentResolver.openInputStream(uri)
                ?: throw IllegalStateException("Cannot open ISO stream")
            inp.use { stream ->
                FileOutputStream(tmp).use { fos ->
                    val buf = ByteArray(262144)
                    var copied = 0L
                    var lastPct = -1
                    while (true) {
                        val n = stream.read(buf)
                        if (n < 0) break
                        fos.write(buf, 0, n)
                        copied += n
                        if (sizeBytes > 0) {
                            val pct = ((copied * 100L) / sizeBytes).toInt().coerceIn(0, 100)
                            if (pct >= lastPct + 10) {
                                lastPct = pct
                                onStatus("Caching ISO to internal storage: $pct% (${copied / (1024 * 1024)} / ${sizeBytes / (1024 * 1024)} MB)")
                            }
                        }
                    }
                    fos.fd.sync()
                }
            }
            if (target.exists()) target.delete()
            if (!tmp.renameTo(target)) {
                throw IllegalStateException("Failed to finalize cached ISO")
            }
            true
        }
        if (ok.isFailure) {
            tmp.delete()
            onStatus("ISO cache failed (${ok.exceptionOrNull()?.message}); falling back to SAF FD.")
            return@withContext null
        }
        onStatus("ISO cached internally for high-speed install: ${target.name}")
        target
    }

    fun cacheSizeMb(context: Context): Long {
        val dir = cacheDir(context)
        val total = (dir.listFiles() ?: emptyArray()).sumOf { it.length() }
        return total / (1024L * 1024L)
    }

    fun clearCache(context: Context): Long {
        val dir = cacheDir(context)
        val freed = cacheSizeMb(context)
        (dir.listFiles() ?: emptyArray()).forEach { it.delete() }
        return freed
    }

    private fun sha256Short(input: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(input.toByteArray())
        return digest.take(6).joinToString("") { "%02x".format(it) }
    }
}
