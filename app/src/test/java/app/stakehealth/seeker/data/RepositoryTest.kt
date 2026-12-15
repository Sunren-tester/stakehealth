package app.stakehealth.seeker.data

import app.stakehealth.seeker.core.Flag
import app.stakehealth.seeker.core.RUG_SCORE_CAP
import app.stakehealth.seeker.core.RugVerdict
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.math.BigDecimal

class RepositoryTest {
    private val chain = MockChain().also(World::install)

    @After fun tearDown() = chain.close()

    private fun repo() = Repository(chain.solanaRpc(), chain.gecko())

    @Test fun fullReport() = runBlocking {
        val r = repo().report(World.wallet)
        assertEquals(World.EPOCH, r.epoch)
        assertEquals(World.SLOT, r.absoluteSlot)
        assertEquals(World.SLOT - World.EPOCH * 432_000, r.slotIndex)
        assertEquals(ClusterStats(validators = 5, delinquent = 1, superminoritySize = 1, medianPerf = 400uL), r.cluster)
        assertEquals(BigDecimal("59.55"), r.solUsd)
        assertEquals(387L, r.slotTimeMs)
        assertTrue(r.rewardsKnown)
        assertEquals(emptyList<String>(), r.warnings)

        assertEquals(3, r.stakeAccounts.size)
        val byVoter = r.stakeAccounts.associateBy { it.account.voter }
        val rugged = byVoter.getValue(World.RUGGER)
        assertEquals(RugVerdict.SYSTEMATIC, rugged.rug!!.verdict)
        assertEquals(2, rugged.rug!!.cycleCount)
        assertEquals(0, rugged.commission)
        // assess(): paid 0 at 100% -> 80; applyRug(): SYSTEMATIC caps at 10.
        assertEquals(listOf(Flag.NoRewardLastEpoch, Flag.CommissionRug(2, RugVerdict.SYSTEMATIC)), rugged.health.flags)
        assertEquals(10, rugged.health.score)
        assertEquals(12_290_578_802uL, rugged.lamports)
        assertEquals(100, rugged.account.lastReward!!.commission)
        // Rewards lost: 2 rug cycles × per-epoch estimate; USD at the CoinGecko price.
        assertEquals(2, rugged.lost!!.epochs)
        assertTrue(rugged.lost!!.sol.signum() > 0)
        assertTrue(rugged.lost!!.sol.multiply(BigDecimal("59.55")).subtract(rugged.lost!!.usd!!).abs() <= BigDecimal("0.01"))
        assertNull(byVoter.getValue(World.HELIUS).lost)
        assertEquals(BigDecimal("0.0418"), r.rewardModel!!.validatorRate)

        assertEquals(Pair(100, emptyList<Flag>()), byVoter.getValue(World.HELIUS).let { it.health.score to it.health.flags })
        assertEquals(RugVerdict.NONE, byVoter.getValue(World.HELIUS).rug!!.verdict)
        assertEquals(listOf(Flag.Delinquent), byVoter.getValue(World.DELINQ).health.flags)

        assertEquals(3, r.validators.size)
        val v = r.validators.first { it.vote == World.RUGGER }
        assertEquals(World.RUGGER_WITHDRAWER, v.voteAccount!!.authorizedWithdrawer)
        assertEquals(listOf(100, 0, 100, 0), v.commissionHistory.map { it.newPercent })
        assertNull(v.error)

        // LSTs: JitoSOL classified (1.314 SOL); USDC filtered out before any pools call; zero balance dropped.
        assertEquals(1, r.lsts.size)
        val j = r.lsts.single()
        assertEquals("JitoSOL", j.symbol)
        assertEquals("JitoSOL / SOL", j.topPoolName)
        assertEquals(0, BigDecimal("10").compareTo(j.amount))
        assertEquals(BigDecimal("1.3144464265"), j.priceInSol)
        assertFalse(j.exitRisk)
        assertTrue(chain.httpPaths.none { it.contains("$USDC_MINT/pools") })
        assertTrue(chain.httpPaths.none { it.contains("EmptyMint") })

        // Signatures: 12 served, 4 have transactions; 25 requested.
        val sigReq = chain.rpcBodies.first { it.getString("method") == "getSignaturesForAddress" && it.getJSONArray("params").getString(0) == World.RUGGER_WITHDRAWER }
        assertEquals(RUG_SIGNATURE_LIMIT, sigReq.getJSONArray("params").getJSONObject(1).getInt("limit"))
        assertEquals(12, chain.rpcMethods.count { it == "getTransaction" })
        assertEquals(listOf(TOKEN_PROGRAM_ID, TOKEN_2022_PROGRAM_ID).sorted(), chain.rpcBodies.filter { it.getString("method") == "getTokenAccountsByOwner" }.map { it.getJSONArray("params").getJSONObject(1).getString("programId") }.sorted())
    }

