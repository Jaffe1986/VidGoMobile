package com.videotbd.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

/** Ported from the desktop tests/tst_captions.cpp and tst_speech.cpp (frames there, microseconds here). */
class CaptionsTest {
    private fun s(seconds: Double) = (seconds * 1_000_000).toLong()

    @Test
    fun subRipRoundTrip() {
        val list = listOf(
            Caption(startUs = s(1.0), endUs = s(3.0), text = "Hello"),
            Caption(startUs = s(4.0), endUs = s(5.6), text = "Two\nlines"),
            Caption(startUs = s(3600.0), endUs = s(3601.0), text = "An hour in"),
        )
        val srt = Captions.toSrt(list)
        assertTrue(srt.startsWith("1\n00:00:01,000 --> 00:00:03,000\nHello\n\n2\n00:00:04,000 --> 00:00:05,600\nTwo\nlines\n"))
        assertTrue(srt.contains("3\n01:00:00,000 --> 01:00:01,000\nAn hour in"))
        val back = Captions.fromSrt(srt)
        assertEquals(3, back.size)
        for (i in 0 until 3) {
            assertEquals(list[i].startUs, back[i].startUs)
            assertEquals(list[i].endUs, back[i].endUs)
            assertEquals(list[i].text, back[i].text)
        }
    }

    @Test
    fun readsMessySubRip() {
        val srt = "\uFEFF" + "1\r\n00:00:02.5 --> 00:00:06,000\r\n  First  \r\n\r\n" +
            "00:00:05,000 --> 00:00:07,000\r\nSecond\r\n\r\n\r\n3\r\nnot a time\r\nJunk\r\n"
        val list = Captions.fromSrt(srt)
        assertEquals(2, list.size)
        assertEquals(s(2.5), list[0].startUs)
        assertEquals("First", list[0].text)
        assertEquals(s(5.0), list[0].endUs) // trimmed to where the next begins
        assertEquals(s(5.0), list[1].startUs)
        try {
            Captions.fromSrt("nothing here")
            throw AssertionError("expected an error")
        } catch (_: Captions.SrtException) {
        }
    }

    @Test
    fun findsAndInserts() {
        var list = listOf(Caption(startUs = 0, endUs = 10, text = "a"), Caption(startUs = 20, endUs = 30, text = "b"))
        assertEquals("a", Captions.at(list, 5)?.text)
        assertNull(Captions.at(list, 15))
        assertEquals("b", Captions.at(list, 29)?.text)
        assertNull(Captions.at(list, 30))
        list = Captions.insert(list, Caption(startUs = 5, endUs = 35, text = "c"))
        assertEquals(2, list.size)
        assertEquals("a", list[0].text)
        assertEquals(5L, list[0].endUs)
        assertEquals("c", list[1].text)
    }

    @Test
    fun timedTextBecomesCaptions() {
        val timed = listOf(
            TimedText(4.0, 5.0, " Second "),
            TimedText(1.0, 2.0, "First"), // out of order
            TimedText(5.1, 5.2, "Quick"), // short: lasts 0.8 s unless the next comes sooner
            TimedText(7.0, 8.0, "   "), // nothing to show
            TimedText(9.0, 10.0, "Last"),
        )
        val list = Captions.fromTimed(timed, s(4.0))
        assertEquals(4, list.size)
        assertEquals("First", list[0].text)
        assertEquals(s(5.0), list[0].startUs)
        assertEquals(s(6.0), list[0].endUs)
        assertEquals("Second", list[1].text)
        assertEquals(s(8.0), list[1].startUs)
        assertEquals(s(9.1), list[1].endUs) // closes the short pause up to "Quick"
        assertEquals(s(9.1), list[2].startUs)
        assertTrue(abs(list[2].endUs - s(9.9)) <= 1)
        assertEquals(s(13.0), list[3].startUs)
        for (i in 1 until list.size) assertTrue(list[i].startUs >= list[i - 1].endUs)
    }

