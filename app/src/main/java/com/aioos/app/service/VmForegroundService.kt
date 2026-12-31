package com.aioos.app.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.os.Build
import android.os.IBinder
import com.aioos.app.vm.AudioDevice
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
    fun appendLog(line: String) { _logs.value = (_logs.value + line).takeLast(300) }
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
            ACTION_START -> {
                val arch = runCatching {
                    QemuArch.valueOf(intent.getStringExtra(EXTRA_ARCH) ?: QemuArch.I386.name)
                }.getOrDefault(QemuArch.I386)
                val nic = runCatching {
                    NicModel.valueOf(intent.getStringExtra(EXTRA_NIC) ?: NicModel.E1000.name)
                }.getOrDefault(NicModel.E1000)
                val audio = runCatching {
                    AudioDevice.valueOf(intent.getStringExtra(EXTRA_AUDIO) ?: AudioDevice.AC97.name)
                }.getOrDefault(AudioDevice.AC97)
                val ramMb = intent.getIntExtra(EXTRA_RAM_MB, 128).coerceIn(64, 4096)

                val cfg = VmLaunchConfig(arch = arch, nic = nic, audio = audio, ramMb = ramMb)
                VmSessionBus.setConfig(cfg)
                startForegroundCompat("Running QEMU (${arch.name}, ${nic.name})")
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

                val args = buildList {
                    add(binary.absolutePath)
                    add("-L"); add(biosDir.absolutePath)
                    if (cfg.arch == QemuArch.AARCH64) {
                        add("-M"); add("virt")
                        add("-cpu"); add("cortex-a72")
                        add("-device"); add("ramfb")
                    } else {
                        add("-m"); add(cfg.ramMb.toString())
                        add("-vga"); add("std")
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
                qemuProcess = null
                vncClient.reset()
                VmSessionBus.setRunning(false)
                stopSelf()
            }
        }
    }

    private fun stopVm() {
        qemuProcess?.destroy()
        qemuProcess = null
        runnerJob?.cancel()
        runnerJob = null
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
        const val EXTRA_ARCH = "extra_arch"
        const val EXTRA_NIC = "extra_nic"
        const val EXTRA_AUDIO = "extra_audio"
        const val EXTRA_RAM_MB = "extra_ram_mb"

        fun start(context: Context, config: VmLaunchConfig) {
            val intent = Intent(context, VmForegroundService::class.java).apply {
                action = ACTION_START
                putExtra(EXTRA_ARCH, config.arch.name)
                putExtra(EXTRA_NIC, config.nic.name)
                putExtra(EXTRA_AUDIO, config.audio.name)
                putExtra(EXTRA_RAM_MB, config.ramMb)
            }
            context.startForegroundService(intent)
        }

        fun stop(context: Context) {
            val intent = Intent(context, VmForegroundService::class.java).apply {
                action = ACTION_STOP
            }
            context.startService(intent)
        }
    }
}
