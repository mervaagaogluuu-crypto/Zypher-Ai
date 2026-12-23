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
import android.os.SystemClock
import org.json.JSONObject
import java.util.concurrent.Executors

class BenchmarkKeepAliveService : Service() {
    private var wakeLock: PowerManager.WakeLock? = null
    private val worker = Executors.newSingleThreadExecutor()
    @Volatile private var running = false

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel(this)
        val power = getSystemService(POWER_SERVICE) as PowerManager
        wakeLock = power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "ZypherRenderNode:Core006Verification").apply {
            setReferenceCounted(false)
            acquire(10L * 60L * 1000L)
        }
        startForeground(NOTIFICATION_ID, buildNotification(this, "Core 0.06 wird vorbereitet", "Diagnose startet …", 0))
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                updateProgress(this, "Benchmark wird beendet", "Der isolierte native Testprozess wird hart beendet …", 0)
                // Module.load() may block inside native code and ignore cooperative cancellation.
                // This service runs in :benchmark, so killing this PID cannot terminate MainActivity.
                android.os.Process.killProcess(android.os.Process.myPid())
            }
            ACTION_START, ACTION_START_SOAK -> if (!running) {
                running = true
                BenchmarkControl.stopRequested = false
                // Publish a positive start acknowledgement before native model loading.
                updateProgress(this, "Core 0.06 Test gestartet", "Benchmark-Prozess aktiv · Initialisiere Test …", 1)
                sendBroadcast(Intent(ACTION_PROGRESS).setPackage(packageName)
                    .putExtra("phase", "Benchmark-Prozess gestartet · Initialisiere Test …")
                    .putExtra("percent", 1).putExtra("pid", android.os.Process.myPid()))
                val soakMode = intent.action == ACTION_START_SOAK
                worker.execute {
                    val progress: (String, Int) -> Unit = { phase, percent ->
                            val elapsed = SystemClock.elapsedRealtime() / 1000L
                            val detail = percent.toString() + " % · Laufzeit " + elapsed + " Sek."
                            updateProgress(this, phase, detail, percent)
                            sendBroadcast(Intent(ACTION_PROGRESS).setPackage(packageName)
                                .putExtra("phase", phase).putExtra("percent", percent).putExtra("pid", android.os.Process.myPid()))
                        }
                    val report = try {
                        if (soakMode) runCore006VulkanSoakTest(applicationContext, progress) { BenchmarkControl.stopRequested }
                        else runCore006VulkanComparisonTest(applicationContext, progress) { BenchmarkControl.stopRequested }
                    } catch (error: Throwable) {
                        // Never leave the Activity with only its default "not executed" label
                        // when the worker fails before the benchmark function can build a report.
                        JSONObject()
                            .put("test", "zypher-core-006-cpu-vulkan-model-inference")
                            .put("status", "failed_before_result")
                            .put("errorType", error.javaClass.simpleName)
                            .put("error", error.message ?: "Benchmark worker failed before producing a result")
                            .put("gpuDelegateExecutionConfirmed", false)
                    }
                    sendBroadcast(Intent(ACTION_RESULT).setPackage(packageName)
                        .putExtra("report", report.toString()))
                    running = false
                    stopSelf(startId)
                }
            } else {
                sendBroadcast(Intent(ACTION_PROGRESS).setPackage(packageName)
                    .putExtra("phase", "Core-0.06-Test läuft bereits.")
                    .putExtra("percent", 1).putExtra("pid", android.os.Process.myPid()))
            }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        worker.shutdownNow()
        wakeLock?.let { if (it.isHeld) it.release() }
        wakeLock = null
        stopForeground(STOP_FOREGROUND_REMOVE)
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        private const val CHANNEL_ID = "zypher_core006_verification"
        private const val NOTIFICATION_ID = 47007
        private const val ACTION_STOP = "studio.zypher.rendernode.action.STOP_TEST"
        private const val ACTION_START = "studio.zypher.rendernode.action.START_TEST"
        private const val ACTION_START_SOAK = "studio.zypher.rendernode.action.START_SOAK_TEST"
        private const val ACTION_PROGRESS = "studio.zypher.rendernode.action.BENCHMARK_PROGRESS"
        private const val ACTION_RESULT = "studio.zypher.rendernode.action.BENCHMARK_RESULT"

        fun updateProgress(context: Context, title: String, detail: String, progress: Int) {
            createNotificationChannel(context)
            val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            manager.notify(NOTIFICATION_ID, buildNotification(context, title, detail, progress.coerceIn(0, 100)))
        }

        private fun createNotificationChannel(context: Context) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val channel = NotificationChannel(CHANNEL_ID, "Zypher AI Teststatus", NotificationManager.IMPORTANCE_LOW).apply {
                    description = "Fortschritt und Restzeit der Core-0.06-Diagnose."
                    setShowBadge(false)
                }
                (context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).createNotificationChannel(channel)
            }
        }

        private fun buildNotification(context: Context, title: String, detail: String, progress: Int): Notification {
            val openIntent = PendingIntent.getActivity(
                context, 47007, Intent(context, MainActivity::class.java).apply {
                    flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
                }, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val stopIntent = PendingIntent.getService(
                context, 47008, Intent(context, BenchmarkKeepAliveService::class.java).setAction(ACTION_STOP),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) Notification.Builder(context, CHANNEL_ID)
                else Notification.Builder(context)
            return builder
                .setSmallIcon(android.R.drawable.stat_sys_download)
                .setContentTitle("Zypher AI · $title")
                .setContentText(detail)
                .setStyle(Notification.BigTextStyle().bigText(detail))
                .setContentIntent(openIntent)
                .setProgress(100, progress, false)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setCategory(Notification.CATEGORY_SERVICE)
                .addAction(Notification.Action.Builder(android.R.drawable.ic_media_pause, "Test stoppen", stopIntent).build())
                .build()
        }
    }
}
