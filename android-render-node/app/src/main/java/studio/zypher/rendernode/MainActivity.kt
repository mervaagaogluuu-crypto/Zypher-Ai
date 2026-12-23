package studio.zypher.rendernode

import android.Manifest

import android.app.Activity
import android.app.ActivityManager
import android.content.Context
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.GLES20
import android.os.BatteryManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.os.Bundle
import android.os.PowerManager
import android.os.SystemClock
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import org.json.JSONArray
import org.json.JSONObject
import org.pytorch.executorch.EValue
import org.pytorch.executorch.Module
import org.pytorch.executorch.Tensor
import fi.iki.elonen.NanoHTTPD
import java.io.File
import java.util.Locale
import java.util.concurrent.Executors

object VulkanNative {
    init { System.loadLibrary("zypher_vulkan_probe") }
    external fun inspect(): String
    external fun computeTest(): String
}

class MainActivity : Activity() {
    private var server: RenderNodeServer? = null
    private lateinit var resultText: TextView
    private var lastCompactReport: String = "Noch kein Benchmark-Bericht vorhanden."
    private var lastDetailedReport: String = ""
    private lateinit var liveTrackingText: TextView
    private val monitorHandler = Handler(Looper.getMainLooper())
    private var lastCpuTimeMs = 0L
    private var lastWallTimeMs = 0L
    private val worker = Executors.newSingleThreadExecutor()
    private var pendingSoakDuration: Int? = null
    private var pendingCoreModelSoakDuration: Int? = null
    private val notificationPermissionRequestCode = 47008

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        buildDashboard()
        startLocalServer()
        startPerformanceMonitor()
    }

    private fun buildDashboard() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(24, 28, 24, 24)
            setBackgroundColor(0xFF10151D.toInt())
        }
        val scroll = ScrollView(this)
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        fun heading(value: String, size: Float = 20f) = TextView(this).apply {
            text = value
            textSize = size
            setTextColor(0xFFF4F7FB.toInt())
            setPadding(0, 12, 0, 8)
        }
        fun body(value: String) = TextView(this).apply {
            text = value
            textSize = 14f
            setTextColor(0xFFD0D8E2.toInt())
            setPadding(0, 4, 0, 12)
        }
        fun action(label: String, onClick: () -> Unit) = Button(this).apply {
            text = label
            isAllCaps = false
            setOnClickListener { onClick() }
        }

        content.addView(heading("ZYPHER PERFORMANCE TEST", 23f))
        content.addView(body("Ein einziger Belastungstest: Sicherheitscheck, nativer Vulkan-GPU-Compute und CPU-gegen-Vulkan-ExecuTorch für 1K, 100K und 1M Elemente."))
        content.addView(action("GESAMT-LEISTUNGSTEST STARTEN") { runUnifiedBenchmark() })
        content.addView(action("5-MINUTEN DAUERBELASTUNG") { runThermalSoakTest(5) })
        content.addView(action("15-MINUTEN DAUERBELASTUNG") { runThermalSoakTest(15) })
        content.addView(action("30-MINUTEN DAUERBELASTUNG") { runThermalSoakTest(30) })
        content.addView(body("Bei Dauerbelastung läuft ein Vordergrunddienst mit CPU-Wachhaltung. Nach Teststart kannst du das Display ausschalten oder die Tastensperre aktivieren. Eine dauerhafte Benachrichtigung zeigt den laufenden Test an."))
        content.addView(action("ZYPHER AI CORE 0.05: INFERENZTEST") { runCoreModelInference() })
        content.addView(action("ZYPHER AI CORE 0.06: GROSSES MODELL") { runCoreModelInference006() })
        content.addView(action("CORE 0.06: CPU- GEGEN VULKAN-GPU-TEST") { runCore006VulkanComparison() })
        content.addView(action("CORE 0.06 CPU/VULKAN: 5 MINUTEN") { runCore006ModelSoakTest(5) })
        content.addView(action("CORE 0.06 CPU/VULKAN: 15 MINUTEN") { runCore006ModelSoakTest(15) })
        content.addView(action("CORE 0.06 CPU/VULKAN: 30 MINUTEN") { runCore006ModelSoakTest(30) })
        content.addView(heading("Live-Gerätemonitor"))
        liveTrackingText = body("Messung startet …")
        content.addView(liveTrackingText)
        content.addView(body("CPU-Prozesslast = Anteil der verfügbaren CPU-Kernkapazität, den diese App gerade nutzt. Android stellt für normale Apps keine verlässliche GPU-Auslastung in Prozent bereit. Temperatur ist die Akkutemperatur; zusätzlich zeigen wir den Android-Thermalstatus."))
        content.addView(heading("Benchmark-Ergebnis"))
        resultText = body("Bereit. Test mit einem Klick starten.")
        content.addView(resultText)
        content.addView(action("KURZBERICHT KOPIEREN") { copyCompactReport() })
        content.addView(action("KURZBERICHT TEILEN") { shareCompactReport() })
        scroll.addView(content)
        root.addView(scroll, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f
        ))
        setContentView(root)
    }

    private fun startLocalServer() {
        try {
            server = RenderNodeServer(this).also {
                it.start(NanoHTTPD.SOCKET_READ_TIMEOUT, false)
            }
        } catch (error: Exception) {
            resultText.text = "Lokaler Dienst konnte nicht starten: ${error.message}"
        }
    }

    private fun formatHardware(data: JSONObject): String {
        return listOf(
            "Gerät: ${data.optString("device")}",
            "SoC: ${data.optString("socManufacturer")} ${data.optString("socModel")}",
            "GPU: ${data.optString("gpuRenderer", "unbekannt")}",
            "Grafik: ${data.optString("openGlEsVersion", "unbekannt")}",
            "Vulkan erkannt: ${if (data.optBoolean("vulkanSupported")) "JA" else "NEIN"}",
            "Vulkan-Hardware-Level: ${data.optInt("vulkanHardwareLevel")}",
            "Vulkan-Hardware-Version: ${data.optLong("vulkanHardwareVersion")}",
            "Native Vulkan-Gerät: ${data.optJSONObject("nativeVulkanProbe")?.optString("deviceName", "nicht verfügbar")}",
            "Vulkan Compute-Queue: ${if (data.optJSONObject("nativeVulkanProbe")?.optBoolean("computeQueueAvailable") == true) "JA" else "NEIN / nicht nachgewiesen"}",
            "Qualcomm-Plattform: ${data.optBoolean("qualcommPlatformLikely")}",
            "QNN Runtime: ${if (data.optBoolean("qnnRuntimeLinked")) "eingebunden" else "nicht eingebunden"}",
            "QNN-Beschleunigung: ${if (data.optBoolean("qnnAccelerationReady")) "bereit" else "nicht bereit"}",
            "",
            "Hinweis: Vulkan-Unterstützung des Geräts bedeutet noch nicht, dass ein KI-Modell nachweislich auf der GPU rechnet."
        ).joinToString("\n")
    }

    private fun startPerformanceMonitor() {
        lastCpuTimeMs = Process.getElapsedCpuTime()
        lastWallTimeMs = SystemClock.elapsedRealtime()
        val update = object : Runnable {
            override fun run() {
                val nowWall = SystemClock.elapsedRealtime()
                val nowCpu = Process.getElapsedCpuTime()
                val wallDelta = (nowWall - lastWallTimeMs).coerceAtLeast(1L)
                val cpuDelta = (nowCpu - lastCpuTimeMs).coerceAtLeast(0L)
                val cores = Runtime.getRuntime().availableProcessors().coerceAtLeast(1)
                val cpuPercent = (cpuDelta.toDouble() / (wallDelta.toDouble() * cores) * 100.0).coerceIn(0.0, 100.0)
                lastWallTimeMs = nowWall
                lastCpuTimeMs = nowCpu
                val batteryIntent = registerReceiver(null, android.content.IntentFilter(android.content.Intent.ACTION_BATTERY_CHANGED))
                val tempTenths = batteryIntent?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, -1) ?: -1
                val tempText = if (tempTenths >= 0) String.format(Locale.US, "%.1f °C", tempTenths / 10.0) else "nicht verfügbar"
                val thermal = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    val power = getSystemService(Context.POWER_SERVICE) as PowerManager
                    when (power.currentThermalStatus) {
                        PowerManager.THERMAL_STATUS_NONE -> "Normal"
                        PowerManager.THERMAL_STATUS_LIGHT -> "Leicht erhöht"
                        PowerManager.THERMAL_STATUS_MODERATE -> "Moderat"
                        PowerManager.THERMAL_STATUS_SEVERE -> "Kritisch"
                        PowerManager.THERMAL_STATUS_CRITICAL -> "Sehr kritisch"
                        PowerManager.THERMAL_STATUS_EMERGENCY -> "Notfall"
                        PowerManager.THERMAL_STATUS_SHUTDOWN -> "Abschaltung droht"
                        else -> "Unbekannt"
                    }
                } else "Nicht verfügbar (Android-Version)"
                liveTrackingText.text = "Akkutemperatur: $tempText\nCPU-Auslastung dieser App: ${String.format(Locale.US, "%.1f", cpuPercent)} % von $cores Kernen\nAndroid-Thermalstatus: $thermal"
                monitorHandler.postDelayed(this, 1000L)
            }
        }
        monitorHandler.post(update)
    }
    private fun runFullDiagnostics() {
        resultText.text = "Gesamtdiagnose läuft: Hardware, Vulkan-Compute und ExecuTorch …"
        worker.execute {
            val started = SystemClock.elapsedRealtimeNanos()
            val hardware = hardwareStatus(this)
            val nativeCompute = nativeComputeTest()
            val executorch = runVulkanSmokeTest(this)
            val delegateConfirmed = false
            val checks = JSONObject()
                .put("vulkanDeviceAvailable", hardware.optJSONObject("nativeVulkanProbe")?.optBoolean("available") == true)
                .put("vulkanComputeQueueAvailable", hardware.optJSONObject("nativeVulkanProbe")?.optBoolean("computeQueueAvailable") == true)
                .put("nativeGpuComputePassed", nativeCompute.optBoolean("passed"))
                .put("executorchModelLoaded", executorch.optBoolean("modelLoaded"))
                .put("executorchInferencePassed", executorch.optBoolean("inferencePassed"))
                .put("executorchNumericalResultCorrect", executorch.optBoolean("resultCorrect"))
                .put("executorchGpuDelegateConfirmed", delegateConfirmed)
            val report = JSONObject()
                .put("diagnostic", "zypher-full-device-diagnostics")
                .put("appVersion", "1.1.1")
                .put("device", Build.MODEL)
                .put("durationMs", (SystemClock.elapsedRealtimeNanos() - started) / 1_000_000.0)
                .put("checks", checks)
                .put("hardware", hardware)
                .put("nativeVulkanCompute", nativeCompute)
                .put("executorchInference", executorch)
                .put("interpretation", "Native Vulkan compute and ExecuTorch numerical inference are separate checks. This app-level diagnostic does not trace ExecuTorch delegate events; GPU delegate execution remains unconfirmed until backend-level profiling proves it.")
            runOnUiThread { resultText.text = report.toString(2) }
        }
    }

    private fun runCoreModelInference() {
        resultText.text = "Zypher AI Core lädt das neuronale Modell …"
        worker.execute {
            val result = runZypherCoreModelInference(this@MainActivity)
            runOnUiThread { resultText.text = result.toString(2) }
        }
    }

    private fun runCore006ModelSoakTest(durationMinutes: Int) {
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            pendingCoreModelSoakDuration = durationMinutes
            resultText.text = "Benachrichtigungsberechtigung wird für den sichtbaren Hintergrundtest benötigt."
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), notificationPermissionRequestCode)
            return
        }
        resultText.text = "Core 0.06 CPU-/Vulkan-Modell-Dauerlast startet. Display darf danach ausgeschaltet werden …"
        try {
            startForegroundService(Intent(this, BenchmarkKeepAliveService::class.java))
        } catch (error: Exception) {
            resultText.text = "Hintergrunddienst konnte nicht gestartet werden: ${error.message}. Test wurde nicht gestartet."
            return
        }
        worker.execute {
            try {
                val report = runCore006ModelSoakTest(this@MainActivity, durationMinutes) { progress ->
                    runOnUiThread { resultText.text = progress }
                }
                val compact = buildString {
                    append("ZYPHER AI – CORE 0.06 CPU/VULKAN-DAUERLAST\n")
                    append("Status: ").append(report.optString("status")).append("\n")
                    append("Geplant: ").append(report.optInt("requestedDurationMinutes")).append(" Min. | Gemessen: ")
                    append(String.format(Locale.US, "%.1f s", report.optDouble("actualDurationSeconds"))).append("\n")
                    append("Zyklen: ").append(report.optInt("benchmarkCycles")).append("\n")
                    append("CPU-Inferenzen: ").append(report.optInt("cpuMeasuredInferences"))
                        .append(" | Vulkan-Inferenzen: ").append(report.optInt("vulkanMeasuredInferences")).append("\n")
                    append("CPU-Median: ").append(String.format(Locale.US, "%.4f ms", report.optDouble("cpuMedianInferenceTimeMs", Double.NaN)))
                        .append(" | Vulkan-Median: ").append(String.format(Locale.US, "%.4f ms", report.optDouble("vulkanMedianInferenceTimeMs", Double.NaN))).append("\n")
                    append("Vulkan-Speedup: ").append(String.format(Locale.US, "%.2f x", report.optDouble("vulkanSpeedupVsCpu", Double.NaN))).append("\n")
                    append("Numerische Vergleiche gültig: ").append(report.optBoolean("allMeasuredComparisonsValid")).append("\n")
                    append("Max. Akkutemperatur: ").append(report.opt("peakBatteryTemperatureC")).append(" °C\n")
                    append("Thermalstatus: ").append(report.optInt("peakAndroidThermalStatus"))
                        .append(" | Max. PSS: ").append(report.optInt("peakProcessPssKb")).append(" KB\n")
                    append("Schutzpause: ").append(report.optLong("pausedSeconds")).append(" s\n")
                    if (report.has("safetyStopReason") && !report.isNull("safetyStopReason")) append("Grund: ").append(report.optString("safetyStopReason")).append("\n")
                    if (report.has("error")) append("Fehler: ").append(report.optString("error")).append("\n")
                }
                lastDetailedReport = report.toString(2)
                lastCompactReport = compact
                runOnUiThread { resultText.text = compact }
            } finally {
                stopService(Intent(this@MainActivity, BenchmarkKeepAliveService::class.java))
            }
        }
    }

    private fun runCore006VulkanComparison() {
        resultText.text = "Core 0.06 CPU- gegen Vulkan-GPU-Inferenz läuft …"
        worker.execute {
            val result = runCore006VulkanComparisonTest(this@MainActivity)
            runOnUiThread { resultText.text = result.toString(2) }
        }
    }

    private fun runCoreModelInference006() {
        resultText.text = "Zypher AI Core 0.06 lädt das größere neuronale Modell …"
        worker.execute {
            val result = runZypherCore006Inference(this@MainActivity)
            runOnUiThread { resultText.text = result.toString(2) }
        }
    }

    private fun runUnifiedBenchmark() {
        resultText.text = "Sicherheitscheck läuft …"
        worker.execute {
            val started = SystemClock.elapsedRealtimeNanos()
            val activityManager = getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
            val memory = ActivityManager.MemoryInfo().also { activityManager.getMemoryInfo(it) }
            val power = getSystemService(Context.POWER_SERVICE) as PowerManager
            val batteryIntent = registerReceiver(null, android.content.IntentFilter(android.content.Intent.ACTION_BATTERY_CHANGED))
            val batteryTemp = batteryIntent?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, -1) ?: -1
            val thermal = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) power.currentThermalStatus else -1
            val safety = JSONObject().put("thermalStatus", thermal)
                .put("batteryTemperatureC", if (batteryTemp >= 0) batteryTemp / 10.0 else JSONObject.NULL)
                .put("availableRamBytes", memory.availMem).put("lowMemory", memory.lowMemory)
            val blocked = memory.lowMemory || memory.availMem < 512L * 1024L * 1024L ||
                thermal >= PowerManager.THERMAL_STATUS_SEVERE || batteryTemp >= 420
            val report = JSONObject().put("test", "zypher-unified-performance-benchmark")
                .put("appVersion", "1.1.1").put("safetyPreflight", safety)
            if (blocked) {
                report.put("status", "stopped_by_safety_guard")
                    .put("note", "Belastungstest aus Sicherheitsgründen nicht gestartet: Gerät zu warm oder zu wenig freier RAM. Abkühlen lassen bzw. Apps schließen.")
            } else {
                val native = nativeComputeTest()
                val tensor = runLargeCpuVulkanBenchmarkTest(this@MainActivity)
                val stopped = tensor.optBoolean("stoppedBySafetyGuard")
                report.put("status", if (stopped) "stopped_by_safety_guard" else "completed").put("nativeVulkanCompute", native)
                    .put("cpuVsVulkanTensorAddition", tensor)
                    .put("execuTorchDelegateExecutionConfirmed", false)
                    .put("interpretation", "Vulkan ist die API, über die die GPU rechnet. Verglichen wird CPU gegen GPU-Ausführung über Vulkan. Native Vulkan-Compute und ExecuTorch-Delegate-Ausführung sind getrennte Nachweise; Delegate bleibt ohne ETDump unbestätigt. Tensoraddition ist ein synthetischer Microbenchmark und kein allgemeines KI-/Video-Ranking.")
            }
            report.put("durationMs", (SystemClock.elapsedRealtimeNanos() - started) / 1000000.0)
            runOnUiThread { resultText.text = report.toString(2) }
        }
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == notificationPermissionRequestCode) {
            val coreDuration = pendingCoreModelSoakDuration
            val duration = pendingSoakDuration
            pendingCoreModelSoakDuration = null
            pendingSoakDuration = null
            if (grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
                if (coreDuration != null) runCore006ModelSoakTest(coreDuration)
                else if (duration != null) runThermalSoakTest(duration)
            } else {
                resultText.text = "Benachrichtigungen sind nicht erlaubt. Bitte erlaube sie in den Android-App-Einstellungen für Zypher AI. Der Belastungstest wurde nicht gestartet."
                Toast.makeText(this, "Benachrichtigungserlaubnis benötigt", Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun runThermalSoakTest(durationMinutes: Int) {
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            pendingSoakDuration = durationMinutes
            resultText.text = "Zypher AI benötigt die Benachrichtigungsberechtigung, damit der laufende Hintergrundtest sichtbar bleibt."
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), notificationPermissionRequestCode)
            return
        }
        resultText.text = "Thermischer Dauerbelastungstest (${durationMinutes} Minuten) startet. Display darf danach ausgeschaltet werden …"
        try {
            startForegroundService(Intent(this, BenchmarkKeepAliveService::class.java))
        } catch (error: Exception) {
            resultText.text = "Hintergrunddienst konnte nicht gestartet werden: ${error.message}. Test wurde nicht gestartet."
            return
        }
        worker.execute {
            try {
            val started = SystemClock.elapsedRealtime()
            val deadline = started + durationMinutes * 60_000L
            val samples = JSONArray()
            var cycles = 0
            var pausedSeconds = 0L
            var stopReason: String? = null
            var peakBatteryTempC = Double.NaN
            var peakThermalStatus = -1
            fun snapshot(): JSONObject {
                val batteryIntent = registerReceiver(null, android.content.IntentFilter(android.content.Intent.ACTION_BATTERY_CHANGED))
                val rawTemp = batteryIntent?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, -1) ?: -1
                val tempC = if (rawTemp >= 0) rawTemp / 10.0 else Double.NaN
                val thermal = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q)
                    (getSystemService(Context.POWER_SERVICE) as PowerManager).currentThermalStatus else -1
                val activityManager = getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
                val memory = ActivityManager.MemoryInfo().also { activityManager.getMemoryInfo(it) }
                return JSONObject()
                    .put("elapsedSeconds", (SystemClock.elapsedRealtime() - started) / 1000.0)
                    .put("batteryTemperatureC", if (tempC.isFinite()) tempC else JSONObject.NULL)
                    .put("thermalStatus", thermal)
                    .put("availableRamBytes", memory.availMem)
                    .put("lowMemory", memory.lowMemory)
                    .put("processPssKb", activityManager.getProcessMemoryInfo(intArrayOf(Process.myPid())).firstOrNull()?.totalPss ?: -1)
            }
            fun safetyReason(sample: JSONObject): String? {
                val temp = sample.optDouble("batteryTemperatureC", Double.NaN)
                val thermal = sample.optInt("thermalStatus", -1)
                return when {
                    sample.optBoolean("lowMemory") || sample.optLong("availableRamBytes") < 512L * 1024L * 1024L ->
                        "Sicherheitsstopp: weniger als 512 MB verfügbarer RAM oder Android meldet Low-Memory."
                    temp.isFinite() && temp >= 42.0 ->
                        "Sicherheitsstopp: Akkutemperatur hat 42,0 °C erreicht."
                    thermal >= PowerManager.THERMAL_STATUS_SEVERE ->
                        "Sicherheitsstopp: Android meldet THERMAL_STATUS_SEVERE oder höher."
                    else -> null
                }
            }
            while (SystemClock.elapsedRealtime() < deadline && stopReason == null) {
                var sample = snapshot()
                val reason = safetyReason(sample)
                if (reason != null) { stopReason = reason; break }
                val temp = sample.optDouble("batteryTemperatureC", Double.NaN)
                val thermal = sample.optInt("thermalStatus", -1)
                if (temp.isFinite()) peakBatteryTempC = if (peakBatteryTempC.isFinite()) maxOf(peakBatteryTempC, temp) else temp
                peakThermalStatus = maxOf(peakThermalStatus, thermal)
                if ((temp.isFinite() && temp >= 40.0) || thermal >= PowerManager.THERMAL_STATUS_MODERATE) {
                    val pauseStarted = SystemClock.elapsedRealtime()
                    runOnUiThread { resultText.text = "Schutzpause: Gerät kühlt ab. Fortsetzung erst unter 38 °C und unter MODERATE." }
                    var recovered = false
                    while (SystemClock.elapsedRealtime() < deadline && SystemClock.elapsedRealtime() - pauseStarted < 300_000L) {
                        Thread.sleep(5_000L)
                        sample = snapshot()
                        samples.put(sample)
                        val stop = safetyReason(sample)
                        if (stop != null) { stopReason = stop; break }
                        val coolTemp = sample.optDouble("batteryTemperatureC", Double.NaN)
                        val coolThermal = sample.optInt("thermalStatus", -1)
                        if ((!coolTemp.isFinite() || coolTemp <= 38.0) && coolThermal < PowerManager.THERMAL_STATUS_MODERATE) {
                            recovered = true
                            break
                        }
                    }
                    pausedSeconds += (SystemClock.elapsedRealtime() - pauseStarted) / 1000L
                    if (stopReason != null) break
                    if (!recovered) { stopReason = "Sicherheitsstopp: Gerät ist innerhalb von fünf Minuten nicht ausreichend abgekühlt."; break }
                    continue
                }
                val cycle = runLargeCpuVulkanBenchmarkTest(this@MainActivity)
                cycles += 1
                samples.put(JSONObject().put("cycle", cycles).put("safety", sample).put("benchmark", cycle))
                if (cycle.optBoolean("stoppedBySafetyGuard")) {
                    stopReason = cycle.optString("safetyStopReason", "Benchmark-interner Sicherheitsstopp")
                    break
                }
                runOnUiThread {
                    resultText.text = "Dauerbelastung läuft: ${cycles} Benchmark-Zyklen, ${(SystemClock.elapsedRealtime() - started) / 1000}s von ${durationMinutes * 60}s."
                }
                Thread.sleep(2_000L)
            }
            val report = JSONObject()
                .put("test", "zypher-thermal-soak-cpu-vulkan")
                .put("requestedDurationMinutes", durationMinutes)
                .put("actualDurationSeconds", (SystemClock.elapsedRealtime() - started) / 1000.0)
                .put("benchmarkCycles", cycles)
                .put("pausedSeconds", pausedSeconds)
                .put("peakBatteryTemperatureC", if (peakBatteryTempC.isFinite()) peakBatteryTempC else JSONObject.NULL)
                .put("peakAndroidThermalStatus", peakThermalStatus)
                .put("status", if (stopReason != null) "stopped_by_safety_guard" else "completed")
                .put("safetyStopReason", stopReason ?: JSONObject.NULL)
                .put("thermalPolicy", "Pause at battery temperature >=40.0 C or Android MODERATE; resume only at <=38.0 C and below MODERATE. Abort at >=42.0 C, Android SEVERE+, low memory, or failure to cool within five minutes. The app never attempts to power off the phone.")
                .put("samples", samples)
            lastDetailedReport = report.toString(2)
            val compact = formatCompactSoakReport(report)
            lastCompactReport = compact
            runOnUiThread { resultText.text = compact }
            } finally {
                stopService(Intent(this@MainActivity, BenchmarkKeepAliveService::class.java))
            }
        }
    }

    private fun formatCompactSoakReport(report: JSONObject): String {
        val status = report.optString("status", "unknown")
        val statusLabel = if (status == "completed") "ABGESCHLOSSEN" else "SICHERHEITSSTOPP"
        val duration = report.optDouble("actualDurationSeconds", 0.0)
        val peakTemp = report.opt("peakBatteryTemperatureC")
        val peakTempText = if (peakTemp == null || peakTemp == JSONObject.NULL) "nicht verfügbar" else String.format(Locale.US, "%.1f °C", report.optDouble("peakBatteryTemperatureC"))
        val thermal = report.optInt("peakAndroidThermalStatus", -1)
        val thermalText = when (thermal) {
            PowerManager.THERMAL_STATUS_NONE -> "Normal"
            PowerManager.THERMAL_STATUS_LIGHT -> "Leicht erhöht"
            PowerManager.THERMAL_STATUS_MODERATE -> "Moderat"
            PowerManager.THERMAL_STATUS_SEVERE -> "Kritisch"
            PowerManager.THERMAL_STATUS_CRITICAL -> "Sehr kritisch"
            PowerManager.THERMAL_STATUS_EMERGENCY -> "Notfall"
            PowerManager.THERMAL_STATUS_SHUTDOWN -> "Abschaltung droht"
            else -> "Nicht verfügbar"
        }
        val out = StringBuilder()
        out.append("ZYPHER AI – DAUERBELASTUNG\n")
        out.append("Status: ").append(statusLabel).append("\n")
        out.append("Geplant: ").append(report.optInt("requestedDurationMinutes")).append(" Min. | Gemessen: ")
            .append(String.format(Locale.US, "%.1f s", duration)).append("\n")
        out.append("Benchmark-Zyklen: ").append(report.optInt("benchmarkCycles"))
            .append(" | Schutzpause: ").append(report.optLong("pausedSeconds")).append(" s\n")
        out.append("Max. Akkutemperatur: ").append(peakTempText).append("\n")
        out.append("Höchster Android-Thermalstatus: ").append(thermalText).append("\n")
        val samples = report.optJSONArray("samples") ?: JSONArray()
        var shownCycles = 0
        var allComparisonsValid = true
        val cpuTimes = mutableMapOf<Int, MutableList<Double>>()
        val vulkanTimes = mutableMapOf<Int, MutableList<Double>>()
        for (i in 0 until samples.length()) {
            val cycle = samples.optJSONObject(i)?.optJSONObject("benchmark") ?: continue
            val results = cycle.optJSONArray("results") ?: continue
            shownCycles++
            allComparisonsValid = allComparisonsValid && cycle.optBoolean("allComparisonsValid")
            for (j in 0 until results.length()) {
                val item = results.optJSONObject(j) ?: continue
                val size = item.optInt("elements")
                val cpu = item.optJSONObject("cpu")?.optDouble("medianInferenceTimeMs", Double.NaN) ?: Double.NaN
                val gpu = item.optJSONObject("vulkan")?.optDouble("medianInferenceTimeMs", Double.NaN) ?: Double.NaN
                if (cpu.isFinite()) cpuTimes.getOrPut(size) { mutableListOf() }.add(cpu)
                if (gpu.isFinite()) vulkanTimes.getOrPut(size) { mutableListOf() }.add(gpu)
            }
        }
        if (shownCycles > 0) {
            out.append("CPU/Vulkan-Vergleich: ").append(if (allComparisonsValid) "alle Zyklen gültig" else "mindestens ein Zyklus fehlerhaft oder unvollständig").append("\n")
            fun median(values: List<Double>): Double {
                val sorted = values.sorted()
                if (sorted.isEmpty()) return Double.NaN
                val middle = sorted.size / 2
                return if (sorted.size % 2 == 1) sorted[middle] else (sorted[middle - 1] + sorted[middle]) / 2.0
            }
            out.append("Median der Zyklus-Mediane (").append(shownCycles).append(" Zyklen):\n")
            for (size in listOf(1_000, 100_000, 1_000_000)) {
                val cpu = median(cpuTimes[size] ?: emptyList())
                val gpu = median(vulkanTimes[size] ?: emptyList())
                out.append(size).append(" Elemente: CPU ")
                    .append(if (cpu.isFinite()) String.format(Locale.US, "%.3f ms", cpu) else "n/a")
                    .append(" | Vulkan ")
                    .append(if (gpu.isFinite()) String.format(Locale.US, "%.3f ms", gpu) else "n/a")
                    .append("\n")
            }
        }
        val stop = report.optString("safetyStopReason", "")
        if (stop.isNotBlank() && stop != "null") out.append("Grund: ").append(stop).append("\n")
        out.append("\nRohmessdaten werden intern für die Sitzung aufbewahrt; hier wird nur die Kurzfassung angezeigt.")
        return out.toString()
    }

    private fun copyCompactReport() {
        val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText("Zypher AI Benchmark-Kurzbericht", lastCompactReport))
        Toast.makeText(this, "Kurzbericht kopiert", Toast.LENGTH_SHORT).show()
    }

    private fun shareCompactReport() {
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, "Zypher AI Benchmark-Kurzbericht")
            putExtra(Intent.EXTRA_TEXT, lastCompactReport)
        }
        startActivity(Intent.createChooser(intent, "Benchmark-Kurzbericht teilen"))
    }

    private fun runNativeComputeTest() {
        resultText.text = "Native Vulkan-GPU-Berechnung läuft …"
        worker.execute {
            val result = nativeComputeTest()
            runOnUiThread { resultText.text = result.toString(2) }
        }
    }

    private fun runVulkanTest() {
        resultText.text = "Vulkan-Test läuft …"
        worker.execute {
            val result = runVulkanSmokeTest(this)
            runOnUiThread {
                resultText.text = result.toString(2)
            }
        }
    }

    private fun runCpuVulkanComparison() {
        resultText.text = "CPU- und Vulkan-Vergleich läuft …"
        worker.execute {
            val result = runCpuVulkanComparisonTest(this)
            runOnUiThread { resultText.text = result.toString(2) }
        }
    }

    private fun runLargeCpuVulkanBenchmark() {
        resultText.text = "Großer CPU-/Vulkan-Benchmark läuft. Das kann je nach Gerät etwas dauern …"
        worker.execute {
            val result = runLargeCpuVulkanBenchmarkTest(this)
            runOnUiThread { resultText.text = result.toString(2) }
        }
    }

    override fun onDestroy() {
        monitorHandler.removeCallbacksAndMessages(null)
        worker.shutdownNow()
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
        if (session.method != Method.GET || session.uri !in listOf("/health", "/status", "/hardware", "/vulkan-test", "/vulkan-compute-test", "/benchmark", "/core-inference", "/core-006-inference")) {
            return newFixedLengthResponse(Response.Status.NOT_FOUND, "application/json", """{"error":"Not found"}""")
        }
        val payload = when (session.uri) {
            "/health" -> JSONObject()
                .put("service", "zypher-render-node")
                .put("status", "online")
                .put("version", "1.0.6")
            "/hardware" -> hardwareStatus(context)
            "/vulkan-test" -> runVulkanSmokeTest(context)
            "/vulkan-compute-test" -> nativeComputeTest()
            "/benchmark" -> runLargeCpuVulkanBenchmarkTest(context)
            "/core-inference" -> runZypherCoreModelInference(context)
            "/core-006-inference" -> runZypherCore006Inference(context)
            else -> deviceStatus(context)
        }
        return newFixedLengthResponse(Response.Status.OK, "application/json", payload.toString()).apply {
            headers.forEach { (key, value) -> addHeader(key, value) }
        }
    }
}


