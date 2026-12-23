package com.videotbd.vision

import android.content.Context
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Log
import com.k2fsa.sherpa.onnx.OfflineTts
import com.k2fsa.sherpa.onnx.OfflineTtsConfig
import com.k2fsa.sherpa.onnx.OfflineTtsModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsVitsModelConfig
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorInputStream
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.URL
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.coroutineContext
import kotlin.math.roundToInt

internal object TtsImpl {
    const val TAG = "VisionTts"
    private const val SYS = "sys:"
    private const val PIPER = "piper:"
    private const val MODELS_URL = "https://github.com/k2-fsa/sherpa-onnx/releases/download/tts-models/"

    /**
     * Neural voices: Piper VITS models packaged for sherpa-onnx (tts-models release), chosen for quality and a
     * licence that allows use. Phonemisation uses espeak-ng (GPL-3.0): its data ships in each archive and its code
     * is linked into the sherpa-onnx v1.13.8 JNI library (sherpa-onnx itself is Apache-2.0, Piper's model code MIT),
     * fine for a personally sideloaded app. sherpa-onnx 2.x dropped espeak-ng, so it cannot run these voices as
     * is. Dataset licences, from the Piper
     * MODEL_CARDs (huggingface.co/rhasspy/piper-voices):
     *  - en_US-ljspeech-high: LJ Speech, public domain.
     *  - en_US-joe-medium: CC0.
     *  - en_GB-cori-high: LibriVox recordings, public domain.
     *  - en_GB-northern_english_male-medium: OpenSLR 83, CC BY-SA 4.0 (attribution: Google, "Crowdsourced
     *    high-quality UK and Ireland English Dialect speech data set").
     *  - fr_FR-siwis-medium: SIWIS French Speech Synthesis Database, CC BY 4.0 (University of Edinburgh / Idiap).
     *  - es_ES-davefx-medium: CC0.
     *  - de_DE-thorsten-high: Thorsten-Voice (Thorsten Müller), CC0.
     */
    private class Piper(val model: String, val name: String, val language: String, val sizeBytes: Long)

    private val piperVoices = listOf(
        Piper("en_US-ljspeech-high", "Linda (US English, neural)", "en-US", 115_817_679),
        Piper("en_US-joe-medium", "Joe (US English, neural)", "en-US", 67_169_394),
        Piper("en_GB-cori-high", "Cori (UK English, neural)", "en-GB", 115_574_061),
        Piper("en_GB-northern_english_male-medium", "Northern English male (UK English, neural)", "en-GB", 67_210_490),
        Piper("fr_FR-siwis-medium", "Siwis (French, neural)", "fr-FR", 67_207_459),
        Piper("es_ES-davefx-medium", "Dave (Spanish, neural)", "es-ES", 67_184_952),
        Piper("de_DE-thorsten-high", "Thorsten (German, neural)", "de-DE", 115_591_546),
    )

    private fun ttsDir(context: Context) = File(context.filesDir, "tts")
    private fun voicesDir(context: Context) = File(ttsDir(context), "voices")
    private fun voiceDir(context: Context, model: String) = File(voicesDir(context), model)
    private fun installed(context: Context, model: String) = File(voiceDir(context, model), "tokens.txt").exists()

    suspend fun voices(context: Context): List<Tts.Voice> = withContext(Dispatchers.IO) {
        val neural = piperVoices.map { p ->
            Tts.Voice(PIPER + p.model, p.name, p.language, neural = true, sizeBytes = p.sizeBytes, installed = installed(context, p.model))
        }
        val system = try {
            withSystemTts(context) { tts ->
                (tts.voices ?: emptySet()).filter { !it.isNetworkConnectionRequired }.map { v ->
                    val loc = v.locale ?: Locale.getDefault()
                    Tts.Voice(
                        SYS + v.name, "${loc.getDisplayName(Locale.getDefault())} (${v.name})", loc.toLanguageTag(), neural = false, sizeBytes = 0,
                        installed = !v.features.orEmpty().contains(TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED),
                    )
                }.sortedWith(compareBy({ it.language }, { it.name }))
            }
        } catch (t: Throwable) {
            Log.w(TAG, "system TTS unavailable: $t")
            emptyList()
        }
        neural + system
    }

