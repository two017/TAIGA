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
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.taiga.wealth.ContributionCategory
import app.taiga.wealth.GameWealthPolicy
import app.taiga.wealth.MatchSettlementRequest
import app.taiga.wealth.MatchVerificationStatus
import app.taiga.wealth.Tgc
import app.taiga.wealth.WagerBet
import app.taiga.wealth.WagerPool
import app.taiga.wealth.WagerPoolStatus
import app.taiga.wealth.WagerSettlementKind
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
import app.taiga.wealth.calculateSpendableTgc
import app.taiga.wealth.calculateWealthBalance
import app.taiga.wealth.computeWagerOdds
import app.taiga.wealth.planLeadershipPremiumCommand
import app.taiga.wealth.planMatchSettlement
import app.taiga.wealth.planWagerLedgerTransactions
import app.taiga.wealth.rankPlayersByEarnedWealth
import app.taiga.wealth.rankPlayersByNetWorth
import app.taiga.wealth.settleWagerPool
import app.taiga.wealth.validateContributionApproval
import app.taiga.wealth.validateWagerPlacement
import java.util.Locale
import kotlin.math.abs

private const val CHAMPIONSHIP_TITLE_TGC = 500L

internal val WAGER_GAMES = listOf(
    "ludo" to "LUDO",
    "pool" to "POOL",
    "duel" to "DUEL",
    "cricket" to "CRICKET",
    "handc" to "HAND C",
    "race1" to "F1",
    "bingo" to "BINGO",
    "rps" to "RPS",
    "dots" to "DOTS",
    "pfl" to "PFL",
    "among" to "AMONG",
    "digit" to "DIGIT",
)

