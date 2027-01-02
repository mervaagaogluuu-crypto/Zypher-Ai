package studio.zypher.rendernode

import android.util.AtomicFile
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.Proxy
import java.net.URI
import java.net.URL
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.util.concurrent.TimeUnit
import java.util.concurrent.Executors
import java.util.concurrent.Callable
import javax.net.ssl.SSLSocketFactory
import javax.net.ssl.X509TrustManager
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.Locale
import java.util.Date
import java.util.TimeZone
import java.text.SimpleDateFormat
import java.util.concurrent.ConcurrentHashMap

/**
 * Provider-neutral public-web media discovery.
 *
 * Zypher bootstraps from query-driven public search indexes when no saved graph exists,
 * then follows ordinary public links and extracts openly declared media metadata.
 * Content platforms and topics are not privileged by the app.
 * License evidence is retained for provenance; only positively identified permissive
 * terms may pass the separate image-training gate.
 */
internal object PublicWebMediaCatalog {
    data class Discovery<T>(
        val candidates: List<T>,
        val pagesVisited: Int,
        val linksQueued: Int,
        val remainingFrontier: Int,
        val errors: List<String>,
        val bootstrapRequired: Boolean,
        val rateLimited: Boolean,
        val bootstrapSource: String = "",
        val bootstrapPage: Int = -1,
        val policySkips: List<String> = emptyList(),
        val mediaTypeSkips: List<String> = emptyList(),
        val pagesAttempted: Int = 0,
        val rightsApiResultsParsed: Int = 0,
        val rightsApiPermissiveResults: Int = 0,
        val rightsApiCandidatesInCrawlResult: Int = 0,
        val rightsApiExcludedAlreadyAttempted: Int = 0,
        val rightsApiExcludedRobots: Int = 0,
        val rightsApiEligibleBeforeLimit: Int = 0,
        val rightsApiReturnedToService: Int = 0,
        val rightsApiDroppedByBatchLimit: Int = 0
    )

    internal data class BootstrapResult(val urls: List<String>, val source: String, val page: Int, val error: String = "", val query: String = "", val resultCount: Int = 0)

    internal data class PageMedia(
        val pageUrl: String,
        val title: String,
        val creator: String,
        val license: String,
        val licenseUrl: String,
        val copyrighted: String,
        val mediaUrl: String,
        val mime: String,
        val discoveryOrigin: String = "fresh_page"
    )

    internal data class GitHubRepositoryLicenseEvidence(
        val owner: String,
        val repository: String,
        val spdxId: String,
        val name: String,
        val path: String,
        val htmlUrl: String
    ) {
        fun toJson(): JSONObject = JSONObject()
            .put("owner", owner).put("repository", repository)
            .put("spdxId", spdxId).put("name", name)
            .put("path", path).put("licenseFileUrl", htmlUrl)
            .put("scope", "repository_metadata_only_asset_clearance_not_inferred")
    }

    internal data class StructuredMedia(
        val mediaUrl: String,
        val title: String,
        val creator: String,
        val license: String,
        val licenseUrl: String,
        val copyrighted: String
    )

    private data class CrawlResult(
        val items: List<PageMedia>,
        val pagesVisited: Int,
        val linksQueued: Int,
        val remainingFrontier: Int,
        val errors: List<String>,
        val bootstrapRequired: Boolean,
        val rateLimited: Boolean,
        val bootstrapSource: String = "",
        val bootstrapPage: Int = -1,
        val policySkips: List<String> = emptyList(),
        val mediaTypeSkips: List<String> = emptyList(),
        val pagesAttempted: Int = 0,
        val rightsApiResultsParsed: Int = 0,
        val rightsApiPermissiveResults: Int = 0
    )

    private data class RobotsRule(val allow: Boolean, val pattern: String, val specificity: Int)

    internal const val IMAGE_LICENSE_FIRST_API_POLICY_VERSION = 9
    private const val MAX_PAGE_BYTES = 1_500_000
    private const val IMAGE_BOOTSTRAP_REFRESH_PAGE_INTERVAL = 20
    internal const val IMAGE_BOOTSTRAP_MAX_DURATION_MS = 45_000L
    internal fun imageDiscoveryShouldStop(elapsedMs: Long, durationMs: Long, externallyStopped: Boolean): Boolean {
        val processingReserveMs = (durationMs.coerceAtLeast(0L) / 3L).coerceIn(30_000L, 180_000L)
        val discoveryBudgetMs = (durationMs - processingReserveMs).coerceAtLeast(0L)
        return externallyStopped || elapsedMs >= discoveryBudgetMs
    }
    // Keep institutional object APIs near the front without letting a large
    // object-ID expansion consume an entire short run before ordinary search pages.
    internal const val MAX_MET_OBJECT_PRIORITY_PER_BATCH = 8
    private const val CONTACT_AGENT = "ZypherAI/1.39 (Android; provider-neutral public web discovery; https://github.com/mervaagaogluuu-crypto/Zypher-Ai/issues)"
    private val activeConnections = ConcurrentHashMap.newKeySet<HttpURLConnection>()
    private val activeConnectionsByThread = ConcurrentHashMap<Thread, MutableSet<HttpURLConnection>>()
    private val connectionOwners = ConcurrentHashMap<HttpURLConnection, Thread>()

    private fun trackActiveConnection(connection: HttpURLConnection) {
        val owner = Thread.currentThread()
        if (owner.isInterrupted) {
            connection.disconnect()
            throw InterruptedException("Öffentlicher Webabruf wurde vor dem Verbindungsstart abgebrochen.")
        }
        activeConnections.add(connection)
        connectionOwners[connection] = owner
        activeConnectionsByThread.computeIfAbsent(owner) { ConcurrentHashMap.newKeySet<HttpURLConnection>() }.add(connection)
        // Close the race where cancellation lands between the first check and registration.
        if (owner.isInterrupted) {
            untrackActiveConnection(connection)
            connection.disconnect()
            throw InterruptedException("Öffentlicher Webabruf wurde beim Verbindungsstart abgebrochen.")
        }
    }

    private fun untrackActiveConnection(connection: HttpURLConnection) {
        activeConnections.remove(connection)
        val owner = connectionOwners.remove(connection) ?: return
        val owned = activeConnectionsByThread[owner] ?: return
        owned.remove(connection)
        if (owned.isEmpty()) activeConnectionsByThread.remove(owner, owned)
    }

    fun cancelActiveRequestsFor(owner: Thread?) {
        if (owner == null) return
        val connections = activeConnectionsByThread.remove(owner)?.toList().orEmpty()
        connections.forEach { connection ->
            connectionOwners.remove(connection)
            activeConnections.remove(connection)
            runCatching { connection.disconnect() }
        }
    }
    private val robotsCache = ConcurrentHashMap<String, List<RobotsRule>>()
    private val githubRepositoryLicenseCache = ConcurrentHashMap<String, GitHubRepositoryLicenseEvidence>()
    private val githubRepositoryLicenseMisses = ConcurrentHashMap<String, Long>()

    /**
     * Query-driven public-web discovery. Search engines are indexes only; every
     * returned content URL is fetched later through the pinned, robots-aware crawler.
     * Each worker owns its own query cursor, engine history and durable result cache.
     */
    private data class SearchProvider(val id: String, val template: String, val descriptorUrl: String = "")
    private data class SearchAttempt(
        val provider: SearchProvider,
        val searchUrl: String,
        val html: String,
        val urls: List<String>,
        val error: String
    )

    private const val MAX_PARALLEL_SEARCH_PROVIDERS = 8
    private const val SEARCH_PROVIDER_BATCH_TIMEOUT_MS = 20_000L
    private val searchExecutor = Executors.newFixedThreadPool(MAX_PARALLEL_SEARCH_PROVIDERS) { task ->
        Thread(task, "ZAIpher-SearchProvider").apply { isDaemon = true }
    }

    internal fun selectParallelSearchProviderIds(
        providerIds: List<String>,
        cursor: Long,
        maxParallel: Int = MAX_PARALLEL_SEARCH_PROVIDERS
    ): List<String> {
        if (providerIds.isEmpty()) return emptyList()
        val count = minOf(providerIds.size, maxParallel.coerceAtLeast(1))
        val start = (cursor.coerceAtLeast(0L) % providerIds.size).toInt()
        return (0 until count).map { providerIds[(start + it) % providerIds.size] }
    }
    private const val SEARCH_PROVIDER_DIRECTORY_URL = "https://searx.space/data/instances.json"
    private const val SEARCH_PROVIDER_DIRECTORY_REFRESH_MS = 6L * 60L * 60L * 1000L
    private const val SEARCH_PROVIDER_POLICY_COOLDOWN_MS = 6L * 60L * 60L * 1000L
    private const val MAX_DIRECTORY_SEARCH_PROVIDERS = 20

    /**
     * Discover independent SearXNG search instances from the public live-status
     * directory. This is an additional bootstrap path, not a content-domain
     * allowlist; instances are still checked by the normal public-HTTPS policy.
     */
    private fun discoverDirectorySearchProviders(
        state: JSONObject,
        providers: MutableList<SearchProvider>,
        shouldStop: () -> Boolean
    ) {
        val now = System.currentTimeMillis()
        val lastAttempt = state.optLong("providerDirectoryAttemptedAtEpochMs", 0L)
        val lastChecked = state.optLong("providerDirectoryCheckedAtEpochMs", 0L)
        val retryWindow = if (lastChecked > 0L) SEARCH_PROVIDER_DIRECTORY_REFRESH_MS else 15L * 60L * 1000L
        if (now - lastAttempt < retryWindow || shouldStop()) return
        state.put("providerDirectoryAttemptedAtEpochMs", now)
        val body = runCatching { fetchText(SEARCH_PROVIDER_DIRECTORY_URL, shouldStop = shouldStop) }.getOrNull()
            ?: return
        val instances = runCatching { JSONObject(body).optJSONObject("instances") }.getOrNull() ?: return
        var discovered = 0
        val keys = instances.keys()
        while (keys.hasNext() && !shouldStop() && discovered < MAX_DIRECTORY_SEARCH_PROVIDERS) {
            val instanceUrl = keys.next()
            val item = instances.optJSONObject(instanceUrl) ?: continue
            val http = item.optJSONObject("http") ?: continue
            if (http.optInt("status_code", -1) != 200 || !http.isNull("error")) continue
            if ((item.optJSONArray("comments")?.length() ?: 0) > 0) continue
            val base = normalizePublicUrl(instanceUrl) ?: continue
            val template = base.trimEnd('/') + "/search?q={searchTerms}"
            if (providers.any { it.template == template }) continue
            providers += SearchProvider("searxng-" + sha256(base).take(20), template, SEARCH_PROVIDER_DIRECTORY_URL)
            discovered++
        }
        state.put("providerDirectoryCheckedAtEpochMs", now)
            .put("providerDirectoryLastDiscovered", discovered)
    }

    private fun defaultSearchProviders() = listOf(
        SearchProvider("ddg-html", "https://html.duckduckgo.com/html/?q={searchTerms}"),
        SearchProvider("bing-html", "https://www.bing.com/search?q={searchTerms}&count=50"),
        SearchProvider("google-html", "https://www.google.com/search?q={searchTerms}&num=50"),
        SearchProvider("brave-html", "https://search.brave.com/search?q={searchTerms}&source=web"),
        SearchProvider("mojeek-html", "https://www.mojeek.com/search?q={searchTerms}"),
        SearchProvider("yahoo-html", "https://search.yahoo.com/search?p={searchTerms}"),
        SearchProvider("ecosia-html", "https://www.ecosia.org/search?q={searchTerms}"),
        SearchProvider("qwant-html", "https://www.qwant.com/?q={searchTerms}&t=web"),
        SearchProvider("startpage-html", "https://www.startpage.com/sp/search?query={searchTerms}"),
        SearchProvider("yandex-html", "https://yandex.com/search/?text={searchTerms}"),
        // Additional regional indexes: useful coverage beyond the existing western engines.
        SearchProvider("baidu-html", "https://www.baidu.com/s?wd={searchTerms}"),
        SearchProvider("naver-html", "https://search.naver.com/search.naver?query={searchTerms}"),
        SearchProvider("seznam-html", "https://search.seznam.cz/?q={searchTerms}"),
        SearchProvider("sogou-html", "https://www.sogou.com/web?query={searchTerms}"),
        SearchProvider("so360-html", "https://www.so.com/s?q={searchTerms}"),
        SearchProvider("shenma-html", "https://m.sm.cn/s?q={searchTerms}"),
        // Additional privacy/specialty and meta-search entry points; these are not counted as independent indexes.
        SearchProvider("swisscows-html", "https://swisscows.com/en/web?query={searchTerms}"),
        SearchProvider("yep-html", "https://yep.com/web?q={searchTerms}"),
        SearchProvider("metager-html", "https://metager.org/meta/meta.ger3?eingabe={searchTerms}"),
        SearchProvider("marginalia-html", "https://search.marginalia.nu/search?query={searchTerms}"),
        // Dedicated image verticals expose original media links in their result wrappers.
        // They are discovery indexes only; every asset still passes the exact license gate.
        SearchProvider("google-images", "https://www.google.com/search?tbm=isch&q={searchTerms}"),
        SearchProvider("bing-images", "https://www.bing.com/images/search?q={searchTerms}"),
        SearchProvider("brave-images", "https://search.brave.com/images?q={searchTerms}"),
        SearchProvider("duckduckgo-images", "https://duckduckgo.com/?q={searchTerms}&iax=images&ia=images"),
        SearchProvider("yahoo-images", "https://images.search.yahoo.com/search/images?p={searchTerms}"),
        SearchProvider("qwant-images", "https://www.qwant.com/?q={searchTerms}&t=images")
    )
    internal fun defaultSearchProviderIds(): List<String> = defaultSearchProviders().map { it.id }

    private fun loadSearchProviders(state: JSONObject): MutableList<SearchProvider> {
        // Built-in providers must stay ahead of directory-discovered SearXNG hosts.
        // Older state files may contain hundreds of SearXNG instances; loading them
        // first starved DuckDuckGo/Bing/Google/Brave/Mojeek for entire short runs.
        val result = linkedMapOf<String, SearchProvider>()
        defaultSearchProviders().forEach { result[it.id] = it }
        val saved = state.optJSONArray("searchProviders") ?: JSONArray()
        var supplementalCount = 0
        for (i in 0 until saved.length()) {
            val item = saved.optJSONObject(i) ?: continue
            val template = item.optString("template")
            val probe = template.replace("{searchTerms}", "zypher").replace("{count}", "10")
                .replace("{startIndex}", "1").replace("{startPage}", "1")
                .replace("{language}", "en").replace("{inputEncoding}", "UTF-8").replace("{outputEncoding}", "UTF-8")
            if (template.contains("{searchTerms}") && normalizePublicUrl(probe) != null) {
                val id = item.optString("id", "opensearch-$i")
                if (id !in result && supplementalCount < MAX_DIRECTORY_SEARCH_PROVIDERS) {
                    result[id] = SearchProvider(id, template, item.optString("descriptorUrl"))
                    supplementalCount++
                }
            }
        }
        return result.values.toMutableList()
    }

    internal fun searchProviderCooldownMs(reason: String): Long? = when {
        reason.contains("robots.txt", ignoreCase = true) -> SEARCH_PROVIDER_POLICY_COOLDOWN_MS
        reason.contains("HTTP 403", ignoreCase = true) || reason.contains("HTTP 451", ignoreCase = true) ->
            SEARCH_PROVIDER_POLICY_COOLDOWN_MS
        reason.contains("HTTP 429", ignoreCase = true) || reason.contains("HTTP 503", ignoreCase = true) ->
            15L * 60L * 1000L
        else -> null
    }

    internal fun searchProviderEmptyCooldownMs(consecutiveEmptyResponses: Int): Long? =
        if (consecutiveEmptyResponses >= 3) 30L * 60L * 1000L else null

    internal fun prioritizeBootstrapFrontier(existing: List<String>, fresh: List<String>): List<String> =
        (fresh.filterNot(existing.toHashSet()::contains) + existing).distinct()

    /** Keep authoritative, item-level rights registries ahead of stale broad-web results. */
    internal fun prioritizeUnvisitedLicenseFirstSources(
        existing: List<String>,
        prioritySources: List<String>,
        visited: Set<String>
    ): List<String> {
        val priority = prioritySources.distinct().filterNot { it in visited }
        val metObjectDetails = existing.filter(::isMetMuseumObjectApiUrl).filterNot { it in visited }
        val boundedMetPriority = metObjectDetails.take(MAX_MET_OBJECT_PRIORITY_PER_BATCH)
        val ordinarySearchPages = existing.filterNot { it in priority || it in metObjectDetails || it in visited }
        val remainingMetDetails = metObjectDetails.drop(MAX_MET_OBJECT_PRIORITY_PER_BATCH)
        // Process official rights endpoints first, then a small institutional-object
        // sample, then ordinary search pages. Remaining object IDs stay queued but
        // cannot starve independent web discovery for the whole run.
        return (priority + boundedMetPriority + ordinarySearchPages + remainingMetDetails).distinct()
    }

    /** Defer legacy, unlicensed cache entries while an eligible rights-first API seed remains. */
    internal fun shouldDeferLegacyImageCandidates(
        prioritySources: List<String>,
        visited: Set<String>,
        cooldowns: Map<String, Long>,
        nowMs: Long
    ): Boolean = prioritySources.any { it !in visited && (cooldowns[it] ?: 0L) <= nowMs }

    /**
     * Keep rights-API candidates first, but interleave independently discovered pages.
     * Fresh pages still pass the same fail-closed per-asset license gate in the worker;
     * only stale cached candidates are deferred while rights-first endpoints are pending.
     */
    internal fun selectImageCandidatesForLicensePriority(
        rightsFirstCandidates: List<PageMedia>,
        freshCandidates: List<PageMedia>,
        cachedCandidates: List<PageMedia>,
        deferLegacy: Boolean
    ): List<PageMedia> {
        val rights = rightsFirstCandidates.distinctBy { it.mediaUrl }
        val freshPages = freshCandidates
            .filterNot { it.discoveryOrigin == "rights_api" }
            .distinctBy { it.mediaUrl }
            .filterNot { candidate -> rights.any { it.mediaUrl == candidate.mediaUrl } }
        val prioritized = ArrayList<PageMedia>(rights.size + freshPages.size + cachedCandidates.size)
        var rightsIndex = 0
        var freshIndex = 0
        while (rightsIndex < rights.size || freshIndex < freshPages.size) {
            if (rightsIndex < rights.size) prioritized += rights[rightsIndex++]
            if (freshIndex < freshPages.size) prioritized += freshPages[freshIndex++]
        }
        if (!deferLegacy) prioritized += cachedCandidates
        return prioritized.distinctBy { it.mediaUrl }
    }

    /**
     * Prefer an API record when its exact per-asset metadata passes the same fail-closed
     * training license gate used later by the service. Some authoritative registries
     * (notably Art Institute Public Domain records) expose an explicit rights label but
     * no separate deed URL; requiring both fields here discarded valid API candidates
     * even though imageLicenseDecision correctly approves the label.
     */
    internal fun mergeRightsFirstApiCandidate(existing: PageMedia?, apiCandidate: PageMedia): PageMedia =
        if (isImageLicenseApprovedForTraining(imageLicenseDecision(
                apiCandidate.license, apiCandidate.licenseUrl, apiCandidate.copyrighted, ""
            ))) apiCandidate
        else existing ?: apiCandidate

    /** Documentation pages are not image-search result pages. */
    internal fun isOpenverseDocumentationPage(rawUrl: String): Boolean {
        val uri = runCatching { URI(rawUrl) }.getOrNull() ?: return false
        return uri.scheme.equals("https", true) &&
            uri.host.equals("docs.openverse.org", true)
    }

    /** Creative Commons deed pages are license metadata, not image-source pages. */
    internal fun isCreativeCommonsLicenseNavigation(rawUrl: String): Boolean {
        val uri = runCatching { URI(rawUrl) }.getOrNull() ?: return false
        val host = uri.host?.lowercase(Locale.ROOT) ?: return false
        return uri.scheme.equals("https", true) &&
            host in setOf("creativecommons.org", "www.creativecommons.org", "wiki.creativecommons.org")
    }

    /** Keep throttled pages durable but move them behind all currently eligible pages. */
    internal fun prioritizeAfterRateLimit(frontier: List<String>, throttled: Set<String>): List<String> =
        (frontier.filterNot { it in throttled } + frontier.filter { it in throttled }).distinct()

    internal fun selectEligibleCrawlBatch(
        frontier: List<String>,
        visited: Set<String>,
        cooldowns: Map<String, Long>,
        nowMs: Long,
        pageBudget: Int
    ): List<String> = frontier.asSequence()
        .filterNot { it in visited }
        .filter { (cooldowns[it] ?: 0L) <= nowMs }
        .take(pageBudget.coerceAtLeast(1))
        .toList()

