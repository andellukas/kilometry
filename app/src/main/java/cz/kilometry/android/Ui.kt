package cz.kilometry.android

import android.content.Context
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView

/** Barvy a jednoduché stavební prvky rozhraní (bez knihoven – pouze standardní Android View). */
class Palette(c: Context) {
    val dark = (c.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
    val bg = if (dark) 0xFF0F1418.toInt() else 0xFFF3F5F8.toInt()
    val card = if (dark) 0xFF1A2027.toInt() else 0xFFFFFFFF.toInt()
    val text = if (dark) 0xFFE8EDF2.toInt() else 0xFF17212B.toInt()
    val muted = if (dark) 0xFF9AA6B2.toInt() else 0xFF5B6775.toInt()
    val outline = if (dark) 0xFF2B333C.toInt() else 0xFFE2E6EB.toInt()
    val primary = if (dark) 0xFF5B9BFF.toInt() else 0xFF1F63D6.toInt()
    val onPrimary = 0xFFFFFFFF.toInt()
    val primarySoft = if (dark) 0xFF1C2D4A.toInt() else 0xFFE8F0FE.toInt()
    val success = if (dark) 0xFF3FB950.toInt() else 0xFF1A7F37.toInt()
    val warn = if (dark) 0xFFE3A008.toInt() else 0xFFB45309.toInt()
    val warnSoft = if (dark) 0xFF33270F.toInt() else 0xFFFFF4E0.toInt()
    val danger = if (dark) 0xFFF85149.toInt() else 0xFFC62828.toInt()
    val dangerSoft = if (dark) 0xFF3A1A1A.toInt() else 0xFFFDECEC.toInt()
    val work = primary
    val private = if (dark) 0xFF8B949E.toInt() else 0xFF6B7682.toInt()
}

class Ui(val c: Context) {
    val p = Palette(c)

    fun dp(v: Int): Int = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), c.resources.displayMetrics).toInt()

    fun rounded(color: Int, radiusDp: Int = 16, stroke: Int? = null) = GradientDrawable().apply {
        setColor(color); cornerRadius = dp(radiusDp).toFloat()
        if (stroke != null) setStroke(dp(1), stroke)
    }

    fun vertical(paddingDp: Int = 0) = LinearLayout(c).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(paddingDp), dp(paddingDp), dp(paddingDp), dp(paddingDp))
    }

    fun horizontal() = LinearLayout(c).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }

    fun card(bg: Int = p.card) = vertical(16).apply {
        background = rounded(bg, 18, if (bg == p.card) p.outline else null)
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            .apply { topMargin = dp(12) }
    }

    fun text(s: CharSequence, sizeSp: Float = 15f, color: Int = p.text, bold: Boolean = false, lines: Int = 0) = TextView(c).apply {
        text = s
        setTextSize(TypedValue.COMPLEX_UNIT_SP, sizeSp)
        setTextColor(color)
        if (bold) typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        if (lines > 0) { maxLines = lines; ellipsize = TextUtils.TruncateAt.END }
    }

    fun button(label: String, filled: Boolean, color: Int = p.primary, onClick: () -> Unit) = Button(c).apply {
        text = label
        isAllCaps = false
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        stateListAnimator = null
        minHeight = dp(44); minimumHeight = dp(44)
        setPadding(dp(16), 0, dp(16), 0)
        val shape = if (filled) rounded(color, 12) else rounded(Color.TRANSPARENT, 12, color)
        background = RippleDrawable(ColorStateList.valueOf((if (filled) p.onPrimary else color) and 0x33FFFFFF), shape, null)
        setTextColor(if (filled) p.onPrimary else color)
        setOnClickListener { onClick() }
    }

    fun chip(label: String, color: Int) = text(label, 12f, color, bold = true).apply {
        background = rounded((color and 0x00FFFFFF) or 0x22000000, 8)
        setPadding(dp(8), dp(3), dp(8), dp(3))
    }

    fun dot(color: Int) = View(c).apply {
        background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(color) }
        layoutParams = LinearLayout.LayoutParams(dp(10), dp(10)).apply { rightMargin = dp(10) }
    }

    fun space(hDp: Int) = View(c).apply { layoutParams = LinearLayout.LayoutParams(1, dp(hDp)) }

    fun weight(v: View, w: Float = 1f, marginEndDp: Int = 0): View {
        v.layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, w).apply { rightMargin = dp(marginEndDp) }
        return v
    }

    fun divider() = View(c).apply {
        setBackgroundColor(p.outline)
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1)).apply { topMargin = dp(10); bottomMargin = dp(10) }
    }
}
