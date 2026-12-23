package com.videotbd.ai

import android.content.Context
import androidx.test.platform.app.InstrumentationRegistry
import com.videotbd.core.MediaItem
import com.videotbd.core.MediaKind
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

/** Test audio: the jfk.wav asset and generated WAV files. */
object TestAudio {
    val context: Context get() = InstrumentationRegistry.getInstrumentation().targetContext

    /** 16-bit PCM WAV from the test assets as float mono. */
    fun asset(name: String): Pair<FloatArray, Int> {
        val bytes = InstrumentationRegistry.getInstrumentation().context.assets.open(name).use { it.readBytes() }
        val b = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        var pos = 12
        var rate = 0
        var channels = 1
        while (pos + 8 <= bytes.size) {
            val id = String(bytes, pos, 4)
            val size = b.getInt(pos + 4)
            if (id == "fmt ") {
                channels = b.getShort(pos + 10).toInt()
                rate = b.getInt(pos + 12)
            } else if (id == "data") {
                val n = size / 2 / channels
                return FloatArray(n) { b.getShort(pos + 8 + it * 2 * channels).toFloat() / 32768f } to rate
            }
            pos += 8 + size + (size and 1)
        }
        error("no data chunk")
    }

    /** Writes mono 16-bit PCM WAV into the app's files and returns it as a MediaItem. */
    fun wavMedia(name: String, samples: FloatArray, rate: Int): MediaItem {
        val f = File(context.filesDir, name)
        val data = ByteBuffer.allocate(44 + samples.size * 2).order(ByteOrder.LITTLE_ENDIAN)
        data.put("RIFF".toByteArray()).putInt(36 + samples.size * 2).put("WAVE".toByteArray())
        data.put("fmt ".toByteArray()).putInt(16).putShort(1).putShort(1).putInt(rate).putInt(rate * 2).putShort(2).putShort(16)
        data.put("data".toByteArray()).putInt(samples.size * 2)
        for (s in samples) data.putShort((s.coerceIn(-1f, 1f) * 32767).toInt().toShort())
        f.writeBytes(data.array())
        return MediaItem(uri = "file://${f.path}", name = name, kind = MediaKind.AUDIO, durationUs = samples.size * 1_000_000L / rate, hasAudio = true)
    }

    fun jfk(): MediaItem {
        val (x, rate) = asset("jfk.wav")
        return wavMedia("jfk.wav", x, rate)
    }

    /** jfk.wav with white noise at [noiseDb] dBFS RMS throughout and 3 s of noise after it. */
    fun noisyJfk(noiseDb: Double = -35.0): MediaItem {
        val (x, rate) = asset("jfk.wav")
        val random = Random(1)
        val amp = Math.pow(10.0, noiseDb / 20) * sqrt(3.0)
        val out = FloatArray(x.size + rate * 3) { ((random.nextDouble() * 2 - 1) * amp).toFloat() }
        for (i in x.indices) out[i] += x[i]
        return wavMedia("jfk_noisy.wav", out, rate)
    }

    fun sine(freq: Double, rate: Int, seconds: Double, amp: Double): FloatArray =
        FloatArray((rate * seconds).toInt()) { (amp * sin(2 * PI * freq * it / rate)).toFloat() }

    /** A click every half second (120 BPM) from 0.25 s. */
    fun clickTrack(rate: Int, seconds: Int): FloatArray {
        val x = FloatArray(rate * seconds)
        val period = rate * 60.0 / 120.0
        var t = 0.25 * rate
        while (t < x.size - 2000) {
            for (i in 0 until 1500) x[t.toInt() + i] += (0.8 * sin(2 * PI * 1500.0 * i / rate) * exp(-i / 200.0)).toFloat()
            t += period
        }
        return x
    }
}
