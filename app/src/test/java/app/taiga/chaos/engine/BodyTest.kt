package app.taiga.chaos.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.Double.doubleToRawLongBits
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

class BodyTest {
    private val material = Material(0.25, 0.4)

    @Test
    fun numericContractConstantsAreFixed() {
        assertEquals(1.0 / 240.0, DT, 0.0)
        assertEquals(0.0, GRAVITY.x, 0.0)
        assertEquals(-9.81, GRAVITY.y, 0.0)
        assertEquals(20.0, V_MAX, 0.0)
        assertEquals(120.0, OMEGA_MAX, 0.0)
        assertEquals(0.5, DELTA_THETA_MAX, 0.0)
        assertEquals(0.25, MAX_ANGULAR_SUBSTEP, 0.0)
        assertEquals(2.0, R_CORNER_MAX, 0.0)
        assertEquals(0.01, MIN_HALF_EXTENT, 0.0)
    }

    @Test
    fun shapesEnforceBoundedExtents() {
        assertEquals(0.5, Circle(0.5).cornerRadius, 0.0)
        assertEquals(0.01, Circle(MIN_HALF_EXTENT).radius, 0.0)
        assertEquals(R_CORNER_MAX, Circle(R_CORNER_MAX).radius, 0.0)
        assertThrows(IllegalArgumentException::class.java) { Circle(0.009) }
        assertThrows(IllegalArgumentException::class.java) { Circle(2.001) }
        assertThrows(IllegalArgumentException::class.java) { Circle(Double.NaN) }

        val box = Box(0.3, 0.4)
        assertEquals(0.5, box.cornerRadius, 0.0)
        assertEquals(MIN_HALF_EXTENT, Box(MIN_HALF_EXTENT, 1.0).hx, 0.0)
        assertThrows(IllegalArgumentException::class.java) { Box(0.009, 0.5) }
        assertThrows(IllegalArgumentException::class.java) { Box(0.5, 0.009) }
        assertThrows(IllegalArgumentException::class.java) { Box(1.5, 1.5) }
        assertThrows(IllegalArgumentException::class.java) { Box(Double.POSITIVE_INFINITY, 0.5) }
    }

    @Test
    fun materialEnforcesRangesAndCanonicalizesFrictionZero() {
        assertEquals(0.0, Material(0.0, -0.0).restitution, 0.0)
        assertEquals(0.0, Material(0.0, -0.0).friction, 0.0)
        assertEquals(0L, doubleToRawLongBits(Material(0.0, -0.0).friction))
        assertEquals(Material(1.0, 0.0), Material(1.0, -0.0))

        assertThrows(IllegalArgumentException::class.java) { Material(-0.01, 0.0) }
        assertThrows(IllegalArgumentException::class.java) { Material(1.01, 0.0) }
        assertThrows(IllegalArgumentException::class.java) { Material(0.5, -0.01) }
        assertThrows(IllegalArgumentException::class.java) { Material(Double.NaN, 0.0) }
        assertThrows(IllegalArgumentException::class.java) { Material(0.5, Double.POSITIVE_INFINITY) }
    }

    @Test
    fun inertiaAndInverseMassFollowTheApprovedFormulas() {
        val circle = Body.dynamic(
            id = 1,
            shape = Circle(0.5),
            material = material,
            mass = 2.0,
        )
        assertEquals(0.25, circle.inertia, 0.0)
        assertEquals(4.0, circle.inverseInertia, 0.0)
        assertEquals(0.5, circle.inverseMass, 0.0)
        assertEquals(false, circle.isStatic)

        val box = Body.dynamic(
            id = 2,
            shape = Box(0.3, 0.4),
            material = material,
            mass = 3.0,
        )
        assertEquals(0.25, box.inertia, 0.0)
        assertEquals(4.0, box.inverseInertia, 0.0)
        assertEquals(1.0 / 3.0, box.inverseMass, 0.0)

        val fixed = Body.static(
            id = 3,
            shape = Box(1.0, 0.5),
            material = material,
        )
        assertTrue(fixed.isStatic)
        assertEquals(0.0, fixed.mass, 0.0)
        assertEquals(0.0, fixed.inverseMass, 0.0)
        assertEquals(0.0, fixed.inertia, 0.0)
        assertEquals(0.0, fixed.inverseInertia, 0.0)
        assertEquals(Vec2.ZERO, fixed.velocity)
        assertEquals(0.0, fixed.angularVelocity, 0.0)
    }

