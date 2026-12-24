package app.stakehealth.seeker.data

import app.stakehealth.seeker.core.StakeAccount
import app.stakehealth.seeker.core.Validator
import app.stakehealth.seeker.core.parseStake
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.math.BigDecimal
import java.util.Base64
import java.util.concurrent.atomic.AtomicLong

const val DEFAULT_RPC_URL = "https://api.mainnet-beta.solana.com"

/** `getGenesisHash` of mainnet-beta. */
const val MAINNET_GENESIS_HASH = "5eykt4UsFv8P8NJdTREpY1vzqKqZKvdpKuc147dw2N9d"
const val STAKE_PROGRAM_ID = "Stake11111111111111111111111111111111111111"
const val TOKEN_PROGRAM_ID = "TokenkegQfeZyiNwAJbNbGKPFXCWuBvf9Ss623VQ5DA"
const val TOKEN_2022_PROGRAM_ID = "TokenzQdBNbLqP5VEhdkAS6EPFLC1PHnBqCXEpPxuEb"

/** `getInflationReward` accepts at most this many addresses per call. */
const val INFLATION_REWARD_BATCH = 32

/** Errors from [SolanaRpc]. Messages never contain the RPC URL (it may carry an API key). */
sealed class RpcError(message: String, cause: Throwable? = null) : Exception(message, cause) {
    /** HTTP 429 persisted through all retries. */
    class RateLimited(val retryAfterMs: Long?) : RpcError("RPC rate limit (HTTP 429)")

    /** -32017: the epoch's rewards are still being paid; rewards are unknown, not zero. */
    class RewardsPeriodActive(message: String) : RpcError(message)

    /** -32001 (and kin): data for that slot/epoch was cleaned up by this node. */
    class Pruned(message: String) : RpcError(message)

    class Other(val code: Int, val msg: String) : RpcError("RPC error $code: $msg")

    /** Transport failure, non-JSON body, or non-retryable HTTP status. */
    class Network(message: String, cause: Throwable? = null) : RpcError(message, cause)
}

data class EpochInfo(val epoch: Long, val slotIndex: Long, val slotsInEpoch: Long, val absoluteSlot: Long)

/** One entry of `getVoteAccounts` (current or delinquent list). */
data class VoteAccountInfo(
    val votePubkey: String,
    val nodePubkey: String,
    /** Displayed inflation commission in basis points. */
    val commissionBps: Int,
    val activatedStake: ULong,
    /** `[epoch, credits, prevCredits]` triples. */
    val epochCredits: List<Triple<Long, Long, Long>>,
    val delinquent: Boolean,
) {
    /** Credits earned in [epoch] (credits − prev of that entry), 0 when absent. */
    fun creditsIn(epoch: Long): ULong =
        epochCredits.firstOrNull { it.first == epoch }?.let { (it.second - it.third).coerceAtLeast(0).toULong() } ?: 0uL

    /** Gross reward of [epoch] in lamports (credits are lamports since epoch 1065); null when there is no entry. */
    fun grossLamports(epoch: Long): Long? =
        epochCredits.firstOrNull { it.first == epoch }?.let { (it.second - it.third).coerceAtLeast(0) }

    /** Core [Validator] scored on the last full epoch (`currentEpoch - 1`). */
    fun toValidator(currentEpoch: Long) =
        Validator(votePubkey, delinquent, activatedStake, creditsIn(currentEpoch - 1))
}

/** A stake account as fetched: decoded state plus its total balance. */
data class FetchedStake(val account: StakeAccount, val lamports: ULong)

/** `getInflationReward` entry; null entries in results mean "no reward". */
data class InflationReward(val epoch: Long, val effectiveSlot: Long, val amount: ULong, val postBalance: ULong)

/** An account as returned by `getAccountInfo` (base64). */
class RawAccount(val owner: String, val data: ByteArray, val lamports: ULong = 0uL)

/** One `getRecentPerformanceSamples` entry (a ~60 s window). */
data class PerformanceSample(val slot: Long, val numSlots: Long, val numTransactions: Long, val samplePeriodSecs: Long)

/**
 * Measured average slot time in milliseconds over [samples]: total seconds × 1000 / total slots.
 * Null when there is nothing usable (no slots).
 */
