package cz.kilometry.core

import java.time.Instant
import java.time.YearMonth
import java.time.ZoneId

/**
 * Řídí celý proces: detektor jízd, ukládání, místa, učení, zařazování a evidenci výpadků.
 * Všechny metody se volají z jednoho vlákna (na Androidu vlákno služby sledování).
 */
class Engine(
    private val store: Store,
    private val platform: Platform,
    private val zone: () -> ZoneId = { ZoneId.systemDefault() },
    cfg: DetectorConfig = DetectorConfig(),
) {
    interface Platform {
        fun startGps(intervalMs: Long)
        fun stopGps()
        fun armMotion(delayMs: Long)
        /** Zavolat [Engine.onTick] za danou dobu (konec pauzy v koloně i bez pohybu telefonu). */
        fun scheduleTick(delayMs: Long) {}
        /** Jízda dokončena a uložena. */
        fun onTripFinished(trip: Trip) {}
        /** Zeptat se uživatele, zda byla jízda pracovní (upozornění s tlačítky). */
        fun ask(trip: Trip) {}
        /** Jízda se zařadila sama – případný dotaz už není potřeba. */
        fun resolved(tripId: Long) {}
        /** Data se změnila (obnovení UI a stavové notifikace). */
        fun onChanged() {}
    }

    companion object {
        /** Nová jízda dál než tato vzdálenost od konce předchozí = nezměřený pohyb mezi jízdami. */
        const val CONTINUITY_GAP_M = 500.0
        /** Bez důkazu o běhu sledování po tuto dobu se zaeviduje výpadek s nejistým začátkem. */
        const val ALIVE_TOLERANCE_MS = 75 * 60_000L
        const val LEARNING_WINDOW_MS = 400L * 24 * 3600 * 1000
        const val INFERENCE_WINDOW_MS = 90L * 24 * 3600 * 1000
        const val RECLASSIFY_WINDOW_MS = 70L * 24 * 3600 * 1000
        /** Jízda na nové místo bez celodenního pobytu: po této době se uživatele zeptáme. */
        const val AWAIT_STAY_MS = 12L * 3600 * 1000
    }

    val detector = TripDetector(cfg) { lat, lon -> isKnownPlace(lat, lon) }
    private var activeId: Long? = null

    /** Známé místo = domov, práce, pojmenované nebo již dříve navštívené. Tam se na pokračování jízdy nečeká. */
    private fun isKnownPlace(lat: Double, lon: Double): Boolean {
        val p = Places.match(store.places(), lat, lon) ?: return false
        return p.typeConfirmed || !p.name.isNullOrBlank() || p.weight >= 2 || p.type == PlaceType.HOME || p.type == PlaceType.WORK
    }

    val isRecording: Boolean get() = detector.state == TripDetector.State.RECORDING
    val isPaused: Boolean get() = detector.state == TripDetector.State.PAUSED || detector.resuming
    val currentDistanceM: Double get() = detector.currentDistanceM

    private fun awaitKey(id: Long) = "await_$id"
    private fun askedKey(id: Long) = "asked_$id"

    // ------------------------------------------------------------------ životní cyklus

    /**
     * Start služby (spuštění aplikace, restart telefonu, obnova po ukončení systémem).
     * @param lastExitTime čas posledního ukončení procesu podle systému (Android 11+), pokud je znám
     * @param bootTime čas posledního spuštění telefonu
     */
    fun onServiceStart(now: Long, lastExitTime: Long? = null, bootTime: Long = 0) {
        store.tx {
            if (store.get(Keys.FIRST_MONTH) == null) {
                store.put(Keys.FIRST_MONTH, YearMonth.from(Instant.ofEpochMilli(now).atZone(zone())).toString())
            }
            if (store.get(Keys.INSTALL_ID) == null) {
                store.put(Keys.INSTALL_ID, java.util.UUID.randomUUID().toString().replace("-", "").take(16))
            }
            recoverInterruptedTrip(now)
            val open = store.openGap(GapKind.TRACKING_OFF)
            if (open != null) {
                store.updateGap(open.copy(endTime = now))
            } else {
                val alive = store.get(Keys.ALIVE_AT)?.toLongOrNull()
                if (alive != null) {
                    val gap = when {
                        lastExitTime != null && lastExitTime >= alive ->
                            if (now - lastExitTime >= 60_000) Gap(kind = GapKind.TRACKING_OFF, startTime = lastExitTime, endTime = now) else null
                        bootTime > alive -> Gap(kind = GapKind.TRACKING_OFF, startTime = alive, endTime = now, startUncertain = true)
                        now - alive > ALIVE_TOLERANCE_MS -> Gap(kind = GapKind.TRACKING_OFF, startTime = alive, endTime = now, startUncertain = true)
                        else -> null
                    }
                    if (gap != null) store.insertGap(gap)
                }
            }
            store.put(Keys.ALIVE_AT, now.toString())
        }
        platform.armMotion(0)
        platform.onChanged()
    }

    /** Řízené ukončení (vypnutí telefonu, zastavení služby). Výpadek se uzavře při příštím startu. */
    fun onServiceStop(now: Long) {
        handle(detector.forceEnd(), now)
        store.tx {
            if (store.openGap(GapKind.TRACKING_OFF) == null) {
                store.insertGap(Gap(kind = GapKind.TRACKING_OFF, startTime = now))
            }
            store.put(Keys.ALIVE_AT, now.toString())
        }
        platform.onChanged()
    }

    /** Doklad, že sledování běží (pravidelný „tep“). */
    fun heartbeat(now: Long) {
        store.put(Keys.ALIVE_AT, now.toString())
    }

    fun onGpsEnabled(enabled: Boolean, now: Long) {
        detector.gpsEnabled = enabled
        store.tx {
            val open = store.openGap(GapKind.GPS_OFF)
            if (!enabled && open == null) store.insertGap(Gap(kind = GapKind.GPS_OFF, startTime = now))
            if (enabled && open != null) store.updateGap(open.copy(endTime = now))
        }
        platform.onChanged()
    }

    // ------------------------------------------------------------------ vstupy ze senzorů

    fun onMotion(now: Long) = handle(detector.onMotion(now), now)

    fun onFix(fix: Fix) = handle(detector.onFix(fix), fix.time)

    fun onTick(now: Long) {
        handle(detector.onTick(now), now)
        if (detector.state != TripDetector.State.IDLE) store.put(Keys.ALIVE_AT, now.toString())
    }

    private fun handle(outs: List<DetectorOut>, now: Long) {
        if (outs.isEmpty()) return
        var changed = false
        for (o in outs) when (o) {
            is DetectorOut.StartGps -> platform.startGps(o.intervalMs)
            DetectorOut.StopGps -> platform.stopGps()
            is DetectorOut.ArmMotion -> platform.armMotion(o.delayMs)
            is DetectorOut.ScheduleTick -> platform.scheduleTick(o.delayMs)
            DetectorOut.TripPaused, DetectorOut.TripResumed -> changed = true
            is DetectorOut.TripStarted -> { tripStarted(o.start); changed = true }
            is DetectorOut.PointAccepted -> activeId?.let { store.appendPoint(it, o.fix, o.totalDistanceM) }
            is DetectorOut.GapDetected -> { gapInTrip(o.from, o.to); changed = true }
            is DetectorOut.TripEnded -> {
                val t = finishTrip(o.start, o.end, o.distanceM, o.reason)
                if (t != null) platform.onTripFinished(t)
                changed = true
            }
            DetectorOut.TripDiscarded -> { activeId?.let { store.deleteTrip(it) }; activeId = null; changed = true }
        }
        if (changed) platform.onChanged()
    }

    private fun tripStarted(start: Fix) {
        store.tx {
            val last = store.lastFinishedTrip()
            val sp = assignPlace(start.lat, start.lon)
            val id = store.insertTrip(
                Trip(0, start.time, start.time, start.lat, start.lon, start.lat, start.lon, startPlaceId = sp.id, active = true)
            )
            store.appendPoint(id, start, 0.0)
            activeId = id
            if (last != null) {
                val d = Geo.distance(last.endLat, last.endLon, start.lat, start.lon)
                if (d > CONTINUITY_GAP_M) {
                    store.insertGap(
                        Gap(
                            kind = GapKind.BETWEEN_TRIPS, tripId = id,
                            startTime = last.endTime, endTime = start.time,
                            fromLat = last.endLat, fromLon = last.endLon, toLat = start.lat, toLon = start.lon,
                            straightM = d,
                        )
                    )
                }
            }
            // pobyt na místě, odkud právě vyjíždí, skončil – mohl z něj udělat stavbu
            refreshPlaceTypes(start.time)
            reclassifyOpen(start.time)
            askDue(start.time, stayEnded = true)
        }
    }

    private fun gapInTrip(from: Fix, to: Fix) {
        val id = activeId ?: return
        store.insertGap(
            Gap(
                kind = GapKind.IN_TRIP, tripId = id, startTime = from.time, endTime = to.time,
                fromLat = from.lat, fromLon = from.lon, toLat = to.lat, toLon = to.lon,
                straightM = Geo.distance(from, to),
            )
        )
    }

    /** Jízda rozpracovaná v okamžiku ukončení procesu se uzavře posledním uloženým bodem. */
    private fun recoverInterruptedTrip(now: Long) {
        if (detector.state == TripDetector.State.RECORDING) return
        val t = store.activeTrip() ?: return
        val last = store.lastPoint(t.id)
        activeId = t.id
        if (last == null || t.distanceM < detector.cfg.minTripDistanceM) {
            store.deleteTrip(t.id)
            activeId = null
            return
        }
        val start = Fix(t.startTime, t.startLat, t.startLon, 0f)
        val done = finishTrip(start, last, t.distanceM, EndReason.TRACKING_INTERRUPTED)
        if (done != null) platform.onTripFinished(done)
    }

    private fun finishTrip(start: Fix, end: Fix, distanceM: Double, reason: EndReason): Trip? {
        val id = activeId ?: return null
        activeId = null
        return store.tx {
            val trip = store.trip(id) ?: return@tx null
            val spId = trip.startPlaceId ?: assignPlace(start.lat, start.lon).id
            val ep = assignPlace(end.lat, end.lon)
            refreshPlaceTypes(end.time)
            val all = store.places()
            val places = all.associateBy { it.id }
            val gaps = store.gapsForTrip(id).filter { it.kind == GapKind.IN_TRIP }
            val d = Classifier().classify(
                trip.startLat, trip.startLon, end.lat, end.lon,
                places[spId], places[ep.id], all, store.labels(end.time - LEARNING_WINDOW_MS),
            )
            if (d.awaitingStay) store.put(awaitKey(id), "1")
            val done = trip.copy(
                endTime = end.time, endLat = end.lat, endLon = end.lon,
                startPlaceId = spId, endPlaceId = ep.id,
                distanceM = distanceM,
                tripClass = d.tripClass, classSource = d.source, suggestion = d.suggestion,
                endReason = reason,
                gapCount = gaps.size,
                gapMs = gaps.sumOf { (it.endTime ?: it.startTime) - it.startTime },
                gapStraightM = gaps.sumOf { it.straightM ?: 0.0 },
                active = false,
            )
            store.updateTrip(done)
            if (done.tripClass == TripClass.UNCLASSIFIED && !d.awaitingStay) ask(done)
            done
        }
    }

    private fun ask(t: Trip) {
        if (store.get(askedKey(t.id)) != null) return
        store.put(askedKey(t.id), "1")
        platform.ask(t)
    }

    /**
     * Zeptá se na jízdy, které čekaly, zda cíl bude stavba, a už se to nestalo:
     * zaměstnanec odtamtud odjel ([stayEnded]) nebo uplynulo [AWAIT_STAY_MS].
     */
    private fun askDue(now: Long, stayEnded: Boolean = false) {
        for (t in openUnclassified(now)) {
            if (t.active || store.get(askedKey(t.id)) != null) continue
            val awaiting = store.get(awaitKey(t.id)) != null
            if (!awaiting || (stayEnded && t.endTime < now) || now - t.endTime >= AWAIT_STAY_MS) ask(t)
        }
    }

    private fun openUnclassified(now: Long): List<Trip> {
        val frozen = store.reports().map { it.month }.toSet()
        return store.unclassifiedTrips(now - RECLASSIFY_WINDOW_MS)
            .filter { YearMonth.from(Instant.ofEpochMilli(it.startTime).atZone(zone())).toString() !in frozen }
    }

    /**
     * Pravidelná kontrola (každou hodinu a při startu služby): zaměstnanec stojí na stavbě dost dlouho →
     * místo se stane stavbou a cesta na ni se zařadí sama. Případně se zeptá na nevyřešené jízdy.
     */
    fun periodic(now: Long) {
        store.tx {
            val ongoing = activeId == null && store.activeTrip() == null
            refreshPlaceTypes(now, ongoingStay = ongoing)
            reclassifyOpen(now)
            askDue(now)
        }
        platform.onChanged()
    }

    private fun assignPlace(lat: Double, lon: Double): Place {
        val m = Places.match(store.places(), lat, lon)
        return if (m != null) {
            val upd = Places.absorb(m, lat, lon)
            store.updatePlace(upd)
            upd
        } else {
            val p = Place(0, lat, lon)
            p.copy(id = store.insertPlace(p))
        }
    }

    private fun refreshPlaceTypes(now: Long, ongoingStay: Boolean = false) {
        val places = store.places()
        val trips = store.tripsStartingBetween(now - INFERENCE_WINDOW_MS, now + 1) + listOfNotNull(store.activeTrip())
        val inferred = PlaceInference.infer(places, trips, zone(), if (ongoingStay) now else null)
        for (p in places) {
            val t = inferred[p.id] ?: continue
            if (!p.typeConfirmed && p.type != t) store.updatePlace(p.copy(type = t))
        }
    }

    // ------------------------------------------------------------------ akce uživatele

    /** Zařazení jízdy uživatelem (jedno klepnutí). Poučí se z něj i ostatní nezařazené jízdy. */
    fun classify(tripId: Long, cls: TripClass, now: Long) {
        store.tx {
            val t = store.trip(tripId) ?: return@tx
            if (t.active) return@tx
            val src = if (cls == TripClass.UNCLASSIFIED) ClassSource.NONE else ClassSource.USER
            store.updateTrip(t.copy(tripClass = cls, classSource = src, suggestion = cls))
            store.put(askedKey(tripId), "1")
            reclassifyOpen(now)
        }
        platform.onChanged()
    }

    /** Pojmenování / určení typu místa uživatelem. */
    fun updatePlace(placeId: Long, name: String?, type: PlaceType, now: Long) {
        store.tx {
            val p = store.places().firstOrNull { it.id == placeId } ?: return@tx
            if (type == PlaceType.HOME) {
                // domov může být jen jeden potvrzený
                store.places().filter { it.id != placeId && it.typeConfirmed && it.type == PlaceType.HOME }
                    .forEach { store.updatePlace(it.copy(type = PlaceType.UNKNOWN, typeConfirmed = false)) }
            }
            store.updatePlace(
                p.copy(
                    name = name?.trim()?.ifEmpty { null },
                    type = type,
                    typeConfirmed = type != PlaceType.UNKNOWN,
                )
            )
            refreshPlaceTypes(now)
            reclassifyOpen(now)
        }
        platform.onChanged()
    }

    /** „Jsem doma“ – uloží aktuální polohu jako domov. */
    fun setHome(lat: Double, lon: Double, now: Long) {
        val id = store.tx { (Places.match(store.places(), lat, lon) ?: Place(0, lat, lon).let { it.copy(id = store.insertPlace(it)) }).id }
        updatePlace(id, null, PlaceType.HOME, now)
    }

    /**
     * Znovu vyhodnotí všechny automaticky zařazené a nezařazené jízdy v měsících, jejichž přehled
     * ještě nevznikl (nově poznaná stavba nebo domov může změnit zařazení). Odpovědi uživatele se nemění.
     */
    private fun reclassifyOpen(now: Long) {
        val all = store.places()
        val places = all.associateBy { it.id }
        val labels = store.labels(now - LEARNING_WINDOW_MS)
        val cl = Classifier()
        val frozen = store.reports().map { it.month }.toSet()
        for (t in store.tripsStartingBetween(now - RECLASSIFY_WINDOW_MS, now + 1)) {
            if (t.classSource == ClassSource.USER) continue
            val month = YearMonth.from(Instant.ofEpochMilli(t.startTime).atZone(zone())).toString()
            if (month in frozen) continue
            val d = cl.classify(t.startLat, t.startLon, t.endLat, t.endLon,
                t.startPlaceId?.let { places[it] }, t.endPlaceId?.let { places[it] }, all, labels)
            if (d.tripClass != t.tripClass || d.suggestion != t.suggestion || d.source != t.classSource) {
                store.updateTrip(t.copy(tripClass = d.tripClass, classSource = d.source, suggestion = d.suggestion))
                if (t.tripClass == TripClass.UNCLASSIFIED && d.tripClass != TripClass.UNCLASSIFIED) platform.resolved(t.id)
            }
            if (!d.awaitingStay) store.put(awaitKey(t.id), null)
        }
    }
}

/** Souhrn za měsíc pro hlavní obrazovku. */
data class MonthSummary(
    val month: YearMonth,
    val workM: Double,
    val privateM: Double,
    val unclassifiedM: Double,
    val workCount: Int,
    val trips: List<Trip>,
) {
    val pending: List<Trip> get() = trips.filter { it.tripClass == TripClass.UNCLASSIFIED }

    companion object {
        fun of(store: Store, month: YearMonth, zone: ZoneId): MonthSummary {
            val from = month.atDay(1).atStartOfDay(zone).toInstant().toEpochMilli()
            val to = month.plusMonths(1).atDay(1).atStartOfDay(zone).toInstant().toEpochMilli()
            val trips = store.tripsStartingBetween(from, to).sortedByDescending { it.startTime }
            return MonthSummary(
                month,
                trips.filter { it.tripClass == TripClass.WORK }.sumOf { it.distanceM },
                trips.filter { it.tripClass == TripClass.PRIVATE }.sumOf { it.distanceM },
                trips.filter { it.tripClass == TripClass.UNCLASSIFIED }.sumOf { it.distanceM },
                trips.count { it.tripClass == TripClass.WORK },
                trips,
            )
        }
    }
}
