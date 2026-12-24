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
    init {
        System.loadLibrary("zypher_vulkan_probe")
    }

    private external fun nativeDecodeFrames(path: String, maxFrames: Int, maxDimension: Int): Array<ByteArray>?

    fun decodeFrames(file: File, maxFrames: Int = 500, maxDimension: Int = 128): List<Bitmap> {
        require(file.isFile && file.length() in 1..(512L * 1024L * 1024L)) {
            "Theora-Datei fehlt oder überschreitet das 512-MB-Limit."
        }
        val payloads = nativeDecodeFrames(file.absolutePath, maxFrames.coerceIn(2, 500), maxDimension.coerceIn(32, 256))
            ?: throw IllegalStateException("Theora-Softwaredecoder konnte den Ogg-Stream nicht öffnen.")
        val bitmaps = ArrayList<Bitmap>(payloads.size)
        try {
            for (payload in payloads) {
                if (payload.size < 11) continue
                val header = ByteBuffer.wrap(payload, 0, 8).order(ByteOrder.LITTLE_ENDIAN)
                val width = header.int
                val height = header.int
                if (width !in 1..256 || height !in 1..256 || payload.size != 8 + width * height * 3) continue
                val pixels = IntArray(width * height)
                var offset = 8
                for (i in pixels.indices) {
                    val red = payload[offset++].toInt() and 0xff
                    val green = payload[offset++].toInt() and 0xff
                    val blue = payload[offset++].toInt() and 0xff
                    pixels[i] = (0xff shl 24) or (red shl 16) or (green shl 8) or blue
                }
                bitmaps.add(Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).also {
                    it.setPixels(pixels, 0, width, 0, 0, width, height)
                })
            }
            if (bitmaps.size < 2) throw IllegalStateException("Theora-Stream lieferte weniger als zwei dekodierbare Frames.")
            return bitmaps
        } catch (error: Throwable) {
            bitmaps.forEach { runCatching { it.recycle() } }
            throw error
        }
    }
}
