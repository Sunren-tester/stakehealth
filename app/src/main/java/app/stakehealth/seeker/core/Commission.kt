package app.stakehealth.seeker.core

import java.math.BigInteger

/** Mainnet epoch schedule (no warmup at current epochs). */
const val SLOTS_PER_EPOCH = 432_000L

fun epochOf(slot: Long): Long = slot / SLOTS_PER_EPOCH
fun slotIndex(slot: Long): Long = slot % SLOTS_PER_EPOCH

/** First epoch in which SIMD-0249 ("delay commission updates") was active on mainnet-beta. */
const val DELAYED_COMMISSION_EPOCH = 991L

/** First whole epoch in which `epochCredits` are lamports (Alpenglow started during epoch 1064). */
const val FIRST_LAMPORT_CREDITS_EPOCH = 1065L

/** Below this gross reward the commission rate computed from a payout is too coarse to use. */
const val MIN_GROSS_LAMPORTS = 1_000_000L

/** Rates that differ by at most this much are equal (payouts are rounded per stake account). */
const val RATE_TOLERANCE_BPS = 1

/** A commission move of at least this size (10 percentage points) counts for the pattern rule. */
const val PATTERN_SWING_BPS = 1_000

/** Epochs with a hidden rate, and raises back up, needed to call the changes a repeated pattern. */
const val PATTERN_MIN_EPOCHS = 3
const val PATTERN_MIN_RAISES = 2

/**
 * When a commission change counts. Since epoch 991 the rewards of epoch `E` use the commission stored at the
 * start of `E - 1`. A change made during epoch `N` is first in the snapshot at the start of `N + 1`, so it first
 * applies to the rewards of `N + 2`. See docs/COMMISSION_RESEARCH.md.
 */
object CommissionRule {
    /**
     * The epoch whose first moment fixes the commission for the rewards of [rewardEpoch]. Before SIMD-0249 the
     * value at payout was used (the start of the next epoch). Null for the switch-over epoch 990, which was not verified.
     */
    fun snapshotEpoch(rewardEpoch: Long): Long? = when {
        rewardEpoch >= DELAYED_COMMISSION_EPOCH -> rewardEpoch - 1
        rewardEpoch == DELAYED_COMMISSION_EPOCH - 1 -> null
        else -> rewardEpoch + 1
    }

    /** First epoch whose rewards are charged at a rate set during [changeEpoch] (rule since SIMD-0249). */
    fun firstRewardEpoch(changeEpoch: Long): Long = changeEpoch + 2
}

/** Commission of one vote account over time, from its commission transactions. */
data class CommissionHistory(
    /** Oldest first; changes in the same slot keep their execution order. */
    val changes: List<CommissionChange>,
    /** The transactions read cover everything from this slot on; null when nothing was read. */
    val coveredFromSlot: Long?,
    /** Commission in the vote account now. */
    val currentBps: Int?,
    /** Commission before the oldest change, if known. */
    val initialBps: Int? = null,
) {
    /**
     * False when the newest change read does not explain the current value: a change is missing, for example
     * because another withdraw authority signed it. Such a history is not used for conclusions.
     */
    val consistent: Boolean get() = currentBps == null || changes.isEmpty() || changes.last().newBps == currentBps

    /** Commission stored at the first moment of [epoch] (before any transaction in it); null if unknown. */
    fun atStart(epoch: Long): Int? {
        if (!consistent) return null
        val start = epoch * SLOTS_PER_EPOCH
        changes.lastOrNull { it.slot < start }?.let { return it.newBps }
        if (initialBps != null) return initialBps
        // No change seen before: only a history without any change, reaching back that far, gives the value.
        return if (changes.isEmpty() && coveredFromSlot != null && coveredFromSlot <= start) currentBps else null
    }

    /** Lowest commission the vote account showed at any moment of [epoch]; null if its start value is unknown. */
    fun lowestShown(epoch: Long): Int? {
        val start = atStart(epoch) ?: return null
        return changes.filter { epochOf(it.slot) == epoch }.minOfOrNull { it.newBps }?.coerceAtMost(start) ?: start
    }

    /** Value before change [i], if known. */
    fun before(i: Int): Int? = if (i > 0) changes[i - 1].newBps else initialBps

    /**
     * Epochs up to [currentEpoch] that started at a rate at least [PATTERN_SWING_BPS] above the lowest one shown later
     * in the same epoch. The start value is the one that counts, so a wallet showed less than what applies.
     */
    fun hiddenRateEpochs(currentEpoch: Long): List<Long> =
        changes.map { epochOf(it.slot) }.distinct().filter { e ->
            val start = atStart(e)
            e <= currentEpoch && start != null && start - lowestShown(e)!! >= PATTERN_SWING_BPS
        }

    /** Large raises seen (previous value known). */
    val largeRaises: Int
        get() = if (!consistent) 0 else changes.indices.count { i -> before(i)?.let { changes[i].newBps - it >= PATTERN_SWING_BPS } == true }
}

