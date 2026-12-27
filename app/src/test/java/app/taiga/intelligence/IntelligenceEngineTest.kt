package app.taiga.intelligence

import app.taiga.LoggedMatch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class IntelligenceEngineTest {
    private val sampleHistory = listOf(
        LoggedMatch(id = 101L, game = "ludo", date = "2026-11-01", order = listOf("ARYR", "ARYK", "NIKK", "AYUR"), scores = mapOf("ARYR" to 4, "ARYK" to 2, "NIKK" to 1, "AYUR" to 0), winner = "ARYR", at = 101L),
        LoggedMatch(id = 102L, game = "ludo", date = "2026-11-03", order = listOf("ARYK", "ARYR", "NIKK", "AYUR"), scores = mapOf("ARYK" to 4, "ARYR" to 2, "NIKK" to 1, "AYUR" to 0), winner = "ARYK", at = 102L),
        LoggedMatch(id = 103L, game = "pool", date = "2026-11-08", scores = mapOf("ARYR" to 6, "NIKK" to 4, "ARYK" to 2), winner = "ARYR", at = 103L),
        LoggedMatch(id = 104L, game = "pool", date = "2026-11-12", scores = mapOf("NIKK" to 7, "ARYR" to 5, "ARYK" to 3), winner = "NIKK", at = 104L),
        LoggedMatch(id = 105L, game = "duel", date = "2026-11-15", scores = mapOf("ARYK" to 5, "ARYR" to 4), winner = "ARYK", at = 105L),
    )

    @Test
    fun allFiveAgentsGenerateDistinctAcceptedEvidenceBackedReports() {
        val summaries = mutableSetOf<String>()
        for (agent in IntelligenceAgent.entries) {
            val brief = generateDeterministicAgentBrief(agent, "ARYK", sampleHistory, generatedAt = 999L)
            assertNotNull("Expected brief for $agent", brief)
            assertEquals(
                "Agent $agent failed validation: ${brief!!.validation.violations}",
                ReportValidationStatus.ACCEPTED,
                brief.validation.status,
            )
            assertTrue(brief.report.findings.isNotEmpty())
            summaries += brief.report.summary
        }
        assertEquals("Each of the 5 agents should generate a distinct summary", 5, summaries.size)
    }

    @Test
    fun rivalMatchupsComputeValidProbabilitiesAndUncertaintyBands() {
        val matchups = computeRivalMatchups("ARYR", sampleHistory)
        assertEquals(3, matchups.size)
        matchups.forEach { m ->
            assertTrue(m.nextMatchWinProb in 0.05..0.95)
            assertTrue(m.uncertaintyMargin in 0.08..0.35)
        }
    }
}
