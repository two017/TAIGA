package app.taiga.wealth

import app.taiga.GAME_META
import app.taiga.ORDER
import java.math.BigInteger

enum class WagerPoolStatus {
    OPEN,
    LOCKED,
    SETTLED,
    REFUNDED,
    VOIDED,
}

enum class WagerSettlementKind {
    PARI_MUTUEL_PAYOUT,
    REFUND_ALL,
}

data class WagerBet(
    val betId: String,
    val poolId: String,
    val bettorId: String,
    val backedPlayerId: String,
    val amount: Tgc,
    val placedAt: Long,
) {
    fun validate(authorizedMembers: Set<String> = ORDER.toSet()) {
        require(betId.isNotBlank()) { "betId is required" }
        require(poolId.isNotBlank()) { "poolId is required" }
        require(bettorId in authorizedMembers) { "bettorId '$bettorId' is not an authorized TAIGA member" }
        require(backedPlayerId in authorizedMembers) { "backedPlayerId '$backedPlayerId' is not an authorized TAIGA member" }
        require(amount.value > 0L) { "Wager amount must be a positive integer TGC" }
        require(placedAt > 0L) { "placedAt must be positive" }
    }
}

data class WagerPool(
    val poolId: String,
    val gameKey: String,
    val matchTitle: String,
    val matchId: String? = null,
    val createdBy: String,
    val participants: List<String>,
    val status: WagerPoolStatus = WagerPoolStatus.OPEN,
    val createdAt: Long,
    val lockedAt: Long? = null,
    val winnerIds: List<String> = emptyList(),
    val bets: List<WagerBet> = emptyList(),
) {
    val totalPool: Tgc get() = Tgc(bets.sumOf { it.amount.value })

    fun validate(authorizedMembers: Set<String> = ORDER.toSet()) {
        require(poolId.isNotBlank()) { "poolId is required" }
        require(gameKey in GAME_META) { "Unknown TAIGA gameKey: $gameKey" }
        require(matchTitle.isNotBlank()) { "matchTitle is required" }
        require(createdBy in authorizedMembers) { "createdBy must be an authorized TAIGA member" }
        require(participants.size >= 2) { "Wager pool requires at least 2 participants" }
        require(participants.distinct().size == participants.size) { "Duplicate participants in wager pool" }
        require(participants.all { it in authorizedMembers }) { "All participants must be authorized TAIGA members" }
        require(createdAt > 0L) { "createdAt must be positive" }
        val seenIds = HashSet<String>(bets.size)
        bets.forEach { b ->
            require(b.poolId == poolId) { "Bet ${b.betId} belongs to pool ${b.poolId}, not $poolId" }
            require(b.backedPlayerId in participants) { "Bet ${b.betId} backs non-participant ${b.backedPlayerId}" }
            require(seenIds.add(b.betId)) { "Duplicate betId: ${b.betId}" }
            b.validate(authorizedMembers)
        }
    }
}

data class WagerOddsRow(
    val playerId: String,
    val totalBacked: Tgc,
    val bettorCount: Int,
    /** Gross return multiplier if this player wins (totalPool / totalBacked), or null if unbacked. */
    val impliedMultiplier: Double?,
    val poolSharePct: Double,
)

data class WagerPayout(
    val betId: String,
    val bettorId: String,
    val backedPlayerId: String,
    val stake: Tgc,
    val payout: Tgc,
    val netProfit: Tgc,
    val refunded: Boolean,
)

data class WagerSettlementResult(
    val poolId: String,
    val kind: WagerSettlementKind,
    val totalPool: Tgc,
    val winningStake: Tgc,
    val payouts: List<WagerPayout>,
    val note: String,
)

/** Deterministic idempotency keys for wager stake locks and payouts in wealthLedger. */
object WagerIdempotency {
    fun stakeKey(poolId: String, betId: String): String = "wager:$poolId:bet:$betId:stake"
    fun payoutKey(poolId: String, betId: String): String = "wager:$poolId:bet:$betId:payout"
}

/**
 * Spendable TGC excludes ARYK's permanent leadership valuation asset and any currently locked active stakes.
 */
fun calculateSpendableTgc(
    balance: WealthBalance,
    activeLockedStakes: Tgc = Tgc(0),
): Tgc {
    require(activeLockedStakes.value >= 0L) { "activeLockedStakes cannot be negative" }
    val spendable = balance.netWorth.value - balance.leadershipPremium.value - activeLockedStakes.value
    return Tgc(spendable.coerceAtLeast(0L))
}

