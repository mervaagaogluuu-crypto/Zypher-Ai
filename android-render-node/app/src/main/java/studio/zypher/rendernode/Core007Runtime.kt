package studio.zypher.rendernode

import android.app.ActivityManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.PowerManager
import org.json.JSONArray
import org.json.JSONObject

/**
 * Core 0.07 adaptive runtime preflight.
 *
 * This class selects a backend only for an installed model artifact. It deliberately
 * does not treat the untrained Core 0.06 validation network as a generative model.
 * A future trained image/video model must ship a signed manifest and matching
 * CPU/Vulkan artifacts before it can become runnable.
 */
internal object Core007Runtime {
    private const val MIN_AVAILABLE_RAM_BYTES = 256L * 1024L * 1024L

    internal enum class Backend { VULKAN, CPU, UNAVAILABLE }

    internal fun chooseBackend(
        vulkanSupported: Boolean,
        vulkanArtifactPresent: Boolean,
        cpuArtifactPresent: Boolean,
        availableRamBytes: Long,
        lowMemory: Boolean,
        thermalStatus: Int
    ): Backend {
        if (lowMemory || availableRamBytes < MIN_AVAILABLE_RAM_BYTES) return Backend.UNAVAILABLE
        if (thermalStatus >= PowerManager.THERMAL_STATUS_SEVERE) return Backend.UNAVAILABLE
        if (vulkanSupported && vulkanArtifactPresent) return Backend.VULKAN
        if (cpuArtifactPresent) return Backend.CPU
        return Backend.UNAVAILABLE
    }

    fun inspect(context: Context): JSONObject {
        val activityManager = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val memory = ActivityManager.MemoryInfo().also { activityManager.getMemoryInfo(it) }
        val power = context.getSystemService(Context.POWER_SERVICE) as PowerManager
        val thermalStatus = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            power.currentThermalStatus
        } else {
            -1
        }
        val features = context.packageManager.systemAvailableFeatures
        val vulkanSupported = features.any {
            it.name == PackageManager.FEATURE_VULKAN_HARDWARE_LEVEL ||
                it.name == PackageManager.FEATURE_VULKAN_HARDWARE_VERSION
        }
        val assets = (context.assets.list("") ?: emptyArray()).toSet()
        val cpuValidationPresent = assets.contains("zypher_core_mlp_v006.pte")
        val vulkanValidationPresent = assets.contains("zypher_core_mlp_v006_vulkan.pte")
        val validationBackend = chooseBackend(
            vulkanSupported = vulkanSupported,
            vulkanArtifactPresent = vulkanValidationPresent,
            cpuArtifactPresent = cpuValidationPresent,
            availableRamBytes = memory.availMem,
            lowMemory = memory.lowMemory,
            thermalStatus = thermalStatus
        )
        val videoManifestPresent = assets.contains("zypher_video_model.json")
        val videoWeightsPresent = assets.any {
            it.startsWith("zypher_video_") && (it.endsWith(".pte") || it.endsWith(".safetensors"))
        }
        val videoModelReady = videoManifestPresent && videoWeightsPresent

        return JSONObject()
            .put("coreVersion", "0.07")
            .put("runtimeProfile", "adaptive-preflight")
            .put("device", Build.MODEL)
            .put("manufacturer", Build.MANUFACTURER)
            .put("androidSdk", Build.VERSION.SDK_INT)
            .put("supportedAbis", JSONArray(Build.SUPPORTED_ABIS))
            .put("cpuCoreCount", Runtime.getRuntime().availableProcessors())
            .put("totalRamBytes", memory.totalMem)
            .put("availableRamBytes", memory.availMem)
            .put("lowMemory", memory.lowMemory)
            .put("minimumAvailableRamBytes", MIN_AVAILABLE_RAM_BYTES)
            .put("thermalStatus", thermalStatus)
            .put("vulkanHardwareSupported", vulkanSupported)
            .put("validationCpuArtifactPresent", cpuValidationPresent)
            .put("validationVulkanArtifactPresent", vulkanValidationPresent)
            .put("validationBackendSelected", validationBackend.name.lowercase())
            .put("validationModelTrained", false)
            .put("validationModelPurpose", "backend-validation-only")
            .put("videoModelManifestPresent", videoManifestPresent)
            .put("videoModelWeightsPresent", videoWeightsPresent)
            .put("videoGenerationReady", videoModelReady)
            .put("generatorModelPackage", GeneratorModelPackage.inspect(
                context = context,
                availableRamBytes = memory.availMem,
                lowMemory = memory.lowMemory,
                thermalStatus = thermalStatus,
                vulkanSupported = vulkanSupported
            ))
            .put(
                "videoGenerationStatus",
                if (videoModelReady) "manifest_and_weights_present_but_not_yet_runtime_verified"
                else "blocked_no_trained_video_model_package"
            )
            .put(
                "selectionPolicy",
                "Prefer Vulkan only when hardware and the model's Vulkan artifact are both present; otherwise use CPU when its model artifact is present. Block execution under low-memory or severe thermal conditions."
            )
            .put(
                "importantLimit",
                "This is capability and artifact preflight only. It does not execute inference, train a model, or enable generation."
            )
    }
}
