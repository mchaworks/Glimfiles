package dev.glimfiles

import android.animation.ValueAnimator
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.pdf.PdfRenderer
import android.media.ExifInterface
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.method.LinkMovementMethod
import android.text.style.BackgroundColorSpan
import android.text.style.ForegroundColorSpan
import android.text.style.RelativeSizeSpan
import android.text.style.StrikethroughSpan
import android.text.style.StyleSpan
import android.text.style.TypefaceSpan
import android.text.style.URLSpan
import android.text.style.UnderlineSpan
import android.util.LruCache
import android.util.Xml
import android.view.GestureDetector
import android.view.Gravity
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import android.widget.VideoView
import android.widget.MediaController
import androidx.core.content.FileProvider
import androidx.core.graphics.ColorUtils
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.color.MaterialColors
import com.google.android.material.R as MR
import org.xmlpull.v1.XmlPullParser
import java.io.File
import java.util.concurrent.Executors
import java.util.zip.ZipFile
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** Which built-in viewer (if any) handles a file. */
object Viewer {
    private val IMG = setOf("jpg", "jpeg", "png", "gif", "webp", "bmp", "heic", "heif")
    private val MD = setOf("md", "markdown")
    private val TXT = setOf(
        "txt", "log", "json", "xml", "csv", "tsv", "ini", "conf", "cfg", "yml", "yaml", "toml", "properties", "kt", "kts", "java", "py", "js", "ts", "html", "htm",
        "css", "sh", "c", "h", "cpp", "hpp", "gradle", "sql", "rc", "prop", "smali", "mk", "bp", "cmake", "txt", "rs", "go", "php", "rb", "lua", "bat", "vcf", "ics", "srt", "lrc",
    )
    private val AV = setOf("mp4", "mkv", "webm", "3gp", "mov", "mp3", "m4a", "aac", "wav", "ogg", "opus", "flac")

    fun kind(name: String): String? {
        val ext = name.substringAfterLast('.', "").lowercase()
        return when {
            ext in IMG -> "img"
            ext == "pdf" -> "pdf"
            ext in MD -> "md"
            ext == "docx" -> "docx"
            ext == "pptx" -> "pptx"
            ext == "xlsx" -> "xlsx"
            ext in AV -> "av"
            ext in TXT -> "txt"
            else -> null
        }
    }

    fun supports(name: String) = kind(name) != null

    fun open(ctx: Context, f: File, name: String) {
        ctx.startActivity(Intent(ctx, ViewerActivity::class.java).putExtra("path", f.path).putExtra("name", name))
    }
}

class ViewerActivity : Activity() {
    private lateinit var file: File
    private var name = ""
    private var kind = ""
    private val night by lazy { resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES }
    private fun mc(attr: Int, fb: Int) = MaterialColors.getColor(this, attr, fb)
    private val pageBg by lazy { if (night) ColorUtils.blendARGB(mc(MR.attr.colorSurface, 0xFF141218.toInt()), Color.BLACK, 0.45f) else mc(MR.attr.colorSurfaceContainer, 0xFFF2F2F7.toInt()) }
    private val surface by lazy { if (night) mc(MR.attr.colorSurfaceContainerHigh, 0xFF2B2B2B.toInt()) else mc(MR.attr.colorSurfaceContainerLowest, Color.WHITE) }
    private val ink by lazy { mc(MR.attr.colorOnSurface, Color.WHITE) }
    private val dim by lazy { mc(MR.attr.colorOnSurfaceVariant, Color.GRAY) }
    private val primary by lazy { mc(MR.attr.colorPrimary, 0xFF4A4D55.toInt()) }
    private val chipBg by lazy { mc(MR.attr.colorSecondaryContainer, 0xFFE3E4E8.toInt()) }
    private val glassFill by lazy { ColorUtils.setAlphaComponent(surface, if (night) 0xD4 else 0xE0) }
    private val codeBg by lazy { (ink and 0x00FFFFFF) or (0x14 shl 24) }

