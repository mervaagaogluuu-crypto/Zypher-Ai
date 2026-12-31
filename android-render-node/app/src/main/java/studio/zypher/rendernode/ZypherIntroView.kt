package studio.zypher.rendernode

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Shader
import android.graphics.Typeface
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * Native, GPU-accelerated Canvas startup ident.
 *
 * No video decoder, SurfaceView or TextureView is involved: the intro is drawn
 * directly by Android and therefore cannot hold the dashboard behind a failed
 * media surface. Tap-to-skip and a hard timeout always lead to the dashboard.
 */
internal class ZypherIntroView(
    context: Context,
    private val onFinished: () -> Unit
) : FrameLayout(context) {

    private val mainHandler = Handler(Looper.getMainLooper())
    private val startedAt = SystemClock.uptimeMillis()
    private var finished = false
    private val animation = IntroCanvas(context) {
        finishNow()
    }

    private val fallback = Runnable { finishNow() }

    init {
        setBackgroundColor(Color.rgb(3, 4, 12))
        isClickable = true
        isFocusable = true
        addView(animation, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        setOnClickListener { finishNow() }
        mainHandler.postDelayed(fallback, TOTAL_DURATION_MS + 1_500L)
    }

    private fun finishNow() {
        if (finished) return
        finished = true
        mainHandler.removeCallbacks(fallback)
        animation.stop()
        onFinished()
    }

    override fun onDetachedFromWindow() {
        mainHandler.removeCallbacks(fallback)
        animation.stop()
        super.onDetachedFromWindow()
    }

    private companion object {
        const val TOTAL_DURATION_MS = 8_600L
    }

    private class IntroCanvas(
        context: Context,
        private val onComplete: () -> Unit
    ) : View(context) {
        private val start = SystemClock.uptimeMillis()
        private var stopped = false
        private val violet = Color.rgb(157, 83, 255)
        private val ice = Color.rgb(205, 190, 255)
        private val backgroundPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
        }
        private val nodePaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val titlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textAlign = Paint.Align.CENTER
            typeface = Typeface.create("sans-serif", Typeface.BOLD)
            letterSpacingCompat()
        }
        private val subtitlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = ice
            textAlign = Paint.Align.CENTER
            textSize = 10f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        }
        private val progressPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeWidth = 2.2f
        }
        private val points = Array(48) { index ->
            val a = index * 2.3999632
            val radius = 0.22 + ((index * 37) % 71) / 100.0
            doubleArrayOf(cos(a) * radius, sin(a) * radius, ((index * 13) % 17) / 17.0)
        }
        private var centerX = 0f
        private var centerY = 0f
        private var scale = 1f
        private var halo: RadialGradient? = null

        init {
            setLayerType(View.LAYER_TYPE_HARDWARE, null)
            isClickable = true
        }

        private fun Paint.letterSpacingCompat() {
            textSize = 43f
        }

        override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
            centerX = w * 0.5f
            centerY = h * 0.46f
            scale = min(w / 390f, h / 780f).coerceIn(0.72f, 1.35f)
            halo = RadialGradient(
                centerX, centerY, min(w, h) * 0.48f,
                intArrayOf(0x443f1680, 0x22150b36, 0x0003040c),
                floatArrayOf(0f, 0.48f, 1f), Shader.TileMode.CLAMP
            )
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            if (stopped) return
            val elapsed = (SystemClock.uptimeMillis() - start).coerceAtLeast(0L)
            val t = (elapsed / 8_600f).coerceIn(0f, 1f)
            drawBackground(canvas, t)
            drawNetwork(canvas, t)
            drawTitle(canvas, t)
            drawProgress(canvas, t)
            if (elapsed >= 8_600L) {
                stopped = true
                onComplete()
                return
            }
            postInvalidateOnAnimation()
        }

        private fun drawBackground(canvas: Canvas, t: Float) {
            canvas.drawColor(Color.rgb(3, 4, 12))
            halo?.let {
                backgroundPaint.shader = it
                canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), backgroundPaint)
                backgroundPaint.shader = null
            }
            val pulse = 0.5f + 0.5f * sin(t * PI * 5.0).toFloat()
            for (i in 0 until 54) {
                val x = ((i * 97) % 389) / 389f * width
                val y = ((i * 173 + 31) % 787) / 787f * height
                val alpha = (22 + pulse * 38 + (i % 4) * 7).toInt().coerceIn(0, 90)
                nodePaint.color = Color.argb(alpha, 174, 143, 255)
                canvas.drawCircle(x, y, (0.7f + (i % 3) * 0.35f) * scale, nodePaint)
            }
        }

        private fun drawNetwork(canvas: Canvas, t: Float) {
            val reveal = ((t - 0.20f) / 0.62f).coerceIn(0f, 1f)
            val pulse = 0.72f + 0.28f * sin(t * PI * 8.0).toFloat()
            val radius = min(width, height) * 0.30f * scale
            val projected = Array(points.size) { index ->
                val p = points[index]
                val rotation = t * 1.35f + p[2] * 1.7
                val x = (p[0] * cos(rotation) - p[1] * sin(rotation)).toFloat()
                val y = (p[0] * sin(rotation) + p[1] * cos(rotation)).toFloat()
                floatArrayOf(centerX + x * radius, centerY + y * radius * 0.78f)
            }
            val alpha = (reveal * 150).toInt().coerceIn(0, 150)
            linePaint.color = Color.argb(alpha, 137, 75, 255)
            linePaint.strokeWidth = 0.8f * scale
            for (i in projected.indices) {
                for (j in i + 1 until projected.size) {
                    val dx = projected[i][0] - projected[j][0]
                    val dy = projected[i][1] - projected[j][1]
                    val distance = dx * dx + dy * dy
                    if (distance < radius * radius * 0.095f) {
                        val depthAlpha = (alpha * (1f - distance / (radius * radius * 0.095f))).toInt()
                        linePaint.alpha = depthAlpha.coerceIn(0, 150)
                        canvas.drawLine(projected[i][0], projected[i][1], projected[j][0], projected[j][1], linePaint)
                    }
                }
            }
            for (i in projected.indices) {
                val p = projected[i]
                val size = (1.1f + (i % 4) * 0.42f) * scale * pulse
                nodePaint.color = Color.argb(alpha, 196, 158, 255)
                canvas.drawCircle(p[0], p[1], size * 2.8f, nodePaint)
                nodePaint.color = Color.argb((alpha + 70).coerceAtMost(230), 239, 226, 255)
                canvas.drawCircle(p[0], p[1], size, nodePaint)
            }
            val coreAlpha = (reveal * 110).toInt().coerceIn(0, 110)
            glowPaint.color = Color.argb(coreAlpha, 142, 65, 255)
            canvas.drawCircle(centerX, centerY, 8f * scale * pulse, glowPaint)
            linePaint.color = Color.argb(coreAlpha + 35, 185, 143, 255)
            linePaint.strokeWidth = 1.1f * scale
            canvas.drawCircle(centerX, centerY, (18f + pulse * 4f) * scale, linePaint)
            canvas.drawCircle(centerX, centerY, 27f * scale, linePaint)
        }

        private fun drawTitle(canvas: Canvas, t: Float) {
            val entrance = ((t - 0.05f) / 0.22f).coerceIn(0f, 1f)
            val transform = ((t - 0.42f) / 0.38f).coerceIn(0f, 1f)
            val titleAlpha = (255f * entrance * (1f - transform * 0.92f)).toInt().coerceIn(0, 255)
            val y = centerY + min(height, width) * 0.39f
            titlePaint.textSize = 43f * scale
            titlePaint.color = Color.argb(titleAlpha, 248, 245, 255)
            titlePaint.setShadowLayer(18f * scale, 0f, 0f, violet)
            canvas.drawText("Z Y P H E R", centerX, y, titlePaint)
            titlePaint.clearShadowLayer()

            val subAlpha = (220f * entrance * (1f - transform * 0.65f)).toInt().coerceIn(0, 220)
            subtitlePaint.color = Color.argb(subAlpha, 190, 166, 255)
            subtitlePaint.textSize = 9.5f * scale
            canvas.drawText("NEURAL INTELLIGENCE", centerX, y + 28f * scale, subtitlePaint)

            val networkLabelAlpha = (200f * transform).toInt().coerceIn(0, 200)
            subtitlePaint.color = Color.argb(networkLabelAlpha, 190, 166, 255)
            subtitlePaint.textSize = 9f * scale
            canvas.drawText("INITIALIZING NEURAL CORE", centerX, centerY + min(height, width) * 0.43f, subtitlePaint)
        }

        private fun drawProgress(canvas: Canvas, t: Float) {
            val y = height * 0.88f
            val widthPx = min(width * 0.48f, 190f * scale)
            val left = centerX - widthPx * 0.5f
            progressPaint.color = 0x443c2b5c
            canvas.drawLine(left, y, left + widthPx, y, progressPaint)
            progressPaint.color = Color.argb(220, 166, 112, 255)
            progressPaint.strokeWidth = 2.2f * scale
            canvas.drawLine(left, y, left + widthPx * t, y, progressPaint)
            subtitlePaint.color = 0x997d6aa8.toInt()
            subtitlePaint.textSize = 8f * scale
            canvas.drawText("SYSTEM ONLINE", centerX, y + 22f * scale, subtitlePaint)
        }

        override fun onTouchEvent(event: MotionEvent): Boolean {
            if (event.action == MotionEvent.ACTION_UP) {
                onComplete()
                return true
            }
            return true
        }

        fun stop() {
            stopped = true
            removeCallbacks(null)
        }
    }
}
