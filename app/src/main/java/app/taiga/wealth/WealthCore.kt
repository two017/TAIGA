package app.taiga.wealth

/** TGC is an in-app accounting unit, not currency. Amounts are integral and never fractional. */
@JvmInline
value class Tgc(val value: Long) : Comparable<Tgc> {
    operator fun plus(other: Tgc): Tgc = Tgc(Math.addExact(value, other.value))
    operator fun minus(other: Tgc): Tgc = Tgc(Math.subtractExact(value, other.value))
    operator fun unaryMinus(): Tgc = Tgc(Math.negateExact(value))
    override fun compareTo(other: Tgc): Int = value.compareTo(other.value)
}

enum class WealthBucket {
    EARNED,
    LEADERSHIP_PREMIUM,
    WAGER,
    ADJUSTMENT,
}

enum class WealthEntryType {
    MATCH_PARTICIPATION,
    MATCH_PERFORMANCE,
    ACHIEVEMENT,
    STRATEGIC_CONTRIBUTION,
    LEADERSHIP_PREMIUM,
    WAGER_STAKE,
    WAGER_PAYOUT,
    WAGER_REFUND,
    REVERSAL,
    ADJUSTMENT;

    fun defaultBucket(): WealthBucket? = when (this) {
        MATCH_PARTICIPATION,
        MATCH_PERFORMANCE,
        ACHIEVEMENT,
        STRATEGIC_CONTRIBUTION -> WealthBucket.EARNED
        LEADERSHIP_PREMIUM -> WealthBucket.LEADERSHIP_PREMIUM
        WAGER_STAKE,
        WAGER_PAYOUT,
        WAGER_REFUND -> WealthBucket.WAGER
        ADJUSTMENT -> WealthBucket.ADJUSTMENT
        REVERSAL -> null
    }
}

enum class WealthEntryStatus { PENDING, POSTED, REJECTED }

enum class ContributionCategory { ORGANISATION, RECORDKEEPING, STRATEGIC_SUPPORT, OTHER }

enum class ContributionStatus { PENDING, APPROVED, REJECTED }

private val KEY_SEGMENT_REGEX = Regex("^[A-Za-z0-9._-]+$")

internal fun isValidKeySegment(value: String): Boolean =
    value.isNotEmpty() && KEY_SEGMENT_REGEX.matches(value) && value != "." && value != ".."

internal fun isSafeFirestoreId(value: String): Boolean =
    value.isNotBlank() &&
        value == value.trim() &&
        '/' !in value &&
        value != "." &&
        value != ".." &&
        !(value.startsWith("__") && value.endsWith("__"))

/**
 * Policy context anchored to TAIGA's canonical member names (resolved server-side from
 * members/{uid}.name, never ephemeral device auth UIDs or untrusted client strings).
 */
data class WealthPolicyContext(
    val policyVersion: Int,
    val leaderPlayerId: String,
    val authorizedMembers: Set<String>,
) {
    init {
        require(policyVersion > 0) { "policyVersion must be positive" }
        require(authorizedMembers.isNotEmpty()) { "authorizedMembers cannot be empty" }
        require(authorizedMembers.all(::isValidKeySegment)) { "all authorized member IDs must be canonical" }
        require(leaderPlayerId in authorizedMembers) { "leaderPlayerId must be an authorized member" }
    }
}

