package app.taiga.chaos.scenario

import app.taiga.chaos.engine.Body
import app.taiga.chaos.engine.ChaosRuleset
import app.taiga.chaos.engine.DT
import app.taiga.chaos.engine.GRAVITY
import app.taiga.chaos.engine.Material
import app.taiga.chaos.engine.Shape
import app.taiga.chaos.engine.Vec2
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class ScenarioTest {
    private val material = Material(0.5, 0.3)

    private fun body(id: Int, x: Double = 0.0) = Body.dynamic(
        id = id,
        shape = Shape.Circle(0.5),
        material = material,
        mass = 1.0,
        position = Vec2(x, 0.0),
    )

    @Test
    fun bodiesAreStoredInCanonicalIdOrder() {
        val bodies = mutableListOf(body(3, 3.0), body(1, 1.0), body(2, 2.0))
        val scenario = Scenario(
            schemaVersion = SCENARIO_SCHEMA_VERSION,
            engineVersion = ChaosRuleset.MVP.engineVersion,
            bodies = bodies,
        )

        assertEquals(listOf(1, 2, 3), scenario.bodies.map { it.id })

        val reordered = Scenario(
            schemaVersion = SCENARIO_SCHEMA_VERSION,
            engineVersion = ChaosRuleset.MVP.engineVersion,
            bodies = listOf(body(1, 1.0), body(3, 3.0), body(2, 2.0)),
        )
        assertEquals(scenario, reordered)
        assertEquals(scenario.hashCode(), reordered.hashCode())

        bodies.clear()
        assertEquals(listOf(1, 2, 3), scenario.bodies.map { it.id })
    }

    @Test
    fun emptyBodyListIsValid() {
        val scenario = Scenario(
            schemaVersion = SCENARIO_SCHEMA_VERSION,
            engineVersion = ChaosRuleset.MVP.engineVersion,
            bodies = emptyList(),
        )
        assertEquals(emptyList<Body>(), scenario.bodies)
        assertEquals(DT, scenario.fixedDt, 0.0)
        assertEquals(GRAVITY, scenario.gravity)
    }

    @Test
    fun duplicateBodyIdsAreRejected() {
        assertThrows(IllegalArgumentException::class.java) {
            Scenario(
                schemaVersion = SCENARIO_SCHEMA_VERSION,
                engineVersion = ChaosRuleset.MVP.engineVersion,
                bodies = listOf(body(2), body(0), body(2)),
            )
        }
    }

    @Test
    fun scenarioHeadersAreValidated() {
        assertThrows(IllegalArgumentException::class.java) {
            Scenario(schemaVersion = 0, engineVersion = ChaosRuleset.MVP.engineVersion, bodies = emptyList())
        }
        assertThrows(IllegalArgumentException::class.java) {
            Scenario(schemaVersion = 2, engineVersion = ChaosRuleset.MVP.engineVersion, bodies = emptyList())
        }
        assertThrows(IllegalArgumentException::class.java) {
            Scenario(schemaVersion = 1, engineVersion = " ", bodies = emptyList())
        }
        assertThrows(IllegalArgumentException::class.java) {
            Scenario(schemaVersion = 1, engineVersion = ChaosRuleset.MVP.engineVersion, fixedDt = DT + 1e-12, bodies = emptyList())
        }
        assertThrows(IllegalArgumentException::class.java) {
            Scenario(schemaVersion = 1, engineVersion = ChaosRuleset.MVP.engineVersion, fixedDt = Double.NaN, bodies = emptyList())
        }
        assertThrows(IllegalArgumentException::class.java) {
            Scenario(
                schemaVersion = 1,
                engineVersion = ChaosRuleset.MVP.engineVersion,
                gravity = Vec2(0.0, 9.81),
                bodies = emptyList(),
            )
        }
    }
}
