package studio.zypher.rendernode

import android.content.Context
import android.content.Intent
import org.json.JSONObject
import java.io.File
import java.util.UUID

/**
 * Single entry point, persistent run ledger and shared media budget for all autonomous workers.
 * Image and video learners remain small CPU prototypes, not generative models.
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
                .putBoolean("stop_requested", false)
                .putLong("started_at_epoch_ms", System.currentTimeMillis())
                .putLong("started_at_elapsed_ms", android.os.SystemClock.elapsedRealtime())
                .putLong("finished_at_epoch_ms", 0L)
                .putLong("downloaded_media_bytes", 0L)
                .putLong("max_media_bytes", MAX_MEDIA_BYTES)
                .putString("phase", "Initialisierung")
                .putString("image_learning_status", "starting")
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
        requestedRunId: String? = null,
        runVideo: Boolean = true,
        runResearch: Boolean = true,
        runImages: Boolean = true
    ): String? {
        val videoPrefs = context.getSharedPreferences("zypher_ondevice_training", Context.MODE_PRIVATE)
        val researchPrefs = context.getSharedPreferences("zypher_research_runs", Context.MODE_PRIVATE)
        val imagePrefs = context.getSharedPreferences("zypher_autonomous_image_training", Context.MODE_PRIVATE)
        val unifiedPrefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val activeStates = setOf("starting", "running", "cancelling", "stopping")
        val existingRunId = unifiedPrefs.getString("run_id", "").orEmpty()
        val existingState = unifiedPrefs.getString("status", "idle") ?: "idle"
        val existingMode = unifiedPrefs.getString("mode", "").orEmpty()

        val deadline = unifiedPrefs.getLong("deadline_epoch_ms", 0L)
        val startedAt = unifiedPrefs.getLong("started_at_epoch_ms", 0L)
        val now = System.currentTimeMillis()
        // Repair orphaned worker flags left behind after the unified run has already
        // reached a terminal state, or when a worker belongs to a different run.
        // Never touch checkpoints or model weights during state reconciliation.
        val unifiedIsActive = existingState in activeStates
        listOf(videoPrefs, researchPrefs, imagePrefs).forEach { workerPrefs ->
            val workerState = workerPrefs.getString("status", "idle") ?: "idle"
            val workerRunId = workerPrefs.getString("run_id", "").orEmpty()
            val belongsToCurrentRun = existingRunId.isNotBlank() && workerRunId == existingRunId
            val orphaned = workerState in activeStates &&
                (!unifiedIsActive || !belongsToCurrentRun)
            if (orphaned) {
                workerPrefs.edit()
                    .putString("status", "interrupted_partial")
                    .putString("message", "Verwaister Dienststatus bereinigt; gespeicherte Lerndaten und Checkpoints bleiben erhalten.")
                    .putLong("finished_at", now)
                    .apply()
            }
        }
        val expiredOrphan = existingState in activeStates && (
            (deadline > 0L && now > deadline + 120_000L) ||
            (deadline <= 0L && startedAt > 0L && now - startedAt > 6L * 60L * 60L * 1000L + 5L * 60L * 1000L)
        )
        if (expiredOrphan && existingRunId.isNotBlank()) {
            listOf(videoPrefs, researchPrefs, imagePrefs).forEach { workerPrefs ->
                if (workerPrefs.getString("run_id", "") == existingRunId &&
                    workerPrefs.getString("status", "") in activeStates) {
                    workerPrefs.edit().putString("status", "interrupted_partial")
                        .putString("message", "Vorheriger Lauf hatte seine Laufzeit überschritten und wurde als unterbrochen markiert.")
                        .putLong("finished_at", now).apply()
                }
            }
            unifiedPrefs.edit().putString("status", "interrupted_partial")
                .putString("phase", "Vorheriger Lauf als unterbrochen erkannt")
                .putString("last_error", "Der gespeicherte Lauf war nach Ablauf seiner Frist nicht mehr aktiv.")
                .putLong("finished_at_epoch_ms", now)
                .putLong("finished_at_elapsed_ms", android.os.SystemClock.elapsedRealtime()).apply()
            if (existingMode == "night") {
                context.getSharedPreferences("zypher_night_run", Context.MODE_PRIVATE).edit()
                    .putString("status", "partial_or_interrupted").apply()
            }
        }
        val unifiedActive = unifiedPrefs.getString("status", "idle") in activeStates
        if (unifiedActive || videoPrefs.getString("status", "idle") in activeStates ||
            researchPrefs.getString("status", "idle") in activeStates ||
            imagePrefs.getString("status", "idle") in activeStates) {
            return if (unifiedActive && existingMode == "night") {
                "Der automatische Nachtlauf ist gerade aktiv. Ein manueller Lauf kann wegen gemeinsam genutzter Trainingsdienste und Checkpoints nicht parallel starten. Bitte den Nachtlauf erst beenden lassen oder stoppen."
            } else {
                "Ein autonomer Trainings- oder Forschungslauf ist bereits aktiv. Bitte zuerst den laufenden Auftrag beenden oder stoppen."
            }
        }

        if (!runVideo && !runResearch && !runImages) return "Bitte mindestens einen Lernbereich auswählen."
        val safeDuration = durationMs.coerceIn(60_000L, 6L * 60L * 60L * 1000L)
        val runId = requestedRunId?.takeIf { it.isNotBlank() } ?: "unified-${UUID.randomUUID()}"
        begin(context, runId, if (nightRun) "night" else "manual")
        unifiedPrefs.edit().putBoolean("selected_video", runVideo)
            .putBoolean("selected_research", runResearch).putBoolean("selected_images", runImages).apply()
        if (!runVideo) videoPrefs.edit().putString("status", "not_selected").putInt("progress", 0).apply()
        if (!runResearch) researchPrefs.edit().putString("status", "not_selected").putInt("progress", 0).apply()
        if (!runImages) context.getSharedPreferences("zypher_autonomous_image_training", Context.MODE_PRIVATE)
            .edit().putString("status", "not_selected").putInt("progress", 0).apply()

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
            .putExtra(ResearchRunService.EXTRA_ALLOW_MOBILE_DATA, allowMobileData)
        val imageIntent = Intent(context, AutonomousImageTrainingService::class.java)
            .setAction(AutonomousImageTrainingService.ACTION_START)
            .putExtra(AutonomousImageTrainingService.EXTRA_RUN_ID, runId)
            .putExtra(AutonomousImageTrainingService.EXTRA_DURATION_MS, safeDuration)
            .putExtra(AutonomousImageTrainingService.EXTRA_ALLOW_MOBILE_DATA, allowMobileData)

        var videoError: String? = null
        var researchError: String? = null
        var imageError: String? = null
        if (runVideo) runCatching { context.startForegroundService(videoIntent) }
            .onFailure { videoError = it.message ?: it.javaClass.simpleName }
        if (runResearch) runCatching { context.startForegroundService(researchIntent) }
            .onFailure { researchError = it.message ?: it.javaClass.simpleName }
        if (runImages) runCatching { context.startForegroundService(imageIntent) }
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
            .putString("phase", if (error == null) "KI-Forschung, Bildsuche und Videolernen laufen parallel" else "Teilstart")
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
        val unified = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        unified.edit()
            .putBoolean("stop_requested", true)
            .putString("status", "stopping")
            .putString("phase", "Abbruchsignal an alle ausgewählten Worker gesendet")
            .apply()
        val selected = listOf(
            "zypher_ondevice_training" to unified.getBoolean("selected_video", true),
            "zypher_research_runs" to unified.getBoolean("selected_research", true),
            "zypher_autonomous_image_training" to unified.getBoolean("selected_images", true)
        )
        selected.filter { it.second }.forEach { (name, _) ->
            context.getSharedPreferences(name, Context.MODE_PRIVATE).edit()
                .putString("status", "stopping").apply()
        }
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
        val runVideo = unified.getBoolean("selected_video", true)
        val runResearch = unified.getBoolean("selected_research", true)
        val runImages = unified.getBoolean("selected_images", true)
        if ((runVideo && video.getString("run_id", "") != runId) ||
            (runResearch && research.getString("run_id", "") != runId) ||
            (runImages && image.getString("run_id", "") != runId)) return
        val terminal = setOf("completed", "completed_without_training", "completed_without_learning", "paused", "partial", "stopped_partial", "interrupted_partial", "failed", "failed_partial", "budget_exhausted", "not_selected")
        val states = listOfNotNull(
            video.getString("status", "").takeIf { runVideo },
            research.getString("status", "").takeIf { runResearch },
            image.getString("status", "").takeIf { runImages }
        )
        if (states.any { it !in terminal }) return
        val wasStopped = unified.getBoolean("stop_requested", false)
        val runVideo = unified.getBoolean("selected_video", true)
        val runResearch = unified.getBoolean("selected_research", true)
        val runImages = unified.getBoolean("selected_images", true)
        val successful = (!runVideo || video.getString("status", "") == "completed") &&
            (!runResearch || research.getString("status", "") == "completed") &&
            (!runImages || (image.getString("status", "") == "completed" && image.getInt("images_processed", 0) > 0))
        if (wasStopped) {
            video.edit().putString("status", "stopped").putInt("progress", 0).apply()
            research.edit().putString("status", "stopped").putInt("progress", 0).apply()
            image.edit().putString("status", "stopped").putInt("progress", 0).apply()
        }
        unified.edit().putString("status", if (wasStopped) "stopped" else if (successful) "completed" else "partial")
            .putString("phase", if (wasStopped) "Gesamttraining gestoppt · Checkpoints erhalten" else "Gesamttraining abgeschlossen")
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
        val videoCheckpointFile = File(context.filesDir, "zypher-training/streaming-checkpoint.json")
        val videoCheckpoint = runCatching { if (videoCheckpointFile.isFile) JSONObject(videoCheckpointFile.readText()) else JSONObject() }
            .getOrElse { JSONObject() }
        val imageReportFile = image.getString("latest_report_path", "")?.takeIf { it.isNotBlank() }?.let(::File)
        val imageReport = imageReportFile?.takeIf { it.isFile }?.let { runCatching { JSONObject(it.readText()) }.getOrNull() } ?: JSONObject()
        val researchReportFile = research.getString("latest_report_path", "")?.takeIf { it.isNotBlank() }?.let(::File)
        val researchReport = researchReportFile?.takeIf { it.isFile }?.let { runCatching { JSONObject(it.readText()) }.getOrNull() } ?: JSONObject()
        val latestVideoReport = runCatching {
            JSONObject(video.getString("autonomous_training_latest_report", "{}") ?: "{}")
        }.getOrElse { JSONObject() }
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
                .put("progressPercent", research.getInt("progress", 0))
                .put("sourcesFound", researchReport.optInt("sourcesFound", 0))
                .put("sourcesReviewed", researchReport.optInt("sourcesReviewed", 0))
                .put("sourcesSkippedOrRejected", researchReport.optInt("sourcesSkippedOrRejected", 0))
                .put("reportPath", research.getString("latest_report_path", "")))
            .put("imageLearning", JSONObject()
                .put("status", image.getString("status", "unknown"))
                .put("imagesProcessed", image.getInt("images_processed", 0))
                .put("imagesSkipped", image.getInt("images_skipped", 0))
                .put("imagesFailed", image.getInt("images_failed", 0))
                .put("trainingSteps", imageReport.optLong("trainingSteps", 0L))
                .put("checkpointReloadVerified", imageReport.optJSONArray("items")?.optJSONObject(0)?.optJSONObject("training")?.optBoolean("checkpoint_reload_verified", false) ?: false)
                .put("reportPath", image.getString("latest_report_path", "")))
            .put("videoLearning", JSONObject()
                .put("status", video.getString("status", "unknown"))
                .put("progressPercent", video.getInt("progress", 0))
                .put("videosTrained", latestVideoReport.optInt("videos_trained", 0))
                .put("videosSkipped", latestVideoReport.optInt("videos_skipped", 0))
                .put("failures", latestVideoReport.optInt("failures", 0))
                .put("framesProcessed", latestVideoReport.optInt("frames_processed", 0))
                .put("trainingStepsBefore", latestVideoReport.optLong("training_steps_before", 0L))
                .put("trainingSteps", latestVideoReport.optLong("training_steps_after", videoCheckpoint.optLong("training_steps", 0L)))
                .put("trainingStepsDelta", latestVideoReport.optLong("training_steps_delta", 0L))
                .put("validationPairs", latestVideoReport.optInt("validation_pairs", 0))
                .put("validationLossBefore", latestVideoReport.opt("validation_loss_before_avg") ?: JSONObject.NULL)
                .put("validationLossAfter", latestVideoReport.opt("validation_loss_after_avg") ?: JSONObject.NULL)
                .put("validationImprovementPercent", latestVideoReport.opt("validation_improvement_percent") ?: JSONObject.NULL)
                .put("changedParametersLastClip", latestVideoReport.optInt("parameters_changed_last_clip", 0))
                .put("parameterCount", latestVideoReport.optInt("parameter_count", 0))
                .put("parameterDeltaL2", latestVideoReport.optDouble("parameter_delta_l2_last_clip", 0.0))
                .put("checkpointSaved", videoCheckpointFile.isFile)
                .put("modelBytes", videoCheckpoint.optLong("model_bytes", 0L))
                .put("lastLoss", videoCheckpoint.opt("last_loss") ?: JSONObject.NULL)
                .put("modelSha256", videoCheckpoint.optString("model_sha256", ""))
                .put("checkpointReloadVerified", videoCheckpoint.optBoolean("model_persistence_verified", false)))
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
