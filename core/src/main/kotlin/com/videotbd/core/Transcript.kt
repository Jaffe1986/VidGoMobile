package com.videotbd.core

import kotlin.math.max
import kotlin.math.min

/**
 * Text-based editing: the transcript is the project's caption words in timeline time. Deleting words,
 * silences or filler words becomes ripple-deleted time ranges ([TimelineEdit.rippleDeleteRanges]).
 */
object Transcript {
    /** Filler words per language (lower case, punctuation stripped). Multi-word fillers are matched in order. */
    val fillers: Map<String, List<String>> = mapOf(
        "en" to listOf("um", "uh", "uhm", "umm", "uhh", "uhhh", "ummm", "er", "erm", "ah", "ahh", "hmm", "hm", "mm", "mmm", "mhm",
            "like", "you know", "i mean", "sort of", "kind of"),
        "fr" to listOf("euh", "heu", "bah", "ben", "genre", "tu vois", "en fait"),
        "es" to listOf("eh", "este", "o sea", "pues", "bueno"),
        "de" to listOf("äh", "ähm", "öhm", "halt", "sozusagen"),
    )

    /** The fillers that are only removed when said on their own (e.g. "like" in "I like it" is not a filler). */
    private val weakFillers = setOf("like", "you know", "i mean", "sort of", "kind of", "genre", "en fait", "pues", "bueno", "halt", "este")

    fun words(p: Project): List<Word> = p.captions.flatMap { c ->
        c.words.ifEmpty { Captions.spreadWords(c.text.split(Regex("\\s+")).filter { it.isNotBlank() }, c.startUs, c.endUs) }
    }.sortedBy { it.startUs }

    fun normalize(w: String) = w.lowercase().trim().trim { !it.isLetterOrDigit() && it != '\'' }

    /**
     * Ranges covering filler words. Weak fillers count only when set off by a pause of [pauseUs] on
     * either side or by commas, so meaningful uses stay.
     */
    fun fillerRanges(words: List<Word>, language: String = "en", pauseUs: Long = 150_000): List<LongRange> {
        val list = fillers[language] ?: fillers.getValue("en")
        val out = mutableListOf<LongRange>()
        var i = 0
        while (i < words.size) {
            var matched = 0
            for (f in list.sortedByDescending { it.count { c -> c == ' ' } }) {
                val parts = f.split(' ')
                if (i + parts.size > words.size) continue
                if (parts.indices.all { normalize(words[i + it].text) == parts[it] }) {
                    val weak = f in weakFillers
                    val before = if (i > 0) words[i].startUs - words[i - 1].endUs else Long.MAX_VALUE
                    val last = words[i + parts.size - 1]
                    val after = if (i + parts.size < words.size) words[i + parts.size].startUs - last.endUs else Long.MAX_VALUE
                    val commas = (i > 0 && words[i - 1].text.trim().endsWith(",")) || last.text.trim().endsWith(",")
                    if (!weak || before >= pauseUs || after >= pauseUs || commas) { matched = parts.size; break }
                }
            }
            if (matched > 0) {
                out.add(words[i].startUs..words[i + matched - 1].endUs)
                i += matched
            } else i++
        }
        return out
    }

    /**
     * Ranges of silence: gaps between words longer than [minGapUs], keeping [paddingUs] of air on each
     * side. Also the lead-in before the first word and the tail after the last, inside [0, endUs).
     */
    fun silenceRanges(words: List<Word>, endUs: Long, minGapUs: Long = 700_000, paddingUs: Long = 150_000): List<LongRange> {
        if (words.isEmpty()) return emptyList()
        val out = mutableListOf<LongRange>()
        var prevEnd = 0L
        var first = true
        for (w in words) {
            val gap = w.startUs - prevEnd
            val padBefore = if (first) 0 else paddingUs
            if (gap >= minGapUs) {
                val s = prevEnd + padBefore
                val e = w.startUs - paddingUs
                if (e - s > 0) out.add(s..e)
            }
            prevEnd = max(prevEnd, w.endUs)
            first = false
        }
        if (endUs - prevEnd >= minGapUs) out.add(prevEnd + paddingUs..endUs)
        return out
    }

    /**
     * Speech as blocks for [silenceRanges]: where voice activity found speech, plus the start of every transcribed
     * word (an estimated spoken length, never past the next word), so a quiet word is never cut. Word timings
     * alone can't find pauses: their ends are stretched to the next word for highlighting.
     */
    fun speechBlocks(speech: List<LongRange>, words: List<Word>): List<Word> {
        val cores = words.mapIndexed { i, w ->
            val est = (w.text.length * 65_000L).coerceIn(150_000L, 600_000L)
            val next = words.getOrNull(i + 1)?.startUs ?: Long.MAX_VALUE
            w.startUs..minOf(w.startUs + est, maxOf(w.startUs + 1, next))
        }
        return TimelineEdit.mergeRanges(speech + cores).map { Word("", it.first, it.last) }
    }

    /**
     * Where pauses and fillers may be cut: the time covered by clips that carry speech. Without a [selection]:
     * video clips with sound (any lane) and audio clips that hold voice (sound taken from a video, voice-overs,
     * text to speech). With a selection: only the selected clips that have sound. Photos, text and colour clips
     * never count (a silent photo is not a pause to cut), nor does music unless it is selected.
     */
    fun speechSpans(p: Project, selection: Set<String> = emptySet()): List<LongRange> {
        fun hasSound(c: Clip): Boolean {
            val m = p.mediaById(c.mediaId) ?: return false
            return when (c.kind) {
                ClipKind.VIDEO -> m.hasAudio && !c.freeze
                ClipKind.AUDIO -> true
                else -> false
            }
        }
        fun voice(c: Clip): Boolean {
            val m = p.mediaById(c.mediaId) ?: return false
            return when (c.kind) {
                ClipKind.VIDEO -> m.hasAudio && !c.freeze && !c.audio.muted
                ClipKind.AUDIO -> m.kind == MediaKind.VIDEO || m.name.startsWith("Voice-over") || m.name.startsWith("Speech")
                else -> false
            }
        }
        val clips = p.tracks.filter { !it.muted }.flatMap { it.clips }
        val chosen = if (selection.isEmpty()) clips.filter { voice(it) } else clips.filter { it.id in selection && hasSound(it) }
        return TimelineEdit.mergeRanges(chosen.map { it.startUs..it.endUs })
    }

    /** The parts of [ranges] inside [spans] (both sorted or not; the result is merged and sorted). */
    fun restrict(ranges: List<LongRange>, spans: List<LongRange>): List<LongRange> {
        val s = TimelineEdit.mergeRanges(spans)
        val out = ArrayList<LongRange>()
        for (r in TimelineEdit.mergeRanges(ranges)) for (span in s) {
            val a = maxOf(r.first, span.first)
            val b = minOf(r.last, span.last)
            if (b > a) out += a..b
        }
        return TimelineEdit.mergeRanges(out)
    }

    /** Ranges for the chosen words (by index), joining neighbours into one range. */
    fun wordRanges(words: List<Word>, indices: Set<Int>): List<LongRange> {
        val out = mutableListOf<LongRange>()
        for (i in indices.sorted()) {
            val w = words[i]
            // Take the pause after a deleted word too (up to the next word), so the cut sounds natural.
            val end = if (i + 1 < words.size) min(words[i + 1].startUs, w.endUs + 200_000) else w.endUs
            out.add(w.startUs..max(end, w.endUs))
        }
        return TimelineEdit.mergeRanges(out)
    }
}
