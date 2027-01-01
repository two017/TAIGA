package app.taiga

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.util.Locale

private enum class AdvisorTab(val label: String) {
    LIVE("LIVE"),
    SCOUT("SCOUT"),
    SIM("SIM"),
}

@Composable
internal fun PersonalAdvisorCards(onHand: () -> Unit, onAdvisor: () -> Unit) {
    val hair = SheetInk.copy(alpha = 0.35f)
    Spacer(Modifier.height(8.dp))
    Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Column(
            Modifier
                .weight(1.25f)
                .fillMaxHeight()
                .heightIn(min = 90.dp)
                .press("hc-advisor-card") { onAdvisor() }
                .background(SheetInk)
                .tacticalFrame(bracketColor = Orange.copy(alpha = 0.85f), sheenColor = Orange.copy(alpha = 0.12f), showSheen = true)
                .padding(14.dp),
        ) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                BasicText("HC ADVISOR", style = sans(900, 17.sp, SheetBg, tracking = (-0.5).sp))
                HudPulseDot(color = Orange, dotSize = 5.5.dp)
            }
            Spacer(Modifier.height(5.dp))
            BasicText(
                "Private GTO + Bayesian next-move advisor across live & past matches.",
                style = sans(600, 10.5.sp, SheetBg.copy(alpha = 0.78f), line = 14.sp),
            )
        }
        Column(
            Modifier
                .weight(0.9f)
                .fillMaxHeight()
                .heightIn(min = 90.dp)
                .press("hc-play-personal") { onHand() }
                .background(Color.Transparent)
                .border(1.dp, hair)
                .tacticalFrame(bracketColor = Orange.copy(alpha = 0.65f))
                .padding(14.dp),
        ) {
            BasicText("HAND CRICKET", style = sans(900, 16.sp, SheetInk, tracking = (-0.5).sp, line = 17.sp))
            Spacer(Modifier.height(5.dp))
            BasicText(
                "Live rooms with inline strategy HUD.",
                style = sans(600, 10.5.sp, SheetInk.copy(alpha = 0.75f), line = 14.sp),
            )
        }
    }
}

@Composable
internal fun PersonalRoomAdvisorStrip(
    room: Map<String, Any?>,
    who: String,
    role: String,
    ink: Color,
) {
    if (role != "bat" && role != "bowl") return
    val matches = AdvisorContext.matches
    val historical = remember(matches) { HandCricketAdvisorEngine.parseHistoricalDeliveries(matches) }
    val rec = remember(room.rInt("ballNo"), room.rInt("inn"), room.rInt("runs"), room.rInt("wkts"), historical, who) {
        HandCricketAdvisorEngine.analyzeLiveRoom(room, who, historical)
    } ?: return
    var expanded by remember { mutableStateOf(false) }

    val panelBg = if (role == "bat") Black.copy(alpha = 0.14f) else Paper.copy(alpha = 0.08f)
    Column(
        Modifier
            .fillMaxWidth()
            .padding(bottom = 8.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(panelBg)
            .border(1.dp, ink.copy(alpha = 0.28f), RoundedCornerShape(8.dp))
            .press("hc-inline-strip") { expanded = !expanded }
            .padding(horizontal = 10.dp, vertical = 7.dp),
    ) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                HudPulseDot(color = if (role == "bat") Black else Orange, dotSize = 5.dp)
                Spacer(Modifier.width(4.dp))
                BasicText(
                    "PICK ${rec.primaryMove}  ·  ALT ${rec.secondaryMove}",
                    style = geo(800, 10.5.sp, ink, tracking = 0.8.sp),
                )
            }
            BasicText(
                HandCricketAdvisorEngine.formatValue(rec) + if (expanded) " ▲" else " ▼",
                style = geo(700, 8.5.sp, ink.copy(alpha = 0.78f), tracking = 0.6.sp),
            )
        }
        Spacer(Modifier.height(2.dp))
        BasicText(
            rec.scoutingNote,
            style = sans(600, 10.sp, ink.copy(alpha = 0.82f), line = 13.sp),
            maxLines = 2,
        )
        if (expanded) {
            Spacer(Modifier.height(6.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                rec.moves.forEach { m ->
                    val top = m.move == rec.primaryMove
                    Column(
                        Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(4.dp))
                            .background(if (top) ink.copy(alpha = 0.20f) else Color.Transparent)
                            .padding(vertical = 3.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        BasicText("${m.move}", style = sans(900, 11.sp, ink))
                        BasicText("${m.mixPct.toInt()}%", style = geo(700, 7.5.sp, ink.copy(alpha = 0.85f)))
                        BasicText("O:${m.oppEstPct.toInt()}%", style = geo(600, 7.sp, ink.copy(alpha = 0.62f)))
                    }
                }
            }
        }
    }
}

