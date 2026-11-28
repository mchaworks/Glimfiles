package dev.glimfiles

import android.content.Context
import android.content.res.Resources
import android.graphics.*
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.os.SystemClock
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.ViewGroup
import android.widget.FrameLayout
import kotlin.math.abs
import android.view.View
import com.example.liquidglass.LiquidGlassView

val Int.dp: Int get() = (this * Resources.getSystem().displayMetrics.density).toInt()

/** Floating capsule of real liquid glass (same library and tuning as Glimkey's GlassBar). [src] is what slides under it. */
class GlassBar(ctx: Context, private val src: () -> View?, tint: Int) : LiquidGlassView(ctx) {
    private val idle = Runnable { enableDynamicBackground = false; invalidate() }
    init {
        cornerRadius = 999f
        bevelWidth = 20.dp.toFloat()
        refractionHeight = 16.dp.toFloat()
        dispersionStrength = 0.08f
        blurAmount = 0.3f
        glassTint = tint
        enablePressEffect = false
    }
    override fun onAttachedToWindow() { if (backdropSource == null) backdropSource = src(); super.onAttachedToWindow() }
    override fun onDetachedFromWindow() { removeCallbacks(longRun); removeCallbacks(idle); enableDynamicBackground = false; super.onDetachedFromWindow() }
    // ---- long press, then slide across the buttons (iOS 26 / ColorOS 17 dock) ----
    private var slideRow: ViewGroup? = null
    private val hl = View(ctx).apply { alpha = 0f }
    private var dragging = false
    private var cur: View? = null
    private var dx = 0f; private var dy = 0f
    private val longRun = Runnable { beginDrag() }

    fun enableSlide(row: ViewGroup, color: Int) {
        slideRow = row
        hl.background = GradientDrawable().apply { setColor(color); cornerRadius = 999f }
        if (hl.parent == null) addView(hl, 0, FrameLayout.LayoutParams(1, 1))
    }

    private fun superDispatch(e: MotionEvent) = super.dispatchTouchEvent(e)

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (slideRow == null) return super.dispatchTouchEvent(ev)
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> { dx = ev.x; dy = ev.y; dragging = false; removeCallbacks(longRun); postDelayed(longRun, 300) }
            MotionEvent.ACTION_MOVE -> {
                if (dragging) { track(ev.x); return true }
                if (abs(ev.x - dx) > 12.dp || abs(ev.y - dy) > 12.dp) removeCallbacks(longRun)
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                removeCallbacks(longRun)
                if (dragging) { dragging = false; endDrag(ev.actionMasked == MotionEvent.ACTION_UP); return true }
            }
        }
        return super.dispatchTouchEvent(ev)
    }

    private fun beginDrag() {
        val row = slideRow ?: return
        if (row.childCount == 0) return
        dragging = true
        val now = SystemClock.uptimeMillis()
        val c = MotionEvent.obtain(now, now, MotionEvent.ACTION_CANCEL, dx, dy, 0)
        superDispatch(c); c.recycle()
        performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        cur = null; track(dx, true)
    }

    private fun track(x: Float, first: Boolean = false) {
        val row = slideRow ?: return
        var best: View? = null; var d = Float.MAX_VALUE
        for (i in 0 until row.childCount) {
            val c = row.getChildAt(i); val m = abs(row.left + c.left + c.width / 2f - x)
            if (m < d) { d = m; best = c }
        }
        val b = best ?: return
        if (b === cur) return
        cur?.animate()?.scaleX(1f)?.scaleY(1f)?.setDuration(Feel.spring.settleMs)?.setInterpolator(Feel.spring)?.start()
        cur = b
        if (!first) performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        b.animate().cancel()
        b.animate().scaleX(1.14f).scaleY(1.14f).setDuration(Feel.pop.settleMs).setInterpolator(Feel.pop).start()
        val lp = hl.layoutParams as FrameLayout.LayoutParams
        val w = b.width; val h = height - 12.dp
        if (lp.width != w || lp.height != h) { lp.width = w; lp.height = h; lp.topMargin = 6.dp; hl.layoutParams = lp }
        val tx = (row.left + b.left).toFloat()
        hl.animate().cancel()
        if (first) {
            hl.translationX = tx; hl.scaleX = .8f; hl.scaleY = .8f
            hl.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(Feel.pop.settleMs).setInterpolator(Feel.pop).start()
        } else {
            hl.scaleX = 1.2f   // stretches while it travels, then settles
            hl.animate().translationX(tx).scaleX(1f).alpha(1f).setDuration(Feel.flow.settleMs).setInterpolator(Feel.flow).start()
        }
    }

    private fun endDrag(up: Boolean) {
        val t = cur; cur = null
        hl.animate().cancel(); hl.animate().alpha(0f).setDuration(180).start()
        t?.let { it.animate().scaleX(1f).scaleY(1f).setDuration(Feel.spring.settleMs).setInterpolator(Feel.spring).start(); if (up) it.performClick() }
    }

    fun pulse(ms: Long = 400) { enableDynamicBackground = true; removeCallbacks(idle); postDelayed(idle, ms) }
}

