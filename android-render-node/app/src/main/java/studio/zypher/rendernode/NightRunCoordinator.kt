package studio.zypher.rendernode

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.time.Duration
import java.time.ZoneId
import java.time.ZonedDateTime

/**
 * Default-on daily shared window. Android idle/OEM policies can delay inexact alarms;
 * every run records actual start/end and the 06:05 finalizer marks missing results partial.
 */
object NightRunCoordinator {
    private const val PREFS = "zypher_night_run"
    private const val ACTION_START = "studio.zypher.rendernode.action.NIGHT_START"
    private const val ACTION_FINISH = "studio.zypher.rendernode.action.NIGHT_FINISH"
    private const val START_REQUEST = 49210
    private const val FINISH_REQUEST = 49211
    private val zone: ZoneId = ZoneId.of("Europe/Berlin")

    fun schedule(context: Context, startIfInWindow: Boolean = false) {
        // Legacy scheduled alarms are explicitly cancelled. Learning is user-started only.
        val alarms = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        listOf(ACTION_START to START_REQUEST, ACTION_FINISH to FINISH_REQUEST).forEach { (action, request) ->
            val pending = PendingIntent.getBroadcast(
                context, request, Intent(context, NightRunAlarmReceiver::class.java).setAction(action),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            alarms.cancel(pending)
            pending.cancel()
        }
    }

    /**
     * Starts both autonomous tasks on demand for up to six hours. These are manual runs:
     * they deliberately do not carry the NIGHT_RUN flag, so each service writes its own report.
     */
    fun startManual(context: Context): String? =
        startManual(context, 6L * 60L * 60L * 1000L, allowMobileData = false)

    fun startManual(context: Context, requestedDurationMs: Long, allowMobileData: Boolean,
        runVideo: Boolean = true, runResearch: Boolean = true, runImages: Boolean = true): String? {
        val requestedDuration = requestedDurationMs.coerceIn(5L * 60_000L, 6L * 60L * 60L * 1000L)
        val duration = requestedDuration
        val startedAt = System.currentTimeMillis()
        val runId = "manual-unified-$startedAt"
        val error = UnifiedAutonomousTrainingCoordinator.start(
            context = context,
            durationMs = duration,
            nightRun = false,
            allowMobileData = allowMobileData,
            requestedRunId = runId,
            runVideo = runVideo,
            runResearch = runResearch,
            runImages = runImages
        )
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString("manual_pair_run_id", runId)
            .putLong("manual_pair_started_at", startedAt)
            .putString("manual_pair_start_error", error ?: "")
            .apply()
        return error
    }

    private fun scheduleAlarm(context: Context, action: String, atMillis: Long, request: Int) {
        val pending = PendingIntent.getBroadcast(
            context, request, Intent(context, NightRunAlarmReceiver::class.java).setAction(action),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val alarms = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && alarms.canScheduleExactAlarms()) {
            alarms.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, atMillis, pending)
        } else {
            // Inexact fallback remains useful, but Android may delay it under idle/OEM policies.
            alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, atMillis, pending)
        }
    }

    fun start(context: Context) {
        schedule(context)
    }

    private fun saveStartError(context: Context, component: String, error: Throwable) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString("start_error_$component", error.message ?: error.javaClass.simpleName)
            .apply()
    }

    fun finish(context: Context) {
        schedule(context)
    }

}

class NightRunAlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        when (intent?.action) {
            "studio.zypher.rendernode.action.NIGHT_START" -> NightRunCoordinator.start(context)
            "studio.zypher.rendernode.action.NIGHT_FINISH" -> NightRunCoordinator.finish(context)
        }
    }
}

class NightRunBootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action == Intent.ACTION_BOOT_COMPLETED ||
            intent?.action == Intent.ACTION_MY_PACKAGE_REPLACED) {
            NightRunCoordinator.schedule(context)
        }
    }
}
