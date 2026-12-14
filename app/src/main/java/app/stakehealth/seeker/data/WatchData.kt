package app.stakehealth.seeker.data

import app.stakehealth.seeker.core.Alert
import app.stakehealth.seeker.core.CommissionChange
import app.stakehealth.seeker.core.EpochClock
import app.stakehealth.seeker.core.Observation
import app.stakehealth.seeker.core.RugReport
import app.stakehealth.seeker.core.RugVerdict
import app.stakehealth.seeker.core.StreakLogic
import app.stakehealth.seeker.core.U64_MAX
import app.stakehealth.seeker.core.ValidatorWatch
import app.stakehealth.seeker.core.WatchEntry
import app.stakehealth.seeker.core.WatchKind
import app.stakehealth.seeker.core.WatchLogic
import app.stakehealth.seeker.core.WatchState
import app.stakehealth.seeker.core.applyRug
import app.stakehealth.seeker.core.assess
import app.stakehealth.seeker.core.medianPerf
import app.stakehealth.seeker.core.parseCommissionChanges
import app.stakehealth.seeker.core.parseVoteAccount
import app.stakehealth.seeker.core.superminority
import app.stakehealth.seeker.core.Streak
import kotlinx.coroutines.CancellationException
import org.json.JSONArray
import org.json.JSONObject

/** Signatures of a validator's withdraw authority read per background check. */
const val WATCH_SIGNATURE_LIMIT = 5

/** Persistent watch list. [update] is atomic within the process (app and worker share it). */
interface WatchStore {
    val state: WatchState
    fun update(f: (WatchState) -> WatchState): WatchState
}

class MemoryWatchStore(initial: WatchState = WatchState()) : WatchStore {
    @Volatile override var state: WatchState = initial
        private set

    @Synchronized override fun update(f: (WatchState) -> WatchState): WatchState = f(state).also { state = it }
}

/** Builds watch-list state from full reports (pure). */
object WatchSeed {
    fun validator(v: ValidatorEntry, absoluteSlot: Long): ValidatorWatch = ValidatorWatch(
        vote = v.vote,
        commission = v.info?.commission,
        delinquent = v.info?.delinquent,
        withdrawer = v.voteAccount?.authorizedWithdrawer,
        lastSignature = v.commissionHistory.lastOrNull()?.signature,
        // Everything up to the report's slot has been read already.
        lastSeenSlot = absoluteSlot,
        changes = v.commissionHistory.sortedBy { it.slot }.takeLast(app.stakehealth.seeker.core.WATCH_HISTORY_CAP),
        initialPercent = null,
        verdict = v.rug?.verdict,
    )

    fun validators(r: Report): Map<String, ValidatorWatch> = r.validators.associate { it.vote to validator(it, r.absoluteSlot) }

    /** Healthy-streak verdict for a full wallet report. */
    fun healthy(r: Report): Boolean = StreakLogic.isHealthy(r.stakeAccounts.map { it.health.score })

    /** [entry] refreshed from a fresh wallet [r]: validator baselines re-seeded, streak updated. */
    fun refresh(entry: WatchEntry, r: Report): WatchEntry = entry.copy(
        validators = validators(r),
        streak = StreakLogic.update(entry.streak, r.epoch, healthy(r)),
    )

    fun newWallet(r: Report): WatchEntry = refresh(WatchEntry(r.wallet, WatchKind.WALLET), r)

    fun newValidator(v: ValidatorEntry, absoluteSlot: Long): WatchEntry =
        WatchEntry(v.vote, WatchKind.VALIDATOR, mapOf(v.vote to validator(v, absoluteSlot)))
}

/** JSON (de)serialization of [WatchState] for SharedPreferences (org.json, no reflection). */
object WatchCodec {
    fun encode(s: WatchState): String = JSONObject()
        .put("v", 1)
        .put("seen", JSONArray(s.seenAlerts))
        .put("entries", JSONArray().also { arr -> s.entries.forEach { arr.put(entry(it)) } })
        .toString()

