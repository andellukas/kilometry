package cz.kilometry.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Pravidla pro práci na stavbách po celé republice (zaměstnanec často spí v autě u stavby). */
class ClassifierTest {
    private val sim = Sim(originLat = 49.8209, originLon = 18.2625) // Ostrava

    private fun place(id: Long, e: Double, n: Double, type: PlaceType = PlaceType.UNKNOWN, name: String? = null): Place {
        val (lat, lon) = sim.latLon(e, n)
        return Place(id, lat, lon, 1, name, type, type != PlaceType.UNKNOWN)
    }

    private val home = place(1, 0.0, 0.0, PlaceType.HOME)
    private val shopOstrava = place(2, 3_000.0, 1_000.0)
    private val siteA = place(3, -150_000.0, -20_000.0, PlaceType.WORK)        // stavba 150 km
    private val shopA = place(4, -148_000.0, -21_000.0)                         // krám 2 km od stavby
    private val sleepA = place(5, -149_000.0, -19_500.0)                        // parkoviště na spaní
    private val siteB = place(6, -80_000.0, -60_000.0, PlaceType.WORK)          // jiná stavba
    private val siteA2 = place(7, -152_000.0, -21_000.0, PlaceType.WORK)        // druhý vjezd téže stavby (2 km)
    private val newPlace = place(8, -250_000.0, -30_000.0)                      // nové vzdálené místo
    private val all = listOf(home, shopOstrava, siteA, shopA, sleepA, siteB, siteA2, newPlace)

    private fun c(a: Place, b: Place, labels: List<Label> = emptyList(), places: List<Place> = all) =
        Classifier().classify(a.lat, a.lon, b.lat, b.lon, a, b, places, labels)

    @Test fun homeToSite_isWork() = assertEquals(TripClass.WORK, c(home, siteA).tripClass)
    @Test fun siteToHome_isWork() = assertEquals(TripClass.WORK, c(siteA, home).tripClass)
    @Test fun siteToOtherSite_isWork() = assertEquals(TripClass.WORK, c(siteA, siteB).tripClass)
    @Test fun siteToShop_isPrivate() = assertEquals(TripClass.PRIVATE, c(siteA, shopA).tripClass)
    @Test fun shopToSleepingSpot_isPrivate() = assertEquals(TripClass.PRIVATE, c(shopA, sleepA).tripClass)
    @Test fun sleepingSpotToSite_inMorning_isPrivate() = assertEquals(TripClass.PRIVATE, c(sleepA, siteA).tripClass)
    @Test fun shoppingInOstrava_isPrivate() = assertEquals(TripClass.PRIVATE, c(home, shopOstrava).tripClass)
    @Test fun fromShopNearSiteHome_isWork() = assertEquals(TripClass.WORK, c(shopA, home).tripClass)
    @Test fun fromSleepingSpotToOtherSite_isWork() = assertEquals(TripClass.WORK, c(sleepA, siteB).tripClass)

    @Test
    fun twoEntrancesOfSameSite_areOneSite() {
        assertEquals(TripClass.PRIVATE, c(siteA, siteA2).tripClass)
    }

    @Test
    fun tripToNewFarPlace_waitsForWorkdayStay_withoutAsking() {
        val d = c(siteA, newPlace)
        assertEquals(TripClass.UNCLASSIFIED, d.tripClass)
        assertEquals(TripClass.WORK, d.suggestion)
        assertTrue(d.awaitingStay)
        // jakmile tam celý den pracuje, je to stavba a jízda je pracovní
        val asSite = newPlace.copy(type = PlaceType.WORK)
        assertEquals(TripClass.WORK, c(siteA, asSite, places = all - newPlace + asSite).tripClass)
    }

    @Test
    fun withoutAnyKnownPlaces_asks() {
        val x = place(20, 0.0, 0.0); val y = place(21, 50_000.0, 0.0)
        val d = Classifier().classify(x.lat, x.lon, y.lat, y.lon, x, y, listOf(x, y), emptyList())
        assertEquals(TripClass.UNCLASSIFIED, d.tripClass)
        assertFalse(d.awaitingStay)
    }

    @Test
    fun userAnswers_areLearnedForUnknownPlaces() {
        val x = place(20, 0.0, 0.0); val y = place(21, 50_000.0, 0.0)
        val one = listOf(Label(20, 21, TripClass.PRIVATE, 1))
        val d1 = Classifier().classify(x.lat, x.lon, y.lat, y.lon, x, y, listOf(x, y), one)
        assertEquals(TripClass.UNCLASSIFIED, d1.tripClass)
        assertEquals(TripClass.PRIVATE, d1.suggestion)
        val two = one + Label(21, 20, TripClass.PRIVATE, 2)
        assertEquals(TripClass.PRIVATE, Classifier().classify(x.lat, x.lon, y.lat, y.lon, x, y, listOf(x, y), two).tripClass)
    }

    @Test
    fun places_matchAndAbsorb() {
        val p = Place(7, 49.0, 16.0)
        assertNotNull(Places.match(listOf(p), 49.0009, 16.0))     // ~100 m
        assertNull(Places.match(listOf(p), 49.002, 16.0))          // ~222 m
        val a = Places.absorb(p, 49.001, 16.0)
        assertEquals(2, a.weight)
        assertEquals(49.0005, a.lat, 1e-9)
    }
}