    private lateinit var root: FrameLayout
    private lateinit var content: FrameLayout
    private var topI = 0
    private var botI = 0
    private var started = false
    private var pdf: PdfRenderer? = null
    private var pdfEx = Executors.newSingleThreadExecutor()

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        overridePendingTransition(R.anim.v_in, R.anim.v_hold)
        val p = intent.getStringExtra("path")
        val n = intent.getStringExtra("name")
        val k = n?.let { Viewer.kind(it) }
        if (p == null || n == null || k == null) { finish(); return }
        file = File(p); name = n; kind = k
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowCompat.getInsetsController(window, window.decorView).apply { isAppearanceLightStatusBars = !night; isAppearanceLightNavigationBars = !night }
        root = FrameLayout(this).apply { setBackgroundColor(pageBg) }
        content = FrameLayout(this)
        root.addView(content, FrameLayout.LayoutParams(-1, -1))
        setContentView(root)
        ViewCompat.setOnApplyWindowInsetsListener(root) { _, ins ->
            val s = ins.getInsets(WindowInsetsCompat.Type.systemBars())
            topI = s.top; botI = s.bottom
            if (!started) { started = true; build() }
            ins
        }
    }

    override fun finish() { super.finish(); overridePendingTransition(R.anim.v_hold, R.anim.v_out) }

    override fun onDestroy() {
        super.onDestroy()
        pdfEx.shutdownNow()
        try { synchronized(this) { pdf?.close() } } catch (_: Throwable) {}
        pdf = null
    }

    // ---------- chrome ----------
    private fun circle(icon: Int, act: () -> Unit) = GlassBar(this, { content }, glassFill).apply {
        addView(ImageView(context).apply { setImageResource(icon); setColorFilter(ink) }, FrameLayout.LayoutParams(22.dp, 22.dp, Gravity.CENTER))
        addView(GlowRing(context), FrameLayout.LayoutParams(-1, -1))
        setOnClickListener { act() }; Feel.squish(this, 1.07f, 0.91f)
    }

    private fun build() {
        val back = circle(R.drawable.ic_back) { finish() }
        val ext = circle(R.drawable.ic_share) { external() }
        val title = GlassBar(this, { content }, glassFill).apply {
            addView(TextView(context).apply {
                text = name; textSize = 15f; setTextColor(ink); maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.MIDDLE
                gravity = Gravity.CENTER; setPadding(18.dp, 0, 18.dp, 0)
                maxWidth = resources.displayMetrics.widthPixels - 2 * (44 + 12 + 12).dp
            }, FrameLayout.LayoutParams(-2, -1, Gravity.CENTER))
            addView(GlowRing(context), FrameLayout.LayoutParams(-1, -1))
        }
        val top = topI + 8.dp
        root.addView(back, FrameLayout.LayoutParams(44.dp, 44.dp, Gravity.START or Gravity.TOP).apply { setMargins(12.dp, top, 0, 0) })
        root.addView(ext, FrameLayout.LayoutParams(44.dp, 44.dp, Gravity.END or Gravity.TOP).apply { setMargins(0, top, 12.dp, 0) })
        root.addView(title, FrameLayout.LayoutParams(-2, 44.dp, Gravity.CENTER_HORIZONTAL or Gravity.TOP).apply { topMargin = top })
        when (kind) {
            "img" -> showImage()
            "pdf" -> showPdf()
            "txt" -> showText(false)
            "md" -> showText(true)
            "docx" -> showDocx()
            "pptx" -> showPptx()
            "xlsx" -> showXlsx()
            "av" -> showMedia()
        }
    }

    private fun external() {
        try {
            val uri = FileProvider.getUriForFile(this, "$packageName.fp", file)
            val mime = android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(file.extension.lowercase()) ?: "*/*"
            startActivity(Intent.createChooser(Intent(Intent.ACTION_VIEW).setDataAndType(uri, mime).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), name))
        } catch (_: Exception) { Toast.makeText(this, "No app can open this file", Toast.LENGTH_SHORT).show() }
    }

    private fun <T> bg(job: () -> T, done: (T) -> Unit) {
        val spin = ProgressBar(this)
        content.addView(spin, FrameLayout.LayoutParams(36.dp, 36.dp, Gravity.CENTER))
        Thread {
            val r = try { Result.success(job()) } catch (t: Throwable) { Result.failure(t) }
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                content.removeView(spin)
                r.onSuccess { done(it) }.onFailure { fail(it) }
            }
        }.start()
    }

    private fun fail(t: Throwable) {
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER; setPadding(32.dp, 0, 32.dp, 0) }
        col.addView(TextView(this).apply { text = "Can't preview this file"; textSize = 18f; setTextColor(ink); gravity = Gravity.CENTER })
        col.addView(TextView(this).apply { text = (t.message ?: t.javaClass.simpleName).take(160); textSize = 13.5f; setTextColor(dim); gravity = Gravity.CENTER; setPadding(0, 8.dp, 0, 20.dp) })
        col.addView(TextView(this).apply {
            text = "Open with another app"; textSize = 15f; setTextColor(primary); gravity = Gravity.CENTER; setPadding(20.dp, 12.dp, 20.dp, 12.dp)
            background = GradientDrawable().apply { setColor(ColorUtils.setAlphaComponent(primary, 0x1F)); cornerRadius = 999f }
            setOnClickListener { external() }
        })
        content.addView(col, FrameLayout.LayoutParams(-1, -1))
    }

    /** A page-like rounded card in a scroller that starts below the glass bar and runs under it. */
    private fun scrollCard(tv: TextView): View {
        val card = FrameLayout(this).apply { background = GradientDrawable().apply { setColor(surface); cornerRadius = 22.dp.toFloat() } }
        card.addView(tv, FrameLayout.LayoutParams(-1, -2))
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(16.dp, topI + 68.dp, 16.dp, botI + 24.dp) }
        col.addView(card, LinearLayout.LayoutParams(-1, -2))
        return ScrollView(this).apply { isVerticalScrollBarEnabled = false; addView(col, ViewGroup.LayoutParams(-1, -2)) }
    }

    private fun body(mono: Boolean) = TextView(this).apply {
        setTextColor(ink); setPadding(20.dp, 20.dp, 20.dp, 20.dp)
        if (mono) { typeface = Typeface.MONOSPACE; textSize = 12.5f; setLineSpacing(2.dp.toFloat(), 1f) } else { textSize = 15.5f; setLineSpacing(3.dp.toFloat(), 1f) }
    }

    // ---------- images ----------
    private fun showImage() = bg({ decodeImage(file.path) }) { bmp ->
        content.addView(ZoomImage(this).apply { setImageBitmap(bmp) }, FrameLayout.LayoutParams(-1, -1))
    }

    private fun decodeImage(p: String): Bitmap {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(p, o)
        var ss = 1
        while (max(o.outWidth, o.outHeight) / ss > 2800) ss *= 2
        var bmp = BitmapFactory.decodeFile(p, BitmapFactory.Options().apply { inSampleSize = ss }) ?: throw IllegalStateException("Unsupported image")
        val rot = try {
            when (ExifInterface(p).getAttributeInt(ExifInterface.TAG_ORIENTATION, 1)) { 6 -> 90f; 3 -> 180f; 8 -> 270f; else -> 0f }
        } catch (_: Throwable) { 0f }
        if (rot != 0f) bmp = Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, Matrix().apply { postRotate(rot) }, true)
        return bmp
    }

    // ---------- pdf ----------
    private class Pdf(val r: PdfRenderer, val w: IntArray, val h: IntArray)

    private fun showPdf() = bg({
        val r = PdfRenderer(ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY))
        val n = r.pageCount
        val w = IntArray(n); val h = IntArray(n)
        for (i in 0 until n) { val pg = r.openPage(i); try { w[i] = pg.width; h[i] = pg.height } finally { pg.close() } }
        Pdf(r, w, h)
    }) { d ->
        pdf = d.r
        val sw = resources.displayMetrics.widthPixels
        val rw = (sw * 1.6f).toInt()
        val cache = object : LruCache<Int, Bitmap>((Runtime.getRuntime().maxMemory() / 6).toInt()) { override fun sizeOf(k: Int, v: Bitmap) = v.byteCount }
        val rv = RecyclerView(this).apply {
            layoutManager = LinearLayoutManager(context); clipToPadding = false; overScrollMode = View.OVER_SCROLL_NEVER
            setPadding(0, topI + 64.dp, 0, botI + 16.dp); setItemViewCacheSize(2)
        }
        rv.adapter = object : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
            override fun getItemCount() = d.w.size
            override fun onCreateViewHolder(p: ViewGroup, t: Int): RecyclerView.ViewHolder {
                val iv = ImageView(p.context).apply { scaleType = ImageView.ScaleType.FIT_XY; setBackgroundColor(Color.WHITE) }
                iv.layoutParams = RecyclerView.LayoutParams(-1, -2).apply { setMargins(10.dp, 5.dp, 10.dp, 5.dp) }
                return object : RecyclerView.ViewHolder(iv) {}
            }
            override fun onBindViewHolder(vh: RecyclerView.ViewHolder, i: Int) {
                val iv = vh.itemView as ImageView
                val lp = iv.layoutParams as RecyclerView.LayoutParams
                val pw = (rv.width - 20.dp).coerceAtLeast(1)
                lp.height = (pw.toFloat() * d.h[i] / d.w[i]).toInt(); iv.layoutParams = lp
                iv.tag = i
                val hit = cache.get(i)
                if (hit != null) { iv.setImageBitmap(hit); return }
                iv.setImageDrawable(null)
                val bh = (rw.toFloat() * d.h[i] / d.w[i]).toInt()
                try {
                    pdfEx.execute {
                        val bmp = try {
                            Bitmap.createBitmap(rw, bh, Bitmap.Config.ARGB_8888).also { b ->
                                b.eraseColor(Color.WHITE)
                                synchronized(this@ViewerActivity) {
                                    val pg = d.r.openPage(i)
                                    try { pg.render(b, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY) } finally { pg.close() }
                                }
                            }
                        } catch (_: Throwable) { null }
                        if (bmp != null) { cache.put(i, bmp); runOnUiThread { if (iv.tag == i) iv.setImageBitmap(bmp) } }
                    }
                } catch (_: Throwable) {}
            }
        }
        content.addView(ZoomFrame(this).apply { addView(rv, FrameLayout.LayoutParams(-1, -1)) }, FrameLayout.LayoutParams(-1, -1))
    }

    // ---------- text / markdown ----------
    private fun showText(md: Boolean) = bg({
        val max = 1_500_000
        val len = min(file.length(), max.toLong()).toInt()
        val buf = ByteArray(len)
        file.inputStream().use { s -> var o = 0; while (o < len) { val r = s.read(buf, o, len - o); if (r <= 0) break; o += r } }
        var t = String(buf, Charsets.UTF_8)
        if (name.endsWith(".json", true) && file.length() <= max) t = try { if (t.trimStart().startsWith("[")) org.json.JSONArray(t).toString(2) else org.json.JSONObject(t).toString(2) } catch (_: Throwable) { t }
        val cut = file.length() > max
        val cols = Md.Cols(ink, dim, codeBg, primary)
        val out: CharSequence = if (md) Md.render(t, cols) else t
        Triple(out, cut, md || name.endsWith(".txt", true))
    }) { (text, cut, prose) ->
        val tv = body(!prose)
        if (text is Spanned) tv.movementMethod = LinkMovementMethod.getInstance() else tv.setTextIsSelectable(true)
        tv.text = if (cut) SpannableStringBuilder(text).append("\n\n— File is larger than 1.5 MB, showing the beginning —") else text
        content.addView(scrollCard(tv), FrameLayout.LayoutParams(-1, -1))
    }

    // ---------- office ----------
    private fun showDocx() = bg({ Office.docx(file) }) { text ->
        content.addView(scrollCard(body(false).apply { this.text = text; setTextIsSelectable(true) }), FrameLayout.LayoutParams(-1, -1))
    }

    private fun showPptx() = bg({ Office.pptx(file) }) { slides ->
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(16.dp, topI + 68.dp, 16.dp, botI + 24.dp) }
        if (slides.isEmpty()) col.addView(TextView(this).apply { text = "No text found in this presentation"; setTextColor(dim); gravity = Gravity.CENTER; setPadding(0, 80.dp, 0, 0) })
        slides.forEachIndexed { i, s ->
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL; setPadding(20.dp, 16.dp, 20.dp, 18.dp)
                background = GradientDrawable().apply { setColor(surface); cornerRadius = 22.dp.toFloat() }
            }
            card.addView(TextView(this).apply { text = "SLIDE ${i + 1}"; textSize = 11.5f; setTextColor(dim); letterSpacing = 0.08f })
            card.addView(TextView(this).apply { text = s.first; textSize = 19f; typeface = Typeface.DEFAULT_BOLD; setTextColor(ink); setPadding(0, 6.dp, 0, 0) })
            if (s.second.isNotBlank()) card.addView(TextView(this).apply { text = s.second; textSize = 15f; setTextColor(ink); setLineSpacing(3.dp.toFloat(), 1f); setPadding(0, 10.dp, 0, 0) })
            col.addView(card, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = 12.dp })
        }
        content.addView(ScrollView(this).apply { isVerticalScrollBarEnabled = false; addView(col, ViewGroup.LayoutParams(-1, -2)) }, FrameLayout.LayoutParams(-1, -1))
    }

    private fun showXlsx() = bg({ Office.xlsx(file) }) { sheets ->
        if (sheets.isEmpty()) { fail(IllegalStateException("Empty workbook")); return@bg }
        val tv = TextView(this).apply { typeface = Typeface.MONOSPACE; textSize = 12.5f; setTextColor(ink); setPadding(18.dp, 16.dp, 18.dp, 16.dp); setTextIsSelectable(true) }
        val chips = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(16.dp, 0, 16.dp, 8.dp) }
        val chipViews = ArrayList<TextView>()
        fun pick(i: Int) {
            tv.text = Office.grid(sheets[i].second)
            chipViews.forEachIndexed { j, c ->
                c.setTextColor(if (j == i) primary else dim)
                c.background = GradientDrawable().apply { setColor(if (j == i) chipBg else Color.TRANSPARENT); cornerRadius = 999f }
            }
        }
        sheets.forEachIndexed { i, s ->
            val c = TextView(this).apply { text = s.first; textSize = 14f; setPadding(16.dp, 8.dp, 16.dp, 8.dp); setOnClickListener { pick(i) } }
            chipViews += c; chips.addView(c, LinearLayout.LayoutParams(-2, -2).apply { rightMargin = 6.dp })
        }
        val card = FrameLayout(this).apply { background = GradientDrawable().apply { setColor(surface); cornerRadius = 22.dp.toFloat() } }
        card.addView(HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(tv) })
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(0, topI + 64.dp, 0, botI + 24.dp) }
        if (sheets.size > 1) col.addView(HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(chips) })
        col.addView(card, LinearLayout.LayoutParams(-1, -2).apply { setMargins(16.dp, 0, 16.dp, 0) })
        content.addView(ScrollView(this).apply { isVerticalScrollBarEnabled = false; addView(col, ViewGroup.LayoutParams(-1, -2)) }, FrameLayout.LayoutParams(-1, -1))
        pick(0)
    }

    // ---------- audio / video ----------
    private fun showMedia() {
        val vv = VideoView(this)
        val mcz = MediaController(this)
        vv.setMediaController(mcz)
        vv.setVideoPath(file.path)
        vv.setOnPreparedListener { it.isLooping = false; vv.start() }
        vv.setOnErrorListener { _, _, _ -> fail(IllegalStateException("This format isn't supported by the built-in player")); true }
        val isAudio = name.substringAfterLast('.', "").lowercase() in setOf("mp3", "m4a", "aac", "wav", "ogg", "opus", "flac")
        if (isAudio) content.addView(TextView(this).apply { text = "♪"; textSize = 96f; setTextColor(dim); gravity = Gravity.CENTER }, FrameLayout.LayoutParams(-1, -1))
        content.addView(vv, FrameLayout.LayoutParams(-1, -1, Gravity.CENTER))
        vv.post { mcz.setAnchorView(vv) }
    }
}

