package app.taiga.wealth

import app.taiga.mergeAuthoritativeAndPreviewLedger
import app.taiga.mergeWagerPools
import org.junit.Assert.assertEquals
import org.junit.Test

class WealthLedgerMergeTest {
    private fun tx(
        id: String,
        player: String,
        amount: Long,
        type: WealthEntryType,
        sourceId: String,
        sourceKey: String,
    ) = WealthTransaction(
        transactionId = id,
        playerId = player,
        amount = Tgc(amount),
        type = type,
        sourceId = sourceId,
        sourceKey = sourceKey,
        policyVersion = 1,
        description = id,
        createdAt = 100L,
        createdBy = "test",
        status = WealthEntryStatus.POSTED,
    )

    @Test
    fun cloudLedgerOverridesMatchingPreviewWithoutDoubleCounting() {
        val cloud = listOf(
            tx("c1", "ARYK", 15_000, WealthEntryType.LEADERSHIP_PREMIUM, "policy:1", "leadership:ARYK:policy:1"),
            tx("c2", "ARYR", 300, WealthEntryType.MATCH_PERFORMANCE, "42", "match:42:rev:1:player:ARYR:policy:1:performance"),
        )
        val preview = listOf(
            tx("p1", "ARYK", 15_000, WealthEntryType.LEADERSHIP_PREMIUM, "policy:1", "leadership:ARYK:policy:1"),
            tx("p2", "ARYR", 300, WealthEntryType.MATCH_PERFORMANCE, "42", "preview-diff-key"),
            tx("p3", "NIKK", 100, WealthEntryType.MATCH_PARTICIPATION, "42", "match:42:part:NIKK"),
        )
        val merged = mergeAuthoritativeAndPreviewLedger(cloud, preview)
        assertEquals(3, merged.size)
        assertEquals("c1", merged[0].transactionId)
        assertEquals("c2", merged[1].transactionId)
        assertEquals("p3", merged[2].transactionId)
    }

    @Test
    fun mergeWagerPoolsPrefersSettledOverLockedAndMergesBets() {
        val bet1 = WagerBet("b1", "p1", "ARYR", "ARYR", Tgc(100), 10L)
        val bet2 = WagerBet("b2", "p1", "NIKK", "ARYK", Tgc(100), 20L)
        val local = listOf(
            WagerPool("p1", "ludo", "Ludo", null, "ARYR", listOf("ARYR", "ARYK"), WagerPoolStatus.LOCKED, 1L, 15L, emptyList(), listOf(bet1)),
        )
        val cloud = listOf(
            WagerPool("p1", "ludo", "Ludo", null, "ARYR", listOf("ARYR", "ARYK"), WagerPoolStatus.SETTLED, 1L, 15L, listOf("ARYR"), listOf(bet1, bet2)),
        )
        val merged = mergeWagerPools(local, cloud)
        assertEquals(1, merged.size)
        assertEquals(WagerPoolStatus.SETTLED, merged[0].status)
        assertEquals(2, merged[0].bets.size)
    }
}
