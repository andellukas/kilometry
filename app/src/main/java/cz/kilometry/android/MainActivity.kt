package cz.kilometry.android

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings as SysSettings
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.ScrollView
import cz.kilometry.R
import cz.kilometry.core.Engine
import cz.kilometry.core.Format
import cz.kilometry.core.MonthSummary
import cz.kilometry.core.Place
import cz.kilometry.core.ReportRecord
import cz.kilometry.core.ReportSchedule
import cz.kilometry.core.ReportStatus
import cz.kilometry.core.Trip
import cz.kilometry.core.TripClass
import cz.kilometry.core.TripDetector
import java.time.Instant
import java.time.YearMonth
import java.time.ZoneId

/**
 * Jediná obrazovka aplikace: stav sledování, pracovní km za měsíc, jízdy k potvrzení a přehled jízd.
 */
class MainActivity : Activity() {

    private lateinit var ui: Ui
    private lateinit var content: LinearLayout
    private val app get() = App.get(this)
    private val listener: () -> Unit = { load() }
    private val refresher = Runnable { load() }

    /** Data pro vykreslení – načítají se mimo hlavní vlákno. */
    private data class Model(
        val summary: MonthSummary,
        val pending: List<Trip>,
        val places: Map<Long, Place>,
        val reports: List<ReportRecord>,
        val nextReport: Long,
        val missing: List<Requirement>,
        val state: TripDetector.State?,
        val currentKm: Double,
        val motionSensor: Boolean,
    )

    @Suppress("DEPRECATION") // barvy systémových lišt a okraje: nutné pro Android 8–14
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ui = Ui(this)
        val scroll = ScrollView(this).apply { setBackgroundColor(ui.p.bg); isFillViewport = true }
        content = ui.vertical(16)
        scroll.addView(content, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        scroll.setOnApplyWindowInsetsListener { v, insets ->
            val (top, bottom) = if (Build.VERSION.SDK_INT >= 30) {
                val i = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
                i.top to i.bottom
            } else {
                @Suppress("DEPRECATION")
                insets.systemWindowInsetTop to insets.systemWindowInsetBottom
            }
            v.setPadding(0, top, 0, bottom)
            insets
        }
        setContentView(scroll)
        // Systémové lišty až po setContentView – dříve okno ještě neexistuje (na Androidu 11+ by aplikace spadla).
        window.statusBarColor = android.graphics.Color.TRANSPARENT
        window.navigationBarColor = ui.p.bg
        if (Build.VERSION.SDK_INT >= 30) {
            window.setDecorFitsSystemWindows(false)
            val light = if (ui.p.dark) 0 else WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
            window.insetsController?.setSystemBarsAppearance(
                light, WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS,
            )
        } else {
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_LAYOUT_STABLE or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
                (if (ui.p.dark) 0 else View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR)
        }
    }

    override fun onResume() {
        super.onResume()
        app.addListener(listener)
        if (Health.canTrack(this)) TrackingService.start(this)
        Reporting.run(this)
        load()
    }

    override fun onPause() {
        app.removeListener(listener)
        content.removeCallbacks(refresher)
        super.onPause()
    }

    private fun load() {
        app.io.execute {
            val z = ZoneId.systemDefault()
            val now = System.currentTimeMillis()
            val store = app.store
            val summary = MonthSummary.of(store, YearMonth.now(z), z)
            // měsíce, jejichž report je už vytvořen (zmrazen) – jejich jízdy už report neovlivní
            val sent = store.reports().map { it.month }.toSet()
            val pending = store.unclassifiedTrips(now - Engine.RECLASSIFY_WINDOW_MS)
                .filter { YearMonth.from(Instant.ofEpochMilli(it.startTime).atZone(z)).toString() !in sent }
                .sortedByDescending { it.startTime }
            val svc = TrackingService.instance
            val m = Model(
                summary, pending, store.places().associateBy { it.id }, store.reports(),
                ReportSchedule.nextRun(Instant.ofEpochMilli(now).atZone(z)).toInstant().toEpochMilli(),
                Health.missing(this),
                svc?.engine?.detector?.state, svc?.engine?.currentDistanceM ?: 0.0,
                Health.hasMotionSensor(this),
            )
            runOnUiThread { if (!isFinishing) render(m) }
        }
    }