    @Test fun rewardsPeriodActiveMeansUnknownNotZero() = runBlocking {
        chain.rpc["getInflationReward"] = { rpcError(-32017, "Epoch rewards period still active at slot 478656010") }
        val r = repo().report(World.wallet)
        assertFalse(r.rewardsKnown)
        assertTrue(r.stakeAccounts.none { Flag.NoRewardLastEpoch in it.health.flags })
        assertEquals(RUG_SCORE_CAP, r.stakeAccounts.first { it.account.voter == World.RUGGER }.health.score)
        assertTrue(r.warnings.single(), r.warnings.single().contains("still being paid"))
        assertTrue(r.stakeAccounts.all { it.account.lastReward == null })
    }

    @Test fun rejectsPoolsWithMoreThan200StakeAccounts() = runBlocking {
        chain.rpc["getProgramAccounts"] = { p ->
            assertTrue("full data must not be fetched", p.getJSONObject(1).has("dataSlice"))
            rpcResult(JSONArray((0 until 201).map { JSONObject().put("pubkey", "S$it") }))
        }
        val e = assertThrows<ReportError.TooManyStakeAccounts> { repo().report(World.wallet) }
        assertEquals(201, e.count)
        assertTrue(e.message!!.contains("stake pool or custodian"))
    }

    @Test fun exactly200IsAccepted() = runBlocking {
        chain.rpc["getProgramAccounts"] = { p ->
            if (p.getJSONObject(1).has("dataSlice")) rpcResult(JSONArray((0 until 200).map { JSONObject().put("pubkey", "S$it") }))
            else rpcResult(World.stakeAccounts)
        }
        assertEquals(3, repo().report(World.wallet).stakeAccounts.size)
    }

    @Test fun invalidAddressIsRejectedWithoutCalls() = runBlocking {
        assertThrows<ReportError.InvalidAddress> { repo().report("not-an-address") }
        assertEquals(0, chain.rpcMethods.size)
    }

    @Test fun priceFeedOutageIsAWarningNotAFailure() = runBlocking {
        chain.http.clear()
        val r = repo().report(World.wallet)
        assertNull(r.solUsd)
        assertEquals(emptyList<LstHolding>(), r.lsts)
        assertEquals(3, r.stakeAccounts.size)
        assertTrue(r.warnings.any { it.startsWith("SOL price unavailable") })
    }

    @Test fun rateLimitedHistoryKeepsTheRestOfTheReport() = runBlocking {
        chain.rpc["getSignaturesForAddress"] = { MockResponse().setResponseCode(429).setHeader("Retry-After", "0") }
        val r = repo().report(World.wallet)
        assertTrue(r.stakeAccounts.all { it.rug == null })
        assertEquals(3, r.validators.count { it.error != null })
        assertEquals(3, r.stakeAccounts.size)
    }

    @Test fun rateLimitedTransactionFetchFailsOnlyThatHistory() = runBlocking {
        // Regression: the per-transaction asyncs used to live in the report's scope, so one exhausted
        // 429 cancelled the whole report (seen live on the vote-account path).
        chain.rpc["getTransaction"] = { MockResponse().setResponseCode(429).setHeader("Retry-After", "0") }
        val r = repo().report(World.wallet)
        assertEquals(3, r.stakeAccounts.size)
        val rugger = r.validators.single { it.vote == World.RUGGER }
        assertNull(rugger.rug)
        assertTrue(rugger.error!!, rugger.error!!.contains("429"))
        val v = (repo().check(World.RUGGER) as CheckResult.Vote).validator
        assertNull(v.validator.rug)
        assertTrue(v.warnings.toString(), v.warnings.single().contains("429"))
    }

    @Test fun progressIsReportedForEachPhase() = runBlocking {
        val steps = java.util.Collections.synchronizedList(mutableListOf<Step>())
        repo().report(World.wallet) { steps += it }
        assertEquals(Step.EpochAndValidators, steps.first())
        assertTrue(steps.toString(), Step.StakeAccounts(3) in steps)
        assertTrue(steps.toString(), Step.Rewards in steps)
        assertTrue(steps.toString(), Step.TokenPrices in steps)
        val history = steps.filterIsInstance<Step.ValidatorHistory>()
        assertEquals(Step.ValidatorHistory(0, 3), history.first())
        assertEquals(Step.ValidatorHistory(3, 3), history.maxByOrNull { it.done })
    }

    @Test fun slotTimeOutageIsAWarning() = runBlocking {
        chain.rpc.remove("getRecentPerformanceSamples")
        val r = repo().report(World.wallet)
        assertNull(r.slotTimeMs)
        assertTrue(r.warnings.toString(), r.warnings.any { it.startsWith("Slot time unavailable") })
    }

    @Test fun checkRoutesAWalletToTheWalletReport() = runBlocking {
        val r = repo().check(World.wallet)
        assertTrue(r is CheckResult.Wallet)
        assertEquals(3, (r as CheckResult.Wallet).report.stakeAccounts.size)
    }