/** Thin rim light around a capsule (ColorOS 17 contour glow). Sits on top of the glass and ignores touches. */
class GlowRing(ctx: Context) : View(ctx) {
    private val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 1.2f.dp }
    private val r = RectF()
    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) {
        p.shader = LinearGradient(0f, 0f, w.toFloat(), h.toFloat(), intArrayOf(0xCCFFFFFF.toInt(), 0x12FFFFFF, 0x12FFFFFF, 0x99FFFFFF.toInt()), floatArrayOf(0f, .35f, .65f, 1f), Shader.TileMode.CLAMP)
    }
    override fun onDraw(c: Canvas) { val i = p.strokeWidth / 2; r.set(i, i, width - i, height - i); c.drawRoundRect(r, height / 2f, height / 2f, p) }
}

/** Selection circle shown in front of rows in Select mode (iOS style). */
class CheckDot(ctx: Context, private val accent: Int) : View(ctx) {
    var on = false; private set
    fun set(v: Boolean, animate: Boolean) {
        val was = on; on = v; invalidate()
        if (animate && v && !was) { scaleX = 0.6f; scaleY = 0.6f; animate().scaleX(1f).scaleY(1f).setDuration(Feel.pop.settleMs).setInterpolator(Feel.pop).start() }
        else if (!v) { animate().cancel(); scaleX = 1f; scaleY = 1f }
    }
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    override fun onDraw(c: Canvas) {
        val w = width.toFloat(); val r = w / 2 - 1.5f.dp
        if (on) {
            p.style = Paint.Style.FILL; p.color = accent; c.drawCircle(w / 2, w / 2, r, p)
            p.style = Paint.Style.STROKE; p.color = Color.WHITE; p.strokeWidth = 2.2f.dp; p.strokeCap = Paint.Cap.ROUND; p.strokeJoin = Paint.Join.ROUND
            val path = Path().apply { moveTo(w * .30f, w * .52f); lineTo(w * .44f, w * .66f); lineTo(w * .71f, w * .36f) }
            c.drawPath(path, p)
        } else {
            p.style = Paint.Style.STROKE; p.strokeWidth = 1.6f.dp; p.color = 0x66808080; c.drawCircle(w / 2, w / 2, r, p)
        }
    }
}
private val Float.dp: Float get() = this * Resources.getSystem().displayMetrics.density

