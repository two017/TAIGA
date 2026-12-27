package app.taiga.signal

import kotlin.math.abs

private const val PROBABILITY_SUM_TOLERANCE = 1e-6
private const val POSTERIOR_NORM_TOLERANCE = 1e-9

enum class CaseOrigin { TRAINING, USER_CREATED }

enum class CaseStatus { DRAFT, ACTIVE, RESOLVED, ARCHIVED }

enum class SourceReliability { HIGH, MEDIUM, LOW, UNVERIFIED }

enum class EvidenceProvenance {
    DIRECT_OBSERVATION,
    TAIGA_RECORD,
    USER_SUBMITTED,
    AI_RED_TEAM_CONFIRMED,
}

enum class AchRating {
    CONSISTENT,
    INCONSISTENT,
    NEUTRAL,
    NOT_APPLICABLE,
}

enum class CorrelatedCluePolicy {
    /** Applies only the first disclosed clue in a dependency group; skips subsequent dependent clues with disclosure. */
    FIRST_IN_GROUP_ONLY,

    /** Rejects naive Bayesian updates if multiple active clues share a dependency group without explicit exclusion. */
    REJECT_CORRELATED,
}

enum class ForecastStatus { FROZEN, RESOLVED, VOIDED }

enum class BrierScoringMode {
    /** Binary single-event Brier score: (p - o)^2 in [0, 1]. Requires exactly 2 mutually exclusive outcomes. */
    BINARY_EVENT,

    /** Multiclass vector Brier score: sum((p_i - o_i)^2) in [0, 2]. */
    MULTICLASS_VECTOR,
}

data class SignalHypothesisV2(
    val hypothesisId: String,
    val name: String,
    val description: String,
    val prior: Double,
) {
    fun validate() {
        require(hypothesisId.isNotBlank()) { "hypothesisId is required" }
        require(name.isNotBlank()) { "hypothesis name is required" }
        require(description.isNotBlank()) { "hypothesis description is required" }
        require(prior.isFinite() && prior in 0.0..1.0) { "prior must be a finite probability in [0, 1]" }
    }
}

/**
 * Evidence ledger entry. Source reliability is stored separately from Bayesian scenario/analyst
 * likelihoods so reliability is never silently conflated with P(E | H).
 */
data class EvidenceItem(
    val evidenceId: String,
    val caseId: String,
    val observation: String,
    val source: String,
    val reliability: SourceReliability,
    val observedAt: Long,
    val authorId: String,
    val provenance: EvidenceProvenance,
    val disclosed: Boolean = true,
    val dependencyGroupId: String? = null,
    val excludeFromNaiveBayes: Boolean = false,
    val likelihoods: List<Double>? = null,
    val confirmedBy: String? = null,
) {
    fun validate(hypothesisCount: Int) {
        require(evidenceId.isNotBlank()) { "evidenceId is required" }
        require(caseId.isNotBlank()) { "caseId is required" }
        require(observation.isNotBlank()) { "observation is required" }
        require(source.isNotBlank()) { "source attribution is required" }
        require(observedAt > 0L) { "observedAt must be positive" }
        require(authorId.isNotBlank()) { "authorId is required" }
        if (dependencyGroupId != null) {
            require(dependencyGroupId.isNotBlank()) { "dependencyGroupId cannot be blank when provided" }
        }
        if (provenance == EvidenceProvenance.AI_RED_TEAM_CONFIRMED) {
            require(!confirmedBy.isNullOrBlank()) {
                "AI red-team suggestions require explicit user confirmation before entering the evidence ledger"
            }
        }
        if (likelihoods != null) {
            require(likelihoods.size == hypothesisCount) {
                "likelihood vector length (${likelihoods.size}) must match hypothesis count ($hypothesisCount)"
            }
            require(likelihoods.all { it.isFinite() && it in 0.0..1.0 }) {
                "likelihoods must be finite probabilities in [0, 1]"
            }
        }
    }
}

