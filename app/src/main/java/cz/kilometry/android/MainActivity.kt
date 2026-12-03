package cz.kilometry.android

import android.Manifest
import android.app.Activity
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
import android.widget.LinearLayout
import android.widget.ScrollView
import cz.kilometry.R
import cz.kilometry.core.Engine
import cz.kilometry.core.AccountantMail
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
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId

/** Jediná obrazovka aplikace: stav, pracovní km za měsíc, jízdy k potvrzení a přehled jízd. */
class MainActivity : Activity() {

    private lateinit var ui: Ui
    private lateinit var content: LinearLayout
    private val app get() = App.get(this)
    private val listener: () -> Unit = { load() }
    private val refresher = Runnable { load() }

    private data class Model(
        val summary: MonthSummary,
        val pending: List<Trip>,
        val places: Map<Long, Place>,
        val reports: List<ReportRecord>,
        val nextReport: Long,
        val steps: List<Pair<Requirement, Boolean>>,
        val gpsOn: Boolean,
        val emailMissing: Boolean,
        val homeSet: Boolean,
        val state: TripDetector.State?,
        val currentKm: Double,
    ) {
        val setupDone get() = steps.all { it.second }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ui = Ui(this)
        val scroll = ScrollView(this).apply { setBackgroundColor(ui.p.bg); isFillViewport = true; isVerticalScrollBarEnabled = false }
        content = ui.vertical().apply { setPadding(ui.dp(18), ui.dp(8), ui.dp(18), ui.dp(28)) }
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
        styleSystemBars()
    }

    /** Barvy systémových lišt – až po setContentView (dříve okno neexistuje). */
    @Suppress("DEPRECATION")
    private fun styleSystemBars() {
        window.statusBarColor = android.graphics.Color.TRANSPARENT
        window.navigationBarColor = ui.p.bg
        if (Build.VERSION.SDK_INT >= 30) {
            window.setDecorFitsSystemWindows(false)
            val mask = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
            window.insetsController?.setSystemBarsAppearance(if (ui.p.dark) 0 else mask, mask)
        } else {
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
            val frozen = store.reports().map { it.month }.toSet()
            val pending = store.unclassifiedTrips(now - Engine.RECLASSIFY_WINDOW_MS)
                .filter { YearMonth.from(Instant.ofEpochMilli(it.startTime).atZone(z)).toString() !in frozen }
                .sortedByDescending { it.startTime }
            val svc = TrackingService.instance
            val m = Model(
                summary, pending, store.places().associateBy { it.id }, store.reports(),
                ReportSchedule.nextRun(Instant.ofEpochMilli(now).atZone(z)).toInstant().toEpochMilli(),
                Health.setupSteps(this), Health.gpsEnabled(this), Health.emailMissing(this),
                store.places().any { it.type == cz.kilometry.core.PlaceType.HOME && it.typeConfirmed },
                svc?.engine?.detector?.state, svc?.engine?.currentDistanceM ?: 0.0,
            )
            runOnUiThread { if (!isFinishing) render(m) }
        }
    }

    // ------------------------------------------------------------------------------------ vykreslení

    private fun render(m: Model) {
        content.removeAllViews()
        content.removeCallbacks(refresher)
        if (m.state == TripDetector.State.RECORDING || m.state == TripDetector.State.PROBING || m.state == TripDetector.State.PAUSED || (m.state == null && m.setupDone)) {
            content.postDelayed(refresher, 5_000)
        }
        content.addView(header())
        content.addView(hero(m))
        if (!m.setupDone) content.addView(setupCard(m))
        else if (!m.gpsOn) content.addView(gpsCard())
        else if (!m.homeSet) content.addView(homeCard())
        if (m.pending.isNotEmpty()) {
            content.addView(ui.title(if (m.pending.size == 1) "Byla to pracovní jízda?" else "Byly to pracovní jízdy?"))
            for (t in m.pending.take(20)) content.addView(pendingCard(t, m.places))
        }
        content.addView(ui.title("Jízdy v ${Words.monthLocative(m.summary.month)}"))
        content.addView(tripsCard(m))
        content.addView(reportCard(m))
        content.addView(ui.text("Soukromé jízdy nikomu neposíláme. Zůstávají jen ve vašem telefonu.", 13f, ui.p.muted).apply {
            gravity = Gravity.CENTER; layoutParams = ui.lp(top = 18)
        })
    }