@Composable
internal fun PersonalAdvisorScreen(
    matches: List<LoggedMatch>,
    who: String?,
    verified: Boolean,
    onBack: () -> Unit,
) {
    BackHandler(onBack = onBack)
    val ctx = LocalContext.current
    val historical = remember(matches) { HandCricketAdvisorEngine.parseHistoricalDeliveries(matches) }

    var tab by remember { mutableStateOf(AdvisorTab.LIVE) }
    var rooms by remember { mutableStateOf<List<Pair<String, Map<String, Any?>>>>(emptyList()) }
    val canCloud = verified && Cloud.available(ctx)
    DisposableEffect(canCloud) {
        val off: () -> Unit = if (canCloud) Cloud.listenRooms { rooms = it } else ({})
        onDispose { off() }
    }

    val allPlayers = remember(matches, who) {
        val fromMatches = matches.filter { it.game == "handc" }
            .flatMap { it.scores.keys + it.events.flatMap { e -> listOf(e.who, e.target) } }
        (ORDER + fromMatches).filter { it.isNotBlank() && !it.equals(who, ignoreCase = true) }.distinct()
    }
    var scoutOpponent by remember(allPlayers) { mutableStateOf(allPlayers.firstOrNull() ?: "") }
    var scoutOppRole by remember { mutableStateOf(AdvisorRole.BOWL) }

    // Manual SIM state
    var simRole by remember { mutableStateOf(AdvisorRole.BAT) }
    var simChase by remember { mutableStateOf(false) }
    var simBalls by remember { mutableIntStateOf(6) }
    var simWickets by remember { mutableIntStateOf(1) }
    var simTarget by remember { mutableIntStateOf(12) }
    var simOpponent by remember(allPlayers) { mutableStateOf(allPlayers.firstOrNull() ?: "") }

    val hair = Paper.copy(alpha = 0.22f)

    Column(
        Modifier
            .fillMaxSize()
            .background(Black)
            .statusBarsPadding()
            .navigationBarsPadding(),
    ) {
        // Header
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Column {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        HudPulseDot(color = Orange, dotSize = 6.dp)
                        Spacer(Modifier.width(5.dp))
                        BasicText("PRIVATE BUILD  /  GTO + BAYESIAN", style = geo(700, 8.5.sp, Orange, tracking = 1.3.sp))
                    }
                    CipherHudText(
                        text = "HAND CRICKET ADVISOR",
                        style = sans(900, 21.sp, Paper, tracking = (-0.7).sp),
                        scrambleKey = tab.name,
                    )
                }
                BasicText(
                    "CLOSE ✕",
                    Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .background(Paper.copy(alpha = 0.10f))
                        .press("hca-close") { onBack() }
                        .padding(horizontal = 11.dp, vertical = 7.dp),
                    style = geo(700, 8.5.sp, Paper, tracking = 0.9.sp),
                )
            }

            Spacer(Modifier.height(10.dp))

            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                AdvisorTab.entries.forEach { t ->
                    val active = tab == t
                    val bg = rememberErebusColor(if (active) Orange else Paper.copy(alpha = 0.06f), "hca-tab-bg-${t.name}")
                    val ink = rememberErebusColor(if (active) OnAccent else Paper, "hca-tab-ink-${t.name}")
                    Box(
                        Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(6.dp))
                            .background(bg)
                            .border(1.dp, if (active) Orange else hair, RoundedCornerShape(6.dp))
                            .press("hca-tab-${t.name}") { tab = t }
                            .padding(vertical = 8.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        BasicText(t.label, style = geo(700, 8.5.sp, ink, tracking = 0.9.sp))
                    }
                }
            }
        }

        Column(
            Modifier
                .weight(1f)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 6.dp),
        ) {
            when (tab) {
                AdvisorTab.LIVE -> {
                    val activeRoom = rooms
                        .filter { (_, m) ->
                            m.rStr("status") == "play" &&
                                (who == null || who in (m.rNames("t0") + m.rNames("t1")))
                        }
                        .maxByOrNull { it.first }

                    if (who == null) {
                        EmptyAdvisorCard("Sign in with your TAIGA name so the live advisor knows whether you're batting or bowling.")
                    } else if (activeRoom == null) {
                        EmptyAdvisorCard(
                            "No active live Hand Cricket room detected for $who.\n\n" +
                                "Start a match in TAIGA or TAIGA Games — this screen updates automatically after every revealed ball. " +
                                "You can also switch to SCOUT or SIM right now.",
                        )
                    } else {
                        val (_, m) = activeRoom
                        val batter = Rooms.batter(m)
                        val bowler = Rooms.bowler(m)
                        val rec = HandCricketAdvisorEngine.analyzeLiveRoom(m, who, historical)
                        val inn = m.rInt("inn")
                        val limit = m.rInt("limit")
                        val balls = m.rInt("balls")
                        val leftStr = if (limit > 0) "${(limit - balls).coerceAtLeast(0)} balls left" else "Unlimited balls"

                        Column(
                            Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .background(Paper.copy(alpha = 0.06f))
                                .border(1.dp, Orange.copy(alpha = 0.45f), RoundedCornerShape(10.dp))
                                .padding(14.dp),
                        ) {
                            BasicText(
                                if (inn == 1) "LIVE · 1ST INNINGS · $leftStr" else "LIVE · CHASE · NEED ${(m.rInt("f_runs") + 1 - m.rInt("runs")).coerceAtLeast(0)} · $leftStr",
                                style = geo(700, 8.5.sp, Orange, tracking = 1.sp),
                            )
                            Spacer(Modifier.height(4.dp))
                            BasicText(
                                "${m.rInt("runs")}/${m.rInt("wkts")}   ·   BAT $batter  v  BOWL $bowler",
                                style = sans(800, 15.sp, Paper),
                            )
                        }
                        Spacer(Modifier.height(10.dp))
                        if (rec != null) {
                            RecommendationPanel(rec)
                        } else {
                            EmptyAdvisorCard("You are currently sitting out this ball ($batter batting v $bowler). Recommendations resume as soon as you're on strike or bowling.")
                        }
                    }
                }

                AdvisorTab.SCOUT -> {
                    BasicText("SELECT OPPONENT", style = geo(700, 8.5.sp, Orange, tracking = 1.1.sp))
                    Spacer(Modifier.height(6.dp))
                    PlayerChipWrap(allPlayers, scoutOpponent) { scoutOpponent = it }
                    Spacer(Modifier.height(10.dp))
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf(AdvisorRole.BOWL to "WHEN THEY BOWL", AdvisorRole.BAT to "WHEN THEY BAT").forEach { (r, lbl) ->
                            val active = scoutOppRole == r
                            Box(
                                Modifier
                                    .weight(1f)
                                    .clip(RoundedCornerShape(6.dp))
                                    .background(if (active) Paper else Paper.copy(alpha = 0.07f))
                                    .press("scout-role-${r.name}") { scoutOppRole = r }
                                    .padding(vertical = 8.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                BasicText(lbl, style = geo(700, 8.sp, if (active) Black else Paper, tracking = 0.6.sp))
                            }
                        }
                    }
                    Spacer(Modifier.height(12.dp))
                    if (scoutOpponent.isBlank()) {
                        EmptyAdvisorCard("No completed Hand Cricket match logs found yet.")
                    } else {
                        val profile = remember(scoutOpponent, scoutOppRole, historical) {
                            HandCricketAdvisorEngine.buildOpponentProfile(scoutOpponent, scoutOppRole, historical, emptyList())
                        }
                        val myRole = if (scoutOppRole == AdvisorRole.BOWL) AdvisorRole.BAT else AdvisorRole.BOWL
                        val rec = remember(scoutOpponent, scoutOppRole, historical) {
                            HandCricketAdvisorEngine.recommend(myRole, 1, 6, null, scoutOpponent, historical, emptyList())
                        }
                        ScoutDossierCard(profile)
                        Spacer(Modifier.height(10.dp))
                        RecommendationPanel(rec)
                    }
                }

                AdvisorTab.SIM -> {
                    BasicText("MANUAL SCENARIO", style = geo(700, 8.5.sp, Orange, tracking = 1.1.sp))
                    Spacer(Modifier.height(6.dp))
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf(AdvisorRole.BAT to "I AM BATTING", AdvisorRole.BOWL to "I AM BOWLING").forEach { (r, lbl) ->
                            val active = simRole == r
                            Box(
                                Modifier
                                    .weight(1f)
                                    .clip(RoundedCornerShape(6.dp))
                                    .background(if (active) Orange else Paper.copy(alpha = 0.07f))
                                    .press("sim-role-${r.name}") { simRole = r }
                                    .padding(vertical = 8.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                BasicText(lbl, style = geo(700, 8.sp, if (active) OnAccent else Paper, tracking = 0.7.sp))
                            }
                        }
                    }
                    Spacer(Modifier.height(6.dp))
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf(false to "1ST INNINGS", true to "2ND INN CHASE").forEach { (c, lbl) ->
                            val active = simChase == c
                            Box(
                                Modifier
                                    .weight(1f)
                                    .clip(RoundedCornerShape(6.dp))
                                    .background(if (active) Paper else Paper.copy(alpha = 0.07f))
                                    .press("sim-inn-$c") { simChase = c }
                                    .padding(vertical = 8.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                BasicText(lbl, style = geo(700, 8.sp, if (active) Black else Paper, tracking = 0.7.sp))
                            }
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    StepperRow("BALLS LEFT", simBalls, 1, 24) { simBalls = it }
                    Spacer(Modifier.height(6.dp))
                    StepperRow("WICKETS LEFT", simWickets, 1, 2) { simWickets = it }
                    if (simChase) {
                        Spacer(Modifier.height(6.dp))
                        StepperRow("RUNS NEEDED", simTarget, 1, 60) { simTarget = it }
                    }
                    Spacer(Modifier.height(8.dp))
                    BasicText("OPPONENT PROFILE (OPTIONAL)", style = geo(700, 8.sp, Paper.copy(alpha = 0.65f), tracking = 0.8.sp))
                    Spacer(Modifier.height(5.dp))
                    PlayerChipWrap(listOf("") + allPlayers, simOpponent) { simOpponent = it }
                    Spacer(Modifier.height(10.dp))
                    val rec = remember(simRole, simChase, simBalls, simWickets, simTarget, simOpponent, historical) {
                        HandCricketAdvisorEngine.recommend(
                            myRole = simRole,
                            wicketsLeft = simWickets,
                            ballsLeft = simBalls,
                            runsNeeded = if (simChase) simTarget else null,
                            opponentName = simOpponent,
                            historical = historical,
                            live = emptyList(),
                        )
                    }
                    RecommendationPanel(rec)
                }
            }
            Spacer(Modifier.height(20.dp))
        }
    }
}

