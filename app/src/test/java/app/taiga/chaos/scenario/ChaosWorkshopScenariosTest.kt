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
            repeat(120) {
                val res = world.step()
                assertTrue("Preset $preset rejected at tick ${world.tick}", res is StepResult.Advanced)
                world = (res as StepResult.Advanced).world
            }
            val snap = world.snapshot()
            val restored = snap.restore()
            assertEquals(world.stateHash(), restored.stateHash())
            assertEquals(120L, restored.tick)
        }
    }
}
