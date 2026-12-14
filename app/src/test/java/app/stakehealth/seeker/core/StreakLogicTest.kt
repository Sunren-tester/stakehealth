package app.stakehealth.seeker.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StreakLogicTest {
    @Test fun healthyNeedsEveryEarningAccountAt80() {
        assertTrue(StreakLogic.isHealthy(listOf(80, 100)))
        assertTrue(StreakLogic.isHealthy(listOf(95, null))) // not-earning accounts are ignored
        assertFalse(StreakLogic.isHealthy(listOf(100, 79)))
        assertFalse(StreakLogic.isHealthy(listOf(null)))
        assertFalse(StreakLogic.isHealthy(emptyList()))
    }

    @Test fun incrementsOncePerNewEpoch() {
        var s = Streak()
        s = StreakLogic.update(s, 100, true)
        assertEquals(Streak(1, 100), s)
        s = StreakLogic.update(s, 100, true) // same epoch, app reopened
        assertEquals(Streak(1, 100), s)
        s = StreakLogic.update(s, 101, true)
        assertEquals(Streak(2, 101), s)
        s = StreakLogic.update(s, 104, true) // epochs without a check still continue the streak
        assertEquals(Streak(3, 104), s)
    }

    @Test fun unhealthyResetsAndThatEpochIsNotCreditedLater() {
        var s = Streak(5, 100)
        s = StreakLogic.update(s, 100, false)
        assertEquals(Streak(0, 100), s)
        s = StreakLogic.update(s, 100, true)
        assertEquals(Streak(0, 100), s)
        s = StreakLogic.update(s, 101, true)
        assertEquals(Streak(1, 101), s)
    }

    @Test fun staleEpochIsIgnored() {
        val s = Streak(3, 100)
        assertEquals(s, StreakLogic.update(s, 99, false))
        assertEquals(s, StreakLogic.update(s, 99, true))
    }
}
