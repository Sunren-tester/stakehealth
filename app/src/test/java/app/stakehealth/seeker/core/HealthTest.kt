package app.stakehealth.seeker.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Mirrors the Rust tests in scanner/crates/stakehealth/src/lib.rs. */
class HealthTest {
    private fun v(vote: String, stake: Long, credits: Long) = Validator(
        vote = vote, commission = 5, delinquent = false,
        activatedStake = stake.toULong(), creditsLastEpoch = (credits * stake).toULong(),
    )

    private fun acct(voter: String) = StakeAccount(
        pubkey = "S", voter = voter, stakeLamports = 10_000_000_000uL,
        activationEpoch = 100uL, deactivationEpoch = U64_MAX,
        lastReward = LastReward(1_000_000uL, 5),
    )

    private val med = 1_000_000_000_000uL

    @Test fun superminorityIsTheSmallestTopSetAboveOneThird() {
        assertEquals(setOf("A"), superminority(listOf(v("A", 40, 0), v("B", 30, 0), v("C", 20, 0), v("D", 10, 0))))
        assertEquals(setOf("C"), superminority(listOf(v("A", 30, 0), v("B", 30, 0), v("C", 40, 0))))
        assertEquals(2, superminority(listOf(v("A", 25, 0), v("B", 25, 0), v("C", 25, 0), v("D", 25, 0))).size)
        // Ties broken by vote address, like the Rust sort.
        assertEquals(setOf("A", "B"), superminority(listOf(v("D", 25, 0), v("C", 25, 0), v("B", 25, 0), v("A", 25, 0))))
    }

    @Test fun superminorityHandlesU64StakesWithoutOverflow() {
        val big = Validator("A", 5, false, U64_MAX, 0uL)
        val s = superminority(listOf(big, Validator("B", 5, false, U64_MAX, 0uL), Validator("C", 5, false, U64_MAX, 0uL)))
        assertEquals(setOf("A", "B"), s)
    }

    @Test fun medianIgnoresDelinquentAndUnstaked() {
        val d = v("X", 50, 0).copy(delinquent = true)
        assertEquals(20_000_000_000uL, medianPerf(listOf(v("A", 1, 10), v("B", 1, 20), v("C", 1, 30), d, v("Z", 0, 0))))
        assertEquals(0uL, medianPerf(emptyList()))
    }

    @Test fun perfUsesWideMathAndSaturates() {
        assertEquals(U64_MAX, Validator("A", 0, false, 1uL, U64_MAX).perf())
        assertEquals(1_000_000_000uL, Validator("A", 0, false, U64_MAX, U64_MAX).perf())
        assertEquals(0uL, Validator("A", 0, false, 0uL, 5uL).perf())
    }

    @Test fun healthyAccountScores100() {
        assertEquals(Health(100, emptyList()), assess(acct("V"), v("V", 10, 1000), med, emptySet(), 200uL))
    }

    @Test fun rulesTable() {
        val sm = setOf("V")
        val cases = listOf(
            Triple(acct("V"), v("V", 10, 1000).copy(delinquent = true), emptySet<String>()) to 0,
            Triple(acct("V"), v("V", 10, 900), emptySet<String>()) to 90, // 90% -> -10
            Triple(acct("V"), v("V", 10, 100), emptySet<String>()) to 60, // capped at -40
            Triple(acct("V"), v("V", 10, 1000).copy(commission = 10), emptySet<String>()) to 70,
            Triple(acct("V"), v("V", 10, 1000).copy(commission = 100), emptySet<String>()) to 40, // raised from 5 and >= 50
            Triple(acct("V").copy(lastReward = null), v("V", 10, 1000), emptySet<String>()) to 80,
            Triple(acct("V"), v("V", 10, 1000), sm) to 90,
        )
        cases.forEachIndexed { i, (c, want) ->
            assertEquals("case $i", want, assess(c.first, c.second, med, c.third, 200uL).score)
        }
    }

    @Test fun flagsCarryDetails() {
        val h = assess(acct("V"), v("V", 10, 900).copy(commission = 100), med, setOf("V"), 200uL)
        assertEquals(
            listOf(Flag.LowCredits(90uL), Flag.CommissionRaised(5, 100), Flag.HighCommission(100), Flag.Superminority),
            h.flags,
        )
        assertEquals(20, h.score) // 100 - 10 - 30 - 30 - 10
    }

    @Test fun nonEarningAccountsHaveNoScore() {
        assertNull(assess(acct("V").copy(voter = null), null, 1uL, emptySet(), 200uL).score)
        assertEquals(
            listOf(Flag.Deactivated),
            assess(acct("V").copy(deactivationEpoch = 150uL), null, 1uL, emptySet(), 200uL).flags,
        )
    }

    @Test fun deactivatingAndActivatingFlags() {
        val h = assess(acct("V").copy(deactivationEpoch = 200uL, activationEpoch = 200uL), null, med, emptySet(), 200uL)
        assertEquals(Health(0, listOf(Flag.Deactivating, Flag.Activating, Flag.UnknownValidator)), h)
    }

    @Test fun zeroMedianSkipsCreditsRule() {
        assertEquals(100, assess(acct("V"), v("V", 10, 1), 0uL, emptySet(), 200uL).score)
    }

    @Test fun zeroRewardCountsAsNoReward() {
        val a = acct("V").copy(lastReward = LastReward(0uL, 5))
        assertEquals(listOf(Flag.NoRewardLastEpoch), assess(a, v("V", 10, 1000), med, emptySet(), 200uL).flags)
    }

    @Test fun freshStakeIsNotPunishedForMissingReward() {
        val a = acct("V").copy(activationEpoch = 199uL, lastReward = null)
        assertEquals(100, assess(a, v("V", 10, 1000), med, emptySet(), 200uL).score)
    }

    @Test fun unknownRewardsDoNotFireNoRewardRule() {
        val a = acct("V").copy(lastReward = null)
        assertEquals(listOf(Flag.NoRewardLastEpoch), assess(a, v("V", 10, 1000), med, emptySet(), 200uL).flags)
        assertEquals(Health(100, emptyList()), assess(a, v("V", 10, 1000), med, emptySet(), 200uL, rewardsKnown = false))
    }
}
