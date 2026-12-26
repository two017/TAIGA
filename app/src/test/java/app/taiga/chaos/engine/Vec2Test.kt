package app.taiga.chaos.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import java.lang.Double.doubleToRawLongBits

class Vec2Test {
    @Test
    fun arithmeticAndProductsAreExactForSimpleInputs() {
        val a = Vec2(3.0, 4.0)
        val b = Vec2(1.0, -2.0)

        assertEquals(Vec2(4.0, 2.0), a + b)
        assertEquals(Vec2(2.0, 6.0), a - b)
        assertEquals(Vec2(-3.0, -4.0), -a)
        assertEquals(Vec2(6.0, 8.0), a * 2.0)
        assertEquals(Vec2(1.5, 2.0), a / 2.0)
        assertEquals(-5.0, a dot b, 0.0)
        assertEquals(-10.0, a.cross(b), 0.0)
        assertEquals(25.0, a.lengthSquared, 0.0)
        assertEquals(5.0, a.length, 0.0)
    }

    @Test
    fun signedZeroIsCanonicalizedForInputsAndOperations() {
        val canonical = Vec2(-0.0, -0.0)
        assertEquals(0L, doubleToRawLongBits(canonical.x))
        assertEquals(0L, doubleToRawLongBits(canonical.y))
        assertEquals(Vec2.ZERO, canonical)
        assertEquals(Vec2.ZERO.hashCode(), canonical.hashCode())

        val product = Vec2(1.0, -1.0) * -0.0
        assertEquals(0L, doubleToRawLongBits(product.x))
        assertEquals(0L, doubleToRawLongBits(product.y))

        val negatedZero = -Vec2.ZERO
        assertEquals(0L, doubleToRawLongBits(negatedZero.x))
        assertEquals(0L, doubleToRawLongBits(negatedZero.y))

        val difference = Vec2(1.5, -2.0) - Vec2(1.5, -2.0)
        assertEquals(0L, doubleToRawLongBits(difference.x))
        assertEquals(0L, doubleToRawLongBits(difference.y))
    }

    @Test
    fun equalityAndHashIgnoreSignedZero() {
        val positive = Vec2(1.25, 0.0)
        val negative = Vec2(1.25, -0.0)

        assertEquals(positive, negative)
        assertEquals(positive.hashCode(), negative.hashCode())
        assertNotEquals(positive, Vec2(1.25, 1.0))
    }

    @Test
    fun invalidScalarsAreRejected() {
        assertThrows(IllegalArgumentException::class.java) { Vec2(Double.NaN, 0.0) }
        assertThrows(IllegalArgumentException::class.java) { Vec2(0.0, Double.POSITIVE_INFINITY) }
        assertThrows(IllegalArgumentException::class.java) { Vec2(Double.NEGATIVE_INFINITY, 0.0) }
        assertThrows(IllegalArgumentException::class.java) { Vec2(1.0, 0.0) / 0.0 }
        assertThrows(IllegalArgumentException::class.java) { Vec2(1.0, 0.0) * Double.NaN }
        assertThrows(IllegalArgumentException::class.java) { requireFinite(Double.POSITIVE_INFINITY, "x") }
        assertEquals(0L, doubleToRawLongBits(canonicalZero(-0.0)))
        assertEquals(0.25, requireFinite(0.25, "x"), 0.0)
    }
}
