package cz.kilometry.core

import java.time.Instant
import java.time.YearMonth
import java.time.ZoneId
import java.time.ZonedDateTime
import kotlin.math.abs
import kotlin.math.roundToLong

/** Deterministické české formátování (nezávislé na nastavení jazyka telefonu). */
object Format {
    val MONTHS = arrayOf(
        "leden", "únor", "březen", "duben", "květen", "červen",
        "červenec", "srpen", "září", "říjen", "listopad", "prosinec",
    )

    fun monthName(m: YearMonth): String = "${MONTHS[m.monthValue - 1]} ${m.year}"

    /** Kilometry s jedním desetinným místem, desetinná čárka, mezera jako oddělovač tisíců. */
    fun km(meters: Double): String {
        val tenths = (meters / 100.0).roundToLong()
        val whole = abs(tenths) / 10
        val frac = abs(tenths) % 10
        val sign = if (tenths < 0) "-" else ""
        return sign + group(whole) + "," + frac
    }

    fun group(n: Long): String {
        val s = n.toString()
        val sb = StringBuilder()
        for (i in s.indices) {
            if (i > 0 && (s.length - i) % 3 == 0) sb.append(' ')
            sb.append(s[i])
        }
        return sb.toString()
    }

    fun zdt(t: Long, zone: ZoneId): ZonedDateTime = Instant.ofEpochMilli(t).atZone(zone)

    fun date(t: Long, zone: ZoneId): String = zdt(t, zone).let { "${it.dayOfMonth}. ${it.monthValue}. ${it.year}" }

    fun shortDate(t: Long, zone: ZoneId): String = zdt(t, zone).let { "${it.dayOfMonth}. ${it.monthValue}." }

    fun time(t: Long, zone: ZoneId): String = zdt(t, zone).let { "${it.hour}:${it.minute.toString().padStart(2, '0')}" }

    fun dateTime(t: Long, zone: ZoneId): String = "${date(t, zone)} ${time(t, zone)}"

    fun duration(ms: Long): String {
        val min = (ms + 30_000) / 60_000
        return when {
            min < 1 -> "méně než 1 min"
            min < 60 -> "$min min"
            else -> "${min / 60} h ${min % 60} min"
        }
    }

    fun coords(lat: Double, lon: Double): String =
        String.format(java.util.Locale.ROOT, "%.5f, %.5f", lat, lon)

    fun html(s: String): String = buildString {
        for (c in s) when (c) {
            '<' -> append("&lt;"); '>' -> append("&gt;"); '&' -> append("&amp;"); '"' -> append("&quot;")
            else -> append(c)
        }
    }

    fun placeTypeName(t: PlaceType): String = when (t) {
        PlaceType.HOME -> "Domov"
        PlaceType.WORK -> "Pracoviště"
        PlaceType.ACCOMMODATION -> "Ubytování"
        PlaceType.OTHER -> "Jiné místo"
        PlaceType.UNKNOWN -> "Místo"
    }
}
