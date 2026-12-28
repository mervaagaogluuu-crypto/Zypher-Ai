package studio.zypher.rendernode

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress

class PublicWebMediaCatalogPolicyTest {
    @Test
    fun normalizationPreservesEncodedPathAndQueryOctets() {
        val normalized = PublicWebMediaCatalog.normalizePublicUrl(
            "HTTPS://CDN.Example:443/a%2Fb%20c/%25file?token=a%2Bb%3D%26x%3D1&plus=a+b#fragment"
        )
        assertEquals(
            "https://cdn.example/a%2Fb%20c/%25file?token=a%2Bb%3D%26x%3D1&plus=a+b",
            normalized
        )
    }

    @Test
    fun normalizationEncodesUnicodeWithoutDoubleEncodingExistingEscapes() {
        val normalized = PublicWebMediaCatalog.normalizePublicUrl(
            "https://CDN.Example/café/%2F/%252F?signature=%2B%2F%3D"
        )
        assertEquals(
            "https://cdn.example/caf%C3%A9/%2F/%252F?signature=%2B%2F%3D",
            normalized
        )
    }

    @Test
    fun normalizationRejectsCredentialsAndNonHttpsSchemes() {
        assertNull(PublicWebMediaCatalog.normalizePublicUrl("https://user:pass@example.com/video"))
        assertNull(PublicWebMediaCatalog.normalizePublicUrl("http://example.com/video"))
        assertNull(PublicWebMediaCatalog.normalizePublicUrl("https:///missing-host"))
    }

    @Test
    fun ipv4SpecialPurposeRangesAreRejectedWithoutBlockingDocumentedGlobalExceptions() {
        val blocked = listOf(
            "0.1.2.3", "10.1.2.3", "100.64.0.1", "100.127.255.254",
            "127.0.0.1", "169.254.1.1", "172.16.0.1", "172.31.255.254",
            "192.0.0.8", "192.0.0.11", "192.0.2.1", "192.88.99.1",
            "192.168.1.1", "198.18.0.1", "198.19.255.254",
            "198.51.100.1", "203.0.113.1", "224.0.0.1", "240.0.0.1"
        )
        blocked.forEach { address ->
            assertFalse("$address must be rejected", isPublic(address))
        }
        listOf("192.0.0.9", "192.0.0.10", "192.31.196.1", "192.52.193.1", "192.175.48.1", "1.1.1.1")
            .forEach { address -> assertTrue("$address must remain globally reachable", isPublic(address)) }
    }

    @Test
    fun ipv6SpecialPurposeAndTransitionRangesAreRejected() {
        val blocked = listOf(
            "::", "::1", "fc00::1", "fe80::1", "2001:0::1", "2001:1::1",
            "2001:2::1", "2001:db8::1", "2002:0808:0808::1", "3fff::1",
            "ff02::1", "::ffff:192.168.1.1"
        )
        blocked.forEach { address -> assertFalse("$address must be rejected", isPublic(address)) }
        assertTrue(isPublic("2606:4700:4700::1111"))
    }

    private fun isPublic(value: String): Boolean {
        val address = InetAddress.getByName(value)
        assertNotNull(address)
        return PublicWebMediaCatalog.isGloballyRoutable(address)
    }
}
