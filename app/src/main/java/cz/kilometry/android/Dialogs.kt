package cz.kilometry.android

import android.app.Activity
import android.app.AlertDialog
import android.text.InputType
import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.CheckBox
import android.widget.EditText
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.Switch
import android.widget.TextView
import cz.kilometry.core.EndReason
import cz.kilometry.core.Format
import cz.kilometry.core.GapKind
import cz.kilometry.core.Keys
import cz.kilometry.core.Place
import cz.kilometry.core.PlaceType
import cz.kilometry.core.ReportStatus
import cz.kilometry.core.SmtpConfig
import cz.kilometry.core.SmtpSecurity
import cz.kilometry.core.Trip
import cz.kilometry.core.TripClass
import java.time.Instant
import java.time.YearMonth
import java.time.ZoneId

/** Detail jízdy: změna zařazení, pojmenování míst, transparentní přehled výpadků měření. */
class TripDialog(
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
            val z = ZoneId.systemDefault()
            val month = YearMonth.from(Instant.ofEpochMilli(trip.startTime).atZone(z)).toString()
            val sent = app.store.report(month)?.status == ReportStatus.SENT
            a.runOnUiThread { if (!a.isFinishing) build(gaps, sent) }
        }
    }

    private fun build(gaps: List<cz.kilometry.core.Gap>, reportSent: Boolean) {
        val p = ui.p
        val z = ZoneId.systemDefault()
        val box = ui.vertical(20)
        val from = trip.startPlaceId?.let { places[it] }
        val to = trip.endPlaceId?.let { places[it] }
        box.addView(ui.text("${Format.date(trip.startTime, z)} · ${Format.time(trip.startTime, z)}–${Format.time(trip.endTime, z)}", 14f, p.muted))
        box.addView(ui.text("${Format.km(trip.distanceM)} km", 30f, p.text, bold = true))
        box.addView(ui.space(8))

        lateinit var dialog: AlertDialog
        fun placeRow(label: String, place: Place?) {
            val row = ui.horizontal()
            val col = ui.vertical()
            col.addView(ui.text(label, 12f, p.muted))
            col.addView(ui.text(Notifications.placeLabel(place), 16f, p.text, lines = 2))
            row.addView(ui.weight(col, 1f, 8))
            if (place != null) row.addView(ui.button("Upravit", false) {
                PlaceDialog(a, ui, place) { dialog.dismiss(); onDone() }.show()
            })
            box.addView(row)
            box.addView(ui.space(8))
        }
        placeRow("Odkud", from)
        placeRow("Kam", to)

        val notes = ArrayList<String>()
        for (g in gaps) when (g.kind) {
            GapKind.IN_TRIP -> notes += "Výpadek GPS ${Format.time(g.startTime, z)}–${Format.time(g.endTime ?: g.startTime, z)} " +
                "(${Format.duration((g.endTime ?: g.startTime) - g.startTime)}), přímá vzdálenost ${Format.km(g.straightM ?: 0.0)} km – nezapočteno."
            GapKind.BETWEEN_TRIPS -> notes += "Před touto jízdou došlo k nezměřenému přesunu ${Format.km(g.straightM ?: 0.0)} km " +
                "(od ${Format.dateTime(g.startTime, z)}) – nezapočteno."
            else -> {}
        }
        if (trip.endReason == EndReason.TRACKING_INTERRUPTED) notes += "Záznam byl přerušen výpadkem sledování; započtena je jen změřená část."
        if (trip.endReason == EndReason.SIGNAL_LOST) notes += "Konec jízdy byl určen podle ztráty GPS signálu (např. garáž)."
        for (n in notes) box.addView(ui.text("• $n", 13f, p.warn).apply { setPadding(0, ui.dp(2), 0, ui.dp(2)) })
        if (reportSent) box.addView(ui.text("Report za tento měsíc již byl odeslán – změna se do něj nepromítne.", 13f, p.muted).apply { setPadding(0, ui.dp(8), 0, 0) })

        box.addView(ui.space(16))
        val buttons = ui.horizontal()
        buttons.addView(ui.weight(ui.button("Pracovní", trip.tripClass == TripClass.WORK, p.work) {
            App.get(a).classify(trip.id, TripClass.WORK); dialog.dismiss()
        }, 1f, 8))
        buttons.addView(ui.weight(ui.button("Soukromá", trip.tripClass == TripClass.PRIVATE, p.private) {
            App.get(a).classify(trip.id, TripClass.PRIVATE); dialog.dismiss()
        }))
        box.addView(buttons)

        dialog = AlertDialog.Builder(a).setView(ScrollView(a).apply { addView(box) }).setNegativeButton("Zavřít", null).create()
        dialog.show()
    }
}