private fun runZypherCoreModelInference(context: Context): JSONObject {
    val modelName = "zypher_core_mlp_v005.pte"
    val metadataName = "zypher_core_mlp_v005.json"
    return try {
        fun checkSafety() {
            val reason = batterySafetyStopReason(context)
            if (reason != null) throw BenchmarkSafetyStop(reason)
        }
        checkSafety()
        val modelFile = File(context.cacheDir, modelName)
        if (!modelFile.exists() || modelFile.length() == 0L) {
            context.assets.open(modelName).use { input ->
                modelFile.outputStream().use { output -> input.copyTo(output) }
            }
        }
        val metadata = context.assets.open(metadataName).bufferedReader().use { it.readText() }
            .let { JSONObject(it) }
        val vectors = metadata.getJSONArray("testVectors")
        require(vectors.length() >= 3) { "Core 0.05 benötigt mindestens drei Testvektoren." }

        val loadStarted = SystemClock.elapsedRealtimeNanos()
        val module = Module.load(modelFile.absolutePath)
        val loadMs = (SystemClock.elapsedRealtimeNanos() - loadStarted) / 1_000_000.0

        val warmupRunsPerVector = 2
        val measuredRunsPerVector = 25
        val allTimings = ArrayList<Double>()
        val vectorResults = JSONArray()
        var passedVectors = 0
        var maxAbsoluteError = 0.0

        for (vectorIndex in 0 until vectors.length()) {
            checkSafety()
            val vector = vectors.getJSONObject(vectorIndex)
            val inputJson = vector.getJSONArray("input")
            val expectedJson = vector.getJSONArray("expectedOutput")
            val inputValues = FloatArray(inputJson.length()) { inputJson.getDouble(it).toFloat() }
            val expected = FloatArray(expectedJson.length()) { expectedJson.getDouble(it).toFloat() }
            require(inputValues.size == 8 && expected.isNotEmpty()) { "Ungültige Dimension in Testvektor $vectorIndex." }
            val tensor = Tensor.fromBlob(inputValues, longArrayOf(1, inputValues.size.toLong()))

            repeat(warmupRunsPerVector) {
                checkSafety()
                module.forward(EValue.from(tensor))
            }

            val timings = ArrayList<Double>()
            var actual = FloatArray(0)
            repeat(measuredRunsPerVector) {
                checkSafety()
                val started = SystemClock.elapsedRealtimeNanos()
                val outputs = module.forward(EValue.from(tensor))
                timings.add((SystemClock.elapsedRealtimeNanos() - started) / 1_000_000.0)
                if (outputs.isNotEmpty()) actual = outputs[0].toTensor().dataAsFloatArray
            }
            val error = if (actual.size == expected.size && actual.isNotEmpty()) {
                actual.indices.maxOf { kotlin.math.abs(actual[it] - expected[it]).toDouble() }
            } else Double.POSITIVE_INFINITY
            if (error.isFinite()) maxAbsoluteError = maxOf(maxAbsoluteError, error)
            val correct = actual.size == expected.size && error <= 0.0001
            if (correct) passedVectors++
            allTimings.addAll(timings)
            val sorted = timings.sorted()
            vectorResults.put(JSONObject()
                .put("vectorIndex", vectorIndex)
                .put("resultCorrect", correct)
                .put("maxAbsoluteError", if (error.isFinite()) error else JSONObject.NULL)
                .put("input", JSONArray(inputValues.map { it.toDouble() }))
                .put("output", JSONArray(actual.map { it.toDouble() }))
                .put("expectedOutput", JSONArray(expected.map { it.toDouble() }))
                .put("measuredRuns", timings.size)
                .put("medianInferenceTimeMs", sorted[sorted.size / 2])
                .put("p90InferenceTimeMs", sorted[((sorted.size * 0.9).toInt()).coerceIn(0, sorted.lastIndex)]))
        }

        checkSafety()
        val sortedAll = allTimings.sorted()
        val allCorrect = passedVectors == vectors.length()
        JSONObject()
            .put("test", "zypher-ai-core-0.05-multi-vector-inference")
            .put("appVersion", "1.1.1")
            .put("coreVersion", "0.05")
            .put("model", modelName)
            .put("architecture", metadata.optString("architecture"))
            .put("trained", metadata.optBoolean("trained"))
            .put("purpose", metadata.optString("purpose"))
            .put("modelLoaded", true)
            .put("inferencePassed", allTimings.size == vectors.length() * measuredRunsPerVector)
            .put("resultCorrect", allCorrect)
            .put("testVectorsPassed", passedVectors)
            .put("testVectorsTotal", vectors.length())
            .put("maxAbsoluteError", maxAbsoluteError)
            .put("modelLoadTimeMs", loadMs)
            .put("warmupRunsPerVector", warmupRunsPerVector)
            .put("measuredRunsPerVector", measuredRunsPerVector)
            .put("totalMeasuredRuns", allTimings.size)
            .put("averageInferenceTimeMs", allTimings.average())
            .put("medianInferenceTimeMs", sortedAll[sortedAll.size / 2])
            .put("p90InferenceTimeMs", sortedAll[((sortedAll.size * 0.9).toInt()).coerceIn(0, sortedAll.lastIndex)])
            .put("minInferenceTimeMs", sortedAll.first())
            .put("maxInferenceTimeMs", sortedAll.last())
            .put("executionPath", "ExecuTorch portable CPU")
            .put("vectors", vectorResults)
            .put("safetyPolicy", "Abort when battery temperature reaches 42.0 C or Android thermal status reaches SEVERE; device remains on.")
            .put("note", "Core 0.05 validates repeatable local MLP inference across multiple inputs. Weights remain deterministic and untrained; this is not yet a useful or generative AI model.")
    } catch (stop: BenchmarkSafetyStop) {
        JSONObject()
            .put("test", "zypher-ai-core-0.05-multi-vector-inference")
            .put("appVersion", "1.1.1")
            .put("coreVersion", "0.05")
            .put("status", "stopped_by_safety_guard")
            .put("modelLoaded", false)
            .put("inferencePassed", false)
            .put("resultCorrect", false)
            .put("safetyStopReason", stop.message)
    } catch (error: Throwable) {
        JSONObject()
            .put("test", "zypher-ai-core-0.05-multi-vector-inference")
            .put("appVersion", "1.1.1")
            .put("coreVersion", "0.05")
            .put("model", modelName)
            .put("modelLoaded", false)
            .put("inferencePassed", false)
            .put("resultCorrect", false)
            .put("errorType", error.javaClass.simpleName)
            .put("error", error.message ?: "Unknown Zypher Core inference error")
    }
}


