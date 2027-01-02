package studio.zypher.rendernode

import org.json.JSONArray
import org.json.JSONObject

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import java.net.InetAddress

class PublicWebMediaCatalogPolicyTest {
    @Test
    fun imageDiscoveryReservesTimeForCandidateProcessing() {
        assertFalse(PublicWebMediaCatalog.imageDiscoveryShouldStop(199_999L, 300_000L, false))
        assertTrue(PublicWebMediaCatalog.imageDiscoveryShouldStop(200_000L, 300_000L, false))
        assertTrue(PublicWebMediaCatalog.imageDiscoveryShouldStop(0L, 300_000L, true))
        assertTrue(PublicWebMediaCatalog.imageDiscoveryShouldStop(120_000L, 120_000L, false))
    }

    @Test
    fun imageBootstrapYieldsBeforeTheRunDeadline() {
        assertFalse(PublicWebMediaCatalog.shouldStopImageBootstrap(
            PublicWebMediaCatalog.IMAGE_BOOTSTRAP_MAX_DURATION_MS - 1L, false
        ))
        assertTrue(PublicWebMediaCatalog.shouldStopImageBootstrap(
            PublicWebMediaCatalog.IMAGE_BOOTSTRAP_MAX_DURATION_MS, false
        ))
        assertTrue(PublicWebMediaCatalog.shouldStopImageBootstrap(0L, true))
    }

    @Test
    fun profileAndThumbnailImagesAreFilteredWithoutBlockingOrdinaryArtwork() {
        assertTrue(PublicWebMediaCatalog.isLikelyProfileOrThumbnailImage("https://a.deviantart.net/avatars-big/r/i/risachantag.jpg"))
        assertTrue(PublicWebMediaCatalog.isLikelyProfileOrThumbnailImage("https://cdn.example.org/art/thumbnail/painting.jpg"))
        assertTrue(PublicWebMediaCatalog.isLikelyProfileOrThumbnailImage("https://cdn.example.org/users/42/image.jpg", "<img class='user-avatar' src='x'>"))
        assertFalse(PublicWebMediaCatalog.isLikelyProfileOrThumbnailImage("https://cdn.example.org/artworks/painting-01.jpg", "<img class='artwork-image'>"))
    }

    @Test
    fun resumedCandidatesKeepOriginAndFreshApprovedRightsEvidenceCanReplaceOlderMetadata() {
        fun candidate(origin: String, license: String, licenseUrl: String) = JSONObject()
            .put("title", "Test image")
            .put("sourcePage", "https://museum.example.org/object/1")
            .put("discoveryOrigin", origin)
            .put("imageinfo", JSONArray().put(JSONObject()
                .put("url", "https://cdn.example.org/image.jpg")
                .put("license", license)
                .put("licenseUrl", licenseUrl)
                .put("copyrighted", "False")
                .put("mime", "image/jpeg")))

        val resumed = candidate("fresh_page", "CC0 1.0", "https://creativecommons.org/publicdomain/zero/1.0/")
        val approvedApi = candidate("rights_api", "CC0 1.0", "https://creativecommons.org/publicdomain/zero/1.0/")
        val merged = PublicWebMediaCatalog.mergeResumedAndDiscoveredImageCandidates(
            listOf(resumed), listOf(approvedApi), 60
        )
        assertEquals(1, merged.size)
        assertEquals("rights_api", merged.single().optString("discoveryOrigin"))
        assertFalse(merged.single().optBoolean("resumedFromPreviousRun"))

        val unknownApi = candidate("rights_api", "", "")
        val retained = PublicWebMediaCatalog.mergeResumedAndDiscoveredImageCandidates(
            listOf(resumed), listOf(unknownApi), 60
        )
        assertEquals("fresh_page", retained.single().optString("discoveryOrigin"))
        assertTrue(retained.single().optBoolean("resumedFromPreviousRun"))
    }

    @Test
    fun knownUrlIsOnlyTerminalWhenLearnedDuplicateOrExplicitlyTerminal() {
        val url = "https://cdn.example.org/image.jpg"
        assertFalse(PublicWebMediaCatalog.isImageUrlAlreadyHandled(url, emptySet(), emptySet(), emptySet()))
        assertTrue(PublicWebMediaCatalog.isImageUrlAlreadyHandled(url, setOf(url), emptySet(), emptySet()))
        assertTrue(PublicWebMediaCatalog.isImageUrlAlreadyHandled(url, emptySet(), setOf(url), emptySet()))
        assertTrue(PublicWebMediaCatalog.isImageUrlAlreadyHandled(url, emptySet(), emptySet(), setOf(url)))
    }

    @Test
    fun exhaustedVisitedFrontierTriggersFreshBootstrapInsteadOfZeroPageLoop() {
        val old = "https://example.org/old-page"
        val fresh = "https://example.org/fresh-page"
        assertTrue(PublicWebMediaCatalog.shouldRefreshImageBootstrap(
            listOf(old), setOf(old), emptyMap(), 0, 1_000L
        ))
        assertFalse(PublicWebMediaCatalog.shouldRefreshImageBootstrap(
            listOf(fresh), emptySet(), emptyMap(), 0, 1_000L
        ))
        assertTrue(PublicWebMediaCatalog.shouldRefreshImageBootstrap(
            listOf(fresh), emptySet(), mapOf(fresh to 2_000L), 0, 1_000L
        ))
    }

    @Test
    fun candidatesAfterDeadlineAreDeferredWithoutBypassingRobotsOrKnownUrlFilters() {
        val approved = PublicWebMediaCatalog.PageMedia(
            "https://museum.example.org/object/1", "Open artwork", "Artist",
            "Public Domain", "https://creativecommons.org/publicdomain/mark/1.0/",
            "False", "https://cdn.example.org/artwork.jpg", "image/jpeg",
            discoveryOrigin = "rights_api"
        )
        val known = approved.copy(mediaUrl = "https://cdn.example.org/known.jpg")
        val decorative = approved.copy(mediaUrl = "https://github.com/assets/badge.svg")
        val video = approved.copy(mediaUrl = "https://cdn.example.org/clip.mp4", mime = "video/mp4")
        val later = approved.copy(mediaUrl = "https://cdn.example.org/later.jpg")

        val deferred = PublicWebMediaCatalog.deferUnprocessedImageCandidates(
            listOf(approved, known, decorative, video, later), 0, setOf(known.mediaUrl)
        )
        assertEquals(listOf(approved.mediaUrl, later.mediaUrl), deferred.map { it.mediaUrl })
        // Deferred candidates are not robots-approved by this helper; the downloader
        // still performs the mandatory robots check before issuing any network request.
        assertTrue(deferred.all { it.discoveryOrigin == "rights_api" })
    }

    @Test
    fun approvedRightsApiVariantsKeepTheirProvenanceAndArePrioritizedBeforeFreshPages() {
        val rightsApi = PublicWebMediaCatalog.PageMedia(
            "https://museum.example.org/object/1", "Open artwork", "Artist",
            "Public Domain", "https://creativecommons.org/publicdomain/mark/1.0/",
            "False", "https://cdn.example.org/artwork-1000w.jpg", "image/jpeg",
            discoveryOrigin = "rights_api"
        )
        val fresh = PublicWebMediaCatalog.PageMedia(
            "https://blog.example.org/post/1", "Artwork preview", "",
            "Public Domain", "https://creativecommons.org/publicdomain/mark/1.0/",
            "False", "https://cdn.example.org/artwork-2000w.jpg", "image/jpeg",
            discoveryOrigin = "fresh_page"
        )
        val deduplicated = PublicWebMediaCatalog.deduplicateImageVariants(listOf(fresh, rightsApi))
        assertEquals(1, deduplicated.size)
        assertEquals("rights_api", deduplicated.single().discoveryOrigin)

        val ordinary = PublicWebMediaCatalog.PageMedia(
            "https://example.org/page", "Ordinary image", "", "", "", "",
            "https://other.example.org/ordinary.jpg", "image/jpeg",
            discoveryOrigin = "fresh_page"
        )
        val ordered = PublicWebMediaCatalog.prioritizeRightsApiCandidates(listOf(ordinary, rightsApi))
        assertEquals(listOf("rights_api", "fresh_page"), ordered.map { it.discoveryOrigin })
    }

    @Test
    fun rightsApiCandidatesAreInterleavedByMediaHostBeforeFreshPages() {
        fun candidate(host: String, id: Int, origin: String = "rights_api") =
            PublicWebMediaCatalog.PageMedia(
                "https://$host/object/$id", "Image $id", "",
                "Public Domain", "https://creativecommons.org/publicdomain/mark/1.0/",
                "False", "https://$host/image-$id.jpg", "image/jpeg",
                discoveryOrigin = origin
            )
        val input = listOf(
            candidate("www.artic.edu", 1),
            candidate("www.artic.edu", 2),
            candidate("www.artic.edu", 3),
            candidate("openaccess-cdn.clevelandart.org", 4),
            candidate("openaccess-cdn.clevelandart.org", 5),
            candidate("images.metmuseum.org", 6),
            candidate("blog.example.org", 7, "fresh_page")
        )
        val ordered = PublicWebMediaCatalog.prioritizeRightsApiCandidates(input)
        assertEquals(
            listOf(
                "www.artic.edu", "openaccess-cdn.clevelandart.org", "images.metmuseum.org",
                "www.artic.edu", "openaccess-cdn.clevelandart.org", "www.artic.edu",
                "blog.example.org"
            ),
            ordered.map { java.net.URI(it.mediaUrl).host }
        )
        assertEquals("fresh_page", ordered.last().discoveryOrigin)
    }

    @Test
    fun approvedExactHashRightsRecoverLegacyHistoryWithoutRewritingTrainingEvidence() {
        val evidence = JSONObject()
            .put("scope", "asset_level")
            .put("sourcePage", "https://clevelandart.org/art/1976.2")
            .put("mediaUrl", "https://openaccess-cdn.clevelandart.org/1976.2/1976.2_web.jpg")
            .put("license", "CC0 1.0")
            .put("licenseUrl", "https://creativecommons.org/publicdomain/zero/1.0/")
            .put("licenseDecision", "permissive_metadata")

        val recovered = PublicWebMediaCatalog.recordApprovedDuplicateRightsEvidence(null, evidence)
        assertEquals("previously_learned_rights_recovered", recovered.status)
        assertTrue(recovered.recoveredThisRun)
        assertNull(recovered.history.optJSONObject("learnedUnder"))
        assertEquals("CC0 1.0", recovered.history.optJSONObject("recoveredRightsEvidence")?.optString("license"))
        assertEquals(1, recovered.history.optJSONArray("duplicateSources")?.length())

        val repeated = PublicWebMediaCatalog.recordApprovedDuplicateRightsEvidence(recovered.history, evidence)
        assertFalse(repeated.recoveredThisRun)
        assertEquals("previously_learned_rights_recovered", repeated.status)
        assertEquals(1, repeated.history.optJSONArray("duplicateSources")?.length())
    }

