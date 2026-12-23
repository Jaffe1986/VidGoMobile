package com.videotbd.app.media

import android.content.Context
import android.graphics.Bitmap
import android.view.Surface
import com.videotbd.app.util.Errors
import com.videotbd.core.Project
import com.videotbd.engine.Player
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * The engine [Player] behind a guard: every call is caught, so a stubbed or failing engine never crashes the
 * editor. While the engine can't play, a wall-clock stand-in moves the playhead so the timeline still works.
 */
class PreviewPlayer(context: Context, private val scope: CoroutineScope) {
    private val player: Player? = try {
        Player(context)
    } catch (t: Throwable) {
        Errors.report("Preview", t)
        null
    }

    private val _position = MutableStateFlow(0L)
    private val _playing = MutableStateFlow(false)
    val positionUs: StateFlow<Long> = _position
    val playing: StateFlow<Boolean> = _playing

    /** False once the engine said a call is not implemented. */
    var engineWorks = player != null
        private set
    private var durationUs = 0L
    private var ticker: Job? = null

    init {
        // Mirror the engine's clock while it works.
        player?.let { p ->
            scope.launch { p.positionUs.collect { if (engineWorks) _position.value = it } }
            scope.launch { p.playing.collect { if (engineWorks) _playing.value = it } }
        }
    }

    private inline fun call(what: String, block: (Player) -> Unit) {
        val p = player ?: return
        if (!engineWorks) return
        try {
            block(p)
        } catch (e: NotImplementedError) {
            engineWorks = false
            Errors.report("Preview", e)
        } catch (t: Throwable) {
            Errors.report(what, t)
        }
    }

    fun setProject(p: Project) {
        durationUs = p.durationUs
        call("Preview") { it.setProject(p) }
    }

    fun attachSurface(surface: Surface, width: Int, height: Int) = call("Preview") { it.attachSurface(surface, width, height) }
    fun detachSurface() = call("Preview") { it.detachSurface() }

    fun play() {
        if (engineWorks) {
            call("Play") { it.play() }
            if (engineWorks) return
        }
        if (_playing.value) return
        if (_position.value >= durationUs - 50_000) _position.value = 0
        _playing.value = true
        ticker = scope.launch {
            var last = System.nanoTime()
            while (isActive) {
                delay(16)
                val now = System.nanoTime()
                val next = _position.value + (now - last) / 1000
                last = now
                if (next >= durationUs) {
                    _position.value = durationUs
                    break
                }
                _position.value = next
            }
            _playing.value = false
        }
    }

    fun pause() {
        if (engineWorks) call("Pause") { it.pause() }
        ticker?.cancel()
        ticker = null
        _playing.value = false
    }

    fun seekTo(timeUs: Long, exact: Boolean) {
        _position.value = timeUs
        call("Seek") { it.seekTo(timeUs, exact) }
    }

    fun setCleanBypass(bypass: Boolean) = call("A/B compare") { it.setCleanBypass(bypass) }

    /** Frame capture; [callback] gets null when the engine can't. */
    fun captureFrame(timeUs: Long, callback: (Bitmap?) -> Unit) {
        val p = player
        if (p == null || !engineWorks) return callback(null)
        try {
            p.captureFrame(timeUs) { callback(it) }
        } catch (t: Throwable) {
            Errors.report("Capture frame", t)
            callback(null)
        }
    }

    fun release() {
        ticker?.cancel()
        try {
            player?.release()
        } catch (_: Throwable) {
        }
    }
}
