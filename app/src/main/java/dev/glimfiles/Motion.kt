package dev.glimfiles

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.graphics.RenderEffect
import android.graphics.Shader
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.animation.Interpolator
import android.view.animation.LinearInterpolator
import android.view.animation.PathInterpolator
import android.widget.ImageView
import android.widget.TextView
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.round
import kotlin.math.sin
import kotlin.math.sqrt

/** Damped-spring step response as an Interpolator (from Glimkey's Motion.kt). */
class SpringInterpolator(damping: Float = 0.62f, omega: Float = 22f) : Interpolator {
    private val zeta = damping.toDouble().coerceIn(0.05, 0.999)
    private val w = omega.toDouble()
    private val wd = w * sqrt(1.0 - zeta * zeta)
    private val k = zeta * w / wd
    private val seconds = 4.6 / (zeta * w)
    val settleMs: Long get() = (seconds * 1000).toLong()
    override fun getInterpolation(x: Float): Float {
        if (x >= 1f) return 1f
        val t = x * seconds
        return (1.0 - exp(-zeta * w * t) * (cos(wd * t) + k * sin(wd * t))).toFloat()
    }
}

enum class BlurDir(val mx: Float, val my: Float) { UP(0f, -1f), DOWN(0f, 1f), LEFT(-1f, 0f), RIGHT(1f, 0f) }

/** Same numbers as Glimkey's SettingsFeel + BlurTextTokens, so Glimfiles moves like the keyboard does. */
object Feel {
    const val PRESS_MS = 65L
    val spring = SpringInterpolator(0.80f, 17f)     // release of a pressed control: a soft landing, no snap
    val pop = SpringInterpolator(0.88f, 15f)        // something changing state / appearing: slow arrival, barely any overshoot
    val flow = SpringInterpolator(0.92f, 14f)
    val bubble = SpringInterpolator(0.80f, 11f)     // the dock bubble: a long, soft glide with a hint of overshoot
    val outEase = PathInterpolator(0.2f, 0f, 0f, 1f)
    val inEase = PathInterpolator(0.05f, 0.7f, 0.1f, 1f)
    // user tweaks (Settings page): master switch, speed multiplier, page-transition style, blur behind sheets
    var userAnim = true
    var speed = 1f
    var style = 0                                   // 0 blur, 1 slide, 2 fade, 3 none
    var sheetBlur = true
    var edgeMode = 1                                // under the top buttons / above the dock: 0 off, 1 soft gradient fade, 2 glass blur
    val OUT_MS: Long get() = (190 * speed).toLong()
    val IN_MS: Long get() = (300 * speed).toLong()
    val IN_DELAY_MS: Long get() = (70 * speed).toLong()
    val TOTAL_MS: Long get() = IN_DELAY_MS + IN_MS
    const val SCALE_MIN = 0.90f; const val SHIFT_DP = 5f; const val MAX_BLUR_DP = 6f

    fun animationsOn(c: Context) = userAnim && Settings.Global.getFloat(c.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) != 0f

    /**
     * Rounded press highlight for rows that sit flush inside a grouped card (their own shape has square corners, so scaling them
     * looked like a square slab). A soft pill fades in under the finger instead, and the row itself never moves.
     */
    @SuppressLint("ClickableViewAccessibility")
    fun glow(v: View, color: Int) {
        val d = v.resources.displayMetrics.density
        val g = PressGlow(color, 18f * d, 6f * d, 3f * d)
        v.foreground = g
        v.setTag(R.id.press_glow, g)
        v.setOnTouchListener { view, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> g.set(true, animationsOn(view.context))
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> g.set(false, animationsOn(view.context))
            }
            false
        }
    }
    /** A popup can swallow the ACTION_UP, so whoever opens one resets the highlight by hand. */
    fun clearGlow(v: View) { (v.getTag(R.id.press_glow) as? PressGlow)?.set(false, false) }

    /** Keycap press: quick shrink, spring back on release. Never consumes the touch. */
    @SuppressLint("ClickableViewAccessibility")
    fun press(v: View, scale: Float) {
        v.setOnTouchListener { view, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    view.animate().cancel()
                    if (!animationsOn(view.context)) { view.scaleX = scale; view.scaleY = scale }
                    else view.animate().scaleX(scale).scaleY(scale).setDuration(PRESS_MS).setInterpolator(outEase).start()
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    view.animate().cancel()
                    if (!animationsOn(view.context)) { view.scaleX = 1f; view.scaleY = 1f }
                    else view.animate().scaleX(1f).scaleY(1f).setDuration(spring.settleMs).setInterpolator(spring).start()
                }
            }
            false
        }
    }
}

