package app.stakehealth.seeker.data

import app.stakehealth.seeker.core.sol
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * Mainnet runs against real endpoints. Skipped unless STAKEHEALTH_LIVE=1:
 *   STAKEHEALTH_LIVE=1 ./gradlew :app:testDebugUnitTest --tests '*Live*'
 * Optional: STAKEHEALTH_RPC (only its host is printed), STAKEHEALTH_RUNS (default 1), STAKEHEALTH_WALLET.
 * STAKEHEALTH_SKIP_HISTORY=1 stops each run once the payouts are on screen, to time the first stages many times.
 */
class LiveSmokeTest {
    private val rpcUrl = System.getenv("STAKEHEALTH_RPC") ?: DEFAULT_RPC_URL
    private val runs = System.getenv("STAKEHEALTH_RUNS")?.toIntOrNull() ?: 1
    private val wallet = System.getenv("STAKEHEALTH_WALLET") ?: "DFqMwGUvGdeAhDdXFntvWKAk7eaupDrKdXimNUeCNryG"
    private val vote = "5AC692spnjbegP7ttCXJEzUe8S81sLYsqJd8Ae6Zv1xU"

    private fun live() = assumeTrue("set STAKEHEALTH_LIVE=1 to run", System.getenv("STAKEHEALTH_LIVE") == "1")

    private fun percentile(ms: List<Long>, p: Int): Long = ms.sorted()[((ms.size * p + 99) / 100 - 1).coerceIn(0, ms.size - 1)]

    /** Times each stage of [runs] cold checks and of the saved report, and prints p50 / p95. */
    private suspend fun measure(address: String): CheckResult {
        val times = linkedMapOf<String, MutableList<Long>>()
        var last: CheckResult? = null
        repeat(runs) {
            val dir = java.nio.file.Files.createTempDirectory("stakehealth-live").toFile()
            val client = recommendedClient()
            val rpc = SolanaRpc(rpcUrl, client)
            val repo = Repository(rpc, CoinGecko(client), FileResponseCache(dir))
            val t0 = System.nanoTime()
            fun mark(name: String, since: Long = t0) = synchronized(times) { times.getOrPut(name) { mutableListOf() } += (System.nanoTime() - since) / 1_000_000 }
            val seen = mutableSetOf<ReportStage>()
            val r = repo.check(address, onPartial = { part ->
                val stage = when (part) { is CheckResult.Wallet -> part.report.stage; is CheckResult.Vote -> part.validator.stage }
                if (synchronized(seen) { seen.add(stage) } && stage != ReportStage.FULL) mark(stage.name)
            })
            mark("FULL")
            val t1 = System.nanoTime()
            assertTrue(repo.saved(address) != null)
            mark("SAVED", t1)
            println("run ${it + 1}: ${times.mapValues { (_, v) -> v.last() }} ms, RPC requests ${rpc.requestCount}, 429s ${rpc.rateLimitedCount}")
            dir.deleteRecursively()
            last = r
        }
        println("=== ${rpcHost()} runs=$runs p50/p95 ms: " + times.map { (k, v) -> "$k ${percentile(v, 50)}/${percentile(v, 95)}" }.joinToString(", "))
        return last!!
    }

    private fun rpcHost() = redactUrl(rpcUrl)

