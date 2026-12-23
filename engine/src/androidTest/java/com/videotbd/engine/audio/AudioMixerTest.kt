package com.videotbd.engine.audio

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.videotbd.core.AnimFloat
import com.videotbd.core.Clip
import com.videotbd.core.ClipKind
import com.videotbd.core.Denoise
import com.videotbd.core.Key
import com.videotbd.core.MediaKind
import com.videotbd.core.Project
import com.videotbd.core.SpeedPoint
import com.videotbd.core.TimelineEdit
import com.videotbd.core.Track
import com.videotbd.core.TrackKind
import com.videotbd.core.Transition
import com.videotbd.core.anim
import com.videotbd.engine.audio.TestMedia.argmax
import com.videotbd.engine.audio.TestMedia.audioClip
import com.videotbd.engine.audio.TestMedia.context
import com.videotbd.engine.audio.TestMedia.db
import com.videotbd.engine.audio.TestMedia.file
import com.videotbd.engine.audio.TestMedia.frameOfS
import com.videotbd.engine.audio.TestMedia.maxAbs
import com.videotbd.engine.audio.TestMedia.media
import com.videotbd.engine.audio.TestMedia.project
import com.videotbd.engine.audio.TestMedia.render
import com.videotbd.engine.audio.TestMedia.renderProject
import com.videotbd.engine.audio.TestMedia.rms
import com.videotbd.engine.audio.TestMedia.toneAmp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin
import kotlin.math.sqrt

@RunWith(AndroidJUnit4::class)
class AudioMixerTest {
    private val tag = "AudioMixerTest"
    private val r48 = 48_000
    private val tolF = 480 // 10 ms

    private fun clickFile(name: String, rate: Int, ch: Int, seconds: Double, times: List<Double>, aac: Boolean = false) =
        TestMedia.clicks(rate, seconds, times, ch = ch).let {
            if (aac) TestMedia.writeAac(file(name), it, rate, ch) else TestMedia.writeWav(file(name), it, rate, ch)
        }

    private fun assertClickAt(out: FloatArray, expectS: Double, what: String, tol: Int = tolF) {
        val at = argmax(out, expectS - 0.1, expectS + 0.1)
        Log.i(tag, "$what: click at frame $at, expected ${frameOfS(expectS)} (${(at - frameOfS(expectS)) / 48.0} ms)")
        assertEquals(what, frameOfS(expectS).toDouble(), at.toDouble(), tol.toDouble())
        assertTrue("$what: click is there (${abs(out[2 * at])})", abs(out[2 * at]) > 0.2f)
    }

    @Test
    fun clickComesOutAtItsTimelineTime() {
        // Click at source 1.0 s; the clip starts at 0.5 s on the timeline and at 0.3 s in the source: 1.2 s.
        for ((name, rate, ch, aac) in listOf(
            Quad("c48.wav", 48_000, 1, false),
            Quad("c441.wav", 44_100, 2, false),
            Quad("c22.wav", 22_050, 1, false),
            Quad("c441.m4a", 44_100, 2, true),
            Quad("c48.m4a", 48_000, 1, true),
        )) {
            val f = clickFile(name, rate, ch, 3.0, listOf(1.0), aac)
            val m = media(f, MediaKind.AUDIO, 3_000_000)
            val c = audioClip(m, 500_000, 2_000_000, sourceInUs = 300_000)
            val out = renderProject(project(listOf(m), c), 0, 3.0)
            assertClickAt(out, 1.2, name)
            // Nothing outside the clip.
            assertEquals(0.0, rms(out, 0.0, 0.49), 1e-6)
            assertEquals(0.0, rms(out, 2.51, 3.0), 1e-6)
        }
    }

    @Test
    fun videoClipOnMainTrackPlaysItsSound() {
        val f = clickFile("v48.wav", 48_000, 2, 3.0, listOf(0.5, 2.0))
        val m = media(f, MediaKind.VIDEO, 3_000_000, hasAudio = true)
        val c = Clip(kind = ClipKind.VIDEO, mediaId = m.id, durationUs = 3_000_000)
        val p = Project(media = listOf(m), tracks = listOf(Track(kind = TrackKind.MAIN, clips = listOf(c))))
        val out = renderProject(p, 0, 3.0)
        assertClickAt(out, 0.5, "video 0.5")
        assertClickAt(out, 2.0, "video 2.0")
    }

