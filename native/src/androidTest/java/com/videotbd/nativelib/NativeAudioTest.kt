package com.videotbd.nativelib

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

/**
 * On-device checks of the native layer (Spike B): runs on the phone with `gradlew :native:connectedAndroidTest`.
 * The speech test downloads ggml-base.en-q5_1.bin (60 MB) once into the test app's files.
 */
@RunWith(AndroidJUnit4::class)
class NativeAudioTest {
    private val tag = "NativeAudioTest"

    private fun rmsDb(x: FloatArray, from: Int = 0, to: Int = x.size): Double {
        var s = 0.0
        for (i in from until to) s += x[i].toDouble() * x[i]
        return 10 * log10(s / (to - from) + 1e-20)
    }

    private fun sine(freq: Double, rate: Int, seconds: Double, amp: Double): FloatArray =
        FloatArray((rate * seconds).toInt()) { (amp * sin(2 * PI * freq * it / rate)).toFloat() }

    /** 16-bit PCM WAV from the test assets as float mono. */
    private fun wav(name: String): Pair<FloatArray, Int> {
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
                val out = FloatArray(n) { b.getShort(pos + 8 + it * 2 * channels).toFloat() / 32768f }
                return out to rate
            }
            pos += 8 + size + (size and 1)
        }
        error("no data chunk")
    }

    private fun resample(x: FloatArray, from: Int, to: Int): FloatArray = Resampler(1, from, to).use { r ->
        r.process(x) + r.flush()
    }

    @Test
    fun resamplerKeepsPassbandAndRejectsAliases() {
        val a = resample(sine(1000.0, 48000, 1.0, 0.5), 48000, 16000)
        assertEquals(16000.0, a.size.toDouble(), 64.0)
        // 1 kHz passes at the same level (0.5 amplitude = -9.03 dB RMS).
        assertEquals(rmsDb(sine(1000.0, 48000, 1.0, 0.5)), rmsDb(a, 1000, 15000), 0.2)
        // 10 kHz is above the 8 kHz Nyquist of 16 kHz: it must not alias into the output.
        val b = resample(sine(10000.0, 48000, 1.0, 0.5), 48000, 16000)
        assertTrue("alias ${rmsDb(b, 1000, 15000)} dB", rmsDb(b, 1000, 15000) < -60)
        // Upsampling 44.1 -> 48 kHz keeps a 440 Hz tone.
        val c = resample(sine(440.0, 44100, 1.0, 0.5), 44100, 48000)
        assertEquals(-9.03, rmsDb(c, 2000, 46000), 0.2)
    }

    @Test
    fun loudnessOfSine() {
        // A -20 dBFS 1 kHz sine, mono: about -23 LUFS (BS.1770; the desktop meter).
        LoudnessMeter(1, 48000).use { m ->
            m.add(sine(1000.0, 48000, 5.0, 0.1))
            Log.i(tag, "sine loudness ${m.integrated} LUFS")
            assertEquals(-23.0, m.integrated, 0.5)
        }
    }

    @Test
    fun cleanerRemovesNoiseAndKeepsSpeech() {
        val (speech16, rate) = wav("jfk.wav")
        val speech = resample(speech16, rate, 48000)
        val random = Random(1)
        // White noise at -35 dBFS RMS.
        val noiseAmp = 10.0.pow(-35 / 20.0) * sqrt(3.0)
        val noise = FloatArray(48000 * 3) { ((random.nextDouble() * 2 - 1) * noiseAmp).toFloat() }
        val noisy = FloatArray(speech.size + noise.size)
        for (i in speech.indices) noisy[i] = speech[i] + noise[i % noise.size]
        for (i in noise.indices) noisy[speech.size + i] = noise[i]
        val out = noisy.copyOf()
        val t0 = System.nanoTime()
        val vad = AudioCleaner(1).use { c ->
            c.configure(1f, enhanceVoice = false)
            var sum = 0f
            var blocks = 0
            // Process in 1024-frame blocks, as the audio engine does.
            var pos = 0
            while (pos < out.size) {
                val n = minOf(1024, out.size - pos)
                val block = out.copyOfRange(pos, pos + n)
                sum += c.process(block, n)
                blocks++
                block.copyInto(out, pos)
                pos += n
            }
            sum / blocks
        }
        val seconds = (System.nanoTime() - t0) / 1e9
        val audioSeconds = noisy.size / 48000.0
        Log.i(tag, "cleaner: ${"%.3f".format(seconds)} s for ${"%.1f".format(audioSeconds)} s of audio (x${"%.0f".format(audioSeconds / seconds)} real time), vad $vad")
        // The noise-only tail: at least 10 dB quieter.
        val tailFrom = speech.size + 48000 // skip the first second of the tail
        val before = rmsDb(noisy, tailFrom, noisy.size)
        val after = rmsDb(out, tailFrom, out.size)
        Log.i(tag, "noise tail $before dB -> $after dB")
        assertTrue("noise reduced only ${before - after} dB", before - after >= 10)
        // The speech keeps its level (within 3 dB).
        val speechBefore = rmsDb(speech, 0, speech.size)
        val speechAfter = rmsDb(out, 480, speech.size)
        Log.i(tag, "speech $speechBefore dB -> $speechAfter dB")
        assertEquals(speechBefore, speechAfter, 3.0)
        // Far faster than real time (it runs live during preview).
        assertTrue(audioSeconds / seconds > 20)
        // Voice activity finds the speech.
        val activity = AudioCleaner.voiceActivity(speech)
        assertTrue(activity.count { it > 0.5f } > activity.size / 3)
    }

    @Test
    fun cleanerDryAndWetPathsLineUp() {
        // At strength 0 the output is the dry signal: the input delayed by exactly LATENCY_FRAMES.
        val random = Random(7)
        val x = FloatArray(48000) { ((random.nextDouble() * 2 - 1) * 0.3).toFloat() }
        val out = x.copyOf()
        AudioCleaner(1).use { c ->
            c.configure(0f, enhanceVoice = false, repair = false)
            var pos = 0
            while (pos < out.size) {
                val n = minOf(1000, out.size - pos)
                val block = out.copyOfRange(pos, pos + n)
                c.process(block, n)
                block.copyInto(out, pos)
                pos += n
            }
        }
        val d = AudioCleaner.LATENCY_FRAMES
        for (i in d until x.size) assertEquals("sample $i", x[i - d], out[i], 1e-6f)
    }

    @Test
    fun beatsOfClickTrack() {
        val rate = 44100
        val bpm = 120.0
        val x = FloatArray(rate * 30)
        val period = rate * 60.0 / bpm
        var t = 0.25 * rate
        while (t < x.size - 2000) {
            for (i in 0 until 1500) x[t.toInt() + i] += (0.8 * sin(2 * PI * 1500.0 * i / rate) * kotlin.math.exp(-i / 200.0)).toFloat()
            t += period
        }
        val r = BeatDetector.detect(x, rate)
        Log.i(tag, "beats: ${r.bpm} BPM, ${r.beatsSeconds.size} beats, first ${r.beatsSeconds.take(3)}")
        assertEquals(120.0, r.bpm, 1.0)
        assertTrue(r.beatsSeconds.size in 55..62)
        // Beats land on the clicks (within 30 ms).
        for (b in r.beatsSeconds.drop(1).dropLast(1)) {
            val k = Math.round((b - 0.25) / 0.5)
            assertEquals(0.25 + k * 0.5, b, 0.03)
        }
    }

    @Test
    fun voiceEffectsRun() {
        for (type in VoiceFx.types) {
            val x = sine(220.0, 48000, 1.0, 0.3)
            VoiceFx(1, 48000, type).use { it.process(x) }
            assertTrue(type, x.all { it.isFinite() && abs(it) < 4f })
            assertTrue(type, rmsDb(x, 24000, 48000) > -40)
        }
    }

    @Test
    fun transcribesSpeech() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val model = File(ctx.filesDir, "ggml-base.en-q5_1.bin")
        val sha = "4baf70dd0d7c4247ba2b81fafd9c01005ac77c2f9ef064e00dcf195d0e2fdd2f"
        if (!model.exists() || sha256(model) != sha) {
            val c = URL("https://huggingface.co/ggerganov/whisper.cpp/resolve/main/ggml-base.en-q5_1.bin").openConnection() as HttpURLConnection
            c.instanceFollowRedirects = true
            c.inputStream.use { input -> model.outputStream().use { input.copyTo(it) } }
            assertEquals(sha, sha256(model))
        }
        val (speech, rate) = wav("jfk.wav")
        assertEquals(16000, rate)
        val t0 = System.nanoTime()
        var lastProgress = 0.0
        val json = NativeAudio.whisperTranscribe(speech, model.path, "en", 64, 0) { lastProgress = it; true }
        val seconds = (System.nanoTime() - t0) / 1e9
        Log.i(tag, "whisper base.en-q5_1: ${"%.2f".format(seconds)} s for 11 s (x${"%.1f".format(11 / seconds)} real time)")
        Log.i(tag, json)
        assertTrue(json, json.contains("\"ok\":true"))
        assertTrue(json, json.lowercase().contains("country"))
        assertTrue(json, json.contains("\"words\":[{"))
        assertEquals(1.0, lastProgress, 1e-9)
        // The default thread count must use the usable cores: 40 s here when it oversubscribed them.
        assertTrue("slower than 4x real time", 11 / seconds > 4)
    }

    private fun sha256(f: File): String {
        val d = MessageDigest.getInstance("SHA-256")
        f.inputStream().use { input ->
            val buf = ByteArray(1 shl 16)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                d.update(buf, 0, n)
            }
        }
        return d.digest().joinToString("") { "%02x".format(it) }
    }

    private fun Double.pow(e: Double) = Math.pow(this, e)
}
