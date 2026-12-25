package app.stakehealth.seeker.data

import app.stakehealth.seeker.core.Flag
import app.stakehealth.seeker.core.Health
import app.stakehealth.seeker.core.StakeAccount
import app.stakehealth.seeker.core.StakeEpochReward
import app.stakehealth.seeker.core.StakeRewards
import app.stakehealth.seeker.core.U64_MAX
import app.stakehealth.seeker.ui.ScoreBand
import app.stakehealth.seeker.ui.homeBand
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.math.BigDecimal

class PortfolioTest {
    private fun stake(sol: Long, score: Int?, rewards: List<Long?>? = null, vararg flags: Flag, vote: String = "V") = StakeEntry(
        StakeAccount("S$sol$score", vote, (sol * 1_000_000_000).toULong(), 1uL, U64_MAX), (sol * 1_000_000_000).toULong(), Health(score, flags.toList()), 500,
        rewards = rewards?.let { l -> StakeRewards(l.mapIndexed { i, x -> StakeEpochReward(100L - i, x, 500, null, null) }, null) },
    )

    /** Epochs of exactly one day. */
    private fun report(vararg s: StakeEntry, solUsd: String? = "100", slotMs: Long? = 200) = Report(
        "W", 101, 0, 432_000, 0, slotMs, ClusterStats(1, 0, 1, 1uL), solUsd?.let(::BigDecimal), true, s.toList(), emptyList(), emptyList(), emptyList(),
    )

    @Test fun scoreIsWeightedByStake() {
        assertEquals(91, Portfolio.score(report(stake(9, 100), stake(1, 10))))
        assertEquals(100, Portfolio.score(report(stake(1, 100), stake(50, null))))
        assertNull(Portfolio.score(report(stake(1, null))))
    }

    @Test fun headlineFollowsTheWorstFinding() {
        assertEquals(ScoreBand.GOOD, homeBand(91, emptyList()))
        assertEquals(ScoreBand.BAD, homeBand(91, listOf(Flag.Delinquent)))
        assertEquals(ScoreBand.FAIR, homeBand(91, listOf(Flag.LowCredits(80uL))))
        assertEquals(ScoreBand.BAD, homeBand(20, listOf(Flag.LowCredits(80uL))))
    }

    @Test fun anEpochWithAnUnreadAccountIsUnknown() {
        val r = report(stake(1, 100, listOf(10, 20)), stake(2, 100, listOf(5, null)))
        assertEquals(listOf(EpochTotal(99, null), EpochTotal(100, 15)), Portfolio.perEpoch(r))
        assertEquals(15L * 30 * 86_400_000 / 86_400_000, Portfolio.monthlyEstimate(r.copy(slotsInEpoch = 432_000))!!)
    }

    @Test fun estimatesNeedTheirInputs() {
        val paid = stake(100, 100, listOf(20_000_000L, 10_000_000L))
        // 0.015 SOL a day on 100 SOL.
        assertEquals(450_000_000L, Portfolio.monthlyEstimate(report(paid)))
        assertEquals(BigDecimal("0.054750"), Portfolio.yearlyRate(report(paid)))
        assertNull(Portfolio.monthlyEstimate(report(paid, slotMs = null)))
        assertNull(Portfolio.yearlyRate(report(stake(1, 100))))
        assertNull(Portfolio.valueUsd(report(paid, solUsd = null)))
    }

    @Test fun totalValueNeedsEveryPrice() {
        val r = report(stake(2, 100))
        assertEquals(BigDecimal("200.00"), Portfolio.valueUsd(r))
        val skr = SeekerHoldings(BigDecimal(10), null, null, false)
        assertNull(Portfolio.valueUsd(r.copy(seeker = skr)))
        assertEquals(BigDecimal("203.00"), Portfolio.valueUsd(r.copy(seeker = skr.copy(skrUsd = BigDecimal(3)))))
    }

    @Test fun aRiskIsListedOncePerValidator() {
        val r = report(stake(1, 0, null, Flag.Delinquent), stake(2, 0, null, Flag.Delinquent, Flag.Activating), stake(3, 80, null, Flag.Superminority))
        assertEquals(listOf(Risk("V", Flag.Delinquent)), Portfolio.risks(r))
    }
}
