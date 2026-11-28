package dev.glimfiles

import android.content.Intent
import android.content.SharedPreferences
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.*
import android.provider.Settings
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.webkit.MimeTypeMap
import android.widget.*
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.FileProvider
import androidx.core.content.res.ResourcesCompat
import androidx.core.graphics.ColorUtils
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.color.MaterialColors
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.R as MR
import java.io.File
import java.text.DateFormat
import java.util.Date
import java.util.concurrent.Executors

class MainActivity : AppCompatActivity() {
    private val ex = Executors.newSingleThreadExecutor()
    private val ui = Handler(Looper.getMainLooper())
    private lateinit var prefs: SharedPreferences

    private var cwd = ""
    private var all = listOf<Entry>()
    private var shown = listOf<Entry>()
    private val sel = linkedSetOf<String>()
    private var clip = listOf<String>()
    private var cut = false
    private var query = ""
    private var hidden = false
    private var sort = "name"

    private lateinit var titleTv: TextView
    private lateinit var sub: TextView
    private lateinit var crumbs: LinearLayout
    private lateinit var crumbScroll: HorizontalScrollView
    private lateinit var search: EditText
    private lateinit var list: RecyclerView
    private lateinit var bar: GlassBar
    private lateinit var barRow: LinearLayout
    private val adapter = Adapter()

