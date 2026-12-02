package cz.kilometry.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class TripDetectorTest {

    /** Přehraje polohy a pak ještě [tailMs] tiká (výchozí 31 min – vyprší i případná pauza v koloně). */
    private fun run(det: TripDetector, fixes: List<Fix>, tickMs: Long = 10_000, tailMs: Long = 31 * 60_000L): List<DetectorOut> {
        val out = ArrayList<DetectorOut>()
        var nextTick = fixes.first().time + tickMs
        for (f in fixes) {
            while (f.time >= nextTick) { out += det.onTick(nextTick); nextTick += tickMs }
            out += det.onFix(f)
        }
        val end = fixes.last().time + tailMs
        while (nextTick <= end) { out += det.onTick(nextTick); nextTick += tickMs }
        return out
    }

    private fun cityRoute() = listOf(
        Sim.Leg(0.0, 40.0, 1.4),          // chůze k autu
        Sim.Leg(300.0, 40.0, 8.0),        // rozjezd
        Sim.Leg(300.0, 1500.0, 13.9),     // 50 km/h
        Sim.Leg(2500.0, 2600.0, 22.0),    // 80 km/h
        Sim.Leg(6000.0, 2600.0, 30.0),    // 108 km/h
        Sim.Leg(6200.0, 2800.0, 8.0),     // příjezd
    )

    @Test
    fun drive_isDetected_andMeasuredWithin2Percent() {
        val sim = Sim()
        val t0 = at(2026, 11, 3, 7, 30)
        val det = TripDetector()
        val outs = ArrayList<DetectorOut>()
        outs += det.onMotion(t0)
        val (driveFixes, length) = sim.drive(t0, 0.0, 0.0, cityRoute())
        val park = sim.stand(driveFixes.last().time, 6200.0, 2800.0, 6 * 60_000)
        outs += run(det, driveFixes + park)

        val started = outs.filterIsInstance<DetectorOut.TripStarted>()
        val ended = outs.filterIsInstance<DetectorOut.TripEnded>()
        assertEquals(1, started.size)
        assertEquals(1, ended.size)
        val e = ended[0]
        assertEquals(EndReason.STOPPED, e.reason)
        val err = abs(e.distanceM - length) / length
        assertTrue("odchylka ${"%.2f".format(err * 100)} % (změřeno ${e.distanceM}, skutečně $length)", err < 0.02)
        // konec jízdy = příjezd, ne konec čekání na parkovišti
        assertTrue(e.end.time <= driveFixes.last().time + 5_000)
        assertEquals(TripDetector.State.IDLE, det.state)
        assertTrue(outs.any { it is DetectorOut.ArmMotion })
    }

    @Test
    fun stationaryPhone_probeStopsEarly_andBacksOff() {
        val sim = Sim()
        val det = TripDetector()
        val t0 = at(2026, 11, 3, 10, 0)
        val o1 = det.onMotion(t0)
        assertTrue(o1.single() is DetectorOut.StartGps)
        val outs = run(det, sim.stand(t0, 0.0, 0.0, 90_000, acc = 10f))
        assertTrue(outs.any { it is DetectorOut.StopGps })
        assertFalse(outs.any { it is DetectorOut.TripStarted })
        val stopAt = outs.indexOfFirst { it is DetectorOut.StopGps }
        assertEquals(DetectorOut.ArmMotion(0), outs[stopAt + 1])
        // GPS nesvítí zbytečně celou dobu limitu
        assertEquals(TripDetector.State.IDLE, det.state)

        // opakované neúspěšné pokusy prodlužují prodlevu (šetří baterii)
        det.onMotion(t0 + 200_000)
        val outs2 = run(det, sim.stand(t0 + 200_000, 0.0, 0.0, 90_000, acc = 10f))
        assertTrue(outs2.contains(DetectorOut.ArmMotion(60_000)))
    }

    @Test
    fun noGpsFix_indoors_probeTimesOut() {
        val det = TripDetector()
        val t0 = at(2026, 11, 3, 10, 0)
        det.onMotion(t0)
        assertTrue(det.onTick(t0 + 60_000).isEmpty())
        val out = det.onTick(t0 + 120_000)
        assertTrue(out.contains(DetectorOut.StopGps))
        assertEquals(TripDetector.State.IDLE, det.state)
    }

    @Test
    fun walking_isNotATrip() {
        val sim = Sim()
        val det = TripDetector()
        val t0 = at(2026, 11, 3, 12, 0)
        det.onMotion(t0)
        val (fixes, _) = sim.drive(t0, 0.0, 0.0, listOf(Sim.Leg(0.0, 400.0, 1.4), Sim.Leg(200.0, 400.0, 1.4)))
        val outs = run(det, fixes)
        assertFalse(outs.any { it is DetectorOut.TripStarted })
        assertTrue(outs.contains(DetectorOut.StopGps))
    }

    @Test
    fun cycling_atModerateSpeed_isNotATrip() {
        val sim = Sim()
        val det = TripDetector()
        val t0 = at(2026, 11, 3, 12, 0)
        det.onMotion(t0)
        val (fixes, _) = sim.drive(t0, 0.0, 0.0, listOf(Sim.Leg(0.0, 600.0, 4.5)))
        assertFalse(run(det, fixes).any { it is DetectorOut.TripStarted })
    }

    @Test
    fun tunnel_gapIsReported_andNotCounted() {
        val sim = Sim()
        val det = TripDetector()
        val t0 = at(2026, 11, 3, 8, 0)
        det.onMotion(t0)
        val (all, length) = sim.drive(t0, 0.0, 0.0, listOf(Sim.Leg(0.0, 6000.0, 25.0)))
        // tunel: 60 s bez polohy uprostřed (≈ 1 500 m)
        val tunnelStart = t0 + 100_000
        val fixes = all.filter { it.time < tunnelStart || it.time > tunnelStart + 60_000 }
        val outs = run(det, fixes + sim.stand(all.last().time, 0.0, 6000.0, 5 * 60_000))
        val gaps = outs.filterIsInstance<DetectorOut.GapDetected>()
        assertEquals(1, gaps.size)
        val gapLen = Geo.distance(gaps[0].from, gaps[0].to)
        val ended = outs.filterIsInstance<DetectorOut.TripEnded>().single()
        assertEquals("nezapočtená vzdálenost", length - gapLen, ended.distanceM, length * 0.02)
        assertTrue(gapLen > 1400)
    }

    @Test
    fun shortGpsDropout_belowThreshold_isMeasuredNormally() {
        val sim = Sim()
        val det = TripDetector()
        val t0 = at(2026, 11, 3, 8, 0)
        det.onMotion(t0)
        val (all, length) = sim.drive(t0, 0.0, 0.0, listOf(Sim.Leg(0.0, 5000.0, 20.0)))
        val fixes = all.filter { it.time < t0 + 100_000 || it.time > t0 + 115_000 }
        val outs = run(det, fixes + sim.stand(all.last().time, 0.0, 5000.0, 5 * 60_000))
        assertTrue(outs.none { it is DetectorOut.GapDetected })
        assertEquals(length, outs.filterIsInstance<DetectorOut.TripEnded>().single().distanceM, length * 0.02)
    }

    @Test
    fun outlierFix_isIgnored() {
        val sim = Sim()
        val det = TripDetector()
        val t0 = at(2026, 11, 3, 8, 0)
        det.onMotion(t0)
        val (all, length) = sim.drive(t0, 0.0, 0.0, listOf(Sim.Leg(3000.0, 0.0, 15.0)))
        val withSpike = all.toMutableList()
        val i = 120
        withSpike[i] = withSpike[i].copy(lat = withSpike[i].lat + 0.02) // ~2,2 km mimo
        val outs = run(det, withSpike + sim.stand(all.last().time, 3000.0, 0.0, 5 * 60_000))
        assertEquals(length, outs.filterIsInstance<DetectorOut.TripEnded>().single().distanceM, length * 0.02)
        assertTrue(outs.none { it is DetectorOut.GapDetected })
    }

    @Test
    fun inaccurateFixes_areIgnored() {
        val sim = Sim()
        val det = TripDetector()
        val t0 = at(2026, 11, 3, 8, 0)
        det.onMotion(t0)
        val (all, length) = sim.drive(t0, 0.0, 0.0, listOf(Sim.Leg(0.0, 4000.0, 15.0)))
        // každá pátá poloha velmi nepřesná a posunutá
        val noisy = all.mapIndexed { i, f -> if (i % 5 == 0 && i > 10) f.copy(accuracy = 120f, lon = f.lon + 0.003) else f }
        val outs = run(det, noisy + sim.stand(all.last().time, 0.0, 4000.0, 5 * 60_000))
        assertEquals(length, outs.filterIsInstance<DetectorOut.TripEnded>().single().distanceM, length * 0.02)
    }

    @Test
    fun waitingAtTrafficLights_doesNotEndTrip_norAddDrift() {
        val sim = Sim(noiseM = 6.0)
        val det = TripDetector()
        val t0 = at(2026, 11, 3, 8, 0)
        det.onMotion(t0)
        val (a, l1) = sim.drive(t0, 0.0, 0.0, listOf(Sim.Leg(0.0, 2000.0, 14.0)))
        val wait = sim.stand(a.last().time, 0.0, 2000.0, 150_000) // 2,5 min na semaforu
        val (b, l2) = sim.drive(wait.last().time, 0.0, 2000.0, listOf(Sim.Leg(2000.0, 2000.0, 14.0)))
        val park = sim.stand(b.last().time, 2000.0, 2000.0, 5 * 60_000)
        val outs = run(det, a + wait + b + park)
        val ended = outs.filterIsInstance<DetectorOut.TripEnded>()
        assertEquals(1, ended.size)
        assertEquals(l1 + l2, ended[0].distanceM, (l1 + l2) * 0.02)
    }

    @Test
    fun signalLostInGarage_endsTripAtLastMeasuredPoint() {
        val sim = Sim()
        val det = TripDetector()
        val t0 = at(2026, 11, 3, 8, 0)
        det.onMotion(t0)
        val (fixes, length) = sim.drive(t0, 0.0, 0.0, listOf(Sim.Leg(0.0, 3000.0, 15.0)))
        val outs = run(det, fixes, tailMs = 5 * 60_000)
        val e = outs.filterIsInstance<DetectorOut.TripEnded>().single()
        assertEquals(EndReason.SIGNAL_LOST, e.reason)
        assertEquals(length, e.distanceM, length * 0.02)
        assertTrue(e.end.time >= fixes.last().time - 3_000)
    }

    @Test
    fun veryShortMovement_isDiscarded() {
        val sim = Sim()
        val det = TripDetector()
        val t0 = at(2026, 11, 3, 8, 0)
        det.onMotion(t0)
        val (fixes, _) = sim.drive(t0, 0.0, 0.0, listOf(Sim.Leg(0.0, 200.0, 7.0)))
        val outs = run(det, fixes + sim.stand(fixes.last().time, 0.0, 200.0, 5 * 60_000))
        assertTrue(outs.any { it is DetectorOut.TripStarted })
        assertTrue(outs.any { it == DetectorOut.TripDiscarded })
        assertTrue(outs.none { it is DetectorOut.TripEnded })
    }

    @Test
    fun speedlessFixes_detectedByDisplacement() {
        val sim = Sim()
        val det = TripDetector()
        val t0 = at(2026, 11, 3, 8, 0)
        det.onMotion(t0)
        val (fixes, _) = sim.drive(t0, 0.0, 0.0, listOf(Sim.Leg(0.0, 3000.0, 15.0)))
        val noSpeed = fixes.map { it.copy(speed = Float.NaN) }
        val outs = run(det, noSpeed + sim.stand(fixes.last().time, 0.0, 3000.0, 5 * 60_000).map { it.copy(speed = Float.NaN) })
        assertTrue(outs.any { it is DetectorOut.TripStarted })
        val e = outs.filterIsInstance<DetectorOut.TripEnded>().single()
        assertEquals(3000.0, e.distanceM, 60.0)
    }

    @Test
    fun gpsDisabled_noProbe() {
        val det = TripDetector()
        det.gpsEnabled = false
        val o = det.onMotion(at(2026, 11, 3, 8, 0))
        assertTrue(o.single() is DetectorOut.ArmMotion)
        assertEquals(TripDetector.State.IDLE, det.state)
    }

    @Test
    fun forceEnd_whileRecording_keepsMeasuredDistance() {
        val sim = Sim()
        val det = TripDetector()
        val t0 = at(2026, 11, 3, 8, 0)
        det.onMotion(t0)
        val (fixes, length) = sim.drive(t0, 0.0, 0.0, listOf(Sim.Leg(0.0, 2000.0, 15.0)))
        run(det, fixes, tailMs = 0)
        val e = det.forceEnd().filterIsInstance<DetectorOut.TripEnded>().single()
        assertEquals(EndReason.TRACKING_INTERRUPTED, e.reason)
        assertEquals(length, e.distanceM, length * 0.02)
    }

    /** 60 náhodných jízd s různým šumem polohy (2–8 m), rychlostmi a vzorkováním. */
    private fun randomizedErrors(withSpeed: Boolean): List<Double> = (1L..60L).map { seed ->
        val r = java.util.Random(seed)
        val sim = Sim(seed = seed, noiseM = 2.0 + r.nextDouble() * 6.0)
        val legs = ArrayList<Sim.Leg>()
        var e = 0.0; var n = 0.0
        repeat(6 + r.nextInt(6)) {
            e += (r.nextDouble() - 0.3) * 3000; n += (r.nextDouble() - 0.3) * 3000
            legs += Sim.Leg(e, n, 8.0 + r.nextDouble() * 25.0)
        }
        val det = TripDetector()
        val t0 = at(2026, 11, 3, 8, 0)
        det.onMotion(t0)
        val (fixes, length) = sim.drive(t0, 0.0, 0.0, legs, stepMs = if (seed % 2 == 0L) 1000 else 2000)
        var all = fixes + sim.stand(fixes.last().time, e, n, 5 * 60_000)
        if (!withSpeed) all = all.map { it.copy(speed = Float.NaN) }
        val ended = run(det, all).filterIsInstance<DetectorOut.TripEnded>()
        assertEquals("jízda $seed", 1, ended.size)
        (ended[0].distanceM - length) / length
    }

    @Test
    fun manyRandomizedDrives_withGnssSpeed_within1_5Percent() {
        val errs = randomizedErrors(withSpeed = true)
        assertTrue("max. odchylka ${errs.maxOf { abs(it) } * 100} %", errs.all { abs(it) < 0.015 })
        assertTrue("systematická odchylka ${errs.average() * 100} %", abs(errs.average()) < 0.005)
    }

    @Test
    fun manyRandomizedDrives_positionOnly_within3_5Percent() {
        val errs = randomizedErrors(withSpeed = false)
        assertTrue("max. odchylka ${errs.maxOf { abs(it) } * 100} %", errs.all { abs(it) < 0.035 })
    }

    // ------------------------------------------------------------------ stání v koloně

    private fun ended(outs: List<DetectorOut>) = outs.filterIsInstance<DetectorOut.TripEnded>()

    @Test
    fun longTrafficJam_staysOneTrip() {
        val sim = Sim()
        val det = TripDetector()
        val t0 = at(2026, 11, 3, 8, 0)
        det.onMotion(t0)
        val (a, l1) = sim.drive(t0, 0.0, 0.0, listOf(Sim.Leg(0.0, 3000.0, 20.0)))
        // kolona: 25 minut stání (GPS běží jen první 4 minuty, pak se vypne)
        val jam = sim.stand(a.last().time, 0.0, 3000.0, 5 * 60_000)
        val outs = ArrayList<DetectorOut>()
        outs += run(det, a + jam, tailMs = 0)
        assertEquals(TripDetector.State.PAUSED, det.state)
        assertTrue(outs.contains(DetectorOut.StopGps))
        assertTrue(ended(outs).isEmpty())
        // ticky během stání jízdu neukončí
        var t = jam.last().time
        while (t < a.last().time + 25 * 60_000) { t += 60_000; outs += det.onTick(t) }
        assertTrue(ended(outs).isEmpty())
        // rozjezd ze stejného místa
        val resumeAt = a.last().time + 25 * 60_000
        outs += det.onMotion(resumeAt)
        val (b, l2) = sim.drive(resumeAt, 0.0, 3000.0, listOf(Sim.Leg(4000.0, 3000.0, 20.0)))
        outs += run(det, b + sim.stand(b.last().time, 4000.0, 3000.0, 5 * 60_000))
        assertEquals(1, outs.count { it is DetectorOut.TripStarted })
        assertEquals(1, outs.count { it == DetectorOut.TripResumed })
        val e = ended(outs).single()
        assertEquals(l1 + l2, e.distanceM, (l1 + l2) * 0.02)
        assertTrue("konec = příjezd, ne konec čekání", e.end.time <= b.last().time + 5_000)
    }

    @Test
    fun parkAndWalkAway_endsAtCar_withoutWalkingDistance() {
        val sim = Sim()
        val det = TripDetector()
        val t0 = at(2026, 11, 3, 8, 0)
        det.onMotion(t0)
        val (a, length) = sim.drive(t0, 0.0, 0.0, listOf(Sim.Leg(0.0, 3000.0, 15.0)))
        val stop = sim.stand(a.last().time, 0.0, 3000.0, 20_000)
        val (walk, _) = sim.drive(stop.last().time, 0.0, 3000.0, listOf(Sim.Leg(120.0, 3000.0, 1.4)))
        val office = sim.stand(walk.last().time, 120.0, 3000.0, 4 * 60_000)
        val outs = run(det, a + stop + walk + office, tailMs = 0)
        val e = ended(outs).single()
        assertEquals(length, e.distanceM, length * 0.02)
        assertTrue(e.end.time <= a.last().time + 5_000)
        assertEquals(TripDetector.State.IDLE, det.state)
    }

    @Test
    fun stopAtKnownPlace_endsAfterFourMinutes() {
        val sim = Sim()
        val det = TripDetector(knownPlace = { _, _ -> true })
        val t0 = at(2026, 11, 3, 8, 0)
        det.onMotion(t0)
        val (a, length) = sim.drive(t0, 0.0, 0.0, listOf(Sim.Leg(0.0, 3000.0, 15.0)))
        val outs = run(det, a + sim.stand(a.last().time, 0.0, 3000.0, 5 * 60_000), tailMs = 0)
        assertEquals(length, ended(outs).single().distanceM, length * 0.02)
    }

    @Test
    fun pausedWithoutMovement_endsAfterWindow_atArrival() {
        val sim = Sim()
        val det = TripDetector()
        val t0 = at(2026, 11, 3, 8, 0)
        det.onMotion(t0)
        val (a, _) = sim.drive(t0, 0.0, 0.0, listOf(Sim.Leg(0.0, 3000.0, 15.0)))
        val outs = run(det, a + sim.stand(a.last().time, 0.0, 3000.0, 5 * 60_000), tailMs = 0)
        assertTrue(outs.contains(DetectorOut.ScheduleTick(det.cfg.pauseWindowMs)))
        assertTrue(det.onTick(a.last().time + 20 * 60_000).isEmpty())
        val e = ended(det.onTick(a.last().time + 4 * 60_000 + det.cfg.pauseWindowMs + 1_000)).single()
        assertEquals(EndReason.STOPPED, e.reason)
        assertTrue(e.end.time <= a.last().time + 5_000)
    }

    @Test
    fun pausedThenWalking_doesNotResume() {
        val sim = Sim()
        val det = TripDetector()
        val t0 = at(2026, 11, 3, 8, 0)
        det.onMotion(t0)
        val (a, _) = sim.drive(t0, 0.0, 0.0, listOf(Sim.Leg(0.0, 3000.0, 15.0)))
        val outs = ArrayList(run(det, a + sim.stand(a.last().time, 0.0, 3000.0, 5 * 60_000), tailMs = 0))
        val m = a.last().time + 10 * 60_000
        outs += det.onMotion(m)
        val (walk, _) = sim.drive(m, 0.0, 3000.0, listOf(Sim.Leg(150.0, 3000.0, 1.3)))
        outs += run(det, walk, tailMs = 3 * 60_000L)
        assertEquals(TripDetector.State.PAUSED, det.state)
        assertTrue(outs.none { it == DetectorOut.TripResumed })
        outs += det.onTick(a.last().time + 40 * 60_000)
        assertEquals(1, ended(outs).size)
    }

    @Test
    fun pausedThenDrivingFromElsewhere_isNewTrip() {
        val sim = Sim()
        val det = TripDetector()
        val t0 = at(2026, 11, 3, 8, 0)
        det.onMotion(t0)
        val (a, l1) = sim.drive(t0, 0.0, 0.0, listOf(Sim.Leg(0.0, 3000.0, 15.0)))
        val outs = ArrayList(run(det, a + sim.stand(a.last().time, 0.0, 3000.0, 5 * 60_000), tailMs = 0))
        val m = a.last().time + 15 * 60_000
        outs += det.onMotion(m)
        val (b, _) = sim.drive(m, 5000.0, 3000.0, listOf(Sim.Leg(5000.0, 6000.0, 15.0)))
        outs += run(det, b + sim.stand(b.last().time, 5000.0, 6000.0, 5 * 60_000))
        assertEquals(2, outs.count { it is DetectorOut.TripStarted })
        val e = ended(outs)
        assertEquals(2, e.size)
        assertEquals(l1, e[0].distanceM, l1 * 0.02)
    }

    @Test
    fun stopAndGoCrawl_isCountedOnResume() {
        val sim = Sim()
        val det = TripDetector()
        val t0 = at(2026, 11, 3, 8, 0)
        det.onMotion(t0)
        val (a, l1) = sim.drive(t0, 0.0, 0.0, listOf(Sim.Leg(0.0, 2000.0, 15.0)))
        // popojíždění 1,5 m/s po 200 m, pak zase jízda
        val (crawl, l2) = sim.drive(a.last().time, 0.0, 2000.0, listOf(Sim.Leg(0.0, 2200.0, 1.5)))
        val (b, l3) = sim.drive(crawl.last().time, 0.0, 2200.0, listOf(Sim.Leg(0.0, 4200.0, 15.0)))
        val outs = run(det, a + crawl + b + sim.stand(b.last().time, 0.0, 4200.0, 5 * 60_000))
        val e = ended(outs).single()
        assertEquals(l1 + l2 + l3, e.distanceM, (l1 + l2 + l3) * 0.02)
    }
}