    @Test
    fun volumeAndFades() {
        val f = TestMedia.writeWav(file("tone1k.wav"), TestMedia.sine(1000.0, r48, 4.0, 0.5), r48, 1)
        val m = media(f, MediaKind.AUDIO, 4_000_000)
        val ref = rms(renderProject(project(listOf(m), audioClip(m, 0, 4_000_000)), 0, 4.0), 1.0, 2.0)
        assertEquals(db(0.5 / sqrt(2.0)), db(ref), 0.1)

        // Constant -6 dB.
        val v6 = renderProject(project(listOf(m), audioClip(m, 0, 4_000_000) { it.copy(audio = it.audio.copy(volumeDb = anim(-6f))) }), 0, 4.0)
        assertEquals(-6.0, db(rms(v6, 1.0, 2.0)) - db(ref), 0.1)

        // Keyframed: 0 dB at 0 s to -20 dB at 2 s, linear in dB: -10 dB at 1 s.
        val kv = AnimFloat(0f, listOf(Key(0, 0f), Key(2_000_000, -20f)))
        val kOut = renderProject(project(listOf(m), audioClip(m, 0, 4_000_000) { it.copy(audio = it.audio.copy(volumeDb = kv)) }), 0, 4.0)
        assertEquals(-10.0, db(rms(kOut, 0.99, 1.01)) - db(ref), 0.3)
        assertEquals(-20.0, db(rms(kOut, 2.5, 3.5)) - db(ref), 0.2)

        // Normalize gain adds to the volume.
        val nOut = renderProject(project(listOf(m), audioClip(m, 0, 4_000_000) { it.copy(audio = it.audio.copy(normalizeDb = -3f)) }), 0, 4.0)
        assertEquals(-3.0, db(rms(nOut, 1.0, 2.0)) - db(ref), 0.1)

        // Equal-power fades of 1 s: sin(pi/4) = -3 dB halfway, sin(pi/8) a quarter in.
        val fOut = renderProject(
            project(listOf(m), audioClip(m, 0, 4_000_000) { it.copy(audio = it.audio.copy(fadeInUs = 1_000_000, fadeOutUs = 1_000_000)) }), 0, 4.0,
        )
        fun gainAt(s: Double) = rms(fOut, s - 0.005, s + 0.005) / ref
        assertEquals(sin(PI / 8), gainAt(0.25), 0.02)
        assertEquals(sin(PI / 4), gainAt(0.5), 0.02)
        assertEquals(1.0, gainAt(2.0), 0.02)
        assertEquals(sin(PI / 4), gainAt(3.5), 0.02)
        assertEquals(sin(PI / 8), gainAt(3.75), 0.02)
        assertTrue(gainAt(3.995) < 0.02)
    }

