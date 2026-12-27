package app.taiga

import androidx.activity.compose.BackHandler
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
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
import androidx.compose.ui.platform.LocalContext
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
import app.taiga.wealth.WealthIdempotency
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
import kotlin.math.abs

private const val CHAMPIONSHIP_TITLE_TGC = 500L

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

private data class PreviewLedgerResult(
    val entries: List<WealthTransaction>,
    val settledMatches: Int,
    val skippedMatches: Int,
    val titlesCredited: Int,
)

private fun normalizeArchiveMatchForPreview(match: LoggedMatch, index: Int): LoggedMatch {
    val gameSlot = (GAME_META.keys.indexOf(match.game).coerceAtLeast(0) + 1L)
    val safeId = if (match.id > 1_000_000L && match.source != RECORD) {
        match.id
    } else {
        gameSlot * 100_000L + abs(match.id).coerceAtMost(90_000L) + (index + 1L)
    }

    val normalizedOrder = if (
        match.game == "ludo" &&
        match.order.size < 2 &&
        match.scores.size >= 2
    ) {
        match.scores.entries
            .filter { it.key in ORDER }
            .sortedWith(Comparator { a, b -> val cmp = b.value.compareTo(a.value); if (cmp != 0) cmp else a.key.compareTo(b.key) })
            .map { it.key }
    } else {
        match.order
    }

    return match.copy(id = safeId, order = normalizedOrder)
}

