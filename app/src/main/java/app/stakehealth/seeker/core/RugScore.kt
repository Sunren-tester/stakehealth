package app.stakehealth.seeker.core

/** Highest score an account can keep while its validator runs (or is running) commission rugs. */
const val RUG_SCORE_CAP = 10

/** Penalty for a single observed rug cycle ([RugVerdict.WARNING]). */
const val RUG_WARNING_PENALTY = 30

/**
 * Folds the validator's [RugReport] into a [Health] from [assess] (kept separate so `assess` stays an
 * exact port of the Rust scorer):
 * - SYSTEMATIC / ACTIVE: score capped at [RUG_SCORE_CAP], [Flag.CommissionRug] added;
 * - WARNING: score minus [RUG_WARNING_PENALTY] (floor 0), flag added;
 * - NONE or no report: unchanged.
 *
 * A not-earning account (score null) is left unchanged: it pays no commission.
 */
fun applyRug(health: Health, rug: RugReport?): Health {
    val score = health.score ?: return health
    if (rug == null) return health
    val newScore = when (rug.verdict) {
        RugVerdict.NONE -> return health
        RugVerdict.WARNING -> (score - RUG_WARNING_PENALTY).coerceAtLeast(0)
        RugVerdict.SYSTEMATIC, RugVerdict.ACTIVE -> minOf(score, RUG_SCORE_CAP)
    }
    return Health(newScore, health.flags + Flag.CommissionRug(rug.cycleCount, rug.verdict))
}
