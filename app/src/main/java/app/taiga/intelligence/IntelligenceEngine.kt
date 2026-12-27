package app.taiga.intelligence

import app.taiga.GAME_META
import app.taiga.LoggedMatch
import app.taiga.MemberOutcome
import app.taiga.ORDER
import app.taiga.PROFILES
import app.taiga.analyzeMember
import app.taiga.winnersOf
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sqrt

data class RivalMatchupStat(
    val opponentId: String,
    val sharedMatches: Int,
    val winsAhead: Int,
    val lossesBehind: Int,
    val ties: Int,
    val nextMatchWinProb: Double,
    val uncertaintyMargin: Double,
)

data class GeneratedAgentBrief(
    val report: AgentAnalysisReport,
    val validation: ReportValidationResult,
    val cacheKey: String,
    val headlineMetricLabel: String,
    val headlineMetricValue: String,
    val rivalMatchups: List<RivalMatchupStat> = emptyList(),
)

private fun evidenceRef(m: LoggedMatch): String = "${m.game}:${m.id}"

private fun participantsOf(m: LoggedMatch): Set<String> {
    val winners = m.winner.split('&', ',').map { it.trim() }
    return (m.scores.keys + m.order + winners).filter { it in ORDER }.toSet()
}

private fun outcomeFor(playerId: String, m: LoggedMatch): MemberOutcome? {
    val winners = winnersOf(m).toSet()
    if (winners.isEmpty()) return null
    return when {
        playerId !in winners -> MemberOutcome.LOSS
        winners.size > 1 -> MemberOutcome.DRAW
        else -> MemberOutcome.WIN
    }
}

/** Compares [playerId] vs [opponentId] in a shared match: +1 ahead, -1 behind, 0 tie/undecided. */
private fun headToHeadCompare(playerId: String, opponentId: String, m: LoggedMatch): Int {
    if (m.order.contains(playerId) && m.order.contains(opponentId)) {
        val pi = m.order.indexOf(playerId)
        val oi = m.order.indexOf(opponentId)
        return when {
            pi < oi -> 1
            pi > oi -> -1
            else -> 0
        }
    }
    val ps = m.scores[playerId]
    val os = m.scores[opponentId]
    if (ps != null && os != null) {
        return when {
            ps > os -> 1
            ps < os -> -1
            else -> 0
        }
    }
    val winners = winnersOf(m).toSet()
    if (winners.isNotEmpty()) {
        val pWon = playerId in winners
        val oWon = opponentId in winners
        return when {
            pWon && !oWon -> 1
            !pWon && oWon -> -1
            else -> 0
        }
    }
    return 0
}

fun computeRivalMatchups(
    playerId: String,
    history: List<LoggedMatch>,
): List<RivalMatchupStat> {
    val member = analyzeMember(playerId, history)
    val baseRate = (member.wins + 0.5 * member.draws + 1.0) / (member.decisiveResults + 2.0)

    return ORDER.filter { it != playerId }.map { rival ->
        val shared = history.filter { m ->
            val p = participantsOf(m)
            playerId in p && rival in p
        }
        var ahead = 0
        var behind = 0
        var ties = 0
        shared.forEach { m ->
            when (headToHeadCompare(playerId, rival, m)) {
                1 -> ahead++
                -1 -> behind++
                else -> ties++
            }
        }
        val decided = ahead + behind
        val h2hSmoothed = (ahead + 1.0) / (decided + 2.0)
        val blended = (0.60 * h2hSmoothed + 0.40 * baseRate).coerceIn(0.05, 0.95)
        val margin = (0.50 / sqrt((decided + 1).toDouble())).coerceIn(0.08, 0.35)
        RivalMatchupStat(
            opponentId = rival,
            sharedMatches = shared.size,
            winsAhead = ahead,
            lossesBehind = behind,
            ties = ties,
            nextMatchWinProb = blended,
            uncertaintyMargin = margin,
        )
    }.sortedByDescending { it.sharedMatches }
}