    // ------------------------------------------------------------------------------------ vykreslení

    private fun render(m: Model) {
        val p = ui.p
        content.removeAllViews()
        content.removeCallbacks(refresher)
        if (m.state == TripDetector.State.RECORDING || m.state == TripDetector.State.PROBING ||
            (m.state == null && m.missing.none { it.blocking })
        ) {
            content.postDelayed(refresher, 5_000)
        }

        // hlavička
        val header = ui.horizontal()
        header.addView(ui.weight(ui.text("Pracovní kilometry", 22f, p.text, bold = true)))
        header.addView(ImageButton(this).apply {
            setImageResource(R.drawable.ic_settings)
            setColorFilter(p.muted)
            background = null
            contentDescription = "Nastavení"
            setPadding(ui.dp(10), ui.dp(10), ui.dp(10), ui.dp(10))
            setOnClickListener { SettingsDialog(this@MainActivity, ui) { load() }.show() }
        })
        content.addView(header)

        content.addView(statusCard(m))
        content.addView(heroCard(m))
        if (m.pending.isNotEmpty()) {
            content.addView(sectionTitle("K potvrzení (${m.pending.size})"))
            for (t in m.pending.take(20)) content.addView(pendingCard(t, m.places))
        }
        content.addView(sectionTitle("Jízdy – ${Format.monthName(m.summary.month)}"))
        content.addView(tripsCard(m))
        content.addView(reportFooter(m))
    }

    private fun sectionTitle(s: String) = ui.text(s, 13f, ui.p.muted, bold = true).apply {
        setPadding(ui.dp(4), ui.dp(22), 0, 0)
        isAllCaps = true
        letterSpacing = 0.06f
    }

    private fun statusCard(m: Model): View {
        val p = ui.p
        val blocking = m.missing.firstOrNull { it.blocking }
        val card = ui.card(if (blocking != null) p.dangerSoft else p.card)
        val row = ui.horizontal()
        val (color, title, subtitle) = when {
            blocking != null -> Triple(p.danger, "Sledování nefunguje", blocking.title)
            m.state == TripDetector.State.RECORDING -> Triple(p.success, "Probíhá jízda · ${Format.km(m.currentKm)} km", "Měří se GPS, i se zamčeným telefonem.")
            m.state == TripDetector.State.PROBING -> Triple(p.success, "Sledování aktivní", "Zjišťuji, zda jde o jízdu autem…")
            m.state == null -> Triple(p.warn, "Spouštím sledování…", "Pokud tento stav trvá, restartujte telefon.")
            else -> Triple(p.success, "Sledování aktivní", "Jízdy se zaznamenávají automaticky. GPS se zapíná jen při jízdě.")
        }
        row.addView(ui.dot(color))
        row.addView(ui.text(title, 17f, p.text, bold = true))
        card.addView(row)
        card.addView(ui.text(subtitle, 14f, p.muted).apply { setPadding(ui.dp(20), ui.dp(4), 0, 0) })
        if (blocking != null) {
            card.addView(ui.space(12))
            card.addView(ui.button(blocking.action, true, p.danger) { fix(blocking) })
        }
        val minor = m.missing.filter { !it.blocking }
        if (!m.motionSensor && blocking == null) {
            card.addView(ui.divider())
            card.addView(ui.text("Telefon nemá senzor pohybu – používá se náhradní detekce, která může začátek jízdy zachytit později.", 13f, p.warn))
        }
        for (r in minor) {
            card.addView(ui.divider())
            val line = ui.horizontal()
            line.addView(ui.weight(ui.text(r.title, 13.5f, p.warn), 1f, 10))
            line.addView(ui.button(r.action, false, p.warn) { fix(r) })
            card.addView(line)
        }
        return card
    }

