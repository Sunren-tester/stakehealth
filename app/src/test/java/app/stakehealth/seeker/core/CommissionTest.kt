package app.stakehealth.seeker.core

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Commission rule, history, payouts and evidence. The numbered cases are the ones required for V1.1. */
class CommissionTest {
    private fun slot(epoch: Long, index: Long) = epoch * SLOTS_PER_EPOCH + index
    private fun c(epoch: Long, index: Long, bps: Int) = CommissionChange(slot(epoch, index), null, bps, "s$epoch-$index")
    private fun history(vararg changes: CommissionChange, initial: Int? = null, current: Int? = changes.lastOrNull()?.newBps, from: Long? = 0) =
        CommissionHistory(changes.toList(), from, current, initial)

    /** Payout of 1 SOL gross at [bps]. */
    private fun paid(epoch: Long, bps: Int) = EpochPayout(epoch, 1_000_000_000, 100_000L * bps)
    private fun assess(now: Long, shown: Int?, payouts: List<EpochPayout>, h: CommissionHistory?, gap: ChargedGap? = null) =
        CommissionAnalyzer.assess(now, shown, payouts, gap, h)

    private val kinds = { a: CommissionAssessment -> a.evidence.map { it.kind }.toSet() }

    // 1. Constant 0%, 5%, 100%.
    @Test fun constantCommission() {
        for (bps in listOf(0, 500, 10_000)) {
            val a = assess(1123, bps, (1119L..1122L).map { paid(it, bps) }, history(current = bps, from = slot(1100, 0)))
            assertEquals(bps, a.lastChargedBps)
            assertEquals(bps, a.currentEpochBps)
            assertEquals(bps, a.nextEpochBps)
            assertEquals(bps, a.effectiveBps)
            assertTrue(a.effectiveVerified)
            assertNull(a.pending)
            assertNull(a.pattern)
            assertEquals("$bps", emptyList<Evidence>(), a.evidence)
        }
    }

    // 2. 0 -> 100 -> 0 around every epoch start: shown 0%, charged 100%. Real data of the case study.
    @Test fun realTogglingValidatorIsAConfirmedPattern() {
        val a = case(now = 1123, untilSlot = slot(1123, 100_000))
        assertEquals(0, a.displayedBps)
        assertEquals(10_000, a.lastChargedBps)
        assertEquals(10_000, a.currentEpochBps) // rewards of 1123 use the start of 1122
        val p = a.pattern!!
        assertEquals(10_000, p.highBps)
        assertEquals(0, p.lowBps)
        assertTrue(p.confirmedByPayout)
        // Every epoch whose start value is known, except 1110, in which nothing was changed.
        assertEquals((1102L..1123L).filter { it != 1110L }, p.epochs)
        assertTrue(kinds(a).containsAll(setOf(EvidenceKind.REPEATED_PATTERN, EvidenceKind.CONFIRMED_REDUCTION)))
        val r = a.evidence.first { it.kind == EvidenceKind.CONFIRMED_REDUCTION }
        assertEquals(0 to 10_000, r.fromBps to r.toBps)
        assertEquals(1122L, r.epoch)
        assertEquals(EvidenceSource.PAYOUTS_AND_TRANSACTIONS, r.source)
    }

    @Test fun realPayoutsMatchTheRuleInEveryEpochMeasured() {
        val h = caseHistory(slot(1123, 100_000))
        val payouts = casePayouts()
        assertEquals(20, payouts.size)
        payouts.forEach { p ->
            assertEquals(10_000, p.chargedBps)
            CommissionRule.snapshotEpoch(p.epoch)!!.let { s -> h.atStart(s)?.let { assertEquals("epoch ${p.epoch}", it, p.chargedBps) } }
        }
    }

    @Test fun oneRoundTripIsNotAPattern() {
        // 0 -> 100 -> 0 once: charged once, but no repeated pattern.
        val h = history(c(1118, 300_000, 10_000), c(1119, 500, 0), initial = 0)
        val a = assess(1123, 0, listOf(paid(1122, 0), paid(1121, 0), paid(1120, 10_000), paid(1119, 0)), h)
        assertNull(a.pattern)
        assertEquals(setOf(EvidenceKind.EFFECTIVE_INCREASE, EvidenceKind.COMMISSION_CHANGED), kinds(a))
        assertEquals(1120L, a.evidence.first { it.kind == EvidenceKind.EFFECTIVE_INCREASE }.epoch)
        assertEquals(0, a.effectiveBps)
    }

