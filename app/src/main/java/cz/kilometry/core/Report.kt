package cz.kilometry.core

import java.time.YearMonth
import java.time.ZoneId

data class ReportInput(
    val month: YearMonth,
    val zone: ZoneId,
    val employee: String,
    val vehicle: String,
    /** Dokončené jízdy, které začaly v daném měsíci (všechny třídy – soukromé se v reportu neuvedou). */
    val trips: List<Trip>,
    /** Výpadky signálu během jízd podle id jízdy. */
    val tripGaps: Map<Long, List<Gap>>,
    /** Výpadky sledování (TRACKING_OFF, GPS_OFF) zasahující do měsíce. */
    val outages: List<Gap>,
    val places: Map<Long, Place>,
    val generatedAt: Long,
)

data class ReportContent(
    val subject: String,
    val text: String,
    val html: String,
    val csv: String,
    val workMeters: Double,
    val workCount: Int,
    val unclassifiedMeters: Double,
    val unclassifiedCount: Int,
)

/**
 * Měsíční přehled pro zaměstnavatele. Ochrana soukromí: soukromé jízdy se neuvádějí vůbec
 * (ani počet, ani vzdálenost), u nezařazených jízd se neuvádějí místa – pouze datum, čas a km.
 * Bydliště se u pracovních jízd zobrazí jen jako „Bydliště“ bez souřadnic.
 */
object ReportBuilder {

    /** Výpadky sledování kratší než tato hodnota se v reportu neuvádějí (restart telefonu apod.). */
    const val MIN_OUTAGE_MS = 10 * 60_000L

    fun placeLabel(p: Place?, lat: Double, lon: Double): String = when {
        p?.name?.isNotBlank() == true -> p.name.trim()
        p?.type == PlaceType.HOME -> "Bydliště"
        p != null && p.type != PlaceType.UNKNOWN -> "${Format.placeTypeName(p.type)} (${Format.coords(p.lat, p.lon)})"
        p != null -> "Místo (${Format.coords(p.lat, p.lon)})"
        else -> "Místo (${Format.coords(lat, lon)})"
    }

