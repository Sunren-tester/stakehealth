package app.stakehealth.seeker.ui

import androidx.annotation.StringRes
import app.stakehealth.seeker.R
import app.stakehealth.seeker.core.Alert
import app.stakehealth.seeker.core.Flag
import app.stakehealth.seeker.core.RugReport
import app.stakehealth.seeker.core.RugVerdict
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

/** Plain-English texts for core/data values (resource ids, so they are unit-testable without Android). */
object Texts {
    fun flag(f: Flag): UiText = when (f) {
        Flag.NotDelegated -> UiText(R.string.flag_not_delegated)
        Flag.Deactivated -> UiText(R.string.flag_deactivated)
        Flag.Deactivating -> UiText(R.string.flag_deactivating)
        Flag.Activating -> UiText(R.string.flag_activating)
        Flag.UnknownValidator -> UiText(R.string.flag_unknown_validator)
        Flag.Delinquent -> UiText(R.string.flag_delinquent)
        is Flag.LowCredits -> UiText(R.string.flag_low_credits, f.pctOfMedian.toLong())
        is Flag.CommissionRaised -> UiText(R.string.flag_commission_raised, f.from, f.to)
        is Flag.HighCommission -> UiText(R.string.flag_high_commission, f.pct)
        Flag.NoRewardLastEpoch -> UiText(R.string.flag_no_reward)
        Flag.Superminority -> UiText(R.string.flag_superminority)
        is Flag.CommissionRug -> when (f.verdict) {
            RugVerdict.ACTIVE -> UiText(R.string.flag_rug_active)
            RugVerdict.WARNING -> UiText(R.string.flag_rug_warning)
            else -> UiText(R.string.flag_rug_systematic, f.cycles)
        }
    }

    /** Is this flag serious enough to show in red. */
    fun isSevere(f: Flag): Boolean = when (f) {
        Flag.Delinquent, Flag.UnknownValidator, Flag.NoRewardLastEpoch, is Flag.HighCommission -> true
        is Flag.CommissionRug -> f.verdict != RugVerdict.WARNING
        else -> false
    }

    /** Verdict explanation for the validator detail screen. */
    fun rugVerdict(r: RugReport?, peakPercent: Int): UiText = when (r?.verdict) {
        null -> UiText(R.string.rug_unknown)
        RugVerdict.NONE -> UiText(R.string.rug_none)
        RugVerdict.WARNING -> UiText(R.string.rug_warning, peakPercent)
        RugVerdict.SYSTEMATIC -> UiText(R.string.rug_systematic, peakPercent, r.cycleCount)
        RugVerdict.ACTIVE -> UiText(R.string.rug_active, peakPercent, r.cycleCount)
    }

    /** Red banner on the report for a validator running SYSTEMATIC/ACTIVE rugs. */
    fun rugBanner(validator: String, r: RugReport, peakPercent: Int): UiText = when (r.verdict) {
        RugVerdict.ACTIVE -> UiText(R.string.banner_rug_active, Format.shortAddress(validator), peakPercent, r.cycleCount)
        else -> UiText(R.string.banner_rug_systematic, Format.shortAddress(validator), peakPercent, r.cycleCount)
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
        is Alert.CommissionRaised -> UiText(R.string.alert_raise_title, Format.shortAddress(a.vote), a.to)
        is Alert.RugActive -> UiText(R.string.alert_rug_title, Format.shortAddress(a.vote), a.percent)
    }

    /** Notification text; a raise late in the epoch is called out as the rug pattern with hours to payout. */
    fun alertBody(a: Alert): UiText = when (a) {
        is Alert.Delinquent -> UiText(R.string.alert_delinquent_body, Format.shortAddress(a.vote), Format.shortAddress(a.address))
        is Alert.CommissionRaised -> {
            val from = a.from?.let { "$it%" } ?: "?"
            if (a.lateInEpoch) {
                UiText(R.string.alert_raise_body_late, Format.shortAddress(a.vote), from, a.to, a.hoursLeft)
            } else {
                UiText(R.string.alert_raise_body, Format.shortAddress(a.vote), from, a.to)
            }
        }
        is Alert.RugActive -> if (a.lateInEpoch) {
            UiText(R.string.alert_rug_body_late, Format.shortAddress(a.vote), a.percent, a.previousCycles, a.hoursLeft)
        } else {
            UiText(R.string.alert_rug_body, Format.shortAddress(a.vote), a.percent, a.previousCycles)
        }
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
