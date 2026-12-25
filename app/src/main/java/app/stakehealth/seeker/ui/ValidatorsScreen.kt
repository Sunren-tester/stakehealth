package app.stakehealth.seeker.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.stakehealth.seeker.R
import app.stakehealth.seeker.core.WatchKind

/** What a validator card shows; null parts are unknown. */
private data class Item(
    val vote: String,
    val shownBps: Int?,
    val chargedBps: Int?,
    val delinquent: Boolean?,
    val pattern: Boolean = false,
    val score: Int? = null,
    val hasScore: Boolean = false,
)

/** Validators of the user's wallet, watched ones, and a search over all validators of the network. */
@Composable
fun ValidatorsScreen(state: UiState, vm: StakeHealthViewModel, modifier: Modifier = Modifier) {
    val report = (state.main as? ReportState.Ready)?.report
    val own = report?.validators.orEmpty().map { v ->
        val stakes = report!!.stakeAccounts.filter { it.account.voter == v.vote }
        Item(
            v.vote, v.commission?.displayedBps ?: v.info?.commissionBps, v.commission?.lastChargedBps, v.info?.delinquent,
            v.commission?.pattern != null, stakes.mapNotNull { it.health.score }.minOrNull(), hasScore = true,
        )
    }
    val watched = state.watch.entries.filter { it.kind == WatchKind.VALIDATOR && own.none { o -> o.vote == it.address } }.map { e ->
        val w = e.validators[e.address]
        Item(e.address, w?.displayedBps, w?.payout?.chargedBps, w?.delinquent, w?.pattern != null)
    }
    val query = state.search.trim()
    LazyColumn(modifier.fillMaxSize(), contentPadding = ScreenPadding, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item {
            OutlinedTextField(
                value = state.search, onValueChange = vm::onSearchChange, modifier = Modifier.fillMaxWidth(), singleLine = true,
                label = { Text(stringResource(R.string.search_label)) },
                leadingIcon = { Icon(Icons.Filled.Search, null) },
                trailingIcon = if (query.isEmpty()) null else { { TextButton(onClick = { vm.onSearchChange("") }) { Text(stringResource(R.string.search_clear)) } } },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search, autoCorrectEnabled = false),
            )
        }
        if (state.directoryLoading && query.isNotEmpty()) item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
        if (query.isNotEmpty()) {
            val found = state.directory?.search(query).orEmpty()
            if (state.directory == null && state.directoryFailed) {
                item {
                    Text(stringResource(R.string.search_failed), style = MaterialTheme.typography.bodyMedium, color = Palette.Fair)
                    TextButton(onClick = vm::loadDirectory) { Text(stringResource(R.string.action_retry)) }
                }
            }
            if (found.isEmpty() && Format.isValidAddress(query)) {
                item { SectionCard(onClick = { vm.check(query) }) { Text(stringResource(R.string.search_check_address, Format.shortAddress(query)), style = MaterialTheme.typography.titleMedium) } }
            } else if (found.isEmpty() && state.directory != null && query.length >= 2) {
                item { Text(stringResource(R.string.search_nothing), style = MaterialTheme.typography.bodyMedium) }
            }
            items(found, key = { "found-" + it.vote }) { e ->
                ValidatorCard(Item(e.vote, e.displayedBps, null, e.delinquent), stakeText = stringResource(R.string.search_stake, Format.sol(e.stakeLamports, 0)), chargedKnown = false) { vm.check(e.vote) }
            }
            if (found.isNotEmpty()) item { Text(stringResource(R.string.search_note), style = MaterialTheme.typography.bodySmall, color = Palette.Muted) }
            return@LazyColumn
        }
        item { SectionTitle(stringResource(R.string.validators_own)) }
        if (own.isEmpty()) {
            item {
                Text(
                    stringResource(if (state.mainWallet == null) R.string.validators_no_wallet else if (report == null) R.string.home_checking else R.string.validators_none),
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        items(own, key = { "own-" + it.vote }) { ValidatorCard(it) { vm.openMainValidator(it.vote) } }
        if (watched.isNotEmpty()) {
            item { SectionTitle(stringResource(R.string.validators_watched)) }
            items(watched, key = { "watched-" + it.vote }) { ValidatorCard(it) { vm.check(it.vote) } }
        }
    }
}

@Composable
private fun ValidatorCard(v: Item, stakeText: String? = null, chargedKnown: Boolean = true, onClick: () -> Unit) {
    SectionCard(onClick = onClick) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Column(Modifier.weight(1f)) {
                val name = LocalNames.current[v.vote]
                if (name != null) Text(name, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(Format.shortAddress(v.vote), style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace, color = Palette.Muted)
            }
            if (v.hasScore) ScoreBadge(v.score)
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(24.dp)) {
            Rate(stringResource(R.string.card_shown), v.shownBps)
            if (chargedKnown) Rate(stringResource(R.string.card_charged), v.chargedBps, bad = v.chargedBps != null && v.shownBps != null && v.chargedBps - v.shownBps >= 100)
            stakeText?.let { Text(it, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f)) }
        }
        when (v.delinquent) {
            true -> Text("▲ " + stringResource(R.string.validator_delinquent), style = MaterialTheme.typography.bodyMedium, color = Palette.Bad)
            false -> Text("● " + stringResource(R.string.validator_voting), style = MaterialTheme.typography.bodyMedium, color = Palette.Good)
            null -> Text(stringResource(R.string.validator_unlisted), style = MaterialTheme.typography.bodyMedium, color = Palette.Muted)
        }
        if (v.pattern) Text("▲ " + stringResource(R.string.card_pattern), style = MaterialTheme.typography.bodyMedium, color = Palette.Bad)
    }
}

@Composable
private fun Rate(label: String, bps: Int?, bad: Boolean = false) {
    Column(Modifier.heightIn(min = 40.dp)) {
        Text(label, style = MaterialTheme.typography.labelMedium, color = Palette.Muted)
        Text(
            bps?.let(Format::bps) ?: stringResource(R.string.unknown_percent),
            style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold,
            color = if (bad) Palette.Bad else MaterialTheme.colorScheme.onSurface,
        )
    }
}
