package com.polyphemus.core.design

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.polyphemus.core.model.TwinVital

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

/** At least the height from list item [key]'s top to the viewport's bottom; for a list item. */
@Composable
fun Modifier.fillRestOf(list: LazyListState, key: Any): Modifier {
    val density = LocalDensity.current
    val rest by remember(list, key) {
        derivedStateOf {
            val info = list.layoutInfo
            val item = info.visibleItemsInfo.firstOrNull { it.key == key } ?: return@derivedStateOf 0
            (info.viewportEndOffset - info.afterContentPadding - item.offset).coerceAtLeast(0)
        }
    }
    return heightIn(min = with(density) { rest.toDp() })
}

class EmptyAction(val label: String, val onClick: () -> Unit, val enabled: Boolean = true)

fun emptyActions(vararg pairs: Pair<String, (() -> Unit)?>): List<EmptyAction> =
    pairs.mapNotNull { (label, onClick) -> onClick?.let { EmptyAction(label, it) } }

/** Fills [modifier]'s bounds and centres glyph, text and [actions] in them, both axes. */
@Composable
fun EmptyState(
    glyph: ImageVector,
    text: String,
    modifier: Modifier = Modifier,
    actions: List<EmptyAction> = emptyList(),
    glyphSize: Dp = 72.dp,
    /** Sits between [text] and [actions], e.g. the choice an action acts on. */
    content: (@Composable () -> Unit)? = null,
) {
    val cs = MaterialTheme.colorScheme
    Column(
        modifier.fillMaxSize().padding(16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically),
    ) {
        Icon(glyph, contentDescription = null, tint = cs.primary.copy(alpha = 0.5f), modifier = Modifier.size(glyphSize))
        Text(
            text,
            style = MaterialTheme.typography.bodyMedium,
            color = cs.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        content?.invoke()
        if (actions.isNotEmpty()) {
            val haptics = rememberPolyphemusHaptics()
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                actions.forEach { a ->
                    Button(onClick = { haptics.perform(HapticEvent.Tap); a.onClick() }, enabled = a.enabled) {
                        Text(a.label)
                    }
                }
            }
        }
    }
}
