package dev.glimfiles

import android.animation.ValueAnimator
import android.app.Activity
import android.content.Context
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Outline
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.pdf.PdfRenderer
import android.media.ExifInterface
import android.os.Bundle
import android.os.Handler
import android.os.Looper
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
import android.view.ViewOutlineProvider
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import android.widget.VideoView
import android.widget.SeekBar
import androidx.core.content.FileProvider
import androidx.core.content.res.ResourcesCompat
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
    /** This is a plain Activity, so AppCompat's night mode doesn't reach it: apply the app's own Light/Dark choice here, or it would follow the system. */
    override fun attachBaseContext(b: Context) {
        val mode = b.getSharedPreferences("glimfiles", Context.MODE_PRIVATE).getInt("theme", androidx.appcompat.app.AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM)
        if (mode == androidx.appcompat.app.AppCompatDelegate.MODE_NIGHT_YES || mode == androidx.appcompat.app.AppCompatDelegate.MODE_NIGHT_NO) {
            val cfg = Configuration(b.resources.configuration)
            val bit = if (mode == androidx.appcompat.app.AppCompatDelegate.MODE_NIGHT_YES) Configuration.UI_MODE_NIGHT_YES else Configuration.UI_MODE_NIGHT_NO
            cfg.uiMode = (cfg.uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or bit
            super.attachBaseContext(b.createConfigurationContext(cfg))
        } else super.attachBaseContext(b)
    }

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
    private val errorC by lazy { mc(MR.attr.colorError, Color.RED) }
    private val glassFill by lazy { glassFillFor(night, surface) }
    private val codeBg by lazy { (ink and 0x00FFFFFF) or (0x14 shl 24) }
    private val medium: Typeface by lazy { ResourcesCompat.getFont(this, R.font.gsr_medium) ?: Typeface.DEFAULT_BOLD }
    private val bold: Typeface by lazy { ResourcesCompat.getFont(this, R.font.gsr_bold) ?: Typeface.DEFAULT_BOLD }

    private lateinit var root: FrameLayout
    private lateinit var content: FrameLayout          // what the glass refracts
    private lateinit var topRow: LinearLayout
    private lateinit var inlineTitle: TextView
    private lateinit var titleCap: TitleCapsule
    private lateinit var topScrim: View
    private lateinit var topFade: TopFade
    private lateinit var topBlur: BlurFade
    private val edgeMode by lazy { getSharedPreferences("glimfiles", Context.MODE_PRIVATE).getInt("edgeMode", 1) }
    private lateinit var moreBtn: View
    private var titleTv: TextView? = null
    private var subTv: TextView? = null
    private val glass = ArrayList<GlassBar>()
    private val ui = Handler(Looper.getMainLooper())
    private var menu: MorphMenu? = null
    private var plain: CharSequence? = null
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
        applyBars()
        root = FrameLayout(this).apply { setBackgroundColor(pageBg) }
        content = FrameLayout(this).apply { setBackgroundColor(if (kind == "av" && !isAudio()) Color.BLACK else pageBg) }
        root.addView(content, FrameLayout.LayoutParams(-1, -1))
        setContentView(root)
        ViewCompat.setOnApplyWindowInsetsListener(root) { _, ins ->
            val s = ins.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            topI = s.top; botI = s.bottom
            if (!started) { started = true; build() }
            ins
        }
    }

    /** Dark icons on a light page, light icons on a dark page or on the black video stage. */
    private fun applyBars() = applySystemBars(window, !night && !(kind == "av" && !isAudio()))
    override fun onResume() { super.onResume(); applyBars() }
    override fun onWindowFocusChanged(hasFocus: Boolean) { super.onWindowFocusChanged(hasFocus); if (hasFocus) applyBars() }

    override fun finish() { super.finish(); overridePendingTransition(R.anim.v_hold, R.anim.v_out) }
    @Deprecated("Deprecated in Java")
    override fun onBackPressed() { if (menu?.isOpen == true) menu?.dismiss() else super.onBackPressed() }

    override fun onDestroy() {
        super.onDestroy()
        ui.removeCallbacksAndMessages(null)
        pdfEx.shutdownNow()
        try { synchronized(this) { pdf?.close() } } catch (_: Throwable) {}
        pdf = null
    }

    private fun isAudio() = name.substringAfterLast('.', "").lowercase() in setOf("mp3", "m4a", "aac", "wav", "ogg", "opus", "flac")
    private fun round(c: Int, r: Int) = GradientDrawable().apply { setColor(c); cornerRadius = r.dp.toFloat() }

    // ---------- chrome (same pieces as the browser: floating glass buttons, progressive blur, big title that collapses) ----------
    private fun circle(icon: Int, act: () -> Unit) = GlassBar(this, { content }, glassFill).apply {
        addView(ImageView(context).apply { setImageResource(icon); setColorFilter(ink) }, FrameLayout.LayoutParams(22.dp, 22.dp, Gravity.CENTER))
        addView(GlowRing(context), FrameLayout.LayoutParams(-1, -1))
        setOnClickListener { act() }; Feel.squish(this, 1.07f, 0.91f); glass += this
    }

    private fun build() {
        topFade = TopFade(this, { content }, ColorUtils.setAlphaComponent(pageBg, if (night) 0x99 else 0xA6)).apply { alpha = 0f; visibility = if (edgeMode == 1) View.VISIBLE else View.GONE }
        topBlur = BlurFade(this, { content }, ColorUtils.setAlphaComponent(pageBg, if (night) 0x99 else 0xA6)).apply { alpha = 0f; visibility = if (edgeMode == 2) View.VISIBLE else View.GONE }
        topScrim = View(this).apply {
            background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf((pageBg and 0x00FFFFFF) or (0xB8 shl 24), pageBg and 0x00FFFFFF)); alpha = 0f
        }
        root.addView(topBlur, FrameLayout.LayoutParams(-1, topI + 96.dp, Gravity.TOP))
        root.addView(topFade, FrameLayout.LayoutParams(-1, topI + 96.dp, Gravity.TOP))
        root.addView(topScrim, FrameLayout.LayoutParams(-1, topI + 84.dp, Gravity.TOP))
        val back = circle(R.drawable.ic_back) { finish() }
        moreBtn = circle(R.drawable.ic_more) { openMenu() }
        titleCap = TitleCapsule(this, { content }, glassFill, ink, bold, name)
        inlineTitle = titleCap.label
        titleCap.setSub(size(file.length()))
        glass += titleCap.pill
        topRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(16.dp, topI + 8.dp, 16.dp, 0) }
        topRow.addView(back, LinearLayout.LayoutParams(44.dp, 44.dp))
        topRow.addView(titleCap, LinearLayout.LayoutParams(0, 44.dp, 1f).apply { setMargins(8.dp, 0, 8.dp, 0) })
        topRow.addView(moreBtn, LinearLayout.LayoutParams(44.dp, 44.dp))
        root.addView(topRow, FrameLayout.LayoutParams(-1, -2, Gravity.TOP))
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

    /** Scrim, blur band and inline title follow the scroll position exactly like the file list does. */
    private fun chrome(scrolled: Boolean, collapsed: Boolean) {
        if (topScrim.tag != scrolled) {
            topScrim.tag = scrolled
            topScrim.animate().alpha(if (scrolled) 1f else 0f).setDuration(150).start()
            topFade.animate().alpha(if (scrolled) 1f else 0f).setDuration(150).start()
            topBlur.animate().alpha(if (scrolled) 1f else 0f).setDuration(150).start()
        }
        if (scrolled && edgeMode == 2) topBlur.pulse(500)
        if (inlineTitle.tag != collapsed) {
            inlineTitle.tag = collapsed; titleCap.setShown(collapsed)
        }
        glass.forEach { if (it.isShown) it.pulse(500) }
    }

    private fun fullBleedTitle() { titleCap.setShown(true); inlineTitle.tag = true }

    private fun size(b: Long): String {
        if (b < 1024) return "$b B"
        val u = arrayOf("KB", "MB", "GB", "TB"); var v = b / 1024.0; var i = 0
        while (v >= 1024 && i < 3) { v /= 1024; i++ }
        return if (v >= 100 || i == 0 && v == Math.floor(v)) "${v.toInt()} ${u[i]}" else "%.1f %s".format(v, u[i])
    }

    private fun meta(extra: String = ""): String {
        val ext = name.substringAfterLast('.', "").uppercase()
        val label = when (kind) { "docx" -> "Word document"; "pptx" -> "Presentation"; "xlsx" -> "Spreadsheet"; "md" -> "Markdown"; else -> ext.ifEmpty { "File" } }
        return label + extra + "  ·  " + size(file.length()) + "  ·  " + java.text.DateFormat.getDateInstance(java.text.DateFormat.MEDIUM).format(java.util.Date(file.lastModified()))
    }

    /** Large title block, first thing in the scroll content (same metrics as the browser's header). */
    private fun header(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL; setPadding(0, topI + 60.dp, 0, 0)
        val t = TextView(context).apply {
            text = name.substringBeforeLast('.', name).ifEmpty { name }; textSize = 34f; typeface = bold; setTextColor(ink)
            setPadding(20.dp, 10.dp, 20.dp, 0); maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.MIDDLE
            androidx.core.widget.TextViewCompat.setAutoSizeTextTypeUniformWithConfiguration(this, 18, 34, 1, android.util.TypedValue.COMPLEX_UNIT_SP)
        }
        val sub = TextView(context).apply { text = meta(); textSize = 13.5f; setTextColor(dim); setPadding(21.dp, 0, 20.dp, 12.dp) }
        titleTv = t; subTv = sub
        addView(t); addView(sub)
    }

    /** Header + body inside one scroller; returns the scroller. */
    private fun page(vararg body: View): ScrollView {
        val hdr = header()
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(0, 0, 0, botI + 110.dp) }
        col.addView(hdr, LinearLayout.LayoutParams(-1, -2))
        body.forEach { col.addView(it) }
        val sv = ScrollView(this).apply { isVerticalScrollBarEnabled = false; overScrollMode = View.OVER_SCROLL_NEVER; addView(col, ViewGroup.LayoutParams(-1, -2)) }
        sv.setOnScrollChangeListener { _, _, y, _, _ -> chrome(y > 0, hdr.top + (titleTv?.bottom ?: 0) - y < topI + 52.dp) }
        content.addView(sv, FrameLayout.LayoutParams(-1, -1))
        return sv
    }

    private fun card(inner: View) = FrameLayout(this).apply {
        background = round(surface, 22)
        addView(inner, FrameLayout.LayoutParams(-1, -2))
        layoutParams = LinearLayout.LayoutParams(-1, -2).apply { setMargins(16.dp, 0, 16.dp, 12.dp) }
    }

    private fun body(mono: Boolean) = TextView(this).apply {
        setTextColor(ink); setPadding(20.dp, 18.dp, 20.dp, 18.dp)
        if (mono) { typeface = Typeface.MONOSPACE; textSize = 12.5f; setLineSpacing(2.dp.toFloat(), 1f) } else { textSize = 16f; setLineSpacing(3.dp.toFloat(), 1f) }
    }

    /** Floating glass pill at the bottom, like the browser's dock. */
    private fun dock(inner: View, w: Int, h: Int = 56): GlassBar = GlassBar(this, { content }, glassFill).apply {
        addView(inner, FrameLayout.LayoutParams(-1, -1)); addView(GlowRing(context), FrameLayout.LayoutParams(-1, -1)); glass += this
        root.addView(this, FrameLayout.LayoutParams(w, h.dp, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply { bottomMargin = botI + 14.dp; if (w == -1) { leftMargin = 24.dp; rightMargin = 24.dp } })
    }

    // ---------- menu ----------
    private fun openMenu() {
        val m = mutableListOf<MenuEntry>()
        plain?.let { t -> m += MenuEntry("Copy text", R.drawable.ic_copy) {
            (getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText(name, t))
            Toast.makeText(this, "Copied", Toast.LENGTH_SHORT).show()
        } }
        m += MenuEntry("Open with…", R.drawable.ic_more) { external() }
        m += MenuEntry("Share", R.drawable.ic_share) { share() }
        menu = MorphMenu(this, root, { content }, glassFill, ink, errorC, (ink and 0x00FFFFFF) or (0x26 shl 24), medium).also { it.show(moreBtn, R.drawable.ic_more, m) }
    }

    private fun mime() = android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(file.extension.lowercase()) ?: "*/*"
    private fun uri() = FileProvider.getUriForFile(this, "$packageName.fp", file)
    private fun external() {
        try { startActivity(Intent.createChooser(Intent(Intent.ACTION_VIEW).setDataAndType(uri(), mime()).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), name)) }
        catch (_: Exception) { Toast.makeText(this, "No app can open this file", Toast.LENGTH_SHORT).show() }
    }
    private fun share() {
        try { startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType(mime()).putExtra(Intent.EXTRA_STREAM, uri()).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), name)) }
        catch (_: Exception) { Toast.makeText(this, "Can't share this file", Toast.LENGTH_SHORT).show() }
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
        fullBleedTitle()
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER; setPadding(32.dp, 0, 32.dp, 0) }
        col.addView(TextView(this).apply { text = "Can't preview this file"; textSize = 20f; typeface = bold; setTextColor(ink); gravity = Gravity.CENTER })
        col.addView(TextView(this).apply { text = (t.message ?: t.javaClass.simpleName).take(160); textSize = 13.5f; setTextColor(dim); gravity = Gravity.CENTER; setPadding(0, 8.dp, 0, 22.dp) })
        col.addView(TextView(this).apply {
            text = "Open with…"; textSize = 15f; typeface = medium; setTextColor(primary); gravity = Gravity.CENTER; setPadding(24.dp, 12.dp, 24.dp, 12.dp)
            background = round(ColorUtils.setAlphaComponent(primary, 0x1F), 999); setOnClickListener { external() }; Feel.squish(this, 1.07f, 0.91f)
        })
        content.addView(col, FrameLayout.LayoutParams(-1, -1))
    }

    // ---------- images ----------
    private fun showImage() = bg({ decodeImage(file.path) }) { bmp ->
        fullBleedTitle()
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
        fullBleedTitle()
        val rw = (resources.displayMetrics.widthPixels * 1.6f).toInt()
        val cache = object : LruCache<Int, Bitmap>((Runtime.getRuntime().maxMemory() / 6).toInt()) { override fun sizeOf(k: Int, v: Bitmap) = v.byteCount }
        val lm = LinearLayoutManager(this)
        val rv = RecyclerView(this).apply {
            layoutManager = lm; clipToPadding = false; overScrollMode = View.OVER_SCROLL_NEVER
            setPadding(0, topI + 64.dp, 0, botI + 90.dp); setItemViewCacheSize(2)
        }
        val pageTv = TextView(this).apply { textSize = 15f; typeface = medium; setTextColor(ink); gravity = Gravity.CENTER; setPadding(0, 0, 0, 0) }
        fun pageNow(): Int = max(0, (if (lm.findFirstCompletelyVisibleItemPosition() >= 0) lm.findFirstCompletelyVisibleItemPosition() else lm.findFirstVisibleItemPosition()))
        pageTv.text = "1 / ${d.w.size}"
        rv.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(v: RecyclerView, dx: Int, dy: Int) { pageTv.text = "${pageNow() + 1} / ${d.w.size}"; chrome(rv.canScrollVertically(-1), true) }
        })
        rv.adapter = object : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
            override fun getItemCount() = d.w.size
            override fun onCreateViewHolder(p: ViewGroup, t: Int): RecyclerView.ViewHolder {
                val iv = ImageView(p.context).apply {
                    scaleType = ImageView.ScaleType.FIT_XY; setBackgroundColor(Color.WHITE); clipToOutline = true
                    outlineProvider = object : ViewOutlineProvider() { override fun getOutline(v: View, o: Outline) { o.setRoundRect(0, 0, v.width, v.height, 12.dp.toFloat()) } }
                }
                iv.layoutParams = RecyclerView.LayoutParams(-1, -2).apply { setMargins(14.dp, 6.dp, 14.dp, 6.dp) }
                return object : RecyclerView.ViewHolder(iv) {}
            }
            override fun onBindViewHolder(vh: RecyclerView.ViewHolder, i: Int) {
                val iv = vh.itemView as ImageView
                val lp = iv.layoutParams as RecyclerView.LayoutParams
                val pw = (rv.width - 28.dp).coerceAtLeast(1)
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
        if (d.w.size > 1) {
            val n = d.w.size
            val w = pageTv.paint.measureText("$n / $n").toInt() + 44.dp      // fixed size from the widest label: a small pill, centred at the bottom
            dock(pageTv, w, 44)
        }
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
        val out: CharSequence = if (md) Md.render(t, Md.Cols(ink, dim, codeBg, primary)) else t
        Triple(out, cut, md || name.endsWith(".txt", true))
    }) { (text, cut, prose) ->
        val tv = body(!prose)
        if (text is Spanned) tv.movementMethod = LinkMovementMethod.getInstance() else tv.setTextIsSelectable(true)
        val shown: CharSequence = if (cut) SpannableStringBuilder(text).append("\n\n— File is larger than 1.5 MB, showing the beginning —") else text
        tv.text = shown; plain = shown
        page(card(tv))
    }

    // ---------- office ----------
    private fun showDocx() = bg({
        val t = try { Office.docx(file) } catch (e: IllegalStateException) { if (e.message?.startsWith("No text") == true) null else throw e }
        val imgs = if (t == null) Office.docxImages(file, 1400) else emptyList()
        if (t == null && imgs.isEmpty()) throw IllegalStateException("This document has no text or pictures that can be previewed")
        t to imgs
    }) { (text, imgs) ->
        if (text != null) {
            plain = text
            page(card(body(false).apply { this.text = text; setTextIsSelectable(true) }))
        } else {
            // image-only document (e.g. a PDF converted to Word): show its pictures page by page
            val rows = imgs.map { bm ->
                FrameLayout(this).apply {
                    layoutParams = LinearLayout.LayoutParams(-1, -2).apply { setMargins(16.dp, 0, 16.dp, 12.dp) }
                    background = round(Color.WHITE, 16); clipToOutline = true
                    addView(ImageView(context).apply { setImageBitmap(bm); adjustViewBounds = true; scaleType = ImageView.ScaleType.FIT_CENTER }, FrameLayout.LayoutParams(-1, -2))
                }
            }
            page(*rows.toTypedArray())
            subTv?.text = meta("  ·  ${imgs.size} picture" + if (imgs.size == 1) "" else "s")
        }
    }

    private fun showPptx() = bg({ Pptx.load(file) }) { deck ->
        if (deck.slides.isEmpty()) { fail(IllegalStateException("No slides found in this presentation")); return@bg }
        val rows = ArrayList<View>()
        deck.slides.forEachIndexed { i, s ->
            val frame = FrameLayout(this).apply { layoutParams = LinearLayout.LayoutParams(-1, -2).apply { setMargins(16.dp, 0, 16.dp, 14.dp) } }
            frame.addView(SlideView(this, s, deck.images), FrameLayout.LayoutParams(-1, -2))
            frame.addView(TextView(this).apply {
                text = "${i + 1}"; textSize = 11f; typeface = bold; setTextColor(Color.WHITE); gravity = Gravity.CENTER
                background = round(0x88000000.toInt(), 99); setPadding(9.dp, 2.dp, 9.dp, 2.dp)
            }, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.END).apply { setMargins(0, 0, 8.dp, 8.dp) })
            rows += frame
        }
        plain = deck.slides.joinToString("\n\n") { it.text }.trim().ifEmpty { null }
        page(*rows.toTypedArray())
        subTv?.text = meta("  ·  ${deck.slides.size} slide" + if (deck.slides.size == 1) "" else "s")
    }

    private fun showXlsx() = bg({ Office.xlsx(file) }) { sheets ->
        if (sheets.isEmpty()) { fail(IllegalStateException("Empty workbook")); return@bg }
        val tv = TextView(this).apply { typeface = Typeface.MONOSPACE; textSize = 12.5f; setTextColor(ink); setPadding(18.dp, 16.dp, 18.dp, 16.dp); setTextIsSelectable(true) }
        val hs = HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(tv) }
        val chips = ArrayList<TextView>()
        val bar = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(8.dp, 0, 8.dp, 0) }
        fun pick(i: Int) {
            val g = Office.grid(sheets[i].second); tv.text = g; plain = g
            chips.forEachIndexed { j, c ->
                c.setTextColor(if (j == i) primary else ink); c.typeface = if (j == i) bold else medium
                c.background = round(if (j == i) ColorUtils.setAlphaComponent(primary, 0x1F) else Color.TRANSPARENT, 999)
            }
        }
        sheets.forEachIndexed { i, s ->
            val c = TextView(this).apply { text = s.first; textSize = 14f; gravity = Gravity.CENTER; setPadding(16.dp, 0, 16.dp, 0); setOnClickListener { pick(i) }; Feel.squish(this, 1.08f, 0.9f) }
            chips += c; bar.addView(c, LinearLayout.LayoutParams(-2, 40.dp).apply { setMargins(2.dp, 0, 2.dp, 0) })
        }
        page(card(hs))
        subTv?.text = meta("  ·  ${sheets.size} sheet" + if (sheets.size == 1) "" else "s")
        if (sheets.size > 1) dock(HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(bar, ViewGroup.LayoutParams(-2, -1)) }, -1, 60)
        pick(0)
    }

    // ---------- audio / video ----------
    private fun showMedia() {
        val audio = isAudio()
        val vv = VideoView(this)
        vv.setVideoPath(file.path)
        fullBleedTitle()
        if (audio) {
            val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER; setPadding(32.dp, 0, 32.dp, 90.dp) }
            col.addView(TextView(this).apply {
                text = "♪"; textSize = 56f; typeface = bold; setTextColor(primary); gravity = Gravity.CENTER
                background = round(ColorUtils.setAlphaComponent(primary, if (night) 0x38 else 0x22), 44)
            }, LinearLayout.LayoutParams(150.dp, 150.dp))
            col.addView(TextView(this).apply { text = name.substringBeforeLast('.', name); textSize = 22f; typeface = bold; setTextColor(ink); gravity = Gravity.CENTER; setPadding(0, 22.dp, 0, 0) })
            col.addView(TextView(this).apply { text = meta(); textSize = 13.5f; setTextColor(dim); gravity = Gravity.CENTER; setPadding(0, 4.dp, 0, 0) })
            content.addView(col, FrameLayout.LayoutParams(-1, -1))
            content.addView(vv, FrameLayout.LayoutParams(1, 1))
        } else content.addView(vv, FrameLayout.LayoutParams(-1, -1, Gravity.CENTER))

        val play = ImageView(this).apply { setImageResource(R.drawable.ic_pause); setColorFilter(ink); setPadding(14.dp, 14.dp, 14.dp, 14.dp); Feel.squish(this, 1.15f, 0.88f) }
        val seek = SeekBar(this).apply {
            progressTintList = ColorStateList.valueOf(primary); thumbTintList = ColorStateList.valueOf(primary)
            progressBackgroundTintList = ColorStateList.valueOf((ink and 0x00FFFFFF) or (0x30 shl 24))
        }
        val time = TextView(this).apply { textSize = 13f; typeface = medium; setTextColor(dim); setPadding(0, 0, 18.dp, 0); minWidth = 44.dp }
        val bar = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(6.dp, 0, 6.dp, 0) }
        bar.addView(play, LinearLayout.LayoutParams(52.dp, 52.dp)); bar.addView(seek, LinearLayout.LayoutParams(0, -2, 1f)); bar.addView(time)
        dock(bar, -1, 64)
        fun fmt(ms: Int): String { val s = ms / 1000; return "%d:%02d".format(s / 60, s % 60) }
        var drag = false
        val tick = object : Runnable {
            override fun run() {
                if (!drag) { seek.progress = vv.currentPosition; time.text = fmt(vv.currentPosition) }
                play.setImageResource(if (vv.isPlaying) R.drawable.ic_pause else R.drawable.ic_play)
                ui.postDelayed(this, 250)
            }
        }
        vv.setOnPreparedListener { seek.max = vv.duration; time.text = fmt(0); vv.start(); ui.post(tick) }
        vv.setOnCompletionListener { play.setImageResource(R.drawable.ic_play); seek.progress = seek.max }
        vv.setOnErrorListener { _, _, _ -> ui.removeCallbacksAndMessages(null); fail(IllegalStateException("This format isn't supported by the built-in player")); true }
        play.setOnClickListener { if (vv.isPlaying) vv.pause() else { if (vv.currentPosition >= vv.duration - 300) vv.seekTo(0); vv.start() }; play.setImageResource(if (vv.isPlaying) R.drawable.ic_pause else R.drawable.ic_play) }
        seek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(s: SeekBar, p: Int, user: Boolean) { if (user) time.text = fmt(p) }
            override fun onStartTrackingTouch(s: SeekBar) { drag = true }
            override fun onStopTrackingTouch(s: SeekBar) { drag = false; vv.seekTo(s.progress) }
        })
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
    private fun ln(p: XmlPullParser): String = p.name.substringAfter(':')
    private fun att(p: XmlPullParser, n: String): String? {
        for (i in 0 until p.attributeCount) if (p.getAttributeName(i).substringAfter(':') == n) return p.getAttributeValue(i)
        return null
    }
    private fun on(p: XmlPullParser): Boolean { val v = att(p, "val"); return v == null || (v != "0" && v != "false" && v != "none") }
    private fun mainPart(z: ZipFile): String = Ox.rels(z, "").values.firstOrNull { it.type.endsWith("/officeDocument") }?.target ?: "word/document.xml"

    /** Pictures of a Word file in reading order (for documents that are only images). */
    fun docxImages(f: File, maxPx: Int, limit: Int = 24): List<Bitmap> = ZipFile(f).use { z ->
        val main = mainPart(z)
        val rels = Ox.rels(z, main)
        val p = parser(z, main) ?: return@use emptyList<Bitmap>()
        val out = ArrayList<Bitmap>(); val seen = HashSet<String>()
        var ev = p.eventType
        while (ev != XmlPullParser.END_DOCUMENT && out.size < limit) {
            if (ev == XmlPullParser.START_TAG && ln(p) == "blip") {
                val id = att(p, "embed"); val t = if (id != null) rels[id]?.target else null
                if (t != null && seen.add(t)) Ox.image(z, t, maxPx)?.let { out += it }
            }
            ev = p.next()
        }
        out
    }
    private fun parser(z: ZipFile, entry: String): XmlPullParser? {
        val e = z.getEntry(entry) ?: return null
        return Xml.newPullParser().also { it.setInput(z.getInputStream(e), null) }
    }

    fun docx(f: File): CharSequence = ZipFile(f).use { z ->
        val p = parser(z, mainPart(z)) ?: throw IllegalStateException("Not a valid Word file")
        val sb = SpannableStringBuilder()
        var paraStart = 0; var style = ""; var list = false
        var b = false; var i = false; var u = false; var st = false
        var inRPr = false; var inPPr = false; var inT = false; var cell = 0
        var ev = p.eventType
        var skip = 0                  // inside mc:Fallback: a second copy of what the mc:Choice already holds
        while (ev != XmlPullParser.END_DOCUMENT) {
            if (skip > 0) {
                if (ev == XmlPullParser.START_TAG) skip++ else if (ev == XmlPullParser.END_TAG) skip--
                ev = p.next(); continue
            }
            if (ev == XmlPullParser.START_TAG && ln(p) == "Fallback") { skip = 1; ev = p.next(); continue }
            when (ev) {
                XmlPullParser.START_TAG -> when (ln(p)) {
                    "p" -> { paraStart = sb.length; style = ""; list = false }
                    "pPr" -> inPPr = true
                    "pStyle" -> if (inPPr) style = att(p, "val") ?: ""
                    "numPr" -> list = true
                    "r" -> { b = false; i = false; u = false; st = false }
                    "rPr" -> inRPr = true
                    "b" -> if (inRPr && !inPPr) b = on(p)
                    "i" -> if (inRPr && !inPPr) i = on(p)
                    "u" -> if (inRPr && !inPPr) u = on(p)
                    "strike" -> if (inRPr && !inPPr) st = on(p)
                    "t" -> inT = true
                    "tab" -> if (!inPPr) sb.append('\t')
                    "br", "cr" -> sb.append('\n')
                    "tc" -> cell++
                }
                XmlPullParser.TEXT -> if (inT) {
                    val s = sb.length; sb.append(p.text)
                    if (b) sb.setSpan(StyleSpan(Typeface.BOLD), s, sb.length, F)
                    if (i) sb.setSpan(StyleSpan(Typeface.ITALIC), s, sb.length, F)
                    if (u) sb.setSpan(UnderlineSpan(), s, sb.length, F)
                    if (st) sb.setSpan(StrikethroughSpan(), s, sb.length, F)
                }
                XmlPullParser.END_TAG -> when (ln(p)) {
                    "pPr" -> inPPr = false
                    "rPr" -> inRPr = false
                    "t" -> inT = false
                    "p" -> {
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
                    "tc" -> { cell--; sb.append("  │  ") }
                    "tr" -> sb.append('\n')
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
