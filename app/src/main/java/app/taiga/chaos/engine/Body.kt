package app.taiga.chaos.engine

import kotlin.math.abs
import kotlin.math.sqrt

const val DT = 1.0 / 240.0
const val GRAVITY_MAGNITUDE = 9.81
const val V_MAX = 20.0
const val OMEGA_MAX = 120.0
const val DELTA_THETA_MAX = 0.5
const val R_CORNER_MAX = 2.0
const val MIN_HALF_EXTENT = 0.01

val GRAVITY: Vec2 = Vec2(0.0, -GRAVITY_MAGNITUDE)

private const val UNIT_LENGTH_TOLERANCE = 1e-9

/**
 * Unit orientation represented by (c, s) = (cos(theta), sin(theta)).
 * No trigonometric functions are used at runtime.
 */
class Rotation private constructor(cInput: Double, sInput: Double) {
    val c: Double = canonicalZero(cInput)
    val s: Double = canonicalZero(sInput)

    init {
        val normSquared = c * c + s * s
        require(normSquared.isFinite() && abs(normSquared - 1.0) <= UNIT_LENGTH_TOLERANCE) {
            "Rotation must be a unit pair, got length squared $normSquared"
        }
    }

    /**
     * Bounded polynomial rotation update. The full-tick displacement is limited
     * to 0.5 rad and deterministically split into one or two steps no larger
     * than 0.25 rad. Inputs outside the operating envelope are rejected.
     */
    fun rotated(deltaTheta: Double): Rotation {
        requireFinite(deltaTheta, "deltaTheta")
        require(abs(deltaTheta) <= DELTA_THETA_MAX) {
            "Angular displacement $deltaTheta exceeds the supported envelope $DELTA_THETA_MAX"
        }
        if (deltaTheta == 0.0) return this

        val substeps = if (abs(deltaTheta) <= MAX_ANGULAR_SUBSTEP) 1 else 2
        val d = deltaTheta / substeps
        var currentC = c
        var currentS = s
        repeat(substeps) {
            val d2 = d * d
            val d3 = d2 * d
            val d4 = d2 * d2
            val d5 = d4 * d
            val cDelta = 1.0 - d2 / 2.0 + d4 / 24.0
            val sDelta = d - d3 / 6.0 + d5 / 120.0
            val nextC = currentC * cDelta - currentS * sDelta
            val nextS = currentS * cDelta + currentC * sDelta
            val length = sqrt(nextC * nextC + nextS * nextS)
            require(length.isFinite() && length > 0.0) {
                "Rotation update produced an invalid orientation length"
            }
            currentC = canonicalZero(nextC / length)
            currentS = canonicalZero(nextS / length)
        }
        return Rotation(currentC, currentS)
    }

    override fun equals(other: Any?): Boolean =
        this === other || (other is Rotation && c == other.c && s == other.s)

    override fun hashCode(): Int = 31 * c.hashCode() + s.hashCode()

    override fun toString(): String = "Rotation(c=$c, s=$s)"

    companion object {
        val IDENTITY: Rotation = Rotation(1.0, 0.0)

        operator fun invoke(c: Double, s: Double): Rotation = Rotation(c, s)

        /** Builds a normalized rotation from a non-zero direction vector. */
        fun fromVector(x: Double, y: Double): Rotation {
            val vx = canonicalZero(x)
            val vy = canonicalZero(y)
            val length = sqrt(vx * vx + vy * vy)
            require(length.isFinite() && length > 0.0) {
                "Rotation direction must have finite, positive length"
            }
            return Rotation(vx / length, vy / length)
        }
    }
}

sealed class Shape {
    abstract val cornerRadius: Double

    data class Circle(val radius: Double) : Shape() {
        init {
            requireFinite(radius, "circle radius")
            require(radius >= MIN_HALF_EXTENT) {
                "Circle radius $radius is below the supported minimum $MIN_HALF_EXTENT"
            }
            require(radius <= R_CORNER_MAX) {
                "Circle radius $radius exceeds the supported maximum $R_CORNER_MAX"
            }
        }

