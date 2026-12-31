package com.aioos.app.fastwin11

import android.content.Context
import android.net.Uri
import android.system.Os
import android.system.OsConstants
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

data class EsdEdition(
    val index: String,
    val id: String,
    val name: String,
    val language: String,
    val arch: String,
    val build: String,
    val type: String
)

object PocketNtEngine {

    fun rootfsDir(context: Context): File = File(context.filesDir, "pocketnt_rootfs")
    private fun stagingDir(context: Context): File = File(context.filesDir, "pocketnt_rootfs.importing")

    fun hasBinaries(context: Context): Boolean {
        val nat = File(context.applicationInfo.nativeLibraryDir)
        val pnt = File(nat, "libpocketnt.so")
        val setup = File(nat, "libpntsetup.so")
        return pnt.exists() && pnt.canExecute() && setup.exists() && setup.canExecute()
    }

    fun is4kPageSize(): Boolean = Os.sysconf(OsConstants._SC_PAGESIZE) == 4096L

    fun isInstalled(context: Context): Boolean =
        File(rootfsDir(context), "Windows/System32/ntdll.dll").isFile

    suspend fun listEditions(context: Context, esdUri: Uri): Result<List<EsdEdition>> =
        withContext(Dispatchers.IO) {
            runCatching {
                val lines = runSetupTool(context, esdUri, listOf("list", "-")) { }
                lines.mapNotNull { line ->
                    val f = line.split("\t")
                    if (f.size >= 7) {
                        EsdEdition(
                            index = f[0],
                            id = f[1],
                            name = f[2],
                            language = f[3],
                            arch = f[4],
                            build = f[5],
                            type = f[6]
                        )
                    } else null
                }
            }
        }

    suspend fun installEsd(
        context: Context,
        esdUri: Uri,
        editionIndex: String,
        onProgress: (Float, String) -> Unit,
        onLog: (String) -> Unit
    ): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val tmp = stagingDir(context)
            tmp.deleteRecursively()
            tmp.mkdirs()

            var totalBytes = 0L
            runSetupTool(
                context,
                esdUri,
                listOf("install", "-", editionIndex, tmp.absolutePath, "--edge")
            ) { line ->
                when {
                    line.startsWith("total ") -> {
                        totalBytes = line.substring(6).trim().toLongOrNull() ?: 0L
                    }
                    line.startsWith("done ") && totalBytes > 0L -> {
                        val done = line.substring(5).trim().toLongOrNull() ?: 0L
                        val pct = (done.toDouble() / totalBytes.toDouble()).toFloat().coerceIn(0f, 1f)
                        onProgress(pct, "${done / (1024 * 1024)} / ${totalBytes / (1024 * 1024)} MB")
                    }
                    else -> onLog(line)
                }
            }

            if (!File(tmp, "Windows/System32/ntdll.dll").isFile) {
                error("Extraction completed but Windows/System32/ntdll.dll is missing.")
            }

            val target = rootfsDir(context)
            target.deleteRecursively()
            if (!tmp.renameTo(target)) {
                error("Failed to move extracted rootfs into place.")
            }
            syncGuestAssets(context)
            Unit
        }
    }

    fun syncGuestAssets(context: Context) {
        val root = rootfsDir(context)
        val mappings = listOf(
            "pntshell.exe" to "System32/pntshell.exe",
            "pntd3d.dll" to "System32/pntd3d.dll",
            "pntaudio.dll" to "System32/pntaudio.dll",
            "pntd3d64.dll" to "System32/pntd3d64.dll",
            "pntaudio64.dll" to "System32/pntaudio64.dll",
            "pntsxs.dll" to "System32/pntsxs.dll",
            "pntsxs64.dll" to "System32/pntsxs64.dll",
            "pntui.dll" to "System32/pntui.dll",
            "pntui64.dll" to "System32/pntui64.dll",
            "pntgl.dll" to "System32/pntgl.dll",
            "pntgl64.dll" to "System32/pntgl64.dll",
            "pntvk.dll" to "System32/pntvk.dll",
            "pntvk64.dll" to "System32/pntvk64.dll",
            "pntvk.json" to "System32/pntvk.json",
            "pntshell.exe" to "SysWOW64/pntshell.exe",
            "pntd3d32.dll" to "SysWOW64/pntd3d.dll",
            "pntaudio32.dll" to "SysWOW64/pntaudio.dll",
            "pntsxs32.dll" to "SysWOW64/pntsxs.dll",
            "pntui32.dll" to "SysWOW64/pntui.dll",
            "pntgl32.dll" to "SysWOW64/pntgl.dll"
        )
        for ((assetName, destRel) in mappings) {
            val dest = File(root, "Windows/$destRel")
            if (dest.parentFile?.isDirectory != true) continue
            runCatching {
                context.assets.open("pocketnt/$assetName").use { input ->
                    dest.outputStream().use { output -> input.copyTo(output) }
                }
            }
        }
    }

    fun deleteRootfs(context: Context) {
        rootfsDir(context).deleteRecursively()
        stagingDir(context).deleteRecursively()
    }

    private fun runSetupTool(
        context: Context,
        esdUri: Uri,
        args: List<String>,
        onLine: (String) -> Unit
    ): List<String> {
        val bin = File(context.applicationInfo.nativeLibraryDir, "libpntsetup.so")
        if (!bin.exists() || !bin.canExecute()) {
            throw IOException("libpntsetup.so not found in nativeLibraryDir")
        }
        val pfd = context.contentResolver.openFileDescriptor(esdUri, "r")
            ?: throw IOException("Cannot open .esd file")

        pfd.use { descriptor ->
            val cmd = listOf(bin.absolutePath) + args
            val proc: Process
            synchronized(PocketNtEngine::class.java) {
                Os.dup2(descriptor.fileDescriptor, 0)
                try {
                    proc = ProcessBuilder(cmd)
                        .redirectInput(ProcessBuilder.Redirect.INHERIT)
                        .redirectErrorStream(true)
                        .start()
                } finally {
                    val devNull = Os.open("/dev/null", OsConstants.O_RDONLY, 0)
                    Os.dup2(devNull, 0)
                    Os.close(devNull)
                }
            }

            val output = mutableListOf<String>()
            var errMsg: String? = null
            proc.inputStream.bufferedReader().useLines { lines ->
                lines.forEach { line ->
                    if (line.startsWith("error ")) {
                        errMsg = line.substring(6)
                    } else {
                        onLine(line)
                        output.add(line)
                    }
                }
            }
            val code = proc.waitFor()
            if (errMsg != null) throw IOException(errMsg)
            if (code != 0) throw IOException("libpntsetup.so exited with code $code")
            return output
        }
    }
}
