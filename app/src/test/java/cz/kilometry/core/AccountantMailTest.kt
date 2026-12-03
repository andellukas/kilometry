package cz.kilometry.core

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.LocalTime
import java.time.YearMonth
import java.time.ZoneId

class AccountantMailTest {
    private val z: ZoneId = ZoneId.of("Europe/Prague")
    private fun at(d: Int, h: Int) = LocalDate.of(2026, 11, d).atTime(LocalTime.of(h, 0)).atZone(z).toInstant().toEpochMilli()

    private val places = mapOf(
        1L to Place(1, 49.2, 17.0, 10, null, PlaceType.HOME, true),
        2L to Place(2, 49.1, 16.8, 5, "Hala Brno", PlaceType.WORK, true),
        3L to Place(3, 49.0, 16.6, 3, "Sklad Olomouc", PlaceType.WORK, true),
    )
    private fun trip(d: Int, h: Int, start: Long, end: Long, km: Double) =
        Trip(0, at(d, h), at(d, h) + 1_800_000, 49.0, 16.0, 49.1, 16.1, start, end, km * 1000,
            TripClass.WORK, ClassSource.USER, TripClass.WORK)

    @Test fun nazvy_akci_v_textu_i_html() {
        val trips = listOf(trip(3, 7, 1, 2, 40.0), trip(3, 15, 2, 1, 40.0), trip(4, 7, 1, 3, 55.0))
        val c = AccountantMail.build(YearMonth.of(2026, 11), z, "Jan Wáclav", "Lukáš Anděl", trips, places)
        // den 3: akce Hala Brno; den 4: Sklad Olomouc
        assertTrue(c.text.contains("Hala Brno"))
        assertTrue(c.text.contains("Sklad Olomouc"))
        assertTrue(c.html.contains("Hala Brno"))
        // domov se jako akce neuvádí
        assertFalse(c.text.contains("Bydliště"))
    }

    @Test fun den_bez_pojmenovane_akce_nespadne() {
        val trips = listOf(trip(5, 7, 1, 1, 12.0))  // jen domov<->domov, bez názvu
        val c = AccountantMail.build(YearMonth.of(2026, 11), z, "Jan", "Lukáš", trips, emptyMap())
        assertTrue(c.text.contains("12,0 km"))
    }
}
