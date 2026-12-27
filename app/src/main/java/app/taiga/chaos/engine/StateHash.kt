package app.taiga.chaos.engine

import app.taiga.chaos.scenario.Scenario
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.security.MessageDigest

/** Explicit canonical encoding and SHA-256 hashing for scenarios and committed physics states. */
object StateHash {
    private val SCENARIO_MAGIC = "CHAOS-WORKSHOP-SCENARIO".toByteArray(Charsets.US_ASCII)
    private val STATE_MAGIC = "CHAOS-WORKSHOP-STATE".toByteArray(Charsets.US_ASCII)
    private val ENERGY_MAGIC = "CHAOS-WORKSHOP-ENERGY-LEDGER".toByteArray(Charsets.US_ASCII)

    /** Canonicalizes signed zero and returns the raw IEEE-754 64-bit representation. */
    fun canonicalBits(value: Double): Long {
        requireFinite(value)
        return java.lang.Double.doubleToRawLongBits(canonicalZero(value))
    }

    fun encode(scenario: Scenario): ByteArray = ByteArrayOutputStream().use { bytes ->
        DataOutputStream(bytes).use { out ->
            out.write(SCENARIO_MAGIC)
            out.writeInt(scenario.schemaVersion)
            writeString(out, scenario.engineVersion)
            writeString(out, scenario.ruleset.hash())
            out.writeLong(canonicalBits(scenario.fixedDt))
            out.writeLong(canonicalBits(scenario.gravity.x))
            out.writeLong(canonicalBits(scenario.gravity.y))
            out.writeInt(scenario.bodies.size)
            scenario.bodies.forEach { writeBody(out, it) }
        }
        bytes.toByteArray()
    }

    /** Hash of a committed tick-boundary state. Tick and complete ruleset identity are included. */
    fun encodeState(tick: Long, bodies: List<Body>, ruleset: ChaosRuleset = ChaosRuleset.MVP): ByteArray {
        require(tick >= 0L) { "Tick must be nonnegative" }
        val ordered = bodies.sortedBy { it.id }
        require(ordered.map { it.id }.distinct().size == ordered.size) { "Body IDs must be unique" }
        return ByteArrayOutputStream().use { bytes ->
            DataOutputStream(bytes).use { out ->
                out.write(STATE_MAGIC)
                out.writeInt(1)
                writeString(out, ruleset.engineVersion)
                writeString(out, ruleset.hash())
                out.writeLong(tick)
                out.writeInt(ordered.size)
                ordered.forEach { writeBody(out, it) }
            }
            bytes.toByteArray()
        }
    }

    /** Canonical diagnostic encoding; deliberately separate from the physical state encoding. */
    fun encodeEnergyLedger(ledger: EnergyLedger): ByteArray = ByteArrayOutputStream().use { bytes ->
        DataOutputStream(bytes).use { out ->
            out.write(ENERGY_MAGIC)
            out.writeInt(1)
            out.writeLong(ledger.completedTicks)
            out.writeLong(canonicalBits(ledger.gravityWorkJ))
            out.writeLong(canonicalBits(ledger.actualContactImpulseDeltaJ))
            out.writeLong(canonicalBits(ledger.speculativeConstraintDeltaJ))
            out.writeLong(canonicalBits(ledger.projectionPotentialDeltaJ))
            out.writeLong(canonicalBits(ledger.actuatorWorkJ))
            out.writeLong(canonicalBits(ledger.integratorResidualJ))
        }
        bytes.toByteArray()
    }

    fun sha256EnergyLedger(ledger: EnergyLedger): String = sha256Bytes(encodeEnergyLedger(ledger))

    fun sha256(scenario: Scenario): String = sha256Bytes(encode(scenario))

    fun sha256State(tick: Long, bodies: List<Body>, ruleset: ChaosRuleset = ChaosRuleset.MVP): String =
        sha256Bytes(encodeState(tick, bodies, ruleset))

    /** Hashes an explicit sequence of finite doubles in canonical raw-bit form. */
    fun hashDoubles(values: List<Double>): String {
        val bytes = ByteArrayOutputStream()
        DataOutputStream(bytes).use { out ->
            for (value in values) out.writeLong(canonicalBits(value))
            out.flush()
        }
        return sha256Bytes(bytes.toByteArray())
    }

    fun sha256Bytes(bytes: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
        val hex = "0123456789abcdef"
        val out = StringBuilder(digest.size * 2)
        for (byte in digest) {
            val value = byte.toInt() and 0xff
            out.append(hex[value ushr 4])
            out.append(hex[value and 0x0f])
        }
        return out.toString()
    }

    private fun writeBody(out: DataOutputStream, body: Body) {
        out.writeInt(body.id)
        out.writeByte(if (body.isStatic) 1 else 0)
        when (val shape = body.shape) {
            is Shape.Circle -> {
                out.writeByte(0)
                out.writeLong(canonicalBits(shape.radius))
            }
            is Shape.Box -> {
                out.writeByte(1)
                out.writeLong(canonicalBits(shape.hx))
                out.writeLong(canonicalBits(shape.hy))
            }
        }
        out.writeLong(canonicalBits(body.material.restitution))
        out.writeLong(canonicalBits(body.material.friction))
        out.writeLong(canonicalBits(body.position.x))
        out.writeLong(canonicalBits(body.position.y))
        out.writeLong(canonicalBits(body.velocity.x))
        out.writeLong(canonicalBits(body.velocity.y))
        out.writeLong(canonicalBits(body.rotation.c))
        out.writeLong(canonicalBits(body.rotation.s))
        out.writeLong(canonicalBits(body.angularVelocity))
        out.writeLong(canonicalBits(body.mass))
        out.writeLong(canonicalBits(body.inverseMass))
        out.writeLong(canonicalBits(body.inertia))
        out.writeLong(canonicalBits(body.inverseInertia))
    }

    private fun writeString(out: DataOutputStream, value: String) {
        val bytes = value.toByteArray(Charsets.UTF_8)
        out.writeInt(bytes.size)
        out.write(bytes)
    }
}
