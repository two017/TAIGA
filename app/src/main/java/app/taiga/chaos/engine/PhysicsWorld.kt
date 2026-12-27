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
 * Supported contacts: dynamic circle-circle, circle-box, and oriented box-box pairs.
 */
class PhysicsWorld private constructor(
    val tick: Long,
    bodies: List<Body>,
    val ruleset: ChaosRuleset,
    val status: WorldStatus,
    val energyLedger: EnergyLedger = EnergyLedger.ZERO,
) {
    val bodies: List<Body> = bodies.sortedBy { it.id }.toList()

    init {
        require(tick >= 0L)
        require(this.bodies.map { it.id }.distinct().size == this.bodies.size) { "Body IDs must be unique" }
        require(energyLedger.completedTicks == tick) { "Energy ledger tick count must match world tick" }
    }

    /** Physics-only hash deliberately excludes cumulative diagnostic accounting. */
    fun stateHash(): String = StateHash.sha256State(tick, bodies, ruleset)

    /** Separate hash for cumulative diagnostics; it cannot alter the physical state hash. */
    fun diagnosticHash(): String = StateHash.sha256EnergyLedger(energyLedger)

    /** Captures this committed running state for deterministic restore and continuation. */
    fun snapshot(): PhysicsSnapshot = PhysicsSnapshot.capture(this)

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
                PhysicsWorld(tick, bodies, ruleset, WorldStatus.Failed(terminal), energyLedger),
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
                PhysicsWorld(tick, bodies, ruleset, WorldStatus.Failed(terminal), energyLedger),
                terminal,
            )
        }
    }

    private fun stepAccepted(): PhysicsWorld {
        val motions = bodies.map { MutableMotion(it.velocity.x, it.velocity.y, it.angularVelocity) }.toMutableList()
        val initialKineticEnergy = kineticEnergy(motions)
        val tickEnergy = TickEnergyDelta()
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
        val boxPairContacts = generateBoxPairContacts(motions)
        repeat(ruleset.velocityIterations) {
            contacts.forEach { contact ->
                measureContactEnergy(contact.boxIndex, contact.circleIndex, contact.gap <= 0.0, motions, tickEnergy) {
                    solveContact(contact, motions)
                }
            }
            circleContacts.forEach { contact ->
                measureContactEnergy(contact.aIndex, contact.bIndex, contact.gap <= 0.0, motions, tickEnergy) {
                    solveCircleContact(contact, motions)
                }
            }
            boxPairContacts.forEach { contact ->
                measureContactEnergy(contact.aIndex, contact.bIndex, contact.gap <= 0.0, motions, tickEnergy) {
                    solveBoxPairContact(contact, motions)
                }
            }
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

        val driftPositions = positions.toList()
        tickEnergy.gravityWorkJ = gravityWorkFromDrift(driftPositions)

        applyBoxPositionProjection(contacts, positions, rotations)
        applyCirclePositionProjection(circleContacts, positions)
        applyBoxPairPositionProjection(boxPairContacts, positions, rotations)
        tickEnergy.projectionPotentialDeltaJ = projectionPotentialDelta(driftPositions, positions)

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
        val finalKineticEnergy = kineticEnergy(motions)
        tickEnergy.integratorResidualJ =
            (finalKineticEnergy - initialKineticEnergy) - tickEnergy.gravityWorkJ -
                tickEnergy.actualContactImpulseDeltaJ - tickEnergy.speculativeConstraintDeltaJ
        val committedLedger = energyLedger.addTick(tickEnergy)
        return PhysicsWorld(tick + 1L, committed, ruleset, WorldStatus.Running, committedLedger)
    }

    /** Dynamic circles contact static or dynamic oriented rectangles, including faces and corners. */
    private fun generateBoxContacts(motions: List<MutableMotion>): List<CircleBoxContact> {
        val result = mutableListOf<CircleBoxContact>()
        bodies.forEachIndexed { circleIndex, circle ->
            if (circle.isStatic) return@forEachIndexed
            val circleShape = circle.shape as? Shape.Circle ?: return@forEachIndexed
            bodies.forEachIndexed boxLoop@{ boxIndex, box ->
                if (box.shape !is Shape.Box) return@boxLoop
                if (circleIndex == boxIndex) return@boxLoop

                val geometry = circleBoxGeometry(circle.position, circleShape.radius, box)
                if (geometry.gap > speculativeMargin(circle, box, ruleset)) return@boxLoop

                val circleArm = geometry.normal * -circleShape.radius
                val boxArm = geometry.point - box.position
                val relativeVelocity = pointVelocity(motions[circleIndex], circleArm) -
                    pointVelocity(motions[boxIndex], boxArm)
                val incomingNormalVelocity = relativeVelocity.dot(geometry.normal)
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
                    circleArm = circleArm,
                    boxArm = boxArm,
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
    private fun circleBoxGeometry(circlePosition: Vec2, radius: Double, box: Body): BoxGeometry =
        circleBoxGeometry(circlePosition, radius, box.position, box.rotation, box.shape as Shape.Box)

    private fun circleBoxGeometry(
        circlePosition: Vec2,
        radius: Double,
        boxPosition: Vec2,
        boxRotation: Rotation,
        shape: Shape.Box,
    ): BoxGeometry {
        val offset = circlePosition - boxPosition
        val localCenter = inverseRotate(offset, boxRotation)
        val closest = Vec2(
            localCenter.x.coerceIn(-shape.hx, shape.hx),
            localCenter.y.coerceIn(-shape.hy, shape.hy),
        )
        val delta = localCenter - closest
        val distanceSquared = delta.lengthSquared

        val normalLocal: Vec2
        val gap: Double
        val pointLocal: Vec2
        if (distanceSquared > 0.0) {
            val distance = sqrt(distanceSquared)
            normalLocal = delta / distance
            gap = distance - radius
            pointLocal = closest
        } else {
            val toXFace = shape.hx - abs(localCenter.x)
            val toYFace = shape.hy - abs(localCenter.y)
            if (toXFace <= toYFace) {
                val sign = if (localCenter.x >= 0.0) 1.0 else -1.0
                normalLocal = Vec2(sign, 0.0)
                gap = -(toXFace + radius)
                pointLocal = Vec2(sign * shape.hx, localCenter.y.coerceIn(-shape.hy, shape.hy))
            } else {
                val sign = if (localCenter.y >= 0.0) 1.0 else -1.0
                normalLocal = Vec2(0.0, sign)
                gap = -(toYFace + radius)
                pointLocal = Vec2(localCenter.x.coerceIn(-shape.hx, shape.hx), sign * shape.hy)
            }
        }
        return BoxGeometry(
            normal = rotate(normalLocal, boxRotation),
            gap = gap,
            point = boxPosition + rotate(pointLocal, boxRotation),
        )
    }

    private fun solveContact(contact: CircleBoxContact, motions: MutableList<MutableMotion>) {
        val box = bodies[contact.boxIndex]
        val circle = bodies[contact.circleIndex]
        val motionBox = motions[contact.boxIndex]
        val motionCircle = motions[contact.circleIndex]
        val armBox = contact.boxArm
        val armCircle = contact.circleArm
        val normal = contact.normal
        val tangent = Vec2(-normal.y, normal.x)
        val normalLeverBox = armBox.cross(normal)
        val normalLeverCircle = armCircle.cross(normal)
        val normalMass = box.inverseMass + circle.inverseMass +
            normalLeverBox * normalLeverBox * box.inverseInertia +
            normalLeverCircle * normalLeverCircle * circle.inverseInertia
        if (normalMass <= 0.0) return

        val normalSpeed = (pointVelocity(motionCircle, armCircle) -
            pointVelocity(motionBox, armBox)).dot(normal)
        val oldNormalImpulse = contact.normalImpulse
        val proposedNormalImpulse = oldNormalImpulse +
            (contact.targetNormalVelocity - normalSpeed) / normalMass
        contact.normalImpulse = max(0.0, proposedNormalImpulse)
        val normalDelta = contact.normalImpulse - oldNormalImpulse
        applyPairImpulse(
            box, circle, motionBox, motionCircle, armBox, armCircle, normal * normalDelta,
        )

        if (!contact.frictionEnabled || contact.normalImpulse <= 0.0 || contact.friction <= 0.0) return
        val tangentLeverBox = armBox.cross(tangent)
        val tangentLeverCircle = armCircle.cross(tangent)
        val tangentMass = box.inverseMass + circle.inverseMass +
            tangentLeverBox * tangentLeverBox * box.inverseInertia +
            tangentLeverCircle * tangentLeverCircle * circle.inverseInertia
        if (tangentMass <= 0.0) return
        val tangentSpeed = (pointVelocity(motionCircle, armCircle) -
            pointVelocity(motionBox, armBox)).dot(tangent)
        val oldTangentImpulse = contact.tangentImpulse
        val proposedTangentImpulse = oldTangentImpulse - tangentSpeed / tangentMass
        val frictionLimit = contact.friction * contact.normalImpulse
        contact.tangentImpulse = proposedTangentImpulse.coerceIn(-frictionLimit, frictionLimit)
        val tangentDelta = contact.tangentImpulse - oldTangentImpulse
        applyPairImpulse(
            box, circle, motionBox, motionCircle, armBox, armCircle, tangent * tangentDelta,
        )
    }

    /**
     * Oriented box pairs include dynamic-vs-static and dynamic-vs-dynamic contacts.
     * The SAT axis order is A-X, A-Y, B-X, B-Y; ties retain the first axis.
     */
    private fun generateBoxPairContacts(motions: List<MutableMotion>): List<BoxPairContact> {
        val result = mutableListOf<BoxPairContact>()
        for (aIndex in bodies.indices) {
            val a = bodies[aIndex]
            if (a.shape !is Shape.Box) continue
            for (bIndex in aIndex + 1 until bodies.size) {
                val b = bodies[bIndex]
                if (b.shape !is Shape.Box || (a.isStatic && b.isStatic)) continue
                val geometry = boxBoxGeometry(a.position, a.rotation, b.position, b.rotation, a.shape, b.shape)
                if (geometry.gap > speculativeMargin(a, b, ruleset)) continue

                val armA = geometry.point - a.position
                val armB = geometry.point - b.position
                val relative = pointVelocity(motions[bIndex], armB) - pointVelocity(motions[aIndex], armA)
                val incomingNormalVelocity = relative.dot(geometry.normal)
                val restitution = max(a.material.restitution, b.material.restitution)
                val friction = sqrt(a.material.friction * b.material.friction)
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
                result += BoxPairContact(
                    aIndex = aIndex,
                    bIndex = bIndex,
                    normal = geometry.normal,
                    gap = geometry.gap,
                    targetNormalVelocity = target,
                    friction = friction,
                    frictionEnabled = actualContact || predictedImpact,
                    armA = armA,
                    armB = armB,
                )
            }
        }
        return result.sortedWith(compareBy<BoxPairContact> { bodies[it.aIndex].id }.thenBy { bodies[it.bIndex].id })
    }

    private fun boxBoxGeometry(
        positionA: Vec2,
        rotationA: Rotation,
        positionB: Vec2,
        rotationB: Rotation,
        shapeA: Shape,
        shapeB: Shape,
    ): BoxPairGeometry {
        val a = shapeA as Shape.Box
        val b = shapeB as Shape.Box
        val axisAX = rotate(Vec2(1.0, 0.0), rotationA)
        val axisAY = rotate(Vec2(0.0, 1.0), rotationA)
        val axisBX = rotate(Vec2(1.0, 0.0), rotationB)
        val axisBY = rotate(Vec2(0.0, 1.0), rotationB)
        val axes = listOf(axisAX, axisAY, axisBX, axisBY)
        val delta = positionB - positionA

        fun radius(shape: Shape.Box, rotation: Rotation, axis: Vec2): Double {
            val x = rotate(Vec2(1.0, 0.0), rotation)
            val y = rotate(Vec2(0.0, 1.0), rotation)
            return shape.hx * abs(axis.dot(x)) + shape.hy * abs(axis.dot(y))
        }

        var selectedAxis = axes.first()
        var selectedSignedDistance = delta.dot(selectedAxis)
        var selectedSeparation = abs(selectedSignedDistance) - radius(a, rotationA, selectedAxis) - radius(b, rotationB, selectedAxis)
        for (axisIndex in 1 until axes.size) {
            val axis = axes[axisIndex]
            val signedDistance = delta.dot(axis)
            val separation = abs(signedDistance) - radius(a, rotationA, axis) - radius(b, rotationB, axis)
            // The largest separating projection is the conservative gap; while overlapping,
            // the largest (least negative) projection is the minimum-penetration axis.
            if (separation > selectedSeparation) {
                selectedAxis = axis
                selectedSignedDistance = signedDistance
                selectedSeparation = separation
            }
        }
        val normal = if (selectedSignedDistance >= 0.0) selectedAxis else -selectedAxis
        val tangent = Vec2(-normal.y, normal.x)
        val radiusAN = radius(a, rotationA, normal)
        val radiusBN = radius(b, rotationB, normal)
        val faceA = positionA.dot(normal) + radiusAN
        val faceB = positionB.dot(normal) - radiusBN
        val radiusAT = radius(a, rotationA, tangent)
        val radiusBT = radius(b, rotationB, tangent)
        val centerAT = positionA.dot(tangent)
        val centerBT = positionB.dot(tangent)
        val overlapLow = max(centerAT - radiusAT, centerBT - radiusBT)
        val overlapHigh = min(centerAT + radiusAT, centerBT + radiusBT)
        val tangentCoordinate = if (overlapLow <= overlapHigh) {
            0.5 * (overlapLow + overlapHigh)
        } else {
            0.5 * (centerAT + centerBT)
        }
        val point = normal * (0.5 * (faceA + faceB)) + tangent * tangentCoordinate
        return BoxPairGeometry(normal, selectedSeparation, point)
    }

    private fun pointVelocity(motion: MutableMotion, arm: Vec2): Vec2 = Vec2(
        motion.vx - motion.omega * arm.y,
        motion.vy + motion.omega * arm.x,
    )

    private fun solveBoxPairContact(contact: BoxPairContact, motions: MutableList<MutableMotion>) {
        val a = bodies[contact.aIndex]
        val b = bodies[contact.bIndex]
        val motionA = motions[contact.aIndex]
        val motionB = motions[contact.bIndex]
        val normal = contact.normal
        val tangent = Vec2(-normal.y, normal.x)
        val armA = contact.armA
        val armB = contact.armB
        val normalLeverA = armA.cross(normal)
        val normalLeverB = armB.cross(normal)
        val normalMass = a.inverseMass + b.inverseMass +
            normalLeverA * normalLeverA * a.inverseInertia +
            normalLeverB * normalLeverB * b.inverseInertia
        if (normalMass <= 0.0) return
        val normalSpeed = (pointVelocity(motionB, armB) - pointVelocity(motionA, armA)).dot(normal)
        val oldNormalImpulse = contact.normalImpulse
        val proposedNormalImpulse = oldNormalImpulse +
            (contact.targetNormalVelocity - normalSpeed) / normalMass
        contact.normalImpulse = max(0.0, proposedNormalImpulse)
        val normalDelta = contact.normalImpulse - oldNormalImpulse
        applyPairImpulse(a, b, motionA, motionB, armA, armB, normal * normalDelta)

        if (!contact.frictionEnabled || contact.normalImpulse <= 0.0 || contact.friction <= 0.0) return
        val tangentLeverA = armA.cross(tangent)
        val tangentLeverB = armB.cross(tangent)
        val tangentMass = a.inverseMass + b.inverseMass +
            tangentLeverA * tangentLeverA * a.inverseInertia +
            tangentLeverB * tangentLeverB * b.inverseInertia
        if (tangentMass <= 0.0) return
        val tangentSpeed = (pointVelocity(motionB, armB) - pointVelocity(motionA, armA)).dot(tangent)
        val oldTangentImpulse = contact.tangentImpulse
        val proposedTangentImpulse = oldTangentImpulse - tangentSpeed / tangentMass
        val frictionLimit = contact.friction * contact.normalImpulse
        contact.tangentImpulse = proposedTangentImpulse.coerceIn(-frictionLimit, frictionLimit)
        val tangentDelta = contact.tangentImpulse - oldTangentImpulse
        applyPairImpulse(a, b, motionA, motionB, armA, armB, tangent * tangentDelta)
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

    private fun applyBoxPositionProjection(
        contacts: List<CircleBoxContact>,
        positions: MutableList<Vec2>,
        rotations: List<Rotation>,
    ) {
        val correctionByBody = mutableMapOf<Int, Double>()
        repeat(ruleset.positionIterations) {
            contacts.forEach { contact ->
                val circle = bodies[contact.circleIndex]
                val box = bodies[contact.boxIndex]
                val radius = (circle.shape as Shape.Circle).radius
                val geometry = circleBoxGeometry(
                    positions[contact.circleIndex], radius,
                    positions[contact.boxIndex], rotations[contact.boxIndex], box.shape as Shape.Box,
                )
                val penetration = max(0.0, -geometry.gap - ruleset.positionSlop)
                if (penetration <= 0.0) return@forEach
                val inverseMassSum = circle.inverseMass + box.inverseMass
                if (inverseMassSum <= 0.0) return@forEach
                val usedCircle = correctionByBody[circle.id] ?: 0.0
                val usedBox = correctionByBody[box.id] ?: 0.0
                val remainingCircle = max(0.0, ruleset.maxCorrectionPerBodyPerTick - usedCircle)
                val remainingBox = max(0.0, ruleset.maxCorrectionPerBodyPerTick - usedBox)
                if (remainingCircle <= 0.0 && remainingBox <= 0.0) return@forEach
                val requested = min(penetration, ruleset.maxCorrectionPerContactPerIteration)
                val circleCorrection = min(requested * circle.inverseMass / inverseMassSum, remainingCircle)
                val boxCorrection = min(requested * box.inverseMass / inverseMassSum, remainingBox)
                positions[contact.circleIndex] = positions[contact.circleIndex] + geometry.normal * circleCorrection
                positions[contact.boxIndex] = positions[contact.boxIndex] - geometry.normal * boxCorrection
                correctionByBody[circle.id] = usedCircle + circleCorrection
                correctionByBody[box.id] = usedBox + boxCorrection
            }
        }
        contacts.forEach { contact ->
            val circle = bodies[contact.circleIndex]
            val box = bodies[contact.boxIndex]
            val radius = (circle.shape as Shape.Circle).radius
            val residual = max(0.0, -circleBoxGeometry(
                positions[contact.circleIndex], radius,
                positions[contact.boxIndex], rotations[contact.boxIndex], box.shape as Shape.Box,
            ).gap)
            if (residual > ruleset.maxResidualPenetration) {
                throw TickRejected(FailureCode.PROJECTION_LIMIT_EXCEEDED, min(circle.id, box.id))
            }
        }
    }

    private fun applyBoxPairPositionProjection(
        contacts: List<BoxPairContact>,
        positions: MutableList<Vec2>,
        rotations: List<Rotation>,
    ) {
        val correctionByBody = mutableMapOf<Int, Double>()
        repeat(ruleset.positionIterations) {
            contacts.forEach { contact ->
                val a = bodies[contact.aIndex]
                val b = bodies[contact.bIndex]
                val geometry = boxBoxGeometry(
                    positions[contact.aIndex], rotations[contact.aIndex],
                    positions[contact.bIndex], rotations[contact.bIndex], a.shape, b.shape,
                )
                val penetration = max(0.0, -geometry.gap - ruleset.positionSlop)
                if (penetration <= 0.0) return@forEach
                val inverseMassSum = a.inverseMass + b.inverseMass
                if (inverseMassSum <= 0.0) return@forEach
                val usedA = correctionByBody[a.id] ?: 0.0
                val usedB = correctionByBody[b.id] ?: 0.0
                val remainingA = max(0.0, ruleset.maxCorrectionPerBodyPerTick - usedA)
                val remainingB = max(0.0, ruleset.maxCorrectionPerBodyPerTick - usedB)
                if (remainingA <= 0.0 && remainingB <= 0.0) return@forEach
                val requested = min(penetration, ruleset.maxCorrectionPerContactPerIteration)
                val correctionA = min(requested * a.inverseMass / inverseMassSum, remainingA)
                val correctionB = min(requested * b.inverseMass / inverseMassSum, remainingB)
                positions[contact.aIndex] = positions[contact.aIndex] - geometry.normal * correctionA
                positions[contact.bIndex] = positions[contact.bIndex] + geometry.normal * correctionB
                correctionByBody[a.id] = usedA + correctionA
                correctionByBody[b.id] = usedB + correctionB
            }
        }
        contacts.forEach { contact ->
            val a = bodies[contact.aIndex]
            val b = bodies[contact.bIndex]
            val residual = max(0.0, -boxBoxGeometry(
                positions[contact.aIndex], rotations[contact.aIndex],
                positions[contact.bIndex], rotations[contact.bIndex], a.shape, b.shape,
            ).gap)
            if (residual > ruleset.maxResidualPenetration) {
                throw TickRejected(FailureCode.PROJECTION_LIMIT_EXCEEDED, min(a.id, b.id))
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

    private fun kineticEnergy(motions: List<MutableMotion>): Double {
        var total = 0.0
        bodies.forEachIndexed { index, body ->
            if (!body.isStatic) {
                val motion = motions[index]
                total += 0.5 * body.mass * (motion.vx * motion.vx + motion.vy * motion.vy)
                total += 0.5 * body.inertia * motion.omega * motion.omega
            }
        }
        if (!total.isFinite()) throw TickRejected(FailureCode.NON_FINITE_STATE, null)
        return total
    }

    private fun pairKineticEnergy(aIndex: Int, bIndex: Int, motions: List<MutableMotion>): Double {
        fun bodyEnergy(index: Int): Double {
            val body = bodies[index]
            if (body.isStatic) return 0.0
            val motion = motions[index]
            return 0.5 * body.mass * (motion.vx * motion.vx + motion.vy * motion.vy) +
                0.5 * body.inertia * motion.omega * motion.omega
        }
        val result = bodyEnergy(aIndex) + bodyEnergy(bIndex)
        if (!result.isFinite()) throw TickRejected(FailureCode.NON_FINITE_STATE, null)
        return result
    }

    private inline fun measureContactEnergy(
        aIndex: Int,
        bIndex: Int,
        actualContact: Boolean,
        motions: List<MutableMotion>,
        tickEnergy: TickEnergyDelta,
        solve: () -> Unit,
    ) {
        val before = pairKineticEnergy(aIndex, bIndex, motions)
        solve()
        val delta = pairKineticEnergy(aIndex, bIndex, motions) - before
        if (!delta.isFinite()) throw TickRejected(FailureCode.NON_FINITE_STATE, null)
        if (actualContact) tickEnergy.actualContactImpulseDeltaJ += delta
        else tickEnergy.speculativeConstraintDeltaJ += delta
        if (!tickEnergy.actualContactImpulseDeltaJ.isFinite() || !tickEnergy.speculativeConstraintDeltaJ.isFinite()) {
            throw TickRejected(FailureCode.NON_FINITE_STATE, null)
        }
    }

    private fun gravityWorkFromDrift(driftPositions: List<Vec2>): Double {
        var work = 0.0
        bodies.forEachIndexed { index, body ->
            if (!body.isStatic) {
                val dy = driftPositions[index].y - body.position.y
                work -= body.mass * ruleset.gravityMagnitude * dy
            }
        }
        if (!work.isFinite()) throw TickRejected(FailureCode.NON_FINITE_STATE, null)
        return work
    }

    private fun projectionPotentialDelta(
        driftPositions: List<Vec2>,
        projectedPositions: List<Vec2>,
    ): Double {
        var delta = 0.0
        bodies.forEachIndexed { index, body ->
            if (!body.isStatic) {
                delta += body.mass * ruleset.gravityMagnitude *
                    (projectedPositions[index].y - driftPositions[index].y)
            }
        }
        if (!delta.isFinite()) throw TickRejected(FailureCode.NON_FINITE_STATE, null)
        return delta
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
        val circleArm: Vec2,
        val boxArm: Vec2,
        var normalImpulse: Double = 0.0,
        var tangentImpulse: Double = 0.0,
    )

    private data class BoxGeometry(val normal: Vec2, val gap: Double, val point: Vec2)

    private data class BoxPairGeometry(val normal: Vec2, val gap: Double, val point: Vec2)

    private data class BoxPairContact(
        val aIndex: Int,
        val bIndex: Int,
        val normal: Vec2,
        val gap: Double,
        val targetNormalVelocity: Double,
        val friction: Double,
        val frictionEnabled: Boolean,
        val armA: Vec2,
        val armB: Vec2,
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

        internal fun restore(
            tick: Long,
            bodies: List<Body>,
            ruleset: ChaosRuleset,
            energyLedger: EnergyLedger,
        ): PhysicsWorld {
            require(bodies.any { !it.isStatic })
            require(bodies.none { it.isStatic && it.shape !is Shape.Box })
            return PhysicsWorld(tick, bodies, ruleset, WorldStatus.Running, energyLedger)
        }

        /** Dynamic circles collide with circles and boxes; dynamic boxes collide with static or dynamic boxes. */
        fun create(scenario: Scenario): PhysicsWorld {
            scenario.bodies.forEach { body ->
                if (body.isStatic) {
                    require(body.shape is Shape.Box) { "Static colliders must be rectangular boxes" }
                }
            }
            require(scenario.bodies.any { !it.isStatic }) { "World requires at least one dynamic body" }
            return PhysicsWorld(0L, scenario.bodies, scenario.ruleset, WorldStatus.Running)
        }
    }
}
