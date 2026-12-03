package cz.kilometry.android

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import cz.kilometry.core.TripClass

/** Start telefonu, aktualizace aplikace, vypnutí telefonu, změna času. */
class SystemReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, intent: Intent) {
        when (intent.action) {
            Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED -> {
                TrackingService.start(c, fromBackground = true)
                Alarms.scheduleWatchdog(c)
                Celebrate.check(c)
                val p = goAsync()
                Reporting.run(c, retryTransientNow = true) { p.finish() }
            }
            Intent.ACTION_SHUTDOWN, "android.intent.action.QUICKBOOT_POWEROFF" -> TrackingService.instance?.stopForShutdown()
            Intent.ACTION_TIME_CHANGED, Intent.ACTION_TIMEZONE_CHANGED -> {
                val p = goAsync()
                Reporting.run(c) { p.finish() }
            }
        }
    }
}

/** Budíky: termín reportu / opakovaný pokus a hodinová kontrola sledování. */
class AlarmReceiver : BroadcastReceiver() {
    companion object {
        const val ACTION_REPORT = "cz.kilometry.REPORT"
        const val ACTION_WATCHDOG = "cz.kilometry.WATCHDOG"
        const val ACTION_REMINDER = "cz.kilometry.REMINDER"
    }

    override fun onReceive(c: Context, intent: Intent) {
        if (intent.action == ACTION_REMINDER) {
            val p = goAsync()
            Reporting.remind(c) { p.finish() }
            return
        }
        TrackingService.start(c, fromBackground = true)
        TrackingService.instance?.let { s -> s.post { val now = System.currentTimeMillis(); s.engine.heartbeat(now); s.engine.onTick(now); s.engine.periodic(now) } }
        Celebrate.check(c)
        val p = goAsync()
        Reporting.run(c, retryTransientNow = intent.action == ACTION_REPORT) { p.finish() }
    }
}

/** Zařazení jízdy jedním klepnutím přímo z oznámení. */
class ActionReceiver : BroadcastReceiver() {
    companion object {
        const val ACTION_CLASSIFY = "cz.kilometry.CLASSIFY"
        const val EXTRA_TRIP = "trip"
        const val EXTRA_CLASS = "class"
    }

    override fun onReceive(c: Context, intent: Intent) {
        if (intent.action != ACTION_CLASSIFY) return
        val id = intent.getLongExtra(EXTRA_TRIP, -1)
        val cls = runCatching { TripClass.valueOf(intent.getStringExtra(EXTRA_CLASS) ?: "") }.getOrNull() ?: return
        if (id < 0) return
        Notifications.cancelTrip(c, id)
        App.get(c).classify(id, cls)
    }
}
