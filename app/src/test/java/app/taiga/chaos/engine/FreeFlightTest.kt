package app.taiga.chaos.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Test
import kotlin.math.cos
import kotlin.math.sin

class FreeFlightTest {
    private val material = Material(0.2, 0.5)

    private fun dynamicBody(
        id: Int = 0,
        position: Vec2 = Vec2(-1.25, 3.5),
        velocity: Vec2 = Vec2(2.0, 4.0),
        rotation: Rotation = Rotation.IDENTITY,
        angularVelocity: Double = 0.0,
        mass: Double = 1.5,
        shape: Shape = Circle(0.5),
    ) = Body.dynamic(
        id = id,
        shape = shape,
        material = material,
        mass = mass,
        position = position,
        velocity = velocity,
        rotation = rotation,
        angularVelocity = angularVelocity,
    )

    @Test
    fun oneStepUsesTwoGravityHalfKicks() {
        val initialPosition = Vec2(-1.25, 3.5)
        val initialVelocity = Vec2(2.0, 4.0)
        val body = dynamicBody(position = initialPosition, velocity = initialVelocity)

        val next = FreeFlight.step(body)
        val halfKick = GRAVITY * (0.5 * DT)
        val expectedPosition = initialPosition + (initialVelocity + halfKick) * DT
        val expectedVelocity = initialVelocity + halfKick + halfKick

        assertEquals(expectedPosition.x, next.position.x, 1e-15)
        assertEquals(expectedPosition.y, next.position.y, 1e-15)
        assertEquals(expectedVelocity.x, next.velocity.x, 1e-15)
        assertEquals(expectedVelocity.y, next.velocity.y, 1e-15)
    }

    @Test
    fun freeFlightMatchesClosedFormConstantGravityTrajectory() {
        val initialPosition = Vec2(-1.25, 3.5)
        val initialVelocity = Vec2(2.0, 4.0)
        var body = dynamicBody(position = initialPosition, velocity = initialVelocity)

        val steps = 50
        repeat(steps) { body = FreeFlight.step(body) }

        val time = steps * DT
        val expectedX = initialPosition.x + initialVelocity.x * time
        val expectedY = initialPosition.y + initialVelocity.y * time + 0.5 * GRAVITY.y * time * time
        val expectedVx = initialVelocity.x
        val expectedVy = initialVelocity.y + GRAVITY.y * time

        assertEquals(expectedX, body.position.x, 1e-12)
        assertEquals(expectedY, body.position.y, 1e-12)
        assertEquals(expectedVx, body.velocity.x, 1e-12)
        assertEquals(expectedVy, body.velocity.y, 1e-12)
    }

    @Test
    fun rotationAdvancesByAngularVelocityTimesFixedDt() {
        val omega = 2.5
        var body = dynamicBody(rotation = Rotation.IDENTITY, angularVelocity = omega)
        val steps = 240
        repeat(steps) { body = FreeFlight.step(body) }

        val angle = omega * DT * steps
        assertEquals(cos(angle), body.rotation.c, 1e-12)
        assertEquals(sin(angle), body.rotation.s, 1e-12)
        assertEquals(1.0, body.rotation.c * body.rotation.c + body.rotation.s * body.rotation.s, 1e-14)
        assertEquals(omega, body.angularVelocity, 0.0)
    }

    @Test
    fun zeroAngularVelocityKeepsOrientationAndAngularLimitIsAccepted() {
        val startRotation = Rotation(0.6, 0.8)
        val noSpin = FreeFlight.step(dynamicBody(rotation = startRotation, angularVelocity = 0.0))
        assertSame(startRotation, noSpin.rotation)

        var spinning = dynamicBody(rotation = Rotation.IDENTITY, angularVelocity = OMEGA_MAX)
        repeat(3) { spinning = FreeFlight.step(spinning) }
        assertEquals(OMEGA_MAX, spinning.angularVelocity, 0.0)
        assertEquals(1.0, spinning.rotation.c * spinning.rotation.c + spinning.rotation.s * spinning.rotation.s, 1e-14)
    }

    @Test
    fun staticBodiesAreUnchangedAndDynamicBodiesAreImmutable() {
        val fixed = Body.static(
            id = 7,
            shape = Shape.Box(1.0, 0.5),
            material = material,
            position = Vec2(4.0, -1.0),
            rotation = Rotation(0.6, 0.8),
        )
        assertSame(fixed, FreeFlight.step(fixed))

        val original = dynamicBody()
        val next = FreeFlight.step(original)
        assertNotSame(original, next)
        assertEquals(Vec2(-1.25, 3.5), original.position)
        assertEquals(Vec2(2.0, 4.0), original.velocity)
        assertEquals(0.0, original.angularVelocity, 0.0)
        assertEquals(Rotation.IDENTITY, original.rotation)
        assertEquals(original.id, next.id)
        assertEquals(original.shape, next.shape)
        assertEquals(original.material, next.material)
        assertEquals(original.mass, next.mass, 0.0)
        assertEquals(original.inverseMass, next.inverseMass, 0.0)
        assertEquals(original.inertia, next.inertia, 0.0)
        assertEquals(original.inverseInertia, next.inverseInertia, 0.0)
    }

    @Test
    fun listStepPreservesOrderAndMapsEveryBody() {
        val bodies = listOf(dynamicBody(id = 1), dynamicBody(id = 0), Body.static(2, Shape.Circle(0.5), material))
        val next = FreeFlight.step(bodies)
        assertEquals(listOf(1, 0, 2), next.map { it.id })
        assertSame(bodies[2], next[2])
        assertEquals(Vec2(-1.25, 3.5), bodies[0].position)
        assertEquals(Vec2(-1.25, 3.5), bodies[1].position)
    }

    @Test
    fun postStepVelocityEnvelopeIsValidated() {
        val atLimit = dynamicBody(velocity = Vec2(V_MAX, 0.0))
        assertThrows(IllegalArgumentException::class.java) {
            FreeFlight.step(atLimit)
        }
    }
}
