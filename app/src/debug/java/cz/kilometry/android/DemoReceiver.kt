package cz.kilometry.android

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import cz.kilometry.core.ClassSource
import cz.kilometry.core.Place
import cz.kilometry.core.PlaceType
import cz.kilometry.core.Trip
import cz.kilometry.core.TripClass
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId

/** Ukázková data pro snímky obrazovky (jen v ladicím sestavení, do vydané aplikace se nedostane). */
class DemoReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, intent: Intent) {
        val app = App.get(c)
        val s = app.store
        val z = ZoneId.systemDefault()
        fun at(daysAgo: Long, h: Int, m: Int) = LocalDate.now().minusDays(daysAgo).atTime(LocalTime.of(h, m)).atZone(z).toInstant().toEpochMilli()
        s.tx {
            val home = s.insertPlace(Place(0, 49.2770, 16.9990, 10, null, PlaceType.HOME, true))
            val yard = s.insertPlace(Place(0, 49.2800, 17.0050, 10, "Sklad Vyškov", PlaceType.WORK, true))
            val site = s.insertPlace(Place(0, 49.1550, 16.8770, 4, "Stavba Slavkov", PlaceType.WORK, true))
            val cust = s.insertPlace(Place(0, 49.1950, 16.6080, 2, null, PlaceType.UNKNOWN, false))
            val shop = s.insertPlace(Place(0, 49.2700, 16.9900, 3, null, PlaceType.UNKNOWN, false))
            fun t(d: Long, h: Int, m: Int, mins: Int, a: Long, b: Long, km: Double, cls: TripClass, src: ClassSource, sug: TripClass = cls) {
                s.insertTrip(Trip(0, at(d, h, m), at(d, h, m) + mins * 60_000L, 49.0, 16.0, 49.1, 16.1, a, b, km * 1000, cls, src, sug))
            }
            t(0, 6, 42, 14, home, yard, 6.1, TripClass.PRIVATE, ClassSource.RULE)
            t(0, 7, 5, 32, yard, site, 24.8, TripClass.WORK, ClassSource.RULE)
            t(0, 11, 40, 46, site, cust, 38.2, TripClass.UNCLASSIFIED, ClassSource.NONE, TripClass.WORK)
            t(0, 13, 10, 41, cust, yard, 41.6, TripClass.UNCLASSIFIED, ClassSource.NONE)
            t(1, 7, 0, 30, yard, site, 25.3, TripClass.WORK, ClassSource.LEARNED)
            t(1, 15, 30, 31, site, yard, 24.9, TripClass.WORK, ClassSource.LEARNED)
            t(1, 17, 5, 9, yard, shop, 3.4, TripClass.PRIVATE, ClassSource.USER)
            t(2, 7, 2, 29, yard, site, 25.0, TripClass.WORK, ClassSource.USER)
            t(2, 14, 50, 33, site, yard, 25.6, TripClass.WORK, ClassSource.USER)
        }
        app.notifyChanged()
    }
}

/** Jen ladicí: vynutí přání (svátek / narozeniny) pro ověření oznámení. */
class CelebrateReceiver : android.content.BroadcastReceiver() {
    override fun onReceive(c: android.content.Context, intent: android.content.Intent) {
        val today = when (intent.getStringExtra("kind")) {
            "birthday" -> java.time.LocalDate.of(2027, 3, 2)
            else -> java.time.LocalDate.of(2026, 6, 24)   // Janův svátek
        }
        Celebrate.check(c, today = today, hour = 9, force = true)
    }
}
