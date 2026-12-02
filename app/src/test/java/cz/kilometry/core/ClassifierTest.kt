package cz.kilometry.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class ClassifierTest {
    private val home = Place(1, 49.0, 16.0, type = PlaceType.HOME)
    private val office = Place(2, 49.1, 16.1, type = PlaceType.WORK)
    private val office2 = Place(3, 49.2, 16.2, type = PlaceType.WORK, typeConfirmed = true)
    private val customer = Place(4, 49.3, 16.3)
    private val shop = Place(5, 49.4, 16.4)
    private val hotel = Place(6, 49.5, 16.5, type = PlaceType.ACCOMMODATION)
    private val hotelConfirmed = hotel.copy(typeConfirmed = true)

    private fun l(a: Place, b: Place, c: TripClass, t: Long = 0) = Label(a.id, b.id, c, t)

    @Test
    fun unknownTrip_isUnclassified() {
        val d = Classifier().classify(home, customer, emptyList())
        assertEquals(TripClass.UNCLASSIFIED, d.tripClass)
        assertEquals(TripClass.UNCLASSIFIED, d.suggestion)
    }

    @Test
    fun commute_followsSetting() {
        assertEquals(TripClass.PRIVATE, Classifier(commuteIsWork = false).classify(home, office, emptyList()).tripClass)
        assertEquals(TripClass.WORK, Classifier(commuteIsWork = true).classify(office, home, emptyList()).tripClass)
        assertEquals(ClassSource.RULE, Classifier().classify(home, office, emptyList()).source)
    }

    @Test
    fun betweenWorkplaces_isWork() {
        assertEquals(TripClass.WORK, Classifier().classify(office, office2, emptyList()).tripClass)
    }

    @Test
    fun accommodation_onlyWhenConfirmed() {
        assertEquals(TripClass.UNCLASSIFIED, Classifier().classify(hotel, office, emptyList()).tripClass)
        assertEquals(TripClass.WORK, Classifier().classify(hotel, office, emptyList()).suggestion)
        assertEquals(TripClass.WORK, Classifier().classify(hotelConfirmed, office, emptyList()).tripClass)
    }

    @Test
    fun learnsRoute_afterTwoConsistentConfirmations_inEitherDirection() {
        val one = listOf(l(home, customer, TripClass.WORK, 1))
        val d1 = Classifier().classify(home, customer, one)
        assertEquals(TripClass.UNCLASSIFIED, d1.tripClass)
        assertEquals("návrh pro jedno klepnutí", TripClass.WORK, d1.suggestion)
        val two = one + l(customer, home, TripClass.WORK, 2)
        val d2 = Classifier().classify(home, customer, two)
        assertEquals(TripClass.WORK, d2.tripClass)
        assertEquals(ClassSource.LEARNED, d2.source)
    }

    @Test
    fun contradictingHistory_staysUnclassified() {
        val labels = listOf(l(home, shop, TripClass.PRIVATE, 1), l(home, shop, TripClass.WORK, 2))
        assertEquals(TripClass.UNCLASSIFIED, Classifier().classify(home, shop, labels).tripClass)
    }

    @Test
    fun latestConfirmationMustAgree() {
        val labels = listOf(
            l(home, shop, TripClass.PRIVATE, 1), l(home, shop, TripClass.PRIVATE, 2),
            l(home, shop, TripClass.PRIVATE, 3), l(home, shop, TripClass.PRIVATE, 4),
            l(home, shop, TripClass.PRIVATE, 5), l(home, shop, TripClass.WORK, 6),
        )
        assertEquals(TripClass.UNCLASSIFIED, Classifier().classify(home, shop, labels).tripClass)
    }

    @Test
    fun learnedRoute_overridesTypeRule() {
        val labels = listOf(l(home, office, TripClass.WORK, 1), l(office, home, TripClass.WORK, 2))
        assertEquals(TripClass.WORK, Classifier(commuteIsWork = false).classify(home, office, labels).tripClass)
    }

    @Test
    fun learnsDestination_fromDifferentStartPoints() {
        val labels = listOf(
            l(office, customer, TripClass.WORK, 1), l(hotel, customer, TripClass.WORK, 2),
            l(customer, office2, TripClass.WORK, 3),
        )
        val d = Classifier().classify(home, customer, labels)
        assertEquals(TripClass.WORK, d.tripClass)
        assertEquals(ClassSource.LEARNED, d.source)
    }

    @Test
    fun homeIsNeverUsedAsDestinationEvidence() {
        // domov je ve všech jízdách – nesmí „přenášet“ zařazení
        val labels = listOf(
            l(home, customer, TripClass.WORK, 1), l(home, office2, TripClass.WORK, 2), l(home, hotel, TripClass.WORK, 3),
        )
        assertEquals(TripClass.UNCLASSIFIED, Classifier().classify(home, shop, labels).tripClass)
    }

    @Test
    fun conflictingDestinations_stayUnclassified() {
        val labels = listOf(
            l(office, customer, TripClass.WORK, 1), l(office2, customer, TripClass.WORK, 2), l(hotel, customer, TripClass.WORK, 3),
            l(home, shop, TripClass.PRIVATE, 4), l(office, shop, TripClass.PRIVATE, 5), l(hotel, shop, TripClass.PRIVATE, 6),
        )
        val d = Classifier().classify(customer, shop, labels)
        assertEquals(TripClass.UNCLASSIFIED, d.tripClass)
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
