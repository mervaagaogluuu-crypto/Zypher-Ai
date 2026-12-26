package studio.zypher.rendernode

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaFormat
import android.media.MediaMuxer
import android.os.Environment
import org.json.JSONObject
import java.io.File
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * Prompt-conditioned scene-composition prototype.
 *
 * The prompt is parsed into an explicit scene graph (subject, action, setting,
 * camera and visual style). Those semantic fields control geometry and motion.
 * This remains a deterministic procedural renderer, NOT a trained neural
 * text-to-video model.
 */
internal object VideoGenerationPrototype {
    data class SceneGraph(
        val subject: String,
        val action: String,
        val setting: String,
        val camera: String,
        val style: String
    ) {
        fun toJson(): JSONObject = JSONObject()
            .put("subject", subject)
            .put("action", action)
            .put("setting", setting)
            .put("camera", camera)
            .put("style", style)
    }

    data class Result(
        val file: File,
        val frames: Int,
        val width: Int,
        val height: Int,
        val fps: Int,
        val sceneGraph: SceneGraph
    )

    private const val WIDTH = 320
    private const val HEIGHT = 180
    private const val FPS = 12
    private const val DURATION_SECONDS = 4
    private const val FRAME_COUNT = FPS * DURATION_SECONDS
    private const val MIME = "video/avc"

    fun parseScene(prompt: String): SceneGraph {
        val text = prompt.lowercase(java.util.Locale.ROOT)
        fun has(vararg words: String) = words.any { Regex("(?<![\\p{L}\\p{N}])" + Regex.escape(it) + "(?![\\p{L}\\p{N}])").containsMatchIn(text) }

        val subject = when {
            has("drache", "dragon") -> "dragon"
            has("raumschiff", "spaceship", "rakete", "rocket") -> "spaceship"
            has("wolf", "hund", "dog") -> "wolf"
            has("auto", "car", "rennwagen", "racecar") -> "car"
            has("krieger", "ritter", "soldat", "person", "mensch", "warrior", "knight", "soldier", "person", "man", "woman") -> "person"
            else -> "energy_orb"
        }
        val action = when {
            has("kämpft", "kämpfen", "fight", "fighting", "battle") -> "fight"
            has("schwimmt", "schwimmen", "swim", "swimming") -> "swim"
            has("fährt", "fahren", "rast", "drive", "driving", "race") -> "drive"
            has("rennt", "rennen", "läuft", "run", "running") -> "run"
            has("schwebt", "fliegt", "fliegen", "fly", "flying", "soars") -> "fly"
            else -> "moves"
        }
        val setting = when {
            has("wald", "forest", "bäume", "trees") -> "forest"
            has("stadt", "city", "skyscraper", "hochhaus", "straße", "street") -> "city"
            has("meer", "ozean", "wasser", "underwater", "ocean", "sea", "underwater") -> "ocean"
            has("wüste", "desert", "sand") -> "desert"
            has("weltraum", "space", "galaxie", "galaxy", "planet", "stars") -> "space"
            else -> "abstract"
        }
        val camera = when {
            has("nahaufnahme", "close-up", "closeup", "portrait") -> "close"
            has("luftaufnahme", "von oben", "aerial", "overhead") -> "aerial"
            else -> "wide"
        }
        val style = when {
            has("anime", "manga") -> "anime"
            has("pixel", "pixelart", "pixel art") -> "pixel"
            has("neon", "cyberpunk") -> "neon"
            else -> "cinematic"
        }
        return SceneGraph(subject, action, setting, camera, style)
    }

    fun generate(context: Context, prompt: String, onProgress: (Int) -> Unit = {}): Result {
        require(prompt.isNotBlank()) { "Bitte zuerst eine Szenenbeschreibung eingeben." }
        val scene = parseScene(prompt.trim())
        val directory = context.getExternalFilesDir(Environment.DIRECTORY_MOVIES)
            ?: File(context.filesDir, "generated-videos")
        if (!directory.exists() && !directory.mkdirs()) error("Video-Ausgabeordner konnte nicht angelegt werden.")
        val output = File(directory, "zypher-scene-${System.currentTimeMillis()}.mp4")
        encode(scene, output, onProgress)
        return Result(output, FRAME_COUNT, WIDTH, HEIGHT, FPS, scene)
    }

