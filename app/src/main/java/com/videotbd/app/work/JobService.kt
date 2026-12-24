package com.videotbd.app.work

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Looper
import android.os.PowerManager
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleService
import androidx.lifecycle.lifecycleScope
import com.videotbd.app.MainActivity
import com.videotbd.app.R
import com.videotbd.app.VideoTbdApp
import com.videotbd.engine.Thermal
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

/** A long job's state, observed by the UI. */
sealed interface JobState {
    val id: String
    val title: String

    data class Running(override val id: String, override val title: String, val kind: String, val progress: Float, val detail: String = "") : JobState
    data class Done(override val id: String, override val title: String, val kind: String, val result: Any?) : JobState
    data class Failed(override val id: String, override val title: String, val kind: String, val error: String) : JobState
    data class Cancelled(override val id: String, override val title: String, val kind: String) : JobState
}

/** Progress reporter handed to a job: returns false once the user cancelled. */
fun interface Progress {
    fun report(fraction: Float): Boolean
}

/**
 * Runs one long job at a time (export, transcription, model download) in the foreground with a progress
 * notification and a Cancel action, so it keeps going with the screen off or the app in the background.
 */
class JobService : LifecycleService() {
    private var job: Job? = null
    private var current: Pending? = null
    @Volatile private var cancelled = false
    private var lastNotified = -1
    private var lastNotifyMs = 0L
    private var lastProgress = 0f