/** Validates whether [bettorId] may stake [amount] on [backedPlayerId] (self-betting or backing a rival). */
fun validateWagerPlacement(
    pool: WagerPool,
    bettorId: String,
    backedPlayerId: String,
    amount: Tgc,
    spendableBalance: Tgc,
    authorizedMembers: Set<String> = ORDER.toSet(),
) {
    pool.validate(authorizedMembers)
    require(pool.status == WagerPoolStatus.OPEN) { "Betting is closed for this pool (${pool.status})" }
    require(bettorId in authorizedMembers) { "Only verified TAIGA members can place wagers" }
    require(backedPlayerId in pool.participants) { "$backedPlayerId is not playing in this pool" }
    require(amount.value > 0L) { "Stake must be greater than 0 TGC" }
    require(amount.value <= spendableBalance.value) {
        "Insufficient spendable TGC (${spendableBalance.value} available; leadership asset cannot be wagered)"
    }
}

/** Computes live dynamic pari-mutuel odds and pool share for every participant in [pool]. */
fun computeWagerOdds(pool: WagerPool): List<WagerOddsRow> {
    pool.validate()
    val total = pool.totalPool.value
    return pool.participants.map { p ->
        val onPlayer = pool.bets.filter { it.backedPlayerId == p }
        val backed = onPlayer.sumOf { it.amount.value }
        val multiplier = if (backed > 0L && total > 0L) total.toDouble() / backed.toDouble() else null
        val share = if (total > 0L) (backed.toDouble() / total.toDouble()) * 100.0 else 0.0
        WagerOddsRow(
            playerId = p,
            totalBacked = Tgc(backed),
            bettorCount = onPlayer.map { it.bettorId }.distinct().size,
            impliedMultiplier = multiplier,
            poolSharePct = share,
        )
    }
}

/**
 * Settles a wager pool deterministically with exact zero-sum TGC conservation.
 * - Refunds 100% if voided, empty, unopposed (every bet is on winning side), or zero bets backed the winner.
 * - Otherwise distributes the entire pool proportionally using BigInteger division + Hamilton largest remainder.
 */
