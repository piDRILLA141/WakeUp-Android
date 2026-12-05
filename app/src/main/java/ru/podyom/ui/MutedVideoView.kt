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
internal class MutedVideoView(context: Context, private val uri: Uri, private val fit: Boolean,
    private val unavailable: () -> Unit) : TextureView(context), TextureView.SurfaceTextureListener {
    private val cancellation = android.os.CancellationSignal()
    private val worker = HandlerThread("alarm-video").apply { start() }
    private val handler = Handler(worker.looper)
    private var player: MediaPlayer? = null // worker thread only
    private var videoWidth = 0
    private var videoHeight = 0
    @Volatile private var closed = false
    init { surfaceTextureListener = this; isOpaque = false }

    override fun onSurfaceTextureAvailable(texture: SurfaceTexture, width: Int, height: Int) {
        handler.post {
            if (closed) return@post
            val surface = Surface(texture)
            try {
                val decoder = MediaPlayer()
                player = decoder
                decoder.setSurface(surface)
                decoder.setVolume(0f, 0f)
                decoder.isLooping = true
                decoder.setOnErrorListener { _, _, _ -> post { if (!closed) unavailable() }; true }
                decoder.setOnPreparedListener {
                    if (!closed) {
                        val w = it.videoWidth
                        val h = it.videoHeight
                        post { videoWidth = w; videoHeight = h; resize() }
                        it.start()
                    }
                }
                context.contentResolver.openAssetFileDescriptor(uri, "r", cancellation)!!.use { file ->
                    if (file.declaredLength < 0) decoder.setDataSource(file.fileDescriptor)
                    else decoder.setDataSource(file.fileDescriptor, file.startOffset, file.declaredLength)
                }
                if (!closed) decoder.prepareAsync()
            } catch (_: Exception) { post { if (!closed) unavailable() } }
            finally { surface.release() }
        }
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
        handler.post { player?.release(); player = null; texture.release() }
        return false
    }
    fun close() {
        if (closed) return
        closed = true
        cancellation.cancel()
        handler.post { player?.release(); player = null; worker.quitSafely() }
    }
}
