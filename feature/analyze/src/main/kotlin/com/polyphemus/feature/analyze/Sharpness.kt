package com.polyphemus.feature.analyze

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import kotlin.math.max

/** Variance of the 4-neighbour Laplacian over [luma] (row-major, 0..255, [w] wide). */
internal fun laplacianVariance(luma: IntArray, w: Int, h: Int): Double {
    if (w < 3 || h < 3) return 0.0
    var sum = 0.0
    var sq = 0.0
    var n = 0
    for (y in 1 until h - 1) {
        for (x in 1 until w - 1) {
            val i = y * w + x
            val l = (luma[i - 1] + luma[i + 1] + luma[i - w] + luma[i + w] - 4 * luma[i]).toDouble()
            sum += l
            sq += l * l
            n++
        }
    }
    val mean = sum / n
    return sq / n - mean * mean
}

/** Below this, at [SHARP_SIDE] px, the centre of a shot is out of focus. */
internal const val SHARP_MIN = 30.0

private const val SHARP_SIDE = 1024

/** Sharpness of the centre half of [shot], measured with its long side near [SHARP_SIDE] px. */
internal fun sharpness(shot: CameraShot): Double? {
    val full = shot.bitmap ?: shot.jpeg?.let { bytes ->
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        var sample = 1
        while (max(bounds.outWidth, bounds.outHeight) / (sample * 2) >= SHARP_SIDE) sample *= 2
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
    } ?: return null
    val scale = SHARP_SIDE.toFloat() / max(full.width, full.height)
    val small = if (scale < 1f) {
        Bitmap.createScaledBitmap(full, (full.width * scale).toInt(), (full.height * scale).toInt(), true)
    } else {
        full
    }
    val w = small.width / 2
    val h = small.height / 2
    val px = IntArray(w * h)
    small.getPixels(px, 0, w, small.width / 4, small.height / 4, w, h)
    if (small !== full) small.recycle()
    if (full !== shot.bitmap) full.recycle()
    val luma = IntArray(px.size) { i ->
        val c = px[i]
        (299 * (c shr 16 and 0xFF) + 587 * (c shr 8 and 0xFF) + 114 * (c and 0xFF)) / 1000
    }
    return laplacianVariance(luma, w, h)
}
