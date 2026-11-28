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
    fun show(parent: View, rawX: Int, rawY: Int, onDismiss: (() -> Unit)? = null) {
        val dm = ctx.resources.displayMetrics
        val rowH = 48.dp; val pad = 6.dp; val shadow = 14.dp
        val cardW = 236.dp; val cardH = items.size * rowH + pad * 2
        val totalW = cardW + shadow * 2; val totalH = cardH + shadow * 2

        val card = FrameLayout(ctx).apply {
            background = GradientDrawable().apply { setColor(fill); cornerRadius = 26.dp.toFloat(); setStroke(1.dp, rim) }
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
        val pw = PopupWindow(wrap, totalW, totalH, true).apply { setBackgroundDrawable(ColorDrawable(0)); isOutsideTouchable = true; setOnDismissListener { onDismiss?.invoke() } }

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
        card.setOnTouchListener { _, e ->
            val i = if (e.y < pad) -1 else ((e.y - pad) / rowH).toInt().let { if (it in items.indices) it else -1 }
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> point(i)
                MotionEvent.ACTION_UP -> if (i >= 0) { val a = items[i].act; pw.dismiss(); a() } else point(-1)
                MotionEvent.ACTION_CANCEL -> point(-1)
            }
            true
        }

        val px = (rawX - cardW / 2 - shadow).coerceIn(0, maxOf(0, dm.widthPixels - totalW))
        val below = rawY + totalH < dm.heightPixels - 32.dp
        val py = (if (below) rawY - shadow else rawY - totalH + shadow).coerceIn(0, maxOf(0, dm.heightPixels - totalH))
        card.pivotX = (rawX - px - shadow).toFloat().coerceIn(0f, cardW.toFloat())
        card.pivotY = if (below) 0f else cardH.toFloat()
        if (Feel.animationsOn(ctx)) { card.scaleX = .55f; card.scaleY = .55f; card.alpha = 0f }
        pw.showAtLocation(parent, Gravity.NO_GRAVITY, px, py)
        if (Feel.animationsOn(ctx)) card.animate().scaleX(1f).scaleY(1f).alpha(1f).setDuration(Feel.pop.settleMs).setInterpolator(Feel.pop).start()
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
    fun update(msg: String) { label.text = msg }
    fun finish(msg: String) { spin.visibility = View.GONE; label.text = msg; removeCallbacks(hideRun); postDelayed(hideRun, 700) }
    fun hideNow() { removeCallbacks(hideRun); hideRun.run() }
}
