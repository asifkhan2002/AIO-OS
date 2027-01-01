package com.aioos.app.vm

import android.app.ActivityManager
import android.content.Context
import android.os.StatFs

data class DeviceHardwareInfo(
    val totalRamMb: Int,
    val availableRamMb: Int,
    val freeStorageGb: Double,
    val cpuCores: Int
)

object DeviceSpecs {
    fun inspect(context: Context): DeviceHardwareInfo {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val mi = ActivityManager.MemoryInfo()
        am.getMemoryInfo(mi)
        val totalMb = (mi.totalMem / (1024L * 1024L)).toInt()
        val availMb = (mi.availMem / (1024L * 1024L)).toInt()

        val stat = StatFs(context.filesDir.absolutePath)
        val freeBytes = stat.availableBlocksLong * stat.blockSizeLong
        val freeGb = freeBytes.toDouble() / (1024.0 * 1024.0 * 1024.0)

        val cores = Runtime.getRuntime().availableProcessors().coerceAtLeast(1)
        return DeviceHardwareInfo(totalMb, availMb, freeGb, cores)
    }

    fun safeRamForProfile(profile: WindowsOsProfile, hw: DeviceHardwareInfo): Int {
        // Never recommend more than 50% of total RAM or (availRam - 512MB)
        val maxSafe = minOf(hw.totalRamMb / 2, (hw.availableRamMb - 512).coerceAtLeast(128))
        return profile.defaultRamMb.coerceAtMost(maxSafe).coerceAtLeast(64)
    }

    fun turboInstallRamMb(hw: DeviceHardwareInfo): Int {
        val target = (hw.availableRamMb * 0.65).toInt()
        val snapped = (target / 512) * 512
        return snapped.coerceIn(1024, 8192).coerceAtMost((hw.totalRamMb * 0.70).toInt().coerceAtLeast(1024))
    }
}
