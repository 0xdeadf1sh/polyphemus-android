package com.polyphemus.agent.chat

import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement

/** Parses what a server wrote. The library recurses, so deep nesting is refused before it. */
internal object SafeJson {
    private const val MAX_DEPTH = 40

    fun parse(text: String): JsonElement {
        if (tooDeep(text)) throw SerializationException("nested too deeply")
        return Json.parseToJsonElement(text)
    }

    private fun tooDeep(text: String): Boolean {
        var depth = 0
        var quoted = false
        var i = 0
        while (i < text.length) {
            val c = text[i]
            when {
                quoted && c == '\\' -> i++
                c == '"' -> quoted = !quoted
                quoted -> Unit
                c == '[' || c == '{' -> if (++depth > MAX_DEPTH) return true
                c == ']' || c == '}' -> depth--
            }
            i++
        }
        return false
    }
}
