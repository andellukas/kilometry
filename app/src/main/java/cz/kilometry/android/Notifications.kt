package cz.kilometry.android

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import cz.kilometry.R
import cz.kilometry.core.Format
import cz.kilometry.core.Place
import cz.kilometry.core.PlaceType
import cz.kilometry.core.Trip
import cz.kilometry.core.TripClass
import java.time.ZoneId

object Notifications {
    const val CH_STATUS = "status"
    const val CH_TRIPS = "trips"
    const val CH_ALERTS = "alerts"

    const val ID_STATUS = 1
    const val ID_ALERT_TRACKING = 2
    const val ID_ALERT_REPORT = 3
    private const val ID_TRIP_BASE = 1000

    fun createChannels(c: Context) {
        val nm = c.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CH_STATUS, "Stav sledování", NotificationManager.IMPORTANCE_LOW).apply {
                description = "Trvalé oznámení, že evidence jízd běží"
                setShowBadge(false)
            }
        )
        nm.createNotificationChannel(
            NotificationChannel(CH_TRIPS, "Jízdy k potvrzení", NotificationManager.IMPORTANCE_DEFAULT).apply {
                description = "Jízda, kterou je potřeba zařadit jako pracovní nebo soukromou"
            }
        )
        nm.createNotificationChannel(
            NotificationChannel(CH_ALERTS, "Problémy", NotificationManager.IMPORTANCE_HIGH).apply {
                description = "Sledování nefunguje nebo report nelze odeslat"
            }
        )
    }

    private fun openApp(c: Context): PendingIntent = PendingIntent.getActivity(
        c, 0, Intent(c, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    fun status(c: Context, title: String, text: String): Notification =
        Notification.Builder(c, CH_STATUS)
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle(title)
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setCategory(Notification.CATEGORY_SERVICE)
            .setContentIntent(openApp(c))
            .apply { if (android.os.Build.VERSION.SDK_INT >= 31) setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE) }
            .build()

    fun placeLabel(p: Place?): String = when {
        p == null -> "Neznámé místo"
        !p.name.isNullOrBlank() -> p.name.trim()
        p.type != PlaceType.UNKNOWN -> Format.placeTypeName(p.type)
        else -> "Místo č. ${p.id}"
    }

    fun tripToConfirm(c: Context, t: Trip, places: Map<Long, Place>) {
        val z = ZoneId.systemDefault()
        val route = "${placeLabel(t.startPlaceId?.let { places[it] })} → ${placeLabel(t.endPlaceId?.let { places[it] })}"
        fun action(cls: TripClass, label: String): Notification.Action {
            val i = Intent(c, ActionReceiver::class.java)
                .setAction(ActionReceiver.ACTION_CLASSIFY)
                .putExtra(ActionReceiver.EXTRA_TRIP, t.id)
                .putExtra(ActionReceiver.EXTRA_CLASS, cls.name)
            val pi = PendingIntent.getBroadcast(
                c, (t.id * 2 + cls.ordinal).toInt(), i, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            return Notification.Action.Builder(null, label, pi).build()
        }
        val hint = when (t.suggestion) {
            TripClass.WORK -> " · návrh: pracovní"
            TripClass.PRIVATE -> " · návrh: soukromá"
            else -> ""
        }
        val n = Notification.Builder(c, CH_TRIPS)
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle("Jízda ${Format.km(t.distanceM)} km – pracovní, nebo soukromá?")
            .setContentText("${Format.shortDate(t.startTime, z)} ${Format.time(t.startTime, z)}–${Format.time(t.endTime, z)} · $route$hint")
            .setStyle(Notification.BigTextStyle().bigText("${Format.shortDate(t.startTime, z)} ${Format.time(t.startTime, z)}–${Format.time(t.endTime, z)}\n$route$hint"))
            .setContentIntent(openApp(c))
            .setAutoCancel(true)
            .setCategory(Notification.CATEGORY_REMINDER)
            .addAction(action(TripClass.WORK, "Pracovní"))
            .addAction(action(TripClass.PRIVATE, "Soukromá"))
            .build()
        notify(c, ID_TRIP_BASE + (t.id % 100_000).toInt(), n)
    }

    fun cancelTrip(c: Context, tripId: Long) =
        c.getSystemService(NotificationManager::class.java).cancel(ID_TRIP_BASE + (tripId % 100_000).toInt())

    fun alert(c: Context, id: Int, title: String, text: String) {
        val n = Notification.Builder(c, CH_ALERTS)
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setContentIntent(openApp(c))
            .setAutoCancel(true)
            .setCategory(Notification.CATEGORY_ERROR)
            .setOnlyAlertOnce(true)
            .build()
        notify(c, id, n)
    }

    fun cancel(c: Context, id: Int) = c.getSystemService(NotificationManager::class.java).cancel(id)

    private fun notify(c: Context, id: Int, n: Notification) {
        try {
            c.getSystemService(NotificationManager::class.java).notify(id, n)
        } catch (_: SecurityException) {
            // oznámení nejsou povolena – stav je vidět v aplikaci
        }
    }
}
