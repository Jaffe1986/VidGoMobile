package com.videotbd.ai

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import kotlin.coroutines.cancellation.CancellationException

@RunWith(AndroidJUnit4::class)
class SpeechModelsTest {
    private val tag = "SpeechModelsTest"
    private val ctx get() = TestAudio.context

    @Test
    fun defaultSizeFollowsDeviceTier() {
        try {
            com.videotbd.engine.DeviceTier.override = null
            assertEquals("base", SpeechModels.defaultSize(ctx)) // this phone is HIGH
            com.videotbd.engine.DeviceTier.override = com.videotbd.engine.DeviceTier.Tier.LOW
            assertEquals("tiny", SpeechModels.defaultSize(ctx))
            com.videotbd.engine.DeviceTier.override = com.videotbd.engine.DeviceTier.Tier.MID
            assertEquals("base", SpeechModels.defaultSize(ctx))
        } finally {
            com.videotbd.engine.DeviceTier.override = null
        }
    }

    @Test
    fun catalogAndSelection() {
        assertEquals(6, SpeechModels.all.size)
        assertEquals("base.en", SpeechModels.forLanguage("base", "en").id)
        assertEquals("base", SpeechModels.forLanguage("base", "auto").id)
        assertEquals("small", SpeechModels.forLanguage("small", "de").id)
        assertEquals("tiny.en", SpeechModels.forLanguage("tiny", "en").id)
        assertEquals("base", SpeechModels.forLanguage("huge", "fr").id)
        assertTrue(SpeechModels.forLanguage("tiny", "en").englishOnly)
        assertEquals(File(ctx.filesDir, "models/ggml-base-q5_1.bin"), SpeechModels.file(ctx, SpeechModels.forLanguage("base", "auto")))
        assertEquals("auto", captionLanguages.first().first)
        assertTrue(captionLanguages.size >= 30)
        assertEquals(captionLanguages.size, captionLanguages.map { it.first }.toSet().size)
        assertEquals(-14.0, Loudness.targets.first().second, 0.0)
        assertEquals(listOf(-14.0, -16.0, -23.0, -24.0), Loudness.targets.map { it.second })
    }

    @Test
    fun downloadVerifiesHashAndResumes() = runBlocking {
        val model = SpeechModels.forLanguage("tiny", "auto") // 32 MB
        SpeechModels.delete(ctx, model)
        val part = File(SpeechModels.file(ctx, model).path + ".part")

        // A wrong hash is rejected and nothing is kept.
        val wrong = model.copy(sha256 = "0".repeat(64))
        try {
            SpeechModels.download(ctx, wrong) { true }
            fail("wrong hash accepted")
        } catch (e: IOException) {
            Log.i(tag, "rejected: ${e.message}")
        }
        assertFalse(SpeechModels.isDownloaded(ctx, model))
        assertFalse(part.exists())

        // Cancel at about 30 %: the partial file stays for resuming.
        var t0 = System.nanoTime()
        try {
            SpeechModels.download(ctx, model) { it < 0.3f }
            fail("not cancelled")
        } catch (_: CancellationException) {
        }
        assertFalse(SpeechModels.isDownloaded(ctx, model))
        assertTrue(part.exists())
        val partial = part.length()
        Log.i(tag, "cancelled at $partial bytes")
        assertTrue(partial in 1 until model.sizeBytes)

        // Resume and verify.
        t0 = System.nanoTime()
        var last = 0f
        var first = -1f
        SpeechModels.download(ctx, model) { if (first < 0) first = it; last = it; true }
        Log.i(tag, "resumed from ${"%.2f".format(first)} in ${"%.1f".format((System.nanoTime() - t0) / 1e9)} s")
        assertTrue("did not resume (first progress $first)", first >= 0.29f)
        assertEquals(1f, last, 0f)
        assertTrue(SpeechModels.isDownloaded(ctx, model))
        assertFalse(part.exists())
        assertEquals(model.sha256, sha256(SpeechModels.file(ctx, model)))

        // Already there: returns at once.
        t0 = System.nanoTime()
        SpeechModels.download(ctx, model) { true }
        assertTrue((System.nanoTime() - t0) / 1e9 < 0.5)
        SpeechModels.delete(ctx, model)
        assertFalse(SpeechModels.isDownloaded(ctx, model))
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
}
