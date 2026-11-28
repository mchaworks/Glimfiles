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
 *  - on close the spring is kicked backwards (hint -2.5) so the blob rubber-bands into the trigger before it takes over.
 */
object LiquidMorph {
    const val MASS = 1f
    const val STIFFNESS = 120f          // omega0 ~ 11 rad/s
    const val DAMPING = 16f             // zeta ~ 0.73
    const val CLOSE_VELOCITY_HINT = -2.5f
    const val ANCHOR_FADE = 0.4f        // anchor is gone once raw reaches this
    const val BACK_AMPLITUDE = 2.5f
    const val NECK_GAIN = 150f          // neck = |pathT - sizeT| * 150, clamped to 0..28 dp
    const val NECK_MAX_DP = 28f

    val sizeEase = PathInterpolator(0.35f, 0.91f, 0.33f, 0.97f)   // linearToEaseOut

    /** Position curve: overshoots past 1 on the way (string pull), settles on 1. */
    fun backOut(t: Float): Float { val x = t - 1f; return x * x * ((BACK_AMPLITUDE + 1f) * x + BACK_AMPLITUDE) + 1f }

    class Spring {
        var x = 0f; var v = 0f; var target = 0f
        fun step(dt: Float) {
            var left = dt
            while (left > 0f) {
                val h = min(left, 1f / 240f)
                v += (-STIFFNESS * (x - target) - DAMPING * v) / MASS * h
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
