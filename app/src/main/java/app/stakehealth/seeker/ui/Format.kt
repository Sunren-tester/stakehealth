package app.stakehealth.seeker.ui

import app.stakehealth.seeker.core.Base58
import app.stakehealth.seeker.core.CommissionChange
import app.stakehealth.seeker.core.RugReport
import app.stakehealth.seeker.core.epochOf
import app.stakehealth.seeker.core.slotIndex
import app.stakehealth.seeker.data.Report
import java.math.BigDecimal
import java.math.RoundingMode
import java.net.URI

/** Pure formatting and derivation helpers for the UI. Lamports stay integers; USD is BigDecimal. */
object Format {
    fun lamportsToSol(lamports: ULong): BigDecimal = BigDecimal(lamports.toString()).movePointLeft(9)

    /** "1,234.568" — rounded half-up to [decimals], thousands grouped. */
    fun sol(lamports: ULong, decimals: Int = 3): String = grouped(lamportsToSol(lamports).setScale(decimals, RoundingMode.HALF_UP))

    /** USD value of [lamports] at [solUsd], 2 decimals; null if the price is unknown. */
    fun usdValue(lamports: ULong, solUsd: BigDecimal?): BigDecimal? =
        solUsd?.multiply(lamportsToSol(lamports))?.setScale(2, RoundingMode.HALF_UP)

    /** "$1,234.56"; "<$0.01" for tiny positive values. */
    fun usd(v: BigDecimal): String {
        if (v.signum() > 0 && v < BigDecimal("0.005")) return "<$0.01"
        val s = v.setScale(2, RoundingMode.HALF_UP)
        return if (s.signum() < 0) "-$" + grouped(s.negate()) else "$" + grouped(s)
    }

    /** Token amount with up to 4 decimals, trailing zeros dropped: "10", "1,234.5". */
    fun amount(v: BigDecimal, maxDecimals: Int = 4): String {
        val s = v.setScale(maxDecimals, RoundingMode.HALF_UP).stripTrailingZeros()
        return grouped(if (s.scale() < 0) s.setScale(0) else s)
    }

    /** Fraction as percent with 2 decimals: 0.0042 -> "0.42%"; "<0.01%" for tiny positive values. */
    fun percent(fraction: BigDecimal): String {
        val p = fraction.multiply(BigDecimal(100))
        if (p.signum() > 0 && p < BigDecimal("0.005")) return "<0.01%"
        return p.setScale(2, RoundingMode.HALF_UP).toPlainString() + "%"
    }

    /** "5AC6…v1xU". */
    fun shortAddress(a: String): String = if (a.length <= 10) a else a.take(4) + "…" + a.takeLast(4)

    fun integer(n: Long): String = grouped(BigDecimal.valueOf(n))

    /** A Solana public key: Base58 decoding to exactly 32 bytes. */
    fun isValidAddress(s: String): Boolean = s.length in 32..44 && Base58.decodeOrNull(s)?.size == 32

    /** An https URL with a host. */
    fun isValidRpcUrl(s: String): Boolean {
        val u = runCatching { URI(s.trim()) }.getOrNull() ?: return false
        return u.scheme.equals("https", ignoreCase = true) && !u.host.isNullOrBlank()
    }

    /** Moves [address] to the front of [recent], without duplicates, keeping at most [max]. */
    fun addRecent(recent: List<String>, address: String, max: Int = 5): List<String> =
        (listOf(address) + recent.filter { it != address }).take(max)

    fun totalLamports(r: Report): ULong = r.stakeAccounts.fold(0uL) { s, e -> s + e.lamports }

    /** Epoch progress 0..1 for a progress bar (display only). */
    fun epochProgress(slotIndex: Long, slotsInEpoch: Long): Float =
        if (slotsInEpoch <= 0) 0f else (slotIndex.coerceIn(0, slotsInEpoch).toFloat() / slotsInEpoch)

    /** Milliseconds until the epoch ends at the measured [slotTimeMs]; null if unknown. */
    fun epochRemainingMs(slotIndex: Long, slotsInEpoch: Long, slotTimeMs: Long?): Long? {
        if (slotTimeMs == null || slotTimeMs <= 0) return null
        return (slotsInEpoch - slotIndex).coerceAtLeast(0) * slotTimeMs
    }

    /** "~13 h" from one hour on (rounded), "~45 min" below; null in, null out. */
    fun approxDuration(ms: Long?): String? {
        if (ms == null) return null
        val minutes = (ms + 30_000) / 60_000
        return if (minutes >= 60) "~${(minutes + 30) / 60} h" else "~${minutes.coerceAtLeast(1)} min"
    }

    /** "0.387 s". */
    fun slotTime(ms: Long): String = BigDecimal.valueOf(ms).movePointLeft(3).setScale(3, RoundingMode.HALF_UP).toPlainString() + " s"

    fun scoreBand(score: Int?): ScoreBand = when {
        score == null -> ScoreBand.NOT_EARNING
        score >= 80 -> ScoreBand.GOOD
        score >= 50 -> ScoreBand.FAIR
        else -> ScoreBand.BAD
    }

    fun solscanAccount(address: String) = "https://solscan.io/account/$address"
    fun solscanTx(signature: String) = "https://solscan.io/tx/$signature"

    /** Commission history rows, oldest first, with rug-cycle roles marked. */
    fun historyRows(changes: List<CommissionChange>, rug: RugReport?): List<HistoryRow> {
        val raises = rug?.cycles?.map { it.raise }?.toSet().orEmpty()
        val lowers = rug?.cycles?.map { it.lower }?.toSet().orEmpty()
        val sorted = changes.sortedBy { it.slot }
        return sorted.mapIndexed { i, c ->
            HistoryRow(
                change = c,
                epoch = epochOf(c.slot),
                slotIndex = slotIndex(c.slot),
                fromPercent = sorted.getOrNull(i - 1)?.newPercent,
                toPercent = c.newPercent,
                role = when (c) {
                    in raises -> RugRole.RAISE_BEFORE_BOUNDARY
                    in lowers -> RugRole.LOWER_AFTER_BOUNDARY
                    else -> null
                },
            )
        }
    }

    /** Highest commission (percent) the validator jumped to in a rug cycle, or its latest raise. */
    fun rugPeakPercent(rug: RugReport, history: List<CommissionChange>): Int =
        rug.cycles.maxOfOrNull { it.raise.newPercent } ?: history.maxByOrNull { it.slot }?.newPercent ?: 100

    private fun grouped(v: BigDecimal): String {
        val plain = v.toPlainString()
        val neg = plain.startsWith("-")
        val body = plain.removePrefix("-")
        val intPart = body.substringBefore('.')
        val frac = body.substringAfter('.', "")
        val g = intPart.reversed().chunked(3).joinToString(",").reversed()
        return (if (neg) "-" else "") + g + (if (frac.isEmpty()) "" else ".$frac")
    }
}

enum class ScoreBand { GOOD, FAIR, BAD, NOT_EARNING }

enum class RugRole { RAISE_BEFORE_BOUNDARY, LOWER_AFTER_BOUNDARY }

data class HistoryRow(
    val change: CommissionChange,
    val epoch: Long,
    val slotIndex: Long,
    /** Commission before this change; null for the oldest change read (history truncated). */
    val fromPercent: Int?,
    val toPercent: Int,
    val role: RugRole?,
)
