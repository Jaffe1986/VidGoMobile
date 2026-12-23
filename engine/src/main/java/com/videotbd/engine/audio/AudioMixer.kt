package com.videotbd.engine.audio

import android.content.Context
import android.os.Process
import android.util.Log
import com.videotbd.core.ClipKind
import com.videotbd.core.Project
import com.videotbd.core.TrackKind
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.tanh

/**
 * API CONTRACT (owned by the audio-engine agent). The timeline's sound: every audible clip decoded,
 * resampled to 48 kHz stereo, put through its chain (normalize gain, volume keyframes, fades, Clean audio,
 * voice effect, speed with pitch kept) and summed, with a soft limiter. Used by the Player (live) and the
 * Exporter (offline). Not thread-safe: one thread renders.
 *
 * Details:
 * - Audible: video clips (not frozen, not muted, media with sound) and audio clips (not muted), on tracks
 *   that aren't muted.
 * - Readers open lazily: a clip's file is opened and positioned up to [PREPARE_US] before the playhead
 *   reaches it (at most one per [render] call, so opening never piles up in one block) and closed again when
 *   the playhead is far away. Unreadable files are silent.
 * - [setProject] may be called from any thread; the swap happens at the start of the next [render]. Clips
 *   whose id and source mapping are unchanged keep their reader and DSP state, so edits while playing are
 *   seamless.
 * - [render] continues gaplessly when [startUs] is within 1 ms of where the last call ended ([nextUs]);
 *   anything else is a seek. Pass startUs from a frame counter (frames * 1e6 / 48000) to stay exact.
 */
class AudioMixer(private val context: Context) : AutoCloseable {
    companion object {
        const val RATE = 48_000
        const val CHANNELS = 2

        /** Readers are opened and positioned this long before their clip plays. */
        const val PREPARE_US = 2_000_000L
        private const val RELEASE_AHEAD_F = 6L * RATE
        private const val RELEASE_BEHIND_F = 3L * RATE
        private const val CONTINUE_TOLERANCE_F = RATE / 1000L

        /** Limiter threshold, -1 dBFS. */
        private const val THRESHOLD = 0.8912509f

        /** Clips render in parallel on these (shared by all mixers; daemon threads at audio priority). */
        private val workers: ExecutorService by lazy {
            val n = (Runtime.getRuntime().availableProcessors() - 2).coerceIn(1, 3)
            Executors.newFixedThreadPool(n) { r ->
                Thread({
                    Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO)
                    r.run()
                }, "AudioMixer-worker").apply { isDaemon = true }
            }
        }

