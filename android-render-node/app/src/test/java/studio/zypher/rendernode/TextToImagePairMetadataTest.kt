package studio.zypher.rendernode

import org.junit.Assert.*
import org.junit.Test

class TextToImagePairMetadataTest {
    @Test fun onlyExactImagePromptRecordsWithPermissiveLicenseAreAccepted() {
        val image = "https://cdn.example.org/sample.png"
        val valid = """<script type="application/ld+json">{"@type":"ImageObject","contentUrl":"$image","prompt":"cinematic portrait, soft rim lighting","license":"CC BY 4.0"}</script>"""
        assertEquals("cinematic portrait, soft rim lighting", TextToImagePairMetadata.extractForImage(valid, image)?.prompt)
    }

    @Test fun unrelatedPromptOrDifferentImageIsNotPaired() {
        val image = "https://cdn.example.org/sample.png"
        val html = """<script type="application/ld+json">{"image":"https://cdn.example.org/other.png","prompt":"a detailed fantasy city at dusk","license":"CC0"}</script>"""
        assertNull(TextToImagePairMetadata.extractForImage(html, image))
    }

    @Test fun unknownAndRestrictedPromptLicensesFailClosed() {
        val image = "https://cdn.example.org/sample.png"
        val unknown = """<script type="application/ld+json">{"image":"$image","prompt":"a detailed fantasy city at dusk"}</script>"""
        val nonCommercial = """<script type="application/ld+json">{"image":"$image","prompt":"a detailed fantasy city at dusk","license":"CC BY-NC 4.0"}</script>"""
        val shareAlike = """<script type="application/ld+json">{"image":"$image","prompt":"a detailed fantasy city at dusk","license":"CC BY-SA 4.0"}</script>"""
        assertNull(TextToImagePairMetadata.extractForImage(unknown, image))
        assertNull(TextToImagePairMetadata.extractForImage(nonCommercial, image))
        assertNull(TextToImagePairMetadata.extractForImage(shareAlike, image))
    }

    @Test fun pairSourceDetectionIsAdditiveAndOpenEnded() {
        assertTrue(TextToImagePairMetadata.looksLikePairSource("Diffusion dataset", "https://example.org/data"))
        assertFalse(TextToImagePairMetadata.looksLikePairSource("Landscape photo", "https://example.org/image"))
    }

    @Test fun promptChangesTheSharedImageFeatureTarget() {
        val image = FloatArray(64) { 0.1f }
        val first = combineImageAndPromptFeatures(image, "red car on a mountain road")
        val second = combineImageAndPromptFeatures(image, "blue ocean under cloudy sky")
        assertFalse(first.contentEquals(second))
        assertEquals(64, first.size)
        assertTrue(first.all { it in -1f..1f })
    }
}
