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
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.stakehealth.seeker.R

/** Single-activity root: state-based navigation over [UiState.stack]. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun StakeHealthApp(vm: StakeHealthViewModel, onConnectWallet: () -> Unit = {}, signer: WalletSigner? = null) {
    val state by vm.state.collectAsStateWithLifecycle()
    BackHandler(enabled = state.stack.size > 1) { vm.back() }

    val screen = state.screen
    val title = when (screen) {
        Screen.Home -> stringResource(R.string.app_name)
        Screen.Report -> when (val r = state.report) {
            is ReportState.Ready -> Format.shortAddress(r.report.wallet)
            is ReportState.Loading -> Format.shortAddress(r.wallet)
            is ReportState.Failed -> Format.shortAddress(r.wallet)
            is ReportState.ValidatorReady -> Format.shortAddress(r.validator.validator.vote)
            ReportState.Idle -> stringResource(R.string.app_name)
        }
        is Screen.Validator -> stringResource(R.string.validator_title)
        Screen.Settings -> stringResource(R.string.settings_title)
        Screen.Alerts -> stringResource(R.string.alerts_title)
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
                    if (screen != Screen.Alerts) {
                        IconButton(onClick = vm::openAlerts) { Icon(Icons.Filled.Notifications, stringResource(R.string.alerts_title)) }
                    }
                    if (screen != Screen.Settings) {
                        IconButton(onClick = vm::openSettings) { Icon(Icons.Filled.Settings, stringResource(R.string.action_settings)) }
                    }
                },
            )
        },
    ) { pad ->
        val m = Modifier.padding(pad)
        when (screen) {
            Screen.Home -> HomeScreen(state, vm, m, onConnectWallet)
            Screen.Report -> ReportScreen(state.report, vm, m, state.watch, state.watchLimitHit, state.proof, signer)
            is Screen.Validator -> ValidatorScreen(state.report, screen.vote, vm, m, state.watch, state.watchLimitHit)
            Screen.Settings -> SettingsScreen(state, vm, m)
            Screen.Alerts -> AlertsScreen(state.watch, vm, m)
            is Screen.Unstake -> UnstakeScreen(
                state.unstake,
                onConfirm = { signer?.let(vm::confirmUnstake) },
                onClose = { vm.back() },
                modifier = m,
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
