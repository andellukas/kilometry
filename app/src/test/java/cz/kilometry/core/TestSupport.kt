package cz.kilometry.core

import java.time.LocalDateTime
import java.time.ZoneId
import kotlin.math.cos
import kotlin.math.sqrt

val PRAGUE: ZoneId = ZoneId.of("Europe/Prague")

fun at(y: Int, mo: Int, d: Int, h: Int, mi: Int = 0, s: Int = 0): Long =
    LocalDateTime.of(y, mo, d, h, mi, s).atZone(PRAGUE).toInstant().toEpochMilli()

/** Úložiště v paměti se stejnou sémantikou jako SQLite implementace. */
class InMemoryStore : Store {
    val trips = LinkedHashMap<Long, Trip>()
    val points = HashMap<Long, MutableList<Fix>>()
    val gaps = LinkedHashMap<Long, Gap>()
    val placesMap = LinkedHashMap<Long, Place>()
    val reportsMap = LinkedHashMap<String, ReportRecord>()
    val kv = HashMap<String, String>()
    private var seq = 0L

    @Synchronized override fun <T> tx(block: () -> T): T = block()

    @Synchronized override fun insertTrip(t: Trip): Long { val id = ++seq; trips[id] = t.copy(id = id); return id }
    @Synchronized override fun updateTrip(t: Trip) { trips[t.id] = t }
    @Synchronized override fun deleteTrip(id: Long) {
        trips.remove(id); points.remove(id); gaps.values.removeAll { it.tripId == id }
    }
    @Synchronized override fun trip(id: Long) = trips[id]
    @Synchronized override fun activeTrip() = trips.values.firstOrNull { it.active }
    @Synchronized override fun lastFinishedTrip() = trips.values.filter { !it.active }.maxByOrNull { it.endTime }
    @Synchronized override fun tripsStartingBetween(from: Long, to: Long) =
        trips.values.filter { !it.active && it.startTime >= from && it.startTime < to }.sortedBy { it.startTime }
    @Synchronized override fun unclassifiedTrips(since: Long) =
        trips.values.filter { !it.active && it.tripClass == TripClass.UNCLASSIFIED && it.startTime >= since }
    @Synchronized override fun labels(since: Long) = trips.values
        .filter { !it.active && it.classSource == ClassSource.USER && it.startTime >= since }
        .map { Label(it.startPlaceId, it.endPlaceId, it.tripClass, it.endTime) }

    @Synchronized override fun appendPoint(tripId: Long, f: Fix, totalDistanceM: Double) {
        points.getOrPut(tripId) { ArrayList() } += f
        trips[tripId]?.let { trips[tripId] = it.copy(distanceM = totalDistanceM, endTime = f.time, endLat = f.lat, endLon = f.lon) }
    }
    @Synchronized override fun lastPoint(tripId: Long) = points[tripId]?.lastOrNull()

    @Synchronized override fun insertGap(g: Gap): Long { val id = ++seq; gaps[id] = g.copy(id = id); return id }
    @Synchronized override fun updateGap(g: Gap) { gaps[g.id] = g }
    @Synchronized override fun openGap(kind: GapKind) = gaps.values.firstOrNull { it.kind == kind && it.endTime == null }
    @Synchronized override fun gapsForTrip(tripId: Long) = gaps.values.filter { it.tripId == tripId }
    @Synchronized override fun gapsOverlapping(from: Long, to: Long) =
        gaps.values.filter { it.startTime < to && (it.endTime ?: Long.MAX_VALUE) > from }

    @Synchronized override fun places() = placesMap.values.toList()
    @Synchronized override fun insertPlace(p: Place): Long { val id = ++seq; placesMap[id] = p.copy(id = id); return id }
    @Synchronized override fun updatePlace(p: Place) { placesMap[p.id] = p }

    @Synchronized override fun report(month: String) = reportsMap[month]
    @Synchronized override fun reports() = reportsMap.values.toList()
    @Synchronized override fun insertReport(r: ReportRecord): Boolean {
        if (reportsMap.containsKey(r.month)) return false
        reportsMap[r.month] = r; return true
    }
    @Synchronized override fun updateReport(r: ReportRecord) { reportsMap[r.month] = r }

