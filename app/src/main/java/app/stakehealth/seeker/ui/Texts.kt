package app.stakehealth.seeker.ui

import androidx.annotation.StringRes
import app.stakehealth.seeker.R
import app.stakehealth.seeker.core.Alert
import app.stakehealth.seeker.core.Delivery
import app.stakehealth.seeker.core.WatchState
import app.stakehealth.seeker.core.ChargedGap
import app.stakehealth.seeker.core.CommissionAssessment
import app.stakehealth.seeker.core.Confidence
import app.stakehealth.seeker.core.Evidence
import app.stakehealth.seeker.core.EvidenceKind
import app.stakehealth.seeker.core.EvidenceSource
import app.stakehealth.seeker.core.Flag
import app.stakehealth.seeker.core.HIGH_COMMISSION_BPS
import app.stakehealth.seeker.core.PATTERN_SWING_BPS
import app.stakehealth.seeker.core.RATE_TOLERANCE_BPS
import app.stakehealth.seeker.data.ReportError
import app.stakehealth.seeker.data.RpcError
import app.stakehealth.seeker.data.Step
import kotlinx.coroutines.TimeoutCancellationException

/** A string resource plus its format arguments; resolved in Compose with `stringResource`. */
data class UiText(@StringRes val id: Int, val args: List<Any> = emptyList()) {
    constructor(@StringRes id: Int, vararg args: Any) : this(id, args.toList())
}

/** Why a report could not be built, in a form the UI can explain and offer a retry for. */
sealed interface Failure {
    data object InvalidAddress : Failure
    data class TooManyStakeAccounts(val count: Int) : Failure
    data object RateLimited : Failure
    data class Network(val detail: String?) : Failure
}

/** Checks run about hourly; after this long something holds them back. */
private const val CHECK_LATE_MS = 3 * 3_600_000L

/** Plain-English texts for core/data values (resource ids, so they are unit-testable without Android). */
object Texts {
    /** [epoch]: the current epoch, to tell an increase that is still ahead from one that already applies. */
    fun flag(f: Flag, epoch: Long): UiText = when (f) {
        Flag.NotDelegated -> UiText(R.string.flag_not_delegated)
        Flag.Deactivated -> UiText(R.string.flag_deactivated)
        Flag.Deactivating -> UiText(R.string.flag_deactivating)
        Flag.Activating -> UiText(R.string.flag_activating)
        Flag.UnknownValidator -> UiText(R.string.flag_unknown_validator)
        Flag.Delinquent -> UiText(R.string.flag_delinquent)
        is Flag.LowCredits -> UiText(R.string.flag_low_credits, f.pctOfMedian.toLong())
        is Flag.HighCommission ->
            UiText(if (f.verified) R.string.flag_high_commission else R.string.flag_high_commission_shown, Format.bps(f.bps))
        Flag.NoRewardLastEpoch -> UiText(R.string.flag_no_reward)
        Flag.Superminority -> UiText(R.string.flag_superminority)
        is Flag.CommissionIncrease -> {
            val p = f.pending
            val from = Format.bps(p.fromBps)
            val to = Format.bps(p.toBps)
            when {
                !p.exact -> UiText(R.string.flag_increase_unsure, from, to, p.fromEpoch)
                p.lastEpochToAct < epoch -> UiText(R.string.flag_increase_now, from, to, p.fromEpoch)
                else -> UiText(R.string.flag_increase, from, to, p.fromEpoch, p.lastEpochToAct)
            }
        }
        is Flag.CommissionPattern -> UiText(R.string.flag_pattern, f.epochs, Format.bps(f.highBps), Format.bps(f.lowBps))
        Flag.CommissionUnverified -> UiText(R.string.flag_unverified)
    }

    /** Is this flag serious enough to show in red. */
    fun isSevere(f: Flag): Boolean = when (f) {
        Flag.Delinquent, Flag.UnknownValidator, Flag.NoRewardLastEpoch, is Flag.HighCommission, is Flag.CommissionPattern -> true
        else -> false
    }

