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
import android.view.ViewGroup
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

internal object TaskResumePolicy {
    fun shouldPlayIntro(hasSavedInstanceState: Boolean, returningToBackgroundTask: Boolean): Boolean =
        !hasSavedInstanceState && !returningToBackgroundTask
}

object BenchmarkControl {
    @Volatile var stopRequested: Boolean = false
}

class MainActivity : Activity() {
    private val worker = Executors.newSingleThreadExecutor()
    // Disk-heavy status snapshots must never run on the UI thread.
    private val statusIoExecutor = Executors.newSingleThreadExecutor()
    private val statusIoRefreshIntervalMs = 5_000L
    private var activityResumed = false
    private var statusIoRefreshInFlight = false
    private var lastStatusIoRefreshAt = 0L
    private var cachedLearningTotals: TrainingStepLedger.Totals? = null
    private var cachedTemporaryTrainingStorageSummary = "Temporärer Trainingsspeicher: wird geprüft …"
    private var cachedImageReportSource: String? = null
    private var cachedImageReport = JSONObject()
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
    private var temporaryStorageOverviewView: TextView? = null
    private var temporaryStorageDeleteButton: Button? = null
    private var cachedTemporaryTrainingFileCount = 0
    private data class TemporaryTrainingFile(val file: File, val length: Long, val modifiedAt: Long)
    private var trainingStopButtonView: Button? = null
    private data class WorkerDashboardViews(
        val status: TextView,
        val elapsed: TextView,
        val progress: ProgressBar,
        val details: TextView,
        val stop: Button,
        val activity: TextView?,
        val downloadProgress: ProgressBar?
    )
    private val workerDashboardViews = mutableMapOf<String, WorkerDashboardViews>()
    private var nightRunStatusView: TextView? = null
    private var learningStepsView: TextView? = null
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
                mainHandler.postDelayed(this, 2500L)
            }
        }
    }
    private val trainingPrefsListener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, _ ->
        // Do not refresh hidden views while the Activity is backgrounded.
        // Coalesce worker writes while visible instead of flooding the main thread.
        if (activityResumed && !isFinishing && !isDestroyed) {
            mainHandler.removeCallbacks(statusRefresh)
            mainHandler.postDelayed(statusRefresh, 650L)
        }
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

    private var dashboardReady = false
    private val taskRestorePrefs by lazy { getSharedPreferences("zypher_task_restore", MODE_PRIVATE) }
    private val statusRefresh = Runnable {
        if (dashboardReady && activityResumed && !isFinishing && !isDestroyed) refreshOnDeviceStatus()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Android can recreate an existing Recents task without a saved instance
        // bundle. Remember the task ID when it backgrounds so returning to that
        // task never replays the intro. A genuinely new task still gets the intro.
        val returningToBackgroundTask =
            taskRestorePrefs.getInt("background_task_id", -1) == taskId
        taskRestorePrefs.edit().remove("background_task_id").apply()
        if (TaskResumePolicy.shouldPlayIntro(savedInstanceState != null, returningToBackgroundTask)) {
            showZypherIntro()
        } else {
            finishIntroAndBuildDashboard()
        }
        worker.execute { ResearchEngine.recoverInterruptedReports(this, filesDir) }
        NightRunCoordinator.schedule(this, startIfInWindow = true)
    }

    private fun showZypherIntro() {
        val intro = ZypherIntroView(this) { finishIntroAndBuildDashboard() }
        setContentView(intro)
    }

    private fun finishIntroAndBuildDashboard() {
        if (dashboardReady || isFinishing || isDestroyed) return
        buildDashboard()
        dashboardReady = true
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
        UnifiedAutonomousTrainingCoordinator.reconcileOrphanedRun(this)
        startLocalServer()
        mainHandler.post { requestNightAlarmPermissionIfNeeded() }
        updateDeviceStatus()
        refreshOnDeviceStatus()
        val activeStates = setOf("starting", "running", "cancelling", "stopping")
        val state = trainingPrefs.getString("status", "idle") ?: "idle"
        val unifiedState = getSharedPreferences(UnifiedAutonomousTrainingCoordinator.PREFS, MODE_PRIVATE)
            .getString("status", "idle") ?: "idle"
        val imageState = getSharedPreferences("zypher_autonomous_image_training", MODE_PRIVATE)
            .getString("status", "idle") ?: "idle"
        val researchState = getSharedPreferences("zypher_research_runs", MODE_PRIVATE)
            .getString("status", "idle") ?: "idle"
        if (state in activeStates || unifiedState in activeStates ||
            imageState in activeStates || researchState in activeStates) {
            startTrainingStatusPolling()
        }
    }

    override fun onResume() {
        super.onResume()
        activityResumed = true
        taskRestorePrefs.edit().remove("background_task_id").apply()
        NightRunCoordinator.schedule(this, startIfInWindow = true)
        if (!dashboardReady) return
        UnifiedAutonomousTrainingCoordinator.reconcileOrphanedRun(this)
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
        activityResumed = false
        mainHandler.removeCallbacks(trainingStatusPoll)
        mainHandler.removeCallbacks(statusRefresh)
        super.onPause()
    }

    override fun onStop() {
        // Persist only a task that is actually moving to the background. A finished
        // Activity must not leave a stale marker for a later cold launch.
        if (isFinishing) {
            taskRestorePrefs.edit().remove("background_task_id").apply()
        } else {
            taskRestorePrefs.edit().putInt("background_task_id", taskId).apply()
        }
        super.onStop()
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
        requestStatusIoSnapshot()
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
        refreshLifetimeLearningSteps(cachedLearningTotals)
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
            trainingStorageView?.text = cachedTemporaryTrainingStorageSummary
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
            "stopping", "cancelling" -> "Wird sofort abgebrochen"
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
            val active = state in setOf("starting", "running", "cancelling", "stopping")
            val startedAt = prefs.getLong("run_started_elapsed_ms", prefs.getLong("started_at_elapsed_ms", 0L))
            val finishedAt = prefs.getLong("run_finished_elapsed_ms", prefs.getLong("finished_at_elapsed_ms", 0L))
            val elapsedMs = when {
                startedAt <= 0L -> 0L
                active -> (SystemClock.elapsedRealtime() - startedAt).coerceAtLeast(0L)
                finishedAt >= startedAt -> finishedAt - startedAt
                else -> 0L
            }
            val timerText = formatElapsedTime(elapsedMs)
            views.status.text = "Status: " + stateLabel(state)
            val requestedDurationMs = getSharedPreferences(UnifiedAutonomousTrainingCoordinator.PREFS, MODE_PRIVATE)
                .getLong("run_duration_ms", 5L * 60_000L).coerceIn(5L * 60_000L, 6L * 60L * 60L * 1000L)
            val targetText = formatElapsedTime(requestedDurationMs)
            views.elapsed.text = "Laufzeit: $timerText / $targetText"
            views.progress.progress = ((elapsedMs * 100L) / requestedDurationMs).toInt().coerceIn(0, 100)
            views.details.text = details
            if (key == "images") {
                val currentImageTitle = prefs.getString("current_image_title", "").orEmpty()
                val currentImageStatus = prefs.getString("current_image_download_status", "idle").orEmpty()
                val currentImagePercent = prefs.getInt("current_image_download_percent", -1)
                val currentImageIndex = prefs.getInt("current_image_index", 0)
                val currentImageTotal = prefs.getInt("current_image_total", 0)
                val currentImageTrainingSteps = prefs.getLong("current_image_training_steps", 0L)
                val currentImageChangedParameters = prefs.getInt("current_image_changed_parameters", 0)
                val liveOptimizerUpdates = prefs.getLong("live_optimizer_updates", 0L)
                val liveParameterCount = prefs.getInt("live_parameter_count", 0)
                val currentImageLine = if (currentImageTitle.isNotBlank()) {
                    "Aktuelles Bild $currentImageIndex/$currentImageTotal: $currentImageTitle · $currentImageStatus · Schritt $currentImageTrainingSteps · Optimizer-Updates: $liveOptimizerUpdates · Parameter geändert: $currentImageChangedParameters / $liveParameterCount"
                } else {
                    "Aktuelles Bild: noch keines"
                }
                views.activity?.text = currentImageLine
                views.downloadProgress?.apply {
                    val downloading = currentImageStatus == "downloading"
                    isIndeterminate = downloading && currentImagePercent < 0
                    progress = currentImagePercent.coerceIn(0, 100)
                    visibility = if (currentImageTitle.isNotBlank() && currentImageStatus in setOf("downloading", "analyzing", "training", "trained", "cleanup_complete")) View.VISIBLE else View.GONE
                }
            }
            views.stop.visibility = if (active) View.VISIBLE else View.GONE
        }

        val unifiedDownloads = getSharedPreferences(UnifiedAutonomousTrainingCoordinator.PREFS, MODE_PRIVATE)
        val videoBytes = unifiedDownloads.getLong("downloaded_media_bytes_video", 0L)
        val imageBytes = unifiedDownloads.getLong("downloaded_media_bytes_image", 0L)
        fun fileCount(prefs: android.content.SharedPreferences, key: String, fallback: Int = 0): Int =
            prefs.getInt(key, fallback).coerceAtLeast(0)
        fun cleanupLine(prefs: android.content.SharedPreferences): String =
            "Temporär gelöscht: ${prefs.getInt("last_cleanup_files", 0)} Dateien · ${mb(prefs.getLong("last_cleanup_bytes", 0L))}"
        val videoFiles = fileCount(video, "autonomous_videos_trained", 0)
        val imageFiles = fileCount(image, "images_processed", 0)
        val researchFiles = fileCount(research, "sources_reviewed", 0)
        val researchTrainingExamples = fileCount(research, "training_examples_created", 0)
        val researchTrainingSteps = research.getLong("training_steps_delta", 0L)
        val researchChangedParameters = fileCount(research, "training_parameters_changed", 0)
        val researchReload = if (research.getBoolean("training_checkpoint_reload_verified", false)) "bestätigt" else "noch offen"
        val videoDetails = "Dateien: $videoFiles\nDatenmenge: ${mb(videoBytes)}\n${cleanupLine(video)}"
        val imageReportSource = image.getString("latest_report", "{}") ?: "{}"
        if (imageReportSource != cachedImageReportSource) {
            cachedImageReport = runCatching { JSONObject(imageReportSource) }.getOrElse { JSONObject() }
            cachedImageReportSource = imageReportSource
        }
        val imageReport = cachedImageReport
        val imageItems = imageReport.optJSONArray("items") ?: JSONArray()
        // Item-level legacy keys are snake_case; the durable run report uses
        // camelCase aggregate fields. Read both so a completed run never collapses
        // to 0/0 merely because its item payload uses the newer schema.
        var imageParameterCount = imageReport.optInt("parameterCount", 0)
        var imageChangedParameters = imageReport.optInt("changedParametersMaxPerImage", 0)
        for (index in 0 until imageItems.length()) {
            val item = imageItems.optJSONObject(index) ?: continue
            val training = item.optJSONObject("training") ?: item
            imageParameterCount = maxOf(imageParameterCount,
                training.optInt("parameter_count", training.optInt("parameterCount", 0)))
            imageChangedParameters = maxOf(imageChangedParameters,
                training.optInt("changed_parameters", training.optInt("changedParameters", 0)))
        }
        val imageRunActive = image.getString("status", "idle") in setOf("starting", "running", "cancelling", "stopping")
        val imageReportMatchesRun = imageReport.optString("runId") == image.getString("run_id", "")
        val imageTrainingSteps = if (imageRunActive) {
            image.getLong("live_training_steps", 0L)
        } else if (imageReportMatchesRun) {
            imageReport.optLong("trainingStepsDelta",
                image.getLong("training_steps_delta", imageReport.optLong("trainingSteps", 0L)))
        } else {
            image.getLong("training_steps_delta", image.getLong("live_training_steps", 0L))
        }
        val imageOptimizerUpdates = if (imageRunActive) image.getLong("live_optimizer_updates", 0L)
            else if (imageReportMatchesRun) imageReport.optLong("optimizerUpdates", image.getLong("live_optimizer_updates", 0L))
            else image.getLong("live_optimizer_updates", 0L)
        val imageLiveParameterCount = image.getInt("live_parameter_count", imageParameterCount)
        val imageLiveChangedParameters = image.getInt("live_changed_parameters", imageChangedParameters)
        val currentImageTrainingSteps = image.getLong("current_image_training_steps", 0L)
        val currentImageChangedParameters = image.getInt("current_image_changed_parameters", 0)
        val imageTrainingExamples = if (imageReportMatchesRun) imageReport.optInt("imagesProcessed", imageFiles) else imageFiles
        val imageCheckpointReload = if (imageReportMatchesRun && imageReport.optBoolean("checkpointReloadVerified", false)) "bestätigt" else "nicht bestätigt"
        val imageTempFilesDeleted = image.getInt("run_temp_files_deleted", image.getInt("last_cleanup_files", 0))
        val imageTempBytesFreed = image.getLong("run_temp_bytes_freed", image.getLong("last_cleanup_bytes", 0L))
        val currentImageStatus = image.getString("current_image_download_status", "idle").orEmpty()
        val currentImageTitle = image.getString("current_image_title", "").orEmpty().take(72)
        val currentImagePercent = image.getInt("current_image_download_percent", -1)
        val currentImageBytes = image.getLong("current_image_downloaded_bytes", 0L)
        val currentImageExpectedBytes = image.getLong("current_image_expected_bytes", 0L)
        val currentImageIndex = image.getInt("current_image_index", 0)
        val currentImageTotal = image.getInt("current_image_total", image.getInt("images_candidates_found", 0))
        val currentImageLine = when (currentImageStatus) {
            "downloading" -> if (currentImagePercent >= 0)
                "Quelle $currentImageIndex / $currentImageTotal: $currentImageTitle · Download $currentImagePercent % (${mb(currentImageBytes)} / ${mb(currentImageExpectedBytes)})"
                else "Quelle $currentImageIndex / $currentImageTotal: $currentImageTitle · ${mb(currentImageBytes)} geladen (Dateigröße unbekannt)"
            "analyzing" -> "Quelle $currentImageIndex / $currentImageTotal: $currentImageTitle · Download fertig · Bild wird analysiert"
            "training" -> "Quelle $currentImageIndex / $currentImageTotal: $currentImageTitle · Training: Schritt $currentImageTrainingSteps · $currentImageChangedParameters / $imageLiveParameterCount Parameter geändert"
            "trained" -> "Quelle $currentImageIndex / $currentImageTotal: $currentImageTitle · gelernt · $currentImageTrainingSteps Schritte · $currentImageChangedParameters Parameter geändert"
            "cleanup_complete" -> "Quelle $currentImageIndex / $currentImageTotal: $currentImageTitle · verarbeitet · temporäre Datei bereinigt"
            else -> "Suche nächste Bildquelle …"
        }
        val imageDetails = currentImageLine + "\n" +
            "Quellen geprüft: ${image.getInt("images_candidates_found", imageReport.optInt("candidatesFound", 0))}\n" +
            "Trainingsbeispiele: $imageTrainingExamples · Lernschritte dieses Laufs: $imageTrainingSteps · Optimizer-Updates: $imageOptimizerUpdates\n" +
            "Parameter geändert (letztes Bild): $imageLiveChangedParameters / $imageLiveParameterCount · Checkpoint-Reload: $imageCheckpointReload\n" +
            "Lizenzprüfung offen: ${imageReport.optInt("licenseReviewOpen", 0)} · Trainingsfähig: ${imageReport.optInt("trainingEligibleSources", 0)}\n" +
            "Datenmenge: ${mb(imageBytes)}\n" +
            "Temporär gelöscht: $imageTempFilesDeleted Dateien · ${mb(imageTempBytesFreed)}"
        val researchDetails = "Quellen geprüft: $researchFiles\nTrainingsbeispiele: $researchTrainingExamples · Schritte: $researchTrainingSteps\nParameter geändert: $researchChangedParameters · Checkpoint-Reload: $researchReload\nDatenmenge: ${mb(research.getLong("downloaded_bytes", 0L))}\n${cleanupLine(research)}"
        update("video", video, videoDetails)
        update("images", image, imageDetails)
        update("research", research, researchDetails)
    }

    private fun requestStatusIoSnapshot() {
        if (!activityResumed || isFinishing || isDestroyed || statusIoRefreshInFlight) return
        val now = SystemClock.elapsedRealtime()
        if (now - lastStatusIoRefreshAt < statusIoRefreshIntervalMs) return
        statusIoRefreshInFlight = true
        lastStatusIoRefreshAt = now
        statusIoExecutor.execute {
            val totals = runCatching { TrainingStepLedger.read(filesDir) }.getOrNull()
            val storageFiles = runCatching { temporaryTrainingStorageFiles() }.getOrElse { emptyList() }
            val storageSummary = runCatching { temporaryTrainingStorageSummary(storageFiles) }
                .getOrElse { "Temporärer Trainingsspeicher: Prüfung fehlgeschlagen" }
            runOnUiThread {
                statusIoRefreshInFlight = false
                if (isFinishing || isDestroyed) return@runOnUiThread
                if (totals != null) cachedLearningTotals = totals
                cachedTemporaryTrainingStorageSummary = storageSummary
                cachedTemporaryTrainingFileCount = storageFiles.size
                if (activityResumed) {
                    refreshLifetimeLearningSteps(cachedLearningTotals)
                    trainingStorageView?.text = cachedTemporaryTrainingStorageSummary
                    refreshTemporaryStorageUi()
                }
            }
        }
    }

    private fun refreshLifetimeLearningSteps(persistedTotals: TrainingStepLedger.Totals?) {
        val persisted = persistedTotals ?: run {
            learningStepsView?.text = "Lernschritte: Datenprüfung"
            return
        }
        // The image worker publishes the checkpoint's cumulative step count on every optimizer
        // update. Prefer the larger live value while its current image is being trained.
        val imageLiveSteps = getSharedPreferences("zypher_autonomous_image_training", MODE_PRIVATE)
            .getLong("live_training_steps", 0L).coerceAtLeast(0L)
        val researchPrefs = getSharedPreferences("zypher_research_runs", MODE_PRIVATE)
        val researchBase = researchPrefs.getLong("training_steps_base", -1L)
        val researchLiveSteps = if (researchBase >= 0L) {
            researchBase + researchPrefs.getLong("training_steps_delta", 0L).coerceAtLeast(0L)
        } else 0L
        val videoLiveSteps = getSharedPreferences("zypher_ondevice_training", MODE_PRIVATE)
            .getLong("live_video_training_steps", 0L).coerceAtLeast(0L)
        val totals = persisted.copy(
            image = persisted.image?.let { maxOf(it, imageLiveSteps) },
            research = persisted.research?.let { maxOf(it, researchLiveSteps) },
            video = persisted.video?.let { maxOf(it, videoLiveSteps) }
        )
        val total = totals.total
        learningStepsView?.text = if (total != null) {
            "Lernschritte: " + String.format(Locale.GERMANY, "%,d", total)
        } else {
            "Lernschritte: Datenprüfung"
        }
        learningStepsView?.contentDescription = buildString {
            append("Gesamte Lernschritte aus den drei Modell-Checkpoints. ")
            append("Bilder: ").append(totals.image ?: "nicht lesbar").append(", ")
            append("KI-Forschung: ").append(totals.research ?: "nicht lesbar").append(", ")
            append("Video: ").append(totals.video ?: "nicht lesbar")
        }
    }

    private fun formatElapsedTime(elapsedMs: Long): String {
        val totalSeconds = (elapsedMs.coerceAtLeast(0L) / 1000L)
        val hours = totalSeconds / 3600L
        val minutes = (totalSeconds % 3600L) / 60L
        val seconds = totalSeconds % 60L
        return String.format(Locale.ROOT, "%02d:%02d:%02d", hours, minutes, seconds)
    }

    private fun temporaryTrainingStorageFiles(): List<TemporaryTrainingFile> {
        val root = runCatching { cacheDir.canonicalFile }.getOrNull() ?: return emptyList()
        val cutoff = System.currentTimeMillis() - 24L * 60L * 60L * 1000L
        return runCatching {
            cacheDir.walkTopDown().filter { file ->
                if (!file.isFile) return@filter false
                val safePath = runCatching { file.canonicalPath }.getOrNull() ?: return@filter false
                val insideCache = safePath.startsWith(root.path + File.separator)
                val recognizedTemporaryName = file.name.startsWith("zypher_web_") ||
                    file.name.endsWith(".animation.mp4") || file.name.endsWith(".animation.mp4.part")
                insideCache && recognizedTemporaryName && file.lastModified() in 1L..cutoff
            }.map { TemporaryTrainingFile(it, it.length(), it.lastModified()) }.toList()
        }.getOrElse { emptyList() }
    }

    private fun temporaryTrainingStorageSummary(files: List<TemporaryTrainingFile>): String {
        val bytes = files.sumOf { it.length }
        val megabytes = String.format(Locale.GERMANY, "%.2f", bytes / (1024.0 * 1024.0))
        return "Sicher entbehrliche temporäre Dateien: ${files.size} · $megabytes MB"
    }

    private fun isAnyTrainingAreaActive(): Boolean {
        val activeStates = setOf("starting", "running", "cancelling", "stopping")
        val names = listOf(
            UnifiedAutonomousTrainingCoordinator.PREFS,
            "zypher_ondevice_training",
            "zypher_autonomous_image_training",
            "zypher_research_runs"
        )
        return names.any { name ->
            getSharedPreferences(name, MODE_PRIVATE).getString("status", "idle") in activeStates
        }
    }

    private fun refreshTemporaryStorageUi() {
        temporaryStorageOverviewView?.text = cachedTemporaryTrainingStorageSummary
        temporaryStorageDeleteButton?.isEnabled = cachedTemporaryTrainingFileCount > 0 && !isAnyTrainingAreaActive()
        temporaryStorageDeleteButton?.alpha =
            if (temporaryStorageDeleteButton?.isEnabled == true) 1.0f else 0.45f
    }

    private fun showTemporaryTrainingCleanupConfirmation() {
        statusIoExecutor.execute {
            val candidates = temporaryTrainingStorageFiles()
            val bytes = candidates.sumOf { it.length }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                if (isAnyTrainingAreaActive()) {
                    Toast.makeText(this, "Löschen ist während eines Trainings gesperrt.", Toast.LENGTH_LONG).show()
                    refreshTemporaryStorageUi()
                    return@runOnUiThread
                }
                if (candidates.isEmpty()) {
                    Toast.makeText(this, "Keine sicher entbehrlichen temporären Dateien gefunden.", Toast.LENGTH_SHORT).show()
                    refreshTemporaryStorageUi()
                    return@runOnUiThread
                }
                val mb = String.format(Locale.GERMANY, "%.2f", bytes / (1024.0 * 1024.0))
                AlertDialog.Builder(this)
                    .setTitle("Temporäre Dateien löschen?")
                    .setMessage(
                        "Es werden ausschließlich erkannte temporäre Cache-Dateien gelöscht, die seit mindestens 24 Stunden unverändert sind.\n\n" +
                            "Dateien: ${candidates.size}\nSpeicher: $mb MB\n\n" +
                            "Modellgewichte, Checkpoints, gelernte Daten, Quellen- und Lizenznachweise sowie Dateien mit unbekanntem Zweck bleiben unangetastet."
                    )
                    .setNegativeButton("Abbrechen", null)
                    .setPositiveButton("Sicher löschen") { _, _ ->
                        statusIoExecutor.execute {
                            var deletedCount = 0
                            var deletedBytes = 0L
                            if (!isAnyTrainingAreaActive()) {
                                val root = runCatching { cacheDir.canonicalFile }.getOrNull()
                                if (root != null) {
                                    candidates.forEach { candidate ->
                                        val file = candidate.file
                                        val safePath = runCatching { file.canonicalPath }.getOrNull()
                                        val stillRecognized = file.name.startsWith("zypher_web_") ||
                                            file.name.endsWith(".animation.mp4") ||
                                            file.name.endsWith(".animation.mp4.part")
                                        val unchanged = file.isFile && file.length() == candidate.length &&
                                            file.lastModified() == candidate.modifiedAt
                                        val insideCache = safePath?.startsWith(root.path + File.separator) == true
                                        if (stillRecognized && unchanged && insideCache && file.delete()) {
                                            deletedCount++
                                            deletedBytes += candidate.length
                                        }
                                    }
                                }
                            }
                            val remaining = temporaryTrainingStorageFiles()
                            val remainingBytes = remaining.sumOf { it.length }
                            runOnUiThread {
                                if (isFinishing || isDestroyed) return@runOnUiThread
                                val freedMb = String.format(Locale.GERMANY, "%.2f", deletedBytes / (1024.0 * 1024.0))
                                val remainingMb = String.format(Locale.GERMANY, "%.2f", remainingBytes / (1024.0 * 1024.0))
                                cachedTemporaryTrainingFileCount = remaining.size
                                cachedTemporaryTrainingStorageSummary =
                                    "Gelöscht: $deletedCount Dateien · $freedMb MB freigegeben\n" +
                                        "Verbleibend: ${remaining.size} Dateien · $remainingMb MB"
                                temporaryStorageOverviewView?.text = cachedTemporaryTrainingStorageSummary
                                temporaryStorageDeleteButton?.isEnabled = remaining.isNotEmpty() && !isAnyTrainingAreaActive()
                                Toast.makeText(this, "Speicherprüfung abgeschlossen: $freedMb MB freigegeben.", Toast.LENGTH_LONG).show()
                                lastStatusIoRefreshAt = 0L
                                requestStatusIoSnapshot()
                            }
                        }
                    }
                    .show()
            }
        }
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
        studioContent.addView(action("Modellstatus und Infrastruktur") {
            val statusView = TextView(this).apply {
                text = "Modell- und Geräteinformationen werden geladen …"
                textSize = 12f
                setTextColor(0xFFD0D8E2.toInt())
                setPadding(dp(16), dp(12), dp(16), dp(12))
                setTextIsSelectable(true)
            }
            val copyButton = Button(this).apply {
                text = "Bericht kopieren"
                isAllCaps = false
                isEnabled = false
            }
            val refreshButton = Button(this).apply {
                text = "Status aktualisieren"
                isAllCaps = false
            }
            val dialogContent = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(12), dp(8), dp(12), dp(8))
                addView(statusView)
                addView(copyButton)
                addView(refreshButton)
            }
            val dialogScroll = ScrollView(this).apply { addView(dialogContent) }
            val dialog = AlertDialog.Builder(this)
                .setTitle("Modellstatus und Infrastruktur")
                .setView(dialogScroll)
                .setPositiveButton("Schließen", null)
                .create()
            fun loadModelInfrastructureStatus() {
                statusView.text = "Lokale Modell- und Gerätedaten werden gelesen …"
                worker.execute {
                    val device = runCatching { deviceStatus(this) }
                        .getOrElse { JSONObject().put("readError", it.message ?: it.javaClass.simpleName) }
                    val hardware = device.optJSONObject("hardware") ?: JSONObject()
                    val imagePrefs = getSharedPreferences("zypher_autonomous_image_training", MODE_PRIVATE)
                    val researchPrefs = getSharedPreferences("zypher_research_runs", MODE_PRIVATE)
                    val videoPrefs = getSharedPreferences("zypher_ondevice_training", MODE_PRIVATE)
                    fun workerLine(
                        label: String,
                        prefs: android.content.SharedPreferences,
                        stepsKey: String,
                        changedKey: String,
                        parameterKey: String,
                        reloadKey: String
                    ): String {
                        val report = runCatching {
                            JSONObject(prefs.getString("latest_report", "{}") ?: "{}")
                        }.getOrElse { JSONObject() }
                        val steps = prefs.getLong(stepsKey, report.optLong("trainingSteps", 0L))
                        val changed = prefs.getInt(changedKey, report.optInt("changedParameters", 0))
                        val parameters = prefs.getInt(parameterKey, report.optInt("parameterCount", 0))
                        val reload = prefs.getBoolean(reloadKey, report.optBoolean("checkpointReloadVerified", false))
                        return "$label\nStatus: ${prefs.getString("status", "idle")} · Lernschritte: $steps\nParameter geändert: $changed / $parameters · Checkpoint-Reload: ${if (reload) "bestätigt" else "nicht bestätigt"}"
                    }
                    val totalRam = device.optLong("totalRamBytes", 0L)
                    val availableRam = device.optLong("availableRamBytes", 0L)
                    val summary = buildString {
                        append("GERÄT & INFRASTRUKTUR\n")
                        append("Gerät: ${device.optString("manufacturer")} ${device.optString("device")} · Android SDK ${device.optInt("androidSdk")}\n")
                        append("RAM frei: ${availableRam / (1024L * 1024L)} / ${totalRam / (1024L * 1024L)} MB\n")
                        append("Akku: ${device.optInt("batteryPercent", -1)} % · Temperatur: ${device.opt("batteryTemperatureC") ?: "nicht verfügbar"} °C · Thermalstatus: ${device.optInt("thermalStatus", -1)}\n")
                        append("Vulkan unterstützt: ${hardware.optBoolean("vulkanSupported")}\n")
                        append("Hardware-Rohdaten:\n").append(hardware.toString(2)).append("\n\n")
                        append("MODELL- & TRAININGSSTATUS\n")
                        append(workerLine("BILDER LERNEN", imagePrefs, "live_training_steps", "live_changed_parameters", "live_parameter_count", "training_checkpoint_reload_verified")).append("\n\n")
                        append(workerLine("KI-FORSCHUNG", researchPrefs, "training_steps_delta", "training_parameters_changed", "training_parameter_count", "training_checkpoint_reload_verified")).append("\n\n")
                        append("VIDEO LERNEN\n")
                        append("Status: ${videoPrefs.getString("status", "idle")} · Lernschritte: ${videoPrefs.getLong("live_video_training_steps", 0L)}\n")
                        append("Videos gelernt: ${videoPrefs.getInt("autonomous_videos_trained", 0)} · übersprungen: ${videoPrefs.getInt("autonomous_videos_skipped", 0)}")
                        val readError = device.optString("readError")
                        if (readError.isNotBlank()) append("\n\nGeräteabfrage: ").append(readError)
                        append("\n\nHinweis: Angezeigt werden lokal gespeicherte Trainings- und Hardwaredaten. Ein Vulkan-Gerätefund ist kein GPU-Trainingsnachweis.")
                    }
                    runOnUiThread {
                        if (!isFinishing && !isDestroyed) {
                            statusView.text = summary
                            copyButton.isEnabled = summary.isNotBlank()
                        }
                    }
                }
            }
            copyButton.setOnClickListener {
                val reportText = statusView.text?.toString().orEmpty()
                if (reportText.isBlank() || reportText.contains("werden gelesen")) {
                    Toast.makeText(this, "Der Bericht wird noch geladen.", Toast.LENGTH_SHORT).show()
                } else {
                    val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                    clipboard.setPrimaryClip(android.content.ClipData.newPlainText(
                        "ZAIpher Modellstatus und Infrastruktur", reportText
                    ))
                    Toast.makeText(this, "Vollständiger Bericht kopiert.", Toast.LENGTH_SHORT).show()
                }
            }
            refreshButton.setOnClickListener { loadModelInfrastructureStatus() }
            dialog.show()
            loadModelInfrastructureStatus()
        })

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

        // Minimal training page: three independent workers and the model status action.
        val trainingContent = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(4), dp(8), dp(4), dp(20))
        }
        val trainingHeader = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
        }
        val trainingHeading = title("Training").apply {
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        learningStepsView = text("Lernschritte: werden geladen …", 13f, 0xFFB8C6D8.toInt()).apply {
            gravity = android.view.Gravity.END or android.view.Gravity.CENTER_VERTICAL
            setPadding(dp(6), 0, dp(2), 0)
        }
        trainingHeader.addView(trainingHeading)
        trainingHeader.addView(learningStepsView)
        trainingContent.addView(trainingHeader)

        // Three isolated training tabs. Each tab owns its timer, progress and three requested counters.
        val trainingTabs = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(4), 0, dp(10))
        }
        val trainingTabHost = FrameLayout(this)
        val trainingTabPages = linkedMapOf<String, LinearLayout>()
        val tabButtons = linkedMapOf<String, Button>()
        fun addTrainingTab(key: String, title: String) {
            val page = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                visibility = if (trainingTabPages.isEmpty()) View.VISIBLE else View.GONE
            }
            val panel = card()
            panel.addView(text(title, 18f, 0xFFF4F7FB.toInt()))
            val stateView = text("Status: Noch nicht gestartet", 14f)
            val elapsedView = text("Laufzeit: 00:00 / 05:00", 14f)
            val progressView = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply { max = 100 }
            val statsView = text("Dateien: 0\nDatenmenge: 0,0 MB\nTemporär gelöscht: 0 Dateien · 0,0 MB", 13f)
            val activityView = if (key == "images") text("Warte auf Bildquelle …", 13f) else null
            val downloadProgressView = if (key == "images") ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply { max = 100 } else null
            panel.addView(stateView)
            panel.addView(elapsedView)
            panel.addView(progressView)
            activityView?.let { panel.addView(it) }
            downloadProgressView?.let { panel.addView(it) }
            panel.addView(statsView)
            val stopButton = action("Lauf abbrechen") {
                val unified = getSharedPreferences(UnifiedAutonomousTrainingCoordinator.PREFS, MODE_PRIVATE)
                val workerPrefsName = when (key) {
                    "images" -> "zypher_autonomous_image_training"
                    "research" -> "zypher_research_runs"
                    else -> "zypher_ondevice_training"
                }
                val worker = getSharedPreferences(workerPrefsName, MODE_PRIVATE)
                val activeStates = setOf("starting", "running", "cancelling", "stopping")
                val unifiedActive = unified.getString("status", "idle") in activeStates
                val workerActive = worker.getString("status", "idle") in activeStates
                // A worker dashboard can still be active after the unified ledger
                // has been marked partial. Never make its visible Stop button a no-op.
                if (unifiedActive || workerActive) {
                    UnifiedAutonomousTrainingCoordinator.stop(this)
                    startTrainingStatusPolling()
                    refreshOnDeviceStatus()
                    Toast.makeText(this, "Abbruchsignal gesendet. Laufende Arbeit wird sofort beendet.", Toast.LENGTH_SHORT).show()
                } else {
                    Toast.makeText(this, "Kein aktiver Lernlauf gefunden.", Toast.LENGTH_SHORT).show()
                    refreshOnDeviceStatus()
                }
            }.apply { visibility = View.GONE }
            panel.addView(stopButton)
            page.addView(panel)
            trainingTabPages[key] = page
            workerDashboardViews[key] = WorkerDashboardViews(stateView, elapsedView, progressView, statsView, stopButton, activityView, downloadProgressView)
            trainingTabHost.addView(page, FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT
            ))
            val tab = action(title) {
                trainingTabPages.forEach { (tabKey, tabPage) -> tabPage.visibility = if (tabKey == key) View.VISIBLE else View.GONE }
                tabButtons.forEach { (tabKey, tabButton) ->
                    tabButton.alpha = if (tabKey == key) 1.0f else 0.62f
                }
            }.apply { alpha = if (trainingTabPages.size == 1) 1.0f else 0.62f }
            tabButtons[key] = tab
            trainingTabs.addView(tab, LinearLayout.LayoutParams(0, dp(48), 1f))
        }
        addTrainingTab("research", "KI-Forschung")
        addTrainingTab("images", "Bilder lernen")
        addTrainingTab("video", "Video lernen")
        trainingContent.addView(trainingTabs)
        trainingContent.addView(trainingTabHost)
        val temporaryStorageCard = card()
        temporaryStorageCard.addView(title("Temporärer Trainingsspeicher"))
        temporaryStorageOverviewView = TextView(this).apply {
            text = cachedTemporaryTrainingStorageSummary
            textSize = 13f
            setTextColor(0xFFD8DCE8.toInt())
            setPadding(dp(4), dp(6), dp(4), dp(8))
        }
        temporaryStorageCard.addView(temporaryStorageOverviewView)
        temporaryStorageDeleteButton = Button(this).apply {
            text = "Sicher entbehrliche Dateien manuell löschen"
            isEnabled = false
            setOnClickListener { showTemporaryTrainingCleanupConfirmation() }
        }
        temporaryStorageCard.addView(temporaryStorageDeleteButton)
        temporaryStorageCard.addView(TextView(this).apply {
            text = "Gezählt werden nur bekannte temporäre Cache-Dateien, die seit mindestens 24 Stunden unverändert sind. Das Löschen ist während aktiver Trainings gesperrt."
            textSize = 11f
            setTextColor(0xFF9AA3B5.toInt())
        })
        trainingContent.addView(temporaryStorageCard)

        fun compactLearningReport(label: String, prefsName: String, raw: String): String {
            val report = runCatching { JSONObject(raw) }.getOrElse { JSONObject() }
            val prefs = getSharedPreferences(prefsName, MODE_PRIVATE)
            val isResearch = prefsName == "zypher_research_runs"
            val isImage = prefsName == "zypher_autonomous_image_training"
            val unified = getSharedPreferences(UnifiedAutonomousTrainingCoordinator.PREFS, MODE_PRIVATE)
            val start = prefs.getLong("run_started_elapsed_ms", prefs.getLong("started_at_elapsed_ms", unified.getLong("started_at_elapsed_ms", 0L)))
            val finish = prefs.getLong("run_finished_elapsed_ms", prefs.getLong("finished_at_elapsed_ms", unified.getLong("finished_at_elapsed_ms", 0L)))
            val active = prefs.getString("status", "") in setOf("starting", "running", "cancelling", "stopping")
            val elapsed = if (start > 0L) ((if (active) SystemClock.elapsedRealtime() else finish) - start).coerceAtLeast(0L) / 1000L else 0L
            val found = when {
                isResearch -> report.optInt("sourcesFound", prefs.getInt("sources_found", 0))
                isImage -> report.optInt("candidatesFound", prefs.getInt("images_candidates_found", 0))
                else -> report.optInt("catalog_candidates_found", prefs.getInt("autonomous_videos_trained", 0) + prefs.getInt("autonomous_videos_skipped", 0))
            }
            val researchTraining = report.optJSONObject("researchTraining") ?: JSONObject()
            val researchSources = report.optJSONArray("sources") ?: JSONArray()
            var researchLicenseReview = 0
            var researchSummaryTooShort = 0
            var researchTrainingEligible = 0
            if (isResearch) {
                for (index in 0 until researchSources.length()) {
                    val source = researchSources.optJSONObject(index) ?: continue
                    val licenseApproved = source.optString("licenseStatus") == "APPROVED_FOR_REVIEW"
                    val summaryLongEnough = source.optString("summary").length >= 200
                    if (!licenseApproved) researchLicenseReview++
                    if (!summaryLongEnough) researchSummaryTooShort++
                    if (summaryLongEnough) researchTrainingEligible++
                }
            }
            val learned = when {
                isResearch -> researchTraining.optInt("trainingExamplesCreated", prefs.getInt("training_examples_created", 0))
                isImage -> report.optInt("imagesProcessed", report.optInt("images_processed", prefs.getInt("images_processed", 0)))
                else -> report.optInt("videos_trained", prefs.getInt("autonomous_videos_trained", 0))
            }
            val skipped = when {
                isResearch -> report.optInt("sourcesAlreadyKnown", prefs.getInt("sources_already_known", 0)) + report.optInt("sourcesRejected", prefs.getInt("sources_rejected", 0))
                isImage -> report.optInt("images_skipped", prefs.getInt("images_skipped", 0))
                else -> report.optInt("videos_skipped", prefs.getInt("autonomous_videos_skipped", 0))
            }
            val failed = when {
                isResearch -> report.optInt("sourcesFailed", prefs.getInt("sources_failed", 0))
                isImage -> report.optInt("images_failed", prefs.getInt("images_failed", 0))
                else -> report.optInt("failures", prefs.getInt("autonomous_videos_failed", 0))
            }
            val downloaded = if (isResearch || isImage) report.optLong("downloadedBytes",
                if (isResearch) prefs.getLong("downloaded_bytes", 0L) else unified.getLong("downloaded_media_bytes_image", 0L))
                else unified.getLong("downloaded_media_bytes_video", 0L)
            val researchErrors = report.optJSONArray("errors") ?: JSONArray()
            val providerCycles = report.optJSONArray("providerDiagnostics") ?: JSONArray()
            val lastProviderCycle = providerCycles.optJSONObject(providerCycles.length() - 1) ?: JSONObject()
            val searchHistory = report.optJSONArray("searchHistory") ?: JSONArray()
            val lastSearch = searchHistory.optJSONObject(searchHistory.length() - 1)
                ?: lastProviderCycle.optJSONObject("lastSearch") ?: JSONObject()
            val lastResearchError = (0 until researchErrors.length())
                .map { researchErrors.optString(it) }.lastOrNull { it.isNotBlank() }
                .orEmpty().ifBlank { report.optString("last_failure", report.optString("last_error", "")) }
            val imageItems = report.optJSONArray("items") ?: JSONArray()
            val imageOutcomeItems = (0 until imageItems.length()).mapNotNull { imageItems.optJSONObject(it) }
                .filter { it.optString("outcome") in setOf("processed", "skipped", "failed") }
                .sortedBy { when (it.optString("outcome")) { "failed" -> 0; "skipped" -> 1; else -> 2 } }
            // Derive image policy/skip metrics from the same per-source records shown
            // in the detailed report. This prevents stale or partially written summary
            // counters from contradicting the actual source outcomes.
            val imageLicenseReviewOpen = imageOutcomeItems.count {
                it.optString("outcome") == "skipped" &&
                    (it.optString("skipCategory") == "license_review_open" ||
                        it.optString("licenseReviewStatus") == "open")
            }
            val imageTrainingEligibleSources = imageOutcomeItems.count {
                it.optString("outcome") == "processed" &&
                    (it.optString("licenseDecision") == "permissive_metadata" ||
                        it.optString("licenseReviewStatus") == "permissive_metadata")
            }
            val imageSkipReasonCounts = JSONObject().apply {
                imageOutcomeItems.filter { it.optString("outcome") == "skipped" }.forEach { item ->
                    val category = item.optString("skipCategory").ifBlank { "unspecified" }
                    put(category, optInt(category, 0) + 1)
                }
            }
            // Keep one actionable failed/skipped example in the compact report.
            // Full per-image records remain in the private on-device JSON report.
            val imageSamples = JSONArray().apply {
                (imageOutcomeItems.firstOrNull { it.optString("outcome") == "failed" }
                    ?: imageOutcomeItems.firstOrNull())?.let { item ->
                    put(JSONObject()
                        .put("name", item.optString("title").take(48))
                        .put("quelle", item.optString("sourcePage").take(80))
                        .put("bild_url", item.optString("mediaUrl").ifBlank { item.optString("finalMediaUrl") }.take(100))
                        .put("camo_ziel_url", item.optString("decodedMediaUrl").take(120))
                        .put("auflösung", item.optString("resolution", "unbekannt").take(20))
                        .put("format", item.optString("mimeType", "unbekannt").take(32))
                        .put("http_format", item.optString("httpMimeType", "unbekannt").take(32))
                        .put("download_status", item.optString("downloadStatus", "").take(24))
                        .put("bytes", item.optLong("downloadedBytes", 0L))
                        .put("http_status", item.optInt("httpStatus", 0))
                        .put("status", item.optString("outcome"))
                        .put("fehlerart", item.optString("errorType").ifBlank { item.optString("skipCategory") }.take(32))
                        .put("fehlerklasse", item.optString("errorClass").take(64))
                        .put("fehler", (item.optString("error").ifBlank { item.optString("reason") } +
                            if (item.optString("causeChain").isNotBlank()) " | " + item.optString("causeChain") else "").take(260)))
                }
            }
            val imageNetworkDiagnostics = report.optJSONObject("networkDiagnostics")
                ?: runCatching { JSONObject(prefs.getString("network_diagnostics", "{}").orEmpty()) }.getOrElse { JSONObject() }
            val providerStats = report.optJSONObject("searchProviderDiagnostics") ?: JSONObject()
            val providerSummary = JSONArray().apply {
                val keys = providerStats.keys()
                while (keys.hasNext()) {
                    val provider = keys.next()
                    val stats = providerStats.optJSONObject(provider) ?: continue
                    put(provider + ":a" + stats.optInt("attempts", 0) +
                        "/r" + stats.optInt("results", 0) +
                        "/ok" + stats.optInt("success", 0) +
                        "/empty" + stats.optInt("empty", 0) +
                        "/err" + stats.optInt("error", 0) +
                        "/to" + stats.optInt("timeout", 0))
                }
            }
            var providerAttemptsTotal = 0
            var providerErrorsTotal = 0
            var providerTimeoutsTotal = 0
            val providerKeys = providerStats.keys()
            while (providerKeys.hasNext()) {
                val stats = providerStats.optJSONObject(providerKeys.next()) ?: continue
                providerAttemptsTotal += stats.optInt("attempts", 0)
                providerErrorsTotal += stats.optInt("error", 0)
                providerTimeoutsTotal += stats.optInt("timeout", 0)
            }
            val rightsStats = report.optJSONObject("imageRightsApiDiagnostics") ?: JSONObject()
            val rightsApiSummary = JSONObject()
            var rightsSuccess = 0
            var rightsEmpty = 0
            var rightsFailed = 0
            var rightsResults = 0
            val rightsEndpoints = JSONArray()
            val rightsLicenseDecisions = JSONObject()
            val rightsLicenseExamples = JSONArray()
            val rightsKeys = rightsStats.keys()
            while (rightsKeys.hasNext()) {
                val endpoint = rightsKeys.next()
                val stats = rightsStats.optJSONObject(endpoint) ?: continue
                val decisions = stats.optJSONObject("licenseDecisionCounts") ?: JSONObject()
                val decisionKeys = decisions.keys()
                while (decisionKeys.hasNext()) {
                    val decision = decisionKeys.next()
                    rightsLicenseDecisions.put(decision,
                        rightsLicenseDecisions.optInt(decision, 0) + decisions.optInt(decision, 0))
                }
                val examples = stats.optJSONArray("licenseExamples") ?: JSONArray()
                for (exampleIndex in 0 until examples.length()) {
                    if (rightsLicenseExamples.length() >= 6) break
                    examples.optJSONObject(exampleIndex)?.let { rightsLicenseExamples.put(it) }
                }
                val endpointStatus = stats.optString("status", "unknown")
                when (endpointStatus) {
                    "success" -> rightsSuccess++
                    "empty" -> rightsEmpty++
                    "failed" -> rightsFailed++
                }
                rightsResults += stats.optInt("resultCount", 0)
                if (rightsEndpoints.length() < 6) {
                    val host = runCatching { java.net.URI(endpoint).host }.getOrNull().orEmpty()
                    rightsEndpoints.put(host + ":" + endpointStatus +
                        "(" + stats.optInt("resultCount", 0) + ")" +
                        if (stats.optString("lastError").isNotBlank()) "!" else "")
                }
            }
            rightsApiSummary.put("endpoints", rightsStats.length())
                .put("success", rightsSuccess).put("empty", rightsEmpty)
                .put("failed", rightsFailed).put("results", rightsResults)
                .put("license_decisions", rightsLicenseDecisions)
                .put("license_examples", rightsLicenseExamples)
                .put("details", rightsEndpoints)
            val searchDiagnostics = if (isImage) JSONObject()
                .put("anbieter", report.optString("bootstrapSource", ""))
                .put("anbieter_statistik", providerSummary)
                .put("anbieter_versuche_gesamt", providerAttemptsTotal)
                .put("anbieter_fehler_gesamt", providerErrorsTotal)
                .put("anbieter_timeouts_gesamt", providerTimeoutsTotal)
                .put("suchanfrage", report.optString("bootstrapQuery", ""))
                .put("start_urls", report.optInt("bootstrapResultCount", 0))
                .put("suchvorgaenge", report.optInt("bootstrapHistoryCount", 0))
                .put("bootstrap_fehler", report.optString("bootstrapError", ""))
                .put("bootstrap_seite", report.optInt("bootstrapPage", -1))
                .put("seiten_versucht", report.optInt("discoveryPagesAttempted", 0))
                .put("seiten_abgerufen", report.optInt("discoveryPagesVisited", 0))
                .put("quellenherkunft", report.optJSONObject("candidateProvenance")?.let { provenance -> JSONObject()
                    .put("frische_seite", provenance.optInt("freshPageCandidates", 0))
                    .put("rechte_api", provenance.optInt("rightsApiCandidates", 0))
                    .put("katalog_cache", provenance.optInt("cachedCatalogCandidates", 0))
                    .put("wiederaufnahme", provenance.optInt("pendingResumeCandidates", 0))
                    .put("verschiedene_quellseiten", provenance.optInt("distinctSourcePages", 0))
                } ?: JSONObject())
                .put("neue_links", report.optInt("discoveryLinksQueued", 0))
                .put("frontier_offen", report.optInt("discoveryFrontierRemaining", 0))
                .put("bootstrap_erforderlich", report.optBoolean("discoveryBootstrapRequired", false))
                .put("gedrosselt", report.optBoolean("discoveryRateLimited", false))
                .put("fehler_gesamt", report.optInt("discoveryErrorCount", 0))
                .put("letzte_fehler", JSONArray().apply {
                    val errors = report.optJSONArray("discoveryErrors") ?: JSONArray()
                    for (index in 0 until minOf(errors.length(), 2)) put(errors.optString(index).take(100))
                })
                else JSONObject()
                .put("anbieter", lastProviderCycle.optString("bootstrapLastProvider", lastProviderCycle.optString("bootstrapSource", "")))
                .put("suchanfrage", lastProviderCycle.optString("bootstrapLastQuery", ""))
                .put("start_urls", lastProviderCycle.optInt("bootstrapResultCount", 0))
                .put("seiten_abgerufen", lastProviderCycle.optInt("fetchedCount", 0))
                .put("neue_links", lastProviderCycle.optInt("newLinksDiscovered", 0))
                .put("bootstrap_fehler", lastProviderCycle.optString("bootstrapError", "").ifBlank { lastSearch.optString("error", "") })
                .put("grund", lastProviderCycle.optString("noProgressReason", "").ifBlank { lastProviderCycle.optString("bootstrapError", "") })
                .put("unsupported_content_type", lastProviderCycle.optInt("unsupportedContentTypeCount", 0))
                .put("letzte_suche", JSONObject()
                    .put("anbieter", lastSearch.optString("provider", ""))
                    .put("suchanfrage", lastSearch.optString("query", ""))
                    .put("status", lastSearch.optString("status", ""))
                    .put("ergebnisse", lastSearch.optInt("resultCount", 0))
                    .put("fehler", lastSearch.optString("error", "")))
            val compactPayload = JSONObject()
                .put("schema", "zypher_compact_report_v1")
                .put("bereich", label)
                .put("status", prefs.getString("status", report.optString("status", "unbekannt")))
                .put("lauf_id", report.optString("runId", report.optString("run_id", prefs.getString("run_id", "") ?: "")))
                .put("laufzeit_sekunden", elapsed)
                .put("laufzeit_ziel_sekunden", report.optLong("targetDurationMs", unified.getLong("run_duration_ms", 0L)) / 1000L)
                .put("quellen_gefunden", found)
                .put("quellen_bilanziert", if (isImage) report.optInt("candidateOutcomesRecorded", 0) else JSONObject.NULL)
                .put("nicht_begonnen", if (isImage) report.optInt("notAttemptedSources", 0) else JSONObject.NULL)
                .put("nicht_klassifiziert", if (isImage) report.optInt("unclassifiedCandidateCount", 0) else JSONObject.NULL)
                .put("trainingsfaehige_quellen", if (isResearch) researchTrainingEligible else if (isImage) imageTrainingEligibleSources else JSONObject.NULL)
                .put("lizenzpruefung_offen", if (isResearch) researchLicenseReview else if (isImage) imageLicenseReviewOpen else JSONObject.NULL)
                .put("zusammenfassung_zu_kurz", if (isResearch) researchSummaryTooShort else JSONObject.NULL)
                .put("gelernt_oder_gespeichert", learned)
                .put("uebersprungen", skipped + if (isResearch) lastProviderCycle.optInt("unsupportedContentTypeCount", 0) else 0)
                .put("fehler", if (isResearch) maxOf(failed, researchErrors.length())
                    else if (isImage) maxOf(failed, report.optInt("discoveryErrorCount", 0)) else failed)
                .put("medientyp_ausgefiltert", if (isImage) report.optInt("discoveryMediaTypeSkipCount", 0) else JSONObject.NULL)
                .put("download_bytes", downloaded)
                .put("temp_dateien_geloescht", report.optInt("temporary_files_deleted", report.optInt("temporaryFilesDeleted", prefs.getInt("last_cleanup_files", 0))))
                .put("temp_bytes_freigegeben", report.optLong("temporary_bytes_freed", report.optLong("temporaryBytesFreed", prefs.getLong("last_cleanup_bytes", 0L))))
                .put("trainingsschritte_delta", if (isResearch) researchTraining.optLong("trainingStepsDelta", prefs.getLong("training_steps_delta", 0L)) else if (isImage) report.optLong("trainingStepsDelta", prefs.getLong("training_steps_delta", 0L)) else report.optLong("training_steps_delta", 0L))
                .put("trainingsbeispiele", if (isResearch) researchTraining.optInt("trainingExamplesCreated", prefs.getInt("training_examples_created", 0)) else if (isImage) learned else 0)
                .put("parameter_anzahl", if (isResearch) researchTraining.optInt("parameterCount", 0) else if (isImage) report.optInt("parameterCount", 0) else 0)
                .put("parameter_geaendert", if (isResearch) researchTraining.optInt("changedParameters", prefs.getInt("training_parameters_changed", 0)) else if (isImage) report.optInt("changedParametersMaxPerImage", 0) else 0)
                .put("loss_vorher", if (isResearch) researchTraining.opt("lossBefore") else if (isImage) report.opt("averageLossBefore") ?: JSONObject.NULL else JSONObject.NULL)
                .put("loss_nachher", if (isResearch) researchTraining.opt("lossAfter") else if (isImage) report.opt("averageLossAfter") ?: JSONObject.NULL else JSONObject.NULL)
                .put("checkpoint_sha256", if (isResearch) researchTraining.optString("checkpointSha256", prefs.getString("training_checkpoint_sha256", "") ?: "") else if (isImage) report.optString("checkpointFileSha256After", "") else "")
                .put("model_state_sha256", if (isImage) report.optString("modelSha256", "") else "")
                .put("checkpoint_reload_verifiziert", if (isResearch) researchTraining.optBoolean("checkpointReloadVerified", prefs.getBoolean("training_checkpoint_reload_verified", false)) else if (isImage) report.optBoolean("checkpointReloadVerified", false) else false)
                .put("letzter_fehler", (if (isImage) imageOutcomeItems.firstOrNull { it.optString("outcome") == "failed" }?.optString("error").orEmpty() else lastResearchError).ifBlank { prefs.getString("last_error", "") ?: "" }.take(200))
                .put("suchdiagnose", if (isResearch || isImage) searchDiagnostics else JSONObject.NULL)
                // Expose run-scoped API handoff counters near the report header so they
                // remain easy to find and are never hidden behind verbose endpoint history.
                .put("rechte_api_kandidatenpipeline", if (isImage)
                    report.optJSONObject("rightsApiCandidatePipeline") ?: JSONObject() else JSONObject.NULL)
                .put("bilddiagnose", if (isImage) JSONObject()
                    .put("mobile_daten_freigegeben", report.optBoolean("allowMobileData", prefs.getBoolean("allow_mobile_data", false)))
                    .put("netzwerk", imageNetworkDiagnostics)
                    .put("rechte_api", rightsApiSummary)
                    // Keep the current run's API-to-training handoff counters in the
                    // compact report; endpoint history alone can be stale and cumulative.
                    .put("rechte_api_kandidatenpipeline", report.optJSONObject("rightsApiCandidatePipeline") ?: JSONObject())
                    .put("entdeckungsfehler", JSONArray().apply {
                        val allErrors = report.optJSONArray("discoveryErrors") ?: JSONArray()
                        for (index in 0 until minOf(allErrors.length(), 2)) put(allErrors.optString(index).take(180))
                    })
                    .put("entdeckungsfehler_gesamt", report.optInt("discoveryErrorCount", (report.optJSONArray("discoveryErrors") ?: JSONArray()).length()))
                    .put("richtlinien_uebersprungen", report.optInt("policySkipCount", report.optInt("discoveryPolicySkipCount", (report.optJSONArray("discoveryPolicySkips") ?: JSONArray()).length())))
                    .put("skip_arten", if (imageItems.length() > 0) imageSkipReasonCounts else report.optJSONObject("skipReasonCounts") ?: JSONObject())
                    .put("fehler_arten", report.optJSONObject("failureTypeCounts") ?: JSONObject())
                    .put("lizenzpruefung_offen", imageLicenseReviewOpen)
                    .put("trainingsfaehige_quellen", imageTrainingEligibleSources)
                    .put("quellen_gesamt", report.optInt("candidatesFound", imageItems.length()))
                    .put("beispiele", imageSamples)
                    .put("trainingsschritte", report.optLong("trainingStepsAfter", report.optLong("trainingSteps", 0L)))
                    .put("checkpoint_schritte_vorher", report.optLong("trainingStepsBefore", 0L))
                    .put("checkpoint_schritte_nachher", report.optLong("trainingStepsAfter", report.optLong("trainingSteps", 0L)))
                    .put("checkpoint_sha256_vorher", report.optString("checkpointFileSha256Before", ""))
                    .put("checkpoint_sha256_nachher", report.optString("checkpointFileSha256After", ""))
                    .put("archive_dateien", report.optInt("archivesDownloaded", 0))
                    .put("archive_eintraege_geprueft", report.optInt("archiveEntriesInspected", 0))
                    .put("archive_bilder_extrahiert", report.optInt("archiveImagesExtracted", 0))
                    .put("archive_bilder_gelernt", report.optInt("archiveImagesTrained", 0))
                    .put("archive_bytes_entpackt", report.optLong("archiveImagesExtractedBytes", 0L))
                    .put("optimizer_updates", report.optLong("optimizerUpdates", 0L))
                    .put("parameter_anzahl", report.optInt("parameterCount", 0))
                    .put("parameter_geaendert_max_pro_bild", report.optInt("changedParametersMaxPerImage", 0))
                    .put("checkpoint_reload_verifiziert", report.optBoolean("checkpointReloadVerified", false))
                    else JSONObject.NULL)
            if (isImage) {
                val imageDiagnostics = compactPayload.optJSONObject("bilddiagnose")
                val network = imageDiagnostics?.optJSONObject("netzwerk")
                network?.remove("connectedNetworkInventory")
                var encoded = compactPayload.toString()
                val samples = imageDiagnostics?.optJSONArray("beispiele")
                val discoveryErrors = imageDiagnostics?.optJSONArray("entdeckungsfehler")
                while (encoded.length > 2400 && discoveryErrors != null && discoveryErrors.length() > 0) {
                    discoveryErrors.remove(discoveryErrors.length() - 1)
                    encoded = compactPayload.toString()
                }
                if (encoded.length > 2400 && imageDiagnostics != null) {
                    imageDiagnostics.put("netzwerk", JSONObject()
                        .put("allowMobileData", network?.optBoolean("allowMobileData", false) ?: false)
                        .put("activeWifi", network?.optBoolean("activeWifi", false) ?: false)
                        .put("activeCellular", network?.optBoolean("activeCellular", false) ?: false)
                        .put("activeValidated", network?.optBoolean("activeValidated", false) ?: false)
                        .put("allowed", network?.optBoolean("allowed", false) ?: false)
                        .put("reason", network?.optString("reason", "").orEmpty()))
                    encoded = compactPayload.toString()
                }
                if (encoded.length > 2400) {
                    val sample = imageDiagnostics?.optJSONArray("beispiele")?.optJSONObject(0)
                    sample?.let { it.put("fehler", it.optString("fehler").take(100)) }
                    encoded = compactPayload.toString()
                }
                if (encoded.length > 2400) imageDiagnostics?.remove("beispiele")
                encoded = compactPayload.toString()
                if (encoded.length > 2400 && imageDiagnostics != null) {
                    imageDiagnostics.put("skip_arten", JSONObject())
                    imageDiagnostics.put("entdeckungsfehler", JSONArray())
                    imageDiagnostics.put("letzte_fehler", JSONArray())
                    encoded = compactPayload.toString()
                }
                if (encoded.length > 2400) {
                    // Preserve actionable discovery and rights diagnostics even when the
                    // full report exceeds the clipboard contract. Keep only compact counters.
                    val compactProviders = JSONArray()
                    for (index in 0 until minOf(providerSummary.length(), 3)) {
                        compactProviders.put(providerSummary.optString(index).take(72))
                    }
                    val compactSearch = JSONObject()
                        .put("anbieter", report.optString("bootstrapSource").take(48))
                        .put("anbieter_statistik", compactProviders)
                        .put("anbieter_versuche_gesamt", providerAttemptsTotal)
                        .put("anbieter_fehler_gesamt", providerErrorsTotal)
                        .put("anbieter_timeouts_gesamt", providerTimeoutsTotal)
                        .put("suchvorgaenge", report.optInt("bootstrapHistoryCount", 0))
                        .put("seiten_versucht", report.optInt("discoveryPagesAttempted", 0))
                        .put("seiten_abgerufen", report.optInt("discoveryPagesVisited", 0))
                        .put("quellenherkunft", JSONObject()
                            .put("frische_seite", report.optJSONObject("candidateProvenance")?.optInt("freshPageCandidates", 0) ?: 0)
                            .put("rechte_api", report.optJSONObject("candidateProvenance")?.optInt("rightsApiCandidates", 0) ?: 0)
                            .put("katalog_cache", report.optJSONObject("candidateProvenance")?.optInt("cachedCatalogCandidates", 0) ?: 0)
                            .put("wiederaufnahme", report.optJSONObject("candidateProvenance")?.optInt("pendingResumeCandidates", 0) ?: 0))
                        .put("neue_links", report.optInt("discoveryLinksQueued", 0))
                        .put("fehler_gesamt", report.optInt("discoveryErrorCount", 0))
                    compactPayload.put("suchdiagnose", compactSearch)
                    compactPayload.put("bilddiagnose", JSONObject()
                        .put("rechte_api", JSONObject()
                            .put("endpoints", rightsStats.length())
                            .put("success", rightsSuccess)
                            .put("empty", rightsEmpty)
                            .put("failed", rightsFailed)
                            .put("results", rightsResults)
                            .put("license_decisions", rightsLicenseDecisions)
                            .put("license_examples", rightsLicenseExamples))
                        // Keep the handoff counters even in the size-reduced report.
                        // Otherwise the fallback silently removes the key diagnostics
                        // needed to locate API candidates lost before training.
                        .put("rechte_api_kandidatenpipeline",
                            report.optJSONObject("rightsApiCandidatePipeline") ?: JSONObject())
                        .put("lizenzpruefung_offen", imageLicenseReviewOpen)
                        .put("trainingsfaehige_quellen", imageTrainingEligibleSources)
                        .put("quellen_gesamt", report.optInt("candidatesFound", imageItems.length())))
                    encoded = compactPayload.toString()
                }
                // JSON must remain parseable. The fallback above removes verbose fields,
                // but slicing the serialized string here could silently cut off the
                // run-scoped handoff counters (or produce invalid JSON).
                return encoded
            }
            return compactPayload.toString(2)
        }

        fun imageSourceDetails(raw: String): String {
            val report = runCatching { JSONObject(raw) }.getOrElse { JSONObject() }
            val sourceItems = report.optJSONArray("items") ?: JSONArray()
            // Surface real failures first; discovery-level diagnostics are stored separately.
            val items = JSONArray().apply {
                val ordered = (0 until sourceItems.length()).mapNotNull { sourceItems.optJSONObject(it) }
                    .sortedBy { item ->
                        when (item.optString("outcome")) {
                            "failed" -> 0
                            "skipped" -> 1
                            "not_attempted" -> 2
                            "processed" -> 3
                            else -> 4
                        }
                    }
                ordered.forEach { put(it) }
            }
            val out = StringBuilder()
            out.append("BILDER LERNEN · QUELLEN- & FEHLERDETAILS\n")
            out.append("Quellen: ").append(report.optInt("candidatesFound", items.length()))
                .append(" · gelernt: ").append(report.optInt("imagesProcessed", 0))
                .append(" · übersprungen: ").append(report.optInt("imagesSkipped", 0))
                .append(" · Fehler: ").append(maxOf(report.optInt("imagesFailed", 0), report.optInt("discoveryErrorCount", 0)))
                .append(" · nicht begonnen: ").append(report.optInt("notAttemptedSources", 0))
                .append(" · unklassifiziert: ").append(report.optInt("unclassifiedCandidateCount", 0)).append("\n")
            val mediaTypeSkips = report.optJSONArray("discoveryMediaTypeSkips") ?: JSONArray()
            if (mediaTypeSkips.length() > 0) {
                out.append("Vor Download gefilterte Nicht-Bildmedien: ").append(report.optInt("discoveryMediaTypeSkipCount", mediaTypeSkips.length())).append("\n")
                for (index in 0 until minOf(mediaTypeSkips.length(), 6)) {
                    out.append("• ").append(mediaTypeSkips.optString(index).take(180)).append("\n")
                }
                if (mediaTypeSkips.length() > 6) out.append("… weitere gefilterte Medien stehen im lokalen Laufbericht.\n")
                out.append("\n")
            }
            val discoveryErrors = report.optJSONArray("discoveryErrors") ?: JSONArray()
            if (discoveryErrors.length() > 0) {
                out.append("Such-/Crawlerfehler: ").append(discoveryErrors.length()).append("\n")
                for (index in 0 until minOf(discoveryErrors.length(), 2)) {
                    out.append("• ").append(discoveryErrors.optString(index).take(220)).append("\n")
                }
                out.append("\n")
            }
            var included = 0
            for (index in 0 until items.length()) {
                val item = items.optJSONObject(index) ?: continue
                val outcome = item.optString("outcome", "unbekannt")
                val title = item.optString("title").ifBlank { "(ohne Titel)" }
                val source = item.optString("sourcePage").ifBlank { item.optString("mediaUrl") }
                val media = item.optString("finalMediaUrl").ifBlank { item.optString("mediaUrl") }
                val resolution = item.optString("resolution").ifBlank {
                    val width = item.optInt("width", 0)
                    val height = item.optInt("height", 0)
                    if (width > 0 && height > 0) "${width}x${height}" else "unbekannt"
                }
                val mime = item.optString("httpMimeType").ifBlank { item.optString("mimeType", "unbekannt") }
                val detail = when (outcome) {
                    "failed" -> {
                        val message = item.optString("error").ifBlank { item.optString("reason", "Unbekannter Fehler") }
                        val cause = item.optString("causeChain").take(180)
                        if (cause.isBlank()) message.take(420) else message.take(300) + " | Ursache: " + cause
                    }
                    "skipped" -> item.optString("reason").ifBlank { item.optString("skipCategory", "Übersprungen") }
                    "processed" -> "Erfolgreich gelernt"
                    else -> item.optString("reason", outcome)
                }
                val decoded = item.optString("decodedMediaUrl")
                val license = item.optString("license").ifBlank {
                    item.optString("licenseShortName")
                }.ifBlank { "nicht angegeben" }
                val licenseUrl = item.optString("licenseUrl")
                val licenseDecision = item.optString("licenseDecision")
                    .ifBlank { item.optString("licenseReviewStatus") }
                    .ifBlank { "nicht geprüft" }
                val usageTerms = item.optString("usageTerms")
                val duplicateContentStatus = item.optString("duplicateContentStatus")
                val previousTrainingRights = item.optJSONObject("previousTrainingRightsEvidence")
                val previousTrainingRightsSummary = previousTrainingRights?.let { evidence ->
                    evidence.optString("license").ifBlank { "Rechtehistorie nicht vorhanden" } +
                        evidence.optString("licenseUrl").takeIf { it.isNotBlank() }?.let { " · $it" }.orEmpty()
                }.orEmpty()
                val entry = "[$outcome] $title\nQuelle: $source\nBild: $media" +
                    (if (decoded.isNotBlank() && decoded != media) "\nZiel: $decoded" else "") +
                    "\nLizenz: $license · Entscheidung: $licenseDecision" +
                    (if (licenseUrl.isNotBlank()) "\nLizenznachweis: $licenseUrl" else "") +
                    (if (duplicateContentStatus.isNotBlank()) "\nDuplikatstatus: $duplicateContentStatus" else "") +
                    (if (previousTrainingRightsSummary.isNotBlank()) "\nRechte beim ursprünglichen Lernen: $previousTrainingRightsSummary" else "") +
                    (if (usageTerms.isNotBlank()) "\nNutzungsbedingungen: ${usageTerms.take(180)}" else "") +
                    "\nAuflösung: $resolution · MIME: $mime · Bytes: ${item.optLong("downloadedBytes", 0L)}\nDownload: ${item.optString("downloadStatus", "nicht gestartet")} · HTTP: ${item.optInt("httpStatus", 0)}\nKategorie: ${item.optString("errorType").ifBlank { item.optString("skipCategory", "-") }}\nDetails: $detail\n\n"
                if (out.length + entry.length > 2250) break
                out.append(entry)
                included++
            }
            if (included < items.length()) {
                out.append("… ").append(items.length() - included)
                    .append(" weitere Quelldatensätze bleiben vollständig im lokalen Laufbericht gespeichert.\n")
            }
            return out.toString().take(2400)
        }

        fun addLearningDetailsButton(container: LinearLayout, label: String, prefsName: String, reportKey: String) {
            container.addView(action("Quellen- & Fehlerdetails") {
                try {
                    val prefs = getSharedPreferences(prefsName, MODE_PRIVATE)
                    val raw = prefs.getString(reportKey, "").orEmpty()
                    val reportPath = prefs.getString("latest_report_path", "").orEmpty()
                    val fullReport = if (prefsName == "zypher_autonomous_image_training" &&
                        reportPath.isNotBlank() && java.io.File(reportPath).isFile) {
                        java.io.File(reportPath).readText(Charsets.UTF_8)
                    } else raw.ifBlank { "{}" }
                    // Details show per-source provenance and outcomes, not the compact completion summary.
                    val details = if (prefsName == "zypher_autonomous_image_training") {
                        imageSourceDetails(fullReport)
                    } else compactLearningReport(label, prefsName, fullReport)
                    val reportView = TextView(this).apply {
                        text = details
                        textSize = 12f
                        setTextIsSelectable(true)
                        setPadding(dp(16), dp(12), dp(16), dp(12))
                        autoLinkMask = android.text.util.Linkify.WEB_URLS
                    }
                    val scroll = ScrollView(this).apply { addView(reportView) }
                    AlertDialog.Builder(this)
                        .setTitle(label + " · Quellen- & Fehlerdetails")
                        .setView(scroll)
                        .setNeutralButton("Details kopieren") { _, _ ->
                            val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                            clipboard.setPrimaryClip(android.content.ClipData.newPlainText("Zypher " + label + " Quellen- und Fehlerdetails", details))
                            Toast.makeText(this, "Quelldetails kopiert (max. 2.400 Zeichen).", Toast.LENGTH_SHORT).show()
                        }
                        .setPositiveButton("Schließen", null)
                        .show()
                } catch (failure: Throwable) {
                    Toast.makeText(this, "Details konnten nicht geöffnet werden: ${failure.message ?: failure.javaClass.simpleName}", Toast.LENGTH_LONG).show()
                }
            })
        }

        fun addLearningReportCopyButton(container: LinearLayout, label: String, prefsName: String, reportKey: String) {
            container.addView(action("Abschlussbericht kopieren") {
                try {
                    val prefs = getSharedPreferences(prefsName, MODE_PRIVATE)
                    val raw = prefs.getString(reportKey, "").orEmpty()
                    // Build the compact v1 report from this worker's own persisted state.
                    // An empty raw payload is still useful for reporting a not-yet-run area.
                    val compactReport = compactLearningReport(label, prefsName, raw.ifBlank { "{}" })
                    val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                    clipboard.setPrimaryClip(
                        android.content.ClipData.newPlainText("Zypher " + label + " Abschlussbericht", compactReport)
                    )
                    Toast.makeText(this, "Kompakter Abschlussbericht kopiert.", Toast.LENGTH_SHORT).show()
                } catch (failure: Throwable) {
                    Toast.makeText(this, "Abschlussbericht konnte nicht kopiert werden: ${failure.message ?: failure.javaClass.simpleName}", Toast.LENGTH_LONG).show()
                }
            })
        }

        fun hasActiveUnifiedRun(): Boolean {
            val state = getSharedPreferences(UnifiedAutonomousTrainingCoordinator.PREFS, MODE_PRIVATE)
                .getString("status", "idle") ?: "idle"
            return state in setOf("starting", "running", "cancelling", "stopping")
        }

        fun startLearningWorker(runVideo: Boolean, runResearch: Boolean, runImages: Boolean) {
            if (hasActiveUnifiedRun()) {
                Toast.makeText(this, "Bitte erst den laufenden Bereich abschließen oder abbrechen.", Toast.LENGTH_LONG).show()
                return
            }
            val dialogContent = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(24), dp(8), dp(24), 0)
            }
            var selectedMinutes = 5
            val durationLabel = TextView(this).apply {
                text = "Laufzeit: 5 Minuten"
                textSize = 15f
                setPadding(0, dp(8), 0, dp(4))
            }
            val durationSlider = android.widget.SeekBar(this).apply {
                max = 355
                progress = 0
                setOnSeekBarChangeListener(object : android.widget.SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(seekBar: android.widget.SeekBar?, progress: Int, fromUser: Boolean) {
                        selectedMinutes = 5 + progress
                        durationLabel.text = if (selectedMinutes < 60) "Laufzeit: $selectedMinutes Minuten"
                            else "Laufzeit: ${selectedMinutes / 60} Std. ${selectedMinutes % 60} Min."
                    }
                    override fun onStartTrackingTouch(seekBar: android.widget.SeekBar?) = Unit
                    override fun onStopTrackingTouch(seekBar: android.widget.SeekBar?) = Unit
                })
            }
            val wifiOption = android.widget.RadioButton(this).apply {
                id = View.generateViewId()
                text = "WLAN"
                isChecked = true
            }
            val mobileOption = android.widget.RadioButton(this).apply {
                id = View.generateViewId()
                text = "Mobile Daten erlauben"
            }
            val networkChoices = android.widget.RadioGroup(this).apply {
                orientation = android.widget.RadioGroup.VERTICAL
                addView(wifiOption)
                addView(mobileOption)
                check(wifiOption.id)
            }
            dialogContent.addView(durationLabel)
            dialogContent.addView(durationSlider)
            dialogContent.addView(networkChoices)
            val dialog = AlertDialog.Builder(this)
                .setTitle("Lernlauf starten")
                .setView(dialogContent)
                .setNegativeButton("Abbrechen", null)
                .setPositiveButton("Starten", null)
                .create()
            dialog.setOnShowListener {
                dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                    if (hasActiveUnifiedRun()) {
                        Toast.makeText(this, "Ein anderer Trainingsbereich läuft bereits.", Toast.LENGTH_LONG).show()
                        return@setOnClickListener
                    }
                    val startResult = runCatching {
                        NightRunCoordinator.startManual(
                            this, selectedMinutes.toLong() * 60_000L,
                            networkChoices.checkedRadioButtonId == mobileOption.id,
                            runVideo = runVideo, runResearch = runResearch, runImages = runImages
                        )
                    }
                    val error = startResult.getOrElse { failure ->
                        Toast.makeText(this, "Start fehlgeschlagen: ${failure.message ?: failure.javaClass.simpleName}", Toast.LENGTH_LONG).show()
                        return@setOnClickListener
                    }
                    if (error == null) {
                        startTrainingStatusPolling()
                        refreshOnDeviceStatus()
                        Toast.makeText(this, "Lernlauf gestartet.", Toast.LENGTH_SHORT).show()
                        dialog.dismiss()
                    } else {
                        Toast.makeText(this, error, Toast.LENGTH_LONG).show()
                    }
                }
            }
            dialog.show()
        }

        fun addLearningButton(
            container: LinearLayout,
            label: String,
            prefsName: String,
            reportKey: String,
            runVideo: Boolean,
            runResearch: Boolean,
            runImages: Boolean
        ) {
            container.addView(action("Lauf starten") {
                try {
                    val prefs = getSharedPreferences(prefsName, MODE_PRIVATE)
                    val state = prefs.getString("status", "idle") ?: "idle"
                    if (state in setOf("starting", "running", "cancelling", "stopping")) {
                        Toast.makeText(this, "Dieser Lernbereich läuft bereits.", Toast.LENGTH_SHORT).show()
                        return@action
                    }
                    startLearningWorker(runVideo, runResearch, runImages)
                } catch (failure: Throwable) {
                    Toast.makeText(this, "Lernlauf konnte nicht gestartet werden: ${failure.message ?: failure.javaClass.simpleName}", Toast.LENGTH_LONG).show()
                }
            })
        }

        addLearningDetailsButton(trainingTabPages["research"]!!, "KI-Forschung", "zypher_research_runs", "latest_report")
        addLearningDetailsButton(trainingTabPages["images"]!!, "Bilder lernen", "zypher_autonomous_image_training", "latest_report")
        addLearningDetailsButton(trainingTabPages["video"]!!, "Video lernen", "zypher_ondevice_training", "autonomous_training_latest_report")
        addLearningReportCopyButton(trainingTabPages["research"]!!, "KI-Forschung", "zypher_research_runs", "latest_report")
        addLearningReportCopyButton(trainingTabPages["images"]!!, "Bilder lernen", "zypher_autonomous_image_training", "latest_report")
        addLearningReportCopyButton(trainingTabPages["video"]!!, "Video lernen", "zypher_ondevice_training", "autonomous_training_latest_report")
        addLearningButton(trainingTabPages["research"]!!, "KI-Forschung", "zypher_research_runs", "latest_report",
            runVideo = false, runResearch = true, runImages = false)
        addLearningButton(trainingTabPages["images"]!!, "Bilder lernen", "zypher_autonomous_image_training", "latest_report",
            runVideo = false, runResearch = false, runImages = true)
        addLearningButton(trainingTabPages["video"]!!, "Video lernen", "zypher_ondevice_training", "autonomous_training_latest_report",
            runVideo = true, runResearch = false, runImages = false)

        refreshOnDeviceStatus()
        refreshTemporaryStorageUi()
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
            clipboard.setPrimaryClip(android.content.ClipData.newPlainText("Zypher Core ${BuildConfig.CORE_VERSION}", lastReport))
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
                clipData = android.content.ClipData.newUri(contentResolver, "Zypher Core ${BuildConfig.CORE_VERSION} ETDump", uri)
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
        statusIoExecutor.shutdownNow()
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
        require(vectors.length() == 5) { "Core ${BuildConfig.CORE_VERSION} benötigt exakt fünf gemeinsame Testvektoren." }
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
            .put("appVersion", BuildConfig.VERSION_NAME).put("coreVersion", BuildConfig.CORE_VERSION)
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
            .put("error", error.message ?: "Unknown Core ${BuildConfig.CORE_VERSION} Vulkan inference error")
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
            .put("coreVersion", BuildConfig.CORE_VERSION)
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