data class SignalCaseV2(
    val caseId: String,
    val title: String,
    val brief: String,
    val category: String,
    val origin: CaseOrigin,
    val status: CaseStatus,
    val createdBy: String,
    val createdAt: Long,
    val hypotheses: List<SignalHypothesisV2>,
    val evidence: List<EvidenceItem> = emptyList(),
    val likelihoodSourceNote: String = "Analyst/scenario model inputs (not empirical frequencies).",
) {
    fun validate() {
        require(caseId.isNotBlank()) { "caseId is required" }
        require(title.isNotBlank()) { "title is required" }
        require(brief.isNotBlank()) { "brief is required" }
        require(category.isNotBlank()) { "category is required" }
        require(createdBy.isNotBlank()) { "createdBy is required" }
        require(createdAt > 0L) { "createdAt must be positive" }
        require(hypotheses.size >= 2) { "at least two competing hypotheses are required" }

        val hypothesisIds = HashSet<String>(hypotheses.size)
        hypotheses.forEach { h ->
            h.validate()
            require(hypothesisIds.add(h.hypothesisId)) { "duplicate hypothesisId: ${h.hypothesisId}" }
        }
        val priorSum = hypotheses.sumOf { it.prior }
        require(priorSum.isFinite() && priorSum > 0.0) { "prior mass must be positive and finite" }
        require(abs(priorSum - 1.0) <= PROBABILITY_SUM_TOLERANCE) {
            "hypothesis priors must sum to 1.0 within tolerance (was $priorSum)"
        }

        val evidenceIds = HashSet<String>(evidence.size)
        evidence.forEach { e ->
            require(e.caseId == caseId) { "evidence ${e.evidenceId} belongs to case ${e.caseId}, not $caseId" }
            e.validate(hypotheses.size)
            require(evidenceIds.add(e.evidenceId)) { "duplicate evidenceId: ${e.evidenceId}" }
        }
    }
}

// ---- ACH (Analysis of Competing Hypotheses) ----

data class AchCell(
    val evidenceId: String,
    val hypothesisId: String,
    val rating: AchRating,
    val rationale: String,
    val reviewerId: String,
    val reviewedAt: Long,
) {
    fun validate() {
        require(evidenceId.isNotBlank()) { "evidenceId is required" }
        require(hypothesisId.isNotBlank()) { "hypothesisId is required" }
        require(rationale.isNotBlank()) { "ACH cell rationale is required" }
        require(reviewerId.isNotBlank()) { "reviewerId is required" }
        require(reviewedAt > 0L) { "reviewedAt must be positive" }
    }
}

data class AchHypothesisEvaluation(
    val hypothesisId: String,
    val hypothesisName: String,
    val inconsistentCount: Int,
    val consistentCount: Int,
    val neutralCount: Int,
    val notApplicableCount: Int,
    val unreviewedCount: Int,
    val contradictingEvidenceIds: List<String>,
)

data class AchMatrixReport(
    val caseId: String,
    val disclosedEvidenceCount: Int,
    val hypothesisEvaluations: List<AchHypothesisEvaluation>,
    val totalContradictions: Int,
    val incompleteCellCount: Int,
)

/**
 * Evaluates every hypothesis against all disclosed evidence in the case.
 * Contradictory evidence is surfaced prominently rather than collapsing ACH into a single posterior.
 */
fun evaluateAchMatrix(case: SignalCaseV2, cells: List<AchCell>): AchMatrixReport {
    case.validate()
    val disclosedEvidence = case.evidence.filter { it.disclosed }
    val validEvidenceIds = case.evidence.mapTo(HashSet()) { it.evidenceId }
    val validHypothesisIds = case.hypotheses.mapTo(HashSet()) { it.hypothesisId }

    val cellByPair = LinkedHashMap<Pair<String, String>, AchCell>(cells.size)
    for (cell in cells) {
        cell.validate()
        require(cell.evidenceId in validEvidenceIds) { "ACH cell references unknown evidenceId: ${cell.evidenceId}" }
        require(cell.hypothesisId in validHypothesisIds) { "ACH cell references unknown hypothesisId: ${cell.hypothesisId}" }
        val key = cell.evidenceId to cell.hypothesisId
        require(cellByPair.putIfAbsent(key, cell) == null) {
            "duplicate ACH cell for evidence=${cell.evidenceId}, hypothesis=${cell.hypothesisId}"
        }
    }

    var totalContradictions = 0
    var incompleteCells = 0

    val evaluations = case.hypotheses.map { h ->
        var inconsistent = 0
        var consistent = 0
        var neutral = 0
        var notApplicable = 0
        var unreviewed = 0
        val contradictions = mutableListOf<String>()

        for (ev in disclosedEvidence) {
            val cell = cellByPair[ev.evidenceId to h.hypothesisId]
            when (cell?.rating) {
                AchRating.INCONSISTENT -> {
                    inconsistent++
                    totalContradictions++
                    contradictions += ev.evidenceId
                }
                AchRating.CONSISTENT -> consistent++
                AchRating.NEUTRAL -> neutral++
                AchRating.NOT_APPLICABLE -> notApplicable++
                null -> {
                    unreviewed++
                    incompleteCells++
                }
            }
        }

        AchHypothesisEvaluation(
            hypothesisId = h.hypothesisId,
            hypothesisName = h.name,
            inconsistentCount = inconsistent,
            consistentCount = consistent,
            neutralCount = neutral,
            notApplicableCount = notApplicable,
            unreviewedCount = unreviewed,
            contradictingEvidenceIds = contradictions,
        )
    }

    return AchMatrixReport(
        caseId = case.caseId,
        disclosedEvidenceCount = disclosedEvidence.size,
        hypothesisEvaluations = evaluations,
        totalContradictions = totalContradictions,
        incompleteCellCount = incompleteCells,
    )
}