    @Test
    fun doubleSpeedHalvesTheDuration() {
        // Clicks at source 1.0 and 3.0 s; a 2x clip of 2 s plays all 4 s of source.
        val f = clickFile("sp.wav", 44_100, 1, 4.0, listOf(1.0, 3.0))
        val m = media(f, MediaKind.AUDIO, 4_000_000)
        val c = audioClip(m, 0, 2_000_000) { it.copy(speed = 2f, audio = it.audio.copy(pitchKeep = false)) }
        val out = renderProject(project(listOf(m), c), 0, 3.0)
        assertClickAt(out, 0.5, "2x click 1")
        assertClickAt(out, 1.5, "2x click 2")
        assertEquals(0.0, rms(out, 2.01, 3.0), 1e-6)

        // Tone with a 0.2 s gap at 1.0 s: at 2x without pitch keeping the tone doubles, with it the pitch stays.
        val tone = TestMedia.sine(500.0, r48, 4.0, 0.5).also { x -> for (i in 48_000 until 57_600) x[i] = 0f }
        val tf = TestMedia.writeWav(file("sp_tone.wav"), tone, r48, 1)
        val tm = media(tf, MediaKind.AUDIO, 4_000_000)
        for (keep in listOf(false, true)) {
            val tc = audioClip(tm, 0, 2_000_000) { it.copy(speed = 2f, audio = it.audio.copy(pitchKeep = keep)) }
            val o = renderProject(project(listOf(tm), tc), 0, 3.0)
            val fq = TestMedia.frequency(o, 0.1, 0.45)
            Log.i(tag, "2x pitchKeep=$keep: frequency $fq Hz")
            assertEquals(if (keep) 500.0 else 1000.0, fq, 15.0)
            // The gap moves to 0.5..0.6 s.
            assertTrue("gap pitchKeep=$keep ${rms(o, 0.51, 0.59)}", rms(o, 0.515, 0.585) < 0.02)
            assertTrue(rms(o, 0.45, 0.49) > 0.2 && rms(o, 0.62, 0.66) > 0.2)
            // It ends at 2 s.
            assertTrue(rms(o, 1.8, 1.95) > 0.2)
            assertEquals(0.0, rms(o, 2.01, 3.0), 1e-6)
        }

        // Half speed with the pitch kept: 1 s of source over 2 s, pitch unchanged, the gap at 2.0..2.4 s.
        val hc = audioClip(tm, 0, 4_000_000, sourceInUs = 0) { it.copy(speed = 0.5f) }
        val ho = renderProject(project(listOf(tm), hc), 0, 4.0)
        assertEquals(500.0, TestMedia.frequency(ho, 0.5, 1.5), 15.0)
        assertTrue(rms(ho, 2.05, 2.35) < 0.02 && rms(ho, 1.8, 1.95) > 0.2 && rms(ho, 2.45, 2.6) > 0.2)
    }

    /** Clip time (µs) at which the clip reaches source time [sourceUs], by bisection on Speed.sourceTimeUs. */
    private fun clipTimeOf(c: Clip, sourceUs: Long): Long {
        var lo = 0L
        var hi = c.durationUs
        while (hi - lo > 1) {
            val mid = (lo + hi) / 2
            if (com.videotbd.core.Speed.sourceTimeUs(c, mid) < sourceUs) lo = mid else hi = mid
        }
        return hi
    }

    private val curve = listOf(SpeedPoint(0f, 1f), SpeedPoint(0.5f, 3f), SpeedPoint(1f, 1f))

    @Test
    fun speedCurveFollowsTheSpeedMapping() {
        // Rate change (pitch follows the speed): every source click lands where Speed maps it.
        val f = clickFile("curve.wav", 48_000, 1, 10.0, (1..9).map { it.toDouble() })
        val m = media(f, MediaKind.AUDIO, 10_000_000)
        val c = audioClip(m, 0, 4_000_000) { it.copy(speedCurve = curve, audio = it.audio.copy(pitchKeep = false)) }
        val out = renderProject(project(listOf(m), c), 0, 4.0)
        for (s in 1..9) {
            val t = clipTimeOf(c, s * 1_000_000L)
            if (t >= c.durationUs - 20_000) continue
            assertClickAt(out, t / 1e6, "curve click $s")
        }
    }

