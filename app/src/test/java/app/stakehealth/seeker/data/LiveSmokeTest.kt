package app.stakehealth.seeker.data

import app.stakehealth.seeker.core.RUG_SCORE_CAP
import app.stakehealth.seeker.core.RugVerdict
import app.stakehealth.seeker.core.sol
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * Mainnet smoke run against the public RPC and CoinGecko. Skipped unless STAKEHEALTH_LIVE=1:
 *   STAKEHEALTH_LIVE=1 ./gradlew :stakehealth:testDebugUnitTest --tests '*Live*' -i
 * Optional STAKEHEALTH_RPC overrides the endpoint (only its host is printed).
 */
class LiveSmokeTest {
    @Test fun reportForAWalletStakedWithTheRugger() = runBlocking {
        assumeTrue("set STAKEHEALTH_LIVE=1 to run", System.getenv("STAKEHEALTH_LIVE") == "1")
        val client = recommendedClient()
        val rpc = SolanaRpc(System.getenv("STAKEHEALTH_RPC") ?: DEFAULT_RPC_URL, client)
        val gecko = CoinGecko(client)
        val wallet = "DFqMwGUvGdeAhDdXFntvWKAk7eaupDrKdXimNUeCNryG"

        val t0 = System.nanoTime()
        val r = Repository(rpc, gecko).report(wallet)
        val secs = (System.nanoTime() - t0) / 1e9

        println("=== Stake Health live smoke (${rpc.endpointLabel}) ===")
        println("wallet $wallet")
        println("slotTimeMs ${r.slotTimeMs}")
        println("epoch ${r.epoch} slot ${r.absoluteSlot} (${r.slotIndex}/${r.slotsInEpoch}) rewardsKnown=${r.rewardsKnown} SOL/USD=${r.solUsd}")
        println("cluster: ${r.cluster}")
        r.stakeAccounts.forEach { s ->
            println(
                "stake ${s.account.pubkey} -> ${s.account.voter} ${sol(s.lamports)} SOL score=${s.health.score} " +
                    "flags=${s.health.flags} commission=${s.commission}% lastReward=${s.account.lastReward} " +
                    "rug=${s.rug?.verdict} cycles=${s.rug?.cycleCount} lost=${s.lost} staker=${s.account.staker}",
            )
        }
        r.validators.forEach { v ->
            println("validator ${v.vote}: withdrawer=${v.voteAccount?.authorizedWithdrawer} changes=${v.commissionHistory.map { "${it.slot}:${it.newPercent}%" }} rug=${v.rug?.verdict} error=${v.error}")
        }
        r.lsts.forEach { println("lst ${it.symbol} ${it.amount} @${it.priceInSol} SOL value=$${it.valueUsd} pool=${it.topPoolName} reserve=$${it.topPoolReserveUsd} impact≈${it.estimatedPriceImpact} risk=${it.exitRisk}") }
        r.rewardModel?.let { m ->
            println("reward model: validatorRate=${m.validatorRate} stakedFraction=${m.stakedFraction.round(java.math.MathContext(6))} epochYears=${m.epochYears.round(java.math.MathContext(6))} perEpochYield=${m.perEpochYield.round(java.math.MathContext(6))}")
        } ?: println("reward model: unavailable")
        r.warnings.forEach { println("warning: $it") }
        println(
            "timing %.1f s; RPC requests %d (429s %d); gecko requests %d (429s %d)".format(
                secs, rpc.requestCount, rpc.rateLimitedCount, gecko.requestCount, gecko.rateLimitedCount,
            ),
        )

        val rugged = r.stakeAccounts.filter { it.account.voter == "5AC692spnjbegP7ttCXJEzUe8S81sLYsqJd8Ae6Zv1xU" }
        assertTrue("no stake account delegated to 5AC692sp…", rugged.isNotEmpty())
        assertTrue(
            "verdicts ${rugged.map { it.rug?.verdict }}",
            rugged.any { it.rug?.verdict == RugVerdict.SYSTEMATIC || it.rug?.verdict == RugVerdict.ACTIVE },
        )
        // applyRug: every earning account at a SYSTEMATIC/ACTIVE rugger is capped at RUG_SCORE_CAP.
        rugged.filter { it.rug?.verdict == RugVerdict.SYSTEMATIC || it.rug?.verdict == RugVerdict.ACTIVE }.forEach {
            val score = it.health.score
            assertTrue("score $score for ${it.account.pubkey}", score == null || score <= RUG_SCORE_CAP)
        }
        println("rug cap: ${rugged.map { it.health.score }} (cap $RUG_SCORE_CAP)")
    }