/** Pinch, pan and double-tap image. */
class ZoomImage(ctx: Context) : ImageView(ctx) {
    private val m = Matrix()
    private val v = FloatArray(9)
    private var minS = 1f
    private var anim: ValueAnimator? = null
    private var touched = false
    private val scaler = ScaleGestureDetector(ctx, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScale(d: ScaleGestureDetector): Boolean {
            anim?.cancel(); touched = true
            val cs = cur(); val t = (cs * d.scaleFactor).coerceIn(minS * 0.85f, minS * 8f)
            m.postScale(t / cs, t / cs, d.focusX, d.focusY); apply(); return true
        }
        override fun onScaleEnd(d: ScaleGestureDetector) { if (cur() < minS) animateTo(fitMatrix()) else settle() }
    })
    private val taps = GestureDetector(ctx, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent) = true
        override fun onScroll(a: MotionEvent?, b: MotionEvent, dx: Float, dy: Float): Boolean {
            if (scaler.isInProgress) return false
            anim?.cancel(); touched = true; m.postTranslate(-dx, -dy); apply(); return true
        }
        override fun onDoubleTap(e: MotionEvent): Boolean {
            if (cur() > minS * 1.05f) animateTo(fitMatrix())
            else { val t = Matrix(m); t.postScale(2.6f * minS / cur(), 2.6f * minS / cur(), e.x, e.y); animateTo(clamped(t)) }
            return true
        }
    })
    init { scaleType = ScaleType.MATRIX }

    private fun cur(): Float { m.getValues(v); return v[Matrix.MSCALE_X] }
    private fun fitMatrix(): Matrix {
        val d = drawable ?: return Matrix()
        val dw = d.intrinsicWidth.toFloat(); val dh = d.intrinsicHeight.toFloat()
        val s = min(width / dw, height / dh)
        return Matrix().apply { postScale(s, s); postTranslate((width - dw * s) / 2f, (height - dh * s) / 2f) }
    }
    private fun fit() {
        val d = drawable ?: return
        if (width == 0 || height == 0) return
        minS = min(width / d.intrinsicWidth.toFloat(), height / d.intrinsicHeight.toFloat())
        m.set(fitMatrix()); imageMatrix = m
    }
    private fun clamped(src: Matrix): Matrix {
        val d = drawable ?: return src
        val r = RectF(0f, 0f, d.intrinsicWidth.toFloat(), d.intrinsicHeight.toFloat()); src.mapRect(r)
        val dx = if (r.width() <= width) (width - r.width()) / 2f - r.left else if (r.left > 0) -r.left else if (r.right < width) width - r.right else 0f
        val dy = if (r.height() <= height) (height - r.height()) / 2f - r.top else if (r.top > 0) -r.top else if (r.bottom < height) height - r.bottom else 0f
        return Matrix(src).apply { postTranslate(dx, dy) }
    }
    private fun apply() { imageMatrix = m }
    private fun settle() { val c = clamped(m); animateTo(c, 180) }
    private fun animateTo(t: Matrix, ms: Long = 300) {
        anim?.cancel()
        val a = FloatArray(9); val b = FloatArray(9); m.getValues(a); t.getValues(b)
        anim = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = ms; interpolator = Feel.outEase
            addUpdateListener { u ->
                val f = u.animatedValue as Float
                val o = FloatArray(9) { i -> a[i] + (b[i] - a[i]) * f }
                m.setValues(o); apply()
            }
            start()
        }
    }
    override fun setImageBitmap(bm: Bitmap?) { super.setImageBitmap(bm); post { fit() } }
    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) { super.onSizeChanged(w, h, ow, oh); fit() }
    override fun onTouchEvent(e: MotionEvent): Boolean {
        scaler.onTouchEvent(e); taps.onTouchEvent(e)
        if (e.actionMasked == MotionEvent.ACTION_UP || e.actionMasked == MotionEvent.ACTION_CANCEL) { if (!scaler.isInProgress && touched) { touched = false; settle() } }
        return true
    }
}