    @Test
    fun speedCurveWithPitchKeptStaysInSync() {
        // A 500 Hz tone with 0.2 s gaps; the curve speeds it up to 3x and back with the pitch kept (WSOLA).
        val gaps = listOf(1.5, 4.0, 6.5)
        val tone = TestMedia.sine(500.0, r48, 10.0, 0.5).also { x -> for (g in gaps) for (i in frameOfS(g) until frameOfS(g + 0.2)) x[i] = 0f }
        val f = TestMedia.writeWav(file("curve_tone.wav"), tone, r48, 1)
        val m = media(f, MediaKind.AUDIO, 10_000_000)
        val c = audioClip(m, 0, 4_000_000) { it.copy(speedCurve = curve) }
        val out = renderProject(project(listOf(m), c), 0, 4.0)
        // The pitch stays 500 Hz wherever the speed is (windows whose source holds no gap).
        val windows = (2..36).map { it / 10.0 }.filter { s ->
            val a = com.videotbd.core.Speed.sourceTimeUs(c, (s * 1e6).toLong()) / 1e6
            val b = com.videotbd.core.Speed.sourceTimeUs(c, ((s + 0.1) * 1e6).toLong()) / 1e6
            gaps.none { g -> b > g - 0.05 && a < g + 0.25 }
        }
        assertTrue(windows.size > 10)
        for (s in windows) {
            val fq = TestMedia.frequency(out, s, s + 0.1)
            Log.i(tag, "curve pitch kept at $s s: $fq Hz")
            assertEquals(500.0, fq, 15.0)
        }
        // Each gap's centre (lowest 10 ms energy) is where the mapping puts the source gap's centre.
        for (g in gaps) {
            val expect = clipTimeOf(c, ((g + 0.1) * 1e6).toLong()) / 1e6
            var bestT = 0.0
            var bestE = Double.MAX_VALUE
            var t = expect - 0.06
            while (t < expect + 0.06) {
                val e = rms(out, t - 0.005, t + 0.005)
                if (e < bestE) {
                    bestE = e
                    bestT = t
                }
                t += 0.0005
            }
            // Centre of the quiet stretch around the minimum.
            var lo = bestT
            var hi = bestT
            while (rms(out, lo - 0.0025, lo + 0.0025) < 0.05 && lo > expect - 0.2) lo -= 0.0005
            while (rms(out, hi - 0.0025, hi + 0.0025) < 0.05 && hi < expect + 0.2) hi += 0.0005
            val centre = (lo + hi) / 2
            Log.i(tag, "curve gap at source $g: centre ${"%.4f".format(centre)} s, expected ${"%.4f".format(expect)} s")
            assertEquals("gap $g", expect, centre, 0.010)
        }
    }

    @Test
    fun reversedClipPlaysBackwards() {
        // Source clicks at 1.0 (big) and 2.0 s (small); reversed clip over source 0.5..2.5 s.
        val x = TestMedia.clicks(44_100, 3.0, listOf(1.0), 0.8f).also { it[(2.0 * 44_100).toInt()] = 0.4f }
        val f = TestMedia.writeWav(file("rev.wav"), x, 44_100, 1)
        val m = media(f, MediaKind.AUDIO, 3_000_000)
        val c = audioClip(m, 1_000_000, 2_000_000, sourceInUs = 500_000) { it.copy(reversed = true) }
        val out = renderProject(project(listOf(m), c), 0, 4.0)
        // Source time at clip time t is 2.5 - t: the 2.0 s click at t = 0.5, the 1.0 s click at t = 1.5.
        assertClickAt(out, 1.5, "reversed small")
        assertClickAt(out, 2.5, "reversed big")
        assertTrue(abs(out[2 * argmax(out, 2.4, 2.6)]) > abs(out[2 * argmax(out, 1.4, 1.6)]))
    }

    @Test
    fun mutingSilences() {
        val f = TestMedia.writeWav(file("mute.wav"), TestMedia.sine(440.0, r48, 2.0, 0.5), r48, 1)
        val a = media(f, MediaKind.AUDIO, 2_000_000)
        val v = media(f, MediaKind.VIDEO, 2_000_000, hasAudio = true)
        val vSilent = media(f, MediaKind.VIDEO, 2_000_000, hasAudio = false)
        val all = listOf(a, v, vSilent)
        fun proj(vararg tracks: Track) = Project(media = all, tracks = listOf(Track(kind = TrackKind.MAIN)) + tracks)
        val clipA = audioClip(a, 0, 2_000_000)
        val clipV = Clip(kind = ClipKind.VIDEO, mediaId = v.id, durationUs = 2_000_000)
        assertTrue(maxAbs(renderProject(proj(Track(kind = TrackKind.AUDIO, clips = listOf(clipA))), 0, 1.0)) > 0.4f)
        assertTrue(maxAbs(renderProject(proj(Track(kind = TrackKind.OVERLAY, clips = listOf(clipV))), 0, 1.0)) > 0.4f)
        val silent = listOf(
            "muted track" to proj(Track(kind = TrackKind.AUDIO, muted = true, clips = listOf(clipA))),
            "muted clip" to proj(Track(kind = TrackKind.AUDIO, clips = listOf(clipA.copy(audio = clipA.audio.copy(muted = true))))),
            "muted video" to proj(Track(kind = TrackKind.OVERLAY, clips = listOf(clipV.copy(audio = clipV.audio.copy(muted = true))))),
            "frozen video" to proj(Track(kind = TrackKind.OVERLAY, clips = listOf(clipV.copy(freeze = true)))),
            "video without sound" to proj(Track(kind = TrackKind.OVERLAY, clips = listOf(clipV.copy(mediaId = vSilent.id)))),
            "volume -60" to proj(Track(kind = TrackKind.AUDIO, clips = listOf(clipA.copy(audio = clipA.audio.copy(volumeDb = anim(-60f)))))),
            "text clip" to proj(Track(kind = TrackKind.TEXT, clips = listOf(Clip(kind = ClipKind.TEXT, durationUs = 2_000_000)))),
        )
        for ((what, p) in silent) assertEquals(what, 0f, maxAbs(renderProject(p, 0, 1.0)), 0f)
    }