    private fun header(): View {
        val row = ui.horizontal().apply { layoutParams = ui.lp(top = 8) }
        val col = ui.vertical()
        col.addView(ui.text(Words.today(LocalDate.now()), 14f, ui.p.muted, bold = true))
        col.addView(ui.text("Pracovní kilometry", 26f, ui.p.text, bold = true))
        row.addView(ui.weight(col))
        row.addView(ui.iconButton(R.drawable.ic_settings, "Nastavení", ui.p.muted) { SettingsSheet(this, ui) { load() }.show() })
        return row
    }

    private fun hero(m: Model): View {
        val p = ui.p
        val s = m.summary
        val card = ui.card(p.hero, padDp = 22, topDp = 18)
        val top = ui.horizontal()
        top.addView(ui.weight(ui.text(Format.monthName(s.month).replaceFirstChar { it.uppercase() }, 15f, p.heroMuted, bold = true)))
        val (label, dot) = when {
            !m.setupDone -> "Nastavení nedokončeno" to p.danger
            !m.gpsOn -> "Poloha vypnutá" to p.danger
            m.state == TripDetector.State.RECORDING -> "Jedete · ${Format.km(m.currentKm)} km" to 0xFF4ADE80.toInt()
            m.state == TripDetector.State.PAUSED -> "Stojíte · jízda pokračuje" to 0xFFFBBF24.toInt()
            m.state == TripDetector.State.PROBING -> "Zjišťuji, jestli jedete…" to 0xFF4ADE80.toInt()
            m.state == null -> "Spouštím…" to 0xFFFBBF24.toInt()
            else -> "Vše funguje" to 0xFF4ADE80.toInt()
        }
        top.addView(ui.pill(label, p.heroText, 0x26FFFFFF, dot))
        card.addView(top)
        val num = ui.horizontal().apply { gravity = Gravity.BOTTOM; layoutParams = ui.lp(top = 14) }
        num.addView(ui.text(Format.km(s.workM), 54f, p.heroText, bold = true).apply { includeFontPadding = false })
        num.addView(ui.text(" km", 22f, p.heroMuted, bold = true).apply { setPadding(0, 0, 0, ui.dp(6)) })
        card.addView(num)
        card.addView(ui.text("pracovních kilometrů tento měsíc", 15f, p.heroMuted))
        card.addView(View(this).apply { setBackgroundColor(0x33FFFFFF); layoutParams = ui.lp(h = 1, top = 18, bottom = 14) })
        val stats = ui.horizontal()
        fun stat(value: String, label: String) = ui.vertical().apply {
            addView(ui.text(value, 19f, p.heroText, bold = true))
            addView(ui.text(label, 13f, p.heroMuted))
        }
        stats.addView(ui.weight(stat("${s.workCount}", Words.trips(s.workCount, "pracovní"))))
        stats.addView(ui.weight(stat("${Format.km(s.privateM)} km", "soukromě")))
        stats.addView(ui.weight(stat("${m.pending.size}", "čeká na odpověď")))
        card.addView(stats)
        return card
    }

    private fun setupCard(m: Model): View {
        val p = ui.p
        val card = ui.card(topDp = 14)
        val left = m.steps.count { !it.second }
        card.addView(ui.text("Dokončete nastavení", 19f, p.text, bold = true))
        card.addView(ui.text("Zbývá ${Words.steps(left)}. Zabere to minutu – pak už nemusíte nic dělat.", 15f, p.muted).apply { layoutParams = ui.lp(top = 4, bottom = 8) })
        val next = m.steps.firstOrNull { !it.second }?.first
        m.steps.forEachIndexed { i, (r, done) ->
            val row = ui.horizontal().apply { layoutParams = ui.lp(top = 10); gravity = Gravity.TOP }
            row.addView(
                if (done) ui.badge(R.drawable.ic_check, p.success, p.successSoft, 34)
                else ui.text("${i + 1}", 15f, if (r == next) p.onPrimary else p.muted, bold = true).apply {
                    gravity = Gravity.CENTER
                    background = ui.rounded(if (r == next) p.primary else p.neutralSoft, 17)
                    layoutParams = LinearLayout.LayoutParams(ui.dp(34), ui.dp(34))
                }
            )
            val col = ui.vertical().apply { setPadding(ui.dp(14), ui.dp(6), 0, 0) }
            col.addView(ui.text(r.title, 16f, if (done) p.muted else p.text, bold = true))
            if (r == next) col.addView(ui.text(r.text, 14.5f, p.muted).apply { layoutParams = ui.lp(top = 2) })
            row.addView(ui.weight(col))
            card.addView(row)
        }
        if (next != null) card.addView(ui.button(next.action) { fix(next) }.apply { layoutParams = ui.lp(top = 18) })
        return card
    }

