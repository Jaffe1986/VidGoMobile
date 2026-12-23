package com.videotbd.engine.audio

import android.content.Context
import android.util.Log
import com.videotbd.core.Clip
import com.videotbd.core.Speed
import com.videotbd.nativelib.AudioCleaner
import com.videotbd.nativelib.VoiceFx
import java.io.Closeable
import kotlin.math.PI
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToLong
import kotlin.math.sin

/** What the mixer knows about an audible clip in the current project. Frames are 48 kHz timeline frames. */
internal class VoiceSpec(
    val clip: Clip,
    val uri: String,
    val startF: Long,
    val endF: Long,
    /** Main-track transition overlaps: the incoming clip fades in over [transInUs], the outgoing out over [transOutUs]. */
    val transInUs: Long,
    val transOutUs: Long,
) {
    val lenF: Long get() = endF - startF

    /** Everything that decides which source frame plays at a clip frame (not where the clip sits). */
    val mappingKey: List<Any?>
        get() = listOf(
            uri, clip.sourceInUs, clip.speed, clip.speedCurve, clip.reversed, clip.audio.pitchKeep,
            if (clip.reversed || clip.speedCurve.isNotEmpty()) clip.durationUs else 0L,
        )
}

/**
 * One clip's sound: reader (decode, 48 kHz, speed) -> normalize gain -> Clean audio -> voice effect -> volume,
 * fades and transition gains -> summed into the mix.
 *
 * Clean audio's latency ([CLEAN_LATENCY]) is compensated: the chain before the cleaner runs that many frames
 * ahead of the output, so the cleaned sound stays in sync with the picture. The cleaner runs fully wet and the
 * strength mix is done here against the dry sound delayed by the same amount (the native dry path is only
 * delayed by 480 frames, so its own mix would comb-filter). With Clean audio bypassed the cleaner keeps
 * running (its state stays warm) and the output is the delayed dry sound, so A/B switching is seamless.
 */
internal class ClipVoice(private val context: Context, spec: VoiceSpec) : Closeable {
    var spec: VoiceSpec = spec
        private set

    private var stream: Stream48k? = null
    private var stage: SpeedStage? = null
    private var failed = false

    private var cleaner: StereoCleaner? = null
    private var cleanerConf: Boolean? = null
    private val delay = FloatArray(CLEAN_LATENCY * 2)
    private var delayPos = 0
    private var fx: VoiceFx? = null
    private var fxType = ""

    /** Next output (timeline) frame a continuing render starts at; MIN_VALUE: must re-seek. */
    private var outNextF = Long.MIN_VALUE
    /** Next frame the pre-cleaner chain produces (outNextF + latency). */
    private var rawNextF = 0L

    private var raw = FloatArray(0)
    private var wet = FloatArray(0)

    // The gain grid (clip-local frames, every GAIN_GRID).
    private var gK = Long.MIN_VALUE
    private var g0 = 0f
    private var g1 = 0f

    init {
        syncDsp()
    }

    val latency: Int get() = if (cleaner != null) CLEAN_LATENCY else 0
    val activeStart: Long get() = spec.startF - latency
    val activeEnd: Long get() = spec.endF
    val readerOpen: Boolean get() = stream != null
    /** The file is mono: both channels are identical up to the voice effect. */
    private val monoSource: Boolean get() = stream?.sourceChannels == 1

    /** A changed project: keeps the reader when the file is the same, and the speed stage and DSP state when the mapping is too. */
    fun update(n: VoiceSpec) {
        val o = spec
        spec = n
        if (o.uri != n.uri) {
            releaseReader()
            failed = false
        } else if (o.mappingKey != n.mappingKey) {
            stage?.close()
            stage = null
            outNextF = Long.MIN_VALUE
        }
        if (o.startF != n.startF || o.endF != n.endF) outNextF = Long.MIN_VALUE
        if (o.clip.audio.normalizeDb != n.clip.audio.normalizeDb || o.clip.audio.volumeDb != n.clip.audio.volumeDb ||
            o.clip.audio.fadeInUs != n.clip.audio.fadeInUs || o.clip.audio.fadeOutUs != n.clip.audio.fadeOutUs ||
            o.transInUs != n.transInUs || o.transOutUs != n.transOutUs || o.lenF != n.lenF
        ) gK = Long.MIN_VALUE
        syncDsp()
    }

