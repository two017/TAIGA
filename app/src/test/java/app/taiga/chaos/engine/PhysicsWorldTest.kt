package app.taiga.chaos.engine

import app.taiga.chaos.scenario.SCENARIO_SCHEMA_VERSION
import app.taiga.chaos.scenario.Scenario
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.max

class PhysicsWorldTest {
    private fun world(
        dropHeight: Double = 1.0,
        restitution: Double = 0.8,
        friction: Double = 0.0,
        initialVelocity: Vec2 = Vec2.ZERO,
    ): PhysicsWorld {
        val ballMaterial = Material(restitution, friction)
        val platformMaterial = Material(restitution, friction)
        val ball = Body.dynamic(
            id = 1,
            shape = Circle(0.05),
            material = ballMaterial,
            mass = 1.0,
            position = Vec2(0.0, 0.05 + 0.05 + dropHeight),
            velocity = initialVelocity,
        )
        val platform = Body.static(
            id = 2,
            shape = Box(1.9, 0.05),
            material = platformMaterial,
            position = Vec2(0.0, 0.0),
        )
        val scenario = Scenario(
            schemaVersion = SCENARIO_SCHEMA_VERSION,
            engineVersion = ChaosRuleset.MVP.engineVersion,
            bodies = listOf(platform, ball),
        )
        return PhysicsWorld.create(scenario)
    }

    private fun advance(world: PhysicsWorld): PhysicsWorld = when (val result = world.step()) {
        is StepResult.Advanced -> result.world
        is StepResult.Rejected -> throw AssertionError("Run failed at ${result.failure}")
    }

    @Test
    fun fallingCircleBouncesAndReplaysDeterministically() {
        var a = world(dropHeight = 1.0)
        var b = world(dropHeight = 1.0)
        repeat(240) {
            a = advance(a)
            b = advance(b)
        }
        assertEquals(a.stateHash(), b.stateHash())
        assertEquals(a.bodies, b.bodies)
        assertTrue(a.bodies.first { it.id == 1 }.position.y > 0.10)
    }

    @Test
    fun fourHundredDropHeightsRetainPredictedRestitution() {
        val restitution = 0.8
        val platformTop = 0.05
        val radius = 0.05
        for (i in 0 until 400) {
            val height = 1.0 + 0.2 * i / 399.0
            var current = world(dropHeight = height, restitution = restitution)
            var bounceSeen = false
            var peakAbovePlatform = 0.0
            var bounceTick = -1
            for (step in 0 until 600) {
                current = advance(current)
                val ball = current.bodies.first { it.id == 1 }
                if (!bounceSeen && ball.velocity.y > 0.5) {
                    bounceSeen = true
                    bounceTick = step
                }
                if (bounceSeen) {
                    peakAbovePlatform = max(peakAbovePlatform, ball.position.y - platformTop - radius)
                    if (step > bounceTick + 1 && ball.velocity.y <= 0.0) break
                }
            }
            assertTrue("Drop $i at $height m lost its bounce", bounceSeen)
            val ideal = restitution * restitution * height
            val tolerance = restitution * 5.0 * DT + 0.015
            assertTrue(
                "Drop $i rebound $peakAbovePlatform below ideal $ideal",
                peakAbovePlatform >= ideal - 0.015,
            )
            assertTrue(
                "Drop $i rebound $peakAbovePlatform exceeded early-impact bound $ideal + $tolerance",
                peakAbovePlatform <= ideal + tolerance,
            )
        }
    }

    @Test
    fun predictedImpactEnablesFrictionAndReducesTangentialMotion() {
        var current = world(
            dropHeight = 0.5,
            restitution = 0.8,
            friction = 0.8,
            initialVelocity = Vec2(2.0, 0.0),
        )
        var bounceSeen = false
        for (step in 0 until 300) {
            current = advance(current)
            val ball = current.bodies.first { it.id == 1 }
            if (ball.velocity.y > 0.5) {
                bounceSeen = true
                assertTrue("Predicted-impact friction did not reduce tangential speed", ball.velocity.x < 2.0)
                assertTrue("Contact friction should exchange angular momentum", abs(ball.angularVelocity) > 0.0)
                break
            }
        }
        assertTrue("Expected predicted impact and rebound", bounceSeen)
    }

    @Test
    fun zeroRestitutionReachesAndRestsOnPlatformWithoutHovering() {
        var current = world(dropHeight = 0.5, restitution = 0.0)
        repeat(600) { current = advance(current) }
        val ball = current.bodies.first { it.id == 1 }
        val gap = ball.position.y - 0.05 - 0.05
        assertTrue("Ball hovered above the platform by $gap", gap <= 2.0 * POSITION_SLOP)
        assertTrue("Resting contact should expose the half-kick boundary velocity", ball.velocity.y < 0.0)
        assertEquals(-0.5 * GRAVITY_MAGNITUDE * DT, ball.velocity.y, 1e-12)
    }

    @Test
    fun speculativeMarginIncludesLinearEnvelopeAndEpsilon() {
        val dynamic = Body.dynamic(1, Circle(0.1), Material(0.5, 0.0), 1.0)
        val fixed = Body.static(2, Box(1.0, 0.1), Material(0.5, 0.0))
        assertEquals(V_MAX * DT + SPECULATIVE_EPSILON, PhysicsWorld.speculativeMargin(dynamic, fixed), 1e-15)
    }

