package dev.glimfiles

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.MediaScannerConnection
import android.os.Build
import android.os.IBinder
import android.provider.MediaStore
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger

/** Thrown inside a running job once the user cancelled it. */
class Cancelled : IOException("Cancelled")

/** Cancel flag shared between the UI and one running job; long loops call [check]. */
class Task {
    @Volatile var cancelled = false
    fun check() { if (cancelled) throw Cancelled() }
}

/**
 * Registry of running jobs. While at least one job runs, [WorkService] stays in the foreground so the system does not kill the
 * process half way through an extract / copy, and its notification carries a Cancel button.
 */
object Jobs {
    private val list = ArrayList<Task>()

    @Synchronized fun begin(ctx: Context, t: Task) {
        list += t
        if (list.size == 1) try { ContextCompat.startForegroundService(ctx, Intent(ctx, WorkService::class.java)) } catch (_: Throwable) { }
    }
    @Synchronized fun end(ctx: Context, t: Task) {
        list -= t
        if (list.isEmpty()) try { ctx.stopService(Intent(ctx, WorkService::class.java)) } catch (_: Throwable) { }
    }
    @Synchronized fun cancelAll() { list.forEach { it.cancelled = true } }
    @Synchronized fun any() = list.isNotEmpty()
}

class WorkService : Service() {
    override fun onBind(i: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        val nm = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= 26) nm.createNotificationChannel(NotificationChannel(CH, "File operations", NotificationManager.IMPORTANCE_LOW))
        val cancel = PendingIntent.getService(this, 1, Intent(this, WorkService::class.java).setAction(ACT_CANCEL), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP), PendingIntent.FLAG_IMMUTABLE)
        val n = NotificationCompat.Builder(this, CH)
            .setSmallIcon(android.R.drawable.stat_notify_sync).setContentTitle("Glimfiles").setContentText("Working on your files…")
            .setOngoing(true).setOnlyAlertOnce(true).setContentIntent(open).addAction(0, "Cancel", cancel).build()
        if (Build.VERSION.SDK_INT >= 29) startForeground(ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC) else startForeground(ID, n)
    }

    override fun onStartCommand(i: Intent?, flags: Int, startId: Int): Int {
        if (i?.action == ACT_CANCEL) Jobs.cancelAll()
        if (!Jobs.any()) stopSelf()
        return START_NOT_STICKY
    }

    private companion object { const val CH = "work"; const val ID = 41; const val ACT_CANCEL = "dev.glimfiles.CANCEL" }
}

/**
 * Keeps MediaStore in step with what this app does to files. Everything here writes through java.io, which MediaStore never
 * sees on its own, so Gallery, Music, other file managers and our own Images / Videos / Audio / Recents tiles missed new files
 * and kept listing deleted ones.
 */
object Media {
    @Volatile var ctx: Context? = null
    /** Called (from any thread) once an index change has landed, so the UI can refresh counts and virtual folders. */
    @Volatile var onIndexed: (() -> Unit)? = null

    private val uri get() = MediaStore.Files.getContentUri("external")
    private const val DATA = MediaStore.Files.FileColumns.DATA
    private const val LIMIT = 20000

    private fun esc(s: String) = s.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_")

    /** Indexes these files (folders are walked). */
    fun scan(files: Collection<File>) {
        val c = ctx ?: return
        val ps = ArrayList<String>()
        for (f in files) {
            if (ps.size >= LIMIT) break
            try { if (f.isDirectory) f.walkTopDown().filter { it.isFile }.forEach { if (ps.size < LIMIT) ps += it.path } else if (f.isFile) ps += f.path } catch (_: Throwable) { }
        }
        if (ps.isEmpty()) { onIndexed?.invoke(); return }
        val left = AtomicInteger(ps.size)
        try {
            MediaScannerConnection.scanFile(c, ps.toTypedArray(), null) { _, _ -> if (left.decrementAndGet() == 0) onIndexed?.invoke() }
        } catch (_: Throwable) { onIndexed?.invoke() }
    }
    fun scan(f: File) = scan(listOf(f))

    /** An archive written in parts: x.zip, or x.zip.001, x.zip.002 ... */
    fun scanSet(out: File) {
        val ps = out.parentFile?.listFiles()?.filter { it.name == out.name || (it.name.startsWith(out.name + ".") && it.name.length == out.name.length + 4) } ?: listOf(out)
        scan(ps)
    }

    /**
     * Drops the index rows of paths that no longer exist (a folder takes everything under it along). A row whose file is still
     * there is never touched, because deleting a MediaStore row deletes its file too.
     */
    fun remove(paths: Collection<String>) {
        val c = ctx ?: return
        for (p in paths) {
            if (File(p).exists()) continue
            try { c.contentResolver.delete(uri, "$DATA=? OR $DATA LIKE ? ESCAPE '\\'", arrayOf(p, esc(p.trimEnd('/')) + "/%")) } catch (_: Throwable) { }
        }
        onIndexed?.invoke()
    }
    fun remove(p: String) = remove(listOf(p))
}