    /** Commission line of a stake: what is shown against what was charged. [a] is null while it is being read. */
    fun commission(displayedBps: Int?, a: CommissionAssessment?): UiText {
        val shown = displayedBps?.let(Format::bps) ?: return UiText(R.string.commission_unknown)
        if (a == null) return UiText(R.string.commission_checking, shown)
        val last = a.lastPayout ?: return UiText(R.string.commission_shown_only, shown)
        val charged = last.chargedBps!!
        return if (kotlin.math.abs(charged - displayedBps) <= RATE_TOLERANCE_BPS) {
            UiText(R.string.commission_confirmed, shown, last.epoch)
        } else {
            UiText(R.string.commission_differs, shown, Format.bps(charged), last.epoch)
        }
    }

    fun evidenceTitle(e: Evidence): UiText = UiText(
        when (e.kind) {
            EvidenceKind.COMMISSION_CHANGED -> R.string.evidence_changed_title
            EvidenceKind.SCHEDULED_INCREASE -> R.string.evidence_scheduled_title
            EvidenceKind.EFFECTIVE_INCREASE -> R.string.evidence_effective_title
            EvidenceKind.REPEATED_PATTERN -> R.string.evidence_pattern_title
            EvidenceKind.CONFIRMED_REDUCTION -> R.string.evidence_reduction_title
            EvidenceKind.INSUFFICIENT_DATA -> R.string.evidence_gap_title
        },
    )

    fun evidenceBody(e: Evidence): UiText {
        val from = e.fromBps?.let(Format::bps) ?: "?"
        val to = e.toBps?.let(Format::bps) ?: "?"
        val epoch = e.epoch ?: 0L
        return when (e.kind) {
            EvidenceKind.COMMISSION_CHANGED -> UiText(R.string.evidence_changed, from, to, epoch)
            EvidenceKind.SCHEDULED_INCREASE ->
                UiText(if (e.confidence == Confidence.HIGH) R.string.evidence_scheduled else R.string.evidence_scheduled_unsure, from, to, epoch)
            EvidenceKind.EFFECTIVE_INCREASE -> UiText(R.string.evidence_effective, from, to, epoch)
            EvidenceKind.REPEATED_PATTERN -> UiText(R.string.evidence_pattern, from, to, epoch, e.count)
            EvidenceKind.CONFIRMED_REDUCTION -> UiText(R.string.evidence_reduction, from, to, epoch)
            EvidenceKind.INSUFFICIENT_DATA -> gap(e.gap)
        }
    }

    fun gap(g: ChargedGap?): UiText = UiText(
        when (g) {
            ChargedGap.CUSTOM_COLLECTOR -> R.string.evidence_gap_collector
            ChargedGap.NO_REWARDS -> R.string.evidence_gap_rewards
            ChargedGap.NO_PAYOUT_DATA, null -> R.string.evidence_gap_payout
        },
    )

    fun source(s: EvidenceSource): UiText = UiText(
        when (s) {
            EvidenceSource.VOTE_ACCOUNT -> R.string.source_vote_account
            EvidenceSource.TRANSACTIONS -> R.string.source_transactions
            EvidenceSource.PAYOUTS -> R.string.source_payouts
            EvidenceSource.PAYOUTS_AND_TRANSACTIONS -> R.string.source_both
        },
    )

    fun confidence(c: Confidence): UiText =
        UiText(if (c == Confidence.HIGH) R.string.confidence_high else R.string.confidence_medium)

    /** Banner for a repeated pattern, or for an increase of at least 10 points or to 50% and more; null otherwise. */
    fun banner(validator: String, a: CommissionAssessment): UiText? {
        val name = Format.shortAddress(validator)
        a.pattern?.let { p ->
            val id = if (p.confirmedByPayout) R.string.banner_pattern_confirmed else R.string.banner_pattern
            return UiText(id, name, Format.bps(p.highBps), Format.bps(p.lowBps), p.epochs.size)
        }
        val p = a.pending ?: return null
        if (p.toBps - p.fromBps < PATTERN_SWING_BPS && p.toBps < HIGH_COMMISSION_BPS) return null
        val id = if (p.exact) R.string.banner_increase else R.string.banner_increase_unsure
        return UiText(id, name, Format.bps(p.fromBps), Format.bps(p.toBps), p.fromEpoch)
    }

