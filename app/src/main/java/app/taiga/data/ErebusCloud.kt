package app.taiga

import android.content.Context
import app.taiga.intelligence.IntelligenceAgent
import app.taiga.wealth.Tgc
import app.taiga.wealth.settleWagerPool
import app.taiga.wealth.WealthTransaction
import app.taiga.wealth.WealthEntryType
import app.taiga.wealth.WealthEntryStatus
import app.taiga.wealth.WagerSettlementKind
import app.taiga.wealth.WagerBet
import app.taiga.wealth.WagerPool
import app.taiga.wealth.WagerPoolStatus
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.ListenerRegistration
import com.google.firebase.firestore.Query
import org.json.JSONArray
import org.json.JSONObject

data class CloudIntelligenceFinding(
    val id: String,
    val agent: String,
    val subjectPlayerId: String,
    val summary: String,
    val claims: List<String>,
    val evidenceIds: List<String>,
    val limitations: List<String>,
    val modelVersion: String,
    val generatedAt: Long,
)

/**
 * Loads every built-in TAIGA historical record (Ludo, Cutthroat Pool, etc.) merged with
 * live/logged matches so Wealth and Intelligence immediately reflect matches already played.
 */
fun fullTaigaArchive(ctx: Context, matches: List<LoggedMatch>): List<LoggedMatch> {
    val fromRecords = GAME_META.keys.flatMap { game ->
        runCatching { record(ctx, game, matches) }.getOrDefault(emptyList())
    }
    val extraLogged = matches.filter { it.game in GAME_META }
    return (fromRecords + extraLogged)
        .distinctBy { Triple(it.game, it.id, "${it.date}|${it.title}|${it.winner}") }
}

/**
 * Local device cache for wager pools so members can open pools, place bets, and settle
 * zero-sum payouts right away even while offline or before Firestore rules are published.
 */
object WagerLocalStore {
    private const val PREF = "taiga_erebus_wagers_v1"
    private const val KEY = "pools_json"

    fun load(ctx: Context): List<WagerPool> {
        val raw = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).getString(KEY, null) ?: return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    val pArr = o.optJSONArray("participants") ?: JSONArray()
                    val participants = (0 until pArr.length()).map { pArr.getString(it) }
                    val wArr = o.optJSONArray("winnerIds") ?: JSONArray()
                    val winners = (0 until wArr.length()).map { wArr.getString(it) }
                    val bArr = o.optJSONArray("bets") ?: JSONArray()
                    val bets = (0 until bArr.length()).map { j ->
                        val b = bArr.getJSONObject(j)
                        WagerBet(
                            betId = b.getString("betId"),
                            poolId = b.getString("poolId"),
                            bettorId = b.getString("bettorId"),
                            backedPlayerId = b.getString("backedPlayerId"),
                            amount = Tgc(b.getLong("amount")),
                            placedAt = b.getLong("placedAt"),
                        )
                    }
                    val status = runCatching { WagerPoolStatus.valueOf(o.optString("status", "OPEN")) }
                        .getOrDefault(WagerPoolStatus.OPEN)
                    add(
                        WagerPool(
                            poolId = o.getString("poolId"),
                            gameKey = o.getString("gameKey"),
                            matchTitle = o.getString("matchTitle"),
                            matchId = o.optString("matchId").takeIf { it.isNotBlank() },
                            createdBy = o.getString("createdBy"),
                            participants = participants,
                            status = status,
                            createdAt = o.getLong("createdAt"),
                            lockedAt = if (o.has("lockedAt") && !o.isNull("lockedAt")) o.getLong("lockedAt") else null,
                            winnerIds = winners,
                            bets = bets,
                        ),
                    )
                }
            }
        }.getOrDefault(emptyList())
    }

    fun save(ctx: Context, pools: List<WagerPool>) {
        val arr = JSONArray()
        pools.take(40).forEach { pool ->
            val o = JSONObject().apply {
                put("poolId", pool.poolId)
                put("gameKey", pool.gameKey)
                put("matchTitle", pool.matchTitle)
                put("matchId", pool.matchId ?: "")
                put("createdBy", pool.createdBy)
                put("participants", JSONArray(pool.participants))
                put("status", pool.status.name)
                put("createdAt", pool.createdAt)
                if (pool.lockedAt != null) put("lockedAt", pool.lockedAt)
                put("winnerIds", JSONArray(pool.winnerIds))
                val bArr = JSONArray()
                pool.bets.forEach { b ->
                    bArr.put(
                        JSONObject().apply {
                            put("betId", b.betId)
                            put("poolId", b.poolId)
                            put("bettorId", b.bettorId)
                            put("backedPlayerId", b.backedPlayerId)
                            put("amount", b.amount.value)
                            put("placedAt", b.placedAt)
                        },
                    )
                }
                put("bets", bArr)
            }
            arr.put(o)
        }
        ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit().putString(KEY, arr.toString()).apply()
    }
}

