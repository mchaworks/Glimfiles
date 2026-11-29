package dev.glimfiles

import android.content.Context
import android.content.res.Configuration
import android.content.res.Resources
import android.graphics.*
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.os.SystemClock
import android.app.Activity
import android.text.Editable
import android.text.TextUtils
import android.text.TextWatcher
import android.view.Gravity
import android.view.Window
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.view.WindowCompat
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.ViewGroup
import android.widget.FrameLayout
import kotlin.math.abs
import kotlin.math.exp
import android.view.View
import com.example.liquidglass.LiquidGlassView

val Int.dp: Int get() = (this * Resources.getSystem().displayMetrics.density).toInt()

fun isNight(c: Context) = c.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES

/**
 * Fill for every liquid-glass surface. Dark mode follows iOS 26 "Customize": a see-through dark pane (the backdrop shows through,
 * heavily blurred) instead of a near-opaque grey slab. Light mode is unchanged.
 */
fun glassFillFor(night: Boolean, surface: Int): Int =
    if (night) Color.argb(0x8C, 0x1A, 0x1B, 0x1D) else (surface and 0x00FFFFFF) or (0xE0 shl 24)

/** Floating capsule of real liquid glass (same library and tuning as Glimkey's GlassBar). [src] is what slides under it. */
class GlassBar(ctx: Context, private val src: () -> View?, tint: Int) : LiquidGlassView(ctx) {
    private val idle = Runnable { enableDynamicBackground = false; invalidate() }
    init {
        cornerRadius = 999f
        if (isNight(ctx)) {
            // dark glass, flat: frosted blur only, no lensing, no colour fringe
            bevelWidth = 6.dp.toFloat()
            refractionHeight = 3.dp.toFloat()
            dispersionStrength = 0f
            blurAmount = 0.6f
        } else {
            bevelWidth = 20.dp.toFloat()
            refractionHeight = 16.dp.toFloat()
            dispersionStrength = 0.08f
            blurAmount = 0.3f
        }
        glassTint = tint
        enablePressEffect = false
    }
    override fun onAttachedToWindow() { if (backdropSource == null) backdropSource = src(); super.onAttachedToWindow() }
    override fun onDetachedFromWindow() { removeCallbacks(longRun); removeCallbacks(follow); removeCallbacks(idle); enableDynamicBackground = false; super.onDetachedFromWindow() }
    // ---- long press, then slide the (single) active-tab bubble across the buttons (iOS 26 / ColorOS 17 dock) ----
    private var slideRow: ViewGroup? = null
    private var bubble: View? = null
    private var dragging = false
    val isDragging: Boolean get() = dragging
    private var cur: View? = null
    private var dx = 0f; private var dy = 0f
    private var tgt = 0f                       // where the finger wants the bubble's centre
    private var wasHidden = false
    private var minX = 0f; private var maxX = 0f
    private val longRun = Runnable { beginDrag() }

    /** [pill] is the grey active-tab bubble that already lives in this bar; the drag moves that same view, so there is only ever one. */
    var onDragStart: (() -> Unit)? = null
    private var lastFrame = 0L
    fun enableSlide(row: ViewGroup, pill: View) { slideRow = row; bubble = pill }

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

    /** Every frame the bubble eases toward the finger and stretches a little with its speed, so it moves like a drop of liquid. */
    private val follow = object : Runnable {
        override fun run() {
            val p = bubble ?: return
            if (!dragging) return
            val now = SystemClock.uptimeMillis(); val dt = ((now - lastFrame) / 1000f).coerceIn(0f, .05f); lastFrame = now
            val a = 1f - exp(-dt * 11f)                       // frame-rate independent easing: soft, never a jump
            val d = (tgt - p.width / 2f) - p.translationX
            p.translationX += d * a
            val k = (abs(d) / (p.width * 2.4f)).coerceAtMost(.16f)
            p.scaleX += ((1.1f + k) - p.scaleX) * a; p.scaleY += ((1.1f - k * .25f) - p.scaleY) * a
            postOnAnimation(this)
        }
    }