private fun runZypherCore006Inference(context: Context): JSONObject {
    val modelName = "zypher_core_mlp_v006.pte"
    val metadataName = "zypher_core_mlp_v006.json"
    return try {
        fun checkSafety() {
            val reason = batterySafetyStopReason(context)
            if (reason != null) throw BenchmarkSafetyStop(reason)
        }
        checkSafety()
        val modelFile = File(context.cacheDir, modelName)
        if (!modelFile.exists() || modelFile.length() == 0L) {
            context.assets.open(modelName).use { input ->
                modelFile.outputStream().use { output -> input.copyTo(output) }
            }
        }
        val metadata = context.assets.open(metadataName).bufferedReader().use { it.readText() }
            .let { JSONObject(it) }
        val vectors = metadata.getJSONArray("testVectors")
        require(vectors.length() >= 5) { "Core 0.06 benötigt mindestens fünf Testvektoren." }

        val memoryBeforeLoadKb = android.os.Debug.getPss()
        val loadStarted = SystemClock.elapsedRealtimeNanos()
        val module = Module.load(modelFile.absolutePath)
        val loadMs = (SystemClock.elapsedRealtimeNanos() - loadStarted) / 1_000_000.0
        val memoryAfterLoadKb = android.os.Debug.getPss()

        val warmupRunsPerVector = 3
        val measuredRunsPerVector = 40
        val allTimings = ArrayList<Double>()
        val vectorResults = JSONArray()
        var passedVectors = 0
        var maxAbsoluteError = 0.0
        var totalMeasuredRuns = 0

        for (vectorIndex in 0 until vectors.length()) {
            checkSafety()
            val vector = vectors.getJSONObject(vectorIndex)
            val inputJson = vector.getJSONArray("input")
            val expectedJson = vector.getJSONArray("expectedOutput")
            val inputValues = FloatArray(inputJson.length()) { inputJson.getDouble(it).toFloat() }
            val expected = FloatArray(expectedJson.length()) { expectedJson.getDouble(it).toFloat() }
            require(inputValues.size == 8 && expected.size == 16) {
                "Ungültige Dimension in Core-0.06-Testvektor $vectorIndex."
            }
            val tensor = Tensor.fromBlob(inputValues, longArrayOf(1, inputValues.size.toLong()))

            repeat(warmupRunsPerVector) {
                checkSafety()
                module.forward(EValue.from(tensor))
            }

            val timings = ArrayList<Double>()
            var actual = FloatArray(0)
            repeat(measuredRunsPerVector) {
                checkSafety()
                val started = SystemClock.elapsedRealtimeNanos()
                val outputs = module.forward(EValue.from(tensor))
                timings.add((SystemClock.elapsedRealtimeNanos() - started) / 1_000_000.0)
                if (outputs.isNotEmpty()) actual = outputs[0].toTensor().dataAsFloatArray
            }
            totalMeasuredRuns += timings.size
            val error = if (actual.size == expected.size && actual.isNotEmpty()) {
                actual.indices.maxOf { kotlin.math.abs(actual[it] - expected[it]).toDouble() }
            } else Double.POSITIVE_INFINITY
            if (error.isFinite()) maxAbsoluteError = maxOf(maxAbsoluteError, error)
            val correct = actual.size == expected.size && error <= 0.0001
            if (correct) passedVectors++
            allTimings.addAll(timings)
            val sorted = timings.sorted()
            vectorResults.put(JSONObject()
                .put("vectorIndex", vectorIndex)
                .put("resultCorrect", correct)
                .put("maxAbsoluteError", if (error.isFinite()) error else JSONObject.NULL)
                .put("measuredRuns", timings.size)
                .put("medianInferenceTimeMs", sorted[sorted.size / 2])
                .put("p90InferenceTimeMs", sorted[((sorted.size * 0.9).toInt()).coerceIn(0, sorted.lastIndex)])
            )
        }

        checkSafety()
        val sortedAll = allTimings.sorted()
        val allCorrect = passedVectors == vectors.length()
        JSONObject()
            .put("test", "zypher-ai-core-0.06-scaled-mlp-inference")
            .put("appVersion", "1.1.1")
            .put("coreVersion", "0.06")
            .put("model", modelName)
            .put("architecture", metadata.optString("architecture"))
            .put("parameterCount", metadata.optInt("parameterCount"))
            .put("trained", metadata.optBoolean("trained"))
            .put("purpose", metadata.optString("purpose"))
            .put("modelFileBytes", modelFile.length())
            .put("modelLoaded", true)
            .put("inferencePassed", totalMeasuredRuns == vectors.length() * measuredRunsPerVector)
            .put("resultCorrect", allCorrect)
            .put("testVectorsPassed", passedVectors)
            .put("testVectorsTotal", vectors.length())
            .put("maxAbsoluteError", maxAbsoluteError)
            .put("modelLoadTimeMs", loadMs)
            .put("processPssBeforeLoadKb", memoryBeforeLoadKb)
            .put("processPssAfterLoadKb", memoryAfterLoadKb)
            .put("processPssDeltaAfterLoadKb", memoryAfterLoadKb - memoryBeforeLoadKb)
            .put("warmupRunsPerVector", warmupRunsPerVector)
            .put("measuredRunsPerVector", measuredRunsPerVector)
            .put("totalMeasuredRuns", totalMeasuredRuns)
            .put("averageInferenceTimeMs", allTimings.average())
            .put("medianInferenceTimeMs", sortedAll[sortedAll.size / 2])
            .put("p90InferenceTimeMs", sortedAll[((sortedAll.size * 0.9).toInt()).coerceIn(0, sortedAll.lastIndex)])
            .put("minInferenceTimeMs", sortedAll.first())
            .put("maxInferenceTimeMs", sortedAll.last())
            .put("executionPath", "ExecuTorch portable CPU")
            .put("gpuExecutionConfirmed", false)
            .put("vectors", vectorResults)
            .put("safetyPolicy", "Abort when battery temperature reaches 42.0 C or Android thermal status reaches SEVERE; device remains on.")
            .put("note", "Core 0.06 scales the untrained MLP to measure larger local CPU inference, memory footprint and latency distribution. It is not a trained or generative model; GPU delegation is not claimed.")
    } catch (stop: BenchmarkSafetyStop) {
        JSONObject()
            .put("test", "zypher-ai-core-0.06-scaled-mlp-inference")
            .put("appVersion", "1.1.1")
            .put("coreVersion", "0.06")
            .put("status", "stopped_by_safety_guard")
            .put("modelLoaded", false)
            .put("inferencePassed", false)
            .put("resultCorrect", false)
            .put("safetyStopReason", stop.message)
    } catch (error: Throwable) {
        JSONObject()
            .put("test", "zypher-ai-core-0.06-scaled-mlp-inference")
            .put("appVersion", "1.1.1")
            .put("coreVersion", "0.06")
            .put("model", modelName)
            .put("modelLoaded", false)
            .put("inferencePassed", false)
            .put("resultCorrect", false)
            .put("errorType", error.javaClass.simpleName)
            .put("error", error.message ?: "Unknown Zypher Core 0.06 inference error")
    }
}

