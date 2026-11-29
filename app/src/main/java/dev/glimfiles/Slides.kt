package dev.glimfiles

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.text.Layout
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.StaticLayout
import android.text.TextPaint
import android.text.style.AbsoluteSizeSpan
import android.text.style.AlignmentSpan
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import android.util.Xml
import android.view.View
import android.view.ViewOutlineProvider
import androidx.core.graphics.ColorUtils
import org.xmlpull.v1.XmlPullParser
import java.io.File
import java.util.zip.ZipFile
import kotlin.math.max
import kotlin.math.min

/** Tiny XML tree. Names and attribute names are stored WITHOUT their namespace prefix, so a file may use any prefix (or none). */
class XNode(val name: String, val attrs: Map<String, String>) {
    val kids = ArrayList<XNode>()
    var text = ""
    fun child(n: String): XNode? = kids.firstOrNull { it.name == n }
    fun all(n: String): List<XNode> = kids.filter { it.name == n }
    fun find(vararg path: String): XNode? { var c: XNode? = this; for (s in path) { c = c?.child(s) }; return c }
    fun at(n: String): String? = attrs[n]
    fun num(n: String): Float? = attrs[n]?.toFloatOrNull()
}

class Rel(val id: String, val type: String, val target: String)

/** Shared helpers for the OOXML readers (docx / pptx). */
object Ox {
    fun dom(z: ZipFile, entry: String): XNode? {
        val e = z.getEntry(entry) ?: return null
        return try {
            val p = Xml.newPullParser(); p.setInput(z.getInputStream(e), null)
            val root = XNode("#root", emptyMap())
            val stack = ArrayList<XNode>(); stack.add(root)
            var ev = p.eventType
            while (ev != XmlPullParser.END_DOCUMENT) {
                when (ev) {
                    XmlPullParser.START_TAG -> {
                        val m = HashMap<String, String>()
                        for (i in 0 until p.attributeCount) {
                            val raw = p.getAttributeName(i); val v = p.getAttributeValue(i)
                            m[raw] = v
                            val loc = raw.substringAfter(':')
                            if (!m.containsKey(loc)) m[loc] = v
                        }
                        val n = XNode(p.name.substringAfter(':'), m)
                        stack[stack.size - 1].kids.add(n); stack.add(n)
                    }
                    XmlPullParser.TEXT -> { val t = p.text; if (t != null) stack[stack.size - 1].text += t }
                    XmlPullParser.END_TAG -> if (stack.size > 1) stack.removeAt(stack.size - 1)
                }
                ev = p.next()
            }
            root.kids.firstOrNull()
        } catch (_: Throwable) { null }
    }

    fun resolve(dir: String, target: String): String {
        if (target.startsWith("/")) return target.substring(1)
        val parts = ArrayList<String>()
        if (dir.isNotEmpty()) parts.addAll(dir.split('/'))
        for (s in target.split('/')) {
            if (s == "" || s == ".") continue
            if (s == "..") { if (parts.isNotEmpty()) parts.removeAt(parts.size - 1) } else parts.add(s)
        }
        return parts.joinToString("/")
    }

    /** Relationships of a part ("" = the package itself). */
    fun rels(z: ZipFile, part: String): Map<String, Rel> {
        val dir = part.substringBeforeLast('/', ""); val file = part.substringAfterLast('/')
        val rp = (if (dir.isEmpty()) "" else "$dir/") + "_rels/$file.rels"
        val root = dom(z, rp) ?: return emptyMap()
        val out = LinkedHashMap<String, Rel>()
        for (r in root.kids) {
            val id = r.at("Id") ?: continue
            val target = r.at("Target") ?: continue
            out[id] = Rel(id, r.at("Type") ?: "", resolve(dir, target))
        }
        return out
    }

    fun hex(s: String?): Int? = try { if (s == null || s.length != 6) null else (0xFF000000.toInt() or s.toInt(16)) } catch (_: Exception) { null }

