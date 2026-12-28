package app.taiga

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.taiga.signal.AchCell
import app.taiga.signal.AchRating
import app.taiga.signal.CaseOrigin
import app.taiga.signal.CaseStatus
import app.taiga.signal.CorrelatedCluePolicy
import app.taiga.signal.DecisionReviewRecord
import app.taiga.signal.EvidenceItem
import app.taiga.signal.EvidenceProvenance
import app.taiga.signal.ForecastRecord
import app.taiga.signal.ForecastStatus
import app.taiga.signal.RedTeamChallenge
import app.taiga.signal.SignalCaseV2
import app.taiga.signal.SignalHypothesisV2
import app.taiga.signal.SourceReliability
import app.taiga.signal.computeBayesianTimeline
import app.taiga.signal.evaluateAchMatrix
import app.taiga.signal.resolveForecast
import app.taiga.signal.summarizeForecastCalibration
import java.util.Locale
import kotlin.math.roundToInt

private fun sampleSignalRoomV2Case(author: String): SignalCaseV2 = SignalCaseV2(
    caseId = "erebus-lab-01",
    title = "Late-Session Form Drop",
    brief = "Across three consecutive evenings, match win efficiency fell sharply after 23:00 while unforced errors doubled. Three hypotheses compete.",
    category = "DECISION LAB 2.0",
    origin = CaseOrigin.USER_CREATED,
    status = CaseStatus.ACTIVE,
    createdBy = author,
    createdAt = 1_798_370_000_000L,
    hypotheses = listOf(
        SignalHypothesisV2("h1", "Fatigue decay", "Late-hour focus drop drives rushed turns.", 0.45),
        SignalHypothesisV2("h2", "Opponent adaptation", "Opponents adjusted opening lines against predictable patterns.", 0.35),
        SignalHypothesisV2("h3", "Variance streak", "Normal short-sample variance across few frames.", 0.20),
    ),
    evidence = listOf(
        EvidenceItem(
            evidenceId = "e1",
            caseId = "erebus-lab-01",
            observation = "Average turn duration dropped 38% after 23:00 across 6 logged frames.",
            source = "TAIGA match timestamps",
            reliability = SourceReliability.HIGH,
            observedAt = 1_798_370_001_000L,
            authorId = author,
            provenance = EvidenceProvenance.TAIGA_RECORD,
            dependencyGroupId = "clock-signal",
            likelihoods = listOf(0.82, 0.30, 0.25),
        ),
        EvidenceItem(
            evidenceId = "e2",
            caseId = "erebus-lab-01",
            observation = "Mirror log from second phone shows identical faster turn cadence after 23:00.",
            source = "Secondary session export (correlated with e1)",
            reliability = SourceReliability.HIGH,
            observedAt = 1_798_370_002_000L,
            authorId = author,
            provenance = EvidenceProvenance.TAIGA_RECORD,
            dependencyGroupId = "clock-signal",
            likelihoods = listOf(0.82, 0.30, 0.25),
        ),
        EvidenceItem(
            evidenceId = "e3",
            caseId = "erebus-lab-01",
            observation = "Early-evening matches against the same opponent still produced a 67% win rate.",
            source = "TAIGA head-to-head archive",
            reliability = SourceReliability.MEDIUM,
            observedAt = 1_798_370_003_000L,
            authorId = author,
            provenance = EvidenceProvenance.TAIGA_RECORD,
            likelihoods = listOf(0.75, 0.18, 0.55),
        ),
    ),
)

private fun nextAchRating(current: AchRating): AchRating = when (current) {
    AchRating.CONSISTENT -> AchRating.INCONSISTENT
    AchRating.INCONSISTENT -> AchRating.NEUTRAL
    AchRating.NEUTRAL -> AchRating.NOT_APPLICABLE
    AchRating.NOT_APPLICABLE -> AchRating.CONSISTENT
}

