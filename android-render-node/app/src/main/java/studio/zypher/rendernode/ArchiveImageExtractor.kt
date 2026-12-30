package studio.zypher.rendernode

import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.io.InputStream
import java.util.Locale
import java.util.zip.GZIPInputStream
import java.util.zip.ZipInputStream

/**
 * Bounded, streaming archive extraction for on-device image learning.
 * Entry names are provenance only; output names are generated locally to prevent ZIP Slip.
 */
internal object ArchiveImageExtractor {
    data class ExtractedImage(val file: File, val entryPath: String, val bytes: Long)
    data class Result(
        val format: String,
        val images: List<ExtractedImage>,
        val entriesInspected: Int,
        val entriesSkipped: Int,
        val expandedBytes: Long,
        val reasonCounts: Map<String, Int>
    )

    private const val MAX_ENTRIES = 2_000
    private const val MAX_ENTRY_BYTES = 4_000_000_000L
    private const val MAX_EXPANDED_BYTES = 8_000_000_000L
    private const val STORAGE_RESERVE = 96L * 1024L * 1024L
    private const val MAX_COMPRESSION_RATIO = 250L

    fun extract(
        archive: File,
        destination: File,
        perFileLimitBytes: Long,
        shouldStop: () -> Boolean
    ): Result {
        require(archive.isFile && archive.length() > 0L) { "Archivdatei fehlt oder ist leer." }
        destination.mkdirs()
        val signature = ByteArray(8)
        FileInputStream(archive).use { it.read(signature) }
        return when {
            signature.size >= 4 && signature[0] == 0x50.toByte() && signature[1] == 0x4b.toByte() ->
                extractZip(archive, destination, perFileLimitBytes, shouldStop)
            signature.size >= 2 && signature[0] == 0x1f.toByte() && signature[1] == 0x8b.toByte() ->
                extractGzip(archive, destination, perFileLimitBytes, shouldStop)
            isTar(archive) -> extractTar(archive, destination, perFileLimitBytes, shouldStop)
            else -> throw IllegalArgumentException("Archivformat nicht unterstützt. Unterstützt: ZIP, TAR, GZIP/TAR.GZ.")
        }
    }

    private fun extractZip(archive: File, destination: File, perFileLimit: Long, shouldStop: () -> Boolean): Result {
        val images = mutableListOf<ExtractedImage>()
        val reasons = linkedMapOf<String, Int>()
        var inspected = 0
        var skipped = 0
        var expanded = 0L
        ZipInputStream(BufferedInputStream(FileInputStream(archive))).use { zip ->
            while (true) {
                checkStop(shouldStop)
                val entry = zip.nextEntry ?: break
                inspected++
                if (inspected > MAX_ENTRIES) throw IllegalStateException("Archiv enthält mehr als $MAX_ENTRIES Einträge.")
                val name = entry.name
                if (entry.isDirectory) {
                    drainZipEntry(zip, archive.length(), expanded, shouldStop)
                    skipped++; bump(reasons, "directory"); zip.closeEntry(); continue
                }
                if (!isImageName(name)) {
                    expanded += drainZipEntry(zip, archive.length(), expanded, shouldStop)
                    skipped++; bump(reasons, "non_image_or_nested_archive"); zip.closeEntry(); continue
                }
                val output = File(destination, "archive-image-${images.size}.tmp")
                val count = copyBounded(zip, output, archive.length(), perFileLimit, expanded, destination, shouldStop)
                expanded += count
                if (count == 0L || !hasRasterSignature(output)) {
                    output.delete(); skipped++; bump(reasons, "invalid_image_signature")
                } else images += ExtractedImage(output, name, count)
                zip.closeEntry()
            }
        }
        return Result("zip", images, inspected, skipped, expanded, reasons)
    }

    private fun extractGzip(archive: File, destination: File, perFileLimit: Long, shouldStop: () -> Boolean): Result {
        if (isGzipTar(archive)) {
            val expandedTar = File(destination, "archive-payload.tar")
            GZIPInputStream(BufferedInputStream(FileInputStream(archive))).use { input ->
                copyBounded(input, expandedTar, archive.length(), perFileLimit, 0L, destination, shouldStop)
            }
            return try { extractTar(expandedTar, destination, perFileLimit, shouldStop) }
            finally { expandedTar.delete() }
        }
        val output = File(destination, "archive-image-0.tmp")
        val bytes = GZIPInputStream(BufferedInputStream(FileInputStream(archive))).use {
            copyBounded(it, output, archive.length(), perFileLimit, 0L, destination, shouldStop)
        }
        return if (bytes > 0L && hasRasterSignature(output)) {
            Result("gzip", listOf(ExtractedImage(output, archive.name, bytes)), 1, 0, bytes, emptyMap())
        } else {
            output.delete()
            Result("gzip", emptyList(), 1, 1, bytes, mapOf("invalid_image_signature" to 1))
        }
    }

