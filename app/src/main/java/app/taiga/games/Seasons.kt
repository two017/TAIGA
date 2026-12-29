package app.taiga

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Brush
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.getValue
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.layout.size
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.draw.rotate
import androidx.compose.foundation.Canvas
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/*
 * Seasons. A season is a run of days; where one stops is a date that three of the four agreed on,
 * so nothing is ever moved or rewritten. The days played before the app (the built-in history) and
 * the logged ones are read as one record.
 */

/** [LoggedMatch.source] of a day that predates the app. It has no log, so nothing about it can change. */
const val RECORD = "record"

val SEASONED = setOf("ludo", "pool")

/** Opens a session's page. */
val LocalOpenDay = compositionLocalOf<(Long) -> Unit> { {} }

/** Shared snapshot of online hand cricket tournaments (`handtour`). */
val LocalHandTours = compositionLocalOf<List<Pair<String, Map<String, Any?>>>> { emptyList() }

/** Shared snapshot of async Dots & Boxes matches (`dotsboxes`). */
val LocalDotsBoxes = compositionLocalOf<List<DbGame>> { emptyList() }

class GameSeason(val n: Int, val days: List<LoggedMatch>, val closed: Boolean, val endId: String? = null)

/** Every day of one game, oldest first. Built-in days get negative ids. */
fun record(ctx: Context, game: String, matches: List<LoggedMatch>): List<LoggedMatch> {
    val history = when (game) {
        "ludo" -> loadLudo(ctx).md.mapIndexed { i, d ->
            LoggedMatch(
                id = -(i + 1L), game = game, title = d.t, date = "", whenLabel = d.whenS,
                scores = ludoPointsForOrder(d.order), order = d.order, winner = d.order.first(),
                notes = d.x, source = RECORD, at = i.toLong(),
            )
        }
        "pool" -> POOL.mapIndexed { i, s ->
            val scores = ORDER.indices.mapNotNull { p -> s.v[p]?.let { ORDER[p] to it } }.toMap()
            LoggedMatch(
                id = -(i + 1L), game = game, date = s.d, whenLabel = dayLabel(s.d),
                scores = scores, source = RECORD, at = noonMillis(s.d) + i,
            )
        }
        else -> emptyList()
    }
    return (history + matches.filter { it.game == game }).sortedBy { it.at }
}

/** The last season in the list is the one being played; it may still be empty. */
fun seasonsOf(game: String, record: List<LoggedMatch>, proposals: List<Proposal>): List<GameSeason> {
    val out = mutableListOf<GameSeason>()
    var rest = record
    var n = 1
    if (game == "ludo") {
        // Season 01 was called at matchday fifteen, before the app
        out.add(GameSeason(n++, rest.filter { it.source == RECORD }, closed = true))
        rest = rest.filter { it.source != RECORD }
    }
    proposals.filter { it.action == "end" && it.game == game && it.passed }.sortedBy { it.cut }.forEach { end ->
        val (inside, after) = rest.partition { it.at <= end.cut }
        if (inside.isNotEmpty()) {
            out.add(GameSeason(n++, inside, closed = true, endId = end.id))
            rest = after
        }
    }
    out.add(GameSeason(n, rest, closed = false))
    return out
}

/** Ludo goes to the most points, pool to the most frames. */
fun championsOf(season: GameSeason): List<String> {
    val totals = ORDER.associateWith { p ->
        season.days.sumOf { m -> if (m.order.isNotEmpty()) ludoPointsForOrder(m.order)[p] ?: 0 else m.scores[p] ?: 0 }
    }
    val best = totals.values.maxOrNull() ?: 0
    return if (best > 0) ORDER.filter { totals[it] == best } else emptyList()
}

/** Converts completed online hand-cricket tournaments (>= 3 players) into closed season entries. */
fun handTourSeasons(handTours: List<Pair<String, Map<String, Any?>>>): List<GameSeason> {
    val builtIn = GAMES.firstOrNull { it.key == "handc" }?.total ?: 0
    return handTours
        .mapNotNull { (id, doc) ->
            val champ = Tourney.completedChampion(doc) ?: return@mapNotNull null
            val at = (doc["at"] as? Number)?.toLong() ?: id.toLongOrNull() ?: 0L
            val scores = ORDER.associateWith { if (it == champ) 1 else 0 }
            val match = LoggedMatch(
                id = at,
                game = "handc",
                title = "Tourney",
                scores = scores,
                winner = champ,
                source = "tour",
                at = at,
            )
            at to match
        }
        .sortedBy { it.first }
        .mapIndexed { idx, (_, match) ->
            GameSeason(n = builtIn + idx + 1, days = listOf(match), closed = true)
        }
}

fun seasonNumber(n: Int) = n.toString().padStart(2, '0')

/** A line of type turned a quarter, taking up the space it actually covers. */
@Composable
fun SidewaysText(text: String, style: TextStyle, modifier: Modifier = Modifier) {
    BasicText(
        text,
        modifier.layout { measurable, _ ->
            val p = measurable.measure(Constraints())
            layout(p.height, p.width) {
                p.placeWithLayer((p.height - p.width) / 2, (p.width - p.height) / 2) { rotationZ = 90f }
            }
        },
        style = style,
        softWrap = false,
    )
}

