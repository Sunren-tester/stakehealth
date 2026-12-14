package app.stakehealth.seeker.data

import app.stakehealth.seeker.core.Base58
import app.stakehealth.seeker.core.Fixtures
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.json.JSONArray
import org.json.JSONObject
import java.util.Base64
import java.util.Collections
import java.util.concurrent.TimeUnit

val FAST_RETRY = RetryPolicy(maxRetries = 2, baseDelayMs = 1, maxDelayMs = 50)

fun testClient(): OkHttpClient = OkHttpClient.Builder().callTimeout(10, TimeUnit.SECONDS).build()

fun rpcResult(result: Any?): MockResponse =
    json(JSONObject().put("jsonrpc", "2.0").put("id", 1).put("result", result ?: JSONObject.NULL))

fun rpcError(code: Int, message: String): MockResponse =
    json(JSONObject().put("jsonrpc", "2.0").put("id", 1).put("error", JSONObject().put("code", code).put("message", message)))

fun json(o: Any): MockResponse = MockResponse().setHeader("Content-Type", "application/json").setBody(o.toString())

/**
 * A MockWebServer serving JSON-RPC on `/rpc` (routed by method) and CoinGecko / GeckoTerminal on
 * `/cg` and `/gt`. Handlers can be replaced per test; every request is recorded.
 */
class MockChain : AutoCloseable {
    val server = MockWebServer()
    val rpcMethods: MutableList<String> = Collections.synchronizedList(mutableListOf())
    val rpcBodies: MutableList<JSONObject> = Collections.synchronizedList(mutableListOf())
    val httpPaths: MutableList<String> = Collections.synchronizedList(mutableListOf())

    /** method -> (params) -> response */
    val rpc = HashMap<String, (JSONArray) -> MockResponse>()

    /** path prefix -> response */
    val http = LinkedHashMap<String, (String) -> MockResponse>()

    init {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                if (path.startsWith("/rpc")) {
                    val body = JSONObject(request.body.readUtf8())
                    val m = body.getString("method")
                    rpcMethods += m
                    rpcBodies += body
                    val h = rpc[m] ?: return rpcError(-32601, "Method not found: $m")
                    return h(body.optJSONArray("params") ?: JSONArray())
                }
                httpPaths += path
                val h = http.entries.firstOrNull { path.startsWith(it.key) }?.value
                    ?: return MockResponse().setResponseCode(404).setBody("{}")
                return h(path)
            }
        }
        server.start()
    }

    fun url(path: String) = server.url(path).toString().removeSuffix("/")

    fun solanaRpc() = SolanaRpc(url("/rpc"), testClient(), retry = FAST_RETRY)
    fun gecko() = CoinGecko(testClient(), url("/cg"), url("/gt"), retry = FAST_RETRY)

    override fun close() = server.shutdown()
}

/** Shared fixture world: wallet with 3 stake accounts, one delegated to the rugging validator. */
object World {
    const val RUGGER = "5AC692spnjbegP7ttCXJEzUe8S81sLYsqJd8Ae6Zv1xU"
    const val RUGGER_WITHDRAWER = "mAjUnn5gtF4wWkMMRSKpaYntZmdFas9eRVGs8Uxr9uu"
    const val COGENT = "CogentC52e7kktFfWHwsqSmr8LiS1yAtfqhHcftCPcBJ"
    const val HELIUS = "he1iusunGwqrNtafDtLdhsUQDFvo13z9sUa36PauBtk"
    const val DELINQ = "49DJjUX3cwFvaZD5rCAwubiz7qdRWDez9xmB381XdHru"
    const val BIG = "BigVa1idator1111111111111111111111111111111"
    const val JITOSOL = "J1toso1uCk3RLmjorhTtrVwY9HJ7X8V9yYac6Y7kGCPn"
    const val USDC = "EPjFWdd5AufqSSqeM2qN1xzybapC8G4wEGGkZwyTDt1v"
    const val EPOCH = 1108L
    const val SLOT = 478_733_560L

