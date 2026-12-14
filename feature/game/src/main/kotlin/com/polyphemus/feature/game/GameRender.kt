package com.polyphemus.feature.game

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import com.polyphemus.ui.game.GameTrack
import com.polyphemus.ui.game.PropSet
import com.polyphemus.ui.game.WorldMap
import com.polyphemus.ui.game.WorldPaint
import com.polyphemus.ui.game.appendGroundLine
import com.polyphemus.ui.game.drawWorldPaint
import com.polyphemus.ui.graph.ChalkPens
import kotlin.math.sin

/** Matches GlucoseGraph's, so the curve is identical in either mode. */
private const val TRACE_W = 2.2f
private val TRACE_STROKE = Stroke(width = TRACE_W, cap = StrokeCap.Round)

/** Order is load-bearing, :ui:game's contract: paint under ground buried, above reads as sky. */
fun DrawScope.drawGameWorld(
    track: GameTrack,
    paint: WorldPaint,
    skin: GameSkin,
    camLeft: Float,
    camWidth: Float,
    pxPerWorld: Float,
    floorPx: Float,
    groundPath: Path,
    paintPath: Path,
    chalk: ChalkPens,
    /** Vertical pixels per world metre; time and value scale independently of one another. */
    pxPerWorldY: Float = pxPerWorld,
    /** Scenery, both games; null draws the bare trace. [simS]: simulated seconds, held on hold. */
    props: PropSet? = null,
    propArt: PropArt? = null,
    simS: Float = 0f,
    /** Local hour of day at the camera's centre, for sun, moon and stars; NaN skips them. */
    hour: Float = Float.NaN,
    plotTop: Float = 0f,
    plotBottom: Float = 0f,
    /** Sky, hills and filled ground; null draws the bare trace over whatever is behind. */
    scene: SceneArt? = null,
    /** False where the game plants its own flag at the end, as Golf does at the cup. */
    finishFlag: Boolean = true,
) {
    skin.at(hour)
    if (scene != null) {
        drawBackdrop(scene, skin, camLeft, camWidth * pxPerWorld, plotTop, plotBottom, hour, simS)
    }
    if (props != null && propArt != null) {
        drawSkyProps(props, propArt, skin, track.length, camLeft, camWidth, pxPerWorld, pxPerWorldY, floorPx, simS)
        // Before the ground: a stand's foot is buried by the fill, so it never floats on a slope.
        drawGroundProps(props, propArt, skin, camLeft, camWidth, pxPerWorld, pxPerWorldY, floorPx, simS)
    }
    if (scene != null) {
        drawGround(scene, skin, track, camLeft, camWidth, pxPerWorld, pxPerWorldY, floorPx, plotBottom)
    }
    // Over the ground: a stroke the user drew below the trace must not vanish into it.
    drawWorldPaint(paint, camLeft, camWidth, pxPerWorld, floorPx, paintPath, chalk, pxPerWorldY)

    // The BG trace is the ground's top edge, in its own light and weight.
    track.appendGroundLine(groundPath, camLeft, camWidth, pxPerWorld, floorPx, pxPerWorldY)
    drawPath(groundPath, skin.trace, style = TRACE_STROKE)

    if (props != null && propArt != null) {
        drawSigns(props, propArt, skin, camLeft, camWidth, pxPerWorld, pxPerWorldY, floorPx)
    }
    val dp = scene?.dpPx ?: 1f
    drawEndPost(0f, false, skin, camLeft, camWidth, pxPerWorld, pxPerWorldY, floorPx, track, dp, simS)
    if (finishFlag) {
        drawEndPost(track.length, true, skin, camLeft, camWidth, pxPerWorld, pxPerWorldY, floorPx, track, dp, simS)
    }
}

/** Local hour of the day, [0, 24), at a world x; sun and moon ride the camera's centre. */
internal fun hourAt(map: WorldMap, tzOffsetMin: Int, worldX: Float): Float {
    if (!worldX.isFinite()) return Float.NaN
    val ms = map.tsMsAt(worldX) + tzOffsetMin * 60_000L
    return ((ms % DAY_MS + DAY_MS) % DAY_MS) / 3_600_000f
}

private const val DAY_MS = 86_400_000L

/** The start line is a bare post; the present moment flies a chequered flag. Sized in dp. */
private fun DrawScope.drawEndPost(
    worldX: Float,
    flag: Boolean,
    skin: GameSkin,
    camLeft: Float,
    camWidth: Float,
    pxX: Float,
    pxY: Float,
    floorPx: Float,
    track: GameTrack,
    dp: Float,
    tS: Float,
) {
    val reach = FLAG_W_DP * dp / pxX.coerceAtLeast(1e-3f)
    if (worldX < camLeft - reach || worldX > camLeft + camWidth + reach) return
    val ground = track.groundAt(worldX)
    if (!ground.isFinite()) return
    val sx = (worldX - camLeft) * pxX
    val baseY = floorPx - ground * pxY
    val top = baseY - POST_H_DP * dp
    drawLine(skin.marker, Offset(sx, baseY), Offset(sx, top), 2f * dp, StrokeCap.Round)
    drawCircle(if (flag) skin.finish else skin.marker, 2.2f * dp, Offset(sx, top))
    if (!flag) return
    val cw = FLAG_W_DP * dp / FLAG_COLS
    val ch = FLAG_H_DP * dp / FLAG_ROWS
    for (c in 0 until FLAG_COLS) {
        // Each column rides the same wave a beat behind the one nearer the pole.
        val wave = sin(tS * 5f - c * 0.9f) * 1.4f * dp * (c + 1) / FLAG_COLS
        for (r in 0 until FLAG_ROWS) {
            drawRect(
                if ((c + r) % 2 == 0) skin.flagLight else skin.figure,
                Offset(sx - (c + 1) * cw, top + 2f * dp + r * ch + wave),
                androidx.compose.ui.geometry.Size(cw + 0.5f, ch + 0.5f),
            )
        }
    }
}

private const val POST_H_DP = 34f
private const val FLAG_W_DP = 20f
private const val FLAG_H_DP = 12f
private const val FLAG_COLS = 5
private const val FLAG_ROWS = 3
