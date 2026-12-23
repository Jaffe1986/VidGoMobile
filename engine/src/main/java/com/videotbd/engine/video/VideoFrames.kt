package com.videotbd.engine.video

import com.videotbd.core.MediaItem

/** A source of decoded video frames on the GL thread: forward ([VideoSource]) or reverse ([ReverseVideoSource]). */
interface VideoFrames {
    val media: MediaItem
    /** Presentation time of the frame shown now, or -1 before the first. */
    val currentPtsUs: Long
    /** True when the decoder tone-maps HDR itself. */
    val decoderToneMaps: Boolean
    /** Shows the frame at a source time; true if the shown frame changed. */
    fun frameAt(targetUs: Long): Boolean
    fun release()
}
