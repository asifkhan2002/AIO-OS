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
    val arch: QemuArch = QemuArch.I386,
    val nic: NicModel = NicModel.E1000,
    val audio: AudioDevice = AudioDevice.AC97,
    val ramMb: Int = 128
)