fun averageSlotMillis(samples: List<PerformanceSample>): Long? {
    val ok = samples.filter { it.numSlots > 0 && it.samplePeriodSecs > 0 }
    val slots = ok.sumOf { it.numSlots }
    if (slots <= 0) return null
    return ok.sumOf { it.samplePeriodSecs } * 1000 / slots
}

data class LatestBlockhash(val blockhash: String, val lastValidBlockHeight: Long)

/** `simulateTransaction` outcome; [err] is the JSON of the transaction error, null on success. */
data class SimulationResult(val err: String?, val logs: List<String>, val unitsConsumed: Long?) {
    val ok: Boolean get() = err == null

    /** Short human-readable reason: the error plus the last program log line, if any. */
    val reason: String?
        get() = err?.let { e -> logs.lastOrNull { it.isNotBlank() }?.let { "$e ($it)" } ?: e }
}

data class SignatureStatus(val confirmationStatus: String?, val err: String?) {
    val confirmed: Boolean get() = err == null && (confirmationStatus == "confirmed" || confirmationStatus == "finalized")
}

data class SignatureInfo(val signature: String, val slot: Long, val blockTime: Long?, val failed: Boolean)

/** A non-closed SPL token account balance (jsonParsed). */
data class TokenBalance(
    val account: String,
    val mint: String,
    val rawAmount: BigDecimal,
    val decimals: Int,
    /** Owning token program ([TOKEN_PROGRAM_ID] or [TOKEN_2022_PROGRAM_ID]); empty if unknown. */
    val programId: String = "",
) {
    val uiAmount: BigDecimal get() = rawAmount.movePointLeft(decimals)
}

/**
 * Minimal Solana JSON-RPC client over OkHttp + org.json.
 *
 * At most [maxConcurrency] requests are in flight; HTTP 429 / 5xx / network failures are retried
 * with backoff (honoring `Retry-After`) per [retry]. The URL is never logged or put in messages.
 *
 * Give [client] a read timeout of at least ~45 s: on the public endpoint `getInflationReward` takes
 * 8–30 s (OkHttp's 10 s default makes it time out). See [recommendedClient].
 */
