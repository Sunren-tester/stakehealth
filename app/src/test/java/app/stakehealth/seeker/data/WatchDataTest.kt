package app.stakehealth.seeker.data

import app.stakehealth.seeker.core.Alert
import app.stakehealth.seeker.core.CommissionChange
import app.stakehealth.seeker.core.Health
import app.stakehealth.seeker.core.RugReport
import app.stakehealth.seeker.core.RugVerdict
import app.stakehealth.seeker.core.StakeAccount
import app.stakehealth.seeker.core.Streak
import app.stakehealth.seeker.core.U64_MAX
import app.stakehealth.seeker.core.VOTE_PROGRAM_ID
import app.stakehealth.seeker.core.ValidatorWatch
import app.stakehealth.seeker.core.WatchEntry
import app.stakehealth.seeker.core.WatchKind
import app.stakehealth.seeker.core.WatchState
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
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
                            "V1", 5, false, "W1", "sig", 123L,
                            listOf(CommissionChange(100, 1_700_000_000, 100, "a"), CommissionChange(200, null, 0, null)),
                            0, RugVerdict.WARNING,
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

    @Test fun corruptOrMissingPrefsGiveEmptyState() {
        assertEquals(WatchState(), WatchCodec.decode(null))
        assertEquals(WatchState(), WatchCodec.decode(""))
        assertEquals(WatchState(), WatchCodec.decode("{not json"))
        assertEquals(WatchState(), WatchCodec.decode("""{"entries":[{"kind":"WALLET"}]}"""))
    }

    // --- seed ---

    private fun report(scores: List<Int?>, epoch: Long = 1108) = Report(
        wallet = "Wallet1", epoch = epoch, slotIndex = 100, slotsInEpoch = 432_000, absoluteSlot = epoch * 432_000 + 100,
        slotTimeMs = 400, cluster = ClusterStats(1, 0, 1, 1uL), solUsd = BigDecimal("150"), rewardsKnown = true,
        stakeAccounts = scores.mapIndexed { i, sc ->
            StakeEntry(StakeAccount("S$i", "V1", 1uL, 1uL, U64_MAX), 2uL, Health(sc, emptyList()), 5, null)
        },
        validators = listOf(
            ValidatorEntry(
                "V1", VoteAccountInfo("V1", "N1", 5, 10uL, emptyList(), false), null,
                listOf(CommissionChange(epoch * 432_000 - 5, null, 5, "x")), RugReport(emptyList(), RugVerdict.NONE),
            ),
        ),
        lsts = emptyList(), warnings = emptyList(),
    )

    @Test fun seedFromReportSetsBaselineAndStreak() {
        val e = WatchSeed.newWallet(report(listOf(90, 85, null)))
        assertEquals(Streak(1, 1108), e.streak)
        val v = e.validators.getValue("V1")
        assertEquals(5, v.commission)
        assertEquals(false, v.delinquent)
        assertEquals("x", v.lastSignature)
        assertEquals(1108L * 432_000 + 100, v.lastSeenSlot)
        assertEquals(RugVerdict.NONE, v.verdict)

        assertEquals(Streak(2, 1109), WatchSeed.refresh(e, report(listOf(90), epoch = 1109)).streak)
        assertEquals(Streak(0, 1109), WatchSeed.refresh(e, report(listOf(90, 60), epoch = 1109)).streak)
    }

    // --- checker against a mock RPC ---

    private val vote = World.COGENT
    private val withdrawer = World.HELIUS // any valid key; only used as an RPC parameter

    private fun install(c: MockChain, sigs: List<Pair<String, Long>>, txs: Map<String, JSONObject>) {
        World.install(c)
        c.rpc["getSignaturesForAddress"] = {
            rpcResult(JSONArray(sigs.map { (s, slot) -> JSONObject().put("signature", s).put("slot", slot).put("err", JSONObject.NULL) }))
        }
        c.rpc["getTransaction"] = { p -> rpcResult(txs[p.getString(0)]) }
    }

    private fun commissionTx(sig: String, slot: Long, pct: Int) = JSONObject()
        .put("slot", slot).put("blockTime", 1_700_000_000)
        .put("meta", JSONObject().put("err", JSONObject.NULL))
        .put(
            "transaction",
            JSONObject().put("signatures", JSONArray().put(sig)).put(
                "message",
                JSONObject().put(
                    "instructions",
                    JSONArray().put(
                        JSONObject().put("programId", VOTE_PROGRAM_ID).put(
                            "parsed",
                            JSONObject().put("type", "updateCommission").put("info", JSONObject().put("voteAccount", vote).put("commission", pct)),
                        ),
                    ),
                ),
            ),
        )

    private fun watched(old: ValidatorWatch?) = WatchState(
        listOf(WatchEntry(vote, WatchKind.VALIDATOR, if (old == null) emptyMap() else mapOf(vote to old))),
    )

    @Test fun checkerAlertsOnNewCommissionRaiseThenDeduplicates() = runBlocking {
        MockChain().use { c ->
            val raiseSlot = World.SLOT - 10
            install(c, listOf("newsig" to raiseSlot, "oldsig" to World.SLOT - 50_000), mapOf("newsig" to commissionTx("newsig", raiseSlot, 100)))
            val old = ValidatorWatch(vote, 5, false, withdrawer, "oldsig", World.SLOT - 50_000, verdict = RugVerdict.NONE)
            val checker = WatchChecker(c.solanaRpc())

            val run1 = checker.run(watched(old))
            val alert = run1.alerts.single()
            assertTrue(alert is Alert.RugActive)
            alert as Alert.RugActive
            assertEquals(vote, alert.address)
            assertEquals(100, alert.percent)
            // Only the unseen signature was fetched.
            assertEquals(1, c.rpcMethods.count { it == "getTransaction" })
            val v = run1.state.entries.single().validators.getValue(vote)
            assertEquals("newsig", v.lastSignature)
            assertEquals(RugVerdict.ACTIVE, v.verdict)

            // Same chain again: nothing new to fetch, nothing to alert.
            val run2 = checker.run(run1.state)
            assertEquals(emptyList<Alert>(), run2.alerts)
            assertEquals(1, c.rpcMethods.count { it == "getTransaction" })
            // Even if the same event were decided again, its key is already seen.
            assertTrue(alert.key in run2.state.seenAlerts)
        }
    }

    @Test fun checkerFirstSightingIsBaselineWithoutTransactions() = runBlocking {
        MockChain().use { c ->
            install(c, listOf("s1" to World.SLOT - 10), mapOf("s1" to commissionTx("s1", World.SLOT - 10, 100)))
            // Withdrawer unknown: read from the vote account (legacy layout, withdrawer = vote key).
            val run = WatchChecker(c.solanaRpc()).run(watched(null))
            assertEquals(emptyList<Alert>(), run.alerts)
            assertEquals(0, c.rpcMethods.count { it == "getTransaction" })
            val v = run.state.entries.single().validators.getValue(vote)
            assertEquals(5, v.commission)
            assertEquals(World.SLOT - 10, v.lastSeenSlot)
        }
    }

    @Test fun checkerWalletTracksItsValidatorsAndStreak() = runBlocking {
        MockChain().use { c ->
            install(c, emptyList(), emptyMap())
            val run = WatchChecker(c.solanaRpc()).run(WatchState(listOf(WatchEntry(World.wallet, WatchKind.WALLET))))
            val e = run.state.entries.single()
            assertTrue(e.validators.isNotEmpty())
            assertTrue(World.RUGGER in e.validators)
            assertEquals(World.EPOCH, e.streak.lastEpoch)
            assertEquals(emptyList<Alert>(), run.alerts)
        }
    }
}