/** Pojmenování místa a určení jeho typu (domov, pracoviště, ubytování). */
class PlaceDialog(private val a: Activity, private val ui: Ui, private val place: Place, private val onDone: () -> Unit) {
    fun show() {
        val p = ui.p
        val box = ui.vertical(20)
        box.addView(ui.text("Název místa", 13f, p.muted))
        val name = EditText(a).apply {
            setText(place.name ?: "")
            hint = "např. Zákazník ABC, Sklad Brno"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            setSingleLine()
        }
        box.addView(name)
        box.addView(ui.space(12))
        box.addView(ui.text("Typ místa", 13f, p.muted))
        val types = listOf(
            PlaceType.HOME to "Domov (bydliště)",
            PlaceType.WORK to "Pracoviště / zákazník",
            PlaceType.ACCOMMODATION to "Ubytování na pracovní cestě",
            PlaceType.OTHER to "Jiné místo",
        )
        val group = RadioGroup(a)
        types.forEachIndexed { i, (t, label) ->
            group.addView(RadioButton(a).apply {
                id = View.generateViewId(); text = label; tag = t; setTextColor(p.text)
                isChecked = place.typeConfirmed && place.type == t
            })
        }
        box.addView(group)
        box.addView(ui.text(
            "Typ pomáhá automatickému zařazování: jízdy mezi pracovišti a z/do ubytování jsou pracovní, " +
                "cesta domov ↔ pracoviště podle nastavení. Souřadnice: ${Format.coords(place.lat, place.lon)}",
            12f, p.muted,
        ).apply { setPadding(0, ui.dp(8), 0, 0) })

        AlertDialog.Builder(a)
            .setTitle("Upravit místo")
            .setView(ScrollView(a).apply { addView(box) })
            .setPositiveButton("Uložit") { _, _ ->
                val checked = group.findViewById<RadioButton>(group.checkedRadioButtonId)
                val type = (checked?.tag as? PlaceType) ?: PlaceType.UNKNOWN
                App.get(a).updatePlace(place.id, name.text.toString(), type)
                onDone()
            }
            .setNegativeButton("Zrušit", null)
            .show()
    }
}

/** Nastavení: údaje do reportu, příjemce, e-mailový účet pro odesílání, pravidlo pro cestu do práce. */
class SettingsDialog(private val a: Activity, private val ui: Ui, private val onDone: () -> Unit) {

    fun show() {
        val app = App.get(a)
        app.io.execute {
            val s = app.store
            val values = listOf(
                Keys.EMPLOYEE, Keys.VEHICLE, Keys.MAIL_TO, Keys.MAIL_FROM, Keys.SMTP_USER, Keys.SMTP_PASSWORD_ENC,
                Keys.SMTP_HOST, Keys.SMTP_PORT, Keys.SMTP_SECURITY, Keys.BCC_SELF, Keys.COMMUTE_IS_WORK,
            ).associateWith { s.get(it) }
            a.runOnUiThread { if (!a.isFinishing) build(values) }
        }
    }

