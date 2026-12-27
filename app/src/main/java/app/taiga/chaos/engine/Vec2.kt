package app.taiga.chaos.engine

import kotlin.math.sqrt

/** Validates a finite scalar and canonicalizes both signed zeroes to positive zero. */
fun canonicalZero(value: Double): Double {
    require(value.isFinite()) { "Numeric value must be finite, was $value" }
    return if (value == 0.0) 0.0 else value
}

/** Validates a finite scalar without changing its value. */
fun requireFinite(value: Double, name: String = "value"): Double {
    require(value.isFinite()) { "$name must be finite, was $value" }
    return value
}

/** Immutable 2D vector backed by finite, canonical-zero doubles. */
class Vec2 private constructor(xInput: Double, yInput: Double) {
    val x: Double = canonicalZero(xInput)
    val y: Double = canonicalZero(yInput)

    operator fun plus(other: Vec2): Vec2 = Vec2(x + other.x, y + other.y)

    operator fun minus(other: Vec2): Vec2 = Vec2(x - other.x, y - other.y)

    operator fun unaryMinus(): Vec2 = Vec2(-x, -y)

    operator fun times(scalar: Double): Vec2 {
        requireFinite(scalar, "scalar")
        return Vec2(x * scalar, y * scalar)
    }

    operator fun div(scalar: Double): Vec2 {
        requireFinite(scalar, "divisor")
        require(scalar != 0.0) { "Division by zero is not allowed" }
        return Vec2(x / scalar, y / scalar)
    }

    infix fun dot(other: Vec2): Double = requireFinite(x * other.x + y * other.y, "dot product")

    /** 2D scalar cross product: x * other.y - y * other.x. */
    fun cross(other: Vec2): Double = requireFinite(x * other.y - y * other.x, "cross product")

    val lengthSquared: Double
        get() = requireFinite(x * x + y * y, "length squared")

    val length: Double
        get() = requireFinite(sqrt(lengthSquared), "length")

    override fun equals(other: Any?): Boolean =
        this === other || (other is Vec2 && x == other.x && y == other.y)

    override fun hashCode(): Int = 31 * x.hashCode() + y.hashCode()

    override fun toString(): String = "Vec2(x=$x, y=$y)"

    companion object {
        val ZERO: Vec2 = Vec2(0.0, 0.0)

        operator fun invoke(x: Double, y: Double): Vec2 = Vec2(x, y)
    }
}
