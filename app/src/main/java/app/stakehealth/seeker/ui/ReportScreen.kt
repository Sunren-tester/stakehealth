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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.stakehealth.seeker.R
import app.stakehealth.seeker.core.LostRewards
import app.stakehealth.seeker.core.RugVerdict
import app.stakehealth.seeker.core.WatchState
import app.stakehealth.seeker.data.SeekerHoldings
import app.stakehealth.seeker.data.LstHolding
import app.stakehealth.seeker.data.Report
import app.stakehealth.seeker.data.StakeEntry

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
            )
        }
    }
}

@Composable
private fun LoadingView(wallet: String, progress: Progress, modifier: Modifier) {
    Column(modifier.fillMaxSize().padding(ScreenPadding), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(stringResource(R.string.loading_title, Format.shortAddress(wallet)), style = MaterialTheme.typography.headlineSmall)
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
) {
    val r = state.report
    LazyColumn(Modifier.fillMaxSize(), contentPadding = ScreenPadding, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        state.refreshing?.let { p ->
            item {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    ProgressBar(p)
                    Text(
                        p.steps.lastOrNull()?.let { Texts.step(it).resolve() } ?: stringResource(R.string.report_refreshing),
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
        }
        state.refreshError?.let { f ->
            item { Banner(stringResource(R.string.report_refresh_failed, Texts.failure(f).resolve())) }
        }
        items(rugBanners(r)) { Banner(it.resolve()) }
        item { Header(r) }
        r.seeker?.let { sk -> item { SeekerCard(sk) } }
        if (proof != ProofState.None) item { ProofCard(proof, onSignProof) }
        item {
            val entry = watch.entry(r.wallet)
            EpochCard(
                epoch = r.epoch, slotIndex = r.slotIndex, slotsInEpoch = r.slotsInEpoch, slotTimeMs = r.slotTimeMs,
                streak = entry?.streak, watched = entry != null, limitHit = watchLimitHit, onToggleWatch = onToggleWatch,
                verified = entry?.verified == true,
            )
        }

        item { SectionTitle(stringResource(R.string.report_stake_accounts)) }
        if (r.stakeAccounts.isEmpty()) {
            item { Text(stringResource(R.string.report_no_stake), style = MaterialTheme.typography.bodyLarge) }
        }
        items(sortedStakes(r), key = { it.account.pubkey }) { s ->
            StakeCard(
                s, onClick = s.account.voter?.let { v -> { onValidator(v) } },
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

/** One banner per validator (the user stakes with) running SYSTEMATIC/ACTIVE rugs. */
fun rugBanners(r: Report): List<UiText> =
    r.validators.mapNotNull { v ->
        val rug = v.rug ?: return@mapNotNull null
        if (rug.verdict != RugVerdict.SYSTEMATIC && rug.verdict != RugVerdict.ACTIVE) return@mapNotNull null
        Texts.rugBanner(v.vote, rug, Format.rugPeakPercent(rug, v.commissionHistory))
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
private fun Header(r: Report) {
    val total = Format.totalLamports(r)
    SectionCard {
        Text(stringResource(R.string.report_total_staked), style = MaterialTheme.typography.labelLarge, color = Palette.Muted)
        Text(stringResource(R.string.sol_amount, Format.sol(total)), style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
        Format.usdValue(total, r.solUsd)?.let {
            Text(stringResource(R.string.report_usd_value, Format.usd(it)), style = MaterialTheme.typography.titleMedium)
            CoinGeckoAttribution()
        }
        Spacer(Modifier.padding(top = 4.dp))
        Text(stringResource(R.string.report_epoch, r.epoch), style = MaterialTheme.typography.titleSmall)
        LinearProgressIndicator(progress = { Format.epochProgress(r.slotIndex, r.slotsInEpoch) }, modifier = Modifier.fillMaxWidth())
        val left = Format.approxDuration(Format.epochRemainingMs(r.slotIndex, r.slotsInEpoch, r.slotTimeMs))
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
private fun StakeCard(s: StakeEntry, onClick: (() -> Unit)?, onUnstake: (() -> Unit)?) {
    SectionCard(onClick = onClick) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(stringResource(R.string.sol_amount, Format.sol(s.lamports)), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
                Text(
                    s.account.voter?.let { stringResource(R.string.report_validator, Format.shortAddress(it)) }
                        ?: stringResource(R.string.report_not_delegated),
                    style = MaterialTheme.typography.bodyMedium,
                    fontFamily = FontFamily.Monospace,
                )
                if (s.account.voter != null) {
                    Text(
                        s.commission?.let { stringResource(R.string.report_commission, it) } ?: stringResource(R.string.report_commission_unknown),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            }
            Spacer(Modifier.width(12.dp))
            ScoreBadge(s.health.score)
        }
        if (s.health.flags.isEmpty()) {
            Text(stringResource(R.string.report_no_issues), color = Palette.Good, style = MaterialTheme.typography.bodyMedium)
        }
        s.health.flags.forEach { f ->
            Text(
                "• " + Texts.flag(f).resolve(),
                color = if (Texts.isSevere(f)) Palette.Bad else MaterialTheme.colorScheme.onSurface,
                style = MaterialTheme.typography.bodyMedium,
            )
        }
        s.lost?.let { lost ->
            Text(lostText(lost), color = Palette.Bad, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
            Text(stringResource(R.string.lost_rewards_note), style = MaterialTheme.typography.bodySmall, color = Palette.Muted)
            if (lost.usd != null) CoinGeckoAttribution()
        }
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
            Text("${Format.amount(h.amount)} $symbol", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
            h.valueUsd?.let { Text(stringResource(R.string.report_lst_value, Format.usd(it)), style = MaterialTheme.typography.titleMedium) }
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
                Text("${Format.amount(s.skr, 2)} SKR", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                s.skrUsd?.let { Text(stringResource(R.string.report_lst_value, Format.usd(it)), style = MaterialTheme.typography.titleMedium) }
            }
            if (s.skrStaked.signum() > 0) {
                Text(stringResource(R.string.seeker_skr_staked, Format.amount(s.skrStaked, 2)), style = MaterialTheme.typography.bodyMedium)
            }
            s.skrPriceUsd?.let { Text(stringResource(R.string.seeker_skr_price, it.stripTrailingZeros().round(java.math.MathContext(4)).toPlainString()), style = MaterialTheme.typography.bodyMedium) }
            CoinGeckoAttribution()
        }
    }
}

@Composable
private fun lostText(l: LostRewards): String {
    val sol = Format.amount(l.sol, 6)
    return when {
        l.usd == null -> stringResource(R.string.lost_rewards_no_usd, sol, l.epochs)
        l.epochs == 1 -> stringResource(R.string.lost_rewards_one, sol, Format.usd(l.usd))
        else -> stringResource(R.string.lost_rewards, sol, Format.usd(l.usd), l.epochs)
    }
}

private fun proofWallet(p: ProofState): String? = when (p) {
    is ProofState.Ready -> p.wallet
    is ProofState.Signing -> p.wallet
    is ProofState.Verified -> p.wallet
    is ProofState.Failed -> p.wallet
    ProofState.None -> null
}