    /** Snapshot keys before pruning: JSONObject.keys() iterates its live backing map. */
    internal fun pruneExpiredRateLimits(rateLimitedPages: JSONObject, nowMs: Long): Map<String, Long> {
        val keysSnapshot = rateLimitedPages.keys().asSequence().toList()
        val activeCooldowns = linkedMapOf<String, Long>()
        for (url in keysSnapshot) {
            val until = rateLimitedPages.optLong(url, 0L)
            if (until > nowMs) activeCooldowns[url] = until
            else rateLimitedPages.remove(url)
        }
        return activeCooldowns
    }
    private fun persistSearchProviders(state: JSONObject, providers: List<SearchProvider>) {
        state.put("searchProviders", JSONArray().apply {
            providers.forEach { put(JSONObject().put("id", it.id).put("template", it.template).put("descriptorUrl", it.descriptorUrl)) }
        })
    }
    private fun discoverOpenSearchProviders(html: String, baseUrl: String, providers: MutableList<SearchProvider>, shouldStop: () -> Boolean) {
        val known = providers.map { it.descriptorUrl }.toMutableSet()
        for (match in Regex("(?is)<link\\b[^>]*>").findAll(html)) {
            if (shouldStop()) return
            val tag = match.value
            fun attr(name: String): String {
                val match = Regex("""(?is)\b${Regex.escape(name)}\s*=\s*(?:"([^"]*)"|'([^']*)'|([^\s>]+))""").find(tag)
                    ?: return ""
                return (1..3).firstNotNullOfOrNull { match.groups[it]?.value }.orEmpty()
            }
            val openSearchMime = "application/opensearchdescription+xml"
            val relTokens = attr("rel").split(Regex("\\s+"))
            val mediaType = attr("type").substringBefore(';').trim()
            if (relTokens.none { it.equals("search", ignoreCase = true) } ||
                !mediaType.equals(openSearchMime, ignoreCase = true)) continue
            val descriptor = runCatching { URI(baseUrl).resolve(decodeHtml(attr("href"))).toString() }.getOrNull()?.let(::normalizePublicUrl) ?: continue
            if (!known.add(descriptor)) continue
            val xml = runCatching { fetchText(descriptor, shouldStop = shouldStop) }.getOrNull() ?: continue
            val urlTag = Regex("(?is)<Url\\b[^>]*>").findAll(xml).firstOrNull { it.value.contains("text/html", true) }?.value ?: continue
            val template = Regex("(?is)\\btemplate\\s*=\\s*(['\"])(.*?)\\1").find(urlTag)?.groupValues?.getOrNull(2)?.let(::decodeHtml)?.trim().orEmpty()
            if (!template.contains("{searchTerms}", true)) continue
            val probe = template.replace(Regex("(?i)\\{searchTerms\\}"), "zypher")
                .replace(Regex("(?i)\\{count\\}"), "10").replace(Regex("(?i)\\{startIndex\\}"), "1")
                .replace(Regex("(?i)\\{startPage\\}"), "1").replace(Regex("(?i)\\{language\\}"), "en")
                .replace(Regex("(?i)\\{inputEncoding\\}"), "UTF-8").replace(Regex("(?i)\\{outputEncoding\\}"), "UTF-8")
            if (normalizePublicUrl(probe) != null) {
                val id = "opensearch-" + sha256(descriptor).take(20)
                if (providers.none { it.id == id || it.template == template }) providers += SearchProvider(id, template, descriptor)
            }
        }
    }
    @Synchronized
    internal fun learnSearchProviders(filesDir: File, profile: String, html: String, baseUrl: String, shouldStop: () -> Boolean) {
        if (profile !in setOf("research", "images", "videos") || shouldStop()) return
        val root = File(filesDir, "zypher-sources").apply { mkdirs() }
        val stateFile = File(root, "public-web-bootstrap-$profile-state.json")
        val state = runCatching { JSONObject(stateFile.readText(StandardCharsets.UTF_8)) }.getOrElse { JSONObject() }
        val providers = loadSearchProviders(state)
        discoverOpenSearchProviders(html, baseUrl, providers, shouldStop)
        persistSearchProviders(state, providers)
        writeAtomic(stateFile, state.toString(2))
    }

    private fun expandSearchTemplate(template: String, query: String): String {
        val encoded = java.net.URLEncoder.encode(query, "UTF-8")
        val expanded = template.replace(Regex("(?i)\\{searchTerms\\}"), encoded)
            .replace(Regex("(?i)\\{count\\}"), "50").replace(Regex("(?i)\\{startIndex\\}"), "1")
            .replace(Regex("(?i)\\{startPage\\}"), "1").replace(Regex("(?i)\\{language\\}"), "en")
            .replace(Regex("(?i)\\{inputEncoding\\}"), "UTF-8").replace(Regex("(?i)\\{outputEncoding\\}"), "UTF-8")
        require(!Regex("""\{[^}]+\}""").containsMatchIn(expanded))
        return normalizePublicUrl(expanded) ?: throw IllegalArgumentException("Ungültige OpenSearch-Vorlage.")
    }

    /**
     * Broad, intentionally interleaved image-discovery themes. Search results are only
     * candidate pages: every media URL still passes robots, MIME, resolution and license
     * policy before it can enter the on-device training pipeline.
     */
    /**
     * Openverse offers a documented image-search API with explicit license filters.
     * Keep the query set focused and small: each response returns multiple independently
     * attributed records. The result is still revalidated locally before any download.
     */
    internal fun openverseApiSearchUrls(): List<String> {
        val topics = listOf(
            "anime character illustration",
            "fantasy architecture environment",
            "landscape concept art",
            "portrait lighting photography",
            "material texture close up",
            "digital painting illustration",
            "3D environment render",
            "botanical illustration"
        )
        return topics.map { query ->
            "https://api.openverse.org/v1/images/?q=" +
                java.net.URLEncoder.encode(query, "UTF-8") +
                "&license=cc0%2Cby%2Cby-sa%2Cpdm&license_type=commercial%2Cmodification" +
                "&mature=false&filter_dead=true&page_size=20"
        }
    }


    /**
     * Direct, documented museum APIs with explicit per-item image-rights fields.
     * Each endpoint is still subject to the same HTTPS, DNS-pinning and robots checks.
     * Query volume is intentionally small and sequential.
     */
    internal fun wikimediaCommonsApiSearchUrls(): List<String> {
        val topics = listOf(
            "CC0 anime illustration", "CC BY 4.0 character design",
            "CC0 fantasy landscape", "CC BY-SA 4.0 material texture",
            "CC0 architecture photography", "CC BY 4.0 portrait lighting",
            "CC0 botanical illustration", "CC BY 4.0 3D render"
        )
        return topics.map { query ->
            "https://commons.wikimedia.org/w/api.php?action=query&generator=search" +
                "&gsrnamespace=6&gsrlimit=50&gsrsearch=" +
                java.net.URLEncoder.encode(query, "UTF-8") +
                "&prop=imageinfo&iiprop=url%7Cmime%7Csize%7Cextmetadata" +
                "&iiurlwidth=1280&format=json&formatversion=2"
        }
    }

    internal fun isWikimediaCommonsApiSearchUrl(rawUrl: String): Boolean {
        val uri = runCatching { URI(rawUrl) }.getOrNull() ?: return false
        val query = uri.rawQuery.orEmpty()
        return uri.scheme.equals("https", true) &&
            uri.host.equals("commons.wikimedia.org", true) &&
            uri.path == "/w/api.php" && query.contains("generator=search") &&
            query.contains("gsrnamespace=6") && query.contains("extmetadata")
    }

    /** Commons API records carry item-level license metadata, not page-level guesses. */
    internal fun extractWikimediaCommonsApiMedia(jsonText: String): List<PageMedia> {
        return try {
            val pages = JSONObject(jsonText).optJSONObject("query")?.optJSONArray("pages") ?: return emptyList()
            val result = mutableListOf<PageMedia>()
            for (index in 0 until pages.length()) {
                val page = pages.optJSONObject(index) ?: continue
                val info = page.optJSONArray("imageinfo")?.optJSONObject(0) ?: continue
                val mediaUrl = info.optString("thumburl").ifBlank { info.optString("url") }
                val mediaUri = runCatching { URI(mediaUrl) }.getOrNull()
                if (!mediaUri?.scheme.equals("https", true) ||
                    !mediaUri?.host.equals("upload.wikimedia.org", true)) continue
                val mime = info.optString("mime")
                if (!mime.startsWith("image/", true) ||
                    info.optInt("width", 0) < 256 || info.optInt("height", 0) < 256) continue
                val meta = info.optJSONObject("extmetadata") ?: continue
                fun metadata(name: String): String =
                    meta.optJSONObject(name)?.optString("value").orEmpty().let(::decodeHtml)
                        .replace(Regex("<[^>]+>"), " ").replace(Regex("\\s+"), " ").trim()
                val license = metadata("LicenseShortName")
                val licenseUrl = metadata("LicenseUrl")
                if (license.isBlank() || licenseUrl.isBlank()) continue
                val title = page.optString("title").removePrefix("File:")
                val description = info.optString("descriptionurl")
                val landingUri = runCatching { URI(description) }.getOrNull()
                val landing = if (landingUri?.scheme.equals("https", true) &&
                    landingUri?.host.equals("commons.wikimedia.org", true)) description
                    else "https://commons.wikimedia.org/wiki/" +
                        java.net.URLEncoder.encode(page.optString("title"), "UTF-8").replace("+", "_")
                result += PageMedia(landing, title.ifBlank { "Wikimedia Commons image" },
                    metadata("Artist"), license, licenseUrl, metadata("Copyrighted"), mediaUrl, mime)
            }
            result.distinctBy { it.mediaUrl }
        } catch (_: Throwable) { emptyList() }
    }

    internal fun imageLicenseFirstApiSearchUrls(): List<String> {
        // High-throughput, machine-readable license registries first; the Cleveland
        // endpoint remains available but comes last because it can be slow.
        return openverseApiSearchUrls() + wikimediaCommonsApiSearchUrls() +
            listOf(
                "https://api.artic.edu/api/v1/artworks/search?query%5Bterm%5D%5Bis_public_domain%5D=true&limit=100&fields=id,title,artist_title,image_id,is_public_domain",
                "https://openaccess-api.clevelandart.org/api/artworks/?cc0=1&has_image=1&limit=100&randomize=1&fields=id,title,share_license_status,creators,url,images"
            ) + metMuseumOpenAccessSearchUrls()
    }

    /** The Met's documented, keyless Open Access search API; each object is rechecked individually. */
    internal fun metMuseumOpenAccessSearchUrls(): List<String> {
        val topics = listOf("portrait", "landscape", "flowers", "textile")
        return topics.map { query ->
            "https://collectionapi.metmuseum.org/public/collection/v1.1/search?q=" +
                java.net.URLEncoder.encode(query, "UTF-8") +
                "&hasImages=true&limit=100&offset=0"
        }
    }

    internal fun isMetMuseumOpenAccessSearchUrl(rawUrl: String): Boolean {
        val uri = runCatching { URI(rawUrl) }.getOrNull() ?: return false
        return uri.scheme.equals("https", true) &&
            uri.host.equals("collectionapi.metmuseum.org", true) &&
            uri.path == "/public/collection/v1.1/search" &&
            uri.rawQuery.orEmpty().contains("hasImages=true")
    }

    internal fun isMetMuseumObjectApiUrl(rawUrl: String): Boolean {
        val uri = runCatching { URI(rawUrl) }.getOrNull() ?: return false
        return uri.scheme.equals("https", true) &&
            uri.host.equals("collectionapi.metmuseum.org", true) &&
            Regex("^/public/collection/v1/objects/[0-9]+$").matches(uri.path)
    }

    internal fun extractMetMuseumOpenAccessObjectIds(jsonText: String): List<Int> = try {
        val ids = JSONObject(jsonText).optJSONArray("objectIDs") ?: JSONArray()
        (0 until ids.length()).mapNotNull { index ->
            ids.optInt(index, 0).takeIf { it > 0 }
        }.distinct().take(MAX_MET_OBJECT_IDS_PER_SEARCH)
    } catch (_: Throwable) {
        emptyList()
    }

    internal const val MAX_MET_OBJECT_IDS_PER_SEARCH = 40

    /** Rotate official rights registries across runs instead of querying the same first page forever. */
    internal fun imageLicenseFirstApiSearchUrlsForCursor(cursor: Int): List<String> {
        val safeCursor = cursor.coerceAtLeast(0)
        val page = (safeCursor % IMAGE_RIGHTS_API_PAGE_CYCLE) + 1
        val offset = (safeCursor % IMAGE_RIGHTS_API_PAGE_CYCLE) * 100
        val openverse = openverseApiSearchUrls().map { "$it&page=$page" }
        val commons = wikimediaCommonsApiSearchUrls().map { "$it&gsroffset=$offset" }
        val artInstitute = listOf(
            "https://api.artic.edu/api/v1/artworks/search?query%5Bterm%5D%5Bis_public_domain%5D=true&limit=100&page=$page&fields=id,title,artist_title,image_id,is_public_domain"
        )
        val cleveland = listOf(
            "https://openaccess-api.clevelandart.org/api/artworks/?cc0=1&has_image=1&limit=100&skip=$offset&randomize=1&fields=id,title,share_license_status,creators,url,images"
        )
        val met = metMuseumOpenAccessSearchUrls().map { it.replace("&offset=0", "&offset=$offset") }
        return openverse + commons + artInstitute + cleveland + met
    }

    internal const val IMAGE_RIGHTS_API_PAGE_CYCLE = 20

    internal fun activeImageLicenseFirstApiSearchUrls(filesDir: File): List<String> {
        val file = File(File(filesDir, "zypher-sources"), "images-rights-api-active-urls-v1.json")
        val saved = runCatching { JSONArray(file.readText(StandardCharsets.UTF_8)) }.getOrNull()
        if (saved != null && saved.length() > 0) {
            return (0 until saved.length()).mapNotNull { index ->
                normalizePublicUrl(saved.optString(index))
            }
        }
        return imageLicenseFirstApiSearchUrls()
    }

    /** Only The Met records explicitly flagged Public Domain may yield an image candidate. */
    internal fun extractMetMuseumOpenAccessMedia(jsonText: String): PageMedia? {
        return try {
            val item = JSONObject(jsonText)
            val mediaUrl = item.optString("primaryImage").ifBlank { item.optString("primaryImageSmall") }
            val mediaUri = runCatching { URI(mediaUrl) }.getOrNull()
            val objectId = item.optInt("objectID", 0)
            if (!item.optBoolean("isPublicDomain", false) || objectId <= 0 ||
                !mediaUri?.scheme.equals("https", true) ||
                !mediaUri?.host.equals("images.metmuseum.org", true)) {
                null
            } else {
                val suppliedLanding = item.optString("objectURL")
                val landingUri = runCatching { URI(suppliedLanding) }.getOrNull()
                val landing = if (landingUri?.scheme.equals("https", true) &&
                    landingUri?.host.equals("www.metmuseum.org", true)) suppliedLanding
                    else "https://www.metmuseum.org/art/collection/search/$objectId"
                PageMedia(
                    pageUrl = landing,
                    title = item.optString("title").ifBlank { "The Met Open Access $objectId" },
                    creator = item.optString("artistDisplayName"),
                    license = "CC0 1.0",
                    licenseUrl = "https://creativecommons.org/publicdomain/zero/1.0/",
                    copyrighted = "False",
                    mediaUrl = mediaUrl,
                    mime = "image/jpeg"
                )
            }
        } catch (_: Throwable) {
            null
        }
    }

    internal fun isClevelandOpenAccessApiSearchUrl(rawUrl: String): Boolean {
        val uri = runCatching { URI(rawUrl) }.getOrNull() ?: return false
        return uri.scheme.equals("https", true) &&
            uri.host.equals("openaccess-api.clevelandart.org", true) &&
            uri.path == "/api/artworks/" &&
            uri.rawQuery.orEmpty().contains("cc0") &&
            uri.rawQuery.orEmpty().contains("has_image=1")
    }

    internal fun isArtInstituteApiSearchUrl(rawUrl: String): Boolean {
        val uri = runCatching { URI(rawUrl) }.getOrNull() ?: return false
        return uri.scheme.equals("https", true) &&
            uri.host.equals("api.artic.edu", true) &&
            uri.path == "/api/v1/artworks/search" &&
            uri.rawQuery.orEmpty().contains("is_public_domain")
    }

    /** Only records explicitly marked CC0 and carrying an image URL enter the catalog. */
    internal fun extractClevelandOpenAccessMedia(jsonText: String): List<PageMedia> {
        return try {
            val records = JSONObject(jsonText).optJSONArray("data") ?: JSONArray()
            val result = mutableListOf<PageMedia>()
            for (index in 0 until records.length()) {
                val item = records.optJSONObject(index) ?: continue
                if (!item.optString("share_license_status").equals("CC0", true)) continue
                val images = item.optJSONObject("images") ?: continue
                val image = images.optJSONObject("web") ?: images.optJSONObject("print") ?: continue
                val mediaUrl = image.optString("url").ifBlank { image.optString("uri") }
                val landing = item.optString("url")
                val mediaUri = runCatching { URI(mediaUrl) }.getOrNull()
                val landingUri = runCatching { URI(landing) }.getOrNull()
                if (!mediaUri?.scheme.equals("https", true) ||
                    !mediaUri?.host.equals("openaccess-cdn.clevelandart.org", true) ||
                    !landingUri?.scheme.equals("https", true) ||
                    landingUri?.host?.lowercase(Locale.ROOT) !in setOf("clevelandart.org", "www.clevelandart.org")) continue
                val creators = item.optJSONArray("creators")
                val creator = (0 until (creators?.length() ?: 0)).mapNotNull { i ->
                    creators?.optJSONObject(i)?.let { it.optString("name").ifBlank { it.optString("description") } }
                }.filter { it.isNotBlank() }.distinct().joinToString(", ")
                result += PageMedia(
                    pageUrl = landing,
                    title = item.optString("title").ifBlank { "Cleveland Museum artwork " + item.optString("id") },
                    creator = creator,
                    license = "CC0 1.0",
                    licenseUrl = "https://creativecommons.org/publicdomain/zero/1.0/",
                    copyrighted = "False",
                    mediaUrl = mediaUrl,
                    mime = "image/jpeg"
                )
            }
            result
        } catch (_: Throwable) {
            emptyList()
        }
    }

    /** Only records explicitly flagged Public Domain by the Art Institute are accepted. */
    internal fun extractArtInstitutePublicDomainMedia(jsonText: String): List<PageMedia> {
        return try {
            val root = JSONObject(jsonText)
            val config = root.optJSONObject("config") ?: JSONObject()
            // The documented API normally returns config.iiif_url. Keep a
            // verified official fallback for older search responses that omit config.
            val iiifBase = config.optString("iiif_url")
                .ifBlank { "https://www.artic.edu/iiif/2" }
            val baseUri = runCatching { URI(iiifBase) }.getOrNull()
            if (!baseUri?.scheme.equals("https", true) ||
                baseUri?.host?.lowercase(Locale.ROOT) !in setOf("www.artic.edu", "artic.edu") ||
                baseUri?.path.orEmpty().trimEnd('/') != "/iiif/2") return emptyList()
            val records = root.optJSONArray("data") ?: JSONArray()
            val result = mutableListOf<PageMedia>()
            for (index in 0 until records.length()) {
                val item = records.optJSONObject(index) ?: continue
                if (!item.optBoolean("is_public_domain", false)) continue
                val imageId = item.optString("image_id").trim()
                if (!imageId.matches(Regex("[A-Za-z0-9-]{8,80}"))) continue
                val id = item.optLong("id", 0L)
                if (id <= 0L) continue
                val mediaUrl = iiifBase.trimEnd('/') + "/" + imageId + "/full/1686,/0/default.jpg"
                val title = item.optString("title").ifBlank { "Art Institute artwork $id" }
                result += PageMedia(
                    pageUrl = "https://www.artic.edu/artworks/$id",
                    title = title,
                    creator = item.optString("artist_title"),
                    license = "Public Domain",
                    licenseUrl = "https://creativecommons.org/publicdomain/mark/1.0/",
                    copyrighted = "False",
                    mediaUrl = mediaUrl,
                    mime = "image/jpeg"
                )
            }
            result
        } catch (_: Throwable) {
            emptyList()
        }
    }

    /** Extract a public GitHub repository from a file URL without treating it as asset-level license proof. */
    internal fun githubRepositoryCoordinates(rawUrl: String): Pair<String, String>? {
        val uri = runCatching { URI(rawUrl) }.getOrNull() ?: return null
        val host = uri.host?.lowercase(Locale.ROOT).orEmpty()
        if (uri.scheme != "https" || host !in setOf("github.com", "raw.githubusercontent.com")) return null
        val parts = uri.path.trim('/').split('/').filter { it.isNotBlank() }
        if (parts.size < if (host == "github.com") 3 else 4) return null
        val owner = parts[0]
        val repository = parts[1].removeSuffix(".git")
        if (!owner.matches(Regex("[A-Za-z0-9](?:[A-Za-z0-9-]{0,38})")) ||
            !repository.matches(Regex("[A-Za-z0-9_.-]{1,100}"))) return null
        return owner to repository
    }

    internal fun githubRepositoryLicenseApiUrl(rawUrl: String): String? {
        val (owner, repository) = githubRepositoryCoordinates(rawUrl) ?: return null
        return "https://api.github.com/repos/$owner/$repository/license"
    }

    /** Parse GitHub's repository license endpoint; this is provenance only, never automatic image clearance. */
    internal fun extractGitHubRepositoryLicenseEvidence(
        rawUrl: String,
        jsonText: String
    ): GitHubRepositoryLicenseEvidence? {
        val (owner, repository) = githubRepositoryCoordinates(rawUrl) ?: return null
        return runCatching {
            val root = JSONObject(jsonText)
            val license = root.optJSONObject("license") ?: return null
            val htmlUrl = root.optString("html_url")
            val uri = URI(htmlUrl)
            if (!uri.scheme.equals("https", true) || !uri.host.equals("github.com", true)) return null
            val spdx = license.optString("spdx_id").trim()
            val name = license.optString("name").trim()
            val path = root.optString("path").trim()
            if (spdx.isBlank() || spdx == "NOASSERTION" || name.isBlank() || path.isBlank()) return null
            GitHubRepositoryLicenseEvidence(owner, repository, spdx, name, path, htmlUrl)
        }.getOrNull()
    }

    internal fun fetchGitHubRepositoryLicenseEvidence(
        rawUrl: String,
        shouldStop: () -> Boolean = { Thread.currentThread().isInterrupted }
    ): GitHubRepositoryLicenseEvidence? {
        val coordinates = githubRepositoryCoordinates(rawUrl) ?: return null
        val key = coordinates.first.lowercase(Locale.ROOT) + "/" + coordinates.second.lowercase(Locale.ROOT)
        githubRepositoryLicenseCache[key]?.let { return it }
        val now = System.currentTimeMillis()
        if ((githubRepositoryLicenseMisses[key] ?: 0L) > now) return null
        githubRepositoryLicenseMisses.remove(key)
        if (shouldStop()) return null
        val endpoint = "https://api.github.com/repos/${coordinates.first}/${coordinates.second}/license"
        val body = try {
            fetchText(endpoint, shouldStop = shouldStop)
        } catch (interrupted: InterruptedException) {
            Thread.currentThread().interrupt()
            return null
        } catch (_: Throwable) {
            githubRepositoryLicenseMisses[key] = now + 5L * 60L * 1000L
            return null
        } ?: run {
            githubRepositoryLicenseMisses[key] = now + 10L * 60L * 1000L
            return null
        }
        val evidence = extractGitHubRepositoryLicenseEvidence(rawUrl, body) ?: run {
            githubRepositoryLicenseMisses[key] = now + 10L * 60L * 1000L
            return null
        }
        githubRepositoryLicenseCache[key] = evidence
        return evidence
    }

