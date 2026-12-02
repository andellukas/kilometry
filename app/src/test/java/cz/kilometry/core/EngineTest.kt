package cz.kilometry.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.YearMonth

class EngineTest {

    private class World {
        val store = InMemoryStore()
        val platform = FakePlatform()
        var engine = Engine(store, platform, { PRAGUE })
        val sim = Sim(seed = 7)

        /** Celá jízda: pohyb → GPS stopa → zaparkování. Vrací skutečnou délku. */
        fun trip(t0: Long, fromE: Double, fromN: Double, toE: Double, toN: Double, speed: Double = 15.0): Double {
            engine.onMotion(t0)
            val (fixes, len) = sim.drive(t0, fromE, fromN, listOf(Sim.Leg(fromE, toN, speed), Sim.Leg(toE, toN, speed)))
            val stand = sim.stand(fixes.last().time, toE, toN, 6 * 60_000)
            engine.play(fixes + stand)
            engine.idle(stand.last().time, 31 * 60_000L)
            return len
        }
    }

    private val HOME = 0.0 to 0.0
    private val OFFICE = 6000.0 to 2000.0
    private val CUSTOMER = -60_000.0 to 40_000.0

    @Test
    fun learnsHomeAndSite_commuteToSiteIsWork() {
        val w = World()
        w.engine.onServiceStart(at(2026, 11, 2, 6, 0))
        for (day in listOf(2, 3, 4, 5, 6, 9, 10, 11)) {
            w.trip(at(2026, 11, day, 7, 0), HOME.first, HOME.second, OFFICE.first, OFFICE.second)
            w.trip(at(2026, 11, day, 16, 0), OFFICE.first, OFFICE.second, HOME.first, HOME.second)
        }
        val places = w.store.places()
        assertEquals("dvě místa", 2, places.size)
        val home = Places.match(places, w.sim.latLon(0.0, 0.0).first, w.sim.latLon(0.0, 0.0).second)!!
        val office = places.first { it.id != home.id }
        assertEquals(PlaceType.HOME, home.type)
        assertEquals(PlaceType.WORK, office.type)
        // cesty domov ↔ stavba jsou pracovní, a to zpětně i ty první
        assertTrue(w.store.trips.values.all { it.tripClass == TripClass.WORK })
    }

    /**
     * Typický týden: Ostrava → stavba A (150 km), přes den krám, večer krám a spaní v autě u stavby,
     * ráno na stavbu, ve středu přesun na stavbu B, v pátek domů.
     */
    @Test
    fun constructionWorkerWeek() {
        val w = World()
        val home = 0.0 to 0.0
        val siteA = -150_000.0 to -20_000.0
        val shopA = -148_000.0 to -21_000.0
        val sleepA = -149_000.0 to -19_500.0
        val siteB = -80_000.0 to -60_000.0
        val shopB = -81_500.0 to -61_000.0
        w.engine.onServiceStart(at(2026, 11, 2, 5, 0))
        w.engine.setHome(w.sim.latLon(0.0, 0.0).first, w.sim.latLon(0.0, 0.0).second, at(2026, 11, 2, 5, 1))
        val trips = ArrayList<Pair<String, Double>>()
        fun go(name: String, t: Long, a: Pair<Double, Double>, b: Pair<Double, Double>) {
            trips += name to w.trip(t, a.first, a.second, b.first, b.second, speed = 25.0)
        }
        fun hourly(from: Long, hours: Int) { for (h in 1..hours) w.engine.periodic(from + h * 3_600_000L) }

        go("Ostrava → stavba A", at(2026, 11, 2, 5, 15), home, siteA)
        hourly(at(2026, 11, 2, 8, 0), 6)
        go("stavba A → krám", at(2026, 11, 2, 16, 30), siteA, shopA)
        go("krám → spaní", at(2026, 11, 2, 17, 30), shopA, sleepA)
        go("spaní → stavba A", at(2026, 11, 3, 6, 30), sleepA, siteA)
        go("stavba A → oběd", at(2026, 11, 3, 11, 30), siteA, shopA)
        go("oběd → stavba A", at(2026, 11, 3, 12, 30), shopA, siteA)
        go("přesun stavba A → stavba B", at(2026, 11, 4, 6, 30), siteA, siteB)
        hourly(at(2026, 11, 4, 9, 0), 6)
        go("stavba B → krám", at(2026, 11, 4, 16, 30), siteB, shopB)
        go("krám → stavba B", at(2026, 11, 4, 17, 30), shopB, siteB)
        go("stavba B → Ostrava", at(2026, 11, 6, 14, 0), siteB, home)

        val byStart = w.store.trips.values.sortedBy { it.startTime }
        assertEquals(trips.size, byStart.size)
        val expected = listOf(
            TripClass.WORK, TripClass.PRIVATE, TripClass.PRIVATE, TripClass.PRIVATE, TripClass.PRIVATE,
            TripClass.PRIVATE, TripClass.WORK, TripClass.PRIVATE, TripClass.PRIVATE, TripClass.WORK,
        )
        byStart.forEachIndexed { i, t -> assertEquals(trips[i].first, expected[i], t.tripClass) }
        assertTrue("Honza se nemusel na nic ptát", w.platform.asked.isEmpty())
        val workKm = byStart.filter { it.tripClass == TripClass.WORK }.sumOf { it.distanceM }
        val expectedKm = trips.filterIndexed { i, _ -> expected[i] == TripClass.WORK }.sumOf { it.second }
        assertEquals(expectedKm, workKm, expectedKm * 0.02)
    }

