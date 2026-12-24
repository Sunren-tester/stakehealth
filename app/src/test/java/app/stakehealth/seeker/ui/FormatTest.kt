package app.stakehealth.seeker.ui

import app.stakehealth.seeker.core.CommissionChange
import app.stakehealth.seeker.core.CommissionHistory
import app.stakehealth.seeker.core.SLOTS_PER_EPOCH
import app.stakehealth.seeker.data.Step
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.math.BigDecimal

class FormatTest {
    @Test fun solIsExactIntegerMathWithGroupingAndHalfUp() {
        assertEquals("0.000", Format.sol(0uL))
        assertEquals("12.291", Format.sol(12_290_578_802uL))
        assertEquals("0.002", Format.sol(2_282_880uL))
        assertEquals("1,234,567.890", Format.sol(1_234_567_890_000_000uL))
        assertEquals("0.001", Format.sol(500_000uL)) // half-up
        assertEquals("18,446,744,073.709551615", Format.sol(ULong.MAX_VALUE, 9))
        assertEquals("12", Format.sol(12_290_578_802uL, 0))
    }

    @Test fun usdValueUsesBigDecimal() {
        assertEquals(BigDecimal("731.90"), Format.usdValue(12_290_578_802uL, BigDecimal("59.55")))
        assertNull(Format.usdValue(1uL, null))
        assertEquals("$731.90", Format.usd(BigDecimal("731.90")))
        assertEquals("$1,234,567.00", Format.usd(BigDecimal("1234567")))
        assertEquals("$0.01", Format.usd(BigDecimal("0.005")))
        assertEquals("<$0.01", Format.usd(BigDecimal("0.004")))
        assertEquals("$0.00", Format.usd(BigDecimal.ZERO))
        assertEquals("-$3.50", Format.usd(BigDecimal("-3.5")))
    }

    @Test fun amountsAndPercents() {
        assertEquals("10", Format.amount(BigDecimal("10.000000000")))
        assertEquals("1.3144", Format.amount(BigDecimal("1.3144464265")))
        assertEquals("1,000", Format.amount(BigDecimal("1E+3")))
        assertEquals("0.42%", Format.percent(BigDecimal("0.0042")))
        assertEquals("<0.01%", Format.percent(BigDecimal("0.00001")))
        assertEquals("0.00%", Format.percent(BigDecimal.ZERO))
    }

    @Test fun addresses() {
        assertEquals("5AC6…v1xU", Format.shortAddress("5AC692spnjbegP7ttCXJEzUe8S81sLYsqJd8Ae6Zv1xU"))
        assertTrue(Format.isValidAddress("5AC692spnjbegP7ttCXJEzUe8S81sLYsqJd8Ae6Zv1xU"))
        assertTrue(Format.isValidAddress("11111111111111111111111111111111"))
        assertFalse(Format.isValidAddress("5AC692spnjbegP7ttCXJEzUe8S81sLYsqJd8Ae6Zv1x0")) // '0' not Base58
        assertFalse(Format.isValidAddress("5AC692sp"))
        assertFalse(Format.isValidAddress(""))
    }

    @Test fun rpcUrlMustBeHttps() {
        assertTrue(Format.isValidRpcUrl("https://api.mainnet-beta.solana.com"))
        assertTrue(Format.isValidRpcUrl(" https://mainnet.helius-rpc.com/?api-key=abc "))
        assertFalse(Format.isValidRpcUrl("http://api.mainnet-beta.solana.com"))
        assertFalse(Format.isValidRpcUrl("api.mainnet-beta.solana.com"))
        assertFalse(Format.isValidRpcUrl("https://"))
        assertFalse(Format.isValidRpcUrl("not a url"))
    }