    private fun nearest(x: Float): View? {
        val row = slideRow ?: return null
        var best: View? = null; var d = Float.MAX_VALUE
        minX = Float.MAX_VALUE; maxX = -Float.MAX_VALUE
        for (i in 0 until row.childCount) {
            val c = row.getChildAt(i); val mid = row.left + c.left + c.width / 2f
            val m = abs(mid - x)
            if (m < d) { d = m; best = c }
            if (mid < minX) minX = mid; if (mid > maxX) maxX = mid
        }
        return best
    }

    private fun beginDrag() {
        val row = slideRow ?: return; val p = bubble ?: return
        if (row.childCount == 0) return
        val b = nearest(dx) ?: return
        dragging = true
        val now = SystemClock.uptimeMillis()
        val c = MotionEvent.obtain(now, now, MotionEvent.ACTION_CANCEL, dx, dy, 0)
        superDispatch(c); c.recycle()
        performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        val lp = p.layoutParams as FrameLayout.LayoutParams
        val w = b.width - 4.dp; val h = height - 12.dp
        if (lp.width != w || lp.height != h) { lp.width = w; lp.height = h; lp.topMargin = 6.dp; p.layoutParams = lp }
        p.animate().cancel()
        wasHidden = p.alpha < .5f
        if (wasHidden) { p.translationX = row.left + b.left + b.width / 2f - w / 2f; p.scaleX = .8f; p.scaleY = .8f }
        p.animate().alpha(1f).setDuration(120).start()
        tgt = dx.coerceIn(minX, maxX)
        cur = b
        b.animate().cancel()
        b.animate().scaleX(1.14f).scaleY(1.14f).setDuration(Feel.pop.settleMs).setInterpolator(Feel.pop).start()
        onDragStart?.invoke()
        lastFrame = SystemClock.uptimeMillis()
        postOnAnimation(follow)
    }

    private fun track(x: Float) {
        val b = nearest(x) ?: return
        tgt = x.coerceIn(minX, maxX)
        if (b === cur) return
        cur?.animate()?.scaleX(1f)?.scaleY(1f)?.setDuration(Feel.spring.settleMs)?.setInterpolator(Feel.spring)?.start()
        cur = b
        performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        b.animate().cancel()
        b.animate().scaleX(1.14f).scaleY(1.14f).setDuration(Feel.pop.settleMs).setInterpolator(Feel.pop).start()
    }

    private fun endDrag(up: Boolean) {
        val t = cur; cur = null
        val row = slideRow; val p = bubble
        removeCallbacks(follow)
        if (p != null && row != null && t != null) {
            // the bubble glides onto the chosen button; if it was only borrowed (select / paste mode) it melts away afterwards
            val tx = row.left + t.left + t.width / 2f - p.width / 2f
            p.animate().cancel()
            p.animate().translationX(tx).scaleX(1f).scaleY(1f).alpha(if (wasHidden) 0f else 1f)
                        .setDuration((Feel.bubble.settleMs * 1.1f).toLong()).setInterpolator(Feel.bubble).start()
        }
        t?.let { it.animate().scaleX(1f).scaleY(1f).setDuration(Feel.spring.settleMs).setInterpolator(Feel.spring).start(); if (up) it.performClick() }
    }

    fun pulse(ms: Long = 400) { if (!enableDynamicBackground) enableDynamicBackground = true; removeCallbacks(idle); postDelayed(idle, ms) }
}

/**
 * Collapsed page / file title: its own liquid-glass capsule that sizes itself to the text and sits between the two round buttons.
 * [label] is the TextView to feed text swaps into; [pill] is the glass (add it to the owner's pulse list so it re-renders while scrolling).
 */
