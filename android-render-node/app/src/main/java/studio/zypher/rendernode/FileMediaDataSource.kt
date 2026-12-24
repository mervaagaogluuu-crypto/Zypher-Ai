package studio.zypher.rendernode

import android.media.MediaDataSource
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile

/**
 * Random-access adapter for a verified local video cache file.
 * Android's MP4 parser and the ISO-BMFF fallback now inspect the same bytes.
 */
internal class FileMediaDataSource(file: File) : MediaDataSource() {
    private val handle = RandomAccessFile(file, "r")
    private val fileLength = handle.length()
    @Volatile private var closed = false

    override fun getSize(): Long = fileLength

    @Synchronized
    override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int {
        if (closed) throw IOException("Lokale Videodatei wurde bereits geschlossen.")
        if (position < 0L || offset < 0 || size < 0 || offset > buffer.size - size) {
            throw IndexOutOfBoundsException("Ungültiger lokaler MP4-Lesezugriff.")
        }
        if (size == 0) return 0
        if (position >= fileLength) return -1
        val count = minOf(size.toLong(), fileLength - position).toInt()
        handle.seek(position)
        val read = handle.read(buffer, offset, count)
        if (read < 0) throw IOException("Lokale MP4-Datei endete unerwartet bei Byte $position.")
        return read
    }

    @Synchronized
    override fun close() {
        if (!closed) {
            closed = true
            handle.close()
        }
    }
}
