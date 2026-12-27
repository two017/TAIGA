package app.taiga.wealth

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class WealthWagerTest {
    private fun basePool(bets: List<WagerBet> = emptyList()) = WagerPool(
        poolId = "pool-ludo-1",
        gameKey = "ludo",
        matchTitle = "Ludo Night #16",
        createdBy = "ARYK",
        participants = listOf("ARYK", "ARYR", "NIKK", "AYUR"),
        status = WagerPoolStatus.OPEN,
        createdAt = 1_000L,
        bets = bets,
    )

    @Test
    fun settlesOpposedSelfAndSpectatorBetsWithExactZeroSumConservation() {
        val pool = basePool(
            listOf(
                WagerBet("b1", "pool-ludo-1", "ARYK", "ARYK", Tgc(300), 10L), // self-bet
                WagerBet("b2", "pool-ludo-1", "AYUR", "ARYK", Tgc(200), 11L), // spectator backs ARYK
                WagerBet("b3", "pool-ludo-1", "ARYR", "ARYR", Tgc(500), 12L), // rival self-bet
                WagerBet("b4", "pool-ludo-1", "NIKK", "NIKK", Tgc(100), 13L), // third side
            ),
        )
        // Total pool = 1100; ARYK side = 500 -> ARYK gets floor(300*1100/500)=660, AYUR gets 440
        val res = settleWagerPool(pool, winnerIds = setOf("ARYK"))
        assertEquals(WagerSettlementKind.PARI_MUTUEL_PAYOUT, res.kind)
        assertEquals(Tgc(1100), res.totalPool)
        assertEquals(1100L, res.payouts.sumOf { it.payout.value })
        assertEquals(0L, res.payouts.sumOf { it.netProfit.value })
        assertEquals(Tgc(660), res.payouts.first { it.betId == "b1" }.payout)
        assertEquals(Tgc(360), res.payouts.first { it.betId == "b1" }.netProfit)
        assertEquals(Tgc(440), res.payouts.first { it.betId == "b2" }.payout)
        assertEquals(Tgc(0), res.payouts.first { it.betId == "b3" }.payout)
        assertEquals(Tgc(-500), res.payouts.first { it.betId == "b3" }.netProfit)
    }

    @Test
    fun distributesOddRoundingRemainderWithoutLosingASingleTgc() {
        val pool = basePool(
            listOf(
                WagerBet("b1", "pool-ludo-1", "ARYK", "ARYK", Tgc(100), 10L),
                WagerBet("b2", "pool-ludo-1", "AYUR", "ARYK", Tgc(100), 11L),
                WagerBet("b3", "pool-ludo-1", "NIKK", "ARYK", Tgc(100), 12L),
                WagerBet("b4", "pool-ludo-1", "ARYR", "ARYR", Tgc(100), 13L),
            ),
        )
        // Total pool = 400 split 3 ways -> 133, 133, 133 + 1 remainder to earliest bet b1 (134)
        val res = settleWagerPool(pool, winnerIds = setOf("ARYK"))
        assertEquals(400L, res.payouts.sumOf { it.payout.value })
        assertEquals(0L, res.payouts.sumOf { it.netProfit.value })
        assertEquals(Tgc(134), res.payouts.first { it.betId == "b1" }.payout)
        assertEquals(Tgc(133), res.payouts.first { it.betId == "b2" }.payout)
        assertEquals(Tgc(133), res.payouts.first { it.betId == "b3" }.payout)
    }

    @Test
    fun refundsAllStakesWhenUnopposedOrNobodyBackedWinner() {
        val unopposed = basePool(
            listOf(
                WagerBet("b1", "pool-ludo-1", "ARYK", "ARYK", Tgc(250), 10L),
                WagerBet("b2", "pool-ludo-1", "NIKK", "ARYK", Tgc(150), 11L),
            ),
        )
        val resUnopposed = settleWagerPool(unopposed, winnerIds = setOf("ARYK"))
        assertEquals(WagerSettlementKind.REFUND_ALL, resUnopposed.kind)
        assertTrue(resUnopposed.payouts.all { it.refunded && it.netProfit == Tgc(0) })

        val resNobody = settleWagerPool(unopposed, winnerIds = setOf("ARYR"))
        assertEquals(WagerSettlementKind.REFUND_ALL, resNobody.kind)
        assertTrue(resNobody.payouts.all { it.refunded && it.payout == it.stake })
    }

    @Test(expected = IllegalArgumentException::class)
    fun blocksWageringLeadershipValuationAsset() {
        val entries = listOf(
            WealthTransaction("t1", "ARYK", Tgc(15_000), WealthEntryType.LEADERSHIP_PREMIUM, "p1", "leadership:ARYK:policy:1", 1, "Leader", 1L, "svc", WealthEntryStatus.POSTED),
            WealthTransaction("t2", "ARYK", Tgc(400), WealthEntryType.MATCH_PERFORMANCE, "m1", "k1", 1, "Win", 2L, "svc", WealthEntryStatus.POSTED),
        )
        val balance = calculateWealthBalance("ARYK", entries)
        val spendable = calculateSpendableTgc(balance, activeLockedStakes = Tgc(100))
        assertEquals(Tgc(300), spendable)
        // Trying to bet 500 when only 300 earned TGC is free must fail (even though net worth is 15,400)
        validateWagerPlacement(basePool(), "ARYK", "ARYK", Tgc(500), spendable)
    }

    @Test
    fun computesLiveImpliedMultipliersAndPoolShares() {
        val pool = basePool(
            listOf(
                WagerBet("b1", "pool-ludo-1", "ARYK", "ARYK", Tgc(200), 10L),
                WagerBet("b2", "pool-ludo-1", "ARYR", "ARYR", Tgc(600), 11L),
            ),
        )
        val odds = computeWagerOdds(pool).associateBy { it.playerId }
        assertEquals(4.0, odds["ARYK"]!!.impliedMultiplier!!, 1e-6)
        assertEquals(25.0, odds["ARYK"]!!.poolSharePct, 1e-6)
        assertEquals(800.0 / 600.0, odds["ARYR"]!!.impliedMultiplier!!, 1e-6)
        assertEquals(null, odds["NIKK"]!!.impliedMultiplier)
    }

    @Test
    fun reconcilesWagerLedgerTransactionsThroughCalculateWealthBalance() {
        val pool = basePool(
            listOf(
                WagerBet("b1", "pool-ludo-1", "ARYK", "ARYK", Tgc(300), 10L),
                WagerBet("b2", "pool-ludo-1", "ARYR", "ARYR", Tgc(500), 11L),
            ),
        )
        val res = settleWagerPool(pool, winnerIds = setOf("ARYK"))
        val txs = planWagerLedgerTransactions(pool, res, policyVersion = 1, createdAt = 2_000L)
        val aryk = calculateWealthBalance("ARYK", txs)
        val aryr = calculateWealthBalance("ARYR", txs)
        assertEquals(Tgc(500), aryk.wagerNet)
        assertEquals(Tgc(500), aryk.netWorth)
        assertEquals(Tgc(-500), aryr.wagerNet)
        assertEquals(Tgc(-500), aryr.netWorth)
        assertEquals(0L, aryk.netWorth.value + aryr.netWorth.value)
    }
}
