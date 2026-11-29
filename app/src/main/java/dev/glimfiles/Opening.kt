package dev.glimfiles

import android.animation.ValueAnimator
import android.graphics.RenderEffect
import android.graphics.Shader
import android.os.Build
import android.view.View
import android.view.animation.LinearInterpolator
import android.view.animation.PathInterpolator
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import androidx.core.splashscreen.SplashScreenViewProvider

/**
 * App opening: the system grows the icon into the splash (page colour + big logo), the splash holds until the home is
 * ready, then the logo shrinks and glides into the title pill (it ends up as the small mark beside "Glimfiles") while the splash
 * dissolves and the content springs in top to bottom. Without a target (opened inside a folder) the logo just blurs away.
 */
object Opening {
    /** Logo never leaves before this (no flash on fast starts) and never stays longer than MAX_MS (no stuck splash). */
    const val MIN_MS = 700L
    const val MAX_MS = 2500L
    /** Must match the group scale in drawable/ic_splash.xml; the logo bars are 60.48 of the 108 viewport wide. */
    private const val SPLASH_SCALE = 0.70f
    /** Flight of the logo into the pill. About as long as Mochy's, so the arc and the blur are actually readable. */
    private const val FLY_MS = 640L
    /** After arriving the splash mark keeps following the real mark (the pill can still settle a few px) and only then hands over. */
    private const val TAIL_MS = 400L
    /**
     * The mark travels along one smooth arc, not along two independent axes (that drew an "L": all sideways first, then all up).
     * [flyP] is the progress along the path, and the path itself is the straight line start -> target pushed sideways by a sine bump
     * ([BOW] of the distance at the middle, zero at both ends), so it leaves and lands cleanly and only curves in between.
     */
    private val flyP = PathInterpolator(0.30f, 0f, 0.10f, 1f)
    private val flyS = PathInterpolator(0.30f, 0f, 0.10f, 1f)
    /** How far the arc bulges sideways, as a share of the start-to-target distance. */
    private const val BOW = 0.16f

