package studio.zypher.rendernode

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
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
            stopRequested.set(true)
            getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                .putString("status", "stopping")
                .putString("message", "Abbruch angefordert · Teilbericht wird gespeichert.")
                .apply()
            updateNotification("Forschung wird beendet", "Teilbericht wird nach Abschluss der aktuellen Anfrage gespeichert.", 99)
            if (!running) {
                val runPrefs = getSharedPreferences(PREFS, MODE_PRIVATE)
                runPrefs.edit().putString("status", "stopped_partial")
                    .putInt("progress", 0)
                    .putString("message", "Kein aktiver Forschungsworker; Abbruchsignal abgeschlossen.")
                    .putLong("finished_at", System.currentTimeMillis()).apply()
                val combinedPrefs = getSharedPreferences("zypher_ondevice_training", MODE_PRIVATE)
                if (combinedPrefs.getString("status", "") == "cancelling") {
                    combinedPrefs.edit().putString("status", "paused")
                        .putString("title", "Autonomes Gesamttraining gestoppt")
                        .putString("message", "Beide Worker sind beendet; bestätigte Modell-Checkpoints bleiben erhalten.")
                        .putInt("progress", 0)
                        .putLong("run_finished_elapsed_ms", android.os.SystemClock.elapsedRealtime())
                        .apply()
                }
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
            val runPrefs = getSharedPreferences(PREFS, MODE_PRIVATE)
            runPrefs.edit().putString("status", "running").putInt("progress", 0)
                .putString("message", "Öffentliche KI-Forschung gestartet.")
                .putBoolean("nightly", nightly).apply()
            worker.execute {
                val result = runCatching {
                    ResearchEngine.runTimed(
                        applicationContext, filesDir, duration, { stopRequested.get() },
                        if (nightly) "night-internal" else "reports"
                    ) { message, progress ->
                        runPrefs.edit().putInt("progress", progress).putString("message", message).apply()
                        updateNotification("Öffentliche KI-Forschung", message, progress)
                    }
                }
                result.onSuccess { report ->
                    val finalStatus = report.optString("status")
                    val wasStopped = finalStatus.startsWith("stopped") || finalStatus.startsWith("interrupted")
                    runPrefs.edit().putString("status", finalStatus)
                        .putInt("progress", if (wasStopped) 0 else 100)
                        .putString("message", "Forschung $finalStatus · ${report.optInt("sourcesFound")} Quellen · Teil-/Abschlussbericht gespeichert.")
                        .putString("latest_report_path", report.optJSONObject("persistence")?.optString("reportPath") ?: "")
                        .putLong("finished_at", System.currentTimeMillis()).apply()
                    val combinedPrefs = getSharedPreferences("zypher_ondevice_training", MODE_PRIVATE)
                    val combinedState = combinedPrefs.getString("status", "") ?: ""
                    if (wasStopped && combinedState == "cancelling") {
                        combinedPrefs.edit().putString("status", "paused")
                            .putString("title", "Autonomes Gesamttraining gestoppt")
                            .putString("message", "Forschungsworker beendet; bestätigte Modell-Checkpoints bleiben erhalten.")
                            .putInt("progress", 0)
                            .putLong("run_finished_elapsed_ms", android.os.SystemClock.elapsedRealtime())
                            .apply()
                    } else if (!wasStopped && combinedState in listOf("completed", "paused")) {
                        combinedPrefs.edit().putString("status", "completed")
                            .putString("title", "Autonomes Gesamttraining abgeschlossen")
                            .putString("message", "Video-Lernlauf und KI-Forschung abgeschlossen. Abschlussbericht ist verfügbar.")
                            .putInt("progress", 100)
                            .putLong("run_finished_elapsed_ms", android.os.SystemClock.elapsedRealtime())
                            .apply()
                    }
                }.onFailure { error ->
                    persistFailure(error)
                    runPrefs.edit().putString("status", "failed_partial")
                        .putInt("progress", 0)
                        .putString("message", error.message ?: error.javaClass.simpleName)
                        .putLong("finished_at", System.currentTimeMillis()).apply()
                    val combinedPrefs = getSharedPreferences("zypher_ondevice_training", MODE_PRIVATE)
                    if (combinedPrefs.getString("status", "") == "cancelling") {
                        combinedPrefs.edit().putString("status", "paused")
                            .putString("title", "Autonomes Gesamttraining gestoppt")
                            .putString("message", "Forschungsworker beendet; Teilbericht wurde gesichert.")
                            .putInt("progress", 0)
                            .putLong("run_finished_elapsed_ms", android.os.SystemClock.elapsedRealtime())
                            .apply()
                    }
                }
                running = false
                stopSelf(startId)
            }
        }
        return START_NOT_STICKY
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
        private const val CHANNEL_ID = "zypher_public_research"
        private const val PREFS = "zypher_research_runs"
        private const val NOTIFICATION_ID = 49200
    }
}
