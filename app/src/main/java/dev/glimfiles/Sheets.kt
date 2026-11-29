package dev.glimfiles

import android.animation.ValueAnimator
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Color
import android.graphics.RenderEffect
import android.graphics.Shader
import android.os.Build
import android.view.MotionEvent
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.graphics.ColorUtils
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.widget.NestedScrollView
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.R as MR

/** One row of a sheet. [act] == null makes it an info row (long-press copies the text). */
class SheetRow(
    val label: String, val icon: Int = 0, val danger: Boolean = false, val sub: String? = null,
    val check: Boolean = false, val act: (() -> Unit)? = null
)

class SheetStyle(
    val surface: Int, val tonal: Int, val ink: Int, val inkVar: Int, val accent: Int,
    val danger: Int, val hair: Int, val face: Typeface, val bold: Typeface
)

/**
 * The one bottom sheet of the app: a floating rounded card, grabber, header (file icon + name + meta), then grouped
 * tonal cards of icon rows (iOS 26 Files / ColorOS 17 look). Rows spring in one after another.
 */
class GlimSheet(private val ctx: Context, private val st: SheetStyle, private val backdrop: () -> View? = { null }) {

    private fun round(c: Int, r: Int) = GradientDrawable().apply { setColor(c); cornerRadius = r.dp.toFloat() }