    @Test fun stepwiseCutsAreNotAPattern() {
        // Three honest cuts hide a higher start rate in three epochs, but nothing was raised back.
        val h = history(c(1119, 100, 8_000), c(1120, 100, 6_000), c(1121, 100, 4_000), initial = 10_000)
        assertEquals(listOf(1119L, 1120L, 1121L), h.hiddenRateEpochs(1123))
        assertNull(assess(1123, 4_000, listOf(paid(1122, 6_000)), h).pattern)
    }

    @Test fun smallRepeatedChangesAreNotAPattern() {
        val changes = (1115L..1121L).flatMap { listOf(c(it, 100, 400), c(it, 200_000, 500)) }.toTypedArray()
        assertNull(assess(1123, 500, listOf(paid(1122, 500)), history(*changes, initial = 500)).pattern)
    }

    // 3. Several changes in one epoch: only the value at the next start counts.
    @Test fun severalChangesInOneEpoch() {
        val h = history(c(1120, 10, 2_000), c(1120, 20, 9_000), c(1120, 30, 700), initial = 500)
        assertEquals(500, h.atStart(1120))
        assertEquals(700, h.atStart(1121))
        assertEquals(500, h.lowestShown(1120))
        val a = assess(1120, 700, listOf(paid(1119, 500)), h)
        assertEquals(PendingIncrease(500, 700, 1122, exact = true), a.pending)
    }

    @Test fun changesInOneSlotKeepTheirOrder() {
        val tx = { sig: String, bps: Int -> vote("updateCommissionBps", """{"commissionBps":$bps,"voteAccount":"V"}""", sig = sig) }
        // Newest first, as getSignaturesForAddress lists them.
        assertEquals(listOf(900, 100), parseCommissionHistory(listOf(tx("b", 100), tx("a", 900)), "V").map { it.newBps })
    }

    // 4. Change at the epoch boundary: the first slot belongs to the new epoch, after its snapshot.
    @Test fun changeAtTheBoundary() {
        val last = history(c(1119, SLOTS_PER_EPOCH - 1, 900), initial = 500)
        assertEquals(900, last.atStart(1120))
        val first = history(c(1120, 0, 900), initial = 500)
        assertEquals(500, first.atStart(1120))
        assertEquals(900, first.atStart(1121))
        assertEquals(1121L, assess(1120, 900, listOf(paid(1119, 500)), last).pending!!.fromEpoch)
        assertEquals(1122L, assess(1120, 900, listOf(paid(1119, 500)), first).pending!!.fromEpoch)
    }

    // 5. Fractional commissions stay in basis points.
    @Test fun fractionalCommission() {
        assertEquals(550, paid(1122, 550).chargedBps)
        val a = assess(1123, 599, listOf(paid(1122, 500)), history(c(1123, 5, 599), initial = 500))
        assertEquals(PendingIncrease(500, 599, 1125, exact = true), a.pending)
        assertEquals(listOf(CommissionChange(123, null, 1_250, "sig")), parseCommissionChanges(vote("updateCommissionBps", """{"commissionBps":1250}""")))
    }

    // 6. Incomplete history.
    @Test fun incompleteHistory() {
        val h = history(c(1121, 300_000, 9_000), current = 9_000, from = slot(1121, 0))
        assertNull(h.atStart(1121)) // the value before the oldest change is unknown, not zero
        assertEquals(9_000, h.atStart(1122))
        val a = assess(1122, 9_000, listOf(paid(1121, 0)), h)
        assertNull(a.currentEpochBps)
        assertEquals(9_000, a.nextEpochBps)
        // The rate of 1122 is unknown, so 1122 is only the earliest possible epoch.
        assertEquals(PendingIncrease(0, 9_000, 1122, exact = false), a.pending)
        assertEquals(Confidence.MEDIUM, a.evidence.first { it.kind == EvidenceKind.SCHEDULED_INCREASE }.confidence)
        // No history at all: only as far back as the transactions reach.
        assertEquals(700, history(current = 700, from = slot(1100, 5)).atStart(1101))
        assertNull(history(current = 700, from = slot(1100, 5)).atStart(1100))
        assertNull(history(current = 700, from = null).atStart(1101))
    }

