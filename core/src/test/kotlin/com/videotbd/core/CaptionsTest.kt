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
}