// ---- Bayesian Engine (Preserved Timeline + Correlated Clue Protection) ----

data class BayesianStep(
    val stepIndex: Int,
    val evidenceId: String?,
    val posterior: List<Double>,
    val applied: Boolean,
    val skippedReason: String? = null,
    val dependencyGroupId: String? = null,
)

data class BayesianTimeline(
    val caseId: String,
    val hypothesisIds: List<String>,
    val steps: List<BayesianStep>,
    val finalPosterior: List<Double>,
    val skippedCorrelatedEvidenceIds: List<String>,
    val assumptionsDisclosed: List<String>,
)

/** P(H_i | E) = P(H_i) * P(E | H_i) / sum_j(P(H_j) * P(E | H_j)). */
fun bayesianPosteriorStep(prior: List<Double>, likelihoods: List<Double>): List<Double> {
    require(prior.size >= 2 && prior.size == likelihoods.size) {
        "prior and likelihood vectors must have equal length >= 2"
    }
    require(prior.all { it.isFinite() && it in 0.0..1.0 }) { "priors must be finite probabilities in [0, 1]" }
    require(likelihoods.all { it.isFinite() && it in 0.0..1.0 }) { "likelihoods must be finite probabilities in [0, 1]" }

    val priorMass = prior.sum()
    require(priorMass.isFinite() && priorMass > 0.0) { "prior mass must be positive and finite" }
    val normalizedPrior = prior.map { it / priorMass }

    val weighted = normalizedPrior.mapIndexed { idx, p -> p * likelihoods[idx] }
    val evidenceMass = weighted.sum()
    require(evidenceMass.isFinite() && evidenceMass > 0.0) {
        "evidence has zero probability under every hypothesis"
    }

    val posterior = weighted.map { it / evidenceMass }
    check(posterior.all { it.isFinite() && it in 0.0..1.0 }) { "posterior contains non-finite values" }
    check(abs(posterior.sum() - 1.0) <= POSTERIOR_NORM_TOLERANCE) {
        "posterior failed normalisation check (sum=${posterior.sum()})"
    }
    return posterior
}

