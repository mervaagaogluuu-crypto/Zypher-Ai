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

class BenchmarkKeepAliveService : Service() {
    private var wakeLock: PowerManager.WakeLock? = null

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
        if (intent?.action == ACTION_STOP) {
            BenchmarkControl.stopRequested = true
            updateProgress(this, "Abbruch angefordert", "Der Test wird sicher beendet …", 0)
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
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
