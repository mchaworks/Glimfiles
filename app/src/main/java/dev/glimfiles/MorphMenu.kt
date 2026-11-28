package dev.glimfiles

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Outline
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewOutlineProvider
import android.view.animation.LinearInterpolator
import android.widget.*
import kotlin.math.min

/**
 * Menu of a top button, in the window (not a popup) so it is real liquid glass like the button itself.
 * The glass card IS the button: it starts at the button's rect and flows to the menu's rect (width and height on two
 * different springs so it stretches like liquid, radius following), while the rows blur in one after another. Closing
 * flows back into the button. Idea ported from Glimkey's container morph.
 */
class MorphMenu(
    private val ctx: Context, private val root: FrameLayout, private val src: () -> View?, private val tint: Int,
    private val ink: Int, private val danger: Int, private val hl: Int, private val face: Typeface,
) {
    private var layer: FrameLayout? = null
    private var closer: ((() -> Unit)?) -> Unit = {}
    val isOpen get() = layer != null

    fun dismiss() = closer(null)

    private val wSpring = SpringInterpolator(0.80f, 26f)   // width runs ahead…
    private val hSpring = SpringInterpolator(0.70f, 21f)   // …height follows and overshoots a little: the stretch
    private val total = maxOf(wSpring.settleMs, hSpring.settleMs)

    fun show(anchor: View, anchorIcon: Int, items: List<MenuEntry>) {
        if (layer != null) return
        val dm = ctx.resources.displayMetrics
        val rowH = 48.dp; val pad = 6.dp
        val cardW = 236.dp; val cardH = items.size * rowH + pad * 2
        val radius = 28.dp.toFloat()
        val animOn = Feel.animationsOn(ctx)

        val lay = FrameLayout(ctx).apply { isClickable = true }     // catches taps outside the card
        val card = GlassBar(ctx, src, tint)
        val light = View(ctx).apply {
            background = GradientDrawable().apply { setColor(hl); cornerRadius = 20.dp.toFloat() }; alpha = 0f
        }
        card.addView(light, FrameLayout.LayoutParams(cardW - pad * 2, rowH).apply { setMargins(pad, pad, pad, 0) })
        val col = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL; setPadding(pad, pad, pad, pad) }
        val rows = items.map { m ->
            val c = if (m.danger) danger else ink
            LinearLayout(ctx).apply {
                gravity = Gravity.CENTER_VERTICAL; setPadding(16.dp, 0, 16.dp, 0)
                addView(TextView(ctx).apply { text = m.label; textSize = 16f; typeface = face; setTextColor(c); maxLines = 1 }, LinearLayout.LayoutParams(0, -2, 1f))
                if (m.icon != 0) addView(ImageView(ctx).apply { setImageResource(m.icon); setColorFilter(c) }, LinearLayout.LayoutParams(20.dp, 20.dp))
            }.also { col.addView(it, LinearLayout.LayoutParams(-1, rowH)) }
        }
        card.addView(col, FrameLayout.LayoutParams(cardW, cardH))      // fixed size: the card reveals it, nothing re-wraps while it grows
        card.addView(GlowRing(ctx), FrameLayout.LayoutParams(-1, -1))

        // geometry in root coordinates
        val a = IntArray(2); val r0 = IntArray(2)
        anchor.getLocationInWindow(a); root.getLocationInWindow(r0)
        val ax = a[0] - r0[0]; val ay = a[1] - r0[1]; val aw = anchor.width; val ah = anchor.height
        val rw = root.width; val rh = root.height
        val right = ax + aw / 2 > rw / 2
        val cx = (if (right) ax + aw - cardW else ax).coerceIn(8.dp, maxOf(8.dp, rw - cardW - 8.dp))
        val below = ay + cardH < rh - 24.dp
        val cy = (if (below) ay else ay + ah - cardH).coerceIn(0, maxOf(0, rh - cardH))
        val fL = ax.toFloat(); val fT = ay.toFloat(); val fR = (ax + aw).toFloat(); val fB = (ay + ah).toFloat()
        val tL = cx.toFloat(); val tT = cy.toFloat(); val tR = (cx + cardW).toFloat(); val tB = (cy + cardH).toFloat()

        var cl = fL; var ct = fT; var cr = fR; var cb = fB; var rad = ah / 2f
        val lp = FrameLayout.LayoutParams(aw, ah)
        card.clipToOutline = true
        card.outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(v: View, o: Outline) { o.setRoundRect(0, 0, v.width, v.height, min(rad, min(v.width, v.height) / 2f)) }
        }
        fun apply() {
            lp.leftMargin = cl.toInt(); lp.topMargin = ct.toInt()
            lp.width = maxOf(1, (cr - cl).toInt()); lp.height = maxOf(1, (cb - ct).toInt())
            card.cornerRadius = min(rad, min(lp.width, lp.height) / 2f)
            card.layoutParams = lp; card.invalidateOutline()
        }
        apply()

        val icon = if (anchorIcon != 0) ImageView(ctx).apply { setImageResource(anchorIcon); setColorFilter(ink) } else null
        if (icon != null) card.addView(icon, FrameLayout.LayoutParams(22.dp, 22.dp).apply {
            leftMargin = (aw - 22.dp) / 2; topMargin = (ah - 22.dp) / 2
        })
        lay.addView(card, lp)
        root.addView(lay, FrameLayout.LayoutParams(-1, -1))
        anchor.alpha = 0f                                           // the card stands in for the button while open
        card.pulse(1200)

        var anim: ValueAnimator? = null
        var closing = false
        fun finishClose(then: (() -> Unit)?) {
            root.removeView(lay); layer = null; anchor.alpha = 1f; closer = {}
            then?.invoke()
        }
        fun run(ms: Long, step: (Float) -> Unit, end: () -> Unit) {
            anim?.let { it.removeAllListeners(); it.cancel() }
            anim = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = ms; interpolator = LinearInterpolator()
                addUpdateListener { step(it.animatedFraction * ms) }
                addListener(object : AnimatorListenerAdapter() { override fun onAnimationEnd(an: Animator) { end() } })
                start()
            }
        }

        layer = lay
        closer = close@{ then ->
            if (closing) return@close
            closing = true
            anim?.let { it.removeAllListeners(); it.cancel() }
            light.animate().cancel(); light.animate().alpha(0f).setDuration(60).start()
            if (!animOn) { finishClose(then); return@close }
            val sL = cl; val sT = ct; val sR = cr; val sB = cb; val sRad = rad
            val ms = 260L
            run(ms, { t ->
                val x = (t / ms).coerceIn(0f, 1f)
                val f = Feel.outEase.getInterpolation(x)
                val g = Feel.outEase.getInterpolation(((t - 20f) / (ms - 20f)).coerceIn(0f, 1f))
                cl = sL + (fL - sL) * f; cr = sR + (fR - sR) * f
                ct = sT + (fT - sT) * g; cb = sB + (fB - sB) * g
                rad = sRad + (ah / 2f - sRad) * f
                apply()
                rows.forEach { it.blurFx((t / 110f).coerceIn(0f, 1f), BlurDir.UP, -1) }
                icon?.alpha = ((x - .35f) / .65f).coerceIn(0f, 1f)
            }, { finishClose(then) })
        }
        lay.setOnClickListener { dismiss() }

        // sliding highlight (same behaviour as the long-press menu)
        var curRow = -1
        fun point(i: Int) {
            if (i == curRow) return
            val first = curRow < 0; curRow = i
            light.animate().cancel()
            if (i < 0) { light.animate().alpha(0f).setDuration(120).start(); return }
            val y = (i * rowH).toFloat()
            if (first) { light.translationY = y; light.scaleY = 1f; light.animate().alpha(1f).setDuration(90).start() }
            else { light.scaleY = 1.14f; light.animate().translationY(y).scaleY(1f).alpha(1f).setDuration(Feel.flow.settleMs).setInterpolator(Feel.flow).start() }
        }
        card.setOnTouchListener { _, e ->
            if (closing) return@setOnTouchListener true
            val i = if (e.y < pad) -1 else ((e.y - pad) / rowH).toInt().let { if (it in items.indices) it else -1 }
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> point(i)
                MotionEvent.ACTION_UP -> if (i >= 0) closer(items[i].act) else point(-1)
                MotionEvent.ACTION_CANCEL -> point(-1)
            }
            true
        }

        // ---- open ----
        if (!animOn) {
            cl = tL; ct = tT; cr = tR; cb = tB; rad = radius; apply(); icon?.alpha = 0f
            return
        }
        rows.forEach { it.blurFx(1f, BlurDir.UP, 1) }
        run(total, { t ->
            val fw = wSpring.getInterpolation((t / wSpring.settleMs).coerceIn(0f, 1f))
            val fh = hSpring.getInterpolation((t / hSpring.settleMs).coerceIn(0f, 1f))
            // a menu that opens to the left grows leftwards: the left edge follows the width spring, the top follows the height one
            cl = fL + (tL - fL) * fw; cr = fR + (tR - fR) * fw
            ct = fT + (tT - fT) * fh; cb = fB + (tB - fB) * fh
            rad = ah / 2f + (radius - ah / 2f) * fh
            apply()
            icon?.alpha = (1f - t / 120f).coerceIn(0f, 1f)
            rows.forEachIndexed { i, v ->
                val s = ((t - 50f - i * 26f) / 260f).coerceIn(0f, 1f)
                v.blurFx(1f - Feel.inEase.getInterpolation(s), BlurDir.UP, 1)
            }
        }, {
            cl = tL; ct = tT; cr = tR; cb = tB; rad = radius; apply()
            rows.forEach { it.blurFx(0f, BlurDir.UP, 1) }
        })
    }
}
