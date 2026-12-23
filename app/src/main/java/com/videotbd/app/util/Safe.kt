package com.videotbd.app.util

import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow

/**
 * Engine and AI calls go through here: several are still being written by others, and a NotImplementedError
 * (or any failure) must not crash the editor. Failures are logged and shown once as a snackbar.
 */
object Errors {
    private const val TAG = "VidGO"
    private val _messages = MutableSharedFlow<String>(extraBufferCapacity = 16)
    val messages: SharedFlow<String> = _messages
    private val reportedMissing = HashSet<String>()

    fun report(where: String, t: Throwable) {
        if (t is CancellationException) return
        Log.w(TAG, "$where failed", t)
        val msg = when (t) {
            is NotImplementedError -> synchronized(reportedMissing) {
                if (!reportedMissing.add(where)) return
                "$where isn't available yet"
            }
            else -> "$where: ${t.message ?: t.javaClass.simpleName}"
        }
        _messages.tryEmit(msg)
    }

    fun toast(msg: String) {
        _messages.tryEmit(msg)
    }
}

/** Runs [block]; on any failure reports it and returns [fallback]. */
inline fun <T> safe(where: String, fallback: T, block: () -> T): T = try {
    block()
} catch (e: CancellationException) {
    throw e
} catch (t: Throwable) {
    Errors.report(where, t)
    fallback
}

/** As [safe] but silent (for calls made every frame or for optional data). */
inline fun <T> quiet(fallback: T, block: () -> T): T = try {
    block()
} catch (e: CancellationException) {
    throw e
} catch (t: Throwable) {
    fallback
}

/** Whether the call is implemented: false on NotImplementedError. */
inline fun available(block: () -> Unit): Boolean = try {
    block(); true
} catch (_: NotImplementedError) {
    false
} catch (_: Throwable) {
    true
}
