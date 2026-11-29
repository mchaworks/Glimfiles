package dev.glimfiles

import com.github.junrar.Junrar
import net.lingala.zip4j.ZipFile
import net.lingala.zip4j.exception.ZipException
import net.lingala.zip4j.model.ZipParameters
import net.lingala.zip4j.model.enums.AesKeyStrength
import net.lingala.zip4j.model.enums.CompressionLevel
import net.lingala.zip4j.model.enums.CompressionMethod
import net.lingala.zip4j.model.enums.EncryptionMethod
import org.apache.commons.compress.archivers.ArchiveEntry
import org.apache.commons.compress.archivers.ar.ArArchiveInputStream
import org.apache.commons.compress.archivers.arj.ArjArchiveInputStream
import org.apache.commons.compress.archivers.cpio.CpioArchiveInputStream
import org.apache.commons.compress.archivers.sevenz.SevenZFile
import org.apache.commons.compress.archivers.sevenz.SevenZMethod
import org.apache.commons.compress.archivers.sevenz.SevenZMethodConfiguration
import org.apache.commons.compress.archivers.sevenz.SevenZOutputFile
import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream
import org.apache.commons.compress.compressors.CompressorStreamFactory
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorOutputStream
import org.apache.commons.compress.compressors.gzip.GzipCompressorOutputStream
import org.apache.commons.compress.compressors.gzip.GzipParameters
import org.apache.commons.compress.compressors.xz.XZCompressorOutputStream
import org.apache.commons.compress.utils.CountingInputStream
import org.apache.commons.compress.utils.MultiReadOnlySeekableByteChannel
import java.io.*
import java.util.zip.DataFormatException
import java.util.zip.Inflater
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** The archive needs a password ([wrong] = the one given did not work). */
class NeedPassword(val wrong: Boolean = false) : IOException(if (wrong) "Wrong password" else "Password required")

class AEntry(val name: String, val size: Long, val dir: Boolean)

/** What to do when an extracted file already exists. */
enum class Policy { REPLACE, RENAME, SKIP, CANCEL }

/**
 * Per-extraction options and record. [ask] is asked once, on the first clash, and its answer is used for the rest of the run.
 * [exists] lets a caller that stages files elsewhere (root install) check the real destination instead.
 * [created] = new files and folders (what to undo on failure); [written] = every file written (for the media scan).
 */
class Opts(val task: Task? = null, val ask: ((File) -> Policy)? = null, val exists: (File) -> Boolean = { it.exists() }) {
    val created = ArrayList<File>()
    val written = ArrayList<File>()
    var chosen: Policy? = null
}

enum class Format(val label: String, val ext: String, val password: Boolean = false) {
    ZIP("Zip", ".zip", true), SEVENZ("7z", ".7z"), TAR("Tar", ".tar"), TARGZ("Tar.gz", ".tar.gz"), TARBZ2("Tar.bz2", ".tar.bz2"), TARXZ("Tar.xz", ".tar.xz")
}

/**
 * ZArchiver-style archive handling.
 * Open / list / extract (all, selected, or one entry) / test:
 *   zip, jar, apk, xapk, apks, apkm, aab, war, cbz (also AES-encrypted zip), 7z (also password), rar (RAR4, also password),
 *   tar (+ .gz .bz2 .xz .lz4 .zst .lzma .Z), cpio, ar / deb, arj, iso / img (ISO 9660, Joliet, Rock Ridge), cab (stored + MSZIP),
 *   single gz / bz2 / xz / lz4 / zst / lzma / Z files.
 * Multi-part: x.7z.001, x.zip.001, x.tar.gz.001 (any .NNN set), x.z01 + x.zip, x.part1.rar, x.rar + x.r00.
 * Create: zip (deflate, store, AES-256 password), 7z (LZMA2), tar, tar.gz, tar.bz2, tar.xz, each with a compression level and an optional split size (.001, .002 ...).
 * Edit: add files to / delete files from a zip.
 */
object Archive {
    /** Scratch folder for joined multi-part archives (MainActivity sets it to cacheDir). */
    @Volatile var tmp: File = File(System.getProperty("java.io.tmpdir") ?: ".")

    private val zipExts = listOf("zip", "jar", "apk", "xapk", "apks", "apkm", "aab", "war", "cbz")
    private val otherExts = listOf("7z", "rar", "tar", "arj", "cpio", "deb", "ar", "iso", "img", "cab")
    private val singleExts = listOf("gz", "bz2", "xz", "lz4", "zst", "zstd", "lzma", "z", "tgz", "tbz2", "tbz", "txz", "tzst", "tlz", "taz")
    private val tarComp = listOf(".tar.gz", ".tgz", ".tar.bz2", ".tbz2", ".tbz", ".tar.xz", ".txz", ".tar.lz4", ".tar.zst", ".tar.zstd", ".tzst", ".tar.lzma", ".tlz", ".tar.z", ".taz")

    // multi-part naming
    private val numRe = Regex("(?i)^(.+)\\.(\\d{3})$")             // x.7z.001
    private val zNNRe = Regex("(?i)^(.+)\\.z(\\d{2})$")            // x.z01  (+ x.zip)
    private val rNNRe = Regex("(?i)^(.+)\\.r(\\d{2})$")            // x.r00  (+ x.rar)
    private val partRe = Regex("(?i)^(.+)\\.part0*(\\d+)\\.rar$")  // x.part1.rar

    /** "x.7z.001" -> "x.7z", "x.z01" -> "x.zip", "x.r00" -> "x.rar" */
    private fun logical(name: String): String {
        numRe.matchEntire(name)?.let { return it.groupValues[1] }
        zNNRe.matchEntire(name)?.let { return it.groupValues[1] + ".zip" }
        rNNRe.matchEntire(name)?.let { return it.groupValues[1] + ".rar" }
        return name
    }

    fun isArchive(name: String): Boolean {
        val l = logical(name).lowercase()
        return (zipExts + otherExts + singleExts).any { l.endsWith(".$it") } || tarComp.any { l.endsWith(it) }
    }