@Composable
private fun RecommendationPanel(rec: AdvisorRecommendation) {
    val hair = Paper.copy(alpha = 0.18f)
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(Paper.copy(alpha = 0.05f))
            .border(1.dp, hair, RoundedCornerShape(10.dp))
            .tacticalFrame(bracketColor = Orange.copy(alpha = 0.6f))
            .padding(14.dp),
    ) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Column {
                BasicText(
                    if (rec.role == AdvisorRole.BAT) "OPTIMAL BAT THROW" else "OPTIMAL BOWL THROW",
                    style = geo(700, 8.sp, Orange, tracking = 1.sp),
                )
                BasicText(
                    "THROW ${rec.primaryMove}   ·   ALT ${rec.secondaryMove}",
                    style = sans(900, 26.sp, Paper, tracking = (-1).sp),
                )
            }
            Column(horizontalAlignment = Alignment.End) {
                BasicText(HandCricketAdvisorEngine.formatValue(rec), style = geo(800, 10.sp, Orange, tracking = 0.6.sp))
                BasicText("${rec.sampleBalls} BALLS ANALYZED", style = geo(600, 7.5.sp, Paper.copy(alpha = 0.6f)))
            }
        }
        Spacer(Modifier.height(6.dp))
        BasicText(rec.scoutingNote, style = sans(500, 11.5.sp, Paper.copy(alpha = 0.82f), line = 16.sp))
        Spacer(Modifier.height(12.dp))

        // Per-number breakdown 1..6
        rec.moves.forEach { m ->
            val isTop = m.move == rec.primaryMove
            Row(
                Modifier.fillMaxWidth().padding(vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                BasicText(
                    "${m.move}",
                    Modifier.width(22.dp),
                    style = sans(900, 15.sp, if (isTop) Orange else Paper),
                )
                Column(Modifier.weight(1f)) {
                    ErebusAnimatedBar(
                        fraction = (m.mixPct / 65.0).toFloat().coerceIn(0f, 1f),
                        fillColor = if (isTop) Orange else Paper.copy(alpha = 0.72f),
                        trackColor = Paper.copy(alpha = 0.12f),
                        height = 6.dp,
                        label = "hca-bar-${m.move}",
                    )
                    Spacer(Modifier.height(2.dp))
                    val evLabel = if (rec.isChase) {
                        String.format(Locale.US, "Mix %.0f%% · GTO %.0f%% · Opp %.0f%% · %.0f%%", m.mixPct, m.gtoPct, m.oppEstPct, m.expectedValue * 100.0)
                    } else {
                        String.format(Locale.US, "Mix %.0f%% · GTO %.0f%% · Opp %.0f%% · %.2f", m.mixPct, m.gtoPct, m.oppEstPct, m.expectedValue)
                    }
                    BasicText(evLabel, style = geo(600, 7.5.sp, Paper.copy(alpha = 0.68f), tracking = 0.3.sp))
                }
            }
        }
    }
}

