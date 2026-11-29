package dev.glimfiles

import android.animation.ValueAnimator
import android.graphics.RenderEffect
import android.graphics.Shader
import android.os.Build
import android.view.View
import androidx.core.splashscreen.SplashScreenViewProvider

/**
 * App opening: the system grows the icon into the splash (page colour + big logo), the splash holds until the home is
 * ready, then the logo blurs, swells a little and fades while the splash dissolves and the content springs in top to bottom.
 */
object Opening {
    /** Logo never leaves before this (no flash on fast starts) and never stays longer than MAX_MS (no stuck splash). */
    const val MIN_MS = 700L
    const val MAX_MS = 2500L

    fun play(p: SplashScreenViewProvider, content: List<View>) {
        if (!Feel.animationsOn(p.view.context)) { p.remove(); return }
        val icon = p.iconView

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
        }, 1400)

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
}
