package dev.glimfiles

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.*
import android.os.SystemClock
import android.view.Gravity
import android.view.View
import android.view.animation.LinearInterpolator
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.min
import kotlin.math.sin

/**
 * Material 3 Expressive wavy linear progress: the filled part is a travelling sine wave, the rest is a flat track
 * ending in a stop dot. The value follows the real progress with a smooth glide, the wave flattens when the work is done,
 * and without a known value it plays the indeterminate sliding segment.
 */
class WavyProgress(ctx: Context, private val accent: Int) : View(ctx) {
    private val d = resources.displayMetrics.density
    private val strokeW = 5f * d
    private val wavelength = 26f * d
    private val ampMax = 3.2f * d
    private val gap = 7f * d

    private val active = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = strokeW; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND; color = accent }
    private val track = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = strokeW; strokeCap = Paint.Cap.ROUND; color = (accent and 0x00FFFFFF) or (0x40 shl 24) }
    private val dot = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL; color = accent }
    private val path = Path()

    private var target = 0f
    private var shown = 0f
    private var indeterminate = true
    private var amp = ampMax
    private var ampTarget = ampMax
    private var phase = 0f
    private var last = 0L
    private var anim: ValueAnimator? = null

    fun reset(determinate: Boolean) { indeterminate = !determinate; target = 0f; shown = 0f; amp = ampMax; ampTarget = ampMax }
    fun setProgress(p: Float) { indeterminate = false; target = p.coerceIn(0f, 1f) }
    fun finish() { indeterminate = false; target = 1f; ampTarget = 0f }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        anim?.cancel()
        last = SystemClock.uptimeMillis()
        anim = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 1500; repeatCount = ValueAnimator.INFINITE; interpolator = LinearInterpolator()
            addUpdateListener { step(); invalidate() }
            start()
        }
    }
    override fun onDetachedFromWindow() { anim?.cancel(); anim = null; super.onDetachedFromWindow() }

    private fun step() {
        val now = SystemClock.uptimeMillis(); val dt = ((now - last) / 1000f).coerceIn(0f, 0.1f); last = now
        phase = (phase + dt / 1.3f) % 1f
        shown += (target - shown) * (1f - exp(-dt * 9f))              // glide toward the real value
        if (target - shown < 0.002f) shown = target
        amp += (ampTarget - amp) * (1f - exp(-dt * 8f))
    }

    private fun ease(x: Float): Float { val t = x.coerceIn(0f, 1f); return t * t * (3f - 2f * t) }

    private fun wave(c: Canvas, xs: Float, xe: Float, cy: Float) {
        if (xe - xs < 1f) return
        path.reset()
        val fade = 9f * d
        var x = xs
        while (true) {
            val f = ease(min(x - xs, xe - x) / fade)
            val y = cy + amp * f * sin(2.0 * PI * (x / wavelength - phase)).toFloat()
            if (x == xs) path.moveTo(x, y) else path.lineTo(x, y)
            if (x >= xe) break
            x = min(x + 2f * d, xe)
        }
        c.drawPath(path, active)
    }

    override fun onDraw(c: Canvas) {
        val x0 = strokeW / 2; val x1 = width - strokeW / 2; val cy = height / 2f
        if (indeterminate) {
            val t = (SystemClock.uptimeMillis() % 1900L) / 1900f
            c.drawLine(x0, cy, x1, cy, track)
            val s = ease((t - 0.22f) / 0.78f); val e = ease(t / 0.78f)
            wave(c, x0 + s * (x1 - x0), x0 + e * (x1 - x0), cy)
        } else {
            val px = x0 + shown * (x1 - x0)
            if (shown < 0.999f) {
                val ts = px + gap
                if (ts < x1 - strokeW) c.drawLine(ts, cy, x1, cy, track)
                c.drawCircle(x1, cy, 2.2f * d, dot)
            }
            wave(c, x0, px, cy)
        }
    }
}

/** Spinner that turns into a check: a sweeping arc while busy, then it fills and the tick draws itself. */
class StateIcon(ctx: Context, private val accent: Int) : View(ctx) {
    private val d = resources.displayMetrics.density
    private val arc = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 3f * d; strokeCap = Paint.Cap.ROUND; color = accent }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL; color = accent }
    private val tick = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 2.6f * d; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND; color = Color.WHITE }
    private val tickPath = Path()
    private val seg = Path()
    private var f = 0f                    // 0 = busy, 1 = done
    private var pop: ValueAnimator? = null

    fun reset() { pop?.cancel(); f = 0f; invalidate() }
    fun done() {
        pop?.cancel()
        pop = ValueAnimator.ofFloat(f, 1f).apply {
            duration = Feel.pop.settleMs; interpolator = Feel.pop
            addUpdateListener { f = it.animatedValue as Float; invalidate() }
            start()
        }
    }

    override fun onDraw(c: Canvas) {
        val cx = width / 2f; val cy = height / 2f; val r = min(width, height) / 2f - 2f * d
        if (f < 0.02f) {
            val now = SystemClock.uptimeMillis()
            val rot = (now % 1100L) / 1100f * 360f
            val sweep = 80f + 190f * (0.5f + 0.5f * sin(now / 420.0).toFloat())
            c.drawArc(cx - r, cy - r, cx + r, cy + r, rot, sweep, false, arc)
            postInvalidateOnAnimation()
            return
        }
        val k = f.coerceIn(0f, 1.15f)
        c.drawCircle(cx, cy, (r + 2f * d) * k, fill)
        tickPath.reset()
        tickPath.moveTo(cx - r * 0.42f, cy + r * 0.02f); tickPath.lineTo(cx - r * 0.1f, cy + r * 0.34f); tickPath.lineTo(cx + r * 0.46f, cy - r * 0.3f)
        val pm = PathMeasure(tickPath, false)
        seg.reset()
        pm.getSegment(0f, pm.length * ((f - 0.25f) / 0.75f).coerceIn(0f, 1f), seg, true)
        c.drawPath(seg, tick)
    }
}