/** Wraps one child (the PDF list) and lets it be pinched larger; vertical scroll stays with the child, horizontal pan is done here. */
class ZoomFrame(ctx: Context) : FrameLayout(ctx) {
    private var s = 1f
    private var tx = 0f
    private var scaling = false
    private var panning = false
    private var lastX = 0f; private var downX = 0f; private var downY = 0f
    private val slop = ViewConfiguration.get(ctx).scaledTouchSlop
    private val sd = ScaleGestureDetector(ctx, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScale(d: ScaleGestureDetector): Boolean { zoom(s * d.scaleFactor, d.focusX); return true }
    })
    private val gd = GestureDetector(ctx, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDoubleTap(e: MotionEvent): Boolean { zoom(if (s > 1.2f) 1f else 2.2f, e.x); return true }
    })

    private fun zoom(raw: Float, fx: Float) {
        val c = getChildAt(0) ?: return
        val ns = raw.coerceIn(1f, 3.5f)
        tx = fx - (fx - tx) * (ns / s); s = ns
        tx = tx.coerceIn(-(s - 1f) * width, 0f)
        c.pivotX = 0f; c.pivotY = 0f; c.scaleX = s; c.scaleY = s; c.translationX = tx
        val lp = c.layoutParams; val h = (height / s).toInt()
        if (lp.height != h) { lp.height = h; c.layoutParams = lp }
    }

    override fun dispatchTouchEvent(e: MotionEvent): Boolean {
        sd.onTouchEvent(e); gd.onTouchEvent(e)
        if (sd.isInProgress && !scaling) {
            scaling = true
            val c = MotionEvent.obtain(e); c.action = MotionEvent.ACTION_CANCEL; super.dispatchTouchEvent(c); c.recycle()
        }
        if (scaling) { if (e.actionMasked == MotionEvent.ACTION_UP || e.actionMasked == MotionEvent.ACTION_CANCEL) scaling = false; return true }
        return super.dispatchTouchEvent(e)
    }

    override fun onInterceptTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> { downX = e.x; downY = e.y; lastX = e.x; panning = false }
            MotionEvent.ACTION_MOVE -> if (s > 1.01f && e.pointerCount == 1 && !panning) {
                val dx = e.x - downX; val dy = e.y - downY
                if (abs(dx) > slop * 1.5f && abs(dx) > abs(dy) * 1.2f) { panning = true; lastX = e.x }
            }
        }
        return panning
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_MOVE -> if (panning) {
                val c = getChildAt(0)
                tx = (tx + e.x - lastX).coerceIn(-(s - 1f) * width, 0f); lastX = e.x; c?.translationX = tx
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> panning = false
        }
        return panning
    }
}

