package studio.zypher.rendernode

import android.app.ActivityManager
import android.content.Context
import android.os.BatteryManager
import android.os.Build
import android.os.PowerManager
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest

/**
 * Fail-closed runtime gate for the first Zypher-owned text-to-video model.
 *
 * This class deliberately does not fabricate frames or substitute a remote model.
 * Generation is unavailable until a fully trained, quality-gated, locally packaged
 * model bundle is present. The bundle format is versioned so the exporter and
 * inference graph cannot silently drift apart.
 */
internal object ZypherVideoGenerationRuntime {
    private const val BUNDLE_DIR = "zypher_video_v001"
    private const val MANIFEST = "manifest.json"
    private const val MIN_FREE_RAM_BYTES = 512L * 1024L * 1024L
    private const val MIN_BATTERY_PERCENT = 15

    data class BundleStatus(
        val ready: Boolean,
        val message: String,
        val modelVersion: String = "zypher-video-v001",
        val trainingSteps: Long = 0L,
        val checkpointSha256: String = "",
        val filesVerified: Int = 0
    ) {
        fun toJson(): JSONObject = JSONObject()
            .put("component", "zypher-android-video-generation")
            .put("ready", ready)
            .put("status", if (ready) "model_bundle_verified" else "waiting_for_trained_model")
            .put("message", message)
            .put("modelVersion", modelVersion)
            .put("trainingSteps", trainingSteps)
            .put("checkpointSha256", checkpointSha256)
            .put("filesVerified", filesVerified)
            .put("remoteFallbackAllowed", false)
    }

    fun inspect(context: Context): BundleStatus {
        val bundle = File(context.filesDir, BUNDLE_DIR)
        val manifestFile = File(bundle, MANIFEST)
        if (!manifestFile.isFile) {
            return BundleStatus(
                ready = false,
                message = "Noch kein trainiertes Zypher-Video-Modell installiert. Erwartet wird ein lokal trainiertes, qualitätsgeprüftes Modellpaket."
            )
        }

        return runCatching {
            val manifest = JSONObject(manifestFile.readText())
            require(manifest.optString("format") == "zypher-video-bundle-v1") {
                "Unbekanntes Modellpaketformat."
            }
            require(manifest.optString("model") == "zypher-video-diffusion-v001") {
                "Das Modellpaket gehört nicht zum Zypher-Video-Diffusionsmodell."
            }
            require(manifest.optBoolean("trained_from_scratch", false)) {
                "Das Modell ist nicht als vollständig Zypher-eigen trainiert gekennzeichnet."
            }
            require(!manifest.optBoolean("smoke_test_only", true)) {
                "Ein synthetischer Smoke-Test-Checkpoint darf keine Videos erzeugen."
            }
            require(manifest.optBoolean("quality_gate_passed", false)) {
                "Die unabhängige Prompt-/Video-Qualitätsprüfung fehlt."
            }
            val steps = manifest.optLong("training_steps", 0L)
            require(steps > 0L) { "Das Modellpaket enthält keine echten Trainingsschritte." }

            val files = manifest.getJSONObject("files")
            val required = listOf("denoiser.pte", "conditioner.pte", "decoder.pte")
            var verified = 0
            required.forEach { name ->
                val expected = files.optString(name)
                require(expected.matches(Regex("(?i)[a-f0-9]{64}"))) {
                    "SHA-256 fehlt oder ist ungültig für $name."
                }
                val file = File(bundle, name)
                require(file.isFile && file.length() > 0L) { "Modellkomponente fehlt: $name." }
                require(sha256(file).equals(expected, ignoreCase = true)) {
                    "SHA-256-Prüfung fehlgeschlagen: $name."
                }
                verified++
            }
            BundleStatus(
                ready = true,
                message = "Lokales Zypher-Modellpaket und alle drei Komponenten wurden verifiziert.",
                trainingSteps = steps,
                checkpointSha256 = manifest.optString("checkpoint_sha256"),
                filesVerified = verified
            )
        }.getOrElse { error ->
            BundleStatus(
                ready = false,
                message = "Modellpaket gesperrt: ${error.message ?: "Validierung fehlgeschlagen"}"
            )
        }
    }

    fun checkDeviceSafety(context: Context): String? {
        val manager = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val memory = ActivityManager.MemoryInfo().also(manager::getMemoryInfo)
        if (memory.lowMemory || memory.availMem < MIN_FREE_RAM_BYTES) {
            return "Zu wenig freier Arbeitsspeicher für lokale Videogenerierung."
        }
        val batteryIntent = context.registerReceiver(
            null, android.content.IntentFilter(android.content.Intent.ACTION_BATTERY_CHANGED)
        )
        val battery = context.getSystemService(Context.BATTERY_SERVICE) as BatteryManager
        val level = battery.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
        val status = batteryIntent?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        val charging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
            status == BatteryManager.BATTERY_STATUS_FULL
        if (level < 0 && !charging) {
            return "Akkustand konnte nicht zuverlässig gelesen werden. Lokale Videogenerierung bleibt vorsichtshalber gesperrt."
        }
        if (level in 0 until MIN_BATTERY_PERCENT && !charging) {
            return "Akkustand unter 15 %. Bitte laden, bevor lokal gerendert wird."
        }
        val power = context.getSystemService(Context.POWER_SERVICE) as PowerManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q &&
            power.currentThermalStatus >= PowerManager.THERMAL_STATUS_SEVERE) {
            return "Gerät ist thermisch stark belastet. Videogenerierung wurde zum Schutz gesperrt."
        }
        return null
    }

    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().buffered().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }
}
