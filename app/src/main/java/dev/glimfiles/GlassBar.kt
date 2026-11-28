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

/** Selection circle shown in front of rows in Select mode (iOS style). */
class CheckDot(ctx: Context, private val accent: Int) : View(ctx) {
    var on = false; private set
    fun set(v: Boolean, animate: Boolean) {
        val was = on; on = v; invalidate()
        if (animate && v && !was) { scaleX = 0.6f; scaleY = 0.6f; animate().scaleX(1f).scaleY(1f).setDuration(Feel.pop.settleMs).setInterpolator(Feel.pop).start() }
        else if (!v) { animate().cancel(); scaleX = 1f; scaleY = 1f }
    }
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    override fun onDraw(c: Canvas) {
        val w = width.toFloat(); val r = w / 2 - 1.5f.dp
        if (on) {
            p.style = Paint.Style.FILL; p.color = accent; c.drawCircle(w / 2, w / 2, r, p)
            p.style = Paint.Style.STROKE; p.color = Color.WHITE; p.strokeWidth = 2.2f.dp; p.strokeCap = Paint.Cap.ROUND; p.strokeJoin = Paint.Join.ROUND
            val path = Path().apply { moveTo(w * .30f, w * .52f); lineTo(w * .44f, w * .66f); lineTo(w * .71f, w * .36f) }
            c.drawPath(path, p)
        } else {
            p.style = Paint.Style.STROKE; p.strokeWidth = 1.6f.dp; p.color = 0x66808080; c.drawCircle(w / 2, w / 2, r, p)
        }
    }
}
private val Float.dp: Float get() = this * Resources.getSystem().displayMetrics.density

/** iOS-Files-style icons: two-tone folder, a page with an extension badge, an image thumbnail, or a coloured tile. */
class FileIcon(ctx: Context) : View(ctx) {
    private enum class Mode { FOLDER, FILE, TILE }
    private var mode = Mode.FOLDER
    private var color = 0; private var label = ""; private var night = false
    private var key = ""; private var thumb: Bitmap? = null
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 1.dp.toFloat(); color = 0x33808080 }
    private val txt = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; textAlign = Paint.Align.CENTER; typeface = Typeface.DEFAULT_BOLD }
    private val r = RectF()

    fun folder(c: Int) { mode = Mode.FOLDER; color = c; key = ""; thumb = null; invalidate() }
    fun tile(c: Int, l: String) { mode = Mode.TILE; color = c; label = l; key = ""; thumb = null; invalidate() }
    fun file(e: Entry, night: Boolean) {
        mode = Mode.FILE; this.night = night; key = e.path; thumb = null
        val ext = e.name.substringAfterLast('.', "").lowercase()
        label = ext.take(4).uppercase()
        color = when {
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
    fun setThumb(path: String, b: Bitmap) { if (key == path) { thumb = b; invalidate() } }

    override fun onDraw(c: Canvas) {
        val w = width.toFloat(); val h = height.toFloat()
        when (mode) {
            Mode.FOLDER -> {
                fill.color = ColorUtilsDark(color, .78f)
                r.set(w * .04f, h * .14f, w * .46f, h * .40f); c.drawRoundRect(r, 5.dp.toFloat(), 5.dp.toFloat(), fill)
                r.set(w * .04f, h * .22f, w * .96f, h * .84f); c.drawRoundRect(r, 7.dp.toFloat(), 7.dp.toFloat(), fill)
                fill.color = color
                r.set(w * .04f, h * .30f, w * .96f, h * .86f); c.drawRoundRect(r, 7.dp.toFloat(), 7.dp.toFloat(), fill)
            }
            Mode.TILE -> {
                fill.color = color; r.set(0f, 0f, w, h); c.drawRoundRect(r, 10.dp.toFloat(), 10.dp.toFloat(), fill)
                txt.textSize = h * .38f; c.drawText(label, w / 2, h / 2 - (txt.ascent() + txt.descent()) / 2, txt)
            }
            Mode.FILE -> {
                val t = thumb
                if (t != null) {
                    r.set(w * .04f, h * .04f, w * .96f, h * .96f)
                    val side = minOf(t.width, t.height)
                    val src = Rect((t.width - side) / 2, (t.height - side) / 2, (t.width + side) / 2, (t.height + side) / 2)
                    c.save(); val p = Path().apply { addRoundRect(r, 8.dp.toFloat(), 8.dp.toFloat(), Path.Direction.CW) }
                    c.clipPath(p); c.drawBitmap(t, src, r, null); c.restore()
                    c.drawRoundRect(r, 8.dp.toFloat(), 8.dp.toFloat(), line)
                    return
                }
                fill.color = if (night) 0xFF3A3A3C.toInt() else Color.WHITE
                r.set(w * .16f, h * .04f, w * .84f, h * .96f)
                c.drawRoundRect(r, 7.dp.toFloat(), 7.dp.toFloat(), fill); c.drawRoundRect(r, 7.dp.toFloat(), 7.dp.toFloat(), line)
                fill.color = color
                r.set(w * .16f, h * .62f, w * .84f, h * .96f)
                c.save(); c.clipRect(r)
                r.set(w * .16f, h * .04f, w * .84f, h * .96f); c.drawRoundRect(r, 7.dp.toFloat(), 7.dp.toFloat(), fill); c.restore()
                if (label.isNotEmpty()) { txt.textSize = h * (if (label.length > 3) .17f else .21f); c.drawText(label, w / 2, h * .80f - (txt.ascent() + txt.descent()) / 2, txt) }
            }
        }
    }
    private fun ColorUtilsDark(c: Int, f: Float): Int = Color.rgb((Color.red(c) * f).toInt(), (Color.green(c) * f).toInt(), (Color.blue(c) * f).toInt())
}
