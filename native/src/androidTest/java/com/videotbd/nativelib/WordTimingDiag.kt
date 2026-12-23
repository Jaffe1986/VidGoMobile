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

/**
 * Diagnostic (skipped unless a local, git-ignored recording is present): whisper on raw vs Clean-audio input,
 * base vs small model, printing each word's DTW and t0/t1 times and the voice activity.
 */
@RunWith(AndroidJUnit4::class)
class WordTimingDiag {
    private val tag = "WordTimingDiag"

    private fun wav48(name: String): FloatArray {
        val bytes = InstrumentationRegistry.getInstrumentation().context.assets.open(name).use { it.readBytes() }
        val b = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        var pos = 12
        while (pos + 8 <= bytes.size) {
            val id = String(bytes, pos, 4)
            val size = b.getInt(pos + 4)
            if (id == "data") return FloatArray(size / 2) { b.getShort(pos + 8 + it * 2) / 32768f }
            pos += 8 + size + (size and 1)
        }
        error("no data")
    }

    private fun model(file: String): File {
        val f = File(InstrumentationRegistry.getInstrumentation().targetContext.filesDir, file)
        if (!f.exists()) {
            val c = java.net.URL("https://huggingface.co/ggerganov/whisper.cpp/resolve/main/$file").openConnection() as java.net.HttpURLConnection
            c.instanceFollowRedirects = true
            c.inputStream.use { input -> f.outputStream().use { input.copyTo(it) } }
        }
        return f
    }

    private fun to16k(x48: FloatArray) = Resampler(1, 48000, 16000).use { r -> r.process(x48) + r.flush() }

    private fun run(label: String, audio16: FloatArray, modelFile: String, offset: Double) {
        val json = NativeAudio.whisperTranscribe(audio16, model(modelFile).path, "en", 64, 0, null)
        Log.i(tag, "=== $label ===")
        val seg = Regex("\\{\"start\":([0-9.]+),\"end\":([0-9.]+),\"text\":\"([^\"]*)\"")
        val word = Regex("\\{\"text\":\"([^\"]*)\",\"start\":([0-9.]+),\"end\":([0-9.]+),\"p\":([0-9.]+),\"t0\":([0-9.-]+),\"t1\":([0-9.-]+),\"dtw\":([0-9.-]+)\\}")
        for (part in json.split("{\"start\":").drop(1)) {
            val s = seg.find("{\"start\":$part") ?: continue
            Log.i(tag, "SEG %.2f-%.2f %s".format(s.groupValues[1].toDouble() + offset, s.groupValues[2].toDouble() + offset, s.groupValues[3]))
            for (w in word.findAll(part)) {
                val g = w.groupValues
                Log.i(tag, "   %-12s dtw %.2f  t0 %.2f t1 %.2f".format(g[1], g[7].toDouble() + offset, g[5].toDouble() + offset, g[6].toDouble() + offset))
            }
        }
    }

    @Test
    fun compare() {
        val assets = InstrumentationRegistry.getInstrumentation().context.assets
        assumeTrue("no local recording", assets.list("")?.contains("_local_cap48.wav") == true)
        val raw = wav48("_local_cap48.wav")
        val offset = 42.0
        // Voice activity per 0.5 s (max of 10 ms frames), to see where speech is.
        val vad = AudioCleaner.voiceActivity(raw)
        val sb = StringBuilder()
        for (i in vad.indices step 50) sb.append("%.1f:%d ".format(offset + i / 100.0, ((vad.slice(i until minOf(vad.size, i + 50)).maxOrNull() ?: 0f) * 9).toInt()))
        Log.i(tag, "VAD " + sb)
        run("raw / base.en", to16k(raw), "ggml-base.en-q5_1.bin", offset)
        val cleaned = raw.copyOf()
        AudioCleaner(1).use { c -> c.configure(0.8f, enhanceVoice = false); var p = 0; while (p < cleaned.size) { val n = minOf(4096, cleaned.size - p); val blk = cleaned.copyOfRange(p, p + n); c.process(blk, n); blk.copyInto(cleaned, p); p += n } }
        run("Clean audio / base.en", to16k(cleaned), "ggml-base.en-q5_1.bin", offset - AudioCleaner.LATENCY_FRAMES / 48000.0)
        run("raw / small.en", to16k(raw), "ggml-small.en-q5_1.bin", offset)
    }
}
