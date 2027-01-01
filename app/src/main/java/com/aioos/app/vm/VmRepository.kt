package com.aioos.app.vm

import android.content.Context
import org.json.JSONObject
import java.io.File
import java.util.UUID

enum class BootTarget(val label: String) {
    INSTALLER_ISO("Boot from Installer ISO"),
    INSTALLED_DISK("Boot from Virtual Disk")
}

enum class DiskFormat(val label: String, val qemuFormat: String) {
    QCOW2("QCOW2 (Snapshots)", "qcow2"),
    RAW("RAW (Fastest I/O)", "raw")
}

data class VmSpec(
    val id: String,
    val name: String,
    val profileId: String,
    val arch: QemuArch,
    val machineType: String,
    val cpuModel: String,
    val cpuCores: Int,
    val ramMb: Int,
    val diskSizeGb: Int,
    val diskInterface: DiskInterface,
    val nic: NicModel,
    val audio: AudioDevice,
    val vgaDevice: String,
    val firmware: FirmwareType,
    val isoUri: String?,
    val isoName: String?,
    val floppyUri: String?,
    val bootTarget: BootTarget,
    val diskPath: String,
    val createdAtMs: Long,
    val resolution: DisplayResolution = DisplayResolution.AUTO,
    val hasFastSnapshot: Boolean = false,
    val turboInstallMode: Boolean = false,
    val diskFormat: DiskFormat = DiskFormat.QCOW2,
    val cacheIsoLocally: Boolean = true,
    val disableNetDuringInstall: Boolean = true
)

object VmRepository {

    private fun vmsDir(context: Context): File =
        File(context.filesDir, "vms").apply { if (!exists()) mkdirs() }

    fun vmDir(context: Context, id: String): File =
        File(vmsDir(context), id).apply { if (!exists()) mkdirs() }

    fun newId(): String = UUID.randomUUID().toString().take(8)

    fun listAll(context: Context): List<VmSpec> {
        val dir = vmsDir(context)
        return (dir.listFiles() ?: emptyArray())
            .filter { it.isDirectory }
            .mapNotNull { sub ->
                val cfg = File(sub, "vm.json")
                if (cfg.exists()) runCatching { fromJson(JSONObject(cfg.readText())) }.getOrNull() else null
            }
            .sortedByDescending { it.createdAtMs }
    }

    fun save(context: Context, spec: VmSpec) {
        val dir = vmDir(context, spec.id)
        File(dir, "vm.json").writeText(toJson(spec).toString(2))
    }

    fun delete(context: Context, id: String) {
        vmDir(context, id).deleteRecursively()
    }

    private fun toJson(s: VmSpec): JSONObject = JSONObject().apply {
        put("id", s.id)
        put("name", s.name)
        put("profileId", s.profileId)
        put("arch", s.arch.name)
        put("machineType", s.machineType)
        put("cpuModel", s.cpuModel)
        put("cpuCores", s.cpuCores)
        put("ramMb", s.ramMb)
        put("diskSizeGb", s.diskSizeGb)
        put("diskInterface", s.diskInterface.name)
        put("nic", s.nic.name)
        put("audio", s.audio.name)
        put("vgaDevice", s.vgaDevice)
        put("firmware", s.firmware.name)
        put("isoUri", s.isoUri ?: "")
        put("isoName", s.isoName ?: "")
        put("floppyUri", s.floppyUri ?: "")
        put("bootTarget", s.bootTarget.name)
        put("diskPath", s.diskPath)
        put("createdAtMs", s.createdAtMs)
        put("resolution", s.resolution.name)
        put("hasFastSnapshot", s.hasFastSnapshot)
        put("turboInstallMode", s.turboInstallMode)
        put("diskFormat", s.diskFormat.name)
        put("cacheIsoLocally", s.cacheIsoLocally)
        put("disableNetDuringInstall", s.disableNetDuringInstall)
    }

    private fun fromJson(j: JSONObject): VmSpec = VmSpec(
        id = j.getString("id"),
        name = j.getString("name"),
        profileId = j.getString("profileId"),
        arch = QemuArch.valueOf(j.getString("arch")),
        machineType = j.optString("machineType", "pc"),
        cpuModel = j.optString("cpuModel", "qemu64"),
        cpuCores = j.optInt("cpuCores", 2),
        ramMb = j.getInt("ramMb"),
        diskSizeGb = j.getInt("diskSizeGb"),
        diskInterface = runCatching { DiskInterface.valueOf(j.optString("diskInterface", "IDE")) }.getOrDefault(DiskInterface.IDE),
        nic = runCatching { NicModel.valueOf(j.getString("nic")) }.getOrDefault(NicModel.E1000),
        audio = runCatching { AudioDevice.valueOf(j.getString("audio")) }.getOrDefault(AudioDevice.AC97),
        vgaDevice = j.optString("vgaDevice", "std"),
        firmware = runCatching { FirmwareType.valueOf(j.optString("firmware", "BIOS")) }.getOrDefault(FirmwareType.BIOS),
        isoUri = j.optString("isoUri").ifEmpty { null },
        isoName = j.optString("isoName").ifEmpty { null },
        floppyUri = j.optString("floppyUri").ifEmpty { null },
        bootTarget = runCatching { BootTarget.valueOf(j.optString("bootTarget", "INSTALLER_ISO")) }.getOrDefault(BootTarget.INSTALLER_ISO),
        diskPath = j.getString("diskPath"),
        createdAtMs = j.optLong("createdAtMs", 0L),
        resolution = runCatching { DisplayResolution.valueOf(j.optString("resolution", "AUTO")) }.getOrDefault(DisplayResolution.AUTO),
        hasFastSnapshot = j.optBoolean("hasFastSnapshot", false),
        turboInstallMode = j.optBoolean("turboInstallMode", false),
        diskFormat = runCatching { DiskFormat.valueOf(j.optString("diskFormat", "QCOW2")) }.getOrDefault(DiskFormat.QCOW2),
        cacheIsoLocally = j.optBoolean("cacheIsoLocally", true),
        disableNetDuringInstall = j.optBoolean("disableNetDuringInstall", true)
    )
}
