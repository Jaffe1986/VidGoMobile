package com.videotbd.core

import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToLong

/** Recognised text with times in seconds (what speech-to-text gives). */
data class TimedText(val start: Double, val end: Double, val text: String, val words: List<Word> = emptyList())

/**
 * Captions: SubRip, lookup, insertion and conversion from recognised speech. A port of the desktop
 * Captions.cpp, in microseconds instead of frames. A caption list is sorted and never overlaps.
 */
object Captions {
    private fun srtTime(us: Long): String {
        val ms = (us / 1000.0).roundToLong()
        return "%02d:%02d:%02d,%03d".format(ms / 3_600_000, ms / 60_000 % 60, ms / 1000 % 60, ms % 1000)
    }

    fun toSrt(list: List<Caption>): String = buildString {
        var n = 0
        for (c in list) {
            if (c.durationUs <= 0 || c.text.isBlank()) continue
            append(++n).append('\n').append(srtTime(c.startUs)).append(" --> ").append(srtTime(c.endUs)).append('\n')
            append(c.text.trim()).append("\n\n")
        }
    }

    /** Re-times captions for an export of [fromUs, toUs): only those inside, counted from its start. */
    fun range(list: List<Caption>, fromUs: Long, toUs: Long): List<Caption> = list.mapNotNull { c ->
        val s = max(c.startUs, fromUs)
        val e = min(c.endUs, toUs)
        if (e <= s) null else c.copy(startUs = s - fromUs, endUs = e - fromUs, words = c.words.map { it.copy(startUs = it.startUs - fromUs, endUs = it.endUs - fromUs) })
    }

    class SrtException(message: String) : Exception(message)

    private val timing = Regex("""(\d+):(\d+):(\d+)[,.](\d+)\s*-->\s*(\d+):(\d+):(\d+)[,.](\d+)""")

    /** Reads SubRip; tolerates a BOM, Windows line ends, missing cue numbers, dots and overlaps. */
    fun fromSrt(text: String): List<Caption> {
        fun us(m: MatchResult, first: Int): Long {
            val g = m.groupValues
            val frac = g[first + 3].padEnd(3, '0').take(3).toInt()
            val seconds = g[first].toInt() * 3600.0 + g[first + 1].toInt() * 60.0 + g[first + 2].toInt() + frac / 1000.0
            return (seconds * 1_000_000).roundToLong()
        }
        var normalized = text.replace("\r\n", "\n").replace('\r', '\n')
        if (normalized.startsWith('\uFEFF')) normalized = normalized.substring(1)
        val list = mutableListOf<Caption>()
        for (block in normalized.split(Regex("\n\\s*\n")).filter { it.isNotEmpty() }) {
            val lines = block.split('\n').dropWhile { it.isBlank() }
            val index = if (lines.isNotEmpty() && !lines.first().contains("-->")) 1 else 0
            if (index >= lines.size) continue
            val m = timing.find(lines[index]) ?: continue
            val start = us(m, 1)
            val end = max(start + 1, us(m, 5))
            val body = lines.drop(index + 1).joinToString("\n") { it.trim() }.trim()
            if (body.isNotEmpty()) list.add(Caption(startUs = start, endUs = end, text = body))
        }
        if (list.isEmpty()) throw SrtException("No captions found")
        list.sortBy { it.startUs }
        for (i in 0 until list.size - 1)
            if (list[i].endUs > list[i + 1].startUs) list[i] = list[i].copy(endUs = max(list[i].startUs + 1, list[i + 1].startUs))
        return list
    }

    /** The caption showing at a time, if any. */
    fun at(list: List<Caption>, timeUs: Long): Caption? {
        var lo = 0
        var hi = list.size
        while (lo < hi) {
            val mid = (lo + hi) / 2
            if (list[mid].startUs <= timeUs) lo = mid + 1 else hi = mid
        }
        if (lo == 0) return null
        val c = list[lo - 1]
        return if (timeUs < c.endUs) c else null
    }

    /** Inserts a caption: trims one it overlaps the end of, and drops any it covers. */
    fun insert(list: List<Caption>, caption: Caption): List<Caption> {
        val out = mutableListOf<Caption>()
        for (c in list) {
            if (c.endUs <= caption.startUs || c.startUs >= caption.endUs) {
                out.add(c)
                continue
            }
            if (c.startUs < caption.startUs) out.add(c.copy(endUs = caption.startUs, words = c.words.filter { it.startUs < caption.startUs }))
        }
        out.add(caption)
        return out.sortedBy { it.startUs }
    }