    @Test
    fun splitsAtWordBoundaryAndMerges() {
        val words = listOf(Word("one", 0, 100), Word("two", 120, 200), Word("three", 220, 400))
        var list = listOf(Caption(id = "c", startUs = 0, endUs = 400, text = "one two three", words = words))
        list = Captions.split(list, "c", 210)
        assertEquals(2, list.size)
        assertEquals("one two", list[0].text)
        assertEquals("three", list[1].text)
        assertEquals(220L, list[1].startUs)
        list = Captions.mergeNext(list, list[0].id)
        assertEquals(1, list.size)
        assertEquals("one two three", list[0].text)
        assertEquals(400L, list[0].endUs)
    }

    @Test
    fun editingTextKeepsOrSpreadsWordTimes() {
        val words = listOf(Word("hi", 0, 100), Word("there", 100, 300))
        val list = listOf(Caption(id = "c", startUs = 0, endUs = 300, text = "hi there", words = words))
        assertEquals(words, Captions.setText(list, "c", "hi there")[0].words)
        val changed = Captions.setText(list, "c", "hello there friend")[0].words
        assertEquals(3, changed.size)
        assertEquals(0L, changed.first().startUs)
        assertTrue(changed.last().endUs in 299..300)
    }

    @Test
    fun rangeRetimesForExport() {
        val list = listOf(Caption(startUs = s(1.0), endUs = s(3.0), text = "a"), Caption(startUs = s(5.0), endUs = s(6.0), text = "b"))
        val r = Captions.range(list, s(2.0), s(5.5))
        assertEquals(2, r.size)
        assertEquals(0L, r[0].startUs)
        assertEquals(s(1.0), r[0].endUs)
        assertEquals(s(3.0), r[1].startUs)
        assertEquals(s(3.5), r[1].endUs)
    }

    // ---- karaoke word timing (user report: "Everybody's fed, goats are fed" skipped the last "fed") ----

    private fun w(t: String, a: Double, b: Double) = Word(t, s(a), s(b))

    @Test
    fun lastWordAtTheCaptionEndStillGetsItsTurn() {
        // The project's real data: the last word started exactly when the caption ended.
        val words = listOf(w("everybody's", 1.08, 1.42), w("fed", 1.86, 2.86), w("goats", 7.2, 7.38), w("are", 7.38, 8.38), w("fed", 8.98, 8.98))
        val n = Captions.normalizeWords(words, s(1.08), s(8.98))
        assertEquals(5, n.size)
        assertTrue(n.last().startUs < s(8.98))
        // It is placed one typical word gap after "are" (7.38 + 0.4), near where it is spoken (7.5-7.7 s).
        assertEquals(s(7.78), n.last().startUs)
        assertTrue("strictly increasing", n.zipWithNext().all { (a, b) -> b.startUs > a.startUs })
        assertEquals(s(8.98), n.last().endUs)
        // Words that were fine keep their times.
        assertEquals(listOf(s(1.08), s(1.86), s(7.2), s(7.38)), n.take(4).map { it.startUs })
        // Highlight lookup finds each word, including the second "fed".
        val text = "everybody's fed goats are fed"
        assertEquals(26..28, Captions.highlightRange(text, n, 4))
        assertEquals(12..14, Captions.highlightRange(text, n, 1))
    }

    @Test
    fun aRealPauseBeforeTheLastWordIsKept() {
        // "I went ... home": the last word starts well before the caption end, so it stays where it was spoken.
        val words = listOf(w("I", 0.0, 0.2), w("went", 0.2, 0.5), w("home", 2.5, 2.9))
        val n = Captions.normalizeWords(words, 0, s(3.5))
        assertEquals(s(2.5), n.last().startUs)
    }