    fun theme(z: ZipFile, part: String): Map<String, Int> {
        val cs = dom(z, part)?.find("themeElements", "clrScheme") ?: return emptyMap()
        val out = HashMap<String, Int>()
        for (k in cs.kids) {
            val v = k.kids.firstOrNull() ?: continue
            val h = hex(if (v.name == "srgbClr") v.at("val") else v.at("lastClr"))
            if (h != null) out[k.name] = h
        }
        return out
    }

    /** Decodes an image inside the zip, shrunk so its longest side is at most [maxPx]. Null if Android can't decode it (e.g. EMF). */
    fun image(z: ZipFile, path: String, maxPx: Int): Bitmap? {
        val e = z.getEntry(path) ?: return null
        return try {
            val bytes = z.getInputStream(e).use { it.readBytes() }
            val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, o)
            var ss = 1
            while (max(o.outWidth, o.outHeight) / ss > maxPx) ss *= 2
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = ss })
        } catch (_: Throwable) { null }
    }
}

class Ctx(private val theme: Map<String, Int>) {
    /** [h] is a node whose first child is a colour element (solidFill, a gradient stop, ...). */
    fun color(h: XNode?): Int? {
        val c = h?.kids?.firstOrNull { it.name == "srgbClr" || it.name == "schemeClr" || it.name == "sysClr" || it.name == "prstClr" } ?: return null
        var col: Int = when (c.name) {
            "srgbClr" -> Ox.hex(c.at("val"))
            "sysClr" -> Ox.hex(c.at("lastClr")) ?: (if (c.at("val") == "window") Color.WHITE else Color.BLACK)
            "schemeClr" -> theme[when (val v = c.at("val")) { "tx1" -> "dk1"; "bg1" -> "lt1"; "tx2" -> "dk2"; "bg2" -> "lt2"; else -> v ?: "" }]
            else -> Color.BLACK
        } ?: return null
        var alpha = 255
        for (m in c.kids) {
            val v = (m.at("val")?.toFloatOrNull() ?: continue) / 100000f
            when (m.name) {
                "lumMod", "lumOff" -> {
                    val hsl = FloatArray(3); ColorUtils.colorToHSL(col, hsl)
                    hsl[2] = (if (m.name == "lumMod") hsl[2] * v else hsl[2] + v).coerceIn(0f, 1f)
                    col = ColorUtils.HSLToColor(hsl)
                }
                "tint" -> col = ColorUtils.blendARGB(Color.WHITE, col, v.coerceIn(0f, 1f))
                "shade" -> col = ColorUtils.blendARGB(Color.BLACK, col, v.coerceIn(0f, 1f))
                "alpha" -> alpha = (255 * v).toInt().coerceIn(0, 255)
            }
        }
        return if (alpha < 255) ColorUtils.setAlphaComponent(col, alpha) else col
    }
}

// ---------------- model (all geometry in EMU) ----------------

class SRun(val text: String, val sz: Float?, val bold: Boolean, val italic: Boolean, val color: Int?)
class SPara(val runs: List<SRun>, val algn: Int, val bullet: Boolean, val defSz: Float)
class SShape(
    val x: Float, val y: Float, val w: Float, val h: Float, val rot: Float,
    val fill: Int?, val line: Int?, val lineW: Float, val geom: Int,            // geom: 0 rect, 1 rounded, 2 ellipse, 3 straight line
    val paras: List<SPara>, val anchor: Int, val fit: Float,                     // anchor: 0 top, 1 centre, 2 bottom
    val pic: String?, val crop: FloatArray?, val inset: FloatArray,
)
class Slide(val w: Float, val h: Float, val bg: Int?, val shapes: List<SShape>, val text: String)
class Deck(val slides: List<Slide>, val images: Map<String, Bitmap>)

