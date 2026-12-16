package com.polyphemus.feature.workspace

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.unit.dp

/** The dock's icons, stroked like the rest of the app and tinted by the caller. */
internal object Glyphs {
    val Mic = icon("M12,3 A3,3 0 0 1 15,6 V11 A3,3 0 0 1 9,11 V6 A3,3 0 0 1 12,3 Z M5.5,11 A6.5,6.5 0 0 0 18.5,11 M12,17.5 V21 M8.5,21 H15.5")
    val Camera = icon("M3,8 H7.5 L9,5.5 H15 L16.5,8 H21 V19 H3 Z M12,10 A3.4,3.4 0 1 1 11.99,10 Z")
    val Keyboard = icon("M3,6 H21 V18 H3 Z M6.5,9.5 H7 M10,9.5 H10.5 M13.5,9.5 H14 M17,9.5 H17.5 M8,14.5 H16")
    val Send = icon("M4,12 L20,4.5 L15.5,20 L11.5,13.5 Z M11.5,13.5 L20,4.5")
    val Stop = icon("M6.5,6.5 H17.5 V17.5 H6.5 Z")
    val History = icon("M4,12 A8,8 0 1 0 6.4,6.3 M4,4.5 V8.5 H8 M12,7.5 V12 L15,14")
    val Centre = icon("M4,9 V4 H9 M15,4 H20 V9 M20,15 V20 H15 M9,20 H4 V15 M12,10.5 A1.5,1.5 0 1 1 11.99,10.5 Z")
    val Broom = icon("M5,7 H19 M9.5,7 V4.5 H14.5 V7 M7,7 L8,20 H16 L17,7 M10.5,10.5 V16.5 M13.5,10.5 V16.5")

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
