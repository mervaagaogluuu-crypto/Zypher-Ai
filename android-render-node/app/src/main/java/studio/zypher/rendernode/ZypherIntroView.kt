package studio.zypher.rendernode

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PathMeasure
import android.graphics.Typeface
import android.os.SystemClock
import android.util.Log
import android.view.View
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Native, on-device ZAIpher ident. The wordmark is sampled into light particles
 * and those same particles assemble into the neural mesh. No media or model load.
 */
internal class ZypherIntroView(context: Context, private val onFinished: () -> Unit) : View(context) {
    private data class Particle(
        val fromX: Float,
        val fromY: Float,
        val toX: Float,
        val toY: Float,
        val phase: Float,
        val radius: Float
    )

    private data class Node(val x: Float, val y: Float, val depth: Float)

    private val startedAt = SystemClock.uptimeMillis()
    private val durationMs = 8_600L
    private val background = Color.rgb(5, 7, 16)
    private val violet = Color.rgb(142, 82, 255)
    private val electric = Color.rgb(190, 130, 255)
    private val ice = Color.rgb(115, 224, 255)
    private val white = Color.rgb(242, 235, 255)
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private var finished = false
    private var finishPosted = false
    private var particles: List<Particle> = emptyList()
    private var nodes: List<Node> = emptyList()
    private val introAudio = ZypherIntroAudio()

    init {
        setBackgroundColor(background)
        isClickable = true
        setOnClickListener { finishNow() }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        introAudio.start()
    }