fun computeBayesianTimeline(
    case: SignalCaseV2,
    correlatedPolicy: CorrelatedCluePolicy = CorrelatedCluePolicy.FIRST_IN_GROUP_ONLY,
): BayesianTimeline {
    case.validate()
    val initialPrior = bayesianPosteriorStep(
        prior = case.hypotheses.map { it.prior },
        likelihoods = List(case.hypotheses.size) { 1.0 },
    )

    val steps = mutableListOf(
        BayesianStep(
            stepIndex = 0,
            evidenceId = null,
            posterior = initialPrior,
            applied = true,
        ),
    )

    val seenDependencyGroups = HashSet<String>()
    val skippedCorrelated = mutableListOf<String>()
    var current = initialPrior

    val disclosed = case.evidence.filter { it.disclosed }
    for (ev in disclosed) {
        val nextStepIndex = steps.size
        when {
            ev.excludeFromNaiveBayes -> {
                steps += BayesianStep(
                    stepIndex = nextStepIndex,
                    evidenceId = ev.evidenceId,
                    posterior = current,
                    applied = false,
                    skippedReason = "Explicitly excluded from naive Bayesian update.",
                    dependencyGroupId = ev.dependencyGroupId,
                )
            }
            ev.likelihoods == null -> {
                steps += BayesianStep(
                    stepIndex = nextStepIndex,
                    evidenceId = ev.evidenceId,
                    posterior = current,
                    applied = false,
                    skippedReason = "No likelihood vector supplied; kept for qualitative/ACH review only.",
                    dependencyGroupId = ev.dependencyGroupId,
                )
            }
            ev.dependencyGroupId != null && !seenDependencyGroups.add(ev.dependencyGroupId) -> {
                if (correlatedPolicy == CorrelatedCluePolicy.REJECT_CORRELATED) {
                    throw IllegalArgumentException(
                        "correlated evidence '${ev.evidenceId}' in group '${ev.dependencyGroupId}' " +
                            "cannot be multiplied under naive conditional-independence",
                    )
                }
                skippedCorrelated += ev.evidenceId
                steps += BayesianStep(
                    stepIndex = nextStepIndex,
                    evidenceId = ev.evidenceId,
                    posterior = current,
                    applied = false,
                    skippedReason = "Skipped correlated clue in dependency group '${ev.dependencyGroupId}' to prevent double-counting.",
                    dependencyGroupId = ev.dependencyGroupId,
                )
            }
            else -> {
                current = bayesianPosteriorStep(current, ev.likelihoods)
                steps += BayesianStep(
                    stepIndex = nextStepIndex,
                    evidenceId = ev.evidenceId,
                    posterior = current,
                    applied = true,
                    dependencyGroupId = ev.dependencyGroupId,
                )
            }
        }
    }

    val disclosures = buildList {
        add("Conditional independence is assumed across applied evidence items without a shared dependencyGroupId.")
        add(case.likelihoodSourceNote)
        add("Source reliability is tracked separately in the Evidence Ledger and does not automatically alter likelihoods.")
        if (skippedCorrelated.isNotEmpty()) {
            add("Correlated evidence excluded from naive multiplication: ${skippedCorrelated.joinToString(", ")}.")
        }
    }

    return BayesianTimeline(
        caseId = case.caseId,
        hypothesisIds = case.hypotheses.map { it.hypothesisId },
        steps = steps,
        finalPosterior = current,
        skippedCorrelatedEvidenceIds = skippedCorrelated,
        assumptionsDisclosed = disclosures,
    )
}

// ---- Forecasting Lab & Brier Scoring ----

/** Binary single-event Brier score: (p - o)^2. */
fun binaryBrierScore(probability: Double, happened: Boolean): Double {
    require(probability.isFinite() && probability in 0.0..1.0) { "probability must be finite in [0, 1]" }
    val outcome = if (happened) 1.0 else 0.0
    val diff = probability - outcome
    return diff * diff
}

/** Multiclass Brier score: sum((p_i - o_i)^2). */
fun multiclassBrierScore(probabilities: List<Double>, actualOutcomeIndex: Int): Double {
    require(probabilities.size >= 2) { "at least two outcome probabilities are required" }
    require(actualOutcomeIndex in probabilities.indices) { "actualOutcomeIndex out of bounds" }
    require(probabilities.all { it.isFinite() && it in 0.0..1.0 }) { "probabilities must be finite in [0, 1]" }
    val sum = probabilities.sum()
    require(abs(sum - 1.0) <= PROBABILITY_SUM_TOLERANCE) {
        "forecast probabilities must sum to 1.0 within tolerance (was $sum)"
    }
    return probabilities.indices.sumOf { idx ->
        val outcome = if (idx == actualOutcomeIndex) 1.0 else 0.0
        val diff = probabilities[idx] - outcome
        diff * diff
    }
}

