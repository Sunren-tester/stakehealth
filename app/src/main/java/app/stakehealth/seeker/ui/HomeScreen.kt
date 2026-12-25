package app.stakehealth.seeker.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.stakehealth.seeker.R
import app.stakehealth.seeker.core.Flag
import app.stakehealth.seeker.core.WatchState
import app.stakehealth.seeker.data.Portfolio
import app.stakehealth.seeker.data.Report
import app.stakehealth.seeker.data.ReportStage

/** Validators with findings listed on Home; the rest is in the full report. */
private const val HOME_RISKS = 3

/** The user's own wallet at a glance, or the first steps while there is none. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(state: UiState, vm: StakeHealthViewModel, modifier: Modifier = Modifier, onConnectWallet: () -> Unit = {}) {
    val main = state.main
    if (state.mainWallet == null) {
        HomeList(modifier) {
            interruptedCard(state, vm)
            item { Text(stringResource(R.string.home_tagline), style = MaterialTheme.typography.headlineSmall) }
            connect(state, onConnectWallet)
            checkAddress(state, vm)
            item { SectionTitle(stringResource(R.string.home_how_title)) }
            item { Text(stringResource(R.string.home_how_body), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
        return
    }
    PullToRefreshBox(isRefreshing = false, onRefresh = vm::refreshMain, modifier = modifier.fillMaxSize()) {
        HomeList {
            interruptedCard(state, vm)
            when (main) {
                is ReportState.Ready -> dashboard(main, state.watch, vm)
                is ReportState.Failed -> item {
                    SectionCard {
                        Text(Texts.failure(main.failure).resolve(), style = MaterialTheme.typography.bodyLarge)
                        Button(onClick = vm::refreshMain, modifier = Modifier.fillMaxWidth().heightIn(min = TouchTarget)) { Text(stringResource(R.string.action_retry)) }
                    }
                }
                is ReportState.Loading -> item { StatusLine(null, main.progress, null) }
                else -> item { StatusLine(null, Progress(), null) }
            }
            // Signing needs the wallet to be connected in this session.
            if (state.connectedWallet == null) connect(state, onConnectWallet)
            checkAddress(state, vm)
        }
    }
}

@Composable
private fun HomeList(modifier: Modifier = Modifier, content: LazyListScope.() -> Unit) =
    LazyColumn(modifier.fillMaxSize(), contentPadding = ScreenPadding, verticalArrangement = Arrangement.spacedBy(12.dp), content = content)

private fun LazyListScope.dashboard(m: ReportState.Ready, watch: WatchState, vm: StakeHealthViewModel) {
    val r = m.report
    item { StatusLine(m.updatedAtMs, m.refreshing, m.refreshError) }
    item { ScoreCard(r, vm) }
    item { MoneyCard(r, vm::openMainReport) }
    item { EpochProgressCard(r, m.updatedAtMs) }
    item { MonitorCard(r, watch, vm) }
}

/** Total stake, value, last reward and the monthly estimate. */
@Composable
private fun MoneyCard(r: Report, onOpen: () -> Unit) {
    SectionCard(onClick = onOpen) {
        Text(stringResource(R.string.report_total_staked), style = MaterialTheme.typography.labelLarge, color = Palette.Muted)
        Text(personal(stringResource(R.string.sol_amount, Format.sol(Portfolio.staked(r)))), style = MaterialTheme.typography.displaySmall, fontWeight = FontWeight.Bold)
        val value = Portfolio.valueUsd(r)
        if (value != null) {
            Text(personal(stringResource(R.string.home_value, Format.usd(value))), style = MaterialTheme.typography.titleMedium)
        }
        val last = Portfolio.perEpoch(r).lastOrNull { it.epoch == r.epoch - 1 }
        Line(stringResource(R.string.home_last_epoch), last?.actual?.let { personal("+" + solText(it)) } ?: pendingText(r))
        Line(stringResource(R.string.home_month), Portfolio.monthlyEstimate(r)?.let { personal("≈ " + solText(it, 3)) } ?: pendingText(r))
        r.seeker?.takeIf { it.skrStaked.signum() > 0 }?.let { Line(stringResource(R.string.home_skr), personal(Format.amount(it.skrStaked, 0) + " SKR")) }
        if (value != null) CoinGeckoAttribution()
        Text(stringResource(R.string.home_open_report), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
    }
}

/** "Not available" once everything was read, an ellipsis while reading. */
@Composable
internal fun pendingText(r: Report): String = if (r.stage == ReportStage.FULL) stringResource(R.string.not_available) else "…"

@Composable
internal fun solText(lamports: Long, decimals: Int = 6): String =
    stringResource(R.string.sol_amount, Format.amount(Format.lamportsToSol(lamports.toULong()), decimals))

/** Label on the left, value on the right; read as one line by a screen reader. */
@Composable
internal fun Line(label: String, value: String) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(label, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
        Text(value, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
private fun ScoreCard(r: Report, vm: StakeHealthViewModel) {
    val score = Portfolio.score(r)
    val risks = Portfolio.risks(r).groupBy { it.vote }
    val band = homeBand(score, risks.values.flatten().map { it.flag })
    SectionCard {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            ScoreRing(score, band)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    stringResource(
                        when (band) {
                            ScoreBand.GOOD -> R.string.band_good
                            ScoreBand.FAIR -> R.string.band_fair
                            ScoreBand.BAD -> R.string.band_bad
                            ScoreBand.NOT_EARNING -> R.string.report_not_earning
                        },
                    ),
                    style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold, color = band.color(),
                )
                Text(
                    when {
                        risks.isNotEmpty() -> pluralStringResource(R.plurals.home_risks, risks.size, risks.size)
                        r.stage != ReportStage.FULL -> stringResource(R.string.home_checking)
                        r.stakeAccounts.isEmpty() -> stringResource(R.string.report_no_stake)
                        else -> stringResource(R.string.home_no_risks)
                    },
                    style = MaterialTheme.typography.bodyMedium,
                )
                if (score != null) Text(stringResource(R.string.home_score_note), style = MaterialTheme.typography.bodySmall, color = Palette.Muted)
            }
        }
        risks.entries.take(HOME_RISKS).forEach { (vote, list) ->
            val color = if (list.any { Texts.isSevere(it.flag) }) Palette.Bad else Palette.Fair
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                if (vote != null) Text("▲ " + validatorLabel(vote), style = MaterialTheme.typography.titleSmall, color = color)
                list.forEach { Text("• " + Texts.flag(it.flag, r.epoch).resolve(), style = MaterialTheme.typography.bodyMedium) }
                if (vote != null) TextButton(onClick = { vm.openMainValidator(vote) }) { Text(stringResource(R.string.home_details)) }
            }
        }
        if (risks.size > HOME_RISKS) TextButton(onClick = vm::openMainReport) { Text(stringResource(R.string.home_all_risks, risks.size)) }
    }
}

