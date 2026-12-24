package studio.zypher.rendernode

import android.media.MediaDataSource
import java.io.IOException
import java.math.BigInteger
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Minimal ISO-BMFF duration reader. It only fetches box headers and timing
 * fields through MediaDataSource.readAt; mdat payload is skipped, never copied.
 */
internal object Mp4DurationReader {
    private const val MAX_TOP_LEVEL_BOXES = 10000
    private const val MAX_MOOV_BYTES = 32L * 1024L * 1024L
    private const val HEADER_BYTES = 16

    private data class Box(val type: String, val start: Long, val payload: Long, val end: Long)

    fun read(source: MediaDataSource): Pair<Long, String> {
        val fileSize = source.size
        if (fileSize < 16L) throw IOException("MP4 ist zu klein für einen gültigen ISO-BMFF-Container.")
        var offset = 0L
        var moov: Box? = null
        var scanned = 0
        while (offset + 8L <= fileSize && scanned++ < MAX_TOP_LEVEL_BOXES) {
            val box = readBox(source, offset, fileSize)
            if (box.type == "moov") {
                moov = box
                break
            }
            if (box.end <= offset) throw IOException("Ungültige MP4-Box-Grenze bei Byte $offset.")
            offset = box.end
        }
        val movie = moov ?: throw IOException("MP4 enthält keine auffindbare moov-Box (Dateigröße=$fileSize Bytes).")
        val moovSize = movie.end - movie.start
        if (moovSize > MAX_MOOV_BYTES) throw IOException("MP4-moov-Metadaten überschreiten das 32-MB-Limit.")
        val movieChildren = children(source, movie)
        val mvhd = movieChildren.firstOrNull { it.type == "mvhd" }
        val movieDuration = mvhd?.let { parseDuration(source, it) }
        val tracks = movieChildren.filter { it.type == "trak" }
        for (track in tracks) {
            val mdia = children(source, track).firstOrNull { it.type == "mdia" } ?: continue
            val mdiaChildren = children(source, mdia)
            val hdlr = mdiaChildren.firstOrNull { it.type == "hdlr" } ?: continue
            if (handlerType(source, hdlr) != "vide") continue
            val mdhd = mdiaChildren.firstOrNull { it.type == "mdhd" }
            val trackDuration = mdhd?.let { parseDuration(source, it) }
            val duration = trackDuration ?: movieDuration
            if (duration != null && duration.first >= 250L) return duration.first to "video/mp4"
        }
        if (movieDuration != null && movieDuration.first >= 250L) {
            return movieDuration.first to "video/mp4"
        }
        throw IOException("MP4 moov-Box gefunden, aber mvhd/mdhd enthält keine gültige Dauer oder Videospur.")
    }

    private fun children(source: MediaDataSource, parent: Box): List<Box> {
        val result = ArrayList<Box>()
        var offset = parent.payload
        var count = 0
        while (offset + 8L <= parent.end && count++ < MAX_TOP_LEVEL_BOXES) {
            val child = readBox(source, offset, parent.end)
            result.add(child)
            if (child.end <= offset) throw IOException("Ungültige MP4-Unterbox-Grenze.")
            offset = child.end
        }
        return result
    }

    private fun readBox(source: MediaDataSource, offset: Long, parentEnd: Long): Box {
        val header = read(source, offset, 8)
        val size32 = u32(header, 0)
        val type = String(header, 4, 4, Charsets.US_ASCII)
        val headerSize: Long
        val boxSize: Long
        when (size32) {
            0L -> {
                headerSize = 8L
                boxSize = parentEnd - offset
            }
            1L -> {
                val extended = read(source, offset + 8L, 8)
                headerSize = 16L
                boxSize = u64(extended, 0)
            }
            else -> {
                headerSize = 8L
                boxSize = size32
            }
        }
        if (boxSize < headerSize || offset > parentEnd - boxSize) {
            throw IOException("Ungültige MP4-Box '$type' bei Byte $offset (Größe=$boxSize).")
        }
        return Box(type, offset, offset + headerSize, offset + boxSize)
    }

    private fun handlerType(source: MediaDataSource, box: Box): String {
        if (box.end - box.payload < 12L) return ""
        return String(read(source, box.payload + 8L, 4), Charsets.US_ASCII)
    }

    /** Returns duration in milliseconds and timescale, or null for unknown/zero duration. */
    private fun parseDuration(source: MediaDataSource, box: Box): Pair<Long, Long>? {
        val prefix = read(source, box.payload, 4)
        val version = prefix[0].toInt() and 0xff
        // Version 1 stores 64-bit creation/modification timestamps, a 32-bit
        // timescale, and an 64-bit duration: 28 bytes after version/flags.
        // Reading only 24 bytes silently truncated the duration to four bytes
        // and made ordinary v1 mvhd/mdhd boxes look like zero-duration tracks.
        if (version != 0 && version != 1) {
            throw IOException("Unsupported MP4 timing version " + version + " in '" + box.type + "'.")
        }
        val timing = if (version == 1) read(source, box.payload + 4L, 28)
            else read(source, box.payload + 4L, 16)
        val timescaleOffset = if (version == 1) 16 else 8
        val durationOffset = if (version == 1) 20 else 12
        val timescale = u32(timing, timescaleOffset)
        if (timescale <= 0L) return null
        val duration = if (version == 1) u64Big(timing, durationOffset)
            else BigInteger.valueOf(u32(timing, durationOffset))
        if (duration.signum() <= 0) return null
        val millis = duration.multiply(BigInteger.valueOf(1000L))
            .divide(BigInteger.valueOf(timescale))
        if (millis.signum() <= 0 || millis > BigInteger.valueOf(Long.MAX_VALUE)) return null
        return millis.toLong() to timescale
    }

    private fun read(source: MediaDataSource, position: Long, length: Int): ByteArray {
        if (position < 0L || length < 0 || position > source.size - length.toLong()) {
            throw IOException("MP4-Metadatenzugriff außerhalb der Dateigrenzen.")
        }
        val output = ByteArray(length)
        var filled = 0
        while (filled < length) {
            val count = source.readAt(position + filled, output, filled, length - filled)
            if (count <= 0) throw IOException("MP4-Metadaten konnten bei Byte $position nicht vollständig gelesen werden.")
            filled += count
        }
        return output
    }

    private fun u32(bytes: ByteArray, offset: Int): Long =
        ByteBuffer.wrap(bytes, offset, 4).order(ByteOrder.BIG_ENDIAN).int.toLong() and 0xffffffffL

    private fun u64(bytes: ByteArray, offset: Int): Long {
        val value = ByteBuffer.wrap(bytes, offset, 8).order(ByteOrder.BIG_ENDIAN).long
        if (value < 0L) throw IOException("MP4-Box verwendet eine nicht unterstützte Größe über Long.MAX_VALUE.")
        return value
    }

    private fun u64Big(bytes: ByteArray, offset: Int): BigInteger =
        BigInteger(1, bytes.copyOfRange(offset, offset + 8))
}
