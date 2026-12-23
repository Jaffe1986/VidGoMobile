package com.videotbd.ai

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.videotbd.core.Clip
import com.videotbd.core.ClipKind
import com.videotbd.core.MediaItem
import com.videotbd.core.MediaKind
import com.videotbd.core.Project
import com.videotbd.core.Track
import com.videotbd.core.TrackKind
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.math.abs

/** Per-media jobs (own decoder): audio scan, beats, clip loudness, and the pure beat recut. */
@RunWith(AndroidJUnit4::class)
class AudioJobsTest {
    private val tag = "AudioJobsTest"
    private val ctx get() = TestAudio.context

    @Test
    fun scanFindsSpeechAndNoise() = runBlocking {
        val clean = TestAudio.jfk()
        val noisy = TestAudio.noisyJfk(-35.0)
        val t0 = System.nanoTime()
        val a = AudioScan.scan(ctx, clean)
        Log.i(tag, "scan took ${"%.2f".format((System.nanoTime() - t0) / 1e9)} s")
        val b = AudioScan.scan(ctx, noisy)
        Log.i(tag, "clean: floor ${a.noiseFloorDb} dB, ${a.lufs} LUFS, strength ${a.suggestedStrength}, noisy ${a.noisy}, speech ${a.speechUs}, noisyUs ${a.noisyUs}")
        Log.i(tag, "noisy: floor ${b.noiseFloorDb} dB, ${b.lufs} LUFS, strength ${b.suggestedStrength}, noisy ${b.noisy}, speech ${b.speechUs}, noisyUs ${b.noisyUs}")
        // Speech is found, inside the file, and covers most of the 11 s.
        assertTrue(a.speechUs.isNotEmpty())
        assertTrue(a.speechUs.all { it.first >= 0 && it.last <= clean.durationUs + 10_000 })
        val speechTotal = a.speechUs.sumOf { it.last - it.first }
        assertTrue("speech $speechTotal us", speechTotal in 4_000_000..11_000_000)
        assertTrue(a.lufs in -35.0..-10.0)
        // The added noise is detected.
        assertTrue(b.noisy)
        assertTrue(b.noiseFloorDb > a.noiseFloorDb + 5)
        assertEquals(-35f, b.noiseFloorDb, 4f)
        assertTrue(b.suggestedStrength > a.suggestedStrength)
        assertTrue(b.noisyUs.isNotEmpty())
        assertEquals(0L, b.noisyUs.first().first)
        // The noise-only tail (11..14 s) is marked noisy.
        assertTrue(b.noisyUs.any { it.first <= 12_000_000 && it.last >= 13_500_000 })
    }

    @Test
    fun beatsOfClickTrack() = runBlocking {
        val media = TestAudio.wavMedia("clicks.wav", TestAudio.clickTrack(44100, 30), 44100)
        val beats = BeatSync.detect(ctx, media)
        Log.i(tag, "beats ${beats.bpm} BPM, ${beats.beatsUs.size}, first ${beats.beatsUs.take(3)}")
        assertEquals(120.0, beats.bpm, 1.0)
        assertTrue(beats.beatsUs.size in 55..62)
        for (b in beats.beatsUs.drop(1).dropLast(1)) {
            val k = Math.round((b - 250_000) / 500_000.0)
            assertEquals(250_000.0 + k * 500_000, b.toDouble(), 30_000.0)
        }
        // Stored on the clip.
        val clip = Clip(kind = ClipKind.AUDIO, mediaId = media.id, durationUs = media.durationUs)
        val p = Project(media = listOf(media), tracks = listOf(Track(kind = TrackKind.MAIN), Track(kind = TrackKind.AUDIO, clips = listOf(clip))))
        val q = BeatSync.applyBeats(p, clip.id, beats)
        assertEquals(beats.beatsUs, q.clipById(clip.id)!!.beatsUs)
    }