    @Test
    fun oneTapConfirmation_teachesTheRoute() {
        val w = World()
        w.engine.onServiceStart(at(2026, 11, 2, 6, 0))
        w.engine.setHome(w.sim.latLon(0.0, 0.0).first, w.sim.latLon(0.0, 0.0).second, at(2026, 11, 2, 6, 1))
        w.trip(at(2026, 11, 2, 9, 0), HOME.first, HOME.second, CUSTOMER.first, CUSTOMER.second)
        w.trip(at(2026, 11, 2, 12, 0), CUSTOMER.first, CUSTOMER.second, HOME.first, HOME.second)
        w.trip(at(2026, 11, 3, 9, 0), HOME.first, HOME.second, CUSTOMER.first, CUSTOMER.second)
        val trips = w.platform.finished
        assertEquals(3, trips.size)
        assertTrue(trips.all { it.tripClass == TripClass.UNCLASSIFIED })

        w.engine.classify(trips[0].id, TripClass.WORK, at(2026, 11, 3, 10, 0))
        // po jednom potvrzení zbývající nezařazené dostanou návrh
        assertEquals(TripClass.WORK, w.store.trip(trips[1].id)!!.suggestion)
        assertEquals(TripClass.UNCLASSIFIED, w.store.trip(trips[1].id)!!.tripClass)

        w.engine.classify(trips[1].id, TripClass.WORK, at(2026, 11, 3, 10, 1))
        // po druhém potvrzení se třetí jízda zařadí sama
        val t3 = w.store.trip(trips[2].id)!!
        assertEquals(TripClass.WORK, t3.tripClass)
        assertEquals(ClassSource.LEARNED, t3.classSource)

        // a nová jízda po stejné trase také
        w.trip(at(2026, 11, 4, 9, 0), HOME.first, HOME.second, CUSTOMER.first, CUSTOMER.second)
        assertEquals(TripClass.WORK, w.platform.finished.last().tripClass)
    }

    @Test
    fun untrackedMovementBetweenTrips_isRecorded() {
        val w = World()
        w.engine.onServiceStart(at(2026, 11, 2, 6, 0))
        w.trip(at(2026, 11, 2, 9, 0), 0.0, 0.0, 0.0, 3000.0)
        // další jízda začíná o 4 km dál (pohyb nebyl změřen – např. telefon byl vypnutý)
        w.trip(at(2026, 11, 2, 14, 0), 4000.0, 3000.0, 4000.0, 8000.0)
        val g = w.store.gaps.values.single { it.kind == GapKind.BETWEEN_TRIPS }
        assertEquals(4000.0, g.straightM!!, 100.0)
        assertEquals(w.platform.finished.last().id, g.tripId)
        // vzdálenost druhé jízdy NEOBSAHUJE nezměřený úsek
        assertEquals(5000.0, w.platform.finished.last().distanceM, 120.0)
    }

