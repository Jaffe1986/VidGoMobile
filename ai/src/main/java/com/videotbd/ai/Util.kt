package com.videotbd.ai

import kotlinx.coroutines.Job
import kotlin.coroutines.cancellation.CancellationException
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min

/**
 * Progress reporting with cancellation: maps 0..1 of a step onto [from]..[to] of the caller's bar, throttles
 * the callback, and throws a [CancellationException] when the callback returns false or the job is cancelled.
 */
internal class Progress(
    private val job: Job?,
    private val onProgress: (Float) -> Boolean,
    private val from: Float = 0f,
    private val to: Float = 1f,
) {
    private var last = -1f

    fun check() {
        if (job != null && !job.isActive) throw CancellationException("Cancelled")
    }

    fun report(fraction: Float) {
        check()
        val v = from + (to - from) * fraction.coerceIn(0f, 1f)
        if (v - last < 0.002f && !(v >= to && last < to)) return
        last = v
        if (!onProgress(v)) throw CancellationException("Cancelled")
    }

    /** The part [a]..[b] of this bar. */
    fun sub(a: Float, b: Float) = Progress(job, onProgress, from + (to - from) * a, from + (to - from) * b)
}

/** A growable float array. */
internal class FloatList(capacity: Int = 1024) {
    var data = FloatArray(max(16, capacity))
        private set
    var size = 0
        private set

    fun add(v: Float) {
        if (size == data.size) data = data.copyOf(data.size * 2)
        data[size++] = v
    }

    fun addAll(src: FloatArray, from: Int = 0, to: Int = src.size) {
        val n = to - from
        if (size + n > data.size) data = data.copyOf(max(data.size * 2, size + n))
        System.arraycopy(src, from, data, size, n)
        size += n
    }

    operator fun get(i: Int) = data[i]
    fun toArray(): FloatArray = data.copyOf(size)
}

internal fun dbfs(meanSquare: Double): Float = (10 * log10(meanSquare + 1e-20)).toFloat()

/** The [q] quantile (0..1) of the values (nearest rank); NaN when empty. */
internal fun quantile(values: FloatArray, q: Double): Float {
    if (values.isEmpty()) return Float.NaN
    val sorted = values.sortedArray()
    return sorted[((sorted.size - 1) * q).toInt().coerceIn(0, sorted.size - 1)]
}

/** 10 ms frames of 48 kHz audio. */
internal const val FRAME = 480
internal const val FRAME_US = 10_000L

/**
 * Speech frames from voice activity: hysteresis (on above [on], off below [off]), gaps under [mergeGapFrames]
 * closed, then stretches shorter than [minFrames] dropped. Returns [start, end) frame pairs.
 */
internal fun speechFrames(vad: FloatArray, on: Float = 0.6f, off: Float = 0.3f, minFrames: Int = 25, mergeGapFrames: Int = 30): List<IntArray> {
    val raw = mutableListOf<IntArray>()
    var start = -1
    for (i in vad.indices) {
        if (start < 0 && vad[i] > on) start = i
        else if (start >= 0 && vad[i] < off) {
            raw.add(intArrayOf(start, i))
            start = -1
        }
    }
    if (start >= 0) raw.add(intArrayOf(start, vad.size))
    val merged = mutableListOf<IntArray>()
    for (r in raw) {
        val last = merged.lastOrNull()
        if (last != null && r[0] - last[1] < mergeGapFrames) last[1] = max(last[1], r[1]) else merged.add(r)
    }
    return merged.filter { it[1] - it[0] >= minFrames }
}

/**
 * Per-10 ms analysis of a mono 48 kHz stream: voice activity (RNNoise, run in 30 s chunks with a 1 s warm-up
 * overlap so memory stays bounded) and RMS in dBFS.
 */
internal class FrameAnalyzer {
    private val chunk = 30 * 48_000
    private val warm = 48_000
    private val pending = FloatArray(chunk)
    private var pendingSize = 0
    private var tail = FloatArray(0)
    val vad = FloatList(4096)
    val rmsDb = FloatList(4096)

    fun add(mono: FloatArray, from: Int = 0, to: Int = mono.size) {
        var pos = from
        while (pos < to) {
            val n = min(to - pos, chunk - pendingSize)
            System.arraycopy(mono, pos, pending, pendingSize, n)
            pendingSize += n
            pos += n
            if (pendingSize == chunk) flushChunk()
        }
    }

    fun finish() {
        if (pendingSize >= FRAME) flushChunk()
        pendingSize = 0
    }

    private fun flushChunk() {
        val frames = pendingSize / FRAME
        val n = frames * FRAME
        val input = FloatArray(tail.size + n)
        System.arraycopy(tail, 0, input, 0, tail.size)
        System.arraycopy(pending, 0, input, tail.size, n)
        val activity = com.videotbd.nativelib.AudioCleaner.voiceActivity(input)
        val skip = tail.size / FRAME
        for (f in 0 until frames) {
            vad.add(activity.getOrElse(skip + f) { 0f })
            var s = 0.0
            val base = f * FRAME
            for (i in base until base + FRAME) s += pending[i].toDouble() * pending[i]
            rmsDb.add(dbfs(s / FRAME))
        }
        val keep = min(warm, input.size)
        tail = input.copyOfRange(input.size - keep, input.size)
        pendingSize = 0
    }
}
