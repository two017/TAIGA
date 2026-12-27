package app.taiga.chaos.engine

/** Cumulative, explicitly separated accounting for one committed simulation run. */
data class EnergyLedger(
    val completedTicks: Long = 0L,
    val gravityWorkJ: Double = 0.0,
    val actualContactImpulseDeltaJ: Double = 0.0,
    val speculativeConstraintDeltaJ: Double = 0.0,
    val projectionPotentialDeltaJ: Double = 0.0,
    val actuatorWorkJ: Double = 0.0,
    val integratorResidualJ: Double = 0.0,
) {
    init {
        require(completedTicks >= 0L)
        require(
            gravityWorkJ.isFinite() && actualContactImpulseDeltaJ.isFinite() &&
                speculativeConstraintDeltaJ.isFinite() && projectionPotentialDeltaJ.isFinite() &&
                actuatorWorkJ.isFinite() && integratorResidualJ.isFinite()
        ) { "Energy ledger values must be finite" }
    }

    internal fun addTick(delta: TickEnergyDelta): EnergyLedger = EnergyLedger(
        completedTicks = Math.addExact(completedTicks, 1L),
        gravityWorkJ = gravityWorkJ + delta.gravityWorkJ,
        actualContactImpulseDeltaJ = actualContactImpulseDeltaJ + delta.actualContactImpulseDeltaJ,
        speculativeConstraintDeltaJ = speculativeConstraintDeltaJ + delta.speculativeConstraintDeltaJ,
        projectionPotentialDeltaJ = projectionPotentialDeltaJ + delta.projectionPotentialDeltaJ,
        actuatorWorkJ = actuatorWorkJ + delta.actuatorWorkJ,
        integratorResidualJ = integratorResidualJ + delta.integratorResidualJ,
    )

    companion object {
        val ZERO = EnergyLedger()
    }
}

/** Mutable accumulator used only while evaluating one atomic tick. */
internal data class TickEnergyDelta(
    var gravityWorkJ: Double = 0.0,
    var actualContactImpulseDeltaJ: Double = 0.0,
    var speculativeConstraintDeltaJ: Double = 0.0,
    var projectionPotentialDeltaJ: Double = 0.0,
    var actuatorWorkJ: Double = 0.0,
    var integratorResidualJ: Double = 0.0,
)
