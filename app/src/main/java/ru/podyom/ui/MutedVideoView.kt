package ru.podyom.ui

import android.content.Context
import android.graphics.Matrix
import android.graphics.SurfaceTexture
import android.media.MediaPlayer
import android.net.Uri
import android.os.Handler
import android.os.HandlerThread
import android.view.Surface
import android.view.TextureView

/** The decoder has its own looper. Even opening a slow document provider cannot block alarm audio. */
internal class MutedVideoView(context: Context, private val uri: Uri, private var fit: Boolean,
    private val unavailable: () -> Unit) : TextureView(context), TextureView.SurfaceTextureListener {
    private val cancellation = android.os.CancellationSignal()
    private val worker = lazy { HandlerThread("alarm-video").apply { start() } }
    private val decoderHandler by lazy { Handler(worker.value.looper) }
    private var player: MediaPlayer? = null // worker thread only
    private var videoWidth = 0
    private var videoHeight = 0
    @Volatile private var closed = false
    init { surfaceTextureListener = this; isOpaque = false }

    override fun onSurfaceTextureAvailable(texture: SurfaceTexture, width: Int, height: Int) {
        if (closed) return
        decoderHandler.post {
            if (closed) return@post
            var surface: Surface? = null
            try {
                surface = Surface(texture)
                val decoder = MediaPlayer()
                player = decoder
                decoder.setSurface(surface)
                decoder.setVolume(0f, 0f)
                decoder.isLooping = true
                decoder.setOnErrorListener { failed, _, _ ->
                    if (player === failed) reportFailure()
                    true
                }
                decoder.setOnPreparedListener { prepared ->
                    if (closed || player !== prepared) return@setOnPreparedListener
                    try {
                        val w = prepared.videoWidth
                        val h = prepared.videoHeight
                        post { videoWidth = w; videoHeight = h; resize() }
                        prepared.start()
                    } catch (_: IllegalStateException) {
                        reportFailure()
                    }
                }
                context.contentResolver.openAssetFileDescriptor(uri, "r", cancellation)!!.use { file ->
                    if (file.declaredLength < 0) decoder.setDataSource(file.fileDescriptor)
                    else decoder.setDataSource(file.fileDescriptor, file.startOffset, file.declaredLength)
                }
                if (!closed) decoder.prepareAsync()
            } catch (_: Exception) { reportFailure() }
            finally { surface?.release() }
        }
    }

    private fun reportFailure() {
        releaseDecoder()
        post { if (!closed) unavailable() }
    }

    private fun releaseDecoder() {
        val decoder = player
        player = null
        decoder?.let { runCatching { it.release() } }
    }

    fun setFit(value: Boolean) {
        if (fit == value) return
        fit = value
        resize()
    }

    private fun resize() {
        if (minOf(videoWidth, videoHeight, width, height) <= 0) return
        val sx = width.toFloat() / videoWidth
        val sy = height.toFloat() / videoHeight
        val scale = if (fit) minOf(sx, sy) else maxOf(sx, sy)
        setTransform(Matrix().apply { setScale(scale / sx, scale / sy, width / 2f, height / 2f) })
    }

    override fun onSurfaceTextureSizeChanged(texture: SurfaceTexture, width: Int, height: Int) = resize()
    override fun onSurfaceTextureUpdated(texture: SurfaceTexture) = Unit
    override fun onSurfaceTextureDestroyed(texture: SurfaceTexture): Boolean {
        if (closed) return true
        decoderHandler.post { try { releaseDecoder() } finally { texture.release() } }
        return false
    }
    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        close()
    }

    fun close() {
        if (closed) return
        closed = true
        cancellation.cancel()
        if (worker.isInitialized()) {
            decoderHandler.post { try { releaseDecoder() } finally { worker.value.quitSafely() } }
        }
    }
}
