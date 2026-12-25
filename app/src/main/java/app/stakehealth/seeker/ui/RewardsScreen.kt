package app.stakehealth.seeker.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import app.stakehealth.seeker.R
import app.stakehealth.seeker.data.EpochTotal
import app.stakehealth.seeker.data.Portfolio
import app.stakehealth.seeker.data.Report
import app.stakehealth.seeker.data.ReportStage

/** Rewards of the user's wallet: received (fact), estimates and forecast, each named as such. */
@Composable
fun RewardsScreen(state: UiState, vm: StakeHealthViewModel, modifier: Modifier = Modifier) {
    val m = state.main as? ReportState.Ready
    LazyColumn(modifier.fillMaxSize(), contentPadding = ScreenPadding, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (m == null) {
            item {
                Text(
                    stringResource(if (state.mainWallet == null) R.string.validators_no_wallet else R.string.home_checking),
                    style = MaterialTheme.typography.bodyLarge,
                )
            }
            return@LazyColumn
        }
        val r = m.report
        item { StatusLine(m.updatedAtMs, m.refreshing, m.refreshError) }
        item { ReceivedCard(r) }
        item { EstimateCard(r) }
        val earning = r.stakeAccounts.filter { it.rewards != null }
        if (earning.isNotEmpty()) {
            item { SectionTitle(stringResource(R.string.rewards_by_account)) }
            items(earning, key = { it.account.pubkey }) { s ->
                val vote = s.account.voter
                SectionCard(onClick = vote?.let { v -> { vm.openMainValidator(v) } }) {
                    Text(vote?.let { validatorLabel(it) } ?: stringResource(R.string.report_not_delegated), style = MaterialTheme.typography.titleSmall)
                    Text(personal(stringResource(R.string.sol_amount, Format.sol(s.lamports))), style = MaterialTheme.typography.bodyMedium, color = Palette.Muted)
                    RewardsBlock(s.rewards!!, r.solUsd)
                }
            }
        }
    }
}

@Composable
private fun ReceivedCard(r: Report) {
    val epochs = Portfolio.perEpoch(r)
    val known = epochs.mapNotNull { it.actual }
    SectionCard {
        Text(pluralStringResource(R.plurals.rewards_title, known.size, known.size), style = MaterialTheme.typography.labelLarge, color = Palette.Muted)
        if (known.isEmpty()) {
            Text(pendingText(r), style = MaterialTheme.typography.headlineMedium)
        } else {
            Text(personal(solText(known.sum())), style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
            Format.usdValue(known.sum().toULong(), r.solUsd)?.let {
                Text(personal(stringResource(R.string.rewards_usd_today, Format.usd(it))), style = MaterialTheme.typography.bodyMedium)
                CoinGeckoAttribution()
            }
        }
        if (epochs.isNotEmpty()) EpochBars(epochs)
        Text(stringResource(R.string.rewards_mev_note), style = MaterialTheme.typography.bodySmall, color = Palette.Muted)
    }
}

/** One bar per closed epoch from a common zero line, each with its value; an unread epoch has no bar. */
@Composable
private fun EpochBars(epochs: List<EpochTotal>) {
    val max = epochs.maxOf { it.actual ?: 0 }.coerceAtLeast(1)
    val hidden = LocalHidden.current
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Bottom) {
        epochs.forEach { e ->
            val value = e.actual?.let { personal(Format.amount(Format.lamportsToSol(it.toULong()), 5)) } ?: stringResource(R.string.unknown_percent)
            val description = stringResource(R.string.rewards_bar, e.epoch, value)
            Column(
                Modifier.weight(1f).clearAndSetSemantics { contentDescription = description },
                horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(value, style = MaterialTheme.typography.labelMedium, maxLines = 1, textAlign = TextAlign.Center)
                Box(Modifier.height(96.dp).fillMaxWidth(), contentAlignment = Alignment.BottomCenter) {
                    // Equal bars while hidden: their heights would give the proportions away.
                    val part = if (e.actual == null) 0f else if (hidden) 0.5f else e.actual.toFloat() / max
                    if (part > 0f) {
                        Box(
                            Modifier.width(24.dp).fillMaxHeight(part.coerceAtLeast(0.02f))
                                .background(MaterialTheme.colorScheme.primary, RoundedCornerShape(topStart = 4.dp, topEnd = 4.dp)),
                        )
                    }
                }
                Box(Modifier.fillMaxWidth().height(1.dp).background(MaterialTheme.colorScheme.outlineVariant))
                Text(e.epoch.toString(), style = MaterialTheme.typography.labelMedium, color = Palette.Muted)
            }
        }
    }
}

/** "None found" only after everything was read. */
@Composable
private fun noneFound(r: Report) = if (r.stage == ReportStage.FULL) stringResource(R.string.rewards_none_found) else "…"

@Composable
private fun EstimateCard(r: Report) {
    SectionCard {
        Text(stringResource(R.string.rewards_estimates), style = MaterialTheme.typography.titleMedium)
        Line(stringResource(R.string.home_month), Portfolio.monthlyEstimate(r)?.let { personal("≈ " + solText(it, 4)) } ?: pendingText(r))
        Line(stringResource(R.string.rewards_rate), Portfolio.yearlyRate(r)?.let { "≈ " + Format.percent(it) } ?: pendingText(r))
        Line(stringResource(R.string.rewards_missed_total), Portfolio.missed(r)?.let { personal("≈ " + solText(it)) } ?: noneFound(r))
        Line(stringResource(R.string.rewards_risk_total), Portfolio.atRiskPerEpoch(r)?.let { personal("≈ " + solText(it)) } ?: noneFound(r))
        Text(stringResource(R.string.rewards_estimates_note), style = MaterialTheme.typography.bodySmall, color = Palette.Muted)
    }
}
