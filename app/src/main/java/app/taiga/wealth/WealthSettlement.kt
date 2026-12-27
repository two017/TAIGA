package app.taiga.wealth

import app.taiga.GAME_META
import app.taiga.LoggedMatch
import app.taiga.ScoreMode

enum class MatchVerificationStatus {
    /** Emitted by an authoritative in-app engine or verified server record. */
    VERIFIED_IN_APP,

    /** Manually logged or imported match explicitly confirmed by at least one peer opponent. */
    PEER_CONFIRMED,

    /** Single-member manual submission without peer confirmation; cannot mint authoritative TGC. */
    UNVERIFIED_MANUAL,

    /** External auto-logged session (e.g. bloob.io) still eligible for loggerGrew() mutations. */
    LIVE_GROWING_EXTERNAL,

    /** Under active edit/delete vote or dispute; blocked from settlement. */
    DISPUTED,

    /** Missing required participants, scores, or outcome metadata. */
    INCOMPLETE,
}

/**
 * Per-game versioned payout schedule stored in wealthPolicies/{policyVersion}.
 * Values are integer TGC only; prospective policy updates never rewrite historical entries.
 */
data class GameWealthPolicy(
    val gameKey: String,
    val participationTgc: Tgc,
    val winnerPerformanceTgc: Tgc = Tgc(0),
    val drawPerformanceTgc: Tgc = Tgc(0),
    /** Placement bonuses for ScoreMode.RANKED_4 (index 0 = 1st place, 1 = 2nd, ...). */
    val rankedPlacementTgc: List<Tgc> = emptyList(),
) {
    fun validate() {
        val meta = requireNotNull(GAME_META[gameKey]) { "Unknown TAIGA gameKey: $gameKey" }
        require(participationTgc.value >= 0L) { "participationTgc cannot be negative" }
        require(winnerPerformanceTgc.value >= 0L) { "winnerPerformanceTgc cannot be negative" }
        require(drawPerformanceTgc.value >= 0L) { "drawPerformanceTgc cannot be negative" }
        require(rankedPlacementTgc.all { it.value >= 0L }) { "rankedPlacementTgc values cannot be negative" }
        if (meta.mode == ScoreMode.RANKED_4) {
            require(rankedPlacementTgc.isNotEmpty()) { "RANKED_4 game '$gameKey' requires rankedPlacementTgc" }
        }
    }
}

data class WealthEconomyPolicy(
    val context: WealthPolicyContext,
    val leadershipPremiumTgc: Tgc,
    val gamePolicies: Map<String, GameWealthPolicy>,
) {
    fun validate() {
        require(leadershipPremiumTgc.value > 0L) { "leadershipPremiumTgc must be positive" }
        require(gamePolicies.isNotEmpty()) { "at least one game policy is required" }
        gamePolicies.forEach { (key, policy) ->
            require(key == policy.gameKey) { "gamePolicies key '$key' does not match '${policy.gameKey}'" }
            policy.validate()
        }
    }
}

data class MatchSettlementRequest(
    val match: LoggedMatch,
    val verificationStatus: MatchVerificationStatus,
    val settlementRevision: Int = 1,
    val requestedBy: String,
) {
    fun validate() {
        require(match.id > 0L) { "match.id must be positive" }
        require(settlementRevision > 0) { "settlementRevision must be positive" }
        require(requestedBy.isNotBlank()) { "requestedBy is required" }
    }
}

enum class SettlementPlanStatus { ELIGIBLE, BLOCKED }

data class MatchSettlementPlan(
    val matchId: String,
    val gameKey: String,
    val settlementRevision: Int,
    val status: SettlementPlanStatus,
    val commands: List<WealthAwardCommand>,
    val blockedReasons: List<String>,
) {
    val eligible: Boolean get() = status == SettlementPlanStatus.ELIGIBLE
}

private fun parseNamedList(raw: String): List<String> =
    raw.split('&', ',').map { it.trim() }.filter { it.isNotEmpty() }

/**
 * Plans deterministic, idempotent WealthAwardCommands for a LoggedMatch without mutating storage.
 * Fails closed on unverified manual logs, growing bloob.io sessions, disputes, or malformed records.
 */