class TitleCapsule(ctx: Context, src: () -> View?, fill: Int, ink: Int, face: Typeface, initial: String = "") : FrameLayout(ctx) {
    val label = TextView(ctx).apply {
        textSize = MAX_SP; typeface = face; setTextColor(ink); gravity = Gravity.CENTER; maxLines = 1
        ellipsize = TextUtils.TruncateAt.MIDDLE; setPadding(16.dp, 0, 16.dp, 0); includeFontPadding = false
    }
    /** Second line under the name (file size). Hidden until [setSub] is called. */
    private val sub = TextView(ctx).apply {
        textSize = 11f; setTextColor((ink and 0x00FFFFFF) or (0xB3 shl 24)); gravity = Gravity.CENTER; maxLines = 1
        setPadding(16.dp, 0, 16.dp, 0); includeFontPadding = false; visibility = View.GONE
    }
    val pill = GlassBar(ctx, src, fill)
    /** The app mark that sits left of the name on Browse; the opening animation lands the splash logo exactly here. */
    val logo = android.widget.ImageView(ctx).apply { setImageResource(R.drawable.ic_logo); visibility = View.GONE }
    private var logoOn = false
    fun setLogo(on: Boolean) {
        if (logoOn == on) return
        logoOn = on
        logo.visibility = if (on) View.VISIBLE else View.GONE
        label.setPadding(if (on) 8.dp else 16.dp, 0, 16.dp, 0)
        fit()
    }
    init {
        pill.isClickable = false
        val col = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER }
        col.addView(label, LinearLayout.LayoutParams(-1, -2)); col.addView(sub, LinearLayout.LayoutParams(-1, -2))
        val row = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER }
        row.addView(logo, LinearLayout.LayoutParams(20.dp, 16.dp).apply { marginStart = 14.dp })
        row.addView(col, LinearLayout.LayoutParams(-2, -2))
        pill.addView(row, LayoutParams(-1, -1))
        pill.addView(GlowRing(ctx), LayoutParams(-1, -1))
        pill.alpha = 0f; pill.translationY = 6.dp.toFloat(); pill.scaleX = .92f; pill.scaleY = .92f
        addView(pill, LayoutParams(96.dp, 44.dp, Gravity.START or Gravity.CENTER_VERTICAL))
        label.addTextChangedListener(object : TextWatcher {
            override fun afterTextChanged(s: Editable?) { fit() }
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
        })
        addOnLayoutChangeListener { _, l, _, r, _, ol, _, or, _ -> if (r - l != or - ol) fit() }
        label.text = initial
    }
    fun setSub(t: String?) { sub.text = t.orEmpty(); sub.visibility = if (t.isNullOrEmpty()) View.GONE else View.VISIBLE; fit() }

    /** A long name is shrunk (down to MIN_SP) before it is ellipsized; the capsule is as wide as the longer of the two lines. */
    private fun fit() {
        val t = label.text.toString()
        val max = if (width > 0) width else Resources.getSystem().displayMetrics.widthPixels - 220.dp
        val extra = if (logoOn) 26.dp else 0
        val avail = (maxOf(max, 64.dp) - 34.dp - extra).toFloat()
        var sp = MAX_SP
        while (sp > MIN_SP) {
            label.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, sp)
            if (label.paint.measureText(t) <= avail) break
            sp -= 1f
        }
        label.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, sp)
        val sw = if (sub.visibility == View.VISIBLE) sub.paint.measureText(sub.text.toString()) else 0f
        val w = (maxOf(label.paint.measureText(t), sw) + 34.dp + extra).toInt()
        val nw = w.coerceIn(64.dp, maxOf(max, 64.dp))
        val lp = pill.layoutParams as LayoutParams
        if (lp.width != nw) { lp.width = nw; pill.layoutParams = lp }
    }
    fun setShown(on: Boolean) {
        pill.animate().cancel()
        pill.animate().alpha(if (on) 1f else 0f).translationY(if (on) 0f else 6.dp.toFloat()).scaleX(if (on) 1f else .92f).scaleY(if (on) 1f else .92f)
            .setDuration(180).start()
        if (on) pill.pulse(600)
    }
    private companion object { const val MAX_SP = 16f; const val MIN_SP = 11f }
}

/**
 * Status / navigation bar icon colour. HyperOS / MIUI ignore a single early call (the window is re-themed after the splash and on focus),
 * so this is applied again on resume, focus and after the opening, through both the insets controller and the legacy flags.
 * [lightBg] = the page behind the bars is light, so the icons must be dark.
 */
