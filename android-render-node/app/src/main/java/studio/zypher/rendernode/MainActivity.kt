package studio.zypher.rendernode

import android.app.Activity
import android.app.ActivityManager
import android.content.Context
import android.content.pm.PackageManager
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.GLES20
import android.os.BatteryManager
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.os.SystemClock
import org.pytorch.executorch.EValue
import org.pytorch.executorch.Module
import org.pytorch.executorch.Tensor
import java.io.File
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.TextView
import org.json.JSONObject
import fi.iki.elonen.NanoHTTPD
import java.util.Locale

class MainActivity : Activity() {
    private var server: RenderNodeServer? = null
    private lateinit var statusText: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        statusText = TextView(this).apply {
            textSize = 17f
            gravity = Gravity.CENTER
            text = "Zypher Render Node\\nStarte lokalen Hardware-Scanner …"
            setPadding(32, 32, 32, 32)
        }
        setContentView(LinearLayout(this).apply {
            gravity = Gravity.CENTER
            addView(statusText)
        })
        startLocalServer()
    }

    private fun startLocalServer() {
        try {
            server = RenderNodeServer(this).also { it.start(NanoHTTPD.SOCKET_READ_TIMEOUT, false) }
            statusText.text = "Zypher Render Node aktiv\\n\\nLokaler Hardware-Scanner bereit.\\nhttp://127.0.0.1:8765/health\\nhttp://127.0.0.1:8765/hardware\\n\\nNoch kein Videorendering."
        } catch (error: Exception) {
            statusText.text = "Lokaler Dienst konnte nicht starten: ${error.message}"
        }
    }

    override fun onDestroy() {
        server?.stop()
        server = null
        super.onDestroy()
    }
}

private class RenderNodeServer(private val context: Context) : NanoHTTPD("127.0.0.1", 8765) {
    override fun serve(session: IHTTPSession): Response {
        val origin = session.headers["origin"]
        val allowedOrigin = "https://mervaagaogluuu-crypto.github.io"
        if (origin != null && origin != allowedOrigin) {
            return newFixedLengthResponse(Response.Status.FORBIDDEN, "application/json", """{"error":"Origin not allowed"}""")
        }
        val headers = mapOf(
            "Access-Control-Allow-Origin" to (origin ?: allowedOrigin),
            "Access-Control-Allow-Methods" to "GET, OPTIONS",
            "Access-Control-Allow-Headers" to "content-type",
            "Cache-Control" to "no-store",
            "Vary" to "Origin"
        )
        if (session.method == Method.OPTIONS) {
            return newFixedLengthResponse(Response.Status.OK, "text/plain", "").apply {
                headers.forEach { (key, value) -> addHeader(key, value) }
            }
        }
        if (session.method != Method.GET || session.uri !in listOf("/health", "/status", "/hardware", "/vulkan-test")) {
            return newFixedLengthResponse(Response.Status.NOT_FOUND, "application/json", """{"error":"Not found"}""")
        }
        val payload = when (session.uri) {
            "/health" -> JSONObject()
                .put("service", "zypher-render-node")
                .put("status", "online")
                .put("version", "0.4.0")
            "/hardware" -> hardwareStatus(context)
            "/vulkan-test" -> runVulkanSmokeTest(context)
            else -> deviceStatus(context)
        }
        return newFixedLengthResponse(Response.Status.OK, "application/json", payload.toString()).apply {
            headers.forEach { (key, value) -> addHeader(key, value) }
        }
    }