/**
 * Generates a genuinely distinct, evidence-backed, schema-validated brief for each of the
 * five Intelligence Division agents directly from TAIGA's canonical match archive.
 */
fun generateDeterministicAgentBrief(
    agent: IntelligenceAgent,
    playerId: String,
    history: List<LoggedMatch>,
    generatedAt: Long = System.currentTimeMillis().coerceAtLeast(1L),
): GeneratedAgentBrief? {
    require(playerId in ORDER) { "Unknown TAIGA member: $playerId" }
    val playerMatches = history
        .filter { playerId in participantsOf(it) }
        .sortedBy { it.at }

    if (playerMatches.isEmpty()) return null

    val member = analyzeMember(playerId, history)
    val allEvidenceIds = playerMatches.map(::evidenceRef).distinct()
    val validEvidenceSet = allEvidenceIds.toSet()
    val recentEvidence = allEvidenceIds.takeLast(5)
    val matchups = computeRivalMatchups(playerId, history)
    val profile = PROFILES[playerId]
    val titleCount = profile?.shelves?.sumOf { it.seasons.size } ?: 0
    val ratePct = member.resultRate?.let { "${(it * 100f).roundToInt()}%" } ?: "N/A"
    val best = member.strongestGame
    val weakest = member.games.filter { it.decisiveResults >= 2 && it.resultRate != null }
        .minByOrNull { it.resultRate ?: 1f }

    val chronologicalOutcomes = playerMatches.mapNotNull { m ->
        outcomeFor(playerId, m)?.let { m to it }
    }

    val findings: List<IntelligenceFinding>
    val summary: String
    val headlineLabel: String
    val headlineValue: String
    val limitations = mutableListOf(
        "Computed deterministically from TAIGA archive records (no LLM hallucination risk).",
    )
    if (member.decisiveResults < 5) {
        limitations += "Low sample size (${member.decisiveResults} decisive results); treat rates as provisional."
    }

    when (agent) {
        IntelligenceAgent.STRATEGIST -> {
            val ludoMatches = playerMatches.filter { it.game == "ludo" }
            val avgLudoPts = ludoMatches.mapNotNull { it.scores[playerId] }.takeIf { it.isNotEmpty() }?.average()
            val poolMatches = playerMatches.filter { it.game == "pool" }
            val totalPoolFrames = poolMatches.sumOf { it.scores[playerId] ?: 0 }

            headlineLabel = "TOP DISCIPLINE"
            headlineValue = best?.gameName?.uppercase(Locale.US) ?: "BUILDING"

            summary = buildString {
                append("$playerId has logged ${member.appearances} appearances across ${member.gamesTracked} disciplines")
                if (best != null) {
                    append(", converting best in ${best.gameName} (${((best.resultRate ?: 0f) * 100f).roundToInt()}%).")
                } else {
                    append(".")
                }
            }

            findings = buildList {
                if (best != null) {
                    val ev = playerMatches.filter { it.game == best.gameKey }.takeLast(4).map(::evidenceRef)
                    add(
                        IntelligenceFinding(
                            claim = "Primary tactical edge sits in ${best.gameName}: ${best.wins}W-${best.draws}D-${best.losses}L (${((best.resultRate ?: 0f) * 100f).roundToInt()}% normalized efficiency).",
                            evidenceIds = ev.ifEmpty { recentEvidence },
                            confidence = if (best.decisiveResults >= 5) 0.84 else 0.58,
                            observationCount = best.appearances.coerceAtLeast(1),
                            gameKey = best.gameKey,
                        ),
                    )
                }
                if (avgLudoPts != null) {
                    add(
                        IntelligenceFinding(
                            claim = "Ludo scoring efficiency averages ${String.format(Locale.US, "%.2f", avgLudoPts)} pts/matchday across ${ludoMatches.size} logged matchdays.",
                            evidenceIds = ludoMatches.takeLast(4).map(::evidenceRef),
                            confidence = 0.80,
                            observationCount = ludoMatches.size,
                            gameKey = "ludo",
                        ),
                    )
                }
                if (poolMatches.isNotEmpty()) {
                    val avgFrames = totalPoolFrames.toDouble() / poolMatches.size
                    add(
                        IntelligenceFinding(
                            claim = "Cutthroat Pool output totals $totalPoolFrames frames across ${poolMatches.size} sessions (${String.format(Locale.US, "%.1f", avgFrames)} frames/session).",
                            evidenceIds = poolMatches.takeLast(4).map(::evidenceRef),
                            confidence = 0.78,
                            observationCount = poolMatches.size,
                            gameKey = "pool",
                        ),
                    )
                }
                if (weakest != null && weakest.gameKey != best?.gameKey) {
                    val ev = playerMatches.filter { it.game == weakest.gameKey }.takeLast(3).map(::evidenceRef)
                    add(
                        IntelligenceFinding(
                            claim = "Highest tactical upside for improvement is ${weakest.gameName}, currently at ${((weakest.resultRate ?: 0f) * 100f).roundToInt()}% across ${weakest.decisiveResults} results.",
                            evidenceIds = ev.ifEmpty { recentEvidence },
                            confidence = 0.72,
                            observationCount = weakest.appearances.coerceAtLeast(1),
                            gameKey = weakest.gameKey,
                        ),
                    )
                }
                if (isEmpty()) {
                    add(
                        IntelligenceFinding(
                            claim = "$playerId recorded ${member.appearances} total appearances; log more decisive fixtures to isolate tactical leverage points.",
                            evidenceIds = recentEvidence,
                            confidence = 0.50,
                            observationCount = member.appearances,
                        ),
                    )
                }
            }
        }

        IntelligenceAgent.STATISTICIAN -> {
            var curStreak = 0
            var bestWinStreak = 0
            chronologicalOutcomes.forEach { (_, out) ->
                if (out == MemberOutcome.WIN) {
                    curStreak++
                    if (curStreak > bestWinStreak) bestWinStreak = curStreak
                } else {
                    curStreak = 0
                }
            }
            headlineLabel = "RESULT RATE"
            headlineValue = ratePct

            summary = "$playerId stands at ${member.wins}W-${member.draws}D-${member.losses}L ($ratePct normalized) across ${member.decisiveResults} decisive archive records, with $titleCount recorded championship titles."
            findings = listOf(
                IntelligenceFinding(
                    claim = "Overall decisive conversion is $ratePct (${member.wins} wins, ${member.draws} draws, ${member.losses} losses in ${member.appearances} total appearances).",
                    evidenceIds = recentEvidence,
                    confidence = if (member.decisiveResults >= 10) 0.92 else 0.70,
                    observationCount = member.decisiveResults.coerceAtLeast(1),
                ),
                IntelligenceFinding(
                    claim = "Longest recorded winning run in the archive is $bestWinStreak consecutive decisive victories; cabinet holds $titleCount titles.",
                    evidenceIds = chronologicalOutcomes.takeLast(5).map { evidenceRef(it.first) }.ifEmpty { recentEvidence },
                    confidence = 0.90,
                    observationCount = chronologicalOutcomes.size.coerceAtLeast(1),
                ),
            )
        }

        IntelligenceAgent.PSYCHOLOGIST -> {
            // Strictly observable behavioral stability & bounce-back metrics (zero diagnoses).
            var postLossOpportunities = 0
            var postLossRecoveries = 0
            val recoveryEvidence = mutableListOf<String>()
            for (i in 0 until chronologicalOutcomes.lastIndex) {
                if (chronologicalOutcomes[i].second == MemberOutcome.LOSS) {
                    postLossOpportunities++
                    val next = chronologicalOutcomes[i + 1]
                    if (next.second == MemberOutcome.WIN || next.second == MemberOutcome.DRAW) {
                        postLossRecoveries++
                        recoveryEvidence += evidenceRef(next.first)
                    }
                }
            }

            val split = chronologicalOutcomes.size / 2
            val earlyHalf = chronologicalOutcomes.take(split)
            val lateHalf = chronologicalOutcomes.drop(split)
            fun halfRate(slice: List<Pair<LoggedMatch, MemberOutcome>>): Double? {
                if (slice.isEmpty()) return null
                val score = slice.sumOf { if (it.second == MemberOutcome.WIN) 1.0 else if (it.second == MemberOutcome.DRAW) 0.5 else 0.0 }
                return score / slice.size
            }
            val earlyRate = halfRate(earlyHalf)
            val lateRate = halfRate(lateHalf)
            val recoveryPct = if (postLossOpportunities > 0) ((postLossRecoveries.toDouble() / postLossOpportunities) * 100.0).roundToInt() else null

            headlineLabel = "BOUNCE-BACK RATE"
            headlineValue = recoveryPct?.let { "$it%" } ?: "N/A"

            summary = "Observable pattern review for $playerId across ${chronologicalOutcomes.size} ordered decisive results (strictly behavioral metrics; no clinical inference)."
            limitations += "Psychologist scope is strictly limited to observable match sequences and never infers private mental states."

            findings = buildList {
                if (recoveryPct != null) {
                    add(
                        IntelligenceFinding(
                            claim = "Observable post-loss bounce-back rate is $recoveryPct% ($postLossRecoveries wins/draws in $postLossOpportunities matches immediately following a loss).",
                            evidenceIds = recoveryEvidence.takeLast(4).ifEmpty { recentEvidence },
                            confidence = if (postLossOpportunities >= 4) 0.78 else 0.52,
                            observationCount = postLossOpportunities,
                        ),
                    )
                }
                if (earlyRate != null && lateRate != null) {
                    val deltaPp = ((lateRate - earlyRate) * 100.0).roundToInt()
                    val trendWord = when {
                        deltaPp >= 8 -> "upward trajectory (+${deltaPp}pp)"
                        deltaPp <= -8 -> "downward drift (${deltaPp}pp)"
                        else -> "steady consistency (${if (deltaPp >= 0) "+" else ""}${deltaPp}pp)"
                    }
                    add(
                        IntelligenceFinding(
                            claim = "Form stability between early half (${(earlyRate * 100).roundToInt()}%) and recent half (${(lateRate * 100).roundToInt()}%) shows $trendWord.",
                            evidenceIds = recentEvidence,
                            confidence = if (chronologicalOutcomes.size >= 8) 0.76 else 0.50,
                            observationCount = chronologicalOutcomes.size,
                        ),
                    )
                }
                if (isEmpty()) {
                    add(
                        IntelligenceFinding(
                            claim = "Fewer than 2 ordered decisive records exist for $playerId; behavioral sequence tracking needs more matches.",
                            evidenceIds = recentEvidence,
                            confidence = 0.45,
                            observationCount = member.appearances,
                        ),
                    )
                }
            }
        }

        IntelligenceAgent.SCOUT -> {
            val toughest = matchups.filter { it.sharedMatches > 0 }.minByOrNull { it.nextMatchWinProb }
            val bestMatchup = matchups.filter { it.sharedMatches > 0 }.maxByOrNull { it.nextMatchWinProb }

            headlineLabel = "TOUGHEST RIVAL"
            headlineValue = toughest?.opponentId ?: "NONE"

            summary = if (toughest != null) {
                "Scouting ledger across ${matchups.sumOf { it.sharedMatches }} shared head-to-head appearances flags ${toughest.opponentId} as $playerId's toughest opponent (${toughest.winsAhead} ahead, ${toughest.lossesBehind} behind)."
            } else {
                "No shared head-to-head matchups recorded for $playerId yet."
            }

            findings = matchups.filter { it.sharedMatches > 0 }.map { m ->
                val sharedEv = playerMatches.filter { m.opponentId in participantsOf(it) }.takeLast(4).map(::evidenceRef)
                val edge = m.winsAhead - m.lossesBehind
                val relation = when {
                    edge > 0 -> "leads"
                    edge < 0 -> "trails"
                    else -> "is dead even with"
                }
                IntelligenceFinding(
                    claim = "vs ${m.opponentId}: $playerId $relation ${m.winsAhead}-${m.lossesBehind} (${m.ties} ties) across ${m.sharedMatches} shared games.",
                    evidenceIds = sharedEv.ifEmpty { recentEvidence },
                    confidence = if (m.sharedMatches >= 5) 0.85 else 0.58,
                    observationCount = m.sharedMatches,
                )
            }.ifEmpty {
                listOf(
                    IntelligenceFinding(
                        claim = "No shared matches found against other TAIGA members yet.",
                        evidenceIds = recentEvidence,
                        confidence = 0.45,
                        observationCount = 1,
                    ),
                )
            }
            if (bestMatchup != null && bestMatchup.opponentId != toughest?.opponentId) {
                limitations += "Most favourable recorded matchup is currently ${bestMatchup.opponentId} (${bestMatchup.winsAhead}-${bestMatchup.lossesBehind})."
            }
        }

        IntelligenceAgent.FORECASTER -> {
            val topRival = matchups.firstOrNull { it.sharedMatches > 0 } ?: matchups.first()
            val avgWinProb = if (matchups.isNotEmpty()) matchups.map { it.nextMatchWinProb }.average() else 0.50

            headlineLabel = "NEXT WIN ODDS"
            headlineValue = "${(avgWinProb * 100.0).roundToInt()}%"

            summary = "Blended empirical forecast gives $playerId an average ${(avgWinProb * 100.0).roundToInt()}% head-to-head win projection across the field, anchored by Laplace-smoothed H2H and overall form."
            limitations += "Probabilities use Laplace smoothing over historical TAIGA logs and carry explicit ± uncertainty bands; lock predictions in Signal Room 2.0 to score Brier calibration."

            findings = matchups.map { m ->
                val sharedEv = playerMatches.filter { m.opponentId in participantsOf(it) }.takeLast(3).map(::evidenceRef)
                val pct = (m.nextMatchWinProb * 100.0).roundToInt()
                val band = (m.uncertaintyMargin * 100.0).roundToInt()
                IntelligenceFinding(
                    claim = "Projected win probability vs ${m.opponentId}: $pct% (±$band% uncertainty; based on ${m.sharedMatches} shared games + overall form).",
                    evidenceIds = sharedEv.ifEmpty { recentEvidence },
                    confidence = (1.0 - m.uncertaintyMargin).coerceIn(0.40, 0.90),
                    observationCount = (m.sharedMatches + member.decisiveResults).coerceAtLeast(1),
                )
            }
        }
    }

    val report = AgentAnalysisReport(
        agent = agent,
        subjectPlayerId = playerId,
        matchId = allEvidenceIds.lastOrNull(),
        summary = summary,
        findings = findings,
        limitations = limitations,
        generatedAt = generatedAt,
        modelVersion = "erebus-deterministic-v1",
    )

    val validation = validateAgentReport(report, validEvidenceSet, ORDER.toSet())
    val cacheKey = buildIntelligenceCacheKey(
        subjectPlayerId = playerId,
        sourceRecordIds = allEvidenceIds,
        agent = agent,
        task = "dossier-brief",
        promptVersion = "v1",
        schemaVersion = "v1",
        modelVersion = report.modelVersion,
    )

    return GeneratedAgentBrief(
        report = report,
        validation = validation,
        cacheKey = cacheKey,
        headlineMetricLabel = headlineLabel,
        headlineMetricValue = headlineValue,
        rivalMatchups = matchups,
    )
}