        override val cornerRadius: Double
            get() = radius
    }

    data class Box(val hx: Double, val hy: Double) : Shape() {
        init {
            requireFinite(hx, "box hx")
            requireFinite(hy, "box hy")
            require(hx >= MIN_HALF_EXTENT) {
                "Box hx $hx is below the supported minimum $MIN_HALF_EXTENT"
            }
            require(hy >= MIN_HALF_EXTENT) {
                "Box hy $hy is below the supported minimum $MIN_HALF_EXTENT"
            }
            val radius = sqrt(hx * hx + hy * hy)
            require(radius.isFinite() && radius <= R_CORNER_MAX) {
                "Box corner radius $radius exceeds the supported maximum $R_CORNER_MAX"
            }
        }

        override val cornerRadius: Double
            get() = sqrt(hx * hx + hy * hy)
    }
}

typealias Circle = Shape.Circle
typealias Box = Shape.Box

class Material private constructor(
    val restitution: Double,
    val friction: Double,
) {
    init {
        requireFinite(restitution, "restitution")
        requireFinite(friction, "friction")
        require(restitution in 0.0..1.0) {
            "Restitution must be in [0, 1], was $restitution"
        }
        require(friction >= 0.0) {
            "Friction must be nonnegative, was $friction"
        }
    }

    override fun equals(other: Any?): Boolean =
        this === other || (other is Material && restitution == other.restitution && friction == other.friction)

    override fun hashCode(): Int = 31 * restitution.hashCode() + friction.hashCode()

    override fun toString(): String = "Material(restitution=$restitution, friction=$friction)"

    companion object {
        operator fun invoke(restitution: Double, friction: Double): Material =
            Material(canonicalZero(restitution), canonicalZero(friction))
    }
}

