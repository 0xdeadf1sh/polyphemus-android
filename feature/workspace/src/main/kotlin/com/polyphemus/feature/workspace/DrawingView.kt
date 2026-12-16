package com.polyphemus.feature.workspace

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.print.PrintAttributes
import android.print.PrintManager
import android.text.format.DateFormat
import android.webkit.WebView
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.polyphemus.agent.Card
import com.polyphemus.agent.DrawLook
import com.polyphemus.agent.Drawn
import kotlinx.coroutines.launch

/** A report is tall: its card shows the beginning, and a tap opens the whole. */
private val CARD_MAX = 420.dp
private const val PAPER_WIDTH = 680

typealias Render = suspend (Card.Drawing, DrawLook, Int) -> Drawn

private fun Color.css() = "#%06x".format(toArgb() and 0xFFFFFF)

private fun look(cs: ColorScheme, h24: Boolean) = DrawLook(
    dark = cs.surface.luminance() < 0.5f, surface = cs.surface.css(), raised = cs.surfaceVariant.css(), ink = cs.onSurface.css(),
    muted = cs.onSurfaceVariant.css(), grid = cs.outline.css(), accent = cs.primary.css(), h24 = h24,
)

@Composable
private fun rememberDrawn(d: Card.Drawing, width: Int, render: Render) = run {
    val context = LocalContext.current
    val look = look(MaterialTheme.colorScheme, DateFormat.is24HourFormat(context))
    produceState<Drawn?>(null, d, look, width) { value = render(d, look, width) }
}

/** In the conversation: still, so it scrolls with the page. */
@Composable
internal fun DrawingBody(d: Card.Drawing, render: Render, onOpen: () -> Unit) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val drawn by rememberDrawn(d, maxWidth.value.toInt(), render)
        val now = drawn
        val label = stringResource(R.string.ws_drawing_open, d.title)
        when {
            now == null -> Spacer(Modifier.height(200.dp))
            now.error != null -> Text(stringResource(R.string.ws_drawing_failed), color = MaterialTheme.colorScheme.onSurfaceVariant)
            else -> Box(Modifier.fillMaxWidth().height(now.height.dp.coerceAtMost(CARD_MAX)).clipToBounds()) {
                Page(now, Modifier.fillMaxWidth().height(now.height.dp), zoom = false)
                Box(Modifier.fillMaxSize().semantics { contentDescription = label }.clickable(onClickLabel = label, onClick = onOpen))
            }
        }
    }
}

/** The whole drawing: it scrolls, zooms and prints. */
@Composable
internal fun DrawingDialog(d: Card.Drawing, render: Render, onDismiss: () -> Unit, onAsk: (Subject) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val footer = stringResource(if (d.byApp) R.string.ws_drawing_footer_app else R.string.ws_drawing_footer)
    Dialog(onDismiss, DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        Surface(Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxSize().safeDrawingPadding()) {
                Text(d.title, Modifier.padding(16.dp), style = MaterialTheme.typography.titleMedium)
                BoxWithConstraints(Modifier.fillMaxWidth().weight(1f).padding(horizontal = 16.dp)) {
                    val drawn by rememberDrawn(d, maxWidth.value.toInt(), render)
                    drawn?.let { now ->
                        if (now.error == null) Page(now, Modifier.fillMaxSize(), zoom = true, footer = footer)
                        else Text(stringResource(R.string.ws_drawing_failed))
                    }
                }
                Row(Modifier.fillMaxWidth().padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onClick = { onAsk(Subject(d.title, "About the drawing \"${d.title}\": ")) }) { Text(stringResource(R.string.ws_drawing_ask)) }
                    Spacer(Modifier.weight(1f))
                    TextButton(
                        onClick = {
                            scope.launch {
                                val paper = render(d, DrawLook.paper(DateFormat.is24HourFormat(context)), PAPER_WIDTH)
                                if (paper.error == null) context.activity()?.let { print(it, d.title.ifBlank { "Polyphemus" }, paper.page(footer)) }
                            }
                        },
                    ) { Text(stringResource(R.string.ws_drawing_pdf)) }
                    TextButton(onClick = onDismiss) { Text(stringResource(R.string.ws_close)) }
                }
            }
        }
    }
}

@Composable
private fun Page(drawn: Drawn, modifier: Modifier, zoom: Boolean, footer: String = "") {
    var dead by remember(drawn) { mutableStateOf(false) }
    if (dead) return Text(stringResource(R.string.ws_drawing_failed))
    val surface = MaterialTheme.colorScheme.surface.toArgb()
    key(drawn) {
        AndroidView(
            factory = { c ->
                WebView(c).apply {
                    shut(onGone = { dead = true })
                    setBackgroundColor(surface)
                    isVerticalScrollBarEnabled = zoom
                    settings.setSupportZoom(zoom)
                    settings.builtInZoomControls = zoom
                    settings.displayZoomControls = false
                    loadDataWithBaseURL(null, drawn.page(footer), "text/html", "utf-8", null)
                }
            },
            modifier = modifier,
            onRelease = { it.destroy() },
        )
    }
}

/** The page being printed; nothing else holds on to it until the print dialog has read it. */
private var printing: WebView? = null

/** Android's own dialog, where the user picks a PDF file or a printer. */
private fun print(activity: Activity, title: String, page: String) {
    printing?.destroy()
    val web = WebView(activity.applicationContext)
    printing = web
    web.shut(
        onGone = { if (printing === web) printing = null; web.destroy() },
        onLoaded = {
            activity.getSystemService(PrintManager::class.java)
                .print(title, web.createPrintDocumentAdapter(title), PrintAttributes.Builder().setMediaSize(PrintAttributes.MediaSize.ISO_A4).build())
        },
    )
    web.loadDataWithBaseURL(null, page, "text/html", "utf-8", null)
}

private tailrec fun Context.activity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.activity()
    else -> null
}