object Pptx {
    private class R4(val x: Float, val y: Float, val w: Float, val h: Float)
    private class Part(val ph: Map<String, R4>, val bg: Int?, val shapes: List<SShape>)
    private class Tx(val ox: Float, val oy: Float, val sx: Float, val sy: Float)
    private class Sizes(val title: Float, val body: Float, val other: Float)

    private fun norm(t: String?): String = when (t) { null, "" -> "body"; "ctrTitle" -> "title"; "subTitle" -> "body"; else -> t }

    private fun scan(tree: XNode?, out: MutableMap<String, R4>) {
        if (tree == null) return
        for (n in tree.kids) {
            if (n.name != "sp") continue
            val ph = n.find("nvSpPr", "nvPr", "ph")
            val off = n.find("spPr", "xfrm", "off"); val ext = n.find("spPr", "xfrm", "ext")
            if (ph == null || off == null || ext == null) continue
            val r = R4(off.num("x") ?: 0f, off.num("y") ?: 0f, ext.num("cx") ?: 0f, ext.num("cy") ?: 0f)
            val k1 = "t:" + norm(ph.at("type")); if (!out.containsKey(k1)) out[k1] = r
            val idx = ph.at("idx"); if (idx != null && !out.containsKey("i:$idx")) out["i:$idx"] = r
        }
    }

