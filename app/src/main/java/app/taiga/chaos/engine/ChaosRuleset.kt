package app.taiga.chaos.engine

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream

/** Versioned physics constants and algorithm identifiers bound to every scenario hash. */
data class ChaosRuleset(
    val schemaVersion: Int = 1,
    val engineVersion: String = "chaos-physics-1",
    val fixedDt: Double = DT,
    val gravityMagnitude: Double = GRAVITY_MAGNITUDE,
    val maxLinearSpeed: Double = V_MAX,
    val maxAngularSpeed: Double = OMEGA_MAX,
    val maxAngularDisplacement: Double = DELTA_THETA_MAX,
    val maxAngularSubstep: Double = MAX_ANGULAR_SUBSTEP,
    val maxCornerRadius: Double = R_CORNER_MAX,
    val speculativeEpsilon: Double = SPECULATIVE_EPSILON,
    val restitutionThreshold: Double = RESTITUTION_THRESHOLD,
    val velocityIterations: Int = VELOCITY_ITERATIONS,
    val positionIterations: Int = POSITION_ITERATIONS,
    val positionSlop: Double = POSITION_SLOP,
    val maxCorrectionPerContactPerIteration: Double = MAX_CORRECTION_PER_CONTACT_PER_ITERATION,
    val maxCorrectionPerBodyPerTick: Double = MAX_CORRECTION_PER_BODY_PER_TICK,
    val maxResidualPenetration: Double = MAX_RESIDUAL_PENETRATION,
    val integratorId: String = "half-gravity-kick-contact-drift-half-kick-v1",
    val collisionId: String = "circle-circle-circle-static-dynamic-box-and-box-pairs-v5",
    val solverId: String = "sequential-contact-point-normal-friction-angular-impulse-v2",
    val rotationId: String = "taylor-2-substeps-0.25-rad-v1",
    val speculativeMarginId: String = "pair-max-linear-plus-angular-sweep-plus-epsilon-v1",
    val materialCombineId: String = "restitution-max-friction-geometric-mean-v1",
    val contactOrderId: String = "circle-box-then-circle-pair-then-box-pair-body-id-order-v5",
    val projectionId: String = "bounded-dynamic-oriented-circle-box-circle-pair-and-box-pair-projection-v5",
) {
    init {
        require(schemaVersion == 1)
        require(engineVersion.isNotBlank())
        require(fixedDt == DT && gravityMagnitude == GRAVITY_MAGNITUDE)
        require(maxLinearSpeed == V_MAX && maxAngularSpeed == OMEGA_MAX)
        require(maxAngularDisplacement == DELTA_THETA_MAX && maxAngularSubstep == MAX_ANGULAR_SUBSTEP)
        require(maxCornerRadius == R_CORNER_MAX)
        require(speculativeEpsilon > 0.0 && speculativeEpsilon.isFinite())
        require(restitutionThreshold >= 0.0 && restitutionThreshold.isFinite())
        require(velocityIterations > 0 && positionIterations > 0)
        require(positionSlop >= 0.0 && positionSlop.isFinite())
        require(maxCorrectionPerContactPerIteration > 0.0 && maxCorrectionPerContactPerIteration.isFinite())
        require(maxCorrectionPerBodyPerTick > 0.0 && maxCorrectionPerBodyPerTick.isFinite())
        require(maxResidualPenetration > 0.0 && maxResidualPenetration.isFinite())
        require(
            integratorId.isNotBlank() && collisionId.isNotBlank() && solverId.isNotBlank() && rotationId.isNotBlank() &&
                speculativeMarginId.isNotBlank() && materialCombineId.isNotBlank() && contactOrderId.isNotBlank() &&
                projectionId.isNotBlank()
        )
    }

    /** Canonical binary form. All floating-point values are raw IEEE-754 bits after zero normalization. */
    fun canonicalBytes(): ByteArray = ByteArrayOutputStream().use { buffer ->
        DataOutputStream(buffer).use { out ->
            out.write("CHAOS-WORKSHOP-RULESET".toByteArray(Charsets.US_ASCII))
            out.writeInt(schemaVersion)
            writeString(out, engineVersion)
            writeDouble(out, fixedDt)
            writeDouble(out, gravityMagnitude)
            writeDouble(out, maxLinearSpeed)
            writeDouble(out, maxAngularSpeed)
            writeDouble(out, maxAngularDisplacement)
            writeDouble(out, maxAngularSubstep)
            writeDouble(out, maxCornerRadius)
            writeDouble(out, speculativeEpsilon)
            writeDouble(out, restitutionThreshold)
            out.writeInt(velocityIterations)
            out.writeInt(positionIterations)
            writeDouble(out, positionSlop)
            writeDouble(out, maxCorrectionPerContactPerIteration)
            writeDouble(out, maxCorrectionPerBodyPerTick)
            writeDouble(out, maxResidualPenetration)
            writeString(out, integratorId)
            writeString(out, collisionId)
            writeString(out, solverId)
            writeString(out, rotationId)
            writeString(out, speculativeMarginId)
            writeString(out, materialCombineId)
            writeString(out, contactOrderId)
            writeString(out, projectionId)
        }
        buffer.toByteArray()
    }

    fun hash(): String = sha256Hex(canonicalBytes())

    companion object {
        val MVP = ChaosRuleset()

        /** Strict inverse of canonicalBytes; rejects unknown versions, trailing bytes, and noncanonical values. */
        fun fromCanonicalBytes(bytes: ByteArray): ChaosRuleset {
            require(bytes.size <= 16_384) { "Ruleset encoding is too large" }
            val input = DataInputStream(ByteArrayInputStream(bytes))
            val magic = ByteArray("CHAOS-WORKSHOP-RULESET".length)
            input.readFully(magic)
            require(magic.toString(Charsets.US_ASCII) == "CHAOS-WORKSHOP-RULESET") { "Invalid ruleset magic" }
            val schemaVersion = input.readInt()
            val engineVersion = readString(input)
            val fixedDt = readDouble(input)
            val gravityMagnitude = readDouble(input)
            val maxLinearSpeed = readDouble(input)
            val maxAngularSpeed = readDouble(input)
            val maxAngularDisplacement = readDouble(input)
            val maxAngularSubstep = readDouble(input)
            val maxCornerRadius = readDouble(input)
            val speculativeEpsilon = readDouble(input)
            val restitutionThreshold = readDouble(input)
            val velocityIterations = input.readInt()
            val positionIterations = input.readInt()
            val positionSlop = readDouble(input)
            val maxCorrectionPerContactPerIteration = readDouble(input)
            val maxCorrectionPerBodyPerTick = readDouble(input)
            val maxResidualPenetration = readDouble(input)
            val integratorId = readString(input)
            val collisionId = readString(input)
            val solverId = readString(input)
            val rotationId = readString(input)
            val speculativeMarginId = readString(input)
            val materialCombineId = readString(input)
            val contactOrderId = readString(input)
            val projectionId = readString(input)
            require(input.read() == -1) { "Trailing ruleset bytes" }
            val decoded = ChaosRuleset(
                schemaVersion = schemaVersion,
                engineVersion = engineVersion,
                fixedDt = fixedDt,
                gravityMagnitude = gravityMagnitude,
                maxLinearSpeed = maxLinearSpeed,
                maxAngularSpeed = maxAngularSpeed,
                maxAngularDisplacement = maxAngularDisplacement,
                maxAngularSubstep = maxAngularSubstep,
                maxCornerRadius = maxCornerRadius,
                speculativeEpsilon = speculativeEpsilon,
                restitutionThreshold = restitutionThreshold,
                velocityIterations = velocityIterations,
                positionIterations = positionIterations,
                positionSlop = positionSlop,
                maxCorrectionPerContactPerIteration = maxCorrectionPerContactPerIteration,
                maxCorrectionPerBodyPerTick = maxCorrectionPerBodyPerTick,
                maxResidualPenetration = maxResidualPenetration,
                integratorId = integratorId,
                collisionId = collisionId,
                solverId = solverId,
                rotationId = rotationId,
                speculativeMarginId = speculativeMarginId,
                materialCombineId = materialCombineId,
                contactOrderId = contactOrderId,
                projectionId = projectionId,
            )
            require(decoded.canonicalBytes().contentEquals(bytes)) { "Ruleset encoding is not canonical" }
            return decoded
        }

        private fun readString(input: DataInputStream): String {
            val length = input.readInt()
            require(length in 1..4096) { "Invalid ruleset string length" }
            val bytes = ByteArray(length)
            input.readFully(bytes)
            return bytes.toString(Charsets.UTF_8)
        }

        private fun readDouble(input: DataInputStream): Double {
            val bits = input.readLong()
            val value = java.lang.Double.longBitsToDouble(bits)
            require(value.isFinite() && writeBits(value) == bits) { "Noncanonical ruleset double" }
            return value
        }

        private fun writeBits(value: Double): Long =
            java.lang.Double.doubleToRawLongBits(if (value == 0.0) 0.0 else value)

        private fun writeString(out: DataOutputStream, value: String) {
            val bytes = value.toByteArray(Charsets.UTF_8)
            out.writeInt(bytes.size)
            out.write(bytes)
        }

        private fun writeDouble(out: DataOutputStream, value: Double) {
            require(value.isFinite()) { "Ruleset contains a non-finite value" }
            out.writeLong(java.lang.Double.doubleToRawLongBits(if (value == 0.0) 0.0 else value))
        }

        private fun sha256Hex(bytes: ByteArray): String {
            val digest = java.security.MessageDigest.getInstance("SHA-256").digest(bytes)
            val hex = "0123456789abcdef"
            return buildString(digest.size * 2) {
                digest.forEach { byte ->
                    val value = byte.toInt() and 0xff
                    append(hex[value ushr 4])
                    append(hex[value and 0x0f])
                }
            }
        }
    }
}

const val MAX_ANGULAR_SUBSTEP = 0.25
const val SPECULATIVE_EPSILON = 1e-6
const val RESTITUTION_THRESHOLD = 0.5
const val VELOCITY_ITERATIONS = 8
const val POSITION_ITERATIONS = 3
const val POSITION_SLOP = 1e-4
const val MAX_CORRECTION_PER_CONTACT_PER_ITERATION = 0.01
const val MAX_CORRECTION_PER_BODY_PER_TICK = 0.02
const val MAX_RESIDUAL_PENETRATION = 1e-3
