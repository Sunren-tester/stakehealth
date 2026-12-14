package app.stakehealth.seeker.core

import java.math.BigInteger

/**
 * Stake health scoring: exact port of Rust `scanner/crates/stakehealth` (`assess`,
 * `superminority`, `median_perf`). Integers only; BigInteger where Rust uses u128.
 */

/** One validator as seen in `getVoteAccounts`. */
data class Validator(
    val vote: String,
    /** Percent, 0..100. */
    val commission: Int,
    val delinquent: Boolean,
    val activatedStake: ULong,
    /** Credits earned in the last full epoch. */
    val creditsLastEpoch: ULong,
) {
    /** Credits per staked SOL in the last full epoch (0 without stake), saturating at u64::MAX. */
    fun perf(): ULong {
        if (activatedStake == 0uL) return 0uL
        val q = creditsLastEpoch.toBig().multiply(LAMPORTS_PER_SOL).divide(activatedStake.toBig())
        return if (q > U64_MAX_BIG) U64_MAX else q.toULongExact()
    }
}

sealed class Flag {
    data object NotDelegated : Flag()
    data object Deactivated : Flag()
    data object Deactivating : Flag()
    data object Activating : Flag()
    data object UnknownValidator : Flag()
    data object Delinquent : Flag()
    data class LowCredits(val pctOfMedian: ULong) : Flag()
    data class CommissionRaised(val from: Int, val to: Int) : Flag()
    data class HighCommission(val pct: Int) : Flag()
    data object NoRewardLastEpoch : Flag()
    data object Superminority : Flag()

    /**
     * The validator raised commission before an epoch boundary and lowered it right after
     * ([cycles] times in the read history). Added by [applyRug], never by [assess].
     */
    data class CommissionRug(val cycles: Int, val verdict: RugVerdict) : Flag()
}

data class Health(
    /** null when the account is not earning (undelegated or deactivated). */
    val score: Int?,
    val flags: List<Flag>,
)

/**
 * The smallest set of the largest validators that together hold more than one third of the
 * active stake (enough to halt the cluster).
 */
fun superminority(vals: List<Validator>): Set<String> {
    val v = vals.filter { it.activatedStake > 0uL }
        .sortedWith(compareByDescending<Validator> { it.activatedStake }.thenBy { it.vote })
    val total = v.fold(BigInteger.ZERO) { s, x -> s + x.activatedStake.toBig() }
    var acc = BigInteger.ZERO
    val out = LinkedHashSet<String>()
    for (x in v) {
        if (acc.multiply(THREE) > total) break
        acc += x.activatedStake.toBig()
        out.add(x.vote)
    }
    return out
}

/** Median [Validator.perf] among voting validators with stake (upper median; 0 if none). */
fun medianPerf(vals: List<Validator>): ULong {
    val c = vals.filter { !it.delinquent && it.activatedStake > 0uL }.map { it.perf() }.sorted()
    return c.getOrNull(c.size / 2) ?: 0uL
}

/**
 * Scores one stake account. [rewardsKnown] = false means last epoch's rewards could not be read
 * (e.g. RPC -32017 "Epoch rewards period still active"): the NoRewardLastEpoch rule is then skipped
 * rather than treating the missing reward as zero.
 */
fun assess(
    a: StakeAccount,
    v: Validator?,
    median: ULong,
    supermin: Set<String>,
    epoch: ULong,
    rewardsKnown: Boolean = true,
): Health {
    val flags = mutableListOf<Flag>()
    val voter = a.voter ?: return Health(null, listOf(Flag.NotDelegated))
    if (a.deactivationEpoch != U64_MAX) {
        if (a.deactivationEpoch < epoch) return Health(null, listOf(Flag.Deactivated))
        flags += Flag.Deactivating
    }
    if (a.activationEpoch >= epoch) flags += Flag.Activating
    if (v == null) {
        flags += Flag.UnknownValidator
        return Health(0, flags)
    }
    if (v.delinquent) {
        flags += Flag.Delinquent
        return Health(0, flags)
    }
    var score = 100L
    if (median != 0uL) {
        val pct = saturatingMul(v.perf(), 100uL) / median
        if (pct < 95uL) {
            score -= minOf((95L - pct.toLong()) * 2, 40L)
            flags += Flag.LowCredits(pct)
        }
    }
    val then = a.lastReward?.commission
    if (then != null && v.commission > then) {
        score -= 30
        flags += Flag.CommissionRaised(then, v.commission)
    }
    if (v.commission >= 50) {
        score -= 30
        flags += Flag.HighCommission(v.commission)
    }
    // Active for the whole previous epoch, yet nothing was paid for it.
    val fullyActiveLastEpoch = a.activationEpoch + 1uL < epoch
    if (rewardsKnown && fullyActiveLastEpoch && (a.lastReward == null || a.lastReward.lamports == 0uL)) {
        score -= 20
        flags += Flag.NoRewardLastEpoch
    }
    if (voter in supermin) {
        score -= 10
        flags += Flag.Superminority
    }
    return Health(score.coerceIn(0L, 100L).toInt(), flags)
}

private val LAMPORTS_PER_SOL: BigInteger = BigInteger.valueOf(1_000_000_000L)
private val THREE: BigInteger = BigInteger.valueOf(3)
private val U64_MAX_BIG: BigInteger = BigInteger.ONE.shiftLeft(64) - BigInteger.ONE

private fun ULong.toBig(): BigInteger = BigInteger(toString())
private fun BigInteger.toULongExact(): ULong = toString().toULong()

private fun saturatingMul(a: ULong, b: ULong): ULong =
    if (b != 0uL && a > U64_MAX / b) U64_MAX else a * b
