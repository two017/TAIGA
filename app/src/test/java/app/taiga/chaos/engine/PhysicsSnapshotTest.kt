package app.taiga.chaos.engine

import app.taiga.chaos.scenario.SCENARIO_SCHEMA_VERSION
import app.taiga.chaos.scenario.Scenario
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class PhysicsSnapshotTest {
    private fun world(): PhysicsWorld {
        val ruleset = ChaosRuleset.MVP.copy(contactOrderId = "snapshot-roundtrip-order-v1")
        val floor = Body.static(
            id = 1, shape = Box(1.8, 0.05), material = Material(0.7, 0.3),
            position = Vec2(0.0, 0.0),
        )
        val circle = Body.dynamic(
            id = 2, shape = Circle(0.05), material = Material(0.7, 0.3), mass = 1.0,
            position = Vec2(-0.3, 0.5), velocity = Vec2(0.8, 0.0),
        )
        val box = Body.dynamic(
            id = 3, shape = Box(0.06, 0.08), material = Material(0.5, 0.2), mass = 1.5,
            position = Vec2(0.3, 0.8), velocity = Vec2(-0.2, 0.1),
            rotation = Rotation.fromVector(0.8, 0.6), angularVelocity = 0.4,
        )
        return PhysicsWorld.create(Scenario(
            SCENARIO_SCHEMA_VERSION, ruleset.engineVersion, bodies = listOf(box, floor, circle), ruleset = ruleset,
        ))
    }

    private fun advance(world: PhysicsWorld): PhysicsWorld = when (val result = world.step()) {
        is StepResult.Advanced -> result.world
        is StepResult.Rejected -> throw AssertionError("Run rejected: ${result.failure}")
    }

    @Test
    fun snapshotRoundTripsCanonicallyWithRulesetAndEnergyLedger() {
        var current = world()
        repeat(75) { current = advance(current) }
        val snapshot = current.snapshot()
        val firstBytes = snapshot.encode()
        val decoded = PhysicsSnapshot.decode(firstBytes)
        val secondBytes = decoded.encode()

        assertTrue(firstBytes.contentEquals(secondBytes))
        assertEquals(snapshot.tick, decoded.tick)
        assertEquals(snapshot.ruleset, decoded.ruleset)
        assertEquals(snapshot.bodies, decoded.bodies)
        assertEquals(snapshot.energyLedger, decoded.energyLedger)
        assertEquals(snapshot.stateHash, decoded.stateHash)
        assertEquals(snapshot.diagnosticHash, decoded.diagnosticHash)
        assertEquals(snapshot.sha256(), decoded.sha256())
    }

    @Test
    fun restoredContinuationMatchesEverySubsequentTick() {
        var original = world()
        repeat(60) { original = advance(original) }
        var resumed = PhysicsSnapshot.decode(original.snapshot().encode()).restore()
        repeat(120) {
            original = advance(original)
            resumed = advance(resumed)
            assertEquals(original.stateHash(), resumed.stateHash())
            assertEquals(original.diagnosticHash(), resumed.diagnosticHash())
            assertEquals(original.bodies, resumed.bodies)
            assertEquals(original.energyLedger, resumed.energyLedger)
        }
    }

    @Test
    fun snapshotRejectsCorruptedHashAndTrailingBytes() {
        var current = world()
        repeat(2) { current = advance(current) }
        val encoded = current.snapshot().encode()
        val corrupted = encoded.copyOf().also { it[it.lastIndex] = if (it.last() == '0'.code.toByte()) '1'.code.toByte() else '0'.code.toByte() }
        assertThrows(IllegalArgumentException::class.java) { PhysicsSnapshot.decode(corrupted) }
        assertThrows(IllegalArgumentException::class.java) { PhysicsSnapshot.decode(encoded + byteArrayOf(0)) }
    }

    @Test
    fun failedWorldCannotBeCapturedAsACommittedRunningSnapshot() {
        val fast = Body.dynamic(
            id = 1, shape = Circle(0.05), material = Material(0.0, 0.0), mass = 1.0,
            position = Vec2.ZERO, velocity = Vec2(0.0, -20.0),
        )
        val rejected = PhysicsWorld.create(Scenario(
            SCENARIO_SCHEMA_VERSION, ChaosRuleset.MVP.engineVersion, bodies = listOf(fast),
        )).step()
        assertTrue(rejected is StepResult.Rejected)
        val failedWorld = (rejected as StepResult.Rejected).world
        assertThrows(IllegalArgumentException::class.java) { failedWorld.snapshot() }
        assertNotEquals(WorldStatus.Running, failedWorld.status)
    }
}
