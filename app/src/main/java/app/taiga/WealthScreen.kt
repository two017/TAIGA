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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.taiga.wealth.ContributionCategory
import app.taiga.wealth.GameWealthPolicy
import app.taiga.wealth.MatchSettlementRequest
import app.taiga.wealth.MatchVerificationStatus
import app.taiga.wealth.Tgc
import app.taiga.wealth.WealthBalance
import app.taiga.wealth.WealthContributionRequest
import app.taiga.wealth.WealthEconomyPolicy
import app.taiga.wealth.WealthEntryStatus
import app.taiga.wealth.WealthEntryType
import app.taiga.wealth.WealthIdempotencyIndex
import app.taiga.wealth.WealthPolicyContext
import app.taiga.wealth.WealthRankingKind
import app.taiga.wealth.WealthTransaction
import app.taiga.wealth.calculateWealthBalance
import app.taiga.wealth.planLeadershipPremiumCommand
import app.taiga.wealth.planMatchSettlement
import app.taiga.wealth.rankPlayersByEarnedWealth
import app.taiga.wealth.rankPlayersByNetWorth
import app.taiga.wealth.validateContributionApproval

/**
 * Provisional local preview policy for UI simulation before authoritative wealthPolicies/{v}
 * and the trusted settlement backend are deployed. Never claims posted ledger authority.
 */
private fun provisionalPreviewPolicy(): WealthEconomyPolicy = WealthEconomyPolicy(
    context = WealthPolicyContext(
        policyVersion = 1,
        leaderPlayerId = "ARYK",
        authorizedMembers = ORDER.toSet(),
    ),
    leadershipPremiumTgc = Tgc(15_000),
    gamePolicies = mapOf(
        "ludo" to GameWealthPolicy("ludo", participationTgc = Tgc(100), rankedPlacementTgc = listOf(Tgc(400), Tgc(200), Tgc(100), Tgc(0))),
        "pool" to GameWealthPolicy("pool", participationTgc = Tgc(100), winnerPerformanceTgc = Tgc(300), drawPerformanceTgc = Tgc(150)),
        "bingo" to GameWealthPolicy("bingo", participationTgc = Tgc(75), winnerPerformanceTgc = Tgc(200), drawPerformanceTgc = Tgc(100)),
        "rps" to GameWealthPolicy("rps", participationTgc = Tgc(50), winnerPerformanceTgc = Tgc(150), drawPerformanceTgc = Tgc(75)),
        "cricket" to GameWealthPolicy("cricket", participationTgc = Tgc(100), winnerPerformanceTgc = Tgc(300), drawPerformanceTgc = Tgc(150)),
        "race1" to GameWealthPolicy("race1", participationTgc = Tgc(100), winnerPerformanceTgc = Tgc(275), drawPerformanceTgc = Tgc(125)),
        "among" to GameWealthPolicy("among", participationTgc = Tgc(75), winnerPerformanceTgc = Tgc(225), drawPerformanceTgc = Tgc(100)),
        "pfl" to GameWealthPolicy("pfl", participationTgc = Tgc(75), winnerPerformanceTgc = Tgc(225), drawPerformanceTgc = Tgc(110)),
        "handc" to GameWealthPolicy("handc", participationTgc = Tgc(75), winnerPerformanceTgc = Tgc(200), drawPerformanceTgc = Tgc(100)),
        "dots" to GameWealthPolicy("dots", participationTgc = Tgc(75), winnerPerformanceTgc = Tgc(200), drawPerformanceTgc = Tgc(100)),
        "duel" to GameWealthPolicy("duel", participationTgc = Tgc(100), winnerPerformanceTgc = Tgc(320), drawPerformanceTgc = Tgc(160)),
        "digit" to GameWealthPolicy("digit", participationTgc = Tgc(60), winnerPerformanceTgc = Tgc(180), drawPerformanceTgc = Tgc(90)),
    ),
)