@Suppress("DEPRECATION")
fun applySystemBars(w: Window, lightBg: Boolean) {
    val dv = w.decorView
    WindowCompat.getInsetsController(w, dv).apply { isAppearanceLightStatusBars = lightBg; isAppearanceLightNavigationBars = lightBg }
    var f = dv.systemUiVisibility
    val s = View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR; val n = View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
    f = if (lightBg) f or s or n else f and s.inv() and n.inv()
    if (dv.systemUiVisibility != f) dv.systemUiVisibility = f
}

/** Overall strength of the rim glow (1 = original). Lower = dimmer. */
const val GLOW_STRENGTH = 0.5f
private fun dimGlow(c: Int): Int = (c and 0x00FFFFFF) or ((((c ushr 24) * GLOW_STRENGTH).toInt().coerceIn(0, 255)) shl 24)

/** Thin rim light around a capsule (ColorOS 17 contour glow). Sits on top of the glass and ignores touches. */
class GlowRing(ctx: Context) : View(ctx) {
    private val night = isNight(ctx)
    private val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = if (night) 1f.dp else 1.2f.dp }
    private val inner = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 1f.dp }   // dark mode: the faint second edge that reads as glass thickness
    private val r = RectF()
    /** Corner radius in px; null = full capsule. A menu card must pass its own radius or the ring draws huge arcs across it. */
    var radius: Float? = null
        set(v) { if (field != v) { field = v; invalidate() } }
    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) {
        val pos = floatArrayOf(0f, .35f, .65f, 1f)
        // dark mode: flat, just a hint of light on the top-left and bottom-right edges, plus a barely-there inner edge for thickness
        val cols = if (night) intArrayOf(0x2BFFFFFF, 0x14FFFFFF, 0x14FFFFFF, 0x22FFFFFF) else intArrayOf(0xCCFFFFFF.toInt(), 0x12FFFFFF, 0x12FFFFFF, 0x99FFFFFF.toInt())
        p.shader = LinearGradient(0f, 0f, w.toFloat(), h.toFloat(), IntArray(cols.size) { dimGlow(cols[it]) }, pos, Shader.TileMode.CLAMP)
        if (night) inner.shader = LinearGradient(0f, 0f, w.toFloat(), h.toFloat(), intArrayOf(dimGlow(0x0FFFFFFF), dimGlow(0x05FFFFFF), dimGlow(0x05FFFFFF), dimGlow(0x0AFFFFFF)), pos, Shader.TileMode.CLAMP)
    }
    override fun onDraw(c: Canvas) {
        val i = p.strokeWidth / 2
        val rr = minOf(radius ?: (height / 2f), width / 2f, height / 2f) - i
        if (night) {
            val j = i + inner.strokeWidth + 0.5f.dp
            r.set(j, j, width - j, height - j)
            val ir = maxOf(rr - (j - i), 0f)
            c.drawRoundRect(r, ir, ir, inner)
        }
        r.set(i, i, width - i, height - i)
        c.drawRoundRect(r, rr, rr, p)
    }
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
    private val tick = Path()
    private var tickW = -1f
    override fun onDraw(c: Canvas) {
        val w = width.toFloat(); val r = w / 2 - 1.5f.dp
        if (on) {
            p.style = Paint.Style.FILL; p.color = accent; c.drawCircle(w / 2, w / 2, r, p)
            p.style = Paint.Style.STROKE; p.color = Color.WHITE; p.strokeWidth = 2.2f.dp; p.strokeCap = Paint.Cap.ROUND; p.strokeJoin = Paint.Join.ROUND
            if (tickW != w) { tickW = w; tick.reset(); tick.moveTo(w * .30f, w * .52f); tick.lineTo(w * .44f, w * .66f); tick.lineTo(w * .71f, w * .36f) }
            c.drawPath(tick, p)
        } else {
            p.style = Paint.Style.STROKE; p.strokeWidth = 1.6f.dp; p.color = 0x66808080; c.drawCircle(w / 2, w / 2, r, p)
        }
    }
}
private val Float.dp: Float get() = this * Resources.getSystem().displayMetrics.density

