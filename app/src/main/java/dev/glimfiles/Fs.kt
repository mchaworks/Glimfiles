package dev.glimfiles

import java.io.File
import java.io.IOException

data class Entry(val path: String, val name: String, val dir: Boolean, val size: Long, val mtime: Long, val perm: String) {
    /** Lower-cased once, so sorting and searching thousands of rows never re-folds case per comparison. */
    val lname: String = name.lowercase()
}

/** Runs a command, as root through `su` when [root] is true. */
object Sh {
    fun q(s: String) = "'" + s.replace("'", "'\\''") + "'"
    fun run(cmd: String, root: Boolean): Pair<Int, String> {
        val p = ProcessBuilder(if (root) listOf("su", "-c", cmd) else listOf("sh", "-c", cmd)).redirectErrorStream(true).start()
        val out = p.inputStream.bufferedReader().readText()
        return p.waitFor() to out
    }
    fun hasRoot() = try { run("id", true).second.contains("uid=0") } catch (_: Exception) { false }
}

/** File operations: plain Java where the app is allowed to, `su` where it is not (and Root is switched on). */
object Fs {
    @Volatile var root = false
    private fun ok(r: Pair<Int, String>) { if (r.first != 0) throw IOException(r.second.trim().take(200).ifEmpty { "Operation failed" }) }
    private fun parentWritable(p: String) = File(p).parentFile?.canWrite() == true

    /** One readAttributes per file (java.io needs three stat calls: isDirectory, length, lastModified). Null = fall back to File. */
    private fun nio(path: String): List<Entry>? = try {
        val out = ArrayList<Entry>()
        java.nio.file.Files.newDirectoryStream(java.nio.file.Paths.get(path)).use { ds ->
            for (p in ds) {
                val n = p.fileName.toString()
                try {
                    val a = java.nio.file.Files.readAttributes(p, java.nio.file.attribute.BasicFileAttributes::class.java)
                    val d = a.isDirectory
                    out += Entry(p.toString(), n, d, if (d) 0 else a.size(), a.lastModifiedTime().toMillis(), "")
                } catch (_: Exception) {
                    val f = File(path, n); out += Entry(f.path, n, f.isDirectory, if (f.isDirectory) 0 else f.length(), f.lastModified(), "")
                }
            }
        }
        out
    } catch (_: Throwable) { null }

    fun list(path: String): List<Entry> {
        nio(path)?.let { return it }
        val ls = File(path).listFiles()
        if (ls != null) return ls.map { Entry(it.path, it.name, it.isDirectory, if (it.isDirectory) 0 else it.length(), it.lastModified(), "") }
        if (!root) throw IOException("Can't open this folder. Turn on Root to browse protected folders.")
        val (c, o) = Sh.run("find ${Sh.q(path)} -maxdepth 1 -mindepth 1 -exec stat -L -c '%F|%s|%Y|%A|%n' {} +", true)
        if (c != 0 && o.isBlank()) throw IOException("Root denied or folder unreadable")
        return o.lines().mapNotNull { l ->
            val a = l.split("|", limit = 5)
            if (a.size < 5) null else Entry(a[4], File(a[4]).name, a[0].startsWith("directory"), if (a[0].startsWith("directory")) 0 else a[1].toLongOrNull() ?: 0, (a[2].toLongOrNull() ?: 0) * 1000, a[3])
        }
    }

    fun exists(p: String) = File(p).exists() || (root && Sh.run("test -e ${Sh.q(p)}", true).first == 0)

    fun uniq(dir: String, name: String): String {
        val f = File(dir, name)
        if (!exists(f.path)) return f.path
        val ext = f.extension.let { if (it.isEmpty()) "" else ".$it" }
        var i = 1
        while (exists(File(dir, "${f.nameWithoutExtension} ($i)$ext").path)) i++
        return File(dir, "${f.nameWithoutExtension} ($i)$ext").path
    }

    /** A folder can't go into itself or one of its own subfolders (copying would never end, moving could lose data). */
    fun guard(src: String, dstDir: String, move: Boolean) {
        val s = File(src)
        if (!s.isDirectory) return
        val a = try { s.canonicalPath } catch (_: IOException) { s.absolutePath }
        val b = try { File(dstDir).canonicalPath } catch (_: IOException) { File(dstDir).absolutePath }
        if (b == a || b.startsWith(a.trimEnd('/') + "/")) throw IOException("Can't ${if (move) "move" else "copy"} \"${s.name}\" into itself")
    }

    /** Whether files can be created in [d] (or, if it doesn't exist yet, in the nearest folder above it that does). */
    fun canWriteTo(d: File): Boolean = generateSequence(d) { it.parentFile }.firstOrNull { it.exists() }?.canWrite() == true

