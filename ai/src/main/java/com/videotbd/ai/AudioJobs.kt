package com.videotbd.ai

import android.content.Context
import com.videotbd.core.Clip
import com.videotbd.core.ClipKind
import com.videotbd.core.MediaItem
import com.videotbd.core.MediaKind
import com.videotbd.core.Project
import com.videotbd.core.Snap
import com.videotbd.core.Speed
import com.videotbd.core.TimelineEdit
import com.videotbd.core.TrackKind
import com.videotbd.engine.audio.AudioMixer
import com.videotbd.nativelib.BeatDetector
import com.videotbd.nativelib.LoudnessMeter
import kotlinx.coroutines.Job
import java.io.IOException
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToLong

internal object Scan {
    /** Clean audio is suggested from this noise floor up ... */
    const val CLEAN_DB = -62f
    /** ... reaching full strength here. */
    const val FULL_DB = -35f
    /** Above this floor the sound counts as noisy. */
    const val NOISY_DB = -55f
    /** Frames quieter than this are digital silence, not a noise floor. */
    private const val SILENCE_DB = -100f

    fun scan(context: Context, media: MediaItem, job: Job?, onProgress: (Float) -> Boolean): AudioScan.Result {
        val progress = Progress(job, onProgress)
        val analyzer = FrameAnalyzer()
        val lufs = LoudnessMeter(2, AudioMixer.RATE).use { meter ->
            val ok = AudioDecoder.decode(context, media.uri, 2, { AudioMixer.RATE }, progress = progress) { stereo ->
                meter.add(stereo)
                analyzer.add(Mixdown.toMono(stereo, stereo.size / 2))
            }
            if (!ok) throw IOException("${media.name.ifEmpty { media.uri }} has no sound")
            analyzer.finish()
            meter.integrated
        }
        val vad = analyzer.vad.toArray()
        val rms = analyzer.rmsDb.toArray()
        val speech = speechFrames(vad)

        // Frames outside speech (with 50 ms around it) that are not digital silence.
        val isSpeech = BooleanArray(vad.size)
        for (r in speech) for (i in max(0, r[0] - 5) until min(vad.size, r[1] + 5)) isSpeech[i] = true
        val quiet = rms.filterIndexed { i, v -> !isSpeech[i] && v > SILENCE_DB }.toFloatArray()
        val audible = rms.filter { it > SILENCE_DB }.toFloatArray()
        val floor = when {
            quiet.size >= 50 -> quantile(quiet, 0.10)
            audible.isNotEmpty() -> quantile(audible, 0.05)
            else -> -120f
        }
        val strength = ((floor - CLEAN_DB) / (FULL_DB - CLEAN_DB)).coerceIn(0f, 1f)
        return AudioScan.Result(
            speechUs = speech.map { it[0] * FRAME_US..it[1] * FRAME_US },
            noiseFloorDb = floor,
            lufs = lufs,
            suggestedStrength = Math.round(strength * 20) / 20f,
            noisy = floor > NOISY_DB,
            noisyUs = noisyRanges(rms, isSpeech),
        )
    }

    /**
     * Noisy stretches: each 0.5 s window's local floor is the 20th percentile of the non-speech frames within
     * 1 s of it (speech-only windows keep the last state), with hysteresis 3 dB under [NOISY_DB].
     */
    private fun noisyRanges(rms: FloatArray, isSpeech: BooleanArray): List<LongRange> {
        val win = 50
        val windows = (rms.size + win - 1) / win
        val out = mutableListOf<LongRange>()
        var noisy = false
        var start = 0
        var decided = false
        for (w in 0 until windows) {
            val from = max(0, w * win - 100)
            val to = min(rms.size, (w + 1) * win + 100)
            val vals = (from until to).filter { !isSpeech[it] && rms[it] > SILENCE_DB }.map { rms[it] }.toFloatArray()
            if (vals.size >= 10) {
                val local = quantile(vals, 0.2)
                if (!noisy && local > NOISY_DB) {
                    noisy = true
                    // Windows before the first decision (speech from the start) take its state.
                    start = if (decided) w * win else 0
                    decided = true
                } else if (noisy && local < NOISY_DB - 3) {
                    noisy = false
                    out.add(start * FRAME_US..w * win * FRAME_US)
                }
                decided = true
            }
        }
        if (noisy) out.add(start * FRAME_US..rms.size * FRAME_US)
        // Close gaps under 1 s.
        val merged = mutableListOf<LongRange>()
        for (r in out) {
            val last = merged.lastOrNull()
            if (last != null && r.first - last.last < 1_000_000) merged[merged.size - 1] = last.first..r.last else merged.add(r)
        }
        return merged
    }
}

internal object Beats {
    /** Beat detection keeps at most this much audio in memory (10 min). */
    private const val MAX_US = 600_000_000L

    fun detect(context: Context, media: MediaItem, job: Job?): BeatSync.Beats {
        val progress = Progress(job, { true })
        val info = AudioDecoder.probe(context, media.uri) ?: throw IOException("${media.name.ifEmpty { media.uri }} has no sound")
        val rate = if (info.sampleRate == 44_100 || info.sampleRate == 48_000) info.sampleRate else 48_000
        val durationUs = min(MAX_US, if (info.durationUs > 0) info.durationUs else media.durationUs.takeIf { it > 0 } ?: MAX_US)
        val mono = FloatList((durationUs * rate / 1_000_000 + rate).toInt().coerceAtMost(Int.MAX_VALUE / 2))
        AudioDecoder.decode(context, media.uri, 1, { rate }, 0, MAX_US, progress) { mono.addAll(it) }
        val r = BeatDetector.detect(mono.toArray(), rate)
        return BeatSync.Beats(r.bpm, r.beatsSeconds.map { (it * 1e6).roundToLong() })
    }

