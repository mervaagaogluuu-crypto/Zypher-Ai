package studio.zypher.rendernode

import android.media.MediaDataSource
import java.io.IOException
import java.io.InterruptedIOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.LinkedHashMap
import java.util.concurrent.atomic.AtomicLong

/**
 * Random-access HTTP reader backed by a four-block in-memory LRU.
 * It refuses servers that do not honor byte ranges, so a full video response
 * can never silently become a local download.
 */
internal class HttpRangeMediaDataSource(
    private val sourceUrl: String,
    private val cancelled: () -> Boolean
) : MediaDataSource() {
    companion object {
        private const val BLOCK_BYTES = 256 * 1024
        private const val MAX_BLOCKS = 4
        private const val USER_AGENT = "ZypherAI-Android/1.9.9"
    }

    private val cache = object : LinkedHashMap<Long, ByteArray>(MAX_BLOCKS, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, ByteArray>?): Boolean =
            size > MAX_BLOCKS
    }
    private val bytesReadCounter = AtomicLong(0L)
    private val totalBytes: Long = probeRangeSupport()
    @Volatile private var closed = false

    val networkBytesRead: Long
        get() = bytesReadCounter.get()

    override fun getSize(): Long = totalBytes

    @Synchronized
    override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int {
        if (closed) throw IOException("Video-Stream wurde bereits geschlossen.")
        if (position < 0L || offset < 0 || size < 0 || offset + size > buffer.size) {
            throw IndexOutOfBoundsException("Ungültiger HTTP-Range-Lesezugriff.")
        }
        if (size == 0) return 0
        if (position >= totalBytes) return -1

        var cursor = position
        var destinationOffset = offset
        var remaining = minOf(size.toLong(), totalBytes - position).toInt()
        val requested = remaining

        while (remaining > 0) {
            if (cancelled()) throw InterruptedIOException("Streaming wurde pausiert.")
            val blockIndex = cursor / BLOCK_BYTES
            val blockStart = blockIndex * BLOCK_BYTES
            val block = cache[blockIndex] ?: fetchBlock(blockIndex).also { cache[blockIndex] = it }
            val inBlock = (cursor - blockStart).toInt()
            if (inBlock >= block.size) break
            val count = minOf(remaining, block.size - inBlock)
            System.arraycopy(block, inBlock, buffer, destinationOffset, count)
            cursor += count
            destinationOffset += count
            remaining -= count
        }
        return if (remaining == requested) -1 else requested - remaining
    }

    private fun probeRangeSupport(): Long {
        val connection = (URL(sourceUrl).openConnection() as HttpURLConnection).apply {
            connectTimeout = 20_000
            readTimeout = 30_000
            instanceFollowRedirects = true
            requestMethod = "GET"
            setRequestProperty("User-Agent", USER_AGENT)
            setRequestProperty("Accept-Encoding", "identity")
            setRequestProperty("Range", "bytes=0-0")
        }
        try {
            if (cancelled()) throw InterruptedIOException("Streaming wurde pausiert.")
            val code = connection.responseCode
            if (code != HttpURLConnection.HTTP_PARTIAL) {
                throw IOException("Quelle unterstützt kein HTTP-Range-Streaming (HTTP $code). Vollständiger Download wird aus Speichergründen nicht gestartet.")
            }
            val range = connection.getHeaderField("Content-Range")
                ?: throw IOException("Quelle liefert keinen Content-Range-Header.")
            val match = Regex("^bytes\\s+0-0/(\\d+)$").find(range)
                ?: throw IOException("Ungültiger Content-Range-Header: $range")
            val length = match.groupValues[1].toLongOrNull()
                ?: throw IOException("Videogröße konnte nicht gelesen werden.")
            if (length <= 0L) throw IOException("Videoquelle ist leer.")
            connection.inputStream.use { input ->
                if (input.read() < 0) throw IOException("Videoquelle lieferte keine Daten.")
            }
            return length
        } finally {
            connection.disconnect()
        }
    }

    private fun fetchBlock(blockIndex: Long): ByteArray {
        if (cancelled()) throw InterruptedIOException("Streaming wurde pausiert.")
        val start = blockIndex * BLOCK_BYTES
        val end = minOf(totalBytes - 1L, start + BLOCK_BYTES - 1L)
        val connection = (URL(sourceUrl).openConnection() as HttpURLConnection).apply {
            connectTimeout = 20_000
            readTimeout = 45_000
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", USER_AGENT)
            setRequestProperty("Accept-Encoding", "identity")
            setRequestProperty("Range", "bytes=$start-$end")
        }
        try {
            val code = connection.responseCode
            if (code != HttpURLConnection.HTTP_PARTIAL) {
                throw IOException("HTTP-Range-Block fehlgeschlagen (HTTP $code). Vollständiger Download wird nicht zugelassen.")
            }
            val range = connection.getHeaderField("Content-Range")
                ?: throw IOException("HTTP-Range-Block ohne Content-Range.")
            val match = Regex("^bytes\\s+(\\d+)-(\\d+)/(\\d+)$").find(range)
                ?: throw IOException("Ungültiger Content-Range-Header: $range")
            val actualStart = match.groupValues[1].toLong()
            val actualEnd = match.groupValues[2].toLong()
            val actualTotal = match.groupValues[3].toLong()
            if (actualStart != start || actualEnd != end || actualTotal != totalBytes) {
                throw IOException("HTTP-Range-Antwort passt nicht zur angeforderten Videoposition.")
            }
            val bytes = connection.inputStream.use { it.readBytes() }
            val expected = (end - start + 1L).toInt()
            if (bytes.size != expected) throw IOException("HTTP-Range-Block unvollständig: ${bytes.size} statt $expected Bytes.")
            bytesReadCounter.addAndGet(bytes.size.toLong())
            return bytes
        } finally {
            connection.disconnect()
        }
    }

    @Synchronized
    override fun close() {
        closed = true
        cache.clear()
    }
}
