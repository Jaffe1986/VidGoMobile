package com.videotbd.ai

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.videotbd.core.Clip
import com.videotbd.core.ClipKind
import com.videotbd.core.Project
import com.videotbd.core.Track
import com.videotbd.core.TrackKind
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.coroutines.cancellation.CancellationException

/** Whole-timeline jobs through the engine's AudioMixer: transcription, speech detection, mix loudness. */
@RunWith(AndroidJUnit4::class)
class TimelineJobsTest {
    private val tag = "TimelineJobsTest"
    private val ctx get() = TestAudio.context
    private val clipStartUs = 1_000_000L

    /** jfk.wav as one audio clip starting at 1 s. */
    private fun jfkProject(): Pair<Project, Clip> {
        val media = TestAudio.jfk()
        val clip = Clip(kind = ClipKind.AUDIO, mediaId = media.id, startUs = clipStartUs, durationUs = media.durationUs)
        return Project(media = listOf(media), tracks = listOf(Track(kind = TrackKind.MAIN), Track(kind = TrackKind.AUDIO, clips = listOf(clip)))) to clip
    }

    @Test
    fun transcribesTheTimeline() = runBlocking {
        val (p, clip) = jfkProject()
        val model = SpeechModels.forLanguage("tiny", "en")
        SpeechModels.download(ctx, model) { true }
        val t = Transcriber(ctx)
        var last = 0f
        val t0 = System.nanoTime()
        val captions = t.transcribe(p, 0, clip.endUs + 500_000, "en", model) { last = it; true }
        val seconds = (System.nanoTime() - t0) / 1e9
        Log.i(tag, "transcribed in ${"%.2f".format(seconds)} s (${t.detectedLanguage}): " + captions.joinToString(" | ") { "${it.startUs}..${it.endUs} ${it.text}" })
        val text = captions.joinToString(" ") { it.text }.lowercase()
        assertTrue(text, text.contains("country"))
        assertEquals(1f, last, 0f)
        val words = captions.flatMap { it.words }
        assertTrue(words.size >= 15)
        for (w in words) {
            assertTrue("$w before the clip", w.startUs >= clip.startUs - 50_000)
            assertTrue("$w after the clip", w.endUs <= clip.endUs + 50_000)
            assertTrue(w.endUs >= w.startUs)
        }
        for (c in captions) assertTrue(c.startUs >= 0 && c.endUs <= clip.endUs + 500_000)
        // "country" is said around 8 s into the clip.
        val country = words.first { it.text.lowercase().contains("country") }
        Log.i(tag, "country at ${country.startUs}")
        assertTrue(country.startUs in clipStartUs + 6_000_000..clipStartUs + 10_000_000)

        // Silence: nothing, quickly.
        val silent = Project(tracks = listOf(Track(kind = TrackKind.MAIN, clips = listOf(Clip(kind = ClipKind.COLOR, durationUs = 20_000_000)))))
        val t1 = System.nanoTime()
        assertTrue(t.transcribe(silent, 0, 20_000_000, "en", model) { true }.isEmpty())
        Log.i(tag, "silence took ${"%.2f".format((System.nanoTime() - t1) / 1e9)} s")

        // Cancel.
        try {
            t.transcribe(p, 0, clip.endUs, "en", model) { it < 0.5f }
            fail("not cancelled")
        } catch (_: CancellationException) {
        }
    }

    @Test
    fun detectsSpeechInTheMix() = runBlocking {
        val (p, clip) = jfkProject()
        val ranges = SpeechDetect.speechRanges(ctx, p) { true }
        Log.i(tag, "speech $ranges")
        assertTrue(ranges.isNotEmpty())
        for (r in ranges) {
            assertTrue(r.first >= clip.startUs - 50_000 && r.last <= clip.endUs + 50_000)
            assertTrue(r.last - r.first >= 250_000)
        }
        for (i in 1 until ranges.size) assertTrue(ranges[i].first - ranges[i - 1].last >= 300_000)
        assertTrue(ranges.sumOf { it.last - it.first } > 4_000_000)
    }

    @Test
    fun normalizesTheMix() = runBlocking {
        val (p, clip) = jfkProject()
        val before = Loudness.mixLufs(ctx, p)
        val q = Loudness.normalizeMix(ctx, p, -16.0) { true }
        val gain = q.clipById(clip.id)!!.audio.normalizeDb
        val after = Loudness.mixLufs(ctx, q)
        Log.i(tag, "mix $before LUFS, gain $gain dB, then $after LUFS")
        assertEquals(-16.0 - before, gain.toDouble(), 0.01)
        assertEquals(-16.0, after, 1.5)
    }
}
