package app.stakehealth.seeker.ui

import android.Manifest
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.stakehealth.seeker.R
import app.stakehealth.seeker.core.MAX_WATCHED
import app.stakehealth.seeker.core.Streak
import app.stakehealth.seeker.watch.Notifier

/**
 * "Watch this …" switch. Turning it on asks for POST_NOTIFICATIONS on Android 13+ when not granted yet;
 * watching works either way (alerts are simply not shown without the permission).
 */
@Composable
fun WatchToggle(label: String, watched: Boolean, limitHit: Boolean, onToggle: () -> Unit) {
    val ctx = LocalContext.current
    // Bumped after the permission dialog so the "notifications off" line is re-evaluated.
    var permissionAnswers by remember { mutableIntStateOf(0) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { permissionAnswers++ }
    val toggle = {
        if (!watched && Notifier.needsPermission(ctx) && Build.VERSION.SDK_INT >= 33) {
            launcher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
        onToggle()
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(label, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
        Spacer(Modifier.width(12.dp))
        Switch(checked = watched, onCheckedChange = { toggle() })
    }
    Text(stringResource(R.string.watch_note), style = MaterialTheme.typography.bodySmall, color = Palette.Muted)
    if (limitHit && !watched) {
        Text(stringResource(R.string.watch_limit, MAX_WATCHED), style = MaterialTheme.typography.bodyMedium, color = Palette.Fair)
    }
    if (watched && permissionAnswers >= 0 && !Notifier.canPost(ctx)) {
        Text(stringResource(R.string.watch_notifications_off), style = MaterialTheme.typography.bodyMedium, color = Palette.Fair)
    }
}

/** "Epoch N · ends in ~X h" plus the healthy streak (watched wallets) and the watch switch. */
@Composable
fun EpochCard(
    epoch: Long,
    slotIndex: Long,
    slotsInEpoch: Long,
    slotTimeMs: Long?,
    streak: Streak?,
    watched: Boolean,
    limitHit: Boolean,
    onToggleWatch: () -> Unit,
    verified: Boolean = false,
    /** Age of the epoch data (a saved report is older than now). */
    ageMs: Long = 0,
) {
    SectionCard {
        if (verified) {
            Text(stringResource(R.string.watch_verified), style = MaterialTheme.typography.labelLarge, color = Palette.Good)
        }
        val left = Format.approxDuration(Format.epochRemainingMs(slotIndex, slotsInEpoch, slotTimeMs, ageMs))
        Text(
            if (left != null) stringResource(R.string.epoch_card, epoch, left) else stringResource(R.string.epoch_card_unknown, epoch),
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
        )
        if (streak != null) {
            Text(
                pluralStringResource(R.plurals.streak_count, streak.count, streak.count),
                style = MaterialTheme.typography.titleLarge,
                color = if (streak.count > 0) Palette.Good else MaterialTheme.colorScheme.onSurface,
                fontWeight = FontWeight.Bold,
            )
            Text(stringResource(R.string.streak_rule), style = MaterialTheme.typography.bodySmall, color = Palette.Muted)
        } else {
            Text(stringResource(R.string.streak_hint), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        WatchToggle(stringResource(R.string.watch_wallet), watched, limitHit, onToggleWatch)
    }
}
