package com.videotbd.core

/**
 * Maps clip time (timeline time from the clip start) to source time, for constant speed, speed curves,
 * reverse and frame holds. A speed curve is a list of (t, speed) points over the clip's timeline length,
 * interpolated smoothly; source time is the integral of speed.
 */
object Speed {
    /** Curve presets like the competitors' (t, speed). */
    val presets: Map<String, List<SpeedPoint>> = mapOf(
        "montage" to listOf(SpeedPoint(0f, 1f), SpeedPoint(0.3f, 4f), SpeedPoint(0.5f, 0.5f), SpeedPoint(0.7f, 4f), SpeedPoint(1f, 1f)),
        "hero" to listOf(SpeedPoint(0f, 2f), SpeedPoint(0.4f, 2f), SpeedPoint(0.5f, 0.25f), SpeedPoint(0.6f, 2f), SpeedPoint(1f, 2f)),
        "bullet" to listOf(SpeedPoint(0f, 3f), SpeedPoint(0.35f, 0.2f), SpeedPoint(0.65f, 0.2f), SpeedPoint(1f, 3f)),
        "flash_in" to listOf(SpeedPoint(0f, 5f), SpeedPoint(0.4f, 1f), SpeedPoint(1f, 1f)),
        "flash_out" to listOf(SpeedPoint(0f, 1f), SpeedPoint(0.6f, 1f), SpeedPoint(1f, 5f)),
    )

    private const val STEPS = 256

    fun curveSpeedAt(curve: List<SpeedPoint>, t: Double): Double {
        if (curve.isEmpty()) return 1.0
        if (t <= curve.first().t) return curve.first().speed.toDouble()
        if (t >= curve.last().t) return curve.last().speed.toDouble()
        val i = curve.indexOfLast { it.t <= t }.coerceAtMost(curve.size - 2)
        val a = curve[i]
        val b = curve[i + 1]
        val u = ((t - a.t) / (b.t - a.t)).coerceIn(0.0, 1.0)
        val s = u * u * (3 - 2 * u) // smoothstep between points
        return a.speed + (b.speed - a.speed) * s
    }

    /** Mean speed of a curve: source length = timeline length x mean speed. */
    fun curveMean(curve: List<SpeedPoint>): Double {
        var sum = 0.0
        for (i in 0 until STEPS) sum += curveSpeedAt(curve, (i + 0.5) / STEPS)
        return sum / STEPS
    }

    /** Source time used by the clip (before speed): what the clip consumes from the source. */
    fun sourceSpanUs(clip: Clip): Long = when {
        clip.freeze -> 0
        clip.speedCurve.isNotEmpty() -> (clip.durationUs * curveMean(clip.speedCurve)).toLong()
        else -> (clip.durationUs * clip.speed.toDouble()).toLong()
    }

    /** Timeline length a source span takes at the clip's speed. */
    fun timelineLengthUs(clip: Clip, sourceSpanUs: Long): Long = when {
        clip.freeze -> clip.durationUs
        clip.speedCurve.isNotEmpty() -> (sourceSpanUs / curveMean(clip.speedCurve)).toLong()
        else -> (sourceSpanUs / clip.speed.toDouble()).toLong()
    }

    /** Source time for a time inside the clip (0..durationUs). */
    fun sourceTimeUs(clip: Clip, clipTimeUs: Long): Long {
        if (clip.freeze) return clip.sourceInUs
        val local = clipTimeUs.coerceIn(0, clip.durationUs)
        val consumed: Double = if (clip.speedCurve.isEmpty()) {
            local * clip.speed.toDouble()
        } else {
            // Integrate the curve up to t (midpoint rule, enough for frame accuracy).
            val t = local.toDouble() / clip.durationUs
            val n = maxOf(1, (STEPS * t).toInt())
            var sum = 0.0
            for (i in 0 until n) sum += curveSpeedAt(clip.speedCurve, t * (i + 0.5) / n)
            sum / n * local
        }
        val span = sourceSpanUs(clip)
        return if (clip.reversed) clip.sourceInUs + span - consumed.toLong() else clip.sourceInUs + consumed.toLong()
    }

    /** Playback speed at a time inside the clip (for pitch and audio stretch). */
    fun speedAt(clip: Clip, clipTimeUs: Long): Double = when {
        clip.freeze -> 0.0
        clip.speedCurve.isNotEmpty() -> curveSpeedAt(clip.speedCurve, clipTimeUs.toDouble() / clip.durationUs)
        else -> clip.speed.toDouble()
    }
}