fun planMatchSettlement(
    request: MatchSettlementRequest,
    policy: WealthEconomyPolicy,
): MatchSettlementPlan {
    request.validate()
    policy.validate()

    val match = request.match
    val matchId = match.id.toString()
    val blocked = mutableListOf<String>()

    fun blockedPlan(): MatchSettlementPlan = MatchSettlementPlan(
        matchId = matchId,
        gameKey = match.game,
        settlementRevision = request.settlementRevision,
        status = SettlementPlanStatus.BLOCKED,
        commands = emptyList(),
        blockedReasons = blocked,
    )

    if (request.verificationStatus !in setOf(
            MatchVerificationStatus.VERIFIED_IN_APP,
            MatchVerificationStatus.PEER_CONFIRMED,
        )
    ) {
        blocked += "Match $matchId has status ${request.verificationStatus}; only VERIFIED_IN_APP or PEER_CONFIRMED matches can mint TGC."
        return blockedPlan()
    }

    val gameMeta = GAME_META[match.game]
    val gamePolicy = policy.gamePolicies[match.game]
    if (gameMeta == null || gamePolicy == null) {
        blocked += "Game '${match.game}' has no configured Wealth policy in policy v${policy.context.policyVersion}."
        return blockedPlan()
    }

    val authorized = policy.context.authorizedMembers
    val allowedRoster = gameMeta.players.filterTo(HashSet()) { it in authorized }
    val rawWinners = parseNamedList(match.winner)
    val rawParticipants = (match.scores.keys + match.order + rawWinners).toSet()

    val unauthorized = rawParticipants.filter { it !in authorized }
    if (unauthorized.isNotEmpty()) {
        blocked += "Match $matchId contains unauthorized participant IDs: ${unauthorized.sorted().joinToString(", ")}."
        return blockedPlan()
    }

    val participants = rawParticipants.filter { it in allowedRoster }.sorted()
    if (participants.size < 2) {
        blocked += "Match $matchId requires at least 2 canonical participants for '${match.game}' (found ${participants.size})."
        return blockedPlan()
    }

    val performanceByPlayer = linkedMapOf<String, Pair<Tgc, String>>()

    when (gameMeta.mode) {
        ScoreMode.RANKED_4 -> {
            val cleanOrder = match.order.map { it.trim() }.filter { it.isNotEmpty() }
            if (cleanOrder.size < 2 || cleanOrder.distinct().size != cleanOrder.size) {
                blocked += "RANKED_4 match $matchId requires at least 2 distinct ranked players in 'order'."
                return blockedPlan()
            }
            if (!cleanOrder.all { it in allowedRoster }) {
                blocked += "RANKED_4 match $matchId has non-roster entries in 'order'."
                return blockedPlan()
            }
            cleanOrder.forEachIndexed { idx, playerId ->
                val bonus = gamePolicy.rankedPlacementTgc.getOrElse(idx) { Tgc(0) }
                if (bonus.value > 0L) {
                    performanceByPlayer[playerId] = bonus to "${gameMeta.name} finish #${idx + 1}"
                }
            }
        }

        ScoreMode.PLAYER_TALLY -> {
            if (match.scores.isEmpty()) {
                blocked += "PLAYER_TALLY match $matchId is missing per-player 'scores'."
                return blockedPlan()
            }
            if (match.scores.values.any { it < 0 }) {
                blocked += "PLAYER_TALLY match $matchId contains negative score values."
                return blockedPlan()
            }
            val topScore = match.scores.values.max()
            val winners = match.scores.filterValues { it == topScore }.keys.sorted()
            val isTie = winners.size > 1
            val bonus = if (isTie) gamePolicy.drawPerformanceTgc else gamePolicy.winnerPerformanceTgc
            val label = if (isTie) "${gameMeta.name} tied top tally ($topScore)" else "${gameMeta.name} top tally win ($topScore)"
            if (bonus.value > 0L) {
                winners.forEach { playerId -> performanceByPlayer[playerId] = bonus to label }
            }
        }

        ScoreMode.HEAD_TO_HEAD -> {
            if (participants.size != 2) {
                blocked += "HEAD_TO_HEAD match $matchId must identify exactly 2 participants (found ${participants.size})."
                return blockedPlan()
            }
            val winners = rawWinners.distinct().sorted()
            when {
                winners.isEmpty() -> {
                    if (gamePolicy.drawPerformanceTgc.value > 0L) {
                        participants.forEach { p ->
                            performanceByPlayer[p] = gamePolicy.drawPerformanceTgc to "${gameMeta.name} draw"
                        }
                    }
                }
                winners.size == 1 && winners.single() in participants -> {
                    if (gamePolicy.winnerPerformanceTgc.value > 0L) {
                        performanceByPlayer[winners.single()] = gamePolicy.winnerPerformanceTgc to "${gameMeta.name} head-to-head victory"
                    }
                }
                winners.size == 2 && winners.all { it in participants } -> {
                    if (gamePolicy.drawPerformanceTgc.value > 0L) {
                        winners.forEach { p ->
                            performanceByPlayer[p] = gamePolicy.drawPerformanceTgc to "${gameMeta.name} shared result"
                        }
                    }
                }
                else -> {
                    blocked += "HEAD_TO_HEAD match $matchId has invalid winner field '${match.winner}'."
                    return blockedPlan()
                }
            }
        }

        ScoreMode.WINNER_ONLY -> {
            val winners = rawWinners.distinct().sorted()
            if (winners.isEmpty() || !winners.all { it in participants }) {
                blocked += "WINNER_ONLY match $matchId requires valid winner(s) from the participating roster."
                return blockedPlan()
            }
            val isTie = winners.size > 1
            val bonus = if (isTie) gamePolicy.drawPerformanceTgc else gamePolicy.winnerPerformanceTgc
            val label = if (isTie) "${gameMeta.name} shared win" else "${gameMeta.name} victory"
            if (bonus.value > 0L) {
                winners.forEach { p -> performanceByPlayer[p] = bonus to label }
            }
        }
    }

    val policyVersion = policy.context.policyVersion
    val commands = buildList {
        for (playerId in participants) {
            if (gamePolicy.participationTgc.value > 0L) {
                val cmd = WealthAwardCommand(
                    playerId = playerId,
                    amount = gamePolicy.participationTgc,
                    type = WealthEntryType.MATCH_PARTICIPATION,
                    sourceId = matchId,
                    sourceKey = WealthIdempotency.matchParticipation(
                        matchId = matchId,
                        playerId = playerId,
                        policyVersion = policyVersion,
                        revision = request.settlementRevision,
                    ),
                    policyVersion = policyVersion,
                    description = "${gameMeta.name} verified match participation",
                    requestedBy = request.requestedBy,
                )
                cmd.validate(policy.context)
                add(cmd)
            }

            val perf = performanceByPlayer[playerId]
            if (perf != null && perf.first.value > 0L) {
                val cmd = WealthAwardCommand(
                    playerId = playerId,
                    amount = perf.first,
                    type = WealthEntryType.MATCH_PERFORMANCE,
                    sourceId = matchId,
                    sourceKey = WealthIdempotency.matchPerformance(
                        matchId = matchId,
                        playerId = playerId,
                        policyVersion = policyVersion,
                        revision = request.settlementRevision,
                    ),
                    policyVersion = policyVersion,
                    description = perf.second,
                    requestedBy = request.requestedBy,
                )
                cmd.validate(policy.context)
                add(cmd)
            }
        }
    }

    return MatchSettlementPlan(
        matchId = matchId,
        gameKey = match.game,
        settlementRevision = request.settlementRevision,
        status = SettlementPlanStatus.ELIGIBLE,
        commands = commands,
        blockedReasons = emptyList(),
    )
}

