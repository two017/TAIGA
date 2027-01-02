package app.taiga.games

import app.taiga.ChaosArena3P
import app.taiga.ChaosPreset
import app.taiga.SIGNAL_CASES
import app.taiga.SIGNAL_TUTORIAL_CASE
import app.taiga.SignalDuelEngine
import app.taiga.buildChaosScenario
import app.taiga.chaos.engine.Body
import app.taiga.chaos.engine.Vec2
import app.taiga.signalPosterior
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ThreePlayerArenasTest {
    @Test
    fun chaos3PScoringRewardsDisruptedTargetsAndRanksThreePlayers() {
        val scenario = buildChaosScenario(ChaosPreset.DOMINO)
        val baselines = ChaosArena3P.captureBaselines(scenario.bodies)
        assertTrue(baselines.isNotEmpty())

        val untouched = ChaosArena3P.computeScore(baselines, scenario.bodies, peakEnergyJ = 0.0, shotsUsed = 1)
        assertEquals(0, untouched.second)

        val shifted = scenario.bodies.map { b ->
            if (b.isStatic) b else Body.dynamic(
                id = b.id,
                shape = b.shape,
                material = b.material,
                mass = b.mass,
                position = Vec2(b.position.x + 1.5, b.position.y),
                velocity = b.velocity,
                rotation = b.rotation,
                angularVelocity = b.angularVelocity,
            )
        }
        val hit = ChaosArena3P.computeScore(baselines, shifted, peakEnergyJ = 120.0, shotsUsed = 2)
        assertEquals(baselines.size, hit.second)
        assertTrue(hit.first > untouched.first + 500)
    }

    @Test
    fun signalTutorialPosteriorAndThreePlayerDuelRankingWork() {
        val post = signalPosterior(SIGNAL_TUTORIAL_CASE, SIGNAL_TUTORIAL_CASE.clues.size)
        val topIdx = post.indices.maxByOrNull { post[it] } ?: -1
        assertEquals(SIGNAL_TUTORIAL_CASE.truthIndex, topIdx)

        val case = SIGNAL_CASES[0]
        val f1 = SignalDuelEngine.scoreForecast("ARYR", case.truthIndex, 0.90, case)
        val f2 = SignalDuelEngine.scoreForecast("ARYK", case.truthIndex, 0.65, case)
        val f3 = SignalDuelEngine.scoreForecast("NIKK", (case.truthIndex + 1) % 3, 0.85, case)
        val ranked = SignalDuelEngine.rankRound(listOf(f3, f2, f1))
        assertEquals(listOf("ARYR", "ARYK", "NIKK"), ranked.map { it.player })
        assertTrue(ranked[0].brierLoss < ranked[1].brierLoss)
        assertTrue(ranked[1].brierLoss < ranked[2].brierLoss)
    }
}
