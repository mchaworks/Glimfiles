package dev.glimfiles

import com.github.junrar.Junrar
import net.lingala.zip4j.ZipFile
import net.lingala.zip4j.exception.ZipException
import net.lingala.zip4j.model.ZipParameters
import net.lingala.zip4j.model.enums.AesKeyStrength
import net.lingala.zip4j.model.enums.CompressionLevel
import net.lingala.zip4j.model.enums.CompressionMethod
import net.lingala.zip4j.model.enums.EncryptionMethod
import org.apache.commons.compress.archivers.sevenz.SevenZFile
import org.apache.commons.compress.archivers.sevenz.SevenZMethod
import org.apache.commons.compress.archivers.sevenz.SevenZMethodConfiguration
import org.apache.commons.compress.archivers.sevenz.SevenZOutputFile
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream
import org.apache.commons.compress.compressors.CompressorStreamFactory
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorOutputStream
import org.apache.commons.compress.compressors.gzip.GzipCompressorOutputStream
import org.apache.commons.compress.compressors.gzip.GzipParameters
import org.apache.commons.compress.compressors.xz.XZCompressorOutputStream
import org.apache.commons.compress.utils.CountingInputStream
import java.io.*
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** The archive needs a password ([wrong] = the one given did not work). */
class NeedPassword(val wrong: Boolean = false) : IOException(if (wrong) "Wrong password" else "Password required")

class AEntry(val name: String, val size: Long, val dir: Boolean)

enum class Format(val label: String, val ext: String, val password: Boolean = false) {
    ZIP("Zip", ".zip", true), SEVENZ("7z", ".7z"), TAR("Tar", ".tar"), TARGZ("Tar.gz", ".tar.gz"), TARBZ2("Tar.bz2", ".tar.bz2"), TARXZ("Tar.xz", ".tar.xz")
}

/**
 * ZArchiver-style archive handling.
 * Open / list / extract (all or selected) / test: zip, jar, apk (also AES-encrypted zip), 7z (also password), rar (RAR4, also password),
 * tar, tar.gz, tgz, tar.bz2, tbz2, tar.xz, txz, and single gz / bz2 / xz files.
 * Create: zip (deflate, store, AES-256 password), 7z (LZMA2), tar, tar.gz, tar.bz2, tar.xz, each with a compression level.
 */
object Archive {
    private val exts = listOf("zip", "jar", "apk", "7z", "rar", "tar", "gz", "tgz", "bz2", "tbz2", "tbz", "xz", "txz")
    fun isArchive(name: String) = name.lowercase().let { n -> exts.any { n.endsWith(".$it") } }

    private enum class K { ZIP, SEVENZ, RAR, TAR, SINGLE }
    private val tarComp = listOf(".tar.gz", ".tgz", ".tar.bz2", ".tbz2", ".tbz", ".tar.xz", ".txz")
    private fun kind(n: String): K {
        val l = n.lowercase()
        return when {
            l.endsWith(".zip") || l.endsWith(".jar") || l.endsWith(".apk") -> K.ZIP
            l.endsWith(".7z") -> K.SEVENZ
            l.endsWith(".rar") -> K.RAR
            l.endsWith(".tar") || tarComp.any { l.endsWith(it) } -> K.TAR
            else -> K.SINGLE
        }
    }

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

    private fun write(out: File, input: (ByteArray) -> Int) {
        out.parentFile?.mkdirs()
        val b = buffer.get()!!
        FileOutputStream(out).use { o -> while (true) { val n = input(b); if (n < 0) break; o.write(b, 0, n) } }
    }
    private fun drain(input: (ByteArray) -> Int) { val b = buffer.get()!!; while (input(b) >= 0) { } }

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

    /** Stream of the (de)compressed tar / single file. */
    private fun openStream(name: String, s: Src): InputStream {
        val l = name.lowercase()
        val alg = when {
            l.endsWith(".gz") || l.endsWith(".tgz") -> CompressorStreamFactory.GZIP
            l.endsWith(".bz2") || l.endsWith(".tbz2") || l.endsWith(".tbz") -> CompressorStreamFactory.BZIP2
            l.endsWith(".xz") || l.endsWith(".txz") -> CompressorStreamFactory.XZ
            else -> null
        }
        return if (alg == null) s.counter else BufferedInputStream(CompressorStreamFactory().createCompressorInputStream(alg, BufferedInputStream(s.counter)))
    }

