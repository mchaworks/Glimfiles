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
 * Floating liquid-glass capsule for running work: label + percent, a Material 3 Expressive wavy bar, and a state icon
 * that becomes a check when the job ends. The capsule pops in on a spring, bounces on completion and slides away.
 */
class Island(ctx: Context, src: () -> View?, tint: Int, ink: Int, accent: Int, face: Typeface) : FrameLayout(ctx) {
    private val glass = GlassBar(ctx, src, tint).apply { cornerRadius = 30.dp.toFloat() }
    private val icon = StateIcon(ctx, accent)
    private val label = TextView(ctx).apply { textSize = 15f; typeface = face; setTextColor(ink); maxLines = 1 }
    private val pct = TextView(ctx).apply { textSize = 14f; typeface = face; setTextColor(ink); alpha = 0f; fontFeatureSettings = "tnum" }
    private val bar = WavyProgress(ctx, accent)
    private var shown = false
    private val hideRun = Runnable {
        shown = false; animate().cancel()
        animate().translationY(-80.dp.toFloat()).scaleX(.9f).scaleY(.9f).alpha(0f).setDuration(220).setInterpolator(Feel.outEase)
            .withEndAction { if (!shown) visibility = View.GONE }.start()
    }

    init {
        addView(glass, LayoutParams(-1, -1))
        val row = LinearLayout(ctx).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(icon, LinearLayout.LayoutParams(24.dp, 24.dp).apply { marginEnd = 12.dp })
            addView(label, LinearLayout.LayoutParams(0, -2, 1f))
            addView(pct, LinearLayout.LayoutParams(-2, -2).apply { marginStart = 12.dp })
        }
        val col = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL; setPadding(20.dp, 15.dp, 20.dp, 17.dp); minimumWidth = 292.dp
            addView(row, LinearLayout.LayoutParams(-1, -2))
            addView(bar, LinearLayout.LayoutParams(-1, 14.dp).apply { topMargin = 11.dp })
        }
        addView(col, LayoutParams(-2, -2))
        visibility = View.GONE
    }

    /** [determinate] = percent will follow through [progress]; otherwise the bar plays its indeterminate loop. */
    fun show(msg: String, determinate: Boolean = false) {
        removeCallbacks(hideRun)
        label.text = msg; pct.animate().cancel(); pct.alpha = 0f; pct.text = ""
        icon.reset(); bar.reset(determinate)
        glass.pulse(1500)
        if (shown) return
        shown = true; animate().cancel()
        visibility = View.VISIBLE; translationY = -80.dp.toFloat(); scaleX = .72f; scaleY = .72f; alpha = 0f
        animate().translationY(0f).scaleX(1f).scaleY(1f).alpha(1f).setDuration(Feel.pop.settleMs).setInterpolator(Feel.pop).start()
    }

    fun progress(p: Int) {
        if (!shown) return
        pct.text = "$p%"; if (pct.alpha < 1f) pct.animate().alpha(1f).setDuration(160).start()
        bar.setProgress(p / 100f)
        glass.pulse(900)
    }

    fun update(msg: String) { label.text = msg }

    fun finish(msg: String) {
        label.text = msg
        pct.animate().alpha(0f).setDuration(140).start()
        bar.finish(); icon.done(); glass.pulse(1600)
        removeCallbacks(hideRun); postDelayed(hideRun, 1200)
        animate().cancel()
        animate().scaleX(1.06f).scaleY(1.06f).setDuration(110).setInterpolator(Feel.outEase).withEndAction {
            animate().scaleX(1f).scaleY(1f).setDuration(Feel.pop.settleMs).setInterpolator(Feel.pop).start()
        }.start()
    }

    fun hideNow() { removeCallbacks(hideRun); hideRun.run() }
}

/** Storage ring: gradient arc with round caps over a soft track, percent in the middle. */
class RingView(ctx: Context, private val accent: Int, private val ink: Int, private val inkVar: Int, private val face: Typeface) : View(ctx) {
    var frac = 0f
        set(v) { field = v.coerceIn(0f, 1f); invalidate() }
    private val d = resources.displayMetrics.density
    private val stroke = 10f * d
    private val trackP = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = stroke; color = (accent and 0x00FFFFFF) or (0x26 shl 24) }
    private val arcP = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = stroke; strokeCap = Paint.Cap.ROUND }
    private val big = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = ink; textAlign = Paint.Align.CENTER; typeface = face; textSize = 19f * d }
    private val small = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = inkVar; textAlign = Paint.Align.CENTER; typeface = face; textSize = 10.5f * d }
    private val oval = RectF()

    private fun lighten(c: Int, f: Float) = Color.rgb((Color.red(c) + (255 - Color.red(c)) * f).toInt(), (Color.green(c) + (255 - Color.green(c)) * f).toInt(), (Color.blue(c) + (255 - Color.blue(c)) * f).toInt())

    override fun onDraw(c: Canvas) {
        val w = width.toFloat(); val h = height.toFloat(); val cx = w / 2; val cy = h / 2
        val rad = min(w, h) / 2 - stroke / 2
        oval.set(cx - rad, cy - rad, cx + rad, cy + rad)
        c.drawCircle(cx, cy, rad, trackP)
        val sweep = if (frac <= 0f) 0f else maxOf(frac * 360f, 6f)
        if (sweep > 0f) {
            val f = (sweep / 360f).coerceIn(0.02f, 0.98f)
            arcP.shader = SweepGradient(cx, cy, intArrayOf(accent, lighten(accent, .45f), lighten(accent, .45f)), floatArrayOf(0f, f, 1f))
            c.save(); c.rotate(-90f, cx, cy); c.drawArc(oval, 0f, sweep, false, arcP); c.restore()
        }
        val pctText = "${(frac * 100).toInt()}%"
        c.drawText(pctText, cx, cy + 2f * d, big)
        c.drawText("used", cx, cy + 15f * d, small)
    }
}