/** Immutable value object. Persisted POSTED entries must never be edited in place. */
data class WealthTransaction(
    val transactionId: String,
    val playerId: String,
    val amount: Tgc,
    val type: WealthEntryType,
    val sourceId: String,
    val sourceKey: String,
    val policyVersion: Int,
    val description: String,
    val createdAt: Long,
    val createdBy: String,
    val status: WealthEntryStatus,
    val reversesTransactionId: String? = null,
    val bucket: WealthBucket? = type.defaultBucket(),
) {
    fun validate() {
        require(isSafeFirestoreId(transactionId)) { "transactionId must be a safe document ID" }
        require(isValidKeySegment(playerId)) { "playerId must be a canonical member identifier" }
        require(sourceId.isNotBlank()) { "sourceId is required" }
        require(isSafeFirestoreId(sourceKey)) { "sourceKey must be a safe document ID" }
        require(policyVersion > 0) { "policyVersion must be positive" }
        require(description.isNotBlank()) { "description is required" }
        require(createdAt > 0L) { "createdAt must be positive" }
        require(createdBy.isNotBlank()) { "createdBy is required" }

        when (type) {
            WealthEntryType.REVERSAL -> {
                val targetId = reversesTransactionId
                require(amount.value < 0L) { "reversal amount must be strictly negative" }
                require(!targetId.isNullOrBlank()) { "reversal must identify the original transaction" }
                require(isSafeFirestoreId(targetId)) { "reversesTransactionId must be a safe document ID" }
                require(targetId != transactionId) { "transaction cannot reverse itself" }
            }
            WealthEntryType.ADJUSTMENT -> {
                require(reversesTransactionId == null) { "only reversal entries may reference a reversed transaction" }
                require(bucket == WealthBucket.ADJUSTMENT) { "adjustment entries must belong to ADJUSTMENT bucket" }
                if (status == WealthEntryStatus.POSTED) {
                    require(amount.value != 0L) { "posted adjustment cannot be zero" }
                }
            }
            WealthEntryType.WAGER_STAKE -> {
                require(amount.value < 0L) { "wager stake amount must be strictly negative" }
                require(reversesTransactionId == null) { "only reversal entries may reference a reversed transaction" }
                require(bucket == WealthBucket.WAGER) { "wager stake must use bucket WAGER" }
            }
            WealthEntryType.WAGER_PAYOUT,
            WealthEntryType.WAGER_REFUND -> {
                require(amount.value > 0L) { "$type amount must be strictly positive" }
                require(reversesTransactionId == null) { "only reversal entries may reference a reversed transaction" }
                require(bucket == WealthBucket.WAGER) { "$type must use bucket WAGER" }
            }
            WealthEntryType.MATCH_PARTICIPATION,
            WealthEntryType.MATCH_PERFORMANCE,
            WealthEntryType.ACHIEVEMENT,
            WealthEntryType.STRATEGIC_CONTRIBUTION,
            WealthEntryType.LEADERSHIP_PREMIUM -> {
                require(amount.value > 0L) { "$type amount must be strictly positive" }
                require(reversesTransactionId == null) { "only reversal entries may reference a reversed transaction" }
                require(bucket == type.defaultBucket()) { "$type must use bucket ${type.defaultBucket()}" }
            }
        }
    }
}

data class WealthContributionRequest(
    val requestId: String,
    val contributorId: String,
    val category: ContributionCategory,
    val description: String,
    val evidenceReference: String,
    val requestedAmount: Tgc,
    val submittedAt: Long,
    val status: ContributionStatus = ContributionStatus.PENDING,
    val approvedBy: String? = null,
)

/** A contribution cannot be self-approved, even by a member with leadership privileges. */
fun validateContributionApproval(
    request: WealthContributionRequest,
    approverId: String,
    authorizedMembers: Set<String>,
) {
    require(isSafeFirestoreId(request.requestId)) { "requestId must be a safe document ID" }
    require(request.contributorId in authorizedMembers) { "contributorId must be an authorized member" }
    require(approverId in authorizedMembers) { "approverId must be an authorized member" }
    require(request.description.isNotBlank()) { "description is required" }
    require(request.evidenceReference.isNotBlank()) { "evidenceReference is required" }
    require(request.requestedAmount.value > 0L) { "requestedAmount must be positive" }
    require(request.submittedAt > 0L) { "submittedAt must be positive" }
    require(request.status == ContributionStatus.PENDING) { "only pending requests can be approved" }
    require(request.approvedBy == null) { "pending request cannot already carry an approver" }
    require(!approverId.equals(request.contributorId, ignoreCase = true)) {
        "contributor cannot approve their own request"
    }
}