/** Markdown to a styled Spannable (headings, lists, quotes, code, tables, inline bold / italic / code / links). */
object Md {
    class Cols(val ink: Int, val dim: Int, val codeBg: Int, val link: Int)
    private const val F = Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
    private val INL = Regex("""!\[(.*?)\]\((.+?)\)|\*\*(.+?)\*\*|__(.+?)__|~~(.+?)~~|\*(?!\s)(.+?)(?<!\s)\*|(?<!\w)_(.+?)_(?!\w)|`(.+?)`|\[(.+?)\]\((.+?)\)""")
    private val HEAD = Regex("""^(#{1,6})\s+(.*?)\s*#*$""")
    private val BUL = Regex("""^(\s*)[-*+]\s+(.*)$""")
    private val NUM = Regex("""^(\s*)(\d+)[.)]\s+(.*)$""")
    private val HR = Regex("""^([-*_]\s*){3,}$""")
    private val SEP = Regex("""^\|?[\s:|-]+\|?$""")

    fun render(src: String, c: Cols): SpannableStringBuilder {
        val sb = SpannableStringBuilder()
        var code = false
        for (raw in src.replace("\r\n", "\n").split("\n")) {
            val t = raw.trim()
            if (t.startsWith("```")) { code = !code; if (!code) sb.append('\n'); continue }
            if (code) {
                val s = sb.length; sb.append(raw).append('\n')
                sb.setSpan(TypefaceSpan("monospace"), s, sb.length, F); sb.setSpan(RelativeSizeSpan(0.88f), s, sb.length, F); sb.setSpan(BackgroundColorSpan(c.codeBg), s, sb.length - 1, F)
                continue
            }
            val h = HEAD.find(t); val b = BUL.find(raw); val n = NUM.find(raw)
            when {
                t.isEmpty() -> sb.append('\n')
                h != null -> {
                    val s = sb.length; inline(sb, h.groupValues[2], c); val lv = h.groupValues[1].length
                    sb.setSpan(StyleSpan(Typeface.BOLD), s, sb.length, F)
                    sb.setSpan(RelativeSizeSpan(when (lv) { 1 -> 1.7f; 2 -> 1.4f; 3 -> 1.2f; else -> 1.05f }), s, sb.length, F)
                    sb.append('\n')
                }
                HR.matches(t) -> { val s = sb.length; sb.append("────────────────────\n"); sb.setSpan(ForegroundColorSpan(c.dim), s, sb.length, F) }
                t.startsWith(">") -> {
                    val s = sb.length; sb.append("▎ "); inline(sb, t.trimStart('>').trim(), c); sb.setSpan(ForegroundColorSpan(c.dim), s, sb.length, F); sb.append('\n')
                }
                b != null -> { sb.append("  ".repeat(b.groupValues[1].length / 2)).append("•  "); inline(sb, b.groupValues[2], c); sb.append('\n') }
                n != null -> { sb.append("  ".repeat(n.groupValues[1].length / 2)).append(n.groupValues[2]).append(".  "); inline(sb, n.groupValues[3], c); sb.append('\n') }
                t.startsWith("|") && t.endsWith("|") -> {
                    if (!SEP.matches(t)) {
                        val s = sb.length; sb.append(t.trim('|').split("|").joinToString("  │  ") { it.trim() }).append('\n')
                        sb.setSpan(TypefaceSpan("monospace"), s, sb.length, F); sb.setSpan(RelativeSizeSpan(0.9f), s, sb.length, F)
                    }
                }
                else -> { inline(sb, t, c); sb.append('\n') }
            }
        }
        return sb
    }

