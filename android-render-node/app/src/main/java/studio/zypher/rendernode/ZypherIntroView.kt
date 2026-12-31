package studio.zypher.rendernode

import android.content.Context
import android.graphics.Color
import android.graphics.SurfaceTexture
import android.media.MediaPlayer
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.Surface
import android.view.TextureView
import android.view.ViewGroup
import android.widget.FrameLayout

/** Full-screen local intro rendered through a composited TextureView surface. */
internal class ZypherIntroView(context: Context, private val onFinished: () -> Unit) : FrameLayout(context), TextureView.SurfaceTextureListener {
    private val textureView = TextureView(context)
    private val mainHandler = Handler(Looper.getMainLooper())
    private var mediaPlayer: MediaPlayer? = null
    private var videoSurface: Surface? = null
    private var finished = false

    private val playbackTimeout = Runnable {
        Log.w(TAG, "Intro playback timed out; opening dashboard.")
        finishNow()
    }

    init {
        setBackgroundColor(Color.rgb(5, 7, 16))
        isClickable = true
        isFocusable = true
        textureView.setBackgroundColor(Color.rgb(5, 7, 16))
        textureView.isOpaque = false
        textureView.surfaceTextureListener = this
        textureView.setOnClickListener { finishNow() }
        setOnClickListener { finishNow() }
        addView(textureView, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        mainHandler.postDelayed(playbackTimeout, STARTUP_TIMEOUT_MS)
    }

    override fun onSurfaceTextureAvailable(surfaceTexture: SurfaceTexture, width: Int, height: Int) {
        if (finished || mediaPlayer != null) return
        val surface = Surface(surfaceTexture)
        videoSurface = surface
        try {
            val player = MediaPlayer()
            mediaPlayer = player
            player.setSurface(surface)
            player.setVideoScalingMode(MediaPlayer.VIDEO_SCALING_MODE_SCALE_TO_FIT)
            player.setOnPreparedListener { preparedPlayer ->
                if (finished) return@setOnPreparedListener
                preparedPlayer.isLooping = false
                preparedPlayer.setVolume(1f, 1f)
                preparedPlayer.setScreenOnWhilePlaying(true)
                mainHandler.removeCallbacks(playbackTimeout)
                val durationMs = preparedPlayer.duration.takeIf { it > 0 }?.toLong()
                mainHandler.postDelayed(playbackTimeout, durationMs?.plus(PLAYBACK_COMPLETION_GRACE_MS) ?: UNKNOWN_DURATION_TIMEOUT_MS)
                try {
                    preparedPlayer.start()
                    Log.i(TAG, "Intro video playback started (${durationMs ?: -1} ms).")
                } catch (error: Throwable) {
                    Log.e(TAG, "Unable to start intro video.", error)
                    finishNow()
                }
            }
            player.setOnCompletionListener { finishNow() }
            player.setOnErrorListener { _, what, extra ->
                Log.e(TAG, "Intro video decode/render failed (what=$what, extra=$extra).")
                finishNow()
                true
            }
            resources.openRawResourceFd(R.raw.zaipher_intro).use { descriptor ->
                player.setDataSource(descriptor.fileDescriptor, descriptor.startOffset, descriptor.length)
            }
            player.prepareAsync()
        } catch (error: Throwable) {
            Log.e(TAG, "Unable to prepare packaged intro video.", error)
            finishNow()
        }
    }

    override fun onSurfaceTextureSizeChanged(surface: SurfaceTexture, width: Int, height: Int) = Unit
    override fun onSurfaceTextureUpdated(surface: SurfaceTexture) = Unit
    override fun onSurfaceTextureDestroyed(surfaceTexture: SurfaceTexture): Boolean {
        releasePlayer()
        return true
    }

    private fun finishNow() {
        if (finished) return
        finished = true
        mainHandler.removeCallbacks(playbackTimeout)
        releasePlayer()
        onFinished()
    }

    private fun releasePlayer() {
        runCatching { mediaPlayer?.setOnPreparedListener(null) }
        runCatching { mediaPlayer?.setOnCompletionListener(null) }
        runCatching { mediaPlayer?.setOnErrorListener(null) }
        runCatching { mediaPlayer?.stop() }
        runCatching { mediaPlayer?.release() }
        mediaPlayer = null
        runCatching { videoSurface?.release() }
        videoSurface = null
    }

    override fun onDetachedFromWindow() {
        mainHandler.removeCallbacks(playbackTimeout)
        releasePlayer()
        super.onDetachedFromWindow()
    }

    private companion object {
        const val TAG = "ZAIpherIntro"
        const val STARTUP_TIMEOUT_MS = 20_000L
        const val PLAYBACK_COMPLETION_GRACE_MS = 10_000L
        const val UNKNOWN_DURATION_TIMEOUT_MS = 60_000L
    }
}
