package dev.glimfiles

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Shader
import android.provider.MediaStore
import android.view.View
import java.io.File

data class StorageInfo(val title: String, val used: Long, val total: Long, val path: String)
data class CatInfo(val counts: Map<String, Int>)

/** Virtual folders ("@images", "@recent", …) backed by MediaStore, so categories open instantly. */
object Cat {
    class Def(val id: String, val label: String, val icon: Int, val color: Int)
    val defs = listOf(
        Def("images", "Images", R.drawable.ic_image, 0xFF22C55E.toInt()),
        Def("video", "Videos", R.drawable.ic_video, 0xFFEF4444.toInt()),
        Def("audio", "Audio", R.drawable.ic_audio, 0xFFA855F7.toInt()),
        Def("docs", "Documents", R.drawable.ic_doc, 0xFF3B82F6.toInt()),
        Def("apk", "APKs", R.drawable.ic_apk, 0xFF10B981.toInt()),
        Def("zip", "Archives", R.drawable.ic_archive, 0xFFF59E0B.toInt()),
    )

    fun title(id: String) = when (id) { "recent" -> "Recents"; "all" -> "Search"; else -> defs.firstOrNull { it.id == id }?.label ?: id }

    private const val DATA = MediaStore.Files.FileColumns.DATA
    private const val TYPE = MediaStore.Files.FileColumns.MEDIA_TYPE
    private const val SIZE = MediaStore.Files.FileColumns.SIZE
    private const val DATE = MediaStore.Files.FileColumns.DATE_MODIFIED

    private fun exts(vararg e: String) = "(" + e.joinToString(" OR ") { "LOWER($DATA) LIKE '%.$it'" } + ")"

    private fun where(id: String): String {
        val kind = when (id) {
            "images" -> "$TYPE=${MediaStore.Files.FileColumns.MEDIA_TYPE_IMAGE}"
            "video" -> "$TYPE=${MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO}"
            "audio" -> "$TYPE=${MediaStore.Files.FileColumns.MEDIA_TYPE_AUDIO}"
            "docs" -> exts("pdf", "doc", "docx", "xls", "xlsx", "ppt", "pptx", "txt", "csv", "epub", "odt")
            "apk" -> exts("apk")
            "zip" -> exts("zip", "rar", "7z", "tar", "gz", "tgz", "bz2", "xz")
            else -> "$SIZE>0"
        }
        return "$kind AND $SIZE>0 AND $DATA NOT LIKE '%/Android/%' AND $DATA NOT LIKE '%/.%'"
    }

    private val uri get() = MediaStore.Files.getContentUri("external")

    fun count(ctx: Context, id: String): Int =
        ctx.contentResolver.query(uri, arrayOf(MediaStore.Files.FileColumns._ID), where(id), null, null)?.use { it.count } ?: 0

    fun list(ctx: Context, id: String, limit: Int = if (id == "all") 8000 else 4000): List<Entry> {
        val out = ArrayList<Entry>()
        ctx.contentResolver.query(uri, arrayOf(DATA, SIZE, DATE), where(id), null, "$DATE DESC")?.use { c ->
            while (c.moveToNext() && out.size < limit) {
                val p = c.getString(0) ?: continue
                val f = File(p)
                if (!f.isFile) continue
                out += Entry(p, f.name, false, c.getLong(1), c.getLong(2) * 1000, "")
            }
        }
        return out
    }
}

/** Soft colour blobs behind the list. Liquid glass has nothing to refract on a flat page; this gives it something. */
class Ambient(ctx: Context, private val a: Int, private val b: Int, private val c: Int, private val k: Float) : View(ctx) {
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private var shaders: List<RadialGradient> = emptyList()

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) {
        val cols = listOf(a, b, c)
        // x, y (fractions of the view) and radius (fraction of the width)
        val spec = listOf(floatArrayOf(.10f, .08f, .90f), floatArrayOf(1.0f, .40f, .95f), floatArrayOf(.05f, .86f, 1.0f))
        shaders = spec.mapIndexed { i, s ->
            val col = Color.argb((255 * k).toInt(), Color.red(cols[i]), Color.green(cols[i]), Color.blue(cols[i]))
            RadialGradient(w * s[0], h * s[1], w * s[2], intArrayOf(col, col and 0x00FFFFFF), floatArrayOf(0f, 1f), Shader.TileMode.CLAMP)
        }
    }

    override fun onDraw(canvas: Canvas) {
        for (s in shaders) { p.shader = s; canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), p) }
    }
}

/** Thin used/free bar for the storage card. */
class UsageBar(ctx: Context, private val from: Int, private val to: Int, private val track: Int) : View(ctx) {
    var frac = 0f
        set(v) { field = v.coerceIn(0f, 1f); invalidate() }
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val r = android.graphics.RectF()
    override fun onDraw(c: Canvas) {
        val w = width.toFloat(); val h = height.toFloat()
        p.shader = null; p.color = track; r.set(0f, 0f, w, h); c.drawRoundRect(r, h / 2, h / 2, p)
        val fw = maxOf(h, w * frac)
        p.shader = android.graphics.LinearGradient(0f, 0f, fw, 0f, from, to, Shader.TileMode.CLAMP)
        r.set(0f, 0f, fw, h); c.drawRoundRect(r, h / 2, h / 2, p)
        p.shader = null
    }
}
