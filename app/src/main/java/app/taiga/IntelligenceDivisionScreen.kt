package app.taiga

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.taiga.intelligence.AgentAnalysisReport
import app.taiga.intelligence.AnalysisMode
import app.taiga.intelligence.EventStreamProvenance
import app.taiga.intelligence.IntelligenceAgent
import app.taiga.intelligence.IntelligenceEventTrigger
import app.taiga.intelligence.IntelligenceFinding
import app.taiga.intelligence.IntelligenceTriggerKind
import app.taiga.intelligence.buildIntelligenceCacheKey
import app.taiga.intelligence.routeIntelligenceEvent
import app.taiga.intelligence.validateAgentReport
import kotlin.math.roundToInt

private data class AgentDescriptor(
    val agent: IntelligenceAgent,
    val code: String,
    val title: String,
    val mandate: String,
    val guardrail: String,
    val triggerKind: IntelligenceTriggerKind,
)

private val DIVISION_AGENTS = listOf(
    AgentDescriptor(
        agent = IntelligenceAgent.STRATEGIST,
        code = "01",
        title = "THE STRATEGIST",
        mandate = "Tactical tendencies, recurring decisions, strengths, mistakes and adjustments.",
        guardrail = "Every factual statement cites match/event IDs; never asserts private intent.",
        triggerKind = IntelligenceTriggerKind.UNUSUAL_TACTICAL_CHOICE,
    ),
    AgentDescriptor(
        agent = IntelligenceAgent.STATISTICIAN,
        code = "02",
        title = "THE STATISTICIAN",
        mandate = "Win rates, performance trends, head-to-head comparisons and anomalies.",
        guardrail = "Deterministic code computes every number; AI explains without inventing metrics.",
        triggerKind = IntelligenceTriggerKind.STATISTICAL_MILESTONE,
    ),
    AgentDescriptor(
        agent = IntelligenceAgent.PSYCHOLOGIST,
        code = "03",
        title = "THE PSYCHOLOGIST",
        mandate = "Observable consistency, decision shifts in defined situations, and recovery patterns.",
        guardrail = "Requires >= 5 observations. Strictly zero clinical diagnoses or hidden-mental-state claims.",
        triggerKind = IntelligenceTriggerKind.REPEATED_BEHAVIORAL_PATTERN,
    ),
    AgentDescriptor(
        agent = IntelligenceAgent.SCOUT,
        code = "04",
        title = "THE SCOUT",
        mandate = "Opponent comparisons, game-specific skill gaps, and emerging strengths.",
        guardrail = "Uses only authorised TAIGA records; any speculation is explicitly tagged.",
        triggerKind = IntelligenceTriggerKind.MATCHUP_QUERY,
    ),
    AgentDescriptor(
        agent = IntelligenceAgent.FORECASTER,
        code = "05",
        title = "THE FORECASTER",
        mandate = "Probability projections, uncertainty ranges, and Brier calibration tracking.",
        guardrail = "Forecasts are frozen before outcomes resolve; low sample sizes disclosed.",
        triggerKind = IntelligenceTriggerKind.FORECAST_CHECKPOINT,
    ),
)

