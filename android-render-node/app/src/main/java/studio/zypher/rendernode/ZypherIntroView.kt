package studio.zypher.rendernode

import android.content.Context
import android.graphics.Color
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView

/**
 * Full-screen playback of the user's original packaged ZAIpher intro MP4.
 * Media3 renders H.264 video using PlayerView's supported default video surface
 * and plays the AAC soundtrack from the same file. Guarded timeouts and
 * tap-to-skip ensure a decoder problem can never strand the dashboard.
 */
internal class ZypherIntroView(
    context: Context,
    private val onFirstFrame: () -> Unit = {},
    private val onFinished: () -> Unit
) : FrameLayout(context) {

    private val mainHandler = Handler(Looper.getMainLooper())
    private var finished = false
    private var firstFrameHandled = false
    private var player: ExoPlayer? = null

    private val playerView = PlayerView(context).apply {
        useController = false
        resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
        setShutterBackgroundColor(Color.rgb(5, 7, 16))
        setKeepContentOnPlayerReset(true)
        setBackgroundColor(Color.rgb(5, 7, 16))
        isClickable = true
    }

    private val startupTimeout = Runnable {
        Log.e(TAG, "Original MP4 did not become ready in time; opening dashboard.")
        finishNow()
    }
    private var playbackTimeout: Runnable? = null

    init {
        setBackgroundColor(Color.rgb(5, 7, 16))
        isClickable = true
        isFocusable = true
        addView(playerView, LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT
        ))
        setOnClickListener { finishNow() }
        playerView.setOnClickListener { finishNow() }
        mainHandler.postDelayed(startupTimeout, STARTUP_TIMEOUT_MS)
        startOriginalMp4(context)
    }

    private fun startOriginalMp4(context: Context) {
        try {
            val exoPlayer = ExoPlayer.Builder(context.applicationContext).build()
            player = exoPlayer
            playerView.player = exoPlayer

            exoPlayer.addListener(object : Player.Listener {
                override fun onPlaybackStateChanged(playbackState: Int) {
                    when (playbackState) {
                        Player.STATE_READY -> {
                            if (finished) return
                            mainHandler.removeCallbacks(startupTimeout)
                            val durationMs = exoPlayer.duration
                                .takeIf { it > 0L && it != androidx.media3.common.C.TIME_UNSET }
                                ?: UNKNOWN_DURATION_MS
                            playbackTimeout?.let(mainHandler::removeCallbacks)
                            playbackTimeout = Runnable {
                                if (!finished) {
                                    Log.w(TAG, "MP4 playback completion fallback reached.")
                                    finishNow()
                                }
                            }
                            mainHandler.postDelayed(playbackTimeout!!, durationMs + COMPLETION_GRACE_MS)
                            exoPlayer.playWhenReady = true
                            Log.i(TAG, "Original MP4 ready; playback started. Duration ms=" + durationMs)
                        }
                        Player.STATE_ENDED -> finishNow()
                    }
                }

                override fun onRenderedFirstFrame() {
                    Log.i(TAG, "Original MP4 first video frame rendered.")
                    if (!firstFrameHandled) {
                        firstFrameHandled = true
                        onFirstFrame()
                    }
                }

                override fun onPlayerError(error: PlaybackException) {
                    Log.e(TAG, "Original MP4 playback failed.", error)
                    finishNow()
                }
            })

            val uri = Uri.parse("android.resource://" + context.packageName + "/" + R.raw.zaipher_intro2)
            exoPlayer.setMediaItem(MediaItem.fromUri(uri))
            exoPlayer.prepare()
            exoPlayer.playWhenReady = true
        } catch (error: Throwable) {
            Log.e(TAG, "Unable to initialize Media3 playback for the original MP4.", error)
            finishNow()
        }
    }

    private fun finishNow() {
        if (finished) return
        finished = true
        mainHandler.removeCallbacks(startupTimeout)
        playbackTimeout?.let(mainHandler::removeCallbacks)
        releasePlayer()
        onFinished()
    }

    private fun releasePlayer() {
        playerView.player = null
        player?.let { active ->
            runCatching { active.stop() }
            runCatching { active.release() }
        }
        player = null
    }

    override fun onDetachedFromWindow() {
        mainHandler.removeCallbacks(startupTimeout)
        playbackTimeout?.let(mainHandler::removeCallbacks)
        releasePlayer()
        super.onDetachedFromWindow()
    }

    private companion object {
        const val TAG = "ZAIpherIntro"
        const val STARTUP_TIMEOUT_MS = 20_000L
        const val COMPLETION_GRACE_MS = 5_000L
        const val UNKNOWN_DURATION_MS = 60_000L
    }
}
