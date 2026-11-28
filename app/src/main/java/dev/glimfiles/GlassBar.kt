package dev.glimfiles

import android.content.Context
import android.content.res.Resources
import android.graphics.*
import android.view.View
import com.example.liquidglass.LiquidGlassView

val Int.dp: Int get() = (this * Resources.getSystem().displayMetrics.density).toInt()

/** Floating capsule of real liquid glass (same library and tuning as Glimkey's GlassBar). [src] is what slides under it. */
class GlassBar(ctx: Context, private val src: () -> View?, tint: Int) : LiquidGlassView(ctx) {
    private val idle = Runnable { enableDynamicBackground = false; invalidate() }
    init {
        cornerRadius = 999f
        bevelWidth = 20.dp.toFloat()
        refractionHeight = 16.dp.toFloat()
        dispersionStrength = 0.08f
        blurAmount = 0.12f
        glassTint = tint
        enablePressEffect = false
    }
    override fun onAttachedToWindow() { if (backdropSource == null) backdropSource = src(); super.onAttachedToWindow() }
    override fun onDetachedFromWindow() { removeCallbacks(idle); enableDynamicBackground = false; super.onDetachedFromWindow() }
    fun pulse(ms: Long = 400) { enableDynamicBackground = true; removeCallbacks(idle); postDelayed(idle, ms) }
}

/** Rounded icon tile: folder shape, or the file extension on a tinted tile. */
class FileIcon(ctx: Context) : View(ctx) {
    private var color = 0; private var label = ""; private var folder = false
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val white = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
    private val txt = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; textAlign = Paint.Align.CENTER; typeface = Typeface.DEFAULT_BOLD }
    fun bind(e: Entry) {
        val ext = e.name.substringAfterLast('.', "").lowercase()
        folder = e.dir; label = ext.take(4).uppercase()
        color = when {
            e.dir -> 0xFF4C8DF6.toInt()
            Archive.isArchive(e.name) -> 0xFFF59E0B.toInt()
            ext in setOf("jpg", "jpeg", "png", "gif", "webp", "heic", "bmp", "svg") -> 0xFF22C55E.toInt()
            ext in setOf("mp4", "mkv", "avi", "mov", "webm", "3gp") -> 0xFFEF4444.toInt()
            ext in setOf("mp3", "flac", "wav", "ogg", "m4a", "opus", "aac") -> 0xFFA855F7.toInt()
            ext == "apk" -> 0xFF10B981.toInt()
            ext in setOf("pdf", "doc", "docx", "xls", "xlsx", "ppt", "pptx") -> 0xFFEC4899.toInt()
            else -> 0xFF8E8E93.toInt()
        }
        invalidate()
    }
    override fun onDraw(c: Canvas) {
        val w = width.toFloat(); val h = height.toFloat()
        fill.color = color
        c.drawRoundRect(0f, 0f, w, h, 12.dp.toFloat(), 12.dp.toFloat(), fill)
        if (folder) {
            val p = Path().apply {
                moveTo(w * .22f, h * .32f); lineTo(w * .43f, h * .32f); lineTo(w * .50f, h * .40f); lineTo(w * .78f, h * .40f)
                lineTo(w * .78f, h * .70f); lineTo(w * .22f, h * .70f); close()
            }
            c.drawPath(p, white)
        } else if (label.isNotEmpty()) {
            txt.textSize = h * if (label.length > 3) .26f else .32f
            c.drawText(label, w / 2, h / 2 - (txt.ascent() + txt.descent()) / 2, txt)
        } else c.drawRoundRect(w * .3f, h * .22f, w * .7f, h * .78f, 5.dp.toFloat(), 5.dp.toFloat(), white)
    }
}
