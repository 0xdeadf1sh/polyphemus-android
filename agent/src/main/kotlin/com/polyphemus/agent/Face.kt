package com.polyphemus.agent

/** What the eye can show. The model picks from [CHOSEN]; the app sets the rest. */
enum class Face {
    NEUTRAL, CURIOUS, CONFUSED, SKEPTICAL, SURPRISED, WORRIED, PLEASED, EXCITED, AMUSED, APOLOGETIC, DETERMINED,
    WAKING, LISTENING, THINKING, SPEAKING, SLEEPING, ANNOYED;

    val tag: String get() = name.lowercase()

    companion object {
        val CHOSEN: List<Face> =
            listOf(NEUTRAL, CURIOUS, CONFUSED, SKEPTICAL, SURPRISED, WORRIED, PLEASED, EXCITED, AMUSED, APOLOGETIC, DETERMINED)

        /** Words models use instead of the ones they were given. */
        private val NEAR: Map<String, Face> = mapOf(
            NEUTRAL to "calm factual informative plain relaxed",
            CURIOUS to "interested intrigued inquisitive thoughtful pensive attentive",
            CONFUSED to "puzzled unsure uncertain perplexed baffled",
            SKEPTICAL to "sceptical doubtful suspicious dubious",
            SURPRISED to "shocked astonished amazed startled",
            WORRIED to "concerned concern worry anxious alarmed nervous serious cautious sad urgent afraid scared",
            PLEASED to "happy glad satisfied proud content relieved positive encouraging supportive warm reassuring smiling",
            EXCITED to "thrilled enthusiastic delighted joyful",
            AMUSED to "playful laughing joking cheeky",
            APOLOGETIC to "sorry regretful embarrassed sympathetic empathetic",
            DETERMINED to "focused confident resolute firm",
        ).flatMap { (face, words) -> words.split(' ').map { it to face } }.toMap()

        private const val WORDS = """[A-Za-z]+(?:[ ,/-]+[A-Za-z]+){0,2}"""
        private val TAG = Regex("""\[\s*($WORDS)\s*]""")

        /** A reply starts with its face, so a bracket there is one even if the word is unknown. */
        private val LEADING = Regex("""^\s*\[\s*$WORDS\s*](?!\()""")
        private val HALF_TAG = Regex("""\[[A-Za-z ,/-]{0,40}$""")

        fun of(word: String): Face? = CHOSEN.firstOrNull { it.tag == word.lowercase() }

        private fun near(words: String): Face? =
            words.lowercase().split(' ', ',', '/', '-').firstNotNullOfOrNull { of(it) ?: NEAR[it] }

        /** The first face in [text], and the text without any of them. */
        fun split(text: String): Pair<Face?, String> {
            val face = TAG.findAll(text).firstNotNullOfOrNull { near(it.groupValues[1]) }
            val clean = TAG.replace(LEADING.replace(text, "")) { if (near(it.groupValues[1]) != null) "" else it.value }
            return face to clean.lines().joinToString("\n") { it.trim() }.trim()
        }

        /** [split] for a reply still arriving: a tag cut in half is held back. */
        fun splitPartial(text: String): Pair<Face?, String> = split(HALF_TAG.replace(text, ""))
    }
}