    @Test
    fun offlineMediaIsSilentNotFatal() {
        val m = media(file("does_not_exist.m4a"), MediaKind.AUDIO, 2_000_000)
        val ok = TestMedia.writeWav(file("ok.wav"), TestMedia.sine(440.0, r48, 2.0, 0.3), r48, 1)
        val okM = media(ok, MediaKind.AUDIO, 2_000_000)
        val junk = file("junk.m4a").apply { writeBytes(ByteArray(5000) { it.toByte() }) }
        val junkM = media(junk, MediaKind.AUDIO, 2_000_000)
        val out = renderProject(project(listOf(m, okM, junkM), audioClip(m, 0, 2_000_000), audioClip(okM, 0, 2_000_000), audioClip(junkM, 0, 2_000_000)), 0, 2.0)
        assertEquals(0.3 / sqrt(2.0), rms(out, 0.5, 1.5), 0.01)
    }

    /** A busy project: resampling, Sonic, rate change, a curve, reverse, Clean audio, voice effect, keyframes, fades. */
    private fun busyProject(): Project {
        val a = TestMedia.writeWav(file("g_a.wav"), TestMedia.sine(330.0, r48, 8.0, 0.3, ch = 2), r48, 2)
        val b = TestMedia.writeAac(file("g_b.m4a"), TestMedia.sine(550.0, 44_100, 8.0, 0.3, ch = 2), 44_100, 2)
        val n = TestMedia.writeWav(file("g_n.wav"), TestMedia.noise(32_000, 8.0, 0.05).also { x ->
            val s = TestMedia.sine(220.0, 32_000, 8.0, 0.2)
            for (i in x.indices) x[i] += s[i]
        }, 32_000, 1)
        val ma = media(a, MediaKind.AUDIO, 8_000_000)
        val mb = media(b, MediaKind.VIDEO, 8_000_000, hasAudio = true)
        val mn = media(n, MediaKind.AUDIO, 8_000_000)
        val main = listOf(
            Clip(kind = ClipKind.VIDEO, mediaId = mb.id, durationUs = 3_000_000, sourceInUs = 500_000),
            Clip(kind = ClipKind.VIDEO, mediaId = mb.id, durationUs = 2_000_000, speed = 1.5f, transitionIn = Transition(durationUs = 500_000)),
            Clip(kind = ClipKind.VIDEO, mediaId = mb.id, durationUs = 2_000_000, sourceInUs = 1_000_000, reversed = true, transitionIn = Transition(durationUs = 400_000)),
        )
        val p = Project(
            media = listOf(ma, mb, mn),
            tracks = listOf(
                Track(kind = TrackKind.MAIN, clips = main),
                Track(kind = TrackKind.AUDIO, clips = listOf(
                    audioClip(ma, 300_000, 2_500_000) { it.copy(audio = it.audio.copy(volumeDb = AnimFloat(0f, listOf(Key(0, 0f), Key(2_000_000, -12f))), fadeInUs = 300_000, fadeOutUs = 700_000)) },
                    audioClip(ma, 3_000_000, 2_500_000, 1_000_000) { it.copy(speed = 0.8f, audio = it.audio.copy(pitchKeep = false, voiceFx = "robot")) },
                )),
                Track(kind = TrackKind.AUDIO, clips = listOf(
                    audioClip(mn, 200_000, 3_000_000) { it.copy(audio = it.audio.copy(denoise = Denoise(strength = 0.9f))) },
                    audioClip(mn, 3_500_000, 2_000_000) { it.copy(speedCurve = listOf(SpeedPoint(0f, 0.7f), SpeedPoint(1f, 1.6f))) },
                )),
            ),
        )
        return TimelineEdit.layoutMain(p)
    }