    /** Unreadable input gives an empty state (a corrupt pref must not crash the app or the worker). */
    fun decode(text: String?): WatchState {
        if (text.isNullOrBlank()) return WatchState()
        return try {
            val o = JSONObject(text)
            WatchState(
                entries = o.optJSONArray("entries").objects().map(::entryOf),
                seenAlerts = o.optJSONArray("seen").strings(),
            )
        } catch (e: Exception) {
            WatchState()
        }
    }

    private fun entry(e: WatchEntry) = JSONObject()
        .put("address", e.address)
        .put("kind", e.kind.name)
        .put("streak", e.streak.count)
        .putOpt("streakEpoch", e.streak.lastEpoch)
        .put("verified", e.verified)
        .put("validators", JSONArray().also { arr -> e.validators.values.forEach { arr.put(validator(it)) } })

    private fun entryOf(o: JSONObject) = WatchEntry(
        address = o.getString("address"),
        kind = runCatching { WatchKind.valueOf(o.getString("kind")) }.getOrDefault(WatchKind.WALLET),
        validators = o.optJSONArray("validators").objects().map(::validatorOf).associateBy { it.vote },
        streak = Streak(o.optInt("streak", 0), o.optLongOrNull("streakEpoch")),
        verified = o.optBoolean("verified", false),
    )

    private fun validator(v: ValidatorWatch) = JSONObject()
        .put("vote", v.vote)
        .putOpt("commission", v.commission)
        .putOpt("delinquent", v.delinquent)
        .putOpt("withdrawer", v.withdrawer)
        .putOpt("lastSig", v.lastSignature)
        .put("lastSlot", v.lastSeenSlot)
        .putOpt("initial", v.initialPercent)
        .putOpt("verdict", v.verdict?.name)
        .put("changes", JSONArray().also { arr ->
            v.changes.forEach { c ->
                arr.put(JSONObject().put("slot", c.slot).putOpt("time", c.blockTime).put("pct", c.newPercent).putOpt("sig", c.signature))
            }
        })

    private fun validatorOf(o: JSONObject) = ValidatorWatch(
        vote = o.getString("vote"),
        commission = o.optIntOrNull("commission"),
        delinquent = if (o.has("delinquent") && !o.isNull("delinquent")) o.getBoolean("delinquent") else null,
        withdrawer = o.optStringOrNull("withdrawer"),
        lastSignature = o.optStringOrNull("lastSig"),
        lastSeenSlot = o.optLong("lastSlot", 0),
        changes = o.optJSONArray("changes").objects().map { c ->
            CommissionChange(c.getLong("slot"), c.optLongOrNull("time"), c.getInt("pct"), c.optStringOrNull("sig"))
        },
        initialPercent = o.optIntOrNull("initial"),
        verdict = o.optStringOrNull("verdict")?.let { runCatching { RugVerdict.valueOf(it) }.getOrNull() },
    )

    private fun JSONArray?.objects(): List<JSONObject> = if (this == null) emptyList() else (0 until length()).mapNotNull { optJSONObject(it) }
    private fun JSONArray?.strings(): List<String> = if (this == null) emptyList() else (0 until length()).map { getString(it) }
    private fun JSONObject.optLongOrNull(k: String): Long? = if (has(k) && !isNull(k)) getLong(k) else null
    private fun JSONObject.optIntOrNull(k: String): Int? = if (has(k) && !isNull(k)) getInt(k) else null
    private fun JSONObject.optStringOrNull(k: String): String? = if (has(k) && !isNull(k)) getString(k) else null
}

/** Result of one background run: the new state (to merge with [WatchLogic.applyRun]) and the alerts to post. */
data class WatchRun(val state: WatchState, val alerts: List<Alert>)

/**
 * Background check of the watch list using only cheap RPC calls: epoch info, vote accounts, the
 * wallets' stake accounts, and per validator the withdrawer's last [WATCH_SIGNATURE_LIMIT] signatures
 * (transactions fetched only for signatures not seen before). All decisions are in [WatchLogic].
 */
