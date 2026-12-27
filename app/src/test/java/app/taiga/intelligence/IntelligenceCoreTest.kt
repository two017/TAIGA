package app.taiga.intelligence

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class IntelligenceCoreTest {
    private val members = setOf("ARYK", "ARYR", "NIKK", "AYUR")

    @Test
    fun routesSelectivelyByEventKindWithoutInvokingAllFiveAgents() {
        val trigger = IntelligenceEventTrigger(
            eventId = "ev-101",
            subjectPlayerId = "ARYK",
            matchId = "17000001",
            gameKey = "pool",
            kind = IntelligenceTriggerKind.UNUSUAL_TACTICAL_CHOICE,
            requestedMode = AnalysisMode.LIVE_COMMENTARY,
            streamProvenance = EventStreamProvenance.VERIFIED_LIVE,
            observationCount = 4,
            analysisKey = "frame-3",
        )
        val decision = routeIntelligenceEvent(trigger, members)
        assertEquals(1, decision.jobs.size)
        assertEquals(IntelligenceAgent.STRATEGIST, decision.jobs.single().agent)
        assertEquals(AnalysisMode.LIVE_COMMENTARY, decision.jobs.single().mode)
        assertTrue(decision.skippedReasons.isEmpty())
    }

    @Test
    fun blocksLiveCommentaryForManualOrIncompleteEventLogs() {
        val manualTrigger = IntelligenceEventTrigger(
            eventId = "ev-102",
            subjectPlayerId = "ARYR",
            matchId = "17000002",
            gameKey = "ludo",
            kind = IntelligenceTriggerKind.STATISTICAL_MILESTONE,
            requestedMode = AnalysisMode.LIVE_COMMENTARY,
            streamProvenance = EventStreamProvenance.MANUAL_LOG,
            observationCount = 10,
            analysisKey = "milestone-1",
        )
        val decision = routeIntelligenceEvent(manualTrigger, members)
        assertEquals(1, decision.jobs.size)
        assertEquals(AnalysisMode.HISTORICAL_SUMMARY, decision.jobs.single().mode)
        assertTrue(decision.skippedReasons.any { it.contains("Live commentary blocked") })

        val disputedDecision = routeIntelligenceEvent(
            manualTrigger.copy(streamProvenance = EventStreamProvenance.INCOMPLETE_OR_DISPUTED),
            members,
        )
        assertTrue(disputedDecision.jobs.isEmpty())
    }

    @Test
    fun psychologistRequiresMinimumObservationThreshold() {
        val lowSampleTrigger = IntelligenceEventTrigger(
            eventId = "ev-103",
            subjectPlayerId = "NIKK",
            matchId = "17000003",
            gameKey = "ludo",
            kind = IntelligenceTriggerKind.REPEATED_BEHAVIORAL_PATTERN,
            requestedMode = AnalysisMode.HISTORICAL_SUMMARY,
            streamProvenance = EventStreamProvenance.MANUAL_LOG,
            observationCount = 2,
            analysisKey = "pattern-1",
        )
        val skipped = routeIntelligenceEvent(lowSampleTrigger, members)
        assertTrue(skipped.jobs.isEmpty())
        assertTrue(skipped.skippedReasons.any { it.contains("Psychologist skipped") })

        val sufficient = routeIntelligenceEvent(lowSampleTrigger.copy(observationCount = 6), members)
        assertEquals(1, sufficient.jobs.size)
        assertEquals(IntelligenceAgent.PSYCHOLOGIST, sufficient.jobs.single().agent)
    }

    @Test
    fun deduplicatesDuplicateEventsAndEnforcesRateLimits() {
        val guard = IntelligenceDispatchGuard(
            IntelligenceRoutingPolicy(maxJobsPerMatch = 2, maxJobsPerPlayerWindow = 5),
        )
        val base = IntelligenceEventTrigger(
            eventId = "ev-200",
            subjectPlayerId = "ARYK",
            matchId = "m-1",
            gameKey = "pool",
            kind = IntelligenceTriggerKind.STATISTICAL_MILESTONE,
            requestedMode = AnalysisMode.HISTORICAL_SUMMARY,
            streamProvenance = EventStreamProvenance.MANUAL_LOG,
            observationCount = 5,
            analysisKey = "k1",
        )
        assertEquals(1, routeIntelligenceEvent(base, members, guard = guard).jobs.size)
        // Exact replay must be deduplicated
        assertEquals(0, routeIntelligenceEvent(base, members, guard = guard).jobs.size)
        // Second distinct event on same match succeeds
        assertEquals(1, routeIntelligenceEvent(base.copy(eventId = "ev-201"), members, guard = guard).jobs.size)
        // Third distinct event on same match hits maxJobsPerMatch=2
        val third = routeIntelligenceEvent(base.copy(eventId = "ev-202"), members, guard = guard)
        assertEquals(0, third.jobs.size)
        assertTrue(third.skippedReasons.any { it.contains("Match rate limit") })
    }

    @Test
    fun quarantinesReportWithUnresolvableEvidenceIds() {
        val report = AgentAnalysisReport(
            agent = IntelligenceAgent.STRATEGIST,
            subjectPlayerId = "ARYK",
            matchId = "m-1",
            summary = "Favoured safe captures in late frames.",
            findings = listOf(
                IntelligenceFinding(
                    claim = "Delayed entering home stretch until rival passed.",
                    evidenceIds = listOf("ev-missing"),
                    confidence = 0.78,
                    observationCount = 4,
                ),
            ),
            limitations = emptyList(),
            generatedAt = 1_798_370_000_000L,
            modelVersion = "strategist-v1",
        )
        val result = validateAgentReport(report, validEvidenceIds = setOf("ev-1", "ev-2"), authorizedMembers = members)
        assertFalse(result.accepted)
        assertEquals(ReportValidationStatus.QUARANTINED, result.status)
        assertTrue(result.violations.any { it.contains("ev-missing") })
    }

    @Test
    fun quarantinesPsychologistReportContainingClinicalOrHiddenStateClaims() {
        val report = AgentAnalysisReport(
            agent = IntelligenceAgent.PSYCHOLOGIST,
            subjectPlayerId = "AYUR",
            matchId = "m-2",
            summary = "Player shows signs of anxiety disorder and secretly feared losing.",
            findings = listOf(
                IntelligenceFinding(
                    claim = "Faster shot cadence after trailing by two frames.",
                    evidenceIds = listOf("ev-10"),
                    confidence = 0.65,
                    observationCount = 5,
                ),
            ),
            limitations = listOf("Limited to 5 frames."),
            generatedAt = 1_798_370_000_000L,
            modelVersion = "psychologist-v1",
        )
        val result = validateAgentReport(report, validEvidenceIds = setOf("ev-10"), authorizedMembers = members)
        assertEquals(ReportValidationStatus.QUARANTINED, result.status)
        assertTrue(result.violations.any { it.contains("psychologist scope violation") })
    }

    @Test
    fun acceptsValidEvidenceBackedReportAndRequiresLowSampleDisclosure() {
        val valid = AgentAnalysisReport(
            agent = IntelligenceAgent.STATISTICIAN,
            subjectPlayerId = "ARYK",
            matchId = "m-3",
            summary = "Won 2 of 2 logged Pool frames in the current window.",
            findings = listOf(
                IntelligenceFinding(
                    claim = "Frame win rate is 100% across 2 recorded frames.",
                    evidenceIds = listOf("m-3:f1", "m-3:f2"),
                    confidence = 0.95,
                    observationCount = 2,
                    gameKey = "pool",
                ),
            ),
            limitations = listOf("Small sample size: only 2 frames recorded."),
            generatedAt = 1_798_370_000_000L,
            modelVersion = "statistician-v1",
        )
        assertTrue(validateAgentReport(valid, setOf("m-3:f1", "m-3:f2"), members).accepted)

        // Removing limitations on low-sample finding must quarantine it
        val missingLimitation = valid.copy(limitations = emptyList())
        val check = validateAgentReport(missingLimitation, setOf("m-3:f1", "m-3:f2"), members)
        assertEquals(ReportValidationStatus.QUARANTINED, check.status)
        assertTrue(check.violations.any { it.contains("low sample size") })
    }

    @Test
    fun cacheKeyIsOrderIndependentOverSourceRecordsAndSensitiveToVersions() {
        val k1 = buildIntelligenceCacheKey(
            subjectPlayerId = "ARYK",
            sourceRecordIds = listOf("m-2", "m-1", "m-2"),
            agent = IntelligenceAgent.SCOUT,
            task = "matchup-summary",
            promptVersion = "p1",
            schemaVersion = "s1",
            modelVersion = "m1",
        )
        val k2 = buildIntelligenceCacheKey(
            subjectPlayerId = "ARYK",
            sourceRecordIds = listOf("m-1", "m-2"),
            agent = IntelligenceAgent.SCOUT,
            task = "matchup-summary",
            promptVersion = "p1",
            schemaVersion = "s1",
            modelVersion = "m1",
        )
        val k3 = buildIntelligenceCacheKey(
            subjectPlayerId = "ARYK",
            sourceRecordIds = listOf("m-1", "m-2"),
            agent = IntelligenceAgent.SCOUT,
            task = "matchup-summary",
            promptVersion = "p2",
            schemaVersion = "s1",
            modelVersion = "m1",
        )
        assertEquals(k1, k2)
        assertNotEquals(k1, k3)
    }

    @Test(expected = IllegalArgumentException::class)
    fun dossierRejectsCompositeCrossGameScoreWithoutJustification() {
        PlayerIntelligenceDossier(
            playerId = "ARYK",
            profileVersion = 1,
            generatedAt = 1_000L,
            gameMetrics = listOf(GameSkillSnapshot("ludo", 5, 5, 0.6)),
            evidenceMatchIds = setOf("m-1"),
            forecastIds = emptyList(),
            compositeCrossGameScore = 82.5,
            compositeScoreJustification = null,
        ).validate(members)
    }
}
