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
        val now = ZonedDateTime.now(zone)
        val nextMidnight = now.toLocalDate().plusDays(1).atStartOfDay(zone)
        val finish = if (now.hour < 6) now.toLocalDate().atTime(6, 5).atZone(zone)
            else now.toLocalDate().plusDays(1).atTime(6, 5).atZone(zone)
        scheduleAlarm(context, ACTION_START, nextMidnight.toInstant().toEpochMilli(), START_REQUEST)
        scheduleAlarm(context, ACTION_FINISH, finish.toInstant().toEpochMilli(), FINISH_REQUEST)
        if (startIfInWindow && now.hour in 0..5) {
            val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val previousStart = prefs.getLong("started_at", 0L)
            val previousDate = if (previousStart > 0L) ZonedDateTime.ofInstant(java.time.Instant.ofEpochMilli(previousStart), zone).toLocalDate() else null
            if (previousDate != now.toLocalDate()) {
                if (startIfInWindow) start(context)
                else scheduleAlarm(context, ACTION_START, System.currentTimeMillis() + 60_000L, START_REQUEST)
            }
        }
    }

    /**
     * Starts both autonomous tasks on demand for up to six hours. These are manual runs:
     * they deliberately do not carry the NIGHT_RUN flag, so each service writes its own report.
     */
    fun startManual(context: Context): String? {
        val videoPrefs = context.getSharedPreferences("zypher_ondevice_training", Context.MODE_PRIVATE)
        val researchPrefs = context.getSharedPreferences("zypher_research_runs", Context.MODE_PRIVATE)
        val nightPrefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val activeVideo = videoPrefs.getString("status", "idle") in listOf("starting", "running", "cancelling")
        val activeResearch = researchPrefs.getString("status", "idle") in listOf("starting", "running", "stopping")
        if (nightPrefs.getString("status", "") == "running" || activeVideo || activeResearch) {
            return "Ein Video-Lernlauf, eine KI-Forschung oder der Nachtlauf ist bereits aktiv. Bitte erst den laufenden Auftrag beenden."
        }
        val now = ZonedDateTime.now(zone)
        if (now.hour in 0..5) return "Der geplante Nachtlauf läuft in diesem Zeitfenster bereits automatisch. Ein zusätzlicher manueller Start ist dann gesperrt."
        val untilMidnight = Duration.between(now, now.toLocalDate().plusDays(1).atStartOfDay(zone)).toMillis()
        val duration = minOf(6L * 60L * 60L * 1000L, untilMidnight)
        if (duration < 5L * 60L * 1000L) return "Bis zum geplanten Nachtlauf um 00:00 Uhr sind weniger als fünf Minuten übrig. Bitte den automatischen Lauf abwarten."
        val startedAt = System.currentTimeMillis()
        val runId = "manual-pair-$startedAt"
        val videoIntent = Intent(context, OnDeviceVideoTrainingService::class.java)
            .setAction(OnDeviceVideoTrainingService.ACTION_START)
            .putExtra(OnDeviceVideoTrainingService.EXTRA_AUTONOMOUS_CATALOG, true)
            .putExtra(OnDeviceVideoTrainingService.EXTRA_ALLOW_MOBILE_DATA, false)
            .putExtra(OnDeviceVideoTrainingService.EXTRA_RUN_DURATION_MS, duration)
            .putExtra(OnDeviceVideoTrainingService.EXTRA_RUN_ID, runId)
        val researchIntent = Intent(context, ResearchRunService::class.java)
            .setAction(ResearchRunService.ACTION_START)
            .putExtra(ResearchRunService.EXTRA_DURATION_MS, duration)
        var videoError: String? = null
        var researchError: String? = null
        runCatching { context.startForegroundService(videoIntent) }
            .onFailure { videoError = it.message ?: it.javaClass.simpleName }
        runCatching { context.startForegroundService(researchIntent) }
            .onFailure { researchError = it.message ?: it.javaClass.simpleName }
        nightPrefs.edit()
            .putString("manual_pair_run_id", runId)
            .putLong("manual_pair_started_at", startedAt)
            .putString("manual_pair_video_start_error", videoError ?: "")
            .putString("manual_pair_research_start_error", researchError ?: "")
            .apply()
        return when {
            videoError != null && researchError != null -> "Beide Dienste konnten nicht gestartet werden. Video: $videoError · Forschung: $researchError"
            videoError != null -> "KI-Forschung wurde gestartet, Video-Lernen jedoch nicht: $videoError"
            researchError != null -> "Video-Lernen wurde gestartet, KI-Forschung jedoch nicht: $researchError"
            else -> null
        }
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
        val now = ZonedDateTime.now(zone)
        if (now.hour !in 0..5) {
            schedule(context)
            return
        }
        val finishAt = now.toLocalDate().atTime(6, 0).atZone(zone)
        val duration = Duration.between(now, finishAt).toMillis().coerceAtLeast(60_000L)
        val startedAt = System.currentTimeMillis()
        val runId = "night-$startedAt"
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString("run_id", runId)
            .putLong("started_at", startedAt)
            .putString("status", "running")
            .remove("start_error_video")
            .remove("start_error_research")
            .apply()

        val videoIntent = Intent(context, OnDeviceVideoTrainingService::class.java)
            .setAction(OnDeviceVideoTrainingService.ACTION_START)
            .putExtra(OnDeviceVideoTrainingService.EXTRA_AUTONOMOUS_CATALOG, true)
            .putExtra(OnDeviceVideoTrainingService.EXTRA_ALLOW_MOBILE_DATA, false)
            .putExtra(OnDeviceVideoTrainingService.EXTRA_RUN_DURATION_MS, duration)
            .putExtra(OnDeviceVideoTrainingService.EXTRA_RUN_ID, runId)
            .putExtra(OnDeviceVideoTrainingService.EXTRA_NIGHT_RUN, true)
        val researchIntent = Intent(context, ResearchRunService::class.java)
            .setAction(ResearchRunService.ACTION_START)
            .putExtra(ResearchRunService.EXTRA_DURATION_MS, duration)
            .putExtra(ResearchRunService.EXTRA_NIGHT_RUN, true)
        runCatching { context.startForegroundService(videoIntent) }
            .onFailure { saveStartError(context, "video", it) }
        runCatching { context.startForegroundService(researchIntent) }
            .onFailure { saveStartError(context, "research", it) }

        // Re-arm the next midnight start and today's 06:05 finalizer.
        scheduleAlarm(context, ACTION_START, now.toLocalDate().plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli(), START_REQUEST)
        scheduleAlarm(context, ACTION_FINISH, now.toLocalDate().atTime(6, 5).atZone(zone).toInstant().toEpochMilli(), FINISH_REQUEST)
    }

    private fun saveStartError(context: Context, component: String, error: Throwable) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString("start_error_$component", error.message ?: error.javaClass.simpleName)
            .apply()
    }

    fun finish(context: Context) {
        ResearchEngine.recoverInterruptedReports(context, context.filesDir)
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val runId = prefs.getString("run_id", null) ?: run {
            schedule(context)
            return
        }
        val trainingPrefs = context.getSharedPreferences("zypher_ondevice_training", Context.MODE_PRIVATE)
        // Request clean stops. Services also have their own deadline at 06:00.
        runCatching {
            context.startService(Intent(context, OnDeviceVideoTrainingService::class.java)
                .setAction(OnDeviceVideoTrainingService.ACTION_STOP))
        }
        runCatching {
            context.startService(Intent(context, ResearchRunService::class.java)
                .setAction(ResearchRunService.ACTION_STOP))
        }

        val internalVideoReport = File(context.filesDir, "zypher-night-reports/internal/video-$runId.json")
        val latestVideo = if (internalVideoReport.isFile) {
            runCatching { JSONObject(internalVideoReport.readText()) }
                .getOrElse { JSONObject().put("status", "report_unreadable").put("error", it.message ?: "Video report unreadable") }
        } else JSONObject().put("status", "missing")
        val videoCheckpointFile = File(context.filesDir, "zypher-training/streaming-checkpoint.json")
        val videoCheckpoint = runCatching {
            if (videoCheckpointFile.isFile) JSONObject(videoCheckpointFile.readText()) else JSONObject()
        }.getOrElse { JSONObject() }
        val researchFiles = File(context.filesDir, "zypher-research/night-internal").listFiles()
            ?.filter { it.isFile && it.name.startsWith("research-") && it.extension == "json" &&
                it.lastModified() >= prefs.getLong("started_at", 0L) }
            ?.sortedByDescending { it.lastModified() }.orEmpty()
        val latestResearch = researchFiles.firstOrNull()?.let {
            runCatching { JSONObject(it.readText()) }.getOrElse { JSONObject().put("status", "report_unreadable") }
        } ?: JSONObject().put("status", "missing")
        val started = prefs.getLong("started_at", System.currentTimeMillis())
        val scheduledEnd = ZonedDateTime.ofInstant(java.time.Instant.ofEpochMilli(started), zone)
            .toLocalDate().atTime(6, 0).atZone(zone).toInstant().toEpochMilli()
        val end = minOf(System.currentTimeMillis(), scheduledEnd)
        if (latestResearch.optString("status") == "running") {
            latestResearch.put("status", "interrupted_partial")
                .put("runEndedAtEpochMs", end)
                .put("partialReason", "Forschungsdienst war zum gemeinsamen Nachtfenster-Ende noch aktiv; letzter gespeicherter Stand wird als Teilbericht übernommen.")
        }
        val runtimeVideoRunId = trainingPrefs.getString("run_id", "") ?: ""
        val runtimeVideoState = if (runtimeVideoRunId == runId) trainingPrefs.getString("status", "missing") ?: "missing" else "missing"
        val runtimeVideoProgress = if (runtimeVideoRunId == runId) trainingPrefs.getInt("progress", 0).coerceIn(0, 100) else 0
        val runtimeVideoUpdatedAt = if (runtimeVideoRunId == runId) trainingPrefs.getLong("updated_at", 0L) else 0L
        val runtimeTrainingSteps = videoCheckpoint.optLong("training_steps", 0L)
        val videoState = latestVideo.optString("status", runtimeVideoState)
        val researchState = latestResearch.optString("status", "unknown")
        val complete = videoState in listOf("completed", "completed_without_training") && researchState == "completed"
        val batteryIntent = context.registerReceiver(null, android.content.IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val batteryLevel = (context.getSystemService(Context.BATTERY_SERVICE) as android.os.BatteryManager)
            .getIntProperty(android.os.BatteryManager.BATTERY_PROPERTY_CAPACITY)
        val batteryTemperature = batteryIntent?.getIntExtra(android.os.BatteryManager.EXTRA_TEMPERATURE, -1) ?: -1
        val power = context.getSystemService(Context.POWER_SERVICE) as android.os.PowerManager
        val thermalStatus = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) power.currentThermalStatus else -1
        val memoryManager = context.getSystemService(Context.ACTIVITY_SERVICE) as android.app.ActivityManager
        val memoryInfo = android.app.ActivityManager.MemoryInfo().also { memoryManager.getMemoryInfo(it) }
        val checkpointFile = File(context.filesDir, "zypher-training/streaming-checkpoint.json")
        val modelWeightsFile = File(context.filesDir, "zypher-training/streaming-temporal-model-v001.bin")
        val modelWeightsHash = if (modelWeightsFile.isFile) runCatching {
            val digest = java.security.MessageDigest.getInstance("SHA-256")
            modelWeightsFile.inputStream().use { input ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    digest.update(buffer, 0, count)
                }
            }
            digest.digest().joinToString("") { "%02x".format(it) }
        }.getOrNull() else null
        val report = JSONObject()
            .put("schemaVersion", 2)
            .put("reportType", "combined_autonomous_night_run")
            .put("summaryFormat", "compact_ten_point")
            .put("runId", runId)
            .put("timezone", "Europe/Berlin")
            .put("scheduledWindow", "00:00-06:00")
            .put("startedAtEpochMs", started)
            .put("endedAtEpochMs", end)
            .put("actualElapsedMs", end - started)
            .put("status", if (complete) "completed" else "partial_or_interrupted")
            .put("videoLearning", JSONObject()
                .put("status", videoState)
                .put("runtimeStatus", runtimeVideoState)
                .put("progressPercent", runtimeVideoProgress)
                .put("runtimeUpdatedAtEpochMs", runtimeVideoUpdatedAt)
                .put("trainingSteps", latestVideo.optLong("training_steps_after", runtimeTrainingSteps))
                .put("videosTrained", latestVideo.optInt("videos_trained", 0))
                .put("videosSkipped", latestVideo.optInt("videos_skipped", 0))
                .put("framesProcessed", latestVideo.optLong("frames_processed", 0L))
                .put("trainingStepsBefore", latestVideo.optLong("training_steps_before", 0L))
                .put("trainingStepsAfter", latestVideo.optLong("training_steps_after", videoCheckpoint.optLong("training_steps", 0L)))
                .put("trainingStepsDelta", latestVideo.optLong("training_steps_delta", 0L))
                .put("modelHashChanged", latestVideo.optBoolean("model_hash_changed", false))
                .put("checkpointPath", videoCheckpointFile.absolutePath))
            .put("publicAiResearch", JSONObject()
                .put("status", researchState)
                .put("sourcesFound", latestResearch.optInt("sourcesFound", 0))
                .put("sourcesReviewed", latestResearch.optInt("sourcesReviewed", 0))
                .put("sourcesSkippedOrRejected", latestResearch.optInt("sourcesSkippedOrRejected", 0))
                .put("sourcesRequiringLicenseReview", latestResearch.optInt("sourcesRequiringLicenseReview", 0))
                .put("cyclesCompleted", latestResearch.optInt("cyclesCompleted", 0))
                .put("technicalSignals", latestResearch.optJSONArray("tenPointSummary")?.optJSONObject(6)?.optJSONArray("signals") ?: JSONArray())
                .put("reportPath", latestResearch.optJSONObject("persistence")?.optString("reportPath") ?: ""))
            .put("summaryPoints", JSONArray().apply {
                put(JSONObject().put("point", 1).put("label", "Gesamtstatus").put("value", if (complete) "completed" else "partial_or_interrupted"))
                put(JSONObject().put("point", 2).put("label", "Laufzeit").put("scheduledWindow", "00:00-06:00").put("actualMs", end - started))
                put(JSONObject().put("point", 3).put("label", "Öffentliche KI-Quellen").put("found", latestResearch.optInt("sourcesFound", 0)).put("reviewed", latestResearch.optInt("sourcesReviewed", 0)))
                put(JSONObject().put("point", 4).put("label", "Lizenz/Provenienz").put("requiringReview", latestResearch.optInt("sourcesRequiringLicenseReview", 0)).put("metadataOnly", true))
                put(JSONObject().put("point", 5).put("label", "Bekannte/übersprungene Quellen").put("count", latestResearch.optInt("sourcesSkippedOrRejected", 0)))
                put(JSONObject().put("point", 6).put("label", "Technische Erkenntnisse").put("signals", latestResearch.optJSONArray("tenPointSummary")?.optJSONObject(6)?.optJSONArray("signals") ?: JSONArray()).put("level", "public_metadata_heuristic"))
                put(JSONObject().put("point", 7).put("label", "Videolernen/Modellfortschritt").put("videosTrained", latestVideo.optInt("videos_trained", 0)).put("videosSkipped", latestVideo.optInt("videos_skipped", 0)).put("framesProcessed", latestVideo.optLong("frames_processed", 0L)).put("trainingStepsDelta", latestVideo.optLong("training_steps_delta", 0L)).put("modelHashChanged", latestVideo.optBoolean("model_hash_changed", false)))
                put(JSONObject().put("point", 8).put("label", "Checkpoint").put("saved", checkpointFile.isFile).put("weightsPresent", modelWeightsFile.isFile).put("sha256", modelWeightsHash ?: JSONObject.NULL))
                put(JSONObject().put("point", 9).put("label", "Fehler/Unterbrechungen").put("videoFailure", latestVideo.optString("last_failure", "")).put("researchErrors", latestResearch.optJSONArray("errors") ?: JSONArray()))
                put(JSONObject().put("point", 10).put("label", "Geräteschutz/Speicherung").put("availableStorageBytes", context.filesDir.usableSpace).put("availableRamBytes", memoryInfo.availMem).put("batteryPercent", batteryLevel).put("thermalStatus", thermalStatus))
            })
            .put("errors", JSONArray().apply {
                listOf("video", "research").forEach { key ->
                    prefs.getString("start_error_$key", null)?.let { put("$key start: $it") }
                }
                latestVideo.optString("last_failure").takeIf { it.isNotBlank() }?.let { put("video: $it") }
                if (researchState != "completed") put("research final status: $researchState")
            })
            .put("device", JSONObject()
                .put("availableStorageBytes", context.filesDir.usableSpace)
                .put("totalStorageBytes", context.filesDir.totalSpace)
                .put("availableRamBytes", memoryInfo.availMem)
                .put("lowMemory", memoryInfo.lowMemory)
                .put("batteryPercent", batteryLevel)
                .put("batteryTemperatureC", if (batteryTemperature >= 0) batteryTemperature / 10.0 else JSONObject.NULL)
                .put("thermalStatus", thermalStatus)
                .put("videoCheckpointMetadataExists", checkpointFile.isFile && checkpointFile.length() > 0L)
                .put("videoCheckpointMetadataBytes", if (checkpointFile.isFile) checkpointFile.length() else 0L)
                .put("videoModelWeightsExists", modelWeightsFile.isFile && modelWeightsFile.length() > 0L)
                .put("videoModelWeightsBytes", if (modelWeightsFile.isFile) modelWeightsFile.length() else 0L)
                .put("videoModelWeightsSha256", modelWeightsHash ?: JSONObject.NULL))
            .put("reportRule", "Only the shared 00:00-06:00 autonomous run is represented by this combined report. Manual runs keep their own reports.")
        val directory = File(context.filesDir, "zypher-night-reports").apply { mkdirs() }
        val file = File(directory, "combined-$runId.json")
        runCatching { file.writeText(report.toString(2)) }
        prefs.edit().putString("status", report.optString("status"))
            .putLong("ended_at", end).putString("combined_report_path", file.absolutePath).apply()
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