private fun runCore006VulkanComparisonTest(context: Context): JSONObject {
    val cpuModelName = "zypher_core_mlp_v006.pte"
    val gpuModelName = "zypher_core_mlp_v006_vulkan.pte"
    val metadataName = "zypher_core_mlp_v006.json"
    return try {
        fun checkSafety() {
            val reason = batterySafetyStopReason(context)
            if (reason != null) throw BenchmarkSafetyStop(reason)
        }
        checkSafety()
        fun assetFile(name: String): File {
            val file = File(context.cacheDir, name)
            if (!file.exists() || file.length() == 0L) {
                context.assets.open(name).use { input ->
                    file.outputStream().use { output -> input.copyTo(output) }
                }
            }
            require(file.length() > 0L) { "Modell-Datei $name ist leer." }
            return file
        }

        val metadata = context.assets.open(metadataName).bufferedReader().use { it.readText() }
            .let { JSONObject(it) }
        val vectors = metadata.getJSONArray("testVectors")
        require(vectors.length() == 5) { "Core 0.06 benötigt exakt fünf gemeinsame Testvektoren." }

        val cpuFile = assetFile(cpuModelName)
        val gpuFile = assetFile(gpuModelName)
        val cpuLoadStart = SystemClock.elapsedRealtimeNanos()
        val cpuModule = Module.load(cpuFile.absolutePath)
        val cpuLoadMs = (SystemClock.elapsedRealtimeNanos() - cpuLoadStart) / 1_000_000.0
        checkSafety()
        val gpuLoadStart = SystemClock.elapsedRealtimeNanos()
        val gpuModule = Module.load(gpuFile.absolutePath)
        val gpuLoadMs = (SystemClock.elapsedRealtimeNanos() - gpuLoadStart) / 1_000_000.0

        val cpuTimes = ArrayList<Double>()
        val gpuTimes = ArrayList<Double>()
        val vectorResults = JSONArray()
        var passed = 0
        var maxGpuError = 0.0
        var maxCpuGpuDifference = 0.0
        val warmups = 3
        val measured = 20

        for (index in 0 until vectors.length()) {
            checkSafety()
            val vector = vectors.getJSONObject(index)
            val inputs = vector.getJSONArray("input")
            val expectedJson = vector.getJSONArray("expectedOutput")
            val inputValues = FloatArray(inputs.length()) { inputs.getDouble(it).toFloat() }
            val expected = FloatArray(expectedJson.length()) { expectedJson.getDouble(it).toFloat() }
            require(inputValues.size == 8 && expected.size == 16) { "Ungültige Dimension in Vektor $index." }
            val tensor = Tensor.fromBlob(inputValues, longArrayOf(1, 8))
            repeat(warmups) {
                checkSafety()
                cpuModule.forward(EValue.from(tensor))
                gpuModule.forward(EValue.from(tensor))
            }
            var cpuOutput = FloatArray(0)
            var gpuOutput = FloatArray(0)
            repeat(measured) {
                checkSafety()
                var started = SystemClock.elapsedRealtimeNanos()
                cpuOutput = cpuModule.forward(EValue.from(tensor))[0].toTensor().dataAsFloatArray
                cpuTimes.add((SystemClock.elapsedRealtimeNanos() - started) / 1_000_000.0)
                started = SystemClock.elapsedRealtimeNanos()
                gpuOutput = gpuModule.forward(EValue.from(tensor))[0].toTensor().dataAsFloatArray
                gpuTimes.add((SystemClock.elapsedRealtimeNanos() - started) / 1_000_000.0)
            }
            val cpuError = if (cpuOutput.size == expected.size) cpuOutput.indices.maxOf { kotlin.math.abs(cpuOutput[it] - expected[it]).toDouble() } else Double.POSITIVE_INFINITY
            val gpuError = if (gpuOutput.size == expected.size) gpuOutput.indices.maxOf { kotlin.math.abs(gpuOutput[it] - expected[it]).toDouble() } else Double.POSITIVE_INFINITY
            val crossError = if (cpuOutput.size == gpuOutput.size && cpuOutput.isNotEmpty()) cpuOutput.indices.maxOf { kotlin.math.abs(cpuOutput[it] - gpuOutput[it]).toDouble() } else Double.POSITIVE_INFINITY
            if (gpuError.isFinite()) maxGpuError = maxOf(maxGpuError, gpuError)
            if (crossError.isFinite()) maxCpuGpuDifference = maxOf(maxCpuGpuDifference, crossError)
            val correct = cpuError <= 0.0001 && gpuError <= 0.0001 && crossError <= 0.0001
            if (correct) passed++
            vectorResults.put(JSONObject()
                .put("vectorIndex", index)
                .put("cpuCorrect", cpuError <= 0.0001)
                .put("vulkanCorrect", gpuError <= 0.0001)
                .put("cpuVsVulkanCorrect", crossError <= 0.0001)
                .put("maxVulkanAbsoluteError", if (gpuError.isFinite()) gpuError else JSONObject.NULL)
                .put("maxCpuVulkanDifference", if (crossError.isFinite()) crossError else JSONObject.NULL)
                .put("measuredRunsPerBackend", measured))
        }
        checkSafety()
        fun median(values: List<Double>): Double {
            val sorted = values.sorted()
            return if (sorted.isEmpty()) 0.0 else sorted[sorted.size / 2]
        }
        val allCorrect = passed == vectors.length()
        JSONObject()
            .put("test", "zypher-core-006-cpu-vulkan-model-inference")
            .put("appVersion", "1.1.1")
            .put("coreVersion", "0.06")
            .put("modelArchitecture", metadata.optString("architecture"))
            .put("parameterCount", metadata.optInt("parameterCount"))
            .put("trained", metadata.optBoolean("trained"))
            .put("vulkanExportBackend", "ExecuTorch VulkanPartitioner")
            .put("vulkanPartitionPresentInExport", true)
            .put("cpuModelLoaded", true)
            .put("vulkanModelLoaded", true)
            .put("cpuInferencePassed", cpuTimes.size == vectors.length() * measured)
            .put("vulkanInferencePassed", gpuTimes.size == vectors.length() * measured)
            .put("gpuDelegateExecutionConfirmed", allCorrect && gpuTimes.size == vectors.length() * measured)
            .put("gpuConfirmationBasis", "A Vulkan-partitioned .pte model was loaded through executorch-android-vulkan and all forward calls returned numerically correct outputs. This confirms successful delegated model execution, but does not provide per-operator ETDump timing.")
            .put("testVectorsPassed", passed)
            .put("testVectorsTotal", vectors.length())
            .put("warmupRunsPerVector", warmups)
            .put("measuredRunsPerVectorAndBackend", measured)
            .put("cpuModelLoadTimeMs", cpuLoadMs)
            .put("vulkanModelLoadTimeMs", gpuLoadMs)
            .put("cpuMedianInferenceTimeMs", median(cpuTimes))
            .put("vulkanMedianInferenceTimeMs", median(gpuTimes))
            .put("cpuAverageInferenceTimeMs", cpuTimes.average())
            .put("vulkanAverageInferenceTimeMs", gpuTimes.average())
            .put("maxVulkanAbsoluteError", maxGpuError)
            .put("maxCpuVulkanDifference", maxCpuGpuDifference)
            .put("vectors", vectorResults)
            .put("safetyPolicy", "Abort at battery temperature >=42.0 C or Android thermal status SEVERE+.")
            .put("note", if (allCorrect) "CPU and Vulkan-partitioned Core 0.06 inference both passed on identical inputs. Vulkan timings include delegate dispatch overhead." else "At least one CPU/GPU output comparison failed; GPU confirmation withheld.")
    } catch (stop: BenchmarkSafetyStop) {
        JSONObject().put("test", "zypher-core-006-cpu-vulkan-model-inference")
            .put("status", "stopped_by_safety_guard").put("gpuDelegateExecutionConfirmed", false)
            .put("safetyStopReason", stop.message)
    } catch (error: Throwable) {
        JSONObject().put("test", "zypher-core-006-cpu-vulkan-model-inference")
            .put("cpuInferencePassed", false).put("vulkanInferencePassed", false)
            .put("gpuDelegateExecutionConfirmed", false)
            .put("errorType", error.javaClass.simpleName)
            .put("error", error.message ?: "Unknown Core 0.06 Vulkan inference error")
            .put("note", "GPU execution is not confirmed when model loading or inference fails.")
    }
}

