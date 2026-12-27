package app.taiga.chaos.engine

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream

/** Immutable, authenticated checkpoint at a committed tick boundary. */
class PhysicsSnapshot private constructor(
    val tick: Long,
    bodies: List<Body>,
    val ruleset: ChaosRuleset,
    val energyLedger: EnergyLedger,
) {
    val bodies: List<Body> = bodies.sortedBy { it.id }.toList()
    val stateHash: String = StateHash.sha256State(tick, this.bodies, ruleset)
    val diagnosticHash: String = StateHash.sha256EnergyLedger(energyLedger)

    init {
        require(tick >= 0L)
        require(energyLedger.completedTicks == tick) { "Snapshot ledger tick does not match state tick" }
        require(this.bodies.isNotEmpty() && this.bodies.size <= StateHash.MAX_SNAPSHOT_BODIES)
        require(this.bodies.map { it.id }.distinct().size == this.bodies.size)
        require(this.bodies.any { !it.isStatic })
        require(this.bodies.none { it.isStatic && it.shape !is Shape.Box })
    }

    /** Canonical, versioned binary checkpoint. Hashes are stored and verified on decode. */
    fun encode(): ByteArray {
        val rulesetBytes = ruleset.canonicalBytes()
        val stateBytes = StateHash.encodeState(tick, bodies, ruleset)
        val ledgerBytes = StateHash.encodeEnergyLedger(energyLedger)
        return ByteArrayOutputStream().use { bytes ->
            DataOutputStream(bytes).use { out ->
                out.write(SNAPSHOT_MAGIC)
                out.writeInt(SNAPSHOT_VERSION)
                writeSection(out, rulesetBytes)
                writeSection(out, stateBytes)
                writeSection(out, ledgerBytes)
                writeHash(out, stateHash)
                writeHash(out, diagnosticHash)
            }
            val result = bytes.toByteArray()
            require(result.size <= MAX_SNAPSHOT_BYTES) { "Snapshot exceeds the supported size limit" }
            result
        }
    }

    fun sha256(): String = StateHash.sha256Bytes(encode())

    /** Restores a fresh running world; the snapshot itself remains immutable. */
    fun restore(): PhysicsWorld = PhysicsWorld.restore(tick, bodies, ruleset, energyLedger)

    companion object {
        private const val SNAPSHOT_VERSION = 1
        private const val MAX_SNAPSHOT_BYTES = 4 * 1024 * 1024
        private const val MAX_RULESET_BYTES = 16 * 1024
        private const val MAX_STATE_SECTION_BYTES = 4 * 1024 * 1024
        private const val MAX_LEDGER_BYTES = 4096
        private val SNAPSHOT_MAGIC = "CHAOS-WORKSHOP-SNAPSHOT".toByteArray(Charsets.US_ASCII)

        fun capture(world: PhysicsWorld): PhysicsSnapshot {
            require(world.status is WorldStatus.Running) { "Only a running committed world can be checkpointed" }
            return PhysicsSnapshot(world.tick, world.bodies, world.ruleset, world.energyLedger)
        }

        /** Strict decoder: bounded sections, canonical sub-encodings, hashes, and no trailing bytes. */
        fun decode(encoded: ByteArray): PhysicsSnapshot {
            require(encoded.size in (SNAPSHOT_MAGIC.size + 4)..MAX_SNAPSHOT_BYTES) {
                "Invalid snapshot size"
            }
            val input = DataInputStream(ByteArrayInputStream(encoded))
            val magic = ByteArray(SNAPSHOT_MAGIC.size)
            input.readFully(magic)
            require(magic.contentEquals(SNAPSHOT_MAGIC)) { "Invalid snapshot magic" }
            require(input.readInt() == SNAPSHOT_VERSION) { "Unsupported snapshot version" }
            val rulesetBytes = readSection(input, MAX_RULESET_BYTES)
            val stateBytes = readSection(input, MAX_STATE_SECTION_BYTES)
            val ledgerBytes = readSection(input, MAX_LEDGER_BYTES)
            val storedStateHash = readHash(input)
            val storedDiagnosticHash = readHash(input)
            require(input.read() == -1) { "Trailing snapshot bytes" }

            val ruleset = ChaosRuleset.fromCanonicalBytes(rulesetBytes)
            val state = StateHash.decodeState(stateBytes, ruleset)
            val ledger = StateHash.decodeEnergyLedger(ledgerBytes)
            require(ledger.completedTicks == state.tick) { "Snapshot diagnostic tick mismatch" }
            val snapshot = PhysicsSnapshot(state.tick, state.bodies, ruleset, ledger)
            require(snapshot.stateHash == storedStateHash) { "Snapshot physical state hash mismatch" }
            require(snapshot.diagnosticHash == storedDiagnosticHash) { "Snapshot diagnostic hash mismatch" }
            require(snapshot.encode().contentEquals(encoded)) { "Snapshot encoding is not canonical" }
            return snapshot
        }

        private fun writeSection(out: DataOutputStream, value: ByteArray) {
            out.writeInt(value.size)
            out.write(value)
        }

        private fun readSection(input: DataInputStream, maximum: Int): ByteArray {
            val length = input.readInt()
            require(length in 1..maximum) { "Invalid snapshot section length" }
            return ByteArray(length).also(input::readFully)
        }

        private fun writeHash(out: DataOutputStream, hash: String) {
            require(hash.matches(Regex("[0-9a-f]{64}")))
            out.write(hash.toByteArray(Charsets.US_ASCII))
        }

        private fun readHash(input: DataInputStream): String {
            val bytes = ByteArray(64)
            input.readFully(bytes)
            val hash = bytes.toString(Charsets.US_ASCII)
            require(hash.matches(Regex("[0-9a-f]{64}"))) { "Invalid snapshot hash" }
            return hash
        }
    }
}
