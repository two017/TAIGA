package app.taiga

import java.util.Locale
import kotlin.math.exp
import kotlin.math.min

internal enum class AdvisorRole { BAT, BOWL }

internal data class RevealedDelivery(
    val inning: Int,
    val ball: Int,
    val batter: String,
    val bowler: String,
    val batThrow: Int,
    val bowlThrow: Int,
    val isLive: Boolean,
)

internal data class OpponentProfile(
    val name: String,
    val roleEvaluated: AdvisorRole, // Opponent's role: BOWL when you bat, BAT when you bowl
    val totalBalls: Int,
    val liveBalls: Int,
    val weightedCounts: DoubleArray, // indices 1..6
    val totalWeight: Double,
    val transitionWeights: Array<DoubleArray>, // [prev 1..6][next 1..6]
    val repeatAttempts: Int,
    val repeatHits: Int,
    val lastThrow: Int?,
) {
    val repeatRate: Double?
        get() = if (repeatAttempts >= 4) repeatHits.toDouble() / repeatAttempts else null
}

internal data class MoveEvaluation(
    val move: Int,
    val gtoPct: Double,
    val oppEstPct: Double,
    val expectedValue: Double, // 1st inn: expected runs / runs saved; 2nd inn: win prob / win prob saved
    val mixPct: Double,
)

internal data class AdvisorRecommendation(
    val role: AdvisorRole,
    val isChase: Boolean,
    val ballsLeft: Int,
    val wicketsLeft: Int,
    val runsNeeded: Int?,
    val gtoBaselineValue: Double, // Expected remaining runs (1st inn) or win prob 0..1 (2nd inn)
    val primaryMove: Int,
    val secondaryMove: Int,
    val moves: List<MoveEvaluation>,
    val sampleBalls: Int,
    val liveSampleBalls: Int,
    val scoutingNote: String,
)

internal object HandCricketAdvisorEngine {
    private const val MAX_SOLVER_BALLS = 48
    private const val MAX_CHASE_RUNS = 120
    private const val PRIOR_ALPHA = 6.0
    private const val MARKOV_BETA = 4.5
    private const val LIVE_WEIGHT = 2.2

    fun parseHistoricalDeliveries(matches: List<LoggedMatch>): List<RevealedDelivery> {
        val out = ArrayList<RevealedDelivery>()
        for (m in matches) {
            if (m.game != "handc") continue
            for (ev in m.events) {
                if (ev.kind != "ball") continue
                val parts = ev.note.split(',')
                if (parts.size < 2) continue
                val bat = parts[0].trim().toIntOrNull() ?: continue
                val bowl = parts[1].trim().toIntOrNull() ?: continue
                if (bat !in 1..6 || bowl !in 1..6) continue
                val inn = if (ev.frame >= 200) 2 else 1
                val ball = ev.frame % 100
                out += RevealedDelivery(
                    inning = inn,
                    ball = ball,
                    batter = ev.who,
                    bowler = ev.target,
                    batThrow = bat,
                    bowlThrow = bowl,
                    isLive = false,
                )
            }
        }
        return out
    }

    /** Parses ONLY already-revealed balls from handlive's `log` string ("inn|ball|batter|bowler|a|b;"). */
    fun parseRoomLog(log: String): List<RevealedDelivery> {
        if (log.isBlank()) return emptyList()
        val out = ArrayList<RevealedDelivery>()
        for (entry in log.split(';')) {
            if (entry.isBlank()) continue
            val p = entry.split('|')
            if (p.size < 6) continue
            val inn = p[0].toIntOrNull() ?: continue
            val ball = p[1].toIntOrNull() ?: continue
            val batter = p[2]
            val bowler = p[3]
            val bat = p[4].toIntOrNull() ?: continue
            val bowl = p[5].toIntOrNull() ?: continue
            if (bat !in 1..6 || bowl !in 1..6) continue
            out += RevealedDelivery(inn, ball, batter, bowler, bat, bowl, isLive = true)
        }
        return out
    }

