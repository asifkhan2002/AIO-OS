package com.aioos.app.fastwin11

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.os.Build
import android.os.Environment
import android.os.IBinder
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
import java.util.UUID

object PocketNtBus {
    private val _isRunning = MutableStateFlow(false)
    val isRunning: StateFlow<Boolean> = _isRunning.asStateFlow()

    private val _status = MutableStateFlow("Idle")
    val status: StateFlow<String> = _status.asStateFlow()

    private val _framebuffer = MutableStateFlow<Bitmap?>(null)
    val framebuffer: StateFlow<Bitmap?> = _framebuffer.asStateFlow()

    private val _logs = MutableStateFlow<List<String>>(emptyList())
    val logs: StateFlow<List<String>> = _logs.asStateFlow()

    @Volatile
    private var activeClient: PocketNtClient? = null
    private val inputScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    fun attachClient(client: PocketNtClient?) { activeClient = client }
    fun setRunning(running: Boolean) { _isRunning.value = running }
    fun updateStatus(s: String) { _status.value = s }
    fun updateFramebuffer(bmp: Bitmap?) { _framebuffer.value = bmp }
    fun appendLog(line: String) { _logs.value = (_logs.value + line).takeLast(250) }
    fun clearLogs() { _logs.value = emptyList() }

    fun sendPointer(x: Int, y: Int, buttons: Int) {
        activeClient?.sendLine(inputScope, "m $x $y $buttons")
    }

    fun sendWheel(delta: Int) {
        activeClient?.sendLine(inputScope, "w $delta")
    }

    fun sendKey(vk: Int, down: Boolean) {
        activeClient?.sendLine(inputScope, "k $vk ${if (down) 1 else 0}")
    }

    fun sendResize(w: Int, h: Int, dpi: Int) {
        activeClient?.sendLine(inputScope, "z $w $h $dpi")
    }
}

