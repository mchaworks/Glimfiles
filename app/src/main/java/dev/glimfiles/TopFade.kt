package dev.glimfiles

import android.content.Context
import android.graphics.*
import android.view.View

/**
 * Soft fade under the floating top controls (or, with [bottom], above the dock). This used to be a live liquid-glass blur band, which re-rendered
 * the backdrop on every scroll frame and lagged. Now it is a single eased gradient in the page colour: one cheap rect per frame, no blur, no pulse.
 * Same constructor and API as before, so every call site keeps working. [src] is unused.
 */
class TopFade(ctx: Context, @Suppress("UNUSED_PARAMETER") src: () -> View?, private val tint: Int, private val bottom: Boolean = false) : View(ctx) {
    private val p = Paint()

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) {
        if (h <= 0) return
        // smoothstep ramp: solid at the screen edge, melting into nothing, so there is no visible band edge
        val n = 10
        val a = (Color.alpha(tint) * 1.3f).coerceAtMost(255f)
        val rgb = tint and 0x00FFFFFF
        val cols = IntArray(n + 1); val pos = FloatArray(n + 1)
        for (i in 0..n) {
            val t = i / n.toFloat()
            val k = 1f - t * t * (3f - 2f * t)
            cols[i] = rgb or ((a * k).toInt().coerceIn(0, 255) shl 24); pos[i] = t
        }
        p.shader = if (bottom) LinearGradient(0f, h.toFloat(), 0f, 0f, cols, pos, Shader.TileMode.CLAMP)
        else LinearGradient(0f, 0f, 0f, h.toFloat(), cols, pos, Shader.TileMode.CLAMP)
    }

    override fun onDraw(c: Canvas) { c.drawRect(0f, 0f, width.toFloat(), height.toFloat(), p) }
    override fun onTouchEvent(e: android.view.MotionEvent) = false

    /** Kept for call-site compatibility: nothing to re-render any more. */
    @Suppress("UNUSED_PARAMETER") fun pulse(ms: Long = 400) {}
}