    @Test
    fun legacyRightsRecoveryRejectsUnknownOrNonAssetEvidenceAndPreservesOriginalRights() {
        val unknown = JSONObject()
            .put("scope", "asset_level")
            .put("mediaUrl", "https://cdn.example.org/unknown.jpg")
            .put("licenseDecision", "review_open")
        try {
            PublicWebMediaCatalog.recordApprovedDuplicateRightsEvidence(null, unknown)
            throw AssertionError("Unknown rights must not recover a legacy hash")
        } catch (_: IllegalArgumentException) {
        }

        val original = JSONObject().put("license", "CC0 1.0")
        val history = JSONObject().put("learnedUnder", original)
        val approved = JSONObject()
            .put("scope", "asset_level")
            .put("mediaUrl", "https://cdn.example.org/known.jpg")
            .put("licenseDecision", "permissive_metadata")
        val result = PublicWebMediaCatalog.recordApprovedDuplicateRightsEvidence(history, approved)
        assertEquals("previously_learned_with_recorded_rights", result.status)
        assertFalse(result.recoveredThisRun)
        assertEquals("CC0 1.0", result.history.optJSONObject("learnedUnder")?.optString("license"))
        assertNull(result.history.optJSONObject("recoveredRightsEvidence"))
    }

    @Test
    fun imageDiscoveryTargetScalesAtTwelveCandidatesPerMinute() {
        assertEquals(60, PublicWebMediaCatalog.imageDiscoveryTargetForDuration(5L * 60_000L))
        assertEquals(120, PublicWebMediaCatalog.imageDiscoveryTargetForDuration(10L * 60_000L))
        assertEquals(180, PublicWebMediaCatalog.imageDiscoveryTargetForDuration(15L * 60_000L))
        assertEquals(720, PublicWebMediaCatalog.imageDiscoveryTargetForDuration(60L * 60_000L))
        assertEquals(4_320, PublicWebMediaCatalog.imageDiscoveryTargetForDuration(6L * 60L * 60L * 1_000L))
    }

    @Test
    fun githubRepositoryLicenseMetadataIsCapturedWithoutGrantingAssetClearance() {
        val imageUrl = "https://github.com/zhang-haojie/LetsTalk/blob/main/assets/teaser_tmm.png?raw=true"
        assertEquals("zhang-haojie" to "LetsTalk",
            PublicWebMediaCatalog.githubRepositoryCoordinates(imageUrl))
        assertEquals("https://api.github.com/repos/zhang-haojie/LetsTalk/license",
            PublicWebMediaCatalog.githubRepositoryLicenseApiUrl(imageUrl))
        val evidence = PublicWebMediaCatalog.extractGitHubRepositoryLicenseEvidence(
            imageUrl,
            """{"name":"Apache License 2.0","path":"LICENSE","html_url":"https://github.com/zhang-haojie/LetsTalk/blob/main/LICENSE","license":{"key":"apache-2.0","name":"Apache License 2.0","spdx_id":"Apache-2.0"}}"""
        )
        assertNotNull(evidence)
        assertEquals("Apache-2.0", evidence?.spdxId)
        assertEquals("repository_metadata_only_asset_clearance_not_inferred",
            evidence?.toJson()?.optString("scope"))
        assertFalse(PublicWebMediaCatalog.isImageLicenseApprovedForTraining(
            PublicWebMediaCatalog.imageLicenseDecision("", "", "", "")))
        assertNull(PublicWebMediaCatalog.githubRepositoryCoordinates(
            "https://github.com/zhang-haojie/LetsTalk"))
        assertNull(PublicWebMediaCatalog.extractGitHubRepositoryLicenseEvidence(
            imageUrl, """{"license":{"spdx_id":"NOASSERTION","name":"Other"}}"""))
    }

    @Test
    fun rightsFirstApiPolicyVersionForcesARecheckOfPreviouslyVisitedEndpoints() {
        assertEquals(9, PublicWebMediaCatalog.IMAGE_LICENSE_FIRST_API_POLICY_VERSION)
        assertTrue(PublicWebMediaCatalog.isImageRightsApiSearchUrl(
            "https://commons.wikimedia.org/w/api.php?action=query&generator=search&gsrnamespace=6&prop=imageinfo&iiprop=extmetadata"))
        assertFalse(PublicWebMediaCatalog.isImageRightsApiSearchUrl("https://example.org/image.jpg"))
    }

    @Test
    fun explicitCreativeCommonsAttributionAndPublicDomainEvidenceIsRecognizedButSaAndNcAreNot() {
        assertEquals("permissive_metadata", PublicWebMediaCatalog.imageLicenseDecision(
            "", "https://creativecommons.org/licenses/by/4.0/", "", ""))
        assertEquals("permissive_metadata", PublicWebMediaCatalog.imageLicenseDecision(
            "Creative Commons Attribution 4.0 International", "", "", ""))
        assertEquals("permissive_metadata", PublicWebMediaCatalog.imageLicenseDecision(
            "CC0 1.0 Universal", "", "", ""))
        assertEquals("permissive_metadata", PublicWebMediaCatalog.imageLicenseDecision(
            "Public Domain Mark 1.0", "", "", ""))
        assertEquals("permissive_metadata", PublicWebMediaCatalog.imageLicenseDecision(
            "CC BY-SA 4.0", "", "", ""))
        assertEquals("explicitly_restricted", PublicWebMediaCatalog.imageLicenseDecision(
            "CC BY-NC 4.0", "", "", ""))
    }

    @Test
    fun wikimediaCommonsFileTemplateProvidesExplicitCcByEvidence() {
        val html = """
            <table class="licensetpl">
              <tr><td><span class="licensetpl_short">CC BY 4.0</span></td></tr>
              <tr><td><a class="licensetpl_link" href="https://creativecommons.org/licenses/by/4.0/">license</a></td></tr>
            </table>
        """.trimIndent()
        val evidence = PublicWebMediaCatalog.extractWikimediaLicenseEvidence(
            "https://commons.wikimedia.org/wiki/File:Example.jpg", html
        )
        assertEquals("CC BY 4.0", evidence.name)
        assertEquals("https://creativecommons.org/licenses/by/4.0/", evidence.url)
        assertEquals("permissive_metadata", PublicWebMediaCatalog.imageLicenseDecision(
            evidence.name, evidence.url, "", ""
        ))
    }

    @Test
    fun openverseApiSearchUsesExplicitCommercialModifiablePermissiveLicenseFilters() {
        val urls = PublicWebMediaCatalog.openverseApiSearchUrls()
        assertTrue(urls.size >= 6)
        urls.forEach { url ->
            assertTrue(PublicWebMediaCatalog.isOpenverseApiSearchUrl(url))
            val decoded = java.net.URLDecoder.decode(url, "UTF-8")
            assertTrue(decoded.contains("license=cc0,by,by-sa,pdm"))
            assertTrue(decoded.contains("license_type=commercial,modification"))
            assertTrue(decoded.contains("mature=false"))
        }
        assertTrue(urls.all { java.net.URLDecoder.decode(it, "UTF-8").contains("license=cc0,by,by-sa,pdm") })
        assertFalse(PublicWebMediaCatalog.isOpenverseApiSearchUrl(
            "https://api.openverse.org/v1/images/?q=cat"))
        assertFalse(PublicWebMediaCatalog.isOpenverseApiSearchUrl(
            "https://commons.wikimedia.org/w/api.php?action=query"))
    }

    @Test
    fun openverseRecordsPreserveMediaLandingCreatorAndExplicitLicenseEvidence() {
        val json = """
            {
              "results": [{
                "id": "sample-image-id",
                "title": "Open portrait",
                "url": "https://images.example.org/open-portrait.jpg",
                "foreign_landing_url": "https://source.example.org/photos/open-portrait",
                "creator": "Example Artist",
                "license": "by",
                "license_version": "4.0",
                "license_url": "https://creativecommons.org/licenses/by/4.0/",
                "filetype": "image/jpeg"
              }]
            }
        """.trimIndent()
        val media = PublicWebMediaCatalog.extractOpenverseApiMedia(json)
        assertEquals(1, media.size)
        assertEquals("Open portrait", media.single().title)
        assertEquals("https://source.example.org/photos/open-portrait", media.single().pageUrl)
        assertEquals("Example Artist", media.single().creator)
        assertEquals("CC BY 4.0", media.single().license)
        assertEquals("https://creativecommons.org/licenses/by/4.0/", media.single().licenseUrl)
        assertEquals("image/jpeg", media.single().mime)
        assertEquals("permissive_metadata", PublicWebMediaCatalog.imageLicenseDecision(
            media.single().license, media.single().licenseUrl, media.single().copyrighted, ""))
    }

    @Test
    fun imageCatalogRoundTripPreservesDiscoveryOriginAndLegacyEntriesAreCached() {
        val rightsApi = PublicWebMediaCatalog.PageMedia(
            "https://api.example.org/record/1", "Open image", "Creator",
            "CC0 1.0", "https://creativecommons.org/publicdomain/zero/1.0/",
            "False", "https://cdn.example.org/open.jpg", "image/jpeg",
            discoveryOrigin = "rights_api"
        )
        val restored = PublicWebMediaCatalog.fromJson(PublicWebMediaCatalog.toJson(rightsApi))
        assertEquals("rights_api", restored?.discoveryOrigin)

        val legacy = PublicWebMediaCatalog.toJson(rightsApi).apply { remove("discoveryOrigin") }
        assertEquals("cached_catalog", PublicWebMediaCatalog.fromJson(legacy)?.discoveryOrigin)
    }

    @Test
    fun canonicalImageRightsSurviveTheCommonImagePageAdapter() {
        val media = PublicWebMediaCatalog.PageMedia(
            "https://source.example.org/open-art", "Open art", "Example Artist",
            "CC BY 4.0", "https://creativecommons.org/licenses/by/4.0/",
            "False", "https://cdn.example.org/open-art.jpg", "image/jpeg"
        )
        val page = PublicWebMediaCatalog.toImagePage(media)
        val info = page.optJSONArray("imageinfo")?.optJSONObject(0)
        assertNotNull(info)
        assertEquals("CC BY 4.0", info?.optString("license"))
        assertEquals("https://creativecommons.org/licenses/by/4.0/", info?.optString("licenseUrl"))
        assertEquals("CC BY 4.0", info?.optJSONObject("extmetadata")
            ?.optJSONObject("LicenseShortName")?.optString("value"))
        assertEquals("permissive_metadata", PublicWebMediaCatalog.imageLicenseDecision(
            info?.optString("license").orEmpty(), info?.optString("licenseUrl").orEmpty(), "False", ""))
    }

