package com.aioos.app.vm

enum class NicModel(val label: String, val qemuDevice: String?) {
    E1000("Intel e1000 (XP–11)", "e1000"),
    RTL8139("Realtek rtl8139 (98/XP)", "rtl8139"),
    NE2K_PCI("NE2000 PCI (95/98)", "ne2k_pci"),
    VIRTIO_NET("VirtIO Net (Fast)", "virtio-net-pci"),
    NONE("Disabled (Offline)", null)
}

enum class AudioDevice(val label: String, val qemuArgs: List<String>) {
    AC97("AC97 (XP–10)", listOf("-device", "AC97,audiodev=snd0")),
    SB16("SoundBlaster 16 (95/98)", listOf("-device", "sb16,audiodev=snd0")),
    HDA("Intel HDA (Vista–11)", listOf("-device", "intel-hda", "-device", "hda-duplex,audiodev=snd0")),
    NONE("Disabled", emptyList())
}

data class VmLaunchConfig(
    val vmId: String? = null,
    val vmName: String = "Quick Boot Test",
    val profileId: String = "win98",
    val arch: QemuArch = QemuArch.I386,
    val machineType: String = "pc",
    val cpuModel: String = "pentium2",
    val cpuCores: Int = 2,
    val nic: NicModel = NicModel.E1000,
    val audio: AudioDevice = AudioDevice.AC97,
    val vgaDevice: String = "std",
    val firmware: FirmwareType = FirmwareType.BIOS,
    val resolution: DisplayResolution = DisplayResolution.AUTO,
    val requiresTpm: Boolean = false,
    val diskInterface: DiskInterface = DiskInterface.IDE,
    val diskPath: String? = null,
    val isoUri: String? = null,
    val floppyUri: String? = null,
    val bootTarget: BootTarget = BootTarget.INSTALLER_ISO,
    val ramMb: Int = 128,
    val loadSnapshot: String? = null,
    val turboInstallMode: Boolean = false,
    val diskFormat: DiskFormat = DiskFormat.QCOW2,
    val cacheIsoLocally: Boolean = true,
    val disableNetDuringInstall: Boolean = true
) {
    companion object {
        fun fromSpec(spec: VmSpec, loadSnapshot: String? = null): VmLaunchConfig = VmLaunchConfig(
            vmId = spec.id,
            vmName = spec.name,
            profileId = spec.profileId,
            arch = spec.arch,
            machineType = spec.machineType,
            cpuModel = spec.cpuModel,
            cpuCores = spec.cpuCores,
            nic = spec.nic,
            audio = spec.audio,
            vgaDevice = spec.vgaDevice,
            firmware = spec.firmware,
            resolution = spec.resolution,
            requiresTpm = WindowsProfiles.byId(spec.profileId).requiresTpm,
            diskInterface = spec.diskInterface,
            diskPath = spec.diskPath,
            isoUri = spec.isoUri,
            floppyUri = spec.floppyUri,
            bootTarget = spec.bootTarget,
            ramMb = spec.ramMb,
            loadSnapshot = loadSnapshot,
            turboInstallMode = spec.turboInstallMode,
            diskFormat = spec.diskFormat,
            cacheIsoLocally = spec.cacheIsoLocally,
            disableNetDuringInstall = spec.disableNetDuringInstall
        )
    }
}