    // ------------------------------------------------------------------ list
    fun list(src: File, pw: String? = null): List<AEntry> = when (kind(src.name)) {
        K.ZIP -> try {
            ZipFile(src, pw?.toCharArray()).use { z -> z.fileHeaders.map { AEntry(it.fileName, it.uncompressedSize, it.isDirectory) } }
        } catch (e: ZipException) { throw if (e.type == ZipException.Type.WRONG_PASSWORD) NeedPassword(true) else e }
        K.SEVENZ -> try {
            (if (pw != null) SevenZFile(src, pw.toCharArray()) else SevenZFile(src)).use { z -> z.entries.map { AEntry(it.name, it.size, it.isDirectory) } }
        } catch (e: IOException) { throw mapPw(e, pw) }
        K.RAR -> try {
            com.github.junrar.Archive(src, pw).use { a -> a.fileHeaders.map { AEntry(it.fileName.replace('\\', '/'), it.fullUnpackSize, it.isDirectory) } }
        } catch (e: Exception) { throw rarErr(e, pw) }
        K.TAR -> {
            val s = Src(src); val r = ArrayList<AEntry>()
            openStream(src.name, s).use { ins -> TarArchiveInputStream(ins).use { t ->
                while (true) { val e = t.nextEntry ?: break; r += AEntry(e.name, e.size, e.isDirectory) }
            } }
            r
        }
        K.SINGLE -> listOf(AEntry(src.nameWithoutExtension, -1, false))
    }

    private fun rarErr(e: Exception, pw: String?): IOException {
        if (e is NeedPassword) return e
        val m = (e.message ?: "").lowercase(); val c = e.javaClass.simpleName.lowercase()
        return when {
            c.contains("v5") -> IOException("RAR5 archives are not supported (RAR4 only)")
            m.contains("password") || m.contains("encrypted") -> NeedPassword(pw != null)
            e is IOException -> e
            else -> IOException(e.message ?: "RAR error")
        }
    }

    // --------------------------------------------------------------- extract
    /** [only] = entry names (a folder name takes everything under it). [test] reads everything and writes nothing. */
    fun extract(src: File, dest: File, pw: String? = null, only: Set<String>? = null, test: Boolean = false, progress: (Int) -> Unit = {}) {
        when (kind(src.name)) {
            K.ZIP -> extractZip(src, dest, pw, only, test, progress)
            K.SEVENZ -> extract7z(src, dest, pw, only, test, progress)
            K.RAR -> extractRar(src, dest, pw, only, test, progress)
            K.TAR -> {
                if (!test) dest.mkdirs()
                val s = Src(src)
                openStream(src.name, s).use { ins -> TarArchiveInputStream(ins).use { t ->
                    while (true) {
                        val e = t.nextEntry ?: break
                        if (!t.canReadEntryData(e) || !wanted(e.name, only)) continue
                        if (test) { if (!e.isDirectory) drain { t.read(it) } }
                        else { val out = safe(dest, e.name); if (e.isDirectory) out.mkdirs() else write(out) { t.read(it) } }
                        progress(s.pct())
                    }
                } }
            }
            K.SINGLE -> {
                val s = Src(src)
                openStream(src.name, s).use { i ->
                    if (test) drain { i.read(it) }
                    else { dest.mkdirs(); write(safe(dest, src.nameWithoutExtension)) { b -> i.read(b).also { progress(s.pct()) } } }
                }
            }
        }
        progress(100)
    }

    private fun extractZip(src: File, dest: File, pw: String?, only: Set<String>?, test: Boolean, progress: (Int) -> Unit) {
        try {
            ZipFile(src, pw?.toCharArray()).use { z ->
                if (z.isEncrypted && pw == null) throw NeedPassword(false)
                val hs = z.fileHeaders.filter { wanted(it.fileName, only) }
                if (!test) dest.mkdirs()
                hs.forEachIndexed { i, h ->
                    if (test) { if (!h.isDirectory) z.getInputStream(h).use { ins -> drain { ins.read(it) } } }
                    else { safe(dest, h.fileName); z.extractFile(h, dest.path) }
                    progress((i + 1) * 100 / hs.size)
                }
            }
        } catch (e: ZipException) { throw if (e.type == ZipException.Type.WRONG_PASSWORD) NeedPassword(true) else e }
    }

