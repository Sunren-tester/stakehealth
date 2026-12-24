package app.stakehealth.seeker.core

/** Highest score at a validator that keeps (almost) everything, or repeatedly shows less than it charges. */
const val SCORE_CAP_TAKES_ALL = 10

/** Highest score at a validator that keeps at least half of the rewards. */
const val SCORE_CAP_HIGH = 40

const val HIGH_COMMISSION_BPS = 5_000
const val TAKES_ALL_BPS = 9_000

/** Penalties for an increase that has not been charged yet. */
const val PENALTY_PENDING_HIGH = 30
const val PENALTY_PENDING_LARGE = 15

/**
 * Folds the validator's commission into a [Health] from [assess]. The rate that applies counts, not the one shown:
 * - applied rate >= 90% or a repeated pattern: score at most [SCORE_CAP_TAKES_ALL];
 * - applied rate >= 50%: score at most [SCORE_CAP_HIGH];
 * - pending increase to >= 50%: minus 30; by >= 10 points: minus 15; smaller: a note without penalty;
 * - no payout data: a note without penalty (the score then rests on the displayed rate).
 *
 * An account that is not earning (score null) is unchanged: it pays no commission.
 */
fun applyCommission(health: Health, a: CommissionAssessment?): Health {
    var score = health.score ?: return health
    if (a == null) return Health(score, health.flags + Flag.CommissionUnverified)
    val flags = health.flags.toMutableList()
    val rate = a.effectiveBps
    a.pattern?.let { p ->
        score = minOf(score, SCORE_CAP_TAKES_ALL)
        flags += Flag.CommissionPattern(p.epochs.size, p.highBps, p.lowBps)
    }
    if (rate != null && rate >= HIGH_COMMISSION_BPS) {
        score = minOf(score, if (rate >= TAKES_ALL_BPS) SCORE_CAP_TAKES_ALL else SCORE_CAP_HIGH)
        flags += Flag.HighCommission(rate, a.effectiveVerified)
    }
    // A repeating validator always has some change pending; the pattern already says so.
    a.pending?.takeIf { a.pattern == null }?.let { p ->
        val penalty = when {
            p.toBps >= HIGH_COMMISSION_BPS -> PENALTY_PENDING_HIGH
            p.toBps - p.fromBps >= PATTERN_SWING_BPS -> PENALTY_PENDING_LARGE
            else -> 0
        }
        score = (score - penalty).coerceAtLeast(0)
        flags += Flag.CommissionIncrease(p)
    }
    if (!a.effectiveVerified) flags += Flag.CommissionUnverified
    return Health(score, flags)
}