    /** Exact closed-form Nash equilibrium for diagonal-zero payoff matrix M[k,j] = gains[k] * 1[k != j]. */
    internal fun solveDiagonalZeroGame(gains: DoubleArray): Triple<Double, DoubleArray, DoubleArray> {
        // gains indexed 1..6, weakly increasing >= 0
        val batP = DoubleArray(7)
        val bowlQ = DoubleArray(7)
        var maxGain = 0.0
        for (k in 1..6) if (gains[k] > maxGain) maxGain = gains[k]
        if (maxGain <= 1e-12) {
            for (k in 1..6) {
                batP[k] = 1.0 / 6.0
                bowlQ[k] = 1.0 / 6.0
            }
            return Triple(0.0, batP, bowlQ)
        }

        // Order indices by ascending gain (already ascending in hand cricket, sorted defensively)
        val order = (1..6).filter { gains[it] > 1e-12 }.sortedBy { gains[it] }
        if (order.size == 1) {
            val only = order[0]
            batP[only] = 1.0
            bowlQ[only] = 1.0
            return Triple(0.0, batP, bowlQ)
        }

        var chosenSupport = order
        var chosenU = 0.0
        for (start in 0 until order.size) {
            val sub = order.subList(start, order.size)
            if (sub.size == 1) {
                chosenSupport = sub
                chosenU = 0.0
                break
            }
            var invSum = 0.0
            for (k in sub) invSum += 1.0 / gains[k]
            val u = (sub.size - 1).toDouble() / invSum
            if (u <= gains[sub.first()] + 1e-12) {
                chosenSupport = sub
                chosenU = u
                break
            }
        }

        if (chosenSupport.size == 1) {
            val only = chosenSupport[0]
            batP[only] = 1.0
            bowlQ[only] = 1.0
            return Triple(0.0, batP, bowlQ)
        }

        var invSum = 0.0
        for (k in chosenSupport) invSum += 1.0 / gains[k]
        for (k in chosenSupport) {
            batP[k] = (1.0 / gains[k]) / invSum
            bowlQ[k] = (1.0 - chosenU / gains[k]).coerceIn(0.0, 1.0)
        }
        return Triple(chosenU, batP, bowlQ)
    }

    /** Exact 1st-innings expected runs DP V(W, B). */
    fun solveFirstInningsGto(wicketsLeft: Int, ballsLeft: Int): GtoState {
        val wMax = wicketsLeft.coerceIn(1, 2)
        val bMax = if (ballsLeft <= 0) MAX_SOLVER_BALLS else ballsLeft.coerceIn(1, MAX_SOLVER_BALLS)
        val v = Array(wMax + 1) { DoubleArray(bMax + 1) }

        var lastBatP = DoubleArray(7)
        var lastBowlQ = DoubleArray(7)
        var lastVSafe = 0.0
        var lastVOut = 0.0

        for (w in 1..wMax) {
            for (b in 1..bMax) {
                val vSafe = v[w][b - 1]
                val vOut = v[w - 1][b - 1]
                val delta = vSafe - vOut
                val gains = DoubleArray(7)
                for (k in 1..6) gains[k] = k.toDouble() + delta
                val (u, bp, bq) = solveDiagonalZeroGame(gains)
                v[w][b] = vOut + u
                if (w == wMax && b == bMax) {
                    lastBatP = bp
                    lastBowlQ = bq
                    lastVSafe = vSafe
                    lastVOut = vOut
                }
            }
        }
        val safeVal = DoubleArray(7) { k -> if (k == 0) 0.0 else k.toDouble() + lastVSafe }
        return GtoState(
            value = v[wMax][bMax],
            batProbs = lastBatP,
            bowlProbs = lastBowlQ,
            safeOutcome = safeVal,
            outOutcome = lastVOut,
        )
    }

