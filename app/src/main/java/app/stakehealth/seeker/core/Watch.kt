package app.stakehealth.seeker.core

/** At most this many addresses can be watched (each costs RPC calls every hour). */
const val MAX_WATCHED = 5

/** Commission changes kept per watched validator (enough for the rug detector). */
const val WATCH_HISTORY_CAP = 30

/** Alert keys remembered for deduplication. */
const val SEEN_ALERTS_CAP = 100

/** Slot time assumed when it could not be measured (the protocol target). */
const val DEFAULT_SLOT_MS = 400L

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
    val msLeft: Long
        get() = (slotsInEpoch - slotIndex).coerceAtLeast(0) * (slotTimeMs?.takeIf { it > 0 } ?: DEFAULT_SLOT_MS)

    /** Whole hours until the epoch ends, rounded to nearest. */
    val hoursLeft: Long get() = (msLeft + 1_800_000) / 3_600_000

    /** True when [slot] lies in the second half of the current epoch. */
    fun isSecondHalfOfCurrentEpoch(slot: Long): Boolean =
        epochOf(slot) == epoch && (slot % SLOTS_PER_EPOCH) * 2 >= slotsInEpoch
}

enum class WatchKind { WALLET, VALIDATOR }

/** What we last knew about one validator a watched address depends on. */
data class ValidatorWatch(
    val vote: String,
    /** Percent from `getVoteAccounts`; null when the validator is not listed. */
    val commission: Int?,
    val delinquent: Boolean?,
    /** Withdraw authority (signs commission changes); null until the vote account was read. */
    val withdrawer: String? = null,
    /** Newest withdrawer signature already processed. */
    val lastSignature: String? = null,
    /** Signatures at or below this slot are treated as already processed. */
    val lastSeenSlot: Long = 0,
    /** Known commission changes, oldest first, capped at [WATCH_HISTORY_CAP]. */
    val changes: List<CommissionChange> = emptyList(),
    /** Commission before the oldest entry of [changes], if known. */
    val initialPercent: Int? = null,
    /** Rug verdict over [changes]; null when the history could never be read. */
    val verdict: RugVerdict? = null,
)

/** What one background check saw for one validator. */
data class Observation(
    val vote: String,
    val commission: Int?,
    val delinquent: Boolean?,
    val withdrawer: String?,
    /** Commission changes from signatures not processed before. */
    val newChanges: List<CommissionChange>,
    /** False when the withdrawer's signatures/transactions could not be read this time. */
    val historyRead: Boolean,
    val lastSignature: String?,
    val lastSeenSlot: Long,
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
    /** Keys of alerts already posted (newest last), see [Alert.key]. */
    val seenAlerts: List<String> = emptyList(),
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
     * Commission went up. [lateInEpoch]: the raise happened in the second half of the current epoch,
     * [hoursLeft] before rewards are paid (the rug pattern).
     */
    data class CommissionRaised(
        override val address: String,
        override val vote: String,
        val from: Int?,
        val to: Int,
        val epoch: Long,
        val lateInEpoch: Boolean,
        val hoursLeft: Long,
    ) : Alert() {
        override val key get() = "raise:$vote:$epoch:$to"
    }

    /** The rug detector now says ACTIVE (raised this epoch, not lowered yet). */
    data class RugActive(
        override val address: String,
        override val vote: String,
        val percent: Int,
        val previousCycles: Int,
        val epoch: Long,
        val lateInEpoch: Boolean,
        val hoursLeft: Long,
    ) : Alert() {
        override val key get() = "rug:$vote:$epoch"
    }
}

/** Pure decision logic for the watch list: old state + new observations -> new state + alerts. */
object WatchLogic {