object ErebusCloud {
    private val db get() = FirebaseFirestore.getInstance()

    /** Queues a PENDING job under intelligenceJobs/{jobId} matching firestore.rules allowlist. */
    fun requestIntelligenceJob(
        ctx: Context,
        requestedBy: String,
        subjectPlayerId: String,
        matchId: String,
        agent: IntelligenceAgent,
        task: String = "dossier-brief",
        onDone: (String?) -> Unit,
    ) {
        if (!Cloud.available(ctx)) {
            onDone("Cloud sync is offline on this build.")
            return
        }
        val now = System.currentTimeMillis()
        val jobId = "intel_${agent.wireName}_${subjectPlayerId}_$now"
        val doc = mapOf(
            "requestedBy" to requestedBy,
            "subjectPlayerId" to subjectPlayerId,
            "matchId" to matchId,
            "agent" to agent.wireName,
            "task" to task,
            "status" to "PENDING",
            "createdAt" to now,
        )
        db.collection("intelligenceJobs").document(jobId)
            .set(doc)
            .addOnSuccessListener { onDone(null) }
            .addOnFailureListener { e ->
                onDone(e.localizedMessage ?: "Failed to queue AI job. Claim your TAIGA name first.")
            }
    }

    /** Listens for backend-validated AI findings for [subjectPlayerId]. */
    fun listenIntelligenceFindings(
        ctx: Context,
        subjectPlayerId: String,
        onChange: (List<CloudIntelligenceFinding>) -> Unit,
    ): () -> Unit {
        if (!Cloud.available(ctx)) return {}
        val reg = db.collection("intelligenceFindings")
            .whereEqualTo("subjectPlayerId", subjectPlayerId)
            .orderBy("generatedAt", Query.Direction.DESCENDING)
            .limit(15)
            .addSnapshotListener { snap, _ ->
                if (snap == null) return@addSnapshotListener
                val items = snap.documents.mapNotNull { d ->
                    val summary = d.getString("summary") ?: return@mapNotNull null
                    val rawFindings = (d.get("findings") as? List<*>) ?: emptyList<Any>()
                    val claims = rawFindings.mapNotNull { (it as? Map<*, *>)?.get("claim")?.toString() }
                    val evIds = rawFindings.flatMap {
                        (((it as? Map<*, *>)?.get("evidenceIds") as? List<*>) ?: emptyList<Any>()).map { id -> id.toString() }
                    }.distinct()
                    val lims = (d.get("limitations") as? List<*>)?.map { it.toString() } ?: emptyList()
                    CloudIntelligenceFinding(
                        id = d.id,
                        agent = d.getString("agent") ?: "statistician",
                        subjectPlayerId = d.getString("subjectPlayerId") ?: subjectPlayerId,
                        summary = summary,
                        claims = claims,
                        evidenceIds = evIds,
                        limitations = lims,
                        modelVersion = d.getString("modelVersion") ?: "backend-ai",
                        generatedAt = d.getLong("generatedAt") ?: 0L,
                    )
                }
                onChange(items)
            }
        return { reg.remove() }
    }

    /** Creates an OPEN wager pool in Firestore (wagerPools/{poolId}). */
    fun createWagerPool(ctx: Context, pool: WagerPool, onDone: (String?) -> Unit) {
        if (!Cloud.available(ctx)) {
            onDone("Saved locally (offline mode).")
            return
        }
        val doc = hashMapOf<String, Any?>(
            "gameKey" to pool.gameKey,
            "matchTitle" to pool.matchTitle,
            "matchId" to pool.matchId,
            "createdBy" to pool.createdBy,
            "participants" to pool.participants,
            "status" to "OPEN",
            "createdAt" to pool.createdAt,
            "lockedAt" to null,
            "winnerIds" to emptyList<String>(),
        )
        db.collection("wagerPools").document(pool.poolId)
            .set(doc)
            .addOnSuccessListener { onDone(null) }
            .addOnFailureListener { e -> onDone(e.localizedMessage ?: "Saved locally; cloud rules pending.") }
    }

