package app.taiga.intelligence

import java.security.MessageDigest

enum class IntelligenceAgent(val wireName: String) {
    STRATEGIST("strategist"),
    STATISTICIAN("statistician"),
    PSYCHOLOGIST("psychologist"),
    SCOUT("scout"),
    FORECASTER("forecaster");

    companion object {
        fun fromWireName(raw: String): IntelligenceAgent? =
            entries.firstOrNull { it.wireName.equals(raw.trim(), ignoreCase = true) }
    }
}

enum class EventStreamProvenance {
    /** Real-time or server/engine-emitted events eligible for live commentary. */
    VERIFIED_LIVE,

    /** Manually entered match summary or partial event list; historical summaries only. */
    MANUAL_LOG,

    /** Imported external session (e.g. bloob.io) without guaranteed real-time state integrity. */
    EXTERNAL_IMPORT,

    /** Disputed or incomplete record; blocked from live commentary and authoritative claims. */
    INCOMPLETE_OR_DISPUTED,
}

enum class AnalysisMode {
    LIVE_COMMENTARY,
    HISTORICAL_SUMMARY,
}

enum class IntelligenceTriggerKind {
    UNUSUAL_TACTICAL_CHOICE,
    STATISTICAL_MILESTONE,
    REPEATED_BEHAVIORAL_PATTERN,
    MATCHUP_QUERY,
    FORECAST_CHECKPOINT,
}

data class IntelligenceEventTrigger(
    val eventId: String,
    val subjectPlayerId: String,
    val matchId: String?,
    val gameKey: String,
    val kind: IntelligenceTriggerKind,
    val requestedMode: AnalysisMode,
    val streamProvenance: EventStreamProvenance,
    val observationCount: Int,
    val analysisKey: String,
) {
    fun validate(authorizedMembers: Set<String>) {
        require(eventId.isNotBlank()) { "eventId is required" }
        require(subjectPlayerId in authorizedMembers) { "subjectPlayerId must be a canonical TAIGA member" }
        require(gameKey.isNotBlank()) { "gameKey is required" }
        require(observationCount >= 0) { "observationCount cannot be negative" }
        require(analysisKey.isNotBlank()) { "analysisKey is required" }
    }
}

data class RoutedAgentJob(
    val jobId: String,
    val agent: IntelligenceAgent,
    val mode: AnalysisMode,
    val subjectPlayerId: String,
    val matchId: String?,
    val eventId: String,
    val analysisKey: String,
)

data class RoutingDecision(
    val jobs: List<RoutedAgentJob>,
    val skippedReasons: List<String>,
)

data class IntelligenceRoutingPolicy(
    val minObservationsForPsychologist: Int = 5,
    val maxJobsPerMatch: Int = 8,
    val maxJobsPerPlayerWindow: Int = 12,
) {
    init {
        require(minObservationsForPsychologist >= 2) { "psychologist requires multiple observations" }
        require(maxJobsPerMatch > 0) { "maxJobsPerMatch must be positive" }
        require(maxJobsPerPlayerWindow > 0) { "maxJobsPerPlayerWindow must be positive" }
    }
}

/**
 * In-memory deduplication & rate-limit guard for deterministic tests and planner simulation.
 * Production enforcement must persist job keys and counters atomically server-side.
 */
class IntelligenceDispatchGuard(
    private val policy: IntelligenceRoutingPolicy = IntelligenceRoutingPolicy(),
    existingJobIds: Iterable<String> = emptyList(),
) {
    private val seenJobIds = existingJobIds.toMutableSet()
    private val jobsByMatch = mutableMapOf<String, Int>()
    private val jobsByPlayer = mutableMapOf<String, Int>()

    @Synchronized
    fun tryReserve(job: RoutedAgentJob): String? {
        if (job.jobId in seenJobIds) {
            return "Duplicate job ignored: ${job.jobId}"
        }
        val playerCount = jobsByPlayer[job.subjectPlayerId] ?: 0
        if (playerCount >= policy.maxJobsPerPlayerWindow) {
            return "Player rate limit reached for ${job.subjectPlayerId} (${policy.maxJobsPerPlayerWindow})"
        }
        if (job.matchId != null) {
            val matchCount = jobsByMatch[job.matchId] ?: 0
            if (matchCount >= policy.maxJobsPerMatch) {
                return "Match rate limit reached for ${job.matchId} (${policy.maxJobsPerMatch})"
            }
            jobsByMatch[job.matchId] = matchCount + 1
        }
        seenJobIds.add(job.jobId)
        jobsByPlayer[job.subjectPlayerId] = playerCount + 1
        return null
    }
}

/**
 * Deterministically routes an incoming trigger to only the relevant specialized agent(s).
 * Enforces stream provenance for live commentary and minimum sample size for Psychologist.
 */
