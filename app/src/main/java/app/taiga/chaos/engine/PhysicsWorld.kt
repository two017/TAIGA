package app.taiga.chaos.engine

import app.taiga.chaos.scenario.Scenario
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/** Stable, terminal failure codes suitable for replay and protocol encoding. */
enum class FailureCode(val wireCode: Int) {
    NON_FINITE_STATE(1),
    LINEAR_SPEED_LIMIT_EXCEEDED(2),
    ANGULAR_SPEED_LIMIT_EXCEEDED(3),
    ANGULAR_DISPLACEMENT_EXCEEDED(4),
    PROJECTION_LIMIT_EXCEEDED(5),
}

data class RunFailure(
    val failedTick: Long,
    val lastCommittedTick: Long,
    val code: FailureCode,
    val offendingBodyId: Int?,
    val lastCommittedStateHash: String,
)

sealed interface WorldStatus {
    data object Running : WorldStatus
    data class Failed(val failure: RunFailure) : WorldStatus
}

sealed interface StepResult {
    data class Advanced(val world: PhysicsWorld) : StepResult
    data class Rejected(val world: PhysicsWorld, val failure: RunFailure) : StepResult
}

/**
 * Immutable fixed-step world for the first playable physics slice.
 * Supported contacts: dynamic circles against the top face of static, axis-aligned boxes.
 * Other bodies may free-fly, but unsupported collision pairs are not silently approximated.
 */