    fun play(p: SplashScreenViewProvider, content: List<View>, logo: View? = null, pill: View? = null) {
        if (!Feel.animationsOn(p.view.context)) { p.remove(); return }
        val icon = p.iconView
        val fly = logo != null && logo.isAttachedToWindow && logo.width > 0 && icon.width > 0
        if (fly) logo!!.alpha = 0f                  // the real mark appears the instant the splash logo lands on it

        // the content already sits under the splash: hide it, then let it arrive one piece after another
        content.forEachIndexed { i, v ->
            v.animate().cancel()
            v.alpha = 0f; v.translationY = 18.dp.toFloat(); v.scaleX = 0.97f; v.scaleY = 0.97f
            v.animate().alpha(1f).translationY(0f).scaleX(1f).scaleY(1f)
                .setStartDelay(150L + i * 32L).setDuration(Feel.pop.settleMs).setInterpolator(Feel.pop).start()
        }

        // safety net: whatever happens to the animators (recreate, cancelled splash), the page ends fully visible and sharp
        p.view.postDelayed({
            content.forEach { v -> v.animate().cancel(); v.alpha = 1f; v.translationY = 0f; v.scaleX = 1f; v.scaleY = 1f; if (Build.VERSION.SDK_INT >= 31) v.setRenderEffect(null) }
            logo?.alpha = 1f
        }, 1400)

        if (fly) { flyInto(p, logo!!, pill); return }

        // logo: blur + swell + fade
        var last = -1f
        ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 340; interpolator = Feel.outEase
            addUpdateListener {
                val k = it.animatedValue as Float
                icon.alpha = 1f - k; icon.scaleX = 1f + 0.14f * k; icon.scaleY = 1f + 0.14f * k
                if (Build.VERSION.SDK_INT >= 31) {
                    val r = (26.dp * k / 2f).toInt() * 2f
                    if (r != last) { last = r; icon.setRenderEffect(if (r > 0.5f) RenderEffect.createBlurEffect(r, r, Shader.TileMode.CLAMP) else null) }
                }
            }
            start()
        }
        // the splash background dissolves a beat later, so the logo is already going when the page shows through
        p.view.animate().alpha(0f).setStartDelay(140).setDuration(280).setInterpolator(Feel.outEase).withEndAction { p.remove() }.start()
    }

    /**
     * The splash logo shrinks to the size of [logo] and swings onto it along an arc while the splash background fades out underneath.
     * While it moves it is blurred along its own velocity (a real motion blur: wide on the axis it travels fastest on, sharp again when it
     * lands) and goes a little see-through, like Mochy's opening.
     *
     * [pill] is the capsule the real mark lives in. It starts at scale .92 / 6dp low and normally eases to rest *after* the flight, which made
     * the real mark sit ~6dp off from where the splash mark landed (a visible jump). Here it is put at rest first, so the target never moves,
     * and it fades in while the mark is still on its way.
     */
    private fun flyInto(p: SplashScreenViewProvider, logo: View, pill: View?) {
        val icon = p.iconView
        // The system draws the 108-viewport splash drawable 288dp wide, centred on the icon view, whatever size the view itself reports
        // (on Android 12+ the view is smaller than the drawing, so sizing the mark from icon.width made it land ~1.5x too big and pop).
        val drawn = 288.dp.toFloat()
        val pivX = icon.width / 2f
        val pivY = icon.height / 2f + drawn * (56.7f - 54f) / 108f   // the bars are centred on y = 56.7 of the 108 viewport
        icon.pivotX = pivX; icon.pivotY = pivY
        val srcW = drawn * 60.48f * SPLASH_SCALE / 108f
        val at = IntArray(2); icon.getLocationInWindow(at)
        val sx = at[0] + pivX; val sy = at[1] + pivY
        val bg = p.view.background?.mutate()
        val loc = IntArray(2)
        val dp = 1.dp.toFloat()

        if (pill != null) {
            pill.animate().cancel()
            pill.scaleX = 1f; pill.scaleY = 1f; pill.translationY = 0f      // its resting pose: the target stays put
            pill.animate().alpha(1f).setStartDelay(260).setDuration(240).setInterpolator(Feel.outEase).start()
        }

        var px = sx; var py = sy; var pt = 0L
        var lastRx = -1f; var lastRy = -1f
        ValueAnimator.ofFloat(0f, 1f).apply {
            duration = FLY_MS + TAIL_MS; interpolator = LinearInterpolator()
            addUpdateListener {
                val tf = it.animatedFraction * (FLY_MS + TAIL_MS) / FLY_MS      // > 1 during the tail
                val t = tf.coerceAtMost(1f)
                logo.getLocationInWindow(loc)                       // read every frame: the pill itself may still be arriving
                val tx = loc[0] + logo.width / 2f; val ty = loc[1] + logo.height / 2f
                val e = flyP.getInterpolation(t)
                val dx = tx - sx; val dy = ty - sy
                val len = kotlin.math.sqrt(dx * dx + dy * dy).coerceAtLeast(1f)
                // unit normal of the path, on the side that first swings toward the target's x (like Mochy's), scaled by the sine bump
                var nx = dy / len; var ny = -dx / len
                if (nx * dx < 0f) { nx = -nx; ny = -ny }
                val bow = sin(PI * e).toFloat() * len * BOW
                val x = sx + dx * e + nx * bow
                val y = sy + dy * e + ny * bow
                val sc = 1f + (logo.width / srcW - 1f) * flyS.getInterpolation(t)
                icon.scaleX = sc; icon.scaleY = sc; icon.translationX = x - sx; icon.translationY = y - sy

                // speed in dp per 60 Hz frame, per axis
                val now = it.currentPlayTime
                val dt = (now - pt).coerceAtLeast(1L)
                val vx = abs(x - px) / dt * 16.7f / dp; val vy = abs(y - py) / dt * 16.7f / dp
                px = x; py = y; pt = now

                val bell = sin(PI * t).toFloat()
                icon.alpha = 1f - 0.35f * bell
                if (Build.VERSION.SDK_INT >= 31) {
                    // motion blur: stretched along whichever axis it is moving on, plus a soft base so it reads as "in flight"
                    val rx = ((vx * 0.55f).coerceAtMost(13f) + 2.5f * bell) * dp
                    val ry = ((vy * 0.55f).coerceAtMost(13f) + 2.5f * bell) * dp
                    val qx = (rx / 0.5f).toInt() * 0.5f; val qy = (ry / 0.5f).toInt() * 0.5f
                    if (qx != lastRx || qy != lastRy) {
                        lastRx = qx; lastRy = qy
                        icon.setRenderEffect(if (qx > 0.5f || qy > 0.5f) RenderEffect.createBlurEffect(maxOf(qx, 0.01f), maxOf(qy, 0.01f), Shader.TileMode.DECAL) else null)
                    }
                }
                // background dissolves over the first half of the flight
                val f = flyS.getInterpolation((t / 0.55f).coerceIn(0f, 1f))
                if (bg != null) bg.alpha = ((1f - f) * 255).toInt() else p.view.alpha = 1f - f
                // hand over to the real mark in the last stretch: both are at the same spot, so there is no pop
                logo.alpha = ((tf - 1.1f) / 0.3f).coerceIn(0f, 1f)
            }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                override fun onAnimationEnd(a: android.animation.Animator) {
                    logo.alpha = 1f
                    if (Build.VERSION.SDK_INT >= 31) icon.setRenderEffect(null)
                    p.remove()
                }
            })
            start()
        }
    }
}