    private fun inline(sb: SpannableStringBuilder, s: String, c: Cols) {
        var last = 0
        for (m in INL.findAll(s)) {
            sb.append(s, last, m.range.first); last = m.range.last + 1
            val g = m.groups; val st = sb.length
            when {
                g[1] != null -> { sb.append("▣ ").append(g[1]!!.value) }
                g[3] != null || g[4] != null -> { sb.append((g[3] ?: g[4])!!.value); sb.setSpan(StyleSpan(Typeface.BOLD), st, sb.length, F) }
                g[5] != null -> { sb.append(g[5]!!.value); sb.setSpan(StrikethroughSpan(), st, sb.length, F) }
                g[6] != null || g[7] != null -> { sb.append((g[6] ?: g[7])!!.value); sb.setSpan(StyleSpan(Typeface.ITALIC), st, sb.length, F) }
                g[8] != null -> { sb.append(g[8]!!.value); sb.setSpan(TypefaceSpan("monospace"), st, sb.length, F); sb.setSpan(BackgroundColorSpan(c.codeBg), st, sb.length, F) }
                g[9] != null -> {
                    sb.append(g[9]!!.value); sb.setSpan(URLSpan(g[10]!!.value), st, sb.length, F); sb.setSpan(ForegroundColorSpan(c.link), st, sb.length, F)
                }
            }
        }
        sb.append(s, last, s.length)
    }
}