    /** Only zip-like archives can be changed in place (add / delete files). */
    fun canEdit(name: String) = kind(name) == K.ZIP

    private enum class K { ZIP, SEVENZ, RAR, TAR, CPIO, AR, ARJ, ISO, CAB, SINGLE }

    private fun kind(n: String): K {
        val l = logical(n).lowercase()
        return when {
            l.endsWith(".tar") || tarComp.any { l.endsWith(it) } -> K.TAR
            zipExts.any { l.endsWith(".$it") } -> K.ZIP
            l.endsWith(".7z") -> K.SEVENZ
            l.endsWith(".rar") -> K.RAR
            l.endsWith(".arj") -> K.ARJ
            l.endsWith(".cpio") -> K.CPIO
            l.endsWith(".deb") || l.endsWith(".ar") -> K.AR
            l.endsWith(".iso") || l.endsWith(".img") -> K.ISO
            l.endsWith(".cab") -> K.CAB
            else -> K.SINGLE
        }
    }

    /** All the .NNN files of a set, in order. */
    private fun parts(f: File): List<File> {
        val base = numRe.matchEntire(f.name)?.groupValues?.get(1) ?: return listOf(f)
        val dir = f.parentFile ?: return listOf(f)
        val re = Regex("(?i)^" + Regex.escape(base) + "\\.\\d{3}$")
        return (dir.listFiles() ?: emptyArray()).filter { re.matches(it.name) }.sortedBy { it.name }.ifEmpty { listOf(f) }
    }

    /** Tapping the 2nd part, x.z01 or x.r00 opens the set through its first / main file. */
    private fun canonical(f: File): File {
        val dir = f.parentFile ?: return f
        zNNRe.matchEntire(f.name)?.let { m -> File(dir, m.groupValues[1] + ".zip").let { if (it.exists()) return it } }
        rNNRe.matchEntire(f.name)?.let { m -> File(dir, m.groupValues[1] + ".rar").let { if (it.exists()) return it } }
        partRe.matchEntire(f.name)?.let { m ->
            if ((m.groupValues[2].toIntOrNull() ?: 1) != 1) {
                val first = (dir.listFiles() ?: emptyArray()).firstOrNull { x ->
                    val y = partRe.matchEntire(x.name)
                    y != null && y.groupValues[1] == m.groupValues[1] && y.groupValues[2].toIntOrNull() == 1
                }
                if (first != null) return first
            }
        }
        numRe.matchEntire(f.name)?.let { m -> if (m.groupValues[2] != "001") File(dir, m.groupValues[1] + ".001").let { if (it.exists()) return it } }
        return f
    }

    /** Resolves multi-part sets; .NNN sets of non-7z archives are joined into a temp file first (7z reads its parts directly). */
    private fun <T> prepared(src: File, fn: (File, K) -> T): T {
        val canon = canonical(src)
        val k = kind(canon.name)
        if (numRe.matchEntire(canon.name) != null && k != K.SEVENZ) {
            val ps = parts(canon)
            if (ps.size > 1) {
                tmp.mkdirs()
                val joined = File(tmp, "open_join_" + logical(canon.name))
                FileOutputStream(joined).use { o ->
                    val b = buffer.get()!!
                    for (p in ps) FileInputStream(p).use { i -> while (true) { val n = i.read(b); if (n < 0) break; o.write(b, 0, n) } }
                }
                try { return fn(joined, k) } finally { joined.delete() }
            }
        }
        return fn(canon, k)
    }

    /** Name for the output of a single compressed file: "x.gz" -> "x". */
    private fun outName(f: File): String = logical(f.name).removePrefix("open_join_").let { n -> n.substringBeforeLast('.', n) }

    /** "photos.tar.gz" -> "photos" */
    fun baseName(name: String): String {
        val l = name.lowercase()
        val cut = (tarComp + listOf(".tar")).firstOrNull { l.endsWith(it) }
        return if (cut != null) name.dropLast(cut.length) else name.substringBeforeLast('.', name)
    }

    private fun safe(dest: File, name: String): File {
        val f = File(dest, name)
        val base = dest.canonicalPath
        if (f.canonicalPath != base && !f.canonicalPath.startsWith(base + File.separator)) throw IOException("Blocked unsafe path: $name")
        return f
    }

    private fun wanted(name: String, only: Set<String>?): Boolean {
        if (only == null) return true
        val n = name.replace('\\', '/')
        return only.any { o -> val b = o.replace('\\', '/').trimEnd('/'); n == o || n.trimEnd('/') == b || n.startsWith("$b/") }
    }

    /** One 64 KB buffer per thread, reused for every entry: archives with thousands of files no longer allocate (and GC) a buffer each. */
    private val buffer: ThreadLocal<ByteArray> = ThreadLocal.withInitial { ByteArray(65536) }

    private fun mapPw(e: IOException, pw: String?): IOException {
        if (e is NeedPassword) return e
        val m = (e.message ?: "").lowercase()
        return when {
            m.contains("password") || m.contains("encrypted") -> NeedPassword(pw != null)
            pw != null && (m.contains("crc") || m.contains("checksum") || m.contains("data error") || m.contains("lzma") || m.contains("corrupt")) -> NeedPassword(true)
            else -> e
        }
    }

    private class Src(f: File) {
        val len = f.length().coerceAtLeast(1)
        val counter = CountingInputStream(BufferedInputStream(FileInputStream(f)))
        fun pct() = (counter.bytesRead * 100 / len).toInt().coerceIn(0, 100)
    }

    private fun compAlg(l: String): String? = when {
        l.endsWith(".gz") || l.endsWith(".tgz") -> CompressorStreamFactory.GZIP
        l.endsWith(".bz2") || l.endsWith(".tbz2") || l.endsWith(".tbz") -> CompressorStreamFactory.BZIP2
        l.endsWith(".xz") || l.endsWith(".txz") -> CompressorStreamFactory.XZ
        l.endsWith(".lz4") -> CompressorStreamFactory.LZ4_FRAMED
        l.endsWith(".zst") || l.endsWith(".zstd") || l.endsWith(".tzst") -> CompressorStreamFactory.ZSTANDARD
        l.endsWith(".lzma") || l.endsWith(".tlz") -> CompressorStreamFactory.LZMA
        l.endsWith(".z") || l.endsWith(".taz") -> CompressorStreamFactory.Z
        else -> null
    }