private val IMG_EXT = setOf("jpg", "jpeg", "png", "gif", "webp", "heic", "bmp", "svg")
private val VID_EXT = setOf("mp4", "mkv", "avi", "mov", "webm", "3gp")
private val AUD_EXT = setOf("mp3", "flac", "wav", "ogg", "m4a", "opus", "aac")
private val DOC_EXT = setOf("pdf", "doc", "docx", "xls", "xlsx", "ppt", "pptx")
private val tileStates = HashMap<Int, Drawable.ConstantState?>()      // vector icons parsed once, not on every bind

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
    private val clip = Path()
    private val srcR = Rect()
    private var shader: LinearGradient? = null; private var shaderKey = 0L
    private var clipW = -1; private var clipH = -1

    /** True while this view still shows [path]: lets background thumbnail jobs skip rows that were already recycled. */
    fun isFor(path: String) = key == path

    fun folder(c: Int, g: String = "") { mode = Mode.FOLDER; color = c; glyph = g; key = ""; thumb = null; invalidate() }
    private var iconDr: Drawable? = null
    fun tile(c: Int, l: String, icon: Int = 0) {
        night = (context.resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK) == android.content.res.Configuration.UI_MODE_NIGHT_YES
        mode = Mode.TILE; color = c; label = l; glyph = ""; key = ""; thumb = null
        iconDr = if (icon != 0) tileStates.getOrPut(icon) { context.getDrawable(icon)?.constantState }?.newDrawable(context.resources)?.mutate()?.also { it.setTint(c) } else null
        invalidate()
    }
    fun file(e: Entry, night: Boolean) {
        mode = Mode.FILE; this.night = night; glyph = ""; key = e.path; thumb = null
        val ext = e.name.substringAfterLast('.', "").lowercase()
        label = ext.take(4).uppercase()
        color = when {
            Archive.isArchive(e.name) -> 0xFFF59E0B.toInt()
            ext in IMG_EXT -> 0xFF22C55E.toInt()
            ext in VID_EXT -> 0xFFEF4444.toInt()
            ext in AUD_EXT -> 0xFFA855F7.toInt()
            ext == "apk" -> 0xFF10B981.toInt()
            ext in DOC_EXT -> 0xFFEC4899.toInt()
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
                val sk = (color.toLong() shl 32) xor h.toRawBits().toLong()
                if (shader == null || shaderKey != sk) { shaderKey = sk; shader = LinearGradient(0f, h * .30f, 0f, h * .86f, lighten(color, .24f), color, Shader.TileMode.CLAMP) }
                fill.shader = shader
                r.set(w * .04f, h * .30f, w * .96f, h * .86f); c.drawRoundRect(r, 9.dp.toFloat(), 9.dp.toFloat(), fill)
                fill.shader = null
                if (glyph.isNotEmpty()) { txt.textSize = h * .36f; c.drawText(glyph, w / 2, h * .58f - (txt.ascent() + txt.descent()) / 2, txt) }
            }
            Mode.TILE -> {
                // minimal tonal tile: the colour as a soft wash, the glyph in the full colour, nothing else
                fill.color = (color and 0x00FFFFFF) or ((if (night) 0x38 else 0x22) shl 24)
                r.set(0f, 0f, w, h); c.drawRoundRect(r, w * .30f, w * .30f, fill)
                val d = iconDr
                if (d != null) { val z = (h * .52f).toInt(); val x = ((w - z) / 2).toInt(); val y = ((h - z) / 2).toInt(); d.setBounds(x, y, x + z, y + z); d.draw(c) }
                else { txt.color = color; txt.textSize = h * .36f; c.drawText(label, w / 2, h / 2 - (txt.ascent() + txt.descent()) / 2, txt); txt.color = Color.WHITE }
            }
            Mode.FILE -> {
                val t = thumb
                if (t != null) {
                    r.set(w * .04f, h * .04f, w * .96f, h * .96f)
                    val side = minOf(t.width, t.height)
                    srcR.set((t.width - side) / 2, (t.height - side) / 2, (t.width + side) / 2, (t.height + side) / 2)
                    if (clipW != width || clipH != height) { clipW = width; clipH = height; clip.reset(); clip.addRoundRect(r, 8.dp.toFloat(), 8.dp.toFloat(), Path.Direction.CW) }
                    c.save(); c.clipPath(clip); c.drawBitmap(t, srcR, r, null); c.restore()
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