    fun step(s: Step): UiText = when (s) {
        Step.EpochAndValidators -> UiText(R.string.step_epoch)
        is Step.StakeAccounts -> UiText(R.string.step_stake_accounts, s.count)
        Step.Rewards -> UiText(R.string.step_rewards)
        is Step.ValidatorHistory -> UiText(R.string.step_history, s.done, s.total)
        Step.TokenPrices -> UiText(R.string.step_prices)
    }

    fun alertTitle(a: Alert): UiText = when (a) {
        is Alert.Delinquent -> UiText(R.string.alert_delinquent_title, Format.shortAddress(a.vote))
        is Alert.CommissionRaised -> UiText(R.string.alert_raise_title, Format.shortAddress(a.vote), Format.bps(a.toBps))
    }

    /** Notification text: when a raise first counts and how long unstaking still avoids it. */
    fun alertBody(a: Alert): UiText = when (a) {
        is Alert.Delinquent -> UiText(R.string.alert_delinquent_body, Format.shortAddress(a.vote), Format.shortAddress(a.address))
        is Alert.CommissionRaised -> {
            val args = listOf(Format.bps(a.fromBps), Format.bps(a.toBps), a.fromEpoch, a.lastEpochToAct, a.hoursToAct)
            when {
                a.lastEpochToAct < a.epoch || a.hoursToAct <= 0 -> UiText(R.string.alert_raise_body_late, args.take(3))
                a.exact -> UiText(R.string.alert_raise_body, args)
                else -> UiText(R.string.alert_raise_body_unsure, args)
            }
        }
    }

    /** [late]: the last complete check is older than it should be. */
    data class CheckLine(val text: UiText, val late: Boolean)

    fun checkStatus(s: WatchState, nowMs: Long): CheckLine {
        val ok = s.check.lastOkMs
        return when {
            s.entries.isEmpty() -> CheckLine(UiText(R.string.alerts_check_nothing), false)
            ok != null -> CheckLine(UiText(R.string.alerts_check_ok, Format.ago(nowMs - ok)), nowMs - ok > CHECK_LATE_MS)
            s.check.lastTryMs != null -> CheckLine(UiText(R.string.alerts_check_failed, Format.ago(nowMs - s.check.lastTryMs)), true)
            else -> CheckLine(UiText(R.string.alerts_check_waiting), false)
        }
    }

    /** Why an alert was not shown as a notification; null when it was. */
    fun delivery(d: Delivery): UiText? = when (d) {
        Delivery.POSTED -> null
        Delivery.PENDING -> UiText(R.string.delivery_pending)
        Delivery.MUTED -> UiText(R.string.delivery_muted)
        Delivery.EXPIRED -> UiText(R.string.delivery_expired)
    }

    fun failure(f: Failure): UiText = when (f) {
        Failure.InvalidAddress -> UiText(R.string.error_invalid_address)
        is Failure.TooManyStakeAccounts -> UiText(R.string.error_too_many_accounts, f.count)
        Failure.RateLimited -> UiText(R.string.error_rate_limited)
        is Failure.Network -> if (f.detail.isNullOrBlank()) UiText(R.string.error_network) else UiText(R.string.error_network_detail, f.detail)
    }

    fun failureOf(e: Throwable): Failure = when (e) {
        is ReportError.InvalidAddress -> Failure.InvalidAddress
        is ReportError.TooManyStakeAccounts -> Failure.TooManyStakeAccounts(e.count)
        is RpcError.RateLimited -> Failure.RateLimited
        is TimeoutCancellationException -> Failure.Network("timed out")
        else -> Failure.Network(e.message)
    }
}
