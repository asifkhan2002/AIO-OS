package com.aioos.app.vm

import java.io.File

data class QemuCommandOptions(
    val binaryPath: String,
    val biosDirPath: String,
    val socketPath: String,
    val monitorPath: String,
    val audioFifoPath: String,
    val useAudioFifo: Boolean,
    val isoPath: String?,
    val floppyPath: String?,
    val tpmSocketPath: String?,
    val kvmAvailable: Boolean,
    val tcgTbSizeMb: Int,
    val freeRamMb: Int,
    val diskParentDirPath: String
)

object QemuCommandBuilder {

    fun build(cfg: VmLaunchConfig, opts: QemuCommandOptions): List<String> = buildList {
        val isTurboInstall = cfg.turboInstallMode && cfg.bootTarget == BootTarget.INSTALLER_ISO

        add(opts.binaryPath)
        add("-L"); add(opts.biosDirPath)
        add("-m"); add(cfg.ramMb.toString())

        if (isTurboInstall && cfg.ramMb <= 4096 && opts.freeRamMb > cfg.ramMb + 1024) {
            add("-mem-prealloc")
        }

        val cores = cfg.cpuCores.coerceIn(1, 8)
        add("-smp"); add("$cores,sockets=1,cores=$cores,threads=1")
        add("-rtc"); add("base=localtime")

        // Multi-threaded TCG with configurable translation block cache (256/512/1024 MB)
        if (opts.kvmAvailable) {
            add("-accel"); add("kvm")
        } else {
            val tbSize = opts.tcgTbSizeMb.takeIf { it in listOf(256, 512, 1024) } ?: 512
            add("-accel"); add("tcg,thread=multi,tb-size=$tbSize")
        }

        if (cfg.arch == QemuArch.AARCH64) {
            add("-M"); add("virt")
            add("-cpu"); add("cortex-a72")
            add("-device"); add("ramfb")
            if (cfg.firmware == FirmwareType.UEFI) {
                val codeFd = File(opts.biosDirPath, "edk2-aarch64-code.fd")
                if (codeFd.exists()) {
                    add("-drive"); add("if=pflash,format=raw,readonly=on,file=${codeFd.absolutePath}")
                }
            }
        } else {
            val effectiveCpu = when {
                cfg.arch == QemuArch.X86_64 && cfg.cpuModel == "qemu64" ->
                    "qemu64,+ssse3,+sse4.1,+sse4.2,+popcnt,+aes"
                cfg.arch == QemuArch.I386 && cfg.cpuModel == "qemu32" ->
                    "core2duo"
                else -> cfg.cpuModel
            }
            add("-M"); add(cfg.machineType)
            add("-cpu"); add(effectiveCpu)

            val resW: Int
            val resH: Int
            if (isTurboInstall) {
                resW = 800
                resH = 600
            } else {
                resW = cfg.resolution.width
                resH = cfg.resolution.height
            }

            if (cfg.vgaDevice == "virtio") {
                add("-device"); add("virtio-vga,edid=on,xres=$resW,yres=$resH")
            } else if (cfg.vgaDevice == "std") {
                if (isTurboInstall || cfg.resolution != DisplayResolution.AUTO) {
                    val vramMb = if (isTurboInstall) 16 else 32
                    add("-device"); add("VGA,vgamem_mb=$vramMb,edid=on,xres=$resW,yres=$resH")
                } else {
                    add("-vga"); add("std")
                }
            } else {
                add("-vga"); add(cfg.vgaDevice)
            }

            if (cfg.firmware == FirmwareType.UEFI) {
                val codeFd = File(opts.biosDirPath, "edk2-x86_64-code.fd")
                val varsTemplate = File(opts.biosDirPath, "edk2-i386-vars.fd")
                if (codeFd.exists() && varsTemplate.exists()) {
                    val vmVars = File(opts.diskParentDirPath, "ovmf_vars.fd")
                    if (!vmVars.exists()) varsTemplate.copyTo(vmVars)
                    add("-drive"); add("if=pflash,format=raw,readonly=on,file=${codeFd.absolutePath}")
                    add("-drive"); add("if=pflash,format=raw,file=${vmVars.absolutePath}")
                }
            }
        }

        if (cfg.requiresTpm && opts.tpmSocketPath != null) {
            add("-chardev"); add("socket,id=chrtpm,path=${opts.tpmSocketPath}")
            add("-tpmdev"); add("emulator,id=tpm0,chardev=chrtpm")
            add("-device"); add(if (cfg.arch == QemuArch.AARCH64) "tpm-tis-device,tpmdev=tpm0" else "tpm-tis,tpmdev=tpm0")
        }

        val useAhci = cfg.arch != QemuArch.AARCH64 &&
            (cfg.diskInterface == DiskInterface.SATA || cfg.machineType == "q35")
        if (useAhci) {
            add("-device"); add("ahci,id=ahci0")
        }

        // High-speed disk I/O pipeline: cache=unsafe during Turbo Install, cache=writeback after
        val diskCache = if (isTurboInstall) "unsafe" else "writeback"
        val diskFmt = cfg.diskFormat.qemuFormat
        val diskPath = cfg.diskPath
        if (!diskPath.isNullOrEmpty() && File(diskPath).exists()) {
            when {
                cfg.diskInterface == DiskInterface.VIRTIO -> {
                    add("-drive"); add("file=$diskPath,format=$diskFmt,if=virtio,cache=$diskCache,aio=threads,discard=unmap")
                }
                useAhci -> {
                    add("-drive"); add("id=disk0,file=$diskPath,format=$diskFmt,if=none,cache=$diskCache,aio=threads,discard=unmap")
                    add("-device"); add("ide-hd,drive=disk0,bus=ahci0.0")
                }
                else -> {
                    add("-drive"); add("file=$diskPath,format=$diskFmt,if=ide,index=0,media=disk,cache=$diskCache,aio=threads,discard=unmap")
                }
            }
        }

        if (opts.isoPath != null) {
            if (useAhci) {
                add("-drive"); add("id=cd0,file=${opts.isoPath},media=cdrom,readonly=on,if=none")
                add("-device"); add("ide-cd,drive=cd0,bus=ahci0.1")
            } else {
                add("-drive"); add("file=${opts.isoPath},media=cdrom,readonly=on,if=ide,index=2")
            }
        }

        if (opts.floppyPath != null) {
            add("-drive"); add("file=${opts.floppyPath},format=raw,if=floppy,index=0,readonly=on")
        }

        if (cfg.arch != QemuArch.AARCH64) {
            val bootOrder = when {
                opts.floppyPath != null && cfg.bootTarget == BootTarget.INSTALLER_ISO -> "order=adc"
                opts.isoPath != null && cfg.bootTarget == BootTarget.INSTALLER_ISO -> "order=dc"
                else -> "order=cd"
            }
            add("-boot"); add("$bootOrder,menu=off,splash-time=0")
        }

        if (!cfg.loadSnapshot.isNullOrBlank()) {
            add("-loadvm"); add(cfg.loadSnapshot)
        }

        // Skip USB tablet overhead during Turbo Install Mode (PS/2 pointer still works)
        if (!isTurboInstall && cfg.arch != QemuArch.AARCH64 && cfg.profileId !in listOf("win95", "win98")) {
            add("-usb")
            add("-device"); add("usb-tablet")
        }

        // Disconnect virtual NIC during offline Turbo Install to skip Windows OOBE network stalls
        val nicDev = if (isTurboInstall && cfg.disableNetDuringInstall) null else cfg.nic.qemuDevice
        if (nicDev != null) {
            add("-netdev"); add("user,id=net0")
            if (cfg.arch == QemuArch.AARCH64 && nicDev != "virtio-net-pci") {
                add("-device"); add("virtio-net-pci,netdev=net0")
            } else {
                add("-device"); add("$nicDev,netdev=net0")
            }
        } else {
            add("-nic"); add("none")
        }

        // Disable audio overhead during Turbo Install Mode
        if (!isTurboInstall && opts.useAudioFifo && cfg.arch != QemuArch.AARCH64) {
            add("-audiodev"); add("wav,id=snd0,path=${opts.audioFifoPath}")
            addAll(cfg.audio.qemuArgs)
        } else {
            add("-audiodev"); add("none,id=snd0")
        }

        add("-monitor"); add("unix:${opts.monitorPath},server,nowait")
        add("-display"); add("vnc=unix:${opts.socketPath}")
    }
}
