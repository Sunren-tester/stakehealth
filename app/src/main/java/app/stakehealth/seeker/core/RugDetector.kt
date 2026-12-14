package app.stakehealth.seeker.core

/** Mainnet epoch schedule (no warmup at current epochs). */
const val SLOTS_PER_EPOCH = 432_000L

/** A lowering this early in the next epoch (~6 h at 400 ms/slot) closes a rug cycle. */
const val RUG_LOWER_WINDOW_SLOTS = 100_000L

fun epochOf(slot: Long): Long = slot / SLOTS_PER_EPOCH
fun slotIndex(slot: Long): Long = slot % SLOTS_PER_EPOCH

enum class RugVerdict { NONE, WARNING, SYSTEMATIC, ACTIVE }

/** A raise in [epoch] followed by a lowering early in [epoch] + 1. */
data class RugCycle(val raise: CommissionChange, val lower: CommissionChange) {
    val epoch: Long get() = epochOf(raise.slot)
}

data class RugReport(
    val cycles: List<RugCycle>,
    val verdict: RugVerdict,
) {
    val cycleCount: Int get() = cycles.size
    val lastCycle: RugCycle? get() = cycles.lastOrNull()
}

object RugDetector {
    /**
     * Rug cycle: a change raising commission (to a value above the previous one) in epoch N,
     * immediately followed by a lowering change in epoch N + 1 at slot index < [RUG_LOWER_WINDOW_SLOTS].
     *
     * Verdict: ACTIVE when the latest change is a raise in the epoch of [currentSlot] (no lowering yet);
     * otherwise SYSTEMATIC for >= 2 cycles, WARNING for 1, NONE for 0.
     *
     * [initialPercent] is the commission before the oldest change, if known. When it is null (history
     * truncated), the oldest change is treated as a raise only if the next change lowers it, and it can
     * never by itself make the verdict ACTIVE.
     */
    fun analyze(
        changes: List<CommissionChange>,
        currentSlot: Long,
        initialPercent: Int? = null,
    ): RugReport {
        val h = changes.sortedBy { it.slot }
        fun isRaise(i: Int): Boolean {
            val prev = if (i == 0) initialPercent else h[i - 1].newPercent
            return if (prev != null) {
                h[i].newPercent > prev
            } else {
                i + 1 < h.size && h[i + 1].newPercent < h[i].newPercent
            }
        }

        val cycles = mutableListOf<RugCycle>()
        for (i in 0 until h.size - 1) {
            val raise = h[i]
            val lower = h[i + 1]
            if (isRaise(i) &&
                lower.newPercent < raise.newPercent &&
                epochOf(lower.slot) == epochOf(raise.slot) + 1 &&
                slotIndex(lower.slot) < RUG_LOWER_WINDOW_SLOTS
            ) {
                cycles += RugCycle(raise, lower)
            }
        }

        val last = h.lastOrNull()
        val active = last != null &&
            isRaise(h.size - 1) &&
            epochOf(last.slot) == epochOf(currentSlot)
        val verdict = when {
            active -> RugVerdict.ACTIVE
            cycles.size >= 2 -> RugVerdict.SYSTEMATIC
            cycles.size == 1 -> RugVerdict.WARNING
            else -> RugVerdict.NONE
        }
        return RugReport(cycles, verdict)
    }
}
