package dev.glimfiles

import android.graphics.Path
import android.view.animation.PathInterpolator
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.min

/**
 * Teardrop "liquid morph" motion model, ported to Kotlin from the Liquid Morph Engine of
 * sdegenaar/liquid_glass_widgets (docs/LIQUID_MORPH_ENGINE.md, MIT), which recreates how iOS 26/27 glass menus pour out of
 * their trigger. One underdamped spring (raw value 0 -> ~1.05 -> 1) drives everything:
 *  - the trigger blob ("anchor") shrinks away over the first 40% of the raw value,
 *  - the menu blob travels from the trigger to its place on a back-out curve (the "string pull" overshoot),
 *  - its size follows a separate ease-out, so it keeps stretching after it has arrived,
 *  - a neck joins the two blobs, thickest at peak stretch,
 *  - on close the spring is nudged backwards and the blob settles into the trigger, which then springs back in.
 * Tuned calmer than the original (critically damped feel, mild pull, thin neck): the original reads as bouncy on a phone.
 */
object LiquidMorph {
    const val MASS = 1f
    const val STIFFNESS = 170f          // omega0 ~ 13 rad/s: settles in ~0.35 s (was so front-loaded the blob was full size in ~100 ms)
    const val DAMPING = 21f             // zeta ~ 0.8: a hair of overshoot, then it settles
    const val CLOSE_STIFFNESS = 240f    // closing is quicker than opening
    const val CLOSE_DAMPING = 28f       // zeta ~ 0.9
    const val CLOSE_VELOCITY_HINT = -1.4f
    // Two springs, one per axis (Apple's menus are .spring(bounce ~0.25-0.4) at ~0.35 s; zeta = 1 - bounce).
    // Height is a little softer than width so it lags and overshoots more: that is the organic drop-like stretch.
    const val OPEN_X_K = 480f;  const val OPEN_X_D = 31f     // omega 20.5, zeta 0.61: first reaches the menu at ~0.2 s, ~9 % overshoot, calm by ~0.35 s
    const val OPEN_Y_K = 400f;  const val OPEN_Y_D = 26f     // omega 18.2, zeta 0.55: a bit slower and bouncier
    const val CLOSE_X_K = 560f; const val CLOSE_X_D = 36f    // closing is quicker and tighter
    const val CLOSE_Y_K = 500f; const val CLOSE_Y_D = 33f
    const val ANCHOR_FADE = 0.4f        // anchor is gone once raw reaches this
    const val BACK_AMPLITUDE = 1.15f    // mild pull (original 2.5)
    const val NECK_GAIN = 110f          // neck = |pathT - sizeT| * gain, clamped to 0..NECK_MAX_DP
    const val NECK_MAX_DP = 18f

    val sizeEase = PathInterpolator(0.35f, 0.91f, 0.33f, 0.97f)   // linearToEaseOut

    /** Position curve: overshoots past 1 on the way (string pull), settles on 1. */
    fun backOut(t: Float): Float { val x = t - 1f; return x * x * ((BACK_AMPLITUDE + 1f) * x + BACK_AMPLITUDE) + 1f }

    class Spring {
        var x = 0f; var v = 0f; var target = 0f
        var stiffness = STIFFNESS; var damping = DAMPING
        fun step(dt: Float) {
            var left = dt
            while (left > 0f) {
                val h = min(left, 1f / 240f)
                v += (-stiffness * (x - target) - damping * v) / MASS * h
                x += v * h
                left -= h
            }
        }
        val settled get() = abs(x - target) < 0.0008f && abs(v) < 0.01f
    }

    /**
     * Bridge between the trigger circle (ac, ar) and the closest point of the menu rect, as a pinched bezier blob.
     * Returns null when the two are overlapping or the neck is not stretched.
     */
    fun neck(out: Path, acx: Float, acy: Float, ar: Float, l: Float, t: Float, r: Float, b: Float, rb: Float, blendDp: Float, density: Float): Boolean {
        val half = blendDp.coerceIn(0f, NECK_MAX_DP) * density
        if (half < 1f * density || ar < 2f * density) return false
        val bx = acx.coerceIn(l + rb, r - rb); val by = acy.coerceIn(t + rb, b - rb)
        val dx = bx - acx; val dy = by - acy
        val dist = hypot(dx, dy)
        if (dist < ar * 0.6f) return false
        val ux = dx / dist; val uy = dy / dist; val nx = -uy; val ny = ux
        val wa = min(ar * 0.92f, half); val wb = min(rb * 0.92f, half)
        val wm = min(wa, wb) * 0.42f
        val mx = (acx + bx) / 2f; val my = (acy + by) / 2f
        out.reset()
        out.moveTo(acx + nx * wa, acy + ny * wa)
        out.quadTo(mx + nx * wm, my + ny * wm, bx + nx * wb, by + ny * wb)
        out.lineTo(bx - nx * wb, by - ny * wb)
        out.quadTo(mx - nx * wm, my - ny * wm, acx - nx * wa, acy - ny * wa)
        out.close()
        return true
    }
}
