package com.videotbd.ai

import android.content.Context
import com.videotbd.core.Project
import com.videotbd.engine.audio.AudioMixer

/** The timeline's audible mix (exactly what plays) rendered offline through the engine's [AudioMixer]. */
internal object Mixdown {
    /** 100 ms blocks: whole microseconds at 48 kHz, so every block start is exact and the mixer stays gapless. */
    private const val BLOCK = 4_800

    /**
     * Renders [fromUs, toUs) as interleaved stereo 48 kHz to [sink] (frames = size / 2) in 100 ms blocks.
     * [clean] false skips Clean audio: speech recognition hears more (quiet or distant voices) from the
     * original sound, and the noise remover's artefacts make whisper invent text.
     */
    fun render(context: Context, project: Project, fromUs: Long, toUs: Long, progress: Progress?, clean: Boolean = true, sink: (FloatArray, Int) -> Unit) {
        val total = (toUs - fromUs) * AudioMixer.RATE / 1_000_000
        if (total <= 0) return
        AudioMixer(context).use { mixer ->
            mixer.setProject(project)
            mixer.cleanBypass = !clean
            val buf = FloatArray(BLOCK * AudioMixer.CHANNELS)
            var done = 0L
            while (done < total) {
                progress?.check()
                val n = minOf(BLOCK.toLong(), total - done).toInt()
                val out = if (n == BLOCK) buf else FloatArray(n * AudioMixer.CHANNELS)
                mixer.render(fromUs + done * 1_000_000 / AudioMixer.RATE, out)
                sink(out, n)
                done += n
                progress?.report(done.toFloat() / total)
            }
        }
    }

    /** Mono (L+R)/2 of an interleaved stereo block. */
    fun toMono(stereo: FloatArray, frames: Int): FloatArray = FloatArray(frames) { (stereo[2 * it] + stereo[2 * it + 1]) * 0.5f }
}
