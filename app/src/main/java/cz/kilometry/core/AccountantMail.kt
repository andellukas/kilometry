package cz.kilometry.core

import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId

/**
 * Krátký e-mail pro účetní: součet pracovních km, přehled po dnech a názvy akcí, kam se jelo.
 * Píše se jménem firmy, dobře čitelný na mobilu (i v Apple Mailu). Žádné trasy ani polohy, jen den, km a akce.
 */
object AccountantMail {

    /** Přípona klíče ve frontě odesílání: „2026-11“ = přehled pro firmu, „2026-11-ucetni“ = e-mail pro účetní. */
    const val KEY_SUFFIX = "-ucetni"

    fun key(m: YearMonth) = m.toString() + KEY_SUFFIX
    fun isAccountant(key: String) = key.endsWith(KEY_SUFFIX)
    /** Měsíc z klíče fronty (funguje pro oba druhy e-mailů). */
    fun monthOf(key: String): YearMonth = YearMonth.parse(key.take(7))

    private val WEEKDAYS = arrayOf("po", "út", "st", "čt", "pá", "so", "ne")

    data class Day(val date: LocalDate, val meters: Double, val actions: List<String>)

    /** Názvy pojmenovaných akcí (ne domov) navštívených daný den, bez duplicit, v pořadí. */
    private fun actionsOf(trips: List<Trip>, places: Map<Long, Place>): List<String> {
        val out = LinkedHashSet<String>()
        for (t in trips) for (id in listOf(t.startPlaceId, t.endPlaceId)) {
            val p = id?.let { places[it] } ?: continue
            val n = p.name?.trim()
            if (!n.isNullOrEmpty() && p.type != PlaceType.HOME) out += n
        }
        return out.toList()
    }

    fun days(month: YearMonth, zone: ZoneId, trips: List<Trip>, places: Map<Long, Place> = emptyMap()): List<Day> =
        trips.filter { it.tripClass == TripClass.WORK && !it.active }
            .groupBy { Format.zdt(it.startTime, zone).toLocalDate() }
            .filterKeys { YearMonth.from(it) == month }
            .map { (d, ts) -> Day(d, ts.sumOf { it.distanceM }, actionsOf(ts, places)) }
            .sortedBy { it.date }

    fun build(month: YearMonth, zone: ZoneId, employee: String, signature: String, trips: List<Trip>, places: Map<Long, Place> = emptyMap()): ReportContent {
        val days = days(month, zone, trips, places)
        val total = days.sumOf { it.meters }
        val monthName = Format.MONTHS[month.monthValue - 1]
        val who = employee.trim().ifBlank { "Zaměstnanec" }
        val subject = "km $monthName ${month.year} – $who"
        fun dayLabel(d: LocalDate) = "${WEEKDAYS[d.dayOfWeek.value - 1]} ${d.dayOfMonth}. ${d.monthValue}."

        val t = StringBuilder()
        t.append("Dobrý den,\r\n\r\n")
        t.append("posílám kilometry za měsíc $monthName ${month.year}.\r\n\r\n")
        t.append("$who: celkem ${Format.km(total)} km\r\n\r\n")
        if (days.isEmpty()) t.append("V tomto měsíci nebyly žádné pracovní jízdy.\r\n")
        else {
            t.append("Přehled po dnech:\r\n")
            for (d in days) {
                val akce = if (d.actions.isEmpty()) "" else "  ·  ${d.actions.joinToString(", ")}"
                t.append("${dayLabel(d.date)}  ${Format.km(d.meters)} km$akce\r\n")
            }
        }
        t.append("\r\nS pozdravem\r\n$signature\r\n(automaticky odesláno AI asistentem)\r\n")

        val e = Format::html
        val h = StringBuilder()
        h.append("<!DOCTYPE html><html><head><meta charset=\"utf-8\"><meta name=\"viewport\" content=\"width=device-width,initial-scale=1\"></head>")
        h.append("<body style=\"margin:0;padding:0;background:#ffffff\">")
        h.append("<div style=\"max-width:480px;padding:16px;font-family:Segoe UI,Roboto,Helvetica,Arial,sans-serif;font-size:16px;line-height:1.5;color:#1d2733\">")
        h.append("<p style=\"margin:0 0 12px\">Dobrý den,</p>")
        h.append("<p style=\"margin:0 0 16px\">posílám kilometry za měsíc <b>${e("$monthName ${month.year}")}</b>.</p>")
        h.append("<div style=\"margin:0 0 18px;padding:14px 16px;background:#fff7d6;border-left:5px solid #f5c400;border-radius:6px\">")
        h.append("<div style=\"font-size:14px;color:#5b6775\">${e(who)} – celkem</div>")
        h.append("<div style=\"font-size:30px;font-weight:700;line-height:1.2\">${Format.km(total)} km</div></div>")
        if (days.isEmpty()) h.append("<p>V tomto měsíci nebyly žádné pracovní jízdy.</p>")
        else {
            h.append("<div style=\"font-size:14px;color:#5b6775;margin:0 0 4px\">Přehled po dnech</div>")
            h.append("<table role=\"presentation\" cellpadding=\"0\" cellspacing=\"0\" style=\"width:100%;border-collapse:collapse;font-size:16px\">")
            for (d in days) {
                val akce = if (d.actions.isEmpty()) ""
                else "<div style=\"font-size:14px;color:#6b7684;margin-top:2px\">${e(d.actions.joinToString(", "))}</div>"
                h.append("<tr><td style=\"padding:10px 4px;border-bottom:1px solid #e6e9ed;vertical-align:top\"><div style=\"font-weight:600\">${e(dayLabel(d.date))}</div>$akce</td>")
                h.append("<td style=\"padding:10px 4px;border-bottom:1px solid #e6e9ed;text-align:right;white-space:nowrap;font-weight:600;vertical-align:top\">${Format.km(d.meters)} km</td></tr>")
            }
            h.append("<tr><td style=\"padding:10px 4px;font-weight:700\">Celkem</td>")
            h.append("<td style=\"padding:10px 4px;text-align:right;white-space:nowrap;font-weight:700\">${Format.km(total)} km</td></tr></table>")
        }
        h.append("<p style=\"margin:22px 0 0\">S pozdravem<br><b>${e(signature)}</b><br>")
        h.append("<span style=\"font-size:13px;color:#8a94a0\">(automaticky odesláno AI asistentem)</span></p>")
        h.append("</div></body></html>")

        return ReportContent(subject, t.toString(), h.toString(), csv = "", workMeters = total, workCount = days.size,
            unclassifiedMeters = 0.0, unclassifiedCount = 0)
    }
}