    @Test
    fun processDeath_duringTrip_isRecoveredAndGapRecorded() {
        val w = World()
        w.engine.onServiceStart(at(2026, 11, 2, 6, 0))
        val t0 = at(2026, 11, 2, 8, 0)
        w.engine.onMotion(t0)
        val (fixes, _) = w.sim.drive(t0, 0.0, 0.0, listOf(Sim.Leg(0.0, 4000.0, 15.0)))
        val half = fixes.take(fixes.size / 2)
        w.engine.play(half)
        assertNotNull(w.store.activeTrip())
        val measured = w.store.activeTrip()!!.distanceM

        // proces ukončen systémem, po 20 min znovu spuštěn
        val crash = half.last().time + 1_000
        val restart = crash + 20 * 60_000
        val p2 = FakePlatform()
        val e2 = Engine(w.store, p2, { PRAGUE })
        e2.onServiceStart(restart, lastExitTime = crash, bootTime = 0)
        assertNull(w.store.activeTrip())
        val t = p2.finished.single()
        assertEquals(EndReason.TRACKING_INTERRUPTED, t.endReason)
        assertEquals(measured, t.distanceM, 1.0)
        val off = w.store.gaps.values.single { it.kind == GapKind.TRACKING_OFF }
        assertEquals(crash, off.startTime)
        assertEquals(restart, off.endTime)
    }

    @Test
    fun cleanShutdown_andBoot_produceExactOutage() {
        val w = World()
        w.engine.onServiceStart(at(2026, 11, 2, 6, 0))
        w.engine.onServiceStop(at(2026, 11, 2, 22, 0))
        assertNotNull(w.store.openGap(GapKind.TRACKING_OFF))
        val e2 = Engine(w.store, FakePlatform(), { PRAGUE })
        e2.onServiceStart(at(2026, 11, 3, 6, 30), bootTime = at(2026, 11, 3, 6, 29))
        val g = w.store.gaps.values.single()
        assertEquals(at(2026, 11, 2, 22, 0), g.startTime)
        assertEquals(at(2026, 11, 3, 6, 30), g.endTime)
        assertEquals(false, g.startUncertain)
    }

    @Test
    fun uncleanReboot_producesUncertainOutage() {
        val w = World()
        w.engine.onServiceStart(at(2026, 11, 2, 6, 0))
        w.engine.heartbeat(at(2026, 11, 2, 7, 0))
        val e2 = Engine(w.store, FakePlatform(), { PRAGUE })
        e2.onServiceStart(at(2026, 11, 2, 7, 40), bootTime = at(2026, 11, 2, 7, 39))
        val g = w.store.gaps.values.single()
        assertTrue(g.startUncertain)
        assertEquals(at(2026, 11, 2, 7, 0), g.startTime)
    }

    @Test
    fun quickRestart_withoutEvidence_noOutage() {
        val w = World()
        w.engine.onServiceStart(at(2026, 11, 2, 6, 0))
        w.engine.heartbeat(at(2026, 11, 2, 7, 0))
        Engine(w.store, FakePlatform(), { PRAGUE }).onServiceStart(at(2026, 11, 2, 7, 10))
        assertTrue(w.store.gaps.isEmpty())
    }

    @Test
    fun gpsSwitchedOff_isRecorded() {
        val w = World()
        w.engine.onServiceStart(at(2026, 11, 2, 6, 0))
        w.engine.onGpsEnabled(false, at(2026, 11, 2, 9, 0))
        w.engine.onGpsEnabled(false, at(2026, 11, 2, 9, 5))
        w.engine.onGpsEnabled(true, at(2026, 11, 2, 11, 0))
        val g = w.store.gaps.values.single()
        assertEquals(GapKind.GPS_OFF, g.kind)
        assertEquals(at(2026, 11, 2, 11, 0), g.endTime)
    }

