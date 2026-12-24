package app.stakehealth.seeker.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneOffset
import java.time.ZonedDateTime

class AlertPolicyTest {
    private val utc = ZoneOffset.UTC
    private fun at(day: Int, hour: Int) = ZonedDateTime.of(2026, 12, day, hour, 0, 0, 0, utc).toInstant().toEpochMilli()
    private val noon = at(20, 12)

    private fun raise(from: Int, to: Int, epoch: Long = 1123, hours: Long = 40) =
        Alert.CommissionRaised("A", "V", from, to, epoch, epoch + 2, exact = true, hoursToAct = hours)
    private val offline = Alert.Delinquent("A", "V", 1123)
    private fun state(s: AlertSettings = AlertSettings()) = WatchState(listOf(WatchEntry("A", WatchKind.VALIDATOR)), settings = s)
    private fun WatchState.deliveries() = alerts.map { it.delivery }

    @Test fun anAlertStaysDueUntilItWasPosted() {
        val s = AlertPolicy.record(state(), listOf(offline), noon)
        assertEquals(1, AlertPolicy.due(s, noon, utc).size)
        // Notifications were off: still due an hour later.
        assertEquals(1, AlertPolicy.due(s, noon + 3_600_000, utc).size)
        val posted = AlertPolicy.markPosted(s, offline.key)
        assertEquals(emptyList<AlertRecord>(), AlertPolicy.due(posted, noon, utc))
        // Found again: neither stored nor posted twice.
        assertEquals(posted, AlertPolicy.record(posted, listOf(offline), noon + 1))
    }

    @Test fun oldAlertsAreNoLongerPosted() {
        val s = AlertPolicy.record(state(), listOf(offline), noon)
        val late = noon + ALERT_MAX_AGE_MS + 1
        assertEquals(emptyList<AlertRecord>(), AlertPolicy.due(s, late, utc))
        assertEquals(listOf(Delivery.EXPIRED), AlertPolicy.expire(s, late).deliveries())
        assertEquals(s, AlertPolicy.expire(s, noon + 1))
    }

    @Test fun addressesNoLongerWatchedAreIgnored() {
        assertEquals(WatchState(), AlertPolicy.record(WatchState(), listOf(offline), noon))
        val s = AlertPolicy.record(state(), listOf(offline), noon)
        assertEquals(emptyList<AlertRecord>(), AlertPolicy.due(WatchLogic.remove(s, "A"), noon, utc))
    }

    @Test fun smallRaisesAreListedAndAddUp() {
        var s = AlertPolicy.record(state(AlertSettings(minRaiseBps = 500)), listOf(raise(0, 200, 1120)), noon)
        s = AlertPolicy.record(s, listOf(raise(200, 400, 1121)), noon)
        assertEquals(emptyList<AlertRecord>(), AlertPolicy.due(s, noon, utc))
        s = AlertPolicy.record(s, listOf(raise(400, 500, 1122)), noon)
        assertEquals(listOf(Delivery.MUTED, Delivery.MUTED, Delivery.PENDING), s.deliveries())
        // Counting starts again after a posted alert.
        s = AlertPolicy.record(s, listOf(raise(500, 600, 1123)), noon)
        assertEquals(Delivery.MUTED, s.deliveries().last())
    }

    @Test fun offlineAlertsCanBeTurnedOff() {
        assertEquals(listOf(Delivery.MUTED), AlertPolicy.record(state(AlertSettings(offline = false)), listOf(offline), noon).deliveries())
    }

    @Test fun quietHoursAcrossMidnight() {
        val q = AlertSettings(quietFrom = 22, quietTo = 8)
        assertNull(AlertPolicy.quietEndMs(q, at(20, 21), utc))
        assertEquals(at(21, 8), AlertPolicy.quietEndMs(q, at(20, 22), utc))
        assertEquals(at(21, 8), AlertPolicy.quietEndMs(q, at(21, 7), utc))
        assertNull(AlertPolicy.quietEndMs(q, at(21, 8), utc))
        assertEquals(at(20, 15), AlertPolicy.quietEndMs(AlertSettings(quietFrom = 13, quietTo = 15), at(20, 14), utc))
        assertNull(AlertPolicy.quietEndMs(AlertSettings(quietFrom = 8, quietTo = 8), noon, utc))
    }

    @Test fun quietHoursHoldAlertsBackExceptWhenTimeWouldRunOut() {
        val night = at(20, 23)
        val s = AlertPolicy.record(state(AlertSettings(quietFrom = 22, quietTo = 8)), listOf(offline, raise(0, 1_000), raise(0, 2_000, hours = 5)), night)
        assertEquals(listOf("raise:V:1123:2000"), AlertPolicy.due(s, night, utc).map { it.alert.key })
        assertEquals(3, AlertPolicy.due(s, at(21, 8), utc).size)
    }

    @Test fun timeLeftShrinks() {
        assertEquals(37L, (raise(0, 1_000).after(3 * 3_600_000L) as Alert.CommissionRaised).hoursToAct)
        assertEquals(0L, (raise(0, 1_000, hours = 2).after(9 * 3_600_000L) as Alert.CommissionRaised).hoursToAct)
        assertEquals(offline, offline.after(1))
    }

    @Test fun historyIsLimitedAndABackgroundRunKeepsIt() {
        var s = state(AlertSettings(minRaiseBps = 100))
        repeat(60) { s = AlertPolicy.record(s, listOf(raise(0, 1_000, 1_000L + it)), noon) }
        assertEquals(ALERT_HISTORY_CAP, s.alerts.size)
        val run = WatchLogic.applyRun(s, WatchState(s.entries, listOf("k")))
        assertEquals(s.alerts to s.settings, run.alerts to run.settings)
        assertTrue("k" in run.seenAlerts)
    }
}
