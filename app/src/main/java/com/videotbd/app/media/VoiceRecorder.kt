package com.videotbd.app.media

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import java.io.File
import java.io.RandomAccessFile
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.sqrt

/**
 * Voice-over recording: 48 kHz mono 16-bit PCM into a WAV file in files/recordings. [onLevel] gets the
 * level (0..1, from -60..0 dBFS RMS) about 20 times a second, on the recording thread.
 */
class VoiceRecorder(private val context: Context) {
    private var record: AudioRecord? = null
    private var thread: Thread? = null
    @Volatile private var running = false
    var file: File? = null
        private set
    @Volatile var frames = 0L
        private set

    @SuppressLint("MissingPermission")
    fun start(onLevel: (Float) -> Unit) {
        val dir = File(context.filesDir, "recordings").apply { mkdirs() }
        val out = File(dir, "voiceover_${System.currentTimeMillis()}.wav")
        file = out
        val minBuf = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val rec = AudioRecord(MediaRecorder.AudioSource.MIC, RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, max(minBuf, RATE / 5))
        check(rec.state == AudioRecord.STATE_INITIALIZED) { "The microphone is busy" }
        record = rec
        running = true
        frames = 0
        rec.startRecording()
        thread = Thread({
            RandomAccessFile(out, "rw").use { raf ->
                raf.setLength(0)
                raf.write(ByteArray(44)) // header written at the end
                val buf = ShortArray(RATE / 20)
                val bytes = ByteArray(buf.size * 2)
                while (running) {
                    val n = rec.read(buf, 0, buf.size)
                    if (n <= 0) continue
                    var sum = 0.0
                    for (i in 0 until n) {
                        val s = buf[i].toInt()
                        sum += s * s.toDouble()
                        bytes[i * 2] = (s and 0xFF).toByte()
                        bytes[i * 2 + 1] = ((s shr 8) and 0xFF).toByte()
                    }
                    raf.write(bytes, 0, n * 2)
                    frames += n
                    val rms = sqrt(sum / n) / 32768.0
                    val db = if (rms > 0) 20 * log10(rms) else -96.0
                    onLevel(((db + 60) / 60).toFloat().coerceIn(0f, 1f))
                }
                writeHeader(raf, frames)
            }
        }, "voiceover").apply { start() }
    }

    /** Stops and returns the file and its duration in µs. */
    fun stop(): Pair<File, Long>? {
        running = false
        thread?.join(2000)
        try {
            record?.stop()
        } catch (_: Exception) {
        }
        record?.release()
        record = null
        val f = file ?: return null
        return f to frames * 1_000_000L / RATE
    }

    private fun writeHeader(raf: RandomAccessFile, frames: Long) {
        val dataLen = frames * 2
        fun le32(v: Long) = byteArrayOf((v and 0xFF).toByte(), ((v shr 8) and 0xFF).toByte(), ((v shr 16) and 0xFF).toByte(), ((v shr 24) and 0xFF).toByte())
        fun le16(v: Int) = byteArrayOf((v and 0xFF).toByte(), ((v shr 8) and 0xFF).toByte())
        raf.seek(0)
        raf.write("RIFF".toByteArray()); raf.write(le32(36 + dataLen)); raf.write("WAVE".toByteArray())
        raf.write("fmt ".toByteArray()); raf.write(le32(16)); raf.write(le16(1)); raf.write(le16(1))
        raf.write(le32(RATE.toLong())); raf.write(le32(RATE * 2L)); raf.write(le16(2)); raf.write(le16(16))
        raf.write("data".toByteArray()); raf.write(le32(dataLen))
    }

    companion object {
        const val RATE = 48_000
    }
}
