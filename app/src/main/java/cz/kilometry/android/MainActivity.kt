package cz.kilometry.android

import android.Manifest
import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.app.Activity
import android.content.Intent
import android.content.res.ColorStateList
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings as SysSettings
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import cz.kilometry.R
import cz.kilometry.core.AccountantMail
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
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId

/**
 * Hlavní obrazovka: tři plochy bez posouvání nahoru/dolů, mezi kterými se přejíždí prstem
 * (nebo klepnutím na spodní lištu):
 *  1. Přehled  – kilometry za měsíc a vždy jen JEDNA věc, kterou je teď potřeba udělat,
 *  2. Jízdy    – seznam jízd; když se nevejde, pokračuje na další ploše vpravo,
 *  3. Odesílání – kdy a kam odejde přehled a co se posílá.
 */
class MainActivity : Activity() {

    private lateinit var ui: Ui
    private lateinit var pager: Pager
    private lateinit var tabBar: LinearLayout
    private val tabs = ArrayList<TabViews>()
    private val app get() = App.get(this)
    private val listener: () -> Unit = { load() }
    private val refresher = Runnable { load() }

    /** Klíče ploch v pořadí: "home", "trips#0", "trips#1", …, "send". */
    private var keys: List<String> = listOf("home")
    private var pageKey = "home"
    private var last: Model? = null
    private var deferred: Model? = null
    private var renderedHeight = 0
    private var lastAction: String? = null
    private lateinit var snack: LinearLayout
    private val hideSnack = Runnable { snack.animate().alpha(0f).translationY(ui.dp(16).toFloat()).setDuration(200).withEndAction { snack.visibility = View.GONE }.start() }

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
        val employee: String,
        /** nepojmenované místo, kam vedla pracovní jízda – zeptáme se na název akce */
        val toName: Pair<Place, Trip>?,
    ) {
        val setupDone get() = steps.all { it.second }
        val driving get() = state == TripDetector.State.RECORDING || state == TripDetector.State.PAUSED
    }

    private enum class Tab(val label: String, val icon: Int) {
        HOME("Přehled", R.drawable.ic_dashboard),
        TRIPS("Jízdy", R.drawable.ic_car),
        SEND("Odesílání", R.drawable.ic_send),
    }

    private class TabViews(val tab: Tab, val pill: View, val icon: ImageView, val label: TextView, val badge: TextView)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ui = Ui(this)
        pageKey = savedInstanceState?.getString("page") ?: "home"
        val root = ui.vertical().apply { setBackgroundColor(ui.p.bg) }
        pager = Pager(this)
        pager.onPageChanged = { i -> pageKey = keys.getOrElse(i) { "home" }; paintTabs() }
        pager.onSettled = { deferred?.let { deferred = null; render(it) } }
        pager.addOnLayoutChangeListener { _, _, top, _, bottom, _, _, _, _ ->
            // výška ploch je známá až po rozvržení – podle ní se určí, kolik jízd se vejde na jednu plochu
            if (bottom - top != renderedHeight) last?.let { m -> pager.post { render(m) } }
        }
        val frame = FrameLayout(this)
        frame.addView(pager, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        snack = buildSnack()
        frame.addView(snack, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM).apply {
            setMargins(ui.dp(16), 0, ui.dp(16), ui.dp(12))
        })
        root.addView(frame, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        tabBar = buildTabBar()
        root.addView(tabBar)
        root.setOnApplyWindowInsetsListener { v, insets ->
            val (top, bottom) = if (Build.VERSION.SDK_INT >= 30) {
                val i = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
                i.top to i.bottom
            } else {
                @Suppress("DEPRECATION")
                insets.systemWindowInsetTop to insets.systemWindowInsetBottom
            }
            v.setPadding(0, top, 0, 0)
            tabBar.setPadding(ui.dp(8), 0, ui.dp(8), bottom + ui.dp(6))
            insets
        }
        setContentView(root)
        styleSystemBars()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString("page", pageKey)
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        // zpět z jiné plochy vede nejdřív na Přehled
        if (pager.current != 0) goTo("home") else @Suppress("DEPRECATION") super.onBackPressed()
    }

    /** Barvy systémových lišt – až po setContentView (dříve okno neexistuje). */
    @Suppress("DEPRECATION")
    private fun styleSystemBars() {
        window.statusBarColor = android.graphics.Color.TRANSPARENT
        window.navigationBarColor = ui.p.card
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
        Celebrate.check(this)
        load()
    }

    override fun onPause() {
        app.removeListener(listener)
        pager.removeCallbacks(refresher)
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
            val allPlaces = store.places().associateBy { it.id }
            val toName = summary.trips.asSequence().filter { it.tripClass == TripClass.WORK }.mapNotNull { t ->
                listOfNotNull(t.endPlaceId, t.startPlaceId).map { allPlaces[it] }.firstOrNull { Notifications.needsName(it) }?.let { it to t }
            }.firstOrNull()
            val m = Model(
                summary, pending, store.places().associateBy { it.id }, store.reports(),
                ReportSchedule.nextRun(Instant.ofEpochMilli(now).atZone(z)).toInstant().toEpochMilli(),
                Health.setupSteps(this), Health.gpsEnabled(this), Health.emailMissing(this),
                store.places().any { it.type == cz.kilometry.core.PlaceType.HOME && it.typeConfirmed },
                svc?.engine?.detector?.state, svc?.engine?.currentDistanceM ?: 0.0,
                store.get(cz.kilometry.core.Keys.EMPLOYEE) ?: Settings.DEFAULT_EMPLOYEE, toName,
            )
            runOnUiThread { if (!isFinishing) render(m) }
        }
    }

    // ------------------------------------------------------------------------------------ plochy

    private fun render(m: Model) {
        last = m
        // během přejíždění prstem se nic nepřekresluje – počká se, až se plochy zastaví
        if (pager.isBusy) { deferred = m; return }
        pager.removeCallbacks(refresher)
        if (m.state == TripDetector.State.RECORDING || m.state == TripDetector.State.PROBING || m.state == TripDetector.State.PAUSED || (m.state == null && m.setupDone)) {
            pager.postDelayed(refresher, 5_000)
        }
        renderedHeight = pager.height
        val pages = ArrayList<Pair<String, View>>()
        pages += "home" to homePage(m)
        tripsPages(m).forEachIndexed { i, v -> pages += "trips#$i" to v }
        pages += "send" to sendPage(m)
        keys = pages.map { it.first }
        pager.removeAllViews()
        for ((_, v) in pages) pager.addView(v)
        var idx = keys.indexOf(pageKey)
        if (idx < 0 && pageKey.startsWith("trips")) idx = keys.indexOfLast { it.startsWith("trips") }
        if (idx < 0) idx = 0
        pager.setPage(idx, smooth = false)
        pageKey = keys[idx]
        paintTabs()
    }

    private fun goTo(key: String) {
        val i = keys.indexOf(key).takeIf { it >= 0 } ?: return
        pager.setPage(i)
    }

    private fun tabOf(key: String) = when {
        key.startsWith("trips") -> Tab.TRIPS
        key == "send" -> Tab.SEND
        else -> Tab.HOME
    }

    /** Výška plochy v dp (před prvním rozvržením odhad z displeje). */
    private fun pageHeightDp(): Float {
        val d = resources.displayMetrics
        val px = if (pager.height > 0) pager.height else d.heightPixels - ui.dp(150)
        return px / d.density
    }

    /** Plocha: obsah se vejde na displej; jen u extrémně malého displeje nebo obřího písma ho jde posunout. */
    private fun page(): Pair<View, LinearLayout> {
        val col = ui.vertical().apply { setPadding(ui.dp(20), ui.dp(8), ui.dp(20), ui.dp(14)) }
        val sv = ScrollView(this).apply {
            isFillViewport = true
            isVerticalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
            addView(col, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        return sv to col
    }

    private fun flex(minDp: Int = 12) = View(this).apply {
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
        minimumHeight = ui.dp(minDp)
    }

    private fun header(over: String, title: String, right: View? = null): View {
        val p = ui.p
        val row = ui.horizontal().apply { layoutParams = ui.lp(top = 6) }
        val col = ui.vertical()
        col.addView(ui.caption(over))
        // velikost podle délky (automatické zmenšování se ve váženém řádku nechová spolehlivě);
        // dlouhé přání k narozeninám se vejde na jeden řádek v úzkém řezu písma
        val (tsize, cond) = when {
            title.length <= 16 -> 29f to false
            title.length <= 26 -> 23f to false
            title.length <= 36 -> 19f to true
            else -> 15f to true
        }
        col.addView(ui.text(title, tsize, p.text, bold = true, lines = 1).apply {
            if (cond) typeface = ui.condensed
            layoutParams = ui.lp(top = 0)
        })
        row.addView(ui.weight(col, endDp = 12))
        if (right != null) row.addView(right)
        return row
    }

    // ------------------------------------------------------------------------------------ 1. Přehled

    private fun homePage(m: Model): View {
        val (root, col) = page()
        // malý displej: menší tachometr a odkaz na odesílání jen když není nic jiného na práci
        val compact = pageHeightDp() < 640
        col.addView(header(Words.today(LocalDate.now()), cz.kilometry.core.Celebrations.greeting(m.employee, LocalDate.now(), Settings.birthday()),
            ui.iconButton(R.drawable.ic_settings, "Nastavení", ui.p.muted) { SettingsSheet(this, ui) { load() }.show() }))
        col.addView(hero(m, compact, roomy = pageHeightDp() > 700))
        val calm = m.setupDone && m.gpsOn && !m.driving && m.pending.isEmpty() && m.homeSet && m.toName == null
        val (key, action) = when {
            !m.setupDone -> "setup${m.steps.count { it.second }}" to setupCard(m)
            !m.gpsOn -> "gps" to gpsCard()
            m.driving -> "live" to liveCard(m)
            m.pending.isNotEmpty() -> "trip${m.pending.first().id}" to pendingCard(m)
            m.toName != null -> "name${m.toName.first.id}" to nameCard(m, m.toName.first, m.toName.second)
            !m.homeSet -> "home" to homeCard()
            else -> "done" to doneCard(m, showLast = !compact)
        }
        col.addView(action)
        // když se karta vymění (např. po odpovědi), nová jemně vyjede – je jasné, že se něco stalo
        if (lastAction != null && lastAction != key) {
            action.alpha = 0f
            action.translationY = ui.dp(14).toFloat()
            action.animate().alpha(1f).translationY(0f).setStartDelay(60).setDuration(280).start()
        }
        lastAction = key
        if (!compact || calm) col.addView(reportRow(m))
        col.addView(flex())
        return root
    }

    /**
     * Tachometr: kilometry jako na počítadle v autě – číslice v okénkách, desetiny v oranžovém
     * okénku, úvodní nuly ztlumené. Podpisový prvek aplikace.
     */
    private fun hero(m: Model, compact: Boolean, roomy: Boolean): View {
        val p = ui.p
        val s = m.summary
        val vpad = if (compact) 14 else if (roomy) 22 else 18
        val card = ui.vertical().apply {
            background = ui.rounded(p.hero, 18, if (p.dark) p.outline else null)
            setPadding(ui.dp(20), ui.dp(vpad), ui.dp(20), ui.dp(vpad))
            layoutParams = ui.lp(top = 14)
        }
        val top = ui.horizontal()
        top.addView(ui.weight(ui.text("Pracovně najeto", 15f, p.heroMuted, lines = 1).apply { typeface = ui.medium }, endDp = 8))
        top.addView(ui.text(Format.monthName(s.month).replaceFirstChar { it.uppercase() }, 15f, p.heroMuted, lines = 1))
        card.addView(top)

        val tenths = Math.round(s.workM / 100.0)
        val whole = (tenths / 10).toString().padStart(4, '0')
        val firstSig = whole.indexOfFirst { it != '0' }.let { if (it < 0) whole.length - 1 else it }
        val cellW = if (compact) 34 else if (roomy) 46 else 40
        val cellH = if (compact) 48 else if (roomy) 68 else 58
        val digitSp = if (compact) 36f else if (roomy) 52f else 44f
        val odo = ui.horizontal().apply {
            gravity = Gravity.BOTTOM
            layoutParams = ui.lp(top = if (compact) 10 else if (roomy) 18 else 14)
            contentDescription = "${Format.km(s.workM)} kilometrů pracovně"
        }
        fun cell(ch: Char, bg: Int, fg: Int, gapDp: Int) = ui.tabular(ui.text(ch.toString(), digitSp, fg, lines = 1)).apply {
            typeface = ui.condensed
            includeFontPadding = false
            gravity = Gravity.CENTER
            background = ui.rounded(bg, 6)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            layoutParams = LinearLayout.LayoutParams(ui.dp(cellW), ui.dp(cellH)).apply { marginEnd = ui.dp(gapDp) }
        }
        whole.forEachIndexed { i, ch ->
            odo.addView(cell(ch, p.heroCell, if (i < firstSig) 0x47F4F2ED else p.heroText, if (i == whole.length - 1) 10 else 4))
        }
        odo.addView(cell(('0' + (tenths % 10).toInt()), p.heroText, p.hero, 0))
        odo.addView(ui.text("km", if (compact) 17f else if (roomy) 21f else 19f, p.heroMuted, lines = 1).apply {
            typeface = ui.semibold
            setPadding(ui.dp(10), 0, 0, ui.dp(2))
        })
        card.addView(odo)

        val (label, dot) = when {
            !m.setupDone -> "Ještě nastavit" to 0xFFFBBF24.toInt()
            !m.gpsOn -> "Poloha v telefonu je vypnutá" to 0xFFF97066.toInt()
            m.state == TripDetector.State.RECORDING -> "Jedete – jízda se zapisuje" to p.live
            m.state == TripDetector.State.PAUSED -> "Stojíte – jízda pokračuje" to 0xFFFBBF24.toInt()
            m.state == TripDetector.State.PROBING -> "Zjišťuji, jestli jedete" to p.live
            m.state == null -> "Spouštím…" to 0xFFFBBF24.toInt()
            else -> "Vše funguje" to p.live
        }
        val status = ui.horizontal().apply { layoutParams = ui.lp(top = if (compact) 12 else if (roomy) 20 else 16) }
        val d = View(this).apply {
            background = ui.oval(dot)
            layoutParams = LinearLayout.LayoutParams(ui.dp(8), ui.dp(8)).apply { marginEnd = ui.dp(10) }
        }
        if (m.driving) pulse(d)
        status.addView(d)
        status.addView(ui.weight(ui.text(label, 15f, p.heroText, lines = 1).apply { typeface = ui.medium }))
        card.addView(status)
        return card
    }

    /** Karta pro „co je teď potřeba“. */
    private fun actionCard(bg: Int = ui.p.card) = ui.card(bg, padDp = 18, topDp = 12)

    /** Malý nadpis nad kartou: co to je, vpravo případně počítadlo. */
    private fun kicker(left: String, right: String? = null, color: Int = ui.p.muted): View {
        val row = ui.horizontal()
        row.addView(ui.weight(ui.caption(left, color), endDp = 8))
        if (right != null) row.addView(ui.caption(right))
        return row
    }

    /** Nastavení: průběh v proužcích a jen JEDEN aktuální krok s tlačítkem – nic víc. */
    private fun setupCard(m: Model): View {
        val p = ui.p
        val card = actionCard()
        val total = m.steps.size
        val done = m.steps.count { it.second }
        val next = m.steps.firstOrNull { !it.second }?.first ?: return card
        card.addView(kicker("Dokončete nastavení", "Krok ${done + 1} z $total", p.accentText))
        val bars = ui.horizontal().apply { layoutParams = ui.lp(top = 10) }
        for (i in 0 until total) bars.addView(View(this).apply {
            background = ui.rounded(if (i < done) p.primary else if (i == done) p.accent else p.outline, 2)
        }, LinearLayout.LayoutParams(0, ui.dp(4), 1f).apply { if (i < total - 1) marginEnd = ui.dp(5) })
        card.addView(bars)
        card.addView(ui.one(next.title, 22f, p.text, bold = true).apply { layoutParams = ui.lp(top = 16) })
        card.addView(ui.text(next.text, 15f, p.muted).apply { layoutParams = ui.lp(top = 4) })
        card.addView(ui.button(next.action) { fix(next) }.apply { layoutParams = ui.lp(top = 16) })
        return card
    }

    private fun gpsCard(): View {
        val p = ui.p
        val card = actionCard(p.dangerSoft)
        card.addView(kicker("Jízdy se nezapisují", color = p.danger))
        card.addView(ui.one(Requirement.GPS_OFF.title, 21f, p.text, bold = true).apply { layoutParams = ui.lp(top = 6) })
        card.addView(ui.text(Requirement.GPS_OFF.text, 15f, p.text).apply { layoutParams = ui.lp(top = 4) })
        card.addView(ui.button(Requirement.GPS_OFF.action, Btn.DANGER) { fix(Requirement.GPS_OFF) }.apply { layoutParams = ui.lp(top = 16) })
        return card
    }

    /** Během jízdy se na nic neptáme – jen klidně ukážeme, že se jízda zapisuje. */
    private fun liveCard(m: Model): View {
        val p = ui.p
        val card = actionCard()
        card.addView(kicker(if (m.state == TripDetector.State.PAUSED) "Stojíte" else "Právě jedete"))
        val row = ui.horizontal().apply { layoutParams = ui.lp(top = 4) }
        val col = ui.vertical()
        col.addView(ui.one("Jízda se zapisuje sama", 21f, p.text, bold = true))
        col.addView(ui.one("Věnujte se řízení.", 15f, p.muted).apply { layoutParams = ui.lp(top = 2) })
        row.addView(ui.weight(col, endDp = 10))
        row.addView(ui.tabular(ui.text(Format.km(m.currentKm), 30f, p.text, lines = 1)).apply { typeface = ui.condensed })
        row.addView(ui.text(" km", 15f, p.muted, lines = 1).apply { typeface = ui.medium })
        card.addView(row)
        return card
    }

    private fun pulse(v: View) {
        val a = ObjectAnimator.ofFloat(v, View.ALPHA, 1f, 0.25f).apply {
            duration = 900; repeatCount = ValueAnimator.INFINITE; repeatMode = ValueAnimator.REVERSE
        }
        v.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(view: View) { a.start() }
            override fun onViewDetachedFromWindow(view: View) { a.cancel() }
        })
    }

    /** Trasa jako časová osa: čas – bod – místo, spojené čarou; vpravo kilometry. */
    private fun routeBlock(t: Trip, places: Map<Long, Place>): View {
        val p = ui.p
        val z = ZoneId.systemDefault()
        val box = ui.horizontal().apply { setPadding(ui.dp(14), ui.dp(12), ui.dp(16), ui.dp(12)) }
        val rows = ui.vertical()
        fun stop(time: Long, place: Place?, filled: Boolean) = ui.horizontal().apply {
            addView(ui.tabular(ui.text(Format.time(time, z), 15f, p.muted, lines = 1)).apply {
                typeface = ui.medium
                minWidth = ui.dp(44)
            })
            addView(View(this@MainActivity).apply {
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(if (filled) p.text else p.field)
                    setStroke(ui.dp(2), p.text)
                }
                layoutParams = LinearLayout.LayoutParams(ui.dp(10), ui.dp(10)).apply { marginStart = ui.dp(8); marginEnd = ui.dp(12) }
            })
            addView(ui.weight(ui.text(Notifications.placeLabel(place, places.values), 16f, p.text, bold = true, lines = 1)))
        }
        rows.addView(stop(t.startTime, t.startPlaceId?.let { places[it] }, false))
        rows.addView(ui.horizontal().apply {
            // neviditelný čas stejné šířky → čára je vždy přesně pod tečkou, i při velkém písmu
            addView(ui.tabular(ui.text("00:00", 15f, 0, lines = 1)).apply { typeface = ui.medium; minWidth = ui.dp(44); visibility = View.INVISIBLE; height = 0 })
            addView(View(this@MainActivity).apply {
                setBackgroundColor(p.text)
                layoutParams = LinearLayout.LayoutParams(ui.dp(2), ui.dp(14)).apply { marginStart = ui.dp(12) }
            })
        })
        rows.addView(stop(t.endTime, t.endPlaceId?.let { places[it] }, true))
        box.addView(ui.weight(rows, endDp = 10))
        box.addView(ui.tabular(ui.text(Format.km(t.distanceM), 26f, p.text, lines = 1)).apply { typeface = ui.condensed })
        box.addView(ui.text(" km", 14f, p.muted, lines = 1).apply { typeface = ui.medium })
        return box
    }

    /** Jedna jízda k potvrzení – vždy jen jedna, po odpovědi se ukáže další. */
    private fun pendingCard(m: Model): View {
        val p = ui.p
        val t = m.pending.first()
        val z = ZoneId.systemDefault()
        val card = actionCard()
        card.addView(kicker("Jízda k potvrzení · ${Words.dayHeader(Format.zdt(t.startTime, z).toLocalDate())}",
            if (m.pending.size > 1) "1 z ${m.pending.size}" else null, p.accentText))
        card.addView(ui.one("Byla to pracovní jízda?", 23f, p.text, bold = true, minSp = 18f).apply { layoutParams = ui.lp(top = 4) })

        val block = routeBlock(t, m.places).apply { layoutParams = ui.lp(top = 14) }
        ui.pressable(block, 12, p.field) { TripSheet(this, ui, t, m.places) { load() }.show() }
        block.contentDescription = "${route(t, m.places)}, ${Format.km(t.distanceM)} kilometrů. Podrobnosti."
        card.addView(block)

        val suggestPrivate = t.suggestion == TripClass.PRIVATE
        if (t.suggestion != TripClass.UNCLASSIFIED) {
            card.addView(ui.one(if (suggestPrivate) "Podle trasy nejspíš soukromá" else "Podle trasy nejspíš pracovní", 14.5f, p.muted).apply {
                layoutParams = ui.lp(top = 10); setPadding(ui.dp(2), 0, 0, 0); typeface = ui.medium
            })
        }
        // doporučená odpověď je plná (grafit), druhá jen obrysová
        val buttons = ui.horizontal().apply { layoutParams = ui.lp(top = 14) }
        buttons.addView(ui.weight(ui.button("Pracovní", if (suggestPrivate) Btn.OUTLINE else Btn.PRIMARY, R.drawable.ic_work) { answer(pager, t, TripClass.WORK, m.places) }, 1f, 10))
        buttons.addView(ui.weight(ui.button("Soukromá", if (suggestPrivate) Btn.PRIMARY else Btn.OUTLINE, R.drawable.ic_home) { answer(pager, t, TripClass.PRIVATE, m.places) }))
        card.addView(buttons)
        return card
    }

    /** Odpověď jedním klepnutím: hmatová odezva + potvrzení dole s možností opravy. */
    private fun answer(v: View, t: Trip, cls: TripClass, places: Map<Long, Place>) {
        v.performHapticFeedback(android.view.HapticFeedbackConstants.VIRTUAL_KEY)
        app.classify(t.id, cls)
        showSnack(if (cls == TripClass.WORK) "Uloženo jako pracovní" else "Uloženo jako soukromá", "Změnit") {
            TripSheet(this, ui, t.copy(tripClass = cls), places) { load() }.show()
        }
    }

    private fun buildSnack(): LinearLayout {
        val bg = if (ui.p.dark) 0xFFEEEBE5.toInt() else 0xFF17181B.toInt()
        val fg = if (ui.p.dark) 0xFF17181B.toInt() else 0xFFF4F2ED.toInt()
        return ui.horizontal().apply {
            background = ui.rounded(bg, 12)
            elevation = ui.dp(6).toFloat()
            setPadding(ui.dp(16), ui.dp(4), ui.dp(6), ui.dp(4))
            minimumHeight = ui.dp(52)
            visibility = View.GONE
            addView(ui.icon(R.drawable.ic_check, if (ui.p.dark) ui.p.success else 0xFF5BD08F.toInt(), 20))
            addView(ui.weight(ui.text("", 15.5f, fg, lines = 1).apply { typeface = ui.medium; setPadding(ui.dp(12), 0, ui.dp(8), 0) }))
            addView(ui.text("", 15.5f, if (ui.p.dark) 0xFFC2410C.toInt() else 0xFFFF8A5C.toInt(), bold = true, lines = 1).apply {
                gravity = Gravity.CENTER; minHeight = ui.dp(44); setPadding(ui.dp(14), 0, ui.dp(14), 0)
            })
        }
    }

    private fun showSnack(msg: String, actionLabel: String, onAction: () -> Unit) {
        snack.removeCallbacks(hideSnack)
        snack.animate().cancel()
        (snack.getChildAt(1) as TextView).text = msg
        val act = snack.getChildAt(2) as TextView
        act.text = actionLabel
        ui.pressable(act, 10) { snack.removeCallbacks(hideSnack); hideSnack.run(); onAction() }
        snack.visibility = View.VISIBLE
        snack.alpha = 0f
        snack.translationY = ui.dp(16).toFloat()
        snack.animate().alpha(1f).translationY(0f).setDuration(220).start()
        snack.postDelayed(hideSnack, 4_500)
    }

    /** Výzva k pojmenování akce: jedno místo, jedno klepnutí. Krám nebo oběd se dá odmítnout. */
    private fun nameCard(m: Model, place: Place, t: Trip): View {
        val p = ui.p
        val card = actionCard()
        card.addView(kicker("Pojmenujte akci", color = p.accentText))
        card.addView(ui.one("Jak se jmenuje tahle akce?", 23f, p.text, bold = true, minSp = 18f).apply { layoutParams = ui.lp(top = 4) })
        val block = routeBlock(t, m.places).apply { layoutParams = ui.lp(top = 14) }
        block.background = ui.rounded(p.field, 12)
        card.addView(block)
        card.addView(ui.text("Název uvidíte v knize jízd a dostane ho i firma v přehledu.", 14.5f, p.muted).apply { layoutParams = ui.lp(top = 10); setPadding(ui.dp(2), 0, 0, 0) })
        val buttons = ui.horizontal().apply { layoutParams = ui.lp(top = 14) }
        buttons.addView(ui.weight(ui.button("Pojmenovat", Btn.PRIMARY, R.drawable.ic_edit) {
            PlaceSheet(this, ui, place, asAction = true) { load() }.show()
        }, 1f, 10))
        buttons.addView(ui.weight(ui.button("Není to akce", Btn.OUTLINE) {
            pager.performHapticFeedback(android.view.HapticFeedbackConstants.VIRTUAL_KEY)
            app.updatePlace(place.id, null, cz.kilometry.core.PlaceType.OTHER)
            showSnack("Dobře, na toto místo se už neptáme", "Zpět") { app.updatePlace(place.id, null, cz.kilometry.core.PlaceType.UNKNOWN) }
        }))
        card.addView(buttons)
        return card
    }

    private fun homeCard(): View {
        val p = ui.p
        val card = actionCard()
        card.addView(kicker("Poslední krok", color = p.accentText))
        card.addView(ui.one("Uložte si domov", 22f, p.text, bold = true).apply { layoutParams = ui.lp(top = 4) })
        card.addView(ui.text("Až budete doma, klepněte na tlačítko. Cesty domů a ze stavby se pak počítají samy.", 15f, p.muted).apply { layoutParams = ui.lp(top = 4) })
        lateinit var btn: TextView
        btn = ui.button("Jsem teď doma – uložit", Btn.PRIMARY, R.drawable.ic_home) {
            btn.text = "Zjišťuji polohu…"
            btn.isEnabled = false
            HomeLocator.locate(this) { loc ->
                if (loc != null) {
                    app.setHome(loc.latitude, loc.longitude)
                    btn.text = "Domov uložen"
                } else {
                    btn.isEnabled = true
                    btn.text = "Nepodařilo se – zkuste venku"
                }
            }
        }.apply { layoutParams = ui.lp(top = 16) }
        card.addView(btn)
        return card
    }

    /** Vše vyřízeno – klidná karta a poslední jízda. */
    private fun doneCard(m: Model, showLast: Boolean = true): View {
        val p = ui.p
        val card = actionCard()
        val row = ui.horizontal()
        row.addView(FrameLayout(this).apply {
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setStroke(ui.dp(2), p.success) }
            addView(ui.icon(R.drawable.ic_check, p.success, 18), FrameLayout.LayoutParams(ui.dp(18), ui.dp(18), Gravity.CENTER))
        }, LinearLayout.LayoutParams(ui.dp(32), ui.dp(32)))
        val col = ui.vertical().apply { setPadding(ui.dp(14), 0, 0, 0) }
        col.addView(ui.one("Vše je hotovo", 20f, p.text, bold = true))
        col.addView(ui.one("Jízdy se zapisují samy.", 15f, p.muted).apply { layoutParams = ui.lp(top = 1) })
        row.addView(ui.weight(col))
        card.addView(row)
        val lastTrip = m.summary.trips.firstOrNull()
        if (lastTrip != null && showLast) {
            card.addView(View(this).apply { setBackgroundColor(p.outline); layoutParams = ui.lp(h = 1, top = 16, bottom = 10) })
            card.addView(ui.caption("Poslední jízda"))
            card.addView(routeBlock(lastTrip, m.places).apply {
                setPadding(0, ui.dp(10), 0, ui.dp(2))
                ui.pressable(this, 10) { TripSheet(this@MainActivity, ui, lastTrip, m.places) { load() }.show() }
            })
        }
        return card
    }

    private fun reportRow(m: Model): View {
        val p = ui.p
        val z = ZoneId.systemDefault()
        val waiting = m.reports.filter { it.status != ReportStatus.SENT }.distinctBy { it.month.take(7) }
        val row = ui.horizontal().apply { setPadding(ui.dp(18), ui.dp(14), ui.dp(12), ui.dp(14)); layoutParams = ui.lp(top = 12) }
        ui.pressable(row, 14) { goTo("send") }
        row.background = android.graphics.drawable.RippleDrawable(
            ColorStateList.valueOf(if (p.dark) 0x22FFFFFF else 0x14000000),
            ui.rounded(if (waiting.isNotEmpty()) p.accentSoft else p.card, 14, if (waiting.isNotEmpty()) null else p.outline), null)
        row.addView(ui.icon(R.drawable.ic_send, if (waiting.isNotEmpty()) p.accentText else p.text, 22))
        val col = ui.vertical().apply { setPadding(ui.dp(16), 0, ui.dp(8), 0) }
        col.addView(ui.one("Přehled pro firmu", 16.5f, p.text, bold = true))
        val next = Format.zdt(m.nextReport, z)
        val sub = if (waiting.isNotEmpty()) "Přehled za ${Words.monthAccusative(AccountantMail.monthOf(waiting.first().month))} zatím neodešel"
        else "Odejde sám ${next.dayOfMonth}. ${Words.monthGenitive(next.monthValue)} v 7:00"
        col.addView(ui.one(sub, 14.5f, if (waiting.isNotEmpty()) p.accentText else p.muted).apply { layoutParams = ui.lp(top = 1) })
        row.addView(ui.weight(col))
        row.addView(ui.icon(R.drawable.ic_chevron, p.faint, 22))
        return row
    }

    // ------------------------------------------------------------------------------------ 2. Jízdy

    private sealed class Item {
        class Day(val day: LocalDate, val workM: Double) : Item()
        class Row(val trip: Trip, val last: Boolean) : Item()
    }

    /** Kniha jízd: den s denním součtem, pod ním jízdy – čas, typ, trasa, kilometry. */
    private fun tripsPages(m: Model): List<View> {
        val p = ui.p
        val z = ZoneId.systemDefault()
        val trips = m.summary.trips.take(200)
        val title = "Jízdy v ${Words.monthLocative(m.summary.month)}"
        val over = "${Format.km(m.summary.workM)} km pracovně"
        if (trips.isEmpty()) {
            val (root, col) = page()
            col.addView(header(Format.monthName(m.summary.month).replaceFirstChar { it.uppercase() }, title))
            col.addView(flex())
            col.addView(ui.one("Zatím žádné jízdy", 22f, p.text, bold = true).apply { gravity = Gravity.CENTER })
            col.addView(ui.text("Až pojedete autem, jízda se tu objeví sama.\nNemusíte nic zapínat.", 15.5f, p.muted).apply { gravity = Gravity.CENTER; layoutParams = ui.lp(top = 6) })
            col.addView(flex())
            return listOf(root)
        }
        val byDay = trips.groupBy { Format.zdt(it.startTime, z).toLocalDate() }
        val dayWork = byDay.mapValues { (_, l) -> l.filter { it.tripClass == TripClass.WORK }.sumOf { it.distanceM } }

        // rozdělení jízd na plochy podle výšky displeje (žádné posouvání nahoru/dolů)
        val fs = resources.configuration.fontScale.coerceIn(1f, 1.3f)
        val rowH = 62 * fs
        val dayH = 40 * fs
        val avail = (pageHeightDp() - 150 * fs).coerceAtLeast(rowH + dayH)
        val chunks = ArrayList<ArrayList<Item>>()
        var cur = ArrayList<Item>()
        var used = 0f
        var lastDay: LocalDate? = null
        for (t in trips) {
            val day = Format.zdt(t.startTime, z).toLocalDate()
            val needHeader = day != lastDay || cur.isEmpty()
            val need = rowH + if (needHeader) dayH else 0f
            if (cur.isNotEmpty() && used + need > avail) { chunks += cur; cur = ArrayList(); used = 0f }
            if (day != lastDay || cur.isEmpty()) { cur += Item.Day(day, dayWork[day] ?: 0.0); used += dayH }
            cur += Item.Row(t, false)
            used += rowH
            lastDay = day
        }
        if (cur.isNotEmpty()) chunks += cur

        return chunks.mapIndexed { i, items ->
            val (root, col) = page()
            col.addView(header(over, title, if (chunks.size > 1) ui.caption("${i + 1} / ${chunks.size}") else null))
            val card = ui.card(padDp = 0, topDp = 14)
            items.forEachIndexed { k, it ->
                when (it) {
                    is Item.Day -> {
                        if (k > 0) card.addView(View(this).apply { setBackgroundColor(p.outline); layoutParams = ui.lp(h = 1) })
                        val h = ui.horizontal().apply {
                            setPadding(ui.dp(16), 0, ui.dp(16), 0)
                            setBackgroundColor(p.field)
                            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ui.dp(dayH.toInt()))
                        }
                        h.addView(ui.weight(ui.text(Words.dayHeader(it.day), 14.5f, p.text, bold = true, lines = 1)))
                        if (it.workM > 0) h.addView(ui.tabular(ui.text("${Format.km(it.workM)} km pracovně", 14f, p.muted, lines = 1)).apply { typeface = ui.medium })
                        card.addView(h)
                    }
                    is Item.Row -> {
                        if (k > 0 && items[k - 1] is Item.Row) card.addView(View(this).apply {
                            setBackgroundColor(p.outline); layoutParams = ui.lp(h = 1).apply { marginStart = ui.dp(16) }
                        })
                        card.addView(ledgerRow(it.trip, m.places).apply {
                            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ui.dp(rowH.toInt()))
                        })
                    }
                }
            }
            col.addView(card)
            col.addView(flex())
            if (chunks.size > 1) col.addView(pageDots(i, chunks.size))
            root
        }
    }

    private fun pageDots(i: Int, n: Int): View {
        val p = ui.p
        val box = ui.vertical().apply { gravity = Gravity.CENTER_HORIZONTAL; layoutParams = ui.lp(top = 10) }
        val dots = ui.horizontal().apply { gravity = Gravity.CENTER }
        for (k in 0 until n) dots.addView(View(this).apply {
            background = ui.rounded(if (k == i) p.text else p.outline, 3)
            layoutParams = LinearLayout.LayoutParams(ui.dp(if (k == i) 18 else 6), ui.dp(6)).apply { marginStart = ui.dp(3); marginEnd = ui.dp(3) }
        })
        box.addView(dots)
        box.addView(ui.one(if (i < n - 1) "Starší jízdy – přejeďte prstem doleva" else "Novější jízdy – přejeďte prstem doprava", 13.5f, p.muted).apply {
            gravity = Gravity.CENTER; layoutParams = ui.lp(top = 8)
        })
        return box
    }

    /** Řádek knihy jízd: čas | proužek typu | trasa a typ | km. */
    private fun ledgerRow(t: Trip, places: Map<Long, Place>): View {
        val p = ui.p
        val z = ZoneId.systemDefault()
        val row = ui.horizontal().apply { setPadding(ui.dp(16), 0, ui.dp(16), 0) }
        ui.pressable(row, 0) { TripSheet(this, ui, t, places) { load() }.show() }
        val (barColor, word, wordColor) = when (t.tripClass) {
            TripClass.WORK -> Triple(p.primary, "Pracovní", p.muted)
            TripClass.PRIVATE -> Triple(p.outline, "Soukromá", p.muted)
            TripClass.UNCLASSIFIED -> Triple(p.accent, "Potvrďte", p.accentText)
        }
        row.contentDescription = "${route(t, places)}, ${Format.km(t.distanceM)} kilometrů, $word"
        row.addView(ui.tabular(ui.text(Format.time(t.startTime, z), 15f, p.text, lines = 1)).apply {
            typeface = ui.medium
            minWidth = ui.dp(44)
        })
        row.addView(View(this).apply {
            background = ui.rounded(barColor, 2)
            layoutParams = LinearLayout.LayoutParams(ui.dp(4), ui.dp(38)).apply { marginStart = ui.dp(4); marginEnd = ui.dp(14) }
        })
        // odkud a kam pod sebou – názvy akcí se nezkracují zbytečně
        val dim = t.tripClass == TripClass.PRIVATE
        val col = ui.vertical()
        col.addView(ui.text(place(t.startPlaceId, places), 14f, p.muted, lines = 1))
        col.addView(ui.text("→ " + place(t.endPlaceId, places), 15.5f, if (dim) p.muted else p.text, bold = true, lines = 1).apply { layoutParams = ui.lp(top = 1) })
        row.addView(ui.weight(col, endDp = 10))
        val right = ui.vertical().apply { gravity = Gravity.END }
        right.addView(ui.tabular(ui.text("${Format.km(t.distanceM)} km", 16f, if (dim) p.muted else p.text, lines = 1)).apply { typeface = ui.semibold; gravity = Gravity.END })
        right.addView(ui.text(word + if (t.gapCount > 0) " · GPS" else "", 13f, wordColor, lines = 1).apply {
            typeface = if (t.tripClass == TripClass.UNCLASSIFIED) ui.semibold else ui.regular
            gravity = Gravity.END
            layoutParams = ui.lp(top = 1)
        })
        row.addView(right)
        return row
    }

    private fun route(t: Trip, places: Map<Long, Place>) =
        "${place(t.startPlaceId, places)} → ${place(t.endPlaceId, places)}"

    private fun place(id: Long?, places: Map<Long, Place>) = Notifications.placeLabel(id?.let { places[it] }, places.values)

    // ------------------------------------------------------------------------------------ 3. Odesílání

    private fun sendPage(m: Model): View {
        val p = ui.p
        val z = ZoneId.systemDefault()
        val (root, col) = page()
        col.addView(header("Automaticky každý měsíc", "Odesílání"))

        val waiting = m.reports.filter { it.status != ReportStatus.SENT }.distinctBy { it.month.take(7) }
        val lastSent = m.reports.filter { it.status == ReportStatus.SENT && !AccountantMail.isAccountant(it.month) }.maxByOrNull { it.month }
        val next = Format.zdt(m.nextReport, z)

        val card = ui.card(padDp = 20, topDp = 14)
        card.addView(ui.caption("Další přehled odejde"))
        val when_ = ui.horizontal().apply { gravity = Gravity.BOTTOM; layoutParams = ui.lp(top = 2) }
        when_.addView(ui.text("${next.dayOfMonth}. ${Words.monthGenitive(next.monthValue)}", 38f, p.text, lines = 1).apply { typeface = ui.condensed; includeFontPadding = false })
        when_.addView(ui.text("  v 7:00", 19f, p.muted, lines = 1).apply { typeface = ui.medium; setPadding(0, 0, 0, ui.dp(3)) })
        card.addView(when_)
        card.addView(View(this).apply { setBackgroundColor(p.outline); layoutParams = ui.lp(h = 1, top = 16, bottom = 4) })
        fun line(icon: Int, fg: Int, text: String, color: Int = p.text) = ui.horizontal().apply {
            layoutParams = ui.lp(top = 12)
            addView(ui.icon(icon, fg, 20))
            addView(ui.weight(ui.one(text, 15.5f, color).apply { setPadding(ui.dp(14), 0, 0, 0) }))
        }
        val accStart = Settings.accountantStart()
        val trial = accStart != null && accStart.isAfter(LocalDate.now())
        if (trial) {
            // zkušební provoz: zatím jen firma, s jasnou informací, odkdy začne chodit účetní
            card.addView(line(R.drawable.ic_mail, p.muted, Settings.DISPLAY_EMAIL))
            val note = ui.vertical().apply {
                background = ui.rounded(p.field, 10)
                setPadding(ui.dp(13), ui.dp(11), ui.dp(13), ui.dp(11))
                layoutParams = ui.lp(top = 10).apply { leftMargin = ui.dp(34) }
            }
            note.addView(ui.one("Zatím zkušební provoz", 13.5f, p.text, bold = true))
            note.addView(ui.text("Souhrn pro pana Jarolímka (účetní) začne chodit sám až ${accStart!!.dayOfMonth}. ${Words.monthGenitive(accStart.monthValue)} ${accStart.year}.", 14f, p.muted).apply { layoutParams = ui.lp(top = 3) })
            card.addView(note)
        } else {
            // ostrý provoz: účetní (p. Jarolímek) a viditelná kopie na firmu
            card.addView(line(R.drawable.ic_mail, p.muted, Settings.ACCOUNTANT_EMAIL))
            card.addView(ui.one("${Settings.DISPLAY_EMAIL}  (kopie)", 14.5f, p.muted).apply { setPadding(ui.dp(34), ui.dp(3), 0, 0) })
        }
        card.addView(line(R.drawable.ic_check, p.success, "Odešle se samo – nemusíte nic dělat"))
        for (r in waiting) {
            card.addView(line(R.drawable.ic_warning, p.accentText, "Za ${Words.monthAccusative(AccountantMail.monthOf(r.month))} zatím neodešel", p.accentText))
            val why = Settings.plainError(r.lastError)
            if (why.isNotBlank()) card.addView(ui.text(why, 14f, p.muted).apply { setPadding(ui.dp(34), ui.dp(2), 0, 0) })
        }
        if (lastSent != null) {
            val t = Format.zdt(lastSent.sentAt, z)
            card.addView(line(R.drawable.ic_send, p.muted,
                "Za ${Words.monthAccusative(AccountantMail.monthOf(lastSent.month))} odešel ${t.dayOfMonth}. ${t.monthValue}. v ${Format.time(lastSent.sentAt, z)}", p.muted))
        }
        col.addView(card)

        val what = ui.card(padDp = 20, topDp = 12)
        what.addView(ui.caption("Co firma dostane"))
        fun item(icon: Int, fg: Int, text: String, divider: Boolean) {
            if (divider) what.addView(View(this).apply { setBackgroundColor(p.outline); layoutParams = ui.lp(h = 1, top = 12).apply { marginStart = ui.dp(34) } })
            what.addView(ui.horizontal().apply {
                layoutParams = ui.lp(top = 12)
                addView(ui.icon(icon, fg, 20))
                addView(ui.weight(ui.one(text, 16f, p.text).apply { setPadding(ui.dp(14), 0, 0, 0) }))
            })
        }
        item(R.drawable.ic_check, p.success, "Pracovní jízdy a kilometry", false)
        item(R.drawable.ic_check, p.success, "Odkud a kam se jelo", true)
        item(R.drawable.ic_block, p.danger, "Soukromé jízdy – nikdy", true)
        col.addView(what)
        col.addView(flex())
        return root
    }

    // ------------------------------------------------------------------------------------ spodní lišta

    private fun buildTabBar(): LinearLayout {
        val p = ui.p
        val wrap = ui.vertical().apply { setBackgroundColor(p.card) }
        wrap.addView(View(this).apply { setBackgroundColor(p.outline); layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1) })
        val row = ui.horizontal()
        for (tab in Tab.values()) {
            val cell = ui.vertical().apply { gravity = Gravity.CENTER_HORIZONTAL; setPadding(0, 0, 0, ui.dp(4)) }
            val indicator = View(this).apply { layoutParams = LinearLayout.LayoutParams(ui.dp(28), ui.dp(3)) }
            cell.addView(indicator)
            val pill = FrameLayout(this).apply { layoutParams = LinearLayout.LayoutParams(ui.dp(56), ui.dp(30)).apply { topMargin = ui.dp(7) } }
            val icon = ui.icon(tab.icon, p.muted, 24)
            pill.addView(icon, FrameLayout.LayoutParams(ui.dp(24), ui.dp(24), Gravity.CENTER))
            val badge = ui.tabular(ui.text("", 11f, 0xFFFFFFFF.toInt(), bold = true, lines = 1)).apply {
                gravity = Gravity.CENTER
                background = ui.rounded(p.accent, 9)
                minWidth = ui.dp(18)
                setPadding(ui.dp(5), 0, ui.dp(5), 0)
                visibility = View.GONE
            }
            pill.addView(badge, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ui.dp(18), Gravity.TOP or Gravity.END).apply { marginEnd = ui.dp(4) })
            cell.addView(pill)
            val label = ui.one(tab.label, 13f, p.muted).apply { gravity = Gravity.CENTER; layoutParams = ui.lp(top = 2) }
            cell.addView(label)
            ui.pressable(cell, 12) {
                when (tab) {
                    Tab.HOME -> goTo("home")
                    Tab.TRIPS -> goTo(keys.firstOrNull { it.startsWith("trips") } ?: "home")
                    Tab.SEND -> goTo("send")
                }
            }
            cell.contentDescription = tab.label
            row.addView(cell, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = ui.dp(4); marginEnd = ui.dp(4) })
            tabs += TabViews(tab, indicator, icon, label, badge)
        }
        wrap.addView(row)
        return wrap
    }

    private fun paintTabs() {
        val p = ui.p
        val active = tabOf(pageKey)
        val pending = last?.pending?.size ?: 0
        for (t in tabs) {
            val on = t.tab == active
            t.pill.background = if (on) ui.rounded(p.text, 2) else null
            t.icon.imageTintList = ColorStateList.valueOf(if (on) p.text else p.muted)
            t.label.setTextColor(if (on) p.text else p.muted)
            t.label.typeface = if (on) ui.semibold else ui.medium
            val count = if (t.tab == Tab.HOME && !on) pending else 0
            t.badge.visibility = if (count > 0) View.VISIBLE else View.GONE
            t.badge.text = if (count > 9) "9+" else "$count"
        }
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
