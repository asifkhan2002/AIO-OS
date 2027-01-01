package com.aioos.app.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.net.LocalSocket
import android.net.LocalSocketAddress
import android.net.Uri
import android.os.Build
import android.os.IBinder
import android.os.ParcelFileDescriptor
import com.aioos.app.vm.AudioDevice
import com.aioos.app.vm.BootTarget
import com.aioos.app.vm.DiskInterface
import com.aioos.app.vm.NativeFdHelper
import com.aioos.app.vm.NicModel
import com.aioos.app.vm.QemuArch
import com.aioos.app.vm.QemuAudioPlayer
import com.aioos.app.vm.QemuBinaryInspector
import com.aioos.app.vm.VmLaunchConfig
import com.aioos.app.vm.VncSocketClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.File
import java.io.FileInputStream

object VmSessionBus {
    private val _isRunning = MutableStateFlow(false)
    val isRunning: StateFlow<Boolean> = _isRunning.asStateFlow()

    private val _logs = MutableStateFlow<List<String>>(emptyList())
    val logs: StateFlow<List<String>> = _logs.asStateFlow()

    private val _vncStatus = MutableStateFlow("Idle")
    val vncStatus: StateFlow<String> = _vncStatus.asStateFlow()

    private val _framebuffer = MutableStateFlow<Bitmap?>(null)
    val framebuffer: StateFlow<Bitmap?> = _framebuffer.asStateFlow()

    private val _fbSize = MutableStateFlow(Pair(640, 480))
    val fbSize: StateFlow<Pair<Int, Int>> = _fbSize.asStateFlow()

    private val _isMuted = MutableStateFlow(false)
    val isMuted: StateFlow<Boolean> = _isMuted.asStateFlow()

    private val _activeConfig = MutableStateFlow(VmLaunchConfig())
    val activeConfig: StateFlow<VmLaunchConfig> = _activeConfig.asStateFlow()

    private val _lastError = MutableStateFlow<String?>(null)
    val lastError: StateFlow<String?> = _lastError.asStateFlow()

    private val _snapshotStatus = MutableStateFlow<String?>(null)
    val snapshotStatus: StateFlow<String?> = _snapshotStatus.asStateFlow()

    private val _isPaused = MutableStateFlow(false)
    val isPaused: StateFlow<Boolean> = _isPaused.asStateFlow()

    private val _serverClipboard = MutableStateFlow<String?>(null)
    val serverClipboard: StateFlow<String?> = _serverClipboard.asStateFlow()

    private val _isRemoteMirror = MutableStateFlow(false)
    val isRemoteMirror: StateFlow<Boolean> = _isRemoteMirror.asStateFlow()

    @Volatile
    private var activeVnc: VncSocketClient? = null
    @Volatile
    private var activeAudio: QemuAudioPlayer? = null
    private val inputScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    fun attachClients(vnc: VncSocketClient?, audio: QemuAudioPlayer?) {
        activeVnc = vnc
        activeAudio = audio
        audio?.isMuted = _isMuted.value
    }

    fun setRunning(running: Boolean) { _isRunning.value = running }
    fun setRemoteMirror(remote: Boolean) { _isRemoteMirror.value = remote }
    fun setPaused(paused: Boolean) { _isPaused.value = paused }
    fun setConfig(config: VmLaunchConfig) { _activeConfig.value = config }
    fun setLastError(err: String?) { _lastError.value = err }
    fun setSnapshotStatus(status: String?) { _snapshotStatus.value = status }
    fun appendLog(line: String) { _logs.value = (_logs.value + line).takeLast(350) }
    fun clearLogs() { _logs.value = emptyList() }
    fun updateVncStatus(status: String) { _vncStatus.value = status }
    fun updateFramebuffer(bitmap: Bitmap?) { _framebuffer.value = bitmap }
    fun updateFbSize(size: Pair<Int, Int>) { _fbSize.value = size }
    fun updateServerClipboard(text: String?) { _serverClipboard.value = text }

    fun setMuted(muted: Boolean) {
        _isMuted.value = muted
        activeAudio?.isMuted = muted
    }

    fun sendPointerEvent(x: Int, y: Int, buttonMask: Int) {
        activeVnc?.sendPointerEvent(inputScope, x, y, buttonMask)
    }

    fun sendPointerClick(x: Int, y: Int, buttonMask: Int) {
        activeVnc?.sendPointerClick(inputScope, x, y, buttonMask)
    }

