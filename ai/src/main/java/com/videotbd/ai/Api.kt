package com.videotbd.ai

import android.content.Context
import com.videotbd.core.Caption
import com.videotbd.core.MediaItem
import com.videotbd.core.Project
import com.videotbd.core.TimelineEdit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.withContext
import java.io.File
import kotlinx.coroutines.currentCoroutineContext

/**
 * API CONTRACT (owned by the AI-jobs agent; the UI builds against these). All suspend functions do their work
 * on background dispatchers. [onProgress] gets 0..1 and returns false to cancel (then a CancellationException).
 * It is called on a background thread. Cancelling the calling coroutine also stops a job.
 */

/** Whisper models for phones (quantized), downloaded from Hugging Face and checked by SHA-256. */
object SpeechModels {
    data class Model(val id: String, val label: String, val file: String, val sizeBytes: Long, val sha256: String, val englishOnly: Boolean)

    /** The default model size when the phone is not known (see [defaultSize]). */
    const val DEFAULT_SIZE = "base"
    val sizes: List<String> = listOf("tiny", "base", "small")

    /** The model size to preselect on this phone: "tiny" on a low-end phone, else "base" (DeviceTier). */
    fun defaultSize(context: Context): String =
        com.videotbd.engine.DeviceTier.profile(context).whisperModel.takeIf { it in sizes } ?: DEFAULT_SIZE

    private val catalog = listOf(
        Model("tiny", "Tiny (fast, 32 MB)", "ggml-tiny-q5_1.bin", 32152673, "818710568da3ca15689e31a743197b520007872ff9576237bda97bd1b469c3d7", false),
        Model("tiny.en", "Tiny, English (fast, 32 MB)", "ggml-tiny.en-q5_1.bin", 32166155, "c77c5766f1cef09b6b7d47f21b546cbddd4157886b3b5d6d4f709e91e66c7c2b", true),
        Model("base", "Base (balanced, 60 MB)", "ggml-base-q5_1.bin", 59707625, "422f1ae452ade6f30a004d7e5c6a43195e4433bc370bf23fac9cc591f01a8898", false),
        Model("base.en", "Base, English (balanced, 60 MB)", "ggml-base.en-q5_1.bin", 59721011, "4baf70dd0d7c4247ba2b81fafd9c01005ac77c2f9ef064e00dcf195d0e2fdd2f", true),
        Model("small", "Small (accurate, 190 MB)", "ggml-small-q5_1.bin", 190085487, "ae85e4a935d7a567bd102fe55afc16bb595bdb618e11b2fc7591bc08120411bb", false),
        Model("small.en", "Small, English (accurate, 190 MB)", "ggml-small.en-q5_1.bin", 190098681, "bfdff4894dcb76bbf647d56263ea2a96645423f1669176f4844a1bf8e478ad30", true),
    )

    val all: List<Model> get() = catalog

    /** "tiny" | "base" | "small" and a language code or "auto": English picks the .en model. */
    fun forLanguage(size: String, language: String): Model {
        val s = size.lowercase().removeSuffix(".en").takeIf { it in sizes } ?: DEFAULT_SIZE
        val id = if (language.lowercase() == "en") "$s.en" else s
        return catalog.first { it.id == id }
    }

    fun byId(id: String): Model? = catalog.firstOrNull { it.id == id }

    /** Where models are stored: filesDir/models. */
    fun directory(context: Context): File = File(context.filesDir, "models")

    fun file(context: Context, model: Model): File = File(directory(context), model.file)

    /** The model file is present and complete (its hash was checked when it was downloaded). */
    fun isDownloaded(context: Context, model: Model): Boolean = file(context, model).let { it.isFile && it.length() == model.sizeBytes }

    /** The download URL on Hugging Face. */
    fun url(model: Model): String = ModelDownload.url(model)

    /**
     * Downloads (or resumes) the model, verifying its SHA-256; returns at once when it is already there.
     * Throws an IOException when the download fails or the file is corrupt.
     */
    suspend fun download(context: Context, model: Model, onProgress: (Float) -> Boolean) {
        if (isDownloaded(context, model)) {
            onProgress(1f)
            return
        }
        val job = currentCoroutineContext()[Job]
        withContext(Dispatchers.IO) { ModelDownload.download(file(context, model), model, job, onProgress) }
    }

