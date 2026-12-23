package com.videotbd.nativelib

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Diagnostic: prints whisper's two word-timing methods for a local recording (skipped when absent). */
@RunWith(AndroidJUnit4::class)
class WordTimingDiag {
    @Test
    fun printWordTimings() {
        val assets = InstrumentationRegistry.getInstrumentation().context.assets
        assumeTrue("no local recording", assets.list("")?.contains("_local_cap.wav") == true)
        val bytes = assets.open("_local_cap.wav").use { it.readBytes() }
        val b = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        var pos = 12
        var audio = FloatArray(0)
        while (pos + 8 <= bytes.size) {
            val id = String(bytes, pos, 4)
            val size = b.getInt(pos + 4)
            if (id == "data") { audio = FloatArray(size / 2) { b.getShort(pos + 8 + it * 2) / 32768f }; break }
            pos += 8 + size + (size and 1)
        }
        val model = File(InstrumentationRegistry.getInstrumentation().targetContext.filesDir, "ggml-base.en-q5_1.bin")
        if (!model.exists()) {
            val c = java.net.URL("https://huggingface.co/ggerganov/whisper.cpp/resolve/main/ggml-base.en-q5_1.bin").openConnection() as java.net.HttpURLConnection
            c.instanceFollowRedirects = true
            c.inputStream.use { input -> model.outputStream().use { input.copyTo(it) } }
        }
        val json = NativeAudio.whisperTranscribe(audio, model.path, "en", 64, 0, null)
        for (part in json.split("{\"text\":")) Log.i("WordTimingDiag", part.take(160))
    }
}