/** Pure validation/planning only. This does not post to Firestore or grant credits. */
data class WealthAwardCommand(
    val playerId: String,
    val amount: Tgc,
    val type: WealthEntryType,
    val sourceId: String,
    val sourceKey: String,
    val policyVersion: Int,
    val description: String,
    val requestedBy: String,
) {
    fun validate(policy: WealthPolicyContext) {
        require(policyVersion == policy.policyVersion) { "command policyVersion must match active policy" }
        require(playerId in policy.authorizedMembers) { "playerId must be an authorized member" }
        require(amount.value > 0L) { "award amount must be positive" }
        require(
            type !in setOf(
                WealthEntryType.REVERSAL,
                WealthEntryType.ADJUSTMENT,
                WealthEntryType.WAGER_STAKE,
                WealthEntryType.WAGER_PAYOUT,
                WealthEntryType.WAGER_REFUND,
            ),
        ) {
            "reversals, adjustments, and wagers require dedicated audited workflows"
        }
        require(sourceId.isNotBlank()) { "sourceId is required" }
        require(isSafeFirestoreId(sourceKey)) { "sourceKey must be a safe document ID" }
        require(description.isNotBlank()) { "description is required" }
        require(requestedBy.isNotBlank()) { "requestedBy is required" }
        if (type == WealthEntryType.LEADERSHIP_PREMIUM) {
            require(playerId == policy.leaderPlayerId) {
                "leadership premium may only be issued to the canonical policy leader"
            }
            val expectedKey = WealthIdempotency.leadershipPremium(playerId, policyVersion)
            require(sourceKey == expectedKey) {
                "leadership premium sourceKey must exactly match $expectedKey"
            }
        }
    }
}

data class WealthBalance(
    val playerId: String,
    val grossEarned: Tgc,
    val earnedReversals: Tgc,
    val grossLeadershipPremium: Tgc,
    val leadershipReversals: Tgc,
    val adjustments: Tgc,
    val adjustmentReversals: Tgc,
    val postedEntryCount: Int,
    val wagerNet: Tgc = Tgc(0),
    val wagerReversals: Tgc = Tgc(0),
) {
    val earned: Tgc get() = grossEarned - earnedReversals
    val leadershipPremium: Tgc get() = grossLeadershipPremium - leadershipReversals
    val totalReversals: Tgc get() = earnedReversals + leadershipReversals + adjustmentReversals + wagerReversals
    val netWorth: Tgc get() = earned + leadershipPremium + adjustments + wagerNet
}

/**
 * Reconstructs a player's balance from posted ledger entries in an order-independent,
 * audit-verified pass. Enforces unique transactionId/sourceKey and exact 1:1 full reversals
 * attributed back to the target entry's bucket.
 */
fun calculateWealthBalance(playerId: String, entries: Iterable<WealthTransaction>): WealthBalance {
    require(isValidKeySegment(playerId)) { "playerId must be a canonical member identifier" }

    val posted = entries.filter { it.playerId == playerId && it.status == WealthEntryStatus.POSTED }
    val byId = LinkedHashMap<String, WealthTransaction>(posted.size)
    val seenSourceKeys = HashSet<String>(posted.size)
    var rawSum = Tgc(0)

    for (entry in posted) {
        entry.validate()
        require(byId.putIfAbsent(entry.transactionId, entry) == null) {
            "duplicate posted transactionId: ${entry.transactionId}"
        }
        require(seenSourceKeys.add(entry.sourceKey)) {
            "duplicate posted sourceKey: ${entry.sourceKey}"
        }
        rawSum += entry.amount
    }

    var grossEarned = Tgc(0)
    var earnedReversals = Tgc(0)
    var grossLeadership = Tgc(0)
    var leadershipReversals = Tgc(0)
    var adjustments = Tgc(0)
    var adjustmentReversals = Tgc(0)
    var wagerNet = Tgc(0)
    var wagerReversals = Tgc(0)
    val reversedTargetIds = HashSet<String>()

    for (entry in posted) {
        when (entry.type) {
            WealthEntryType.MATCH_PARTICIPATION,
            WealthEntryType.MATCH_PERFORMANCE,
            WealthEntryType.ACHIEVEMENT,
            WealthEntryType.STRATEGIC_CONTRIBUTION -> grossEarned += entry.amount

            WealthEntryType.LEADERSHIP_PREMIUM -> grossLeadership += entry.amount

            WealthEntryType.WAGER_STAKE,
            WealthEntryType.WAGER_PAYOUT,
            WealthEntryType.WAGER_REFUND -> wagerNet += entry.amount

            WealthEntryType.ADJUSTMENT -> adjustments += entry.amount

            WealthEntryType.REVERSAL -> {
                val targetId = requireNotNull(entry.reversesTransactionId)
                val target = requireNotNull(byId[targetId]) {
                    "reversal target $targetId must be a POSTED transaction for $playerId"
                }
                require(target.type != WealthEntryType.REVERSAL) {
                    "cannot reverse another reversal ($targetId)"
                }
                require(target.amount.value > 0L) {
                    "only positive posted entries can be reversed via REVERSAL ($targetId)"
                }
                require(reversedTargetIds.add(targetId)) {
                    "transaction $targetId has already been reversed"
                }
                require(entry.amount == -target.amount) {
                    "reversal ${entry.transactionId} must exactly offset target $targetId (${-target.amount.value})"
                }
                val targetBucket = requireNotNull(target.bucket ?: target.type.defaultBucket())
                if (entry.bucket != null) {
                    require(entry.bucket == targetBucket) {
                        "reversal bucket ${entry.bucket} does not match target bucket $targetBucket"
                    }
                }
                when (targetBucket) {
                    WealthBucket.EARNED -> earnedReversals += target.amount
                    WealthBucket.LEADERSHIP_PREMIUM -> leadershipReversals += target.amount
                    WealthBucket.WAGER -> {
                        wagerNet += entry.amount
                        wagerReversals += target.amount
                    }
                    WealthBucket.ADJUSTMENT -> {
                        adjustments += entry.amount
                        adjustmentReversals += target.amount
                    }
                }
            }
        }
    }

    return WealthBalance(
        playerId = playerId,
        grossEarned = grossEarned,
        earnedReversals = earnedReversals,
        grossLeadershipPremium = grossLeadership,
        leadershipReversals = leadershipReversals,
        adjustments = adjustments,
        adjustmentReversals = adjustmentReversals,
        postedEntryCount = posted.size,
        wagerNet = wagerNet,
        wagerReversals = wagerReversals,
    ).also { balance ->
        check(balance.netWorth == rawSum) {
            "balance reconciliation failure for $playerId: netWorth=${balance.netWorth.value}, rawSum=${rawSum.value}"
        }
    }
}

