package studio.zypher.rendernode

import android.content.Context
import android.graphics.Color
import android.media.MediaPlayer
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.VideoView

/**
 * Full-screen, local ZAIpher startup ident.
 *
 * The MP4 is packaged in res/raw, so playback has no network or external-file dependency.
 * Tapping the intro skips directly to the dashboard. Completion and decoder failures
 * also leave the intro safely. The fallback timeout is based on the actual video duration
 * so longer intro clips are not cut off by a fixed short timeout.
 */
internal class ZypherIntroView(
    context: Context,
    private val onFinished: () -> Unit
) : FrameLayout(context) {

    private val videoView = VideoView(context)
    private val mainHandler = Handler(Looper.getMainLooper())
    private var finished = false

    private val playbackTimeout = Runnable {
        Log.w(TAG, "Intro playback timed out; opening dashboard.")
        finishNow()
    }

    init {
        setBackgroundColor(Color.rgb(5, 7, 16))
        isClickable = true
        isFocusable = true

        videoView.setBackgroundColor(Color.rgb(5, 7, 16))
        videoView.setOnPreparedListener { player: MediaPlayer ->
            player.isLooping = false
            player.setVolume(1f, 1f)

            // Replace the startup fallback with a duration-aware playback fallback.
            mainHandler.removeCallbacks(playbackTimeout)
            val durationMs = player.duration.takeIf { it > 0 }?.toLong()
            val timeoutMs = durationMs?.plus(PLAYBACK_COMPLETION_GRACE_MS)
                ?: UNKNOWN_DURATION_TIMEOUT_MS
            mainHandler.postDelayed(playbackTimeout, timeoutMs)

            if (!finished) videoView.start()
        }
        videoView.setOnCompletionListener {
            finishNow()
        }
        videoView.setOnErrorListener { _, what, extra ->
            Log.e(TAG, "Unable to play packaged intro (what=$what, extra=$extra); opening dashboard.")
            finishNow()
            true
        }
        videoView.setOnClickListener { finishNow() }
        setOnClickListener { finishNow() }

        addView(
            videoView,
            LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        )

        // Protect against a decoder that never reports onPrepared.
        mainHandler.postDelayed(playbackTimeout, STARTUP_TIMEOUT_MS)
        val videoUri = Uri.parse("android.resource://${context.packageName}/${R.raw.zaipher_intro}")
        videoView.setVideoURI(videoUri)
    }

    private fun finishNow() {
        if (finished) return
        finished = true
        mainHandler.removeCallbacks(playbackTimeout)
        runCatching { videoView.stopPlayback() }
        onFinished()
    }

    override fun onDetachedFromWindow() {
        mainHandler.removeCallbacks(playbackTimeout)
        runCatching { videoView.stopPlayback() }
        super.onDetachedFromWindow()
    }

    private companion object {
        const val TAG = "ZAIpherIntro"
        const val STARTUP_TIMEOUT_MS = 20_000L
        const val PLAYBACK_COMPLETION_GRACE_MS = 10_000L
        const val UNKNOWN_DURATION_TIMEOUT_MS = 60_000L
    }
}