    internal fun isImageRightsApiSearchUrl(rawUrl: String): Boolean =
        isOpenverseApiSearchUrl(rawUrl) || isWikimediaCommonsApiSearchUrl(rawUrl) ||
            isClevelandOpenAccessApiSearchUrl(rawUrl) || isArtInstituteApiSearchUrl(rawUrl) ||
            isMetMuseumOpenAccessSearchUrl(rawUrl) || isMetMuseumObjectApiUrl(rawUrl)

    internal fun resetImageRightsApiDiagnostics(filesDir: File) {
        val file = File(File(filesDir, "zypher-sources").apply { mkdirs() }, "images-rights-api-diagnostics-v1.json")
        writeAtomic(file, "{}")
    }

    /**
     * Re-queue official per-record rights APIs once at the beginning of each image run.
     * Respect active cooldowns, remove stale visited markers, and preserve the frontier
     * so later discovery batches continue where the current run leaves off.
     */
    internal fun prepareImageRightsApisForRun(filesDir: File) {
        val root = File(filesDir, "zypher-sources").apply { mkdirs() }
        val now = System.currentTimeMillis()
        val cooldownFile = File(root, "images-rate-limited-pages-v1.json")
        val cooldowns = runCatching { JSONObject(cooldownFile.readText(StandardCharsets.UTF_8)) }
            .getOrElse { JSONObject() }
        val cursorFile = File(root, "images-rights-api-cursor-v1.json")
        val cursorState = runCatching { JSONObject(cursorFile.readText(StandardCharsets.UTF_8)) }
            .getOrElse { JSONObject() }
        val cursor = cursorState.optInt("nextCursor", 0).coerceAtLeast(0)
        val activeUrls = imageLicenseFirstApiSearchUrlsForCursor(cursor)
        writeAtomic(File(root, "images-rights-api-active-urls-v1.json"),
            JSONArray().apply { activeUrls.forEach { put(it) } }.toString())
        cursorState.put("nextCursor", (cursor + 1) % IMAGE_RIGHTS_API_PAGE_CYCLE)
            .put("lastCursor", cursor)
            .put("lastPreparedAtEpochMs", now)
        writeAtomic(cursorFile, cursorState.toString(2))
        val retryable = activeUrls.filter { cooldowns.optLong(it, 0L) <= now }
        if (retryable.isEmpty()) return
        val frontierFile = File(root, "images-frontier.json")
        val frontier = linkedSetOf<String>()
        runCatching {
            val saved = JSONArray(frontierFile.readText(StandardCharsets.UTF_8))
            for (index in 0 until saved.length()) normalizePublicUrl(saved.optString(index))?.let { frontier += it }
        }
        retryable.forEach { frontier.add(it) }
        writeAtomic(frontierFile, JSONArray().apply { frontier.forEach { put(it) } }.toString())
        val visitedFile = File(root, "images-state-v2.json")
        val visited = linkedSetOf<String>()
        runCatching {
            val saved = JSONArray(visitedFile.readText(StandardCharsets.UTF_8))
            for (index in 0 until saved.length()) saved.optString(index).takeIf { it.isNotBlank() }?.let { visited += it }
        }
        visited.removeAll(retryable.toSet())
        writeAtomic(visitedFile, JSONArray().apply { visited.forEach { put(it) } }.toString())
    }

    internal fun imageRightsApiDiagnostics(filesDir: File): JSONObject {
        val file = File(File(filesDir, "zypher-sources"), "images-rights-api-diagnostics-v1.json")
        return runCatching { JSONObject(file.readText(StandardCharsets.UTF_8)) }.getOrElse { JSONObject() }
    }

    /** Cached catalog images may resume only with their own explicit per-asset training grant. */
    internal fun isCachedImageCandidateEligible(media: PageMedia): Boolean =
        isImageLicenseApprovedForTraining(
            imageLicenseDecision(media.license, media.licenseUrl, media.copyrighted, "")
        )

    /** Legacy pending candidates may resume only when their own asset metadata carries an explicit training grant. */
    internal fun isPendingImageCandidateEligible(
        license: String,
        licenseUrl: String,
        copyrighted: String,
        usageTerms: String
    ): Boolean = isImageLicenseApprovedForTraining(
        imageLicenseDecision(license, licenseUrl, copyrighted, usageTerms)
    )

    internal fun isOpenverseApiSearchUrl(rawUrl: String): Boolean {
        val uri = runCatching { URI(rawUrl) }.getOrNull() ?: return false
        return uri.scheme.equals("https", ignoreCase = true) &&
            uri.host.equals("api.openverse.org", ignoreCase = true) &&
            uri.path == "/v1/images/" &&
            uri.rawQuery.orEmpty().contains("license=") &&
            uri.rawQuery.orEmpty().contains("license_type=")
    }

    /**
     * Parse Openverse records without treating its search filter as legal proof.
     * The exact license code, version, license deed, creator and original landing
     * page are retained for the separate fail-closed training decision and report.
     */
    internal fun extractOpenverseApiMedia(jsonText: String): List<PageMedia> {
        return try {
            val root = JSONObject(jsonText)
            val records = root.optJSONArray("results") ?: JSONArray()
            val result = mutableListOf<PageMedia>()
            for (index in 0 until records.length()) {
                val item = records.optJSONObject(index) ?: continue
                val mediaUrl = item.optString("url")
                if (!mediaUrl.startsWith("https://", ignoreCase = true)) continue
                val id = item.optString("id")
                val landing = item.optString("foreign_landing_url")
                    .takeIf { it.startsWith("https://", ignoreCase = true) }
                    ?: "https://openverse.org/image/" + java.net.URLEncoder.encode(id, "UTF-8")
                val code = item.optString("license").trim().lowercase(Locale.ROOT)
                val version = item.optString("license_version").trim()
                val license = when (code) {
                    "by" -> "CC BY" + if (version.isNotBlank()) " $version" else ""
                    "cc0" -> "CC0" + if (version.isNotBlank()) " $version" else ""
                    "pdm" -> "Public Domain Mark" + if (version.isNotBlank()) " $version" else ""
                    "by-sa" -> "CC BY-SA" + if (version.isNotBlank()) " $version" else ""
                    "by-nc" -> "CC BY-NC" + if (version.isNotBlank()) " $version" else ""
                    "by-nc-sa" -> "CC BY-NC-SA" + if (version.isNotBlank()) " $version" else ""
                    "by-nd" -> "CC BY-ND" + if (version.isNotBlank()) " $version" else ""
                    "by-nc-nd" -> "CC BY-NC-ND" + if (version.isNotBlank()) " $version" else ""
                    else -> code
                }
                fun clean(value: String): String = decodeHtml(value)
                    .replace(Regex("<[^>]+>"), " ")
                    .replace(Regex("\\s+"), " ").trim()
                result += PageMedia(
                    pageUrl = landing,
                    title = clean(item.optString("title")).ifBlank { "Openverse image $id" },
                    creator = clean(item.optString("creator")).ifBlank { clean(item.optString("attribution")) },
                    license = license,
                    licenseUrl = item.optString("license_url").trim(),
                    copyrighted = "",
                    mediaUrl = mediaUrl,
                    mime = item.optString("filetype").ifBlank { "image/unknown" }
                )
            }
            result
        } catch (_: Throwable) {
            emptyList()
        }
    }

    internal fun imageSearchSeedQueries(): List<String> = listOf(
        // License-first discovery: the search result should expose a usable rights record,
        // not merely mention "open access" somewhere in an unrelated article.
        "site:commons.wikimedia.org/wiki/File/ \"CC0\" illustration image",
        "site:commons.wikimedia.org/wiki/File/ \"CC BY 4.0\" photograph",
        "site:commons.wikimedia.org/wiki/File/ \"CC BY 3.0\" artwork",
        "site:commons.wikimedia.org/wiki/File/ \"Public domain\" high resolution image",
        "site:commons.wikimedia.org/wiki/File/ \"CC0 1.0 Universal\" portrait",
        "site:commons.wikimedia.org/wiki/File/ \"Creative Commons Attribution\" anime illustration",
        "site:commons.wikimedia.org/wiki/File/ \"Creative Commons Attribution\" architecture",
        "site:commons.wikimedia.org/wiki/File/ \"Creative Commons Attribution\" texture",
        "site:commons.wikimedia.org/wiki/File/ \"Creative Commons Attribution\" landscape",
        "site:commons.wikimedia.org/wiki/File/ \"CC0\" character design",
        "site:commons.wikimedia.org/wiki/File/ \"CC0\" manga illustration",
        "site:commons.wikimedia.org/wiki/File/ \"CC0\" material texture",
        "site:commons.wikimedia.org/wiki/File/ \"CC BY 4.0\" lighting photography",
        "site:commons.wikimedia.org/wiki/File/ \"CC BY 4.0\" 3D render",
        "site:commons.wikimedia.org/wiki/File/ \"CC BY 4.0\" botanical illustration",
        "site:commons.wikimedia.org/wiki/File/ \"CC BY 4.0\" anatomy drawing",
        "site:commons.wikimedia.org/wiki/File/ \"CC BY 4.0\" visual art",
        "site:commons.wikimedia.org/wiki/File/ \"CC0\" abstract art",
        "site:commons.wikimedia.org/wiki/File/ \"CC0\" historical painting",
        "site:commons.wikimedia.org/wiki/File/ \"CC0\" facial expression reference",
        "site:metmuseum.org/art/collection/search public domain open access image",
        "site:artic.edu/artworks \"Public Domain\" image artwork",
        "site:si.edu/object \"CC0\" image open access",
        "site:rijksmuseum.nl/en/collection \"Public Domain\" image",
        "site:clevelandart.org/art \"CC0\" open access image",
        "site:nga.gov/collection/art-object \"open access\" image",
        "site:collections.lacma.org \"Public Domain\" image",
        "site:openverse.org image search CC0 public domain",
        "Openverse CC BY 4.0 image search illustration",
        "Openverse CC0 anime background illustration",
        "Creative Commons CC BY 4.0 image dataset with image source license metadata",
        "CC0 public domain image collection downloadable original image metadata",
        // Broader visual coverage remains active after the high-yield rights-first probes.
        "open access text to image diffusion model generated artwork examples",
        "open licensed text image paired prompt dataset generation prompt image records",
        "CC0 image prompt pairs text-to-image training dataset samples",
        "public domain diffusion prompt image pair benchmark dataset",
        "open access text image pair corpus image generation prompts metadata",
        "Creative Commons prompt image aligned dataset text to image examples",
        "Hugging Face image prompt dataset openly licensed image caption prompt pairs",
        "CC0 anime inspired original character design illustration collection",
        "public domain portrait photography facial expressions reference images",
        "open license digital painting concept art environment collection",
        "public domain architecture buildings perspective photography collection",
        "CC BY lighting shadow color theory photography examples",
        "CC0 material texture surface samples fabric metal wood stone",
        "open access manga illustration sequential composition examples",
        "public domain landscape nature environment high resolution photographs",
        "open license 3D rendered objects materials lighting examples",
        "CC0 character turnaround model sheet pose anatomy illustration",
        "open access image super resolution restoration before after examples",
        "Creative Commons fantasy creature creature design concept art",
        "public domain still life object photography composition examples",
        "CC BY color palette gradients atmosphere visual design images",
        "open license urban architecture interior design reference photography",
        "CC0 hand gesture body pose drawing reference collection",
        "open access generative adversarial network image synthesis examples",
        "public domain botanical illustration flowers plants scientific images",
        "open license landscape matte painting environment concept art",
        "CC0 face portrait expression sheet illustration reference",
        "open access image segmentation object recognition visual datasets",
        "Creative Commons anime manga background scenery illustration",
        "public domain macro photography natural textures surfaces details",
        "open license cinematic composition camera angle framing examples",
        "CC0 stylized 3D character design model renders",
        "open access diffusion model latent image generation visual examples",
        "public domain historical paintings art movements high resolution",
        "open license typography graphic design poster composition examples",
        "CC BY architectural materials facade concrete glass wood textures",
        "CC0 animal anatomy wildlife pose reference photography",
        "open access image-to-image translation style transfer examples",
        "public domain skies clouds weather atmospheric lighting photography",
        "open license product photography reflective transparent materials",
        "CC0 fantasy architecture cityscape environment illustration",
        "open access image generation evaluation prompt image benchmark examples",
        "Creative Commons illustration line art shading perspective drawing",
        "public domain maps diagrams scientific visualization image examples",
        "open license textile clothing folds fabric texture reference images",
        "CC0 abstract art geometry color composition visual examples",
        // Additional independent image indexes and large open institutional collections.
        "site:loc.gov/pictures public domain photograph high resolution",
        "site:images.nasa.gov image NASA public domain photography",
        "site:nga.gov/collection/art-object open access public domain artwork image",
        "site:si.edu/object CC0 open access high resolution image",
        "site:rijksmuseum.nl/en/collection public domain image download",
        "site:commons.wikimedia.org/wiki/File/ CC0 anime background illustration",
        "site:commons.wikimedia.org/wiki/File/ CC BY 4.0 character pose reference",
        "site:openverse.org image CC0 character illustration original",
        "public domain scientific illustration high resolution image collection",
        "open access historical photograph collection original image download",
        "CC0 environment concept art landscape illustration image",
        "CC BY 4.0 architectural photography texture reference original image"
    )