/** What a closed epoch's payout shows: commission lamports against the vote account's gross reward. */
data class EpochPayout(val epoch: Long, val grossLamports: Long, val commissionLamports: Long) {
    /** Commission actually charged, in basis points (rounded); null when the gross reward is too small to tell. */
    val chargedBps: Int?
        get() {
            if (grossLamports < MIN_GROSS_LAMPORTS || commissionLamports < 0) return null
            val g = BigInteger.valueOf(grossLamports)
            return BigInteger.valueOf(commissionLamports).multiply(BigInteger.valueOf(20_000)).add(g)
                .divide(g.shiftLeft(1)).toInt().coerceAtMost(10_000)
        }
}

/** Why the charged commission could not be computed for a validator. */
enum class ChargedGap {
    /** The RPC had no payout data (being paid, pruned, or the request failed). */
    NO_PAYOUT_DATA,

    /** Commission is paid to another account, so the vote account's payout says nothing. */
    CUSTOM_COLLECTOR,

    /** The validator earned (almost) nothing in the epochs read. */
    NO_REWARDS,
}

enum class EvidenceKind {
    COMMISSION_CHANGED,
    SCHEDULED_INCREASE,
    EFFECTIVE_INCREASE,
    REPEATED_PATTERN,
    CONFIRMED_REDUCTION,
    INSUFFICIENT_DATA,
}

enum class EvidenceSource { VOTE_ACCOUNT, TRANSACTIONS, PAYOUTS, PAYOUTS_AND_TRANSACTIONS }

/** HIGH: read directly from chain data. MEDIUM: follows from the rule, not yet visible in a payout. */
enum class Confidence { HIGH, MEDIUM }

/** One statement about a validator's commission. States numbers, never intent. */
data class Evidence(
    val kind: EvidenceKind,
    val source: EvidenceSource,
    val confidence: Confidence,
    val fromBps: Int? = null,
    val toBps: Int? = null,
    /** The epoch the statement is about (of the change, or whose rewards were charged / will be). */
    val epoch: Long? = null,
    /** Number of epochs, for a pattern. */
    val count: Int = 0,
    val gap: ChargedGap? = null,
)

/** The displayed commission is above the one last charged. */
data class PendingIncrease(
    val fromBps: Int,
    val toBps: Int,
    /** First epoch whose rewards are charged more, or the earliest possible one when not [exact]. */
    val fromEpoch: Long,
    /** True when [fromEpoch] is certain; false when it is only the earliest possible epoch. */
    val exact: Boolean,
) {
    /** Deactivating in this epoch or earlier avoids the new rate completely. */
    val lastEpochToAct: Long get() = fromEpoch - 1
}

data class CommissionPattern(
    /** Epochs that started at a higher rate than was shown later in them. */
    val epochs: List<Long>,
    /** Highest start rate and lowest shown rate in those epochs. */
    val highBps: Int,
    val lowBps: Int,
    /** A payout charged the higher rate. */
    val confirmedByPayout: Boolean,
)

/** Everything the app knows about one validator's commission in [currentEpoch]. */
data class CommissionAssessment(
    val currentEpoch: Long,
    /** What wallets show now. */
    val displayedBps: Int?,
    /** Closed epochs with payout data, newest first. */
    val payouts: List<EpochPayout>,
    val gap: ChargedGap?,
    /** Rates for the rewards of the current and the next epoch, already fixed by the rule; null if unknown. */
    val currentEpochBps: Int?,
    val nextEpochBps: Int?,
    val pending: PendingIncrease?,
    val pattern: CommissionPattern?,
    val evidence: List<Evidence>,
) {
    val lastPayout: EpochPayout? get() = payouts.firstOrNull { it.chargedBps != null }
    val lastChargedBps: Int? get() = lastPayout?.chargedBps

    /** Best known rate that applies to rewards being earned now; falls back to the last payout, then to the display. */
    val effectiveBps: Int? get() = currentEpochBps ?: lastChargedBps ?: displayedBps

    /** False when [effectiveBps] is only what the vote account displays. */
    val effectiveVerified: Boolean get() = currentEpochBps != null || lastChargedBps != null

    fun has(kind: EvidenceKind) = evidence.any { it.kind == kind }
}