    /** Shell shared by every sheet: transparent sheet window, floating card, grabber, nav-bar inset. */
    private fun shell(content: View, withBg: Boolean, lead: View?, onDismiss: (() -> Unit)?): BottomSheetDialog {
        val d = BottomSheetDialog(ctx)
        val box = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            if (withBg) background = round(st.surface, 36)
        }
        box.addView(View(ctx).apply { background = round(ColorUtils.setAlphaComponent(st.inkVar, 0x55), 3) },
            LinearLayout.LayoutParams(36.dp, 5.dp).apply { gravity = Gravity.CENTER_HORIZONTAL; topMargin = 10.dp; bottomMargin = 4.dp })
        box.addView(content, LinearLayout.LayoutParams(-1, -2))
        val wrap = FrameLayout(ctx).apply {
            clipToPadding = false; setPadding(10.dp, 0, 10.dp, 10.dp); addView(box)
        }
        ViewCompat.setOnApplyWindowInsetsListener(wrap) { v, ins ->
            val b = ins.getInsets(WindowInsetsCompat.Type.navigationBars()).bottom
            v.setPadding(10.dp, 0, 10.dp, 10.dp + b); ins
        }
        d.setContentView(wrap)
        d.show()
        // Material re-applies its own (tinted) shape drawable on first layout; wipe it every time it comes back
        d.findViewById<View>(MR.id.design_bottom_sheet)?.apply {
            setBackgroundColor(Color.TRANSPARENT)
            addOnLayoutChangeListener { v, _, _, _, _, _, _, _, _ ->
                if (v.background !is android.graphics.drawable.ColorDrawable) v.setBackgroundColor(Color.TRANSPARENT)
            }
        }
        d.window?.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(Color.TRANSPARENT))
        d.behavior.apply { state = BottomSheetBehavior.STATE_EXPANDED; skipCollapsed = true }
        d.window?.setDimAmount(0.22f)

        // everything behind goes soft while the sheet is up (same trick as the long-press menu focus)
        val tgt = backdrop()
        var k = 0f; var lastR = -1f; var va: ValueAnimator? = null
        fun blur(x: Float) {
            k = x
            if (tgt != null && Feel.sheetBlur && Build.VERSION.SDK_INT >= 31) {
                val r = (14.dp * x / 2f).toInt() * 2f
                if (r != lastR) { lastR = r; tgt.setRenderEffect(if (r > 0.5f) RenderEffect.createBlurEffect(r, r, Shader.TileMode.CLAMP) else null) }
            }
        }
        fun runBlur(to: Float, ms: Long) {
            va?.cancel()
            if (!Feel.animationsOn(ctx)) { blur(to); return }
            va = ValueAnimator.ofFloat(k, to).apply { duration = ms; interpolator = Feel.outEase; addUpdateListener { blur(it.animatedValue as Float) }; start() }
        }
        runBlur(1f, 260)
        d.setOnDismissListener { runBlur(0f, 200); onDismiss?.invoke() }
        return d
    }

    /** Sheet around any custom content (folder style). The content brings its own padding. */
    fun custom(content: View, onDismiss: (() -> Unit)? = null) = shell(content, true, null, onDismiss)

    fun show(title: String, sub: String? = null, lead: View? = null, groups: List<List<SheetRow>>) {
        val animOn = Feel.animationsOn(ctx)
        val body = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL; setPadding(10.dp, 0, 10.dp, 10.dp) }
        val animated = ArrayList<View>()
        var dlg: BottomSheetDialog? = null

        // header: file icon + name + meta
        val head = LinearLayout(ctx).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(16.dp, 8.dp, 16.dp, 14.dp) }
        if (lead != null) head.addView(lead, LinearLayout.LayoutParams(46.dp, 46.dp).apply { marginEnd = 14.dp })
        val titles = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        titles.addView(TextView(ctx).apply {
            text = title; textSize = 17.5f; typeface = st.bold; setTextColor(st.ink); maxLines = 1; ellipsize = TextUtils.TruncateAt.MIDDLE
        })
        if (sub != null) titles.addView(TextView(ctx).apply {
            text = sub; textSize = 13f; typeface = st.face; setTextColor(st.inkVar); maxLines = 1; ellipsize = TextUtils.TruncateAt.END
        }, LinearLayout.LayoutParams(-2, -2).apply { topMargin = 2.dp })
        head.addView(titles, LinearLayout.LayoutParams(0, -2, 1f))
        animated += head

        val cards = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL; setPadding(10.dp, 0, 10.dp, 10.dp) }
        lateinit var scroll: NestedScrollView
        groups.filter { it.isNotEmpty() }.forEachIndexed { gi, g ->
            val col = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
            val light = View(ctx).apply { setBackgroundColor(ColorUtils.setAlphaComponent(st.ink, 0x16)); alpha = 0f; pivotY = 0f }
            g.forEachIndexed { i, r ->
                if (i > 0) col.addView(View(ctx).apply { setBackgroundColor(st.hair) },
                    LinearLayout.LayoutParams(-1, 1).apply { marginStart = if (r.icon != 0) 64.dp else 16.dp })
                col.addView(row(r).also { animated += it }, LinearLayout.LayoutParams(-1, -2))
            }
            val card = Card(ctx, col, light, { scroll.canScrollVertically(1) || scroll.canScrollVertically(-1) }) { act -> dlg?.dismiss(); act() }
                .apply { background = round(st.tonal, 24); clipToOutline = true }
            card.addView(light, FrameLayout.LayoutParams(-1, LIGHT_H))
            card.addView(col, FrameLayout.LayoutParams(-1, -2))
            cards.addView(card, LinearLayout.LayoutParams(-1, -2).apply { if (gi > 0) topMargin = 10.dp })
        }

        scroll = NestedScrollView(ctx).apply { isVerticalScrollBarEnabled = false; overScrollMode = View.OVER_SCROLL_NEVER; addView(cards) }
        val content = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        content.addView(head, LinearLayout.LayoutParams(-1, -2))
        content.addView(scroll, LinearLayout.LayoutParams(-1, -2))

        if (animOn) animated.forEachIndexed { i, v ->
            v.alpha = 0f; v.translationY = 14.dp.toFloat()
            v.animate().alpha(1f).translationY(0f).setStartDelay(50L + i * 24L).setDuration(Feel.pop.settleMs).setInterpolator(Feel.pop).start()
        }
        dlg = shell(content, true, lead, null)
    }

    private fun row(r: SheetRow): View {
        val c = if (r.danger) st.danger else st.ink
        return LinearLayout(ctx).apply {
            gravity = Gravity.CENTER_VERTICAL; setPadding(14.dp, 0, 16.dp, 0); minimumHeight = 56.dp
            if (r.icon != 0) addView(FrameLayout(ctx).apply {
                background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(ColorUtils.setAlphaComponent(c, 0x1A)) }
                addView(ImageView(ctx).apply { setImageResource(r.icon); setColorFilter(c) }, FrameLayout.LayoutParams(20.dp, 20.dp, Gravity.CENTER))
            }, LinearLayout.LayoutParams(36.dp, 36.dp).apply { marginEnd = 14.dp })
            val col = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL; setPadding(0, 9.dp, 0, 9.dp) }
            if (r.act == null && r.sub != null) {            // info row: caption on top, value below
                col.addView(TextView(ctx).apply { text = r.sub; textSize = 12.5f; typeface = st.face; setTextColor(st.inkVar) })
                col.addView(TextView(ctx).apply { text = r.label; textSize = 16f; typeface = st.face; setTextColor(c); setPadding(0, 2.dp, 0, 0) })
            } else {
                col.addView(TextView(ctx).apply { text = r.label; textSize = 16.5f; typeface = st.face; setTextColor(c); maxLines = 1; ellipsize = TextUtils.TruncateAt.MIDDLE })
                if (r.sub != null) col.addView(TextView(ctx).apply { text = r.sub; textSize = 12.5f; typeface = st.face; setTextColor(st.inkVar); maxLines = 1; ellipsize = TextUtils.TruncateAt.MIDDLE })
            }
            addView(col, LinearLayout.LayoutParams(0, -2, 1f))
            if (r.check) addView(ImageView(ctx).apply { setImageResource(R.drawable.ic_check); setColorFilter(st.accent) }, LinearLayout.LayoutParams(22.dp, 22.dp))
            val act = r.act
            if (act != null) tag = act                        // the Card finds tappable rows by this tag
            else setOnLongClickListener {
                (ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("glimfiles", r.label))
                Toast.makeText(ctx, "Copied", Toast.LENGTH_SHORT).show(); true
            }
        }
    }

    /**
     * Group card. Owns the touch for its tappable rows: ONE highlight stretches and slides from row to row under the
     * finger (same behaviour as the long-press menu), the pressed row squishes, release on a row runs it.
     */
    internal class Card(
        ctx: Context, val col: LinearLayout, val light: View, val canScroll: () -> Boolean, val pick: ((() -> Unit)) -> Unit
    ) : FrameLayout(ctx) {
        private var cur: View? = null
        /** Long-press on a tappable row (the row view is passed); the following release then does nothing. */
        var hold: ((View) -> Unit)? = null
        private var fired = false
        private val lp = Runnable {
            val v = cur ?: return@Runnable
            fired = true; performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS); hold?.invoke(v)
        }

        private fun hit(y: Float): View? {
            for (i in 0 until col.childCount) { val c = col.getChildAt(i); if (c.tag != null && y >= c.top && y < c.bottom) return c }
            return null
        }

        override fun onInterceptTouchEvent(e: MotionEvent): Boolean = e.actionMasked == MotionEvent.ACTION_DOWN && hit(e.y) != null

        @Suppress("UNCHECKED_CAST")
        override fun onTouchEvent(e: MotionEvent): Boolean {
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    if (!canScroll()) parent?.requestDisallowInterceptTouchEvent(true)
                    fired = false; removeCallbacks(lp)
                    point(hit(e.y))
                    if (hold != null && cur != null) postDelayed(lp, android.view.ViewConfiguration.getLongPressTimeout().toLong())
                }
                MotionEvent.ACTION_MOVE -> point(hit(e.y))
                MotionEvent.ACTION_UP -> {
                    removeCallbacks(lp)
                    val v = cur; val was = fired; point(null)
                    if (!was) (v?.tag as? (() -> Unit))?.let { pick(it) }
                }
                MotionEvent.ACTION_CANCEL -> { removeCallbacks(lp); point(null) }
            }
            return true
        }

        private fun point(v: View?) {
            if (v === cur) return
            removeCallbacks(lp)
            val prev = cur; cur = v
            prev?.let { squish(it, false) }
            light.animate().cancel()
            if (v == null) { light.animate().alpha(0f).setDuration(140).start(); return }
            squish(v, true)
            val top = v.top.toFloat(); val sy = v.height.toFloat() / LIGHT_H
            if (light.alpha < 0.05f) { light.translationY = top; light.scaleY = sy; light.animate().alpha(1f).setDuration(90).start() }
            else { light.scaleY = light.scaleY * 1.12f; light.animate().translationY(top).scaleY(sy).alpha(1f).setDuration(Feel.flow.settleMs).setInterpolator(Feel.flow).start() }
        }

        private fun squish(v: View, down: Boolean) {
            v.animate().cancel()
            if (v.alpha < 1f || v.translationY != 0f) { v.alpha = 1f; v.translationY = 0f }     // a press during the entrance snaps it done
            val on = Feel.animationsOn(context)
            val sx = if (down) 0.985f else 1f; val sy = if (down) 0.95f else 1f
            if (!on) { v.scaleX = sx; v.scaleY = sy; return }
            if (down) v.animate().scaleX(sx).scaleY(sy).setDuration(Feel.PRESS_MS).setInterpolator(Feel.outEase).start()
            else v.animate().scaleX(1f).scaleY(1f).setDuration(Feel.spring.settleMs).setInterpolator(Feel.spring).start()
        }
    }

    companion object {
        private val LIGHT_H = 56.dp

        /** Tonal group card with the shared gliding highlight. Rows put in [col] opt in by setting tag = their action. */
        fun group(ctx: Context, col: LinearLayout, fill: Int, ink: Int, canScroll: () -> Boolean, hold: ((View) -> Unit)? = null, pick: (() -> Unit) -> Unit): FrameLayout {
            val light = View(ctx).apply { setBackgroundColor(ColorUtils.setAlphaComponent(ink, 0x16)); alpha = 0f; pivotY = 0f }
            return Card(ctx, col, light, canScroll, pick).apply {
                this.hold = hold
                background = GradientDrawable().apply { setColor(fill); cornerRadius = 24.dp.toFloat() }; clipToOutline = true
                addView(light, FrameLayout.LayoutParams(-1, LIGHT_H))
                addView(col, FrameLayout.LayoutParams(-1, -2))
            }
        }

        /** Views spring in one after another (same entrance as the rows of a sheet). */
        fun enter(ctx: Context, views: List<View>, base: Long = 50L, step: Long = 24L) {
            if (!Feel.animationsOn(ctx)) return
            views.forEachIndexed { i, v ->
                v.animate().cancel()
                v.alpha = 0f; v.translationY = 14.dp.toFloat()
                v.animate().alpha(1f).translationY(0f).setStartDelay(base + minOf(i, 9) * step).setDuration(Feel.pop.settleMs).setInterpolator(Feel.pop)
                    .withEndAction { v.animate().setStartDelay(0) }.start()
            }
        }
    }
}

