package app.taiga.signal

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SignalRoomV2CoreTest {
    private fun baseCase(evidence: List<EvidenceItem> = emptyList()) = SignalCaseV2(
        caseId = "case-1",
        title = "Server latency spike",
        brief = "API latency doubled after deployment.",
        category = "SYSTEMS",
        origin = CaseOrigin.USER_CREATED,
        status = CaseStatus.ACTIVE,
        createdBy = "ARYK",
        createdAt = 1_000L,
        hypotheses = listOf(
            SignalHypothesisV2("h1", "DB lock contention", "Write lock saturation.", 0.50),
            SignalHypothesisV2("h2", "Cold cache", "Cache eviction post-deploy.", 0.30),
            SignalHypothesisV2("h3", "Upstream ISP routing", "External transit loss.", 0.20),
        ),
        evidence = evidence,
    )

    @Test
    fun achMatrixSurfacesContradictionsAndUnreviewedGaps() {
        val case = baseCase(
            listOf(
                EvidenceItem("e1", "case-1", "DB CPU pinned at 99%", "metrics", SourceReliability.HIGH, 10L, "ARYK", EvidenceProvenance.DIRECT_OBSERVATION),
                EvidenceItem("e2", "case-1", "Cache hit rate unchanged at 96%", "metrics", SourceReliability.HIGH, 20L, "ARYR", EvidenceProvenance.DIRECT_OBSERVATION),
            ),
        )
        val report = evaluateAchMatrix(
            case,
            listOf(
                AchCell("e1", "h1", AchRating.CONSISTENT, "Matches lock spin", "ARYK", 30L),
                AchCell("e1", "h2", AchRating.NEUTRAL, "Could co-occur", "ARYK", 30L),
                AchCell("e1", "h3", AchRating.INCONSISTENT, "Transit issue would not spike DB CPU", "ARYK", 30L),
                AchCell("e2", "h1", AchRating.NEUTRAL, "Independent of DB locks", "ARYK", 31L),
                AchCell("e2", "h2", AchRating.INCONSISTENT, "Directly refutes cold cache", "ARYK", 31L),
            ),
        )

        assertEquals(2, report.disclosedEvidenceCount)
        assertEquals(2, report.totalContradictions)
        assertEquals(1, report.incompleteCellCount) // e2 x h3 intentionally unreviewed
        val h2Eval = report.hypothesisEvaluations.first { it.hypothesisId == "h2" }
        assertEquals(listOf("e2"), h2Eval.contradictingEvidenceIds)
        val h3Eval = report.hypothesisEvaluations.first { it.hypothesisId == "h3" }
        assertEquals(1, h3Eval.unreviewedCount)
    }

    @Test
    fun bayesianTimelinePreservesStepsAndSkipsCorrelatedDoubleCounting() {
        val case = baseCase(
            listOf(
                EvidenceItem(
                    evidenceId = "e1",
                    caseId = "case-1",
                    observation = "Primary monitor alert",
                    source = "monitor-a",
                    reliability = SourceReliability.HIGH,
                    observedAt = 10L,
                    authorId = "ARYK",
                    provenance = EvidenceProvenance.DIRECT_OBSERVATION,
                    dependencyGroupId = "dup-feed",
                    likelihoods = listOf(0.8, 0.2, 0.1),
                ),
                EvidenceItem(
                    evidenceId = "e2",
                    caseId = "case-1",
                    observation = "Mirror of primary monitor alert",
                    source = "monitor-b",
                    reliability = SourceReliability.HIGH,
                    observedAt = 11L,
                    authorId = "ARYK",
                    provenance = EvidenceProvenance.DIRECT_OBSERVATION,
                    dependencyGroupId = "dup-feed",
                    likelihoods = listOf(0.8, 0.2, 0.1),
                ),
            ),
        )

        val timeline = computeBayesianTimeline(case, CorrelatedCluePolicy.FIRST_IN_GROUP_ONLY)
        assertEquals(3, timeline.steps.size) // prior + e1 + skipped e2
        assertTrue(timeline.steps[1].applied)
        assertFalse(timeline.steps[2].applied)
        assertEquals(listOf("e2"), timeline.skippedCorrelatedEvidenceIds)
        assertEquals(timeline.steps[1].posterior, timeline.finalPosterior)
        assertEquals(1.0, timeline.finalPosterior.sum(), 1e-9)
        assertTrue(timeline.assumptionsDisclosed.any { it.contains("Conditional independence") })
    }

    @Test(expected = IllegalArgumentException::class)
    fun bayesianTimelineCanStrictlyRejectCorrelatedClues() {
        val case = baseCase(
            listOf(
                EvidenceItem("e1", "case-1", "Signal A", "s1", SourceReliability.HIGH, 10L, "ARYK", EvidenceProvenance.DIRECT_OBSERVATION, dependencyGroupId = "g1", likelihoods = listOf(0.7, 0.3, 0.2)),
                EvidenceItem("e2", "case-1", "Signal A echo", "s2", SourceReliability.HIGH, 11L, "ARYK", EvidenceProvenance.DIRECT_OBSERVATION, dependencyGroupId = "g1", likelihoods = listOf(0.7, 0.3, 0.2)),
            ),
        )
        computeBayesianTimeline(case, CorrelatedCluePolicy.REJECT_CORRELATED)
    }

    @Test
    fun binaryAndMulticlassBrierScoringMatchSpecFormulas() {
        assertEquals(0.04, binaryBrierScore(0.8, happened = true), 1e-9)
        assertEquals(0.64, binaryBrierScore(0.8, happened = false), 1e-9)
        assertEquals(0.14, multiclassBrierScore(listOf(0.7, 0.2, 0.1), actualOutcomeIndex = 0), 1e-9)
    }

    @Test
    fun frozenForecastResolvesImmutablyAndReportsLowSampleCalibration() {
        val frozen = ForecastRecord(
            forecastId = "f1",
            caseId = "case-1",
            authorId = "ARYK",
            question = "Will latency recover within 30 minutes?",
            outcomes = listOf("Yes", "No"),
            probabilities = listOf(0.8, 0.2),
            resolutionCondition = "p95 < 200ms",
            dueAt = 2_000L,
            submittedAt = 1_000L,
        )
        val resolved = resolveForecast(frozen, actualOutcomeIndex = 0, resolvedAt = 1_500L)
        assertEquals(ForecastStatus.RESOLVED, resolved.status)
        assertEquals(0.04, resolved.brierScore!!, 1e-9)

        val summary = summarizeForecastCalibration(listOf(resolved))
        assertEquals(1, summary.sampleSize)
        assertEquals(0.04, summary.meanBrierScore!!, 1e-9)
        assertNotNull(summary.lowSampleSizeWarning)
    }

    @Test(expected = IllegalArgumentException::class)
    fun resolvedForecastCannotBeResolvedTwice() {
        val frozen = ForecastRecord(
            forecastId = "f1",
            caseId = "case-1",
            authorId = "ARYK",
            question = "Binary test",
            outcomes = listOf("Yes", "No"),
            probabilities = listOf(0.6, 0.4),
            resolutionCondition = "Condition",
            dueAt = 2_000L,
            submittedAt = 1_000L,
        )
        val resolved = resolveForecast(frozen, actualOutcomeIndex = 1, resolvedAt = 1_500L)
        resolveForecast(resolved, actualOutcomeIndex = 0, resolvedAt = 1_600L)
    }

    @Test(expected = IllegalArgumentException::class)
    fun aiConfirmedEvidenceRequiresExplicitConfirmer() {
        EvidenceItem(
            evidenceId = "e-ai",
            caseId = "case-1",
            observation = "Unconfirmed AI suggestion",
            source = "ai-red-team",
            reliability = SourceReliability.UNVERIFIED,
            observedAt = 50L,
            authorId = "red-team",
            provenance = EvidenceProvenance.AI_RED_TEAM_CONFIRMED,
            confirmedBy = null,
        ).validate(hypothesisCount = 3)
    }

    @Test
    fun redTeamChallengeValidatesReferencesAndPromotesOnlyWithUserConfirmation() {
        val e1 = EvidenceItem("e1", "case-1", "Log check", "logs", SourceReliability.HIGH, 10L, "ARYK", EvidenceProvenance.DIRECT_OBSERVATION)
        val case = baseCase(listOf(e1))
        val challenge = RedTeamChallenge(
            challengeId = "rt-1",
            caseId = "case-1",
            targetHypothesisId = "h1",
            contradictoryEvidenceIds = listOf("e1"),
            untestedAssumptions = listOf("Assumes no background migration"),
            dependentEvidenceGroups = emptyList(),
            falsifyingCondition = "Zero lock waits in pg_stat_activity",
            biasFlags = listOf("confirmation_bias"),
            strongestAlternativeHypothesisId = "h2",
            generatedAt = 500L,
            modelVersion = "redteam-v1",
        )
        challenge.validateAgainst(case)

        val promoted = challenge.promoteSuggestionToEvidence(
            evidenceId = "e2",
            observation = "Verified zero lock waits in database dump",
            source = "pg_stat_activity_export",
            reliability = SourceReliability.HIGH,
            observedAt = 600L,
            confirmedBy = "ARYK",
        )
        promoted.validate(hypothesisCount = 3)
        assertEquals("ARYK", promoted.confirmedBy)
        assertEquals(EvidenceProvenance.AI_RED_TEAM_CONFIRMED, promoted.provenance)
    }
}