    @Test
    fun licenseUrlMustUseTheCanonicalCreativeCommonsHostAndDeedPath() {
        assertEquals("permissive_metadata", PublicWebMediaCatalog.imageLicenseDecision(
            "", "https://creativecommons.org/licenses/by/4.0/", "", ""))
        assertEquals("review_open", PublicWebMediaCatalog.imageLicenseDecision(
            "", "https://attacker.example/creativecommons.org/licenses/by/4.0/", "", ""))
        assertEquals("review_open", PublicWebMediaCatalog.imageLicenseDecision(
            "", "https://creativecommons.org.evil.example/licenses/by/4.0/", "", ""))
        assertEquals("explicitly_restricted", PublicWebMediaCatalog.imageLicenseDecision(
            "", "https://creativecommons.org/licenses/by-nc/4.0/", "", ""))
    }

    @Test
    fun additionalSearchProvidersAreRegisteredWithoutDuplicateIds() {
        val ids = PublicWebMediaCatalog.defaultSearchProviderIds()
        assertEquals(26, ids.size)
        assertEquals(ids.size, ids.distinct().size)
        listOf(
            "baidu-html", "naver-html", "seznam-html", "sogou-html", "so360-html",
            "shenma-html", "swisscows-html", "yep-html", "metager-html", "marginalia-html",
            "google-images", "bing-images", "brave-images", "duckduckgo-images", "yahoo-images", "qwant-images"
        ).forEach { assertTrue("Missing provider: $it", it in ids) }
    }

    @Test
    fun openverseParserAcceptsShareAlikeAndRejectsNonCommercialRecords() {
        val json = """
            {"results":[
              {"id":"sa","title":"Share alike","url":"https://images.example.org/sa.jpg",
               "foreign_landing_url":"https://source.example.org/sa","license":"by-sa",
               "license_version":"4.0","license_url":"https://creativecommons.org/licenses/by-sa/4.0/"},
              {"id":"nc","title":"Non commercial","url":"https://images.example.org/nc.jpg",
               "foreign_landing_url":"https://source.example.org/nc","license":"by-nc",
               "license_version":"4.0","license_url":"https://creativecommons.org/licenses/by-nc/4.0/"}
            ]}
        """.trimIndent()
        val media = PublicWebMediaCatalog.extractOpenverseApiMedia(json)
        assertEquals(2, media.size)
        assertEquals("permissive_metadata", PublicWebMediaCatalog.imageLicenseDecision(
            media[0].license, media[0].licenseUrl, "", ""))
        assertEquals("explicitly_restricted", PublicWebMediaCatalog.imageLicenseDecision(
            media[1].license, media[1].licenseUrl, "", ""))
    }

    @Test
    fun wikimediaCommonsShareAlikeRemainsReviewOpen() {
        val html = """
            <table class="licensetpl">
              <tr><td><span class="licensetpl_short">CC BY-SA 4.0</span></td></tr>
              <tr><td><a class="licensetpl_link" href="https://creativecommons.org/licenses/by-sa/4.0/">license</a></td></tr>
            </table>
        """.trimIndent()
        val evidence = PublicWebMediaCatalog.extractWikimediaLicenseEvidence(
            "https://commons.wikimedia.org/wiki/File:Example.jpg", html
        )
        assertEquals("CC BY-SA 4.0", evidence.name)
        assertEquals("permissive_metadata", PublicWebMediaCatalog.imageLicenseDecision(
            evidence.name, evidence.url, "", ""
        ))
    }

    @Test
    fun wikimediaLicenseTemplateIsNotInferredFromUnrelatedPages() {
        val html = """
            <table class="licensetpl">
              <span class="licensetpl_short">CC BY 4.0</span>
              <a class="licensetpl_link" href="https://creativecommons.org/licenses/by/4.0/">license</a>
            </table>
        """.trimIndent()
        assertEquals(PublicWebMediaCatalog.LicenseEvidence(),
            PublicWebMediaCatalog.extractWikimediaLicenseEvidence("https://example.org/wiki/File:Example.jpg", html))
        assertEquals(PublicWebMediaCatalog.LicenseEvidence(),
            PublicWebMediaCatalog.extractWikimediaLicenseEvidence("https://commons.wikimedia.org/wiki/Main_Page", html))
    }

    @Test
    fun malformedConcatenatedHttpsAuthorityIsRejected() {
        assertNull(PublicWebMediaCatalog.normalizePublicUrl(
            "https://www.xencelabs.comhttps:/download01.xencelabs.com/image.webp"))
    }

    @Test
    fun licenseFirstImageApisPreemptLegacyFrontierUntilVisited() {
        val legacy = listOf("https://example.org/old-1", "https://example.org/old-2")
        val priority = listOf("https://api.example.org/cc0", "https://api.example.org/openverse")
        assertEquals(priority + legacy,
            PublicWebMediaCatalog.prioritizeUnvisitedLicenseFirstSources(legacy, priority, emptySet()))
        assertEquals(listOf(priority[1]) + legacy,
            PublicWebMediaCatalog.prioritizeUnvisitedLicenseFirstSources(legacy, priority, setOf(priority[0])))
        assertEquals(legacy,
            PublicWebMediaCatalog.prioritizeUnvisitedLicenseFirstSources(legacy, priority, priority.toSet()))
    }

    @Test
    fun metMuseumObjectExpansionCannotStarveIndependentSearchPages() {
        val api = "https://api.example.org/rights"
        val metObjects = (1..30).map {
            "https://collectionapi.metmuseum.org/public/collection/v1/objects/$it"
        }
        val freshSearchPage = "https://independent-search.example.org/results"
        val ordered = PublicWebMediaCatalog.prioritizeUnvisitedLicenseFirstSources(
            existing = metObjects + freshSearchPage,
            prioritySources = listOf(api),
            visited = emptySet()
        )
        assertEquals(api, ordered.first())
        assertEquals(
            metObjects.take(PublicWebMediaCatalog.MAX_MET_OBJECT_PRIORITY_PER_BATCH),
            ordered.drop(1).take(PublicWebMediaCatalog.MAX_MET_OBJECT_PRIORITY_PER_BATCH)
        )
        assertEquals(freshSearchPage,
            ordered[1 + PublicWebMediaCatalog.MAX_MET_OBJECT_PRIORITY_PER_BATCH])
        assertEquals(metObjects.drop(PublicWebMediaCatalog.MAX_MET_OBJECT_PRIORITY_PER_BATCH),
            ordered.drop(2 + PublicWebMediaCatalog.MAX_MET_OBJECT_PRIORITY_PER_BATCH))
    }

    @Test
    fun legacyImageCandidatesWaitForEligibleRightsFirstApis() {
        val priority = listOf("https://api.example.org/cc0", "https://api.example.org/openverse")
        assertTrue(PublicWebMediaCatalog.shouldDeferLegacyImageCandidates(
            priority, emptySet(), emptyMap(), 1_000L))
        assertTrue(PublicWebMediaCatalog.shouldDeferLegacyImageCandidates(
            priority, setOf(priority[0]), emptyMap(), 1_000L))
        assertFalse(PublicWebMediaCatalog.shouldDeferLegacyImageCandidates(
            priority, priority.toSet(), emptyMap(), 1_000L))
        assertFalse(PublicWebMediaCatalog.shouldDeferLegacyImageCandidates(
            priority, emptySet(), priority.associateWith { 2_000L }, 1_000L))
        assertTrue(PublicWebMediaCatalog.shouldDeferLegacyImageCandidates(
            priority, emptySet(), priority.associateWith { 500L }, 1_000L))
    }

    @Test
    fun rightsFirstWaveKeepsApiPriorityWithoutStarvingFreshHtmlCandidates() {
        val rightsFirst = PublicWebMediaCatalog.PageMedia(
            "https://commons.wikimedia.org/wiki/File:Open.jpg", "Open", "Artist",
            "CC0 1.0", "https://creativecommons.org/publicdomain/zero/1.0/",
            "False", "https://upload.wikimedia.org/open.jpg", "image/jpeg"
        )
        val legacy = PublicWebMediaCatalog.PageMedia(
            "https://example.org/page", "Unknown", "", "", "", "",
            "https://cdn.example.org/unknown.jpg", "image/jpeg"
        )
        val deferred = PublicWebMediaCatalog.selectImageCandidatesForLicensePriority(
            rightsFirstCandidates = listOf(rightsFirst),
            freshCandidates = listOf(legacy),
            cachedCandidates = emptyList(),
            deferLegacy = true
        )
        assertEquals(listOf(rightsFirst, legacy), deferred)

        val noRightsApiResults = PublicWebMediaCatalog.selectImageCandidatesForLicensePriority(
            rightsFirstCandidates = emptyList(),
            freshCandidates = listOf(legacy),
            cachedCandidates = emptyList(),
            deferLegacy = true
        )
        assertEquals(listOf(legacy), noRightsApiResults)

        val resumedLegacy = PublicWebMediaCatalog.selectImageCandidatesForLicensePriority(
            rightsFirstCandidates = listOf(rightsFirst),
            freshCandidates = listOf(legacy),
            cachedCandidates = emptyList(),
            deferLegacy = false
        )
        assertEquals(listOf(rightsFirst, legacy), resumedLegacy)

        val apiCandidates = (1..4).map { index ->
            rightsFirst.copy(
                title = "Rights API $index",
                mediaUrl = "https://upload.wikimedia.org/open-$index.jpg"
            )
        }
        val freshCandidates = (1..4).map { index ->
            legacy.copy(
                title = "Fresh page $index",
                mediaUrl = "https://cdn.example.org/fresh-$index.jpg"
            )
        }
        val interleaved = PublicWebMediaCatalog.selectImageCandidatesForLicensePriority(
            rightsFirstCandidates = apiCandidates,
            freshCandidates = freshCandidates,
            cachedCandidates = emptyList(),
            deferLegacy = true
        )
        assertEquals(
            listOf(apiCandidates[0], freshCandidates[0], apiCandidates[1], freshCandidates[1],
                apiCandidates[2], freshCandidates[2], apiCandidates[3], freshCandidates[3]),
            interleaved
        )

        val cachedWithoutRights = legacy.copy(
            pageUrl = "https://commons.wikimedia.org/wiki/File:Open.jpg",
            mediaUrl = "https://upload.wikimedia.org/open.jpg"
        )
        assertEquals(rightsFirst, PublicWebMediaCatalog.mergeRightsFirstApiCandidate(
            cachedWithoutRights, rightsFirst
        ))
        val incompleteApi = rightsFirst.copy(license = "", licenseUrl = "")
        assertEquals(cachedWithoutRights, PublicWebMediaCatalog.mergeRightsFirstApiCandidate(
            cachedWithoutRights, incompleteApi
        ))
    }