    /** Exact 2nd-innings chase win-probability DP P(R, W, B) with TAIGA's tie = 0.5 rule. */
    fun solveChaseGto(runsNeeded: Int, wicketsLeft: Int, ballsLeft: Int): GtoState {
        val rTarget = runsNeeded.coerceIn(1, MAX_CHASE_RUNS)
        val wMax = wicketsLeft.coerceIn(1, 2)
        val bMax = if (ballsLeft <= 0) {
            min(MAX_SOLVER_BALLS, (rTarget + 16).coerceAtLeast(24))
        } else {
            ballsLeft.coerceIn(1, MAX_SOLVER_BALLS)
        }

        // p[w][b][r]: win probability (1=win, 0.5=tie when r==1 at innings end, 0=loss)
        val p = Array(wMax + 1) { Array(bMax + 1) { DoubleArray(rTarget + 1) } }
        for (w in 0..wMax) {
            for (b in 0..bMax) {
                p[w][b][0] = 1.0
                if (w == 0 || b == 0) {
                    if (rTarget >= 1) p[w][b][1] = 0.5 // runs == f_runs -> tie
                }
            }
        }

        var lastBatP = DoubleArray(7)
        var lastBowlQ = DoubleArray(7)
        val lastSafe = DoubleArray(7)
        var lastOut = 0.0

        for (w in 1..wMax) {
            for (b in 1..bMax) {
                for (r in 1..rTarget) {
                    val vOut = p[w - 1][b - 1][r]
                    val gains = DoubleArray(7)
                    val safeRow = DoubleArray(7)
                    for (k in 1..6) {
                        val rem = (r - k).coerceAtLeast(0)
                        val vSafe = p[w][b - 1][rem]
                        safeRow[k] = vSafe
                        gains[k] = (vSafe - vOut).coerceAtLeast(0.0)
                    }
                    val (u, bp, bq) = solveDiagonalZeroGame(gains)
                    p[w][b][r] = (vOut + u).coerceIn(0.0, 1.0)
                    if (w == wMax && b == bMax && r == rTarget) {
                        lastBatP = bp
                        lastBowlQ = bq
                        for (k in 1..6) lastSafe[k] = safeRow[k]
                        lastOut = vOut
                    }
                }
            }
        }

        return GtoState(
            value = p[wMax][bMax][rTarget],
            batProbs = lastBatP,
            bowlProbs = lastBowlQ,
            safeOutcome = lastSafe,
            outOutcome = lastOut,
        )
    }

    internal data class GtoState(
        val value: Double,
        val batProbs: DoubleArray,
        val bowlProbs: DoubleArray,
        val safeOutcome: DoubleArray,
        val outOutcome: Double,
    )

    fun buildOpponentProfile(
        opponentName: String,
        opponentRole: AdvisorRole,
        historical: List<RevealedDelivery>,
        live: List<RevealedDelivery>,
    ): OpponentProfile {
        val counts = DoubleArray(7)
        val trans = Array(7) { DoubleArray(7) }
        var totalWeight = 0.0
        var totalBalls = 0
        var liveBalls = 0
        var repeatAttempts = 0
        var repeatHits = 0
        var lastLiveThrow: Int? = null

        fun ingestSequence(seq: List<RevealedDelivery>, weight: Double) {
            var prev: Int? = null
            var prevInning = -1
            for (d in seq) {
                val matchesRole = if (opponentRole == AdvisorRole.BOWL) {
                    d.bowler.equals(opponentName, ignoreCase = true)
                } else {
                    d.batter.equals(opponentName, ignoreCase = true)
                }
                if (!matchesRole) continue
                val t = if (opponentRole == AdvisorRole.BOWL) d.bowlThrow else d.batThrow
                if (t !in 1..6) continue
                counts[t] += weight
                totalWeight += weight
                totalBalls++
                if (d.isLive) {
                    liveBalls++
                    lastLiveThrow = t
                }
                if (prev != null && prevInning == d.inning) {
                    trans[prev][t] += weight
                    repeatAttempts++
                    if (prev == t) repeatHits++
                }
                prev = t
                prevInning = d.inning
            }
        }

        ingestSequence(historical, 1.0)
        ingestSequence(live, LIVE_WEIGHT)

        return OpponentProfile(
            name = opponentName,
            roleEvaluated = opponentRole,
            totalBalls = totalBalls,
            liveBalls = liveBalls,
            weightedCounts = counts,
            totalWeight = totalWeight,
            transitionWeights = trans,
            repeatAttempts = repeatAttempts,
            repeatHits = repeatHits,
            lastThrow = lastLiveThrow,
        )
    }