    suspend fun download(context: Context, voice: Tts.Voice, onProgress: (Float) -> Boolean): Unit = withContext(Dispatchers.IO) {
        if (!voice.id.startsWith(PIPER)) return@withContext
        val model = voice.id.removePrefix(PIPER)
        val p = piperVoices.firstOrNull { it.model == model } ?: throw IllegalArgumentException("unknown voice ${voice.id}")
        val dst = voiceDir(context, p.model)
        VisionUtil.lockFor(dst.path).withLock {
            if (installed(context, p.model)) return@withLock
            val progress = Progress(coroutineContext, onProgress)
            progress.report(0f, true)
            voicesDir(context).mkdirs()
            val archive = File(voicesDir(context), "${p.model}.tar.bz2.part")
            try {
                fetch(URL("$MODELS_URL" + "vits-piper-${p.model}.tar.bz2"), archive, p.sizeBytes) { progress.report(it * 0.8f) }
                val tmp = File(voicesDir(context), "${p.model}.tmp")
                tmp.deleteRecursively()
                untarBz2(archive, tmp) { progress.report(0.8f + it * 0.2f) }
                require(File(tmp, "tokens.txt").exists() && tmp.listFiles()!!.any { it.name.endsWith(".onnx") }) { "bad voice archive ${p.model}" }
                dst.deleteRecursively()
                if (!tmp.renameTo(dst)) throw java.io.IOException("cannot install ${p.model}")
            } finally {
                archive.delete()
                File(voicesDir(context), "${p.model}.tmp").deleteRecursively()
            }
            progress.report(1f, true)
        }
    }

    suspend fun synthesize(context: Context, text: String, voice: Tts.Voice, speed: Float): File = withContext(Dispatchers.IO) {
        val sp = speed.coerceIn(0.5f, 2f)
        val dir = ttsDir(context).also { it.mkdirs() }
        val out = File(dir, VisionUtil.sha1("${voice.id}|$sp|$text").take(24) + ".wav")
        if (out.exists() && out.length() > 44) return@withContext out
        VisionUtil.lockFor(out.path).withLock {
            if (out.exists() && out.length() > 44) return@withLock
            val tmp = File(out.path + ".tmp")
            try {
                if (voice.id.startsWith(PIPER)) synthesizePiper(context, text, voice.id.removePrefix(PIPER), sp, tmp)
                else synthesizeSystem(context, text, voice.id.removePrefix(SYS), sp, tmp)
                VisionUtil.atomicReplace(tmp, out)
            } finally {
                tmp.delete()
            }
        }
        out
    }

    // ---- neural (sherpa-onnx) -------------------------------------------------------------------

    private val piperLock = Mutex()
    private var loaded: Pair<String, OfflineTts>? = null

    private suspend fun synthesizePiper(context: Context, text: String, model: String, speed: Float, dst: File) = piperLock.withLock {
        val dir = voiceDir(context, model)
        require(installed(context, model)) { "voice $model is not downloaded" }
        val tts = loaded?.takeIf { it.first == model }?.second ?: run {
            loaded?.second?.release()
            loaded = null
            val onnx = dir.listFiles()!!.first { it.name.endsWith(".onnx") }
            val cfg = OfflineTtsConfig(
                model = OfflineTtsModelConfig(
                    vits = OfflineTtsVitsModelConfig(
                        model = onnx.path,
                        tokens = File(dir, "tokens.txt").path,
                        dataDir = File(dir, "espeak-ng-data").path,
                    ),
                    numThreads = maxOf(2, minOf(4, Runtime.getRuntime().availableProcessors() / 2)),
                    debug = false,
                    provider = "cpu",
                ),
                maxNumSentences = 1,
            )
            OfflineTts(assetManager = null, config = cfg).also { loaded = model to it }
        }
        val audio = tts.generate(text, 0, speed)
        writeWav(dst, audio.samples, audio.sampleRate)
    }

    /** Frees a loaded neural voice. */
    fun release() {
        loaded?.second?.release()
        loaded = null
    }

    // ---- system (android.speech.tts) ------------------------------------------------------------

    private suspend fun <T> withSystemTts(context: Context, block: suspend (TextToSpeech) -> T): T {
        val ready = CompletableDeferred<Int>()
        val tts = TextToSpeech(context.applicationContext) { ready.complete(it) }
        try {
            val status = withTimeout(15_000) { ready.await() }
            check(status == TextToSpeech.SUCCESS) { "TextToSpeech init failed ($status)" }
            return block(tts)
        } finally {
            tts.shutdown()
        }
    }

