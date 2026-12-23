package com.videotbd.engine

import android.content.Context
import android.os.PowerManager
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * The phone's thermal state (PowerManager.currentThermalStatus, kept current by a listener), and how hard the
 * editor should back off: AI jobs pause while [isHot], export slows down by [exportPauseMs] per frame and the
 * preview renders smaller. Call [init] once with any context (it keeps the application context); before
 * that the status reads THERMAL_STATUS_NONE.
 */
object Thermal {
    private val _status = MutableStateFlow(PowerManager.THERMAL_STATUS_NONE)
    @Volatile private var initialized = false
    @Volatile private var listener: PowerManager.OnThermalStatusChangedListener? = null

    /** Pins the status (tests); null = the real one. */
    @Volatile var override: Int? = null

    /** Registers the listener (once) and reads the current status. Returns this, so `Thermal.init(ctx).exportPauseMs()` reads well. */
    fun init(context: Context): Thermal {
        if (initialized) return this
        synchronized(this) {
            if (initialized) return this
            val pm = context.applicationContext.getSystemService(PowerManager::class.java)
            if (pm != null) {
                try {
                    _status.value = pm.currentThermalStatus
                    val l = PowerManager.OnThermalStatusChangedListener { s ->
                        if (s != _status.value) Log.i(TAG, "thermal status ${name(_status.value)} -> ${name(s)}")
                        _status.value = s
                    }
                    pm.addThermalStatusListener(context.applicationContext.mainExecutor, l)
                    listener = l
                } catch (t: Throwable) {
                    Log.w(TAG, "thermal status unavailable: $t")
                }
            }
            initialized = true
        }
        return this
    }

    /** PowerManager.THERMAL_STATUS_* (NONE 0 … SHUTDOWN 6). */
    val status: Int get() = override ?: _status.value

    /** Status changes (the real status; [override] is not reflected here). */
    val statusFlow: StateFlow<Int> = _status

    /** SEVERE or worse: AI work pauses and the preview renders smaller. */
    val isHot: Boolean get() = status >= PowerManager.THERMAL_STATUS_SEVERE

    /** Milliseconds the exporter should sleep after each encoded frame at the current status. */
    fun exportPauseMs(): Long = exportPauseMs(status)

    /** The pause for a given status: 0 up to MODERATE, 20 ms at SEVERE, 80 ms at CRITICAL, 200 ms at EMERGENCY or SHUTDOWN. */
    fun exportPauseMs(status: Int): Long = when {
        status >= PowerManager.THERMAL_STATUS_EMERGENCY -> 200L
        status >= PowerManager.THERMAL_STATUS_CRITICAL -> 80L
        status >= PowerManager.THERMAL_STATUS_SEVERE -> 20L
        else -> 0L
    }

    fun name(status: Int): String = when (status) {
        PowerManager.THERMAL_STATUS_NONE -> "NONE"
        PowerManager.THERMAL_STATUS_LIGHT -> "LIGHT"
        PowerManager.THERMAL_STATUS_MODERATE -> "MODERATE"
        PowerManager.THERMAL_STATUS_SEVERE -> "SEVERE"
        PowerManager.THERMAL_STATUS_CRITICAL -> "CRITICAL"
        PowerManager.THERMAL_STATUS_EMERGENCY -> "EMERGENCY"
        PowerManager.THERMAL_STATUS_SHUTDOWN -> "SHUTDOWN"
        else -> "UNKNOWN($status)"
    }

    private const val TAG = "Thermal"
}