/** ColorOS 17 squish: the control stretches wider and flatter under the finger, then springs back. Never consumes the touch. */
@SuppressLint("ClickableViewAccessibility")
fun Feel.squish(v: View, sx: Float = 1.07f, sy: Float = 0.91f) {
    v.setOnTouchListener { view, e ->
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                view.animate().cancel()
                if (!animationsOn(view.context)) { view.scaleX = sx; view.scaleY = sy }
                else view.animate().scaleX(sx).scaleY(sy).setDuration(PRESS_MS).setInterpolator(outEase).start()
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                view.animate().cancel()
                if (!animationsOn(view.context)) { view.scaleX = 1f; view.scaleY = 1f }
                else view.animate().scaleX(1f).scaleY(1f).setDuration(spring.settleMs).setInterpolator(spring).start()
            }
        }
        false
    }
}

/** s: 0 = in place, 1 = gone. sign -1 leaves along [dir], +1 arrives along it. Whole-block version: no blur (too heavy). */
internal fun View.fx(s: Float, dir: BlurDir, sign: Int) {
    val c = s.coerceIn(0f, 1f); val k = 1f - c
    val dn = resources.displayMetrics.density
    when (Feel.style) {
        1 -> { alpha = k; scaleX = 1f; scaleY = 1f; val d = -sign * 28f * dn * c; translationX = dir.mx * d; translationY = dir.my * d }
        2 -> { alpha = k; scaleX = 1f; scaleY = 1f; translationX = 0f; translationY = 0f }
        else -> {
            alpha = k * k
            val sc = 1f - (1f - Feel.SCALE_MIN) * 0.5f * c
            scaleX = sc; scaleY = sc
            val d = -sign * Feel.SHIFT_DP * 1.5f * dn * c
            translationX = dir.mx * d; translationY = dir.my * d
        }
    }
}

/** Text version: the same, plus a real blur on Android 12+. */
internal fun View.blurFx(s: Float, dir: BlurDir, sign: Int, strength: Float = 1f) {
    val c = s.coerceIn(0f, 1f); val k = 1f - c
    val st = Feel.style
    alpha = (getTag(R.id.rest_alpha) as? Float ?: 1f) * (if (st == 0) k * k else k)      // rest_alpha: a label that is meant to sit hidden (the collapsed top-bar title) stays hidden after a text swap
    val sc = if (st == 0) 1f - (1f - Feel.SCALE_MIN) * c else 1f
    scaleX = sc; scaleY = sc
    val d = if (st == 2) 0f else -sign * Feel.SHIFT_DP * (if (st == 1) 3f else 1.5f) * resources.displayMetrics.density * c
    translationX = dir.mx * d; translationY = dir.my * d
    if (Build.VERSION.SDK_INT >= 31) {
        val r = if (st != 0) 0f else round(Feel.MAX_BLUR_DP * strength * resources.displayMetrics.density * c / 0.25f) * 0.25f
        if ((getTag(R.id.blur_fx_radius) as? Float) != r) {
            setTag(R.id.blur_fx_radius, r)
            setRenderEffect(if (r > 0f) RenderEffect.createBlurEffect(r, r, Shader.TileMode.DECAL) else null)
        }
    }
}

/** Blur Replace for a block of UI (a snapshot of the old leaves, the new arrives) and for a label. */
class Swapper(private val ctx: Context) {
    private var cleanup: (() -> Unit)? = null
    private val textAnims = HashMap<TextView, ValueAnimator>()     // one per label, so title / subtitle / buttons can blur-replace together
    private val lastTexts = HashMap<TextView, Long>()
    private var snap: Bitmap? = null

