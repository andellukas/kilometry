package cz.kilometry.android

import android.app.Activity
import android.text.InputType
import android.view.Gravity
import android.widget.LinearLayout
import cz.kilometry.R
import cz.kilometry.core.EndReason
import cz.kilometry.core.Format
import cz.kilometry.core.Gap
import cz.kilometry.core.GapKind
import cz.kilometry.core.Keys
import cz.kilometry.core.Place
import cz.kilometry.core.PlaceType
import cz.kilometry.core.ReportStatus
import cz.kilometry.core.Trip
import cz.kilometry.core.TripClass
import java.time.Instant
import java.time.YearMonth
import java.time.ZoneId

/** Detail jízdy (spodní panel): změna zařazení, pojmenování míst, informace o výpadcích. */
class TripSheet(
    private val a: Activity,
    private val ui: Ui,
    private val trip: Trip,
    private val places: Map<Long, Place>,
    private val onDone: () -> Unit,
) {
    fun show() {
        val app = App.get(a)
        app.io.execute {
            val gaps = app.store.gapsForTrip(trip.id)
            val month = YearMonth.from(Instant.ofEpochMilli(trip.startTime).atZone(ZoneId.systemDefault())).toString()
            val sent = app.store.report(month)?.status == ReportStatus.SENT
            a.runOnUiThread { if (!a.isFinishing) build(gaps, sent) }
        }
    }

    private fun build(gaps: List<Gap>, reportSent: Boolean) {
        val p = ui.p
        val sheet = Sheet(a, ui, null)
        val b = sheet.body
        b.addView(ui.text(Words.whenShort(trip), 15f, p.muted, bold = true).apply { layoutParams = ui.lp(top = 8) })
        val km = ui.horizontal().apply { gravity = Gravity.BOTTOM }
        km.addView(ui.tabular(ui.text(Format.km(trip.distanceM), 44f, p.text)).apply { typeface = ui.condensed; includeFontPadding = false })
        km.addView(ui.text(" km", 18f, p.muted, bold = true).apply { setPadding(0, 0, 0, ui.dp(4)) })
        b.addView(km)

        // trasa: odkud → kam
        val route = ui.card(p.field, padDp = 6, topDp = 16)
        fun stop(label: String, place: Place?) {
            val row = ui.horizontal().apply { setPadding(ui.dp(10), ui.dp(10), ui.dp(4), ui.dp(10)) }
            row.addView(ui.icon(R.drawable.ic_place, p.muted, 22).apply { (layoutParams as LinearLayout.LayoutParams).marginStart = ui.dp(6) })
            val col = ui.vertical().apply { setPadding(ui.dp(12), 0, ui.dp(8), 0) }
            col.addView(ui.caption(label))
            col.addView(ui.text(Notifications.placeLabel(place, places.values), 16f, p.text, bold = true, lines = 2))
            row.addView(ui.weight(col))
            if (place != null) row.addView(ui.iconButton(R.drawable.ic_edit, "Přejmenovat místo", p.primary) {
                sheet.dismiss()
                PlaceSheet(a, ui, place) { onDone() }.show()
            })
            route.addView(row)
        }
        stop("Odkud", trip.startPlaceId?.let { places[it] })
        route.addView(ui.divider(60))
        stop("Kam", trip.endPlaceId?.let { places[it] })
        b.addView(route)

        val notes = ArrayList<String>()
        for (g in gaps) when (g.kind) {
            GapKind.IN_TRIP -> notes += "Na chvíli nebyl signál GPS (třeba v tunelu). ${Format.km(g.straightM ?: 0.0)} km se proto nepočítá."
            GapKind.BETWEEN_TRIPS -> notes += "Před touto jízdou se ${Format.km(g.straightM ?: 0.0)} km nezapsalo (telefon byl asi vypnutý)."
            else -> {}
        }
        if (trip.endReason == EndReason.TRACKING_INTERRUPTED) notes += "Aplikace byla během jízdy vypnutá. Počítá se jen to, co se stihlo zapsat."
        for (n in notes) {
            val row = ui.horizontal().apply { gravity = Gravity.TOP; layoutParams = ui.lp(top = 12) }
            row.addView(ui.icon(R.drawable.ic_warning, p.warn, 18))
            row.addView(ui.weight(ui.text(n, 14.5f, p.text).apply { setPadding(ui.dp(10), 0, 0, 0) }))
            b.addView(row)
        }
        if (reportSent) b.addView(ui.helper("Přehled za tento měsíc už odešel, změna se do něj nedostane.").apply { layoutParams = ui.lp(top = 12) })

        b.addView(ui.text("Jaká to byla jízda?", 16f, p.text, bold = true).apply { layoutParams = ui.lp(top = 20) })
        val (choice, _) = ui.choices(
            listOf(R.drawable.ic_work to "Pracovní", R.drawable.ic_home to "Soukromá"),
            when (trip.tripClass) { TripClass.WORK -> 0; TripClass.PRIVATE -> 1; else -> -1 },
        ) { i ->
            App.get(a).classify(trip.id, if (i == 0) TripClass.WORK else TripClass.PRIVATE)
            b.postDelayed({ sheet.dismiss() }, 250)
        }
        b.addView(choice)
        sheet.footer.addView(ui.button("Zavřít", Btn.TONAL) { sheet.dismiss() })
        sheet.show()
    }
}

