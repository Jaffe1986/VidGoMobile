package com.videotbd.core

import kotlin.math.abs

/** Magnetic snapping targets: playhead, clip edges, markers and music beats. */
object Snap {
    fun targets(p: Project, playheadUs: Long, excludeClipId: String? = null): List<Long> {
        val out = mutableListOf(0L, playheadUs)
        for (t in p.tracks) for (c in t.clips) {
            if (c.id == excludeClipId) continue
            out.add(c.startUs)
            out.add(c.endUs)
            for (b in c.beatsUs) {
                val tl = timelineTimeOfSource(c, b)
                if (tl != null) out.add(tl)
            }
        }
        p.markers.forEach { out.add(it.timeUs) }
        return out.distinct().sorted()
    }

    /** The timeline time a source time shows at inside a clip (constant speed only), if it is inside. */
    fun timelineTimeOfSource(c: Clip, sourceUs: Long): Long? {
        if (c.freeze || c.speedCurve.isNotEmpty()) return null
        val local = if (c.reversed) (c.sourceInUs + Speed.sourceSpanUs(c) - sourceUs) / c.speed.toDouble() else (sourceUs - c.sourceInUs) / c.speed.toDouble()
        if (local < 0 || local > c.durationUs) return null
        return c.startUs + local.toLong()
    }

    /** The target within [toleranceUs] of [timeUs] nearest to it, if any. */
    fun snap(timeUs: Long, targets: List<Long>, toleranceUs: Long): Long? =
        targets.minByOrNull { abs(it - timeUs) }?.takeIf { abs(it - timeUs) <= toleranceUs }
}
