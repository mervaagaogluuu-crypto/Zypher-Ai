package studio.zypher.rendernode

import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.Locale

/**
 * Bounded, read-only ingestion of public technical documentation.
 * This stage never executes code, installs packages, or downloads model weights.
 * Extracted examples remain pending until ResearchTextLearner updates and verifies its checkpoint.
 */
internal object ResearchContentPipeline {
    private const val MAX_BYTES = 256 * 1024
    private const val CONNECT_TIMEOUT_MS = 10_000
    private const val READ_TIMEOUT_MS = 12_000
    private val categories = linkedMapOf(
        "diffusion" to listOf("diffusion", "denoising", "noise schedule"),
        "transformer" to listOf("transformer", "attention", "self-attention"),
        "temporal" to listOf("temporal", "motion", "video frame", "sequence"),
        "latent" to listOf("latent", "autoencoder", "vae"),
        "flow" to listOf("flow matching", "rectified flow"),
        "autoregressive" to listOf("autoregressive", "next token", "next-frame")
    )

    fun extract(provider: String, sourceId: String, licenseStatus: String): JSONObject {
        val key = "$provider:$sourceId"
        if (licenseStatus != "APPROVED_FOR_REVIEW") {
            return JSONObject().put("sourceId", key).put("state", "BLOCKED")
                .put("stages", JSONArray().put("FOUND").put("REVIEWED").put("BLOCKED"))
                .put("reason", "Lizenz/Provenienz ist nicht für die Inhaltsübernahme freigegeben.")
        }
        return try {
            val url = contentUrl(provider, sourceId)
            val text = fetch(url)
            val normalized = normalize(text)
            val examples = buildExamples(normalized, key)
            if (normalized.length < 120 || examples.length() == 0) {
                JSONObject().put("sourceId", key).put("state", "SKIPPED")
                    .put("stages", JSONArray().put("FOUND").put("REVIEWED").put("CONTENT_EXTRACTED").put("SKIPPED"))
                    .put("reason", "Kein ausreichender, schema-validierbarer technischer Inhalt im README/Model-Card gefunden.")
                    .put("contentChars", normalized.length)
            } else {
                val digest = MessageDigest.getInstance("SHA-256")
                    .digest(normalized.toByteArray(StandardCharsets.UTF_8))
                    .joinToString("") { "%02x".format(it) }
                JSONObject()
                    .put("sourceId", key)
                    .put("state", "DATASET_CREATED")
                    .put("stages", JSONArray().put("FOUND").put("REVIEWED").put("CONTENT_EXTRACTED").put("DATASET_CREATED"))
                    .put("contentState", "CONTENT_EXTRACTED")
                    .put("contentSha256", digest)
                    .put("contentChars", normalized.length)
                    .put("examples", examples)
                    .put("exampleCount", examples.length())
                    .put("trainingState", "PENDING")
                    .put("trainingReason", "Wartet auf das lokale Textmodell; noch nicht als gelernt gezählt.")
            }
        } catch (error: Throwable) {
            JSONObject().put("sourceId", key).put("state", "FAILED")
                .put("stages", JSONArray().put("FOUND").put("REVIEWED").put("FAILED"))
                .put("reason", (error.message ?: error.javaClass.simpleName).replace(Regex("[\\r\\n]+"), " ").take(180))
        }
    }

    private fun contentUrl(provider: String, sourceId: String): String {
        require(Regex("^[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+$").matches(sourceId)) { "Ungültige Quellkennung." }
        return when (provider) {
            "github" -> "https://api.github.com/repos/$sourceId/readme"
            "huggingface" -> "https://huggingface.co/$sourceId/raw/main/README.md"
            else -> throw IllegalArgumentException("Provider nicht freigegeben.")
        }
    }

    private fun fetch(address: String): String {
        val url = URL(address)
        require(url.protocol == "https") { "Nur HTTPS ist erlaubt." }
        require(url.host == "api.github.com" || url.host == "huggingface.co") { "Quellhost nicht freigegeben." }
        val connection = (url.openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = CONNECT_TIMEOUT_MS
            readTimeout = READ_TIMEOUT_MS
            instanceFollowRedirects = false
            setRequestProperty("User-Agent", "Zypher-AI-Research/1.0")
            setRequestProperty("Accept", if (url.host == "api.github.com") "application/vnd.github.raw+json" else "text/plain")
            setRequestProperty("Accept-Encoding", "identity")
        }
        try {
            val status = connection.responseCode
            if (status !in 200..299) throw IllegalStateException("HTTP $status beim Lesen des öffentlichen Dokuments.")
            if (connection.contentLengthLong > MAX_BYTES) throw IllegalStateException("Dokument überschreitet 256 KiB.")
            val output = ByteArrayOutputStream()
            connection.inputStream.use { input ->
                val buffer = ByteArray(4096)
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    if (output.size() + count > MAX_BYTES) throw IllegalStateException("Dokument überschreitet 256 KiB.")
                    output.write(buffer, 0, count)
                }
            }
            return output.toString("UTF-8")
        } finally {
            connection.disconnect()
        }
    }

    private fun normalize(raw: String): String = raw
        .replace(Regex("(?s)<!--.*?-->"), " ")
        .replace(Regex("(?s)\u0060\u0060\u0060.*?\u0060\u0060\u0060"), " ")
        .replace(Regex("<[^>]+>"), " ")
        .replace(Regex("!\\[[^]]*]\\([^)]*\\)"), " ")
        .replace(Regex("\\[([^]]+)]\\([^)]*\\)"), "$1")
        .replace(Regex("[#>*_\\u0060]"), " ")
        .replace(Regex("\\s+"), " ")
        .trim()
        .take(100_000)

    private fun buildExamples(text: String, sourceId: String): JSONArray {
        val sentences = Regex("(?<=[.!?])\\s+|(?<=;)\\s+|(?<=:)\\s+")
            .split(text)
        val output = JSONArray()
        val seen = hashSetOf<String>()
        for (sentence in sentences) {
            val clean = sentence.trim()
            if (clean.length !in 45..1200) continue
            val lower = clean.lowercase(Locale.ROOT)
            val labels = categories.filterValues { terms -> terms.any { lower.contains(it) } }.keys
            if (labels.isEmpty()) continue
            val signature = clean.lowercase(Locale.ROOT).take(180)
            if (!seen.add(signature)) continue
            val example = JSONObject()
                .put("sourceId", sourceId)
                .put("text", clean.take(1000))
                .put("labels", JSONArray(labels))
                .put("schemaVersion", 1)
            require(example.optString("sourceId").isNotBlank())
            require(example.optString("text").length >= 45)
            require((example.optJSONArray("labels")?.length() ?: 0) > 0)
            output.put(example)
            if (output.length() >= 24) break
        }
        return output
    }
}
