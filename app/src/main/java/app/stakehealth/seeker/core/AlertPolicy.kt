package app.stakehealth.seeker.core

import java.time.Instant
import java.time.ZoneId

/** Alerts kept for the in-app list. */
const val ALERT_HISTORY_CAP = 50

/** An alert that could not be shown for this long is no longer posted; it stays in the list. */
const val ALERT_MAX_AGE_MS = 48 * 3_600_000L

private const val HOUR_MS = 3_600_000L

/** The user's choices for alerts. */
data class AlertSettings(
    /** Notify about raises of at least this size; 0 for every raise. */
    val minRaiseBps: Int = 0,
    val offline: Boolean = true,
    /** Local hours (0-23) between which alerts wait; equal or null: no quiet hours. */
    val quietFrom: Int? = null,
    val quietTo: Int? = null,
) {
    val hasQuietHours: Boolean get() = quietFrom != null && quietTo != null && quietFrom != quietTo
}

enum class Delivery {
    /** Found, not shown yet: notifications are off, or it is a quiet hour. */
    PENDING,
    POSTED,

    /** Not posted because of the user's settings. */
    MUTED,

    /** Could not be shown in time. */
    EXPIRED,
}

data class AlertRecord(val alert: Alert, val atMs: Long, val delivery: Delivery = Delivery.PENDING)

/** When the background check last ran, and when it last read everything. */
data class CheckStatus(val lastTryMs: Long? = null, val lastOkMs: Long? = null)

/**
 * What happens to an alert after it was found. It is saved first and marked as posted only after Android accepted
 * it, so an alert is never lost because notifications were off or the app was stopped in between.
 */
object AlertPolicy {

    /** Saves [fresh] alerts of addresses still watched; those the settings mute are kept in the list only. */
    fun record(state: WatchState, fresh: List<Alert>, nowMs: Long): WatchState {
        var records = state.alerts
        for (a in fresh) {
            if (state.entry(a.address) == null || records.any { it.alert.key == a.key }) continue
            records = records + AlertRecord(a, nowMs, if (muted(a, records, state.settings)) Delivery.MUTED else Delivery.PENDING)
        }
        return state.copy(alerts = records.takeLast(ALERT_HISTORY_CAP))
    }

    private fun muted(a: Alert, records: List<AlertRecord>, s: AlertSettings): Boolean = when (a) {
        is Alert.Delinquent -> !s.offline
        is Alert.CommissionRaised -> {
            // Several small raises count together, so a slow climb is not missed.
            val earlier = records.filter { it.alert is Alert.CommissionRaised && it.alert.vote == a.vote }
                .takeLastWhile { it.delivery == Delivery.MUTED }.map { (it.alert as Alert.CommissionRaised).fromBps }
            a.toBps - (earlier + a.fromBps).min() < s.minRaiseBps
        }
    }

    /** Marks alerts that waited too long. */
    fun expire(state: WatchState, nowMs: Long): WatchState = state.copy(
        alerts = state.alerts.map { if (it.delivery == Delivery.PENDING && nowMs - it.atMs > ALERT_MAX_AGE_MS) it.copy(delivery = Delivery.EXPIRED) else it },
    )

    /** Alerts to post now, oldest first. */
    fun due(state: WatchState, nowMs: Long, zone: ZoneId): List<AlertRecord> {
        val quietEnd = quietEndMs(state.settings, nowMs, zone)
        return state.alerts.filter { r ->
            r.delivery == Delivery.PENDING && nowMs - r.atMs <= ALERT_MAX_AGE_MS && state.entry(r.alert.address) != null &&
                (quietEnd == null || cannotWait(r, quietEnd))
        }
    }

    /** The last moment to act would pass during the quiet hours (checks run about hourly, so one hour is added). */
    private fun cannotWait(r: AlertRecord, quietEndMs: Long): Boolean =
        r.alert is Alert.CommissionRaised && r.alert.hoursToAct > 0 && r.atMs + r.alert.hoursToAct * HOUR_MS <= quietEndMs + HOUR_MS

    /** End of the quiet period [nowMs] is in; null outside quiet hours. */
    fun quietEndMs(s: AlertSettings, nowMs: Long, zone: ZoneId): Long? {
        if (!s.hasQuietHours) return null
        val from = s.quietFrom!!
        val to = s.quietTo!!
        val now = Instant.ofEpochMilli(nowMs).atZone(zone)
        val quiet = if (from < to) now.hour in from until to else now.hour >= from || now.hour < to
        if (!quiet) return null
        val day = if (now.hour < to) now.toLocalDate() else now.toLocalDate().plusDays(1)
        return day.atTime(to, 0).atZone(zone).toInstant().toEpochMilli()
    }

    fun markPosted(state: WatchState, key: String): WatchState =
        state.copy(alerts = state.alerts.map { if (it.alert.key == key) it.copy(delivery = Delivery.POSTED) else it })
}

/** This alert as it reads [elapsedMs] after it was found: the time left to act has become shorter. */
fun Alert.after(elapsedMs: Long): Alert =
    if (this is Alert.CommissionRaised) copy(hoursToAct = (hoursToAct - elapsedMs.coerceAtLeast(0) / HOUR_MS).coerceAtLeast(0)) else this