    private fun encode(scene: SceneGraph, output: File, onProgress: (Int) -> Unit) {
        val format = MediaFormat.createVideoFormat(MIME, WIDTH, HEIGHT).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420SemiPlanar)
            setInteger(MediaFormat.KEY_BIT_RATE, 900_000)
            setInteger(MediaFormat.KEY_FRAME_RATE, FPS)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
        }
        val codecName = MediaCodecList(MediaCodecList.REGULAR_CODECS).findEncoderForFormat(format)
            ?: error("Kein H.264-Encoder mit YUV420-SemiPlanar-Eingabe verfügbar.")
        val codec = MediaCodec.createByCodecName(codecName)
        var muxer: MediaMuxer? = null
        var muxerStarted = false
        var trackIndex = -1
        val info = MediaCodec.BufferInfo()
        try {
            codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            codec.start()
            val activeMuxer = MediaMuxer(output.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            muxer = activeMuxer
            for (frame in 0 until FRAME_COUNT) {
                val inputIndex = codec.dequeueInputBuffer(10_000)
                if (inputIndex < 0) error("Video-Encoder hat keinen Eingabepuffer bereitgestellt.")
                val input = codec.getInputBuffer(inputIndex) ?: error("Encoder-Eingabepuffer fehlt.")
                input.clear()
                val bitmap = renderFrame(scene, frame)
                input.put(toNv12(bitmap))
                bitmap.recycle()
                codec.queueInputBuffer(inputIndex, 0, input.position(), frame * 1_000_000L / FPS, 0)
                drain(codec, activeMuxer, info, false, { trackIndex }, { muxerStarted }) { outputFormat ->
                    if (!muxerStarted) {
                        trackIndex = muxer.addTrack(outputFormat)
                        muxer.start()
                        muxerStarted = true
                    }
                }
                onProgress(((frame + 1) * 100) / FRAME_COUNT)
            }
            val eosIndex = codec.dequeueInputBuffer(10_000)
            if (eosIndex < 0) error("Encoder-EOS-Puffer nicht verfügbar.")
            codec.queueInputBuffer(eosIndex, 0, 0, FRAME_COUNT * 1_000_000L / FPS, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
            var ended = false
            while (!ended) {
                ended = drain(codec, activeMuxer, info, true, { trackIndex }, { muxerStarted }) { outputFormat ->
                    if (!muxerStarted) {
                        trackIndex = muxer.addTrack(outputFormat)
                        muxer.start()
                        muxerStarted = true
                    }
                }
            }
            if (!muxerStarted || trackIndex < 0 || !output.exists() || output.length() <= 0L) {
                error("MP4-Export wurde nicht erfolgreich abgeschlossen.")
            }
        } catch (failure: Throwable) {
            output.delete()
            throw failure
        } finally {
            runCatching { codec.stop() }
            codec.release()
            if (muxerStarted) runCatching { muxer?.stop() }
            muxer?.release()
        }
    }

    private fun drain(
        codec: MediaCodec,
        muxer: MediaMuxer,
        info: MediaCodec.BufferInfo,
        waitForEos: Boolean,
        trackIndex: () -> Int,
        muxerStarted: () -> Boolean,
        onFormat: (MediaFormat) -> Unit
    ): Boolean {
        var ended = false
        while (true) {
            when (val index = codec.dequeueOutputBuffer(info, if (waitForEos) 10_000 else 0)) {
                MediaCodec.INFO_TRY_AGAIN_LATER -> return ended
                MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> onFormat(codec.outputFormat)
                MediaCodec.INFO_OUTPUT_BUFFERS_CHANGED -> Unit
                else -> if (index >= 0) {
                    val encoded = codec.getOutputBuffer(index)
                    if (info.size > 0 && encoded != null) {
                        if (!muxerStarted() || trackIndex() < 0) error("MP4-Muxer wurde vor dem ersten Videoframe nicht gestartet.")
                        encoded.position(info.offset)
                        encoded.limit(info.offset + info.size)
                        muxer.writeSampleData(trackIndex(), encoded, info)
                    }
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) ended = true
                    codec.releaseOutputBuffer(index, false)
                    if (ended) return true
                }
            }
        }
    }

    private fun renderFrame(scene: SceneGraph, frame: Int): Bitmap {
        val bitmap = Bitmap.createBitmap(WIDTH, HEIGHT, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        val phase = frame.toFloat() / FRAME_COUNT
        val cameraScale = if (scene.camera == "close") 1.28f else if (scene.camera == "aerial") 0.82f else 1f
        val accent = when (scene.style) {
            "anime" -> Color.rgb(255, 88, 125)
            "pixel" -> Color.rgb(80, 255, 160)
            "neon" -> Color.rgb(0, 225, 255)
            else -> Color.rgb(255, 190, 90)
        }
        drawEnvironment(canvas, paint, scene.setting, phase, accent)
        val travel = when (scene.action) {
            "run", "drive", "fly", "swim" -> phase * 150f
            "fight" -> sin(phase * 2f * PI).toFloat() * 32f
            else -> phase * 45f
        }
        val centerX = (WIDTH * 0.5f + travel - 75f) * cameraScale + WIDTH * (1f - cameraScale) * 0.5f
        val centerY = HEIGHT * 0.52f + sin(phase * 2f * PI).toFloat() * if (scene.action == "fly" || scene.action == "swim") 28f else 5f
        when (scene.subject) {
            "spaceship" -> drawSpaceship(canvas, paint, centerX, centerY, phase, accent, cameraScale)
            "dragon" -> drawDragon(canvas, paint, centerX, centerY, phase, accent, cameraScale)
            "wolf" -> drawWolf(canvas, paint, centerX, centerY, phase, accent, cameraScale)
            "car" -> drawCar(canvas, paint, centerX, centerY, phase, accent, cameraScale)
            "person" -> drawPerson(canvas, paint, centerX, centerY, phase, accent, cameraScale, scene.action)
            else -> drawOrb(canvas, paint, centerX, centerY, phase, accent, cameraScale)
        }
        if (scene.action == "fight") {
            paint.color = Color.argb(230, 255, 245, 220)
            paint.strokeWidth = 3f
            canvas.drawLine(centerX + 18f, centerY - 12f, centerX + 54f, centerY - 35f + sin(phase * 8f) * 8f, paint)
            canvas.drawCircle(centerX + 58f, centerY - 38f, 4f, paint)
        }
        paint.color = Color.argb(210, 4, 8, 18)
        canvas.drawRoundRect(7f, HEIGHT - 23f, WIDTH - 7f, HEIGHT - 5f, 4f, 4f, paint)
        paint.color = Color.WHITE
        paint.textSize = 8f
        paint.typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.BOLD)
        canvas.drawText("${scene.subject.uppercase()} · ${scene.action.uppercase()} · ${scene.setting.uppercase()}", 12f, HEIGHT - 11f, paint)
        return bitmap
    }

    private fun drawEnvironment(c: Canvas, p: Paint, setting: String, phase: Float, accent: Int) {
        val sky = when (setting) {
            "space" -> Color.rgb(5, 7, 28)
            "forest" -> Color.rgb(8, 38, 25)
            "city" -> Color.rgb(23, 27, 48)
            "ocean" -> Color.rgb(3, 48, 75)
            "desert" -> Color.rgb(111, 58, 31)
            else -> Color.rgb(12, 16, 34)
        }
        c.drawColor(sky)
        p.style = Paint.Style.FILL
        when (setting) {
            "space" -> {
                p.color = Color.rgb(90, 100, 160)
                c.drawCircle(255f, 48f, 25f, p)
                p.color = Color.rgb(28, 35, 75)
                c.drawCircle(248f, 42f, 25f, p)
                p.color = Color.WHITE
                for (i in 0 until 36) c.drawCircle(((i * 71) % WIDTH).toFloat(), ((i * 37) % HEIGHT).toFloat(), if (i % 5 == 0) 1.5f else 0.7f, p)
            }
            "forest" -> {
                for (i in 0..8) {
                    val x = i * 43f - 15f
                    val h = 45f + (i * 19 % 48)
                    p.color = if (i % 2 == 0) Color.rgb(15, 75, 43) else Color.rgb(22, 105, 57)
                    val path = Path().apply { moveTo(x, 130f); lineTo(x + 19f, 130f - h); lineTo(x + 38f, 130f); close() }
                    c.drawPath(path, p)
                }
                p.color = Color.rgb(35, 70, 38)
                c.drawRect(0f, 130f, WIDTH.toFloat(), HEIGHT.toFloat(), p)
            }
            "city" -> {
                p.color = Color.rgb(40, 48, 76)
                for (i in 0..7) {
                    val x = i * 44f
                    val h = 38f + (i * 23 % 75)
                    c.drawRect(x, 132f - h, x + 34f, 132f, p)
                    p.color = Color.rgb(220, 190, 105)
                    for (w in 0..2) c.drawRect(x + 6f + w * 9f, 140f - h, x + 10f + w * 9f, 145f - h, p)
                    p.color = Color.rgb(40, 48, 76)
                }
                p.color = Color.rgb(22, 24, 35)
                c.drawRect(0f, 132f, WIDTH.toFloat(), HEIGHT.toFloat(), p)
            }
            "ocean" -> {
                p.color = Color.rgb(10, 95, 130)
                c.drawRect(0f, 85f, WIDTH.toFloat(), HEIGHT.toFloat(), p)
                p.color = Color.argb(90, 120, 225, 245)
                for (i in 0..5) {
                    val x = i * 65f - phase * 70f
                    c.drawArc(x, 92f + (i % 2) * 20f, x + 75f, 120f + (i % 2) * 20f, 180f, 180f, false, p)
                }
            }
            "desert" -> {
                p.color = Color.rgb(194, 125, 64)
                c.drawOval(-40f, 105f, 190f, 220f, p)
                p.color = Color.rgb(157, 88, 48)
                c.drawOval(115f, 112f, 370f, 230f, p)
                p.color = Color.rgb(255, 211, 135)
                c.drawCircle(260f, 36f, 18f, p)
            }
            else -> {
                p.color = Color.argb(65, Color.red(accent), Color.green(accent), Color.blue(accent))
                c.drawCircle(250f, 50f, 42f, p)
            }
        }
    }

    private fun drawSpaceship(c: Canvas, p: Paint, x: Float, y: Float, phase: Float, accent: Int, scale: Float) {
        p.color = Color.rgb(185, 198, 220)
        val ship = Path().apply { moveTo(x - 34f * scale, y); lineTo(x + 27f * scale, y - 10f * scale); lineTo(x + 43f * scale, y); lineTo(x + 27f * scale, y + 10f * scale); close() }
        c.drawPath(ship, p)
        p.color = accent
        c.drawCircle(x + 6f * scale, y, 5f * scale, p)
        p.color = Color.rgb(255, 115, 35)
        c.drawOval(x - 51f * scale, y - 5f * scale, x - 30f * scale, y + 5f * scale, p)
        p.color = Color.WHITE
        c.drawCircle(x + 29f * scale, y - 2f * scale, 2f * scale, p)
    }

    private fun drawDragon(c: Canvas, p: Paint, x: Float, y: Float, phase: Float, accent: Int, scale: Float) {
        p.color = accent
        c.drawOval(x - 25f * scale, y - 17f * scale, x + 20f * scale, y + 17f * scale, p)
        c.drawCircle(x + 25f * scale, y - 13f * scale, 11f * scale, p)
        val wing = Path().apply { moveTo(x - 5f * scale, y - 4f * scale); lineTo(x - 34f * scale, y - (35f + sin(phase * 8f) * 12f) * scale); lineTo(x + 5f * scale, y - 10f * scale); close() }
        c.drawPath(wing, p)
        p.color = Color.rgb(235, 120, 60)
        c.drawLine(x - 24f * scale, y, x - 45f * scale, y + 12f * scale, p)
        p.color = Color.rgb(255, 230, 110)
        c.drawCircle(x + 29f * scale, y - 15f * scale, 2f * scale, p)
    }

    private fun drawWolf(c: Canvas, p: Paint, x: Float, y: Float, phase: Float, accent: Int, scale: Float) {
        p.color = Color.rgb(145, 153, 170)
        c.drawOval(x - 27f * scale, y - 10f * scale, x + 19f * scale, y + 15f * scale, p)
        c.drawCircle(x + 21f * scale, y - 9f * scale, 11f * scale, p)
        val ears = Path().apply { moveTo(x + 13f * scale, y - 15f * scale); lineTo(x + 13f * scale, y - 31f * scale); lineTo(x + 23f * scale, y - 16f * scale); close() }
        c.drawPath(ears, p)
        p.color = accent
        c.drawCircle(x + 25f * scale, y - 11f * scale, 2f * scale, p)
        p.color = Color.rgb(90, 98, 115)
        c.drawLine(x - 16f * scale, y + 8f * scale, x - 18f * scale, y + 26f * scale, p)
        c.drawLine(x + 7f * scale, y + 8f * scale, x + 9f * scale, y + 26f * scale, p)
    }

    private fun drawCar(c: Canvas, p: Paint, x: Float, y: Float, phase: Float, accent: Int, scale: Float) {
        p.color = accent
        val body = Path().apply { moveTo(x - 38f * scale, y); lineTo(x - 23f * scale, y - 16f * scale); lineTo(x + 18f * scale, y - 16f * scale); lineTo(x + 36f * scale, y); close() }
        c.drawPath(body, p)
        p.color = Color.rgb(30, 35, 45)
        c.drawRect(x - 42f * scale, y - 2f * scale, x + 42f * scale, y + 10f * scale, p)
        c.drawCircle(x - 24f * scale, y + 11f * scale, 8f * scale, p)
        c.drawCircle(x + 25f * scale, y + 11f * scale, 8f * scale, p)
        p.color = Color.LTGRAY
        c.drawCircle(x - 24f * scale, y + 11f * scale, 3f * scale, p)
        c.drawCircle(x + 25f * scale, y + 11f * scale, 3f * scale, p)
    }

    private fun drawPerson(c: Canvas, p: Paint, x: Float, y: Float, phase: Float, accent: Int, scale: Float, action: String) {
        val stride = if (action == "run" || action == "fight") sin(phase * 8f * PI).toFloat() * 12f else 2f
        p.color = Color.rgb(230, 190, 150)
        c.drawCircle(x, y - 30f * scale, 10f * scale, p)
        p.color = accent
        c.drawRoundRect(x - 11f * scale, y - 20f * scale, x + 11f * scale, y + 17f * scale, 5f, 5f, p)
        p.strokeWidth = 5f * scale
        p.strokeCap = Paint.Cap.ROUND
        c.drawLine(x - 6f * scale, y + 10f * scale, x - 13f * scale + stride, y + 30f * scale, p)
        c.drawLine(x + 6f * scale, y + 10f * scale, x + 13f * scale - stride, y + 30f * scale, p)
        c.drawLine(x - 8f * scale, y - 10f * scale, x - 23f * scale, y + stride, p)
        c.drawLine(x + 8f * scale, y - 10f * scale, x + 23f * scale, y - stride, p)
    }

    private fun drawOrb(c: Canvas, p: Paint, x: Float, y: Float, phase: Float, accent: Int, scale: Float) {
        p.style = Paint.Style.STROKE
        p.strokeWidth = 2f
        p.color = Color.argb(190, Color.red(accent), Color.green(accent), Color.blue(accent))
        for (ring in 1..3) c.drawCircle(x, y, (12f + ring * 13f + phase * 12f) * scale, p)
        p.style = Paint.Style.FILL
        p.color = Color.WHITE
        p.setShadowLayer(18f, 0f, 0f, accent)
        c.drawCircle(x, y, 10f * scale, p)
        p.clearShadowLayer()
    }

    private fun toNv12(bitmap: Bitmap): ByteArray {
        val width = bitmap.width
        val height = bitmap.height
        val argb = IntArray(width * height)
        bitmap.getPixels(argb, 0, width, 0, 0, width, height)
        val output = ByteArray(width * height * 3 / 2)
        var yIndex = 0
        var uvIndex = width * height
        for (row in 0 until height) {
            for (column in 0 until width) {
                val color = argb[row * width + column]
                val r = Color.red(color)
                val g = Color.green(color)
                val b = Color.blue(color)
                val y = ((66 * r + 129 * g + 25 * b + 128) shr 8) + 16
                output[yIndex++] = y.coerceIn(0, 255).toByte()
                if (row % 2 == 0 && column % 2 == 0) {
                    val u = ((-38 * r - 74 * g + 112 * b + 128) shr 8) + 128
                    val v = ((112 * r - 94 * g - 18 * b + 128) shr 8) + 128
                    output[uvIndex++] = u.coerceIn(0, 255).toByte()
                    output[uvIndex++] = v.coerceIn(0, 255).toByte()
                }
            }
        }
        return output
    }
}