    @Synchronized
    fun discoverBootstrapUrls(filesDir: File, maxUrls: Int = 100, searchProfile: String = "research",
        shouldStop: () -> Boolean = { Thread.currentThread().isInterrupted }): BootstrapResult {
        require(searchProfile in setOf("research", "images", "videos"))
        val target = maxUrls.coerceAtLeast(1)
        val root = File(filesDir, "zypher-sources").apply { mkdirs() }
        val stateFile = File(root, "public-web-bootstrap-$searchProfile-state.json")
        val state = runCatching { JSONObject(stateFile.readText(StandardCharsets.UTF_8)) }.getOrElse { JSONObject() }
        if (searchProfile == "images" && state.optInt("imageDiscoveryProfileVersion", 0) < 9) {
            // Reset stale search-only candidates once and place institution APIs with
            // item-level Public Domain/CC0 evidence at the front of the image frontier.
            // Preserve prior search history and provenance, but clear stale pending URLs.
            state.put("imageDiscoveryProfileVersion", 9)
                .put("cachedUrls", JSONArray()).put("cachedOffset", 0)
                .put("pendingQueries", JSONArray()).put("seenQueries", JSONArray())
                .put("queryCursor", 0L).put("generatedQueryOrdinal", 0L)
                .put("providerCooldowns", JSONObject())
                .put("lastQuery", "").put("lastEngine", "")
            listOf("images-frontier.json", "images-state-v2.json").forEach { name ->
                writeAtomic(File(root, name), "[]")
            }
            writeAtomic(File(root, "images-bootstrap-refresh-state-v1.json"), "{}")
        }
        val cached = state.optJSONArray("cachedUrls") ?: JSONArray()
        val offset = state.optInt("cachedOffset", 0).coerceAtLeast(0)
        val urls = linkedSetOf<String>()
        // Institution APIs with item-level CC0/Public Domain evidence must lead the
        // batch. Stale cached search URLs are capped so they cannot fill the batch
        // and prevent fresh independent providers from running.
        if (searchProfile == "images") activeImageLicenseFirstApiSearchUrls(filesDir).forEach { urls += it }
        val cachedLimit = if (searchProfile == "images") imageBootstrapCachedUrlLimit(target)
            else target
        (offset until minOf(cached.length(), offset + cachedLimit))
            .mapNotNullTo(urls) { normalizePublicUrl(cached.optString(it)) }
        val providers = loadSearchProviders(state)
        discoverDirectorySearchProviders(state, providers, shouldStop)
        val history = state.optJSONArray("searchHistory") ?: JSONArray()
        val seen = linkedSetOf<String>()
        state.optJSONArray("seenQueries")?.let { a -> for (i in 0 until a.length()) a.optString(i).takeIf { it.isNotBlank() }?.let { seen += it } }
        val pending = ArrayDeque<String>()
        state.optJSONArray("pendingQueries")?.let { a -> for (i in 0 until a.length()) a.optString(i).takeIf { it.isNotBlank() }?.let { pending.addLast(it) } }
        val seeds = when (searchProfile) {
            "images" -> imageSearchSeedQueries()
            "videos" -> listOf("AI generated animation video", "text to video generative AI", "AI animated short films", "image to video motion")
            else -> listOf("artificial intelligence research methods", "generative AI model architecture", "machine learning research datasets",
                "deep learning algorithms", "neural network training optimization", "transformer attention research",
                "diffusion models image generation", "text to image generative models", "text to video generative models",
                "multimodal foundation models", "on-device machine learning optimization", "computer vision research datasets")
        }
        val learned = linkedSetOf<String>()
        if (searchProfile == "research") {
            val planFile = File(File(filesDir, "zypher-research"), "research-plan.json")
            runCatching {
                val plan = JSONObject(planFile.readText(StandardCharsets.UTF_8))
                val plannedQueries = plan.optJSONArray("nextQueries") ?: JSONArray()
                for (index in 0 until plannedQueries.length()) {
                    plannedQueries.optString(index).takeIf { it.isNotBlank() }?.let { learned += it }
                }
            }
        }
        (if (usesLearnedCatalogQueries(searchProfile)) {
            listOf(File(root, "$searchProfile-catalog-v2.json"), File(File(filesDir, "zypher-research"), "research-catalog.json"))
        } else emptyList()).forEach { file ->
            if (!file.isFile) return@forEach
            runCatching {
                val a = if (file.name == "research-catalog.json") JSONObject(file.readText()).optJSONArray("candidates") ?: JSONArray() else JSONArray(file.readText())
                for (i in 0 until a.length()) {
                    val item = a.optJSONObject(i) ?: continue
                    val title = item.optString("title").trim()
                    val summary = item.optString("summary").trim()
                    val creator = item.optString("creator").trim()
                    val category = item.optString("category").trim()
                    val tags = item.optJSONArray("tags")?.let { values ->
                        (0 until values.length()).mapNotNull { values.optString(it).takeIf(String::isNotBlank) }
                    }.orEmpty()
                    val context = listOf(title, summary, creator, category).plus(tags).joinToString(" ")
                    if (title.length >= 12) learned += title.take(180)
                    val stopWords = setOf("this","that","with","from","their","using","about","and","the","for","der","die","das","und","mit","von","into","over","under","have","has","are","was","were","been","will","can","not","you","your")
                    val words = Regex("[\\p{L}][\\p{L}0-9-]{3,}").findAll(context.lowercase(Locale.ROOT))
                        .map { it.value }.filter { it !in stopWords }.toList()
                    if (words.size >= 2) learned += words.distinct().joinToString(" ")
                    // Keep meaningful adjacent phrases as separate topics instead of
                    // collapsing every document into one unordered bag of words.
                    for (windowSize in 2..4) {
                        for (start in 0..(words.size - windowSize)) {
                            val phrase = words.subList(start, start + windowSize).joinToString(" ")
                            if (phrase.length >= 8) learned += phrase
                        }
                    }
                }
            }
        }
        fun enqueue(raw: String) {
            val q = raw.replace(Regex("\\s+"), " ").trim().take(220)
            if (q.length >= 8 && q !in seen && q !in pending) pending.addLast(q)
        }
        seeds.forEach(::enqueue)
        learned.forEach { enqueue(it); enqueue("$it open access"); enqueue("$it dataset implementation") }
        val modifiers = listOf("examples","dataset","technical report","source code","benchmark","tutorial","implementation","open access","case study","recent methods","method comparison","public collection")
        var ordinal = state.optLong("generatedQueryOrdinal", 0L).coerceAtLeast(0L)
        val cooldowns = state.optJSONObject("providerCooldowns") ?: JSONObject()
        val emptyStreaks = state.optJSONObject("providerEmptyStreaks") ?: JSONObject()
        var cursor = state.optLong("queryCursor", 0L).coerceAtLeast(0L)
        var lastQuery = state.optString("lastQuery", "")
        var lastProvider = state.optString("lastEngine", "")
        var failure = ""
        fun save() {
            state.put("queryCursor", cursor).put("generatedQueryOrdinal", ordinal)
                .put("lastQuery", lastQuery).put("lastEngine", lastProvider).put("lastError", failure)
                .put("pendingQueries", JSONArray().apply { pending.forEach { put(it) } })
                .put("seenQueries", JSONArray().apply { seen.forEach { put(it) } })
                .put("searchHistory", history).put("providerCooldowns", cooldowns)
                .put("providerEmptyStreaks", emptyStreaks)
                .put("updatedAtEpochMs", System.currentTimeMillis())
            persistSearchProviders(state, providers)
            writeAtomic(stateFile, state.toString(2))
        }
        // maxUrls is only the result batch size for this call, never a run-wide query quota.
        // Persisted pendingQueries/cursors resume the next batch until the user deadline or stop.
        while (!shouldStop() && urls.size < target) {
            if (pending.isEmpty()) {
                val topics = learned.toList().ifEmpty { seeds }
                val topic = topics[(ordinal % topics.size).toInt()]
                val modifier = modifiers[(ordinal % modifiers.size).toInt()]
                val generation = ordinal / modifiers.size
                val suffix = if (generation == 0L) "" else " new approach $generation"
                ordinal++
                enqueue("$topic $modifier$suffix")
            }
            if (pending.isEmpty()) break
            val now = System.currentTimeMillis()
            val eligible = providers.filter { cooldowns.optLong(it.id, 0L) <= now }
            if (eligible.isEmpty()) {
                val retryAt = providers.minOfOrNull { cooldowns.optLong(it.id, now) } ?: now + 1_000L
                val pause = (retryAt - now).coerceIn(250L, 5_000L)
                try {
                    Thread.sleep(pause)
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                    break
                }
                continue
            }

            val query = pending.removeFirst()
            if (!seen.add(query)) { save(); continue }

            // Query several independent indexes at once. The rotating window means
            // every eligible provider gets a turn, including directory-discovered
            // SearXNG instances, without opening an unbounded number of sockets.
            val batchIds = selectParallelSearchProviderIds(
                eligible.map { it.id }, cursor, MAX_PARALLEL_SEARCH_PROVIDERS
            )
            val batch = batchIds.mapNotNull { id -> eligible.firstOrNull { it.id == id } }
            lastQuery = query
            lastProvider = batch.joinToString(",") { it.id }
            val tasks = batch.map { provider ->
                Callable {
                    var searchUrl = ""
                    try {
                        searchUrl = expandSearchTemplate(provider.template, query)
                        val html = fetchText(searchUrl, shouldStop = { shouldStop() || Thread.currentThread().isInterrupted })
                            ?: throw IOException("Suchanbieter lieferte keine HTML-Ergebnisse.")
                        SearchAttempt(provider, searchUrl, html,
                            extractSearchResultUrls(html, searchUrl), "")
                    } catch (error: Throwable) {
                        if (error is InterruptedException) Thread.currentThread().interrupt()
                        SearchAttempt(provider, searchUrl, "", emptyList(),
                            error.message ?: error.javaClass.simpleName)
                    }
                }
            }

            val futures = try {
                searchExecutor.invokeAll(tasks, SEARCH_PROVIDER_BATCH_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                seen.remove(query)
                pending.addFirst(query)
                save()
                break
            }

            var batchResultCount = 0
            var batchSuccessCount = 0
            for (index in futures.indices) {
                val provider = batch[index]
                val future = futures[index]
                if (shouldStop()) break
                if (future.isCancelled) {
                    emptyStreaks.remove(provider.id)
                    val error = "Suchanfrage nach " + (SEARCH_PROVIDER_BATCH_TIMEOUT_MS / 1000) + "s abgebrochen."
                    failure = provider.id + ": " + error
                    history.put(JSONObject().put("query", query).put("provider", provider.id)
                        .put("resultCount", 0).put("timestampEpochMs", now)
                        .put("status", "timeout").put("error", failure))
                    cooldowns.put(provider.id, System.currentTimeMillis() + 60_000L)
                    continue
                }
                val attempt = runCatching { future.get() }.getOrElse {
                    SearchAttempt(provider, "", "", emptyList(), it.message ?: "Suchanbieter fehlgeschlagen.")
                }
                if (attempt.error.isNotBlank()) {
                    emptyStreaks.remove(provider.id)
                    failure = (provider.id + ": " + attempt.error).take(220)
                    history.put(JSONObject().put("query", query).put("provider", provider.id)
                        .put("resultCount", 0).put("timestampEpochMs", now)
                        .put("status", "error").put("error", failure))
                    searchProviderCooldownMs(failure)?.let {
                        cooldowns.put(provider.id, System.currentTimeMillis() + it)
                    }
                    continue
                }
                discoverOpenSearchProviders(attempt.html, attempt.searchUrl, providers, shouldStop)
                batchSuccessCount++
                attempt.urls.forEach { urls += it }
                batchResultCount += attempt.urls.size
                if (attempt.urls.isEmpty()) {
                    // Preserve empty-but-reachable provider responses as durable diagnostics.
                    // A successful HTTP response with no extractable links is not a useful
                    // search result and must remain visible after the batch is saved.
                    val emptyResultError = "${provider.id}: Suchanbieter lieferte 0 extrahierbare Ergebnislinks."
                    failure = emptyResultError
                    history.put(JSONObject().put("query", query).put("provider", provider.id)
                        .put("resultCount", 0).put("timestampEpochMs", now)
                        .put("status", "empty").put("error", emptyResultError))
                    val emptyStreak = emptyStreaks.optInt(provider.id, 0) + 1
                    emptyStreaks.put(provider.id, emptyStreak)
                    searchProviderEmptyCooldownMs(emptyStreak)?.let { cooldownMs ->
                        cooldowns.put(provider.id, System.currentTimeMillis() + cooldownMs)
                    }
                } else {
                    emptyStreaks.remove(provider.id)
                    history.put(JSONObject().put("query", query).put("provider", provider.id)
                        .put("resultCount", attempt.urls.size).put("timestampEpochMs", now)
                        .put("status", "success"))
                }
            }
            if (shouldStop()) {
                // A user stop or run deadline must not consume a query whose provider
                // batch was only partially processed. Keep it at the front for next run.
                seen.remove(query)
                pending.addFirst(query)
                save()
                break
            }
            cursor += batch.size
            if (batchResultCount == 0 && batchSuccessCount == 0) {
                failure = failure.ifBlank { "Alle Suchanbieter dieses parallelen Suchlaufs sind fehlgeschlagen." }
            } else if (batchResultCount == 0) {
                failure = failure.ifBlank { "Alle erreichbaren Suchanbieter lieferten 0 extrahierbare Ergebnislinks." }
            } else {
                failure = ""
            }
            save()
        }
        if (urls.isEmpty()) {
            save()
            state.put("lastError", if (shouldStop()) "Suche durch Laufzeitende oder Nutzerabbruch beendet." else failure)
            writeAtomic(stateFile, state.toString(2))
            return BootstrapResult(emptyList(), lastProvider, cursor.coerceAtMost(Int.MAX_VALUE.toLong()).toInt(),
                failure.ifBlank { "Keine öffentlichen Suchergebnisse verfügbar." }, lastQuery, 0)
        }
        val all = urls.distinct()
        val take = all.take(target)
        state.put("lastQuery", lastQuery).put("lastEngine", lastProvider)
            .put("cachedUrls", JSONArray().apply { all.forEach { put(it) } }).put("cachedOffset", take.size)
            .put("lastResultCount", all.size).put("lastError", "")
        save()
        return BootstrapResult(take, lastProvider, cursor.coerceAtMost(Int.MAX_VALUE.toLong()).toInt(), "", lastQuery, all.size)
    }

    private fun extractSearchResultUrls(html: String, searchUrl: String): List<String> {
        val found = linkedSetOf<String>()
        val searchHost = runCatching { URI(searchUrl).host.lowercase(Locale.ROOT) }.getOrDefault("")
        val pattern = Regex("""(?is)<a\b[^>]*href\s*=\s*(?:"([^"]+)"|'([^']+)'|([^\s>]+))[^>]*>""")
        for (match in pattern.findAll(html)) {
            var raw = match.groupValues.drop(1).firstOrNull { it.isNotBlank() }.orEmpty()
            if (raw.isBlank()) continue
            raw = decodeHtml(raw)
            val absolute = runCatching { URI(searchUrl).resolve(raw).toString() }.getOrNull() ?: continue
            val unwrapped = unwrapSearchRedirect(absolute, searchHost)
            val normalized = normalizePublicUrl(unwrapped) ?: continue
            val host = runCatching { URI(normalized).host.lowercase(Locale.ROOT) }.getOrDefault("")
            if (host == searchHost || host == "localhost" || host.endsWith(".localhost")) continue
            found += normalized
        }
        return found.toList()
    }

    /**
     * Provider-neutral redirect handling for common OpenSearch result wrappers.
     * No provider ID or vendor-specific extractor is required: inspect standard
     * redirect parameter names and unwrap only links hosted by the search provider.
     */
    internal fun unwrapSearchRedirect(raw: String, providerHost: String): String {
        return runCatching {
            val uri = URI(raw)
            val host = uri.host?.lowercase(Locale.ROOT).orEmpty()
            val provider = providerHost.lowercase(Locale.ROOT)
            val sameProvider = host == provider || provider.endsWith(".$host") || host.endsWith(".$provider")
            if (!sameProvider) return@runCatching raw
            val params = uri.rawQuery.orEmpty().split("&").mapNotNull { part ->
                val key = part.substringBefore("=").lowercase(Locale.ROOT)
                val value = part.substringAfter("=", "")
                if (key.isBlank() || value.isBlank()) null else key to value
            }.toMap()
            val keys = listOf(
                "uddg", "url", "target", "dest", "destination", "redirect", "redirect_url",
                "mediaurl", "imgurl", "murl", "imageurl", "imgrefurl", "r", "u", "q"
            )
            for (key in keys) {
                val encoded = params[key] ?: continue
                val decoded = runCatching { java.net.URLDecoder.decode(encoded, "UTF-8") }.getOrDefault(encoded)
                if (decoded.startsWith("http://", true) || decoded.startsWith("https://", true)) return@runCatching decoded
                if (key == "u" && decoded.startsWith("a1") && decoded.length > 2) {
                    val payload = decoded.substring(2)
                    val value = runCatching {
                        String(java.util.Base64.getUrlDecoder().decode(payload), StandardCharsets.UTF_8)
                    }.getOrNull()
                    if (!value.isNullOrBlank() && (value.startsWith("http://", true) || value.startsWith("https://", true))) {
                        return@runCatching value
                    }
                }
            }
            raw
        }.getOrDefault(raw)
    }

    fun cancelActiveRequests() {
        activeConnections.toList().forEach { runCatching { it.disconnect() } }
        activeConnections.clear()
        activeConnectionsByThread.clear()
        connectionOwners.clear()
    }

    fun disconnectPublicConnection(connection: HttpURLConnection) {
        untrackActiveConnection(connection)
        runCatching { connection.disconnect() }
    }

    fun isPublicHttpsUrl(raw: String): Boolean {
        val normalized = normalizePublicUrl(raw) ?: return false
        return runCatching { requirePublicHost(URI(normalized).host); true }.getOrDefault(false)
    }

    fun openPublicConnection(
        rawUrl: String,
        connectTimeoutMs: Int,
        readTimeoutMs: Int,
        onConnection: (HttpURLConnection?) -> Unit = {},
        shouldStop: () -> Boolean = { false },
        requestMethod: String = "GET",
        requestHeaders: Map<String, String> = emptyMap()
    ): HttpURLConnection {
        var current = normalizePublicUrl(rawUrl)
            ?: throw IllegalArgumentException("Nur öffentliche HTTPS-Medienadressen ohne Zugangsdaten sind erlaubt.")
        require(requestMethod in setOf("GET", "HEAD")) { "Nicht unterstützte HTTP-Methode." }
        var redirects = 0
        var retries = 0
        while (true) {
            if (shouldStop()) throw InterruptedException("Öffentlicher Medienabruf wurde gestoppt.")
            if (!isAllowedByRobots(current, shouldStop)) {
                throw IllegalStateException("robots.txt verbietet den Abruf dieser URL: " + current.take(180))
            }
            val uri = URI(current)
            val connection = newPinnedConnection(current, connectTimeoutMs, readTimeoutMs).apply {
                instanceFollowRedirects = false
                this.requestMethod = requestMethod
                setRequestProperty("User-Agent", CONTACT_AGENT)
                setRequestProperty("Accept", "image/*,video/*,text/html,application/xhtml+xml,*/*;q=0.5")
                setRequestProperty("Accept-Encoding", "identity")
                requestHeaders.forEach { (name, value) ->
                    val isArtInstituteIdentity = name.equals("AIC-User-Agent", ignoreCase = true)
                    if (!isArtInstituteIdentity ||
                        uri.host.equals("www.artic.edu", ignoreCase = true) ||
                        uri.host.equals("artic.edu", ignoreCase = true) ||
                        uri.host.equals("api.artic.edu", ignoreCase = true)) {
                        setRequestProperty(name, value)
                    }
                }
            }
            trackActiveConnection(connection)
            onConnection(connection)
            val code = try { connection.responseCode } catch (error: Throwable) {
                untrackActiveConnection(connection)
                onConnection(null)
                connection.disconnect()
                throw error
            }
            if (code in setOf(301, 302, 303, 307, 308)) {
                val location = connection.getHeaderField("Location")
                untrackActiveConnection(connection)
                onConnection(null)
                connection.disconnect()
                if (location.isNullOrBlank()) throw IllegalStateException("Weiterleitung ohne Location-Header.")
                if (redirects++ >= 5) throw IllegalStateException("Zu viele Weiterleitungen beim Medienabruf.")
                current = normalizePublicUrl(uri.resolve(location).toString())
                    ?: throw IllegalStateException("Unsichere oder nicht öffentliche Weiterleitungsadresse wurde blockiert.")
                continue
            }
            if (code in setOf(429, 503) && retries < 3) {
                val retryAfterMs = retryAfterDelayMs(connection.getHeaderField("Retry-After"))
                val waitMs = (retryAfterMs ?: ((2L shl retries) * 1_000L)).coerceIn(2_000L, 300_000L)
                untrackActiveConnection(connection)
                onConnection(null)
                connection.disconnect()
                retries++
                try {
                    val retryDeadlineNanos = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(waitMs)
                    while (System.nanoTime() < retryDeadlineNanos) {
                        if (shouldStop()) throw InterruptedException("Öffentlicher Medienabruf wurde gestoppt.")
                        val remainingMs = TimeUnit.NANOSECONDS.toMillis(retryDeadlineNanos - System.nanoTime()).coerceAtLeast(1L)
                        Thread.sleep(minOf(1_000L, remainingMs))
                    }
                } catch (interrupted: InterruptedException) {
                    Thread.currentThread().interrupt()
                    throw interrupted
                }
                continue
            }
            return connection
        }
    }

    internal fun retryAfterDelayMs(header: String?, nowMs: Long = System.currentTimeMillis()): Long? {
        val value = header?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        value.toLongOrNull()?.let { seconds ->
            if (seconds < 0L) return null
            return if (seconds > Long.MAX_VALUE / 1_000L) Long.MAX_VALUE else seconds * 1_000L
        }
        val formatter = SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss zzz", Locale.US).apply {
            isLenient = false
            timeZone = TimeZone.getTimeZone("GMT")
        }
        val retryAt = runCatching { formatter.parse(value)?.time }.getOrNull() ?: return null
        return (retryAt - nowMs).coerceAtLeast(0L)
    }

    private fun isRateLimited(error: Throwable): Boolean {
        val message = error.message.orEmpty()
        return message.contains("HTTP 429", true) || message.contains("HTTP 503", true)
    }

    private fun newPinnedConnection(rawUrl: String, connectTimeoutMs: Int, readTimeoutMs: Int): HttpURLConnection {
        val uri = URI(normalizePublicUrl(rawUrl) ?: throw IllegalArgumentException("Ungültige öffentliche HTTPS-URL."))
        val addresses = resolvePublicAddresses(uri.host)
        return PinnedHttpURLConnection(URL(uri.toASCIIString()), addresses, connectTimeoutMs, readTimeoutMs)
    }

    // Test seam: permits a local HTTPS fixture while exercising the same production
    // OkHttp adapter and DNS pinning path. Never called by application code.
    internal fun newPinnedConnectionForTest(
        rawUrl: String,
        pinnedAddresses: List<InetAddress>,
        sslSocketFactory: SSLSocketFactory,
        trustManager: X509TrustManager
    ): HttpURLConnection {
        val uri = URI(normalizePublicUrl(rawUrl) ?: throw IllegalArgumentException("Ungültige Test-URL."))
        return PinnedHttpURLConnection(URL(uri.toASCIIString()), pinnedAddresses, 5_000, 5_000,
            sslSocketFactory, trustManager)
    }

    /**
     * OkHttp's Dns hook binds the actual TCP connection to the exact address list
     * that passed the public-address policy. TLS still sees the original hostname,
     * so SNI and certificate hostname verification remain enabled.
     */
    private class PinnedHttpURLConnection(
        url: URL,
        private val pinnedAddresses: List<InetAddress>,
        private val connectTimeoutMs: Int,
        private val readTimeoutMs: Int,
        private val testSslSocketFactory: SSLSocketFactory? = null,
        private val testTrustManager: X509TrustManager? = null
    ) : HttpURLConnection(url) {
        private val requestHeaders = linkedMapOf<String, String>()
        private var call: okhttp3.Call? = null
        private var response: Response? = null

        override fun connect() {
            if (connected) return
            val dns = object : okhttp3.Dns {
                override fun lookup(hostname: String): List<InetAddress> {
                    return if (hostname.equals(url.host, ignoreCase = true)) pinnedAddresses
                    else PublicWebMediaCatalog.resolvePublicAddresses(hostname)
                }
            }
            val client = OkHttpClient.Builder()
                .dns(dns)
                .proxy(Proxy.NO_PROXY)
                .followRedirects(false)
                .followSslRedirects(false)
                .connectTimeout(connectTimeoutMs.toLong(), TimeUnit.MILLISECONDS)
                .readTimeout(readTimeoutMs.toLong(), TimeUnit.MILLISECONDS)
                .apply {
                    if (testSslSocketFactory != null && testTrustManager != null) {
                        sslSocketFactory(testSslSocketFactory, testTrustManager)
                    }
                }
                .build()
            val builder = Request.Builder().url(url)
            requestHeaders.forEach { (name, value) -> builder.header(name, value) }
            val request = builder.method(requestMethod, null).build()
            val pending = client.newCall(request)
            call = pending
            response = pending.execute()
            connected = true
        }

        override fun getResponseCode(): Int {
            connect()
            return response!!.code
        }

        override fun getInputStream(): java.io.InputStream {
            connect()
            val result = response!!
            if (result.code !in 200..299) throw IOException("HTTP ${result.code}")
            return result.body?.byteStream() ?: java.io.ByteArrayInputStream(ByteArray(0))
        }

        override fun getErrorStream(): java.io.InputStream? {
            connect()
            val result = response!!
            return if (result.code >= 400) result.body?.byteStream() else null
        }

        override fun getHeaderField(name: String?): String? {
            if (name == null) return null
            connect()
            return response!!.header(name)
        }

        override fun getHeaderFields(): Map<String, List<String>> {
            connect()
            return response!!.headers.toMultimap()
        }

        override fun getContentType(): String? {
            connect()
            return response!!.body?.contentType()?.toString() ?: response!!.header("Content-Type")
        }

        override fun getContentLengthLong(): Long {
            connect()
            val headerLength = response!!.header("Content-Length")?.toLongOrNull()
            if (headerLength != null && headerLength >= 0L) return headerLength
            return response!!.body?.contentLength() ?: -1L
        }

        override fun setRequestMethod(method: String) {
            require(method == "GET" || method == "HEAD") { "Nicht unterstützte HTTP-Methode." }
            super.setRequestMethod(method)
        }

        override fun setRequestProperty(key: String, value: String) {
            check(!connected) { "Verbindung wurde bereits aufgebaut." }
            requestHeaders[key] = value
        }

        override fun addRequestProperty(key: String, value: String) {
            setRequestProperty(key, value)
        }

        override fun getRequestProperty(key: String?): String? = key?.let { requestHeaders[it] }

        override fun getRequestProperties(): Map<String, List<String>> =
            requestHeaders.mapValues { listOf(it.value) }

        override fun disconnect() {
            call?.cancel()
            response?.close()
            response = null
            connected = false
        }

        override fun usingProxy(): Boolean = false
    }

    private fun resolvePublicAddresses(host: String?): List<InetAddress> {
        require(!host.isNullOrBlank()) { "Öffentliche URL ohne Host." }
        val addresses = InetAddress.getAllByName(host).distinctBy { it.hostAddress }
        require(addresses.isNotEmpty() && addresses.all(::isGloballyRoutable)) {
            "Private, reservierte oder lokale Netzwerkziele sind blockiert."
        }
        return addresses
    }

    internal fun isGloballyRoutable(address: InetAddress): Boolean {
        if (address.isAnyLocalAddress || address.isLoopbackAddress || address.isLinkLocalAddress ||
            address.isSiteLocalAddress || address.isMulticastAddress) return false
        val b = address.address.map { it.toInt() and 0xff }
        if (b.size == 4) {
            val a = b[0]; val second = b[1]; val third = b[2]; val fourth = b[3]
            if (a == 0 || a == 10 || a == 127 || a >= 224) return false
            if (a == 100 && second in 64..127) return false // 100.64.0.0/10
            if (a == 169 && second == 254) return false
            if (a == 172 && second in 16..31) return false
            if (a == 192 && second == 0 && third == 0 && fourth != 9 && fourth != 10) return false
            if (a == 192 && second == 0 && third == 2) return false // TEST-NET-1
            if (a == 192 && second == 88 && third == 99) return false // deprecated 6to4 relay anycast
            if (a == 192 && second == 168) return false
            if (a == 198 && second in 18..19) return false // benchmarking
            if (a == 198 && second == 51 && third == 100) return false // TEST-NET-2
            if (a == 203 && second == 0 && third == 113) return false // TEST-NET-3
            return true
        }
        if (b.size == 16) {
            if ((b[0] and 0xfe) == 0xfc) return false // unique-local fc00::/7
            if ((b[0] and 0xe0) != 0x20) return false // only global-unicast 2000::/3
            if (b[0] == 0x20 && b[1] == 0x01 &&
                (b[2] == 0x00 || b[2] == 0x01 ||
                    (b[2] == 0x0d && b[3] == 0xb8))) {
                // IANA special-purpose 2001::/23 plus the separate 2001:db8::/32
                // documentation prefix. The latter is not inside 2001::/23.
                return false
            }
            if (b[0] == 0x20 && b[1] == 0x02) return false // 6to4 can embed private IPv4 destinations
            if (b[0] == 0x3f && b[1] == 0xff) return false // IPv6 documentation prefix 3fff::/20
            if (b.take(10).all { it == 0 } && b[10] == 0xff && b[11] == 0xff) {
                val v4 = InetAddress.getByAddress(b.takeLast(4).map { it.toByte() }.toByteArray())
                return isGloballyRoutable(v4)
            }
            return true
        }
        return false
    }


    internal fun usesLearnedCatalogQueries(searchProfile: String): Boolean = searchProfile != "images"

    internal fun isTrainingImageResolution(width: Int, height: Int): Boolean =
        width >= 256 && height >= 256

    /** Allow substantially more eligible assets per source page while retaining per-page deduplication and source provenance. */
    internal const val MAX_IMAGE_ASSETS_PER_SOURCE_PAGE = 50