    @Synchronized override fun get(key: String) = kv[key]
    @Synchronized override fun put(key: String, value: String?) { if (value == null) kv.remove(key) else kv[key] = value }
}

class FakePlatform : Engine.Platform {
    var gpsInterval: Long? = null
    val armed = ArrayList<Long>()
    val finished = ArrayList<Trip>()
    val asked = ArrayList<Trip>()
    var changes = 0
    override fun startGps(intervalMs: Long) { gpsInterval = intervalMs }
    override fun stopGps() { gpsInterval = null }
    override fun armMotion(delayMs: Long) { armed += delayMs }
    override fun onTripFinished(trip: Trip) { finished += trip }
    override fun ask(trip: Trip) { asked += trip }
    override fun onChanged() { changes++ }
}

/**
 * Generátor realistických GPS stop. Trasa je zadána body v metrech (východ, sever) od výchozího
 * bodu; poloha se převádí na zeměpisné souřadnice, přidává se gaussovský šum.
 */
class Sim(
    val originLat: Double = 49.1951,
    val originLon: Double = 16.6068,
    seed: Long = 42,
    val noiseM: Double = 4.0,
    /** Šum Dopplerovské rychlosti (m/s). */
    val speedNoise: Double = 0.3,
) {
    val rnd = java.util.Random(seed)
    private val mPerDegLat = 111_195.0
    private val mPerDegLon = 111_195.0 * cos(Math.toRadians(originLat))

    fun latLon(e: Double, n: Double) = (originLat + n / mPerDegLat) to (originLon + e / mPerDegLon)

    private fun noisySpeed(v: Double) = maxOf(0.0, v + rnd.nextGaussian() * speedNoise).toFloat()

    fun fix(t: Long, e: Double, n: Double, speed: Float, acc: Float = 6f, noise: Double = noiseM): Fix {
        val (lat, lon) = latLon(e + rnd.nextGaussian() * noise, n + rnd.nextGaussian() * noise)
        return Fix(t, lat, lon, acc, speed)
    }

    data class Leg(val toE: Double, val toN: Double, val speed: Double)

    /** Pohyb po lomené čáře danou rychlostí, vzorkování [stepMs]. Vrací polohy a skutečnou ujetou délku. */
    fun drive(
        startT: Long, startE: Double, startN: Double, legs: List<Leg>, stepMs: Long = 1000,
    ): Pair<List<Fix>, Double> {
        val out = ArrayList<Fix>()
        var t = startT
        var e = startE
        var n = startN
        var total = 0.0
        out += fix(t, e, n, noisySpeed(legs.first().speed))
        for (leg in legs) {
            val de = leg.toE - e
            val dn = leg.toN - n
            val len = sqrt(de * de + dn * dn)
            val steps = maxOf(1, (len / (leg.speed * stepMs / 1000.0)).toInt())
            // skutečná rychlost na úseku (počet kroků je celé číslo)
            val v = len / steps / (stepMs / 1000.0)
            for (i in 1..steps) {
                t += stepMs
                val f = i.toDouble() / steps
                out += fix(t, e + de * f, n + dn * f, noisySpeed(v))
            }
            total += len
            e = leg.toE; n = leg.toN
        }
        return out to total
    }

    /** Stání na místě se šumem. */
    fun stand(startT: Long, e: Double, n: Double, durationMs: Long, stepMs: Long = 1000, acc: Float = 8f): List<Fix> =
        (1..(durationMs / stepMs)).map { fix(startT + it * stepMs, e, n, (rnd.nextFloat() * 0.3f), acc) }
}

/** Pomocník pro přehrání stopy do enginu s pravidelnými tiky. */
fun Engine.play(fixes: List<Fix>, tickEveryMs: Long = 10_000) {
    var nextTick = fixes.firstOrNull()?.time?.plus(tickEveryMs) ?: return
    for (f in fixes) {
        while (f.time >= nextTick) { onTick(nextTick); nextTick += tickEveryMs }
        onFix(f)
    }
}

fun Engine.idle(from: Long, durationMs: Long, tickEveryMs: Long = 10_000) {
    var t = from + tickEveryMs
    while (t <= from + durationMs) { onTick(t); t += tickEveryMs }
}
