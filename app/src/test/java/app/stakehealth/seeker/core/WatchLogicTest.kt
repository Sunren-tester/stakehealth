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
    /** Clock at [index] of [epoch], 400 ms slots. */
    private fun clock(index: Long, slotMs: Long? = 400) = EpochClock(epoch, index, SLOTS_PER_EPOCH, slot(epoch, index), slotMs)

    private fun old(bps: Int? = 0, delinquent: Boolean? = false, lastEpoch: Long? = epoch, pattern: CommissionPattern? = null) =
        ValidatorWatch(vote, bps, delinquent, lastEpoch, null, pattern)

    private fun obs(bps: Int? = 0, delinquent: Boolean? = false, payout: EpochPayout? = null) = Observation(vote, bps, delinquent, payout)

    private fun run(old: ValidatorWatch?, o: Observation, c: EpochClock): List<Alert> =
        WatchLogic.decide(wallet, old, WatchLogic.merge(old, o, c), c)

    // --- clock ---

    @Test fun hoursUntilTheEndOfAnEpoch() {
        // 132,000 slots left; a whole epoch is 432,000.
        assertEquals(15L, clock(300_000, 400).hoursUntilEndOf(epoch)) // 14.67 h
        assertEquals(8L, clock(300_000, 214).hoursUntilEndOf(epoch)) // 7.85 h
        assertEquals(34L, clock(300_000, 214).hoursUntilEndOf(epoch + 1)) // 7.85 + 25.68 h
        assertEquals(7L, clock(300_000, null).hoursUntilEndOf(epoch)) // 200 ms assumed
        assertEquals(0L, clock(300_000).hoursUntilEndOf(epoch - 1))
    }

    // --- baseline / unchanged ---

    @Test fun firstSightingIsBaselineOnly() {
        assertEquals(emptyList<Alert>(), run(null, obs(bps = 10_000, delinquent = true), clock(310_000)))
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

    @Test fun raiseSaysWhenItCountsAndHowLongToAct() {
        // Late in the epoch or not: rewards change from epoch + 2 on, unstaking in epoch + 1 is early enough.
        val a = run(old(bps = 500), obs(bps = 9_000), clock(300_000, 214)).single() as Alert.CommissionRaised
        assertEquals(listOf(500, 9_000), listOf(a.fromBps, a.toBps))
        assertEquals(epoch + 2, a.fromEpoch)
        assertEquals(epoch + 1, a.lastEpochToAct)
        assertEquals(34L, a.hoursToAct)
        assertTrue(a.exact)
        assertEquals("raise:$vote:$epoch:9000", a.key)
    }

    @Test fun raiseNoticedAfterAnEpochChangeIsNotDatedExactly() {
        val a = run(old(bps = 500, lastEpoch = epoch - 1), obs(bps = 600), clock(1_000)).single() as Alert.CommissionRaised
        assertEquals(epoch + 1, a.fromEpoch) // if it was made in the epoch of the last check
        assertFalse(a.exact)
        // After a long gap the new rate may already apply to the current epoch, never to a closed one.
        val b = run(old(bps = 500, lastEpoch = epoch - 9), obs(bps = 600), clock(1_000)).single() as Alert.CommissionRaised
        assertEquals(epoch, b.fromEpoch)
        assertEquals(0L, b.hoursToAct)
    }

    @Test fun dropsUnknownValuesAndKnownPatternsAreNotAlerts() {
        assertEquals(emptyList<Alert>(), run(old(bps = 1_000), obs(bps = 500), clock(300_000)))
        assertEquals(emptyList<Alert>(), run(old(bps = null), obs(bps = 500), clock(300_000)))
        assertEquals(emptyList<Alert>(), run(old(bps = 500), obs(bps = null), clock(300_000)))
        // Raises every epoch; the report shows it, a daily alert would not help.
        val p = CommissionPattern(listOf(1105, 1106, 1107), 10_000, 0, true)
        assertEquals(emptyList<Alert>(), run(old(bps = 0, pattern = p), obs(bps = 10_000), clock(300_000)))
    }

    // --- merge ---

    @Test fun mergeKeepsWhatWasNotRead() {
        val payout = EpochPayout(epoch - 1, 2_000_000, 100_000)
        val o = old(bps = 500).copy(payout = payout, lastEpoch = epoch - 1)
        val m = WatchLogic.merge(o, obs(bps = null, delinquent = null), clock(10))
        assertEquals(500, m.displayedBps)
        assertEquals(epoch - 1, m.lastEpoch) // the value was last seen then
        assertEquals(payout, m.payout)
        assertEquals(epoch, WatchLogic.merge(o, obs(bps = 700), clock(10)).lastEpoch)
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
        val r = Alert.CommissionRaised(wallet, vote, 0, 1_000, epoch, epoch + 2, true, 30)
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
