package cz.kilometry.android

import android.app.Activity
import android.app.Dialog
import android.content.Context
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.text.InputType
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.view.Window
import android.view.WindowManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import cz.kilometry.R

/**
 * Barevná paleta „kniha jízd“: grafit, teplý papír a signální oranžová (barva výstražných vest
 * z výškových prací). Oranžová znamená vždy „tady je potřeba vás“ – nikde jinde se nepoužívá.
 */
class Palette(c: Context) {
    val dark = (c.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
    private fun pick(light: Long, darkV: Long) = (if (dark) darkV else light).toInt()
    val bg = pick(0xFFF3F1EC, 0xFF0E0F11)
    val card = pick(0xFFFFFFFF, 0xFF18191C)
    val field = pick(0xFFF3F0EA, 0xFF222327)
    val text = pick(0xFF17181B, 0xFFEEEBE5)
    val muted = pick(0xFF67635C, 0xFFA39E95)
    val faint = pick(0xFFA8A399, 0xFF5E5A54)
    val outline = pick(0xFFE4E0D7, 0xFF2B2C30)
    /** hlavní tlačítka: grafit (v tmavém režimu papírově světlá) */
    val primary = pick(0xFF17181B, 0xFFEEEBE5)
    val onPrimary = pick(0xFFFFFFFF, 0xFF17181B)
    val primarySoft = pick(0xFFEDE9E1, 0xFF26272B)
    /** signální oranžová – jen pro to, co čeká na uživatele */
    val accent = pick(0xFFF05A22, 0xFFFF6B35)
    val accentText = pick(0xFFC2410C, 0xFFFF8A5C)
    val accentSoft = pick(0xFFFCEADF, 0xFF33200F)
    val hero = pick(0xFF17181B, 0xFF1B1C20)
    val heroCell = pick(0xFF26282D, 0xFF2A2B30)
    val heroText = 0xFFF4F2ED.toInt()
    val heroMuted = 0xFF9C978E.toInt()
    val heroLine = 0x1FFFFFFF
    val live = 0xFF4ADE80.toInt()
    val success = pick(0xFF1E7A4C, 0xFF5BD08F)
    val successSoft = pick(0xFFE3F1E8, 0xFF14271C)
    val warn = accentText
    val warnStrong = accent
    val warnSoft = accentSoft
    val danger = pick(0xFFB42318, 0xFFF97066)
    val dangerSoft = pick(0xFFFBE7E5, 0xFF2D1715)
    val neutralSoft = pick(0xFFEDE9E1, 0xFF26272B)
}

enum class Btn { PRIMARY, TONAL, OUTLINE, DANGER }

/** Jednoduché stavební prvky rozhraní – pouze standardní Android View, bez knihoven. */
class Ui(val c: Context) {
    val p = Palette(c)
    // písmo Barlow (odvozené z písma dopravních značek, licence OFL) – přibalené v aplikaci
    val regular: Typeface = font(R.font.barlow_regular, Typeface.DEFAULT)
    val medium: Typeface = font(R.font.barlow_medium, Typeface.DEFAULT)
    val semibold: Typeface = font(R.font.barlow_semibold, Typeface.DEFAULT_BOLD)
    val condensed: Typeface = font(R.font.barlow_condensed_semibold, Typeface.DEFAULT_BOLD)

    private fun font(res: Int, fallback: Typeface): Typeface = try { c.resources.getFont(res) } catch (_: Exception) { fallback }

    /** Číslice stejně široké – kilometry pod sebou lícují jako v tabulce. */
    fun <T : TextView> tabular(v: T): T = v.apply { fontFeatureSettings = "tnum" }

