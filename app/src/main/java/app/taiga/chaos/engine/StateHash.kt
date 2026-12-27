package app.taiga.chaos.engine

import app.taiga.chaos.scenario.Scenario
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.security.MessageDigest

/** Explicit canonical encoding and SHA-256 hashing for scenarios and committed physics states. */
object StateHash {
    private val SCENARIO_MAGIC = "CHAOS-WORKSHOP-SCENARIO".toByteArray(Charsets.US_ASCII)
    private val STATE_MAGIC = "CHAOS-WORKSHOP-STATE".toByteArray(Charsets.US_ASCII)
    private val ENERGY_MAGIC = "CHAOS-WORKSHOP-ENERGY-LEDGER".toByteArray(Charsets.US_ASCII)
    private const val MAX_STATE_BYTES = 4 * 1024 * 1024
    internal const val MAX_SNAPSHOT_BODIES = 1024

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

    /** Decode a canonical committed state using the exact ruleset already authenticated by its hash. */
    fun decodeState(encoded: ByteArray, ruleset: ChaosRuleset): DecodedPhysicsState {
        require(encoded.size <= MAX_STATE_BYTES) { "State encoding is too large" }
        val input = DataInputStream(ByteArrayInputStream(encoded))
        val magic = ByteArray(STATE_MAGIC.size)
        input.readFully(magic)
        require(magic.contentEquals(STATE_MAGIC)) { "Invalid state magic" }
        require(input.readInt() == 1) { "Unsupported state encoding version" }
        val engineVersion = readString(input)
        val rulesetHash = readString(input)
        require(engineVersion == ruleset.engineVersion) { "State engine version mismatch" }
        require(rulesetHash == ruleset.hash()) { "State ruleset hash mismatch" }
        val tick = input.readLong()
        require(tick >= 0L) { "State tick must be nonnegative" }
        val count = input.readInt()
        require(count in 1..MAX_SNAPSHOT_BODIES) { "Invalid state body count" }
        val bodies = ArrayList<Body>(count)
        var previousId = -1
        repeat(count) {
            val body = readBody(input)
            require(body.id > previousId) { "State bodies are not in canonical ID order" }
            require(!body.isStatic || body.shape is Shape.Box) { "Static colliders must be boxes" }
            previousId = body.id
            bodies += body
        }
        require(input.read() == -1) { "Trailing state bytes" }
        require(bodies.any { !it.isStatic }) { "State must contain a dynamic body" }
        require(encodeState(tick, bodies, ruleset).contentEquals(encoded)) { "State encoding is not canonical" }
        return DecodedPhysicsState(tick, bodies)
    }

    /** Decode canonical cumulative diagnostic accounting. */
    fun decodeEnergyLedger(encoded: ByteArray): EnergyLedger {
        require(encoded.size <= 4096) { "Energy ledger encoding is too large" }
        val input = DataInputStream(ByteArrayInputStream(encoded))
        val magic = ByteArray(ENERGY_MAGIC.size)
        input.readFully(magic)
        require(magic.contentEquals(ENERGY_MAGIC)) { "Invalid energy ledger magic" }
        require(input.readInt() == 1) { "Unsupported energy ledger version" }
        val ledger = EnergyLedger(
            completedTicks = input.readLong(),
            gravityWorkJ = readDouble(input),
            actualContactImpulseDeltaJ = readDouble(input),
            speculativeConstraintDeltaJ = readDouble(input),
            projectionPotentialDeltaJ = readDouble(input),
            actuatorWorkJ = readDouble(input),
            integratorResidualJ = readDouble(input),
        )
        require(input.read() == -1) { "Trailing energy ledger bytes" }
        require(encodeEnergyLedger(ledger).contentEquals(encoded)) { "Energy ledger encoding is not canonical" }
        return ledger
    }

    private fun readBody(input: DataInputStream): Body {
        val id = input.readInt()
        val staticFlag = input.readUnsignedByte()
        require(staticFlag == 0 || staticFlag == 1) { "Invalid body kind" }
        val shape = when (input.readUnsignedByte()) {
            0 -> Shape.Circle(readDouble(input))
            1 -> Shape.Box(readDouble(input), readDouble(input))
            else -> throw IllegalArgumentException("Unknown body shape")
        }
        val material = Material(readDouble(input), readDouble(input))
        val position = Vec2(readDouble(input), readDouble(input))
        val velocity = Vec2(readDouble(input), readDouble(input))
        val rotation = Rotation(readDouble(input), readDouble(input))
        val angularVelocity = readDouble(input)
        val mass = readDouble(input)
        val inverseMass = readDouble(input)
        val inertia = readDouble(input)
        val inverseInertia = readDouble(input)
        val body = if (staticFlag == 1) {
            require(velocity == Vec2.ZERO && angularVelocity == 0.0) { "Static body has motion" }
            require(mass == 0.0 && inverseMass == 0.0 && inertia == 0.0 && inverseInertia == 0.0) {
                "Static body has dynamic mass properties"
            }
            Body.static(id, shape, material, position, rotation)
        } else {
            Body.dynamic(id, shape, material, mass, position, velocity, rotation, angularVelocity)
        }
        require(
            canonicalBits(body.mass) == canonicalBits(mass) &&
                canonicalBits(body.inverseMass) == canonicalBits(inverseMass) &&
                canonicalBits(body.inertia) == canonicalBits(inertia) &&
                canonicalBits(body.inverseInertia) == canonicalBits(inverseInertia)
        ) { "Body mass properties do not match the canonical shape and mass" }
        return body
    }

    private fun readString(input: DataInputStream): String {
        val length = input.readInt()
        require(length in 1..4096) { "Invalid encoded string length" }
        val bytes = ByteArray(length)
        input.readFully(bytes)
        return bytes.toString(Charsets.UTF_8)
    }

    private fun readDouble(input: DataInputStream): Double {
        val bits = input.readLong()
        val value = java.lang.Double.longBitsToDouble(bits)
        require(value.isFinite() && canonicalBits(value) == bits) { "Noncanonical or non-finite double" }
        return value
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

/** Successfully validated physical tick-boundary state decoded from canonical bytes. */
data class DecodedPhysicsState(val tick: Long, val bodies: List<Body>)
