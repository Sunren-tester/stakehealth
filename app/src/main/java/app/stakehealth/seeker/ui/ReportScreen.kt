package app.stakehealth.seeker.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.stakehealth.seeker.R
import app.stakehealth.seeker.core.StakeRewards
import app.stakehealth.seeker.core.WatchState
import app.stakehealth.seeker.data.SeekerHoldings
import app.stakehealth.seeker.data.LstHolding
import app.stakehealth.seeker.data.Report
import app.stakehealth.seeker.data.ReportStage
import app.stakehealth.seeker.data.StakeEntry
import java.math.BigDecimal

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ReportScreen(
    state: ReportState,
    vm: StakeHealthViewModel,
    modifier: Modifier = Modifier,
    watch: WatchState = WatchState(),
    watchLimitHit: Boolean = false,
    proof: ProofState = ProofState.None,
    signer: WalletSigner? = null,
    mainWallet: String? = null,
) {
    when (state) {
        ReportState.Idle, is ReportState.ValidatorReady -> Unit
        is ReportState.Loading -> LoadingView(state.wallet, state.progress, modifier)
        is ReportState.Failed -> FailureView(state.failure, onRetry = vm::retry, onBack = { vm.back() }, modifier = modifier)
        is ReportState.Ready -> PullToRefreshBox(
            isRefreshing = state.refreshing != null,
            onRefresh = vm::refresh,
            modifier = modifier.fillMaxSize(),
        ) {
            ReportContent(
                state, watch, watchLimitHit, onValidator = vm::openValidator, onToggleWatch = vm::toggleWatchWallet,
                proof = proof.takeIf { proofWallet(it) == state.report.wallet } ?: ProofState.None,
                onSignProof = { signer?.let(vm::verifyWallet) },
                canUnstake = { signer != null && vm.canUnstake(it.account) },
                onUnstake = { vm.openUnstake(it.account.pubkey) },
                onUseAsMain = if (mainWallet == state.report.wallet) null else { { vm.setMainWallet(state.report.wallet) } },
            )
        }
    }
}