/** iOS-Files-style icons: two-tone folder, a page with an extension badge, an image thumbnail, or a coloured tile. */
class FileIcon(ctx: Context) : View(ctx) {
    private enum class Mode { FOLDER, FILE, TILE }
    private var mode = Mode.FOLDER
    private var color = 0; private var label = ""; private var night = false; private var glyph = ""
    private var key = ""; private var thumb: Bitmap? = null
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 1.dp.toFloat(); color = 0x33808080 }
    private val txt = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; textAlign = Paint.Align.CENTER; typeface = Typeface.DEFAULT_BOLD }
    private val r = RectF()

    fun folder(c: Int, g: String = "") { mode = Mode.FOLDER; color = c; glyph = g; key = ""; thumb = null; invalidate() }
    private var iconDr: Drawable? = null
    private var iconShade: Drawable? = null
    fun tile(c: Int, l: String, icon: Int = 0) {
        mode = Mode.TILE; color = c; label = l; glyph = ""; key = ""; thumb = null
        iconDr = if (icon != 0) context.getDrawable(icon)?.mutate()?.also { it.setTint(Color.WHITE) } else null
        iconShade = if (icon != 0) context.getDrawable(icon)?.mutate()?.also { it.setTint(0x55000000) } else null
        invalidate()
    }
    private val gloss = Paint(Paint.ANTI_ALIAS_FLAG)
    private val clip = Path()
    fun file(e: Entry, night: Boolean) {
        mode = Mode.FILE; this.night = night; glyph = ""; key = e.path; thumb = null
        val ext = e.name.substringAfterLast('.', "").lowercase()
        label = ext.take(4).uppercase()
        color = when {
            Archive.isArchive(e.name) -> 0xFFF59E0B.toInt()
            ext in setOf("jpg", "jpeg", "png", "gif", "webp", "heic", "bmp", "svg") -> 0xFF22C55E.toInt()
            ext in setOf("mp4", "mkv", "avi", "mov", "webm", "3gp") -> 0xFFEF4444.toInt()
            ext in setOf("mp3", "flac", "wav", "ogg", "m4a", "opus", "aac") -> 0xFFA855F7.toInt()
            ext == "apk" -> 0xFF10B981.toInt()
            ext in setOf("pdf", "doc", "docx", "xls", "xlsx", "ppt", "pptx") -> 0xFFEC4899.toInt()
            else -> 0xFF8E8E93.toInt()
        }
        invalidate()
    }
    fun setThumb(path: String, b: Bitmap) { if (key == path) { thumb = b; invalidate() } }

    override fun onDraw(c: Canvas) {
        val w = width.toFloat(); val h = height.toFloat()
        when (mode) {
            Mode.FOLDER -> {
                fill.color = ColorUtilsDark(color, .78f)
                r.set(w * .04f, h * .14f, w * .46f, h * .40f); c.drawRoundRect(r, 5.dp.toFloat(), 5.dp.toFloat(), fill)
                r.set(w * .04f, h * .22f, w * .96f, h * .84f); c.drawRoundRect(r, 7.dp.toFloat(), 7.dp.toFloat(), fill)
                fill.color = color
                fill.shader = LinearGradient(0f, h * .30f, 0f, h * .86f, lighten(color, .24f), color, Shader.TileMode.CLAMP)
                r.set(w * .04f, h * .30f, w * .96f, h * .86f); c.drawRoundRect(r, 9.dp.toFloat(), 9.dp.toFloat(), fill)
                fill.shader = null
                if (glyph.isNotEmpty()) { txt.textSize = h * .36f; c.drawText(glyph, w / 2, h * .58f - (txt.ascent() + txt.descent()) / 2, txt) }
            }
            Mode.TILE -> {
                // glossy squircle tile: depth gradient, a soft highlight on the top half, a thin inner rim, glyph with a drop shade
                val rad = w * .30f
                r.set(0f, 0f, w, h)
                fill.shader = LinearGradient(0f, 0f, w * .35f, h, lighten(color, .30f), ColorUtilsDark(color, .86f), Shader.TileMode.CLAMP)
                c.drawRoundRect(r, rad, rad, fill); fill.shader = null
                c.save(); clip.reset(); clip.addRoundRect(r, rad, rad, Path.Direction.CW); c.clipPath(clip)
                gloss.shader = LinearGradient(0f, 0f, 0f, h * .62f, 0x55FFFFFF, 0x00FFFFFF, Shader.TileMode.CLAMP)
                c.drawRect(0f, 0f, w, h * .62f, gloss)
                gloss.shader = RadialGradient(w * .85f, h * 1.05f, w * .9f, 0x33000000, 0x00000000, Shader.TileMode.CLAMP)
                c.drawRect(0f, 0f, w, h, gloss); gloss.shader = null
                c.restore()
                line.color = 0x40FFFFFF; r.set(0.5f.dp, 0.5f.dp, w - 0.5f.dp, h - 0.5f.dp); c.drawRoundRect(r, rad, rad, line); line.color = 0x33808080
                val d = iconDr
                if (d != null) {
                    val z = (h * .58f).toInt(); val x = ((w - z) / 2).toInt(); val y = ((h - z) / 2).toInt()
                    iconShade?.let { it.setBounds(x, y + 1.5f.dp.toInt(), x + z, y + z + 1.5f.dp.toInt()); it.draw(c) }
                    d.setBounds(x, y, x + z, y + z); d.draw(c)
                } else { txt.textSize = h * .38f; c.drawText(label, w / 2, h / 2 - (txt.ascent() + txt.descent()) / 2, txt) }
            }
            Mode.FILE -> {
                val t = thumb
                if (t != null) {
                    r.set(w * .04f, h * .04f, w * .96f, h * .96f)
                    val side = minOf(t.width, t.height)
                    val src = Rect((t.width - side) / 2, (t.height - side) / 2, (t.width + side) / 2, (t.height + side) / 2)
                    c.save(); val p = Path().apply { addRoundRect(r, 8.dp.toFloat(), 8.dp.toFloat(), Path.Direction.CW) }
                    c.clipPath(p); c.drawBitmap(t, src, r, null); c.restore()
                    c.drawRoundRect(r, 8.dp.toFloat(), 8.dp.toFloat(), line)
                    return
                }
                fill.color = if (night) 0xFF3A3A3C.toInt() else Color.WHITE
                r.set(w * .16f, h * .04f, w * .84f, h * .96f)
                c.drawRoundRect(r, 7.dp.toFloat(), 7.dp.toFloat(), fill); c.drawRoundRect(r, 7.dp.toFloat(), 7.dp.toFloat(), line)
                fill.color = color
                r.set(w * .16f, h * .62f, w * .84f, h * .96f)
                c.save(); c.clipRect(r)
                r.set(w * .16f, h * .04f, w * .84f, h * .96f); c.drawRoundRect(r, 7.dp.toFloat(), 7.dp.toFloat(), fill); c.restore()
                if (label.isNotEmpty()) { txt.textSize = h * (if (label.length > 3) .17f else .21f); c.drawText(label, w / 2, h * .80f - (txt.ascent() + txt.descent()) / 2, txt) }
            }
        }
    }
    private fun lighten(c: Int, f: Float): Int = Color.rgb((Color.red(c) + (255 - Color.red(c)) * f).toInt(), (Color.green(c) + (255 - Color.green(c)) * f).toInt(), (Color.blue(c) + (255 - Color.blue(c)) * f).toInt())
    private fun ColorUtilsDark(c: Int, f: Float): Int = Color.rgb((Color.red(c) * f).toInt(), (Color.green(c) * f).toInt(), (Color.blue(c) * f).toInt())
}
