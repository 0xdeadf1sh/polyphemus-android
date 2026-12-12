package com.polyphemus.core.design

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.polyphemus.core.model.TwinVital

private const val BREATH_MS = 2600
private const val PING_MS = 2600

@Composable
fun rememberIconStyle(): IconStyle {
    val id = LocalPolyphemusSemantics.current.id
    return remember(id) { iconStyleForTheme(id) }
}

@Composable
fun rememberNavGlyph(route: String): ImageVector {
    val style = rememberIconStyle()
    return remember(route, style) { navIcon(route, style) }
}

@Composable
fun rememberHealthGlyph(): ImageVector {
    val style = rememberIconStyle()
    return remember(style) { vitalIcon(TwinVital.HEART_RATE, style) }
}

class EmptyAction(val label: String, val onClick: () -> Unit)

fun emptyActions(vararg pairs: Pair<String, (() -> Unit)?>): List<EmptyAction> =
    pairs.mapNotNull { (label, onClick) -> onClick?.let { EmptyAction(label, it) } }

/** Centred placeholder for an empty data area; [actions] open the screens that fill it. */
@Composable
fun EmptyState(
    glyph: ImageVector,
    text: String,
    modifier: Modifier = Modifier,
    actions: List<EmptyAction> = emptyList(),
    glyphSize: Dp = 56.dp,
) {
    val cs = MaterialTheme.colorScheme
    val breath: State<Float>
    val ping: State<Float>
    if (animationsOn()) {
        val t = rememberInfiniteTransition(label = "empty")
        breath = t.animateFloat(
            0f, 1f,
            infiniteRepeatable(tween(BREATH_MS, easing = FastOutSlowInEasing), RepeatMode.Reverse),
            label = "breath",
        )
        ping = t.animateFloat(0f, 1f, infiniteRepeatable(tween(PING_MS, easing = LinearEasing)), label = "ping")
    } else {
        breath = remember { mutableFloatStateOf(0.5f) }
        ping = remember { mutableFloatStateOf(-1f) }
    }
    val ring = cs.primary
    Column(
        modifier.fillMaxWidth().padding(vertical = 24.dp, horizontal = 16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(
            Modifier
                .size(glyphSize * 1.8f)
                // Read in draw/layer lambdas only: the loop invalidates draw, never composition.
                .drawBehind {
                    val p = ping.value
                    if (p < 0f) return@drawBehind
                    val r0 = glyphSize.toPx() * 0.55f
                    drawCircle(
                        color = ring.copy(alpha = 0.35f * (1f - p)),
                        radius = r0 + (size.minDimension / 2f - r0) * p,
                        style = Stroke(1.5.dp.toPx()),
                    )
                },
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                glyph,
                contentDescription = null,
                tint = cs.primary,
                modifier = Modifier
                    .size(glyphSize)
                    .graphicsLayer {
                        val b = breath.value
                        val s = 0.94f + 0.12f * b
                        scaleX = s
                        scaleY = s
                        alpha = 0.55f + 0.4f * b
                        translationY = (1f - 2f * b) * 3.dp.toPx()
                    },
            )
        }
        Text(
            text,
            style = MaterialTheme.typography.bodyMedium,
            color = cs.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        if (actions.isNotEmpty()) {
            val haptics = rememberPolyphemusHaptics()
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                actions.forEach { a ->
                    OutlinedButton(onClick = { haptics.perform(HapticEvent.Tap); a.onClick() }) { Text(a.label) }
                }
            }
        }
    }
}