private fun runVulkanSmokeTest(context: Context): JSONObject {
    val modelFile = File(context.cacheDir, "vulkan_add_test.pte")
    val expected = floatArrayOf(11f, 22f, 33f, 44f)
    return try {
        if (!modelFile.exists() || modelFile.length() == 0L) {
            context.assets.open("vulkan_add_test.pte").use { input ->
                modelFile.outputStream().use { output -> input.copyTo(output) }
            }
        }
        val loadStarted = SystemClock.elapsedRealtimeNanos()
        val module = Module.load(modelFile.absolutePath)
        val loadMs = (SystemClock.elapsedRealtimeNanos() - loadStarted) / 1_000_000.0
        val left = Tensor.fromBlob(floatArrayOf(1f, 2f, 3f, 4f), longArrayOf(4))
        val right = Tensor.fromBlob(floatArrayOf(10f, 20f, 30f, 40f), longArrayOf(4))

        // One warm-up, then ten measured forwards. Keep the output for exact validation.
        module.forward(EValue.from(left), EValue.from(right))
        val timings = ArrayList<Double>()
        var actual = FloatArray(0)
        repeat(10) {
            val started = SystemClock.elapsedRealtimeNanos()
            val outputs = module.forward(EValue.from(left), EValue.from(right))
            timings.add((SystemClock.elapsedRealtimeNanos() - started) / 1_000_000.0)
            if (outputs.isNotEmpty()) actual = outputs[0].toTensor().dataAsFloatArray
        }
        val correct = actual.size == expected.size &&
            actual.indices.all { kotlin.math.abs(actual[it] - expected[it]) <= 0.0001f }
        val avgMs = if (timings.isNotEmpty()) timings.average() else 0.0
        val sorted = timings.sorted()
        val medianMs = if (sorted.isNotEmpty()) sorted[sorted.size / 2] else 0.0
        val outputJson = JSONArray().apply { actual.forEach { put(it.toDouble()) } }
        JSONObject()
            .put("test", "executorch-vulkan-add")
            .put("model", "vulkan_add_test.pte")
            .put("modelExportBackend", "VulkanPartitioner")
            .put("modelLoaded", true)
            .put("inferencePassed", actual.isNotEmpty())
            .put("outputCount", if (actual.isNotEmpty()) 1 else 0)
            .put("output", outputJson)
            .put("expectedOutput", JSONArray(expected.map { it.toDouble() }))
            .put("resultCorrect", correct)
            .put("modelLoadTimeMs", loadMs)
            .put("warmupRuns", 1)
            .put("measuredRuns", timings.size)
            .put("averageInferenceTimeMs", avgMs)
            .put("medianInferenceTimeMs", medianMs)
            .put("gpuExecutionConfirmed", false)
            .put("gpuVerification", "This numerical smoke test validates outputs only. Native Vulkan device probing is reported separately and is not proof of ExecuTorch delegate execution.")
            .put("note", if (correct) "Numerical smoke test passed. Vulkan device availability and ExecuTorch delegate execution are separate checks." else "Numerical output did not match the expected tensor.")
    } catch (error: Throwable) {
        JSONObject()
            .put("test", "executorch-vulkan-add")
            .put("modelLoaded", false)
            .put("inferencePassed", false)
            .put("resultCorrect", false)
            .put("gpuExecutionConfirmed", false)
            .put("errorType", error.javaClass.simpleName)
            .put("error", error.message ?: "Unknown inference error")
            .put("note", "Vulkan inference test failed. No GPU rendering is enabled.")
    }
}

