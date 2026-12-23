package com.videotbd.engine.audio

import android.os.Process
import com.videotbd.nativelib.AudioCleaner
import java.io.Closeable
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * Clean audio on interleaved stereo as two mono [AudioCleaner]s: the right channel runs on a helper thread
 * while the left runs on the caller, which halves the time the (expensive) cleaner holds up the mix. A mono
 * source (identical channels) is cleaned once and duplicated. Fully wet: the caller mixes the strength.
 */
internal class StereoCleaner : Closeable {
    private val left = AudioCleaner(1)
    private val right = AudioCleaner(1)
    private var l = FloatArray(0)
    private var r = FloatArray(0)

    fun configure(enhanceVoice: Boolean) {
        left.configure(1f, enhanceVoice)
        right.configure(1f, enhanceVoice)
    }

    fun reset() {
        left.reset()
        right.reset()
    }

    /** Cleans [n] interleaved stereo frames of [x] in place. [mono]: both channels are the same. */
    fun process(x: FloatArray, n: Int, mono: Boolean) {
        if (l.size < n) {
            l = FloatArray(n)
            r = FloatArray(n)
        }
        val l = l
        val r = r
        for (i in 0 until n) l[i] = x[2 * i]
        if (mono) {
            left.process(l, n)
            for (i in 0 until n) {
                x[2 * i] = l[i]
                x[2 * i + 1] = l[i]
            }
            return
        }
        for (i in 0 until n) r[i] = x[2 * i + 1]
        val job = helpers.submit { right.process(r, n) }
        left.process(l, n)
        job.get()
        for (i in 0 until n) {
            x[2 * i] = l[i]
            x[2 * i + 1] = r[i]
        }
    }

    override fun close() {
        left.close()
        right.close()
    }

    companion object {
        /** Separate from the mixer's workers (which wait on these), so nothing can deadlock. */
        private val helpers: ExecutorService by lazy {
            Executors.newCachedThreadPool { task ->
                Thread({
                    Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO)
                    task.run()
                }, "AudioMixer-clean").apply { isDaemon = true }
            }
        }
    }
}