    fun swap(host: ViewGroup, dir: BlurDir, kids: () -> List<View>, change: () -> Unit) {
        cleanup?.invoke(); cleanup = null
        val holder = host.parent as? ViewGroup
        if (holder == null || host.width <= 0 || host.height <= 0 || !Feel.animationsOn(ctx) || Feel.style == 3) { change(); return }
        val w = host.width; val h = host.height
        // Full-resolution snapshot, parked on the PARENT so it animates on its own. (On the host it inherited the host's
        // own fade and scale, so the old page was invisible at the start and the move looked blurry and cut.)
        val bmp = snap?.takeIf { !it.isRecycled && it.width == w && it.height == h }?.also { it.eraseColor(0) }
            ?: Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also { snap = it }
        host.draw(Canvas(bmp))
        val ghost = ImageView(ctx).apply { setImageBitmap(bmp); scaleType = ImageView.ScaleType.FIT_XY; layout(host.left, host.top, host.right, host.bottom) }
        change()
        val views = kids()
        holder.overlay.add(ghost)
        views.forEach { it.fx(1f, dir, 1) }
        val a = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = Feel.TOTAL_MS; interpolator = LinearInterpolator()
            addUpdateListener {
                val ms = it.animatedFraction * Feel.TOTAL_MS
                ghost.fx(Feel.outEase.getInterpolation((ms / Feel.OUT_MS).coerceIn(0f, 1f)), dir, -1)
                val x = ((ms - Feel.IN_DELAY_MS) / Feel.IN_MS).coerceIn(0f, 1f)
                views.forEach { v -> v.fx(1f - Feel.inEase.getInterpolation(x), dir, 1) }
            }
        }
        val done = { holder.overlay.remove(ghost); views.forEach { it.fx(0f, dir, 1) }; cleanup = null }
        a.addListener(object : AnimatorListenerAdapter() { override fun onAnimationEnd(an: Animator) { if (cleanup != null) done() } })
        cleanup = { a.removeAllListeners(); a.cancel(); done() }
        a.start()
    }

    fun swapText(tv: TextView, text: String, dir: BlurDir) {
        if (tv.text.toString() == text) return
        val now = SystemClock.uptimeMillis(); val rapid = now - (lastTexts[tv] ?: 0L) < 160; lastTexts[tv] = now
        textAnims.remove(tv)?.let { it.removeAllListeners(); it.cancel() }
        if (rapid || tv.width <= 0 || !Feel.animationsOn(ctx) || Feel.style == 3) { tv.text = text; tv.blurFx(0f, dir, 1); return }
        val total = Feel.OUT_MS + Feel.IN_MS
        var swapped = false
        textAnims[tv] = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = total; interpolator = LinearInterpolator()
            addUpdateListener {
                val ms = it.animatedFraction * total
                if (ms < Feel.OUT_MS) tv.blurFx(Feel.outEase.getInterpolation(ms / Feel.OUT_MS), dir, -1)
                else {
                    if (!swapped) { swapped = true; tv.text = text }
                    tv.blurFx(1f - Feel.inEase.getInterpolation(((ms - Feel.OUT_MS) / Feel.IN_MS).coerceIn(0f, 1f)), dir, 1)
                }
            }
            addListener(object : AnimatorListenerAdapter() { override fun onAnimationEnd(an: Animator) { tv.text = text; tv.blurFx(0f, dir, 1); textAnims.remove(tv) } })
            start()
        }
    }
}

/** Rounded, inset, fading highlight used by [Feel.glow]. */
class PressGlow(private val color: Int, private val radius: Float, private val insetX: Float, private val insetY: Float) : Drawable() {
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val r = RectF()
    private var a = 0f
    private var anim: ValueAnimator? = null
    fun set(on: Boolean, animate: Boolean) {
        anim?.cancel()
        val to = if (on) 1f else 0f
        if (!animate) { a = to; invalidateSelf(); return }
        anim = ValueAnimator.ofFloat(a, to).apply {
            duration = if (on) 90L else 240L
            addUpdateListener { a = it.animatedValue as Float; invalidateSelf() }
            start()
        }
    }
    override fun draw(c: Canvas) {
        if (a <= 0.001f) return
        p.color = color; p.alpha = (((color ushr 24) and 0xFF) * a).toInt()
        r.set(bounds); r.inset(insetX, insetY)
        c.drawRoundRect(r, radius, radius, p)
    }
    override fun setAlpha(alpha: Int) {}
    override fun setColorFilter(cf: ColorFilter?) {}
    @Deprecated("Deprecated in Java") override fun getOpacity() = PixelFormat.TRANSLUCENT
}