    @Test fun checkRoutesAVoteAccountToTheValidatorReport() = runBlocking {
        val steps = java.util.Collections.synchronizedList(mutableListOf<Step>())
        val r = repo().check(World.RUGGER) { steps += it }
        assertTrue(r.toString(), r is CheckResult.Vote)
        val v = (r as CheckResult.Vote).validator
        assertEquals(World.RUGGER, v.validator.vote)
        assertEquals(RugVerdict.SYSTEMATIC, v.validator.rug!!.verdict)
        assertEquals(listOf(100, 0, 100, 0), v.validator.commissionHistory.map { it.newPercent })
        assertEquals(World.EPOCH, v.epoch)
        assertEquals(387L, v.slotTimeMs)
        // No wallet work: no stake, reward or token queries.
        assertTrue(chain.rpcMethods.none { it == "getProgramAccounts" || it == "getInflationReward" || it == "getTokenAccountsByOwner" })
        assertEquals(Step.ValidatorHistory(1, 1), steps.filterIsInstance<Step.ValidatorHistory>().maxByOrNull { it.done })
    }

    @Test fun checkRejectsInvalidAddress() = runBlocking {
        assertThrows<ReportError.InvalidAddress> { repo().check("0OIl") }
        assertEquals(0, chain.rpcMethods.size)
    }

    private companion object {
        const val USDC_MINT = World.USDC
    }

    @Test fun seekerHoldings() = runBlocking {
        val genesisMint = "GenesisMint11111111111111111111111111111111"
        val otherNft = "OtherNftMint1111111111111111111111111111111"
        chain.rpc["getTokenAccountsByOwner"] = { p ->
            val value = if (p.getJSONObject(1).getString("programId") == TOKEN_PROGRAM_ID) {
                JSONArray().put(World.tokenAccount(SKR_MINT, "12345670000", 6, "TokS"))
            } else {
                JSONArray().put(World.tokenAccount(otherNft, "1", 0, "TokN")).put(World.tokenAccount(genesisMint, "1", 0, "TokG"))
            }
            rpcResult(JSONObject().put("context", JSONObject().put("slot", World.SLOT)).put("value", value))
        }
        chain.rpc["getMultipleAccounts"] = { p ->
            val mints = p.getJSONArray(0)
            val value = JSONArray()
            for (k in 0 until mints.length()) {
                val group = if (mints.getString(k) == genesisMint) SEEKER_GENESIS_GROUP else "SomeOtherGroup111111111111111111111111111111"
                val ext = JSONArray().put(JSONObject().put("extension", "tokenGroupMember").put("state", JSONObject().put("group", group).put("mint", mints.getString(k))))
                value.put(JSONObject().put("data", JSONObject().put("parsed", JSONObject().put("info", JSONObject().put("extensions", ext)))))
            }
            rpcResult(JSONObject().put("context", JSONObject().put("slot", World.SLOT)).put("value", value))
        }
        val stakeGpa = chain.rpc.getValue("getProgramAccounts")
        chain.rpc["getProgramAccounts"] = { p ->
            if (p.getString(0) == SKR_STAKING_PROGRAM_ID) {
                rpcResult(JSONArray().put(JSONObject().put("pubkey", SkrFixtures.USER_STAKE_PUBKEY).put("account", SkrFixtures.account(SkrFixtures.USER_STAKE_B64))))
            } else {
                stakeGpa(p)
            }
        }
        val groupsHandler = chain.rpc.getValue("getMultipleAccounts")
        chain.rpc["getMultipleAccounts"] = { p ->
            if (p.getJSONArray(0).getString(0) == SkrFixtures.CONFIG_PUBKEY) {
                rpcResult(JSONObject().put("context", JSONObject().put("slot", World.SLOT)).put("value", JSONArray().put(SkrFixtures.account(SkrFixtures.CONFIG_B64))))
            } else {
                groupsHandler(p)
            }
        }
        chain.http["/cg/simple/token_price/solana"] = { json(JSONObject().put(SKR_MINT.lowercase(), JSONObject().put("usd", 0.008))) }

        val s = repo().report(World.wallet).seeker!!
        assertEquals(BigDecimal("8028.325263"), s.skrStaked.setScale(6, java.math.RoundingMode.DOWN))
        assertEquals(BigDecimal("20373.995263"), s.skr.setScale(6, java.math.RoundingMode.DOWN))
        assertEquals(0, BigDecimal("0.008").compareTo(s.skrPriceUsd))
        assertEquals(0, s.skr.multiply(BigDecimal("0.008")).compareTo(s.skrUsd))
        assertTrue(s.genesisToken)
    }

    @Test fun noSeekerHoldings() = runBlocking {
        assertNull(repo().report(World.wallet).seeker)
        assertFalse(chain.rpcMethods.contains("getMultipleAccounts"))
    }
}