@Composable
fun IntelligenceDivisionScreen(
    matches: List<LoggedMatch>,
    me: String?,
    onBack: () -> Unit,
) {
    BackHandler(onBack = onBack)

    var selectedPlayer by remember(me) { mutableStateOf(if (me in ORDER) me!! else ORDER.first()) }
    var selectedAgent by remember { mutableStateOf(IntelligenceAgent.STATISTICIAN) }

    val memberReport = remember(selectedPlayer, matches) { analyzeMember(selectedPlayer, matches) }
    val playerMatchIds = remember(selectedPlayer, matches) {
        matches.filter { m ->
            selectedPlayer in m.scores.keys || selectedPlayer in m.order || m.winner.contains(selectedPlayer)
        }.map { "${it.game}:${it.id}" }.distinct()
    }

    val descriptor = DIVISION_AGENTS.first { it.agent == selectedAgent }
    val routingPreview = remember(selectedPlayer, selectedAgent, memberReport.appearances, playerMatchIds) {
        routeIntelligenceEvent(
            trigger = IntelligenceEventTrigger(
                eventId = playerMatchIds.firstOrNull() ?: "history-snapshot",
                subjectPlayerId = selectedPlayer,
                matchId = playerMatchIds.firstOrNull(),
                gameKey = memberReport.strongestGame?.gameKey ?: "ludo",
                kind = descriptor.triggerKind,
                requestedMode = AnalysisMode.LIVE_COMMENTARY,
                streamProvenance = EventStreamProvenance.MANUAL_LOG,
                observationCount = memberReport.appearances,
                analysisKey = "dossier-${selectedAgent.wireName}",
            ),
            authorizedMembers = ORDER.toSet(),
        )
    }

    val deterministicBrief = remember(selectedPlayer, selectedAgent, memberReport, playerMatchIds) {
        val evidence = playerMatchIds.take(5)
        if (evidence.isEmpty()) null
        else {
            val ratePct = memberReport.resultRate?.let { "${(it * 100f).roundToInt()}%" } ?: "N/A"
            val best = memberReport.strongestGame
            val weakest = memberReport.games.filter { it.decisiveResults >= 2 && it.resultRate != null }
                .minByOrNull { it.resultRate ?: 1f }

            val claim = when (selectedAgent) {
                IntelligenceAgent.STATISTICIAN ->
                    "$selectedPlayer holds a $ratePct normalized result rate across ${memberReport.decisiveResults} decisive results (${memberReport.wins}W-${memberReport.draws}D-${memberReport.losses}L)."
                IntelligenceAgent.STRATEGIST ->
                    if (best != null) "Strongest recorded efficiency appears in ${best.gameName} (${((best.resultRate ?: 0f) * 100f).roundToInt()}% over ${best.decisiveResults} results)."
                    else "Insufficient decisive match volume (${memberReport.decisiveResults}) to isolate a dominant discipline yet."
                IntelligenceAgent.PSYCHOLOGIST ->
                    "Observed recent dated form trace spans ${memberReport.recentDatedForm.size} decisive dated records; pattern inference remains strictly bounded to logged outcomes."
                IntelligenceAgent.SCOUT ->
                    if (best != null && weakest != null && best.gameKey != weakest.gameKey)
                        "Recorded gap between strongest discipline (${best.gameName}) and weakest (${weakest.gameName}, ${((weakest.resultRate ?: 0f) * 100f).roundToInt()}%)."
                    else "Cross-game comparison requires >= 2 decisive results in at least two distinct games."
                IntelligenceAgent.FORECASTER ->
                    "Baseline empirical win-equivalent rate is $ratePct across ${memberReport.decisiveResults} results; treat projections as high-uncertainty until sample size grows."
            }

            val report = AgentAnalysisReport(
                agent = selectedAgent,
                subjectPlayerId = selectedPlayer,
                matchId = evidence.first(),
                summary = claim,
                findings = listOf(
                    IntelligenceFinding(
                        claim = claim,
                        evidenceIds = evidence,
                        confidence = if (memberReport.decisiveResults >= 10) 0.78 else 0.45,
                        observationCount = memberReport.appearances.coerceAtLeast(1),
                        gameKey = best?.gameKey,
                    ),
                ),
                limitations = buildList {
                    add("Deterministic local brief only — server-mediated LLM analyst pipeline not yet deployed.")
                    if (memberReport.appearances < 5) add("Low sample size (${memberReport.appearances} appearances).")
                },
                generatedAt = 1L,
                modelVersion = "deterministic-stats-v1",
            )
            val validation = validateAgentReport(report, evidence.toSet(), ORDER.toSet())
            val cacheKey = buildIntelligenceCacheKey(
                subjectPlayerId = selectedPlayer,
                sourceRecordIds = evidence,
                agent = selectedAgent,
                task = "dossier-brief",
                promptVersion = "v1",
                schemaVersion = "v1",
                modelVersion = "deterministic-stats-v1",
            )
            Triple(report, validation, cacheKey)
        }
    }

    val bg = SheetBg
    val ink = SheetInk
    val hair = ink.copy(alpha = 0.20f)

    Box(Modifier.fillMaxSize().background(bg)) {
        Column(
            Modifier.fillMaxSize().statusBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 18.dp, vertical = 20.dp)
                .padding(bottom = 110.dp),
        ) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                BasicText("TAIGA  /  INTELLIGENCE DIVISION", style = geo(700, 9.sp, Orange, tracking = 1.5.sp))
                BasicText(
                    "← CLOSE",
                    Modifier.press("intel-back") { onBack() }.padding(horizontal = 6.dp, vertical = 4.dp),
                    style = geo(700, 9.sp, ink.copy(alpha = 0.72f), tracking = 1.sp),
                )
            }

            Spacer(Modifier.height(16.dp))
            BasicText("FIVE-AGENT", style = sans(900, 42.sp, ink, tracking = (-2.2).sp, line = 40.sp))
            BasicText("INTELLIGENCE", style = sans(900, 39.sp, ink, tracking = (-2.0).sp, line = 37.sp))
            Spacer(Modifier.height(8.dp))
            BasicText(
                "Shared deterministic stats infrastructure + five selective analysts. Zero API keys in the APK; every claim must resolve to TAIGA match evidence.",
                style = sans(400, 12.sp, ink.copy(alpha = 0.72f), line = 18.sp),
            )

            Spacer(Modifier.height(16.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                ORDER.forEach { p ->
                    val active = p == selectedPlayer
                    Box(
                        Modifier.weight(1f)
                            .clip(RoundedCornerShape(8.dp))
                            .background(if (active) Orange else ink.copy(alpha = 0.045f))
                            .border(1.dp, if (active) Orange else hair, RoundedCornerShape(8.dp))
                            .press("intel-player-$p") { selectedPlayer = p }
                            .padding(vertical = 9.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        BasicText(p, style = geo(700, 9.sp, if (active) OnAccent else ink, tracking = 0.8.sp))
                    }
                }
            }

            Spacer(Modifier.height(16.dp))
            BasicText("SELECT SPECIALIZED ANALYST", style = geo(700, 8.sp, ink.copy(alpha = 0.6f), tracking = 1.1.sp))
            Spacer(Modifier.height(8.dp))
            DIVISION_AGENTS.forEach { item ->
                val active = item.agent == selectedAgent
                Column(
                    Modifier.fillMaxWidth()
                        .padding(vertical = 4.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(if (active) Orange.copy(alpha = 0.13f) else ink.copy(alpha = 0.03f))
                        .border(1.dp, if (active) Orange else hair, RoundedCornerShape(10.dp))
                        .press("intel-agent-${item.agent.wireName}") { selectedAgent = item.agent }
                        .padding(12.dp),
                ) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        BasicText("${item.code}  ·  ${item.title}", style = geo(700, 9.sp, if (active) Orange else ink, tracking = 1.sp))
                        BasicText(
                            if (active) "ACTIVE" else "SELECT",
                            style = geo(700, 8.sp, if (active) Orange else ink.copy(alpha = 0.45f), tracking = 0.8.sp),
                        )
                    }
                    Spacer(Modifier.height(4.dp))
                    BasicText(item.mandate, style = sans(400, 12.sp, ink.copy(alpha = 0.80f), line = 17.sp))
                    if (active) {
                        Spacer(Modifier.height(4.dp))
                        BasicText("Guardrail: ${item.guardrail}", style = sans(500, 11.sp, Orange, line = 15.sp))
                    }
                }
            }

            Spacer(Modifier.height(16.dp))
            Column(Modifier.fillMaxWidth().border(1.dp, hair, RoundedCornerShape(12.dp)).padding(14.dp)) {
                BasicText("SELECTIVE ROUTER & CONTRACT CHECK", style = geo(700, 9.sp, Orange, tracking = 1.1.sp))
                Spacer(Modifier.height(8.dp))
                val job = routingPreview.jobs.firstOrNull()
                BasicText(
                    if (job != null) "Routed: ${job.agent.wireName.uppercase()} (${job.mode.name})"
                    else "Not Dispatched (Blocked by Policy Gate)",
                    style = sans(800, 15.sp, ink),
                )
                routingPreview.skippedReasons.forEach { reason ->
                    Spacer(Modifier.height(4.dp))
                    BasicText("• $reason", style = sans(400, 11.sp, ink.copy(alpha = 0.72f), line = 16.sp))
                }
                Spacer(Modifier.height(10.dp))
                if (deterministicBrief != null) {
                    val (report, validation, cacheKey) = deterministicBrief
                    BasicText("EVIDENCE-BACKED BRIEF (${validation.status.name})", style = geo(700, 8.sp, Orange, tracking = 1.sp))
                    Spacer(Modifier.height(4.dp))
                    BasicText(report.summary, style = sans(500, 13.sp, ink, line = 19.sp))
                    Spacer(Modifier.height(6.dp))
                    BasicText(
                        "Evidence IDs: ${report.findings.first().evidenceIds.joinToString(", ")}",
                        style = geo(600, 8.sp, ink.copy(alpha = 0.6f), tracking = 0.4.sp),
                    )
                    BasicText(
                        "Cache SHA-256: ${cacheKey.take(16)}…",
                        style = geo(600, 8.sp, ink.copy(alpha = 0.5f), tracking = 0.4.sp),
                    )
                    report.limitations.forEach { lim ->
                        Spacer(Modifier.height(3.dp))
                        BasicText("Limitation: $lim", style = sans(400, 11.sp, ink.copy(alpha = 0.6f), line = 15.sp))
                    }
                } else {
                    BasicText(
                        "No attributed match evidence for $selectedPlayer yet. Log and verify matches to populate this analyst brief.",
                        style = sans(400, 12.sp, ink.copy(alpha = 0.65f), line = 17.sp),
                    )
                }
            }

            Spacer(Modifier.height(18.dp))
            BasicText("DETERMINISTIC PLAYER DOSSIER  /  $selectedPlayer", style = geo(700, 9.sp, Orange, tracking = 1.1.sp))
            Spacer(Modifier.height(8.dp))
            Box(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Black).padding(vertical = 14.dp)) {
                MemberIntelligencePanel(memberReport)
            }
        }
    }
}