    fun sendKeyEvent(keysym: Int, down: Boolean) {
        activeVnc?.sendKeyEvent(inputScope, keysym, down)
    }

    fun sendKeyTap(keysym: Int) {
        activeVnc?.sendKeyTap(inputScope, keysym)
    }

    fun sendKeyCombo(vararg keysyms: Int) {
        activeVnc?.sendKeyCombo(inputScope, *keysyms)
    }

    fun sendClipboardText(text: String) {
        activeVnc?.sendClientCutText(inputScope, text)
    }

    fun typeText(text: String) {
        activeVnc?.typeText(inputScope, text)
    }
}

class VmForegroundService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val serviceScope = scope
    @Volatile
    private var qemuPid: Int = -1
    private var runnerJob: Job? = null
    private val vncClient = VncSocketClient()
    private val audioPlayer = QemuAudioPlayer()
    private val openPfds = mutableListOf<ParcelFileDescriptor>()

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        VmSessionBus.attachClients(vncClient, audioPlayer)
        serviceScope.launch { vncClient.status.collect { VmSessionBus.updateVncStatus(it) } }
        serviceScope.launch { vncClient.framebuffer.collect { VmSessionBus.updateFramebuffer(it) } }
        serviceScope.launch { vncClient.fbSize.collect { VmSessionBus.updateFbSize(it) } }
        serviceScope.launch { vncClient.serverClipboard.collect { VmSessionBus.updateServerClipboard(it) } }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopVm()
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_POWERDOWN -> {
                sendMonitorCommand("system_powerdown")
                return START_NOT_STICKY
            }
            ACTION_PAUSE_VM -> {
                sendMonitorCommand("stop")
                VmSessionBus.setPaused(true)
                return START_NOT_STICKY
            }
            ACTION_RESUME_VM -> {
                sendMonitorCommand("cont")
                VmSessionBus.setPaused(false)
                return START_NOT_STICKY
            }
            ACTION_SAVE_SNAPSHOT -> {
                saveFastSnapshot("fastboot")
                return START_NOT_STICKY
            }
            ACTION_START_REMOTE -> {
                val name = intent.getStringExtra(EXTRA_VM_NAME)?.takeIf { it.isNotBlank() } ?: "PC Mirror"
                val host = intent.getStringExtra(EXTRA_REMOTE_HOST)?.trim() ?: ""
                val port = intent.getIntExtra(EXTRA_REMOTE_PORT, 5900).coerceIn(1, 65535)
                val password = intent.getStringExtra(EXTRA_REMOTE_PASSWORD)
                if (host.isNotBlank()) {
                    startRemoteMirror(name, host, port, password)
                }
            }
            ACTION_START -> {
                val cfg = VmLaunchConfig(
                    vmId = intent.getStringExtra(EXTRA_VM_ID),
                    vmName = intent.getStringExtra(EXTRA_VM_NAME) ?: "AIO OS VM",
                    profileId = intent.getStringExtra(EXTRA_PROFILE_ID) ?: "win98",
                    arch = runCatching {
                        QemuArch.valueOf(intent.getStringExtra(EXTRA_ARCH) ?: QemuArch.I386.name)
                    }.getOrDefault(QemuArch.I386),
                    machineType = intent.getStringExtra(EXTRA_MACHINE) ?: "pc",
                    cpuModel = intent.getStringExtra(EXTRA_CPU) ?: "pentium2",
                    cpuCores = intent.getIntExtra(EXTRA_CORES, 2).coerceIn(1, 8),
                    nic = runCatching {
                        NicModel.valueOf(intent.getStringExtra(EXTRA_NIC) ?: NicModel.E1000.name)
                    }.getOrDefault(NicModel.E1000),
                    audio = runCatching {
                        AudioDevice.valueOf(intent.getStringExtra(EXTRA_AUDIO) ?: AudioDevice.AC97.name)
                    }.getOrDefault(AudioDevice.AC97),
                    vgaDevice = intent.getStringExtra(EXTRA_VGA) ?: "std",
                    firmware = runCatching {
                        com.aioos.app.vm.FirmwareType.valueOf(
                            intent.getStringExtra(EXTRA_FIRMWARE) ?: com.aioos.app.vm.FirmwareType.BIOS.name
                        )
                    }.getOrDefault(com.aioos.app.vm.FirmwareType.BIOS),
                    resolution = runCatching {
                        com.aioos.app.vm.DisplayResolution.valueOf(
                            intent.getStringExtra(EXTRA_RESOLUTION) ?: com.aioos.app.vm.DisplayResolution.AUTO.name
                        )
                    }.getOrDefault(com.aioos.app.vm.DisplayResolution.AUTO),
                    requiresTpm = intent.getBooleanExtra(EXTRA_REQUIRES_TPM, false),
                    diskInterface = runCatching {
                        DiskInterface.valueOf(intent.getStringExtra(EXTRA_DISK_IF) ?: DiskInterface.IDE.name)
                    }.getOrDefault(DiskInterface.IDE),
                    diskPath = intent.getStringExtra(EXTRA_DISK_PATH),
                    isoUri = intent.getStringExtra(EXTRA_ISO_URI),
                    floppyUri = intent.getStringExtra(EXTRA_FLOPPY_URI),
                    bootTarget = runCatching {
                        BootTarget.valueOf(intent.getStringExtra(EXTRA_BOOT_TARGET) ?: BootTarget.INSTALLER_ISO.name)
                    }.getOrDefault(BootTarget.INSTALLER_ISO),
                    ramMb = intent.getIntExtra(EXTRA_RAM_MB, 128).coerceIn(32, 8192),
                    loadSnapshot = intent.getStringExtra(EXTRA_LOAD_SNAPSHOT)
                )
                VmSessionBus.setRemoteMirror(false)
                VmSessionBus.setSnapshotStatus(null)
                VmSessionBus.setPaused(false)
                VmSessionBus.setConfig(cfg)
                startForegroundCompat("${cfg.vmName} (${cfg.arch.name})")
                startQemu(cfg)
            }
        }
        return START_NOT_STICKY
    }

    private fun startForegroundCompat(text: String) {
        val notification = Notification.Builder(this, CHANNEL_ID)
            .setContentTitle("AIO OS Virtual Machine")
            .setContentText(text)
            .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
            .setOngoing(true)
            .build()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun openSafFdForQemu(
        uriString: String?,
        label: String,
        keepFds: MutableList<Int>
    ): String? {
        if (uriString.isNullOrEmpty()) return null
        return try {
            val uri = Uri.parse(uriString)
            val pfd = if (uri.scheme == "file" && !uri.path.isNullOrBlank()) {
                ParcelFileDescriptor.open(File(uri.path!!), ParcelFileDescriptor.MODE_READ_ONLY)
            } else {
                contentResolver.openFileDescriptor(uri, "r")
            } ?: return null
            openPfds.add(pfd)
            val fd = pfd.fd
            keepFds.add(fd)
            VmSessionBus.appendLog("Opened $label fd=$fd")
            "/proc/self/fd/$fd"
        } catch (t: Throwable) {
            VmSessionBus.appendLog("ERROR opening $label: ${t.message}")
            null
        }
    }

    private fun startQemu(cfg: VmLaunchConfig) {
        if (runnerJob?.isActive == true) {
            VmSessionBus.appendLog("VM is already running.")
            return
        }

        VmSessionBus.clearLogs()
        VmSessionBus.setRunning(true)

        runnerJob = serviceScope.launch {
            var audioJob: Job? = null
            var stdoutPfd: ParcelFileDescriptor? = null
            try {
                val binary = QemuBinaryInspector.resolveBinary(this@VmForegroundService, cfg.arch)
                VmSessionBus.appendLog("Resolved binary: ${binary.absolutePath}")

                if (!binary.exists() || !binary.canExecute()) {
                    VmSessionBus.appendLog("ERROR: ${binary.name} missing or not executable.")
                    VmSessionBus.setRunning(false)
                    stopSelf()
                    return@launch
                }

                val biosDir = QemuBinaryInspector.extractBiosAssets(this@VmForegroundService)
                val socketFile = File(cacheDir, "aio_vnc.sock")
                if (socketFile.exists()) socketFile.delete()
                val monitorFile = File(cacheDir, "aio_mon.sock")
                if (monitorFile.exists()) monitorFile.delete()

                val audioFifo = File(cacheDir, "qemu_audio.wav")
                val useAudioFifo = cfg.audio != AudioDevice.NONE &&
                    audioPlayer.createFifo(audioFifo) { msg -> VmSessionBus.appendLog(msg) }

                if (useAudioFifo) {
                    audioJob = launch {
                        audioPlayer.streamFromFifo(audioFifo) { msg ->
                            VmSessionBus.appendLog(msg)
                        }
                    }
                }

                val keepFds = mutableListOf<Int>()
                val isoPath = openSafFdForQemu(cfg.isoUri, "ISO", keepFds)
                val floppyPath = openSafFdForQemu(cfg.floppyUri, "Floppy", keepFds)

                val useAhci = cfg.arch != QemuArch.AARCH64 &&
                    (cfg.diskInterface == DiskInterface.SATA || cfg.machineType == "q35")

                val args = buildList {
                    add(binary.absolutePath)
                    add("-L"); add(biosDir.absolutePath)
                    add("-m"); add(cfg.ramMb.toString())
                    add("-smp"); add(cfg.cpuCores.toString())
                    add("-rtc"); add("base=localtime")

                    // Acceleration: use KVM only if /dev/kvm is really accessible, otherwise multi-threaded TCG with up to 1GB JIT cache
                    if (QemuBinaryInspector.isKvmAvailable()) {
                        add("-accel"); add("kvm")
                    } else {
                        val tbSize = when {
                            cfg.ramMb >= 3072 -> 1024
                            cfg.ramMb >= 2048 -> 512
                            else -> 256
                        }
                        add("-accel"); add("tcg,thread=multi,tb-size=$tbSize")
                    }

                    if (cfg.arch == QemuArch.AARCH64) {
                        add("-M"); add("virt")
                        add("-cpu"); add("cortex-a72")
                        add("-device"); add("ramfb")
                        if (cfg.firmware == com.aioos.app.vm.FirmwareType.UEFI) {
                            val codeFd = File(biosDir, "edk2-aarch64-code.fd")
                            if (codeFd.exists()) {
                                add("-drive"); add("if=pflash,format=raw,readonly=on,file=${codeFd.absolutePath}")
                            } else {
                                VmSessionBus.appendLog("WARNING: edk2-aarch64-code.fd not found in qemu-bios.")
                            }
                        }
                    } else {
                        val effectiveCpu = if (cfg.arch == QemuArch.X86_64 && cfg.cpuModel == "qemu64") {
                            "qemu64,+ssse3,+sse4.1,+sse4.2,+popcnt,+aes"
                        } else {
                            cfg.cpuModel
                        }
                        add("-M"); add(cfg.machineType)
                        add("-cpu"); add(effectiveCpu)
                        if (cfg.vgaDevice == "std" && cfg.resolution != com.aioos.app.vm.DisplayResolution.AUTO) {
                            add("-device"); add("VGA,xres=${cfg.resolution.width},yres=${cfg.resolution.height}")
                        } else if (cfg.vgaDevice == "virtio" && cfg.resolution != com.aioos.app.vm.DisplayResolution.AUTO) {
                            add("-device"); add("virtio-vga,xres=${cfg.resolution.width},yres=${cfg.resolution.height}")
                        } else {
                            add("-vga"); add(cfg.vgaDevice)
                        }
                        if (cfg.firmware == com.aioos.app.vm.FirmwareType.UEFI) {
                            val codeFd = File(biosDir, "edk2-x86_64-code.fd")
                            val varsTemplate = File(biosDir, "edk2-i386-vars.fd")
                            if (codeFd.exists() && varsTemplate.exists()) {
                                val vmVars = File(File(cfg.diskPath ?: cacheDir.absolutePath).parentFile ?: cacheDir, "ovmf_vars.fd")
                                if (!vmVars.exists()) varsTemplate.copyTo(vmVars)
                                add("-drive"); add("if=pflash,format=raw,readonly=on,file=${codeFd.absolutePath}")
                                add("-drive"); add("if=pflash,format=raw,file=${vmVars.absolutePath}")
                            } else {
                                VmSessionBus.appendLog("WARNING: EDK2 UEFI firmware missing; falling back to SeaBIOS.")
                            }
                        }
                    }

                    if (cfg.requiresTpm) {
                        val swtpmBin = File(applicationInfo.nativeLibraryDir, "libswtpm.so")
                        if (swtpmBin.exists() && swtpmBin.canExecute()) {
                            val tpmSock = File(cacheDir, "aio_tpm.sock")
                            if (tpmSock.exists()) tpmSock.delete()
                            val tpmStateDir = File(File(cfg.diskPath ?: cacheDir.absolutePath).parentFile ?: cacheDir, "tpm").apply { mkdirs() }
                            val tpmArgs = arrayOf(
                                swtpmBin.absolutePath, "socket",
                                "--tpmstate", "dir=${tpmStateDir.absolutePath}",
                                "--ctrl", "type=unixio,path=${tpmSock.absolutePath}",
                                "--tpm2"
                            )
                            val tpmRes = NativeFdHelper.spawnWithFds(tpmArgs, applicationInfo.nativeLibraryDir, null, IntArray(0))
                            if (tpmRes[0] > 0) {
                                add("-chardev"); add("socket,id=chrtpm,path=${tpmSock.absolutePath}")
                                add("-tpmdev"); add("emulator,id=tpm0,chardev=chrtpm")
                                add("-device"); add(if (cfg.arch == QemuArch.AARCH64) "tpm-tis-device,tpmdev=tpm0" else "tpm-tis,tpmdev=tpm0")
                                VmSessionBus.appendLog("Started swtpm TPM 2.0 emulator (pid=${tpmRes[0]})")
                            } else {
                                VmSessionBus.appendLog("WARNING: swtpm failed to start (errno=${tpmRes[1]})")
                            }
                        } else {
                            VmSessionBus.appendLog("WARNING: libswtpm.so not bundled; Windows 11 TPM 2.0 check will fail without swtpm.")
                        }
                    }

                    if (useAhci) {
                        add("-device"); add("ahci,id=ahci0")
                    }

                    // Virtual disk (qcow2): use cache=unsafe during ISO installation for 2-3x faster setup writes
                    val diskCache = if (cfg.bootTarget == BootTarget.INSTALLER_ISO && cfg.loadSnapshot.isNullOrBlank()) {
                        "unsafe"
                    } else {
                        "writeback"
                    }
                    val diskPath = cfg.diskPath
                    if (!diskPath.isNullOrEmpty() && File(diskPath).exists()) {
                        when {
                            cfg.diskInterface == DiskInterface.VIRTIO -> {
                                add("-drive"); add("file=$diskPath,format=qcow2,if=virtio,cache=$diskCache,aio=threads")
                            }
                            useAhci -> {
                                add("-drive"); add("id=disk0,file=$diskPath,format=qcow2,if=none,cache=$diskCache,aio=threads")
                                add("-device"); add("ide-hd,drive=disk0,bus=ahci0.0")
                            }
                            else -> {
                                add("-drive"); add("file=$diskPath,format=qcow2,if=ide,index=0,media=disk,cache=$diskCache,aio=threads")
                            }
                        }
                    }

                    // ISO (via /proc/self/fd/<fd> preserved by NativeFdHelper.spawnWithFds)
                    if (isoPath != null) {
                        if (useAhci) {
                            add("-drive"); add("id=cd0,file=$isoPath,media=cdrom,readonly=on,if=none")
                            add("-device"); add("ide-cd,drive=cd0,bus=ahci0.1")
                        } else {
                            add("-drive"); add("file=$isoPath,media=cdrom,readonly=on,if=ide,index=2")
                        }
                    }

                    // Optional boot floppy (Windows 95)
                    if (floppyPath != null) {
                        add("-drive"); add("file=$floppyPath,format=raw,if=floppy,index=0,readonly=on")
                    }

                    // Boot order (skip SeaBIOS splash delay for faster cold boot)
                    if (cfg.arch != QemuArch.AARCH64) {
                        val bootOrder = when {
                            floppyPath != null && cfg.bootTarget == BootTarget.INSTALLER_ISO -> "order=adc"
                            isoPath != null && cfg.bootTarget == BootTarget.INSTALLER_ISO -> "order=dc"
                            else -> "order=cd"
                        }
                        add("-boot"); add("$bootOrder,menu=off,splash-time=0")
                    }

                    if (!cfg.loadSnapshot.isNullOrBlank()) {
                        add("-loadvm"); add(cfg.loadSnapshot)
                    }

                    // Absolute pointer for XP+ (Win95/98 use PS/2 mouse)
                    if (cfg.arch != QemuArch.AARCH64 && cfg.profileId !in listOf("win95", "win98")) {
                        add("-usb")
                        add("-device"); add("usb-tablet")
                    }

                    // User-mode networking (slirp)
                    val nicDev = cfg.nic.qemuDevice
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

                    // Audio backend
                    if (useAudioFifo && cfg.arch != QemuArch.AARCH64) {
                        add("-audiodev"); add("wav,id=snd0,path=${audioFifo.absolutePath}")
                        addAll(cfg.audio.qemuArgs)
                    } else {
                        add("-audiodev"); add("none,id=snd0")
                    }

                    add("-monitor"); add("unix:${monitorFile.absolutePath},server,nowait")
                    add("-display"); add("vnc=unix:${socketFile.absolutePath}")
                    add("-no-reboot")
                }

                VmSessionBus.setLastError(null)
                val shimPath = File(applicationInfo.nativeLibraryDir, "libfd_shim.so").let {
                    if (it.exists()) it.absolutePath else null
                }
                VmSessionBus.appendLog("Executing (keepFds=$keepFds, ldPreload=$shimPath): ${args.joinToString(" ")}")

                val spawnRes = NativeFdHelper.spawnWithFds(
                    args.toTypedArray(),
                    applicationInfo.nativeLibraryDir,
                    shimPath,
                    keepFds.toIntArray()
                )
                val pid = spawnRes[0]
                val readFd = spawnRes[1]
                if (pid <= 0) {
                    val msg = "Native spawn failed (errno=$readFd)"
                    VmSessionBus.appendLog(msg)
                    VmSessionBus.setLastError(msg)
                    return@launch
                }
                qemuPid = pid
                stdoutPfd = ParcelFileDescriptor.adoptFd(readFd)

                val vncJob = launch {
                    vncClient.connectAndStream(socketFile) { msg ->
                        VmSessionBus.appendLog(msg)
                    }
                }

                var lastQemuLine: String? = null
                FileInputStream(stdoutPfd.fileDescriptor).bufferedReader().useLines { lines ->
                    lines.forEach { line ->
                        lastQemuLine = line
                        VmSessionBus.appendLog("[qemu] $line")
                    }
                }

                val exitCode = NativeFdHelper.waitForPid(pid)
                VmSessionBus.appendLog("QEMU exited with code $exitCode")
                if (exitCode != 0) {
                    VmSessionBus.setLastError(lastQemuLine ?: "QEMU exited with code $exitCode")
                }
                vncJob.cancel()
            } catch (t: Throwable) {
                val msg = "Launch failed: ${t.javaClass.simpleName}: ${t.message}"
                VmSessionBus.appendLog(msg)
                VmSessionBus.setLastError(msg)
            } finally {
                audioJob?.cancel()
                runCatching { stdoutPfd?.close() }
                closeOpenPfds()
                qemuPid = -1
                vncClient.reset()
                VmSessionBus.setRunning(false)
                stopSelf()
            }
        }
    }

    private fun sendMonitorCommand(cmd: String) {
        serviceScope.launch(Dispatchers.IO) {
            val mon = File(cacheDir, "aio_mon.sock")
            if (!mon.exists()) return@launch
            runCatching {
                LocalSocket().use { sock ->
                    sock.connect(LocalSocketAddress(mon.absolutePath, LocalSocketAddress.Namespace.FILESYSTEM))
                    sock.outputStream.write("$cmd\n".toByteArray(Charsets.US_ASCII))
                    sock.outputStream.flush()
                }
                VmSessionBus.appendLog("Sent QEMU monitor command: $cmd")
            }
        }
    }

    private fun saveFastSnapshot(snapName: String) {
        serviceScope.launch(Dispatchers.IO) {
            val mon = File(cacheDir, "aio_mon.sock")
            if (!mon.exists()) {
                VmSessionBus.setSnapshotStatus("Snapshot failed: VM monitor not ready.")
                return@launch
            }
            VmSessionBus.setSnapshotStatus("Saving Fast Boot snapshot...")
            runCatching {
                LocalSocket().use { sock ->
                    sock.connect(LocalSocketAddress(mon.absolutePath, LocalSocketAddress.Namespace.FILESYSTEM))
                    sock.soTimeout = 60_000
                    val inp = sock.inputStream
                    val out = sock.outputStream
                    out.write("savevm $snapName\n".toByteArray(Charsets.US_ASCII))
                    out.flush()

                    val buf = ByteArray(1024)
                    val sb = StringBuilder()
                    var prompts = 0
                    val deadline = System.currentTimeMillis() + 60_000
                    while (System.currentTimeMillis() < deadline) {
                        val n = inp.read(buf)
                        if (n <= 0) break
                        val chunk = String(buf, 0, n, Charsets.US_ASCII)
                        sb.append(chunk)
                        prompts = sb.toString().split("(qemu)").size - 1
                        if (prompts >= 2) break
                    }
                    val reply = sb.toString()
                    VmSessionBus.appendLog("Monitor savevm reply: ${reply.trim()}")
                    val errLine = reply.lines().firstOrNull {
                        it.contains("Error", ignoreCase = true) || it.contains("failed", ignoreCase = true)
                    }
                    if (errLine != null) {
                        VmSessionBus.setSnapshotStatus("Snapshot failed: ${errLine.trim()}")
                    } else {
                        val vmId = VmSessionBus.activeConfig.value.vmId
                        if (!vmId.isNullOrBlank()) {
                            val spec = com.aioos.app.vm.VmRepository.listAll(this@VmForegroundService)
                                .firstOrNull { it.id == vmId }
                            if (spec != null) {
                                com.aioos.app.vm.VmRepository.save(
                                    this@VmForegroundService,
                                    spec.copy(hasFastSnapshot = true)
                                )
                            }
                        }
                        VmSessionBus.setSnapshotStatus("Fast Boot Saved! Next launch resumes in <10s.")
                    }
                }
            }.onFailure { err ->
                VmSessionBus.setSnapshotStatus("Snapshot failed: ${err.message}")
                VmSessionBus.appendLog("saveFastSnapshot error: ${err.message}")
            }
        }
    }

    private fun closeOpenPfds() {
        openPfds.forEach { runCatching { it.close() } }
        openPfds.clear()
    }

    private fun startRemoteMirror(name: String, host: String, port: Int, password: String?) {
        stopVm()
        VmSessionBus.clearLogs()
        VmSessionBus.setLastError(null)
        VmSessionBus.setSnapshotStatus(null)
        VmSessionBus.setPaused(false)
        VmSessionBus.setRemoteMirror(true)
        VmSessionBus.setConfig(VmLaunchConfig(vmName = name))
        VmSessionBus.setRunning(true)
        startForegroundCompat("PC Mirror: $name ($host:$port)")
        runnerJob = scope.launch {
            try {
                vncClient.connectTcpAndStream(host, port, password) { line ->
                    VmSessionBus.appendLog(line)
                }
            } finally {
                val st = vncClient.status.value
                if (st.contains("error", ignoreCase = true) || st.contains("failed", ignoreCase = true) || st.contains("rejected", ignoreCase = true)) {
                    VmSessionBus.setLastError(st)
                }
                vncClient.reset()
                VmSessionBus.setRemoteMirror(false)
                VmSessionBus.setRunning(false)
                stopSelf()
            }
        }
    }

    private fun stopVm() {
        val pid = qemuPid
        if (pid > 0) {
            NativeFdHelper.killPid(pid)
            qemuPid = -1
        }
        runnerJob?.cancel()
        runnerJob = null
        closeOpenPfds()
        vncClient.reset()
        VmSessionBus.setPaused(false)
        VmSessionBus.setRemoteMirror(false)
        VmSessionBus.setRunning(false)
        VmSessionBus.appendLog("Session stopped by user.")
    }

    override fun onDestroy() {
        stopVm()
        VmSessionBus.attachClients(null, null)
        serviceScope.cancel()
        super.onDestroy()
    }

    private fun createNotificationChannel() {
        val channel = NotificationChannel(
            CHANNEL_ID,
            "AIO OS VM Session",
            NotificationManager.IMPORTANCE_LOW
        )
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(channel)
    }

    companion object {
        private const val CHANNEL_ID = "aio_os_vm_channel"
        private const val NOTIFICATION_ID = 1001
        const val ACTION_START = "com.aioos.app.ACTION_START_VM"
        const val ACTION_START_REMOTE = "com.aioos.app.ACTION_START_REMOTE_MIRROR"
        const val ACTION_STOP = "com.aioos.app.ACTION_STOP_VM"
        const val ACTION_POWERDOWN = "com.aioos.app.ACTION_POWERDOWN_VM"
        const val ACTION_PAUSE_VM = "com.aioos.app.ACTION_PAUSE_VM"
        const val ACTION_RESUME_VM = "com.aioos.app.ACTION_RESUME_VM"
        const val ACTION_SAVE_SNAPSHOT = "com.aioos.app.ACTION_SAVE_SNAPSHOT"
        const val EXTRA_VM_ID = "extra_vm_id"
        const val EXTRA_VM_NAME = "extra_vm_name"
        const val EXTRA_REMOTE_HOST = "extra_remote_host"
        const val EXTRA_REMOTE_PORT = "extra_remote_port"
        const val EXTRA_REMOTE_PASSWORD = "extra_remote_password"
        const val EXTRA_PROFILE_ID = "extra_profile_id"
        const val EXTRA_ARCH = "extra_arch"
        const val EXTRA_MACHINE = "extra_machine"
        const val EXTRA_CPU = "extra_cpu"
        const val EXTRA_CORES = "extra_cores"
        const val EXTRA_NIC = "extra_nic"
        const val EXTRA_AUDIO = "extra_audio"
        const val EXTRA_VGA = "extra_vga"
        const val EXTRA_FIRMWARE = "extra_firmware"
        const val EXTRA_RESOLUTION = "extra_resolution"
        const val EXTRA_REQUIRES_TPM = "extra_requires_tpm"
        const val EXTRA_DISK_IF = "extra_disk_if"
        const val EXTRA_DISK_PATH = "extra_disk_path"
        const val EXTRA_ISO_URI = "extra_iso_uri"
        const val EXTRA_FLOPPY_URI = "extra_floppy_uri"
        const val EXTRA_BOOT_TARGET = "extra_boot_target"
        const val EXTRA_RAM_MB = "extra_ram_mb"
        const val EXTRA_LOAD_SNAPSHOT = "extra_load_snapshot"

        fun startRemote(context: Context, name: String, host: String, port: Int, password: String?) {
            val intent = Intent(context, VmForegroundService::class.java).apply {
                action = ACTION_START_REMOTE
                putExtra(EXTRA_VM_NAME, name)
                putExtra(EXTRA_REMOTE_HOST, host)
                putExtra(EXTRA_REMOTE_PORT, port)
                putExtra(EXTRA_REMOTE_PASSWORD, password)
            }
            context.startForegroundService(intent)
        }

        fun start(context: Context, config: VmLaunchConfig) {
            val intent = Intent(context, VmForegroundService::class.java).apply {
                action = ACTION_START
                putExtra(EXTRA_VM_ID, config.vmId)
                putExtra(EXTRA_VM_NAME, config.vmName)
                putExtra(EXTRA_PROFILE_ID, config.profileId)
                putExtra(EXTRA_ARCH, config.arch.name)
                putExtra(EXTRA_MACHINE, config.machineType)
                putExtra(EXTRA_CPU, config.cpuModel)
                putExtra(EXTRA_CORES, config.cpuCores)
                putExtra(EXTRA_NIC, config.nic.name)
                putExtra(EXTRA_AUDIO, config.audio.name)
                putExtra(EXTRA_VGA, config.vgaDevice)
                putExtra(EXTRA_FIRMWARE, config.firmware.name)
                putExtra(EXTRA_RESOLUTION, config.resolution.name)
                putExtra(EXTRA_REQUIRES_TPM, config.requiresTpm)
                putExtra(EXTRA_DISK_IF, config.diskInterface.name)
                putExtra(EXTRA_DISK_PATH, config.diskPath)
                putExtra(EXTRA_ISO_URI, config.isoUri)
                putExtra(EXTRA_FLOPPY_URI, config.floppyUri)
                putExtra(EXTRA_BOOT_TARGET, config.bootTarget.name)
                putExtra(EXTRA_RAM_MB, config.ramMb)
                putExtra(EXTRA_LOAD_SNAPSHOT, config.loadSnapshot)
            }
            context.startForegroundService(intent)
        }

        fun pauseVm(context: Context) {
            val intent = Intent(context, VmForegroundService::class.java).apply {
                action = ACTION_PAUSE_VM
            }
            context.startService(intent)
        }

        fun resumeVm(context: Context) {
            val intent = Intent(context, VmForegroundService::class.java).apply {
                action = ACTION_RESUME_VM
            }
            context.startService(intent)
        }

        fun saveFastSnapshot(context: Context) {
            val intent = Intent(context, VmForegroundService::class.java).apply {
                action = ACTION_SAVE_SNAPSHOT
            }
            context.startService(intent)
        }

        fun powerDown(context: Context) {
            val intent = Intent(context, VmForegroundService::class.java).apply {
                action = ACTION_POWERDOWN
            }
            context.startService(intent)
        }

        fun stop(context: Context) {
            val intent = Intent(context, VmForegroundService::class.java).apply {
                action = ACTION_STOP
            }
            context.startService(intent)
        }
    }
}
