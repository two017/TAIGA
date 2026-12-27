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
 * Supported contacts: dynamic circle-circle pairs and dynamic circles against static oriented boxes.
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

        val contacts = generateBoxContacts(motions)
        val circleContacts = generateCircleContacts(motions)
        repeat(ruleset.velocityIterations) {
            contacts.forEach { contact -> solveContact(contact, motions) }
            circleContacts.forEach { contact -> solveCircleContact(contact, motions) }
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

        applyBoxPositionProjection(contacts, positions)
        applyCirclePositionProjection(circleContacts, positions)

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

    /** Dynamic circles contact static oriented rectangles, including faces and corners. */
    private fun generateBoxContacts(motions: List<MutableMotion>): List<CircleBoxContact> {
        val result = mutableListOf<CircleBoxContact>()
        bodies.forEachIndexed { circleIndex, circle ->
            if (circle.isStatic) return@forEachIndexed
            val circleShape = circle.shape as? Shape.Circle ?: return@forEachIndexed
            bodies.forEachIndexed boxLoop@{ boxIndex, box ->
                if (!box.isStatic) return@boxLoop
                if (box.shape !is Shape.Box) return@boxLoop

                val geometry = circleBoxGeometry(circle.position, circleShape.radius, box)
                if (geometry.gap > speculativeMargin(circle, box, ruleset)) return@boxLoop

                val motion = motions[circleIndex]
                val incomingNormalVelocity = Vec2(motion.vx, motion.vy).dot(geometry.normal)
                val restitution = max(circle.material.restitution, box.material.restitution)
                val friction = sqrt(circle.material.friction * box.material.friction)
                val predictedImpact = geometry.gap > 0.0 &&
                    incomingNormalVelocity < -ruleset.restitutionThreshold &&
                    geometry.gap + incomingNormalVelocity * ruleset.fixedDt <= 0.0
                val actualContact = geometry.gap <= 0.0
                val target = when {
                    actualContact && incomingNormalVelocity < -ruleset.restitutionThreshold ->
                        -restitution * incomingNormalVelocity
                    actualContact -> 0.0
                    predictedImpact && restitution > 0.0 -> -restitution * incomingNormalVelocity
                    else -> -geometry.gap / ruleset.fixedDt
                }
                result += CircleBoxContact(
                    circleIndex = circleIndex,
                    boxIndex = boxIndex,
                    normal = geometry.normal,
                    gap = geometry.gap,
                    targetNormalVelocity = target,
                    friction = friction,
                    frictionEnabled = actualContact || predictedImpact,
                    radius = circleShape.radius,
                )
            }
        }
        return result.sortedWith(
            compareBy<CircleBoxContact> { bodies[it.circleIndex].id }
                .thenBy { bodies[it.boxIndex].id },
        )
    }

    /**
     * Computes the nearest-point separation in box-local coordinates. The normal points
     * from the rectangle toward the circle. When the circle centre is inside the box,
     * the nearest face is selected (X wins exact ties; positive wins a zero-sign tie).
     */
    private fun circleBoxGeometry(circlePosition: Vec2, radius: Double, box: Body): BoxGeometry {
        val shape = box.shape as Shape.Box
        val offset = circlePosition - box.position
        val localCenter = inverseRotate(offset, box.rotation)
        val closest = Vec2(
            localCenter.x.coerceIn(-shape.hx, shape.hx),
            localCenter.y.coerceIn(-shape.hy, shape.hy),
        )
        val delta = localCenter - closest
        val distanceSquared = delta.lengthSquared

        val normalLocal: Vec2
        val gap: Double
        if (distanceSquared > 0.0) {
            val distance = sqrt(distanceSquared)
            normalLocal = delta / distance
            gap = distance - radius
        } else {
            val toXFace = shape.hx - abs(localCenter.x)
            val toYFace = shape.hy - abs(localCenter.y)
            if (toXFace <= toYFace) {
                val sign = if (localCenter.x >= 0.0) 1.0 else -1.0
                normalLocal = Vec2(sign, 0.0)
                gap = -(toXFace + radius)
            } else {
                val sign = if (localCenter.y >= 0.0) 1.0 else -1.0
                normalLocal = Vec2(0.0, sign)
                gap = -(toYFace + radius)
            }
        }
        return BoxGeometry(normal = rotate(normalLocal, box.rotation), gap = gap)
    }

    private fun solveContact(contact: CircleBoxContact, motions: MutableList<MutableMotion>) {
        val circle = bodies[contact.circleIndex]
        val motion = motions[contact.circleIndex]
        val normal = contact.normal
        val arm = normal * -contact.radius
        val tangent = Vec2(-normal.y, normal.x)

        fun pointVelocity(): Vec2 = Vec2(
            motion.vx - motion.omega * arm.y,
            motion.vy + motion.omega * arm.x,
        )

        val normalLever = arm.cross(normal)
        val normalMass = circle.inverseMass + normalLever * normalLever * circle.inverseInertia
        if (normalMass <= 0.0) return
        val normalSpeed = pointVelocity().dot(normal)
        val oldNormalImpulse = contact.normalImpulse
        val proposedNormalImpulse = oldNormalImpulse +
            (contact.targetNormalVelocity - normalSpeed) / normalMass
        contact.normalImpulse = max(0.0, proposedNormalImpulse)
        val normalDelta = contact.normalImpulse - oldNormalImpulse
        val normalImpulse = normal * normalDelta
        motion.vx += normalImpulse.x * circle.inverseMass
        motion.vy += normalImpulse.y * circle.inverseMass
        motion.omega += arm.cross(normalImpulse) * circle.inverseInertia

        if (!contact.frictionEnabled || contact.normalImpulse <= 0.0 || contact.friction <= 0.0) return
        val tangentLever = arm.cross(tangent)
        val tangentMass = circle.inverseMass + tangentLever * tangentLever * circle.inverseInertia
        if (tangentMass <= 0.0) return
        val tangentSpeed = pointVelocity().dot(tangent)
        val oldTangentImpulse = contact.tangentImpulse
        val proposedTangentImpulse = oldTangentImpulse - tangentSpeed / tangentMass
        val frictionLimit = contact.friction * contact.normalImpulse
        contact.tangentImpulse = proposedTangentImpulse.coerceIn(-frictionLimit, frictionLimit)
        val tangentDelta = contact.tangentImpulse - oldTangentImpulse
        val tangentImpulse = tangent * tangentDelta
        motion.vx += tangentImpulse.x * circle.inverseMass
        motion.vy += tangentImpulse.y * circle.inverseMass
        motion.omega += arm.cross(tangentImpulse) * circle.inverseInertia
    }

    /** Dynamic circle-circle contacts are generated in stable body-ID pair order. */
    private fun generateCircleContacts(motions: List<MutableMotion>): List<CirclePairContact> {
        val result = mutableListOf<CirclePairContact>()
        for (aIndex in bodies.indices) {
            val a = bodies[aIndex]
            if (a.isStatic) continue
            val aShape = a.shape as? Shape.Circle ?: continue
            for (bIndex in aIndex + 1 until bodies.size) {
                val b = bodies[bIndex]
                if (b.isStatic) continue
                val bShape = b.shape as? Shape.Circle ?: continue

                val delta = b.position - a.position
                val distanceSquared = delta.lengthSquared
                if (!distanceSquared.isFinite()) throw TickRejected(FailureCode.NON_FINITE_STATE, a.id)
                val distance = if (distanceSquared == 0.0) 0.0 else sqrt(distanceSquared)
                val normal = if (distance > 0.0) delta / distance else Vec2(1.0, 0.0)
                val gap = distance - aShape.radius - bShape.radius
                if (gap > speculativeMargin(a, b, ruleset)) continue

                val relativeVelocity = Vec2(
                    motions[bIndex].vx - motions[aIndex].vx,
                    motions[bIndex].vy - motions[aIndex].vy,
                )
                val incomingNormalVelocity = relativeVelocity.dot(normal)
                val restitution = max(a.material.restitution, b.material.restitution)
                val friction = sqrt(a.material.friction * b.material.friction)
                val predictedImpact = gap > 0.0 &&
                    incomingNormalVelocity < -ruleset.restitutionThreshold &&
                    gap + incomingNormalVelocity * ruleset.fixedDt <= 0.0
                val actualContact = gap <= 0.0
                val target = when {
                    actualContact && incomingNormalVelocity < -ruleset.restitutionThreshold -> -restitution * incomingNormalVelocity
                    actualContact -> 0.0
                    predictedImpact && restitution > 0.0 -> -restitution * incomingNormalVelocity
                    else -> -gap / ruleset.fixedDt
                }
                result += CirclePairContact(
                    aIndex = aIndex,
                    bIndex = bIndex,
                    normal = normal,
                    gap = gap,
                    targetNormalVelocity = target,
                    friction = friction,
                    frictionEnabled = actualContact || predictedImpact,
                    radiusA = aShape.radius,
                    radiusB = bShape.radius,
                )
            }
        }
        return result.sortedWith(compareBy<CirclePairContact> { bodies[it.aIndex].id }.thenBy { bodies[it.bIndex].id })
    }

    private fun solveCircleContact(contact: CirclePairContact, motions: MutableList<MutableMotion>) {
        val a = bodies[contact.aIndex]
        val b = bodies[contact.bIndex]
        val motionA = motions[contact.aIndex]
        val motionB = motions[contact.bIndex]
        val normal = contact.normal
        val armA = normal * contact.radiusA
        val armB = normal * -contact.radiusB
        val tangent = Vec2(-normal.y, normal.x)

        fun pointVelocity(motion: MutableMotion, arm: Vec2): Vec2 = Vec2(
            motion.vx - motion.omega * arm.y,
            motion.vy + motion.omega * arm.x,
        )

        val relative = pointVelocity(motionB, armB) - pointVelocity(motionA, armA)
        val normalSpeed = relative.dot(normal)
        val normalMass = a.inverseMass + b.inverseMass
        if (normalMass <= 0.0) return
        val oldNormalImpulse = contact.normalImpulse
        val proposedNormalImpulse = oldNormalImpulse + (contact.targetNormalVelocity - normalSpeed) / normalMass
        contact.normalImpulse = max(0.0, proposedNormalImpulse)
        val normalDelta = contact.normalImpulse - oldNormalImpulse
        val normalImpulse = normal * normalDelta
        applyPairImpulse(a, b, motionA, motionB, armA, armB, normalImpulse)

        if (!contact.frictionEnabled || contact.normalImpulse <= 0.0 || contact.friction <= 0.0) return
        val updatedRelative = pointVelocity(motionB, armB) - pointVelocity(motionA, armA)
        val tangentSpeed = updatedRelative.dot(tangent)
        val crossA = armA.x * tangent.y - armA.y * tangent.x
        val crossB = armB.x * tangent.y - armB.y * tangent.x
        val tangentMass = a.inverseMass + b.inverseMass +
            crossA * crossA * a.inverseInertia + crossB * crossB * b.inverseInertia
        if (tangentMass <= 0.0) return
        val oldTangentImpulse = contact.tangentImpulse
        val proposedTangentImpulse = oldTangentImpulse - tangentSpeed / tangentMass
        val limit = contact.friction * contact.normalImpulse
        contact.tangentImpulse = proposedTangentImpulse.coerceIn(-limit, limit)
        val tangentDelta = contact.tangentImpulse - oldTangentImpulse
        applyPairImpulse(a, b, motionA, motionB, armA, armB, tangent * tangentDelta)
    }

    private fun applyPairImpulse(
        a: Body,
        b: Body,
        motionA: MutableMotion,
        motionB: MutableMotion,
        armA: Vec2,
        armB: Vec2,
        impulse: Vec2,
    ) {
        motionA.vx -= impulse.x * a.inverseMass
        motionA.vy -= impulse.y * a.inverseMass
        motionA.omega -= (armA.x * impulse.y - armA.y * impulse.x) * a.inverseInertia
        motionB.vx += impulse.x * b.inverseMass
        motionB.vy += impulse.y * b.inverseMass
        motionB.omega += (armB.x * impulse.y - armB.y * impulse.x) * b.inverseInertia
    }

    private fun applyCirclePositionProjection(contacts: List<CirclePairContact>, positions: MutableList<Vec2>) {
        val correctionByBody = mutableMapOf<Int, Double>()
        repeat(ruleset.positionIterations) {
            contacts.forEach { contact ->
                val a = bodies[contact.aIndex]
                val b = bodies[contact.bIndex]
                val aRadius = (a.shape as Shape.Circle).radius
                val bRadius = (b.shape as Shape.Circle).radius
                val delta = positions[contact.bIndex] - positions[contact.aIndex]
                val distanceSquared = delta.lengthSquared
                val distance = if (distanceSquared <= 0.0) 0.0 else sqrt(distanceSquared)
                val normal = if (distance > 0.0) delta / distance else contact.normal
                val penetration = max(0.0, aRadius + bRadius - distance - ruleset.positionSlop)
                if (penetration <= 0.0) return@forEach
                val inverseMassSum = a.inverseMass + b.inverseMass
                if (inverseMassSum <= 0.0) return@forEach
                val usedA = correctionByBody[a.id] ?: 0.0
                val usedB = correctionByBody[b.id] ?: 0.0
                val remainingA = ruleset.maxCorrectionPerBodyPerTick - usedA
                val remainingB = ruleset.maxCorrectionPerBodyPerTick - usedB
                if (remainingA <= 0.0 && remainingB <= 0.0) return@forEach
                val requested = min(penetration, ruleset.maxCorrectionPerContactPerIteration)
                val correctionA = min(requested * a.inverseMass / inverseMassSum, max(0.0, remainingA))
                val correctionB = min(requested * b.inverseMass / inverseMassSum, max(0.0, remainingB))
                positions[contact.aIndex] = positions[contact.aIndex] - normal * correctionA
                positions[contact.bIndex] = positions[contact.bIndex] + normal * correctionB
                correctionByBody[a.id] = usedA + correctionA
                correctionByBody[b.id] = usedB + correctionB
            }
        }
        contacts.forEach { contact ->
            val a = bodies[contact.aIndex]
            val b = bodies[contact.bIndex]
            val radii = (a.shape as Shape.Circle).radius + (b.shape as Shape.Circle).radius
            val delta = positions[contact.bIndex] - positions[contact.aIndex]
            val distance = if (delta.lengthSquared <= 0.0) 0.0 else sqrt(delta.lengthSquared)
            val residual = max(0.0, radii - distance)
            if (residual > ruleset.maxResidualPenetration) {
                throw TickRejected(FailureCode.PROJECTION_LIMIT_EXCEEDED, min(a.id, b.id))
            }
        }
    }

    private fun applyBoxPositionProjection(contacts: List<CircleBoxContact>, positions: MutableList<Vec2>) {
        val correctionByBody = mutableMapOf<Int, Double>()
        repeat(ruleset.positionIterations) {
            contacts.forEach { contact ->
                val circle = bodies[contact.circleIndex]
                val box = bodies[contact.boxIndex]
                val radius = (circle.shape as Shape.Circle).radius
                val geometry = circleBoxGeometry(positions[contact.circleIndex], radius, box)
                val penetration = max(0.0, -geometry.gap - ruleset.positionSlop)
                if (penetration <= 0.0) return@forEach

                val used = correctionByBody[circle.id] ?: 0.0
                val remaining = ruleset.maxCorrectionPerBodyPerTick - used
                if (remaining <= 0.0) return@forEach
                val correction = min(
                    penetration,
                    min(ruleset.maxCorrectionPerContactPerIteration, remaining),
                )
                positions[contact.circleIndex] =
                    positions[contact.circleIndex] + geometry.normal * correction
                correctionByBody[circle.id] = used + correction
            }
        }
        contacts.forEach { contact ->
            val circle = bodies[contact.circleIndex]
            val box = bodies[contact.boxIndex]
            val radius = (circle.shape as Shape.Circle).radius
            val residual = max(0.0, -circleBoxGeometry(positions[contact.circleIndex], radius, box).gap)
            if (residual > ruleset.maxResidualPenetration) {
                throw TickRejected(FailureCode.PROJECTION_LIMIT_EXCEEDED, circle.id)
            }
        }
    }

    private fun rotate(vector: Vec2, rotation: Rotation): Vec2 = Vec2(
        vector.x * rotation.c - vector.y * rotation.s,
        vector.x * rotation.s + vector.y * rotation.c,
    )

    private fun inverseRotate(vector: Vec2, rotation: Rotation): Vec2 = Vec2(
        vector.x * rotation.c + vector.y * rotation.s,
        -vector.x * rotation.s + vector.y * rotation.c,
    )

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

    private data class CirclePairContact(
        val aIndex: Int,
        val bIndex: Int,
        val normal: Vec2,
        val gap: Double,
        val targetNormalVelocity: Double,
        val friction: Double,
        val frictionEnabled: Boolean,
        val radiusA: Double,
        val radiusB: Double,
        var normalImpulse: Double = 0.0,
        var tangentImpulse: Double = 0.0,
    )

    private data class CircleBoxContact(
        val circleIndex: Int,
        val boxIndex: Int,
        val normal: Vec2,
        val gap: Double,
        val targetNormalVelocity: Double,
        val friction: Double,
        val frictionEnabled: Boolean,
        val radius: Double,
        var normalImpulse: Double = 0.0,
        var tangentImpulse: Double = 0.0,
    )

    private data class BoxGeometry(val normal: Vec2, val gap: Double)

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

        /** Dynamic circles may collide with each other and with static oriented rectangular boxes. */
        fun create(scenario: Scenario): PhysicsWorld {
            scenario.bodies.forEach { body ->
                if (body.isStatic) {
                    require(body.shape is Shape.Box) { "MVP static colliders must be rectangular platforms" }
                } else {
                    require(body.shape is Shape.Circle) { "MVP dynamic colliders must be circles" }
                }
            }
            require(scenario.bodies.any { !it.isStatic }) { "World requires at least one dynamic body" }
            return PhysicsWorld(0L, scenario.bodies, scenario.ruleset, WorldStatus.Running)
        }
    }
}
