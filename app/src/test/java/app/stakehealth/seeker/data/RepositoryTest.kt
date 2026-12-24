package app.stakehealth.seeker.data

import app.stakehealth.seeker.core.Flag
import app.stakehealth.seeker.core.LastReward
import app.stakehealth.seeker.core.SCORE_CAP_TAKES_ALL
import app.stakehealth.seeker.core.U64_MAX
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
        // Shows 0%, charged 100% in the last payout, and did so repeatedly.
        assertEquals(0, rugged.displayedBps)
        assertEquals(10_000, rugged.commission!!.lastChargedBps)
        assertEquals((1103L..1108L).toList(), rugged.commission!!.pattern!!.epochs)
        assertTrue(rugged.commission!!.pattern!!.confirmedByPayout)
        assertEquals(
            listOf(Flag.NoRewardLastEpoch, Flag.CommissionPattern(6, 10_000, 0), Flag.HighCommission(10_000, verified = true)),
            rugged.health.flags,
        )
        assertEquals(SCORE_CAP_TAKES_ALL, rugged.health.score)
        assertEquals(12_290_578_802uL, rugged.lamports)
        assertEquals(LastReward(0uL), rugged.account.lastReward)
        // Received nothing in the epochs read; the estimate covers the one epoch with enough credits.
        assertEquals(0L, rugged.rewards!!.actual)
        assertEquals(1, rugged.rewards!!.missedEpochs)
        val share = 4_000_000.toBigInteger() * rugged.account.stakeLamports.toString().toBigInteger() / 10_000_000_000_000.toBigInteger()
        assertEquals(share.toLong(), rugged.rewards!!.missed)

        val helius = byVoter.getValue(World.HELIUS)
        assertEquals(Pair(100, emptyList<Flag>()), helius.let { it.health.score to it.health.flags })
        assertEquals(500, helius.commission!!.lastChargedBps)
        assertNull(helius.commission!!.pattern)
        assertNull(helius.rewards!!.missed)
        assertEquals(6_000_000L, helius.rewards!!.actual)
        assertTrue(Flag.Delinquent in byVoter.getValue(World.DELINQ).health.flags)
        assertEquals(0, byVoter.getValue(World.DELINQ).health.score)

        assertEquals(3, r.validators.size)
        val v = r.validators.first { it.vote == World.RUGGER }
        assertEquals(World.RUGGER_WITHDRAWER, v.voteAccount!!.authorizedWithdrawer)
        assertEquals(listOf(10_000, 0), v.history!!.changes.takeLast(2).map { it.newBps })
        assertEquals(12, v.history!!.changes.size)
        assertNull(v.error)
        assertEquals(ReportStage.FULL, r.stage)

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

        // Signatures: 12 served, 25 requested.
        val sigReq = chain.rpcBodies.first { it.getString("method") == "getSignaturesForAddress" && it.getJSONArray("params").getString(0) == World.RUGGER_WITHDRAWER }
        assertEquals(HISTORY_SIGNATURE_LIMIT, sigReq.getJSONArray("params").getJSONObject(1).getInt("limit"))
        assertEquals(12, chain.rpcMethods.count { it == "getTransaction" })
        assertEquals(listOf(TOKEN_PROGRAM_ID, TOKEN_2022_PROGRAM_ID).sorted(), chain.rpcBodies.filter { it.getString("method") == "getTokenAccountsByOwner" }.map { it.getJSONArray("params").getJSONObject(1).getString("programId") }.sorted())
    }

    @Test fun rewardsPeriodActiveMeansUnknownNotZero() = runBlocking {
        chain.rpc["getInflationReward"] = { rpcError(-32017, "Epoch rewards period still active at slot 478656010") }
        val r = repo().report(World.wallet)
        assertFalse(r.rewardsKnown)
        assertTrue(r.stakeAccounts.none { Flag.NoRewardLastEpoch in it.health.flags })
        // The transactions alone still show the pattern, without a payout to confirm it.
        val rugged = r.stakeAccounts.first { it.account.voter == World.RUGGER }
        assertEquals(SCORE_CAP_TAKES_ALL, rugged.health.score)
        assertFalse(rugged.commission!!.pattern!!.confirmedByPayout)
        assertNull(rugged.rewards!!.actual)
        assertNull(rugged.rewards!!.missed)
        assertTrue(r.warnings.toString(), r.warnings.any { it.contains("still being paid") })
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
        assertTrue(r.validators.all { it.history == null && it.error != null })
        // The payouts do not need the history: the charged commission is still known.
        assertEquals(10_000, r.stakeAccounts.first { it.account.voter == World.RUGGER }.commission!!.lastChargedBps)
        assertEquals(3, r.stakeAccounts.size)
    }

    @Test fun rateLimitedTransactionFetchFailsOnlyThatHistory() = runBlocking {
        // Regression: the per-transaction asyncs used to live in the report's scope, so one exhausted
        // 429 cancelled the whole report (seen live on the vote-account path).
        chain.rpc["getTransaction"] = { MockResponse().setResponseCode(429).setHeader("Retry-After", "0") }
        val r = repo().report(World.wallet)
        assertEquals(3, r.stakeAccounts.size)
        val rugger = r.validators.single { it.vote == World.RUGGER }
        assertEquals(emptyList<Any>(), rugger.history!!.changes)
        assertNull(rugger.commission!!.pattern)
        assertTrue(rugger.error!!, rugger.error!!.contains("429"))
        val v = (repo().check(World.RUGGER) as CheckResult.Vote).validator
        assertEquals(10_000, v.validator.commission!!.lastChargedBps)
        assertTrue(v.warnings.toString(), v.warnings.single().contains("429"))
    }

    @Test fun progressIsReportedForEachPhase() = runBlocking {
        val steps = java.util.Collections.synchronizedList(mutableListOf<Step>())
        repo().report(World.wallet, onProgress = { steps.add(it) })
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
        val r = repo().check(World.RUGGER, onProgress = { steps.add(it) })
        assertTrue(r.toString(), r is CheckResult.Vote)
        val v = (r as CheckResult.Vote).validator
        assertEquals(World.RUGGER, v.validator.vote)
        assertTrue(v.validator.commission!!.pattern!!.confirmedByPayout)
        assertEquals(12, v.validator.history!!.changes.size)
        assertEquals(World.EPOCH, v.epoch)
        assertEquals(387L, v.slotTimeMs)
        // No wallet work: no stake or token queries.
        assertTrue(chain.rpcMethods.none { it == "getProgramAccounts" || it == "getTokenAccountsByOwner" })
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
        chain.rpc["getMultipleAccounts"] = groups@{ p ->
            if (p.getJSONObject(1).getString("encoding") == "base64") return@groups World.voteAccountsData(p.getJSONArray(0))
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
        assertTrue(chain.rpcBodies.none { it.getString("method") == "getMultipleAccounts" && it.toString().contains("jsonParsed") })
    }

    @Test fun oneUnreadableTransactionKeepsTheNewerPart() = runBlocking {
        val sigs = app.stakehealth.seeker.core.Fixtures.arr("withdrawer_signatures.json")
        val broken = sigs.getJSONObject(4).getString("signature")
        chain.rpc["getTransaction"] = { p ->
            if (p.getString(0) == broken) MockResponse().setResponseCode(429).setHeader("Retry-After", "0") else rpcResult(World.txsBySignature[p.getString(0)])
        }
        val v = (repo().check(World.RUGGER) as CheckResult.Vote).validator.validator
        assertEquals(listOf(10_000, 0, 10_000, 0), v.history!!.changes.map { it.newBps })
        assertEquals(sigs.getJSONObject(3).getLong("slot"), v.history!!.coveredFromSlot)
        assertTrue(v.error!!, v.error!!.contains("4 of 12"))
        // Two epochs are not enough for a pattern; the charged rate is known all the same.
        assertNull(v.commission!!.pattern)
        assertEquals(10_000, v.commission!!.effectiveBps)
    }

    @Test fun stagesArriveInOrderAndOnlyAdd() = runBlocking {
        val parts = java.util.Collections.synchronizedList(mutableListOf<Report>())
        val full = repo().report(World.wallet, onPartial = { parts.add(it) })
        assertEquals(ReportStage.BASIC, parts.first().stage)
        assertEquals(parts.map { it.stage }.sorted(), parts.map { it.stage })
        val basic = parts.first()
        assertEquals(full.stakeAccounts.map { it.account.pubkey }, basic.stakeAccounts.map { it.account.pubkey })
        // Nothing is claimed about commission or rewards before it was read.
        assertTrue(basic.stakeAccounts.all { it.commission == null && it.rewards == null && Flag.CommissionUnverified !in it.health.flags })
        assertEquals(ReportStage.FULL, full.stage)
    }

    @Test fun validatorsAlreadyLeftAreNotChecked() = runBlocking {
        val all = JSONArray(World.stakeAccounts.toString())
        val acc = all.getJSONObject(0).getJSONObject("account")
        val data = java.util.Base64.getDecoder().decode(acc.getJSONArray("data").getString(0))
        java.nio.ByteBuffer.wrap(data).order(java.nio.ByteOrder.LITTLE_ENDIAN).putLong(172, World.EPOCH - 3)
        acc.put("data", JSONArray().put(java.util.Base64.getEncoder().encodeToString(data)).put("base64"))
        val normal = chain.rpc.getValue("getProgramAccounts")
        chain.rpc["getProgramAccounts"] = { p -> if (p.getJSONObject(1).has("dataSlice")) normal(p) else rpcResult(all) }
        val r = repo().report(World.wallet)
        assertTrue(r.validators.none { it.vote == World.RUGGER })
        val left = r.stakeAccounts.first { it.account.voter == World.RUGGER }
        assertEquals(listOf(Flag.Deactivated), left.health.flags)
        assertNull(left.commission)
        assertTrue(r.stakeAccounts.filter { it !== left }.all { it.account.deactivationEpoch == U64_MAX })
    }

    @Test fun customCollectorIsNotReportedAsZeroPercent() = runBlocking {
        chain.rpc["getMultipleAccounts"] = { p ->
            val body = JSONObject(World.voteAccountsData(p.getJSONArray(0)).getBody()!!.readUtf8())
            val value = body.getJSONObject("result").getJSONArray("value")
            val keys = p.getJSONArray(0)
            for (i in 0 until keys.length()) if (keys.getString(i) == World.RUGGER) {
                val d = java.util.Base64.getDecoder().decode(value.getJSONObject(i).getJSONArray("data").getString(0))
                d[68] = (d[68] + 1).toByte() // inflation_rewards_collector
                value.getJSONObject(i).put("data", JSONArray().put(java.util.Base64.getEncoder().encodeToString(d)).put("base64"))
            }
            json(body)
        }
        val v = (repo().check(World.RUGGER) as CheckResult.Vote).validator.validator
        assertNull(v.commission!!.lastChargedBps)
        assertEquals(app.stakehealth.seeker.core.ChargedGap.CUSTOM_COLLECTOR, v.commission!!.gap)
    }

    @Test fun unexpectedJsonFailsOnlyItsPart() = runBlocking {
        chain.rpc["getSignaturesForAddress"] = { rpcResult(JSONObject().put("surprise", true)) }
        val r = repo().report(World.wallet)
        assertEquals(3, r.stakeAccounts.size)
        assertTrue(r.validators.all { it.error != null })
    }

    /** A split keeps the activation epoch, but earlier rewards went to the original account. */
    private fun withSignaturesOf(account: String, answer: () -> MockResponse) {
        val rest = chain.rpc.getValue("getSignaturesForAddress")
        chain.rpc["getSignaturesForAddress"] = { p -> if (p.getString(0) == account) answer() else rest(p) }
    }

    private fun ruggedAccount(r: Report) = r.stakeAccounts.first { it.account.voter == World.RUGGER }

    @Test fun anAccountCreatedThisEpochIsNotCalledUnpaid() = runBlocking {
        val account = ruggedAccount(repo().report(World.wallet)).account.pubkey
        withSignaturesOf(account) {
            rpcResult(JSONArray().put(JSONObject().put("signature", "S").put("slot", World.EPOCH * 432_000 + 5).put("err", JSONObject.NULL)))
        }
        val s = ruggedAccount(repo().report(World.wallet))
        assertEquals(World.EPOCH, s.account.createdEpoch)
        assertFalse(Flag.NoRewardLastEpoch in s.health.flags)
        assertNull(s.rewards)
    }

    @Test fun anAccountThatExistedStaysUnpaid() = runBlocking {
        val account = ruggedAccount(repo().report(World.wallet)).account.pubkey
        withSignaturesOf(account) {
            rpcResult(JSONArray().put(JSONObject().put("signature", "S").put("slot", (World.EPOCH - 1) * 432_000 + 5).put("err", JSONObject.NULL)))
        }
        assertTrue(Flag.NoRewardLastEpoch in ruggedAccount(repo().report(World.wallet)).health.flags)
    }

    @Test fun unknownAgeGivesNoPenalty() = runBlocking {
        val account = ruggedAccount(repo().report(World.wallet)).account.pubkey
        withSignaturesOf(account) { rpcError(-32019, "Failed to query long-term storage; please try again") }
        assertFalse(Flag.NoRewardLastEpoch in ruggedAccount(repo().report(World.wallet)).health.flags)
    }
}
