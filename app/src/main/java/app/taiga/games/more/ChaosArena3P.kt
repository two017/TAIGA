package app.taiga

import app.taiga.chaos.engine.Body
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.roundToInt

internal data class BodyBaseline(
    val id: Int,
    val x: Double,
    val y: Double,
    val sinAngle: Double,
)

internal data class ChaosTurnResult(
    val player: String,
    val score: Int,
    val targetsDisrupted: Int,
    val totalTargets: Int,
    val shotsUsed: Int,
    val peakEnergyJ: Int,
)

internal data class ChaosDemoStep(
    val index: Int,
    val tag: String,
    val title: String,
    val body: String,
    val preset: ChaosPreset,
)

internal val CHAOS_DEMO_STEPS = listOf(
    ChaosDemoStep(
        index = 0,
        tag = "01 / CHAIN REACTION",
        title = "240Hz Deterministic Physics",
        body = "Watch the heavy steel orb strike the domino line. Every collision runs at fixed 240Hz steps so identical inputs produce the exact same state hash (#).",
        preset = ChaosPreset.DOMINO,
    ),
    ChaosDemoStep(
        index = 1,
        tag = "02 / SLINGSHOT LAUNCH",
        title = "Drag Back To Aim & Fire",
        body = "Touch anywhere in open space and pull back like a slingshot. Release to launch ORBs, HEAVY steel, CRATEs, or PLANKs along the dotted trajectory.",
        preset = ChaosPreset.HOPPER,
    ),
    ChaosDemoStep(
        index = 2,
        tag = "03 / SHOCKWAVE PULSE",
        title = "Radial Impulse & Energy",
        body = "Triggering SHOCK blasts every loose body upward and outward. Watch total mechanical energy (E: J) spike and dissipate through friction and impact.",
        preset = ChaosPreset.STACK,
    ),
    ChaosDemoStep(
        index = 3,
        tag = "04 / TIME REWIND",
        title = "Bit-Exact Snap & Rewind",
        body = "Tap SNAP to freeze a cryptographic physics snapshot. Run chaos forward, then tap REWIND to jump back to the exact tick and matching #hash.",
        preset = ChaosPreset.DOMINO,
    ),
)

internal object ChaosArena3P {
    const val MAX_SHOTS = 3

    fun captureBaselines(bodies: List<Body>): List<BodyBaseline> =
        bodies.filter { !it.isStatic }.map { b ->
            BodyBaseline(b.id, b.position.x, b.position.y, b.rotation.s)
        }

    fun isTargetDisrupted(base: BodyBaseline, body: Body?): Boolean {
        if (body == null) return true
        val disp = hypot(body.position.x - base.x, body.position.y - base.y)
        val rotDelta = abs(body.rotation.s - base.sinAngle)
        return disp >= 0.35 || rotDelta >= 0.35
    }

    /** Returns Triple(totalScore, disruptedCount, totalTargets). */
    fun computeScore(
        baselines: List<BodyBaseline>,
        currentBodies: List<Body>,
        peakEnergyJ: Double,
        shotsUsed: Int,
    ): Triple<Int, Int, Int> {
        if (baselines.isEmpty()) return Triple(0, 0, 0)
        val byId = currentBodies.associateBy { it.id }
        var disrupted = 0
        var pts = 0.0
        for (base in baselines) {
            val cur = byId[base.id]
            if (cur == null) {
                disrupted++
                pts += 120.0
                continue
            }
            val disp = hypot(cur.position.x - base.x, cur.position.y - base.y)
            val rotDelta = abs(cur.rotation.s - base.sinAngle)
            val hit = disp >= 0.35 || rotDelta >= 0.35
            if (hit) {
                disrupted++
                pts += 45.0
            }
            pts += (disp * 36.0).coerceAtMost(135.0)
            pts += (rotDelta * 85.0).coerceAtMost(85.0)
        }
        if (disrupted == baselines.size && shotsUsed in 1 until MAX_SHOTS) {
            pts += (MAX_SHOTS - shotsUsed) * 110.0
        }
        pts += (peakEnergyJ * 0.20).coerceAtMost(120.0)
        return Triple(pts.roundToInt(), disrupted, baselines.size)
    }

    fun rankTurns(results: List<ChaosTurnResult>): List<ChaosTurnResult> =
        results.sortedWith(
            compareByDescending<ChaosTurnResult> { it.score }
                .thenByDescending { it.targetsDisrupted }
                .thenBy { it.shotsUsed }
                .thenBy { it.player },
        )
}
