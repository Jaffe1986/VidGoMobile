package com.videotbd.core

import kotlin.math.pow

/** Keyframe interpolation, ported from the desktop Effects.cpp (`ease`, `catmullRom`, `valueAt`). */
object Keyframes {
    /** Cubic eases, as the desktop (MLT's "g", "h" and "i" keyframes). */
    fun ease(ease: Ease, t: Double): Double = when (ease) {
        Ease.EASE_OUT -> t * t * t // leaving slowly
        Ease.EASE_IN -> 1.0 - (1.0 - t).pow(3) // arriving slowly
        Ease.EASE_IN_OUT -> if (t < 0.5) 4.0 * t * t * t else 1.0 - (-2.0 * t + 2.0).pow(3) / 2.0
        else -> t
    }

    /** The same spline as MLT's smooth keyframes. */
    fun catmullRom(p0: Double, p1: Double, p2: Double, p3: Double, t: Double): Double {
        val t2 = t * t
        val t3 = t2 * t
        return 0.5 * ((2.0 * p1) + (-p0 + p2) * t + (2.0 * p0 - 5.0 * p1 + 4.0 * p2 - p3) * t2 +
            (-p0 + 3.0 * p1 - 3.0 * p2 + p3) * t3)
    }

    fun valueAt(v: AnimFloat, timeUs: Long): Float {
        val k = v.keys
        if (k.isEmpty()) return v.value
        if (timeUs <= k.first().timeUs) return k.first().value
        if (timeUs >= k.last().timeUs) return k.last().value
        // The last keyframe at or before the time.
        var lo = 0
        var hi = k.size - 1
        while (lo < hi) {
            val mid = (lo + hi + 1) / 2
            if (k[mid].timeUs <= timeUs) lo = mid else hi = mid - 1
        }
        val a = k[lo]
        val b = k[lo + 1]
        val t = (timeUs - a.timeUs).toDouble() / (b.timeUs - a.timeUs).toDouble()
        return when (a.ease) {
            Ease.HOLD -> a.value
            Ease.LINEAR -> lerp(a.value, b.value, t)
            Ease.SMOOTH -> catmullRom(
                (if (lo > 0) k[lo - 1] else a).value.toDouble(), a.value.toDouble(), b.value.toDouble(),
                (if (lo + 2 < k.size) k[lo + 2] else b).value.toDouble(), t,
            ).toFloat()
            else -> lerp(a.value, b.value, ease(a.ease, t))
        }
    }

    private fun lerp(a: Float, b: Float, t: Double) = (a + (b - a) * t).toFloat()

    /** Adds or replaces the keyframe at [timeUs]; an unanimated value becomes animated from its constant. */
    fun setKey(v: AnimFloat, timeUs: Long, value: Float, ease: Ease = Ease.LINEAR): AnimFloat {
        val keys = v.keys.filter { it.timeUs != timeUs } + Key(timeUs, value, ease)
        return AnimFloat(value, keys.sortedBy { it.timeUs })
    }

    /** Sets the value: at the time when animated, otherwise the constant. */
    fun set(v: AnimFloat, timeUs: Long, value: Float): AnimFloat =
        if (v.animated) setKey(v, timeUs, value, v.keys.firstOrNull { it.timeUs == timeUs }?.ease ?: Ease.LINEAR) else AnimFloat(value)

    fun removeKey(v: AnimFloat, timeUs: Long): AnimFloat {
        val keys = v.keys.filter { it.timeUs != timeUs }
        return AnimFloat(if (keys.isEmpty()) valueAt(v, timeUs) else v.value, keys)
    }

    fun hasKeyNear(v: AnimFloat, timeUs: Long, toleranceUs: Long): Key? =
        v.keys.firstOrNull { kotlin.math.abs(it.timeUs - timeUs) <= toleranceUs }

    /** Keeps keyframes inside a trimmed clip: shifts them by [-offsetUs] and drops those outside [0, lengthUs]. */
    fun retime(v: AnimFloat, offsetUs: Long, lengthUs: Long): AnimFloat {
        if (!v.animated) return v
        val shifted = v.keys.map { it.copy(timeUs = it.timeUs - offsetUs) }
        val inside = shifted.filter { it.timeUs in 0..lengthUs }.toMutableList()
        // Keep the value at the new edges when keys fall outside, so the animation looks the same.
        if (shifted.any { it.timeUs < 0 } && inside.none { it.timeUs == 0L }) inside.add(0, Key(0, valueAt(v, offsetUs)))
        if (shifted.any { it.timeUs > lengthUs } && inside.none { it.timeUs == lengthUs }) inside.add(Key(lengthUs, valueAt(v, offsetUs + lengthUs)))
        return AnimFloat(v.value, inside.sortedBy { it.timeUs })
    }
}
