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
import com.aioos.app.vm.QemuArch
import com.aioos.app.vm.QemuBinaryInspector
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

    fun setRunning(running: Boolean) {
        _isRunning.value = running
    }

    fun appendLog(line: String) {
        _logs.value = (_logs.value + line).takeLast(250)
    }

    fun clearLogs() {
        _logs.value = emptyList()
    }

    fun updateVncStatus(status: String) {
        _vncStatus.value = status
    }

    fun updateFramebuffer(bitmap: Bitmap?) {
        _framebuffer.value = bitmap
    }
}

class VmForegroundService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var qemuProcess: Process? = null
    private var runnerJob: Job? = null
    private val vncClient = VncSocketClient()

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        serviceScope.launch {
            vncClient.status.collect { VmSessionBus.updateVncStatus(it) }
        }
        serviceScope.launch {
            vncClient.framebuffer.collect { VmSessionBus.updateFramebuffer(it) }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopVm()
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_START -> {
                val archName = intent.getStringExtra(EXTRA_ARCH) ?: QemuArch.I386.name
                val arch = runCatching { QemuArch.valueOf(archName) }.getOrDefault(QemuArch.I386)
                startForegroundCompat("Running QEMU (${arch.name})")
                startQemuBootTest(arch)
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

    private fun startQemuBootTest(arch: QemuArch) {
        if (runnerJob?.isActive == true) {
            VmSessionBus.appendLog("VM is already running.")
            return
        }

        VmSessionBus.clearLogs()
        VmSessionBus.setRunning(true)

        runnerJob = serviceScope.launch {
            try {
                val binary = QemuBinaryInspector.resolveBinary(this@VmForegroundService, arch)
                VmSessionBus.appendLog("Resolved binary: ${binary.absolutePath}")

                if (!binary.exists()) {
                    VmSessionBus.appendLog(
                        "ERROR: ${binary.name} not found in nativeLibraryDir. " +
                            "Run scripts/build_qemu_android.sh before building the APK."
                    )
                    VmSessionBus.setRunning(false)
                    stopSelf()
                    return@launch
                }
                if (!binary.canExecute()) {
                    VmSessionBus.appendLog(
                        "ERROR: ${binary.name} is not executable. Verify extractNativeLibs=true."
                    )
                    VmSessionBus.setRunning(false)
                    stopSelf()
                    return@launch
                }

                val biosDir = QemuBinaryInspector.extractBiosAssets(this@VmForegroundService)
                val socketFile = File(cacheDir, "aio_vnc.sock")
                if (socketFile.exists()) socketFile.delete()

                val args = buildList {
                    add(binary.absolutePath)
                    add("-L")
                    add(biosDir.absolutePath)
                    if (arch == QemuArch.AARCH64) {
                        add("-M"); add("virt")
                        add("-cpu"); add("cortex-a72")
                        add("-device"); add("ramfb")
                    } else {
                        add("-m"); add("128")
                        add("-vga"); add("std")
                    }
                    add("-display")
                    add("vnc=unix:${socketFile.absolutePath}")
                    add("-no-reboot")
                }

                VmSessionBus.appendLog("Executing: ${args.joinToString(" ")}")

                val pb = ProcessBuilder(args).redirectErrorStream(true)
                pb.environment()["LD_LIBRARY_PATH"] = applicationInfo.nativeLibraryDir
                val proc = pb.start()
                qemuProcess = proc

                // Connect local VNC client concurrently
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

        fun start(context: Context, arch: QemuArch) {
            val intent = Intent(context, VmForegroundService::class.java).apply {
                action = ACTION_START
                putExtra(EXTRA_ARCH, arch.name)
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