    private fun syncDsp() {
        val dn = spec.clip.audio.denoise
        if (dn != null && dn.enabled) {
            val c = cleaner ?: StereoCleaner().also {
                cleaner = it
                cleanerConf = null
                outNextF = Long.MIN_VALUE // the latency changed
            }
            if (dn.enhanceVoice != cleanerConf) {
                c.configure(dn.enhanceVoice)
                cleanerConf = dn.enhanceVoice
            }
        } else if (cleaner != null) {
            cleaner?.close()
            cleaner = null
            outNextF = Long.MIN_VALUE
        }
        val t = spec.clip.audio.voiceFx
        if (t != fxType) {
            fx?.close()
            fx = if (t in VoiceFx.types) VoiceFx(2, Stream48k.RATE, t) else null
            fxType = t
        }
    }

    /** Opens the reader if needed; null when the media can't be read (then the clip is silent). */
    private fun stage(): SpeedStage? {
        stage?.let { return it }
        if (failed) return null
        val st = stream ?: try {
            Stream48k(PcmDecoder(context, spec.uri)).also { stream = it }
        } catch (e: Throwable) {
            Log.w(TAG, "can't read ${spec.uri}: ${e.message}")
            failed = true
            return null
        }
        val c = spec.clip
        val src: FrameSource = if (c.reversed) {
            ReverseSource(st, frames(c.sourceInUs + Speed.sourceSpanUs(c)))
        } else {
            OffsetSource(st, frames(c.sourceInUs))
        }
        return SpeedStage.create(c, src).also { stage = it }
    }

    /** Opens the reader and positions it at the clip start, ahead of time. Returns true if that did work. */
    fun prepare(): Boolean {
        if (failed) return false
        val had = stage != null
        val s = stage() ?: return !had
        if (s.nextK == 0L) return !had
        s.prepare(0)
        return true
    }

    fun releaseReader() {
        stage?.close()
        stage = null
        stream?.close()
        stream = null
        outNextF = Long.MIN_VALUE
    }

    /** Continuity was broken (the voice wasn't rendered for a while). */
    fun invalidate() {
        outNextF = Long.MIN_VALUE
    }

    /** Adds timeline frames [a, b) of this clip into [mix] (interleaved stereo) at frame [mixOff]. */
    fun render(a: Long, b: Long, mix: FloatArray, mixOff: Int, cleanBypass: Boolean) {
        if (outNextF != a) seek(a)
        val n = (b - a).toInt()
        if (raw.size < n * 2) {
            raw = FloatArray(n * 2)
            wet = FloatArray(n * 2)
        }
        generate(rawNextF, n, raw)
        rawNextF += n
        val c = cleaner
        val sig = if (c != null) {
            System.arraycopy(raw, 0, wet, 0, n * 2)
            c.process(wet, n, monoSource)
            delayDry(raw, n)
            if (!cleanBypass) {
                val st = (spec.clip.audio.denoise?.strength ?: 1f).coerceIn(0f, 1f)
                if (st >= 1f) System.arraycopy(wet, 0, raw, 0, n * 2)
                else for (i in 0 until n * 2) raw[i] += (wet[i] - raw[i]) * st
            }
            raw
        } else raw
        fx?.process(sig, n)
        mixIn(a, n, sig, mix, mixOff)
        outNextF = b
    }

    /** The buffer [renderOwn] fills. */
    var own = FloatArray(0)
        private set

    /** Renders frames [a, b) alone into [own] (from index 0), for parallel mixing. */
    fun renderOwn(a: Long, b: Long, cleanBypass: Boolean) {
        val n = ((b - a) * 2).toInt()
        if (own.size < n) own = FloatArray(n) else java.util.Arrays.fill(own, 0, n, 0f)
        render(a, b, own, 0, cleanBypass)
    }

    private fun seek(a: Long) {
        rawNextF = a
        val c = cleaner
        if (c != null) {
            // Prime the cleaner (and the bypass delay) with the latency's worth of input.
            c.reset()
            delay.fill(0f)
            delayPos = 0
            val l = CLEAN_LATENCY
            if (raw.size < l * 2) {
                raw = FloatArray(l * 2)
                wet = FloatArray(l * 2)
            }
            generate(rawNextF, l, raw)
            rawNextF += l
            System.arraycopy(raw, 0, wet, 0, l * 2)
            c.process(wet, l, monoSource)
            delayDry(raw, l)
        }
        if (fx != null) {
            fx?.close()
            fx = VoiceFx(2, Stream48k.RATE, fxType)
        }
        outNextF = a
    }

