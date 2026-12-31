package com.aioos.app.vm

data class LinuxIsoEntry(
    val id: String,
    val name: String,
    val version: String,
    val profileId: String,
    val url: String,
    val fileName: String,
    val approxSizeLabel: String
)

object LinuxIsoCatalog {
    val entries: List<LinuxIsoEntry> = listOf(
        LinuxIsoEntry(
            id = "alpine",
            name = "Alpine Linux (Ultra Fast)",
            version = "3.21.2 x86_64",
            profileId = "alpine",
            url = "https://dl-cdn.alpinelinux.org/alpine/v3.21/releases/x86_64/alpine-standard-3.21.2-x86_64.iso",
            fileName = "alpine-standard-3.21.2-x86_64.iso",
            approxSizeLabel = "~220 MB"
        ),
        LinuxIsoEntry(
            id = "debian",
            name = "Debian Netinst",
            version = "12.9.0 x86_64",
            profileId = "debian",
            url = "https://cdimage.debian.org/debian-cd/current/amd64/iso-cd/debian-12.9.0-amd64-netinst.iso",
            fileName = "debian-12.9.0-amd64-netinst.iso",
            approxSizeLabel = "~630 MB"
        ),
        LinuxIsoEntry(
            id = "arch",
            name = "Arch Linux",
            version = "Latest x86_64",
            profileId = "arch",
            url = "https://geo.mirror.pkgbuild.com/iso/latest/archlinux-x86_64.iso",
            fileName = "archlinux-x86_64.iso",
            approxSizeLabel = "~1.1 GB"
        ),
        LinuxIsoEntry(
            id = "linux_mint",
            name = "Linux Mint Cinnamon",
            version = "22.1 x86_64",
            profileId = "linux_mint",
            url = "https://mirrors.edge.kernel.org/linuxmint/stable/22.1/linuxmint-22.1-cinnamon-64bit.iso",
            fileName = "linuxmint-22.1-cinnamon-64bit.iso",
            approxSizeLabel = "~2.9 GB"
        ),
        LinuxIsoEntry(
            id = "kali",
            name = "Kali Linux Live",
            version = "2024.4 x86_64",
            profileId = "kali",
            url = "https://cdimage.kali.org/kali-2024.4/kali-linux-2024.4-live-amd64.iso",
            fileName = "kali-linux-2024.4-live-amd64.iso",
            approxSizeLabel = "~4.3 GB"
        ),
        LinuxIsoEntry(
            id = "ubuntu",
            name = "Ubuntu Desktop LTS",
            version = "24.04.2 x86_64",
            profileId = "ubuntu",
            url = "https://releases.ubuntu.com/24.04.2/ubuntu-24.04.2-desktop-amd64.iso",
            fileName = "ubuntu-24.04.2-desktop-amd64.iso",
            approxSizeLabel = "~5.9 GB"
        )
    )
}