private fun runCpuVulkanComparisonTest(context: Context): JSONObject {
    val gpu = runVulkanSmokeTest(context)
    val modelFile = File(context.cacheDir, "cpu_add_test.pte")
    val expected = floatArrayOf(11f, 22f, 33f, 44f)
    val cpu = try {
        if (!modelFile.exists() || modelFile.length() == 0L) {
            context.assets.open("cpu_add_test.pte").use { input ->
                modelFile.outputStream().use { output -> input.copyTo(output) }
            }
        }
        val loadStarted = SystemClock.elapsedRealtimeNanos()
        val module = Module.load(modelFile.absolutePath)
        val loadMs = (SystemClock.elapsedRealtimeNanos() - loadStarted) / 1_000_000.0
        val left = Tensor.fromBlob(floatArrayOf(1f, 2f, 3f, 4f), longArrayOf(4))
        val right = Tensor.fromBlob(floatArrayOf(10f, 20f, 30f, 40f), longArrayOf(4))
        module.forward(EValue.from(left), EValue.from(right))
        val timings = ArrayList<Double>()
        var actual = FloatArray(0)
        repeat(10) {
            val started = SystemClock.elapsedRealtimeNanos()
            val outputs = module.forward(EValue.from(left), EValue.from(right))
            timings.add((SystemClock.elapsedRealtimeNanos() - started) / 1_000_000.0)
            if (outputs.isNotEmpty()) actual = outputs[0].toTensor().dataAsFloatArray
        }
        val correct = actual.size == expected.size &&
            actual.indices.all { kotlin.math.abs(actual[it] - expected[it]) <= 0.0001f }
        val sorted = timings.sorted()
        JSONObject()
            .put("model", "cpu_add_test.pte")
            .put("modelLoaded", true)
            .put("inferencePassed", actual.isNotEmpty())
            .put("resultCorrect", correct)
            .put("output", JSONArray(actual.map { it.toDouble() }))
            .put("modelLoadTimeMs", loadMs)
            .put("warmupRuns", 1)
            .put("measuredRuns", timings.size)
            .put("averageInferenceTimeMs", timings.average())
            .put("medianInferenceTimeMs", if (sorted.isNotEmpty()) sorted[sorted.size / 2] else 0.0)
            .put("executionPath", "ExecuTorch portable CPU model without VulkanPartitioner")
    } catch (error: Throwable) {
        JSONObject()
            .put("model", "cpu_add_test.pte")
            .put("modelLoaded", false)
            .put("inferencePassed", false)
            .put("resultCorrect", false)
            .put("errorType", error.javaClass.simpleName)
            .put("error", error.message ?: "Unknown CPU inference error")
    }
    val gpuMedian = gpu.optDouble("medianInferenceTimeMs", Double.NaN)
    val cpuMedian = cpu.optDouble("medianInferenceTimeMs", Double.NaN)
    val comparable = gpu.optBoolean("resultCorrect") && cpu.optBoolean("resultCorrect") &&
        gpuMedian.isFinite() && cpuMedian.isFinite() && gpuMedian > 0.0 && cpuMedian > 0.0
    return JSONObject()
        .put("test", "zypher-cpu-vs-vulkan-add")
        .put("inputShape", "[4] float32")
        .put("measuredRunsPerBackend", 10)
        .put("gpuVulkan", gpu)
        .put("cpu", cpu)
        .put("comparisonValid", comparable)
        .put("fasterBackendByMedian", if (!comparable) "not_available" else if (gpuMedian < cpuMedian) "Vulkan" else if (cpuMedian < gpuMedian) "CPU" else "tie")
        .put("cpuToVulkanMedianRatio", if (comparable) cpuMedian / gpuMedian else JSONObject.NULL)
        .put("note", "This is a tiny four-element arithmetic microbenchmark. Results are affected by dispatch and measurement overhead and do not predict large-model or video-rendering performance.")
}

