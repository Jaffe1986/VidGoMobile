package com.videotbd.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CoreMiscTest {
    private val sec = 1_000_000L

    @Test
    fun keyframeEases() {
        val v = AnimFloat(0f, listOf(Key(0, 0f), Key(100, 10f)))
        assertEquals(5f, v.at(50), 1e-5f)
        assertEquals(0f, v.at(-5), 0f)
        assertEquals(10f, v.at(500), 0f)
        val hold = AnimFloat(0f, listOf(Key(0, 0f, Ease.HOLD), Key(100, 10f)))
        assertEquals(0f, hold.at(99), 0f)
        val out = AnimFloat(0f, listOf(Key(0, 0f, Ease.EASE_OUT), Key(100, 10f)))
        assertEquals(1.25f, out.at(50), 1e-4f) // t^3
        val inOut = AnimFloat(0f, listOf(Key(0, 0f, Ease.EASE_IN_OUT), Key(100, 10f)))
        assertEquals(5f, inOut.at(50), 1e-4f)
        // Smooth through three points passes through the middle one.
        val smooth = AnimFloat(0f, listOf(Key(0, 0f, Ease.SMOOTH), Key(100, 10f, Ease.SMOOTH), Key(200, 0f)))
        assertEquals(10f, smooth.at(100), 1e-4f)
    }

    @Test
    fun setAndRemoveKeys() {
        var v = AnimFloat(3f)
        v = Keyframes.setKey(v, 0, 1f)
        v = Keyframes.setKey(v, 100, 2f)
        assertEquals(2, v.keys.size)
        v = Keyframes.set(v, 100, 4f)
        assertEquals(4f, v.at(100), 0f)
        v = Keyframes.removeKey(Keyframes.removeKey(v, 0), 100)
        assertFalse(v.animated)
    }

    @Test
    fun speedCurveIntegrates() {
        val clip = Clip(kind = ClipKind.VIDEO, durationUs = 10 * sec, speedCurve = listOf(SpeedPoint(0f, 2f), SpeedPoint(1f, 2f)))
        assertEquals(20.0 * sec, Speed.sourceSpanUs(clip).toDouble(), 1000.0)
        assertEquals(10.0 * sec, Speed.sourceTimeUs(clip, 5 * sec).toDouble(), 1000.0)
        // A ramp from 1x to 3x averages 2x.
        val ramp = clip.copy(speedCurve = listOf(SpeedPoint(0f, 1f), SpeedPoint(1f, 3f)))
        assertEquals(2.0, Speed.curveMean(ramp.speedCurve), 1e-3)
        // Monotonic source time.
        val times = (0..100).map { Speed.sourceTimeUs(ramp, it * sec / 10) }
        assertTrue(times.zipWithNext().all { (a, b) -> b >= a })
        assertEquals(Speed.sourceSpanUs(ramp).toDouble(), times.last().toDouble(), 50_000.0)
    }

    @Test
    fun setSpeedCurveKeepsSourceSpan() {
        val m = MediaItem(id = "m", uri = "x", kind = MediaKind.VIDEO, durationUs = 10 * sec)
        var p = TimelineEdit.addToMain(Project(), listOf(m))
        val id = p.main.clips[0].id
        p = TimelineEdit.setSpeedCurve(p, id, Speed.presets.getValue("montage"))
        val c = p.clipById(id)!!
        assertEquals(10.0 * sec, Speed.sourceSpanUs(c).toDouble(), 20_000.0)
    }

    @Test
    fun historyUndoRedoAndMerge() {
        val h = History(0)
        h.push(1)
        h.push(2, "drag")
        h.push(3, "drag")
        h.push(4, "drag")
        assertEquals(4, h.present)
        assertEquals(1, h.undo()) // the drag was one step
        assertEquals(0, h.undo())
        assertFalse(h.canUndo)
        assertEquals(1, h.redo())
        h.push(9)
        assertFalse(h.canRedo)
    }

    @Test
    fun projectJsonRoundTrip() {
        val m = MediaItem(id = "m", uri = "content://x/1", kind = MediaKind.VIDEO, durationUs = 5 * sec)
        var p = TimelineEdit.addToMain(Project(name = "Trip"), listOf(m))
        p = TimelineEdit.addText(p, sec).first
        p = p.copy(captions = listOf(Caption(startUs = 0, endUs = sec, text = "Hi", words = listOf(Word("Hi", 0, sec)))))
        val text = ProjectJson.encode(p)
        assertTrue(text.contains("\"format\": \"videotbd-mobile-project\""))
        assertFalse(text.contains("\"flipH\"")) // defaults left out
        assertEquals(p, ProjectJson.decode(text))
        try {
            ProjectJson.decode(text.replace("\"version\": 1", "\"version\": 99"))
            throw AssertionError("expected refusal")
        } catch (_: ProjectJson.FormatException) {
        }
    }

    @Test
    fun fillersAndSilences() {
        val words = listOf(
            Word("So,", 0, 300_000), Word("um", 600_000, 800_000), Word("I", 1_000_000, 1_100_000),
            Word("like", 1_100_000, 1_300_000), Word("it.", 1_300_000, 1_500_000),
            Word("Like,", 4_000_000, 4_200_000), Word("really.", 4_200_000, 4_700_000),
        )
        val fillers = Transcript.fillerRanges(words)
        // "um" goes; "like" in "I like it" stays; "Like," set off by a pause goes.
        assertEquals(listOf(600_000L..800_000L, 4_000_000L..4_200_000L), fillers)
        val silences = Transcript.silenceRanges(words, 6_000_000)
        assertEquals(listOf(1_650_000L..3_850_000L, 4_850_000L..6_000_000L), silences)
    }

    @Test
    fun duckingWritesKeys() {
        val clip = Clip(kind = ClipKind.AUDIO, startUs = 0, durationUs = 20 * sec)
        val v = Ducking.duck(clip, listOf(5 * sec..8 * sec))
        assertEquals(0f, v.at(0), 0f)
        assertEquals(-12f, v.at(6 * sec), 1e-4f)
        assertEquals(0f, v.at(10 * sec), 0f)
    }

    @Test
    fun snapsToNearest() {
        assertEquals(100L, Snap.snap(95, listOf(0, 100, 300), 10))
        assertEquals(null, Snap.snap(150, listOf(0, 100, 300), 10))
    }

    @Test
    fun silencesFromSpeechAndWords() {
        // The user's test video: "this video..." then a 4 s pause, words stretched across it for highlighting.
        val words = listOf(Word("this", 1_700_000, 2_140_000), Word("video...", 2_140_000, 6_280_000), Word("solely", 6_280_000, 6_700_000))
        val speech = listOf(1_600_000L..2_700_000L, 6_200_000L..7_000_000L)
        val blocks = Transcript.speechBlocks(speech, words)
        val silences = Transcript.silenceRanges(blocks, 8_000_000)
        // The pause 2.7..6.2 s (padded) is found although the word "video..." was stretched over it.
        assertTrue(silences.any { it.first <= 2_900_000 && it.last >= 6_000_000 })
        // A quiet word with no voice activity is still protected.
        val quiet = Transcript.speechBlocks(listOf(0L..1_000_000L), listOf(Word("um", 3_000_000, 3_000_000)))
        assertTrue(quiet.any { 3_000_000 in it.startUs..it.endUs })
    }

    @Test
    fun silencesAreOnlyCutWhereThereIsSpeechBearingSound() {
        val v = MediaItem(id = "v", uri = "x", kind = MediaKind.VIDEO, durationUs = 10 * sec, hasAudio = true)
        val photo = MediaItem(id = "i", uri = "y", kind = MediaKind.IMAGE)
        val music = MediaItem(id = "m", uri = "z", name = "song.m4a", kind = MediaKind.AUDIO, durationUs = 20 * sec, hasAudio = true)
        var p = TimelineEdit.addToMain(Project(), listOf(v, photo)) // video 0-10 s, photo 10-13 s
        p = TimelineEdit.addOverlayMedia(p, music, 0).first        // music under everything
        // No selection: only the video (music and the photo don't count), so a pause over the photo isn't cut.
        assertEquals(listOf(0L..10 * sec), Transcript.speechSpans(p))
        val silences = listOf(2 * sec..3 * sec, 11 * sec..12 * sec)
        assertEquals(listOf(2 * sec..3 * sec), Transcript.restrict(silences, Transcript.speechSpans(p)))
        // Extracted audio (video muted, its sound on an audio lane) still counts.
        val (p2, aid) = TimelineEdit.detachAudio(p, p.main.clips[0].id)
        assertEquals(listOf(0L..10 * sec), Transcript.speechSpans(p2))
        // With a selection: only the selected clips with sound (the music, when the user picks it).
        val musicId = p.tracks.first { it.kind == TrackKind.AUDIO }.clips[0].id
        assertEquals(listOf(0L..20 * sec), Transcript.speechSpans(p, setOf(musicId)))
        assertEquals(emptyList<LongRange>(), Transcript.speechSpans(p, setOf(p.main.clips[1].id))) // the photo alone
        assertTrue(aid != null)
    }
}
