package app.stakehealth.seeker.ui

import android.Manifest
import android.content.Intent
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import app.stakehealth.seeker.R
import app.stakehealth.seeker.core.AlertRecord
import app.stakehealth.seeker.core.AlertSettings
import app.stakehealth.seeker.core.WatchState
import app.stakehealth.seeker.core.after
import app.stakehealth.seeker.watch.Notifier

/** Raise sizes the user can choose from, in basis points; 0 is "every raise". */
private val RAISE_CHOICES = listOf(0, 100, 500, 1_000)

/** Offered quiet hours. */
private const val QUIET_FROM = 22
private const val QUIET_TO = 8

@Composable
fun AlertsScreen(state: WatchState, vm: StakeHealthViewModel, modifier: Modifier = Modifier) {
    val now = System.currentTimeMillis()
    LazyColumn(modifier.fillMaxSize(), contentPadding = ScreenPadding, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item { StatusCard(state, now) }
        item { SettingsCard(state.settings, vm::setAlertSettings) }
        item { SectionTitle(stringResource(R.string.alerts_history)) }
        if (state.alerts.isEmpty()) {
            item { Text(stringResource(R.string.alerts_none), style = MaterialTheme.typography.bodyMedium, color = Palette.Muted) }
        }
        items(state.alerts.asReversed(), key = { it.alert.key }) { r -> AlertCard(r, now) { vm.check(r.alert.address) } }
    }
}

@Composable
private fun StatusCard(state: WatchState, now: Long) {
    val ctx = LocalContext.current
    // Bumped when the user comes back from the permission dialog or the system settings.
    var looks by remember { mutableIntStateOf(0) }
    val openSettings = {
        ctx.startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, ctx.packageName))
    }
    // Android stops asking after two refusals; then only its settings help.
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        looks++
        if (!granted) openSettings()
    }
    LifecycleResumeEffect(Unit) {
        looks++
        onPauseOrDispose { }
    }
    val canPost = remember(looks) { Notifier.canPost(ctx) }
    var tested by remember(looks) { mutableStateOf<Boolean?>(null) }

    SectionCard {
        val check = Texts.checkStatus(state, now)
        Text(check.text.resolve(), style = MaterialTheme.typography.titleMedium, color = if (check.late) Palette.Fair else MaterialTheme.colorScheme.onSurface)
        if (check.late) Text(stringResource(R.string.alerts_check_late_help), style = MaterialTheme.typography.bodyMedium)
        Text(stringResource(R.string.watch_note), style = MaterialTheme.typography.bodySmall, color = Palette.Muted)
        if (!canPost) {
            Text(stringResource(R.string.watch_notifications_off), style = MaterialTheme.typography.bodyMedium, color = Palette.Fair)
            OutlinedButton(
                onClick = {
                    if (Notifier.needsPermission(ctx)) launcher.launch(Manifest.permission.POST_NOTIFICATIONS) else openSettings()
                },
                modifier = Modifier.fillMaxWidth().heightIn(min = TouchTarget),
            ) { Text(stringResource(R.string.alerts_open_settings)) }
        } else {
            OutlinedButton(onClick = { tested = Notifier.postTest(ctx) }, modifier = Modifier.fillMaxWidth().heightIn(min = TouchTarget)) {
                Text(stringResource(R.string.alerts_test))
            }
            tested?.let { ok ->
                Text(stringResource(if (ok) R.string.alerts_test_sent else R.string.watch_notifications_off), style = MaterialTheme.typography.bodyMedium)
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SettingsCard(s: AlertSettings, onChange: (AlertSettings) -> Unit) {
    SectionCard {
        Text(stringResource(R.string.alerts_raise_title), style = MaterialTheme.typography.titleMedium)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            RAISE_CHOICES.forEach { bps ->
                FilterChip(
                    selected = s.minRaiseBps == bps,
                    onClick = { onChange(s.copy(minRaiseBps = bps)) },
                    label = { Text(if (bps == 0) stringResource(R.string.alerts_raise_any) else stringResource(R.string.alerts_raise_from, bps / 100)) },
                )
            }
        }
        Text(stringResource(R.string.alerts_raise_note), style = MaterialTheme.typography.bodySmall, color = Palette.Muted)
        SwitchRow(stringResource(R.string.alerts_offline), s.offline) { onChange(s.copy(offline = it)) }
        SwitchRow(stringResource(R.string.alerts_quiet, QUIET_FROM, QUIET_TO), s.hasQuietHours) { on ->
            onChange(s.copy(quietFrom = if (on) QUIET_FROM else null, quietTo = if (on) QUIET_TO else null))
        }
        Text(stringResource(R.string.alerts_quiet_note), style = MaterialTheme.typography.bodySmall, color = Palette.Muted)
    }
}

/** The whole row is one switch, also for screen readers. */
@Composable
internal fun SwitchRow(label: String, on: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = TouchTarget).toggleable(value = on, role = Role.Switch, onValueChange = onChange),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
        Switch(checked = on, onCheckedChange = null)
    }
}

@Composable
private fun AlertCard(r: AlertRecord, now: Long, onClick: () -> Unit) {
    val alert = r.alert.after(now - r.atMs).let { if (LocalHidden.current) it.withoutAddress() else it }
    SectionCard(onClick = onClick) {
        LocalNames.current[alert.vote]?.let { Text(it, style = MaterialTheme.typography.labelLarge, color = Palette.Muted) }
        Text(Texts.alertTitle(alert).resolve(), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
        Text(Texts.alertBody(alert).resolve(), style = MaterialTheme.typography.bodyMedium)
        Text(stringResource(R.string.alerts_found, Format.ago(now - r.atMs)), style = MaterialTheme.typography.bodySmall, color = Palette.Muted)
        Texts.delivery(r.delivery)?.let { Text(it.resolve(), style = MaterialTheme.typography.bodySmall, color = Palette.Fair) }
    }
}
