package dev.glimfiles

import android.content.Context
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.*

class MenuEntry(val label: String, val icon: Int = 0, val danger: Boolean = false, val act: () -> Unit)

/**
 * Context menu in the ColorOS 17 / iOS 26 way: a compact card of real liquid glass that opens next to the pressed row (never on top of it),
 * with one highlight that stretches and slides from row to row instead of each row lighting up on its own.
 * With [host] + [src] it is a glass card inside the window; without them it falls back to a flat popup.
 */
class GlassMenu(
    private val ctx: Context, private val items: List<MenuEntry>,
    private val fill: Int, private val rim: Int, private val ink: Int, private val danger: Int, private val hl: Int, private val face: Typeface,
    private val host: FrameLayout? = null, private val src: (() -> View?)? = null,
) {
    private var closer: (((() -> Unit)?) -> Unit)? = null
    val isOpen get() = closer != null
    fun dismiss() { closer?.invoke(null) }

    /** [avoid]: the pressed row's rectangle in screen coordinates; the menu opens below it, or above it when there is no room, so the file stays visible. */
    fun show(parent: View, rawX: Int, rawY: Int, onDismiss: (() -> Unit)? = null, avoid: android.graphics.Rect? = null) {
        val dm = ctx.resources.displayMetrics
        val rowH = 38.dp; val pad = 4.dp; val shadow = 14.dp; val gap = 8.dp
        val cardW = 196.dp; val cardH = items.size * rowH + pad * 2
        val corner = 22.dp.toFloat()
        val glassOn = host != null && src != null
        val night = isNight(ctx)

        val card: FrameLayout = if (glassOn) GlassBar(ctx, src!!, fill).apply {
            cornerRadius = corner
            blurAmount = 0.9f
            glassTint = (fill and 0x00FFFFFF) or ((if (night) 0x99 else 0xE6) shl 24)
            bevelWidth = 8.dp.toFloat(); refractionHeight = 5.dp.toFloat(); dispersionStrength = 0f
        } else FrameLayout(ctx).apply {
            background = GradientDrawable().apply { setColor(fill); cornerRadius = corner; setStroke(1.dp, rim) }
            elevation = 10.dp.toFloat()
        }
        val light = View(ctx).apply {
            background = GradientDrawable().apply { setColor(hl); cornerRadius = 16.dp.toFloat() }; alpha = 0f
        }
        card.addView(light, FrameLayout.LayoutParams(cardW - pad * 2, rowH).apply { setMargins(pad, pad, pad, 0) })
        val col = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL; setPadding(pad, pad, pad, pad) }
        items.forEach { m ->
            val c = if (m.danger) danger else ink
            col.addView(LinearLayout(ctx).apply {
                gravity = Gravity.CENTER_VERTICAL; setPadding(12.dp, 0, 12.dp, 0)
                addView(TextView(ctx).apply { text = m.label; textSize = 14.5f; typeface = face; setTextColor(c); maxLines = 1 }, LinearLayout.LayoutParams(0, -2, 1f))
                if (m.icon != 0) addView(ImageView(ctx).apply { setImageResource(m.icon); setColorFilter(c) }, LinearLayout.LayoutParams(17.dp, 17.dp))
            }, LinearLayout.LayoutParams(-1, rowH))
        }
        card.addView(col, FrameLayout.LayoutParams(-1, -2))
        if (glassOn) card.addView(GlowRing(ctx).apply { this.radius = corner }, FrameLayout.LayoutParams(-1, -1))

        var cur = -1
        fun point(i: Int) {
            if (i == cur) return
            val first = cur < 0; cur = i
            light.animate().cancel()
            if (i < 0) { light.animate().alpha(0f).setDuration(120).start(); return }
            val y = (i * rowH).toFloat()
            if (first) { light.translationY = y; light.scaleY = 1f; light.animate().alpha(1f).setDuration(90).start() }
            else { light.scaleY = 1.14f; light.animate().translationY(y).scaleY(1f).alpha(1f).setDuration(Feel.flow.settleMs).setInterpolator(Feel.flow).start() }
        }

        // ---- position: beside the pressed row, not on it ----
        val h0 = IntArray(2); (host ?: parent).getLocationOnScreen(h0)
        val top = avoid?.top ?: rawY; val bottom = avoid?.bottom ?: rawY
        val fitsBelow = bottom + gap + cardH < dm.heightPixels - 24.dp
        val cyScreen = (if (fitsBelow) bottom + gap else top - gap - cardH).coerceIn(24.dp, maxOf(24.dp, dm.heightPixels - cardH - 16.dp))
        val cxScreen = (rawX - cardW / 2).coerceIn(10.dp, maxOf(10.dp, dm.widthPixels - cardW - 10.dp))
        val pivX = (rawX - cxScreen).toFloat().coerceIn(0f, cardW.toFloat())
        val pivY = if (fitsBelow) 0f else cardH.toFloat()
        val animOn = Feel.animationsOn(ctx)

        if (glassOn) {
            val h = host!!
            var closing = false
            val lay = FrameLayout(ctx).apply { isClickable = true; elevation = 24.dp.toFloat() }      // full-screen: a tap outside closes; elevation keeps it above the focus ghost
            fun close(then: (() -> Unit)?) {
                if (closing) return
                closing = true
                fun done() { closer = null; h.removeView(lay); onDismiss?.invoke(); then?.invoke() }
                if (!animOn) { done(); return }
                card.animate().cancel()
                card.animate().scaleX(.8f).scaleY(.8f).alpha(0f).setDuration(120).setInterpolator(Feel.outEase).withEndAction { done() }.start()
            }
            closer = { t -> close(t) }
            lay.setOnClickListener { close(null) }
            card.setOnTouchListener { _, e ->
                if (closing) return@setOnTouchListener true
                val i = if (e.y < pad) -1 else ((e.y - pad) / rowH).toInt().let { if (it in items.indices) it else -1 }
                when (e.actionMasked) {
                    MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> point(i)
                    MotionEvent.ACTION_UP -> if (i >= 0) close(items[i].act) else point(-1)
                    MotionEvent.ACTION_CANCEL -> point(-1)
                }
                true
            }
            lay.addView(card, FrameLayout.LayoutParams(cardW, cardH).apply { leftMargin = cxScreen - h0[0]; topMargin = cyScreen - h0[1] })
            card.pivotX = pivX; card.pivotY = pivY
            h.addView(lay, FrameLayout.LayoutParams(-1, -1))
            (card as GlassBar).pulse(2500)
            if (animOn) {
                card.scaleX = .6f; card.scaleY = .6f; card.alpha = 0f
                card.animate().scaleX(1f).scaleY(1f).alpha(1f).setDuration(Feel.pop.settleMs).setInterpolator(Feel.pop).start()
            }
            return
        }

        // ---- fallback: flat popup ----
        val totalW = cardW + shadow * 2; val totalH = cardH + shadow * 2
        val wrap = FrameLayout(ctx).apply {
            clipChildren = false; clipToPadding = false; setPadding(shadow, shadow, shadow, shadow)
            addView(card, FrameLayout.LayoutParams(cardW, cardH))
        }
        val pw = PopupWindow(wrap, totalW, totalH, true).apply { setBackgroundDrawable(ColorDrawable(0)); isOutsideTouchable = true; setOnDismissListener { onDismiss?.invoke() } }
        card.setOnTouchListener { _, e ->
            val i = if (e.y < pad) -1 else ((e.y - pad) / rowH).toInt().let { if (it in items.indices) it else -1 }
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> point(i)
                MotionEvent.ACTION_UP -> if (i >= 0) { val a = items[i].act; pw.dismiss(); a() } else point(-1)
                MotionEvent.ACTION_CANCEL -> point(-1)
            }
            true
        }
        card.pivotX = pivX; card.pivotY = pivY
        if (animOn) { card.scaleX = .55f; card.scaleY = .55f; card.alpha = 0f }
        pw.showAtLocation(parent, Gravity.NO_GRAVITY, cxScreen - shadow, cyScreen - shadow)
        if (animOn) card.animate().scaleX(1f).scaleY(1f).alpha(1f).setDuration(Feel.pop.settleMs).setInterpolator(Feel.pop).start()
    }
}
