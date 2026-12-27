package studio.zypher.rendernode

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.app.ActivityManager
import android.os.BatteryManager
import android.content.Intent
import androidx.core.content.FileProvider
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.GLES20
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.os.SystemClock
import android.os.Handler
import android.os.Looper
import android.view.View
import android.widget.FrameLayout
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ProgressBar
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

private data class TombstoneField(
    val number: Int,
    val wireType: Int,
    val varint: Long = 0L,
    val bytes: ByteArray? = null
)

private fun readProtoVarint(data: ByteArray, start: Int): Pair<Long, Int>? {
    var value = 0L
    var shift = 0
    var index = start
    while (index < data.size && shift < 64) {
        val current = data[index].toInt() and 0xFF
        value = value or ((current and 0x7F).toLong() shl shift)
        index++
        if ((current and 0x80) == 0) return value to index
        shift += 7
    }
    return null
}

private fun parseTombstoneFields(data: ByteArray): List<TombstoneField> {
    val fields = mutableListOf<TombstoneField>()
    var index = 0
    while (index < data.size) {
        val tagRead = readProtoVarint(data, index) ?: break
        index = tagRead.second
        val tag = tagRead.first
        if (tag == 0L) break
        val number = (tag ushr 3).toInt()
        val wire = (tag and 7L).toInt()
        if (number <= 0) break
        when (wire) {
            0 -> {
                val value = readProtoVarint(data, index) ?: break
                index = value.second
                fields += TombstoneField(number, wire, varint = value.first)
            }
            1 -> {
                if (data.size - index < 8) break
                fields += TombstoneField(number, wire)
                index += 8
            }
            2 -> {
                val lengthRead = readProtoVarint(data, index) ?: break
                index = lengthRead.second
                val length = lengthRead.first
                if (length < 0L || length > (data.size - index).toLong()) break
                val end = index + length.toInt()
                fields += TombstoneField(number, wire, bytes = data.copyOfRange(index, end))
                index = end
            }
            5 -> {
                if (data.size - index < 4) break
                fields += TombstoneField(number, wire)
                index += 4
            }
            else -> break
        }
    }
    return fields
}

private fun TombstoneField.utf8(): String =
    bytes?.toString(Charsets.UTF_8)?.takeIf { it.isNotBlank() } ?: ""

private fun decodeNativeTombstone(data: ByteArray): String {
    val root = parseTombstoneFields(data)
    val report = StringBuilder()
    val abortMessage = root.firstOrNull { it.number == 14 && it.wireType == 2 }?.utf8() ?: ""
    if (abortMessage.isNotBlank()) report.append("Abort message: ").append(abortMessage).append("\n")

    val signalBytes = root.firstOrNull { it.number == 10 && it.wireType == 2 }?.bytes
    if (signalBytes != null) {
        val signal = parseTombstoneFields(signalBytes)
        val signalName = signal.firstOrNull { it.number == 2 }?.utf8() ?: ""
        val codeName = signal.firstOrNull { it.number == 4 }?.utf8() ?: ""
        val signalNumber = signal.firstOrNull { it.number == 1 }?.varint
        val signalCode = signal.firstOrNull { it.number == 3 }?.varint
        report.append("Signal: ").append(signalName.ifBlank { signalNumber?.toString() ?: "unbekannt" })
        if (codeName.isNotBlank()) report.append(" / ").append(codeName)
        if (signalCode != null) report.append(" (code ").append(signalCode).append(')')
        report.append("\n")
    }

    var printedThreads = 0
    for (entryField in root.filter { it.number == 16 && it.wireType == 2 }) {
        val entry = parseTombstoneFields(entryField.bytes ?: continue)
        val threadId = entry.firstOrNull { it.number == 1 }?.varint
        val threadBytes = entry.firstOrNull { it.number == 2 && it.wireType == 2 }?.bytes ?: continue
        val thread = parseTombstoneFields(threadBytes)
        val threadName = thread.firstOrNull { it.number == 2 }?.utf8()?.ifBlank { "thread" } ?: "thread"
        val frames = thread.filter { it.number == 4 && it.wireType == 2 }.mapNotNull { frameField ->
            val frame = parseTombstoneFields(frameField.bytes ?: return@mapNotNull null)
            val function = frame.firstOrNull { it.number == 4 }?.utf8() ?: ""
            val file = frame.firstOrNull { it.number == 6 }?.utf8() ?: ""
            val pc = frame.firstOrNull { it.number == 2 }?.varint
            when {
                function.isNotBlank() && file.isNotBlank() -> "$function ($file)"
                function.isNotBlank() -> function
                file.isNotBlank() -> file
                pc != null -> "pc=0x" + java.lang.Long.toHexString(pc)
                else -> null
            }
        }
        if (frames.isNotEmpty() || threadName.isNotBlank()) {
            report.append("Thread ").append(threadName)
            if (threadId != null) report.append(" (tid ").append(threadId).append(')')
            report.append("\n")
            frames.take(12).forEach { report.append("  at ").append(it).append("\n") }
            printedThreads++
        }
        if (printedThreads >= 8) break
    }

    if (report.isEmpty()) {
        report.append("Protobuf gelesen, aber in den ersten ").append(data.size)
            .append(" Bytes wurden keine Abort-/Signal-/Thread-Felder erkannt.")
    }
    return report.toString().take(12000)
}


private fun countAsciiToken(data: ByteArray, token: String): Int {
    val needle = token.toByteArray(Charsets.UTF_8)
    if (needle.isEmpty() || needle.size > data.size) return 0
    var count = 0
    var start = 0
    while (start <= data.size - needle.size) {
        var matched = true
        for (offset in needle.indices) {
            if (data[start + offset] != needle[offset]) {
                matched = false
                break
            }
        }
        if (matched) {
            count++
            start += needle.size
        } else {
            start++
        }
    }
    return count
}

private fun analyzeVulkanEtdump(file: File, expectedInvocations: Int): JSONObject {
    val bytes = file.readBytes()
    val text = bytes.toString(Charsets.UTF_8)
    val kernelNames = Regex("\"kernel_name\"\\s*:\\s*\"([^\"]+)\"")
        .findAll(text).map { it.groupValues[1] }.toList()
    val dispatchIds = Regex("\"dispatch_id\"\\s*:\\s*(\\d+)")
        .findAll(text).map { it.groupValues[1].toIntOrNull() ?: -1 }.filter { it >= 0 }.toList()
    val kernelCounts = JSONObject()
    kernelNames.groupingBy { it }.eachCount().forEach { (name, count) -> kernelCounts.put(name, count) }
    val dispatchCounts = JSONObject()
    dispatchIds.groupingBy { it.toString() }.eachCount().forEach { (id, count) -> dispatchCounts.put(id, count) }

    val delegateCalls = countAsciiToken(bytes, "DELEGATE_CALL")
    val graphExecutions = countAsciiToken(bytes, "ETVK_COMPUTE_GRAPH_EXECUTE")
    val backendExecutions = countAsciiToken(bytes, "ETVK_EXECUTE")
    val inputCopies = countAsciiToken(bytes, "ETVK_COPY_INPUTS")
    val outputCopies = countAsciiToken(bytes, "ETVK_COPY_OUTPUTS")
    val dispatchRecords = minOf(kernelNames.size, dispatchIds.size)
    val countsMatch = expectedInvocations > 0 &&
        delegateCalls == expectedInvocations &&
        graphExecutions == expectedInvocations &&
        backendExecutions == expectedInvocations &&
        inputCopies == expectedInvocations &&
        outputCopies == expectedInvocations
    val confirmed = countsMatch && dispatchRecords >= expectedInvocations

    return JSONObject()
        .put("fileBytes", bytes.size)
        .put("expectedDelegateInvocations", expectedInvocations)
        .put("delegateCallEvents", delegateCalls)
        .put("vulkanComputeGraphExecuteEvents", graphExecutions)
        .put("vulkanExecuteEvents", backendExecutions)
        .put("vulkanCopyInputEvents", inputCopies)
        .put("vulkanCopyOutputEvents", outputCopies)
        .put("kernelDispatchRecords", dispatchRecords)
        .put("kernelNameRecords", kernelNames.size)
        .put("dispatchIdRecords", dispatchIds.size)
        .put("kernelCounts", kernelCounts)
        .put("dispatchIdCounts", dispatchCounts)
        .put("eventCountsMatchExpectedInvocations", countsMatch)
        .put("gpuDelegateExecutionConfirmed", confirmed)
        .put("status", if (confirmed) "confirmed_by_etdump_vulkan_execution_events" else "incomplete_or_missing_vulkan_execution_events")
}

object VulkanNative {
    init { System.loadLibrary("zypher_vulkan_probe") }
    external fun inspect(): String
    external fun computeTest(): String
}

object BenchmarkControl {
    @Volatile var stopRequested: Boolean = false
}