    @Test
    fun rightsFirstApiCandidateKeepsExplicitPublicDomainLabelWithoutSeparateDeedUrl() {
        val existing = PublicWebMediaCatalog.PageMedia(
            "https://example.org/old-page", "Old unlicensed copy", "", "", "", "",
            "https://www.artic.edu/iiif/2/example/full/1686,/0/default.jpg", "image/jpeg"
        )
        val authoritative = existing.copy(
            pageUrl = "https://www.artic.edu/artworks/42",
            title = "Public Domain artwork",
            license = "Public Domain",
            licenseUrl = "",
            copyrighted = "False",
            discoveryOrigin = "rights_api"
        )
        val merged = PublicWebMediaCatalog.mergeRightsFirstApiCandidate(existing, authoritative)
        assertEquals("Public Domain", merged.license)
        assertEquals("rights_api", merged.discoveryOrigin)
        assertEquals("permissive_metadata", PublicWebMediaCatalog.imageLicenseDecision(
            merged.license, merged.licenseUrl, merged.copyrighted, ""
        ))
    }

    @Test
    fun openverseDocumentationAndCreativeCommonsDeedsAreNotImageSourcePages() {
        assertTrue(PublicWebMediaCatalog.isOpenverseDocumentationPage(
            "https://docs.openverse.org/api/reference/made_with_ov.html"))
        assertFalse(PublicWebMediaCatalog.isOpenverseDocumentationPage(
            "https://openverse.org/image/example"))
        assertTrue(PublicWebMediaCatalog.isCreativeCommonsLicenseNavigation(
            "https://wiki.creativecommons.org/wiki/CC0"))
        assertTrue(PublicWebMediaCatalog.isCreativeCommonsLicenseNavigation(
            "https://creativecommons.org/publicdomain/zero/1.0/"))
        assertFalse(PublicWebMediaCatalog.isCreativeCommonsLicenseNavigation(
            "https://images.example.org/open-image.jpg"))
    }

    @Test
    fun providersWithRepeatedEmptyResultsAreCooledDownWithoutChangingRobotsOrRateLimitRules() {
        assertNull(PublicWebMediaCatalog.searchProviderEmptyCooldownMs(0))
        assertNull(PublicWebMediaCatalog.searchProviderEmptyCooldownMs(1))
        assertNull(PublicWebMediaCatalog.searchProviderEmptyCooldownMs(2))
        assertEquals(30L * 60L * 1000L,
            PublicWebMediaCatalog.searchProviderEmptyCooldownMs(3))
        assertEquals(30L * 60L * 1000L,
            PublicWebMediaCatalog.searchProviderEmptyCooldownMs(6))
    }

    @Test
    fun parallelSearchProviderBatchesRotateAcrossTheWholeProviderPool() {
        val providers = (1..13).map { "provider-$it" }
        assertEquals(providers.take(8),
            PublicWebMediaCatalog.selectParallelSearchProviderIds(providers, 0L, 8))
        assertEquals(providers.drop(8) + providers.take(3),
            PublicWebMediaCatalog.selectParallelSearchProviderIds(providers, 8L, 8))
        assertEquals(providers.drop(3).take(8),
            PublicWebMediaCatalog.selectParallelSearchProviderIds(providers, 16L, 8))
        assertTrue(PublicWebMediaCatalog.selectParallelSearchProviderIds(emptyList(), 0L).isEmpty())
    }

    @Test
    fun imageSearchUsesDedicatedVerticalsAndRotatesLargeProviderPool() {
        val ids = PublicWebMediaCatalog.defaultSearchProviderIds()
        listOf("google-images", "bing-images", "brave-images", "duckduckgo-images", "yahoo-images", "qwant-images")
            .forEach { assertTrue("Missing image provider $it", it in ids) }
        assertTrue(ids.size >= 26)
        assertEquals(ids.take(8), PublicWebMediaCatalog.selectParallelSearchProviderIds(ids, 0L, 8))
        assertEquals(ids.drop(8).take(8), PublicWebMediaCatalog.selectParallelSearchProviderIds(ids, 8L, 8))
    }

    @Test
    fun timedOutRightsApisAreCooledDownSoOtherRegistriesCanRun() {
        val rightsApis = PublicWebMediaCatalog.imageLicenseFirstApiSearchUrls()
        val institutionalApis = rightsApis.filter {
            PublicWebMediaCatalog.isClevelandOpenAccessApiSearchUrl(it) ||
                PublicWebMediaCatalog.isArtInstituteApiSearchUrl(it)
        }
        assertEquals(2, institutionalApis.size)
        institutionalApis.forEach { url ->
            assertEquals(5L * 60L * 1000L,
                PublicWebMediaCatalog.imageApiTransientCooldownMs(url, "Socket timed out"))
        }
        val openverse = rightsApis.first { PublicWebMediaCatalog.isOpenverseApiSearchUrl(it) }
        assertEquals(5L * 60L * 1000L,
            PublicWebMediaCatalog.imageApiTransientCooldownMs(openverse, "read timeout"))
        val metSearch = PublicWebMediaCatalog.metMuseumOpenAccessSearchUrls().first()
        val metObject = "https://collectionapi.metmuseum.org/public/collection/v1/objects/436535"
        assertEquals(5L * 60L * 1000L,
            PublicWebMediaCatalog.imageApiTransientCooldownMs(metSearch, "Socket timed out"))
        assertEquals(5L * 60L * 1000L,
            PublicWebMediaCatalog.imageApiTransientCooldownMs(metObject, "HTTP 503"))
        assertNull(PublicWebMediaCatalog.imageApiTransientCooldownMs(
            "https://example.org/page", "Socket timed out"))
        assertEquals(5L * 60L * 1000L,
            PublicWebMediaCatalog.imageApiTransientCooldownMs(
                institutionalApis.first(), "HTTP 503"))
        assertNull(PublicWebMediaCatalog.imageApiTransientCooldownMs(
            institutionalApis.first(), "HTTP 403"))
    }

    @Test
    fun robotsBlockedSearchProvidersAreTemporarilyCooledDown() {
        assertEquals(6L * 60L * 60L * 1000L,
            PublicWebMediaCatalog.searchProviderCooldownMs("robots.txt verbietet den Abruf"))
        assertEquals(15L * 60L * 1000L,
            PublicWebMediaCatalog.searchProviderCooldownMs("HTTP 429"))
        assertNull(PublicWebMediaCatalog.searchProviderCooldownMs("DNS lookup failed"))
    }

    @Test
    fun rateLimitedPagesMoveBehindEligibleFrontierEntries() {
        val throttled = "https://secondhang.art/"
        val other = listOf("https://open.example/a", "https://open.example/b")
        assertEquals(other + throttled,
            PublicWebMediaCatalog.prioritizeAfterRateLimit(listOf(throttled) + other, setOf(throttled)))
    }

    @Test
    fun expiredRateLimitEntriesArePrunedFromAStableKeySnapshot() {
        val persisted = JSONObject()
            .put("https://expired.example/", 1_000L)
            .put("https://active.example/", 5_000L)

        val active = PublicWebMediaCatalog.pruneExpiredRateLimits(persisted, 2_000L)

        assertEquals(mapOf("https://active.example/" to 5_000L), active)
        assertFalse(persisted.has("https://expired.example/"))
        assertTrue(persisted.has("https://active.example/"))
    }

    @Test
    fun crawlBatchSkipsPagesDuringTheirRateLimitCooldown() {
        val throttled = "https://secondhang.art/"
        val ready = "https://open.example/image"
        val frontier = listOf(throttled, ready)
        assertEquals(listOf(ready), PublicWebMediaCatalog.selectEligibleCrawlBatch(
            frontier, emptySet(), mapOf(throttled to 20_000L), 10_000L, 1))
        assertEquals(listOf(throttled), PublicWebMediaCatalog.selectEligibleCrawlBatch(
            frontier, emptySet(), mapOf(throttled to 20_000L), 20_000L, 1))
    }

    @Test
    fun freshBootstrapResultsArePlacedAheadOfStaleFrontier() {
        val existing = listOf("https://old.example/a", "https://old.example/b")
        val fresh = listOf("https://fresh.example/image", "https://old.example/b")
        assertEquals(
            listOf("https://fresh.example/image", "https://old.example/a", "https://old.example/b"),
            PublicWebMediaCatalog.prioritizeBootstrapFrontier(existing, fresh)
        )
    }

    @Test
    fun robotsUnavailableFourHundredResponsesDoNotBlockPublicDiscovery() {
        assertTrue(PublicWebMediaCatalog.robotsHttpStatusAllowsCrawl(400))
        assertTrue(PublicWebMediaCatalog.robotsHttpStatusAllowsCrawl(403))
        assertTrue(PublicWebMediaCatalog.robotsHttpStatusAllowsCrawl(404))
        assertTrue(PublicWebMediaCatalog.robotsHttpStatusAllowsCrawl(410))
    }

    @Test
    fun robotsRateLimitsAndServerFailuresRemainFailClosed() {
        assertFalse(PublicWebMediaCatalog.robotsHttpStatusAllowsCrawl(429))
        assertFalse(PublicWebMediaCatalog.robotsHttpStatusAllowsCrawl(500))
        assertFalse(PublicWebMediaCatalog.robotsHttpStatusAllowsCrawl(503))
    }

    @Test
    fun pinnedHttpsAdapterConnectsToPinnedIpAndVerifiesOriginalHostname() {
        val hostname = "zypher-pinned-test.invalid"
        val heldCertificate = HeldCertificate.Builder()
            .addSubjectAlternativeName(hostname)
            .build()
        val serverCertificates = HandshakeCertificates.Builder()
            .heldCertificate(heldCertificate)
            .build()
        val clientCertificates = HandshakeCertificates.Builder()
            .addTrustedCertificate(heldCertificate.certificate)
            .build()
        val server = MockWebServer()
        server.useHttps(serverCertificates.sslSocketFactory(), false)
        server.enqueue(MockResponse().setResponseCode(200).setBody("pinned-ok"))
        server.start()
        var connection: java.net.HttpURLConnection? = null
        try {
            val url = "https://$hostname:${server.port}/pinned-check"
            connection = PublicWebMediaCatalog.newPinnedConnectionForTest(
                url,
                listOf(InetAddress.getByName("127.0.0.1")),
                clientCertificates.sslSocketFactory(),
                clientCertificates.trustManager
            )
            assertEquals(200, connection.responseCode)
            assertEquals("pinned-ok", connection.inputStream.bufferedReader().use { it.readText() })
            val request = server.takeRequest()
            assertEquals("/pinned-check", request.path)
            // The request reached the loopback server through the pinned DNS
            // result and returned 200 over HTTPS. Because the client trusts only
            // this certificate, whose sole SAN is the original URL hostname,
            // OkHttp's default hostname verification also had to succeed.
        } finally {
            connection?.disconnect()
            server.shutdown()
        }
    }

