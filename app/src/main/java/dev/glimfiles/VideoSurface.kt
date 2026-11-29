package dev.glimfiles

import android.content.Context
import android.graphics.SurfaceTexture
import android.media.MediaPlayer
import android.view.Surface
import android.view.TextureView
import kotlin.math.min

/**
 * Drop-in replacement for VideoView built on a TextureView.
 *
 * VideoView renders into a SurfaceView, which lives in its own window layer: the liquid-glass bars can't sample it, so they came out as
 * flat grey slabs over the video. A TextureView is composited like any normal view, so the glass blurs and refracts the live frames.
 */
class TextureVideoView(ctx: Context) : TextureView(ctx), TextureView.SurfaceTextureListener {
    private var mp: MediaPlayer? = null
    private var path: String? = null
    private var surface: Surface? = null
    private var vw = 0
    private var vh = 0
    private var ready = false
    private var onPrepared: MediaPlayer.OnPreparedListener? = null
    private var onDone: MediaPlayer.OnCompletionListener? = null
    private var onError: MediaPlayer.OnErrorListener? = null

    init { surfaceTextureListener = this }

    fun setVideoPath(p: String) { path = p; open() }
    fun setOnPreparedListener(l: MediaPlayer.OnPreparedListener) { onPrepared = l }
    fun setOnCompletionListener(l: MediaPlayer.OnCompletionListener) { onDone = l }
    fun setOnErrorListener(l: MediaPlayer.OnErrorListener) { onError = l }

    val duration: Int get() = if (ready) safe { mp?.duration } ?: 0 else 0
    val currentPosition: Int get() = if (ready) safe { mp?.currentPosition } ?: 0 else 0
    val isPlaying: Boolean get() = ready && (safe { mp?.isPlaying } ?: false)
    fun start() { if (ready) safe { mp?.start() } }
    fun pause() { if (ready) safe { mp?.pause() } }
    fun seekTo(ms: Int) { if (ready) safe { mp?.seekTo(ms) } }

    private inline fun <T> safe(f: () -> T?): T? = try { f() } catch (_: IllegalStateException) { null }

    private fun open() {
        val p = path ?: return
        val s = surface ?: return                       // not ready yet: onSurfaceTextureAvailable calls this again
        release()
        val m = MediaPlayer()
        mp = m
        try {
            m.setSurface(s)
            m.setDataSource(p)
            m.setOnVideoSizeChangedListener { _, w, h -> if (w > 0 && h > 0 && (w != vw || h != vh)) { vw = w; vh = h; requestLayout() } }
            m.setOnPreparedListener { ready = true; onPrepared?.onPrepared(it) }
            m.setOnCompletionListener { onDone?.onCompletion(it) }
            m.setOnErrorListener { a, w, e -> onError?.onError(a, w, e) ?: false }
            m.prepareAsync()
        } catch (_: Throwable) {
            onError?.onError(m, MediaPlayer.MEDIA_ERROR_UNKNOWN, 0)
        }
    }

    private fun release() {
        ready = false
        mp?.let { try { it.release() } catch (_: Throwable) { } }
        mp = null
    }

    /** Letterbox: the video keeps its aspect ratio inside whatever space the parent gives. */
    override fun onMeasure(widthSpec: Int, heightSpec: Int) {
        val w = MeasureSpec.getSize(widthSpec); val h = MeasureSpec.getSize(heightSpec)
        if (vw > 0 && vh > 0 && w > 1 && h > 1) {
            val k = min(w / vw.toFloat(), h / vh.toFloat())
            setMeasuredDimension((vw * k).toInt(), (vh * k).toInt())
        } else setMeasuredDimension(w, h)
    }

    override fun onSurfaceTextureAvailable(st: SurfaceTexture, w: Int, h: Int) {
        surface = Surface(st)
        val m = mp
        if (m != null) try { m.setSurface(surface) } catch (_: Throwable) { } else open()
    }
    override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, w: Int, h: Int) {}
    override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean {
        try { mp?.setSurface(null) } catch (_: Throwable) { }
        surface?.release(); surface = null
        return true
    }
    override fun onSurfaceTextureUpdated(st: SurfaceTexture) {}

    override fun onDetachedFromWindow() { release(); super.onDetachedFromWindow() }
}
