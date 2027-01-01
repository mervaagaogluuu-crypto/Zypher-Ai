package studio.zypher.rendernode

import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import java.net.HttpURLConnection
import java.security.MessageDigest

/** Optional additive channel for genuine text-to-image training pairs. */
internal object TextToImagePairMetadata {
    data class Pair(val prompt: String, val promptSha256: String)

    fun looksLikePairSource(title: String, sourcePage: String): Boolean {
        val value = "$title $sourcePage".lowercase()
        return listOf("prompt", "text-to-image", "text2image", "diffusion", "dataset",
            "huggingface", "laion", "diffusiondb", "lexica", "image-generation").any(value::contains)
    }

    fun extractForImage(html: String, imageUrl: String): Pair? {
        val objects = mutableListOf<JSONObject>()
        fun collect(value: Any?, depth: Int = 0) {
            if (depth > 14) return
            when (value) {
                is JSONObject -> {
                    objects += value
                    val keys = value.keys()
                    while (keys.hasNext()) collect(value.opt(keys.next()), depth + 1)
                }
                is JSONArray -> for (i in 0 until value.length()) collect(value.opt(i), depth + 1)
            }
        }
        val scripts = Regex("(?is)<script\\b[^>]*type\\s*=\\s*[\"'](?:application/ld\\+json|application/json)[\"'][^>]*>(.*?)</script>")
        scripts.findAll(html).forEach { match ->
            runCatching { collect(JSONTokener(match.groupValues[1].trim()).nextValue()) }
        }
        fun scalar(value: Any?): String = when (value) {
            is String -> value.trim()
            is JSONObject -> value.optString("url").ifBlank { value.optString("@id") }
            else -> ""
        }
        fun containsImage(value: Any?, depth: Int = 0): Boolean {
            if (depth > 8) return false
            return when (value) {
                is String -> value == imageUrl
                is JSONObject -> {
                    val keys = value.keys()
                    var found = false
                    while (keys.hasNext() && !found) {
                        val key = keys.next()
                        val child = value.opt(key)
                        if (key.lowercase() in setOf("image", "imageurl", "contenturl", "mediaurl", "src", "url") &&
                            scalar(child) == imageUrl) found = true
                        else if (containsImage(child, depth + 1)) found = true
                    }
                    found
                }
                is JSONArray -> (0 until value.length()).any { containsImage(value.opt(it), depth + 1) }
                else -> false
            }
        }
        val promptKeys = listOf("prompt", "text_prompt", "textPrompt", "generation_prompt",
            "generationPrompt", "positive_prompt", "positivePrompt", "prompt_text")
        for (item in objects) {
            val prompt = promptKeys.asSequence().map { item.optString(it).trim() }
                .firstOrNull { it.length in 8..4000 }.orEmpty()
            if (prompt.isBlank() || !containsImage(item)) continue
            val licenseRaw = scalar(item.opt("license"))
            val licenseUrl = scalar(item.opt("licenseUrl")).ifBlank {
                if (licenseRaw.startsWith("https://", true)) licenseRaw else ""
            }
            val licenseName = if (licenseRaw.startsWith("https://", true)) "" else licenseRaw
            val usageTerms = scalar(item.opt("usageTerms"))
            val promptLicenseEvidence = listOf(licenseName, licenseUrl, usageTerms)
                .joinToString(" ").lowercase()
            // Prompt metadata is a separate training signal. Keep it stricter than
            // the image catalog: ShareAlike obligations are not accepted for prompt pairs.
            val shareAlike = promptLicenseEvidence.contains("by-sa") ||
                promptLicenseEvidence.contains("attribution-sharealike") ||
                promptLicenseEvidence.contains("attribution share alike")
            val decision = PublicWebMediaCatalog.imageLicenseDecision(
                licenseName, licenseUrl, "", usageTerms
            )
            if (shareAlike || !PublicWebMediaCatalog.isImageLicenseApprovedForTraining(decision)) continue
            val digest = MessageDigest.getInstance("SHA-256")
                .digest(prompt.toByteArray(Charsets.UTF_8))
                .joinToString("") { "%02x".format(it) }
            return Pair(prompt, digest)
        }
        return null
    }

    fun fetchForImage(
        sourcePage: String,
        imageUrl: String,
        shouldStop: () -> Boolean = { Thread.currentThread().isInterrupted }
    ): Pair? {
        if (shouldStop()) throw InterruptedException("Text-Bild-Paarsuche abgebrochen.")
        if (!sourcePage.startsWith("https://", true)) return null
        var connection: HttpURLConnection? = null
        return try {
            connection = PublicWebMediaCatalog.openPublicConnection(
                sourcePage, connectTimeoutMs = 2_500, readTimeoutMs = 2_500,
                shouldStop = shouldStop,
                requestHeaders = mapOf("Accept" to "text/html,application/ld+json,application/json")
            )
            if (connection.responseCode !in 200..299) return null
            val output = StringBuilder()
            var total = 0
            connection.inputStream.use { input ->
                val buffer = ByteArray(8192)
                while (true) {
                    if (shouldStop()) throw InterruptedException("Text-Bild-Paarsuche abgebrochen.")
                    val count = input.read(buffer)
                    if (count < 0) break
                    total += count
                    if (total > 1_500_000) return null
                    output.append(String(buffer, 0, count, Charsets.UTF_8))
                }
            }
            extractForImage(output.toString(), imageUrl)
        } catch (error: InterruptedException) {
            throw error
        } catch (_: Throwable) {
            null
        } finally {
            connection?.let { PublicWebMediaCatalog.disconnectPublicConnection(it) }
        }
    }
}