    /** Stream of the (de)compressed tar / single file. */
    private fun openStream(name: String, s: Src): InputStream {
        val alg = compAlg(name.lowercase())
        return if (alg == null) s.counter else BufferedInputStream(CompressorStreamFactory().createCompressorInputStream(alg, BufferedInputStream(s.counter)))
    }

    /** One face for tar / cpio / ar / arj readers. */
    private class Rd(val next: () -> ArchiveEntry?, val read: (ByteArray) -> Int, val can: (ArchiveEntry) -> Boolean, val close: () -> Unit)

    private fun reader(k: K, ins: InputStream): Rd = when (k) {
        K.CPIO -> CpioArchiveInputStream(ins).let { s -> Rd({ s.nextEntry }, { b -> s.read(b) }, { e -> s.canReadEntryData(e) }, { s.close() }) }
        K.AR -> ArArchiveInputStream(ins).let { s -> Rd({ s.nextEntry }, { b -> s.read(b) }, { e -> s.canReadEntryData(e) }, { s.close() }) }
        K.ARJ -> ArjArchiveInputStream(ins).let { s -> Rd({ s.nextEntry }, { b -> s.read(b) }, { e -> s.canReadEntryData(e) }, { s.close() }) }
        else -> TarArchiveInputStream(ins).let { s -> Rd({ s.nextEntry }, { b -> s.read(b) }, { e -> s.canReadEntryData(e) }, { s.close() }) }
    }

    private fun open7z(f: File, pw: String?): SevenZFile {
        val ps = if (numRe.matchEntire(f.name) != null) parts(f) else emptyList()
        if (ps.size > 1) {
            val ch = MultiReadOnlySeekableByteChannel.forFiles(*ps.toTypedArray())
            return if (pw != null) SevenZFile(ch, pw.toCharArray()) else SevenZFile(ch)
        }
        return if (pw != null) SevenZFile(f, pw.toCharArray()) else SevenZFile(f)
    }

    // ------------------------------------------------------------------ list
    fun list(src: File, pw: String? = null): List<AEntry> = prepared(src) { f, k ->
        when (k) {
            K.ZIP -> try {
                ZipFile(f, pw?.toCharArray()).use { z -> z.fileHeaders.map { AEntry(it.fileName, it.uncompressedSize, it.isDirectory) } }
            } catch (e: ZipException) { throw if (e.type == ZipException.Type.WRONG_PASSWORD) NeedPassword(true) else e }
            K.SEVENZ -> try {
                open7z(f, pw).use { z -> z.entries.map { AEntry(it.name, it.size, it.isDirectory) } }
            } catch (e: IOException) { throw mapPw(e, pw) }
            K.RAR -> try {
                com.github.junrar.Archive(f, pw).use { a -> a.fileHeaders.map { AEntry(it.fileName.replace('\\', '/'), it.fullUnpackSize, it.isDirectory) } }
            } catch (e: Exception) { throw rarErr(e, pw) }
            K.TAR, K.CPIO, K.AR, K.ARJ -> {
                val s = Src(f); val r = ArrayList<AEntry>()
                val rd = reader(k, openStream(f.name, s))
                try { while (true) { val e = rd.next() ?: break; r += AEntry(e.name, e.size, e.isDirectory) } } finally { rd.close() }
                r
            }
            K.ISO -> IsoImage(f).nodes().map { AEntry(it.path, it.size, it.dir) }
            K.CAB -> CabFile(f).files.map { AEntry(it.name, it.size, false) }
            K.SINGLE -> listOf(AEntry(outName(f), -1, false))
        }
    }

    private fun rarErr(e: Exception, pw: String?): IOException {
        if (e is NeedPassword) return e
        if (cancelled(e)) return Cancelled()
        val m = (e.message ?: "").lowercase(); val c = e.javaClass.simpleName.lowercase()
        return when {
            c.contains("v5") -> IOException("RAR5 archives are not supported (RAR4 only)")
            m.contains("password") || m.contains("encrypted") -> NeedPassword(pw != null)
            e is IOException -> e
            else -> IOException(e.message ?: "RAR error")
        }
    }

    // --------------------------------------------------------------- extract
    private fun cancelled(e: Throwable) = generateSequence(e) { it.cause }.any { it is Cancelled }

    /** Makes [d] and records every folder that did not exist yet, so a failed or cancelled run can take them away again. */
    private fun mk(o: Opts, d: File?) {
        if (d == null || d.isDirectory) return
        val todo = ArrayList<File>()
        var x: File? = d
        while (x != null && !x.exists()) { todo += x; x = x.parentFile }
        d.mkdirs()
        for (t in todo.asReversed()) if (t.isDirectory) o.created += t
    }

    /** Where [name] goes under [dest]; null = skip it. Asks once (and remembers the answer) when something is already there. */
    private fun target(o: Opts, dest: File, name: String): File? {
        val f = safe(dest, name)
        if (!o.exists(f)) return f
        val p = o.chosen ?: (o.ask?.invoke(f) ?: Policy.REPLACE).also { o.chosen = it }
        return when (p) {
            Policy.REPLACE -> f
            Policy.SKIP -> null
            Policy.RENAME -> {
                val ext = f.extension.let { if (it.isEmpty()) "" else ".$it" }
                var i = 1
                while (o.exists(File(f.parentFile, "${f.nameWithoutExtension} ($i)$ext"))) i++
                File(f.parentFile, "${f.nameWithoutExtension} ($i)$ext")
            }
            Policy.CANCEL -> throw Cancelled()
        }
    }

