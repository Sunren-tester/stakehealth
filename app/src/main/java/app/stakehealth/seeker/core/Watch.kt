package app.stakehealth.seeker.core

/** At most this many addresses can be watched (each costs RPC calls every hour). */
const val MAX_WATCHED = 5

/** Alert keys remembered for deduplication. */
const val SEEN_ALERTS_CAP = 100

/** Slot time assumed when it could not be measured (the protocol target since epoch 1052, SIMD-0525). */
const val DEFAULT_SLOT_MS = 200L

/** An account scoring at least this is "healthy" for the streak. */
const val HEALTHY_SCORE = 80

/** Where the cluster is in the current epoch. */
data class EpochClock(
    val epoch: Long,
    val slotIndex: Long,
    val slotsInEpoch: Long,
    val absoluteSlot: Long,
    /** Measured average slot time; null when unknown ([DEFAULT_SLOT_MS] is assumed). */
    val slotTimeMs: Long?,
) {
    private val slotMs: Long get() = slotTimeMs?.takeIf { it > 0 } ?: DEFAULT_SLOT_MS

    val msLeft: Long get() = (slotsInEpoch - slotIndex).coerceAtLeast(0) * slotMs

    /** Whole hours until [target] (this epoch or a later one) ends, rounded to nearest; 0 when it is over. */
    fun hoursUntilEndOf(target: Long): Long =
        if (target < epoch) 0 else (msLeft + (target - epoch) * slotsInEpoch * slotMs + 1_800_000) / 3_600_000
}

enum class WatchKind { WALLET, VALIDATOR }

/** What we last knew about one validator a watched address depends on. */
data class ValidatorWatch(
    val vote: String,
    /** Displayed commission; null when the validator is not listed. */
    val displayedBps: Int?,
    val delinquent: Boolean?,
    /** Epoch of the last check: a change seen later was made in this epoch or after it. */
    val lastEpoch: Long? = null,
    /** Payout of the newest closed epoch read so far. */
    val payout: EpochPayout? = null,
    /** Repeated pattern found by the last full check; background checks do not read transactions. */
    val pattern: CommissionPattern? = null,
)

/** What one background check saw for one validator. */
data class Observation(
    val vote: String,
    val displayedBps: Int?,
    val delinquent: Boolean?,
    /** Newest closed epoch's payout; null when it was not read this time. */
    val payout: EpochPayout? = null,
)

/** A "healthy epochs in a row" counter for one watched wallet. */
data class Streak(val count: Int = 0, val lastEpoch: Long? = null)

/** One watched address and its state between checks. */
data class WatchEntry(
    val address: String,
    val kind: WatchKind,
    val validators: Map<String, ValidatorWatch> = emptyMap(),
    val streak: Streak = Streak(),
    /** The wallet proved key ownership by signing the "verify wallet" message (wallets only). */
    val verified: Boolean = false,
)

data class WatchState(
    val entries: List<WatchEntry> = emptyList(),
    /** Keys of alerts already found (newest last), see [Alert.key]. */
    val seenAlerts: List<String> = emptyList(),
    /** Alerts found, oldest first, with what became of them. */
    val alerts: List<AlertRecord> = emptyList(),
    val settings: AlertSettings = AlertSettings(),
    val check: CheckStatus = CheckStatus(),
) {
    val addresses: List<String> get() = entries.map { it.address }
    fun entry(address: String): WatchEntry? = entries.firstOrNull { it.address == address }
}

/** A reason to notify the user. [address] is the watched address to open on tap. */
sealed class Alert {
    abstract val address: String
    abstract val vote: String

    /** Deduplication key: the same event seen again (or via another watched wallet) has the same key. */
    abstract val key: String

    data class Delinquent(override val address: String, override val vote: String, val epoch: Long) : Alert() {
        override val key get() = "delinquent:$vote:$epoch"
    }

    /**
     * The displayed commission went up. By the protocol rule it cannot affect rewards before [fromEpoch];
     * [exact] is false when the raise may have been made in an earlier epoch than it was noticed.
     */
    data class CommissionRaised(
        override val address: String,
        override val vote: String,
        val fromBps: Int,
        val toBps: Int,
        /** Epoch in which the raise was noticed. */
        val epoch: Long,
        val fromEpoch: Long,
        val exact: Boolean,
        /** Hours until the end of `fromEpoch - 1`, the last moment to deactivate and avoid the new rate. */
        val hoursToAct: Long,
    ) : Alert() {
        val lastEpochToAct: Long get() = fromEpoch - 1
        override val key get() = "raise:$vote:$epoch:$toBps"
    }
}

/** Pure decision logic for the watch list: old state + new observations -> new state + alerts. */
object WatchLogic {