    /** Places an immutable wager bet in wagerPools/{poolId}/bets/{betId}. */
    fun placeWagerBet(ctx: Context, bet: WagerBet, onDone: (String?) -> Unit) {
        if (!Cloud.available(ctx)) {
            onDone("Bet saved locally (offline mode).")
            return
        }
        val doc = mapOf(
            "poolId" to bet.poolId,
            "bettorId" to bet.bettorId,
            "backedPlayerId" to bet.backedPlayerId,
            "amount" to bet.amount.value,
            "placedAt" to bet.placedAt,
        )
        db.collection("wagerPools").document(bet.poolId)
            .collection("bets").document(bet.betId)
            .set(doc)
            .addOnSuccessListener { onDone(null) }
            .addOnFailureListener { e -> onDone(e.localizedMessage ?: "Saved locally; cloud rules pending.") }
    }

    /** Transitions pool status in Firestore (LOCKED, READY_TO_SETTLE, or VOIDED). */
    fun updateWagerPoolStatus(
        ctx: Context,
        poolId: String,
        cloudStatus: String,
        lockedAt: Long?,
        winnerIds: List<String>,
        onDone: (String?) -> Unit,
    ) {
        if (!Cloud.available(ctx)) {
            onDone("Updated locally (offline mode).")
            return
        }
        val patch = hashMapOf<String, Any?>(
            "status" to cloudStatus,
            "lockedAt" to lockedAt,
            "winnerIds" to winnerIds,
        )
        db.collection("wagerPools").document(poolId)
            .update(patch)
            .addOnSuccessListener { onDone(null) }
            .addOnFailureListener { e -> onDone(e.localizedMessage ?: "Updated locally; cloud rules pending.") }
    }

    /** Listens to recent wager pools and their immutable bets subcollections. */
    fun listenWagerPools(
        ctx: Context,
        onChange: (List<WagerPool>) -> Unit,
    ): () -> Unit {
        if (!Cloud.available(ctx)) return {}
        val poolsById = LinkedHashMap<String, WagerPool>()
        val rawStatuses = HashMap<String, String>()
        val betsByPool = HashMap<String, List<WagerBet>>()
        val betRegs = HashMap<String, ListenerRegistration>()

        fun emit() {
            val combined = poolsById.values
                .map { p ->
                    val bets = betsByPool[p.poolId].orEmpty()
                    val resolvedStatus = if (rawStatuses[p.poolId] == "READY_TO_SETTLE") {
                        if (bets.isEmpty()) {
                            WagerPoolStatus.REFUNDED
                        } else {
                            val res = runCatching { settleWagerPool(p.copy(bets = bets), p.winnerIds.toSet()) }.getOrNull()
                            if (res?.kind == WagerSettlementKind.REFUND_ALL) WagerPoolStatus.REFUNDED else WagerPoolStatus.SETTLED
                        }
                    } else {
                        p.status
                    }
                    p.copy(status = resolvedStatus, bets = bets)
                }
                .sortedByDescending { it.createdAt }
            onChange(combined)
        }

        val rootReg = db.collection("wagerPools")
            .orderBy("createdAt", Query.Direction.DESCENDING)
            .limit(20)
            .addSnapshotListener { snap, _ ->
                if (snap == null) return@addSnapshotListener
                val activeIds = HashSet<String>()
                snap.documents.forEach { d ->
                    val gameKey = d.getString("gameKey") ?: return@forEach
                    val title = d.getString("matchTitle") ?: return@forEach
                    val createdBy = d.getString("createdBy") ?: return@forEach
                    val participants = (d.get("participants") as? List<*>)?.map { it.toString() } ?: return@forEach
                    val winners = (d.get("winnerIds") as? List<*>)?.map { it.toString() } ?: emptyList()
                    val rawStatus = d.getString("status") ?: "OPEN"
                    val status = when (rawStatus) {
                        "OPEN" -> WagerPoolStatus.OPEN
                        "LOCKED", "READY_TO_SETTLE" -> WagerPoolStatus.LOCKED
                        "SETTLED" -> WagerPoolStatus.SETTLED
                        "REFUNDED" -> WagerPoolStatus.REFUNDED
                        "VOIDED" -> WagerPoolStatus.VOIDED
                        else -> WagerPoolStatus.OPEN
                    }
                    activeIds += d.id
                    rawStatuses[d.id] = rawStatus
                    poolsById[d.id] = WagerPool(
                        poolId = d.id,
                        gameKey = gameKey,
                        matchTitle = title,
                        matchId = d.getString("matchId"),
                        createdBy = createdBy,
                        participants = participants,
                        status = status,
                        createdAt = d.getLong("createdAt") ?: 1L,
                        lockedAt = d.getLong("lockedAt"),
                        winnerIds = winners,
                    )
                    if (d.id !in betRegs) {
                        betRegs[d.id] = d.reference.collection("bets")
                            .orderBy("placedAt", Query.Direction.ASCENDING)
                            .addSnapshotListener { bSnap, _ ->
                                if (bSnap == null) return@addSnapshotListener
                                betsByPool[d.id] = bSnap.documents.mapNotNull { bd ->
                                    val bettor = bd.getString("bettorId") ?: return@mapNotNull null
                                    val backed = bd.getString("backedPlayerId") ?: return@mapNotNull null
                                    val amt = bd.getLong("amount") ?: return@mapNotNull null
                                    WagerBet(
                                        betId = bd.id,
                                        poolId = d.id,
                                        bettorId = bettor,
                                        backedPlayerId = backed,
                                        amount = Tgc(amt),
                                        placedAt = bd.getLong("placedAt") ?: 1L,
                                    )
                                }
                                emit()
                            }
                    }
                }
                val stale = betRegs.keys.filter { it !in activeIds }
                stale.forEach { id ->
                    betRegs.remove(id)?.remove()
                    poolsById.remove(id)
                    rawStatuses.remove(id)
                    betsByPool.remove(id)
                }
                emit()
            }

        return {
            rootReg.remove()
            betRegs.values.forEach { it.remove() }
            betRegs.clear()
        }
    }