/** The way into the past seasons from a game's page: one paper band. */
@Composable
fun PastSeasonsEntry(past: List<GameSeason>, onOpen: () -> Unit) {
    if (past.isEmpty()) return
    Box(
        Modifier.fillMaxWidth().background(Paper).pointerInput(past.size) { detectTapGestures { onOpen() } }
            .padding(horizontal = 18.dp, vertical = 30.dp),
    ) {
        Column {
            BasicText("${past.size} FINISHED", style = geo(700, 10.sp, Orange, tracking = 1.4.sp))
            BasicText("Past\nseasons", style = sans(800, 54.sp, Black, tracking = (-2.4).sp, line = 50.sp))
        }
        Box(Modifier.align(Alignment.BottomEnd)) { Arrow(Dir.E, 34.dp, Black) }
    }
}

/**
 * Text that reads upward, from the bottom. Its box is as wide as the capitals are tall, so two lines
 * sit side by side with an even gap and no empty line space between them.
 */
@Composable
private fun UpText(text: String, style: TextStyle, modifier: Modifier = Modifier) {
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val r = measurer.measure(text, style, softWrap = false)
    val capH = with(density) { style.fontSize.toPx() } * 0.73f
    Canvas(modifier.size(with(density) { capH.toDp() }, with(density) { r.size.width.toDp() })) {
        rotate(-90f, Offset.Zero) { drawText(r, topLeft = Offset(-r.size.width.toFloat(), -(r.firstBaseline - capH))) }
    }
}

/**
 * Finished seasons as a column carousel: one stands open with its champion, the rest wait as slivers of
 * their own champion's photo. Tap a sliver to open it, and the open one for the full record.
 */
@Composable
fun PastSeasonsScreen(game: String, past: List<GameSeason>, onOpen: (Int) -> Unit, onBack: () -> Unit) {
    BackHandler(onBack = onBack)
    var picked by remember(past.size) { mutableStateOf((past.size - 1).coerceAtLeast(0)) }
    val list = androidx.compose.foundation.lazy.rememberLazyListState()
    androidx.compose.runtime.LaunchedEffect(picked) { list.animateScrollToItem((picked - 1).coerceAtLeast(0)) }
    val tours = LocalHandTours.current
    Column(Modifier.fillMaxSize().background(Black).pointerInput(Unit) { detectTapGestures { } }.statusBarsPadding()) {
        BasicText("${GAMES.firstOrNull { it.key == game }?.name ?: game} · PAST SEASONS".uppercase(), Modifier.padding(18.dp), style = sans(800, 11.sp, Orange, tracking = 1.4.sp))
        if (past.isEmpty()) BasicText("No finished seasons yet.", Modifier.padding(18.dp), style = sans(600, 15.sp, Paper))
        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth().padding(bottom = 100.dp)) {
            val wide = maxWidth - 140.dp
            androidx.compose.foundation.lazy.LazyRow(
                state = list,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 12.dp),
            ) {
                items(past.size) { i ->
                    val s = past[i]
                    val open = i == picked
                    val width by androidx.compose.animation.core.animateDpAsState(if (open) wide else 48.dp, spring(dampingRatio = 0.85f, stiffness = 300f), label = "w")
                    val names = championsOf(s)
                    val photo = rememberDayLayers(LocalAvatars.current[names.firstOrNull()])
                    val places = tours.firstOrNull { (id, d) -> game == "handc" && ((d["at"] as? Number)?.toLong() ?: id.toLongOrNull()) == s.days.first().at }
                        ?.let { Tourney.placings(it.second) }
                        ?: ORDER.filter { n -> s.days.any { n in it.scores || n in it.order } }
                            .sortedByDescending { n -> s.days.sumOf { m -> if (m.order.isNotEmpty()) ludoPointsForOrder(m.order)[n] ?: 0 else m.scores[n] ?: 0 } }
                    Box(
                        Modifier.width(width).fillMaxHeight().clip(RoundedCornerShape(24.dp)).background(Orange)
                            .pointerInput(i, open) { detectTapGestures { if (open) onOpen(s.n) else picked = i } },
                    ) {
                        if (photo != null) androidx.compose.foundation.Image(
                            photo, null, Modifier.fillMaxSize(),
                            contentScale = androidx.compose.ui.layout.ContentScale.Crop,
                        )
                        Box(Modifier.fillMaxSize().background(Brush.verticalGradient(
                            0f to Color.Transparent, 0.45f to Color.Transparent, 1f to Black.copy(alpha = if (open) 0.95f else 0.6f))))
                        if (open) {
                            UpText("SEASON ${seasonNumber(s.n)}", sans(900, 40.sp, Paper, tracking = (-1.6).sp), Modifier.padding(14.dp))
                            Column(Modifier.align(Alignment.BottomStart).padding(18.dp)) {
                                BasicText(names.joinToString(" × ").ifBlank { "—" }, style = sans(900, 46.sp, Paper, tracking = (-2).sp), maxLines = 1, softWrap = false)
                                places.drop(names.size).take(3).forEachIndexed { k, n ->
                                    BasicText("${k + 1 + names.size}   $n", style = sans(700, 15.sp, Paper.copy(alpha = 0.8f)))
                                }
                                BasicText("FULL RECORD →", Modifier.padding(top = 12.dp), style = sans(800, 11.sp, Orange, tracking = 1.4.sp))
                            }
                        }
                    }
                }
            }
        }
        BackPill(onBack)
    }
}