/**
 * Liquid-glass progress capsule that floats above the dock: state icon + label + percent over a Material 3 Expressive wavy bar.
 * Its width is fixed (set by the owner, centred, with the same side margins as the dock), the glass keeps rendering for as long
 * as the capsule is on screen (an idle glass layer is what used to look see-through / stale), and every show / finish / hide is
 * guarded by a generation counter so a cancelled animation can never leave it half faded or stuck.
 */
class Island(ctx: Context, src: () -> View?, tint: Int, ink: Int, accent: Int, face: Typeface) : FrameLayout(ctx) {
    private val glass = GlassBar(ctx, src, tint).apply { cornerRadius = 30.dp.toFloat() }
    private val icon = StateIcon(ctx, accent)
    private val label = TextView(ctx).apply { textSize = 15f; typeface = face; setTextColor(ink); maxLines = 1 }
    private val pct = TextView(ctx).apply { textSize = 14f; typeface = face; setTextColor(ink); alpha = 0f; fontFeatureSettings = "tnum" }
    private val bar = WavyProgress(ctx, accent)
    private val col = LinearLayout(ctx)
    private var shown = false
    private var gen = 0
    private val hideRun = Runnable { hideNow() }

    /**
     * Height comes from the content, never from the glass layer: a LiquidGlassView asked to measure inside a wrap_content parent
     * answers with all the space on offer, which blew this capsule up to the full screen height.
     */
    override fun onMeasure(wSpec: Int, hSpec: Int) {
        val w = MeasureSpec.getSize(wSpec)
        col.measure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
        super.onMeasure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(col.measuredHeight, MeasureSpec.EXACTLY))
    }

    init {
        addView(glass, LayoutParams(-1, -1))
        addView(GlowRing(ctx).apply { radius = 30.dp.toFloat() }, LayoutParams(-1, -1))
        val row = LinearLayout(ctx).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(icon, LinearLayout.LayoutParams(24.dp, 24.dp).apply { marginEnd = 12.dp })
            addView(label, LinearLayout.LayoutParams(0, -2, 1f))
            addView(pct, LinearLayout.LayoutParams(-2, -2).apply { marginStart = 12.dp })
        }
        col.apply {
            orientation = LinearLayout.VERTICAL; setPadding(22.dp, 15.dp, 22.dp, 16.dp)
            addView(row, LinearLayout.LayoutParams(-1, -2))
            addView(bar, LinearLayout.LayoutParams(-1, 14.dp).apply { topMargin = 10.dp })
        }
        addView(col, LayoutParams(-1, -2))
        visibility = View.GONE; alpha = 0f
    }

    /** [determinate] = percent will follow through [progress]; otherwise the bar plays its indeterminate loop. */
    fun show(msg: String, determinate: Boolean = false) {
        removeCallbacks(hideRun)
        label.text = msg; pct.animate().cancel(); pct.alpha = 0f; pct.text = ""
        icon.reset(); bar.reset(determinate)
        glass.pulse(120_000)                                // live backdrop for as long as it is up
        if (shown) return
        shown = true; gen++
        animate().cancel()
        if (visibility != View.VISIBLE) { visibility = View.VISIBLE; alpha = 0f; translationY = 22.dp.toFloat(); scaleX = .88f; scaleY = .88f }
        animate().translationY(0f).scaleX(1f).scaleY(1f).alpha(1f).setDuration(Feel.pop.settleMs).setInterpolator(Feel.pop).start()
    }

    fun progress(p: Int) {
        if (!shown) return
        pct.text = "$p%"; if (pct.alpha < 1f) pct.animate().alpha(1f).setDuration(160).start()
        bar.setProgress(p / 100f)
    }

    fun update(msg: String) { label.text = msg }

    fun finish(msg: String) {
        if (!shown) return
        label.text = msg
        pct.animate().alpha(0f).setDuration(140).start()
        bar.finish(); icon.done()
        removeCallbacks(hideRun); postDelayed(hideRun, 1400)
        val g = ++gen
        animate().cancel()
        animate().scaleX(1.04f).scaleY(1.04f).alpha(1f).translationY(0f).setDuration(110).setInterpolator(Feel.outEase).withEndAction {
            if (g == gen && shown) animate().scaleX(1f).scaleY(1f).setDuration(Feel.pop.settleMs).setInterpolator(Feel.pop).start()
        }.start()
    }

    fun hideNow() {
        removeCallbacks(hideRun)
        if (!shown && visibility != View.VISIBLE) return
        shown = false
        val g = ++gen
        glass.pulse(400)                                    // keeps rendering while it fades, then goes idle
        animate().cancel()
        animate().translationY(14.dp.toFloat()).scaleX(.94f).scaleY(.94f).alpha(0f).setDuration(200).setInterpolator(Feel.outEase)
            .withEndAction { if (g == gen) { visibility = View.GONE; alpha = 0f } }.start()
    }
}