class SolanaRpc private constructor(
    private val url: String,
    private val http: RetryingHttp,
    private val pacers: Map<String, Pacer>,
    private val cache: CacheUse?,
) {
    constructor(
        url: String,
        client: OkHttpClient,
        maxConcurrency: Int = 6,
        retry: RetryPolicy = RetryPolicy(),
        /** Limits per method, retries included. Null: the shared [PUBLIC_RPC_LIMITS] for the public endpoint, none for others. */
        limits: Map<String, RateLimit>? = null,
    ) : this(
        url,
        RetryingHttp(client, maxConcurrency, retry),
        limits?.mapValues { (_, l) -> Pacer(l) } ?: if (url == DEFAULT_RPC_URL) PUBLIC_RPC_PACERS else emptyMap(),
        null,
    )

    private val ids = AtomicLong()

    /** The same connection, limits and pacing, using [cache] for its answers. */
    fun withCache(cache: CacheUse): SolanaRpc = SolanaRpc(url, http, pacers, cache)

    /** HTTP requests sent, including retries. */
    val requestCount: Int get() = http.requests.get()

    /** HTTP 429 responses received (retried or not). */
    val rateLimitedCount: Int get() = http.rateLimited.get()

    /** Scheme and host of the endpoint, safe to display. */
    val endpointLabel: String get() = redactUrl(url)

    /** Tells endpoints apart in cache keys, which are stored hashed only. May contain an API key: never display it. */
    internal val cacheId: String get() = url

    override fun toString() = "SolanaRpc(${redactUrl(url)})"

    /**
     * Raw call: returns the `result` member (JSONObject, JSONArray, number, or [JSONObject.NULL]).
     * [final]: a non-null answer can never change, so a saved one is used instead of asking again.
     */
    suspend fun call(method: String, params: JSONArray = JSONArray(), final: Boolean = false): Any {
        val key = "$url|$method|$params"
        cache?.read(key, final)?.let { saved -> runCatching { return JSONObject(saved).get("result") } }
        if (cache?.offline == true) throw RpcError.Network("$method: $NOT_CACHED")
        val body = JSONObject()
            .put("jsonrpc", "2.0")
            .put("id", ids.incrementAndGet())
            .put("method", method)
            .put("params", params)
            .toString()
            .toRequestBody(JSON)
        val text = try {
            http.fetch(Request.Builder().url(url).post(body).build(), pacers[method])
        } catch (e: HttpStatusException) {
            throw if (e.code == 429) RpcError.RateLimited(e.retryAfterMs) else RpcError.Network("$method: HTTP ${e.code}")
        } catch (e: IOException) {
            throw RpcError.Network("$method: ${e.message}", e)
        }
        val obj = try {
            JSONObject(text)
        } catch (e: JSONException) {
            throw RpcError.Network("$method: response is not JSON")
        }
        obj.optJSONObject("error")?.let { throw mapError(it) }
        if (!obj.has("result")) throw RpcError.Network("$method: no result")
        val result = obj.get("result")
        if (cache != null && !(final && result == JSONObject.NULL)) cache.save(key, text, final)
        return result
    }

    /** Hash of the cluster's first block: tells mainnet from devnet, testnet and private clusters. */
    suspend fun getGenesisHash(): String = call("getGenesisHash") as? String ?: throw RpcError.Network("getGenesisHash: unexpected answer")

    suspend fun getEpochInfo(): EpochInfo {
        val r = call("getEpochInfo") as JSONObject
        return EpochInfo(r.getLong("epoch"), r.getLong("slotIndex"), r.getLong("slotsInEpoch"), r.getLong("absoluteSlot"))
    }

    suspend fun getVoteAccounts(): List<VoteAccountInfo> {
        val r = call("getVoteAccounts") as JSONObject
        fun parse(arr: JSONArray?, delinquent: Boolean) = arr.objects().map { v ->
            val credits = v.optJSONArray("epochCredits").arrays().mapNotNull { e ->
                if (e.length() < 3) null else Triple(e.getLong(0), e.getLong(1), e.getLong(2))
            }
            VoteAccountInfo(
                votePubkey = v.getString("votePubkey"),
                nodePubkey = v.optString("nodePubkey"),
                // Older nodes return only whole percent.
                commissionBps = v.optInt("inflationRewardsCommissionBps", v.optInt("commission") * 100),
                activatedStake = v.optString("activatedStake", "0").toULongOrNull() ?: 0uL,
                epochCredits = credits,
                delinquent = delinquent,
            )
        }
        return parse(r.optJSONArray("current"), false) + parse(r.optJSONArray("delinquent"), true)
    }

    /**
     * Stake accounts where [wallet] is the staker (offset 12) or the withdrawer (offset 44), merged by
     * pubkey. Accounts that do not decode (uninitialized, rewards pool) are dropped.
     */
    suspend fun getStakeAccounts(wallet: String): List<FetchedStake> {
        val byPubkey = LinkedHashMap<String, FetchedStake>()
        for (offset in listOf(12, 44)) {
            (call("getProgramAccounts", stakeQuery(wallet, offset, dataless = false)) as JSONArray).objects().forEach { e ->
                val pubkey = e.getString("pubkey")
                if (pubkey in byPubkey) return@forEach
                val acc = e.getJSONObject("account")
                val data = Base64.getDecoder().decode(acc.getJSONArray("data").getString(0))
                val stake = parseStake(pubkey, data) ?: return@forEach
                byPubkey[pubkey] = FetchedStake(stake, acc.optString("lamports", "0").toULongOrNull() ?: 0uL)
            }
        }
        return byPubkey.values.toList()
    }

    /**
     * Number of distinct stake accounts with [wallet] as staker or withdrawer, without downloading their
     * data (`dataSlice` length 0), so a pool/custodian wallet can be rejected cheaply.
     */
    suspend fun countStakeAccounts(wallet: String): Int =
        listOf(12, 44).flatMap { offset ->
            (call("getProgramAccounts", stakeQuery(wallet, offset, dataless = true)) as JSONArray).objects().map { it.getString("pubkey") }
        }.toSet().size

    private fun stakeQuery(wallet: String, offset: Int, dataless: Boolean): JSONArray {
        val cfg = JSONObject().put("encoding", "base64").put(
            "filters",
            JSONArray().put(JSONObject().put("memcmp", JSONObject().put("offset", offset).put("bytes", wallet))),
        )
        if (dataless) cfg.put("dataSlice", JSONObject().put("offset", 0).put("length", 0))
        return JSONArray().put(STAKE_PROGRAM_ID).put(cfg)
    }

    /**
     * Rewards for [addresses] in [epoch] (null = previous epoch), batched by [INFLATION_REWARD_BATCH].
     * Result is aligned with [addresses]; a null entry means no reward was paid.
     * Throws [RpcError.RewardsPeriodActive] early in an epoch and [RpcError.Pruned] for old epochs.
     */
    suspend fun getInflationReward(addresses: List<String>, epoch: Long? = null): List<InflationReward?> =
        addresses.chunked(INFLATION_REWARD_BATCH).flatMap { chunk ->
            val cfg = JSONObject()
            if (epoch != null) cfg.put("epoch", epoch)
            // Payouts of a named epoch are final: while they are being paid the RPC answers with an error instead.
            val r = call("getInflationReward", JSONArray().put(JSONArray(chunk)).put(cfg), final = epoch != null) as JSONArray
            (0 until chunk.size).map { i ->
                r.optJSONObject(i)?.let {
                    InflationReward(
                        epoch = it.optLong("epoch"),
                        effectiveSlot = it.optLong("effectiveSlot"),
                        amount = it.optString("amount", "0").toULongOrNull() ?: 0uL,
                        postBalance = it.optString("postBalance", "0").toULongOrNull() ?: 0uL,
                    )
                }
            }
        }

    /** Most recent performance samples (newest first), up to [limit] (max 720). */
    suspend fun getRecentPerformanceSamples(limit: Int = 10): List<PerformanceSample> {
        val r = call("getRecentPerformanceSamples", JSONArray().put(limit)) as JSONArray
        return r.objects().map {
            PerformanceSample(
                slot = it.optLong("slot"),
                numSlots = it.optLong("numSlots"),
                numTransactions = it.optLong("numTransactions"),
                samplePeriodSecs = it.optLong("samplePeriodSecs"),
            )
        }
    }

    /** Raw account data (base64-decoded), or null if the account does not exist. */
    suspend fun getAccountData(pubkey: String): ByteArray? = getAccount(pubkey)?.data

    /** Owner program and raw data of [pubkey], or null if the account does not exist. */
    suspend fun getAccount(pubkey: String): RawAccount? {
        val r = call("getAccountInfo", JSONArray().put(pubkey).put(JSONObject().put("encoding", "base64"))) as JSONObject
        val value = r.optJSONObject("value") ?: return null
        return RawAccount(
            owner = value.optString("owner"),
            data = Base64.getDecoder().decode(value.getJSONArray("data").getString(0)),
            lamports = value.optString("lamports", "0").toULongOrNull() ?: 0uL,
        )
    }

    /** Raw data of many accounts (100 per call); accounts that do not exist are absent. */
    suspend fun getAccountsData(pubkeys: List<String>): Map<String, ByteArray> {
        val out = HashMap<String, ByteArray>()
        for (chunk in pubkeys.distinct().chunked(100)) {
            val r = call("getMultipleAccounts", JSONArray().put(JSONArray(chunk)).put(JSONObject().put("encoding", "base64"))) as JSONObject
            val values = r.optJSONArray("value") ?: throw RpcError.Network("getMultipleAccounts: no value")
            chunk.forEachIndexed { i, key ->
                values.optJSONObject(i)?.optJSONArray("data")?.optString(0)?.let { out[key] = Base64.getDecoder().decode(it) }
            }
        }
        return out
    }

    /** Current block height (commitment `confirmed`), to tell whether a blockhash has expired. */
    suspend fun getBlockHeight(): Long =
        (call("getBlockHeight", JSONArray().put(JSONObject().put("commitment", "confirmed"))) as Number).toLong()

    /** Newest-first signatures for [address]. */
    suspend fun getSignaturesForAddress(address: String, limit: Int): List<SignatureInfo> {
        val r = call("getSignaturesForAddress", JSONArray().put(address).put(JSONObject().put("limit", limit))) as JSONArray
        return r.objects().map {
            SignatureInfo(
                signature = it.getString("signature"),
                slot = it.getLong("slot"),
                blockTime = if (it.has("blockTime") && !it.isNull("blockTime")) it.getLong("blockTime") else null,
                failed = it.has("err") && !it.isNull("err"),
            )
        }
    }

    /** `getTransaction` with `jsonParsed`, versions up to 1 (in use on mainnet); null if not found. */
    suspend fun getTransactionParsed(signature: String): JSONObject? {
        val cfg = JSONObject().put("encoding", "jsonParsed").put("maxSupportedTransactionVersion", 1)
        return call("getTransaction", JSONArray().put(signature).put(cfg), final = true) as? JSONObject
    }

    /** Token accounts of [owner] under [programId] (Token or Token-2022), jsonParsed. */
    suspend fun getTokenAccountsByOwner(owner: String, programId: String): List<TokenBalance> {
        val params = JSONArray().put(owner).put(JSONObject().put("programId", programId)).put(JSONObject().put("encoding", "jsonParsed"))
        val r = call("getTokenAccountsByOwner", params) as JSONObject
        return r.optJSONArray("value").objects().mapNotNull { e ->
            val info = e.optJSONObject("account")?.optJSONObject("data")?.optJSONObject("parsed")?.optJSONObject("info")
                ?: return@mapNotNull null
            val amt = info.optJSONObject("tokenAmount") ?: return@mapNotNull null
            TokenBalance(
                account = e.getString("pubkey"),
                mint = info.getString("mint"),
                rawAmount = amt.optString("amount", "0").toBigDecimalOrNull() ?: BigDecimal.ZERO,
                decimals = amt.optInt("decimals"),
                programId = programId,
            )
        }
    }

    /**
     * SKR staked by [owner] in the SKR staking program (all Guardians), in SKR. `getProgramAccounts` on the
     * user-stake accounts (size + owner filter), then one `getMultipleAccounts` for their config share price.
     */
    suspend fun getSkrStaked(owner: String): BigDecimal {
        val cfg = JSONObject().put("encoding", "base64").put(
            "filters",
            JSONArray()
                .put(JSONObject().put("dataSize", SkrStaking.USER_STAKE_SIZE))
                .put(JSONObject().put("memcmp", JSONObject().put("offset", SkrStaking.OWNER_OFFSET).put("bytes", owner))),
        )
        val stakes = (call("getProgramAccounts", JSONArray().put(SKR_STAKING_PROGRAM_ID).put(cfg)) as JSONArray).objects().mapNotNull { e ->
            val data = e.optJSONObject("account")?.optJSONArray("data")?.optString(0) ?: return@mapNotNull null
            SkrStaking.parseUserStake(Base64.getDecoder().decode(data))
        }
        if (stakes.isEmpty()) return BigDecimal.ZERO
        val configs = stakes.map { it.config }.distinct()
        val r = call("getMultipleAccounts", JSONArray().put(JSONArray(configs)).put(JSONObject().put("encoding", "base64"))) as JSONObject
        val values = r.optJSONArray("value") ?: JSONArray()
        val prices = configs.mapIndexedNotNull { i, c ->
            val data = values.optJSONObject(i)?.optJSONArray("data")?.optString(0) ?: return@mapIndexedNotNull null
            SkrStaking.parseSharePrice(Base64.getDecoder().decode(data))?.let { c to it }
        }.toMap()
        return stakes.fold(BigDecimal.ZERO) { a, s ->
            val price = prices[s.config] ?: throw IOException("SKR staking config unreadable")
            a + SkrStaking.stakedSkr(s.shares, price)
        }
    }

    /**
     * Token-2022 group membership of [mints]: mint -> group address from the `tokenGroupMember` extension
     * (`getMultipleAccounts`, jsonParsed, 100 per call). Mints without the extension are absent.
     */
    suspend fun getTokenGroups(mints: List<String>): Map<String, String> {
        val out = HashMap<String, String>()
        for (chunk in mints.distinct().chunked(100)) {
            val params = JSONArray().put(JSONArray(chunk)).put(JSONObject().put("encoding", "jsonParsed"))
            val r = call("getMultipleAccounts", params) as JSONObject
            val values = r.optJSONArray("value") ?: continue
            chunk.forEachIndexed { i, mint ->
                val exts = values.optJSONObject(i)?.optJSONObject("data")?.optJSONObject("parsed")
                    ?.optJSONObject("info")?.optJSONArray("extensions") ?: return@forEachIndexed
                for (j in 0 until exts.length()) {
                    val e = exts.optJSONObject(j) ?: continue
                    if (e.optString("extension") == "tokenGroupMember") {
                        e.optJSONObject("state")?.optString("group")?.takeIf { it.isNotEmpty() }?.let { out[mint] = it }
                    }
                }
            }
        }
        return out
    }

    /** Fresh blockhash (commitment `confirmed`) and the last block height at which it is valid. */
    suspend fun getLatestBlockhash(): LatestBlockhash {
        val r = call("getLatestBlockhash", JSONArray().put(JSONObject().put("commitment", "confirmed"))) as JSONObject
        val v = r.getJSONObject("value")
        return LatestBlockhash(v.getString("blockhash"), v.optLong("lastValidBlockHeight"))
    }

    /**
     * `simulateTransaction` of a base64 wire transaction with `sigVerify=false` and
     * `replaceRecentBlockhash=true` (so an unsigned transaction can be checked).
     */
    suspend fun simulateTransaction(tx: ByteArray): SimulationResult {
        val cfg = JSONObject()
            .put("encoding", "base64")
            .put("sigVerify", false)
            .put("replaceRecentBlockhash", true)
            .put("commitment", "confirmed")
        val r = call("simulateTransaction", JSONArray().put(Base64.getEncoder().encodeToString(tx)).put(cfg)) as JSONObject
        val v = r.getJSONObject("value")
        val err = if (v.has("err") && !v.isNull("err")) v.get("err").toString() else null
        val logs = v.optJSONArray("logs")?.let { a -> (0 until a.length()).map { a.optString(it) } }.orEmpty()
        val units = if (v.has("unitsConsumed") && !v.isNull("unitsConsumed")) v.getLong("unitsConsumed") else null
        return SimulationResult(err, logs, units)
    }

    /** Status of [signature]: null while unknown to the node. */
    suspend fun getSignatureStatus(signature: String): SignatureStatus? {
        val params = JSONArray().put(JSONArray().put(signature)).put(JSONObject().put("searchTransactionHistory", false))
        val r = call("getSignatureStatuses", params) as JSONObject
        val s = r.optJSONArray("value")?.optJSONObject(0) ?: return null
        return SignatureStatus(
            confirmationStatus = if (s.isNull("confirmationStatus")) null else s.optString("confirmationStatus"),
            err = if (s.has("err") && !s.isNull("err")) s.get("err").toString() else null,
        )
    }

    private fun mapError(e: JSONObject): RpcError {
        val code = e.optInt("code")
        val msg = e.optString("message")
        return when (code) {
            -32017 -> RpcError.RewardsPeriodActive(msg)
            -32001, -32004, -32007, -32009, -32011 -> RpcError.Pruned("$code: $msg")
            429, -32429 -> RpcError.RateLimited(null)
            else -> RpcError.Other(code, msg)
        }
    }

    private companion object {
        val JSON = "application/json".toMediaType()
    }
}

