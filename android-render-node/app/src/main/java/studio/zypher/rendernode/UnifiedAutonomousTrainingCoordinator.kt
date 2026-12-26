package studio.zypher.rendernode

import android.content.Context
import android.content.Intent
import org.json.JSONObject
import java.io.File
import java.util.UUID

/**
 * Single entry point and persistent run ledger for autonomous research/video work.
 *
 * The current image learner is a local reconstruction prototype without an autonomous
 * image catalog adapter. Reports therefore mark autonomous image ingestion as NOT_IMPLEMENTED
 * rather than implying that the image pipeline ran.
 */
internal object UnifiedAutonomousTrainingCoordinator {
    const val PREFS = "zypher_unified_training"
    const val MAX_MEDIA_BYTES = 2L * 1024L * 1024L * 1024L
    private val lock = Any()

    data class Snapshot(
        val runId: String,
        val downloadedBytes: Long,
        val remainingBytes: Long,
        val maxBytes: Long
    )

    fun begin(context: Context, runId: String, mode: String) {
        synchronized(lock) {
            val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            prefs.edit()
                .putString("run_id", runId)
                .putString("mode", mode)
                .putString("status", "starting")
                .putLong("started_at_epoch_ms", System.currentTimeMillis())
                .putLong("started_at_elapsed_ms", android.os.SystemClock.elapsedRealtime())
                .putLong("finished_at_epoch_ms", 0L)
                .putLong("downloaded_media_bytes", 0L)
                .putLong("max_media_bytes", MAX_MEDIA_BYTES)
                .putString("phase", "Initialisierung")
                .putString("image_learning_status", "NOT_IMPLEMENTED")
                .putString("image_generation_status", "BLOCKED")
                .putString("video_generation_status", "BLOCKED")
                .putString("last_error", "")
                .apply()
            context.getSharedPreferences("zypher_ondevice_training", Context.MODE_PRIVATE).edit()
                .putString("run_id", runId).putString("status", "starting").putInt("progress", 0).apply()
            context.getSharedPreferences("zypher_research_runs", Context.MODE_PRIVATE).edit()
                .putString("run_id", runId).putString("status", "starting").putInt("progress", 0).apply()
            context.getSharedPreferences("zypher_autonomous_image_training", Context.MODE_PRIVATE).edit()
                .putString("run_id", runId).putString("status", "starting").putInt("progress", 0).apply()
        }
    }

    /** Called for every newly received media byte by all media workers. */
    fun consumeMediaBytes(context: Context, runId: String, bytes: Long): Boolean {
        if (bytes <= 0L) return true
        synchronized(lock) {
            val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            if (prefs.getString("run_id", null) != runId) return false
            val used = prefs.getLong("downloaded_media_bytes", 0L)
            if (bytes > MAX_MEDIA_BYTES - used) {
                prefs.edit().putString("status", "budget_exhausted")
                    .putString("phase", "Gemeinsames 2-GiB-Datenlimit erreicht")
                    .putString("last_error", "Der gemeinsame Downloadrahmen von 2 GiB wurde erreicht.")
                    .apply()
                return false
            }
            prefs.edit().putLong("downloaded_media_bytes", used + bytes).apply()
            return true
        }
    }

    fun snapshot(context: Context): Snapshot {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val used = prefs.getLong("downloaded_media_bytes", 0L).coerceIn(0L, MAX_MEDIA_BYTES)
        return Snapshot(
            prefs.getString("run_id", "") ?: "",
            used,
            MAX_MEDIA_BYTES - used,
            MAX_MEDIA_BYTES
        )
    }

