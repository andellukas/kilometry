package cz.kilometry.core

/** Zařazení jízdy. */
enum class TripClass { WORK, PRIVATE, UNCLASSIFIED }

/** Odkud zařazení pochází. Pouze USER se používá jako zdroj učení. */
enum class ClassSource { NONE, RULE, LEARNED, USER }

enum class PlaceType { UNKNOWN, HOME, WORK, ACCOMMODATION, OTHER }

/**
 * Druhy výpadků měření. Žádný výpadek se nikdy nepřičítá ke vzdálenosti.
 * IN_TRIP – během jízdy chyběl GPS signál déle, než je povolená mezera.
 * BETWEEN_TRIPS – nová jízda začala daleko od konce předchozí (pohyb, který nebyl změřen).
 * TRACKING_OFF – sledování neběželo (vypnutý telefon, ukončená aplikace, chybějící oprávnění).
 * GPS_OFF – uživatel vypnul polohové služby.
 */
enum class GapKind { IN_TRIP, BETWEEN_TRIPS, TRACKING_OFF, GPS_OFF }

enum class EndReason { STOPPED, SIGNAL_LOST, TRACKING_INTERRUPTED }

/** Jedna poloha z GPS. speed je v m/s, Float.NaN pokud není k dispozici. */
data class Fix(
    val time: Long,
    val lat: Double,
    val lon: Double,
    val accuracy: Float,
    val speed: Float = Float.NaN,
) {
    val hasSpeed: Boolean get() = !speed.isNaN()
}

data class Trip(
    val id: Long,
    val startTime: Long,
    val endTime: Long,
    val startLat: Double,
    val startLon: Double,
    val endLat: Double,
    val endLon: Double,
    val startPlaceId: Long? = null,
    val endPlaceId: Long? = null,
    val distanceM: Double = 0.0,
    val tripClass: TripClass = TripClass.UNCLASSIFIED,
    val classSource: ClassSource = ClassSource.NONE,
    val suggestion: TripClass = TripClass.UNCLASSIFIED,
    val endReason: EndReason = EndReason.STOPPED,
    val gapCount: Int = 0,
    val gapMs: Long = 0,
    val gapStraightM: Double = 0.0,
    val active: Boolean = false,
)

data class Gap(
    val id: Long = 0,
    val kind: GapKind,
    val tripId: Long? = null,
    val startTime: Long,
    /** null = výpadek stále trvá */
    val endTime: Long? = null,
    val fromLat: Double? = null,
    val fromLon: Double? = null,
    val toLat: Double? = null,
    val toLon: Double? = null,
    /** Přímá vzdálenost mezi body před a po výpadku – pouze informativní, nikdy se nezapočítává. */
    val straightM: Double? = null,
    /** true = přesný začátek výpadku není znám (uveden nejpozdější okamžik, kdy sledování prokazatelně běželo). */
    val startUncertain: Boolean = false,
)

data class Place(
    val id: Long,
    val lat: Double,
    val lon: Double,
    val weight: Int = 1,
    val name: String? = null,
    val type: PlaceType = PlaceType.UNKNOWN,
    val typeConfirmed: Boolean = false,
)

enum class ReportStatus { QUEUED, SENDING, SENT }

data class ReportRecord(
    /** Měsíc ve formátu YYYY-MM – jedinečný klíč, zaručuje maximálně jeden report za měsíc. */
    val month: String,
    val status: ReportStatus,
    val subject: String,
    val text: String,
    val html: String,
    val csv: String,
    val messageId: String,
    val createdAt: Long,
    val attempts: Int = 0,
    val nextAttemptAt: Long = 0,
    val lastError: String? = null,
    val lastErrorPermanent: Boolean = false,
    val claimedAt: Long = 0,
    val sentAt: Long = 0,
)
