package cz.kilometry.core

/**
 * @param awaitingStay jízda končí na novém vzdáleném místě – nejspíš nová stavba. Na zařazení se čeká,
 *   až bude jasné, zda tam zaměstnanec pracuje (celodenní pobyt). Do té doby se uživatele neptáme.
 */
data class Decision(
    val tripClass: TripClass,
    val source: ClassSource,
    val suggestion: TripClass,
    val awaitingStay: Boolean = false,
)

/** Potvrzení uživatele – jediný zdroj učení (automatická zařazení se do učení nezapočítávají). */
data class Label(val startPlaceId: Long?, val endPlaceId: Long?, val tripClass: TripClass, val time: Long)

/**
 * Rozhodování pracovní / soukromá jízda podle firemních pravidel pro práci na stavbách:
 *
 * - Opěrná místa jsou DOMOV a STAVBY (místa, kde zaměstnanec v pracovní den pracuje – viz [PlaceInference]).
 *   Stavby bližší než [siteGroupM] se berou jako jedna stavba (parkoviště na spaní, různé vjezdy).
 * - Okolí opěrného místa = do [localRadiusM]. Jízdy v okolí jednoho místa (krám, oběd, spaní v autě u stavby,
 *   nákupy doma) jsou SOUKROMÉ.
 * - Jízdy mezi okolím dvou různých opěrných míst (domov ↔ stavba, stavba ↔ jiná stavba) jsou PRACOVNÍ.
 * - Jízda na nové vzdálené místo čeká, zda se z něj stane stavba ([Decision.awaitingStay]).
 * - Ostatní (cíl mimo známá místa): naučené z dřívějších odpovědí, jinak se zeptá.
 */
class Classifier(
    private val localRadiusM: Double = 15_000.0,
    private val siteGroupM: Double = 5_000.0,
) {

    fun classify(
        startLat: Double, startLon: Double,
        endLat: Double, endLon: Double,
        startPlace: Place?,
        endPlace: Place?,
        places: List<Place>,
        labels: List<Label>,
    ): Decision {
        val anchors = places.filter { it.type == PlaceType.HOME || it.type == PlaceType.WORK }
        val group = groups(anchors)
        fun anchorGroup(p: Place?): Long? = p?.let { group[it.id] }
        fun areaOf(lat: Double, lon: Double): Long? = anchors
            .map { it to Geo.distance(it.lat, it.lon, lat, lon) }
            .filter { it.second <= localRadiusM }
            .minByOrNull { it.second }
            ?.let { group[it.first.id] }

        // 1) přímo mezi dvěma opěrnými místy (domov → stavba, stavba → jiná stavba)
        val ga = anchorGroup(startPlace)
        val gb = anchorGroup(endPlace)
        if (ga != null && gb != null && ga != gb) return Decision(TripClass.WORK, ClassSource.RULE, TripClass.WORK)

        // 2) podle okolí
        val a = ga ?: areaOf(startLat, startLon)
        val b = gb ?: areaOf(endLat, endLon)
        if (a != null && b != null) {
            return if (a == b) Decision(TripClass.PRIVATE, ClassSource.RULE, TripClass.PRIVATE)
            else Decision(TripClass.WORK, ClassSource.RULE, TripClass.WORK)
        }

        // 3) naučené z odpovědí uživatele
        learned(startPlace, endPlace, labels)?.let { return it }

        // 4) cíl je nové vzdálené místo – možná nová stavba, počkáme na celodenní pobyt; jinak návrh
        val weak = weakSuggestion(startPlace, endPlace, labels)
        if (a != null && b == null) return Decision(TripClass.UNCLASSIFIED, ClassSource.NONE, weak ?: TripClass.WORK, awaitingStay = true)
        if (a == null && b != null) return Decision(TripClass.UNCLASSIFIED, ClassSource.NONE, weak ?: TripClass.WORK)
        return Decision(TripClass.UNCLASSIFIED, ClassSource.NONE, weak ?: TripClass.UNCLASSIFIED, awaitingStay = anchors.isNotEmpty())
    }

    /** Návrh z jediné dřívější odpovědi (pro jedno klepnutí), když na automatické zařazení není dost jistoty. */
    private fun weakSuggestion(startPlace: Place?, endPlace: Place?, labels: List<Label>): TripClass? {
        val s = startPlace?.id
        val e = endPlace?.id
        val pair = labels.filter { (it.startPlaceId == s && it.endPlaceId == e) || (it.startPlaceId == e && it.endPlaceId == s) }
        vote(pair)?.let { return it.first }
        if (e == null) return null
        return vote(labels.filter { it.startPlaceId == e || it.endPlaceId == e })?.first
    }

    /** Domov = skupina 0; stavby blízko sebe tvoří jednu skupinu (id nejstarší stavby). */
    private fun groups(anchors: List<Place>): Map<Long, Long> {
        val out = HashMap<Long, Long>()
        anchors.filter { it.type == PlaceType.HOME }.forEach { out[it.id] = 0L }
        val sites = anchors.filter { it.type == PlaceType.WORK }.sortedBy { it.id }
        for (s in sites) {
            val near = sites.firstOrNull { o -> o.id in out && Geo.distance(o.lat, o.lon, s.lat, s.lon) <= siteGroupM }
            out[s.id] = near?.let { out[it.id] } ?: s.id
        }
        return out
    }

    private fun learned(startPlace: Place?, endPlace: Place?, labels: List<Label>): Decision? {
        val s = startPlace?.id
        val e = endPlace?.id
        val pair = labels.filter { (it.startPlaceId == s && it.endPlaceId == e) || (it.startPlaceId == e && it.endPlaceId == s) }
            .sortedBy { it.time }
        val pv = vote(pair)
        if (pair.size >= 2 && pv != null && pv.second >= 0.8 && pair.last().tripClass == pv.first) {
            return Decision(pv.first, ClassSource.LEARNED, pv.first)
        }
        val dest = listOfNotNull(endPlace).mapNotNull { p ->
            val l = labels.filter { it.startPlaceId == p.id || it.endPlaceId == p.id }
            val v = vote(l)
            if (l.size >= 3 && v != null && v.second >= 0.9) v.first else null
        }
        if (dest.size == 1) return Decision(dest[0], ClassSource.LEARNED, dest[0])
        return null
    }

    private fun vote(labels: List<Label>): Pair<TripClass, Double>? {
        val relevant = labels.filter { it.tripClass != TripClass.UNCLASSIFIED }
        if (relevant.isEmpty()) return null
        val work = relevant.count { it.tripClass == TripClass.WORK }
        val priv = relevant.size - work
        if (work == priv) return null
        return if (work > priv) TripClass.WORK to work.toDouble() / relevant.size
        else TripClass.PRIVATE to priv.toDouble() / relevant.size
    }
}
