package app.stakehealth.seeker.data

import app.stakehealth.seeker.core.Alert
import app.stakehealth.seeker.core.AlertRecord
import app.stakehealth.seeker.core.AlertSettings
import app.stakehealth.seeker.core.CheckStatus
import app.stakehealth.seeker.core.CommissionAnalyzer
import app.stakehealth.seeker.core.CommissionPattern
import app.stakehealth.seeker.core.Delivery
import app.stakehealth.seeker.core.EpochClock
import app.stakehealth.seeker.core.EpochPayout
import app.stakehealth.seeker.core.FIRST_LAMPORT_CREDITS_EPOCH
import app.stakehealth.seeker.core.applyCommission
import app.stakehealth.seeker.core.Observation
import app.stakehealth.seeker.core.StreakLogic
import app.stakehealth.seeker.core.U64_MAX
import app.stakehealth.seeker.core.ValidatorWatch
import app.stakehealth.seeker.core.WatchEntry
import app.stakehealth.seeker.core.WatchKind
import app.stakehealth.seeker.core.WatchLogic
import app.stakehealth.seeker.core.WatchState
import app.stakehealth.seeker.core.assess
import app.stakehealth.seeker.core.medianPerf
import app.stakehealth.seeker.core.parseVoteAccount
import app.stakehealth.seeker.core.superminority
import app.stakehealth.seeker.core.Streak
import org.json.JSONArray
import org.json.JSONObject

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
    /** [old]: its pattern is kept when this time the transactions could not be read. */
    fun validator(v: ValidatorEntry, epoch: Long, old: ValidatorWatch? = null): ValidatorWatch = ValidatorWatch(
        vote = v.vote,
        displayedBps = v.commission?.displayedBps ?: v.info?.commissionBps,
        delinquent = v.info?.delinquent,
        lastEpoch = epoch,
        payout = v.commission?.lastPayout,
        pattern = v.commission?.pattern ?: old?.pattern?.takeIf { v.history == null || v.error != null },
    )

    fun validators(r: Report, old: Map<String, ValidatorWatch> = emptyMap()): Map<String, ValidatorWatch> =
        r.validators.associate { it.vote to validator(it, r.epoch, old[it.vote]) }

    /** Healthy-streak verdict for a full wallet report. */
    fun healthy(r: Report): Boolean = StreakLogic.isHealthy(r.stakeAccounts.map { it.health.score })

    /** [entry] refreshed from a fresh wallet [r]: validator baselines re-seeded, streak updated. */
    fun refresh(entry: WatchEntry, r: Report): WatchEntry = entry.copy(
        validators = validators(r, entry.validators),
        streak = StreakLogic.update(entry.streak, r.epoch, healthy(r)),
    )

    fun newWallet(r: Report): WatchEntry = refresh(WatchEntry(r.wallet, WatchKind.WALLET), r)

    fun newValidator(v: ValidatorEntry, epoch: Long): WatchEntry =
        WatchEntry(v.vote, WatchKind.VALIDATOR, mapOf(v.vote to validator(v, epoch)))
}

/** JSON (de)serialization of [WatchState] for SharedPreferences (org.json, no reflection). */
object WatchCodec {
    fun encode(s: WatchState): String = JSONObject()
        .put("v", 3)
        .put("seen", JSONArray(s.seenAlerts))
        .put("entries", JSONArray().also { arr -> s.entries.forEach { arr.put(entry(it)) } })
        .put("alerts", JSONArray().also { arr -> s.alerts.forEach { arr.put(record(it)) } })
        .put(
            "settings",
            JSONObject().put("minRaise", s.settings.minRaiseBps).put("offline", s.settings.offline)
                .putOpt("quietFrom", s.settings.quietFrom).putOpt("quietTo", s.settings.quietTo),
        )
        .putOpt("lastTry", s.check.lastTryMs)
        .putOpt("lastOk", s.check.lastOkMs)
        .toString()

