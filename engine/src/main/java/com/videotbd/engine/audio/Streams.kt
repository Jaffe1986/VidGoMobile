package com.videotbd.engine.audio

import com.videotbd.nativelib.Resampler
import java.io.Closeable
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToLong

/**
 * A stereo 48 kHz frame stream with random access: [read] continues from [position], [seek] jumps. Frames
 * outside the media (negative, or past the end) are silence.
 */
internal interface FrameSource : Closeable {
    val position: Long
    fun seek(frame: Long)
    /** Writes [frames] interleaved stereo frames into [dst] starting at frame [off]. */
    fun read(dst: FloatArray, off: Int, frames: Int)
    override fun close() {}
}

/**
 * The native band-limited [Resampler] with exact positioning. The native filter's output frame j is centred
 * on input frame `j * step - (half - 1)` (it starts with half a filter of silence), so [restart] feeds from a
 * little before the wanted position and drops the outputs before it: the first output is then centred on the
 * requested input position (within half an output sample).
 */
internal class AlignedResampler(val inRate: Int, val outRate: Int) : Closeable {
    val step = inRate.toDouble() / outRate
    // Mirrors Resampler.cpp: halfTaps 16, widened by the decimation ratio.
    private val half = max(4, ceil(16 * max(1.0, step)).toInt())
    private var rs: Resampler? = null
    private var discard = 0L

    // Output frame T is centred on input position T * p / q exactly when T is a multiple of q.
    private val gcd = gcd(inRate, outRate)
    private val p = (inRate / gcd).toLong()
    private val q = (outRate / gcd).toLong()

    /**
     * Restarts so the next output is output frame [outFrame] of the stream whose frame T is centred on input
     * position T * step. Returns the input frame to feed from. When the rates have a small common lattice
     * the filter starts on it, so the result is identical to having played continuously from 0.
     */
    fun restart(outFrame: Long): Long {
        rs?.close()
        rs = Resampler(2, inRate, outRate)
        val kMin = ceil((2 * half + 2 + half - 1) / step).toLong()
        if (q <= 8000) {
            val k = kMin + Math.floorMod(outFrame - kMin, q)
            discard = k
            return (outFrame - k) / q * p + half - 1
        }
        val inPos = outFrame * step
        val from = floor(inPos).toLong() - (2 * half + 2)
        discard = ((inPos - from + half - 1) / step).roundToLong()
        return from
    }

    private fun gcd(a: Int, b: Int): Int = if (b == 0) a else gcd(b, a % b)

    fun process(x: FloatArray, frames: Int = x.size / 2): FloatArray = trim(rs!!.process(x, frames))
    fun flush(): FloatArray = trim(rs!!.flush())

    private fun trim(y: FloatArray): FloatArray {
        if (discard == 0L) return y
        val n = y.size / 2
        if (n <= discard) {
            discard -= n
            return EMPTY
        }
        val out = y.copyOfRange((discard * 2).toInt(), y.size)
        discard = 0
        return out
    }

    override fun close() {
        rs?.close()
        rs = null
    }

    companion object {
        val EMPTY = FloatArray(0)
    }
}

/** A growable FIFO of interleaved stereo frames. */
internal class StereoFifo(capacityFrames: Int = 8192) {
    private var buf = FloatArray(capacityFrames * 2)
    private var start = 0
    var frames = 0
        private set

    fun clear() {
        start = 0
        frames = 0
    }

    fun push(x: FloatArray, off: Int = 0, n: Int = x.size / 2) {
        if (n <= 0) return
        if ((start + frames + n) * 2 > buf.size) {
            if ((frames + n) * 2 > buf.size) {
                val nb = FloatArray(max(buf.size * 2, (frames + n) * 2))
                System.arraycopy(buf, start * 2, nb, 0, frames * 2)
                buf = nb
            } else {
                System.arraycopy(buf, start * 2, buf, 0, frames * 2)
            }
            start = 0
        }
        System.arraycopy(x, off * 2, buf, (start + frames) * 2, n * 2)
        frames += n
    }

    /** Moves up to [n] frames into [dst] at frame [off]; returns how many. */
    fun pop(dst: FloatArray, off: Int, n: Int): Int {
        val k = min(n, frames)
        System.arraycopy(buf, start * 2, dst, off * 2, k * 2)
        start += k
        frames -= k
        if (frames == 0) start = 0
        return k
    }

    fun drop(n: Int): Int {
        val k = min(n, frames)
        start += k
        frames -= k
        if (frames == 0) start = 0
        return k
    }
}

