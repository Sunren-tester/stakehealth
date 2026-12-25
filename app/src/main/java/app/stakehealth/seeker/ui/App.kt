package app.stakehealth.seeker.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.stakehealth.seeker.R

/** Single-activity root: five tabs, each the bottom of [UiState.stack]. */
@Composable
fun StakeHealthApp(vm: StakeHealthViewModel, onConnectWallet: () -> Unit = {}, signer: WalletSigner? = null) {
    val state by vm.state.collectAsStateWithLifecycle()
    BackHandler(enabled = state.screen != Screen.Home) { vm.back() }
    CompositionLocalProvider(LocalHidden provides state.hidden, LocalNames provides state.directory?.names.orEmpty()) {
        AppScaffold(state, vm, onConnectWallet, signer)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AppScaffold(state: UiState, vm: StakeHealthViewModel, onConnectWallet: () -> Unit, signer: WalletSigner?) {
    val screen = state.screen
    val title = when (screen) {
        Screen.Home -> stringResource(R.string.app_name)
        Screen.Validators -> stringResource(R.string.tab_validators)
        Screen.Rewards -> stringResource(R.string.tab_rewards)
        Screen.Alerts -> stringResource(R.string.alerts_title)
        Screen.Settings -> stringResource(R.string.settings_title)
        Screen.Report -> state.report.address?.let { personal(Format.shortAddress(it)) } ?: stringResource(R.string.app_name)
        is Screen.Validator -> LocalNames.current[screen.vote] ?: stringResource(R.string.validator_title)
        is Screen.Unstake -> stringResource(R.string.unstake_button)
    }
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                navigationIcon = {
                    if (state.stack.size > 1) {
                        IconButton(onClick = { vm.back() }) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.action_back))
                        }
                    }
                },
                actions = {
                    val canRefresh = (screen == Screen.Report && state.report is ReportState.Ready) ||
                        (screen is Screen.Validator && state.report is ReportState.ValidatorReady)
                    if (canRefresh) {
                        IconButton(onClick = vm::refresh) { Icon(Icons.Filled.Refresh, stringResource(R.string.action_refresh)) }
                    }
                    if (state.mainWallet != null && (screen == Screen.Home || screen == Screen.Rewards)) {
                        IconButton(onClick = vm::refreshMain) { Icon(Icons.Filled.Refresh, stringResource(R.string.action_refresh)) }
                    }
                    if (screen !is Screen.Unstake) {
                        IconButton(onClick = vm::toggleHidden) {
                            Icon(
                                painterResource(if (state.hidden) R.drawable.ic_eye_off else R.drawable.ic_eye),
                                stringResource(if (state.hidden) R.string.action_show_amounts else R.string.action_hide_amounts),
                            )
                        }
                    }
                },
            )
        },
        // While signing, nothing else should be a tap away.
        bottomBar = { if (screen !is Screen.Unstake) Tabs(state.stack.first(), vm::selectTab) },
    ) { pad ->
        val m = Modifier.padding(pad)
        when (screen) {
            Screen.Home -> HomeScreen(state, vm, m, onConnectWallet)
            Screen.Validators -> ValidatorsScreen(state, vm, m)
            Screen.Rewards -> RewardsScreen(state, vm, m)
            Screen.Alerts -> AlertsScreen(state.watch, vm, m)
            Screen.Settings -> SettingsScreen(state, vm, m)
            Screen.Report -> ReportScreen(state.report, vm, m, state.watch, state.watchLimitHit, state.proof, signer, state.mainWallet)
            is Screen.Validator -> ValidatorScreen(state.report, screen.vote, vm, m, state.watch, state.watchLimitHit)
            is Screen.Unstake -> UnstakeScreen(
                state.unstake,
                onConfirm = { signer?.let(vm::confirmUnstake) },
                onClose = { vm.back() },
                modifier = m,
            )
        }
    }
}

@Composable
private fun Tabs(current: Screen, onSelect: (Screen) -> Unit) {
    NavigationBar(containerColor = MaterialTheme.colorScheme.surfaceContainer) {
        TABS.forEach { tab ->
            val (label, icon) = when (tab) {
                Screen.Validators -> R.string.tab_validators to painterResource(R.drawable.ic_validators)
                Screen.Rewards -> R.string.tab_rewards to painterResource(R.drawable.ic_rewards)
                Screen.Alerts -> R.string.alerts_title to rememberVectorPainter(Icons.Filled.Notifications)
                Screen.Settings -> R.string.settings_title to rememberVectorPainter(Icons.Filled.Settings)
                else -> R.string.tab_home to rememberVectorPainter(Icons.Filled.Home)
            }
            NavigationBarItem(
                selected = tab == current,
                onClick = { onSelect(tab) },
                icon = { Icon(icon, null) },
                label = { Text(stringResource(label), maxLines = 1, softWrap = false, style = MaterialTheme.typography.labelSmall) },
            )
        }
    }
}

/** Shared padding for scrolling screens. */
val ScreenPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp)

/** Minimum height for primary touch targets (Seeker: thumbs, not styluses). */
val TouchTarget = 56.dp

@Composable
fun SectionCard(modifier: Modifier = Modifier, onClick: (() -> Unit)? = null, content: @Composable ColumnScope.() -> Unit) {
    val colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh)
    val inner: @Composable ColumnScope.() -> Unit = {
        Column(Modifier.padding(16.dp).heightIn(min = TouchTarget), verticalArrangement = Arrangement.spacedBy(6.dp), content = content)
    }
    if (onClick != null) {
        Card(onClick = onClick, modifier = modifier.fillMaxWidth(), colors = colors, content = inner)
    } else {
        Card(modifier = modifier.fillMaxWidth(), colors = colors, content = inner)
    }
}

@Composable
fun SectionTitle(text: String, modifier: Modifier = Modifier) =
    Text(text, style = MaterialTheme.typography.titleMedium, modifier = modifier.padding(top = 8.dp))
