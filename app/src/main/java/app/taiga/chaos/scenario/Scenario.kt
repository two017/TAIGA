package app.taiga.chaos.scenario

import app.taiga.chaos.engine.Body
import app.taiga.chaos.engine.ChaosRuleset
import app.taiga.chaos.engine.DT
import app.taiga.chaos.engine.GRAVITY
import app.taiga.chaos.engine.OMEGA_MAX
import app.taiga.chaos.engine.V_MAX
import app.taiga.chaos.engine.Vec2
import kotlin.math.abs

const val SCENARIO_SCHEMA_VERSION = 1

/** Immutable canonical scenario: bodies are always stored in ascending body-id order. */
class Scenario(
    val schemaVersion: Int,
    val engineVersion: String,
    val fixedDt: Double = DT,
    val gravity: Vec2 = GRAVITY,
    bodies: List<Body>,
    val ruleset: ChaosRuleset = ChaosRuleset.MVP,
) {
    val bodies: List<Body> = bodies.sortedBy { it.id }

    init {
        require(schemaVersion == SCENARIO_SCHEMA_VERSION) {
            "Unsupported scenario schema version $schemaVersion"
        }
        require(engineVersion.isNotBlank()) { "Engine version must not be blank" }
        require(engineVersion == ruleset.engineVersion) {
            "Scenario engine version $engineVersion does not match ruleset ${ruleset.engineVersion}"
        }
        require(fixedDt.isFinite() && fixedDt == ruleset.fixedDt) {
            "Scenario fixed timestep must equal ${ruleset.fixedDt}, was $fixedDt"
        }
        require(gravity == GRAVITY && gravity.y == -ruleset.gravityMagnitude) {
            "Scenario gravity must equal $GRAVITY"
        }

        var previousId: Int? = null
        for (body in this.bodies) {
            val prior = previousId
            require(prior == null || body.id > prior) {
                "Scenario body ids must be unique; duplicate id ${body.id}"
            }
            previousId = body.id
            require(body.velocity.length <= V_MAX) {
                "Body ${body.id} velocity exceeds $V_MAX"
            }
            require(abs(body.angularVelocity) <= OMEGA_MAX) {
                "Body ${body.id} angular velocity exceeds $OMEGA_MAX"
            }
        }
    }

    override fun equals(other: Any?): Boolean =
        this === other || (other is Scenario &&
            schemaVersion == other.schemaVersion &&
            engineVersion == other.engineVersion &&
            fixedDt == other.fixedDt &&
            gravity == other.gravity &&
            bodies == other.bodies &&
            ruleset == other.ruleset)

    override fun hashCode(): Int {
        var result = schemaVersion
        result = 31 * result + engineVersion.hashCode()
        result = 31 * result + fixedDt.hashCode()
        result = 31 * result + gravity.hashCode()
        result = 31 * result + bodies.hashCode()
        result = 31 * result + ruleset.hashCode()
        return result
    }

    override fun toString(): String =
        "Scenario(schemaVersion=$schemaVersion, engineVersion=$engineVersion, " +
            "fixedDt=$fixedDt, gravity=$gravity, ruleset=${ruleset.hash()}, bodies=$bodies)"
}