    /**
     * Writes one file. A file that replaces an existing one is written next to it first and swapped in at the end, so a failure
     * (wrong password, cancel, full disk) never destroys the original; a new file that fails half way is deleted.
     */
    private fun sink(o: Opts, out: File, time: Long, fill: (OutputStream) -> Unit) {
        mk(o, out.parentFile)
        val existed = out.exists()
        val tmp = if (existed) File(out.parentFile, ".glim_" + out.name + ".part") else out
        try { FileOutputStream(tmp).use { fill(it) } } catch (t: Throwable) { tmp.delete(); throw t }
        if (existed && !tmp.renameTo(out)) {
            out.delete()
            if (!tmp.renameTo(out)) { tmp.delete(); throw IOException("Can't replace ${out.name}") }
        }
        if (time > 0) out.setLastModified(time)
        if (!existed) o.created += out
        o.written += out
    }

    private fun write(o: Opts, out: File, time: Long, input: (ByteArray) -> Int) = sink(o, out, time) { s ->
        val b = buffer.get()!!
        while (true) { o.task?.check(); val n = input(b); if (n < 0) break; s.write(b, 0, n) }
    }

    private fun drain(o: Opts, input: (ByteArray) -> Int) { val b = buffer.get()!!; while (true) { o.task?.check(); if (input(b) < 0) break } }

    /** Byte-accurate progress: counts uncompressed bytes against the total of what is being extracted. Held at 99 until the end. */
    private class Meter(val total: Long, val cb: (Int) -> Unit) {
        var done = 0L; var last = -1
        fun add(n: Int) { done += n; tick() }
        fun skip(n: Long) { done += n; tick() }
        fun tick() { val p = (done * 100 / total.coerceAtLeast(1)).toInt().coerceIn(0, 99); if (p != last) { last = p; cb(p) } }
    }

    private class MeterOut(val o: OutputStream, val m: Meter, val t: Task?) : OutputStream() {
        override fun write(b: Int) { o.write(b); m.add(1) }
        override fun write(b: ByteArray, off: Int, len: Int) { t?.check(); o.write(b, off, len); m.add(len) }
    }

    /** DOS date+time as one 32-bit value (zip). */
    private fun dosMillis(t: Long): Long = try {
        java.util.GregorianCalendar().apply {
            clear()
            set(1980 + ((t shr 25) and 127).toInt(), (((t shr 21) and 15).toInt() - 1).coerceIn(0, 11), ((t shr 16) and 31).toInt().coerceAtLeast(1),
                ((t shr 11) and 31).toInt(), ((t shr 5) and 63).toInt(), ((t and 31).toInt()) * 2)
        }.timeInMillis
    } catch (_: Exception) { 0L }

    /** [only] = entry names (a folder name takes everything under it). [test] reads everything and writes nothing. [o] carries cancel, the overwrite question and the record of what was written. */
    fun extract(src: File, dest: File, pw: String? = null, only: Set<String>? = null, test: Boolean = false, o: Opts = Opts(), progress: (Int) -> Unit = {}) {
        prepared(src) { f, k ->
            when (k) {
                K.ZIP -> extractZip(f, dest, pw, only, test, o, progress)
                K.SEVENZ -> extract7z(f, dest, pw, only, test, o, progress)
                K.RAR -> extractRar(f, dest, pw, only, test, o, progress)
                K.ISO -> extractIso(f, dest, only, test, o, progress)
                K.CAB -> extractCab(f, dest, only, test, o, progress)
                K.TAR, K.CPIO, K.AR, K.ARJ -> {
                    if (!test) mk(o, dest)
                    val s = Src(f)
                    var last = -1
                    val tick = { val p = s.pct().coerceAtMost(99); if (p != last) { last = p; progress(p) } }
                    val rd = reader(k, openStream(f.name, s))
                    try {
                        while (true) {
                            val e = rd.next() ?: break
                            o.task?.check()
                            if (!rd.can(e)) { if (k == K.ARJ) throw IOException("Unsupported ARJ compression method"); continue }
                            if (!wanted(e.name, only)) continue
                            val te = e as? TarArchiveEntry
                            val time = e.lastModifiedDate?.time ?: 0L
                            when {
                                e.isDirectory -> if (!test) mk(o, safe(dest, e.name))
                                test -> drain(o) { rd.read(it).also { tick() } }
                                te != null && te.isSymbolicLink -> symlink(o, dest, te)
                                te != null && te.isLink -> {
                                    val from = safe(dest, te.linkName)
                                    val out = target(o, dest, e.name)
                                    if (out != null && from.isFile) FileInputStream(from).use { i -> write(o, out, time) { b -> i.read(b) } }
                                }
                                else -> { val out = target(o, dest, e.name); if (out != null) write(o, out, time) { b -> rd.read(b).also { tick() } } }
                            }
                            tick()
                        }
                    } finally { rd.close() }
                }
                K.SINGLE -> {
                    val s = Src(f)
                    var last = -1
                    val nm = outName(f)
                    openStream(f.name, s).use { i ->
                        val tick = { val p = s.pct().coerceAtMost(99); if (p != last) { last = p; progress(p) } }
                        if (test) drain(o) { i.read(it).also { tick() } }
                        else {
                            mk(o, dest)
                            val out = target(o, dest, nm)
                            if (out != null) write(o, out, src.lastModified()) { b -> i.read(b).also { tick() } }
                        }
                    }
                }
            }
            Unit
        }
        progress(100)
    }

    /** Tar symlinks are re-created as symlinks. Storage that can't hold them (the shared SD card) simply skips them instead of leaving an empty file. */
    private fun symlink(o: Opts, dest: File, e: TarArchiveEntry) {
        try {
            val out = safe(dest, e.name)
            if (o.exists(out)) return
            mk(o, out.parentFile)
            java.nio.file.Files.createSymbolicLink(out.toPath(), java.nio.file.Paths.get(e.linkName))
            o.created += out
        } catch (_: Exception) { }
    }

