package com.videotbd.engine.video

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.net.Uri
import com.videotbd.core.MediaItem
import com.videotbd.engine.gl.Gl

/** A still picture as a texture, upright (EXIF rotation applied) and no larger than needed. */
class ImageSource(context: Context, media: MediaItem, maxSide: Int) {
    val texture: Int
    val width: Int
    val height: Int

    init {
        val uri = Uri.parse(media.uri)
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= maxSide) sample *= 2
        var bmp = context.contentResolver.openInputStream(uri)!!.use {
            BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample; inPreferredConfig = Bitmap.Config.ARGB_8888 })
        } ?: Bitmap.createBitmap(2, 2, Bitmap.Config.ARGB_8888)
        if (media.rotation != 0) {
            val m = Matrix().apply { postRotate(media.rotation.toFloat()) }
            bmp = Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, m, true)
        }
        width = bmp.width
        height = bmp.height
        texture = Gl.textureFrom(bmp)
        bmp.recycle()
    }

    fun release() = Gl.deleteTexture(texture)
}