    private fun extractTar(archive: File, destination: File, perFileLimit: Long, shouldStop: () -> Boolean): Result {
        val images = mutableListOf<ExtractedImage>()
        val reasons = linkedMapOf<String, Int>()
        var inspected = 0
        var skipped = 0
        var expanded = 0L
        FileInputStream(archive).buffered().use { input ->
            val header = ByteArray(512)
            while (true) {
                checkStop(shouldStop)
                readFullyOrEof(input, header) ?: break
                if (header.all { it == 0.toByte() }) break
                inspected++
                if (inspected > MAX_ENTRIES) throw IllegalStateException("Archiv enthält mehr als $MAX_ENTRIES Einträge.")
                val name = tarString(header, 0, 100)
                val prefix = tarString(header, 345, 155)
                val entryName = if (prefix.isBlank()) name else "$prefix/$name"
                val size = tarOctal(header, 124, 12)
                val type = header[156].toInt().toChar()
                val isRegular = type == '\u0000' || type == '0'
                if (!isRegular || !isImageName(entryName)) {
                    skipFully(input, size, shouldStop)
                    skipPadding(input, size, shouldStop)
                    skipped++
                    bump(reasons, if (!isRegular) "link_or_special_entry" else "non_image_or_nested_archive")
                    continue
                }
                if (size > perFileLimit || size > MAX_ENTRY_BYTES) throw IllegalStateException("Archivbild überschreitet das Einzeldatei-Limit.")
                val output = File(destination, "archive-image-${images.size}.tmp")
                val written = copyExactlyBounded(input, output, size, archive.length(), expanded, destination, shouldStop)
                expanded += written
                skipPadding(input, size, shouldStop)
                if (written == 0L || !hasRasterSignature(output)) {
                    output.delete(); skipped++; bump(reasons, "invalid_image_signature")
                } else images += ExtractedImage(output, entryName, written)
            }
        }
        return Result("tar", images, inspected, skipped, expanded, reasons)
    }

    private fun drainZipEntry(
        input: InputStream,
        compressedBytes: Long,
        alreadyExpanded: Long,
        shouldStop: () -> Boolean
    ): Long {
        val cap = minOf(MAX_ENTRY_BYTES, MAX_EXPANDED_BYTES - alreadyExpanded)
        var total = 0L
        val buffer = ByteArray(64 * 1024)
        while (true) {
            checkStop(shouldStop)
            val n = input.read(buffer)
            if (n < 0) break
            total += n
            if (total > cap) throw IllegalStateException("Nichtbild-Eintrag überschreitet die Archiv-Expansionsgrenze.")
            if (compressedBytes > 0L && total / compressedBytes.coerceAtLeast(1L) > MAX_COMPRESSION_RATIO) {
                throw IllegalStateException("Archiv-Kompressionsverhältnis überschreitet die ZIP-Bomben-Schutzgrenze.")
            }
        }
        return total
    }