    @Test fun nothingKnownIsInsufficientDataNotZero() {
        val a = assess(1123, 500, emptyList(), null, ChargedGap.NO_PAYOUT_DATA)
        assertNull(a.lastChargedBps)
        assertFalse(a.effectiveVerified)
        assertEquals(500, a.effectiveBps)
        assertEquals(ChargedGap.NO_PAYOUT_DATA, a.evidence.single { it.kind == EvidenceKind.INSUFFICIENT_DATA }.gap)
        assertNull(assess(1123, null, emptyList(), null).effectiveBps)
    }

    // 7. The withdraw authority changed: the new one's transactions do not explain the current value.
    @Test fun withdrawAuthorityChange() {
        val h = history(c(1110, 5, 500), initial = 700, current = 9_000)
        assertFalse(h.consistent)
        assertNull(h.atStart(1123))
        assertEquals(0, h.largeRaises)
        val a = assess(1123, 9_000, listOf(paid(1122, 500)), h)
        assertNull(a.currentEpochBps)
        assertFalse(a.has(EvidenceKind.COMMISSION_CHANGED))
        assertEquals(PendingIncrease(500, 9_000, 1123, exact = false), a.pending)
    }

    @Test fun historyContradictedByAPayoutIsIgnored() {
        // Says 0% all the time; the payout says 100%: changes by another authority are missing.
        val a = assess(1123, 0, listOf(paid(1122, 10_000)), history(current = 0, from = slot(1100, 0)))
        assertNull(a.currentEpochBps)
        assertEquals(10_000, a.effectiveBps)
    }

    // 8. Validator that stopped voting, and 9. no rewards for other reasons.
    @Test fun noRewardsIsNotACommissionStatement() {
        val a = assess(1123, 500, listOf(EpochPayout(1122, 0, 0), EpochPayout(1121, 999_999, 0)), null)
        assertNull(a.lastChargedBps)
        assertEquals(ChargedGap.NO_REWARDS, a.gap)
        assertEquals(setOf(EvidenceKind.INSUFFICIENT_DATA), kinds(a))
        // Stopped last epoch, voted before: the older payout still tells the rate.
        assertEquals(500, assess(1123, 500, listOf(EpochPayout(1122, 0, 0), paid(1121, 500)), null).lastChargedBps)
    }

    @Test fun commissionPaidToAnotherAccountIsNotZeroPercent() {
        val a = assess(1123, 500, emptyList(), null, ChargedGap.CUSTOM_COLLECTOR)
        assertNull(a.lastChargedBps)
        assertEquals(ChargedGap.CUSTOM_COLLECTOR, a.gap)
    }

    // 10. The rule changed with the feature gate in epoch 991.
    @Test fun ruleBeforeAndAfterTheFeatureGate() {
        assertEquals(990L, CommissionRule.snapshotEpoch(991))
        assertEquals(1121L, CommissionRule.snapshotEpoch(1122))
        assertEquals(990L, CommissionRule.snapshotEpoch(989)) // value at payout
        assertNull(CommissionRule.snapshotEpoch(990)) // switch-over, not verified
        assertEquals(1114L, CommissionRule.firstRewardEpoch(1112))
        // Credits were votes, not lamports, before epoch 1065: such "payouts" are dropped.
        assertEquals(emptyList<EpochPayout>(), assess(1066, 0, listOf(paid(1064, 500), paid(1063, 500)), null).payouts)
    }

