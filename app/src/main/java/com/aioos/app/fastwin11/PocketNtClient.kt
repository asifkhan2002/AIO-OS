package com.aioos.app.fastwin11

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Rect
import android.net.LocalSocket
import android.net.LocalSocketAddress
import android.system.Os
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.FileDescriptor
import java.io.FileInputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.IntBuffer
import java.nio.channels.FileChannel

/**
 * Connects to libpocketnt.so's abstract Unix socket, maps its shared-memory framebuffer,
 * and forwards mouse/keyboard input lines.
 */
class PocketNtClient {

    private val _framebuffer = MutableStateFlow<Bitmap?>(null)
    val framebuffer: StateFlow<Bitmap?> = _framebuffer.asStateFlow()

    private val _status = MutableStateFlow("Disconnected")
    val status: StateFlow<String> = _status.asStateFlow()

    private var shared: IntBuffer? = null
    private var frame: Bitmap? = null
    private var next: Bitmap? = null
    private var lastRect = Rect()
    private var stride = 0
    private var rowBuf = IntArray(0)

    private val writeLock = Any()
    @Volatile
    private var outStream: OutputStream? = null

    suspend fun connectAndStream(
        socketName: String,
        width: Int,
        height: Int,
        dpi: Int,
        onLog: (String) -> Unit
    ) = withContext(Dispatchers.IO) {
        delay(250)
        var attempts = 0
        while (currentCoroutineContext().isActive && attempts < 40) {
            val sock = LocalSocket(LocalSocket.SOCKET_STREAM)
            try {
                _status.value = "Connecting to Fast Win11 session..."
                sock.connect(LocalSocketAddress(socketName, LocalSocketAddress.Namespace.ABSTRACT))
                val out = sock.outputStream
                outStream = out
                synchronized(writeLock) {
                    out.write("z $width $height $dpi\ng\n".toByteArray(Charsets.UTF_8))
                    out.flush()
                }
                _status.value = "Connected (${width}x${height})"
                onLog("PocketNT session connected on @$socketName")
                readLoop(sock, onLog)
                break
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                attempts++
                _status.value = "Waiting for Win11 desktop ($attempts)..."
                runCatching { sock.close() }
                delay(150)
            } finally {
                outStream = null
            }
        }
    }

    private suspend fun readLoop(sock: LocalSocket, onLog: (String) -> Unit) {
        val input = sock.inputStream
        val lineBuf = ByteArrayOutputStream()
        val buf = ByteArray(8192)
        var pendingFd: FileDescriptor? = null

        while (currentCoroutineContext().isActive) {
            val n = input.read(buf)
            if (n <= 0) break
            val anc = sock.ancillaryFileDescriptors
            if (!anc.isNullOrEmpty()) {
                pendingFd = anc[0]
            }
            for (i in 0 until n) {
                if (buf[i] != '\n'.code.toByte()) {
                    lineBuf.write(buf[i].toInt())
                    continue
                }
                val line = lineBuf.toString(Charsets.UTF_8.name())
                lineBuf.reset()
                if (line.startsWith("f ")) {
                    mapSharedFrame(line, pendingFd)
                    pendingFd = null
                } else {
                    handleCommand(line, onLog)
                }
            }
        }
    }

    private fun mapSharedFrame(line: String, fd: FileDescriptor?) {
        if (fd == null) return
        val v = line.substring(2).split(" ").mapNotNull { it.toIntOrNull() }
        if (v.size < 4) return
        val w = v[0].coerceAtLeast(1)
        val h = v[1].coerceAtLeast(1)
        val rowBytes = v[2]
        val offset = v[3]

        try {
            FileInputStream(fd).use { fis ->
                val mapped = fis.channel.map(FileChannel.MapMode.READ_ONLY, 0, offset + rowBytes.toLong() * h)
                mapped.position(offset)
                shared = mapped.slice().order(ByteOrder.LITTLE_ENDIAN).asIntBuffer()
            }
        } finally {
            runCatching { Os.close(fd) }
        }

        stride = rowBytes / 4
        next = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).apply { setHasAlpha(false) }
        frame = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).apply { setHasAlpha(false) }
        lastRect = Rect()
    }

    private fun handleCommand(line: String, onLog: (String) -> Unit) {
        if (line.startsWith("d ")) {
            val v = line.substring(2).split(" ").mapNotNull { it.toIntOrNull() }
            if (v.size >= 4) copyDirty(v[0], v[1], v[2], v[3])
        } else if (line.startsWith("x ")) {
            onLog("PocketNT session ended ($line)")
            _status.value = "Session ended"
        }
    }

    private fun copyDirty(x: Int, y: Int, w: Int, h: Int) {
        val sh = shared ?: return
        val curFrame = frame ?: return
        val nxt = next ?: return
        if (w <= 0 || h <= 0) return

        val needed = w * h
        if (rowBuf.size < needed) rowBuf = IntArray(needed)
        for (j in 0 until h) {
            sh.position((y + j) * stride + x)
            sh.get(rowBuf, j * w, w)
        }
        val changed = Rect(x, y, x + w, y + h)
        if (!lastRect.isEmpty) {
            val c = Canvas(nxt)
            c.clipRect(lastRect)
            c.clipOutRect(changed)
            c.drawBitmap(curFrame, 0f, 0f, null)
        }
        nxt.setPixels(rowBuf, 0, w, x, y, w, h)
        frame = nxt
        next = curFrame
        lastRect = changed
        _framebuffer.value = nxt.copy(Bitmap.Config.ARGB_8888, false)
    }

    fun sendLine(scope: CoroutineScope, line: String) {
        val out = outStream ?: return
        scope.launch(Dispatchers.IO) {
            runCatching {
                synchronized(writeLock) {
                    out.write("$line\n".toByteArray(Charsets.UTF_8))
                    out.flush()
                }
            }
        }
    }

    fun reset() {
        outStream = null
        _framebuffer.value = null
        _status.value = "Disconnected"
    }
}
