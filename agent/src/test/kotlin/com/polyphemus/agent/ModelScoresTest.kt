package com.polyphemus.agent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ModelScoresTest {
    private fun score(
        model: String, recall: Double? = 0.6, precision: Double? = 0.7, lows: Int = 400,
        rmse: Double? = 20.0, cover: Double? = 0.9, horizon: Int = 60,
    ) = ModelScore(model, horizon, 5_000, rmse, 30.0, 10.0, cover, 80.0, recall, precision, lows, 0.8, 0.8, 900)

    private fun scores(vararg rows: ModelScore) = ModelScores(1L, 30, 5_000, 70, 180, 0, rows.toList())

    private fun Ranking.names() = order.map { it.model }

    @Test fun theBestRecallWinsAmongModelsWhoseWarningsHold() {
        val r = scores(score("a", 0.5), score("always", 0.99, 0.2), score("b", 0.8), score("never", 0.0, null)).rank(Goal.LOWS, 60)
        assertEquals(listOf("b", "a"), r.names())
        assertEquals(setOf("always", "never"), r.out.map { it.first.model }.toSet())
        assertFalse(r.close)
    }

    @Test fun tooFewLowsRankNobody() {
        val r = scores(score("a", lows = 19), score("b", lows = 19)).rank(Goal.LOWS, 60)
        assertTrue(r.order.isEmpty())
        assertTrue(r.out.all { "19" in it.second })
    }

    @Test fun aSmallLeadOnFewLowsIsCalledClose() {
        assertTrue(scores(score("a", 0.62, lows = 40), score("b", 0.60, lows = 40)).rank(Goal.LOWS, 60).close)
    }

    @Test fun errorAndRangeSortByTheirOwnFigure() {
        val s = scores(score("a", rmse = 25.0, cover = 0.9), score("b", rmse = 18.0, cover = 0.99), score("c", rmse = null, cover = null))
        assertEquals(listOf("b", "a"), s.rank(Goal.ERROR, 60).names())
        assertEquals(listOf("a", "b"), s.rank(Goal.RANGE, 60).names())
    }

    @Test fun scoresSurviveStorageAndAModelCanBeDropped() {
        val s = scores(score("a"), score("b", precision = null), score("a", horizon = 120))
        assertEquals(s, ModelScores.decode(s.encode()))
        assertNull(ModelScores.decode("junk"))
        assertEquals(listOf("b"), s.without("a").rows.map { it.model })
        assertEquals(120, s.nearest(100))
    }

    @Test fun theAnalysisSwitchSurvivesStorageAndStartsOff() {
        assertFalse(AgentPrefs().autoAnalyze)
        assertTrue(AgentPrefs.decode(AgentPrefs(autoAnalyze = true).encode()).autoAnalyze)
    }

    @Test fun toolsFollowTheModeAndTheServer() {
        val all = DataGroup.entries.toSet()
        fun names(diabetic: Boolean, analysis: Boolean) = 
            AgentTools.specs(DataGroup.readable(all, diabetic), true, diabetic, emptySet(), analysis).map { it.name }.toSet()
        assertTrue(AgentTools.RANK in names(diabetic = true, analysis = false))
        assertFalse(AgentTools.RANK in names(diabetic = false, analysis = true))
        assertTrue(AgentTools.ANALYZE in names(diabetic = false, analysis = true))
        assertFalse(AgentTools.ANALYZE in names(diabetic = true, analysis = false))
    }
}
