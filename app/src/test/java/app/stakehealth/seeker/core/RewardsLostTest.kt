package app.stakehealth.seeker.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test
import java.math.BigDecimal

class RewardsLostTest {
    private fun sol(n: Long) = BigDecimal(n).movePointRight(9)

    // 4% to stakers, 400M of 600M SOL staked (2/3) -> 6% a year; 432,000 slots × 400 ms = 2 days.
    private val model = RewardModel(BigDecimal("0.04"), sol(400_000_000), sol(600_000_000), 432_000, 400)

    @Test fun modelParts() {
        assertEquals(0, BigDecimal("0.6666666666666666666666666666666667").compareTo(model.stakedFraction))
        // 172,800,000 ms / 31,557,600,000 ms
        assertEquals("0.005475702", model.epochYears.setScale(9, java.math.RoundingMode.HALF_UP).toPlainString())
        assertEquals("0.0003285421", model.perEpochYield.setScale(10, java.math.RoundingMode.HALF_UP).toPlainString())
    }

    @Test fun table() {
        data class Case(val stakeSol: Long, val epochs: Int, val usdPrice: String?, val sol: String?, val usd: String?)
        listOf(
            // 100 SOL × 6% × 2/365.25 × 3 = 0.0985626283… SOL; × $150 = $14.78
            Case(100, 3, "150", "0.098563", "14.78"),
            Case(100, 1, "150", "0.032854", "4.93"),
            Case(1, 2, null, "0.000657", null),
            Case(100, 0, "150", null, null), // nothing lost
            Case(0, 3, "150", null, null), // no stake
        ).forEach { c ->
            val r = RewardsLost.estimate((c.stakeSol * 1_000_000_000L).toULong(), c.epochs, model, c.usdPrice?.let(::BigDecimal))
            assertEquals("$c", c.sol, r?.sol?.toPlainString())
            assertEquals("$c", c.usd, r?.usd?.toPlainString())
            if (r != null) assertEquals(c.epochs, r.epochs)
        }
    }

    @Test fun unusableModelGivesNoEstimate() {
        assertNull(RewardsLost.estimate(1_000_000_000uL, 1, null, BigDecimal.ONE))
        val bad = model.copy(totalActivatedStake = sol(700_000_000)) // more staked than supply
        assertFalse(bad.valid)
        assertNull(RewardsLost.estimate(1_000_000_000uL, 1, bad, BigDecimal.ONE))
        assertNull(RewardsLost.estimate(1_000_000_000uL, 1, model.copy(validatorRate = BigDecimal.ZERO), BigDecimal.ONE))
    }

    @Test fun epochsLost() {
        val cycle = RugCycle(CommissionChange(1, null, 100, null), CommissionChange(2, null, 0, null))
        val sys = RugReport(listOf(cycle, cycle, cycle), RugVerdict.SYSTEMATIC)
        assertEquals(3, RewardsLost.epochsLost(Health(10, emptyList()), sys))
        assertEquals(1, RewardsLost.epochsLost(Health(60, listOf(Flag.NoRewardLastEpoch)), null))
        assertEquals(1, RewardsLost.epochsLost(Health(60, listOf(Flag.NoRewardLastEpoch)), RugReport(emptyList(), RugVerdict.NONE)))
        assertEquals(0, RewardsLost.epochsLost(Health(100, emptyList()), RugReport(emptyList(), RugVerdict.NONE)))
        // Not earning anyway (undelegated / deactivated): nothing attributed.
        assertEquals(0, RewardsLost.epochsLost(Health(null, emptyList()), sys))
        // ACTIVE with no completed cycle: not lost yet.
        assertEquals(0, RewardsLost.epochsLost(Health(10, emptyList()), RugReport(emptyList(), RugVerdict.ACTIVE)))
    }
}
