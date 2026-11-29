package dev.glimfiles

import android.content.Context
import android.graphics.*
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import com.example.liquidglass.LiquidGlassView

/**
 * Progressive blur under the floating top controls (or, with [bottom], above the dock): a flat liquid-glass band (blur, no bevel) whose lower part is
 * faded out with a gradient mask, so list rows blur away smoothly under the buttons instead of ending in a hard edge.
 * Ignores touches.
 */
class TopFade(ctx: Context, private val src: () -> View?, tint: Int, private val bottom: Boolean = false) : FrameLayout(ctx) {
    private val glass = LiquidGlassView(ctx).apply {
        cornerRadius = 0f
        bevelWidth = 1f
        refractionHeight = 1f
        dispersionStrength = 0f
        blurAmount = 1f
        glassTint = tint
        enablePressEffect = false
    }
    private val mask = Paint().apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN) }
    private val idle = Runnable { glass.enableDynamicBackground = false; invalidate() }

    // the glass is a little bigger than the band so its 1dp rim (a bright line at the sides and the far edge) falls outside and is clipped
    init { addView(glass, LayoutParams(-1, -1).apply { setMargins((-8).dp, if (bottom) 0 else (-8).dp, (-8).dp, if (bottom) (-8).dp else 0) }) }

    override fun onAttachedToWindow() { if (glass.backdropSource == null) glass.backdropSource = src(); super.onAttachedToWindow() }
    override fun onDetachedFromWindow() { removeCallbacks(idle); glass.enableDynamicBackground = false; super.onDetachedFromWindow() }
    override fun dispatchTouchEvent(ev: MotionEvent) = false

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) {
        val cols = intArrayOf(Color.BLACK, Color.BLACK, 0x66000000, 0)
        // top band is solid at the top edge, bottom band is solid at the bottom edge
        mask.shader = if (bottom) LinearGradient(0f, h.toFloat(), 0f, 0f, cols, floatArrayOf(0f, .5f, .8f, 1f), Shader.TileMode.CLAMP)
        else LinearGradient(0f, 0f, 0f, h.toFloat(), cols, floatArrayOf(0f, .5f, .8f, 1f), Shader.TileMode.CLAMP)
    }

    override fun dispatchDraw(c: Canvas) {
        val n = c.saveLayer(0f, 0f, width.toFloat(), height.toFloat(), null)
        super.dispatchDraw(c)
        c.drawRect(0f, 0f, width.toFloat(), height.toFloat(), mask)
        c.restoreToCount(n)
    }

    fun pulse(ms: Long = 400) { if (!glass.enableDynamicBackground) glass.enableDynamicBackground = true; removeCallbacks(idle); postDelayed(idle, ms) }
}
