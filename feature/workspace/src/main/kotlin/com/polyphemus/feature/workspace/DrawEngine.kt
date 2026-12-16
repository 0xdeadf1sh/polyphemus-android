package com.polyphemus.feature.workspace

import android.annotation.SuppressLint
import android.content.Context
import android.view.View
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import com.polyphemus.agent.Card
import com.polyphemus.agent.DrawLook
import com.polyphemus.agent.Drawings
import com.polyphemus.agent.Drawn
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import timber.log.Timber

/** Runs the chart libraries on one hidden page that has no network, no files and no way back in. */
class DrawEngine(private val context: Context) {
    private data class Key(val drawing: Int, val look: DrawLook, val width: Int)

    private val lock = Mutex()
    private var page: WebView? = null
    private var gone = CompletableDeferred<Unit>()
    private val done = object : LinkedHashMap<Key, Drawn>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Key, Drawn>) = size > KEPT
    }

    /** [width] in dp. Never throws for a drawing that cannot be made: [Drawn.error] says why. */
    suspend fun render(d: Card.Drawing, look: DrawLook, width: Int): Drawn {
        val (key, job) = withContext(Dispatchers.Default) { Key(d.hashCode(), look, width) to Drawings.job(d, look, width) }
        return lock.withLock {
            done[key] ?: withContext(Dispatchers.Main) { drawn(job) }.also { if (it.error == null) done[key] = it }
        }
    }

    /** Frees the page and its process; the next drawing starts them again. */
    suspend fun close() = lock.withLock {
        withContext(Dispatchers.Main) { drop() }
        done.clear()
    }

    private suspend fun drawn(job: String): Drawn {
        val answer = try {
            withTimeoutOrNull(LIMIT_MS) {
                val web = page ?: open()
                web.ask("window.draw($job)")
                var said = NOTHING
                while (said == NOTHING && !gone.isCompleted) {
                    delay(POLL_MS)
                    said = web.ask("JSON.stringify(window.drawn)")
                }
                said
            }
        } catch (e: RuntimeException) {
            // No WebView on the phone, or one being updated right now.
            if (e is CancellationException) throw e
            Timber.w("drawing: %s", e.javaClass.simpleName)
            drop()
            return Drawn.failed("drawing is not available on this phone right now")
        }
        if (answer == null || gone.isCompleted || answer == NOTHING) {
            drop()
            return Drawn.failed("that took too long to draw; make it simpler")
        }
        return withContext(Dispatchers.Default) { Drawn.parse((Json.parseToJsonElement(answer) as JsonPrimitive).content) }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private suspend fun open(): WebView {
        val loaded = CompletableDeferred<Unit>()
        gone = CompletableDeferred()
        val mine = gone
        val web = WebView(context)
        page = web
        web.shut(onGone = { mine.complete(Unit); loaded.complete(Unit) }, onLoaded = { loaded.complete(Unit) })
        web.settings.javaScriptEnabled = true
        // Mermaid measures its labels, which needs a page with a size.
        val side = View.MeasureSpec.makeMeasureSpec(PAGE_PX, View.MeasureSpec.EXACTLY)
        web.measure(side, side)
        web.layout(0, 0, PAGE_PX, PAGE_PX)
        web.loadUrl("file:///android_asset/draw/draw.html")
        loaded.await()
        return web
    }

    private fun drop() {
        page?.destroy()
        page = null
    }

    /** The reply is dropped when the page dies, so this must not be waited on without a limit. */
    private suspend fun WebView.ask(code: String): String {
        val reply = CompletableDeferred<String>()
        evaluateJavascript(code) { reply.complete(it ?: NOTHING) }
        val ended = gone
        return select {
            reply.onAwait { it }
            ended.onAwait { NOTHING }
        }
    }

    private companion object {
        const val KEPT = 24
        const val LIMIT_MS = 20_000L
        const val POLL_MS = 40L
        const val PAGE_PX = 2_000
        const val NOTHING = "null"
    }
}

/** Everything off that a page of markup does not need. Scripts are off already. */
internal fun WebView.shut(onGone: () -> Unit, onLoaded: () -> Unit = {}) {
    settings.apply {
        blockNetworkLoads = true
        allowFileAccess = false
        allowContentAccess = false
        cacheMode = WebSettings.LOAD_NO_CACHE
        setGeolocationEnabled(false)
        textZoom = 100
    }
    isSaveEnabled = false
    webViewClient = object : WebViewClient() {
        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) = true
        override fun onPageFinished(view: WebView, url: String?) = onLoaded()

        // Unhandled, Android would end the whole app with it, and the glucose monitor too.
        override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
            onGone()
            return true
        }
    }
}