fun routeIntelligenceEvent(
    trigger: IntelligenceEventTrigger,
    authorizedMembers: Set<String>,
    policy: IntelligenceRoutingPolicy = IntelligenceRoutingPolicy(),
    guard: IntelligenceDispatchGuard? = null,
): RoutingDecision {
    trigger.validate(authorizedMembers)
    val skipped = mutableListOf<String>()

    if (trigger.streamProvenance == EventStreamProvenance.INCOMPLETE_OR_DISPUTED) {
        return RoutingDecision(
            jobs = emptyList(),
            skippedReasons = listOf("Incomplete or disputed record (${trigger.eventId}) cannot trigger automated agent jobs."),
        )
    }

    val effectiveMode = if (
        trigger.requestedMode == AnalysisMode.LIVE_COMMENTARY &&
        trigger.streamProvenance != EventStreamProvenance.VERIFIED_LIVE
    ) {
        skipped += "Live commentary blocked for ${trigger.streamProvenance}; downgraded to historical summary only."
        AnalysisMode.HISTORICAL_SUMMARY
    } else {
        trigger.requestedMode
    }

    val targetAgent = when (trigger.kind) {
        IntelligenceTriggerKind.UNUSUAL_TACTICAL_CHOICE -> IntelligenceAgent.STRATEGIST
        IntelligenceTriggerKind.STATISTICAL_MILESTONE -> IntelligenceAgent.STATISTICIAN
        IntelligenceTriggerKind.REPEATED_BEHAVIORAL_PATTERN -> {
            if (trigger.observationCount < policy.minObservationsForPsychologist) {
                skipped += "Psychologist skipped: ${trigger.observationCount} observations < minimum ${policy.minObservationsForPsychologist}."
                null
            } else {
                IntelligenceAgent.PSYCHOLOGIST
            }
        }
        IntelligenceTriggerKind.MATCHUP_QUERY -> IntelligenceAgent.SCOUT
        IntelligenceTriggerKind.FORECAST_CHECKPOINT -> IntelligenceAgent.FORECASTER
    } ?: return RoutingDecision(jobs = emptyList(), skippedReasons = skipped)

    val job = RoutedAgentJob(
        jobId = "intel:${targetAgent.wireName}:${trigger.eventId}:${trigger.analysisKey}",
        agent = targetAgent,
        mode = effectiveMode,
        subjectPlayerId = trigger.subjectPlayerId,
        matchId = trigger.matchId,
        eventId = trigger.eventId,
        analysisKey = trigger.analysisKey,
    )

    val rejection = guard?.tryReserve(job)
    if (rejection != null) {
        skipped += rejection
        return RoutingDecision(jobs = emptyList(), skippedReasons = skipped)
    }

    return RoutingDecision(jobs = listOf(job), skippedReasons = skipped)
}

// ---- Strict Output Contract & Evidence/Scope Quarantine Gate ----

data class IntelligenceFinding(
    val claim: String,
    val evidenceIds: List<String>,
    val confidence: Double,
    val observationCount: Int = 1,
    val gameKey: String? = null,
    val dateRange: String? = null,
    val speculative: Boolean = false,
)

data class AgentAnalysisReport(
    val agent: IntelligenceAgent,
    val subjectPlayerId: String,
    val matchId: String?,
    val summary: String,
    val findings: List<IntelligenceFinding>,
    val limitations: List<String>,
    val generatedAt: Long,
    val modelVersion: String,
    val promptVersion: String = "v1",
    val schemaVersion: String = "v1",
)

enum class ReportValidationStatus { ACCEPTED, QUARANTINED }

data class ReportValidationResult(
    val status: ReportValidationStatus,
    val violations: List<String>,
) {
    val accepted: Boolean get() = status == ReportValidationStatus.ACCEPTED
}

/**
 * Defense-in-depth deterministic scope lints matching specs/INTELLIGENCE.md:
 * - Psychologist: strictly observable behavior; no clinical diagnoses or hidden-mental-state claims.
 * - Strategist: must not assert private unobservable intention.
 */
private val PSYCHOLOGIST_DISALLOWED_PATTERNS = listOf(
    Regex("\\b(depress(ed|ion)|anxiety disorder|adhd|bipolar|narcissis(t|m|tic)|psychopath|sociopath|neurotic|trauma|mental (illness|disorder)|clinical(ly)? diagnos\\w*)\\b", RegexOption.IGNORE_CASE),
    Regex("\\b(secretly (wanted|felt|feared|hated)|deep down|subconscious(ly)?|hidden motive|in their head)\\b", RegexOption.IGNORE_CASE),
)

private val STRATEGIST_PRIVATE_INTENT_PATTERN = Regex(
    "\\b(secretly intended|private(ly)? intended|wanted to humiliate|intended to sabotage)\\b",
    RegexOption.IGNORE_CASE,
)