    @Test
    fun bingTrackingRedirectUnwrapsHttpsDestination() {
        val destination = "https://media.example.org/animation.webm?x=1"
        val encoded = java.util.Base64.getUrlEncoder().withoutPadding()
            .encodeToString(destination.toByteArray(Charsets.UTF_8))
        val tracking = "https://www.bing.com/ck/a?u=a1$encoded&ntb=1"
        assertEquals(destination, PublicWebMediaCatalog.unwrapSearchRedirect(tracking, "www.bing.com"))
    }

    @Test
    fun bingTrackingRedirectUnwrapsHttpDestinationForLaterPolicyValidation() {
        val destination = "http://127.0.0.1/private"
        val encoded = java.util.Base64.getUrlEncoder().withoutPadding()
            .encodeToString(destination.toByteArray(Charsets.UTF_8))
        val tracking = "https://www.bing.com/ck/a?u=a1$encoded"
        assertEquals(destination, PublicWebMediaCatalog.unwrapSearchRedirect(tracking, "www.bing.com"))
    }

    @Test
    fun duckDuckGoTrackingRedirectUnwrapsDestination() {
        val destination = "https://media.example.org/image.webp"
        val encoded = java.net.URLEncoder.encode(destination, "UTF-8")
        assertEquals(destination, PublicWebMediaCatalog.unwrapSearchRedirect(
            "https://duckduckgo.com/l/?uddg=$encoded&rut=abc",
            "duckduckgo.com"
        ))
    }

