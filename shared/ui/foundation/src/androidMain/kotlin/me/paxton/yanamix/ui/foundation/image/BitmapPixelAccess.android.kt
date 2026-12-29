package me.paxton.yanamix.ui.foundation.image

import android.graphics.Bitmap
import android.os.Build

// Coil owns the input. Only a temporary CPU copy and our own downscaled image may be recycled.
internal inline fun <T> Bitmap.withReadablePixels(read: (Bitmap) -> T): T? {
    val readable = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && config == Bitmap.Config.HARDWARE) {
        copy(Bitmap.Config.ARGB_8888, false) ?: return null
    } else this
    try {
        return read(readable)
    } finally {
        if (readable !== this) readable.recycle()
    }
}

// Preserve the original 256 px sampling grid for the two background analyzers.
private const val MaxSampleDimension = 256

internal fun Bitmap.samplePixels(topFraction: Float = 1f): IntArray? = withReadablePixels { source ->
    val longest = maxOf(source.width, source.height)
    val scaled = if (longest <= MaxSampleDimension) source else {
        val ratio = MaxSampleDimension.toFloat() / longest
        Bitmap.createScaledBitmap(
            source,
            (source.width * ratio).toInt().coerceAtLeast(1),
            (source.height * ratio).toInt().coerceAtLeast(1),
            true,
        )
    }
    try {
        val height = (scaled.height * topFraction.coerceIn(0f, 1f)).toInt().coerceAtLeast(1)
        IntArray(scaled.width * height).also {
            scaled.getPixels(it, 0, scaled.width, 0, 0, scaled.width, height)
        }
    } finally {
        if (scaled !== source) scaled.recycle()
    }
}