    fun updatePhase(context: Context, phase: String) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString("phase", phase).apply()
    }

    fun start(
        context: Context,
        durationMs: Long,
        nightRun: Boolean,
        allowMobileData: Boolean = false,
        requestedRunId: String? = null
    ): String? {
        val videoPrefs = context.getSharedPreferences("zypher_ondevice_training", Context.MODE_PRIVATE)
        val researchPrefs = context.getSharedPreferences("zypher_research_runs", Context.MODE_PRIVATE)
        val unifiedPrefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val activeStates = setOf("starting", "running", "cancelling", "stopping")
        if (unifiedPrefs.getString("status", "") in activeStates ||
            videoPrefs.getString("status", "idle") in activeStates ||
            researchPrefs.getString("status", "idle") in activeStates) {
            return "Ein autonomer Trainings- oder Forschungslauf ist bereits aktiv."
        }

        val safeDuration = durationMs.coerceIn(60_000L, 6L * 60L * 60L * 1000L)
        val runId = requestedRunId?.takeIf { it.isNotBlank() } ?: "unified-${UUID.randomUUID()}"
        begin(context, runId, if (nightRun) "night" else "manual")

        val videoIntent = Intent(context, OnDeviceVideoTrainingService::class.java)
            .setAction(OnDeviceVideoTrainingService.ACTION_START)
            .putExtra(OnDeviceVideoTrainingService.EXTRA_AUTONOMOUS_CATALOG, true)
            .putExtra(OnDeviceVideoTrainingService.EXTRA_ALLOW_MOBILE_DATA, allowMobileData)
            .putExtra(OnDeviceVideoTrainingService.EXTRA_RUN_DURATION_MS, safeDuration)
            .putExtra(OnDeviceVideoTrainingService.EXTRA_RUN_ID, runId)
            .putExtra(OnDeviceVideoTrainingService.EXTRA_NIGHT_RUN, nightRun)
        val researchIntent = Intent(context, ResearchRunService::class.java)
            .setAction(ResearchRunService.ACTION_START)
            .putExtra(ResearchRunService.EXTRA_DURATION_MS, safeDuration)
            .putExtra(ResearchRunService.EXTRA_NIGHT_RUN, nightRun)
            .putExtra(ResearchRunService.EXTRA_RUN_ID, runId)
        val imageIntent = Intent(context, AutonomousImageTrainingService::class.java)
            .setAction(AutonomousImageTrainingService.ACTION_START)
            .putExtra(AutonomousImageTrainingService.EXTRA_RUN_ID, runId)
            .putExtra(AutonomousImageTrainingService.EXTRA_DURATION_MS, safeDuration)
            .putExtra(AutonomousImageTrainingService.EXTRA_ALLOW_MOBILE_DATA, allowMobileData)

        var videoError: String? = null
        var researchError: String? = null
        var imageError: String? = null
        runCatching { context.startForegroundService(videoIntent) }
            .onFailure { videoError = it.message ?: it.javaClass.simpleName }
        runCatching { context.startForegroundService(researchIntent) }
            .onFailure { researchError = it.message ?: it.javaClass.simpleName }
        runCatching { context.startForegroundService(imageIntent) }
            .onFailure { imageError = it.message ?: it.javaClass.simpleName }

        val error = when {
            videoError != null && researchError != null && imageError != null -> "Alle drei Worker konnten nicht starten. Video: $videoError · Forschung: $researchError · Bild: $imageError"
            videoError != null || researchError != null || imageError != null ->
                "Gesamttraining wurde nur teilweise gestartet. Video: ${videoError ?: "OK"} · Forschung: ${researchError ?: "OK"} · Bild: ${imageError ?: "OK"}"
            else -> null
        }
        if (videoError != null) videoPrefs.edit().putString("status", "failed_partial").apply()
        if (researchError != null) researchPrefs.edit().putString("status", "failed_partial").apply()
        if (imageError != null) context.getSharedPreferences("zypher_autonomous_image_training", Context.MODE_PRIVATE)
            .edit().putString("status", "failed_partial").apply()
        unifiedPrefs.edit()
            .putString("status", if (error == null) "running" else "partial")
            .putString("phase", if (error == null) "KI-Forschung und Videolernen laufen parallel" else "Teilstart")
            .putString("last_error", error ?: "")
            .putLong("deadline_epoch_ms", System.currentTimeMillis() + safeDuration)
            .apply()
        if (error != null) {
            if (videoError != null) runCatching {
                context.startService(Intent(context, OnDeviceVideoTrainingService::class.java).setAction(OnDeviceVideoTrainingService.ACTION_STOP))
            }
            if (researchError != null) runCatching {
                context.startService(Intent(context, ResearchRunService::class.java).setAction(ResearchRunService.ACTION_STOP))
            }
            if (imageError != null) runCatching {
                context.startService(Intent(context, AutonomousImageTrainingService::class.java).setAction(AutonomousImageTrainingService.ACTION_STOP))
            }
        }
        if (!nightRun) tryFinalizeManual(context, runId)
        return error
    }

    fun stop(context: Context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString("status", "stopping")
            .putString("phase", "Beide Arbeitsprozesse werden sicher beendet")
            .apply()
        runCatching {
            context.startService(Intent(context, OnDeviceVideoTrainingService::class.java)
                .setAction(OnDeviceVideoTrainingService.ACTION_STOP))
        }
        runCatching {
            context.startService(Intent(context, ResearchRunService::class.java)
                .setAction(ResearchRunService.ACTION_STOP))
        }
        runCatching {
            context.startService(Intent(context, AutonomousImageTrainingService::class.java)
                .setAction(AutonomousImageTrainingService.ACTION_STOP))
        }
    }

    fun tryFinalizeManual(context: Context, runId: String) {
        val unified = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (unified.getString("run_id", "") != runId || unified.getString("mode", "") != "manual") return
        if (unified.getString("finalized_run_id", "") == runId) return
        val video = context.getSharedPreferences("zypher_ondevice_training", Context.MODE_PRIVATE)
        val research = context.getSharedPreferences("zypher_research_runs", Context.MODE_PRIVATE)
        val image = context.getSharedPreferences("zypher_autonomous_image_training", Context.MODE_PRIVATE)
        if (video.getString("run_id", "") != runId || research.getString("run_id", "") != runId ||
            image.getString("run_id", "") != runId) return
        val terminal = setOf("completed", "completed_without_training", "completed_without_learning", "paused", "failed", "failed_partial", "budget_exhausted")
        val states = listOf(video.getString("status", ""), research.getString("status", ""), image.getString("status", ""))
        if (states.any { it !in terminal }) return
        val successful = video.getString("status", "") in setOf("completed", "completed_without_training") &&
            research.getString("status", "") == "completed" &&
            image.getString("status", "") in setOf("completed", "completed_without_learning")
        unified.edit().putString("status", if (successful) "completed" else "partial")
            .putString("phase", "Gesamttraining abgeschlossen")
            .putLong("finished_at_epoch_ms", System.currentTimeMillis())
            .putLong("finished_at_elapsed_ms", android.os.SystemClock.elapsedRealtime())
            .putString("finalized_run_id", runId).apply()
        runCatching { writeCompactReport(context, runId, false) }
    }

    fun writeCompactReport(context: Context, runId: String, nightRun: Boolean): File {
        val unified = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val video = context.getSharedPreferences("zypher_ondevice_training", Context.MODE_PRIVATE)
        val research = context.getSharedPreferences("zypher_research_runs", Context.MODE_PRIVATE)
        val image = context.getSharedPreferences("zypher_autonomous_image_training", Context.MODE_PRIVATE)
        val snapshot = snapshot(context)
        val report = JSONObject()
            .put("schemaVersion", 1)
            .put("reportType", "unified_autonomous_training")
            .put("runId", runId)
            .put("mode", if (nightRun) "night" else "manual")
            .put("startedAtEpochMs", unified.getLong("started_at_epoch_ms", 0L))
            .put("endedAtEpochMs", System.currentTimeMillis())
            .put("status", unified.getString("status", "partial"))
            .put("downloadedMediaBytes", snapshot.downloadedBytes)
            .put("downloadedMediaMb", snapshot.downloadedBytes / (1024.0 * 1024.0))
            .put("downloadLimitBytes", MAX_MEDIA_BYTES)
            .put("aiResearch", JSONObject()
                .put("status", research.getString("status", "unknown"))
                .put("progressPercent", research.getInt("progress", 0)))
            .put("imageLearning", JSONObject()
                .put("status", image.getString("status", "unknown"))
                .put("imagesProcessed", image.getInt("images_processed", 0))
                .put("imagesSkipped", image.getInt("images_skipped", 0))
                .put("imagesFailed", image.getInt("images_failed", 0))
                .put("reportPath", image.getString("latest_report_path", "")))
            .put("videoLearning", JSONObject()
                .put("status", video.getString("status", "unknown"))
                .put("progressPercent", video.getInt("progress", 0))
                .put("trainingSteps", video.getLong("training_steps", 0L)))
            .put("imageGeneration", "BLOCKED")
            .put("videoGeneration", "BLOCKED")
            .put("semanticPromptQuality", "NOT_MEASURED")
            .put("temporaryMediaCleanup", "Video- und Bild-Worker löschen temporäre Medien in finally-Blöcken.")
            .put("limitations", "CPU-basierte Rekonstruktions-/Temporal-Prototypen sind keine generativen Modelle.")
        val directory = File(context.filesDir, if (nightRun) "zypher-night-reports" else "zypher-unified-reports")
            .apply { mkdirs() }
        val target = File(directory, "unified-$runId.json")
        val temp = File(directory, target.name + ".tmp")
        temp.writeText(report.toString(2))
        if (target.exists()) target.delete()
        check(temp.renameTo(target)) { "Unified report could not be committed atomically." }
        unified.edit().putString("latest_report_path", target.absolutePath)
            .putString("latest_report", report.toString()).apply()
        return target
    }
}
