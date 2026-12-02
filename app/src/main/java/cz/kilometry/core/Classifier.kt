package cz.kilometry.core

data class Decision(val tripClass: TripClass, val source: ClassSource, val suggestion: TripClass)

/** Potvrzení uživatele – jediný zdroj učení (automatická zařazení se do učení nezapočítávají). */
data class Label(val startPlaceId: Long?, val endPlaceId: Long?, val tripClass: TripClass, val time: Long)

/**
 * Rozhodování pracovní / soukromá jízda. Automaticky zařazuje jen při dostatečné jistotě,
 * jinak jízdu ponechá nezařazenou a nabídne návrh, který lze potvrdit jedním klepnutím.
 *
 * Pořadí pravidel:
 * 1. Naučená trasa – stejná dvojice míst (bez ohledu na směr) potvrzena ≥ 2× a ≥ 80 % shodně,
 *    poslední potvrzení souhlasí.
 * 2. Typy míst – domov ↔ pracoviště podle nastavení (výchozí: soukromá cesta do zaměstnání),
 *    pracoviště ↔ jiné pracoviště a cesty z/do potvrzeného ubytování: pracovní.
 * 3. Naučené místo – jiné než domov, s ≥ 3 potvrzeními a ≥ 90 % shodně (např. zákazník, obchod).
 * 4. Jinak nezařazeno s návrhem.
 */
class Classifier(private val commuteIsWork: Boolean = false) {

    fun classify(
        startPlace: Place?,
        endPlace: Place?,
        labels: List<Label>,
    ): Decision {
        val s = startPlace?.id
        val e = endPlace?.id

        // 1) naučená dvojice míst
        val pair = labels.filter { samePair(it, s, e) }.sortedBy { it.time }
        val pairVote = vote(pair)
        if (pair.size >= 2 && pairVote != null && pairVote.second >= 0.8 && pair.last().tripClass == pairVote.first) {
            return Decision(pairVote.first, ClassSource.LEARNED, pairVote.first)
        }

        // 2) pravidla podle typů míst
        val ts = strongType(startPlace)
        val te = strongType(endPlace)
        val rule = typeRule(ts, te, s, e)
        if (rule != null) return Decision(rule, ClassSource.RULE, rule)

        // 3) naučené místo (kromě domova)
        val placeVotes = listOfNotNull(startPlace, endPlace)
            .distinctBy { it.id }
            .filter { effectiveType(it) != PlaceType.HOME }
            .mapNotNull { p ->
                val l = labels.filter { it.startPlaceId == p.id || it.endPlaceId == p.id }
                val v = vote(l)
                if (l.size >= 3 && v != null && v.second >= 0.9) v.first else null
            }.distinct()
        if (placeVotes.size == 1) return Decision(placeVotes[0], ClassSource.LEARNED, placeVotes[0])

        // 4) návrh
        val suggestion = pairVote?.first
            ?: weakPlaceSuggestion(startPlace, endPlace, labels)
            ?: typeHint(startPlace, endPlace)
            ?: TripClass.UNCLASSIFIED
        return Decision(TripClass.UNCLASSIFIED, ClassSource.NONE, suggestion)
    }

    private fun samePair(l: Label, s: Long?, e: Long?): Boolean =
        (l.startPlaceId == s && l.endPlaceId == e) || (l.startPlaceId == e && l.endPlaceId == s)

    /** Vrátí převažující třídu a její podíl. */
    private fun vote(labels: List<Label>): Pair<TripClass, Double>? {
        val relevant = labels.filter { it.tripClass != TripClass.UNCLASSIFIED }
        if (relevant.isEmpty()) return null
        val work = relevant.count { it.tripClass == TripClass.WORK }
        val priv = relevant.size - work
        if (work == priv) return null
        return if (work > priv) TripClass.WORK to work.toDouble() / relevant.size
        else TripClass.PRIVATE to priv.toDouble() / relevant.size
    }

    private fun effectiveType(p: Place?): PlaceType = p?.type ?: PlaceType.UNKNOWN

    /** Typ, na který se smí spolehnout pravidlo: potvrzený, nebo odvozený domov / pracoviště. */
    private fun strongType(p: Place?): PlaceType {
        if (p == null) return PlaceType.UNKNOWN
        if (p.typeConfirmed) return p.type
        return if (p.type == PlaceType.HOME || p.type == PlaceType.WORK) p.type else PlaceType.UNKNOWN
    }

    private fun typeRule(a: PlaceType, b: PlaceType, aId: Long?, bId: Long?): TripClass? {
        val set = setOf(a, b)
        return when {
            set == setOf(PlaceType.HOME, PlaceType.WORK) ->
                if (commuteIsWork) TripClass.WORK else TripClass.PRIVATE
            a == PlaceType.WORK && b == PlaceType.WORK && aId != bId -> TripClass.WORK
            PlaceType.ACCOMMODATION in set &&
                (set - PlaceType.ACCOMMODATION).all { it == PlaceType.WORK } -> TripClass.WORK
            else -> null
        }
    }

    private fun weakPlaceSuggestion(a: Place?, b: Place?, labels: List<Label>): TripClass? {
        val ids = listOfNotNull(a, b).filter { effectiveType(it) != PlaceType.HOME }.map { it.id }.toSet()
        if (ids.isEmpty()) return null
        return vote(labels.filter { it.startPlaceId in ids || it.endPlaceId in ids })?.first
    }

    private fun typeHint(a: Place?, b: Place?): TripClass? {
        val types = setOf(effectiveType(a), effectiveType(b))
        return when {
            PlaceType.WORK in types || PlaceType.ACCOMMODATION in types -> TripClass.WORK
            else -> null
        }
    }
}