    @Test fun voteAccountCheckOpensTheValidatorReport() = runBlocking {
        assumeTrue("set STAKEHEALTH_LIVE=1 to run", System.getenv("STAKEHEALTH_LIVE") == "1")
        val client = recommendedClient()
        val rpc = SolanaRpc(System.getenv("STAKEHEALTH_RPC") ?: DEFAULT_RPC_URL, client)
        val vote = "5AC692spnjbegP7ttCXJEzUe8S81sLYsqJd8Ae6Zv1xU"
        val t0 = System.nanoTime()
        val r = Repository(rpc, CoinGecko(client)).check(vote)
        val secs = (System.nanoTime() - t0) / 1e9
        assertTrue(r.toString(), r is CheckResult.Vote)
        val v = (r as CheckResult.Vote).validator
        println(
            "vote check %s: epoch %d slotTime %s ms rug=%s cycles=%d changes=%d in %.1f s".format(
                vote, v.epoch, v.slotTimeMs, v.validator.rug?.verdict, v.validator.rug?.cycleCount ?: 0, v.validator.commissionHistory.size, secs,
            ),
        )
        assertTrue("verdict ${v.validator.rug?.verdict}", v.validator.rug?.verdict == RugVerdict.SYSTEMATIC || v.validator.rug?.verdict == RugVerdict.ACTIVE)
    }

    /**
     * Builds the real Deactivate transaction for an active stake account of the wallet (where it is the stake
     * authority) and simulates it with sigVerify=false. Nothing is signed or sent.
     */
    @Test fun deactivateTransactionSimulates() = runBlocking {
        assumeTrue("set STAKEHEALTH_LIVE=1 to run", System.getenv("STAKEHEALTH_LIVE") == "1")
        val rpc = SolanaRpc(System.getenv("STAKEHEALTH_RPC") ?: DEFAULT_RPC_URL, recommendedClient())
        val wallet = "DFqMwGUvGdeAhDdXFntvWKAk7eaupDrKdXimNUeCNryG"
        val stakes = rpc.getStakeAccounts(wallet)
        val candidate = stakes.firstOrNull { app.stakehealth.seeker.core.UnstakeGate.canDeactivate(it.account, wallet) }
        println("stake accounts ${stakes.size}; deactivatable by $wallet: ${stakes.count { app.stakehealth.seeker.core.UnstakeGate.canDeactivate(it.account, wallet) }}")
        assertTrue("no active stake account with $wallet as staker", candidate != null)
        val plan = StakeActions(rpc).prepareDeactivate(wallet, candidate!!.account.pubkey)
        println("deactivate ${plan.stakeAccount} (${sol(plan.stakeLamports)} SOL -> ${plan.voter}) epoch ${plan.epoch} ~${plan.hoursLeft} h left, fee ${plan.feeLamports} lamports")
        println("message ${plan.message.size} B, tx ${plan.transaction.size} B, blockhash ${plan.blockhash}")
        println("tx base64 ${java.util.Base64.getEncoder().encodeToString(plan.transaction)}")
        println("simulation ok=${plan.simulation.ok} err=${plan.simulation.err} units=${plan.simulation.unitsConsumed}")
        plan.simulation.logs.forEach { println("  log: $it") }
        val err = plan.simulation.err
        // A malformed transaction would be rejected before simulation (RPC error); only signature/authority errors are acceptable.
        assertTrue("simulation failed: $err", err == null || Regex("Signature|Authority|MissingRequired", RegexOption.IGNORE_CASE).containsMatchIn(err))
    }
}