    private fun extractZip(src: File, dest: File, pw: String?, only: Set<String>?, test: Boolean, o: Opts, progress: (Int) -> Unit) {
        try {
            ZipFile(src, pw?.toCharArray()).use { z ->
                if (z.isEncrypted && pw == null) throw NeedPassword(false)
                val hs = z.fileHeaders.filter { wanted(it.fileName, only) }
                val m = Meter(hs.sumOf { if (it.isDirectory) 0L else it.uncompressedSize }, progress)
                if (!test) mk(o, dest)
                for (h in hs) {
                    o.task?.check()
                    if (h.isDirectory) { if (!test) mk(o, safe(dest, h.fileName)); continue }
                    if (test) { z.getInputStream(h).use { ins -> drain(o) { ins.read(it).also { n -> if (n > 0) m.add(n) } } }; continue }
                    val out = target(o, dest, h.fileName)
                    if (out == null) { m.skip(h.uncompressedSize); continue }
                    z.getInputStream(h).use { ins -> write(o, out, dosMillis(h.lastModifiedTime)) { b -> ins.read(b).also { n -> if (n > 0) m.add(n) } } }
                }
            }
        } catch (e: ZipException) {
            if (cancelled(e)) throw Cancelled()
            throw if (e.type == ZipException.Type.WRONG_PASSWORD || (pw != null && (e.message ?: "").lowercase().contains("crc"))) NeedPassword(true) else e
        }
    }

    private fun extract7z(src: File, dest: File, pw: String?, only: Set<String>?, test: Boolean, o: Opts, progress: (Int) -> Unit) {
        try {
            open7z(src, pw).use { z ->
                val m = Meter(z.entries.filter { wanted(it.name, only) && !it.isDirectory }.sumOf { it.size }, progress)
                if (!test) mk(o, dest)
                while (true) {
                    val e = z.nextEntry ?: break
                    o.task?.check()
                    if (!wanted(e.name, only)) continue
                    if (e.isDirectory) { if (!test) mk(o, safe(dest, e.name)); continue }
                    if (test) { drain(o) { z.read(it).also { n -> if (n > 0) m.add(n) } }; continue }
                    val out = target(o, dest, e.name)
                    if (out == null) { m.skip(e.size); continue }
                    write(o, out, if (e.hasLastModifiedDate) e.lastModifiedDate.time else 0L) { b -> z.read(b).also { n -> if (n > 0) m.add(n) } }
                }
            }
        } catch (e: IOException) { throw mapPw(e, pw) }
        catch (e: RuntimeException) { if (pw != null) throw NeedPassword(true) else throw e }
    }

    private fun extractRar(src: File, dest: File, pw: String?, only: Set<String>?, test: Boolean, o: Opts, progress: (Int) -> Unit) {
        try {
            com.github.junrar.Archive(src, pw).use { a ->
                if (pw == null && a.fileHeaders.any { it.isEncrypted }) throw NeedPassword(false)
                val hs = a.fileHeaders.filter { wanted(it.fileName, only) }
                val m = Meter(hs.sumOf { if (it.isDirectory) 0L else it.fullUnpackSize }, progress)
                if (!test) mk(o, dest)
                for (h in hs) {
                    o.task?.check()
                    val name = h.fileName.replace('\\', '/')
                    if (h.isDirectory) { if (!test) mk(o, safe(dest, name)); continue }
                    if (test) { a.extractFile(h, MeterOut(nullOut, m, o.task)); continue }
                    val out = target(o, dest, name)
                    if (out == null) { m.skip(h.fullUnpackSize); continue }
                    sink(o, out, h.mTime?.time ?: 0L) { s -> a.extractFile(h, MeterOut(s, m, o.task)) }
                }
            }
        } catch (e: Exception) { if (cancelled(e)) throw Cancelled(); throw rarErr(e, pw) }
    }

    private val nullOut = object : OutputStream() { override fun write(b: Int) {} override fun write(b: ByteArray, off: Int, len: Int) {} }

    private fun extractIso(src: File, dest: File, only: Set<String>?, test: Boolean, o: Opts, progress: (Int) -> Unit) {
        val img = IsoImage(src)
        val ns = img.nodes().filter { wanted(it.path, only) }
        val m = Meter(ns.sumOf { if (it.dir) 0L else it.size }, progress)
        if (!test) mk(o, dest)
        RandomAccessFile(src, "r").use { raf ->
            for (n in ns) {
                o.task?.check()
                if (n.dir) { if (!test) mk(o, safe(dest, n.path)); continue }
                val tick = { c: Int -> m.add(c); o.task?.check(); Unit }
                if (test) { img.copy(raf, n, nullOut, tick); continue }
                val out = target(o, dest, n.path)
                if (out == null) { m.skip(n.size); continue }
                sink(o, out, n.time) { s -> img.copy(raf, n, s, tick) }
            }
        }
    }

    private fun extractCab(src: File, dest: File, only: Set<String>?, test: Boolean, o: Opts, progress: (Int) -> Unit) {
        val cab = CabFile(src)
        val ns = cab.files.filter { wanted(it.name, only) }
        val m = Meter(ns.sumOf { it.size }, progress)
        val outs = HashMap<CabFile.Ent, File>()
        if (!test) mk(o, dest)
        cab.extract(ns, { e ->
            if (test) nullOut
            else {
                val out = target(o, dest, e.name)
                if (out == null) null
                else { mk(o, out.parentFile); if (!out.exists()) o.created += out; o.written += out; outs[e] = out; FileOutputStream(out) }
            }
        }, { e -> outs[e]?.let { if (e.time > 0) it.setLastModified(e.time) } }) { c -> m.add(c); o.task?.check(); Unit }
    }

    // ---------------------------------------------------------------- create
    private class Prog(val total: Long, val cb: (Int) -> Unit, val task: Task? = null) {
        var done = 0L; var last = -1
        fun add(n: Int) { task?.check(); done += n; val p = (done * 100 / total).toInt().coerceAtMost(100); if (p != last) { last = p; cb(p) } }
    }
    private fun copy(i: InputStream, o: OutputStream, p: Prog) { val b = buffer.get()!!; while (true) { val n = i.read(b); if (n < 0) break; o.write(b, 0, n); p.add(n) } }

    private fun files(paths: List<String>) = paths.flatMap { p ->
        val f = File(p); f.walkTopDown().map { it to it.relativeTo(f.parentFile ?: f).path.replace(File.separatorChar, '/') }.toList()
    }