    @Test
    fun blocksAreGapless() {
        val p = busyProject()
        val big = renderProject(p, 0, 6.0, block = 6 * 48_000)
        val small = renderProject(p, 0, 6.0, block = 1024)
        val odd = renderProject(p, 0, 6.0, block = 997)
        var d1 = 0f
        var d2 = 0f
        for (i in big.indices) {
            d1 = max(d1, abs(big[i] - small[i]))
            d2 = max(d2, abs(big[i] - odd[i]))
        }
        Log.i(tag, "gapless: max diff 1024-blocks $d1, 997-blocks $d2; peak ${maxAbs(big)}")
        assertTrue(maxAbs(big) > 0.2f)
        assertEquals(0f, d1, 1e-5f)
        assertEquals(0f, d2, 1e-5f)
    }

    @Test
    fun seekMatchesContinuousPlay() {
        val a = TestMedia.writeWav(file("s_a.wav"), TestMedia.sine(1000.0, r48, 6.0, 0.3, ch = 2), r48, 2)
        val b = TestMedia.writeWav(file("s_b.wav"), TestMedia.sine(1300.0, 44_100, 6.0, 0.3), 44_100, 1)
        val ma = media(a, MediaKind.AUDIO, 6_000_000)
        val mb = media(b, MediaKind.AUDIO, 6_000_000)
        val p = project(listOf(ma, mb),
            audioClip(ma, 500_000, 5_000_000, 300_000) { it.copy(audio = it.audio.copy(volumeDb = AnimFloat(0f, listOf(Key(0, 0f), Key(4_000_000, -10f))))) },
            audioClip(mb, 0, 5_000_000, 700_000) { it.copy(speed = 1.25f, audio = it.audio.copy(pitchKeep = false)) },
        )
        val cont = renderProject(p, 0, 5.0, 1024)
        AudioMixer(context).use { m ->
            m.setProject(p)
            render(m, 4_000_000, 0.3, 1024) // play elsewhere first
            for (startS in listOf(2.0, 0.75, 3.3)) {
                val seg = render(m, (startS * 1e6).toLong(), 1.0, 1024)
                val off = frameOfS(startS)
                var d = 0f
                for (i in seg.indices) d = max(d, abs(seg[i] - cont[off * 2 + i]))
                Log.i(tag, "seek to $startS: max diff $d")
                assertEquals("seek to $startS", 0f, d, 2e-3f)
            }
        }
    }

    @Test
    fun projectSwapKeepsPlayingSeamlessly() {
        val a = TestMedia.writeWav(file("w_a.wav"), TestMedia.sine(700.0, 44_100, 4.0, 0.3), 44_100, 1)
        val ma = media(a, MediaKind.AUDIO, 4_000_000)
        val c = audioClip(ma, 0, 4_000_000) { it.copy(audio = it.audio.copy(denoise = Denoise(strength = 0.5f))) }
        val p = project(listOf(ma), c)
        val ref = renderProject(p, 0, 3.0, 1024)
        AudioMixer(context).use { m ->
            m.setProject(p)
            val first = render(m, 0, 1.5, 1024)
            // An unrelated edit (a new text clip, a copied project) mid-play: the clip keeps its state.
            m.setProject(p.copy(name = "edited", tracks = p.tracks + Track(kind = TrackKind.TEXT, clips = listOf(Clip(kind = ClipKind.TEXT, durationUs = 1_000_000)))))
            val rest = render(m, AudioMixer.framesToUs(frameOfS(1.5).toLong()), 1.5, 1024)
            var d = 0f
            for (i in first.indices) d = max(d, abs(first[i] - ref[i]))
            for (i in rest.indices) d = max(d, abs(rest[i] - ref[first.size + i]))
            assertEquals(0f, d, 1e-6f)
        }
    }