/** Pojmenování místa a určení, co to je (domov, práce, ubytování). */
class PlaceSheet(
    private val a: Activity,
    private val ui: Ui,
    private val place: Place,
    /** true = otevřeno z výzvy „Pojmenujte akci“: rovnou psaní názvu, předvybraná Akce */
    private val asAction: Boolean = false,
    private val onDone: () -> Unit,
) {
    fun show() {
        val p = ui.p
        val sheet = Sheet(a, ui, if (asAction) "Jak se jmenuje akce?" else "Co je to za místo?")
        val b = sheet.body
        b.addView(ui.label(if (asAction) "Název akce" else "Název"))
        val name = ui.input(place.name, "třeba Hala Olomouc", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES)
        b.addView(name)
        if (!asAction) b.addView(ui.label("Typ místa"))
        val types = listOf(PlaceType.HOME, PlaceType.WORK, PlaceType.OTHER)
        val (grid, selected) = ui.choices(
            listOf(
                R.drawable.ic_home to "Domov",
                R.drawable.ic_work to "Akce",
                R.drawable.ic_place to "Jiné",
            ),
            if (place.typeConfirmed) types.indexOf(place.type) else if (asAction) 1 else -1,
        )
        // u pojmenování akce jen název – typ je jasný (akce), nic dalšího se neřeší
        if (!asAction) {
            b.addView(grid)
            b.addView(ui.helper("Cesty domů a na akce jsou pracovní, cesty v okolí akce (krám, oběd) soukromé."))
        }
        sheet.footer.addView(ui.button("Uložit") {
            if (asAction && name.text.isBlank()) { name.error = "Napište název akce"; return@button }
            val type = types.getOrNull(selected()) ?: PlaceType.UNKNOWN
            App.get(a).updatePlace(place.id, name.text.toString(), type)
            sheet.dismiss()
            onDone()
        })
        if (asAction) {
            sheet.dialog.window?.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE or android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
            name.requestFocus()
        }
        sheet.show()
    }
}

/** Nastavení pro zaměstnance – jen to nejnutnější. Odesílání přehledu je přednastavené firmou. */
class SettingsSheet(private val a: Activity, private val ui: Ui, private val onDone: () -> Unit) {

    fun show() {
        val app = App.get(a)
        app.io.execute {
            val s = app.store
            val v = listOf(Keys.EMPLOYEE, Keys.VEHICLE).associateWith { s.get(it) }
            a.runOnUiThread { if (!a.isFinishing) build(v) }
        }
    }

    private fun build(v: Map<String, String?>) {
        val p = ui.p
        val sheet = Sheet(a, ui, "Nastavení", full = true)
        val b = sheet.body

        b.addView(ui.label("Vaše jméno"))
        val employee = ui.input(v[Keys.EMPLOYEE] ?: Settings.DEFAULT_EMPLOYEE, "Jméno a příjmení",
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PERSON_NAME or InputType.TYPE_TEXT_FLAG_CAP_WORDS)
        b.addView(employee)
        b.addView(ui.label("SPZ auta (nemusíte vyplňovat)"))
        val vehicle = ui.input(v[Keys.VEHICLE], "např. 1AB 2345", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS)
        b.addView(vehicle)

        // domov je u firemní verze přednastavený – tlačítko by šlo omylem zmáčknout na stavbě
        if (Settings.PRESET_HOME == null) {
            b.addView(ui.label("Domov"))
            b.addView(ui.helper("Jen když se přestěhujete."))
            lateinit var homeBtn: android.widget.TextView
            homeBtn = ui.button("Jsem teď doma – uložit domov", Btn.TONAL) {
                homeBtn.text = "Zjišťuji polohu…"
                HomeLocator.locate(a) { loc ->
                    if (loc != null) { App.get(a).setHome(loc.latitude, loc.longitude); homeBtn.text = "Domov uložen" }
                    else homeBtn.text = "Nepodařilo se – zkuste to venku"
                }
            }.apply { layoutParams = ui.lp(top = 10) }
            b.addView(homeBtn)
        }

        // jen informace – zaměstnanec nic nenastavuje
        val info = ui.card(p.primarySoft, padDp = 16, topDp = 24)
        val row = ui.horizontal().apply { gravity = Gravity.TOP }
        row.addView(ui.icon(R.drawable.ic_send, p.primary, 22))
        row.addView(ui.weight(ui.text(
            "Přehled se posílá sám 1. den v měsíci. Soukromé jízdy se nikam neposílají.",
            14.5f, p.text,
        ).apply { setPadding(ui.dp(12), 0, 0, 0) }))
        info.addView(row)
        b.addView(info)

        sheet.footer.addView(ui.button("Uložit") {
            val app = App.get(a)
            val name = employee.text.toString().trim()
            val spz = vehicle.text.toString().trim()
            app.io.execute {
                app.store.put(Keys.EMPLOYEE, name.ifEmpty { Settings.DEFAULT_EMPLOYEE })
                app.store.put(Keys.VEHICLE, spz)
            }
            sheet.dismiss()
            onDone()
        }.apply { layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT) })
        sheet.show()
    }
}
