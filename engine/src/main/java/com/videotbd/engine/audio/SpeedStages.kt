package com.videotbd.engine.audio

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.SonicAudioProcessor
import androidx.media3.common.util.UnstableApi
import com.videotbd.core.Clip
import com.videotbd.core.Speed
import java.io.Closeable
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.roundToLong

/**
 * A clip's sound at its playback speed, indexed by clip-local output frame k (48 kHz, k = 0 at the clip's
 * start). It reads the clip's source through a [FrameSource] on the "consumed" axis: frame c is c frames of
 * source the clip has used up (forwards from sourceIn, or backwards from its end when reversed), so
 * `c(k) = consumedUs(Speed mapping at k) * 0.048`, the same mapping the picture uses.
 */
internal abstract class SpeedStage(protected val src: FrameSource) : Closeable {
    /** The clip frame the next sequential [read] produces (MIN_VALUE: not positioned). */
    var nextK = Long.MIN_VALUE
        private set

    fun read(k: Long, dst: FloatArray, off: Int, frames: Int) {
        if (k != nextK) seekTo(k)
        produce(k, dst, off, frames)
        nextK = k + frames
    }

    /** Positions for frame [k] ahead of time (opens/decodes now rather than in a later, time-critical call). */
    fun prepare(k: Long) {
        if (k == nextK) return
        seekTo(k)
        nextK = k
    }

    protected abstract fun seekTo(k: Long)
    protected abstract fun produce(k: Long, dst: FloatArray, off: Int, frames: Int)
    override fun close() {}

    companion object {
        /** The stage for a clip's speed settings. [src] is on the consumed axis. */
        fun create(clip: Clip, src: FrameSource): SpeedStage {
            val s = clip.speed.toDouble()
            return when {
                clip.speedCurve.isNotEmpty() && clip.audio.pitchKeep -> WsolaStage(src, CurveMapping(clip))
                clip.speedCurve.isNotEmpty() -> VariRateStage(src, CurveMapping(clip))
                abs(s - 1.0) < 1e-4 -> DirectStage(src)
                clip.audio.pitchKeep -> SonicStage(src, clip.speed)
                s <= 8.0 -> RateStage(src, s)
                else -> VariRateStage(src) { k -> k * s }
            }
        }
    }
}

/** Speed 1: the source as it is. */
internal class DirectStage(src: FrameSource) : SpeedStage(src) {
    override fun seekTo(k: Long) = src.seek(k)
    override fun produce(k: Long, dst: FloatArray, off: Int, frames: Int) = src.read(dst, off, frames)
}

/**
 * Constant speed with the pitch kept: media3's Sonic (WSOLA-like pitch-period time stretch) on float PCM.
 * Pull driven: source is fed in blocks until enough output is ready. Sonic's output starts on its first input
 * frame and follows the speed exactly on average (within a pitch period), so the source is started at c(k).
 */
@OptIn(UnstableApi::class)
internal class SonicStage(src: FrameSource, private val speed: Float) : SpeedStage(src) {
    private val proc = SonicAudioProcessor().apply {
        setSpeed(speed)
        setPitch(1f)
        configure(AudioProcessor.AudioFormat(Stream48k.RATE, 2, C.ENCODING_PCM_FLOAT))
        flush(AudioProcessor.StreamMetadata.DEFAULT)
    }
    private val fifo = StereoFifo()
    private val inFloats = FloatArray(FEED * 2)
    private val inBytes: ByteBuffer = ByteBuffer.allocateDirect(FEED * 8).order(ByteOrder.nativeOrder())
    private var outFloats = FloatArray(0)

    override fun seekTo(k: Long) {
        proc.flush(AudioProcessor.StreamMetadata.DEFAULT)
        fifo.clear()
        src.seek((k * speed.toDouble()).roundToLong())
    }

    override fun produce(k: Long, dst: FloatArray, off: Int, frames: Int) {
        var guard = 0
        while (fifo.frames < frames && guard++ < 10_000) {
            src.read(inFloats, 0, FEED)
            inBytes.clear()
            inBytes.asFloatBuffer().put(inFloats, 0, FEED * 2)
            inBytes.limit(FEED * 8)
            proc.queueInput(inBytes)
            val out = proc.getOutput()
            val n = out.remaining() / 4
            if (n > 0) {
                if (outFloats.size < n) outFloats = FloatArray(n)
                out.order(ByteOrder.nativeOrder()).asFloatBuffer().get(outFloats, 0, n)
                fifo.push(outFloats, 0, n / 2)
            }
        }
        val got = fifo.pop(dst, off, frames)
        if (got < frames) java.util.Arrays.fill(dst, (off + got) * 2, (off + frames) * 2, 0f)
    }