    @Test
    fun mainTrackTransitionCrossfadesAtConstantPower() {
        val fa = TestMedia.writeWav(file("tA.wav"), TestMedia.sine(440.0, r48, 4.0, 0.5), r48, 1)
        val fb = TestMedia.writeWav(file("tB.wav"), TestMedia.sine(880.0, r48, 4.0, 0.5), r48, 1)
        val ma = media(fa, MediaKind.VIDEO, 4_000_000, true)
        val mb = media(fb, MediaKind.VIDEO, 4_000_000, true)
        val p0 = Project(
            media = listOf(ma, mb),
            tracks = listOf(Track(kind = TrackKind.MAIN, clips = listOf(
                Clip(kind = ClipKind.VIDEO, mediaId = ma.id, durationUs = 3_000_000),
                Clip(kind = ClipKind.VIDEO, mediaId = mb.id, durationUs = 3_000_000, transitionIn = Transition(durationUs = 1_000_000)),
            ))),
        )
        val p = TimelineEdit.layoutMain(p0)
        assertEquals(2_000_000L, p.main.clips[1].startUs)
        val out = renderProject(p, 0, 5.0)
        fun amps(s: Double) = toneAmp(out, 440.0, s - 0.01, s + 0.01) / 0.5 to toneAmp(out, 880.0, s - 0.01, s + 0.01) / 0.5
        for (s in listOf(1.5, 2.25, 2.5, 2.75, 3.5)) {
            val (ga, gb) = amps(s)
            val x = ((s - 2.0) / 1.0).coerceIn(0.0, 1.0)
            Log.i(tag, "transition at $s: A $ga B $gb, power ${ga * ga + gb * gb}")
            assertEquals("A at $s", cos(PI / 2 * x), ga, 0.03)
            assertEquals("B at $s", sin(PI / 2 * x), gb, 0.03)
            assertEquals("power at $s", 1.0, ga * ga + gb * gb, 0.05)
        }
    }

    /** 16-bit PCM WAV from the test assets as float mono. */
    private fun assetWav(name: String): Pair<FloatArray, Int> {
        val bytes = InstrumentationRegistry.getInstrumentation().context.assets.open(name).use { it.readBytes() }
        val b = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        var pos = 12
        var rate = 0
        var channels = 1
        while (pos + 8 <= bytes.size) {
            val id = String(bytes, pos, 4)
            val size = b.getInt(pos + 4)
            if (id == "fmt ") {
                channels = b.getShort(pos + 10).toInt()
                rate = b.getInt(pos + 12)
            } else if (id == "data") {
                val n = size / 2 / channels
                return FloatArray(n) { b.getShort(pos + 8 + it * 2 * channels).toFloat() / 32768f } to rate
            }
            pos += 8 + size + (size and 1)
        }
        error("no data chunk")
    }

    @Test
    fun cleanAudioReducesNoiseAndStaysInSync() {
        // Noise alone: Clean audio takes most of it away.
        val nf = TestMedia.writeWav(file("noise.wav"), TestMedia.noise(r48, 4.0, 0.05), r48, 1)
        val nm = media(nf, MediaKind.AUDIO, 4_000_000)
        val dry = renderProject(project(listOf(nm), audioClip(nm, 0, 4_000_000)), 0, 4.0)
        val clean = renderProject(project(listOf(nm), audioClip(nm, 0, 4_000_000) { it.copy(audio = it.audio.copy(denoise = Denoise(strength = 1f))) }), 0, 4.0)
        val red = db(rms(dry, 1.0, 3.5)) - db(rms(clean, 1.0, 3.5))
        Log.i(tag, "Clean audio: noise reduced by $red dB")
        assertTrue("noise reduction $red dB", red > 10)

        // Speech + noise: the speech stays, and in sync (the 10 ms latency is compensated).
        val (speech, rate) = assetWav("jfk.wav")
        val nz = TestMedia.noise(rate, speech.size / rate.toDouble(), 0.02, seed = 7)
        val mixed = FloatArray(speech.size) { speech[it] + nz[it] }
        val sf = TestMedia.writeWav(file("speech.wav"), mixed, rate, 1)
        val dur = speech.size * 1_000_000L / rate
        val sm = media(sf, MediaKind.AUDIO, dur)
        val sDry = renderProject(project(listOf(sm), audioClip(sm, 0, dur)), 0, 8.0)
        val sClean = renderProject(project(listOf(sm), audioClip(sm, 0, dur) { it.copy(audio = it.audio.copy(denoise = Denoise(strength = 1f, enhanceVoice = true))) }), 0, 8.0)
        val kept = db(rms(sClean, 0.5, 8.0)) - db(rms(sDry, 0.5, 8.0))
        Log.i(tag, "Clean audio on speech: level change $kept dB")
        assertTrue("speech kept ($kept dB)", kept > -6)
        // Lag between dry and cleaned by cross-correlation (+-20 ms).
        var bestLag = 0
        var best = -1.0
        val a = frameOfS(1.0)
        val b = frameOfS(7.0)
        for (lag in -960..960 step 4) {
            var s = 0.0
            for (i in a until b step 2) s += sDry[2 * i] * sClean[2 * (i + lag)]
            if (s > best) {
                best = s
                bestLag = lag
            }
        }
        Log.i(tag, "Clean audio lag: $bestLag frames")
        assertEquals(0.0, bestLag.toDouble(), 48.0)

        // Bypass: the dry sound, in the same place.
        AudioMixer(context).use { m ->
            m.setProject(project(listOf(sm), audioClip(sm, 0, dur) { it.copy(audio = it.audio.copy(denoise = Denoise(strength = 1f))) }))
            m.cleanBypass = true
            val by = render(m, 0, 4.0)
            var d = 0f
            for (i in frameOfS(0.1) * 2 until frameOfS(3.9) * 2) d = max(d, abs(by[i] - sDry[i]))
            assertEquals("bypass = dry", 0f, d, 1e-5f)
        }
    }

