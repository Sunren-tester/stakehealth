package app.stakehealth.seeker.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WatchLogicTest {
    private val vote = "5AC692spnjbegP7ttCXJEzUe8S81sLYsqJd8Ae6Zv1xU"
    private val wallet = "DFqMwGUwalletwalletwalletwalletwalletwallet1"
    private val epoch = 1108L

    private fun slot(e: Long, index: Long) = e * SLOTS_PER_EPOCH + index
    private fun change(e: Long, index: Long, pct: Int, sig: String = "s$e-$index") = CommissionChange(slot(e, index), null, pct, sig)

    /** Clock at [index] of [epoch], 400 ms slots. */
    private fun clock(index: Long, slotMs: Long? = 400) = EpochClock(epoch, index, SLOTS_PER_EPOCH, slot(epoch, index), slotMs)

    private fun old(
        commission: Int? = 0,
        delinquent: Boolean? = false,
        changes: List<CommissionChange> = emptyList(),
        verdict: RugVerdict? = RugVerdict.NONE,
    ) = ValidatorWatch(vote, commission, delinquent, "W", "last", slot(epoch, 1_000), changes, null, verdict)

    private fun obs(
        commission: Int? = 0,
        delinquent: Boolean? = false,
        newChanges: List<CommissionChange> = emptyList(),
        historyRead: Boolean = true,
        lastSlot: Long = slot(epoch, 2_000),
    ) = Observation(vote, commission, delinquent, "W", newChanges, historyRead, "new", lastSlot)

    private fun run(old: ValidatorWatch?, o: Observation, c: EpochClock): List<Alert> =
        WatchLogic.decide(wallet, old, WatchLogic.merge(old, o, c), o, c)

    // --- clock ---

    @Test fun clockHoursLeftUsesMeasuredSlotTimeOrDefault() {
        // 432,000 - 300,000 = 132,000 slots.
        assertEquals(15L, clock(300_000, 400).hoursLeft) // 14.67 h
        assertEquals(8L, clock(300_000, 214).hoursLeft) // 7.85 h
        assertEquals(15L, clock(300_000, null).hoursLeft)
        assertEquals(0L, clock(SLOTS_PER_EPOCH).hoursLeft)
    }

    @Test fun secondHalfIsOnlyForTheCurrentEpoch() {
        val c = clock(300_000)
        assertTrue(c.isSecondHalfOfCurrentEpoch(slot(epoch, 216_000)))
        assertFalse(c.isSecondHalfOfCurrentEpoch(slot(epoch, 215_999)))
        assertFalse(c.isSecondHalfOfCurrentEpoch(slot(epoch - 1, 400_000)))
    }

    // --- baseline / unchanged ---

    @Test fun firstSightingIsBaselineOnly() {
        val o = obs(commission = 100, delinquent = true, newChanges = listOf(change(epoch, 300_000, 100)))
        assertEquals(emptyList<Alert>(), run(null, o, clock(310_000)))
    }

    @Test fun nothingChangedNoAlerts() {
        assertEquals(emptyList<Alert>(), run(old(), obs(), clock(310_000)))
    }

    // --- delinquency ---

    @Test fun becomingDelinquentAlertsOnce() {
        val a = run(old(), obs(delinquent = true), clock(10_000))
        assertEquals(listOf<Alert>(Alert.Delinquent(wallet, vote, epoch)), a)
        // Still delinquent: no new alert from the transition logic.
        assertEquals(emptyList<Alert>(), run(old(delinquent = true), obs(delinquent = true), clock(20_000)))
        // Unknown before (validator was unlisted): no transition known, no alert.
        assertEquals(emptyList<Alert>(), run(old(delinquent = null), obs(delinquent = true), clock(20_000)))
    }

    // --- commission raises ---

    @Test fun raiseFromVoteAccountsEarlyInEpochIsPlain() {
        val a = run(old(commission = 5, verdict = null), obs(commission = 7, historyRead = false), clock(50_000)).single()
        a as Alert.CommissionRaised
        assertEquals(5, a.from)
        assertEquals(7, a.to)
        assertFalse(a.lateInEpoch)
    }

    @Test fun raiseFromVoteAccountsLateInEpochIsCalledOut() {
        val a = run(old(commission = 5, verdict = null), obs(commission = 10, historyRead = false), clock(300_000)).single()
        a as Alert.CommissionRaised
        assertTrue(a.lateInEpoch)
        assertEquals(15L, a.hoursLeft)
    }

    @Test fun commissionDropIsNotAnAlert() {
        assertEquals(emptyList<Alert>(), run(old(commission = 10), obs(commission = 5), clock(300_000)))
    }

    @Test fun raiseInPreviousEpochTransactionIsNotLate() {
        // Seen this epoch, but the change happened late in the previous epoch and was not lowered.
        val prevChange = change(epoch - 1, 420_000, 8)
        val a = run(old(commission = 5), obs(commission = 8, newChanges = listOf(prevChange)), clock(1_000))
        val r = a.single() as Alert.CommissionRaised
        assertEquals(5, r.from)
        assertEquals(8, r.to)
        assertFalse(r.lateInEpoch)
    }

    // --- rug ACTIVE ---

    @Test fun lateRaiseThisEpochBecomesActiveRugAndSupersedesRaise() {
        val history = listOf(change(epoch - 2, 211_700, 100), change(epoch - 1, 300, 0), change(epoch - 1, 211_700, 100), change(epoch, 200, 0))
        val o = old(commission = 0, changes = history, verdict = RugVerdict.SYSTEMATIC)
        val a = run(o, obs(commission = 100, newChanges = listOf(change(epoch, 211_700 + 10_000, 100))), clock(222_000)).single()
        a as Alert.RugActive
        assertEquals(100, a.percent)
        assertEquals(2, a.previousCycles)
        assertTrue(a.lateInEpoch)
        assertEquals("rug:$vote:$epoch", a.key)
    }

    @Test fun firstEverChangeUsesKnownCommissionAsInitial() {
        // No stored history: the previous commission (0) makes the new 100 a raise -> ACTIVE.
        val merged = WatchLogic.merge(old(commission = 0), obs(commission = 100, newChanges = listOf(change(epoch, 100_000, 100))), clock(110_000))
        assertEquals(0, merged.initialPercent)
        assertEquals(RugVerdict.ACTIVE, merged.verdict)
    }

    @Test fun alreadyActiveDoesNotRealert() {
        val h = listOf(change(epoch, 100_000, 100))
        val o = ValidatorWatch(vote, 100, false, "W", "x", slot(epoch, 100_000), h, 0, RugVerdict.ACTIVE)
        assertEquals(emptyList<Alert>(), run(o, obs(commission = 100), clock(120_000)))
    }

    // --- merge ---

    @Test fun unreadHistoryKeepsCursorAndChanges() {
        val h = listOf(change(epoch, 5, 0))
        val o = old(changes = h)
        val m = WatchLogic.merge(o, obs(commission = 3, historyRead = false, lastSlot = slot(epoch, 9_999)), clock(10_000))
        assertEquals(h, m.changes)
        assertEquals(o.lastSeenSlot, m.lastSeenSlot)
        assertEquals("last", m.lastSignature)
        assertEquals(3, m.commission)
    }

    @Test fun mergeCapsHistoryAndRemembersDroppedValue() {
        val many = (0 until WATCH_HISTORY_CAP).map { change(epoch - 1, it * 100L, it % 2) }
        val m = WatchLogic.merge(old(changes = many), obs(newChanges = listOf(change(epoch, 1, 7), change(epoch, 2, 8))), clock(10))
        assertEquals(WATCH_HISTORY_CAP, m.changes.size)
        assertEquals(8, m.changes.last().newPercent)
        assertEquals(many[1].newPercent, m.initialPercent)
        assertEquals(slot(epoch, 2_000), m.lastSeenSlot)
        assertEquals("new", m.lastSignature)
    }

    @Test fun mergeDoesNotDuplicateChanges() {
        val c = change(epoch, 5, 9)
        val m = WatchLogic.merge(old(changes = listOf(c)), obs(newChanges = listOf(c)), clock(10))
        assertEquals(listOf(c), m.changes)
    }

    // --- step / dedupe / state ---

    @Test fun stepDropsValidatorsNoLongerObserved() {
        val e = WatchEntry(wallet, WatchKind.WALLET, mapOf(vote to old(), "Other" to old().copy(vote = "Other")))
        val (next, alerts) = WatchLogic.step(e, listOf(obs(delinquent = true)), clock(10))
        assertEquals(setOf(vote), next.validators.keys)
        assertEquals(1, alerts.size)
    }

    @Test fun dedupeDropsSeenAndRepeatedKeys() {
        val d = Alert.Delinquent(wallet, vote, epoch)
        val dOtherWallet = Alert.Delinquent("Wallet2", vote, epoch)
        val r = Alert.CommissionRaised(wallet, vote, 0, 10, epoch, false, 3)
        val (fresh, seen) = WatchLogic.dedupe(listOf(d, dOtherWallet, r), listOf(r.key))
        assertEquals(listOf<Alert>(d), fresh)
        assertEquals(listOf(r.key, d.key), seen)
        // Next epoch the same validator going delinquent again is a new event.
        assertEquals(1, WatchLogic.dedupe(listOf(d.copy(epoch = epoch + 1)), seen).first.size)
    }

    @Test fun dedupeCapsSeenList() {
        val alerts = (0 until SEEN_ALERTS_CAP + 10).map { Alert.Delinquent(wallet, vote, it.toLong()) }
        val (_, seen) = WatchLogic.dedupe(alerts, emptyList())
        assertEquals(SEEN_ALERTS_CAP, seen.size)
        assertEquals(alerts.last().key, seen.last())
    }

    @Test fun addRespectsLimitAndDuplicates() {
        var s = WatchState()
        repeat(MAX_WATCHED) { i -> s = WatchLogic.add(s, WatchEntry("A$i", WatchKind.WALLET))!! }
        assertNull(WatchLogic.add(s, WatchEntry("A9", WatchKind.WALLET)))
        assertEquals(s, WatchLogic.add(s, WatchEntry("A0", WatchKind.WALLET)))
        assertEquals(MAX_WATCHED - 1, WatchLogic.remove(s, "A0").entries.size)
    }

    @Test fun applyRunKeepsUserChangesMadeDuringTheRun() {
        val a = WatchEntry("A", WatchKind.WALLET)
        val b = WatchEntry("B", WatchKind.VALIDATOR)
        val c = WatchEntry("C", WatchKind.WALLET)
        val result = WatchState(
            listOf(a.copy(streak = Streak(3, epoch)), b.copy(validators = mapOf(vote to old()))),
            listOf("k1"),
        )
        // Meanwhile the user removed B and added C.
        val current = WatchState(listOf(a, c), listOf("k0"))
        val merged = WatchLogic.applyRun(current, result)
        assertEquals(listOf("A", "C"), merged.addresses)
        assertEquals(Streak(3, epoch), merged.entry("A")!!.streak)
        assertEquals(c, merged.entry("C"))
        assertEquals(listOf("k0", "k1"), merged.seenAlerts)
    }
}