    private fun finishNow() {
        if (finished) return
        finished = true
        introAudio.stop()
        onFinished()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w > 0 && h > 0) buildMorphGeometry(w.toFloat(), h.toFloat())
    }

    private fun buildMorphGeometry(w: Float, h: Float) {
        val scale = min(w, h)
        val cx = w * 0.5f
        val cy = h * 0.445f
        val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = Typeface.create("sans-serif-black", Typeface.BOLD_ITALIC)
            textSize = scale * 0.145f
            textAlign = Paint.Align.LEFT
        }
        val word = "ZAIpher"
        val left = (w - textPaint.measureText(word)) * 0.5f
        val baseline = cy + scale * 0.035f
        val outline = Path()
        textPaint.getTextPath(word, 0, word.length, left, baseline, outline)

        val sampled = ArrayList<Pair<Float, Float>>(180)
        val measure = PathMeasure(outline, false)
        do {
            val length = measure.length
            if (length > 0f) {
                val count = max(8, (length / max(5f, scale * 0.008f)).toInt())
                val position = FloatArray(2)
                val tangent = FloatArray(2)
                for (step in 0..count) {
                    if (measure.getPosTan(length * step / count.toFloat(), position, tangent)) {
                        sampled += position[0] to position[1]
                    }
                }
            }
        } while (measure.nextContour())

        val nodeList = ArrayList<Node>(64)
        val nodeCount = 64
        for (i in 0 until nodeCount) {
            val z = 1f - 2f * (i + 0.5f) / nodeCount
            val radial = sqrt(max(0f, 1f - z * z))
            val angle = i * 2.3999632f
            val depth = (z + 1f) * 0.5f
            val perspective = 0.82f + depth * 0.25f
            nodeList += Node(
                cx + cos(angle) * radial * scale * 0.205f * perspective,
                cy + sin(angle) * radial * scale * 0.155f * perspective,
                depth
            )
        }
        nodes = nodeList

        if (sampled.isEmpty()) {
            particles = emptyList()
            return
        }
        val particleCount = 176
        particles = (0 until particleCount).map { i ->
            val start = sampled[(i * sampled.size / particleCount).coerceIn(0, sampled.lastIndex)]
            val target = nodeList[(i * 37 + i / 3) % nodeList.size]
            val spread = ((i * 13) % 17 - 8) * scale * 0.0012f
            Particle(
                fromX = start.first,
                fromY = start.second,
                toX = target.x + spread,
                toY = target.y - spread * 0.55f,
                phase = (i % 19) / 19f,
                radius = scale * (0.0017f + (i % 4) * 0.00055f)
            )
        }
    }

    private fun smooth(value: Float): Float {
        val x = value.coerceIn(0f, 1f)
        return x * x * (3f - 2f * x)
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
        val scale = min(w, h)
        val cx = w * 0.5f
        val cy = h * 0.445f
        canvas.drawColor(background)

        // Matrix rain fades as the custom wordmark resolves from the code.
        val matrixFade = (1f - smooth((t - 0.19f) / 0.13f)).coerceIn(0f, 1f)
        if (matrixFade > 0f) {
            val glyphs = "01アイウエオカキクケコサシスセソ"
            val columns = (w / max(15f, scale * 0.035f)).toInt().coerceIn(12, 42)
            paint.style = Paint.Style.FILL
            paint.typeface = Typeface.create("monospace", Typeface.BOLD)
            paint.textSize = max(10f, scale * 0.018f)
            for (column in 0 until columns) {
                val x = w * (column + 0.5f) / columns
                val stream = (elapsed * (0.00030f + (column % 5) * 0.000035f) + column * 0.173f) % 1.22f
                for (row in 0 until 13) {
                    val y = (stream * h) - row * paint.textSize * 1.35f
                    if (y < -paint.textSize || y > h + paint.textSize) continue
                    val glyphIndex = (column * 7 + row * 11 + (elapsed / 170L).toInt()) % glyphs.length
                    paint.color = if ((column + row) % 7 == 0) ice else violet
                    paint.alpha = (matrixFade * (18 + (12 - row).coerceAtLeast(0) * 7)).toInt().coerceIn(0, 150)
                    canvas.drawText(glyphs[glyphIndex].toString(), x, y, paint)
                }
            }
        }

        // Push the camera into the red neural core before the real dashboard opens.
        val cameraZoom = 1f + smooth((t - 0.88f) / 0.12f) * 10.5f
        canvas.save()
        canvas.scale(cameraZoom, cameraZoom, cx, cy)

        // Holographic reticle and rotating segmented orbital rings.
        val orbit = elapsed * 0.00019f
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = max(1f, scale * 0.0014f)
        paint.color = violet
        paint.alpha = (22f + 32f * smooth(t * 1.8f)).toInt()
        for (ring in 0..3) {
            val radius = scale * (0.19f + ring * 0.052f)
            canvas.drawCircle(cx, cy, radius, paint)
        }
        for (segment in 0..2) {
            val radius = scale * (0.235f + segment * 0.045f)
            paint.color = if (segment == 1) ice else electric
            paint.alpha = 125
            paint.strokeWidth = max(1.5f, scale * 0.0025f)
            canvas.drawArc(
                cx - radius, cy - radius * 0.72f,
                cx + radius, cy + radius * 0.72f,
                orbit * (if (segment % 2 == 0) 1f else -0.75f) * 57.2958f + segment * 83f,
                42f + segment * 13f, false, paint
            )
        }

        // A scanning beam gives the logo reveal a little more energy.
        val scan = ((elapsed % 1450L) / 1450f)
        val scanY = h * (0.27f + scan * 0.43f)
        paint.color = ice
        paint.alpha = 35
        paint.strokeWidth = max(1f, scale * 0.001f)
        canvas.drawLine(w * 0.12f, scanY, w * 0.88f, scanY, paint)

        val titleReveal = smooth((t - 0.12f) / 0.18f)
        val morph = smooth((t - 0.32f) / 0.20f)
        val networkReveal = smooth((t - 0.48f) / 0.25f)
        val redCoreReveal = smooth((t - 0.68f) / 0.18f)

        // Wordmark glows, then fades as its actual letter contours become particles.
        if (morph < 0.995f) {
            val titleAlpha = (255f * titleReveal * (1f - morph * 0.96f)).toInt().coerceIn(0, 255)
            paint.style = Paint.Style.FILL
            paint.typeface = Typeface.create("sans-serif-black", Typeface.BOLD_ITALIC)
            paint.textAlign = Paint.Align.CENTER
            paint.textSize = scale * 0.145f
            paint.color = violet
            paint.alpha = (titleAlpha * 0.34f).toInt()
            canvas.drawText("ZAIpher", cx, cy + scale * 0.035f, paint)
            val glitch = sin(elapsed * 0.031f) * scale * 0.0022f
            paint.color = ice
            paint.alpha = (titleAlpha * 0.42f).toInt()
            canvas.drawText("ZAIpher", cx + glitch, cy + scale * 0.035f, paint)
            paint.color = Color.rgb(255, 54, 118)
            paint.alpha = (titleAlpha * 0.30f).toInt()
            canvas.drawText("ZAIpher", cx - glitch, cy + scale * 0.035f, paint)
            paint.color = white
            paint.alpha = titleAlpha
            canvas.drawText("ZAIpher", cx, cy + scale * 0.035f, paint)
            paint.typeface = Typeface.create("sans-serif", Typeface.NORMAL)
            paint.textSize = scale * 0.021f
            paint.color = ice
            paint.alpha = (titleAlpha * 0.72f).toInt()
            canvas.drawText("ARTIFICIAL INTELLIGENCE", cx, cy + scale * 0.095f, paint)
        }

        // The particles start on the glyph outlines and physically travel into the mesh.
        if (particles.isNotEmpty()) {
            for (particle in particles) {
                val local = smooth((morph - particle.phase * 0.16f) / 0.88f)
                val drift = (1f - local) * scale * 0.018f
                val x = particle.fromX + (particle.toX - particle.fromX) * local +
                    sin(elapsed * 0.0022f + particle.phase * 19f) * drift
                val y = particle.fromY + (particle.toY - particle.fromY) * local +
                    cos(elapsed * 0.0018f + particle.phase * 23f) * drift
                paint.style = Paint.Style.FILL
                paint.color = if (particle.phase > 0.48f) ice else electric
                paint.alpha = (235f * titleReveal * (0.25f + 0.75f * networkReveal)).toInt()
                canvas.drawCircle(x, y, particle.radius * (1f + networkReveal * 0.9f), paint)
                if (morph < 0.72f) {
                    paint.color = violet
                    paint.alpha = (48f * (1f - morph)).toInt()
                    canvas.drawCircle(x, y, particle.radius * 3.2f, paint)
                }
            }
        }

        // A volumetric neural mesh assembles around a bright central synapse.
        if (networkReveal > 0f) {
            val pulse = 0.5f + 0.5f * sin(elapsed * 0.0042f)
            canvas.save()
            canvas.rotate(elapsed * 0.012f * networkReveal, cx, cy)
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = max(1f, scale * 0.00135f)
            for (i in nodes.indices) {
                val a = nodes[i]
                for (j in i + 1 until nodes.size) {
                    val b = nodes[j]
                    val dx = a.x - b.x
                    val dy = a.y - b.y
                    val distance = sqrt(dx * dx + dy * dy)
                    if (distance < scale * 0.112f) {
                        paint.color = if ((i + j) % 5 == 0) ice else violet
                        paint.alpha = ((1f - distance / (scale * 0.112f)) *
                            (52f + 105f * networkReveal) * (0.68f + pulse * 0.32f)).toInt()
                        canvas.drawLine(a.x, a.y, b.x, b.y, paint)
                    }
                }
            }
            paint.style = Paint.Style.FILL
            for ((index, node) in nodes.withIndex()) {
                paint.color = if (index % 7 == 0) ice else electric
                paint.alpha = (110f + 130f * networkReveal).toInt()
                val radius = scale * (0.0027f + node.depth * 0.0024f)
                canvas.drawCircle(node.x, node.y, radius, paint)
                if (index % 7 == 0) {
                    paint.color = ice
                    paint.alpha = 42
                    canvas.drawCircle(node.x, node.y, radius * 3.6f, paint)
                }
            }

            canvas.restore()

            // The nucleus ignites red, then expands into the final camera push.
            if (redCoreReveal > 0f) {
                val corePulse = 0.82f + 0.18f * sin(elapsed * 0.006f)
                val coreRadius = scale * (0.026f + redCoreReveal * 0.035f) * corePulse
                paint.style = Paint.Style.FILL
                paint.color = Color.rgb(255, 24, 48)
                paint.alpha = (45f + 105f * redCoreReveal).toInt()
                canvas.drawCircle(cx, cy, coreRadius * 4.2f, paint)
                paint.color = Color.rgb(255, 35, 54)
                paint.alpha = (80f + 130f * redCoreReveal).toInt()
                canvas.drawCircle(cx, cy, coreRadius * 2.1f, paint)
                paint.color = Color.rgb(255, 72, 82)
                paint.alpha = 255
                canvas.drawCircle(cx, cy, coreRadius, paint)
                paint.color = Color.rgb(255, 235, 230)
                canvas.drawCircle(cx, cy, coreRadius * 0.38f, paint)
                paint.style = Paint.Style.STROKE
                paint.strokeWidth = max(1.5f, scale * 0.0028f)
                paint.color = Color.rgb(255, 65, 78)
                paint.alpha = (100f + 150f * redCoreReveal).toInt()
                canvas.drawCircle(cx, cy, coreRadius * 2.75f, paint)
            }
        }

        canvas.restore()

        if (t >= 1f) {
            if (!finishPosted) {
                finishPosted = true
                post { finishNow() }
            }
        } else {
            postInvalidateOnAnimation()
        }
    }

    override fun onDetachedFromWindow() {
        finished = true
        introAudio.stop()
        super.onDetachedFromWindow()
    }
}
