package app.taiga.chaos.scenario

import app.taiga.ChaosPreset
import app.taiga.buildChaosScenario
import app.taiga.chaos.engine.PhysicsWorld
import app.taiga.chaos.engine.StepResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ChaosWorkshopScenariosTest {
    @Test
    fun allPlayablePresetsStepDeterministicallyAndRestoreSnapshot() {
        for (preset in ChaosPreset.entries) {
            val scenario = buildChaosScenario(preset)
            var world = PhysicsWorld.create(scenario)
            repeat(240) {
                when (val res = world.step()) {
                    is StepResult.Advanced -> world = res.world
                    is StepResult.Rejected -> {
                        assertTrue(
                            "Preset $preset rejected at tick ${res.failure.failedTick}: " +
                                "${res.failure.code} (body=${res.failure.offendingBodyId})",
                            false,
                        )
                    }
                }
            }
            val snap = world.snapshot()
            assertTrue(snap.encode().isNotEmpty())
            val restored = snap.restore()
            assertEquals(world.stateHash(), restored.stateHash())
            assertEquals(240L, restored.tick)
        }
    }
}