object WealthIdempotency {
    private fun requireSegment(name: String, value: String) {
        require(isValidKeySegment(value)) { "$name must match [A-Za-z0-9._-]+ without delimiters" }
    }

    fun matchParticipation(
        matchId: String,
        playerId: String,
        policyVersion: Int,
        revision: Int = 1,
    ): String {
        requireSegment("matchId", matchId)
        requireSegment("playerId", playerId)
        require(policyVersion > 0) { "policyVersion must be positive" }
        require(revision > 0) { "revision must be positive" }
        return "match:$matchId:rev:$revision:player:$playerId:policy:$policyVersion:participation"
    }

    fun matchPerformance(
        matchId: String,
        playerId: String,
        policyVersion: Int,
        revision: Int = 1,
    ): String {
        requireSegment("matchId", matchId)
        requireSegment("playerId", playerId)
        require(policyVersion > 0) { "policyVersion must be positive" }
        require(revision > 0) { "revision must be positive" }
        return "match:$matchId:rev:$revision:player:$playerId:policy:$policyVersion:performance"
    }

    fun achievement(achievementId: String, playerId: String): String {
        requireSegment("achievementId", achievementId)
        requireSegment("playerId", playerId)
        return "achievement:$achievementId:player:$playerId"
    }

    fun strategicContribution(requestId: String, playerId: String): String {
        requireSegment("requestId", requestId)
        requireSegment("playerId", playerId)
        return "contribution:$requestId:player:$playerId"
    }

    fun leadershipPremium(playerId: String, policyVersion: Int): String {
        requireSegment("playerId", playerId)
        require(policyVersion > 0) { "policyVersion must be positive" }
        return "leadership:$playerId:policy:$policyVersion"
    }

    fun reversal(originalTransactionId: String): String {
        require(isSafeFirestoreId(originalTransactionId)) { "originalTransactionId must be a safe document ID" }
        return "reversal:$originalTransactionId"
    }

    fun adjustment(adjustmentId: String, playerId: String): String {
        requireSegment("adjustmentId", adjustmentId)
        requireSegment("playerId", playerId)
        return "adjustment:$adjustmentId:player:$playerId"
    }
}

/** In-memory duplicate guard for deterministic tests. Production uniqueness must be atomic server-side. */
class WealthIdempotencyIndex(existingKeys: Iterable<String> = emptyList()) {
    private val keys = existingKeys.toMutableSet()

    @Synchronized
    fun register(sourceKey: String): Boolean {
        require(isSafeFirestoreId(sourceKey)) { "sourceKey must be a safe document ID" }
        return keys.add(sourceKey)
    }
}
