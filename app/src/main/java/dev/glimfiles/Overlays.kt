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
 * Context menu in the ColorOS 17 / iOS 26 way: a card that grows out of the touch point, with one highlight
 * that stretches and slides from row to row instead of each row lighting up on its own.
 */
class GlassMenu(
    private val ctx: Context, private val items: List<MenuEntry>,
    private val fill: Int, private val rim: Int, private val ink: Int, private val danger: Int, private val hl: Int, private val face: Typeface
) {
    /**
     * [anchor] = the button that opened the menu: the card then morphs out of the button's own rect (and back into it on
     * close), the way Glimkey's popups grow out of a key. Without an anchor it pops out of the touch point as before.
     */
    fun show(parent: View, rawX: Int, rawY: Int, anchor: View? = null, anchorIcon: Int = 0) {
        val dm = ctx.resources.displayMetrics
        val rowH = 48.dp; val pad = 6.dp; val shadow = 14.dp
        val cardW = 236.dp; val cardH = items.size * rowH + pad * 2
        val totalW = cardW + shadow * 2; val totalH = cardH + shadow * 2
        val radius = 26.dp.toFloat()
        val animOn = Feel.animationsOn(ctx)

        val card = FrameLayout(ctx).apply {
            background = GradientDrawable().apply { setColor(fill); cornerRadius = radius; setStroke(1.dp, rim) }
            elevation = 10.dp.toFloat()
        }
        val light = View(ctx).apply {
            background = GradientDrawable().apply { setColor(hl); cornerRadius = 20.dp.toFloat() }; alpha = 0f
        }
        card.addView(light, FrameLayout.LayoutParams(cardW - pad * 2, rowH).apply { setMargins(pad, pad, pad, 0) })
        val col = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL; setPadding(pad, pad, pad, pad) }
        items.forEach { m ->
            val c = if (m.danger) danger else ink
            col.addView(LinearLayout(ctx).apply {
                gravity = Gravity.CENTER_VERTICAL; setPadding(16.dp, 0, 16.dp, 0)
                addView(TextView(ctx).apply { text = m.label; textSize = 16f; typeface = face; setTextColor(c); maxLines = 1 }, LinearLayout.LayoutParams(0, -2, 1f))
                if (m.icon != 0) addView(ImageView(ctx).apply { setImageResource(m.icon); setColorFilter(c) }, LinearLayout.LayoutParams(20.dp, 20.dp))
            }, LinearLayout.LayoutParams(-1, rowH))
        }
        card.addView(col, FrameLayout.LayoutParams(-1, -2))

        val wrap = FrameLayout(ctx).apply {
            clipChildren = false; clipToPadding = false; setPadding(shadow, shadow, shadow, shadow)
            addView(card, FrameLayout.LayoutParams(cardW, cardH))
        }
        val pw = PopupWindow(wrap, totalW, totalH, true).apply { setBackgroundDrawable(ColorDrawable(0)); isOutsideTouchable = true }

        // ---- placement ----
        val px: Int; val py: Int
        val from = RoundRectState(); val to = RoundRectState(0f, 0f, cardW.toFloat(), cardH.toFloat(), radius)
        if (anchor != null) {
            val loc = IntArray(2); anchor.getLocationOnScreen(loc)
            val aw = anchor.width; val ah = anchor.height
            val right = loc[0] + aw / 2 > dm.widthPixels / 2
            val cx = (if (right) loc[0] + aw - cardW else loc[0]).coerceIn(8.dp, maxOf(8.dp, dm.widthPixels - cardW - 8.dp))
            val below = loc[1] + cardH < dm.heightPixels - 24.dp
            val cy = (if (below) loc[1] else loc[1] + ah - cardH).coerceIn(0, maxOf(0, dm.heightPixels - cardH))
            px = cx - shadow; py = cy - shadow
            val l = (loc[0] - cx).toFloat(); val t = (loc[1] - cy).toFloat()
            from.l = l; from.t = t; from.r = l + aw; from.b = t + ah; from.radius = ah / 2f
            if (anchorIcon != 0) card.addView(ImageView(ctx).apply {
                setImageResource(anchorIcon); setColorFilter(ink); alpha = if (animOn) 1f else 0f; tag = "ic"
            }, FrameLayout.LayoutParams(22.dp, 22.dp).apply { leftMargin = (l + (aw - 22.dp) / 2f).toInt(); topMargin = (t + (ah - 22.dp) / 2f).toInt() })
        } else {
            px = (rawX - cardW / 2 - shadow).coerceIn(0, maxOf(0, dm.widthPixels - totalW))
            val below = rawY + totalH < dm.heightPixels - 32.dp
            py = (if (below) rawY - shadow else rawY - totalH + shadow).coerceIn(0, maxOf(0, dm.heightPixels - totalH))
            card.pivotX = (rawX - px - shadow).toFloat().coerceIn(0f, cardW.toFloat())
            card.pivotY = if (below) 0f else cardH.toFloat()
        }

        // ---- close: runs the morph backwards into the button, then [then] ----
        val cur = RoundRectState()
        var run: android.animation.ValueAnimator? = null
        var closing = false
        val icon = card.findViewWithTag<View>("ic")
        fun close(then: (() -> Unit)? = null) {
            if (closing) return
            closing = true
            run?.cancel()
            if (!animOn) { pw.dismiss(); then?.invoke(); return }
            if (anchor != null) {
                col.animate().cancel()
                for (i in 0 until col.childCount) col.getChildAt(i).animate().cancel()
                col.animate().alpha(0f).setDuration(90).start()
                icon?.animate()?.alpha(1f)?.setStartDelay(60)?.setDuration(120)?.start()
                light.animate().cancel(); light.animate().alpha(0f).setDuration(60).start()
                val start = if (cur.r > cur.l) cur.copy() else to.copy()
                run = morphContainer(card, start, from, 210L, Feel.outEase, cur) { pw.dismiss(); then?.invoke() }
            } else {
                card.animate().cancel()
                card.animate().scaleX(.8f).scaleY(.8f).alpha(0f).setDuration(120).setInterpolator(Feel.outEase).withEndAction { pw.dismiss(); then?.invoke() }.start()
            }
        }
        pw.setOnDismissListener { anchor?.alpha = 1f }
        pw.setTouchInterceptor { v, e ->
            val outside = e.actionMasked == MotionEvent.ACTION_OUTSIDE ||
                (e.actionMasked == MotionEvent.ACTION_DOWN && (e.x < 0 || e.y < 0 || e.x >= v.width || e.y >= v.height))
            if (outside) { close(); true } else false
        }

        // ---- the sliding highlight ----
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
                MotionEvent.ACTION_UP -> if (i >= 0) close(items[i].act) else point(-1)
                MotionEvent.ACTION_CANCEL -> point(-1)
            }
            true
        }

        // ---- open ----
        if (anchor != null) {
            anchor.alpha = 0f                       // the card stands in for the button while it is open
            if (animOn) {
                col.alpha = 0f
                for (i in 0 until col.childCount) col.getChildAt(i).apply { alpha = 0f; translationY = -6.dp.toFloat() }
                run = morphContainer(card, from, to, Feel.pop.settleMs, Feel.pop, cur) { run = null }
            }
        } else if (animOn) { card.scaleX = .55f; card.scaleY = .55f; card.alpha = 0f }
        pw.showAtLocation(parent, Gravity.NO_GRAVITY, px, py)
        if (anchor != null && animOn) {
            icon?.animate()?.alpha(0f)?.setDuration(130)?.start()
            col.animate().alpha(1f).setStartDelay(50).setDuration(120).start()
            for (i in 0 until col.childCount) col.getChildAt(i).animate().alpha(1f).translationY(0f)
                .setStartDelay(60L + i * 24L).setDuration(220).setInterpolator(Feel.outEase).start()
        } else if (anchor == null && animOn) {
            card.animate().scaleX(1f).scaleY(1f).alpha(1f).setDuration(Feel.pop.settleMs).setInterpolator(Feel.pop).start()
        }
    }
}