/** Immutable rigid body with validated mass properties and motion state. */
class Body private constructor(
    val id: Int,
    val shape: Shape,
    val material: Material,
    val position: Vec2,
    val velocity: Vec2,
    val rotation: Rotation,
    val angularVelocity: Double,
    val isStatic: Boolean,
    val mass: Double,
    val inverseMass: Double,
    val inertia: Double,
    val inverseInertia: Double,
) {
    init {
        require(id >= 0) { "Body id must be nonnegative, was $id" }
        requireFinite(angularVelocity, "angular velocity")
        require(abs(angularVelocity) <= OMEGA_MAX) {
            "Angular velocity $angularVelocity exceeds the supported envelope $OMEGA_MAX"
        }
        require(abs(angularVelocity * DT) <= DELTA_THETA_MAX) {
            "Angular displacement ${angularVelocity * DT} exceeds the supported envelope $DELTA_THETA_MAX"
        }
        require(velocity.length <= V_MAX) {
            "Velocity magnitude ${velocity.length} exceeds the supported envelope $V_MAX"
        }
        requireFinite(mass, "mass")
        requireFinite(inverseMass, "inverse mass")
        requireFinite(inertia, "inertia")
        requireFinite(inverseInertia, "inverse inertia")

        if (isStatic) {
            require(velocity == Vec2.ZERO) { "Static body must have zero velocity" }
            require(angularVelocity == 0.0) { "Static body must have zero angular velocity" }
            require(mass == 0.0 && inverseMass == 0.0) {
                "Static body must have zero mass and inverse mass"
            }
            require(inertia == 0.0 && inverseInertia == 0.0) {
                "Static body must have zero inertia and inverse inertia"
            }
        } else {
            require(mass > 0.0) { "Dynamic body mass must be positive, was $mass" }
            require(inverseMass > 0.0) { "Dynamic body inverse mass must be positive" }
            require(inertia > 0.0) { "Dynamic body inertia must be positive" }
            require(inverseInertia > 0.0) { "Dynamic body inverse inertia must be positive" }
        }
    }

    internal fun withMotion(
        position: Vec2,
        velocity: Vec2,
        rotation: Rotation = this.rotation,
        angularVelocity: Double = this.angularVelocity,
    ): Body {
        require(!isStatic) { "Static body motion cannot be changed" }
        return Body(
            id = id,
            shape = shape,
            material = material,
            position = position,
            velocity = velocity,
            rotation = rotation,
            angularVelocity = canonicalZero(angularVelocity),
            isStatic = false,
            mass = mass,
            inverseMass = inverseMass,
            inertia = inertia,
            inverseInertia = inverseInertia,
        )
    }

    override fun equals(other: Any?): Boolean =
        this === other || (other is Body &&
            id == other.id &&
            shape == other.shape &&
            material == other.material &&
            position == other.position &&
            velocity == other.velocity &&
            rotation == other.rotation &&
            angularVelocity == other.angularVelocity &&
            isStatic == other.isStatic &&
            mass == other.mass &&
            inverseMass == other.inverseMass &&
            inertia == other.inertia &&
            inverseInertia == other.inverseInertia)

    override fun hashCode(): Int {
        var result = id
        result = 31 * result + shape.hashCode()
        result = 31 * result + material.hashCode()
        result = 31 * result + position.hashCode()
        result = 31 * result + velocity.hashCode()
        result = 31 * result + rotation.hashCode()
        result = 31 * result + angularVelocity.hashCode()
        result = 31 * result + isStatic.hashCode()
        result = 31 * result + mass.hashCode()
        result = 31 * result + inverseMass.hashCode()
        result = 31 * result + inertia.hashCode()
        result = 31 * result + inverseInertia.hashCode()
        return result
    }

    override fun toString(): String =
        "Body(id=$id, shape=$shape, position=$position, velocity=$velocity, rotation=$rotation, " +
            "angularVelocity=$angularVelocity, isStatic=$isStatic, mass=$mass, inertia=$inertia)"

    companion object {
        fun dynamic(
            id: Int,
            shape: Shape,
            material: Material,
            mass: Double,
            position: Vec2 = Vec2.ZERO,
            velocity: Vec2 = Vec2.ZERO,
            rotation: Rotation = Rotation.IDENTITY,
            angularVelocity: Double = 0.0,
        ): Body {
            val canonicalMass = canonicalZero(mass)
            require(canonicalMass > 0.0) { "Dynamic body mass must be positive, was $canonicalMass" }
            val omega = canonicalZero(angularVelocity)
            val inertia = when (shape) {
                is Shape.Circle -> 0.5 * canonicalMass * shape.radius * shape.radius
                is Shape.Box -> canonicalMass * (shape.hx * shape.hx + shape.hy * shape.hy) / 3.0
            }
            requireFinite(inertia, "inertia")
            require(inertia > 0.0) { "Dynamic body inertia must be positive" }
            val inverseMass = 1.0 / canonicalMass
            val inverseInertia = 1.0 / inertia
            require(inverseMass.isFinite() && inverseMass > 0.0) {
                "Dynamic body inverse mass is not representable"
            }
            require(inverseInertia.isFinite() && inverseInertia > 0.0) {
                "Dynamic body inverse inertia is not representable"
            }
            return Body(
                id = id,
                shape = shape,
                material = material,
                position = position,
                velocity = velocity,
                rotation = rotation,
                angularVelocity = omega,
                isStatic = false,
                mass = canonicalMass,
                inverseMass = inverseMass,
                inertia = inertia,
                inverseInertia = inverseInertia,
            )
        }

        fun static(
            id: Int,
            shape: Shape,
            material: Material,
            position: Vec2 = Vec2.ZERO,
            rotation: Rotation = Rotation.IDENTITY,
        ): Body = Body(
            id = id,
            shape = shape,
            material = material,
            position = position,
            velocity = Vec2.ZERO,
            rotation = rotation,
            angularVelocity = 0.0,
            isStatic = true,
            mass = 0.0,
            inverseMass = 0.0,
            inertia = 0.0,
            inverseInertia = 0.0,
        )
    }
}
