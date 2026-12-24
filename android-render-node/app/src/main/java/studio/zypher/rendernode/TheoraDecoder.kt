package studio.zypher.rendernode

import android.graphics.Bitmap
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * On-device Ogg Theora software decoder.
 * Native Xiph libtheoradec returns bounded RGB thumbnails; raw source video is never persisted here.
 */
internal object TheoraDecoder {
    data class DecodedFrame(
        val bitmap: Bitmap,
        val sourceWidth: Int,
        val sourceHeight: Int,
        val timestampUs: Long,
        val durationUs: Long,
        val frameRateNumerator: Int,
        val frameRateDenominator: Int
    )
    init {
        System.loadLibrary("zypher_vulkan_probe")
    }

    private external fun nativeDecodeFrames(path: String, maxFrames: Int, maxDimension: Int): Array<ByteArray>?

    fun decodeFrames(file: File, maxFrames: Int = 500, maxDimension: Int = 128): List<DecodedFrame> {
        require(file.isFile && file.length() in 1..(512L * 1024L * 1024L)) {
            "Theora-Datei fehlt oder überschreitet das 512-MB-Limit."
        }
        val payloads = nativeDecodeFrames(file.absolutePath, maxFrames.coerceIn(2, 500), maxDimension.coerceIn(32, 256))
            ?: throw IllegalStateException("Theora-Softwaredecoder konnte den Ogg-Stream nicht öffnen.")
        val frames = ArrayList<DecodedFrame>(payloads.size)
        try {
            for (payload in payloads) {
                if (payload.size < 43) continue
                val header = ByteBuffer.wrap(payload).order(ByteOrder.LITTLE_ENDIAN)
                val width = header.int
                val height = header.int
                val sourceWidth = header.int
                val sourceHeight = header.int
                val timestampUs = header.long
                val fpsNumerator = header.int
                val fpsDenominator = header.int
                val durationUs = header.long
                if (width !in 1..256 || height !in 1..256 || sourceWidth !in 1..8192 || sourceHeight !in 1..8192 || payload.size != 40 + width * height * 3) continue
                val pixels = IntArray(width * height)
                var offset = 40
                for (i in pixels.indices) {
                    val red = payload[offset++].toInt() and 0xff
                    val green = payload[offset++].toInt() and 0xff
                    val blue = payload[offset++].toInt() and 0xff
                    pixels[i] = (0xff shl 24) or (red shl 16) or (green shl 8) or blue
                }
                val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).also {
                    it.setPixels(pixels, 0, width, 0, 0, width, height)
                }
                frames.add(DecodedFrame(bitmap, sourceWidth, sourceHeight, timestampUs.coerceAtLeast(0L), durationUs.coerceAtLeast(0L),
                    fpsNumerator.coerceAtLeast(0), fpsDenominator.coerceAtLeast(1)))
            }
            if (frames.size < 2) throw IllegalStateException("Theora-Stream lieferte weniger als zwei dekodierbare Frames.")
            // Some Ogg streams expose unusable final granule positions. Derive a
            // conservative duration from the latest retained timestamp and rational FPS.
            val latestTimestampUs = frames.maxOfOrNull { it.timestampUs } ?: 0L
            val frameDurationUs = frames.firstOrNull()?.let { frame ->
                (1_000_000L * frame.frameRateDenominator.toLong()) /
                    frame.frameRateNumerator.toLong().coerceAtLeast(1L)
            } ?: 0L
            val inferredDurationUs = latestTimestampUs + frameDurationUs
            val nativeDurationUs = frames.maxOfOrNull { it.durationUs } ?: 0L
            val resolvedDurationUs = maxOf(nativeDurationUs, inferredDurationUs)
            return frames.map { frame ->
                if (frame.durationUs >= resolvedDurationUs) frame else frame.copy(durationUs = resolvedDurationUs)
            }
        } catch (error: Throwable) {
            frames.forEach { runCatching { it.bitmap.recycle() } }
            throw error
        }
    }
}