    fun recommend(
        myRole: AdvisorRole,
        wicketsLeft: Int,
        ballsLeft: Int,
        runsNeeded: Int?, // null for 1st innings; >= 1 for 2nd innings chase
        opponentName: String,
        historical: List<RevealedDelivery>,
        live: List<RevealedDelivery>,
    ): AdvisorRecommendation {
        val isChase = runsNeeded != null && runsNeeded > 0
        val gto = if (isChase) {
            solveChaseGto(runsNeeded!!, wicketsLeft, ballsLeft)
        } else {
            solveFirstInningsGto(wicketsLeft, ballsLeft)
        }

        val oppRole = if (myRole == AdvisorRole.BAT) AdvisorRole.BOWL else AdvisorRole.BAT
        val oppGto = if (myRole == AdvisorRole.BAT) gto.bowlProbs else gto.batProbs
        val myGto = if (myRole == AdvisorRole.BAT) gto.batProbs else gto.bowlProbs

        val profile = if (opponentName.isNotBlank()) {
            buildOpponentProfile(opponentName, oppRole, historical, live)
        } else {
            OpponentProfile("", oppRole, 0, 0, DoubleArray(7), 0.0, Array(7) { DoubleArray(7) }, 0, 0, null)
        }

        // 1. Dirichlet-smoothed base opponent distribution centered on GTO prior
        val baseOpp = DoubleArray(7)
        for (k in 1..6) {
            baseOpp[k] = (PRIOR_ALPHA * oppGto[k] + profile.weightedCounts[k]) / (PRIOR_ALPHA + profile.totalWeight)
        }

        // 2. Blend Markov transition signal if opponent already revealed a throw in this innings
        val oppEst = DoubleArray(7)
        val prev = profile.lastThrow
        if (prev != null && prev in 1..6) {
            var rowSum = 0.0
            for (k in 1..6) rowSum += profile.transitionWeights[prev][k]
            if (rowSum > 0.0) {
                for (k in 1..6) {
                    oppEst[k] = (MARKOV_BETA * baseOpp[k] + profile.transitionWeights[prev][k]) / (MARKOV_BETA + rowSum)
                }
            } else {
                for (k in 1..6) oppEst[k] = baseOpp[k]
            }
        } else {
            for (k in 1..6) oppEst[k] = baseOpp[k]
        }

        // Normalize defensively
        val oppSum = (1..6).sumOf { oppEst[it] }.coerceAtLeast(1e-9)
        for (k in 1..6) oppEst[k] /= oppSum

        // 3. Evaluate each move k in 1..6 against Bayesian-estimated opponent distribution
        val evs = DoubleArray(7)
        for (k in 1..6) {
            if (myRole == AdvisorRole.BAT) {
                evs[k] = (1.0 - oppEst[k]) * gto.safeOutcome[k] + oppEst[k] * gto.outOutcome
            } else {
                // Expected damage prevented (or win-prob swing saved) by bowling k
                val swing = (gto.safeOutcome[k] - gto.outOutcome).coerceAtLeast(0.0)
                evs[k] = oppEst[k] * swing
            }
        }

        // 4. Softened exploitative mix: blend GTO with softmax over EV advantage (keeps you hard to counter-read)
        val maxEv = (1..6).maxOf { evs[it] }
        val minEv = (1..6).minOf { evs[it] }
        val spread = (maxEv - minEv).coerceAtLeast(1e-6)
        val confidence = (profile.totalWeight / (profile.totalWeight + 10.0)).coerceIn(0.0, 0.80)
        val temp = spread * 0.28
        val soft = DoubleArray(7)
        var softSum = 0.0
        for (k in 1..6) {
            val w = exp((evs[k] - maxEv) / temp)
            soft[k] = w
            softSum += w
        }
        val mix = DoubleArray(7)
        for (k in 1..6) {
            val exploitP = soft[k] / softSum
            mix[k] = (1.0 - confidence) * myGto[k] + confidence * exploitP
        }

        val evals = (1..6).map { k ->
            MoveEvaluation(
                move = k,
                gtoPct = myGto[k] * 100.0,
                oppEstPct = oppEst[k] * 100.0,
                expectedValue = evs[k],
                mixPct = mix[k] * 100.0,
            )
        }
        val ranked = evals.sortedByDescending { it.expectedValue }
        val primary = ranked[0].move
        val secondary = ranked[1].move

        val note = buildScoutingNote(profile, oppEst, oppGto)

        return AdvisorRecommendation(
            role = myRole,
            isChase = isChase,
            ballsLeft = ballsLeft,
            wicketsLeft = wicketsLeft,
            runsNeeded = runsNeeded,
            gtoBaselineValue = gto.value,
            primaryMove = primary,
            secondaryMove = secondary,
            moves = evals,
            sampleBalls = profile.totalBalls,
            liveSampleBalls = profile.liveBalls,
            scoutingNote = note,
        )
    }

