package com.polyphemus.feature.workspace

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.unit.dp

/** The page's icons, stroked like the rest of the app and tinted by the caller. */
internal object Glyphs {
    val Mic = icon("M12,3 A3,3 0 0 1 15,6 V11 A3,3 0 0 1 9,11 V6 A3,3 0 0 1 12,3 Z M5.5,11 A6.5,6.5 0 0 0 18.5,11 M12,17.5 V21 M8.5,21 H15.5")
    val Camera = icon("M3,8 H7.5 L9,5.5 H15 L16.5,8 H21 V19 H3 Z M12,10 A3.4,3.4 0 1 1 11.99,10 Z")
    val Send = icon("M4,12 L20,4.5 L15.5,20 L11.5,13.5 Z M11.5,13.5 L20,4.5")
    val Stop = icon("M6.5,6.5 H17.5 V17.5 H6.5 Z")
    val Expand = icon("M4,9 V4 H9 M15,4 H20 V9 M20,15 V20 H15 M9,20 H4 V15")
    val Close = icon("M6,6 L18,18 M18,6 L6,18")
    val Chevron = icon("M9.5,6.5 L15,12 L9.5,17.5")
    val Edit =icon("M4.5,19.5 L5.5,15.5 L16,5 L19,8 L8.5,18.5 Z M14,7 L17,10")
    val Use = icon("M12,19 V6 M6.5,11.5 L12,6 L17.5,11.5")
    val More = icon("M12,5 V5.5 M12,11.75 V12.25 M12,18.5 V19")
    val Save = icon("M7,4 H17 V20 L12,15.5 L7,20 Z")
    val Saved = icon("M7,4 H17 V20 L12,15.5 L7,20 Z M9.5,9 L11.5,11 L15,7.5")

    private fun icon(path: String): ImageVector =
        ImageVector.Builder(defaultWidth = 24.dp, defaultHeight = 24.dp, viewportWidth = 24f, viewportHeight = 24f)
            .addPath(
                PathParser().parsePathString(path).toNodes(),
                stroke = SolidColor(Color.White),
                strokeLineWidth = 1.6f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ).build()
}