    private class B(
        val z: ZipFile, val ctx: Ctx, val images: MutableMap<String, Bitmap>, val rels: Map<String, Rel>,
        val sz: Sizes, val decor: Boolean, val maxImg: Int,
    ) {
        fun walk(tree: XNode?, t: Tx, out: MutableList<SShape>, lookup: ((XNode) -> R4?)?) {
            if (tree == null) return
            for (n in tree.kids) {
                when (n.name) {
                    "sp", "cxnSp" -> shape(n, t, out, lookup)
                    "pic" -> shape(n, t, out, lookup)
                    "grpSp" -> {
                        val xf = n.find("grpSpPr", "xfrm")
                        val off = xf?.child("off"); val ext = xf?.child("ext"); val co = xf?.child("chOff"); val ce = xf?.child("chExt")
                        val ex = ext?.num("cx") ?: 0f; val ey = ext?.num("cy") ?: 0f
                        val cx = ce?.num("cx") ?: 0f; val cy = ce?.num("cy") ?: 0f
                        val gx = if (cx != 0f && ex != 0f) ex / cx else 1f
                        val gy = if (cy != 0f && ey != 0f) ey / cy else 1f
                        val ox = (off?.num("x") ?: 0f) - (co?.num("x") ?: 0f) * gx
                        val oy = (off?.num("y") ?: 0f) - (co?.num("y") ?: 0f) * gy
                        walk(n, Tx(t.ox + t.sx * ox, t.oy + t.sy * oy, t.sx * gx, t.sy * gy), out, lookup)
                    }
                    "graphicFrame" -> table(n, t, out)
                    "AlternateContent" -> walk(n.child("Choice") ?: n.child("Fallback"), t, out, lookup)
                }
            }
        }

        fun paras(tb: XNode?, baseSz: Float, bodyLike: Boolean): List<SPara> {
            val out = ArrayList<SPara>()
            if (tb == null) return out
            for (p in tb.all("p")) {
                val pPr = p.child("pPr")
                val algn = when (pPr?.at("algn")) { "ctr" -> 1; "r" -> 2; else -> 0 }
                val bullet = pPr?.child("buNone") == null && (pPr?.child("buChar") != null || pPr?.child("buAutoNum") != null || bodyLike)
                val runs = ArrayList<SRun>()
                for (r in p.kids) {
                    if (r.name == "r" || r.name == "fld") {
                        val tx = r.child("t")?.text ?: ""
                        if (tx.isNotEmpty()) {
                            val rp = r.child("rPr")
                            runs += SRun(tx, rp?.num("sz")?.div(100f), rp?.at("b") == "1" || rp?.at("b") == "true", rp?.at("i") == "1" || rp?.at("i") == "true", ctx.color(rp?.child("solidFill")))
                        }
                    } else if (r.name == "br") runs += SRun("\n", null, false, false, null)
                }
                out += SPara(runs, algn, bullet, p.child("endParaRPr")?.num("sz")?.div(100f) ?: baseSz)
            }
            return out
        }

        fun shape(n: XNode, t: Tx, out: MutableList<SShape>, lookup: ((XNode) -> R4?)?) {
            val ph = n.find("nvSpPr", "nvPr", "ph") ?: n.find("nvPicPr", "nvPr", "ph")
            if (decor && ph != null) return                                    // layout / master placeholders are prompts, not content
            val spPr = n.child("spPr")
            val xf = spPr?.child("xfrm")
            val off = xf?.child("off"); val ext = xf?.child("ext")
            val x: Float; val y: Float; val w: Float; val h: Float
            if (off != null && ext != null) {
                x = t.ox + (off.num("x") ?: 0f) * t.sx; y = t.oy + (off.num("y") ?: 0f) * t.sy
                w = (ext.num("cx") ?: 0f) * t.sx; h = (ext.num("cy") ?: 0f) * t.sy
            } else {
                val r = if (ph != null) lookup?.invoke(ph) else null
                if (r == null) return
                x = r.x; y = r.y; w = r.w; h = r.h
            }
            if (w <= 0f && h <= 0f) return
            val rot = (xf?.num("rot") ?: 0f) / 60000f

            val sf = spPr?.child("solidFill")
            val gf = spPr?.find("gradFill", "gsLst", "gs")
            val fill = if (sf != null) ctx.color(sf) else if (gf != null) ctx.color(gf) else null
            val ln = spPr?.child("ln")
            val line = ctx.color(ln?.child("solidFill"))
            val prst = spPr?.find("prstGeom")?.at("prst")
            val geom = when {
                prst == "ellipse" -> 2
                prst == "roundRect" -> 1
                prst == "line" || prst == "straightConnector1" -> 3
                else -> 0
            }

            var pic: String? = null
            val blip = n.find("blipFill", "blip") ?: spPr?.find("blipFill", "blip")
            val emb = blip?.at("embed")
            val tgt = if (emb != null) rels[emb]?.target else null
            if (tgt != null) {
                if (!images.containsKey(tgt) && images.size < 80) Ox.image(z, tgt, maxImg)?.let { images[tgt] = it }
                if (images.containsKey(tgt)) pic = tgt
            }
            val sr = n.find("blipFill", "srcRect") ?: spPr?.find("blipFill", "srcRect")
            val crop = if (pic != null && sr != null) floatArrayOf((sr.num("l") ?: 0f) / 100000f, (sr.num("t") ?: 0f) / 100000f, (sr.num("r") ?: 0f) / 100000f, (sr.num("b") ?: 0f) / 100000f) else null

            val tb = n.child("txBody")
            val bodyPr = tb?.child("bodyPr")
            val phType = if (ph != null) norm(ph.at("type")) else ""
            val base = when {
                ph == null -> sz.other
                phType == "title" -> sz.title
                phType == "body" -> sz.body
                else -> sz.other
            }
            val bodyLike = ph != null && phType == "body" && ph.at("type") != "subTitle"
            val ps = paras(tb, base, bodyLike)
            val hasText = ps.any { p -> p.runs.any { it.text.isNotBlank() } }
            if (!hasText && fill == null && line == null && pic == null) return

            val fs = (bodyPr?.child("normAutofit")?.num("fontScale") ?: 100000f) / 100000f
            val anchor = when (bodyPr?.at("anchor")) { "ctr" -> 1; "b" -> 2; else -> 0 }
            val inset = floatArrayOf((bodyPr?.num("lIns") ?: 91440f) * t.sx, (bodyPr?.num("tIns") ?: 45720f) * t.sy, (bodyPr?.num("rIns") ?: 91440f) * t.sx, (bodyPr?.num("bIns") ?: 45720f) * t.sy)
            out += SShape(x, y, w, h, rot, fill, line, (ln?.num("w") ?: 12700f) * t.sx, geom, if (hasText) ps else emptyList(), anchor, fs, pic, crop, inset)
        }

        fun table(n: XNode, t: Tx, out: MutableList<SShape>) {
            val tbl = n.find("graphic", "graphicData", "tbl") ?: return
            val off = n.child("xfrm")?.child("off")
            val x0 = t.ox + (off?.num("x") ?: 0f) * t.sx
            var y = t.oy + (off?.num("y") ?: 0f) * t.sy
            val cols = tbl.child("tblGrid")?.all("gridCol")?.map { (it.num("w") ?: 0f) * t.sx } ?: return
            for (tr in tbl.all("tr")) {
                val rh = (tr.num("h") ?: 370840f) * t.sy
                var x = x0; var ci = 0
                for (tc in tr.all("tc")) {
                    val span = (tc.num("gridSpan") ?: 1f).toInt().coerceAtLeast(1)
                    var w = 0f
                    for (k in 0 until span) w += cols.getOrElse(ci + k) { 0f }
                    val fill = ctx.color(tc.child("tcPr")?.child("solidFill"))
                    val ps = paras(tc.child("txBody"), sz.other, false)
                    if (tc.at("hMerge") != "1" && tc.at("vMerge") != "1") {
                        out += SShape(x, y, w, rh, 0f, fill, 0x66808080, 9525f * t.sx, 0, ps, 1, 1f, null, null, floatArrayOf(60000f * t.sx, 30000f * t.sy, 60000f * t.sx, 30000f * t.sy))
                    }
                    x += w; ci += span
                }
                y += rh
            }
        }
    }

