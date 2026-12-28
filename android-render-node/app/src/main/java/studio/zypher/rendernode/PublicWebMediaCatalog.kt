package studio.zypher.rendernode

import android.util.AtomicFile
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.URI
import java.net.URL
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/**
 * Provider-neutral public-web media discovery.
 *
 * The user supplies arbitrary public HTTPS search/catalog pages as bootstrap URLs.
 * Zypher follows ordinary links, extracts openly declared media metadata and keeps
 * a durable frontier. No provider, topic, or platform is privileged by the app.
 * Unknown/ambiguous licenses are never admitted to the training queue.
 */
internal object PublicWebMediaCatalog {
    data class Discovery<T>(
        val candidates: List<T>,
        val pagesVisited: Int,
        val linksQueued: Int,
        val remainingFrontier: Int,
        val errors: List<String>,
        val bootstrapRequired: Boolean,
        val rateLimited: Boolean
    )

    private data class PageMedia(
        val pageUrl: String,
        val title: String,
        val creator: String,
        val license: String,
        val licenseUrl: String,
        val copyrighted: String,
        val mediaUrl: String,
        val mime: String
    )

    private data class CrawlResult(
        val items: List<PageMedia>,
        val pagesVisited: Int,
        val linksQueued: Int,
        val remainingFrontier: Int,
        val errors: List<String>,
        val bootstrapRequired: Boolean,
        val rateLimited: Boolean
    )

    private const val MAX_PAGE_BYTES = 1_500_000
    private const val MAX_FRONTIER = 5_000
    private const val MAX_LINKS_PER_PAGE = 500
    private const val CONTACT_AGENT = "ZypherAI/1.39 (Android; provider-neutral public web discovery; https://github.com/mervaagaogluuu-crypto/Zypher-Ai/issues)"
    private val activeConnections = ConcurrentHashMap.newKeySet<HttpURLConnection>()
    private val robotsCache = ConcurrentHashMap<String, List<String>>()

    fun saveSeeds(filesDir: File, raw: String): Int {
        val seeds = raw.lineSequence().map { it.trim() }.filter { it.isNotBlank() }
            .map { normalizePublicUrl(it) ?: throw IllegalArgumentException("Ungültige Start-URL: $it. Erlaubt sind öffentliche HTTPS-URLs ohne Zugangsdaten.") }
            .distinct().take(50).toList()
        val directory = File(filesDir, "zypher-sources").apply { mkdirs() }
        val file = File(directory, "start-urls.txt")
        val atomic = AtomicFile(file)
        var stream: java.io.FileOutputStream? = null
        try {
            stream = atomic.startWrite()
            stream.write(seeds.joinToString("\n").toByteArray(StandardCharsets.UTF_8))
            atomic.finishWrite(stream)
        } catch (error: Throwable) {
            if (stream != null) atomic.failWrite(stream)
            throw error
        }
        return seeds.size
    }

    fun loadSeeds(filesDir: File): List<String> {
        val file = File(filesDir, "zypher-sources/start-urls.txt")
        if (!file.isFile) return emptyList()
        return file.readLines(StandardCharsets.UTF_8).mapNotNull(::normalizePublicUrl).distinct().take(50)
    }