class MainActivity : Activity() {
    private val worker = Executors.newSingleThreadExecutor()
    private var server: RenderNodeServer? = null
    private lateinit var statusText: TextView
    private lateinit var progressText: TextView
    private lateinit var resultText: TextView
    private lateinit var progressBar: ProgressBar
    private lateinit var stopButton: Button
    private lateinit var profileShareButton: Button
    private var profilingArtifactFile: File? = null
    private var testRunning = false
    private val mainHandler = Handler(Looper.getMainLooper())
    private var benchmarkStartedAt = 0L
    private var lastBenchmarkProgressAt = 0L
    private var lastBenchmarkPhase = "Noch keine Rückmeldung vom Benchmark-Prozess."
    private var benchmarkPid = 0
    private val benchmarkWatchdog = object : Runnable {
        override fun run() {
            if (!testRunning) return
            val now = SystemClock.elapsedRealtime()
            val processes = (getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager).runningAppProcesses
            val benchmarkAlive = processes?.any { it.processName == packageName + ":benchmark" } == true
            val startupAge = now - benchmarkStartedAt
            if (!benchmarkAlive && startupAge > 12_000L) {
                testRunning = false
                stopButton.isEnabled = false
                setStatus("Benchmark-Prozess unerwartet beendet.", progressBar.progress)
                val exitInfo = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && benchmarkPid > 0) {
                    (getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager)
                        .getHistoricalProcessExitReasons(packageName, benchmarkPid, 5)
                        .firstOrNull()
                } else null
                val exitDetails = if (exitInfo != null) {
                    "Android-Prozessdiagnose: PID ${exitInfo.pid} · reason=${exitInfo.reason} · status=${exitInfo.status} · Zeit=${exitInfo.timestamp} · Beschreibung=${exitInfo.description ?: "keine"}"
                } else {
                    "Android-Prozessdiagnose: kein passender ApplicationExitInfo-Datensatz verfügbar (PID=$benchmarkPid)."
                }
                // ApplicationExitInfo returns a protobuf tombstone for native crashes, not UTF-8 text.
                // Parse the useful crash fields in-place so the report contains the abort message and native frames.
                val nativeTrace = if (exitInfo != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    runCatching {
                        exitInfo.traceInputStream?.use { input ->
                            val output = java.io.ByteArrayOutputStream()
                            val buffer = ByteArray(8192)
                            var remaining = 524288
                            while (remaining > 0) {
                                val count = input.read(buffer, 0, minOf(buffer.size, remaining))
                                if (count <= 0) break
                                output.write(buffer, 0, count)
                                remaining -= count
                            }
                            output.toByteArray()
                        }
                    }.getOrNull()?.takeIf { it.isNotEmpty() }
                } else null
                val traceDetails = nativeTrace?.let { bytes ->
                    "\nNATIVE_TOMBSTONE_BYTES_CAPTURED: " + bytes.size +
                        "\nNATIVE_TOMBSTONE_DECODED:\n" + decodeNativeTombstone(bytes)
                } ?: "\nNATIVE_TOMBSTONE: Android hat für diesen Absturz keinen Trace bereitgestellt."
                resultText.text = "TEST FEHLGESCHLAGEN\nDer isolierte Benchmark-Prozess wurde beendet, ohne einen Ergebnisbericht zu senden.\nLetzter bekannter Schritt: " + lastBenchmarkPhase + "\n" + exitDetails + traceDetails + "\nBitte diesen vollständigen Fehlerbericht kopieren."
                lastReport = resultText.text.toString()
                return
            }
            if (benchmarkAlive && now - lastBenchmarkProgressAt > 30_000L) {
                resultText.text = "TEST LÄUFT, ABER OHNE FORTSCHRITT\nLetzter Schritt: " + lastBenchmarkPhase + "\nDer native Modell-Ladevorgang kann blockieren. Der Abbruch beendet weiterhin nur den isolierten Benchmark-Prozess."
            }
            mainHandler.postDelayed(this, 3_000L)
        }
    }
    private var permissionRequestPending = false
    private var permissionRequestSoak = false
    private var lastReport = "Noch kein Testergebnis vorhanden."
    private var lastProfilingReport = ""
    private val advancedExperimentsCancelled = java.util.concurrent.atomic.AtomicBoolean(false)
    private val trainingPrefs by lazy { getSharedPreferences("zypher_ondevice_training", MODE_PRIVATE) }
    private var trainingStatusView: TextView? = null
    private var trainingElapsedView: TextView? = null
    private var trainingProgressView: ProgressBar? = null
    private var trainingDetailView: TextView? = null
    private var trainingStorageView: TextView? = null
    private var trainingStatusPollsRemaining = 0
    private val trainingStatusPoll = object : Runnable {
        override fun run() {
            refreshOnDeviceStatus()
            val state = trainingPrefs.getString("status", "idle") ?: "idle"
            val unifiedState = getSharedPreferences(UnifiedAutonomousTrainingCoordinator.PREFS, MODE_PRIVATE)
                .getString("status", "idle") ?: "idle"
            val imageState = getSharedPreferences("zypher_autonomous_image_training", MODE_PRIVATE)
                .getString("status", "idle") ?: "idle"
            val researchState = getSharedPreferences("zypher_research_runs", MODE_PRIVATE)
                .getString("status", "idle") ?: "idle"
            val activeStates = setOf("starting", "running", "cancelling", "stopping")
            if (!isFinishing && !isDestroyed &&
                (state in activeStates || unifiedState in activeStates || imageState in activeStates || researchState in activeStates || trainingStatusPollsRemaining > 0)) {
                if (trainingStatusPollsRemaining > 0) trainingStatusPollsRemaining--
                mainHandler.postDelayed(this, 1000L)
            }
        }
    }
    private val trainingPrefsListener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, _ ->
        mainHandler.post { refreshOnDeviceStatus() }
    }
    private val permissionCode = 47008
    private val trainingVideoRequestCode = 47009
    private val imageTrainingRequestCode = 47010
    private var pendingLocalDatasetRole = OnDeviceVideoTrainingService.DATASET_ROLE_STANDARD
    private val benchmarkReceiver = object : android.content.BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                "studio.zypher.rendernode.action.BENCHMARK_PROGRESS" -> {
                    benchmarkPid = intent.getIntExtra("pid", benchmarkPid)
                    val phase = intent.getStringExtra("phase") ?: "Core-0.06-Test läuft"
                    val percent = intent.getIntExtra("percent", 0)
                    lastBenchmarkProgressAt = SystemClock.elapsedRealtime()
                    lastBenchmarkPhase = phase + " · " + percent + " %"
                    setStatus(lastBenchmarkPhase, percent)
                    resultText.text = "TEST LÄUFT\n" + phase + "\nFortschritt: " + percent + " %\nDas endgültige Testergebnis erscheint nach Abschluss des CPU-/Vulkan-Vergleichs."
                }
                "studio.zypher.rendernode.action.BENCHMARK_RESULT" -> {
                    val raw = intent.getStringExtra("report") ?: return
                    val report = JSONObject(raw)
                    lastReport = report.toString(2)
                    val dumpPath = report.optString("etdumpPath").takeIf { it.isNotBlank() && it != "null" }
                    profilingArtifactFile = dumpPath?.let { File(it) }?.takeIf { it.isFile && it.length() > 0L }
                    lastProfilingReport = if (profilingArtifactFile != null) lastReport else ""
                    testRunning = false
                    mainHandler.removeCallbacks(benchmarkWatchdog)
                    stopButton.isEnabled = false
                    profileShareButton.isEnabled = profilingArtifactFile != null
                    progressBar.progress = if (report.optString("status").startsWith("completed")) 100 else progressBar.progress
                    progressText.text = "Status: " + report.optString("status") + " · Test beendet."
                    resultText.text = lastReport
                }
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        buildDashboard()
        val filter = android.content.IntentFilter().apply {
            addAction("studio.zypher.rendernode.action.BENCHMARK_PROGRESS")
            addAction("studio.zypher.rendernode.action.BENCHMARK_RESULT")
        }
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(benchmarkReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            registerReceiver(benchmarkReceiver, filter)
        }
        trainingPrefs.registerOnSharedPreferenceChangeListener(trainingPrefsListener)
        startLocalServer()
        ResearchEngine.recoverInterruptedReports(this, filesDir)
        NightRunCoordinator.schedule(this, startIfInWindow = true)
        mainHandler.post { requestNightAlarmPermissionIfNeeded() }
        updateDeviceStatus()
        refreshOnDeviceStatus()
    }

    override fun onResume() {
        super.onResume()
        NightRunCoordinator.schedule(this, startIfInWindow = true)
        refreshOnDeviceStatus()
        val state = trainingPrefs.getString("status", "idle") ?: "idle"
        val unifiedState = getSharedPreferences(UnifiedAutonomousTrainingCoordinator.PREFS, MODE_PRIVATE).getString("status", "idle") ?: "idle"
        val imageState = getSharedPreferences("zypher_autonomous_image_training", MODE_PRIVATE).getString("status", "idle") ?: "idle"
        val researchState = getSharedPreferences("zypher_research_runs", MODE_PRIVATE).getString("status", "idle") ?: "idle"
        val activeStates = setOf("starting", "running", "cancelling", "stopping")
        if (state in activeStates || unifiedState in activeStates || imageState in activeStates || researchState in activeStates) {
            startTrainingStatusPolling()
        }
    }

    override fun onPause() {
        mainHandler.removeCallbacks(trainingStatusPoll)
        super.onPause()
    }

    private fun requestNightAlarmPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
        val alarms = getSystemService(Context.ALARM_SERVICE) as android.app.AlarmManager
        if (alarms.canScheduleExactAlarms()) return
        val prefs = getSharedPreferences("zypher_night_run", MODE_PRIVATE)
        if (prefs.getBoolean("exact_alarm_prompted", false)) return
        prefs.edit().putBoolean("exact_alarm_prompted", true).apply()
        AlertDialog.Builder(this)
            .setTitle("Autonomer Nachtlauf pünktlich starten")
            .setMessage("Android benötigt eine Systemberechtigung für möglichst genaue tägliche Alarme um 00:00 und 06:00 Uhr. Ohne diese Berechtigung bleibt der Nachtlauf aktiv geplant, kann durch Energiesparregeln aber verspätet starten.")
            .setPositiveButton("Systemberechtigung öffnen") { _, _ ->
                runCatching {
                    startActivity(Intent(
                        android.provider.Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM,
                        android.net.Uri.parse("package:$packageName")
                    ))
                }.onFailure {
                    Toast.makeText(this, "Android-Einstellung konnte nicht geöffnet werden: ${it.message}", Toast.LENGTH_LONG).show()
                }
            }
            .setNegativeButton("Später", null)
            .show()
    }

    private fun startTrainingStatusPolling() {
        trainingStatusPollsRemaining = 10
        mainHandler.removeCallbacks(trainingStatusPoll)
        mainHandler.post(trainingStatusPoll)
    }

    private fun refreshOnDeviceStatus() {
        val unified = getSharedPreferences(UnifiedAutonomousTrainingCoordinator.PREFS, MODE_PRIVATE)
        val unifiedRunId = unified.getString("run_id", "").orEmpty()
        val unifiedState = unified.getString("status", "idle") ?: "idle"
        val imagePrefs = getSharedPreferences("zypher_autonomous_image_training", MODE_PRIVATE)
        val researchPrefs = getSharedPreferences("zypher_research_runs", MODE_PRIVATE)
        val isUnifiedRun = unifiedRunId.isNotBlank()
        val state = if (isUnifiedRun) unifiedState else trainingPrefs.getString("status", "idle") ?: "idle"
        val titleText = if (isUnifiedRun) "Autonomes Gesamttraining" else trainingPrefs.getString("title", "Noch kein Lernlauf gestartet") ?: "Noch kein Lernlauf gestartet"
        val stateLabel = when (state) {
            "idle" -> "Bereit"
            "starting" -> "Wird gestartet"
            "running" -> "Läuft"
            "completed" -> "Abgeschlossen"
            "failed" -> "Fehlgeschlagen"
            "paused" -> "Pausiert"
            "cancelling" -> "Pause angefordert"
            "busy" -> "Bereits ein Lauf aktiv"
            "partial" -> "Teilweise abgeschlossen"
            "budget_exhausted" -> "Datenlimit erreicht"
            "stopping" -> "Wird sicher beendet"
            else -> state
        }
        trainingStatusView?.text = "$titleText · $stateLabel"
        val startedAt = if (isUnifiedRun) unified.getLong("started_at_elapsed_ms", 0L) else trainingPrefs.getLong("run_started_elapsed_ms", 0L)
        val finishedAt = if (isUnifiedRun) unified.getLong("finished_at_elapsed_ms", 0L) else trainingPrefs.getLong("run_finished_elapsed_ms", 0L)
        val isActive = state == "starting" || state == "running" || state == "cancelling" || state == "stopping"
        val elapsedMs = when {
            startedAt <= 0L -> null
            isActive -> (SystemClock.elapsedRealtime() - startedAt).takeIf { it >= 0L }
            finishedAt >= startedAt -> finishedAt - startedAt
            else -> null
        }
        trainingElapsedView?.text = when {
            elapsedMs != null -> "Laufzeit: ${formatElapsedTime(elapsedMs)}" + if (isActive) " · läuft" else " · beendet"
            state == "starting" -> "Laufzeit: wird gestartet …"
            else -> "Laufzeit: --:--:--"
        }
        if (isUnifiedRun) {
            val videoProgress = trainingPrefs.getInt("progress", 0).coerceIn(0, 100)
            val imageProgress = imagePrefs.getInt("progress", 0).coerceIn(0, 100)
            val researchProgress = researchPrefs.getInt("progress", 0).coerceIn(0, 100)
            val measuredProgress = (videoProgress + imageProgress + researchProgress) / 3
            trainingProgressView?.progress = measuredProgress
            val budget = UnifiedAutonomousTrainingCoordinator.snapshot(this)
            val usedMb = budget.downloadedBytes / (1024L * 1024L)
            val phase = unified.getString("phase", "Arbeitsprozesse werden koordiniert").orEmpty()
            trainingDetailView?.text = "$phase · KI-Forschung $researchProgress % · Bilder $imageProgress % · Videos $videoProgress %"
            trainingStorageView?.text = "Gemeinsames Downloadbudget: $usedMb / 2.048 MB"
            val allStates = listOf(trainingPrefs.getString("status", "idle"), imagePrefs.getString("status", "idle"), researchPrefs.getString("status", "idle"))
            val activeStates = setOf("starting", "running", "cancelling", "stopping")
            if (allStates.none { it in activeStates } && unified.getString("finalized_run_id", "") != unifiedRunId) {
                val successful = trainingPrefs.getString("status", "") in setOf("completed", "completed_without_training") &&
                    imagePrefs.getString("status", "") in setOf("completed", "completed_without_learning") &&
                    researchPrefs.getString("status", "") == "completed"
                unified.edit().putString("status", if (successful) "completed" else "partial")
                    .putLong("finished_at_elapsed_ms", SystemClock.elapsedRealtime())
                    .putLong("finished_at_epoch_ms", System.currentTimeMillis())
                    .putString("phase", "Gesamttraining abgeschlossen").putString("finalized_run_id", unifiedRunId).apply()
                runCatching { UnifiedAutonomousTrainingCoordinator.writeCompactReport(this, unifiedRunId, false) }
            }
        } else {
            trainingProgressView?.progress = trainingPrefs.getInt("progress", 0)
            trainingDetailView?.text = trainingPrefs.getString("message", "") ?: ""
            trainingStorageView?.text = temporaryTrainingStorageSummary()
        }
    }

    private fun formatElapsedTime(elapsedMs: Long): String {
        val totalSeconds = (elapsedMs.coerceAtLeast(0L) / 1000L)
        val hours = totalSeconds / 3600L
        val minutes = (totalSeconds % 3600L) / 60L
        val seconds = totalSeconds % 60L
        return String.format(Locale.ROOT, "%02d:%02d:%02d", hours, minutes, seconds)
    }

    private fun temporaryTrainingStorageSummary(): String {
        val tracked = cacheDir.walkTopDown().filter { file ->
            file.isFile && (file.name.startsWith("zypher_web_") ||
                file.name.endsWith(".animation.mp4") || file.name.endsWith(".animation.mp4.part"))
        }
        val bytes = tracked.sumOf { it.length() }
        val megabytes = bytes / (1024L * 1024L)
        return "Temporärer Trainingsspeicher: $megabytes MB belegt · Originalvideos und Zwischenkopien werden nach erfolgreicher Verarbeitung automatisch gelöscht."
    }

    private fun beginTrainingStatus(title: String, message: String) {
        trainingPrefs.edit()
            .putString("run_id", java.util.UUID.randomUUID().toString())
            .putString("title", title)
            .putString("message", message)
            .putString("status", "starting")
            .putInt("progress", 0)
            .putLong("run_started_elapsed_ms", 0L)
            .putLong("run_finished_elapsed_ms", 0L)
            .putLong("updated_at", System.currentTimeMillis())
            .apply()
        startTrainingStatusPolling()
        refreshOnDeviceStatus()
    }

    private fun setTrainingStartFailure(message: String) {
        trainingPrefs.edit()
            .putString("title", "Start fehlgeschlagen")
            .putString("message", message)
            .putString("status", "failed")
            .putLong("updated_at", System.currentTimeMillis())
            .apply()
        refreshOnDeviceStatus()
    }

    @Deprecated("Using the platform document picker for compatibility with the current Activity shell.")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == imageTrainingRequestCode) {
            if (resultCode != RESULT_OK) return
            val imageUri = data?.data ?: run {
                Toast.makeText(this, "Kein Bild ausgewählt.", Toast.LENGTH_SHORT).show()
                return
            }
            val currentState = trainingPrefs.getString("status", "idle") ?: "idle"
            if (currentState in listOf("starting", "running", "cancelling")) {
                Toast.makeText(this, "Bitte zuerst den aktiven Video-Lernlauf beenden.", Toast.LENGTH_LONG).show()
                return
            }
            worker.execute {
                val report = runCatching {
                    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    contentResolver.openInputStream(imageUri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
                        ?: error("Bildquelle konnte nicht geöffnet werden.")
                    var sample = 1
                    while (bounds.outWidth / sample > 1024 || bounds.outHeight / sample > 1024) sample *= 2
                    val options = BitmapFactory.Options().apply { inSampleSize = sample }
                    val bitmap = contentResolver.openInputStream(imageUri)?.use { BitmapFactory.decodeStream(it, null, options) }
                        ?: error("Bild konnte nicht dekodiert werden.")
                    try {
                        OnDeviceImageTrainingEngine(File(filesDir, "zypher-training/image-model")).train(bitmap).toJson()
                    } finally {
                        bitmap.recycle()
                    }
                }.getOrElse { error ->
                    org.json.JSONObject().put("status", "failed").put("error", error.message ?: error.javaClass.simpleName)
                }
                mainHandler.post {
                    if (!isFinishing) AlertDialog.Builder(this)
                        .setTitle("On-Device-Bildtraining · Nachweis")
                        .setMessage(report.toString(2))
                        .setPositiveButton("Schließen", null)
                        .show()
                }
            }
            return
        }
        if (requestCode != trainingVideoRequestCode || resultCode != RESULT_OK) return
        val uri = data?.data ?: run {
            Toast.makeText(this, "Kein Video ausgewählt.", Toast.LENGTH_SHORT).show()
            return
        }
        // User-selected clips are unverified test material and are marked as such.
        val testMode = true
        runCatching {
            val granted = data.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION
            if ((data.flags and Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION) != 0 && granted != 0)
                contentResolver.takePersistableUriPermission(uri, granted)
        }
        val currentState = trainingPrefs.getString("status", "idle") ?: "idle"
        if (currentState == "starting" || currentState == "running" || currentState == "cancelling") {
            Toast.makeText(this, "Ein Video-/Streaming-Lauf ist noch aktiv. Bitte erst dessen Abschluss abwarten.", Toast.LENGTH_LONG).show()
            return
        }
        beginTrainingStatus("Lokales Testvideo ausgewählt", "Importauftrag angenommen. Warte auf den Android-Trainingsdienst …")
        val startIntent = Intent(this, OnDeviceVideoTrainingService::class.java)
            .setAction(OnDeviceVideoTrainingService.ACTION_START)
            .putExtra(OnDeviceVideoTrainingService.EXTRA_LOCAL_VIDEO_URI, uri.toString())
            .putExtra(OnDeviceVideoTrainingService.EXTRA_TEST_MODE, true)
            .putExtra(OnDeviceVideoTrainingService.EXTRA_DATASET_ROLE, pendingLocalDatasetRole)
            .putExtra(OnDeviceVideoTrainingService.EXTRA_RUN_ID, trainingPrefs.getString("run_id", ""))
        try {
            startForegroundService(startIntent)
            Toast.makeText(this, "Lokaler Video-Test gestartet.", Toast.LENGTH_LONG).show()
        } catch (error: Exception) {
            setTrainingStartFailure(error.message ?: "Android-Dienst konnte nicht gestartet werden.")
            Toast.makeText(this, "Video-Test konnte nicht starten: ${error.message}", Toast.LENGTH_LONG).show()
        }
    }

    private fun buildDashboard() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(18, 18, 18, 12)
            setBackgroundColor(0xFF090D14.toInt())
        }
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(4, 8, 4, 14)
        }
        val brand = TextView(this).apply {
            text = "ZYPHER AI"
            textSize = 26f
            setTextColor(0xFFF4F7FB.toInt())
            letterSpacing = 0.12f
        }
        val subtitle = TextView(this).apply {
            text = "ON-DEVICE AI  ·  CORE ${BuildConfig.CORE_VERSION}"
            textSize = 10f
            setTextColor(0xFF9BAAC0.toInt())
            setPadding(0, 3, 0, 0)
            letterSpacing = 0.12f
        }
        header.addView(brand)
        header.addView(subtitle)
        root.addView(header)

        val pageHost = FrameLayout(this)
        val nav = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, 8, 0, 4)
        }
        val pages = linkedMapOf<String, View>()
        val navButtons = linkedMapOf<String, Button>()
        fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
        fun text(value: String, size: Float = 14f, color: Int = 0xFFD0D8E2.toInt()) =
            TextView(this).apply {
                this.text = value
                textSize = size
                setTextColor(color)
                setPadding(0, dp(5), 0, dp(7))
            }
        fun title(value: String) = text(value, 21f, 0xFFF4F7FB.toInt()).apply {
            setPadding(0, dp(10), 0, dp(8))
        }
        fun card(): LinearLayout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(14), dp(16), dp(14))
            setBackgroundColor(0xFF151E2B.toInt())
        }
        fun action(label: String, onClick: () -> Unit) = Button(this).apply {
            text = label
            isAllCaps = false
            setOnClickListener { onClick() }
        }
        fun scrollPage(content: LinearLayout): ScrollView = ScrollView(this).apply {
            isFillViewport = true
            addView(content)
        }
        var studioJobsView: TextView? = null
        var projectJobsView: TextView? = null
        var renderJobsView: TextView? = null
        var renderJobActions: LinearLayout? = null
        fun jobStatusLabel(status: String): String = when (status) {
            "saved" -> "Gespeichert"
            "queued" -> "Eingereiht"
            "validating" -> "Wird geprüft"
            "awaiting_generator" -> "Wartet auf Generator"
            "failed" -> "Fehlgeschlagen"
            "cancelled" -> "Abgebrochen"
            else -> status
        }
        fun refreshJobViews() {
            val jobs = RenderJobStore.list(this)
            val summary = if (jobs.length() == 0) {
                "Noch keine vorgemerkten Aufträge."
            } else {
                buildString {
                    for (index in 0 until jobs.length()) {
                        val job = jobs.optJSONObject(index) ?: continue
                        append("• ").append(job.optString("prompt").take(100))
                        if (job.optString("prompt").length > 100) append("…")
                        append('\n').append("Status: ").append(jobStatusLabel(job.optString("status"))).append('\n')
                        append(job.optString("message")).append('\n')
                        append("Fortschritt: ").append(job.optInt("progress")).append(" %")
                        if (job.optInt("retryCount", 0) > 0) append(" · Wiederholungen: ").append(job.optInt("retryCount"))
                        append('\n').append('\n')
                    }
                }.trim()
            }
            studioJobsView?.text = "Lokal gespeicherte Aufträge: ${jobs.length()}\n$summary"
            projectJobsView?.text = "Gespeicherte Projektaufträge: ${jobs.length()}\n$summary"
            renderJobsView?.text = "Eingegangene Studio-Aufträge: ${jobs.length()}\n$summary"

            renderJobActions?.removeAllViews()
            for (index in 0 until jobs.length()) {
                val job = jobs.optJSONObject(index) ?: continue
                val state = job.optString("status")
                if (state != "failed" && state != "cancelled") continue
                val preview = job.optString("prompt").take(48)
                renderJobActions?.addView(text("${jobStatusLabel(state)} · $preview", 12f))
                renderJobActions?.addView(action("DIESEN AUFTRAG ERNEUT EINREIHEN") {
                    val retried = RenderJobStore.retry(this, job.optString("id"))
                    refreshJobViews()
                    Toast.makeText(this,
                        if (retried) "Auftrag erneut eingereiht. Jetzt die Warteschlange verarbeiten." else "Auftrag kann nicht erneut eingereiht werden.",
                        Toast.LENGTH_LONG).show()
                })
            }
            if (renderJobActions?.childCount == 0) {
                renderJobActions?.addView(text("Keine fehlgeschlagenen oder abgebrochenen Aufträge zum Wiederholen.", 12f))
            }
        }

        // Studio: native landing surface. Generation stays unavailable until a real,
        // authenticated and cost-safe generation pipeline is connected.
        val studioContent = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(4), dp(8), dp(4), dp(20))
        }
        studioContent.addView(title("Dein kreatives Studio"))
        studioContent.addView(text("Von der Idee zum fertigen Ergebnis. Projekte, Modelle und Renderjobs werden hier zusammengeführt."))
        val promptCard = card()
        promptCard.addView(text("NEUES VIDEO-PROJEKT", 11f, 0xFF9BAAC0.toInt()))
        promptCard.addView(text("Beschreibe deine Szene", 18f, 0xFFF4F7FB.toInt()))
        val promptInput = android.widget.EditText(this).apply {
            hint = "Was soll in deinem Video passieren?"
            setHintTextColor(0xFF8290A4.toInt())
            setTextColor(0xFFF4F7FB.toInt())
            textSize = 15f
            minLines = 4
            maxLines = 7
            gravity = android.view.Gravity.TOP
            setPadding(dp(12), dp(12), dp(12), dp(12))
            setBackgroundColor(0xFF0D1420.toInt())
        }
        promptCard.addView(promptInput)
        promptCard.addView(text("Du kannst deinen Auftrag bereits lokal speichern und an den Render Node übergeben. Die eigentliche Generierung bleibt gesperrt, bis die sichere Generator-Pipeline integriert ist.", 12f, 0xFF9BAAC0.toInt()))
        promptCard.addView(action("AUFTRAG VORMERKEN") {
            try {
                val job = RenderJobStore.createDraft(this, promptInput.text.toString())
                promptInput.setText("")
                refreshJobViews()
                Toast.makeText(this, "Auftrag lokal gespeichert und an den Render Node übergeben.", Toast.LENGTH_LONG).show()
            } catch (error: IllegalArgumentException) {
                Toast.makeText(this, error.message ?: "Auftrag konnte nicht gespeichert werden.", Toast.LENGTH_LONG).show()
            }
        })
        val studioJobsSummary = text("Lade Auftragsübersicht …", 12f)
        studioJobsView = studioJobsSummary
        promptCard.addView(studioJobsSummary)
        studioContent.addView(promptCard)
        studioContent.addView(title("Deine Werkzeuge"))
        val studioTiles = card()
        studioTiles.addView(text("KI-TRAINING", 13f, 0xFFF4F7FB.toInt()))
        studioTiles.addView(text("Eigene Modellgewichte, Datensätze und Trainingsläufe. Die Trainingspipeline befindet sich im Aufbau.", 12f))
        studioTiles.addView(text("RENDER ENGINE", 13f, 0xFFF4F7FB.toInt()))
        studioTiles.addView(text("Die Geräte- und Vulkan-Basis ist geprüft. Der Fokus liegt jetzt auf der eigenen Video-Datenpipeline.", 12f))
        studioContent.addView(studioTiles)

        val videoGenerationCard = card()
        videoGenerationCard.addView(text("LOKALE ZYPHER-VIDEOGENERIERUNG", 11f, 0xFF9BAAC0.toInt()))
        videoGenerationCard.addView(text("Eigene Modellgewichte · Android-Gerät · kein Cloud-Fallback", 16f, 0xFFF4F7FB.toInt()))
        val videoGenerationStatus = text("Modellstatus wird geprüft …", 12f, 0xFF9BAAC0.toInt())
        val videoPromptInput = EditText(this).apply {
            hint = "Beschreibe deine Szene für Zypher …"
            minLines = 2
            maxLines = 4
            setPadding(dp(12), dp(10), dp(12), dp(10))
        }
        lateinit var generateVideoButton: Button
        fun refreshVideoGenerationStatus() {
            val bundle = ZypherVideoGenerationRuntime.inspect(this)
            val safety = ZypherVideoGenerationRuntime.checkDeviceSafety(this)
            videoGenerationStatus.text = buildString {
                append(if (bundle.ready) "MODELLPAKET VERIFIZIERT" else "GENERATOR GESPERRT")
                append("\n").append(bundle.message)
                append("\nTrainingsschritte: ").append(bundle.trainingSteps)
                append("\nSHA-256: ").append(bundle.checkpointSha256.ifBlank { "noch kein Checkpoint" })
                if (safety != null) append("\nGeräteschutz: ").append(safety)
                append("\nRemote-Fallback: dauerhaft deaktiviert")
            }
            generateVideoButton.isEnabled = bundle.ready && safety == null
        }
        videoGenerationCard.addView(videoGenerationStatus)
        videoGenerationCard.addView(action("EIGENES VIDEO-MODELL PRÜFEN") {
            refreshVideoGenerationStatus()
            Toast.makeText(this, "Lokale Modellprüfung abgeschlossen.", Toast.LENGTH_SHORT).show()
        })
        videoGenerationCard.addView(videoPromptInput)
        generateVideoButton = action("LOKALES ZYPHER-VIDEO GENERIEREN") {
            val prompt = videoPromptInput.text.toString().trim()
            if (prompt.isBlank()) {
                Toast.makeText(this, "Bitte zuerst einen Szenen-Prompt eingeben.", Toast.LENGTH_SHORT).show()
                return@action
            }
            val bundle = ZypherVideoGenerationRuntime.inspect(this)
            val safety = ZypherVideoGenerationRuntime.checkDeviceSafety(this)
            if (!bundle.ready || safety != null) {
                refreshVideoGenerationStatus()
                return@action
            }
            generateVideoButton.isEnabled = false
            videoGenerationStatus.text = "Lokale ExecuTorch-Inferenz läuft …"
            worker.execute {
                var generatedFrames: List<android.graphics.Bitmap> = emptyList()
                try {
                    val generated = ZypherVideoInferenceEngine(this).generate(
                        prompt = prompt,
                        frameCount = 4,
                        latentHeight = 18,
                        latentWidth = 32,
                        seed = System.currentTimeMillis(),
                        diffusionSteps = 20
                    )
                    generatedFrames = generated.frames
                    val outputDirectory = File(filesDir, "zypher-generated").apply { mkdirs() }
                    val outputFile = File(outputDirectory, "zypher-${System.currentTimeMillis()}.mp4")
                    val exported = ZypherVideoMp4Exporter.export(generatedFrames, outputFile, fps = 12)
                    runOnUiThread {
                        videoGenerationStatus.text = "LOKALE GENERIERUNG ABGESCHLOSSEN\n${exported.width}×${exported.height} · ${exported.frames} Frames · ${exported.fps} FPS\nDatei: ${exported.file.absolutePath}\nInferenz: ${generated.elapsedMs} ms · Seed: ${generated.seed}"
                        val uri = FileProvider.getUriForFile(this, "$packageName.fileprovider", exported.file)
                        val share = Intent(Intent.ACTION_SEND).apply {
                            type = "video/mp4"
                            putExtra(Intent.EXTRA_STREAM, uri)
                            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        }
                        startActivity(Intent.createChooser(share, "Zypher-Video teilen"))
                    }
                } catch (error: Throwable) {
                    runOnUiThread {
                        videoGenerationStatus.text = "LOKALE GENERIERUNG FEHLGESCHLAGEN\n${error.message ?: error.javaClass.simpleName}\nKein Ersatzvideo wurde erzeugt."
                    }
                } finally {
                    generatedFrames.forEach { bitmap -> if (!bitmap.isRecycled) bitmap.recycle() }
                    runOnUiThread {
                        val stillReady = ZypherVideoGenerationRuntime.inspect(this).ready &&
                            ZypherVideoGenerationRuntime.checkDeviceSafety(this) == null
                        generateVideoButton.isEnabled = stillReady
                    }
                }
            }
        }
        generateVideoButton.isEnabled = false
        videoGenerationCard.addView(generateVideoButton)
        videoGenerationCard.addView(text("Der erste echte lokale Test ist auf 128×72 Pixel, 8 Frames und 12 FPS begrenzt. Die App prüft Modellherkunft, Trainingsschritte, Qualitätsfreigabe, SHA-256, RAM, Akku und Temperatur. Ohne trainiertes Modellpaket bleibt die Generierung gesperrt; es wird kein Ersatzvideo simuliert.", 12f))
        refreshVideoGenerationStatus()
        studioContent.addView(videoGenerationCard)

        val researchCard = card()
        researchCard.addView(text("ZYPHER RESEARCH ENGINE", 11f, 0xFF9BAAC0.toInt()))
        researchCard.addView(text("Öffentliche Video-KI-Forschung finden und technisch einordnen.", 17f, 0xFFF4F7FB.toInt()))
        researchCard.addView(text("Zeitgesteuerte On-Device-Recherche von 5 Minuten bis 6 Stunden. Quellen, Lizenz-/Provenienzstatus, technische Metadaten-Signale, Fehler und Teilberichte werden lokal gespeichert. Keine fremden Gewichte oder Archive werden geladen und kein fremder Code wird ausgeführt.", 12f))
        val researchPrefs = getSharedPreferences("zypher_research_runs", MODE_PRIVATE)
        val researchStatus = text("Noch kein Research-Lauf gestartet.", 12f, 0xFF9BAAC0.toInt())
        lateinit var researchButton: Button
        lateinit var researchStopButton: Button
        var researchActive = researchPrefs.getString("status", "idle") in setOf("running", "stopping")
        lateinit var researchPoll: Runnable
        researchButton = action("ÖFFENTLICHE KI-FORSCHUNG STARTEN") {
            if (researchActive) return@action
            var selectedMinutes = researchPrefs.getInt("duration_minutes", 60).coerceIn(5, 360)
            val durationLabel = TextView(this).apply { textSize = 16f; setPadding(0, dp(12), 0, dp(4)) }
            val durationSlider = android.widget.SeekBar(this).apply {
                max = 355
                progress = selectedMinutes - 5
                setOnSeekBarChangeListener(object : android.widget.SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(seekBar: android.widget.SeekBar?, progress: Int, fromUser: Boolean) {
                        selectedMinutes = progress + 5
                        val hours = selectedMinutes / 60
                        val minutes = selectedMinutes % 60
                        durationLabel.text = "Forschungszeit: " + (if (hours > 0) "$hours Std. " else "") + "$minutes Min."
                    }
                    override fun onStartTrackingTouch(seekBar: android.widget.SeekBar?) {}
                    override fun onStopTrackingTouch(seekBar: android.widget.SeekBar?) {}
                })
            }
            durationLabel.text = "Forschungszeit: ${selectedMinutes / 60} Std. ${selectedMinutes % 60} Min."
            val content = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                val padding = dp(24)
                setPadding(padding, dp(8), padding, 0)
                addView(TextView(this@MainActivity).apply {
                    text = "Zypher sucht wiederholt nach neuen öffentlichen Video-KI-Projekten. Bekannte Quellen werden innerhalb des Laufs dedupliziert. Die Dauer wird separat vom Video-Training gespeichert."
                    textSize = 15f
                })
                addView(durationLabel)
                addView(durationSlider)
                addView(TextView(this@MainActivity).apply { text = "5 Minuten                                      6 Stunden"; textSize = 12f })
            }
            AlertDialog.Builder(this).setTitle("Laufzeit der KI-Forschung")
                .setView(content).setNegativeButton("Abbrechen", null)
                .setPositiveButton("Forschung starten") { _, _ ->
                    researchPrefs.edit().putInt("duration_minutes", selectedMinutes).apply()
                    researchActive = true
                    researchPrefs.edit().putString("status", "starting").putInt("progress", 0)
                        .putString("message", "Forschungsdienst wird gestartet …").apply()
                    researchButton.isEnabled = false
                    researchStopButton.isEnabled = false
                    researchStatus.text = "Forschung wird im Vordergrunddienst gestartet …"
                    val serviceIntent = Intent(this, ResearchRunService::class.java)
                        .setAction(ResearchRunService.ACTION_START)
                        .putExtra(ResearchRunService.EXTRA_DURATION_MS, selectedMinutes.toLong() * 60_000L)
                    try {
                        startForegroundService(serviceIntent)
                        mainHandler.removeCallbacks(researchPoll)
                        mainHandler.post(researchPoll)
                    } catch (error: Exception) {
                        researchPrefs.edit().putString("status", "failed_partial")
                            .putString("message", error.message ?: "Forschungsdienst konnte nicht gestartet werden.").apply()
                        researchActive = false
                        researchButton.isEnabled = true
                        researchStopButton.isEnabled = false
                        researchStatus.text = "Forschungsdienst konnte nicht gestartet werden: ${error.message}"
                    }
                }.show()
        }
        researchStopButton = action("FORSCHUNG STOPPEN · TEILBERICHT SPEICHERN") {
            if (researchActive) {
                runCatching {
                    startService(Intent(this, ResearchRunService::class.java).setAction(ResearchRunService.ACTION_STOP))
                }.onFailure { researchStatus.text = "Abbruch konnte nicht angefordert werden: ${it.message}" }
                researchStatus.text = "Abbruch angefordert · Teilbericht wird gespeichert …"
                researchStopButton.isEnabled = false
            }
        }.apply { isEnabled = researchActive }
        researchPoll = object : Runnable {
            override fun run() {
                val state = researchPrefs.getString("status", "idle") ?: "idle"
                val message = researchPrefs.getString("message", "") ?: ""
                val progress = researchPrefs.getInt("progress", 0)
                researchActive = state == "starting" || state == "running" || state == "stopping"
                researchStatus.text = if (message.isBlank()) "Forschung $state · $progress %" else "$message · $progress %"
                researchButton.isEnabled = !researchActive
                researchStopButton.isEnabled = researchActive && state == "running"
                if (researchActive && !isFinishing && !isDestroyed) mainHandler.postDelayed(this, 1000L)
            }
        }
        researchButton.visibility = View.GONE
        researchStopButton.visibility = View.GONE
        researchCard.addView(action("LETZTEN FORSCHUNGSBERICHT ANZEIGEN") {
            val reports = File(filesDir, "zypher-research/reports").listFiles()
                ?.filter { it.isFile && it.name.startsWith("research-") && it.extension == "json" }
                ?.sortedByDescending { it.lastModified() }.orEmpty()
            val details = reports.firstOrNull()?.let { runCatching { JSONObject(it.readText()).toString(2) }.getOrElse { error -> "Bericht konnte nicht gelesen werden: ${error.message}" } }
                ?: "Noch kein Abschluss- oder Teilbericht vorhanden."
            AlertDialog.Builder(this).setTitle("Letzter KI-Forschungsbericht").setMessage(details)
                .setPositiveButton("Schließen", null)
                .setNeutralButton("Bericht kopieren") { _, _ ->
                    val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                    clipboard.setPrimaryClip(android.content.ClipData.newPlainText("Zypher KI-Forschungsbericht", details))
                }.show()
        })
        researchCard.addView(researchStatus)
        mainHandler.post(researchPoll)
        val studioPage = scrollPage(studioContent)

        // Core 0.20 adds public direct-URL web video ingestion and retains verifiable on-device learning alongside the on-device dataset pipeline. Legacy
        // milestone cards are intentionally removed; verified device diagnostics
        // remain isolated on the Render page.
        val trainingContent = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(4), dp(8), dp(4), dp(20))
        }
        trainingContent.addView(title("Autonomes Gesamttraining"))
        trainingContent.addView(researchCard)
        val core015Card = card()
        core015Card.addView(text("LOKALES VIDEO-LERNEN", 11f, 0xFF9BAAC0.toInt()))
        core015Card.addView(text("Videos finden. Lokal verarbeiten. Modell prüfen.", 17f, 0xFFF4F7FB.toInt()))
        core015Card.addView(text("Öffentliche, lizenzgeprüfte Quellen werden auf dem Gerät verarbeitet. Videos und Frames bleiben temporär; Modellgewichte und Checkpoints bleiben erhalten.", 12f))

        val onDeviceCard = card()
        onDeviceCard.addView(text("ON-DEVICE · GALAXY S26 ULTRA", 11f, 0xFF9BAAC0.toInt()))
        onDeviceCard.addView(text("Alles läuft lokal auf deinem Smartphone. Vor dem Start werden WLAN, Speicher und Akku geprüft.", 12f))
        onDeviceCard.addView(action("MODELLSTATUS ANZEIGEN") {
            val checkpointFile = File(filesDir, "zypher-training/streaming-checkpoint.json")
            val checkpoint = runCatching {
                if (checkpointFile.isFile) JSONObject(checkpointFile.readText()) else JSONObject()
            }.getOrElse { JSONObject() }
            val learner = StreamingTemporalLearner(File(filesDir, "zypher-training"))
            val currentSnapshot = learner.captureSnapshot()
            val savedHash = checkpoint.optString("model_sha256", "")
            val hashMatches = savedHash.isNotBlank() && savedHash == currentSnapshot.sha256
            val experimentDirectory = File(filesDir, "zypher-training/experiments/continuous-learning-007-100")
            val experimentCheckpoint = File(experimentDirectory, "streaming-temporal-model-v001.bin")
            val experimentReportFile = File(experimentDirectory, "continuous-learning-101-105-report.json")
            val experimentReport = runCatching {
                if (experimentReportFile.isFile) JSONObject(experimentReportFile.readText()) else JSONObject()
            }.getOrElse { JSONObject() }
            val details = buildString {
                append("Modellgröße: ").append(learner.modelBytes()).append(" Bytes\n")
                append("Trainingsschritte: ").append(learner.trainingSteps).append("\n")
                append("Veränderte Parameter (letzter Clip): ")
                    .append(checkpoint.optInt("model_changed_parameters_last_clip", 0)).append("/")
                    .append(checkpoint.optInt("model_parameter_count", 4160)).append("\n")
                append("L2-Parameteränderung: ").append(checkpoint.optDouble("model_delta_l2_last_clip", 0.0)).append("\n")
                append("Gespeicherter Modellhash: ").append(if (savedHash.isBlank()) "Noch kein Checkpoint" else savedHash).append("\n")
                append("Hash nach erneutem Laden: ").append(currentSnapshot.sha256).append("\n")
                append("Wiederherstellung geprüft: ").append(if (hashMatches) "JA" else "NEIN / kein passender Checkpoint").append("\n")
                append("Speicherprüfung im letzten Lauf: ").append(if (checkpoint.optBoolean("model_persistence_verified", false)) "bestätigt" else "nicht bestätigt").append("\n\n")
                append("SEPARATER EXPERIMENT-CHECKPOINT 007–105\n")
                append("Checkpoint vorhanden: ").append(if (experimentCheckpoint.isFile && experimentCheckpoint.length() > 0L) "JA" else "NEIN").append("\n")
                append("Checkpoint-Pfad: ").append(experimentCheckpoint.absolutePath).append("\n")
                append("Checkpoint-Dateigröße: ").append(if (experimentCheckpoint.isFile) experimentCheckpoint.length() else 0L).append(" Bytes\n")
                append("Experimente 101–105: ").append(if (experimentReport.optBoolean("passed", false)) "PASS" else if (experimentReport.length() > 0) "NICHT BESTANDEN" else "Noch kein Bericht").append("\n")
                append("Trainingsschritte Experiment-Checkpoint: ").append(experimentReport.optLong("totalTrainingSteps", 0L)).append("\n")
                append("Experiment-Modellhash: ").append(experimentReport.optString("finalHash", "nicht verfügbar")).append("\n")
                append("Hash nach erneutem Laden: ").append(experimentReport.optString("reloadHash", "nicht verfügbar")).append("\n")
                append("Experiment-Checkpoint wiederhergestellt: ").append(if (experimentReport.optString("finalHash").isNotBlank() && experimentReport.optString("finalHash") == experimentReport.optString("reloadHash")) "JA" else "nicht bestätigt")
            }
            AlertDialog.Builder(this).setTitle("Modellstatus · Core ${BuildConfig.CORE_VERSION}").setMessage(details)
                .setPositiveButton("Schließen", null)
                .setNeutralButton("Details kopieren") { _, _ ->
                    val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                    clipboard.setPrimaryClip(android.content.ClipData.newPlainText("Zypher AI Modellstatus", details))
                }.show()
        })
        onDeviceCard.addView(text("EIN KOORDINIERTER GESAMTLAUF", 11f, 0xFF9BAAC0.toInt()))
        onDeviceCard.addView(text("KI-Forschung, autonomes Bildlernen und Videolernen laufen über denselben Koordinator. Der Nachtlauf nutzt täglich 00:00–06:00 Uhr dieselbe Steuerung. Bildlernen verwendet derzeit einen kleinen CPU-Rekonstruktionsprototyp, kein Bildgenerierungsmodell.", 12f))
        onDeviceCard.addView(text("Ein Start aktiviert Forschung, Bildsuche und Videolernen parallel. Gemeinsames Downloadlimit: 2 GiB pro Lauf. Standardmäßig nur WLAN. Temporäre Bild- und Videodateien werden nach der Verarbeitung oder beim Abbruch gelöscht; Checkpoints und Provenienz bleiben erhalten.", 12f))
        onDeviceCard.addView(action("AUTONOMES GESAMTTRAINING STARTEN") {
            var selectedMinutes = 60
            val durationLabel = TextView(this).apply {
                text = "Laufzeit: 1 Std. 0 Min."
                textSize = 16f
                setPadding(0, dp(12), 0, dp(4))
            }
            val durationSlider = android.widget.SeekBar(this).apply {
                max = 355
                progress = 55
                setOnSeekBarChangeListener(object : android.widget.SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(seekBar: android.widget.SeekBar?, progress: Int, fromUser: Boolean) {
                        selectedMinutes = progress + 5
                        val hours = selectedMinutes / 60
                        val minutes = selectedMinutes % 60
                        durationLabel.text = "Laufzeit: " +
                            (if (hours > 0) "$hours Std. " else "") + "$minutes Min."
                    }
                    override fun onStartTrackingTouch(seekBar: android.widget.SeekBar?) {}
                    override fun onStopTrackingTouch(seekBar: android.widget.SeekBar?) {}
                })
            }
            val wifiOption = android.widget.RadioButton(this).apply {
                id = View.generateViewId()
                text = "Nur WLAN verwenden"
                isChecked = true
            }
            val mobileOption = android.widget.RadioButton(this).apply {
                id = View.generateViewId()
                text = "Mobile Daten ausdrücklich erlauben"
            }
            val networkChoices = android.widget.RadioGroup(this).apply {
                orientation = android.widget.RadioGroup.VERTICAL
                addView(wifiOption)
                addView(mobileOption)
                check(wifiOption.id)
            }
            val dialogContent = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                val padding = dp(24)
                setPadding(padding, dp(8), padding, 0)
                addView(TextView(this@MainActivity).apply {
                    text = "KI-Forschung, Bildsuche und Videolernen starten parallel. Das gemeinsame Medienlimit beträgt 2 GiB. Mobile Daten bleiben gesperrt, solange du sie hier nicht ausdrücklich freigibst."
                    textSize = 15f
                })
                addView(durationLabel)
                addView(durationSlider)
                addView(TextView(this@MainActivity).apply {
                    text = "5 Minuten                                      6 Stunden"
                    textSize = 12f
                })
                addView(networkChoices)
            }
            AlertDialog.Builder(this)
                .setTitle("Autonomes Gesamttraining starten?")
                .setView(dialogContent)
                .setNegativeButton("Abbrechen", null)
                .setPositiveButton("Jetzt starten") { _, _ ->
                    val allowMobileData = networkChoices.checkedRadioButtonId == mobileOption.id
                    val error = NightRunCoordinator.startManual(this, selectedMinutes.toLong() * 60_000L, allowMobileData)
                    if (error == null) {
                        startTrainingStatusPolling()
                        refreshOnDeviceStatus()
                        Toast.makeText(this, "Gesamttraining gestartet: Forschung, Bildsuche und Videolernen.", Toast.LENGTH_LONG).show()
                    } else {
                        Toast.makeText(this, error, Toast.LENGTH_LONG).show()
                    }
                }
                .show()
        })
        onDeviceCard.addView(action("LETZTEN GESAMTBERICHT ANZEIGEN") {
            val unifiedPrefs = getSharedPreferences(UnifiedAutonomousTrainingCoordinator.PREFS, MODE_PRIVATE)
            val latestPath = unifiedPrefs.getString("latest_report_path", "").orEmpty()
            val latestFile = latestPath.takeIf { it.isNotBlank() }?.let(::File)?.takeIf { it.isFile }
            val reports = File(filesDir, "zypher-night-reports").listFiles()
                ?.filter { it.isFile && it.name.startsWith("combined-") && it.extension == "json" }
                ?.sortedByDescending { it.lastModified() }.orEmpty()
            val latestNight = reports.firstOrNull()
            val details = (latestFile ?: latestNight)?.let { runCatching { JSONObject(it.readText()).toString(2) }.getOrElse { error -> "Gesamtbericht konnte nicht gelesen werden: ${error.message}" } }
                ?: "Noch kein Gesamttraining abgeschlossen."
            AlertDialog.Builder(this).setTitle("Letzter Gesamtbericht").setMessage(details)
                .setPositiveButton("Schließen", null)
                .setNeutralButton("Bericht kopieren") { _, _ ->
                    val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                    clipboard.setPrimaryClip(android.content.ClipData.newPlainText("Zypher gemeinsamer Nachtbericht", details))
                }.show()
        })
        val trainingStatus = text("Noch kein Streaming-Lernlauf gestartet.", 12f)
        trainingStatusView = trainingStatus
        val trainingElapsed = text("Laufzeit: --:--:--", 14f, 0xFFE6EDF7.toInt())
        trainingElapsedView = trainingElapsed
        val trainingProgress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            progress = trainingPrefs.getInt("progress", 0)
        }
        trainingProgressView = trainingProgress
        val trainingDetail = text(trainingPrefs.getString("message", "") ?: "", 11f, 0xFF9BAAC0.toInt())
        trainingDetailView = trainingDetail
        val trainingStorage = text(temporaryTrainingStorageSummary(), 11f, 0xFF9BAAC0.toInt())
        trainingStorageView = trainingStorage

        onDeviceCard.addView(text("ADVANCED VALIDATION · EXPERIMENTE 106–115", 11f, 0xFF9BAAC0.toInt()))
        onDeviceCard.addView(text("Expliziter synthetischer Belastungstest. Läuft isoliert auf dem Smartphone, verändert nicht das produktive Hauptmodell und startet nicht im Nachtlauf. Hohe Last kann Akku und Temperatur beeinflussen.", 12f))
        onDeviceCard.addView(action("EXPERIMENTE 106–115 STARTEN") {
            if (trainingPrefs.getString("status", "idle") in listOf("starting", "running", "cancelling")) {
                Toast.makeText(this, "Bitte zuerst den aktiven Video-Lernlauf beenden.", Toast.LENGTH_LONG).show()
                return@action
            }
            advancedExperimentsCancelled.set(false)
            val dialogText = TextView(this).apply {
                text = "Experimente werden vorbereitet …"
                setTextColor(0xFFD0D8E2.toInt())
                setPadding(24, 20, 24, 20)
            }
            val dialog = AlertDialog.Builder(this).setTitle("Core 0.40 · Experimente 106–115")
                .setView(ScrollView(this).apply { addView(dialogText) })
                .setNegativeButton("Abbrechen") { _, _ -> advancedExperimentsCancelled.set(true) }
                .setCancelable(false).create()
            dialog.show()
            worker.execute {
                val report = runCatching {
                    Core040AdvancedExperimentRunner.run(this, advancedExperimentsCancelled) { phase ->
                        mainHandler.post { if (!isFinishing && dialog.isShowing) dialogText.text = phase }
                    }
                }.getOrElse { error ->
                    JSONObject().put("status", "FAIL").put("error", error.message ?: error.javaClass.simpleName)
                }
                mainHandler.post {
                    if (!isFinishing && dialog.isShowing) {
                        dialog.setCancelable(true)
                        dialog.setButton(AlertDialog.BUTTON_POSITIVE, "Bericht kopieren") { _, _ ->
                            val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                            clipboard.setPrimaryClip(android.content.ClipData.newPlainText("Zypher Experimente 106–115", report.toString(2)))
                        }
                        dialog.setButton(AlertDialog.BUTTON_NEUTRAL, "Schließen") { _, _ -> dialog.dismiss() }
                        dialogText.text = report.toString(2)
                    }
                }
            }
        })
        onDeviceCard.addView(action("EXPERIMENT-LAUF ABBRECHEN") {
            advancedExperimentsCancelled.set(true)
            Toast.makeText(this, "Sicherer Abbruch angefordert. Der aktuelle Checkpoint bleibt erhalten.", Toast.LENGTH_LONG).show()
        })

        onDeviceCard.addView(action("EIGENES TESTVIDEO IMPORTIEREN") {
            android.app.AlertDialog.Builder(this)
                .setTitle("Trainingsdatensatz kennzeichnen")
                .setItems(arrayOf(
                    "Qualitätsvergleich · wird trainiert",
                    "Normales Testvideo · wird trainiert",
                    "Unbekanntes Prüfvideo · Vorher-Baseline (nicht trainieren)",
                    "Dasselbe Prüfvideo · Nachher-Vergleich (nicht trainieren)"
                )) { _, selected ->
                    pendingLocalDatasetRole = when (selected) {
                        2 -> OnDeviceVideoTrainingService.DATASET_ROLE_HOLDOUT_BEFORE
                        3 -> OnDeviceVideoTrainingService.DATASET_ROLE_HOLDOUT_AFTER
                        0 -> OnDeviceVideoTrainingService.DATASET_ROLE_QUALITY
                        else -> OnDeviceVideoTrainingService.DATASET_ROLE_STANDARD
                    }
                    val picker = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                        addCategory(Intent.CATEGORY_OPENABLE)
                        type = "video/*"
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
                    }
                    try {
                        startActivityForResult(picker, trainingVideoRequestCode)
                    } catch (error: Exception) {
                        trainingStatus.text = "Videoauswahl konnte nicht geöffnet werden: ${error.message}"
                    }
                }
                .setNegativeButton("Abbrechen", null)
                .show()
        })
        onDeviceCard.addView(action("EIGENES TESTBILD IMPORTIEREN · ON-DEVICE-TRAINING") {
            val currentState = trainingPrefs.getString("status", "idle") ?: "idle"
            if (currentState in listOf("starting", "running", "cancelling")) {
                Toast.makeText(this, "Bitte zuerst den aktiven Video-Lernlauf beenden.", Toast.LENGTH_LONG).show()
            } else {
                val picker = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = "image/*"
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                try {
                    startActivityForResult(picker, imageTrainingRequestCode)
                } catch (error: Exception) {
                    Toast.makeText(this, "Bildauswahl konnte nicht geöffnet werden: ${error.message}", Toast.LENGTH_LONG).show()
                }
            }
        })
        onDeviceCard.addView(text(
            "Bildtraining-Prototyp: Ein kleines eigenes 64-Feature-Rekonstruktionsmodell wird lokal auf dem Gerät mit Forward, Gradienten und SGD trainiert. Der Bericht weist Gewichtsänderung und Checkpoint-Wiederherstellung nach. Dies ist noch kein Bildgenerator und kein GPU-Trainingsnachweis.",
            11f, 0xFF9BAAC0.toInt()
        ))
        onDeviceCard.addView(text(
            "Echte Lernprüfung: Zuerst ein unbekanntes Prüfvideo als Vorher-Baseline messen. Danach ausschließlich mit anderen Videos trainieren. Anschließend exakt dieselbe Prüfdatei erneut als Nachher-Vergleich messen. Das Prüfvideo wird in beiden Phasen vollständig vom Training ausgeschlossen; Video-SHA-256, Modell-SHA-256, MSE und Verbesserung werden unveränderlich protokolliert.",
            11f, 0xFF9BAAC0.toInt()
        ))

        onDeviceCard.addView(action("LETZTE UNABHÄNGIGE LERNPRÜFUNG ANZEIGEN") {
            val proofDirectory = File(filesDir, "zypher-training/independent-holdout-proof")
            val latest = proofDirectory.listFiles()
                ?.filter { it.isFile && (it.name.endsWith(".before.json") || it.name.endsWith(".after.json")) }
                ?.maxByOrNull { it.lastModified() }
            if (latest == null) {
                Toast.makeText(this, "Noch keine unabhängige Lernprüfung gespeichert.", Toast.LENGTH_LONG).show()
            } else {
                runCatching {
                    val report = JSONObject(latest.readText())
                    val details = buildString {
                        append("Phase: ").append(report.optString("phase")).append("\n")
                        append("Split: ").append(report.optString("split")).append("\n")
                        append("Prüfvideo SHA-256: ").append(report.optString("videoSha256")).append("\n")
                        append("Modell SHA-256: ").append(report.optString("modelSha256")).append("\n")
                        append("Trainingsschritte: ").append(report.optLong("trainingSteps")).append("\n")
                        append("Untrainierte Frame-Paare: ").append(report.optInt("sampleCount")).append("\n")
                        append("Zeitlicher Vorhersage-MSE: ").append(report.optDouble("temporalPredictionMse"))
                        if (report.has("deltaMseVsBefore") && !report.isNull("deltaMseVsBefore")) {
                            append("\nMSE-Änderung: ").append(report.optDouble("deltaMseVsBefore"))
                            append("\nVerbessert: ").append(if (report.optBoolean("improvedVsBefore")) "JA" else "NEIN")
                        } else {
                            append("\nBaseline gespeichert. Nach Training auf anderen Videos dieselbe Datei erneut prüfen.")
                        }
                        append("\nSemantische Promptqualität: NICHT GEMESSEN")
                    }
                    android.app.AlertDialog.Builder(this)
                        .setTitle("Unabhängige Lernprüfung")
                        .setMessage(details)
                        .setPositiveButton("Schließen", null)
                        .setNeutralButton("Bericht kopieren") { _, _ ->
                            val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                            clipboard.setPrimaryClip(android.content.ClipData.newPlainText("Zypher Holdout Proof", report.toString(2)))
                        }
                        .show()
                }.onFailure {
                    Toast.makeText(this, "Holdout-Bericht ist beschädigt: ${it.message}", Toast.LENGTH_LONG).show()
                }
            }
        })

        onDeviceCard.addView(action("AUTONOMES WEB-TRAINING STARTEN") {
            val currentState = trainingPrefs.getString("status", "idle") ?: "idle"
            if (currentState == "starting" || currentState == "running" || currentState == "cancelling") {
                Toast.makeText(this, "Ein Video-/Streaming-Lauf ist bereits aktiv.", Toast.LENGTH_LONG).show()
                return@action
            }
            val wifiOption = android.widget.RadioButton(this).apply {
                id = View.generateViewId()
                text = "Nur WLAN verwenden"
                isChecked = true
            }
            val mobileOption = android.widget.RadioButton(this).apply {
                id = View.generateViewId()
                text = "Mobile Daten für diesen Lauf erlauben"
            }
            val networkChoices = android.widget.RadioGroup(this).apply {
                orientation = android.widget.RadioGroup.VERTICAL
                addView(wifiOption)
                addView(mobileOption)
                check(wifiOption.id)
            }
            var selectedMinutes = 60
            val durationLabel = TextView(this).apply {
                text = "Gewünschte Lernzeit: 1 Std. 0 Min."
                textSize = 16f
                setPadding(0, dp(12), 0, dp(4))
            }
            val durationSlider = android.widget.SeekBar(this).apply {
                max = 355
                progress = 55
                setOnSeekBarChangeListener(object : android.widget.SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(seekBar: android.widget.SeekBar?, progress: Int, fromUser: Boolean) {
                        selectedMinutes = progress + 5
                        val hours = selectedMinutes / 60
                        val minutes = selectedMinutes % 60
                        durationLabel.text = "Gewünschte Lernzeit: " +
                            (if (hours > 0) hours.toString() + " Std. " else "") + minutes.toString() + " Min."
                    }
                    override fun onStartTrackingTouch(seekBar: android.widget.SeekBar?) {}
                    override fun onStopTrackingTouch(seekBar: android.widget.SeekBar?) {}
                })
            }
            val networkDialogContent = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                val padding = (24 * resources.displayMetrics.density).toInt()
                setPadding(padding, (8 * resources.displayMetrics.density).toInt(), padding, 0)
                addView(TextView(this@MainActivity).apply {
                    text = "Zypher sucht fortlaufend nach neuen, geeigneten Videos. Bereits gelernte Dateien werden übersprungen. Die Lernzeit bestimmst du selbst. Mobile Daten können je nach Videogröße dein Datenvolumen belasten."
                    textSize = 16f
                })
                addView(durationLabel)
                addView(durationSlider)
                addView(TextView(this@MainActivity).apply { text = "5 Minuten                                      6 Stunden"; textSize = 12f })
                addView(networkChoices)
            }
            AlertDialog.Builder(this)
                .setTitle("Netzwerkfreigabe für Web-Training")
                .setView(networkDialogContent)
                .setNegativeButton("Abbrechen", null)
                .setPositiveButton("Suche und Lernen starten") { _, _ ->
                    val allowMobileData = networkChoices.checkedRadioButtonId == mobileOption.id
                    beginTrainingStatus("Autonomes Web-Training", "Öffentliche Kataloge werden durchsucht. Geeignete Videos werden automatisch geladen und lokal gelernt …")
                    val catalogIntent = Intent(this, OnDeviceVideoTrainingService::class.java)
                        .setAction(OnDeviceVideoTrainingService.ACTION_START)
                        .putExtra(OnDeviceVideoTrainingService.EXTRA_AUTONOMOUS_CATALOG, true)
                        .putExtra(OnDeviceVideoTrainingService.EXTRA_ALLOW_MOBILE_DATA, allowMobileData)
                        .putExtra(OnDeviceVideoTrainingService.EXTRA_RUN_DURATION_MS, selectedMinutes.toLong() * 60_000L)
                        .putExtra(OnDeviceVideoTrainingService.EXTRA_RUN_ID, trainingPrefs.getString("run_id", ""))
                    try {
                        startForegroundService(catalogIntent)
                    } catch (error: Exception) {
                        setTrainingStartFailure(error.message ?: "Autonomes Web-Training konnte nicht gestartet werden.")
                    }
                }
                .show()
        }.apply { visibility = View.GONE })

        val advancedTrainingOptions = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
        }
        advancedTrainingOptions.addView(action("ÖFFENTLICHE WEB-VIDEO-URL IMPORTIEREN") {
            val currentState = trainingPrefs.getString("status", "idle") ?: "idle"
            if (currentState == "starting" || currentState == "running" || currentState == "cancelling") {
                Toast.makeText(this, "Ein Video-/Streaming-Lauf ist bereits aktiv.", Toast.LENGTH_LONG).show()
                return@action
            }
            val urlInput = EditText(this).apply {
                hint = "https://example.org/animation.mp4"
                inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_URI
                setSingleLine(true)
            }
            AlertDialog.Builder(this)
                .setTitle("Öffentliches Webvideo importieren")
                .setMessage("Füge eine direkte, öffentlich abrufbare Video-Datei-URL ein (MP4, WebM oder andere Android-kompatible Videodatei). Geschützte Plattformstreams, Login-Inhalte und DRM werden nicht umgangen.")
                .setView(urlInput)
                .setNegativeButton("Abbrechen", null)
                .setPositiveButton("Lokal herunterladen und lernen") { _, _ ->
                    val videoUrl = urlInput.text?.toString()?.trim().orEmpty()
                    if (videoUrl.isBlank()) {
                        Toast.makeText(this, "Bitte eine Video-URL einfügen.", Toast.LENGTH_LONG).show()
                        return@setPositiveButton
                    }
                    beginTrainingStatus("Webvideo wird vorbereitet", "Öffentliche Video-URL angenommen. Quelle und Abrufbarkeit werden geprüft …")
                    val webIntent = Intent(this, OnDeviceVideoTrainingService::class.java)
                        .setAction(OnDeviceVideoTrainingService.ACTION_START)
                        .putExtra(OnDeviceVideoTrainingService.EXTRA_WEB_VIDEO_URL, videoUrl)
                        .putExtra(OnDeviceVideoTrainingService.EXTRA_TEST_MODE, true)
                        .putExtra(OnDeviceVideoTrainingService.EXTRA_RUN_ID, trainingPrefs.getString("run_id", ""))
                    try {
                        startForegroundService(webIntent)
                    } catch (error: Exception) {
                        setTrainingStartFailure(error.message ?: "Webvideo-Dienst konnte nicht gestartet werden.")
                    }
                }
                .show()
        })
        advancedTrainingOptions.addView(text(
            "Webimport: direkte öffentliche Video-Datei-URLs. Die Quelle wird temporär heruntergeladen, lokal dekodiert und danach gelöscht. Normale Webseiten-Links und Plattformseiten benötigen eigene, erlaubte Quelladapter.",
            12f, 0xFF9BAAC0.toInt()
        ))

        onDeviceCard.addView(action("WEITERE IMPORTOPTIONEN ANZEIGEN") {
            val show = advancedTrainingOptions.visibility != View.VISIBLE
            advancedTrainingOptions.visibility = if (show) View.VISIBLE else View.GONE
        })
        onDeviceCard.addView(advancedTrainingOptions)
        onDeviceCard.addView(action("GESAMTTRAINING SICHER STOPPEN") {
            try {
                UnifiedAutonomousTrainingCoordinator.stop(this)
                trainingStatus.text = "Sicherer Stopp angefordert · temporäre Medien werden gelöscht, Checkpoints bleiben erhalten."
            } catch (error: Exception) {
                trainingStatus.text = "Stopp fehlgeschlagen: ${error.message}"
            }
        })
        onDeviceCard.addView(trainingStatus)
        onDeviceCard.addView(trainingElapsed)
        onDeviceCard.addView(trainingProgress)
        onDeviceCard.addView(trainingDetail)
        onDeviceCard.addView(action("QUELLEN- & FEHLERDETAILS ANZEIGEN") {
            val details = buildString {
                append("Video: ").append(trainingPrefs.getString("last_source_title", "Noch keine Quelle")).append('\n')
                append("Quelle: ").append(trainingPrefs.getString("last_source", "–")).append('\n')
                append("Fundseite: ").append(trainingPrefs.getString("last_source_page", "–")).append('\n')
                append("Medienadresse: ").append(trainingPrefs.getString("last_media_url", "–")).append('\n')
                append("Container: ").append(trainingPrefs.getString("last_container", "–")).append('\n')
                append("MIME: ").append(trainingPrefs.getString("last_mime", "–")).append('\n')
                append("Download: ").append(trainingPrefs.getLong("last_download_bytes", 0L)).append(" Bytes\n")
                append("HTTP-Status: ").append(trainingPrefs.getString("last_download_http", "–")).append('\n')
                append("Antwort-MIME: ").append(trainingPrefs.getString("last_download_mime", "–")).append('\n')
                append("Finale URL: ").append(trainingPrefs.getString("last_download_final_url", "–")).append('\n')
                append("Deklarierte Bytes: ").append(trainingPrefs.getLong("last_download_declared_bytes", -1L)).append('\n')
                append("Download-Ausnahme: ").append(trainingPrefs.getString("last_download_exception", "–")).append('\n')
                val downloadError = trainingPrefs.getString("last_download_error", "").orEmpty()
                if (downloadError.isNotBlank()) append("Download-Fehler: ").append(downloadError).append('\n')
                val probe = runCatching { org.json.JSONObject(trainingPrefs.getString("last_video_probe", "{}") ?: "{}") }.getOrElse { org.json.JSONObject() }
                if (probe.length() > 0) {
                    append("Videoformat-Analyse: ").append(probe.optString("container", "unbekannt"))
                        .append(" · Tracks: ").append(probe.optInt("trackCount")).append("\n")
                    val tracks = probe.optJSONArray("tracks") ?: org.json.JSONArray()
                    for (index in 0 until tracks.length()) {
                        val track = tracks.optJSONObject(index) ?: continue
                        append("  ").append(track.optString("kind")).append(": ").append(track.optString("mime"))
                        if (track.has("width") || track.has("height")) append(" · ").append(track.optInt("width")).append("×").append(track.optInt("height"))
                        if (track.has("frameRate")) append(" · ").append(track.optInt("frameRate")).append(" FPS")
                        if (track.has("decoderAvailable")) append(" · Decoder: ").append(if (track.optBoolean("decoderAvailable")) "vorhanden" else "nicht gefunden")
                        append("\n")
                    }
                    val probeError = probe.optString("extractorError").ifBlank { probe.optString("retrieverError") }
                    if (probeError.isNotBlank()) append("Analysehinweis: ").append(probeError).append("\n")
                }
                val error = trainingPrefs.getString("last_error", "").orEmpty()
                if (error.isNotBlank()) append("\nLetzter Fehler:\n").append(error)
                val failures = runCatching { org.json.JSONArray(trainingPrefs.getString("web_catalog_failures", "[]") ?: "[]") }.getOrNull()
                if (failures != null && failures.length() > 0) {
                    append("\n\nLetzte fehlgeschlagene Quellen: ").append(failures.length()).append('\n')
                    val firstFailure = (failures.length() - 20).coerceAtLeast(0)
                    for (index in firstFailure until failures.length()) {
                        val failure = failures.optJSONObject(index) ?: continue
                        append(index + 1).append(". ").append(failure.optString("title", "Unbekannte Quelle"))
                            .append(" · ").append(failure.optString("source", "unbekannt")).append('\n')
                        append("Fehler: ").append(failure.optString("error", "Keine Fehlerdetails gespeichert").take(700)).append('\n')
                    }
                }
            }
            AlertDialog.Builder(this).setTitle("Quellen- und Fehlerdiagnose").setMessage(details)
                .setPositiveButton("Schließen", null).setNeutralButton("Details kopieren") { _, _ ->
                    val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                    clipboard.setPrimaryClip(android.content.ClipData.newPlainText("Zypher AI Quellen- und Fehlerdiagnose", details))
                }.show()
        })
        onDeviceCard.addView(action("VIDEOFORMAT-INVENTAR ANZEIGEN") {
            val inventory = runCatching {
                org.json.JSONArray(trainingPrefs.getString("video_format_inventory", "[]") ?: "[]")
            }.getOrElse { org.json.JSONArray() }
            val details = buildString {
                append("Erfasste Videodateien: ").append(inventory.length()).append("\n\n")
                if (inventory.length() == 0) {
                    append("Noch keine Videodatei wurde technisch untersucht.")
                } else {
                    val start = (inventory.length() - 30).coerceAtLeast(0)
                    for (index in start until inventory.length()) {
                        val item = inventory.optJSONObject(index) ?: continue
                        val probe = item.optJSONObject("probe") ?: org.json.JSONObject()
                        append(index + 1).append(". ").append(item.optString("title")).append("\n")
                        append("Quelle: ").append(item.optString("source")).append(" · Status: ").append(item.optString("status")).append("\n")
                        append("Container: ").append(probe.optString("container", "unbekannt"))
                            .append(" · MIME: ").append(probe.optString("declaredMime", "unbekannt")).append("\n")
                        append("Größe: ").append(probe.optLong("fileBytes")).append(" Bytes · Tracks: ").append(probe.optInt("trackCount")).append("\n")
                        append("Dauer: ").append(probe.optString("durationMs", "unbekannt")).append(" ms · Auflösung: ")
                            .append(probe.optString("width", "?")).append("×").append(probe.optString("height", "?"))
                            .append(" · Bitrate: ").append(probe.optString("bitRate", "unbekannt")).append(" Bit/s\n")
                        if (probe.has("nativeTheoraFrameRate")) {
                            append("Native Theora-Metadaten: ").append(probe.optString("nativeTheoraFrameRate"))
                                .append(" FPS · Zeitbasis aus Ogg-Granule-Positionen · Dauer ")
                                .append(probe.optLong("durationMs")).append(" ms\n")
                        }
                        val tracks = probe.optJSONArray("tracks") ?: org.json.JSONArray()
                        for (trackIndex in 0 until tracks.length()) {
                            val track = tracks.optJSONObject(trackIndex) ?: continue
                            append("  ").append(track.optString("kind")).append(": ").append(track.optString("mime"))
                            if (track.has("width") || track.has("height")) append(" · ").append(track.optInt("width")).append("×").append(track.optInt("height"))
                            if (track.has("frameRate")) append(" · ").append(track.optInt("frameRate")).append(" FPS")
                            if (track.has("bitRate")) append(" · ").append(track.optInt("bitRate")).append(" Bit/s")
                            if (track.has("sampleRate")) append(" · ").append(track.optInt("sampleRate")).append(" Hz")
                            if (track.has("channels")) append(" · ").append(track.optInt("channels")).append(" Kanäle")
                            if (track.has("decoderAvailable")) {
                                val decoders = track.optJSONArray("decoderNames") ?: org.json.JSONArray()
                                append(" · Decoder: ").append(if (track.optBoolean("decoderAvailable")) {
                                    (0 until decoders.length()).mapNotNull { decoders.optString(it).takeIf { name -> name.isNotBlank() } }.joinToString(", ")
                                } else "nicht gefunden")
                            }
                            append("\n")
                        }
                        val ogg = probe.optJSONObject("oggAnalysis")
                        if (ogg != null) {
                            append("Ogg-Analyse: ").append(ogg.optInt("streamCount")).append(" logische Streams · ")
                                .append(ogg.optInt("pagesScanned")).append(" Seiten untersucht · ")
                                .append(ogg.optInt("bytesScanned")).append(" / ").append(ogg.optLong("fileBytes", probe.optLong("fileBytes"))).append(" Bytes gelesen · Scanlimit: 64 MiB\n")
                            append("Lesevorgang: ").append(ogg.optInt("readCalls")).append(" Lesezugriffe · angefordert: ")
                                .append(ogg.optLong("requestedBytes")).append(" Bytes · Parserposition: ")
                                .append(ogg.optInt("parseOffsetBytes")).append(" Bytes · Seitenlimit erreicht: ")
                                .append(ogg.optBoolean("pageLimitReached")).append('\n')
                            if (ogg.optString("readError").isNotBlank()) append("Ogg-Lesefehler: ").append(ogg.optString("readError")).append('\n')
                            append("Native Theora-Prüfung: ").append(if (ogg.optBoolean("nativeTheoraDecodeVerified")) {
                                "bestanden · " + ogg.optInt("nativeTheoraFramesDecoded") + " echte Frames dekodiert"
                            } else "nicht bestanden / nicht nachgewiesen").append("\n")
                            if (!ogg.optBoolean("nativeTheoraDecodeVerified")) {
                                append("Native Decoder-Fehler: ").append(ogg.optString("nativeTheoraDecodeError", "Kein Detail verfügbar")).append("\n")
                            }
                            val streams = ogg.optJSONArray("streams") ?: org.json.JSONArray()
                            for (streamIndex in 0 until streams.length()) {
                                val stream = streams.optJSONObject(streamIndex) ?: continue
                                val decoderNames = stream.optJSONArray("decoderNames") ?: org.json.JSONArray()
                                append("  Ogg-Codec: ").append(stream.optString("codec")).append(" · ")
                                    .append(stream.optString("mime")).append(" · Decoder: ")
                                    .append(if (stream.optBoolean("decoderAvailable")) {
                                        (0 until decoderNames.length()).mapNotNull { decoderNames.optString(it).takeIf { name -> name.isNotBlank() } }.joinToString(", ")
                                    } else "nicht gefunden")
                                    .append(" · Header: ").append(stream.optString("headerHex")).append("\n")
                            }
                            if (!ogg.optBoolean("complete")) append("Ogg-Analyse unvollständig: ").append(ogg.optString("parseError", if (ogg.optBoolean("scanLimitReached")) "64-MiB-Scanlimit erreicht" else "Kein vollständiger Codec-Scan")).append("\n")
                        }
                        val failure = item.optString("failure")
                        if (failure.isNotBlank()) append("Fehler: ").append(failure).append("\n")
                        append("\n")
                    }
                }
            }
            AlertDialog.Builder(this).setTitle("Videoformat-Inventar · Core ${BuildConfig.CORE_VERSION}").setMessage(details)
                .setPositiveButton("Schließen", null).setNeutralButton("Bericht kopieren") { _, _ ->
                    val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                    clipboard.setPrimaryClip(android.content.ClipData.newPlainText("Zypher AI Videoformat-Inventar", details))
                }.show()
        })
        onDeviceCard.addView(action("AUTONOMES LERNPROTOKOLL ANZEIGEN") {
            val history = runCatching {
                org.json.JSONArray(trainingPrefs.getString("autonomous_training_reports", "[]") ?: "[]")
            }.getOrElse { org.json.JSONArray() }
            val details = buildString {
                append("Fortschritt bis zur ersten eigenen Videogenerierung: 35 %\n")
                append("Messbasis: vorhandene Grundlagen sind Videoaufnahme, On-Device-Training, Holdout-Validierung, Checkpoint-Speicherung und autonome Quellensuche. Die trainierte Encoder/Decoder-, Diffusions-, Prompt-Inferenz- und Exportkette fehlt noch.\n")
                append("Gespeicherte autonome Lernläufe: ").append(history.length()).append("\n")
                append("Jeder Lauf vergleicht den Modellzustand vor und nach dem Training.\n")
                append("Die Prozentzahl ist ein gewichteter Technik-Meilensteinstand, kein Intelligenz- oder Trainingsgrad.\n")
                if (history.length() > 0) {
                    val latest = history.optJSONObject(history.length() - 1) ?: org.json.JSONObject()
                    val milestones = latest.optJSONArray("generation_milestones") ?: org.json.JSONArray()
                    append("Meilensteine der ersten Generierung:\n")
                    for (milestoneIndex in 0 until milestones.length()) {
                        val milestone = milestones.optJSONObject(milestoneIndex) ?: continue
                        append(if (milestone.optBoolean("complete")) "✓ " else "○ ")
                            .append(milestone.optString("name")).append(" · ")
                            .append(milestone.optInt("weight_percent")).append(" %\n")
                    }
                }
                append("\n")
                if (history.length() == 0) {
                    append("Noch kein autonomer Web-Lernlauf abgeschlossen. Der erste Bericht wird nach dem nächsten Lauf hier gespeichert.")
                } else {
                    append("Angezeigt werden die letzten maximal 10 Lernläufe; die vollständige Historie bleibt gespeichert.\n\n")
                    for (index in history.length() - 1 downTo maxOf(0, history.length() - 10)) {
                        val report = history.optJSONObject(index) ?: continue
                        val beforeLoss = if (report.isNull("validation_loss_before_avg")) "n. v." else "%.6f".format(java.util.Locale.US, report.optDouble("validation_loss_before_avg"))
                        val afterLoss = if (report.isNull("validation_loss_after_avg")) "n. v." else "%.6f".format(java.util.Locale.US, report.optDouble("validation_loss_after_avg"))
                        val improvement = if (report.isNull("validation_improvement_percent")) "n. v." else "%.2f %%".format(java.util.Locale.GERMANY, report.optDouble("validation_improvement_percent"))
                        append("Lernlauf ").append(index + 1).append(" · ")
                            .append(java.text.SimpleDateFormat("dd.MM.yyyy HH:mm", java.util.Locale.GERMANY).format(java.util.Date(report.optLong("finished_at")))).append("\n")
                        append("Status: ").append(report.optString("status")).append(" · Laufzeit: ")
                            .append(report.optLong("duration_ms") / 60000L).append(" Min.\n")
                        append("Videos gelernt: ").append(report.optInt("videos_trained"))
                            .append(" · übersprungen: ").append(report.optInt("videos_skipped"))
                            .append(" · Fehler: ").append(report.optInt("failures")).append("\n")
                        append("Lernschritte vorher/nachher: ").append(report.optLong("training_steps_before"))
                            .append(" → ").append(report.optLong("training_steps_after"))
                            .append(" (+").append(report.optLong("training_steps_delta")).append(")\n")
                        append("Modellgröße vorher/nachher: ").append(report.optLong("model_bytes_before"))
                            .append(" → ").append(report.optLong("model_bytes_after")).append(" Bytes\n")
                        append("Modellhash geändert: ").append(if (report.optBoolean("model_hash_changed")) "ja" else "nein").append("\n")
                        append("Geänderte Parameter (letzter Clip): ").append(report.optInt("parameters_changed_last_clip"))
                            .append("/").append(report.optInt("parameter_count", 4160))
                            .append(" · L2-Änderung: ").append(report.optDouble("parameter_delta_l2_last_clip")).append("\n")
                        append("Validierung: ").append(report.optInt("validation_pairs")).append(" Paare · ")
                            .append(beforeLoss).append(" → ").append(afterLoss)
                            .append(" · Verbesserung: ").append(improvement).append("\n")
                        if (report.optString("last_failure").isNotBlank()) append("Letzter Fehler: ").append(report.optString("last_failure")).append("\n")
                        append("Erste Videogenerierung: ").append(report.optInt("generation_readiness_percent", 35)).append(" %\n")
                        append("────────────────────────\n")
                    }
                }
            }
            AlertDialog.Builder(this).setTitle("Autonomes Lernprotokoll · Core ${BuildConfig.CORE_VERSION}").setMessage(details)
                .setPositiveButton("Schließen", null)
                .setNeutralButton("Bericht kopieren") { _, _ ->
                    val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                    clipboard.setPrimaryClip(android.content.ClipData.newPlainText("Zypher AI autonomes Lernprotokoll", details))
                }.show()
        })
        onDeviceCard.addView(trainingStorage)

        trainingContent.addView(onDeviceCard)
        refreshOnDeviceStatus()
        val trainingState = trainingPrefs.getString("status", "idle") ?: "idle"
        if (trainingState == "starting" || trainingState == "running" || trainingState == "cancelling") {
            startTrainingStatusPolling()
        }

        val trainingPage = scrollPage(trainingContent)

        // Projects page is a native destination; persistence and output gallery will
        // be added with the generation-job and artifact-storage layers.
        val projectsContent = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(4), dp(8), dp(4), dp(20))
        }
        projectsContent.addView(title("Meine Projekte"))
        val projectsCard = card()
        projectsCard.addView(text("Noch keine Render-Ergebnisse", 18f, 0xFFF4F7FB.toInt()))
        projectsCard.addView(text("Hier erscheinen künftig deine fertigen Videos, Vorschaubilder und exportierten Dateien. Bereits vorgemerkte Studio-Aufträge werden hier lokal angezeigt.", 13f))
        val projectJobsSummary = text("Lade Aufträge …", 12f)
        projectJobsView = projectJobsSummary
        projectsCard.addView(projectJobsSummary)
        projectsContent.addView(projectsCard)
        val projectsPage = scrollPage(projectsContent)

        // Keep all existing diagnostics and profiling controls intact on their own page.
        val diagnosticsContent = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(4), dp(8), dp(4), dp(20))
        }
        diagnosticsContent.addView(title("Render Node"))
        diagnosticsContent.addView(text("Gerätestatus, technische Validierung und lokal übergebene Studio-Aufträge."))
        val trainingProbeStatus = text("ExecuTorch-On-Device-Training: noch nicht ausgeführt.", 12f)
        diagnosticsContent.addView(title("EXECUTORCH TRAINING RUNTIME · DIAGNOSE"))
        diagnosticsContent.addView(text("Dieser isolierte Test trainiert nur ein kleines Diagnosemodell. Er weist weder Video-Modelltraining noch GPU-/Vulkan-Backpropagation nach.", 12f))
        diagnosticsContent.addView(trainingProbeStatus)
        diagnosticsContent.addView(action("ON-DEVICE TRAINING PROBE AUSFÜHREN") {
            trainingProbeStatus.text = "Diagnosemodell wird lokal trainiert …"
            worker.execute {
                try {
                    val result = ZypherOnDeviceTrainingProbe.run(this)
                    runOnUiThread {
                        trainingProbeStatus.text = "PASS · " + result.steps + " SGD-Schritte · Loss " + result.lossBefore + " → " + result.lossAfter + " · geänderte Parameter-Tensoren " + result.changedParameters + "/" + result.parameterTensors + " · PTE SHA-256 " + result.modelSha256 + "\nNur Runtime-Diagnose, kein Video-Modelltraining und kein GPU-Nachweis."
                    }
                } catch (error: Throwable) {
                    runOnUiThread { trainingProbeStatus.text = "FEHLGESCHLAGEN · " + (error.message ?: error.javaClass.simpleName) }
                }
            }
        })
        val renderJobsSummary = text("Lade Studio-Aufträge …", 12f)
        renderJobsView = renderJobsSummary
        diagnosticsContent.addView(renderJobsSummary)
        diagnosticsContent.addView(title("FEHLGESCHLAGENE / ABBGEBROCHENE AUFTRÄGE"))
        renderJobActions = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        diagnosticsContent.addView(renderJobActions)
        diagnosticsContent.addView(action("AUFTRAGSSTATUS AKTUALISIEREN") { refreshJobViews() })
        diagnosticsContent.addView(action("GESPEICHERTE AUFTRÄGE EINREIHEN") {
            val count = RenderJobStore.enqueueAllSaved(this)
            refreshJobViews()
            Toast.makeText(this, "$count Auftrag/Aufträge eingereiht.", Toast.LENGTH_LONG).show()
        })
        diagnosticsContent.addView(action("WARTESCHLANGE VERARBEITEN") {
            try {
                val result = RenderJobStore.processQueue(this)
                refreshJobViews()
                Toast.makeText(this,
                    "Geprüft: ${result.optInt("examined")} · bereit: ${result.optInt("processed")} · fehlgeschlagen: ${result.optInt("failed")}",
                    Toast.LENGTH_LONG).show()
            } catch (error: Exception) {
                Toast.makeText(this, error.message ?: "Warteschlange konnte nicht verarbeitet werden.", Toast.LENGTH_LONG).show()
            }
        })
        diagnosticsContent.addView(action("OFFENE AUFTRÄGE ABBRECHEN") {
            val jobs = RenderJobStore.list(this)
            var cancelled = 0
            for (index in 0 until jobs.length()) {
                val job = jobs.optJSONObject(index) ?: continue
                if (RenderJobStore.cancel(this, job.optString("id"))) cancelled++
            }
            refreshJobViews()
            Toast.makeText(this, "$cancelled Auftrag/Aufträge abgebrochen.", Toast.LENGTH_LONG).show()
        })
        statusText = text("Gerät wird geprüft …")
        diagnosticsContent.addView(statusText)
        diagnosticsContent.addView(action("GERÄT & VULKAN PRÜFEN") { runHardwareCheck() })
        diagnosticsContent.addView(title("GPU-/Vulkan-Validierung"))
        diagnosticsContent.addView(text("Führt ein ExecuTorch-Modell aus, prüft Backend-Metadaten und ETDump-Delegate-/Vulkan-Dispatch-Ereignisse. Nur vollständige Laufzeitereignisse plus korrekte numerische Ergebnisse bestätigen den Delegate. Der Nachweis bezieht sich auf das separate Core-0.06-Diagnosemodell, nicht auf den trainierten Video-Checkpoint."))
        diagnosticsContent.addView(action("GPU-DELEGATE-NACHWEIS STARTEN") { requestNotificationPermissionThenRun() })
        diagnosticsContent.addView(action("5-MINUTEN-GPU-SOAK-TEST STARTEN") { requestNotificationPermissionThenRunSoak() })
        progressBar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            progress = 0
        }
        diagnosticsContent.addView(progressBar)
        progressText = text("Bereit · Noch kein Test aktiv.")
        diagnosticsContent.addView(progressText)
        stopButton = action("TEST ABBRECHEN") { requestStop() }.apply { isEnabled = false }
        diagnosticsContent.addView(stopButton)
        diagnosticsContent.addView(title("Testergebnis"))
        resultText = text("Noch kein Test ausgeführt.", 12f)
        diagnosticsContent.addView(resultText)
        diagnosticsContent.addView(action("ERGEBNIS KOPIEREN") {
            val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
            clipboard.setPrimaryClip(android.content.ClipData.newPlainText("Zypher Core 0.06", lastReport))
            Toast.makeText(this, "Ergebnis kopiert", Toast.LENGTH_SHORT).show()
        })
        profileShareButton = action("ETDUMP-PROFILING TEILEN") { shareProfilingArtifact() }.apply { isEnabled = false }
        diagnosticsContent.addView(profileShareButton)
        diagnosticsContent.addView(text("Tests können jederzeit hier oder über die Android-Benachrichtigung abgebrochen werden.", 12f))
        diagnosticsContent.addView(action("APP SCHLIESSEN") { closeApp() })
        val diagnosticsPage = scrollPage(diagnosticsContent)

        pages["Studio"] = studioPage
        pages["Training"] = trainingPage
        pages["Render"] = diagnosticsPage
        pages["Projekte"] = projectsPage
        val navLabels = listOf("Studio", "Training", "Render", "Projekte")
        fun showPage(name: String) {
            pages.forEach { (key, view) -> view.visibility = if (key == name) View.VISIBLE else View.GONE }
            navButtons.forEach { (key, button) ->
                button.setTextColor(if (key == name) 0xFFFFFFFF.toInt() else 0xFF9BAAC0.toInt())
                button.setBackgroundColor(if (key == name) 0xFF27364A.toInt() else 0xFF111925.toInt())
            }
        }
        navLabels.forEach { label ->
            val button = Button(this).apply {
                text = label
                isAllCaps = false
                textSize = 11f
                setPadding(dp(2), dp(7), dp(2), dp(7))
                setOnClickListener { showPage(label) }
            }
            navButtons[label] = button
            nav.addView(button, LinearLayout.LayoutParams(0, dp(46), 1f).apply {
                marginEnd = dp(4)
            })
        }
        root.addView(nav)
        pages.values.forEach { page ->
            pageHost.addView(page, FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            ))
        }
        root.addView(pageHost, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f
        ))
        setContentView(root)
        showPage("Studio")
        refreshJobViews()
    }

    private fun updateDeviceStatus() {
        worker.execute {
            val data = deviceStatus(this)
            runOnUiThread {
                statusText.text = "Gerät: ${data.optString("device")} · Android ${data.optInt("androidSdk")}\n" +
                    "Akku: ${data.optString("batteryTemperatureC", "n. v.")} °C · Thermalstatus: ${data.optInt("thermalStatus", -1)}\n" +
                    "Vulkan: ${if (data.optJSONObject("hardware")?.optBoolean("vulkanSupported") == true) "erkannt" else "nicht erkannt"}"
            }
        }
    }

    private fun runHardwareCheck() {
        if (testRunning) return
        setStatus("Geräte- und Vulkanprüfung läuft …", 5)
        worker.execute {
            val hardware = hardwareStatus(this)
            val compute = nativeComputeTest()
            val report = JSONObject().put("test", "zypher-device-vulkan-preflight")
                .put("hardware", hardware).put("nativeVulkanCompute", compute)
                .put("execuTorchGpuDelegateConfirmed", false)
                .put("note", "Native Vulkan-Compute bestätigt nur den separaten Compute-Shader-Test, nicht die Ausführung des Core-0.06-Modells über den ExecuTorch-Delegate.")
            lastReport = report.toString(2)
            runOnUiThread { setStatus("Geräteprüfung abgeschlossen.", 100); resultText.text = lastReport }
        }
    }

    private fun requestNotificationPermissionThenRunSoak() {
        if (testRunning) return
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            permissionRequestPending = true
            permissionRequestSoak = true
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), permissionCode)
            return
        }
        startCore006SoakTest()
    }

    private fun startCore006SoakTest() {
        if (testRunning) return
        val startIntent = Intent(this, BenchmarkKeepAliveService::class.java)
            .setAction("studio.zypher.rendernode.action.START_SOAK_TEST")
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) startForegroundService(startIntent)
            else startService(startIntent)
        } catch (error: Exception) {
            resultText.text = "Soak-Test nicht gestartet: " + error.message
            return
        }
        testRunning = true
        benchmarkStartedAt = SystemClock.elapsedRealtime()
        lastBenchmarkProgressAt = benchmarkStartedAt
        lastBenchmarkPhase = "GPU-Soak-Dienst wurde angefordert."
        mainHandler.removeCallbacks(benchmarkWatchdog)
        mainHandler.postDelayed(benchmarkWatchdog, 3000L)
        stopButton.isEnabled = true
        lastReport = "Core-0.06-GPU-Soak-Test läuft. Zielzeit: 5 Minuten."
        profileShareButton.isEnabled = false
        resultText.text = "GPU-SOAK-TEST GESTARTET\nDer Vulkan-Backend wird fünf Minuten lang wiederholt ausgeführt. Sicherheitsgrenzen und Abbruch bleiben aktiv."
    }

    private fun requestNotificationPermissionThenRun() {
        if (testRunning) return
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            permissionRequestPending = true
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), permissionCode)
            return
        }
        startCore006Comparison()
    }

    private fun startCore006Comparison() {
        if (testRunning) return
        val startIntent = Intent(this, BenchmarkKeepAliveService::class.java)
            .setAction("studio.zypher.rendernode.action.START_TEST")
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) startForegroundService(startIntent)
            else startService(startIntent)
        } catch (error: Exception) {
            resultText.text = "Test nicht gestartet: Benchmark-Dienst konnte nicht gestartet werden: " + error.message
            return
        }
        testRunning = true
        benchmarkStartedAt = SystemClock.elapsedRealtime()
        lastBenchmarkProgressAt = benchmarkStartedAt
        lastBenchmarkPhase = "Benchmark-Dienst wurde angefordert."
        mainHandler.removeCallbacks(benchmarkWatchdog)
        mainHandler.postDelayed(benchmarkWatchdog, 3_000L)
        stopButton.isEnabled = true
        lastReport = "Core-0.06-Test läuft. Noch kein Abschlussbericht vorhanden."
        profileShareButton.isEnabled = false
        resultText.text = "TEST GESTARTET\nDer isolierte Benchmark-Prozess wurde gestartet. Warte auf CPU-Modell, Vulkan-Modell und die fünf Testvektoren.\nEin endgültiges Ergebnis wird erst nach Abschluss angezeigt."
        setStatus("Core-0.06-Vergleich wird in isoliertem Prozess vorbereitet …", 1)
    }

    private fun setStatus(message: String, progress: Int) {
        progressText.text = message
        progressBar.progress = progress.coerceIn(0, 100)
    }

    private fun shareProfilingArtifact() {
        val file = profilingArtifactFile
        if (file == null || !file.isFile || file.length() == 0L) {
            Toast.makeText(this, "Noch kein ETDump-Profiling vorhanden.", Toast.LENGTH_SHORT).show()
            return
        }
        try {
            val uri = FileProvider.getUriForFile(this, packageName + ".fileprovider", file)
            val send = Intent(Intent.ACTION_SEND).apply {
                type = "application/octet-stream"
                putExtra(Intent.EXTRA_STREAM, uri)
                putExtra(Intent.EXTRA_TEXT, lastProfilingReport)
                clipData = android.content.ClipData.newUri(contentResolver, "Zypher Core 0.06 ETDump", uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(Intent.createChooser(send, "ETDump-Profiling teilen"))
        } catch (error: Exception) {
            Toast.makeText(this, "ETDump konnte nicht geteilt werden: " + error.message, Toast.LENGTH_LONG).show()
        }
    }

    private fun requestStop() {
        if (!testRunning) return
        startService(Intent(this, BenchmarkKeepAliveService::class.java)
            .setAction("studio.zypher.rendernode.action.STOP_TEST"))
        // The benchmark runs in :benchmark. The service kills only that process;
        // release the UI state immediately so the app remains responsive.
        testRunning = false
        stopButton.isEnabled = false
        setStatus("Benchmark-Prozess wird beendet. Die App bleibt geöffnet.", progressBar.progress)
        resultText.text = "Test manuell abgebrochen. Der isolierte native Benchmark-Prozess wurde zum Schutz vor einem blockierten Module.load()-Aufruf beendet."
    }

    private fun closeApp() {
        if (testRunning) {
            AlertDialog.Builder(this)
                .setTitle("Test abbrechen und App schließen?")
                .setMessage("Der laufende Test wird beendet. Der bisherige Zwischenstand bleibt als Abbruchbericht erhalten.")
                .setNegativeButton("Weiter testen", null)
                .setPositiveButton("Abbrechen & schließen") { _, _ ->
                    // Cooperative cancellation cannot interrupt a native Module.load().
                    // Explicitly send ACTION_STOP to the isolated :benchmark service so it
                    // terminates its own process before the Activity closes.
                    BenchmarkControl.stopRequested = true
                    try {
                        startService(Intent(this, BenchmarkKeepAliveService::class.java)
                            .setAction("studio.zypher.rendernode.action.STOP_TEST"))
                    } catch (error: Exception) {
                        Toast.makeText(this, "Benchmark-Stopp konnte nicht ausgelöst werden: " + error.message, Toast.LENGTH_LONG).show()
                    }
                    server?.stop()
                    testRunning = false
                    finishAndRemoveTask()
                }.show()
        } else {
            server?.stop()
            finishAndRemoveTask()
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == permissionCode && permissionRequestPending) {
            permissionRequestPending = false
            if (grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
                if (permissionRequestSoak) startCore006SoakTest() else startCore006Comparison()
            } else {
                resultText.text = "Benachrichtigungen wurden nicht freigegeben. Der Test wurde nicht gestartet, damit der gewünschte Fortschritt in der Statusleiste nicht fehlt."
            }
            permissionRequestSoak = false
        }
    }

    override fun onDestroy() {
        // The foreground service keeps the process alive while a user-started test is running.
        // Do not interrupt its worker when the Activity is removed from Recents.
        if (!testRunning) worker.shutdownNow()
        mainHandler.removeCallbacks(benchmarkWatchdog)
        try { unregisterReceiver(benchmarkReceiver) } catch (_: IllegalArgumentException) { }
        trainingPrefs.unregisterOnSharedPreferenceChangeListener(trainingPrefsListener)
        mainHandler.removeCallbacks(trainingStatusPoll)
        server?.stop()
        server = null
        super.onDestroy()
    }

    private fun startLocalServer() {
        try {
            server = RenderNodeServer(this).also { it.start(NanoHTTPD.SOCKET_READ_TIMEOUT, false) }
        } catch (error: Exception) {
            statusText.text = "Lokaler Render-Node-Dienst nicht verfügbar: ${error.message}"
        }
    }
}

private class RenderNodeServer(private val context: Context) : NanoHTTPD("127.0.0.1", 8765) {
    override fun serve(session: IHTTPSession): Response {
        val origin = session.headers["origin"]
        val allowedOrigin = "https://mervaagaogluuu-crypto.github.io"
        if (origin != null && origin != allowedOrigin) return newFixedLengthResponse(Response.Status.FORBIDDEN, "application/json", """{"error":"Origin not allowed"}""")
        val headers = mapOf("Access-Control-Allow-Origin" to (origin ?: allowedOrigin),
            "Access-Control-Allow-Methods" to "GET, OPTIONS", "Access-Control-Allow-Headers" to "content-type",
            "Cache-Control" to "no-store", "Vary" to "Origin")
        if (session.method == Method.OPTIONS) return newFixedLengthResponse(Response.Status.OK, "text/plain", "").apply { headers.forEach { (k,v) -> addHeader(k,v) } }
        if (session.method != Method.GET || session.uri !in listOf("/health", "/status", "/hardware", "/vulkan-compute-test", "/jobs"))
            return newFixedLengthResponse(Response.Status.NOT_FOUND, "application/json", """{"error":"Not found"}""")
        val payload = when(session.uri) {
            "/health" -> JSONObject().put("service", "zypher-render-node").put("status", "online").put("version", "1.5.0")
            "/status" -> deviceStatus(context)
            "/hardware" -> hardwareStatus(context)
            "/vulkan-compute-test" -> nativeComputeTest()
            else -> JSONObject().put("jobs", RenderJobStore.list(context)).put("count", RenderJobStore.count(context))
                .put("note", "Local job handoff only. Jobs remain awaiting_generator until a secure generator pipeline is connected.")
        }
        return newFixedLengthResponse(Response.Status.OK, "application/json", payload.toString()).apply { headers.forEach { (k,v) -> addHeader(k,v) } }
    }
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

private class BenchmarkSafetyStop(message: String) : RuntimeException(message)
private class BenchmarkCancelledException : RuntimeException("Test wurde manuell abgebrochen.")

internal fun runCore006VulkanComparisonTest(
    context: Context,
    onProgress: (String, Int) -> Unit,
    shouldStop: () -> Boolean
): JSONObject {
    val started = SystemClock.elapsedRealtime()
    val cpuModelName = "zypher_core_mlp_v006.pte"
    val gpuModelName = "zypher_core_mlp_v006_vulkan.pte"
    val metadataName = "zypher_core_mlp_v006.json"
    fun checkStop() { if (shouldStop()) throw BenchmarkCancelledException() }
    fun checkSafety() {
        checkStop()
        batterySafetyStopReason(context)?.let { throw BenchmarkSafetyStop(it) }
    }
    fun assetFile(name: String): File {
        val file = File(context.cacheDir, name)
        if (!file.exists() || file.length() == 0L) {
            context.assets.open(name).use { input -> file.outputStream().use { output -> input.copyTo(output) } }
        }
        require(file.length() > 0L) { "Modell-Datei $name ist leer." }
        return file
    }
    return try {
        onProgress("Prüfe Gerätesicherheit …", 2)
        checkSafety()
        onProgress("Lese Core-0.06-Testvektoren …", 6)
        val metadata = context.assets.open(metadataName).bufferedReader().use { JSONObject(it.readText()) }
        val vectors = metadata.getJSONArray("testVectors")
        require(vectors.length() == 5) { "Core 0.06 benötigt exakt fünf gemeinsame Testvektoren." }
        checkSafety()
        onProgress("Kopiere CPU-Modell aus App-Assets …", 11)
        val cpuFile = assetFile(cpuModelName)
        require(cpuFile.length() > 0L) { "CPU-Modell ist nach dem Kopieren leer." }
        onProgress("CPU-Modell bereit · ${cpuFile.length()} Bytes · ExecuTorch Module.load startet", 12)
        val cpuLoadStart = SystemClock.elapsedRealtimeNanos()
        val cpuModule = Module.load(cpuFile.absolutePath)
        val cpuLoadMs = (SystemClock.elapsedRealtimeNanos() - cpuLoadStart) / 1_000_000.0
        onProgress("CPU-Modell erfolgreich geladen · ${"%.1f".format(java.util.Locale.US, cpuLoadMs)} ms", 15)
        checkSafety()
        onProgress("Lade Vulkan-partitioniertes Modell …", 18)
        val gpuFile = assetFile(gpuModelName)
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
            repeat(measured) { run ->
                checkSafety()
                var t = SystemClock.elapsedRealtimeNanos()
                cpuOutput = cpuModule.forward(EValue.from(tensor))[0].toTensor().dataAsFloatArray
                cpuTimes.add((SystemClock.elapsedRealtimeNanos() - t) / 1_000_000.0)
                t = SystemClock.elapsedRealtimeNanos()
                gpuOutput = gpuModule.forward(EValue.from(tensor))[0].toTensor().dataAsFloatArray
                gpuTimes.add((SystemClock.elapsedRealtimeNanos() - t) / 1_000_000.0)
                val pct = 20 + (((index * measured + run + 1).toDouble() / (vectors.length() * measured)) * 68.0).toInt()
                onProgress("Vergleiche Testvektor ${index + 1}/${vectors.length()} · Durchlauf ${run + 1}/$measured", pct)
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
                .put("vulkanNumericallyCorrect", gpuError <= 0.0001)
                .put("cpuVsVulkanCorrect", crossError <= 0.0001)
                .put("maxVulkanAbsoluteError", if (gpuError.isFinite()) gpuError else JSONObject.NULL)
                .put("maxCpuVulkanDifference", if (crossError.isFinite()) crossError else JSONObject.NULL)
                .put("measuredRunsPerBackend", measured))
        }
        checkSafety()
        onProgress("Erstelle Ergebnisbericht …", 92)
        fun median(values: List<Double>): Double {
            val sorted = values.sorted()
            return if (sorted.isEmpty()) 0.0 else if (sorted.size % 2 == 0) (sorted[sorted.size/2-1] + sorted[sorted.size/2]) / 2.0 else sorted[sorted.size/2]
        }
        val allCorrect = passed == vectors.length()
        onProgress("Erfasse ExecuTorch-Backend und ETDump …", 94)
        val backendNames = try { gpuModule.getMethodMetadata("forward").backends.toList() } catch (_: Throwable) { emptyList() }
        val runtimeLogs = try { gpuModule.readLogBuffer()?.toList() ?: emptyList() } catch (_: Throwable) { emptyList() }
        val vulkanBackendDeclared = backendNames.any { it.contains("vulkan", ignoreCase = true) }
        val profileDirectory = File(context.cacheDir, "profiling").apply { mkdirs() }
        profileDirectory.listFiles()?.filter { it.name.startsWith("core006-vulkan-") }?.forEach { it.delete() }
        val etdumpFile = File(profileDirectory, "core006-vulkan-" + System.currentTimeMillis() + ".etdump")
        val etdumpWritten = try { gpuModule.etdump(etdumpFile.absolutePath) } catch (_: Throwable) { false }
        val etdumpAvailable = etdumpWritten && etdumpFile.isFile && etdumpFile.length() > 0L
        val expectedDelegateInvocations = vectors.length() * (warmups + measured)
        val etdumpAnalysis = if (etdumpAvailable) {
            runCatching { analyzeVulkanEtdump(etdumpFile, expectedDelegateInvocations) }
                .getOrElse { JSONObject().put("status", "analysis_failed").put("error", it.message ?: it.javaClass.simpleName).put("gpuDelegateExecutionConfirmed", false) }
        } else {
            JSONObject().put("status", "etdump_unavailable").put("gpuDelegateExecutionConfirmed", false)
        }
        val gpuDelegateConfirmed = etdumpAnalysis.optBoolean("gpuDelegateExecutionConfirmed", false)
        cpuModule.close()
        gpuModule.close()
        onProgress("Test abgeschlossen.", 100)
        return JSONObject()
            .put("test", "zypher-core-006-cpu-vulkan-model-inference")
            .put("appVersion", BuildConfig.VERSION_NAME).put("coreVersion", "0.06")
            .put("modelArchitecture", metadata.optString("architecture"))
            .put("parameterCount", metadata.optInt("parameterCount"))
            .put("trained", metadata.optBoolean("trained"))
            .put("vulkanExportBackend", "ExecuTorch VulkanPartitioner")
            .put("vulkanPartitionPresentInExport", vulkanBackendDeclared)
            .put("vulkanBackendDeclaredByRuntimeMetadata", vulkanBackendDeclared)
            .put("cpuModelLoaded", true).put("vulkanModelLoaded", true)
            .put("cpuInferencePassed", cpuTimes.size == vectors.length() * measured)
            .put("vulkanInferencePassed", gpuTimes.size == vectors.length() * measured)
            .put("numericalComparisonsValid", allCorrect)
            .put("gpuDelegateExecutionConfirmed", gpuDelegateConfirmed)
            .put("gpuConfirmationStatus", etdumpAnalysis.optString("status", "not_independently_verified"))
            .put("etdumpAnalysis", etdumpAnalysis)
            .put("backendDispatchTraceAvailable", etdumpAvailable)
            .put("execuTorchForwardBackends", JSONArray(backendNames))
            .put("execuTorchRuntimeLogEntries", JSONArray(runtimeLogs))
            .put("etdumpGenerated", etdumpAvailable)
            .put("etdumpBytes", if (etdumpAvailable) etdumpFile.length() else 0L)
            .put("etdumpPath", if (etdumpAvailable) etdumpFile.absolutePath else JSONObject.NULL)
            .put("gpuConfirmationBasis", if (gpuDelegateConfirmed) "ETDump enthält passend zu allen erwarteten Inferenzaufrufen DELEGATE_CALL-, ETVK_COMPUTE_GRAPH_EXECUTE-, ETVK_EXECUTE-, COPY_INPUTS-/COPY_OUTPUTS-Ereignisse sowie Kernel-Dispatch-Datensätze." else "ETDump wurde automatisch geprüft; die erwartete Folge aus Delegate-, Vulkan-Ausführungs- und Kernel-Dispatch-Ereignissen war nicht vollständig nachweisbar.")
            .put("testVectorsPassed", passed).put("testVectorsTotal", vectors.length())
            .put("warmupRunsPerVector", warmups).put("measuredRunsPerVectorAndBackend", measured)
            .put("cpuModelLoadTimeMs", cpuLoadMs).put("vulkanModelLoadTimeMs", gpuLoadMs)
            .put("cpuMedianInferenceTimeMs", median(cpuTimes)).put("vulkanMedianInferenceTimeMs", median(gpuTimes))
            .put("cpuAverageInferenceTimeMs", cpuTimes.average()).put("vulkanAverageInferenceTimeMs", gpuTimes.average())
            .put("vulkanSpeedupVsCpu", if (median(gpuTimes) > 0.0) median(cpuTimes) / median(gpuTimes) else JSONObject.NULL)
            .put("maxVulkanAbsoluteError", maxGpuError).put("maxCpuVulkanDifference", maxCpuGpuDifference)
            .put("durationMs", SystemClock.elapsedRealtime() - started)
            .put("vectors", vectorResults)
            .put("status", when { !allCorrect -> "completed_with_numerical_errors"; gpuDelegateConfirmed -> "completed_numerically_valid_gpu_confirmed"; else -> "completed_numerically_valid_gpu_unverified" })
            .put("note", if (gpuDelegateConfirmed) "GPU-Delegate-Ausführung wurde anhand der ETDump-Delegate-, Vulkan-Compute-Graph-, Backend-Execute- und Kernel-Dispatch-Ereignisse automatisch bestätigt." else "ETDump-Datei wurde automatisch geprüft. Bei unvollständigen Ereignissen bleibt die GPU-Delegate-Ausführung unbestätigt.")
    } catch (stop: BenchmarkSafetyStop) {
        JSONObject().put("test", "zypher-core-006-cpu-vulkan-model-inference")
            .put("status", "stopped_by_safety_guard").put("gpuDelegateExecutionConfirmed", false)
            .put("safetyStopReason", stop.message)
    } catch (cancelled: BenchmarkCancelledException) {
        JSONObject().put("test", "zypher-core-006-cpu-vulkan-model-inference")
            .put("status", "cancelled_by_user").put("gpuDelegateExecutionConfirmed", false)
            .put("note", cancelled.message)
    } catch (error: Throwable) {
        JSONObject().put("test", "zypher-core-006-cpu-vulkan-model-inference")
            .put("status", "failed").put("cpuInferencePassed", false).put("vulkanInferencePassed", false)
            .put("gpuDelegateExecutionConfirmed", false).put("errorType", error.javaClass.simpleName)
            .put("error", error.message ?: "Unknown Core 0.06 Vulkan inference error")
    }
}


internal fun runCore006VulkanSoakTest(
    context: Context,
    onProgress: (String, Int) -> Unit,
    shouldStop: () -> Boolean
): JSONObject {
    val targetMs = 300000L
    val targetInferenceIntervalMs = 16L // ~60 inferences/s: sustained device-relevant load, not an unbounded microbenchmark
    var module: Module? = null
    var proofModule: Module? = null
    var iterations = 0
    var passed = 0
    var failed = 0
    var maxError = 0.0
    var totalMs = 0.0
    var minMs = Double.POSITIVE_INFINITY
    var maxMs = 0.0
    val samples = ArrayList<Double>()
    fun safetyCheck() {
        if (shouldStop()) throw BenchmarkCancelledException()
        val power = context.getSystemService(Context.POWER_SERVICE) as PowerManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && power.currentThermalStatus >= PowerManager.THERMAL_STATUS_SEVERE)
            throw BenchmarkSafetyStop("Thermalstatus SEVERE oder höher. Test zum Geräteschutz beendet.")
        val batteryIntent = context.registerReceiver(null, android.content.IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val temp = batteryIntent?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, -1) ?: -1
        if (temp >= 450) throw BenchmarkSafetyStop("Akku-Temperatur mindestens 45,0 °C.")
        val manager = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val memory = ActivityManager.MemoryInfo().also { manager.getMemoryInfo(it) }
        if (memory.lowMemory || memory.availMem < 250L * 1024L * 1024L)
            throw BenchmarkSafetyStop("Arbeitsspeicher kritisch: weniger als 250 MiB verfügbar.")
        val battery = context.getSystemService(Context.BATTERY_SERVICE) as BatteryManager
        val level = battery.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
        val state = batteryIntent?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        val charging = state == BatteryManager.BATTERY_STATUS_CHARGING || state == BatteryManager.BATTERY_STATUS_FULL
        if (level in 0..9 && !charging) throw BenchmarkSafetyStop("Akkustand unter 10 %.")
    }
    fun modelFile(): File {
        val file = File(context.cacheDir, "zypher_core_mlp_v006_vulkan.pte")
        if (!file.exists() || file.length() == 0L) {
            context.assets.open("zypher_core_mlp_v006_vulkan.pte").use { input ->
                file.outputStream().use { output -> input.copyTo(output) }
            }
        }
        require(file.length() > 0L) { "Vulkan-Modell ist leer." }
        return file
    }
    fun median(values: List<Double>): Double {
        val sorted = values.sorted()
        if (sorted.isEmpty()) return 0.0
        return if (sorted.size % 2 == 0) (sorted[sorted.size / 2 - 1] + sorted[sorted.size / 2]) / 2.0 else sorted[sorted.size / 2]
    }
    return try {
        onProgress("GPU-Soak: Sicherheitsprüfung und Modellvorbereitung", 2)
        safetyCheck()
        val metadata = context.assets.open("zypher_core_mlp_v006.json").bufferedReader().use { JSONObject(it.readText()) }
        val vectors = metadata.getJSONArray("testVectors")
        require(vectors.length() == 5) { "Fünf Referenzvektoren fehlen." }
        val inputs = (0 until vectors.length()).map { index ->
            val vector = vectors.getJSONObject(index)
            val input = vector.getJSONArray("input")
            val expected = vector.getJSONArray("expectedOutput")
            Pair(Tensor.fromBlob(FloatArray(input.length()) { input.getDouble(it).toFloat() }, longArrayOf(1, 8)),
                FloatArray(expected.length()) { expected.getDouble(it).toFloat() })
        }
        val file = modelFile()
        onProgress("GPU-Soak: bestätige Vulkan-Delegate", 8)
        proofModule = Module.load(file.absolutePath)
        val proofBackends = try { proofModule!!.getMethodMetadata("forward").backends.toList() } catch (_: Throwable) { emptyList() }
        require(proofBackends.any { it.contains("vulkan", ignoreCase = true) }) { "VulkanBackend nicht im Method-Metadatum vorhanden." }
        inputs.forEach { pair -> repeat(3) { safetyCheck(); proofModule!!.forward(EValue.from(pair.first)) } }
        val profileDir = File(context.cacheDir, "profiling").apply { mkdirs() }
        val dump = File(profileDir, "core006-soak-proof-" + System.currentTimeMillis() + ".etdump")
        val dumpWritten = runCatching { proofModule!!.etdump(dump.absolutePath) }.getOrDefault(false)
        val dumpAnalysis = if (dumpWritten && dump.isFile && dump.length() > 0L) {
            runCatching { analyzeVulkanEtdump(dump, 15) }
                .getOrElse { JSONObject().put("status", "analysis_failed").put("error", it.message ?: "ETDump analysis failed").put("gpuDelegateExecutionConfirmed", false) }
        } else JSONObject().put("status", "etdump_unavailable").put("gpuDelegateExecutionConfirmed", false)
        val gpuConfirmed = dumpAnalysis.optBoolean("gpuDelegateExecutionConfirmed", false)
        proofModule!!.close()
        proofModule = null

        onProgress("GPU-Soak läuft: fünf Minuten Vulkan-Inferenz", 12)
        module = Module.load(file.absolutePath)
        val backends = try { module!!.getMethodMetadata("forward").backends.toList() } catch (_: Throwable) { emptyList() }
        require(backends.any { it.contains("vulkan", ignoreCase = true) }) { "VulkanBackend fehlt im Soak-Modul." }
        // Start the full five-minute window only after model loading and delegate proof have completed.
        val soakStarted = SystemClock.elapsedRealtime()
        var vectorIndex = 0
        var lastSafety = 0L
        var lastProgress = soakStarted
        while (SystemClock.elapsedRealtime() - soakStarted < targetMs) {
            val now = SystemClock.elapsedRealtime()
            if (now - lastSafety >= 1000L) { safetyCheck(); lastSafety = now }
            val pair = inputs[vectorIndex]
            val begin = SystemClock.elapsedRealtimeNanos()
            val output = module!!.forward(EValue.from(pair.first))[0].toTensor().dataAsFloatArray
            val elapsed = (SystemClock.elapsedRealtimeNanos() - begin) / 1000000.0
            // Keep telemetry memory bounded during long runs; first 10k samples are enough for latency distribution.
            if (samples.size < 10000) samples.add(elapsed)
            totalMs += elapsed
            minMs = minOf(minMs, elapsed)
            maxMs = maxOf(maxMs, elapsed)
            val error = if (output.size == pair.second.size) output.indices.maxOf { kotlin.math.abs(output[it] - pair.second[it]).toDouble() } else Double.POSITIVE_INFINITY
            if (error.isFinite()) maxError = maxOf(maxError, error)
            if (error <= 0.0001) passed++ else failed++
            iterations++
            vectorIndex = (vectorIndex + 1) % inputs.size

            // Pace the test to a realistic sustained inference cadence and avoid hammering the JNI/Vulkan
            // worker pool at the device's maximum microbenchmark rate for several minutes.
            val remainingMs = targetInferenceIntervalMs - elapsed.toLong()
            if (remainingMs > 0L) SystemClock.sleep(remainingMs)

            val progressNow = SystemClock.elapsedRealtime()
            if (progressNow - lastProgress >= 5000L) {
                val elapsedTotal = progressNow - soakStarted
                val pct = (12 + elapsedTotal.toDouble() / targetMs * 82.0).toInt().coerceIn(12, 94)
                onProgress("GPU-Soak: " + iterations + " Inferenzen · " + (elapsedTotal / 1000) + " Sekunden", pct)
                lastProgress = progressNow
            }
        }
        safetyCheck()
        module!!.close()
        module = null
        val duration = SystemClock.elapsedRealtime() - soakStarted
        val manager = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val memory = ActivityManager.MemoryInfo().also { manager.getMemoryInfo(it) }
        val batteryIntent = context.registerReceiver(null, android.content.IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val batteryTemp = batteryIntent?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, -1) ?: -1
        val power = context.getSystemService(Context.POWER_SERVICE) as PowerManager
        val thermal = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) power.currentThermalStatus else -1
        val success = duration >= targetMs && iterations > 0 && failed == 0
        onProgress("GPU-Soak abgeschlossen · Bericht wird erstellt", 98)
        JSONObject()
            .put("test", "zypher-core-006-vulkan-soak")
            .put("appVersion", BuildConfig.VERSION_NAME)
            .put("coreVersion", "0.06")
            .put("targetDurationMs", targetMs)
            .put("actualDurationMs", duration)
            .put("durationTargetReached", duration >= targetMs)
            .put("iterations", iterations)
            .put("inferencesPassed", passed)
            .put("inferencesFailed", failed)
            .put("maxAbsoluteError", maxError)
            .put("medianInferenceTimeMs", median(samples))
            .put("averageInferenceTimeMs", if (iterations > 0) totalMs / iterations else 0.0)
            .put("latencySamplesRecorded", samples.size)
            .put("targetInferenceRateHz", 1000.0 / targetInferenceIntervalMs)
            .put("minInferenceTimeMs", if (minMs.isFinite()) minMs else JSONObject.NULL)
            .put("maxInferenceTimeMs", maxMs)
            .put("inferencesPerSecond", if (duration > 0) iterations * 1000.0 / duration else 0.0)
            .put("execuTorchForwardBackends", JSONArray(backends))
            .put("vulkanBackendDeclared", true)
            .put("gpuDelegateExecutionConfirmed", gpuConfirmed)
            .put("gpuConfirmationStatus", dumpAnalysis.optString("status", "not_verified"))
            .put("etdumpAnalysis", dumpAnalysis)
            .put("etdumpBytes", if (dump.isFile) dump.length() else 0L)
            .put("availableRamBytesAfterTest", memory.availMem)
            .put("lowMemoryAfterTest", memory.lowMemory)
            .put("batteryTemperatureC", if (batteryTemp >= 0) batteryTemp / 10.0 else JSONObject.NULL)
            .put("thermalStatusAfterTest", thermal)
            .put("status", if (success && gpuConfirmed) "soak_passed_gpu_confirmed" else if (success) "soak_passed_gpu_unverified" else if (failed > 0) "soak_failed_numerical_errors" else "soak_incomplete")
            .put("note", "Der ETDump-Nachweis stammt aus einer separaten begrenzten Vulkan-Proof-Phase direkt vor dem Soak-Lauf. Die Dauerlast-Inferenzen selbst liefen über den VulkanBackend. Der Soak ist auf etwa 60 Inferenzaufrufe pro Sekunde begrenzt, um einen realistischen Dauerbetrieb statt maximaler ungedrosselter Microbenchmark-Last zu prüfen.")
    } catch (stop: BenchmarkSafetyStop) {
        JSONObject().put("test", "zypher-core-006-vulkan-soak").put("appVersion", BuildConfig.VERSION_NAME)
            .put("status", "stopped_by_safety_guard").put("safetyStopReason", stop.message)
            .put("iterations", iterations).put("inferencesPassed", passed).put("inferencesFailed", failed)
            .put("gpuDelegateExecutionConfirmed", false)
    } catch (cancelled: BenchmarkCancelledException) {
        JSONObject().put("test", "zypher-core-006-vulkan-soak").put("appVersion", BuildConfig.VERSION_NAME)
            .put("status", "cancelled_by_user").put("iterations", iterations)
            .put("inferencesPassed", passed).put("inferencesFailed", failed)
            .put("gpuDelegateExecutionConfirmed", false)
    } catch (error: Throwable) {
        JSONObject().put("test", "zypher-core-006-vulkan-soak").put("appVersion", BuildConfig.VERSION_NAME)
            .put("status", "failed").put("errorType", error.javaClass.simpleName)
            .put("error", error.message ?: "Unknown Vulkan soak error")
            .put("iterations", iterations).put("inferencesPassed", passed).put("inferencesFailed", failed)
            .put("gpuDelegateExecutionConfirmed", false)
    } finally {
        runCatching { proofModule?.close() }
        runCatching { module?.close() }
    }
}