    @Test
    fun autoCutToBeats() {
        val beats = (0 until 60).map { 250_000L + it * 500_000L }
        val music = MediaItem(uri = "file:///music", kind = MediaKind.AUDIO, durationUs = 30_000_000, hasAudio = true)
        val long = MediaItem(uri = "file:///long", kind = MediaKind.VIDEO, durationUs = 10_000_000, hasAudio = true)
        val short = MediaItem(uri = "file:///short", kind = MediaKind.VIDEO, durationUs = 1_400_000, hasAudio = true)
        val musicClip = Clip(kind = ClipKind.AUDIO, mediaId = music.id, startUs = 100_000, durationUs = 20_000_000, beatsUs = beats)
        val mains = listOf(
            Clip(kind = ClipKind.VIDEO, mediaId = long.id, durationUs = 1_300_000),
            Clip(kind = ClipKind.VIDEO, mediaId = short.id, durationUs = 1_400_000), // can't grow: 1.4 s source
            Clip(kind = ClipKind.VIDEO, mediaId = long.id, sourceInUs = 2_000_000, durationUs = 2_100_000),
            Clip(kind = ClipKind.VIDEO, mediaId = long.id, durationUs = 450_000),
            Clip(kind = ClipKind.IMAGE, durationUs = 3_000_000),
        )
        var start = 0L
        val laid = mains.map { c -> c.copy(startUs = start).also { start += c.durationUs } }
        val p = Project(
            media = listOf(music, long, short),
            tracks = listOf(Track(kind = TrackKind.MAIN, clips = laid), Track(kind = TrackKind.AUDIO, clips = listOf(musicClip))),
        )
        val beatTimes = beats.map { it + 100_000 }.toSet()
        for (n in listOf(1, 2)) {
            val q = BeatSync.autoCutToBeats(p, musicClip.id, n)
            val clips = q.main.clips
            Log.i(tag, "every $n: " + clips.joinToString { "${it.startUs}..${it.endUs}" })
            val allowed = beats.filterIndexed { i, _ -> i % n == 0 }.map { it + 100_000 }.toSet()
            for (c in clips) {
                assertTrue("cut ${c.endUs} not on a beat", c.endUs in allowed)
                assertTrue(c.durationUs >= 400_000)
                assertTrue(c.endUs in beatTimes)
            }
            // Back to back (the track rippled).
            for (i in 1 until clips.size) assertEquals(clips[i - 1].endUs, clips[i].startUs)
            // The 1.4 s clip never outgrows its source (its nearest beat would need 0.1 s more).
            assertTrue(clips[1].durationUs <= 1_400_000)
            // The music is untouched.
            assertEquals(musicClip, q.clipById(musicClip.id))
        }
        // Every beat: 1.3 s -> 1.35 (nearest beat after the 0.1 s offset).
        val q = BeatSync.autoCutToBeats(p, musicClip.id, 1)
        assertEquals(1_350_000L, q.main.clips[0].endUs)
        // The 1.4 s clip ends 2.75: the nearest beat 2.85 needs more source, so it falls back to 2.35.
        assertEquals(2_350_000L, q.main.clips[1].endUs)
        assertTrue(abs(q.main.clips[0].durationUs - 1_300_000) <= 250_000)
    }

    @Test
    fun clipLoudness() = runBlocking {
        // 2 s at -20 dBFS then 3 s at -30 dBFS (1 kHz sine, mono: -23 and -33 LUFS; played on both channels +3 dB).
        val x = TestAudio.sine(1000.0, 48000, 2.0, 0.1) + TestAudio.sine(1000.0, 48000, 3.0, 0.0316)
        val media = TestAudio.wavMedia("levels.wav", x, 48000)
        val whole = Clip(kind = ClipKind.AUDIO, mediaId = media.id, durationUs = 2_000_000)
        val tail = Clip(kind = ClipKind.AUDIO, mediaId = media.id, startUs = 3_000_000, sourceInUs = 2_000_000, durationUs = 3_000_000)
        var p = Project(media = listOf(media), tracks = listOf(Track(kind = TrackKind.MAIN), Track(kind = TrackKind.AUDIO, clips = listOf(whole, tail))))
        val a = Loudness.clipLufs(ctx, p, whole.id)
        val b = Loudness.clipLufs(ctx, p, tail.id)
        Log.i(tag, "clip loudness $a, $b LUFS")
        assertEquals(-20.0, a, 0.5)
        assertEquals(-30.0, b, 0.5)
        // The clip's own normalize gain is not counted.
        p = com.videotbd.core.TimelineEdit.updateClip(p, whole.id) { it.copy(audio = it.audio.copy(normalizeDb = 6f)) }
        assertEquals(a, Loudness.clipLufs(ctx, p, whole.id), 0.01)
        // Normalized to -16: +4 dB and +14 dB.
        val q = Loudness.normalizeClips(ctx, p, listOf(whole.id, tail.id), -16.0) { true }
        assertEquals(4f, q.clipById(whole.id)!!.audio.normalizeDb, 0.5f)
        assertEquals(14f, q.clipById(tail.id)!!.audio.normalizeDb, 0.5f)
    }
}
