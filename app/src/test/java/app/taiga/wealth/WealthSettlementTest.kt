package app.taiga.wealth

import app.taiga.LoggedMatch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WealthSettlementTest {
    private val context = WealthPolicyContext(
        policyVersion = 1,
        leaderPlayerId = "ARYK",
        authorizedMembers = setOf("ARYK", "ARYR", "NIKK", "AYUR"),
    )

    // Provisional test schedule only (production figures belong in wealthPolicies/{version}).
    private val testPolicy = WealthEconomyPolicy(
        context = context,
        leadershipPremiumTgc = Tgc(500),
        gamePolicies = mapOf(
            "ludo" to GameWealthPolicy(
                gameKey = "ludo",
                participationTgc = Tgc(20),
                rankedPlacementTgc = listOf(Tgc(100), Tgc(50), Tgc(20), Tgc(0)),
            ),
            "pool" to GameWealthPolicy(
                gameKey = "pool",
                participationTgc = Tgc(15),
                winnerPerformanceTgc = Tgc(60),
                drawPerformanceTgc = Tgc(30),
            ),
            "duel" to GameWealthPolicy(
                gameKey = "duel",
                participationTgc = Tgc(10),
                winnerPerformanceTgc = Tgc(50),
                drawPerformanceTgc = Tgc(25),
            ),
            "handc" to GameWealthPolicy(
                gameKey = "handc",
                participationTgc = Tgc(10),
                winnerPerformanceTgc = Tgc(40),
                drawPerformanceTgc = Tgc(20),
            ),
        ),
    )

    @Test
    fun blocksUnverifiedManualAndLiveGrowingExternalMatches() {
        val match = LoggedMatch(
            id = 17000010L,
            game = "pool",
            scores = mapOf("ARYK" to 4, "ARYR" to 2),
            winner = "ARYK",
            source = "bloob.io",
            by = "ARYK",
        )
        val unverified = planMatchSettlement(
            MatchSettlementRequest(match, MatchVerificationStatus.UNVERIFIED_MANUAL, requestedBy = "worker"),
            testPolicy,
        )
        assertFalse(unverified.eligible)
        assertTrue(unverified.commands.isEmpty())

        val growing = planMatchSettlement(
            MatchSettlementRequest(match, MatchVerificationStatus.LIVE_GROWING_EXTERNAL, requestedBy = "worker"),
            testPolicy,
        )
        assertFalse(growing.eligible)
        assertTrue(growing.blockedReasons.single().contains("LIVE_GROWING_EXTERNAL"))
    }

    @Test
    fun settlesVerifiedRankedLudoMatchWithPerPlaceBonusesAndRevisionKeys() {
        val ludo = LoggedMatch(
            id = 17000020L,
            game = "ludo",
            order = listOf("ARYR", "ARYK", "NIKK", "AYUR"),
            winner = "ARYR",
            by = "ARYR",
        )
        val plan = planMatchSettlement(
            MatchSettlementRequest(
                match = ludo,
                verificationStatus = MatchVerificationStatus.VERIFIED_IN_APP,
                settlementRevision = 2,
                requestedBy = "wealth-worker",
            ),
            testPolicy,
        )
        assertTrue(plan.eligible)
        // 4 participation entries + 3 positive placement bonuses (4th gets 0)
        assertEquals(7, plan.commands.size)
        val aryrPerf = plan.commands.single { it.playerId == "ARYR" && it.type == WealthEntryType.MATCH_PERFORMANCE }
        assertEquals(Tgc(100), aryrPerf.amount)
        assertEquals("match:17000020:rev:2:player:ARYR:policy:1:performance", aryrPerf.sourceKey)
        assertTrue(plan.commands.none { it.playerId == "AYUR" && it.type == WealthEntryType.MATCH_PERFORMANCE })
    }

    @Test
    fun settlesPoolTallyTieUsingExplicitDrawBonus() {
        val pool = LoggedMatch(
            id = 17000030L,
            game = "pool",
            scores = mapOf("ARYK" to 3, "NIKK" to 3, "AYUR" to 1),
            source = "manual",
            by = "NIKK",
        )
        val plan = planMatchSettlement(
            MatchSettlementRequest(pool, MatchVerificationStatus.PEER_CONFIRMED, requestedBy = "wealth-worker"),
            testPolicy,
        )
        assertTrue(plan.eligible)
        val perf = plan.commands.filter { it.type == WealthEntryType.MATCH_PERFORMANCE }
        assertEquals(2, perf.size)
        assertTrue(perf.all { it.amount == Tgc(30) })
        assertEquals(setOf("ARYK", "NIKK"), perf.map { it.playerId }.toSet())
    }

    @Test
    fun blocksHeadToHeadMatchWithUnauthorizedOrSingleParticipant() {
        val solo = LoggedMatch(
            id = 17000040L,
            game = "duel",
            scores = mapOf("ARYK" to 1),
            winner = "ARYK",
            by = "ARYK",
        )
        val plan = planMatchSettlement(
            MatchSettlementRequest(solo, MatchVerificationStatus.PEER_CONFIRMED, requestedBy = "wealth-worker"),
            testPolicy,
        )
        assertFalse(plan.eligible)
        assertTrue(plan.commands.isEmpty())
    }

    @Test
    fun leadershipPremiumCommandTargetsOnlyCanonicalLeaderAndSeparateRankingsPreserveOrder() {
        val leaderCmd = planLeadershipPremiumCommand(testPolicy, requestedBy = "wealth-worker")
        assertEquals("ARYK", leaderCmd.playerId)
        assertEquals("leadership:ARYK:policy:1", leaderCmd.sourceKey)

        // ARYR earned more match TGC (300) than ARYK (200), while ARYK's net worth leads via premium (+500).
        val entries = listOf(
            WealthTransaction("t1", "ARYK", Tgc(200), WealthEntryType.MATCH_PERFORMANCE, "m1", "k1", 1, "Win", 1L, "svc", WealthEntryStatus.POSTED),
            WealthTransaction("t2", "ARYK", Tgc(500), WealthEntryType.LEADERSHIP_PREMIUM, "p1", leaderCmd.sourceKey, 1, "Leader", 2L, "svc", WealthEntryStatus.POSTED),
            WealthTransaction("t3", "ARYR", Tgc(300), WealthEntryType.MATCH_PERFORMANCE, "m2", "k2", 1, "Win", 3L, "svc", WealthEntryStatus.POSTED),
            WealthTransaction("t4", "NIKK", Tgc(200), WealthEntryType.MATCH_PERFORMANCE, "m3", "k3", 1, "Win", 4L, "svc", WealthEntryStatus.POSTED),
        )
        val balances = listOf("ARYK", "ARYR", "NIKK").map { calculateWealthBalance(it, entries) }

        val byNetWorth = rankPlayersByNetWorth(balances)
        assertEquals(listOf("ARYK", "ARYR", "NIKK"), byNetWorth.map { it.playerId })
        assertEquals(listOf(1, 2, 3), byNetWorth.map { it.rank })

        val byEarned = rankPlayersByEarnedWealth(balances)
        assertEquals(listOf("ARYR", "ARYK", "NIKK"), byEarned.map { it.playerId })
        // ARYK and NIKK both earned 200 TGC, so both share competition rank #2
        assertEquals(listOf(1, 2, 2), byEarned.map { it.rank })
    }
}
