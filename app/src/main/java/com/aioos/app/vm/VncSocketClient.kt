package com.aioos.app.vm

import android.graphics.Bitmap
import android.net.LocalSocket
import android.net.LocalSocketAddress
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import java.io.BufferedInputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Minimal RFB 3.8 VNC client over a local Unix-domain socket (-display vnc=unix:<path>).
 * Supports SecurityType None (1) and Raw encoding (0) with 32bpp little-endian BGRA pixels.
 */
class VncSocketClient {

    private val _framebuffer = MutableStateFlow<Bitmap?>(null)
    val framebuffer: StateFlow<Bitmap?> = _framebuffer.asStateFlow()

    private val _status = MutableStateFlow("Disconnected")
    val status: StateFlow<String> = _status.asStateFlow()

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
            val input = DataInputStream(BufferedInputStream(socket.inputStream, 65536))
            val output = DataOutputStream(socket.outputStream)

            // 1. Server ProtocolVersion (12 bytes, e.g. "RFB 003.008\n")
            val versionBytes = ByteArray(12)
            input.readFully(versionBytes)
            val serverVer = String(versionBytes, Charsets.US_ASCII).trim()
            onLog("VNC server handshake: $serverVer")

            // Reply with RFB 003.008\n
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
                onLog("VNC error: SecurityType None(1) not supported by server.")
                return@withContext
            }
            output.writeByte(1) // Select None
            output.flush()

            // 3. SecurityResult (RFB 3.8)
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
            var fbWidth = input.readUnsignedShort()
            var fbHeight = input.readUnsignedShort()
            val serverPixelFormat = ByteArray(16)
            input.readFully(serverPixelFormat)
            val nameLen = input.readInt()
            val nameBytes = ByteArray(nameLen)
            input.readFully(nameBytes)
            val desktopName = String(nameBytes, Charsets.UTF_8)
            onLog("VNC connected: '$desktopName' (${fbWidth}x${fbHeight})")
            _status.value = "Connected (${fbWidth}x${fbHeight})"

            // 6. SetPixelFormat: 32bpp, depth 24, little-endian, true-color, BGRX (matches ARGB_8888 LE)
            val setPf = ByteBuffer.allocate(20).order(ByteOrder.BIG_ENDIAN).apply {
                put(0.toByte()) // message-type = SetPixelFormat
                put(0.toByte()); put(0.toByte()); put(0.toByte()) // padding
                put(32.toByte()) // bits-per-pixel
                put(24.toByte()) // depth
                put(0.toByte())  // big-endian-flag = 0 (little endian)
                put(1.toByte())  // true-colour-flag = 1
                putShort(255.toShort()) // red-max
                putShort(255.toShort()) // green-max
                putShort(255.toShort()) // blue-max
                put(16.toByte()) // red-shift
                put(8.toByte())  // green-shift
                put(0.toByte())  // blue-shift
                put(0.toByte()); put(0.toByte()); put(0.toByte()) // padding
            }.array()
            output.write(setPf)

            // 7. SetEncodings: Raw (0) and DesktopSize (-223)
            val setEnc = ByteBuffer.allocate(12).order(ByteOrder.BIG_ENDIAN).apply {
                put(2.toByte()) // message-type = SetEncodings
                put(0.toByte()) // padding
                putShort(2.toShort()) // number-of-encodings
                putInt(0)       // Raw
                putInt(-223)    // DesktopSize pseudo-encoding
            }.array()
            output.write(setEnc)
            output.flush()

            var bitmap = Bitmap.createBitmap(fbWidth, fbHeight, Bitmap.Config.ARGB_8888)
            var pixels = IntArray(fbWidth * fbHeight)
            var incremental = 0

            while (currentCoroutineContext().isActive) {
                // Request FramebufferUpdate
                val req = ByteBuffer.allocate(10).order(ByteOrder.BIG_ENDIAN).apply {
                    put(3.toByte()) // FramebufferUpdateRequest
                    put(incremental.toByte())
                    putShort(0)
                    putShort(0)
                    putShort(fbWidth.toShort())
                    putShort(fbHeight.toShort())
                }.array()
                output.write(req)
                output.flush()
                incremental = 1

                val msgType = input.readUnsignedByte()
                when (msgType) {
                    0 -> { // FramebufferUpdate
                        input.readUnsignedByte() // padding
                        val numRects = input.readUnsignedShort()
                        for (r in 0 until numRects) {
                            val rx = input.readUnsignedShort()
                            val ry = input.readUnsignedShort()
                            val rw = input.readUnsignedShort()
                            val rh = input.readUnsignedShort()
                            val encoding = input.readInt()

                            if (encoding == -223) { // DesktopSize
                                fbWidth = rw.coerceAtLeast(1)
                                fbHeight = rh.coerceAtLeast(1)
                                bitmap = Bitmap.createBitmap(fbWidth, fbHeight, Bitmap.Config.ARGB_8888)
                                pixels = IntArray(fbWidth * fbHeight)
                                incremental = 0
                                _status.value = "Connected (${fbWidth}x${fbHeight})"
                                onLog("VNC DesktopSize changed to ${fbWidth}x${fbHeight}")
                            } else if (encoding == 0) { // Raw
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
                            } else {
                                onLog("VNC unsupported encoding: $encoding")
                            }
                        }
                        bitmap.setPixels(pixels, 0, fbWidth, 0, 0, fbWidth, fbHeight)
                        _framebuffer.value = bitmap.copy(Bitmap.Config.ARGB_8888, false)
                    }
                    1 -> { // SetColourMapEntries
                        input.readUnsignedByte()
                        input.readUnsignedShort()
                        val nColors = input.readUnsignedShort()
                        input.skipBytes(nColors * 6)
                    }
                    2 -> { /* Bell */ }
                    3 -> { // ServerCutText
                        input.readUnsignedByte(); input.readUnsignedShort()
                        val len = input.readInt()
                        input.skipBytes(len)
                    }
                    else -> {
                        onLog("VNC unknown message type: $msgType")
                        break
                    }
                }
                delay(33) // ~30 FPS poll cap
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            _status.value = "VNC error: ${t.message}"
            onLog("VNC error: ${t.javaClass.simpleName}: ${t.message}")
        } finally {
            runCatching { socket.close() }
        }
    }

    fun reset() {
        _framebuffer.value = null
        _status.value = "Disconnected"
    }
}