    @Test
    fun rendersMuchFasterThanRealTime() {
        val secs = 30.0
        val a = TestMedia.writeAac(file("p_a.m4a"), TestMedia.sine(440.0, 44_100, secs + 1, 0.2, ch = 2), 44_100, 2)
        val b = TestMedia.writeWav(file("p_b.wav"), TestMedia.noise(r48, secs + 1, 0.05, ch = 2), r48, 2)
        val c = TestMedia.writeAac(file("p_c.m4a"), TestMedia.sine(660.0, 48_000, secs + 1, 0.2, ch = 2), 48_000, 2)
        val us = (secs * 1e6).toLong()
        val ma = media(a, MediaKind.VIDEO, us + 1_000_000, true)
        val mb = media(b, MediaKind.AUDIO, us + 1_000_000)
        val mc = media(c, MediaKind.AUDIO, us + 1_000_000)
        val p = Project(
            media = listOf(ma, mb, mc),
            tracks = listOf(
                Track(kind = TrackKind.MAIN, clips = listOf(Clip(kind = ClipKind.VIDEO, mediaId = ma.id, durationUs = us))),
                Track(kind = TrackKind.AUDIO, clips = listOf(audioClip(mb, 0, us) { it.copy(audio = it.audio.copy(denoise = Denoise())) })),
                Track(kind = TrackKind.AUDIO, clips = listOf(audioClip(mc, 0, us) { it.copy(audio = it.audio.copy(volumeDb = AnimFloat(0f, listOf(Key(0, 0f), Key(us, -10f))), fadeInUs = 1_000_000, fadeOutUs = 1_000_000)) })),
            ),
        )
        for (block in listOf(4096, 1024)) {
            AudioMixer(context).use { m ->
                m.setProject(p)
                val t0 = System.nanoTime()
                render(m, 0, secs, block)
                val el = (System.nanoTime() - t0) / 1e9
                val x = secs / el
                Log.i(tag, "performance: 3 clips (1 Clean audio), ${secs}s in ${"%.3f".format(el)}s with $block-frame blocks = ${"%.1f".format(x)}x real time")
                assertTrue("only ${x}x real time", x >= 20)
            }
        }
        // Without Clean audio, for reference.
        val p2 = p.copy(tracks = p.tracks.map { t -> t.copy(clips = t.clips.map { it.copy(audio = it.audio.copy(denoise = null)) }) })
        AudioMixer(context).use { m ->
            m.setProject(p2)
            val t0 = System.nanoTime()
            render(m, 0, secs, 4096)
            val el = (System.nanoTime() - t0) / 1e9
            Log.i(tag, "performance without Clean audio: ${"%.1f".format(secs / el)}x real time")
        }
    }

    private data class Quad(val a: String, val b: Int, val c: Int, val d: Boolean)
}
