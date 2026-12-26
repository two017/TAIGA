package app.taiga.chaos.engine

import app.taiga.chaos.scenario.SCENARIO_SCHEMA_VERSION
import app.taiga.chaos.scenario.Scenario
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.DataInputStream
import java.lang.Double.doubleToRawLongBits

class StateHashTest {
    private val material = Material(0.4, 0.25)

    private fun body(
        id: Int,
        position: Vec2 = Vec2(id.toDouble(), 2.0),
        shape: Shape = Shape.Box(0.3, 0.4),
        angularVelocity: Double = 0.5,
        mass: Double = 2.0,
    ) = Body.dynamic(
        id = id,
        shape = shape,
        material = material,
        mass = mass,
        position = position,
        velocity = Vec2(0.5, -0.25),
        rotation = Rotation(0.6, 0.8),
        angularVelocity = angularVelocity,
    )

    private fun scenario(bodies: List<Body>) = Scenario(
        schemaVersion = SCENARIO_SCHEMA_VERSION,
        engineVersion = ChaosRuleset.MVP.engineVersion,
        bodies = bodies,
    )

    @Test
    fun sha256MatchesKnownVector() {
        assertEquals(
            "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
            StateHash.sha256Bytes("abc".toByteArray(Charsets.US_ASCII)),
        )
    }

    @Test
    fun canonicalBitsNormalizeSignedZeroAndRejectNonFiniteValues() {
        assertEquals(0L, StateHash.canonicalBits(0.0))
        assertEquals(0L, StateHash.canonicalBits(-0.0))
        assertEquals(doubleToRawLongBits(1.5), StateHash.canonicalBits(1.5))
        assertThrows(IllegalArgumentException::class.java) { StateHash.canonicalBits(Double.NaN) }
        assertThrows(IllegalArgumentException::class.java) { StateHash.canonicalBits(Double.POSITIVE_INFINITY) }
        assertThrows(IllegalArgumentException::class.java) { StateHash.canonicalBits(Double.NEGATIVE_INFINITY) }
    }

    @Test
    fun hashDoublesUsesCanonicalRawBits() {
        assertEquals(
            StateHash.hashDoubles(listOf(0.0, 1.5)),
            StateHash.hashDoubles(listOf(-0.0, 1.5)),
        )
        assertNotEquals(
            StateHash.hashDoubles(listOf(1.5)),
            StateHash.hashDoubles(listOf(-1.5)),
        )
        assertEquals(64, StateHash.hashDoubles(listOf(1.0)).length)
        assertTrue(StateHash.hashDoubles(listOf(1.0)).matches(Regex("[0-9a-f]{64}")))
        assertThrows(IllegalArgumentException::class.java) {
            StateHash.hashDoubles(listOf(Double.NaN))
        }
    }

    @Test
    fun explicitBinaryEncodingIsBigEndianAndCanonical() {
        val scenario = scenario(listOf(body(1)))
        val encoded = StateHash.encode(scenario)

        DataInputStream(ByteArrayInputStream(encoded)).use { input ->
            val magic = ByteArray("CHAOS-WORKSHOP-SCENARIO".length)
            input.readFully(magic)
            assertEquals("CHAOS-WORKSHOP-SCENARIO", magic.toString(Charsets.US_ASCII))
            assertEquals(1, input.readInt())
            val engineLength = input.readInt()
            val engine = ByteArray(engineLength)
            input.readFully(engine)
            assertEquals(ChaosRuleset.MVP.engineVersion, engine.toString(Charsets.UTF_8))
            val rulesetLength = input.readInt()
            val rulesetHash = ByteArray(rulesetLength)
            input.readFully(rulesetHash)
            assertEquals(ChaosRuleset.MVP.hash(), rulesetHash.toString(Charsets.UTF_8))
            assertEquals(doubleToRawLongBits(DT), input.readLong())
            assertEquals(doubleToRawLongBits(GRAVITY.x), input.readLong())
            assertEquals(doubleToRawLongBits(GRAVITY.y), input.readLong())
            assertEquals(1, input.readInt())

            assertEquals(1, input.readInt())
            assertEquals(0, input.readByte().toInt())
            assertEquals(1, input.readByte().toInt())
            assertEquals(doubleToRawLongBits(0.3), input.readLong())
            assertEquals(doubleToRawLongBits(0.4), input.readLong())
            assertEquals(doubleToRawLongBits(material.restitution), input.readLong())
            assertEquals(doubleToRawLongBits(material.friction), input.readLong())
            assertEquals(doubleToRawLongBits(1.0), input.readLong())
            assertEquals(doubleToRawLongBits(2.0), input.readLong())
            assertEquals(doubleToRawLongBits(0.5), input.readLong())
            assertEquals(doubleToRawLongBits(-0.25), input.readLong())
            assertEquals(doubleToRawLongBits(0.6), input.readLong())
            assertEquals(doubleToRawLongBits(0.8), input.readLong())
            assertEquals(doubleToRawLongBits(0.5), input.readLong())
            val expectedInertia = 2.0 * (0.3 * 0.3 + 0.4 * 0.4) / 3.0
            assertEquals(doubleToRawLongBits(2.0), input.readLong())
            assertEquals(doubleToRawLongBits(0.5), input.readLong())
            assertEquals(doubleToRawLongBits(expectedInertia), input.readLong())
            assertEquals(doubleToRawLongBits(1.0 / expectedInertia), input.readLong())
            assertEquals(-1, input.read())
        }
    }

    @Test
    fun scenarioHashIsDeterministicOrderIndependentAndFieldSensitive() {
        val original = scenario(listOf(body(2), body(0), body(1)))
        val reordered = scenario(listOf(body(1), body(2), body(0)))

        val hash = StateHash.sha256(original)
        assertEquals(hash, StateHash.sha256(original))
        assertEquals(hash, StateHash.sha256(reordered))
        assertEquals(64, hash.length)
        assertTrue(hash.matches(Regex("[0-9a-f]{64}")))

        assertNotEquals(hash, StateHash.sha256(scenario(listOf(body(2), body(0, position = Vec2(9.0, 2.0)), body(1)))))
        assertNotEquals(hash, StateHash.sha256(scenario(listOf(body(2), body(0, shape = Shape.Circle(0.5)), body(1)))))
        assertNotEquals(hash, StateHash.sha256(scenario(listOf(body(2), body(0, mass = 3.0), body(1)))))
        assertNotEquals(hash, StateHash.sha256(scenario(listOf(body(2), body(0, angularVelocity = 0.25), body(1)))))
    }

    @Test
    fun rulesetHashChangesWhenAPhysicsConstantChanges() {
        val base = ChaosRuleset.MVP
        assertEquals(base.hash(), base.copy().hash())
        assertNotEquals(base.hash(), base.copy(velocityIterations = base.velocityIterations + 1).hash())
        assertNotEquals(base.hash(), base.copy(speculativeEpsilon = base.speculativeEpsilon * 2.0).hash())
        assertNotEquals(base.hash(), base.copy(positionSlop = base.positionSlop * 2.0).hash())
    }

    @Test
    fun committedStateHashIncludesTickAndRuleset() {
        val bodies = listOf(body(0))
        val first = StateHash.sha256State(0L, bodies)
        assertNotEquals(first, StateHash.sha256State(1L, bodies))
        assertNotEquals(first, StateHash.sha256State(0L, bodies, ChaosRuleset.MVP.copy(velocityIterations = 9)))
    }

}
