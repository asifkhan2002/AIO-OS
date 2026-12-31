package com.aioos.app.vm

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream

/**
 * Streams 44.1kHz 16-bit stereo PCM from QEMU's `-audiodev wav,id=snd0,path=<fifo>`
 * into Android's AudioTrack.
 */
class QemuAudioPlayer {

    @Volatile
    var isMuted: Boolean = false

    fun createFifo(fifoFile: File, onLog: (String) -> Unit): Boolean {
        if (fifoFile.exists()) {
            fifoFile.delete()
        }
        return try {
            val proc = ProcessBuilder("mkfifo", fifoFile.absolutePath)
                .redirectErrorStream(true)
                .start()
            val code = proc.waitFor()
            if (code == 0 && fifoFile.exists()) {
                true
            } else {
                val err = proc.inputStream.bufferedReader().readText().trim()
                onLog("Audio FIFO mkfifo failed ($code): $err")
                false
            }
        } catch (t: Throwable) {
            onLog("Audio FIFO unavailable: ${t.message}")
            false
        }
    }

    suspend fun streamFromFifo(fifoFile: File, onLog: (String) -> Unit) = withContext(Dispatchers.IO) {
        val sampleRate = 44100
        val channelConfig = AudioFormat.CHANNEL_OUT_STEREO
        val encoding = AudioFormat.ENCODING_PCM_16BIT
        val minBuf = AudioTrack.getMinBufferSize(sampleRate, channelConfig, encoding)
            .coerceAtLeast(8192)

        val audioTrack = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE)
                    .build()
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setEncoding(encoding)
                    .setSampleRate(sampleRate)
                    .setChannelMask(channelConfig)
                    .build()
            )
            .setBufferSizeInBytes(minBuf * 2)
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()

        try {
            // Opening a FIFO for reading blocks until QEMU opens it for writing
            FileInputStream(fifoFile).use { fis ->
                // Skip 44-byte RIFF/WAVE header written by QEMU wav audiodev
                val header = ByteArray(44)
                var headerRead = 0
                while (headerRead < 44 && currentCoroutineContext().isActive) {
                    val n = fis.read(header, headerRead, 44 - headerRead)
                    if (n < 0) break
                    headerRead += n
                }
                if (headerRead < 44) {
                    onLog("Audio stream ended before WAV header.")
                    return@withContext
                }

                audioTrack.play()
                onLog("AudioTrack streaming 44.1kHz stereo PCM")

                val buf = ByteArray(4096)
                while (currentCoroutineContext().isActive) {
                    val n = fis.read(buf)
                    if (n < 0) break
                    if (n > 0) {
                        if (isMuted) {
                            buf.fill(0, 0, n)
                        }
                        audioTrack.write(buf, 0, n)
                    }
                }
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            onLog("AudioTrack error: ${t.message}")
        } finally {
            runCatching {
                audioTrack.stop()
                audioTrack.release()
            }
        }
    }
}