data class ForecastRecord(
    val forecastId: String,
    val caseId: String?,
    val authorId: String,
    val question: String,
    val outcomes: List<String>,
    val probabilities: List<Double>,
    val resolutionCondition: String,
    val dueAt: Long,
    val submittedAt: Long,
    val frozenVersion: Int = 1,
    val scoringMode: BrierScoringMode = if (outcomes.size == 2) BrierScoringMode.BINARY_EVENT else BrierScoringMode.MULTICLASS_VECTOR,
    val status: ForecastStatus = ForecastStatus.FROZEN,
    val resolvedOutcomeIndex: Int? = null,
    val resolvedAt: Long? = null,
    val brierScore: Double? = null,
) {
    fun validate() {
        require(forecastId.isNotBlank()) { "forecastId is required" }
        require(authorId.isNotBlank()) { "authorId is required" }
        require(question.isNotBlank()) { "question is required" }
        require(resolutionCondition.isNotBlank()) { "resolutionCondition is required" }
        require(outcomes.size >= 2 && outcomes.all { it.isNotBlank() }) { "at least two non-blank outcomes are required" }
        require(probabilities.size == outcomes.size) { "probabilities must align with outcomes" }
        require(probabilities.all { it.isFinite() && it in 0.0..1.0 }) { "probabilities must be finite in [0, 1]" }
        val sum = probabilities.sum()
        require(abs(sum - 1.0) <= PROBABILITY_SUM_TOLERANCE) {
            "forecast probabilities must sum to 1.0 within tolerance (was $sum)"
        }
        require(submittedAt > 0L && dueAt > submittedAt) { "submittedAt must precede dueAt" }
        require(frozenVersion >= 1) { "frozenVersion must be >= 1" }
        if (scoringMode == BrierScoringMode.BINARY_EVENT) {
            require(outcomes.size == 2) { "BINARY_EVENT scoring requires exactly 2 outcomes" }
        }
        when (status) {
            ForecastStatus.FROZEN -> {
                require(resolvedOutcomeIndex == null && resolvedAt == null && brierScore == null) {
                    "frozen forecast cannot carry resolution data"
                }
            }
            ForecastStatus.RESOLVED -> {
                val idx = requireNotNull(resolvedOutcomeIndex) { "resolved forecast requires resolvedOutcomeIndex" }
                val resAt = requireNotNull(resolvedAt) { "resolved forecast requires resolvedAt" }
                val score = requireNotNull(brierScore) { "resolved forecast requires brierScore" }
                require(idx in outcomes.indices) { "resolvedOutcomeIndex out of bounds" }
                require(resAt >= submittedAt) { "resolvedAt cannot precede submittedAt" }
                require(score.isFinite() && score >= 0.0) { "brierScore must be finite and non-negative" }
            }
            ForecastStatus.VOIDED -> {
                require(brierScore == null) { "voided forecast cannot carry a brierScore" }
            }
        }
    }
}

/** Resolves a frozen forecast without mutating submitted probabilities or question fields. */
fun resolveForecast(
    forecast: ForecastRecord,
    actualOutcomeIndex: Int,
    resolvedAt: Long,
): ForecastRecord {
    forecast.validate()
    require(forecast.status == ForecastStatus.FROZEN) { "only FROZEN forecasts can be resolved" }
    require(actualOutcomeIndex in forecast.outcomes.indices) { "actualOutcomeIndex out of bounds" }
    require(resolvedAt >= forecast.submittedAt) { "forecast cannot be resolved before it was submitted" }

    val score = when (forecast.scoringMode) {
        BrierScoringMode.BINARY_EVENT -> binaryBrierScore(forecast.probabilities[0], actualOutcomeIndex == 0)
        BrierScoringMode.MULTICLASS_VECTOR -> multiclassBrierScore(forecast.probabilities, actualOutcomeIndex)
    }

    return forecast.copy(
        status = ForecastStatus.RESOLVED,
        resolvedOutcomeIndex = actualOutcomeIndex,
        resolvedAt = resolvedAt,
        brierScore = score,
    ).also { it.validate() }
}

data class ForecastCalibrationSummary(
    val sampleSize: Int,
    val meanBrierScore: Double?,
    val lowSampleSizeWarning: String?,
)

fun summarizeForecastCalibration(
    forecasts: Iterable<ForecastRecord>,
    minimumReliableSampleSize: Int = 10,
): ForecastCalibrationSummary {
    require(minimumReliableSampleSize > 0)
    val resolved = forecasts.filter { it.status == ForecastStatus.RESOLVED }
    resolved.forEach { it.validate() }

    if (resolved.isEmpty()) {
        return ForecastCalibrationSummary(
            sampleSize = 0,
            meanBrierScore = null,
            lowSampleSizeWarning = "No resolved forecasts available yet.",
        )
    }

    val mean = resolved.map { requireNotNull(it.brierScore) }.average()
    val warning = if (resolved.size < minimumReliableSampleSize) {
        "Low sample size (${resolved.size} resolved forecasts; < $minimumReliableSampleSize). Treat calibration as provisional."
    } else {
        null
    }
    return ForecastCalibrationSummary(
        sampleSize = resolved.size,
        meanBrierScore = mean,
        lowSampleSizeWarning = warning,
    )
}