private fun buildPreviewLedger(
    matches: List<LoggedMatch>,
    policy: WealthEconomyPolicy,
): Pair<List<WealthTransaction>, Int> {
    val index = WealthIdempotencyIndex()
    val entries = mutableListOf<WealthTransaction>()
    var skippedMatches = 0

    val leaderCmd = planLeadershipPremiumCommand(policy, requestedBy = "policy-v1-preview")
    if (index.register(leaderCmd.sourceKey)) {
        entries += WealthTransaction(
            transactionId = "preview-leadership-v1",
            playerId = leaderCmd.playerId,
            amount = leaderCmd.amount,
            type = leaderCmd.type,
            sourceId = leaderCmd.sourceId,
            sourceKey = leaderCmd.sourceKey,
            policyVersion = leaderCmd.policyVersion,
            description = leaderCmd.description,
            createdAt = 1L,
            createdBy = leaderCmd.requestedBy,
            status = WealthEntryStatus.POSTED,
        )
    }

    matches.distinctBy { it.game to it.id }.forEach { match ->
        if (match.id <= 0L) {
            skippedMatches++
            return@forEach
        }
        val status = when {
            match.source == "bloob.io" && match.winner.isBlank() -> MatchVerificationStatus.LIVE_GROWING_EXTERNAL
            else -> MatchVerificationStatus.PEER_CONFIRMED
        }
        val plan = runCatching {
            planMatchSettlement(
                MatchSettlementRequest(
                    match = match,
                    verificationStatus = status,
                    settlementRevision = 1,
                    requestedBy = "local-preview",
                ),
                policy,
            )
        }.getOrNull()

        if (plan == null || !plan.eligible) {
            skippedMatches++
            return@forEach
        }

        plan.commands.forEachIndexed { idx, cmd ->
            if (index.register(cmd.sourceKey)) {
                entries += WealthTransaction(
                    transactionId = "prev-${match.game}-${match.id}-${cmd.playerId}-$idx",
                    playerId = cmd.playerId,
                    amount = cmd.amount,
                    type = cmd.type,
                    sourceId = cmd.sourceId,
                    sourceKey = cmd.sourceKey,
                    policyVersion = cmd.policyVersion,
                    description = cmd.description,
                    createdAt = match.at.coerceAtLeast(1L),
                    createdBy = cmd.requestedBy,
                    status = WealthEntryStatus.POSTED,
                )
            }
        }
    }

    return entries to skippedMatches
}

private fun formatTgc(value: Tgc): String = "%,d TGC".format(value.value)

