package dev.glimfiles

import android.animation.ValueAnimator
import android.content.Intent
import android.content.SharedPreferences
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.*
import android.provider.Settings
import android.text.Editable
import android.text.InputType
import android.text.TextUtils
import android.text.TextWatcher
import android.util.LruCache
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.InputMethodManager
import android.webkit.MimeTypeMap
import android.widget.*
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.content.FileProvider
import androidx.core.content.res.ResourcesCompat
import androidx.core.graphics.ColorUtils
import androidx.core.widget.NestedScrollView
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.recyclerview.widget.DefaultItemAnimator
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.color.MaterialColors
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.R as MR
import java.io.File
import java.io.IOException
import java.text.DateFormat
import java.util.Date
import java.util.concurrent.Executors

/** One line of the list: a section header (0), an item (1: file or place), the empty note (2), the title block (3) or the storage card (5). */
private class Row(val kind: Int, val text: String = "", val sub: String = "", val e: Entry? = null, val color: Int = 0,
                  val tile: String = "", val value: String? = null, val act: (() -> Unit)? = null, val glyph: String = "", val pin: String? = null,
                  val data: Any? = null, val icon: Int = 0, val pick: ((Int) -> Unit)? = null)

/** One category tile on the home page (3 per row, kind 9). */
private data class Tile(val id: String, val label: String, val color: Int, val icon: Int, val count: String?)

/** State of a Settings-page switch row (6) and chip row (7); data classes so the list diff can tell when they changed. */
private data class Sw(val on: Boolean)
private data class Ch(val names: List<String>, val sel: Int)
private class ANode(val norm: String, val orig: String, val dir: Boolean, val size: Long)
private class AItem(val full: String, val dir: Boolean, val size: Long, val up: Boolean = false)
private enum class BK { MAIN, TONAL, DANGER }
private class Btn(val label: String, val kind: BK, val w: Float = 1f, val act: () -> Unit)
/** Rows that share one rounded card: files / places (1), switches (6), chip pickers (7). */
private fun grouped(kind: Int) = kind == 1 || kind == 6 || kind == 7
/** Theme to come back to after a night-mode switch recreates the activity: the Settings page itself. */
private var restoreCwd: String? = null

