package com.videotbd.engine.audio

import android.media.MediaCodec
import android.media.MediaExtractor
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.videotbd.engine.audio.TestMedia.context
import com.videotbd.engine.audio.TestMedia.file
import com.videotbd.nativelib.AudioCleaner
import org.junit.Test
import org.junit.runner.RunWith
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs

/** Measurements behind constants in the engine (logged; nothing asserted). */
@RunWith(AndroidJUnit4::class)
class DiagnosticsTest {
    private val tag = "AudioDiag"

    @Test
    fun aacTiming() {
        for (rate in listOf(44_100, 48_000)) {
            val f = TestMedia.writeAac(file("diag$rate.m4a"), TestMedia.clicks(rate, 3.0, listOf(1.0), ch = 2), rate, 2)
            val bytes = f.readBytes()
            val i = String(bytes, Charsets.ISO_8859_1).indexOf("elst")
            if (i >= 0) {
                val b = ByteBuffer.wrap(bytes).order(ByteOrder.BIG_ENDIAN)
                val ver = bytes[i + 4].toInt()
                val n = b.getInt(i + 8)
                val sb = StringBuilder()
                var p = i + 12
                repeat(n) {
                    if (ver == 1) {
                        sb.append("[dur ${b.getLong(p)} media ${b.getLong(p + 8)}] "); p += 20
                    } else {
                        sb.append("[dur ${b.getInt(p)} media ${b.getInt(p + 4)}] "); p += 12
                    }
                }
                Log.i(tag, "$rate elst v$ver: $sb")
            } else Log.i(tag, "$rate: no elst")
            val ex = MediaExtractor()
            ex.setDataSource(f.path)
            val fmt = ex.getTrackFormat(0)
            Log.i(tag, "$rate format: $fmt")
            ex.selectTrack(0)
            val times = (0 until 4).map { val t = ex.sampleTime; ex.advance(); t }
            Log.i(tag, "$rate first sample times $times")
            ex.release()
            // Raw decode: index of the click in decoded output, and the first output pts.
            val d = PcmDecoder(context, "file://${f.path}")
            var idx = 0L
            var best = 0f
            var bestAt = 0L
            var total = 0L
            while (true) {
                val c = d.read() ?: break
                for (k in 0 until c.size / 2) {
                    if (abs(c[2 * k]) > best) {
                        best = abs(c[2 * k]); bestAt = idx + k
                    }
                }
                idx += c.size / 2
                total += c.size / 2
            }
            Log.i(tag, "$rate PcmDecoder: click at decoded frame $bestAt (expected $rate), total $total frames (expected ${3 * rate})")
            d.close()
        }
    }

    @Test
    fun cleanerLatency() {
        val bytes = InstrumentationRegistry.getInstrumentation().context.assets.open("jfk.wav").use { it.readBytes() }
        val n16 = (bytes.size - 44) / 2
        val b = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        val x16 = FloatArray(n16) { b.getShort(44 + 2 * it) / 32768f }
        val x = com.videotbd.nativelib.Resampler(1, 16_000, 48_000).use { it.process(x16) + it.flush() }
        for (strength in listOf(1f, 0f, 0.5f)) {
            val y = x.copyOf()
            AudioCleaner(1).use { c ->
                c.configure(strength, false)
                var p = 0
                while (p < y.size) {
                    val k = minOf(1024, y.size - p)
                    val blk = y.copyOfRange(p, p + k)
                    c.process(blk, k)
                    System.arraycopy(blk, 0, y, p, k)
                    p += k
                }
            }
            var bestLag = 0
            var best = -1e30
            for (lag in 0..3000 step 2) {
                var s = 0.0
                for (i in 48_000 until 400_000 step 3) s += x[i] * y[i + lag]
                if (s > best) {
                    best = s; bestLag = lag
                }
            }
            Log.i(tag, "cleaner strength $strength: output lags input by $bestLag frames")
        }
    }

