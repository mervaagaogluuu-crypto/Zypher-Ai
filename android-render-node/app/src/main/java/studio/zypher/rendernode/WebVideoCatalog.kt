package studio.zypher.rendernode

import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * Public, license-aware video discovery adapters for Core 0.19.
 *
 * Only public catalog metadata and direct media URLs are used. This class
 * never logs in, scrapes social feeds, or attempts to defeat DRM/access checks.
 */
internal object WebVideoCatalog {
    data class Candidate(
        val id: String,
        val title: String,
        val mediaUrl: String,
        val sourcePage: String,
        val creator: String,
        val license: String,
        val source: String,
        val sizeBytes: Long,
        val licenseUrl: String = "",
        val attribution: String = ""
    )

    fun discover(maxPerSource: Int = 8, page: Int = 1, maxFileBytes: Long = 100L * 1024L * 1024L): List<Candidate> {
        val safeLimit = maxPerSource.coerceIn(1, 12)
        val results = LinkedHashMap<String, Candidate>()
        runCatching { discoverInternetArchive(safeLimit, page.coerceAtLeast(1), maxFileBytes) }.getOrDefault(emptyList()).forEach { results.putIfAbsent(it.mediaUrl, it) }
        runCatching { discoverWikimedia(safeLimit, page.coerceIn(1, 50), maxFileBytes) }.getOrDefault(emptyList()).forEach { results.putIfAbsent(it.mediaUrl, it) }
        return results.values.take(safeLimit * 2)
    }

    private fun discoverInternetArchive(limit: Int, page: Int, maxFileBytes: Long): List<Candidate> {
        val query = "(mediatype:movies) AND (subject:animation OR subject:cartoon OR title:animation)"
        val searchUrl = "https://archive.org/advancedsearch.php?q=" +
            enc(query) + "&fl[]=identifier,title,creator,year&sort[]=downloads+desc&rows=$limit&page=$page&output=json"
        val response = getJson(searchUrl)
        val docs = response.optJSONObject("response")?.optJSONArray("docs") ?: JSONArray()
        val candidates = mutableListOf<Candidate>()
        for (i in 0 until docs.length()) {
            val doc = docs.optJSONObject(i) ?: continue
            val identifier = doc.optString("identifier").trim()
            if (identifier.isBlank()) continue
            val metadata = runCatching { getJson("https://archive.org/metadata/" + enc(identifier)) }.getOrNull() ?: continue
            val meta = metadata.optJSONObject("metadata") ?: continue
            val license = firstNonBlank(meta, "licenseurl", "license", "rights")
            if (!isAllowedLicense(license)) continue
            val files = metadata.optJSONArray("files") ?: continue
            val media = (0 until files.length()).mapNotNull { files.optJSONObject(it) }
                .firstOrNull { file ->
                    val name = file.optString("name").lowercase()
                    val format = file.optString("format").lowercase()
                    val size = file.optString("size").toLongOrNull() ?: 0L
                    (name.endsWith(".mp4") || name.endsWith(".webm") || name.endsWith(".ogv")) &&
                        (format.contains("mpeg4") || format.contains("webm") || format.contains("ogg") || name.endsWith(".mp4") || name.endsWith(".webm") || name.endsWith(".ogv")) &&
                        size in 1_024L..maxFileBytes
                } ?: continue
            val name = media.optString("name")
            val title = doc.optString("title").ifBlank { identifier }
            candidates += Candidate(
                id = "ia:$identifier",
                title = title,
                mediaUrl = "https://archive.org/download/$identifier/" + encodePath(name),
                sourcePage = "https://archive.org/details/$identifier",
                creator = doc.optString("creator").ifBlank { meta.optString("creator") },
                license = license,
                source = "Internet Archive",
                sizeBytes = media.optString("size").toLongOrNull() ?: 0L
            )
        }
        return candidates
    }

    private fun discoverWikimedia(limit: Int, page: Int, maxFileBytes: Long): List<Candidate> {
        val query = "filetype:video animation"
        val api = "https://commons.wikimedia.org/w/api.php?action=query&generator=search&gsrsearch=" +
            enc(query) + "&gsrnamespace=6&gsrlimit=$limit&gsroffset=${(page - 1) * limit}&prop=imageinfo&iiprop=url%7Cmime%7Csize%7Cextmetadata&format=json"
        val root = getJson(api)
        val pages = root.optJSONObject("query")?.optJSONObject("pages") ?: return emptyList()
        val candidates = mutableListOf<Candidate>()
        val keys = pages.keys()
        while (keys.hasNext()) {
            val page = pages.optJSONObject(keys.next()) ?: continue
            val image = page.optJSONArray("imageinfo")?.optJSONObject(0) ?: continue
            val mediaUrl = image.optString("url")
            if (mediaUrl.isBlank()) continue
            val ext = image.optJSONObject("extmetadata") ?: JSONObject()
            val license = htmlText(ext.optJSONObject("LicenseShortName")?.optString("value").orEmpty())
            if (!isAllowedLicense(license)) continue
            val mime = image.optString("mime")
            val bytes = image.optLong("size", 0L)
            if (!mime.startsWith("video/") || bytes !in 1_024L..maxFileBytes) continue
            candidates += Candidate(
                id = "commons:" + page.optString("pageid"),
                title = page.optString("title").removePrefix("File:"),
                mediaUrl = mediaUrl,
                sourcePage = image.optString("descriptionurl"),
                creator = htmlText(ext.optJSONObject("Artist")?.optString("value").orEmpty()),
                license = license,
                source = "Wikimedia Commons",
                sizeBytes = bytes
            )
        }
        return candidates
    }