    private fun extract7z(src: File, dest: File, pw: String?, only: Set<String>?, test: Boolean, progress: (Int) -> Unit) {
        try {
            (if (pw != null) SevenZFile(src, pw.toCharArray()) else SevenZFile(src)).use { z ->
                val total = z.entries.count().coerceAtLeast(1)
                var i = 0
                if (!test) dest.mkdirs()
                while (true) {
                    val e = z.nextEntry ?: break
                    i++
                    if (wanted(e.name, only)) {
                        if (test) { if (!e.isDirectory) drain { z.read(it) } }
                        else { val out = safe(dest, e.name); if (e.isDirectory) out.mkdirs() else write(out) { z.read(it) } }
                    }
                    progress(i * 100 / total)
                }
            }
        } catch (e: IOException) { throw mapPw(e, pw) }
        catch (e: RuntimeException) { if (pw != null) throw NeedPassword(true) else throw e }
    }

    private fun extractRar(src: File, dest: File, pw: String?, only: Set<String>?, test: Boolean, progress: (Int) -> Unit) {
        try {
            com.github.junrar.Archive(src, pw).use { a ->
                if (pw == null && a.fileHeaders.any { it.isEncrypted }) throw NeedPassword(false)
                val hs = a.fileHeaders.filter { wanted(it.fileName, only) }
                if (!test) dest.mkdirs()
                hs.forEachIndexed { i, h ->
                    val name = h.fileName.replace('\\', '/')
                    if (h.isDirectory) { if (!test) safe(dest, name).mkdirs() }
                    else if (test) a.extractFile(h, object : OutputStream() { override fun write(b: Int) {} override fun write(b: ByteArray, off: Int, len: Int) {} })
                    else { val out = safe(dest, name); out.parentFile?.mkdirs(); FileOutputStream(out).use { o -> a.extractFile(h, o) } }
                    progress((i + 1) * 100 / hs.size)
                }
            }
        } catch (e: Exception) { throw rarErr(e, pw) }
    }

    // ---------------------------------------------------------------- create
    private class Prog(val total: Long, val cb: (Int) -> Unit) {
        var done = 0L; var last = -1
        fun add(n: Int) { done += n; val p = (done * 100 / total).toInt().coerceAtMost(100); if (p != last) { last = p; cb(p) } }
    }
    private fun copy(i: InputStream, o: OutputStream, p: Prog) { val b = buffer.get()!!; while (true) { val n = i.read(b); if (n < 0) break; o.write(b, 0, n); p.add(n) } }

    private fun files(paths: List<String>) = paths.flatMap { p ->
        val f = File(p); f.walkTopDown().map { it to it.relativeTo(f.parentFile ?: f).path.replace(File.separatorChar, '/') }.toList()
    }

    /** [level]: 0 store, 1 fast, 5 normal, 7 maximum, 9 ultra. [pw] only for zip (AES-256). */
    fun compress(paths: List<String>, out: File, fmt: Format, level: Int, pw: String? = null, progress: (Int) -> Unit = {}) {
        try {
            if (fmt == Format.ZIP && pw != null) { zipEncrypted(paths, out, level, pw, progress); return }
            val fs = files(paths)
            val p = Prog(fs.sumOf { if (it.first.isFile) it.first.length() else 0L }.coerceAtLeast(1), progress)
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
            progress(100)
        } catch (e: Exception) { out.delete(); throw e }
    }

    private fun zipEncrypted(paths: List<String>, out: File, level: Int, pw: String, progress: (Int) -> Unit) {
        ZipFile(out, pw.toCharArray()).use { z ->
            val prm = ZipParameters().apply {
                if (level == 0) compressionMethod = CompressionMethod.STORE
                else { compressionMethod = CompressionMethod.DEFLATE; compressionLevel = CompressionLevel.values().firstOrNull { it.level == level } ?: CompressionLevel.NORMAL }
                isEncryptFiles = true; encryptionMethod = EncryptionMethod.AES; aesKeyStrength = AesKeyStrength.KEY_STRENGTH_256
            }
            paths.forEachIndexed { i, p ->
                val f = File(p)
                if (f.isDirectory) z.addFolder(f, prm) else z.addFile(f, prm)
                progress((i + 1) * 100 / paths.size)
            }
        }
    }
}
