package app.stakehealth.seeker.ui

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.stakehealth.seeker.R
import app.stakehealth.seeker.core.CommissionAssessment
import app.stakehealth.seeker.core.CommissionRule
import app.stakehealth.seeker.core.Evidence
import app.stakehealth.seeker.core.EvidenceKind
import app.stakehealth.seeker.core.WatchState
import app.stakehealth.seeker.data.HISTORY_SIGNATURE_LIMIT
import app.stakehealth.seeker.data.ValidatorEntry
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.pulltorefresh.PullToRefreshBox

/**
 * Validator detail: from a wallet report (tap on a stake card) or, when a vote account was entered on
 * Home, from a [ValidatorReport] (then with epoch timing, refresh and notes).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ValidatorScreen(
    state: ReportState,
    vote: String,
    vm: StakeHealthViewModel,
    modifier: Modifier = Modifier,
    watch: WatchState = WatchState(),
    watchLimitHit: Boolean = false,
) {
    val watchToggle: @Composable () -> Unit = {
        SectionCard {
            WatchToggle(stringResource(R.string.watch_validator), watch.entry(vote) != null, watchLimitHit) { vm.toggleWatchValidator(vote) }
        }
    }
    when (state) {
        is ReportState.Ready -> {
            val v = state.report.validators.firstOrNull { it.vote == vote }
            if (v == null) {
                Text(stringResource(R.string.validator_not_found), modifier = modifier.fillMaxSize().padding(ScreenPadding), style = MaterialTheme.typography.bodyLarge)
            } else {
                val yourStake = state.report.stakeAccounts.filter { it.account.voter == vote }.fold(0uL) { s, e -> s + e.lamports }
                ValidatorContent(v, yourStake, direct = null, watchToggle = watchToggle, modifier = modifier)
            }
        }
        is ReportState.ValidatorReady -> PullToRefreshBox(
            isRefreshing = state.refreshing != null,
            onRefresh = vm::refresh,
            modifier = modifier.fillMaxSize(),
        ) {
            ValidatorContent(state.validator.validator, yourStake = null, direct = state, watchToggle = watchToggle)
        }
        is ReportState.Loading -> ReportScreen(state, vm, modifier)
        is ReportState.Failed -> ReportScreen(state, vm, modifier)
        ReportState.Idle -> Unit
    }
}

@Composable
private fun ValidatorContent(
    v: ValidatorEntry,
    yourStake: ULong?,
    direct: ReportState.ValidatorReady?,
    watchToggle: @Composable () -> Unit,
    modifier: Modifier = Modifier,
) {
    val ctx = LocalContext.current
    val vote = v.vote
    val rows = v.history?.let(Format::historyRows).orEmpty()
    val ageMs = direct?.updatedAtMs?.let { System.currentTimeMillis() - it } ?: 0

    LazyColumn(modifier.fillMaxSize(), contentPadding = ScreenPadding, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (direct != null) item { StatusLine(direct.updatedAtMs, direct.refreshing, direct.refreshError) }
        direct?.validator?.let { r ->
            item {
                SectionCard {
                    Text(stringResource(R.string.report_epoch, r.epoch), style = MaterialTheme.typography.titleSmall)
                    LinearProgressIndicator(progress = { Format.epochProgress(r.slotIndex, r.slotsInEpoch) }, modifier = Modifier.fillMaxWidth())
                    val left = Format.approxDuration(Format.epochRemainingMs(r.slotIndex, r.slotsInEpoch, r.slotTimeMs, ageMs))
                    Text(
                        if (left != null) stringResource(R.string.report_epoch_ends, left) else stringResource(R.string.report_epoch_ends_unknown),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            }
        }
        item {
            SectionCard {
                LocalNames.current[vote]?.let { Field(stringResource(R.string.validator_name), it) }
                Field(stringResource(R.string.validator_vote_account), vote, mono = true)
                Field(stringResource(R.string.validator_withdrawer), v.voteAccount?.authorizedWithdrawer ?: stringResource(R.string.validator_unknown), mono = true)
                Field(
                    stringResource(R.string.validator_commission),
                    (v.commission?.displayedBps ?: v.info?.commissionBps)?.let(Format::bps) ?: stringResource(R.string.validator_unknown),
                )
                Field(stringResource(R.string.validator_charged), chargedText(v.commission))
                nextText(v.commission)?.let { Field(stringResource(R.string.validator_next), it) }
                Field(
                    stringResource(R.string.validator_status),
                    when {
                        v.info == null -> stringResource(R.string.validator_unlisted)
                        v.info.delinquent -> stringResource(R.string.validator_delinquent)
                        else -> stringResource(R.string.validator_voting)
                    },
                )
                v.info?.let { Field(stringResource(R.string.validator_total_stake), stringResource(R.string.sol_amount, Format.sol(it.activatedStake, 0))) }
                yourStake?.let { Field(stringResource(R.string.validator_your_stake), personal(stringResource(R.string.sol_amount, Format.sol(it)))) }
                OutlinedButton(
                    onClick = { openUrl(ctx, Format.solscanAccount(vote)) },
                    modifier = Modifier.fillMaxWidth().heightIn(min = TouchTarget),
                ) { Text(stringResource(R.string.validator_open_solscan)) }
            }
        }
        item { watchToggle() }
        item { SectionTitle(stringResource(R.string.validator_rug_title)) }
        val c = v.commission
        if (c == null) {
            item { Text(stringResource(R.string.validator_checking), style = MaterialTheme.typography.bodyLarge) }
        } else {
            if (c.evidence.isEmpty()) item { Text(stringResource(R.string.evidence_none), style = MaterialTheme.typography.bodyLarge) }
            items(c.evidence) { EvidenceCard(it) }
            item { Text(stringResource(R.string.evidence_disclaimer), style = MaterialTheme.typography.bodySmall, color = Palette.Muted) }
        }
        item { SectionTitle(stringResource(R.string.validator_history_title)) }
        item {
            Text(
                stringResource(R.string.validator_history_note, HISTORY_SIGNATURE_LIMIT),
                style = MaterialTheme.typography.bodySmall, color = Palette.Muted,
            )
        }
        v.error?.let { e -> item { Text(stringResource(R.string.validator_history_error, e), color = Palette.Fair) } }
        if (rows.isEmpty() && v.error == null && v.history != null) {
            item { Text(stringResource(R.string.validator_history_empty), style = MaterialTheme.typography.bodyMedium) }
        }
        items(rows) { row -> HistoryCard(row, onOpenTx = { sig -> openUrl(ctx, Format.solscanTx(sig)) }) }
        direct?.validator?.warnings?.takeIf { it.isNotEmpty() }?.let { ws ->
            item { SectionTitle(stringResource(R.string.report_warnings)) }
            items(ws) { w -> Text("• $w", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
    }
}

/** Charged commission per closed epoch, newest first, or why it is not known. */
@Composable
private fun chargedText(c: CommissionAssessment?): String {
    if (c == null) return stringResource(R.string.validator_checking)
    val rows = c.payouts.mapNotNull { p -> p.chargedBps?.let { p.epoch to it } }
    if (rows.isEmpty()) return stringResource(R.string.validator_charged_unavailable, Texts.gap(c.gap).resolve())
    return rows.map { (e, bps) -> stringResource(R.string.validator_charged_row, e, Format.bps(bps)) }.joinToString("\n")
}

