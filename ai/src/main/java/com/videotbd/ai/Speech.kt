package com.videotbd.ai

import android.content.Context
import com.videotbd.core.Caption
import com.videotbd.core.Captions
import com.videotbd.core.Project
import com.videotbd.core.TimedText
import com.videotbd.core.Word
import com.videotbd.engine.audio.AudioMixer
import com.videotbd.nativelib.NativeAudio
import com.videotbd.nativelib.Resampler
import kotlinx.coroutines.Job
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.URL
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import kotlin.coroutines.cancellation.CancellationException
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToLong

internal object ModelDownload {
    private const val BASE_URL = "https://huggingface.co/ggerganov/whisper.cpp/resolve/main/"

    fun url(model: SpeechModels.Model) = BASE_URL + model.file

    /** Opens [url], following redirects by hand (also across hosts) and asking for bytes from [from]. */
    private fun open(url: String, from: Long): HttpURLConnection {
        var u = URL(url)
        repeat(10) {
            val c = u.openConnection() as HttpURLConnection
            c.instanceFollowRedirects = false
            c.connectTimeout = 20_000
            c.readTimeout = 30_000
            c.setRequestProperty("User-Agent", "VidGO")
            if (from > 0) c.setRequestProperty("Range", "bytes=$from-")
            val code = c.responseCode
            if (code in 300..399 && code != 304) {
                val location = c.getHeaderField("Location") ?: throw IOException("Redirect without a location")
                c.disconnect()
                u = URL(u, location)
                return@repeat
            }
            return c
        }
        throw IOException("Too many redirects")
    }

    /**
     * Downloads to "<file>.part" (resuming a partial one), hashing as it streams, then renames. A wrong size or
     * hash deletes the partial file and throws an [IOException]; a cancel keeps it for the next attempt.
     */
    fun download(dest: File, model: SpeechModels.Model, job: Job?, onProgress: (Float) -> Boolean) {
        dest.parentFile?.mkdirs()
        val progress = Progress(job, onProgress)
        val part = File(dest.path + ".part")
        val digest = MessageDigest.getInstance("SHA-256")
        var have = 0L
        if (part.exists() && part.length() in 1 until model.sizeBytes) {
            part.inputStream().use { input ->
                val buf = ByteArray(1 shl 16)
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    digest.update(buf, 0, n)
                }
            }
            have = part.length()
        } else part.delete()

        val c = open(url(model), have)
        try {
            val code = c.responseCode
            if (code !in 200..299) throw IOException("Download failed: HTTP $code")
            if (have > 0 && code != HttpURLConnection.HTTP_PARTIAL) {
                // The server sent the whole file: start over.
                digest.reset()
                have = 0
            }
            progress.report(have.toFloat() / model.sizeBytes)
            c.inputStream.use { input ->
                FileOutputStream(part, have > 0).use { out ->
                    val buf = ByteArray(1 shl 17)
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        digest.update(buf, 0, n)
                        out.write(buf, 0, n)
                        have += n
                        if (have > model.sizeBytes) break
                        progress.report(have.toFloat() / model.sizeBytes)
                    }
                }
            }
        } finally {
            c.disconnect()
        }
        if (have != model.sizeBytes) {
            if (have > model.sizeBytes) part.delete()
            throw IOException("Download incomplete: $have of ${model.sizeBytes} bytes")
        }
        val hash = digest.digest().joinToString("") { "%02x".format(it) }
        if (!hash.equals(model.sha256, ignoreCase = true)) {
            part.delete()
            throw IOException("Downloaded ${model.file} is corrupt (SHA-256 mismatch)")
        }
        dest.delete()
        if (!part.renameTo(dest)) throw IOException("Could not store ${dest.path}")
        progress.report(1f)
    }
}

@Serializable
internal data class WhisperWord(val text: String = "", val start: Double = 0.0, val end: Double = 0.0, val p: Float = 1f)

@Serializable
internal data class WhisperSegment(val start: Double = 0.0, val end: Double = 0.0, val text: String = "", val words: List<WhisperWord> = emptyList())

@Serializable
internal data class WhisperResult(
    val ok: Boolean = false,
    val cancelled: Boolean = false,
    val error: String = "",
    val language: String = "",
    val segments: List<WhisperSegment> = emptyList(),
)

internal object Transcription {
    const val RATE = 16_000
    private const val BLOCK = 1_600 // 100 ms at 16 kHz
    /** Whisper is fed at most this much at once (memory); longer ranges are cut at a quiet moment. */
    private const val MAX_CHUNK_BLOCKS = 6_000 // 10 min
    private const val CUT_SEARCH_BLOCKS = 300 // the last 30 s
    /** A chunk whose loudest 100 ms is below this is silence: whisper is skipped (it invents text there). */
    private const val SILENCE_DB = -55f

    private val json = Json { ignoreUnknownKeys = true }

    /** Whisper's non-speech annotations, e.g. "[Music]", "(wind blowing)", "*laughs*". */
    private val NON_SPEECH = Regex("^[\\[(*].*[\\])*]\\W*$")

    fun parse(text: String): WhisperResult = json.decodeFromString(WhisperResult.serializer(), text)

