package app.taiga

import kotlin.math.roundToInt

internal data class SignalPlayerForecast(
    val player: String,
    val hypothesisIndex: Int,
    val confidence: Double,
    val brierLoss: Double,
    val qualityIndex: Int,
    val hitTruth: Boolean,
)

internal val SIGNAL_TUTORIAL_CASE = SignalCase(
    shortName = "MISSING CHARGER",
    title = "Tutorial: The missing charger",
    category = "GUIDED DEMO",
    brief = "Your phone charger isn't on your desk. Before searching, you have 3 starting guesses (priors). Open each clue and watch Bayes' theorem shift the probabilities.",
    hypotheses = listOf(
        SignalHypothesis("Left in backpack", "You packed it yesterday and forgot to take it out."),
        SignalHypothesis("Friend borrowed it", "Someone grabbed it for their phone in the next room."),
        SignalHypothesis("Fell behind desk", "It slipped down into the cables behind the wall."),
    ),
    priors = listOf(0.45, 0.30, 0.25),
    clues = listOf(
        SignalClue(
            "You unzip your backpack — it's completely empty.",
            listOf(0.05, 0.85, 0.85),
        ),
        SignalClue(
            "Your friend's phone is at 14% and they just asked if anyone has a charger.",
            listOf(0.70, 0.08, 0.90),
        ),
    ),
    truthIndex = 2,
    resolution = "An empty backpack crushed 'Left in backpack', and your friend asking for a charger crushed 'Friend borrowed it'. Bayes' rule automatically concentrated probability onto 'Fell behind desk'!",
)

internal object SignalDuelEngine {
    fun scoreForecast(
        player: String,
        selectedIndex: Int,
        confidence: Double,
        case: SignalCase,
    ): SignalPlayerForecast {
        val loss = signalBrierScore(selectedIndex, confidence, case.truthIndex, case.hypotheses.size)
        val quality = (100.0 * (1.0 - loss / 2.0)).roundToInt().coerceIn(0, 100)
        return SignalPlayerForecast(
            player = player,
            hypothesisIndex = selectedIndex,
            confidence = confidence,
            brierLoss = loss,
            qualityIndex = quality,
            hitTruth = selectedIndex == case.truthIndex,
        )
    }

    fun rankRound(forecasts: List<SignalPlayerForecast>): List<SignalPlayerForecast> =
        forecasts.sortedWith(
            compareBy<SignalPlayerForecast> { it.brierLoss }
                .thenByDescending { it.hitTruth }
                .thenBy { it.player },
        )

    fun rankSeries(
        rounds: List<List<SignalPlayerForecast>>,
        players: List<String>,
    ): List<Triple<String, Int, Double>> {
        return players.map { p ->
            val mine = rounds.flatten().filter { it.player == p }
            val avgQuality = if (mine.isEmpty()) 0 else mine.map { it.qualityIndex }.average().roundToInt()
            val avgLoss = if (mine.isEmpty()) 2.0 else mine.map { it.brierLoss }.average()
            Triple(p, avgQuality, avgLoss)
        }.sortedWith(compareBy<Triple<String, Int, Double>> { it.third }.thenBy { it.first })
    }
}
