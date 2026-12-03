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
    const val CH_CELEBRATE = "celebrate"

    const val ID_STATUS = 1
    const val ID_ALERT_TRACKING = 2
    const val ID_ALERT_REPORT = 3
    const val ID_CELEBRATE = 4
    private const val ID_TRIP_BASE = 1000
    private const val BRAND = 0xFFF05A22.toInt()

    fun createChannels(c: Context) {
        val nm = c.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CH_STATUS, "Aplikace běží", NotificationManager.IMPORTANCE_LOW).apply {
                description = "Ukazuje, že se jízdy zapisují"
                setShowBadge(false)
            }
        )
        nm.createNotificationChannel(
            NotificationChannel(CH_TRIPS, "Otázky po jízdě", NotificationManager.IMPORTANCE_DEFAULT).apply {
                description = "Byla to pracovní jízda?"
            }
        )
        nm.createNotificationChannel(
            NotificationChannel(CH_ALERTS, "Důležité", NotificationManager.IMPORTANCE_HIGH).apply {
                description = "Když něco nefunguje"
            }
        )
        nm.createNotificationChannel(
            NotificationChannel(CH_CELEBRATE, "Přání", NotificationManager.IMPORTANCE_DEFAULT).apply {
                description = "Přání k svátku a k narozeninám"
                setShowBadge(true)
            }
        )
    }

    fun celebrate(c: Context, wish: cz.kilometry.core.Celebrations.Wish) {
        val n = Notification.Builder(c, CH_CELEBRATE)
            .setSmallIcon(R.drawable.ic_stat)
            .setColor(BRAND)
            .setContentTitle(wish.title)
            .setContentText(wish.text)
            .setStyle(Notification.BigTextStyle().bigText(wish.text))
            .setContentIntent(openApp(c))
            .setAutoCancel(true)
            .setCategory(Notification.CATEGORY_SOCIAL)
            .build()
        notify(c, ID_CELEBRATE, n)
    }

    private fun openApp(c: Context): PendingIntent = PendingIntent.getActivity(
        c, 0, Intent(c, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    fun status(c: Context, title: String, text: String): Notification =
        Notification.Builder(c, CH_STATUS)
            .setSmallIcon(R.drawable.ic_stat)
            .setColor(BRAND)
            .setContentTitle(title)
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setCategory(Notification.CATEGORY_SERVICE)
            .setContentIntent(openApp(c))
            .apply { if (android.os.Build.VERSION.SDK_INT >= 31) setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE) }
            .build()

    /**
     * Název místa pro člověka: vlastní název (akce) → Domov → „Sklad Vyškov – okolí“ podle nejbližšího
     * pojmenovaného místa do 5 km → typ místa → „Nové místo“. Nikdy ne nic neříkající „Místo 4“.
     */
    fun placeLabel(p: Place?, all: Collection<Place> = emptyList()): String {
        if (p == null) return "Neznámé místo"
        if (!p.name.isNullOrBlank()) return p.name.trim()
        if (p.type == PlaceType.HOME) return "Domov"
        val near = all.asSequence()
            .filter { it.id != p.id && (!it.name.isNullOrBlank() || it.type == PlaceType.HOME) }
            .map { it to cz.kilometry.core.Geo.distance(p.lat, p.lon, it.lat, it.lon) }
            .filter { it.second < 5_000 }
            .minByOrNull { it.second }?.first
        return when {
            near != null -> "${near.name?.trim()?.takeIf { it.isNotEmpty() } ?: "Domov"} – okolí"
            p.type != PlaceType.UNKNOWN -> Format.placeTypeName(p.type)
            else -> "Nové místo"
        }
    }

    /** Místo, kam se jezdí pracovně, ale ještě nemá název akce. */
    fun needsName(p: Place?) = p != null && p.name.isNullOrBlank() && (p.type == PlaceType.UNKNOWN || p.type == PlaceType.WORK)

    fun tripToConfirm(c: Context, t: Trip, places: Map<Long, Place>) {
        val z = ZoneId.systemDefault()
        val route = "${placeLabel(t.startPlaceId?.let { places[it] }, places.values)} → ${placeLabel(t.endPlaceId?.let { places[it] }, places.values)}"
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
            TripClass.WORK -> "\nNejspíš pracovní"
            TripClass.PRIVATE -> "\nNejspíš soukromá"
            else -> ""
        }
        val n = Notification.Builder(c, CH_TRIPS)
            .setSmallIcon(R.drawable.ic_stat)
            .setColor(BRAND)
            .setContentTitle("Byla to pracovní jízda? (${Format.km(t.distanceM)} km)")
            .setContentText(route)
            .setStyle(Notification.BigTextStyle().bigText("$route\n${Format.time(t.startTime, z)} – ${Format.time(t.endTime, z)}$hint"))
            .setContentIntent(openApp(c))
            .setAutoCancel(true)
            .setWhen(t.endTime)
            .setShowWhen(true)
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
            .setColor(BRAND)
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