    @Test
    fun retryAfterSupportsDeltaSecondsAndHttpDate() {
        val now = 1_767_225_600_000L // 2026-01-01T00:00:00Z
        assertEquals(15_000L, PublicWebMediaCatalog.retryAfterDelayMs("15", now))
        assertEquals(
            120_000L,
            PublicWebMediaCatalog.retryAfterDelayMs("Thu, 01 Jan 2026 00:02:00 GMT", now)
        )
        assertNull(PublicWebMediaCatalog.retryAfterDelayMs("not-a-date", now))
        assertEquals(0L, PublicWebMediaCatalog.retryAfterDelayMs("Wed, 31 Dec 2025 23:59:00 GMT", now))
    }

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
            "2001:2::1", "2001:db8::1", "2001:db8:ffff:ffff::1",
            "2002:0808:0808::1", "3fff::1",
            "ff02::1", "::ffff:192.168.1.1"
        )
        blocked.forEach { address -> assertFalse("$address must be rejected", isPublic(address)) }
        assertTrue(isPublic("2606:4700:4700::1111"))
    }

    @Test
    fun structuredVideoMetadataExtractsDirectMediaLicenseAndCreator() {
        val html = """
            <script type="application/ld+json">
            {
              "@context": "https://schema.org",
              "@type": "VideoObject",
              "name": "Public animation",
              "contentUrl": "https://cdn.example.org/animation.webm",
              "license": "https://creativecommons.org/licenses/by/4.0/",
              "creator": {"@type": "Person", "name": "Example Artist"}
            }
            </script>
        """.trimIndent()
        val media = PublicWebMediaCatalog.extractStructuredMedia(html, "video")
        assertEquals(1, media.size)
        assertEquals("https://cdn.example.org/animation.webm", media.single().mediaUrl)
        assertEquals("Public animation", media.single().title)
        assertEquals("https://creativecommons.org/licenses/by/4.0/", media.single().licenseUrl)
        assertEquals("Example Artist", media.single().creator)
    }

    @Test
    fun structuredImageMetadataDoesNotPromoteThumbnailToOriginalAsset() {
        val html = """
            <script type="application/ld+json">
            {"@type":"ImageObject","name":"Open image",
             "thumbnailUrl":"https://cdn.example.org/open-image.jpg",
             "license":"CC0 1.0",
             "licenseUrl":"https://creativecommons.org/publicdomain/zero/1.0"}
            </script>
        """.trimIndent()
        val media = PublicWebMediaCatalog.extractStructuredMedia(html, "image")
        assertTrue(media.isEmpty())
    }

    @Test
    fun structuredMediaParserFindsJsonLdAmongOtherScriptTagsAndAttributes() {
        val html = """
            <script>window.unrelated = true;</script>
            <script defer TYPE='application/ld+json' data-source='schema'>
            {"@type":"VideoObject","name":"Mixed script","contentUrl":"https://cdn.example.org/mixed.mp4",
             "license":"CC0","creator":{"name":"Test Creator"}}
            </script>
            <script type="application/json">{"not":"json-ld"}</script>
        """.trimIndent()
        val media = PublicWebMediaCatalog.extractStructuredMedia(html, "video")
        assertEquals(1, media.size)
        assertEquals("https://cdn.example.org/mixed.mp4", media.single().mediaUrl)
        assertEquals("Mixed script", media.single().title)
        assertEquals("Test Creator", media.single().creator)
    }

    @Test
    fun openverseServerAndTransportFailuresAreRetriedInsteadOfSilentlyRetired() {
        assertEquals(5L * 60L * 1000L,
            PublicWebMediaCatalog.openverseTransientCooldownMs("HTTP 500"))
        assertEquals(5L * 60L * 1000L,
            PublicWebMediaCatalog.openverseTransientCooldownMs("HTTP 504 Gateway Timeout"))
        assertEquals(5L * 60L * 1000L,
            PublicWebMediaCatalog.openverseTransientCooldownMs("stream was reset: CANCEL"))
        assertEquals(5L * 60L * 1000L,
            PublicWebMediaCatalog.openverseTransientCooldownMs("Read timed out"))
        assertNull(PublicWebMediaCatalog.openverseTransientCooldownMs("HTTP 404"))
        assertEquals(5L * 60L * 1000L,
            PublicWebMediaCatalog.openverseTransientCooldownMs("HTTP 503"))
        assertNull(PublicWebMediaCatalog.openverseTransientCooldownMs("DNS lookup failed"))
    }

    @Test
    fun retryAfterSupportsDeltaSecondsAndHttpDateForms() {
        assertEquals(5_000L, PublicWebMediaCatalog.retryAfterDelayMs("5", 0L))
        assertEquals(10_000L,
            PublicWebMediaCatalog.retryAfterDelayMs("Thu, 01 Jan 1970 00:00:10 GMT", 0L))
        assertEquals(0L,
            PublicWebMediaCatalog.retryAfterDelayMs("Thu, 01 Jan 1970 00:00:10 GMT", 20_000L))
        assertNull(PublicWebMediaCatalog.retryAfterDelayMs("not-a-date", 0L))
    }

    @Test
    fun terminalHttpFailuresAreRetiredButTransientFailuresRemainRetryable() {
        assertTrue(PublicWebMediaCatalog.isTerminalHttpFailure("HTTP 401"))
        assertTrue(PublicWebMediaCatalog.isTerminalHttpFailure("HTTP 403 · forbidden"))
        assertTrue(PublicWebMediaCatalog.isTerminalHttpFailure("HTTP 404"))
        assertFalse(PublicWebMediaCatalog.isTerminalHttpFailure("HTTP 408"))
        assertFalse(PublicWebMediaCatalog.isTerminalHttpFailure("HTTP 425"))
        assertFalse(PublicWebMediaCatalog.isTerminalHttpFailure("HTTP 429"))
        assertFalse(PublicWebMediaCatalog.isTerminalHttpFailure("HTTP 503"))
        assertFalse(PublicWebMediaCatalog.isTerminalHttpFailure("DNS lookup failed"))
    }

    @Test
    fun structuredVideoWithoutLicenseStillProducesPublicMediaCandidate() {
        val html = """
            <script type="application/ld+json">
            {"@type":"VideoObject","name":"Unlicensed metadata video",
             "contentUrl":"https://cdn.example.org/public-video.webm"}
            </script>
        """.trimIndent()
        val media = PublicWebMediaCatalog.extractStructuredMedia(html, "video")
        assertEquals(1, media.size)
        assertEquals("https://cdn.example.org/public-video.webm", media.single().mediaUrl)
        assertEquals("", media.single().license)
        assertEquals("", media.single().licenseUrl)
    }

    @Test
    fun structuredVideoInheritsUnambiguousLicenseAndCreatorFromJsonLdGraph() {
        val html = """
            <script type="application/ld+json">
            {"@graph":[
              {"@type":"CreativeWork","license":"https://creativecommons.org/licenses/by/4.0/",
               "creator":{"@type":"Person","name":"Graph Creator"}},
              {"@type":"VideoObject","name":"Graph Video",
               "contentUrl":"https://cdn.example.org/graph-video.webm"}
            ]}
            </script>
        """.trimIndent()
        val media = PublicWebMediaCatalog.extractStructuredMedia(html, "video")
        assertEquals(1, media.size)
        assertEquals("https://creativecommons.org/licenses/by/4.0/", media.single().licenseUrl)
        assertEquals("Graph Creator", media.single().creator)
        assertEquals("Graph Video", media.single().title)
    }

    @Test
    fun structuredVideoDoesNotInheritAmbiguousGraphLicense() {
        val html = """
            <script type="application/ld+json">
            {"@graph":[
              {"@type":"CreativeWork","license":"https://creativecommons.org/licenses/by/4.0/"},
              {"@type":"CreativeWork","license":"https://creativecommons.org/publicdomain/zero/1.0"},
              {"@type":"VideoObject","contentUrl":"https://cdn.example.org/ambiguous.webm"}
            ]}
            </script>
        """.trimIndent()
        val media = PublicWebMediaCatalog.extractStructuredMedia(html, "video")
        assertEquals(1, media.size)
        assertEquals("", media.single().licenseUrl)
        assertEquals("", media.single().license)
    }

    @Test
    fun imageElementRightsAreReadFromTheExactImageTag() {
        val rights = PublicWebMediaCatalog.extractImageElementRights(
            """<img src="https://cdn.example.org/art.jpg" alt="Example art"
                data-license="CC BY 4.0"
                data-license-url="https://creativecommons.org/licenses/by/4.0/"
                data-creator="Example Artist">""",
            "https://cdn.example.org/art.jpg"
        )
        assertNotNull(rights)
        assertEquals("CC BY 4.0", rights?.license)
        assertEquals("https://creativecommons.org/licenses/by/4.0/", rights?.licenseUrl)
        assertEquals("Example Artist", rights?.creator)
        assertEquals("Example art", rights?.title)
        assertNull(PublicWebMediaCatalog.extractImageElementRights(
            """<img src="https://cdn.example.org/other.jpg">""",
            ""
        ))
    }

    @Test
    fun pageLevelLicenseIsNotCopiedAcrossMultipleUnrelatedImages() {
        val single = PublicWebMediaCatalog.pageLicenseEvidenceForMedia(
            1, "CC BY 4.0", "https://creativecommons.org/licenses/by/4.0/"
        )
        assertEquals("CC BY 4.0", single.name)
        assertEquals("https://creativecommons.org/licenses/by/4.0/", single.url)
        val multiple = PublicWebMediaCatalog.pageLicenseEvidenceForMedia(
            3, "CC BY 4.0", "https://creativecommons.org/licenses/by/4.0/"
        )
        assertEquals(PublicWebMediaCatalog.LicenseEvidence(), multiple)
    }

    @Test
    fun imageLicensePolicyOnlyPermanentlyExcludesExplicitlyIncompatibleTerms() {
        assertEquals("explicitly_restricted",
            PublicWebMediaCatalog.imageLicenseDecision("CC BY-NC 4.0", "", "", ""))
        assertEquals("explicitly_restricted",
            PublicWebMediaCatalog.imageLicenseDecision("", "https://creativecommons.org/licenses/by-nd/4.0/", "", ""))
        assertEquals("explicitly_restricted",
            PublicWebMediaCatalog.imageLicenseDecision("All rights reserved", "", "True", ""))
        assertEquals("permissive_metadata",
            PublicWebMediaCatalog.imageLicenseDecision("CC BY 4.0", "https://creativecommons.org/licenses/by/4.0/", "", ""))
        assertEquals("permissive_metadata", PublicWebMediaCatalog.imageLicenseDecision(
            "CC BY-SA 4.0", "https://creativecommons.org/licenses/by-sa/4.0/", "", ""))
        assertEquals("permissive_metadata",
            PublicWebMediaCatalog.imageLicenseDecision("CC0 1.0", "", "", ""))
        assertEquals("review_open",
            PublicWebMediaCatalog.imageLicenseDecision("", "", "True", ""))
        assertEquals("review_open",
            PublicWebMediaCatalog.imageLicenseDecision("Some custom license", "https://example.org/license", "", ""))
    }

    @Test
    fun rightsFirstApiSeedsPrioritizeOpenverseAndWikimediaBeforeMuseumFallbacks() {
        val urls = PublicWebMediaCatalog.imageLicenseFirstApiSearchUrls()
        assertEquals(22, urls.size)
        assertTrue(urls.all { it.startsWith("https://") })
        assertTrue(urls.take(8).all { PublicWebMediaCatalog.isOpenverseApiSearchUrl(it) })
        assertTrue(urls.slice(8 until 16).all { PublicWebMediaCatalog.isWikimediaCommonsApiSearchUrl(it) })
        assertTrue(PublicWebMediaCatalog.isArtInstituteApiSearchUrl(urls[16]))
        assertTrue(PublicWebMediaCatalog.isClevelandOpenAccessApiSearchUrl(urls[17]))
        assertTrue(urls[16].contains("is_public_domain"))
        assertTrue(urls[17].contains("cc0=1"))
        assertTrue(urls[17].contains("randomize=1"))
        assertTrue(urls.drop(18).all { PublicWebMediaCatalog.isMetMuseumOpenAccessSearchUrl(it) })
    }

    @Test
    fun validRightsApiResponsesWithoutEligibleRecordsAreNotCrawlerErrors() {
        // The API can respond successfully while an individual museum object is
        // copyrighted, lacks an image, or otherwise has no explicit training grant.
        // Such records remain excluded, but must not be reported as transport errors.
        val copyrighted = """{"objectID":892740,"isPublicDomain":false,"primaryImage":""}"""
        val noImage = """{"objectID":11630,"isPublicDomain":true,"primaryImage":"","primaryImageSmall":""}"""
        assertNull(PublicWebMediaCatalog.extractMetMuseumOpenAccessMedia(copyrighted))
        assertNull(PublicWebMediaCatalog.extractMetMuseumOpenAccessMedia(noImage))
    }

    @Test
    fun officialImageRightsApisRotatePaginationAcrossRuns() {
        val first = PublicWebMediaCatalog.imageLicenseFirstApiSearchUrlsForCursor(0)
        val second = PublicWebMediaCatalog.imageLicenseFirstApiSearchUrlsForCursor(1)
        assertTrue(first.any { it.contains("api.artic.edu") && it.contains("page=1") })
        assertTrue(second.any { it.contains("api.artic.edu") && it.contains("page=2") })
        assertTrue(first.any { it.contains("openaccess-api.clevelandart.org") && it.contains("skip=0") })
        assertTrue(second.any { it.contains("openaccess-api.clevelandart.org") && it.contains("skip=100") })
        assertTrue(first.any { it.contains("collectionapi.metmuseum.org") && it.contains("offset=0") })
        assertTrue(second.any { it.contains("collectionapi.metmuseum.org") && it.contains("offset=100") })
        assertTrue(first.any { it.contains("api.openverse.org") && it.contains("page=1") })
        assertTrue(second.any { it.contains("api.openverse.org") && it.contains("page=2") })
        assertTrue(first.any { it.contains("commons.wikimedia.org") && it.contains("gsroffset=0") })
        assertTrue(second.any { it.contains("commons.wikimedia.org") && it.contains("gsroffset=100") })
    }

    @Test
    fun metMuseumSearchReturnsEnoughIdsForBoundedObjectProcessing() {
        val ids = (1..80).joinToString(",")
        val json = """{"objectIDs":[$ids]}"""
        assertEquals(40, PublicWebMediaCatalog.extractMetMuseumOpenAccessObjectIds(json).size)
    }

    @Test
    fun metMuseumOpenAccessRequiresPerObjectPublicDomainFlagAndTrustedImageHost() {
        val searchUrls = PublicWebMediaCatalog.metMuseumOpenAccessSearchUrls()
        assertEquals(4, searchUrls.size)
        assertTrue(searchUrls.all(PublicWebMediaCatalog::isMetMuseumOpenAccessSearchUrl))
        assertTrue(searchUrls.none { it.contains("isPublicDomain=true") })
        assertEquals(listOf(436535, 45734),
            PublicWebMediaCatalog.extractMetMuseumOpenAccessObjectIds(
                """{"total":2,"objectIDs":[436535,45734,0,436535]}"""
            ))
        val record = """
            {"objectID":436535,"isPublicDomain":true,
             "primaryImage":"https://images.metmuseum.org/CRDImages/ep/original/DP-42549-001.jpg",
             "primaryImageSmall":"https://images.metmuseum.org/CRDImages/ep/web-large/DP-42549-001.jpg",
             "objectURL":"https://www.metmuseum.org/art/collection/search/436535",
             "title":"Wheat Field with Cypresses","artistDisplayName":"Vincent van Gogh"}
        """.trimIndent()
        val media = PublicWebMediaCatalog.extractMetMuseumOpenAccessMedia(record)
        assertNotNull(media)
        assertEquals("CC0 1.0", media?.license)
        assertEquals("https://creativecommons.org/publicdomain/zero/1.0/", media?.licenseUrl)
        assertEquals("Vincent van Gogh", media?.creator)
        assertEquals("permissive_metadata", PublicWebMediaCatalog.imageLicenseDecision(
            media?.license.orEmpty(), media?.licenseUrl.orEmpty(), media?.copyrighted.orEmpty(), ""))
        assertNull(PublicWebMediaCatalog.extractMetMuseumOpenAccessMedia(
            record.replace("\"isPublicDomain\":true", "\"isPublicDomain\":false")))
        assertNull(PublicWebMediaCatalog.extractMetMuseumOpenAccessMedia(
            record.replace("https://images.metmuseum.org/", "https://attacker.example/")))
        assertTrue(PublicWebMediaCatalog.isMetMuseumObjectApiUrl(
            "https://collectionapi.metmuseum.org/public/collection/v1/objects/436535"))
        assertFalse(PublicWebMediaCatalog.isMetMuseumObjectApiUrl(
            "https://attacker.example/public/collection/v1/objects/436535"))
    }

    @Test
    fun wikimediaCommonsApiPreservesPerFileLicenseEvidenceAndRejectsUnsafeMediaHosts() {
        val json = """
            {"query":{"pages":[
              {"title":"File:Open portrait.jpg","imageinfo":[{
                "url":"https://upload.wikimedia.org/wikipedia/commons/a/ab/Open.jpg",
                "thumburl":"https://upload.wikimedia.org/wikipedia/commons/thumb/a/ab/Open.jpg/1280px-Open.jpg",
                "mime":"image/jpeg","width":2400,"height":1600,
                "descriptionurl":"https://commons.wikimedia.org/wiki/File:Open_portrait.jpg",
                "extmetadata":{
                  "LicenseShortName":{"value":"CC BY 4.0"},
                  "LicenseUrl":{"value":"https://creativecommons.org/licenses/by/4.0/"},
                  "Artist":{"value":"Example Artist"},
                  "Copyrighted":{"value":"False"}
                }
              }]},
              {"title":"File:Unsafe.jpg","imageinfo":[{
                "url":"https://attacker.example/unsafe.jpg","mime":"image/jpeg",
                "width":2400,"height":1600,
                "extmetadata":{"LicenseShortName":{"value":"CC0"},
                  "LicenseUrl":{"value":"https://creativecommons.org/publicdomain/zero/1.0/"}}
              }]}
            ]}}
        """.trimIndent()
        val media = PublicWebMediaCatalog.extractWikimediaCommonsApiMedia(json)
        assertEquals(1, media.size)
        assertEquals("CC BY 4.0", media.single().license)
        assertEquals("Example Artist", media.single().creator)
        assertEquals("https://commons.wikimedia.org/wiki/File:Open_portrait.jpg", media.single().pageUrl)
        assertEquals("permissive_metadata", PublicWebMediaCatalog.imageLicenseDecision(
            media.single().license, media.single().licenseUrl, media.single().copyrighted, ""))
    }

    @Test
    fun imageRightsApiOrderStartsWithBroadOpenverseAndCommonsBeforeSlowCleveland() {
        val apis = PublicWebMediaCatalog.imageLicenseFirstApiSearchUrls()
        assertTrue(PublicWebMediaCatalog.isOpenverseApiSearchUrl(apis.first()))
        val commons = apis.indexOfFirst(PublicWebMediaCatalog::isWikimediaCommonsApiSearchUrl)
        val artic = apis.indexOfFirst(PublicWebMediaCatalog::isArtInstituteApiSearchUrl)
        val cleveland = apis.indexOfFirst(PublicWebMediaCatalog::isClevelandOpenAccessApiSearchUrl)
        assertTrue(commons > 0)
        assertTrue(artic > commons)
        assertTrue(cleveland > artic)
        assertEquals(8, apis.count(PublicWebMediaCatalog::isOpenverseApiSearchUrl))
        assertEquals(8, apis.count(PublicWebMediaCatalog::isWikimediaCommonsApiSearchUrl))
    }

    @Test
    fun clevelandApiAcceptsOnlyCc0RecordsWithImageAndPreservesRightsEvidence() {
        val json = """
            {"data":[
              {"id":1,"title":"CC0 artwork","share_license_status":"CC0",
               "url":"https://clevelandart.org/art/1",
               "creators":[{"name":"Example Artist"}],
               "images":{"web":{"url":"https://openaccess-cdn.clevelandart.org/1/1_web.jpg"}}},
              {"id":2,"title":"Copyrighted artwork","share_license_status":"Copyrighted",
               "url":"https://clevelandart.org/art/2",
               "images":{"web":{"url":"https://openaccess-cdn.clevelandart.org/2/2_web.jpg"}}},
              {"id":3,"title":"Untrusted image host","share_license_status":"CC0",
               "url":"https://clevelandart.org/art/3",
               "images":{"web":{"url":"https://attacker.example/3.jpg"}}}
            ]}
        """.trimIndent()
        val media = PublicWebMediaCatalog.extractClevelandOpenAccessMedia(json)
        assertEquals(1, media.size)
        assertEquals("CC0 1.0", media.single().license)
        assertEquals("https://creativecommons.org/publicdomain/zero/1.0/", media.single().licenseUrl)
        assertEquals("Example Artist", media.single().creator)
        assertEquals("permissive_metadata", PublicWebMediaCatalog.imageLicenseDecision(
            media.single().license, media.single().licenseUrl, media.single().copyrighted, ""))
    }

    @Test
    fun artInstituteApiAcceptsOnlyPublicDomainRecordsAndBuildsIiifImageUrl() {
        val json = """
            {"config":{"iiif_url":"https://www.artic.edu/iiif/2"},
             "data":[
              {"id":42,"title":"Public domain work","artist_title":"Example Artist",
               "image_id":"12345678-abcd-1234-abcd-123456789012","is_public_domain":true},
              {"id":43,"title":"Copyrighted work","image_id":"87654321-abcd-1234-abcd-123456789012",
               "is_public_domain":false}
             ]}
        """.trimIndent()
        val media = PublicWebMediaCatalog.extractArtInstitutePublicDomainMedia(json)
        assertEquals(1, media.size)
        assertEquals("https://www.artic.edu/iiif/2/12345678-abcd-1234-abcd-123456789012/full/1686,/0/default.jpg",
            media.single().mediaUrl)
        assertEquals("https://www.artic.edu/artworks/42", media.single().pageUrl)
        assertEquals("Public Domain", media.single().license)
        assertEquals("permissive_metadata", PublicWebMediaCatalog.imageLicenseDecision(
            media.single().license, media.single().licenseUrl, media.single().copyrighted, ""))
        assertTrue(PublicWebMediaCatalog.extractArtInstitutePublicDomainMedia(
            json.replace("https://www.artic.edu/iiif/2", "https://attacker.example/iiif/2")).isEmpty())
    }

    @Test
    fun imageTrainingRequiresPositivePermissiveLicenseDecision() {
        assertTrue(PublicWebMediaCatalog.isImageLicenseApprovedForTraining("permissive_metadata"))
        assertTrue(PublicWebMediaCatalog.isImageLicenseApprovedForTraining(
            PublicWebMediaCatalog.imageLicenseDecision("CC BY-SA 4.0", "", "", "")))
        assertFalse(PublicWebMediaCatalog.isImageLicenseApprovedForTraining("review_open"))
        assertFalse(PublicWebMediaCatalog.isImageLicenseApprovedForTraining("explicitly_restricted"))
        assertFalse(PublicWebMediaCatalog.isImageLicenseApprovedForTraining(""))
    }

    @Test
    fun legacyPendingImageCandidatesRequireTheirOwnExplicitAssetLicense() {
        assertTrue(PublicWebMediaCatalog.isPendingImageCandidateEligible(
            "CC BY 4.0", "https://creativecommons.org/licenses/by/4.0/", "", ""))
        assertTrue(PublicWebMediaCatalog.isPendingImageCandidateEligible(
            "CC0 1.0", "https://creativecommons.org/publicdomain/zero/1.0/", "", ""))
        assertFalse(PublicWebMediaCatalog.isPendingImageCandidateEligible("", "", "", ""))
        assertFalse(PublicWebMediaCatalog.isPendingImageCandidateEligible(
            "CC BY 4.0 (article-level only; figure rights unverified)", "", "", ""))
        assertFalse(PublicWebMediaCatalog.isPendingImageCandidateEligible(
            "CC BY-NC 4.0", "https://creativecommons.org/licenses/by-nc/4.0/", "", ""))
    }

    @Test
    fun imageSearchSeedsCoverTheAgreedVisualLearningBreadth() {
        val seeds = PublicWebMediaCatalog.imageSearchSeedQueries().joinToString(" ").lowercase()
        listOf(
            "diffusion", "text to image", "anime", "manga", "character design",
            "portrait", "facial expressions", "concept art", "architecture",
            "landscape", "lighting", "shadow", "color", "texture", "materials",
            "perspective", "composition", "3d rendered", "image-to-image"
        ).forEach { topic ->
            assertTrue("Missing visual-learning topic: $topic", seeds.contains(topic))
        }
        val queries = PublicWebMediaCatalog.imageSearchSeedQueries()
        assertTrue(queries.size >= 70)
        val licenseFirst = queries.take(32).joinToString(" ").lowercase()
        listOf(
            "site:commons.wikimedia.org/wiki/file/",
            "cc0",
            "cc by 4.0",
            "public domain",
            "site:metmuseum.org",
            "site:artic.edu",
            "site:si.edu",
            "site:rijksmuseum.nl",
            "site:openverse.org"
        ).forEach { marker ->
            assertTrue("Missing rights-first discovery marker: $marker", licenseFirst.contains(marker))
        }
        // Broad visual topics remain in the tail; license-first probing is additive,
        // not a replacement for the visual-learning subject coverage.
        val broadCoverage = queries.drop(32).joinToString(" ").lowercase()
        listOf("anime", "manga", "character design", "portrait", "concept art",
            "architecture", "landscape", "lighting", "texture", "materials",
            "perspective", "composition", "3d rendered").forEach { topic ->
            assertTrue("Missing broad visual topic: $topic", broadCoverage.contains(topic))
        }
    }

    @Test
    fun arxivArticleLicenseIsRetainedAsProvenanceButDoesNotClearFigures() {
        val page = "https://arxiv.org/html/2502.11477v1"
        val html = """<header><a>License: CC BY 4.0</a></header><figure><img src="figures/main.jpg"></figure>"""
        val evidence = PublicWebMediaCatalog.extractArxivArticleLicenseEvidence(page, html)
        assertEquals("CC BY 4.0", evidence.name)
        assertEquals("https://creativecommons.org/licenses/by/4.0/", evidence.url)
        val inheritedLabel = evidence.name + " (article-level only; figure rights unverified)"
        assertEquals("review_open", PublicWebMediaCatalog.imageLicenseDecision(
            inheritedLabel, "", "", ""))
        assertTrue(PublicWebMediaCatalog.extractArxivArticleLicenseEvidence(
            "https://example.org/html/2502.11477v1", html).name.isBlank())
        assertTrue(PublicWebMediaCatalog.extractArxivArticleLicenseEvidence(
            page, """<header>License: CC BY-NC 4.0</header>""").name.isBlank())
    }

    @Test
    fun licenseLinkParserRecognizesAnchorAndLinkElements() {
        assertEquals(
            "https://creativecommons.org/licenses/by/4.0/",
            PublicWebMediaCatalog.extractLicenseLink(
                """<a href="https://creativecommons.org/licenses/by/4.0/" rel="external license">CC BY</a>"""
            )
        )
        assertEquals(
            "https://creativecommons.org/publicdomain/zero/1.0/",
            PublicWebMediaCatalog.extractLicenseLink(
                """<link rel="license" href="https://creativecommons.org/publicdomain/zero/1.0/">"""
            )
        )
        assertNull(PublicWebMediaCatalog.extractLicenseLink("""<a href="https://example.org/">ordinary</a>"""))
    }

    private fun isPublic(value: String): Boolean {
        val address = InetAddress.getByName(value)
        assertNotNull(address)
        return PublicWebMediaCatalog.isGloballyRoutable(address)
    }
    @Test
    fun staleImageBootstrapCacheCannotFillBatchBeforeFreshSearchProvidersRun() {
        assertEquals(1, PublicWebMediaCatalog.imageBootstrapCachedUrlLimit(1))
        assertEquals(30, PublicWebMediaCatalog.imageBootstrapCachedUrlLimit(240))
        assertEquals(60, PublicWebMediaCatalog.imageBootstrapCachedUrlLimit(480))
        assertEquals(1_250, PublicWebMediaCatalog.imageBootstrapCachedUrlLimit(10_000))
    }

    @Test
    fun cachedImageCatalogRequiresExplicitPerAssetLicenseEvidence() {
        val licensed = PublicWebMediaCatalog.PageMedia(
            "https://example.org/page", "Open image", "Creator",
            "CC BY 4.0", "https://creativecommons.org/licenses/by/4.0/", "",
            "https://cdn.example.org/open.jpg", "image/jpeg"
        )
        val unlicensed = licensed.copy(license = "", licenseUrl = "")
        val articleOnly = licensed.copy(
            license = "CC BY 4.0 (article-level only; figure rights unverified)",
            licenseUrl = ""
        )
        assertTrue(PublicWebMediaCatalog.isCachedImageCandidateEligible(licensed))
        assertFalse(PublicWebMediaCatalog.isCachedImageCandidateEligible(unlicensed))
        assertFalse(PublicWebMediaCatalog.isCachedImageCandidateEligible(articleOnly))
    }

    @Test
    fun responsiveImageVariantsCollapseToOneAssetFamilyAcrossOptimizedFormats() {
        val original = "https://assets.example.org/language-ai-handbook/language-ai-handbook-cover.jpg"
        val small = "https://assets.example.org/_optimized/language-ai-handbook/language-ai-handbook-cover-128w.webp"
        val medium = "https://assets.example.org/_optimized/language-ai-handbook/language-ai-handbook-cover-256w.webp"
        val large = "https://assets.example.org/_optimized/language-ai-handbook/language-ai-handbook-cover-480w.webp"
        assertEquals(
            PublicWebMediaCatalog.imageVariantFamilyKey(original),
            PublicWebMediaCatalog.imageVariantFamilyKey(small)
        )
        assertEquals(
            PublicWebMediaCatalog.imageVariantFamilyKey(original),
            PublicWebMediaCatalog.imageVariantFamilyKey(medium)
        )
        assertEquals(
            PublicWebMediaCatalog.imageVariantFamilyKey(original),
            PublicWebMediaCatalog.imageVariantFamilyKey(large)
        )
        val page = "https://mbrenndoerfer.com/writing/multimodal-training-data-image-text-curation"
        val variants = listOf(original, small, medium, large).mapIndexed { index, url ->
            PublicWebMediaCatalog.PageMedia(page, "Book cover $index", "", "", "", "", url, "image/unknown")
        }
        val deduplicated = PublicWebMediaCatalog.deduplicateImageVariants(variants)
        assertEquals(1, deduplicated.size)
        assertEquals(original, deduplicated.single().mediaUrl)
    }

    @Test
    fun oneArticleCannotFillAnImageDiscoveryBatchWithDozensOfDifferentAssets() {
        val page = "https://example.org/article"
        val assets = (1..50).map { index ->
            PublicWebMediaCatalog.PageMedia(
                page, "Asset $index", "", "", "", "",
                "https://cdn.example.org/assets/image-$index.jpg", "image/jpeg"
            )
        }
        assertEquals(
            PublicWebMediaCatalog.MAX_IMAGE_ASSETS_PER_SOURCE_PAGE,
            PublicWebMediaCatalog.deduplicateImageVariants(assets).size
        )
    }

    @Test
    fun imageDiscoveryUsesRequestedBatchSizeInsteadOfOnePage() {
        assertEquals(20, PublicWebMediaCatalog.imageDiscoveryPageBudget(1))
        assertEquals(160, PublicWebMediaCatalog.imageDiscoveryPageBudget(8))
        assertEquals(480, PublicWebMediaCatalog.imageDiscoveryPageBudget(24))
        assertEquals(960, PublicWebMediaCatalog.imageDiscoveryPageBudget(48))
        assertEquals(2_400, PublicWebMediaCatalog.imageDiscoveryPageBudget(120))
        assertEquals(172_800, PublicWebMediaCatalog.imageDiscoveryPageBudget(8_640))
        assertEquals(20, PublicWebMediaCatalog.imageDiscoveryPageBudget(0))
    }

    @Test
    fun imageDiscoveryTargetScalesFromMeasuredDeviceThroughput() {
        assertEquals(12, PublicWebMediaCatalog.imageDiscoveryTargetForDuration(60_000L))
        assertEquals(60, PublicWebMediaCatalog.imageDiscoveryTargetForDuration(5L * 60_000L))
        assertEquals(360, PublicWebMediaCatalog.imageDiscoveryTargetForDuration(30L * 60_000L))
        assertEquals(720, PublicWebMediaCatalog.imageDiscoveryTargetForDuration(60L * 60_000L))
        assertEquals(4_320, PublicWebMediaCatalog.imageDiscoveryTargetForDuration(6L * 60L * 60L * 1_000L))
    }

    @Test
    fun imageProcessingQuotaCapsFilesPerRunAndScalesWithDuration() {
        val fiveMinuteLimit = PublicWebMediaCatalog.imageDiscoveryTargetForDuration(5L * 60_000L)
        val tenMinuteLimit = PublicWebMediaCatalog.imageDiscoveryTargetForDuration(10L * 60_000L)
        assertEquals(60, fiveMinuteLimit)
        assertEquals(120, tenMinuteLimit)
        assertFalse(PublicWebMediaCatalog.imageProcessingQuotaReached(30, 20, 9, fiveMinuteLimit))
        assertTrue(PublicWebMediaCatalog.imageProcessingQuotaReached(30, 20, 10, fiveMinuteLimit))
        assertTrue(PublicWebMediaCatalog.imageProcessingQuotaReached(120, 0, 0, tenMinuteLimit))
    }

    @Test
    fun emptyImageDiscoveryBatchKeepsRunAliveUntilDeadlineOrSafetyStop() {
        assertTrue(PublicWebMediaCatalog.shouldContinueImageDiscovery(false, false, 1L))
        assertFalse(PublicWebMediaCatalog.shouldContinueImageDiscovery(true, false, 1L))
        assertFalse(PublicWebMediaCatalog.shouldContinueImageDiscovery(false, true, 1L))
        assertFalse(PublicWebMediaCatalog.shouldContinueImageDiscovery(false, false, 0L))
    }

    @Test
    fun imageTrainingRejectsSmallThumbnailsAndAcceptsUsefulResolutions() {
        assertFalse(PublicWebMediaCatalog.isTrainingImageResolution(32, 32))
        assertFalse(PublicWebMediaCatalog.isTrainingImageResolution(128, 128))
        assertFalse(PublicWebMediaCatalog.isTrainingImageResolution(540, 234))
        assertTrue(PublicWebMediaCatalog.isTrainingImageResolution(256, 256))
        assertTrue(PublicWebMediaCatalog.isTrainingImageResolution(1280, 720))
        assertTrue(PublicWebMediaCatalog.isTrainingImageResolution(720, 1280))
    }

    @Test
    fun imageSearchDoesNotBorrowResearchCatalogQueries() {
        assertFalse(PublicWebMediaCatalog.usesLearnedCatalogQueries("images"))
        assertTrue(PublicWebMediaCatalog.usesLearnedCatalogQueries("research"))
        assertTrue(PublicWebMediaCatalog.usesLearnedCatalogQueries("videos"))
    }

    @Test
    fun imageDiscoveryFiltersGithubChromeAndDocumentPagesBeforeTheyBecomeCandidates() {
        assertTrue(PublicWebMediaCatalog.isDecorativeImageUrl(
            "https://github.githubassets.com/assets/platform-025c223913033b6d.webp"))
        assertTrue(PublicWebMediaCatalog.isDecorativeImageUrl(
            "https://opengraph.githubassets.com/abc/repo"))
        assertTrue(PublicWebMediaCatalog.isNonImageDiscoveryPage(
            "https://github.com/owner/repo/blob/main/.gitignore"))
        assertTrue(PublicWebMediaCatalog.isNonImageDiscoveryPage(
            "https://github.com/owner/repo/actions"))
        assertTrue(PublicWebMediaCatalog.isNonImageDiscoveryPage(
            "https://github.com/customer-terms/github-data-protection-agreement?locale=en-US"))
        assertTrue(PublicWebMediaCatalog.isNonImageDiscoveryPage(
            "https://docs.google.com/document/d/example/edit"))
        assertFalse(PublicWebMediaCatalog.isNonImageDiscoveryPage(
            "https://commons.wikimedia.org/wiki/File:Open_image.jpg"))
        assertFalse(PublicWebMediaCatalog.isDecorativeImageUrl(
            "https://user-images.githubusercontent.com/123/image.webp"))
    }

    @Test
    fun imageDiscoveryRejectsVideoFilesAndKeepsRasterImageUrls() {
        assertTrue(PublicWebMediaCatalog.isVideoMediaUrl("https://cdn.example.org/clip.mp4"))
        assertTrue(PublicWebMediaCatalog.isVideoMediaUrl("https://cdn.example.org/clip.webm?download=1"))
        assertTrue(PublicWebMediaCatalog.isVideoMediaUrl("https://cdn.example.org/stream.m3u8"))
        assertTrue(PublicWebMediaCatalog.isVideoMediaUrl("https://cdn.example.org/clip.ogv"))
        assertFalse(PublicWebMediaCatalog.isVideoMediaUrl("https://cdn.example.org/frame.webp"))
        assertFalse(PublicWebMediaCatalog.isVideoMediaUrl("https://cdn.example.org/photo.jpg?size=large"))
    }

    @Test
    fun decorativeBadgesAreExcludedIncludingGithubCamoWrappedShields() {
        val badge = "https://img.shields.io/static/v1?label=build&message=passing"
        val encoded = badge.toByteArray(Charsets.UTF_8).joinToString("") { "%02x".format(it) }
        val camo = "https://camo.githubusercontent.com/${"a".repeat(40)}/$encoded"
        val realImage = "https://cdn.example.org/public-artwork.jpg"
        val encodedRealImage = realImage.toByteArray(Charsets.UTF_8).joinToString("") { "%02x".format(it) }
        val camoRealImage = "https://camo.githubusercontent.com/${"b".repeat(40)}/$encodedRealImage"

        assertTrue(PublicWebMediaCatalog.isDecorativeImageUrl(badge))
        assertTrue(PublicWebMediaCatalog.isDecorativeImageUrl(camo))
        assertEquals(badge, PublicWebMediaCatalog.decodedCamoTargetUrl(camo))

        // Real GitHub Camo + shields.io URL observed in device report.
        // Its label contains a literal space, which must not bypass filtering.
        val reportedCamo = "https://camo.githubusercontent.com/e50b8528d6f39fed7e0a067b7d2e34e0ecd8ce2e04647464a91beae42b69177c/68747470733a2f2f696d672e736869656c64732e696f2f7374617469632f76313f6c6162656c3d5069784172742d5369676d6120436f6465266d6573736167653d47697468756226636f6c6f723d626c7565266c6f676f3d6769746875622d7061676573"
        assertTrue(PublicWebMediaCatalog.isDecorativeImageUrl(reportedCamo))
        assertEquals(
            "https://img.shields.io/static/v1?label=PixArt-Sigma%20Code&message=Github&color=blue&logo=github-pages",
            PublicWebMediaCatalog.decodedCamoTargetUrl(reportedCamo)
        )
        assertEquals(realImage, PublicWebMediaCatalog.decodedCamoTargetUrl(camoRealImage))
        assertNull(PublicWebMediaCatalog.decodedCamoTargetUrl(realImage))
        assertFalse(PublicWebMediaCatalog.isDecorativeImageUrl(camoRealImage))
        assertFalse(PublicWebMediaCatalog.isDecorativeImageUrl("https://cdn.example.org/image.jpg"))
        assertTrue(PublicWebMediaCatalog.isDecorativeImageUrl(
            "https://github.githubassets.com/images/modules/site/icons/footer/linkedin.svg"
        ))
        assertTrue(PublicWebMediaCatalog.isDecorativeImageUrl("https://cdn.example.org/vector-art.svg"))
        assertFalse(PublicWebMediaCatalog.isDecorativeImageUrl("https://cdn.example.org/vector-art.webp"))
        assertTrue(PublicWebMediaCatalog.isDecorativeImageUrl(
            "https://github.githubassets.com/images/modules/site/icons/footer/linkedin.svg"
        ))
        assertTrue(PublicWebMediaCatalog.isDecorativeImageUrl("https://cdn.example.org/vector-art.svg"))
        assertFalse(PublicWebMediaCatalog.isDecorativeImageUrl("https://cdn.example.org/vector-art.webp"))
    }

}