    fun load(f: File, maxImg: Int = 900): Deck = ZipFile(f).use { z ->
        val pres = Ox.dom(z, "ppt/presentation.xml")
        val sz = pres?.child("sldSz")
        val sw = sz?.num("cx") ?: 9144000f; val sh = sz?.num("cy") ?: 5143500f
        val prels = Ox.rels(z, "ppt/presentation.xml")
        var paths: List<String> = pres?.child("sldIdLst")?.all("sldId")?.mapNotNull { n ->
            val rid = n.attrs.entries.firstOrNull { it.key.endsWith(":id") }?.value
            if (rid != null) prels[rid]?.target else null
        } ?: emptyList()
        if (paths.isEmpty()) {
            val re = Regex("""ppt/slides/slide(\d+)\.xml""")
            paths = z.entries().toList().map { it.name }.mapNotNull { nm -> re.matchEntire(nm)?.let { it.groupValues[1].toInt() to nm } }.sortedBy { it.first }.map { it.second }
        }
        val ctx = Ctx(Ox.theme(z, prels.values.firstOrNull { it.type.endsWith("/theme") }?.target ?: "ppt/theme/theme1.xml"))
        val mroot = prels.values.firstOrNull { it.type.endsWith("/slideMaster") }?.target?.let { Ox.dom(z, it) }
        val sizes = Sizes(
            mroot?.find("txStyles", "titleStyle", "lvl1pPr", "defRPr")?.num("sz")?.div(100f) ?: 40f,
            mroot?.find("txStyles", "bodyStyle", "lvl1pPr", "defRPr")?.num("sz")?.div(100f) ?: 24f,
            18f,
        )
        val images = HashMap<String, Bitmap>()
        val cache = HashMap<String, Part>()

        fun part(path: String): Part {
            cache[path]?.let { return it }
            val root = Ox.dom(z, path)
            val tree = root?.find("cSld", "spTree")
            val phs = HashMap<String, R4>(); scan(tree, phs)
            val decor = ArrayList<SShape>()
            B(z, ctx, images, Ox.rels(z, path), sizes, true, maxImg).walk(tree, Tx(0f, 0f, 1f, 1f), decor, null)
            val bgN = root?.find("cSld", "bg")
            val bg = ctx.color(bgN?.find("bgPr", "solidFill")) ?: ctx.color(bgN?.child("bgRef"))
            return Part(phs, bg, decor).also { cache[path] = it }
        }

        val slides = ArrayList<Slide>()
        for (sp in paths) {
            val root = Ox.dom(z, sp) ?: continue
            val srels = Ox.rels(z, sp)
            val layoutPath = srels.values.firstOrNull { it.type.endsWith("/slideLayout") }?.target
            val layout = layoutPath?.let { part(it) }
            val masterPath = layoutPath?.let { lp -> Ox.rels(z, lp).values.firstOrNull { it.type.endsWith("/slideMaster") }?.target }
            val master = masterPath?.let { part(it) }
            val lookup = { ph: XNode ->
                val t = norm(ph.at("type")); val i = ph.at("idx")
                (if (i != null) layout?.ph?.get("i:$i") else null) ?: layout?.ph?.get("t:$t") ?: master?.ph?.get("t:$t")
            }
            val tree = root.find("cSld", "spTree")
            val own = ArrayList<SShape>()
            B(z, ctx, images, srels, sizes, false, maxImg).walk(tree, Tx(0f, 0f, 1f, 1f), own, lookup)
            val bgN = root.find("cSld", "bg")
            val bg = ctx.color(bgN?.find("bgPr", "solidFill")) ?: ctx.color(bgN?.child("bgRef")) ?: layout?.bg ?: master?.bg
            val all = ArrayList<SShape>()
            master?.let { all.addAll(it.shapes) }; layout?.let { all.addAll(it.shapes) }; all.addAll(own)
            val text = own.joinToString("\n") { s -> s.paras.joinToString("\n") { p -> p.runs.joinToString("") { it.text } } }.trim()
            slides += Slide(sw, sh, bg, all, text)
        }
        Deck(slides, images)
    }
}

