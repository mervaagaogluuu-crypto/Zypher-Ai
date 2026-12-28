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
 * The user supplies arbitrary public HTTPS search/catalog pages as bootstrap URLs.
 * Zypher follows ordinary links, extracts openly declared media metadata and keeps
 * a durable frontier. No provider, topic, or platform is privileged by the app.
 * License metadata is retained for provenance but never gates public media discovery.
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
        val rateLimited: Boolean
    )

    private data class RobotsRule(val allow: Boolean, val pattern: String, val specificity: Int)

    private const val MAX_PAGE_BYTES = 1_500_000
    private const val MAX_FRONTIER = 5_000
    private const val MAX_LINKS_PER_PAGE = 500
    private const val CONTACT_AGENT = "ZypherAI/1.39 (Android; provider-neutral public web discovery; https://github.com/mervaagaogluuu-crypto/Zypher-Ai/issues)"
    private val activeConnections = ConcurrentHashMap.newKeySet<HttpURLConnection>()
    private val robotsCache = ConcurrentHashMap<String, List<RobotsRule>>()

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

    /**
     * Reuse URLs already discovered by the independent research crawler when no
     * user-managed media seeds exist. This is a dynamic hand-off from Zypher's
     * own persisted public-web graph, not a hardcoded provider or topic list.
     */
    private fun loadSiblingMediaBootstrapSeeds(filesDir: File, kind: String): List<String> {
        val siblingKind = if (kind == "images") "videos" else "images"
        val root = File(filesDir, "zypher-sources")
        val urls = linkedSetOf<String>()
        val catalog = File(root, "${'
        val researchRoot = File(filesDir, "zypher-research")
        val urls = linkedSetOf<String>()
        val catalogFile = File(researchRoot, "research-catalog.json")
        if (catalogFile.isFile) runCatching {
            val candidates = JSONObject(catalogFile.readText(StandardCharsets.UTF_8))
                .optJSONArray("candidates") ?: JSONArray()
            for (index in 0 until candidates.length()) {
                val item = candidates.optJSONObject(index) ?: continue
                normalizePublicUrl(item.optString("url"))?.let { urls += it }
                if (urls.size >= 50) break
            }
        }
        val frontierFile = File(researchRoot, "discovery-frontier.json")
        if (urls.size < 50 && frontierFile.isFile) runCatching {
            val frontier = JSONArray(frontierFile.readText(StandardCharsets.UTF_8))
            for (index in 0 until frontier.length()) {
                normalizePublicUrl(frontier.optString(index))?.let { urls += it }
                if (urls.size >= 50) break
            }
        }
        return urls.toList()
    }

    fun cancelActiveRequests() {
        activeConnections.toList().forEach { runCatching { it.disconnect() } }
        activeConnections.clear()
    }

    fun disconnectPublicConnection(connection: HttpURLConnection) {
        activeConnections.remove(connection)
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
            if (!isAllowedByRobots(current)) {
                throw IllegalStateException("robots.txt verbietet den Abruf dieser URL: " + current.take(180))
            }
            val uri = URI(current)
            val connection = newPinnedConnection(current, connectTimeoutMs, readTimeoutMs).apply {
                instanceFollowRedirects = false
                this.requestMethod = requestMethod
                setRequestProperty("User-Agent", CONTACT_AGENT)
                setRequestProperty("Accept", "image/*,video/*,text/html,application/xhtml+xml,*/*;q=0.5")
                setRequestProperty("Accept-Encoding", "identity")
                requestHeaders.forEach { (name, value) -> setRequestProperty(name, value) }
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
                val retryAfterMs = retryAfterDelayMs(connection.getHeaderField("Retry-After"))
                val waitMs = (retryAfterMs ?: ((2L shl retries) * 1_000L)).coerceIn(2_000L, 300_000L)
                activeConnections.remove(connection)
                onConnection(null)
                connection.disconnect()
                retries++
                try { Thread.sleep(waitMs) } catch (interrupted: InterruptedException) {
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


    fun discoverImages(filesDir: File, maxCandidates: Int = 500): Discovery<JSONObject> {
        val crawl = crawl(filesDir, "images", pageBudget = 30, maxCandidates = maxCandidates.coerceIn(1, 1000), mediaKind = "image")
        val candidates = crawl.items.filter { isAllowedByRobots(it.mediaUrl) }
        return Discovery(candidates.map(::toImagePage), crawl.pagesVisited, crawl.linksQueued,
            crawl.remainingFrontier, crawl.errors, crawl.bootstrapRequired, crawl.rateLimited)
    }

    fun discoverVideos(filesDir: File, pageBudget: Int, maxFileBytes: Long): Discovery<WebVideoCatalog.Candidate> {
        val crawl = crawl(filesDir, "videos", pageBudget = pageBudget.coerceIn(1, 30),
            maxCandidates = 500, mediaKind = "video")
        val sizeErrors = mutableListOf<String>()
        val candidates = crawl.items.mapNotNull { item ->
            if (!isAllowedByRobots(item.mediaUrl)) return@mapNotNull null
            val size = probeMediaSize(item.mediaUrl, maxFileBytes.coerceAtLeast(1L))
            if (size == null) {
                sizeErrors += "Videogröße konnte nicht sicher geprüft werden: " + item.mediaUrl.take(180)
                return@mapNotNull null
            }
            val id = "web:" + sha256(item.mediaUrl).take(32)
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
        }.distinctBy { it.mediaUrl }.take(500)
        return Discovery(candidates, crawl.pagesVisited, crawl.linksQueued, crawl.remainingFrontier,
            crawl.errors + sizeErrors.take(100), crawl.bootstrapRequired, crawl.rateLimited)
    }

    private fun probeMediaSize(url: String, maxBytes: Long): Long? {
        var connection: HttpURLConnection? = null
        try {
            connection = openPublicConnection(url, 8_000, 12_000, requestMethod = "HEAD")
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
            connection = openPublicConnection(url, 8_000, 12_000, requestHeaders = mapOf("Range" to "bytes=0-0"))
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
        maxCandidates: Int,
        mediaKind: String
    ): CrawlResult {
        val root = File(filesDir, "zypher-sources").apply { mkdirs() }
        val frontierFile = File(root, "$kind-frontier.json")
        // Re-crawl previously visited pages because earlier versions discarded
        // media whose license was missing or outside a restrictive allowlist.
        // Keep the durable frontier, but isolate visit/catalog state for this policy.
        val stateFile = File(root, "$kind-state-v2.json")
        val catalogFile = File(root, "$kind-catalog-v2.json")
        val frontier = linkedSetOf<String>()
        runCatching {
            val saved = JSONArray(frontierFile.readText(StandardCharsets.UTF_8))
            for (index in 0 until saved.length()) normalizePublicUrl(saved.optString(index))?.let { frontier += it }
        }
        if (frontier.isEmpty()) {
            frontier.addAll(loadSeeds(filesDir))
            // A completed research run may already have discovered useful public
            // HTTPS pages. Let image/video crawling continue from that graph rather
            // than requiring a second, manually configured bootstrap list.
            if (frontier.isEmpty()) frontier.addAll(loadResearchBootstrapSeeds(filesDir))
            // Reuse public source pages discovered by the sibling media crawler.
            if (frontier.isEmpty()) frontier.addAll(loadSiblingMediaBootstrapSeeds(filesDir, kind))
        }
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
            if (!isAllowedByRobots(pageUrl)) {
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
                    found.putIfAbsent(item.mediaUrl, item)
                    if (found.size >= maxCandidates) break
                }
                for (link in extractLinks(pageUrl, html)) {
                    if (link !in visited && frontier.size < MAX_FRONTIER && frontier.add(link)) linksQueued++
                }
            } catch (error: Throwable) {
                val message = (error.message ?: error.javaClass.simpleName).take(240)
                errors += "$pageUrl: $message"
                if (isTerminalHttpFailure(message)) {
                    // Authentication/authorization and other permanent client errors
                    // must not remain at the head of the durable frontier forever.
                    visited += pageUrl
                }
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

    internal fun isTerminalHttpFailure(message: String): Boolean {
        val status = Regex("HTTP (\\d{3})", RegexOption.IGNORE_CASE)
            .find(message)?.groupValues?.getOrNull(1)?.toIntOrNull() ?: return false
        return status in 400..499 && status !in setOf(408, 425, 429)
    }

    private fun extractMedia(pageUrl: String, html: String, kind: String): List<PageMedia> {
        val structured = extractStructuredMedia(html, kind)
        val title = meta(html, "og:title", "twitter:title", "title")
            .ifBlank { Regex("(?is)<title[^>]*>(.*?)</title>").find(html)?.groupValues?.get(1).orEmpty() }
            .let(::decodeHtml).replace(Regex("<[^>]+>"), " ").replace(Regex("\\s+"), " ").trim().take(400)
        val creator = meta(html, "author", "dc.creator", "article:author", "creator").let(::decodeHtml).take(500)
        val copyright = meta(html, "copyrighted", "dc.rights.copyrighted").let(::decodeHtml)
        val licenseMeta = meta(html, "license", "dc.rights", "rights", "copyright")
        val licenseLink = extractLicenseLink(html).orEmpty()
        val licenseUrl = resolve(pageUrl, licenseLink).orEmpty()
        val mediaUrls = linkedSetOf<Pair<String, StructuredMedia?>>()
        structured.forEach { media -> mediaUrls += media.mediaUrl to media }
        if (kind == "image") {
            for (tag in Regex("(?is)<(?:img|source)\\b[^>]*>").findAll(html)) {
                val value = attribute(tag.value, "src").ifBlank { attribute(tag.value, "data-src") }
                if (value.isNotBlank()) mediaUrls += value to null
                val srcset = attribute(tag.value, "srcset")
                srcset.split(',').map { it.trim().substringBefore(' ') }.filter { it.isNotBlank() }.forEach { mediaUrls += it to null }
            }
            for (key in listOf("og:image", "og:image:url", "twitter:image", "image_src")) {
                val value = meta(html, key)
                if (value.isNotBlank()) mediaUrls += value to null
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
            for (tag in Regex("(?is)<a\\b[^>]*>").findAll(html).take(MAX_LINKS_PER_PAGE)) {
                val href = attribute(tag.value, "href")
                if (href.substringBefore('?').substringAfterLast('.').lowercase(Locale.ROOT) in setOf("mp4", "webm", "ogv", "ogg", "mov", "m4v")) {
                    mediaUrls += href to null
                }
            }
        }
        return mediaUrls.mapNotNull { (raw, structuredMedia) ->
            val mediaUrl = resolve(pageUrl, raw) ?: return@mapNotNull null
            if (!isPublicHttpsUrl(mediaUrl) || !isAllowedByRobots(mediaUrl)) return@mapNotNull null
            val itemLicenseUrl = structuredMedia?.licenseUrl?.takeIf { it.isNotBlank() }?.let { resolve(pageUrl, it) }.orEmpty()
                .ifBlank { licenseUrl }
            val itemLicense = normalizeLicenseName(
                structuredMedia?.license?.takeIf { it.isNotBlank() } ?: licenseMeta,
                itemLicenseUrl
            )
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
                scalar(item.opt("contentUrl")).ifBlank { scalar(item.opt("thumbnailUrl")) }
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

    fun isAllowedByRobots(address: String): Boolean {
        val uri = URI(address)
        val origin = URI(uri.scheme, null, uri.host, uri.port, null, null, null).toASCIIString()
        val rules = robotsCache.computeIfAbsent(origin) {
            try {
                parseRobotsRules(fetchText("$origin/robots.txt", checkRobots = false).orEmpty())
            } catch (error: Throwable) {
                val status = Regex("HTTP (\\d{3})").find(error.message.orEmpty())?.groupValues?.getOrNull(1)?.toIntOrNull()
                // RFC 9309: 4xx means unavailable; 5xx and network failures are unreachable.
                if (status != null && status in 400..499 && status != 429) emptyList()
                else listOf(RobotsRule(allow = false, pattern = "/", specificity = 1))
            }
        }
        val path = uri.rawPath.ifBlank { "/" } + (uri.rawQuery?.let { "?$it" } ?: "")
        val matching = rules.filter { robotsRuleMatches(it.pattern, path) }
        val best = matching.maxOfOrNull { it.specificity } ?: return true
        return matching.filter { it.specificity == best }.any { it.allow }
    }

    private fun fetchText(rawUrl: String, checkRobots: Boolean = true): String? {
        var current = normalizePublicUrl(rawUrl) ?: throw IllegalArgumentException("Nur öffentliche HTTPS-Seiten sind erlaubt.")
        var redirects = 0
        var retries = 0
        while (true) {
            if (checkRobots && !isAllowedByRobots(current)) {
                throw IllegalStateException("robots.txt verbietet den Abruf dieser URL: " + current.take(180))
            }
            val uri = URI(current)
            val connection = newPinnedConnection(current, 8_000, 12_000).apply {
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
}siblingKind-catalog-v2.json")
        if (catalog.isFile) runCatching {
            val items = JSONArray(catalog.readText(StandardCharsets.UTF_8))
            for (index in 0 until items.length()) {
                val item = items.optJSONObject(index) ?: continue
                normalizePublicUrl(item.optString("pageUrl"))?.let { urls += it }
                if (urls.size >= 50) break
            }
        }
        val frontier = File(root, "${'
        val researchRoot = File(filesDir, "zypher-research")
        val urls = linkedSetOf<String>()
        val catalogFile = File(researchRoot, "research-catalog.json")
        if (catalogFile.isFile) runCatching {
            val candidates = JSONObject(catalogFile.readText(StandardCharsets.UTF_8))
                .optJSONArray("candidates") ?: JSONArray()
            for (index in 0 until candidates.length()) {
                val item = candidates.optJSONObject(index) ?: continue
                normalizePublicUrl(item.optString("url"))?.let { urls += it }
                if (urls.size >= 50) break
            }
        }
        val frontierFile = File(researchRoot, "discovery-frontier.json")
        if (urls.size < 50 && frontierFile.isFile) runCatching {
            val frontier = JSONArray(frontierFile.readText(StandardCharsets.UTF_8))
            for (index in 0 until frontier.length()) {
                normalizePublicUrl(frontier.optString(index))?.let { urls += it }
                if (urls.size >= 50) break
            }
        }
        return urls.toList()
    }

    fun cancelActiveRequests() {
        activeConnections.toList().forEach { runCatching { it.disconnect() } }
        activeConnections.clear()
    }

    fun disconnectPublicConnection(connection: HttpURLConnection) {
        activeConnections.remove(connection)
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
            if (!isAllowedByRobots(current)) {
                throw IllegalStateException("robots.txt verbietet den Abruf dieser URL: " + current.take(180))
            }
            val uri = URI(current)
            val connection = newPinnedConnection(current, connectTimeoutMs, readTimeoutMs).apply {
                instanceFollowRedirects = false
                this.requestMethod = requestMethod
                setRequestProperty("User-Agent", CONTACT_AGENT)
                setRequestProperty("Accept", "image/*,video/*,text/html,application/xhtml+xml,*/*;q=0.5")
                setRequestProperty("Accept-Encoding", "identity")
                requestHeaders.forEach { (name, value) -> setRequestProperty(name, value) }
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
                val retryAfterMs = retryAfterDelayMs(connection.getHeaderField("Retry-After"))
                val waitMs = (retryAfterMs ?: ((2L shl retries) * 1_000L)).coerceIn(2_000L, 300_000L)
                activeConnections.remove(connection)
                onConnection(null)
                connection.disconnect()
                retries++
                try { Thread.sleep(waitMs) } catch (interrupted: InterruptedException) {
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


    fun discoverImages(filesDir: File, maxCandidates: Int = 500): Discovery<JSONObject> {
        val crawl = crawl(filesDir, "images", pageBudget = 30, maxCandidates = maxCandidates.coerceIn(1, 1000), mediaKind = "image")
        val candidates = crawl.items.filter { isAllowedByRobots(it.mediaUrl) }
        return Discovery(candidates.map(::toImagePage), crawl.pagesVisited, crawl.linksQueued,
            crawl.remainingFrontier, crawl.errors, crawl.bootstrapRequired, crawl.rateLimited)
    }

    fun discoverVideos(filesDir: File, pageBudget: Int, maxFileBytes: Long): Discovery<WebVideoCatalog.Candidate> {
        val crawl = crawl(filesDir, "videos", pageBudget = pageBudget.coerceIn(1, 30),
            maxCandidates = 500, mediaKind = "video")
        val sizeErrors = mutableListOf<String>()
        val candidates = crawl.items.mapNotNull { item ->
            if (!isAllowedByRobots(item.mediaUrl)) return@mapNotNull null
            val size = probeMediaSize(item.mediaUrl, maxFileBytes.coerceAtLeast(1L))
            if (size == null) {
                sizeErrors += "Videogröße konnte nicht sicher geprüft werden: " + item.mediaUrl.take(180)
                return@mapNotNull null
            }
            val id = "web:" + sha256(item.mediaUrl).take(32)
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
        }.distinctBy { it.mediaUrl }.take(500)
        return Discovery(candidates, crawl.pagesVisited, crawl.linksQueued, crawl.remainingFrontier,
            crawl.errors + sizeErrors.take(100), crawl.bootstrapRequired, crawl.rateLimited)
    }

    private fun probeMediaSize(url: String, maxBytes: Long): Long? {
        var connection: HttpURLConnection? = null
        try {
            connection = openPublicConnection(url, 8_000, 12_000, requestMethod = "HEAD")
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
            connection = openPublicConnection(url, 8_000, 12_000, requestHeaders = mapOf("Range" to "bytes=0-0"))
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
        maxCandidates: Int,
        mediaKind: String
    ): CrawlResult {
        val root = File(filesDir, "zypher-sources").apply { mkdirs() }
        val frontierFile = File(root, "$kind-frontier.json")
        // Re-crawl previously visited pages because earlier versions discarded
        // media whose license was missing or outside a restrictive allowlist.
        // Keep the durable frontier, but isolate visit/catalog state for this policy.
        val stateFile = File(root, "$kind-state-v2.json")
        val catalogFile = File(root, "$kind-catalog-v2.json")
        val frontier = linkedSetOf<String>()
        runCatching {
            val saved = JSONArray(frontierFile.readText(StandardCharsets.UTF_8))
            for (index in 0 until saved.length()) normalizePublicUrl(saved.optString(index))?.let { frontier += it }
        }
        if (frontier.isEmpty()) {
            frontier.addAll(loadSeeds(filesDir))
            // A completed research run may already have discovered useful public
            // HTTPS pages. Let image/video crawling continue from that graph rather
            // than requiring a second, manually configured bootstrap list.
            if (frontier.isEmpty()) frontier.addAll(loadResearchBootstrapSeeds(filesDir))
        }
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
            if (!isAllowedByRobots(pageUrl)) {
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
                    found.putIfAbsent(item.mediaUrl, item)
                    if (found.size >= maxCandidates) break
                }
                for (link in extractLinks(pageUrl, html)) {
                    if (link !in visited && frontier.size < MAX_FRONTIER && frontier.add(link)) linksQueued++
                }
            } catch (error: Throwable) {
                val message = (error.message ?: error.javaClass.simpleName).take(240)
                errors += "$pageUrl: $message"
                if (isTerminalHttpFailure(message)) {
                    // Authentication/authorization and other permanent client errors
                    // must not remain at the head of the durable frontier forever.
                    visited += pageUrl
                }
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

    internal fun isTerminalHttpFailure(message: String): Boolean {
        val status = Regex("HTTP (\\d{3})", RegexOption.IGNORE_CASE)
            .find(message)?.groupValues?.getOrNull(1)?.toIntOrNull() ?: return false
        return status in 400..499 && status !in setOf(408, 425, 429)
    }

    private fun extractMedia(pageUrl: String, html: String, kind: String): List<PageMedia> {
        val structured = extractStructuredMedia(html, kind)
        val title = meta(html, "og:title", "twitter:title", "title")
            .ifBlank { Regex("(?is)<title[^>]*>(.*?)</title>").find(html)?.groupValues?.get(1).orEmpty() }
            .let(::decodeHtml).replace(Regex("<[^>]+>"), " ").replace(Regex("\\s+"), " ").trim().take(400)
        val creator = meta(html, "author", "dc.creator", "article:author", "creator").let(::decodeHtml).take(500)
        val copyright = meta(html, "copyrighted", "dc.rights.copyrighted").let(::decodeHtml)
        val licenseMeta = meta(html, "license", "dc.rights", "rights", "copyright")
        val licenseLink = extractLicenseLink(html).orEmpty()
        val licenseUrl = resolve(pageUrl, licenseLink).orEmpty()
        val mediaUrls = linkedSetOf<Pair<String, StructuredMedia?>>()
        structured.forEach { media -> mediaUrls += media.mediaUrl to media }
        if (kind == "image") {
            for (tag in Regex("(?is)<(?:img|source)\\b[^>]*>").findAll(html)) {
                val value = attribute(tag.value, "src").ifBlank { attribute(tag.value, "data-src") }
                if (value.isNotBlank()) mediaUrls += value to null
                val srcset = attribute(tag.value, "srcset")
                srcset.split(',').map { it.trim().substringBefore(' ') }.filter { it.isNotBlank() }.forEach { mediaUrls += it to null }
            }
            for (key in listOf("og:image", "og:image:url", "twitter:image", "image_src")) {
                val value = meta(html, key)
                if (value.isNotBlank()) mediaUrls += value to null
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
            for (tag in Regex("(?is)<a\\b[^>]*>").findAll(html).take(MAX_LINKS_PER_PAGE)) {
                val href = attribute(tag.value, "href")
                if (href.substringBefore('?').substringAfterLast('.').lowercase(Locale.ROOT) in setOf("mp4", "webm", "ogv", "ogg", "mov", "m4v")) {
                    mediaUrls += href to null
                }
            }
        }
        return mediaUrls.mapNotNull { (raw, structuredMedia) ->
            val mediaUrl = resolve(pageUrl, raw) ?: return@mapNotNull null
            if (!isPublicHttpsUrl(mediaUrl) || !isAllowedByRobots(mediaUrl)) return@mapNotNull null
            val itemLicenseUrl = structuredMedia?.licenseUrl?.takeIf { it.isNotBlank() }?.let { resolve(pageUrl, it) }.orEmpty()
                .ifBlank { licenseUrl }
            val itemLicense = normalizeLicenseName(
                structuredMedia?.license?.takeIf { it.isNotBlank() } ?: licenseMeta,
                itemLicenseUrl
            )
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
                scalar(item.opt("contentUrl")).ifBlank { scalar(item.opt("thumbnailUrl")) }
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

    fun isAllowedByRobots(address: String): Boolean {
        val uri = URI(address)
        val origin = URI(uri.scheme, null, uri.host, uri.port, null, null, null).toASCIIString()
        val rules = robotsCache.computeIfAbsent(origin) {
            try {
                parseRobotsRules(fetchText("$origin/robots.txt", checkRobots = false).orEmpty())
            } catch (error: Throwable) {
                val status = Regex("HTTP (\\d{3})").find(error.message.orEmpty())?.groupValues?.getOrNull(1)?.toIntOrNull()
                // RFC 9309: 4xx means unavailable; 5xx and network failures are unreachable.
                if (status != null && status in 400..499 && status != 429) emptyList()
                else listOf(RobotsRule(allow = false, pattern = "/", specificity = 1))
            }
        }
        val path = uri.rawPath.ifBlank { "/" } + (uri.rawQuery?.let { "?$it" } ?: "")
        val matching = rules.filter { robotsRuleMatches(it.pattern, path) }
        val best = matching.maxOfOrNull { it.specificity } ?: return true
        return matching.filter { it.specificity == best }.any { it.allow }
    }

    private fun fetchText(rawUrl: String, checkRobots: Boolean = true): String? {
        var current = normalizePublicUrl(rawUrl) ?: throw IllegalArgumentException("Nur öffentliche HTTPS-Seiten sind erlaubt.")
        var redirects = 0
        var retries = 0
        while (true) {
            if (checkRobots && !isAllowedByRobots(current)) {
                throw IllegalStateException("robots.txt verbietet den Abruf dieser URL: " + current.take(180))
            }
            val uri = URI(current)
            val connection = newPinnedConnection(current, 8_000, 12_000).apply {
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
}siblingKind-frontier.json")
        if (urls.size < 50 && frontier.isFile) runCatching {
            val items = JSONArray(frontier.readText(StandardCharsets.UTF_8))
            for (index in 0 until items.length()) {
                normalizePublicUrl(items.optString(index))?.let { urls += it }
                if (urls.size >= 50) break
            }
        }
        return urls.toList()
    }
    private fun loadResearchBootstrapSeeds(filesDir: File): List<String> {
        val researchRoot = File(filesDir, "zypher-research")
        val urls = linkedSetOf<String>()
        val catalogFile = File(researchRoot, "research-catalog.json")
        if (catalogFile.isFile) runCatching {
            val candidates = JSONObject(catalogFile.readText(StandardCharsets.UTF_8))
                .optJSONArray("candidates") ?: JSONArray()
            for (index in 0 until candidates.length()) {
                val item = candidates.optJSONObject(index) ?: continue
                normalizePublicUrl(item.optString("url"))?.let { urls += it }
                if (urls.size >= 50) break
            }
        }
        val frontierFile = File(researchRoot, "discovery-frontier.json")
        if (urls.size < 50 && frontierFile.isFile) runCatching {
            val frontier = JSONArray(frontierFile.readText(StandardCharsets.UTF_8))
            for (index in 0 until frontier.length()) {
                normalizePublicUrl(frontier.optString(index))?.let { urls += it }
                if (urls.size >= 50) break
            }
        }
        return urls.toList()
    }

    fun cancelActiveRequests() {
        activeConnections.toList().forEach { runCatching { it.disconnect() } }
        activeConnections.clear()
    }

    fun disconnectPublicConnection(connection: HttpURLConnection) {
        activeConnections.remove(connection)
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
            if (!isAllowedByRobots(current)) {
                throw IllegalStateException("robots.txt verbietet den Abruf dieser URL: " + current.take(180))
            }
            val uri = URI(current)
            val connection = newPinnedConnection(current, connectTimeoutMs, readTimeoutMs).apply {
                instanceFollowRedirects = false
                this.requestMethod = requestMethod
                setRequestProperty("User-Agent", CONTACT_AGENT)
                setRequestProperty("Accept", "image/*,video/*,text/html,application/xhtml+xml,*/*;q=0.5")
                setRequestProperty("Accept-Encoding", "identity")
                requestHeaders.forEach { (name, value) -> setRequestProperty(name, value) }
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
                val retryAfterMs = retryAfterDelayMs(connection.getHeaderField("Retry-After"))
                val waitMs = (retryAfterMs ?: ((2L shl retries) * 1_000L)).coerceIn(2_000L, 300_000L)
                activeConnections.remove(connection)
                onConnection(null)
                connection.disconnect()
                retries++
                try { Thread.sleep(waitMs) } catch (interrupted: InterruptedException) {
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


    fun discoverImages(filesDir: File, maxCandidates: Int = 500): Discovery<JSONObject> {
        val crawl = crawl(filesDir, "images", pageBudget = 30, maxCandidates = maxCandidates.coerceIn(1, 1000), mediaKind = "image")
        val candidates = crawl.items.filter { isAllowedByRobots(it.mediaUrl) }
        return Discovery(candidates.map(::toImagePage), crawl.pagesVisited, crawl.linksQueued,
            crawl.remainingFrontier, crawl.errors, crawl.bootstrapRequired, crawl.rateLimited)
    }

    fun discoverVideos(filesDir: File, pageBudget: Int, maxFileBytes: Long): Discovery<WebVideoCatalog.Candidate> {
        val crawl = crawl(filesDir, "videos", pageBudget = pageBudget.coerceIn(1, 30),
            maxCandidates = 500, mediaKind = "video")
        val sizeErrors = mutableListOf<String>()
        val candidates = crawl.items.mapNotNull { item ->
            if (!isAllowedByRobots(item.mediaUrl)) return@mapNotNull null
            val size = probeMediaSize(item.mediaUrl, maxFileBytes.coerceAtLeast(1L))
            if (size == null) {
                sizeErrors += "Videogröße konnte nicht sicher geprüft werden: " + item.mediaUrl.take(180)
                return@mapNotNull null
            }
            val id = "web:" + sha256(item.mediaUrl).take(32)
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
        }.distinctBy { it.mediaUrl }.take(500)
        return Discovery(candidates, crawl.pagesVisited, crawl.linksQueued, crawl.remainingFrontier,
            crawl.errors + sizeErrors.take(100), crawl.bootstrapRequired, crawl.rateLimited)
    }

    private fun probeMediaSize(url: String, maxBytes: Long): Long? {
        var connection: HttpURLConnection? = null
        try {
            connection = openPublicConnection(url, 8_000, 12_000, requestMethod = "HEAD")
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
            connection = openPublicConnection(url, 8_000, 12_000, requestHeaders = mapOf("Range" to "bytes=0-0"))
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
        maxCandidates: Int,
        mediaKind: String
    ): CrawlResult {
        val root = File(filesDir, "zypher-sources").apply { mkdirs() }
        val frontierFile = File(root, "$kind-frontier.json")
        // Re-crawl previously visited pages because earlier versions discarded
        // media whose license was missing or outside a restrictive allowlist.
        // Keep the durable frontier, but isolate visit/catalog state for this policy.
        val stateFile = File(root, "$kind-state-v2.json")
        val catalogFile = File(root, "$kind-catalog-v2.json")
        val frontier = linkedSetOf<String>()
        runCatching {
            val saved = JSONArray(frontierFile.readText(StandardCharsets.UTF_8))
            for (index in 0 until saved.length()) normalizePublicUrl(saved.optString(index))?.let { frontier += it }
        }
        if (frontier.isEmpty()) {
            frontier.addAll(loadSeeds(filesDir))
            // A completed research run may already have discovered useful public
            // HTTPS pages. Let image/video crawling continue from that graph rather
            // than requiring a second, manually configured bootstrap list.
            if (frontier.isEmpty()) frontier.addAll(loadResearchBootstrapSeeds(filesDir))
        }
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
            if (!isAllowedByRobots(pageUrl)) {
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
                    found.putIfAbsent(item.mediaUrl, item)
                    if (found.size >= maxCandidates) break
                }
                for (link in extractLinks(pageUrl, html)) {
                    if (link !in visited && frontier.size < MAX_FRONTIER && frontier.add(link)) linksQueued++
                }
            } catch (error: Throwable) {
                val message = (error.message ?: error.javaClass.simpleName).take(240)
                errors += "$pageUrl: $message"
                if (isTerminalHttpFailure(message)) {
                    // Authentication/authorization and other permanent client errors
                    // must not remain at the head of the durable frontier forever.
                    visited += pageUrl
                }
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

    internal fun isTerminalHttpFailure(message: String): Boolean {
        val status = Regex("HTTP (\\d{3})", RegexOption.IGNORE_CASE)
            .find(message)?.groupValues?.getOrNull(1)?.toIntOrNull() ?: return false
        return status in 400..499 && status !in setOf(408, 425, 429)
    }

    private fun extractMedia(pageUrl: String, html: String, kind: String): List<PageMedia> {
        val structured = extractStructuredMedia(html, kind)
        val title = meta(html, "og:title", "twitter:title", "title")
            .ifBlank { Regex("(?is)<title[^>]*>(.*?)</title>").find(html)?.groupValues?.get(1).orEmpty() }
            .let(::decodeHtml).replace(Regex("<[^>]+>"), " ").replace(Regex("\\s+"), " ").trim().take(400)
        val creator = meta(html, "author", "dc.creator", "article:author", "creator").let(::decodeHtml).take(500)
        val copyright = meta(html, "copyrighted", "dc.rights.copyrighted").let(::decodeHtml)
        val licenseMeta = meta(html, "license", "dc.rights", "rights", "copyright")
        val licenseLink = extractLicenseLink(html).orEmpty()
        val licenseUrl = resolve(pageUrl, licenseLink).orEmpty()
        val mediaUrls = linkedSetOf<Pair<String, StructuredMedia?>>()
        structured.forEach { media -> mediaUrls += media.mediaUrl to media }
        if (kind == "image") {
            for (tag in Regex("(?is)<(?:img|source)\\b[^>]*>").findAll(html)) {
                val value = attribute(tag.value, "src").ifBlank { attribute(tag.value, "data-src") }
                if (value.isNotBlank()) mediaUrls += value to null
                val srcset = attribute(tag.value, "srcset")
                srcset.split(',').map { it.trim().substringBefore(' ') }.filter { it.isNotBlank() }.forEach { mediaUrls += it to null }
            }
            for (key in listOf("og:image", "og:image:url", "twitter:image", "image_src")) {
                val value = meta(html, key)
                if (value.isNotBlank()) mediaUrls += value to null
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
            for (tag in Regex("(?is)<a\\b[^>]*>").findAll(html).take(MAX_LINKS_PER_PAGE)) {
                val href = attribute(tag.value, "href")
                if (href.substringBefore('?').substringAfterLast('.').lowercase(Locale.ROOT) in setOf("mp4", "webm", "ogv", "ogg", "mov", "m4v")) {
                    mediaUrls += href to null
                }
            }
        }
        return mediaUrls.mapNotNull { (raw, structuredMedia) ->
            val mediaUrl = resolve(pageUrl, raw) ?: return@mapNotNull null
            if (!isPublicHttpsUrl(mediaUrl) || !isAllowedByRobots(mediaUrl)) return@mapNotNull null
            val itemLicenseUrl = structuredMedia?.licenseUrl?.takeIf { it.isNotBlank() }?.let { resolve(pageUrl, it) }.orEmpty()
                .ifBlank { licenseUrl }
            val itemLicense = normalizeLicenseName(
                structuredMedia?.license?.takeIf { it.isNotBlank() } ?: licenseMeta,
                itemLicenseUrl
            )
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
                scalar(item.opt("contentUrl")).ifBlank { scalar(item.opt("thumbnailUrl")) }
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

    fun isAllowedByRobots(address: String): Boolean {
        val uri = URI(address)
        val origin = URI(uri.scheme, null, uri.host, uri.port, null, null, null).toASCIIString()
        val rules = robotsCache.computeIfAbsent(origin) {
            try {
                parseRobotsRules(fetchText("$origin/robots.txt", checkRobots = false).orEmpty())
            } catch (error: Throwable) {
                val status = Regex("HTTP (\\d{3})").find(error.message.orEmpty())?.groupValues?.getOrNull(1)?.toIntOrNull()
                // RFC 9309: 4xx means unavailable; 5xx and network failures are unreachable.
                if (status != null && status in 400..499 && status != 429) emptyList()
                else listOf(RobotsRule(allow = false, pattern = "/", specificity = 1))
            }
        }
        val path = uri.rawPath.ifBlank { "/" } + (uri.rawQuery?.let { "?$it" } ?: "")
        val matching = rules.filter { robotsRuleMatches(it.pattern, path) }
        val best = matching.maxOfOrNull { it.specificity } ?: return true
        return matching.filter { it.specificity == best }.any { it.allow }
    }

    private fun fetchText(rawUrl: String, checkRobots: Boolean = true): String? {
        var current = normalizePublicUrl(rawUrl) ?: throw IllegalArgumentException("Nur öffentliche HTTPS-Seiten sind erlaubt.")
        var redirects = 0
        var retries = 0
        while (true) {
            if (checkRobots && !isAllowedByRobots(current)) {
                throw IllegalStateException("robots.txt verbietet den Abruf dieser URL: " + current.take(180))
            }
            val uri = URI(current)
            val connection = newPinnedConnection(current, 8_000, 12_000).apply {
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
