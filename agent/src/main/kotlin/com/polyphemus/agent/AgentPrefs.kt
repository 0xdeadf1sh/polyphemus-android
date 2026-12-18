package com.polyphemus.agent

import com.polyphemus.agent.chat.Sampling
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** Tools that are switched on and off together. */
@Serializable
enum class ToolGroup(val tools: Set<String>) {
    LOOKUP(setOf(AgentTools.SQL, AgentTools.RUN)),
    DRAW(setOf(AgentTools.PLOT, AgentTools.CHART, AgentTools.DIAGRAM, AgentTools.REPORT)),
    LOOK(setOf(AgentTools.LOOK)),
    NOTES(setOf(AgentTools.NOTE)),
    FORMS(setOf(AgentTools.DRAFT)),
    RENAME(setOf(AgentTools.RENAME)),
    SELF(setOf(AgentTools.SELF)),
    REPLAY(setOf(AgentTools.REPLAY)),
    FORECAST(setOf(AgentTools.FORECAST, AgentTools.RANK)),
    REVIEW(setOf(AgentTools.ESTIMATE, AgentTools.COMPARE)),
    DOSE(setOf(AgentTools.DOSE)),
    ANALYZE(setOf(AgentTools.PHOTO_MODELS, AgentTools.ANALYZE)),
}

/** Set in Settings. The sampling and the notes are what a new workspace starts with. */
@Serializable
data class AgentPrefs(
    val off: Set<ToolGroup> = emptySet(),
    val sampling: Sampling = Sampling(thinkingTokens = Workspace.DEFAULT_THINKING),
    val privateNotes: Boolean = false,
    /** Whether a reply lists what led to it; what is under way always shows. */
    val showSteps: Boolean = true,
    /** Off: an encrypted analysis waits for a tap on its card. */
    val autoAnalyze: Boolean = false,
    /** A model that takes audio hears the recording; off, it gets the phone's transcript. */
    val nativeAudio: Boolean = true,
) {
    val toolsOff: Set<String> get() = off.flatMap { it.tools }.toSet()

    fun encode(): String = json.encodeToString(this)

    companion object {
        private val json = Json { ignoreUnknownKeys = true }

        fun decode(raw: String?): AgentPrefs =
            raw?.let { runCatching { json.decodeFromString<AgentPrefs>(it) }.getOrNull() } ?: AgentPrefs()
    }
}