    /** Fixture stake accounts; the first (Cogent) is re-delegated to [RUGGER]. */
    val stakeAccounts: JSONArray by lazy {
        val arr = Fixtures.arr("stake_accounts.json")
        val first = arr.getJSONObject(0).getJSONObject("account")
        val data = Base64.getDecoder().decode(first.getJSONArray("data").getString(0))
        Base58.decode(RUGGER).copyInto(data, 124)
        first.put("data", JSONArray().put(Base64.getEncoder().encodeToString(data)).put("base64"))
        arr
    }

    val wallet: String by lazy {
        val data = Base64.getDecoder().decode(stakeAccounts.getJSONObject(0).getJSONObject("account").getJSONArray("data").getString(0))
        Base58.encode(data.copyOfRange(12, 44))
    }

    val stakePubkeys: List<String> by lazy { (0 until stakeAccounts.length()).map { stakeAccounts.getJSONObject(it).getString("pubkey") } }

    private fun vote(vote: String, commission: Int, stake: Long, credits: Long) = JSONObject()
        .put("votePubkey", vote).put("nodePubkey", "Node$vote").put("commission", commission)
        .put("activatedStake", stake).put("epochVoteAccount", true)
        .put("epochCredits", JSONArray().put(JSONArray(listOf(EPOCH - 2, 1000, 0))).put(JSONArray(listOf(EPOCH - 1, 1000 + credits, 1000))).put(JSONArray(listOf(EPOCH, 5000 + credits, 1000 + credits))))

    val voteAccounts: JSONObject
        get() = JSONObject()
            .put(
                "current",
                JSONArray()
                    .put(vote(BIG, 5, 1_000_000_000_000_000, 400_000_000_000))
                    .put(vote(RUGGER, 0, 10_000_000_000_000, 4_000_000))
                    .put(vote(COGENT, 5, 10_000_000_000_000, 4_000_000))
                    .put(vote(HELIUS, 0, 10_000_000_000_000, 4_000_000)),
            )
            .put("delinquent", JSONArray().put(vote(DELINQ, 7, 10_000_000_000_000, 0)))

    /** Legacy-layout vote account whose withdrawer is the vote key itself (no signatures served). */
    fun legacyVoteData(vote: String, commission: Int): String {
        val d = ByteArray(200)
        d[0] = 2
        Base58.decode(vote).copyInto(d, 4)
        Base58.decode(vote).copyInto(d, 36)
        d[68] = commission.toByte()
        return Base64.getEncoder().encodeToString(d)
    }

    val txsBySignature: Map<String, JSONObject> by lazy {
        val txs = Fixtures.arr("update_commission_txs.json")
        (0 until txs.length()).map { txs.getJSONObject(it) }
            .associateBy { it.getJSONObject("transaction").getJSONArray("signatures").getString(0) }
    }

    fun tokenAccount(mint: String, amount: String, decimals: Int, pubkey: String) = JSONObject()
        .put("pubkey", pubkey)
        .put(
            "account",
            JSONObject().put(
                "data",
                JSONObject().put("program", "spl-token").put(
                    "parsed",
                    JSONObject().put("type", "account").put(
                        "info",
                        JSONObject().put("mint", mint).put("owner", wallet).put(
                            "tokenAmount",
                            JSONObject().put("amount", amount).put("decimals", decimals),
                        ),
                    ),
                ),
            ),
        )