/** Rates of the running and the next epoch: already decided, whatever the validator shows now. */
@Composable
private fun nextText(c: CommissionAssessment?): String? {
    if (c == null) return null
    val rows = listOf(c.currentEpoch to c.currentEpochBps, c.currentEpoch + 1 to c.nextEpochBps).mapNotNull { (e, bps) -> bps?.let { e to it } }
    return rows.map { (e, bps) -> stringResource(R.string.validator_next_row, e, Format.bps(bps)) }.joinToString("\n").ifEmpty { null }
}

@Composable
private fun EvidenceCard(e: Evidence) {
    val color = when (e.kind) {
        EvidenceKind.CONFIRMED_REDUCTION, EvidenceKind.REPEATED_PATTERN -> Palette.Bad
        EvidenceKind.SCHEDULED_INCREASE, EvidenceKind.EFFECTIVE_INCREASE -> Palette.Fair
        EvidenceKind.COMMISSION_CHANGED, EvidenceKind.INSUFFICIENT_DATA -> MaterialTheme.colorScheme.onSurface
    }
    SectionCard {
        Text(Texts.evidenceTitle(e).resolve(), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, color = color)
        Text(Texts.evidenceBody(e).resolve(), style = MaterialTheme.typography.bodyLarge)
        if (e.kind != EvidenceKind.INSUFFICIENT_DATA) {
            Text(
                stringResource(R.string.evidence_source, Texts.source(e.source).resolve(), Texts.confidence(e.confidence).resolve()),
                style = MaterialTheme.typography.bodySmall, color = Palette.Muted,
            )
        }
    }
}

@Composable
private fun HistoryCard(row: HistoryRow, onOpenTx: (String) -> Unit) {
    SectionCard {
        Text(
            stringResource(R.string.validator_history_change, row.fromBps?.let(Format::bps) ?: stringResource(R.string.unknown_percent), Format.bps(row.toBps)),
            style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold,
        )
        Text(stringResource(R.string.validator_history_row, row.epoch, Format.integer(row.slotIndex)), style = MaterialTheme.typography.bodyMedium)
        Text(
            stringResource(R.string.validator_history_applies, CommissionRule.firstRewardEpoch(row.epoch)),
            style = MaterialTheme.typography.bodySmall, color = Palette.Muted,
        )
        row.change.signature?.let { sig ->
            TextButton(onClick = { onOpenTx(sig) }, modifier = Modifier.heightIn(min = 48.dp)) {
                Text(stringResource(R.string.validator_open_tx) + " " + Format.shortAddress(sig))
            }
        }
    }
}

@Composable
private fun Field(label: String, value: String, mono: Boolean = false) {
    Column {
        Text(label, style = MaterialTheme.typography.labelMedium, color = Palette.Muted)
        SelectionContainer {
            Text(value, style = MaterialTheme.typography.bodyLarge, fontFamily = if (mono) FontFamily.Monospace else FontFamily.Default)
        }
    }
}

internal fun openUrl(ctx: Context, url: String) {
    try {
        ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
    } catch (_: ActivityNotFoundException) {
        // No browser installed; nothing sensible to do on a read-only screen.
    }
}