    fun cancelActiveRequests() {
        activeConnections.toList().forEach { runCatching { it.disconnect() } }
        activeConnections.clear()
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
        shouldStop: () -> Boolean = { false }
    ): HttpURLConnection {
        var current = normalizePublicUrl(rawUrl)
            ?: throw IllegalArgumentException("Nur öffentliche HTTPS-Medienadressen ohne Zugangsdaten sind erlaubt.")
        var redirects = 0
        var retries = 0
        while (true) {
            if (shouldStop()) throw InterruptedException("Öffentlicher Medienabruf wurde gestoppt.")
            val uri = URI(current)
            requirePublicHost(uri.host)
            val connection = (URL(current).openConnection() as HttpURLConnection).apply {
                connectTimeout = connectTimeoutMs
                readTimeout = readTimeoutMs
                instanceFollowRedirects = false
                requestMethod = "GET"
                setRequestProperty("User-Agent", CONTACT_AGENT)
                setRequestProperty("Accept", "image/*,video/*,text/html,application/xhtml+xml,*/*;q=0.5")
            }
            activeConnections += connection
            onConnection(connection)
            val code = try { connection.responseCode } catch (error: Throwable) {
                activeConnections.remove(connection)
                onConnection(null)
                connection.disconnect()
                throw error
            }
            if (code in setOf(301, 302, 303, 307, 308)) {
                val location = connection.getHeaderField("Location")
                activeConnections.remove(connection)
                onConnection(null)
                connection.disconnect()
                if (location.isNullOrBlank()) throw IllegalStateException("Weiterleitung ohne Location-Header.")
                if (redirects++ >= 5) throw IllegalStateException("Zu viele Weiterleitungen beim Medienabruf.")
                current = normalizePublicUrl(uri.resolve(location).toString())
                    ?: throw IllegalStateException("Unsichere oder nicht öffentliche Weiterleitungsadresse wurde blockiert.")
                continue
            }
            if (code in setOf(429, 503) && retries < 3) {
                val retryAfter = connection.getHeaderField("Retry-After")?.trim()?.toLongOrNull()
                val waitSeconds = (retryAfter ?: (2L shl retries)).coerceIn(2L, 30L)
                activeConnections.remove(connection)
                onConnection(null)
                connection.disconnect()
                retries++
                try {
                    Thread.sleep(waitSeconds * 1_000L)
                } catch (interrupted: InterruptedException) {
                    Thread.currentThread().interrupt()
                    throw interrupted
                }
                continue
            }
            return connection
        }
    }

    fun discoverImages(filesDir: File, maxCandidates: Int = 500): Discovery<JSONObject> {
        val crawl = crawl(filesDir, "images", pageBudget = 30, maxCandidates = maxCandidates.coerceIn(1, 1000), mediaKind = "image")
        return Discovery(crawl.items.map(::toImagePage), crawl.pagesVisited, crawl.linksQueued,
            crawl.remainingFrontier, crawl.errors, crawl.bootstrapRequired, crawl.rateLimited)
    }

    fun discoverVideos(filesDir: File, pageBudget: Int, maxFileBytes: Long): Discovery<WebVideoCatalog.Candidate> {
        val crawl = crawl(filesDir, "videos", pageBudget = pageBudget.coerceIn(1, 30),
            maxCandidates = 500, mediaKind = "video")
        val candidates = crawl.items.mapNotNull { item ->
            if (!isReusableLicense(item.license, item.licenseUrl, item.creator, item.copyrighted)) return@mapNotNull null
            val id = "web:" + sha256(item.mediaUrl).take(32)
            WebVideoCatalog.Candidate(
                id = id,
                title = item.title.ifBlank { item.mediaUrl.substringAfterLast('/').ifBlank { "Public video" } },
                mediaUrl = item.mediaUrl,
                sourcePage = item.pageUrl,
                creator = item.creator,
                license = item.license,
                source = "Public web",
                sizeBytes = 0L,
                licenseUrl = item.licenseUrl,
                attribution = item.creator
            )
        }.distinctBy { it.mediaUrl }.take(500)
        return Discovery(candidates, crawl.pagesVisited, crawl.linksQueued, crawl.remainingFrontier,
            crawl.errors, crawl.bootstrapRequired, crawl.rateLimited)
    }

