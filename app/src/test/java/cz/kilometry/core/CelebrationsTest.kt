package cz.kilometry.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class CelebrationsTest {
    private val honza = "Jan Wáclav"
    private val narozeniny = LocalDate.of(1981, 3, 2)

    @Test fun bezny_den_pozdrav_s_dodavkou() {
        val g = Celebrations.greeting(honza, LocalDate.of(2026, 12, 3), narozeniny)
        assertEquals("Zdar, Honzo 🚐", g)
    }

    @Test fun svatek_24_cervna() {
        assertTrue(Celebrations.isNameDay(honza, LocalDate.of(2026, 6, 24)))
        assertEquals("Všechno nejlepší, Honzo 🎂", Celebrations.greeting(honza, LocalDate.of(2026, 6, 24), narozeniny))
        assertEquals(Celebrations.Wish.Kind.NAMEDAY, Celebrations.wish(honza, LocalDate.of(2026, 6, 24), narozeniny)!!.kind)
    }

    @Test fun narozeniny_s_vekem() {
        val today = LocalDate.of(2027, 3, 2)
        assertEquals(46, Celebrations.age(narozeniny, today))
        assertEquals("Všechno nejlepší k 46. narozeninám, Honzo 🎉", Celebrations.greeting(honza, today, narozeniny))
        val w = Celebrations.wish(honza, today, narozeniny)!!
        assertEquals(Celebrations.Wish.Kind.BIRTHDAY, w.kind)
        assertTrue(w.title.contains("46. narozeninám"))
    }

    @Test fun jiny_den_zadne_prani() {
        assertNull(Celebrations.wish(honza, LocalDate.of(2026, 7, 1), narozeniny))
    }

    @Test fun vse_na_jeden_radek() {
        // žádný pozdrav neobsahuje zalomení řádku
        for (d in listOf(LocalDate.of(2026,12,3), LocalDate.of(2026,6,24), LocalDate.of(2027,3,2)))
            assertTrue(!Celebrations.greeting(honza, d, narozeniny).contains("\n"))
    }
}