    fun dp(v: Int): Int = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), c.resources.displayMetrics).toInt()

    fun rounded(color: Int, radiusDp: Int = 20, stroke: Int? = null) = GradientDrawable().apply {
        setColor(color); cornerRadius = dp(radiusDp).toFloat()
        if (stroke != null) setStroke(dp(1), stroke)
    }

    fun lp(w: Int = ViewGroup.LayoutParams.MATCH_PARENT, h: Int = ViewGroup.LayoutParams.WRAP_CONTENT, top: Int = 0, bottom: Int = 0) =
        LinearLayout.LayoutParams(w, h).apply { topMargin = dp(top); bottomMargin = dp(bottom) }

    fun vertical(padDp: Int = 0) = LinearLayout(c).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(padDp), dp(padDp), dp(padDp), dp(padDp))
    }

    fun horizontal() = LinearLayout(c).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }

    /** Karta: bez stínu, s tenkou linkou – čisté a ostré jako vytištěný formulář. */
    fun card(bg: Int = p.card, padDp: Int = 18, topDp: Int = 12) = vertical(padDp).apply {
        background = rounded(bg, 14, if (bg == p.card) p.outline else null)
        layoutParams = lp(top = topDp)
    }

    fun text(s: CharSequence, sizeSp: Float = 16f, color: Int = p.text, bold: Boolean = false, lines: Int = 0) = TextView(c).apply {
        text = s
        setTextSize(TypedValue.COMPLEX_UNIT_SP, sizeSp)
        setTextColor(color)
        typeface = if (bold) semibold else regular
        setLineSpacing(0f, 1.1f)
        if (lines == 1) { isSingleLine = true; ellipsize = TextUtils.TruncateAt.END }
        else if (lines > 0) { maxLines = lines; ellipsize = TextUtils.TruncateAt.END }
    }

    fun title(s: String) = text(s, 18f, p.text, bold = true).apply { layoutParams = lp(top = 26).apply { leftMargin = dp(4) } }

    fun icon(res: Int, tint: Int, sizeDp: Int = 22) = ImageView(c).apply {
        setImageResource(res)
        imageTintList = ColorStateList.valueOf(tint)
        layoutParams = LinearLayout.LayoutParams(dp(sizeDp), dp(sizeDp))
    }

    /** Kulatý podklad s ikonou (např. typ jízdy). */
    fun badge(res: Int, fg: Int, bg: Int, sizeDp: Int = 42) = FrameLayout(c).apply {
        background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(bg) }
        layoutParams = LinearLayout.LayoutParams(dp(sizeDp), dp(sizeDp))
        addView(icon(res, fg, sizeDp / 2), FrameLayout.LayoutParams(dp(sizeDp / 2), dp(sizeDp / 2), Gravity.CENTER))
    }

    fun button(label: String, style: Btn = Btn.PRIMARY, iconRes: Int? = null, onClick: () -> Unit) = TextView(c).apply {
        text = label
        gravity = Gravity.CENTER
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
        typeface = semibold
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
        minHeight = dp(52)
        setPadding(dp(14), dp(12), dp(14), dp(12))
        // popisek tlačítka vždy na jednom řádku
        maxLines = 1
        setAutoSizeTextTypeUniformWithConfiguration(12, 16, 1, TypedValue.COMPLEX_UNIT_SP)
        val (bg, fg, stroke) = when (style) {
            Btn.PRIMARY -> Triple(p.primary, p.onPrimary, null)
            Btn.TONAL -> Triple(p.neutralSoft, p.text, null)
            Btn.OUTLINE -> Triple(Color.TRANSPARENT, p.text, if (p.dark) 0xFF45464B.toInt() else 0xFFCFCAC0.toInt())
            Btn.DANGER -> Triple(p.danger, 0xFFFFFFFF.toInt(), null)
        }
        setTextColor(fg)
        if (iconRes != null) {
            val d = c.getDrawable(iconRes)?.mutate()
            d?.setTint(fg)
            d?.setBounds(0, 0, dp(20), dp(20))
            setCompoundDrawablesRelative(d, null, null, null)
            compoundDrawablePadding = dp(8)
        }
        background = RippleDrawable(ColorStateList.valueOf(0x22000000 or (fg and 0x00FFFFFF)), rounded(bg, 12, stroke), rounded(Color.WHITE, 12))
        isClickable = true
        isFocusable = true
        setOnClickListener { onClick() }
    }

    fun iconButton(res: Int, desc: String, tint: Int = p.text, onClick: () -> Unit) = FrameLayout(c).apply {
        contentDescription = desc
        background = RippleDrawable(ColorStateList.valueOf(0x22000000), GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(p.card); setStroke(dp(1), p.outline) }, null)
        layoutParams = LinearLayout.LayoutParams(dp(46), dp(46))
        addView(icon(res, tint, 22), FrameLayout.LayoutParams(dp(22), dp(22), Gravity.CENTER))
        isClickable = true
        setOnClickListener { onClick() }
    }

    fun pill(label: String, fg: Int, bg: Int, dotColor: Int? = null) = horizontal().apply {
        background = rounded(bg, 6)
        setPadding(dp(9), dp(4), dp(10), dp(4))
        if (dotColor != null) addView(View(c).apply {
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(dotColor) }
            layoutParams = LinearLayout.LayoutParams(dp(7), dp(7)).apply { rightMargin = dp(7) }
        })
        addView(text(label, 13.5f, fg, bold = true, lines = 1))
    }

    fun input(value: String?, hint: String, type: Int = InputType.TYPE_CLASS_TEXT) = EditText(c).apply {
        setText(value ?: "")
        this.hint = hint
        inputType = type
        setSingleLine()
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
        setTextColor(p.text)
        setHintTextColor(p.muted)
        background = rounded(p.field, 12)
        setPadding(dp(16), dp(14), dp(16), dp(14))
        layoutParams = lp(top = 6)
    }

    fun label(s: String) = text(s, 14.5f, p.muted).apply { typeface = medium; layoutParams = lp(top = 16) }

    fun helper(s: String) = text(s, 13.5f, p.muted).apply { layoutParams = lp(top = 6) }

    fun switchRow(label: String, checked: Boolean) = Switch(c).apply {
        text = label
        isChecked = checked
        setTextColor(p.text)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
        thumbTintList = ColorStateList(arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()), intArrayOf(p.primary, 0xFFFFFFFF.toInt()))
        trackTintList = ColorStateList(arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()), intArrayOf(p.primarySoft, p.outline))
        layoutParams = lp(top = 14)
        minHeight = dp(48)
    }

    /** Výběr jedné z možností – velké dlaždice. Vrací funkci pro zjištění vybraného indexu. */
    fun choices(options: List<Pair<Int?, String>>, selected: Int, columns: Int = 2, onChange: (Int) -> Unit = {}): Pair<View, () -> Int> {
        var sel = selected
        val grid = vertical()
        val cells = ArrayList<LinearLayout>()
        fun paint() = cells.forEachIndexed { i, v ->
            val on = i == sel
            v.background = rounded(if (on) p.primarySoft else p.field, 12, if (on) p.primary else null)
            (v.getChildAt(v.childCount - 1) as TextView).setTextColor(if (on) p.primary else p.text)
            if (v.childCount > 1) (v.getChildAt(0) as ImageView).imageTintList = ColorStateList.valueOf(if (on) p.primary else p.muted)
        }
        options.chunked(columns).forEach { row ->
            val r = horizontal().apply { layoutParams = lp(top = 8) }
            row.forEach { (res, label) ->
                val idx = cells.size
                val cell = horizontal().apply {
                    setPadding(dp(14), dp(14), dp(14), dp(14))
                    minimumHeight = dp(54)
                    if (res != null) addView(icon(res, p.muted, 20).apply { (layoutParams as LinearLayout.LayoutParams).rightMargin = dp(10) })
                    addView(text(label, 15f, p.text, bold = true))
                    setOnClickListener { sel = idx; paint(); onChange(idx) }
                }
                cells += cell
                r.addView(cell, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { rightMargin = dp(8) })
            }
            repeat(columns - row.size) { r.addView(View(c), LinearLayout.LayoutParams(0, 1, 1f)) }
            grid.addView(r)
        }
        paint()
        return grid to { sel }
    }

    /** Malý nadpis velkými písmeny (štítek nad hodnotou). */
    fun caption(s: String, color: Int = p.muted) = text(s, 13.5f, color, lines = 1).apply { typeface = medium }

    /** Text vždy na jeden řádek; když se nevejde, písmo se samo zmenší (nikdy se nezalomí). */
    fun one(s: CharSequence, sizeSp: Float, color: Int = p.text, bold: Boolean = false, minSp: Float = 0f) =
        text(s, sizeSp, color, bold, lines = 1).apply {
            setLineSpacing(0f, 1f)
            // zmenšení písma jen u nadpisů s pevnou šířkou; jinak se dlouhý text zkrátí „…“
            if (minSp > 0f) setAutoSizeTextTypeUniformWithConfiguration(minSp.toInt(), sizeSp.toInt(), 1, TypedValue.COMPLEX_UNIT_SP)
        }

    fun gradient(a: Int, b: Int, radiusDp: Int = 28) = GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(a, b)).apply { cornerRadius = dp(radiusDp).toFloat() }

    fun oval(color: Int) = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(color) }

    /** Klikací plocha s vlnkou po dotyku. */
    fun pressable(v: View, radiusDp: Int = 16, bg: Int = Color.TRANSPARENT, onClick: () -> Unit): View {
        v.background = RippleDrawable(ColorStateList.valueOf(if (p.dark) 0x22FFFFFF else 0x14000000), if (bg == Color.TRANSPARENT) null else rounded(bg, radiusDp), rounded(Color.WHITE, radiusDp))
        v.isClickable = true
        v.isFocusable = true
        v.setOnClickListener { onClick() }
        return v
    }

    fun space(hDp: Int) = View(c).apply { layoutParams = LinearLayout.LayoutParams(1, dp(hDp)) }

    fun weight(v: View, w: Float = 1f, endDp: Int = 0): View {
        v.layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, w).apply { rightMargin = dp(endDp) }
        return v
    }

    fun divider(indentDp: Int = 0) = View(c).apply {
        setBackgroundColor(p.outline)
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1).apply { leftMargin = dp(indentDp) }
    }
}