    /**
     * Timed text relative to the range start from one whisper result, with [offsetSec] the chunk's place
     * in the range and everything clamped to [0, rangeSec].
     */
    fun timed(result: WhisperResult, offsetSec: Double, rangeSec: Double): List<TimedText> = result.segments.mapNotNull { s ->
        val start = (offsetSec + s.start).coerceIn(0.0, rangeSec)
        val end = (offsetSec + s.end).coerceIn(start, rangeSec)
        val text = s.text.trim()
        // Non-speech output ("[", "(music)", "...") has no words in it: not a caption.
        if (text.none { it.isLetterOrDigit() } || NON_SPEECH.matches(text)) return@mapNotNull null
        val rangeUs = (rangeSec * 1e6).roundToLong()
        val words = s.words.filter { it.text.isNotBlank() }.map { w ->
            val ws = ((offsetSec + w.start) * 1e6).roundToLong().coerceIn(0, rangeUs)
            val we = ((offsetSec + w.end) * 1e6).roundToLong().coerceIn(ws, rangeUs)
            Word(w.text.trim(), ws, we, w.p)
        }
        TimedText(start, end, text, words)
    }

    fun transcribe(
        context: Context, project: Project, fromUs: Long, toUs: Long, language: String, model: SpeechModels.Model,
        job: Job?, onProgress: (Float) -> Boolean, onLanguage: (String) -> Unit, prompt: String? = null,
    ): List<Caption> {
        require(toUs > fromUs) { "Empty range" }
        val modelFile = SpeechModels.file(context, model)
        if (!SpeechModels.isDownloaded(context, model)) throw IOException("Speech model ${model.file} is not downloaded")
        val lang = if (model.englishOnly) "en" else language.ifBlank { "auto" }
        val progress = Progress(job, onProgress)
        val rangeSec = (toUs - fromUs) / 1e6

        // 1. The mix at 16 kHz mono, spooled to a cache file (an hour is 230 MB as float), with 100 ms energies.
        val spool = File.createTempFile("mix16k", ".f32", context.cacheDir)
        try {
            val energies = FloatList(1024)
            var samples = 0L
            RandomAccessFile(spool, "rw").use { raf ->
                val ch = raf.channel
                val bytes = ByteBuffer.allocateDirect(BLOCK * 4 * 8).order(ByteOrder.LITTLE_ENDIAN)
                var blockSum = 0.0
                var blockN = 0
                fun write(x: FloatArray) {
                    for (v in x) {
                        if (!bytes.hasRemaining()) {
                            bytes.flip()
                            while (bytes.hasRemaining()) ch.write(bytes)
                            bytes.clear()
                        }
                        bytes.putFloat(v)
                        blockSum += v.toDouble() * v
                        if (++blockN == BLOCK) {
                            energies.add(dbfs(blockSum / BLOCK))
                            blockSum = 0.0
                            blockN = 0
                        }
                    }
                    samples += x.size
                }
                Resampler(1, AudioMixer.RATE, RATE).use { rs ->
                    Mixdown.render(context, project, fromUs, toUs, progress.sub(0f, 0.15f), clean = false) { stereo, frames ->
                        write(rs.process(Mixdown.toMono(stereo, frames)))
                    }
                    write(rs.flush())
                }
                if (blockN > 0) energies.add(dbfs(blockSum / blockN))
                bytes.flip()
                while (bytes.hasRemaining()) ch.write(bytes)
            }
            // The resampler's tail runs a few ms past the range.
            samples = min(samples, ((toUs - fromUs) * RATE / 1_000_000))

            // 2. Whisper, chunk by chunk.
            val timed = mutableListOf<TimedText>()
            val whisperBar = progress.sub(0.15f, 1f)
            val e = energies.toArray()
            var blockStart = 0
            RandomAccessFile(spool, "r").use { raf ->
                while (blockStart.toLong() * BLOCK < samples) {
                    progress.check()
                    val totalBlocks = ((samples + BLOCK - 1) / BLOCK).toInt()
                    var blockEnd = min(totalBlocks, blockStart + MAX_CHUNK_BLOCKS)
                    if (blockEnd < totalBlocks) {
                        // Cut at the quietest 100 ms of the chunk's last 30 s.
                        val from = max(blockStart + 1, blockEnd - CUT_SEARCH_BLOCKS)
                        blockEnd = (from until blockEnd).minByOrNull { e.getOrElse(it) { 0f } } ?: blockEnd
                    }
                    val first = blockStart.toLong() * BLOCK
                    val last = min(samples, blockEnd.toLong() * BLOCK)
                    val loudest = (blockStart until blockEnd).maxOfOrNull { e.getOrElse(it) { -200f } } ?: -200f
                    val barFrom = first.toFloat() / samples
                    val barTo = last.toFloat() / samples
                    if (loudest >= SILENCE_DB) {
                        val audio = FloatArray((last - first).toInt())
                        val buf = ByteBuffer.allocate(audio.size * 4).order(ByteOrder.LITTLE_ENDIAN)
                        raf.channel.read(buf, first * 4)
                        buf.flip()
                        buf.asFloatBuffer().get(audio, 0, min(audio.size, buf.remaining() / 4))
                        val chunkBar = whisperBar.sub(barFrom, barTo)
                        val out = NativeAudio.whisperTranscribe(audio, modelFile.path, lang, 64, 0, NativeAudio.ProgressListener { f ->
                            try {
                                chunkBar.report(f.toFloat())
                                true
                            } catch (_: CancellationException) {
                                false
                            }
                        }, prompt)
                        val r = parse(out)
                        if (r.cancelled) throw CancellationException("Cancelled")
                        if (!r.ok) throw IOException("Speech recognition failed: ${r.error}")
                        if (r.language.isNotEmpty()) onLanguage(r.language)
                        timed += timed(r, first.toDouble() / RATE, rangeSec)
                    }
                    whisperBar.report(barTo)
                    blockStart = blockEnd
                }
            }
            return Captions.fromTimed(timed, fromUs)
                .map { c -> if (c.endUs > toUs) c.copy(endUs = toUs) else c }
                .filter { it.endUs > it.startUs }
        } finally {
            spool.delete()
        }
    }
}