    @Test
    fun costBreakdown() {
        val secs = 30.0
        val aac = TestMedia.writeAac(file("cb.m4a"), TestMedia.sine(440.0, 44_100, secs, 0.2, ch = 2), 44_100, 2)
        val wav = TestMedia.writeWav(file("cb.wav"), TestMedia.noise(48_000, secs, 0.05, ch = 2), 48_000, 2)
        val frames = (48_000 * secs).toInt()
        val buf = FloatArray(4096 * 2)
        fun time(what: String, f: () -> Unit) {
            val t0 = System.nanoTime()
            f()
            val el = (System.nanoTime() - t0) / 1e9
            Log.i(tag, "cost: $what ${"%.3f".format(el)} s = ${"%.0f".format(secs / el)}x real time")
        }
        time("AAC 44.1k decode only") { PcmDecoder(context, "file://${aac.path}").use { d -> while (d.read() != null) Unit } }
        time("AAC 44.1k -> 48k stream") { Stream48k(PcmDecoder(context, "file://${aac.path}")).use { s -> var k = 0; while (k < frames) { s.read(buf, 0, 4096); k += 4096 } } }
        time("WAV 48k decode only") { PcmDecoder(context, "file://${wav.path}").use { d -> while (d.read() != null) Unit } }
        for (ch in listOf(2, 1)) time("AudioCleaner $ch ch") {
            AudioCleaner(ch).use { c ->
                c.configure(0.8f, false)
                val blk = FloatArray(4096 * ch)
                var k = 0
                while (k < frames) { c.process(blk, 4096); k += 4096 }
            }
        }
    }

    @Test
    fun wsolaOnSine() {
        class Sine : FrameSource {
            override var position = 0L
            override fun seek(frame: Long) { position = frame }
            override fun read(dst: FloatArray, off: Int, frames: Int) {
                for (j in 0 until frames) {
                    val v = (0.5 * Math.sin(2 * Math.PI * 500 * (position + j) / 48_000.0)).toFloat()
                    dst[(off + j) * 2] = v; dst[(off + j) * 2 + 1] = v
                }
                position += frames
            }
        }
        for (speed in listOf(1.0, 0.7, 2.0, 3.0)) {
            val st = WsolaStage(Sine()) { k -> k * speed }
            val out = FloatArray(48_000 * 2)
            var k = 0
            while (k < 48_000) { st.read(k.toLong(), out, k, 1000); k += 1000 }
            val fq = TestMedia.frequency(out, 0.1, 0.9)
            Log.i(tag, "wsola speed $speed: freq $fq rms ${TestMedia.rms(out, 0.1, 0.9)} max ${TestMedia.maxAbs(out)}")
        }
    }

    @Test
    fun mixerCostPerClip() {
        val secs = 30.0
        val us = (secs * 1e6).toLong()
        val a = TestMedia.writeAac(file("mc_a.m4a"), TestMedia.sine(440.0, 44_100, secs + 1, 0.2, ch = 2), 44_100, 2)
        val b = TestMedia.writeWav(file("mc_b.wav"), TestMedia.noise(48_000, secs + 1, 0.05, ch = 2), 48_000, 2)
        val ma = TestMedia.media(a, com.videotbd.core.MediaKind.AUDIO, us + 1_000_000)
        val mb = TestMedia.media(b, com.videotbd.core.MediaKind.AUDIO, us + 1_000_000)
        val cases = listOf(
            "AAC 44.1k" to TestMedia.project(listOf(ma), TestMedia.audioClip(ma, 0, us)),
            "WAV" to TestMedia.project(listOf(mb), TestMedia.audioClip(mb, 0, us)),
            "WAV+Clean" to TestMedia.project(listOf(mb), TestMedia.audioClip(mb, 0, us) { it.copy(audio = it.audio.copy(denoise = com.videotbd.core.Denoise())) }),
            "AAC x3" to TestMedia.project(listOf(ma), TestMedia.audioClip(ma, 0, us), TestMedia.audioClip(ma, 0, us), TestMedia.audioClip(ma, 0, us)),
        )
        for ((what, p) in cases) for (block in listOf(4096, 1024)) {
            AudioMixer(context).use { m ->
                m.setProject(p)
                val t0 = System.nanoTime()
                TestMedia.render(m, 0, secs, block)
                val el = (System.nanoTime() - t0) / 1e9
                Log.i(tag, "mixer $what block $block: ${"%.1f".format(secs / el)}x")
            }
        }
    }
}