    /**
     * Normalize responsive/optimized file variants to one asset family.
     * Examples such as cover.jpg, cover-128w.webp and cover-480w.webp share a key.
     * Only known presentation parameters are discarded; identity-bearing query
     * parameters remain part of the key.
     */
    internal fun imageVariantFamilyKey(rawUrl: String): String {
        val normalized = normalizePublicUrl(rawUrl) ?: return rawUrl.substringBefore('#')
        val uri = runCatching { URI(normalized) }.getOrNull() ?: return normalized
        var path = uri.rawPath.orEmpty().replace(Regex("(?i)/_optimized/"), "/")
        val filename = path.substringAfterLast('/')
        val extension = filename.substringAfterLast('.', "")
        val stem = if (extension.isNotBlank()) filename.removeSuffix(".$extension") else filename
        val familyStem = stem.replace(
            Regex("(?i)(?:[-_](?:[0-9]{2,5}w|[0-9]{2,5}x[0-9]{2,5}))$"), ""
        )
        path = path.substringBeforeLast('/', "") + "/" + familyStem
        val presentationParams = setOf("w", "width", "h", "height", "resize", "fit", "quality", "q", "format", "fm", "auto", "dpr", "crop")
        val stableQuery = uri.rawQuery.orEmpty().split('&').filter { part ->
            part.isNotBlank() && part.substringBefore('=').lowercase(Locale.ROOT) !in presentationParams
        }.sorted().joinToString("&")
        return uri.host.lowercase(Locale.ROOT) + path + if (stableQuery.isBlank()) "" else "?$stableQuery"
    }

    /** Prefer explicitly licensed variants, then the original/full-size asset over resized derivatives. */
    internal fun imageVariantPreference(media: PageMedia): Long {
        val decision = imageLicenseDecision(media.license, media.licenseUrl, media.copyrighted, "")
        val rightsRank = when (decision) {
            "permissive_metadata" -> 3L
            "review_open" -> 2L
            else -> 1L
        }
        val uri = runCatching { URI(media.mediaUrl) }.getOrNull()
        val filename = uri?.rawPath.orEmpty().substringAfterLast('/')
        val width = Regex("(?i)(?:[-_]([0-9]{2,5})w|[-_]([0-9]{2,5})x[0-9]{2,5})(?=\\.[^.]+$)")
            .find(filename)?.groupValues?.drop(1)?.firstOrNull { it.isNotBlank() }?.toLongOrNull()
            ?: 100_000L // no size suffix generally denotes the original asset
        return rightsRank * 1_000_000L + width.coerceIn(0L, 999_999L)
    }

    /** Keep approved item-level rights-API records ahead of ordinary page discoveries. */
    internal fun prioritizeRightsApiCandidates(items: List<PageMedia>): List<PageMedia> {
        // Keep authoritative rights-API sources first, but rotate between media hosts.
        // One blocked museum CDN must not occupy the whole 60-file batch while other
        // independently licensed registries (Cleveland, The Met, Openverse, etc.) wait.
        val hostQueues = linkedMapOf<String, java.util.ArrayDeque<PageMedia>>()
        val ordinary = mutableListOf<PageMedia>()
        for (item in items) {
            if (item.discoveryOrigin != "rights_api") {
                ordinary += item
                continue
            }
            val host = runCatching { URI(item.mediaUrl).host?.lowercase(Locale.ROOT) }
                .getOrNull().orEmpty().ifBlank { item.mediaUrl }
            hostQueues.getOrPut(host) { java.util.ArrayDeque() }.addLast(item)
        }
        val balanced = mutableListOf<PageMedia>()
        while (true) {
            var added = false
            for (queue in hostQueues.values) {
                if (queue.isNotEmpty()) {
                    balanced += queue.removeFirst()
                    added = true
                }
            }
            if (!added) break
        }
        return balanced + ordinary
    }

    /**
     * Keep candidates discovered before the run deadline durable. These candidates are
     * not marked robots-approved here: openPublicConnection rechecks robots.txt before
     * every actual request. This only prevents a deadline from silently discarding them.
     */
    internal fun deferUnprocessedImageCandidates(
        items: List<PageMedia>,
        startIndex: Int,
        excludedMediaUrls: Set<String>
    ): List<PageMedia> = items.drop(startIndex.coerceIn(0, items.size)).filterNot { item ->
        item.mediaUrl in excludedMediaUrls ||
            isDecorativeImageUrl(item.mediaUrl) ||
            isVideoMediaUrl(item.mediaUrl) ||
            item.mime.startsWith("video/", ignoreCase = true)
    }

    /** Collapse responsive variants and limit any one page to four unique assets per discovery batch. */
    internal fun deduplicateImageVariants(
        items: List<PageMedia>,
        maxPerSourcePage: Int = MAX_IMAGE_ASSETS_PER_SOURCE_PAGE
    ): List<PageMedia> {
        val byFamily = linkedMapOf<String, PageMedia>()
        for (item in items) {
            val key = imageVariantFamilyKey(item.mediaUrl)
            val previous = byFamily[key]
            val itemHasApprovedApiRights = item.discoveryOrigin == "rights_api" &&
                isCachedImageCandidateEligible(item)
            val previousHasApprovedApiRights = previous?.let {
                it.discoveryOrigin == "rights_api" && isCachedImageCandidateEligible(it)
            } == true
            if (previous == null ||
                (itemHasApprovedApiRights && !previousHasApprovedApiRights) ||
                (itemHasApprovedApiRights == previousHasApprovedApiRights &&
                    imageVariantPreference(item) > imageVariantPreference(previous))) {
                // An exact, approved rights-API record must not lose its provenance
                // to a visually equivalent HTML thumbnail/full-size variant.
                byFamily[key] = item
            }
        }
        val pageCounts = linkedMapOf<String, Int>()
        return byFamily.values.filter { item ->
            val page = normalizePublicUrl(item.pageUrl)?.substringBefore('#')
                ?: item.pageUrl.substringBefore('#')
            val count = pageCounts[page] ?: 0
            if (count >= maxPerSourcePage.coerceAtLeast(1)) false
            else {
                pageCounts[page] = count + 1
                true
            }
        }
    }

    /**
     * Start with 12 source candidates per minute so short runs reach downloading sooner:
     * 5 minutes = 60 candidates, 10 minutes = 120, and the target scales linearly.
     * This is not a run-wide cap: longer runs continue through bounded discovery batches
     * until their selected deadline or a safety stop.
     */
    internal fun imageDiscoveryTargetForDuration(durationMs: Long): Int {
        val boundedDuration = durationMs.coerceIn(60_000L, 6L * 60L * 60L * 1_000L)
        return ((boundedDuration * 12L + 59_999L) / 60_000L).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
    }

    /** Merge durable resume candidates with a fresh discovery batch without losing original provenance. */
    internal fun mergeResumedAndDiscoveredImageCandidates(
        resumed: List<JSONObject>,
        discovered: List<JSONObject>,
        maxNewCandidates: Int
    ): List<JSONObject> {
        fun mediaKey(candidate: JSONObject): String {
            val info = candidate.optJSONArray("imageinfo")?.optJSONObject(0) ?: JSONObject()
            val raw = info.optString("thumburl").ifBlank { info.optString("url") }
                .ifBlank { candidate.optString("sourcePage") }
            return normalizePublicUrl(raw)?.substringBefore('#') ?: raw.substringBefore('#')
        }
        fun approvedRightsApiCandidate(candidate: JSONObject): Boolean {
            if (candidate.optString("discoveryOrigin") != "rights_api") return false
            val info = candidate.optJSONArray("imageinfo")?.optJSONObject(0) ?: JSONObject()
            val meta = info.optJSONObject("extmetadata") ?: JSONObject()
            fun evidence(key: String): String = info.optString(key).takeIf { it.isNotBlank() }
                ?: meta.optJSONObject(key)?.optString("value").orEmpty()
            return isImageLicenseApprovedForTraining(imageLicenseDecision(
                evidence("license").ifBlank { evidence("LicenseShortName") },
                evidence("licenseUrl").ifBlank { evidence("LicenseUrl") },
                evidence("copyrighted").ifBlank { evidence("Copyrighted") },
                evidence("UsageTerms")
            ))
        }
        val merged = linkedMapOf<String, JSONObject>()
        resumed.forEach { original ->
            val candidate = JSONObject(original.toString())
            if (candidate.optString("discoveryOrigin").isBlank()) {
                candidate.put("discoveryOrigin", "legacy_pending")
            }
            candidate.put("resumedFromPreviousRun", true)
            val key = mediaKey(candidate)
            if (key.isNotBlank()) merged[key] = candidate
        }
        var newCandidatesAdded = 0
        for (original in discovered) {
            val candidate = JSONObject(original.toString())
            val key = mediaKey(candidate)
            if (key.isBlank()) continue
            val existing = merged[key]
            if (existing == null) {
                if (newCandidatesAdded >= maxNewCandidates.coerceAtLeast(0)) continue
                merged[key] = candidate
                newCandidatesAdded++
            } else if (approvedRightsApiCandidate(candidate)) {
                // Prefer exact asset-level rights evidence over an older page-level record.
                merged[key] = candidate
            }
        }
        return merged.values.toList()
    }

    /** URLs are terminal only after successful learning, verified content duplication, or a terminal media rejection. */
    internal fun isImageUrlAlreadyHandled(
        url: String,
        learnedUrls: Set<String>,
        duplicateContentUrls: Set<String>,
        terminalUrls: Set<String>
    ): Boolean = url in learnedUrls || url in duplicateContentUrls || url in terminalUrls

    /** Refresh search bootstrap when the durable frontier has no unvisited, non-cooled page. */
    internal fun shouldRefreshImageBootstrap(
        frontier: List<String>,
        visited: Set<String>,
        cooldowns: Map<String, Long>,
        pagesSinceBootstrap: Int,
        nowMs: Long
    ): Boolean = frontier.isEmpty() || pagesSinceBootstrap >= IMAGE_BOOTSTRAP_REFRESH_PAGE_INTERVAL ||
        frontier.none { it !in visited && (cooldowns[it] ?: 0L) <= nowMs }

    /** Yield bootstrap search early enough that the same run can fetch and classify pages. */
    internal fun shouldStopImageBootstrap(elapsedMs: Long, externallyStopped: Boolean): Boolean =
        externallyStopped || elapsedMs >= IMAGE_BOOTSTRAP_MAX_DURATION_MS

    /** Keep each crawl batch bounded; longer runs repeat batches until their deadline. */
    /**
     * Search/source-page work is deliberately not capped at the file quota.
     * Each candidate slot gets a broad page-search budget; the run deadline and
     * per-host throttling, not an arbitrary source-count ceiling, stop discovery.
     */
    internal fun imageDiscoveryPageBudget(maxCandidates: Int): Int =
        (maxCandidates.coerceAtLeast(1).toLong() * 20L)
            .coerceAtMost(Int.MAX_VALUE.toLong()).toInt()

    /** Keep cached URLs proportional to the current batch without a fixed 40-source ceiling. */
    internal fun imageBootstrapCachedUrlLimit(target: Int): Int =
        (target / 8).coerceAtLeast(1)

    /** A run may classify at most its duration-scaled number of image files. */
    internal fun imageProcessingQuotaReached(
        processed: Int,
        skipped: Int,
        failed: Int,
        limit: Int
    ): Boolean = processed + skipped + failed >= limit.coerceAtLeast(1)

    /** Empty discovery batches must not terminate an active run or bypass its storage guard. */
    internal fun shouldContinueImageDiscovery(
        stopRequested: Boolean,
        deadlineReached: Boolean,
        remainingMediaBytes: Long
    ): Boolean = !stopRequested && !deadlineReached && remainingMediaBytes > 0L

    fun discoverImages(
        filesDir: File,
        maxCandidates: Int = 1,
        excludedMediaUrls: Set<String> = emptySet(),
        shouldStop: () -> Boolean = { Thread.currentThread().isInterrupted }
    ): Discovery<JSONObject> {
        // Crawl a bounded batch of source pages so maxCandidates is not undermined
        // by a hard-coded one-page crawl. The service continues with later batches
        // until its user-selected deadline or an explicit safety stop.
        val crawl = crawl(filesDir, "images",
            pageBudget = imageDiscoveryPageBudget(maxCandidates),
            mediaKind = "image", shouldStop = shouldStop)
        val policyFile = File(File(filesDir, "zypher-sources").apply { mkdirs() }, "images-robots-denied-media-v1.json")
        val permanentlyRobotsDenied = linkedSetOf<String>().apply {
            runCatching {
                val saved = JSONArray(policyFile.readText(StandardCharsets.UTF_8))
                for (index in 0 until saved.length()) normalizePublicUrl(saved.optString(index))?.let { add(it) }
            }
        }
        val rejectedByRobots = mutableListOf<String>()
        val rightsApiCandidatesInCrawlResult = crawl.items.count { it.discoveryOrigin == "rights_api" }
        var rightsApiExcludedAlreadyAttempted = 0
        var rightsApiExcludedRobots = 0
        val acceptedBeforeLimit = mutableListOf<PageMedia>()
        for ((itemIndex, item) in crawl.items.withIndex()) {
            val isRightsApi = item.discoveryOrigin == "rights_api"
            if (shouldStop()) {
                // Keep the remaining candidates for the service's durable pending queue.
                // Robots and exact license checks still run before any download/training.
                acceptedBeforeLimit += deferUnprocessedImageCandidates(
                    crawl.items, itemIndex, excludedMediaUrls
                )
                break
            }
            // This set contains URLs already known to be learned, duplicate, or
            // terminally handled. Rights metadata can recover an unresolved URL,
            // but must never requeue content that the service has already handled.
            // Older unresolved URLs are deliberately not in excludedMediaUrls and
            // still reach the exact asset-level license gate in the training service.
            if (item.mediaUrl in excludedMediaUrls) {
                if (isRightsApi) rightsApiExcludedAlreadyAttempted++
                continue
            }
            if (item.mediaUrl in permanentlyRobotsDenied ||
                isDecorativeImageUrl(item.mediaUrl) || isVideoMediaUrl(item.mediaUrl) ||
                item.mime.startsWith("video/", ignoreCase = true)) continue
            val robotsAllowed = try {
                isAllowedByRobots(item.mediaUrl, shouldStop)
            } catch (_: InterruptedException) {
                acceptedBeforeLimit += deferUnprocessedImageCandidates(
                    crawl.items, itemIndex, excludedMediaUrls
                )
                break
            }
            if (!robotsAllowed) {
                if (isRightsApi) rightsApiExcludedRobots++
                permanentlyRobotsDenied.add(item.mediaUrl)
                writeAtomic(policyFile, JSONArray().apply { permanentlyRobotsDenied.forEach { put(it) } }.toString())
                if (rejectedByRobots.size < 100) rejectedByRobots += "${item.mediaUrl}: robots.txt verbietet den Medienabruf"
                continue
            }
            acceptedBeforeLimit += item
        }
        // Preserve the rights-first intent through the final batch cap. The crawl
        // may interleave fresh pages for coverage, but those pages must never occupy
        // the entire service batch ahead of already-approved API candidates.
        val deduplicatedAccepted = prioritizeRightsApiCandidates(
            deduplicateImageVariants(acceptedBeforeLimit)
        )
        val rightsApiEligibleBeforeLimit = deduplicatedAccepted.count { it.discoveryOrigin == "rights_api" }
        val limited = deduplicatedAccepted.take(maxCandidates.coerceAtLeast(1))
        val rightsApiReturnedToService = limited.count { it.discoveryOrigin == "rights_api" }
        val rightsApiDroppedByBatchLimit = (rightsApiEligibleBeforeLimit - rightsApiReturnedToService).coerceAtLeast(0)
        val candidates = limited.map(::toImagePage)
        val discoveryErrors = crawl.errors.distinct().take(100)
        val policySkips = (crawl.policySkips + rejectedByRobots).distinct().take(100)
        return Discovery(candidates, crawl.pagesVisited, crawl.linksQueued,
            crawl.remainingFrontier, discoveryErrors, crawl.bootstrapRequired, crawl.rateLimited,
            crawl.bootstrapSource, crawl.bootstrapPage, policySkips, crawl.mediaTypeSkips, crawl.pagesAttempted,
            crawl.rightsApiResultsParsed, crawl.rightsApiPermissiveResults,
            rightsApiCandidatesInCrawlResult, rightsApiExcludedAlreadyAttempted, rightsApiExcludedRobots,
            rightsApiEligibleBeforeLimit, rightsApiReturnedToService, rightsApiDroppedByBatchLimit)
    }

    fun discoverVideos(filesDir: File, pageBudget: Int, maxFileBytes: Long, excludedIds: Set<String> = emptySet(), excludedMediaHashes: Set<String> = emptySet(), shouldStop: () -> Boolean = { Thread.currentThread().isInterrupted }): Discovery<WebVideoCatalog.Candidate> {
        val crawl = crawl(filesDir, "videos", pageBudget = pageBudget.coerceAtLeast(1),
            mediaKind = "video", shouldStop = shouldStop)
        val sizeErrors = mutableListOf<String>()
        val candidates = crawl.items.mapNotNull { item ->
            if (shouldStop()) return@mapNotNull null
            val id = "web:" + sha256(item.mediaUrl).take(32)
            val mediaHash = sha256(item.mediaUrl.trim().substringBefore("#"))
            if (id in excludedIds || mediaHash in excludedMediaHashes) return@mapNotNull null
            if (!isAllowedByRobots(item.mediaUrl, shouldStop)) return@mapNotNull null
            val size = probeMediaSize(item.mediaUrl, maxFileBytes.coerceAtLeast(1L), shouldStop)
            if (size == null) {
                sizeErrors += "Videogröße konnte nicht sicher geprüft werden: " + item.mediaUrl.take(180)
                return@mapNotNull null
            }
            WebVideoCatalog.Candidate(
                id = id,
                title = item.title.ifBlank { item.mediaUrl.substringAfterLast('/').ifBlank { "Public video" } },
                mediaUrl = item.mediaUrl,
                sourcePage = item.pageUrl,
                creator = item.creator,
                license = item.license,
                source = "Public web",
                sizeBytes = size,
                licenseUrl = item.licenseUrl,
                attribution = item.creator
            )
        }.distinctBy { it.mediaUrl }
        return Discovery(candidates, crawl.pagesVisited, crawl.linksQueued, crawl.remainingFrontier,
            crawl.errors + sizeErrors.take(100), crawl.bootstrapRequired, crawl.rateLimited,
            crawl.bootstrapSource, crawl.bootstrapPage, pagesAttempted = crawl.pagesAttempted)
    }

    private fun probeMediaSize(url: String, maxBytes: Long, shouldStop: () -> Boolean = { Thread.currentThread().isInterrupted }): Long? {
        var connection: HttpURLConnection? = null
        try {
            connection = openPublicConnection(url, 8_000, 12_000, shouldStop = shouldStop, requestMethod = "HEAD")
            val code = connection.responseCode
            if (code in 200..299) {
                val size = connection.contentLengthLong
                if (size in 1L..maxBytes) return size
                if (size > maxBytes) return null
            } else if (code in setOf(429, 503)) {
                throw IOException("HTTP $code · Quelle hat Zypher gedrosselt.")
            } else if (code !in setOf(405, 501)) return null
        } catch (error: Throwable) {
            if (isRateLimited(error)) throw error
            // Try a bounded one-byte range probe when HEAD is unsupported.
        } finally {
            connection?.let(::disconnectPublicConnection)
        }
        connection = null
        try {
            connection = openPublicConnection(url, 8_000, 12_000, shouldStop = shouldStop, requestHeaders = mapOf("Range" to "bytes=0-0"))
            if (connection.responseCode !in setOf(200, 206)) return null
            val range = connection.getHeaderField("Content-Range").orEmpty()
            val total = Regex("(?i)^bytes\\s+0-0/(\\d+)$").find(range)?.groupValues?.getOrNull(1)?.toLongOrNull()
            val size = total ?: if (connection.responseCode == 200) connection.contentLengthLong else null
            return when {
                size == null || size <= 0L -> -1L // Unknown size: keep candidate; streaming downloader enforces the per-file cap.
                size <= maxBytes -> size
                else -> null
            }
        } catch (error: Throwable) {
            if (isRateLimited(error)) throw error
            return null
        } finally {
            connection?.let(::disconnectPublicConnection)
        }
    }

