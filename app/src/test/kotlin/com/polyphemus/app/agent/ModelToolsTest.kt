package com.polyphemus.app.agent

import com.polyphemus.agent.Card
import com.polyphemus.agent.ModelScore
import com.polyphemus.agent.ModelScores
import com.polyphemus.core.model.AlarmFanEdges
import com.polyphemus.core.model.BackendId
import com.polyphemus.core.model.ForecastStatus
import com.polyphemus.core.model.ModelPrediction
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ModelToolsTest {
    private var auto = false
    private var sent = mutableListOf<String>()
    private var kept: List<List<Any?>>? = null
    private var table: ModelScores? = null

    private val ports = object : ModelPorts {
        override suspend fun scores() = table
        override fun modelIds() = listOf("own", "keen", "c", "d", "e")
        override fun modelInUse() = "own"
        override suspend fun forecastBy(model: String) = if (model == "keen") fan(model, low = 60.0) else null
        override fun alarmEdges() = AlarmFanEdges(hypoIdx = 0, hyperIdx = 2)
        override suspend fun photoKind(id: String) = if (id.startsWith("p")) "face" else null
        override suspend fun reportOf(photo: String) = kept
        override suspend fun analyze(photo: String): Analyzed { sent += photo; return Analyzed.Done(ROWS) }
        override suspend fun autoAnalyze() = auto
        override suspend fun analysisServer(tool: String, args: Map<String, String>) = Json.parseToJsonElement(
            when (tool) {
                "list_models" -> """{"models":[{"model":"face","for":"Health from a face.","photo":"a face photo","available":true,"mean_auroc_test":0.75}]}"""
                "account" -> """{"analyses_left":7,"keys_ready":true}"""
                else -> """{"for":"x","outputs":[{"name":"anemia","means":"low blood count","test":null}],"limits":["adults only"]}"""
            },
        ).jsonObject
    }
    private val tools = ModelTools(ports) { NOW }

    private fun fan(model: String, low: Double = 90.0) = ModelPrediction(
        modelId = model, cycleTsMs = NOW, anchorTsMs = NOW - 120_000, stepMs = 300_000,
        medianBg = List(24) { 120.0 }, bandsMgdl = List(24 * 3) { listOf(if (it >= 18) low else 90.0, 120.0, 170.0)[it % 3] }, nQuantiles = 3,
        lastBg = 119.0, status = ForecastStatus.OK, backend = BackendId.entries.first(), selected = model == "own", stale = false, latencyMs = null,
    )

    private fun score(model: String, recall: Double) = ModelScore(model, 60, 5_000, 20.0, 30.0, 10.0, 0.9, 80.0, recall, 0.7, 400, 0.8, 0.8, 900)

    @Test fun rankingNamesTheScoresAndTheModelInUse() = runTest {
        assertFalse(tools.rank("lows", 60).ok)
        table = ModelScores(NOW, 30, 5_000, 70, 180, 0, listOf(score("own", 0.4), score("keen", 0.8)))
        val r = tools.rank("lows", 0)
        assertTrue(r.text, "1. keen: foresaw 80 percent of 400 lows, 70 percent of its warnings right" in r.text)
        assertTrue(r.text, "2. own (in use)" in r.text && "not compared: c, d, e" in r.text)
        assertFalse(tools.rank("magic", 60).ok)
    }

    @Test fun namedModelsStandBesideTheOneInUse() = runTest {
        val r = tools.forecast(listOf("keen"), fan("own"))
        assertTrue(r.text, "own (in use): 2 min ago 119" in r.text && "It warns of nothing." in r.text)
        assertTrue(r.text, "It warns of a low in 35 min." in r.text && "low alert follows the model in use" in r.text)
        assertFalse(tools.forecast(listOf("nosuch"), fan("own")).ok)
        assertFalse(tools.forecast(listOf("keen", "c", "d", "e"), fan("own")).ok)
        assertFalse(tools.forecast(listOf("c"), null).ok)
    }

    @Test fun withoutTheSwitchAnAnalysisWaitsForATap() = runTest {
        val r = tools.analyze("p1")
        assertEquals(Card.Analysis("p1", "face", NOW), r.card)
        assertTrue(sent.isEmpty())
        assertFalse(tools.analyze("x").ok)
    }

    @Test fun theSwitchStartsAtMostTwoAQuestion() = runTest {
        auto = true
        for (p in listOf("p1", "p2")) assertNull(tools.analyze(p).card)
        assertTrue(tools.analyze("p3").card is Card.Analysis)
        assertEquals(listOf("p1", "p2"), sent)
    }

    @Test fun anAnalyzedPhotoIsNotSentAgain() = runTest {
        auto = true
        kept = ROWS
        val r = tools.analyze("p1")
        assertTrue(r.text, "bmi: 24.50 kg/m2" in r.text)
        assertTrue(sent.isEmpty())
    }

    @Test fun photoModelsTellTheirScoresOrThatThereAreNone() = runTest {
        val all = tools.photoModels("").text
        assertTrue(all, "mean AUROC 0.75 in tests" in all && "7 analyses left" in all)
        val one = tools.photoModels("eye").text
        assertTrue(one, "anemia: low blood count | not measured" in one && "limit: adults only" in one)
    }

    private companion object {
        const val NOW = 1_700_000_000_000L
        val ROWS = listOf(listOf<Any?>("r", "2026-12-01 10:00", "face", "bmi", 24.5, "kg/m2"))
    }
}
