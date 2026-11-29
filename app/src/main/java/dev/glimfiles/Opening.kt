package dev.glimfiles

import android.animation.ValueAnimator
import android.graphics.RenderEffect
import android.graphics.Shader
import android.os.Build
import android.view.View
import android.view.animation.PathInterpolator
import kotlin.math.PI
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
    /** Shoots off fast (about 70% of the way in the first quarter of the time), then brakes hard and settles: no overshoot. */
    private val glide = PathInterpolator(0.08f, 0.82f, 0.17f, 1f)

    fun play(p: SplashScreenViewProvider, content: List<View>, logo: View? = null) {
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

        if (fly) { flyInto(p, logo!!); return }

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

    /** The splash logo shrinks to the size of [logo] and glides onto it while the splash background fades out underneath. */
    private fun flyInto(p: SplashScreenViewProvider, logo: View) {
        val icon = p.iconView
        val w = icon.width.toFloat()
        val cy = w * 56.7f / 108f                                   // the bars are centred on y = 56.7 of the 108 viewport
        icon.pivotX = w / 2f; icon.pivotY = cy
        val srcW = w * 60.48f * SPLASH_SCALE / 108f
        val at = IntArray(2); icon.getLocationInWindow(at)
        val sx = at[0] + w / 2f; val sy = at[1] + cy
        val bg = p.view.background?.mutate()
        val loc = IntArray(2)
        var lastBlur = -1f
        ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 720; interpolator = glide
            addUpdateListener {
                val k = it.animatedValue as Float
                logo.getLocationInWindow(loc)                       // read every frame: the pill itself is still arriving
                val tx = loc[0] + logo.width / 2f; val ty = loc[1] + logo.height / 2f
                val sc = 1f + (logo.width / srcW - 1f) * k
                icon.scaleX = sc; icon.scaleY = sc; icon.translationX = (tx - sx) * k; icon.translationY = (ty - sy) * k
                // same feel as Mochy's opening: the mark goes soft and a little see-through in flight, then sharpens as it lands
                val bell = sin(PI * k).toFloat()
                icon.alpha = 1f - 0.3f * bell
                if (Build.VERSION.SDK_INT >= 31) {
                    val r = (9.dp * bell / 2f).toInt() * 2f
                    if (r != lastBlur) { lastBlur = r; icon.setRenderEffect(if (r > 0.5f) RenderEffect.createBlurEffect(r, r, Shader.TileMode.CLAMP) else null) }
                }
                val f = (k / 0.6f).coerceIn(0f, 1f)                  // background dissolves over the first part of the flight
                if (bg != null) bg.alpha = ((1f - f) * 255).toInt() else p.view.alpha = 1f - f
            }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                override fun onAnimationEnd(a: android.animation.Animator) { logo.alpha = 1f; p.remove() }
            })
            start()
        }
    }
}
