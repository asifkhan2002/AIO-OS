package com.aioos.app.vm

import android.graphics.Bitmap
import android.net.LocalSocket
import android.net.LocalSocketAddress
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
import java.io.BufferedInputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * RFB 3.8 VNC client over a local Unix-domain socket (-display vnc=unix:<path>).
 * Supports SecurityType None (1), Raw (0), CopyRect (1), DesktopSize (-223),
 * and outbound PointerEvent (5) + KeyEvent (4).
 */
class VncSocketClient {

    private val _framebuffer = MutableStateFlow<Bitmap?>(null)
    val framebuffer: StateFlow<Bitmap?> = _framebuffer.asStateFlow()

    private val _status = MutableStateFlow("Disconnected")
    val status: StateFlow<String> = _status.asStateFlow()

    private val _fbSize = MutableStateFlow(Pair(640, 480))
    val fbSize: StateFlow<Pair<Int, Int>> = _fbSize.asStateFlow()

    private val _serverClipboard = MutableStateFlow<String?>(null)
    val serverClipboard: StateFlow<String?> = _serverClipboard.asStateFlow()

    private val writeLock = Any()
    @Volatile
    private var outputStream: DataOutputStream? = null

    suspend fun connectAndStream(socketFile: File, onLog: (String) -> Unit) = withContext(Dispatchers.IO) {
        var attempts = 0
        while (currentCoroutineContext().isActive && !socketFile.exists() && attempts < 40) {
            delay(150)
            attempts++
        }
        if (!socketFile.exists()) {
            _status.value = "VNC socket not created: ${socketFile.absolutePath}"
            onLog("VNC error: socket file did not appear.")
            return@withContext
        }

        val socket = LocalSocket()
        try {
            _status.value = "Connecting to local VNC socket..."
            socket.connect(
                LocalSocketAddress(
                    socketFile.absolutePath,
                    LocalSocketAddress.Namespace.FILESYSTEM
                )
            )
            val input = DataInputStream(BufferedInputStream(socket.inputStream, 131072))
            val output = DataOutputStream(socket.outputStream)
            outputStream = output

            // 1. Server ProtocolVersion (12 bytes)
            val versionBytes = ByteArray(12)
            input.readFully(versionBytes)
            val serverVer = String(versionBytes, Charsets.US_ASCII).trim()
            onLog("VNC server handshake: $serverVer")

            output.write("RFB 003.008\n".toByteArray(Charsets.US_ASCII))
            output.flush()

            // 2. Security types
            val numSecTypes = input.readUnsignedByte()
            if (numSecTypes == 0) {
                val errLen = input.readInt()
                val errBytes = ByteArray(errLen)
                input.readFully(errBytes)
                val msg = String(errBytes, Charsets.UTF_8)
                _status.value = "VNC rejected: $msg"
                onLog("VNC rejected: $msg")
                return@withContext
            }
            val secTypes = ByteArray(numSecTypes)
            input.readFully(secTypes)
            if (!secTypes.contains(1.toByte())) {
                _status.value = "VNC server does not offer None(1) auth"
                onLog("VNC error: SecurityType None(1) not supported.")
                return@withContext
            }
            output.writeByte(1)
            output.flush()

            // 3. SecurityResult
            val secResult = input.readInt()
            if (secResult != 0) {
                _status.value = "VNC auth failed ($secResult)"
                onLog("VNC SecurityResult failed: $secResult")
                return@withContext
            }

            // 4. ClientInit (shared = 1)
            output.writeByte(1)
            output.flush()

            // 5. ServerInit
            var fbWidth = input.readUnsignedShort().coerceAtLeast(1)
            var fbHeight = input.readUnsignedShort().coerceAtLeast(1)
            val serverPixelFormat = ByteArray(16)
            input.readFully(serverPixelFormat)
            val nameLen = input.readInt()
            val nameBytes = ByteArray(nameLen)
            input.readFully(nameBytes)
            val desktopName = String(nameBytes, Charsets.UTF_8)
            _fbSize.value = Pair(fbWidth, fbHeight)
            onLog("VNC connected: '$desktopName' (${fbWidth}x${fbHeight})")
            _status.value = "Connected (${fbWidth}x${fbHeight})"

            // 6. SetPixelFormat: 32bpp, depth 24, little-endian, true-color, BGRX
            val setPf = ByteBuffer.allocate(20).order(ByteOrder.BIG_ENDIAN).apply {
                put(0.toByte())
                put(0.toByte()); put(0.toByte()); put(0.toByte())
                put(32.toByte())
                put(24.toByte())
                put(0.toByte())
                put(1.toByte())
                putShort(255.toShort())
                putShort(255.toShort())
                putShort(255.toShort())
                put(16.toByte())
                put(8.toByte())
                put(0.toByte())
                put(0.toByte()); put(0.toByte()); put(0.toByte())
            }.array()

            // 7. SetEncodings: CopyRect (1), Raw (0), DesktopSize (-223)
            val setEnc = ByteBuffer.allocate(16).order(ByteOrder.BIG_ENDIAN).apply {
                put(2.toByte())
                put(0.toByte())
                putShort(3.toShort())
                putInt(1)       // CopyRect
                putInt(0)       // Raw
                putInt(-223)    // DesktopSize
            }.array()

            synchronized(writeLock) {
                output.write(setPf)
                output.write(setEnc)
                output.flush()
            }

            var bmpA = Bitmap.createBitmap(fbWidth, fbHeight, Bitmap.Config.ARGB_8888)
            var bmpB = Bitmap.createBitmap(fbWidth, fbHeight, Bitmap.Config.ARGB_8888)
            var useA = true
            var pixels = IntArray(fbWidth * fbHeight)
            var incremental = 0

            while (currentCoroutineContext().isActive) {
                val req = ByteBuffer.allocate(10).order(ByteOrder.BIG_ENDIAN).apply {
                    put(3.toByte())
                    put(incremental.toByte())
                    putShort(0)
                    putShort(0)
                    putShort(fbWidth.toShort())
                    putShort(fbHeight.toShort())
                }.array()
                synchronized(writeLock) {
                    output.write(req)
                    output.flush()
                }
                incremental = 1

                val msgType = input.readUnsignedByte()
                when (msgType) {
                    0 -> { // FramebufferUpdate
                        input.readUnsignedByte()
                        val numRects = input.readUnsignedShort()
                        for (r in 0 until numRects) {
                            val rx = input.readUnsignedShort()
                            val ry = input.readUnsignedShort()
                            val rw = input.readUnsignedShort()
                            val rh = input.readUnsignedShort()
                            val encoding = input.readInt()

                            when (encoding) {
                                -223 -> { // DesktopSize
                                    fbWidth = rw.coerceAtLeast(1)
                                    fbHeight = rh.coerceAtLeast(1)
                                    bmpA = Bitmap.createBitmap(fbWidth, fbHeight, Bitmap.Config.ARGB_8888)
                                    bmpB = Bitmap.createBitmap(fbWidth, fbHeight, Bitmap.Config.ARGB_8888)
                                    pixels = IntArray(fbWidth * fbHeight)
                                    incremental = 0
                                    _fbSize.value = Pair(fbWidth, fbHeight)
                                    _status.value = "Connected (${fbWidth}x${fbHeight})"
                                    onLog("VNC DesktopSize changed to ${fbWidth}x${fbHeight}")
                                }
                                1 -> { // CopyRect
                                    val srcX = input.readUnsignedShort()
                                    val srcY = input.readUnsignedShort()
                                    val copyBuf = IntArray(rw * rh)
                                    for (row in 0 until rh) {
                                        val sy = srcY + row
                                        if (sy < fbHeight) {
                                            for (col in 0 until rw) {
                                                val sx = srcX + col
                                                if (sx < fbWidth) {
                                                    copyBuf[row * rw + col] = pixels[sy * fbWidth + sx]
                                                }
                                            }
                                        }
                                    }
                                    for (row in 0 until rh) {
                                        val dy = ry + row
                                        if (dy < fbHeight) {
                                            for (col in 0 until rw) {
                                                val dx = rx + col
                                                if (dx < fbWidth) {
                                                    pixels[dy * fbWidth + dx] = copyBuf[row * rw + col]
                                                }
                                            }
                                        }
                                    }
                                }
                                0 -> { // Raw
                                    val rectBytes = ByteArray(rw * rh * 4)
                                    input.readFully(rectBytes)
                                    val buf = ByteBuffer.wrap(rectBytes).order(ByteOrder.LITTLE_ENDIAN)
                                    for (row in 0 until rh) {
                                        val dstY = ry + row
                                        if (dstY >= fbHeight) {
                                            buf.position(buf.position() + rw * 4)
                                            continue
                                        }
                                        val rowOffset = dstY * fbWidth
                                        for (col in 0 until rw) {
                                            val px = buf.int
                                            val dstX = rx + col
                                            if (dstX < fbWidth) {
                                                pixels[rowOffset + dstX] = px or (0xFF shl 24)
                                            }
                                        }
                                    }
                                }
                                else -> onLog("VNC unsupported encoding: $encoding")
                            }
                        }
                        val targetBmp = if (useA) bmpA else bmpB
                        useA = !useA
                        targetBmp.setPixels(pixels, 0, fbWidth, 0, 0, fbWidth, fbHeight)
                        _framebuffer.value = targetBmp
                    }
                    1 -> {
                        input.readUnsignedByte()
                        input.readUnsignedShort()
                        val nColors = input.readUnsignedShort()
                        input.skipBytes(nColors * 6)
                    }
                    2 -> { /* Bell */ }
                    3 -> {
                        input.readUnsignedByte(); input.readUnsignedShort()
                        val len = input.readInt().coerceIn(0, 65536)
                        if (len > 0) {
                            val bytes = ByteArray(len)
                            input.readFully(bytes)
                            val text = String(bytes, Charsets.ISO_8859_1)
                            _serverClipboard.value = text
                        }
                    }
                    else -> {
                        onLog("VNC unknown message type: $msgType")
                        break
                    }
                }
                delay(16) // Smooth ~60 FPS cap without excessive TCG overhead
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            _status.value = "VNC error: ${t.message}"
            onLog("VNC error: ${t.javaClass.simpleName}: ${t.message}")
        } finally {
            outputStream = null
            runCatching { socket.close() }
        }
    }

    fun sendPointerEvent(scope: CoroutineScope, x: Int, y: Int, buttonMask: Int) {
        val out = outputStream ?: return
        val (w, h) = _fbSize.value
        val clampedX = x.coerceIn(0, (w - 1).coerceAtLeast(0))
        val clampedY = y.coerceIn(0, (h - 1).coerceAtLeast(0))
        scope.launch(Dispatchers.IO) {
            val pkt = ByteBuffer.allocate(6).order(ByteOrder.BIG_ENDIAN).apply {
                put(5.toByte())
                put(buttonMask.toByte())
                putShort(clampedX.toShort())
                putShort(clampedY.toShort())
            }.array()
            runCatching {
                synchronized(writeLock) {
                    out.write(pkt)
                    out.flush()
                }
            }
        }
    }

    fun sendPointerClick(scope: CoroutineScope, x: Int, y: Int, buttonMask: Int) {
        val out = outputStream ?: return
        val (w, h) = _fbSize.value
        val clampedX = x.coerceIn(0, (w - 1).coerceAtLeast(0))
        val clampedY = y.coerceIn(0, (h - 1).coerceAtLeast(0))
        scope.launch(Dispatchers.IO) {
            fun writeMask(mask: Int) {
                val pkt = ByteBuffer.allocate(6).order(ByteOrder.BIG_ENDIAN).apply {
                    put(5.toByte())
                    put(mask.toByte())
                    putShort(clampedX.toShort())
                    putShort(clampedY.toShort())
                }.array()
                synchronized(writeLock) {
                    out.write(pkt)
                    out.flush()
                }
            }
            runCatching {
                writeMask(0)
                kotlinx.coroutines.delay(10)
                writeMask(buttonMask)
                kotlinx.coroutines.delay(30)
                writeMask(0)
            }
        }
    }

    fun sendKeyEvent(scope: CoroutineScope, keysym: Int, down: Boolean) {
        val out = outputStream ?: return
        scope.launch(Dispatchers.IO) {
            val pkt = ByteBuffer.allocate(8).order(ByteOrder.BIG_ENDIAN).apply {
                put(4.toByte())
                put(if (down) 1.toByte() else 0.toByte())
                putShort(0)
                putInt(keysym)
            }.array()
            runCatching {
                synchronized(writeLock) {
                    out.write(pkt)
                    out.flush()
                }
            }
        }
    }

    fun sendKeyTap(scope: CoroutineScope, keysym: Int) {
        val out = outputStream ?: return
        scope.launch(Dispatchers.IO) {
            runCatching {
                val downPkt = ByteBuffer.allocate(8).order(ByteOrder.BIG_ENDIAN).apply {
                    put(4.toByte()); put(1.toByte()); putShort(0); putInt(keysym)
                }.array()
                val upPkt = ByteBuffer.allocate(8).order(ByteOrder.BIG_ENDIAN).apply {
                    put(4.toByte()); put(0.toByte()); putShort(0); putInt(keysym)
                }.array()
                synchronized(writeLock) {
                    out.write(downPkt)
                    out.flush()
                }
                delay(25)
                synchronized(writeLock) {
                    out.write(upPkt)
                    out.flush()
                }
            }
        }
    }

    fun sendKeyCombo(scope: CoroutineScope, vararg keysyms: Int) {
        val out = outputStream ?: return
        if (keysyms.isEmpty()) return
        scope.launch(Dispatchers.IO) {
            runCatching {
                for (ks in keysyms) {
                    val downPkt = ByteBuffer.allocate(8).order(ByteOrder.BIG_ENDIAN).apply {
                        put(4.toByte()); put(1.toByte()); putShort(0); putInt(ks)
                    }.array()
                    synchronized(writeLock) {
                        out.write(downPkt)
                        out.flush()
                    }
                    delay(12)
                }
                delay(20)
                for (ks in keysyms.reversed()) {
                    val upPkt = ByteBuffer.allocate(8).order(ByteOrder.BIG_ENDIAN).apply {
                        put(4.toByte()); put(0.toByte()); putShort(0); putInt(ks)
                    }.array()
                    synchronized(writeLock) {
                        out.write(upPkt)
                        out.flush()
                    }
                    delay(12)
                }
            }
        }
    }

    fun sendClientCutText(scope: CoroutineScope, text: String) {
        val out = outputStream ?: return
        scope.launch(Dispatchers.IO) {
            val bytes = text.toByteArray(Charsets.ISO_8859_1)
            val pkt = ByteBuffer.allocate(8 + bytes.size).order(ByteOrder.BIG_ENDIAN).apply {
                put(6.toByte())
                put(0.toByte()); put(0.toByte()); put(0.toByte())
                putInt(bytes.size)
                put(bytes)
            }.array()
            runCatching {
                synchronized(writeLock) {
                    out.write(pkt)
                    out.flush()
                }
            }
        }
    }

    fun typeText(scope: CoroutineScope, text: String) {
        val out = outputStream ?: return
        scope.launch(Dispatchers.IO) {
            runCatching {
                for (ch in text.take(512)) {
                    val ks = VncKeySyms.fromChar(ch) ?: continue
                    val needShift = ch.isUpperCase() || ch in "~!@#$%^&*()_+{}|:\"<>?"
                    synchronized(writeLock) {
                        if (needShift) {
                            val sp = ByteBuffer.allocate(8).order(ByteOrder.BIG_ENDIAN).apply {
                                put(4.toByte()); put(1.toByte()); putShort(0); putInt(VncKeySyms.SHIFT_L)
                            }.array()
                            out.write(sp)
                        }
                        val downPkt = ByteBuffer.allocate(8).order(ByteOrder.BIG_ENDIAN).apply {
                            put(4.toByte()); put(1.toByte()); putShort(0); putInt(ks)
                        }.array()
                        val upPkt = ByteBuffer.allocate(8).order(ByteOrder.BIG_ENDIAN).apply {
                            put(4.toByte()); put(0.toByte()); putShort(0); putInt(ks)
                        }.array()
                        out.write(downPkt)
                        out.write(upPkt)
                        if (needShift) {
                            val sr = ByteBuffer.allocate(8).order(ByteOrder.BIG_ENDIAN).apply {
                                put(4.toByte()); put(0.toByte()); putShort(0); putInt(VncKeySyms.SHIFT_L)
                            }.array()
                            out.write(sr)
                        }
                        out.flush()
                    }
                    kotlinx.coroutines.delay(12)
                }
            }
        }
    }

    fun reset() {
        outputStream = null
        _framebuffer.value = null
        _status.value = "Disconnected"
    }
}
