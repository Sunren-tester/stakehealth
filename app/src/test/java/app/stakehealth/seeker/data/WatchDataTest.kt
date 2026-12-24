package app.stakehealth.seeker.data

import app.stakehealth.seeker.core.Alert
import app.stakehealth.seeker.core.AlertRecord
import app.stakehealth.seeker.core.AlertSettings
import app.stakehealth.seeker.core.CheckStatus
import app.stakehealth.seeker.core.Delivery
import app.stakehealth.seeker.core.CommissionHistory
import app.stakehealth.seeker.core.CommissionPattern
import app.stakehealth.seeker.core.EpochPayout
import app.stakehealth.seeker.core.Health
import app.stakehealth.seeker.core.StakeAccount
import app.stakehealth.seeker.core.Streak
import app.stakehealth.seeker.core.U64_MAX
import app.stakehealth.seeker.core.ValidatorWatch
import app.stakehealth.seeker.core.WatchEntry
import app.stakehealth.seeker.core.WatchKind
import app.stakehealth.seeker.core.WatchState
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.math.BigDecimal

class WatchDataTest {

    // --- codec ---

    @Test fun codecRoundTrips() {
        val s = WatchState(
            entries = listOf(
                WatchEntry(
                    "Wallet1", WatchKind.WALLET,
                    mapOf(
                        "V1" to ValidatorWatch(
                            "V1", 550, false, 1108, EpochPayout(1107, 5_000_000, 275_000), CommissionPattern(listOf(1105, 1106, 1107), 10_000, 0, true),
                        ),
                        "V2" to ValidatorWatch("V2", null, null),
                    ),
                    Streak(4, 1108),
                ),
                WatchEntry("Vote1", WatchKind.VALIDATOR),
            ),
            seenAlerts = listOf("rug:V1:1108", "delinquent:V2:1107"),
        )
        assertEquals(s, WatchCodec.decode(WatchCodec.encode(s)))
    }

    @Test fun alertsSettingsAndCheckTimesSurvive() {
        val s = WatchState(
            alerts = listOf(
                AlertRecord(Alert.Delinquent("A", "V", 1123), 5, Delivery.POSTED),
                AlertRecord(Alert.CommissionRaised("A", "V", 0, 599, 1123, 1125, false, 12), 6),
            ),
            settings = AlertSettings(500, offline = false, quietFrom = 22, quietTo = 8),
            check = CheckStatus(lastTryMs = 9, lastOkMs = 7),
        )
        assertEquals(s, WatchCodec.decode(WatchCodec.encode(s)))
        // An alert of an unknown kind is dropped, the rest stays.
        assertEquals(1, WatchCodec.decode(WatchCodec.encode(s).replace("\"kind\":\"offline\"", "\"kind\":\"later\"")).alerts.size)
    }

    @Test fun corruptOrMissingPrefsGiveEmptyState() {
        assertEquals(WatchState(), WatchCodec.decode(null))
        assertEquals(WatchState(), WatchCodec.decode(""))
        assertEquals(WatchState(), WatchCodec.decode("{not json"))
        assertEquals(WatchState(), WatchCodec.decode("""{"entries":[{"kind":"WALLET"}]}"""))
    }

    @Test fun stateOfVersion02IsStillReadable() {
        val s = WatchCodec.decode(
            """{"v":1,"seen":["rug:V:1"],"entries":[{"address":"W","kind":"WALLET","streak":3,"streakEpoch":1100,"verified":true,
               "validators":[{"vote":"V","commission":7,"delinquent":false,"withdrawer":"A","lastSig":"x","lastSlot":5,"verdict":"ACTIVE",
               "changes":[{"slot":1,"pct":7}]}]}]}""",
        )
        assertEquals(ValidatorWatch("V", 700, false), s.entries.single().validators["V"])
        assertEquals(Streak(3, 1100), s.entries.single().streak)
        assertTrue(s.entries.single().verified)
    }

    // --- seed ---

    private fun report(scores: List<Int?>, epoch: Long = 1108) = Report(
        wallet = "Wallet1", epoch = epoch, slotIndex = 100, slotsInEpoch = 432_000, absoluteSlot = epoch * 432_000 + 100,
        slotTimeMs = 400, cluster = ClusterStats(1, 0, 1, 1uL), solUsd = BigDecimal("150"), rewardsKnown = true,
        stakeAccounts = scores.mapIndexed { i, sc ->
            StakeEntry(StakeAccount("S$i", "V1", 1uL, 1uL, U64_MAX), 2uL, Health(sc, emptyList()), 500)
        },
        validators = listOf(
            ValidatorEntry("V1", VoteAccountInfo("V1", "N1", 500, 10uL, emptyList(), false), null),
        ),
        lsts = emptyList(), warnings = emptyList(),
    )

