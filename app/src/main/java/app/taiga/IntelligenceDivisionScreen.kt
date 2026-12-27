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
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.taiga.intelligence.AnalysisMode
import app.taiga.intelligence.EventStreamProvenance
import app.taiga.intelligence.IntelligenceAgent
import app.taiga.intelligence.IntelligenceEventTrigger
import app.taiga.intelligence.IntelligenceTriggerKind
import app.taiga.intelligence.generateDeterministicAgentBrief
import app.taiga.intelligence.routeIntelligenceEvent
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
        mandate = "Tactical tendencies, discipline dominance, Ludo/Pool efficiency, and target adjustments.",
        guardrail = "Every statement cites TAIGA match IDs; never asserts private intent.",
        triggerKind = IntelligenceTriggerKind.UNUSUAL_TACTICAL_CHOICE,
    ),
    AgentDescriptor(
        agent = IntelligenceAgent.STATISTICIAN,
        code = "02",
        title = "THE STATISTICIAN",
        mandate = "Win rates, streaks, title counts, anomalies, and sample-size verification.",
        guardrail = "Deterministic code computes every number; AI explains without inventing metrics.",
        triggerKind = IntelligenceTriggerKind.STATISTICAL_MILESTONE,
    ),
    AgentDescriptor(
        agent = IntelligenceAgent.PSYCHOLOGIST,
        code = "03",
        title = "THE PSYCHOLOGIST",
        mandate = "Observable post-loss bounce-back rate and early-vs-late form stability.",
        guardrail = "Strictly observable behavioral patterns; zero clinical diagnoses or hidden-state claims.",
        triggerKind = IntelligenceTriggerKind.REPEATED_BEHAVIORAL_PATTERN,
    ),
    AgentDescriptor(
        agent = IntelligenceAgent.SCOUT,
        code = "04",
        title = "THE SCOUT",
        mandate = "Head-to-head rival ledger, toughest opponent flags, and exploitable matchup gaps.",
        guardrail = "Uses only authorised TAIGA match records.",
        triggerKind = IntelligenceTriggerKind.MATCHUP_QUERY,
    ),
    AgentDescriptor(
        agent = IntelligenceAgent.FORECASTER,
        code = "05",
        title = "THE FORECASTER",
        mandate = "Next-match win probabilities per rival with explicit uncertainty bands.",
        guardrail = "Laplace-smoothed empirical baseline; lock forecasts in Signal Room 2.0 for Brier scoring.",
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

    val ctx = LocalContext.current
    val archiveMatches = remember(matches) { fullTaigaArchive(ctx, matches) }

    var selectedPlayer by remember(me) { mutableStateOf(if (me in ORDER) me!! else ORDER.first()) }
    var selectedAgent by remember { mutableStateOf(IntelligenceAgent.STRATEGIST) }
    var jobFeedback by remember { mutableStateOf<String?>(null) }
    var cloudFindings by remember { mutableStateOf<List<CloudIntelligenceFinding>>(emptyList()) }

    DisposableEffect(selectedPlayer) {
        val stop = ErebusCloud.listenIntelligenceFindings(ctx, selectedPlayer) { cloudFindings = it }
        onDispose { stop() }
    }

    val memberReport = remember(selectedPlayer, archiveMatches) { analyzeMember(selectedPlayer, archiveMatches) }
    val brief = remember(selectedPlayer, selectedAgent, archiveMatches) {
        generateDeterministicAgentBrief(selectedAgent, selectedPlayer, archiveMatches)
    }

    val descriptor = DIVISION_AGENTS.first { it.agent == selectedAgent }
    val routingPreview = remember(selectedPlayer, selectedAgent, memberReport.appearances, brief) {
        routeIntelligenceEvent(
            trigger = IntelligenceEventTrigger(
                eventId = brief?.report?.matchId ?: "archive-snapshot",
                subjectPlayerId = selectedPlayer,
                matchId = brief?.report?.matchId,
                gameKey = memberReport.strongestGame?.gameKey ?: "ludo",
                kind = descriptor.triggerKind,
                requestedMode = AnalysisMode.HISTORICAL_SUMMARY,
                streamProvenance = EventStreamProvenance.MANUAL_LOG,
                observationCount = memberReport.appearances,
                analysisKey = "dossier-${selectedAgent.wireName}",
            ),
            authorizedMembers = ORDER.toSet(),
        )
    }

    val liveCloudForAgent = remember(cloudFindings, selectedAgent) {
        cloudFindings.firstOrNull { it.agent.equals(selectedAgent.wireName, ignoreCase = true) }
    }

    val bg = SheetBg
    val ink = SheetInk
    val hair = ink.copy(alpha = 0.20f)

    Box(Modifier.fillMaxSize().background(bg)) {
        Column(
            Modifier.fillMaxSize().statusBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 18.dp, vertical = 20.dp)
                .padding(bottom = 140.dp),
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
                "Backed by ${archiveMatches.size} archived & logged TAIGA matches. Select any player and specialist below for instant evidence-cited reports or queue a live backend LLM brief.",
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
                            .press("intel-player-$p") { selectedPlayer = p; jobFeedback = null }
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
                        .press("intel-agent-${item.agent.wireName}") { selectedAgent = item.agent; jobFeedback = null }
                        .padding(12.dp),
                ) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        BasicText("${item.code}  ·  ${item.title}", style = geo(700, 9.sp, if (active) Orange else ink, tracking = 1.sp))
                        BasicText(
                            if (active) "ACTIVE" else "OPEN",
                            style = geo(700, 8.sp, if (active) Orange else ink.copy(alpha = 0.45f), tracking = 0.8.sp),
                        )
                    }
                    Spacer(Modifier.height(4.dp))
                    BasicText(item.mandate, style = sans(400, 12.sp, ink.copy(alpha = 0.80f), line = 17.sp))
                }
            }

            Spacer(Modifier.height(16.dp))
            Column(Modifier.fillMaxWidth().border(1.5.dp, Orange, RoundedCornerShape(12.dp)).padding(14.dp)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    BasicText("${descriptor.code} · ${descriptor.title} / $selectedPlayer", style = geo(700, 9.sp, Orange, tracking = 1.sp))
                    if (brief != null) {
                        BasicText(brief.validation.status.name, style = geo(700, 8.sp, ink, tracking = 0.8.sp))
                    }
                }

                if (brief != null) {
                    Spacer(Modifier.height(10.dp))
                    Row(
                        Modifier.fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .background(ink.copy(alpha = 0.06f))
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        BasicText(brief.headlineMetricLabel, style = geo(700, 8.sp, ink.copy(alpha = 0.65f), tracking = 0.9.sp))
                        BasicText(brief.headlineMetricValue, style = sans(900, 22.sp, Orange, tracking = (-0.6).sp))
                    }

                    Spacer(Modifier.height(10.dp))
                    BasicText(brief.report.summary, style = sans(600, 13.sp, ink, line = 19.sp))

                    Spacer(Modifier.height(12.dp))
                    BasicText("EVIDENCE-BACKED FINDINGS", style = geo(700, 8.sp, ink.copy(alpha = 0.6f), tracking = 1.sp))
                    Spacer(Modifier.height(6.dp))
                    brief.report.findings.forEachIndexed { idx, f ->
                        Column(
                            Modifier.fillMaxWidth()
                                .padding(vertical = 4.dp)
                                .border(1.dp, hair, RoundedCornerShape(8.dp))
                                .padding(10.dp),
                        ) {
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                BasicText("FINDING 0${idx + 1}", style = geo(700, 7.5.sp, Orange, tracking = 0.8.sp))
                                BasicText("CONF ${(f.confidence * 100.0).roundToInt()}% · N=${f.observationCount}", style = geo(600, 7.5.sp, ink.copy(alpha = 0.55f)))
                            }
                            Spacer(Modifier.height(4.dp))
                            BasicText(f.claim, style = sans(500, 12.sp, ink, line = 17.sp))
                            Spacer(Modifier.height(4.dp))
                            BasicText(
                                "Evidence: ${f.evidenceIds.joinToString(", ")}",
                                style = geo(600, 7.sp, ink.copy(alpha = 0.52f), tracking = 0.3.sp),
                            )
                        }
                    }

                    if (selectedAgent == IntelligenceAgent.SCOUT || selectedAgent == IntelligenceAgent.FORECASTER) {
                        Spacer(Modifier.height(10.dp))
                        BasicText("HEAD-TO-HEAD & WIN PROJECTION TABLE", style = geo(700, 8.sp, ink.copy(alpha = 0.6f), tracking = 1.sp))
                        Spacer(Modifier.height(6.dp))
                        brief.rivalMatchups.forEach { m ->
                            Row(
                                Modifier.fillMaxWidth().padding(vertical = 4.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                BasicText("vs ${m.opponentId} (${m.winsAhead}W-${m.lossesBehind}L-${m.ties}T)", style = sans(700, 12.sp, ink))
                                BasicText(
                                    "${(m.nextMatchWinProb * 100.0).roundToInt()}% ±${(m.uncertaintyMargin * 100.0).roundToInt()}%",
                                    style = geo(700, 9.sp, Orange, tracking = 0.5.sp),
                                )
                            }
                        }
                    }

                    Spacer(Modifier.height(10.dp))
                    BasicText(
                        "Guardrail: ${descriptor.guardrail}",
                        style = sans(500, 11.sp, Orange, line = 15.sp),
                    )
                    brief.report.limitations.forEach { lim ->
                        Spacer(Modifier.height(3.dp))
                        BasicText("• $lim", style = sans(400, 10.sp, ink.copy(alpha = 0.6f), line = 14.sp))
                    }
                    Spacer(Modifier.height(6.dp))
                    val job = routingPreview.jobs.firstOrNull()
                    BasicText(
                        "Router: ${job?.agent?.wireName?.uppercase() ?: "GATED"} · Cache SHA-256: ${brief.cacheKey.take(14)}…",
                        style = geo(600, 7.sp, ink.copy(alpha = 0.48f), tracking = 0.3.sp),
                    )
                } else {
                    Spacer(Modifier.height(8.dp))
                    BasicText(
                        "No attributed archive or logged matches found for $selectedPlayer yet.",
                        style = sans(400, 12.sp, ink.copy(alpha = 0.65f), line = 17.sp),
                    )
                }

                // Live backend LLM analyst request (uses server-side GEMINI_API_KEY / ANTHROPIC_API_KEY worker)
                Spacer(Modifier.height(12.dp))
                Box(
                    Modifier.fillMaxWidth()
                        .clip(RoundedCornerShape(8.dp))
                        .background(ink)
                        .press("intel-queue-ai") {
                            val requester = me?.takeIf { it in ORDER }
                            if (requester == null) {
                                jobFeedback = "Claim your TAIGA name on the Home tab to request live cloud AI analysis."
                            } else {
                                jobFeedback = "Queuing ${descriptor.title} job to Firestore..."
                                ErebusCloud.requestIntelligenceJob(
                                    ctx = ctx,
                                    requestedBy = requester,
                                    subjectPlayerId = selectedPlayer,
                                    matchId = brief?.report?.matchId ?: "archive-snapshot",
                                    agent = selectedAgent,
                                ) { err ->
                                    jobFeedback = err ?: "Queued for live AI worker (${selectedAgent.wireName}). Result will appear below once processed."
                                }
                            }
                        }
                        .padding(vertical = 11.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    BasicText("REQUEST LIVE AI DEEP BRIEF (CLOUD WORKER)  →", style = geo(700, 8.sp, bg, tracking = 0.8.sp))
                }
                jobFeedback?.let { msg ->
                    Spacer(Modifier.height(6.dp))
                    BasicText(msg, style = sans(500, 11.sp, Orange, line = 15.sp))
                }

                if (liveCloudForAgent != null) {
                    Spacer(Modifier.height(12.dp))
                    Column(Modifier.fillMaxWidth().background(Orange.copy(alpha = 0.10f)).border(1.dp, Orange, RoundedCornerShape(9.dp)).padding(11.dp)) {
                        BasicText("LIVE CLOUD AI FINDING · ${liveCloudForAgent.modelVersion.uppercase()}", style = geo(700, 7.5.sp, Orange, tracking = 0.9.sp))
                        Spacer(Modifier.height(4.dp))
                        BasicText(liveCloudForAgent.summary, style = sans(600, 12.sp, ink, line = 17.sp))
                        liveCloudForAgent.claims.forEach { c ->
                            Spacer(Modifier.height(3.dp))
                            BasicText("• $c", style = sans(400, 11.sp, ink.copy(alpha = 0.85f), line = 16.sp))
                        }
                    }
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
