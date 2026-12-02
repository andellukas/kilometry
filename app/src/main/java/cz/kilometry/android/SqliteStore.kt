package cz.kilometry.android

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import cz.kilometry.core.ClassSource
import cz.kilometry.core.EndReason
import cz.kilometry.core.Fix
import cz.kilometry.core.Gap
import cz.kilometry.core.GapKind
import cz.kilometry.core.Label
import cz.kilometry.core.Place
import cz.kilometry.core.PlaceType
import cz.kilometry.core.ReportRecord
import cz.kilometry.core.ReportStatus
import cz.kilometry.core.Store
import cz.kilometry.core.Trip
import cz.kilometry.core.TripClass

/** Lokální databáze SQLite (bez externích knihoven). Data nikdy neopouštějí telefon kromě odeslaného reportu. */
class SqliteStore(context: Context) : SQLiteOpenHelper(context, "kilometry.db", null, 1), Store {

    init {
        setWriteAheadLoggingEnabled(true)
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """CREATE TABLE trips(
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                start_t INTEGER NOT NULL, end_t INTEGER NOT NULL,
                start_lat REAL NOT NULL, start_lon REAL NOT NULL, end_lat REAL NOT NULL, end_lon REAL NOT NULL,
                start_place INTEGER, end_place INTEGER,
                distance_m REAL NOT NULL DEFAULT 0,
                class TEXT NOT NULL, source TEXT NOT NULL, suggestion TEXT NOT NULL,
                end_reason TEXT NOT NULL,
                gap_count INTEGER NOT NULL DEFAULT 0, gap_ms INTEGER NOT NULL DEFAULT 0, gap_straight_m REAL NOT NULL DEFAULT 0,
                active INTEGER NOT NULL DEFAULT 0)"""
        )
        db.execSQL("CREATE INDEX trips_start ON trips(start_t)")
        db.execSQL("CREATE TABLE points(trip_id INTEGER NOT NULL, t INTEGER NOT NULL, lat REAL NOT NULL, lon REAL NOT NULL, acc REAL NOT NULL, speed REAL)")
        db.execSQL("CREATE INDEX points_trip ON points(trip_id, t)")
        db.execSQL(
            """CREATE TABLE gaps(
                id INTEGER PRIMARY KEY AUTOINCREMENT, kind TEXT NOT NULL, trip_id INTEGER,
                start_t INTEGER NOT NULL, end_t INTEGER,
                from_lat REAL, from_lon REAL, to_lat REAL, to_lon REAL, straight_m REAL,
                uncertain INTEGER NOT NULL DEFAULT 0)"""
        )
        db.execSQL("CREATE INDEX gaps_trip ON gaps(trip_id)")
        db.execSQL(
            """CREATE TABLE places(
                id INTEGER PRIMARY KEY AUTOINCREMENT, lat REAL NOT NULL, lon REAL NOT NULL, weight INTEGER NOT NULL,
                name TEXT, type TEXT NOT NULL, confirmed INTEGER NOT NULL DEFAULT 0)"""
        )
        db.execSQL(
            """CREATE TABLE reports(
                month TEXT PRIMARY KEY, status TEXT NOT NULL, subject TEXT NOT NULL, body_text TEXT NOT NULL,
                body_html TEXT NOT NULL, csv TEXT NOT NULL, message_id TEXT NOT NULL, created_t INTEGER NOT NULL,
                attempts INTEGER NOT NULL DEFAULT 0, next_t INTEGER NOT NULL DEFAULT 0, last_error TEXT,
                error_permanent INTEGER NOT NULL DEFAULT 0, claimed_t INTEGER NOT NULL DEFAULT 0, sent_t INTEGER NOT NULL DEFAULT 0)"""
        )
        db.execSQL("CREATE TABLE kv(k TEXT PRIMARY KEY, v TEXT)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        // Verze 1 – zatím bez migrací.
    }

    private val db: SQLiteDatabase get() = writableDatabase

    override fun <T> tx(block: () -> T): T {
        val d = db
        d.beginTransactionNonExclusive()
        try {
            val r = block()
            d.setTransactionSuccessful()
            return r
        } finally {
            d.endTransaction()
        }
    }

    // ----------------------------------------------------------------------------- jízdy

    private fun tripValues(t: Trip) = ContentValues().apply {
        put("start_t", t.startTime); put("end_t", t.endTime)
        put("start_lat", t.startLat); put("start_lon", t.startLon); put("end_lat", t.endLat); put("end_lon", t.endLon)
        put("start_place", t.startPlaceId); put("end_place", t.endPlaceId)
        put("distance_m", t.distanceM)
        put("class", t.tripClass.name); put("source", t.classSource.name); put("suggestion", t.suggestion.name)
        put("end_reason", t.endReason.name)
        put("gap_count", t.gapCount); put("gap_ms", t.gapMs); put("gap_straight_m", t.gapStraightM)
        put("active", if (t.active) 1 else 0)
    }

