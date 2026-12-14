package app.stakehealth.seeker.core

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RugDetectorTest {
    private val vote = "5AC692spnjbegP7ttCXJEzUe8S81sLYsqJd8Ae6Zv1xU"

    private fun slot(epoch: Long, index: Long) = epoch * SLOTS_PER_EPOCH + index
    private fun c(epoch: Long, index: Long, pct: Int) = CommissionChange(slot(epoch, index), null, pct)

    @Test fun parsesFixtureTransactions() {
        val h = parseCommissionHistory(Fixtures.arr("update_commission_txs.json"), vote)
        assertEquals(
            listOf(
                CommissionChange(478_003_728, 1_796_522_134, 100),
                CommissionChange(478_224_467, 1_796_569_254, 0),
                CommissionChange(478_435_712, 1_796_614_336, 100),
                CommissionChange(478_656_445, 1_796_661_326, 0),
            ),
            h.map { it.copy(signature = null) },
        )
        assertEquals(listOf(1106L, 1107L, 1107L, 1108L), h.map { epochOf(it.slot) })
        // Signatures line up with withdrawer_signatures.json (the fee payer's signature comes first).
        val sigs = Fixtures.arr("withdrawer_signatures.json")
        val bySlot = (0 until sigs.length()).associate { sigs.getJSONObject(it).let { s -> s.getLong("slot") to s.getString("signature") } }
        assertEquals(h.first { it.slot == 478_656_445L }.signature, bySlot[478_656_445L])
        assertEquals(emptyList<CommissionChange>(), parseCommissionHistory(Fixtures.arr("update_commission_txs.json"), "Other"))
    }

    @Test fun fixtureIsASystematicRug() {
        val h = parseCommissionHistory(Fixtures.arr("update_commission_txs.json"))
        val r = RugDetector.analyze(h, currentSlot = 478_733_560) // slot of the vote-account snapshot
        assertEquals(2, r.cycleCount)
        assertEquals(RugVerdict.SYSTEMATIC, r.verdict)
        assertEquals(1107L, r.lastCycle!!.epoch)
        assertEquals(478_435_712L, r.lastCycle!!.raise.slot)
        assertEquals(478_656_445L, r.lastCycle!!.lower.slot)
    }

    @Test fun fixtureWithNewRaiseInCurrentEpochIsActive() {
        val h = parseCommissionHistory(Fixtures.arr("update_commission_txs.json")) + c(1108, 211_700, 100)
        val r = RugDetector.analyze(h, currentSlot = slot(1108, 300_000))
        assertEquals(RugVerdict.ACTIVE, r.verdict)
        assertEquals(2, r.cycleCount)
        // Same raise seen from the next epoch, still not lowered: no longer "active".
        assertEquals(RugVerdict.SYSTEMATIC, RugDetector.analyze(h, currentSlot = slot(1109, 50_000)).verdict)
    }

    @Test fun legitPermanentRaiseIsNotARug() {
        val r = RugDetector.analyze(listOf(c(900, 1_000, 5), c(950, 200_000, 10)), currentSlot = slot(1000, 0))
        assertEquals(RugVerdict.NONE, r.verdict)
        assertEquals(0, r.cycleCount)
        assertNull(r.lastCycle)
    }

    @Test fun legitRaiseInCurrentEpochIsActiveOnlyWhenPreviousKnown() {
        // A raise from a known lower value in the current epoch is flagged as ACTIVE (could still be lowered).
        val withPrev = listOf(c(900, 1_000, 5), c(1000, 10, 10))
        assertEquals(RugVerdict.ACTIVE, RugDetector.analyze(withPrev, slot(1000, 50_000)).verdict)
        // A single change with unknown previous value never makes ACTIVE on its own.
        assertEquals(RugVerdict.NONE, RugDetector.analyze(listOf(c(1000, 10, 100)), slot(1000, 50_000)).verdict)
        assertEquals(RugVerdict.ACTIVE, RugDetector.analyze(listOf(c(1000, 10, 100)), slot(1000, 50_000), initialPercent = 0).verdict)
    }

    @Test fun singleCycleIsWarning() {
        val r = RugDetector.analyze(listOf(c(10, 0, 5), c(11, 300_000, 100), c(12, 500, 5)), slot(20, 0))
        assertEquals(RugVerdict.WARNING, r.verdict)
        assertEquals(11L, r.lastCycle!!.epoch)
    }

    @Test fun lowerTooLateOrWrongEpochIsNotACycle() {
        val cur = slot(50, 0)
        // Lowered 6+ h into the next epoch.
        assertEquals(0, RugDetector.analyze(listOf(c(10, 0, 5), c(11, 300_000, 100), c(12, 100_000, 5)), cur).cycleCount)
        // Raised and lowered in the same epoch.
        assertEquals(0, RugDetector.analyze(listOf(c(10, 0, 5), c(11, 1_000, 100), c(11, 50_000, 5)), cur).cycleCount)
        // Lowered two epochs later.
        assertEquals(0, RugDetector.analyze(listOf(c(10, 0, 5), c(11, 300_000, 100), c(13, 100, 5)), cur).cycleCount)
        // A lowering followed by a raise back is not a raise→lower cycle.
        assertEquals(0, RugDetector.analyze(listOf(c(10, 0, 100), c(11, 300_000, 5), c(12, 100, 100)), cur, initialPercent = 100).cycleCount)
    }

    @Test fun inputOrderDoesNotMatter() {
        val h = listOf(c(12, 500, 5), c(11, 300_000, 100), c(14, 400, 0), c(13, 400_000, 100), c(10, 0, 5))
        val r = RugDetector.analyze(h, slot(20, 0))
        assertEquals(2, r.cycleCount)
        assertEquals(RugVerdict.SYSTEMATIC, r.verdict)
    }

    @Test fun commissionParserVariants() {
        fun tx(type: String, info: String, err: String = "null", program: String = VOTE_PROGRAM_ID, inner: Boolean = false): JSONObject {
            val ix = """{"parsed":{"type":"$type","info":$info},"program":"vote","programId":"$program"}"""
            val top = if (inner) "[]" else "[$ix]"
            val innerJson = if (inner) """[{"index":0,"instructions":[$ix]}]""" else "[]"
            return JSONObject(
                """{"slot":123,"blockTime":null,"meta":{"err":$err,"innerInstructions":$innerJson},
                   "transaction":{"signatures":["sig"],"message":{"instructions":$top}}}""",
            )
        }
        assertEquals(listOf(CommissionChange(123, null, 7, "sig")), parseCommissionChanges(tx("updateCommission", """{"commission":7}""")))
        assertEquals(listOf(CommissionChange(123, null, 12, "sig")), parseCommissionChanges(tx("updateCommissionBps", """{"commissionBps":1250}""")))
        assertEquals(1, parseCommissionChanges(tx("updateCommission", """{"commission":7}""", inner = true)).size)
        assertEquals(0, parseCommissionChanges(tx("updateCommission", """{"commission":7}""", err = """{"InstructionError":[0,"Custom"]}""")).size)
        assertEquals(0, parseCommissionChanges(tx("vote", """{"commission":7}""")).size)
        assertEquals(0, parseCommissionChanges(tx("updateCommission", """{"commission":7}""").apply {
            getJSONObject("transaction").getJSONObject("message").getJSONArray("instructions").getJSONObject(0)
                .put("programId", "Other1111").put("program", "other")
        }).size)
        assertEquals(0, parseCommissionHistory(JSONArray("[null]")).size)
    }
}