    private fun crawl(
        filesDir: File,
        kind: String,
        pageBudget: Int,
        maxCandidates: Int,
        mediaKind: String
    ): CrawlResult {
        val root = File(filesDir, "zypher-sources").apply { mkdirs() }
        val frontierFile = File(root, "$kind-frontier.json")
        val stateFile = File(root, "$kind-state.json")
        val catalogFile = File(root, "$kind-catalog.json")
        val frontier = linkedSetOf<String>()
        runCatching {
            val saved = JSONArray(frontierFile.readText(StandardCharsets.UTF_8))
            for (index in 0 until saved.length()) normalizePublicUrl(saved.optString(index))?.let { frontier += it }
        }
        if (frontier.isEmpty()) frontier.addAll(loadSeeds(filesDir))
        val visited = linkedSetOf<String>()
        runCatching {
            val saved = JSONArray(stateFile.readText(StandardCharsets.UTF_8))
            for (index in 0 until saved.length()) saved.optString(index).takeIf { it.isNotBlank() }?.let { visited += it }
        }
        val batch = frontier.filter { it !in visited }.take(pageBudget)
        val bootstrapRequired = batch.isEmpty() && frontier.isEmpty()
        val errors = mutableListOf<String>()
        val found = linkedMapOf<String, PageMedia>()
        if (catalogFile.isFile) runCatching {
            val saved = JSONArray(catalogFile.readText(StandardCharsets.UTF_8))
            for (index in 0 until saved.length()) {
                val item = saved.optJSONObject(index) ?: continue
                val media = fromJson(item) ?: continue
                found[media.mediaUrl] = media
            }
        }
        var linksQueued = 0
        var pagesVisited = 0
        var rateLimited = false
        for (pageUrl in batch) {
            if (found.size >= maxCandidates) break
            if (!robotsAllowed(pageUrl)) {
                visited += pageUrl
                continue
            }
            try {
                val html = fetchText(pageUrl)
                if (html == null) {
                    visited += pageUrl
                    continue
                }
                visited += pageUrl
                pagesVisited++
                val pageItems = extractMedia(pageUrl, html, mediaKind)
                for (item in pageItems) {
                    if (isReusableLicense(item.license, item.licenseUrl, item.creator, item.copyrighted)) {
                        found.putIfAbsent(item.mediaUrl, item)
                        if (found.size >= maxCandidates) break
                    }
                }
                for (link in extractLinks(pageUrl, html)) {
                    if (link !in visited && frontier.size < MAX_FRONTIER && frontier.add(link)) linksQueued++
                }
            } catch (error: Throwable) {
                val message = (error.message ?: error.javaClass.simpleName).take(240)
                errors += "$pageUrl: $message"
                if (message.contains("HTTP 429") || message.contains("HTTP 503") || message.contains("gedrosselt")) {
                    rateLimited = true
                    break
                }
            }
        }
        val remaining = frontier.filter { it !in visited }.distinct().take(MAX_FRONTIER)
        writeAtomic(frontierFile, JSONArray().apply { remaining.forEach { put(it) } }.toString())
        writeAtomic(stateFile, JSONArray().apply { visited.toList().takeLast(10_000).forEach { put(it) } }.toString())
        writeAtomic(catalogFile, JSONArray().apply { found.values.forEach { put(toJson(it)) } }.toString(2))
        return CrawlResult(found.values.toList(), pagesVisited, linksQueued, remaining.size,
            errors, bootstrapRequired, rateLimited)
    }