    private fun Cursor.trip() = Trip(
        id = getLong(0), startTime = getLong(1), endTime = getLong(2),
        startLat = getDouble(3), startLon = getDouble(4), endLat = getDouble(5), endLon = getDouble(6),
        startPlaceId = if (isNull(7)) null else getLong(7), endPlaceId = if (isNull(8)) null else getLong(8),
        distanceM = getDouble(9),
        tripClass = TripClass.valueOf(getString(10)), classSource = ClassSource.valueOf(getString(11)),
        suggestion = TripClass.valueOf(getString(12)), endReason = EndReason.valueOf(getString(13)),
        gapCount = getInt(14), gapMs = getLong(15), gapStraightM = getDouble(16), active = getInt(17) == 1,
    )

    private val tripCols = "id,start_t,end_t,start_lat,start_lon,end_lat,end_lon,start_place,end_place,distance_m," +
        "class,source,suggestion,end_reason,gap_count,gap_ms,gap_straight_m,active"

    private fun trips(where: String, args: Array<String>, order: String = "start_t", limit: String? = null): List<Trip> =
        db.query("trips", tripCols.split(',').toTypedArray(), where, args, null, null, order, limit).use { c ->
            val out = ArrayList<Trip>(c.count)
            while (c.moveToNext()) out += c.trip()
            out
        }

    override fun insertTrip(t: Trip): Long = db.insertOrThrow("trips", null, tripValues(t))
    override fun updateTrip(t: Trip) { db.update("trips", tripValues(t), "id=?", arrayOf(t.id.toString())) }
    override fun deleteTrip(id: Long) {
        tx {
            val a = arrayOf(id.toString())
            db.delete("points", "trip_id=?", a)
            db.delete("gaps", "trip_id=?", a)
            db.delete("trips", "id=?", a)
        }
    }
    override fun trip(id: Long) = trips("id=?", arrayOf(id.toString())).firstOrNull()
    override fun activeTrip() = trips("active=1", emptyArray(), "start_t DESC", "1").firstOrNull()
    override fun lastFinishedTrip() = trips("active=0", emptyArray(), "end_t DESC", "1").firstOrNull()
    override fun tripsStartingBetween(from: Long, to: Long) =
        trips("active=0 AND start_t>=? AND start_t<?", arrayOf(from.toString(), to.toString()))
    override fun unclassifiedTrips(since: Long) =
        trips("active=0 AND class=? AND start_t>=?", arrayOf(TripClass.UNCLASSIFIED.name, since.toString()))
    override fun labels(since: Long) =
        trips("active=0 AND source=? AND start_t>=?", arrayOf(ClassSource.USER.name, since.toString()))
            .map { Label(it.startPlaceId, it.endPlaceId, it.tripClass, it.endTime) }

    // ----------------------------------------------------------------------------- body

    override fun appendPoint(tripId: Long, f: Fix, totalDistanceM: Double) {
        tx {
            db.insertOrThrow("points", null, ContentValues().apply {
                put("trip_id", tripId); put("t", f.time); put("lat", f.lat); put("lon", f.lon); put("acc", f.accuracy.toDouble())
                if (f.hasSpeed) put("speed", f.speed.toDouble()) else putNull("speed")
            })
            db.update("trips", ContentValues().apply {
                put("distance_m", totalDistanceM); put("end_t", f.time); put("end_lat", f.lat); put("end_lon", f.lon)
            }, "id=?", arrayOf(tripId.toString()))
        }
    }

    override fun lastPoint(tripId: Long): Fix? =
        db.query("points", arrayOf("t", "lat", "lon", "acc", "speed"), "trip_id=?", arrayOf(tripId.toString()), null, null, "t DESC", "1")
            .use { c -> if (c.moveToFirst()) Fix(c.getLong(0), c.getDouble(1), c.getDouble(2), c.getFloat(3), if (c.isNull(4)) Float.NaN else c.getFloat(4)) else null }

    /** Body jízd starších než [olderThan] se mažou (souhrny jízd zůstávají). */
    fun prunePoints(olderThan: Long) {
        db.execSQL("DELETE FROM points WHERE trip_id IN (SELECT id FROM trips WHERE start_t<?)", arrayOf<Any>(olderThan))
    }

    // ----------------------------------------------------------------------------- výpadky

    private fun gapValues(g: Gap) = ContentValues().apply {
        put("kind", g.kind.name); put("trip_id", g.tripId); put("start_t", g.startTime); put("end_t", g.endTime)
        put("from_lat", g.fromLat); put("from_lon", g.fromLon); put("to_lat", g.toLat); put("to_lon", g.toLon)
        put("straight_m", g.straightM); put("uncertain", if (g.startUncertain) 1 else 0)
    }

    private fun Cursor.dbl(i: Int): Double? = if (isNull(i)) null else getDouble(i)