    private class Pending(val id: String, val title: String, val kind: String, val block: suspend (Progress) -> Any?)

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        if (intent?.action == ACTION_CANCEL) {
            cancelled = true
            job?.cancel()
            return START_NOT_STICKY
        }
        val p = synchronized(Companion) { pending.also { pending = null } }
        if (p == null) {
            if (job == null) stopSelf()
            return START_NOT_STICKY
        }
        current = p
        cancelled = false
        // All the types the manifest declares (mediaProcessing | dataSync).
        val type = ServiceInfo.FOREGROUND_SERVICE_TYPE_MANIFEST
        try {
            ServiceCompat.startForeground(this, NOTIFICATION_ID, notification(p, 0f), type)
        } catch (t: Throwable) {
            Log.w("JobService", "startForeground failed", t)
        }
        val wake = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "VidGO:job").apply { acquire(6 * 60 * 60 * 1000L) }
        _state.value = JobState.Running(p.id, p.title, p.kind, 0f)
        Thermal.init(this)
        lastProgress = 0f
        job = lifecycleScope.launch(Dispatchers.Default) {
            val result = try {
                // A heavy AI job waits for a hot phone to cool before it starts.
                if (pausesWhenHot(p.kind) && Thermal.isHot) {
                    setPaused(p, true)
                    while (Thermal.isHot && !cancelled) delay(HOT_POLL_MS)
                    setPaused(p, false)
                }
                val r = p.block(Progress { f -> onProgress(p, f); waitWhileHot(p); !cancelled })
                if (cancelled) JobState.Cancelled(p.id, p.title, p.kind) else JobState.Done(p.id, p.title, p.kind, r)
            } catch (e: CancellationException) {
                JobState.Cancelled(p.id, p.title, p.kind)
            } catch (e: NotImplementedError) {
                JobState.Failed(p.id, p.title, p.kind, "${p.title} isn't available yet in this build")
            } catch (t: Throwable) {
                Log.w("JobService", "Job ${p.title} failed", t)
                JobState.Failed(p.id, p.title, p.kind, t.message ?: t.javaClass.simpleName)
            }
            val final = if (cancelled && result !is JobState.Cancelled) JobState.Cancelled(p.id, p.title, p.kind) else result
            if (wake.isHeld) wake.release()
            // Clean up on the main thread BEFORE publishing the result: an observer may start the next job
            // (model download, then transcription) as soon as it sees this one finish, and a late stopSelf()
            // would destroy the service and cancel that job.
            // NonCancellable: after Cancel this coroutine is cancelled, and a plain withContext would throw at
            // once, skipping the clean-up and leaving the job "running" forever (no other job could start).
            withContext(NonCancellable + Dispatchers.Main) {
                finishNotification(p, final)
                if (current === p) {
                    job = null
                    current = null
                }
                val next = synchronized(Companion) { pending != null }
                if (!next && job == null) {
                    ServiceCompat.stopForeground(this@JobService, ServiceCompat.STOP_FOREGROUND_REMOVE)
                    // Only stops if no newer start arrived meanwhile.
                    stopSelfResult(startId)
                }
                _state.value = final
            }
        }
        return START_NOT_STICKY
    }

    /**
     * Called from a job's progress callback (between chunks of its work): a heavy AI job blocks here while the
     * phone is SEVERE or hotter, so it stops loading the CPU until it cools, then carries on. Export is not
     * paused (the exporter slows itself, see Thermal.exportPauseMs), nor are downloads.
     */
    private fun waitWhileHot(p: Pending) {
        if (!pausesWhenHot(p.kind) || !Thermal.isHot || cancelled) return
        if (Looper.myLooper() == Looper.getMainLooper()) return
        setPaused(p, true)
        try {
            while (Thermal.isHot && !cancelled) Thread.sleep(HOT_POLL_MS)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        }
        setPaused(p, false)
    }

    private fun setPaused(p: Pending, paused: Boolean) {
        val cur = _state.value
        val detail = if (paused) HOT_TEXT else ""
        if (cur is JobState.Running && cur.id == p.id) _state.value = cur.copy(detail = detail)
        lastNotifyMs = System.currentTimeMillis()
        getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, notification(p, lastProgress, if (paused) HOT_TEXT else null))
    }

    private fun onProgress(p: Pending, f: Float) {
        val cur = _state.value
        val clamped = f.coerceIn(0f, 1f)
        lastProgress = clamped
        if (cur is JobState.Running && cur.id == p.id) _state.value = cur.copy(progress = clamped)
        val pct = (clamped * 100).roundToInt()
        val now = System.currentTimeMillis()
        if (pct != lastNotified && now - lastNotifyMs > 400) {
            lastNotified = pct
            lastNotifyMs = now
            val text = if (p.kind == KIND_EXPORT && Thermal.isHot) "${pct} % · slowed, phone is hot" else null
            getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, notification(p, clamped, text))
        }
    }

    private fun openApp(): PendingIntent = PendingIntent.getActivity(
        this, 0, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    private fun notification(p: Pending, f: Float, text: String? = null): Notification {
        val cancel = PendingIntent.getService(
            this, 1, Intent(this, JobService::class.java).setAction(ACTION_CANCEL),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return NotificationCompat.Builder(this, VideoTbdApp.JOBS_CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(p.title)
            .setContentText(text ?: "${(f * 100).roundToInt()} %")
            .setProgress(1000, (f * 1000).roundToInt(), f <= 0f)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openApp())
            .addAction(0, "Cancel", cancel)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .build()
    }

    private fun finishNotification(p: Pending, s: JobState) {
        val text = when (s) {
            is JobState.Done -> "Finished"
            is JobState.Failed -> "Failed: ${s.error}"
            is JobState.Cancelled -> return
            is JobState.Running -> return
        }
        val n = NotificationCompat.Builder(this, VideoTbdApp.DONE_CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(p.title)
            .setContentText(text)
            .setAutoCancel(true)
            .setContentIntent(openApp())
            .build()
        try {
            getSystemService(NotificationManager::class.java).notify(DONE_ID, n)
        } catch (_: SecurityException) {
        }
    }

    companion object {
        private const val ACTION_CANCEL = "com.videotbd.app.CANCEL_JOB"
        private const val NOTIFICATION_ID = 41
        private const val DONE_ID = 42
        private const val HOT_POLL_MS = 2_000L
        const val HOT_TEXT = "Paused — phone is hot"
        private const val KIND_EXPORT = "export"

        /** Jobs that pause on a hot phone: the on-device AI work. Export only slows; downloads carry on. */
        fun pausesWhenHot(kind: String): Boolean = kind != KIND_EXPORT && kind != "model" && kind != "voice"
        private var pending: Pending? = null
        private val _state = MutableStateFlow<JobState?>(null)
        val state: StateFlow<JobState?> = _state

        val busy: Boolean get() = _state.value is JobState.Running || pending != null

        /**
         * Starts [block] in the foreground service. [kind] tags the job so screens find their own result.
         * Returns the job id, or null when another job is running.
         */
        fun start(context: Context, title: String, kind: String, block: suspend (Progress) -> Any?): String? {
            synchronized(this) {
                if (busy) return null
                val id = java.util.UUID.randomUUID().toString()
                pending = Pending(id, title, kind, block)
                _state.value = JobState.Running(id, title, kind, 0f)
                ContextCompat.startForegroundService(context, Intent(context, JobService::class.java))
                return id
            }
        }

        fun cancel(context: Context) {
            synchronized(this) {
                val p = pending
                if (p != null) {
                    pending = null
                    _state.value = JobState.Cancelled(p.id, p.title, p.kind)
                    return
                }
            }
            context.startService(Intent(context, JobService::class.java).setAction(ACTION_CANCEL))
        }

        /** Clears a finished job's state once the UI has shown it. */
        fun consume(id: String) {
            val s = _state.value
            if (s != null && s.id == id && s !is JobState.Running) _state.value = null
        }
    }
}