    // ---- design tokens (same roles as Glimkey's SettingsUi) ----
    private val night get() = resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
    private fun col(attr: Int, fb: Int) = MaterialColors.getColor(this, attr, fb)
    private val pageBg get() = if (night) ColorUtils.blendARGB(col(MR.attr.colorSurface, 0xFF141218.toInt()), Color.BLACK, 0.45f) else col(MR.attr.colorSurfaceContainer, 0xFFF2F2F7.toInt())
    private val surface get() = if (night) col(MR.attr.colorSurfaceContainerHigh, 0xFF2B2B2B.toInt()) else col(MR.attr.colorSurfaceContainerLowest, Color.WHITE)
    private val onSurface get() = col(MR.attr.colorOnSurface, Color.WHITE)
    private val onSurfaceVar get() = col(MR.attr.colorOnSurfaceVariant, Color.GRAY)
    private val selected get() = col(MR.attr.colorSecondaryContainer, 0xFFD0E4FF.toInt())
    private val primary get() = col(MR.attr.colorPrimary, 0xFF3B82F6.toInt())
    private val medium: Typeface get() = ResourcesCompat.getFont(this, R.font.gsr_medium) ?: Typeface.DEFAULT_BOLD
    private val bold: Typeface get() = ResourcesCompat.getFont(this, R.font.gsr_bold) ?: Typeface.DEFAULT_BOLD
    private fun round(c: Int, r: Int) = GradientDrawable().apply { setColor(c); cornerRadius = r.dp.toFloat() }

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        prefs = getSharedPreferences("glimfiles", MODE_PRIVATE)
        Fs.root = prefs.getBoolean("root", false)
        hidden = prefs.getBoolean("hidden", false)
        sort = prefs.getString("sort", "name") ?: "name"
        window.statusBarColor = pageBg; window.navigationBarColor = Color.TRANSPARENT
        build()
        cwd = prefs.getString("cwd", null)?.takeIf { File(it).isDirectory } ?: Environment.getExternalStorageDirectory().path
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                when {
                    sel.isNotEmpty() -> { sel.clear(); refresh() }
                    query.isNotEmpty() || search.visibility == View.VISIBLE -> { search.setText(""); search.visibility = View.GONE }
                    cwd != "/" -> load(File(cwd).parent ?: "/")
                    else -> finish()
                }
            }
        })
    }

    override fun onResume() { super.onResume(); if (hasAccess()) load(cwd) else askAccess() }

    // ---- permission ----
    private fun hasAccess() = if (Build.VERSION.SDK_INT >= 30) Environment.isExternalStorageManager()
        else checkSelfPermission(android.Manifest.permission.READ_EXTERNAL_STORAGE) == android.content.pm.PackageManager.PERMISSION_GRANTED
    private var asked = false
    private fun askAccess() {
        if (asked) return; asked = true
        MaterialAlertDialogBuilder(this).setTitle("Allow file access").setMessage("Glimfiles needs access to all files to browse and manage your storage.")
            .setCancelable(false).setPositiveButton("Allow") { _, _ ->
                asked = false
                if (Build.VERSION.SDK_INT >= 30) startActivity(Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:$packageName")))
                else requestPermissions(arrayOf(android.Manifest.permission.READ_EXTERNAL_STORAGE, android.Manifest.permission.WRITE_EXTERNAL_STORAGE), 1)
            }.setNegativeButton("Not now") { _, _ -> asked = false }.show()
    }
    override fun onRequestPermissionsResult(r: Int, p: Array<out String>, g: IntArray) { super.onRequestPermissionsResult(r, p, g); load(cwd) }

    // ---- layout ----
    private fun build() {
        val root = FrameLayout(this).apply { setBackgroundColor(pageBg) }
        val page = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        titleTv = TextView(this).apply { textSize = 32f; typeface = bold; setTextColor(onSurface); setPadding(20.dp, 16.dp, 20.dp, 0); maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.MIDDLE }
        sub = TextView(this).apply { textSize = 13.5f; setTextColor(onSurfaceVar); setPadding(20.dp, 2.dp, 20.dp, 6.dp) }
        crumbs = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(14.dp, 0, 14.dp, 8.dp) }
        crumbScroll = HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(crumbs) }
        search = EditText(this).apply {
            hint = "Search in this folder"; textSize = 16f; setSingleLine(); visibility = View.GONE
            background = round(surface, 26); setPadding(20.dp, 0, 20.dp, 0); setTextColor(onSurface); setHintTextColor(onSurfaceVar)
            addTextChangedListener(object : TextWatcher {
                override fun afterTextChanged(s: Editable?) { query = s?.toString().orEmpty(); applyFilter() }
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            })
        }
        list = RecyclerView(this).apply { layoutManager = LinearLayoutManager(context); adapter = this@MainActivity.adapter; clipToPadding = false; setPadding(0, 4.dp, 0, 120.dp); itemAnimator = null }
        page.addView(titleTv); page.addView(sub); page.addView(crumbScroll)
        page.addView(search, LinearLayout.LayoutParams(-1, 50.dp).apply { setMargins(16.dp, 0, 16.dp, 8.dp) })
        page.addView(list, LinearLayout.LayoutParams(-1, 0, 1f))
        root.addView(page, FrameLayout.LayoutParams(-1, -1))
        bar = GlassBar(this, { list }, ColorUtils.setAlphaComponent(surface, if (night) 0x8C else 0xE8))
        barRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        bar.addView(barRow, FrameLayout.LayoutParams(-1, -1))
        root.addView(bar, FrameLayout.LayoutParams(-1, 60.dp, Gravity.BOTTOM).apply { setMargins(20.dp, 0, 20.dp, 22.dp) })
        setContentView(root)
        root.setOnApplyWindowInsetsListener { v, i -> v.setPadding(0, i.systemWindowInsetTop.coerceAtLeast(0), 0, 0); (bar.layoutParams as FrameLayout.LayoutParams).bottomMargin = 12.dp + i.systemWindowInsetBottom; i }
        refreshBar()
    }

    private fun btn(label: String, danger: Boolean = false, act: () -> Unit) = TextView(this).apply {
        text = label; textSize = 14f; typeface = medium; gravity = Gravity.CENTER
        setTextColor(if (danger) col(MR.attr.colorError, Color.RED) else onSurface)
        layoutParams = LinearLayout.LayoutParams(0, -1, 1f); setOnClickListener { act() }
    }

    private fun refreshBar() {
        barRow.removeAllViews()
        when {
            sel.isNotEmpty() -> listOf(
                btn("Copy") { clip = sel.toList(); cut = false; sel.clear(); refresh() },
                btn("Cut") { clip = sel.toList(); cut = true; sel.clear(); refresh() },
                btn("Delete", true) { confirmDelete() },
                btn("Zip") { zipDialog() },
                btn("More") { moreMenu() },
            )
            clip.isNotEmpty() -> listOf(
                btn("Paste ${clip.size}") { paste() },
                btn("Cancel") { clip = emptyList(); refresh() },
            )
            else -> listOf(
                btn("Places") { places() },
                btn("Search") { search.visibility = View.VISIBLE; search.requestFocus() },
                btn("New") { newMenu() },
                btn("Menu") { mainMenu() },
            )
        }.forEach { barRow.addView(it) }
        bar.pulse()
    }

    // ---- data ----
    private fun load(path: String) {
        ex.execute {
            try {
                val l = Fs.list(path)
                ui.post { cwd = path; prefs.edit().putString("cwd", path).apply(); all = l; sel.clear(); applyFilter(); crumbsFor(path) }
            } catch (e: Exception) { ui.post { toast(e.message ?: "Error") } }
        }
    }

    private fun applyFilter() {
        shown = all.filter { (hidden || !it.name.startsWith(".")) && (query.isEmpty() || it.name.contains(query, true)) }
            .sortedWith(Comparator { a, b ->
                if (a.dir != b.dir) (if (a.dir) -1 else 1) else when (sort) {
                    "size" -> b.size.compareTo(a.size); "date" -> b.mtime.compareTo(a.mtime); else -> a.name.compareTo(b.name, true)
                }
            })
        refresh()
    }

    private fun refresh() {
        titleTv.text = if (sel.isNotEmpty()) "${sel.size} selected" else File(cwd).name.ifEmpty { "/" }
        sub.text = "${shown.size} items" + if (Fs.root) "  ·  Root" else ""
        adapter.notifyDataSetChanged(); refreshBar()
    }

    private fun crumbsFor(path: String) {
        crumbs.removeAllViews()
        var acc = ""
        val parts = listOf("/") + path.split("/").filter { it.isNotEmpty() }
        parts.forEachIndexed { i, p ->
            acc = if (i == 0) "/" else File(acc, p).path
            val target = acc
            crumbs.addView(TextView(this).apply {
                text = p; textSize = 13.5f; typeface = medium; setPadding(12.dp, 6.dp, 12.dp, 6.dp)
                setTextColor(if (i == parts.lastIndex) onSurface else onSurfaceVar)
                background = round(if (i == parts.lastIndex) surface else Color.TRANSPARENT, 16)
                setOnClickListener { load(target) }
            })
        }
        crumbScroll.post { crumbScroll.fullScroll(View.FOCUS_RIGHT) }
    }

    // ---- list ----
    private inner class VH(val row: LinearLayout, val icon: FileIcon, val name: TextView, val meta: TextView) : RecyclerView.ViewHolder(row)
    private inner class Adapter : RecyclerView.Adapter<VH>() {
        override fun getItemCount() = shown.size
        override fun onCreateViewHolder(p: ViewGroup, t: Int): VH {
            val row = LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(14.dp, 10.dp, 16.dp, 10.dp)
                layoutParams = RecyclerView.LayoutParams(-1, -2).apply { setMargins(16.dp, 3.dp, 16.dp, 3.dp) }
            }
            val icon = FileIcon(this@MainActivity)
            val box = LinearLayout(this@MainActivity).apply { orientation = LinearLayout.VERTICAL }
            val name = TextView(this@MainActivity).apply { textSize = 16f; typeface = medium; setTextColor(onSurface); maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.MIDDLE }
            val meta = TextView(this@MainActivity).apply { textSize = 12.5f; setTextColor(onSurfaceVar); maxLines = 1 }
            box.addView(name); box.addView(meta)
            row.addView(icon, LinearLayout.LayoutParams(42.dp, 42.dp))
            row.addView(box, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = 14.dp })
            return VH(row, icon, name, meta)
        }
        override fun onBindViewHolder(h: VH, i: Int) {
            val e = shown[i]
            h.icon.bind(e); h.name.text = e.name
            h.meta.text = (if (e.dir) "Folder" else size(e.size)) + "  ·  " + DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(e.mtime)) + if (e.perm.isNotEmpty()) "  ·  ${e.perm}" else ""
            h.row.background = round(if (e.path in sel) selected else surface, 20)
            h.row.setOnClickListener { if (sel.isNotEmpty()) toggle(e) else open(e) }
            h.row.setOnLongClickListener { toggle(e); true }
        }
    }
    private fun toggle(e: Entry) { if (!sel.remove(e.path)) sel.add(e.path); refresh() }
    private fun size(b: Long): String {
        if (b < 1024) return "$b B"
        val u = arrayOf("KB", "MB", "GB", "TB"); var v = b / 1024.0; var i = 0
        while (v >= 1024 && i < 3) { v /= 1024; i++ }
        return String.format("%.1f %s", v, u[i])
    }

    // ---- actions ----
    private fun open(e: Entry) {
        if (e.dir) { load(e.path); return }
        if (Archive.isArchive(e.name) && !e.name.endsWith(".apk")) {
            choose(e.name, listOf("Extract here" to { extract(e, File(cwd)) }, "Extract to \"${File(e.name).nameWithoutExtension}/\"" to { extract(e, File(cwd, File(e.name).nameWithoutExtension)) }, "Open with…" to { view(e) }))
        } else view(e)
    }

    private fun view(e: Entry) = async({ Fs.readable(e.path, cacheDir) }) { f ->
        val mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(f.extension.lowercase()) ?: "*/*"
        val uri = FileProvider.getUriForFile(this, "$packageName.fp", f)
        try { startActivity(Intent.createChooser(Intent(Intent.ACTION_VIEW).setDataAndType(uri, mime).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), e.name)) }
        catch (_: Exception) { toast("No app can open this file") }
    }

    private fun extract(e: Entry, dest: File) = busy("Extracting…") { Archive.extract(Fs.readable(e.path, cacheDir), dest) }

    private fun paste() {
        val items = clip; val move = cut
        busy(if (move) "Moving…" else "Copying…") { items.forEach { if (move) Fs.move(it, cwd) else Fs.copy(it, cwd) }; clip = emptyList() }
    }

    private fun confirmDelete() {
        val items = sel.toList()
        MaterialAlertDialogBuilder(this).setTitle("Delete ${items.size} item(s)?").setMessage("This can't be undone.")
            .setPositiveButton("Delete") { _, _ -> busy("Deleting…") { items.forEach { Fs.delete(it) } } }.setNegativeButton("Cancel", null).show()
    }

    private fun zipDialog() {
        val items = sel.toList()
        choose("Compress", listOf("Zip" to { ask("Zip name", File(items[0]).nameWithoutExtension) { n -> busy("Compressing…") { Archive.zip(items, File(Fs.uniq(cwd, "$n.zip"))) } } },
            "7z" to { ask("7z name", File(items[0]).nameWithoutExtension) { n -> busy("Compressing…") { Archive.sevenZ(items, File(Fs.uniq(cwd, "$n.7z"))) } } }))
    }

    private fun moreMenu() {
        val one = sel.singleOrNull()?.let { p -> all.firstOrNull { it.path == p } }
        val m = mutableListOf("Select all" to { sel.addAll(shown.map { it.path }); refresh() })
        if (one != null) {
            m += "Rename" to { ask("Rename", one.name) { n -> busy("Renaming…") { Fs.rename(one.path, n) } } }
            m += "Properties" to { props(one) }
            if (Fs.root) m += "Permissions (chmod)" to { ask("Octal mode, e.g. 644", "644") { n -> busy("Applying…") { Fs.chmod(one.path, n) } } }
            if (!one.dir && Archive.isArchive(one.name)) m += "Extract here" to { extract(one, File(cwd)) }
        }
        choose("More", m)
    }

    private fun props(e: Entry) = async({ if (e.dir) Fs.size(e.path) else e.size }) { sz ->
        val f = File(e.path)
        MaterialAlertDialogBuilder(this).setTitle(e.name).setMessage(
            "Path: ${e.path}\nSize: ${size(sz)} ($sz bytes)\nModified: ${DateFormat.getDateTimeInstance().format(Date(e.mtime))}\n" +
                (if (e.perm.isNotEmpty()) "Permissions: ${e.perm}\n" else "Access: ${if (f.canRead()) "read " else ""}${if (f.canWrite()) "write" else ""}\n")
        ).setPositiveButton("OK", null).show()
    }

    private fun newMenu() = choose("New", listOf(
        "Folder" to { ask("Folder name", "") { n -> busy("Creating…") { Fs.mkdir(File(cwd, n).path) } } },
        "File" to { ask("File name", "") { n -> busy("Creating…") { Fs.touch(File(cwd, n).path) } } },
    ))

    private fun mainMenu() = choose("Glimfiles", listOf(
        "Sort: " + sort to { choose("Sort by", listOf("Name" to { setSort("name") }, "Size" to { setSort("size") }, "Date" to { setSort("date") })) },
        (if (hidden) "Hide" else "Show") + " hidden files" to { hidden = !hidden; prefs.edit().putBoolean("hidden", hidden).apply(); applyFilter() },
        "Root access: " + (if (Fs.root) "on" else "off") to { toggleRoot() },
        "Select all" to { sel.addAll(shown.map { it.path }); refresh() },
        "Refresh" to { load(cwd) },
    ))
    private fun setSort(s: String) { sort = s; prefs.edit().putString("sort", s).apply(); applyFilter() }

    private fun toggleRoot() {
        if (Fs.root) { Fs.root = false; prefs.edit().putBoolean("root", false).apply(); refresh(); return }
        async({ Sh.hasRoot() }) { ok ->
            Fs.root = ok; prefs.edit().putBoolean("root", ok).apply()
            toast(if (ok) "Root granted" else "Root denied or not available"); refresh()
        }
    }

    private fun places() {
        val p = mutableListOf<Pair<String, () -> Unit>>()
        val int = Environment.getExternalStorageDirectory().path
        p += "Internal storage" to { load(int) }
        p += "Downloads" to { load("$int/Download") }
        p += "DCIM" to { load("$int/DCIM") }
        getExternalFilesDirs(null).drop(1).filterNotNull().forEach { d -> val r = d.path.substringBefore("/Android"); p += "SD card (${File(r).name})" to { load(r) } }
        p += "/ (root)" to { load("/") }
        p += "/data" to { load("/data") }
        p += "/system" to { load("/system") }
        choose("Go to", p)
    }

    // ---- helpers ----
    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_LONG).show()

    private fun choose(t: String, items: List<Pair<String, () -> Unit>>) =
        MaterialAlertDialogBuilder(this).setTitle(t).setItems(items.map { it.first }.toTypedArray()) { _, i -> items[i].second() }.show()

    private fun ask(t: String, init: String, ok: (String) -> Unit) {
        val et = EditText(this).apply { setText(init); setSingleLine(); inputType = InputType.TYPE_CLASS_TEXT; setSelection(init.length) }
        val box = FrameLayout(this).apply { setPadding(24.dp, 8.dp, 24.dp, 0); addView(et) }
        MaterialAlertDialogBuilder(this).setTitle(t).setView(box).setPositiveButton("OK") { _, _ ->
            val s = et.text.toString().trim(); if (s.isNotEmpty() && !s.contains('/')) ok(s) else toast("Invalid name")
        }.setNegativeButton("Cancel", null).show()
    }

    private fun <T> async(job: () -> T, done: (T) -> Unit) = ex.execute {
        try { val r = job(); ui.post { done(r) } } catch (e: Exception) { ui.post { toast(e.message ?: "Error") } }
    }

    /** Runs [job] off the main thread behind a small progress dialog, then reloads the folder. */
    private fun busy(msg: String, job: () -> Unit) {
        val dlg: AlertDialog = MaterialAlertDialogBuilder(this).setMessage(msg).setCancelable(false)
            .setView(ProgressBar(this).apply { isIndeterminate = true; setPadding(0, 16.dp, 0, 8.dp) }).show()
        ex.execute {
            val err = try { job(); null } catch (e: Exception) { e.message ?: "Error" }
            ui.post { dlg.dismiss(); err?.let { toast(it) }; load(cwd) }
        }
    }
}
