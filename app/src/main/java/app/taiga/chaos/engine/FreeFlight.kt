package app.taiga.chaos.engine

/** Minimal fixed-step constant-gravity free-flight integrator. */
object FreeFlight {
    private val HALF_GRAVITY_STEP: Vec2 = GRAVITY * (0.5 * DT)

    fun step(body: Body): Body {
        if (body.isStatic) return body

        val velocityHalf = body.velocity + HALF_GRAVITY_STEP
        val positionNext = body.position + velocityHalf * DT
        val velocityNext = velocityHalf + HALF_GRAVITY_STEP
        val rotationNext = if (body.angularVelocity == 0.0) {
            body.rotation
        } else {
            body.rotation.rotated(body.angularVelocity * DT)
        }

        val next = body.withMotion(
            position = positionNext,
            velocity = velocityNext,
            rotation = rotationNext,
            angularVelocity = body.angularVelocity,
        )
        require(next.velocity.length <= V_MAX) {
            "Body ${body.id} velocity exceeds the supported envelope $V_MAX after free flight"
        }
        return next
    }

    fun step(bodies: List<Body>): List<Body> = bodies.map(::step)
}
