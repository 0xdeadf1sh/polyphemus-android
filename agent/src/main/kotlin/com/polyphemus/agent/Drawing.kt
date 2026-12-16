package com.polyphemus.agent

import com.polyphemus.agent.chat.SafeJson
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import java.time.Duration
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

@Serializable
enum class PartKind { TEXT, CHART, TABLE, DIAGRAM }

/** What a query returned; a null cell is a gap. */
@Serializable
data class Rows(val columns: List<String>, val rows: List<List<String?>>)

/** [text] is prose, a Vega-Lite spec without its data, or Mermaid code; a table has none. */
@Serializable
data class DrawPart(val kind: PartKind, val text: String = "", val data: Map<String, Rows> = emptyMap())

/** Colours as `#rrggbb`. */
data class DrawLook(
    val dark: Boolean,
    val surface: String,
    val raised: String,
    val ink: String,
    val muted: String,
    val grid: String,
    val accent: String,
    val h24: Boolean,
) {
    companion object {
        /** Paper, whatever the theme. */
        fun paper(h24: Boolean) = DrawLook(false, "#ffffff", "#f2f2f2", "#191919", "#666666", "#cccccc", "#257de0", h24)
    }
}

/** A finished drawing as markup without scripts, or [error] in words the model can act on. */
class Drawn(val html: String, val style: String, val height: Int, val notes: List<String>, val error: String?) {
    /** Loads nothing and runs nothing. */
    fun page(footer: String = ""): String =
        "<!DOCTYPE html><html><head><meta charset=\"utf-8\"><meta name=\"viewport\" content=\"width=device-width, initial-scale=1\">" +
            "<meta http-equiv=\"Content-Security-Policy\" content=\"default-src 'none'; style-src 'unsafe-inline'\">" +
            "<style>$style</style></head><body>$html${if (footer.isEmpty()) "" else "<footer>$footer</footer>"}</body></html>"

