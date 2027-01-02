package app.taiga

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.util.Locale
import kotlin.math.roundToInt

private enum class SignalDuelPhase {
    SETUP,
    EVIDENCE,
    CURTAIN,
    LOCK_PAD,
    ROUND_RESULTS,
    SERIES_PODIUM,
}

@Composable
fun SignalRoomScreen(me: String? = null, onBack: () -> Unit) {
    // 0 = GUIDE & TUTORIAL, 1 = SOLO (3 CASES), 2 = 3P DUEL, 3 = V2 LAB
    var labMode by remember { mutableIntStateOf(0) }
    BackHandler(onBack = onBack)

    // Solo training state
    var caseIndex by remember { mutableIntStateOf(0) }
    var revealedCount by remember(caseIndex) { mutableIntStateOf(0) }
    var selectedHypothesis by remember(caseIndex) { mutableIntStateOf(-1) }
    var confidence by remember(caseIndex) { mutableFloatStateOf(0.70f) }
    var submitted by remember(caseIndex) { mutableStateOf(false) }

    // Guided Tutorial state
    var tutClues by remember { mutableIntStateOf(0) }
    var tutPick by remember { mutableIntStateOf(-1) }
    var tutConf by remember { mutableFloatStateOf(0.75f) }
    var tutSubmitted by remember { mutableStateOf(false) }

    // 3-Player Duel state
    val defaultDuelPlayers = remember(me) {
        val ordered = if (me != null && me in ORDER) listOf(me) + ORDER.filterNot { it == me } else ORDER
        ordered.take(3)
    }
    var duelPlayers by remember(defaultDuelPlayers) { mutableStateOf(defaultDuelPlayers) }
    var duelSeriesMode by remember { mutableStateOf(true) } // true = all 3 cases, false = single case
    var duelCaseIdx by remember { mutableIntStateOf(0) }
    var duelPhase by remember { mutableStateOf(SignalDuelPhase.SETUP) }
    var duelClues by remember { mutableIntStateOf(0) }
    var duelTurn by remember { mutableIntStateOf(0) }
    var duelPick by remember { mutableIntStateOf(-1) }
    var duelConf by remember { mutableFloatStateOf(0.70f) }
    var currentRoundForecasts by remember { mutableStateOf<List<SignalPlayerForecast>>(emptyList()) }
    var seriesRounds by remember { mutableStateOf<List<List<SignalPlayerForecast>>>(emptyList()) }

    val case = SIGNAL_CASES[caseIndex]
    val posterior = remember(caseIndex, revealedCount) { signalPosterior(case, revealedCount) }
    val bg = SheetBg
    val ink = SheetInk
    val hair = ink.copy(alpha = 0.20f)
    val complete = revealedCount == case.clues.size

    Box(Modifier.fillMaxSize().background(bg)) {
        Column(
            Modifier.fillMaxSize().statusBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 18.dp, vertical = 20.dp)
                .padding(bottom = 110.dp),
        ) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    HudPulseDot(color = Orange, dotSize = 5.5.dp)
                    Spacer(Modifier.width(5.dp))
                    BasicText("TAIGA  /  INTELLIGENCE", style = geo(700, 9.sp, Orange, tracking = 1.5.sp))
                }
                BasicText("BAYESIAN ARENA", style = geo(600, 8.sp, ink.copy(alpha = 0.50f), tracking = 1.sp))
            }

            Spacer(Modifier.height(16.dp))
            BasicText("THE", style = sans(900, 44.sp, ink, tracking = (-2.3).sp, line = 40.sp))
            CipherHudText(
                text = "SIGNAL ROOM",
                style = sans(900, 40.sp, ink, tracking = (-2.0).sp, line = 38.sp),
                scrambleKey = labMode,
            )
            Spacer(Modifier.height(8.dp))
            BasicText(
                "A Bayesian deduction & forecasting lab: weigh clues, update probabilities, and compete on honest calibration.",
                style = sans(500, 13.5.sp, ink.copy(alpha = 0.74f), line = 19.sp),
            )

            Spacer(Modifier.height(16.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                listOf("GUIDE", "SOLO", "3P DUEL", "V2 LAB").forEachIndexed { idx, label ->
                    val active = labMode == idx
                    val tabBg = rememberErebusColor(if (active) Orange else ink.copy(alpha = 0.05f), "sr-tab-bg-$idx")
                    val tabInk = rememberErebusColor(if (active) OnAccent else ink, "sr-tab-ink-$idx")
                    Box(
                        Modifier.weight(1f)
                            .clip(RoundedCornerShape(8.dp))
                            .background(tabBg)
                            .border(1.dp, if (active) Orange else hair, RoundedCornerShape(8.dp))
                            .press("signal-mode-$idx") { labMode = idx }
                            .padding(vertical = 10.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        BasicText(label, style = geo(700, 8.sp, tabInk, tracking = 0.8.sp))
                    }
                }
            }

            ErebusAnimatedSection(targetState = labMode, label = "signal-room-mode") { currentLabMode ->
                Column(Modifier.fillMaxWidth()) {
                    when (currentLabMode) {
                        0 -> {
                            // ==================================================
                            // GUIDE: WHAT IT IS + INTERACTIVE TUTORIAL
                            // ==================================================
                            Spacer(Modifier.height(18.dp))
                            Column(
                                Modifier.fillMaxWidth()
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(ink.copy(alpha = 0.045f))
                                    .border(1.dp, Orange.copy(alpha = 0.45f), RoundedCornerShape(12.dp))
                                    .tacticalFrame(bracketColor = Orange.copy(alpha = 0.65f))
                                    .padding(14.dp),
                            ) {
                                BasicText("WHAT IS THE SIGNAL ROOM?", style = geo(800, 9.sp, Orange, tracking = 1.1.sp))
                                Spacer(Modifier.height(6.dp))
                                BasicText(
                                    "Signal Room trains your judgment under uncertainty. Every mystery has 3 competing explanations. Instead of guessing blindly, you watch how each clue shifts the odds — then lock in your pick AND how confident you are (50%–95%).",
                                    style = sans(400, 12.5.sp, ink.copy(alpha = 0.82f), line = 18.sp),
                                )
                                Spacer(Modifier.height(12.dp))
                                listOf(
                                    "1. START WITH PRIORS" to "Initial baseline odds before any evidence is opened.",
                                    "2. DISCLOSE EVIDENCE" to "Each clue multiplies each theory's odds by P(Clue | Theory) — Bayes' Theorem.",
                                    "3. BRIER SCORING" to "Lower loss wins (0.000 = perfect). Being 95% confident and WRONG hurts far more than a humble 65% call.",
                                ).forEach { (h, desc) ->
                                    BasicText(h, style = geo(700, 8.sp, Orange, tracking = 0.8.sp))
                                    BasicText(desc, style = sans(400, 11.5.sp, ink.copy(alpha = 0.74f), line = 16.sp))
                                    Spacer(Modifier.height(8.dp))
                                }
                            }

                            Spacer(Modifier.height(18.dp))
                            BasicText("INTERACTIVE 60-SECOND TUTORIAL", style = geo(800, 9.sp, Orange, tracking = 1.2.sp))
                            Spacer(Modifier.height(6.dp))
                            val tCase = SIGNAL_TUTORIAL_CASE
                            val tPost = remember(tutClues) { signalPosterior(tCase, tutClues) }

                            Column(
                                Modifier.fillMaxWidth()
                                    .clip(RoundedCornerShape(12.dp))
                                    .border(1.dp, hair, RoundedCornerShape(12.dp))
                                    .padding(14.dp),
                            ) {
                                BasicText(tCase.title, style = sans(900, 20.sp, ink, tracking = (-0.6).sp))
                                Spacer(Modifier.height(4.dp))
                                BasicText(tCase.brief, style = sans(400, 12.sp, ink.copy(alpha = 0.76f), line = 17.sp))
                                Spacer(Modifier.height(12.dp))

                                tCase.hypotheses.forEachIndexed { idx, hyp ->
                                    val pVal = tPost[idx]
                                    val leader = idx == tPost.indices.maxByOrNull { tPost[it] }
                                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.Bottom) {
                                        BasicText(hyp.name.uppercase(Locale.US), style = geo(700, 8.sp, ink, tracking = 0.5.sp))
                                        BasicText("${(pVal * 100.0).roundToInt()}%", style = sansNum(800, 16.sp, if (leader) Orange else ink))
                                    }
                                    Spacer(Modifier.height(2.dp))
                                    ErebusAnimatedBar(
                                        fraction = pVal.toFloat(),
                                        fillColor = if (leader) Orange else ink.copy(alpha = 0.45f),
                                        trackColor = ink.copy(alpha = 0.08f),
                                        height = 6.dp,
                                        label = "tut-bar-$idx",
                                    )
                                    Spacer(Modifier.height(8.dp))
                                }

                                tCase.clues.forEachIndexed { idx, clue ->
                                    val opened = idx < tutClues
                                    val next = idx == tutClues
                                    Column(
                                        Modifier.fillMaxWidth().padding(vertical = 4.dp)
                                            .clip(RoundedCornerShape(8.dp))
                                            .background(if (opened) ink.copy(alpha = 0.04f) else Color.Transparent)
                                            .border(1.dp, if (next) Orange else hair, RoundedCornerShape(8.dp))
                                            .padding(10.dp),
                                    ) {
                                        if (opened) {
                                            BasicText("CLUE 0${idx + 1} · OPEN", style = geo(700, 7.5.sp, Orange))
                                            BasicText(clue.observation, style = sans(600, 12.sp, ink, line = 16.sp))
                                        } else if (next) {
                                            ArrowText(
                                                "TAP TO REVEAL CLUE 0${idx + 1} & WATCH ODDS SHIFT  →",
                                                Modifier.press("tut-clue-$idx") { tutClues = idx + 1 },
                                                style = geo(700, 8.5.sp, Orange, tracking = 0.7.sp),
                                            )
                                        } else {
                                            BasicText("CLUE 0${idx + 1} · SEALED (OPEN CLUE 01 FIRST)", style = geo(600, 7.5.sp, ink.copy(alpha = 0.45f)))
                                        }
                                    }
                                }

                                if (tutClues == tCase.clues.size && !tutSubmitted) {
                                    Spacer(Modifier.height(10.dp))
                                    BasicText("NOW PICK YOUR WINNER & CONFIDENCE:", style = geo(700, 8.sp, Orange, tracking = 0.8.sp))
                                    Spacer(Modifier.height(6.dp))
                                    tCase.hypotheses.forEachIndexed { idx, hyp ->
                                        val sel = tutPick == idx
                                        Box(
                                            Modifier.fillMaxWidth().padding(vertical = 3.dp)
                                                .clip(RoundedCornerShape(8.dp))
                                                .background(if (sel) Orange.copy(alpha = 0.14f) else Color.Transparent)
                                                .border(1.dp, if (sel) Orange else hair, RoundedCornerShape(8.dp))
                                                .press("tut-pick-$idx") { tutPick = idx }
                                                .padding(10.dp),
                                        ) {
                                            BasicText(hyp.name, style = sans(700, 12.5.sp, ink))
                                        }
                                    }
                                    Spacer(Modifier.height(8.dp))
                                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                                        BasicText("CONFIDENCE: ${(tutConf * 100f).roundToInt()}%", style = geo(700, 8.5.sp, Orange))
                                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                            BasicText("−", Modifier.border(1.dp, hair, RoundedCornerShape(6.dp)).press("tut-cd") { tutConf = (tutConf - 0.05f).coerceAtLeast(0.50f) }.padding(horizontal = 14.dp, vertical = 5.dp), style = sans(800, 16.sp, ink))
                                            BasicText("+", Modifier.border(1.dp, hair, RoundedCornerShape(6.dp)).press("tut-cu") { tutConf = (tutConf + 0.05f).coerceAtMost(0.95f) }.padding(horizontal = 14.dp, vertical = 5.dp), style = sans(800, 16.sp, ink))
                                        }
                                    }
                                    Spacer(Modifier.height(10.dp))
                                    Box(
                                        Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp))
                                            .background(if (tutPick >= 0) Orange else ink.copy(alpha = 0.12f))
                                            .press("tut-lock") { if (tutPick >= 0) tutSubmitted = true }
                                            .padding(vertical = 11.dp),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        BasicText(
                                            if (tutPick >= 0) "CHECK MY TUTORIAL SCORE →" else "SELECT AN EXPLANATION ABOVE",
                                            style = geo(700, 8.5.sp, if (tutPick >= 0) OnAccent else ink.copy(alpha = 0.5f)),
                                        )
                                    }
                                } else if (tutSubmitted) {
                                    val tutRes = SignalDuelEngine.scoreForecast("YOU", tutPick, tutConf.toDouble(), tCase)
                                    Spacer(Modifier.height(10.dp))
                                    Column(
                                        Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp))
                                            .background(Orange.copy(alpha = 0.10f))
                                            .border(1.dp, Orange, RoundedCornerShape(8.dp))
                                            .padding(12.dp),
                                    ) {
                                        BasicText("TUTORIAL COMPLETE · QUALITY ${tutRes.qualityIndex}/100 (BRIER ${String.format(Locale.US, "%.3f", tutRes.brierLoss)})", style = geo(800, 8.sp, Orange))
                                        Spacer(Modifier.height(4.dp))
                                        BasicText(tCase.resolution, style = sans(400, 11.5.sp, ink.copy(alpha = 0.82f), line = 16.sp))
                                        Spacer(Modifier.height(10.dp))
                                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                            Box(
                                                Modifier.weight(1f).clip(RoundedCornerShape(7.dp)).background(Orange)
                                                    .press("tut-go-3p") { labMode = 2 }
                                                    .padding(vertical = 9.dp),
                                                contentAlignment = Alignment.Center,
                                            ) {
                                                BasicText("PLAY 3P DUEL →", style = geo(800, 8.sp, OnAccent))
                                            }
                                            Box(
                                                Modifier.weight(1f).clip(RoundedCornerShape(7.dp)).border(1.dp, hair, RoundedCornerShape(7.dp))
                                                    .press("tut-reset") { tutClues = 0; tutPick = -1; tutSubmitted = false }
                                                    .padding(vertical = 9.dp),
                                                contentAlignment = Alignment.Center,
                                            ) {
                                                BasicText("REPLAY TUTORIAL", style = geo(700, 8.sp, ink))
                                            }
                                        }
                                    }
                                }
                            }
                        }

                        1 -> {
                            // ==================================================
                            // SOLO TRAINING (3 CASES)
                            // ==================================================
                            Spacer(Modifier.height(22.dp))
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                                SIGNAL_CASES.forEachIndexed { index, item ->
                                    val active = index == caseIndex
                                    Column(
                                        Modifier.weight(1f)
                                            .clip(RoundedCornerShape(9.dp))
                                            .background(if (active) Orange else ink.copy(alpha = 0.045f))
                                            .border(1.dp, if (active) Orange else hair, RoundedCornerShape(9.dp))
                                            .press("signal-case-$index") { caseIndex = index },
                                    ) {
                                        BasicText("0${index + 1}", Modifier.padding(start = 10.dp, top = 9.dp), style = geo(700, 8.sp, if (active) OnAccent else Orange, tracking = 1.sp))
                                        BasicText(item.shortName, Modifier.padding(horizontal = 10.dp, vertical = 7.dp), style = geo(700, 8.sp, if (active) OnAccent else ink, tracking = 0.55.sp), maxLines = 2)
                                    }
                                }
                            }

                            Spacer(Modifier.height(22.dp))
                            BasicText("CASE 0${caseIndex + 1}  /  ${case.category}", style = geo(700, 9.sp, Orange, tracking = 1.3.sp))
                            Spacer(Modifier.height(7.dp))
                            BasicText(case.title, style = sans(900, 31.sp, ink, tracking = (-1.2).sp, line = 32.sp))
                            Spacer(Modifier.height(8.dp))
                            BasicText(case.brief, style = sans(400, 13.sp, ink.copy(alpha = 0.78f), line = 19.sp))

                            Spacer(Modifier.height(22.dp))
                            Column(Modifier.fillMaxWidth().border(1.dp, hair, RoundedCornerShape(12.dp)).padding(14.dp)) {
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                                    BasicText("POSTERIOR PROBABILITY", style = geo(700, 9.sp, ink, tracking = 1.05.sp))
                                    BasicText("${revealedCount}/${case.clues.size} EVIDENCE", style = geo(600, 8.sp, Orange, tracking = 0.8.sp))
                                }
                                Spacer(Modifier.height(14.dp))
                                case.hypotheses.forEachIndexed { index, hypothesis ->
                                    val value = posterior[index]
                                    val prior = case.priors[index]
                                    val delta = ((value - prior) * 100.0).roundToInt()
                                    val leader = index == posterior.indices.maxByOrNull { posterior[it] }
                                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Bottom) {
                                        BasicText(hypothesis.name.uppercase(Locale.US), Modifier.weight(1f), style = geo(700, 8.5.sp, ink, tracking = 0.4.sp), maxLines = 1)
                                        BasicText("${(value * 100.0).roundToInt()}%", style = sansNum(800, 17.sp, if (leader) Orange else ink))
                                    }
                                    Spacer(Modifier.height(2.dp))
                                    ErebusAnimatedBar(fraction = value.toFloat(), fillColor = if (leader) Orange else ink.copy(alpha = 0.52f), trackColor = ink.copy(alpha = 0.08f), height = 7.dp, label = "sr-post-$index")
                                    Spacer(Modifier.height(3.dp))
                                    BasicText(
                                        if (revealedCount == 0) "PRIOR  ·  ${(prior * 100.0).roundToInt()}%"
                                        else "CHANGE  ·  ${if (delta > 0) "+" else ""}$delta percentage points",
                                        style = geo(500, 7.5.sp, ink.copy(alpha = 0.48f), tracking = 0.6.sp),
                                    )
                                    if (index != case.hypotheses.lastIndex) Spacer(Modifier.height(11.dp))
                                }
                            }

                            Spacer(Modifier.height(12.dp))
                            BasicText("HOW TO READ: Higher % under a theory means this clue fits that theory well.", style = geo(600, 7.5.sp, ink.copy(alpha = 0.52f), tracking = 0.4.sp))

                            Spacer(Modifier.height(22.dp))
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                                BasicText("EVIDENCE LEDGER", style = geo(700, 10.sp, ink, tracking = 1.2.sp))
                                BasicText("${revealedCount} OF ${case.clues.size} OPEN", style = geo(600, 8.sp, Orange, tracking = 0.8.sp))
                            }
                            Spacer(Modifier.height(9.dp))
                            case.clues.forEachIndexed { index, clue ->
                                val opened = index < revealedCount
                                val next = index == revealedCount
                                Column(
                                    Modifier.fillMaxWidth().padding(bottom = 8.dp)
                                        .border(1.dp, if (opened) hair else if (next) Orange.copy(alpha = 0.85f) else hair.copy(alpha = 0.55f), RoundedCornerShape(10.dp))
                                        .padding(13.dp),
                                ) {
                                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                                        BasicText("RECORD  0${index + 1}", style = geo(700, 8.sp, if (opened || next) Orange else ink.copy(alpha = 0.45f), tracking = 1.sp))
                                        BasicText(if (opened) "DISCLOSED" else if (next) "READY" else "SEALED", style = geo(600, 7.5.sp, ink.copy(alpha = 0.48f), tracking = 0.7.sp))
                                    }
                                    Spacer(Modifier.height(7.dp))
                                    if (opened) {
                                        BasicText(clue.observation, style = sans(500, 13.sp, ink, line = 18.sp))
                                        Spacer(Modifier.height(6.dp))
                                        BasicText("MODEL INPUT  ·  P(RECORD | HYPOTHESIS)", style = geo(600, 7.sp, ink.copy(alpha = 0.48f), tracking = 0.45.sp))
                                        BasicText(
                                            case.hypotheses.mapIndexed { hypothesisIndex, hypothesis ->
                                                "${hypothesis.name}: ${(clue.likelihoods[hypothesisIndex] * 100.0).roundToInt()}%"
                                            }.joinToString("  /  "),
                                            style = sans(500, 9.sp, ink.copy(alpha = 0.62f), line = 13.sp),
                                        )
                                    } else if (next) {
                                        BasicText("The next observation is sealed. Open it and let the model update.", style = sans(400, 11.sp, ink.copy(alpha = 0.58f), line = 16.sp))
                                        Spacer(Modifier.height(9.dp))
                                        ArrowText(
                                            "DISCLOSE RECORD 0${index + 1}  →",
                                            Modifier.press("signal-reveal-$index") { revealedCount = (revealedCount + 1).coerceAtMost(case.clues.size) },
                                            style = geo(700, 9.sp, Orange, tracking = 0.9.sp),
                                        )
                                    } else {
                                        BasicText("Sealed until record 0$index is reviewed.", style = sans(400, 11.sp, ink.copy(alpha = 0.42f), line = 16.sp))
                                    }
                                }
                            }

                            if (complete) {
                                Spacer(Modifier.height(16.dp))
                                BasicText("YOUR FORECAST", style = geo(700, 10.sp, ink, tracking = 1.2.sp))
                                if (!submitted) {
                                    Spacer(Modifier.height(9.dp))
                                    case.hypotheses.forEachIndexed { index, hypothesis ->
                                        val chosen = selectedHypothesis == index
                                        Column(
                                            Modifier.fillMaxWidth().padding(bottom = 8.dp)
                                                .clip(RoundedCornerShape(10.dp))
                                                .background(if (chosen) Orange.copy(alpha = 0.10f) else Color.Transparent)
                                                .border(1.dp, if (chosen) Orange else hair, RoundedCornerShape(10.dp))
                                                .press("signal-pick-$index") { selectedHypothesis = index }
                                                .padding(13.dp),
                                        ) {
                                            BasicText(hypothesis.name, style = sans(700, 14.sp, ink))
                                            Spacer(Modifier.height(3.dp))
                                            BasicText(hypothesis.description, style = sans(400, 11.sp, ink.copy(alpha = 0.65f), line = 15.sp))
                                        }
                                    }
                                    Spacer(Modifier.height(10.dp))
                                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.Bottom) {
                                        BasicText("CONFIDENCE", style = geo(700, 8.5.sp, ink.copy(alpha = 0.55f), tracking = 0.9.sp))
                                        BasicText("${(confidence * 100f).roundToInt()}%", style = sansNum(800, 27.sp, Orange, tracking = (-1).sp))
                                    }
                                    Spacer(Modifier.height(8.dp))
                                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                                        BasicText(
                                            "−",
                                            Modifier.border(1.dp, hair, RoundedCornerShape(7.dp))
                                                .press("signal-confidence-down") { confidence = (confidence - 0.05f).coerceAtLeast(0.50f) }
                                                .padding(horizontal = 17.dp, vertical = 8.dp),
                                            style = sans(700, 18.sp, ink),
                                        )
                                        Box(Modifier.weight(1f).height(5.dp).clip(CircleShape).background(ink.copy(alpha = 0.10f))) {
                                            Box(Modifier.fillMaxWidth(((confidence - 0.5f) / 0.45f).coerceIn(0f, 1f)).fillMaxHeight().background(Orange))
                                        }
                                        BasicText(
                                            "+",
                                            Modifier.border(1.dp, hair, RoundedCornerShape(7.dp))
                                                .press("signal-confidence-up") { confidence = (confidence + 0.05f).coerceAtMost(0.95f) }
                                                .padding(horizontal = 17.dp, vertical = 8.dp),
                                            style = sans(700, 18.sp, ink),
                                        )
                                    }
                                    Spacer(Modifier.height(13.dp))
                                    val canSubmit = selectedHypothesis >= 0
                                    Box(
                                        Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp))
                                            .background(if (canSubmit) Orange else ink.copy(alpha = 0.10f))
                                            .press("signal-submit") { if (canSubmit) submitted = true }
                                            .padding(vertical = 14.dp),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        ArrowText(
                                            if (canSubmit) "LOCK FORECAST  →" else "SELECT A THEORY TO CONTINUE",
                                            style = geo(700, 10.sp, if (canSubmit) OnAccent else ink.copy(alpha = 0.45f), tracking = 1.sp),
                                        )
                                    }
                                } else {
                                    val loss = signalBrierScore(selectedHypothesis, confidence.toDouble(), case.truthIndex, case.hypotheses.size)
                                    val quality = (100.0 * (1.0 - loss / 2.0)).roundToInt()
                                    Spacer(Modifier.height(12.dp))
                                    Column(Modifier.fillMaxWidth().background(ink.copy(alpha = 0.045f)).border(1.dp, hair, RoundedCornerShape(10.dp)).padding(14.dp)) {
                                        BasicText("OUTCOME / CONFIDENCE REVIEW", style = geo(700, 8.sp, Orange, tracking = 1.1.sp))
                                        Spacer(Modifier.height(7.dp))
                                        BasicText(case.hypotheses[case.truthIndex].name.uppercase(Locale.US), style = sans(900, 23.sp, ink, tracking = (-0.8).sp, line = 24.sp))
                                        Spacer(Modifier.height(7.dp))
                                        BasicText(case.resolution, style = sans(400, 12.sp, ink.copy(alpha = 0.76f), line = 17.sp))
                                        val modelPick = posterior.indices.maxByOrNull { posterior[it] } ?: 0
                                        Spacer(Modifier.height(10.dp))
                                        BasicText(
                                            "MODEL POSTERIOR  ·  ${case.hypotheses[modelPick].name.uppercase(Locale.US)}  ${(posterior[modelPick] * 100.0).roundToInt()}%",
                                            style = geo(700, 8.sp, ink, tracking = 0.5.sp),
                                        )
                                        Spacer(Modifier.height(15.dp))
                                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.Bottom) {
                                            Column {
                                                BasicText("YOUR FORECAST", style = geo(600, 7.5.sp, ink.copy(alpha = 0.48f), tracking = 0.8.sp))
                                                BasicText("${case.hypotheses[selectedHypothesis].name} · ${(confidence * 100f).roundToInt()}%", style = sans(700, 12.sp, ink))
                                            }
                                            Column(horizontalAlignment = Alignment.End) {
                                                BasicText("BRIER LOSS", style = geo(600, 7.5.sp, ink.copy(alpha = 0.48f), tracking = 0.8.sp))
                                                BasicText(String.format(Locale.US, "%.3f", loss), style = sansNum(800, 20.sp, Orange))
                                            }
                                        }
                                        Spacer(Modifier.height(10.dp))
                                        BasicText("SINGLE-CASE QUALITY INDEX  ·  $quality / 100", style = geo(700, 8.sp, ink, tracking = 0.65.sp))
                                        Spacer(Modifier.height(15.dp))
                                        ArrowText(
                                            "NEXT CASE  →",
                                            Modifier.press("signal-next") { caseIndex = (caseIndex + 1) % SIGNAL_CASES.size },
                                            style = geo(700, 9.sp, Orange, tracking = 1.sp),
                                        )
                                    }
                                }
                            }
                        }

                        2 -> {
                            // ==================================================
                            // 3-PLAYER COMPETITIVE BAYESIAN DUEL
                            // ==================================================
                            Spacer(Modifier.height(18.dp))
                            val dCase = SIGNAL_CASES[duelCaseIdx.coerceIn(0, SIGNAL_CASES.lastIndex)]
                            val dPost = remember(duelCaseIdx, duelClues) { signalPosterior(dCase, duelClues) }

                            when (duelPhase) {
                                SignalDuelPhase.SETUP -> {
                                    Column(
                                        Modifier.fillMaxWidth()
                                            .clip(RoundedCornerShape(12.dp))
                                            .background(ink.copy(alpha = 0.045f))
                                            .border(1.dp, Orange.copy(alpha = 0.45f), RoundedCornerShape(12.dp))
                                            .tacticalFrame(bracketColor = Orange.copy(alpha = 0.65f))
                                            .padding(14.dp),
                                    ) {
                                        BasicText("3-PLAYER BAYESIAN DUEL", style = geo(800, 9.sp, Orange, tracking = 1.1.sp))
                                        Spacer(Modifier.height(5.dp))
                                        BasicText(
                                            "Three analysts inspect the evidence together, then each secretly locks a theory & confidence behind a privacy curtain. Lowest Brier loss wins!",
                                            style = sans(400, 12.sp, ink.copy(alpha = 0.78f), line = 17.sp),
                                        )
                                        Spacer(Modifier.height(14.dp))
                                        BasicText("1. SELECT 3 ANALYSTS (${duelPlayers.size}/3)", style = geo(700, 8.sp, ink.copy(alpha = 0.65f), tracking = 0.8.sp))
                                        Spacer(Modifier.height(6.dp))
                                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                                            ORDER.forEach { p ->
                                                val sel = p in duelPlayers
                                                Box(
                                                    Modifier.weight(1f).clip(RoundedCornerShape(7.dp))
                                                        .background(if (sel) Orange else ink.copy(alpha = 0.06f))
                                                        .border(1.dp, if (sel) Orange else hair, RoundedCornerShape(7.dp))
                                                        .press("sr-3p-pl-$p") {
                                                            duelPlayers = when {
                                                                sel && duelPlayers.size > 1 -> duelPlayers - p
                                                                !sel && duelPlayers.size < 3 -> duelPlayers + p
                                                                !sel -> duelPlayers.drop(1) + p
                                                                else -> duelPlayers
                                                            }
                                                        }
                                                        .padding(vertical = 9.dp),
                                                    contentAlignment = Alignment.Center,
                                                ) {
                                                    BasicText(p, style = geo(800, 8.5.sp, if (sel) OnAccent else ink))
                                                }
                                            }
                                        }
                                        Spacer(Modifier.height(12.dp))
                                        BasicText("2. MATCH FORMAT", style = geo(700, 8.sp, ink.copy(alpha = 0.65f), tracking = 0.8.sp))
                                        Spacer(Modifier.height(6.dp))
                                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                            listOf(true to "3-CASE SERIES", false to "SINGLE CASE").forEach { (isSer, lbl) ->
                                                val active = duelSeriesMode == isSer
                                                Box(
                                                    Modifier.weight(1f).clip(RoundedCornerShape(7.dp))
                                                        .background(if (active) ink else ink.copy(alpha = 0.06f))
                                                        .press("sr-3p-fmt-$isSer") { duelSeriesMode = isSer }
                                                        .padding(vertical = 9.dp),
                                                    contentAlignment = Alignment.Center,
                                                ) {
                                                    BasicText(lbl, style = geo(700, 8.sp, if (active) bg else ink))
                                                }
                                            }
                                        }
                                        Spacer(Modifier.height(14.dp))
                                        val ok = duelPlayers.size == 3
                                        Box(
                                            Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp))
                                                .background(if (ok) Orange else ink.copy(alpha = 0.14f))
                                                .press("sr-3p-launch") {
                                                    if (ok) {
                                                        duelCaseIdx = 0
                                                        duelClues = 0
                                                        duelTurn = 0
                                                        currentRoundForecasts = emptyList()
                                                        seriesRounds = emptyList()
                                                        duelPhase = SignalDuelPhase.EVIDENCE
                                                    }
                                                }
                                                .padding(vertical = 12.dp),
                                            contentAlignment = Alignment.Center,
                                        ) {
                                            BasicText(
                                                if (ok) "START 3-PLAYER DUEL →" else "PICK EXACTLY 3 ANALYSTS",
                                                style = geo(800, 9.sp, if (ok) OnAccent else ink.copy(alpha = 0.5f), tracking = 0.9.sp),
                                            )
                                        }
                                    }
                                }

                                SignalDuelPhase.EVIDENCE -> {
                                    BasicText("ROUND ${duelCaseIdx + 1} · SHARED EVIDENCE BRIEFING", style = geo(800, 8.5.sp, Orange, tracking = 1.sp))
                                    Spacer(Modifier.height(4.dp))
                                    BasicText(dCase.title, style = sans(900, 26.sp, ink, tracking = (-0.9).sp))
                                    Spacer(Modifier.height(6.dp))
                                    BasicText(dCase.brief, style = sans(400, 12.5.sp, ink.copy(alpha = 0.78f), line = 18.sp))
                                    Spacer(Modifier.height(12.dp))

                                    Column(Modifier.fillMaxWidth().border(1.dp, hair, RoundedCornerShape(10.dp)).padding(12.dp)) {
                                        BasicText("LIVE POSTERIOR (${duelClues}/${dCase.clues.size} CLUES)", style = geo(700, 8.sp, Orange))
                                        Spacer(Modifier.height(8.dp))
                                        dCase.hypotheses.forEachIndexed { i, h ->
                                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                                BasicText(h.name, style = sans(700, 12.sp, ink))
                                                BasicText("${(dPost[i] * 100.0).roundToInt()}%", style = sansNum(800, 14.sp, Orange))
                                            }
                                            ErebusAnimatedBar(fraction = dPost[i].toFloat(), fillColor = Orange, trackColor = ink.copy(alpha = 0.08f), height = 5.dp, label = "sr3-bar-$i")
                                            Spacer(Modifier.height(6.dp))
                                        }
                                    }
                                    Spacer(Modifier.height(10.dp))
                                    dCase.clues.forEachIndexed { idx, clue ->
                                        val opened = idx < duelClues
                                        val next = idx == duelClues
                                        Box(
                                            Modifier.fillMaxWidth().padding(vertical = 3.dp)
                                                .clip(RoundedCornerShape(8.dp))
                                                .border(1.dp, if (next) Orange else hair, RoundedCornerShape(8.dp))
                                                .padding(11.dp),
                                        ) {
                                            if (opened) {
                                                BasicText("0${idx + 1}: ${clue.observation}", style = sans(500, 12.sp, ink, line = 17.sp))
                                            } else if (next) {
                                                ArrowText(
                                                    "DISCLOSE RECORD 0${idx + 1} FOR ALL 3 PLAYERS  →",
                                                    Modifier.press("sr3-open-$idx") { duelClues = idx + 1 },
                                                    style = geo(700, 8.5.sp, Orange),
                                                )
                                            } else {
                                                BasicText("RECORD 0${idx + 1} · SEALED", style = geo(600, 7.5.sp, ink.copy(alpha = 0.45f)))
                                            }
                                        }
                                    }
                                    Spacer(Modifier.height(14.dp))
                                    Box(
                                        Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp))
                                            .background(if (duelClues > 0) Orange else ink.copy(alpha = 0.14f))
                                            .press("sr3-begin-lock") {
                                                if (duelClues > 0) {
                                                    duelTurn = 0
                                                    currentRoundForecasts = emptyList()
                                                    duelPhase = SignalDuelPhase.CURTAIN
                                                }
                                            }
                                            .padding(vertical = 12.dp),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        BasicText(
                                            if (duelClues > 0) "START SECRET 3-PLAYER LOCK-IN →" else "OPEN AT LEAST 1 RECORD FIRST",
                                            style = geo(800, 8.5.sp, if (duelClues > 0) OnAccent else ink.copy(alpha = 0.5f)),
                                        )
                                    }
                                }

                                SignalDuelPhase.CURTAIN -> {
                                    val analyst = duelPlayers.getOrElse(duelTurn) { "P1" }
                                    Column(
                                        Modifier.fillMaxWidth()
                                            .clip(RoundedCornerShape(12.dp))
                                            .background(ink)
                                            .padding(18.dp),
                                        horizontalAlignment = Alignment.CenterHorizontally,
                                    ) {
                                        BasicText("PRIVACY CURTAIN  ·  ANALYST ${duelTurn + 1} OF 3", style = geo(700, 8.sp, Orange, tracking = 1.1.sp))
                                        Spacer(Modifier.height(8.dp))
                                        BasicText("PASS PHONE TO $analyst", style = sans(900, 26.sp, bg, tracking = (-0.8).sp))
                                        Spacer(Modifier.height(6.dp))
                                        BasicText(
                                            "Others look away. Lock your theory & confidence secretly — nobody sees your pick until all 3 submit.",
                                            style = sans(400, 12.sp, bg.copy(alpha = 0.78f), line = 17.sp),
                                        )
                                        Spacer(Modifier.height(16.dp))
                                        Box(
                                            Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).background(Orange)
                                                .press("sr3-reveal-pad") {
                                                    duelPick = -1
                                                    duelConf = 0.70f
                                                    duelPhase = SignalDuelPhase.LOCK_PAD
                                                }
                                                .padding(vertical = 12.dp),
                                            contentAlignment = Alignment.Center,
                                        ) {
                                            BasicText("I AM $analyst — OPEN LOCK PAD →", style = geo(800, 9.sp, OnAccent, tracking = 0.9.sp))
                                        }
                                    }
                                }

                                SignalDuelPhase.LOCK_PAD -> {
                                    val analyst = duelPlayers.getOrElse(duelTurn) { "P1" }
                                    BasicText("SECRET LOCK-IN  ·  $analyst", style = geo(800, 9.sp, Orange, tracking = 1.sp))
                                    Spacer(Modifier.height(4.dp))
                                    BasicText(dCase.title, style = sans(800, 19.sp, ink))
                                    Spacer(Modifier.height(10.dp))
                                    dCase.hypotheses.forEachIndexed { idx, hyp ->
                                        val sel = duelPick == idx
                                        Column(
                                            Modifier.fillMaxWidth().padding(bottom = 7.dp)
                                                .clip(RoundedCornerShape(9.dp))
                                                .background(if (sel) Orange.copy(alpha = 0.12f) else Color.Transparent)
                                                .border(1.dp, if (sel) Orange else hair, RoundedCornerShape(9.dp))
                                                .press("sr3-pick-$idx") { duelPick = idx }
                                                .padding(12.dp),
                                        ) {
                                            BasicText(hyp.name, style = sans(700, 13.5.sp, ink))
                                            BasicText(hyp.description, style = sans(400, 11.sp, ink.copy(alpha = 0.65f)))
                                        }
                                    }
                                    Spacer(Modifier.height(8.dp))
                                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                                        BasicText("CONFIDENCE: ${(duelConf * 100f).roundToInt()}%", style = geo(800, 9.sp, Orange))
                                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                            BasicText("−", Modifier.border(1.dp, hair, RoundedCornerShape(6.dp)).press("sr3-cd") { duelConf = (duelConf - 0.05f).coerceAtLeast(0.50f) }.padding(horizontal = 16.dp, vertical = 6.dp), style = sans(800, 17.sp, ink))
                                            BasicText("+", Modifier.border(1.dp, hair, RoundedCornerShape(6.dp)).press("sr3-cu") { duelConf = (duelConf + 0.05f).coerceAtMost(0.95f) }.padding(horizontal = 16.dp, vertical = 6.dp), style = sans(800, 17.sp, ink))
                                        }
                                    }
                                    Spacer(Modifier.height(14.dp))
                                    Box(
                                        Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp))
                                            .background(if (duelPick >= 0) Orange else ink.copy(alpha = 0.12f))
                                            .press("sr3-lock-submit") {
                                                if (duelPick >= 0) {
                                                    val f = SignalDuelEngine.scoreForecast(analyst, duelPick, duelConf.toDouble(), dCase)
                                                    val nextList = currentRoundForecasts + f
                                                    currentRoundForecasts = nextList
                                                    if (duelTurn + 1 < duelPlayers.size) {
                                                        duelTurn++
                                                        duelPhase = SignalDuelPhase.CURTAIN
                                                    } else {
                                                        seriesRounds = seriesRounds + listOf(nextList)
                                                        duelPhase = SignalDuelPhase.ROUND_RESULTS
                                                    }
                                                }
                                            }
                                            .padding(vertical = 12.dp),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        BasicText(
                                            if (duelPick >= 0) "LOCK $analyst'S FORECAST →" else "PICK A THEORY FIRST",
                                            style = geo(800, 9.sp, if (duelPick >= 0) OnAccent else ink.copy(alpha = 0.45f)),
                                        )
                                    }
                                }

                                SignalDuelPhase.ROUND_RESULTS -> {
                                    val ranked = remember(currentRoundForecasts) { SignalDuelEngine.rankRound(currentRoundForecasts) }
                                    Column(
                                        Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
                                            .background(ink.copy(alpha = 0.045f))
                                            .border(1.dp, Orange, RoundedCornerShape(12.dp))
                                            .padding(14.dp),
                                    ) {
                                        BasicText("TRUTH REVEALED  ·  ROUND ${duelCaseIdx + 1}", style = geo(800, 8.5.sp, Orange, tracking = 1.sp))
                                        Spacer(Modifier.height(4.dp))
                                        BasicText(dCase.hypotheses[dCase.truthIndex].name.uppercase(Locale.US), style = sans(900, 22.sp, ink))
                                        Spacer(Modifier.height(5.dp))
                                        BasicText(dCase.resolution, style = sans(400, 11.5.sp, ink.copy(alpha = 0.78f), line = 16.sp))
                                        Spacer(Modifier.height(12.dp))

                                        ranked.forEachIndexed { idx, f ->
                                            val win = idx == 0
                                            Row(
                                                Modifier.fillMaxWidth().padding(vertical = 3.dp)
                                                    .clip(RoundedCornerShape(8.dp))
                                                    .background(if (win) Orange.copy(alpha = 0.14f) else bg)
                                                    .border(1.dp, if (win) Orange else hair, RoundedCornerShape(8.dp))
                                                    .padding(10.dp),
                                                horizontalArrangement = Arrangement.SpaceBetween,
                                                verticalAlignment = Alignment.CenterVertically,
                                            ) {
                                                Column(Modifier.weight(1f)) {
                                                    BasicText("#${idx + 1}  ${f.player}", style = sans(900, 14.sp, if (win) Orange else ink))
                                                    BasicText(
                                                        "${dCase.hypotheses[f.hypothesisIndex].name} · ${(f.confidence * 100.0).roundToInt()}%",
                                                        style = sans(500, 11.sp, ink.copy(alpha = 0.72f)),
                                                    )
                                                }
                                                Column(horizontalAlignment = Alignment.End) {
                                                    BasicText("${f.qualityIndex}/100", style = sansNum(900, 16.sp, if (win) Orange else ink))
                                                    BasicText("Brier ${String.format(Locale.US, "%.3f", f.brierLoss)}", style = geo(600, 7.sp, ink.copy(alpha = 0.55f)))
                                                }
                                            }
                                        }

                                        Spacer(Modifier.height(14.dp))
                                        val hasMore = duelSeriesMode && duelCaseIdx + 1 < SIGNAL_CASES.size
                                        Box(
                                            Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).background(Orange)
                                                .press("sr3-next-round") {
                                                    if (hasMore) {
                                                        duelCaseIdx++
                                                        duelClues = 0
                                                        duelTurn = 0
                                                        currentRoundForecasts = emptyList()
                                                        duelPhase = SignalDuelPhase.EVIDENCE
                                                    } else {
                                                        duelPhase = SignalDuelPhase.SERIES_PODIUM
                                                    }
                                                }
                                                .padding(vertical = 12.dp),
                                            contentAlignment = Alignment.Center,
                                        ) {
                                            BasicText(
                                                if (hasMore) "NEXT CASE (ROUND ${duelCaseIdx + 2}/3) →" else "VIEW FINAL 3P STANDINGS →",
                                                style = geo(800, 9.sp, OnAccent, tracking = 0.9.sp),
                                            )
                                        }
                                    }
                                }

                                SignalDuelPhase.SERIES_PODIUM -> {
                                    val standings = remember(seriesRounds, duelPlayers) { SignalDuelEngine.rankSeries(seriesRounds, duelPlayers) }
                                    Column(
                                        Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
                                            .background(ink.copy(alpha = 0.045f))
                                            .border(1.dp, Orange, RoundedCornerShape(12.dp))
                                            .tacticalFrame(bracketColor = Orange)
                                            .padding(16.dp),
                                    ) {
                                        BasicText("3-PLAYER CALIBRATION CHAMPIONSHIP", style = geo(800, 8.5.sp, Orange, tracking = 1.sp))
                                        Spacer(Modifier.height(4.dp))
                                        BasicText("${standings.firstOrNull()?.first ?: "-"} TOPS THE SIGNAL ROOM", style = sans(900, 23.sp, ink))
                                        Spacer(Modifier.height(12.dp))
                                        standings.forEachIndexed { idx, (player, avgQ, avgLoss) ->
                                            val win = idx == 0
                                            Row(
                                                Modifier.fillMaxWidth().padding(vertical = 4.dp)
                                                    .clip(RoundedCornerShape(8.dp))
                                                    .background(if (win) Orange.copy(alpha = 0.16f) else bg)
                                                    .border(1.dp, if (win) Orange else hair, RoundedCornerShape(8.dp))
                                                    .padding(12.dp),
                                                horizontalArrangement = Arrangement.SpaceBetween,
                                                verticalAlignment = Alignment.CenterVertically,
                                            ) {
                                                BasicText("#${idx + 1}  $player", style = sans(900, 16.sp, if (win) Orange else ink))
                                                Column(horizontalAlignment = Alignment.End) {
                                                    BasicText("$avgQ / 100 AVG", style = sansNum(900, 16.sp, if (win) Orange else ink))
                                                    BasicText("Avg Brier ${String.format(Locale.US, "%.3f", avgLoss)}", style = geo(600, 7.5.sp, ink.copy(alpha = 0.6f)))
                                                }
                                            }
                                        }
                                        Spacer(Modifier.height(14.dp))
                                        Box(
                                            Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).background(Orange)
                                                .press("sr3-restart") { duelPhase = SignalDuelPhase.SETUP }
                                                .padding(vertical = 11.dp),
                                            contentAlignment = Alignment.Center,
                                        ) {
                                            BasicText("NEW 3-PLAYER DUEL →", style = geo(800, 8.5.sp, OnAccent, tracking = 0.9.sp))
                                        }
                                    }
                                }
                            }
                        }

                        else -> {
                            // ==================================================
                            // SIGNAL ROOM 2.0 LAB
                            // ==================================================
                            Spacer(Modifier.height(20.dp))
                            SignalRoomV2Panel(me = me)
                        }
                    }
                }
            }
            Spacer(Modifier.height(36.dp))
        }
        BackPill(onBack, Modifier.align(Alignment.BottomStart))
    }
}
