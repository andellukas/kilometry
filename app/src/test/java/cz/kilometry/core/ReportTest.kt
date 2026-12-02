package cz.kilometry.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.YearMonth

class ReportTest {
    private val home = Place(1, 49.11111, 16.11111, name = null, type = PlaceType.HOME)
    private val office = Place(2, 49.2, 16.2, name = "Centrála Brno", type = PlaceType.WORK)
    private val customer = Place(3, 49.33333, 16.44444)
    private val secretLover = Place(4, 50.0, 14.0, name = "Tajné místo")

    private fun trip(id: Long, start: Long, mins: Int, km: Double, c: TripClass, a: Place, b: Place, reason: EndReason = EndReason.STOPPED) =
        Trip(id, start, start + mins * 60_000L, a.lat, a.lon, b.lat, b.lon, a.id, b.id, km * 1000, c, endReason = reason)

    private fun input(trips: List<Trip>, gaps: Map<Long, List<Gap>> = emptyMap(), outages: List<Gap> = emptyList()) = ReportInput(
        YearMonth.of(2026, 11), PRAGUE, "Jan Novák", "1AB 2345", trips, gaps, outages,
        listOf(home, office, customer, secretLover).associateBy { it.id }, at(2026, 12, 1, 7, 0),
    )

    @Test
    fun containsWorkTrips_totals_andProtectsPrivacy() {
        val trips = listOf(
            trip(10, at(2026, 11, 3, 7, 42), 49, 45.24, TripClass.WORK, home, customer),
            trip(11, at(2026, 11, 3, 14, 5), 30, 20.04, TripClass.WORK, customer, office),
            trip(12, at(2026, 11, 4, 18, 0), 25, 33.3, TripClass.PRIVATE, office, secretLover),
            trip(13, at(2026, 11, 5, 17, 2), 18, 12.1, TripClass.UNCLASSIFIED, customer, secretLover),
        )
        val r = ReportBuilder.build(input(trips))
        assertEquals("Pracovní kilometry – listopad 2026 – Jan Novák", r.subject)
        assertEquals(2, r.workCount)
        assertEquals(65280.0, r.workMeters, 0.01)
        assertTrue(r.text.contains("CELKEM PRACOVNÍCH KILOMETRŮ: 65,3 km (2 jízd)"))
        assertTrue(r.text.contains("3. 11. 7:42–8:31  Bydliště → Místo (49.33333, 16.44444)  45,2 km"))
        assertTrue(r.text.contains("Centrála Brno"))
        // bydliště bez souřadnic
        assertFalse(r.text.contains("49.11111"))
        // soukromá jízda ani její cíl ani délka se neobjeví nikde
        for (s in listOf(r.text, r.html, r.csv)) {
            assertFalse(s.contains("Tajné místo"))
            assertFalse(s.contains("33,3"))
            assertFalse(s.contains("18:00"))
            assertFalse(s.contains("50.00000"))
        }
        // nezařazená jízda: jen datum, čas, km
        assertTrue(r.text.contains("5. 11. 17:02–17:20  12,1 km"))
        assertEquals(1, r.unclassifiedCount)
        // HTML je escapované a obsahuje součet
        assertTrue(r.html.contains("<b>65,3 km</b>"))
        // CSV pro český Excel
        val lines = r.csv.removePrefix("﻿").trim().split("\r\n")
        assertEquals("typ;datum;odjezd;prijezd;odkud;kam;km;poznamka", lines[0])
        assertEquals("pracovní;3. 11. 2026;7:42;8:31;Bydliště;Místo (49.33333, 16.44444);45,2;", lines[1])
        assertEquals("nezařazená;5. 11. 2026;17:02;17:20;;;12,1;", lines[3])
        assertEquals(4, lines.size)
    }

    @Test
    fun totals_areComputedFromExactValues() {
        // 3 × 0,04 km: řádky ukazují 0,0, ale celkem 0,1 (ne 0,0)
        val trips = (1..3).map { trip(it.toLong(), at(2026, 11, it, 8, 0), 5, 0.04, TripClass.WORK, office, customer) }
        val r = ReportBuilder.build(input(trips))
        assertTrue(r.text.contains("CELKEM PRACOVNÍCH KILOMETRŮ: 0,1 km"))
    }

    @Test
    fun gapsAndOutages_areTransparent() {
        val t = trip(20, at(2026, 11, 10, 8, 0), 60, 80.0, TripClass.WORK, office, customer)
        val gaps = mapOf(20L to listOf(Gap(1, GapKind.IN_TRIP, 20, at(2026, 11, 10, 8, 20), at(2026, 11, 10, 8, 22), straightM = 1400.0)))
        val outages = listOf(
            Gap(2, GapKind.TRACKING_OFF, null, at(2026, 11, 14, 22, 10), at(2026, 11, 15, 6, 5)),
            Gap(3, GapKind.GPS_OFF, null, at(2026, 11, 16, 9, 0), at(2026, 11, 16, 9, 3)), // krátký – neuvádí se
            Gap(4, GapKind.TRACKING_OFF, null, at(2026, 11, 20, 7, 0), at(2026, 11, 20, 12, 0), startUncertain = true),
        )
        val r = ReportBuilder.build(input(listOf(t), gaps, outages))
        assertTrue(r.text, r.text.contains("výpadek GPS 2 min (přímá vzdálenost 1,4 km nezapočtena)"))
        assertTrue(r.text.contains("Sledování neběželo: 14. 11. 2026 22:10 – 15. 11. 2026 6:05"))
        assertFalse(r.text.contains("16. 11. 2026 9:00"))
        assertTrue(r.text.contains("přesný začátek nelze zjistit"))
        assertTrue(r.csv.contains("výpadek GPS 2 min"))
        // vzdálenost jízdy se výpadkem nemění
        assertTrue(r.text.contains("80,0 km"))
    }

    @Test
    fun emptyMonth_stillProducesReport() {
        val r = ReportBuilder.build(input(emptyList()))
        assertTrue(r.text.contains("Žádné pracovní jízdy."))
        assertTrue(r.text.contains("CELKEM PRACOVNÍCH KILOMETRŮ: 0,0 km (0 jízd)"))
    }

    @Test
    fun htmlEscaping() {
        val evil = office.copy(name = "<script>alert(1)</script> & spol.")
        val t = trip(1, at(2026, 11, 3, 8, 0), 10, 5.0, TripClass.WORK, evil, customer)
        val r = ReportBuilder.build(input(listOf(t)).copy(places = mapOf(2L to evil, 3L to customer)))
        assertFalse(r.html.contains("<script>"))
        assertTrue(r.html.contains("&lt;script&gt;alert(1)&lt;/script&gt; &amp; spol."))
    }

    @Test
    fun formatting() {
        assertEquals("1 234,5", Format.km(1_234_549.0))
        assertEquals("0,0", Format.km(49.0))
        assertEquals("12 345 678,9", Format.km(12_345_678_900.0))
        assertEquals("prosinec 2026", Format.monthName(YearMonth.of(2026, 12)))
        assertEquals("1 h 5 min", Format.duration(65 * 60_000L))
        assertEquals(184_332.5, Geo.distance(50.0755, 14.4378, 49.1951, 16.6068), 0.5)
        assertEquals(111_195.08, Geo.distance(0.0, 0.0, 0.0, 1.0), 0.05)
    }
}
