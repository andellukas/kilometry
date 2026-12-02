package cz.kilometry.core

/**
 * Úložiště dat. Na Androidu implementováno nad SQLite ([cz.kilometry.android.SqliteStore]),
 * v testech v paměti. Veškerá data zůstávají v telefonu.
 */
interface Store {
    fun <T> tx(block: () -> T): T

    // --- jízdy ---
    fun insertTrip(t: Trip): Long
    fun updateTrip(t: Trip)
    /** Smaže jízdu včetně jejích bodů a výpadků. */
    fun deleteTrip(id: Long)
    fun trip(id: Long): Trip?
    fun activeTrip(): Trip?
    fun lastFinishedTrip(): Trip?
    /** Dokončené jízdy se začátkem v intervalu [from, to), seřazené podle začátku. */
    fun tripsStartingBetween(from: Long, to: Long): List<Trip>
    /** Dokončené nezařazené jízdy začínající od [since]. */
    fun unclassifiedTrips(since: Long): List<Trip>
    /** Potvrzení uživatele (jízdy se zdrojem USER) od [since]. */
    fun labels(since: Long): List<Label>

    // --- body trasy (zůstávají jen v telefonu) ---
    fun appendPoint(tripId: Long, f: Fix, totalDistanceM: Double)
    fun lastPoint(tripId: Long): Fix?

    // --- výpadky ---
    fun insertGap(g: Gap): Long
    fun updateGap(g: Gap)
    fun openGap(kind: GapKind): Gap?
    fun gapsForTrip(tripId: Long): List<Gap>
    fun gapsOverlapping(from: Long, to: Long): List<Gap>

    // --- místa ---
    fun places(): List<Place>
    fun insertPlace(p: Place): Long
    fun updatePlace(p: Place)

    // --- reporty ---
    fun report(month: String): ReportRecord?
    fun reports(): List<ReportRecord>
    /** Vloží report, pokud pro daný měsíc ještě neexistuje. Vrací false, pokud již existuje. */
    fun insertReport(r: ReportRecord): Boolean
    fun updateReport(r: ReportRecord)

    // --- jednoduché hodnoty (nastavení, stav) ---
    fun get(key: String): String?
    fun put(key: String, value: String?)
}

object Keys {
    const val ALIVE_AT = "alive_at"
    const val FIRST_MONTH = "first_month"
    const val INSTALL_ID = "install_id"
    const val COMMUTE_IS_WORK = "commute_is_work"
    const val EMPLOYEE = "employee"
    const val VEHICLE = "vehicle"
    const val SMTP_HOST = "smtp_host"
    const val SMTP_PORT = "smtp_port"
    const val SMTP_SECURITY = "smtp_security"
    const val SMTP_USER = "smtp_user"
    const val SMTP_PASSWORD_ENC = "smtp_password_enc"
    const val MAIL_FROM = "mail_from"
    const val MAIL_TO = "mail_to"
    const val BCC_SELF = "bcc_self"
}
