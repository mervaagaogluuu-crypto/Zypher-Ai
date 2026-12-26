package studio.zypher.rendernode

import android.graphics.Bitmap
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import android.media.MediaExtractor
import android.media.MediaCodecList
import java.io.File
import java.nio.ByteBuffer

/**
 * Encodes real decoded Zypher frames to H.264/MP4 using Android's local codec.
 * This class does not create, alter, or invent frames; callers must supply the
 * actual output of the locally executed Zypher decoder.
 */
internal object ZypherVideoMp4Exporter {
    data class Result(val file: File, val width: Int, val height: Int, val fps: Int, val frames: Int)

    fun export(
        frames: List<Bitmap>,
        destination: File,
        fps: Int = 12,
        bitRate: Int = 2_000_000
    ): Result {
        require(frames.size >= 2) { "Mindestens zwei echte Decoder-Frames sind erforderlich." }
        require(fps in 1..60) { "FPS muss zwischen 1 und 60 liegen." }
        val width = frames.first().width and -2
        val height = frames.first().height and -2
        require(width >= 2 && height >= 2) { "Frame-Auflösung ist zu klein." }
        require(frames.all { !it.isRecycled && it.width >= width && it.height >= height }) {
            "Alle Frames müssen gültig sein und dieselbe Mindestauflösung besitzen."
        }
        destination.parentFile?.mkdirs()
        require(!destination.exists() || destination.delete()) { "Vorhandene Zieldatei kann nicht ersetzt werden." }

        val mime = MediaFormat.MIMETYPE_VIDEO_AVC
        val codecInfo = MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.firstOrNull {
            it.isEncoder && it.supportedTypes.any { type -> type.equals(mime, ignoreCase = true) } &&
                it.getCapabilitiesForType(mime).colorFormats.any { color ->
                    color == MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Planar ||
                        color == MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420SemiPlanar
                }
        } ?: throw IllegalStateException("Kein lokaler H.264-Encoder mit kompatiblem YUV420-Format verfügbar.")
        val supported = codecInfo.getCapabilitiesForType(mime).colorFormats
        val format = MediaFormat.createVideoFormat(mime, width, height).apply {
            val planar = MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Planar
            val semiPlanar = MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420SemiPlanar
            val selected = when {
                supported.contains(planar) -> planar
                supported.contains(semiPlanar) -> semiPlanar
                else -> throw IllegalStateException("Kein kompatibles YUV420-ByteBuffer-Format für den lokalen H.264-Encoder.")
            }
            setInteger(MediaFormat.KEY_COLOR_FORMAT, selected)
            setInteger(MediaFormat.KEY_BIT_RATE, bitRate.coerceAtLeast(250_000))
            setInteger(MediaFormat.KEY_FRAME_RATE, fps)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
        }
        val codec = MediaCodec.createByCodecName(codecInfo.name)
        var muxer: MediaMuxer? = null
        var muxerStarted = false
        var trackIndex = -1
        var outputEos = false
        var inputEos = false
        var frameIndex = 0
        val info = MediaCodec.BufferInfo()
        try {
            codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            codec.start()
            val outputMuxer = MediaMuxer(destination.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            muxer = outputMuxer

            while (!outputEos) {
                if (!inputEos) {
                    val inputIndex = codec.dequeueInputBuffer(10_000)
                    if (inputIndex >= 0) {
                        val input = codec.getInputBuffer(inputIndex)
                            ?: throw IllegalStateException("Encoder-Eingabepuffer fehlt.")
                        if (frameIndex < frames.size) {
                            input.clear()
                            writeYuv420(frames[frameIndex], width, height, input, format.getInteger(MediaFormat.KEY_COLOR_FORMAT))
                            val ptsUs = frameIndex * 1_000_000L / fps
                            codec.queueInputBuffer(inputIndex, 0, input.position(), ptsUs, 0)
                            frameIndex++
                        } else {
                            codec.queueInputBuffer(inputIndex, 0, 0, frameIndex * 1_000_000L / fps,
                                MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputEos = true
                        }
                    }
                }

                val outputIndex = codec.dequeueOutputBuffer(info, 10_000)
                when {
                    outputIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        check(!muxerStarted) { "Encoder hat das Ausgabeformat mehrfach geändert." }
                        trackIndex = outputMuxer.addTrack(codec.outputFormat)
                        outputMuxer.start()
                        muxerStarted = true
                    }
                    outputIndex >= 0 -> {
                        val output = codec.getOutputBuffer(outputIndex)
                        if (output != null && info.size > 0 &&
                            (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0) {
                            check(muxerStarted) { "MP4-Muxer wurde vor dem ersten Datenpaket nicht gestartet." }
                            output.position(info.offset)
                            output.limit(info.offset + info.size)
                            outputMuxer.writeSampleData(trackIndex, output, info)
                        }
                        outputEos = (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0
                        codec.releaseOutputBuffer(outputIndex, false)
                    }
                }
            }
            check(muxerStarted) { "MediaMuxer hat keine Videospur angelegt." }
            outputMuxer.stop()
            muxerStarted = false
            outputMuxer.release()
            muxer = null
            validateMp4(destination, width, height, frames.size)
            return Result(destination, width, height, fps, frames.size)
        } catch (error: Throwable) {
            destination.delete()
            throw error
        } finally {
            runCatching { codec.stop() }
            codec.release()
            if (muxerStarted) runCatching { muxer?.stop() }
            muxer?.release()
        }
    }

    private fun validateMp4(file: File, width: Int, height: Int, expectedFrames: Int) {
        check(file.isFile && file.length() > 0L) { "MP4-Datei fehlt oder ist leer." }
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(file.absolutePath)
            val videoTrack = (0 until extractor.trackCount).firstOrNull { index ->
                extractor.getTrackFormat(index).getString(MediaFormat.KEY_MIME)?.startsWith("video/") == true
            } ?: throw IllegalStateException("MP4 enthält keine Videospur.")
            val track = extractor.getTrackFormat(videoTrack)
            check(track.getInteger(MediaFormat.KEY_WIDTH) == width &&
                track.getInteger(MediaFormat.KEY_HEIGHT) == height) {
                "MP4-Auflösung stimmt nicht mit den exportierten Frames überein."
            }
            extractor.selectTrack(videoTrack)
            var samples = 0
            while (extractor.sampleTime >= 0L) {
                samples++
                if (!extractor.advance()) break
            }
            check(samples == expectedFrames) {
                "MP4-Prüfung fehlgeschlagen: erwartet $expectedFrames Frames, gefunden $samples."
            }
        } finally {
            extractor.release()
        }
    }

    private fun writeYuv420(bitmap: Bitmap, width: Int, height: Int, output: ByteBuffer, colorFormat: Int) {
        val pixels = IntArray(width * height)
        bitmap.getPixels(pixels, 0, width, 0, 0, width, height)
        val ySize = width * height
        val chromaSize = ySize / 4
        require(output.remaining() >= ySize + chromaSize * 2) { "Encoder-Eingabepuffer ist zu klein." }
        val yPlane = ByteArray(ySize)
        val uPlane = ByteArray(chromaSize)
        val vPlane = ByteArray(chromaSize)
        var yIndex = 0
        var uvIndex = 0
        for (row in 0 until height) {
            for (column in 0 until width) {
                val color = pixels[row * width + column]
                val red = (color shr 16) and 0xff
                val green = (color shr 8) and 0xff
                val blue = color and 0xff
                yPlane[yIndex++] = (((66 * red + 129 * green + 25 * blue + 128) shr 8) + 16)
                    .coerceIn(0, 255).toByte()
                if (row % 2 == 0 && column % 2 == 0) {
                    uPlane[uvIndex] = (((-38 * red - 74 * green + 112 * blue + 128) shr 8) + 128)
                        .coerceIn(0, 255).toByte()
                    vPlane[uvIndex] = (((112 * red - 94 * green - 18 * blue + 128) shr 8) + 128)
                        .coerceIn(0, 255).toByte()
                    uvIndex++
                }
            }
        }
        output.put(yPlane)
        if (colorFormat == MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Planar) {
            output.put(uPlane)
            output.put(vPlane)
        } else {
            for (index in 0 until chromaSize) {
                output.put(uPlane[index])
                output.put(vPlane[index])
            }
        }
    }
}