    private fun homeCard(): View {
        val p = ui.p
        val card = ui.card(topDp = 14)
        val row = ui.horizontal().apply { gravity = Gravity.TOP }
        row.addView(ui.badge(R.drawable.ic_home, p.primary, p.primarySoft))
        val col = ui.vertical().apply { setPadding(ui.dp(14), 0, 0, 0) }
        col.addView(ui.text("Uložte si domov", 17f, p.text, bold = true))
        col.addView(ui.text("Až budete doma, klepněte na tlačítko. Cesty z domova na stavbu a zpět se pak budou počítat samy.", 14.5f, p.muted).apply { layoutParams = ui.lp(top = 2) })
        row.addView(ui.weight(col))
        card.addView(row)
        lateinit var btn: android.widget.TextView
        btn = ui.button("Jsem teď doma – uložit") {
            btn.text = "Zjišťuji polohu…"
            btn.isEnabled = false
            HomeLocator.locate(this) { loc ->
                if (loc != null) {
                    app.setHome(loc.latitude, loc.longitude)
                    btn.text = "Domov uložen"
                } else {
                    btn.isEnabled = true
                    btn.text = "Nepodařilo se – zkuste to venku"
                }
            }
        }.apply { layoutParams = ui.lp(top = 14) }
        card.addView(btn)
        return card
    }

    private fun gpsCard(): View {
        val p = ui.p
        val card = ui.card(p.dangerSoft, topDp = 14)
        val row = ui.horizontal()
        row.addView(ui.icon(R.drawable.ic_warning, p.danger, 24))
        row.addView(ui.text(Requirement.GPS_OFF.title, 17f, p.text, bold = true).apply { setPadding(ui.dp(12), 0, 0, 0) })
        card.addView(row)
        card.addView(ui.text(Requirement.GPS_OFF.text, 15f, p.text).apply { layoutParams = ui.lp(top = 6) })
        card.addView(ui.button(Requirement.GPS_OFF.action, Btn.DANGER) { fix(Requirement.GPS_OFF) }.apply { layoutParams = ui.lp(top = 14) })
        return card
    }

    private fun pendingCard(t: Trip, places: Map<Long, Place>): View {
        val p = ui.p
        val card = ui.card(topDp = 12)
        val top = ui.horizontal().apply { gravity = Gravity.TOP }
        top.addView(ui.badge(R.drawable.ic_help, p.warn, p.warnSoft))
        val col = ui.vertical().apply { setPadding(ui.dp(14), 0, ui.dp(8), 0) }
        col.addView(ui.text(route(t, places), 16.5f, p.text, bold = true, lines = 2))
        col.addView(ui.text(Words.whenShort(t), 14f, p.muted).apply { layoutParams = ui.lp(top = 2) })
        if (t.suggestion != TripClass.UNCLASSIFIED) {
            col.addView(ui.text(if (t.suggestion == TripClass.WORK) "Nejspíš pracovní" else "Nejspíš soukromá", 13.5f, p.primary, bold = true).apply { layoutParams = ui.lp(top = 4) })
        }
        top.addView(ui.weight(col))
        top.addView(ui.text("${Format.km(t.distanceM)} km", 19f, p.text, bold = true))
        top.setOnClickListener { TripSheet(this, ui, t, places) { load() }.show() }
        card.addView(top)
        val buttons = ui.horizontal().apply { layoutParams = ui.lp(top = 16) }
        buttons.addView(ui.weight(ui.button("Pracovní", Btn.PRIMARY) { app.classify(t.id, TripClass.WORK) }, 1f, 10))
        buttons.addView(ui.weight(ui.button("Soukromá", Btn.TONAL) { app.classify(t.id, TripClass.PRIVATE) }))
        card.addView(buttons)
        return card
    }

    private fun route(t: Trip, places: Map<Long, Place>) =
        "${Notifications.placeLabel(t.startPlaceId?.let { places[it] })} → ${Notifications.placeLabel(t.endPlaceId?.let { places[it] })}"

