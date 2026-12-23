package com.videotbd.engine

import android.content.Context
import android.graphics.Bitmap
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.opengl.EGLSurface
import android.opengl.GLES30
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.util.Log
import android.view.Choreographer
import android.view.Surface
import com.videotbd.core.Project
import com.videotbd.engine.audio.AudioMixer
import com.videotbd.engine.gl.Compositor
import com.videotbd.engine.gl.EglCore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Timeline preview: renders the project with the compositor into a Surface (a SurfaceView's) and plays the
 * audio mix, with the audio as the master clock. All methods may be called from the main thread.
 */
class Player(private val context: Context) {
    private val _position = MutableStateFlow(0L)
    private val _playing = MutableStateFlow(false)

    /** The playhead in timeline microseconds (updated every frame while playing). */
    val positionUs: StateFlow<Long> = _position
    val playing: StateFlow<Boolean> = _playing

    private val thread = HandlerThread("vtbd-render").apply { start() }
    private val render = Handler(thread.looper)
    private val main = Handler(Looper.getMainLooper())
    private var egl: EglCore? = null
    private var pbuffer: EGLSurface? = null
    private var window: EGLSurface? = null
    private var surfaceW = 0
    private var surfaceH = 0
    private var compositor: Compositor? = null

    @Volatile private var project = Project()
    private var shownProject: Project? = null
    @Volatile private var pendingSeek = -1L
    private var seekPosted = false

    // Audio: the mixer belongs to the audio thread.
    private val mixer = AudioMixer(context)
    @Volatile private var mixerProject: Project? = null
    @Volatile private var cleanBypass = false
    @Volatile private var audioRunning = false
    private var audioThread: Thread? = null
    @Volatile private var track: AudioTrack? = null
    /** Guards [track] between the render thread's clock reads and the main thread releasing it. */
    private val trackLock = Any()
    @Volatile private var lastClockUs = 0L
    @Volatile private var audioStartUs = 0L
    private var mixerFailed = false

    init {
        render.post {
            val e = EglCore()
            egl = e
            pbuffer = e.pbuffer(1, 1).also { e.makeCurrent(it) }
            compositor = Compositor(context)
        }
    }

    /** Call after every project change; the current frame re-renders. */
    fun setProject(project: Project) {
        this.project = project
        mixerProject = project
        if (!_playing.value) requestRender(_position.value)
    }

    fun attachSurface(surface: Surface, width: Int, height: Int) {
        render.post {
            val e = egl ?: return@post
            window?.let { e.releaseSurface(it) }
            window = e.windowSurface(surface)
            surfaceW = width
            surfaceH = height
            drawFrame(_position.value)
        }
    }

    fun detachSurface() {
        // The SurfaceView's surface goes when this returns: stop using it first.
        val done = CountDownLatch(1)
        render.post {
            val e = egl
            window?.let { w ->
                e?.makeCurrent(pbuffer!!)
                e?.releaseSurface(w)
            }
            window = null
            done.countDown()
        }
        done.await(2, TimeUnit.SECONDS)
    }

    fun play() {
        if (_playing.value) return
        val duration = project.durationUs
        if (duration <= 0) return
        if (_position.value >= duration - 10_000) _position.value = 0
        _playing.value = true
        startAudio(_position.value)
        render.post { Choreographer.getInstance().postFrameCallback(frame) }
    }

    fun pause() {
        if (!_playing.value) return
        _playing.value = false
        val at = clockUs()
        stopAudio()
        _position.value = at
        requestRender(at)
    }

    fun seekTo(timeUs: Long, exact: Boolean = true) {
        val t = timeUs.coerceIn(0, max(0, project.durationUs))
        if (_playing.value) {
            stopAudio()
            _position.value = t
            startAudio(t)
        } else {
            _position.value = t
            requestRender(t)
        }
    }

    fun setCleanBypass(bypass: Boolean) {
        cleanBypass = bypass
    }

    /** The canvas frame at a time, at the project's canvas size. */
    fun captureFrame(timeUs: Long, callback: (Bitmap) -> Unit) {
        render.post {
            val c = compositor ?: return@post
            val e = egl ?: return@post
            e.makeCurrent(pbuffer!!)
            val (pw, ph) = c.width to c.height
            val canvas = project.canvas
            c.project = project
            c.setSize(canvas.width, canvas.height)
            c.render(timeUs)
            val bmp = c.readBitmap()
            if (pw > 0) c.setSize(pw, ph)
            shownProject = null
            main.post { callback(bmp) }
        }
    }

    fun release() {
        stopAudio()
        render.post {
            compositor?.release()
            compositor = null
            egl?.let { e ->
                window?.let { e.releaseSurface(it) }
                pbuffer?.let { e.releaseSurface(it) }
                e.release()
            }
            egl = null
            thread.quitSafely()
        }
        try { mixer.close() } catch (_: Throwable) {}
    }

    // ---- rendering -----------------------------------------------------------------------------

    private fun requestRender(t: Long) {
        pendingSeek = t
        if (seekPosted) return
        seekPosted = true
        render.post {
            seekPosted = false
            if (!_playing.value) drawFrame(pendingSeek)
        }
    }

    private val frame = object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) {
            if (!_playing.value) return
            val t = clockUs()
            val end = project.durationUs
            if (t >= end) {
                main.post {
                    pause()
                    _position.value = end
                }
                drawFrame(end - 1)
                return
            }
            _position.value = t
            drawFrame(t)
            Choreographer.getInstance().postFrameCallback(this)
        }
    }

    private fun drawFrame(t: Long) {
        val e = egl ?: return
        val c = compositor ?: return
        val w = window ?: return
        e.makeCurrent(w)
        val p = project
        if (p !== shownProject) {
            c.project = p
            c.prune()
            shownProject = p
        }
        // Render at the size the canvas takes on screen.
        val canvas = p.canvas
        val k = min(surfaceW.toFloat() / canvas.width, surfaceH.toFloat() / canvas.height)
        val rw = max(2, (canvas.width * k).roundToInt() and 1.inv())
        val rh = max(2, (canvas.height * k).roundToInt() and 1.inv())
        try {
            c.setSize(rw, rh)
            c.render(t)
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
            GLES30.glViewport(0, 0, surfaceW, surfaceH)
            GLES30.glClearColor(0.086f, 0.09f, 0.102f, 1f)
            GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)
            c.present((surfaceW - rw) / 2, (surfaceH - rh) / 2, rw, rh)
            e.swap(w)
        } catch (ex: Exception) {
            Log.e("Player", "render failed at $t", ex)
        }
    }

    // ---- audio -----------------------------------------------------------------------------------

    private fun clockUs(): Long = synchronized(trackLock) {
        val tr = track ?: return _position.value
        try {
            val head = tr.playbackHeadPosition.toLong() and 0xffffffffL
            (audioStartUs + head * 1_000_000 / AudioMixer.RATE).also { lastClockUs = it }
        } catch (_: IllegalStateException) {
            lastClockUs // the track is going away
        }
    }

    private fun startAudio(fromUs: Long) {
        val minBuf = AudioTrack.getMinBufferSize(AudioMixer.RATE, AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_FLOAT)
        val tr = AudioTrack.Builder()
            .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MOVIE).build())
            .setAudioFormat(AudioFormat.Builder().setSampleRate(AudioMixer.RATE).setChannelMask(AudioFormat.CHANNEL_OUT_STEREO).setEncoding(AudioFormat.ENCODING_PCM_FLOAT).build())
            .setBufferSizeInBytes(max(minBuf, AudioMixer.RATE * 2 * 4 / 8))
            .setTransferMode(AudioTrack.MODE_STREAM)
            .setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
            .build()
        track = tr
        audioStartUs = fromUs
        audioRunning = true
        val t = Thread({
            android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_URGENT_AUDIO)
            val frames = 1024
            val buf = FloatArray(frames * 2)
            var written = 0L
            var current: Project? = null
            tr.play()
            while (audioRunning) {
                val p = mixerProject
                if (p !== current && p != null) {
                    current = p
                    safeMixer { mixer.setProject(p) }
                }
                mixer.cleanBypass = cleanBypass
                val at = fromUs + written * 1_000_000 / AudioMixer.RATE
                if (!safeMixer { mixer.render(at, buf) }) buf.fill(0f)
                val n = tr.write(buf, 0, buf.size, AudioTrack.WRITE_BLOCKING)
                if (n < 0) break
                written += frames
            }
        }, "vtbd-audio")
        audioThread = t
        t.start()
    }

    private inline fun safeMixer(block: () -> Unit): Boolean = try {
        block()
        true
    } catch (e: Throwable) {
        if (!mixerFailed) Log.w("Player", "audio mixer unavailable: $e")
        mixerFailed = true
        false
    }

    private fun stopAudio() {
        audioRunning = false
        // Detach the track first, so the render thread's clock never reads a released one.
        val tr = synchronized(trackLock) { track.also { track = null } }
        try { tr?.pause(); tr?.flush() } catch (_: Exception) {}
        audioThread?.join(500)
        audioThread = null
        try { tr?.stop() } catch (_: Exception) {}
        tr?.release()
    }
}
