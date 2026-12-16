package com.polyphemus.inference

/** Steps from a window's first context step: the horizon and the whole window. */
internal class LoraSpanShape(
    val ctxSteps: Int,
    val spanOff: Int,
    val spanLen: Int,
    val winLen: Int,
)

/** The window ends in a lookahead read for its doses alone; null when nothing is forecast. */
internal fun loraSpanShape(ctxPatches: Int, patchSize: Int, predSteps: Int, lookaheadPatches: Int): LoraSpanShape? {
    if (predSteps <= 0) return null
    val ctxSteps = ctxPatches * patchSize
    return LoraSpanShape(ctxSteps, ctxSteps, predSteps, ctxSteps + predSteps + lookaheadPatches * patchSize)
}

/** [hours] of context in patches, within the model's own range. */
internal fun loraContextPatches(hours: Int, patchSize: Int, minPatches: Int, maxPatches: Int): Int =
    (hours * 12 / patchSize).coerceIn(minPatches, maxOf(minPatches, maxPatches))

/** [minutes] between grid windows, in steps, at least one. */
internal fun loraStrideSteps(minutes: Int): Int = (minutes / 5).coerceAtLeast(1)

/** A horizon is fit for training when every step is measured and its events are wanted. */
internal fun horizonAdmissible(onsets: Int, measured: Int, spanLen: Int, events: Boolean): Boolean =
    measured == spanLen && (events || onsets == 0)

/** Onsets chained while each is ≤ [mergeMs] after the last; each cluster as first..last ms. */
internal fun eventClusters(sortedOnsets: LongArray, mergeMs: Long): List<LongRange> {
    if (sortedOnsets.isEmpty()) return emptyList()
    val out = ArrayList<LongRange>()
    var first = sortedOnsets[0]
    var last = first
    for (i in 1 until sortedOnsets.size) {
        val t = sortedOnsets[i]
        if (t - last > mergeMs) {
            out.add(first..last)
            first = t
        }
        last = t
    }
    out.add(first..last)
    return out
}

/** The horizon opens on the step after the cluster's last onset. */
internal fun eventWindowStart(shape: LoraSpanShape, lastStep: Int): Int = lastStep + 1 - shape.spanOff

/** The step an event beside the horizon sits on, per [eventWindowStart]. */
internal fun boundaryStep(shape: LoraSpanShape, w: Int): Int = w + shape.spanOff - 1
