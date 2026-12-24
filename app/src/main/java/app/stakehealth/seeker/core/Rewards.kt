package app.stakehealth.seeker.core

import java.math.BigDecimal
import java.math.BigInteger

/** Above this charged rate, `actual / (1 - charged)` is too imprecise and the stake share is used instead. */
private const val MAX_BPS_FOR_INVERSION = 9_000

/** One closed epoch of one stake account. Null means unavailable, never zero. */
data class StakeEpochReward(
    val epoch: Long,
    /** Fact: lamports paid (`getInflationReward`). */
    val actual: Long?,
    /** Fact: commission charged by the validator for this epoch. */
    val chargedBps: Int?,
    /** Estimate: this account's reward before commission. */
    val gross: Long?,
    /** The rate used for [expected]: the lowest one shown while the applied rate was being fixed. */
    val referenceBps: Int?,
) {
    /** Estimate: reward at the shown rate; null when there is no difference between shown and charged. */
    val expected: Long? get() = if (gross == null || referenceBps == null) null else applyRate(gross, 10_000 - referenceBps)

    /** Estimate: [expected] minus [actual], never negative. */
    val missed: Long? get() = expected?.let { e -> actual?.let { a -> (e - a).coerceAtLeast(0) } }
}

/** Forecast, not a loss: what the pending or repeated higher rate would take per epoch, at the last epoch's reward. */
data class RewardsAtRisk(val lamportsPerEpoch: Long, val rateBps: Int, val fromEpoch: Long?)

data class StakeRewards(val epochs: List<StakeEpochReward>, val atRisk: RewardsAtRisk?) {
    private val known get() = epochs.filter { it.actual != null }

    /** Epochs with a payout record, and the sum actually received in them. */
    val knownEpochs: Int get() = known.size
    val actual: Long? get() = known.takeIf { it.isNotEmpty() }?.sumOf { it.actual!! }

    /** Epochs in which more was charged than shown, with the sums over those epochs only. */
    private val short get() = epochs.filter { (it.missed ?: 0) > 0 }
    val missedEpochs: Int get() = short.size
    val expected: Long? get() = short.takeIf { it.isNotEmpty() }?.sumOf { it.expected!! }
    val missed: Long? get() = short.takeIf { it.isNotEmpty() }?.sumOf { it.missed!! }
}

/** lamports × bps / 10000, rounded down, without overflow. */
internal fun applyRate(lamports: Long, bps: Int): Long =
    BigInteger.valueOf(lamports).multiply(BigInteger.valueOf(bps.toLong())).divide(BigInteger.valueOf(10_000)).toLong()

object Rewards {
    /**
     * True when [a] was active during [epoch] (warm-up of a single account takes one epoch in practice). A stake
     * deactivated in the epoch it was activated in never became active.
     */
    fun wasActive(a: StakeAccount, epoch: Long): Boolean =
        a.voter != null && a.activationEpoch < epoch.toULong() && a.deactivationEpoch >= epoch.toULong() &&
            a.activationEpoch != a.deactivationEpoch && a.existedIn(epoch)

    /**
     * Reward before commission: from the payout when the rate allows it, otherwise this account's share of the
     * validator's gross reward (the runtime's own formula; [validatorStake] is today's total, so it is an estimate).
     */
    fun gross(payout: EpochPayout, stakeLamports: ULong, validatorStake: ULong?, actual: Long?): Long? {
        val bps = payout.chargedBps ?: return null
        if (actual != null && actual > 0 && bps <= MAX_BPS_FOR_INVERSION) {
            return BigDecimal.valueOf(actual).multiply(BigDecimal(10_000))
                .divide(BigDecimal(10_000 - bps), 0, java.math.RoundingMode.HALF_UP).toLong()
        }
        if (validatorStake == null || validatorStake == 0uL || stakeLamports > validatorStake) return null
        return BigInteger.valueOf(payout.grossLamports).multiply(BigInteger(stakeLamports.toString()))
            .divide(BigInteger(validatorStake.toString())).toLong()
    }

    /**
     * Rewards of stake [a] in the closed [epochs] (newest first). [actual] maps an epoch to the lamports paid; a
     * missing key means the payout could not be read. Epochs in which the account was not active are left out.
     */
    fun forStake(
        a: StakeAccount,
        epochs: List<Long>,
        actual: Map<Long, Long>,
        commission: CommissionAssessment?,
        history: CommissionHistory?,
        validatorStake: ULong?,
    ): StakeRewards? {
        val active = epochs.filter { wasActive(a, it) }
        if (active.isEmpty()) return null
        val rows = active.map { e ->
            val payout = commission?.payouts?.firstOrNull { it.epoch == e }
            val paid = actual[e]
            val charged = payout?.chargedBps
            val shown = if (commission?.pattern != null) CommissionRule.snapshotEpoch(e)?.let { history?.lowestShown(it) } else null
            StakeEpochReward(
                epoch = e,
                actual = paid,
                chargedBps = charged,
                gross = payout?.let { gross(it, a.stakeLamports, validatorStake, paid) },
                referenceBps = shown?.takeIf { charged != null && charged - it > RATE_TOLERANCE_BPS },
            )
        }
        return StakeRewards(rows, atRisk(a, rows, commission))
    }

    private fun atRisk(a: StakeAccount, rows: List<StakeEpochReward>, c: CommissionAssessment?): RewardsAtRisk? {
        if (c == null || a.deactivationEpoch != U64_MAX) return null
        val gross = rows.firstNotNullOfOrNull { it.gross } ?: return null
        c.pattern?.let { p ->
            return RewardsAtRisk(applyRate(gross, p.highBps - p.lowBps), p.highBps, null).takeIf { it.lamportsPerEpoch > 0 }
        }
        val p = c.pending ?: return null
        return RewardsAtRisk(applyRate(gross, p.toBps - p.fromBps), p.toBps, p.fromEpoch).takeIf { it.lamportsPerEpoch > 0 }
    }
}
