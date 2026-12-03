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
    ) {
        val setupDone get() = steps.all { it.second }
        val driving get() = state == TripDetector.State.RECORDING || state == TripDetector.State.PAUSED
    }

    private enum class Tab(val label: String, val icon: Int) {
        HOME("Přehled", R.drawable.ic_dashboard),
        TRIPS("Jízdy", R.drawable.ic_car),
        SEND("Odesílání", R.drawable.ic_send),
    }

    private class TabViews(val tab: Tab, val pill: FrameLayout, val icon: ImageView, val label: TextView, val badge: TextView)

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
        col.addView(ui.one(over, 13.5f, p.muted, bold = true))
        col.addView(ui.one(title, 27f, p.text, bold = true, minSp = 20f).apply { letterSpacing = -0.01f })
        row.addView(ui.weight(col, endDp = 12))
        if (right != null) row.addView(right)
        return row
    }

    // ------------------------------------------------------------------------------------ 1. Přehled

    private fun homePage(m: Model): View {
        val (root, col) = page()
        // malý displej: menší úvodní karta a odkaz na odesílání jen když není nic jiného na práci
        val compact = pageHeightDp() < 640
        col.addView(header(Words.today(LocalDate.now()), "Pracovní km",
            ui.iconButton(R.drawable.ic_settings, "Nastavení", ui.p.muted) { SettingsSheet(this, ui) { load() }.show() }))
        col.addView(hero(m, compact))
        val calm = m.setupDone && m.gpsOn && !m.driving && m.pending.isEmpty() && m.homeSet
        val (key, action) = when {
            !m.setupDone -> "setup${m.steps.count { it.second }}" to setupCard(m)
            !m.gpsOn -> "gps" to gpsCard()
            m.driving -> "live" to liveCard(m)
            m.pending.isNotEmpty() -> "trip${m.pending.first().id}" to pendingCard(m)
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

    private fun hero(m: Model, compact: Boolean): View {
        val p = ui.p
        val s = m.summary
        val frame = FrameLayout(this).apply {
            background = ui.gradient(p.heroA, p.heroB, 28)
            outlineProvider = ViewOutlineProvider.BACKGROUND
            clipToOutline = true
            elevation = ui.dp(if (p.dark) 0 else 6).toFloat()
            if (Build.VERSION.SDK_INT >= 28) { outlineSpotShadowColor = p.heroB; outlineAmbientShadowColor = p.heroB }
            layoutParams = ui.lp(top = 16)
        }
        val pad = if (compact) 18 else 24
        val card = ui.vertical().apply { setPadding(ui.dp(pad), ui.dp(pad - 2), ui.dp(pad), ui.dp(pad)) }
        frame.addView(card)

        val top = ui.horizontal()
        top.addView(ui.weight(ui.caption(Format.monthName(s.month), p.heroMuted), endDp = 8))
        val (label, dot) = when {
            !m.setupDone -> "Ještě nastavit" to 0xFFFBBF24.toInt()
            !m.gpsOn -> "Poloha vypnutá" to 0xFFFCA5A5.toInt()
            m.state == TripDetector.State.RECORDING -> "Jedete" to p.live
            m.state == TripDetector.State.PAUSED -> "Stojíte" to 0xFFFBBF24.toInt()
            m.state == TripDetector.State.PROBING -> "Zjišťuji pohyb" to p.live
            m.state == null -> "Spouštím…" to 0xFFFBBF24.toInt()
            else -> "Vše funguje" to p.live
        }
        top.addView(ui.pill(label, p.heroText, 0x24FFFFFF, dot))
        card.addView(top)

        val num = ui.horizontal().apply { gravity = Gravity.BOTTOM; layoutParams = ui.lp(top = if (compact) 10 else 20) }
        num.addView(ui.text(Format.km(s.workM), if (compact) 50f else 64f, p.heroText, bold = true, lines = 1).apply {
            includeFontPadding = false; letterSpacing = -0.02f
        })
        num.addView(ui.text(" km", if (compact) 19f else 22f, p.heroMuted, bold = true, lines = 1).apply { setPadding(0, 0, 0, ui.dp(if (compact) 4 else 7)) })
        card.addView(num)
        card.addView(ui.one("najeto pracovně", 15f, p.heroMuted).apply { layoutParams = ui.lp(top = 6) })
        return frame
    }

    /** Bílá karta pro „co je teď potřeba“. */
    private fun actionCard(bg: Int = ui.p.card) = ui.card(bg, padDp = 18, topDp = 14)

    /** Nastavení: průběh v proužcích a jen JEDEN aktuální krok s tlačítkem – nic víc. */
    private fun setupCard(m: Model): View {
        val p = ui.p
        val card = actionCard()
        val total = m.steps.size
        val done = m.steps.count { it.second }
        val next = m.steps.firstOrNull { !it.second }?.first ?: return card
        val head = ui.horizontal()
        head.addView(ui.weight(ui.one("Dokončete nastavení", 19f, p.text, bold = true, minSp = 15f), endDp = 8))
        head.addView(ui.pill("Krok ${done + 1} z $total", p.warn, p.warnSoft))
        card.addView(head)
        val bars = ui.horizontal().apply { layoutParams = ui.lp(top = 12) }
        for (i in 0 until total) bars.addView(View(this).apply {
            background = ui.rounded(if (i < done) p.success else if (i == done) p.primary else p.neutralSoft, 3)
        }, LinearLayout.LayoutParams(0, ui.dp(6), 1f).apply { if (i < total - 1) marginEnd = ui.dp(6) })
        card.addView(bars)
        val row = ui.horizontal().apply { gravity = Gravity.TOP; layoutParams = ui.lp(top = 16) }
        row.addView(ui.badge(when (next) {
            Requirement.NOTIFICATIONS -> R.drawable.ic_help
            Requirement.BATTERY -> R.drawable.ic_shield
            else -> R.drawable.ic_place
        }, p.primary, p.primarySoft, 40))
        val col = ui.vertical().apply { setPadding(ui.dp(12), 0, 0, 0) }
        col.addView(ui.one(next.title, 17f, p.text, bold = true))
        col.addView(ui.text(next.text, 14f, p.muted).apply { layoutParams = ui.lp(top = 2) })
        row.addView(ui.weight(col))
        card.addView(row)
        card.addView(ui.button(next.action) { fix(next) }.apply { layoutParams = ui.lp(top = 16) })
        return card
    }

    private fun gpsCard(): View {
        val p = ui.p
        val card = actionCard(p.dangerSoft)
        val row = ui.horizontal()
        row.addView(ui.badge(R.drawable.ic_warning, p.danger, p.card, 40))
        row.addView(ui.weight(ui.one(Requirement.GPS_OFF.title, 17f, p.text, bold = true).apply { setPadding(ui.dp(12), 0, 0, 0) }))
        card.addView(row)
        card.addView(ui.text(Requirement.GPS_OFF.text, 14.5f, p.text).apply { layoutParams = ui.lp(top = 8) })
        card.addView(ui.button(Requirement.GPS_OFF.action, Btn.DANGER) { fix(Requirement.GPS_OFF) }.apply { layoutParams = ui.lp(top = 14) })
        return card
    }

    /** Během jízdy se na nic neptáme – jen klidně ukážeme, že se jízda zapisuje. */
    private fun liveCard(m: Model): View {
        val p = ui.p
        val card = actionCard()
        val row = ui.horizontal()
        val dot = View(this).apply {
            background = ui.oval(if (m.state == TripDetector.State.PAUSED) p.warnStrong else p.success)
            layoutParams = LinearLayout.LayoutParams(ui.dp(12), ui.dp(12)).apply { marginStart = ui.dp(4); marginEnd = ui.dp(14) }
        }
        pulse(dot)
        row.addView(dot)
        val col = ui.vertical()
        col.addView(ui.one(if (m.state == TripDetector.State.PAUSED) "Stojíte – jízda pokračuje" else "Právě jedete", 18f, p.text, bold = true))
        col.addView(ui.one("Jízda se zapisuje sama. Věnujte se řízení.", 14f, p.muted).apply { layoutParams = ui.lp(top = 2) })
        row.addView(ui.weight(col, endDp = 10))
        val km = ui.vertical().apply { gravity = Gravity.END }
        km.addView(ui.one(Format.km(m.currentKm), 24f, p.text, bold = true))
        km.addView(ui.one("km", 12.5f, p.muted, bold = true).apply { gravity = Gravity.END })
        row.addView(km)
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

    /** Jedna jízda k potvrzení – vždy jen jedna, po odpovědi se ukáže další. */
    private fun pendingCard(m: Model): View {
        val p = ui.p
        val t = m.pending.first()
        val card = actionCard()
        val head = ui.horizontal()
        head.addView(ui.weight(ui.one("Byla to pracovní jízda?", 19f, p.text, bold = true), endDp = 8))
        head.addView(ui.pill(if (m.pending.size > 1) "1 z ${m.pending.size}" else "Odpovězte", p.warn, p.warnSoft, p.warnStrong))
        card.addView(head)

        val trip = ui.horizontal().apply { setPadding(ui.dp(12), ui.dp(12), ui.dp(14), ui.dp(12)); layoutParams = ui.lp(top = 12) }
        ui.pressable(trip, 16, p.field) { TripSheet(this, ui, t, m.places) { load() }.show() }
        trip.addView(ui.badge(R.drawable.ic_car, p.warnStrong, p.warnSoft, 40))
        val col = ui.vertical().apply { setPadding(ui.dp(12), 0, ui.dp(10), 0) }
        col.addView(ui.text(route(t, m.places), 15.5f, p.text, bold = true, lines = 1))
        col.addView(ui.text(Words.whenShort(t), 13f, p.muted, lines = 1).apply { layoutParams = ui.lp(top = 2) })
        trip.addView(ui.weight(col))
        trip.addView(ui.one("${Format.km(t.distanceM)} km", 17f, p.text, bold = true))
        card.addView(trip)

        val suggestPrivate = t.suggestion == TripClass.PRIVATE
        if (t.suggestion != TripClass.UNCLASSIFIED) {
            card.addView(ui.one(if (suggestPrivate) "Tip: podle trasy nejspíš soukromá" else "Tip: podle trasy nejspíš pracovní", 13f, p.primary, bold = true).apply {
                layoutParams = ui.lp(top = 10); setPadding(ui.dp(4), 0, 0, 0)
            })
        }
        // doporučená odpověď je výrazná (modrá), druhá klidná (šedá)
        val buttons = ui.horizontal().apply { layoutParams = ui.lp(top = 12) }
        buttons.addView(ui.weight(ui.button("Pracovní", if (suggestPrivate) Btn.TONAL else Btn.PRIMARY, R.drawable.ic_work) { answer(pager, t, TripClass.WORK, m.places) }, 1f, 10))
        buttons.addView(ui.weight(ui.button("Soukromá", if (suggestPrivate) Btn.PRIMARY else Btn.TONAL, R.drawable.ic_home) { answer(pager, t, TripClass.PRIVATE, m.places) }))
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
        val bg = if (ui.p.dark) 0xFFE8EDF3.toInt() else 0xFF1B2230.toInt()
        val fg = if (ui.p.dark) 0xFF0E1726.toInt() else 0xFFFFFFFF.toInt()
        return ui.horizontal().apply {
            background = ui.rounded(bg, 16)
            elevation = ui.dp(8).toFloat()
            setPadding(ui.dp(16), ui.dp(4), ui.dp(6), ui.dp(4))
            minimumHeight = ui.dp(52)
            visibility = View.GONE
            addView(ui.icon(R.drawable.ic_check, if (ui.p.dark) ui.p.success else 0xFF4ADE80.toInt(), 20))
            addView(ui.weight(ui.text("", 15f, fg, bold = true, lines = 1).apply { setPadding(ui.dp(12), 0, ui.dp(8), 0) }))
            addView(ui.text("", 15f, if (ui.p.dark) 0xFF1F5BD6.toInt() else 0xFF9DBEFF.toInt(), bold = true, lines = 1).apply {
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
        ui.pressable(act, 12) { snack.removeCallbacks(hideSnack); hideSnack.run(); onAction() }
        snack.visibility = View.VISIBLE
        snack.alpha = 0f
        snack.translationY = ui.dp(16).toFloat()
        snack.animate().alpha(1f).translationY(0f).setDuration(220).start()
        snack.postDelayed(hideSnack, 4_500)
    }

    private fun homeCard(): View {
        val p = ui.p
        val card = actionCard()
        val row = ui.horizontal().apply { gravity = Gravity.TOP }
        row.addView(ui.badge(R.drawable.ic_home, p.primary, p.primarySoft, 40))
        val col = ui.vertical().apply { setPadding(ui.dp(12), 0, 0, 0) }
        col.addView(ui.one("Uložte si domov", 18f, p.text, bold = true))
        col.addView(ui.text("Až budete doma, klepněte na tlačítko. Cesty domů a ze stavby se pak počítají samy.", 14f, p.muted).apply { layoutParams = ui.lp(top = 2) })
        row.addView(ui.weight(col))
        card.addView(row)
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
        }.apply { layoutParams = ui.lp(top = 14) }
        card.addView(btn)
        return card
    }

    /** Vše vyřízeno – klidná zelená karta a poslední jízda. */
    private fun doneCard(m: Model, showLast: Boolean = true): View {
        val p = ui.p
        val card = actionCard()
        val row = ui.horizontal()
        row.addView(ui.badge(R.drawable.ic_check, p.success, p.successSoft, 44))
        val col = ui.vertical().apply { setPadding(ui.dp(14), 0, 0, 0) }
        col.addView(ui.one("Vše je hotovo", 18f, p.text, bold = true))
        col.addView(ui.one("Jízdy se zapisují samy.", 14f, p.muted).apply { layoutParams = ui.lp(top = 2) })
        row.addView(ui.weight(col))
        card.addView(row)
        val lastTrip = m.summary.trips.firstOrNull()
        if (lastTrip != null && showLast) {
            card.addView(View(this).apply { setBackgroundColor(p.outline); layoutParams = ui.lp(h = 1, top = 16, bottom = 4) })
            card.addView(ui.caption("Poslední jízda", p.muted).apply { layoutParams = ui.lp(top = 8); setPadding(ui.dp(2), 0, 0, 0) })
            card.addView(tripRow(lastTrip, m.places, inset = false))
        }
        return card
    }

    private fun reportRow(m: Model): View {
        val p = ui.p
        val z = ZoneId.systemDefault()
        val waiting = m.reports.filter { it.status != ReportStatus.SENT }.distinctBy { it.month.take(7) }
        val row = ui.horizontal().apply { setPadding(ui.dp(14), ui.dp(12), ui.dp(10), ui.dp(12)); layoutParams = ui.lp(top = 12) }
        ui.pressable(row, 20, if (waiting.isNotEmpty()) p.warnSoft else p.card) { goTo("send") }
        row.addView(ui.badge(R.drawable.ic_send, if (waiting.isNotEmpty()) p.warn else p.primary, if (waiting.isNotEmpty()) p.card else p.primarySoft, 38))
        val col = ui.vertical().apply { setPadding(ui.dp(12), 0, ui.dp(8), 0) }
        col.addView(ui.one("Přehled pro firmu", 15.5f, p.text, bold = true))
        val next = Format.zdt(m.nextReport, z)
        val sub = if (waiting.isNotEmpty()) "Přehled za ${Words.monthAccusative(AccountantMail.monthOf(waiting.first().month))} zatím neodešel"
        else "Odejde sám ${next.dayOfMonth}. ${Words.monthGenitive(next.monthValue)} v 7:00"
        col.addView(ui.one(sub, 13.5f, if (waiting.isNotEmpty()) p.warn else p.muted).apply { layoutParams = ui.lp(top = 1) })
        row.addView(ui.weight(col))
        row.addView(ui.icon(R.drawable.ic_chevron, p.faint, 22))
        return row
    }

    // ------------------------------------------------------------------------------------ 2. Jízdy

    private sealed class Item {
        class Day(val day: LocalDate) : Item()
        class Row(val trip: Trip) : Item()
    }

    private fun tripsPages(m: Model): List<View> {
        val p = ui.p
        val z = ZoneId.systemDefault()
        val trips = m.summary.trips.take(200)
        val title = "Jízdy v ${Words.monthLocative(m.summary.month)}"
        val over = "${Format.km(m.summary.workM)} km pracovně"
        if (trips.isEmpty()) {
            val (root, col) = page()
            col.addView(header(over, title))
            col.addView(flex())
            val box = ui.vertical().apply { gravity = Gravity.CENTER_HORIZONTAL }
            box.addView(ui.badge(R.drawable.ic_car, p.primary, p.primarySoft, 72))
            box.addView(ui.one("Zatím žádné jízdy", 19f, p.text, bold = true).apply { gravity = Gravity.CENTER; layoutParams = ui.lp(top = 16) })
            box.addView(ui.text("Až pojedete autem, jízda se tu objeví sama.\nNemusíte nic zapínat.", 14.5f, p.muted).apply { gravity = Gravity.CENTER; layoutParams = ui.lp(top = 6) })
            col.addView(box)
            col.addView(flex())
            return listOf(root)
        }

        // rozdělení jízd na plochy podle výšky displeje (žádné posouvání nahoru/dolů)
        val fs = resources.configuration.fontScale.coerceIn(1f, 1.3f)
        val rowH = 64 * fs
        val dayH = 34 * fs
        val avail = (pageHeightDp() - 150 * fs).coerceAtLeast(rowH + dayH)
        val chunks = ArrayList<List<Item>>()
        var cur = ArrayList<Item>()
        var used = 0f
        var lastDay: LocalDate? = null
        for (t in trips) {
            val day = Format.zdt(t.startTime, z).toLocalDate()
            val needHeader = day != lastDay || cur.isEmpty()
            val need = rowH + if (needHeader) dayH else 0f
            if (cur.isNotEmpty() && used + need > avail) {
                chunks += cur; cur = ArrayList(); used = 0f
            }
            if (day != lastDay || cur.isEmpty()) { cur += Item.Day(day); used += dayH }
            cur += Item.Row(t); used += rowH
            lastDay = day
        }
        if (cur.isNotEmpty()) chunks += cur

        return chunks.mapIndexed { i, items ->
            val (root, col) = page()
            col.addView(header(over, title, if (chunks.size > 1) ui.pill("${i + 1} / ${chunks.size}", p.muted, p.neutralSoft) else null))

            val card = ui.card(padDp = 6, topDp = 14)
            for (it in items) when (it) {
                is Item.Day -> card.addView(ui.caption(Words.dayHeader(it.day), p.muted).apply {
                    gravity = Gravity.BOTTOM
                    setPadding(ui.dp(12), 0, ui.dp(12), ui.dp(6))
                    layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ui.dp(dayH.toInt()))
                })
                is Item.Row -> card.addView(tripRow(it.trip, m.places, inset = true).apply {
                    layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ui.dp(rowH.toInt()))
                })
            }
            col.addView(card)
            col.addView(flex())
            if (chunks.size > 1) col.addView(pageDots(i, chunks.size))
            root
        }
    }

    private fun pageDots(i: Int, n: Int): View {
        val p = ui.p
        val box = ui.vertical().apply { gravity = Gravity.CENTER_HORIZONTAL; layoutParams = ui.lp(top = 8) }
        val dots = ui.horizontal().apply { gravity = Gravity.CENTER }
        for (k in 0 until n) dots.addView(View(this).apply {
            background = ui.rounded(if (k == i) p.primary else p.outline, 4)
            layoutParams = LinearLayout.LayoutParams(ui.dp(if (k == i) 20 else 7), ui.dp(7)).apply { marginStart = ui.dp(3); marginEnd = ui.dp(3) }
        })
        box.addView(dots)
        box.addView(ui.one(if (i < n - 1) "Starší jízdy – přejeďte prstem doleva" else "Novější jízdy – přejeďte prstem doprava", 12.5f, p.muted).apply {
            gravity = Gravity.CENTER; layoutParams = ui.lp(top = 8)
        })
        return box
    }

    private fun tripRow(t: Trip, places: Map<Long, Place>, inset: Boolean): View {
        val p = ui.p
        val z = ZoneId.systemDefault()
        val row = ui.horizontal().apply { setPadding(ui.dp(if (inset) 10 else 2), ui.dp(8), ui.dp(if (inset) 12 else 4), ui.dp(8)) }
        ui.pressable(row, 14) { TripSheet(this, ui, t, places) { load() }.show() }
        row.contentDescription = route(t, places) + ", " + Format.km(t.distanceM) + " kilometrů"
        val (icon, fg, bg, word) = when (t.tripClass) {
            TripClass.WORK -> Quad(R.drawable.ic_work, p.primary, p.primarySoft, "Pracovní")
            TripClass.PRIVATE -> Quad(R.drawable.ic_home, p.muted, p.neutralSoft, "Soukromá")
            TripClass.UNCLASSIFIED -> Quad(R.drawable.ic_help, p.warnStrong, p.warnSoft, "Potvrďte")
        }
        row.addView(ui.badge(icon, fg, bg, 40))
        val col = ui.vertical().apply { setPadding(ui.dp(12), 0, ui.dp(8), 0) }
        col.addView(ui.text(route(t, places), 15f, p.text, bold = true, lines = 1))
        val sub = "${Format.time(t.startTime, z)} – ${Format.time(t.endTime, z)} · $word" + if (t.gapCount > 0) " · slabé GPS" else ""
        col.addView(ui.text(sub, 13f, if (t.tripClass == TripClass.UNCLASSIFIED) p.warn else p.muted, lines = 1).apply { layoutParams = ui.lp(top = 1) })
        row.addView(ui.weight(col))
        row.addView(ui.one("${Format.km(t.distanceM)} km", 15.5f, if (t.tripClass == TripClass.PRIVATE) p.muted else p.text, bold = true))
        return row
    }

    private data class Quad(val a: Int, val b: Int, val c: Int, val d: String)

    private fun route(t: Trip, places: Map<Long, Place>) =
        "${Notifications.placeLabel(t.startPlaceId?.let { places[it] })} → ${Notifications.placeLabel(t.endPlaceId?.let { places[it] })}"

    // ------------------------------------------------------------------------------------ 3. Odesílání

    private fun sendPage(m: Model): View {
        val p = ui.p
        val z = ZoneId.systemDefault()
        val (root, col) = page()
        col.addView(header("Automaticky každý měsíc", "Odesílání"))

        val waiting = m.reports.filter { it.status != ReportStatus.SENT }.distinctBy { it.month.take(7) }
        val lastSent = m.reports.filter { it.status == ReportStatus.SENT && !AccountantMail.isAccountant(it.month) }.maxByOrNull { it.month }
        val next = Format.zdt(m.nextReport, z)

        val card = ui.card(padDp = 20, topDp = 16)
        val top = ui.horizontal()
        top.addView(ui.badge(R.drawable.ic_send, p.primary, p.primarySoft, 48))
        val tc = ui.vertical().apply { setPadding(ui.dp(14), 0, 0, 0) }
        tc.addView(ui.caption("Další přehled odejde", p.muted))
        tc.addView(ui.one("${next.dayOfMonth}. ${Words.monthGenitive(next.monthValue)} v 7:00", 24f, p.text, bold = true).apply { layoutParams = ui.lp(top = 2) })
        top.addView(ui.weight(tc))
        card.addView(top)
        card.addView(View(this).apply { setBackgroundColor(p.outline); layoutParams = ui.lp(h = 1, top = 16, bottom = 4) })
        fun line(icon: Int, fg: Int, text: String, color: Int = p.text) = ui.horizontal().apply {
            layoutParams = ui.lp(top = 10)
            addView(ui.icon(icon, fg, 20))
            addView(ui.weight(ui.one(text, 14.5f, color).apply { setPadding(ui.dp(12), 0, 0, 0) }))
        }
        card.addView(line(R.drawable.ic_mail, p.muted, Settings.EMPLOYER_EMAIL))
        card.addView(line(R.drawable.ic_check, p.success, "Odešle se samo – nemusíte nic dělat"))
        for (r in waiting) {
            card.addView(line(R.drawable.ic_warning, p.warn, "Za ${Words.monthAccusative(AccountantMail.monthOf(r.month))} zatím neodešel", p.warn))
            val why = Settings.plainError(r.lastError)
            if (why.isNotBlank()) card.addView(ui.text(why, 13f, p.muted).apply { setPadding(ui.dp(32), ui.dp(2), 0, 0) })
        }
        if (lastSent != null) {
            val t = Format.zdt(lastSent.sentAt, z)
            card.addView(line(R.drawable.ic_send, p.muted,
                "Za ${Words.monthAccusative(AccountantMail.monthOf(lastSent.month))} odešel ${t.dayOfMonth}. ${t.monthValue}. v ${Format.time(lastSent.sentAt, z)}", p.muted))
        }
        col.addView(card)

        val what = ui.card(padDp = 20, topDp = 12)
        what.addView(ui.caption("Co firma dostane", p.muted))
        fun item(icon: Int, fg: Int, bg: Int, text: String) = ui.horizontal().apply {
            layoutParams = ui.lp(top = 12)
            addView(ui.badge(icon, fg, bg, 32))
            addView(ui.weight(ui.one(text, 15f, p.text).apply { setPadding(ui.dp(12), 0, 0, 0) }))
        }
        what.addView(item(R.drawable.ic_check, p.success, p.successSoft, "Pracovní jízdy a kilometry"))
        what.addView(item(R.drawable.ic_check, p.success, p.successSoft, "Odkud a kam se jelo"))
        what.addView(item(R.drawable.ic_block, p.danger, p.dangerSoft, "Soukromé jízdy – nikdy"))
        col.addView(what)

        return root
    }

    // ------------------------------------------------------------------------------------ spodní lišta

    private fun buildTabBar(): LinearLayout {
        val p = ui.p
        val wrap = ui.vertical().apply { setBackgroundColor(p.card) }
        wrap.addView(View(this).apply { setBackgroundColor(p.outline); layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1) })
        val row = ui.horizontal().apply { setPadding(0, ui.dp(8), 0, 0) }
        for (tab in Tab.values()) {
            val cell = ui.vertical().apply { gravity = Gravity.CENTER_HORIZONTAL; setPadding(0, ui.dp(2), 0, ui.dp(2)) }
            val pill = FrameLayout(this).apply { layoutParams = LinearLayout.LayoutParams(ui.dp(60), ui.dp(32)) }
            val icon = ui.icon(tab.icon, p.muted, 22)
            pill.addView(icon, FrameLayout.LayoutParams(ui.dp(22), ui.dp(22), Gravity.CENTER))
            val badge = ui.text("", 10.5f, 0xFFFFFFFF.toInt(), bold = true, lines = 1).apply {
                gravity = Gravity.CENTER
                background = ui.rounded(p.warnStrong, 9)
                minWidth = ui.dp(18)
                setPadding(ui.dp(5), 0, ui.dp(5), 0)
                visibility = View.GONE
            }
            pill.addView(badge, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ui.dp(18), Gravity.TOP or Gravity.END).apply { topMargin = 0; marginEnd = ui.dp(6) })
            cell.addView(pill)
            val label = ui.one(tab.label, 12.5f, p.muted, bold = true).apply { gravity = Gravity.CENTER; layoutParams = ui.lp(top = 4) }
            cell.addView(label)
            ui.pressable(cell, 18) {
                when (tab) {
                    Tab.HOME -> goTo("home")
                    Tab.TRIPS -> goTo(keys.firstOrNull { it.startsWith("trips") } ?: "home")
                    Tab.SEND -> goTo("send")
                }
            }
            cell.contentDescription = tab.label
            row.addView(cell, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = ui.dp(4); marginEnd = ui.dp(4) })
            tabs += TabViews(tab, pill, icon, label, badge)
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
            t.pill.background = if (on) ui.rounded(p.primarySoft, 16) else null
            t.icon.imageTintList = ColorStateList.valueOf(if (on) p.primary else p.muted)
            t.label.setTextColor(if (on) p.text else p.muted)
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
