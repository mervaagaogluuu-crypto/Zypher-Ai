package studio.zypher.rendernode

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import org.json.JSONObject
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/** Foreground owner for long-running public metadata research. */
class ResearchRunService : Service() {
    private val stopRequested = AtomicBoolean(false)
    private val worker = Executors.newSingleThreadExecutor()
    @Volatile private var running = false
    private var wakeLock: PowerManager.WakeLock? = null

    override fun onCreate() {
        super.onCreate()
        createChannel()
        wakeLock = (getSystemService(POWER_SERVICE) as PowerManager)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "ZypherAI:PublicResearch").apply {
                setReferenceCounted(false)
                acquire(6L * 60L * 60L * 1000L + 60_000L)
            }
        startForeground(NOTIFICATION_ID, notification("Öffentliche KI-Forschung", "Wird vorbereitet …", 0))
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            // Ignore a delayed stop for an earlier run so it cannot shut down the
            // executor or mark a newly started research run as stopped.
            val requestedStopRunId = intent.getStringExtra(EXTRA_RUN_ID)
            val currentRunId = getSharedPreferences(PREFS, MODE_PRIVATE).getString("run_id", "").orEmpty()
            if (!requestedStopRunId.isNullOrBlank() && requestedStopRunId != currentRunId) {
                if (!running) {
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    stopSelf(startId)
                }
                return START_NOT_STICKY
            }
            stopRequested.set(true)
            ResearchEngine.cancelActiveRequests()
            PublicWebMediaCatalog.cancelActiveRequests()
            worker.shutdownNow()
            getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                .putString("status", "stopping")
                .putString("message", "Abbruch angefordert · Teilbericht wird gespeichert.")
                .apply()
            updateNotification("Forschung wird beendet", "Teilbericht wird nach Abschluss der aktuellen Anfrage gespeichert.", 99)
            if (!running) {
                val runId = getSharedPreferences(PREFS, MODE_PRIVATE).getString("run_id", "").orEmpty()
                getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                    .putString("status", "stopped_partial").putInt("progress", 0)
                    .putString("message", "Forschung gestoppt · vorhandener Teilbericht bleibt erhalten.")
                    .putLong("finished_at", System.currentTimeMillis()).apply()
                if (runId.isNotBlank()) UnifiedAutonomousTrainingCoordinator.tryFinalizeManual(this, runId)
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf(startId)
            }
            return START_NOT_STICKY
        }
        if (!running) {
            running = true
            stopRequested.set(false)
            val duration = intent?.getLongExtra(EXTRA_DURATION_MS, 5L * 60_000L)
                ?: 5L * 60_000L
            val nightly = intent?.getBooleanExtra(EXTRA_NIGHT_RUN, false) ?: false
            val allowMobileData = intent?.getBooleanExtra(EXTRA_ALLOW_MOBILE_DATA, false) ?: false
            val runId = intent?.getStringExtra(EXTRA_RUN_ID).orEmpty()
            val runPrefs = getSharedPreferences(PREFS, MODE_PRIVATE)
            val runStartedElapsed = android.os.SystemClock.elapsedRealtime()
            val researchTrainingStepsBase = TrainingStepLedger.read(filesDir).research ?: -1L
            runPrefs.edit().putString("run_id", runId).putString("status", "running").putInt("progress", 0)
                .putLong("run_started_elapsed_ms", runStartedElapsed).putLong("run_finished_elapsed_ms", 0L)
                .putString("message", "Öffentliche KI-Forschung gestartet.")
                .putString("latest_report_path", "")
                .putString("latest_report", "")
                .putInt("sources_found", 0).putInt("sources_reviewed", 0).putInt("sources_rejected", 0)
                .putInt("training_examples_created", 0).putLong("training_steps_delta", 0L)
                .putLong("training_steps_base", researchTrainingStepsBase)
                .putInt("training_parameters_changed", 0).putString("training_checkpoint_sha256", "")
                .putBoolean("training_checkpoint_reload_verified", false)
                .putLong("downloaded_bytes", 0L)
                .putBoolean("nightly", nightly).apply()
            worker.execute {
                val result = runCatching {
                    check(networkAllowed(allowMobileData)) {
                        "KI-Forschung benötigt WLAN oder eine ausdrücklich erlaubte mobile Datenverbindung."
                    }
                    ResearchEngine.runTimed(
                        applicationContext, filesDir, duration, { stopRequested.get() },
                        if (nightly) "night-internal" else "reports",
                        runId = runId
                    ) { message, progress, downloadedBytes ->
                        val reviewedFiles = Regex("(\\d+) Dateien geprüft").find(message)?.groupValues?.getOrNull(1)?.toIntOrNull()
                        val progressEditor = runPrefs.edit().putInt("progress", progress).putString("message", message).putLong("downloaded_bytes", downloadedBytes)
                        if (reviewedFiles != null) progressEditor.putInt("sources_reviewed", reviewedFiles)
                        val trainingProgress = Regex("KI-Forschung trainiert: (\\d+) Beispiele · (\\d+) Trainingsschritte · (\\d+) Parameter verändert").find(message)
                        if (trainingProgress != null) {
                            progressEditor
                                .putInt("training_examples_created", trainingProgress.groupValues[1].toIntOrNull() ?: 0)
                                .putLong("training_steps_delta", trainingProgress.groupValues[2].toLongOrNull() ?: 0L)
                                .putInt("training_parameters_changed", trainingProgress.groupValues[3].toIntOrNull() ?: 0)
                        }
                        progressEditor.apply()
                        if (runId.isNotBlank()) UnifiedAutonomousTrainingCoordinator.updatePhase(applicationContext, "KI-Forschung: $message")
                        updateNotification("Öffentliche KI-Forschung", message, progress)
                    }
                }
                result.onSuccess { report ->
                    runPrefs.edit().putString("status", report.optString("status"))
                        .putInt("progress", 100)
                        .putInt("sources_found", report.optInt("sourcesFound", 0))
                        .putInt("sources_reviewed", report.optInt("sourcesReviewed", 0))
                        .putInt("sources_rejected", report.optInt("sourcesRejected", 0))
                        .putInt("sources_already_known", report.optInt("sourcesAlreadyKnown", 0))
                        .putInt("sources_requiring_license_review", report.optInt("sourcesRequiringLicenseReview", 0))
                        .putLong("knowledge_records_saved", report.optLong("knowledgeRecordsSaved", 0L))
                        .putInt("training_examples_created", report.optJSONObject("researchTraining")?.optInt("trainingExamplesCreated", 0) ?: 0)
                        .putLong("training_steps_delta", report.optJSONObject("researchTraining")?.optLong("trainingStepsDelta", 0L) ?: 0L)
                        .putInt("training_parameters_changed", report.optJSONObject("researchTraining")?.optInt("changedParameters", 0) ?: 0)
                        .putString("training_checkpoint_sha256", report.optJSONObject("researchTraining")?.optString("checkpointSha256").orEmpty())
                        .putBoolean("training_checkpoint_reload_verified", report.optJSONObject("researchTraining")?.optBoolean("checkpointReloadVerified", false) ?: false)
                        .putString("message", "Forschung ${report.optString("status")} · ${report.optInt("sourcesFound")} Quellen · Bericht gespeichert.")
                        .putString("latest_report_path", report.optJSONObject("persistence")?.optString("reportPath") ?: "")
                        .putString("latest_report", report.toString())
                        .putLong("finished_at", System.currentTimeMillis()).apply()
                }.onFailure { error ->
                    persistFailure(error)
                    runPrefs.edit().putString("status", "failed_partial")
                        .putString("message", "Forschung wurde durch einen internen Fehler beendet. Details stehen im Abschlussbericht.")
                        .putLong("finished_at", System.currentTimeMillis()).apply()
                }
                runPrefs.edit().putLong("run_finished_elapsed_ms", android.os.SystemClock.elapsedRealtime()).apply()
                running = false
                if (runId.isNotBlank() && !nightly) UnifiedAutonomousTrainingCoordinator.tryFinalizeManual(this, runId)
                stopSelf(startId)
            }
        }
        return START_NOT_STICKY
    }

    private fun networkAllowed(allowMobileData: Boolean): Boolean {
        val manager = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val network = manager.activeNetwork ?: return false
        val capabilities = manager.getNetworkCapabilities(network) ?: return false
        return capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
            (allowMobileData && capabilities.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR))
    }

    private fun persistFailure(error: Throwable) {
        val directory = java.io.File(filesDir, "zypher-research/reports").apply { mkdirs() }
        val file = java.io.File(directory, "research-service-failure-${System.currentTimeMillis()}.json")
        val report = JSONObject()
            .put("status", "failed_partial")
            .put("errorType", error.javaClass.simpleName)
            .put("error", error.message ?: "Research service failed")
            .put("runEndedAtEpochMs", System.currentTimeMillis())
            .put("persistence", "failure report saved")
        runCatching { file.writeText(report.toString(2)) }
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(CHANNEL_ID, "Zypher AI Forschung", NotificationManager.IMPORTANCE_LOW)
            channel.description = "Fortschritt und Abbruch der öffentlichen KI-Forschung."
            (getSystemService(NOTIFICATION_SERVICE) as NotificationManager).createNotificationChannel(channel)
        }
    }

    private fun notification(title: String, detail: String, progress: Int): Notification {
        val stopIntent = PendingIntent.getService(
            this, 49201, Intent(this, ResearchRunService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) Notification.Builder(this, CHANNEL_ID)
            else Notification.Builder(this)
        return builder.setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle("Zypher AI · $title")
            .setContentText(detail)
            .setStyle(Notification.BigTextStyle().bigText(detail))
            .setProgress(100, progress.coerceIn(0, 100), false)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .addAction(Notification.Action.Builder(android.R.drawable.ic_media_pause, "Forschung stoppen", stopIntent).build())
            .build()
    }

    private fun updateNotification(title: String, detail: String, progress: Int) {
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        manager.notify(NOTIFICATION_ID, notification(title, detail, progress))
    }

    override fun onDestroy() {
        stopRequested.set(true)
        ResearchEngine.cancelActiveRequests()
        worker.shutdownNow()
        wakeLock?.let { if (it.isHeld) it.release() }
        wakeLock = null
        stopForeground(STOP_FOREGROUND_REMOVE)
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        const val ACTION_START = "studio.zypher.rendernode.action.START_RESEARCH"
        const val ACTION_STOP = "studio.zypher.rendernode.action.STOP_RESEARCH"
        const val EXTRA_DURATION_MS = "research_duration_ms"
        const val EXTRA_NIGHT_RUN = "research_night_run"
        const val EXTRA_RUN_ID = "research_run_id"
        const val EXTRA_ALLOW_MOBILE_DATA = "research_allow_mobile_data"
        private const val CHANNEL_ID = "zypher_public_research"
        private const val PREFS = "zypher_research_runs"
        private const val NOTIFICATION_ID = 49200
    }
}
