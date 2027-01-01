package com.aioos.app.vm

import android.content.Context
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

object VmBackupManager {

    suspend fun exportVm(
        context: Context,
        spec: VmSpec,
        destUri: Uri,
        onProgress: (String) -> Unit
    ): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val vmDir = VmRepository.vmDir(context, spec.id)
            val os = context.contentResolver.openOutputStream(destUri)
                ?: throw IllegalStateException("Cannot open destination file")
            ZipOutputStream(BufferedOutputStream(os, 65536)).use { zos ->
                val files = vmDir.walkTopDown().filter { it.isFile }.toList()
                val buf = ByteArray(65536)
                files.forEachIndexed { idx, file ->
                    val rel = file.relativeTo(vmDir).path.replace('\\', '/')
                    onProgress("Exporting ${file.name} (${idx + 1}/${files.size})...")
                    zos.putNextEntry(ZipEntry(rel))
                    FileInputStream(file).use { fis ->
                        while (true) {
                            val n = fis.read(buf)
                            if (n < 0) break
                            zos.write(buf, 0, n)
                        }
                    }
                    zos.closeEntry()
                }
            }
            onProgress("Exported ${spec.name} successfully!")
        }
    }

    suspend fun importVm(
        context: Context,
        srcUri: Uri,
        onProgress: (String) -> Unit
    ): Result<VmSpec> = withContext(Dispatchers.IO) {
        runCatching {
            val newId = VmRepository.newId()
            val targetDir = VmRepository.vmDir(context, newId)
            val inp = context.contentResolver.openInputStream(srcUri)
                ?: throw IllegalStateException("Cannot open backup file")
            val buf = ByteArray(65536)
            ZipInputStream(BufferedInputStream(inp, 65536)).use { zis ->
                var entry = zis.nextEntry
                while (entry != null) {
                    if (!entry.isDirectory) {
                        val safeName = entry.name.replace("..", "")
                        val outFile = File(targetDir, safeName)
                        outFile.parentFile?.mkdirs()
                        onProgress("Importing $safeName...")
                        FileOutputStream(outFile).use { fos ->
                            while (true) {
                                val n = zis.read(buf)
                                if (n < 0) break
                                fos.write(buf, 0, n)
                            }
                        }
                    }
                    zis.closeEntry()
                    entry = zis.nextEntry
                }
            }

            val cfgFile = File(targetDir, "vm.json")
            if (!cfgFile.exists()) {
                targetDir.deleteRecursively()
                throw IllegalStateException("Invalid backup: vm.json missing")
            }
            val json = JSONObject(cfgFile.readText())
            val diskRaw = File(targetDir, "disk.raw")
            val diskQcow = File(targetDir, "disk.qcow2")
            val diskFile = if (diskRaw.exists()) diskRaw else diskQcow
            json.put("id", newId)
            json.put("diskPath", diskFile.absolutePath)
            json.put("name", "${json.optString("name", "Imported VM")} (Imported)")
            cfgFile.writeText(json.toString(2))

            VmRepository.listAll(context).firstOrNull { it.id == newId }
                ?: throw IllegalStateException("Failed to load imported VM")
        }
    }
}
