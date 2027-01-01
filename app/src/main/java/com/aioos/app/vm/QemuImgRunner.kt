package com.aioos.app.vm

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

data class QemuImgResult(val success: Boolean, val output: String)

object QemuImgRunner {

    private fun resolveQemuImg(context: Context): File =
        File(context.applicationInfo.nativeLibraryDir, "libqemu-img.so")

    suspend fun createQcow2(context: Context, diskFile: File, sizeGb: Int): QemuImgResult =
        runQemuImg(
            context,
            listOf("create", "-f", "qcow2", "-o", "preallocation=metadata", diskFile.absolutePath, "${sizeGb}G")
        )

    suspend fun createRaw(context: Context, diskFile: File, sizeGb: Int): QemuImgResult =
        runQemuImg(
            context,
            listOf("create", "-f", "raw", diskFile.absolutePath, "${sizeGb}G")
        )

    suspend fun convertToQcow2(context: Context, srcFile: File, dstQcow2: File): QemuImgResult =
        runQemuImg(context, listOf("convert", "-O", "qcow2", srcFile.absolutePath, dstQcow2.absolutePath))

    suspend fun listSnapshots(context: Context, diskFile: File): QemuImgResult =
        runQemuImg(context, listOf("snapshot", "-l", diskFile.absolutePath))

    suspend fun createSnapshot(context: Context, diskFile: File, name: String): QemuImgResult =
        runQemuImg(context, listOf("snapshot", "-c", name, diskFile.absolutePath))

    suspend fun applySnapshot(context: Context, diskFile: File, name: String): QemuImgResult =
        runQemuImg(context, listOf("snapshot", "-a", name, diskFile.absolutePath))

    private suspend fun runQemuImg(context: Context, args: List<String>): QemuImgResult =
        withContext(Dispatchers.IO) {
            val bin = resolveQemuImg(context)
            if (!bin.exists() || !bin.canExecute()) {
                return@withContext QemuImgResult(false, "libqemu-img.so missing or not executable")
            }
            try {
                val pb = ProcessBuilder(listOf(bin.absolutePath) + args)
                    .redirectErrorStream(true)
                pb.environment()["LD_LIBRARY_PATH"] = context.applicationInfo.nativeLibraryDir
                val proc = pb.start()
                val out = proc.inputStream.bufferedReader().readText().trim()
                val code = proc.waitFor()
                QemuImgResult(code == 0, out.ifEmpty { "Exit code $code" })
            } catch (t: Throwable) {
                QemuImgResult(false, "${t.javaClass.simpleName}: ${t.message}")
            }
        }
}