    @Test
    fun bodyFactoriesEnforceIdsAndMotionEnvelopes() {
        assertThrows(IllegalArgumentException::class.java) {
            Body.dynamic(-1, Circle(0.5), material, 1.0)
        }
        assertThrows(IllegalArgumentException::class.java) {
            Body.dynamic(0, Circle(0.5), material, 0.0)
        }
        assertThrows(IllegalArgumentException::class.java) {
            Body.dynamic(0, Circle(0.5), material, Double.NaN)
        }
        assertThrows(IllegalArgumentException::class.java) {
            Body.dynamic(0, Circle(0.5), material, 1.0, velocity = Vec2(20.001, 0.0))
        }
        assertThrows(IllegalArgumentException::class.java) {
            Body.dynamic(0, Circle(0.5), material, 1.0, angularVelocity = 120.001)
        }

        val atLinearLimit = Body.dynamic(
            id = 0,
            shape = Circle(0.5),
            material = material,
            mass = 1.0,
            velocity = Vec2(V_MAX, 0.0),
            angularVelocity = OMEGA_MAX,
        )
        assertEquals(V_MAX, atLinearLimit.velocity.length, 0.0)
        assertEquals(OMEGA_MAX, atLinearLimit.angularVelocity, 0.0)
    }

    @Test
    fun rotationValidatesUnitLengthAndCanonicalizesSignedZero() {
        val rotation = Rotation(0.6, 0.8)
        assertEquals(0.6, rotation.c, 0.0)
        assertEquals(0.8, rotation.s, 0.0)
        assertEquals(0L, doubleToRawLongBits(Rotation(-0.0, 1.0).c))
        assertEquals(Rotation.IDENTITY, Rotation(1.0, -0.0))

        val fromVector = Rotation.fromVector(3.0, 4.0)
        assertEquals(0.6, fromVector.c, 0.0)
        assertEquals(0.8, fromVector.s, 0.0)

        assertThrows(IllegalArgumentException::class.java) { Rotation(1.0, 1.0) }
        assertThrows(IllegalArgumentException::class.java) { Rotation(Double.NaN, 1.0) }
        assertThrows(IllegalArgumentException::class.java) { Rotation.fromVector(0.0, 0.0) }
    }

    @Test
    fun boundedPolynomialRotationMatchesTrigonometricReference() {
        val theta = 0.7
        val start = Rotation(cos(theta), sin(theta))
        val delta = 0.015
        val next = start.rotated(delta)

        val expectedC = cos(theta + delta)
        val expectedS = sin(theta + delta)
        assertEquals(expectedC, next.c, 1e-14)
        assertEquals(expectedS, next.s, 1e-14)
        assertEquals(1.0, next.c * next.c + next.s * next.s, 1e-15)

        val negative = start.rotated(-delta)
        assertEquals(cos(theta - delta), negative.c, 1e-14)
        assertEquals(sin(theta - delta), negative.s, 1e-14)

        val zero = start.rotated(0.0)
        assertTrue(zero === start)
    }

    @Test
    fun rotationRejectsDisplacementsOutsideTheSupportedEnvelope() {
        val start = Rotation(0.6, 0.8)
        val atPositiveLimit = start.rotated(DELTA_THETA_MAX)
        val atNegativeLimit = start.rotated(-DELTA_THETA_MAX)

        assertTrue(abs(atPositiveLimit.c * atPositiveLimit.c + atPositiveLimit.s * atPositiveLimit.s - 1.0) <= 1e-12)
        assertTrue(abs(atNegativeLimit.c * atNegativeLimit.c + atNegativeLimit.s * atNegativeLimit.s - 1.0) <= 1e-12)
        assertThrows(IllegalArgumentException::class.java) {
            start.rotated(Math.nextUp(DELTA_THETA_MAX))
        }
        assertThrows(IllegalArgumentException::class.java) {
            start.rotated(Math.nextDown(-DELTA_THETA_MAX))
        }
        assertThrows(IllegalArgumentException::class.java) { start.rotated(Double.NaN) }
        assertThrows(IllegalArgumentException::class.java) { start.rotated(Double.POSITIVE_INFINITY) }
    }

    @Test
    fun maximumAngularTickUsesTwoBoundedSubsteps() {
        val rotated = Rotation.IDENTITY.rotated(DELTA_THETA_MAX)
        assertEquals(cos(DELTA_THETA_MAX), rotated.c, 1e-6)
        assertEquals(sin(DELTA_THETA_MAX), rotated.s, 1e-6)
        assertEquals(1.0, rotated.c * rotated.c + rotated.s * rotated.s, 1e-14)
        assertThrows(IllegalArgumentException::class.java) {
            Rotation.IDENTITY.rotated(Math.nextUp(DELTA_THETA_MAX))
        }
    }

    @Test
    fun repeatedRotationRemainsNormalized() {
        var rotation = Rotation.IDENTITY
        repeat(5000) {
            rotation = rotation.rotated(DELTA_THETA_MAX)
            assertEquals(1.0, rotation.c * rotation.c + rotation.s * rotation.s, 1e-12)
        }
    }
}
