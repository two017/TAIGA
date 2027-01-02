package app.taiga

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.taiga.wealth.Tgc
import app.taiga.wealth.WealthTransaction
import app.taiga.wealth.WagerBet
import app.taiga.wealth.WagerPool
import app.taiga.wealth.WagerPoolStatus
import app.taiga.wealth.WagerSettlementKind
import app.taiga.wealth.calculateSpendableTgc
import app.taiga.wealth.calculateWealthBalance
import app.taiga.wealth.computeWagerOdds
import app.taiga.wealth.settleWagerPool
import app.taiga.wealth.validateWagerPlacement
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Floating draggable BET pill + slide-up Quick-Bet Sheet rendered over any active game screen.
 * Lets members open a live pool, bet on themselves or any player for any spendable TGC amount,
 * watch pari-mutuel odds update in real time, and lock/settle without leaving the active match.
 */
@Composable
fun LiveWagerOverlay(
    activeGameKey: String,
    matches: List<LoggedMatch>,
    me: String?,
    onOpenFullWealth: () -> Unit,
) {
    val ctx = LocalContext.current
    val policy = remember { provisionalPreviewPolicy() }
    val archiveMatches = remember(matches) { fullTaigaArchive(ctx, matches) }

    var sheetOpen by remember { mutableStateOf(false) }
    var dragX by remember { mutableFloatStateOf(0f) }
    var dragY by remember { mutableFloatStateOf(0f) }

    var localPools by remember { mutableStateOf(WagerLocalStore.load(ctx)) }
    var cloudPools by remember { mutableStateOf<List<WagerPool>>(emptyList()) }
    var cloudPostedLedger by remember { mutableStateOf<List<WealthTransaction>>(emptyList()) }

    LaunchedEffect(sheetOpen, activeGameKey) {
        localPools = WagerLocalStore.load(ctx)
    }
    DisposableEffect(Unit) {
        val stopPools = ErebusCloud.listenWagerPools(ctx) { cloudPools = it }
        val stopLedger = ErebusCloud.listenWealthLedger(ctx) { cloudPostedLedger = it }
        onDispose {
            stopPools()
            stopLedger()
        }
    }

    val allPools = remember(localPools, cloudPools) { mergeWagerPools(localPools, cloudPools) }
    val activeGamePools = remember(allPools, activeGameKey) {
        allPools.filter {
            it.gameKey == activeGameKey &&
                (it.status == WagerPoolStatus.OPEN || it.status == WagerPoolStatus.LOCKED)
        }
    }
    val currentPool = activeGamePools.firstOrNull()

    val preview = remember(archiveMatches, allPools) { buildPreviewLedger(archiveMatches, allPools, policy) }
    val mergedLedger = remember(cloudPostedLedger, preview) { mergeAuthoritativeAndPreviewLedger(cloudPostedLedger, preview.entries) }
    val ledger = preview.entries
    val balances = remember(ledger) { ORDER.associateWith { p -> calculateWealthBalance(p, ledger) } }
    val lockedStakes = remember(allPools) {
        val live = allPools.filter { it.status == WagerPoolStatus.OPEN || it.status == WagerPoolStatus.LOCKED }
        ORDER.associateWith { p ->
            Tgc(live.sumOf { pool -> pool.bets.filter { it.bettorId == p }.sumOf { it.amount.value } })
        }
    }
    val spendableByPlayer = remember(balances, lockedStakes) {
        ORDER.associateWith { p ->
            calculateSpendableTgc(
                balance = balances[p] ?: calculateWealthBalance(p, emptyList()),
                activeLockedStakes = lockedStakes[p] ?: Tgc(0),
            )
        }
    }

    var activeBettor by remember(me) { mutableStateOf(if (me in ORDER) me!! else ORDER.first()) }
    var backedTarget by remember(activeBettor, currentPool?.poolId) {
        val participants = currentPool?.participants ?: ORDER
        mutableStateOf(if (activeBettor in participants) activeBettor else participants.first())
    }
    var stakeInput by remember { mutableStateOf("100") }
    var newParticipants by remember { mutableStateOf(ORDER.toSet()) }
    var settleWinners by remember(currentPool?.poolId) { mutableStateOf<Set<String>>(emptySet()) }
    var feedback by remember(currentPool?.poolId, activeGameKey) { mutableStateOf<String?>(null) }

    fun savePool(updated: WagerPool) {
        val next = (listOf(updated) + localPools.filterNot { it.poolId == updated.poolId })
            .sortedByDescending { it.createdAt }
        localPools = next
        WagerLocalStore.save(ctx, next)
    }

    val gameName = (GAME_META[activeGameKey]?.name ?: activeGameKey).uppercase(Locale.US)
    val bg = SheetBg
    val ink = SheetInk
    val hair = ink.copy(alpha = 0.20f)

    Box(Modifier.fillMaxSize()) {
        // Floating draggable BET pill (tap to open, drag to move out of the way of game controls)
        if (!sheetOpen) {
            Row(
                Modifier
                    .align(Alignment.TopEnd)
                    .statusBarsPadding()
                    .padding(top = 50.dp, end = 12.dp)
                    .offset { IntOffset(dragX.roundToInt(), dragY.roundToInt()) }
                    .clip(CircleShape)
                    .background(Black.copy(alpha = 0.92f))
                    .border(1.2.dp, Orange, CircleShape)
                    .pointerInput(Unit) {
                        detectTapGestures { sheetOpen = true }
                    }
                    .pointerInput(Unit) {
                        detectDragGestures { change, dragAmount ->
                            change.consume()
                            dragX += dragAmount.x
                            dragY += dragAmount.y
                        }
                    }
                    .padding(horizontal = 12.dp, vertical = 7.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                HudPulseDot(
                    color = if (currentPool != null) Orange else Color(0xFF4CD964),
                    dotSize = 6.5.dp,
                    active = true,
                )
                BasicText(
                    if (currentPool != null && currentPool.totalPool.value > 0L) {
                        "BET · ${formatTgc(currentPool.totalPool)}"
                    } else {
                        "BET LIVE"
                    },
                    style = geo(700, 8.5.sp, Color(0xFFF3F3EF), tracking = 0.9.sp),
                )
            }
        }

        // Slide-up Live Wager Sheet (preserves active game underneath)
        AnimatedVisibility(
            visible = sheetOpen,
            enter = fadeIn(tween(180, easing = FastOutSlowInEasing)),
            exit = fadeOut(tween(150, easing = FastOutSlowInEasing)),
        ) {
            BackHandler(enabled = sheetOpen) { sheetOpen = false }
            Box(
                Modifier
                    .fillMaxSize()
                    .background(Black.copy(alpha = 0.62f))
                    .pointerInput(Unit) { detectTapGestures { sheetOpen = false } },
            )
        }

        AnimatedVisibility(
            visible = sheetOpen,
            modifier = Modifier.align(Alignment.BottomCenter),
            enter = slideInVertically(tween(240, easing = FastOutSlowInEasing)) { it / 2 } + fadeIn(tween(200)),
            exit = slideOutVertically(tween(180, easing = FastOutSlowInEasing)) { it / 2 } + fadeOut(tween(140)),
        ) {
            val bettorSpendable = spendableByPlayer[activeBettor] ?: Tgc(0)

            Column(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(topStart = 18.dp, topEnd = 18.dp))
                    .background(bg)
                    .border(1.dp, Orange.copy(alpha = 0.6f), RoundedCornerShape(topStart = 18.dp, topEnd = 18.dp))
                    .pointerInput(Unit) { detectTapGestures { } }
                    .navigationBarsPadding()
                    .verticalScroll(rememberScrollState())
                    .animateContentSize(tween(220, easing = FastOutSlowInEasing))
                    .padding(horizontal = 16.dp, vertical = 16.dp),
            ) {
                // Header
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column {
                        BasicText("LIVE GAME WAGER  /  $gameName", style = geo(700, 8.5.sp, Orange, tracking = 1.2.sp))
                        Spacer(Modifier.height(2.dp))
                        BasicText("Bet on yourself or back any player mid-game", style = sans(600, 13.sp, ink))
                    }
                    BasicText(
                        "GAME ✕",
                        Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .background(ink.copy(alpha = 0.08f))
                            .press("live-wager-close") { sheetOpen = false }
                            .padding(horizontal = 10.dp, vertical = 6.dp),
                        style = geo(700, 8.sp, ink, tracking = 0.8.sp),
                    )
                }

                Spacer(Modifier.height(12.dp))

                // Compact Bettor Wallet Bar
                Column(
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(ink)
                        .padding(11.dp),
                ) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        BasicText("BETTING AS $activeBettor", style = geo(700, 8.sp, Orange, tracking = 1.sp))
                        BasicText("FREE: ${formatTgc(bettorSpendable)}", style = sansNum(800, 14.sp, bg))
                    }
                    Spacer(Modifier.height(8.dp))
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                        ORDER.forEach { p ->
                            val cur = p == activeBettor
                            Box(
                                Modifier
                                    .weight(1f)
                                    .clip(RoundedCornerShape(6.dp))
                                    .background(if (cur) Orange else bg.copy(alpha = 0.12f))
                                    .press("lw-bettor-$p") {
                                        activeBettor = p
                                        feedback = null
                                    }
                                    .padding(vertical = 5.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                BasicText(p, style = geo(700, 8.sp, if (cur) OnAccent else bg, tracking = 0.6.sp))
                            }
                        }
                    }
                }

                Spacer(Modifier.height(12.dp))

                if (currentPool == null) {
                    // Quick-Launch Pool for the currently open game
                    BasicText("NO OPEN $gameName POOL YET — START ONE NOW", style = geo(700, 8.sp, Orange, tracking = 0.9.sp))
                    Spacer(Modifier.height(6.dp))
                    BasicText("PLAYERS IN THIS MATCH (TAP TO TOGGLE)", style = geo(700, 7.5.sp, ink.copy(alpha = 0.6f), tracking = 0.8.sp))
                    Spacer(Modifier.height(5.dp))
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                        ORDER.forEach { p ->
                            val inc = p in newParticipants
                            Box(
                                Modifier
                                    .weight(1f)
                                    .clip(RoundedCornerShape(7.dp))
                                    .background(if (inc) ink else ink.copy(alpha = 0.05f))
                                    .border(1.dp, if (inc) ink else hair, RoundedCornerShape(7.dp))
                                    .press("lw-np-$p") {
                                        newParticipants = if (inc && newParticipants.size > 2) {
                                            newParticipants - p
                                        } else {
                                            newParticipants + p
                                        }
                                    }
                                    .padding(vertical = 7.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                BasicText(p, style = geo(700, 8.sp, if (inc) bg else ink, tracking = 0.6.sp))
                            }
                        }
                    }
                    Spacer(Modifier.height(10.dp))
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .background(Orange)
                            .press("lw-open-pool") {
                                val now = System.currentTimeMillis()
                                val pool = WagerPool(
                                    poolId = "pool_${activeGameKey}_$now",
                                    gameKey = activeGameKey,
                                    matchTitle = "$gameName Live Match",
                                    createdBy = if (me in ORDER) me!! else activeBettor,
                                    participants = ORDER.filter { it in newParticipants },
                                    status = WagerPoolStatus.OPEN,
                                    createdAt = now,
                                )
                                savePool(pool)
                                backedTarget = if (activeBettor in pool.participants) activeBettor else pool.participants.first()
                                ErebusCloud.createWagerPool(ctx, pool) { err ->
                                    feedback = err ?: "Live $gameName pool open — place your bids!"
                                }
                            }
                            .padding(vertical = 11.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        ArrowText("OPEN LIVE $gameName WAGER POOL  →", style = geo(700, 8.5.sp, OnAccent, tracking = 0.9.sp))
                    }
                } else {
                    val odds = remember(currentPool) { runCatching { computeWagerOdds(currentPool) }.getOrDefault(emptyList()) }
                    val isOpen = currentPool.status == WagerPoolStatus.OPEN
                    val effectiveTarget = if (backedTarget in currentPool.participants) backedTarget else currentPool.participants.first()

                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            BasicText(
                                currentPool.status.name,
                                Modifier.background(if (isOpen) Orange else ink).padding(horizontal = 6.dp, vertical = 2.dp),
                                style = geo(700, 7.sp, if (isOpen) OnAccent else bg, tracking = 0.8.sp),
                            )
                            BasicText(currentPool.matchTitle, style = sans(800, 14.sp, ink))
                        }
                        BasicText("POT: ${formatTgc(currentPool.totalPool)}", style = sansNum(800, 14.sp, Orange))
                    }

                    Spacer(Modifier.height(8.dp))
                    odds.forEach { o ->
                        val mult = o.impliedMultiplier?.let { String.format(Locale.US, "%.2fx", it) } ?: "—"
                        Column(Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                BasicText(
                                    o.playerId + if (o.playerId == activeBettor) " (YOU)" else "",
                                    style = sans(700, 11.sp, ink),
                                )
                                BasicText("${formatTgc(o.totalBacked)} · $mult", style = geo(700, 8.sp, Orange))
                            }
                            Spacer(Modifier.height(2.dp))
                            ErebusAnimatedBar(
                                fraction = (o.poolSharePct / 100.0).toFloat(),
                                fillColor = if (o.playerId == effectiveTarget) Orange else ink.copy(alpha = 0.45f),
                                trackColor = ink.copy(alpha = 0.08f),
                                height = 4.dp,
                                label = "lw-bar-${o.playerId}",
                            )
                        }
                    }

                    if (isOpen) {
                        Spacer(Modifier.height(10.dp))
                        BasicText("BACK YOURSELF OR ANY PLAYER", style = geo(700, 7.5.sp, Orange, tracking = 0.9.sp))
                        Spacer(Modifier.height(5.dp))
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                            currentPool.participants.forEach { p ->
                                val picked = p == effectiveTarget
                                val pBg = rememberErebusColor(if (picked) Orange else ink.copy(alpha = 0.05f), "lwb-bg-$p")
                                val pInk = rememberErebusColor(if (picked) OnAccent else ink, "lwb-ink-$p")
                                Box(
                                    Modifier
                                        .weight(1f)
                                        .clip(RoundedCornerShape(7.dp))
                                        .background(pBg)
                                        .border(1.dp, if (picked) Orange else hair, RoundedCornerShape(7.dp))
                                        .press("lw-pick-$p") { backedTarget = p }
                                        .padding(vertical = 7.dp),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    BasicText(
                                        if (p == activeBettor) "$p·ME" else p,
                                        style = geo(700, 8.sp, pInk, tracking = 0.5.sp),
                                    )
                                }
                            }
                        }

                        Spacer(Modifier.height(8.dp))
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(8.dp))
                                .background(ink.copy(alpha = 0.04f))
                                .border(1.dp, Orange.copy(alpha = 0.6f), RoundedCornerShape(8.dp))
                                .padding(horizontal = 11.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            BasicTextField(
                                value = stakeInput,
                                onValueChange = { raw -> stakeInput = raw.filter { it.isDigit() }.take(7) },
                                singleLine = true,
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                textStyle = sansNum(800, 18.sp, ink),
                                cursorBrush = SolidColor(Orange),
                                modifier = Modifier.weight(1f),
                            )
                            BasicText("TGC", style = geo(700, 8.5.sp, Orange, tracking = 0.9.sp))
                        }

                        Spacer(Modifier.height(5.dp))
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            listOf(50L to "+50", 100L to "+100", 250L to "+250", 500L to "+500").forEach { (d, lbl) ->
                                Box(
                                    Modifier
                                        .weight(1f)
                                        .clip(RoundedCornerShape(6.dp))
                                        .background(ink.copy(alpha = 0.06f))
                                        .press("lw-chip-$d") {
                                            val cur = stakeInput.toLongOrNull() ?: 0L
                                            stakeInput = (cur + d).coerceAtMost(bettorSpendable.value.coerceAtLeast(d)).toString()
                                        }
                                        .padding(vertical = 5.dp),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    BasicText(lbl, style = geo(700, 7.5.sp, ink))
                                }
                            }
                            Box(
                                Modifier
                                    .weight(1f)
                                    .clip(RoundedCornerShape(6.dp))
                                    .background(ink)
                                    .press("lw-chip-all") { stakeInput = bettorSpendable.value.toString() }
                                    .padding(vertical = 5.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                BasicText("ALL IN", style = geo(700, 7.sp, bg))
                            }
                        }

                        Spacer(Modifier.height(8.dp))
                        val typedAmt = stakeInput.toLongOrNull() ?: 0L
                        Box(
                            Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(8.dp))
                                .background(Orange)
                                .press("lw-place") {
                                    val check = runCatching {
                                        validateWagerPlacement(
                                            pool = currentPool,
                                            bettorId = activeBettor,
                                            backedPlayerId = effectiveTarget,
                                            amount = Tgc(typedAmt),
                                            spendableBalance = bettorSpendable,
                                        )
                                    }
                                    if (check.isFailure) {
                                        feedback = check.exceptionOrNull()?.message ?: "Invalid stake."
                                    } else {
                                        val now = System.currentTimeMillis()
                                        val bet = WagerBet(
                                            betId = "bet_${activeBettor}_$now",
                                            poolId = currentPool.poolId,
                                            bettorId = activeBettor,
                                            backedPlayerId = effectiveTarget,
                                            amount = Tgc(typedAmt),
                                            placedAt = now,
                                        )
                                        savePool(currentPool.copy(bets = currentPool.bets + bet))
                                        ErebusCloud.placeWagerBet(ctx, bet) { err ->
                                            feedback = err ?: "$activeBettor bet ${formatTgc(Tgc(typedAmt))} on $effectiveTarget!"
                                        }
                                    }
                                }
                                .padding(vertical = 10.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            ArrowText(
                                "BET ${formatTgc(Tgc(typedAmt.coerceAtLeast(0L)))} ON $effectiveTarget  →",
                                style = geo(700, 8.5.sp, OnAccent, tracking = 0.8.sp),
                            )
                        }
                    }

                    // Lock / Settle / Void controls
                    Spacer(Modifier.height(10.dp))
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                        if (isOpen) {
                            Box(
                                Modifier
                                    .weight(1f)
                                    .clip(RoundedCornerShape(7.dp))
                                    .background(ink)
                                    .press("lw-lock") {
                                        val now = System.currentTimeMillis()
                                        savePool(currentPool.copy(status = WagerPoolStatus.LOCKED, lockedAt = now))
                                        ErebusCloud.updateWagerPoolStatus(ctx, currentPool.poolId, "LOCKED", now, emptyList()) { err ->
                                            feedback = err ?: "Bets locked for live match."
                                        }
                                    }
                                    .padding(vertical = 7.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                BasicText("LOCK BETS", style = geo(700, 7.5.sp, bg, tracking = 0.7.sp))
                            }
                        }
                        Box(
                            Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(7.dp))
                                .border(1.dp, hair, RoundedCornerShape(7.dp))
                                .press("lw-void") {
                                    val now = System.currentTimeMillis()
                                    savePool(currentPool.copy(status = WagerPoolStatus.VOIDED, lockedAt = now))
                                    ErebusCloud.updateWagerPoolStatus(ctx, currentPool.poolId, "VOIDED", now, emptyList()) { err ->
                                        feedback = err ?: "Pool voided — 100% refunded."
                                    }
                                }
                                .padding(vertical = 7.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            BasicText("VOID & REFUND", style = geo(700, 7.5.sp, ink, tracking = 0.7.sp))
                        }
                    }

                    if (currentPool.bets.isNotEmpty()) {
                        Spacer(Modifier.height(8.dp))
                        BasicText("MATCH OVER? TAP WINNER(S) TO PAY OUT", style = geo(700, 7.5.sp, ink.copy(alpha = 0.65f), tracking = 0.8.sp))
                        Spacer(Modifier.height(4.dp))
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            currentPool.participants.forEach { p ->
                                val sel = p in settleWinners
                                Box(
                                    Modifier
                                        .weight(1f)
                                        .clip(RoundedCornerShape(6.dp))
                                        .background(if (sel) Orange else ink.copy(alpha = 0.05f))
                                        .border(1.dp, if (sel) Orange else hair, RoundedCornerShape(6.dp))
                                        .press("lw-win-$p") {
                                            settleWinners = if (sel) settleWinners - p else settleWinners + p
                                        }
                                        .padding(vertical = 6.dp),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    BasicText(p, style = geo(700, 7.5.sp, if (sel) OnAccent else ink))
                                }
                            }
                        }
                        if (settleWinners.isNotEmpty()) {
                            Spacer(Modifier.height(6.dp))
                            Box(
                                Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(7.dp))
                                    .background(ink)
                                    .press("lw-settle") {
                                        val res = settleWagerPool(currentPool, settleWinners)
                                        val now = System.currentTimeMillis()
                                        val nextStatus = if (res.kind == WagerSettlementKind.REFUND_ALL) {
                                            WagerPoolStatus.REFUNDED
                                        } else {
                                            WagerPoolStatus.SETTLED
                                        }
                                        val wList = settleWinners.sorted()
                                        savePool(
                                            currentPool.copy(
                                                status = nextStatus,
                                                lockedAt = currentPool.lockedAt ?: now,
                                                winnerIds = wList,
                                            ),
                                        )
                                        settleWinners = emptySet()
                                        ErebusCloud.updateWagerPoolStatus(ctx, currentPool.poolId, "READY_TO_SETTLE", currentPool.lockedAt ?: now, wList) { _ ->
                                            feedback = res.note
                                        }
                                    }
                                    .padding(vertical = 8.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                ArrowText("SETTLE & PAY OUT (${settleWinners.joinToString(", ")})  →", style = geo(700, 8.sp, bg, tracking = 0.7.sp))
                            }
                        }
                    }
                }

                feedback?.let { msg ->
                    Spacer(Modifier.height(8.dp))
                    BasicText(msg, style = sans(600, 11.sp, Orange, line = 15.sp))
                }

                Spacer(Modifier.height(10.dp))
                Row(
                    Modifier
                        .fillMaxWidth()
                        .press("lw-open-wealth") {
                            sheetOpen = false
                            onOpenFullWealth()
                        }
                        .padding(vertical = 4.dp),
                    horizontalArrangement = Arrangement.Center,
                ) {
                    ArrowText("OPEN FULL TAIGA WEALTH & LEDGER  →", style = geo(700, 8.sp, ink.copy(alpha = 0.65f), tracking = 0.9.sp))
                }
            }
        }
    }
}