    private fun build(v: Map<String, String?>) {
        val p = ui.p
        val box = ui.vertical(20)
        fun label(s: String) = box.addView(ui.text(s, 13f, p.muted).apply { setPadding(0, ui.dp(10), 0, 0) })
        fun field(lbl: String, value: String?, type: Int, hint: String = ""): EditText {
            label(lbl)
            return EditText(a).apply {
                setText(value ?: ""); inputType = type; this.hint = hint; setSingleLine()
                box.addView(this)
            }
        }
        fun header(s: String) = box.addView(ui.text(s, 15f, p.text, bold = true).apply { setPadding(0, ui.dp(18), 0, 0) })

        header("Údaje v reportu")
        val employee = field("Jméno a příjmení", v[Keys.EMPLOYEE], InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PERSON_NAME or InputType.TYPE_TEXT_FLAG_CAP_WORDS)
        val vehicle = field("SPZ vozidla (nepovinné)", v[Keys.VEHICLE], InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS)
        val to = field("E-mail zaměstnavatele (více adres oddělte čárkou)", v[Keys.MAIL_TO], InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS, "mzdy@firma.cz")

        header("Odesílání z vašeho e-mailu")
        box.addView(ui.text("Report odchází přímo z telefonu přes váš e-mailový účet (SMTP), bez jakéhokoli serveru třetí strany.", 12.5f, p.muted))
        label("Poskytovatel")
        val provider = Spinner(a)
        provider.adapter = ArrayAdapter(a, android.R.layout.simple_spinner_dropdown_item, Settings.PROVIDERS.map { it.name })
        box.addView(provider)
        val providerNote = ui.text("", 12f, p.muted)
        box.addView(providerNote)
        val from = field("Váš e-mail (odesílatel)", v[Keys.MAIL_FROM], InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS)
        val user = field("Přihlašovací jméno", v[Keys.SMTP_USER], InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS, "obvykle celá e-mailová adresa")
        val hasPassword = v[Keys.SMTP_PASSWORD_ENC] != null
        val pass = field("Heslo", null, InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD, if (hasPassword) "uloženo – ponechte prázdné beze změny" else "")
        val host = field("Server SMTP", v[Keys.SMTP_HOST], InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI)
        val port = field("Port", v[Keys.SMTP_PORT] ?: "465", InputType.TYPE_CLASS_NUMBER)
        label("Zabezpečení")
        val security = Spinner(a)
        security.adapter = ArrayAdapter(a, android.R.layout.simple_spinner_dropdown_item, listOf("SSL/TLS (obvykle port 465)", "STARTTLS (obvykle port 587)"))
        security.setSelection(if (v[Keys.SMTP_SECURITY] == SmtpSecurity.STARTTLS.name) 1 else 0)
        box.addView(security)
        val bcc = CheckBox(a).apply { text = "Posílat kopii reportu i mně"; isChecked = v[Keys.BCC_SELF] != "0"; setTextColor(p.text) }
        box.addView(bcc)

        val current = Settings.PROVIDERS.indexOfFirst { it.host.isNotEmpty() && it.host == v[Keys.SMTP_HOST] }
        provider.setSelection(if (current >= 0) current else Settings.PROVIDERS.size - 1, false)
        providerNote.text = Settings.PROVIDERS[provider.selectedItemPosition].note
        provider.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, pos: Int, id: Long) {
                val pr = Settings.PROVIDERS[pos]
                providerNote.text = pr.note
                if (pr.host.isNotEmpty()) {
                    host.setText(pr.host); port.setText(pr.port.toString())
                    security.setSelection(if (pr.security == SmtpSecurity.STARTTLS) 1 else 0)
                }
            }
            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }

        header("Zařazování jízd")
        val commute = Switch(a).apply {
            text = "Cesta domov ↔ pravidelné pracoviště je pracovní jízda"
            isChecked = v[Keys.COMMUTE_IS_WORK] == "1"
            setTextColor(p.text)
        }
        box.addView(commute)
        box.addView(ui.text("Obvykle jde o soukromou cestu do zaměstnání. Zapněte, pokud vám ji zaměstnavatel proplácí.", 12f, p.muted))

        val status = ui.text("", 13f, p.muted).apply { setPadding(0, ui.dp(12), 0, 0) }
        box.addView(status)

        fun collect(): Pair<SmtpConfig?, String?> {
            val recipients = Settings.parseRecipients(to.text.toString())
            if (recipients.isEmpty() || recipients.any { !Settings.isValidEmail(it) }) return null to "Zadejte platný e-mail zaměstnavatele."
            if (!Settings.isValidEmail(from.text.toString())) return null to "Zadejte platný e-mail odesílatele."
            if (host.text.isBlank()) return null to "Zadejte server SMTP."
            val portN = port.text.toString().toIntOrNull()
            if (portN == null || portN !in 1..65535) return null to "Neplatný port."
            val pw = pass.text.toString().ifEmpty { v[Keys.SMTP_PASSWORD_ENC]?.let { Secrets.decrypt(it) } ?: "" }
            if (pw.isEmpty()) return null to "Zadejte heslo."
            return SmtpConfig(
                host.text.toString().trim(), portN,
                if (security.selectedItemPosition == 1) SmtpSecurity.STARTTLS else SmtpSecurity.SSL_TLS,
                user.text.toString().trim().ifEmpty { from.text.toString().trim() }, pw,
                from.text.toString().trim(), recipients, bcc.isChecked,
            ) to null
        }

        val dialog = AlertDialog.Builder(a)
            .setTitle("Nastavení")
            .setView(ScrollView(a).apply { addView(box) })
            .setPositiveButton("Uložit", null)
            .setNeutralButton("Zkušební e-mail", null)
            .setNegativeButton("Zrušit", null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val (cfg, err) = collect()
                val app = App.get(a)
                val emailEntered = from.text.isNotBlank() || to.text.isNotBlank() || host.text.isNotBlank()
                if (cfg == null && emailEntered) {
                    status.setTextColor(p.danger); status.text = err; return@setOnClickListener
                }
                val newPassword = pass.text.toString()
                app.io.execute {
                    val s = app.store
                    s.put(Keys.EMPLOYEE, employee.text.toString().trim())
                    s.put(Keys.VEHICLE, vehicle.text.toString().trim())
                    if (cfg != null) {
                        s.put(Keys.MAIL_TO, cfg.to.joinToString(", "))
                        s.put(Keys.MAIL_FROM, cfg.from)
                        s.put(Keys.SMTP_USER, cfg.username)
                        s.put(Keys.SMTP_HOST, cfg.host)
                        s.put(Keys.SMTP_PORT, cfg.port.toString())
                        s.put(Keys.SMTP_SECURITY, cfg.security.name)
                        s.put(Keys.BCC_SELF, if (cfg.bccSelf) "1" else "0")
                        if (newPassword.isNotEmpty()) s.put(Keys.SMTP_PASSWORD_ENC, Secrets.encrypt(newPassword))
                    }
                    Reporting.run(a, force = true)
                }
                if ((v[Keys.COMMUTE_IS_WORK] == "1") != commute.isChecked) app.setCommuteIsWork(commute.isChecked)
                dialog.dismiss()
                onDone()
            }
            dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
                val (cfg, err) = collect()
                if (cfg == null) { status.setTextColor(p.danger); status.text = err; return@setOnClickListener }
                status.setTextColor(p.muted); status.text = "Odesílám zkušební e-mail…"
                Reporting.sendTest(a, cfg.copy(bccSelf = false, to = listOf(cfg.from))) { e ->
                    a.runOnUiThread {
                        if (e == null) { status.setTextColor(p.success); status.text = "Zkušební e-mail odeslán na ${cfg.from}. Nastavení funguje – nezapomeňte uložit." }
                        else { status.setTextColor(p.danger); status.text = "Odeslání selhalo: $e" }
                    }
                }
            }
        }
        dialog.show()
    }
}
