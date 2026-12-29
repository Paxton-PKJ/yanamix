package me.paxton.yanamix.ui.foundation.image

import androidx.compose.ui.graphics.asComposeImageBitmap
import androidx.compose.ui.graphics.toAwtImage
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.ColorSpace
import org.jetbrains.skia.ColorType
import org.jetbrains.skia.ImageInfo
import java.awt.image.BufferedImage
import java.awt.image.DataBufferInt

/**
 * Read only the rows/pixels selected by the existing Java2D analysis downscale.
 * Full-size Compose -> AWT conversion allocates both byte[] and int[] for the whole bitmap.
 * Here BGRA/unpremultiplied/sRGB conversion is identical, but each readback is one selected row.
 * Java2D itself supplies the nearest-sample coordinates: Skia's nearest sampler differs at ties.
 * The final 1:1 draw retains Java2D SrcOver alpha rounding from the old scaled draw.
 * This changes analysis storage only, never Coil's cached bitmap or display sampling quality.
 */
internal fun Bitmap.toAnalysisImage(maxDimension: Int): BufferedImage {
    val longest = maxOf(width, height)
    if (longest <= maxDimension) return asComposeImageBitmap().toAwtImage()
    val ratio = maxDimension.toFloat() / longest
    val targetWidth = (width * ratio).toInt().coerceAtLeast(1)
    val targetHeight = (height * ratio).toInt().coerceAtLeast(1)
    val sourceX = sampleCoordinates(width, targetWidth, vertical = false)
    val sourceY = sampleCoordinates(height, targetHeight, vertical = true)
    val sampled = BufferedImage(targetWidth, targetHeight, BufferedImage.TYPE_INT_ARGB)
    val pixels = (sampled.raster.dataBuffer as DataBufferInt).data
    val rowInfo = ImageInfo(width, 1, ColorType.BGRA_8888, ColorAlphaType.UNPREMUL, ColorSpace.sRGB)
    for (y in sourceY.indices) {
        // Compose's original readPixels conversion also asserts non-null; preserve failure propagation.
        val row = readPixels(rowInfo, width * 4, 0, sourceY[y])!!
        for (x in sourceX.indices) {
            val offset = sourceX[x] * 4
            pixels[y * targetWidth + x] = (row[offset].toInt() and 255) or
                ((row[offset + 1].toInt() and 255) shl 8) or
                ((row[offset + 2].toInt() and 255) shl 16) or
                ((row[offset + 3].toInt() and 255) shl 24)
        }
    }
    val target = BufferedImage(targetWidth, targetHeight, BufferedImage.TYPE_INT_ARGB)
    val graphics = target.createGraphics()
    try {
        graphics.drawImage(sampled, 0, 0, null)
    } finally {
        graphics.dispose()
    }
    return target
}

private fun sampleCoordinates(sourceSize: Int, targetSize: Int, vertical: Boolean): IntArray {
    if (sourceSize == targetSize) return IntArray(targetSize) { it }
    val source = BufferedImage(if (vertical) 1 else sourceSize, if (vertical) sourceSize else 1,
        BufferedImage.TYPE_INT_ARGB)
    val target = BufferedImage(if (vertical) 1 else targetSize, if (vertical) targetSize else 1,
        BufferedImage.TYPE_INT_ARGB)
    val sourcePixels = (source.raster.dataBuffer as DataBufferInt).data
    val targetPixels = (target.raster.dataBuffer as DataBufferInt).data
    val coordinates = IntArray(targetSize)
    // RGB stores 24 index bits; a second pass preserves higher bits for larger dimensions.
    val shifts = if (sourceSize > 0x1000000) intArrayOf(0, 24) else intArrayOf(0)
    val graphics = target.createGraphics()
    try {
        for (shift in shifts) {
            for (index in sourcePixels.indices) sourcePixels[index] =
                0xff000000.toInt() or ((index ushr shift) and 0xffffff)
            graphics.drawImage(source, 0, 0, target.width, target.height, null)
            for (index in coordinates.indices) coordinates[index] = coordinates[index] or
                ((targetPixels[index] and 0xffffff) shl shift)
        }
    } finally {
        graphics.dispose()
    }
    return coordinates
}