class MainActivity : AppCompatActivity() {
    private val ex = Executors.newSingleThreadExecutor()          // navigation only: folder loads and the home sweep never queue behind heavy work
    private val pool = Executors.newFixedThreadPool(3)           // extract, copy, compress, delete, archive listing
    private var active = 0                                       // jobs running now (the capsule closes only when the last one ends)
    private var homeAgain = false
    private val refreshIdx = Runnable { loadHome(true); if (cwd.startsWith("@") && cwd != "@settings") load(cwd) }
    private val thumbEx = Executors.newFixedThreadPool(2)
    private val thumbs = object : LruCache<String, Bitmap>((Runtime.getRuntime().maxMemory() / 16).toInt().coerceIn(4 shl 20, 48 shl 20)) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount
    }
    private val searchRun = Runnable { buildRows() }       // search is debounced: one rebuild after the typing pauses
    private var homeBusy = false
    private val ui = Handler(Looper.getMainLooper())
    private lateinit var prefs: SharedPreferences

    private var cwd = ""                       // "" = the Browse page
    private var gen = 0                        // ignores answers of a folder load that is no longer current
    private var all = listOf<Entry>()
    private var rows = listOf<Row>()
    private val sel = linkedSetOf<String>()
    private var selectMode = false
    private var clip = listOf<String>()
    private var cut = false
    private var query = ""
    private var hidden = false
    private var sort = "name"
    private val scrollAt = HashMap<String, Pair<Int, Int>>()

    private lateinit var titleTv: TextView
    private lateinit var sub: TextView
    private lateinit var crumbs: LinearLayout
    private lateinit var crumbScroll: HorizontalScrollView
    private lateinit var search: EditText
    private lateinit var list: RecyclerView
    private lateinit var bar: GlassBar
    private lateinit var barRow: LinearLayout
    private lateinit var backBtn: View
    private lateinit var moreBtn: View
    private lateinit var rootView: FrameLayout
    private var morphMenu: MorphMenu? = null
    private var rowMenu: GlassMenu? = null
    private lateinit var selectBtn: TextView
    private val adapter = Adapter()
    private val motion = Swapper(this)
    private var navDir = BlurDir.LEFT
    private var barMode = ""
    private var cols = false
    private var plusOn = false
    private var scrollHidden = false
    private var selP = 0f                      // 0..1: how far the Select-mode checkboxes have slid in
    private var selShown = false
    private var selAnim: ValueAnimator? = null
    private var renderedCwd = "\u0000"
    private var catCounts: Map<String, Int> = emptyMap()
    private var pillIdx = -1
    private lateinit var pill: View
    private lateinit var stage: FrameLayout
    private var lastX = 0f; private var lastY = 0f
    private lateinit var plus: GlassBar
    private lateinit var island: Island
    private lateinit var topScrim: View
    private lateinit var topFade: TopFade
    private lateinit var bottomFade: TopFade
    private lateinit var topBlur: BlurFade
    private lateinit var bottomBlur: BlurFade

    // ---- tokens (same roles as Glimkey's SettingsUi) ----
    private val night by lazy { resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES }
    private fun mc(attr: Int, fb: Int) = MaterialColors.getColor(this, attr, fb)
    private val pageBg by lazy { if (night) ColorUtils.blendARGB(mc(MR.attr.colorSurface, 0xFF141218.toInt()), Color.BLACK, 0.45f) else mc(MR.attr.colorSurfaceContainer, 0xFFF2F2F7.toInt()) }
    private val surface by lazy { if (night) mc(MR.attr.colorSurfaceContainerHigh, 0xFF2B2B2B.toInt()) else mc(MR.attr.colorSurfaceContainerLowest, Color.WHITE) }
    private val onSurface by lazy { mc(MR.attr.colorOnSurface, Color.WHITE) }
    private val onSurfaceVar by lazy { mc(MR.attr.colorOnSurfaceVariant, Color.GRAY) }
    private val selectedBg by lazy { mc(MR.attr.colorSecondaryContainer, 0xFFD0E4FF.toInt()) }
    private val primary by lazy { mc(MR.attr.colorPrimary, 0xFF4A4D55.toInt()) }
    private val errorC by lazy { mc(MR.attr.colorError, Color.RED) }
    /** Press highlight of a list row: a soft rounded pill, never the square slab of the row itself. */
    private val rowGlow by lazy { (onSurface and 0x00FFFFFF) or ((if (night) 0x1C else 0x12) shl 24) }
    private val hair by lazy { (onSurface and 0x00FFFFFF) or (0x1A shl 24) }
    private val medium: Typeface by lazy { ResourcesCompat.getFont(this, R.font.gsr_medium) ?: Typeface.DEFAULT_BOLD }
    private val bold: Typeface by lazy { ResourcesCompat.getFont(this, R.font.gsr_bold) ?: Typeface.DEFAULT_BOLD }
    private val dfShort by lazy { DateFormat.getDateInstance(DateFormat.SHORT) }
    private val dfMedium by lazy { DateFormat.getDateInstance(DateFormat.MEDIUM) }
    private val dateTmp = Date()
    private fun fmtDate(t: Long, short: Boolean): String { dateTmp.time = t; return (if (short) dfShort else dfMedium).format(dateTmp) }
    /** Corner sets of the grouped-card rows, shared by every row (first / middle / last / single). */
    private val radii by lazy {
        val t = 22.dp.toFloat()
        arrayOf(floatArrayOf(0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f), floatArrayOf(t, t, t, t, 0f, 0f, 0f, 0f), floatArrayOf(0f, 0f, 0f, 0f, t, t, t, t), floatArrayOf(t, t, t, t, t, t, t, t))
    }
    private fun round(c: Int, r: Int) = GradientDrawable().apply { setColor(c); cornerRadius = r.dp.toFloat() }
    private fun glassFill() = glassFillFor(night, surface)
    private val onPrimary by lazy { mc(MR.attr.colorOnPrimary, Color.WHITE) }
    /** Tonal card colour for grouped rows, inputs and chips inside sheets and dialogs. */
    private val tonal by lazy { if (night) ColorUtils.blendARGB(surface, Color.WHITE, 0.07f) else pageBg }
    private val sheet by lazy { GlimSheet(this, SheetStyle(surface, tonal, onSurface, onSurfaceVar, primary, errorC, hair, medium, bold)) { rootView } }
    private fun <T : EditText> field(v: T): T = v.apply {
        background = round(tonal, 16); setPadding(16.dp, 13.dp, 16.dp, 13.dp)
        textSize = 16f; typeface = medium; setTextColor(onSurface); setHintTextColor(onSurfaceVar)
    }
    /** Pill chips in a row (replaces the old Spinners): one is selected, [pick] gets its index. */
    private fun chips(names: List<String>, sel0: Int, pick: (Int) -> Unit): View {
        var cur = sel0
        val row = LinearLayout(this).apply { setPadding(0, 6.dp, 0, 2.dp) }
        fun paint() = names.indices.forEach { i ->
            (row.getChildAt(i) as TextView).apply { background = round(if (i == cur) primary else tonal, 18); setTextColor(if (i == cur) onPrimary else onSurface) }
        }
        names.forEachIndexed { i, n ->
            row.addView(TextView(this).apply {
                text = n; textSize = 14.5f; typeface = medium; gravity = Gravity.CENTER; setPadding(16.dp, 0, 16.dp, 0)
                setOnClickListener { cur = i; paint(); pick(i) }; Feel.squish(this, 1.06f, 0.93f)
            }, LinearLayout.LayoutParams(-2, 36.dp).apply { marginEnd = 8.dp })
        }
        paint()
        return HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(row) }
    }
    private val int get() = Environment.getExternalStorageDirectory().path
    private val virtual get() = cwd.startsWith("@")
    /** Same hue family as the wallpaper-driven accent, so fixed colours stop fighting Material You. */
    private fun tone(c: Int) = MaterialColors.harmonize(c, primary)
    private fun hereDir(p: String): String = when {
        p.startsWith(cacheDir.path) -> Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS).path   // opened from another app / from inside an archive
        virtual || cwd == "" -> File(p).parent ?: int
        else -> cwd
    }
    private var sdCache: List<String>? = null
    private fun sdRoots() = sdCache ?: getExternalFilesDirs(null).drop(1).filterNotNull().map { it.path.substringBefore("/Android") }.also { sdCache = it }

    private var splashReady = false

    override fun onCreate(b: Bundle?) {
        val bootAt = SystemClock.uptimeMillis()
        AppCompatDelegate.setDefaultNightMode(getSharedPreferences("glimfiles", MODE_PRIVATE).getInt("theme", AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM))
        val splash = installSplashScreen()
        splash.setKeepOnScreenCondition { val t = SystemClock.uptimeMillis() - bootAt; t < Opening.MAX_MS && !(splashReady && t >= Opening.MIN_MS) }
        splash.setOnExitAnimationListener { p ->
            val parts = mutableListOf<View>(topRow)
            for (i in 0 until minOf(list.childCount, 14)) parts += list.getChildAt(i)
            val home = cwd == ""
            if (home) { titleCap.animate().cancel(); titleCap.translationX = -52.dp.toFloat() }     // the pill's resting spot: the logo lands where it stays
            Opening.play(p, parts, if (home) titleCap.logo else null, if (home) titleCap.pill else null)
            ui.postDelayed({ applyBars() }, 120); ui.postDelayed({ applyBars() }, 700)
        }
        WindowCompat.setDecorFitsSystemWindows(window, false)
        super.onCreate(b)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        // HyperOS / MIUI / ColorOS paint their own white scrim under the gesture bar unless the app opts out explicitly
        window.statusBarColor = Color.TRANSPARENT
        window.navigationBarColor = Color.TRANSPARENT
        if (Build.VERSION.SDK_INT >= 29) { window.isNavigationBarContrastEnforced = false; window.isStatusBarContrastEnforced = false }
        window.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(pageBg))      // whatever shows behind the bars is the page colour, never white
        prefs = getSharedPreferences("glimfiles", MODE_PRIVATE)
        Archive.tmp = cacheDir
        Media.ctx = applicationContext
        Media.onIndexed = { ui.removeCallbacks(refreshIdx); ui.postDelayed(refreshIdx, 500) }
        Fs.root = prefs.getBoolean("root", false)
        hidden = prefs.getBoolean("hidden", false)
        cols = prefs.getBoolean("cols", false)
        grid = prefs.getBoolean("grid", false)
        sort = prefs.getString("sort", "name") ?: "name"
        Feel.userAnim = prefs.getBoolean("anim", true)
        Feel.speed = prefs.getFloat("speed", 1f)
        Feel.style = prefs.getInt("style", 0)
        Feel.sheetBlur = prefs.getBoolean("sheetBlur", true)
        Feel.edgeMode = prefs.getInt("edgeMode", 1)
        build()
        applyBars()
        clearStaleFx()
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                when {
                    morphMenu?.isOpen == true -> morphMenu?.dismiss()
                    rowMenu?.isOpen == true -> rowMenu?.dismiss()
                    selectMode -> endSelect()
                    search.visibility == View.VISIBLE -> hideSearch()
                    cwd == "" -> finish()
                    else -> up()
                }
            }
        })
        load("")
        restoreCwd?.let { restoreCwd = null; if (it != "") load(it) }
        if (b == null) handleExternal()
        // root-file copies made for viewers (see Fs.readable) used to pile up in the cache forever
        ex.execute {
            try { val old = System.currentTimeMillis() - 3_600_000L; cacheDir.listFiles()?.filter { (it.name.startsWith("open_") || it.name.startsWith("xr_")) && it.lastModified() < old }?.forEach { it.deleteRecursively() } } catch (_: Throwable) {}
            // staging folders of extractions the system killed half way
            if (!Jobs.any()) try { synchronized(prefs) { prefs.getStringSet("parts", emptySet())?.forEach { File(it).deleteRecursively() }; prefs.edit().remove("parts").apply() } } catch (_: Throwable) {}
        }
    }

    /**
     * The window must be edge-to-edge: the root draws under both system bars. Some ROMs / AppCompat sub-decors keep a fitsSystemWindows
     * layer (or leftover padding) above our root after a night-mode recreate, which clips the page at the bar edges. Strip it.
     */
    private fun ensureFullBleed() {
        val fixed = mutableListOf<String>()
        var v: View? = rootView.parent as? View
        while (v != null) {
            val dirty = v.fitsSystemWindows || v.paddingLeft != 0 || v.paddingTop != 0 || v.paddingRight != 0 || v.paddingBottom != 0
            if (dirty) { fixed += "${v.javaClass.simpleName}(fit=${v.fitsSystemWindows},pt=${v.paddingTop},pb=${v.paddingBottom})"; v.fitsSystemWindows = false; v.setPadding(0, 0, 0, 0) }
            v = v.parent as? View
        }
        if (fixed.isNotEmpty()) ViewCompat.requestApplyInsets(rootView)   // silent: it used to toast its debug info on every launch
    }

    /** Blur / dim / ghost leftovers must never survive a (re)create: whatever the previous theme left on the window is wiped. */
    private fun clearStaleFx() {
        if (Build.VERSION.SDK_INT >= 31) { rootView.setRenderEffect(null); stage.setRenderEffect(null); list.setRenderEffect(null) }
        (rootView.parent as? ViewGroup)?.overlay?.clear()
        stage.overlay.clear()
        window.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(pageBg))
        window.statusBarColor = Color.TRANSPARENT; window.navigationBarColor = Color.TRANSPARENT
        if (Build.VERSION.SDK_INT >= 29) { window.isNavigationBarContrastEnforced = false; window.isStatusBarContrastEnforced = false }
        ViewCompat.requestApplyInsets(rootView)
    }

    override fun onDestroy() { ui.removeCallbacks(searchRun); ui.removeCallbacks(refreshIdx); thumbEx.shutdownNow(); super.onDestroy() }

    override fun dispatchTouchEvent(ev: android.view.MotionEvent): Boolean {
        if (ev.actionMasked == android.view.MotionEvent.ACTION_DOWN) { lastX = ev.rawX; lastY = ev.rawY }
        return super.dispatchTouchEvent(ev)
    }

    /** 0 off, 1 gradient fade, 2 glass blur: only the chosen layer is visible, so the others cost nothing. */
    private fun applyEdge() {
        val f = if (Feel.edgeMode == 1) View.VISIBLE else View.GONE; val b = if (Feel.edgeMode == 2) View.VISIBLE else View.GONE
        topFade.visibility = f; bottomFade.visibility = f; topBlur.visibility = b; bottomBlur.visibility = b
    }

    private fun applyBars() = applySystemBars(window, !isNight(this))

    override fun onWindowFocusChanged(hasFocus: Boolean) { super.onWindowFocusChanged(hasFocus); if (hasFocus) { ensureFullBleed(); applyBars() } }

    override fun onResume() { super.onResume(); applyBars(); if (Build.VERSION.SDK_INT >= 31 && morphMenu?.isOpen != true) rootView.setRenderEffect(null); sdCache = null; if (!hasAccess()) { splashReady = true; askAccess() } else if (cwd != "") load(cwd) else loadHome() }

    // ---- permission ----
    private fun hasAccess() = if (Build.VERSION.SDK_INT >= 30) Environment.isExternalStorageManager()
        else checkSelfPermission(android.Manifest.permission.READ_EXTERNAL_STORAGE) == android.content.pm.PackageManager.PERMISSION_GRANTED
    private var asked = false
    private fun askAccess() {
        if (asked) return; asked = true
        sheetDialog("Allow file access", "Glimfiles needs access to all files to browse and manage your storage.", null, listOf(
            Btn("Not now", BK.TONAL) { asked = false },
            Btn("Allow", BK.MAIN, 1.4f) {
                asked = false
                if (Build.VERSION.SDK_INT >= 30) startActivity(Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:$packageName")))
                else requestPermissions(arrayOf(android.Manifest.permission.READ_EXTERNAL_STORAGE, android.Manifest.permission.WRITE_EXTERNAL_STORAGE), 1)
            },
        ), cancelable = false)
    }
    override fun onRequestPermissionsResult(r: Int, p: Array<out String>, g: IntArray) { super.onRequestPermissionsResult(r, p, g); if (cwd != "") load(cwd) }

    // ---- layout ----
    private val glass = mutableListOf<GlassBar>()
    private var topInset = 0
    private lateinit var topRow: LinearLayout
    private lateinit var headerBox: LinearLayout
    private lateinit var inlineTitle: TextView
    private lateinit var titleCap: TitleCapsule
    private lateinit var selectWrap: GlassBar
    private var grid = false
    private var lmGrid = false
    private val gridOn get() = grid && cwd != "" && cwd != "@settings"

    private fun glassPill(inner: View, lp: FrameLayout.LayoutParams, act: () -> Unit) = GlassBar(this, { stage }, glassFill()).apply {
        addView(inner, lp); addView(GlowRing(context), FrameLayout.LayoutParams(-1, -1))
        setOnClickListener { act() }; Feel.squish(this, 1.07f, 0.91f); glass += this
    }
    private fun circle(icon: Int, act: () -> Unit) =
        glassPill(ImageView(this).apply { setImageResource(icon); setColorFilter(onSurface) }, FrameLayout.LayoutParams(22.dp, 22.dp, Gravity.CENTER), act)

    private fun build() {
        val root = FrameLayout(this).apply { setBackgroundColor(pageBg) }
        rootView = root

        // floating glass controls: they stay put while the large title scrolls away (iOS 26/27, ColorOS 17)
        backBtn = circle(R.drawable.ic_back) { up() }
        selectBtn = TextView(this).apply { text = "Select"; textSize = 15f; typeface = medium; setTextColor(onSurface); gravity = Gravity.CENTER; setPadding(18.dp, 0, 18.dp, 0) }
        selectWrap = glassPill(selectBtn, FrameLayout.LayoutParams(-2, -1, Gravity.CENTER)) { if (selectMode) endSelect() else { selectMode = true; refresh() } }
        titleCap = TitleCapsule(this, { stage }, glassFill(), onSurface, bold)
        inlineTitle = titleCap.label
        titleCap.setLogo(true)
        glass += titleCap.pill
        topRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(16.dp, 8.dp, 16.dp, 0) }
        topRow.addView(backBtn, LinearLayout.LayoutParams(44.dp, 44.dp))
        topRow.addView(titleCap, LinearLayout.LayoutParams(0, 44.dp, 1f).apply { setMargins(8.dp, 0, 8.dp, 0) })
        topRow.addView(selectWrap, LinearLayout.LayoutParams(88.dp, 44.dp).apply { rightMargin = 10.dp })
        moreBtn = circle(R.drawable.ic_more) { mainMenu() }
        topRow.addView(moreBtn, LinearLayout.LayoutParams(44.dp, 44.dp))

        // large title block: first item of the list, so it scrolls with the content
        titleTv = TextView(this).apply { textSize = 34f; typeface = bold; setTextColor(onSurface); setPadding(20.dp, 10.dp, 20.dp, 0); maxLines = 1; ellipsize = TextUtils.TruncateAt.MIDDLE; androidx.core.widget.TextViewCompat.setAutoSizeTextTypeUniformWithConfiguration(this, 18, 34, 1, android.util.TypedValue.COMPLEX_UNIT_SP) }
        sub = TextView(this).apply { textSize = 13.5f; setTextColor(onSurfaceVar); setPadding(21.dp, 0, 20.dp, 10.dp) }
        crumbs = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(16.dp, 2.dp, 16.dp, 8.dp) }
        crumbScroll = HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(crumbs) }
        search = EditText(this).apply {
            hint = "Search in this folder"; textSize = 16f; setSingleLine(); visibility = View.GONE
            background = round(surface, 26); setPadding(20.dp, 0, 20.dp, 0); setTextColor(onSurface); setHintTextColor(onSurfaceVar)
            addTextChangedListener(object : TextWatcher {
                override fun afterTextChanged(s: Editable?) { query = s?.toString().orEmpty(); ui.removeCallbacks(searchRun); ui.postDelayed(searchRun, 120) }
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            })
        }
        headerBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; layoutParams = RecyclerView.LayoutParams(-1, -2); setPadding(0, 60.dp, 0, 0) }
        headerBox.addView(titleTv); headerBox.addView(sub); headerBox.addView(crumbScroll)
        headerBox.addView(search, LinearLayout.LayoutParams(-1, 50.dp).apply { setMargins(16.dp, 4.dp, 16.dp, 6.dp) })

        list = RecyclerView(this).apply {
            layoutManager = LinearLayoutManager(context); adapter = this@MainActivity.adapter
            itemAnimator = DefaultItemAnimator().apply { supportsChangeAnimations = false; addDuration = 260; removeDuration = 170; moveDuration = 260 }
            clipToPadding = false; setPadding(0, 0, 0, 150.dp)
            setHasFixedSize(true)
            recycledViewPool.setMaxRecycledViews(1, 24); recycledViewPool.setMaxRecycledViews(4, 24)
        }
        list.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(rv: RecyclerView, dx: Int, dy: Int) {
                if (dy > 12) scrollBar(true) else if (dy < -12) scrollBar(false)
                updateScrim()
            }
        })
        // flat page + list: this stage is what the glass refracts
        stage = FrameLayout(this).apply {
            setBackgroundColor(pageBg)
            addView(list, FrameLayout.LayoutParams(-1, -1))
        }
        root.addView(stage, FrameLayout.LayoutParams(-1, -1))
        // soft fades under the controls and above the floating bar (stands in for the progressive blur)
        topScrim = View(this).apply { background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf((pageBg and 0x00FFFFFF) or (0x66 shl 24), pageBg and 0x00FFFFFF)); alpha = 0f }
        topBlur = BlurFade(this, { stage }, ColorUtils.setAlphaComponent(pageBg, if (night) 0xCC else 0xA6)).apply { alpha = 0f }
        topFade = TopFade(this, { stage }, ColorUtils.setAlphaComponent(pageBg, if (night) 0xCC else 0xA6)).apply { alpha = 0f }
        root.addView(topBlur, FrameLayout.LayoutParams(-1, 120.dp, Gravity.TOP))
        root.addView(topFade, FrameLayout.LayoutParams(-1, 120.dp, Gravity.TOP))
        root.addView(topScrim, FrameLayout.LayoutParams(-1, 100.dp, Gravity.TOP))
        val bottomScrim = View(this).apply { background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(pageBg and 0x00FFFFFF, (pageBg and 0x00FFFFFF) or (0x66 shl 24))) }
        bottomBlur = BlurFade(this, { stage }, ColorUtils.setAlphaComponent(pageBg, if (night) 0xCC else 0xA6), bottom = true)
        bottomFade = TopFade(this, { stage }, ColorUtils.setAlphaComponent(pageBg, if (night) 0xCC else 0xA6), bottom = true)
        root.addView(bottomBlur, FrameLayout.LayoutParams(-1, 130.dp, Gravity.BOTTOM))
        root.addView(bottomFade, FrameLayout.LayoutParams(-1, 130.dp, Gravity.BOTTOM))
        applyEdge()
        root.addView(bottomScrim, FrameLayout.LayoutParams(-1, 120.dp, Gravity.BOTTOM))
        root.addView(topRow, FrameLayout.LayoutParams(-1, -2, Gravity.TOP))

        bar = GlassBar(this, { stage }, glassFill())
        barRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(8.dp, 0, 8.dp, 0) }
        bar.addView(barRow, FrameLayout.LayoutParams(-1, -1))
        pill = View(this).apply {
            background = GradientDrawable().apply { setColor(if (night) 0x1FFFFFFF else ColorUtils.setAlphaComponent(primary, 0x1F)); cornerRadius = 999f }
            alpha = 0f
        }
        bar.addView(pill, 0, FrameLayout.LayoutParams(1, 1))
        bar.enableSlide(barRow, pill)
        bar.onDragStart = { pillAnim?.cancel() }
        barRow.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> realignPill() }
        bar.addView(GlowRing(this), FrameLayout.LayoutParams(-1, -1))
        bar.visibility = View.GONE
        root.addView(bar, FrameLayout.LayoutParams(-1, 64.dp, Gravity.BOTTOM).apply { setMargins(24.dp, 0, 24.dp, 14.dp) })

        plus = GlassBar(this, { stage }, glassFill())
        plus.addView(ImageView(this).apply { setImageResource(R.drawable.ic_add); setColorFilter(onSurface) }, FrameLayout.LayoutParams(26.dp, 26.dp, Gravity.CENTER))
        plus.addView(GlowRing(this), FrameLayout.LayoutParams(-1, -1))
        plus.setOnClickListener { newMenu() }
        Feel.squish(plus, 1.1f, 0.9f)
        plus.visibility = View.GONE
        root.addView(plus, FrameLayout.LayoutParams(64.dp, 64.dp, Gravity.BOTTOM or Gravity.END).apply { setMargins(0, 0, 24.dp, 14.dp) })
        glass += bar; glass += plus

        island = Island(this, { stage }, ColorUtils.setAlphaComponent(glassFill(), if (night) 0xB4 else 0xE6), onSurface, primary, medium)
        root.addView(island, FrameLayout.LayoutParams(minOf(320.dp, resources.displayMetrics.widthPixels - 56.dp), -2, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply { bottomMargin = 100.dp })   // fixed width, centred, balanced side margins
        island.setOnClickListener {
            if (Jobs.any()) sheetDialog("Cancel this operation?", "Files already written by it are removed.", null, listOf(
                Btn("Keep going", BK.TONAL) {}, Btn("Cancel it", BK.DANGER, 1.4f) { Jobs.cancelAll() }))
        }
        setContentView(root)
        ensureFullBleed()
        root.post { ensureFullBleed() }
        ViewCompat.setOnApplyWindowInsetsListener(root) { _, ins ->
            val s = ins.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            topInset = s.top
            topRow.setPadding(16.dp, s.top + 8.dp, 16.dp, 0)
            headerPad()
            (topScrim.layoutParams as FrameLayout.LayoutParams).height = s.top + 84.dp; topScrim.requestLayout()
            (topFade.layoutParams as FrameLayout.LayoutParams).height = s.top + 96.dp; topFade.requestLayout()
            (topBlur.layoutParams as FrameLayout.LayoutParams).height = s.top + 96.dp; topBlur.requestLayout()
            (bar.layoutParams as FrameLayout.LayoutParams).bottomMargin = s.bottom + 12.dp; bar.requestLayout()
            (plus.layoutParams as FrameLayout.LayoutParams).bottomMargin = s.bottom + 12.dp; plus.requestLayout()
            (island.layoutParams as FrameLayout.LayoutParams).bottomMargin = s.bottom + 12.dp + 64.dp + 14.dp; island.requestLayout()   // floats just above the dock
            ins
        }
    }

    private fun item(icon: Int, label: String, danger: Boolean = false, active: Boolean = false, act: () -> Unit) = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER
        layoutParams = LinearLayout.LayoutParams(0, -1, 1f)
        val c = if (danger) errorC else if (active) primary else onSurface
        addView(ImageView(context).apply { setImageResource(icon); setColorFilter(c) }, LinearLayout.LayoutParams(24.dp, 24.dp))
        addView(TextView(context).apply { text = label; textSize = 12f; typeface = if (active) bold else medium; setTextColor(c); gravity = Gravity.CENTER; maxLines = 1 })
        setOnClickListener { act() }
        Feel.squish(this, 1.1f, 0.88f)
    }

    private fun needSel(): Boolean { if (sel.isEmpty()) toast("Select items first"); return sel.isNotEmpty() }
    private fun endSelect() { selectMode = false; sel.clear(); refresh() }

    private fun searchTap() {
        if (cwd == "" || cwd == "@recent") load("@all") else showSearch()
    }

    private fun refreshBar() {
        val real = cwd != "" && !virtual
        val mode = when { selectMode -> "select"; clip.isNotEmpty() && real -> "paste"; else -> "nav" }
        val plusOn = mode == "nav" && real
        setPlus(plusOn)
        (bar.layoutParams as FrameLayout.LayoutParams).rightMargin = if (plusOn) 98.dp else 24.dp; bar.requestLayout()
        val tab = when { cwd == "@settings" -> -1; search.visibility == View.VISIBLE || cwd == "@all" -> 2; cwd == "@recent" -> 1; else -> 0 }
        val items = when (mode) {
            "select" -> listOf(
                item(R.drawable.ic_copy, "Copy") { if (needSel()) { clip = sel.toList(); cut = false; endSelect() } },
                item(R.drawable.ic_move, "Move") { if (needSel()) { clip = sel.toList(); cut = true; endSelect() } },
                item(R.drawable.ic_delete, "Delete", true) { if (needSel()) confirmDelete() },
                item(R.drawable.ic_more, "More") { if (needSel()) moreMenu() },
            )
            "paste" -> listOf(
                item(R.drawable.ic_paste, "Paste ${clip.size}") { paste() },
                item(R.drawable.ic_close, "Cancel") { clip = emptyList(); refresh() },
            )
            else -> listOf(
                item(R.drawable.ic_home, "Browse", active = tab == 0) { if (search.visibility == View.VISIBLE) hideSearch(); load("") },
                item(R.drawable.ic_clock, "Recents", active = tab == 1) { if (search.visibility == View.VISIBLE) hideSearch(); load("@recent") },
                item(R.drawable.ic_search, "Search", active = tab == 2) { searchTap() },
            )
        }
        val fill = { barRow.removeAllViews(); items.forEach { barRow.addView(it) } }
        if (mode != barMode) scrollBar(false)
        val barHidden = bar.visibility != View.VISIBLE || bar.alpha < 1f
        if (barHidden) {
            bar.animate().cancel(); fill(); scrollHidden = false
            bar.visibility = View.VISIBLE; bar.translationY = 110.dp.toFloat(); bar.alpha = 0f
            bar.animate().translationY(0f).alpha(1f).setDuration(Feel.pop.settleMs).setInterpolator(Feel.pop).start()
        } else if (mode != barMode) motion.swap(barRow, BlurDir.UP, { (0 until barRow.childCount).map { barRow.getChildAt(it) } }) { fill() }
        else fill()
        barMode = mode
        placePill(if (mode == "nav") tab else -1)
        bar.pulse(700)
    }

    /** The active-tab capsule: slides (and stretches a little) to the selected button. */
    private var pillAnim: android.animation.ValueAnimator? = null
    private fun pillX(c: View) = (barRow.left + c.left + 2.dp).toFloat()

    /** Keeps the bubble exactly on its tab when the bar itself is re-laid-out (the + button comes and goes, the row is rebuilt, ...). */
    private var pillPending = 0      // placePill calls whose post has not run yet

    private fun realignPill() {
        // pillIdx is already the new tab while its glide is still queued: realigning now would put the bubble on the target before it starts moving
        if (pillIdx < 0 || pillPending > 0 || pillAnim?.isRunning == true || bar.isDragging) return
        val c = barRow.getChildAt(pillIdx) ?: return
        if (c.width == 0) return
        val x = pillX(c)
        if (kotlin.math.abs(pill.translationX - x) > 0.5f) pill.translationX = x
    }

    private fun placePill(idx: Int) {
        if (idx < 0) { pillAnim?.cancel(); if (pillIdx >= 0) { pillIdx = -1; pill.animate().cancel(); pill.animate().alpha(0f).setDuration(140).start() }; return }
        val first = pillIdx < 0; val same = pillIdx == idx
        pillIdx = idx
        pillPending++
        barRow.post {
            pillPending--
            val c = barRow.getChildAt(idx) ?: return@post
            if (c.width == 0 || pillIdx != idx) return@post
            // refreshBar often runs twice for one tap; the second call used to snap the bubble to its final spot and kill the glide
            if (!first && same && pillAnim?.isRunning == true) return@post
            val lp = pill.layoutParams as FrameLayout.LayoutParams
            val w = c.width - 4.dp; val h = bar.height - 12.dp
            if (lp.width != w || lp.height != h) { lp.width = w; lp.height = h; lp.topMargin = 6.dp; pill.layoutParams = lp }
            val tx = pillX(c)
            pillAnim?.cancel(); pill.animate().cancel()
            if (first || !Feel.animationsOn(this)) {
                pill.translationX = tx; pill.scaleX = .8f; pill.scaleY = .8f
                pill.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(Feel.pop.settleMs).setInterpolator(Feel.pop).start()
            } else if (same) { pill.translationX = tx; pill.alpha = 1f; pill.scaleX = 1f; pill.scaleY = 1f
            } else {
                // one continuous glide: soft spring, stretching mid-trip then relaxing. The target is re-read every frame, so a layout
                // change during the trip (the + button sliding in or out) bends the path instead of ending off-target.
                val from = pill.translationX; val dist = kotlin.math.abs(tx - from)
                val stretch = (dist / (w * 2.5f)).coerceIn(0f, .2f)
                pill.alpha = 1f
                pillAnim = android.animation.ValueAnimator.ofFloat(0f, 1f).apply {
                    duration = (Feel.bubble.settleMs * 1.15f).toLong(); interpolator = android.view.animation.LinearInterpolator()
                    var canceled = false
                    var dest = tx
                    addUpdateListener {
                        val t = it.animatedFraction
                        // a rebuilt tab has left = 0 until it is laid out: reading that for one frame is what made the bubble vibrate
                        barRow.getChildAt(idx)?.takeIf { v -> v.width > 0 && v.isLaidOut }?.let { v -> dest = pillX(v) }
                        pill.translationX = from + (dest - from) * Feel.bubble.getInterpolation(t)
                        val s = kotlin.math.sin(Math.PI * t.coerceIn(0f, 1f)).toFloat() * stretch
                        pill.scaleX = 1f + s; pill.scaleY = 1f - s * .35f
                    }
                    addListener(object : android.animation.AnimatorListenerAdapter() {
                        override fun onAnimationCancel(a: android.animation.Animator) { canceled = true }
                        override fun onAnimationEnd(a: android.animation.Animator) {
                            if (canceled) return
                            pill.scaleX = 1f; pill.scaleY = 1f
                            barRow.getChildAt(idx)?.takeIf { v -> v.width > 0 && v.isLaidOut }?.let { v -> pill.translationX = pillX(v) }
                        }
                    })
                    start()
                }
            }
        }
    }

    private fun setPlus(show: Boolean) {
        if (plusOn == show) return
        plusOn = show; plus.animate().cancel()
        if (show) {
            plus.visibility = View.VISIBLE; plus.translationY = 0f; plus.scaleX = .5f; plus.scaleY = .5f; plus.alpha = 0f
            plus.animate().scaleX(1f).scaleY(1f).alpha(1f).setDuration(Feel.pop.settleMs).setInterpolator(Feel.pop).start()
        } else plus.animate().scaleX(.5f).scaleY(.5f).alpha(0f).setDuration(160).withEndAction { if (!plusOn) plus.visibility = View.GONE }.start()
    }

    /** The floating bar slips away while you scroll down and comes back when you scroll up. */
    /** The dock stays where it is while scrolling. */
    private fun scrollBar(hide: Boolean) {}

    private fun updateScrim() {
        val on = list.canScrollVertically(-1)
        if (topScrim.tag != on) { topScrim.tag = on; topScrim.animate().alpha(if (on) 1f else 0f).setDuration(150).start(); topFade.animate().alpha(if (on) 1f else 0f).setDuration(150).start(); topBlur.animate().alpha(if (on) 1f else 0f).setDuration(150).start() }
        if (on && Feel.edgeMode == 2) topBlur.pulse(500)
        val lm = list.layoutManager as LinearLayoutManager
        val collapsed = cwd == "" || lm.findFirstVisibleItemPosition() > 0 || headerBox.top + titleTv.bottom < topInset + 52.dp
        if (inlineTitle.tag != collapsed) {
            inlineTitle.tag = collapsed; titleCap.setShown(collapsed)
        }
        glass.forEach { if (it.isShown && it.alpha > 0.02f) it.pulse(500) }      // hidden buttons (back/select on Browse, the + button) don't re-render the backdrop
        if (Feel.edgeMode == 2) bottomBlur.pulse(500)
    }

    private fun fade(v: View, show: Boolean) {
        if (v.tag == show) return
        v.tag = show; v.animate().cancel()
        if (show) {
            v.visibility = View.VISIBLE; v.alpha = 0f; v.scaleX = 0.8f; v.scaleY = 0.8f
            v.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(Feel.pop.settleMs).setInterpolator(Feel.pop).start()
        } else v.animate().alpha(0f).scaleX(0.8f).scaleY(0.8f).setDuration(150).withEndAction { if (v.tag == false) v.visibility = View.INVISIBLE }.start()
    }

    private fun showSearch() { list.scrollToPosition(0); search.visibility = View.VISIBLE; search.requestFocus(); (getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager).showSoftInput(search, 0); refreshBar() }
    private fun hideSearch() {
        search.setText(""); search.visibility = View.GONE
        (getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager).hideSoftInputFromWindow(search.windowToken, 0)
        refreshBar()
    }

    // ---- navigation ----
    private fun up() {
        if (virtual) { load(""); return }
        val roots = setOf(int, "/") + sdRoots()
        if (cwd in roots || File(cwd).parent == null) load("") else load(File(cwd).parent!!)
    }

    private fun load(path: String) {
        if (cwd != "") (list.layoutManager as LinearLayoutManager).let { m -> scrollAt[cwd] = m.findFirstVisibleItemPosition().coerceAtLeast(0) to (list.getChildAt(0)?.top ?: 0) }
        val my = ++gen
        navDir = if (path == "") BlurDir.RIGHT else if (cwd == "" || path.startsWith(cwd.trimEnd('/') + "/")) BlurDir.LEFT else BlurDir.RIGHT
        if (path == "") {
            loadHome(true)
            if (cwd == "") { buildRows(); return }
            motion.swap(list, navDir, { listOf(list) }) { cwd = ""; all = emptyList(); sel.clear(); selectMode = false; hideSearch(); buildRows() }
            return
        }
        ex.execute {
            try {
                val l = if (path == "@settings") emptyList<Entry>() else if (path.startsWith("@")) Cat.list(this, path.drop(1)) else Fs.list(path)
                ui.post {
                    if (my != gen) return@post
                    val navigating = path != cwd
                    val change = {
                        if (navigating) { hideSearch(); selectMode = false }
                        scrollBar(false); cwd = path; all = l; sel.removeAll { p -> l.none { it.path == p } }; buildRows(true)
                        if (path == "@all" && navigating) showSearch()
                    }
                    if (navigating) motion.swap(list, navDir, { listOf(list) }) { change() } else change()
                }
            } catch (e: Exception) { ui.post { if (my == gen) toast(e.message ?: "Error") } }
        }
    }

    /** Category counts and the Recents strip come from MediaStore off the main thread; the home page fills in when they land. */
    private var homeAt = 0L
    private fun loadHome(force: Boolean = false) {
        if (!force && catCounts.isNotEmpty() && SystemClock.uptimeMillis() - homeAt < 10_000) { splashReady = true; return }      // resume from a dialog / viewer: no MediaStore sweep
        if (homeBusy) { if (force) homeAgain = true; return }      // onCreate + onResume + load("") used to queue three identical MediaStore sweeps
        homeBusy = true
        ex.execute {
            val c = try { Cat.defs.associate { it.id to Cat.count(this, it.id) } } catch (_: Throwable) { emptyMap() }
            ui.post {
                homeBusy = false; homeAt = SystemClock.uptimeMillis(); if (c != catCounts) { catCounts = c; if (cwd == "") buildRows() }
                if (homeAgain) { homeAgain = false; loadHome(true) }
                list.post { splashReady = true }          // rows are laid out by then: the splash can let go
            }
        }
    }

    private fun free(p: String) = try { val s = StatFs(p); "${size(s.availableBytes)} free of ${size(s.totalBytes)}" } catch (_: Exception) { "" }

    private fun buildRows(restore: Boolean = false) {
        val r = mutableListOf<Row>()
        r += Row(3)
        if (cwd == "") {
            val st = try { StatFs(int).let { StorageInfo("Internal storage", it.totalBytes - it.availableBytes, it.totalBytes, int) } } catch (_: Exception) { null }
            if (st != null) r += Row(5, data = st)
            Cat.defs.chunked(3).forEachIndexed { i, ch -> r += Row(9, "tiles$i", data = ch.map { d -> Tile(d.id, d.label, tone(d.color), d.icon, catCounts[d.id]?.toString()) }) }
            r += Row(0, "SOURCES")
            sdRoots().forEach { s -> r += Row(1, "SD card", free(s), color = tone(0xFFF59E0B.toInt()), act = { load(s) }) }
            r += Row(1, "Device root", "/", color = tone(0xFF8E8E93.toInt()), act = { load("/") })
            if (Fs.root) { r += Row(1, "Data", "/data", color = tone(0xFFEF4444.toInt()), act = { load("/data") }); r += Row(1, "System", "/system", color = tone(0xFFEF4444.toInt()), act = { load("/system") }) }
            val fav = listOf("Download", "DCIM", "Pictures", "Documents", "Music", "Movies").map { File(int, it).path }.filter { File(it).isDirectory }
            val pinned = pins().filter { File(it).isDirectory && it !in fav }
            if (fav.isNotEmpty() || pinned.isNotEmpty()) {
                r += Row(0, "FAVORITES")
                fav.forEach { p -> r += Row(1, File(p).name, p.removePrefix(int), color = folderColor(p), glyph = folderGlyph(p), act = { load(p) }) }
                pinned.forEach { p -> r += Row(1, File(p).name, p.removePrefix(int), color = folderColor(p), glyph = folderGlyph(p), act = { load(p) }, pin = p) }
            }
            r += Row(0, "SETTINGS")
            r += Row(1, "Settings", "Animations, page style, theme and more", color = tone(0xFF8E8E93.toInt()), icon = R.drawable.ic_palette, act = { load("@settings") })
        } else if (cwd == "@settings") {
            settingsRows(r)
        } else {
            val by = if (virtual && sort == "name") "date" else sort      // categories read best newest-first
            val blank = cwd == "@all" && query.isEmpty()
            val ql = query.lowercase()
            val l = if (blank) emptyList() else all.filter { (hidden || !it.name.startsWith(".")) && (ql.isEmpty() || it.lname.contains(ql)) }
                .sortedWith(Comparator { a, b ->
                    if (a.dir != b.dir) (if (a.dir) -1 else 1) else when (by) {
                        "size" -> b.size.compareTo(a.size); "date" -> b.mtime.compareTo(a.mtime); else -> a.lname.compareTo(b.lname)
                    }
                })
            l.forEach { r += Row(1, e = it) }
            if (l.isEmpty()) r += Row(2, if (blank) "Type to search all files" else if (query.isEmpty()) "Empty folder" else "No results")
        }
        val old = rows
        val animate = renderedCwd == cwd && old.isNotEmpty() && gridOn == lmGrid
        renderedCwd = cwd
        rows = r
        if (animate) { diff(old, r).dispatchUpdatesTo(adapter); refresh(false) } else refresh()
        if (restore && !animate) scrollAt[cwd]?.let { (list.layoutManager as LinearLayoutManager).scrollToPositionWithOffset(it.first, it.second) }
    }

    // ---- animated list updates: rows that appear, leave or move get the item animator instead of a hard reload ----
    private fun edges(l: List<Row>, i: Int) = (i == 0 || !grouped(l[i - 1].kind)) to (i == l.lastIndex || !grouped(l[i + 1].kind))

    private fun diff(old: List<Row>, new: List<Row>) = DiffUtil.calculateDiff(object : DiffUtil.Callback() {
        override fun getOldListSize() = old.size
        override fun getNewListSize() = new.size
        override fun areItemsTheSame(o: Int, n: Int): Boolean {
            val a = old[o]; val b = new[n]
            if (a.kind != b.kind) return false
            return if (a.e != null || b.e != null) a.e?.path == b.e?.path else if (a.kind == 0 || a.kind == 9 || grouped(a.kind)) a.text == b.text else true
        }
        override fun areContentsTheSame(o: Int, n: Int): Boolean {
            val a = old[o]; val b = new[n]
            return a.e == b.e && a.text == b.text && a.sub == b.sub && a.value == b.value && a.color == b.color && a.tile == b.tile &&
                a.glyph == b.glyph && a.pin == b.pin && a.data == b.data && edges(old, o) == edges(new, n)
        }
    }, false)

    private fun headerPad() = headerBox.setPadding(0, topInset + if (cwd == "") 64.dp else 60.dp, 0, 0)

    private fun titleText() = when {
        cwd == "" -> "Glimfiles"
        selectMode -> if (sel.isEmpty()) "Select items" else "${sel.size} selected"
        virtual -> Cat.title(cwd.drop(1))
        else -> File(cwd).name.ifEmpty { "/" }
    }

    private fun refresh(notify: Boolean = true) {
        val home = cwd == ""
        val title = titleText()
        titleTv.visibility = if (home) View.GONE else View.VISIBLE      // Browse: just the pill, no big title
        motion.swapText(titleTv, title, navDir); motion.swapText(inlineTitle, title, BlurDir.UP)
        applyLayout(); headerPad()
        val subT = if (cwd == "@settings") "" else if (home) (if (Fs.root) "Root access on" else "") else "${rows.count { it.kind == 1 }} items" + if (Fs.root) "  ·  Root" else ""
        sub.visibility = if (subT.isEmpty()) View.GONE else View.VISIBLE
        motion.swapText(sub, subT, BlurDir.UP)
        fade(backBtn, !home); fade(selectWrap, !home && cwd != "@settings")
        // title pill hugs the left edge; when the back button is hidden (Browse) it slides into the space the button leaves
        titleCap.setLogo(home)
        titleCap.animate().translationX(if (home) -52.dp.toFloat() else 0f).setDuration(220).start()
        motion.swapText(selectBtn, if (selectMode) "Done" else "Select", BlurDir.UP)
        crumbScroll.visibility = if (home || virtual) View.GONE else View.VISIBLE
        if (!home && !virtual) crumbsFor(cwd)
        if (selectMode != selShown) { selShown = selectMode; animSel(if (selectMode) 1f else 0f) }
        if (notify) adapter.notifyDataSetChanged()
        refreshBar()
        list.post { updateScrim() }
    }

    /** Checkboxes slide in/out of every visible row instead of popping in and shoving the content sideways. */
    private fun animSel(to: Float) {
        selAnim?.cancel()
        if (!Feel.animationsOn(this)) { selP = to; applySelAll(); return }
        selAnim = ValueAnimator.ofFloat(selP, to).apply {
            duration = (280 * Feel.speed).toLong(); interpolator = Feel.outEase
            addUpdateListener { selP = it.animatedValue as Float; applySelAll() }
            start()
        }
    }
    private fun applySelAll() { for (i in 0 until list.childCount) (list.getChildAt(i) as? RowView)?.applySel(selP) }

    /** Breadcrumb as tonal chips: the long "storage / emulated / 0" prefix collapses to "Internal storage" (or "SD card"). */
    private var crumbKey = ""
    private fun crumbsFor(path: String) {
        if (crumbKey == path) return
        crumbKey = path
        crumbs.removeAllViews()
        val segs = path.split("/").filter { it.isNotEmpty() }
        val items = ArrayList<Pair<String, String>>()
        items += "Browse" to ""
        var start = 0; var acc = ""
        if (segs.size >= 3 && segs[0] == "storage" && segs[1] == "emulated" && segs[2] == "0") { acc = "/storage/emulated/0"; items += "Internal storage" to acc; start = 3 }
        else if (segs.size >= 2 && segs[0] == "storage" && Regex("[0-9A-Fa-f]{4}-[0-9A-Fa-f]{4}").matches(segs[1])) { acc = "/storage/${segs[1]}"; items += "SD card" to acc; start = 2 }
        for (i in start until segs.size) { acc = "$acc/${segs[i]}"; items += segs[i] to acc }
        items.forEachIndexed { i, (label, target) ->
            val last = i == items.lastIndex
            if (i > 0) crumbs.addView(ImageView(this).apply {
                setImageResource(R.drawable.ic_chevron); setColorFilter(onSurfaceVar); alpha = .55f
            }, LinearLayout.LayoutParams(14.dp, 14.dp).apply { setMargins(3.dp, 0, 3.dp, 0) })
            crumbs.addView(TextView(this).apply {
                text = label; textSize = 13.5f; typeface = if (last) bold else medium; gravity = Gravity.CENTER; maxLines = 1
                setPadding(14.dp, 0, 14.dp, 0)
                background = GradientDrawable().apply {
                    cornerRadius = 17.dp.toFloat()
                    setColor(if (last) (primary and 0x00FFFFFF) or (0x26 shl 24) else surface)
                }
                setTextColor(if (last) primary else onSurface)
                if (!last) { setOnClickListener { load(target) }; Feel.press(this, 0.94f) }
            }, LinearLayout.LayoutParams(-2, 34.dp))
        }
        crumbScroll.post { crumbScroll.fullScroll(View.FOCUS_RIGHT) }
    }

    // ---- list ----
    private fun toggle(e: Entry) {
        if (!sel.remove(e.path)) sel.add(e.path)
        val i = rows.indexOfFirst { it.e?.path == e.path }
        if (i >= 0) adapter.notifyItemChanged(i, 1)
        val t = titleText(); motion.swapText(titleTv, t, navDir); motion.swapText(inlineTitle, t, BlurDir.UP)
    }
    private fun size(b: Long): String {
        if (b < 1024) return "$b B"
        val u = arrayOf("KB", "MB", "GB", "TB"); var v = b / 1024.0; var i = 0
        while (v >= 1024 && i < 3) { v /= 1024; i++ }
        return String.format("%.1f %s", v, u[i])
    }

    private val imgExt = setOf("jpg", "jpeg", "png", "webp", "gif", "bmp")
    private fun thumb(icon: FileIcon, e: Entry) {
        if (e.name.substringAfterLast('.', "").lowercase() !in imgExt) return
        thumbs.get(e.path)?.let { icon.setThumb(e.path, it); return }
        thumbEx.execute {
            try {
                if (!icon.isFor(e.path) || !File(e.path).canRead()) return@execute      // row already recycled while queued: skip the decode
                val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeFile(e.path, o)
                var s = 1; while (o.outWidth / (s * 2) >= 160 && o.outHeight / (s * 2) >= 160) s *= 2
                val bm = BitmapFactory.decodeFile(e.path, BitmapFactory.Options().apply { inSampleSize = s }) ?: return@execute
                thumbs.put(e.path, bm); icon.post { icon.setThumb(e.path, bm) }
            } catch (_: Throwable) {}
        }
    }

    private inner class RowView : LinearLayout(this@MainActivity) {
        val dot = CheckDot(context, primary)
        val icon = FileIcon(context)
        val name = TextView(context).apply { textSize = 16.5f; typeface = medium; setTextColor(onSurface); maxLines = 1; ellipsize = TextUtils.TruncateAt.MIDDLE }
        val meta = TextView(context).apply { textSize = 13f; setTextColor(onSurfaceVar); maxLines = 1; ellipsize = TextUtils.TruncateAt.END }
        val value = TextView(context).apply { textSize = 15f; setTextColor(onSurfaceVar) }
        val chev = ImageView(context).apply { setImageResource(R.drawable.ic_chevron); setColorFilter(onSurfaceVar) }
        val div = View(context)
        val content = LinearLayout(context)
        init {
            orientation = VERTICAL
            layoutParams = RecyclerView.LayoutParams(-1, -2).apply { setMargins(16.dp, 0, 16.dp, 0) }
            content.orientation = HORIZONTAL; content.gravity = Gravity.CENTER_VERTICAL; content.setPadding(14.dp, 9.dp, 14.dp, 9.dp)
            val box = LinearLayout(context).apply { orientation = VERTICAL; addView(name); addView(meta) }
            content.addView(dot, LayoutParams(24.dp, 24.dp).apply { marginEnd = 12.dp })
            content.addView(icon, LayoutParams(44.dp, 44.dp))
            content.addView(box, LayoutParams(0, -2, 1f).apply { marginStart = 14.dp; marginEnd = 8.dp })
            content.addView(value); content.addView(chev, LayoutParams(20.dp, 20.dp))
            addView(content, LayoutParams(-1, -2))
            div.setBackgroundColor(hair)
            addView(div, LayoutParams(-1, 1))
            Feel.glow(this, rowGlow)
        }
        var isEntry = false
        fun applySel(p0: Float) {
            val p = if (isEntry) p0.coerceIn(0f, 1f) else 0f
            val lp = dot.layoutParams as LayoutParams
            val w = (24.dp * p).toInt(); val m = (12.dp * p).toInt()
            if (lp.width != w || lp.marginEnd != m) { lp.width = w; lp.marginEnd = m; dot.layoutParams = lp }
            dot.alpha = p; dot.visibility = if (p > 0.01f) View.VISIBLE else View.GONE
            val dl = div.layoutParams as LayoutParams; val ms = 72.dp + (36.dp * p).toInt()
            if (dl.marginStart != ms) { dl.marginStart = ms; div.layoutParams = dl }
        }
        fun bind(pos: Int, r: Row) {
            val first = pos == 0 || !grouped(rows[pos - 1].kind)
            val last = pos == rows.lastIndex || !grouped(rows[pos + 1].kind)
            val e = r.e
            Feel.clearGlow(this)
            val checked = e != null && e.path in sel
            val bg = (background as? GradientDrawable) ?: GradientDrawable().also { background = it }
            bg.setColor(if (checked) selectedBg else surface); bg.cornerRadii = radii[(if (first) 1 else 0) + (if (last) 2 else 0)]
            val same = dot.tag == e?.path; dot.tag = e?.path
            dot.set(checked, same)
            isEntry = e != null
            applySel(selP)
            div.visibility = if (last) View.GONE else View.VISIBLE
            if (e != null) {
                name.text = e.name
                if (e.dir) icon.folder(folderColor(e.path), folderGlyph(e.path)) else { icon.file(e, night); thumb(icon, e) }
                val date = fmtDate(e.mtime, cols)
                meta.visibility = View.VISIBLE
                meta.text = (if (e.dir || cols) "" else size(e.size) + "  ·  ") + date + (if (virtual) "  ·  ${File(e.path).parentFile?.name.orEmpty()}" else "") + if (e.perm.isNotEmpty()) "  ·  ${e.perm}" else ""
                value.visibility = if (cols && !e.dir) View.VISIBLE else View.GONE; value.text = if (cols && !e.dir) size(e.size) else ""
                chev.visibility = View.GONE
                setOnClickListener { if (selectMode) toggle(e) else if (e.dir) load(e.path) else open(e) }
                setOnLongClickListener { v -> if (selectMode) toggle(e) else entryMenu(e, v); true }
            } else {
                name.text = r.text; meta.text = r.sub; meta.visibility = if (r.sub.isEmpty()) View.GONE else View.VISIBLE
                if (r.icon != 0) icon.tile(r.color, "", r.icon) else if (r.tile.isEmpty()) icon.folder(r.color, r.glyph) else icon.tile(r.color, r.tile)
                value.visibility = if (r.value != null) View.VISIBLE else View.GONE; value.text = r.value.orEmpty()
                chev.visibility = if (r.value == null || r.icon != 0) View.VISIBLE else View.GONE
                setOnClickListener { r.act?.invoke() }
                if (r.pin != null) setOnLongClickListener { togglePin(r.pin); true } else setOnLongClickListener(null)
            }
        }
    }

    // ---- Settings page (cwd == "@settings") ----
    private fun savePref(f: SharedPreferences.Editor.() -> Unit) { prefs.edit().apply(f).apply() }

    private fun settingsRows(r: MutableList<Row>) {
        fun sw(title: String, sub: String, color: Int, tile: String, icon: Int, on: Boolean, act: () -> Unit) {
            r += Row(6, title, sub, color = tone(color), tile = tile, icon = icon, data = Sw(on), act = act)
        }
        fun ch(title: String, sub: String, color: Int, tile: String, icon: Int, names: List<String>, sel: Int, pick: (Int) -> Unit) {
            r += Row(7, title, sub, color = tone(color), tile = tile, icon = icon, data = Ch(names, sel), pick = pick)
        }
        val modes = intArrayOf(AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM, AppCompatDelegate.MODE_NIGHT_NO, AppCompatDelegate.MODE_NIGHT_YES)
        val themeSel = modes.indexOf(prefs.getInt("theme", AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM)).coerceAtLeast(0)
        val speeds = floatArrayOf(0.65f, 1f, 1.5f)
        val speedSel = if (Feel.speed < 0.9f) 0 else if (Feel.speed > 1.1f) 2 else 1

        r += Row(0, "Appearance")
        ch("Theme", "Light, dark or follow the system", 0xFF5856D6.toInt(), "", R.drawable.ic_palette, listOf("System", "Light", "Dark"), themeSel) { setThemeMode(modes[it]) }
        ch("Page style", "How pages change when you open a folder", 0xFF0A84FF.toInt(), "", R.drawable.ic_move, listOf("Blur", "Slide", "Fade", "None"), Feel.style) {
            Feel.style = it; savePref { putInt("style", it) }; buildRows()
        }
        ch("Under bars", "What sits behind the top and bottom controls: nothing, a soft fade (light) or glass blur (can lag)", 0xFF64D2FF.toInt(), "", R.drawable.ic_image, listOf("Off", "Fade", "Blur"), Feel.edgeMode) { m ->
            Feel.edgeMode = m; savePref { putInt("edgeMode", m) }
            list.postDelayed({
                // let the row's press spring finish first: attaching live glass layers mid-animation is what froze the row
                for (i in 0 until list.childCount) list.getChildAt(i).apply { animate().cancel(); scaleX = 1f; scaleY = 1f }
                applyEdge()
                buildRows()
                list.post { updateScrim(); if (m == 2) { bottomBlur.pulse(600); topBlur.pulse(600) } }
            }, 160)
        }
        sw("Blur behind sheets", "Soften the page while a sheet is open", 0xFF32ADE6.toInt(), "", R.drawable.ic_image, Feel.sheetBlur) {
            Feel.sheetBlur = !Feel.sheetBlur; savePref { putBoolean("sheetBlur", Feel.sheetBlur) }; buildRows()
        }

        r += Row(0, "Animation")
        sw("Animations", "Springs, morphs and page transitions", 0xFFFF2D55.toInt(), "", R.drawable.ic_play, Feel.userAnim) {
            Feel.userAnim = !Feel.userAnim; savePref { putBoolean("anim", Feel.userAnim) }; buildRows()
        }
        ch("Speed", "How fast transitions run", 0xFFFF9500.toInt(), "", R.drawable.ic_clock, listOf("Fast", "Normal", "Relaxed"), speedSel) {
            Feel.speed = speeds[it]; savePref { putFloat("speed", Feel.speed) }; buildRows()
        }

        r += Row(0, "Browsing")
        sw("Icon view", "Show folders as a grid of icons", 0xFF34C759.toInt(), "", R.drawable.ic_grid, grid) { toggleGrid() }
        sw("Hidden files", "Show files starting with a dot", 0xFF8E8E93.toInt(), ".", 0, hidden) { toggleHidden() }
        sw("Size column", "Show file sizes on the right", 0xFFFF9500.toInt(), "kB", 0, cols) { toggleCols() }
        ch("Sort by", "Folders always first", 0xFF5856D6.toInt(), "", R.drawable.ic_sort, listOf("Name", "Size", "Date"), listOf("name", "size", "date").indexOf(sort).coerceAtLeast(0)) {
            setSort(listOf("name", "size", "date")[it])
        }

        r += Row(0, "Advanced")
        sw("Root access", if (Fs.root) "Folders open through su" else "Allows /data, /system and protected folders", 0xFF34C759.toInt(), "su", 0, Fs.root) { toggleRoot() }
        r += Row(1, "Reset to defaults", "Theme, animation and browsing options", color = tone(0xFFEF4444.toInt()), icon = R.drawable.ic_refresh, act = { resetTweaks() })
    }

    /** Night mode change recreates the activity, so remember to land back on the Settings page. */
    private fun setThemeMode(mode: Int) {
        if (prefs.getInt("theme", AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM) == mode) return
        savePref { putInt("theme", mode) }
        restoreCwd = cwd
        AppCompatDelegate.setDefaultNightMode(mode)
    }

    private fun resetTweaks() {
        Feel.userAnim = true; Feel.speed = 1f; Feel.style = 0; Feel.sheetBlur = true; Feel.edgeMode = 1
        applyEdge()
        hidden = false; cols = false; grid = false; sort = "name"
        savePref { remove("anim"); remove("speed"); remove("style"); remove("sheetBlur"); remove("edgeBlur"); remove("edgeBlur2"); remove("edgeFade"); remove("edgeMode"); remove("hidden"); remove("cols"); remove("grid"); remove("sort") }
        toast("Settings reset")
        if (prefs.getInt("theme", AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM) != AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM) {
            savePref { remove("theme") }; restoreCwd = cwd; AppCompatDelegate.setDefaultNightMode(AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM)
        } else buildRows()
    }

    private fun applyBg(v: View, first: Boolean, last: Boolean) {
        val bg = (v.background as? GradientDrawable) ?: GradientDrawable().also { v.background = it }
        bg.setColor(surface); bg.cornerRadii = radii[(if (first) 1 else 0) + (if (last) 2 else 0)]
    }

    private fun tileOf(icon: FileIcon, r: Row) { if (r.icon != 0) icon.tile(r.color, "", r.icon) else icon.tile(r.color, r.tile) }

    /** Settings: icon tile, title, caption and a switch. The whole row is the tap target. */
    private inner class SwitchRow : LinearLayout(this@MainActivity) {
        val icon = FileIcon(context)
        val name = TextView(context).apply { textSize = 16.5f; typeface = medium; setTextColor(onSurface); maxLines = 1; ellipsize = TextUtils.TruncateAt.END }
        val meta = TextView(context).apply { textSize = 13f; setTextColor(onSurfaceVar); maxLines = 2; ellipsize = TextUtils.TruncateAt.END }
        val sw = MaterialSwitch(context).apply { isClickable = false; isFocusable = false }
        val div = View(context)
        init {
            orientation = VERTICAL
            layoutParams = RecyclerView.LayoutParams(-1, -2).apply { setMargins(16.dp, 0, 16.dp, 0) }
            val content = LinearLayout(context).apply { orientation = HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(14.dp, 9.dp, 14.dp, 9.dp) }
            val box = LinearLayout(context).apply { orientation = VERTICAL; addView(name); addView(meta) }
            content.addView(icon, LayoutParams(44.dp, 44.dp))
            content.addView(box, LayoutParams(0, -2, 1f).apply { marginStart = 14.dp; marginEnd = 8.dp })
            content.addView(sw)
            addView(content, LayoutParams(-1, -2))
            div.setBackgroundColor(hair)
            addView(div, LayoutParams(-1, 1).apply { marginStart = 72.dp })
            Feel.glow(this, rowGlow)
        }
        fun bind(pos: Int, r: Row) {
            val first = pos == 0 || !grouped(rows[pos - 1].kind)
            val last = pos == rows.lastIndex || !grouped(rows[pos + 1].kind)
            applyBg(this, first, last)
            animate().cancel(); scaleX = 1f; scaleY = 1f; Feel.clearGlow(this)      // a rebind right after the tap must not leave the row frozen in its pressed look
            div.visibility = if (last) View.GONE else View.VISIBLE
            name.text = r.text; meta.text = r.sub; meta.visibility = if (r.sub.isEmpty()) View.GONE else View.VISIBLE
            tileOf(icon, r)
            sw.isChecked = (r.data as Sw).on
            setOnClickListener { r.act?.invoke() }
            setOnLongClickListener(null)
        }
    }

    /** Settings: icon tile, title, caption and a row of pill chips under them. */
    private inner class ChipsRow : LinearLayout(this@MainActivity) {
        val icon = FileIcon(context)
        val name = TextView(context).apply { textSize = 16.5f; typeface = medium; setTextColor(onSurface); maxLines = 1; ellipsize = TextUtils.TruncateAt.END }
        val meta = TextView(context).apply { textSize = 13f; setTextColor(onSurfaceVar); maxLines = 2; ellipsize = TextUtils.TruncateAt.END }
        val holder = FrameLayout(context)
        val div = View(context)
        init {
            orientation = VERTICAL
            layoutParams = RecyclerView.LayoutParams(-1, -2).apply { setMargins(16.dp, 0, 16.dp, 0) }
            val content = LinearLayout(context).apply { orientation = HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(14.dp, 9.dp, 14.dp, 0) }
            val box = LinearLayout(context).apply { orientation = VERTICAL; addView(name); addView(meta) }
            content.addView(icon, LayoutParams(44.dp, 44.dp))
            content.addView(box, LayoutParams(0, -2, 1f).apply { marginStart = 14.dp; marginEnd = 8.dp })
            addView(content, LayoutParams(-1, -2))
            holder.setPadding(72.dp, 0, 14.dp, 10.dp)
            addView(holder, LayoutParams(-1, -2))
            div.setBackgroundColor(hair)
            addView(div, LayoutParams(-1, 1).apply { marginStart = 72.dp })
        }
        fun bind(pos: Int, r: Row) {
            val first = pos == 0 || !grouped(rows[pos - 1].kind)
            val last = pos == rows.lastIndex || !grouped(rows[pos + 1].kind)
            applyBg(this, first, last)
            div.visibility = if (last) View.GONE else View.VISIBLE
            name.text = r.text; meta.text = r.sub; meta.visibility = if (r.sub.isEmpty()) View.GONE else View.VISIBLE
            tileOf(icon, r)
            val c = r.data as Ch
            holder.removeAllViews()
            holder.addView(chips(c.names, c.sel) { i -> r.pick?.invoke(i) })
        }
    }

    private fun applyLayout() {
        if (gridOn == lmGrid) return
        lmGrid = gridOn
        list.layoutManager = if (gridOn) GridLayoutManager(this, 3).apply {
            spanSizeLookup = object : GridLayoutManager.SpanSizeLookup() { override fun getSpanSize(p: Int) = if (rows.getOrNull(p)?.kind == 1) 1 else 3 }
        } else LinearLayoutManager(this)
    }

    /** Icon view cell: big thumbnail, name under it (iOS Files grid). */
    private inner class CellView : LinearLayout(this@MainActivity) {
        val dot = CheckDot(context, primary)
        val icon = FileIcon(context)
        val name = TextView(context).apply { textSize = 12.5f; typeface = medium; setTextColor(onSurface); maxLines = 2; gravity = Gravity.CENTER; ellipsize = TextUtils.TruncateAt.MIDDLE }
        val meta = TextView(context).apply { textSize = 11f; setTextColor(onSurfaceVar); maxLines = 1; gravity = Gravity.CENTER }
        init {
            orientation = VERTICAL; gravity = Gravity.CENTER_HORIZONTAL
            layoutParams = RecyclerView.LayoutParams(-1, -2); setPadding(6.dp, 10.dp, 6.dp, 8.dp)
            val box = FrameLayout(context)
            box.addView(icon, FrameLayout.LayoutParams(78.dp, 78.dp, Gravity.CENTER))
            box.addView(dot, FrameLayout.LayoutParams(24.dp, 24.dp, Gravity.TOP or Gravity.END).apply { setMargins(0, 0, 6.dp, 0) })
            addView(box, LayoutParams(-1, 82.dp))
            addView(name, LayoutParams(-1, -2).apply { topMargin = 6.dp }); addView(meta, LayoutParams(-1, -2))
            Feel.squish(this, 1.04f, 0.96f)
        }
        fun bind(r: Row) {
            val e = r.e ?: return
            val checked = e.path in sel
            background = GradientDrawable().apply { cornerRadius = 18.dp.toFloat(); setColor(if (checked) selectedBg else Color.TRANSPARENT) }
            val same = dot.tag == e.path; dot.tag = e.path
            dot.visibility = if (selectMode) View.VISIBLE else View.GONE; dot.set(checked, same)
            name.text = e.name
            if (e.dir) icon.folder(folderColor(e.path), folderGlyph(e.path)) else { icon.file(e, night); thumb(icon, e) }
            meta.text = if (e.dir) fmtDate(e.mtime, true) else size(e.size)
            setOnClickListener { if (selectMode) toggle(e) else if (e.dir) load(e.path) else open(e) }
            setOnLongClickListener { v -> if (selectMode) toggle(e) else entryMenu(e, v); true }
        }
    }

    // ---- Browse page: storage card ----
    /** Clean iOS-Settings-style storage card: label, one big number, a flat rounded bar, two captions. */
    private inner class StorageCard : LinearLayout(this@MainActivity) {
        val ttl = TextView(context).apply { textSize = 14f; typeface = medium; setTextColor(onSurfaceVar) }
        val num = TextView(context).apply { textSize = 36f; typeface = bold; setTextColor(onSurface); letterSpacing = -0.02f }
        val unit = TextView(context).apply { textSize = 16f; typeface = medium; setTextColor(onSurfaceVar); setPadding(6.dp, 0, 0, 0) }
        val used = TextView(context).apply { textSize = 12.5f; setTextColor(onSurfaceVar) }
        val total = TextView(context).apply { textSize = 12.5f; setTextColor(onSurfaceVar) }
        // ink colour of the theme (always the opposite of the card, so it is dark on light and light on dark); the old fill was picked from
        // `night`, which can disagree with the theme the app is actually showing and gave a near-white bar on a light card
        val usageFrom = onSurface
        val usageTo = ColorUtils.blendARGB(onSurface, surface, 0.22f)
        val usage = UsageBar(context, usageFrom, usageTo, (onSurface and 0x00FFFFFF) or (0x26 shl 24))
        var key = ""
        init {
            orientation = VERTICAL
            layoutParams = RecyclerView.LayoutParams(-1, -2).apply { setMargins(16.dp, 4.dp, 16.dp, 4.dp) }
            setPadding(22.dp, 20.dp, 22.dp, 18.dp)
            background = round(surface, 28)
            addView(ttl)
            addView(LinearLayout(context).apply { gravity = Gravity.BOTTOM; addView(num); addView(unit, LayoutParams(-2, -2).apply { bottomMargin = 7.dp }) }, LayoutParams(-2, -2).apply { topMargin = 2.dp })
            addView(usage, LayoutParams(-1, 12.dp).apply { topMargin = 14.dp })
            addView(LinearLayout(context).apply { addView(used, LayoutParams(0, -2, 1f)); addView(total) }, LayoutParams(-1, -2).apply { topMargin = 8.dp })
            Feel.press(this, 0.985f)
        }
        fun bind(s: StorageInfo) {
            ttl.text = s.title
            val fr = size(s.total - s.used); val i = fr.indexOf(' ')
            num.text = if (i > 0) fr.substring(0, i) else fr; unit.text = (if (i > 0) fr.substring(i + 1) else "") + " free"
            used.text = "${size(s.used)} used"; total.text = size(s.total)
            val f = if (s.total > 0) s.used.toFloat() / s.total else 0f
            usage.warn = f > 0.9f                                   // nearly full: the bar turns red
            val k = "${s.path}:${s.used}"
            if (key != k) {
                val first = key.isEmpty(); key = k
                if (first && Feel.animationsOn(context)) ValueAnimator.ofFloat(0f, f).apply { duration = 800; interpolator = Feel.outEase; addUpdateListener { usage.frac = it.animatedValue as Float }; start() }
                else usage.frac = f
            }
            setOnClickListener { load(s.path) }
        }
    }

    /** Home search field: a glass-rimmed capsule (same rim light as the floating buttons, but no live backdrop, so it costs nothing while scrolling). */
    private inner class SearchBarRow : FrameLayout(this@MainActivity) {
        init {
            layoutParams = RecyclerView.LayoutParams(-1, 50.dp).apply { setMargins(16.dp, 6.dp, 16.dp, 6.dp) }
            background = round(surface, 25)
            addView(LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(18.dp, 0, 18.dp, 0)
                addView(ImageView(context).apply { setImageResource(R.drawable.ic_search); setColorFilter(onSurfaceVar) }, LinearLayout.LayoutParams(22.dp, 22.dp))
                addView(TextView(context).apply { text = "Search"; textSize = 16f; setTextColor(onSurfaceVar) }, LinearLayout.LayoutParams(-2, -2).apply { leftMargin = 12.dp })
            }, LayoutParams(-1, -1))
            addView(GlowRing(context), LayoutParams(-1, -1))
            setOnClickListener { searchTap() }; Feel.squish(this, 1.03f, 0.94f)
        }
    }

    /** Three category tiles per row: tinted icon, name, item count. Same rim light and press spring as the glass controls; tiles rise in one after another. */
    private inner class TilesRow : LinearLayout(this@MainActivity) {
        private val cells = List(3) { Cell() }
        private var played = false
        private inner class Cell : FrameLayout(context) {
            val ic = ImageView(context)
            val nm = TextView(context).apply { textSize = 14.5f; typeface = medium; setTextColor(onSurface); maxLines = 1; gravity = Gravity.CENTER; ellipsize = TextUtils.TruncateAt.END }
            val ct = TextView(context).apply { textSize = 13f; setTextColor(onSurfaceVar); maxLines = 1; gravity = Gravity.CENTER }
            init {
                background = round(surface, 22)
                addView(LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL; setPadding(6.dp, 16.dp, 6.dp, 14.dp)
                    addView(ic, LinearLayout.LayoutParams(30.dp, 30.dp))
                    addView(nm, LinearLayout.LayoutParams(-1, -2).apply { topMargin = 10.dp })
                    addView(ct, LinearLayout.LayoutParams(-1, -2).apply { topMargin = 2.dp })
                }, LayoutParams(-1, -2))
                addView(GlowRing(context).apply { radius = 22.dp.toFloat() }, LayoutParams(-1, -1))
                Feel.squish(this, 1.05f, 0.93f)
            }
        }
        init {
            orientation = HORIZONTAL
            layoutParams = RecyclerView.LayoutParams(-1, -2).apply { setMargins(12.dp, 4.dp, 12.dp, 4.dp) }
            cells.forEach { addView(it, LayoutParams(0, -2, 1f).apply { setMargins(4.dp, 0, 4.dp, 0) }) }
        }
        fun bind(t: List<Tile>) {
            cells.forEachIndexed { i, c ->
                val d = t.getOrNull(i)
                c.visibility = if (d == null) View.INVISIBLE else View.VISIBLE
                if (d != null) {
                    c.ic.setImageResource(d.icon); c.ic.setColorFilter(d.color); c.nm.text = d.label; c.ct.text = d.count ?: "–"
                    c.setOnClickListener { load("@" + d.id) }
                }
            }
            if (!played) {
                played = true
                if (Feel.animationsOn(context)) cells.forEachIndexed { i, c ->
                    c.alpha = 0f; c.translationY = 14.dp.toFloat()
                    c.animate().alpha(1f).translationY(0f).setStartDelay(60L * i).setDuration(320).setInterpolator(Feel.outEase).start()
                }
            }
        }
    }

    private inner class VH(v: View) : RecyclerView.ViewHolder(v)
    private inner class Adapter : RecyclerView.Adapter<VH>() {
        override fun getItemCount() = rows.size
        override fun getItemViewType(i: Int) = if (gridOn && rows[i].kind == 1) 4 else rows[i].kind
        override fun onCreateViewHolder(p: ViewGroup, t: Int): VH = VH(when (t) {
            0 -> TextView(this@MainActivity).apply {
                textSize = 13.5f; typeface = medium; setTextColor(onSurfaceVar); setPadding(36.dp, 22.dp, 20.dp, 8.dp)
                layoutParams = RecyclerView.LayoutParams(-1, -2)
            }
            2 -> TextView(this@MainActivity).apply {
                textSize = 16f; setTextColor(onSurfaceVar); gravity = Gravity.CENTER; setPadding(24.dp, 80.dp, 24.dp, 24.dp)
                layoutParams = RecyclerView.LayoutParams(-1, -2)
            }
            3 -> headerBox.also { (it.parent as? ViewGroup)?.removeView(it) }
            4 -> CellView()
            5 -> StorageCard()
            8 -> SearchBarRow()
            9 -> TilesRow()
            6 -> SwitchRow()
            7 -> ChipsRow()
            else -> RowView()
        })
        override fun onBindViewHolder(h: VH, i: Int) {
            val r = rows[i]
            when {
                r.kind == 5 -> (h.itemView as StorageCard).bind(r.data as StorageInfo)
                r.kind == 9 -> (h.itemView as TilesRow).bind(r.data as List<Tile>)
                gridOn && r.kind == 1 -> (h.itemView as CellView).bind(r)
                r.kind == 1 -> (h.itemView as RowView).bind(i, r)
                r.kind == 6 -> (h.itemView as SwitchRow).bind(i, r)
                r.kind == 7 -> (h.itemView as ChipsRow).bind(i, r)
                r.kind == 0 || r.kind == 2 -> (h.itemView as TextView).text = r.text
            }
        }
    }

    // ---- actions ----
    private fun open(e: Entry) {
        if (Archive.isArchive(e.name) && !e.name.endsWith(".apk")) archiveMenu(e)
        else if (Viewer.supports(e.name)) async({ Fs.readable(e.path, cacheDir) }) { f -> Viewer.open(this, f, e.name) }
        else view(e)
    }

    private fun mime(f: File) = MimeTypeMap.getSingleton().getMimeTypeFromExtension(f.extension.lowercase()) ?: "*/*"

    private fun view(e: Entry) = async({ Fs.readable(e.path, cacheDir) }) { f ->
        val uri = FileProvider.getUriForFile(this, "$packageName.fp", f)
        if (f.extension.equals("apk", true)) { installApk(uri); return@async }
        try { startActivity(Intent.createChooser(Intent(Intent.ACTION_VIEW).setDataAndType(uri, mime(f)).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), e.name)) }
        catch (_: Exception) { toast("No app can open this file") }
    }

    /** An APK goes straight to the system installer (a chooser hides it). Needs "install unknown apps" for Glimfiles; if it's off, the setting opens. */
    private fun installApk(uri: android.net.Uri) {
        if (android.os.Build.VERSION.SDK_INT >= 26 && !packageManager.canRequestPackageInstalls()) {
            choose("Allow installing apps", listOf(listOf(
                SheetRow("Glimfiles needs permission to install apps before it can open an APK. Turn on \"Allow from this source\", then come back and open the file again.", R.drawable.ic_check, sub = "Permission needed"),
                SheetRow("Open settings", R.drawable.ic_move) {
                    try { startActivity(Intent(android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, android.net.Uri.parse("package:$packageName"))) } catch (_: Exception) { toast("Can't open settings") }
                },
            )))
            return
        }
        try { startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/vnd.android.package-archive").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)) }
        catch (_: Exception) { toast("Can't install this file") }
    }

    private fun share(e: Entry) = async({ Fs.readable(e.path, cacheDir) }) { f ->
        val uri = FileProvider.getUriForFile(this, "$packageName.fp", f)
        startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType(mime(f)).putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), e.name))
    }

    /** An archive handed over by OpenActivity ("Open with" from Chrome, WhatsApp...): show its menu at once. */
    private fun handleExternal() {
        val p = intent?.getStringExtra(OpenActivity.EXTRA_PATH) ?: return
        val n = intent.getStringExtra(OpenActivity.EXTRA_NAME) ?: File(p).name
        intent.removeExtra(OpenActivity.EXTRA_PATH)
        val f = File(p)
        ui.post { archiveMenu(Entry(p, n, false, f.length(), f.lastModified(), "")) }
    }

    // ---- archives (ZArchiver-style) ----
    private fun archiveMenu(e: Entry) {
        val here = hereDir(e.path); val base = Archive.baseName(e.name)
        val lead = FileIcon(this).apply { file(e, night) }
        choose(e.name, listOf(
            listOf(SheetRow("Open archive", R.drawable.ic_archive) { browseArchive(e) }),
            listOf(
                SheetRow("Extract here", R.drawable.ic_extract) { extractFlow(e, File(here), null) },
                SheetRow("Extract to \"$base\"", R.drawable.ic_add) { extractFlow(e, File(Fs.uniq(here, base)), null) },
                SheetRow("Extract to…", R.drawable.ic_move) { pickFolder("Extract to", File(here), base, "Extract") { d -> extractFlow(e, d, null) } },
            ),
            listOf(
                SheetRow("Test archive", R.drawable.ic_check) { extractFlow(e, File(cacheDir, "test"), null, test = true) },
                SheetRow("Open with…", R.drawable.ic_share) { view(e) },
            ),
        ), "${size(e.size)}  ·  ${fmtDate(e.mtime, false)}", lead)
    }

    /** Extract (all or [only] some entries) or test, with live percent in the capsule, and a password prompt when needed. */
    private fun extractFlow(e: Entry, dest: File, only: Set<String>?, pw: String? = null, test: Boolean = false) = extractBatch(listOf(e to dest), only, pw, test)

    /** Several archives in one go: one capsule, "Extracting 2/5", progress over the whole batch, one failure doesn't stop the rest. */
    private fun extractBatch(items: List<Pair<Entry, File>>, only: Set<String>? = null, pw: String? = null, test: Boolean = false) {
        if (items.isEmpty()) return
        val n = items.size
        val verb = if (test) "Testing" else "Extracting"
        val needPw = ArrayList<Pair<Entry, File>>()
        var wrong = false
        runJob("$verb…", true, finishMsg = { if (needPw.isNotEmpty()) null else if (test) "Archive is OK" else "Done" }, onDone = { err ->
            if (err == null && needPw.isNotEmpty()) askPassword(needPw[0].first.name, wrong) { p -> extractBatch(needPw.toList(), only, p, test) }
        }) { task, prog ->
            val errs = ArrayList<String>()
            items.forEachIndexed { i, (e, dest) ->
                task.check()
                if (n > 1 && active == 1) ui.post { if (active == 1) island.update("$verb ${i + 1}/$n…") }
                try { extractOne(e, dest, only, pw, test, task) { p -> prog((i * 100 + p) / n) } }
                catch (x: Cancelled) { throw x }
                catch (x: NeedPassword) { needPw += e to dest; wrong = x.wrong }
                catch (x: Exception) { errs += if (n > 1) "${e.name}: ${x.message ?: "Error"}" else (x.message ?: "Error") }
            }
            if (errs.isNotEmpty()) throw IOException(errs.joinToString("\n"))
        }
    }

    /**
     * One archive. New folders are built in a hidden staging folder and renamed into place at the end, so cancel, a wrong password
     * or a kill never leaves half an extraction behind; folders the app can't write to go through su; clashes ask once.
     */
    private fun extractOne(e: Entry, dest: File, only: Set<String>?, pw: String?, test: Boolean, task: Task, prog: (Int) -> Unit) {
        val src = Fs.readable(e.path, cacheDir)
        if (test) { Archive.extract(src, dest, pw, only, true, Opts(task), prog); return }
        val viaRoot = Fs.root && !Fs.canWriteTo(dest)
        val fresh = !Fs.exists(dest.path)
        val parent = dest.parentFile
        val staged = !viaRoot && fresh && parent != null && parent.canWrite()
        val work = when { viaRoot -> File(cacheDir, "xr_" + System.nanoTime()); staged -> File(parent, "." + dest.name + ".glimpart"); else -> dest }
        val chk: (File) -> Boolean = if (viaRoot) ({ f: File -> Fs.exists(File(dest, f.relativeTo(work).path).path) }) else ({ f: File -> f.exists() })
        val o = Opts(task, { f -> askConflict(f.name) }, chk)
        if (work != dest) { work.deleteRecursively(); track(work, true) }
        var ok = false
        try {
            Archive.extract(src, work, pw, only, false, o, prog)
            if (viaRoot) Fs.install(work, dest)
            else if (staged && !work.renameTo(dest)) throw IOException("Couldn't finish extracting to ${dest.name}")
            ok = true
        } finally {
            if (!ok) {
                o.created.asReversed().forEach { it.delete() }              // only what this run created, files first, then empty folders
                if (work != dest) work.deleteRecursively() else if (fresh) dest.deleteRecursively()
            } else if (work != dest) work.deleteRecursively()
            if (work != dest) track(work, false)
        }
        Media.scan(o.written.map { if (work != dest) File(dest, it.relativeTo(work).path) else it })
    }

    /** Remembers staging folders so the next start can clear them if the process was killed mid-extract. */
    private fun track(f: File, on: Boolean) = synchronized(prefs) {
        val set = (prefs.getStringSet("parts", emptySet()) ?: emptySet()).toMutableSet()
        if (on) set += f.path else set -= f.path
        prefs.edit().putStringSet("parts", set).apply()
    }

    /** Asked from the worker thread on the first file that already exists; blocks until answered. The answer covers the rest of the archive. */
    private fun askConflict(name: String): Policy {
        val latch = java.util.concurrent.CountDownLatch(1)
        var answer = Policy.CANCEL
        ui.post {
            if (isDestroyed || isFinishing) { latch.countDown(); return@post }
            fun pick(p: Policy) = { answer = p; latch.countDown() }
            sheetDialog("\"$name\" already exists", "Choose what to do with the files that are already there.", null, listOf(
                Btn("Replace all", BK.MAIN, act = pick(Policy.REPLACE)), Btn("Keep both", BK.TONAL, act = pick(Policy.RENAME)),
                Btn("Skip existing", BK.TONAL, act = pick(Policy.SKIP)), Btn("Cancel", BK.TONAL, act = pick(Policy.CANCEL)),
            ), cancelable = false, stack = true)
        }
        latch.await(10, java.util.concurrent.TimeUnit.MINUTES)
        return answer
    }

    private fun browseArchive(e: Entry, pw: String? = null) {
        var res: List<AEntry>? = null
        runJob("Reading…", false, finishMsg = { null }, reload = false, onDone = { err ->
            val r = res
            if (err is NeedPassword) askPassword(e.name, err.wrong) { p -> browseArchive(e, p) }
            else if (err == null && r != null) showArchive(e, r, pw)
        }) { _, _ -> res = Archive.list(Fs.readable(e.path, cacheDir), pw) }
    }

    /** Folder-by-folder view of an archive. Tap: enter a folder / open a file straight from the archive. Long-press: mark for extract / delete. */
    private fun showArchive(e: Entry, list: List<AEntry>, pw: String?) {
        val nodes = list.map { ANode(it.name.replace('\\', '/').removePrefix("./").trim('/'), it.name, it.dir, it.size) }.filter { it.norm.isNotEmpty() }
        var cur = ""
        val picked = linkedSetOf<String>()
        val dest = File(hereDir(e.path), Archive.baseName(e.name))
        var dlg: android.app.Dialog? = null
        fun origs(sel: Collection<String>) = nodes.filter { n -> sel.any { s -> n.norm == s || n.norm.startsWith("$s/") } }.map { it.orig }.toSet()
        fun bg(c: Int, r: Int) = GradientDrawable().apply { setColor(c); cornerRadius = r.dp.toFloat() }

        val head = TextView(this).apply { text = e.name; textSize = 17.5f; typeface = bold; setTextColor(onSurface); maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.MIDDLE }
        val where = TextView(this).apply { textSize = 13f; typeface = medium; setTextColor(onSurfaceVar); maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.START }
        val headBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(16.dp, 8.dp, 16.dp, 12.dp); addView(head); addView(where, LinearLayout.LayoutParams(-2, -2).apply { topMargin = 3.dp }) }
        val listBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val holds = HashMap<View, () -> Unit>()
        lateinit var scroll: NestedScrollView
        lateinit var host: MorphBox
        // same group card as every other sheet; tap opens, long-press marks
        val card = GlimSheet.group(this, listBox, tonal, onSurface, { scroll.canScrollVertically(1) || scroll.canScrollVertically(-1) }, { v -> holds[v]?.invoke() }) { act -> act() }
        scroll = object : NestedScrollView(this) {
            override fun onMeasure(w: Int, h: Int) = super.onMeasure(w, View.MeasureSpec.makeMeasureSpec(380.dp, View.MeasureSpec.AT_MOST))
        }.apply { isVerticalScrollBarEnabled = false; overScrollMode = View.OVER_SCROLL_NEVER; setPadding(10.dp, 0, 10.dp, 0); clipToPadding = false; addView(card) }

        // trail: 0 none, 1 chevron, 2 check
        fun row(label: String, sub: String?, icon: View, trail: Int, on: Boolean, click: () -> Unit): View = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL; setPadding(14.dp, 0, 16.dp, 0); minimumHeight = 56.dp
            if (on) setBackgroundColor(ColorUtils.setAlphaComponent(primary, 0x1F))
            addView(icon, LinearLayout.LayoutParams(36.dp, 36.dp).apply { marginEnd = 14.dp })
            val col = LinearLayout(this@MainActivity).apply { orientation = LinearLayout.VERTICAL; setPadding(0, 9.dp, 0, 9.dp) }
            col.addView(TextView(this@MainActivity).apply { text = label; textSize = 16.5f; typeface = medium; setTextColor(onSurface); maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.MIDDLE })
            if (sub != null) col.addView(TextView(this@MainActivity).apply { text = sub; textSize = 12.5f; typeface = medium; setTextColor(onSurfaceVar); maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.MIDDLE })
            addView(col, LinearLayout.LayoutParams(0, -2, 1f))
            if (trail == 1) addView(ImageView(this@MainActivity).apply { setImageResource(R.drawable.ic_chevron); setColorFilter(onSurfaceVar); alpha = 0.7f }, LinearLayout.LayoutParams(20.dp, 20.dp))
            if (trail == 2) addView(ImageView(this@MainActivity).apply { setImageResource(R.drawable.ic_check); setColorFilter(primary) }, LinearLayout.LayoutParams(22.dp, 22.dp))
            tag = click
        }

        var shownRows: List<View> = emptyList()
        fun rebuild(animate: Boolean = true, reset: Boolean = true): Unit = host.morph(animate) {
            val kids = LinkedHashMap<String, AItem>()
            for (n in nodes) {
                if (!n.norm.startsWith(cur) || n.norm == cur.trimEnd('/')) continue
                val rest = n.norm.removePrefix(cur)
                val first = rest.substringBefore('/')
                if (kids[first] == null) { val d = rest.contains('/') || n.dir; kids[first] = AItem(cur + first, d, if (d) 0 else n.size) }
            }
            val up = cur.trimEnd('/').substringBeforeLast('/', "").let { if (it.isEmpty()) "" else "$it/" }
            val items = (if (cur.isNotEmpty()) listOf(AItem(up, true, 0, true)) else emptyList()) +
                kids.values.sortedWith(compareBy<AItem>({ !it.dir }, { it.full.lowercase() }))
            listBox.removeAllViews(); holds.clear()
            val rows = ArrayList<View>()
            items.forEach { it0 ->
                val nm = it0.full.substringAfterLast('/')
                val v: View
                if (it0.up) {
                    val back = FrameLayout(this).apply {
                        background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(ColorUtils.setAlphaComponent(onSurface, 0x1A)) }
                        addView(ImageView(this@MainActivity).apply { setImageResource(R.drawable.ic_back); setColorFilter(onSurface) }, FrameLayout.LayoutParams(20.dp, 20.dp, Gravity.CENTER))
                    }
                    v = row("Back", it0.full.trimEnd('/').substringAfterLast('/').ifEmpty { e.name }, back, 0, false) { cur = it0.full; rebuild() }
                } else {
                    val on = it0.full in picked
                    val ic = FileIcon(this).apply { if (it0.dir) folder(folderColor("a:" + it0.full), "") else file(Entry(it0.full, nm, false, it0.size.coerceAtLeast(0), 0L, ""), night) }
                    v = row(nm, if (!it0.dir && it0.size >= 0) size(it0.size) else null, ic, if (on) 2 else if (it0.dir) 1 else 0, on) {
                        if (it0.dir) { cur = it0.full + "/"; rebuild() }
                        else nodes.firstOrNull { it.norm == it0.full }?.let { openFromArchive(e, it.orig, pw) }
                    }
                    holds[v] = { if (!picked.add(it0.full)) picked.remove(it0.full); rebuild(false, false) }
                }
                rows += v
            }
            if (rows.isEmpty()) rows += TextView(this).apply { text = "Empty"; textSize = 14f; typeface = medium; setTextColor(onSurfaceVar); setPadding(18.dp, 18.dp, 18.dp, 18.dp) }
            rows.forEachIndexed { i, v ->
                if (i > 0) listBox.addView(View(this).apply { setBackgroundColor(hair) }, LinearLayout.LayoutParams(-1, 1).apply { marginStart = 64.dp })
                listBox.addView(v, LinearLayout.LayoutParams(-1, -2))
            }
            shownRows = rows
            where.text = (if (cur.isEmpty()) "${list.size} items" else cur.trimEnd('/')) + (if (picked.isEmpty()) "" else "  ·  ${picked.size} selected")
            if (reset) scroll.scrollTo(0, 0)
            if (animate) GlimSheet.enter(this, rows, base = 0L, step = 22L)
        }

        fun pill(t: String, main: Boolean, w: Float, click: () -> Unit) = TextView(this).apply {
            text = t; textSize = if (main) 16f else 15.5f; typeface = if (main) bold else medium; gravity = Gravity.CENTER; clipToOutline = true
            setTextColor(if (main) mc(MR.attr.colorOnPrimary, Color.WHITE) else onSurface); background = bg(if (main) primary else tonal, 26)
            Feel.press(this, 0.96f); setOnClickListener { click() }
        }
        val more = pill("More", false, 1f) {
            dlg?.dismiss()
            val rows = mutableListOf(
                SheetRow("Extract all", R.drawable.ic_extract) { extractFlow(e, dest, null, pw) },
                SheetRow("Test archive", R.drawable.ic_check) { extractFlow(e, File(cacheDir, "test"), null, pw, test = true) },
            )
            if (picked.isNotEmpty() && Archive.canEdit(e.name) && !e.path.startsWith(cacheDir.path)) {
                val del = origs(picked)
                rows += SheetRow("Delete ${picked.size} from archive", R.drawable.ic_delete, danger = true) {
                    sheetDialog("Delete from ${e.name}?", "This can't be undone.", null, listOf(
                        Btn("Cancel", BK.TONAL) {},
                        Btn("Delete", BK.DANGER, 1.4f) { busy("Updating archive…") { Archive.removeFromZip(File(e.path), del, pw); Media.scan(File(e.path)) } }))
                }
            }
            choose(e.name, listOf(rows), "${list.size} items")
        }
        val close = pill("Close", false, 1f) { dlg?.dismiss() }
        val go = pill("Extract", true, 1.4f) {
            val only: Set<String>? = when { picked.isNotEmpty() -> origs(picked); cur.isNotEmpty() -> origs(listOf(cur.trimEnd('/'))); else -> null }
            dlg?.dismiss(); extractFlow(e, dest, only, pw)
        }
        val buttons = LinearLayout(this).apply { setPadding(10.dp, 4.dp, 10.dp, 8.dp) }
        buttons.addView(more, LinearLayout.LayoutParams(0, 52.dp, 1f).apply { marginEnd = 10.dp })
        buttons.addView(close, LinearLayout.LayoutParams(0, 52.dp, 1f).apply { marginEnd = 10.dp })
        buttons.addView(go, LinearLayout.LayoutParams(0, 52.dp, 1.4f))

        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        box.addView(headBox)
        box.addView(scroll, LinearLayout.LayoutParams(-1, -2))
        box.addView(buttons, LinearLayout.LayoutParams(-1, -2).apply { topMargin = 10.dp })
        host = MorphBox(this, box)
        rebuild(false)
        dlg = sheet.custom(host)
        GlimSheet.enter(this, listOf<View>(headBox) + shownRows + listOf(buttons))
    }

    /** Extracts just this one entry to the cache and opens it (viewer, or another app); nested archives open as archives. */
    private fun openFromArchive(e: Entry, orig: String, pw: String?) {
        val dest = File(cacheDir, "open_" + System.nanoTime())
        runJob("Opening…", true, finishMsg = { null }, reload = false, onDone = { err ->
            when {
                err is NeedPassword -> { dest.deleteRecursively(); askPassword(e.name, err.wrong) { p -> openFromArchive(e, orig, p) } }
                err != null -> dest.deleteRecursively()
                else -> {
                    val f = dest.walkTopDown().firstOrNull { it.isFile }
                    if (f == null) toast("Couldn't extract this item") else open(Entry(f.path, f.name, false, f.length(), f.lastModified(), ""))
                }
            }
        }) { task, prog -> Archive.extract(Fs.readable(e.path, cacheDir), dest, pw, setOf(orig), false, Opts(task), prog) }
    }

    /** "Add to archive…": adds the selection to an existing zip, or makes a new one. */
    private fun addToArchive(items: List<String>) {
        askPath("Add to zip (new or existing)", File(hereDir(items[0]), File(items[0]).nameWithoutExtension + ".zip").path) { p ->
            if (!p.lowercase().endsWith(".zip")) { toast("Use a .zip path"); return@askPath }
            if (selectMode) endSelect()
            addZip(items, File(p), null)
        }
    }

    private fun addZip(items: List<String>, zip: File, pw: String?) {
        val src = items.filter { File(it).canonicalPath != zip.canonicalPath }
        if (src.isEmpty()) return
        runJob("Adding…", true, onDone = { err -> if (err is NeedPassword) askPassword(zip.name, err.wrong) { p -> addZip(items, zip, p) } }) { task, prog ->
            task.check(); Archive.addToZip(src, zip, pw, prog); Media.scan(zip)
        }
    }

    private fun askPassword(title: String, wrong: Boolean, ok: (String) -> Unit) {
        val et = field(EditText(this).apply { hint = "Password"; setSingleLine(); inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD })
        sheetDialog(if (wrong) "Wrong password" else "Password required", title, et, listOf(
            Btn("Cancel", BK.TONAL) {}, Btn("OK", BK.MAIN, 1.4f) { ok(et.text.toString()) }), focus = et)
    }

    private fun askPath(t: String, init: String, ok: (String) -> Unit) {
        val et = field(EditText(this).apply { setText(init); setSingleLine(); inputType = InputType.TYPE_CLASS_TEXT; setSelection(init.length) })
        sheetDialog(t, null, et, listOf(Btn("Cancel", BK.TONAL) {}, Btn("OK", BK.MAIN, 1.4f) {
            val s = et.text.toString().trim(); if (s.startsWith("/")) ok(s) else toast("Enter a full path")
        }), focus = et)
    }

    /**
     * Folder picker sheet, so nobody types a path: jump to a place, walk into folders in place, make a new one, and the button
     * confirms. With [base] it can also create a folder of that name inside the chosen one (on by default).
     * [ok] gets the final destination.
     */
    private fun pickFolder(title: String, start: File, base: String?, confirm: String, ok: (File) -> Unit) {
        var cur = generateSequence(start) { it.parentFile }.firstOrNull { it.isDirectory } ?: File(int)
        var inner = base != null
        var dlg: android.app.Dialog? = null
        fun bg(c: Int, r: Int) = GradientDrawable().apply { setColor(c); cornerRadius = r.dp.toFloat() }
        fun pretty(f: File): String {
            val sd = sdRoots().firstOrNull { f.path == it || f.path.startsWith("$it/") }
            return when {
                f.path == int -> "Internal storage"
                f.path.startsWith("$int/") -> "Internal storage  ›  " + f.path.removePrefix("$int/").replace("/", "  ›  ")
                sd != null -> "SD card" + (if (f.path == sd) "" else "  ›  " + f.path.removePrefix("$sd/").replace("/", "  ›  "))
                else -> f.path
            }
        }
        val places = (listOf("Internal" to File(int), "Downloads" to File(int, "Download"), "Documents" to File(int, "Documents"), "Pictures" to File(int, "Pictures"), "DCIM" to File(int, "DCIM")) +
            sdRoots().mapIndexed { i, p -> (if (i == 0) "SD card" else "SD card ${i + 1}") to File(p) }).filter { it.second.isDirectory }

        val head = TextView(this).apply { text = title; textSize = 17.5f; typeface = bold; setTextColor(onSurface) }
        val where = TextView(this).apply { textSize = 13f; typeface = medium; setTextColor(onSurfaceVar); maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.START }
        val headBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(16.dp, 8.dp, 16.dp, 12.dp); addView(head); addView(where, LinearLayout.LayoutParams(-2, -2).apply { topMargin = 3.dp }) }
        val chipRow = LinearLayout(this).apply { setPadding(10.dp, 0, 10.dp, 0) }
        val chipScroll = HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; overScrollMode = View.OVER_SCROLL_NEVER; addView(chipRow) }
        val listBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        lateinit var scroll: NestedScrollView
        lateinit var host: MorphBox
        // same group card as every other sheet: one highlight glides from row to row under the finger, the pressed row squishes
        val card = GlimSheet.group(this, listBox, tonal, onSurface, { scroll.canScrollVertically(1) || scroll.canScrollVertically(-1) }) { act -> act() }
        scroll = object : NestedScrollView(this) {
            override fun onMeasure(w: Int, h: Int) = super.onMeasure(w, View.MeasureSpec.makeMeasureSpec(300.dp, View.MeasureSpec.AT_MOST))
        }.apply { isVerticalScrollBarEnabled = false; overScrollMode = View.OVER_SCROLL_NEVER; setPadding(10.dp, 0, 10.dp, 0); clipToPadding = false; addView(card) }
        val toggle = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL; setPadding(16.dp, 10.dp, 16.dp, 10.dp); background = bg(tonal, 24); clipToOutline = true
        }
        Feel.press(toggle, 0.98f)
        val toggleTitle = TextView(this).apply { textSize = 16.5f; typeface = medium; setTextColor(onSurface); maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.MIDDLE }
        val tick = ImageView(this).apply { setImageResource(R.drawable.ic_check); setColorFilter(primary) }
        toggle.addView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(toggleTitle)
            addView(TextView(this@MainActivity).apply { text = "Keeps the files together in their own folder"; textSize = 12.5f; typeface = medium; setTextColor(onSurfaceVar) })
        }, LinearLayout.LayoutParams(0, -2, 1f))
        toggle.addView(tick, LinearLayout.LayoutParams(22.dp, 22.dp))
        if (base == null) toggle.visibility = View.GONE
        toggleTitle.text = "New folder “$base”"

        fun target(): File = if (inner && base != null) File(Fs.uniq(cur.path, base)) else cur

        // same row as SheetRow: 36dp icon slot, 16.5 label, chevron. The group card owns the touch (tag = action).
        fun row(label: String, icon: View, chevron: Boolean, click: () -> Unit): View = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL; setPadding(14.dp, 0, 16.dp, 0); minimumHeight = 56.dp
            addView(icon, LinearLayout.LayoutParams(36.dp, 36.dp).apply { marginEnd = 14.dp })
            addView(TextView(this@MainActivity).apply { text = label; textSize = 16.5f; typeface = medium; setTextColor(onSurface); maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.MIDDLE; setPadding(0, 9.dp, 0, 9.dp) }, LinearLayout.LayoutParams(0, -2, 1f))
            if (chevron) addView(ImageView(this@MainActivity).apply { setImageResource(R.drawable.ic_chevron); setColorFilter(onSurfaceVar); alpha = 0.7f }, LinearLayout.LayoutParams(20.dp, 20.dp))
            tag = click
        }

        var shownRows: List<View> = emptyList()
        fun render(animate: Boolean = true): Unit = host.morph(animate) {
            where.text = "→  " + pretty(target())
            tick.visibility = if (inner) View.VISIBLE else View.INVISIBLE
            chipRow.removeAllViews()
            places.forEach { (name, f) ->
                val on = cur.path == f.path || cur.path.startsWith(f.path.trimEnd('/') + "/")
                chipRow.addView(TextView(this).apply {
                    text = name; textSize = 13.5f; typeface = medium; setPadding(15.dp, 8.dp, 15.dp, 8.dp)
                    setTextColor(if (on) primary else onSurface); background = bg(if (on) ColorUtils.setAlphaComponent(primary, 0x26) else tonal, 20)
                    Feel.press(this, 0.94f)
                    setOnClickListener { cur = f; render() }
                }, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = 8.dp })
            }
            listBox.removeAllViews()
            val rows = ArrayList<View>()
            if (places.none { it.second.path == cur.path } && cur.parentFile != null) {
                val up = FrameLayout(this).apply {
                    background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(ColorUtils.setAlphaComponent(onSurface, 0x1A)) }
                    addView(ImageView(this@MainActivity).apply { setImageResource(R.drawable.ic_back); setColorFilter(onSurface) }, FrameLayout.LayoutParams(20.dp, 20.dp, Gravity.CENTER))
                }
                rows += row("Back", up, false) { cur = cur.parentFile!!; render() }
            }
            val dirs = cur.listFiles()?.filter { it.isDirectory && (hidden || !it.name.startsWith(".")) }?.sortedBy { it.name.lowercase() } ?: emptyList()
            dirs.forEach { d -> rows += row(d.name, FileIcon(this).apply { folder(folderColor(d.path), folderGlyph(d.path)) }, true) { cur = d; render() } }
            if (dirs.isEmpty()) rows += TextView(this).apply { text = "No folders here"; textSize = 14f; typeface = medium; setTextColor(onSurfaceVar); setPadding(18.dp, 18.dp, 18.dp, 18.dp) }
            rows.forEachIndexed { i, v ->
                if (i > 0) listBox.addView(View(this).apply { setBackgroundColor(hair) }, LinearLayout.LayoutParams(-1, 1).apply { marginStart = 64.dp })
                listBox.addView(v, LinearLayout.LayoutParams(-1, -2))
            }
            shownRows = rows
            scroll.scrollTo(0, 0)
            if (animate) GlimSheet.enter(this, rows, base = 0L, step = 22L)
        }
        toggle.setOnClickListener { inner = !inner; render(false) }

        val newBtn = TextView(this).apply {
            text = "New folder"; textSize = 15.5f; typeface = medium; setTextColor(onSurface); gravity = Gravity.CENTER; background = bg(tonal, 26); clipToOutline = true
            Feel.press(this, 0.96f)
            setOnClickListener { ask("New folder", "") { n -> val d = File(cur, n); if (d.isDirectory || d.mkdirs()) { cur = d; render() } else toast("Can't create the folder here") } }
        }
        val goBtn = TextView(this).apply {
            text = confirm; textSize = 16f; typeface = bold; setTextColor(mc(MR.attr.colorOnPrimary, Color.WHITE)); gravity = Gravity.CENTER; background = bg(primary, 26); clipToOutline = true
            Feel.press(this, 0.96f)
            setOnClickListener { val t = target(); dlg?.dismiss(); ok(t) }
        }
        val buttons = LinearLayout(this).apply { setPadding(10.dp, 4.dp, 10.dp, 8.dp) }
        buttons.addView(newBtn, LinearLayout.LayoutParams(0, 52.dp, 1f).apply { marginEnd = 10.dp })
        buttons.addView(goBtn, LinearLayout.LayoutParams(0, 52.dp, 1.4f))

        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        box.addView(headBox)
        box.addView(chipScroll, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = 10.dp })
        box.addView(scroll, LinearLayout.LayoutParams(-1, -2))
        box.addView(toggle, LinearLayout.LayoutParams(-1, -2).apply { setMargins(10.dp, 10.dp, 10.dp, 6.dp) })
        box.addView(buttons, LinearLayout.LayoutParams(-1, -2).apply { topMargin = 6.dp })
        host = MorphBox(this, box)
        render(false)
        dlg = sheet.custom(host)
        // entrance: header, chips, rows, then the toggle and buttons spring in one after another like the other sheets
        GlimSheet.enter(this, listOf<View>(headBox, chipScroll) + shownRows + listOf(toggle, buttons))
    }

    /** Compress dialog: name, format, level and (zip) password, with progress in the capsule. */
    private fun compressDialog(items: List<String> = sel.toList()) {
        val dir = hereDir(items[0]); val base = File(items[0]).nameWithoutExtension
        val fmts = Format.values()
        val levels = listOf("Store" to 0, "Fast" to 1, "Normal" to 5, "Maximum" to 7, "Ultra" to 9)
        fun label(t: String) = TextView(this).apply { text = t; textSize = 12.5f; typeface = medium; setTextColor(onSurfaceVar); setPadding(4.dp, 16.dp, 0, 0) }
        val name = field(EditText(this).apply { setText(base); setSingleLine(); inputType = InputType.TYPE_CLASS_TEXT; setSelection(base.length) })
        val pw = field(EditText(this).apply { hint = "Password (optional)"; setSingleLine(); inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD })
        val pwLabel = label("Encryption: AES-256, zip only")
        val splits = listOf("Off" to 0L, "10 MB" to (10L shl 20), "50 MB" to (50L shl 20), "100 MB" to (100L shl 20), "500 MB" to (500L shl 20), "1 GB" to (1L shl 30), "2 GB" to (2L shl 30), "4 GB" to (4L shl 30))
        var si = 0
        val spl = chips(splits.map { it.first }, 0) { si = it }
        var fi = 0; var li = 2
        var mh: MorphBox? = null
        val fmt = chips(fmts.map { it.label }, 0) {
            fi = it; val on = fmts[it].password
            mh?.morph(true) { pw.visibility = if (on) View.VISIBLE else View.GONE; pwLabel.visibility = pw.visibility }
        }
        val lvl = chips(levels.map { it.first }, 2) { li = it }
        pw.visibility = if (fmts[0].password) View.VISIBLE else View.GONE; pwLabel.visibility = pw.visibility
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(name); addView(label("Format")); addView(fmt); addView(label("Compression")); addView(lvl); addView(label("Split into parts")); addView(spl); addView(pwLabel); addView(pw, LinearLayout.LayoutParams(-1, -2).apply { topMargin = 6.dp })
        }
        sheetDialog("Compress ${items.size} item${if (items.size == 1) "" else "s"}", null, box, listOf(
            Btn("Cancel", BK.TONAL) {},
            Btn("Compress", BK.MAIN, 1.4f) {
                val n = name.text.toString().trim()
                if (n.isEmpty() || n.contains('/')) { toast("Invalid name"); return@Btn }
                val f = fmts[fi]; val level = levels[li].second
                val pass = if (f.password) pw.text.toString().ifEmpty { null } else null
                val out = File(Fs.uniq(dir, n + f.ext))
                if (selectMode) endSelect()
                runJob("Compressing…", true) { task, prog -> Archive.compress(items, out, f, level, pass, prog, splits[si].second, task); Media.scanSet(out) }
            },
        ), onHost = { mh = it })
    }

    private fun paste() {
        val items = clip; val move = cut; val dir = cwd
        try { items.forEach { Fs.guard(it, dir, move) } } catch (e: Exception) { toast(e.message ?: "Error"); return }     // a folder into itself: refused before anything is touched
        runJob(if (move) "Moving…" else "Copying…") { task, _ ->
            items.forEach { task.check(); if (move) Fs.move(it, dir, task) else Fs.copy(it, dir, task) }
            clip = emptyList()
        }
    }

    private fun confirmDelete(items: List<String> = sel.toList()) {
        sheetDialog(if (items.size == 1) "Delete ${File(items[0]).name}?" else "Delete ${items.size} items?", "This can't be undone.", null, listOf(
            Btn("Cancel", BK.TONAL) {},
            Btn("Delete", BK.DANGER, 1.4f) { selectMode = false; sel.clear(); busy("Deleting…") { items.forEach { Fs.delete(it) } } },
        ))
    }

    private fun moreMenu() {
        val one = sel.singleOrNull()?.let { p -> all.firstOrNull { it.path == p } }
        val g1 = mutableListOf(
            SheetRow("Compress…", R.drawable.ic_compress) { compressDialog() },
            SheetRow("Add to archive…", R.drawable.ic_add) { addToArchive(sel.toList()) },
            SheetRow("Select all", R.drawable.ic_check) { sel.addAll(rows.mapNotNull { it.e?.path }); refresh() },
        )
        val g2 = mutableListOf<SheetRow>()
        if (one != null) {
            g2 += SheetRow("Rename", R.drawable.ic_edit) { ask("Rename", one.name) { n -> endSelect(); busy("Renaming…") { Fs.rename(one.path, n) } } }
            g2 += SheetRow("Properties", R.drawable.ic_info) { props(one) }
            if (!one.dir) g2 += SheetRow("Share", R.drawable.ic_share) { share(one) }
            if (Fs.root) g2 += SheetRow("Permissions (chmod)", R.drawable.ic_pin) { ask("Octal mode, e.g. 644", "644") { n -> endSelect(); busy("Applying…") { Fs.chmod(one.path, n) } } }
        }
        val g3 = mutableListOf<SheetRow>()
        val arcs = sel.mapNotNull { p -> all.firstOrNull { it.path == p } }.filter { Archive.isArchive(it.name) }
        if (arcs.isNotEmpty() && arcs.size == sel.size) {
            g3 += SheetRow("Extract here", R.drawable.ic_extract) { endSelect(); extractBatch(arcs.map { it to File(hereDir(it.path)) }) }
            g3 += SheetRow("Extract to folders", R.drawable.ic_add) { endSelect(); extractBatch(arcs.map { it to File(Fs.uniq(hereDir(it.path), Archive.baseName(it.name))) }) }
            if (one != null) {
                g3 += SheetRow("Open archive", R.drawable.ic_archive) { endSelect(); browseArchive(one) }
                g3 += SheetRow("Test archive", R.drawable.ic_check) { endSelect(); extractFlow(one, File(cacheDir, "test"), null, test = true) }
            }
        }
        choose("Actions", listOf(g1, g2, g3), if (sel.size > 1) "${sel.size} selected" else one?.name)
    }

    private fun props(e: Entry) = async({ if (e.dir) Fs.size(e.path) else e.size }) { sz ->
        val f = File(e.path)
        val lead = FileIcon(this).apply { if (e.dir) folder(folderColor(e.path), folderGlyph(e.path)) else file(e, night) }
        val access = if (e.perm.isNotEmpty()) e.perm else "${if (f.canRead()) "read " else ""}${if (f.canWrite()) "write" else ""}".trim()
        choose(e.name, listOf(
            listOf(SheetRow(e.path, R.drawable.ic_home, sub = "Path")),
            listOf(
                SheetRow("${size(sz)}  ($sz bytes)", R.drawable.ic_info, sub = "Size"),
                SheetRow(DateFormat.getDateTimeInstance().format(Date(e.mtime)), R.drawable.ic_clock, sub = "Modified"),
                SheetRow(access.ifEmpty { "—" }, R.drawable.ic_pin, sub = if (e.perm.isNotEmpty()) "Permissions" else "Access"),
            ),
        ), if (e.dir) "Folder" else "File", lead)
    }

    private fun newMenu() = choose("New", listOf(listOf(
        SheetRow("Folder", R.drawable.ic_add) { ask("Folder name", "") { n -> busy("Creating…") { Fs.mkdir(File(cwd, n).path) } } },
        SheetRow("File", R.drawable.ic_doc) { ask("File name", "") { n -> busy("Creating…") { Fs.touch(File(cwd, n).path) } } },
    )))

    /** Menus of the top buttons grow out of the button itself (container morph) and fold back into it. */
    private fun topMenu(anchor: View, icon: Int, m: List<MenuEntry>) =
        MorphMenu(this, rootView, { stage }, glassFill(), onSurface, errorC, (onSurface and 0x00FFFFFF) or (0x26 shl 24), medium)
            .also { morphMenu = it }.show(anchor, icon, m)

    private fun mainMenu() {
        val m = mutableListOf<MenuEntry>()
        if (cwd != "" && !virtual) m += MenuEntry("New folder", R.drawable.ic_add) { ask("Folder name", "") { n -> busy("Creating…") { Fs.mkdir(File(cwd, n).path) } } }
        if (cwd != "") m += MenuEntry("Refresh", R.drawable.ic_refresh) { load(cwd) }
        if (cwd != "") m += MenuEntry(if (grid) "List view" else "Icon view", if (grid) R.drawable.ic_list else R.drawable.ic_grid) { toggleGrid() }
        m += MenuEntry("Sort by…", R.drawable.ic_sort) { sortMenu(true) }
        m += MenuEntry("Hidden files", if (hidden) R.drawable.ic_check else 0) { toggleHidden() }
        m += MenuEntry("Size column", if (cols) R.drawable.ic_check else 0) { toggleCols() }
        m += MenuEntry("Root access", if (Fs.root) R.drawable.ic_check else 0) { toggleRoot() }
        if (cwd != "@settings") m += MenuEntry("Settings", R.drawable.ic_palette) { load("@settings") }
        topMenu(moreBtn, R.drawable.ic_more, m)
    }

    /** From the top "…" menu it folds out of that button again; from the Sort row on Browse it stays the bottom sheet. */
    private fun sortMenu(fromTop: Boolean = false) {
        if (!fromTop) {
            choose("Sort by", listOf(listOf(
                SheetRow("Name", R.drawable.ic_sort, check = sort == "name") { setSort("name") },
                SheetRow("Size", R.drawable.ic_info, check = sort == "size") { setSort("size") },
                SheetRow("Date", R.drawable.ic_clock, check = sort == "date") { setSort("date") },
            ))); return
        }
        topMenu(moreBtn, R.drawable.ic_more, listOf(
            MenuEntry("Name", if (sort == "name") R.drawable.ic_check else 0) { setSort("name") },
            MenuEntry("Size", if (sort == "size") R.drawable.ic_check else 0) { setSort("size") },
            MenuEntry("Date", if (sort == "date") R.drawable.ic_check else 0) { setSort("date") },
        ))
    }
    private fun setSort(s: String) { sort = s; prefs.edit().putString("sort", s).apply(); buildRows() }
    private fun toggleGrid() { grid = !grid; prefs.edit().putBoolean("grid", grid).apply(); buildRows() }
    private fun toggleCols() { cols = !cols; prefs.edit().putBoolean("cols", cols).apply(); buildRows() }
    private fun toggleHidden() { hidden = !hidden; prefs.edit().putBoolean("hidden", hidden).apply(); buildRows() }

    private fun toggleRoot() {
        if (Fs.root) { Fs.root = false; prefs.edit().putBoolean("root", false).apply(); buildRows(); return }
        toast("Waiting for root permission…")
        async({ Sh.hasRoot() }) { ok ->
            Fs.root = ok; prefs.edit().putBoolean("root", ok).apply()
            toast(if (ok) "Root granted" else "Root denied or not available"); buildRows()
        }
    }

    // ---- helpers ----
    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_LONG).show()

    /**
     * Every prompt of the app: the same floating sheet as the menus (title, optional message, optional body, pill buttons).
     * The height morphs when the body changes ([onHost] hands out the MorphBox for that). [focus] pops the keyboard and Done confirms.
     */
    private fun sheetDialog(
        title: String, message: String? = null, body: View? = null, buttons: List<Btn>,
        cancelable: Boolean = true, stack: Boolean = false, focus: EditText? = null, onHost: ((MorphBox) -> Unit)? = null
    ): android.app.Dialog {
        var dlg: android.app.Dialog? = null
        val headBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(16.dp, 8.dp, 16.dp, if (body == null) 8.dp else 12.dp)
            addView(TextView(this@MainActivity).apply { text = title; textSize = 17.5f; typeface = bold; setTextColor(onSurface) })
            if (message != null) addView(TextView(this@MainActivity).apply { text = message; textSize = 14.5f; typeface = medium; setTextColor(onSurfaceVar) }, LinearLayout.LayoutParams(-2, -2).apply { topMargin = 6.dp })
        }
        var main: View? = null
        val btnBox = LinearLayout(this).apply { orientation = if (stack) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL; setPadding(10.dp, 8.dp, 10.dp, 8.dp) }
        buttons.forEachIndexed { i, b ->
            val pill = TextView(this).apply {
                text = b.label; textSize = 16f; typeface = if (b.kind == BK.TONAL) medium else bold; gravity = Gravity.CENTER; clipToOutline = true
                setTextColor(when (b.kind) { BK.MAIN -> onPrimary; BK.DANGER -> Color.WHITE; else -> onSurface })
                background = GradientDrawable().apply { setColor(when (b.kind) { BK.MAIN -> primary; BK.DANGER -> errorC; else -> tonal }); cornerRadius = 26.dp.toFloat() }
                Feel.press(this, 0.96f)
                setOnClickListener { dlg?.dismiss(); b.act() }
            }
            if (b.kind != BK.TONAL) main = pill
            val lp = if (stack) LinearLayout.LayoutParams(-1, 52.dp).apply { if (i > 0) topMargin = 8.dp }
                else LinearLayout.LayoutParams(0, 52.dp, b.w).apply { if (i > 0) marginStart = 10.dp }
            btnBox.addView(pill, lp)
        }
        val bodyBox = body?.let { v -> FrameLayout(this).apply { setPadding(16.dp, 0, 16.dp, 4.dp); addView(v) } }
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        box.addView(headBox); if (bodyBox != null) box.addView(bodyBox); box.addView(btnBox)
        val host = MorphBox(this, box)
        onHost?.invoke(host)
        val d = sheet.custom(host)
        dlg = d
        if (!cancelable) { d.setCancelable(false); d.setCanceledOnTouchOutside(false); d.behavior.isHideable = false; d.behavior.isDraggable = false }
        if (focus != null) {
            d.window?.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
            focus.imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_DONE
            focus.setOnEditorActionListener { _, a, _ -> if (a == android.view.inputmethod.EditorInfo.IME_ACTION_DONE) { main?.performClick(); true } else false }
            focus.requestFocus()
            focus.postDelayed({ (getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager).showSoftInput(focus, 0) }, 250)
        }
        GlimSheet.enter(this, listOfNotNull<View>(headBox, bodyBox, btnBox))
        return d
    }

    /** The one action sheet: header (title, meta, optional file icon) + groups of rows. */
    private fun choose(t: String, groups: List<List<SheetRow>>, sub: String? = null, lead: View? = null) = sheet.show(t, sub, lead, groups)

    private fun ask(t: String, init: String, ok: (String) -> Unit) {
        val et = field(EditText(this).apply { setText(init); setSingleLine(); inputType = InputType.TYPE_CLASS_TEXT; setSelection(init.length) })
        sheetDialog(t, null, et, listOf(Btn("Cancel", BK.TONAL) {}, Btn("OK", BK.MAIN, 1.4f) {
            val s = et.text.toString().trim(); if (s.isNotEmpty() && !s.contains('/')) ok(s) else toast("Invalid name")
        }), focus = et)
    }

    private fun <T> async(job: () -> T, done: (T) -> Unit) = pool.execute {
        try { val r = job(); ui.post { done(r) } } catch (e: Exception) { ui.post { toast(e.message ?: "Error") } }
    }

    /** Like [busy], but the job reports percent, shown live in the capsule. */
    private fun busyP(msg: String, job: ((Int) -> Unit) -> Unit) = runJob(msg, true) { _, prog -> job(prog) }

    /** Runs [job] off the main thread while the floating capsule shows it, then reloads the folder. */
    private fun busy(msg: String, job: () -> Unit) = runJob(msg) { _, _ -> job() }

    /**
     * The one place every long operation goes through. Runs [work] on the worker pool under a foreground service (so the system doesn't
     * kill it), with a cancel flag and percent callback. The capsule opens with the first job and closes when the last one ends.
     * A password request ([NeedPassword]) is not an error: [onDone] gets it and asks.
     */
    private fun runJob(msg: String, determinate: Boolean = false, finishMsg: () -> String? = { "Done" }, reload: Boolean = true, onDone: (Throwable?) -> Unit = {}, work: (Task, (Int) -> Unit) -> Unit) {
        if (Build.VERSION.SDK_INT >= 33 && !prefs.getBoolean("notifAsked", false) && checkSelfPermission("android.permission.POST_NOTIFICATIONS") != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            prefs.edit().putBoolean("notifAsked", true).apply()
            requestPermissions(arrayOf("android.permission.POST_NOTIFICATIONS"), 71)       // only so the "working" notification (with Cancel) can show
        }
        val task = Task()
        Jobs.begin(applicationContext, task)
        if (++active == 1) island.show(msg, determinate) else island.update("$active tasks running…")
        pool.execute {
            var last = -1
            val err: Throwable? = try {
                work(task) { pct -> task.check(); if (pct != last) { last = pct; ui.post { if (active == 1) island.progress(pct) } } }
                null
            } catch (t: Throwable) { t }
            ui.post {
                Jobs.end(applicationContext, task); active--
                if (isDestroyed) return@post
                when {
                    err is Cancelled -> { if (active == 0) island.hideNow(); toast("Cancelled") }
                    err is NeedPassword -> if (active == 0) island.hideNow()
                    err != null -> { if (active == 0) island.hideNow(); toast(err.message ?: "Error") }
                    active == 0 -> { val m = finishMsg(); if (m != null) island.finish(m) else island.hideNow() }
                }
                if (active > 0) island.update(if (active == 1) "Working…" else "$active tasks running…")
                onDone(err)
                if (reload) { if (cwd != "") load(cwd) else buildRows() }
            }
        }
    }

    // ---- folder style, pins, context menu (iOS 26 Files) ----
    private val folderColors = intArrayOf(0xFF4BA3F7.toInt(), 0xFF34C759.toInt(), 0xFFFF9500.toInt(), 0xFFFF3B30.toInt(), 0xFFAF52DE.toInt(), 0xFFFF2D55.toInt(), 0xFF5AC8FA.toInt(), 0xFF8E8E93.toInt())
    private val folderGlyphs = listOf("", "⭐", "❤️", "📷", "🎵", "🎬", "📄", "🎮", "💼", "📦")
    private fun folderColor(p: String) = prefs.getInt("fc:$p", folderColors[0])
    private fun folderGlyph(p: String) = prefs.getString("fg:$p", "") ?: ""
    private fun pins(): List<String> = prefs.getStringSet("pins", emptySet())!!.toList().sorted()

    private fun togglePin(p: String) {
        val set = prefs.getStringSet("pins", emptySet())!!.toMutableSet()
        if (!set.remove(p)) set.add(p)
        prefs.edit().putStringSet("pins", set).apply(); buildRows()
    }

    private fun folderStyle(e: Entry) {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(18.dp, 10.dp, 18.dp, 20.dp) }
        fun cell(content: View, on: Boolean, w: Int = -2, h: Int = -2, tap: () -> Unit) = FrameLayout(this).apply {
            background = GradientDrawable().apply { cornerRadius = 14.dp.toFloat(); setColor(if (on) selectedBg else Color.TRANSPARENT) }
            addView(content, FrameLayout.LayoutParams(w, h, Gravity.CENTER)); setOnClickListener { tap() }; Feel.squish(this, 1.08f, 0.92f)
        }
        fun render() {
            box.removeAllViews()
            val col = folderColor(e.path); val gl = folderGlyph(e.path)
            box.addView(TextView(this).apply { text = "Folder style"; textSize = 13.5f; typeface = medium; setTextColor(onSurfaceVar); gravity = Gravity.CENTER })
            box.addView(FileIcon(this).apply { folder(col, gl) }, LinearLayout.LayoutParams(72.dp, 72.dp).apply { gravity = Gravity.CENTER_HORIZONTAL; topMargin = 10.dp; bottomMargin = 14.dp })
            val colorRow = LinearLayout(this)
            folderColors.forEach { c ->
                val dotV = View(this).apply { background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(c) } }
                colorRow.addView(cell(dotV, c == col, 28.dp, 28.dp) { prefs.edit().putInt("fc:${e.path}", c).apply(); render() }, LinearLayout.LayoutParams(0, 46.dp, 1f))
            }
            box.addView(colorRow)
            folderGlyphs.chunked(5).forEach { chunk ->
                val gRow = LinearLayout(this)
                chunk.forEach { g ->
                    val t = TextView(this).apply { text = if (g.isEmpty()) "None" else g; textSize = if (g.isEmpty()) 12f else 22f; setTextColor(onSurfaceVar); gravity = Gravity.CENTER }
                    gRow.addView(cell(t, g == gl) { prefs.edit().putString("fg:${e.path}", g).apply(); render() }, LinearLayout.LayoutParams(0, 50.dp, 1f))
                }
                box.addView(gRow)
            }
            box.addView(TextView(this).apply {
                text = "Reset"; textSize = 15f; typeface = medium; setTextColor(primary); gravity = Gravity.CENTER
                setOnClickListener { prefs.edit().remove("fc:${e.path}").remove("fg:${e.path}").apply(); render() }
            }, LinearLayout.LayoutParams(-1, 48.dp).apply { topMargin = 6.dp })
        }
        render()
        sheet.custom(box) { buildRows() }
    }

    /**
     * Focus for the context menu: everything behind goes soft and slightly dim, the pressed row lifts out of it sharp.
     * Returns the function that puts it all back. (The pressed row also never gets its ACTION_UP once the popup opens,
     * so its press-squish used to stay stuck: reset here.)
     */
    private fun focusOn(row: View?): () -> Unit {
        val host = rootView.parent as? FrameLayout ?: return {}
        val animate = Feel.animationsOn(this)
        row?.let { it.animate().cancel(); it.scaleX = 1f; it.scaleY = 1f; Feel.clearGlow(it) }
        val dim = View(this).apply { setBackgroundColor(Color.BLACK); alpha = 0f }
        host.addView(dim, FrameLayout.LayoutParams(-1, -1))
        var ghost: ImageView? = null
        if (row != null && row.width > 0 && row.height > 0) {
            val bmp = Bitmap.createBitmap(row.width, row.height, Bitmap.Config.ARGB_8888)
            row.draw(android.graphics.Canvas(bmp))
            val a = IntArray(2); val h = IntArray(2)
            row.getLocationInWindow(a); host.getLocationInWindow(h)
            ghost = ImageView(this).apply {
                setImageBitmap(bmp); scaleType = ImageView.ScaleType.FIT_XY
                background = GradientDrawable().apply { setColor(surface); cornerRadius = 18.dp.toFloat() }
                clipToOutline = true; elevation = 16.dp.toFloat()
                outlineProvider = object : android.view.ViewOutlineProvider() {
                    override fun getOutline(v: View, o: android.graphics.Outline) { o.setRoundRect(0, 0, v.width, v.height, 18.dp.toFloat()) }
                }
            }
            host.addView(ghost, FrameLayout.LayoutParams(row.width, row.height).apply { leftMargin = a[0] - h[0]; topMargin = a[1] - h[1] })
        }
        var lastBlur = -1f
        fun set(k: Float) {
            dim.alpha = 0.16f * k
            if (Build.VERSION.SDK_INT >= 31) {
                val r = (14.dp * k / 2f).toInt() * 2f          // 2 px steps: a full-screen blur used to be rebuilt every single frame
                if (r != lastBlur) {
                    lastBlur = r
                    rootView.setRenderEffect(if (r > 0.5f) android.graphics.RenderEffect.createBlurEffect(r, r, android.graphics.Shader.TileMode.CLAMP) else null)
                }
            }
            ghost?.let { it.scaleX = 1f + 0.03f * k; it.scaleY = 1f + 0.03f * k }
        }
        var va: ValueAnimator? = null
        fun run(from: Float, to: Float, ms: Long, end: () -> Unit) {
            va?.cancel()
            if (!animate) { set(to); end(); return }
            va = ValueAnimator.ofFloat(from, to).apply {
                duration = ms; interpolator = Feel.outEase
                addUpdateListener { set(it.animatedValue as Float) }
                addListener(object : android.animation.AnimatorListenerAdapter() { override fun onAnimationEnd(an: android.animation.Animator) { end() } })
                start()
            }
        }
        run(0f, 1f, 260) {}
        var undone = false
        return {
            if (!undone) {
                undone = true
                run(1f, 0f, 200) {
                    rootView.setRenderEffect(null)
                    host.removeView(dim); ghost?.let { host.removeView(it) }
                }
            }
        }
    }

    private fun entryMenu(e: Entry, row: View? = null) {
        val m = mutableListOf<MenuEntry>()
        m += MenuEntry("Select", R.drawable.ic_check) { selectMode = true; sel.add(e.path); refresh() }
        m += MenuEntry("Copy", R.drawable.ic_copy) { clip = listOf(e.path); cut = false; refresh() }
        m += MenuEntry("Move", R.drawable.ic_move) { clip = listOf(e.path); cut = true; refresh() }
        m += MenuEntry("Rename", R.drawable.ic_edit) { ask("Rename", e.name) { n -> busy("Renaming…") { Fs.rename(e.path, n) } } }
        m += MenuEntry("Compress…", R.drawable.ic_compress) { compressDialog(listOf(e.path)) }
        if (!e.dir && Archive.isArchive(e.name) && !e.name.endsWith(".apk")) m += MenuEntry("Extract…", R.drawable.ic_extract) { archiveMenu(e) }
        if (!e.dir && Viewer.supports(e.name)) m += MenuEntry("Open with…", R.drawable.ic_more) { view(e) }
        if (!e.dir) m += MenuEntry("Share", R.drawable.ic_share) { share(e) }
        if (e.dir) {
            m += MenuEntry("Folder style", R.drawable.ic_palette) { folderStyle(e) }
            m += MenuEntry(if (e.path in pins()) "Unpin" else "Pin to Favorites", R.drawable.ic_pin) { togglePin(e.path) }
        }
        m += MenuEntry("Properties", R.drawable.ic_info) { props(e) }
        m += MenuEntry("Delete", R.drawable.ic_delete, true) { confirmDelete(listOf(e.path)) }
        val unfocus = focusOn(row)
        val host = rootView.parent as? FrameLayout
        val rect = row?.let { v -> val a = IntArray(2); v.getLocationOnScreen(a); android.graphics.Rect(a[0], a[1], a[0] + v.width, a[1] + v.height) }
        GlassMenu(this, m, glassFill(), if (night) 0x1AFFFFFF else hair, onSurface, errorC, (onSurface and 0x00FFFFFF) or (0x26 shl 24), medium, host, { stage })
            .also { rowMenu = it }.show(list, lastX.toInt(), lastY.toInt(), unfocus, rect)
    }
}
