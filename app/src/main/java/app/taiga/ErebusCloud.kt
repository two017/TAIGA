package app.taiga

import android.content.Context
import app.taiga.intelligence.IntelligenceAgent
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.Query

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
}
