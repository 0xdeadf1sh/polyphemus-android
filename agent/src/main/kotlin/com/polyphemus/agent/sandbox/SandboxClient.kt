package com.polyphemus.agent.sandbox

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.IBinder
import android.os.ParcelFileDescriptor
import android.os.RemoteException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.IOException

/** One table of the copy the model may read. A cell is null, a number or text. */
class RecordTable(val name: String, val columns: List<String>, val rows: List<List<Any?>>) {
    /** Only what follows the first [keep] rows, which the sandbox holds already. */
    internal fun toJson(keep: Int = 0): JsonElement = JsonObject(
        mapOf(
            "name" to JsonPrimitive(name),
            "columns" to JsonArray(columns.map(::JsonPrimitive)),
            "keep" to JsonPrimitive(keep),
            "rows" to JsonArray(rows.drop(keep).map { r -> JsonArray(r.map(::cell)) }),
        ),
    )

    /** How many rows this begins with that [old] began with too. */
    internal fun shared(old: RecordTable?): Int {
        if (old == null || old.columns != columns) return 0
        val most = minOf(rows.size, old.rows.size)
        return (0 until most).firstOrNull { rows[it] !== old.rows[it] && rows[it] != old.rows[it] } ?: most
    }

    private fun cell(v: Any?): JsonElement = when (v) {
        null -> JsonNull
        is Double -> if (v.isFinite()) JsonPrimitive(v) else JsonNull
        is Number -> JsonPrimitive(v)
        else -> JsonPrimitive(v.toString())
    }
}

/** [text] is what the model reads. [rows] is filled by a query alone. */
data class SandboxReply(
    val ok: Boolean,
    val text: String,
    val more: Boolean = false,
    val columns: List<String> = emptyList(),
    val rows: List<List<String?>> = emptyList(),
)

interface Sandbox {
    /** Null on success, else why the data could not be loaded. */
    suspend fun load(tables: List<RecordTable>): String?
    suspend fun query(sql: String, maxRows: Int): SandboxReply
    suspend fun run(code: String): SandboxReply
    fun close()
}

/** Binds [SandboxService]. Its process may die at any call; the tables are then loaded again. */
class SandboxClient(private val context: Context, io: CoroutineDispatcher = Dispatchers.IO) : Sandbox {
    // Binder calls cannot be cancelled, so they run here and a timeout walks away from them.
    private val calls = CoroutineScope(SupervisorJob() + io)
    private val lock = Mutex()
    @Volatile private var link: Link? = null
    @Volatile private var tables: List<RecordTable>? = null

    override suspend fun load(tables: List<RecordTable>): String? = lock.withLock {
        this.tables = tables
        try {
            val updating = link?.held != null
            val why = send(connect(), tables)
            if (why != null && updating) {
                drop()
                send(connect(), tables)
            } else {
                why
            }
        } catch (e: IOException) {
            e.message
        }
    }

    override suspend fun query(sql: String, maxRows: Int): SandboxReply = call { it.query(sql, maxRows) }

    override suspend fun run(code: String): SandboxReply = call { it.run(code) }

    /** The copy of the record goes with the process that held it. */
    override fun close() {
        tables = null
        drop()
    }

    private suspend fun call(ask: (ISandbox) -> String): SandboxReply = lock.withLock {
        val box = try {
            live()
        } catch (e: IOException) {
            return@withLock SandboxReply(false, e.message.orEmpty())
        }
        timed { ask(box) }?.let(::parse)
            ?: SandboxReply(false, "it used too much time or memory; ask for less")
    }

    private suspend fun live(): ISandbox {
        link?.let { if (it.alive) return it.box.await() }
        val box = connect()
        tables?.let { t -> send(box, t)?.let { throw IOException(it) } }
        return box
    }

    private suspend fun connect(): ISandbox {
        link?.let { if (it.alive) return it.box.await() }
        drop()
        val next = Link()
        link = next
        if (!context.bindService(Intent(context, SandboxService::class.java), next, Context.BIND_AUTO_CREATE)) {
            drop()
            throw IOException(NO_START)
        }
        val box = try {
            withTimeoutOrNull(BIND_MS) { next.box.await() }
        } catch (e: RemoteException) {
            null
        }
        return box ?: run { drop(); throw IOException(NO_START) }
    }

    /** Sends only the rows the process does not hold yet. */
    private suspend fun send(box: ISandbox, tables: List<RecordTable>): String? {
        val to = link
        val held = to?.held.orEmpty().associateBy { it.name }
        val (read, write) = ParcelFileDescriptor.createPipe()
        val writing = calls.launch {
            runCatching {
                ParcelFileDescriptor.AutoCloseOutputStream(write).bufferedWriter().use { w ->
                    w.write("[")
                    tables.forEachIndexed { i, t -> if (i > 0) w.write(","); w.write(t.toJson(t.shared(held[t.name])).toString()) }
                    w.write("]")
                }
            }
        }
        val said = timed { read.use { box.load(it) }.orEmpty() } ?: throw IOException(NO_START)
        writing.join()
        if (said.isEmpty()) to?.held = tables
        return said.ifEmpty { null }
    }

    /** Null when the call failed or ran out of time; the process is dropped then. */
    private suspend fun timed(ask: () -> String): String? {
        val answer = calls.async { runCatching(ask).getOrNull() }
        val text = try {
            withTimeoutOrNull(CALL_MS) { answer.await() }
        } catch (e: CancellationException) {
            drop()
            throw e
        }
        if (text == null) drop()
        return text
    }

    private fun drop() {
        link?.let { it.alive = false; runCatching { context.unbindService(it) } }
        link = null
    }

    private class Link : ServiceConnection {
        val box = CompletableDeferred<ISandbox>()
        @Volatile var alive = true

        /** What this process was last given; null until then. */
        @Volatile var held: List<RecordTable>? = null

        override fun onServiceConnected(name: ComponentName, service: IBinder) {
            // A second connect is a restarted process with no tables: it must be bound afresh.
            if (!box.complete(ISandbox.Stub.asInterface(service))) alive = false
        }

        override fun onServiceDisconnected(name: ComponentName) {
            alive = false
        }

        override fun onBindingDied(name: ComponentName) {
            alive = false
            box.completeExceptionally(RemoteException("binding died"))
        }

        override fun onNullBinding(name: ComponentName) = onBindingDied(name)
    }

    internal companion object {
        /** Above the sandbox's own 10 s limit, which answers with a reason. */
        private const val CALL_MS = 15_000L
        private const val BIND_MS = 10_000L
        private const val NO_START = "the sandbox did not start"

        fun parse(text: String): SandboxReply = runCatching {
            val o = Json.parseToJsonElement(text).jsonObject
            SandboxReply(
                ok = o.getValue("ok").jsonPrimitive.boolean,
                text = o.getValue("text").jsonPrimitive.content,
                more = o["more"]?.jsonPrimitive?.booleanOrNull == true,
                columns = o["columns"]?.jsonArray.orEmpty().map { it.jsonPrimitive.content },
                rows = o["rows"]?.jsonArray.orEmpty().map { r -> r.jsonArray.map { it.jsonPrimitive.contentOrNull } },
            )
        }.getOrElse { SandboxReply(false, "the sandbox gave no readable answer") }
    }
}
