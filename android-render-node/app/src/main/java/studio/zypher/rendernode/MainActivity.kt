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
    private val trainingPrefs by lazy { getSharedPreferences("zypher_ondevice_training", MODE_PRIVATE) }
    private var trainingStatusView: TextView? = null
    private var trainingElapsedView: TextView? = null
    private var trainingProgressView: ProgressBar? = null
    private var trainingDetailView: TextView? = null
    private var trainingStorageView: TextView? = null
    private var trainingStopButtonView: Button? = null
    private data class WorkerDashboardViews(
        val status: TextView,
        val elapsed: TextView,
        val progress: ProgressBar,
        val details: TextView
    )
    private val workerDashboardViews = mutableMapOf<String, WorkerDashboardViews>()
    private var nightRunStatusView: TextView? = null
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
        UnifiedAutonomousTrainingCoordinator.reconcileOrphanedRun(this)
        val unified = getSharedPreferences(UnifiedAutonomousTrainingCoordinator.PREFS, MODE_PRIVATE)
        val unifiedRunId = unified.getString("run_id", "").orEmpty()
        val unifiedState = unified.getString("status", "idle") ?: "idle"
        val nightPrefs = getSharedPreferences("zypher_night_run", MODE_PRIVATE)
        nightRunStatusView?.text = when (nightPrefs.getString("status", "scheduled")) {
            "running" -> "Nachtlauf: aktiv"
            "completed" -> "Letzter Nachtlauf: abgeschlossen"
            "partial_or_interrupted" -> "Letzter Nachtlauf: teilweise abgeschlossen"
            else -> "Nachtlauf: täglich geplant · 00:00–06:00 Uhr"
        }
        val imagePrefs = getSharedPreferences("zypher_autonomous_image_training", MODE_PRIVATE)
        val researchPrefs = getSharedPreferences("zypher_research_runs", MODE_PRIVATE)
        refreshWorkerDashboards(trainingPrefs, imagePrefs, researchPrefs)
        val isUnifiedRun = unifiedRunId.isNotBlank()
        val state = if (isUnifiedRun) unifiedState else trainingPrefs.getString("status", "idle") ?: "idle"
        val titleText = if (isUnifiedRun) {
            if (unified.getString("mode", "") == "night") "Aktives Lernen über Nacht" else "Autonomes Lernen · manuell"
        } else trainingPrefs.getString("title", "Noch kein Lernlauf gestartet") ?: "Noch kein Lernlauf gestartet"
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
            "stopped" -> "Gestoppt"
            "interrupted_partial" -> "Vorheriger Lauf unterbrochen · neuer Start möglich"
            else -> state
        }
        trainingStatusView?.text = "$titleText · $stateLabel"
        val activeWorkerStates = setOf("starting", "running", "cancelling", "stopping")
        val hasActiveWorker = trainingPrefs.getString("status", "idle") in activeWorkerStates ||
            researchPrefs.getString("status", "idle") in activeWorkerStates ||
            imagePrefs.getString("status", "idle") in activeWorkerStates
        val stopVisible = state in activeWorkerStates || unifiedState in activeWorkerStates || hasActiveWorker
        trainingStopButtonView?.visibility = if (stopVisible) View.VISIBLE else View.GONE
        val startedAt = if (isUnifiedRun) unified.getLong("started_at_elapsed_ms", 0L) else trainingPrefs.getLong("run_started_elapsed_ms", 0L)
        val finishedAt = if (isUnifiedRun) unified.getLong("finished_at_elapsed_ms", 0L) else trainingPrefs.getLong("run_finished_elapsed_ms", 0L)
        val isActive = state == "starting" || state == "running" || state == "cancelling" || state == "stopping"
        val stopped = unifiedState in setOf("stopped", "interrupted_partial") || state in setOf("stopped", "interrupted_partial")
        val elapsedMs = when {
            stopped -> 0L
            startedAt <= 0L -> null
            isActive -> (SystemClock.elapsedRealtime() - startedAt).takeIf { it >= 0L }
            finishedAt >= startedAt -> finishedAt - startedAt
            else -> null
        }
        trainingElapsedView?.text = when {
            stopped -> "Laufzeit: 00:00:00 · gestoppt"
            elapsedMs != null -> "Laufzeit: ${formatElapsedTime(elapsedMs)}" + if (isActive) " · läuft" else " · beendet"
            state == "starting" -> "Laufzeit: wird gestartet …"
            else -> "Laufzeit: --:--:--"
        }
        if (isUnifiedRun) {
            val runVideo = unified.getBoolean("selected_video", true)
            val runResearch = unified.getBoolean("selected_research", true)
            val runImages = unified.getBoolean("selected_images", true)
            val videoProgress = trainingPrefs.getInt("progress", 0).coerceIn(0, 100)
            val imageProgress = imagePrefs.getInt("progress", 0).coerceIn(0, 100)
            val researchProgress = researchPrefs.getInt("progress", 0).coerceIn(0, 100)
            val selectedProgress = listOfNotNull(
                videoProgress.takeIf { runVideo },
                researchProgress.takeIf { runResearch },
                imageProgress.takeIf { runImages }
            )
            val measuredProgress = selectedProgress.average().toInt().coerceIn(0, 100)
            trainingProgressView?.progress = if (unifiedState in setOf("stopped", "interrupted_partial")) 0 else measuredProgress
            val videoUsedMb = unified.getLong("downloaded_media_bytes_video", 0L) / (1024L * 1024L)
            val phase = unified.getString("phase", "Arbeitsprozesse werden koordiniert").orEmpty()
            val workerProgress = listOfNotNull(
                "Video $videoProgress %".takeIf { runVideo },
                "KI-Forschung $researchProgress %".takeIf { runResearch },
                "Bild $imageProgress %".takeIf { runImages }
            ).joinToString(" · ")
            val videoSources = trainingPrefs.getInt("autonomous_videos_trained", 0)
            val videoSkipped = trainingPrefs.getInt("autonomous_videos_skipped", 0)
            val imageSources = imagePrefs.getInt("images_processed", 0)
            val imageSkipped = imagePrefs.getInt("images_skipped", 0)
            val researchSources = researchPrefs.getInt("sources_found", 0)
            val lastSource = trainingPrefs.getString("last_source_title", "").orEmpty().ifBlank {
                imagePrefs.getString("last_source_title", "").orEmpty()
            }
            val sourceSummary = "Quellen: Video $videoSources (+$videoSkipped übersprungen) · Bilder $imageSources (+$imageSkipped übersprungen) · Forschung $researchSources"
            val sourceLine = if (lastSource.isNotBlank()) " · Letzte Quelle: $lastSource" else ""
            trainingDetailView?.text = if (unifiedState == "stopped") {
                "Gestoppt · Checkpoints und gelernte Gewichte bleiben erhalten.\n$sourceSummary$sourceLine"
            } else "$phase · $workerProgress\n$sourceSummary$sourceLine"
            val imageUsedMb = unified.getLong("downloaded_media_bytes_image", 0L) / (1024L * 1024L)
            val videoLimitMb = unified.getLong("max_media_bytes_video", 0L) / (1024L * 1024L)
            val imageLimitMb = unified.getLong("max_media_bytes_image", 0L) / (1024L * 1024L)
            val cleanedBytes = trainingPrefs.getLong("last_cleanup_bytes", 0L) + imagePrefs.getLong("last_cleanup_bytes", 0L)
            val cleanedFiles = trainingPrefs.getInt("last_cleanup_files", 0) + imagePrefs.getInt("last_cleanup_files", 0)
            val videoCleanup = trainingPrefs.getString("last_cleanup_status", "offen")
            val imageCleanup = imagePrefs.getString("last_cleanup_status", "offen")
            val videoRemaining = trainingPrefs.getInt("last_cleanup_remaining_files", -1).takeIf { it >= 0 }?.toString() ?: "nicht ermittelt"
            val imageRemaining = imagePrefs.getInt("last_cleanup_remaining_files", -1).takeIf { it >= 0 }?.toString() ?: "nicht ermittelt"
            val videoCleanupError = trainingPrefs.getString("last_cleanup_error", "").orEmpty()
            val imageCleanupError = imagePrefs.getString("last_cleanup_error", "").orEmpty()
            trainingStorageView?.text = "Downloads gesamt: Video $videoUsedMb MB · Bilder $imageUsedMb MB\nBereinigung: $cleanedFiles gelöscht · ${cleanedBytes / (1024L * 1024L)} MB freigegeben\nVerbleibend: Video $videoRemaining · Bild $imageRemaining Dateien\nStatus: Video $videoCleanup / Bild $imageCleanup\nFehler: ${(videoCleanupError + " " + imageCleanupError).trim().ifBlank { "keine" }}"
            val allStates = listOf(trainingPrefs.getString("status", "idle"), imagePrefs.getString("status", "idle"), researchPrefs.getString("status", "idle"))
            val activeStates = setOf("starting", "running", "cancelling", "stopping")
            val cleanupReady = (!runVideo || trainingPrefs.getString("last_cleanup_status", "") == "completed") &&
                (!runImages || imagePrefs.getString("last_cleanup_status", "") == "completed")
            if (allStates.none { it in activeStates } && unified.getString("finalized_run_id", "") != unifiedRunId &&
                (!unified.getBoolean("stop_requested", false) || cleanupReady)) {
                val successful = (!runVideo || trainingPrefs.getString("status", "") in setOf("completed", "completed_without_training")) &&
                    (!runImages || (imagePrefs.getString("status", "") in setOf("completed", "completed_without_learning") && imagePrefs.getInt("images_processed", 0) > 0)) &&
                    (!runResearch || researchPrefs.getString("status", "") == "completed")
                val wasStopped = unified.getBoolean("stop_requested", false)
                if (wasStopped) {
                    if (runVideo) trainingPrefs.edit().putString("status", "stopped").putInt("progress", 0).apply()
                    if (runImages) imagePrefs.edit().putString("status", "stopped").putInt("progress", 0).apply()
                    if (runResearch) researchPrefs.edit().putString("status", "stopped").putInt("progress", 0).apply()
                }
                unified.edit().putString("status", if (wasStopped) "stopped" else if (successful) "completed" else "partial")
                    .putLong("finished_at_elapsed_ms", SystemClock.elapsedRealtime())
                    .putLong("finished_at_epoch_ms", System.currentTimeMillis())
                    .putString("phase", if (wasStopped) "Gesamttraining gestoppt · Checkpoints erhalten" else "Gesamttraining abgeschlossen")
                    .putString("finalized_run_id", unifiedRunId).apply()
                runCatching { UnifiedAutonomousTrainingCoordinator.writeCompactReport(this, unifiedRunId, false) }
            }
        } else {
            trainingProgressView?.progress = trainingPrefs.getInt("progress", 0)
            trainingDetailView?.text = trainingPrefs.getString("message", "") ?: ""
            trainingStorageView?.text = temporaryTrainingStorageSummary()
        }
    }

    private fun refreshWorkerDashboards(
        video: android.content.SharedPreferences,
        image: android.content.SharedPreferences,
        research: android.content.SharedPreferences
    ) {
        fun stateLabel(value: String): String = when (value) {
            "idle", "not_run" -> "Noch nicht gestartet"
            "starting" -> "Wird gestartet"
            "running" -> "Läuft"
            "completed" -> "Abgeschlossen"
            "completed_without_training", "completed_without_learning" -> "Abgeschlossen · kein neuer Lernschritt"
            "paused" -> "Pausiert"
            "stopping", "cancelling" -> "Wird beendet"
            "stopped", "stopped_partial" -> "Gestoppt"
            "partial", "failed_partial", "interrupted_partial" -> "Teilweise abgeschlossen"
            "failed" -> "Fehlgeschlagen"
            "budget_exhausted" -> "Datenbudget erreicht"
            else -> value
        }
        fun elapsed(prefs: android.content.SharedPreferences): String {
            val start = prefs.getLong("run_started_elapsed_ms",
                prefs.getLong("started_at_elapsed_ms", 0L))
            val finish = prefs.getLong("run_finished_elapsed_ms",
                prefs.getLong("finished_at_elapsed_ms", 0L))
            if (start <= 0L) return "--:--:--"
            val active = prefs.getString("status", "idle") in setOf("starting", "running", "cancelling", "stopping")
            val duration = if (active) SystemClock.elapsedRealtime() - start else if (finish >= start) finish - start else 0L
            return formatElapsedTime(duration.coerceAtLeast(0L))
        }
        fun mb(bytes: Long): String = String.format(Locale.ROOT, "%.1f MB", bytes.coerceAtLeast(0L) / (1024.0 * 1024.0))
        fun update(key: String, prefs: android.content.SharedPreferences, details: String) {
            val views = workerDashboardViews[key] ?: return
            val state = prefs.getString("status", "idle") ?: "idle"
            views.status.text = "Status: " + stateLabel(state)
            views.elapsed.text = "Laufzeit: " + elapsed(prefs)
            views.progress.progress = prefs.getInt("progress", 0).coerceIn(0, 100)
            views.details.text = details
        }

        val unifiedDownloads = getSharedPreferences(UnifiedAutonomousTrainingCoordinator.PREFS, MODE_PRIVATE)
        val videoBytes = unifiedDownloads.getLong("downloaded_media_bytes_video", 0L)
        val imageBytes = unifiedDownloads.getLong("downloaded_media_bytes_image", 0L)
        val videoDetails = buildString {
            append("Quellen: ").append(video.getInt("autonomous_videos_trained", 0)).append(" gelernt · ")
                .append(video.getInt("autonomous_videos_skipped", 0)).append(" übersprungen · ")
                .append(video.getInt("autonomous_videos_failed", 0)).append(" Fehler\n")
            append("Datenmenge: ").append(mb(videoBytes)).append("\n")
            append("Temporär: ").append(video.getInt("last_cleanup_files", 0)).append(" Dateien gelöscht · ")
                .append(mb(video.getLong("last_cleanup_bytes", 0L))).append(" freigegeben · ")
                .append(video.getInt("last_cleanup_remaining_files", -1).let { if (it < 0) "unbekannt" else "$it verbleibend" })
            val error = video.getString("last_cleanup_error", "").orEmpty()
            if (error.isNotBlank()) append("\nBereinigungsfehler: ").append(error)
        }
        val imageDetails = buildString {
            append("Quellen: ").append(image.getInt("images_candidates_found", 0)).append(" gefunden · ")
                .append(image.getInt("images_processed", 0)).append(" verarbeitet · ")
                .append(image.getInt("images_skipped", 0)).append(" übersprungen · ")
                .append(image.getInt("images_failed", 0)).append(" Fehler\n")
            append("Datenmenge: ").append(mb(imageBytes)).append("\n")
            append("Temporär: ").append(image.getInt("last_cleanup_files", 0)).append(" Dateien gelöscht · ")
                .append(mb(image.getLong("last_cleanup_bytes", 0L))).append(" freigegeben · ")
                .append(image.getInt("last_cleanup_remaining_files", -1).let { if (it < 0) "unbekannt" else "$it verbleibend" })
            val error = image.getString("last_cleanup_error", "").orEmpty()
            if (error.isNotBlank()) append("\nBereinigungsfehler: ").append(error)
        }
        val researchDetails = buildString {
            append("Quellen: ").append(research.getInt("sources_found", 0)).append(" gefunden · ")
                .append(research.getInt("sources_reviewed", 0)).append(" geprüft · ")
                .append(research.getInt("sources_rejected", 0)).append(" abgelehnt/übersprungen\n")
            append("Datenmenge: ").append(mb(research.getLong("downloaded_bytes", 0L))).append("\n")
            append("Temporäre Mediendateien: nicht vorgesehen")
            val message = research.getString("message", "").orEmpty()
            if (message.isNotBlank()) append("\nAktuell: ").append(message)
        }
        update("video", video, videoDetails)
        update("images", image, imageDetails)
        update("research", research, researchDetails)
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


    /**
     * Shows the actual source records emitted by the three independent workers.
     * Search history and download outcomes are read from run-scoped reports, never inferred.
     */
    private fun showTrainingSourceHistory() {
        val imagePrefs = getSharedPreferences("zypher_autonomous_image_training", MODE_PRIVATE)
        val videoPrefs = getSharedPreferences("zypher_ondevice_training", MODE_PRIVATE)
        val researchPrefs = getSharedPreferences("zypher_research_runs", MODE_PRIVATE)
        fun json(raw: String?): JSONObject = runCatching { JSONObject(raw ?: "{}") }.getOrElse { JSONObject() }
        fun array(value: JSONObject, key: String): JSONArray = value.optJSONArray(key) ?: JSONArray()
        fun appendEntries(out: StringBuilder, entries: JSONArray, emptyLabel: String) {
            if (entries.length() == 0) {
                out.append("  ").append(emptyLabel).append("\n")
                return
            }
            val start = (entries.length() - 100).coerceAtLeast(0)
            if (start > 0) out.append("  … ").append(start).append(" ältere Einträge ausgeblendet.\n")
            for (index in start until entries.length()) {
                val item = entries.optJSONObject(index) ?: continue
                val title = item.optString("title").ifBlank { item.optString("name") }
                    .ifBlank { item.optString("id").ifBlank { "Eintrag ${index + 1}" } }
                val status = item.optString("outcome").ifBlank {
                    item.optString("processingStatus").ifBlank { item.optString("status") }
                }.ifBlank { if (item.has("error")) "Fehler" else "gefunden" }
                val url = item.optString("sourcePage").ifBlank { item.optString("url") }
                    .ifBlank { item.optString("mediaUrl") }
                val reason = item.optString("reason").ifBlank {
                    item.optString("error").ifBlank { item.optString("message") }
                }
                val bytes = item.optLong("downloadedBytes", item.optLong("fileBytes", 0L))
                out.append("  • ").append(title.take(180)).append("\n")
                    .append("    Status: ").append(status).append("\n")
                if (url.isNotBlank()) out.append("    URL: ").append(url.take(500)).append("\n")
                if (bytes > 0L) out.append("    Größe: ").append(String.format(Locale.ROOT, "%.2f MB", bytes / (1024.0 * 1024.0))).append("\n")
                val license = item.optString("license").ifBlank { item.optString("licenseShortName") }
                if (license.isNotBlank()) out.append("    Lizenz: ").append(license.take(160)).append("\n")
                if (reason.isNotBlank()) out.append("    Hinweis: ").append(reason.take(320)).append("\n")
            }
        }
        fun appendDiscoveryLog(out: StringBuilder, profile: String, label: String) {
            val stateFile = File(filesDir, "zypher-sources/public-web-bootstrap-$profile-state.json")
            val state = if (stateFile.isFile) json(stateFile.readText(Charsets.UTF_8)) else JSONObject()
            out.append("Suchverlauf · ").append(label).append("\n")
            val history = array(state, "searchHistory")
            if (history.length() == 0) {
                out.append("  Noch keine Suchanfragen gespeichert.\n")
            } else {
                val start = (history.length() - 12).coerceAtLeast(0)
                for (index in start until history.length()) {
                    val item = history.optJSONObject(index) ?: continue
                    out.append("  • ").append(item.optString("engine")).append(": ")
                        .append(item.optString("query").take(220)).append("\n")
                        .append("    Treffer: ").append(item.optInt("resultCount"))
                        .append(" · ").append(item.optString("status")).append("\n")
                    val error = item.optString("error")
                    if (error.isNotBlank()) out.append("    Grund: ").append(error.take(240)).append("\n")
                }
            }
            val urls = array(state, "cachedUrls")
            if (urls.length() > 0) {
                out.append("Zuletzt gefundene Suchziele\n")
                for (index in 0 until minOf(urls.length(), 20)) {
                    out.append("  • ").append(urls.optString(index).take(500)).append("\n")
                }
            }
            val lastError = state.optString("lastError")
            if (lastError.isNotBlank()) out.append("Letzter Suchfehler: ").append(lastError.take(300)).append("\n")
        }
        val imageReport = json(imagePrefs.getString("latest_report", "{}"))
        val videoReport = json(videoPrefs.getString("autonomous_training_latest_report", "{}"))
        val researchReport = json(researchPrefs.getString("latest_report", "{}"))
        val out = StringBuilder()
        out.append("BILDLERNEN\n")
            .append("Gefunden: ").append(imageReport.optInt("candidatesFound", imagePrefs.getInt("images_candidates_found", 0)))
            .append(" · verarbeitet: ").append(imageReport.optInt("imagesProcessed", imagePrefs.getInt("images_processed", 0)))
            .append(" · übersprungen: ").append(imageReport.optInt("imagesSkipped", imagePrefs.getInt("images_skipped", 0)))
            .append(" · Fehler: ").append(imageReport.optInt("imagesFailed", imagePrefs.getInt("images_failed", 0))).append("\n")
            .append("Suchseiten: ").append(imageReport.optInt("discoveryPagesVisited", imagePrefs.getInt("images_discovery_pages_visited", 0)))
            .append(" · Rest-Warteschlange: ").append(imageReport.optInt("discoveryFrontierRemaining", imagePrefs.getInt("images_discovery_frontier_remaining", 0))).append("\n")
        val imageBootstrap = imageReport.optString("bootstrapSource")
        if (imageBootstrap.isNotBlank()) out.append("Index-Nachweis: ").append(imageBootstrap).append(" · Seite ").append(imageReport.optInt("bootstrapPage", -1)).append("\n")
        appendDiscoveryLog(out, "images", "Bildlernen")
        appendEntries(out, array(imageReport, "items"), "Noch keine Bildquellen protokolliert.")
        out.append("Bild-Bereinigung: ")
            .append(imagePrefs.getString("last_cleanup_status", "nicht ermittelt"))
            .append(" · gelöscht: ").append(imagePrefs.getInt("last_cleanup_files", 0))
            .append(" · freigegeben: ").append(String.format(Locale.ROOT, "%.2f MB", imagePrefs.getLong("last_cleanup_bytes", 0L) / (1024.0 * 1024.0)))
            .append(" · verbleibend: ").append(imagePrefs.getInt("last_cleanup_remaining_files", -1)).append("\n")
        out.append("\nVIDEOLERNEN\n")
            .append("Gefunden: ").append(videoReport.optInt("catalog_candidates_found", videoPrefs.getInt("autonomous_catalog_candidates_found", 0)))
            .append(" · gelernt: ").append(videoReport.optInt("videos_trained", videoPrefs.getInt("autonomous_videos_trained", 0)))
            .append(" · übersprungen: ").append(videoReport.optInt("videos_skipped", videoPrefs.getInt("autonomous_videos_skipped", 0)))
            .append(" · Fehler: ").append(videoReport.optInt("failures", videoPrefs.getInt("autonomous_videos_failed", 0))).append("\n")
            .append("Suchseiten: ").append(videoReport.optInt("catalog_search_pages", videoPrefs.getInt("autonomous_catalog_search_pages", 0)))
            .append(" · Downloads: ").append(videoReport.optInt("download_attempts", videoPrefs.getInt("autonomous_download_attempts", 0))).append("\n")
        appendDiscoveryLog(out, "videos", "Videolernen")
        appendEntries(out, array(videoReport, "candidate_outcomes"), "Noch keine Video-Kandidatenereignisse protokolliert.")
        out.append("Video-Bereinigung: ")
            .append(videoReport.optString("temporary_cleanup_status", "nicht im Bericht"))
            .append(" · gelöscht: ").append(videoReport.optInt("temporary_files_deleted", 0))
            .append(" · freigegeben: ").append(String.format(Locale.ROOT, "%.2f MB", videoReport.optLong("temporary_bytes_freed", 0L) / (1024.0 * 1024.0)))
            .append(" · verbleibend: ").append(videoReport.optInt("temporary_files_remaining", -1)).append("\n")
        val videoRecords = runCatching { JSONArray(videoPrefs.getString("web_catalog_records", "[]") ?: "[]") }.getOrElse { JSONArray() }
        appendEntries(out, videoRecords, "Noch keine dauerhaft gespeicherten Video-Lernnachweise.")
        val videoFailures = array(videoReport, "failure_details")
        if (videoFailures.length() > 0) {
            out.append("Video-Fehler\n")
            appendEntries(out, videoFailures, "")
        }
        out.append("\nKI-FORSCHUNG\n")
            .append("Gefunden: ").append(researchReport.optInt("sourcesFound", researchPrefs.getInt("sources_found", 0)))
            .append(" · geprüft: ").append(researchReport.optInt("sourcesReviewed", researchPrefs.getInt("sources_reviewed", 0)))
            .append(" · abgelehnt: ").append(researchReport.optInt("sourcesRejected", researchPrefs.getInt("sources_rejected", 0)))
            .append(" · Wissenseinträge: ").append(researchReport.optLong("knowledgeRecordsSaved", 0L)).append("\n")
        appendDiscoveryLog(out, "research", "KI-Forschung")
        appendEntries(out, array(researchReport, "pageOutcomes"), "Noch keine einzelnen Forschungsseiten protokolliert.")
        appendEntries(out, array(researchReport, "sources"), "Noch keine Forschungsquellen protokolliert.")
        val known = array(researchReport, "alreadyKnownSources")
        if (known.length() > 0) {
            out.append("Bereits bekannte Quellen\n")
            appendEntries(out, known, "")
        }
        val researchErrors = array(researchReport, "errors")
        if (researchErrors.length() > 0) {
            out.append("Forschungsfehler\n")
            for (index in 0 until minOf(researchErrors.length(), 30)) {
                out.append("  • ").append(researchErrors.optString(index).take(320)).append("\n")
            }
        }
        val body = android.widget.TextView(this).apply {
            text = out.toString()
            textSize = 12f
            setTextColor(0xFFE6EDF7.toInt())
            setPadding(24, 16, 24, 16)
            autoLinkMask = android.text.util.Linkify.WEB_URLS
            setLinkTextColor(0xFF8AB4F8.toInt())
        }
        val scroll = android.widget.ScrollView(this).apply {
            addView(body)
            isFillViewport = false
        }
        android.app.AlertDialog.Builder(this)
            .setTitle("Quellen & Lernverlauf")
            .setView(scroll)
            .setPositiveButton("Schließen", null)
            .show()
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
            val completedLearningReport = File(
                filesDir,
                "zypher-training/experiments/continuous-learning-007-100/continuous-learning-101-105-report.json"
            ).takeIf { it.isFile }?.let { file ->
                runCatching { JSONObject(file.readText()) }.getOrNull()
            }
            videoGenerationStatus.text = buildString {
                append(if (bundle.ready) "MODELLPAKET VERIFIZIERT" else "GENERATOR GESPERRT")
                append("\n").append(bundle.message)
                append("\nTrainingsschritte: ").append(bundle.trainingSteps)
                append("\nSHA-256: ").append(bundle.checkpointSha256.ifBlank { "noch kein Checkpoint" })
                if (completedLearningReport != null) {
                    append("\nAbgeschlossene Experimente 101–105: ")
                    append(completedLearningReport.optInt("completedExperiments")).append("/5")
                    append(" · ").append(if (completedLearningReport.optBoolean("passed")) "PASS" else "Ergebnis teilweise/fehlgeschlagen")
                    append("\nHoldout-MSE: ").append(completedLearningReport.optDouble("initialMse"))
                    append(" → ").append(completedLearningReport.optDouble("finalMse"))
                    append(" · Checkpoint-Neuladen: ")
                    append(if (completedLearningReport.optString("finalHash") == completedLearningReport.optString("reloadHash")) "bestätigt" else "nicht bestätigt")
                } else {
                    append("\nAbgeschlossene Experimente 101–105: Bericht auf diesem Gerät nicht gefunden")
                }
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

        val studioPage = scrollPage(studioContent)

        // Training page separates the scheduled overnight run from manual autonomous learning.
        val trainingContent = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(4), dp(8), dp(4), dp(20))
        }
        trainingContent.addView(title("Training"))

        val onDeviceCard = card()
        onDeviceCard.addView(text("AUTONOMES LERNEN", 11f, 0xFF9BAAC0.toInt()))
        onDeviceCard.addView(text(
            "KI-Forschung, Videolernen und Bildlernen lassen sich unabhängig starten. Du kannst mehrere Bereiche parallel laufen lassen und sie gemeinsam mit einem einzigen Stopp beenden.",
            13f
        ))
        onDeviceCard.addView(text(
            "Video: 100 Mbit Downloadbudget je 5 Minuten, proportional zur Laufzeit. Bildlernen und KI-Forschung haben kein Gesamt-Downloadlimit. Alle drei Bereiche lassen sich getrennt starten und parallel ausführen. Die Trainingsdienste laufen als Android-Vordergrunddienste mit sichtbarer Benachrichtigung weiter, wenn du Zypher minimierst oder eine andere App öffnest. Android-Energiesparregeln und Systemlimits können lange Läufe trotzdem begrenzen. WLAN ist Standard; mobile Daten nur nach ausdrücklicher Freigabe. Jeder Bereich erhält eine eigene Statusanzeige mit Laufzeit, Quellen, Datenmenge und Bereinigung.",
            12f
        ))

        val trainingStatus = text("Bereit für autonomes Lernen.", 13f)
        trainingStatusView = trainingStatus
        val trainingElapsed = text("Laufzeit: 00:00:00", 14f, 0xFFE6EDF7.toInt())
        trainingElapsedView = trainingElapsed
        val trainingProgress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            progress = 0
        }
        trainingProgressView = trainingProgress
        val trainingDetail = text("Noch kein manueller Lernlauf gestartet.", 12f, 0xFF9BAAC0.toInt())
        trainingDetailView = trainingDetail
        val trainingStorage = text("Downloadbudget: wird je Lernbereich berechnet", 12f, 0xFF9BAAC0.toInt())
        trainingStorageView = trainingStorage

        onDeviceCard.addView(action("QUELLEN & LERNVERLAUF ANZEIGEN") {
            showTrainingSourceHistory()
        })

        fun addTrainingStartButton(label: String, runVideo: Boolean, runResearch: Boolean, runImages: Boolean) {
            onDeviceCard.addView(action(label) {
                var selectedMinutes = 5
                val durationLabel = TextView(this).apply {
                    text = "Laufzeit: 1 Std. 0 Min."
                    textSize = 16f
                    setPadding(0, dp(12), 0, dp(4))
                }
                val durationSlider = android.widget.SeekBar(this).apply {
                    max = 355
                    progress = 0
                    setOnSeekBarChangeListener(object : android.widget.SeekBar.OnSeekBarChangeListener {
                        override fun onProgressChanged(seekBar: android.widget.SeekBar?, progress: Int, fromUser: Boolean) {
                            selectedMinutes = progress + 5
                            val hours = selectedMinutes / 60
                            val minutes = selectedMinutes % 60
                            durationLabel.text = "Laufzeit: " + (if (hours > 0) "$hours Std. " else "") + "$minutes Min."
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
                    setPadding(dp(24), dp(8), dp(24), 0)
                    addView(TextView(this@MainActivity).apply {
                        text = "Nur dieser Lernbereich wird gestartet. Video: 100 Mbit je 5 Minuten, zeitanteilig skaliert. Bildlernen und KI-Forschung haben kein Gesamt-Downloadlimit; die Laufzeit und sichere Einzeldatei-/Speicherprüfungen bleiben aktiv."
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
                val dialog = AlertDialog.Builder(this)
                    .setTitle(label)
                    .setView(dialogContent)
                    .setNegativeButton("Abbrechen", null)
                    .setPositiveButton("Jetzt starten", null)
                    .create()
                dialog.setOnShowListener {
                    dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                        val allowMobileData = networkChoices.checkedRadioButtonId == mobileOption.id
                        val error = NightRunCoordinator.startManual(
                            this, selectedMinutes.toLong() * 60_000L, allowMobileData,
                            runVideo = runVideo, runResearch = runResearch, runImages = runImages
                        )
                        if (error == null) {
                            trainingStatus.text = "$label · Startauftrag übergeben"
                            trainingDetail.text = "Der Bereich läuft unabhängig. Weitere Bereiche können parallel gestartet werden."
                            startTrainingStatusPolling()
                            refreshOnDeviceStatus()
                            dialog.dismiss()
                        } else {
                            trainingStatus.text = "Start nicht erfolgt: $error"
                            AlertDialog.Builder(this).setTitle("Start nicht möglich")
                                .setMessage(error).setPositiveButton("Schließen", null).show()
                        }
                    }
                }
                dialog.show()
            })
        }
        addTrainingStartButton("KI-FORSCHUNG STARTEN", runVideo = false, runResearch = true, runImages = false)
        addTrainingStartButton("VIDEOLERNEN STARTEN", runVideo = true, runResearch = false, runImages = false)
        addTrainingStartButton("BILDLERNEN STARTEN", runVideo = false, runResearch = false, runImages = true)

        fun addWorkerDashboard(key: String, heading: String) {
            val dashboard = card()
            dashboard.addView(text(heading, 13f, 0xFFE6EDF7.toInt()))
            val state = text("Status: Noch nicht gestartet", 12f, 0xFF9BAAC0.toInt())
            val elapsed = text("Laufzeit: --:--:--", 12f, 0xFF9BAAC0.toInt())
            val progress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
                max = 100
                progress = 0
            }
            val details = text("Quellen, Datenmenge und Bereinigung erscheinen nach dem ersten Lauf.", 12f, 0xFF9BAAC0.toInt())
            dashboard.addView(state)
            dashboard.addView(elapsed)
            dashboard.addView(progress)
            dashboard.addView(details)
            workerDashboardViews[key] = WorkerDashboardViews(state, elapsed, progress, details)
            onDeviceCard.addView(dashboard)
        }
        addWorkerDashboard("images", "BILDLERNEN · LAUFSTATUS")
        addWorkerDashboard("video", "VIDEOLERNEN · LAUFSTATUS")
        addWorkerDashboard("research", "KI-FORSCHUNG · LAUFSTATUS")

        val stopTrainingButton = action("ALLE AKTIVEN LERNBEREICHE STOPPEN") {
            runCatching { UnifiedAutonomousTrainingCoordinator.stop(this) }
                .onSuccess {
                    trainingStatus.text = "Stopp angefordert · laufende Arbeit wird sauber beendet."
                    startTrainingStatusPolling()
                }
                .onFailure { trainingStatus.text = "Stopp fehlgeschlagen: ${it.message}" }
        }.apply { visibility = View.GONE }
        trainingStopButtonView = stopTrainingButton
        onDeviceCard.addView(stopTrainingButton)
        onDeviceCard.addView(trainingStatus)
        onDeviceCard.addView(trainingElapsed)
        onDeviceCard.addView(trainingProgress)
        onDeviceCard.addView(trainingDetail)
        onDeviceCard.addView(trainingStorage)

        onDeviceCard.addView(action("MODELLDATEN ANZEIGEN") {
            val checkpointFile = File(filesDir, "zypher-training/streaming-checkpoint.json")
            val weightsFile = File(filesDir, "zypher-training/streaming-temporal-model-v001.bin")
            val checkpoint = runCatching {
                if (checkpointFile.isFile) JSONObject(checkpointFile.readText()) else JSONObject()
            }.getOrElse { JSONObject() }
            val report = runCatching {
                JSONObject(getSharedPreferences("zypher_ondevice_training", MODE_PRIVATE)
                    .getString("autonomous_training_latest_report", "{}") ?: "{}")
            }.getOrElse { JSONObject() }
            val details = buildString {
                append("MODELLDATEN · LOKALES VIDEO-MODELL\n")
                append("Pipeline: ").append(checkpoint.optString("pipeline", "nicht gespeichert")).append("\n")
                append("Modell-Datei: ").append(checkpoint.optString("model_file", weightsFile.name)).append("\n")
                append("Gewichtsdatei vorhanden: ").append(if (weightsFile.isFile) "ja" else "nein").append("\n")
                append("Dateigröße: ").append(if (weightsFile.isFile) weightsFile.length() else checkpoint.optLong("model_bytes", 0L)).append(" Bytes\n")
                append("Parameter: ").append(checkpoint.optInt("model_parameter_count", report.optInt("parameter_count", 0))).append("\n")
                append("Geänderte Parameter letzter Clip: ").append(checkpoint.optInt("model_changed_parameters_last_clip", 0)).append("\n")
                append("Trainingsschritte: ").append(checkpoint.optLong("training_steps", report.optLong("training_steps_after", 0L))).append("\n")
                append("Letzter Loss: ").append(checkpoint.opt("last_loss")?.takeUnless { it == JSONObject.NULL } ?: "n. v.").append("\n")
                append("Gradient endlich: ").append(if (checkpoint.has("gradient_finite_last_clip")) checkpoint.optBoolean("gradient_finite_last_clip").toString() else "nicht erfasst").append("\n")
                append("Optimizer-Updates letzter Clip: ").append(checkpoint.optInt("optimizer_updates_last_clip", 0)).append("\n")
                append("SHA-256: ").append(checkpoint.optString("model_sha256", "nicht verfügbar")).append("\n")
                append("Checkpoint gespeichert: ").append(if (checkpointFile.isFile) "ja (${checkpointFile.length()} Bytes)" else "nein").append("\n")
                append("Persistenzprüfung: ").append(if (checkpoint.optBoolean("model_persistence_verified", false)) "bestätigt" else "nicht bestätigt").append("\n")
                append("Ausführung: ").append(checkpoint.optString("training_execution_device", "nicht erfasst")).append("\n")
                append("Hinweis: Diese Daten beschreiben das lokale Lernmodell. Sie sind kein Nachweis einer generativen Videofähigkeit.")
            }.take(16000)
            AlertDialog.Builder(this).setTitle("Modelldaten").setMessage(details)
                .setPositiveButton("Schließen", null)
                .setNeutralButton("Daten kopieren") { _, _ ->
                    val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                    clipboard.setPrimaryClip(android.content.ClipData.newPlainText("Zypher Modelldaten", details))
                    Toast.makeText(this, "Modelldaten kopiert.", Toast.LENGTH_SHORT).show()
                }.show()
        })

        onDeviceCard.addView(action("ABSCHLUSSBERICHT ANZEIGEN · KOPIEREN") {
            val unifiedPrefs = getSharedPreferences(UnifiedAutonomousTrainingCoordinator.PREFS, MODE_PRIVATE)
            val latestPath = unifiedPrefs.getString("latest_report_path", "").orEmpty()
            val latestFile = latestPath.takeIf { it.isNotBlank() }?.let(::File)?.takeIf { it.isFile }
            val nightReports = File(filesDir, "zypher-night-reports").listFiles()
                ?.filter { it.isFile && it.name.startsWith("combined-") && it.extension == "json" }
                ?.sortedByDescending { it.lastModified() }.orEmpty()
            val report = (latestFile ?: nightReports.firstOrNull())?.let {
                runCatching { JSONObject(it.readText()) }.getOrElse { JSONObject() }
            } ?: JSONObject()
            val research = report.optJSONObject("aiResearch") ?: JSONObject()
            val images = report.optJSONObject("imageLearning") ?: JSONObject()
            val video = report.optJSONObject("videoLearning") ?: JSONObject()
            val validationBefore = video.opt("validationLossBefore")?.takeUnless { it == JSONObject.NULL }?.toString() ?: "n. v."
            val validationAfter = video.opt("validationLossAfter")?.takeUnless { it == JSONObject.NULL }?.toString() ?: "n. v."
            val validationImprovement = video.opt("validationImprovementPercent")?.takeUnless { it == JSONObject.NULL }?.toString() ?: "n. v."
            val startedAt = report.optLong("startedAtEpochMs", 0L)
            val endedAt = report.optLong("endedAtEpochMs", 0L)
            val elapsedMs = if (startedAt > 0L && endedAt >= startedAt) endedAt - startedAt else 0L
            val elapsedSeconds = elapsedMs / 1000L
            val imageElapsedSeconds = images.optLong("elapsedMs", 0L) / 1000L
            val imageTargetSeconds = images.optLong("targetDurationMs", 0L) / 1000L
            val imageCompletionReason = images.optString("completionReason", "unknown")
            val researchSources = research.optJSONArray("sources") ?: JSONArray()
            val imageSources = images.optJSONArray("sources") ?: JSONArray()
            val details = buildString {
                append("ZYPHER AI · AUTONOMER ABSCHLUSSBERICHT\n")
                append("Status: ").append(report.optString("status", "Noch kein Bericht")).append(" · Core ").append(BuildConfig.CORE_VERSION).append("\n")
                if (elapsedSeconds > 0L) append("Laufzeit gesamt: ").append(elapsedSeconds).append(" Sek.\n")
                if (imageTargetSeconds > 0L) append("Bildlaufzeit: ").append(imageElapsedSeconds).append(" / ")
                    .append(imageTargetSeconds).append(" Sek. · Ende: ").append(imageCompletionReason).append("\n")
                append("Datenverbrauch: ").append("%.1f".format(Locale.GERMANY, report.optDouble("downloadedMediaMb", 0.0)))
                    .append(" / 2.048 MB\n\n")
                append("KI-FORSCHUNG\n")
                append("Quellen gefunden/geprüft/abgelehnt: ").append(research.optInt("sourcesFound")).append(" / ")
                    .append(research.optInt("sourcesReviewed")).append(" / ").append(research.optInt("sourcesSkippedOrRejected")).append(" · bereits bekannt: ")
                    .append(research.optInt("sourcesAlreadyKnown")).append(" · Lizenzprüfung offen: ")
                    .append(research.optInt("sourcesRequiringLicenseReview")).append("\n")
                append("Forschungsquellen (").append(researchSources.length()).append("):\n")
                for (i in 0 until minOf(researchSources.length(), 10)) {
                    val source = researchSources.optJSONObject(i) ?: continue
                    append("• ").append(source.optString("provider")).append(": ").append(source.optString("title"))
                        .append(" · ").append(source.optString("url")).append("\n")
                }
                if (researchSources.length() > 10) append("… und ").append(researchSources.length() - 10).append(" weitere Quellen im gespeicherten Bericht.\n")
                append("Forschungs-Datenbereinigung: ").append(research.optString("temporaryCleanupStatus", "unbekannt"))
                    .append(" · temporäre Mediendateien: nicht angelegt\n")
                append("Bildlernen\n")
                append("Bilder verarbeitet/übersprungen/Fehler: ").append(images.optInt("imagesProcessed")).append(" / ")
                    .append(images.optInt("imagesSkipped")).append(" / ").append(images.optInt("imagesFailed")).append("\n")
                append("Lernschritte: ").append(images.optLong("trainingSteps")).append(" · Checkpoint-Neuladen: ")
                    .append(if (images.optBoolean("checkpointReloadVerified")) "bestätigt" else "nicht bestätigt").append("\n")
                append("Bild-Datenbereinigung: ").append(images.optString("temporaryCleanupStatus", "unbekannt"))
                    .append(" · ").append(images.optInt("temporaryFilesDeleted")).append(" Dateien gelöscht · ")
                    .append(images.optLong("temporaryBytesFreed") / (1024L * 1024L)).append(" MB freigegeben · ")
                    .append(if (images.isNull("temporaryFilesRemaining")) "Anzahl nicht ermittelt" else images.optInt("temporaryFilesRemaining").toString() + " verbleibend")
                if (images.optString("temporaryCleanupError").isNotBlank()) append(" · Fehler: ").append(images.optString("temporaryCleanupError"))
                append("\nBildquellen (").append(imageSources.length()).append(" Einträge):\n")
                for (i in 0 until minOf(imageSources.length(), 10)) {
                    val source = imageSources.optJSONObject(i) ?: continue
                    append("• ").append(source.optString("title", "Unbekanntes Bild"))
                        .append(" · ").append(source.optString("creator", "Urheber unbekannt"))
                        .append(" · ").append(source.optString("license", "Lizenz unbekannt"))
                        .append(" · ").append(source.optString("sourcePage")).append("\n")
                    if (source.has("error") || source.has("reason")) append("  Status: ").append(source.optString("error", source.optString("reason"))).append("\n")
                }
                if (imageSources.length() > 10) append("… und ").append(imageSources.length() - 10).append(" weitere Bildquellen/Einträge im gespeicherten Bericht.\n")
                append("Videolernen\n")
                append("Videos gelernt/übersprungen/Fehler: ").append(video.optInt("videosTrained")).append(" / ")
                    .append(video.optInt("videosSkipped")).append(" / ").append(video.optInt("failures")).append("\n")
                append("Katalogseiten/Kandidaten/Downloadversuche: ").append(video.optInt("catalogSearchPages"))
                    .append(" / ").append(video.optInt("catalogCandidatesFound")).append(" / ")
                    .append(video.optInt("downloadAttempts")).append("\n")
                val videoFailures = video.optJSONArray("failureDetails") ?: JSONArray()
                append("Videofehlerdetails (").append(videoFailures.length()).append("):\n")
                for (i in 0 until minOf(videoFailures.length(), 20)) {
                    val failure = videoFailures.optJSONObject(i) ?: continue
                    append("• ").append(failure.optString("title", failure.optString("id", "Unbekannte Quelle")))
                        .append(" · ").append(failure.optString("source", "Quelle unbekannt"))
                        .append(" · ").append(failure.optString("exceptionClass", "Fehler"))
                        .append(": ").append(failure.optString("message", "Keine Fehlermeldung")).append("\n")
                }
                if (videoFailures.length() == 0 && video.optString("lastFailure").isNotBlank()) {
                    append("Letzter Videofehler: ").append(video.optString("lastFailure")).append("\n")
                }
                if (video.optBoolean("failureDetailsTruncated")) append("Weitere Videofehler wurden gekürzt.\n")
                append("Frames analysiert: ").append(video.optInt("framesProcessed")).append("\n")
                append("Lernschritte: ").append(video.optLong("trainingStepsBefore")).append(" → ")
                    .append(video.optLong("trainingSteps")).append(" (+").append(video.optLong("trainingStepsDelta")).append(")\n")
                append("Holdout-Validierung: ").append(video.optInt("validationPairs")).append(" Paare · Loss ")
                    .append(validationBefore).append(" → ").append(validationAfter)
                    .append(" · Änderung: ").append(validationImprovement).append("%\n")
                append("Parameteränderung letzter Clip: ").append(video.optInt("changedParametersLastClip"))
                    .append("/").append(video.optInt("parameterCount")).append(" · L2 ")
                    .append(video.optDouble("parameterDeltaL2")).append("\n")
                append("Checkpoint gespeichert/neugeladen: ").append(if (video.optBoolean("checkpointSaved")) "ja" else "nein")
                    .append(" / ").append(if (video.optBoolean("checkpointReloadVerified")) "bestätigt" else "nicht bestätigt").append("\n")
                append("Modell-SHA-256: ").append(video.optString("modelSha256", "nicht verfügbar")).append("\n\n")
                append("Generative Bild-/Videofähigkeit: ").append(report.optString("imageGeneration", "BLOCKED"))
                    .append(" / ").append(report.optString("videoGeneration", "BLOCKED")).append("\n")
                append("Hinweis: Lernschritte und Gewichtsänderungen belegen den Trainingslauf, nicht automatisch semantisches Verständnis oder generative Qualität.")
            }
            AlertDialog.Builder(this).setTitle("Wissenschaftlicher Kurzbericht").setMessage(details)
                .setPositiveButton("Schließen", null)
                .setNeutralButton("Bericht kopieren") { _, _ ->
                    val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                    clipboard.setPrimaryClip(android.content.ClipData.newPlainText("Zypher AI Abschlussbericht", details))
                    Toast.makeText(this, "Abschlussbericht kopiert.", Toast.LENGTH_SHORT).show()
                }.show()
        })

        trainingContent.addView(onDeviceCard)
        refreshOnDeviceStatus()
        val trainingState = getSharedPreferences(UnifiedAutonomousTrainingCoordinator.PREFS, MODE_PRIVATE)
            .getString("status", "idle") ?: "idle"
        if (trainingState in setOf("starting", "running", "cancelling", "stopping")) startTrainingStatusPolling()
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