    /** p50 / p95 until BASIC and PAYOUTS; the history is cancelled, as when the user leaves the screen. */
    @Test fun firstStages() = runBlocking {
        live()
        assumeTrue(System.getenv("STAKEHEALTH_SKIP_HISTORY") == "1")
        for ((name, address) in listOf("vote" to vote, "wallet" to wallet)) {
            val basic = mutableListOf<Long>()
            val payouts = mutableListOf<Long>()
            var limited = 0
            repeat(runs) {
                // A person checks one address, not ten in a row: let the rate-limit window pass, outside the timing.
                if (runs > 1) kotlinx.coroutines.delay(11_000)
                val client = recommendedClient()
                val rpc = SolanaRpc(rpcUrl, client)
                val t0 = System.nanoTime()
                val reached = kotlinx.coroutines.CompletableDeferred<Unit>()
                val job = launch(kotlinx.coroutines.Dispatchers.Default) {
                    Repository(rpc, CoinGecko(client)).check(address, onPartial = { part ->
                        val ms = (System.nanoTime() - t0) / 1_000_000
                        val rewards = when (part) { is CheckResult.Wallet -> part.report.rewardsKnown && part.report.stage != ReportStage.BASIC; is CheckResult.Vote -> part.validator.validator.commission?.lastPayout != null }
                        if (!rewards && basic.size == it) basic += ms
                        if (rewards && reached.complete(Unit)) payouts += ms
                    })
                    reached.complete(Unit)
                }
                reached.await()
                println("$name run ${it + 1}: ${basic.lastOrNull()} / ${payouts.lastOrNull()} ms, requests ${rpc.requestCount}, 429s ${rpc.rateLimitedCount}")
                job.cancelAndJoin()
                limited += rpc.rateLimitedCount
            }
            println("=== ${rpcHost()} $name runs=$runs 429s=$limited BASIC p50/p95 ${percentile(basic, 50)}/${percentile(basic, 95)} ms; PAYOUTS read ${payouts.size}, p50/p95 ${percentile(payouts, 50)}/${percentile(payouts, 95)} ms; all $payouts")
        }
    }

    @Test fun walletReport() = runBlocking {
        live()
        val r = (measure(wallet) as CheckResult.Wallet).report
        println("epoch ${r.epoch} slot index ${r.slotIndex} slot time ${r.slotTimeMs} ms rewardsKnown=${r.rewardsKnown} SOL/USD=${r.solUsd} cluster ${r.cluster}")
        r.stakeAccounts.forEach { s ->
            println("stake ${s.account.pubkey} -> ${s.account.voter} ${sol(s.lamports)} SOL score=${s.health.score} flags=${s.health.flags} shown=${s.displayedBps} rewards=${s.rewards}")
        }
        r.validators.forEach { v -> print(v) }
        r.warnings.forEach { println("warning: $it") }
        assertTrue(r.stakeAccounts.isNotEmpty())
        assertTrue(r.stage == ReportStage.FULL)
    }

    @Test fun togglingValidatorIsFound() = runBlocking {
        live()
        val v = (measure(vote) as CheckResult.Vote).validator
        print(v.validator)
        v.warnings.forEach { println("warning: $it") }
        val c = v.validator.commission!!
        assertTrue("charged ${c.lastChargedBps}", c.lastChargedBps == 10_000)
        assertTrue("pattern ${c.pattern}", c.pattern?.confirmedByPayout == true)
    }

    @Test fun validatorNames() = runBlocking {
        live()
        val rpc = SolanaRpc(rpcUrl, recommendedClient())
        val t0 = System.nanoTime()
        val d = ValidatorDirectory(rpc, null).load()
        println("directory: ${d.entries.size} validators, ${d.names.size} with a name, ${(System.nanoTime() - t0) / 1_000_000} ms")
        println("found: " + d.search("cogent").map { it.name to it.vote })
        assertTrue(d.names.size > d.entries.size / 2)
    }

    private fun print(v: ValidatorEntry) {
        val c = v.commission
        println("validator ${v.vote}: shown ${c?.displayedBps} charged ${c?.payouts?.map { "${it.epoch}:${it.chargedBps}" }} next ${c?.currentEpochBps}/${c?.nextEpochBps} changes ${v.history?.changes?.size} error=${v.error}")
        c?.evidence?.forEach { println("  $it") }
    }

    /**
     * Builds the real Deactivate transaction for an active stake account of the wallet (where it is the stake
     * authority) and simulates it with sigVerify=false. Nothing is signed or sent.
     */
    @Test fun deactivateTransactionSimulates() = runBlocking {
        live()
        val rpc = SolanaRpc(rpcUrl, recommendedClient())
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
