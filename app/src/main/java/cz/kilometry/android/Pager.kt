package cz.kilometry.android

import android.content.Context
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.widget.OverScroller
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Plochy vedle sebe, mezi kterými se přechází švihnutím prstu doleva / doprava
 * (náhrada ViewPageru – aplikace nepoužívá žádné knihovny).
 */
class Pager(c: Context) : ViewGroup(c) {

    /** Volá se, když se změní aktuální plocha (prstem i programově). */
    var onPageChanged: (Int) -> Unit = {}
    /** Volá se, když se plochy přestanou hýbat. */
    var onSettled: () -> Unit = {}

    var current = 0
        private set

    /** Pravda, dokud uživatel táhne prstem nebo plochy ještě dojíždějí. */
    val isBusy get() = touching || dragging || !scroller.isFinished

    private val scroller = OverScroller(c, DecelerateInterpolator(2.2f))
    private val slop = ViewConfiguration.get(c).scaledTouchSlop
    private val flingVelocity = 380 * c.resources.displayMetrics.density
    private var vt: VelocityTracker? = null
    private var downX = 0f
    private var downY = 0f
    private var lastX = 0f
    private var dragging = false
    private var touching = false
    private var settling = false

    init {
        isHorizontalScrollBarEnabled = false
        overScrollMode = View.OVER_SCROLL_NEVER
    }

    fun setPage(i: Int, smooth: Boolean = true) {
        val target = i.coerceIn(0, (childCount - 1).coerceAtLeast(0))
        val changed = target != current
        current = target
        if (width == 0 || !smooth) {
            scroller.forceFinished(true)
            scrollTo(target * width, 0)
        } else {
            scroller.startScroll(scrollX, 0, target * width - scrollX, 0, 320)
            settling = true
            postInvalidateOnAnimation()
        }
        if (changed) onPageChanged(target)
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val h = MeasureSpec.getSize(heightMeasureSpec)
        val ws = MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY)
        val hs = MeasureSpec.makeMeasureSpec(h, MeasureSpec.EXACTLY)
        for (i in 0 until childCount) getChildAt(i).measure(ws, hs)
        setMeasuredDimension(w, h)
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val w = r - l
        for (i in 0 until childCount) getChildAt(i).layout(i * w, 0, (i + 1) * w, b - t)
        if (!isBusy) scrollTo(current * w, 0)
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        // dokud je prst na displeji, obsah ploch se nepřekresluje (jinak by se tah přerušil)
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> touching = true
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> touching = false
        }
        val r = super.dispatchTouchEvent(ev)
        if (!isBusy && (ev.actionMasked == MotionEvent.ACTION_UP || ev.actionMasked == MotionEvent.ACTION_CANCEL)) onSettled()
        return r
    }

    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = ev.x; downY = ev.y; lastX = ev.x
                track(ev, reset = true)
                if (!scroller.isFinished) { scroller.forceFinished(true); settling = false; dragging = true }
            }
            MotionEvent.ACTION_MOVE -> {
                track(ev)
                val dx = abs(ev.x - downX)
                val dy = abs(ev.y - downY)
                if (!dragging && dx > slop && dx > dy * 1.3f) startDrag(ev)
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> if (!dragging) recycle()
        }
        return dragging
    }

    override fun onTouchEvent(ev: MotionEvent): Boolean {
        track(ev)
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> { downX = ev.x; downY = ev.y; lastX = ev.x; return true }
            MotionEvent.ACTION_MOVE -> {
                if (!dragging && abs(ev.x - downX) > slop) startDrag(ev)
                if (dragging) {
                    var delta = lastX - ev.x
                    lastX = ev.x
                    val max = (childCount - 1) * width
                    // na krajích plochy jen lehce povolí (gumový efekt)
                    if ((scrollX <= 0 && delta < 0) || (scrollX >= max && delta > 0)) delta *= 0.3f
                    scrollBy(delta.roundToInt(), 0)
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (dragging) {
                    vt?.computeCurrentVelocity(1000)
                    val v = vt?.xVelocity ?: 0f
                    val pos = scrollX.toFloat() / width.coerceAtLeast(1)
                    // stačí krátké švihnutí NEBO posunutí o pětinu šířky – jako u běžných aplikací
                    val moved = ev.x - downX
                    val nudge = width * 0.2f
                    val target = when {
                        v < -flingVelocity || moved < -nudge -> current + 1
                        v > flingVelocity || moved > nudge -> current - 1
                        else -> pos.roundToInt()
                    }
                    dragging = false
                    setPage(target)
                }
                recycle()
            }
        }
        return true
    }

    private fun startDrag(ev: MotionEvent) {
        dragging = true
        lastX = ev.x
        parent?.requestDisallowInterceptTouchEvent(true)
    }

    private fun track(ev: MotionEvent, reset: Boolean = false) {
        if (reset) vt?.clear()
        if (vt == null) vt = VelocityTracker.obtain()
        vt?.addMovement(ev)
    }

    private fun recycle() { vt?.recycle(); vt = null }

    override fun computeScroll() {
        if (scroller.computeScrollOffset()) {
            scrollTo(scroller.currX, 0)
            postInvalidateOnAnimation()
        } else if (settling) {
            settling = false
            onSettled()
        }
    }
}