    @Test fun seedFromReportSetsBaselineAndStreak() {
        val e = WatchSeed.newWallet(report(listOf(90, 85, null)))
        assertEquals(Streak(1, 1108), e.streak)
        val v = e.validators.getValue("V1")
        assertEquals(500, v.displayedBps)
        assertEquals(false, v.delinquent)
        assertEquals(1108L, v.lastEpoch)

        assertEquals(Streak(2, 1109), WatchSeed.refresh(e, report(listOf(90), epoch = 1109)).streak)
        assertEquals(Streak(0, 1109), WatchSeed.refresh(e, report(listOf(90, 60), epoch = 1109)).streak)
    }

    @Test fun aKnownPatternSurvivesAReportWithoutHistory() {
        val p = CommissionPattern(listOf(1105, 1106, 1107), 10_000, 0, true)
        val old = WatchEntry("Wallet1", WatchKind.WALLET, mapOf("V1" to ValidatorWatch("V1", 0, false, 1107, pattern = p)))
        assertEquals(p, WatchSeed.refresh(old, report(listOf(90))).validators.getValue("V1").pattern)
        // Read completely and no longer there: dropped.
        val r = report(listOf(90))
        val read = r.copy(validators = r.validators.map { it.copy(history = CommissionHistory(emptyList(), 1, 500)) })
        assertEquals(null, WatchSeed.refresh(old, read).validators.getValue("V1").pattern)
    }

    // --- checker against a mock RPC ---

    private val vote = World.COGENT

    private fun watched(old: ValidatorWatch?) = WatchState(
        listOf(WatchEntry(vote, WatchKind.VALIDATOR, if (old == null) emptyMap() else mapOf(vote to old))),
    )

    @Test fun checkerAlertsOnARaiseOnceAndReadsPayoutsOncePerEpoch() = runBlocking {
        MockChain().use { c ->
            World.install(c)
            val checker = WatchChecker(c.solanaRpc())
            // Displays 5% now; it was 1% at the last check in this epoch.
            val run1 = checker.run(watched(ValidatorWatch(vote, 100, false, World.EPOCH)))
            val alert = run1.alerts.single() as Alert.CommissionRaised
            assertEquals(vote, alert.address)
            assertEquals(listOf(100, 500), listOf(alert.fromBps, alert.toBps))
            assertEquals(World.EPOCH + 2, alert.fromEpoch)
            assertEquals(EpochPayout(World.EPOCH - 1, 4_000_000, 200_000), run1.state.entries.single().validators.getValue(vote).payout)

            val run2 = checker.run(run1.state)
            assertEquals(emptyList<Alert>(), run2.alerts)
            assertTrue(alert.key in run2.state.seenAlerts)
            assertEquals(1, c.rpcMethods.count { it == "getInflationReward" })
            assertTrue(c.rpcMethods.none { it == "getTransaction" || it == "getSignaturesForAddress" })
        }
    }

    @Test fun checkerFirstSightingIsBaseline() = runBlocking {
        MockChain().use { c ->
            World.install(c)
            val run = WatchChecker(c.solanaRpc()).run(watched(null))
            assertEquals(emptyList<Alert>(), run.alerts)
            assertEquals(500, run.state.entries.single().validators.getValue(vote).displayedBps)
        }
    }

    @Test fun checkerWorksWithoutPayouts() = runBlocking {
        MockChain().use { c ->
            World.install(c)
            c.rpc["getInflationReward"] = { rpcError(-32017, "Epoch rewards period still active at slot 478656010") }
            val run = WatchChecker(c.solanaRpc()).run(watched(ValidatorWatch(vote, 100, false, World.EPOCH)))
            assertEquals(1, run.alerts.size)
            assertEquals(null, run.state.entries.single().validators.getValue(vote).payout)
        }
    }

    @Test fun checkerWalletTracksItsValidatorsAndStreak() = runBlocking {
        MockChain().use { c ->
            World.install(c)
            val run = WatchChecker(c.solanaRpc()).run(WatchState(listOf(WatchEntry(World.wallet, WatchKind.WALLET))))
            val e = run.state.entries.single()
            assertTrue(e.validators.isNotEmpty())
            assertTrue(World.RUGGER in e.validators)
            // The payout alone shows that this validator charged everything: not a healthy epoch.
            assertEquals(10_000, e.validators.getValue(World.RUGGER).payout!!.chargedBps)
            assertEquals(Streak(0, World.EPOCH), e.streak)
            assertEquals(emptyList<Alert>(), run.alerts)
        }
    }
}