    /**
     * Captions from recognised speech placed at [offsetUs]: in time order, each lasting at least
     * [minimumSeconds], pauses up to [bridgeSeconds] closed, never overlapping.
     */
    fun fromTimed(timed: List<TimedText>, offsetUs: Long, minimumSeconds: Double = 0.8, bridgeSeconds: Double = 0.4): List<Caption> {
        val sorted = timed.filter { it.text.isNotBlank() && it.end >= it.start }.sortedBy { it.start } // stable
        fun us(seconds: Double) = offsetUs + (seconds * 1_000_000).roundToLong()
        val result = mutableListOf<Caption>()
        for ((i, t) in sorted.withIndex()) {
            val start = max(us(t.start), result.lastOrNull()?.endUs ?: offsetUs)
            var end = max(us(t.end), us(t.start + minimumSeconds))
            if (i + 1 < sorted.size) {
                val next = us(sorted[i + 1].start)
                if (next - us(t.end) <= (bridgeSeconds * 1_000_000).roundToLong()) end = max(end, next)
                end = min(end, max(next, start + 1))
            }
            if (end <= start) continue
            val words = t.words.map { it.copy(startUs = it.startUs + offsetUs, endUs = it.endUs + offsetUs) }
            result.add(Caption(startUs = start, endUs = end, text = t.text.trim(), words = words))
        }
        return result
    }

    // ---- editing helpers for the caption editor ----------------------------------------------------

    fun replace(list: List<Caption>, c: Caption): List<Caption> = list.map { if (it.id == c.id) c else it }

    fun setText(list: List<Caption>, id: String, text: String): List<Caption> = list.map { c ->
        if (c.id != id) c else {
            // Keep word timings while the words are the same; otherwise spread the new words evenly.
            val tokens = text.split(Regex("\\s+")).filter { it.isNotBlank() }
            val words = if (c.words.map { it.text.trim() } == tokens) c.words else spreadWords(tokens, c.startUs, c.endUs)
            c.copy(text = text, words = words)
        }
    }

    fun spreadWords(tokens: List<String>, start: Long, end: Long): List<Word> {
        if (tokens.isEmpty()) return emptyList()
        val total = tokens.sumOf { it.length + 1 }.toDouble()
        var t = start.toDouble()
        return tokens.map { w ->
            val d = (end - start) * (w.length + 1) / total
            Word(w, t.toLong(), (t + d).toLong()).also { t += d }
        }
    }

    /** Splits a caption at a time: at the nearest word boundary when word times are known. */
    fun split(list: List<Caption>, id: String, atUs: Long): List<Caption> {
        val c = list.firstOrNull { it.id == id } ?: return list
        val words = c.words.ifEmpty { spreadWords(c.text.split(Regex("\\s+")).filter { it.isNotBlank() }, c.startUs, c.endUs) }
        if (words.size < 2) return list
        val cut = (1 until words.size).minByOrNull { kotlin.math.abs(words[it].startUs - atUs) }!!
        val t = words[cut].startUs
        val a = c.copy(endUs = t, text = words.take(cut).joinToString(" ") { it.text.trim() }, words = words.take(cut))
        val b = Caption(startUs = t, endUs = c.endUs, text = words.drop(cut).joinToString(" ") { it.text.trim() }, words = words.drop(cut))
        return list.flatMap { if (it.id == id) listOf(a, b) else listOf(it) }
    }

    /** Merges a caption with the one after it. */
    fun mergeNext(list: List<Caption>, id: String): List<Caption> {
        val i = list.indexOfFirst { it.id == id }
        if (i < 0 || i + 1 >= list.size) return list
        val a = list[i]
        val b = list[i + 1]
        val merged = a.copy(endUs = b.endUs, text = a.text.trim() + " " + b.text.trim(), words = a.words + b.words)
        return list.take(i) + merged + list.drop(i + 2)
    }

    /** Moves a caption's start and end, kept between its neighbours. */
    fun retime(list: List<Caption>, id: String, startUs: Long, endUs: Long): List<Caption> {
        val i = list.indexOfFirst { it.id == id }
        if (i < 0) return list
        val lo = if (i > 0) list[i - 1].endUs else 0
        val hi = if (i + 1 < list.size) list[i + 1].startUs else Long.MAX_VALUE
        val s = startUs.coerceIn(lo, hi - 1)
        val e = endUs.coerceIn(s + 1, hi)
        val c = list[i]
        val scale = if (c.durationUs > 0) (e - s).toDouble() / c.durationUs else 1.0
        val words = c.words.map { w -> w.copy(startUs = s + ((w.startUs - c.startUs) * scale).toLong(), endUs = s + ((w.endUs - c.startUs) * scale).toLong()) }
        return list.toMutableList().also { it[i] = c.copy(startUs = s, endUs = e, words = words) }
    }

    fun delete(list: List<Caption>, id: String) = list.filter { it.id != id }

    /** Removes the captions in [fromUs, toUs) (before inserting a fresh transcription there). */
    fun clearRange(list: List<Caption>, fromUs: Long, toUs: Long) = list.filter { it.endUs <= fromUs || it.startUs >= toUs }
}