    /** [level]: 0 store, 1 fast, 5 normal, 7 maximum, 9 ultra. [pw] only for zip (AES-256). */
    fun compress(paths: List<String>, out: File, fmt: Format, level: Int, pw: String? = null, progress: (Int) -> Unit = {}, split: Long = 0L, task: Task? = null) {
        try {
            if (fmt == Format.ZIP && pw != null) { zipEncrypted(paths, out, level, pw, progress, task); if (split > 0) splitFile(out, split); progress(100); return }
            val fs = files(paths)
            val p = Prog(fs.sumOf { if (it.first.isFile) it.first.length() else 0L }.coerceAtLeast(1), progress, task)
            when (fmt) {
                Format.ZIP -> ZipOutputStream(BufferedOutputStream(FileOutputStream(out))).use { z ->
                    z.setLevel(level)
                    for ((f, rel) in fs) {
                        if (f.isDirectory) { z.putNextEntry(ZipEntry("$rel/").apply { time = f.lastModified() }); z.closeEntry() }
                        else { z.putNextEntry(ZipEntry(rel).apply { time = f.lastModified() }); f.inputStream().use { copy(it, z, p) }; z.closeEntry() }
                    }
                }
                Format.SEVENZ -> SevenZOutputFile(out).use { z ->
                    z.setContentMethods(listOf(if (level == 0) SevenZMethodConfiguration(SevenZMethod.COPY) else SevenZMethodConfiguration(SevenZMethod.LZMA2, level)))
                    for ((f, rel) in fs) {
                        z.putArchiveEntry(z.createArchiveEntry(f, rel))
                        if (f.isFile) f.inputStream().use { i -> val b = buffer.get()!!; while (true) { val n = i.read(b); if (n < 0) break; z.write(b, 0, n); p.add(n) } }
                        z.closeArchiveEntry()
                    }
                }
                else -> {
                    val bos = BufferedOutputStream(FileOutputStream(out))
                    val comp: OutputStream = when (fmt) {
                        Format.TARGZ -> GzipCompressorOutputStream(bos, GzipParameters().apply { compressionLevel = level })
                        Format.TARBZ2 -> BZip2CompressorOutputStream(bos, level.coerceIn(1, 9))
                        Format.TARXZ -> XZCompressorOutputStream(bos, level)
                        else -> bos
                    }
                    TarArchiveOutputStream(comp).use { t ->
                        t.setLongFileMode(TarArchiveOutputStream.LONGFILE_POSIX); t.setBigNumberMode(TarArchiveOutputStream.BIGNUMBER_POSIX)
                        for ((f, rel) in fs) {
                            t.putArchiveEntry(t.createArchiveEntry(f, rel))
                            if (f.isFile) f.inputStream().use { copy(it, t, p) }
                            t.closeArchiveEntry()
                        }
                    }
                }
            }
            if (split > 0) splitFile(out, split)
            progress(100)
        } catch (e: Exception) {
            out.delete()
            out.parentFile?.listFiles()?.filter { it.name.startsWith(out.name + ".") && it.name.length == out.name.length + 4 }?.forEach { it.delete() }
            throw e
        }
    }

    /** Cuts [f] into f.001, f.002 ... of [size] bytes (7-Zip / ZArchiver convention) and removes the whole file. Does nothing if it already fits. */
    private fun splitFile(f: File, size: Long) {
        if (size <= 0 || f.length() <= size) return
        val b = buffer.get()!!
        FileInputStream(f).use { i ->
            var idx = 1
            while (true) {
                val part = File(f.parentFile, f.name + ".%03d".format(idx))
                var left = size; var wrote = 0L
                FileOutputStream(part).use { o ->
                    while (left > 0) {
                        val n = i.read(b, 0, minOf(b.size.toLong(), left).toInt())
                        if (n < 0) break
                        o.write(b, 0, n); left -= n; wrote += n
                    }
                }
                if (wrote == 0L) { part.delete(); break }
                idx++
                if (left > 0) break
            }
        }
        f.delete()
    }

    // ------------------------------------------------------------------ edit (zip only)
    /** Adds files / folders to [zip] (created when missing). */
    fun addToZip(paths: List<String>, zip: File, pw: String? = null, progress: (Int) -> Unit = {}) {
        try {
            ZipFile(zip, pw?.toCharArray()).use { z ->
                if (zip.exists() && z.isEncrypted && pw == null) throw NeedPassword(false)
                val prm = ZipParameters().apply {
                    compressionMethod = CompressionMethod.DEFLATE; compressionLevel = CompressionLevel.NORMAL
                    if (pw != null) { isEncryptFiles = true; encryptionMethod = EncryptionMethod.AES; aesKeyStrength = AesKeyStrength.KEY_STRENGTH_256 }
                }
                paths.forEachIndexed { i, p ->
                    val f = File(p)
                    if (f.isDirectory) z.addFolder(f, prm) else z.addFile(f, prm)
                    progress((i + 1) * 100 / paths.size)
                }
            }
        } catch (e: ZipException) { throw if (e.type == ZipException.Type.WRONG_PASSWORD) NeedPassword(true) else e }
    }

    /** Removes entries (a folder name removes everything under it) from [zip]. */
    fun removeFromZip(zip: File, names: Collection<String>, pw: String? = null) {
        try {
            ZipFile(zip, pw?.toCharArray()).use { z ->
                val hit = z.fileHeaders.filter { h -> wanted(h.fileName, names.toSet()) }
                val leaves = hit.filter { !it.isDirectory }.map { it.fileName }
                if (leaves.isNotEmpty()) z.removeFiles(leaves)
                for (d in hit.filter { it.isDirectory }.map { it.fileName }) { try { z.removeFile(d) } catch (_: ZipException) { } }
            }
        } catch (e: ZipException) { throw if (e.type == ZipException.Type.WRONG_PASSWORD) NeedPassword(true) else e }
    }

