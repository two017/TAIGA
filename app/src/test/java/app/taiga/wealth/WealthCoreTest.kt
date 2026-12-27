package app.taiga.wealth

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WealthCoreTest {
    private val members = setOf("ARYK", "ARYR", "NIKK", "AYUR")
    private val policy = WealthPolicyContext(
        policyVersion = 1,
        leaderPlayerId = "ARYK",
        authorizedMembers = members,
    )

    private fun entry(
        id: String,
        amount: Long,
        playerId: String = "ARYK",
        type: WealthEntryType = WealthEntryType.MATCH_PERFORMANCE,
        status: WealthEntryStatus = WealthEntryStatus.POSTED,
        key: String = "source:$id",
        reverses: String? = null,
        bucket: WealthBucket? = type.defaultBucket(),
    ) = WealthTransaction(
        transactionId = id,
        playerId = playerId,
        amount = Tgc(amount),
        type = type,
        sourceId = "source-$id",
        sourceKey = key,
        policyVersion = 1,
        description = "Test entry $id",
        createdAt = 1L,
        createdBy = "trusted-service",
        status = status,
        reversesTransactionId = reverses,
        bucket = bucket,
    )

    @Test
    fun balanceSeparatesEarnedLeadershipAndAdjustments() {
        val balance = calculateWealthBalance(
            "ARYK",
            listOf(
                entry("match-1", 120),
                entry(
                    id = "lead-1",
                    amount = 40,
                    type = WealthEntryType.LEADERSHIP_PREMIUM,
                    key = WealthIdempotency.leadershipPremium("ARYK", 1),
                ),
                entry("adj-1", -15, type = WealthEntryType.ADJUSTMENT, key = WealthIdempotency.adjustment("a1", "ARYK")),
            ),
        )
        assertEquals(Tgc(120), balance.earned)
        assertEquals(Tgc(40), balance.leadershipPremium)
        assertEquals(Tgc(-15), balance.adjustments)
        assertEquals(Tgc(0), balance.totalReversals)
        assertEquals(Tgc(145), balance.netWorth)
        assertEquals(3, balance.postedEntryCount)
    }

    @Test
    fun pendingAndRejectedEntriesDoNotAffectBalance() {
        val balance = calculateWealthBalance(
            "ARYK",
            listOf(
                entry("pending", 500, status = WealthEntryStatus.PENDING),
                entry("rejected", 300, status = WealthEntryStatus.REJECTED),
            ),
        )
        assertEquals(Tgc(0), balance.netWorth)
        assertEquals(0, balance.postedEntryCount)
    }

    @Test
    fun fullReversalDeductsEarnedBucketAndIsOrderIndependent() {
        val original = entry("orig-1", 100)
        val reversal = entry(
            id = "rev-1",
            amount = -100,
            type = WealthEntryType.REVERSAL,
            key = WealthIdempotency.reversal("orig-1"),
            reverses = "orig-1",
        )
        // Reversal intentionally placed first (descending Firestore order)
        val balance = calculateWealthBalance("ARYK", listOf(reversal, original))
        assertEquals(Tgc(100), balance.grossEarned)
        assertEquals(Tgc(100), balance.earnedReversals)
        assertEquals(Tgc(0), balance.earned)
        assertEquals(Tgc(0), balance.netWorth)
    }

    @Test
    fun leadershipReversalOnlyReducesLeadershipBucket() {
        val earned = entry("match-1", 80)
        val premium = entry("lead-1", 50, type = WealthEntryType.LEADERSHIP_PREMIUM, key = "leadership:ARYK:policy:1")
        val revPremium = entry(
            id = "rev-lead-1",
            amount = -50,
            type = WealthEntryType.REVERSAL,
            key = WealthIdempotency.reversal("lead-1"),
            reverses = "lead-1",
        )
        val balance = calculateWealthBalance("ARYK", listOf(earned, premium, revPremium))
        assertEquals(Tgc(80), balance.earned)
        assertEquals(Tgc(0), balance.leadershipPremium)
        assertEquals(Tgc(50), balance.leadershipReversals)
        assertEquals(Tgc(80), balance.netWorth)
    }

    @Test(expected = IllegalArgumentException::class)
    fun negativeMatchPerformanceEntryIsRejected() {
        entry("bad-neg", -15, type = WealthEntryType.MATCH_PERFORMANCE).validate()
    }

    @Test(expected = IllegalArgumentException::class)
    fun doubleReversalIsRejected() {
        val original = entry("orig-1", 100)
        val rev1 = entry("rev-1", -100, type = WealthEntryType.REVERSAL, key = "rev:1", reverses = "orig-1")
        val rev2 = entry("rev-2", -100, type = WealthEntryType.REVERSAL, key = "rev:2", reverses = "orig-1")
        calculateWealthBalance("ARYK", listOf(original, rev1, rev2))
    }

    @Test(expected = IllegalArgumentException::class)
    fun partialReversalIsRejectedInFullReversalMode() {
        val original = entry("orig-1", 100)
        val partial = entry("rev-1", -30, type = WealthEntryType.REVERSAL, key = "rev:orig-1", reverses = "orig-1")
        calculateWealthBalance("ARYK", listOf(original, partial))
    }

    @Test(expected = IllegalArgumentException::class)
    fun crossPlayerReversalIsRejected() {
        val otherPlayersEntry = entry("orig-1", 100, playerId = "ARYR")
        val wrongPlayerRev = entry("rev-1", -100, playerId = "ARYK", type = WealthEntryType.REVERSAL, key = "rev:orig-1", reverses = "orig-1")
        calculateWealthBalance("ARYK", listOf(otherPlayersEntry, wrongPlayerRev))
    }

    @Test(expected = IllegalArgumentException::class)
    fun duplicateTransactionIdIsRejected() {
        calculateWealthBalance("ARYK", listOf(entry("dup", 50, key = "k1"), entry("dup", 50, key = "k2")))
    }

    @Test(expected = IllegalArgumentException::class)
    fun duplicateSourceKeyIsRejected() {
        calculateWealthBalance("ARYK", listOf(entry("t1", 50, key = "same-key"), entry("t2", 50, key = "same-key")))
    }

    @Test
    fun sourceKeyCanBeRegisteredOnlyOnce() {
        val index = WealthIdempotencyIndex()
        val key = WealthIdempotency.matchParticipation("17000001", "ARYK", policyVersion = 2)
        assertTrue(index.register(key))
        assertFalse(index.register(key))
    }

    @Test
    fun matchRevisionProducesDistinctReplacementKey() {
        val rev1 = WealthIdempotency.matchPerformance("17000001", "ARYK", policyVersion = 1, revision = 1)
        val rev2 = WealthIdempotency.matchPerformance("17000001", "ARYK", policyVersion = 1, revision = 2)
        assertEquals("match:17000001:rev:1:player:ARYK:policy:1:performance", rev1)
        assertEquals("match:17000001:rev:2:player:ARYK:policy:1:performance", rev2)
    }

    @Test(expected = IllegalArgumentException::class)
    fun delimiterInjectionInIdempotencySegmentIsRejected() {
        WealthIdempotency.matchParticipation("m1:bad", "ARYK", policyVersion = 1)
    }

    @Test(expected = IllegalArgumentException::class)
    fun contributionCannotBeSelfApproved() {
        val request = WealthContributionRequest(
            requestId = "c1",
            contributorId = "ARYK",
            category = ContributionCategory.OTHER,
            description = "Records cleanup",
            evidenceReference = "match:17000001",
            requestedAmount = Tgc(10),
            submittedAt = 1L,
        )
        validateContributionApproval(request, "ARYK", members)
    }

    @Test
    fun contributionCanBeApprovedByAnotherAuthorizedMember() {
        val request = WealthContributionRequest(
            requestId = "c1",
            contributorId = "ARYK",
            category = ContributionCategory.RECORDKEEPING,
            description = "Season audit",
            evidenceReference = "season:2026-q4",
            requestedAmount = Tgc(25),
            submittedAt = 1L,
        )
        validateContributionApproval(request, "ARYR", members)
    }

    @Test(expected = IllegalArgumentException::class)
    fun leadershipPremiumRejectsNonLeaderPlayer() {
        WealthAwardCommand(
            playerId = "ARYR",
            amount = Tgc(20),
            type = WealthEntryType.LEADERSHIP_PREMIUM,
            sourceId = "policy-1",
            sourceKey = WealthIdempotency.leadershipPremium("ARYR", 1),
            policyVersion = 1,
            description = "Unauthorized leadership premium",
            requestedBy = "trusted-service",
        ).validate(policy)
    }

    @Test(expected = IllegalArgumentException::class)
    fun leadershipPremiumRejectsPrefixBypassSourceKey() {
        WealthAwardCommand(
            playerId = "ARYK",
            amount = Tgc(20),
            type = WealthEntryType.LEADERSHIP_PREMIUM,
            sourceId = "policy-1",
            sourceKey = "leadership:ARYK:policy:1:duplicate",
            policyVersion = 1,
            description = "Duplicate leadership premium attempt",
            requestedBy = "trusted-service",
        ).validate(policy)
    }

    @Test
    fun leadershipPremiumAcceptsCanonicalLeaderAndExactKey() {
        WealthAwardCommand(
            playerId = "ARYK",
            amount = Tgc(1000),
            type = WealthEntryType.LEADERSHIP_PREMIUM,
            sourceId = "policy-1",
            sourceKey = WealthIdempotency.leadershipPremium("ARYK", 1),
            policyVersion = 1,
            description = "Permanent leadership valuation premium",
            requestedBy = "trusted-service",
        ).validate(policy)
    }
}