    /** Installs handlers for a healthy report run. */
    fun install(c: MockChain) {
        c.rpc["getEpochInfo"] = {
            rpcResult(JSONObject().put("epoch", EPOCH).put("slotIndex", SLOT - EPOCH * 432_000).put("slotsInEpoch", 432_000).put("absoluteSlot", SLOT))
        }
        c.rpc["getVoteAccounts"] = { rpcResult(voteAccounts) }
        c.rpc["getInflationRate"] = { rpcResult(JSONObject().put("total", 0.0418).put("validator", 0.0418).put("foundation", 0.0).put("epoch", EPOCH)) }
        c.rpc["getSupply"] = {
            rpcResult(JSONObject().put("context", JSONObject().put("slot", SLOT)).put("value", JSONObject().put("total", 600_000_000_000_000_000L).put("circulating", 1).put("nonCirculating", 1)))
        }
        // Two 60 s samples: 150 + 160 slots -> 120 s * 1000 / 310 = 387 ms per slot.
        c.rpc["getRecentPerformanceSamples"] = {
            rpcResult(
                JSONArray()
                    .put(JSONObject().put("slot", SLOT).put("numSlots", 150).put("numTransactions", 1).put("samplePeriodSecs", 60))
                    .put(JSONObject().put("slot", SLOT - 150).put("numSlots", 160).put("numTransactions", 1).put("samplePeriodSecs", 60)),
            )
        }
        c.rpc["getProgramAccounts"] = { p ->
            val dataless = p.getJSONObject(1).has("dataSlice")
            rpcResult(
                if (dataless) {
                    JSONArray(stakePubkeys.map { JSONObject().put("pubkey", it) })
                } else {
                    stakeAccounts
                },
            )
        }
        c.rpc["getInflationReward"] = { p ->
            val addrs = p.getJSONArray(0)
            rpcResult(
                JSONArray((0 until addrs.length()).map { i ->
                    val rugged = addrs.getString(i) == stakePubkeys[0]
                    JSONObject().put("epoch", EPOCH - 1).put("effectiveSlot", 478_656_001).put("amount", if (rugged) 0 else 1_500_000)
                        .put("postBalance", 12_000_000_000).put("commission", if (rugged) 100 else 5)
                }),
            )
        }
        c.rpc["getAccountInfo"] = getAccountInfo@{ p ->
            val key = p.getString(0)
            // The wallet is a plain system account with no data; everything else here is a vote account.
            if (key == wallet) {
                return@getAccountInfo rpcResult(
                    JSONObject().put("context", JSONObject().put("slot", SLOT))
                        .put("value", JSONObject().put("data", JSONArray().put("").put("base64")).put("lamports", 5).put("owner", "11111111111111111111111111111111")),
                )
            }
            val data = if (key == RUGGER) {
                Fixtures.obj("vote_account_5AC692sp.json").getJSONObject("value").getJSONArray("data").getString(0)
            } else {
                legacyVoteData(key, 5)
            }
            rpcResult(JSONObject().put("context", JSONObject().put("slot", SLOT)).put("value", JSONObject().put("data", JSONArray().put(data).put("base64")).put("lamports", 1).put("owner", app.stakehealth.seeker.core.VOTE_PROGRAM_ID)))
        }
        c.rpc["getSignaturesForAddress"] = { p ->
            rpcResult(if (p.getString(0) == RUGGER_WITHDRAWER) Fixtures.arr("withdrawer_signatures.json") else JSONArray())
        }
        c.rpc["getTransaction"] = { p -> rpcResult(txsBySignature[p.getString(0)]) }
        c.rpc["getTokenAccountsByOwner"] = { p ->
            val program = p.getJSONObject(1).getString("programId")
            val value = if (program == TOKEN_PROGRAM_ID) {
                JSONArray()
                    .put(tokenAccount(JITOSOL, "10000000000", 9, "TokA"))
                    .put(tokenAccount(USDC, "25000000", 6, "TokB"))
                    .put(tokenAccount("EmptyMint1111111111111111111111111111111111", "0", 6, "TokC"))
            } else {
                JSONArray()
            }
            rpcResult(JSONObject().put("context", JSONObject().put("slot", SLOT)).put("value", value))
        }
        c.http["/cg/simple/price"] = { json(JSONObject().put("solana", JSONObject().put("usd", 59.55))) }
        c.http["/gt/networks/solana/tokens/multi/"] = { json(Fixtures.obj("data/gt_multi.json")) }
        c.http["/gt/networks/solana/tokens/$JITOSOL/pools"] = { json(Fixtures.obj("data/gt_pools_jitosol.json")) }
    }
}
