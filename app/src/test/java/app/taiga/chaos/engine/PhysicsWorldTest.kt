package app.taiga.chaos.engine

import app.taiga.chaos.scenario.SCENARIO_SCHEMA_VERSION
import app.taiga.chaos.scenario.Scenario
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.sqrt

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

    private fun orientedBoxWorld(
        circlePosition: Vec2,
        circleVelocity: Vec2,
        boxRotation: Rotation,
        restitution: Double = 1.0,
        friction: Double = 0.0,
    ): PhysicsWorld {
        val ball = Body.dynamic(
            id = 1,
            shape = Circle(0.05),
            material = Material(restitution, friction),
            mass = 1.0,
            position = circlePosition,
            velocity = circleVelocity,
        )
        val box = Body.static(
            id = 2,
            shape = Box(0.5, 0.1),
            material = Material(restitution, friction),
            position = Vec2.ZERO,
            rotation = boxRotation,
        )
        return PhysicsWorld.create(
            Scenario(
                schemaVersion = SCENARIO_SCHEMA_VERSION,
                engineVersion = ChaosRuleset.MVP.engineVersion,
                bodies = listOf(box, ball),
            ),
        )
    }

    @Test
    fun circleBouncesFromSideOfNinetyDegreeOrientedRectangle() {
        val result = advance(
            orientedBoxWorld(
                circlePosition = Vec2(0.15, 0.0),
                circleVelocity = Vec2(-1.0, 0.0),
                boxRotation = Rotation(0.0, 1.0),
            ),
        )
        val ball = result.bodies.first { it.id == 1 }
        assertTrue("Expected the circle to rebound away from the rotated side", ball.velocity.x > 0.9)
        assertTrue("The side contact should not introduce material penetration", ball.position.x >= 0.149)
    }

    @Test
    fun circleBouncesFromCornerOfFortyFiveDegreeRectangle() {
        val rootHalf = sqrt(0.5)
        // The local corner normal (1, 1) rotated by 45 degrees points upward in world space.
        val normal = Vec2(0.0, 1.0)
        val localCenter = Vec2(0.5 + 0.05 * rootHalf, 0.1 + 0.05 * rootHalf)
        val worldCenter = Vec2(
            localCenter.x * rootHalf - localCenter.y * rootHalf,
            localCenter.x * rootHalf + localCenter.y * rootHalf,
        )
        val result = advance(
            orientedBoxWorld(
                circlePosition = worldCenter,
                circleVelocity = normal * -2.0 + Vec2(-normal.y, normal.x),
                boxRotation = Rotation(rootHalf, rootHalf),
                friction = 0.8,
            ),
        )
        val ball = result.bodies.first { it.id == 1 }
        assertTrue("Corner contact should reverse the incoming normal velocity", ball.velocity.dot(normal) > 1.8)
        assertTrue("Off-centre friction should transfer angular velocity", abs(ball.angularVelocity) > 0.0)
    }

    @Test
    fun predictedImpactUsesTheOrientedBoxContactNormal() {
        val result = advance(
            orientedBoxWorld(
                circlePosition = Vec2(0.19, 0.0),
                circleVelocity = Vec2(-12.0, 0.0),
                boxRotation = Rotation(0.0, 1.0),
            ),
        )
        val ball = result.bodies.first { it.id == 1 }
        assertTrue("Predicted side impact should rebound along the oriented normal", ball.velocity.x > 11.0)
    }

    @Test
    fun shallowOverlapIsProjectedAwayFromOrientedBoxFace() {
        val result = advance(
            orientedBoxWorld(
                circlePosition = Vec2(0.14, 0.0),
                circleVelocity = Vec2.ZERO,
                boxRotation = Rotation(0.0, 1.0),
                restitution = 0.0,
            ),
        )
        val ball = result.bodies.first { it.id == 1 }
        assertTrue("Projection should move the circle outside the rotated box", ball.position.x > 0.149)
        assertTrue("Projection should not move the circle through the box", ball.position.x < 0.151)
    }

    @Test
    fun orientedBoxContactReplayIsDeterministic() {
        val rootHalf = sqrt(0.5)
        val initial = orientedBoxWorld(
            circlePosition = Vec2(0.0, 0.4),
            circleVelocity = Vec2(0.7, -1.0),
            boxRotation = Rotation(rootHalf, rootHalf),
            restitution = 0.65,
            friction = 0.4,
        )
        var first = initial
        var second = initial
        repeat(120) {
            first = advance(first)
            second = advance(second)
        }
        assertEquals(first.stateHash(), second.stateHash())
        assertEquals(first.bodies, second.bodies)
    }

    @Test
    fun equalMassDynamicBoxesExchangeVelocitiesInHeadOnElasticCollision() {
        val material = Material(1.0, 0.0)
        val a = Body.dynamic(
            id = 10, shape = Box(0.05, 0.05), material = material, mass = 1.0,
            position = Vec2(-0.05, 2.0), velocity = Vec2(1.0, 0.0),
        )
        val b = Body.dynamic(
            id = 20, shape = Box(0.05, 0.05), material = material, mass = 1.0,
            position = Vec2(0.05, 2.0), velocity = Vec2(-1.0, 0.0),
        )
        val next = advance(PhysicsWorld.create(
            Scenario(SCENARIO_SCHEMA_VERSION, ChaosRuleset.MVP.engineVersion, bodies = listOf(a, b)),
        ))
        assertEquals(-1.0, next.bodies.first { it.id == 10 }.velocity.x, 1e-9)
        assertEquals(1.0, next.bodies.first { it.id == 20 }.velocity.x, 1e-9)
    }

    @Test
    fun offCentreDynamicBoxCollisionTransfersAngularVelocity() {
        val material = Material(0.8, 0.4)
        val a = Body.dynamic(
            id = 10, shape = Box(0.05, 0.05), material = material, mass = 1.0,
            position = Vec2(-0.05, 0.0), velocity = Vec2(1.0, 0.0),
        )
        val b = Body.dynamic(
            id = 20, shape = Box(0.05, 0.05), material = material, mass = 1.0,
            position = Vec2(0.05, 0.02), velocity = Vec2(-1.0, 0.0),
        )
        val next = advance(PhysicsWorld.create(
            Scenario(SCENARIO_SCHEMA_VERSION, ChaosRuleset.MVP.engineVersion, bodies = listOf(a, b)),
        ))
        assertTrue(abs(next.bodies.first { it.id == 10 }.angularVelocity) > 0.0)
        assertTrue(abs(next.bodies.first { it.id == 20 }.angularVelocity) > 0.0)
    }

    @Test
    fun dynamicBoxReboundsFromStaticOrientedBox() {
        val material = Material(1.0, 0.0)
        val moving = Body.dynamic(
            id = 1, shape = Box(0.05, 0.05), material = material, mass = 1.0,
            position = Vec2(-0.10, 2.0), velocity = Vec2(1.0, 0.0),
        )
        val wall = Body.static(
            id = 2, shape = Box(0.05, 0.5), material = material,
            position = Vec2(0.0, 2.0), rotation = Rotation.IDENTITY,
        )
        val next = advance(PhysicsWorld.create(
            Scenario(SCENARIO_SCHEMA_VERSION, ChaosRuleset.MVP.engineVersion, bodies = listOf(wall, moving)),
        ))
        assertTrue("Dynamic box should rebound from the static oriented box", next.bodies.first { it.id == 1 }.velocity.x < 0.0)
    }

    @Test
    fun speculativeDynamicBoxImpactReboundsWithinTheTick() {
        val material = Material(1.0, 0.0)
        val a = Body.dynamic(
            id = 10, shape = Box(0.05, 0.05), material = material, mass = 1.0,
            position = Vec2(-0.13, 2.0), velocity = Vec2(19.9, 0.0),
        )
        val b = Body.dynamic(
            id = 20, shape = Box(0.05, 0.05), material = material, mass = 1.0,
            position = Vec2(0.13, 2.0), velocity = Vec2(-19.9, 0.0),
        )
        val next = advance(PhysicsWorld.create(
            Scenario(SCENARIO_SCHEMA_VERSION, ChaosRuleset.MVP.engineVersion, bodies = listOf(a, b)),
        ))
        assertTrue(next.bodies.first { it.id == 10 }.velocity.x < -19.8)
        assertTrue(next.bodies.first { it.id == 20 }.velocity.x > 19.8)
    }

    @Test
    fun overlappingDynamicBoxesAreSeparatedByBoundedProjection() {
        val material = Material(0.0, 0.0)
        val a = Body.dynamic(
            id = 10, shape = Box(0.05, 0.05), material = material, mass = 1.0,
            position = Vec2(-0.045, 2.0),
        )
        val b = Body.dynamic(
            id = 20, shape = Box(0.05, 0.05), material = material, mass = 1.0,
            position = Vec2(0.045, 2.0),
        )
        val next = advance(PhysicsWorld.create(
            Scenario(SCENARIO_SCHEMA_VERSION, ChaosRuleset.MVP.engineVersion, bodies = listOf(a, b)),
        ))
        val separation = next.bodies.first { it.id == 20 }.position.x -
            next.bodies.first { it.id == 10 }.position.x
        assertTrue("Projection should remove the 0.01 m overlap", separation >= 0.099)
        assertTrue("Projection must respect its per-tick correction limit", separation <= 0.101)
    }

    @Test
    fun dynamicBoxPairReplayIsDeterministic() {
        val material = Material(0.7, 0.3)
        val first = Body.dynamic(
            id = 10, shape = Box(0.05, 0.05), material = material, mass = 1.0,
            position = Vec2(-0.05, 2.0), velocity = Vec2(1.0, 0.0),
        )
        val second = Body.dynamic(
            id = 20, shape = Box(0.05, 0.05), material = material, mass = 1.0,
            position = Vec2(0.05, 2.02), velocity = Vec2(-1.0, 0.0),
        )
        var a = PhysicsWorld.create(Scenario(
            SCENARIO_SCHEMA_VERSION, ChaosRuleset.MVP.engineVersion, bodies = listOf(first, second),
        ))
        var b = PhysicsWorld.create(Scenario(
            SCENARIO_SCHEMA_VERSION, ChaosRuleset.MVP.engineVersion, bodies = listOf(second, first),
        ))
        repeat(120) {
            a = advance(a)
            b = advance(b)
        }
        assertEquals(a.stateHash(), b.stateHash())
        assertEquals(a.bodies, b.bodies)
    }

    @Test
    fun dynamicCircleTransfersVelocityToDynamicBoxInElasticSideCollision() {
        val material = Material(1.0, 0.0)
        val circle = Body.dynamic(
            id = 10, shape = Circle(0.05), material = material, mass = 1.0,
            position = Vec2(-0.10, 2.0), velocity = Vec2(1.0, 0.0),
        )
        val box = Body.dynamic(
            id = 20, shape = Box(0.05, 0.05), material = material, mass = 1.0,
            position = Vec2(0.0, 2.0),
        )
        val next = advance(PhysicsWorld.create(
            Scenario(SCENARIO_SCHEMA_VERSION, ChaosRuleset.MVP.engineVersion, bodies = listOf(box, circle)),
        ))
        assertEquals(0.0, next.bodies.first { it.id == 10 }.velocity.x, 1e-9)
        assertEquals(1.0, next.bodies.first { it.id == 20 }.velocity.x, 1e-9)
    }

    @Test
    fun offCentreDynamicCircleBoxFrictionTransfersAngularVelocityToBothBodies() {
        val material = Material(0.8, 0.8)
        val circle = Body.dynamic(
            id = 10, shape = Circle(0.05), material = material, mass = 1.0,
            position = Vec2(-0.10, 0.03), velocity = Vec2(1.0, 1.0),
        )
        val box = Body.dynamic(
            id = 20, shape = Box(0.05, 0.05), material = material, mass = 1.0,
            position = Vec2.ZERO,
        )
        val next = advance(PhysicsWorld.create(
            Scenario(SCENARIO_SCHEMA_VERSION, ChaosRuleset.MVP.engineVersion, bodies = listOf(circle, box)),
        ))
        assertTrue(abs(next.bodies.first { it.id == 10 }.angularVelocity) > 0.0)
        assertTrue(abs(next.bodies.first { it.id == 20 }.angularVelocity) > 0.0)
    }

    @Test
    fun overlappingDynamicCircleBoxPairIsSeparatedByMassWeightedProjection() {
        val material = Material(0.0, 0.0)
        val circle = Body.dynamic(
            id = 10, shape = Circle(0.05), material = material, mass = 1.0,
            position = Vec2(-0.095, 2.0),
        )
        val box = Body.dynamic(
            id = 20, shape = Box(0.05, 0.05), material = material, mass = 1.0,
            position = Vec2.ZERO + Vec2(0.0, 2.0),
        )
        val next = advance(PhysicsWorld.create(
            Scenario(SCENARIO_SCHEMA_VERSION, ChaosRuleset.MVP.engineVersion, bodies = listOf(circle, box)),
        ))
        val circlePosition = next.bodies.first { it.id == 10 }.position.x
        val boxPosition = next.bodies.first { it.id == 20 }.position.x
        assertTrue("Projection should separate both dynamic bodies", boxPosition - circlePosition >= 0.099)
    }

    @Test
    fun mixedDynamicCircleBoxReplayIsDeterministic() {
        val material = Material(0.7, 0.3)
        val circle = Body.dynamic(
            id = 10, shape = Circle(0.05), material = material, mass = 1.0,
            position = Vec2(-0.10, 2.0), velocity = Vec2(1.0, 0.4),
        )
        val box = Body.dynamic(
            id = 20, shape = Box(0.05, 0.05), material = material, mass = 1.0,
            position = Vec2.ZERO + Vec2(0.0, 2.0), velocity = Vec2.ZERO,
        )
        var a = PhysicsWorld.create(Scenario(
            SCENARIO_SCHEMA_VERSION, ChaosRuleset.MVP.engineVersion, bodies = listOf(circle, box),
        ))
        var b = PhysicsWorld.create(Scenario(
            SCENARIO_SCHEMA_VERSION, ChaosRuleset.MVP.engineVersion, bodies = listOf(box, circle),
        ))
        repeat(120) {
            a = advance(a)
            b = advance(b)
        }
        assertEquals(a.stateHash(), b.stateHash())
        assertEquals(a.bodies, b.bodies)
    }

    @Test
    fun energyLedgerAccountsForFreeFlightGravityAndSeparateDiagnosticHash() {
        val body = Body.dynamic(
            id = 1, shape = Circle(0.05), material = Material(0.0, 0.0), mass = 1.0,
            position = Vec2(0.0, 2.0),
        )
        val initial = PhysicsWorld.create(Scenario(
            SCENARIO_SCHEMA_VERSION, ChaosRuleset.MVP.engineVersion, bodies = listOf(body),
        ))
        val next = advance(initial)
        val ledger = next.energyLedger
        assertEquals(1L, ledger.completedTicks)
        assertTrue("Gravity should perform positive work during downward drift", ledger.gravityWorkJ > 0.0)
        assertEquals(0.0, ledger.actualContactImpulseDeltaJ, 1e-12)
        assertEquals(0.0, ledger.speculativeConstraintDeltaJ, 1e-12)
        assertEquals(0.0, ledger.projectionPotentialDeltaJ, 1e-12)
        assertEquals(0.0, ledger.actuatorWorkJ, 1e-12)
        assertEquals(0.0, ledger.integratorResidualJ, 1e-12)
        assertEquals(next.stateHash(), StateHash.sha256State(next.tick, next.bodies, next.ruleset))
        assertEquals(next.diagnosticHash(), StateHash.sha256EnergyLedger(ledger))
        assertNotEquals(initial.diagnosticHash(), next.diagnosticHash())
    }

    @Test
    fun energyLedgerSeparatesActualAndSpeculativeContactImpulseDeltas() {
        val actualMaterial = Material(0.3, 0.0)
        val a = Body.dynamic(
            id = 1, shape = Circle(0.05), material = actualMaterial, mass = 1.0,
            position = Vec2(-0.049, 2.0), velocity = Vec2(1.0, 0.0),
        )
        val b = Body.dynamic(
            id = 2, shape = Circle(0.05), material = actualMaterial, mass = 1.0,
            position = Vec2(0.049, 2.0), velocity = Vec2(-1.0, 0.0),
        )
        val actual = advance(PhysicsWorld.create(Scenario(
            SCENARIO_SCHEMA_VERSION, ChaosRuleset.MVP.engineVersion, bodies = listOf(a, b),
        ))).energyLedger
        assertTrue("Actual inelastic contact should remove kinetic energy", actual.actualContactImpulseDeltaJ < 0.0)
        assertEquals(0.0, actual.speculativeConstraintDeltaJ, 1e-12)

        val speculativeMaterial = Material(0.0, 0.0)
        val c = Body.dynamic(
            id = 3, shape = Circle(0.05), material = speculativeMaterial, mass = 1.0,
            position = Vec2(-0.0505, 2.0), velocity = Vec2(0.3, 0.0),
        )
        val d = Body.dynamic(
            id = 4, shape = Circle(0.05), material = speculativeMaterial, mass = 1.0,
            position = Vec2(0.0505, 2.0), velocity = Vec2(-0.3, 0.0),
        )
        val speculative = advance(PhysicsWorld.create(Scenario(
            SCENARIO_SCHEMA_VERSION, ChaosRuleset.MVP.engineVersion, bodies = listOf(c, d),
        ))).energyLedger
        assertEquals(0.0, speculative.actualContactImpulseDeltaJ, 1e-12)
        assertTrue("Separated speculative constraint should be accounted separately", speculative.speculativeConstraintDeltaJ < 0.0)
    }

    @Test
    fun energyLedgerRecordsPotentialChangeFromPositionProjection() {
        val platform = Body.static(
            id = 1, shape = Box(1.0, 0.05), material = Material(0.0, 0.0), position = Vec2.ZERO,
        )
        val circle = Body.dynamic(
            id = 2, shape = Circle(0.05), material = Material(0.0, 0.0), mass = 1.0,
            position = Vec2(0.0, 0.09),
        )
        val next = advance(PhysicsWorld.create(Scenario(
            SCENARIO_SCHEMA_VERSION, ChaosRuleset.MVP.engineVersion, bodies = listOf(platform, circle),
        )))
        assertTrue("Upward projection should increase gravitational potential", next.energyLedger.projectionPotentialDeltaJ > 0.0)
    }

    @Test
    fun rejectedTickDoesNotAdvanceEnergyLedger() {
        val initial = world(initialVelocity = Vec2(0.0, -20.0))
        val rejected = initial.step()
        if (rejected is StepResult.Advanced) throw AssertionError("Expected an intentionally invalid test world to fail")
        assertEquals(0L, (rejected as StepResult.Rejected).world.energyLedger.completedTicks)
    }

    @Test
    fun differentTicksProduceDifferentCommittedStateHashes() {
        val initial = world()
        val once = advance(initial)
        assertNotEquals(initial.stateHash(), once.stateHash())
    }
}