    private fun runVulkanSmokeTest(context: Context): JSONObject {
        val modelFile = File(context.cacheDir, "vulkan_add_test.pte")
        return try {
            if (!modelFile.exists() || modelFile.length() == 0L) {
                context.assets.open("vulkan_add_test.pte").use { input ->
                    modelFile.outputStream().use { output -> input.copyTo(output) }
                }
            }
            val module = Module.load(modelFile.absolutePath)
            val left = Tensor.fromBlob(floatArrayOf(1f, 2f, 3f, 4f), longArrayOf(4))
            val right = Tensor.fromBlob(floatArrayOf(10f, 20f, 30f, 40f), longArrayOf(4))
            val started = SystemClock.elapsedRealtimeNanos()
            val output = module.forward(EValue.from(left), EValue.from(right))[0].toTensor().getDataAsFloatArray()
            val elapsedMs = (SystemClock.elapsedRealtimeNanos() - started) / 1_000_000.0
            val expected = floatArrayOf(11f, 22f, 33f, 44f)
            val correct = output.size == expected.size && output.indices.all { kotlin.math.abs(output[it] - expected[it]) < 0.001f }
            JSONObject()
                .put("test", "executorch-vulkan-add")
                .put("model", "vulkan_add_test.pte")
                .put("modelExportBackend", "VulkanPartitioner")
                .put("modelLoaded", true)
                .put("inferencePassed", correct)
                .put("output", org.json.JSONArray(output.toList()))
                .put("expected", org.json.JSONArray(expected.toList()))
                .put("resultCorrect", correct)
                .put("inferenceTimeMs", elapsedMs)
                .put("gpuExecutionConfirmed", false)
                .put("note", if (correct) "Vulkan-partitioned model loaded and returned the expected result. Output correctness alone does not prove that the Vulkan delegate executed on the GPU; device-side delegate verification is still required." else "Inference ran, but the output did not match the expected values.")
        } catch (error: Throwable) {
            JSONObject()
                .put("test", "executorch-vulkan-add")
                .put("model", "vulkan_add_test.pte")
                .put("modelLoaded", false)
                .put("inferencePassed", false)
                .put("gpuExecutionConfirmed", false)
                .put("errorType", error.javaClass.simpleName)
                .put("error", error.message ?: "Unknown inference error")
                .put("note", "Vulkan inference test failed. No GPU rendering is enabled.")
        }
    }