    fun build(inp: ReportInput): ReportContent {
        val z = inp.zone
        val work = inp.trips.filter { it.tripClass == TripClass.WORK && !it.active }.sortedBy { it.startTime }
        val uncl = inp.trips.filter { it.tripClass == TripClass.UNCLASSIFIED && !it.active }.sortedBy { it.startTime }
        val workM = work.sumOf { it.distanceM }
        val unclM = uncl.sumOf { it.distanceM }
        val monthName = Format.monthName(inp.month)
        val first = inp.month.atDay(1)
        val last = inp.month.atEndOfMonth()
        val who = inp.employee.ifBlank { "zaměstnanec" }
        val subject = "Pracovní kilometry – $monthName – $who"

        fun from(t: Trip) = placeLabel(t.startPlaceId?.let { inp.places[it] }, t.startLat, t.startLon)
        fun to(t: Trip) = placeLabel(t.endPlaceId?.let { inp.places[it] }, t.endLat, t.endLon)
        fun gapNote(t: Trip): String {
            val gaps = inp.tripGaps[t.id].orEmpty().filter { it.kind == GapKind.IN_TRIP }
            val parts = ArrayList<String>()
            if (gaps.isNotEmpty()) {
                val ms = gaps.sumOf { (it.endTime ?: it.startTime) - it.startTime }
                val straight = gaps.sumOf { it.straightM ?: 0.0 }
                parts += "výpadek GPS ${Format.duration(ms)} (přímá vzdálenost ${Format.km(straight)} km nezapočtena)"
            }
            if (t.endReason == EndReason.TRACKING_INTERRUPTED) parts += "záznam přerušen výpadkem sledování"
            if (t.endReason == EndReason.SIGNAL_LOST) parts += "konec určen ztrátou signálu"
            return parts.joinToString("; ")
        }
        val outages = inp.outages
            .filter { it.kind == GapKind.TRACKING_OFF || it.kind == GapKind.GPS_OFF }
            .filter { ((it.endTime ?: inp.generatedAt) - it.startTime) >= MIN_OUTAGE_MS }
            .sortedBy { it.startTime }
        fun outageText(g: Gap): String {
            val what = if (g.kind == GapKind.GPS_OFF) "Polohové služby vypnuty" else "Sledování neběželo"
            val start = Format.dateTime(g.startTime, z)
            val end = g.endTime?.let { Format.dateTime(it, z) } ?: "dosud trvá"
            return if (g.startUncertain) "$what v části období $start – $end (přesný začátek nelze zjistit)"
            else "$what: $start – $end"
        }

        // ---------------- text ----------------
        val t = StringBuilder()
        t.append("Přehled pracovních jízd – $monthName\r\n")
        t.append("Zaměstnanec: $who\r\n")
        if (inp.vehicle.isNotBlank()) t.append("Vozidlo: ${inp.vehicle.trim()}\r\n")
        t.append("Období: ${first.dayOfMonth}. ${first.monthValue}. ${first.year} – ${last.dayOfMonth}. ${last.monthValue}. ${last.year}\r\n\r\n")
        t.append("CELKEM PRACOVNÍCH KILOMETRŮ: ${Format.km(workM)} km (${work.size} jízd)\r\n\r\n")
        t.append("PRACOVNÍ JÍZDY\r\n")
        if (work.isEmpty()) t.append("  Žádné pracovní jízdy.\r\n")
        for (tr in work) {
            t.append("  ${Format.shortDate(tr.startTime, z)} ${Format.time(tr.startTime, z)}–${Format.time(tr.endTime, z)}  ")
            t.append("${from(tr)} → ${to(tr)}  ${Format.km(tr.distanceM)} km")
            val n = gapNote(tr)
            if (n.isNotEmpty()) t.append("  [$n]")
            t.append("\r\n")
        }
        t.append("\r\nNEZAŘAZENÉ JÍZDY (zaměstnanec je dosud nepotvrdil; místa se z důvodu ochrany soukromí neuvádějí)\r\n")
        if (uncl.isEmpty()) t.append("  Žádné.\r\n")
        for (tr in uncl) {
            t.append("  ${Format.shortDate(tr.startTime, z)} ${Format.time(tr.startTime, z)}–${Format.time(tr.endTime, z)}  ${Format.km(tr.distanceM)} km\r\n")
        }
        if (uncl.isNotEmpty()) t.append("  Celkem nezařazených: ${Format.km(unclM)} km (${uncl.size} jízd)\r\n")
        t.append("\r\nVÝPADKY SLEDOVÁNÍ\r\n")
        if (outages.isEmpty()) t.append("  Žádné.\r\n")
        for (g in outages) t.append("  ${outageText(g)}\r\n")
        t.append("\r\nPoznámky:\r\n")
        t.append("- Vzdálenosti jsou změřeny GPS v telefonu zaměstnance jako součet skutečně naměřených úseků. ")
        t.append("Úseky bez GPS signálu se nedopočítávají, jsou uvedeny jako výpadky.\r\n")
        t.append("- Součty jsou počítány z přesných hodnot a zaokrouhleny na 0,1 km.\r\n")
        t.append("- Soukromé jízdy nejsou z důvodu ochrany soukromí uváděny.\r\n")
        t.append("\r\nVygenerováno automaticky aplikací Pracovní kilometry ${Format.dateTime(inp.generatedAt, z)}.\r\n")

        // ---------------- HTML ----------------
        val h = StringBuilder()
        val td = "style=\"padding:6px 10px;border-bottom:1px solid #e3e6ea;vertical-align:top\""
        val tdr = "style=\"padding:6px 10px;border-bottom:1px solid #e3e6ea;text-align:right;white-space:nowrap;vertical-align:top\""
        val th = "style=\"padding:6px 10px;text-align:left;background:#f1f4f7;font-weight:600\""
        h.append("<!DOCTYPE html><html><head><meta charset=\"utf-8\"></head>")
        h.append("<body style=\"font-family:Segoe UI,Roboto,Arial,sans-serif;color:#1d2733;font-size:14px\">")
        h.append("<h2 style=\"margin:0 0 4px\">Přehled pracovních jízd – ${Format.html(monthName)}</h2>")
        h.append("<div style=\"color:#5b6775\">Zaměstnanec: <b>${Format.html(who)}</b>")
        if (inp.vehicle.isNotBlank()) h.append(" · Vozidlo: <b>${Format.html(inp.vehicle.trim())}</b>")
        h.append("</div>")
        h.append("<div style=\"margin:16px 0;padding:14px 18px;background:#eaf3ff;border-radius:8px;font-size:18px\">")
        h.append("Celkem pracovních kilometrů: <b>${Format.km(workM)} km</b> <span style=\"color:#5b6775;font-size:14px\">(${work.size} jízd)</span></div>")
        h.append("<h3>Pracovní jízdy</h3>")
        if (work.isEmpty()) h.append("<p>Žádné pracovní jízdy.</p>") else {
            h.append("<table style=\"border-collapse:collapse;width:100%\"><tr><th $th>Datum</th><th $th>Čas</th><th $th>Odkud</th><th $th>Kam</th><th $th style=\"text-align:right\">km</th></tr>")
            for (tr in work) {
                val n = gapNote(tr)
                h.append("<tr><td $td>${Format.shortDate(tr.startTime, z)}</td><td $td>${Format.time(tr.startTime, z)}–${Format.time(tr.endTime, z)}</td>")
                h.append("<td $td>${Format.html(from(tr))}</td><td $td>${Format.html(to(tr))}")
                if (n.isNotEmpty()) h.append("<br><span style=\"color:#b45309;font-size:12px\">${Format.html(n)}</span>")
                h.append("</td><td $tdr>${Format.km(tr.distanceM)}</td></tr>")
            }
            h.append("<tr><td $td colspan=\"4\"><b>Celkem</b></td><td $tdr><b>${Format.km(workM)}</b></td></tr></table>")
        }
        h.append("<h3>Nezařazené jízdy</h3>")
        h.append("<p style=\"color:#5b6775;font-size:12px\">Zaměstnanec je dosud nepotvrdil; místa se z důvodu ochrany soukromí neuvádějí.</p>")
        if (uncl.isEmpty()) h.append("<p>Žádné.</p>") else {
            h.append("<table style=\"border-collapse:collapse\"><tr><th $th>Datum</th><th $th>Čas</th><th $th style=\"text-align:right\">km</th></tr>")
            for (tr in uncl) h.append("<tr><td $td>${Format.shortDate(tr.startTime, z)}</td><td $td>${Format.time(tr.startTime, z)}–${Format.time(tr.endTime, z)}</td><td $tdr>${Format.km(tr.distanceM)}</td></tr>")
            h.append("<tr><td $td colspan=\"2\"><b>Celkem</b></td><td $tdr><b>${Format.km(unclM)}</b></td></tr></table>")
        }
        h.append("<h3>Výpadky sledování</h3>")
        if (outages.isEmpty()) h.append("<p>Žádné.</p>") else {
            h.append("<ul>"); for (g in outages) h.append("<li>${Format.html(outageText(g))}</li>"); h.append("</ul>")
        }
        h.append("<p style=\"color:#5b6775;font-size:12px;margin-top:24px\">Vzdálenosti jsou změřeny GPS v telefonu zaměstnance jako součet skutečně naměřených úseků; ")
        h.append("úseky bez signálu se nedopočítávají. Součty jsou počítány z přesných hodnot a zaokrouhleny na 0,1 km. ")
        h.append("Soukromé jízdy nejsou z důvodu ochrany soukromí uváděny.<br>")
        h.append("Vygenerováno automaticky aplikací Pracovní kilometry ${Format.html(Format.dateTime(inp.generatedAt, z))}.</p>")
        h.append("</body></html>")

        // ---------------- CSV (středník a desetinná čárka pro český Excel) ----------------
        val c = StringBuilder("﻿")
        c.append("typ;datum;odjezd;prijezd;odkud;kam;km;poznamka\r\n")
        fun csv(s: String) = if (s.contains(';') || s.contains('"') || s.contains('\n')) "\"" + s.replace("\"", "\"\"") + "\"" else s
        for (tr in work) {
            c.append("pracovní;${Format.date(tr.startTime, z)};${Format.time(tr.startTime, z)};${Format.time(tr.endTime, z)};")
            c.append("${csv(from(tr))};${csv(to(tr))};${Format.km(tr.distanceM).replace(" ", "")};${csv(gapNote(tr))}\r\n")
        }
        for (tr in uncl) {
            c.append("nezařazená;${Format.date(tr.startTime, z)};${Format.time(tr.startTime, z)};${Format.time(tr.endTime, z)};;;")
            c.append("${Format.km(tr.distanceM).replace(" ", "")};\r\n")
        }

        return ReportContent(subject, t.toString(), h.toString(), c.toString(), workM, work.size, unclM, uncl.size)
    }
}
