package studio.zypher.rendernode

import java.net.URI
import java.util.Locale

/** Duration-scaled, per-file download policy for image learning. */
internal object ImageDownloadPolicy {
    const val MIN_DURATION_MS = 5L * 60_000L
    const val MAX_DURATION_MS = 6L * 60L * 60L * 1_000L

    // The requested five-minute allowance is 500 MB per file, not a run-wide budget.
    const val MIN_PER_FILE_BYTES = 500_000_000L
    const val MAX_PER_FILE_BYTES = 10_000_000_000L

    fun perFileLimitBytes(durationMs: Long): Long {
        val duration = durationMs.coerceIn(MIN_DURATION_MS, MAX_DURATION_MS)
        val span = MAX_DURATION_MS - MIN_DURATION_MS
        val byteSpan = MAX_PER_FILE_BYTES - MIN_PER_FILE_BYTES
        return MIN_PER_FILE_BYTES + (byteSpan * (duration - MIN_DURATION_MS) / span)
    }

    fun isArchiveResource(url: String, contentType: String, contentDisposition: String): Boolean {
        val path = runCatching { URI(url).rawPath.orEmpty() }
            .getOrDefault(url.substringBefore('?').substringBefore('#'))
            .lowercase(Locale.ROOT)
        val disposition = contentDisposition.lowercase(Locale.ROOT)
        val archivePath = Regex("""\.(zip|7z|rar|tar|tgz|gz|bz2|xz)(?:/|$|[;"\\s])""")
        val archiveMime = contentType.lowercase(Locale.ROOT).substringBefore(';').trim() in setOf(
            "application/zip", "application/x-zip-compressed", "application/x-7z-compressed",
            "application/vnd.rar", "application/x-rar-compressed", "application/x-tar",
            "application/gzip", "application/x-gzip", "application/x-bzip2", "application/x-xz"
        )
        return archiveMime || archivePath.containsMatchIn(path) || archivePath.containsMatchIn(disposition)
    }

    fun isArchiveSignature(bytes: ByteArray, count: Int): Boolean {
        if (count >= 4) {
            val a = bytes[0].toInt() and 0xff
            val b = bytes[1].toInt() and 0xff
            val c = bytes[2].toInt() and 0xff
            val d = bytes[3].toInt() and 0xff
            if (a == 0x50 && b == 0x4b && ((c == 0x03 && d == 0x04) ||
                    (c == 0x05 && d == 0x06) || (c == 0x07 && d == 0x08))) return true
            if (a == 0x52 && b == 0x61 && c == 0x72 && d == 0x21) return true
            if (a == 0x37 && b == 0x7a && c == 0xbc && d == 0xaf) return true
        }
        return count >= 2 && (bytes[0].toInt() and 0xff) == 0x1f &&
            (bytes[1].toInt() and 0xff) == 0x8b
    }
}