/** Minimal readers for OOXML files (docx / pptx / xlsx): text and structure, no layout engine. */
object Office {
    private const val F = Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
    private fun on(p: XmlPullParser): Boolean { val v = p.getAttributeValue(null, "w:val"); return v == null || (v != "0" && v != "false" && v != "none") }
    private fun parser(z: ZipFile, entry: String): XmlPullParser? {
        val e = z.getEntry(entry) ?: return null
        return Xml.newPullParser().also { it.setInput(z.getInputStream(e), null) }
    }

    fun docx(f: File): CharSequence = ZipFile(f).use { z ->
        val p = parser(z, "word/document.xml") ?: throw IllegalStateException("Not a valid Word file")
        val sb = SpannableStringBuilder()
        var paraStart = 0; var style = ""; var list = false
        var b = false; var i = false; var u = false; var st = false
        var inRPr = false; var inPPr = false; var inT = false; var cell = 0
        var ev = p.eventType
        while (ev != XmlPullParser.END_DOCUMENT) {
            when (ev) {
                XmlPullParser.START_TAG -> when (p.name) {
                    "w:p" -> { paraStart = sb.length; style = ""; list = false }
                    "w:pPr" -> inPPr = true
                    "w:pStyle" -> if (inPPr) style = p.getAttributeValue(null, "w:val") ?: ""
                    "w:numPr" -> list = true
                    "w:r" -> { b = false; i = false; u = false; st = false }
                    "w:rPr" -> inRPr = true
                    "w:b" -> if (inRPr && !inPPr) b = on(p)
                    "w:i" -> if (inRPr && !inPPr) i = on(p)
                    "w:u" -> if (inRPr && !inPPr) u = on(p)
                    "w:strike" -> if (inRPr && !inPPr) st = on(p)
                    "w:t" -> inT = true
                    "w:tab" -> if (!inPPr) sb.append('\t')
                    "w:br", "w:cr" -> sb.append('\n')
                    "w:tc" -> cell++
                }
                XmlPullParser.TEXT -> if (inT) {
                    val s = sb.length; sb.append(p.text)
                    if (b) sb.setSpan(StyleSpan(Typeface.BOLD), s, sb.length, F)
                    if (i) sb.setSpan(StyleSpan(Typeface.ITALIC), s, sb.length, F)
                    if (u) sb.setSpan(UnderlineSpan(), s, sb.length, F)
                    if (st) sb.setSpan(StrikethroughSpan(), s, sb.length, F)
                }
                XmlPullParser.END_TAG -> when (p.name) {
                    "w:pPr" -> inPPr = false
                    "w:rPr" -> inRPr = false
                    "w:t" -> inT = false
                    "w:p" -> {
                        if (list && cell == 0) sb.insert(paraStart, "•  ")
                        val lv = style.filter { it.isDigit() }.toIntOrNull() ?: 1
                        val head = style.startsWith("Heading", true) || style.startsWith("Title", true) || style.startsWith("Subtitle", true)
                        if (head && sb.length > paraStart) {
                            sb.setSpan(StyleSpan(Typeface.BOLD), paraStart, sb.length, F)
                            sb.setSpan(RelativeSizeSpan(if (style.startsWith("Title", true)) 1.7f else when (lv) { 1 -> 1.5f; 2 -> 1.3f; else -> 1.15f }), paraStart, sb.length, F)
                        }
                        sb.append(if (cell > 0) " " else "\n")
                        if (cell == 0 && !list) { val s = sb.length; sb.append('\n'); sb.setSpan(RelativeSizeSpan(0.45f), s, s + 1, F) }
                    }
                    "w:tc" -> { cell--; sb.append("  │  ") }
                    "w:tr" -> sb.append('\n')
                }
            }
            ev = p.next()
        }
        if (sb.isBlank()) throw IllegalStateException("No text in this document")
        sb
    }