/**
 * Wraps a sheet's content so a change of its height glides instead of jumping: the box grows / shrinks upward from the bottom
 * edge (the sheet stays anchored to the screen bottom, the buttons don't move) and the new rows spring in inside it.
 */
class MorphBox(ctx: Context, private val content: View) : FrameLayout(ctx) {
    private var va: ValueAnimator? = null
    init { clipChildren = true; addView(content, LayoutParams(-1, -2, Gravity.BOTTOM)) }

    /** Runs [change] (which swaps rows around inside the content) and animates the height from what it was to what it became. */
    fun morph(animate: Boolean, change: () -> Unit) {
        if (!animate || !Feel.animationsOn(context) || !isLaidOut || width == 0) { va?.cancel(); reset(); change(); return }
        val from = height
        va?.cancel()
        change()
        content.measure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
        val to = content.measuredHeight
        if (to == from || from <= 0) { reset(); return }
        setH(from)
        va = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = (300 * Feel.speed).toLong(); interpolator = Feel.outEase
            addUpdateListener { setH((from + (to - from) * it.animatedValue as Float).toInt()) }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                var cancelled = false
                override fun onAnimationCancel(a: android.animation.Animator) { cancelled = true }
                override fun onAnimationEnd(a: android.animation.Animator) { if (!cancelled) reset() }
            })
            start()
        }
    }
    private fun setH(h: Int) { val lp = layoutParams ?: return; lp.height = h; layoutParams = lp }
    private fun reset() { val lp = layoutParams ?: return; if (lp.height != -2) { lp.height = -2; layoutParams = lp } }
    override fun onDetachedFromWindow() { va?.cancel(); super.onDetachedFromWindow() }
}