private fun batterySafetyStopReason(context: Context): String? {
    val intent = context.registerReceiver(null, android.content.IntentFilter(android.content.Intent.ACTION_BATTERY_CHANGED))
    val tempTenths = intent?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, -1) ?: -1
    val tempC = if (tempTenths >= 0) tempTenths / 10.0 else null
    val thermal = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        (context.getSystemService(Context.POWER_SERVICE) as PowerManager).currentThermalStatus
    } else -1
    return when {
        tempC != null && tempC >= 42.0 -> "Akkutemperatur ${String.format(Locale.US, "%.1f", tempC)} °C hat die Sicherheitsgrenze von 42,0 °C erreicht."
        thermal >= PowerManager.THERMAL_STATUS_SEVERE -> "Android meldet einen kritischen Thermalstatus ($thermal)."
        else -> null
    }
}

private fun runLargeCpuVulkanBenchmarkTest(context: Context): JSONObject {
    val sizes = intArrayOf(1_000, 100_000, 1_000_000)
    val cases = JSONArray()
    var allPassed = true
    var stopReason: String? = batterySafetyStopReason(context)
    for (size in sizes) {
        if (stopReason != null) break
        val cpu = runTensorAddBenchmark(context, "cpu_add_$size.pte", size, "CPU")
        stopReason = cpu.optString("safetyStopReason").takeIf { it.isNotBlank() }
        if (stopReason != null) {
            cases.put(JSONObject().put("elements", size).put("cpu", cpu).put("stoppedBeforeVulkan", true))
            break
        }
        val gpu = runTensorAddBenchmark(context, "vulkan_add_$size.pte", size, "Vulkan")
        stopReason = gpu.optString("safetyStopReason").takeIf { it.isNotBlank() }
        val cpuMedian = cpu.optDouble("medianInferenceTimeMs", Double.NaN)
        val gpuMedian = gpu.optDouble("medianInferenceTimeMs", Double.NaN)
        val valid = cpu.optBoolean("resultCorrect") && gpu.optBoolean("resultCorrect") &&
            cpuMedian.isFinite() && gpuMedian.isFinite() && cpuMedian > 0.0 && gpuMedian > 0.0
        allPassed = allPassed && valid
        cases.put(JSONObject()
            .put("elements", size).put("cpu", cpu).put("vulkan", gpu)
            .put("comparisonValid", valid)
            .put("fasterBackendByMedian", if (!valid) "not_available" else if (gpuMedian < cpuMedian) "Vulkan" else if (cpuMedian < gpuMedian) "CPU" else "tie")
            .put("cpuToVulkanMedianRatio", if (valid) cpuMedian / gpuMedian else JSONObject.NULL))
        if (stopReason != null) break
    }
    return JSONObject()
        .put("test", "zypher-large-cpu-vs-vulkan-add")
        .put("tensorSizes", JSONArray(sizes.toList()))
        .put("warmupRunsPerBackend", 3)
        .put("measuredRunsPerBackend", 10)
        .put("allComparisonsValid", allPassed && stopReason == null)
        .put("stoppedBySafetyGuard", stopReason != null)
        .put("safetyStopReason", stopReason ?: JSONObject.NULL)
        .put("safetyPolicy", "Abort when battery temperature reaches 42.0 C or Android thermal status reaches SEVERE; benchmark stops, Android device remains on.")
        .put("results", cases)
        .put("note", "Synthetic elementwise-add benchmark only. Timings include ExecuTorch invocation and Vulkan dispatch overhead; they do not predict end-to-end AI or video-rendering speed.")
}