    /** One (title, body) per slide, in order. */
    fun pptx(f: File): List<Pair<String, String>> = ZipFile(f).use { z ->
        val names = z.entries().toList().map { it.name }
            .mapNotNull { n -> Regex("""ppt/slides/slide(\d+)\.xml""").matchEntire(n)?.let { it.groupValues[1].toInt() to n } }.sortedBy { it.first }
        names.map { (_, n) ->
            val p = parser(z, n)!!
            val paras = ArrayList<String>(); var cur = StringBuilder(); var inT = false
            var ev = p.eventType
            while (ev != XmlPullParser.END_DOCUMENT) {
                when (ev) {
                    XmlPullParser.START_TAG -> when (p.name) { "a:p" -> cur = StringBuilder(); "a:t" -> inT = true; "a:br" -> cur.append('\n') }
                    XmlPullParser.TEXT -> if (inT) cur.append(p.text)
                    XmlPullParser.END_TAG -> when (p.name) { "a:t" -> inT = false; "a:p" -> if (cur.isNotBlank()) paras += cur.toString().trim() }
                }
                ev = p.next()
            }
            (paras.firstOrNull() ?: "(no text)") to paras.drop(1).joinToString("\n")
        }
    }

    /** (sheet name, rows) for every sheet, capped to keep memory sane. */
    fun xlsx(f: File): List<Pair<String, List<List<String>>>> = ZipFile(f).use { z ->
        val shared = ArrayList<String>()
        parser(z, "xl/sharedStrings.xml")?.let { p ->
            var cur = StringBuilder(); var inT = false; var inPh = false
            var ev = p.eventType
            while (ev != XmlPullParser.END_DOCUMENT) {
                when (ev) {
                    XmlPullParser.START_TAG -> when (p.name) { "si" -> cur = StringBuilder(); "t" -> inT = true; "rPh" -> inPh = true }
                    XmlPullParser.TEXT -> if (inT && !inPh) cur.append(p.text)
                    XmlPullParser.END_TAG -> when (p.name) { "t" -> inT = false; "rPh" -> inPh = false; "si" -> shared += cur.toString() }
                }
                ev = p.next()
            }
        }
        val titles = ArrayList<String>()
        parser(z, "xl/workbook.xml")?.let { p ->
            var ev = p.eventType
            while (ev != XmlPullParser.END_DOCUMENT) { if (ev == XmlPullParser.START_TAG && p.name == "sheet") titles += p.getAttributeValue(null, "name") ?: "Sheet"; ev = p.next() }
        }
        val files = z.entries().toList().map { it.name }
            .mapNotNull { n -> Regex("""xl/worksheets/sheet(\d+)\.xml""").matchEntire(n)?.let { it.groupValues[1].toInt() to n } }.sortedBy { it.first }
        files.mapIndexed { idx, (_, n) ->
            val rows = ArrayList<List<String>>()
            val p = parser(z, n)!!
            var row = ArrayList<String>(); var col = 0; var type = ""; var v = StringBuilder(); var inV = false; var inIs = false
            var ev = p.eventType
            while (ev != XmlPullParser.END_DOCUMENT && rows.size < 2000) {
                when (ev) {
                    XmlPullParser.START_TAG -> when (p.name) {
                        "row" -> row = ArrayList()
                        "c" -> {
                            type = p.getAttributeValue(null, "t") ?: ""; v = StringBuilder()
                            val r = p.getAttributeValue(null, "r") ?: ""
                            var ci = 0; for (ch in r) { if (ch in 'A'..'Z') ci = ci * 26 + (ch - 'A' + 1) else break }
                            col = (ci - 1).coerceIn(0, 60)
                        }
                        "v" -> inV = true
                        "is" -> inIs = true
                        "t" -> if (inIs) inV = true
                    }
                    XmlPullParser.TEXT -> if (inV) v.append(p.text)
                    XmlPullParser.END_TAG -> when (p.name) {
                        "v", "t" -> inV = false
                        "is" -> inIs = false
                        "c" -> {
                            val s = when (type) { "s" -> shared.getOrNull(v.toString().trim().toIntOrNull() ?: -1) ?: ""; "b" -> if (v.toString() == "1") "TRUE" else "FALSE"; else -> v.toString() }
                            while (row.size < col) row.add("")
                            row.add(s)
                        }
                        "row" -> rows += row
                    }
                }
                ev = p.next()
            }
            (titles.getOrNull(idx) ?: "Sheet ${idx + 1}") to rows
        }
    }

    /** Rows as an aligned monospace grid. */
    fun grid(rows: List<List<String>>): String {
        if (rows.isEmpty()) return "(empty sheet)"
        val cols = rows.maxOf { it.size }.coerceAtMost(40)
        val w = IntArray(cols) { c -> rows.maxOf { r -> (r.getOrNull(c) ?: "").replace('\n', ' ').length }.coerceIn(1, 28) }
        return rows.joinToString("\n") { r -> (0 until cols).joinToString("  │ ") { c -> (r.getOrNull(c) ?: "").replace('\n', ' ').take(28).padEnd(w[c]) }.trimEnd() }
    }
}
