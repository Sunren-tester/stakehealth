package app.stakehealth.seeker.data

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.math.BigDecimal
import java.math.MathContext

const val WSOL_MINT = "So11111111111111111111111111111111111111112"

/** GeckoTerminal `tokens/multi` accepts up to 30 addresses. */
const val GECKO_MULTI_BATCH = 30

/** Market data for one token mint. Prices are decimal strings from the API, never routed through Double. */
data class LstInfo(
    val mint: String,
    val symbol: String?,
    val name: String?,
    /** Price of one token in SOL, from the largest pool pairing it with SOL/wSOL; null if no such pool. */
    val priceInSol: BigDecimal?,
    val priceUsd: BigDecimal?,
    /** Reserve (USD) of the SOL pool used for [priceInSol], or of the largest pool when there is no SOL pool. */
    val topPoolReserveUsd: BigDecimal?,
    val topPoolName: String?,
)

class GeckoError(message: String, cause: Throwable? = null) : Exception(message, cause)

/**
 * Keyless CoinGecko (simple price) and GeckoTerminal (Solana token pools) client.
 * Public limits are tight (~30 calls/min on GeckoTerminal), so concurrency defaults to 2 and 429 is retried.
 */
class CoinGecko private constructor(
    private val http: RetryingHttp,
    private val coingeckoBase: String,
    private val geckoTerminalBase: String,
    private val cache: CacheUse?,
) {
    constructor(
        client: OkHttpClient,
        coingeckoBase: String = "https://api.coingecko.com/api/v3",
        geckoTerminalBase: String = "https://api.geckoterminal.com/api/v2",
        maxConcurrency: Int = 2,
        retry: RetryPolicy = RetryPolicy(),
    ) : this(RetryingHttp(client, maxConcurrency, retry), coingeckoBase, geckoTerminalBase, null)

    /** The same connection and limits, using [cache] for its answers. */
    fun withCache(cache: CacheUse): CoinGecko = CoinGecko(http, coingeckoBase, geckoTerminalBase, cache)

    val requestCount: Int get() = http.requests.get()
    val rateLimitedCount: Int get() = http.rateLimited.get()

    /** SOL price in USD. */
    suspend fun solUsd(): BigDecimal {
        val o = get("$coingeckoBase/simple/price?ids=solana&vs_currencies=usd")
        return o.optJSONObject("solana")?.optString("usd")?.toBigDecimalOrNull()
            ?: throw GeckoError("simple/price: no solana.usd")
    }

    /** USD price of a Solana token by mint (CoinGecko `simple/token_price/solana`); null if CoinGecko has none. */
    suspend fun tokenUsd(mint: String): BigDecimal? {
        val o = get("$coingeckoBase/simple/token_price/solana?contract_addresses=$mint&vs_currencies=usd")
        val key = o.keys().asSequence().firstOrNull { it.equals(mint, ignoreCase = true) } ?: return null
        return o.optJSONObject(key)?.optString("usd")?.toBigDecimalOrNull()
    }

    /**
     * Symbol, name and prices for [mints]. One `tokens/multi` call per [GECKO_MULTI_BATCH] mints, then one
     * `pools` call per mint. With [solUsdHint], the pools call is skipped for mints whose token price is
     * clearly not 0.8–3 SOL (they cannot be an LST; their [LstInfo.priceInSol] stays null).
     * Mints GeckoTerminal does not know are absent from the result.
     */
    suspend fun lstInfo(mints: List<String>, solUsdHint: BigDecimal? = null): Map<String, LstInfo> = coroutineScope {
        val distinct = mints.distinct()
        val meta = distinct.chunked(GECKO_MULTI_BATCH).map { chunk ->
            async { tokensMulti(chunk) }
        }.awaitAll().fold(emptyMap<String, TokenMeta>()) { a, b -> a + b }

        meta.values.map { m ->
            async {
                val ratio = if (solUsdHint != null && solUsdHint.signum() > 0 && m.priceUsd != null) {
                    m.priceUsd.divide(solUsdHint, MC)
                } else {
                    null
                }
                val worthPools = ratio == null || (ratio >= BigDecimal("0.8") && ratio <= BigDecimal("3"))
                val pool = if (worthPools) topPools(m.mint) else null
                LstInfo(
                    mint = m.mint,
                    symbol = m.symbol,
                    name = m.name,
                    priceInSol = pool?.priceInSol,
                    priceUsd = pool?.priceUsd ?: m.priceUsd,
                    topPoolReserveUsd = pool?.reserveUsd,
                    topPoolName = pool?.name,
                )
            }
        }.awaitAll().associateBy { it.mint }
    }

    private data class TokenMeta(val mint: String, val symbol: String?, val name: String?, val priceUsd: BigDecimal?)

    private data class PoolPick(val name: String?, val priceInSol: BigDecimal?, val priceUsd: BigDecimal?, val reserveUsd: BigDecimal?)

    private suspend fun tokensMulti(mints: List<String>): Map<String, TokenMeta> {
        val o = get("$geckoTerminalBase/networks/solana/tokens/multi/${mints.joinToString(",")}")
        return o.optJSONArray("data").objects().mapNotNull { t ->
            val a = t.optJSONObject("attributes") ?: return@mapNotNull null
            val mint = a.optString("address").ifEmpty { t.optString("id").removePrefix("solana_") }
            TokenMeta(mint, a.strOrNull("symbol"), a.strOrNull("name"), a.strOrNull("price_usd")?.toBigDecimalOrNull())
        }.associateBy { it.mint }
    }

    /** Picks the largest-reserve pool pairing [mint] with SOL (either side); else the largest pool overall. */
    private suspend fun topPools(mint: String): PoolPick? {
        val o = try {
            get("$geckoTerminalBase/networks/solana/tokens/$mint/pools?page=1")
        } catch (e: GeckoError) {
            return null
        }
        val pools = o.optJSONArray("data").objects().mapNotNull { p ->
            val a = p.optJSONObject("attributes") ?: return@mapNotNull null
            val rel = p.optJSONObject("relationships")
            fun side(k: String) = rel?.optJSONObject(k)?.optJSONObject("data")?.optString("id")?.removePrefix("solana_")
            val base = side("base_token")
            val quote = side("quote_token")
            val reserve = a.strOrNull("reserve_in_usd")?.toBigDecimalOrNull()
            val name = a.strOrNull("name")
            when {
                base == mint && quote == WSOL_MINT -> PoolPick(
                    name, a.strOrNull("base_token_price_quote_token")?.toBigDecimalOrNull(),
                    a.strOrNull("base_token_price_usd")?.toBigDecimalOrNull(), reserve,
                ) to 0
                base == WSOL_MINT && quote == mint -> PoolPick(
                    name, a.strOrNull("quote_token_price_base_token")?.toBigDecimalOrNull(),
                    a.strOrNull("quote_token_price_usd")?.toBigDecimalOrNull(), reserve,
                ) to 1
                else -> PoolPick(
                    name, null,
                    (if (base == mint) a.strOrNull("base_token_price_usd") else a.strOrNull("quote_token_price_usd"))?.toBigDecimalOrNull(),
                    reserve,
                ) to 2
            }
        }
        val byReserve = compareByDescending<Pair<PoolPick, Int>> { it.first.reserveUsd ?: BigDecimal.ZERO }
        // Prefer SOL-quoted, then SOL-based, then any pool; largest reserve within each group.
        return pools.filter { it.second < 2 && it.first.priceInSol != null }
            .sortedWith(compareBy<Pair<PoolPick, Int>> { it.second }.then(byReserve))
            .firstOrNull()?.first
            ?: pools.sortedWith(byReserve).firstOrNull()?.first
    }

    private suspend fun get(url: String): JSONObject {
        if (cache?.offline == true) {
            return cache.read(url, final = false)?.let { runCatching { JSONObject(it) }.getOrNull() } ?: throw GeckoError(NOT_CACHED)
        }
        val text = try {
            http.fetch(Request.Builder().url(url).header("Accept", "application/json").build())
        } catch (e: HttpStatusException) {
            throw GeckoError("HTTP ${e.code}")
        } catch (e: IOException) {
            throw GeckoError(e.message ?: "network error", e)
        }
        return try {
            JSONObject(text).also { cache?.save(url, text, final = false) }
        } catch (e: JSONException) {
            throw GeckoError("response is not JSON")
        }
    }

    private companion object {
        val MC: MathContext = MathContext.DECIMAL64
    }
}

private fun JSONObject.strOrNull(k: String): String? =
    if (has(k) && !isNull(k)) optString(k).takeIf { it.isNotEmpty() } else null