    /** Plain copy with cancel, keeping modification times; symlinks are re-created, never followed. */
    private fun copyTree(src: File, dst: File, task: Task?) {
        task?.check()
        val sp = src.toPath()
        if (java.nio.file.Files.isSymbolicLink(sp)) {
            try { java.nio.file.Files.createSymbolicLink(dst.toPath(), java.nio.file.Files.readSymbolicLink(sp)) } catch (_: Exception) { }
            return
        }
        if (src.isDirectory) {
            if (!dst.mkdirs() && !dst.isDirectory) throw IOException("Can't create ${dst.name}")
            val kids = src.listFiles() ?: throw IOException("Can't read ${src.name}")
            for (k in kids) copyTree(k, File(dst, k.name), task)
        } else {
            java.io.FileInputStream(src).use { i ->
                java.io.FileOutputStream(dst).use { o ->
                    val b = ByteArray(65536)
                    while (true) { task?.check(); val n = i.read(b); if (n < 0) break; o.write(b, 0, n) }
                }
            }
        }
        dst.setLastModified(src.lastModified())
    }

    /** Returns where the copy landed. */
    fun copy(src: String, dstDir: String, task: Task? = null): String {
        guard(src, dstDir, false)
        val dst = uniq(dstDir, File(src).name)
        if (root && (!File(src).canRead() || !File(dstDir).canWrite())) ok(Sh.run("cp -a ${Sh.q(src)} ${Sh.q(dst)}", true))
        else try { copyTree(File(src), File(dst), task) } catch (t: Throwable) { File(dst).deleteRecursively(); throw t }
        Media.scan(File(dst))
        return dst
    }

    /** Returns where the item landed. A move that has to copy first only removes the original once the copy is complete. */
    fun move(src: String, dstDir: String, task: Task? = null): String {
        if (File(src).parent == dstDir) return src
        guard(src, dstDir, true)
        val dst = uniq(dstDir, File(src).name)
        if (root && (!parentWritable(src) || !File(dstDir).canWrite())) ok(Sh.run("mv ${Sh.q(src)} ${Sh.q(dst)}", true))
        else if (!File(src).renameTo(File(dst))) {
            try { copyTree(File(src), File(dst), task) } catch (t: Throwable) { File(dst).deleteRecursively(); throw t }
            if (!File(src).deleteRecursively()) throw IOException("Copied, but couldn't remove the original ${File(src).name}")
        }
        Media.remove(src); Media.scan(File(dst))
        return dst
    }

    fun delete(p: String) {
        if (!(parentWritable(p) && File(p).deleteRecursively())) {
            if (root) ok(Sh.run("rm -rf ${Sh.q(p)}", true)) else throw IOException("Can't delete ${File(p).name}")
        }
        Media.remove(p)
    }

    /** Puts the contents of [src] (a staging folder) into [dst] as root, for folders the app itself can't write to. */
    fun install(src: File, dst: File) = ok(Sh.run("mkdir -p ${Sh.q(dst.path)} && cp -rf ${Sh.q(src.path)}/. ${Sh.q(dst.path)}/", true))

    fun mkdir(p: String) { if (!File(p).mkdirs()) { if (root) ok(Sh.run("mkdir -p ${Sh.q(p)}", true)) else throw IOException("Can't create folder") } }

    fun touch(p: String) {
        val done = try { File(p).createNewFile() } catch (_: IOException) { false }
        if (!done) { if (root) ok(Sh.run("touch ${Sh.q(p)}", true)) else throw IOException("Can't create file") }
    }

    fun rename(p: String, newName: String) {
        val dst = File(File(p).parentFile, newName)
        if (dst.exists()) throw IOException("\"$newName\" already exists")
        if (!File(p).renameTo(dst)) { if (root) ok(Sh.run("mv ${Sh.q(p)} ${Sh.q(dst.path)}", true)) else throw IOException("Can't rename") }
        Media.remove(p); Media.scan(dst)
    }

    fun chmod(p: String, mode: String) {
        if (!Regex("[0-7]{3,4}").matches(mode)) throw IOException("Use an octal mode like 644 or 755")
        ok(Sh.run("chmod $mode ${Sh.q(p)}", root))
    }

    fun size(p: String): Long = File(p).let { f -> if (f.isFile) f.length() else f.walkTopDown().filter { it.isFile }.sumOf { it.length() } }

    /** A readable local copy for viewers: root-only files are copied to [cache] first. */
    fun readable(p: String, cache: File): File {
        if (File(p).canRead()) return File(p)
        if (!root) throw IOException("No permission to read this file")
        val out = File(cache, "open_" + File(p).name)
        ok(Sh.run("cp ${Sh.q(p)} ${Sh.q(out.path)} && chmod 666 ${Sh.q(out.path)}", true))
        return out
    }
}
