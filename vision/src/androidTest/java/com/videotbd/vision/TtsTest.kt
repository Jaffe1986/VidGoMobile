package com.videotbd.vision

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class TtsTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val text = "Hello world. This is a test of the on-device speech synthesizer for the video editor."

    private fun seconds(f: java.io.File): Double {
        val i = TtsImpl.readWavInfo(f)
        return i.dataBytes.toDouble() / (i.sampleRate * i.channels * i.bits / 8)
    }

    @Test
    fun systemVoiceWritesWav(): Unit = runBlocking {
        val voices = Tts.voices(context)
        Log.i(TAG, "voices: ${voices.count { it.neural }} neural, ${voices.count { !it.neural }} system")
        assertTrue(voices.any { it.neural && it.language == "en-US" })
        val sys = voices.filter { !it.neural && it.installed && it.language.startsWith("en") }
        assumeTrue("no installed English system voice", sys.isNotEmpty())
        val voice = sys.firstOrNull { it.language == "en-US" } ?: sys.first()
        val t0 = System.nanoTime()
        val f = Tts.synthesize(context, text, voice)
        val el = (System.nanoTime() - t0) / 1e9
        val d = seconds(f)
        Log.i(TAG, "system TTS ${voice.id}: %.2f s of audio in %.2f s, ${f.length()} bytes".format(d, el))
        assertTrue("duration $d", d in 2.0..15.0)
        val fast = seconds(Tts.synthesize(context, text, voice, 2f))
        Log.i(TAG, "system TTS at 2x: %.2f s".format(fast))
        assertTrue("2x not shorter: $fast vs $d", fast < d * 0.8)
        // Cached: same text and voice return the same file at once.
        assertTrue(Tts.synthesize(context, text, voice) == f)
    }

    @Test
    fun neuralVoiceDownloadsAndSpeaks(): Unit = runBlocking {
        val voice = Tts.voices(context).first { it.id == "piper:en_US-joe-medium" }
        val t0 = System.nanoTime()
        var last = 0f
        Tts.download(context, voice) { last = it; true }
        Log.i(TAG, "neural voice download+unpack: %.1f s".format((System.nanoTime() - t0) / 1e9))
        assertTrue(last == 1f || voice.installed)
        val installed = Tts.voices(context).first { it.id == voice.id }
        assertTrue(installed.installed)
        val t1 = System.nanoTime()
        val f = Tts.synthesize(context, text, installed)
        val el = (System.nanoTime() - t1) / 1e9
        val d = seconds(f)
        Log.i(TAG, "neural TTS: %.2f s of audio in %.2f s (incl. model load), rate ${TtsImpl.readWavInfo(f).sampleRate}".format(d, el))
        assertTrue("duration $d", d in 2.0..15.0)
        val t2 = System.nanoTime()
        val f2 = Tts.synthesize(context, "A second sentence, spoken with the voice already loaded.", installed, 1.25f)
        Log.i(TAG, "neural TTS warm: %.2f s of audio in %.2f s".format(seconds(f2), (System.nanoTime() - t2) / 1e9))
        TtsImpl.release()
    }

    companion object { const val TAG = "VisionTest" }
}