    private suspend fun synthesizeSystem(context: Context, text: String, voiceName: String, speed: Float, dst: File) = withSystemTts(context) { tts ->
        val v = tts.voices?.firstOrNull { it.name == voiceName } ?: throw IllegalArgumentException("no system voice $voiceName")
        tts.voice = v
        tts.setSpeechRate(speed)
        val pending = ConcurrentHashMap<String, CompletableDeferred<Unit>>()
        tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(id: String) {}
            override fun onDone(id: String) { pending[id]?.complete(Unit) }
            @Deprecated("Deprecated in Java")
            override fun onError(id: String) { pending[id]?.completeExceptionally(IllegalStateException("TTS error")) }
            override fun onError(id: String, errorCode: Int) { pending[id]?.completeExceptionally(IllegalStateException("TTS error $errorCode")) }
        })
        val chunks = splitText(text, maxOf(100, TextToSpeech.getMaxSpeechInputLength() - 16))
        val parts = ArrayList<File>()
        try {
            for ((i, chunk) in chunks.withIndex()) {
                val part = File(dst.path + ".$i.wav")
                parts.add(part)
                val id = "u$i-${System.nanoTime()}"
                val done = CompletableDeferred<Unit>().also { pending[id] = it }
                val r = tts.synthesizeToFile(chunk, Bundle(), part, id)
                check(r == TextToSpeech.SUCCESS) { "synthesizeToFile failed" }
                withTimeout(120_000) { done.await() }
            }
            concatWavs(parts, dst)
        } finally {
            parts.forEach { it.delete() }
        }
    }

    /** Splits at sentence ends (then spaces) so each piece fits the engine's input limit. */
    fun splitText(text: String, max: Int): List<String> {
        if (text.length <= max) return listOf(text)
        val out = ArrayList<String>()
        var rest = text.trim()
        while (rest.length > max) {
            val window = rest.substring(0, max)
            var cut = maxOf(window.lastIndexOf(". "), window.lastIndexOf("! "), window.lastIndexOf("? "), window.lastIndexOf('\n'))
            if (cut < max / 3) cut = window.lastIndexOf(' ')
            if (cut < max / 3) cut = max - 1
            out.add(rest.substring(0, cut + 1).trim())
            rest = rest.substring(cut + 1).trim()
        }
        if (rest.isNotEmpty()) out.add(rest)
        return out
    }

    // ---- WAV --------------------------------------------------------------------------------------

    class WavInfo(val channels: Int, val sampleRate: Int, val bits: Int, val dataOffset: Long, val dataBytes: Long)

    fun readWavInfo(f: File): WavInfo = RandomAccessFile(f, "r").use { raf ->
        val head = ByteArray(12)
        raf.readFully(head)
        require(String(head, 0, 4) == "RIFF" && String(head, 8, 4) == "WAVE") { "not a WAV file: $f" }
        var channels = 1; var rate = 16000; var bits = 16
        val ch = ByteArray(8)
        while (raf.filePointer + 8 <= raf.length()) {
            raf.readFully(ch)
            val id = String(ch, 0, 4)
            val size = ByteBuffer.wrap(ch, 4, 4).order(ByteOrder.LITTLE_ENDIAN).int.toLong() and 0xFFFFFFFFL
            if (id == "fmt ") {
                val fmt = ByteArray(16)
                raf.readFully(fmt)
                val b = ByteBuffer.wrap(fmt).order(ByteOrder.LITTLE_ENDIAN)
                b.short // format
                channels = b.short.toInt()
                rate = b.int
                b.int; b.short
                bits = b.short.toInt()
                raf.seek(raf.filePointer + size - 16 + (size and 1))
            } else if (id == "data") {
                val start = raf.filePointer
                val avail = raf.length() - start
                // Streaming writers may leave the size at 0 or past the end.
                val bytes = if (size == 0L || size > avail) avail else size
                return@use WavInfo(channels, rate, bits, start, bytes)
            } else {
                raf.seek(raf.filePointer + size + (size and 1))
            }
        }
        error("no data chunk in $f")
    }

    private fun concatWavs(parts: List<File>, dst: File) {
        val infos = parts.map { readWavInfo(it) }
        val first = infos.first()
        require(infos.all { it.channels == first.channels && it.sampleRate == first.sampleRate && it.bits == first.bits }) { "mixed WAV formats" }
        val total = infos.sumOf { it.dataBytes }
        DataOutputStream(BufferedOutputStream(FileOutputStream(dst))).use { o ->
            writeHeader(o, first.channels, first.sampleRate, first.bits, total)
            val buf = ByteArray(1 shl 16)
            for ((f, info) in parts.zip(infos)) RandomAccessFile(f, "r").use { raf ->
                raf.seek(info.dataOffset)
                var left = info.dataBytes
                while (left > 0) {
                    val n = raf.read(buf, 0, minOf(buf.size.toLong(), left).toInt())
                    if (n <= 0) break
                    o.write(buf, 0, n)
                    left -= n
                }
            }
        }
    }

    fun writeWav(dst: File, samples: FloatArray, sampleRate: Int) {
        DataOutputStream(BufferedOutputStream(FileOutputStream(dst))).use { o ->
            writeHeader(o, 1, sampleRate, 16, samples.size * 2L)
            val bb = ByteBuffer.allocate(samples.size * 2).order(ByteOrder.LITTLE_ENDIAN)
            for (s in samples) bb.putShort((s.coerceIn(-1f, 1f) * 32767f).roundToInt().toShort())
            o.write(bb.array())
        }
    }

    private fun writeHeader(o: DataOutputStream, channels: Int, rate: Int, bits: Int, dataBytes: Long) {
        val h = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
        h.put("RIFF".toByteArray()).putInt((36 + dataBytes).toInt()).put("WAVE".toByteArray())
        h.put("fmt ".toByteArray()).putInt(16).putShort(1).putShort(channels.toShort()).putInt(rate)
            .putInt(rate * channels * bits / 8).putShort((channels * bits / 8).toShort()).putShort(bits.toShort())
        h.put("data".toByteArray()).putInt(dataBytes.toInt())
        o.write(h.array())
    }

    // ---- download ---------------------------------------------------------------------------------

    private fun fetch(url: URL, dst: File, expected: Long, onProgress: (Float) -> Unit) {
        var u = url
        var conn: HttpURLConnection
        var redirects = 0
        while (true) {
            conn = u.openConnection() as HttpURLConnection
            conn.connectTimeout = 20_000
            conn.readTimeout = 60_000
            conn.instanceFollowRedirects = false
            val code = conn.responseCode
            if (code in 300..399 && redirects++ < 8) {
                u = URL(u, conn.getHeaderField("Location"))
                conn.disconnect()
                continue
            }
            if (code != 200) { conn.disconnect(); throw java.io.IOException("HTTP $code for $u") }
            break
        }
        try {
            val len = conn.contentLengthLong.takeIf { it > 0 } ?: expected
            conn.inputStream.use { input ->
                FileOutputStream(dst).use { out ->
                    val buf = ByteArray(1 shl 16)
                    var done = 0L
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        done += n
                        onProgress(done.toFloat() / len)
                    }
                }
            }
        } finally {
            conn.disconnect()
        }
    }

    /** Unpacks a .tar.bz2, dropping its top folder. */
    private fun untarBz2(archive: File, dst: File, onProgress: (Float) -> Unit) {
        dst.mkdirs()
        val total = archive.length().toFloat()
        val counting = object : java.io.FilterInputStream(BufferedInputStream(archive.inputStream(), 1 shl 16)) {
            var read = 0L
            override fun read(): Int = super.read().also { if (it >= 0) read++ }
            override fun read(b: ByteArray, off: Int, len: Int): Int = super.read(b, off, len).also { if (it > 0) read += it }
        }
        val root = dst.canonicalFile
        TarArchiveInputStream(BZip2CompressorInputStream(counting)).use { tar ->
            while (true) {
                val e = tar.nextEntry ?: break
                val name = e.name.substringAfter('/', "")
                if (name.isEmpty()) continue
                val f = File(dst, name).canonicalFile
                require(f.path.startsWith(root.path)) { "bad archive entry ${e.name}" }
                if (e.isDirectory) { f.mkdirs(); continue }
                if (!e.isFile) continue
                f.parentFile?.mkdirs()
                FileOutputStream(f).use { tar.copyTo(it, 1 shl 16) }
                onProgress(counting.read / total)
            }
        }
    }
}