    /** Clips keep at least this long when recut. */
    const val MIN_CUT_US = 400_000L

    fun autoCut(project: Project, musicClipId: String, everyNth: Int): Project {
        val music = project.clipById(musicClipId) ?: return project
        if (project.trackOf(musicClipId)?.kind == TrackKind.MAIN) return project // recutting would move the music
        val n = max(1, everyNth)
        val beats = music.beatsUs.sorted().mapNotNull { Snap.timelineTimeOfSource(music, it) }.distinct().sorted()
            .filterIndexed { i, _ -> i % n == 0 }
        if (beats.isEmpty() || project.main.locked) return project
        var p = project
        for (id in project.main.clips.map { it.id }) {
            val c = p.clipById(id) ?: continue
            val candidates = beats.filter { it >= c.startUs + MIN_CUT_US }
            if (candidates.isEmpty()) break
            val target = candidates.minBy { abs(it - c.endUs) }
            var q = trimTo(p, id, target)
            val end = q.clipById(id)!!.endUs
            if (abs(end - target) > 1_000) {
                // The source ends before the beat: the latest beat it reaches, else leave the clip.
                val reachable = candidates.lastOrNull { it <= end }
                q = if (reachable != null) trimTo(p, id, reachable) else p
            }
            p = q
        }
        return p
    }

    /** Trims a main-track clip's end to [targetUs] (a few passes: a transition's clamp can move its start). */
    private fun trimTo(project: Project, id: String, targetUs: Long): Project {
        var p = project
        repeat(3) {
            val c = p.clipById(id) ?: return p
            val d = targetUs - c.endUs
            if (d == 0L) return p
            val next = TimelineEdit.trimEnd(p, id, d)
            if (next.clipById(id)?.endUs == c.endUs) return p
            p = next
        }
        return p
    }
}

internal object Gain {
    const val MAX_DB = 24f

    /** Whether a clip makes sound: audio, or video with sound, not muted (nor its track). */
    fun audible(p: Project, c: Clip): Boolean {
        if (!c.hasSound || c.audio.muted || c.freeze) return false
        if (p.trackOf(c.id)?.muted == true) return false
        val m = p.mediaById(c.mediaId) ?: return false
        return m.kind == MediaKind.AUDIO || (m.kind == MediaKind.VIDEO && m.hasAudio)
    }

    fun clipLufs(context: Context, p: Project, clipId: String, progress: Progress?): Double {
        val c = p.clipById(clipId) ?: throw IllegalArgumentException("No clip $clipId")
        if (!c.hasSound) return Double.NEGATIVE_INFINITY
        val m = p.mediaById(c.mediaId) ?: return Double.NEGATIVE_INFINITY
        if (m.kind == MediaKind.IMAGE || c.kind == ClipKind.IMAGE) return Double.NEGATIVE_INFINITY
        val span = Speed.sourceSpanUs(c)
        if (span <= 0) return Double.NEGATIVE_INFINITY
        return LoudnessMeter(2, AudioMixer.RATE).use { meter ->
            val ok = AudioDecoder.decode(context, m.uri, 2, { AudioMixer.RATE }, c.sourceInUs, c.sourceInUs + span, progress) { meter.add(it) }
            if (ok) meter.integrated else Double.NEGATIVE_INFINITY
        }
    }

    fun normalizeClips(context: Context, project: Project, ids: List<String>, target: Double, job: Job?, onProgress: (Float) -> Boolean): Project {
        val progress = Progress(job, onProgress)
        val clips = ids.mapNotNull { project.clipById(it) }.filter { audible(project, it) }
        var p = project
        for ((i, c) in clips.withIndex()) {
            val lufs = clipLufs(context, project, c.id, progress.sub(i.toFloat() / clips.size, (i + 1f) / clips.size))
            if (!lufs.isFinite() || lufs < -70) continue // silence: leave it
            val gain = (target - lufs).toFloat().coerceIn(-MAX_DB, MAX_DB)
            p = TimelineEdit.updateClip(p, c.id) { it.copy(audio = it.audio.copy(normalizeDb = gain)) }
        }
        progress.report(1f)
        return p
    }

    fun mixLufs(context: Context, project: Project, progress: Progress?): Double =
        LoudnessMeter(2, AudioMixer.RATE).use { meter ->
            Mixdown.render(context, project, 0, project.durationUs, progress) { stereo, frames -> meter.add(stereo, frames) }
            meter.integrated
        }

    fun normalizeMix(context: Context, project: Project, target: Double, job: Job?, onProgress: (Float) -> Boolean): Project {
        val progress = Progress(job, onProgress)
        if (project.durationUs <= 0) return project
        val lufs = mixLufs(context, project, progress)
        if (!lufs.isFinite() || lufs < -70) return project
        val diff = (target - lufs).toFloat()
        var p = project
        for (t in project.tracks) for (c in t.clips) {
            if (!audible(project, c)) continue
            p = TimelineEdit.updateClip(p, c.id) { it.copy(audio = it.audio.copy(normalizeDb = (it.audio.normalizeDb + diff).coerceIn(-MAX_DB, MAX_DB))) }
        }
        return p
    }
}

internal object Speech {
    fun ranges(context: Context, project: Project, job: Job?, onProgress: (Float) -> Boolean): List<LongRange> {
        val progress = Progress(job, onProgress)
        if (project.durationUs <= 0) return emptyList()
        val analyzer = FrameAnalyzer()
        Mixdown.render(context, project, 0, project.durationUs, progress) { stereo, frames -> analyzer.add(Mixdown.toMono(stereo, frames)) }
        analyzer.finish()
        return speechFrames(analyzer.vad.toArray()).map { it[0] * FRAME_US..min(project.durationUs, it[1] * FRAME_US) }
    }
}