@Composable
private fun ScoutDossierCard(profile: OpponentProfile) {
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(Paper.copy(alpha = 0.05f))
            .border(1.dp, Paper.copy(alpha = 0.18f), RoundedCornerShape(10.dp))
            .padding(14.dp),
    ) {
        val roleLbl = if (profile.roleEvaluated == AdvisorRole.BOWL) "BOWLING HABITS" else "BATTING HABITS"
        BasicText("${profile.name.uppercase(Locale.US)}  ·  $roleLbl", style = geo(700, 8.5.sp, Orange, tracking = 1.sp))
        Spacer(Modifier.height(4.dp))
        val rep = profile.repeatRate?.let { String.format(Locale.US, "%.0f%% repeat rate", it * 100.0) } ?: "Need 4+ consecutive balls for repeat read"
        BasicText("${profile.totalBalls} historical balls  ·  $rep", style = sans(600, 11.sp, Paper.copy(alpha = 0.78f)))
        if (profile.totalWeight > 0.0) {
            Spacer(Modifier.height(8.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                for (k in 1..6) {
                    val pct = (profile.weightedCounts[k] / profile.totalWeight * 100.0).toInt()
                    Column(
                        Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(6.dp))
                            .background(Paper.copy(alpha = 0.07f))
                            .padding(vertical = 6.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        BasicText("$k", style = sans(900, 14.sp, Paper))
                        BasicText("$pct%", style = geo(700, 8.sp, Orange))
                    }
                }
            }
        }
    }
}

