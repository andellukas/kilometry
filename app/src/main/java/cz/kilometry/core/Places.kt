package cz.kilometry.core

import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime

object Places {
    const val RADIUS_M = 150.0
    private const val MAX_WEIGHT = 20

    /** Najde nejbližší známé místo v poloměru, jinak null. */
    fun match(places: List<Place>, lat: Double, lon: Double, radiusM: Double = RADIUS_M): Place? =
        places.map { it to Geo.distance(it.lat, it.lon, lat, lon) }
            .filter { it.second <= radiusM }
            .minByOrNull { it.second }?.first

    /** Zpřesní střed místa o novou návštěvu (vážený průměr s omezenou vahou, aby se místo mohlo mírně posouvat). */
    fun absorb(p: Place, lat: Double, lon: Double): Place {
        val w = p.weight.coerceAtMost(MAX_WEIGHT)
        return p.copy(
            lat = (p.lat * w + lat) / (w + 1),
            lon = (p.lon * w + lon) / (w + 1),
            weight = p.weight + 1,
        )
    }
}

/**
 * Odvození typu místa z historie pobytů (bez zásahu uživatele):
 * - DOMOV: potvrzený uživatelem („Jsem doma“), jinak místo, kde telefon nejčastěji přenocuje
 *   (alespoň 3 noci a ≥ 50 % nocí).
 * - STAVBA (typ WORK): místo, kde zaměstnanec v pracovní den (po–pá) stráví mezi 6 a 18 h alespoň 3 hodiny.
 *   Stačí jediný takový den – stavby se často mění.
 * Uživatelem potvrzené typy mají vždy přednost.
 */
object PlaceInference {

    data class Stats(val nights: Int, val siteDays: Int)

    const val SITE_DAY_MIN_MS = 3L * 3600 * 1000

    /**
     * @param now je-li zadáno, počítá se i probíhající pobyt po poslední jízdě (zaměstnanec stále stojí na stavbě).
     */
    fun stats(trips: List<Trip>, zone: ZoneId, now: Long? = null): Map<Long, Stats> {
        val sorted = trips.sortedBy { it.startTime }
        val stays = ArrayList<Triple<Long, Long, Long>>() // místo, od, do
        for (i in sorted.indices) {
            val a = sorted[i]
            if (a.active) continue
            val p = a.endPlaceId ?: continue
            val b = sorted.getOrNull(i + 1)
            if (b != null) {
                if (b.startPlaceId == p) stays += Triple(p, a.endTime, b.startTime)
            } else if (now != null && now > a.endTime) {
                stays += Triple(p, a.endTime, now)
            }
        }
        val nights = HashMap<Long, MutableSet<LocalDate>>()
        val dayMs = HashMap<Long, HashMap<LocalDate, Long>>()
        for ((p, from, to) in stays) {
            if (to <= from || to - from > 4L * 24 * 3600 * 1000) continue
            val zFrom = Instant.ofEpochMilli(from).atZone(zone)
            val zTo = Instant.ofEpochMilli(to).atZone(zone)
            var date = zFrom.toLocalDate()
            while (!date.isAfter(zTo.toLocalDate())) {
                val three = ZonedDateTime.of(date, LocalTime.of(3, 0), zone).toInstant().toEpochMilli()
                if (three in (from + 1) until to) nights.getOrPut(p) { HashSet() } += date
                if (date.dayOfWeek != DayOfWeek.SATURDAY && date.dayOfWeek != DayOfWeek.SUNDAY) {
                    val ws = ZonedDateTime.of(date, LocalTime.of(6, 0), zone).toInstant().toEpochMilli()
                    val we = ZonedDateTime.of(date, LocalTime.of(18, 0), zone).toInstant().toEpochMilli()
                    val overlap = minOf(we, to) - maxOf(ws, from)
                    if (overlap > 0) dayMs.getOrPut(p) { HashMap() }.merge(date, overlap, Long::plus)
                }
                date = date.plusDays(1)
            }
        }
        val ids = nights.keys + dayMs.keys
        return ids.associateWith { id ->
            Stats(nights[id]?.size ?: 0, dayMs[id]?.values?.count { it >= SITE_DAY_MIN_MS } ?: 0)
        }
    }

    /** Vrátí odvozené typy pro místa bez potvrzeného typu. */
    fun infer(places: List<Place>, trips: List<Trip>, zone: ZoneId, now: Long? = null): Map<Long, PlaceType> {
        val st = stats(trips, zone, now)
        val confirmed = places.filter { it.typeConfirmed }.associate { it.id to it.type }
        val result = HashMap<Long, PlaceType>()
        val totalNights = st.values.sumOf { it.nights }

        val confirmedHome = confirmed.entries.firstOrNull { it.value == PlaceType.HOME }?.key
        val home = confirmedHome ?: st.entries
            .filter { it.key !in confirmed }
            .maxByOrNull { it.value.nights }
            ?.takeIf { it.value.nights >= 3 && it.value.nights * 2 >= totalNights }
            ?.key
        for (p in places) {
            if (p.typeConfirmed) continue
            val s = st[p.id] ?: Stats(0, 0)
            result[p.id] = when {
                p.id == home -> PlaceType.HOME
                s.siteDays >= 1 -> PlaceType.WORK
                else -> PlaceType.UNKNOWN
            }
        }
        return result
    }
}