@Composable
private fun LoadingView(wallet: String, progress: Progress, modifier: Modifier) {
    Column(modifier.fillMaxSize().padding(ScreenPadding), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(stringResource(R.string.loading_title, personal(Format.shortAddress(wallet))), style = MaterialTheme.typography.headlineSmall)
        ProgressBar(progress)
        progress.steps.forEachIndexed { i, s ->
            val current = i == progress.steps.lastIndex
            Text(
                (if (current) "• " else "✓ ") + Texts.step(s).resolve(),
                style = MaterialTheme.typography.bodyLarge,
                color = if (current) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Text(stringResource(R.string.loading_note), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun ProgressBar(progress: Progress) {
    val f = progress.fraction
    if (f == null) {
        LinearProgressIndicator(Modifier.fillMaxWidth())
    } else {
        LinearProgressIndicator(progress = { f }, modifier = Modifier.fillMaxWidth())
    }
}

@Composable
fun FailureView(failure: Failure, onRetry: () -> Unit, onBack: () -> Unit, modifier: Modifier = Modifier) {
    Column(modifier.fillMaxSize().padding(ScreenPadding), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Text(stringResource(R.string.error_title), style = MaterialTheme.typography.headlineSmall)
        Text(Texts.failure(failure).resolve(), style = MaterialTheme.typography.bodyLarge)
        // Retrying an invalid address or a pool wallet gives the same answer; offer to change it instead.
        if (failure is Failure.Network || failure is Failure.RateLimited) {
            Button(onClick = onRetry, modifier = Modifier.fillMaxWidth().heightIn(min = TouchTarget)) {
                Text(stringResource(R.string.action_retry))
            }
        }
        OutlinedButton(onClick = onBack, modifier = Modifier.fillMaxWidth().heightIn(min = TouchTarget)) {
            Text(stringResource(R.string.action_edit_address))
        }
    }
}

@Composable
private fun ReportContent(
    state: ReportState.Ready,
    watch: WatchState,
    watchLimitHit: Boolean,
    onValidator: (String) -> Unit,
    onToggleWatch: () -> Unit,
    proof: ProofState,
    onSignProof: () -> Unit,
    canUnstake: (StakeEntry) -> Boolean,
    onUnstake: (StakeEntry) -> Unit,
    onUseAsMain: (() -> Unit)?,
) {
    val r = state.report
    val ageMs = state.updatedAtMs?.let { System.currentTimeMillis() - it } ?: 0
    LazyColumn(Modifier.fillMaxSize(), contentPadding = ScreenPadding, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item { StatusLine(state.updatedAtMs, state.refreshing, state.refreshError) }
        items(banners(r)) { Banner(it.resolve()) }
        item { Header(r, ageMs) }
        onUseAsMain?.let { use ->
            item {
                OutlinedButton(onClick = use, modifier = Modifier.fillMaxWidth().heightIn(min = TouchTarget)) { Text(stringResource(R.string.report_use_as_main)) }
            }
        }
        r.seeker?.let { sk -> item { SeekerCard(sk) } }
        if (proof != ProofState.None) item { ProofCard(proof, onSignProof) }
        item {
            val entry = watch.entry(r.wallet)
            EpochCard(
                epoch = r.epoch, slotIndex = r.slotIndex, slotsInEpoch = r.slotsInEpoch, slotTimeMs = r.slotTimeMs,
                streak = entry?.streak, watched = entry != null, limitHit = watchLimitHit, onToggleWatch = onToggleWatch,
                verified = entry?.verified == true, ageMs = ageMs,
            )
        }

        item { SectionTitle(stringResource(R.string.report_stake_accounts)) }
        if (r.stakeAccounts.isEmpty()) {
            item { Text(stringResource(R.string.report_no_stake), style = MaterialTheme.typography.bodyLarge) }
        }
        items(sortedStakes(r), key = { it.account.pubkey }) { s ->
            StakeCard(
                s, r, onClick = s.account.voter?.takeIf { v -> r.validators.any { it.vote == v } }?.let { v -> { onValidator(v) } },
                onUnstake = if (canUnstake(s)) { { onUnstake(s) } } else null,
            )
        }

        if (r.lsts.isNotEmpty()) {
            item { SectionTitle(stringResource(R.string.report_lst_title)) }
            items(r.lsts, key = { it.mint }) { LstCard(it) }
            item { CoinGeckoAttribution() }
        }

        if (r.warnings.isNotEmpty()) {
            item { SectionTitle(stringResource(R.string.report_warnings)) }
            items(r.warnings) { w ->
                Text("• $w", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

/** Worst accounts first; not-earning ones last. */
private fun sortedStakes(r: Report): List<StakeEntry> =
    r.stakeAccounts.sortedWith(compareBy<StakeEntry> { it.health.score ?: Int.MAX_VALUE }.thenByDescending { it.lamports })

/** At most one banner per validator the user stakes with. */
fun banners(r: Report): List<UiText> = r.validators.mapNotNull { v -> v.commission?.let { Texts.banner(v.vote, it) } }

/** Progress, age of the data, and whether it is a saved report shown because the network did not answer. */
@Composable
internal fun StatusLine(updatedAtMs: Long?, refreshing: Progress?, error: Failure?) {
    val ago = updatedAtMs?.let { Format.ago(System.currentTimeMillis() - it) }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (refreshing != null) {
            ProgressBar(refreshing)
            val step = refreshing.steps.lastOrNull()?.let { Texts.step(it).resolve() } ?: stringResource(R.string.report_refreshing)
            Text(
                if (ago != null) stringResource(R.string.report_saved, ago) else stringResource(R.string.report_loading_more, step),
                style = MaterialTheme.typography.bodySmall,
            )
        } else if (error != null) {
            Text(stringResource(R.string.report_refresh_failed, Texts.failure(error).resolve()), color = Palette.Bad)
            if (ago != null) Text(stringResource(R.string.report_offline, ago), style = MaterialTheme.typography.bodyMedium)
        } else if (ago != null) {
            Text(stringResource(R.string.report_updated, ago), style = MaterialTheme.typography.bodySmall, color = Palette.Muted)
        }
    }
}

@Composable
private fun Banner(text: String) {
    Box(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Palette.BannerBg).padding(16.dp),
    ) {
        Text(text, color = Color.White, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
private fun Header(r: Report, ageMs: Long) {
    val total = Format.totalLamports(r)
    SectionCard {
        Text(stringResource(R.string.report_total_staked), style = MaterialTheme.typography.labelLarge, color = Palette.Muted)
        Text(personal(stringResource(R.string.sol_amount, Format.sol(total))), style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
        Format.usdValue(total, r.solUsd)?.let {
            Text(personal(stringResource(R.string.report_usd_value, Format.usd(it))), style = MaterialTheme.typography.titleMedium)
            CoinGeckoAttribution()
        }
        Spacer(Modifier.padding(top = 4.dp))
        Text(stringResource(R.string.report_epoch, r.epoch), style = MaterialTheme.typography.titleSmall)
        LinearProgressIndicator(progress = { Format.epochProgress(r.slotIndex, r.slotsInEpoch) }, modifier = Modifier.fillMaxWidth())
        val left = Format.approxDuration(Format.epochRemainingMs(r.slotIndex, r.slotsInEpoch, r.slotTimeMs, ageMs))
        Text(
            if (left != null) stringResource(R.string.report_epoch_ends, left) else stringResource(R.string.report_epoch_ends_unknown),
            style = MaterialTheme.typography.bodyMedium,
        )
        r.slotTimeMs?.let {
            Text(stringResource(R.string.report_slot_time, Format.slotTime(it)), style = MaterialTheme.typography.bodySmall, color = Palette.Muted)
        }
    }
}

@Composable
private fun StakeCard(s: StakeEntry, r: Report, onClick: (() -> Unit)?, onUnstake: (() -> Unit)?) {
    SectionCard(onClick = onClick) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(personal(stringResource(R.string.sol_amount, Format.sol(s.lamports))), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
                Text(
                    s.account.voter?.let { stringResource(R.string.report_validator, validatorLabel(it)) }
                        ?: stringResource(R.string.report_not_delegated),
                    style = MaterialTheme.typography.bodyMedium,
                )
                if (s.account.voter != null) {
                    Text(Texts.commission(s.displayedBps, s.commission).resolve(), style = MaterialTheme.typography.bodyMedium)
                }
            }
            Spacer(Modifier.width(12.dp))
            ScoreBadge(s.health.score)
        }
        if (s.health.flags.isEmpty() && r.stage == ReportStage.FULL) {
            Text(stringResource(R.string.report_no_issues), color = Palette.Good, style = MaterialTheme.typography.bodyMedium)
        }
        s.health.flags.forEach { f ->
            Text(
                "• " + Texts.flag(f, r.epoch).resolve(),
                color = if (Texts.isSevere(f)) Palette.Bad else MaterialTheme.colorScheme.onSurface,
                style = MaterialTheme.typography.bodyMedium,
            )
        }
        s.rewards?.let { RewardsBlock(it, r.solUsd) }
        if (onUnstake != null) {
            OutlinedButton(onClick = onUnstake, modifier = Modifier.fillMaxWidth().heightIn(min = TouchTarget)) {
                Text(stringResource(R.string.unstake_button))
            }
        }
        if (onClick != null) {
            Text(stringResource(R.string.report_open_validator), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
        }
    }
}

@Composable
private fun LstCard(h: LstHolding) {
    val symbol = h.symbol ?: h.name ?: Format.shortAddress(h.mint)
    SectionCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("${personal(Format.amount(h.amount))} $symbol", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
            h.valueUsd?.let { Text(stringResource(R.string.report_lst_value, personal(Format.usd(it))), style = MaterialTheme.typography.titleMedium) }
        }
        Text(stringResource(R.string.report_lst_price_sol, symbol, Format.amount(h.priceInSol)), style = MaterialTheme.typography.bodyMedium)
        Text(
            h.estimatedPriceImpact?.let { stringResource(R.string.report_lst_exit, Format.percent(it)) }
                ?: stringResource(R.string.report_lst_exit_unknown),
            style = MaterialTheme.typography.bodyMedium,
            color = if (h.exitRisk) Palette.Fair else MaterialTheme.colorScheme.onSurface,
        )
        h.topPoolName?.let { Text(stringResource(R.string.report_lst_pool, it), style = MaterialTheme.typography.bodySmall, color = Palette.Muted) }
        if (h.exitRisk) Text(stringResource(R.string.report_lst_risk), style = MaterialTheme.typography.labelLarge, color = Palette.Fair)
        GeckoTerminalAttribution()
    }
}

/** Seeker-only holdings: the Seeker Genesis Token (checked on-chain) and SKR valued with CoinGecko. */
@Composable
private fun SeekerCard(s: SeekerHoldings) {
    SectionCard {
        Text(stringResource(R.string.seeker_title), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
        if (s.genesisToken) {
            Text(stringResource(R.string.seeker_genesis), style = MaterialTheme.typography.bodyLarge, color = Palette.Good, fontWeight = FontWeight.SemiBold)
        }
        if (s.skr.signum() > 0) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("${personal(Format.amount(s.skr, 2))} SKR", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                s.skrUsd?.let { Text(stringResource(R.string.report_lst_value, personal(Format.usd(it))), style = MaterialTheme.typography.titleMedium) }
            }
            if (s.skrStaked.signum() > 0) {
                Text(stringResource(R.string.seeker_skr_staked, personal(Format.amount(s.skrStaked, 2))), style = MaterialTheme.typography.bodyMedium)
            }
            s.skrPriceUsd?.let { Text(stringResource(R.string.seeker_skr_price, it.stripTrailingZeros().round(java.math.MathContext(4)).toPlainString()), style = MaterialTheme.typography.bodyMedium) }
            CoinGeckoAttribution()
        }
    }
}

/** What was received (fact), what the hidden rate cost (estimate), what comes next (forecast). */
@Composable
internal fun RewardsBlock(w: StakeRewards, solUsd: BigDecimal?) {
    @Composable fun sol(lamports: Long) = personal(Format.amount(Format.lamportsToSol(lamports.toULong()), 6))
    val actual = w.actual
    Text(
        if (actual == null) stringResource(R.string.rewards_unavailable)
        else pluralStringResource(R.plurals.rewards_received, w.knownEpochs, w.knownEpochs, sol(actual)),
        style = MaterialTheme.typography.bodyMedium,
    )
    w.missed?.let { missed ->
        val usd = Format.usdValue(missed.toULong(), solUsd)
        Text(
            pluralStringResource(R.plurals.rewards_missed, w.missedEpochs, w.missedEpochs, sol(missed)) +
                (usd?.let { " " + stringResource(R.string.rewards_missed_usd, personal(Format.usd(it))) } ?: ""),
            style = MaterialTheme.typography.bodyMedium, color = Palette.Bad,
        )
        if (usd != null) CoinGeckoAttribution()
    }
    w.atRisk?.let { k ->
        val amount = sol(k.lamportsPerEpoch)
        Text(
            k.fromEpoch?.let { stringResource(R.string.rewards_at_risk, amount, Format.bps(k.rateBps), it) }
                ?: stringResource(R.string.rewards_at_risk_pattern, amount, Format.bps(k.rateBps)),
            style = MaterialTheme.typography.bodyMedium, color = Palette.Fair,
        )
    }
    Text(stringResource(R.string.rewards_note), style = MaterialTheme.typography.bodySmall, color = Palette.Muted)
}

private fun proofWallet(p: ProofState): String? = when (p) {
    is ProofState.Ready -> p.wallet
    is ProofState.Signing -> p.wallet
    is ProofState.Verified -> p.wallet
    is ProofState.Failed -> p.wallet
    ProofState.None -> null
}