@Composable
private fun PlayerChipWrap(players: List<String>, selected: String, onSelect: (String) -> Unit) {
    players.chunked(4).forEach { row ->
        Row(Modifier.fillMaxWidth().padding(bottom = 5.dp), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
            row.forEach { name ->
                val active = name == selected
                Box(
                    Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(6.dp))
                        .background(if (active) Orange else Paper.copy(alpha = 0.07f))
                        .press("chip-$name") { onSelect(name) }
                        .padding(vertical = 7.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    BasicText(
                        if (name.isBlank()) "GTO ONLY" else name,
                        style = geo(700, 8.sp, if (active) OnAccent else Paper, tracking = 0.4.sp),
                        maxLines = 1,
                    )
                }
            }
        }
    }
}

@Composable
private fun StepperRow(label: String, value: Int, minVal: Int, maxVal: Int, onChange: (Int) -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(6.dp))
            .background(Paper.copy(alpha = 0.06f))
            .padding(horizontal = 12.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        BasicText(label, style = geo(700, 8.sp, Paper.copy(alpha = 0.8f), tracking = 0.8.sp))
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            BasicText(
                " − ",
                Modifier.clip(RoundedCornerShape(4.dp)).background(Paper.copy(alpha = 0.12f))
                    .press("dec-$label") { onChange((value - 1).coerceAtLeast(minVal)) }
                    .padding(horizontal = 8.dp, vertical = 4.dp),
                style = sans(900, 14.sp, Paper),
            )
            BasicText("$value", style = sans(900, 15.sp, Orange))
            BasicText(
                " + ",
                Modifier.clip(RoundedCornerShape(4.dp)).background(Paper.copy(alpha = 0.12f))
                    .press("inc-$label") { onChange((value + 1).coerceAtMost(maxVal)) }
                    .padding(horizontal = 8.dp, vertical = 4.dp),
                style = sans(900, 14.sp, Paper),
            )
        }
    }
}

@Composable
private fun EmptyAdvisorCard(msg: String) {
    Box(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(Paper.copy(alpha = 0.05f))
            .border(1.dp, Paper.copy(alpha = 0.18f), RoundedCornerShape(10.dp))
            .padding(16.dp),
    ) {
        BasicText(msg, style = sans(500, 12.5.sp, Paper.copy(alpha = 0.78f), line = 18.sp))
    }
}
