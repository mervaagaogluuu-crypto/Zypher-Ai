package studio.zypher.rendernode

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ImageDownloadPolicyTest {
    @Test
    fun fiveMinuteLimitIsFiveHundredMegabytesPerFile() {
        assertEquals(500_000_000L, ImageDownloadPolicy.perFileLimitBytes(5L * 60_000L))
    }

    @Test
    fun threeHourLimitInterpolatesLinearly() {
        assertEquals(2_225_352_112L, ImageDownloadPolicy.perFileLimitBytes(3L * 60L * 60L * 1_000L))
    }

    @Test
    fun sixHourLimitIsFourGigabytesPerFileAndNeverGrowsFurther() {
        val sixHours = 6L * 60L * 60L * 1_000L
        assertEquals(4_000_000_000L, ImageDownloadPolicy.perFileLimitBytes(sixHours))
        assertEquals(4_000_000_000L, ImageDownloadPolicy.perFileLimitBytes(sixHours * 2))
    }

    @Test
    fun durationsBelowFiveMinutesUseTheFiveMinuteFloor() {
        assertEquals(500_000_000L, ImageDownloadPolicy.perFileLimitBytes(1L))
    }

    @Test
    fun archiveUrlsAndHeadersAreClassifiedBeforeImageFallback() {
        assertTrue(ImageDownloadPolicy.isArchiveResource(
            "https://zenodo.org/api/records/17485502/files/dataset.zip/content",
            "application/octet-stream", ""
        ))
        assertTrue(ImageDownloadPolicy.isArchiveResource(
            "https://cdn.example.org/download",
            "application/zip", ""
        ))
        assertTrue(ImageDownloadPolicy.isArchiveResource(
            "https://cdn.example.org/download",
            "application/octet-stream", "attachment; filename=images.zip"
        ))
        assertFalse(ImageDownloadPolicy.isArchiveResource(
            "https://cdn.example.org/photo.webp", "image/webp", ""
        ))
    }

    @Test
    fun tarAndGzipArchiveSuffixesAreRecognized() {
        assertTrue(ImageDownloadPolicy.isArchiveResource("https://cdn.example.org/art.tar.gz", "application/octet-stream", ""))
        assertTrue(ImageDownloadPolicy.isArchiveResource("https://cdn.example.org/art.tgz", "application/octet-stream", ""))
        assertTrue(ImageDownloadPolicy.isArchiveResource("https://cdn.example.org/art.tar", "application/octet-stream", ""))
    }

    @Test
    fun extractedImageWithArchiveProvenanceIsNotRecursivelyTreatedAsArchive() {
        assertFalse(ImageDownloadPolicy.shouldExtractArchive(
            "/cache/archive-image-0.tmp",
            "https://www.texturecan.com/downloads/metal_0084.zip#archive-entry=metal_0084_ao_1k.jpg",
            "image/jpeg", "", false
        ))
        assertTrue(ImageDownloadPolicy.shouldExtractArchive(
            null, "https://cdn.example.org/metal_0084.zip",
            "application/octet-stream", "", false
        ))
    }

    @Test
    fun archiveMagicBytesAreRecognized() {
        assertTrue(ImageDownloadPolicy.isArchiveSignature(
            byteArrayOf(0x50, 0x4b, 0x03, 0x04), 4
        ))
        assertTrue(ImageDownloadPolicy.isArchiveSignature(
            byteArrayOf(0x1f, 0x8b.toByte()), 2
        ))
        assertFalse(ImageDownloadPolicy.isArchiveSignature(
            byteArrayOf(0x89.toByte(), 0x50, 0x4e, 0x47), 4
        ))
    }
}