/** Floating capsule at the top for running work (ColorOS 17 Fluid Cloud / Dynamic Island feel). */
class Island(ctx: Context, fill: Int, rim: Int, ink: Int, face: Typeface) : LinearLayout(ctx) {
    private val spin = ProgressBar(ctx).apply { isIndeterminate = true }
    private val label = TextView(ctx).apply { textSize = 14.5f; typeface = face; setTextColor(ink) }
    private var shown = false
    private val hideRun = Runnable {
        shown = false; animate().cancel()
        animate().translationY(-70.dp.toFloat()).alpha(0f).setDuration(180).setInterpolator(Feel.outEase).withEndAction { if (!shown) visibility = View.GONE }.start()
    }

    init {
        orientation = HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
        setPadding(18.dp, 10.dp, 22.dp, 10.dp)
        background = GradientDrawable().apply { setColor(fill); cornerRadius = 999f; setStroke(1.dp, rim) }
        elevation = 8.dp.toFloat()
        addView(spin, LayoutParams(22.dp, 22.dp).apply { marginEnd = 12.dp })
        addView(label)
        visibility = View.GONE
    }

    fun show(msg: String) {
        label.text = msg; spin.visibility = View.VISIBLE
        removeCallbacks(hideRun)
        if (shown) return
        shown = true; animate().cancel()
        visibility = View.VISIBLE; translationY = -70.dp.toFloat(); scaleX = .7f; scaleY = .7f; alpha = 0f
        animate().translationY(0f).scaleX(1f).scaleY(1f).alpha(1f).setDuration(Feel.pop.settleMs).setInterpolator(Feel.pop).start()
    }
    fun finish(msg: String) { spin.visibility = View.GONE; label.text = msg; removeCallbacks(hideRun); postDelayed(hideRun, 700) }
    fun hideNow() { removeCallbacks(hideRun); hideRun.run() }
}