    private fun tripsCard(m: Model): View {
        val p = ui.p
        val card = ui.card(padDp = 6, topDp = 12)
        val trips = m.summary.trips
        if (trips.isEmpty()) {
            val box = ui.vertical(22).apply { gravity = Gravity.CENTER_HORIZONTAL }
            box.addView(ui.badge(R.drawable.ic_car, p.primary, p.primarySoft, 56))
            box.addView(ui.text("Zatím žádné jízdy", 17f, p.text, bold = true).apply { layoutParams = ui.lp(ViewGroup.LayoutParams.WRAP_CONTENT, top = 12) })
            box.addView(ui.text("Až pojedete autem, jízda se zapíše sama. Nemusíte nic zapínat.", 15f, p.muted).apply {
                gravity = Gravity.CENTER; layoutParams = ui.lp(top = 4)
            })
            card.addView(box)
            return card
        }
        val z = ZoneId.systemDefault()
        var lastDay: LocalDate? = null
        trips.take(100).forEach { t ->
            val day = Format.zdt(t.startTime, z).toLocalDate()
            if (day != lastDay) {
                card.addView(ui.text(Words.dayHeader(day), 13.5f, p.muted, bold = true).apply { setPadding(ui.dp(14), ui.dp(if (lastDay == null) 10 else 18), 0, ui.dp(4)) })
                lastDay = day
            }
            val row = ui.horizontal().apply {
                setPadding(ui.dp(12), ui.dp(10), ui.dp(14), ui.dp(10))
                background = android.graphics.drawable.RippleDrawable(android.content.res.ColorStateList.valueOf(0x14000000), null, ui.rounded(0xFFFFFFFF.toInt(), 14))
                setOnClickListener { TripSheet(this@MainActivity, ui, t, m.places) { load() }.show() }
            }
            val (icon, fg, bg, word) = when (t.tripClass) {
                TripClass.WORK -> Quad(R.drawable.ic_work, p.primary, p.primarySoft, "pracovní")
                TripClass.PRIVATE -> Quad(R.drawable.ic_home, p.muted, p.neutralSoft, "soukromá")
                TripClass.UNCLASSIFIED -> Quad(R.drawable.ic_help, p.warn, p.warnSoft, "čeká na odpověď")
            }
            row.addView(ui.badge(icon, fg, bg, 40))
            val col = ui.vertical().apply { setPadding(ui.dp(12), 0, ui.dp(8), 0) }
            col.addView(ui.text(route(t, m.places), 15.5f, p.text, bold = true, lines = 1))
            val sub = "${Format.time(t.startTime, z)} – ${Format.time(t.endTime, z)} · $word"
            col.addView(ui.text(sub, 13.5f, if (t.tripClass == TripClass.UNCLASSIFIED) p.warn else p.muted, lines = 1))
            if (t.gapCount > 0) col.addView(ui.text("Chvíli nebyl signál GPS", 12.5f, p.warn))
            row.addView(ui.weight(col))
            row.addView(ui.text("${Format.km(t.distanceM)} km", 16f, p.text, bold = true))
            card.addView(row)
        }
        return card
    }

    private data class Quad(val a: Int, val b: Int, val c: Int, val d: String)

    private fun reportCard(m: Model): View {
        val p = ui.p
        val z = ZoneId.systemDefault()
        val card = ui.card(topDp = 26)
        val row = ui.horizontal().apply { gravity = Gravity.TOP }
        row.addView(ui.badge(R.drawable.ic_send, p.primary, p.primarySoft))
        val col = ui.vertical().apply { setPadding(ui.dp(14), 0, 0, 0) }
        col.addView(ui.text("Přehled pro zaměstnavatele", 17f, p.text, bold = true))
        val waiting = m.reports.filter { it.status != ReportStatus.SENT }.distinctBy { it.month.take(7) }
        val lastSent = m.reports.filter { it.status == ReportStatus.SENT && !AccountantMail.isAccountant(it.month) }.maxByOrNull { it.month }
        for (r in waiting) {
            col.addView(ui.text("Přehled za ${Words.monthAccusative(AccountantMail.monthOf(r.month))} zatím neodešel. ${Settings.plainError(r.lastError)}", 14.5f, p.warn).apply { layoutParams = ui.lp(top = 4) })
        }
        if (lastSent != null) {
            val t = Format.zdt(lastSent.sentAt, z)
            col.addView(ui.text("Přehled za ${Words.monthAccusative(AccountantMail.monthOf(lastSent.month))} odešel ${t.dayOfMonth}. ${t.monthValue}. v ${Format.time(lastSent.sentAt, z)}.", 14.5f, p.muted).apply { layoutParams = ui.lp(top = 4) })
        }
        val next = Format.zdt(m.nextReport, z)
        col.addView(ui.text("Další odejde sám ${next.dayOfMonth}. ${Words.monthGenitive(next.monthValue)} v 7 ráno.", 14.5f, p.muted).apply { layoutParams = ui.lp(top = 4) })
        row.addView(ui.weight(col))
        card.addView(row)
        return card
    }