class PhysicsWorld private constructor(
    val tick: Long,
    bodies: List<Body>,
    val ruleset: ChaosRuleset,
    val status: WorldStatus,
) {
    val bodies: List<Body> = bodies.sortedBy { it.id }.toList()

    init {
        require(tick >= 0L)
        require(this.bodies.map { it.id }.distinct().size == this.bodies.size) { "Body IDs must be unique" }
    }

    fun stateHash(): String = StateHash.sha256State(tick, bodies, ruleset)

    /** A failed world is terminal: subsequent calls return the same failure and state. */
    fun step(): StepResult {
        val existingFailure = (status as? WorldStatus.Failed)?.failure
        if (existingFailure != null) return StepResult.Rejected(this, existingFailure)

        return try {
            StepResult.Advanced(stepAccepted())
        } catch (failure: TickRejected) {
            val terminal = RunFailure(
                failedTick = tick + 1L,
                lastCommittedTick = tick,
                code = failure.code,
                offendingBodyId = failure.bodyId,
                lastCommittedStateHash = stateHash(),
            )
            StepResult.Rejected(
                PhysicsWorld(tick, bodies, ruleset, WorldStatus.Failed(terminal)),
                terminal,
            )
        } catch (_: IllegalArgumentException) {
            val terminal = RunFailure(
                failedTick = tick + 1L,
                lastCommittedTick = tick,
                code = FailureCode.NON_FINITE_STATE,
                offendingBodyId = null,
                lastCommittedStateHash = stateHash(),
            )
            StepResult.Rejected(
                PhysicsWorld(tick, bodies, ruleset, WorldStatus.Failed(terminal)),
                terminal,
            )
        }
    }

    private fun stepAccepted(): PhysicsWorld {
        val motions = bodies.map { MutableMotion(it.velocity.x, it.velocity.y, it.angularVelocity) }.toMutableList()
        val halfGravity = -0.5 * ruleset.gravityMagnitude * ruleset.fixedDt

        // First half-kick. Validate before collision generation so unsupported states fail atomically.
        bodies.forEachIndexed { index, body ->
            if (!body.isStatic) {
                val motion = motions[index]
                motion.vy += halfGravity
                validateMotion(body.id, motion, ruleset)
            }
        }

        val contacts = generateContacts(motions)
        repeat(ruleset.velocityIterations) {
            contacts.forEach { contact -> solveContact(contact, motions) }
        }

        bodies.forEachIndexed { index, body ->
            if (!body.isStatic) validateMotion(body.id, motions[index], ruleset)
        }

        val positions = bodies.map { it.position }.toMutableList()
        val rotations = bodies.map { it.rotation }.toMutableList()
        bodies.forEachIndexed { index, body ->
            if (!body.isStatic) {
                val motion = motions[index]
                positions[index] = body.position + Vec2(motion.vx, motion.vy) * ruleset.fixedDt
                val angularDelta = motion.omega * ruleset.fixedDt
                if (abs(angularDelta) > ruleset.maxAngularDisplacement) {
                    throw TickRejected(FailureCode.ANGULAR_DISPLACEMENT_EXCEEDED, body.id)
                }
                rotations[index] = body.rotation.rotated(angularDelta)
            }
        }

        applyPositionProjection(contacts, positions)

        // Second half-kick. A resting contact intentionally carries the documented -g*dt/2 boundary velocity.
        bodies.forEachIndexed { index, body ->
            if (!body.isStatic) {
                motions[index].vy += halfGravity
                validateMotion(body.id, motions[index], ruleset)
            }
        }

        val committed = bodies.mapIndexed { index, body ->
            if (body.isStatic) body
            else body.withMotion(
                position = positions[index],
                velocity = Vec2(motions[index].vx, motions[index].vy),
                rotation = rotations[index],
                angularVelocity = motions[index].omega,
            )
        }
        return PhysicsWorld(tick + 1L, committed, ruleset, WorldStatus.Running)
    }

    private fun generateContacts(motions: List<MutableMotion>): List<PlatformContact> {
        val result = mutableListOf<PlatformContact>()
        bodies.forEachIndexed { circleIndex, circle ->
            if (circle.isStatic) return@forEachIndexed
            val shape = circle.shape as? Shape.Circle ?: return@forEachIndexed
            bodies.forEachIndexed platformLoop@{ platformIndex, platform ->
                if (!platform.isStatic) return@platformLoop
                val box = platform.shape as? Shape.Box ?: return@platformLoop
                if (platform.rotation != Rotation.IDENTITY) return@platformLoop
                val left = platform.position.x - box.hx
                val right = platform.position.x + box.hx
                if (circle.position.x < left || circle.position.x > right) return@platformLoop

                val top = platform.position.y + box.hy
                val gap = circle.position.y - shape.radius - top
                val margin = speculativeMargin(circle, platform, ruleset)
                if (gap > margin) return@platformLoop

                val incomingNormalVelocity = motions[circleIndex].vy
                val restitution = max(circle.material.restitution, platform.material.restitution).coerceIn(0.0, 1.0)
                val friction = sqrt(circle.material.friction * platform.material.friction)
                val predictedImpact = gap > 0.0 &&
                    incomingNormalVelocity < -ruleset.restitutionThreshold &&
                    gap + incomingNormalVelocity * ruleset.fixedDt <= 0.0
                val actualContact = gap <= 0.0
                val frictionEnabled = actualContact || predictedImpact
                val target = when {
                    actualContact && incomingNormalVelocity < -ruleset.restitutionThreshold -> -restitution * incomingNormalVelocity
                    actualContact -> 0.0
                    predictedImpact && restitution > 0.0 -> -restitution * incomingNormalVelocity
                    else -> -gap / ruleset.fixedDt
                }
                result += PlatformContact(
                    circleIndex = circleIndex,
                    platformIndex = platformIndex,
                    gap = gap,
                    targetNormalVelocity = target,
                    friction = friction,
                    frictionEnabled = frictionEnabled,
                    radius = shape.radius,
                )
            }
        }
        return result.sortedWith(compareBy<PlatformContact> { bodies[it.circleIndex].id }.thenBy { bodies[it.platformIndex].id })
    }

    private fun solveContact(contact: PlatformContact, motions: MutableList<MutableMotion>) {
        val body = bodies[contact.circleIndex]
        val motion = motions[contact.circleIndex]
        val oldNormalImpulse = contact.normalImpulse
        val proposedNormalImpulse = oldNormalImpulse + (contact.targetNormalVelocity - motion.vy) * body.mass
        contact.normalImpulse = max(0.0, proposedNormalImpulse)
        val normalDelta = contact.normalImpulse - oldNormalImpulse
        motion.vy += normalDelta * body.inverseMass

        if (!contact.frictionEnabled || contact.normalImpulse <= 0.0 || contact.friction <= 0.0) return

        // Contact point is at the circle's bottom: omega x r contributes +omega*radius to tangent speed.
        val tangentVelocity = motion.vx + motion.omega * contact.radius
        val tangentInverseMass = body.inverseMass +
            contact.radius * contact.radius * body.inverseInertia
        if (tangentInverseMass <= 0.0) return
        val oldTangentImpulse = contact.tangentImpulse
        val proposedTangentImpulse = oldTangentImpulse - tangentVelocity / tangentInverseMass
        val frictionLimit = contact.friction * contact.normalImpulse
        contact.tangentImpulse = proposedTangentImpulse.coerceIn(-frictionLimit, frictionLimit)
        val tangentDelta = contact.tangentImpulse - oldTangentImpulse
        motion.vx += tangentDelta * body.inverseMass
        motion.omega += contact.radius * tangentDelta * body.inverseInertia
    }

    private fun applyPositionProjection(contacts: List<PlatformContact>, positions: MutableList<Vec2>) {
        val correctionByBody = mutableMapOf<Int, Double>()
        repeat(ruleset.positionIterations) {
            contacts.forEach { contact ->
                val circle = bodies[contact.circleIndex]
                val platform = bodies[contact.platformIndex]
                val circleShape = circle.shape as Shape.Circle
                val platformShape = platform.shape as Shape.Box
                val currentGap = positions[contact.circleIndex].y - circleShape.radius -
                    (platform.position.y + platformShape.hy)
                val penetration = max(0.0, -currentGap - ruleset.positionSlop)
                if (penetration <= 0.0) return@forEach

                val used = correctionByBody[circle.id] ?: 0.0
                val remaining = ruleset.maxCorrectionPerBodyPerTick - used
                if (remaining <= 0.0) return@forEach
                val correction = min(
                    penetration,
                    min(ruleset.maxCorrectionPerContactPerIteration, remaining),
                )
                positions[contact.circleIndex] = positions[contact.circleIndex] + Vec2(0.0, correction)
                correctionByBody[circle.id] = used + correction
            }
        }
        contacts.forEach { contact ->
            val circle = bodies[contact.circleIndex]
            val platform = bodies[contact.platformIndex]
            val circleShape = circle.shape as Shape.Circle
            val platformShape = platform.shape as Shape.Box
            val residual = max(
                0.0,
                circleShape.radius + platform.position.y + platformShape.hy - positions[contact.circleIndex].y,
            )
            if (residual > ruleset.maxResidualPenetration) {
                throw TickRejected(FailureCode.PROJECTION_LIMIT_EXCEEDED, circle.id)
            }
        }
    }

    private fun validateMotion(bodyId: Int, motion: MutableMotion, ruleset: ChaosRuleset) {
        if (!motion.vx.isFinite() || !motion.vy.isFinite() || !motion.omega.isFinite()) {
            throw TickRejected(FailureCode.NON_FINITE_STATE, bodyId)
        }
        val speedSquared = motion.vx * motion.vx + motion.vy * motion.vy
        if (!speedSquared.isFinite()) throw TickRejected(FailureCode.NON_FINITE_STATE, bodyId)
        if (sqrt(speedSquared) > ruleset.maxLinearSpeed) {
            throw TickRejected(FailureCode.LINEAR_SPEED_LIMIT_EXCEEDED, bodyId)
        }
        if (abs(motion.omega) > ruleset.maxAngularSpeed) {
            throw TickRejected(FailureCode.ANGULAR_SPEED_LIMIT_EXCEEDED, bodyId)
        }
        if (abs(motion.omega * ruleset.fixedDt) > ruleset.maxAngularDisplacement) {
            throw TickRejected(FailureCode.ANGULAR_DISPLACEMENT_EXCEEDED, bodyId)
        }
    }

    private data class MutableMotion(var vx: Double, var vy: Double, var omega: Double)

    private data class PlatformContact(
        val circleIndex: Int,
        val platformIndex: Int,
        val gap: Double,
        val targetNormalVelocity: Double,
        val friction: Double,
        val frictionEnabled: Boolean,
        val radius: Double,
        var normalImpulse: Double = 0.0,
        var tangentImpulse: Double = 0.0,
    )

    private class TickRejected(val code: FailureCode, val bodyId: Int?) : RuntimeException()

    companion object {
        /** Conservative candidate margin. Circles have no rotational sweep; static bodies do not move. */
        fun speculativeMargin(a: Body, b: Body, ruleset: ChaosRuleset = ChaosRuleset.MVP): Double {
            fun displacement(body: Body): Double {
                if (body.isStatic) return 0.0
                val rotationSweep = if (body.shape is Shape.Circle) 0.0
                else body.shape.cornerRadius * ruleset.maxAngularDisplacement
                return ruleset.maxLinearSpeed * ruleset.fixedDt + rotationSweep
            }
            return displacement(a) + displacement(b) + ruleset.speculativeEpsilon
        }

        /** First collision milestone: dynamic circles and static, axis-aligned rectangular platforms. */
        fun create(scenario: Scenario): PhysicsWorld {
            scenario.bodies.forEach { body ->
                if (body.isStatic) {
                    require(body.shape is Shape.Box) { "MVP static colliders must be rectangular platforms" }
                    require(body.rotation == Rotation.IDENTITY) { "MVP platforms must be axis-aligned" }
                } else {
                    require(body.shape is Shape.Circle) { "MVP dynamic colliders must be circles" }
                }
            }
            require(scenario.bodies.any { !it.isStatic }) { "World requires at least one dynamic body" }
            return PhysicsWorld(0L, scenario.bodies, scenario.ruleset, WorldStatus.Running)
        }
    }
}
