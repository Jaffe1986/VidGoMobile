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
            result.add(Caption(startUs = start, endUs = end, text = t.text.trim(), words = normalizeWords(words, start, end)))
        }
        return result
    }

    // ---- editing helpers for the caption editor ----------------------------------------------------

    fun replace(list: List<Caption>, c: Caption): List<Caption> = list.map { if (it.id == c.id) c else it }

    fun setText(list: List<Caption>, id: String, text: String): List<Caption> = list.map { c ->
        if (c.id != id) c else {
            val tokens = text.split(Regex("\\s+")).filter { it.isNotBlank() }
            c.copy(text = text, words = normalizeWords(retext(c.words, tokens, c.startUs, c.endUs), c.startUs, c.endUs))
        }
    }

    /** Lower case without punctuation, for comparing a word with its caption text ("Fed." matches "fed"). */
    fun normalizeToken(t: String): String = t.lowercase().filter { it.isLetterOrDigit() || it == '\'' }

    /**
     * New words for edited caption text, keeping the timing of what was spoken. Same word count (a correction
     * such as "Go to" -> "goats are"): each new word takes its predecessor's times. Otherwise unchanged words
     * (matched by a longest common subsequence) keep their times and new words are fitted between them.
     */
    fun retext(old: List<Word>, tokens: List<String>, start: Long, end: Long): List<Word> {
        if (tokens.isEmpty()) return emptyList()
        if (old.isEmpty()) return spreadWords(tokens, start, end)
        if (old.size == tokens.size) return old.mapIndexed { i, w -> w.copy(text = tokens[i]) }
        val a = old.map { normalizeToken(it.text) }
        val b = tokens.map { normalizeToken(it) }
        val lcs = Array(a.size + 1) { IntArray(b.size + 1) }
        for (i in a.indices.reversed()) for (j in b.indices.reversed())
            lcs[i][j] = if (a[i] == b[j] && a[i].isNotEmpty()) lcs[i + 1][j + 1] + 1 else maxOf(lcs[i + 1][j], lcs[i][j + 1])
        // Matched new word index -> old word.
        val matched = HashMap<Int, Word>()
        var i = 0
        var j = 0
        while (i < a.size && j < b.size) {
            when {
                a[i] == b[j] && a[i].isNotEmpty() -> { matched[j] = old[i]; i++; j++ }
                lcs[i + 1][j] >= lcs[i][j + 1] -> i++
                else -> j++
            }
        }
        // Fill runs of new words between matched anchors (or the caption edges) evenly.
        val out = ArrayList<Word>(tokens.size)
        var k = 0
        while (k < tokens.size) {
            val m = matched[k]
            if (m != null) { out.add(m.copy(text = tokens[k])); k++; continue }
            var e = k
            while (e < tokens.size && matched[e] == null) e++
            val from = out.lastOrNull()?.endUs ?: start
            val to = matched[e]?.startUs ?: end
            out.addAll(spreadWords(tokens.subList(k, e), from, maxOf(from + 1, to)))
            k = e
        }
        return out
    }

    /**
     * Word timings made safe for highlighting inside [start, end): in order, every word starting inside the
     * caption with room left for the words after it (so the last word gets its turn), each ending where the
     * next begins.
     */
    fun normalizeWords(words: List<Word>, start: Long, end: Long): List<Word> {
        var ws = words.filter { it.text.isNotBlank() }
        if (ws.isEmpty() || end <= start) return ws
        val n = ws.size
        // Whisper's alignment often puts a phrase's last word on the very end of the segment (where the caption
        // ends) instead of where it is spoken. That word would get no time at all: place it one typical word
        // gap after the previous word instead.
        if (n >= 2 && !ws.last().manual && ws.last().startUs >= end - minOf(50_000L, (end - start) / 20)) {
            val gaps = ws.dropLast(1).zipWithNext { a, b -> b.startUs - a.startUs }.filter { it in 1..1_000_000 }.sorted()
            val typical = (gaps.getOrNull(gaps.size / 2) ?: 300_000L).coerceIn(150_000L, 400_000L)
            ws = ws.dropLast(1) + ws.last().copy(startUs = ws[n - 2].startUs + typical)
        }
        val span = end - start
        // A small gap between words (fast speech keeps its rhythm) and a real turn for the last word.
        val gap = minOf(60_000L, span / (2L * n)).coerceAtLeast(1)
        val lastTurn = minOf(250_000L, span / (2L * n)).coerceAtLeast(1)
        // Runs of words aligned to the same instant (an alignment failure) are spread out from that instant to the
        // next word, or the caption end, in proportion to their length, instead of all lighting at once.
        ws = spreadCollapsed(ws, start, end)
        val starts = LongArray(n)
        for ((i, w) in ws.withIndex()) { // spoken order = text order: never reorder
            // Not before the previous word (plus a gap), and early enough to leave room for the words after it.
            val lo = if (i == 0) start else starts[i - 1] + gap
            val hi = maxOf(lo, end - lastTurn - gap * (n - 1 - i))
            // A word timed by hand is kept where it was put (only clamped into the caption).
            starts[i] = if (w.manual) w.startUs.coerceIn(start, end - 1) else w.startUs.coerceIn(lo, hi).coerceAtMost(end - 1)
        }
        return ws.mapIndexed { i, w ->
            val next = if (i + 1 < n) starts[i + 1] else end
            // An explicit end inside the gap is kept (a pause with no highlight); otherwise it runs to the next word.
            val e = if (w.manual && w.endUs > starts[i] && w.endUs <= next) w.endUs else next
            w.copy(startUs = starts[i], endUs = e)
        }
    }

    private fun spreadCollapsed(ws: List<Word>, captionStart: Long, end: Long): List<Word> {
        val out = ws.toMutableList()
        val span = end - captionStart
        val same = minOf(20_000L, span / 50) // "the same instant"
        val minWord = minOf(120_000L, span / (2L * ws.size).coerceAtLeast(1))
        var i = 0
        while (i < out.size) {
            var j = i + 1
            while (j < out.size && !out[j].manual && kotlin.math.abs(out[j].startUs - out[i].startUs) <= same) j++
            if (j - i >= 2 && !out[i].manual) {
                val from = out[i].startUs
                // The next word that wasn't collapsed, else the caption end; with no room, back into the gap before.
                var to = if (j < out.size) out[j].startUs else end
                var start = from
                val need = (j - i) * minWord
                if (to - start < need) {
                    val prevStart = if (i > 0) out[i - 1].startUs + minWord else start
                    start = maxOf(prevStart, to - need).coerceAtMost(from)
                    if (to - start < need) to = start + need
                }
                val weights = (i until j).map { out[it].text.length + 1.0 }
                val total = weights.sum()
                var t = start.toDouble()
                for (k in i until j) {
                    val d = (to - start) * weights[k - i] / total
                    out[k] = out[k].copy(startUs = t.toLong(), endUs = (t + d).toLong())
                    t += d
                }
            }
            i = j
        }
        return out
    }

    /**
     * The word to highlight at timeline time [t] (normalized words), lighting up [leadUs] early; -1 between
     * words that have a pause set by hand, and before the first word.
     */
    fun activeWord(words: List<Word>, t: Long, leadUs: Long): Int {
        val i = words.indexOfLast { it.startUs - leadUs <= t }
        if (i < 0) return -1
        return if (t < words[i].endUs - leadUs || i == words.size - 1) i else if (words[i].manual) -1 else i
    }

    /**
     * Sets word [index] of caption [id] by hand (the word timing editor): [startUs, endUs) kept inside the caption
     * and in order with its neighbours (a neighbour it overlaps is shortened), marked manual so automatic
     * corrections leave it alone.
     */
    fun setWordTiming(list: List<Caption>, id: String, index: Int, startUs: Long, endUs: Long): List<Caption> = list.map { c ->
        // Blank words are dropped by normalizeWords, so indices refer to the non-blank words, as the editor shows.
        val raw = c.words.filter { it.text.isNotBlank() }
        if (c.id != id || index !in raw.indices) c else {
            // Remember the automatic timing of any word this edit moves, so Reset can bring it back.
            val ws = normalizeWords(raw, c.startUs, c.endUs).mapIndexed { k, w ->
                val r = raw[k]
                if (r.autoStartUs < 0 && !r.manual) w.copy(autoStartUs = r.startUs, autoEndUs = r.endUs) else w.copy(autoStartUs = r.autoStartUs, autoEndUs = r.autoEndUs)
            }.toMutableList()
            val minLen = 40_000L
            val lo = if (index > 0) ws[index - 1].startUs + minLen else c.startUs
            val hi = if (index + 1 < ws.size) ws[index + 1].endUs - minLen else c.endUs
            val s0 = startUs.coerceIn(lo, maxOf(lo, hi - minLen))
            val e0 = endUs.coerceIn(s0 + minLen, maxOf(s0 + minLen, hi))
            ws[index] = ws[index].copy(startUs = s0, endUs = e0, manual = true)
            if (index > 0 && ws[index - 1].endUs > s0) ws[index - 1] = ws[index - 1].copy(endUs = s0)
            if (index + 1 < ws.size && ws[index + 1].startUs < e0) ws[index + 1] = ws[index + 1].copy(startUs = e0, manual = true)
            c.copy(words = ws)
        }
    }

    /** Forgets hand-set timing for a caption's words: back to the automatic (transcribed) timing. */
    fun resetWordTiming(list: List<Caption>, id: String): List<Caption> =
        list.map { c ->
            if (c.id != id) c else c.copy(words = c.words.map { w ->
                if (w.autoStartUs >= 0) w.copy(startUs = w.autoStartUs, endUs = w.autoEndUs, manual = false, autoStartUs = -1, autoEndUs = -1)
                else w.copy(manual = false)
            })
        }

    /**
     * The characters of [text] to highlight for word [index]: by position when the text has as many words as
     * [words] (the usual case, even after corrections), otherwise by a case- and punctuation-blind search.
     */
    fun highlightRange(text: String, words: List<Word>, index: Int): IntRange? {
        if (index < 0 || index >= words.size) return null
        val spans = Regex("\\S+").findAll(text).map { it.range }.toList()
        if (spans.size == words.size) return spans[index]
        val want = normalizeToken(words[index].text)
        // Walk the earlier words first so repeats ("fed ... fed") find the right occurrence.
        var from = 0
        for (k in 0..index) {
            val target = normalizeToken(words[k].text)
            val hit = spans.withIndex().firstOrNull { (si, r) -> si >= from && normalizeToken(text.substring(r)) == target }
            if (hit == null) { if (k == index) return null else continue }
            if (k == index) return if (target == want) hit.value else null
            from = hit.index + 1
        }
        return null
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
        val merged = a.copy(endUs = b.endUs, text = a.text.trim() + " " + b.text.trim(), words = normalizeWords(a.words + b.words, a.startUs, b.endUs))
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