    companion object {
        fun failed(why: String) = Drawn("", "", 0, emptyList(), why)

        fun parse(json: String): Drawn {
            val o = runCatching { SafeJson.parse(json) as JsonObject }.getOrNull() ?: return failed("nothing was drawn")
            fun text(k: String) = (o[k] as? JsonPrimitive)?.contentOrNull.orEmpty()
            if ((o["ok"] as? JsonPrimitive)?.booleanOrNull != true) return failed(text("error").ifEmpty { "nothing was drawn" })
            val notes = (o["notes"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
            return Drawn(text("html"), text("style"), (o["height"] as? JsonPrimitive)?.intOrNull ?: 0, notes, null)
        }
    }
}

object Drawings {
    const val MAIN = "main"
    private val STAMP = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")
    private val FENCE = Regex("""^\s*```+\s*([\w-]*).*$""")
    private val NAMED = Regex("""(?:^|[\n;])\s*(\w+)\s*:\s*(?=(?:select|with)\b)""", RegexOption.IGNORE_CASE)
    private val INSULIN_NAME = Regex("""units?\b|dos(?:e|is|age)|insulin|bolus|basal""", RegexOption.IGNORE_CASE)
    private val INSULIN_TABLE = Regex("""\b(?:from|join)\s+["`\[]?(?:insulin|basal_schedule|on_board)\b""", RegexOption.IGNORE_CASE)
    private val LINES = Regex(""""(?:line|area|trail)"""")
    private val COUNTS = Regex(""""(?:count|valid|missing|distinct)"""")
    private const val MAX_STEP_MIN = 30L

    /** What `draw` in draw.js takes. */
    fun job(d: Card.Drawing, look: DrawLook, width: Int): String = JsonObject(
        mapOf(
            "width" to JsonPrimitive(width),
            "look" to JsonObject(
                mapOf(
                    "dark" to JsonPrimitive(look.dark), "bg" to JsonPrimitive(look.surface), "raised" to JsonPrimitive(look.raised),
                    "ink" to JsonPrimitive(look.ink), "muted" to JsonPrimitive(look.muted), "grid" to JsonPrimitive(look.grid),
                    "accent" to JsonPrimitive(look.accent), "h24" to JsonPrimitive(look.h24),
                ),
            ),
            "parts" to JsonArray(d.parts.map(::part)),
        ),
    ).toString()

    private fun part(p: DrawPart): JsonElement = JsonObject(
        mapOf("kind" to JsonPrimitive(p.kind.name.lowercase())) + when (p.kind) {
            PartKind.TEXT -> mapOf("text" to JsonPrimitive(p.text))
            PartKind.DIAGRAM -> mapOf("code" to JsonPrimitive(p.text))
            PartKind.CHART -> mapOf(
                "spec" to SafeJson.parse(p.text),
                "data" to JsonObject(p.data.mapValues { (_, t) -> records(t) }),
            )
            PartKind.TABLE -> p.data.getValue(MAIN).let { t ->
                mapOf("columns" to JsonArray(t.columns.map(::JsonPrimitive)), "rows" to JsonArray(t.rows.map { r -> JsonArray(r.map(::cell)) }))
            }
        },
    )

    private fun records(t: Rows) = JsonArray(t.rows.map { r -> JsonObject(t.columns.zip(r).associate { (c, v) -> c to cell(v) }) })

    private fun cell(v: String?): JsonElement {
        if (v == null) return JsonNull
        val n = v.toDoubleOrNull()?.takeIf { it.isFinite() } ?: return JsonPrimitive(v)
        return if (n == Math.rint(n) && Math.abs(n) < 1e15) JsonPrimitive(n.toLong()) else JsonPrimitive(n)
    }

    /** A spec or a chart block, written as an object or as text holding one; null when neither. */
    fun json(e: JsonElement?): JsonObject? = when (e) {
        is JsonObject -> e
        is JsonPrimitive -> e.contentOrNull?.let { t -> runCatching { SafeJson.parse(t) as JsonObject }.getOrNull() }
        else -> null
    }

    /** `meals: SELECT …`, one to a line. */
    fun named(text: String): Map<String, String> {
        val at = NAMED.findAll(text).toList()
        return at.mapIndexed { i, m ->
            m.groupValues[1] to text.substring(m.range.last + 1, at.getOrNull(i + 1)?.range?.first ?: text.length).trim().trimEnd(';')
        }.toMap()
    }

    class Block(val kind: PartKind, val text: String)

    /** A report's Markdown, cut at its fences. One left open runs to the end. */
    fun blocks(body: String): List<Block> {
        val out = ArrayList<Block>()
        val held = StringBuilder()
        var kind = PartKind.TEXT
        fun flush() {
            if (held.isNotBlank()) out += Block(kind, held.toString().trim('\n'))
            held.clear()
        }
        for (line in body.replace("\r", "").split("\n")) {
            val fence = FENCE.matchEntire(line)
            if (fence == null) {
                held.append(line).append('\n')
                continue
            }
            flush()
            kind = if (kind != PartKind.TEXT) PartKind.TEXT else when (fence.groupValues[1].lowercase()) {
                "chart", "vega", "vega-lite", "vegalite", "json" -> PartKind.CHART
                "table", "sql" -> PartKind.TABLE
                "mermaid", "diagram" -> PartKind.DIAGRAM
                else -> PartKind.TEXT
            }
        }
        flush()
        return out
    }

    /** Where readings stop the line has to stop as well, so the hole gets a row without values. */
    fun gapped(t: Rows, spec: String): Rows {
        val at = t.columns.indexOf("ts")
        if (at < 0 || !LINES.containsMatchIn(spec) || COUNTS.containsMatchIn(spec)) return t
        val numbers = t.rows.all { r -> r.withIndex().all { (i, v) -> i == at || v == null || v.toDoubleOrNull() != null } }
        if (!numbers || t.rows.size < 3) return t
        val times = t.rows.map { r -> runCatching { LocalDateTime.parse(r[at]?.take(16), STAMP) }.getOrNull() ?: return t }
        val steps = times.zipWithNext { a, b -> Duration.between(a, b).toMinutes() }
        val step = steps.sorted()[steps.size / 2]
        if (step !in 1..MAX_STEP_MIN || steps.any { it < 0 }) return t
        val rows = ArrayList<List<String?>>()
        t.rows.forEachIndexed { i, r ->
            rows += r
            if (i < steps.size && steps[i] > step * 3) {
                rows += t.columns.indices.map { c -> if (c == at) times[i].plusMinutes(step).format(STAMP) else null }
            }
        }
        return t.copy(rows = rows)
    }

    /** SQL can make up any number, so one called insulin has to be read from the record. */
    fun inventsInsulin(query: String, columns: List<String>): Boolean =
        columns.any { INSULIN_NAME.containsMatchIn(it.replace('_', ' ')) } && !INSULIN_TABLE.containsMatchIn(query)

    /** Every word a reader could see in [e]. */
    fun strings(e: JsonElement): List<String> = when (e) {
        is JsonObject -> e.keys.toList() + e.values.flatMap(::strings)
        is JsonArray -> e.flatMap(::strings)
        is JsonPrimitive -> listOfNotNull(e.contentOrNull.takeIf { e.isString })
    }
}
