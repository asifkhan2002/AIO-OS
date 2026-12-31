package com.aioos.app.vm

enum class SupportStatus(val label: String) {
    TESTED("Tested"),
    EXPERIMENTAL("Experimental"),
    NOT_WORKING("Not working")
}

enum class FirmwareType(val label: String) {
    BIOS("Legacy BIOS (SeaBIOS)"),
    UEFI("UEFI (OVMF/EDK2)")
}

enum class DiskInterface(val label: String) {
    IDE("IDE"),
    SATA("SATA (AHCI)"),
    VIRTIO("VirtIO")
}

data class WindowsOsProfile(
    val id: String,
    val displayName: String,
    val arch: QemuArch,
    val machineType: String,
    val cpuModel: String,
    val defaultRamMb: Int,
    val minRamMb: Int,
    val defaultDiskGb: Int,
    val diskInterface: DiskInterface,
    val nic: NicModel,
    val audio: AudioDevice,
    val vgaDevice: String,
    val firmware: FirmwareType,
    val requiresBootFloppyHint: Boolean = false,
    val requiresTpm: Boolean = false,
    val supportStatus: SupportStatus = SupportStatus.EXPERIMENTAL
)

object WindowsProfiles {
    val all: List<WindowsOsProfile> = listOf(
        WindowsOsProfile(
            id = "win95",
            displayName = "Windows 95",
            arch = QemuArch.I386,
            machineType = "pc",
            cpuModel = "pentium",
            defaultRamMb = 64,
            minRamMb = 32,
            defaultDiskGb = 2,
            diskInterface = DiskInterface.IDE,
            nic = NicModel.NE2K_PCI,
            audio = AudioDevice.SB16,
            vgaDevice = "cirrus",
            firmware = FirmwareType.BIOS,
            requiresBootFloppyHint = true
        ),
        WindowsOsProfile(
            id = "win98",
            displayName = "Windows 98",
            arch = QemuArch.I386,
            machineType = "pc",
            cpuModel = "pentium2",
            defaultRamMb = 128,
            minRamMb = 64,
            defaultDiskGb = 4,
            diskInterface = DiskInterface.IDE,
            nic = NicModel.NE2K_PCI,
            audio = AudioDevice.SB16,
            vgaDevice = "std",
            firmware = FirmwareType.BIOS
        ),
        WindowsOsProfile(
            id = "winxp",
            displayName = "Windows XP",
            arch = QemuArch.I386,
            machineType = "pc",
            cpuModel = "pentium3",
            defaultRamMb = 512,
            minRamMb = 256,
            defaultDiskGb = 10,
            diskInterface = DiskInterface.IDE,
            nic = NicModel.RTL8139,
            audio = AudioDevice.AC97,
            vgaDevice = "std",
            firmware = FirmwareType.BIOS
        ),
        WindowsOsProfile(
            id = "winvista",
            displayName = "Windows Vista",
            arch = QemuArch.X86_64,
            machineType = "pc",
            cpuModel = "qemu64",
            defaultRamMb = 2048,
            minRamMb = 1024,
            defaultDiskGb = 25,
            diskInterface = DiskInterface.IDE,
            nic = NicModel.E1000,
            audio = AudioDevice.HDA,
            vgaDevice = "std",
            firmware = FirmwareType.BIOS
        ),
        WindowsOsProfile(
            id = "win7",
            displayName = "Windows 7",
            arch = QemuArch.X86_64,
            machineType = "pc",
            cpuModel = "qemu64",
            defaultRamMb = 2048,
            minRamMb = 1024,
            defaultDiskGb = 32,
            diskInterface = DiskInterface.SATA,
            nic = NicModel.E1000,
            audio = AudioDevice.HDA,
            vgaDevice = "std",
            firmware = FirmwareType.BIOS
        ),
        WindowsOsProfile(
            id = "win8",
            displayName = "Windows 8",
            arch = QemuArch.X86_64,
            machineType = "q35",
            cpuModel = "qemu64,+ssse3,+sse4.1,+sse4.2,+popcnt",
            defaultRamMb = 2048,
            minRamMb = 1024,
            defaultDiskGb = 32,
            diskInterface = DiskInterface.SATA,
            nic = NicModel.E1000,
            audio = AudioDevice.HDA,
            vgaDevice = "std",
            firmware = FirmwareType.BIOS
        ),
        WindowsOsProfile(
            id = "win81",
            displayName = "Windows 8.1",
            arch = QemuArch.X86_64,
            machineType = "q35",
            cpuModel = "qemu64,+ssse3,+sse4.1,+sse4.2,+popcnt",
            defaultRamMb = 2048,
            minRamMb = 1024,
            defaultDiskGb = 32,
            diskInterface = DiskInterface.SATA,
            nic = NicModel.E1000,
            audio = AudioDevice.HDA,
            vgaDevice = "std",
            firmware = FirmwareType.BIOS
        ),
        WindowsOsProfile(
            id = "win10",
            displayName = "Windows 10",
            arch = QemuArch.X86_64,
            machineType = "q35",
            cpuModel = "qemu64,+ssse3,+sse4.1,+sse4.2,+popcnt",
            defaultRamMb = 3072,
            minRamMb = 2048,
            defaultDiskGb = 40,
            diskInterface = DiskInterface.SATA,
            nic = NicModel.E1000,
            audio = AudioDevice.NONE,
            vgaDevice = "std",
            firmware = FirmwareType.BIOS
        ),
        WindowsOsProfile(
            id = "win11",
            displayName = "Windows 11",
            arch = QemuArch.X86_64,
            machineType = "q35",
            cpuModel = "qemu64,+ssse3,+sse4.1,+sse4.2,+popcnt",
            defaultRamMb = 4096,
            minRamMb = 4096,
            defaultDiskGb = 64,
            diskInterface = DiskInterface.SATA,
            nic = NicModel.E1000,
            audio = AudioDevice.NONE,
            vgaDevice = "std",
            firmware = FirmwareType.UEFI,
            requiresTpm = true
        )
    )

    fun byId(id: String): WindowsOsProfile = all.find { it.id == id } ?: all[1] // win98 fallback
}