    private fun zipEncrypted(paths: List<String>, out: File, level: Int, pw: String, progress: (Int) -> Unit, task: Task?) {
        ZipFile(out, pw.toCharArray()).use { z ->
            val prm = ZipParameters().apply {
                if (level == 0) compressionMethod = CompressionMethod.STORE
                else { compressionMethod = CompressionMethod.DEFLATE; compressionLevel = CompressionLevel.values().firstOrNull { it.level == level } ?: CompressionLevel.NORMAL }
                isEncryptFiles = true; encryptionMethod = EncryptionMethod.AES; aesKeyStrength = AesKeyStrength.KEY_STRENGTH_256
            }
            paths.forEachIndexed { i, p ->
                task?.check()
                val f = File(p)
                if (f.isDirectory) z.addFolder(f, prm) else z.addFile(f, prm)
                progress((i + 1) * 100 / paths.size)
            }
        }
    }
}


// ====================================================================== helpers for the hand-written readers
private fun u16(b: ByteArray, o: Int): Int = (b[o].toInt() and 0xFF) or ((b[o + 1].toInt() and 0xFF) shl 8)
private fun u32(b: ByteArray, o: Int): Long =
    (b[o].toLong() and 0xFF) or ((b[o + 1].toLong() and 0xFF) shl 8) or ((b[o + 2].toLong() and 0xFF) shl 16) or ((b[o + 3].toLong() and 0xFF) shl 24)

/** Minimal ISO 9660 reader: Joliet (long Unicode names) first, then Rock Ridge names, then plain 8.3. Also opens .img files that hold an ISO. */
private class IsoImage(val file: File) {
    class Node(val path: String, val dir: Boolean, val size: Long, val lba: Long, val time: Long = 0L)

    fun nodes(): List<Node> {
        RandomAccessFile(file, "r").use { raf ->
            val b = ByteArray(2048)
            var primary: ByteArray? = null
            var joliet: ByteArray? = null
            var sector = 16L
            while (sector < 48) {
                raf.seek(sector * 2048)
                if (raf.read(b) < 2048) break
                val sig = b[1] == 'C'.code.toByte() && b[2] == 'D'.code.toByte() && b[3] == '0'.code.toByte() && b[4] == '0'.code.toByte() && b[5] == '1'.code.toByte()
                if (!sig) break
                val type = b[0].toInt() and 0xFF
                if (type == 255) break
                if (type == 1 && primary == null) primary = b.copyOf()
                if (type == 2 && b[88] == 0x25.toByte() && b[89] == 0x2F.toByte() && (b[90] == 0x40.toByte() || b[90] == 0x43.toByte() || b[90] == 0x45.toByte())) joliet = b.copyOf()
                sector++
            }
            val vd = joliet ?: primary ?: throw IOException("Not an ISO 9660 image (UDF-only and raw disk images are not supported)")
            val jol = vd === joliet
            val out = ArrayList<Node>()
            val seen = HashSet<Long>()

            fun walk(lba: Long, len: Long, prefix: String, depth: Int) {
                if (depth > 40 || out.size > 300000 || !seen.add(lba)) return
                val data = ByteArray(len.coerceIn(0L, 64L shl 20).toInt())
                raf.seek(lba * 2048)
                raf.readFully(data)
                var p = 0
                while (p < data.size) {
                    val rl = data[p].toInt() and 0xFF
                    if (rl == 0) { p = (p / 2048 + 1) * 2048; continue }
                    if (rl < 34 || p + rl > data.size) break
                    val elba = u32(data, p + 2); val esize = u32(data, p + 10)
                    val etime = try {
                        java.util.GregorianCalendar(java.util.TimeZone.getTimeZone("UTC")).apply {
                            clear(); set(1900 + (data[p + 18].toInt() and 0xFF), ((data[p + 19].toInt() and 0xFF) - 1).coerceIn(0, 11), (data[p + 20].toInt() and 0xFF).coerceAtLeast(1),
                                data[p + 21].toInt() and 0xFF, data[p + 22].toInt() and 0xFF, data[p + 23].toInt() and 0xFF)
                        }.timeInMillis
                    } catch (_: Exception) { 0L }
                    val isDir = (data[p + 25].toInt() and 2) != 0
                    val nl = data[p + 32].toInt() and 0xFF
                    val first = data[p + 33].toInt()
                    if (!(nl == 1 && (first == 0 || first == 1)) && p + 33 + nl <= data.size) {
                        var name: String
                        if (jol) name = String(data, p + 33, nl, Charsets.UTF_16BE)
                        else {
                            name = String(data, p + 33, nl, Charsets.ISO_8859_1)
                            // Rock Ridge "NM" entries live after the (padded) name
                            var rr: String? = null
                            var q = p + 33 + nl + (if (nl % 2 == 0) 1 else 0)
                            val end = p + rl
                            while (q + 4 <= end) {
                                val el = data[q + 2].toInt() and 0xFF
                                if (el < 4 || q + el > end) break
                                if (data[q] == 'N'.code.toByte() && data[q + 1] == 'M'.code.toByte() && el > 5) rr = (rr ?: "") + String(data, q + 5, el - 5, Charsets.UTF_8)
                                q += el
                            }
                            if (rr != null) name = rr
                            else { name = name.substringBefore(';'); if (name.endsWith(".")) name = name.dropLast(1) }
                        }
                        name = name.replace('/', '_')
                        val path = prefix + name
                        if (isDir) { out += Node("$path/", true, 0, elba, etime); walk(elba, esize, "$path/", depth + 1) }
                        else out += Node(path, false, esize, elba, etime)
                    }
                    p += rl
                }
            }
            walk(u32(vd, 156 + 2), u32(vd, 156 + 10), "", 0)
            return out
        }
    }

    fun copy(raf: RandomAccessFile, n: Node, o: OutputStream, tick: (Int) -> Unit) {
        val buf = ByteArray(65536)
        raf.seek(n.lba * 2048)
        var left = n.size
        while (left > 0) {
            val r = raf.read(buf, 0, minOf(buf.size.toLong(), left).toInt())
            if (r < 0) throw IOException("Image is truncated")
            o.write(buf, 0, r); left -= r; tick(r)
        }
    }
}