@Composable
fun WealthScreen(
    matches: List<LoggedMatch>,
    me: String?,
    postedLedger: List<WealthTransaction> = emptyList(),
    onBack: () -> Unit,
) {
    BackHandler(onBack = onBack)

    val policy = remember { provisionalPreviewPolicy() }
    val isAuthoritative = postedLedger.isNotEmpty()
    val previewPair = remember(matches, isAuthoritative) {
        if (isAuthoritative) postedLedger to 0 else buildPreviewLedger(matches, policy)
    }
    val ledger = previewPair.first
    val skippedCount = previewPair.second

    val balances: Map<String, WealthBalance> = remember(ledger) {
        ORDER.associateWith { player -> calculateWealthBalance(player, ledger) }
    }

    var section by remember { mutableIntStateOf(0) } // 0 = Index, 1 = Ledger, 2 = Leadership & Peer Gate
    var rankingKind by remember { mutableStateOf(WealthRankingKind.NET_WORTH) }
    var selectedPlayer by remember(me) { mutableStateOf(if (me in ORDER) me!! else ORDER.first()) }
    var filterType by remember { mutableStateOf<WealthEntryType?>(null) }

    val ranked = remember(balances, rankingKind) {
        if (rankingKind == WealthRankingKind.NET_WORTH) rankPlayersByNetWorth(balances.values)
        else rankPlayersByEarnedWealth(balances.values)
    }
    val activeBalance = balances[selectedPlayer] ?: calculateWealthBalance(selectedPlayer, emptyList())
    val playerEntries = remember(ledger, selectedPlayer, filterType) {
        ledger.filter { it.playerId == selectedPlayer && (filterType == null || it.type == filterType) }
            .sortedByDescending { it.createdAt }
    }

    val bg = SheetBg
    val ink = SheetInk
    val hair = ink.copy(alpha = 0.20f)

    Box(Modifier.fillMaxSize().background(bg)) {
        Column(
            Modifier.fillMaxSize().statusBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 18.dp, vertical = 20.dp)
                .padding(bottom = 110.dp),
        ) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                BasicText("TAIGA  /  EREBUS WEALTH", style = geo(700, 9.sp, Orange, tracking = 1.5.sp))
                BasicText(
                    "← CLOSE",
                    Modifier.press("wealth-back") { onBack() }.padding(horizontal = 6.dp, vertical = 4.dp),
                    style = geo(700, 9.sp, ink.copy(alpha = 0.72f), tracking = 1.sp),
                )
            }

            Spacer(Modifier.height(16.dp))
            BasicText("TAIGA", style = sans(900, 44.sp, ink, tracking = (-2.2).sp, line = 41.sp))
            BasicText("WEALTH INDEX", style = sans(900, 40.sp, ink, tracking = (-2.0).sp, line = 38.sp))
            Spacer(Modifier.height(8.dp))
            BasicText(
                "Internal TAIGA Credits (TGC) — non-cash, auditable ledger. ARYK's leadership valuation premium is recorded separately from earned match wealth.",
                style = sans(400, 12.sp, ink.copy(alpha = 0.72f), line = 18.sp),
            )

            Spacer(Modifier.height(14.dp))
            Column(
                Modifier.fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(if (isAuthoritative) Orange.copy(alpha = 0.12f) else ink.copy(alpha = 0.05f))
                    .border(1.dp, if (isAuthoritative) Orange else hair, RoundedCornerShape(10.dp))
                    .padding(12.dp),
            ) {
                BasicText(
                    if (isAuthoritative) "AUTHORITATIVE POSTED LEDGER" else "LOCAL PREVIEW SIMULATION · POLICY v1",
                    style = geo(700, 8.sp, Orange, tracking = 1.1.sp),
                )
                Spacer(Modifier.height(4.dp))
                BasicText(
                    if (isAuthoritative) {
                        "Balances reconstructed directly from immutable posted Firestore transactions."
                    } else {
                        "Trusted settlement backend is not deployed yet. Numbers below preview deterministic payouts from ${matches.size} recorded matches ($skippedCount ineligible/incomplete skipped) without minting live credits."
                    },
                    style = sans(400, 11.sp, ink.copy(alpha = 0.72f), line = 16.sp),
                )
            }

            Spacer(Modifier.height(18.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf("INDEX", "LEDGER", "POLICY").forEachIndexed { idx, label ->
                    val active = section == idx
                    Box(
                        Modifier.weight(1f)
                            .clip(RoundedCornerShape(8.dp))
                            .background(if (active) Orange else ink.copy(alpha = 0.05f))
                            .border(1.dp, if (active) Orange else hair, RoundedCornerShape(8.dp))
                            .press("wealth-sec-$idx") { section = idx }
                            .padding(vertical = 10.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        BasicText(label, style = geo(700, 9.sp, if (active) OnAccent else ink, tracking = 1.sp))
                    }
                }
            }

            Spacer(Modifier.height(18.dp))

            when (section) {
                0 -> {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf(
                            WealthRankingKind.NET_WORTH to "NET WORTH RANK",
                            WealthRankingKind.EARNED_WEALTH to "EARNED ONLY RANK",
                        ).forEach { (kind, label) ->
                            val active = rankingKind == kind
                            Box(
                                Modifier.weight(1f)
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(if (active) ink else ink.copy(alpha = 0.04f))
                                    .border(1.dp, if (active) ink else hair, RoundedCornerShape(8.dp))
                                    .press("wealth-rank-${kind.name}") { rankingKind = kind }
                                    .padding(vertical = 9.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                BasicText(label, style = geo(700, 8.sp, if (active) bg else ink, tracking = 0.9.sp))
                            }
                        }
                    }

                    Spacer(Modifier.height(14.dp))
                    ranked.forEach { row ->
                        val isSelected = row.playerId == selectedPlayer
                        Column(
                            Modifier.fillMaxWidth()
                                .padding(vertical = 5.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .background(if (isSelected) Orange.copy(alpha = 0.12f) else ink.copy(alpha = 0.035f))
                                .border(1.dp, if (isSelected) Orange else hair, RoundedCornerShape(10.dp))
                                .press("wealth-player-${row.playerId}") { selectedPlayer = row.playerId }
                                .padding(14.dp),
                        ) {
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                    BasicText("0${row.rank}", style = geo(700, 12.sp, Orange, tracking = 0.8.sp))
                                    BasicText(row.playerId, style = sans(900, 20.sp, ink, tracking = (-0.5).sp))
                                    if (row.leadershipPremium.value > 0L) {
                                        BasicText(
                                            "LEADER",
                                            Modifier.background(Orange).padding(horizontal = 6.dp, vertical = 2.dp),
                                            style = geo(700, 7.sp, OnAccent, tracking = 0.9.sp),
                                        )
                                    }
                                }
                                BasicText(formatTgc(row.primaryValue), style = sans(800, 18.sp, ink, tracking = (-0.4).sp))
                            }
                            Spacer(Modifier.height(6.dp))
                            BasicText(
                                "Earned: ${formatTgc(row.earned)}  ·  Leadership asset: ${formatTgc(row.leadershipPremium)}  ·  Net worth: ${formatTgc(row.netWorth)}",
                                style = sans(400, 11.sp, ink.copy(alpha = 0.65f)),
                            )
                        }
                    }

                    Spacer(Modifier.height(18.dp))
                    Column(Modifier.fillMaxWidth().border(1.dp, hair, RoundedCornerShape(12.dp)).padding(14.dp)) {
                        BasicText("$selectedPlayer  /  BALANCE BREAKDOWN", style = geo(700, 9.sp, Orange, tracking = 1.1.sp))
                        Spacer(Modifier.height(10.dp))
                        WealthMetricRow("Earned match & contribution wealth", formatTgc(activeBalance.earned), ink)
                        WealthMetricRow("Leadership valuation premium", formatTgc(activeBalance.leadershipPremium), ink)
                        WealthMetricRow("Reversals applied", formatTgc(activeBalance.totalReversals), ink)
                        WealthMetricRow("Adjustments", formatTgc(activeBalance.adjustments), ink)
                        Spacer(Modifier.height(8.dp))
                        Box(Modifier.fillMaxWidth().height(1.dp).background(hair))
                        Spacer(Modifier.height(8.dp))
                        WealthMetricRow("Authoritative Net Worth", formatTgc(activeBalance.netWorth), Orange)
                    }
                }

                1 -> {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        ORDER.forEach { p ->
                            val active = p == selectedPlayer
                            Box(
                                Modifier.weight(1f)
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(if (active) Orange else ink.copy(alpha = 0.04f))
                                    .border(1.dp, if (active) Orange else hair, RoundedCornerShape(8.dp))
                                    .press("ledger-p-$p") { selectedPlayer = p }
                                    .padding(vertical = 8.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                BasicText(p, style = geo(700, 9.sp, if (active) OnAccent else ink, tracking = 0.7.sp))
                            }
                        }
                    }
                    Spacer(Modifier.height(10.dp))
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf(
                            null to "ALL",
                            WealthEntryType.MATCH_PERFORMANCE to "PERF",
                            WealthEntryType.MATCH_PARTICIPATION to "PART",
                            WealthEntryType.LEADERSHIP_PREMIUM to "LEADER",
                        ).forEach { (t, lbl) ->
                            val active = filterType == t
                            Box(
                                Modifier.weight(1f)
                                    .clip(RoundedCornerShape(7.dp))
                                    .background(if (active) ink else ink.copy(alpha = 0.04f))
                                    .border(1.dp, if (active) ink else hair, RoundedCornerShape(7.dp))
                                    .press("ledger-f-$lbl") { filterType = t }
                                    .padding(vertical = 7.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                BasicText(lbl, style = geo(700, 8.sp, if (active) bg else ink, tracking = 0.7.sp))
                            }
                        }
                    }
                    Spacer(Modifier.height(14.dp))
                    BasicText("${playerEntries.size} ENTRIES FOR $selectedPlayer", style = geo(700, 9.sp, ink.copy(alpha = 0.6f), tracking = 1.sp))
                    Spacer(Modifier.height(8.dp))
                    if (playerEntries.isEmpty()) {
                        BasicText("No matching ledger entries yet.", style = sans(400, 13.sp, ink.copy(alpha = 0.6f)))
                    } else {
                        playerEntries.take(40).forEach { tx ->
                            Column(
                                Modifier.fillMaxWidth()
                                    .padding(vertical = 4.dp)
                                    .border(1.dp, hair, RoundedCornerShape(9.dp))
                                    .padding(11.dp),
                            ) {
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                    BasicText(tx.type.name.replace('_', ' '), style = geo(700, 8.sp, Orange, tracking = 0.8.sp))
                                    BasicText(
                                        (if (tx.amount.value >= 0) "+" else "") + formatTgc(tx.amount),
                                        style = sans(800, 14.sp, ink),
                                    )
                                }
                                Spacer(Modifier.height(4.dp))
                                BasicText(tx.description, style = sans(500, 12.sp, ink.copy(alpha = 0.85f)))
                                Spacer(Modifier.height(2.dp))
                                BasicText(
                                    "Key: ${tx.sourceKey} · Policy v${tx.policyVersion}",
                                    style = geo(600, 7.sp, ink.copy(alpha = 0.5f), tracking = 0.3.sp),
                                )
                            }
                        }
                    }
                }

                2 -> {
                    val selfApprovalCheck = remember {
                        runCatching {
                            validateContributionApproval(
                                WealthContributionRequest(
                                    requestId = "audit-check",
                                    contributorId = "ARYK",
                                    category = ContributionCategory.RECORDKEEPING,
                                    description = "Self-approval invariant verification",
                                    evidenceReference = "policy:1",
                                    requestedAmount = Tgc(100),
                                    submittedAt = 1L,
                                ),
                                approverId = "ARYK",
                                authorizedMembers = ORDER.toSet(),
                            )
                            "FAILED"
                        }.getOrElse { "ENFORCED (${it.message})" }
                    }

                    Column(Modifier.fillMaxWidth().border(1.dp, hair, RoundedCornerShape(12.dp)).padding(14.dp)) {
                        BasicText("LEADERSHIP & GOVERNANCE RECORD", style = geo(700, 9.sp, Orange, tracking = 1.1.sp))
                        Spacer(Modifier.height(8.dp))
                        WealthMetricRow("Canonical Policy Leader", policy.context.leaderPlayerId, ink)
                        WealthMetricRow("Permanent Leadership Asset", formatTgc(policy.leadershipPremiumTgc), ink)
                        WealthMetricRow("Active Policy Version", "v${policy.context.policyVersion} (prospective)", ink)
                        WealthMetricRow("Ledger Immutability", "Append-only + 1:1 reversals", ink)
                        WealthMetricRow("Self-Approval Guard", selfApprovalCheck, Orange)
                        Spacer(Modifier.height(10.dp))
                        BasicText(
                            "ARYK's leadership asset never alters match scores, win rates, or earned-wealth rankings. Strategic contributions require peer approval by a different TAIGA member before backend minting.",
                            style = sans(400, 11.sp, ink.copy(alpha = 0.68f), line = 16.sp),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun WealthMetricRow(label: String, value: String, valueColor: androidx.compose.ui.graphics.Color) {
    Row(
        Modifier.fillMaxWidth().padding(vertical = 4.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        BasicText(label, Modifier.weight(1f), style = sans(400, 12.sp, SheetInk.copy(alpha = 0.72f)))
        BasicText(value, style = geo(700, 9.sp, valueColor, tracking = 0.5.sp))
    }
}
