package com.aioos.app.vm

data class LinuxIsoEntry(
    val id: String,
    val name: String,
    val version: String,
    val profileId: String,
    val url: String,
    val fileName: String,
    val approxSizeLabel: String,
    val isWindows: Boolean = false,
    val directoryUrl: String? = null,
    val filePattern: String? = null
)

object LinuxIsoCatalog {
    val entries: List<LinuxIsoEntry> = listOf(
        LinuxIsoEntry(
            id = "alpine",
            name = "Alpine Linux (Ultra Fast)",
            version = "Latest Stable x86_64",
            profileId = "alpine",
            url = "https://dl-cdn.alpinelinux.org/alpine/latest-stable/releases/x86_64/",
            fileName = "alpine-standard-latest-x86_64.iso",
            approxSizeLabel = "~220 MB",
            directoryUrl = "https://dl-cdn.alpinelinux.org/alpine/latest-stable/releases/x86_64/",
            filePattern = "alpine-standard-[0-9.]+-x86_64\\.iso"
        ),
        LinuxIsoEntry(
            id = "debian",
            name = "Debian Netinst",
            version = "Current x86_64",
            profileId = "debian",
            url = "https://cdimage.debian.org/debian-cd/current/amd64/iso-cd/",
            fileName = "debian-current-amd64-netinst.iso",
            approxSizeLabel = "~650 MB",
            directoryUrl = "https://cdimage.debian.org/debian-cd/current/amd64/iso-cd/",
            filePattern = "debian-[0-9.]+-amd64-netinst\\.iso"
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
            version = "Current x86_64",
            profileId = "kali",
            url = "https://cdimage.kali.org/current/",
            fileName = "kali-linux-current-live-amd64.iso",
            approxSizeLabel = "~4.5 GB",
            directoryUrl = "https://cdimage.kali.org/current/",
            filePattern = "kali-linux-[0-9.]+-live-amd64\\.iso"
        ),
        LinuxIsoEntry(
            id = "ubuntu",
            name = "Ubuntu Desktop LTS",
            version = "24.04 LTS x86_64",
            profileId = "ubuntu",
            url = "https://releases.ubuntu.com/24.04/",
            fileName = "ubuntu-24.04-desktop-amd64.iso",
            approxSizeLabel = "~5.9 GB",
            directoryUrl = "https://releases.ubuntu.com/24.04/",
            filePattern = "ubuntu-24\\.04[0-9.]*-desktop-amd64\\.iso"
        ),
        LinuxIsoEntry(
            id = "fedora",
            name = "Fedora Workstation",
            version = "Latest x86_64",
            profileId = "fedora",
            url = "https://dl.fedoraproject.org/pub/fedora/linux/releases/45/Workstation/x86_64/iso/",
            fileName = "Fedora-Workstation-Live-x86_64-45.iso",
            approxSizeLabel = "~2.5 GB",
            directoryUrl = "https://dl.fedoraproject.org/pub/fedora/linux/releases/45/Workstation/x86_64/iso/",
            filePattern = "Fedora-Workstation-Live-x86_64-[0-9.-]+\\.iso"
        ),
        LinuxIsoEntry(
            id = "rhel_alma",
            name = "Red Hat Compatible (AlmaLinux 9)",
            version = "9 Live XFCE x86_64",
            profileId = "rhel",
            url = "https://repo.almalinux.org/almalinux/9/live/x86_64/AlmaLinux-9-latest-x86_64-Live-XFCE.iso",
            fileName = "AlmaLinux-9-latest-x86_64-Live-XFCE.iso",
            approxSizeLabel = "~2.4 GB"
        ),
        LinuxIsoEntry(
            id = "centos",
            name = "CentOS Stream 9",
            version = "9-Stream Boot x86_64",
            profileId = "centos",
            url = "https://mirror.stream.centos.org/9-stream/BaseOS/x86_64/iso/CentOS-Stream-9-latest-x86_64-boot.iso",
            fileName = "CentOS-Stream-9-latest-x86_64-boot.iso",
            approxSizeLabel = "~1.5 GB"
        ),
        LinuxIsoEntry(
            id = "zorin",
            name = "Zorin OS 18 Core",
            version = "18 Core x86_64",
            profileId = "zorin",
            url = "https://mirror.23m.com/zorinos/isos/18/Zorin-OS-18-Core-64-bit.iso",
            fileName = "Zorin-OS-18-Core-64-bit.iso",
            approxSizeLabel = "~3.6 GB"
        ),
        LinuxIsoEntry(
            id = "opensuse",
            name = "openSUSE Tumbleweed",
            version = "Current Netinst x86_64",
            profileId = "opensuse",
            url = "https://download.opensuse.org/tumbleweed/iso/openSUSE-Tumbleweed-NET-x86_64-Current.iso",
            fileName = "openSUSE-Tumbleweed-NET-x86_64-Current.iso",
            approxSizeLabel = "~310 MB"
        ),
        LinuxIsoEntry(
            id = "win11_eval_x64",
            name = "Windows 11 Enterprise LTSC (Eval)",
            version = "Official Microsoft x64",
            profileId = "win11",
            url = "https://go.microsoft.com/fwlink/?linkid=2272287",
            fileName = "Win11_Enterprise_LTSC_Eval_x64.iso",
            approxSizeLabel = "~5.1 GB",
            isWindows = true
        ),
        LinuxIsoEntry(
            id = "win11_eval_arm64",
            name = "Windows 11 IoT LTSC (Eval ARM64)",
            version = "Official Microsoft ARM64",
            profileId = "win11_arm64",
            url = "https://go.microsoft.com/fwlink/?linkid=2269595&clcid=0x409&culture=en-us&country=us",
            fileName = "Win11_IoT_LTSC_Eval_ARM64.iso",
            approxSizeLabel = "~4.7 GB",
            isWindows = true
        )
    )
}
