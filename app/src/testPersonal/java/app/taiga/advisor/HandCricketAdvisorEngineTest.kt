package app.taiga.advisor

import app.taiga.AdvisorRole
import app.taiga.HandCricketAdvisorEngine
import app.taiga.RevealedDelivery
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class HandCricketAdvisorEngineTest {
    @Test
    fun lastBallFirstInningsMatchesExactNashEquilibrium() {
        val gto = HandCricketAdvisorEngine.solveFirstInningsGto(wicketsLeft = 1, ballsLeft = 1)
        assertEquals(120.0 / 37.0, gto.value, 1e-4)
        assertEquals(0.0, gto.batProbs[1], 1e-6)
        assertEquals(0.0, gto.batProbs[2], 1e-6)
        assertEquals(0.0, gto.batProbs[3], 1e-6)
        assertEquals(0.4054, gto.batProbs[4], 1e-3)
        assertEquals(0.3243, gto.batProbs[5], 1e-3)
        assertEquals(0.2703, gto.batProbs[6], 1e-3)
        assertEquals(0.4595, gto.bowlProbs[6], 1e-3)
    }

    @Test
    fun lastBallChaseNeedingTwoPlaysUniformTwoThroughSix() {
        val chase = HandCricketAdvisorEngine.solveChaseGto(runsNeeded = 2, wicketsLeft = 1, ballsLeft = 1)
        assertEquals(0.80, chase.value, 1e-4)
        assertEquals(0.0, chase.batProbs[1], 1e-6)
        for (k in 2..6) {
            assertEquals(0.20, chase.batProbs[k], 1e-4)
            assertEquals(0.20, chase.bowlProbs[k], 1e-4)
        }
    }

    @Test
    fun bayesianProfilerExploitsHeavyBowlerBiasFromRevealedLogOnly() {
        val biasedHistory = (1..20).map { i ->
            RevealedDelivery(1, i, "Me", "Rival", batThrow = 4, bowlThrow = 6, isLive = false)
        }
        val rec = HandCricketAdvisorEngine.recommend(
            myRole = AdvisorRole.BAT,
            wicketsLeft = 1,
            ballsLeft = 6,
            runsNeeded = null,
            opponentName = "Rival",
            historical = biasedHistory,
            live = emptyList(),
        )
        // Rival over-bowls 6 heavily, so batting 5 should beat batting 6
        assertEquals(5, rec.primaryMove)
        assertTrue(rec.moves.first { it.move == 6 }.oppEstPct > 55.0)
    }
}
