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
    fun setConfig(config: VmLaunchConfig) { _activeConfig.value = config }
    fun appendLog(line: String) { _logs.value = (_logs.value + line).takeLast(350) }
    fun clearLogs() { _logs.value = emptyList() }
    fun updateVncStatus(status: String) { _vncStatus.value = status }
    fun updateFramebuffer(bitmap: Bitmap?) { _framebuffer.value = bitmap }
    fun updateFbSize(size: Pair<Int, Int>) { _fbSize.value = size }

    fun setMuted(muted: Boolean) {
        _isMuted.value = muted
        activeAudio?.isMuted = muted
    }

    fun sendPointerEvent(x: Int, y: Int, buttonMask: Int) {
        activeVnc?.sendPointerEvent(inputScope, x, y, buttonMask)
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
}

class VmForegroundService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var qemuProcess: Process? = null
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
            ACTION_START -> {
                val cfg = VmLaunchConfig(
                    vmId = intent.getStringExtra(EXTRA_VM_ID),
                    vmName = intent.getStringExtra(EXTRA_VM_NAME) ?: "AIO OS VM",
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
                    diskInterface = runCatching {
                        DiskInterface.valueOf(intent.getStringExtra(EXTRA_DISK_IF) ?: DiskInterface.IDE.name)
                    }.getOrDefault(DiskInterface.IDE),
                    diskPath = intent.getStringExtra(EXTRA_DISK_PATH),
                    isoUri = intent.getStringExtra(EXTRA_ISO_URI),
                    floppyUri = intent.getStringExtra(EXTRA_FLOPPY_URI),
                    bootTarget = runCatching {
                        BootTarget.valueOf(intent.getStringExtra(EXTRA_BOOT_TARGET) ?: BootTarget.INSTALLER_ISO.name)
                    }.getOrDefault(BootTarget.INSTALLER_ISO),
                    ramMb = intent.getIntExtra(EXTRA_RAM_MB, 128).coerceIn(32, 6144)
                )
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

    private fun openSafFdForQemu(uriString: String?, label: String): String? {
        if (uriString.isNullOrEmpty()) return null
        return try {
            val uri = Uri.parse(uriString)
            val pfd = contentResolver.openFileDescriptor(uri, "r") ?: return null
            openPfds.add(pfd)
            val fd = pfd.fd
            val cleared = NativeFdHelper.clearCloExec(fd)
            VmSessionBus.appendLog("Opened $label SAF fd=$fd (cloexec cleared=$cleared)")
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

                val isoPath = openSafFdForQemu(cfg.isoUri, "ISO")
                val floppyPath = openSafFdForQemu(cfg.floppyUri, "Floppy")

                val args = buildList {
                    add(binary.absolutePath)
                    add("-L"); add(biosDir.absolutePath)
                    add("-m"); add(cfg.ramMb.toString())
                    add("-smp"); add(cfg.cpuCores.toString())

                    if (cfg.arch == QemuArch.AARCH64) {
                        add("-M"); add("virt")
                        add("-cpu"); add("cortex-a72")
                        add("-device"); add("ramfb")
                    } else {
                        add("-M"); add(cfg.machineType)
                        add("-cpu"); add(cfg.cpuModel)
                        add("-vga"); add(cfg.vgaDevice)
                    }

                    // Virtual disk (qcow2)
                    val diskPath = cfg.diskPath
                    if (!diskPath.isNullOrEmpty() && File(diskPath).exists()) {
                        when (cfg.diskInterface) {
                            DiskInterface.IDE -> {
                                add("-drive"); add("file=$diskPath,format=qcow2,if=ide,index=0,media=disk")
                            }
                            DiskInterface.SATA -> {
                                add("-device"); add("ahci,id=ahci0")
                                add("-drive"); add("id=disk0,file=$diskPath,format=qcow2,if=none")
                                add("-device"); add("ide-hd,drive=disk0,bus=ahci0.0")
                            }
                            DiskInterface.VIRTIO -> {
                                add("-drive"); add("file=$diskPath,format=qcow2,if=virtio")
                            }
                        }
                    }

                    // ISO (via /proc/self/fd/<fd>)
                    if (isoPath != null && cfg.bootTarget == BootTarget.INSTALLER_ISO) {
                        add("-drive"); add("file=$isoPath,media=cdrom,readonly=on,if=ide,index=2")
                    } else if (isoPath != null) {
                        add("-drive"); add("file=$isoPath,media=cdrom,readonly=on,if=ide,index=2")
                    }

                    // Optional boot floppy (Windows 95)
                    if (floppyPath != null) {
                        add("-drive"); add("file=$floppyPath,format=raw,if=floppy,index=0,readonly=on")
                    }

                    // Boot order
                    if (cfg.arch != QemuArch.AARCH64) {
                        val bootOrder = when {
                            floppyPath != null && cfg.bootTarget == BootTarget.INSTALLER_ISO -> "order=adc"
                            isoPath != null && cfg.bootTarget == BootTarget.INSTALLER_ISO -> "order=dc"
                            else -> "order=cd"
                        }
                        add("-boot"); add(bootOrder)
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

                VmSessionBus.appendLog("Executing: ${args.joinToString(" ")}")

                val pb = ProcessBuilder(args).redirectErrorStream(true)
                pb.environment()["LD_LIBRARY_PATH"] = applicationInfo.nativeLibraryDir
                val proc = pb.start()
                qemuProcess = proc

                val vncJob = launch {
                    vncClient.connectAndStream(socketFile) { msg ->
                        VmSessionBus.appendLog(msg)
                    }
                }

                proc.inputStream.bufferedReader().useLines { lines ->
                    lines.forEach { line ->
                        VmSessionBus.appendLog("[qemu] $line")
                    }
                }

                val exitCode = proc.waitFor()
                VmSessionBus.appendLog("QEMU exited with code $exitCode")
                vncJob.cancel()
            } catch (t: Throwable) {
                VmSessionBus.appendLog("Launch failed: ${t.javaClass.simpleName}: ${t.message}")
            } finally {
                audioJob?.cancel()
                closeOpenPfds()
                qemuProcess = null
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

    private fun closeOpenPfds() {
        openPfds.forEach { runCatching { it.close() } }
        openPfds.clear()
    }

    private fun stopVm() {
        qemuProcess?.destroy()
        qemuProcess = null
        runnerJob?.cancel()
        runnerJob = null
        closeOpenPfds()
        vncClient.reset()
        VmSessionBus.setRunning(false)
        VmSessionBus.appendLog("QEMU stopped by user.")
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
        const val ACTION_STOP = "com.aioos.app.ACTION_STOP_VM"
        const val ACTION_POWERDOWN = "com.aioos.app.ACTION_POWERDOWN_VM"
        const val EXTRA_VM_ID = "extra_vm_id"
        const val EXTRA_VM_NAME = "extra_vm_name"
        const val EXTRA_ARCH = "extra_arch"
        const val EXTRA_MACHINE = "extra_machine"
        const val EXTRA_CPU = "extra_cpu"
        const val EXTRA_CORES = "extra_cores"
        const val EXTRA_NIC = "extra_nic"
        const val EXTRA_AUDIO = "extra_audio"
        const val EXTRA_VGA = "extra_vga"
        const val EXTRA_DISK_IF = "extra_disk_if"
        const val EXTRA_DISK_PATH = "extra_disk_path"
        const val EXTRA_ISO_URI = "extra_iso_uri"
        const val EXTRA_FLOPPY_URI = "extra_floppy_uri"
        const val EXTRA_BOOT_TARGET = "extra_boot_target"
        const val EXTRA_RAM_MB = "extra_ram_mb"

        fun start(context: Context, config: VmLaunchConfig) {
            val intent = Intent(context, VmForegroundService::class.java).apply {
                action = ACTION_START
                putExtra(EXTRA_VM_ID, config.vmId)
                putExtra(EXTRA_VM_NAME, config.vmName)
                putExtra(EXTRA_ARCH, config.arch.name)
                putExtra(EXTRA_MACHINE, config.machineType)
                putExtra(EXTRA_CPU, config.cpuModel)
                putExtra(EXTRA_CORES, config.cpuCores)
                putExtra(EXTRA_NIC, config.nic.name)
                putExtra(EXTRA_AUDIO, config.audio.name)
                putExtra(EXTRA_VGA, config.vgaDevice)
                putExtra(EXTRA_DISK_IF, config.diskInterface.name)
                putExtra(EXTRA_DISK_PATH, config.diskPath)
                putExtra(EXTRA_ISO_URI, config.isoUri)
                putExtra(EXTRA_FLOPPY_URI, config.floppyUri)
                putExtra(EXTRA_BOOT_TARGET, config.bootTarget.name)
                putExtra(EXTRA_RAM_MB, config.ramMb)
            }
            context.startForegroundService(intent)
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
