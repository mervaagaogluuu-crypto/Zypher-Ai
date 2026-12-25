package studio.zypher.rendernode

import android.util.AtomicFile
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.Locale

/**
 * Metadata-only research discovery. It never downloads model weights or executes source code.
 * Call discover() from a worker thread; all network responses are size- and time-bounded.
 */
object ResearchEngine {
    private const val MAX_RESPONSE_BYTES = 1_500_000
    private const val CONNECT_TIMEOUT_MS = 12_000
    private const val READ_TIMEOUT_MS = 18_000
    private val approvedLicenses = setOf(
        "apache-2.0", "mit", "bsd-3-clause", "bsd-2-clause",
        "cc-by-4.0", "cc-by-sa-4.0", "cc0-1.0", "unlicense", "public domain"
    )

    data class Candidate(
        val provider: String,
        val id: String,
        val title: String,
        val url: String,
        val license: String,
        val licenseStatus: String,
        val updatedAt: String,
        val stars: Int,
        val summary: String
    ) {
        fun toJson(): JSONObject = JSONObject()
            .put("provider", provider)
            .put("id", id)
            .put("title", title)
            .put("url", url)
            .put("license", license)
            .put("licenseStatus", licenseStatus)
            .put("updatedAt", updatedAt)
            .put("stars", stars)
            .put("summary", summary)
    }

    data class Report(
        val candidates: List<Candidate>,
        val errors: List<String>,
        val savedFile: File
    ) {
        fun toJson(): JSONObject = JSONObject()
            .put("schemaVersion", 1)
            .put("engine", "Zypher Research Engine")
            .put("mode", "metadata_only")
            .put("candidateCount", candidates.size)
            .put("approvedCount", candidates.count { it.licenseStatus == "APPROVED_FOR_REVIEW" })
            .put("reviewRequiredCount", candidates.count { it.licenseStatus == "REVIEW_REQUIRED" })
            .put("errors", JSONArray(errors))
            .put("candidates", JSONArray().apply { candidates.forEach { put(it.toJson()) } })
            .put("savedPath", savedFile.absolutePath)
    }

    fun discover(filesDir: File, maxPerProvider: Int = 20): Report {
        val limit = maxPerProvider.coerceIn(1, 30)
        val candidates = mutableListOf<Candidate>()
        val errors = mutableListOf<String>()

        runCatching { discoverGitHub(limit) }
            .onSuccess { candidates += it }
            .onFailure { errors += "GitHub: ${safeError(it)}" }
        runCatching { discoverHuggingFace(limit) }
            .onSuccess { candidates += it }
            .onFailure { errors += "Hugging Face: ${safeError(it)}" }

        val unique = candidates.distinctBy { "${it.provider}:${it.id}" }
            .sortedWith(compareBy<Candidate> { it.licenseStatus != "APPROVED_FOR_REVIEW" }.thenByDescending { it.stars })
        val directory = File(filesDir, "zypher-research").apply { mkdirs() }
        val destination = File(directory, "research-catalog.json")
        val atomic = AtomicFile(destination)
        val bytes = JSONObject()
            .put("schemaVersion", 1)
            .put("createdAtEpochMs", System.currentTimeMillis())
            .put("mode", "metadata_only")
            .put("candidates", JSONArray().apply { unique.forEach { put(it.toJson()) } })
            .put("errors", JSONArray(errors))
            .toString(2).toByteArray(StandardCharsets.UTF_8)
        var stream: java.io.FileOutputStream? = null
        try {
            stream = atomic.startWrite()
            stream.write(bytes)
            atomic.finishWrite(stream)
        } catch (failure: Throwable) {
            if (stream != null) atomic.failWrite(stream)
            throw failure
        }
        return Report(unique, errors, destination)
    }

    private fun discoverGitHub(limit: Int): List<Candidate> {
        val query = URLEncoder.encode("video generation diffusion transformer", "UTF-8")
        val json = JSONObject(get("https://api.github.com/search/repositories?q=$query&sort=updated&per_page=$limit",
            "application/vnd.github+json"))
        val items = json.optJSONArray("items") ?: JSONArray()
        return (0 until items.length()).mapNotNull { index ->
            val item = items.optJSONObject(index) ?: return@mapNotNull null
            val license = item.optJSONObject("license")?.optString("spdx_id", "").orEmpty()
            Candidate(
                provider = "github",
                id = item.optString("full_name"),
                title = item.optString("full_name"),
                url = item.optString("html_url"),
                license = license,
                licenseStatus = licenseStatus(license),
                updatedAt = item.optString("updated_at"),
                stars = item.optInt("stargazers_count"),
                summary = item.optString("description").take(500)
            ).takeIf { it.id.isNotBlank() && isHttpsGitHubUrl(it.url) }
        }
    }

    private fun discoverHuggingFace(limit: Int): List<Candidate> {
        val json = JSONArray(get("https://huggingface.co/api/models?pipeline_tag=text-to-video&sort=lastModified&direction=-1&limit=$limit"))
        return (0 until json.length()).mapNotNull { index ->
            val item = json.optJSONObject(index) ?: return@mapNotNull null
            val id = item.optString("id")
            val card = item.optJSONObject("cardData")
            val licenseValue = card?.opt("license")
            val license = when (licenseValue) {
                is String -> licenseValue
                is JSONArray -> (0 until licenseValue.length()).joinToString(",") { licenseValue.optString(it) }
                else -> ""
            }
            Candidate(
                provider = "huggingface",
                id = id,
                title = id,
                url = "https://huggingface.co/$id",
                license = license,
                licenseStatus = licenseStatus(license),
                updatedAt = item.optString("lastModified"),
                stars = item.optInt("likes"),
                summary = card?.optString("description", "").orEmpty().take(500)
            ).takeIf { id.isNotBlank() }
        }
    }

    private fun get(address: String, accept: String = "application/json"): String {
        val url = URL(address)
        require(url.protocol == "https") { "Only HTTPS sources are allowed" }
        require(url.host == "api.github.com" || url.host == "huggingface.co") { "Source host is not allowlisted" }
        val connection = (url.openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = CONNECT_TIMEOUT_MS
            readTimeout = READ_TIMEOUT_MS
            setRequestProperty("Accept", accept)
            setRequestProperty("User-Agent", "Zypher-AI-Research/1.0")
            setRequestProperty("Accept-Encoding", "identity")
            instanceFollowRedirects = false
        }
        try {
            val status = connection.responseCode
            if (status !in 200..299) throw IllegalStateException("HTTP $status")
            val declared = connection.contentLengthLong
            if (declared > MAX_RESPONSE_BYTES) throw IllegalStateException("Response exceeds size limit")
            val output = ByteArrayOutputStream()
            connection.inputStream.use { input ->
                val buffer = ByteArray(8192)
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    if (output.size() + count > MAX_RESPONSE_BYTES) {
                        throw IllegalStateException("Response exceeds size limit")
                    }
                    output.write(buffer, 0, count)
                }
            }
            return output.toString("UTF-8")
        } finally {
            connection.disconnect()
        }
    }

    private fun licenseStatus(value: String): String {
        val normalized = value.trim().lowercase(Locale.ROOT)
        return if (normalized in approvedLicenses) "APPROVED_FOR_REVIEW" else "REVIEW_REQUIRED"
    }

    private fun isHttpsGitHubUrl(value: String): Boolean =
        runCatching { URL(value).let { it.protocol == "https" && it.host == "github.com" } }.getOrDefault(false)

    private fun safeError(error: Throwable): String =
        (error.message ?: error.javaClass.simpleName).replace(Regex("[\\r\\n]+"), " ").take(180)
}