fun validateAgentReport(
    report: AgentAnalysisReport,
    validEvidenceIds: Set<String>,
    authorizedMembers: Set<String>,
    lowSampleThreshold: Int = 3,
): ReportValidationResult {
    val violations = mutableListOf<String>()

    if (report.subjectPlayerId !in authorizedMembers) {
        violations += "subjectPlayerId '${report.subjectPlayerId}' is not an authorized TAIGA member."
    }
    if (report.summary.isBlank()) {
        violations += "summary is required."
    }
    if (report.generatedAt <= 0L) {
        violations += "generatedAt must be positive."
    }
    if (report.modelVersion.isBlank()) {
        violations += "modelVersion is required."
    }
    if (report.promptVersion.isBlank() || report.schemaVersion.isBlank()) {
        violations += "promptVersion and schemaVersion are required."
    }
    if (report.findings.isEmpty()) {
        violations += "at least one finding is required."
    }

    var hasLowSampleFinding = false
    report.findings.forEachIndexed { idx, finding ->
        if (finding.claim.isBlank()) {
            violations += "finding[$idx] claim is blank."
        }
        if (!finding.confidence.isFinite() || finding.confidence !in 0.0..1.0) {
            violations += "finding[$idx] confidence must be finite in [0, 1]."
        }
        if (finding.observationCount <= 0) {
            violations += "finding[$idx] observationCount must be positive."
        }
        if (finding.observationCount < lowSampleThreshold) {
            hasLowSampleFinding = true
        }
        if (finding.evidenceIds.isEmpty()) {
            violations += "finding[$idx] must cite at least one evidenceId."
        } else {
            val missing = finding.evidenceIds.filter { it.isBlank() || it !in validEvidenceIds }
            if (missing.isNotEmpty()) {
                violations += "finding[$idx] references unresolvable evidenceIds: ${missing.joinToString(", ")}."
            }
        }
    }

    if (hasLowSampleFinding && report.limitations.none { it.isNotBlank() }) {
        violations += "low sample size (< $lowSampleThreshold observations) must be disclosed in limitations."
    }

    val allText = buildString {
        append(report.summary)
        report.findings.forEach { append('\n').append(it.claim) }
    }

    if (report.agent == IntelligenceAgent.PSYCHOLOGIST) {
        for (pattern in PSYCHOLOGIST_DISALLOWED_PATTERNS) {
            val match = pattern.find(allText)
            if (match != null) {
                violations += "psychologist scope violation: disallowed clinical/hidden-state phrasing '${match.value}'."
            }
        }
    }

    if (report.agent == IntelligenceAgent.STRATEGIST) {
        val match = STRATEGIST_PRIVATE_INTENT_PATTERN.find(allText)
        if (match != null) {
            violations += "strategist scope violation: private intention claim '${match.value}'."
        }
    }

    return ReportValidationResult(
        status = if (violations.isEmpty()) ReportValidationStatus.ACCEPTED else ReportValidationStatus.QUARANTINED,
        violations = violations,
    )
}

// ---- Deterministic Caching & Player Dossier Contract ----

/**
 * Deterministic cache key combining subject, sorted unique source records, agent, task,
 * and prompt/schema/model versions.
 */
fun buildIntelligenceCacheKey(
    subjectPlayerId: String,
    sourceRecordIds: Iterable<String>,
    agent: IntelligenceAgent,
    task: String,
    promptVersion: String,
    schemaVersion: String,
    modelVersion: String,
): String {
    require(subjectPlayerId.isNotBlank()) { "subjectPlayerId is required" }
    require(task.isNotBlank()) { "task is required" }
    require(promptVersion.isNotBlank() && schemaVersion.isNotBlank() && modelVersion.isNotBlank()) {
        "promptVersion, schemaVersion, and modelVersion are required"
    }
    val sortedRecords = sourceRecordIds
        .map { it.trim() }
        .filter { it.isNotEmpty() }
        .distinct()
        .sorted()
    require(sortedRecords.isNotEmpty()) { "at least one source record ID is required for caching" }

    val canonical = listOf(
        "subject=$subjectPlayerId",
        "agent=${agent.wireName}",
        "task=${task.trim()}",
        "prompt=${promptVersion.trim()}",
        "schema=${schemaVersion.trim()}",
        "model=${modelVersion.trim()}",
        "records=${sortedRecords.joinToString(",")}",
    ).joinToString("|")

    val digest = MessageDigest.getInstance("SHA-256").digest(canonical.toByteArray(Charsets.UTF_8))
    return digest.joinToString("") { "%02x".format(it) }
}

data class GameSkillSnapshot(
    val gameKey: String,
    val appearances: Int,
    val decisiveResults: Int,
    val resultRate: Double?,
)

data class PlayerIntelligenceDossier(
    val playerId: String,
    val profileVersion: Int,
    val generatedAt: Long,
    val gameMetrics: List<GameSkillSnapshot>,
    val evidenceMatchIds: Set<String>,
    val forecastIds: List<String>,
    val compositeCrossGameScore: Double? = null,
    val compositeScoreJustification: String? = null,
) {
    fun validate(authorizedMembers: Set<String>) {
        require(playerId in authorizedMembers) { "playerId must be an authorized TAIGA member" }
        require(profileVersion > 0) { "profileVersion must be positive" }
        require(generatedAt > 0L) { "generatedAt must be positive" }
        if (compositeCrossGameScore != null) {
            require(compositeCrossGameScore.isFinite()) { "compositeCrossGameScore must be finite" }
            require(!compositeScoreJustification.isNullOrBlank()) {
                "composite cross-game skill score cannot be published without documented normalisation justification"
            }
        }
    }
}
