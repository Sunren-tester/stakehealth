package app.stakehealth.seeker.watch

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import app.stakehealth.seeker.MainActivity
import app.stakehealth.seeker.R
import app.stakehealth.seeker.core.Alert
import app.stakehealth.seeker.core.AlertPolicy
import app.stakehealth.seeker.core.CheckStatus
import app.stakehealth.seeker.core.WatchLogic
import app.stakehealth.seeker.core.WatchState
import app.stakehealth.seeker.core.after
import app.stakehealth.seeker.data.RetryPolicy
import app.stakehealth.seeker.data.SolanaRpc
import app.stakehealth.seeker.data.WatchChecker
import app.stakehealth.seeker.data.WatchCodec
import app.stakehealth.seeker.data.WatchStore
import app.stakehealth.seeker.data.recommendedClient
import app.stakehealth.seeker.ui.PrefsSettingsStore
import app.stakehealth.seeker.ui.Texts
import app.stakehealth.seeker.ui.UiText
import app.stakehealth.seeker.ui.withoutAddress
import kotlinx.coroutines.CancellationException
import java.time.ZoneId
import java.util.concurrent.TimeUnit

class PrefsWatchStore(context: Context) : WatchStore {
    private val p = context.applicationContext.getSharedPreferences("stakehealth_watch", Context.MODE_PRIVATE)

    override val state: WatchState get() = synchronized(LOCK) { WatchCodec.decode(p.getString(KEY, null)) }

    override fun update(f: (WatchState) -> WatchState): WatchState = synchronized(LOCK) {
        val next = f(WatchCodec.decode(p.getString(KEY, null)))
        p.edit().putString(KEY, WatchCodec.encode(next)).commit()
        next
    }

    private companion object {
        const val KEY = "state"
        val LOCK = Any()
    }
}

/** Schedules or cancels the hourly [WatchWorker]. */
object WatchScheduler {
    private const val WORK = "stakehealth-watch"

    fun sync(context: Context, hasWatched: Boolean) {
        val wm = WorkManager.getInstance(context.applicationContext)
        if (!hasWatched) {
            wm.cancelUniqueWork(WORK)
            return
        }
        val req = PeriodicWorkRequestBuilder<WatchWorker>(60, TimeUnit.MINUTES)
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .build()
        wm.enqueueUniquePeriodicWork(WORK, ExistingPeriodicWorkPolicy.KEEP, req)
    }
}

/** Thin wrapper: load state, run [WatchChecker], merge, notify. */
class WatchWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result {
        val store = PrefsWatchStore(applicationContext)
        val snapshot = store.state
        if (snapshot.entries.isEmpty()) return Result.success()
        val now = System.currentTimeMillis()
        val rpcUrl = PrefsSettingsStore(applicationContext).rpcUrl
        val run = try {
            WatchChecker(SolanaRpc(rpcUrl, recommendedClient(), retry = RetryPolicy(maxRetries = 3))).run(snapshot)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            store.update { it.copy(check = it.check.copy(lastTryMs = now)) }
            deliver(store)
            return if (runAttemptCount < 2) Result.retry() else Result.success()
        }
        // New baselines and the alerts found are saved in one step; only then are the alerts posted.
        store.update {
            AlertPolicy.record(WatchLogic.applyRun(it, run.state), run.alerts, now)
                .copy(check = CheckStatus(lastTryMs = now, lastOkMs = if (run.complete) now else it.check.lastOkMs))
        }
        deliver(store)
        return Result.success()
    }

    /** Posts what is due, including alerts of earlier runs that could not be shown then. */
    private fun deliver(store: WatchStore) {
        val now = System.currentTimeMillis()
        val state = store.update { AlertPolicy.expire(it, now) }
        val hidden = PrefsSettingsStore(applicationContext).hidden
        for (r in AlertPolicy.due(state, now, ZoneId.systemDefault())) {
            if (Notifier.post(applicationContext, r.alert.after(now - r.atMs), hidden)) store.update { AlertPolicy.markPosted(it, r.alert.key) }
        }
    }
}

object Notifier {
    const val CHANNEL = "alerts"
    const val EXTRA_ADDRESS = "app.stakehealth.seeker.ADDRESS"

    fun ensureChannel(context: Context) {
        val nm = context.getSystemService(NotificationManager::class.java) ?: return
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL, context.getString(R.string.notif_channel_name), NotificationManager.IMPORTANCE_HIGH)
                .apply { description = context.getString(R.string.notif_channel_desc) },
        )
    }

    /** False when the permission is missing or the user turned off the app's notifications or this channel. */
    fun canPost(context: Context): Boolean {
        val nm = NotificationManagerCompat.from(context)
        return nm.areNotificationsEnabled() && nm.getNotificationChannel(CHANNEL)?.importance != NotificationManager.IMPORTANCE_NONE
    }

    fun needsPermission(context: Context): Boolean = Build.VERSION.SDK_INT >= 33 &&
        ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED

    /** True when Android accepted the notification. */
    fun post(context: Context, alert: Alert, hidden: Boolean = false): Boolean {
        val id = alert.key.hashCode()
        val open = Intent(context, MainActivity::class.java)
            .setFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            .putExtra(EXTRA_ADDRESS, alert.address)
        val pi = PendingIntent.getActivity(context, id, open, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        return show(context, id, context.resolve(Texts.alertTitle(alert)), context.resolve(Texts.alertBody(if (hidden) alert.withoutAddress() else alert)), pi)
    }

    /** A sample notification, so the user can see that alerts get through. */
    fun postTest(context: Context): Boolean {
        val open = Intent(context, MainActivity::class.java).setFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        val pi = PendingIntent.getActivity(context, 0, open, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        return show(context, 0, context.getString(R.string.alert_test_title), context.getString(R.string.alert_test_body), pi)
    }

    private fun show(context: Context, id: Int, title: String, body: String, pi: PendingIntent): Boolean {
        ensureChannel(context)
        if (!canPost(context)) return false
        val n = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_shield)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setContentIntent(pi)
            .setAutoCancel(true)
            .build()
        return try {
            NotificationManagerCompat.from(context).notify(id, n)
            true
        } catch (_: SecurityException) {
            // Permission revoked between the check and the post.
            false
        }
    }

    private fun Context.resolve(t: UiText): String = getString(t.id, *t.args.toTypedArray())
}