/**
 * Moderní panel: buď spodní (vysune se zespodu, se zaoblenými rohy), nebo přes celou obrazovku.
 * [body] je obsah, [footer] pro hlavní tlačítka.
 */
class Sheet(private val a: Activity, val ui: Ui, title: String?, private val full: Boolean = false) {
    private val p = ui.p
    val dialog: Dialog = if (full) Dialog(a, if (p.dark) android.R.style.Theme_Material_NoActionBar else android.R.style.Theme_Material_Light_NoActionBar)
    else Dialog(a).apply { requestWindowFeature(Window.FEATURE_NO_TITLE) }
    val body: LinearLayout = ui.vertical().apply { setPadding(ui.dp(22), 0, ui.dp(22), ui.dp(12)) }
    val footer: LinearLayout = ui.vertical().apply { setPadding(ui.dp(22), ui.dp(8), ui.dp(22), ui.dp(20)) }

    init {
        val root = ui.vertical()
        if (full) {
            root.setBackgroundColor(p.card)
            val bar = ui.horizontal().apply { setPadding(ui.dp(12), ui.dp(10), ui.dp(16), ui.dp(6)) }
            bar.addView(ui.iconButton(R.drawable.ic_close, "Zavřít") { dialog.dismiss() })
            bar.addView(ui.text(title ?: "", 20f, p.text, bold = true).apply { setPadding(ui.dp(14), 0, 0, 0) })
            root.addView(bar)
        } else {
            root.background = GradientDrawable().apply {
                setColor(p.card)
                val r = ui.dp(20).toFloat()
                cornerRadii = floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f)
            }
            root.addView(View(a).apply {
                background = ui.rounded(p.outline, 4)
                layoutParams = LinearLayout.LayoutParams(ui.dp(40), ui.dp(5)).apply { gravity = Gravity.CENTER_HORIZONTAL; topMargin = ui.dp(10); bottomMargin = ui.dp(6) }
            })
            if (title != null) root.addView(ui.text(title, 20f, p.text, bold = true).apply { setPadding(ui.dp(22), ui.dp(10), ui.dp(22), ui.dp(4)) })
        }
        val scroll = ScrollView(a).apply { addView(body); isVerticalScrollBarEnabled = false }
        // po otevření nesmí nic samo skočit do políčka a vyvolat klávesnici
        body.isFocusableInTouchMode = true
        body.descendantFocusability = ViewGroup.FOCUS_BEFORE_DESCENDANTS
        body.requestFocus()
        root.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, if (full) 0 else ViewGroup.LayoutParams.WRAP_CONTENT, if (full) 1f else 0f))
        root.addView(footer)
        dialog.setContentView(root)
        dialog.window?.let { w ->
            if (full) {
                w.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
                @Suppress("DEPRECATION") w.statusBarColor = p.card
                @Suppress("DEPRECATION") w.navigationBarColor = p.card
                @Suppress("DEPRECATION") w.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
            } else {
                w.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
                w.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                w.setGravity(Gravity.BOTTOM)
                @Suppress("DEPRECATION") w.navigationBarColor = p.card
            }
        }
    }

    fun show() = dialog.show()
    fun dismiss() = dialog.dismiss()
}