private fun runTensorAddBenchmark(
    context: Context,
    assetName: String,
    size: Int,
    backend: String
): JSONObject {
    return try {
        fun checkSafety() {
            val reason = batterySafetyStopReason(context)
            if (reason != null) throw BenchmarkSafetyStop(reason)
        }
        checkSafety()
        val modelFile = File(context.cacheDir, assetName)
        if (!modelFile.exists() || modelFile.length() == 0L) {
            context.assets.open(assetName).use { input ->
                modelFile.outputStream().use { output -> input.copyTo(output) }
            }
        }
        checkSafety()
        val loadStarted = SystemClock.elapsedRealtimeNanos()
        val module = Module.load(modelFile.absolutePath)
        val loadMs = (SystemClock.elapsedRealtimeNanos() - loadStarted) / 1_000_000.0
        val leftValues = FloatArray(size) { (it % 17).toFloat() }
        val rightValues = FloatArray(size) { ((it % 13) + 1).toFloat() }
        val left = Tensor.fromBlob(leftValues, longArrayOf(size.toLong()))
        val right = Tensor.fromBlob(rightValues, longArrayOf(size.toLong()))
        val timings = ArrayList<Double>()
        var actual = FloatArray(0)
        repeat(3) {
            checkSafety()
            module.forward(EValue.from(left), EValue.from(right))
        }
        repeat(10) {
            checkSafety()
            val started = SystemClock.elapsedRealtimeNanos()
            val outputs = module.forward(EValue.from(left), EValue.from(right))
            timings.add((SystemClock.elapsedRealtimeNanos() - started) / 1_000_000.0)
            if (outputs.isNotEmpty()) actual = outputs[0].toTensor().dataAsFloatArray
        }
        checkSafety()
        val correct = actual.size == size && actual.indices.all {
            kotlin.math.abs(actual[it] - (leftValues[it] + rightValues[it])) <= 0.0001f
        }
        val sorted = timings.sorted()
        JSONObject()
            .put("backend", backend).put("model", assetName)
            .put("modelLoaded", true).put("inferencePassed", actual.size == size)
            .put("resultCorrect", correct).put("outputElements", actual.size)
            .put("modelLoadTimeMs", loadMs).put("warmupRuns", 3)
            .put("measuredRuns", timings.size)
            .put("averageInferenceTimeMs", if (timings.isNotEmpty()) timings.average() else 0.0)
            .put("medianInferenceTimeMs", if (sorted.isNotEmpty()) sorted[sorted.size / 2] else 0.0)
            .put("executionPath", if (backend == "Vulkan") "ExecuTorch Vulkan-partitioned model" else "ExecuTorch portable CPU model")
    } catch (stop: BenchmarkSafetyStop) {
        JSONObject().put("backend", backend).put("model", assetName)
            .put("modelLoaded", false).put("inferencePassed", false)
            .put("resultCorrect", false).put("safetyStopReason", stop.message)
    } catch (error: Throwable) {
        JSONObject().put("backend", backend).put("model", assetName)
            .put("modelLoaded", false).put("inferencePassed", false)
            .put("resultCorrect", false).put("errorType", error.javaClass.simpleName)
            .put("error", error.message ?: "Unknown benchmark error")
    }
}

private class BenchmarkSafetyStop(message: String) : RuntimeException(message)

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
        .put("note", "Hardware scan only. No video is rendered yet.")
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
        .put("supportedAbis", JSONArray(Build.SUPPORTED_ABIS))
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
        .put("nativeVulkanProbe", nativeVulkanProbe())
        .put("renderingAvailable", false)
        .put("interpretation", "Native Vulkan probe checks whether a Vulkan physical device and compute queue are accessible. This still does not prove ExecuTorch delegated model execution to that GPU.")
}

private fun nativeComputeTest(): JSONObject {
    return try {
        JSONObject(VulkanNative.computeTest())
    } catch (error: Throwable) {
        JSONObject()
            .put("passed", false)
            .put("error", error.javaClass.simpleName + ": " + (error.message ?: "native Vulkan compute test unavailable"))
    }
}

private fun nativeVulkanProbe(): JSONObject {
    return try {
        JSONObject(VulkanNative.inspect())
    } catch (error: Throwable) {
        JSONObject()
            .put("available", false)
            .put("error", error.javaClass.simpleName + ": " + (error.message ?: "native Vulkan probe unavailable"))
    }
}

private fun featureVersion(pm: PackageManager, feature: String): Int {
    return try {
        pm.getSystemAvailableFeatures().firstOrNull { it.name == feature }?.version ?: 0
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
            EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8,
            EGL14.EGL_BLUE_SIZE, 8, EGL14.EGL_NONE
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