    fun delete(context: Context, model: Model) {
        val f = file(context, model)
        f.delete()
        File(f.path + ".part").delete()
    }
}

/** Languages offered for captions: code to name ("auto" first). */
val captionLanguages: List<Pair<String, String>> get() = languages

private val languages = listOf(
    "auto" to "Auto-detect",
    "en" to "English",
    "es" to "Spanish",
    "fr" to "French",
    "de" to "German",
    "it" to "Italian",
    "pt" to "Portuguese",
    "nl" to "Dutch",
    "ru" to "Russian",
    "uk" to "Ukrainian",
    "pl" to "Polish",
    "cs" to "Czech",
    "ro" to "Romanian",
    "hu" to "Hungarian",
    "el" to "Greek",
    "sv" to "Swedish",
    "da" to "Danish",
    "no" to "Norwegian",
    "fi" to "Finnish",
    "ca" to "Catalan",
    "tr" to "Turkish",
    "ar" to "Arabic",
    "he" to "Hebrew",
    "fa" to "Persian",
    "hi" to "Hindi",
    "ur" to "Urdu",
    "bn" to "Bengali",
    "ta" to "Tamil",
    "id" to "Indonesian",
    "ms" to "Malay",
    "tl" to "Tagalog",
    "vi" to "Vietnamese",
    "th" to "Thai",
    "zh" to "Chinese",
    "ja" to "Japanese",
    "ko" to "Korean",
)

class Transcriber(private val context: Context) {
    /** The language whisper reported for the last transcription (useful with "auto"). */
    @Volatile
    var detectedLanguage: String = ""
        private set

    /**
     * Captions (with word times, in timeline time) for the timeline's speech in [fromUs, toUs): the audible
     * mix (Clean audio applied where enabled) is resampled to 16 kHz mono and recognised by whisper.
     * English-only models always recognise English. Throws an IOException when the model is not downloaded.
     */
    suspend fun transcribe(
        project: Project, fromUs: Long, toUs: Long, language: String, model: SpeechModels.Model,
        verbatim: Boolean = false, onProgress: (Float) -> Boolean,
    ): List<Caption> {
        val job = currentCoroutineContext()[Job]
        val prompt = if (verbatim) verbatimPrompt(language) else null
        return withContext(Dispatchers.Default) {
            Transcription.transcribe(context, project, fromUs, toUs, language, model, job, onProgress, { detectedLanguage = it }, prompt)
        }
    }

    /**
     * Filler words ("um", "uh", "like", ...) in the whole timeline, as ripple-deletable time ranges. Whisper leaves
     * fillers out of normal transcripts, so this runs its own verbatim pass (a prompt written with fillers makes
     * whisper keep them) and doesn't depend on the captions.
     */
    suspend fun findFillers(project: Project, language: String, model: SpeechModels.Model, onProgress: (Float) -> Boolean): List<LongRange> {
        val caps = transcribe(project, 0, project.durationUs, language, model, verbatim = true, onProgress = onProgress)
        val words = caps.flatMap { c -> c.words.ifEmpty { com.videotbd.core.Captions.spreadWords(c.text.split(Regex("\\s+")).filter { it.isNotBlank() }, c.startUs, c.endUs) } }
        val lang = (if (language == "auto") detectedLanguage else language).take(2).ifEmpty { "en" }
        return com.videotbd.core.Transcript.fillerRanges(words, if (lang in com.videotbd.core.Transcript.fillers) lang else "en")
    }

    companion object {
        /** Prompts in a verbatim style, with fillers in them, so whisper writes the fillers it hears. */
        fun verbatimPrompt(language: String): String = when (language.take(2)) {
            "fr" -> "Euh, alors, bah... euh, ben, genre, tu vois, hum."
            "es" -> "Eh, este, o sea... pues, eh, bueno, mmm."
            "de" -> "Äh, ähm, also... halt, äh, sozusagen, hm."
            else -> "Um, so, uh, I was like, you know, thinking... Hmm, er, okay. Uh, um, yeah."
        }
    }
}