    /** Streams authoritative POSTED wealthLedger transactions written by the backend worker. */
    fun listenWealthLedger(
        ctx: Context,
        onChange: (List<WealthTransaction>) -> Unit,
    ): () -> Unit {
        if (!Cloud.available(ctx)) return {}
        val reg = db.collection("wealthLedger")
            .orderBy("createdAt", Query.Direction.DESCENDING)
            .limit(500)
            .addSnapshotListener { snap, _ ->
                if (snap == null) return@addSnapshotListener
                val list = snap.documents.mapNotNull { d ->
                    val playerId = d.getString("playerId") ?: return@mapNotNull null
                    val amount = d.getLong("amount") ?: return@mapNotNull null
                    val type = runCatching { WealthEntryType.valueOf(d.getString("type") ?: "") }.getOrNull()
                        ?: return@mapNotNull null
                    val status = runCatching { WealthEntryStatus.valueOf(d.getString("status") ?: "POSTED") }
                        .getOrDefault(WealthEntryStatus.POSTED)
                    val sourceId = d.getString("sourceId") ?: d.id
                    val sourceKey = d.getString("sourceKey") ?: d.id
                    WealthTransaction(
                        transactionId = d.getString("transactionId") ?: d.id,
                        playerId = playerId,
                        amount = Tgc(amount),
                        type = type,
                        sourceId = sourceId,
                        sourceKey = sourceKey,
                        policyVersion = (d.getLong("policyVersion") ?: 1L).toInt().coerceAtLeast(1),
                        description = d.getString("description") ?: type.name,
                        createdAt = (d.getLong("createdAt") ?: 1L).coerceAtLeast(1L),
                        createdBy = d.getString("createdBy") ?: "wealth-worker",
                        status = status,
                        reversesTransactionId = d.getString("reversesTransactionId"),
                    )
                }
                onChange(list)
            }
        return { reg.remove() }
    }

    /** Streams peer match confirmations (matchId -> confirmedBy). */
    fun listenMatchVerifications(
        ctx: Context,
        onChange: (Map<String, String>) -> Unit,
    ): () -> Unit {
        if (!Cloud.available(ctx)) return {}
        val reg = db.collection("matchVerifications")
            .addSnapshotListener { snap, _ ->
                if (snap == null) return@addSnapshotListener
                val map = LinkedHashMap<String, String>()
                snap.documents.forEach { d ->
                    val by = d.getString("confirmedBy")
                    if (!by.isNullOrBlank()) map[d.id] = by
                }
                onChange(map)
            }
        return { reg.remove() }
    }

    /** Peer-confirms a logged match so the backend Wealth worker posts TGC rewards. */
    fun confirmMatchVerification(
        ctx: Context,
        matchId: String,
        confirmedBy: String,
        onDone: (String?) -> Unit,
    ) {
        if (!Cloud.available(ctx)) {
            onDone("Cloud unavailable (offline mode).")
            return
        }
        val doc = mapOf(
            "matchId" to matchId,
            "confirmedBy" to confirmedBy,
            "confirmedAt" to System.currentTimeMillis(),
            "status" to "PEER_CONFIRMED",
        )
        db.collection("matchVerifications").document(matchId)
            .set(doc)
            .addOnSuccessListener { onDone(null) }
            .addOnFailureListener { e -> onDone(e.localizedMessage ?: "Verification rejected by Firestore rules.") }
    }
}
