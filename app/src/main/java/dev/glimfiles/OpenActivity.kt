package dev.glimfiles

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.webkit.MimeTypeMap
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream

/**
 * "Open with" target: Chrome downloads, WhatsApp documents, other file managers.
 * Resolves the uri to a local file (a real path when readable, otherwise a copy in the cache), then shows it in the
 * viewer, or hands archives to MainActivity. No UI of its own apart from a small "Opening" card while a copy runs.
 */
class OpenActivity : Activity() {
    companion object { const val EXTRA_PATH = "ext_path"; const val EXTRA_NAME = "ext_name" }

    private val ui = Handler(Looper.getMainLooper())

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        val uri = intent?.data
        if (uri == null) { finish(); return }
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER
            setPadding(28.dp, 22.dp, 28.dp, 20.dp)
            background = GradientDrawable().apply { setColor(0xEE202124.toInt()); cornerRadius = 26.dp.toFloat() }
            addView(ProgressBar(this@OpenActivity))
            addView(TextView(this@OpenActivity).apply { text = "Opening\u2026"; setTextColor(Color.WHITE); textSize = 14f; setPadding(0, 10.dp, 0, 0) })
        }
        setContentView(FrameLayout(this).apply { addView(card, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER)) })
        val mime = intent.type
        Thread {
            val r = try { resolve(uri, mime) } catch (_: Throwable) { null }
            ui.post { if (!isFinishing) dispatch(r) }
        }.start()
    }

    private fun dispatch(r: Pair<File, String>?) {
        if (r == null) toast("Couldn't read this file")
        else {
            val (f, name) = r
            when {
                Archive.isArchive(name) && !name.lowercase().endsWith(".apk") ->
                    startActivity(Intent(this, MainActivity::class.java).putExtra(EXTRA_PATH, f.path).putExtra(EXTRA_NAME, name))
                Viewer.supports(name) -> Viewer.open(this, f, name)
                else -> toast("Glimfiles can't open \"$name\"")
            }
        }
        finish()
        overridePendingTransition(0, 0)
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_LONG).show()

    private fun resolve(uri: Uri, mime: String?): Pair<File, String>? {
        if (uri.scheme == "file") {
            val f = File(uri.path ?: return null)
            return if (f.isFile && f.canRead()) f to f.name else null
        }
        var name: String? = null
        var data: String? = null
        try {
            contentResolver.query(uri, null, null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    c.getColumnIndex("_display_name").let { if (it >= 0) name = c.getString(it) }
                    c.getColumnIndex("_data").let { if (it >= 0) data = c.getString(it) }
                }
            }
        } catch (_: Throwable) { }
        var n = name ?: uri.lastPathSegment?.substringAfterLast('/') ?: "file"
        val ext = MimeTypeMap.getSingleton().getExtensionFromMimeType(mime ?: contentResolver.getType(uri))
        if (n.substringAfterLast('.', "").isEmpty() && ext != null) n = "$n.$ext"
        n = n.replace(Regex("[\\\\/:*?\"<>|]"), "_")

        // a real, readable path (Downloads, media): no copy needed
        data?.let { p -> File(p).takeIf { it.isFile && it.canRead() }?.let { return it to (if (supported(n)) n else it.name) } }

        // otherwise stream it into the cache (the cleanup in MainActivity removes open_* after an hour)
        val dir = File(cacheDir, "open_" + System.nanoTime()).also { it.mkdirs() }
        var out = File(dir, "data.tmp")
        val ins = contentResolver.openInputStream(uri) ?: return null
        ins.use { i -> FileOutputStream(out).use { o -> val buf = ByteArray(65536); while (true) { val k = i.read(buf); if (k < 0) break; o.write(buf, 0, k) } } }
        if (!supported(n)) sniff(out)?.let { n = n.substringBeforeLast('.', n) + "." + it }
        val fin = File(dir, n)
        if (out.renameTo(fin)) out = fin
        return out to n
    }

    private fun supported(n: String) = Archive.isArchive(n) || Viewer.supports(n)

    /** Extension from the first bytes, for downloads that arrive as application/octet-stream without a usable name. */
    private fun sniff(f: File): String? {
        val h = ByteArray(8)
        val k = try { FileInputStream(f).use { it.read(h) } } catch (_: Throwable) { return null }
        if (k < 4) return null
        fun at(vararg v: Int) = v.indices.all { (h[it].toInt() and 0xFF) == v[it] }
        return when {
            at(0x50, 0x4B, 0x03, 0x04) -> "zip"
            at(0x37, 0x7A, 0xBC, 0xAF) -> "7z"
            at(0x52, 0x61, 0x72, 0x21) -> "rar"
            at(0x25, 0x50, 0x44, 0x46) -> "pdf"
            at(0x1F, 0x8B) -> "gz"
            at(0x42, 0x5A, 0x68) -> "bz2"
            at(0xFD, 0x37, 0x7A, 0x58) -> "xz"
            at(0x28, 0xB5, 0x2F, 0xFD) -> "zst"
            at(0x04, 0x22, 0x4D, 0x18) -> "lz4"
            at(0x89, 0x50, 0x4E, 0x47) -> "png"
            at(0xFF, 0xD8, 0xFF) -> "jpg"
            at(0x4D, 0x53, 0x43, 0x46) -> "cab"
            else -> null
        }
    }
}