class PocketNtService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var process: Process? = null
    private var runnerJob: Job? = null
    private val client = PocketNtClient()

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "AIO OS Fast Win11", NotificationManager.IMPORTANCE_LOW)
        )
        PocketNtBus.attachClient(client)
        scope.launch { client.status.collect { PocketNtBus.updateStatus(it) } }
        scope.launch { client.framebuffer.collect { PocketNtBus.updateFramebuffer(it) } }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopSession()
                stopSelf()
            }
            ACTION_START -> {
                val w = intent.getIntExtra(EXTRA_W, 1280).coerceAtLeast(640)
                val h = intent.getIntExtra(EXTRA_H, 720).coerceAtLeast(480)
                val dpi = intent.getIntExtra(EXTRA_DPI, 144).coerceIn(96, 240)
                startForegroundCompat()
                startSession(w, h, dpi)
            }
        }
        return START_NOT_STICKY
    }

    private fun startForegroundCompat() {
        val notification = Notification.Builder(this, CHANNEL_ID)
            .setContentTitle("AIO OS Fast Win11 (.ESD)")
            .setContentText("Running Windows 11 ARM64 natively")
            .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
            .setOngoing(true)
            .build()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun startSession(w: Int, h: Int, dpi: Int) {
        if (runnerJob?.isActive == true) return
        PocketNtBus.clearLogs()
        PocketNtBus.setRunning(true)

        runnerJob = scope.launch {
            try {
                val bin = File(applicationInfo.nativeLibraryDir, "libpocketnt.so")
                if (!bin.exists() || !bin.canExecute()) {
                    PocketNtBus.appendLog("ERROR: libpocketnt.so missing in nativeLibraryDir")
                    return@launch
                }
                if (!PocketNtEngine.isInstalled(this@PocketNtService)) {
                    PocketNtBus.appendLog("ERROR: Windows 11 .ESD rootfs not installed yet.")
                    return@launch
                }
                PocketNtEngine.syncGuestAssets(this@PocketNtService)

                val socketName = "aio_pnt_${UUID.randomUUID().toString().take(8)}"
                val root = PocketNtEngine.rootfsDir(this@PocketNtService)
                val logFile = File(cacheDir, "pocketnt.log")
                runCatching { if (logFile.exists()) logFile.writeText("") }

                val hasStorage = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    Environment.isExternalStorageManager()
                } else {
                    checkSelfPermission(android.Manifest.permission.READ_EXTERNAL_STORAGE) ==
                        android.content.pm.PackageManager.PERMISSION_GRANTED
                }

                val cmd = buildList {
                    add(bin.absolutePath)
                    add("--root"); add(root.absolutePath)
                    if (hasStorage) {
                        val phoneDir = Environment.getExternalStorageDirectory().absolutePath
                        add("--drive"); add("D=$phoneDir=Phone")
                    }
                    add("--log"); add(logFile.absolutePath)
                    add("-v")
                    add("--no-console")
                    add("--session"); add(socketName)
                }
                val pb = ProcessBuilder(cmd)
                    .directory(filesDir)
                    .redirectErrorStream(true)
                pb.environment()["LD_LIBRARY_PATH"] = applicationInfo.nativeLibraryDir
                pb.environment()["TMPDIR"] = cacheDir.absolutePath
                pb.environment()["POCKETNT_SCREEN_SIZE"] = "${w}x${h}"
                pb.environment()["POCKETNT_PRIVATE_GROUP"] = "1"
                pb.environment()["POCKETNT_DPI"] = dpi.toString()
                pb.environment()["POCKETNT_HZ"] = "60"
                pb.environment()["POCKETNT_LOG_LIMIT"] = "2000000"
                pb.environment()["POCKETNT_LOGTIME"] = "1"

                PocketNtBus.appendLog("Starting Fast Win11 (${w}x${h}, ${dpi}dpi, storage=$hasStorage)")
                val proc = pb.start()
                process = proc

                val logTailJob = launch {
                    var offset = 0L
                    while (true) {
                        if (logFile.exists()) {
                            val len = logFile.length()
                            if (len > offset) {
                                runCatching {
                                    java.io.RandomAccessFile(logFile, "r").use { raf ->
                                        raf.seek(offset)
                                        val toRead = (len - offset).toInt().coerceAtMost(65536)
                                        val bytes = ByteArray(toRead)
                                        val read = raf.read(bytes)
                                        if (read > 0) {
                                            offset += read
                                            String(bytes, 0, read, Charsets.UTF_8)
                                                .lines()
                                                .filter { it.isNotBlank() }
                                                .forEach { PocketNtBus.appendLog("[log] $it") }
                                        }
                                    }
                                }
                            }
                        }
                        kotlinx.coroutines.delay(500)
                    }
                }

                val linkJob = launch {
                    client.connectAndStream(socketName, w, h, dpi) { msg ->
                        PocketNtBus.appendLog(msg)
                    }
                }

                proc.inputStream.bufferedReader().useLines { lines ->
                    lines.forEach { PocketNtBus.appendLog("[pnt] $it") }
                }

                val code = proc.waitFor()
                PocketNtBus.appendLog("PocketNT exited with code $code")
                kotlinx.coroutines.delay(600)
                logTailJob.cancel()
                linkJob.cancel()
            } catch (t: Throwable) {
                PocketNtBus.appendLog("Error: ${t.javaClass.simpleName}: ${t.message}")
            } finally {
                process = null
                client.reset()
                PocketNtBus.setRunning(false)
                stopSelf()
            }
        }
    }

    private fun stopSession() {
        process?.destroy()
        process = null
        runnerJob?.cancel()
        runnerJob = null
        client.reset()
        PocketNtBus.setRunning(false)
    }

    override fun onDestroy() {
        stopSession()
        PocketNtBus.attachClient(null)
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL_ID = "aio_os_pnt_channel"
        private const val NOTIFICATION_ID = 1002
        const val ACTION_START = "com.aioos.app.ACTION_START_PNT"
        const val ACTION_STOP = "com.aioos.app.ACTION_STOP_PNT"
        const val EXTRA_W = "extra_w"
        const val EXTRA_H = "extra_h"
        const val EXTRA_DPI = "extra_dpi"

        fun start(context: Context, width: Int = 1280, height: Int = 720, dpi: Int = 144) {
            val intent = Intent(context, PocketNtService::class.java).apply {
                action = ACTION_START
                putExtra(EXTRA_W, width)
                putExtra(EXTRA_H, height)
                putExtra(EXTRA_DPI, dpi)
            }
            context.startForegroundService(intent)
        }

        fun stop(context: Context) {
            context.startService(Intent(context, PocketNtService::class.java).apply {
                action = ACTION_STOP
            })
        }
    }
}