/** A file's sound as stereo 48 kHz: [PcmDecoder], then the native resampler when the file isn't 48 kHz. */
internal class Stream48k(private val dec: PcmDecoder) : FrameSource {
    private var rs: AlignedResampler? = null
    private val fifo = StereoFifo()
    private var srcEnded = false
    private var flushed = false
    override var position = 0L
        private set
    private var scratch = FloatArray(0)
    val sourceChannels: Int get() = dec.sourceChannels

    init {
        hardSeek(0)
    }

    override fun seek(frame: Long) {
        val d = frame - position
        if (d == 0L) return
        if (d in 1..MAX_SKIP) {
            // A short jump forward: decode through it (cheaper than a codec flush, and continuous).
            if (scratch.size < 4096 * 2) scratch = FloatArray(4096 * 2)
            var left = d
            while (left > 0) {
                val k = min(left, 4096L).toInt()
                read(scratch, 0, k)
                left -= k
            }
            return
        }
        hardSeek(frame)
    }

    private fun hardSeek(frame: Long) {
        fifo.clear()
        srcEnded = false
        flushed = false
        val rate = dec.sampleRate
        if (rate == RATE) {
            rs?.close()
            rs = null
            dec.seek(frame)
        } else {
            val r = rs?.takeIf { it.inRate == rate } ?: AlignedResampler(rate, RATE).also { rs?.close(); rs = it }
            dec.seek(r.restart(frame))
        }
        position = frame
    }

    override fun read(dst: FloatArray, off: Int, frames: Int) {
        // Decode ahead of what's asked: fewer, larger trips to the codec, which keeps decoding in parallel.
        while (fifo.frames < frames + READ_AHEAD && refill()) Unit
        var done = 0
        while (done < frames) {
            if (fifo.frames == 0 && !refill()) {
                java.util.Arrays.fill(dst, (off + done) * 2, (off + frames) * 2, 0f)
                break
            }
            done += fifo.pop(dst, off + done, frames - done)
        }
        position += frames
    }

    /** Decodes more into the FIFO; false when nothing more will come. */
    private fun refill(): Boolean {
        if (srcEnded) return false
        val chunk = dec.read()
        val r = rs
        if (chunk == null) {
            srcEnded = true
            if (r != null && !flushed) {
                flushed = true
                fifo.push(r.flush())
            }
            return fifo.frames > 0
        }
        fifo.push(if (r != null) r.process(chunk) else chunk)
        return true
    }

    override fun close() {
        rs?.close()
        rs = null
        dec.close()
    }

    companion object {
        const val RATE = 48_000
        private const val MAX_SKIP = 12_000L
        private const val READ_AHEAD = 4096
    }
}

/** [src] shifted: frame c here is frame `offset + c` there. */
internal class OffsetSource(private val src: FrameSource, private val offset: Long) : FrameSource {
    override val position: Long get() = src.position - offset
    override fun seek(frame: Long) = src.seek(frame + offset)
    override fun read(dst: FloatArray, off: Int, frames: Int) = src.read(dst, off, frames)
}

/**
 * [src] played backwards from [end] (exclusive): frame c here is frame `end - 1 - c` there. Decodes a window
 * (~0.7 s) forward and serves it reversed, then the window before it.
 */
internal class ReverseSource(private val src: FrameSource, private val end: Long) : FrameSource {
    private val window = FloatArray(WINDOW * 2)
    private var wStart = Long.MIN_VALUE / 2 // source frame of window[0]
    override var position = 0L
        private set

    override fun seek(frame: Long) {
        position = frame
        ensure(end - 1 - frame)
    }

    private fun ensure(s: Long) {
        if (s >= wStart && s < wStart + WINDOW) return
        // The window ends at s (inclusive): playing backwards uses what lies before it.
        val start = s + 1 - WINDOW
        src.seek(start)
        src.read(window, 0, WINDOW)
        wStart = start
    }

    override fun read(dst: FloatArray, off: Int, frames: Int) {
        var i = 0
        while (i < frames) {
            val s = end - 1 - (position + i)
            ensure(s)
            // Copy the run available in this window, reversed.
            val run = min(frames - i, (s - wStart + 1).toInt())
            var w = ((s - wStart) * 2).toInt()
            var d = (off + i) * 2
            for (j in 0 until run) {
                dst[d] = window[w]
                dst[d + 1] = window[w + 1]
                d += 2
                w -= 2
            }
            i += run
        }
        position += frames
    }

    companion object {
        const val WINDOW = 32_768
    }
}