    /** Folds one [Observation] into the previous state of that validator. A value not read keeps the old one. */
    fun merge(old: ValidatorWatch?, obs: Observation, clock: EpochClock): ValidatorWatch = ValidatorWatch(
        vote = obs.vote,
        displayedBps = obs.displayedBps ?: old?.displayedBps,
        delinquent = obs.delinquent,
        lastEpoch = if (obs.displayedBps != null) clock.epoch else old?.lastEpoch,
        payout = obs.payout ?: old?.payout,
        pattern = old?.pattern,
    )

    /**
     * Alerts for one validator of [address]. A validator seen for the first time ([old] null) only sets the baseline.
     * A validator with a known repeated pattern raises its commission every epoch; the report already says so, and
     * no alert is sent for each raise.
     */
    fun decide(address: String, old: ValidatorWatch?, new: ValidatorWatch, clock: EpochClock): List<Alert> {
        if (old == null) return emptyList()
        val out = mutableListOf<Alert>()
        if (old.delinquent == false && new.delinquent == true) {
            out += Alert.Delinquent(address, new.vote, clock.epoch)
        }
        val from = old.displayedBps
        val to = new.displayedBps
        if (new.pattern == null && from != null && to != null && to > from) {
            val madeIn = old.lastEpoch ?: clock.epoch
            // Never earlier than the current epoch: its rewards are the first that are still being earned.
            val first = maxOf(CommissionRule.firstRewardEpoch(madeIn), clock.epoch)
            out += Alert.CommissionRaised(
                address, new.vote, from, to, clock.epoch, first,
                exact = old.lastEpoch == clock.epoch, hoursToAct = clock.hoursUntilEndOf(first - 1),
            )
        }
        return out
    }

    /**
     * One check of [entry]: validators no longer observed (stake moved away) are dropped, observed ones
     * merged, alerts decided. Returns the updated entry (streak untouched) and its raw (not deduplicated) alerts.
     */
    fun step(entry: WatchEntry, observations: List<Observation>, clock: EpochClock): Pair<WatchEntry, List<Alert>> {
        val alerts = mutableListOf<Alert>()
        val validators = LinkedHashMap<String, ValidatorWatch>()
        for (obs in observations) {
            val old = entry.validators[obs.vote]
            val new = merge(old, obs, clock)
            alerts += decide(entry.address, old, new, clock)
            validators[obs.vote] = new
        }
        return entry.copy(validators = validators) to alerts
    }

    /** Drops alerts whose key was seen (or repeats within [alerts]); returns the rest and the updated seen list. */
    fun dedupe(alerts: List<Alert>, seen: List<String>): Pair<List<Alert>, List<String>> {
        val keys = LinkedHashSet(seen)
        val fresh = alerts.filter { keys.add(it.key) }
        return fresh to keys.toList().takeLast(SEEN_ALERTS_CAP)
    }

    /**
     * Writes the result of a background run ([result], computed from an older snapshot) into the
     * [current] state: addresses removed meanwhile stay removed, added ones are kept as they are.
     */
    fun applyRun(current: WatchState, result: WatchState): WatchState {
        val byAddress = result.entries.associateBy { it.address }
        return current.copy(
            entries = current.entries.map { e ->
                val r = byAddress[e.address]
                if (r == null || r.kind != e.kind) e else e.copy(validators = r.validators, streak = r.streak)
            },
            seenAlerts = (current.seenAlerts + result.seenAlerts).distinct().takeLast(SEEN_ALERTS_CAP),
        )
    }

    /** Adds [entry] unless already watched or the list is full; returns null when full. */
    fun add(state: WatchState, entry: WatchEntry): WatchState? = when {
        state.entry(entry.address) != null -> state
        state.entries.size >= MAX_WATCHED -> null
        else -> state.copy(entries = state.entries + entry)
    }

    fun remove(state: WatchState, address: String): WatchState =
        state.copy(entries = state.entries.filterNot { it.address == address })
}

/** Pure streak logic. */
object StreakLogic {
    /** All earning accounts (non-null [scores]) score at least [HEALTHY_SCORE]; false when nothing earns. */
    fun isHealthy(scores: List<Int?>): Boolean {
        val earning = scores.filterNotNull()
        return earning.isNotEmpty() && earning.all { it >= HEALTHY_SCORE }
    }

    /**
     * A check in [epoch]: healthy -> +1 once per new epoch; unhealthy -> 0 (and the epoch is not
     * credited later). Checks from an older epoch than the last one (stale RPC) change nothing.
     */
    fun update(s: Streak, epoch: Long, healthy: Boolean): Streak {
        val last = s.lastEpoch
        if (last != null && epoch < last) return s
        return when {
            !healthy -> Streak(0, epoch)
            last == epoch -> s
            else -> Streak(s.count + 1, epoch)
        }
    }
}
