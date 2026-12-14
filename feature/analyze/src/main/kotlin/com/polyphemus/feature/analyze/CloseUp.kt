package com.polyphemus.feature.analyze

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.Matrix
import android.graphics.Rect
import androidx.annotation.StringRes
import kotlin.math.abs
import kotlin.math.roundToInt

/** Close-up framing: the stored shot is the centred crop, [cropW] x [cropH] of upright width. */
enum class Framing(
    @StringRes val prompt: Int,
    val cropW: Float,
    val cropH: Float,
    /** Guide oval, as fractions of the crop's width and height. */
    val ovalW: Float,
    val ovalH: Float,
) {
    EYE(R.string.analyze_guide_eye, 0.9f, 0.675f, 0.7f, 0.45f),
    LID(R.string.analyze_guide_lid, 0.9f, 0.675f, 0.75f, 0.6f),
    SKIN(R.string.analyze_guide_skin, 0.9f, 0.9f, 0.45f, 0.45f),
}

/** What holds the shutter, in the order it is asked for. */
internal enum class LiveIssue(@StringRes val prompt: Int) {
    DARK(R.string.analyze_issue_dark),
    GLARE(R.string.analyze_issue_glare),
    SHAKE(R.string.analyze_issue_shake),
    FOCUS(R.string.analyze_issue_focus),
}

/** Crop size as fractions of an upright 3:4 portrait frame's width and height. */
internal fun Framing.uprightFractions(): Pair<Float, Float> = cropW to cropH * 3f / 4f

/** Coarse block means of [luma], for frame-to-frame motion. */
internal fun blocks(luma: IntArray, w: Int, h: Int, bw: Int = 16, bh: Int = 12): IntArray {
    val out = IntArray(bw * bh)
    val n = IntArray(bw * bh)
    for (y in 0 until h) for (x in 0 until w) {
        val b = (y * bh / h) * bw + x * bw / w
        out[b] += luma[y * w + x]
        n[b]++
    }
    for (i in out.indices) if (n[i] > 0) out[i] /= n[i]
    return out
}

/** The first issue of one analysis frame's crop region; [prev] is the last frame's [blocks]. */
internal fun frameIssue(luma: IntArray, w: Int, h: Int, prev: IntArray?, now: IntArray): LiveIssue? {
    var sum = 0L
    var clipped = 0
    for (v in luma) {
        sum += v
        if (v >= CLIP_LUMA) clipped++
    }
    val motion = prev?.let { p -> p.indices.sumOf { abs(p[it] - now[it]) }.toDouble() / p.size } ?: 0.0
    return when {
        sum.toDouble() / luma.size < MIN_LUMA -> LiveIssue.DARK
        clipped.toDouble() / luma.size > MAX_CLIPPED -> LiveIssue.GLARE
        motion > MAX_MOTION -> LiveIssue.SHAKE
        laplacianVariance(luma, w, h) < LIVE_SHARP_MIN -> LiveIssue.FOCUS
        else -> null
    }
}

/** An issue is raised after [FRAMES] bad frames in a row and cleared after [FRAMES] clean ones. */
internal class IssueGate {
    var shown: LiveIssue? = null
        private set
    private var run = 0
    private var last: LiveIssue? = null

    fun update(seen: LiveIssue?): LiveIssue? {
        run = if (seen == last) run + 1 else 1
        last = seen
        if (seen != shown && run >= FRAMES) shown = seen
        return shown
    }

    companion object {
        const val FRAMES = 3
    }
}

/** The centred [framing] crop of [shot], upright; null when it cannot be decoded. */
internal fun cropShot(shot: CameraShot, framing: Framing): CameraShot? {
    val sideways = shot.rotation % 180 != 0
    val (fu, fv) = framing.uprightFractions()
    val fx = if (sideways) fv else fu
    val fy = if (sideways) fu else fv
    fun rect(w: Int, h: Int): Rect {
        val cw = (w * fx).roundToInt()
        val ch = (h * fy).roundToInt()
        return Rect((w - cw) / 2, (h - ch) / 2, (w - cw) / 2 + cw, (h - ch) / 2 + ch)
    }
    val cut = shot.bitmap?.let { b ->
        val r = rect(b.width, b.height)
        Bitmap.createBitmap(b, r.left, r.top, r.width(), r.height())
    } ?: shot.jpeg?.let { bytes ->
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        BitmapRegionDecoder.newInstance(bytes, 0, bytes.size).let { dec ->
            try {
                dec.decodeRegion(rect(bounds.outWidth, bounds.outHeight), null)
            } finally {
                dec.recycle()
            }
        }
    } ?: return null
    if (shot.rotation == 0) return CameraShot(null, cut, 0)
    val up = Bitmap.createBitmap(cut, 0, 0, cut.width, cut.height, Matrix().apply { postRotate(shot.rotation.toFloat()) }, true)
    if (up !== cut) cut.recycle()
    return CameraShot(null, up, 0)
}

private const val MIN_LUMA = 50.0
private const val CLIP_LUMA = 250
private const val MAX_CLIPPED = 0.03
private const val MAX_MOTION = 6.0

/** Lenient on purpose: the post-capture check at [SHARP_MIN] is the strict one. */
private const val LIVE_SHARP_MIN = 15.0