/** Minimal Microsoft CAB reader: stored and MSZIP folders (LZX / Quantum cabinets are rejected with a clear message). Single-cabinet only. */
private class CabFile(val file: File) {
    class Fol(val off: Long, val blocks: Int, val type: Int)
    class Ent(val name: String, val size: Long, val folder: Int, val off: Long, val time: Long = 0L)

    val folders = ArrayList<Fol>()
    val files = ArrayList<Ent>()
    private var dataRes = 0

    init {
        RandomAccessFile(file, "r").use { r ->
            val h = ByteArray(36)
            r.readFully(h)
            if (h[0] != 'M'.code.toByte() || h[1] != 'S'.code.toByte() || h[2] != 'C'.code.toByte() || h[3] != 'F'.code.toByte()) throw IOException("Not a CAB file")
            val coffFiles = u32(h, 16); val nFol = u16(h, 26); val nFiles = u16(h, 28); val flags = u16(h, 30)
            if ((flags and 3) != 0) throw IOException("Multi-part CAB is not supported")
            var folRes = 0
            if ((flags and 4) != 0) {
                val x = ByteArray(4); r.readFully(x)
                folRes = x[2].toInt() and 0xFF; dataRes = x[3].toInt() and 0xFF
                r.skipBytes(u16(x, 0))
            }
            for (i in 0 until nFol) {
                val x = ByteArray(8); r.readFully(x)
                folders += Fol(u32(x, 0), u16(x, 4), u16(x, 6) and 0x0F)
                if (folRes > 0) r.skipBytes(folRes)
            }
            r.seek(coffFiles)
            for (i in 0 until nFiles) {
                val x = ByteArray(16); r.readFully(x)
                val fi = u16(x, 8); val attr = u16(x, 14)
                val nb = ByteArrayOutputStream()
                while (true) { val c = r.read(); if (c <= 0) break; nb.write(c) }
                if (fi >= 0xFFFD) throw IOException("Multi-part CAB is not supported")
                val name = String(nb.toByteArray(), if ((attr and 0x80) != 0) Charsets.UTF_8 else Charsets.ISO_8859_1).replace('\\', '/')
                val dd = u16(x, 10); val tt = u16(x, 12)
                val mt = try {
                    java.util.GregorianCalendar().apply { clear(); set(1980 + (dd shr 9), ((dd shr 5) and 15) - 1, dd and 31, tt shr 11, (tt shr 5) and 63, (tt and 31) * 2) }.timeInMillis
                } catch (_: Exception) { 0L }
                files += Ent(name, u32(x, 0), fi, u32(x, 4), mt)
            }
        }
    }

    /** Streams the decompressed bytes of one CAB folder. */
    private inner class FolderStream(val r: RandomAccessFile, val fol: Fol) : InputStream() {
        private var next = 0
        private var at = fol.off
        private var buf = ByteArray(0)
        private var p = 0
        private var dict: ByteArray? = null
        private val inf = Inflater(true)

        override fun read(): Int { val one = ByteArray(1); return if (read(one, 0, 1) < 0) -1 else (one[0].toInt() and 0xFF) }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            while (p >= buf.size) { if (!fill()) return -1 }
            val n = minOf(len, buf.size - p)
            System.arraycopy(buf, p, b, off, n)
            p += n
            return n
        }

        private fun fill(): Boolean {
            if (next >= fol.blocks) return false
            r.seek(at)
            val h = ByteArray(8); r.readFully(h)
            val cb = u16(h, 4); val cu = u16(h, 6)
            if (dataRes > 0) r.skipBytes(dataRes)
            val d = ByteArray(cb); r.readFully(d)
            at = r.filePointer; next++
            buf = when (fol.type) {
                0 -> d
                1 -> mszip(d, cu)
                else -> throw IOException("This CAB uses LZX / Quantum compression (only stored and MSZIP cabinets are supported)")
            }
            p = 0
            return true
        }

        private fun mszip(d: ByteArray, cu: Int): ByteArray {
            if (d.size < 2 || d[0] != 'C'.code.toByte() || d[1] != 'K'.code.toByte()) throw IOException("Corrupt CAB block")
            inf.reset()
            val dc = dict
            if (dc != null) { try { inf.setDictionary(dc) } catch (_: IllegalArgumentException) { } }
            inf.setInput(d, 2, d.size - 2)
            val out = ByteArray(cu)
            var n = 0
            try {
                while (n < cu) {
                    val k = inf.inflate(out, n, cu - n)
                    if (k == 0 && (inf.finished() || inf.needsInput())) break
                    n += k
                }
            } catch (e: DataFormatException) { throw IOException("Corrupt CAB data") }
            if (n != cu) throw IOException("Corrupt CAB data")
            dict = out
            return out
        }

        override fun close() { inf.end() }
    }

    /** [open] returns where an entry goes (null = skip it); [tick] gets the bytes written. */
    fun extract(sel: List<Ent>, open: (Ent) -> OutputStream?, done: (Ent) -> Unit, tick: (Int) -> Unit) {
        RandomAccessFile(file, "r").use { r ->
            val buf = ByteArray(65536)
            for ((fi, group) in sel.groupBy { it.folder }) {
                if (fi < 0 || fi >= folders.size) continue
                val fs = FolderStream(r, folders[fi])
                try {
                    var pos = 0L
                    for (e in group.sortedBy { it.off }) {
                        if (e.off < pos) continue
                        var skip = e.off - pos
                        while (skip > 0) { val n = fs.read(buf, 0, minOf(buf.size.toLong(), skip).toInt()); if (n < 0) throw IOException("CAB is truncated"); skip -= n }
                        pos = e.off
                        val o = open(e)
                        var left = e.size
                        try {
                            while (left > 0) {
                                val n = fs.read(buf, 0, minOf(buf.size.toLong(), left).toInt())
                                if (n < 0) throw IOException("CAB is truncated")
                                o?.write(buf, 0, n); left -= n; tick(n)
                            }
                        } finally { if (o is FileOutputStream) o.close() }
                        pos += e.size
                        done(e)
                    }
                } finally { fs.close() }
            }
        }
    }
}
