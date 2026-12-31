package app.taiga

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.Query

/** A finished tournament from the games app. */
data class GameTourney(val key: String, val champion: String, val at: Long)

/** Row key and name, in the order the rows appear. */
private val TOUR_GAMES = listOf("t_billiards" to "Billiards", "t_battleship" to "Battleship", "t_chain" to "Chain Reaction")

val LocalGameTourneys = compositionLocalOf<List<GameTourney>> { emptyList() }

/** Counted only with at least three members in it and a member as champion. */
private fun finished(key: String, d: Map<String, Any?>): GameTourney? {
    val champion = d["champion"] as? String ?: return null
    val members = (d["players"] as? List<*>).orEmpty().count { it in ORDER }
    if (champion !in ORDER || members < 3) return null
    if (key != "t_billiards" && d["status"] != "done") return null
    val at = ((d["at"] ?: d["updatedAt"]) as? Number)?.toLong() ?: 0L
    return GameTourney(key, champion, at)
}

@Composable
fun rememberGameTourneys(verified: Boolean): List<GameTourney> {
    var byKey by remember { mutableStateOf<Map<String, List<GameTourney>>>(emptyMap()) }
    DisposableEffect(verified) {
        val db = if (verified) FirebaseFirestore.getInstance() else null
        val sources: List<Pair<String, Query>> = if (db == null) emptyList() else listOf(
            "t_billiards" to db.collection("pool3d").whereEqualTo("docType", "tourney"),
            "t_battleship" to db.collection("bship_tour"),
            "t_chain" to db.collection("chain_tour"),
        )
        val stops = sources.map { (key, query) ->
            query.addSnapshotListener { s, _ ->
                if (s != null) byKey = byKey + (key to s.documents.mapNotNull { d -> d.data?.let { finished(key, it) } })
            }
        }
        onDispose { stops.forEach { it.remove() } }
    }
    return byKey.values.flatten()
}

/** A game gets its row once its first tournament is done. */
fun tourRows(tourneys: List<GameTourney>): List<GameDef> = TOUR_GAMES.mapIndexedNotNull { i, (key, name) ->
    val won = tourneys.filter { it.key == key }
    if (won.isEmpty()) return@mapIndexedNotNull null
    val titles = ORDER.associateWith { p -> won.count { it.champion == p } }
    GameDef(key, name, if (won.size == 1) "tourney" else "tourneys", won.size, "titles", 8, (i + 1) % 5, titles, false, true)
}

/** A tournament game's own page: titles, then every champion, newest first. */
@Composable
fun GameTourPage(key: String) {
    val won = LocalGameTourneys.current.filter { it.key == key }.sortedByDescending { it.at }
    Sec(Orange) {
        Head(TOUR_GAMES.firstOrNull { it.first == key }?.second ?: key, "titles", Black)
        Spacer(Modifier.height(14.dp))
        ORDER.map { p -> p to won.count { it.champion == p } }.sortedByDescending { it.second }.forEach { (p, n) ->
            BasicText("$p   $n", style = sans(800, 26.sp, Black))
        }
    }
    Sec(Black) {
        Head("Every", "tourney", Paper)
        Spacer(Modifier.height(14.dp))
        Column {
            won.forEachIndexed { i, t -> BasicText("Tourney ${won.size - i}: ${t.champion} won.", style = sans(500, 14.sp, Paper)) }
        }
    }
}
