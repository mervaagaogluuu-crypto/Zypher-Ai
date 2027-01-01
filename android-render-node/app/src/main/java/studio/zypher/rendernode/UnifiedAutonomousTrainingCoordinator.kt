package studio.zypher.rendernode

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import org.json.JSONArray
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
        }
    }

    /** Each media learner has its own duration-scaled download allowance. */
    fun consumeMediaBytes(context: Context, runId: String, worker: String, bytes: Long): Boolean {
        if (bytes <= 0L) return true
        if (worker != "video" && worker != "image") return false
        synchronized(lock) {
            val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            if (prefs.getString("run_id", null) != runId) return false
            val usedKey = "downloaded_media_bytes_$worker"
            val used = prefs.getLong(usedKey, 0L)
            val limit = prefs.getLong("max_media_bytes_$worker", 0L)
            // Duration controls only the maximum size of each individual file.
            // There is deliberately no cumulative run-wide byte allowance.
            prefs.edit().putLong(usedKey, used + bytes).apply()
            return true
        }
    }

    fun remainingMediaBytes(context: Context, worker: String): Long {
        if (worker != "video" && worker != "image") return 0L
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        // Per-file limits are enforced by the image/video downloaders instead.
        return Long.MAX_VALUE
    }

    fun snapshot(context: Context): Snapshot {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val videoUsed = prefs.getLong("downloaded_media_bytes_video", 0L)
        val imageUsed = prefs.getLong("downloaded_media_bytes_image", 0L)
        val videoLimit = prefs.getLong("max_media_bytes_video", 0L)
        val imageLimit = prefs.getLong("max_media_bytes_image", 0L)
        val used = (videoUsed + imageUsed).coerceAtLeast(0L)
        val max = (videoLimit + imageLimit).coerceAtLeast(0L)
        return Snapshot(prefs.getString("run_id", "") ?: "", used, (max - used).coerceAtLeast(0L), max)
    }

    fun updatePhase(context: Context, phase: String) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString("phase", phase).apply()
    }

    private fun durationBudgetBytes(durationMs: Long): Long {
        // Per-file limit: 100 MiB at five minutes, scaled linearly to 2 GiB at six hours.
        // This is not a cumulative allowance for the entire run.
        val fiveMinutesMs = 5L * 60_000L
        val sixHoursMs = 6L * 60L * 60L * 1000L
        val fiveMinuteBytes = 100L * 1024L * 1024L
        return (fiveMinuteBytes * durationMs.coerceIn(fiveMinutesMs, sixHoursMs) / fiveMinutesMs)
            .coerceIn(fiveMinuteBytes, MAX_MEDIA_BYTES)
    }

    /**
     * Recover a persisted manual run after Android has killed the app process.
     * A run is orphaned only when none of its selected foreground services is
     * registered with ActivityManager. Durable model/checkpoint files are untouched.
     */
    fun reconcileOrphanedRun(context: Context): Boolean {
        val unified = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val activeStates = setOf("starting", "running", "cancelling", "stopping")
        val runId = unified.getString("run_id", "").orEmpty()
        if (runId.isBlank() || unified.getString("mode", "") != "manual" ||
            unified.getString("status", "") !in activeStates) return false

        val manager = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        @Suppress("DEPRECATION")
        val runningServices = manager.getRunningServices(Int.MAX_VALUE)
            .mapNotNull { it.service?.className }.toSet()
        val selected = listOf(
            "selected_video" to OnDeviceVideoTrainingService::class.java.name,
            "selected_research" to ResearchRunService::class.java.name,
            "selected_images" to AutonomousImageTrainingService::class.java.name
        )
        if (selected.any { (key, serviceName) ->
                unified.getBoolean(key, false) && serviceName in runningServices
            }) return false

        val endedAt = android.os.SystemClock.elapsedRealtime()
        val workers = listOf(
            "selected_video" to "zypher_ondevice_training",
            "selected_research" to "zypher_research_runs",
            "selected_images" to "zypher_autonomous_image_training"
        )
        workers.forEach { (selectedKey, prefsName) ->
            if (unified.getBoolean(selectedKey, false)) {
                context.getSharedPreferences(prefsName, Context.MODE_PRIVATE).edit()
                    .putString("status", "interrupted_partial")
                    .putInt("progress", 0)
                    .putString("message", "Verwaister Lauf nach Prozessende erkannt; neuer Start ist freigegeben.")
                    .putString("phase", "Unterbrochener Lauf bereinigt")
                    .putLong("run_finished_elapsed_ms", endedAt)
                    .apply()
            }
        }
        unified.edit()
            .putBoolean("stop_requested", true)
            .putString("status", "interrupted_partial")
            .putString("phase", "Verwaister Lauf nach App-Prozessende erkannt")
            .putString("last_error", "Der vorherige App-Prozess wurde beendet, ohne den Lauf final zu markieren.")
            .putLong("finished_at_epoch_ms", System.currentTimeMillis())
            .putLong("finished_at_elapsed_ms", endedAt)
            .apply()
        runCatching { writeCompactReport(context, runId, false) }
        return true
    }

    /** Clear stale worker preferences even when the unified run was already finalized.
     * Android may remove a foreground service after its stop callback, while its worker
     * preference still says "running". Such a stale flag must not block every new start.
     */
    private fun reconcileOrphanedWorkerStatuses(context: Context) {
        val manager = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        @Suppress("DEPRECATION")
        val runningServices = manager.getRunningServices(Int.MAX_VALUE)
            .mapNotNull { it.service?.className }.toSet()
        val activeStates = setOf("starting", "running", "cancelling", "stopping")
        val endedAt = android.os.SystemClock.elapsedRealtime()
        val workers = listOf(
            Triple("zypher_ondevice_training", OnDeviceVideoTrainingService::class.java.name, "Video"),
            Triple("zypher_research_runs", ResearchRunService::class.java.name, "KI-Forschung"),
            Triple("zypher_autonomous_image_training", AutonomousImageTrainingService::class.java.name, "Bildlernen")
        )
        workers.forEach { (prefsName, serviceName, label) ->
            val workerPrefs = context.getSharedPreferences(prefsName, Context.MODE_PRIVATE)
            if (workerPrefs.getString("status", "idle") in activeStates && serviceName !in runningServices) {
                workerPrefs.edit()
                    .putString("status", "interrupted_partial")
                    .putInt("progress", 0)
                    .putString("message", "$label: Veralteter Status ohne aktiven Android-Dienst bereinigt; neuer Start ist freigegeben.")
                    .putString("phase", "Unterbrochener Workerstatus bereinigt")
                    .putLong("run_finished_elapsed_ms", endedAt)
                    .putLong("finished_at", System.currentTimeMillis())
                    .apply()
            }
        }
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
        reconcileOrphanedWorkerStatuses(context)
        reconcileOrphanedRun(context)
        if (!runVideo && !runResearch && !runImages) return "Bitte einen Lernbereich auswählen."
        if (nightRun) return "Automatische Nachtläufe sind deaktiviert."
        val videoPrefs = context.getSharedPreferences("zypher_ondevice_training", Context.MODE_PRIVATE)
        val researchPrefs = context.getSharedPreferences("zypher_research_runs", Context.MODE_PRIVATE)
        val imagePrefs = context.getSharedPreferences("zypher_autonomous_image_training", Context.MODE_PRIVATE)
        val unified = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val activeStates = setOf("starting", "running", "cancelling", "stopping")
        val existingRunId = unified.getString("run_id", "").orEmpty()
        val existingState = unified.getString("status", "idle").orEmpty()
        val joining = existingState in activeStates
        if (joining && unified.getString("mode", "") != "manual") return "Ein anderer Trainingsmodus ist noch aktiv."
        if (joining && unified.getBoolean("stop_requested", false)) return "Der aktuelle Lauf wird gerade gestoppt."

        val now = System.currentTimeMillis()
        if (!joining && ((runVideo && videoPrefs.getString("status", "idle") in activeStates) ||
            (runResearch && researchPrefs.getString("status", "idle") in activeStates) ||
            (runImages && imagePrefs.getString("status", "idle") in activeStates))) {
            return "Ein Worker meldet noch einen alten aktiven Status. Bitte erst den tatsächlichen Dienststatus prüfen."
        }
        val safeDuration = durationMs.coerceIn(5L * 60_000L, 6L * 60L * 60L * 1000L)
        val runId = if (joining) existingRunId else requestedRunId?.takeIf { it.isNotBlank() } ?: ("manual-" + UUID.randomUUID())
        if (runId.isBlank()) return "Die Lauf-ID konnte nicht erstellt werden."

        val wasVideo = joining && unified.getBoolean("selected_video", false)
        val wasResearch = joining && unified.getBoolean("selected_research", false)
        val wasImage = joining && unified.getBoolean("selected_images", false)
        val startVideo = runVideo && !wasVideo
        val startResearch = runResearch && !wasResearch
        val startImages = runImages && !wasImage
        if (!startVideo && !startResearch && !startImages) return "Dieser Lernbereich wurde für den aktuellen Lauf bereits gestartet."
        if ((startVideo && videoPrefs.getString("status", "") in activeStates) ||
            (startResearch && researchPrefs.getString("status", "") in activeStates) ||
            (startImages && imagePrefs.getString("status", "") in activeStates)) {
            return "Ein ausgewählter Worker ist noch aktiv. Es wurde nichts doppelt gestartet."
        }

        if (!joining) {
            begin(context, runId, "manual")
            unified.edit().putBoolean("selected_video", false).putBoolean("selected_research", false)
                .putBoolean("selected_images", false).putBoolean("stop_requested", false)
                .putLong("downloaded_media_bytes_video", 0L).putLong("downloaded_media_bytes_image", 0L).apply()
        }

        val editor = unified.edit()
            .putBoolean("selected_video", wasVideo || startVideo)
            .putBoolean("selected_research", wasResearch || startResearch)
            .putBoolean("selected_images", wasImage || startImages)
            .putLong("run_duration_ms", safeDuration)
            .putLong("deadline_epoch_ms", maxOf(unified.getLong("deadline_epoch_ms", 0L), now + safeDuration))
            .putString("status", "running")
            .putString("phase", "Manuell gestartete Lernbereiche laufen unabhängig")
            .putString("last_error", "")
        if (startVideo) editor.putLong("max_media_bytes_video", durationBudgetBytes(safeDuration))
            .putLong("downloaded_media_bytes_video", 0L)
        if (startImages) editor.putLong("max_media_bytes_image", ImageDownloadPolicy.perFileLimitBytes(safeDuration))
            .putLong("downloaded_media_bytes_image", 0L)
        if (startVideo) videoPrefs.edit().putInt("last_cleanup_files", 0).putLong("last_cleanup_bytes", 0L)
            .putString("last_cleanup_status", "pending").putString("last_cleanup_error", "").apply()
        if (startImages) imagePrefs.edit().putInt("last_cleanup_files", 0).putLong("last_cleanup_bytes", 0L)
            .putString("last_cleanup_status", "pending").putString("last_cleanup_error", "").apply()
        editor.apply()

        val videoIntent = Intent(context, OnDeviceVideoTrainingService::class.java)
            .setAction(OnDeviceVideoTrainingService.ACTION_START)
            .putExtra(OnDeviceVideoTrainingService.EXTRA_AUTONOMOUS_CATALOG, true)
            .putExtra(OnDeviceVideoTrainingService.EXTRA_ALLOW_MOBILE_DATA, allowMobileData)
            .putExtra(OnDeviceVideoTrainingService.EXTRA_RUN_DURATION_MS, safeDuration)
            .putExtra(OnDeviceVideoTrainingService.EXTRA_RUN_ID, runId)
            .putExtra(OnDeviceVideoTrainingService.EXTRA_NIGHT_RUN, false)
        val researchIntent = Intent(context, ResearchRunService::class.java)
            .setAction(ResearchRunService.ACTION_START)
            .putExtra(ResearchRunService.EXTRA_DURATION_MS, safeDuration)
            .putExtra(ResearchRunService.EXTRA_NIGHT_RUN, false)
            .putExtra(ResearchRunService.EXTRA_RUN_ID, runId)
            .putExtra(ResearchRunService.EXTRA_ALLOW_MOBILE_DATA, allowMobileData)
        val imageIntent = Intent(context, AutonomousImageTrainingService::class.java)
            .setAction(AutonomousImageTrainingService.ACTION_START)
            .putExtra(AutonomousImageTrainingService.EXTRA_RUN_ID, runId)
            .putExtra(AutonomousImageTrainingService.EXTRA_DURATION_MS, safeDuration)
            .putExtra(AutonomousImageTrainingService.EXTRA_ALLOW_MOBILE_DATA, allowMobileData)

        val failures = mutableListOf<String>()
        if (startVideo) runCatching { context.startForegroundService(videoIntent) }
            .onFailure { failures += "Video: " + (it.message ?: it.javaClass.simpleName) }
        if (startResearch) runCatching { context.startForegroundService(researchIntent) }
            .onFailure { failures += "KI-Forschung: " + (it.message ?: it.javaClass.simpleName) }
        if (startImages) runCatching { context.startForegroundService(imageIntent) }
            .onFailure { failures += "Bildlernen: " + (it.message ?: it.javaClass.simpleName) }
        if (failures.isNotEmpty()) {
            val message = failures.joinToString(" · ")
            unified.edit().putString("last_error", message).putString("status", "partial").apply()
            if (startVideo && failures.any { it.startsWith("Video:") }) videoPrefs.edit().putString("status", "failed_partial").apply()
            if (startResearch && failures.any { it.startsWith("KI-Forschung:") }) researchPrefs.edit().putString("status", "failed_partial").apply()
            if (startImages && failures.any { it.startsWith("Bildlernen:") }) imagePrefs.edit().putString("status", "failed_partial").apply()
            tryFinalizeManual(context, runId)
            return message
        }
        return null
    }

    fun stop(context: Context) {
        val unified = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val stoppingRunId = unified.getString("run_id", "").orEmpty()
        unified.edit()
            .putBoolean("stop_requested", true)
            .putString("status", "stopping")
            .putString("phase", "Abbruchsignal an alle ausgewählten Worker gesendet")
            .apply()
        val activeStates = setOf("starting", "running", "cancelling", "stopping")
        // Recover selected workers from their own durable state. The unified
        // ledger can be partial/stale while an individual worker is still active.
        val selected = listOf(
            Triple("zypher_ondevice_training", "selected_video",
                unified.getBoolean("selected_video", false)),
            Triple("zypher_research_runs", "selected_research",
                unified.getBoolean("selected_research", false)),
            Triple("zypher_autonomous_image_training", "selected_images",
                unified.getBoolean("selected_images", false))
        ).map { (prefsName, selectedKey, recorded) ->
            val workerActive = context.getSharedPreferences(prefsName, Context.MODE_PRIVATE)
                .getString("status", "idle") in activeStates
            val shouldStop = recorded || workerActive
            if (workerActive && !recorded) unified.edit().putBoolean(selectedKey, true).apply()
            prefsName to shouldStop
        }
        selected.filter { it.second }.forEach { (name, _) ->
            context.getSharedPreferences(name, Context.MODE_PRIVATE).edit()
                .putString("status", "stopping").apply()
        }
        if (unified.getBoolean("selected_video", false)) runCatching {
            context.startService(Intent(context, OnDeviceVideoTrainingService::class.java)
                .setAction(OnDeviceVideoTrainingService.ACTION_STOP)
                .putExtra(OnDeviceVideoTrainingService.EXTRA_RUN_ID, stoppingRunId))
        }
        if (unified.getBoolean("selected_research", false)) runCatching {
            context.startService(Intent(context, ResearchRunService::class.java)
                .setAction(ResearchRunService.ACTION_STOP)
                .putExtra(ResearchRunService.EXTRA_RUN_ID, stoppingRunId))
        }
        if (unified.getBoolean("selected_images", false)) runCatching {
            context.startService(Intent(context, AutonomousImageTrainingService::class.java)
                .setAction(AutonomousImageTrainingService.ACTION_STOP)
                .putExtra(AutonomousImageTrainingService.EXTRA_RUN_ID, stoppingRunId))
        }

        // If a worker ignores its cooperative stop request, ask Android to destroy
        // the selected foreground service after a short grace period. onDestroy()
        // in each service disconnects I/O and interrupts its worker.
        val stopVideo = unified.getBoolean("selected_video", false)
        val stopResearch = unified.getBoolean("selected_research", false)
        val stopImages = unified.getBoolean("selected_images", false)
        Handler(Looper.getMainLooper()).postDelayed({
            if (unified.getString("status", "") == "stopping" &&
                unified.getBoolean("stop_requested", false)) {
                if (stopVideo) context.stopService(Intent(context, OnDeviceVideoTrainingService::class.java))
                if (stopResearch) context.stopService(Intent(context, ResearchRunService::class.java))
                // Image cancellation is immediate too: onDestroy disconnects I/O and interrupts
                // the worker if its ACTION_STOP callback was not delivered or the worker is stuck.
                if (stopImages) context.stopService(Intent(context, AutonomousImageTrainingService::class.java))
                reconcileOrphanedRun(context)
            }
        }, 1_500L)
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
        val terminal = setOf("completed", "completed_without_training", "completed_without_learning", "paused", "partial", "stopped_partial", "interrupted_partial", "failed", "failed_partial", "budget_exhausted", "blocked_bootstrap_required", "not_selected")
        val states = listOfNotNull(
            video.getString("status", "").takeIf { runVideo },
            research.getString("status", "").takeIf { runResearch },
            image.getString("status", "").takeIf { runImages }
        )
        if (states.any { it !in terminal }) return
        val wasStopped = unified.getBoolean("stop_requested", false)
        val cleanupReady = (!runVideo || video.getString("last_cleanup_status", "") == "completed") &&
            (!runImages || image.getString("last_cleanup_status", "") == "completed")
        if (wasStopped && !cleanupReady) {
            unified.edit().putString("status", "stopping")
                .putString("phase", "Worker beendet · temporäre Dateien werden erneut geprüft")
                .putString("last_error", "Der Stopp bleibt offen, bis die temporäre Datei-Bereinigung bestätigt ist.")
                .apply()
            return
        }
        val successful = (!runVideo || video.getString("status", "") == "completed") &&
            (!runResearch || research.getString("status", "") == "completed") &&
            (!runImages || (image.getString("status", "") == "completed" && image.getInt("images_processed", 0) > 0))
        if (wasStopped) {
            if (runVideo) video.edit().putString("status", "stopped").putInt("progress", 0).apply()
            if (runResearch) research.edit().putString("status", "stopped").putInt("progress", 0).apply()
            if (runImages) image.edit().putString("status", "stopped").putInt("progress", 0).apply()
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
        val imageReportCandidate = imageReportFile?.takeIf { it.isFile }?.let { runCatching { JSONObject(it.readText()) }.getOrNull() } ?: JSONObject()
        val imageReport = imageReportCandidate.takeIf { it.optString("runId") == runId } ?: JSONObject()
        val researchReportFile = research.getString("latest_report_path", "")?.takeIf { it.isNotBlank() }?.let(::File)
        val researchReportCandidate = researchReportFile?.takeIf { it.isFile }?.let { runCatching { JSONObject(it.readText()) }.getOrNull() } ?: JSONObject()
        val researchReport = researchReportCandidate.takeIf { it.optString("runId") == runId } ?: JSONObject()
        val researchCandidates = JSONArray().apply {
            val fresh = researchReport.optJSONArray("sources") ?: JSONArray()
            val known = researchReport.optJSONArray("alreadyKnownSources") ?: JSONArray()
            for (index in 0 until fresh.length()) fresh.optJSONObject(index)?.let { put(it) }
            for (index in 0 until known.length()) known.optJSONObject(index)?.let { put(it) }
        }
        val selectedVideo = unified.getBoolean("selected_video", false)
        val selectedResearch = unified.getBoolean("selected_research", false)
        val selectedImages = unified.getBoolean("selected_images", false)
        val imageItems = imageReport.optJSONArray("items") ?: JSONArray()
        val latestVideoReportCandidate = runCatching {
            JSONObject(video.getString("autonomous_training_latest_report", "{}") ?: "{}")
        }.getOrElse { JSONObject() }
        val latestVideoReport = latestVideoReportCandidate.takeIf { it.optString("run_id") == runId } ?: JSONObject()
        // Report linkage makes missing/stale worker data distinguishable from an empty discovery result.
        val imageReportMatched = imageReportCandidate.optString("runId") == runId
        val researchReportMatched = researchReportCandidate.optString("runId") == runId
        val videoReportMatched = latestVideoReportCandidate.optString("run_id") == runId
        val imageOutcomeCounts = JSONObject().apply {
            listOf("processed", "skipped", "failed", "not_attempted").forEach { outcome ->
                var count = 0
                for (index in 0 until imageItems.length()) {
                    if (imageItems.optJSONObject(index)?.optString("outcome") == outcome) count++
                }
                put(outcome, count)
            }
        }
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
            .put("downloadLimitBytes", snapshot.maxBytes)
            .put("workerReportProvenance", JSONObject()
                .put("imageReportAvailable", imageReportFile?.isFile == true)
                .put("imageReportMatchedRunId", imageReportMatched)
                .put("imageReportEmbeddedRunId", imageReportCandidate.optString("runId"))
                .put("imageCandidateCount", imageReport.optInt("candidatesFound", imageItems.length()))
                .put("imageCandidateOutcomes", imageOutcomeCounts)
                .put("researchReportAvailable", researchReportFile?.isFile == true)
                .put("researchReportMatchedRunId", researchReportMatched)
                .put("researchReportEmbeddedRunId", researchReportCandidate.optString("runId"))
                .put("researchBootstrapRequired", researchReport.optBoolean("bootstrapRequired", false))
                .put("researchProviderDiagnostics", researchReport.optJSONArray("providerDiagnostics") ?: JSONArray())
                .put("videoReportAvailable", (video.getString("autonomous_training_latest_report", "") ?: "").isNotBlank())
                .put("videoReportMatchedRunId", videoReportMatched)
                .put("videoReportEmbeddedRunId", latestVideoReportCandidate.optString("run_id"))
                .put("workerRunIds", JSONObject()
                    .put("image", image.getString("run_id", ""))
                    .put("research", research.getString("run_id", ""))
                    .put("video", video.getString("run_id", ""))))
            .put("aiResearch", JSONObject()
                .put("status", research.getString("status", "not_run"))
                .put("progressPercent", research.getInt("progress", 0))
                .put("sourcesFound", researchReport.optInt("sourcesFound", 0))
                .put("sourcesReviewed", researchReport.optInt("sourcesReviewed", 0))
                .put("sourcesSkippedOrRejected", researchReport.optInt("sourcesRejected", 0))
                .put("sourcesAlreadyKnown", researchReport.optInt("sourcesAlreadyKnown", 0))
                .put("sourcesRequiringLicenseReview", researchReport.optInt("sourcesRequiringLicenseReview", 0))
                .put("sources", researchCandidates)
                .put("bootstrapRequired", researchReport.optBoolean("bootstrapRequired", false))
                .put("discoveryDiagnostics", researchReport.optJSONArray("providerDiagnostics") ?: JSONArray())
                .put("cyclesCompleted", researchReport.optInt("cyclesCompleted", 0))
                .put("providerCandidatesTotal", researchReport.optInt("providerCandidatesTotal", 0))
                .put("errors", researchReport.optJSONArray("errors") ?: JSONArray())
                .put("temporaryCleanupStatus", "not_required_no_temporary_media")
                .put("temporaryFilesDeleted", 0)
                .put("temporaryBytesFreed", 0L)
                .put("reportPath", research.getString("latest_report_path", "")))
            .put("imageLearning", JSONObject()
                .put("status", image.getString("status", "not_run"))
                .put("imagesProcessed", image.getInt("images_processed", 0))
                .put("imagesSkipped", image.getInt("images_skipped", 0))
                .put("imagesFailed", image.getInt("images_failed", 0))
                .put("trainingStepsBefore", imageReport.optLong("trainingStepsBefore", 0L))
                .put("trainingSteps", imageReport.optLong("trainingSteps", 0L))
                .put("trainingStepsAfter", imageReport.optLong("trainingStepsAfter", imageReport.optLong("trainingSteps", 0L)))
                .put("trainingStepsDelta", imageReport.optLong("trainingStepsDelta", 0L))
                .put("parameterCount", imageReport.optInt("parameterCount", 0))
                .put("changedParametersMaxPerImage", imageReport.optInt("changedParametersMaxPerImage", 0))
                .put("searchProviderDiagnostics", imageReport.optJSONObject("searchProviderDiagnostics") ?: JSONObject())
                .put("candidateProvenance", imageReport.optJSONObject("candidateProvenance") ?: JSONObject())
                .put("searchProviderRuntime", imageReport.optJSONObject("searchProviderRuntime") ?: JSONObject())
                .put("imageRightsApiDiagnostics", imageReport.optJSONObject("imageRightsApiDiagnostics") ?: JSONObject())
                .put("rightsApiCandidatePipeline", imageReport.optJSONObject("rightsApiCandidatePipeline") ?: JSONObject())
                .put("bootstrapSearchHistory", imageReport.optJSONArray("bootstrapSearchHistory") ?: JSONArray())
                .put("licenseReviewOpen", imageReport.optInt("licenseReviewOpen", 0))
                .put("trainingEligibleSources", imageReport.optInt("trainingEligibleSources", 0))
                .put("checkpointFileSha256Before", imageReport.optString("checkpointFileSha256Before", ""))
                .put("checkpointFileSha256After", imageReport.optString("checkpointFileSha256After", ""))
                .put("archivesDownloaded", imageReport.optInt("archivesDownloaded", 0))
                .put("archiveEntriesInspected", imageReport.optInt("archiveEntriesInspected", 0))
                .put("archiveEntriesSkipped", imageReport.optInt("archiveEntriesSkipped", 0))
                .put("archiveImagesExtracted", imageReport.optInt("archiveImagesExtracted", 0))
                .put("archiveImagesTrained", imageReport.optInt("archiveImagesTrained", 0))
                .put("archiveImagesExtractedBytes", imageReport.optLong("archiveImagesExtractedBytes", 0L))
                .put("archiveSkipReasons", imageReport.optJSONObject("archiveSkipReasons") ?: JSONObject())
                .put("optimizerUpdates", imageReport.optLong("optimizerUpdates", 0L))
                .put("elapsedMs", imageReport.optLong("elapsedMs", 0L))
                .put("targetDurationMs", imageReport.optLong("targetDurationMs", 0L))
                .put("completionReason", imageReport.optString("completionReason", "not_run"))
                .put("averageLossBefore", if (selectedImages) imageReport.opt("averageLossBefore") ?: JSONObject.NULL else JSONObject.NULL)
                .put("averageLossAfter", if (selectedImages) imageReport.opt("averageLossAfter") ?: JSONObject.NULL else JSONObject.NULL)
                .put("checkpointReloadVerified", imageReport.optBoolean("checkpointReloadVerified", false))
                .put("modelSha256", imageReport.optString("modelSha256", ""))
                .put("sources", imageItems)
                .put("candidateCount", imageReport.optInt("candidatesFound", imageItems.length()))
                .put("candidateOutcomes", imageOutcomeCounts)
                .put("candidateOutcomesRecorded", imageReport.optInt("candidateOutcomesRecorded", imageItems.length()))
                .put("notAttemptedSources", imageReport.optInt("notAttemptedSources", imageOutcomeCounts.optInt("not_attempted", 0)))
                .put("unclassifiedCandidateCount", imageReport.optInt("unclassifiedCandidateCount", 0))
                .put("discoveryBootstrapRequired", imageReport.optBoolean("discoveryBootstrapRequired", false))
                .put("discoveryPagesVisited", imageReport.optInt("discoveryPagesVisited", 0))
                .put("discoveryPagesAttempted", imageReport.optInt("discoveryPagesAttempted", 0))
                .put("discoveryLinksQueued", imageReport.optInt("discoveryLinksQueued", 0))
                .put("discoveryFrontierRemaining", imageReport.optInt("discoveryFrontierRemaining", 0))
                .put("discoveryErrors", imageReport.optJSONArray("discoveryErrors") ?: JSONArray())
                .put("allowMobileData", imageReport.optBoolean("allowMobileData", image.getBoolean("allow_mobile_data", false)))
                .put("networkDiagnostics", imageReport.optJSONObject("networkDiagnostics")
                    ?: runCatching { JSONObject(image.getString("network_diagnostics", "{}").orEmpty()) }.getOrElse { JSONObject() })
                .put("lastError", imageReport.optString("lastError", image.getString("last_error", "").orEmpty()))
                .put("temporaryCleanupStatus", image.getString("last_cleanup_status", "not_run"))
                .put("temporaryFilesDeleted", image.getInt("last_cleanup_files", 0))
                .put("temporaryBytesFreed", image.getLong("last_cleanup_bytes", 0L))
                .put("temporaryFilesRemaining", image.getInt("last_cleanup_remaining_files", -1).takeIf { it >= 0 }?.let { it } ?: JSONObject.NULL)
                .put("temporaryCleanupError", image.getString("last_cleanup_error", ""))
                .put("reportPath", image.getString("latest_report_path", "")))
            .put("videoLearning", JSONObject()
                .put("status", video.getString("status", "not_run"))
                .put("progressPercent", video.getInt("progress", 0))
                .put("videosTrained", latestVideoReport.optInt("videos_trained", 0))
                .put("videosSkipped", latestVideoReport.optInt("videos_skipped", 0))
                .put("failures", latestVideoReport.optInt("failures", 0))
                .put("failureDetails", latestVideoReport.optJSONArray("failure_details") ?: JSONArray())
                .put("failureDetailsTruncated", latestVideoReport.optBoolean("failure_details_truncated", false))
                .put("lastFailure", latestVideoReport.optString("last_failure", ""))
                .put("catalogSearchPages", latestVideoReport.optInt("catalog_search_pages", 0))
                .put("catalogCandidatesFound", latestVideoReport.optInt("catalog_candidates_found", 0))
                .put("downloadAttempts", latestVideoReport.optInt("download_attempts", 0))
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