class WatchChecker(private val rpc: SolanaRpc) {

    suspend fun run(state: WatchState): WatchRun {
        if (state.entries.isEmpty()) return WatchRun(state, emptyList())
        val ei = rpc.getEpochInfo()
        val slotMs = try {
            averageSlotMillis(rpc.getRecentPerformanceSamples(5))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        }
        val clock = EpochClock(ei.epoch, ei.slotIndex, ei.slotsInEpoch, ei.absoluteSlot, slotMs)
        val voteInfos = rpc.getVoteAccounts()
        val byVote = voteInfos.associateBy { it.votePubkey }
        val validators = voteInfos.map { it.toValidator(ei.epoch) }
        val validatorByVote = validators.associateBy { it.vote }
        val supermin = superminority(validators)
        val median = medianPerf(validators)

        val alerts = mutableListOf<Alert>()
        val entries = state.entries.map { entry ->
            try {
                val stakes = if (entry.kind == WatchKind.WALLET) rpc.getStakeAccounts(entry.address) else emptyList()
                val votes = when (entry.kind) {
                    WatchKind.VALIDATOR -> listOf(entry.address)
                    WatchKind.WALLET -> stakes.map { it.account }
                        .filter { it.voter != null && (it.deactivationEpoch == U64_MAX || it.deactivationEpoch >= ei.epoch.toULong()) }
                        .mapNotNull { it.voter }.distinct()
                }
                val observations = votes.map { observe(it, entry.validators[it], byVote[it]) }
                val (next, a) = WatchLogic.step(entry, observations, clock)
                alerts += a
                if (entry.kind == WatchKind.WALLET) {
                    // Rewards are not read in the background (slow); the reward rule is skipped.
                    val scores = stakes.map { s ->
                        val voter = s.account.voter
                        val rug = voter?.let { next.validators[it]?.verdict }?.let { RugReport(emptyList(), it) }
                        applyRug(assess(s.account, voter?.let { validatorByVote[it] }, median, supermin, ei.epoch.toULong(), rewardsKnown = false), rug).score
                    }
                    next.copy(streak = StreakLogic.update(entry.streak, ei.epoch, StreakLogic.isHealthy(scores)))
                } else {
                    next
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: RpcError) {
                entry // try again next run
            }
        }
        val (fresh, seen) = WatchLogic.dedupe(alerts, state.seenAlerts)
        return WatchRun(WatchState(entries, seen), fresh)
    }

    private suspend fun observe(vote: String, old: ValidatorWatch?, info: VoteAccountInfo?): Observation {
        val base = Observation(
            vote = vote, commission = info?.commission, delinquent = info?.delinquent, withdrawer = old?.withdrawer,
            newChanges = emptyList(), historyRead = false, lastSignature = null, lastSeenSlot = 0,
        )
        return try {
            val withdrawer = old?.withdrawer ?: rpc.getAccountData(vote)?.let(::parseVoteAccount)?.authorizedWithdrawer
                ?: return base
            val sigs = rpc.getSignaturesForAddress(withdrawer, WATCH_SIGNATURE_LIMIT)
            val newest = sigs.maxByOrNull { it.slot }
            if (old == null) {
                // First sighting: baseline only, no transactions fetched.
                return base.copy(withdrawer = withdrawer, historyRead = true, lastSignature = newest?.signature, lastSeenSlot = newest?.slot ?: 0)
            }
            val fresh = sigs.filter { !it.failed && it.slot > old.lastSeenSlot && it.signature != old.lastSignature }
            val changes = fresh.flatMap { s -> rpc.getTransactionParsed(s.signature)?.let { parseCommissionChanges(it, vote) }.orEmpty() }
            base.copy(
                withdrawer = withdrawer,
                newChanges = changes,
                historyRead = true,
                lastSignature = newest?.signature,
                lastSeenSlot = newest?.slot ?: 0,
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: RpcError) {
            base
        }
    }
}