/**
 * Limits of the free public endpoint per IP address, from its `x-ratelimit-method-limit` headers (read 2026-12-24:
 * 10 `getTransaction` and 5 `getInflationReward` per about 10 s). Bursts of 10 `getTransaction` calls were refused in a
 * live test, evenly spaced ones were not, so those are spaced.
 */
val PUBLIC_RPC_LIMITS: Map<String, RateLimit> = mapOf(
    "getTransaction" to RateLimit(1, 1_050),
    "getInflationReward" to RateLimit(5, 10_500),
)

/**
 * Pacers shared by every client of the public endpoint in this process: the limit is per IP address, so the report, the
 * background check and the unstake flow must not each spend it separately.
 */
private val PUBLIC_RPC_PACERS: Map<String, Pacer> by lazy { PUBLIC_RPC_LIMITS.mapValues { (_, l) -> Pacer(l) } }

/** OkHttp client tuned for public Solana RPC (slow `getInflationReward`) and GeckoTerminal. */
fun recommendedClient(): OkHttpClient = OkHttpClient.Builder()
    .connectTimeout(15, java.util.concurrent.TimeUnit.SECONDS)
    .readTimeout(60, java.util.concurrent.TimeUnit.SECONDS)
    .callTimeout(90, java.util.concurrent.TimeUnit.SECONDS)
    .build()

internal fun JSONArray?.objects(): List<JSONObject> =
    if (this == null) emptyList() else (0 until length()).mapNotNull { optJSONObject(it) }

internal fun JSONArray?.arrays(): List<JSONArray> =
    if (this == null) emptyList() else (0 until length()).mapNotNull { optJSONArray(it) }