    // ------------------------------------------------------------------------------------ oprávnění

    private fun fix(r: Requirement) {
        when (r) {
            Requirement.LOCATION -> requestPermissions(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION), 1)
            Requirement.BACKGROUND_LOCATION -> if (Build.VERSION.SDK_INT >= 29) requestPermissions(arrayOf(Manifest.permission.ACCESS_BACKGROUND_LOCATION), 2)
            Requirement.NOTIFICATIONS -> if (Build.VERSION.SDK_INT >= 33) requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 3)
            Requirement.BATTERY -> open(Intent(SysSettings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName")))
            Requirement.GPS_OFF -> open(Intent(SysSettings.ACTION_LOCATION_SOURCE_SETTINGS))
            Requirement.EMAIL -> {}
        }
    }

    private fun open(i: Intent) {
        try { startActivity(i) } catch (_: Exception) {
            try { startActivity(Intent(SysSettings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName"))) } catch (_: Exception) { }
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        val denied = grantResults.isEmpty() || grantResults.any { it != android.content.pm.PackageManager.PERMISSION_GRANTED }
        if (denied && (requestCode == 2 || !shouldShowRequestPermissionRationale(permissions.firstOrNull() ?: ""))) {
            // systém už se znovu neptá – otevřeme rovnou nastavení aplikace
            open(Intent(SysSettings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
        }
        if (Health.canTrack(this)) TrackingService.start(this)
        load()
    }
}

/** České tvary slov pro texty v aplikaci. */
object Words {
    private val GEN = arrayOf("ledna", "února", "března", "dubna", "května", "června", "července", "srpna", "září", "října", "listopadu", "prosince")
    private val LOC = arrayOf("lednu", "únoru", "březnu", "dubnu", "květnu", "červnu", "červenci", "srpnu", "září", "říjnu", "listopadu", "prosinci")
    private val DAYS = arrayOf("Pondělí", "Úterý", "Středa", "Čtvrtek", "Pátek", "Sobota", "Neděle")

    fun monthGenitive(m: Int) = GEN[m - 1]
    fun monthLocative(m: YearMonth) = LOC[m.monthValue - 1]
    fun monthAccusative(m: YearMonth) = Format.MONTHS[m.monthValue - 1]
    fun today(d: LocalDate) = "${DAYS[d.dayOfWeek.value - 1]} ${d.dayOfMonth}. ${GEN[d.monthValue - 1]}"

    fun dayHeader(d: LocalDate): String {
        val now = LocalDate.now()
        return when (d) {
            now -> "Dnes"
            now.minusDays(1) -> "Včera"
            else -> "${DAYS[d.dayOfWeek.value - 1]} ${d.dayOfMonth}. ${d.monthValue}."
        }
    }

    fun whenShort(t: Trip): String {
        val z = ZoneId.systemDefault()
        val d = Format.zdt(t.startTime, z).toLocalDate()
        val day = when (d) {
            LocalDate.now() -> "Dnes"
            LocalDate.now().minusDays(1) -> "Včera"
            else -> "${DAYS[d.dayOfWeek.value - 1]} ${d.dayOfMonth}. ${d.monthValue}."
        }
        return "$day · ${Format.time(t.startTime, z)} – ${Format.time(t.endTime, z)}"
    }

    fun trips(n: Int, adj: String) = when {
        n == 1 -> "$adj jízda"
        n in 2..4 -> "${adj.removeSuffix("í")}í jízdy"
        else -> "${adj.removeSuffix("í")}ích jízd"
    }

    fun steps(n: Int) = when (n) {
        1 -> "1 krok"
        in 2..4 -> "$n kroky"
        else -> "$n kroků"
    }
}