/** One slide, drawn from the parsed shapes: backgrounds, pictures, fills, outlines and text (shrunk to fit its box). */
class SlideView(ctx: Context, private val s: Slide, private val imgs: Map<String, Bitmap>) : View(ctx) {
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val tp = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 16f; typeface = Typeface.DEFAULT }
    private val dst = RectF()

    init {
        outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(v: View, o: Outline) { o.setRoundRect(0, 0, v.width, v.height, 14.dp.toFloat()) }
        }
        clipToOutline = true
    }

    override fun onMeasure(ws: Int, hs: Int) {
        val w = MeasureSpec.getSize(ws)
        setMeasuredDimension(w, (w * s.h / s.w).toInt().coerceAtLeast(1))
    }

    override fun onDraw(c: Canvas) {
        val k = width / s.w
        val bg = s.bg ?: Color.WHITE
        c.drawColor(bg)
        for (sh in s.shapes) {
            val l = sh.x * k; val t = sh.y * k; val r = l + sh.w * k; val b = t + sh.h * k
            val save = c.save()
            if (sh.rot != 0f) c.rotate(sh.rot, (l + r) / 2f, (t + b) / 2f)
            dst.set(l, t, r, b)
            val bmp = sh.pic?.let { imgs[it] }
            if (bmp != null) {
                val cr = sh.crop
                var src: Rect? = null
                if (cr != null) {
                    val q = Rect((bmp.width * cr[0]).toInt(), (bmp.height * cr[1]).toInt(), (bmp.width * (1f - cr[2])).toInt(), (bmp.height * (1f - cr[3])).toInt())
                    if (q.width() > 0 && q.height() > 0) src = q
                }
                p.style = Paint.Style.FILL; p.color = Color.WHITE; p.isFilterBitmap = true
                c.drawBitmap(bmp, src, dst, p)
            } else if (sh.geom == 3) {
                val lc = sh.line
                if (lc != null) { p.style = Paint.Style.STROKE; p.color = lc; p.strokeWidth = max(1f, sh.lineW * k); c.drawLine(l, t, r, b, p) }
            } else {
                val rr = min(sh.w, sh.h) * k * 0.17f
                val fc = sh.fill
                if (fc != null) { p.style = Paint.Style.FILL; p.color = fc; shapePath(c, sh.geom, rr) }
                val lc = sh.line
                if (lc != null) { p.style = Paint.Style.STROKE; p.color = lc; p.strokeWidth = max(1f, sh.lineW * k); shapePath(c, sh.geom, rr) }
            }
            if (sh.paras.isNotEmpty()) text(c, sh, k, sh.fill ?: bg)
            c.restoreToCount(save)
        }
    }

    private fun shapePath(c: Canvas, geom: Int, rr: Float) {
        when (geom) { 2 -> c.drawOval(dst, p); 1 -> c.drawRoundRect(dst, rr, rr, p); else -> c.drawRect(dst, p) }
    }

    private fun layoutFor(sh: SShape, k: Float, scale: Float, auto: Int, tw: Int): StaticLayout {
        val sb = SpannableStringBuilder()
        val last = sh.paras.size - 1
        sh.paras.forEachIndexed { i, pa ->
            val st = sb.length
            val defPx = (pa.defSz * 12700f * k * scale).toInt().coerceAtLeast(1)
            if (pa.bullet && pa.runs.isNotEmpty()) {
                sb.append("•  ")
                sb.setSpan(AbsoluteSizeSpan(defPx, false), st, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                sb.setSpan(ForegroundColorSpan(auto), st, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
            for (r in pa.runs) {
                val a = sb.length; sb.append(r.text); val e = sb.length
                if (e > a) {
                    val px = ((r.sz ?: pa.defSz) * 12700f * k * scale).toInt().coerceAtLeast(1)
                    sb.setSpan(AbsoluteSizeSpan(px, false), a, e, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    sb.setSpan(ForegroundColorSpan(r.color ?: auto), a, e, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    if (r.bold) sb.setSpan(StyleSpan(Typeface.BOLD), a, e, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    if (r.italic) sb.setSpan(StyleSpan(Typeface.ITALIC), a, e, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
            }
            if (i < last) {
                val a = sb.length; sb.append('\n')
                if (pa.runs.isEmpty()) sb.setSpan(AbsoluteSizeSpan(defPx, false), a, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
            if (sb.length > st) {
                val al = when (pa.algn) { 1 -> Layout.Alignment.ALIGN_CENTER; 2 -> Layout.Alignment.ALIGN_OPPOSITE; else -> Layout.Alignment.ALIGN_NORMAL }
                sb.setSpan(AlignmentSpan.Standard(al), st, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
        }
        return StaticLayout.Builder.obtain(sb, 0, sb.length, tp, tw).setIncludePad(false).build()
    }

    private fun text(c: Canvas, sh: SShape, k: Float, back: Int) {
        val inL = sh.inset[0] * k; val inT = sh.inset[1] * k; val inR = sh.inset[2] * k; val inB = sh.inset[3] * k
        val tw = (sh.w * k - inL - inR).toInt()
        val th = sh.h * k - inT - inB
        if (tw < 4) return
        val auto = if (ColorUtils.calculateLuminance(back or 0xFF000000.toInt()) < 0.5) Color.WHITE else Color.BLACK
        var scale = sh.fit
        var lay = layoutFor(sh, k, scale, auto, tw)
        var tries = 0
        while (th > 0f && lay.height > th + 2f && tries < 4) { scale *= 0.88f; tries++; lay = layoutFor(sh, k, scale, auto, tw) }
        val free = th - lay.height
        val dy = if (free <= 0f) 0f else when (sh.anchor) { 1 -> free / 2f; 2 -> free; else -> 0f }
        c.save()
        c.translate(dst.left + inL, dst.top + inT + dy)
        lay.draw(c)
        c.restore()
    }
}
