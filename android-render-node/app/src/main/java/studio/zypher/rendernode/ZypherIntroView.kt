package studio.zypher.rendernode

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.os.SystemClock
import android.util.Log
import android.view.View
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/**
 * Lightweight native Zypher cold-start ident. Drawn with Canvas; no video, network,
 * model loading, or background worker is required. Tap anywhere to skip.
 */
internal class ZypherIntroView(context: Context, private val onFinished: () -> Unit) : View(context) {
    private val startedAt = SystemClock.uptimeMillis()
    private val durationMs = 3_600L
    private val violet = Color.rgb(167, 112, 255)
    private val bright = Color.rgb(220, 198, 255)
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private var finished = false
    private var finishPosted = false

    init {
        setBackgroundColor(Color.rgb(7, 9, 17))
        isClickable = true
        setOnClickListener { finishNow() }
    }

    private fun finishNow() {
        if (finished) return
        finished = true
        onFinished()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (finished || !isAttachedToWindow) return
        try {
            drawIntroFrame(canvas)
        } catch (error: RuntimeException) {
            Log.e("ZAIpherIntro", "Intro rendering failed; safely skipping to dashboard.", error)
            if (!finishPosted) {
                finishPosted = true
                post { finishNow() }
            }
        }
    }

    private fun drawIntroFrame(canvas: Canvas) {
        if (finished) return
        val elapsed = SystemClock.uptimeMillis() - startedAt
        val t = (elapsed.toFloat() / durationMs).coerceIn(0f, 1f)
        val w = width.toFloat()
        val h = height.toFloat()
        val cx = w * 0.5f
        val cy = h * 0.46f
        val scale = min(w, h)
        canvas.drawColor(Color.rgb(7, 9, 17))

        // Subtle HUD rings establish the JARVIS-like holographic language.
        val ringAlpha = (28 + 34 * t).toInt().coerceIn(0, 70)
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 1.2f
        paint.color = violet
        paint.alpha = ringAlpha
        for (i in 0..2) {
            val radius = scale * (0.17f + i * 0.055f)
            canvas.drawCircle(cx, cy, radius, paint)
        }
        val rotation = elapsed * 0.00022f
        for (i in 0..3) {
            val angle = rotation + i * Math.PI.toFloat() / 2f
            val radius = scale * 0.28f
            val x = cx + cos(angle) * radius
            val y = cy + sin(angle) * radius
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = 2f
            paint.alpha = 100
            canvas.drawCircle(x, y, scale * 0.012f, paint)
        }

        // Wordmark resolves from light, then breaks apart as the neural mesh forms.
        val titleAlpha = (255f * (1f - ((t - 0.34f) / 0.22f).coerceIn(0f, 1f))).toInt()
        if (t < 0.62f) {
            paint.style = Paint.Style.FILL
            paint.typeface = Typeface.create("sans-serif-light", Typeface.NORMAL)
            paint.textAlign = Paint.Align.CENTER
            paint.textSize = scale * 0.105f
            paint.color = bright
            paint.alpha = titleAlpha
            canvas.drawText("ZAIpher", cx, cy + scale * 0.035f, paint)
            paint.textSize = scale * 0.022f
            paint.letterSpacingCompat()
            paint.color = violet
            paint.alpha = (titleAlpha * 0.72f).toInt()
            canvas.drawText("ARTIFICIAL INTELLIGENCE", cx, cy + scale * 0.09f, paint)
        }

        // Deterministic orbital nodes and links: cheap to render and stable on-device.
        val reveal = ((t - 0.22f) / 0.48f).coerceIn(0f, 1f)
        val nodes = ArrayList<Pair<Float, Float>>(36)
        for (i in 0 until 36) {
            val band = i % 3
            val angle = i * 2.39996f + rotation * (1f + band * 0.18f)
            val radius = scale * (0.055f + ((i * 17) % 29) / 100f) * reveal
            val wobble = sin(elapsed * 0.0012f + i) * scale * 0.004f
            nodes += (cx + cos(angle) * radius + wobble) to
                (cy + sin(angle) * radius * 0.72f)
        }
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = maxOf(1f, scale * 0.0018f)
        for (i in nodes.indices) {
            for (j in i + 1 until nodes.size) {
                val a = nodes[i]
                val b = nodes[j]
                val dx = a.first - b.first
                val dy = a.second - b.second
                val distance = kotlin.math.sqrt(dx * dx + dy * dy)
                if (distance < scale * 0.145f) {
                    paint.color = violet
                    paint.alpha = ((1f - distance / (scale * 0.145f)) * 92f * reveal).toInt()
                    canvas.drawLine(a.first, a.second, b.first, b.second, paint)
                }
            }
        }
        paint.style = Paint.Style.FILL
        for (i in nodes.indices) {
            val p = nodes[i]
            paint.color = if (i % 5 == 0) bright else violet
            paint.alpha = (210f * reveal).toInt()
            canvas.drawCircle(p.first, p.second, scale * if (i % 5 == 0) 0.006f else 0.0035f, paint)
        }
        paint.color = bright
        paint.alpha = (230f * reveal).toInt()
        canvas.drawCircle(cx, cy, scale * (0.009f + 0.002f * sin(elapsed * 0.004f)), paint)

        paint.textAlign = Paint.Align.CENTER
        paint.typeface = Typeface.create("sans-serif", Typeface.NORMAL)
        paint.textSize = scale * 0.023f
        paint.color = bright
        paint.alpha = (170f * reveal).toInt()
        canvas.drawText("NEURAL SYSTEM ONLINE", cx, h * 0.78f, paint)

        if (t >= 1f) {
            if (!finishPosted) {
                finishPosted = true
                // Never remove a View from the hierarchy while Android is drawing it.
                post { finishNow() }
            }
        } else {
            postInvalidateOnAnimation()
        }
    }

    override fun onDetachedFromWindow() {
        finished = true
        super.onDetachedFromWindow()
    }

    // Kept as a no-op for API compatibility across the app's supported Android versions.
    private fun Paint.letterSpacingCompat() = Unit
}
