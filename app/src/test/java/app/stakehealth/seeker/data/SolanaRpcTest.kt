package app.stakehealth.seeker.data

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class SolanaRpcTest {
    private val chain = MockChain()

    @After fun tearDown() = chain.close()

    @Test fun retriesAfter429HonoringRetryAfter() = runBlocking {
        var n = 0
        chain.rpc["getEpochInfo"] = {
            if (n++ == 0) {
                MockResponse().setResponseCode(429).setHeader("Retry-After", "1").setBody("rate limited")
            } else {
                rpcResult(JSONObject().put("epoch", 1108).put("slotIndex", 5).put("slotsInEpoch", 432000).put("absoluteSlot", 478_656_005))
            }
        }
        // Retry-After (1 s) overrides the 1 ms backoff; cap it at 1.5 s so the test stays fast but proves it waited.
        val rpc = SolanaRpc(chain.url("/rpc"), testClient(), retry = RetryPolicy(maxRetries = 2, baseDelayMs = 1, maxDelayMs = 1_500))
        val t0 = System.nanoTime()
        val ei = rpc.getEpochInfo()
        val waitedMs = (System.nanoTime() - t0) / 1_000_000
        assertEquals(EpochInfo(1108, 5, 432000, 478_656_005), ei)
        assertEquals(2, rpc.requestCount)
        assertEquals(1, rpc.rateLimitedCount)
        assertTrue("waited $waitedMs ms", waitedMs >= 900)
    }

    @Test fun persistent429BecomesRateLimited() = runBlocking {
        chain.rpc["getEpochInfo"] = { MockResponse().setResponseCode(429) }
        val rpc = chain.solanaRpc()
        try {
            rpc.getEpochInfo()
            fail()
        } catch (e: RpcError.RateLimited) {
            assertEquals(3, rpc.requestCount) // 1 + maxRetries(2)
        }
    }

    @Test fun serverErrorIsRetriedThenSucceeds() = runBlocking {
        var n = 0
        chain.rpc["getEpochInfo"] = {
            if (n++ < 2) MockResponse().setResponseCode(503) else rpcResult(JSONObject().put("epoch", 1).put("slotIndex", 2).put("slotsInEpoch", 3).put("absoluteSlot", 4))
        }
        assertEquals(EpochInfo(1, 2, 3, 4), chain.solanaRpc().getEpochInfo())
    }

    @Test fun mapsRpcErrorCodes() = runBlocking {
        val rpc = chain.solanaRpc()
        chain.rpc["getInflationReward"] = { rpcError(-32017, "Epoch rewards period still active at slot 478656001") }
        assertThrows<RpcError.RewardsPeriodActive> { rpc.getInflationReward(listOf("A")) }
        chain.rpc["getInflationReward"] = { rpcError(-32001, "Block 1 cleaned up, does not exist on node. First available block: 2") }
        assertThrows<RpcError.Pruned> { rpc.getInflationReward(listOf("A"), 500) }
        chain.rpc["getInflationReward"] = { rpcError(-32602, "Invalid params") }
        val e = assertThrows<RpcError.Other> { rpc.getInflationReward(listOf("A")) }
        assertEquals(-32602, e.code)
        // Not retried: errors in the JSON body are final.
        assertEquals(3, rpc.requestCount)
    }

    @Test fun inflationRewardIsBatchedBy32AndAligned() = runBlocking {
        chain.rpc["getInflationReward"] = { p ->
            val a = p.getJSONArray(0)
            rpcResult(JSONArray((0 until a.length()).map { i ->
                if (a.getString(i).endsWith("7")) JSONObject.NULL
                else JSONObject().put("epoch", 1107).put("effectiveSlot", 9).put("amount", 100 + i).put("postBalance", 5).put("commission", 5)
            }))
        }
        val addrs = (0 until 40).map { "Addr$it" }
        val r = chain.solanaRpc().getInflationReward(addrs, 1107)
        assertEquals(40, r.size)
        assertNull(r[7])
        assertEquals(100uL, r[0]!!.amount)
        assertEquals(100uL + 33uL - 32uL, r[33]!!.amount) // second batch restarts its index at 0
        val sizes = chain.rpcBodies.map { it.getJSONArray("params").getJSONArray(0).length() }
        assertEquals(listOf(32, 8), sizes)
        assertEquals(1107, chain.rpcBodies[0].getJSONArray("params").getJSONObject(1).getInt("epoch"))
    }

    @Test fun voteAccountsComputeLastEpochCredits() = runBlocking {
        World.install(chain)
        val v = chain.solanaRpc().getVoteAccounts()
        assertEquals(5, v.size)
        val rug = v.first { it.votePubkey == World.RUGGER }
        assertEquals(4_000_000uL, rug.creditsIn(World.EPOCH - 1))
        assertEquals(0uL, rug.creditsIn(1))
        assertEquals(4_000_000uL, rug.toValidator(World.EPOCH).creditsLastEpoch)
        assertTrue(v.first { it.votePubkey == World.DELINQ }.delinquent)
        assertFalse(rug.delinquent)
    }

    @Test fun stakeAccountsMergeStakerAndWithdrawerQueries() = runBlocking {
        World.install(chain)
        val rpc = chain.solanaRpc()
        assertEquals(3, rpc.countStakeAccounts(World.wallet))
        val s = rpc.getStakeAccounts(World.wallet)
        assertEquals(World.stakePubkeys, s.map { it.account.pubkey })
        assertEquals(World.RUGGER, s[0].account.voter)
        assertEquals(12_290_578_802uL, s[0].lamports)
        val filters = chain.rpcBodies.filter { it.getString("method") == "getProgramAccounts" }
            .map { it.getJSONArray("params").getJSONObject(1).getJSONArray("filters").getJSONObject(0).getJSONObject("memcmp").getInt("offset") }
        assertEquals(listOf(12, 44, 12, 44), filters)
    }

    @Test fun transactionRequestUsesJsonParsedV1() = runBlocking {
        World.install(chain)
        val sig = World.txsBySignature.keys.first()
        val tx = chain.solanaRpc().getTransactionParsed(sig)!!
        assertEquals(sig, tx.getJSONObject("transaction").getJSONArray("signatures").getString(0))
        val cfg = chain.rpcBodies.last().getJSONArray("params").getJSONObject(1)
        assertEquals("jsonParsed", cfg.getString("encoding"))
        assertEquals(1, cfg.getInt("maxSupportedTransactionVersion"))
        assertNull(chain.solanaRpc().getTransactionParsed("missing"))
    }

    @Test fun performanceSamplesGiveMeasuredSlotTime() = runBlocking {
        chain.rpc["getRecentPerformanceSamples"] = { p ->
            assertEquals(10, p.getInt(0))
            rpcResult(
                JSONArray()
                    .put(JSONObject().put("slot", 100).put("numSlots", 140).put("numTransactions", 9).put("samplePeriodSecs", 60))
                    .put(JSONObject().put("slot", 40).put("numSlots", 160).put("numTransactions", 9).put("samplePeriodSecs", 60)),
            )
        }
        val samples = chain.solanaRpc().getRecentPerformanceSamples(10)
        assertEquals(PerformanceSample(100, 140, 9, 60), samples[0])
        assertEquals(400L, averageSlotMillis(samples)) // 120 s / 300 slots
    }

    @Test fun pacedMethodsAreSpacedOut() = runBlocking {
        chain.rpc["getTransaction"] = { rpcResult(null) }
        chain.rpc["getEpochInfo"] = { rpcResult(JSONObject().put("epoch", 1).put("slotIndex", 2).put("slotsInEpoch", 3).put("absoluteSlot", 4)) }
        val rpc = SolanaRpc(chain.url("/rpc"), testClient(), retry = FAST_RETRY, limits = mapOf("getTransaction" to RateLimit(1, 100)))
        val t0 = System.nanoTime()
        coroutineScope { (1..4).map { i -> async { rpc.getTransactionParsed("S$i") } }.awaitAll() }
        val pacedMs = (System.nanoTime() - t0) / 1_000_000
        assertTrue("4 paced calls took $pacedMs ms", pacedMs >= 300)
        val t1 = System.nanoTime()
        repeat(4) { rpc.getEpochInfo() } // unpaced method
        assertTrue((System.nanoTime() - t1) / 1_000_000 < 300)
    }

    @Test fun allowedBurstIsUsedAtOnce() = runBlocking {
        val starts = java.util.Collections.synchronizedList(mutableListOf<Long>())
        chain.rpc["getTransaction"] = { starts.add(System.nanoTime() / 1_000_000); rpcResult(null) }
        val rpc = SolanaRpc(chain.url("/rpc"), testClient(), retry = FAST_RETRY, limits = mapOf("getTransaction" to RateLimit(3, 400)))
        coroutineScope { (1..7).map { i -> async { rpc.getTransactionParsed("S$i") } }.awaitAll() }
        val t = starts.sorted().map { it - starts.min() }
        assertTrue("$t", t[2] < 300 && t[3] >= 350 && t[5] < 700 && t[6] >= 750)
    }

    @Test fun retriesArePacedAndA429HoldsBackTheOthers() = runBlocking {
        val starts = java.util.Collections.synchronizedList(mutableListOf<Long>())
        var n = 0
        chain.rpc["getTransaction"] = {
            starts += System.nanoTime() / 1_000_000
            if (synchronized(starts) { n++ } == 0) MockResponse().setResponseCode(429).setHeader("Retry-After", "1") else rpcResult(null)
        }
        val rpc = SolanaRpc(
            chain.url("/rpc"), testClient(), retry = RetryPolicy(maxRetries = 2, baseDelayMs = 1, maxDelayMs = 300),
            limits = mapOf("getTransaction" to RateLimit(1, 60)),
        )
        coroutineScope { (1..3).map { i -> async { rpc.getTransactionParsed("S$i") } }.awaitAll() }
        assertEquals(4, starts.size)
        val gaps = starts.sorted().zipWithNext { a, b -> b - a }
        assertTrue("$gaps", gaps.all { it >= 40 })
        assertTrue("the pause asked for applies to everyone: $gaps", gaps.any { it >= 200 })
    }

    @Test fun displayedCommissionIsReadInBasisPoints() = runBlocking {
        val v = { bps: Any? -> JSONObject().put("votePubkey", "V").put("commission", 6).put("activatedStake", 1).put("epochCredits", JSONArray()).putOpt("inflationRewardsCommissionBps", bps) }
        chain.rpc["getVoteAccounts"] = { rpcResult(JSONObject().put("current", JSONArray().put(v(599)).put(v(null))).put("delinquent", JSONArray())) }
        assertEquals(listOf(599, 600), chain.solanaRpc().getVoteAccounts().map { it.commissionBps })
    }

    @Test fun averageSlotMillisIgnoresEmptySamples() {
        assertEquals(null, averageSlotMillis(emptyList()))
        assertEquals(null, averageSlotMillis(listOf(PerformanceSample(1, 0, 0, 60))))
        assertEquals(500L, averageSlotMillis(listOf(PerformanceSample(1, 0, 0, 60), PerformanceSample(2, 120, 0, 60))))
    }

    @Test fun errorsNeverContainTheUrl() = runBlocking {
        val dead = MockWebServer().apply { start() }
        val url = dead.url("/rpc?api-key=SECRET123").toString()
        dead.shutdown()
        val rpc = SolanaRpc(url, testClient(), retry = FAST_RETRY)
        val e = assertThrows<RpcError.Network> { rpc.getEpochInfo() }
        assertFalse(e.message!!, e.message!!.contains("SECRET123"))
        assertFalse(rpc.toString().contains("SECRET123"))
        assertFalse(rpc.endpointLabel.contains("SECRET123"))

        chain.rpc["getEpochInfo"] = { MockResponse().setResponseCode(403) }
        val e2 = assertThrows<RpcError.Network> { SolanaRpc(chain.url("/rpc") + "?api-key=SECRET123", testClient(), retry = FAST_RETRY).getEpochInfo() }
        assertFalse(e2.message!!.contains("SECRET123"))
    }
}

inline fun <reified T : Throwable> assertThrows(block: () -> Unit): T {
    try {
        block()
    } catch (e: Throwable) {
        if (e is T) return e
        throw AssertionError("expected ${T::class.simpleName}, got $e", e)
    }
    throw AssertionError("expected ${T::class.simpleName}, nothing thrown")
}