/** The average can be high while one validator takes everything: the headline follows the worst finding. */
internal fun homeBand(score: Int?, flags: List<Flag>): ScoreBand {
    val band = Format.scoreBand(score)
    return when {
        band == ScoreBand.NOT_EARNING -> band
        flags.any(Texts::isSevere) -> ScoreBand.BAD
        flags.isNotEmpty() && band == ScoreBand.GOOD -> ScoreBand.FAIR
        else -> band
    }
}

/** The score as a number inside a ring; the band is also written next to it. */
@Composable
private fun ScoreRing(score: Int?, band: ScoreBand) {
    val color = band.color()
    val track = MaterialTheme.colorScheme.surfaceVariant
    val label = if (score == null) stringResource(R.string.report_not_earning) else stringResource(R.string.score_description, score)
    Box(Modifier.size(88.dp).clearAndSetSemantics { contentDescription = label }, contentAlignment = Alignment.Center) {
        Canvas(Modifier.fillMaxSize()) {
            val w = 8.dp.toPx()
            val topLeft = Offset(w / 2, w / 2)
            val box = Size(size.width - w, size.height - w)
            drawArc(track, 0f, 360f, false, topLeft, box, style = Stroke(w))
            if (score != null) drawArc(color, -90f, 3.6f * score, false, topLeft, box, style = Stroke(w, cap = StrokeCap.Round))
        }
        Text(score?.toString() ?: "–", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
    }
}

@Composable
private fun EpochProgressCard(r: Report, updatedAtMs: Long?) {
    val ageMs = updatedAtMs?.let { System.currentTimeMillis() - it } ?: 0
    SectionCard {
        Text(stringResource(R.string.report_epoch, r.epoch), style = MaterialTheme.typography.titleMedium)
        LinearProgressIndicator(progress = { Format.epochProgress(r.slotIndex, r.slotsInEpoch) }, modifier = Modifier.fillMaxWidth())
        val left = Format.approxDuration(Format.epochRemainingMs(r.slotIndex, r.slotsInEpoch, r.slotTimeMs, ageMs))
        Text(
            if (left != null) stringResource(R.string.home_next_reward, r.epoch, left) else stringResource(R.string.report_epoch_ends_unknown),
            style = MaterialTheme.typography.bodyMedium,
        )
    }
}

@Composable
private fun MonitorCard(r: Report, watch: WatchState, vm: StakeHealthViewModel) {
    val entry = watch.entry(r.wallet)
    SectionCard(onClick = { vm.selectTab(Screen.Alerts) }) {
        Text(stringResource(R.string.home_monitoring), style = MaterialTheme.typography.titleMedium)
        if (entry == null) {
            Text(stringResource(R.string.home_monitoring_off), style = MaterialTheme.typography.bodyMedium, color = Palette.Fair)
            if (r.stage == ReportStage.FULL) {
                Button(onClick = vm::toggleWatchMain, modifier = Modifier.fillMaxWidth().heightIn(min = TouchTarget)) { Text(stringResource(R.string.watch_wallet)) }
            }
        } else {
            val check = Texts.checkStatus(watch, System.currentTimeMillis())
            Text(check.text.resolve(), style = MaterialTheme.typography.bodyMedium, color = if (check.late) Palette.Fair else MaterialTheme.colorScheme.onSurface)
            Text(pluralStringResource(R.plurals.streak_count, entry.streak.count, entry.streak.count), style = MaterialTheme.typography.bodyMedium)
        }
    }
}

private fun LazyListScope.interruptedCard(state: UiState, vm: StakeHealthViewModel) {
    val p = state.interrupted ?: return
    item {
        SectionCard {
            Text(stringResource(R.string.interrupted_title), style = MaterialTheme.typography.titleMedium, color = Palette.Fair)
            Text(stringResource(R.string.interrupted_body, Format.shortAddress(p.stakeAccount)), style = MaterialTheme.typography.bodyMedium)
            Button(onClick = vm::checkInterrupted, modifier = Modifier.fillMaxWidth().heightIn(min = TouchTarget)) {
                Text(stringResource(R.string.interrupted_check))
            }
            TextButton(onClick = vm::dismissInterrupted) { Text(stringResource(R.string.interrupted_dismiss)) }
        }
    }
}

/** Mobile Wallet Adapter: authorize to learn the public key, then check it (connecting signs nothing). */
private fun LazyListScope.connect(state: UiState, onConnectWallet: () -> Unit) {
    item {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            val button = Modifier.fillMaxWidth().heightIn(min = TouchTarget)
            if (state.mainWallet == null) {
                Button(onClick = onConnectWallet, modifier = button) { Text(stringResource(R.string.home_connect_wallet), style = MaterialTheme.typography.titleMedium) }
            } else {
                OutlinedButton(onClick = onConnectWallet, modifier = button) { Text(stringResource(R.string.home_connect_to_sign)) }
            }
            Text(
                when (state.walletError) {
                    WalletError.NO_WALLET -> stringResource(R.string.wallet_none)
                    WalletError.FAILED -> stringResource(R.string.wallet_failed)
                    null -> stringResource(R.string.home_connect_note)
                },
                style = MaterialTheme.typography.bodySmall,
                color = if (state.walletError != null) Palette.Fair else MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

private fun LazyListScope.checkAddress(state: UiState, vm: StakeHealthViewModel) {
    item { SectionTitle(stringResource(if (state.mainWallet == null) R.string.home_check_first else R.string.home_check_title)) }
    item {
        val clipboard = LocalClipboardManager.current
        OutlinedTextField(
            value = state.addressInput,
            onValueChange = vm::onAddressChange,
            modifier = Modifier.fillMaxWidth(),
            label = { Text(stringResource(R.string.home_address_label)) },
            placeholder = { Text(stringResource(R.string.home_address_hint)) },
            singleLine = true,
            isError = state.addressInvalid,
            supportingText = if (state.addressInvalid) {
                { Text(stringResource(R.string.home_invalid_address)) }
            } else {
                null
            },
            textStyle = MaterialTheme.typography.bodyLarge.copy(fontFamily = FontFamily.Monospace),
            trailingIcon = {
                TextButton(onClick = { clipboard.getText()?.text?.let(vm::onAddressChange) }) { Text(stringResource(R.string.home_paste)) }
            },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Ascii, imeAction = ImeAction.Go, autoCorrectEnabled = false),
            keyboardActions = KeyboardActions(onGo = { vm.check() }),
        )
    }
    item {
        OutlinedButton(onClick = { vm.check() }, modifier = Modifier.fillMaxWidth().heightIn(min = TouchTarget)) {
            Text(stringResource(R.string.home_check), style = MaterialTheme.typography.titleMedium)
        }
    }
    val recent = state.recent.filter { it != state.mainWallet }
    if (recent.isNotEmpty()) {
        item { SectionTitle(stringResource(R.string.home_recent)) }
        items(recent, key = { it }) { a ->
            SectionCard(onClick = { vm.check(a) }) {
                Text(
                    LocalNames.current[a] ?: personal(a), maxLines = 1, overflow = TextOverflow.Ellipsis,
                    fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(vertical = 8.dp),
                )
            }
        }
    }
}