    /** Folds one [Observation] into the previous state of that validator. */
    fun merge(old: ValidatorWatch?, obs: Observation, clock: EpochClock): ValidatorWatch {
        if (!obs.historyRead) {
            // Keep the old history and cursor so the unread signatures are retried next time.
            return (old ?: ValidatorWatch(obs.vote, null, null)).copy(
                commission = obs.commission,
                delinquent = obs.delinquent,
                withdrawer = obs.withdrawer ?: old?.withdrawer,
            )
        }
        val oldChanges = old?.changes.orEmpty()
        val all = (oldChanges + obs.newChanges)
            .distinctBy { Triple(it.slot, it.signature, it.newPercent) }
            .sortedBy { it.slot }
        val kept = all.takeLast(WATCH_HISTORY_CAP)
        val dropped = all.size - kept.size
        val initial = when {
            dropped > 0 -> all[dropped - 1].newPercent
            oldChanges.isNotEmpty() -> old?.initialPercent
            // First changes ever seen: the commission before them is the one we knew.
            obs.newChanges.isNotEmpty() -> old?.commission
            else -> old?.initialPercent
        }
        return ValidatorWatch(
            vote = obs.vote,
            commission = obs.commission,
            delinquent = obs.delinquent,
            withdrawer = obs.withdrawer ?: old?.withdrawer,
            lastSignature = obs.lastSignature ?: old?.lastSignature,
            lastSeenSlot = maxOf(obs.lastSeenSlot, old?.lastSeenSlot ?: 0),
            changes = kept,
            initialPercent = initial,
            verdict = RugDetector.analyze(kept, clock.absoluteSlot, initial).verdict,
        )
    }

    /**
     * Alerts for one validator of [address]. A validator seen for the first time ([old] null) only sets
     * the baseline. At most one commission alert per call: an ACTIVE rug verdict supersedes the plain raise.
     */
    fun decide(address: String, old: ValidatorWatch?, new: ValidatorWatch, obs: Observation, clock: EpochClock): List<Alert> {
        if (old == null) return emptyList()
        val out = mutableListOf<Alert>()
        if (old.delinquent == false && new.delinquent == true) {
            out += Alert.Delinquent(address, new.vote, clock.epoch)
        }

        // Raises seen in new commission-change transactions, relative to the value before each.
        var prev: Int? = old.changes.lastOrNull()?.newPercent ?: old.commission
        var raise: Pair<Int?, CommissionChange?>? = null
        var raiseTo: Int? = null
        if (obs.historyRead) {
            for (c in obs.newChanges.sortedBy { it.slot }) {
                val p = prev
                if (p != null && c.newPercent > p) {
                    raise = p to c
                    raiseTo = c.newPercent
                }
                prev = c.newPercent
            }
        }
        // Fallback: getVoteAccounts shows a higher commission than last time.
        if (raise == null && old.commission != null && new.commission != null && new.commission > old.commission) {
            raise = old.commission to null
            raiseTo = new.commission
        }

        val becameActive = new.verdict == RugVerdict.ACTIVE && old.verdict != RugVerdict.ACTIVE
        if (becameActive) {
            val last = new.changes.lastOrNull()
            val cycles = RugDetector.analyze(new.changes, clock.absoluteSlot, new.initialPercent).cycleCount
            out += Alert.RugActive(
                address = address,
                vote = new.vote,
                percent = last?.newPercent ?: new.commission ?: 0,
                previousCycles = cycles,
                epoch = clock.epoch,
                lateInEpoch = last != null && clock.isSecondHalfOfCurrentEpoch(last.slot),
                hoursLeft = clock.hoursLeft,
            )
        } else if (raise != null && raiseTo != null) {
            val change = raise.second
            val late = if (change != null) {
                clock.isSecondHalfOfCurrentEpoch(change.slot)
            } else {
                clock.slotIndex * 2 >= clock.slotsInEpoch
            }
            out += Alert.CommissionRaised(address, new.vote, raise.first, raiseTo, clock.epoch, late, clock.hoursLeft)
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
            alerts += decide(entry.address, old, new, obs, clock)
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
        return WatchState(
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
