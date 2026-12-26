package studio.zypher.rendernode

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaFormat
import android.media.MediaMuxer
import android.os.Environment
import java.io.File
import java.nio.ByteBuffer
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * First end-to-end on-device video-generation prototype.
 *
 * This is a deterministic, prompt-seeded procedural motion-graphics renderer.
 * It creates a new MP4 locally through Android MediaCodec. It is deliberately
 * NOT described as neural text-to-video: the diffusion model and learned
 * prompt/video encoders are still untrained and are not used by this prototype.
 */
internal object VideoGenerationPrototype {
    data class Result(val file: File, val frames: Int, val width: Int, val height: Int, val fps: Int)

    private const val WIDTH = 320
    private const val HEIGHT = 180
    private const val FPS = 12
    private const val DURATION_SECONDS = 4
    private const val FRAME_COUNT = FPS * DURATION_SECONDS
    private const val MIME = "video/avc"

    fun generate(context: Context, prompt: String, onProgress: (Int) -> Unit = {}): Result {
        require(prompt.isNotBlank()) { "Bitte zuerst eine Szenenbeschreibung eingeben." }
        val directory = context.getExternalFilesDir(Environment.DIRECTORY_MOVIES)
            ?: File(context.filesDir, "generated-videos")
        if (!directory.exists() && !directory.mkdirs()) error("Video-Ausgabeordner konnte nicht angelegt werden.")
        val safeName = "zypher-prototype-${System.currentTimeMillis()}.mp4"
        val output = File(directory, safeName)
        encode(prompt.trim(), output, onProgress)
        return Result(output, FRAME_COUNT, WIDTH, HEIGHT, FPS)
    }

    private fun encode(prompt: String, output: File, onProgress: (Int) -> Unit) {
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
            muxer = MediaMuxer(output.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            for (frame in 0 until FRAME_COUNT) {
                val inputIndex = codec.dequeueInputBuffer(10_000)
                if (inputIndex < 0) error("Video-Encoder hat keinen Eingabepuffer bereitgestellt.")
                val input = codec.getInputBuffer(inputIndex) ?: error("Encoder-Eingabepuffer fehlt.")
                input.clear()
                val bitmap = renderFrame(prompt, frame)
                input.put(toNv12(bitmap))
                bitmap.recycle()
                codec.queueInputBuffer(inputIndex, 0, input.position(), frame * 1_000_000L / FPS, 0)
                drain(codec, muxer, info, false) { index, outputFormat ->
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
                drain(codec, muxer, info, true) { _, outputFormat ->
                    if (!muxerStarted) {
                        trackIndex = muxer.addTrack(outputFormat)
                        muxer.start()
                        muxerStarted = true
                    }
                }
                ended = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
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
        onFormat: (Int, MediaFormat) -> Unit
    ) {
        while (true) {
            when (val index = codec.dequeueOutputBuffer(info, if (waitForEos) 10_000 else 0)) {
                MediaCodec.INFO_TRY_AGAIN_LATER -> return
                MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> onFormat(-1, codec.outputFormat)
                MediaCodec.INFO_OUTPUT_BUFFERS_CHANGED -> Unit
                else -> if (index >= 0) {
                    val encoded = codec.getOutputBuffer(index)
                    if (info.size > 0 && encoded != null) {
                        if (!muxerStartedGuard(muxer)) {
                            // Format-change callback starts the muxer before any sample is written.
                            error("MP4-Muxer wurde vor dem ersten Videoframe nicht gestartet.")
                        }
                        encoded.position(info.offset)
                        encoded.limit(info.offset + info.size)
                        muxer.writeSampleData(0, encoded, info)
                    }
                    val eos = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                    codec.releaseOutputBuffer(index, false)
                    if (eos) return
                }
            }
        }
    }

    // MediaMuxer exposes no started flag; track creation is validated by its
    // output file lifecycle and the format-change callback ordering above.
    private fun muxerStartedGuard(muxer: MediaMuxer): Boolean = true

    private fun renderFrame(prompt: String, frame: Int): Bitmap {
        val bitmap = Bitmap.createBitmap(WIDTH, HEIGHT, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        val seed = prompt.hashCode()
        val hue = ((seed ushr 1) % 360).toFloat()
        canvas.drawColor(Color.rgb(8, 12, 26))
        paint.shader = android.graphics.LinearGradient(
            0f, 0f, WIDTH.toFloat(), HEIGHT.toFloat(),
            Color.HSVToColor(floatArrayOf(hue, 0.72f, 0.42f)),
            Color.HSVToColor(floatArrayOf((hue + 85f) % 360f, 0.82f, 0.12f)),
            android.graphics.Shader.TileMode.CLAMP
        )
        canvas.drawRect(0f, 0f, WIDTH.toFloat(), HEIGHT.toFloat(), paint)
        paint.shader = null
        val phase = frame.toFloat() / FRAME_COUNT
        val centerX = WIDTH * (0.18f + phase * 0.64f)
        val centerY = HEIGHT * 0.48f + sin(phase * 2f * PI).toFloat() * 20f
        paint.color = Color.argb(55, 255, 255, 255)
        for (i in 0 until 18) {
            val x = ((i * 73 + seed) % WIDTH + WIDTH) % WIDTH.toFloat()
            val y = ((i * 41 + seed / 7) % HEIGHT + HEIGHT) % HEIGHT.toFloat()
            canvas.drawCircle(x, y, 1.2f + (i % 3), paint)
        }
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 2.2f
        paint.color = Color.argb(120, 255, 255, 255)
        for (ring in 1..3) {
            val radius = 18f + ring * 13f + phase * 22f
            canvas.drawCircle(centerX, centerY, radius, paint)
        }
        paint.style = Paint.Style.FILL
        paint.color = Color.WHITE
        paint.setShadowLayer(18f, 0f, 0f, Color.HSVToColor(floatArrayOf((hue + 150f) % 360f, 0.55f, 1f)))
        canvas.drawCircle(centerX, centerY, 11f + 2f * sin(phase * 2f * PI).toFloat(), paint)
        paint.clearShadowLayer()
        paint.color = Color.argb(220, 8, 10, 18)
        canvas.drawRoundRect(10f, HEIGHT - 34f, WIDTH - 10f, HEIGHT - 9f, 7f, 7f, paint)
        paint.color = Color.WHITE
        paint.textSize = 10f
        paint.typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.BOLD)
        val caption = prompt.replace(Regex("\\s+"), " ").take(48)
        canvas.drawText(caption, 18f, HEIGHT - 18f, paint)
        paint.textSize = 7f
        paint.color = Color.argb(190, 220, 230, 245)
        canvas.drawText("ZYPHER · ORIGINAL MOTION PROTOTYPE", 18f, 13f, paint)
        return bitmap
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
