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
import kotlinx.coroutines.isActive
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

    data class VmTelemetry(
        val diskReadMbPerSec: Float = 0f,
        val diskWriteMbPerSec: Float = 0f,
        val cpuLoadPercent: Int = 0,
        val freeRamMb: Int = 0,
        val elapsedSeconds: Long = 0L
    )

    private val _telemetry = MutableStateFlow(VmTelemetry())
    val telemetry: StateFlow<VmTelemetry> = _telemetry.asStateFlow()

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
    fun updateTelemetry(t: VmTelemetry) { _telemetry.value = t }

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
    private var wakeLock: android.os.PowerManager.WakeLock? = null

    private fun acquireWakeLock() {
        runCatching {
            if (wakeLock == null) {
                val pm = getSystemService(Context.POWER_SERVICE) as android.os.PowerManager
                wakeLock = pm.newWakeLock(android.os.PowerManager.PARTIAL_WAKE_LOCK, "AIOOS::QemuVmWakeLock")
            }
            if (wakeLock?.isHeld == false) {
                wakeLock?.acquire(6 * 60 * 60 * 1000L) // 6 hours max safety timeout
            }
        }
    }

    private fun releaseWakeLock() {
        runCatching {
            if (wakeLock?.isHeld == true) wakeLock?.release()
        }
    }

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
                    loadSnapshot = intent.getStringExtra(EXTRA_LOAD_SNAPSHOT),
                    turboInstallMode = intent.getBooleanExtra(EXTRA_TURBO_INSTALL, false),
                    diskFormat = runCatching {
                        com.aioos.app.vm.DiskFormat.valueOf(
                            intent.getStringExtra(EXTRA_DISK_FORMAT) ?: com.aioos.app.vm.DiskFormat.QCOW2.name
                        )
                    }.getOrDefault(com.aioos.app.vm.DiskFormat.QCOW2),
                    cacheIsoLocally = intent.getBooleanExtra(EXTRA_CACHE_ISO, true),
                    disableNetDuringInstall = intent.getBooleanExtra(EXTRA_DISABLE_NET_INSTALL, true)
                )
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

    private fun killOrphanQemuProcesses() {
        runCatching {
            val procDir = File("/proc")
            val entries = procDir.listFiles() ?: return
            for (entry in entries) {
                val pid = entry.name.toIntOrNull() ?: continue
                if (pid <= 1) continue
                val cmdlineFile = File(entry, "cmdline")
                val cmd = runCatching { cmdlineFile.readText() }.getOrNull() ?: continue
                if (cmd.contains(packageName) && (cmd.contains("libqemu-system") || cmd.contains("libswtpm"))) {
                    NativeFdHelper.killPid(pid)
                }
            }
        }
    }

    private fun startQemu(cfg: VmLaunchConfig) {
        if (runnerJob?.isActive == true) {
            VmSessionBus.appendLog("VM is already running.")
            return
        }

        VmSessionBus.clearLogs()
        VmSessionBus.updateTelemetry(VmSessionBus.VmTelemetry())
        VmSessionBus.setRunning(true)
        acquireWakeLock()

        runnerJob = serviceScope.launch {
            runCatching { android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_URGENT_DISPLAY) }
            killOrphanQemuProcesses()
            kotlinx.coroutines.delay(200)
            var audioJob: Job? = null
            var telemetryJob: Job? = null
            var stdoutPfd: ParcelFileDescriptor? = null
            try {
                val binary = QemuBinaryInspector.resolveBinary(this@VmForegroundService, cfg.arch)
                VmSessionBus.appendLog("Resolved binary: ${binary.absolutePath}")

                if (!binary.exists() || !binary.canExecute()) {
                    VmSessionBus.appendLog("ERROR: ${binary.name} missing or not executable.")
                    VmSessionBus.setRunning(false)
                    releaseWakeLock()
                    stopSelf()
                    return@launch
                }

                val biosDir = QemuBinaryInspector.extractBiosAssets(this@VmForegroundService)
                val socketFile = File(cacheDir, "aio_vnc.sock")
                if (socketFile.exists()) socketFile.delete()
                val monitorFile = File(cacheDir, "aio_mon.sock")
                if (monitorFile.exists()) monitorFile.delete()

                val isTurboInstall = cfg.turboInstallMode && cfg.bootTarget == BootTarget.INSTALLER_ISO
                val audioFifo = File(cacheDir, "qemu_audio.wav")
                val useAudioFifo = !isTurboInstall && cfg.audio != AudioDevice.NONE &&
                    audioPlayer.createFifo(audioFifo) { msg -> VmSessionBus.appendLog(msg) }

                if (useAudioFifo) {
                    audioJob = launch {
                        audioPlayer.streamFromFifo(audioFifo) { msg ->
                            VmSessionBus.appendLog(msg)
                        }
                    }
                }

                val keepFds = mutableListOf<Int>()
                var isoPath: String? = null
                if (!cfg.isoUri.isNullOrEmpty()) {
                    if (cfg.cacheIsoLocally && cfg.bootTarget == BootTarget.INSTALLER_ISO) {
                        val cachedFile = com.aioos.app.vm.IsoCacheManager.ensureCachedIso(
                            this@VmForegroundService,
                            cfg.isoUri
                        ) { status ->
                            VmSessionBus.updateVncStatus(status)
                            VmSessionBus.appendLog(status)
                        }
                        if (cachedFile != null) {
                            isoPath = cachedFile.absolutePath
                        }
                    }
                    if (isoPath == null) {
                        isoPath = openSafFdForQemu(cfg.isoUri, "ISO", keepFds)
                    }
                }
                val floppyPath = openSafFdForQemu(cfg.floppyUri, "Floppy", keepFds)

                var tpmSocketPath: String? = null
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
                            tpmSocketPath = tpmSock.absolutePath
                            VmSessionBus.appendLog("Started swtpm TPM 2.0 emulator (pid=${tpmRes[0]})")
                        } else {
                            VmSessionBus.appendLog("WARNING: swtpm failed to start (errno=${tpmRes[1]})")
                        }
                    } else {
                        VmSessionBus.appendLog("WARNING: libswtpm.so not bundled; Windows 11 TPM 2.0 check will fail without swtpm.")
                    }
                }

                val hwInfo = com.aioos.app.vm.DeviceSpecs.inspect(this@VmForegroundService)
                val tbSizeMb = com.aioos.app.vm.ThemeHelper.getTcgTbSizeMb(this@VmForegroundService)
                val diskParentDir = File(cfg.diskPath ?: cacheDir.absolutePath).parentFile?.absolutePath ?: cacheDir.absolutePath

                val args = com.aioos.app.vm.QemuCommandBuilder.build(
                    cfg,
                    com.aioos.app.vm.QemuCommandOptions(
                        binaryPath = binary.absolutePath,
                        biosDirPath = biosDir.absolutePath,
                        socketPath = socketFile.absolutePath,
                        monitorPath = monitorFile.absolutePath,
                        audioFifoPath = audioFifo.absolutePath,
                        useAudioFifo = useAudioFifo,
                        isoPath = isoPath,
                        floppyPath = floppyPath,
                        tpmSocketPath = tpmSocketPath,
                        kvmAvailable = QemuBinaryInspector.isKvmAvailable(),
                        tcgTbSizeMb = tbSizeMb,
                        freeRamMb = hwInfo.availableRamMb,
                        diskParentDirPath = diskParentDir
                    )
                )

                VmSessionBus.setLastError(null)
                val shimPath = File(applicationInfo.nativeLibraryDir, "libfd_shim.so").let {
                    if (it.exists()) it.absolutePath else null
                }
                VmSessionBus.appendLog("Executing (keepFds=$keepFds, ldPreload=$shimPath, turbo=$isTurboInstall): ${args.joinToString(" ")}")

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
                    runCatching { android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_URGENT_DISPLAY) }
                    vncClient.connectAndStream(socketFile) { msg ->
                        VmSessionBus.appendLog(msg)
                    }
                }

                telemetryJob = launch {
                    val startMs = System.currentTimeMillis()
                    var prevReadBytes = -1L
                    var prevWriteBytes = -1L
                    var prevProcTicks = -1L
                    var prevSampleMs = System.currentTimeMillis()
                    while (kotlinx.coroutines.currentCoroutineContext().isActive && qemuPid > 0) {
                        kotlinx.coroutines.delay(1500)
                        val nowMs = System.currentTimeMillis()
                        val dtSec = ((nowMs - prevSampleMs).coerceAtLeast(100L)) / 1000f

                        var readB = 0L
                        var writeB = 0L
                        runCatching {
                            File("/proc/$pid/io").readLines().forEach { line ->
                                when {
                                    line.startsWith("read_bytes:") -> readB = line.substringAfter(":").trim().toLongOrNull() ?: 0L
                                    line.startsWith("write_bytes:") -> writeB = line.substringAfter(":").trim().toLongOrNull() ?: 0L
                                }
                            }
                        }
                        val readMbS = if (prevReadBytes >= 0) ((readB - prevReadBytes).coerceAtLeast(0L) / (1024f * 1024f)) / dtSec else 0f
                        val writeMbS = if (prevWriteBytes >= 0) ((writeB - prevWriteBytes).coerceAtLeast(0L) / (1024f * 1024f)) / dtSec else 0f
                        prevReadBytes = readB
                        prevWriteBytes = writeB

                        var cpuPct = 0
                        runCatching {
                            val statText = File("/proc/$pid/stat").readText()
                            val afterComm = statText.substringAfterLast(") ").split(" ")
                            val utime = afterComm.getOrNull(11)?.toLongOrNull() ?: 0L
                            val stime = afterComm.getOrNull(12)?.toLongOrNull() ?: 0L
                            val totalTicks = utime + stime
                            if (prevProcTicks >= 0) {
                                val deltaTicks = (totalTicks - prevProcTicks).coerceAtLeast(0L)
                                // Linux USER_HZ is typically 100 ticks/sec
                                cpuPct = ((deltaTicks / (dtSec * 100f)) * 100f).toInt().coerceIn(0, cfg.cpuCores * 100)
                            }
                            prevProcTicks = totalTicks
                        }

                        val mem = com.aioos.app.vm.DeviceSpecs.inspect(this@VmForegroundService).availableRamMb
                        prevSampleMs = nowMs
                        VmSessionBus.updateTelemetry(
                            VmSessionBus.VmTelemetry(
                                diskReadMbPerSec = readMbS,
                                diskWriteMbPerSec = writeMbS,
                                cpuLoadPercent = cpuPct,
                                freeRamMb = mem,
                                elapsedSeconds = (nowMs - startMs) / 1000L
                            )
                        )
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
                telemetryJob?.cancel()
                audioJob?.cancel()
                runCatching { stdoutPfd?.close() }
                closeOpenPfds()
                qemuPid = -1
                vncClient.reset()
                releaseWakeLock()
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
        releaseWakeLock()
        VmSessionBus.setPaused(false)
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
        const val ACTION_PAUSE_VM = "com.aioos.app.ACTION_PAUSE_VM"
        const val ACTION_RESUME_VM = "com.aioos.app.ACTION_RESUME_VM"
        const val ACTION_SAVE_SNAPSHOT = "com.aioos.app.ACTION_SAVE_SNAPSHOT"
        const val EXTRA_VM_ID = "extra_vm_id"
        const val EXTRA_VM_NAME = "extra_vm_name"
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
        const val EXTRA_TURBO_INSTALL = "extra_turbo_install"
        const val EXTRA_DISK_FORMAT = "extra_disk_format"
        const val EXTRA_CACHE_ISO = "extra_cache_iso"
        const val EXTRA_DISABLE_NET_INSTALL = "extra_disable_net_install"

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
                putExtra(EXTRA_TURBO_INSTALL, config.turboInstallMode)
                putExtra(EXTRA_DISK_FORMAT, config.diskFormat.name)
                putExtra(EXTRA_CACHE_ISO, config.cacheIsoLocally)
                putExtra(EXTRA_DISABLE_NET_INSTALL, config.disableNetDuringInstall)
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