/** Plans ARYK's explicit permanent leadership valuation premium for a given policy version. */
fun planLeadershipPremiumCommand(
    policy: WealthEconomyPolicy,
    requestedBy: String,
): WealthAwardCommand {
    policy.validate()
    val leader = policy.context.leaderPlayerId
    val version = policy.context.policyVersion
    return WealthAwardCommand(
        playerId = leader,
        amount = policy.leadershipPremiumTgc,
        type = WealthEntryType.LEADERSHIP_PREMIUM,
        sourceId = "policy:$version",
        sourceKey = WealthIdempotency.leadershipPremium(leader, version),
        policyVersion = version,
        description = "Permanent leadership valuation premium (policy v$version)",
        requestedBy = requestedBy,
    ).also { it.validate(policy.context) }
}

// ---- Separate Net-Worth & Earned-Wealth Rankings ----

enum class WealthRankingKind { NET_WORTH, EARNED_WEALTH }

data class WealthRankRow(
    val rank: Int,
    val playerId: String,
    val primaryValue: Tgc,
    val earned: Tgc,
    val leadershipPremium: Tgc,
    val netWorth: Tgc,
)

fun rankPlayersByNetWorth(balances: Iterable<WealthBalance>): List<WealthRankRow> {
    val sorted = balances.sortedWith(
        compareByDescending<WealthBalance> { it.netWorth }
            .thenByDescending { it.earned }
            .thenBy { it.playerId },
    )
    return assignCompetitionRanks(sorted) { it.netWorth }
}

fun rankPlayersByEarnedWealth(balances: Iterable<WealthBalance>): List<WealthRankRow> {
    val sorted = balances.sortedWith(
        compareByDescending<WealthBalance> { it.earned }
            .thenByDescending { it.netWorth }
            .thenBy { it.playerId },
    )
    return assignCompetitionRanks(sorted) { it.earned }
}

private fun assignCompetitionRanks(
    sorted: List<WealthBalance>,
    metric: (WealthBalance) -> Tgc,
): List<WealthRankRow> {
    var currentRank = 0
    var previousValue: Tgc? = null
    return sorted.mapIndexed { idx, b ->
        val value = metric(b)
        if (previousValue == null || value != previousValue) {
            currentRank = idx + 1
            previousValue = value
        }
        WealthRankRow(
            rank = currentRank,
            playerId = b.playerId,
            primaryValue = value,
            earned = b.earned,
            leadershipPremium = b.leadershipPremium,
            netWorth = b.netWorth,
        )
    }
}