        /** Timeline µs to the nearest 48 kHz frame. */
        fun usToFrames(us: Long): Long = ClipVoice.frames(us)
        fun framesToUs(frames: Long): Long = Math.floorDiv(frames * 1_000_000L + RATE / 2, RATE.toLong())
    }

    private val lock = Any()
    @Volatile
    private var pending: Project? = null
    private var project: Project? = null
    private val voices = LinkedHashMap<String, ClipVoice>()
    private var nextFrame = Long.MIN_VALUE
    private var closed = false

    // Limiter state.
    private var limGain = 1f
    private val release = exp(-1.0 / (0.08 * RATE)).toFloat()

    /** Swap the project (clips' readers are kept where the clip still exists). */
    fun setProject(project: Project) {
        pending = project
    }

    /** A/B: true skips Clean audio. */
    @Volatile
    var cleanBypass: Boolean = false

    /** The timeline time a gapless continuation of the last [render] starts at (-1 before the first render). */
    val nextUs: Long get() = if (nextFrame == Long.MIN_VALUE) -1 else framesToUs(nextFrame)

    /**
     * Fills [out] (interleaved stereo float, frames = out.size / 2) with the mix starting at timeline
     * [startUs]. Consecutive calls that continue where the last ended are gapless; any other start seeks.
     */
    fun render(startUs: Long, out: FloatArray) {
        synchronized(lock) {
            out.fill(0f)
            if (closed) return
            pending?.let {
                pending = null
                apply(it)
            }
            val frames = out.size / CHANNELS
            if (frames == 0) return
            val req = usToFrames(startUs)
            val f0 = if (nextFrame != Long.MIN_VALUE && abs(req - nextFrame) <= CONTINUE_TOLERANCE_F) nextFrame else {
                limGain = 1f
                req
            }
            val f1 = f0 + frames
            var opens = 1
            val prepareF = usToFrames(PREPARE_US)
            active.clear()
            for (v in voices.values) {
                val a = max(f0, v.activeStart)
                val b = min(f1, v.activeEnd)
                if (a < b) {
                    active.add(v)
                    continue
                }
                v.invalidate()
                val until = v.activeStart - f1
                if (until in 0..prepareF) {
                    if (opens > 0 && v.prepare()) opens--
                } else if (v.readerOpen && (until > RELEASE_AHEAD_F || f0 - v.activeEnd > RELEASE_BEHIND_F)) {
                    v.releaseReader()
                }
            }
            renderActive(f0, f1, out)
            limit(out, frames)
            nextFrame = f1
        }
    }

    private val active = ArrayList<ClipVoice>()

    /**
     * Renders the clips playing in [f0, f1) into [out]. With several, all but the first render in parallel on
     * the worker pool into their own buffers, then everything is summed in a fixed order: the result is
     * bit-identical to rendering them one after the other.
     */
    private fun renderActive(f0: Long, f1: Long, out: FloatArray) {
        val bypass = cleanBypass
        fun span(v: ClipVoice) = max(f0, v.activeStart) to min(f1, v.activeEnd)
        if (active.size > 1) {
            val jobs = (1 until active.size).map { i ->
                val v = active[i]
                val (a, b) = span(v)
                v to workers.submit { safely(v) { v.renderOwn(a, b, bypass) } }
            }
            active[0].let { v -> val (a, b) = span(v); safely(v) { v.render(a, b, out, (a - f0).toInt(), bypass) } }
            for ((v, job) in jobs) {
                try {
                    job.get()
                } catch (e: Exception) {
                    Log.w("AudioMixer", "voice failed", e)
                    continue
                }
                val (a, b) = span(v)
                val own = v.own
                val o = ((a - f0) * 2).toInt()
                for (i in 0 until ((b - a) * 2).toInt()) out[o + i] += own[i]
            }
        } else if (active.size == 1) {
            val v = active[0]
            val (a, b) = span(v)
            safely(v) { v.render(a, b, out, (a - f0).toInt(), bypass) }
        }
    }

    /** A failing clip must not take the audio thread down: it's silenced for the block and re-seeks. */
    private inline fun safely(v: ClipVoice, f: () -> Unit) {
        try {
            f()
        } catch (e: Exception) {
            Log.w("AudioMixer", "clip ${v.spec.clip.id} failed", e)
            v.invalidate()
        }
    }

    private fun apply(p: Project) {
        project = p
        val specs = LinkedHashMap<String, VoiceSpec>()
        for (t in p.tracks) {
            if (t.muted) continue
            val main = t.kind == TrackKind.MAIN
            t.clips.forEachIndexed { i, c ->
                val audible = when (c.kind) {
                    ClipKind.VIDEO -> !c.freeze && !c.audio.muted && p.mediaById(c.mediaId)?.hasAudio == true
                    ClipKind.AUDIO -> !c.freeze && !c.audio.muted && p.mediaById(c.mediaId) != null
                    else -> false
                }
                if (!audible || c.durationUs <= 0) return@forEachIndexed
                val m = p.mediaById(c.mediaId)!!
                // Main-track transitions (TimelineEdit.layoutMain): a clip with transitionIn starts before the
                // previous one ends; the overlap [B.start, A.end] crossfades the two at constant power.
                val prev = if (main && i > 0) t.clips[i - 1] else null
                val next = if (main && i + 1 < t.clips.size) t.clips[i + 1] else null
                val tin = if (prev != null && c.transitionIn != null) max(0L, prev.endUs - c.startUs) else 0L
                val tout = if (next != null && next.transitionIn != null) max(0L, c.endUs - next.startUs) else 0L
                specs[c.id] = VoiceSpec(c, m.uri, usToFrames(c.startUs), usToFrames(c.endUs), min(tin, c.durationUs), min(tout, c.durationUs))
            }
        }
        val it = voices.entries.iterator()
        while (it.hasNext()) {
            val e = it.next()
            if (e.key !in specs) {
                e.value.close()
                it.remove()
            }
        }
        for ((id, s) in specs) {
            val v = voices[id]
            if (v != null) v.update(s) else voices[id] = ClipVoice(context, s)
        }
    }

    /**
     * Peak limiter: instant attack, 80 ms release, so the mix never exceeds -1 dBFS; below that it does
     * nothing. A tanh knee catches anything left (and NaNs are zeroed).
     */
    private fun limit(out: FloatArray, frames: Int) {
        // Fast path: nothing near the threshold and no gain reduction left to release.
        var peak = 0f
        var nan = false
        for (i in 0 until frames * 2) {
            val v = out[i]
            if (v > peak) peak = v else if (-v > peak) peak = -v else if (v != v) nan = true
        }
        if (nan) for (i in 0 until frames * 2) if (out[i].isNaN()) out[i] = 0f
        if (peak <= THRESHOLD && limGain == 1f) return
        var g = limGain
        val rel = release
        for (i in 0 until frames) {
            var l = out[2 * i]
            var r = out[2 * i + 1]
            if (l.isNaN()) l = 0f
            if (r.isNaN()) r = 0f
            val peak = max(abs(l), abs(r))
            val need = if (peak > THRESHOLD) THRESHOLD / peak else 1f
            g = if (need < g) need else need + (g - need) * rel
            if (g > 0.99999f && need == 1f) g = 1f
            out[2 * i] = soft(l * g)
            out[2 * i + 1] = soft(r * g)
        }
        limGain = g
    }

    private fun soft(x: Float): Float {
        val a = abs(x)
        if (a <= THRESHOLD) return x
        val y = THRESHOLD + (1f - THRESHOLD) * tanh((a - THRESHOLD) / (1f - THRESHOLD))
        return if (x < 0) -y else y
    }

    override fun close() {
        synchronized(lock) {
            closed = true
            voices.values.forEach { it.close() }
            voices.clear()
        }
    }
}
