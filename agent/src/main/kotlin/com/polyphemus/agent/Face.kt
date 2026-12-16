package com.polyphemus.agent

/** What the eye can show. The model picks from [CHOSEN]; the app sets the rest. */
enum class Face {
    NEUTRAL, CURIOUS, CONFUSED, SKEPTICAL, SURPRISED, WORRIED, PLEASED, EXCITED, AMUSED, APOLOGETIC, DETERMINED,
    WAKING, LISTENING, THINKING, SPEAKING, SLEEPING, ANNOYED;

    val tag: String get() = name.lowercase()

    companion object {
        val CHOSEN: List<Face> =
            listOf(NEUTRAL, CURIOUS, CONFUSED, SKEPTICAL, SURPRISED, WORRIED, PLEASED, EXCITED, AMUSED, APOLOGETIC, DETERMINED)

        private val TAG = Regex("""\[\s*([A-Za-z]+)\s*]""")
        private val HALF_TAG = Regex("""\[\s*[A-Za-z]*$""")

        fun of(word: String): Face? = CHOSEN.firstOrNull { it.tag == word.lowercase() }

        /** The first known face in [text], and the text without any of them. */
        fun split(text: String): Pair<Face?, String> {
            val face = TAG.findAll(text).firstNotNullOfOrNull { of(it.groupValues[1]) }
            val clean = TAG.replace(text) { if (of(it.groupValues[1]) != null) "" else it.value }
            return face to clean.lines().joinToString("\n") { it.trim() }.trim()
        }

        /** [split] for a reply still arriving: a tag cut in half is held back. */
        fun splitPartial(text: String): Pair<Face?, String> = split(HALF_TAG.replace(text, ""))
    }
}