    @Test
    fun falseDetection_leavesNoTrace() {
        val w = World()
        w.engine.onServiceStart(at(2026, 11, 2, 6, 0))
        w.trip(at(2026, 11, 2, 9, 0), 0.0, 0.0, 0.0, 150.0, speed = 7.0)
        assertTrue(w.store.trips.isEmpty())
        assertTrue(w.store.points.isEmpty())
    }

    @Test
    fun placeNaming_confirmsTypeAndReclassifies() {
        val w = World()
        w.engine.onServiceStart(at(2026, 11, 2, 6, 0))
        w.trip(at(2026, 11, 2, 9, 0), HOME.first, HOME.second, CUSTOMER.first, CUSTOMER.second)
        val t = w.platform.finished.single()
        assertEquals(TripClass.UNCLASSIFIED, t.tripClass)
        w.engine.updatePlace(t.startPlaceId!!, "Sklad Brno", PlaceType.WORK, at(2026, 11, 2, 10, 0))
        w.engine.updatePlace(t.endPlaceId!!, "Pobočka Blansko", PlaceType.WORK, at(2026, 11, 2, 10, 0))
        val upd = w.store.trip(t.id)!!
        assertEquals(TripClass.WORK, upd.tripClass)
        assertEquals(ClassSource.RULE, upd.classSource)
    }

    @Test
    fun monthSummary_sumsByClass() {
        val w = World()
        w.engine.onServiceStart(at(2026, 11, 2, 6, 0))
        w.trip(at(2026, 11, 2, 9, 0), 0.0, 0.0, 0.0, 3000.0)
        w.trip(at(2026, 11, 2, 12, 0), 0.0, 3000.0, 0.0, 9000.0)
        val trips = w.platform.finished
        w.engine.classify(trips[0].id, TripClass.WORK, at(2026, 11, 2, 18, 0))
        w.engine.classify(trips[1].id, TripClass.PRIVATE, at(2026, 11, 2, 18, 0))
        val s = MonthSummary.of(w.store, YearMonth.of(2026, 11), PRAGUE)
        assertEquals(trips[0].distanceM, s.workM, 0.001)
        assertEquals(trips[1].distanceM, s.privateM, 0.001)
        assertEquals(0, s.pending.size)
        assertEquals(1, s.workCount)
    }

    @Test
    fun trafficJam_isOneTripAndOneQuestion() {
        val w = World()
        w.engine.onServiceStart(at(2026, 11, 2, 6, 0))
        val t0 = at(2026, 11, 2, 8, 0)
        w.engine.onMotion(t0)
        val (a, l1) = w.sim.drive(t0, 0.0, 0.0, listOf(Sim.Leg(0.0, 4000.0, 20.0)))
        val jam = w.sim.stand(a.last().time, 0.0, 4000.0, 5 * 60_000)
        w.engine.play(a + jam)
        assertTrue(w.engine.isPaused)
        assertNotNull("jízda zůstává rozpracovaná", w.store.activeTrip())
        assertTrue(w.platform.finished.isEmpty())
        w.engine.idle(jam.last().time, 15 * 60_000L)
        val resume = jam.last().time + 15 * 60_000L
        w.engine.onMotion(resume)
        val (b, l2) = w.sim.drive(resume, 0.0, 4000.0, listOf(Sim.Leg(5000.0, 4000.0, 20.0)))
        val stand = w.sim.stand(b.last().time, 5000.0, 4000.0, 6 * 60_000)
        w.engine.play(b + stand)
        w.engine.idle(stand.last().time, 31 * 60_000L)
        assertEquals("jedna jízda, jedna otázka", 1, w.platform.finished.size)
        assertEquals(1, w.store.trips.size)
        assertEquals(l1 + l2, w.platform.finished.single().distanceM, (l1 + l2) * 0.02)
    }
}