    private fun heroCard(m: Model): View {
        val p = ui.p
        val s = m.summary
        val card = ui.card(p.primarySoft)
        card.addView(ui.text(Format.monthName(s.month).uppercase(), 13f, p.primary, bold = true).apply { letterSpacing = 0.08f })
        val row = ui.horizontal().apply { gravity = Gravity.BOTTOM }
        row.addView(ui.text(Format.km(s.workM), 46f, p.text, bold = true))
        row.addView(ui.text(" km", 20f, p.muted, bold = true).apply { setPadding(0, 0, 0, ui.dp(8)) })
        card.addView(row)
        card.addView(ui.text("pracovních kilometrů · ${s.workCount} ${jizd(s.workCount)}", 14f, p.muted))
        card.addView(ui.space(10))
        val sub = ui.horizontal()
        sub.addView(ui.weight(ui.text("Soukromé: ${Format.km(s.privateM)} km", 13.5f, p.muted)))
        val pendingNow = s.pending.size
        sub.addView(ui.text(if (pendingNow > 0) "Nezařazené: ${Format.km(s.unclassifiedM)} km" else "Vše zařazeno ✓", 13.5f, if (pendingNow > 0) p.warn else p.success))
        card.addView(sub)
        return card
    }

    private fun jizd(n: Int) = when {
        n == 1 -> "jízda"
        n in 2..4 -> "jízdy"
        else -> "jízd"
    }

    private fun when_(t: Trip): String {
        val z = ZoneId.systemDefault()
        val d = Format.zdt(t.startTime, z)
        val day = arrayOf("po", "út", "st", "čt", "pá", "so", "ne")[d.dayOfWeek.value - 1]
        return "$day ${Format.shortDate(t.startTime, z)} · ${Format.time(t.startTime, z)}–${Format.time(t.endTime, z)}"
    }

    private fun route(t: Trip, places: Map<Long, Place>) =
        "${Notifications.placeLabel(t.startPlaceId?.let { places[it] })} → ${Notifications.placeLabel(t.endPlaceId?.let { places[it] })}"

    private fun pendingCard(t: Trip, places: Map<Long, Place>): View {
        val p = ui.p
        val card = ui.card()
        val top = ui.horizontal()
        top.addView(ui.weight(ui.text(when_(t), 14f, p.muted)))
        top.addView(ui.text("${Format.km(t.distanceM)} km", 17f, p.text, bold = true))
        card.addView(top)
        card.addView(ui.text(route(t, places), 15.5f, p.text, lines = 2).apply { setPadding(0, ui.dp(4), 0, ui.dp(12)) })
        card.setOnClickListener { TripDialog(this, ui, t, places) { load() }.show() }
        val buttons = ui.horizontal()
        val workFilled = t.suggestion == TripClass.WORK
        val privFilled = t.suggestion == TripClass.PRIVATE
        buttons.addView(ui.weight(ui.button(if (workFilled) "Pracovní (návrh)" else "Pracovní", workFilled, p.work) { classify(t, TripClass.WORK) }, 1f, 8))
        buttons.addView(ui.weight(ui.button(if (privFilled) "Soukromá (návrh)" else "Soukromá", privFilled, p.private) { classify(t, TripClass.PRIVATE) }))
        card.addView(buttons)
        return card
    }

    private fun classify(t: Trip, c: TripClass) {
        app.classify(t.id, c)
    }