private fun buildPreviewLedger(
    archiveMatches: List<LoggedMatch>,
    policy: WealthEconomyPolicy,
): PreviewLedgerResult {
    val index = WealthIdempotencyIndex()
    val entries = mutableListOf<WealthTransaction>()
    var settledMatches = 0
    var skippedMatches = 0
    var titlesCredited = 0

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

    ORDER.forEach { playerId ->
        val profile = PROFILES[playerId] ?: return@forEach
        profile.shelves.forEach { shelf ->
            val slug = shelf.game.lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-')
            shelf.seasons.forEach { season ->
                val achId = "title-$slug-${season.lowercase().replace(Regex("[^a-z0-9]+"), "")}"
                val key = WealthIdempotency.achievement(achId, playerId)
                if (index.register(key)) {
                    titlesCredited++
                    entries += WealthTransaction(
                        transactionId = "ach-$playerId-$achId",
                        playerId = playerId,
                        amount = Tgc(CHAMPIONSHIP_TITLE_TGC),
                        type = WealthEntryType.ACHIEVEMENT,
                        sourceId = achId,
                        sourceKey = key,
                        policyVersion = policy.context.policyVersion,
                        description = "${shelf.game} Champion ($season)",
                        createdAt = 2L,
                        createdBy = "archive-cabinet",
                        status = WealthEntryStatus.POSTED,
                    )
                }
            }
        }
    }

    archiveMatches.forEachIndexed { rowIdx, rawMatch ->
        val match = normalizeArchiveMatchForPreview(rawMatch, rowIdx)
        val status = when {
            rawMatch.source == RECORD -> MatchVerificationStatus.VERIFIED_IN_APP
            rawMatch.source == "bloob.io" && rawMatch.winner.isBlank() -> MatchVerificationStatus.LIVE_GROWING_EXTERNAL
            else -> MatchVerificationStatus.PEER_CONFIRMED
        }
        val plan = runCatching {
            planMatchSettlement(
                MatchSettlementRequest(
                    match = match,
                    verificationStatus = status,
                    settlementRevision = 1,
                    requestedBy = if (rawMatch.source == RECORD) "archive-record" else "local-preview",
                ),
                policy,
            )
        }.getOrNull()

        if (plan == null || !plan.eligible) {
            skippedMatches++
            return@forEachIndexed
        }

        settledMatches++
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
                    description = cmd.description + if (rawMatch.date.isNotBlank()) " (${rawMatch.date})" else "",
                    createdAt = rawMatch.at.coerceAtLeast(10L + rowIdx),
                    createdBy = cmd.requestedBy,
                    status = WealthEntryStatus.POSTED,
                )
            }
        }
    }

    return PreviewLedgerResult(
        entries = entries,
        settledMatches = settledMatches,
        skippedMatches = skippedMatches,
        titlesCredited = titlesCredited,
    )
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

    val ctx = LocalContext.current
    val archiveMatches = remember(matches) { fullTaigaArchive(ctx, matches) }
    val policy = remember { provisionalPreviewPolicy() }
    val isAuthoritative = postedLedger.isNotEmpty()
    val preview = remember(archiveMatches, isAuthoritative) {
        if (isAuthoritative) PreviewLedgerResult(postedLedger, archiveMatches.size, 0, 0)
        else buildPreviewLedger(archiveMatches, policy)
    }
    val ledger = preview.entries

    val balances: Map<String, WealthBalance> = remember(ledger) {
        ORDER.associateWith { player -> calculateWealthBalance(player, ledger) }
    }

    var section by remember { mutableIntStateOf(0) } // 0 = Index, 1 = Ledger, 2 = Policy
    var rankingKind by remember { mutableStateOf(WealthRankingKind.NET_WORTH) }
    var selectedPlayer by remember(me) { mutableStateOf(if (me in ORDER) me!! else ORDER.first()) }
    var filterType by remember { mutableStateOf<WealthEntryType?>(null) }

    val ranked = remember(balances, rankingKind) {
        if (rankingKind == WealthRankingKind.NET_WORTH) rankPlayersByNetWorth(balances.values)
        else rankPlayersByEarnedWealth(balances.values)
    }
    val maxPrimaryTgc = remember(ranked) { ranked.maxOfOrNull { it.primaryValue.value }?.coerceAtLeast(1L) ?: 1L }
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
                .padding(bottom = 160.dp),
        ) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                BasicText("TAIGA  /  EREBUS WEALTH", style = geo(700, 9.sp, Orange, tracking = 1.5.sp))
                BasicText("v1.5.0", style = geo(600, 8.sp, ink.copy(alpha = 0.5f), tracking = 1.sp))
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
                    if (isAuthoritative) "AUTHORITATIVE POSTED LEDGER" else "ARCHIVE-BACKED PREVIEW · POLICY v1",
                    style = geo(700, 8.sp, Orange, tracking = 1.1.sp),
                )
                Spacer(Modifier.height(4.dp))
                BasicText(
                    if (isAuthoritative) {
                        "Balances reconstructed directly from immutable posted Firestore transactions."
                    } else {
                        "Computed deterministically from ${preview.settledMatches} archived/logged matches + ${preview.titlesCredited} championship titles (${preview.skippedMatches} incomplete skipped). Live server minting activates when the Wealth worker deploys."
                    },
                    style = sans(400, 11.sp, ink.copy(alpha = 0.72f), line = 16.sp),
                )
            }

            Spacer(Modifier.height(18.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf("INDEX", "LEDGER", "POLICY").forEachIndexed { idx, label ->
                    val active = section == idx
                    val pillBg = rememberErebusColor(if (active) Orange else ink.copy(alpha = 0.05f), "w-tab-bg-$idx")
                    val pillBorder = rememberErebusColor(if (active) Orange else hair, "w-tab-bd-$idx")
                    val pillInk = rememberErebusColor(if (active) OnAccent else ink, "w-tab-ink-$idx")
                    Box(
                        Modifier.weight(1f)
                            .clip(RoundedCornerShape(8.dp))
                            .background(pillBg)
                            .border(1.dp, pillBorder, RoundedCornerShape(8.dp))
                            .press("wealth-sec-$idx") { section = idx }
                            .padding(vertical = 10.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        BasicText(label, style = geo(700, 9.sp, pillInk, tracking = 1.sp))
                    }
                }
            }

            Spacer(Modifier.height(18.dp))

            ErebusAnimatedSection(targetState = section, label = "wealth-section") { activeSection ->
                Column(Modifier.fillMaxWidth()) {
                    when (activeSection) {
                        0 -> {
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                listOf(
                                    WealthRankingKind.NET_WORTH to "NET WORTH RANK",
                                    WealthRankingKind.EARNED_WEALTH to "EARNED ONLY RANK",
                                ).forEach { (kind, label) ->
                                    val active = rankingKind == kind
                                    val rBg = rememberErebusColor(if (active) ink else ink.copy(alpha = 0.04f), "wr-bg-${kind.name}")
                                    val rInk = rememberErebusColor(if (active) bg else ink, "wr-ink-${kind.name}")
                                    Box(
                                        Modifier.weight(1f)
                                            .clip(RoundedCornerShape(8.dp))
                                            .background(rBg)
                                            .border(1.dp, if (active) ink else hair, RoundedCornerShape(8.dp))
                                            .press("wealth-rank-${kind.name}") { rankingKind = kind }
                                            .padding(vertical = 9.dp),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        BasicText(label, style = geo(700, 8.sp, rInk, tracking = 0.9.sp))
                                    }
                                }
                            }

                            Spacer(Modifier.height(14.dp))
                            ranked.forEach { row ->
                                val isSelected = row.playerId == selectedPlayer
                                val cardBg = rememberErebusColor(
                                    if (isSelected) Orange.copy(alpha = 0.12f) else ink.copy(alpha = 0.035f),
                                    "wcard-bg-${row.playerId}",
                                )
                                val cardBorder = rememberErebusColor(
                                    if (isSelected) Orange else hair,
                                    "wcard-bd-${row.playerId}",
                                )
                                val share = (row.primaryValue.value.toFloat() / maxPrimaryTgc.toFloat()).coerceIn(0f, 1f)
                                Column(
                                    Modifier.fillMaxWidth()
                                        .padding(vertical = 5.dp)
                                        .clip(RoundedCornerShape(10.dp))
                                        .background(cardBg)
                                        .border(1.dp, cardBorder, RoundedCornerShape(10.dp))
                                        .animateContentSize(tween(220, easing = FastOutSlowInEasing))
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
                                        BasicText(formatTgc(row.primaryValue), style = sansNum(800, 18.sp, ink, tracking = (-0.4).sp))
                                    }
                                    Spacer(Modifier.height(8.dp))
                                    ErebusAnimatedBar(
                                        fraction = share,
                                        fillColor = if (row.rank == 1 || isSelected) Orange else ink.copy(alpha = 0.55f),
                                        trackColor = ink.copy(alpha = 0.08f),
                                        height = 5.dp,
                                        label = "wbar-${row.playerId}",
                                    )
                                    Spacer(Modifier.height(7.dp))
                                    BasicText(
                                        "Earned: ${formatTgc(row.earned)}  ·  Leadership asset: ${formatTgc(row.leadershipPremium)}  ·  Net worth: ${formatTgc(row.netWorth)}",
                                        style = sans(400, 11.sp, ink.copy(alpha = 0.65f)),
                                    )
                                }
                            }

                            Spacer(Modifier.height(18.dp))
                            ErebusAnimatedSection(targetState = selectedPlayer, label = "wealth-breakdown") { chosen ->
                                val b = balances[chosen] ?: activeBalance
                                Column(Modifier.fillMaxWidth().border(1.dp, hair, RoundedCornerShape(12.dp)).padding(14.dp)) {
                                    BasicText("$chosen  /  BALANCE BREAKDOWN", style = geo(700, 9.sp, Orange, tracking = 1.1.sp))
                                    Spacer(Modifier.height(10.dp))
                                    WealthMetricRow("Earned match & title wealth", formatTgc(b.earned), ink)
                                    WealthMetricRow("Leadership valuation premium", formatTgc(b.leadershipPremium), ink)
                                    WealthMetricRow("Reversals applied", formatTgc(b.totalReversals), ink)
                                    WealthMetricRow("Adjustments", formatTgc(b.adjustments), ink)
                                    WealthMetricRow("Posted ledger entries", "${b.postedEntryCount}", ink)
                                    Spacer(Modifier.height(8.dp))
                                    Box(Modifier.fillMaxWidth().height(1.dp).background(hair))
                                    Spacer(Modifier.height(8.dp))
                                    WealthMetricRow("Authoritative Net Worth", formatTgc(b.netWorth), Orange)
                                }
                            }
                        }

                        1 -> {
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                ORDER.forEach { p ->
                                    val active = p == selectedPlayer
                                    val pBg = rememberErebusColor(if (active) Orange else ink.copy(alpha = 0.04f), "lp-bg-$p")
                                    val pInk = rememberErebusColor(if (active) OnAccent else ink, "lp-ink-$p")
                                    Box(
                                        Modifier.weight(1f)
                                            .clip(RoundedCornerShape(8.dp))
                                            .background(pBg)
                                            .border(1.dp, if (active) Orange else hair, RoundedCornerShape(8.dp))
                                            .press("ledger-p-$p") { selectedPlayer = p }
                                            .padding(vertical = 8.dp),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        BasicText(p, style = geo(700, 9.sp, pInk, tracking = 0.7.sp))
                                    }
                                }
                            }
                            Spacer(Modifier.height(10.dp))
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                listOf(
                                    null to "ALL",
                                    WealthEntryType.MATCH_PERFORMANCE to "PERF",
                                    WealthEntryType.MATCH_PARTICIPATION to "PART",
                                    WealthEntryType.ACHIEVEMENT to "TITLES",
                                ).forEach { (t, lbl) ->
                                    val active = filterType == t
                                    val fBg = rememberErebusColor(if (active) ink else ink.copy(alpha = 0.04f), "lf-bg-$lbl")
                                    val fInk = rememberErebusColor(if (active) bg else ink, "lf-ink-$lbl")
                                    Box(
                                        Modifier.weight(1f)
                                            .clip(RoundedCornerShape(7.dp))
                                            .background(fBg)
                                            .border(1.dp, if (active) ink else hair, RoundedCornerShape(7.dp))
                                            .press("ledger-f-$lbl") { filterType = t }
                                            .padding(vertical = 7.dp),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        BasicText(lbl, style = geo(700, 8.sp, fInk, tracking = 0.7.sp))
                                    }
                                }
                            }
                            Spacer(Modifier.height(14.dp))
                            ErebusAnimatedSection(targetState = selectedPlayer to filterType, label = "ledger-list") { _ ->
                                Column(Modifier.fillMaxWidth()) {
                                    BasicText("${playerEntries.size} ENTRIES FOR $selectedPlayer", style = geo(700, 9.sp, ink.copy(alpha = 0.6f), tracking = 1.sp))
                                    Spacer(Modifier.height(8.dp))
                                    if (playerEntries.isEmpty()) {
                                        BasicText("No matching ledger entries yet.", style = sans(400, 13.sp, ink.copy(alpha = 0.6f)))
                                    } else {
                                        playerEntries.take(60).forEach { tx ->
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
                                                        style = sansNum(800, 14.sp, ink),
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
                                }.getOrElse { "ENFORCED" }
                            }

                            Column(Modifier.fillMaxWidth().border(1.dp, hair, RoundedCornerShape(12.dp)).padding(14.dp)) {
                                BasicText("LEADERSHIP & GOVERNANCE RECORD", style = geo(700, 9.sp, Orange, tracking = 1.1.sp))
                                Spacer(Modifier.height(8.dp))
                                WealthMetricRow("Canonical Policy Leader", policy.context.leaderPlayerId, ink)
                                WealthMetricRow("Permanent Leadership Asset", formatTgc(policy.leadershipPremiumTgc), ink)
                                WealthMetricRow("Championship Title Award", formatTgc(Tgc(CHAMPIONSHIP_TITLE_TGC)), ink)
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
        BackPill(onBack, Modifier.align(Alignment.BottomStart))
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