@Composable
fun SignalRoomV2Panel(me: String?) {
    val actor = if (me in ORDER) me!! else "ARYK"
    val baseCase = remember(actor) { sampleSignalRoomV2Case(actor) }

    var activeModule by remember { mutableIntStateOf(0) } // 0=ACH, 1=BAYES, 2=FORECAST, 3=RED TEAM
    var promotedEvidence by remember { mutableStateOf<EvidenceItem?>(null) }

    val activeCase = remember(baseCase, promotedEvidence) {
        if (promotedEvidence == null) baseCase
        else baseCase.copy(evidence = baseCase.evidence + promotedEvidence!!)
    }

    var achRatings by remember {
        mutableStateOf(
            mapOf(
                ("e1" to "h1") to AchRating.CONSISTENT,
                ("e1" to "h2") to AchRating.NEUTRAL,
                ("e1" to "h3") to AchRating.INCONSISTENT,
                ("e2" to "h1") to AchRating.CONSISTENT,
                ("e2" to "h2") to AchRating.NEUTRAL,
                ("e2" to "h3") to AchRating.INCONSISTENT,
                ("e3" to "h1") to AchRating.CONSISTENT,
                ("e3" to "h2") to AchRating.INCONSISTENT,
                ("e3" to "h3") to AchRating.NEUTRAL,
            ),
        )
    }

    var forecasts by remember { mutableStateOf<List<ForecastRecord>>(emptyList()) }
    var draftProb by remember { mutableFloatStateOf(0.70f) }

    val achCells = remember(achRatings, activeCase, actor) {
        achRatings.entries.mapNotNull { (pair, rating) ->
            if (activeCase.evidence.none { it.evidenceId == pair.first }) null
            else AchCell(
                evidenceId = pair.first,
                hypothesisId = pair.second,
                rating = rating,
                rationale = "Analyst ACH evaluation (${rating.name})",
                reviewerId = actor,
                reviewedAt = 1_798_370_010_000L,
            )
        }
    }
    val achReport = remember(activeCase, achCells) { evaluateAchMatrix(activeCase, achCells) }
    val timeline = remember(activeCase) { computeBayesianTimeline(activeCase, CorrelatedCluePolicy.FIRST_IN_GROUP_ONLY) }
    val calibration = remember(forecasts) { summarizeForecastCalibration(forecasts) }

    val redTeam = remember(activeCase) {
        RedTeamChallenge(
            challengeId = "rt-01",
            caseId = activeCase.caseId,
            targetHypothesisId = "h1",
            contradictoryEvidenceIds = listOf("e3"),
            untestedAssumptions = listOf(
                "Assumes faster turn cadence caused lower accuracy rather than trailing score pressure.",
                "Treats e1 and e2 as separate logs when both measure the same clock-signal group.",
            ),
            dependentEvidenceGroups = listOf("clock-signal"),
            falsifyingCondition = "Win rate remains below 40% even in rested daytime sessions against the same rival.",
            biasFlags = listOf("confirmation_bias", "small_sample_overconfidence"),
            strongestAlternativeHypothesisId = "h2",
            generatedAt = 1_798_370_020_000L,
            modelVersion = "redteam-contract-v1",
        ).also { it.validateAgainst(activeCase) }
    }

    val decisionReview = remember(activeCase, actor) {
        DecisionReviewRecord(
            reviewId = "rev-01",
            caseId = activeCase.caseId,
            reviewerId = actor,
            priorBelief = listOf(0.45, 0.35, 0.20),
            evidenceIdsAtDecisionTime = listOf("e1", "e3"),
            decisionSummary = "Cap competitive sessions before 23:00 and re-measure next 5 matches.",
            actualOutcome = "Pending next 5 verified matches.",
            retrospectiveNotes = "Logged prior belief + evidence set before outcome resolution to prevent hindsight bias.",
            reviewedAt = 1_798_370_030_000L,
        ).also { it.validateAgainst(activeCase) }
    }

    val ink = SheetInk
    val hair = ink.copy(alpha = 0.20f)

    Column(Modifier.fillMaxWidth()) {
        BasicText("CASE  /  ${activeCase.category}", style = geo(700, 9.sp, Orange, tracking = 1.3.sp))
        Spacer(Modifier.height(6.dp))
        BasicText(activeCase.title, style = sans(900, 27.sp, ink, tracking = (-1.0).sp, line = 29.sp))
        Spacer(Modifier.height(6.dp))
        BasicText(activeCase.brief, style = sans(400, 12.sp, ink.copy(alpha = 0.76f), line = 18.sp))

        Spacer(Modifier.height(16.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
            listOf("ACH", "BAYES", "FORECAST", "RED TEAM").forEachIndexed { idx, label ->
                val active = activeModule == idx
                Box(
                    Modifier.weight(1f)
                        .clip(RoundedCornerShape(8.dp))
                        .background(if (active) Orange else ink.copy(alpha = 0.045f))
                        .border(1.dp, if (active) Orange else hair, RoundedCornerShape(8.dp))
                        .press("sr2-mod-$idx") { activeModule = idx }
                        .padding(vertical = 9.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    BasicText(label, style = geo(700, 8.sp, if (active) OnAccent else ink, tracking = 0.6.sp))
                }
            }
        }

        Spacer(Modifier.height(16.dp))

        ErebusAnimatedSection(targetState = activeModule, label = "sr2-module") { currentModule ->
        when (currentModule) {
            0 -> {
                Column(Modifier.fillMaxWidth().border(1.dp, hair, RoundedCornerShape(12.dp)).padding(14.dp)) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        BasicText("ANALYSIS OF COMPETING HYPOTHESES", style = geo(700, 8.5.sp, Orange, tracking = 1.sp))
                        BasicText("${achReport.totalContradictions} CONTRADICTIONS", style = geo(700, 8.sp, ink, tracking = 0.6.sp))
                    }
                    Spacer(Modifier.height(6.dp))
                    BasicText(
                        "Tap any cell to cycle CONSISTENT (C) → INCONSISTENT (I) → NEUTRAL (N) → N/A. Contradictions eliminate weak hypotheses.",
                        style = sans(400, 11.sp, ink.copy(alpha = 0.66f), line = 16.sp),
                    )
                    Spacer(Modifier.height(12.dp))

                    achReport.hypothesisEvaluations.forEach { eval ->
                        Row(Modifier.fillMaxWidth().padding(vertical = 3.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                            BasicText(eval.hypothesisName, Modifier.weight(1f), style = sans(700, 12.sp, ink))
                            BasicText(
                                "I:${eval.inconsistentCount} · C:${eval.consistentCount} · N:${eval.neutralCount}",
                                style = geo(700, 8.5.sp, if (eval.inconsistentCount > 0) Orange else ink.copy(alpha = 0.7f), tracking = 0.5.sp),
                            )
                        }
                    }

                    Spacer(Modifier.height(12.dp))
                    activeCase.evidence.forEach { ev ->
                        Column(
                            Modifier.fillMaxWidth()
                                .padding(vertical = 5.dp)
                                .border(1.dp, hair, RoundedCornerShape(9.dp))
                                .padding(10.dp),
                        ) {
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                BasicText("${ev.evidenceId.uppercase()} · ${ev.reliability.name} RELIABILITY", style = geo(700, 7.5.sp, Orange, tracking = 0.8.sp))
                                if (ev.dependencyGroupId != null) {
                                    BasicText("GROUP: ${ev.dependencyGroupId}", style = geo(600, 7.sp, ink.copy(alpha = 0.55f)))
                                }
                            }
                            Spacer(Modifier.height(4.dp))
                            BasicText(ev.observation, style = sans(400, 11.sp, ink.copy(alpha = 0.85f), line = 16.sp))
                            Spacer(Modifier.height(8.dp))
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                activeCase.hypotheses.forEach { h ->
                                    val rating = achRatings[ev.evidenceId to h.hypothesisId] ?: AchRating.NEUTRAL
                                    val code = when (rating) {
                                        AchRating.CONSISTENT -> "C"
                                        AchRating.INCONSISTENT -> "I"
                                        AchRating.NEUTRAL -> "N"
                                        AchRating.NOT_APPLICABLE -> "—"
                                    }
                                    val highlight = rating == AchRating.INCONSISTENT
                                    Box(
                                        Modifier.weight(1f)
                                            .clip(RoundedCornerShape(6.dp))
                                            .background(rememberErebusColor(if (highlight) Orange else ink.copy(alpha = 0.06f), "ach-c-${ev.evidenceId}-${h.hypothesisId}"))
                                            .press("ach-${ev.evidenceId}-${h.hypothesisId}") {
                                                achRatings = achRatings + ((ev.evidenceId to h.hypothesisId) to nextAchRating(rating))
                                            }
                                            .padding(vertical = 6.dp),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        BasicText(
                                            "${h.hypothesisId.uppercase()}: $code",
                                            style = geo(700, 8.sp, if (highlight) OnAccent else ink, tracking = 0.5.sp),
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            1 -> {
                Column(Modifier.fillMaxWidth().border(1.dp, hair, RoundedCornerShape(12.dp)).padding(14.dp)) {
                    BasicText("BAYESIAN TIMELINE  /  CORRELATION GUARD", style = geo(700, 8.5.sp, Orange, tracking = 1.sp))
                    Spacer(Modifier.height(10.dp))
                    activeCase.hypotheses.forEachIndexed { idx, h ->
                        val p = timeline.finalPosterior[idx]
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            BasicText(h.name.uppercase(), style = geo(700, 8.5.sp, ink, tracking = 0.4.sp))
                            BasicText("${(p * 100.0).roundToInt()}%", style = sansNum(800, 16.sp, Orange))
                        }
                        Spacer(Modifier.height(3.dp))
                        ErebusAnimatedBar(fraction = p.toFloat(), fillColor = Orange, trackColor = ink.copy(alpha = 0.08f), height = 6.dp, label = "sr2-p-$idx")
                        Spacer(Modifier.height(8.dp))
                    }

                    Spacer(Modifier.height(8.dp))
                    BasicText("STEP-BY-STEP UPDATE TRACE", style = geo(700, 8.sp, ink.copy(alpha = 0.65f), tracking = 0.9.sp))
                    Spacer(Modifier.height(6.dp))
                    timeline.steps.forEach { step ->
                        val label = step.evidenceId?.uppercase() ?: "PRIOR"
                        val pcts = step.posterior.joinToString(" / ") { "${(it * 100.0).roundToInt()}%" }
                        Column(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                BasicText(
                                    "$label  ·  ${if (step.applied) "APPLIED" else "SKIPPED"}",
                                    style = geo(700, 8.sp, if (step.applied) ink else Orange, tracking = 0.6.sp),
                                )
                                BasicText(pcts, style = geo(600, 8.sp, ink.copy(alpha = 0.72f)))
                            }
                            step.skippedReason?.let { reason ->
                                BasicText(reason, style = sans(400, 10.sp, Orange, line = 14.sp))
                            }
                        }
                    }

                    Spacer(Modifier.height(10.dp))
                    timeline.assumptionsDisclosed.forEach { note ->
                        BasicText("• $note", style = sans(400, 10.sp, ink.copy(alpha = 0.6f), line = 14.sp))
                    }
                }
            }

            2 -> {
                Column(Modifier.fillMaxWidth().border(1.dp, hair, RoundedCornerShape(12.dp)).padding(14.dp)) {
                    BasicText("FORECASTING LAB  /  FROZEN BRIER TRACKING", style = geo(700, 8.5.sp, Orange, tracking = 1.sp))
                    Spacer(Modifier.height(8.dp))
                    BasicText(
                        "Question: Will Fatigue Decay remain the top explanation after the next 5 verified matches?",
                        style = sans(600, 13.sp, ink, line = 18.sp),
                    )
                    Spacer(Modifier.height(10.dp))
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                        BasicText("PROBABILITY (YES)", style = geo(700, 8.sp, ink.copy(alpha = 0.7f), tracking = 0.8.sp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                            BasicText(
                                "−",
                                Modifier.border(1.dp, hair, RoundedCornerShape(6.dp))
                                    .press("fc-down") { draftProb = (draftProb - 0.05f).coerceAtLeast(0.05f) }
                                    .padding(horizontal = 14.dp, vertical = 6.dp),
                                style = sans(700, 16.sp, ink),
                            )
                            BasicText("${(draftProb * 100f).roundToInt()}%", style = sansNum(800, 22.sp, Orange))
                            BasicText(
                                "+",
                                Modifier.border(1.dp, hair, RoundedCornerShape(6.dp))
                                    .press("fc-up") { draftProb = (draftProb + 0.05f).coerceAtMost(0.95f) }
                                    .padding(horizontal = 14.dp, vertical = 6.dp),
                                style = sans(700, 16.sp, ink),
                            )
                        }
                    }
                    Spacer(Modifier.height(10.dp))
                    Box(
                        Modifier.fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .background(Orange)
                            .press("fc-freeze") {
                                val p = draftProb.toDouble()
                                val now = System.currentTimeMillis()
                                val rec = ForecastRecord(
                                    forecastId = "fc-${forecasts.size + 1}",
                                    caseId = activeCase.caseId,
                                    authorId = actor,
                                    question = "Fatigue Decay confirmed over next 5 matches?",
                                    outcomes = listOf("Yes", "No"),
                                    probabilities = listOf(p, 1.0 - p),
                                    resolutionCondition = "Post-23:00 win rate stays >= 20pp below daytime rate",
                                    dueAt = now + 86_400_000L,
                                    submittedAt = now,
                                ).also { it.validate() }
                                forecasts = listOf(rec) + forecasts
                            }
                            .padding(vertical = 12.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        BasicText("FREEZE IMMUTABLE FORECAST  →", style = geo(700, 9.sp, OnAccent, tracking = 1.sp))
                    }

                    Spacer(Modifier.height(14.dp))
                    BasicText(
                        "CALIBRATION: ${calibration.sampleSize} RESOLVED  ·  MEAN BRIER: ${calibration.meanBrierScore?.let { String.format(Locale.US, "%.3f", it) } ?: "—"}",
                        style = geo(700, 8.sp, ink, tracking = 0.7.sp),
                    )
                    calibration.lowSampleSizeWarning?.let { warn ->
                        Spacer(Modifier.height(3.dp))
                        BasicText(warn, style = sans(400, 10.sp, ink.copy(alpha = 0.6f), line = 14.sp))
                    }

                    Spacer(Modifier.height(10.dp))
                    forecasts.forEach { fc ->
                        Column(Modifier.fillMaxWidth().padding(vertical = 4.dp).border(1.dp, hair, RoundedCornerShape(8.dp)).padding(10.dp)) {
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                BasicText("${fc.forecastId.uppercase()} · ${fc.status.name}", style = geo(700, 8.sp, Orange, tracking = 0.8.sp))
                                BasicText("YES ${(fc.probabilities[0] * 100.0).roundToInt()}%", style = geo(700, 8.sp, ink))
                            }
                            if (fc.status == ForecastStatus.FROZEN) {
                                Spacer(Modifier.height(6.dp))
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    BasicText(
                                        "RESOLVE: YES",
                                        Modifier.border(1.dp, Orange, RoundedCornerShape(6.dp))
                                            .press("res-y-${fc.forecastId}") {
                                                val updated = resolveForecast(fc, actualOutcomeIndex = 0, resolvedAt = fc.submittedAt + 1000L)
                                                forecasts = forecasts.map { if (it.forecastId == fc.forecastId) updated else it }
                                            }
                                            .padding(horizontal = 10.dp, vertical = 5.dp),
                                        style = geo(700, 7.5.sp, Orange),
                                    )
                                    BasicText(
                                        "RESOLVE: NO",
                                        Modifier.border(1.dp, hair, RoundedCornerShape(6.dp))
                                            .press("res-n-${fc.forecastId}") {
                                                val updated = resolveForecast(fc, actualOutcomeIndex = 1, resolvedAt = fc.submittedAt + 1000L)
                                                forecasts = forecasts.map { if (it.forecastId == fc.forecastId) updated else it }
                                            }
                                            .padding(horizontal = 10.dp, vertical = 5.dp),
                                        style = geo(700, 7.5.sp, ink),
                                    )
                                }
                            } else if (fc.brierScore != null) {
                                Spacer(Modifier.height(4.dp))
                                BasicText(
                                    "Outcome: ${fc.outcomes[fc.resolvedOutcomeIndex!!]} · Brier Loss: ${String.format(Locale.US, "%.3f", fc.brierScore)}",
                                    style = sans(600, 11.sp, ink),
                                )
                            }
                        }
                    }
                }
            }

            3 -> {
                Column(Modifier.fillMaxWidth().border(1.dp, hair, RoundedCornerShape(12.dp)).padding(14.dp)) {
                    BasicText("AI RED TEAM  /  PROVENANCE FIREWALL", style = geo(700, 8.5.sp, Orange, tracking = 1.sp))
                    Spacer(Modifier.height(8.dp))
                    BasicText("Falsifying condition: ${redTeam.falsifyingCondition}", style = sans(600, 12.sp, ink, line = 17.sp))
                    Spacer(Modifier.height(8.dp))
                    BasicText("UNTESTED ASSUMPTIONS", style = geo(700, 7.5.sp, ink.copy(alpha = 0.65f), tracking = 0.8.sp))
                    redTeam.untestedAssumptions.forEach { a ->
                        BasicText("• $a", style = sans(400, 11.sp, ink.copy(alpha = 0.78f), line = 16.sp))
                    }
                    Spacer(Modifier.height(8.dp))
                    BasicText("BIAS FLAGS: ${redTeam.biasFlags.joinToString(", ")}", style = geo(700, 7.5.sp, Orange, tracking = 0.6.sp))
                    Spacer(Modifier.height(10.dp))
                    if (promotedEvidence == null) {
                        Box(
                            Modifier.fillMaxWidth()
                                .clip(RoundedCornerShape(8.dp))
                                .background(ink)
                                .press("rt-promote") {
                                    promotedEvidence = redTeam.promoteSuggestionToEvidence(
                                        evidenceId = "e4",
                                        observation = "Confirmed by $actor: daytime control check added to evidence ledger.",
                                        source = "Manual control audit by $actor",
                                        reliability = SourceReliability.MEDIUM,
                                        observedAt = System.currentTimeMillis(),
                                        confirmedBy = actor,
                                    ).also { it.validate(activeCase.hypotheses.size) }
                                }
                                .padding(vertical = 11.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            BasicText("CONFIRM & PROMOTE SUGGESTION TO LEDGER  →", style = geo(700, 8.sp, SheetBg, tracking = 0.8.sp))
                        }
                    } else {
                        BasicText(
                            "✓ Promoted as E4 with explicit confirmer=${promotedEvidence!!.confirmedBy} (${promotedEvidence!!.provenance.name}).",
                            style = sans(600, 11.sp, Orange, line = 16.sp),
                        )
                    }

                    Spacer(Modifier.height(14.dp))
                    Box(Modifier.fillMaxWidth().height(1.dp).background(hair))
                    Spacer(Modifier.height(12.dp))
                    BasicText("DECISION REVIEW & ARCHIVE", style = geo(700, 8.5.sp, ink, tracking = 1.sp))
                    Spacer(Modifier.height(6.dp))
                    BasicText("Decision: ${decisionReview.decisionSummary}", style = sans(500, 12.sp, ink, line = 17.sp))
                    BasicText("Note: ${decisionReview.retrospectiveNotes}", style = sans(400, 11.sp, ink.copy(alpha = 0.68f), line = 16.sp))
                }
            }
        }
        }
    }
}