    /** Ec55Bot…: one raise 0% -> 90% in epoch 1112 (docs/COMMISSION_RESEARCH.md, real lamports). */
    @Test fun realSingleRaiseIsChargedTwoEpochsLater() {
        val payouts = listOf(
            EpochPayout(1111, 42_315_657_726, 0),
            EpochPayout(1112, 40_630_268_379, 0),
            EpochPayout(1113, 27_306_994_223, 0),
            EpochPayout(1114, 24_650_686_194, 22_185_617_579),
            EpochPayout(1115, 20_610_683_356, 18_549_615_017),
        )
        val h = history(c(1112, 317_365, 9_000), initial = 0)
        // Seen in 1112: still avoidable during 1113.
        val a = assess(1112, 9_000, payouts.take(1), h)
        assertEquals(PendingIncrease(0, 9_000, 1114, exact = true), a.pending)
        assertEquals(1113L, a.pending!!.lastEpochToAct)
        assertEquals(0, a.effectiveBps)
        // Seen in 1114: rewards of this epoch are already at 90%.
        val b = assess(1114, 9_000, payouts.take(3), h)
        assertEquals(PendingIncrease(0, 9_000, 1114, exact = true), b.pending)
        assertEquals(9_000, b.effectiveBps)
        // After the first payout at the new rate it is an effective increase, nothing pending.
        val d = assess(1115, 9_000, payouts.take(4), h)
        assertNull(d.pending)
        assertNull(d.pattern)
        assertEquals(1114L, d.evidence.first { it.kind == EvidenceKind.EFFECTIVE_INCREASE }.epoch)
        assertEquals(9_000, payouts[4].chargedBps)
    }

    @Test fun ordinaryRaiseIsNeverAPattern() {
        // The false alarm of 0.2.1: 0% -> 5% in the current epoch.
        val a = assess(1123, 500, listOf(paid(1122, 0)), history(c(1123, 10, 500), initial = 0))
        assertEquals(setOf(EvidenceKind.SCHEDULED_INCREASE, EvidenceKind.COMMISSION_CHANGED), kinds(a))
        assertEquals(1125L, a.pending!!.fromEpoch)
        assertEquals(100, applyCommission(Health(100, emptyList()), a).score)
    }

    @Test fun honestCutIsNotAnIncrease() {
        val a = assess(1123, 0, listOf(paid(1122, 500), paid(1121, 500)), history(c(1123, 10, 0), initial = 500))
        assertNull(a.pending)
        assertEquals(500, a.effectiveBps) // still charged for 1123 and 1124
        assertEquals(setOf(EvidenceKind.COMMISSION_CHANGED), kinds(a))
    }

    @Test fun payoutRounding() {
        assertEquals(10_000, EpochPayout(1122, 1_263_253_304, 1_263_253_202).chargedBps)
        assertEquals(0, EpochPayout(1122, 1_263_253_304, 0).chargedBps)
        assertNull(EpochPayout(1122, MIN_GROSS_LAMPORTS - 1, 0).chargedBps)
        assertEquals(500, EpochPayout(1122, Long.MAX_VALUE, Long.MAX_VALUE / 20).chargedBps)
    }

    // --- transactions ---

    @Test fun parsesFixtureTransactions() {
        val vote = "5AC692spnjbegP7ttCXJEzUe8S81sLYsqJd8Ae6Zv1xU"
        val arr = Fixtures.arr("update_commission_txs.json")
        val txs = (0 until arr.length()).map { arr.getJSONObject(it) }
        val h = parseCommissionHistory(txs, vote)
        assertEquals(
            listOf(478_003_728L to 10_000, 478_224_467L to 0, 478_435_712L to 10_000, 478_656_445L to 0),
            h.map { it.slot to it.newBps },
        )
        val sigs = Fixtures.arr("withdrawer_signatures.json")
        val bySlot = (0 until sigs.length()).associate { sigs.getJSONObject(it).let { s -> s.getLong("slot") to s.getString("signature") } }
        assertEquals(h.last().signature, bySlot[478_656_445L])
        assertEquals(emptyList<CommissionChange>(), parseCommissionHistory(txs, "Other"))
    }