// ---- Decision Review, Archive & AI Red Team Firewall ----

data class DecisionReviewRecord(
    val reviewId: String,
    val caseId: String,
    val reviewerId: String,
    val priorBelief: List<Double>,
    val evidenceIdsAtDecisionTime: List<String>,
    val decisionSummary: String,
    val actualOutcome: String,
    val retrospectiveNotes: String,
    val reviewedAt: Long,
) {
    fun validateAgainst(case: SignalCaseV2) {
        case.validate()
        require(reviewId.isNotBlank()) { "reviewId is required" }
        require(caseId == case.caseId) { "review caseId must match target case" }
        require(reviewerId.isNotBlank()) { "reviewerId is required" }
        require(decisionSummary.isNotBlank()) { "decisionSummary is required" }
        require(actualOutcome.isNotBlank()) { "actualOutcome is required" }
        require(retrospectiveNotes.isNotBlank()) { "retrospectiveNotes is required" }
        require(reviewedAt > 0L) { "reviewedAt must be positive" }
        require(priorBelief.size == case.hypotheses.size) { "priorBelief length must match case hypotheses" }
        require(priorBelief.all { it.isFinite() && it in 0.0..1.0 }) { "priorBelief values must be finite in [0, 1]" }
        require(abs(priorBelief.sum() - 1.0) <= PROBABILITY_SUM_TOLERANCE) { "priorBelief must sum to 1.0" }
        val knownEvidence = case.evidence.mapTo(HashSet()) { it.evidenceId }
        require(evidenceIdsAtDecisionTime.all { it in knownEvidence }) {
            "decision review references unknown evidence IDs"
        }
    }
}

/**
 * AI Red Team output. Kept strictly separate from EvidenceItem so AI challenges cannot silently
 * enter the Evidence Ledger without explicit human confirmation and source attribution.
 */
data class RedTeamChallenge(
    val challengeId: String,
    val caseId: String,
    val targetHypothesisId: String,
    val contradictoryEvidenceIds: List<String>,
    val untestedAssumptions: List<String>,
    val dependentEvidenceGroups: List<String>,
    val falsifyingCondition: String,
    val biasFlags: List<String>,
    val strongestAlternativeHypothesisId: String,
    val generatedAt: Long,
    val modelVersion: String,
) {
    fun validateAgainst(case: SignalCaseV2) {
        case.validate()
        require(challengeId.isNotBlank()) { "challengeId is required" }
        require(caseId == case.caseId) { "challenge caseId must match target case" }
        require(falsifyingCondition.isNotBlank()) { "falsifyingCondition is required" }
        require(generatedAt > 0L) { "generatedAt must be positive" }
        require(modelVersion.isNotBlank()) { "modelVersion is required" }

        val validHypotheses = case.hypotheses.mapTo(HashSet()) { it.hypothesisId }
        val validEvidence = case.evidence.mapTo(HashSet()) { it.evidenceId }
        require(targetHypothesisId in validHypotheses) { "unknown targetHypothesisId: $targetHypothesisId" }
        require(strongestAlternativeHypothesisId in validHypotheses) {
            "unknown strongestAlternativeHypothesisId: $strongestAlternativeHypothesisId"
        }
        require(strongestAlternativeHypothesisId != targetHypothesisId) {
            "strongest alternative must differ from target hypothesis"
        }
        require(contradictoryEvidenceIds.all { it in validEvidence }) {
            "red-team challenge references unresolvable evidence IDs"
        }
    }

    /** Explicit human promotion gate from an AI suggestion into an attributable EvidenceItem. */
    fun promoteSuggestionToEvidence(
        evidenceId: String,
        observation: String,
        source: String,
        reliability: SourceReliability,
        observedAt: Long,
        confirmedBy: String,
        dependencyGroupId: String? = null,
    ): EvidenceItem = EvidenceItem(
        evidenceId = evidenceId,
        caseId = caseId,
        observation = observation,
        source = source,
        reliability = reliability,
        observedAt = observedAt,
        authorId = confirmedBy,
        provenance = EvidenceProvenance.AI_RED_TEAM_CONFIRMED,
        disclosed = true,
        dependencyGroupId = dependencyGroupId,
        excludeFromNaiveBayes = false,
        likelihoods = null,
        confirmedBy = confirmedBy,
    )
}
