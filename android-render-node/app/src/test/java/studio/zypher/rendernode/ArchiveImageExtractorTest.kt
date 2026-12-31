package studio.zypher.rendernode

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.util.zip.GZIPOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class ArchiveImageExtractorTest {
    private val pngHeader = byteArrayOf(
        0x89.toByte(), 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a
    )

    @Test
    fun zipExtractsImagesToGeneratedPathsAndSkipsNestedArchives() {
        val root = Files.createTempDirectory("zypher-archive-test").toFile()
        try {
            val archive = File(root, "samples.zip")
            ZipOutputStream(FileOutputStream(archive)).use { zip ->
                zip.putNextEntry(ZipEntry("../../outside.png"))
                zip.write(pngHeader)
                zip.closeEntry()
                zip.putNextEntry(ZipEntry("nested/another.zip"))
                zip.write(byteArrayOf(1, 2, 3))
                zip.closeEntry()
                zip.putNextEntry(ZipEntry("notes.txt"))
                zip.write("not an image".toByteArray())
                zip.closeEntry()
            }
            val result = ArchiveImageExtractor.extract(archive, File(root, "out"), 500_000_000L) { false }
            assertEquals("zip", result.format)
            assertEquals(1, result.images.size)
            assertEquals("../../outside.png", result.images.single().entryPath)
            assertTrue(result.images.single().file.canonicalPath.startsWith(File(root, "out").canonicalPath))
            assertEquals(2, result.entriesSkipped)
            assertFalse(File(root, "outside.png").exists())
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun gzipImagePayloadIsExtractedAsOneTemporaryImage() {
        val root = Files.createTempDirectory("zypher-gzip-test").toFile()
        try {
            val archive = File(root, "payload.gz")
            GZIPOutputStream(FileOutputStream(archive)).use { it.write(pngHeader) }
            val result = ArchiveImageExtractor.extract(archive, File(root, "out"), 500_000_000L) { false }
            assertEquals("gzip", result.format)
            assertEquals(1, result.images.size)
            assertEquals(8L, result.images.single().bytes)
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun archiveProcessingStopsImmediatelyWhenCancellationIsRequested() {
        val root = Files.createTempDirectory("zypher-stop-test").toFile()
        try {
            val archive = File(root, "samples.zip")
            ZipOutputStream(FileOutputStream(archive)).use { zip ->
                zip.putNextEntry(ZipEntry("sample.png"))
                zip.write(pngHeader)
                zip.closeEntry()
            }
            var checks = 0
            val stopped = runCatching {
                ArchiveImageExtractor.extract(archive, File(root, "out"), 500_000_000L) {
                    checks++
                    checks > 1
                }
            }
            assertTrue(stopped.isFailure)
            assertTrue(stopped.exceptionOrNull() is InterruptedException)
        } finally {
            root.deleteRecursively()
        }
    }
}