    @Test
    fun correctingWordsKeepsTheirTiming() {
        // Whisper heard "Go to fed." and the user corrected it to "goats are fed".
        val words = listOf(w("Go", 7.08, 7.26), w("to", 7.26, 7.52), w("fed.", 7.52, 8.3))
        var list = listOf(Caption(id = "c", startUs = s(7.08), endUs = s(8.3), text = "Go to fed.", words = words))
        list = Captions.setText(list, "c", "goats are fed")
        assertEquals(listOf("goats", "are", "fed"), list[0].words.map { it.text })
        assertEquals(listOf(s(7.08), s(7.26), s(7.52)), list[0].words.map { it.startUs })
        // Adding a word keeps the unchanged words' times and fits the new one in.
        list = Captions.setText(list, "c", "the goats are fed")
        assertEquals(listOf("the", "goats", "are", "fed"), list[0].words.map { it.text })
        assertEquals(s(7.26), list[0].words[2].startUs)
        assertEquals(s(7.52), list[0].words[3].startUs)
        assertTrue(list[0].words[0].startUs < list[0].words[1].startUs)
    }

    @Test
    fun highlightIgnoresCaseAndPunctuationWhenWordCountsDiffer() {
        val words = listOf(w("Everybody's", 1.2, 1.4), w("fed.", 1.6, 2.0), w("fed.", 7.5, 8.0))
        // Text has an extra word, so position mapping can't be used; the search still finds the second "fed".
        val text = "Everybody's fed, and FED"
        assertEquals(21..23, Captions.highlightRange(text, words, 2))
        assertEquals(12..15, Captions.highlightRange(text, words, 1))
    }

    @Test
    fun collapsedWordsAreSpreadOutNotRushed() {
        // From the user's project: six words aligned to the caption's last instant.
        val words = listOf(w("goats", 46.84, 47.84), w("oh", 52.14, 52.48), w("did", 52.48, 52.62)) +
            listOf("mommy", "not", "give", "you", "treats", "and").map { w(it, 52.62, 52.62) }
        val n = Captions.normalizeWords(words, s(44.48), s(52.62))
        val run = n.drop(3)
        // They take real time each (at least ~60 ms), in order, all inside the caption.
        assertTrue(run.zipWithNext().all { (a, b) -> b.startUs - a.startUs >= 60_000 })
        assertTrue(run.last().startUs < s(52.62))
        assertTrue(n.zipWithNext().all { (a, b) -> b.startUs > a.startUs })
    }

    @Test
    fun handTimingAndResetRestoresTheTranscribedTimes() {
        val words = listOf(w("everybody's", 1.2, 1.5), w("fed", 1.6, 2.0), w("goats", 7.08, 7.26), w("are", 7.26, 7.52), w("fed", 7.52, 8.0))
        val orig = listOf(Caption(id = "c", startUs = s(1.2), endUs = s(8.3), text = "everybody's fed goats are fed", words = words))
        var list = Captions.setWordTiming(orig, "c", 1, s(1.5), s(1.8))
        val fed = list[0].words[1]
        assertTrue(fed.manual)
        assertEquals(s(1.5), fed.startUs); assertEquals(s(1.8), fed.endUs)
        // The overlapped neighbour was shortened, and both remember where they were.
        assertEquals(s(1.5), list[0].words[0].endUs)
        assertEquals(s(1.6), fed.autoStartUs)
        // A pause after a hand-set end: nothing is highlighted between 1.8 and 7.08 s (lead 0).
        val n = Captions.normalizeWords(list[0].words, s(1.2), s(8.3))
        assertEquals(-1, Captions.activeWord(n, s(3.0), 0))
        assertEquals(1, Captions.activeWord(n, s(1.6), 0))
        // Reset brings back the transcribed times.
        list = Captions.resetWordTiming(list, "c")
        assertEquals(s(1.6), list[0].words[1].startUs)
        assertEquals(s(2.0), list[0].words[1].endUs)
        assertEquals(s(1.5), list[0].words[0].endUs)
        assertTrue(list[0].words.none { it.manual })
        // Blank words don't shift the indices.
        val withBlank = listOf(orig[0].copy(words = listOf(w(" ", 1.2, 1.2)) + words))
        assertEquals("fed", Captions.setWordTiming(withBlank, "c", 1, s(1.5), s(1.8))[0].words[1].text)
    }
}