fun settleWagerPool(
    pool: WagerPool,
    winnerIds: Set<String>,
    voided: Boolean = false,
): WagerSettlementResult {
    pool.validate()
    val totalPoolVal = pool.totalPool.value
    if (pool.bets.isEmpty()) {
        return WagerSettlementResult(
            poolId = pool.poolId,
            kind = WagerSettlementKind.REFUND_ALL,
            totalPool = Tgc(0),
            winningStake = Tgc(0),
            payouts = emptyList(),
            note = "No wagers were placed in this pool.",
        )
    }

    fun refundAll(reason: String): WagerSettlementResult = WagerSettlementResult(
        poolId = pool.poolId,
        kind = WagerSettlementKind.REFUND_ALL,
        totalPool = Tgc(totalPoolVal),
        winningStake = Tgc(0),
        payouts = pool.bets.map { b ->
            WagerPayout(
                betId = b.betId,
                bettorId = b.bettorId,
                backedPlayerId = b.backedPlayerId,
                stake = b.amount,
                payout = b.amount,
                netProfit = Tgc(0),
                refunded = true,
            )
        },
        note = reason,
    )

    if (voided) return refundAll("Pool voided — all stakes refunded 100%.")

    val validWinners = winnerIds.filter { it in pool.participants }.toSet()
    if (validWinners.isEmpty()) {
        return refundAll("No decisive winner — all stakes refunded 100%.")
    }

    val winningBets = pool.bets.filter { it.backedPlayerId in validWinners }
    val winningStakeVal = winningBets.sumOf { it.amount.value }

    if (winningStakeVal == 0L) {
        return refundAll("Nobody backed the winner (${validWinners.sorted().joinToString(", ")}) — all stakes refunded 100%.")
    }
    if (winningStakeVal == totalPoolVal) {
        return refundAll("All wagers backed the winning side (unopposed pool) — all stakes refunded 100%.")
    }

    val bigTotal = BigInteger.valueOf(totalPoolVal)
    val bigWinStake = BigInteger.valueOf(winningStakeVal)

    data class WinnerShare(val bet: WagerBet, val floorPayout: Long, val remainderNum: BigInteger)

    val shares = winningBets.map { b ->
        val num = BigInteger.valueOf(b.amount.value).multiply(bigTotal)
        val qr = num.divideAndRemainder(bigWinStake)
        WinnerShare(b, qr[0].longValueExact(), qr[1])
    }

    val floorSum = shares.sumOf { it.floorPayout }
    var leftover = (totalPoolVal - floorSum).toInt()
    check(leftover >= 0 && leftover < shares.size) { "Invalid remainder during pari-mutuel rounding" }

    val bonusBetIds = shares
        .sortedWith(
            Comparator { a, b ->
                val remCmp = b.remainderNum.compareTo(a.remainderNum)
                if (remCmp != 0) remCmp
                else {
                    val timeCmp = a.bet.placedAt.compareTo(b.bet.placedAt)
                    if (timeCmp != 0) timeCmp else a.bet.betId.compareTo(b.bet.betId)
                }
            },
        )
        .take(leftover)
        .mapTo(HashSet()) { it.bet.betId }

    val payoutByBetId = shares.associate { s ->
        val total = s.floorPayout + if (s.bet.betId in bonusBetIds) 1L else 0L
        s.bet.betId to total
    }

    val payouts = pool.bets.map { b ->
        val gross = payoutByBetId[b.betId] ?: 0L
        WagerPayout(
            betId = b.betId,
            bettorId = b.bettorId,
            backedPlayerId = b.backedPlayerId,
            stake = b.amount,
            payout = Tgc(gross),
            netProfit = Tgc(gross - b.amount.value),
            refunded = false,
        )
    }

    val totalPaid = payouts.sumOf { it.payout.value }
    val totalNet = payouts.sumOf { it.netProfit.value }
    check(totalPaid == totalPoolVal && totalNet == 0L) {
        "Zero-sum conservation violated: paid=$totalPaid pool=$totalPoolVal net=$totalNet"
    }

    return WagerSettlementResult(
        poolId = pool.poolId,
        kind = WagerSettlementKind.PARI_MUTUEL_PAYOUT,
        totalPool = Tgc(totalPoolVal),
        winningStake = Tgc(winningStakeVal),
        payouts = payouts,
        note = "Settled zero-sum pari-mutuel pool (${totalPoolVal} TGC) for winner(s): ${validWinners.sorted().joinToString(", ")}.",
    )
}


/**
 * Converts a settled or refunded wager pool into immutable, idempotent ledger transactions
 * (one negative WAGER_STAKE debit + one positive WAGER_PAYOUT/WAGER_REFUND credit if payout > 0).
 */
fun planWagerLedgerTransactions(
    pool: WagerPool,
    settlement: WagerSettlementResult,
    policyVersion: Int = 1,
    createdAt: Long = System.currentTimeMillis().coerceAtLeast(1L),
    createdBy: String = "wager-settlement",
): List<WealthTransaction> {
    val entries = mutableListOf<WealthTransaction>()
    settlement.payouts.forEachIndexed { idx, p ->
        val ts = (createdAt + idx.toLong()).coerceAtLeast(1L)
        entries += WealthTransaction(
            transactionId = "wgr-s-${pool.poolId}-${p.betId}",
            playerId = p.bettorId,
            amount = -p.stake,
            type = WealthEntryType.WAGER_STAKE,
            sourceId = pool.poolId,
            sourceKey = WagerIdempotency.stakeKey(pool.poolId, p.betId),
            policyVersion = policyVersion,
            description = "Wager stake on ${p.backedPlayerId} (${pool.matchTitle})",
            createdAt = ts,
            createdBy = createdBy,
            status = WealthEntryStatus.POSTED,
        )
        if (p.payout.value > 0L) {
            entries += WealthTransaction(
                transactionId = "wgr-p-${pool.poolId}-${p.betId}",
                playerId = p.bettorId,
                amount = p.payout,
                type = if (p.refunded) WealthEntryType.WAGER_REFUND else WealthEntryType.WAGER_PAYOUT,
                sourceId = pool.poolId,
                sourceKey = WagerIdempotency.payoutKey(pool.poolId, p.betId),
                policyVersion = policyVersion,
                description = if (p.refunded) {
                    "Wager refund (${pool.matchTitle})"
                } else {
                    "Wager payout on ${p.backedPlayerId} (${pool.matchTitle})"
                },
                createdAt = ts + 1L,
                createdBy = createdBy,
                status = WealthEntryStatus.POSTED,
            )
        }
    }
    return entries
}