    private fun buildScoutingNote(
        profile: OpponentProfile,
        oppEst: DoubleArray,
        oppGto: DoubleArray,
    ): String {
        if (profile.totalBalls < 3) {
            return if (profile.name.isBlank()) {
                "Pure GTO equilibrium baseline (no opponent selected)."
            } else {
                "Low sample on ${profile.name} (${profile.totalBalls}b) · playing GTO baseline."
            }
        }
        val verb = if (profile.roleEvaluated == AdvisorRole.BOWL) "bowls" else "bats"
        var topMove = 1
        var topLeak = -1.0
        for (k in 1..6) {
            val leak = oppEst[k] - oppGto[k]
            if (leak > topLeak) {
                topLeak = leak
                topMove = k
            }
        }
        val favMove = (1..6).maxByOrNull { oppEst[it] } ?: 6
        val favPct = (oppEst[favMove] * 100.0).toInt()
        val repeatText = profile.repeatRate?.let { r ->
            if (r < 0.11) " · avoids repeats (${((1.0 - r) * 100).toInt()}%)"
            else if (r > 0.25) " · repeats often (${(r * 100).toInt()}%)"
            else ""
        } ?: ""
        val liveTag = if (profile.liveBalls > 0) " (${profile.liveBalls} live)" else ""
        return if (topLeak > 0.05) {
            "${profile.name} over-$verb $topMove (${(oppEst[topMove] * 100).toInt()}% vs ${(oppGto[topMove] * 100).toInt()}% GTO)$repeatText · ${profile.totalBalls}b$liveTag"
        } else {
            "${profile.name} $verb $favMove most ($favPct%)$repeatText · ${profile.totalBalls}b$liveTag"
        }
    }

    /** Convenience helper: analyzes a live `handlive` room strictly from its revealed scoreboard & `log`. */
    fun analyzeLiveRoom(
        room: Map<String, Any?>,
        me: String,
        historical: List<RevealedDelivery>,
    ): AdvisorRecommendation? {
        val status = room.rStr("status")
        if (status != "play") return null
        val t = room.rTeams()
        val bt = room.rInt("batTeam").coerceIn(0, 1)
        val batter = Rooms.batter(room)
        val bowler = Rooms.bowler(room)
        val myRole = when (me) {
            batter -> AdvisorRole.BAT
            bowler -> AdvisorRole.BOWL
            else -> return null
        }
        val opponent = if (myRole == AdvisorRole.BAT) bowler else batter
        val teamSize = t[bt].size.coerceAtLeast(1)
        val wktsLeft = (teamSize - room.rInt("wkts")).coerceIn(1, 2)
        val limit = room.rInt("limit")
        val balls = room.rInt("balls")
        val ballsLeft = if (limit > 0) (limit - balls).coerceAtLeast(1) else 0
        val inn = room.rInt("inn")
        val runsNeeded = if (inn == 2) (room.rInt("f_runs") + 1 - room.rInt("runs")).coerceAtLeast(1) else null
        val liveLog = parseRoomLog(room.rStr("log"))
        return recommend(
            myRole = myRole,
            wicketsLeft = wktsLeft,
            ballsLeft = ballsLeft,
            runsNeeded = runsNeeded,
            opponentName = opponent,
            historical = historical,
            live = liveLog,
        )
    }

    fun formatValue(rec: AdvisorRecommendation): String = if (rec.isChase) {
        String.format(Locale.US, "%.0f%% WIN", rec.gtoBaselineValue * 100.0)
    } else {
        String.format(Locale.US, "%.1f EXP RUNS", rec.gtoBaselineValue)
    }
}
