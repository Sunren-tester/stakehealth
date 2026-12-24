package app.stakehealth.seeker.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RewardsTest {
    private val sol = 1_000_000_000L
    private val epochs = listOf(1122L, 1121L, 1120L, 1119L)
    private fun stake(lamports: Long = 100 * sol, from: Long = 900, to: ULong = U64_MAX) =
        StakeAccount("S", "V", lamports.toULong(), from.toULong(), to)

    private fun assessment(shown: Int, payouts: List<EpochPayout>, h: CommissionHistory? = null) =
        CommissionAnalyzer.assess(1123, shown, payouts, null, h)

    /** 1 SOL gross per epoch for a validator with 1,000 SOL. */
    private fun payouts(bps: Int) = epochs.map { EpochPayout(it, sol, sol / 10_000 * bps) }
    private val validatorStake = (1_000 * sol).toULong()

    private fun toggling(): CommissionHistory {
        val changes = (1112L..1122L).flatMap {
            listOf(CommissionChange(it * SLOTS_PER_EPOCH + 450, null, 0), CommissionChange(it * SLOTS_PER_EPOCH + 211_700, null, 10_000))
        }
        return CommissionHistory(changes, changes.first().slot, 10_000)
    }

    @Test fun normalValidatorHasNoLoss() {
        // Gross share 0.1 SOL, 5% commission: 0.095 SOL paid.
        val r = Rewards.forStake(stake(), epochs, epochs.associateWith { 95_000_000L }, assessment(500, payouts(500)), null, validatorStake)!!
        assertEquals(380_000_000L, r.actual)
        assertEquals(4, r.knownEpochs)
        assertNull(r.expected)
        assertNull(r.missed)
        assertNull(r.atRisk)
        assertEquals(100_000_000L, r.epochs.first().gross)
    }

    @Test fun hiddenRateGivesAnEstimateSeparateFromFacts() {
        val h = toggling()
        val a = assessment(10_000, payouts(10_000), h)
        val r = Rewards.forStake(stake(), epochs, epochs.associateWith { 0L }, a, h, validatorStake)!!
        assertEquals(0L, r.actual) // fact: nothing was paid
        assertEquals(4, r.missedEpochs)
        assertEquals(400_000_000L, r.expected) // estimate: share of 1 SOL gross at the shown 0%
        assertEquals(400_000_000L, r.missed)
        assertEquals(RewardsAtRisk(100_000_000L, 10_000, null), r.atRisk)
    }

    @Test fun openlyHighCommissionIsNotAMissedReward() {
        val r = Rewards.forStake(stake(), epochs, epochs.associateWith { 0L }, assessment(10_000, payouts(10_000)), null, validatorStake)!!
        assertEquals(0L, r.actual)
        assertNull(r.missed)
        assertNull(r.atRisk)
    }

    @Test fun pendingIncreaseIsAForecast() {
        val r = Rewards.forStake(stake(), epochs, epochs.associateWith { 100_000_000L }, assessment(9_000, payouts(0)), null, validatorStake)!!
        assertNull(r.missed)
        assertEquals(RewardsAtRisk(90_000_000L, 9_000, 1123), r.atRisk)
        // Already leaving: nothing at risk.
        assertNull(Rewards.forStake(stake(to = 1123uL), epochs, emptyMap(), assessment(9_000, payouts(0)), null, validatorStake)!!.atRisk)
    }

    @Test fun unreadPayoutsAreUnavailableNotZero() {
        val h = toggling()
        val r = Rewards.forStake(stake(), epochs, mapOf(1122L to 0L), assessment(10_000, payouts(10_000), h), h, validatorStake)!!
        assertEquals(1, r.knownEpochs)
        assertEquals(1, r.missedEpochs) // nothing is claimed for epochs that were not read
        assertNull(Rewards.forStake(stake(), epochs, emptyMap(), null, null, null)!!.actual)
    }

    @Test fun validatorThatEarnedNothingIsNotBlamedOnCommission() {
        val h = toggling()
        val none = epochs.map { EpochPayout(it, 0, 0) }
        val r = Rewards.forStake(stake(), epochs, epochs.associateWith { 0L }, assessment(10_000, none, h), h, validatorStake)!!
        assertEquals(0L, r.actual)
        assertNull(r.missed)
    }

    @Test fun onlyEpochsInWhichTheStakeWasActiveCount() {
        // Activated during 1120: earns from 1121 on.
        assertEquals(listOf(1122L, 1121L), Rewards.forStake(stake(from = 1120), epochs, emptyMap(), null, null, null)!!.epochs.map { it.epoch })
        assertNull(Rewards.forStake(stake(from = 1122), epochs, emptyMap(), null, null, null))
        // Still earns in the epoch it is deactivated in.
        assertTrue(Rewards.wasActive(stake(to = 1122uL), 1122))
        assertFalse(Rewards.wasActive(stake(to = 1121uL), 1122))
        assertFalse(Rewards.wasActive(stake(from = 1121, to = 1121uL), 1121))
        // Deactivated in its activation epoch: never active, even in that epoch.
        assertFalse(Rewards.wasActive(stake(from = 1122, to = 1122uL), 1122))
    }

    @Test fun shareNeedsAPlausibleValidatorStake() {
        val p = EpochPayout(1122, sol, sol)
        assertEquals(100_000_000L, Rewards.gross(p, (100 * sol).toULong(), validatorStake, 0))
        assertNull(Rewards.gross(p, (100 * sol).toULong(), null, 0))
        assertNull(Rewards.gross(p, (100 * sol).toULong(), 1uL, 0))
    }
}
