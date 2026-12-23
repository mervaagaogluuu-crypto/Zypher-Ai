package studio.zypher.rendernode

import android.content.Context
import android.os.PowerManager
import org.json.JSONObject
import java.security.MessageDigest

/**
 * Validates the local generator package envelope. This does not execute a model.
 * Task-specific preprocessing, inference, decoding and end-to-end output validation
 * remain separate gates before generation can be enabled.
 */
internal object GeneratorModelPackage {
    private const val MANIFEST = "zypher_generator_model.json"
    private const val REQUIRED_RUNTIME = "executorch-1.5.1"

    fun inspect(
        context: Context,
        availableRamBytes: Long,
        lowMemory: Boolean,
        thermalStatus: Int,
        vulkanSupported: Boolean
    ): JSONObject {
        val result = JSONObject()
            .put("manifest", MANIFEST)
            .put("runtimeRequired", REQUIRED_RUNTIME)
            .put("packageValid", false)
            .put("generationEnabled", false)
        val manifestText = runCatching {
            context.assets.open(MANIFEST).bufferedReader(Charsets.UTF_8).use { it.readText() }
        }.getOrNull() ?: return result.put("status", "blocked_no_generator_manifest")

        return runCatching {
            val manifest = JSONObject(manifestText)
            val task = manifest.optString("task")
            require(manifest.optInt("schemaVersion") == 1) { "unsupported_schema_version" }
            require(task == "image" || task == "video") { "unsupported_task" }
            require(manifest.optString("modelId").isNotBlank()) { "missing_model_id" }
            require(manifest.optBoolean("trained", false)) { "model_not_declared_trained" }
            require(manifest.optString("runtime") == REQUIRED_RUNTIME) { "runtime_mismatch" }
            val license = manifest.optJSONObject("license") ?: error("missing_license_record")
            require(license.optBoolean("reviewed", false)) { "license_not_reviewed" }
            require(license.optString("identifier").isNotBlank()) { "missing_license_identifier" }
            require(license.optBoolean("localUseAllowed", false)) { "local_use_not_allowed" }
            val minimumRam = manifest.optLong("minimumAvailableRamBytes", Long.MAX_VALUE)
            require(minimumRam > 0L) { "invalid_minimum_ram" }
            require(!lowMemory && availableRamBytes >= minimumRam) { "insufficient_memory" }
            require(thermalStatus < PowerManager.THERMAL_STATUS_SEVERE || thermalStatus == -1) { "thermal_guard_blocked" }

            val artifacts = manifest.optJSONObject("artifacts") ?: error("missing_artifacts")
            fun verifiedArtifact(key: String): String? {
                val entry = artifacts.optJSONObject(key) ?: return null
                val asset = entry.optString("asset")
                val expected = entry.optString("sha256").lowercase()
                if (asset.isBlank() || !expected.matches(Regex("[0-9a-f]{64}"))) return null
                val actual = runCatching {
                    context.assets.open(asset).use { input ->
                        val digest = MessageDigest.getInstance("SHA-256")
                        val buffer = ByteArray(64 * 1024)
                        while (true) {
                            val count = input.read(buffer)
                            if (count < 0) break
                            digest.update(buffer, 0, count)
                        }
                        digest.digest().joinToString("") { "%02x".format(it.toInt() and 0xff) }
                    }
                }.getOrNull() ?: return null
                return asset.takeIf { actual == expected }
            }

            val vulkanAsset = verifiedArtifact("vulkan")
            val cpuAsset = verifiedArtifact("cpu")
            val selectedBackend = when {
                vulkanSupported && vulkanAsset != null -> "vulkan"
                cpuAsset != null -> "cpu"
                else -> error("no_verified_compatible_backend_artifact")
            }
            result
                .put("modelId", manifest.getString("modelId"))
                .put("task", task)
                .put("licenseIdentifier", license.getString("identifier"))
                .put("minimumAvailableRamBytes", minimumRam)
                .put("cpuArtifactVerified", cpuAsset != null)
                .put("vulkanArtifactVerified", vulkanAsset != null)
                .put("selectedBackend", selectedBackend)
                .put("packageValid", true)
                .put("generationEnabled", false)
                .put("status", "package_valid_generation_pipeline_not_yet_verified")
        }.getOrElse { error ->
            result
                .put("packageValid", false)
                .put("generationEnabled", false)
                .put("status", "blocked_invalid_generator_package")
                .put("reason", error.message ?: "package_validation_failed")
        }
    }
}