    @Test fun parserVariants() {
        assertEquals(listOf(CommissionChange(123, null, 700, "sig")), parseCommissionChanges(vote("updateCommission", """{"commission":7}""")))
        assertEquals(1, parseCommissionChanges(vote("updateCommission", """{"commission":7}""", inner = true)).size)
        assertEquals(0, parseCommissionChanges(vote("updateCommission", """{"commission":7}""", err = """{"InstructionError":[0,"Custom"]}""")).size)
        assertEquals(0, parseCommissionChanges(vote("vote", """{"commission":7}""")).size)
        assertEquals(0, parseCommissionChanges(vote("updateCommission", """{"commission":7}""", program = "Other1111", name = "other")).size)
        assertEquals(0, parseCommissionChanges(vote("updateCommission", """{"commission":101}""")).size)
        // Block-revenue commission is a different setting.
        assertEquals(0, parseCommissionChanges(vote("updateCommissionBps", """{"commissionBps":10000,"commissionKind":"BlockRevenue"}""")).size)
        assertEquals(1, parseCommissionChanges(vote("updateCommissionBps", """{"commissionBps":10000,"commissionKind":"InflationRewards"}""")).size)
    }

    // --- score ---

    @Test fun scoreFollowsTheAppliedRate() {
        fun score(a: CommissionAssessment?) = applyCommission(Health(100, emptyList()), a).score
        assertEquals(100, score(assess(1123, 1_000, listOf(paid(1122, 1_000)), null)))
        assertEquals(SCORE_CAP_HIGH, score(assess(1123, 5_000, listOf(paid(1122, 5_000)), null)))
        assertEquals(SCORE_CAP_TAKES_ALL, score(assess(1123, 10_000, listOf(paid(1122, 10_000)), null)))
        // Shows 0%, charges 100%.
        assertEquals(SCORE_CAP_TAKES_ALL, score(assess(1123, 0, listOf(paid(1122, 10_000)), null)))
        assertEquals(SCORE_CAP_TAKES_ALL, score(case(1123, slot(1123, 100_000))))
        // Announced on chain, not charged yet: still time to act.
        assertEquals(70, score(assess(1123, 9_000, listOf(paid(1122, 0)), null)))
        assertEquals(85, score(assess(1123, 1_500, listOf(paid(1122, 500)), null)))
        // Unknown is said, not punished and not hidden.
        assertEquals(Health(100, listOf(Flag.CommissionUnverified)), applyCommission(Health(100, emptyList()), null))
        assertEquals(Health(null, listOf(Flag.Deactivated)), applyCommission(Health(null, listOf(Flag.Deactivated)), null))
        assertEquals(0, applyCommission(Health(0, listOf(Flag.Delinquent)), assess(1123, 9_000, listOf(paid(1122, 0)), null)).score)
    }

    // --- helpers ---

    private fun caseHistory(untilSlot: Long): CommissionHistory {
        val arr = Fixtures.arr("case/case_5AC692_commission_changes.json")
        val changes = (0 until arr.length()).map { arr.getJSONObject(it) }
            .map { CommissionChange(it.getLong("slot"), it.getLong("blockTime"), it.getInt("commission") * 100, it.getString("signature")) }
            .filter { it.slot <= untilSlot }.sortedBy { it.slot }
        return CommissionHistory(changes, changes.first().slot, 0)
    }

    private fun casePayouts(): List<EpochPayout> {
        val arr = Fixtures.arr("case/case_5AC692_rewards.json")
        return (0 until arr.length()).map { arr.getJSONObject(it) }.filter { !it.isNull("commissionPaid") }
            .map { EpochPayout(it.getLong("epoch"), it.getLong("grossLamports"), it.getLong("commissionPaid")) }
    }

    private fun case(now: Long, untilSlot: Long) = assess(now, 0, casePayouts(), caseHistory(untilSlot))

    private fun vote(
        type: String, info: String, err: String = "null", program: String = VOTE_PROGRAM_ID, name: String = "vote", inner: Boolean = false, sig: String = "sig",
    ): JSONObject {
        val ix = JSONObject().put("parsed", JSONObject().put("type", type).put("info", JSONObject(info))).put("program", name).put("programId", program)
        val none = JSONArray()
        val innerJson = if (inner) JSONArray().put(JSONObject().put("index", 0).put("instructions", JSONArray().put(ix))) else none
        return JSONObject("""{"slot":123,"blockTime":null,"meta":{"err":$err},"transaction":{"signatures":["$sig"],"message":{}}}""").apply {
            getJSONObject("meta").put("innerInstructions", innerJson)
            getJSONObject("transaction").getJSONObject("message").put("instructions", if (inner) none else JSONArray().put(ix))
        }
    }
}