    private fun extractMedia(pageUrl: String, html: String, kind: String): List<PageMedia> {
        val title = meta(html, "og:title", "twitter:title", "title")
            .ifBlank { Regex("(?is)<title[^>]*>(.*?)</title>").find(html)?.groupValues?.get(1).orEmpty() }
            .let(::decodeHtml).replace(Regex("<[^>]+>"), " ").replace(Regex("\\s+"), " ").trim().take(400)
        val creator = meta(html, "author", "dc.creator", "article:author", "creator").let(::decodeHtml).take(500)
        val copyright = meta(html, "copyrighted", "dc.rights.copyrighted").let(::decodeHtml)
        val licenseMeta = meta(html, "license", "dc.rights", "rights", "copyright")
        val licenseLink = Regex("(?is)<link\\b[^>]*>").findAll(html).firstNotNullOfOrNull { tag ->
            val rel = attribute(tag.value, "rel")
            if (rel.split(Regex("\\s+")).any { it.equals("license", true) }) attribute(tag.value, "href") else null
        }.orEmpty()
        val licenseUrl = resolve(pageUrl, licenseLink).orEmpty()
        val license = normalizeLicenseName(licenseMeta, licenseUrl)
        val mediaUrls = linkedSetOf<Pair<String, String>>()
        if (kind == "image") {
            for (tag in Regex("(?is)<(?:img|source)\\b[^>]*>").findAll(html)) {
                val value = attribute(tag.value, "src").ifBlank { attribute(tag.value, "data-src") }
                if (value.isNotBlank()) mediaUrls += value to "image"
                val srcset = attribute(tag.value, "srcset")
                srcset.split(',').map { it.trim().substringBefore(' ') }.filter { it.isNotBlank() }.forEach { mediaUrls += it to "image" }
            }
            for (key in listOf("og:image", "og:image:url", "twitter:image", "image_src")) {
                val value = meta(html, key)
                if (value.isNotBlank()) mediaUrls += value to "image"
            }
        } else {
            for (tag in Regex("(?is)<(?:video|source)\\b[^>]*>").findAll(html)) {
                val value = attribute(tag.value, "src")
                if (value.isNotBlank()) mediaUrls += value to "video"
            }
            for (key in listOf("og:video", "og:video:url", "twitter:player:stream")) {
                val value = meta(html, key)
                if (value.isNotBlank()) mediaUrls += value to "video"
            }
            for (tag in Regex("(?is)<a\\b[^>]*>").findAll(html).take(MAX_LINKS_PER_PAGE)) {
                val href = attribute(tag.value, "href")
                if (href.substringBefore('?').substringAfterLast('.').lowercase(Locale.ROOT) in setOf("mp4", "webm", "ogv", "ogg", "mov", "m4v")) {
                    mediaUrls += href to "video"
                }
            }
        }
        return mediaUrls.mapNotNull { (raw, _) ->
            val mediaUrl = resolve(pageUrl, raw) ?: return@mapNotNull null
            if (!isPublicHttpsUrl(mediaUrl)) return@mapNotNull null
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
                else -> if (kind == "image") "image/unknown" else "video/unknown"
            }
            PageMedia(pageUrl, title, creator, license, licenseUrl,
                copyright.ifBlank { if (license.contains("PUBLIC DOMAIN", true)) "False" else "" },
                mediaUrl, mime)
        }
    }

    private fun toImagePage(item: PageMedia): JSONObject {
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
            .put("extmetadata", ext)
        return JSONObject()
            .put("pageid", positiveId(item.mediaUrl))
            .put("title", item.title.ifBlank { item.mediaUrl.substringAfterLast('/') })
            .put("sourcePage", item.pageUrl)
            .put("imageinfo", JSONArray().put(info))
    }

    private fun toJson(item: PageMedia): JSONObject = JSONObject()
        .put("pageUrl", item.pageUrl).put("title", item.title).put("creator", item.creator)
        .put("license", item.license).put("licenseUrl", item.licenseUrl)
        .put("copyrighted", item.copyrighted).put("mediaUrl", item.mediaUrl).put("mime", item.mime)

    private fun fromJson(json: JSONObject): PageMedia? = runCatching {
        PageMedia(json.getString("pageUrl"), json.optString("title"), json.optString("creator"),
            json.optString("license"), json.optString("licenseUrl"), json.optString("copyrighted"),
            json.getString("mediaUrl"), json.optString("mime"))
    }.getOrNull()

    private fun isReusableLicense(name: String, rawUrl: String, creator: String, copyrighted: String): Boolean {
        val normalized = name.uppercase(Locale.ROOT).replace('−', '-').replace('–', '-').replace(Regex("\\s+"), " ").trim()
        if (normalized.isBlank() || normalized.contains("-NC") || normalized.contains("NON-COMMERCIAL") ||
            normalized.contains("-ND") || normalized.contains("NO DERIVATIVES")) return false
        val uri = runCatching { URI(rawUrl) }.getOrNull() ?: return false
        if (!uri.scheme.equals("https", true) || !uri.host.equals("creativecommons.org", true)) return false
        val path = uri.path.trimEnd('/')
        val version = Regex("^CC BY(?:-SA)? (1\\.0|2\\.0|2\\.5|3\\.0|4\\.0)$").matchEntire(normalized)?.groupValues?.get(1)
        val cc0 = normalized.startsWith("CC0") && path == "/publicdomain/zero/1.0"
        val bySa = normalized.startsWith("CC BY-SA") && version != null && path == "/licenses/by-sa/$version"
        val by = normalized.startsWith("CC BY") && !normalized.startsWith("CC BY-SA") &&
            version != null && path == "/licenses/by/$version"
        val publicDomain = normalized.contains("PUBLIC DOMAIN") && copyrighted.equals("False", true)
        return (cc0 || bySa || by || publicDomain) && (!normalized.startsWith("CC BY") || creator.isNotBlank())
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
        for (tag in Regex("(?is)<a\\b[^>]*>").findAll(html).take(MAX_LINKS_PER_PAGE)) {
            val href = attribute(tag.value, "href")
            if (href.isBlank()) continue
            resolve(base, href)?.let { links += it }
        }
        return links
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

    private fun normalizePublicUrl(raw: String): String? = runCatching {
        val uri = URI(raw.trim()).normalize()
        require(uri.scheme.equals("https", true) && !uri.host.isNullOrBlank())
        require(uri.rawUserInfo == null)
        URI("https", null, uri.host.lowercase(Locale.ROOT), uri.port, uri.path, uri.query, null).toASCIIString()
    }.getOrNull()

    private fun requirePublicHost(host: String?) {
        require(!host.isNullOrBlank()) { "Öffentliche URL ohne Host." }
        val addresses = InetAddress.getAllByName(host)
        require(addresses.isNotEmpty() && addresses.all {
            !it.isAnyLocalAddress && !it.isLoopbackAddress && !it.isLinkLocalAddress &&
                !it.isSiteLocalAddress && !it.isMulticastAddress
        }) { "Private oder lokale Netzwerkziele sind blockiert." }
    }

    private fun robotsAllowed(address: String): Boolean {
        val uri = URI(address)
        // robots.txt policy is scoped to the origin, including non-default ports.
        val origin = URI(uri.scheme, null, uri.host, uri.port, null, null, null).toASCIIString()
        val rules = robotsCache.computeIfAbsent(origin) {
            val robots = runCatching { fetchText("$origin/robots.txt", checkRobots = false).orEmpty() }.getOrDefault("")
            robots.lineSequence().map { it.substringBefore("#").trim() }
                .filter { it.startsWith("Disallow:", true) }
                .map { it.substringAfter(":").trim() }.filter { it.isNotBlank() }.toList()
        }
        val path = uri.rawPath.ifBlank { "/" } + (uri.rawQuery?.let { "?$it" } ?: "")
        return rules.none { it == "/" || path.startsWith(it) }
    }

    private fun fetchText(rawUrl: String, checkRobots: Boolean = true): String? {
        var current = normalizePublicUrl(rawUrl) ?: throw IllegalArgumentException("Nur öffentliche HTTPS-Seiten sind erlaubt.")
        var redirects = 0
        var retries = 0
        while (true) {
            val uri = URI(current)
            requirePublicHost(uri.host)
            val connection = (URL(current).openConnection() as HttpURLConnection).apply {
                connectTimeout = 8_000
                readTimeout = 12_000
                instanceFollowRedirects = false
                requestMethod = "GET"
                setRequestProperty("User-Agent", CONTACT_AGENT)
                setRequestProperty("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9")
                setRequestProperty("Accept-Encoding", "identity")
            }
            activeConnections += connection
            try {
                val code = connection.responseCode
                if (code in setOf(301, 302, 303, 307, 308)) {
                    val location = connection.getHeaderField("Location")
                    if (location.isNullOrBlank() || redirects++ >= 5) throw IllegalStateException("Ungültige oder zu lange HTTP-Weiterleitung.")
                    current = normalizePublicUrl(uri.resolve(location).toString())
                        ?: throw IllegalStateException("Unsichere Weiterleitungsadresse wurde blockiert.")
                    continue
                }
                if (code in setOf(429, 503) && retries < 3) {
                    val retryAfter = connection.getHeaderField("Retry-After")?.trim()?.toLongOrNull()
                    val waitSeconds = (retryAfter ?: (2L shl retries)).coerceIn(2L, 30L)
                    retries++
                    Thread.sleep(waitSeconds * 1_000L)
                    continue
                }
                if (code == 404 || code == 410) return null
                if (code in setOf(429, 503)) throw IllegalStateException("HTTP $code · Quelle hat Zypher gedrosselt.")
                if (code !in 200..299) throw IllegalStateException("HTTP $code")
                val mime = connection.contentType.orEmpty().lowercase(Locale.ROOT)
                if (mime.isNotBlank() && !(mime.contains("html") || mime.contains("xml") || mime.startsWith("text/"))) return null
                if (connection.contentLengthLong > MAX_PAGE_BYTES) throw IllegalStateException("Webseite überschreitet das Größenlimit.")
                val output = ByteArrayOutputStream()
                connection.inputStream.use { input ->
                    val buffer = ByteArray(8192)
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        if (output.size() + count > MAX_PAGE_BYTES) throw IllegalStateException("Webseite überschreitet das Größenlimit.")
                        output.write(buffer, 0, count)
                    }
                }
                return output.toString("UTF-8")
            } finally {
                activeConnections.remove(connection)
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
