package app.stakehealth.seeker.core

import java.math.BigDecimal
import java.math.MathContext
import java.math.RoundingMode

/**
 * Network inputs for the per-epoch staking reward estimate. All money math in [BigDecimal].
 *
 * @param validatorRate annual inflation paid to stakers (`getInflationRate().validator`, e.g. 0.0395).
 * @param totalActivatedStake sum of `activatedStake` over all vote accounts (lamports).
 * @param totalSupply `getSupply().value.total` (lamports).
 */
data class RewardModel(
    val validatorRate: BigDecimal,
    val totalActivatedStake: BigDecimal,
    val totalSupply: BigDecimal,
    val slotsInEpoch: Long,
    val slotTimeMs: Long,
) {
    /** Fraction of supply that is staked. */
    val stakedFraction: BigDecimal get() = totalActivatedStake.divide(totalSupply, MC)

    /** Epoch length in years (365.25-day years). */
    val epochYears: BigDecimal
        get() = BigDecimal.valueOf(slotsInEpoch).multiply(BigDecimal.valueOf(slotTimeMs))
            .divide(MS_PER_YEAR, MC)

    /** Staking yield per epoch at 0% commission: rate ÷ staked fraction × epoch years. */
    val perEpochYield: BigDecimal get() = validatorRate.divide(stakedFraction, MC).multiply(epochYears, MC)

    val valid: Boolean
        get() = validatorRate.signum() > 0 && totalActivatedStake.signum() > 0 && totalSupply.signum() > 0 &&
            totalActivatedStake <= totalSupply && slotsInEpoch > 0 && slotTimeMs > 0

    companion object {
        val MC: MathContext = MathContext.DECIMAL128
        val MS_PER_YEAR: BigDecimal = BigDecimal("31557600000") // 365.25 × 86 400 × 1000
    }
}

/** Estimated rewards lost by one stake account: [sol] over [epochs] epochs, [usd] at the CoinGecko price. */
data class LostRewards(val sol: BigDecimal, val usd: BigDecimal?, val epochs: Int)

object RewardsLost {
    /** Estimated reward of [stakeLamports] for one epoch, in SOL. */
    fun perEpochSol(stakeLamports: ULong, model: RewardModel): BigDecimal =
        BigDecimal(stakeLamports.toString()).movePointLeft(9).multiply(model.perEpochYield, RewardModel.MC)

    /**
     * Rewards lost by a stake account: per-epoch estimate × number of epochs lost. Epochs lost = the rug cycles
     * of the validator (WARNING/SYSTEMATIC/ACTIVE), or 1 when no rug is known but no reward was paid last epoch.
     * Null when nothing was lost or the model is unusable. Rounded to 6 decimals (SOL) and 2 (USD).
     */
    fun estimate(stakeLamports: ULong, epochsLost: Int, model: RewardModel?, solUsd: BigDecimal?): LostRewards? {
        if (model == null || !model.valid || epochsLost <= 0 || stakeLamports == 0uL) return null
        val sol = perEpochSol(stakeLamports, model).multiply(BigDecimal(epochsLost))
        return LostRewards(
            sol = sol.setScale(6, RoundingMode.HALF_UP),
            usd = solUsd?.let { sol.multiply(it).setScale(2, RoundingMode.HALF_UP) },
            epochs = epochsLost,
        )
    }

    /** Epochs whose rewards were lost for an account with [health] at a validator with [rug]. */
    fun epochsLost(health: Health, rug: RugReport?): Int {
        if (health.score == null) return 0 // not earning anyway (undelegated / deactivated)
        val cycles = rug?.takeIf { it.verdict != RugVerdict.NONE }?.cycleCount ?: 0
        if (cycles > 0) return cycles
        return if (health.flags.any { it == Flag.NoRewardLastEpoch }) 1 else 0
    }
}
