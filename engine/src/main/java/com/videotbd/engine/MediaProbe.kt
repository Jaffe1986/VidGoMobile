package com.videotbd.engine

import android.content.Context
import android.graphics.BitmapFactory
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.OpenableColumns
import com.videotbd.core.MediaItem
import com.videotbd.core.MediaKind

/** Reads what the editor needs to know about a picked file. */
object MediaProbe {
    fun probe(context: Context, uri: Uri): MediaItem? {
        val type = context.contentResolver.getType(uri) ?: ""
        val name = displayName(context, uri)
        return when {
            type.startsWith("image/") -> probeImage(context, uri, name)
            type.startsWith("audio/") -> probeAv(context, uri, name, MediaKind.AUDIO)
            else -> probeAv(context, uri, name, MediaKind.VIDEO) ?: probeImage(context, uri, name)
        }
    }

    private fun displayName(context: Context, uri: Uri): String = try {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        } ?: uri.lastPathSegment.orEmpty()
    } catch (_: Exception) {
        uri.lastPathSegment.orEmpty()
    }

    private fun probeImage(context: Context, uri: Uri, name: String): MediaItem? {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        // A bounds-only decode returns null by design: the size comes back in [o].
        val stream = context.contentResolver.openInputStream(uri) ?: return null
        stream.use { BitmapFactory.decodeStream(it, null, o) }
        if (o.outWidth <= 0) return null
        val rotation = try {
            context.contentResolver.openInputStream(uri)?.use { androidx.exifinterface.media.ExifInterface(it).rotationDegrees } ?: 0
        } catch (_: Exception) {
            0
        }
        return MediaItem(uri = uri.toString(), name = name, kind = MediaKind.IMAGE, width = o.outWidth, height = o.outHeight, rotation = rotation)
    }

    private fun probeAv(context: Context, uri: Uri, name: String, kind: MediaKind): MediaItem? {
        val r = MediaMetadataRetriever()
        try {
            r.setDataSource(context, uri)
            val hasVideo = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_VIDEO) == "yes"
            val hasAudio = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO) == "yes"
            if (kind == MediaKind.VIDEO && !hasVideo) return if (hasAudio) probeAv(context, uri, name, MediaKind.AUDIO) else null
            if (kind == MediaKind.AUDIO && !hasAudio) return null
            val durationMs = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0
            val w = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
            val h = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
            val rot = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
            val transfer = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_COLOR_TRANSFER)?.toIntOrNull()
            val hdr = when (transfer) {
                MediaFormat.COLOR_TRANSFER_HLG -> "hlg"
                MediaFormat.COLOR_TRANSFER_ST2084 -> "pq"
                else -> ""
            }
            val fps = if (hasVideo) frameRate(context, uri) else 0.0
            return MediaItem(
                uri = uri.toString(), name = name, kind = kind, durationUs = durationMs * 1000,
                width = if (kind == MediaKind.VIDEO) w else 0, height = if (kind == MediaKind.VIDEO) h else 0,
                rotation = rot, frameRate = fps, hasAudio = hasAudio, hdr = hdr,
            )
        } catch (_: Exception) {
            return null
        } finally {
            r.release()
        }
    }

    private fun frameRate(context: Context, uri: Uri): Double {
        val ex = MediaExtractor()
        return try {
            ex.setDataSource(context, uri, null)
            (0 until ex.trackCount).map { ex.getTrackFormat(it) }.firstOrNull { it.getString(MediaFormat.KEY_MIME)?.startsWith("video/") == true }
                ?.let { if (it.containsKey(MediaFormat.KEY_FRAME_RATE)) it.getNumber(MediaFormat.KEY_FRAME_RATE)?.toDouble() else null } ?: 30.0
        } catch (_: Exception) {
            30.0
        } finally {
            ex.release()
        }
    }
}
