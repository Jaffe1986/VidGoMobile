package com.videotbd.ai

import android.net.Uri
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.videotbd.core.Captions
import com.videotbd.core.MediaItem
import com.videotbd.core.MediaKind
import com.videotbd.core.Project
import com.videotbd.core.TimelineEdit
import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** Diagnostic (skipped unless a local, git-ignored recording is present): the full caption pipeline on it. */
@RunWith(AndroidJUnit4::class)
class TranscribeDiag {
    @Test
    fun captionsOfLocalRecording(): Unit = runBlocking {
        val inst = InstrumentationRegistry.getInstrumentation()
        assumeTrue(inst.context.assets.list("")?.contains("_local_cap48.wav") == true)
        val ctx = inst.targetContext
        val f = File(ctx.cacheDir, "_local_cap48.wav")
        inst.context.assets.open("_local_cap48.wav").use { i -> f.outputStream().use { i.copyTo(it) } }
        val durUs = (f.length() - 44) / 2 * 1_000_000L / 48_000
        val media = MediaItem(id = "m", uri = Uri.fromFile(f).toString(), kind = MediaKind.AUDIO, durationUs = durUs, hasAudio = true)
        val p = TimelineEdit.addToMain(Project(), listOf(media)).let { pr -> pr }
        val proj = p.copy(tracks = p.tracks + com.videotbd.core.Track(kind = com.videotbd.core.TrackKind.AUDIO,
            clips = listOf(com.videotbd.core.Clip(kind = com.videotbd.core.ClipKind.AUDIO, mediaId = "m", durationUs = durUs))),
            media = listOf(media)).copy(tracks = listOf(com.videotbd.core.Track(kind = com.videotbd.core.TrackKind.MAIN)) +
            com.videotbd.core.Track(kind = com.videotbd.core.TrackKind.AUDIO, clips = listOf(com.videotbd.core.Clip(kind = com.videotbd.core.ClipKind.AUDIO, mediaId = "m", durationUs = durUs))))
        val model = SpeechModels.forLanguage(SpeechModels.defaultSize(ctx), "en")
        Log.i("TranscribeDiag", "model ${model.file}")
        if (!SpeechModels.isDownloaded(ctx, model)) SpeechModels.download(ctx, model) { true }
        for (verbatim in listOf(false, true)) {
            val t0 = System.nanoTime()
            val caps = Transcriber(ctx).transcribe(proj, 0, durUs, "en", model, verbatim = verbatim) { true }
            Log.i("TranscribeDiag", "=== verbatim=$verbatim took %.1f s".format((System.nanoTime() - t0) / 1e9))
            for (c in caps) {
                val ws = Captions.normalizeWords(c.words, c.startUs, c.endUs)
                Log.i("TranscribeDiag", "%.2f-%.2f %s".format(c.startUs / 1e6, c.endUs / 1e6, ws.joinToString(" ") { "%s@%.2f".format(it.text, it.startUs / 1e6) }))
            }
        }
        val fillers = Transcriber(ctx).findFillers(proj, "en", model) { true }
        Log.i("TranscribeDiag", "fillers: " + fillers.joinToString { "%.2f-%.2f".format(it.first / 1e6, it.last / 1e6) })
        val speech = SpeechDetect.speechRanges(ctx, proj) { true }
        Log.i("TranscribeDiag", "speech: " + speech.joinToString { "%.2f-%.2f".format(it.first / 1e6, it.last / 1e6) })
        val words = Transcriber(ctx).transcribe(proj, 0, durUs, "en", model) { true }.flatMap { it.words }
        val silences = com.videotbd.core.Transcript.silenceRanges(com.videotbd.core.Transcript.speechBlocks(speech, words), durUs)
        Log.i("TranscribeDiag", "silences: " + silences.joinToString { "%.2f-%.2f".format(it.first / 1e6, it.last / 1e6) })
    }
}