    override fun close() = proc.reset()

    companion object {
        private const val FEED = 1024
    }
}

/**
 * Constant speed without pitch keeping (tape style): the band-limited native resampler run from
 * 48000 x speed to 48000, so speeding up doesn't alias.
 */
internal class RateStage(src: FrameSource, speed: Double) : SpeedStage(src) {
    private val ar = AlignedResampler(max(1, (Stream48k.RATE * speed).roundToLong().toInt()), Stream48k.RATE)
    private val fifo = StereoFifo()
    private val inFloats = FloatArray(FEED * 2)

    override fun seekTo(k: Long) {
        fifo.clear()
        src.seek(ar.restart(k))
    }

    override fun produce(k: Long, dst: FloatArray, off: Int, frames: Int) {
        while (fifo.frames < frames) {
            src.read(inFloats, 0, FEED)
            fifo.push(ar.process(inFloats, FEED))
        }
        fifo.pop(dst, off, frames)
    }

    override fun close() = ar.close()

    companion object {
        private const val FEED = 1024
    }
}

/** Consumed source frames at a clip frame, through [Speed.sourceTimeUs] (what the picture uses). */
internal class CurveMapping(private val clip: Clip) : (Long) -> Double {
    private val span = Speed.sourceSpanUs(clip)
    override fun invoke(k: Long): Double {
        val localUs = (k * 1_000_000.0 / Stream48k.RATE).roundToLong()
        val st = Speed.sourceTimeUs(clip, localUs)
        val consumedUs = if (clip.reversed) clip.sourceInUs + span - st else st - clip.sourceInUs
        return consumedUs * (Stream48k.RATE / 1_000_000.0)
    }
}

/**
 * A forward-moving window on the consumed axis with random access: [ensure] makes frames first..last
 * available (reading ahead sequentially, dropping what's before first).
 */
internal class SourceWindow(private val src: FrameSource) {
    var buf = FloatArray(16_384 * 2)
        private set
    var start = 0L
        private set
    private var len = 0

    fun reset(at: Long) {
        start = at
        len = 0
        src.seek(at)
    }

    fun ensure(first: Long, last: Long) {
        val drop = first - start
        if (drop >= len || drop < 0) {
            // Nothing in the window is needed any more.
            if (first != start + len) src.seek(first)
            start = first
            len = 0
        } else if (drop > 8192) {
            val d = drop.toInt()
            System.arraycopy(buf, d * 2, buf, 0, (len - d) * 2)
            len -= d
            start += d
        }
        val need = (last - (start + len) + 1).toInt()
        if (need <= 0) return
        val n = max(need, 1024)
        if ((len + n) * 2 > buf.size) buf = buf.copyOf(max(buf.size * 2, (len + n) * 2))
        src.read(buf, len, n)
        len += n
    }

    /** Index in [buf] of consumed frame [frame] (after [ensure]). */
    fun index(frame: Long): Int = ((frame - start) * 2).toInt()
}

/** Linear interpolation of a mapping on a clip-aligned grid of [grid] frames (so results don't depend on block sizes). */
internal class GridMapping(private val f: (Long) -> Double, private val grid: Int = 256) {
    private var gridK = Long.MIN_VALUE
    private var p0 = 0.0
    private var p1 = 0.0

    fun at(k: Long): Double {
        val g = Math.floorDiv(k, grid.toLong()) * grid
        if (g != gridK) {
            gridK = g
            p0 = f(g)
            p1 = f(g + grid)
        }
        return p0 + (p1 - p0) * (k - g) / grid
    }
}

/**
 * Variable speed by rate change (curves without pitch keeping, and extreme constant speeds): the read
 * position follows the exact mapping and the source is interpolated with a 4-point cubic. The pitch follows
 * the speed.
 */
internal class VariRateStage(src: FrameSource, consumedAt: (Long) -> Double) : SpeedStage(src) {
    private val map = GridMapping(consumedAt)
    private val win = SourceWindow(src)

    override fun seekTo(k: Long) = win.reset(floor(map.at(k)).toLong() - 1)

    override fun produce(k: Long, dst: FloatArray, off: Int, frames: Int) {
        for (j in 0 until frames) {
            val p = map.at(k + j)
            val i = floor(p).toLong()
            val fr = (p - i).toFloat()
            win.ensure(i - 1, i + 2)
            val buf = win.buf
            val b = win.index(i - 1)
            for (ch in 0..1) {
                val xm1 = buf[b + ch]
                val x0 = buf[b + 2 + ch]
                val x1 = buf[b + 4 + ch]
                val x2 = buf[b + 6 + ch]
                dst[(off + j) * 2 + ch] = x0 + 0.5f * fr * (x1 - xm1 + fr * (2f * xm1 - 5f * x0 + 4f * x1 - x2 + fr * (3f * (x0 - x1) + x2 - xm1)))
            }
        }
    }
}

