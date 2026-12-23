package com.videotbd.core

import kotlin.math.max
import kotlin.math.min

/** Auto-ducking: lowers music under speech by writing volume keyframes (which stay editable). */
object Ducking {
    data class Settings(val depthDb: Float = -12f, val attackUs: Long = 300_000, val releaseUs: Long = 500_000, val mergeGapUs: Long = 800_000)

    /** Speech regions in timeline time from captions. */
    fun speechFromCaptions(p: Project): List<LongRange> = TimelineEdit.mergeRanges(p.captions.map { it.startUs..it.endUs })

    /** Volume keyframes for a clip (clip-relative) so it sits [Settings.depthDb] lower during speech. */
    fun duck(clip: Clip, speech: List<LongRange>, s: Settings = Settings()): AnimFloat {
        val base = clip.audio.volumeDb.at(0)
        val down = base + s.depthDb
        // Close small gaps so the music doesn't pump between sentences.
        val merged = mutableListOf<LongRange>()
        for (r in TimelineEdit.mergeRanges(speech)) {
            val last = merged.lastOrNull()
            if (last != null && r.first - last.last < s.mergeGapUs) merged[merged.size - 1] = last.first..r.last else merged.add(r)
        }
        val keys = mutableListOf<Key>()
        for (r in merged) {
            val a = r.first - clip.startUs
            val b = r.last - clip.startUs
            if (b <= 0 || a >= clip.durationUs) continue
            val a0 = max(0, a - s.attackUs)
            val b1 = min(clip.durationUs, b + s.releaseUs)
            if (a0 > 0) keys.add(Key(a0, base, Ease.EASE_IN_OUT))
            keys.add(Key(max(0, a), down))
            keys.add(Key(min(clip.durationUs, b), down, Ease.EASE_IN_OUT))
            if (b1 < clip.durationUs) keys.add(Key(b1, base))
        }
        val clean = keys.sortedBy { it.timeUs }.distinctBy { it.timeUs }
        return if (clean.isEmpty()) AnimFloat(base) else AnimFloat(base, clean)
    }

    /** Ducks every audio-track clip (music) against speech. */
    fun duckMusic(p: Project, speech: List<LongRange>, s: Settings = Settings()): Project =
        p.copy(tracks = p.tracks.map { t ->
            if (t.kind != TrackKind.AUDIO || t.locked) t else t.copy(clips = t.clips.map { c -> c.copy(audio = c.audio.copy(volumeDb = duck(c, speech, s))) })
        })
}
