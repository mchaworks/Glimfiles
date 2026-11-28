package dev.glimfiles

import org.apache.commons.compress.archivers.ArchiveStreamFactory
import org.apache.commons.compress.archivers.sevenz.SevenZFile
import org.apache.commons.compress.archivers.sevenz.SevenZOutputFile
import org.apache.commons.compress.compressors.CompressorStreamFactory
import java.io.*
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Extract zip / jar / apk / tar / tar.gz / tgz / tar.bz2 / tar.xz / gz / bz2 / xz / 7z. Create zip and 7z. (RAR is not supported.) */
object Archive {
    private val exts = listOf("zip", "jar", "apk", "7z", "tar", "gz", "tgz", "bz2", "xz")
    fun isArchive(name: String) = name.lowercase().let { n -> exts.any { n.endsWith(".$it") } }

    private fun safe(dest: File, name: String): File {
        val f = File(dest, name)
        val base = dest.canonicalPath
        if (f.canonicalPath != base && !f.canonicalPath.startsWith(base + File.separator)) throw IOException("Blocked unsafe path: $name")
        return f
    }

    private fun write(out: File, input: (ByteArray) -> Int) {
        out.parentFile?.mkdirs()
        FileOutputStream(out).use { o -> val b = ByteArray(65536); while (true) { val n = input(b); if (n < 0) break; o.write(b, 0, n) } }
    }

    fun extract(src: File, dest: File) {
        dest.mkdirs()
        val l = src.name.lowercase()
        if (l.endsWith(".7z")) {
            SevenZFile(src).use { z ->
                while (true) {
                    val e = z.nextEntry ?: break
                    val out = safe(dest, e.name)
                    if (e.isDirectory) out.mkdirs() else write(out) { z.read(it) }
                }
            }
            return
        }
        var ins: InputStream = BufferedInputStream(FileInputStream(src))
        if (l.endsWith(".gz") || l.endsWith(".tgz") || l.endsWith(".bz2") || l.endsWith(".xz")) {
            ins = BufferedInputStream(CompressorStreamFactory().createCompressorInputStream(ins))
            if (!(l.contains(".tar") || l.endsWith(".tgz"))) {           // a single compressed file
                ins.use { i -> write(safe(dest, src.nameWithoutExtension)) { i.read(it) } }
                return
            }
        }
        ArchiveStreamFactory().createArchiveInputStream<org.apache.commons.compress.archivers.ArchiveInputStream<org.apache.commons.compress.archivers.ArchiveEntry>>(ins).use { a ->
            while (true) {
                val e = a.nextEntry ?: break
                if (!a.canReadEntryData(e)) continue
                val out = safe(dest, e.name)
                if (e.isDirectory) out.mkdirs() else write(out) { a.read(it) }
            }
        }
    }

    private fun files(paths: List<String>) = paths.flatMap { p ->
        val f = File(p); f.walkTopDown().map { it to it.relativeTo(f.parentFile ?: f).path }.toList()
    }

    fun zip(paths: List<String>, out: File) {
        ZipOutputStream(BufferedOutputStream(FileOutputStream(out))).use { z ->
            for ((f, rel) in files(paths)) {
                if (f.isDirectory) { z.putNextEntry(ZipEntry("$rel/")); z.closeEntry() }
                else { z.putNextEntry(ZipEntry(rel)); f.inputStream().use { it.copyTo(z) }; z.closeEntry() }
            }
        }
    }

    fun sevenZ(paths: List<String>, out: File) {
        SevenZOutputFile(out).use { z ->
            for ((f, rel) in files(paths)) {
                z.putArchiveEntry(z.createArchiveEntry(f, rel))
                if (f.isFile) f.inputStream().use { i -> val b = ByteArray(65536); while (true) { val n = i.read(b); if (n < 0) break; z.write(b, 0, n) } }
                z.closeArchiveEntry()
            }
        }
    }
}