    private fun gaps(where: String, args: Array<String>): List<Gap> =
        db.query(
            "gaps", arrayOf("id", "kind", "trip_id", "start_t", "end_t", "from_lat", "from_lon", "to_lat", "to_lon", "straight_m", "uncertain"),
            where, args, null, null, "start_t",
        ).use { c ->
            val out = ArrayList<Gap>()
            while (c.moveToNext()) out += Gap(
                c.getLong(0), GapKind.valueOf(c.getString(1)), if (c.isNull(2)) null else c.getLong(2),
                c.getLong(3), if (c.isNull(4)) null else c.getLong(4),
                c.dbl(5), c.dbl(6), c.dbl(7), c.dbl(8), c.dbl(9), c.getInt(10) == 1,
            )
            out
        }

    override fun insertGap(g: Gap): Long = db.insertOrThrow("gaps", null, gapValues(g))
    override fun updateGap(g: Gap) { db.update("gaps", gapValues(g), "id=?", arrayOf(g.id.toString())) }
    override fun openGap(kind: GapKind) = gaps("kind=? AND end_t IS NULL", arrayOf(kind.name)).firstOrNull()
    override fun gapsForTrip(tripId: Long) = gaps("trip_id=?", arrayOf(tripId.toString()))
    override fun gapsOverlapping(from: Long, to: Long) =
        gaps("start_t<? AND (end_t IS NULL OR end_t>?)", arrayOf(to.toString(), from.toString()))

    // ----------------------------------------------------------------------------- místa

    private fun placeValues(p: Place) = ContentValues().apply {
        put("lat", p.lat); put("lon", p.lon); put("weight", p.weight); put("name", p.name)
        put("type", p.type.name); put("confirmed", if (p.typeConfirmed) 1 else 0)
    }

    override fun places(): List<Place> =
        db.query("places", arrayOf("id", "lat", "lon", "weight", "name", "type", "confirmed"), null, null, null, null, "id").use { c ->
            val out = ArrayList<Place>()
            while (c.moveToNext()) out += Place(
                c.getLong(0), c.getDouble(1), c.getDouble(2), c.getInt(3),
                if (c.isNull(4)) null else c.getString(4), PlaceType.valueOf(c.getString(5)), c.getInt(6) == 1,
            )
            out
        }

    override fun insertPlace(p: Place): Long = db.insertOrThrow("places", null, placeValues(p))
    override fun updatePlace(p: Place) { db.update("places", placeValues(p), "id=?", arrayOf(p.id.toString())) }

    // ----------------------------------------------------------------------------- reporty

    private fun reportValues(r: ReportRecord) = ContentValues().apply {
        put("month", r.month); put("status", r.status.name); put("subject", r.subject); put("body_text", r.text)
        put("body_html", r.html); put("csv", r.csv); put("message_id", r.messageId); put("created_t", r.createdAt)
        put("attempts", r.attempts); put("next_t", r.nextAttemptAt); put("last_error", r.lastError)
        put("error_permanent", if (r.lastErrorPermanent) 1 else 0); put("claimed_t", r.claimedAt); put("sent_t", r.sentAt)
    }

    private fun reportsWhere(where: String?, args: Array<String>?): List<ReportRecord> =
        db.query(
            "reports", arrayOf(
                "month", "status", "subject", "body_text", "body_html", "csv", "message_id", "created_t",
                "attempts", "next_t", "last_error", "error_permanent", "claimed_t", "sent_t",
            ), where, args, null, null, "month",
        ).use { c ->
            val out = ArrayList<ReportRecord>()
            while (c.moveToNext()) out += ReportRecord(
                c.getString(0), ReportStatus.valueOf(c.getString(1)), c.getString(2), c.getString(3), c.getString(4),
                c.getString(5), c.getString(6), c.getLong(7), c.getInt(8), c.getLong(9),
                if (c.isNull(10)) null else c.getString(10), c.getInt(11) == 1, c.getLong(12), c.getLong(13),
            )
            out
        }

    override fun report(month: String) = reportsWhere("month=?", arrayOf(month)).firstOrNull()
    override fun reports() = reportsWhere(null, null)
    override fun insertReport(r: ReportRecord): Boolean =
        db.insertWithOnConflict("reports", null, reportValues(r), SQLiteDatabase.CONFLICT_IGNORE) != -1L
    override fun updateReport(r: ReportRecord) { db.update("reports", reportValues(r), "month=?", arrayOf(r.month)) }

    // ----------------------------------------------------------------------------- hodnoty

    override fun get(key: String): String? =
        db.query("kv", arrayOf("v"), "k=?", arrayOf(key), null, null, null).use { c -> if (c.moveToFirst() && !c.isNull(0)) c.getString(0) else null }

    override fun put(key: String, value: String?) {
        if (value == null) db.delete("kv", "k=?", arrayOf(key))
        else db.insertWithOnConflict("kv", null, ContentValues().apply { put("k", key); put("v", value) }, SQLiteDatabase.CONFLICT_REPLACE)
    }
}
