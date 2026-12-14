package app.stakehealth.seeker.data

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

class CoinGeckoTest {
    private val chain = MockChain().also(World::install)

    @After fun tearDown() = chain.close()

    private fun info(priceInSol: String?) = LstInfo("M", "S", "N", priceInSol?.let(::BigDecimal), null, null, null)
    private fun bd(s: String) = BigDecimal(s)

    @Test fun solUsd() = runBlocking {
        assertEquals(bd("59.55"), chain.gecko().solUsd())
    }

    @Test fun lstInfoPicksLargestSolQuotedPool() = runBlocking {
        val m = chain.gecko().lstInfo(listOf(World.JITOSOL, World.USDC, World.JITOSOL))
        val j = m.getValue(World.JITOSOL)
        assertEquals("JitoSOL", j.symbol)
        assertEquals("Jito Staked SOL", j.name)
        // The USDC/JitoSOL pool comes first in the response but is not SOL-quoted.
        assertEquals("JitoSOL / SOL", j.topPoolName)
        assertEquals(bd("1.3144464265"), j.priceInSol)
        assertEquals(bd("2886261.6436"), j.topPoolReserveUsd)
        // Without a SOL hint every known mint gets a pools call; USDC has none served -> no SOL price.
        assertNull(m.getValue(World.USDC).priceInSol)
        assertEquals(bd("1.00119124"), m.getValue(World.USDC).priceUsd)
        assertEquals(1, chain.httpPaths.count { it.contains("/tokens/multi/") })
    }

    @Test fun solBasedPoolUsesInversePrice() = runBlocking {
        val pool = JSONObject()
            .put("attributes", JSONObject().put("name", "SOL / XSOL").put("base_token_price_quote_token", "0.5").put("quote_token_price_base_token", "2.0")
                .put("quote_token_price_usd", "120.0").put("reserve_in_usd", "1000"))
            .put("relationships", JSONObject()
                .put("base_token", JSONObject().put("data", JSONObject().put("id", "solana_$WSOL_MINT")))
                .put("quote_token", JSONObject().put("data", JSONObject().put("id", "solana_XSOL"))))
        chain.http.clear()
        chain.http["/gt/networks/solana/tokens/multi/"] = {
            json(JSONObject().put("data", JSONArray().put(JSONObject().put("id", "solana_XSOL").put("attributes", JSONObject().put("address", "XSOL").put("symbol", "xSOL")))))
        }
        chain.http["/gt/networks/solana/tokens/XSOL/pools"] = { json(JSONObject().put("data", JSONArray().put(pool))) }
        val x = chain.gecko().lstInfo(listOf("XSOL")).getValue("XSOL")
        assertEquals(bd("2.0"), x.priceInSol)
        assertEquals(bd("120.0"), x.priceUsd)
        assertTrue(ExitCheck.isLst(x))
    }

    @Test fun geckoRateLimitIsRetried() = runBlocking {
        var n = 0
        chain.http["/cg/simple/price"] = {
            if (n++ == 0) MockResponse().setResponseCode(429).setHeader("Retry-After", "0")
            else json(JSONObject().put("solana", JSONObject().put("usd", 60)))
        }
        val g = chain.gecko()
        assertEquals(bd("60"), g.solUsd())
        assertEquals(1, g.rateLimitedCount)
        assertEquals(2, g.requestCount)
    }

    @Test fun lstClassificationBounds() {
        assertTrue(ExitCheck.isLst(info("1.0")))
        assertTrue(ExitCheck.isLst(info("1.3144")))
        assertTrue(ExitCheck.isLst(info("2.5")))
        assertFalse(ExitCheck.isLst(info("0.9999")))
        assertFalse(ExitCheck.isLst(info("2.5001")))
        assertFalse(ExitCheck.isLst(info(null)))
    }

    @Test fun constantProductImpactMath() {
        // value / (reserve/2 + value)
        assertEquals(0, bd("0.01960784313725490").compareTo(ExitCheck.estimatedImpact(bd("10000"), bd("1000000"))!!.setScale(17, java.math.RoundingMode.HALF_UP)))
        assertEquals(0, bd("0.5").compareTo(ExitCheck.estimatedImpact(bd("100"), bd("200"))))
        assertEquals(0, BigDecimal.ZERO.compareTo(ExitCheck.estimatedImpact(BigDecimal.ZERO, bd("200"))))
        assertNull(ExitCheck.estimatedImpact(bd("1"), BigDecimal.ZERO))
        assertNull(ExitCheck.estimatedImpact(null, bd("1")))
        assertNull(ExitCheck.estimatedImpact(bd("1"), null))
    }

    @Test fun exitRiskFlagAbove1Percent() {
        val pool = LstInfo("M", "LST", null, bd("1.2"), bd("72"), bd("100000"), "LST / SOL")
        // 10 LST × $72 = $720 into a $100k pool: 720 / 50720 ≈ 1.42% -> flagged.
        val big = ExitCheck.holding(pool, bd("10"), null)
        assertEquals(bd("720.00"), big.valueUsd)
        assertTrue(big.exitRisk)
        // 5 LST = $360: 360 / 50360 ≈ 0.71% -> fine.
        assertFalse(ExitCheck.holding(pool, bd("5"), null).exitRisk)
        // Exactly 1% is not above the threshold: v / (50000 + v) = 0.01 -> v = 505.0505…
        val edge = ExitCheck.estimatedImpact(bd("505.0505050505"), bd("100000"))!!
        assertTrue(edge <= ExitCheck.IMPACT_FLAG)
        // Unknown reserve -> cannot exit-check -> risk.
        assertTrue(ExitCheck.holding(pool.copy(topPoolReserveUsd = null), bd("1"), null).exitRisk)
        // USD price falls back to priceInSol × SOL/USD.
        assertEquals(bd("120.00"), ExitCheck.holding(pool.copy(priceUsd = null), bd("1"), bd("100")).valueUsd)
    }
}