    @Test fun recentKeepsFiveMostRecentWithoutDuplicates() {
        val r = (1..5).fold(emptyList<String>()) { acc, i -> Format.addRecent(acc, "A$i") }
        assertEquals(listOf("A5", "A4", "A3", "A2", "A1"), r)
        assertEquals(listOf("A6", "A5", "A4", "A3", "A2"), Format.addRecent(r, "A6"))
        assertEquals(listOf("A3", "A5", "A4", "A2", "A1"), Format.addRecent(r, "A3"))
    }

    @Test fun epochTimingUsesMeasuredSlotTime() {
        assertEquals(0.5f, Format.epochProgress(216_000, 432_000))
        // 100,000 slots left at 387 ms = 38,700 s = 10.75 h -> ~11 h.
        assertEquals("~11 h", Format.approxDuration(Format.epochRemainingMs(332_000, 432_000, 387)))
        assertEquals("~40 min", Format.approxDuration(Format.epochRemainingMs(426_000, 432_000, 400)))
        assertEquals("~1 min", Format.approxDuration(Format.epochRemainingMs(432_000, 432_000, 400)))
        assertNull(Format.epochRemainingMs(0, 432_000, null))
        assertNull(Format.approxDuration(null))
        assertEquals("0.387 s", Format.slotTime(387))
    }

    @Test fun scoreBands() {
        assertEquals(ScoreBand.GOOD, Format.scoreBand(100))
        assertEquals(ScoreBand.GOOD, Format.scoreBand(80))
        assertEquals(ScoreBand.FAIR, Format.scoreBand(79))
        assertEquals(ScoreBand.FAIR, Format.scoreBand(50))
        assertEquals(ScoreBand.BAD, Format.scoreBand(49))
        assertEquals(ScoreBand.BAD, Format.scoreBand(0))
        assertEquals(ScoreBand.NOT_EARNING, Format.scoreBand(null))
    }

    @Test fun historyRows() {
        val e = SLOTS_PER_EPOCH
        val changes = listOf(CommissionChange(901 * e + 431_500, null, 10_000, "s1"), CommissionChange(902 * e + 200, null, 550, "s2"))
        val rows = Format.historyRows(CommissionHistory(changes, 0, 550))
        assertEquals(listOf(901L, 902L), rows.map { it.epoch })
        assertEquals(listOf(null, 10_000), rows.map { it.fromBps })
        assertEquals(431_500L, rows[0].slotIndex)
    }

    @Test fun basisPoints() {
        assertEquals(listOf("0%", "5%", "5.5%", "5.99%", "10%", "100%"), listOf(0, 500, 550, 599, 1_000, 10_000).map(Format::bps))
    }

    @Test fun ageOfData() {
        assertEquals("just now", Format.ago(59_000))
        assertEquals("5 min ago", Format.ago(5 * 60_000L))
        assertEquals("3 h ago", Format.ago(3 * 3_600_000L + 5))
        assertEquals("2 days ago", Format.ago(50 * 3_600_000L))
        // A saved report must not count down an epoch that is over.
        assertEquals(20_000_000L, Format.epochRemainingMs(332_000, 432_000, 210, ageMs = 1_000_000))
        assertNull(Format.epochRemainingMs(332_000, 432_000, 210, ageMs = 21_000_000))
    }

    @Test fun links() {
        assertEquals("https://solscan.io/account/V", Format.solscanAccount("V"))
        assertEquals("https://solscan.io/tx/S", Format.solscanTx("S"))
    }

    @Test fun progressReplacesInPlaceAndNeverGoesBackwards() {
        var p = Progress() + Step.EpochAndValidators + Step.StakeAccounts(3) + Step.ValidatorHistory(0, 3)
        p += Step.ValidatorHistory(2, 3)
        p += Step.ValidatorHistory(1, 3) // late arrival from a parallel coroutine
        p += Step.TokenPrices
        assertEquals(listOf(Step.EpochAndValidators, Step.StakeAccounts(3), Step.ValidatorHistory(2, 3), Step.TokenPrices), p.steps)
        assertEquals(2f / 3, p.fraction!!, 1e-6f)
        assertNull((Progress() + Step.EpochAndValidators).fraction)
    }
}
