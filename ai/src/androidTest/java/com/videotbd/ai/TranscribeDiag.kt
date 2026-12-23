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
        val media = MediaItem(id = "m", uri = Uri.fromFile(f).toString(), kind = MediaKind.AUDIO, durationUs = 42_000_000, hasAudio = true)
        val p = TimelineEdit.addToMain(Project(), listOf(media)).let { pr -> pr }
        val proj = p.copy(tracks = p.tracks + com.videotbd.core.Track(kind = com.videotbd.core.TrackKind.AUDIO,
            clips = listOf(com.videotbd.core.Clip(kind = com.videotbd.core.ClipKind.AUDIO, mediaId = "m", durationUs = 42_000_000))),
            media = listOf(media)).copy(tracks = listOf(com.videotbd.core.Track(kind = com.videotbd.core.TrackKind.MAIN)) +
            com.videotbd.core.Track(kind = com.videotbd.core.TrackKind.AUDIO, clips = listOf(com.videotbd.core.Clip(kind = com.videotbd.core.ClipKind.AUDIO, mediaId = "m", durationUs = 42_000_000))))
        val model = SpeechModels.forLanguage(SpeechModels.defaultSize(ctx), "en")
        Log.i("TranscribeDiag", "model ${model.file}")
        if (!SpeechModels.isDownloaded(ctx, model)) SpeechModels.download(ctx, model) { true }
        val t0 = System.nanoTime()
        val caps = Transcriber(ctx).transcribe(proj, 0, 42_000_000, "en", model) { true }
        Log.i("TranscribeDiag", "took %.1f s for 42 s".format((System.nanoTime() - t0) / 1e9))
        for (c in caps) {
            Log.i("TranscribeDiag", "%.2f-%.2f %s".format(42 + c.startUs / 1e6, 42 + c.endUs / 1e6, c.text))
            val ws = Captions.normalizeWords(c.words, c.startUs, c.endUs)
            Log.i("TranscribeDiag", "    " + ws.joinToString(" ") { "%s@%.2f".format(it.text, 42 + it.startUs / 1e6) })
        }
    }
}