    private fun copyBounded(
        input: InputStream, output: File, compressedBytes: Long, perFileLimit: Long,
        alreadyExpanded: Long, destination: File, shouldStop: () -> Boolean
    ): Long {
        val cap = minOf(perFileLimit, MAX_ENTRY_BYTES, MAX_EXPANDED_BYTES - alreadyExpanded,
            (destination.usableSpace - STORAGE_RESERVE).coerceAtLeast(0L))
        var total = 0L
        try {
            output.outputStream().buffered().use { out ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    checkStop(shouldStop)
                    val n = input.read(buffer)
                    if (n < 0) break
                    total += n
                    if (total > cap) throw IllegalStateException("Entpackte Datei überschreitet Speicher- oder Einzeldateigrenze.")
                    if (compressedBytes > 0L && total / compressedBytes.coerceAtLeast(1L) > MAX_COMPRESSION_RATIO) {
                        throw IllegalStateException("Archiv-Kompressionsverhältnis überschreitet die ZIP-Bomben-Schutzgrenze.")
                    }
                    out.write(buffer, 0, n)
                }
            }
            return total
        } catch (error: Throwable) {
            output.delete()
            throw error
        }
    }

    private fun copyExactlyBounded(
        input: InputStream, output: File, size: Long, compressedBytes: Long,
        alreadyExpanded: Long, destination: File, shouldStop: () -> Boolean
    ): Long {
        val cap = minOf(size, MAX_ENTRY_BYTES, MAX_EXPANDED_BYTES - alreadyExpanded,
            (destination.usableSpace - STORAGE_RESERVE).coerceAtLeast(0L))
        if (size > cap) throw IllegalStateException("TAR-Eintrag überschreitet Speicher- oder Einzeldateigrenze.")
        var remaining = size
        var total = 0L
        try {
            output.outputStream().buffered().use { out ->
                val buffer = ByteArray(64 * 1024)
                while (remaining > 0L) {
                    checkStop(shouldStop)
                    val n = input.read(buffer, 0, minOf(buffer.size.toLong(), remaining).toInt())
                    if (n < 0) throw IllegalStateException("TAR-Eintrag ist abgeschnitten.")
                    out.write(buffer, 0, n)
                    total += n
                    remaining -= n
                }
            }
            if (compressedBytes > 0L && total / compressedBytes.coerceAtLeast(1L) > MAX_COMPRESSION_RATIO) {
                output.delete()
                throw IllegalStateException("Archiv-Kompressionsverhältnis überschreitet die Schutzgrenze.")
            }
            return total
        } catch (error: Throwable) {
            output.delete()
            throw error
        }
    }

    private fun isGzipTar(file: File): Boolean = runCatching {
        GZIPInputStream(BufferedInputStream(FileInputStream(file))).use { input ->
            val header = ByteArray(512)
            var offset = 0
            while (offset < header.size) {
                val n = input.read(header, offset, header.size - offset)
                if (n < 0) return@use false
                offset += n
            }
            String(header, 257, 5, Charsets.US_ASCII) == "ustar"
        }
    }.getOrDefault(false)

    private fun isTar(file: File): Boolean = runCatching {
        FileInputStream(file).use { input ->
            val header = ByteArray(512)
            var offset = 0
            while (offset < header.size) {
                val n = input.read(header, offset, header.size - offset)
                if (n < 0) return@use false
                offset += n
            }
            String(header, 257, 5, Charsets.US_ASCII) == "ustar"
        }
    }.getOrDefault(false)

    private fun isImageName(path: String): Boolean {
        val name = path.substringAfterLast('/').lowercase(Locale.ROOT)
        return name.endsWith(".jpg") || name.endsWith(".jpeg") || name.endsWith(".png") ||
            name.endsWith(".webp") || name.endsWith(".gif") || name.endsWith(".bmp") ||
            name.endsWith(".avif") || name.endsWith(".heic") || name.endsWith(".heif")
    }

    private fun hasRasterSignature(file: File): Boolean {
        val b = ByteArray(12)
        val n = runCatching { FileInputStream(file).use { it.read(b) } }.getOrDefault(-1)
        if (n >= 8 && b.copyOfRange(0, 8).contentEquals(byteArrayOf(0x89.toByte(), 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a))) return true
        if (n >= 3 && b[0] == 0xff.toByte() && b[1] == 0xd8.toByte() && b[2] == 0xff.toByte()) return true
        if (n >= 6 && (String(b, 0, 6, Charsets.US_ASCII) == "GIF87a" || String(b, 0, 6, Charsets.US_ASCII) == "GIF89a")) return true
        if (n >= 12 && String(b, 0, 4, Charsets.US_ASCII) == "RIFF" && String(b, 8, 4, Charsets.US_ASCII) == "WEBP") return true
        if (n >= 2 && b[0] == 'B'.code.toByte() && b[1] == 'M'.code.toByte()) return true
        return false
    }

    private fun tarString(bytes: ByteArray, offset: Int, length: Int): String =
        String(bytes, offset, length, Charsets.UTF_8).substringBefore('\u0000').trim()

    private fun tarOctal(bytes: ByteArray, offset: Int, length: Int): Long {
        val raw = String(bytes, offset, length, Charsets.US_ASCII).trim('\u0000', ' ')
        return raw.ifBlank { "0" }.toLongOrNull(8) ?: throw IllegalArgumentException("Ungültige TAR-Größe.")
    }

    private fun readFullyOrEof(input: InputStream, bytes: ByteArray): ByteArray? {
        var offset = 0
        while (offset < bytes.size) {
            val n = input.read(bytes, offset, bytes.size - offset)
            if (n < 0) return if (offset == 0) null else throw IllegalStateException("Abgeschnittener TAR-Header.")
            offset += n
        }
        return bytes
    }

    private fun skipFully(input: InputStream, count: Long, shouldStop: () -> Boolean) {
        var remaining = count
        while (remaining > 0L) {
            checkStop(shouldStop)
            val n = input.skip(remaining)
            if (n <= 0L) {
                if (input.read() < 0) throw IllegalStateException("Abgeschnittener TAR-Eintrag.")
                remaining--
            } else remaining -= n
        }
    }

    private fun skipPadding(input: InputStream, size: Long, shouldStop: () -> Boolean) {
        val padding = (512L - size % 512L) % 512L
        skipFully(input, padding, shouldStop)
    }

    private fun checkStop(shouldStop: () -> Boolean) {
        if (shouldStop()) throw InterruptedException("Archivverarbeitung durch Abbruch oder Laufzeitende sofort beendet.")
    }

    private fun bump(map: MutableMap<String, Int>, key: String) { map[key] = (map[key] ?: 0) + 1 }
}