    private fun tripsCard(m: Model): View {
        val p = ui.p
        val card = ui.card()
        val trips = m.summary.trips
        if (trips.isEmpty()) {
            card.addView(ui.text("Zatím žádné jízdy. Jakmile pojedete autem, jízda se zaznamená sama.", 14f, p.muted))
            return card
        }
        trips.take(100).forEachIndexed { i, t ->
            if (i > 0) card.addView(ui.divider())
            val row = ui.horizontal()
            val left = ui.vertical()
            left.addView(ui.text(when_(t), 13f, p.muted))
            left.addView(ui.text(route(t, m.places), 15f, p.text, lines = 1))
            if (t.gapCount > 0) left.addView(ui.text("Výpadek GPS ${Format.duration(t.gapMs)} – úsek nezapočten", 12f, p.warn))
            row.addView(ui.weight(left, 1f, 10))
            val right = ui.vertical().apply { gravity = Gravity.END }
            right.addView(ui.text("${Format.km(t.distanceM)} km", 15f, p.text, bold = true).apply { gravity = Gravity.END })
            val (label, color) = when (t.tripClass) {
                TripClass.WORK -> "Pracovní" to p.work
                TripClass.PRIVATE -> "Soukromá" to p.private
                TripClass.UNCLASSIFIED -> "Nezařazená" to p.warn
            }
            right.addView(ui.chip(label, color).apply {
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                    .apply { topMargin = ui.dp(4); gravity = Gravity.END }
            })
            row.addView(right)
            row.setOnClickListener { TripDialog(this, ui, t, m.places) { load() }.show() }
            row.setPadding(0, ui.dp(2), 0, ui.dp(2))
            card.addView(row)
        }
        return card
    }

    private fun reportFooter(m: Model): View {
        val p = ui.p
        val z = ZoneId.systemDefault()
        val box = ui.vertical().apply { setPadding(ui.dp(4), ui.dp(20), ui.dp(4), ui.dp(24)) }
        val waiting = m.reports.filter { it.status != ReportStatus.SENT }
        val lastSent = m.reports.filter { it.status == ReportStatus.SENT }.maxByOrNull { it.month }
        for (r in waiting) {
            val month = Format.monthName(YearMonth.parse(r.month))
            val reason = r.lastError?.let { " – $it" } ?: ""
            box.addView(ui.text("Report za $month čeká na odeslání$reason", 13f, p.warn))
            box.addView(ui.space(4))
        }
        if (lastSent != null) {
            box.addView(ui.text("Report za ${Format.monthName(YearMonth.parse(lastSent.month))} odeslán ${Format.dateTime(lastSent.sentAt, z)}.", 13f, p.muted))
        }
        box.addView(ui.text("Další report: ${Format.dateTime(m.nextReport, z)} (za ${Format.monthName(m.summary.month)}). Soukromé jízdy se zaměstnavateli neposílají.", 13f, p.muted))
        return box
    }

    // ------------------------------------------------------------------------------------ oprávnění

    private fun fix(r: Requirement) {
        when (r) {
            Requirement.LOCATION -> requestPermissions(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION), 1)
            Requirement.BACKGROUND_LOCATION -> AlertDialog.Builder(this)
                .setTitle("Poloha „Vždy“")
                .setMessage("Aby se jízdy zaznamenaly i se zamčeným telefonem, zvolte na další obrazovce „Povolit vždy“.\n\nSoukromé trasy zůstávají jen v telefonu a zaměstnavatel je nikdy nedostane.")
                .setPositiveButton("Pokračovat") { _, _ ->
                    if (Build.VERSION.SDK_INT >= 29) requestPermissions(arrayOf(Manifest.permission.ACCESS_BACKGROUND_LOCATION), 2)
                }
                .setNegativeButton("Zrušit", null).show()
            Requirement.NOTIFICATIONS -> if (Build.VERSION.SDK_INT >= 33) requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 3)
            Requirement.BATTERY -> open(Intent(SysSettings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName")))
            Requirement.GPS_OFF -> open(Intent(SysSettings.ACTION_LOCATION_SOURCE_SETTINGS))
            Requirement.EXACT_ALARM -> if (Build.VERSION.SDK_INT >= 31) open(Intent(SysSettings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, Uri.parse("package:$packageName")))
            Requirement.EMAIL -> SettingsDialog(this, ui) { load() }.show()
        }
    }

    private fun open(i: Intent) {
        try { startActivity(i) } catch (_: Exception) {
            try { startActivity(Intent(SysSettings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName"))) } catch (_: Exception) { }
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 2 && Build.VERSION.SDK_INT >= 30 && !Health.hasBackgroundLocation(this)) {
            // na Androidu 11+ může systém dialog přeskočit – otevřeme přímo nastavení aplikace
            open(Intent(SysSettings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
        }
        if (Health.canTrack(this)) TrackingService.start(this)
        load()
    }
}
