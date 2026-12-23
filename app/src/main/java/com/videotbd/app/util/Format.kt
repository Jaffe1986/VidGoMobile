package com.videotbd.app.util

import java.text.DateFormat
import java.util.Calendar
import java.util.Date
import kotlin.math.abs
import kotlin.math.roundToLong

/** "00:12.3" (or "1:02:03.4" past an hour). */
fun formatTime(us: Long): String {
    val tenths = (us.coerceAtLeast(0) / 100_000.0).toLong()
    val t = tenths % 10
    val s = tenths / 10 % 60
    val m = tenths / 600 % 60
    val h = tenths / 36_000
    return if (h > 0) "%d:%02d:%02d.%d".format(h, m, s, t) else "%02d:%02d.%d".format(m, s, t)
}

/** "0:05", "1:20", "1:02:03" */
fun formatDuration(us: Long): String {
    val sec = (us / 1_000_000.0).roundToLong()
    val h = sec / 3600
    return if (h > 0) "%d:%02d:%02d".format(h, sec / 60 % 60, sec % 60) else "%d:%02d".format(sec / 60, sec % 60)
}

/** "2.5s" for short spans. */
fun formatSeconds(us: Long, decimals: Int = 1): String = "%.${decimals}fs".format(us / 1_000_000.0)

fun formatDate(ms: Long): String {
    if (ms <= 0) return ""
    val now = Calendar.getInstance()
    val then = Calendar.getInstance().apply { timeInMillis = ms }
    val sameDay = now.get(Calendar.YEAR) == then.get(Calendar.YEAR) && now.get(Calendar.DAY_OF_YEAR) == then.get(Calendar.DAY_OF_YEAR)
    return if (sameDay) DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(ms))
    else DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(ms))
}

fun formatBytes(b: Long): String = when {
    b >= 1L shl 30 -> "%.1f GB".format(b / (1L shl 30).toDouble())
    b >= 1L shl 20 -> "%.0f MB".format(b / (1L shl 20).toDouble())
    b >= 1L shl 10 -> "%.0f KB".format(b / (1L shl 10).toDouble())
    else -> "$b B"
}

fun formatSpeed(s: Float): String = when {
    s >= 10f -> "%.0fx".format(s)
    abs(s - s.roundToLong()) < 0.01f -> "%.1fx".format(s)
    else -> "%.2fx".format(s).replace("0x", "x")
}