    @Test
    fun rotatingBoxSpeculativeMarginIncludesCornerSweep() {
        val dynamicBox = Body.dynamic(
            id = 10,
            shape = Box(0.5, 0.5),
            material = Material(0.0, 0.0),
            mass = 1.0,
            angularVelocity = OMEGA_MAX,
        )
        val fixed = Body.static(11, Box(0.5, 0.1), Material(0.0, 0.0))
        val expected = V_MAX * DT + dynamicBox.shape.cornerRadius * DELTA_THETA_MAX + SPECULATIVE_EPSILON
        assertEquals(expected, PhysicsWorld.speculativeMargin(dynamicBox, fixed), 1e-14)
    }

    @Test
    fun rejectedTickIsTerminalAndPreservesLastCommittedState() {
        val tooFast = Body.dynamic(
            id = 1,
            shape = Circle(0.05),
            material = Material(0.0, 0.0),
            mass = 1.0,
            position = Vec2(0.0, 1.0),
            velocity = Vec2(0.0, -19.99),
        )
        val scenario = Scenario(
            schemaVersion = SCENARIO_SCHEMA_VERSION,
            engineVersion = ChaosRuleset.MVP.engineVersion,
            bodies = listOf(tooFast),
        )
        val initial = PhysicsWorld.create(scenario)
        val first = initial.step() as StepResult.Rejected
        assertEquals(FailureCode.LINEAR_SPEED_LIMIT_EXCEEDED, first.failure.code)
        assertEquals(2, first.failure.code.wireCode)
        assertEquals(1L, first.failure.failedTick)
        assertEquals(0L, first.failure.lastCommittedTick)
        assertEquals(initial.stateHash(), first.failure.lastCommittedStateHash)
        assertEquals(initial.bodies, first.world.bodies)
        assertEquals(0L, first.world.tick)

        val second = first.world.step() as StepResult.Rejected
        assertEquals(first.failure, second.failure)
        assertEquals(first.world.stateHash(), second.world.stateHash())
        assertEquals(first.world.bodies, second.world.bodies)
    }

    private fun circlePairWorld(
        restitution: Double,
        massA: Double = 1.0,
        massB: Double = 1.0,
        velocityA: Vec2 = Vec2(1.0, 0.0),
        velocityB: Vec2 = Vec2(-1.0, 0.0),
        friction: Double = 0.0,
    ): PhysicsWorld {
        val material = Material(restitution, friction)
        val a = Body.dynamic(
            id = 10,
            shape = Circle(0.05),
            material = material,
            mass = massA,
            position = Vec2(-0.05, 1.0),
            velocity = velocityA,
        )
        val b = Body.dynamic(
            id = 20,
            shape = Circle(0.05),
            material = material,
            mass = massB,
            position = Vec2(0.05, 1.0),
            velocity = velocityB,
        )
        return PhysicsWorld.create(
            Scenario(
                schemaVersion = SCENARIO_SCHEMA_VERSION,
                engineVersion = ChaosRuleset.MVP.engineVersion,
                bodies = listOf(a, b),
            ),
        )
    }

    @Test
    fun equalMassHeadOnCircleCollisionExchangesVelocities() {
        val result = advance(circlePairWorld(restitution = 1.0))
        val a = result.bodies.first { it.id == 10 }
        val b = result.bodies.first { it.id == 20 }
        assertEquals(-1.0, a.velocity.x, 1e-9)
        assertEquals(1.0, b.velocity.x, 1e-9)
        assertEquals(-GRAVITY_MAGNITUDE * DT, a.velocity.y, 1e-12)
        assertEquals(-GRAVITY_MAGNITUDE * DT, b.velocity.y, 1e-12)
    }

    @Test
    fun inelasticUnequalMassCircleCollisionConservesLinearMomentum() {
        val initialMomentum = 1.0 * 1.0 + 3.0 * -1.0
        val result = advance(
            circlePairWorld(
                restitution = 0.0,
                massA = 1.0,
                massB = 3.0,
                velocityA = Vec2(1.0, 0.0),
                velocityB = Vec2(-1.0, 0.0),
            ),
        )
        val a = result.bodies.first { it.id == 10 }
        val b = result.bodies.first { it.id == 20 }
        val finalMomentum = a.mass * a.velocity.x + b.mass * b.velocity.x
        assertEquals(initialMomentum, finalMomentum, 1e-9)
        assertEquals(-0.5, a.velocity.x, 1e-9)
        assertEquals(-0.5, b.velocity.x, 1e-9)
    }

    @Test
    fun circlePairReplayIsDeterministic() {
        var first = circlePairWorld(restitution = 0.7, friction = 0.4)
        var second = circlePairWorld(restitution = 0.7, friction = 0.4)
        repeat(120) {
            first = advance(first)
            second = advance(second)
        }
        assertEquals(first.stateHash(), second.stateHash())
        assertEquals(first.bodies, second.bodies)
    }

    @Test
    fun differentTicksProduceDifferentCommittedStateHashes() {
        val initial = world()
        val once = advance(initial)
        assertNotEquals(initial.stateHash(), once.stateHash())
    }
}