/**
 * Variable speed with the pitch kept (speed curves): WSOLA. Output grains of [N] frames (Hann, 50 % overlap)
 * are cut from the source at the position the exact speed mapping gives for the grain's centre, moved by up
 * to [T] frames to the offset that best continues the previous grain. So the sound never drifts from the
 * picture by more than [T] (8 ms), whatever the curve, and the speed can change continuously.
 */
internal class WsolaStage(src: FrameSource, consumedAt: (Long) -> Double) : SpeedStage(src) {
    private val map = GridMapping(consumedAt)
    private val win = SourceWindow(src)
    private val hann = FloatArray(N) { (0.5 - 0.5 * cos(2 * PI * it / N)).toFloat() }
    private var acc = FloatArray(N * 8)
    private var accStart = 0L // output frame of acc[0]
    private var nextGrain = 0L
    private var prevPos = NONE

    override fun seekTo(k: Long) {
        nextGrain = Math.floorDiv(k, HS.toLong()) - 1
        accStart = nextGrain * HS
        acc.fill(0f)
        prevPos = NONE
        win.reset(nominal(nextGrain) - T)
    }

    private fun nominal(m: Long): Long = Math.round(map.at(m * HS + N / 2) - N / 2)

    override fun produce(k: Long, dst: FloatArray, off: Int, frames: Int) {
        val last = k + frames - 1
        // A frame is complete once every grain over it is in: frames before nextGrain * HS.
        while (nextGrain * HS <= last) addGrain()
        System.arraycopy(acc, ((k - accStart) * 2).toInt(), dst, off * 2, frames * 2)
        // Drop what has been played.
        val drop = (k + frames - accStart).toInt()
        val keep = ((nextGrain * HS + HS - accStart).toInt() - drop).coerceAtLeast(0)
        System.arraycopy(acc, drop * 2, acc, 0, keep * 2)
        java.util.Arrays.fill(acc, keep * 2, acc.size, 0f)
        accStart += drop
    }

    private fun addGrain() {
        val m = nextGrain
        val nom = nominal(m)
        val pos = if (prevPos == NONE) nom else nom + bestOffset(prevPos + HS, nom)
        win.ensure(minOf(pos, if (prevPos == NONE) pos else prevPos + HS, nom - T), maxOf(pos, nom + T) + N)
        val o = ((m * HS - accStart) * 2).toInt()
        if (o + N * 2 > acc.size) acc = acc.copyOf(max(acc.size * 2, o + N * 2))
        val buf = win.buf
        val b = win.index(pos)
        for (i in 0 until N) {
            val w = hann[i]
            acc[o + 2 * i] += buf[b + 2 * i] * w
            acc[o + 2 * i + 1] += buf[b + 2 * i + 1] * w
        }
        prevPos = pos
        nextGrain++
    }

    /** The offset in [-T, T] from [nom] whose segment best matches the natural continuation at [natural]. */
    private fun bestOffset(natural: Long, nom: Long): Long {
        win.ensure(minOf(natural, nom - T), maxOf(natural, nom + T) + N)
        val buf = win.buf
        val a = win.index(natural)
        fun score(d: Int, step: Int): Double {
            val b = win.index(nom + d)
            var xy = 0.0
            var yy = 1e-9
            var i = 0
            while (i < L) {
                val x = buf[a + 2 * i] + buf[a + 2 * i + 1]
                val y = buf[b + 2 * i] + buf[b + 2 * i + 1]
                xy += x * y
                yy += y * y
                i += step
            }
            return xy / Math.sqrt(yy)
        }
        var best = 0
        var bestS = Double.NEGATIVE_INFINITY
        var d = -T
        while (d <= T) {
            val s = score(d, 8)
            if (s > bestS) {
                bestS = s
                best = d
            }
            d += 4
        }
        val c = best
        bestS = Double.NEGATIVE_INFINITY
        for (dd in maxOf(-T, c - 4)..minOf(T, c + 4)) {
            val s = score(dd, 1)
            if (s > bestS) {
                bestS = s
                best = dd
            }
        }
        return best.toLong()
    }

    companion object {
        const val N = 1536
        const val HS = N / 2
        const val T = 384
        private const val L = HS
        private const val NONE = Long.MIN_VALUE
    }
}