object CommissionAnalyzer {
    /**
     * Combines the displayed commission, closed-epoch [payouts] and the transaction [history] (null when not read).
     * Payouts are the strongest source; a history that contradicts the current value or a payout is ignored.
     * [knownPattern] keeps a pattern found by an earlier full check when no history is read (background checks).
     */
    fun assess(
        currentEpoch: Long,
        displayedBps: Int?,
        payouts: List<EpochPayout>,
        gap: ChargedGap?,
        history: CommissionHistory?,
        knownPattern: CommissionPattern? = null,
    ): CommissionAssessment {
        val closed = payouts.filter { it.epoch < currentEpoch && it.epoch >= FIRST_LAMPORT_CREDITS_EPOCH }.sortedByDescending { it.epoch }
        val charged = closed.mapNotNull { p -> p.chargedBps?.let { p.epoch to it } }
        val realGap = when {
            charged.isNotEmpty() -> null
            gap != null -> gap
            closed.isNotEmpty() -> ChargedGap.NO_REWARDS
            else -> ChargedGap.NO_PAYOUT_DATA
        }
        val h = history?.takeIf { it.consistent && !contradicts(it, charged) }

        val current = CommissionRule.snapshotEpoch(currentEpoch)?.let { h?.atStart(it) }
        val next = h?.atStart(currentEpoch)
        val pending = pending(currentEpoch, displayedBps, charged.firstOrNull(), current, next)
        val pattern = pattern(currentEpoch, h, charged) ?: knownPattern

        val evidence = buildList {
            if (pattern != null) {
                if (pattern.confirmedByPayout) {
                    charged.firstOrNull { it.second - pattern.lowBps >= PATTERN_SWING_BPS }?.let { (e, bps) ->
                        add(Evidence(EvidenceKind.CONFIRMED_REDUCTION, EvidenceSource.PAYOUTS_AND_TRANSACTIONS, Confidence.HIGH, pattern.lowBps, bps, e))
                    }
                }
                add(
                    Evidence(
                        EvidenceKind.REPEATED_PATTERN, EvidenceSource.TRANSACTIONS, Confidence.HIGH,
                        pattern.lowBps, pattern.highBps, pattern.epochs.maxOrNull(), pattern.epochs.size,
                    ),
                )
            }
            if (pending != null) {
                add(
                    Evidence(
                        EvidenceKind.SCHEDULED_INCREASE,
                        if (charged.isEmpty()) EvidenceSource.TRANSACTIONS else EvidenceSource.PAYOUTS,
                        if (pending.exact) Confidence.HIGH else Confidence.MEDIUM,
                        pending.fromBps, pending.toBps, pending.fromEpoch,
                    ),
                )
            }
            charged.zipWithNext().firstOrNull { (new, old) -> new.first == old.first + 1 && new.second > old.second + RATE_TOLERANCE_BPS }
                ?.let { (new, old) ->
                    add(Evidence(EvidenceKind.EFFECTIVE_INCREASE, EvidenceSource.PAYOUTS, Confidence.HIGH, old.second, new.second, new.first))
                }
            h?.changes?.lastIndex?.takeIf { it >= 0 }?.let { i ->
                val c = h.changes[i]
                add(Evidence(EvidenceKind.COMMISSION_CHANGED, EvidenceSource.TRANSACTIONS, Confidence.HIGH, h.before(i), c.newBps, epochOf(c.slot)))
            }
            if (realGap != null) {
                add(Evidence(EvidenceKind.INSUFFICIENT_DATA, EvidenceSource.PAYOUTS, Confidence.HIGH, gap = realGap))
            }
        }
        return CommissionAssessment(currentEpoch, displayedBps, closed, realGap, current, next, pending, pattern, evidence)
    }

    /** A payout charged a rate the history says was not in force: some change is missing from the history. */
    private fun contradicts(h: CommissionHistory, charged: List<Pair<Long, Int>>): Boolean = charged.any { (epoch, bps) ->
        val expected = CommissionRule.snapshotEpoch(epoch)?.let(h::atStart)
        expected != null && kotlin.math.abs(expected - bps) > RATE_TOLERANCE_BPS
    }

    private fun pending(epoch: Long, displayed: Int?, lastCharged: Pair<Long, Int>?, current: Int?, next: Int?): PendingIncrease? {
        if (displayed == null) return null
        val base = lastCharged?.second ?: current ?: next ?: return null
        val steps = listOf(epoch to current, epoch + 1 to next, epoch + 2 to displayed)
        val i = steps.indexOfFirst { (_, r) -> r != null && r > base + RATE_TOLERANCE_BPS }
        if (i < 0) return null
        // Exact only when every earlier epoch is known to be charged at the old rate.
        val exact = steps.take(i).all { it.second != null } && (i > 0 || lastCharged?.first == epoch - 1)
        val from = steps.take(i).firstOrNull { it.second == null }?.first ?: steps[i].first
        val to = steps.drop(i).mapNotNull { it.second }.last()
        // Raised and cut back again before it settles: report the highest rate already fixed.
        val rate = if (to > base + RATE_TOLERANCE_BPS) to else steps[i].second!!
        return PendingIncrease(base, rate, from, exact)
    }

    private fun pattern(epoch: Long, h: CommissionHistory?, charged: List<Pair<Long, Int>>): CommissionPattern? {
        if (h == null || h.largeRaises < PATTERN_MIN_RAISES) return null
        val hidden = h.hiddenRateEpochs(epoch)
        if (hidden.size < PATTERN_MIN_EPOCHS) return null
        val low = hidden.minOf { h.lowestShown(it)!! }
        val high = hidden.maxOf { h.atStart(it)!! }
        val confirmed = charged.any { (e, bps) ->
            CommissionRule.snapshotEpoch(e)?.let { s -> s in hidden && bps - h.lowestShown(s)!! >= PATTERN_SWING_BPS } == true
        }
        return CommissionPattern(hidden, high, low, confirmed)
    }
}
