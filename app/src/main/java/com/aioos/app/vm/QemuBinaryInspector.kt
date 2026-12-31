package com.aioos.app.vm

import android.content.Context
import java.io.File

enum class QemuArch(val label: String, val binaryName: String) {
    I386("i386 (Win 95/98/XP)", "libqemu-system-i386.so"),
    X86_64("x86_64 (Win Vista–11)", "libqemu-system-x86_64.so"),
    AARCH64("aarch64 (Win 11 ARM64)", "libqemu-system-aarch64.so")
}

data class BinaryStatus(
    val name: String,
    val path: String,
    val exists: Boolean,
    val executable: Boolean,
    val sizeBytes: Long
)

object QemuBinaryInspector {

    fun inspectAll(context: Context): List<BinaryStatus> {
        val nativeDir = File(context.applicationInfo.nativeLibraryDir)
        val targets = listOf(
            "libqemu-system-i386.so",
            "libqemu-system-x86_64.so",
            "libqemu-system-aarch64.so",
            "libqemu-img.so"
        )
        return targets.map { name ->
            val f = File(nativeDir, name)
            BinaryStatus(
                name = name,
                path = f.absolutePath,
                exists = f.exists(),
                executable = f.canExecute(),
                sizeBytes = if (f.exists()) f.length() else 0L
            )
        }
    }

    fun resolveBinary(context: Context, arch: QemuArch): File {
        return File(context.applicationInfo.nativeLibraryDir, arch.binaryName)
    }

    fun isKvmAvailable(): Boolean {
        val kvm = File("/dev/kvm")
        return kvm.exists() && kvm.canRead() && kvm.canWrite()
    }

    fun extractBiosAssets(context: Context): File {
        val biosDir = File(context.filesDir, "qemu-bios")
        extractAssetDir(context, "qemu-bios", biosDir)
        return biosDir
    }

    private fun extractAssetDir(context: Context, assetPath: String, targetDir: File) {
        if (!targetDir.exists()) {
            targetDir.mkdirs()
        }
        val entries = context.assets.list(assetPath) ?: return
        for (entry in entries) {
            val childAsset = "$assetPath/$entry"
            val subEntries = context.assets.list(childAsset)
            if (!subEntries.isNullOrEmpty()) {
                extractAssetDir(context, childAsset, File(targetDir, entry))
            } else {
                val outFile = File(targetDir, entry)
                if (!outFile.exists() || outFile.length() == 0L) {
                    context.assets.open(childAsset).use { input ->
                        outFile.outputStream().use { output ->
                            input.copyTo(output)
                        }
                    }
                }
            }
        }
    }
}