internal fun provisionalPreviewPolicy(): WealthEconomyPolicy = WealthEconomyPolicy(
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

internal data class PreviewLedgerResult(
    val entries: List<WealthTransaction>,
    val settledMatches: Int,
    val skippedMatches: Int,
    val titlesCredited: Int,
    val settledPools: Int,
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

internal fun mergeWagerPools(local: List<WagerPool>, cloud: List<WagerPool>): List<WagerPool> {
    val map = LinkedHashMap<String, WagerPool>()
    local.forEach { map[it.poolId] = it }
    cloud.forEach { c ->
        val existing = map[c.poolId]
        if (existing == null) {
            map[c.poolId] = c
        } else {
            val mergedBets = (existing.bets + c.bets)
                .distinctBy { it.betId }
                .sortedBy { it.placedAt }
            // Keep more terminal status between local & cloud
            val statusRank = { st: WagerPoolStatus ->
                when (st) {
                    WagerPoolStatus.OPEN -> 0
                    WagerPoolStatus.LOCKED -> 1
                    WagerPoolStatus.SETTLED, WagerPoolStatus.REFUNDED, WagerPoolStatus.VOIDED -> 2
                }
            }
            val chosen = if (statusRank(existing.status) > statusRank(c.status)) existing else c
            map[c.poolId] = chosen.copy(bets = mergedBets)
        }
    }
    return map.values.sortedByDescending { it.createdAt }
}

internal fun buildPreviewLedger(
    archiveMatches: List<LoggedMatch>,
    wagerPools: List<WagerPool>,
    policy: WealthEconomyPolicy,
): PreviewLedgerResult {
    val index = WealthIdempotencyIndex()
    val entries = mutableListOf<WealthTransaction>()
    var settledMatches = 0
    var skippedMatches = 0
    var titlesCredited = 0
    var settledPools = 0

    // 1. ARYK's explicit permanent leadership valuation asset (never spendable for wagers)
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

    // 2. Confirmed historical championship titles from PROFILES shelves
    ORDER.forEach { playerId ->
        val profile = PROFILES[playerId] ?: return@forEach
        profile.shelves.forEach { shelf ->
            val slug = shelf.game.lowercase(Locale.US).replace(Regex("[^a-z0-9]+"), "-").trim('-')
            shelf.seasons.forEach { season ->
                val achId = "title-$slug-${season.lowercase(Locale.US).replace(Regex("[^a-z0-9]+"), "")}"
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

    // 3. Built-in historical archive + logged matches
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

    // 4. Settled / refunded / voided wager pools (strictly zero-sum pari-mutuel payouts)
    wagerPools.forEach { pool ->
        if (pool.status in setOf(WagerPoolStatus.SETTLED, WagerPoolStatus.REFUNDED, WagerPoolStatus.VOIDED) && pool.bets.isNotEmpty()) {
            val res = runCatching {
                settleWagerPool(
                    pool = pool,
                    winnerIds = pool.winnerIds.toSet(),
                    voided = pool.status == WagerPoolStatus.VOIDED,
                )
            }.getOrNull() ?: return@forEach
            val txs = planWagerLedgerTransactions(
                pool = pool,
                settlement = res,
                policyVersion = policy.context.policyVersion,
                createdAt = (pool.lockedAt ?: pool.createdAt).coerceAtLeast(100L),
            )
            var addedAny = false
            txs.forEach { tx ->
                if (index.register(tx.sourceKey)) {
                    entries += tx
                    addedAny = true
                }
            }
            if (addedAny) settledPools++
        }
    }

    return PreviewLedgerResult(
        entries = entries,
        settledMatches = settledMatches,
        skippedMatches = skippedMatches,
        titlesCredited = titlesCredited,
        settledPools = settledPools,
    )
}

internal fun mergeAuthoritativeAndPreviewLedger(
    cloudPosted: List<WealthTransaction>,
    previewEntries: List<WealthTransaction>,
): List<WealthTransaction> {
    if (cloudPosted.isEmpty()) return previewEntries
    val out = ArrayList<WealthTransaction>(cloudPosted.size + previewEntries.size)
    val seenKeys = HashSet<String>()
    val seenSlots = HashSet<String>()

    fun slotOf(tx: WealthTransaction): String = "${tx.type.name}|${tx.sourceId}|${tx.playerId}"

    cloudPosted.forEach { tx ->
        if (seenKeys.add(tx.sourceKey)) {
            seenSlots.add(slotOf(tx))
            out += tx
        }
    }
    previewEntries.forEach { tx ->
        if (tx.sourceKey in seenKeys) return@forEach
        if (tx.type != WealthEntryType.WAGER_STAKE &&
            tx.type != WealthEntryType.WAGER_PAYOUT &&
            tx.type != WealthEntryType.WAGER_REFUND &&
            slotOf(tx) in seenSlots
        ) {
            return@forEach
        }
        seenKeys.add(tx.sourceKey)
        seenSlots.add(slotOf(tx))
        out += tx
    }
    return out
}

internal fun formatTgc(value: Tgc): String = "%,d TGC".format(value.value)
internal fun formatSignedTgc(value: Tgc): String = (if (value.value > 0L) "+" else "") + formatTgc(value)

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

    var localPools by remember { mutableStateOf(WagerLocalStore.load(ctx)) }
    var cloudPools by remember { mutableStateOf<List<WagerPool>>(emptyList()) }
    var cloudPostedLedger by remember { mutableStateOf<List<WealthTransaction>>(emptyList()) }
    var peerVerifications: Map<String, String> by remember { mutableStateOf(emptyMap()) }
    var verifyFeedback by remember { mutableStateOf<String?>(null) }

    DisposableEffect(Unit) {
        val stopPools = ErebusCloud.listenWagerPools(ctx) { cloudPools = it }
        val stopLedger = ErebusCloud.listenWealthLedger(ctx) { cloudPostedLedger = it }
        val stopVerif = ErebusCloud.listenMatchVerifications(ctx) { peerVerifications = it }
        onDispose {
            stopPools()
            stopLedger()
            stopVerif()
        }
    }
    val allPools = remember(localPools, cloudPools) { mergeWagerPools(localPools, cloudPools) }
    val effectivePosted = remember(postedLedger, cloudPostedLedger) {
        if (postedLedger.isNotEmpty()) postedLedger else cloudPostedLedger
    }
    val isAuthoritative = effectivePosted.isNotEmpty()
    val preview = remember(archiveMatches, allPools) {
        buildPreviewLedger(archiveMatches, allPools, policy)
    }
    val ledger = remember(effectivePosted, preview) {
        mergeAuthoritativeAndPreviewLedger(effectivePosted, preview.entries)
    }
    val pendingPeerMatches = remember(matches, peerVerifications, me) {
        if (me == null || me !in ORDER) emptyList()
        else matches
            .filter { m ->
                m.id > 0L &&
                    m.source != RECORD &&
                    m.by.isNotBlank() &&
                    m.by != me &&
                    m.id.toString() !in peerVerifications &&
                    m.game in policy.gamePolicies
            }
            .sortedByDescending { it.at }
            .take(4)
    }

    val balances: Map<String, WealthBalance> = remember(ledger) {
        ORDER.associateWith { player -> calculateWealthBalance(player, ledger) }
    }
    val lockedStakesByPlayer: Map<String, Tgc> = remember(allPools) {
        val openPools = allPools.filter { it.status == WagerPoolStatus.OPEN || it.status == WagerPoolStatus.LOCKED }
        ORDER.associateWith { p ->
            Tgc(openPools.sumOf { pool -> pool.bets.filter { it.bettorId == p }.sumOf { it.amount.value } })
        }
    }
    val spendableByPlayer: Map<String, Tgc> = remember(balances, lockedStakesByPlayer) {
        ORDER.associateWith { p ->
            calculateSpendableTgc(
                balance = balances[p] ?: calculateWealthBalance(p, emptyList()),
                activeLockedStakes = lockedStakesByPlayer[p] ?: Tgc(0),
            )
        }
    }

    var section by remember { mutableIntStateOf(0) } // 0=Index, 1=Wagers, 2=Ledger, 3=Policy
    var rankingKind by remember { mutableStateOf(WealthRankingKind.NET_WORTH) }
    var selectedPlayer by remember(me) { mutableStateOf(if (me in ORDER) me!! else ORDER.first()) }
    var activeBettor by remember(me) { mutableStateOf(if (me in ORDER) me!! else ORDER.first()) }
    var filterMode by remember { mutableIntStateOf(0) } // 0=ALL, 1=PERF, 2=PART, 3=TITLES, 4=WAGERS

    // Wager creation & bet slip states
    var createExpanded by remember { mutableStateOf(false) }
    var newGameKey by remember { mutableStateOf("ludo") }
    var newTitle by remember { mutableStateOf("") }
    var newParticipants by remember { mutableStateOf(ORDER.toSet()) }
    var selectedPoolId by remember { mutableStateOf<String?>(null) }
    var backedTarget by remember { mutableStateOf(activeBettor) }
    var stakeInput by remember { mutableStateOf("100") }
    var settleWinners by remember { mutableStateOf<Set<String>>(emptySet()) }
    var wagerFeedback by remember { mutableStateOf<String?>(null) }

    val ranked = remember(balances, rankingKind) {
        if (rankingKind == WealthRankingKind.NET_WORTH) rankPlayersByNetWorth(balances.values)
        else rankPlayersByEarnedWealth(balances.values)
    }
    val maxPrimaryTgc = remember(ranked) { ranked.maxOfOrNull { it.primaryValue.value }?.coerceAtLeast(1L) ?: 1L }
    val activeBalance = balances[selectedPlayer] ?: calculateWealthBalance(selectedPlayer, emptyList())
    val playerEntries = remember(ledger, selectedPlayer, filterMode) {
        ledger.filter { tx ->
            tx.playerId == selectedPlayer && when (filterMode) {
                1 -> tx.type == WealthEntryType.MATCH_PERFORMANCE
                2 -> tx.type == WealthEntryType.MATCH_PARTICIPATION
                3 -> tx.type == WealthEntryType.ACHIEVEMENT
                4 -> tx.type in setOf(WealthEntryType.WAGER_STAKE, WealthEntryType.WAGER_PAYOUT, WealthEntryType.WAGER_REFUND)
                else -> true
            }
        }.sortedByDescending { it.createdAt }
    }

    fun savePoolLocally(updated: WagerPool) {
        val next = (listOf(updated) + localPools.filterNot { it.poolId == updated.poolId })
            .sortedByDescending { it.createdAt }
        localPools = next
        WagerLocalStore.save(ctx, next)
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
                BasicText("v1.5.2", style = geo(600, 8.sp, ink.copy(alpha = 0.5f), tracking = 1.sp))
            }

            Spacer(Modifier.height(16.dp))
            BasicText("TAIGA", style = sans(900, 44.sp, ink, tracking = (-2.2).sp, line = 41.sp))
            BasicText("WEALTH INDEX", style = sans(900, 40.sp, ink, tracking = (-2.0).sp, line = 38.sp))
            Spacer(Modifier.height(8.dp))
            BasicText(
                "Internal TAIGA Credits (TGC) — audited match wealth + zero-sum game wagers. ARYK's leadership valuation asset is kept separate and protected from betting.",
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
                    if (isAuthoritative) "AUTHORITATIVE POSTED LEDGER" else "ARCHIVE-BACKED LEDGER · POLICY v1",
                    style = geo(700, 8.sp, Orange, tracking = 1.1.sp),
                )
                Spacer(Modifier.height(4.dp))
                BasicText(
                    if (isAuthoritative) {
                        "Synced ${effectivePosted.size} posted Firestore entries + ${preview.settledMatches} archive matches & ${preview.settledPools} settled pools."
                    } else {
                        "Tracking ${preview.settledMatches} matches, ${preview.titlesCredited} titles, and ${preview.settledPools} settled wager pools (${preview.skippedMatches} incomplete skipped)."
                    },
                    style = sans(400, 11.sp, ink.copy(alpha = 0.72f), line = 16.sp),
                )
            }

            if (pendingPeerMatches.isNotEmpty()) {
                Spacer(Modifier.height(10.dp))
                Column(
                    Modifier.fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(ink.copy(alpha = 0.045f))
                        .border(1.dp, Orange.copy(alpha = 0.45f), RoundedCornerShape(10.dp))
                        .padding(12.dp),
                ) {
                    BasicText("PEER MATCH VERIFICATION (${pendingPeerMatches.size})", style = geo(700, 8.sp, Orange, tracking = 1.sp))
                    Spacer(Modifier.height(3.dp))
                    BasicText(
                        "Confirm a friend's logged match so the backend Wealth worker posts official TGC rewards.",
                        style = sans(400, 10.5.sp, ink.copy(alpha = 0.72f), line = 14.sp),
                    )
                    verifyFeedback?.let { msg ->
                        Spacer(Modifier.height(5.dp))
                        BasicText(msg, style = sans(600, 10.5.sp, Orange))
                    }
                    Spacer(Modifier.height(8.dp))
                    pendingPeerMatches.forEach { m ->
                        Row(
                            Modifier.fillMaxWidth().padding(vertical = 3.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(Modifier.weight(1f).padding(end = 8.dp)) {
                                BasicText(m.title.ifBlank { m.game.uppercase(Locale.US) }, style = sans(700, 11.5.sp, ink), maxLines = 1)
                                BasicText("Logged by ${m.by}", style = geo(600, 7.5.sp, ink.copy(alpha = 0.55f)))
                            }
                            BasicText(
                                "CONFIRM →",
                                Modifier
                                    .clip(RoundedCornerShape(6.dp))
                                    .background(Orange)
                                    .press("verify-m-${m.id}") {
                                        val confirmer = me ?: return@press
                                        ErebusCloud.confirmMatchVerification(ctx, m.id.toString(), confirmer) { err ->
                                            verifyFeedback = err ?: "Verified ${m.title.ifBlank { m.game }} — TGC posts on next cycle!"
                                        }
                                    }
                                    .padding(horizontal = 9.dp, vertical = 6.dp),
                                style = geo(700, 7.5.sp, OnAccent, tracking = 0.7.sp),
                            )
                        }
                    }
                }
            }

            Spacer(Modifier.height(18.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                listOf("INDEX", "WAGERS", "LEDGER", "POLICY").forEachIndexed { idx, label ->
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
                        BasicText(label, style = geo(700, 8.5.sp, pillInk, tracking = 0.8.sp))
                    }
                }
            }

            Spacer(Modifier.height(18.dp))

            ErebusAnimatedSection(targetState = section, label = "wealth-section") { activeSection ->
                Column(Modifier.fillMaxWidth()) {
                    when (activeSection) {
                        // ---------------- 0. INDEX ----------------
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
                                val pBalance = balances[row.playerId]
                                val pSpendable = spendableByPlayer[row.playerId] ?: Tgc(0)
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
                                        "Earned: ${formatTgc(row.earned)}  ·  Wager P&L: ${formatSignedTgc(pBalance?.wagerNet ?: Tgc(0))}  ·  Spendable: ${formatTgc(pSpendable)}",
                                        style = sans(400, 11.sp, ink.copy(alpha = 0.65f)),
                                    )
                                }
                            }

                            Spacer(Modifier.height(18.dp))
                            ErebusAnimatedSection(targetState = selectedPlayer, label = "wealth-breakdown") { chosen ->
                                val b = balances[chosen] ?: activeBalance
                                val sp = spendableByPlayer[chosen] ?: Tgc(0)
                                val locked = lockedStakesByPlayer[chosen] ?: Tgc(0)
                                Column(Modifier.fillMaxWidth().border(1.dp, hair, RoundedCornerShape(12.dp)).padding(14.dp)) {
                                    BasicText("$chosen  /  BALANCE BREAKDOWN", style = geo(700, 9.sp, Orange, tracking = 1.1.sp))
                                    Spacer(Modifier.height(10.dp))
                                    WealthMetricRow("Earned match & title wealth", formatTgc(b.earned), ink)
                                    WealthMetricRow("Game wager P&L (zero-sum)", formatSignedTgc(b.wagerNet), if (b.wagerNet.value >= 0L) ink else Orange)
                                    WealthMetricRow("Locked in open bets", formatTgc(locked), ink)
                                    WealthMetricRow("Spendable TGC (ready to bid)", formatTgc(sp), Orange)
                                    WealthMetricRow("Leadership valuation asset (locked)", formatTgc(b.leadershipPremium), ink)
                                    WealthMetricRow("Posted ledger entries", "${b.postedEntryCount}", ink)
                                    Spacer(Modifier.height(8.dp))
                                    Box(Modifier.fillMaxWidth().height(1.dp).background(hair))
                                    Spacer(Modifier.height(8.dp))
                                    WealthMetricRow("Authoritative Net Worth", formatTgc(b.netWorth), Orange)
                                }
                            }
                        }

                        // ---------------- 1. WAGERS (GAME BETTING) ----------------
                        1 -> {
                            val bettorSpendable = spendableByPlayer[activeBettor] ?: Tgc(0)
                            val bettorLocked = lockedStakesByPlayer[activeBettor] ?: Tgc(0)
                            val bettorWagerNet = balances[activeBettor]?.wagerNet ?: Tgc(0)

                            // Bettor wallet bar
                            Column(
                                Modifier.fillMaxWidth()
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(ink)
                                    .padding(14.dp),
                            ) {
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                                    BasicText("BETTOR WALLET · $activeBettor", style = geo(700, 8.5.sp, Orange, tracking = 1.1.sp))
                                    BasicText(
                                        if (me == activeBettor) "VERIFIED ME" else "LOCAL PREVIEW",
                                        style = geo(700, 7.5.sp, bg.copy(alpha = 0.65f), tracking = 0.8.sp),
                                    )
                                }
                                Spacer(Modifier.height(6.dp))
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.Bottom) {
                                    BasicText(formatTgc(bettorSpendable), style = sansNum(900, 28.sp, bg, tracking = (-0.8).sp))
                                    BasicText("SPENDABLE", style = geo(700, 8.sp, Orange, tracking = 1.sp))
                                }
                                Spacer(Modifier.height(6.dp))
                                BasicText(
                                    "In active bets: ${formatTgc(bettorLocked)}  ·  Settled P&L: ${formatSignedTgc(bettorWagerNet)}",
                                    style = sans(400, 11.sp, bg.copy(alpha = 0.72f)),
                                )
                                if (activeBettor == "ARYK") {
                                    Spacer(Modifier.height(3.dp))
                                    BasicText(
                                        "Leadership asset (15,000 TGC) is protected and cannot be wagered.",
                                        style = sans(400, 10.sp, Orange),
                                    )
                                }
                                Spacer(Modifier.height(10.dp))
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                                    ORDER.forEach { p ->
                                        val isCur = p == activeBettor
                                        Box(
                                            Modifier.weight(1f)
                                                .clip(RoundedCornerShape(6.dp))
                                                .background(if (isCur) Orange else bg.copy(alpha = 0.12f))
                                                .press("wager-bettor-$p") {
                                                    activeBettor = p
                                                    wagerFeedback = null
                                                }
                                                .padding(vertical = 6.dp),
                                            contentAlignment = Alignment.Center,
                                        ) {
                                            BasicText(p, style = geo(700, 8.sp, if (isCur) OnAccent else bg, tracking = 0.7.sp))
                                        }
                                    }
                                }
                            }

                            Spacer(Modifier.height(12.dp))

                            // Open new game pool accordion
                            Column(
                                Modifier.fillMaxWidth()
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(ink.copy(alpha = 0.035f))
                                    .border(1.dp, if (createExpanded) Orange else hair, RoundedCornerShape(12.dp))
                                    .animateContentSize(tween(220, easing = FastOutSlowInEasing))
                                    .padding(13.dp),
                            ) {
                                Row(
                                    Modifier.fillMaxWidth().press("wager-toggle-create") { createExpanded = !createExpanded },
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    BasicText("+ OPEN NEW GAME WAGER POOL", style = geo(700, 9.sp, Orange, tracking = 1.sp))
                                    BasicText(if (createExpanded) "HIDE" else "EXPAND", style = geo(700, 8.sp, ink.copy(alpha = 0.55f), tracking = 0.8.sp))
                                }

                                if (createExpanded) {
                                    Spacer(Modifier.height(12.dp))
                                    BasicText("1. SELECT GAME", style = geo(700, 8.sp, ink.copy(alpha = 0.6f), tracking = 0.9.sp))
                                    Spacer(Modifier.height(6.dp))
                                    WAGER_GAMES.chunked(4).forEach { rowGames ->
                                        Row(Modifier.fillMaxWidth().padding(vertical = 2.dp), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                                            rowGames.forEach { (gKey, gLbl) ->
                                                val active = newGameKey == gKey
                                                Box(
                                                    Modifier.weight(1f)
                                                        .clip(RoundedCornerShape(6.dp))
                                                        .background(if (active) Orange else ink.copy(alpha = 0.05f))
                                                        .border(1.dp, if (active) Orange else hair, RoundedCornerShape(6.dp))
                                                        .press("wager-game-$gKey") { newGameKey = gKey }
                                                        .padding(vertical = 7.dp),
                                                    contentAlignment = Alignment.Center,
                                                ) {
                                                    BasicText(gLbl, style = geo(700, 7.5.sp, if (active) OnAccent else ink, tracking = 0.5.sp))
                                                }
                                            }
                                        }
                                    }

                                    Spacer(Modifier.height(10.dp))
                                    BasicText("2. MATCH LABEL (OPTIONAL)", style = geo(700, 8.sp, ink.copy(alpha = 0.6f), tracking = 0.9.sp))
                                    Spacer(Modifier.height(5.dp))
                                    Box(
                                        Modifier.fillMaxWidth()
                                            .clip(RoundedCornerShape(8.dp))
                                            .background(bg)
                                            .border(1.dp, hair, RoundedCornerShape(8.dp))
                                            .padding(horizontal = 11.dp, vertical = 9.dp),
                                    ) {
                                        if (newTitle.isEmpty()) {
                                            BasicText(
                                                "${GAME_META[newGameKey]?.name ?: newGameKey.uppercase(Locale.US)} Live Match",
                                                style = sans(400, 12.sp, ink.copy(alpha = 0.4f)),
                                            )
                                        }
                                        BasicTextField(
                                            value = newTitle,
                                            onValueChange = { if (it.length <= 60) newTitle = it },
                                            singleLine = true,
                                            textStyle = sans(600, 13.sp, ink),
                                            cursorBrush = SolidColor(Orange),
                                            modifier = Modifier.fillMaxWidth(),
                                        )
                                    }

                                    Spacer(Modifier.height(10.dp))
                                    BasicText("3. PLAYERS IN THIS MATCH (TAP TO TOGGLE)", style = geo(700, 8.sp, ink.copy(alpha = 0.6f), tracking = 0.9.sp))
                                    Spacer(Modifier.height(6.dp))
                                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                                        ORDER.forEach { p ->
                                            val inc = p in newParticipants
                                            Box(
                                                Modifier.weight(1f)
                                                    .clip(RoundedCornerShape(7.dp))
                                                    .background(if (inc) ink else ink.copy(alpha = 0.04f))
                                                    .border(1.dp, if (inc) ink else hair, RoundedCornerShape(7.dp))
                                                    .press("wager-np-$p") {
                                                        newParticipants = if (inc && newParticipants.size > 2) {
                                                            newParticipants - p
                                                        } else {
                                                            newParticipants + p
                                                        }
                                                    }
                                                    .padding(vertical = 8.dp),
                                                contentAlignment = Alignment.Center,
                                            ) {
                                                BasicText(p, style = geo(700, 8.5.sp, if (inc) bg else ink, tracking = 0.7.sp))
                                            }
                                        }
                                    }

                                    Spacer(Modifier.height(12.dp))
                                    Box(
                                        Modifier.fillMaxWidth()
                                            .clip(RoundedCornerShape(8.dp))
                                            .background(Orange)
                                            .press("wager-create-submit") {
                                                val now = System.currentTimeMillis()
                                                val label = newTitle.trim().ifBlank {
                                                    "${GAME_META[newGameKey]?.name ?: newGameKey.uppercase(Locale.US)} Live Match"
                                                }
                                                val pool = WagerPool(
                                                    poolId = "pool_${newGameKey}_$now",
                                                    gameKey = newGameKey,
                                                    matchTitle = label,
                                                    createdBy = if (me in ORDER) me!! else activeBettor,
                                                    participants = ORDER.filter { it in newParticipants },
                                                    status = WagerPoolStatus.OPEN,
                                                    createdAt = now,
                                                )
                                                savePoolLocally(pool)
                                                selectedPoolId = pool.poolId
                                                backedTarget = if (activeBettor in pool.participants) activeBettor else pool.participants.first()
                                                settleWinners = emptySet()
                                                createExpanded = false
                                                newTitle = ""
                                                ErebusCloud.createWagerPool(ctx, pool) { err ->
                                                    wagerFeedback = err ?: "Live wager pool opened & synced to cloud!"
                                                }
                                            }
                                            .padding(vertical = 11.dp),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        ArrowText("OPEN BETTING POOL  →", style = geo(700, 9.sp, OnAccent, tracking = 1.sp))
                                    }
                                }
                            }

                            wagerFeedback?.let { msg ->
                                Spacer(Modifier.height(10.dp))
                                BasicText(msg, style = sans(600, 11.sp, Orange, line = 16.sp))
                            }

                            Spacer(Modifier.height(16.dp))
                            BasicText("WAGER POOLS (${allPools.size})", style = geo(700, 8.5.sp, ink.copy(alpha = 0.6f), tracking = 1.sp))
                            Spacer(Modifier.height(8.dp))

                            if (allPools.isEmpty()) {
                                Column(
                                    Modifier.fillMaxWidth()
                                        .border(1.dp, hair, RoundedCornerShape(10.dp))
                                        .padding(14.dp),
                                ) {
                                    BasicText("No wager pools yet.", style = sans(700, 13.sp, ink))
                                    Spacer(Modifier.height(4.dp))
                                    BasicText(
                                        "Tap '+ OPEN NEW GAME WAGER POOL' above before any Ludo, Pool, Duel, or Cricket game. Anyone can back themselves or vote any rival for any amount of spendable TGC.",
                                        style = sans(400, 12.sp, ink.copy(alpha = 0.68f), line = 17.sp),
                                    )
                                }
                            } else {
                                allPools.forEach { pool ->
                                    val expanded = selectedPoolId == pool.poolId || (selectedPoolId == null && pool.poolId == allPools.first().poolId)
                                    val odds = remember(pool) { runCatching { computeWagerOdds(pool) }.getOrDefault(emptyList()) }
                                    val isOpen = pool.status == WagerPoolStatus.OPEN
                                    val isLocked = pool.status == WagerPoolStatus.LOCKED
                                    val isDone = pool.status in setOf(WagerPoolStatus.SETTLED, WagerPoolStatus.REFUNDED, WagerPoolStatus.VOIDED)
                                    val borderCol = rememberErebusColor(
                                        if (expanded) Orange else hair,
                                        "wp-bd-${pool.poolId}",
                                    )

                                    Column(
                                        Modifier.fillMaxWidth()
                                            .padding(vertical = 5.dp)
                                            .clip(RoundedCornerShape(12.dp))
                                            .background(ink.copy(alpha = 0.03f))
                                            .border(if (expanded) 1.5.dp else 1.dp, borderCol, RoundedCornerShape(12.dp))
                                            .animateContentSize(tween(220, easing = FastOutSlowInEasing))
                                            .padding(13.dp),
                                    ) {
                                        // Header
                                        Row(
                                            Modifier.fillMaxWidth().press("wp-sel-${pool.poolId}") {
                                                selectedPoolId = pool.poolId
                                                if (backedTarget !in pool.participants) {
                                                    backedTarget = if (activeBettor in pool.participants) activeBettor else pool.participants.first()
                                                }
                                                settleWinners = emptySet()
                                            },
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.CenterVertically,
                                        ) {
                                            Column(Modifier.weight(1f)) {
                                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                                    BasicText(
                                                        pool.status.name,
                                                        Modifier.background(if (isOpen) Orange else ink).padding(horizontal = 6.dp, vertical = 2.dp),
                                                        style = geo(700, 7.sp, if (isOpen) OnAccent else bg, tracking = 0.8.sp),
                                                    )
                                                    BasicText(
                                                        (GAME_META[pool.gameKey]?.name ?: pool.gameKey).uppercase(Locale.US),
                                                        style = geo(700, 8.sp, Orange, tracking = 0.9.sp),
                                                    )
                                                }
                                                Spacer(Modifier.height(4.dp))
                                                BasicText(pool.matchTitle, style = sans(800, 15.sp, ink))
                                            }
                                            Column(horizontalAlignment = Alignment.End) {
                                                BasicText("POT", style = geo(700, 7.sp, ink.copy(alpha = 0.5f), tracking = 0.8.sp))
                                                BasicText(formatTgc(pool.totalPool), style = sansNum(900, 16.sp, Orange))
                                            }
                                        }

                                        // Live Odds Board
                                        Spacer(Modifier.height(10.dp))
                                        odds.forEach { o ->
                                            val multLabel = o.impliedMultiplier?.let { String.format(Locale.US, "%.2fx", it) } ?: "—"
                                            val isWinner = o.playerId in pool.winnerIds
                                            Column(Modifier.fillMaxWidth().padding(vertical = 3.dp)) {
                                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                                    BasicText(
                                                        o.playerId +
                                                            (if (o.playerId == activeBettor) " (YOU)" else "") +
                                                            (if (isWinner) " ★ WINNER" else ""),
                                                        style = sans(700, 12.sp, if (isWinner) Orange else ink),
                                                    )
                                                    BasicText(
                                                        "${formatTgc(o.totalBacked)}  ·  $multLabel",
                                                        style = geo(700, 8.5.sp, if (o.totalBacked.value > 0L) Orange else ink.copy(alpha = 0.45f), tracking = 0.4.sp),
                                                    )
                                                }
                                                Spacer(Modifier.height(3.dp))
                                                ErebusAnimatedBar(
                                                    fraction = (o.poolSharePct / 100.0).toFloat(),
                                                    fillColor = if (isWinner || o.playerId == backedTarget) Orange else ink.copy(alpha = 0.5f),
                                                    trackColor = ink.copy(alpha = 0.08f),
                                                    height = 5.dp,
                                                    label = "odds-${pool.poolId}-${o.playerId}",
                                                )
                                            }
                                        }

                                        if (expanded) {
                                            // Place a bid when OPEN
                                            if (isOpen) {
                                                Spacer(Modifier.height(12.dp))
                                                Box(Modifier.fillMaxWidth().height(1.dp).background(hair))
                                                Spacer(Modifier.height(10.dp))

                                                val effectiveTarget = if (backedTarget in pool.participants) backedTarget else pool.participants.first()
                                                BasicText("BACK YOURSELF OR VOTE ANY PLAYER", style = geo(700, 8.sp, Orange, tracking = 0.9.sp))
                                                Spacer(Modifier.height(6.dp))
                                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                                                    pool.participants.forEach { p ->
                                                        val picked = p == effectiveTarget
                                                        val pBg = rememberErebusColor(if (picked) Orange else ink.copy(alpha = 0.05f), "bk-bg-${pool.poolId}-$p")
                                                        val pInk = rememberErebusColor(if (picked) OnAccent else ink, "bk-ink-${pool.poolId}-$p")
                                                        Box(
                                                            Modifier.weight(1f)
                                                                .clip(RoundedCornerShape(7.dp))
                                                                .background(pBg)
                                                                .border(1.dp, if (picked) Orange else hair, RoundedCornerShape(7.dp))
                                                                .press("bk-${pool.poolId}-$p") { backedTarget = p }
                                                                .padding(vertical = 8.dp),
                                                            contentAlignment = Alignment.Center,
                                                        ) {
                                                            BasicText(
                                                                if (p == activeBettor) "$p·ME" else p,
                                                                style = geo(700, 8.sp, pInk, tracking = 0.6.sp),
                                                            )
                                                        }
                                                    }
                                                }

                                                Spacer(Modifier.height(10.dp))
                                                BasicText("STAKE AMOUNT (ANY TGC)", style = geo(700, 8.sp, ink.copy(alpha = 0.6f), tracking = 0.9.sp))
                                                Spacer(Modifier.height(5.dp))
                                                Row(
                                                    Modifier.fillMaxWidth()
                                                        .clip(RoundedCornerShape(8.dp))
                                                        .background(bg)
                                                        .border(1.dp, Orange.copy(alpha = 0.6f), RoundedCornerShape(8.dp))
                                                        .padding(horizontal = 12.dp, vertical = 9.dp),
                                                    verticalAlignment = Alignment.CenterVertically,
                                                    horizontalArrangement = Arrangement.SpaceBetween,
                                                ) {
                                                    BasicTextField(
                                                        value = stakeInput,
                                                        onValueChange = { raw ->
                                                            val digits = raw.filter { it.isDigit() }.take(7)
                                                            stakeInput = digits
                                                        },
                                                        singleLine = true,
                                                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                                        textStyle = sansNum(800, 20.sp, ink),
                                                        cursorBrush = SolidColor(Orange),
                                                        modifier = Modifier.weight(1f),
                                                    )
                                                    BasicText("TGC", style = geo(700, 9.sp, Orange, tracking = 1.sp))
                                                }

                                                Spacer(Modifier.height(6.dp))
                                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                                    listOf(50L to "+50", 100L to "+100", 250L to "+250", 500L to "+500").forEach { (delta, lbl) ->
                                                        Box(
                                                            Modifier.weight(1f)
                                                                .clip(RoundedCornerShape(6.dp))
                                                                .background(ink.copy(alpha = 0.06f))
                                                                .press("chip-$delta") {
                                                                    val cur = stakeInput.toLongOrNull() ?: 0L
                                                                    val next = (cur + delta).coerceAtMost(bettorSpendable.value.coerceAtLeast(delta))
                                                                    stakeInput = next.toString()
                                                                }
                                                                .padding(vertical = 6.dp),
                                                            contentAlignment = Alignment.Center,
                                                        ) {
                                                            BasicText(lbl, style = geo(700, 7.5.sp, ink, tracking = 0.4.sp))
                                                        }
                                                    }
                                                    Box(
                                                        Modifier.weight(1f)
                                                            .clip(RoundedCornerShape(6.dp))
                                                            .background(ink)
                                                            .press("chip-max") { stakeInput = bettorSpendable.value.toString() }
                                                            .padding(vertical = 6.dp),
                                                        contentAlignment = Alignment.Center,
                                                    ) {
                                                        BasicText("ALL IN", style = geo(700, 7.sp, bg, tracking = 0.4.sp))
                                                    }
                                                }

                                                // Live estimated return preview
                                                val typedAmt = stakeInput.toLongOrNull() ?: 0L
                                                if (typedAmt > 0L) {
                                                    val newTotal = pool.totalPool.value + typedAmt
                                                    val sideAfter = pool.bets.filter { it.backedPlayerId == effectiveTarget }.sumOf { it.amount.value } + typedAmt
                                                    val estGross = if (sideAfter > 0L) (typedAmt * newTotal) / sideAfter else typedAmt
                                                    val estNet = estGross - typedAmt
                                                    Spacer(Modifier.height(6.dp))
                                                    BasicText(
                                                        if (newTotal == sideAfter) {
                                                            "Est. return if $effectiveTarget wins: ${formatTgc(Tgc(typedAmt))} (needs an opposing bet to multiply)"
                                                        } else {
                                                            "Est. return if $effectiveTarget wins: ${formatTgc(Tgc(estGross))} (${formatSignedTgc(Tgc(estNet))} profit)"
                                                        },
                                                        style = sans(500, 11.sp, ink.copy(alpha = 0.78f)),
                                                    )
                                                }

                                                Spacer(Modifier.height(10.dp))
                                                Box(
                                                    Modifier.fillMaxWidth()
                                                        .clip(RoundedCornerShape(8.dp))
                                                        .background(Orange)
                                                        .press("place-bet-${pool.poolId}") {
                                                            val amt = stakeInput.toLongOrNull() ?: 0L
                                                            val check = runCatching {
                                                                validateWagerPlacement(
                                                                    pool = pool,
                                                                    bettorId = activeBettor,
                                                                    backedPlayerId = effectiveTarget,
                                                                    amount = Tgc(amt),
                                                                    spendableBalance = bettorSpendable,
                                                                )
                                                            }
                                                            if (check.isFailure) {
                                                                wagerFeedback = check.exceptionOrNull()?.message ?: "Invalid wager."
                                                            } else {
                                                                val now = System.currentTimeMillis()
                                                                val bet = WagerBet(
                                                                    betId = "bet_${activeBettor}_$now",
                                                                    poolId = pool.poolId,
                                                                    bettorId = activeBettor,
                                                                    backedPlayerId = effectiveTarget,
                                                                    amount = Tgc(amt),
                                                                    placedAt = now,
                                                                )
                                                                savePoolLocally(pool.copy(bets = pool.bets + bet))
                                                                if (me in ORDER && activeBettor != me) {
                                                                    wagerFeedback = "Saved locally for $activeBettor — cloud bets must be placed from $activeBettor's signed-in phone."
                                                                } else {
                                                                    ErebusCloud.placeWagerBet(ctx, bet) { err ->
                                                                        wagerFeedback = err
                                                                            ?: "$activeBettor staked ${formatTgc(Tgc(amt))} on $effectiveTarget!"
                                                                    }
                                                                }
                                                            }
                                                        }
                                                        .padding(vertical = 11.dp),
                                                    contentAlignment = Alignment.Center,
                                                ) {
                                                    ArrowText(
                                                        "PLACE WAGER (${formatTgc(Tgc(typedAmt.coerceAtLeast(0L)))}) ON $effectiveTarget  →",
                                                        style = geo(700, 8.5.sp, OnAccent, tracking = 0.8.sp),
                                                    )
                                                }
                                            }

                                            // Bet feed inside pool
                                            if (pool.bets.isNotEmpty()) {
                                                Spacer(Modifier.height(12.dp))
                                                BasicText("PLACED BETS (${pool.bets.size})", style = geo(700, 8.sp, ink.copy(alpha = 0.6f), tracking = 0.9.sp))
                                                Spacer(Modifier.height(5.dp))
                                                pool.bets.forEach { b ->
                                                    Row(
                                                        Modifier.fillMaxWidth().padding(vertical = 2.dp),
                                                        horizontalArrangement = Arrangement.SpaceBetween,
                                                    ) {
                                                        ArrowText(
                                                            "${b.bettorId} → ${b.backedPlayerId}" + if (b.bettorId == b.backedPlayerId) " (SELF)" else "",
                                                            style = sans(600, 11.sp, ink),
                                                        )
                                                        BasicText(formatTgc(b.amount), style = geo(700, 8.5.sp, Orange))
                                                    }
                                                }
                                            }

                                            // Lock, Settle & Void controls
                                            if (!isDone) {
                                                Spacer(Modifier.height(12.dp))
                                                Box(Modifier.fillMaxWidth().height(1.dp).background(hair))
                                                Spacer(Modifier.height(10.dp))

                                                if (isOpen) {
                                                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                                        Box(
                                                            Modifier.weight(1f)
                                                                .clip(RoundedCornerShape(7.dp))
                                                                .background(ink)
                                                                .press("lock-${pool.poolId}") {
                                                                    val now = System.currentTimeMillis()
                                                                    savePoolLocally(pool.copy(status = WagerPoolStatus.LOCKED, lockedAt = now))
                                                                    ErebusCloud.updateWagerPoolStatus(ctx, pool.poolId, "LOCKED", now, emptyList()) { err ->
                                                                        wagerFeedback = err ?: "Pool locked — match in progress, no new bids."
                                                                    }
                                                                }
                                                                .padding(vertical = 8.dp),
                                                            contentAlignment = Alignment.Center,
                                                        ) {
                                                            BasicText("LOCK BETS", style = geo(700, 8.sp, bg, tracking = 0.8.sp))
                                                        }
                                                        Box(
                                                            Modifier.weight(1f)
                                                                .clip(RoundedCornerShape(7.dp))
                                                                .border(1.dp, hair, RoundedCornerShape(7.dp))
                                                                .press("void-${pool.poolId}") {
                                                                    val now = System.currentTimeMillis()
                                                                    savePoolLocally(pool.copy(status = WagerPoolStatus.VOIDED, lockedAt = now))
                                                                    ErebusCloud.updateWagerPoolStatus(ctx, pool.poolId, "VOIDED", now, emptyList()) { err ->
                                                                        wagerFeedback = err ?: "Pool voided — all stakes refunded 100%."
                                                                    }
                                                                }
                                                                .padding(vertical = 8.dp),
                                                            contentAlignment = Alignment.Center,
                                                        ) {
                                                            BasicText("VOID & REFUND", style = geo(700, 8.sp, ink, tracking = 0.8.sp))
                                                        }
                                                    }
                                                }

                                                if (pool.bets.isNotEmpty() && (isLocked || isOpen)) {
                                                    Spacer(Modifier.height(10.dp))
                                                    BasicText("SETTLE RESULT — TAP WINNER(S)", style = geo(700, 8.sp, ink.copy(alpha = 0.65f), tracking = 0.9.sp))
                                                    Spacer(Modifier.height(5.dp))
                                                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                                                        pool.participants.forEach { p ->
                                                            val sel = p in settleWinners
                                                            Box(
                                                                Modifier.weight(1f)
                                                                    .clip(RoundedCornerShape(7.dp))
                                                                    .background(if (sel) Orange else ink.copy(alpha = 0.05f))
                                                                    .border(1.dp, if (sel) Orange else hair, RoundedCornerShape(7.dp))
                                                                    .press("win-${pool.poolId}-$p") {
                                                                        settleWinners = if (sel) settleWinners - p else settleWinners + p
                                                                    }
                                                                    .padding(vertical = 7.dp),
                                                                contentAlignment = Alignment.Center,
                                                            ) {
                                                                BasicText(p, style = geo(700, 8.sp, if (sel) OnAccent else ink, tracking = 0.7.sp))
                                                            }
                                                        }
                                                    }
                                                    Spacer(Modifier.height(7.dp))
                                                    Box(
                                                        Modifier.fillMaxWidth()
                                                            .clip(RoundedCornerShape(8.dp))
                                                            .background(if (settleWinners.isNotEmpty()) ink else ink.copy(alpha = 0.25f))
                                                            .press("settle-${pool.poolId}") {
                                                                if (settleWinners.isEmpty()) {
                                                                    wagerFeedback = "Select at least one winner above to settle this pool."
                                                                } else {
                                                                    val res = settleWagerPool(pool, settleWinners)
                                                                    val now = System.currentTimeMillis()
                                                                    val finalStatus = if (res.kind == WagerSettlementKind.REFUND_ALL) {
                                                                        WagerPoolStatus.REFUNDED
                                                                    } else {
                                                                        WagerPoolStatus.SETTLED
                                                                    }
                                                                    val winnersList = settleWinners.sorted()
                                                                    savePoolLocally(
                                                                        pool.copy(
                                                                            status = finalStatus,
                                                                            lockedAt = pool.lockedAt ?: now,
                                                                            winnerIds = winnersList,
                                                                        ),
                                                                    )
                                                                    settleWinners = emptySet()
                                                                    ErebusCloud.updateWagerPoolStatus(ctx, pool.poolId, "READY_TO_SETTLE", pool.lockedAt ?: now, winnersList) { err ->
                                                                        wagerFeedback = if (err == null) "${res.note} (synced to cloud)" else "${res.note} · Cloud: $err"
                                                                    }
                                                                }
                                                            }
                                                            .padding(vertical = 9.dp),
                                                        contentAlignment = Alignment.Center,
                                                    ) {
                                                        ArrowText("SETTLE & PAY OUT POOL  →", style = geo(700, 8.5.sp, bg, tracking = 0.8.sp))
                                                    }
                                                }
                                            } else {
                                                // Settled / Refunded summary
                                                val settledRes = remember(pool) {
                                                    runCatching {
                                                        settleWagerPool(pool, pool.winnerIds.toSet(), voided = pool.status == WagerPoolStatus.VOIDED)
                                                    }.getOrNull()
                                                }
                                                if (settledRes != null) {
                                                    Spacer(Modifier.height(10.dp))
                                                    Column(Modifier.fillMaxWidth().background(Orange.copy(alpha = 0.10f)).clip(RoundedCornerShape(8.dp)).padding(10.dp)) {
                                                        BasicText(settledRes.note, style = sans(600, 11.sp, ink, line = 16.sp))
                                                        settledRes.payouts.forEach { p ->
                                                            Spacer(Modifier.height(3.dp))
                                                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                                                BasicText("${p.bettorId} (on ${p.backedPlayerId})", style = sans(400, 11.sp, ink.copy(alpha = 0.8f)))
                                                                BasicText(
                                                                    "${formatTgc(p.payout)} (${formatSignedTgc(p.netProfit)})",
                                                                    style = geo(700, 8.sp, if (p.netProfit.value >= 0L) Orange else ink.copy(alpha = 0.6f)),
                                                                )
                                                            }
                                                        }
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }

                        // ---------------- 2. LEDGER ----------------
                        2 -> {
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
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                listOf("ALL", "PERF", "PART", "TITLES", "WAGERS").forEachIndexed { idx, lbl ->
                                    val active = filterMode == idx
                                    val fBg = rememberErebusColor(if (active) ink else ink.copy(alpha = 0.04f), "lf-bg-$lbl")
                                    val fInk = rememberErebusColor(if (active) bg else ink, "lf-ink-$lbl")
                                    Box(
                                        Modifier.weight(1f)
                                            .clip(RoundedCornerShape(7.dp))
                                            .background(fBg)
                                            .border(1.dp, if (active) ink else hair, RoundedCornerShape(7.dp))
                                            .press("ledger-f-$idx") { filterMode = idx }
                                            .padding(vertical = 7.dp),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        BasicText(lbl, style = geo(700, 7.sp, fInk, tracking = 0.5.sp))
                                    }
                                }
                            }
                            Spacer(Modifier.height(14.dp))
                            ErebusAnimatedSection(targetState = selectedPlayer to filterMode, label = "ledger-list") { _ ->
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
                                                        formatSignedTgc(tx.amount),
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

                        // ---------------- 3. POLICY ----------------
                        3 -> {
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
                                BasicText("LEADERSHIP & WAGER GOVERNANCE", style = geo(700, 9.sp, Orange, tracking = 1.1.sp))
                                Spacer(Modifier.height(8.dp))
                                WealthMetricRow("Canonical Policy Leader", policy.context.leaderPlayerId, ink)
                                WealthMetricRow("Leadership Valuation Asset", "${formatTgc(policy.leadershipPremiumTgc)} (non-wagerable)", ink)
                                WealthMetricRow("Championship Title Award", formatTgc(Tgc(CHAMPIONSHIP_TITLE_TGC)), ink)
                                WealthMetricRow("Game Wager Model", "Zero-sum pari-mutuel (100% conserved)", Orange)
                                WealthMetricRow("Unopposed / Voided Pools", "Exact 100% refund to all bettors", ink)
                                WealthMetricRow("Ledger Immutability", "Append-only + 1:1 reversals", ink)
                                WealthMetricRow("Self-Approval Guard", selfApprovalCheck, Orange)
                                Spacer(Modifier.height(10.dp))
                                BasicText(
                                    "Only earned/spendable TGC can be staked on game wagers. Winners split the entire pot proportionally to the exact single TGC, so betting never inflates the economy or touches ARYK's leadership valuation asset.",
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
