package app.stakehealth.seeker.data

import app.stakehealth.seeker.core.Flag
import java.math.BigDecimal
import java.math.BigInteger
import java.math.RoundingMode

private const val DAY_MS = 86_400_000L

/** Rewards of all stake accounts in one closed epoch; [actual] is null when some of them could not be read. */
data class EpochTotal(val epoch: Long, val actual: Long?)

/** Something about one validator the user should look at. */
data class Risk(val vote: String?, val flag: Flag)

/** Totals over a wallet report, for Home and Rewards. Unknown parts give null, never zero. */
object Portfolio {
    fun staked(r: Report): ULong = r.stakeAccounts.fold(0uL) { s, e -> s + e.lamports }

    /** Average of the account scores weighted by stake; accounts that do not earn are left out. */
    fun score(r: Report): Int? {
        val scored = r.stakeAccounts.filter { it.health.score != null && it.account.stakeLamports > 0uL }
        if (scored.isEmpty()) return null
        fun big(v: ULong) = BigInteger(v.toString())
        val total = scored.fold(BigInteger.ZERO) { s, e -> s + big(e.account.stakeLamports) }
        val sum = scored.fold(BigInteger.ZERO) { s, e -> s + big(e.account.stakeLamports) * e.health.score!!.toBigInteger() }
        return BigDecimal(sum).divide(BigDecimal(total), 0, RoundingMode.HALF_UP).toInt()
    }

    /** Flags that need attention, each once per validator, the worst accounts first. */
    fun risks(r: Report): List<Risk> = r.stakeAccounts.sortedBy { it.health.score ?: Int.MAX_VALUE }
        .flatMap { s -> s.health.flags.filter(::isRisk).map { Risk(s.account.voter, it) } }.distinct()

    private fun isRisk(f: Flag): Boolean = when (f) {
        Flag.Delinquent, Flag.UnknownValidator, Flag.NoRewardLastEpoch -> true
        is Flag.LowCredits, is Flag.HighCommission, is Flag.CommissionIncrease, is Flag.CommissionPattern -> true
        else -> false
    }

    /** Closed epochs in which at least one account was active, oldest first. */
    fun perEpoch(r: Report): List<EpochTotal> = r.stakeAccounts.flatMap { it.rewards?.epochs.orEmpty() }.groupBy { it.epoch }.toSortedMap()
        .map { (e, rows) -> EpochTotal(e, if (rows.any { it.actual == null }) null else rows.sumOf { it.actual!! }) }

    private fun average(r: Report): BigDecimal? =
        perEpoch(r).mapNotNull { it.actual }.takeIf { it.isNotEmpty() }?.let { BigDecimal(it.sum()).divide(BigDecimal(it.size), 3, RoundingMode.HALF_UP) }

    private fun epochMs(r: Report): Long? = r.slotTimeMs?.takeIf { it > 0 }?.let { it * r.slotsInEpoch }

    /** Estimate: 30 days at the average of the epochs read and today's epoch length. */
    fun monthlyEstimate(r: Report): Long? {
        val ms = epochMs(r) ?: return null
        return average(r)?.multiply(BigDecimal(30 * DAY_MS))?.divide(BigDecimal(ms), 0, RoundingMode.HALF_UP)?.toLong()
    }

    /** Estimate: simple yearly rate on the stake that earned, without compounding and without MEV; a fraction. */
    fun yearlyRate(r: Report): BigDecimal? {
        val ms = epochMs(r) ?: return null
        val stake = r.stakeAccounts.filter { it.rewards != null }.fold(BigDecimal.ZERO) { s, e -> s + BigDecimal(e.account.stakeLamports.toString()) }
        if (stake.signum() == 0) return null
        return average(r)?.multiply(BigDecimal(365 * DAY_MS))?.divide(BigDecimal(ms).multiply(stake), 6, RoundingMode.HALF_UP)
    }

    fun missed(r: Report): Long? = r.stakeAccounts.mapNotNull { it.rewards?.missed }.takeIf { it.isNotEmpty() }?.sum()

    fun atRiskPerEpoch(r: Report): Long? = r.stakeAccounts.mapNotNull { it.rewards?.atRisk?.lamportsPerEpoch }.takeIf { it.isNotEmpty() }?.sum()

    /** Stake, liquid staking tokens and SKR in USD; null when any of their prices is missing. */
    fun valueUsd(r: Report): BigDecimal? {
        var sum = BigDecimal(staked(r).toString()).movePointLeft(9).multiply(r.solUsd ?: return null)
        r.lsts.forEach { sum += it.valueUsd ?: return null }
        r.seeker?.takeIf { it.skr.signum() > 0 }?.let { sum += it.skrUsd ?: return null }
        return sum.setScale(2, RoundingMode.HALF_UP)
    }
}