    /** Unreadable input gives an empty state (a corrupt pref must not crash the app or the worker). */
    fun decode(text: String?): WatchState {
        if (text.isNullOrBlank()) return WatchState()
        return try {
            val o = JSONObject(text)
            WatchState(
                entries = o.optJSONArray("entries").objects().map(::entryOf),
                seenAlerts = o.optJSONArray("seen").strings(),
                // One unreadable alert (for example of a newer version) must not cost the watch list.
                alerts = o.optJSONArray("alerts").objects().mapNotNull { runCatching { recordOf(it) }.getOrNull() },
                settings = o.optJSONObject("settings")?.let {
                    AlertSettings(it.optInt("minRaise", 0), it.optBoolean("offline", true), it.optIntOrNull("quietFrom"), it.optIntOrNull("quietTo"))
                } ?: AlertSettings(),
                check = CheckStatus(o.optLongOrNull("lastTry"), o.optLongOrNull("lastOk")),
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

    private fun record(r: AlertRecord): JSONObject {
        val o = JSONObject().put("at", r.atMs).put("delivery", r.delivery.name).put("address", r.alert.address).put("vote", r.alert.vote)
        return when (val a = r.alert) {
            is Alert.Delinquent -> o.put("kind", "offline").put("epoch", a.epoch)
            is Alert.CommissionRaised -> o.put("kind", "raise").put("epoch", a.epoch).put("from", a.fromBps).put("to", a.toBps)
                .put("fromEpoch", a.fromEpoch).put("exact", a.exact).put("hours", a.hoursToAct)
        }
    }

    private fun recordOf(o: JSONObject): AlertRecord {
        val address = o.getString("address")
        val vote = o.getString("vote")
        val alert = when (val k = o.getString("kind")) {
            "offline" -> Alert.Delinquent(address, vote, o.getLong("epoch"))
            "raise" -> Alert.CommissionRaised(
                address, vote, o.getInt("from"), o.getInt("to"), o.getLong("epoch"), o.getLong("fromEpoch"), o.getBoolean("exact"), o.getLong("hours"),
            )
            else -> throw IllegalArgumentException("unknown alert kind $k")
        }
        return AlertRecord(alert, o.getLong("at"), Delivery.valueOf(o.getString("delivery")))
    }

    private fun validator(v: ValidatorWatch) = JSONObject()
        .put("vote", v.vote)
        .putOpt("bps", v.displayedBps)
        .putOpt("delinquent", v.delinquent)
        .putOpt("epoch", v.lastEpoch)
        .putOpt("payout", v.payout?.let { JSONObject().put("epoch", it.epoch).put("gross", it.grossLamports).put("commission", it.commissionLamports) })
        .putOpt(
            "pattern",
            v.pattern?.let {
                JSONObject().put("epochs", JSONArray(it.epochs)).put("high", it.highBps).put("low", it.lowBps).put("confirmed", it.confirmedByPayout)
            },
        )

    private fun validatorOf(o: JSONObject) = ValidatorWatch(
        vote = o.getString("vote"),
        // Version 1 (app 0.2.x) stored whole percent and its own verdicts; only the percent is still meaningful.
        displayedBps = o.optIntOrNull("bps") ?: o.optIntOrNull("commission")?.times(100),
        delinquent = if (o.has("delinquent") && !o.isNull("delinquent")) o.getBoolean("delinquent") else null,
        lastEpoch = o.optLongOrNull("epoch"),
        payout = o.optJSONObject("payout")?.let { EpochPayout(it.getLong("epoch"), it.getLong("gross"), it.getLong("commission")) },
        pattern = o.optJSONObject("pattern")?.let { p ->
            val e = p.getJSONArray("epochs")
            CommissionPattern((0 until e.length()).map { e.getLong(it) }, p.getInt("high"), p.getInt("low"), p.getBoolean("confirmed"))
        },
    )

    private fun JSONArray?.objects(): List<JSONObject> = if (this == null) emptyList() else (0 until length()).mapNotNull { optJSONObject(it) }
    private fun JSONArray?.strings(): List<String> = if (this == null) emptyList() else (0 until length()).map { getString(it) }
    private fun JSONObject.optLongOrNull(k: String): Long? = if (has(k) && !isNull(k)) getLong(k) else null
    private fun JSONObject.optIntOrNull(k: String): Int? = if (has(k) && !isNull(k)) getInt(k) else null
}

/** Result of one background run: the new state (to merge with [WatchLogic.applyRun]) and the alerts to post. */
data class WatchRun(
    val state: WatchState,
    val alerts: List<Alert>,
    /** False when the stakes of some watched wallet could not be read. */
    val complete: Boolean = true,
)

/**
 * Background check of the watch list with few RPC calls: epoch info, vote accounts, the wallets' stake accounts, and
 * once per epoch the validators' payouts. Commission transactions are read only by the full report. All decisions are
 * in [WatchLogic].
 */
class WatchChecker(private val rpc: SolanaRpc) {

    suspend fun run(state: WatchState): WatchRun {
        if (state.entries.isEmpty()) return WatchRun(state, emptyList())
        val ei = rpc.getEpochInfo()
        val slotMs = try {
            averageSlotMillis(rpc.getRecentPerformanceSamples(5))
        } catch (e: RpcError) {
            null
        }
        val clock = EpochClock(ei.epoch, ei.slotIndex, ei.slotsInEpoch, ei.absoluteSlot, slotMs)
        val voteInfos = rpc.getVoteAccounts()
        val byVote = voteInfos.associateBy { it.votePubkey }
        val validators = voteInfos.map { it.toValidator(ei.epoch) }
        val validatorByVote = validators.associateBy { it.vote }
        val supermin = superminority(validators)
        val median = medianPerf(validators)

        // An entry whose stakes cannot be read keeps its state and is tried again next run.
        val read = state.entries.mapNotNull { entry ->
            try {
                val stakes = if (entry.kind == WatchKind.WALLET) rpc.getStakeAccounts(entry.address) else emptyList()
                val votes = when (entry.kind) {
                    WatchKind.VALIDATOR -> listOf(entry.address)
                    WatchKind.WALLET -> stakes.map { it.account }
                        .filter { it.voter != null && (it.deactivationEpoch == U64_MAX || it.deactivationEpoch >= ei.epoch.toULong()) }
                        .mapNotNull { it.voter }.distinct()
                }
                entry.address to (stakes to votes)
            } catch (e: RpcError) {
                null
            }
        }.toMap()
        val payouts = payouts(state, read.values.flatMap { it.second }.distinct(), byVote, ei.epoch - 1)

        val alerts = mutableListOf<Alert>()
        val entries = state.entries.map { entry ->
            val (stakes, votes) = read[entry.address] ?: return@map entry
            val observations = votes.map { v -> Observation(v, byVote[v]?.commissionBps, byVote[v]?.delinquent, payouts[v]) }
            val (next, a) = WatchLogic.step(entry, observations, clock)
            alerts += a
            if (entry.kind != WatchKind.WALLET) return@map next
            // The stakes' own rewards are not read in the background; that rule is skipped.
            val scores = stakes.map { s ->
                val voter = s.account.voter
                val w = voter?.let { next.validators[it] }
                val commission = w?.let {
                    CommissionAnalyzer.assess(ei.epoch, it.displayedBps, listOfNotNull(it.payout), null, null, it.pattern)
                }
                applyCommission(
                    assess(s.account, voter?.let { validatorByVote[it] }, median, supermin, ei.epoch.toULong(), rewardsKnown = false),
                    commission,
                ).score
            }
            next.copy(streak = StreakLogic.update(entry.streak, ei.epoch, StreakLogic.isHealthy(scores)))
        }
        val (fresh, seen) = WatchLogic.dedupe(alerts, state.seenAlerts)
        return WatchRun(WatchState(entries, seen), fresh, complete = read.size == state.entries.size)
    }

    /** Payouts of [epoch] for the validators that do not have them yet; empty when they cannot be read now. */
    private suspend fun payouts(state: WatchState, votes: List<String>, byVote: Map<String, VoteAccountInfo>, epoch: Long): Map<String, EpochPayout> {
        if (epoch < FIRST_LAMPORT_CREDITS_EPOCH) return emptyMap()
        val known = state.entries.flatMap { it.validators.values }.filter { it.payout?.epoch == epoch }.map { it.vote }.toSet()
        val missing = votes.filter { it !in known && byVote[it]?.grossLamports(epoch) != null }
        if (missing.isEmpty()) return emptyMap()
        return try {
            // A commission paid to another account looks like 0% here; only the vote account's collector tells.
            val own = rpc.getAccountsData(missing).filter { (v, data) ->
                parseVoteAccount(data)?.let { it.inflationRewardsCollector == null || it.inflationRewardsCollector == v } == true
            }.keys.toList()
            if (own.isEmpty()) return emptyMap()
            own.zip(rpc.getInflationReward(own, epoch)).associate { (v, r) ->
                v to EpochPayout(epoch, byVote.getValue(v).grossLamports(epoch)!!, r?.amount?.toLong() ?: 0L)
            }
        } catch (e: RpcError) {
            emptyMap()
        }
    }
}