    private fun isAllowedLicense(raw: String): Boolean {
        val value = raw.lowercase()
        return value.contains("cc0") ||
            value.contains("public domain") ||
            value.contains("publicdomain") ||
            value.contains("creativecommons.org/licenses/by/4.0") ||
            value.contains("creativecommons.org/licenses/by-sa/4.0") ||
            value == "cc by 4.0" || value == "cc by-sa 4.0"
    }

    private fun firstNonBlank(json: JSONObject, vararg keys: String): String =
        keys.firstNotNullOfOrNull { key -> json.optString(key).takeIf { it.isNotBlank() && it != "null" } }.orEmpty()

    private fun getJson(rawUrl: String): JSONObject {
        // Wikimedia and other public catalogs can temporarily rate-limit bursts.
        // Retry only HTTP 429, honor Retry-After when valid, and keep the total
        // wait bounded so discovery cannot monopolize the on-device worker.
        var attempt = 0
        while (true) {
            val connection = (URL(rawUrl).openConnection() as HttpURLConnection).apply {
                connectTimeout = 12_000
                readTimeout = 18_000
                instanceFollowRedirects = false
                requestMethod = "GET"
                setRequestProperty("User-Agent", "ZypherAI/1.38 (Android; public video catalog discovery; https://github.com/mervaagaogluuu-crypto/Zypher-Ai/issues)")
                setRequestProperty("Api-User-Agent", "ZypherAI/1.38 (Android; public video catalog discovery; https://github.com/mervaagaogluuu-crypto/Zypher-Ai/issues)")
                setRequestProperty("Accept", "application/json")
            }
            try {
                val code = connection.responseCode
                if (code in setOf(429, 503) && attempt < MAX_RATE_LIMIT_RETRIES) {
                    val retryAfterSeconds = connection.getHeaderField("Retry-After")?.trim()?.toLongOrNull()
                    val exponentialSeconds = 3L shl attempt
                    val waitMs = ((retryAfterSeconds ?: exponentialSeconds).coerceIn(2L, MAX_RETRY_WAIT_SECONDS)) * 1_000L
                    attempt += 1
                    connection.disconnect()
                    try {
                        Thread.sleep(waitMs)
                    } catch (interrupted: InterruptedException) {
                        Thread.currentThread().interrupt()
                        throw IllegalStateException("Katalogabfrage wegen pausiertem Lernlauf unterbrochen.", interrupted)
                    }
                    continue
                }
                if (code !in 200..299) {
                    if (code == 429 || code == 503) throw IllegalStateException("Katalogantwort HTTP $code · Rate-Limit/temporäre Überlastung nach $attempt Wiederholungen; Quelle wird für diesen Lauf übersprungen.")
                    throw IllegalStateException("Katalogantwort HTTP $code")
                }
                val bodyBytes = connection.inputStream.use { input ->
                    val output = ByteArrayOutputStream()
                    val buffer = ByteArray(16 * 1024)
                    var total = 0
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        total += count
                        if (total > 2_000_000) throw IllegalStateException("Katalogantwort überschreitet das 2-MB-Limit.")
                        output.write(buffer, 0, count)
                    }
                    output.toByteArray()
                }
                return JSONObject(bodyBytes.toString(Charsets.UTF_8))
            } finally {
                connection.disconnect()
            }
        }
    }

    private const val MAX_RATE_LIMIT_RETRIES = 4
    private const val MAX_RETRY_WAIT_SECONDS = 60L

    private fun enc(value: String): String = URLEncoder.encode(value, "UTF-8")

    private fun encodePath(value: String): String = value.split('/').joinToString("/") { enc(it).replace("+", "%20") }

    private fun htmlText(value: String): String = value
        .replace(Regex("<[^>]*>"), " ")
        .replace("&nbsp;", " ")
        .replace("&amp;", "&")
        .replace(Regex("\\s+"), " ")
        .trim()
}
