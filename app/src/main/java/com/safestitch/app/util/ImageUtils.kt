package com.safestitch.app.util

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import androidx.exifinterface.media.ExifInterface
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import kotlin.math.max

object ImageUtils {
    /** Stored photos: longest side and JPEG quality (about 200–400 KB each instead of 3–6 MB from the camera). */
    const val STORED_MAX_DIMENSION = 1600
    const val STORED_JPEG_QUALITY = 80

    /**
     * Shrinks a photo straight from the camera to at most [maxDimension] px on its longest side as an upright
     * JPEG of [quality], so photos, PDF reports and uploads stay small. Returns true when the file was replaced;
     * on any problem the original photo is kept as it is.
     */
    fun compressForStorage(file: File, maxDimension: Int = STORED_MAX_DIMENSION, quality: Int = STORED_JPEG_QUALITY): Boolean {
        val bitmap = decodeSampled(file, maxDimension) ?: return false
        val temp = File(file.parentFile, file.name + ".tmp")
        return try {
            val written = FileOutputStream(temp).use { out -> bitmap.compress(Bitmap.CompressFormat.JPEG, quality, out) }
            // Replace only with a smaller, valid file (the rotation is now baked into the pixels).
            written && temp.length() in 1 until file.length() && temp.renameTo(file)
        } catch (_: IOException) {
            false
        } finally {
            bitmap.recycle()
            temp.delete()
        }
    }

    /** Decodes [file] with its longest edge at most [maxDimension] pixels, upright according to EXIF. */
    fun decodeSampled(file: File, maxDimension: Int): Bitmap? {
        if (!file.isFile) return null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (max(bounds.outWidth, bounds.outHeight) / (sample * 2) >= maxDimension) sample *= 2
        val decoded = BitmapFactory.decodeFile(file.absolutePath, BitmapFactory.Options().apply { inSampleSize = sample })
            ?: return null
        val longest = max(decoded.width, decoded.height)
        val scale = if (longest > maxDimension) maxDimension.toFloat() / longest else 1f
        val rotation = exifRotation(file)
        if (scale == 1f && rotation == 0) return decoded
        val matrix = Matrix().apply {
            postScale(scale, scale)
            postRotate(rotation.toFloat())
        }
        val result = Bitmap.createBitmap(decoded, 0, 0, decoded.width, decoded.height, matrix, true)
        if (result !== decoded) decoded.recycle()
        return result
    }

    private fun exifRotation(file: File): Int = try {
        when (ExifInterface(file.absolutePath).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)) {
            ExifInterface.ORIENTATION_ROTATE_90 -> 90
            ExifInterface.ORIENTATION_ROTATE_180 -> 180
            ExifInterface.ORIENTATION_ROTATE_270 -> 270
            else -> 0
        }
    } catch (_: IOException) {
        0
    }
}