    /** In place: x becomes x delayed by the cleaner's latency. */
    private fun delayDry(x: FloatArray, n: Int) {
        val len = delay.size
        var p = delayPos
        for (i in 0 until n * 2) {
            val v = delay[p]
            delay[p] = x[i]
            x[i] = v
            if (++p == len) p = 0
        }
        delayPos = p
    }

    /** The pre-cleaner chain for timeline frames [from, from + n): the clip's sound with normalize gain, silence outside it. */
    private fun generate(from: Long, n: Int, dst: FloatArray) {
        val sp = spec
        val pre = (sp.startF - from).coerceIn(0, n.toLong()).toInt()
        val inEnd = (sp.endF - from).coerceIn(0, n.toLong()).toInt()
        java.util.Arrays.fill(dst, 0, pre * 2, 0f)
        if (inEnd > pre) {
            val s = stage()
            if (s == null) {
                java.util.Arrays.fill(dst, pre * 2, inEnd * 2, 0f)
            } else {
                s.read(from + pre - sp.startF, dst, pre, inEnd - pre)
                val g = sp.clip.audio.normalizeDb
                if (g != 0f) {
                    val lin = 10f.pow(g / 20f)
                    for (i in pre * 2 until inEnd * 2) dst[i] *= lin
                }
            }
        }
        java.util.Arrays.fill(dst, max(pre, inEnd) * 2, n * 2, 0f)
    }

    private fun mixIn(a: Long, n: Int, sig: FloatArray, mix: FloatArray, mixOff: Int) {
        val sp = spec
        val len = sp.lenF
        val k0 = max(0L, a - sp.startF)
        val k1 = min(len, a + n - sp.startF)
        var k = k0
        while (k < k1) {
            val g = Math.floorDiv(k, GAIN_GRID.toLong()) * GAIN_GRID
            if (g != gK) {
                gK = g
                g0 = gainAt(g)
                g1 = gainAt(g + GAIN_GRID)
            }
            val end = min(k1, g + GAIN_GRID)
            val slope = (g1 - g0) / GAIN_GRID
            if (g0 != 0f || g1 != 0f) {
                var i = ((sp.startF + k - a) + mixOff).toInt() * 2
                var s = ((sp.startF + k - a)).toInt() * 2
                var gain = g0 + slope * (k - g)
                for (kk in k until end) {
                    mix[i] += sig[s] * gain
                    mix[i + 1] += sig[s + 1] * gain
                    i += 2
                    s += 2
                    gain += slope
                }
            }
            k = end
        }
    }

    /** Volume x fades x transition gains at clip frame [k]. */
    private fun gainAt(k: Long): Float {
        val sp = spec
        val a = sp.clip.audio
        val lenUs = sp.lenF * 1_000_000.0 / Stream48k.RATE
        val us = (k * 1_000_000.0 / Stream48k.RATE).coerceAtMost(lenUs)
        val left = lenUs - us
        val db = a.volumeDb.at(us.roundToLong())
        if (db <= MIN_DB) return 0f
        var g = 10.0.pow(db / 20.0)
        g *= rampIn(us, max(a.fadeInUs, MIN_FADE_US).toDouble())
        g *= rampIn(left, max(a.fadeOutUs, MIN_FADE_US).toDouble())
        if (sp.transInUs > 0) g *= rampIn(us, sp.transInUs.toDouble())
        if (sp.transOutUs > 0) g *= rampIn(left, sp.transOutUs.toDouble())
        return g.toFloat()
    }

    override fun close() {
        releaseReader()
        cleaner?.close()
        cleaner = null
        fx?.close()
        fx = null
    }

    companion object {
        private const val TAG = "ClipVoice"
        const val GAIN_GRID = 64
        const val MIN_DB = -60f
        /** Every clip edge gets at least this much fade, against clicks. */
        const val MIN_FADE_US = 2_000L
        /** The cleaner's output lags its input by three 10 ms frames (measured on the device), wet and dry alike. */
        const val CLEAN_LATENCY = AudioCleaner.LATENCY_FRAMES

        fun frames(us: Long): Long = Math.floorDiv(us * Stream48k.RATE + 500_000, 1_000_000)

        /** Equal-power (sine) ramp: 0 at t = 0, 1 from t = len on; its mirror is the cosine fade out. */
        fun rampIn(t: Double, len: Double): Double = if (t >= len) 1.0 else if (t <= 0) 0.0 else sin(PI / 2 * t / len)
    }
}