    private fun crawl(
        filesDir: File,
        kind: String,
        pageBudget: Int,
        mediaKind: String,
        shouldStop: () -> Boolean = { Thread.currentThread().isInterrupted }
    ): CrawlResult {
        val root = File(filesDir, "zypher-sources").apply { mkdirs() }
        val frontierFile = File(root, "$kind-frontier.json")
        // Re-crawl previously visited pages because earlier versions discarded
        // media whose license was missing or outside a restrictive allowlist.
        // Keep the durable frontier, but isolate visit/catalog state for this policy.
        val stateFile = File(root, "$kind-state-v2.json")
        val catalogFile = File(root, "$kind-catalog-v2.json")
        val frontier = linkedSetOf<String>()
        val refreshStateFile = File(root, "$kind-bootstrap-refresh-state-v1.json")
        val refreshState = runCatching {
            JSONObject(refreshStateFile.readText(StandardCharsets.UTF_8))
        }.getOrElse { JSONObject() }
        var pagesSinceBootstrap = refreshState.optInt("pagesSinceBootstrap", 0).coerceAtLeast(0)
        var bootstrapSource = ""
        var bootstrapPage = -1
        val errors = mutableListOf<String>()
        val policySkips = mutableListOf<String>()
        val rightsApiDiagnosticsFile = File(root, "images-rights-api-diagnostics-v1.json")
        val rightsApiDiagnostics = runCatching {
            JSONObject(rightsApiDiagnosticsFile.readText(StandardCharsets.UTF_8))
        }.getOrElse { JSONObject() }
        fun recordRightsApiAttempt(
            url: String,
            status: String,
            resultCount: Int,
            error: String = "",
            licenseDecisionCounts: JSONObject = JSONObject(),
            licenseExamples: JSONArray = JSONArray()
        ) {
            rightsApiDiagnostics.put(url, JSONObject()
                .put("status", status).put("resultCount", resultCount)
                .put("licenseDecisionCounts", licenseDecisionCounts)
                .put("licenseExamples", licenseExamples)
                .put("lastAttemptEpochMs", System.currentTimeMillis())
                .put("lastError", error.take(300)))
            writeAtomic(rightsApiDiagnosticsFile, rightsApiDiagnostics.toString(2))
        }
        val mediaTypeSkips = mutableListOf<String>()
        var rightsApiResultsParsed = 0
        var rightsApiPermissiveResults = 0
        runCatching {
            val saved = JSONArray(frontierFile.readText(StandardCharsets.UTF_8))
            for (index in 0 until saved.length()) normalizePublicUrl(saved.optString(index))?.let { frontier += it }
        }
        // A large persisted frontier must not starve fresh search-engine queries for
        // hours. Image learning refreshes its independent query cursor after every
        // bounded batch of source pages, even while older pages remain queued.
        val rateLimitedPagesFile = File(root, "$kind-rate-limited-pages-v1.json")
        val rateLimitedPages = runCatching {
            JSONObject(rateLimitedPagesFile.readText(StandardCharsets.UTF_8))
        }.getOrElse { JSONObject() }
        val nowMs = System.currentTimeMillis()
        val cooldownSnapshot = pruneExpiredRateLimits(rateLimitedPages, nowMs)
        val visited = linkedSetOf<String>()
        runCatching {
            val saved = JSONArray(stateFile.readText(StandardCharsets.UTF_8))
            for (index in 0 until saved.length()) saved.optString(index).takeIf { it.isNotBlank() }?.let { visited += it }
        }
        val refreshBootstrap = if (mediaKind == "image") {
            shouldRefreshImageBootstrap(frontier.toList(), visited, cooldownSnapshot, pagesSinceBootstrap, nowMs)
        } else frontier.isEmpty()
        if (refreshBootstrap) {
            val bootstrapStartedAtNanos = System.nanoTime()
            val bootstrapShouldStop = {
                if (mediaKind == "image") {
                    shouldStopImageBootstrap(
                        TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - bootstrapStartedAtNanos),
                        shouldStop()
                    )
                } else {
                    shouldStop()
                }
            }
            val bootstrapUrlBudget = if (mediaKind == "image") {
                pageBudget.toLong()
            } else {
                pageBudget.toLong() * 20L
            }
            val bootstrap = discoverBootstrapUrls(
                filesDir,
                maxUrls = bootstrapUrlBudget.coerceAtLeast(50L).coerceAtMost(Int.MAX_VALUE.toLong()).toInt(),
                searchProfile = kind,
                shouldStop = bootstrapShouldStop
            )
            if (bootstrap.urls.isNotEmpty()) {
                val prioritized = prioritizeBootstrapFrontier(frontier.toList(), bootstrap.urls)
                frontier.clear()
                frontier.addAll(prioritized)
            }
            bootstrapSource = bootstrap.source
            bootstrapPage = bootstrap.page
            if (bootstrap.error.isNotBlank()) errors += bootstrap.error
            // Reset the page interval after an actual query/cache batch. If no
            // results are available and the frontier is empty, the next call retries.
            if (bootstrap.urls.isNotEmpty()) pagesSinceBootstrap = 0
            // Image and video workers never borrow another worker's or research's frontier.
        }
        if (mediaKind == "image") {
            // Re-open the rights-first API URLs once after this policy version ships.
            // Older app versions may have marked those endpoints visited while their
            // results were starved behind the legacy frontier.
            val rightsFirstSources = activeImageLicenseFirstApiSearchUrls(filesDir)
            val policyVersionFile = File(root, "images-license-first-api-policy-version.txt")
            val appliedPolicyVersion = runCatching {
                policyVersionFile.readText(StandardCharsets.UTF_8).trim()
            }.getOrDefault("")
            if (appliedPolicyVersion != IMAGE_LICENSE_FIRST_API_POLICY_VERSION.toString()) {
                // Force a fresh pass over every official rights registry after the
                // previous build may have marked empty/unsupported API responses visited.
                visited.removeAll(rightsFirstSources.toSet())
                // The old diagnostics file was cumulative across app runs. Keeping it
                // made a fresh run appear to have parsed hundreds of API records even
                // when this run never reached those endpoints. Reset both the in-memory
                // snapshot and durable file exactly once when the policy version changes.
                rightsApiDiagnostics.keys().asSequence().toList().forEach(rightsApiDiagnostics::remove)
                writeAtomic(rightsApiDiagnosticsFile, rightsApiDiagnostics.toString(2))
                writeAtomic(policyVersionFile, IMAGE_LICENSE_FIRST_API_POLICY_VERSION.toString())
            }
            // Old devices can carry a huge legacy frontier. Always process official
            // per-record rights APIs before those stale search hits, not only after
            // the 20-page refresh interval. This prevents a five-minute run from
            // spending its entire budget on pages with no machine-readable license.
            val rightsFirst = prioritizeUnvisitedLicenseFirstSources(
                frontier.toList(), rightsFirstSources, visited
            )
            frontier.clear()
            frontier.addAll(rightsFirst)
        }
        val batch = selectEligibleCrawlBatch(frontier.toList(), visited, cooldownSnapshot,
            System.currentTimeMillis(), pageBudget)
        val onlyCoolingDown = batch.isEmpty() && frontier.any { it !in visited } &&
            frontier.filterNot { it in visited }.all { (cooldownSnapshot[it] ?: 0L) > System.currentTimeMillis() }
        val bootstrapRequired = batch.isEmpty() && (frontier.isEmpty() || onlyCoolingDown)
        val found = linkedMapOf<String, PageMedia>()
        val fresh = linkedMapOf<String, PageMedia>()
        val rightsFirstFresh = linkedMapOf<String, PageMedia>()
        if (catalogFile.isFile) runCatching {
            val saved = JSONArray(catalogFile.readText(StandardCharsets.UTF_8))
            for (index in 0 until saved.length()) {
                val item = saved.optJSONObject(index) ?: continue
                val media = fromJson(item) ?: continue
                // Legacy catalogs may contain candidates discovered from unrelated
                // marketing/blog pages with no image-specific rights. Never count or
                // retry those as fresh sources; retain only explicit per-asset grants.
                if (mediaKind == "image" && !isCachedImageCandidateEligible(media)) {
                    if (policySkips.size < 100) {
                        policySkips += "${media.mediaUrl}: persistierter Bildkandidat ohne expliziten Lizenznachweis verworfen"
                    }
                    continue
                }
                // Revalidate persisted candidates with the current image policy.
                // Older catalogs may contain GitHub Camo-wrapped status badges
                // that were cached before decorative-image filtering was added.
                if (mediaKind == "image" && (
                    isDecorativeImageUrl(media.mediaUrl) ||
                    isVideoMediaUrl(media.mediaUrl) ||
                    media.mime.startsWith("video/", ignoreCase = true)
                )) {
                    if (mediaTypeSkips.size < 100 && (isVideoMediaUrl(media.mediaUrl) || media.mime.startsWith("video/", ignoreCase = true))) {
                        mediaTypeSkips += "${media.mediaUrl}: persistierter Video-Kandidat aus Bildkatalog entfernt"
                    }
                    continue
                }
                found[media.mediaUrl] = media.copy(discoveryOrigin = "cached_catalog")
            }
        }
        var linksQueued = 0
        var pagesVisited = 0
        var pagesScanned = 0
        var rateLimited = false
        var newCandidatesAdded = 0
        for (pageUrl in batch) {
            if (shouldStop()) break
            // Documentation and license deed pages are navigation/metadata, not image sources.
            if (mediaKind == "image" &&
                (isOpenverseDocumentationPage(pageUrl) || isCreativeCommonsLicenseNavigation(pageUrl) ||
                    isNonImageDiscoveryPage(pageUrl))) {
                visited += pageUrl
                if (policySkips.size < 100 && isNonImageDiscoveryPage(pageUrl)) {
                    policySkips += "$pageUrl: Dokument-/Plattformseite ohne verwertbare Bildquellen früh ausgefiltert"
                }
                continue
            }
            pagesScanned++
            if (!isAllowedByRobots(pageUrl, shouldStop)) {
                if (mediaKind == "image" && policySkips.size < 100) policySkips += "$pageUrl: robots.txt verbietet den Seitenabruf"
                visited += pageUrl
                continue
            }
            try {
                val directMedia = isDirectMediaUrl(pageUrl, mediaKind)
                if (directMedia) {
                    visited += pageUrl
                    pagesVisited++
                    val mime = if (mediaKind == "image") "image/unknown" else "video/unknown"
                    val title = pageUrl.substringAfterLast('/').substringBefore('?').ifBlank { if (mediaKind == "image") "Public image" else "Public video" }
                    if (found.putIfAbsent(pageUrl, PageMedia(pageUrl, title, "", "", "", "", pageUrl, mime)) == null) newCandidatesAdded++
                    continue
                }
                val html = fetchText(pageUrl, shouldStop = shouldStop)
                if (html == null) {
                    if (mediaKind == "image" && isImageRightsApiSearchUrl(pageUrl)) {
                        recordRightsApiAttempt(
                            pageUrl, "empty", 0,
                            "Keine parsebare JSON-/Textantwort (HTTP 404/410 oder nicht unterstützter MIME-Typ)."
                        )
                    }
                    visited += pageUrl
                    continue
                }
                if (mediaKind == "image" && isMetMuseumOpenAccessSearchUrl(pageUrl)) {
                    visited += pageUrl
                    pagesVisited++
                    val objectIds = extractMetMuseumOpenAccessObjectIds(html)
                    objectIds.forEach { objectId ->
                        val objectUrl = "https://collectionapi.metmuseum.org/public/collection/v1/objects/$objectId"
                        if (objectUrl !in visited && frontier.add(objectUrl)) linksQueued++
                    }
                    recordRightsApiAttempt(
                        pageUrl, if (objectIds.isEmpty()) "no_results" else "success", objectIds.size,
                        error = ""
                    )
                    continue
                }
                if (mediaKind == "image" &&
                    (isOpenverseApiSearchUrl(pageUrl) || isWikimediaCommonsApiSearchUrl(pageUrl) ||
                        isClevelandOpenAccessApiSearchUrl(pageUrl) || isArtInstituteApiSearchUrl(pageUrl) ||
                        isMetMuseumObjectApiUrl(pageUrl))) {
                    visited += pageUrl
                    pagesVisited++
                    val apiItems = when {
                        isOpenverseApiSearchUrl(pageUrl) -> extractOpenverseApiMedia(html)
                        isWikimediaCommonsApiSearchUrl(pageUrl) -> extractWikimediaCommonsApiMedia(html)
                        isClevelandOpenAccessApiSearchUrl(pageUrl) -> extractClevelandOpenAccessMedia(html)
                        isMetMuseumObjectApiUrl(pageUrl) -> listOfNotNull(extractMetMuseumOpenAccessMedia(html))
                        else -> extractArtInstitutePublicDomainMedia(html)
                    }
                    val licenseDecisionCounts = JSONObject()
                    val licenseExamples = JSONArray()
                    rightsApiResultsParsed += apiItems.size
                    for (item in apiItems) {
                        val decision = imageLicenseDecision(item.license, item.licenseUrl, item.copyrighted, "")
                        if (isImageLicenseApprovedForTraining(decision)) rightsApiPermissiveResults++
                        licenseDecisionCounts.put(decision, licenseDecisionCounts.optInt(decision, 0) + 1)
                        if (licenseExamples.length() < 5) {
                            licenseExamples.put(JSONObject()
                                .put("license", item.license)
                                .put("licenseUrl", item.licenseUrl)
                                .put("mediaHost", runCatching { URI(item.mediaUrl).host }.getOrNull().orEmpty())
                                .put("decision", decision))
                        }
                    }
                    // A valid API response with no eligible records is a normal
                    // rights-filter outcome, not a crawler/network failure. Keep it
                    // visible in rights diagnostics without inflating the error count.
                    recordRightsApiAttempt(
                        pageUrl, if (apiItems.isEmpty()) "no_eligible_records" else "success", apiItems.size,
                        licenseDecisionCounts = licenseDecisionCounts,
                        licenseExamples = licenseExamples
                    )
                    for (item in apiItems) {
                        // An authoritative rights API record must upgrade an older cached
                        // URL entry; putIfAbsent would preserve the stale blank-license copy.
                        val previous = found[item.mediaUrl]
                        val authoritative = mergeRightsFirstApiCandidate(previous, item)
                            .copy(discoveryOrigin = "rights_api")
                        found[item.mediaUrl] = authoritative
                        fresh.putIfAbsent(item.mediaUrl, authoritative)
                        rightsFirstFresh[item.mediaUrl] = authoritative
                        if (previous == null) newCandidatesAdded++
                    }
                    continue
                }
                val providerStateFile = File(root, "public-web-bootstrap-$kind-state.json")
                val providerState = runCatching { JSONObject(providerStateFile.readText(StandardCharsets.UTF_8)) }.getOrElse { JSONObject() }
                val discoveredProviders = loadSearchProviders(providerState)
                discoverOpenSearchProviders(html, pageUrl, discoveredProviders, shouldStop)
                persistSearchProviders(providerState, discoveredProviders)
                writeAtomic(providerStateFile, providerState.toString(2))
                visited += pageUrl
                pagesVisited++
                val pageItems = extractMedia(pageUrl, html, mediaKind, shouldStop) { rejectedUrl, reason ->
                    if (mediaKind == "image") {
                        when {
                            reason.contains("robots.txt", ignoreCase = true) ->
                                if (policySkips.size < 100) policySkips += "$rejectedUrl: $reason"
                            reason.startsWith("Bild-Medienfilter:", ignoreCase = true) ->
                                if (mediaTypeSkips.size < 100) mediaTypeSkips += "$rejectedUrl: $reason"
                            else -> if (errors.size < 100) errors += "$rejectedUrl: $reason"
                        }
                    }
                }
                // License metadata is retained for provenance but never gates public media discovery.
                // Training eligibility is decided later, per exact media asset, before download and learning.
                for (item in pageItems) {
                    val discovered = item.copy(discoveryOrigin = "fresh_page")
                    if (found.putIfAbsent(discovered.mediaUrl, discovered) == null) {
                        fresh.putIfAbsent(discovered.mediaUrl, discovered)
                        newCandidatesAdded++
                    }
                }
                for (link in extractLinks(pageUrl, html)) {
                    if (mediaKind == "image" && isCreativeCommonsLicenseNavigation(link)) continue
                    if (mediaKind == "image" && isOpenverseDocumentationPage(link)) continue
                    if (link !in visited && frontier.add(link)) linksQueued++
                }
            } catch (error: Throwable) {
                val message = (error.message ?: error.javaClass.simpleName).take(240)
                if (mediaKind == "image" && isImageRightsApiSearchUrl(pageUrl)) {
                    recordRightsApiAttempt(pageUrl, "failed", 0, message)
                }
                // Robots exclusions and rate limits are expected policy outcomes,
                // not hard crawler failures. Keep them visible in policy diagnostics
                // while preserving the source in durable visited/cooldown state.
                val robotsBlocked = message.contains("robots.txt", ignoreCase = true)
                val isRateLimitedResponse = message.contains("HTTP 429", ignoreCase = true) ||
                    message.contains("HTTP 503", ignoreCase = true) ||
                    message.contains("gedrosselt", ignoreCase = true)
                val imageApiCooldownMs = imageApiTransientCooldownMs(pageUrl, message)
                if (robotsBlocked) {
                    visited += pageUrl
                    if (policySkips.size < 100) {
                        policySkips += "${pageUrl}: robots.txt verbietet den Abruf; Quelle wird respektiert und nicht erneut angefragt"
                    }
                    continue
                }
                if (isRateLimitedResponse) {
                    rateLimited = true
                    val cooldownMs = imageApiCooldownMs ?: 15L * 60L * 1000L
                    rateLimitedPages.put(pageUrl, System.currentTimeMillis() + cooldownMs)
                    if (policySkips.size < 100) {
                        policySkips += "${pageUrl}: HTTP 429/503 · temporär zurückgestellt (${cooldownMs / 60_000L} Minuten)"
                    }
                    continue
                }
                // Terminal source responses and pages beyond the bounded parser limit
                // are not transient crawler failures. Mark them visited so one oversized
                // or access-denied page cannot consume every later five-minute run.
                val terminalSourcePage = isTerminalHttpFailure(message) ||
                    message.contains("Webseite überschreitet das Größenlimit", ignoreCase = true)
                if (terminalSourcePage) {
                    visited += pageUrl
                    if (message.contains("HTTP 401") || message.contains("HTTP 403") ||
                        message.contains("HTTP 404") || message.contains("HTTP 410")) {
                        if (policySkips.size < 100) {
                            policySkips += "${pageUrl}: Quellserver verweigert oder beendet den Abruf (${message}); wird nicht erneut versucht"
                        }
                    }
                } else {
                    errors += "${pageUrl}: ${message}"
                }
                // Transient rights API timeouts remain retryable and are cooled down.
                if (imageApiCooldownMs != null) {
                    rateLimited = true
                    rateLimitedPages.put(pageUrl, System.currentTimeMillis() + imageApiCooldownMs)
                    continue
                }
            }
        }
        val remaining = prioritizeAfterRateLimit(frontier.filter { it !in visited }.distinct(),
            rateLimitedPages.keys().asSequence().filter { rateLimitedPages.optLong(it, 0L) > System.currentTimeMillis() }.toSet())
        writeAtomic(rateLimitedPagesFile, rateLimitedPages.toString(2))
        if (mediaKind == "image") {
            pagesSinceBootstrap = (pagesSinceBootstrap + pagesScanned)
                .coerceAtMost(IMAGE_BOOTSTRAP_REFRESH_PAGE_INTERVAL)
            refreshState.put("pagesSinceBootstrap", pagesSinceBootstrap)
                .put("lastBootstrapAttemptAtEpochMs", if (refreshBootstrap) System.currentTimeMillis() else refreshState.optLong("lastBootstrapAttemptAtEpochMs", 0L))
                .put("lastBootstrapSource", bootstrapSource.ifBlank { refreshState.optString("lastBootstrapSource", "") })
            writeAtomic(refreshStateFile, refreshState.toString(2))
        }
        writeAtomic(frontierFile, JSONArray().apply { remaining.forEach { put(it) } }.toString())
        writeAtomic(stateFile, JSONArray().apply { visited.forEach { put(it) } }.toString())
        val catalogItems = if (mediaKind == "image") {
            deduplicateImageVariants(found.values.toList())
        } else found.values.toList()
        writeAtomic(catalogFile, JSONArray().apply { catalogItems.forEach { put(toJson(it)) } }.toString(2))
        // Do not drain a legacy catalog full of unknown-license search hits while
        // eligible official rights registries are still waiting in the frontier.
        // Return only results from the current API page until the rights-first wave
        // has been attempted (or every remaining endpoint is in cooldown).
        val deferLegacyImageCatalog = mediaKind == "image" && shouldDeferLegacyImageCandidates(
            activeImageLicenseFirstApiSearchUrls(filesDir) + frontier.filter(::isMetMuseumObjectApiUrl),
            visited, cooldownSnapshot, System.currentTimeMillis()
        )
        val orderedItems = selectImageCandidatesForLicensePriority(
            rightsFirstCandidates = rightsFirstFresh.values.toList(),
            freshCandidates = fresh.values.toList(),
            cachedCandidates = found.values.filterNot { it.mediaUrl in fresh },
            deferLegacy = deferLegacyImageCatalog
        )
        val deduplicatedItems = if (mediaKind == "image") {
            prioritizeRightsApiCandidates(deduplicateImageVariants(orderedItems))
        } else orderedItems
        return CrawlResult(deduplicatedItems, pagesVisited, linksQueued, remaining.size,
            errors.distinct(), bootstrapRequired, rateLimited, bootstrapSource, bootstrapPage,
            policySkips.distinct(), mediaTypeSkips.distinct(), pagesScanned,
            rightsApiResultsParsed, rightsApiPermissiveResults)
    }

    /** Retry transient Openverse and institutional image-rights API failures without retiring them. */
    internal fun imageApiTransientCooldownMs(rawUrl: String, message: String): Long? {
        val isImageApi = isOpenverseApiSearchUrl(rawUrl) ||
            isWikimediaCommonsApiSearchUrl(rawUrl) ||
            isClevelandOpenAccessApiSearchUrl(rawUrl) ||
            isArtInstituteApiSearchUrl(rawUrl) ||
            isMetMuseumOpenAccessSearchUrl(rawUrl) ||
            isMetMuseumObjectApiUrl(rawUrl)
        if (!isImageApi) return null
        val transient = Regex(
            "HTTP 5\\d\\d|timed out|timeout|stream was reset|connection reset|unexpected end of stream",
            RegexOption.IGNORE_CASE
        ).containsMatchIn(message)
        return if (transient) 5L * 60L * 1000L else null
    }

    /** Backward-compatible focused helper retained for existing policy tests. */
    internal fun openverseTransientCooldownMs(message: String): Long? =
        imageApiTransientCooldownMs(
            "https://api.openverse.org/v1/images/?license=cc0&license_type=commercial",
            message
        )

    internal fun isTerminalHttpFailure(message: String): Boolean {
        val status = Regex("HTTP (\\d{3})", RegexOption.IGNORE_CASE)
            .find(message)?.groupValues?.getOrNull(1)?.toIntOrNull() ?: return false
        return status in 400..499 && status !in setOf(408, 425, 429)
    }

    /** Return the original HTTPS target encoded in a GitHub Camo URL, for diagnostics only. */
    internal fun decodedCamoTargetUrl(rawUrl: String): String? {
        val uri = runCatching { URI(rawUrl) }.getOrNull() ?: return null
        if (!uri.host.equals("camo.githubusercontent.com", ignoreCase = true)) return null
        val encodedTarget = uri.rawPath.orEmpty().substringAfterLast('/')
        if (encodedTarget.length < 8 || encodedTarget.length % 2 != 0 ||
            !encodedTarget.all { it in "0123456789abcdefABCDEF" }) return null
        val decoded = runCatching {
            val bytes = ByteArray(encodedTarget.length / 2) { index ->
                encodedTarget.substring(index * 2, index * 2 + 2).toInt(16).toByte()
            }
            String(bytes, StandardCharsets.UTF_8)
        }.getOrNull() ?: return null
        // Camo hex-decodes the original URL verbatim. Query values may contain
        // legal URL spaces (for example shields.io badge labels); URI rejects
        // those until they are percent-encoded, which previously bypassed the
        // decorative-host filter and let the Camo proxy reach the downloader.
        val target = runCatching { URI(decoded.replace(" ", "%20")) }.getOrNull() ?: return null
        if (!target.scheme.equals("https", ignoreCase = true) || target.host.isNullOrBlank()) return null
        return target.toString()
    }

    /** Reject known document/control pages that cannot yield useful image assets. */
    internal fun isNonImageDiscoveryPage(rawUrl: String): Boolean {
        val uri = runCatching { URI(rawUrl) }.getOrNull() ?: return false
        val host = uri.host?.lowercase(Locale.ROOT).orEmpty()
        val path = uri.path.orEmpty().lowercase(Locale.ROOT)
        if (host == "docs.google.com" && path.startsWith("/document/")) return true
        if (host == "github.com") {
            // Repository legal/terms pages are not image-source pages. Exclude them
            // before crawling so transient errors on GitHub policy endpoints do not
            // consume the short image-learning discovery budget.
            if (path.startsWith("/customer-terms/") ||
                path.endsWith("/.gitignore") || path.endsWith(".md") ||
                path.contains("/actions") || path.endsWith("/security") ||
                path.endsWith(".yml") || path.endsWith(".yaml") ||
                path.endsWith(".toml") || path.endsWith(".json")) return true
        }
        return false
    }

    /** Reject decorative status badges so they are not mistaken for training images. */
    internal fun isDecorativeImageUrl(rawUrl: String): Boolean {
        val classifiedUrl = decodedCamoTargetUrl(rawUrl) ?: rawUrl
        val uri = runCatching { URI(classifiedUrl) }.getOrNull() ?: return false
        val host = uri.host?.lowercase(Locale.ROOT).orEmpty()
        val path = uri.rawPath.orEmpty()
        val extension = path.substringAfterLast('.', "").lowercase(Locale.ROOT)
        val badgeHosts = setOf(
            "img.shields.io", "badgen.net", "codecov.io", "coveralls.io",
            "travis-ci.com", "travis-ci.org", "appveyor.com", "sonarcloud.io"
        )
        if (host in badgeHosts) return true
        // GitHub page chrome and OpenGraph previews are not repository image assets.
        // User-uploaded media on user-images.githubusercontent.com remains eligible.
        if (host == "githubassets.com" || host.endsWith(".githubassets.com")) return true
        // SVGs are not decodable by the current raster-image training pipeline.
        // Exclude them before downloading, including GitHub footer/social icons.
        if (extension == "svg" || extension == "ico" || extension == "icns") return true
        return (host == "github.com" &&
            (path.contains("/badge/", ignoreCase = true) ||
                path.endsWith("/badge.svg", ignoreCase = true) ||
                (path.contains("/actions/workflows/", ignoreCase = true) && path.endsWith(".svg", ignoreCase = true)))) ||
            (host == "githubassets.com" && path.contains("/icons/", ignoreCase = true))
    }

    internal fun isVideoMediaUrl(rawUrl: String): Boolean {
        val path = runCatching { URI(rawUrl).path }.getOrNull().orEmpty()
        val extension = path.substringAfterLast('.', "").lowercase(Locale.ROOT)
        return extension in setOf("mp4", "m4v", "mov", "webm", "ogv", "ogg", "mkv", "avi", "mpeg", "mpg", "3gp", "m3u8", "mpd", "ts")
    }

    private fun isDirectMediaUrl(url: String, kind: String): Boolean {
        val extension = url.substringBefore('?').substringAfterLast('/').substringAfterLast('.', "").lowercase(Locale.ROOT)
        return if (kind == "image") extension in setOf("jpg", "jpeg", "png", "gif", "webp", "avif", "bmp", "tif", "tiff")
        else extension in setOf("mp4", "webm", "ogv", "ogg", "mov", "m4v", "mkv", "avi")
    }

    /** Filter obvious profile chrome and resized previews without excluding a host or artwork category. */
    internal fun isLikelyProfileOrThumbnailImage(rawUrl: String, elementTag: String = ""): Boolean {
        val uri = runCatching { URI(rawUrl) }.getOrNull() ?: return false
        val pathAndQuery = (uri.rawPath.orEmpty() + "?" + uri.rawQuery.orEmpty()).lowercase(Locale.ROOT)
        val urlHints = listOf("/avatar", "/avatars/", "/profile", "/userpic", "/user-photo", "/thumbnail", "/thumbnails/", "/thumb/", "/thumbs/", "/preview/", "avatar=", "thumbnail=", "thumb=", "profile_image")
        if (urlHints.any { pathAndQuery.contains(it) }) return true
        val tagText = listOf("class", "id", "alt", "role", "data-testid").map { attribute(elementTag, it) }.joinToString(" ").lowercase(Locale.ROOT)
        val tagHints = listOf("avatar", "profile-picture", "profile_image", "user-avatar", "thumbnail", "thumb-image", "site-logo", "social-icon")
        return tagHints.any { tagText.contains(it) }
    }

    private fun extractMedia(
        pageUrl: String,
        html: String,
        kind: String,
        shouldStop: () -> Boolean,
        onRejected: (String, String) -> Unit = { _, _ -> }
    ): List<PageMedia> {
        val structured = extractStructuredMedia(html, kind)
        val title = meta(html, "og:title", "twitter:title", "title")
            .ifBlank { Regex("(?is)<title[^>]*>(.*?)</title>").find(html)?.groupValues?.get(1).orEmpty() }
            .let(::decodeHtml).replace(Regex("<[^>]+>"), " ").replace(Regex("\\s+"), " ").trim().take(400)
        val creator = meta(html, "author", "dc.creator", "article:author", "creator").let(::decodeHtml).take(500)
        val copyright = meta(html, "copyrighted", "dc.rights.copyrighted").let(::decodeHtml)
        // Wikimedia Commons exposes file-level rights in its visible license template,
        // not consistently in HTML meta tags or Schema.org JSON-LD. Read only the
        // dedicated license template block; never infer rights from surrounding prose.
        val wikimediaLicense = extractWikimediaLicenseEvidence(pageUrl, html)
        val licenseMeta = meta(html, "license", "dc.rights", "rights", "og:license", "dc.rights.license", "dcterms.license")
            .ifBlank { wikimediaLicense.name }
        val licenseLink = extractLicenseLink(html).orEmpty().ifBlank { wikimediaLicense.url }
        val pageLicenseUrl = resolve(pageUrl, licenseLink).orEmpty()
        // arXiv exposes the selected article-version license in the page header.
        // Keep it as provenance only: individual figures may contain third-party
        // material, so article-level terms must never clear every figure.
        val arxivArticleLicense = extractArxivArticleLicenseEvidence(pageUrl, html)
        val mediaUrls = linkedSetOf<Pair<String, StructuredMedia?>>()
        structured.forEach { media -> mediaUrls += media.mediaUrl to media }
        if (kind == "image") {
            // Only <img> elements are unconditional image candidates. A generic
            // <source> element also appears inside <video> and was previously
            // leaking MP4/WebM files into the image catalog.
            for (tag in Regex("(?is)<img\\b[^>]*>").findAll(html)) {
                val value = attribute(tag.value, "src").ifBlank { attribute(tag.value, "data-src") }
                if (value.isNotBlank() && !isLikelyProfileOrThumbnailImage(value, tag.value)) mediaUrls += value to extractImageElementRights(tag.value, value)
                val srcset = attribute(tag.value, "srcset")
                srcset.split(',').map { it.trim().substringBefore(' ') }.filter { it.isNotBlank() }
                    .filterNot { candidateUrl -> isLikelyProfileOrThumbnailImage(candidateUrl, tag.value) }
                    .forEach { candidateUrl -> mediaUrls += candidateUrl to extractImageElementRights(tag.value, candidateUrl) }
            }
            // Record explicit <video> sources as media-type filters instead of
            // silently treating them as image candidates or attempting downloads.
            for (video in Regex("(?is)<video\\b[^>]*>").findAll(html)) {
                val raw = attribute(video.value, "src")
                if (raw.isNotBlank()) {
                    resolve(pageUrl, raw)?.let { onRejected(it, "Bild-Medienfilter: <video>-Quelle aus Bildkandidaten ausgeschlossen") }
                }
            }
            for (video in Regex("(?is)<video\\b[^>]*>(.*?)</video>").findAll(html)) {
                for (source in Regex("(?is)<source\\b[^>]*>").findAll(video.groupValues[1])) {
                    val raw = attribute(source.value, "src").ifBlank { attribute(source.value, "data-src") }
                    if (raw.isNotBlank()) {
                        resolve(pageUrl, raw)?.let { onRejected(it, "Bild-Medienfilter: Video-<source> aus Bildkandidaten ausgeschlossen") }
                    }
                }
            }
            // Responsive image sources inside <picture> remain supported, but
            // explicitly video-typed sources are never considered for image learning.
            for (picture in Regex("(?is)<picture\\b[^>]*>(.*?)</picture>").findAll(html)) {
                for (tag in Regex("(?is)<source\\b[^>]*>").findAll(picture.groupValues[1])) {
                    val declaredType = attribute(tag.value, "type").substringBefore(';').trim()
                    if (declaredType.isNotBlank() && !declaredType.startsWith("image/", ignoreCase = true)) continue
                    val value = attribute(tag.value, "src").ifBlank { attribute(tag.value, "data-src") }
                    if (value.isNotBlank()) mediaUrls += value to null
                    val srcset = attribute(tag.value, "srcset")
                    srcset.split(',').map { it.trim().substringBefore(' ') }.filter { it.isNotBlank() }.forEach { mediaUrls += it to null }
                }
            }
            for (key in listOf("og:image", "og:image:url", "twitter:image", "image_src")) {
                val value = meta(html, key)
                if (value.isNotBlank()) mediaUrls += value to null
            }
            // Public dataset and artwork collections often publish licensed ZIP/TAR bundles
            // as ordinary download links rather than <img> elements. Discover only explicit
            // archive suffixes; the download still needs page-level license evidence and
            // the archive signature/entry checks before any extracted image can be trained.
            for (tag in Regex("(?is)<a\\b[^>]*>").findAll(html)) {
                val href = attribute(tag.value, "href").trim()
                val path = href.substringBefore("?").substringBefore("#").lowercase(Locale.ROOT)
                if (listOf(".zip", ".tar", ".tar.gz", ".tgz", ".gz").any(path::endsWith)) {
                    mediaUrls += href to null
                }
            }
        } else {
            for (tag in Regex("(?is)<(?:video|source)\\b[^>]*>").findAll(html)) {
                val value = attribute(tag.value, "src")
                if (value.isNotBlank()) mediaUrls += value to null
            }
            for (key in listOf("og:video", "og:video:url", "twitter:player:stream")) {
                val value = meta(html, key)
                if (value.isNotBlank()) mediaUrls += value to null
            }
            for (tag in Regex("(?is)<a\\b[^>]*>").findAll(html)) {
                val href = attribute(tag.value, "href")
                if (href.substringBefore('?').substringAfterLast('.').lowercase(Locale.ROOT) in setOf("mp4", "webm", "ogv", "ogg", "mov", "m4v")) {
                    mediaUrls += href to null
                }
            }
        }
        return mediaUrls.mapNotNull { (raw, structuredMedia) ->
            val mediaUrl = resolve(pageUrl, raw) ?: return@mapNotNull null
            if (shouldStop()) return@mapNotNull null
            if (!isPublicHttpsUrl(mediaUrl)) {
                onRejected(mediaUrl, "nicht öffentliche oder nicht HTTPS-Medien-URL verworfen")
                return@mapNotNull null
            }
            if (kind == "image" && isVideoMediaUrl(mediaUrl)) {
                onRejected(mediaUrl, "Bild-Medienfilter: Videoformat aus Bildkandidaten ausgeschlossen")
                return@mapNotNull null
            }
            if (kind == "image" && (isDecorativeImageUrl(mediaUrl) ||
                    isLikelyProfileOrThumbnailImage(mediaUrl))) {
                return@mapNotNull null
            }
            if (!isAllowedByRobots(mediaUrl, shouldStop)) {
                onRejected(mediaUrl, "robots.txt verbietet den Medienabruf")
                return@mapNotNull null
            }
            // Page-level license metadata is only attributable to a single-media page.
            // On multi-image pages it must not be copied onto unrelated thumbnails.
            val pageRights = pageLicenseEvidenceForMedia(mediaUrls.size, licenseMeta, pageLicenseUrl)
            val itemLicenseUrl = structuredMedia?.licenseUrl?.takeIf { it.isNotBlank() }?.let { resolve(pageUrl, it) }.orEmpty()
                .ifBlank { pageRights.url }
            val itemLicense = normalizeLicenseName(
                structuredMedia?.license?.takeIf { it.isNotBlank() } ?: pageRights.name,
                itemLicenseUrl
            ).ifBlank {
                arxivArticleLicense.name.takeIf { it.isNotBlank() }
                    ?.let { "$it (article-level only; figure rights unverified)" }.orEmpty()
            }
            val itemCreator = structuredMedia?.creator?.takeIf { it.isNotBlank() }?.let(::decodeHtml) ?: creator
            val itemCopyright = structuredMedia?.copyrighted?.takeIf { it.isNotBlank() }?.let(::decodeHtml) ?: copyright
            val itemTitle = structuredMedia?.title?.takeIf { it.isNotBlank() }?.let(::decodeHtml) ?: title
            val mime = when {
                mediaUrl.substringBefore('?').endsWith(".webm", true) -> "video/webm"
                mediaUrl.substringBefore('?').endsWith(".ogv", true) || mediaUrl.substringBefore('?').endsWith(".ogg", true) -> "video/ogg"
                mediaUrl.substringBefore('?').endsWith(".mp4", true) || mediaUrl.substringBefore('?').endsWith(".m4v", true) -> "video/mp4"
                mediaUrl.substringBefore('?').endsWith(".mov", true) -> "video/quicktime"
                mediaUrl.substringBefore('?').endsWith(".png", true) -> "image/png"
                mediaUrl.substringBefore('?').endsWith(".jpg", true) || mediaUrl.substringBefore('?').endsWith(".jpeg", true) -> "image/jpeg"
                mediaUrl.substringBefore('?').endsWith(".gif", true) -> "image/gif"
                mediaUrl.substringBefore('?').endsWith(".webp", true) -> "image/webp"
                mediaUrl.substringBefore('?').endsWith(".avif", true) -> "image/avif"
                mediaUrl.substringBefore('?').endsWith(".zip", true) -> "application/zip"
                mediaUrl.substringBefore('?').endsWith(".tar", true) -> "application/x-tar"
                mediaUrl.substringBefore('?').endsWith(".tgz", true) || mediaUrl.substringBefore('?').endsWith(".gz", true) -> "application/gzip"
                else -> if (kind == "image") "image/unknown" else "video/unknown"
            }
            PageMedia(pageUrl, itemTitle, itemCreator, itemLicense, itemLicenseUrl,
                itemCopyright.ifBlank { if (itemLicense.contains("PUBLIC DOMAIN", true)) "False" else "" },
                mediaUrl, mime)
        }
    }

    /**
     * Extract explicit Schema.org JSON-LD media declarations without treating
     * arbitrary page URLs or thumbnails as downloadable video files.
     */
    internal fun extractStructuredMedia(html: String, kind: String): List<StructuredMedia> {
        val objects = mutableListOf<JSONObject>()
        fun collect(value: Any?, depth: Int = 0) {
            if (depth > 12) return
            when (value) {
                is JSONObject -> {
                    objects += value
                    val keys = value.keys()
                    while (keys.hasNext()) collect(value.opt(keys.next()), depth + 1)
                }
                is JSONArray -> for (index in 0 until value.length()) collect(value.opt(index), depth + 1)
            }
        }
        for (script in Regex("""(?is)<script\b[^>]*type\s*=\s*["']application/ld\+json["'][^>]*>(.*?)</script>""").findAll(html)) {
            val parsed = runCatching { JSONTokener(script.groupValues[1].trim()).nextValue() }.getOrNull()
            collect(parsed)
        }
        fun scalar(value: Any?): String = when (value) {
            is String -> value.trim()
            is JSONObject -> value.optString("url").ifBlank { value.optString("@id") }
                .ifBlank { value.optString("name") }
            else -> ""
        }
        fun uniqueField(selector: (JSONObject) -> String): String {
            val values = objects.map(selector).filter { it.isNotBlank() }.distinct()
            return values.singleOrNull().orEmpty()
        }
        // Some Schema.org graphs put the license/creator on a parent CreativeWork
        // while the nested ImageObject/VideoObject contains only contentUrl. Inherit
        // graph-level metadata only when it is unambiguous; never guess across licenses.
        val inheritedLicenseRaw = uniqueField { item ->
            val value = scalar(item.opt("license"))
            if (value.startsWith("https://", true)) "" else value
        }
        val inheritedLicenseUrl = uniqueField { item ->
            val raw = scalar(item.opt("license"))
            if (raw.startsWith("https://", true)) raw else scalar(item.opt("licenseUrl"))
        }
        val inheritedCreator = uniqueField { item -> scalar(item.opt("creator")).ifBlank { scalar(item.opt("author")) } }
        val inheritedCopyright = uniqueField { item -> scalar(item.opt("copyrighted")).ifBlank { scalar(item.opt("copyrightNotice")) } }
        val result = linkedMapOf<String, StructuredMedia>()
        for (item in objects) {
            val rawMedia = if (kind == "image") {
                scalar(item.opt("contentUrl"))
            } else {
                scalar(item.opt("contentUrl"))
            }
            if (rawMedia.isBlank()) continue
            val rawLicense = scalar(item.opt("license"))
            val explicitLicenseUrl = scalar(item.opt("licenseUrl"))
            val ownLicenseUrl = if (rawLicense.startsWith("https://", true)) rawLicense else explicitLicenseUrl
            val ownLicense = if (rawLicense.startsWith("https://", true)) "" else rawLicense
            val creator = scalar(item.opt("creator")).ifBlank { scalar(item.opt("author")) }
            val copyrighted = scalar(item.opt("copyrighted")).ifBlank { scalar(item.opt("copyrightNotice")) }
            val title = scalar(item.opt("name")).ifBlank { scalar(item.opt("headline")) }
            result.putIfAbsent(rawMedia, StructuredMedia(
                rawMedia, title,
                creator.ifBlank { inheritedCreator },
                ownLicense.ifBlank { inheritedLicenseRaw },
                ownLicenseUrl.ifBlank { inheritedLicenseUrl },
                copyrighted.ifBlank { inheritedCopyright }
            ))
        }
        return result.values.toList()
    }

    internal fun toImagePage(item: PageMedia): JSONObject {
        val ext = JSONObject()
            .put("LicenseShortName", JSONObject().put("value", item.license))
            .put("LicenseUrl", JSONObject().put("value", item.licenseUrl))
            .put("Artist", JSONObject().put("value", item.creator))
            .put("Credit", JSONObject().put("value", item.creator))
            .put("Copyrighted", JSONObject().put("value", item.copyrighted))
            .put("AttributionRequired", JSONObject().put("value", if (item.license.trim().uppercase(Locale.ROOT).startsWith("CC BY")) "True" else "False"))
        val info = JSONObject()
            .put("url", item.mediaUrl)
            .put("thumburl", item.mediaUrl)
            .put("mime", item.mime)
            .put("size", 0)
            .put("descriptionurl", item.pageUrl)
            // Keep canonical API evidence at the asset level as well as in the
            // MediaWiki-compatible extmetadata wrapper. Consumers can then read
            // rights consistently across Openverse, Commons and museum APIs.
            .put("license", item.license)
            .put("licenseUrl", item.licenseUrl)
            .put("creator", item.creator)
            .put("copyrighted", item.copyrighted)
            .put("extmetadata", ext)
        return JSONObject()
            .put("pageid", positiveId(item.mediaUrl))
            .put("title", item.title.ifBlank { item.mediaUrl.substringAfterLast('/') })
            .put("sourcePage", item.pageUrl)
            .put("discoveryOrigin", item.discoveryOrigin)
            .put("imageinfo", JSONArray().put(info))
    }

    internal fun toJson(item: PageMedia): JSONObject = JSONObject()
        .put("pageUrl", item.pageUrl).put("title", item.title).put("creator", item.creator)
        .put("license", item.license).put("licenseUrl", item.licenseUrl)
        .put("copyrighted", item.copyrighted).put("mediaUrl", item.mediaUrl).put("mime", item.mime)
        .put("discoveryOrigin", item.discoveryOrigin)

    internal fun fromJson(json: JSONObject): PageMedia? = runCatching {
        PageMedia(json.getString("pageUrl"), json.optString("title"), json.optString("creator"),
            json.optString("license"), json.optString("licenseUrl"), json.optString("copyrighted"),
            json.getString("mediaUrl"), json.optString("mime"),
            json.optString("discoveryOrigin").ifBlank { "cached_catalog" })
    }.getOrNull()

    /** Only positively identified training-compatible open licenses may enter training; unknown rights remain excluded. */
    internal fun isImageLicenseApprovedForTraining(decision: String): Boolean =
        decision == "permissive_metadata"

    internal data class DuplicateRightsHistoryResult(
        val history: JSONObject,
        val status: String,
        val recoveredThisRun: Boolean
    )

    /**
     * Attach newly verified asset-level rights to a previously learned SHA-256 hash.
     * This never rewrites historical learnedUnder evidence. If that record is absent,
     * the new grant is stored separately as recoveredRightsEvidence and is accepted
     * only after the same fail-closed license decision used by the training gate.
     */
    internal fun recordApprovedDuplicateRightsEvidence(
        priorHistory: JSONObject?,
        currentEvidence: JSONObject,
        maxDuplicateSources: Int = 20
    ): DuplicateRightsHistoryResult {
        require(currentEvidence.optString("scope") == "asset_level") {
            "Duplicate rights recovery requires exact asset-level evidence"
        }
        require(isImageLicenseApprovedForTraining(currentEvidence.optString("licenseDecision"))) {
            "Duplicate rights recovery requires an approved training license"
        }
        val history = priorHistory?.let { JSONObject(it.toString()) } ?: JSONObject()
        val learnedUnder = history.optJSONObject("learnedUnder")
        val recoveredBefore = history.optJSONObject("recoveredRightsEvidence")
        val recoveredThisRun = learnedUnder == null && recoveredBefore == null
        if (recoveredThisRun) {
            history.put("recoveredRightsEvidence", JSONObject(currentEvidence.toString()))
            history.put("recoveryMethod", "exact_sha256_match_with_approved_asset_level_rights")
        }
        val duplicateSources = history.optJSONArray("duplicateSources") ?: JSONArray()
        val mediaUrl = currentEvidence.optString("mediaUrl")
        val alreadyRecorded = (0 until duplicateSources.length()).any { index ->
            duplicateSources.optJSONObject(index)?.optString("mediaUrl") == mediaUrl
        }
        if (!alreadyRecorded && duplicateSources.length() < maxDuplicateSources.coerceAtLeast(1)) {
            duplicateSources.put(JSONObject(currentEvidence.toString()))
        }
        history.put("duplicateSources", duplicateSources)
        val status = when {
            learnedUnder != null -> "previously_learned_with_recorded_rights"
            recoveredBefore != null || recoveredThisRun -> "previously_learned_rights_recovered"
            else -> "previously_learned_legacy_rights_record_missing"
        }
        return DuplicateRightsHistoryResult(history, status, recoveredThisRun)
    }

    /** Conservative policy: only explicit terms that conflict with Zypher's intended use are permanently excluded. */
    internal data class LicenseEvidence(val name: String = "", val url: String = "")

    /** Read only rights explicitly attached to this exact image element. */
    internal fun extractImageElementRights(tag: String, mediaUrl: String): StructuredMedia? {
        if (mediaUrl.isBlank()) return null
        fun first(vararg names: String): String = names.firstNotNullOfOrNull { name ->
            attribute(tag, name).takeIf { it.isNotBlank() }
        }.orEmpty()
        return StructuredMedia(
            mediaUrl = mediaUrl,
            title = first("alt", "title"),
            creator = first("data-creator", "data-author", "author"),
            license = first("data-license", "license"),
            licenseUrl = first("data-license-url", "license-url"),
            copyrighted = first("data-copyrighted", "copyrighted")
        )
    }

    /** Page-wide rights are not safely attributable when a page contains several media items. */
    internal fun pageLicenseEvidenceForMedia(mediaCount: Int, license: String, licenseUrl: String): LicenseEvidence =
        if (mediaCount == 1) LicenseEvidence(license, licenseUrl) else LicenseEvidence()

    /**
     * Extract the explicit license shown in Wikimedia Commons' machine-readable
     * license template. A file page can expose og:image while leaving the rights
     * only in licensetpl_short/licensetpl_link markup, which otherwise became
     * review_open despite an explicit CC BY or CC0 grant.
     */
    internal fun extractWikimediaLicenseEvidence(pageUrl: String, html: String): LicenseEvidence {
        val uri = runCatching { URI(pageUrl) }.getOrNull() ?: return LicenseEvidence()
        if (!uri.host.equals("commons.wikimedia.org", ignoreCase = true)) return LicenseEvidence()
        val isFilePage = uri.path.startsWith("/wiki/File:", ignoreCase = true) ||
            (uri.path == "/w/index.php" && uri.rawQuery.orEmpty().contains("title=File:", ignoreCase = true))
        if (!isFilePage) return LicenseEvidence()

        val marker = Regex("""(?is)class\s*=\s*["'][^"']*\blicensetpl_short\b[^"']*["']""").find(html)
            ?: return LicenseEvidence()
        val tableStart = html.lastIndexOf("<table", marker.range.first, ignoreCase = true)
        val tableEnd = if (tableStart >= 0) html.indexOf("</table>", marker.range.last + 1, ignoreCase = true) else -1
        val block = if (tableStart >= 0 && tableEnd > marker.range.last) {
            html.substring(tableStart, tableEnd + "</table>".length)
        } else {
            html.substring(marker.range.first, (marker.range.last + 2400).coerceAtMost(html.length))
        }
        val shortTag = Regex("""(?is)<([a-z0-9]+)\b(?=[^>]*class\s*=\s*["'][^"']*\blicensetpl_short\b[^"']*["'])[^>]*>(.*?)</\1>""")
            .find(block)
        val name = shortTag?.groupValues?.getOrNull(2)?.let(::decodeHtml)
            ?.replace(Regex("<[^>]+>"), " ")?.replace(Regex("\\s+"), " ")?.trim().orEmpty()
        val link = Regex("""(?is)<a\b(?=[^>]*class\s*=\s*["'][^"']*\blicensetpl_link\b[^"']*["'])[^>]*href\s*=\s*["']([^"']+)["'][^>]*>""")
            .find(block)?.groupValues?.getOrNull(1).orEmpty()
        val safeLicenseUrl = link.takeIf {
            val licenseUri = runCatching { URI(it) }.getOrNull()
            licenseUri?.scheme.equals("https", true) &&
                licenseUri?.host.equals("creativecommons.org", true) &&
                (licenseUri?.path.orEmpty().startsWith("/licenses/by/") ||
                    licenseUri?.path.orEmpty().startsWith("/licenses/by-sa/") ||
                    licenseUri?.path.orEmpty().startsWith("/publicdomain/zero/") ||
                    licenseUri?.path.orEmpty().startsWith("/publicdomain/mark/"))
        }.orEmpty()
        return LicenseEvidence(name, safeLicenseUrl)
    }

    /** Read the selected license label from an arXiv HTML article version, as provenance only. */
    internal fun extractArxivArticleLicenseEvidence(pageUrl: String, html: String): LicenseEvidence {
        val uri = runCatching { URI(pageUrl) }.getOrNull() ?: return LicenseEvidence()
        if (!uri.scheme.equals("https", true) || !uri.host.equals("arxiv.org", true) ||
            !uri.path.startsWith("/html/")) return LicenseEvidence()
        val visibleText = decodeHtml(html
            .replace(Regex("""(?is)<script\b[^>]*>.*?</script>"""), " ")
            .replace(Regex("""(?is)<style\b[^>]*>.*?</style>"""), " ")
            .replace(Regex("""(?is)<[^>]+>"""), " "))
            .replace(Regex("""\s+"""), " ")
        val match = Regex("""(?i)\bLicense\s*:\s*(CC\s*BY(?:-SA)?\s*4\.0|CC0(?:\s*1\.0)?)\b""")
            .find(visibleText) ?: return LicenseEvidence()
        val label = match.groupValues[1].replace(Regex("""\s+"""), " ").uppercase(Locale.ROOT)
        val url = when {
            label.startsWith("CC BY-SA") -> "https://creativecommons.org/licenses/by-sa/4.0/"
            label.startsWith("CC BY") -> "https://creativecommons.org/licenses/by/4.0/"
            else -> "https://creativecommons.org/publicdomain/zero/1.0/"
        }
        return LicenseEvidence(label, url)
    }

    internal fun imageLicenseDecision(
        license: String,
        licenseUrl: String,
        copyrighted: String,
        usageTerms: String
    ): String {
        if (license.contains("figure rights unverified", ignoreCase = true)) return "review_open"
        val labelEvidence = listOf(license, usageTerms)
            .joinToString(" ").lowercase(Locale.ROOT).replace('_', '-')
        val allEvidence = listOf(license, licenseUrl, usageTerms)
            .joinToString(" ").lowercase(Locale.ROOT).replace('_', '-')
        val restricted = listOf(
            "all rights reserved", "non-commercial", "noncommercial", "by-nc",
            "no derivatives", "no-derivatives", "by-nd", "no ai training",
            "no machine learning", "not for ai training", "not for machine learning",
            "personal use only", "no redistribution", "proprietary"
        ).any { allEvidence.contains(it) }
        if (restricted) return "explicitly_restricted"

        val explicitCcBy = listOf(
            "cc by 1.0", "cc by 2.0", "cc by 2.5", "cc by 3.0", "cc by 4.0",
            "cc-by 1.0", "cc-by 2.0", "cc-by 2.5", "cc-by 3.0", "cc-by 4.0",
            "creative commons attribution 1.0", "creative commons attribution 2.0",
            "creative commons attribution 2.5", "creative commons attribution 3.0",
            "creative commons attribution 4.0", "attribution 4.0 international"
        ).any { labelEvidence.contains(it) }
        val explicitCcBySa = listOf(
            "cc by-sa 1.0", "cc by-sa 2.0", "cc by-sa 2.5", "cc by-sa 3.0", "cc by-sa 4.0",
            "cc-by-sa 1.0", "cc-by-sa 2.0", "cc-by-sa 2.5", "cc-by-sa 3.0", "cc-by-sa 4.0",
            "creative commons attribution-sharealike", "creative commons attribution share alike"
        ).any { labelEvidence.contains(it) }

        // A URL is evidence only when its actual HTTPS host and exact path are
        // canonical Creative Commons deeds. A lookalike URL must never grant clearance.
        val canonicalDeed = runCatching {
            val uri = URI(licenseUrl)
            if (!uri.scheme.equals("https", true) ||
                uri.host?.lowercase(Locale.ROOT) !in setOf("creativecommons.org", "www.creativecommons.org")) {
                ""
            } else {
                val path = uri.path.trimEnd('/').lowercase(Locale.ROOT)
                when {
                    Regex("^/licenses/by/(1\\.0|2\\.0|2\\.5|3\\.0|4\\.0)$").matches(path) -> "cc-by"
                    Regex("^/licenses/by-sa/(1\\.0|2\\.0|2\\.5|3\\.0|4\\.0)$").matches(path) -> "cc-by-sa"
                    path == "/publicdomain/zero/1.0" -> "cc0"
                    path == "/publicdomain/mark/1.0" -> "public-domain"
                    else -> ""
                }
            }
        }.getOrDefault("")

        val labelPermissive = listOf(
            "cc0", "cc0 1.0 universal", "public domain", "public domain mark 1.0"
        ).any { labelEvidence.contains(it) }
        if (explicitCcBy || explicitCcBySa || labelPermissive ||
            canonicalDeed in setOf("cc-by", "cc-by-sa", "cc0", "public-domain")) {
            return "permissive_metadata"
        }
        // A copyright marker by itself is not a license restriction. Keep it open for review.
        return "review_open"
    }

    private fun normalizeLicenseName(raw: String, licenseUrl: String): String {
        val value = decodeHtml(raw).replace(Regex("\\s+"), " ").trim()
        if (value.isNotBlank()) return value
        val uri = runCatching { URI(licenseUrl) }.getOrNull() ?: return ""
        val path = uri.path.trimEnd('/')
        return when {
            path.matches(Regex("/licenses/by/([1-4]\\.0|2\\.5)")) -> "CC BY " + path.substringAfterLast('/')
            path.matches(Regex("/licenses/by-sa/([1-4]\\.0|2\\.5)")) -> "CC BY-SA " + path.substringAfterLast('/')
            path == "/publicdomain/zero/1.0" -> "CC0 1.0"
            path == "/publicdomain/mark/1.0" -> "Public Domain"
            else -> ""
        }
    }

    private fun extractLinks(base: String, html: String): Set<String> {
        val links = linkedSetOf<String>()
        for (tag in Regex("(?is)<a\\b[^>]*>").findAll(html)) {
            val href = attribute(tag.value, "href")
            if (href.isBlank()) continue
            resolve(base, href)?.let { links += it }
        }
        return links
    }

    internal fun extractLicenseLink(html: String): String? {
        return Regex("(?is)<(?:link|a)\\b[^>]*>").findAll(html).firstNotNullOfOrNull { tag ->
            val rel = attribute(tag.value, "rel")
            if (rel.split(Regex("\\s+")).any { it.equals("license", true) }) attribute(tag.value, "href").takeIf { it.isNotBlank() }
            else null
        }
    }

    private fun meta(html: String, vararg names: String): String {
        val wanted = names.map { it.lowercase(Locale.ROOT) }.toSet()
        for (tag in Regex("(?is)<meta\\b[^>]*>").findAll(html)) {
            val key = attribute(tag.value, "property").ifBlank { attribute(tag.value, "name") }
                .ifBlank { attribute(tag.value, "itemprop") }.lowercase(Locale.ROOT)
            if (key in wanted) return attribute(tag.value, "content")
        }
        return ""
    }

    private fun attribute(tag: String, name: String): String {
        val pattern = Regex("(?is)\\b" + Regex.escape(name) + "\\s*=\\s*(?:\"([^\"]*)\"|'([^']*)'|([^\\s>]+))")
        val match = pattern.find(tag) ?: return ""
        return match.groupValues.drop(1).firstOrNull { it.isNotBlank() }.orEmpty()
    }

    private fun resolve(base: String, raw: String): String? = runCatching {
        val cleaned = decodeHtml(raw.trim())
        normalizePublicUrl(URI(base).resolve(cleaned).toString())
    }.getOrNull()

    internal fun normalizePublicUrl(raw: String): String? = runCatching {
        val uri = URI(raw.trim()).normalize()
        require(uri.scheme.equals("https", true) && !uri.host.isNullOrBlank())
        // Reject malformed concatenations such as host.comhttps:/download/... rather
        // than carrying a broken host through search and source diagnostics.
        require(uri.rawAuthority?.contains("https:", ignoreCase = true) != true)
        require(uri.rawUserInfo == null)
        // Keep already-escaped path/query octets intact. The multi-argument URI
        // constructor accepts decoded components and would turn '%' into '%25'.
        val authority = uri.rawAuthority.lowercase(Locale.ROOT)
            .let { if (uri.port == 443) it.removeSuffix(":443") else it }
        val path = uri.rawPath.ifEmpty { "/" }
        val query = uri.rawQuery?.let { "?$it" } ?: ""
        URI("https://$authority$path$query").toASCIIString()
    }.getOrNull()

    private fun requirePublicHost(host: String?) { resolvePublicAddresses(host) }

    internal fun robotsHttpStatusAllowsCrawl(statusCode: Int): Boolean =
        statusCode in 400..499 && statusCode != 429

    private fun parseRobotsRules(text: String): List<RobotsRule> {
        data class Group(val agents: MutableList<String> = mutableListOf(), val rules: MutableList<RobotsRule> = mutableListOf())
        val groups = mutableListOf<Group>()
        var current: Group? = null
        for (raw in text.lineSequence()) {
            val line = raw.substringBefore("#").trim()
            if (line.isBlank() || !line.contains(":")) continue
            val key = line.substringBefore(":").trim().lowercase(Locale.ROOT)
            val value = line.substringAfter(":").trim()
            if (key == "user-agent") {
                if (current == null || current!!.rules.isNotEmpty()) {
                    current = Group()
                    groups += current!!
                }
                current!!.agents += value.lowercase(Locale.ROOT)
            } else if (key == "allow" || key == "disallow") {
                if (current != null && value.isNotEmpty()) {
                    val specificity = value.replace("*", "").removeSuffix("$").length
                    current!!.rules += RobotsRule(key == "allow", value, specificity)
                }
            }
        }
        val agent = CONTACT_AGENT.substringBefore('/').lowercase(Locale.ROOT)
        val matching = groups.filter { group -> group.agents.any { it == "*" || agent.startsWith(it) } }
        val specificity = matching.flatMap { it.agents }.filter { it != "*" && agent.startsWith(it) }.maxOfOrNull { it.length }
        val selected = if (specificity == null) matching.filter { "*" in it.agents }
            else matching.filter { group -> group.agents.any { it != "*" && agent.startsWith(it) && it.length == specificity } }
        return selected.flatMap { it.rules }
    }

    private fun robotsRuleMatches(pattern: String, path: String): Boolean {
        val anchored = pattern.endsWith("$")
        val body = if (anchored) pattern.dropLast(1) else pattern
        val regex = Regex("^" + body.split("*").joinToString(".*") { Regex.escape(it) } + if (anchored) "$" else ".*$")
        return regex.matches(path)
    }

    fun isAllowedByRobots(address: String, shouldStop: () -> Boolean = { Thread.currentThread().isInterrupted }): Boolean {
        if (shouldStop()) throw InterruptedException("Robots-Prüfung wurde gestoppt.")
        val uri = URI(address)
        val origin = URI(uri.scheme, null, uri.host, uri.port, null, null, null).toASCIIString()
        val rules = robotsCache[origin] ?: run {
            val loaded = try { parseRobotsRules(fetchText("$origin/robots.txt", checkRobots = false, shouldStop = shouldStop).orEmpty()) }
            catch (error: Throwable) {
                if (error is InterruptedException || shouldStop()) throw error
                val status = Regex("HTTP (\\d{3})", RegexOption.IGNORE_CASE)
                    .find(error.message.orEmpty())?.groupValues?.getOrNull(1)?.toIntOrNull()
                if (status != null && robotsHttpStatusAllowsCrawl(status)) emptyList()
                else listOf(RobotsRule(allow = false, pattern = "/", specificity = 1))
            }
            robotsCache.putIfAbsent(origin, loaded) ?: loaded
        }
        if (shouldStop()) throw InterruptedException("Robots-Prüfung wurde gestoppt.")
        val path = uri.rawPath.ifBlank { "/" } + (uri.rawQuery?.let { "?$it" } ?: "")
        val matching = rules.filter { robotsRuleMatches(it.pattern, path) }
        val best = matching.maxOfOrNull { it.specificity } ?: return true
        return matching.filter { it.specificity == best }.any { it.allow }
    }
    private fun fetchText(rawUrl: String, checkRobots: Boolean = true, shouldStop: () -> Boolean = { Thread.currentThread().isInterrupted }): String? {
        var current = normalizePublicUrl(rawUrl) ?: throw IllegalArgumentException("Nur öffentliche HTTPS-Seiten sind erlaubt.")
        var redirects = 0
        var timeoutRetries = 0
        while (true) {
            if (shouldStop()) throw InterruptedException("Öffentlicher Webabruf wurde gestoppt.")
            if (checkRobots && !isAllowedByRobots(current, shouldStop)) throw IllegalStateException("robots.txt verbietet den Abruf dieser URL: " + current.take(180))
            val uri = URI(current)
            val connection = newPinnedConnection(current, 8_000, 12_000).apply {
                instanceFollowRedirects = false
                requestMethod = "GET"
                setRequestProperty("User-Agent", CONTACT_AGENT)
                if (uri.host.equals("api.artic.edu", true)) {
                    setRequestProperty("AIC-User-Agent", "ZAIpher AI (https://github.com/mervaagaogluuu-crypto/Zypher-Ai)")
                }
                setRequestProperty("Accept", "application/json,text/html,application/xhtml+xml,application/xml;q=0.9")
                setRequestProperty("Accept-Encoding", "identity")
            }
            trackActiveConnection(connection)
            try {
                if (shouldStop()) throw InterruptedException("Öffentlicher Webabruf wurde gestoppt.")
                val code = connection.responseCode
                if (code in setOf(301, 302, 303, 307, 308)) {
                    val location = connection.getHeaderField("Location")
                    if (location.isNullOrBlank() || redirects++ >= 5) throw IllegalStateException("Ungültige oder zu lange HTTP-Weiterleitung.")
                    current = normalizePublicUrl(uri.resolve(location).toString()) ?: throw IllegalStateException("Unsichere Weiterleitungsadresse wurde blockiert.")
                    continue
                }
                if (code in setOf(429, 503)) throw IllegalStateException("HTTP $code · Quelle hat Zypher gedrosselt.")
                if (code == 404 || code == 410) return null
                if (code !in 200..299) throw IllegalStateException("HTTP $code")
                val mime = connection.contentType.orEmpty().lowercase(Locale.ROOT)
                if (mime.isNotBlank() && !(mime.contains("html") || mime.contains("xml") || mime.contains("json") || mime.startsWith("text/"))) return null
                // Parse a bounded prefix instead of discarding an otherwise useful page
                // solely because its declared or streamed body exceeds the parser budget.
                // The connection is still closed immediately after MAX_PAGE_BYTES.
                val output = ByteArrayOutputStream(32_768)
                connection.inputStream.use { input ->
                    val buffer = ByteArray(8192)
                    while (output.size() < MAX_PAGE_BYTES) {
                        if (shouldStop()) throw InterruptedException("Öffentlicher Webabruf wurde gestoppt.")
                        val count = input.read(buffer)
                        if (count < 0) break
                        val writable = minOf(count, MAX_PAGE_BYTES - output.size())
                        if (writable > 0) output.write(buffer, 0, writable)
                        if (writable < count) break
                    }
                }
                return output.toString("UTF-8")
            } catch (error: java.net.SocketTimeoutException) {
                // A single transient origin timeout must not retire an otherwise useful page.
                // Keep retries bounded so slow hosts cannot consume the complete learning run.
                if (timeoutRetries >= 1 || shouldStop()) throw error
                timeoutRetries++
                try {
                    Thread.sleep(750L)
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                    throw InterruptedException("Öffentlicher Webabruf wurde während der Timeout-Wiederholung gestoppt.")
                }
                continue
            } finally {
                untrackActiveConnection(connection)
                connection.disconnect()
            }
        }
    }

    private fun writeAtomic(file: File, value: String) {
        val atomic = AtomicFile(file)
        var stream: java.io.FileOutputStream? = null
        try {
            stream = atomic.startWrite()
            stream.write(value.toByteArray(StandardCharsets.UTF_8))
            atomic.finishWrite(stream)
        } catch (error: Throwable) {
            if (stream != null) atomic.failWrite(stream)
            throw error
        }
    }

    private fun positiveId(value: String): Long {
        val hex = sha256(value).take(15)
        return hex.toLong(16).coerceAtLeast(1L)
    }

    private fun sha256(value: String): String = MessageDigest.getInstance("SHA-256")
        .digest(value.toByteArray(StandardCharsets.UTF_8)).joinToString("") { "%02x".format(it) }

    private fun decodeHtml(value: String): String = value
        .replace("&amp;", "&").replace("&quot;", "\"").replace("&#39;", "'")
        .replace("&lt;", "<").replace("&gt;", ">").replace("&nbsp;", " ")
        .trim()

}
