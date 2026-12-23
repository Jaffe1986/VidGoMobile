package com.videotbd.app.media

import android.content.Context
import android.graphics.BitmapFactory
import android.media.ExifInterface
import android.net.Uri
import android.provider.OpenableColumns
import com.videotbd.core.MediaItem
import com.videotbd.core.MediaKind
import com.videotbd.engine.MediaProbe

/**
 * [MediaProbe] plus a fallback for still images. The engine's image probe returns null for every image (the
 * bounds-only decode returns a null bitmap, which it treats as failure), so photos and stickers would never
 * import; this reads the size and EXIF rotation itself when that happens.
 */
object Probe {
    fun probe(context: Context, uri: Uri): MediaItem? = MediaProbe.probe(context, uri) ?: image(context, uri)

    private fun image(context: Context, uri: Uri): MediaItem? {
        val cr = context.contentResolver
        val type = cr.getType(uri).orEmpty()
        if (type.isNotEmpty() && !type.startsWith("image/")) return null
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        cr.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, o) }
        if (o.outWidth <= 0 || o.outHeight <= 0) return null
        val rotation = try {
            cr.openInputStream(uri)?.use {
                when (ExifInterface(it).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)) {
                    ExifInterface.ORIENTATION_ROTATE_90, ExifInterface.ORIENTATION_TRANSPOSE -> 90
                    ExifInterface.ORIENTATION_ROTATE_180, ExifInterface.ORIENTATION_FLIP_VERTICAL -> 180
                    ExifInterface.ORIENTATION_ROTATE_270, ExifInterface.ORIENTATION_TRANSVERSE -> 270
                    else -> 0
                }
            } ?: 0
        } catch (_: Exception) {
            0
        }
        val name = try {
            cr.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
        } catch (_: Exception) {
            null
        } ?: uri.lastPathSegment.orEmpty()
        return MediaItem(uri = uri.toString(), name = name, kind = MediaKind.IMAGE, width = o.outWidth, height = o.outHeight, rotation = rotation)
    }
}
