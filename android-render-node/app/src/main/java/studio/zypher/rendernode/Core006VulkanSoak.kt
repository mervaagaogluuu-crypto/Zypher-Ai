package studio.zypher.rendernode

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.os.BatteryManager
import android.os.Build
import android.os.PowerManager
import android.os.Process
import android.os.SystemClock
import org.json.JSONArray
import org.json.JSONObject
import org.pytorch.executorch.EValue
import org.pytorch.executorch.Module
import org.pytorch.executorch.Tensor
import java.io.File

internal fun runCore006ModelSoakTest(context: Context, minutes: Int, progress: (String) -> Unit): JSONObject {
    val start = SystemClock.elapsedRealtime()
    val deadline = start + minutes * 60000L
    val samples = JSONArray()
    val cpuTimes = mutableListOf<Double>()
    val gpuTimes = mutableListOf<Double>()
    var cycles = 0
    var paused = 0L
    var peakTemp = Double.NaN
    var peakThermal = -1
    var peakPss = -1
    var minRam = Long.MAX_VALUE
    var stopReason: String? = null

    fun snapshot(): JSONObject {
        val b = context.registerReceiver(null, android.content.IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val raw = b?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, -1) ?: -1
        val temp = if (raw >= 0) raw / 10.0 else Double.NaN
        val thermal = if (Build.VERSION.SDK_INT >= 29) (context.getSystemService(Context.POWER_SERVICE) as PowerManager).currentThermalStatus else -1
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val mem = ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }
        val pss = am.getProcessMemoryInfo(intArrayOf(Process.myPid())).firstOrNull()?.totalPss ?: -1
        return JSONObject().put("batteryTemperatureC", if (temp.isFinite()) temp else JSONObject.NULL)
            .put("thermalStatus", thermal).put("availableRamBytes", mem.availMem)
            .put("lowMemory", mem.lowMemory).put("processPssKb", pss)
    }
    fun safety(s: JSONObject): String? {
        val t = s.optDouble("batteryTemperatureC", Double.NaN)
        val th = s.optInt("thermalStatus", -1)
        return when {
            s.optBoolean("lowMemory") || s.optLong("availableRamBytes") < 512L * 1024L * 1024L -> "Low-Memory oder weniger als 512 MB RAM verfügbar."
            t.isFinite() && t >= 42.0 -> "Akkutemperatur hat 42,0 °C erreicht."
            th >= PowerManager.THERMAL_STATUS_SEVERE -> "Android-Thermalstatus SEVERE oder höher."
            else -> null
        }
    }
    fun record(s: JSONObject) {
        val t = s.optDouble("batteryTemperatureC", Double.NaN)
        if (t.isFinite()) peakTemp = if (peakTemp.isFinite()) maxOf(peakTemp, t) else t
        peakThermal = maxOf(peakThermal, s.optInt("thermalStatus", -1))
        peakPss = maxOf(peakPss, s.optInt("processPssKb", -1))
        minRam = minOf(minRam, s.optLong("availableRamBytes", Long.MAX_VALUE))
    }
    fun asset(name: String): File {
        val f = File(context.cacheDir, name)
        if (!f.exists() || f.length() == 0L) context.assets.open(name).use { i -> f.outputStream().use { o -> i.copyTo(o) } }
        require(f.length() > 0L)
        return f
    }

    try {
        require(minutes == 5 || minutes == 15 || minutes == 30)
        var s = snapshot()
        safety(s)?.let { throw IllegalStateException(it) }
        record(s)
        val meta = context.assets.open("zypher_core_mlp_v006.json").bufferedReader().use { JSONObject(it.readText()) }
        val vectors = meta.getJSONArray("testVectors")
        require(vectors.length() == 5)
        val cpu = Module.load(asset("zypher_core_mlp_v006.pte").absolutePath)
        val gpu = Module.load(asset("zypher_core_mlp_v006_vulkan.pte").absolutePath)
        val inputs = (0 until 5).map { i ->
            val v = vectors.getJSONObject(i)
            val ij = v.getJSONArray("input")
            val ej = v.getJSONArray("expectedOutput")
            val x = FloatArray(ij.length()) { ij.getDouble(it).toFloat() }
            val y = FloatArray(ej.length()) { ej.getDouble(it).toFloat() }
            require(x.size == 8 && y.size == 16)
            Triple(Tensor.fromBlob(x, longArrayOf(1, 8)), y, i)
        }
        inputs.forEach { cpu.forward(EValue.from(it.first)); gpu.forward(EValue.from(it.first)) }

        while (SystemClock.elapsedRealtime() < deadline && stopReason == null) {
            s = snapshot()
            safety(s)?.let { stopReason = it }
            if (stopReason != null) break
            record(s)
            val temp = s.optDouble("batteryTemperatureC", Double.NaN)
            val thermal = s.optInt("thermalStatus", -1)
            if ((temp.isFinite() && temp >= 40.0) || thermal >= PowerManager.THERMAL_STATUS_MODERATE) {
                val p = SystemClock.elapsedRealtime()
                progress("Schutzpause: Gerät kühlt ab. Fortsetzung bei höchstens 38 °C und unter MODERATE.")
                var recovered = false
                while (SystemClock.elapsedRealtime() < deadline && SystemClock.elapsedRealtime() - p < 300000L) {
                    Thread.sleep(5000L)
                    s = snapshot()
                    samples.put(JSONObject().put("pauseSample", s))
                    safety(s)?.let { stopReason = it }
                    if (stopReason != null) break
                    val cool = s.optDouble("batteryTemperatureC", Double.NaN)
                    if ((!cool.isFinite() || cool <= 38.0) && s.optInt("thermalStatus", -1) < PowerManager.THERMAL_STATUS_MODERATE) {
                        recovered = true
                        record(s)
                        break
                    }
                }
                paused += (SystemClock.elapsedRealtime() - p) / 1000L
                if (stopReason != null) break
                if (!recovered) { stopReason = "Keine ausreichende Abkühlung innerhalb von fünf Minuten."; break }
                continue
            }
            val results = JSONArray()
            var cycleOk = true
            for ((tensor, expected, index) in inputs) {
                var t = SystemClock.elapsedRealtimeNanos()
                val co = cpu.forward(EValue.from(tensor))[0].toTensor().dataAsFloatArray
                val ct = (SystemClock.elapsedRealtimeNanos() - t) / 1e6
                t = SystemClock.elapsedRealtimeNanos()
                val go = gpu.forward(EValue.from(tensor))[0].toTensor().dataAsFloatArray
                val gt = (SystemClock.elapsedRealtimeNanos() - t) / 1e6
                val ce = if (co.size == expected.size) co.indices.maxOf { kotlin.math.abs(co[it] - expected[it]).toDouble() } else Double.POSITIVE_INFINITY
                val ge = if (go.size == expected.size) go.indices.maxOf { kotlin.math.abs(go[it] - expected[it]).toDouble() } else Double.POSITIVE_INFINITY
                val diff = if (co.size == go.size && co.isNotEmpty()) co.indices.maxOf { kotlin.math.abs(co[it] - go[it]).toDouble() } else Double.POSITIVE_INFINITY
                val ok = ce <= 1e-4 && ge <= 1e-4 && diff <= 1e-4
                cycleOk = cycleOk && ok
                cpuTimes.add(ct)
                gpuTimes.add(gt)
                results.put(JSONObject().put("vectorIndex", index).put("cpuMs", ct).put("vulkanMs", gt)
                    .put("cpuError", if (ce.isFinite()) ce else JSONObject.NULL)
                    .put("vulkanError", if (ge.isFinite()) ge else JSONObject.NULL)
                    .put("cpuVulkanDifference", if (diff.isFinite()) diff else JSONObject.NULL).put("correct", ok))
            }
            cycles++
            samples.put(JSONObject().put("cycle", cycles).put("allVectorsValid", cycleOk).put("vectors", results).put("safety", s))
            if (!cycleOk) { stopReason = "Numerischer CPU-/Vulkan-Vergleich fehlgeschlagen."; break }
            if (cycles % 10 == 0) progress("Core-0.06-Dauerlast: " + cycles + " Zyklen, " + ((SystemClock.elapsedRealtime() - start) / 1000L) + " Sekunden.")
            Thread.sleep(250L)
        }
        fun median(values: List<Double>): Double {
            if (values.isEmpty()) return Double.NaN
            val a = values.sorted()
            val m = a.size / 2
            return if (a.size % 2 == 0) (a[m - 1] + a[m]) / 2.0 else a[m]
        }
        val allOk = (0 until samples.length()).all { samples.optJSONObject(it)?.optBoolean("allVectorsValid", true) != false }
        return JSONObject().put("test", "zypher-core-006-cpu-vulkan-model-soak").put("appVersion", "1.1.1")
            .put("coreVersion", "0.06").put("requestedDurationMinutes", minutes)
            .put("actualDurationSeconds", (SystemClock.elapsedRealtime() - start) / 1000.0)
            .put("status", if (stopReason == null && SystemClock.elapsedRealtime() >= deadline) "completed" else "stopped_by_safety_guard")
            .put("benchmarkCycles", cycles).put("cpuMeasuredInferences", cpuTimes.size).put("vulkanMeasuredInferences", gpuTimes.size)
            .put("cpuMedianInferenceTimeMs", median(cpuTimes)).put("vulkanMedianInferenceTimeMs", median(gpuTimes))
            .put("cpuAverageInferenceTimeMs", if (cpuTimes.isEmpty()) JSONObject.NULL else cpuTimes.average())
            .put("vulkanAverageInferenceTimeMs", if (gpuTimes.isEmpty()) JSONObject.NULL else gpuTimes.average())
            .put("vulkanSpeedupVsCpu", if (cpuTimes.isEmpty() || gpuTimes.isEmpty()) JSONObject.NULL else median(cpuTimes) / median(gpuTimes))
            .put("allMeasuredComparisonsValid", allOk).put("pausedSeconds", paused)
            .put("peakBatteryTemperatureC", if (peakTemp.isFinite()) peakTemp else JSONObject.NULL)
            .put("peakAndroidThermalStatus", peakThermal).put("peakProcessPssKb", peakPss)
            .put("minimumAvailableRamBytes", if (minRam == Long.MAX_VALUE) JSONObject.NULL else minRam)
            .put("gpuDelegateExecutionConfirmed", false)
            .put("gpuConfirmationStatus", "not_independently_verified")
            .put("vulkanPartitionedModelLoaded", true)
            .put("backendDispatchTraceAvailable", false)
            .put("gpuConfirmationBasis", "The Vulkan-partitioned Core 0.06 PTE was loaded through executorch-android-vulkan and repeated forward calls matched CPU/reference outputs. This confirms successful model execution and numerical agreement, but without an operator-level backend trace it does not independently prove that every operator ran on the GPU or that no CPU fallback occurred.")
            .put("safetyStopReason", stopReason ?: JSONObject.NULL).put("samples", samples)
    } catch (e: Throwable) {
        return JSONObject().put("test", "zypher-core-006-cpu-vulkan-model-soak").put("appVersion", "1.1.1")
            .put("status", "failed").put("benchmarkCycles", cycles).put("errorType", e.javaClass.simpleName)
            .put("error", e.message ?: "Unknown Core 0.06 soak-test error")
    }
}
