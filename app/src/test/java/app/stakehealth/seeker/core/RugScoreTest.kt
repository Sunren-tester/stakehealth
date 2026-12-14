package app.stakehealth.seeker.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class RugScoreTest {
    private fun change(slot: Long, pct: Int) = CommissionChange(slot, null, pct)
    private fun cycle(epoch: Long) = RugCycle(change(epoch * SLOTS_PER_EPOCH + 431_000, 100), change((epoch + 1) * SLOTS_PER_EPOCH + 10, 0))
    private fun report(verdict: RugVerdict, cycles: Int) = RugReport((0 until cycles).map { cycle(800L + it * 3) }, verdict)

    private val healthy = Health(100, emptyList())

    @Test fun systematicCapsAtTen() {
        val h = applyRug(Health(80, listOf(Flag.NoRewardLastEpoch)), report(RugVerdict.SYSTEMATIC, 4))
        assertEquals(RUG_SCORE_CAP, h.score)
        assertEquals(listOf(Flag.NoRewardLastEpoch, Flag.CommissionRug(4, RugVerdict.SYSTEMATIC)), h.flags)
    }

    @Test fun activeCapsAtTenEvenWithoutCompletedCycles() {
        val h = applyRug(healthy, report(RugVerdict.ACTIVE, 0))
        assertEquals(10, h.score)
        assertEquals(listOf(Flag.CommissionRug(0, RugVerdict.ACTIVE)), h.flags)
    }

    @Test fun capKeepsLowerScores() {
        assertEquals(0, applyRug(Health(0, listOf(Flag.Delinquent)), report(RugVerdict.SYSTEMATIC, 2)).score)
        assertEquals(7, applyRug(Health(7, emptyList()), report(RugVerdict.ACTIVE, 3)).score)
    }

    @Test fun warningSubtractsThirtyWithFloorZero() {
        val h = applyRug(healthy, report(RugVerdict.WARNING, 1))
        assertEquals(70, h.score)
        assertEquals(listOf(Flag.CommissionRug(1, RugVerdict.WARNING)), h.flags)
        assertEquals(0, applyRug(Health(20, emptyList()), report(RugVerdict.WARNING, 1)).score)
    }

    @Test fun noneOrUnknownLeavesHealthUnchanged() {
        assertSame(healthy, applyRug(healthy, report(RugVerdict.NONE, 0)))
        assertSame(healthy, applyRug(healthy, null))
    }

    @Test fun notEarningAccountsAreUnchanged() {
        val off = Health(null, listOf(Flag.Deactivated))
        assertSame(off, applyRug(off, report(RugVerdict.SYSTEMATIC, 5)))
    }
}