    private fun deviceStatus(context: Context): JSONObject {
        val activityManager = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val memory = ActivityManager.MemoryInfo().also { activityManager.getMemoryInfo(it) }
        val battery = context.getSystemService(Context.BATTERY_SERVICE) as BatteryManager
        val power = context.getSystemService(Context.POWER_SERVICE) as PowerManager
        val batteryIntent = context.registerReceiver(null, android.content.IntentFilter(android.content.Intent.ACTION_BATTERY_CHANGED))
        val batteryTemp = batteryIntent?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, -1) ?: -1
        val batteryState = batteryIntent?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        val charging = batteryState == BatteryManager.BATTERY_STATUS_CHARGING || batteryState == BatteryManager.BATTERY_STATUS_FULL
        val thermalStatus = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) power.currentThermalStatus else -1
        return JSONObject()
            .put("device", Build.MODEL)
            .put("manufacturer", Build.MANUFACTURER)
            .put("androidSdk", Build.VERSION.SDK_INT)
            .put("totalRamBytes", memory.totalMem)
            .put("availableRamBytes", memory.availMem)
            .put("lowMemory", memory.lowMemory)
            .put("batteryPercent", battery.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY))
            .put("batteryTemperatureC", if (batteryTemp >= 0) String.format(Locale.US, "%.1f", batteryTemp / 10.0).toDouble() else JSONObject.NULL)
            .put("thermalStatus", thermalStatus)
            .put("charging", charging)
            .put("renderingAvailable", false)
            .put("hardware", hardwareStatus(context))
            .put("note", "Hardware scan only. No model is loaded and no video is rendered yet.")
    }

    private fun hardwareStatus(context: Context): JSONObject {
        val pm = context.packageManager
        val vulkanLevel = featureVersion(pm, PackageManager.FEATURE_VULKAN_HARDWARE_LEVEL)
        val vulkanVersion = featureVersion(pm, PackageManager.FEATURE_VULKAN_HARDWARE_VERSION)
        val socManufacturer = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) Build.SOC_MANUFACTURER else "unknown"
        val socModel = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) Build.SOC_MODEL else "unknown"
        val gpu = readOpenGlInfo()
        val isQualcomm = socManufacturer.contains("qualcomm", ignoreCase = true) ||
            Build.HARDWARE.contains("qcom", ignoreCase = true)
        return JSONObject()
            .put("device", Build.MODEL)
            .put("socManufacturer", socManufacturer)
            .put("socModel", socModel)
            .put("hardwarePlatform", Build.HARDWARE)
            .put("supportedAbis", org.json.JSONArray(Build.SUPPORTED_ABIS))
            .put("openGlEsVersion", gpu.optString("version", "unavailable"))
            .put("gpuRenderer", gpu.optString("renderer", "unavailable"))
            .put("gpuVendor", gpu.optString("vendor", "unavailable"))
            .put("openGlExtensionsRead", gpu.optBoolean("extensionsRead", false))
            .put("vulkanSupported", vulkanLevel > 0 || vulkanVersion > 0)
            .put("vulkanHardwareLevel", vulkanLevel)
            .put("vulkanHardwareVersion", vulkanVersion)
            .put("qualcommPlatformLikely", isQualcomm)
            .put("qnnRuntimeLinked", false)
            .put("qnnAccelerationReady", false)
            .put("renderingAvailable", false)
            .put("interpretation", "GPU and Vulkan are queried from Android graphics capabilities. Qualcomm platform detection does not prove that the QNN runtime or an NPU delegate is installed.")
    }

    private fun featureVersion(pm: PackageManager, feature: String): Int {
        return try {
            pm.getSystemAvailableFeatures()
                .firstOrNull { it.name == feature }?.version ?: 0
        } catch (_: Exception) {
            0
        }
    }

    private fun readOpenGlInfo(): JSONObject {
        val result = JSONObject()
        var display = EGL14.EGL_NO_DISPLAY
        var surface = EGL14.EGL_NO_SURFACE
        var glContext = EGL14.EGL_NO_CONTEXT
        try {
            display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
            if (display == EGL14.EGL_NO_DISPLAY) return result
            val version = IntArray(2)
            if (!EGL14.eglInitialize(display, version, 0, version, 1)) return result
            val configAttributes = intArrayOf(
                EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
                EGL14.EGL_RED_SIZE, 8,
                EGL14.EGL_GREEN_SIZE, 8,
                EGL14.EGL_BLUE_SIZE, 8,
                EGL14.EGL_NONE
            )
            val configs = arrayOfNulls<EGLConfig>(1)
            val configCount = IntArray(1)
            if (!EGL14.eglChooseConfig(display, configAttributes, 0, configs, 0, 1, configCount, 0) || configCount[0] == 0) return result
            val contextAttributes = intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE)
            glContext = EGL14.eglCreateContext(display, configs[0], EGL14.EGL_NO_CONTEXT, contextAttributes, 0)
            if (glContext == EGL14.EGL_NO_CONTEXT) return result
            val surfaceAttributes = intArrayOf(EGL14.EGL_WIDTH, 1, EGL14.EGL_HEIGHT, 1, EGL14.EGL_NONE)
            surface = EGL14.eglCreatePbufferSurface(display, configs[0], surfaceAttributes, 0)
            if (surface == EGL14.EGL_NO_SURFACE) return result
            if (!EGL14.eglMakeCurrent(display, surface, surface, glContext)) return result
            result.put("version", GLES20.glGetString(GLES20.GL_VERSION) ?: "unknown")
            result.put("renderer", GLES20.glGetString(GLES20.GL_RENDERER) ?: "unknown")
            result.put("vendor", GLES20.glGetString(GLES20.GL_VENDOR) ?: "unknown")
            result.put("extensionsRead", !GLES20.glGetString(GLES20.GL_EXTENSIONS).isNullOrBlank())
        } catch (error: Exception) {
            result.put("error", error.javaClass.simpleName + ": " + (error.message ?: "unknown"))
        } finally {
            if (display != EGL14.EGL_NO_DISPLAY) {
                if (surface != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(display, surface)
                if (glContext != EGL14.EGL_NO_CONTEXT) EGL14.eglDestroyContext(display, glContext)
                EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
                EGL14.eglTerminate(display)
            }
        }
        return result
    }
}