object AudioScan {
    data class Result(
        /** Speech in source time. */
        val speechUs: List<LongRange>,
        val noiseFloorDb: Float,
        val lufs: Double,
        /** Suggested Clean audio strength 0..1 (0 when the sound is already clean). */
        val suggestedStrength: Float,
        val noisy: Boolean,
        /** Noisy stretches in source time (for marking the waveform). */
        val noisyUs: List<LongRange>,
    )

    suspend fun scan(context: Context, media: MediaItem, onProgress: (Float) -> Boolean = { true }): Result {
        val job = currentCoroutineContext()[Job]
        return withContext(Dispatchers.Default) { Scan.scan(context, media, job, onProgress) }
    }
}

object BeatSync {
    data class Beats(val bpm: Double, val beatsUs: List<Long>)

    /** Beats of an audio (or video) file in source time (the first 10 minutes). */
    suspend fun detect(context: Context, media: MediaItem): Beats {
        val job = currentCoroutineContext()[Job]
        return withContext(Dispatchers.Default) { com.videotbd.ai.Beats.detect(context, media, job) }
    }

    /** Stores beats on the clip (Clip.beatsUs) so the timeline shows and snaps to them. */
    fun applyBeats(project: Project, clipId: String, beats: Beats): Project =
        TimelineEdit.updateClip(project, clipId) { it.copy(beatsUs = beats.beatsUs.sorted()) }

    /**
     * Recuts the main track so cuts land on the music clip's beats (every [everyNth] beat): each clip's end is
     * trimmed (the track ripples) to the nearest beat, keeping at least 0.4 s and within its source.
     */
    fun autoCutToBeats(project: Project, musicClipId: String, everyNth: Int = 1): Project =
        com.videotbd.ai.Beats.autoCut(project, musicClipId, everyNth)
}

object Loudness {
    /** The desktop's targets; the first (Streaming) is the default. */
    val targets: List<Pair<String, Double>> get() = loudnessTargets
    const val DEFAULT_TARGET = -14.0

    private val loudnessTargets = listOf(
        "Streaming (−14 LUFS)" to -14.0,
        "Podcast (−16 LUFS)" to -16.0,
        "Broadcast EBU R128 (−23 LUFS)" to -23.0,
        "Broadcast ATSC A/85 (−24 LUFS)" to -24.0,
    )

    /** Integrated loudness of one clip as it plays (its source range, gain before normalize). */
    suspend fun clipLufs(context: Context, project: Project, clipId: String): Double {
        val job = currentCoroutineContext()[Job]
        return withContext(Dispatchers.Default) { Gain.clipLufs(context, project, clipId, Progress(job, { true })) }
    }

    /** Sets each audible clip's normalizeDb so it reads [targetLufs]. */
    suspend fun normalizeClips(context: Context, project: Project, clipIds: List<String>, targetLufs: Double, onProgress: (Float) -> Boolean): Project {
        val job = currentCoroutineContext()[Job]
        return withContext(Dispatchers.Default) { Gain.normalizeClips(context, project, clipIds, targetLufs, job, onProgress) }
    }

    /** Measures the whole mix and offsets every clip's normalizeDb so the mix reads [targetLufs]. */
    suspend fun normalizeMix(context: Context, project: Project, targetLufs: Double, onProgress: (Float) -> Boolean): Project {
        val job = currentCoroutineContext()[Job]
        return withContext(Dispatchers.Default) { Gain.normalizeMix(context, project, targetLufs, job, onProgress) }
    }

    /** Integrated loudness of the whole mix as it plays. */
    suspend fun mixLufs(context: Context, project: Project, onProgress: (Float) -> Boolean = { true }): Double {
        val job = currentCoroutineContext()[Job]
        return withContext(Dispatchers.Default) { Gain.mixLufs(context, project, Progress(job, onProgress)) }
    }
}

object SpeechDetect {
    /** Speech in timeline time from voice activity of the mix (for ducking and silence removal without captions). */
    suspend fun speechRanges(context: Context, project: Project, onProgress: (Float) -> Boolean): List<LongRange> {
        val job = currentCoroutineContext()[Job]
        return withContext(Dispatchers.Default) { Speech.ranges(context, project, job, onProgress) }
    }
}
