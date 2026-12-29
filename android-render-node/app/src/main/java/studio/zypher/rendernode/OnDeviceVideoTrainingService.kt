package studio.zypher.rendernode

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.media.MediaCodecList
import android.media.MediaExtractor
import android.media.MediaFormat
import android.os.SystemClock
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.ConcurrentHashMap

/**
 * Source-aware ingestion with runtime-verified native Theora decoding with explicit mobile-data consent and verifiable on-device learning.
 * Both user-selected local MP4 files and approved dataset clips are decoded
 * on-device; only model weights and provenance/checkpoint data are retained.
 */
class OnDeviceVideoTrainingService : Service() {
    private class LearningTimeExpiredException : Exception("Gewählte Lernzeit ist abgelaufen.")
    @Volatile private var autonomousDeadlineElapsedRealtime: Long = Long.MAX_VALUE
    private val cancelled = AtomicBoolean(false)
    private val activeConnections = ConcurrentHashMap.newKeySet<HttpURLConnection>()

    private fun trackConnection(connection: HttpURLConnection): HttpURLConnection {
        activeConnections.add(connection)
        return connection
    }

    private fun disconnectConnection(connection: HttpURLConnection) {
        activeConnections.remove(connection)
        PublicWebMediaCatalog.disconnectPublicConnection(connection)
    }

    private fun disconnectActiveConnections() {
        activeConnections.toList().forEach(::disconnectConnection)
    }
    @Volatile private var workerActive = false
    @Volatile private var currentNightRun = false
    @Volatile private var activeRunId: String? = null
    @Volatile private var workerThread: Thread? = null
    private var wakeLock: PowerManager.WakeLock? = null
    @Volatile private var autonomousMaxVideoBytes: Long = 100L * 1024L * 1024L
    private val prefs by lazy { getSharedPreferences(PREFS, MODE_PRIVATE) }

    override fun onCreate() {
        super.onCreate()
        createChannel()
        startForeground(NOTIFICATION_ID, notification("Core ${BuildConfig.CORE_VERSION} wird vorbereitet", "Webvideo-Import und On-Device-Lernen", 0))
        val power = getSystemService(POWER_SERVICE) as PowerManager
        wakeLock = power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "ZypherAI:OnDeviceVideoPreparation").apply {
            setReferenceCounted(false)
            acquire(7L * 60L * 60L * 1000L)
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            // A delayed stop command must never affect a newer run that reused this
            // service instance or started after the previous instance was destroyed.
            val requestedStopRunId = intent.getStringExtra(EXTRA_RUN_ID)
            val currentStoredRunId = prefs.getString("run_id", "").orEmpty()
            val currentServiceRunId = activeRunId?.takeIf { it.isNotBlank() } ?: currentStoredRunId
            if (!requestedStopRunId.isNullOrBlank() && requestedStopRunId != currentServiceRunId) {
                if (!workerActive) {
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    stopSelf(startId)
                }
                return START_NOT_STICKY
            }
            // Notification-originated stop commands have no run ID and intentionally
            // target the currently active run.
            if (activeRunId.isNullOrBlank()) {
                activeRunId = prefs.getString("run_id", "")?.takeIf { it.isNotBlank() }
            }
            if (workerActive) {
                cancelled.set(true)
                PublicWebMediaCatalog.cancelActiveRequests()
                disconnectActiveConnections()
                workerThread?.interrupt()
                update("Stopp angefordert", "Der aktuelle Clip wird abgebrochen; Checkpoints bleiben erhalten.", prefs.getInt("progress", 0), "cancelling")
            } else {
                runCatching { cleanupLegacyVideoArtifacts() }
                update("Gesamttraining gestoppt", "Kein aktiver Video-Worker. Checkpoints bleiben erhalten.", 0, "stopped_partial")
                prefs.edit().putLong("run_finished_elapsed_ms", SystemClock.elapsedRealtime()).apply()
                activeRunId?.takeIf { it.isNotBlank() }?.let { UnifiedAutonomousTrainingCoordinator.tryFinalizeManual(this, it) }
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf(startId)
            }
            return START_NOT_STICKY
        }
        if (intent?.action == ACTION_START && !workerActive) {
            cancelled.set(false)
            workerActive = true
            val localVideoUri = intent.getStringExtra(EXTRA_LOCAL_VIDEO_URI)
            val webVideoUrl = intent.getStringExtra(EXTRA_WEB_VIDEO_URL)
            val autonomousCatalog = intent.getBooleanExtra(EXTRA_AUTONOMOUS_CATALOG, false)
            currentNightRun = intent.getBooleanExtra(EXTRA_NIGHT_RUN, false)
            val allowMobileData = intent.getBooleanExtra(EXTRA_ALLOW_MOBILE_DATA, false)
            val intentDurationMs = intent.getLongExtra(EXTRA_RUN_DURATION_MS, DEFAULT_AUTONOMOUS_DURATION_MS)
            val testMode = intent.getBooleanExtra(EXTRA_TEST_MODE, false)
            val datasetRole = intent.getStringExtra(EXTRA_DATASET_ROLE)?.takeIf { it in setOf(DATASET_ROLE_QUALITY, DATASET_ROLE_HOLDOUT_BEFORE, DATASET_ROLE_HOLDOUT_AFTER) } ?: DATASET_ROLE_STANDARD
            val runId = intent.getStringExtra(EXTRA_RUN_ID)?.takeIf { it.isNotBlank() }
                ?: java.util.UUID.randomUUID().toString()
            activeRunId = runId
            prefs.edit()
                .putString("run_id", runId)
                .putString("title", when { autonomousCatalog -> "Autonomes Web-Training gestartet"; !webVideoUrl.isNullOrBlank() -> "Webvideo-Import gestartet"; !localVideoUri.isNullOrBlank() -> "Lokaler Videoimport gestartet"; else -> "Streaming-Lernlauf gestartet" })
                .putString("message", "Android-Trainingsdienst hat den neuen Lauf übernommen.")
                .putString("status", "running")
                .putInt("progress", 0)
                .putLong("run_started_elapsed_ms", SystemClock.elapsedRealtime())
                .putLong("run_finished_elapsed_ms", 0L)
                .putLong("updated_at", System.currentTimeMillis())
                .apply()
            val thread = Thread({ runPipeline(startId, localVideoUri, testMode, webVideoUrl, autonomousCatalog, allowMobileData, intentDurationMs, datasetRole) }, "ZypherOnDeviceData")
            workerThread = thread
            thread.start()
        } else if (intent?.action == ACTION_START && workerActive) {
            update("Bereits ein Lauf aktiv", "Der neue Auftrag wurde nicht gestartet, weil ein Video-/Streaming-Lauf noch arbeitet. Bitte den aktiven Lauf abschließen lassen.", prefs.getInt("progress", 0), "busy")
        }
        return START_NOT_STICKY
    }

    private fun runPipeline(startId: Int, localVideoUri: String?, testMode: Boolean, webVideoUrl: String? = null, autonomousCatalog: Boolean = false, allowMobileData: Boolean = false, intentDurationMs: Long = DEFAULT_AUTONOMOUS_DURATION_MS, datasetRole: String = DATASET_ROLE_STANDARD) {
        try {
            // Recover temporary video files left behind by a force-stop or process crash.
            // Current-run files do not exist yet at this point.
            cleanupLegacyVideoArtifacts()
            if (autonomousCatalog) {
                processAutonomousCatalog(allowMobileData, intentDurationMs)
                return
            }
            if (!webVideoUrl.isNullOrBlank()) {
                processPublicWebVideo(webVideoUrl, testMode)
                return
            }
            if (!localVideoUri.isNullOrBlank()) {
                processUserSelectedVideo(localVideoUri, testMode, datasetRole = datasetRole)
                return
            }
            update("Streaming-Quelle wird geprüft", "Prüfe Netzwerk, freien Speicher und die offizielle Datensatzlizenz.", 1, "running")
            checkStreamingStorage()
            val checkpoint = loadStreamingCheckpoint()
            val completed = checkpoint.optJSONArray("completed") ?: JSONArray()
            val completedIds = (0 until completed.length()).map { completed.getString(it) }.toMutableSet()
            val datasetRights = fetchDatasetRights()
            val tree = listDatasetFiles()
            if (cancelled.get()) throw InterruptedException("Streaming pausiert")

            val allVideos = tree.mapNotNull { rawPath ->
                val path = rawPath.trim().replace('\\', '/').trimStart('/')
                when {
                    path.startsWith("data/train/") && path.endsWith("/animation.mp4") -> path
                    path.startsWith("train/") && path.endsWith("/animation.mp4") -> "data/$path"
                    else -> null
                }
            }.distinct().sorted()
            if (allVideos.isEmpty()) {
                throw IllegalStateException("Keine Trainingsclips unter data/train gefunden. Hugging-Face-Dateiliste enthielt ${tree.size} Einträge.")
            }

            val videos = allVideos.filter { path ->
                val clipId = path.removeSuffix("/animation.mp4").substringAfterLast('/')
                !completedIds.contains(clipId)
            }

            if (videos.isEmpty()) {
                update("Streaming-Datensatz bereits verarbeitet", "${completedIds.size} Clips abgeschlossen · Modellgewichte bleiben lokal erhalten.", 100, "completed")
                return
            }

            val learner = StreamingTemporalLearner(File(filesDir, "zypher-training"))
            for ((position, videoPath) in videos.withIndex()) {
                if (cancelled.get()) break
                val clipId = videoPath.removeSuffix("/animation.mp4").substringAfterLast('/')
                if (completedIds.contains(clipId)) continue

                update("Clip wird lokal zwischengespeichert", "${position + 1} von ${videos.size} · Lizenz und Provenienz werden geprüft.", 2, "running")
                val metadataPath = videoPath.removeSuffix("animation.mp4") + "metadata.json"
                val metadata = fetchMetadata(metadataPath)
                val effectiveLicense = validateRights(metadata, datasetRights.license)
                val cachedVideo = downloadFile(videoPath, File(cacheDir, "$clipId.animation.mp4"))
                val fileBytes = cachedVideo.length()
                val videoSha256 = sha256(cachedVideo)
                val retriever = MediaMetadataRetriever()
                var extracted = 0
                var streamBytes = fileBytes
                var durationMs = 0L
                var mime = "unbekannt"
                var durationReader = "MediaMetadataRetriever (lokale Cache-Datei)"
                val beforeModel = learner.captureSnapshot()
                val validationSamples = ArrayList<TemporalValidationSample>()
                try {
                    // Decode only from a complete, size-checked local file. This removes
                    // HTTP redirect/range semantics from Android's MP4 demuxer entirely.
                    retriever.setDataSource(cachedVideo.absolutePath)
                    durationMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
                    mime = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_MIMETYPE) ?: "unbekannt"
                    if (durationMs < 250L) {
                        val fallback = readDurationFromMp4(cachedVideo)
                        durationMs = fallback.first
                        if (mime == "unbekannt") mime = fallback.second
                        durationReader = "ISO-BMFF mvhd/mdhd (lokale Cache-Datei)"
                    }
                    if (durationMs < 250L) {
                        throw IllegalStateException("Lokale MP4-Datei ohne lesbare Dauer: $clipId · Dauer=${durationMs}ms · MIME=$mime · Bytes=$fileBytes · SHA-256=$videoSha256 · Dauerleser=$durationReader")
                    }

                    val count = minOf(FRAMES_PER_CLIP, (durationMs / 250L).toInt().coerceAtLeast(2))
                    val options = intArrayOf(
                        MediaMetadataRetriever.OPTION_CLOSEST_SYNC,
                        MediaMetadataRetriever.OPTION_CLOSEST,
                        MediaMetadataRetriever.OPTION_PREVIOUS_SYNC,
                        MediaMetadataRetriever.OPTION_NEXT_SYNC
                    )
                    var hasPreviousFrame = false
                    var temporalPairIndex = 0
                    learner.beginClip()
                    for (i in 0 until count) {
                        if (cancelled.get()) throw InterruptedException("Streaming pausiert")
                        if (SystemClock.elapsedRealtime() >= autonomousDeadlineElapsedRealtime) throw LearningTimeExpiredException()
                        val timeUs = ((durationMs - 1L).coerceAtLeast(1L) * 1000L * i / (count - 1).coerceAtLeast(1))
                        var bitmap: Bitmap? = null
                        for (option in options) {
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
                                try { bitmap = retriever.getScaledFrameAtTime(timeUs, option, 128, 128) } catch (_: Exception) {}
                            }
                            if (bitmap == null) {
                                try { bitmap = retriever.getFrameAtTime(timeUs, option) } catch (_: Exception) {}
                            }
                            if (bitmap != null) break
                        }
                        val original = bitmap ?: continue
                        val scaled = if (original.width > 128 || original.height > 128) {
                            val ratio = minOf(128f / original.width, 128f / original.height)
                            Bitmap.createScaledBitmap(original, (original.width * ratio).toInt().coerceAtLeast(1),
                                (original.height * ratio).toInt().coerceAtLeast(1), true)
                                .also { if (it !== original) original.recycle() }
                        } else original
                        try {
                            val trainPair = !hasPreviousFrame || (temporalPairIndex + 1) % 5 != 0
                            val holdout = learner.observeWithHoldout(scaled, trainPair)
                            if (hasPreviousFrame) {
                                if (holdout != null) validationSamples.add(holdout)
                                temporalPairIndex++
                            } else {
                                hasPreviousFrame = true
                            }
                            extracted++
                        } finally { scaled.recycle() }
                    }
                    learner.endClip()
                    if (extracted < 2) {
                        throw IllegalStateException("Zu wenige Frames aus lokaler Cache-Datei extrahiert: $extracted/$count · Dauer=${durationMs}ms · MIME=$mime · Auflösung=${retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)}x${retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)} · Bytes=$fileBytes · SHA-256=$videoSha256")
                    }
                } finally {
                    try { retriever.release() } catch (_: Exception) {}
                    cachedVideo.delete()
                    File(cachedVideo.absolutePath + ".part").delete()
                }

                val validationBeforeLoss = learner.evaluate(beforeModel, validationSamples)
                val modelDelta = learner.measureChange(beforeModel)
                learner.save()
                val validationAfterLoss = learner.evaluate(learner.captureSnapshot(), validationSamples)
                val persistedHash = StreamingTemporalLearner(File(filesDir, "zypher-training")).captureSnapshot().sha256
                if (persistedHash != modelDelta.afterSha256) {
                    throw IllegalStateException("Gespeicherte Modellgewichte stimmen nicht mit dem trainierten Zustand überein.")
                }
                completedIds.add(clipId)
                completed.put(clipId)
                checkpoint.put("completed", completed)
                checkpoint.put("source", SOURCE_ID)
                checkpoint.put("dataset_revision", datasetRights.revision)
                checkpoint.put("pipeline", "zypher-streaming-learning-v0.17")
                checkpoint.put("training_steps", learner.trainingSteps)
                checkpoint.put("model_sha256", modelDelta.afterSha256)
                checkpoint.put("model_sha256_before_last_clip", modelDelta.beforeSha256)
                checkpoint.put("model_changed_parameters_last_clip", modelDelta.changedParameters)
                checkpoint.put("model_parameter_count", modelDelta.parameterCount)
                checkpoint.put("model_delta_l2_last_clip", modelDelta.l2Delta)
                checkpoint.put("gradient_l2_last_clip", learner.lastGradientL2)
                checkpoint.put("gradient_finite_last_clip", learner.lastGradientFinite)
                checkpoint.put("optimizer_updates_last_clip", learner.optimizerUpdates)
                checkpoint.put("training_execution_device", "Android CPU · no GPU training claim")
                checkpoint.put("model_persistence_verified", true)
                checkpoint.put("validation_samples_last_clip", validationSamples.size)
                checkpoint.put("validation_loss_before_last_clip", validationBeforeLoss ?: JSONObject.NULL)
                checkpoint.put("validation_loss_after_last_clip", validationAfterLoss ?: JSONObject.NULL)
                checkpoint.put("validation_improved_last_clip", validationBeforeLoss != null && validationAfterLoss != null && validationAfterLoss < validationBeforeLoss)
                checkpoint.put("last_loss", learner.lastLoss.toDouble())
                checkpoint.put("model_file", "streaming-temporal-model-v001.bin")
                checkpoint.put("model_bytes", learner.modelBytes())
                checkpoint.put("streamed_bytes", checkpoint.optLong("streamed_bytes", 0L) + streamBytes)
                checkpoint.put("storage_policy", "model_weights_checkpoint_and_provenance_only")
                val records = checkpoint.optJSONArray("records") ?: JSONArray()
                records.put(JSONObject()
                    .put("clip_id", clipId)
                    .put("source_id", SOURCE_ID)
                    .put("source_url", "https://huggingface.co/datasets/$SOURCE_ID")
                    .put("creator_url", metadata.optString("url"))
                    .put("license", effectiveLicense)
                    .put("license_source", if (metadata.optString("license", "").isBlank()) "huggingface_dataset_card" else "clip_metadata")
                    .put("dataset_revision", datasetRights.revision)
                    .put("stream_mode", "verified_local_cache")
                    .put("downloaded_bytes", streamBytes)
                    .put("video_file_bytes", fileBytes)
                    .put("video_sha256", videoSha256)
                    .put("duration_reader", durationReader)
                    .put("frame_count_processed", extracted)
                    .put("training_steps_after_clip", learner.trainingSteps)
                    .put("model_sha256_before", modelDelta.beforeSha256)
                    .put("model_sha256_after", modelDelta.afterSha256)
                    .put("model_changed_parameters", modelDelta.changedParameters)
                    .put("model_parameter_count", modelDelta.parameterCount)
                    .put("model_delta_l2", modelDelta.l2Delta)
                    .put("gradient_l2", learner.lastGradientL2)
                    .put("gradient_finite", learner.lastGradientFinite)
                    .put("optimizer_updates", learner.optimizerUpdates)
                    .put("training_execution_device", "Android CPU")
                    .put("model_persistence_verified", true)
                    .put("validation_samples", validationSamples.size)
                    .put("validation_loss_before", validationBeforeLoss ?: JSONObject.NULL)
                    .put("validation_loss_after", validationAfterLoss ?: JSONObject.NULL)
                    .put("validation_loss_delta", if (validationBeforeLoss != null && validationAfterLoss != null) validationAfterLoss - validationBeforeLoss else JSONObject.NULL)
                    .put("validation_improved", validationBeforeLoss != null && validationAfterLoss != null && validationAfterLoss < validationBeforeLoss)
                    .put("model_file", "streaming-temporal-model-v001.bin")
                    .put("raw_video_saved", false)
                    .put("frames_saved", false)
                    .put("split", "train"))
                checkpoint.put("records", records)
                saveStreamingCheckpoint(checkpoint)

                val progress = (completedIds.size * 100 / allVideos.size).coerceIn(1, 99)
                update(
                    "Stream-Clip gelernt",
                    "${completedIds.size} von ${allVideos.size} Clips · $extracted Frames · ${learner.trainingSteps} Lernschritte · ${modelDelta.changedParameters}/${modelDelta.parameterCount} Parameter verändert · Validierung ${validationSamples.size} Paare: ${validationBeforeLoss ?: "n/a"} → ${validationAfterLoss ?: "n/a"} · Modellhash geprüft · ${streamBytes / 1024} KB übertragen · Modell ${learner.modelBytes()} Bytes",
                    progress,
                    "running"
                )
            }

            learner.save()
            val overallProgress = (completedIds.size * 100 / allVideos.size).coerceIn(0, 100)
            checkpoint.put("training_steps", learner.trainingSteps)
            checkpoint.put("last_loss", learner.lastLoss.toDouble())
            checkpoint.put("model_bytes", learner.modelBytes())
            saveStreamingCheckpoint(checkpoint)
            if (cancelled.get()) {
                update("Streaming pausiert", "${completedIds.size} Clips abgeschlossen · ${learner.trainingSteps} Lernschritte gespeichert. Fortsetzung möglich.", overallProgress, "paused")
            } else if (completedIds.size < allVideos.size) {
                update("Streaming-Batch abgeschlossen", "${completedIds.size} von ${allVideos.size} Clips · ${learner.trainingSteps} Lernschritte. Nächster Start setzt fort.", overallProgress, "paused")
            } else {
                update("Streaming-Datensatz verarbeitet", "${completedIds.size} Clips · ${learner.trainingSteps} Lernschritte · nur Modellgewichte und Checkpoints gespeichert.", 100, "completed")
            }
        } catch (error: Throwable) {
            if (cancelled.get() || error is InterruptedException || error is java.io.InterruptedIOException) {
                update(if (autonomousCatalog) "Autonomes Web-Training pausiert" else "Streaming pausiert", "Checkpoint und Modellgewichte bleiben erhalten. Beim nächsten Start wird fortgesetzt.", prefs.getInt("progress", 0), "paused")
            } else {
                val failureTitle = when {
                    autonomousCatalog -> "Autonomes Web-Training fehlgeschlagen"
                    !localVideoUri.isNullOrBlank() -> "Lokaler Videoimport fehlgeschlagen"
                    else -> "Streaming fehlgeschlagen"
                }
                val failureMessage = "Der Lauf wurde durch einen internen Fehler beendet. Details stehen im Abschlussbericht."
                prefs.edit().putString("last_error", failureMessage).putLong("last_error_at", System.currentTimeMillis()).apply()
                update(failureTitle, failureMessage, prefs.getInt("progress", 0), "failed")
            }
        } finally {
            runCatching { cleanupLegacyVideoArtifacts() }.onFailure { error ->
                prefs.edit().putString("last_cleanup_error", error.message ?: error.javaClass.simpleName).apply()
            }
            workerActive = false
            workerThread = null
            activeRunId?.takeIf { it.isNotBlank() }?.let { UnifiedAutonomousTrainingCoordinator.tryFinalizeManual(this, it) }
            wakeLock?.let { if (it.isHeld) it.release() }
            wakeLock = null
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf(startId)
        }
    }

    /**
     * Duration fallback reads ISO-BMFF box headers directly from bounded HTTP
     * byte ranges. It finds moov even when it follows a large mdat, then reads
     * mvhd/mdhd timing fields without asking Android extractors to infer them.
     */
    private fun readDurationFromMp4(videoFile: File): Pair<Long, String> {
        val source = FileMediaDataSource(videoFile)
        return try {
            Mp4DurationReader.read(source)
        } finally {
            try { source.close() } catch (_: Exception) {}
        }
    }

    private fun fetchMetadata(path: String): JSONObject {
        val encoded = path.split('/').joinToString("/") { URLEncoder.encode(it, "UTF-8").replace("+", "%20") }
        val url = URL("https://huggingface.co/datasets/$SOURCE_ID/resolve/main/$encoded")
        val connection = openPinnedSourceConnection(
            url.toString(), 15_000, 20_000,
            mapOf("User-Agent" to "ZypherAI-Android/1.9.15")
        )
        try {
            if (connection.responseCode !in 200..299) {
                throw IllegalStateException("Clip-Metadaten nicht erreichbar (HTTP ${connection.responseCode}).")
            }
            val bytes = connection.inputStream.use { it.readBytes() }
            if (bytes.size > 256 * 1024) throw IllegalStateException("Clip-Metadaten überschreiten das 256-KB-Limit.")
            return JSONObject(bytes.toString(Charsets.UTF_8))
        } finally {
            disconnectConnection(connection)
        }
    }

        private fun checkStreamingStorage(allowMobileData: Boolean = false) {
        val free = filesDir.usableSpace
        if (free < 64L * 1024L * 1024L) {
            throw IllegalStateException("Weniger als 64 MB freier Speicher. Streaming wird vorsorglich gestoppt.")
        }
        val connectivity = getSystemService(CONNECTIVITY_SERVICE) as android.net.ConnectivityManager
        val network = connectivity.activeNetwork
        val capabilities = network?.let { connectivity.getNetworkCapabilities(it) }
        val onWifi = capabilities?.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI) == true
        val onCellular = capabilities?.hasTransport(android.net.NetworkCapabilities.TRANSPORT_CELLULAR) == true
        if (!onWifi && !(allowMobileData && onCellular)) {
            val reason = if (onCellular) {
                "Mobile Daten wurden für diesen Lauf nicht freigegeben. Bitte WLAN verbinden oder den Lauf mit ausdrücklicher Datenfreigabe neu starten."
            } else {
                "Keine geeignete Netzwerkverbindung. Bitte WLAN verbinden oder mobile Daten für diesen Lauf ausdrücklich freigeben."
            }
            throw IllegalStateException(reason)
        }
        val battery = registerReceiver(null, android.content.IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val level = battery?.getIntExtra("level", -1) ?: -1
        val scale = battery?.getIntExtra("scale", 100) ?: 100
        val percent = if (level >= 0 && scale > 0) level * 100 / scale else 100
        val batteryStatus = battery?.getIntExtra(android.os.BatteryManager.EXTRA_STATUS, -1) ?: -1
        val charging = batteryStatus == android.os.BatteryManager.BATTERY_STATUS_CHARGING ||
            batteryStatus == android.os.BatteryManager.BATTERY_STATUS_FULL
        val power = getSystemService(POWER_SERVICE) as PowerManager
        if (percent in 0..24 && !charging) throw IllegalStateException("Akku unter 25 %. Bitte laden und erneut starten.")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && power.currentThermalStatus >= PowerManager.THERMAL_STATUS_SEVERE) {
            throw IllegalStateException("Smartphone ist zu heiß. Abkühlen lassen und später erneut starten.")
        }
    }

    private fun cleanupLegacyVideoArtifacts() {
        // Only known temporary ingestion paths are eligible. Model weights,
        // checkpoints, provenance and source reports are deliberately excluded.
        var deletedFiles = 0
        var deletedBytes = 0L
        fun deleteTemporary(file: File) {
            if (!file.exists()) return
            val bytes = if (file.isFile) file.length() else file.walkTopDown().filter { it.isFile }.sumOf { it.length() }
            val removed = if (file.isDirectory) file.deleteRecursively() else file.delete()
            if (!removed) throw IllegalStateException("Temporäre Datei konnte nicht gelöscht werden: ${file.name}")
            deletedFiles++
            deletedBytes += bytes
        }
        try {
            val legacyFrames = File(filesDir, "zypher-training/frames")
            deleteTemporary(legacyFrames)
            cacheDir.listFiles()?.filter { file ->
                file.isFile && (
                    file.name.endsWith(".animation.mp4") ||
                    file.name.endsWith(".animation.mp4.part") ||
                    (file.name.startsWith("zypher_web_") && file.name.endsWith(".video")) ||
                    file.name.endsWith(".import") ||
                    file.name.endsWith(".metadata.json") ||
                    file.name.endsWith(".metadata.json.part")
                )
            }?.forEach(::deleteTemporary)
            File(filesDir, "zypher-training/web-downloads").listFiles()?.filter { file ->
                file.isFile && (file.name.endsWith(".part") || file.name.endsWith(".video"))
            }?.forEach(::deleteTemporary)
            val remainingFiles = listOf(
                File(filesDir, "zypher-training/frames"),
                File(filesDir, "zypher-training/web-downloads")
            ).sumOf { root ->
                if (!root.exists()) 0 else root.walkTopDown().count { file ->
                    file.isFile && (file.name.endsWith(".part") || file.name.endsWith(".video") ||
                        file.name.endsWith(".animation.mp4") || file.name.endsWith(".import"))
                }
            }
            if (remainingFiles > 0) throw IllegalStateException("Video-Bereinigung unvollständig: $remainingFiles temporäre Dateien verbleiben.")
            prefs.edit()
                .putInt("last_cleanup_files", deletedFiles)
                .putLong("last_cleanup_bytes", deletedBytes)
                .putInt("last_cleanup_remaining_files", remainingFiles)
                .putLong("last_cleanup_at", System.currentTimeMillis())
                .putString("last_cleanup_status", "completed")
                .putString("last_cleanup_error", "")
                .apply()
        } catch (error: Throwable) {
            prefs.edit()
                .putInt("last_cleanup_files", deletedFiles)
                .putLong("last_cleanup_bytes", deletedBytes)
                .putLong("last_cleanup_at", System.currentTimeMillis())
                .putString("last_cleanup_status", "failed")
                .putString("last_cleanup_error", error.message ?: error.javaClass.simpleName)
                .apply()
            throw error
        }
    }

    private fun loadStreamingCheckpoint(): JSONObject {
        val file = File(filesDir, "zypher-training/streaming-checkpoint.json")
        return if (file.isFile) JSONObject(file.readText()) else JSONObject()
    }

    private fun saveStreamingCheckpoint(checkpoint: JSONObject) {
        val file = File(filesDir, "zypher-training/streaming-checkpoint.json")
        file.parentFile?.mkdirs()
        val temporary = File(file.absolutePath + ".tmp")
        FileOutputStream(temporary).use { output ->
            output.write(checkpoint.toString().toByteArray(Charsets.UTF_8))
            output.fd.sync()
        }
        try {
            java.nio.file.Files.move(
                temporary.toPath(),
                file.toPath(),
                java.nio.file.StandardCopyOption.REPLACE_EXISTING,
                java.nio.file.StandardCopyOption.ATOMIC_MOVE
            )
        } catch (error: Exception) {
            temporary.delete()
            throw IllegalStateException("Streaming-Checkpoint konnte nicht atomar gespeichert werden.", error)
        }
    }

    /**
     * Imports one user-selected clip into the on-device learner.
     * The source file is temporary; decoded frames stay in memory.
     */
    private fun isPrivateNetworkHost(host: String): Boolean {
        if (host == "localhost" || host.endsWith(".localhost") || host.endsWith(".local")) return true
        return try {
            java.net.InetAddress.getAllByName(host).any { address ->
                address.isAnyLocalAddress || address.isLoopbackAddress ||
                    address.isLinkLocalAddress || address.isSiteLocalAddress || address.isMulticastAddress
            }
        } catch (_: Exception) {
            true
        }
    }



    private fun safeDisplayUrl(raw: String): String {
        return try {
            val parsed = java.net.URI(raw.trim())
            java.net.URI(parsed.scheme, parsed.userInfo, parsed.host, parsed.port, parsed.path, null, null).toString()
        } catch (_: Exception) {
            raw.substringBefore('?').substringBefore('#').take(240)
        }
    }


    /**
     * Ogg has no single codec: inspect the first packet of each logical bitstream.
     * This bounded parser reads up to 64 MiB so common archive clips can be scanned past large leading pages. It identifies headers only; it does not decode media.
     */
    private fun inspectOggLogicalStreams(file: File): JSONObject {
        val result = JSONObject()
        val streams = JSONArray()
        val packetBuffers = mutableMapOf<Long, java.io.ByteArrayOutputStream>()
        val identified = mutableSetOf<Long>()
        var pages = 0
        var bytesScanned = 0
        var parseOffset = 0
        var readCalls = 0
        var readError = ""
        var parseError = ""
        val requestedBytes = minOf(file.length(), 64L * 1024L * 1024L)
        val readBuffer = ByteArray(requestedBytes.toInt())
        val data = try {
            file.inputStream().use { input ->
                while (bytesScanned < readBuffer.size) {
                    val count = input.read(readBuffer, bytesScanned, readBuffer.size - bytesScanned)
                    if (count < 0) break
                    if (count == 0) {
                        readError = "Dateistream lieferte unerwartet 0 Bytes bei einem nichtleeren Leseauftrag."
                        break
                    }
                    readCalls++
                    bytesScanned += count
                }
            }
            if (bytesScanned == readBuffer.size) readBuffer else readBuffer.copyOf(bytesScanned)
        } catch (error: Throwable) {
            readError = error.message ?: error.javaClass.simpleName
            readBuffer.copyOf(bytesScanned)
        }
        fun u8(index: Int): Int = data[index].toInt() and 0xFF
        fun u32le(index: Int): Long =
            u8(index).toLong() or (u8(index + 1).toLong() shl 8) or
                (u8(index + 2).toLong() shl 16) or (u8(index + 3).toLong() shl 24)
        fun identify(packet: ByteArray): Pair<String, String> {
            fun starts(vararg signature: Int): Boolean =
                packet.size >= signature.size && signature.indices.all { (packet[it].toInt() and 0xFF) == signature[it] }
            return when {
                packet.size >= 7 && starts(0x80) && String(packet, 1, 6, Charsets.US_ASCII) == "theora" -> "Theora" to "video/theora"
                packet.size >= 7 && starts(0x01) && String(packet, 1, 6, Charsets.US_ASCII) == "vorbis" -> "Vorbis" to "audio/vorbis"
                packet.size >= 8 && String(packet, 0, 8, Charsets.US_ASCII) == "OpusHead" -> "Opus" to "audio/opus"
                packet.size >= 8 && String(packet, 0, 8, Charsets.US_ASCII) == "Speex   " -> "Speex" to "audio/speex"
                packet.size >= 5 && starts(0x7F) && String(packet, 1, 4, Charsets.US_ASCII) == "FLAC" -> "FLAC" to "audio/flac"
                packet.size >= 8 && String(packet, 0, 8, Charsets.US_ASCII) == "fishead\u0000" -> "Ogg Skeleton" to "application/ogg-skeleton"
                else -> "Unbekannt" to "application/octet-stream"
            }
        }
        try {
            while (parseOffset + 27 <= data.size && pages < 10000) {
                val offset = parseOffset
                if (data[offset] != 'O'.code.toByte() || data[offset + 1] != 'g'.code.toByte() ||
                    data[offset + 2] != 'g'.code.toByte() || data[offset + 3] != 'S'.code.toByte()) {
                    parseOffset++
                    continue
                }
                val serial = u32le(offset + 14)
                val segmentCount = u8(offset + 26)
                val tableStart = offset + 27
                if (tableStart + segmentCount > data.size) break
                var bodyOffset = tableStart + segmentCount
                val packet = packetBuffers.getOrPut(serial) { java.io.ByteArrayOutputStream() }
                var pageComplete = true
                for (segmentIndex in 0 until segmentCount) {
                    val length = u8(tableStart + segmentIndex)
                    if (bodyOffset + length > data.size) { pageComplete = false; break }
                    if (serial !in identified) packet.write(data, bodyOffset, length)
                    bodyOffset += length
                    if (length < 255 && serial !in identified) {
                        val bytes = packet.toByteArray()
                        val (codec, mime) = identify(bytes)
                        val decoders = if (mime.startsWith("video/") || mime.startsWith("audio/")) {
                            runCatching {
                                MediaCodecList(MediaCodecList.ALL_CODECS).codecInfos
                                    .filter { info -> !info.isEncoder && info.supportedTypes.any { it.equals(mime, true) } }
                                    .map { it.name }
                            }.getOrDefault(emptyList())
                        } else emptyList()
                        val zypherSoftwareDecoder = codec.equals("Theora", ignoreCase = true) && mime == "video/theora"
                        val decoderNames = decoders + if (zypherSoftwareDecoder) listOf("Zypher libtheoradec (ARM64)") else emptyList()
                        streams.put(JSONObject()
                            .put("serial", serial.toString(16))
                            .put("codec", codec)
                            .put("mime", mime)
                            .put("headerBytes", bytes.size)
                            .put("headerHex", bytes.take(24).joinToString("") { "%02x".format(it) })
                            .put("androidDecoderAvailable", decoders.isNotEmpty())
                            .put("zypherSoftwareDecoderAvailable", zypherSoftwareDecoder)
                            .put("decoderAvailable", decoderNames.isNotEmpty())
                            .put("decoderNames", JSONArray(decoderNames)))
                        identified.add(serial)
                        packet.reset()
                    }
                }
                if (!pageComplete) break
                pages++
                parseOffset = bodyOffset
            }
        } catch (error: Throwable) {
            parseError = error.message ?: error.javaClass.simpleName
        }
        val completeRead = bytesScanned.toLong() == file.length()
        val scanLimitReached = !completeRead
        val pageLimitReached = pages >= 10000 && parseOffset < data.size
        val parseComplete = parseError.isBlank() && !pageLimitReached && parseOffset + 27 > data.size
        result.put("pagesScanned", pages)
            .put("bytesScanned", bytesScanned)
            .put("completeRead", completeRead)
            .put("fileBytes", file.length())
            .put("requestedBytes", requestedBytes)
            .put("readCalls", readCalls)
            .put("readError", readError)
            .put("parseOffsetBytes", parseOffset)
            .put("pageLimitReached", pageLimitReached)
            .put("scanLimitBytes", 64L * 1024L * 1024L)
            .put("scanLimitReached", scanLimitReached)
            .put("streams", streams)
            .put("streamCount", streams.length())
            .put("complete", completeRead && readError.isBlank() && parseComplete && streams.length() > 0 && !scanLimitReached)
            .put("parseError", parseError)
        return result
    }

    private fun detectVideoContainer(file: File): String {
        val header = ByteArray(16)
        val count = file.inputStream().use { it.read(header) }
        if (count < 4) return "Unbekannt"
        val ascii = String(header, 0, count, Charsets.US_ASCII)
        val hex = header.take(count).joinToString("") { "%02X".format(it) }
        return when {
            ascii.startsWith("OggS") -> "Ogg"
            count >= 4 && header[0] == 0x1A.toByte() && header[1] == 0x45.toByte() &&
                header[2] == 0xDF.toByte() && header[3] == 0xA3.toByte() -> "WebM/Matroska (EBML)"
            count >= 12 && ascii.startsWith("RIFF") && ascii.substring(8, 12) == "AVI " -> "AVI"
            ascii.startsWith("FLV") -> "FLV"
            count >= 8 && ascii.substring(4, 8) == "ftyp" -> "MP4/ISO-BMFF"
            count >= 8 && setOf("moov", "mdat", "free", "wide", "skip").contains(ascii.substring(4, 8)) -> "ISO-BMFF"
            count >= 1 && header[0] == 0x47.toByte() -> "MPEG-TS (Signaturprüfung erforderlich)"
            else -> "Unbekannt (Signatur $hex)"
        }
    }

    private fun isSupportedAndroidVideoContainer(container: String, probe: JSONObject): Boolean =
        container == "MP4/ISO-BMFF" || container == "ISO-BMFF" ||
            container == "WebM/Matroska (EBML)" ||
            (container == "Ogg" && probe.optJSONObject("oggAnalysis")?.optBoolean("nativeTheoraDecodeVerified", false) == true)

    private fun saveWebSourceContext(
        candidate: WebVideoCatalog.Candidate?,
        rawUrl: String,
        container: String = "Noch nicht erkannt",
        mime: String = "unbekannt",
        bytes: Long = 0L,
        error: String = ""
    ) {
        val host = runCatching { java.net.URI(rawUrl).host.orEmpty() }.getOrDefault("")
        prefs.edit()
            .putString("last_source_title", candidate?.title ?: "Direkter Webvideo-Import")
            .putString("last_source", candidate?.source ?: host.ifBlank { "Direkte URL" })
            .putString("last_source_page", safeDisplayUrl(candidate?.sourcePage ?: rawUrl))
            .putString("last_media_url", safeDisplayUrl(candidate?.mediaUrl ?: rawUrl))
            .putString("last_container", container)
            .putString("last_mime", mime)
            .putLong("last_download_bytes", bytes)
            .putString("last_error", error)
            .putLong("last_error_at", if (error.isBlank()) 0L else System.currentTimeMillis())
            .apply()
    }

    /**
     * Discovers public, explicitly licensed videos and trains locally from a bounded queue.
     * Each source is downloaded to app-private cache and deleted by processPublicWebVideo.
     * Completed catalog IDs are checkpointed after each successful clip.
     */
    private fun autonomousVideoMaxBytes(durationMs: Long): Long {
        // Per-file limit: 100 MiB at five minutes, scaling linearly to 2 GiB at six hours.
        // The run may download as many files as time, storage and network allow.
        val fiveMinutesMs = 5L * 60_000L
        val sixHoursMs = 6L * 60L * 60L * 1000L
        val fiveMinuteBytes = 100L * 1024L * 1024L
        return (fiveMinuteBytes * durationMs.coerceIn(fiveMinutesMs, sixHoursMs) / fiveMinutesMs)
            .coerceIn(fiveMinuteBytes, 2L * 1024L * 1024L * 1024L)
    }

    private fun processAutonomousCatalog(allowMobileData: Boolean, durationMs: Long) {
        val startedAt = SystemClock.elapsedRealtime()
        val initialCheckpoint = loadStreamingCheckpoint()
        val beforeLearner = StreamingTemporalLearner(File(filesDir, "zypher-training"))
        val beforeSnapshot = beforeLearner.captureSnapshot()
        val beforeTrainingSteps = beforeLearner.trainingSteps
        val beforeModelBytes = beforeLearner.modelBytes()
        val beforeModelHash = beforeSnapshot.sha256
        val beforeRecordCount = (initialCheckpoint.optJSONArray("records") ?: JSONArray()).length()
        val boundedDurationMs = durationMs.coerceIn(5L * 60_000L, 6L * 60L * 60L * 1000L)
        val maxVideoBytes = autonomousVideoMaxBytes(boundedDurationMs)
        autonomousMaxVideoBytes = maxVideoBytes
        autonomousDeadlineElapsedRealtime = startedAt + boundedDurationMs
        val networkLabel = if (allowMobileData) "WLAN oder freigegebene mobile Daten" else "nur WLAN"
        prefs.edit().putInt("autonomous_catalog_search_pages", 0).putInt("autonomous_catalog_candidates_found", 0)
            .putInt("autonomous_download_attempts", 0).putInt("autonomous_videos_trained", 0)
            .putLong("autonomous_partial_download_bytes", 0L).apply()
        val completedSet = readCatalogSet("web_catalog_completed_ids")
        val rejectedSet = readCatalogSet("web_catalog_rejected_ids")
        // Older builds rejected Ogg files before the native Theora path was verified.
        // Re-open only those historical Ogg container rejections; preserve every unrelated rejection.
        val historicalFailures = runCatching {
            JSONArray(prefs.getString("web_catalog_failures", "[]") ?: "[]")
        }.getOrElse { JSONArray() }
        var reopenedOggRejections = 0
        for (index in 0 until historicalFailures.length()) {
            val failure = historicalFailures.optJSONObject(index) ?: continue
            val error = failure.optString("error")
            val isLegacyOggRejection = error.contains("Ogg", ignoreCase = true) &&
                (error.contains("Nicht unterstützter oder nicht erkannter Videocontainer", ignoreCase = true) ||
                    error.contains("Android unterstützt den erkannten Container derzeit nicht", ignoreCase = true))
            if (isLegacyOggRejection && rejectedSet.remove(failure.optString("id"))) reopenedOggRejections++
        }
        if (reopenedOggRejections > 0) writeCatalogSet("web_catalog_rejected_ids", rejectedSet)
        val seenMedia = readCatalogSet("web_catalog_seen_media")
        var page = prefs.getInt("web_catalog_page", 1).coerceAtLeast(1)
        if (reopenedOggRejections > 0) {
            page = 1
            prefs.edit().putInt("web_catalog_page", page).apply()
        }
        var trained = 0
        var skipped = 0
        var failed = 0
        var lastFailure = ""
        var sourceRateLimited = false
        var discoveryBootstrapSource = ""
        var discoveryBootstrapPage = -1
        val failureDetails = JSONArray()
        val candidateOutcomes = JSONArray()
        val recordedOutcomeIds = mutableSetOf<String>()
        val discoveredCandidateRecords = linkedMapOf<String, JSONObject>()
        fun recordCandidateOutcome(
            candidate: WebVideoCatalog.Candidate,
            outcome: String,
            reason: String = "",
            contentSha256: String = "",
            downloadedBytes: Long = 0L
        ) {
            if (!recordedOutcomeIds.add(candidate.id)) return
            val item = JSONObject()
                .put("id", candidate.id)
                .put("title", candidate.title)
                .put("source", candidate.source)
                .put("sourcePage", safeDisplayUrl(candidate.sourcePage))
                .put("mediaUrl", safeDisplayUrl(candidate.mediaUrl))
                .put("license", candidate.license)
                .put("outcome", outcome)
                .put("timestampEpochMs", System.currentTimeMillis())
            if (reason.isNotBlank()) item.put("reason", reason)
            if (contentSha256.isNotBlank()) item.put("sha256", contentSha256)
            if (downloadedBytes > 0L) item.put("downloadedBytes", downloadedBytes)
            candidateOutcomes.put(item)
        }
        update("Autonomes Lernen gestartet", "Laufzeit: " + (boundedDurationMs / 60000L) + " Minuten · Einzelvideo-Limit bis ${maxVideoBytes / (1024L * 1024L)} MB · " + networkLabel + " · keine feste Videoanzahl.", 1, "running")
        while (!cancelled.get() && SystemClock.elapsedRealtime() < autonomousDeadlineElapsedRealtime) {
            checkStreamingStorage(allowMobileData)
            val discovery = try {
                PublicWebMediaCatalog.discoverVideos(filesDir, pageBudget = 10, maxFileBytes = maxVideoBytes, excludedIds = completedSet + rejectedSet, excludedMediaHashes = seenMedia, shouldStop = { cancelled.get() || SystemClock.elapsedRealtime() >= autonomousDeadlineElapsedRealtime })
            } catch (error: Throwable) {
                val message = error.message ?: error.javaClass.simpleName
                if (message.contains("HTTP 429", true) || message.contains("HTTP 503", true) ||
                    message.contains("Rate-Limit", true) || message.contains("temporäre Überlastung", true)) {
                    sourceRateLimited = true
                    lastFailure = "Katalogquelle vorübergehend gedrosselt: $message"
                    prefs.edit().putString("last_error", lastFailure)
                        .putLong("last_error_at", System.currentTimeMillis()).apply()
                    update("Videokatalog vorübergehend gedrosselt", "Der Suchdienst drosselt Anfragen vorübergehend. Zypher respektiert die Wartezeit.", 10, "running")
                    break
                }
                throw error
            }
            val candidates = discovery.candidates
            candidates.forEach { candidate ->
                discoveredCandidateRecords.putIfAbsent(candidate.id, JSONObject()
                    .put("id", candidate.id).put("title", candidate.title)
                    .put("source", candidate.source).put("sourcePage", safeDisplayUrl(candidate.sourcePage))
                    .put("mediaUrl", safeDisplayUrl(candidate.mediaUrl)).put("license", candidate.license))
            }
            if (discovery.bootstrapSource.isNotBlank()) discoveryBootstrapSource = discovery.bootstrapSource
            if (discovery.bootstrapPage >= 0) discoveryBootstrapPage = discovery.bootstrapPage
            prefs.edit().putInt("autonomous_catalog_search_pages", prefs.getInt("autonomous_catalog_search_pages", 0) + discovery.pagesVisited)
                .putInt("autonomous_catalog_candidates_found", prefs.getInt("autonomous_catalog_candidates_found", 0) + candidates.size)
                .putInt("autonomous_catalog_links_queued", prefs.getInt("autonomous_catalog_links_queued", 0) + discovery.linksQueued)
                .putInt("autonomous_catalog_frontier_remaining", discovery.remainingFrontier).apply()
            if (discovery.errors.isNotEmpty()) {
                discovery.errors.take(20).forEach { error ->
                    failureDetails.put(JSONObject().put("source", "Public web").put("message", error))
                }
            }
            if (discovery.rateLimited && candidates.isEmpty()) {
                sourceRateLimited = true
                lastFailure = "Öffentliche Quelle drosselt Zypher; die gespeicherte Frontier bleibt erhalten."
                update("Videoquelle vorübergehend gedrosselt", "Zypher wartet und setzt die Suche innerhalb der gewählten Laufzeit fort.", 10, "running")
                repeat(30) {
                    if (cancelled.get() || SystemClock.elapsedRealtime() >= autonomousDeadlineElapsedRealtime) return@repeat
                    try { Thread.sleep(1_000L) } catch (_: InterruptedException) {
                        Thread.currentThread().interrupt()
                        return@repeat
                    }
                }
                continue
            }
            if (discovery.bootstrapRequired) {
                lastFailure = discovery.errors.firstOrNull() ?: "Automatische öffentliche Quellensuche lieferte derzeit keine Videokandidaten."
                prefs.edit().putString("last_error", lastFailure).putLong("last_error_at", System.currentTimeMillis()).apply()
                break
            }
            if (candidates.isEmpty()) {
                page++
                prefs.edit().putInt("web_catalog_page", page).apply()
                continue
            }
            for (candidate in candidates) {
                if (cancelled.get() || SystemClock.elapsedRealtime() >= autonomousDeadlineElapsedRealtime ||
                    UnifiedAutonomousTrainingCoordinator.remainingMediaBytes(this, "video") <= 0L) break
                val mediaKey = sha256Text(candidate.mediaUrl.trim().substringBefore("#"))
                if (candidate.id in completedSet || candidate.id in rejectedSet || mediaKey in seenMedia) {
                    skipped++
                    recordCandidateOutcome(candidate, "skipped",
                        if (candidate.id in rejectedSet) "Quelle zuvor dauerhaft abgelehnt"
                        else "Quelle oder Medieninhalt bereits bekannt")
                    continue
                }
                try {
                    checkStreamingStorage(allowMobileData)
                    prefs.edit().putInt("autonomous_download_attempts", prefs.getInt("autonomous_download_attempts", 0) + 1).apply()
                    val contentSha256 = processPublicWebVideo(candidate.mediaUrl, false, candidate, allowMobileData)
                    val seenHashes = readCatalogSet("web_catalog_seen_sha256")
                    seenHashes.add(contentSha256)
                    writeCatalogSet("web_catalog_seen_sha256", seenHashes)
                    completedSet.add(candidate.id)
                    seenMedia.add(mediaKey)
                    writeCatalogSet("web_catalog_completed_ids", completedSet)
                    writeCatalogSet("web_catalog_seen_media", seenMedia)
                    val records = JSONArray(prefs.getString("web_catalog_records", "[]") ?: "[]")
                    records.put(JSONObject().put("id", candidate.id).put("media_key", mediaKey)
                        .put("title", candidate.title).put("source", candidate.source)
                        .put("source_page", candidate.sourcePage).put("media_url", safeDisplayUrl(candidate.mediaUrl))
                        .put("license", candidate.license).put("status", "trained")
                        .put("processed_at", System.currentTimeMillis()).put("raw_video_saved", false).put("frames_saved", false))
                    prefs.edit().putString("web_catalog_records", records.toString()).apply()
                    trained++
                    prefs.edit().putInt("autonomous_videos_trained", trained).apply()
                    recordCandidateOutcome(candidate, "trained", contentSha256 = contentSha256,
                        downloadedBytes = prefs.getLong("last_download_bytes", 0L))
                } catch (error: Throwable) {
                    if (error is LearningTimeExpiredException) break
                    if (error is InterruptedException || error is java.io.InterruptedIOException) throw error
                    lastFailure = error.message ?: error.javaClass.simpleName
                    if (lastFailure.contains("HTTP 429", true) || lastFailure.contains("HTTP 503", true) ||
                        lastFailure.contains("Rate-Limit", true) || lastFailure.contains("temporäre Überlastung", true)) {
                        sourceRateLimited = true
                        lastFailure = "HTTP 429/503 · Quelle hat Zypher gedrosselt; restliche Kandidaten dieser Seite werden ohne weitere Abrufe zurückgestellt."
                        recordCandidateOutcome(candidate, "deferred", lastFailure)
                        update("Videoquelle vorübergehend gedrosselt", "Zypher wartet und setzt die Suche innerhalb der gewählten Laufzeit fort.", 10, "running")
                        repeat(30) {
                            if (cancelled.get() || SystemClock.elapsedRealtime() >= autonomousDeadlineElapsedRealtime) return@repeat
                            try { Thread.sleep(1_000L) } catch (_: InterruptedException) {
                                Thread.currentThread().interrupt()
                                return@repeat
                            }
                        }
                        break
                    }
                    failed++
                    failureDetails.put(JSONObject()
                        .put("id", candidate.id)
                        .put("title", candidate.title)
                        .put("source", candidate.source)
                        .put("mediaUrl", safeDisplayUrl(candidate.mediaUrl))
                        .put("exceptionClass", error.javaClass.name)
                        .put("message", lastFailure)
                        .put("permanent", lastFailure.contains("Nicht unterstützter oder nicht erkannter Videocontainer", true) ||
                            lastFailure.contains("keine direkte Videodatei", true) ||
                            lastFailure.contains("überschreitet das zulässige Downloadlimit", true)))
                    while (failureDetails.length() > 200) failureDetails.remove(0)
                    if (lastFailure.contains("Bereits gelernter Dateiinhalt", true)) {
                        completedSet.add(candidate.id)
                        seenMedia.add(mediaKey)
                        recordCandidateOutcome(candidate, "skipped", "Dateiinhalt anhand SHA-256 bereits gelernt")
                        writeCatalogSet("web_catalog_completed_ids", completedSet)
                        writeCatalogSet("web_catalog_seen_media", seenMedia)
                        skipped++
                        continue
                    }
                    val permanent = lastFailure.contains("Nicht unterstützter oder nicht erkannter Videocontainer", true) ||
                        lastFailure.contains("keine direkte Videodatei", true) ||
                        lastFailure.contains("überschreitet das zulässige Downloadlimit", true)
                    recordCandidateOutcome(candidate, if (permanent) "rejected" else "failed", lastFailure)
                    if (permanent) {
                        rejectedSet.add(candidate.id)
                        writeCatalogSet("web_catalog_rejected_ids", rejectedSet)
                    }
                    val failures = JSONArray(prefs.getString("web_catalog_failures", "[]") ?: "[]")
                    failures.put(JSONObject().put("id", candidate.id).put("title", candidate.title)
                        .put("source", candidate.source).put("media_url", safeDisplayUrl(candidate.mediaUrl))
                        .put("permanent", permanent).put("error", lastFailure).put("failed_at", System.currentTimeMillis()))
                    while (failures.length() > 50) failures.remove(0)
                    prefs.edit().putString("web_catalog_failures", failures.toString())
                        .putString("last_error", lastFailure).putLong("last_error_at", System.currentTimeMillis()).apply()
                    update("Video übersprungen", if (permanent) "Ein Kandidat wurde nach der technischen Prüfung ausgeschlossen." else "Ein Kandidat konnte nicht verarbeitet werden; ein späterer Versuch bleibt möglich.", 10, "running")
                }
            }
            // An exhausted frontier is a cue to request the next persisted search batch,
            // not a reason to end the learning run. The next loop re-enters discovery.
            if (sourceRateLimited) {
                // Keep the current catalog page so unprocessed candidates are not silently skipped.
                prefs.edit().putString("last_error", lastFailure).putLong("last_error_at", System.currentTimeMillis()).apply()
                break
            }
            page++
            prefs.edit().putInt("web_catalog_page", page).apply()
        }
        discoveredCandidateRecords.values.forEach { record ->
            val id = record.optString("id")
            if (id.isNotBlank() && recordedOutcomeIds.add(id)) {
                candidateOutcomes.put(JSONObject(record.toString())
                    .put("outcome", "not_attempted")
                    .put("reason", "In diesem Lauf wegen Laufzeit-, Netzwerk- oder Ressourcenlimit nicht mehr verarbeitet")
                    .put("timestampEpochMs", System.currentTimeMillis()))
            }
        }
        runCatching { cleanupLegacyVideoArtifacts() }
        val elapsedMs = (SystemClock.elapsedRealtime() - startedAt).coerceAtLeast(0L)
        val elapsed = elapsedMs / 60000L
        val finalCheckpoint = loadStreamingCheckpoint()
        val afterLearner = StreamingTemporalLearner(File(filesDir, "zypher-training"))
        val afterSnapshot = afterLearner.captureSnapshot()
        val afterTrainingSteps = afterLearner.trainingSteps
        val afterModelBytes = afterLearner.modelBytes()
        val afterModelHash = afterSnapshot.sha256
        val hasNewTrainingRecord = afterTrainingSteps > beforeTrainingSteps && trained > 0
        // Prevent stale last-clip values from a previous run appearing as current learning.
        val parametersChangedLastClip = if (hasNewTrainingRecord) finalCheckpoint.optInt("model_changed_parameters_last_clip", 0) else 0
        val parameterCount = if (hasNewTrainingRecord) finalCheckpoint.optInt("model_parameter_count", 4160) else 0
        val parameterDeltaL2 = if (hasNewTrainingRecord) finalCheckpoint.optDouble("model_delta_l2_last_clip", 0.0) else 0.0
        val records = finalCheckpoint.optJSONArray("records") ?: JSONArray()
        var framesProcessed = 0
        var validationSamples = 0
        var validationBeforeTotal = 0.0
        var validationAfterTotal = 0.0
        var validationCount = 0
        for (index in beforeRecordCount until records.length()) {
            val record = records.optJSONObject(index) ?: continue
            framesProcessed += record.optInt("frame_count_processed", 0)
            val before = record.optDouble("validation_loss_before", Double.NaN)
            val after = record.optDouble("validation_loss_after", Double.NaN)
            if (before.isFinite() && after.isFinite()) {
                validationBeforeTotal += before
                validationAfterTotal += after
                validationSamples += record.optInt("validation_samples", 0)
                validationCount++
            }
        }
        val avgValidationBefore = if (validationCount > 0) validationBeforeTotal / validationCount else Double.NaN
        val avgValidationAfter = if (validationCount > 0) validationAfterTotal / validationCount else Double.NaN
        val validationImprovementPercent = if (avgValidationBefore.isFinite() && avgValidationBefore > 0.0 && avgValidationAfter.isFinite()) {
            (avgValidationBefore - avgValidationAfter) / avgValidationBefore * 100.0
        } else Double.NaN
        val runReport = JSONObject()
            .put("run_id", prefs.getString("run_id", "") ?: "")
            .put("started_at", System.currentTimeMillis() - elapsedMs)
            .put("finished_at", System.currentTimeMillis())
            .put("duration_ms", elapsedMs)
            .put("status", when {
                cancelled.get() -> "paused"
                sourceRateLimited -> "partial"
                trained > 0 && afterTrainingSteps > beforeTrainingSteps -> "completed"
                else -> "completed_without_training"
            })
            .put("source_rate_limited", sourceRateLimited)
            .put("catalog_search_pages", prefs.getInt("autonomous_catalog_search_pages", 0))
            .put("catalog_candidates_found", prefs.getInt("autonomous_catalog_candidates_found", 0))
            .put("bootstrap_source", discoveryBootstrapSource)
            .put("bootstrap_page", discoveryBootstrapPage)
            .put("download_attempts", prefs.getInt("autonomous_download_attempts", 0))
            .put("partial_download_bytes", prefs.getLong("autonomous_partial_download_bytes", 0L))
            .put("videos_trained", trained)
            .put("frames_processed", framesProcessed)
            .put("videos_skipped", skipped)
            .put("failures", failed)
            .put("failure_details", failureDetails)
            .put("candidate_outcomes", candidateOutcomes)
            .put("candidate_outcomes_recorded", candidateOutcomes.length())
            .put("candidate_outcomes_truncated", discoveredCandidateRecords.size > candidateOutcomes.length())
            .put("temporary_cleanup_status", prefs.getString("last_cleanup_status", "not_run") ?: "not_run")
            .put("temporary_files_deleted", prefs.getInt("last_cleanup_files", 0))
            .put("temporary_bytes_freed", prefs.getLong("last_cleanup_bytes", 0L))
            .put("temporary_files_remaining", prefs.getInt("last_cleanup_remaining_files", 0))
            .put("failure_details_truncated", failed > failureDetails.length())
            .put("last_failure", lastFailure)
            .put("training_steps_before", beforeTrainingSteps)
            .put("training_steps_after", afterTrainingSteps)
            .put("training_steps_delta", (afterTrainingSteps - beforeTrainingSteps).coerceAtLeast(0L))
            .put("model_bytes_before", beforeModelBytes)
            .put("model_bytes_after", afterModelBytes)
            .put("model_sha256_before", beforeModelHash)
            .put("model_sha256_after", afterModelHash)
            .put("model_hash_changed", beforeModelHash != afterModelHash)
            .put("parameters_changed_last_clip", parametersChangedLastClip)
            .put("parameter_count", parameterCount)
            .put("parameter_delta_l2_last_clip", parameterDeltaL2)
            .put("validation_pairs", validationSamples)
            .put("validation_clips", validationCount)
            .put("validation_loss_before_avg", if (avgValidationBefore.isFinite()) avgValidationBefore else JSONObject.NULL)
            .put("validation_loss_after_avg", if (avgValidationAfter.isFinite()) avgValidationAfter else JSONObject.NULL)
            .put("validation_improvement_percent", if (validationImprovementPercent.isFinite()) validationImprovementPercent else JSONObject.NULL)
            .put("generation_readiness_percent", 35)
            .put("generation_readiness_is_intelligence_score", false)
            .put("generation_milestones", JSONArray()
                .put(JSONObject().put("name", "Lokale Videoaufnahme und Datenprüfung").put("weight_percent", 8).put("complete", true))
                .put(JSONObject().put("name", "On-Device-Trainingspipeline").put("weight_percent", 8).put("complete", true))
                .put(JSONObject().put("name", "Holdout-Validierung").put("weight_percent", 7).put("complete", true))
                .put(JSONObject().put("name", "Dauerhafte Modell-Checkpoints").put("weight_percent", 5).put("complete", true))
                .put(JSONObject().put("name", "Autonome Web-Quellensuche").put("weight_percent", 7).put("complete", true))
                .put(JSONObject().put("name", "Trainierter Video-Encoder und Decoder").put("weight_percent", 15).put("complete", false))
                .put(JSONObject().put("name", "Trainiertes Video-Diffusionsmodell").put("weight_percent", 15).put("complete", false))
                .put(JSONObject().put("name", "Prompt-Konditionierung integriert").put("weight_percent", 10).put("complete", false))
                .put(JSONObject().put("name", "On-Device-Generierung ausgeführt").put("weight_percent", 15).put("complete", false))
                .put(JSONObject().put("name", "Videodatei exportiert und geprüft").put("weight_percent", 10).put("complete", false)))
            .put("generation_readiness_basis", "Technischer Meilensteinfortschritt mit festen Gewichten. Kein Intelligenz- oder Trainingsgrad. 35 % sind vorhandene Grundlagen; die trainierte Encoder/Decoder-, Diffusions-, Prompt-Inferenz- und Exportkette fehlt noch.")
        if (currentNightRun) {
            val internalDirectory = File(filesDir, "zypher-night-reports/internal").apply { mkdirs() }
            val internalReport = File(internalDirectory, "video-${runReport.optString("run_id")}.json")
            val temporary = File(internalDirectory, internalReport.name + ".tmp")
            temporary.writeText(runReport.toString(2), Charsets.UTF_8)
            if (!temporary.renameTo(internalReport)) {
                temporary.delete()
                throw IllegalStateException("Interner Video-Teilbericht des Nachtlaufs konnte nicht atomar gespeichert werden.")
            }
        } else {
            val reportHistory = runCatching { JSONArray(prefs.getString("autonomous_training_reports", "[]") ?: "[]") }.getOrElse { JSONArray() }
            reportHistory.put(runReport)
            while (reportHistory.length() > 100) reportHistory.remove(0)
            prefs.edit().putString("autonomous_training_reports", reportHistory.toString())
                .putString("autonomous_training_latest_report", runReport.toString()).apply()
            val reportFile = File(filesDir, "zypher-training/autonomous-training-reports.json")
            reportFile.parentFile?.mkdirs()
            val tempReportFile = File(reportFile.parentFile, reportFile.name + ".tmp")
            tempReportFile.writeText(reportHistory.toString(2), Charsets.UTF_8)
            if (!tempReportFile.renameTo(reportFile)) {
                reportFile.writeText(reportHistory.toString(2), Charsets.UTF_8)
                tempReportFile.delete()
            }
        }
        val summary = trained.toString() + " Videos gelernt · " + skipped + " bekannte Treffer übersprungen · " +
            failed + " Fehler · " + prefs.getInt("autonomous_catalog_candidates_found", 0) + " Kandidaten gefunden · " +
            prefs.getInt("autonomous_download_attempts", 0) + " Downloadversuche · Laufzeit " + elapsed + " Min. · +" +
            (afterTrainingSteps - beforeTrainingSteps).coerceAtLeast(0L) + " Lernschritte"
        autonomousDeadlineElapsedRealtime = Long.MAX_VALUE
        update(if (cancelled.get()) "Autonomes Lernen pausiert" else "Autonomes Lernen beendet",
            summary + if (lastFailure.isBlank()) "" else " Letzter Fehler: " + lastFailure.take(180),
            100, when { cancelled.get() -> "paused"; trained > 0 && afterTrainingSteps > beforeTrainingSteps -> "completed"; else -> "completed_without_training" })
    }

    private fun readCatalogSet(key: String): MutableSet<String> {
        val raw = prefs.getString(key, "[]") ?: "[]"
        val array = runCatching { JSONArray(raw) }.getOrElse { JSONArray() }
        return (0 until array.length()).map { array.optString(it) }.filter { it.isNotBlank() }.toMutableSet()
    }

    private fun writeCatalogSet(key: String, values: Set<String>) {
        val array = JSONArray()
        values.forEach { array.put(it) }
        prefs.edit().putString(key, array.toString()).apply()
    }

    private fun sha256Text(value: String): String =
        MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }

    /**
     * Imports a user-supplied, publicly reachable direct video-file URL.
     * This intentionally does not scrape platform pages, bypass logins, DRM,
     * signed playback APIs, paywalls or anti-bot controls.
     */

    /**
     * Read technical video metadata from the downloaded local file before any decoder path is chosen.
     * This is diagnostic only: it never changes the training/decoder selection.
     */
    private fun inspectVideoTechnicalMetadata(file: File, declaredMime: String, verifyNativeTheora: Boolean = true): JSONObject {
        val report = JSONObject()
            .put("fileName", file.name)
            .put("fileBytes", file.length())
            .put("extension", file.extension.lowercase())
            .put("container", detectVideoContainer(file))
            .put("declaredMime", declaredMime.ifBlank { "unbekannt" })
        val tracks = JSONArray()
        var extractorError = ""
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(file.absolutePath)
            for (index in 0 until extractor.trackCount) {
                val format = extractor.getTrackFormat(index)
                val mime = runCatching { format.getString(MediaFormat.KEY_MIME).orEmpty() }.getOrDefault("")
                val track = JSONObject()
                    .put("index", index)
                    .put("mime", mime.ifBlank { "unbekannt" })
                    .put("kind", when {
                        mime.startsWith("video/") -> "video"
                        mime.startsWith("audio/") -> "audio"
                        else -> "other"
                    })
                fun intValue(key: String): Int? = runCatching {
                    if (format.containsKey(key)) format.getInteger(key) else null
                }.getOrNull()
                fun longValue(key: String): Long? = runCatching {
                    if (format.containsKey(key)) format.getLong(key) else null
                }.getOrNull()
                intValue(MediaFormat.KEY_WIDTH)?.let { track.put("width", it) }
                intValue(MediaFormat.KEY_HEIGHT)?.let { track.put("height", it) }
                intValue(MediaFormat.KEY_FRAME_RATE)?.let { track.put("frameRate", it) }
                intValue(MediaFormat.KEY_BIT_RATE)?.let { track.put("bitRate", it) }
                intValue(MediaFormat.KEY_SAMPLE_RATE)?.let { track.put("sampleRate", it) }
                intValue(MediaFormat.KEY_CHANNEL_COUNT)?.let { track.put("channels", it) }
                longValue(MediaFormat.KEY_DURATION)?.let { track.put("durationUs", it) }
                if (mime.startsWith("video/")) {
                    val decoders = runCatching {
                        MediaCodecList(MediaCodecList.ALL_CODECS).codecInfos
                            .filter { info -> !info.isEncoder && info.supportedTypes.any { it.equals(mime, ignoreCase = true) } }
                            .map { it.name }
                    }.getOrDefault(emptyList())
                    track.put("decoderAvailable", decoders.isNotEmpty())
                    track.put("decoderNames", JSONArray(decoders))
                }
                tracks.put(track)
            }
        } catch (error: Throwable) {
            extractorError = error.message ?: error.javaClass.simpleName
        } finally {
            runCatching { extractor.release() }
        }
        if (report.optString("container") == "Ogg") {
            val oggAnalysis = inspectOggLogicalStreams(file)
            val streams = oggAnalysis.optJSONArray("streams") ?: JSONArray()
            val hasTheora = (0 until streams.length()).any { streams.optJSONObject(it)?.optString("codec") == "Theora" }
            if (hasTheora && verifyNativeTheora) {
                var decodedFrames = emptyList<TheoraDecoder.DecodedFrame>()
                try {
                    decodedFrames = TheoraDecoder.decodeFrames(file, 24, 96)
                    val firstFrame = decodedFrames.firstOrNull()
                    val durationUs = firstFrame?.durationUs ?: 0L
                    oggAnalysis.put("nativeTheoraDecodeVerified", decodedFrames.size >= 2)
                        .put("nativeTheoraFramesDecoded", decodedFrames.size)
                        .put("nativeTheoraDurationUs", durationUs)
                        .put("nativeTheoraWidth", firstFrame?.sourceWidth ?: 0)
                        .put("nativeTheoraHeight", firstFrame?.sourceHeight ?: 0)
                        .put("nativeTheoraFrameRateNumerator", firstFrame?.frameRateNumerator ?: 0)
                        .put("nativeTheoraFrameRateDenominator", firstFrame?.frameRateDenominator ?: 1)
                    if (firstFrame != null) {
                        report.put("width", firstFrame.sourceWidth)
                            .put("height", firstFrame.sourceHeight)
                            .put("durationMs", durationUs / 1000L)
                            .put("nativeTheoraFrameRate", firstFrame.frameRateNumerator.toString() + "/" + firstFrame.frameRateDenominator)
                    }
                    if (decodedFrames.size < 2) oggAnalysis.put("nativeTheoraDecodeError", "Der native Decoder lieferte weniger als zwei vollständige Frames.")
                } catch (error: Throwable) {
                    oggAnalysis.put("nativeTheoraDecodeVerified", false)
                        .put("nativeTheoraFramesDecoded", 0)
                        .put("nativeTheoraDecodeError", error.message ?: error.javaClass.simpleName)
                } finally {
                    decodedFrames.forEach { runCatching { it.bitmap.recycle() } }
                }
            } else if (!hasTheora) {
                oggAnalysis.put("nativeTheoraDecodeVerified", false)
                    .put("nativeTheoraFramesDecoded", 0)
                    .put("nativeTheoraDecodeError", "Kein Theora-Videostream im Ogg-Container erkannt.")
            }
            report.put("oggAnalysis", oggAnalysis)
        }
        report.put("tracks", tracks)
            .put("trackCount", tracks.length())
            .put("extractorReadable", extractorError.isBlank())
            .put("extractorError", extractorError)
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(file.absolutePath)
            val keys = listOf(
                MediaMetadataRetriever.METADATA_KEY_MIMETYPE to "detectedMime",
                MediaMetadataRetriever.METADATA_KEY_DURATION to "durationMs",
                MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH to "width",
                MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT to "height",
                MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION to "rotation",
                MediaMetadataRetriever.METADATA_KEY_BITRATE to "bitRate"
            )
            for ((key, name) in keys) {
                retriever.extractMetadata(key)?.takeIf { it.isNotBlank() }?.let { report.put(name, it) }
            }
        } catch (error: Throwable) {
            report.put("retrieverError", error.message ?: error.javaClass.simpleName)
        } finally {
            runCatching { retriever.release() }
        }
        return report
    }

    private fun summarizeVideoFormatProbe(probe: JSONObject): String {
        val container = probe.optString("container", "unbekannt")
        val mime = probe.optString("detectedMime").ifBlank { probe.optString("declaredMime", "unbekannt") }
        val tracks = probe.optJSONArray("tracks") ?: JSONArray()
        val videoCodecs = mutableListOf<String>()
        val audioCodecs = mutableListOf<String>()
        var width = probe.optInt("width", 0)
        var height = probe.optInt("height", 0)
        var frameRate = probe.optString("nativeTheoraFrameRate")
        for (index in 0 until tracks.length()) {
            val track = tracks.optJSONObject(index) ?: continue
            val codec = track.optString("mime").takeIf { it.isNotBlank() && it != "unbekannt" } ?: continue
            when (track.optString("kind")) {
                "video" -> {
                    videoCodecs += codec
                    if (width <= 0) width = track.optInt("width", 0)
                    if (height <= 0) height = track.optInt("height", 0)
                    if (frameRate.isBlank() && track.has("frameRate")) frameRate = track.optInt("frameRate").toString()
                }
                "audio" -> audioCodecs += codec
            }
        }
        val ogg = probe.optJSONObject("oggAnalysis")
        val streams = ogg?.optJSONArray("streams") ?: JSONArray()
        for (index in 0 until streams.length()) {
            val stream = streams.optJSONObject(index) ?: continue
            val codec = stream.optString("codec").ifBlank { stream.optString("mime") }
            when (codec.lowercase()) {
                "theora", "video/theora" -> if ("Theora" !in videoCodecs) videoCodecs += "Theora"
                "vorbis", "audio/vorbis" -> if ("Vorbis" !in audioCodecs) audioCodecs += "Vorbis"
            }
        }
        if (width <= 0) width = ogg?.optInt("nativeTheoraWidth", 0) ?: 0
        if (height <= 0) height = ogg?.optInt("nativeTheoraHeight", 0) ?: 0
        if (frameRate.isBlank() && ogg != null && ogg.optInt("nativeTheoraFrameRateNumerator") > 0) {
            frameRate = "${ogg.optInt("nativeTheoraFrameRateNumerator")}/${ogg.optInt("nativeTheoraFrameRateDenominator", 1)}"
        }
        return buildString {
            append(container).append(" · MIME ").append(mime)
            append(" · Video ").append(videoCodecs.distinct().joinToString(", ").ifBlank { "nicht erkannt" })
            append(" · Audio ").append(audioCodecs.distinct().joinToString(", ").ifBlank { "keine/ nicht erkannt" })
            if (width > 0 && height > 0) append(" · ").append(width).append("×").append(height)
            if (frameRate.isNotBlank()) append(" · ").append(frameRate).append(" FPS")
        }
    }

    private fun videoFormatCodecs(probe: JSONObject, kind: String): String {
        val codecs = linkedSetOf<String>()
        val tracks = probe.optJSONArray("tracks") ?: JSONArray()
        for (index in 0 until tracks.length()) {
            val track = tracks.optJSONObject(index) ?: continue
            if (track.optString("kind") == kind) {
                track.optString("mime").takeIf { it.isNotBlank() && it != "unbekannt" }?.let { codecs += it }
            }
        }
        val streams = probe.optJSONObject("oggAnalysis")?.optJSONArray("streams") ?: JSONArray()
        for (index in 0 until streams.length()) {
            val stream = streams.optJSONObject(index) ?: continue
            val codec = stream.optString("codec")
            if (kind == "video" && codec.equals("Theora", true)) codecs += "Theora"
            if (kind == "audio" && codec.equals("Vorbis", true)) codecs += "Vorbis"
        }
        return codecs.joinToString(", ")
    }

    private fun persistVideoFormatProbe(
        probe: JSONObject,
        candidate: WebVideoCatalog.Candidate?,
        status: String,
        contentSha256: String = "",
        failure: String = ""
    ) {
        val title = candidate?.title ?: probe.optString("fileName", "Lokale Videodatei")
        val mediaUrl = candidate?.mediaUrl?.let { safeDisplayUrl(it) }.orEmpty()
        val sourcePage = candidate?.sourcePage?.let { safeDisplayUrl(it) }.orEmpty()
        val sourceId = candidate?.id.orEmpty()
        val identityKey = contentSha256.ifBlank {
            sha256Text(mediaUrl.ifBlank { sourcePage.ifBlank { title + "|" + (candidate?.source ?: "") } })
        }
        val record = JSONObject()
            .put("timestamp", System.currentTimeMillis())
            .put("title", title)
            .put("source", candidate?.source ?: "Direkt-/Lokaler Import")
            .put("sourcePage", sourcePage)
            .put("mediaUrl", mediaUrl)
            .put("sourceId", sourceId)
            .put("contentSha256", contentSha256)
            .put("identityKey", identityKey)
            .put("status", status)
            .put("failure", failure)
            .put("probe", probe)
        val previous = runCatching {
            JSONArray(prefs.getString("video_format_inventory", "[]") ?: "[]")
        }.getOrElse { JSONArray() }
        val next = JSONArray()
        val seenInventoryKeys = mutableSetOf<String>()
        for (index in 0 until previous.length()) {
            val old = previous.optJSONObject(index) ?: continue
            val oldHash = old.optString("contentSha256")
            val oldMediaUrl = old.optString("mediaUrl").trim().substringBefore("#")
            val oldSourceId = old.optString("sourceId")
            val oldProbe = old.optJSONObject("probe")
            val oldIdentity = when {
                oldHash.isNotBlank() -> "sha256:$oldHash"
                oldMediaUrl.isNotBlank() -> "url:$oldMediaUrl"
                oldSourceId.isNotBlank() -> "source:$oldSourceId"
                else -> "legacy:" + old.optString("title") + "|" + old.optString("sourcePage") + "|" +
                    old.optString("source") + "|" + (oldProbe?.optLong("fileBytes") ?: -1L)
            }
            val legacySameSource = sourceId.isNotBlank() && oldSourceId.isBlank() &&
                old.optString("title") == title && old.optString("sourcePage") == sourcePage
            val duplicate = (contentSha256.isNotBlank() && oldHash == contentSha256) ||
                (mediaUrl.isNotBlank() && oldMediaUrl == mediaUrl) ||
                (sourceId.isNotBlank() && oldSourceId == sourceId) || legacySameSource ||
                (candidate == null && contentSha256.isNotBlank() && oldHash.isBlank() &&
                    old.optString("title") == title && oldProbe?.optLong("fileBytes") == probe.optLong("fileBytes"))
            if (!duplicate && seenInventoryKeys.add(oldIdentity)) next.put(old)
        }
        next.put(record)
        while (next.length() > 100) next.remove(0)
        prefs.edit()
            .putString("last_video_probe", probe.toString())
            .putString("video_format_inventory", next.toString())
            .apply()
    }

    private fun openPinnedSourceConnection(
        rawUrl: String,
        connectTimeoutMs: Int,
        readTimeoutMs: Int,
        requestHeaders: Map<String, String> = emptyMap()
    ): HttpURLConnection {
        var current: HttpURLConnection? = null
        return PublicWebMediaCatalog.openPublicConnection(
            rawUrl = rawUrl,
            connectTimeoutMs = connectTimeoutMs,
            readTimeoutMs = readTimeoutMs,
            onConnection = { connection ->
                if (connection == null) {
                    current?.let(::disconnectConnection)
                    current = null
                } else {
                    current = trackConnection(connection)
                }
            },
            shouldStop = { cancelled.get() || SystemClock.elapsedRealtime() >= autonomousDeadlineElapsedRealtime },
            requestHeaders = requestHeaders
        )
    }

    private fun openValidatedVideoConnection(rawUrl: String, rangeStart: Long = 0L): HttpURLConnection {
        val headers = linkedMapOf(
            "User-Agent" to "ZypherAI/1.38 (Android; public video ingestion; https://github.com/mervaagaogluuu-crypto/Zypher-Ai/issues)",
            "Api-User-Agent" to "ZypherAI/1.38 (Android; public video ingestion; https://github.com/mervaagaogluuu-crypto/Zypher-Ai/issues)",
            "Accept" to "video/*,application/ogg,application/x-ogg,audio/ogg,application/octet-stream;q=0.9,*/*;q=0.1"
        )
        if (rangeStart > 0L) headers["Range"] = "bytes=$rangeStart-"
        return openPinnedSourceConnection(rawUrl, 20_000, 30_000, headers)
    }

    private fun openVideoConnectionWithRetry(rawUrl: String, rangeStart: Long): HttpURLConnection {
        var attempt = 0
        while (true) {
            val connection = openValidatedVideoConnection(rawUrl, rangeStart)
            if (connection.responseCode !in setOf(429, 503) || attempt >= 4) return connection
            val retryAfter = connection.getHeaderField("Retry-After")?.trim()?.toLongOrNull()
            val waitSeconds = (retryAfter ?: (2L shl attempt)).coerceIn(2L, 60L)
            disconnectConnection(connection)
            if (cancelled.get()) throw InterruptedException("Videoabruf wegen pausiertem Lernlauf unterbrochen.")
            if (SystemClock.elapsedRealtime() + waitSeconds * 1_000L >= autonomousDeadlineElapsedRealtime) {
                throw LearningTimeExpiredException()
            }
            try {
                Thread.sleep(waitSeconds * 1_000L)
            } catch (interrupted: InterruptedException) {
                Thread.currentThread().interrupt()
                throw interrupted
            }
            attempt++
        }
    }

    private fun processPublicWebVideo(rawUrl: String, testMode: Boolean, catalogCandidate: WebVideoCatalog.Candidate? = null, allowMobileData: Boolean = false): String {
        if (!testMode && catalogCandidate == null) throw IllegalStateException("Direkte Webvideo-URLs dürfen nur im TESTMODUS verarbeitet werden.")
        saveWebSourceContext(catalogCandidate, rawUrl)
        update("Öffentliche Webvideo-Quelle wird geprüft", "Öffentliche Adresse und Gerätespeicher werden geprüft.", 1, "running")
        checkLocalVideoStorage()
        // Re-check the active transport immediately before each autonomous download.
        // This prevents a Wi-Fi-to-cellular handover from bypassing the run's explicit consent.
        if (catalogCandidate != null) checkStreamingStorage(allowMobileData)
        val parsed = java.net.URI(rawUrl.trim())
        val scheme = parsed.scheme?.lowercase()
        if (scheme !in setOf("https", "http") || parsed.host.isNullOrBlank() || parsed.userInfo != null) {
            throw IllegalArgumentException("Ungültige Video-URL. Erlaubt sind öffentliche HTTP- oder HTTPS-Links ohne Zugangsdaten.")
        }
        val host = parsed.host.lowercase()
        if (isPrivateNetworkHost(host)) {
            throw IllegalArgumentException("Lokale/private Netzwerkadressen sind als Webvideoquelle nicht erlaubt.")
        }
        val maxDownloadBytes = if (catalogCandidate != null) autonomousMaxVideoBytes else MAX_VIDEO_FILE_BYTES
        val downloadKey = sha256Text((catalogCandidate?.id ?: rawUrl).trim()).take(32)
        val webDownloadDir = File(filesDir, "zypher-training/web-downloads").apply { mkdirs() }
        val downloaded = File(webDownloadDir, "zypher_web_${downloadKey}.video")
        val partial = File(downloaded.absolutePath + ".part")
        if (downloaded.exists()) downloaded.delete()
        prefs.edit()
            .putString("last_download_http", "noch nicht erhalten")
            .putString("last_download_mime", "unbekannt")
            .putString("last_download_final_url", safeDisplayUrl(rawUrl))
            .putLong("last_download_declared_bytes", -1L)
            .putLong("last_download_bytes", 0L)
            .putString("last_download_error", "Abruf gestartet")
            .putString("last_download_exception", "")
            .apply()
        return try {
            update("Webvideo wird heruntergeladen", "Maximal ${maxDownloadBytes / (1024L * 1024L)} MB · temporärer Gerätespeicher.", 5, "running")
            val resumeOffset = if (partial.isFile) partial.length() else 0L
            val connection = openVideoConnectionWithRetry(rawUrl, resumeOffset)
            try {
                val code = connection.responseCode
                val responseMime = connection.contentType?.substringBefore(';')?.trim()?.lowercase().orEmpty()
                val responseUrl = safeDisplayUrl(connection.url.toString())
                val responseLength = connection.contentLengthLong
                if (resumeOffset > 0L && code == 200) partial.delete()
                else if (resumeOffset > 0L && code != 206) throw IllegalStateException("Fortsetzungsdownload erwartet HTTP 206, erhalten HTTP $code.")
                val contentRange = connection.getHeaderField("Content-Range").orEmpty()
                if (code == 206) {
                    val rangeStart = Regex("^bytes\\s+(\\d+)-").find(contentRange)?.groupValues?.getOrNull(1)?.toLongOrNull()
                    if (rangeStart != resumeOffset) throw IllegalStateException("Ungültiger Content-Range beim Fortsetzen: $contentRange")
                }
                val totalDeclared = if (code == 206) Regex("^bytes\\s+\\d+-\\d+/(\\d+)$").find(contentRange)?.groupValues?.getOrNull(1)?.toLongOrNull() ?: -1L else responseLength
                prefs.edit()
                    .putString("last_download_http", code.toString())
                    .putString("last_download_mime", responseMime.ifBlank { "unbekannt" })
                    .putString("last_download_final_url", responseUrl)
                    .putLong("last_download_declared_bytes", responseLength)
                    .putLong("last_download_bytes", resumeOffset)
                    .putString("last_download_error", "")
                    .putString("last_download_exception", "")
                    .apply()
                if (code !in 200..299) {
                    val errorBody = runCatching {
                        connection.errorStream?.use { stream ->
                            val bytes = ByteArray(512)
                            val count = stream.read(bytes)
                            if (count > 0) String(bytes, 0, count, Charsets.UTF_8) else ""
                        }.orEmpty()
                    }.getOrDefault("")
                    throw IllegalStateException("Webquelle antwortet mit HTTP $code ${connection.responseMessage.orEmpty()} · Content-Type: ${responseMime.ifBlank { "unbekannt" }} · deklariert: $responseLength Bytes · Antwort: ${errorBody.replace(Regex("\\s+"), " ").take(240)}")
                }
                val finalUrl = java.net.URI(connection.url.toString())
                if (finalUrl.scheme?.lowercase() !in setOf("https", "http") || finalUrl.host.isNullOrBlank() ||
                    finalUrl.userInfo != null || isPrivateNetworkHost(finalUrl.host.lowercase())) {
                    throw IllegalStateException("Die Weiterleitung führte zu einer ungültigen oder privaten Netzwerkadresse.")
                }
                val contentType = connection.contentType?.substringBefore(';')?.trim()?.lowercase().orEmpty()
                val mediaPath = finalUrl.path?.lowercase().orEmpty()
                val declared = totalDeclared
                val acceptedVideoMime = contentType.startsWith("video/") ||
                    contentType in setOf("application/ogg", "application/x-ogg", "audio/ogg",
                        "application/octet-stream", "binary/octet-stream")
                val knownVideoExtension = listOf(".ogv", ".ogg", ".mp4", ".m4v", ".webm", ".mov", ".mkv")
                    .any { mediaPath.endsWith(it) }
                if (!acceptedVideoMime && !knownVideoExtension) {
                    throw IllegalStateException("Die URL liefert keine erkennbare Videodatei (HTTP $code · MIME: ${contentType.ifBlank { "unbekannt" }} · URL: ${safeDisplayUrl(connection.url.toString())}).")
                }
                if (declared > maxDownloadBytes) throw IllegalStateException("Webvideo überschreitet das laufzeitabhängige Downloadlimit (HTTP $code · $declared Bytes · Limit $maxDownloadBytes).")
                if (declared > 0L && filesDir.usableSpace < (declared - resumeOffset).coerceAtLeast(0L) + MIN_FREE_STORAGE_RESERVE_BYTES) throw IllegalStateException("Nicht genügend freier Gerätespeicher für ${declared / (1024L * 1024L)} MB Download plus 64-MB-Reserve.")
                connection.inputStream.use { input ->
                    FileOutputStream(partial, code == 206 && resumeOffset > 0L).use { output ->
                        val buffer = ByteArray(64 * 1024)
                        var total = 0L
                        while (true) {
                            if (cancelled.get()) throw InterruptedException("Webvideo-Download pausiert")
                            if (SystemClock.elapsedRealtime() >= autonomousDeadlineElapsedRealtime) throw LearningTimeExpiredException()
                            val count = input.read(buffer)
                            if (count < 0) break
                            total += count
                            if (partial.length() + count > maxDownloadBytes) throw IllegalStateException("Webvideo überschreitet das laufzeitabhängige Downloadlimit von ${maxDownloadBytes / (1024L * 1024L)} MB.")
                            if (filesDir.usableSpace < count.toLong() + MIN_FREE_STORAGE_RESERVE_BYTES) {
                                throw IllegalStateException("Zu wenig freier Speicher. Eine Reserve von 64 MB bleibt geschützt.")
                            }
                            val unifiedRunId = activeRunId
                            if (catalogCandidate != null && !unifiedRunId.isNullOrBlank() &&
                                UnifiedAutonomousTrainingCoordinator.snapshot(this).runId == unifiedRunId &&
                                !UnifiedAutonomousTrainingCoordinator.consumeMediaBytes(this, unifiedRunId, "video", count.toLong())) {
                                throw IllegalStateException("Video-Download konnte keinem aktiven Lauf zugeordnet werden.")
                            }
                            output.write(buffer, 0, count)
                            prefs.edit().putLong("last_download_bytes", resumeOffset + total).apply()
                            val progress = if (declared > 0L) (5 + ((resumeOffset + total) * 65L / declared).toInt()).coerceIn(5, 70) else 5
                            if (total == count.toLong() || total % (4L * 1024L * 1024L) < count) {
                                update("Webvideo wird heruntergeladen", "${total / (1024 * 1024)} MB empfangen.", progress, "running")
                            }
                        }
                        output.fd.sync()
                    }
                }
                if (partial.length() < 1024L) throw IllegalStateException("Download lieferte zu wenige Daten (HTTP $code · MIME: ${contentType.ifBlank { "unbekannt" }} · deklariert: $declared Bytes · empfangen: ${partial.length()} Bytes · URL: ${safeDisplayUrl(connection.url.toString())}).")
                if (declared > 0L && partial.length() != declared) throw IllegalStateException("Download unvollständig: erwartet $declared Bytes, lokal ${partial.length()} Bytes.")
                if (!partial.renameTo(downloaded)) throw IllegalStateException("Abgeschlossener Download konnte nicht übernommen werden.")
                prefs.edit().putString("last_download_error", "").putString("last_download_exception", "").apply()
                val contentSha256 = sha256(downloaded)
                if (catalogCandidate != null && contentSha256 in readCatalogSet("web_catalog_seen_sha256")) {
                    throw IllegalStateException("Bereits gelernter Dateiinhalt (SHA-256). Quelle wird übersprungen.")
                }
                val detectedContainer = detectVideoContainer(downloaded)
                saveWebSourceContext(catalogCandidate, rawUrl, detectedContainer, contentType.ifBlank { "unbekannt" }, downloaded.length())
                val formatProbe = inspectVideoTechnicalMetadata(downloaded, contentType)
                if (!isSupportedAndroidVideoContainer(detectedContainer, formatProbe)) {
                    val reason = if (detectedContainer == "Ogg") {
                        formatProbe.optJSONObject("oggAnalysis")?.optString("nativeTheoraDecodeError")
                            ?.takeIf { it.isNotBlank() } ?: "Ogg enthält keinen nachweislich dekodierbaren Theora-Videostream."
                    } else "Nicht unterstützter oder nicht erkannter Videocontainer: $detectedContainer."
                    persistVideoFormatProbe(formatProbe, catalogCandidate, "unsupported_container", contentSha256, reason)
                    throw IllegalStateException("$reason Quelle: ${catalogCandidate?.source ?: host}.")
                }
                persistVideoFormatProbe(formatProbe, catalogCandidate, "inspected", contentSha256)
                update("Webvideo lokal empfangen", "${downloaded.length() / (1024 * 1024)} MB · ${detectedContainer} · SHA-256 wird geprüft.", 72, "running")
            } finally {
                disconnectConnection(connection)
            }
            processUserSelectedVideo(android.net.Uri.fromFile(downloaded).toString(), testMode, catalogCandidate)
            sha256(downloaded)
        } catch (error: Throwable) {
            prefs.edit()
                .putString("last_download_error", error.message ?: error.javaClass.simpleName)
                .putString("last_download_exception", error.javaClass.name)
                .apply()
            if (error is LearningTimeExpiredException || error is InterruptedException || error is java.io.InterruptedIOException) {
                val discardedBytes = if (partial.isFile) partial.length() else 0L
                partial.delete()
                prefs.edit().putLong("autonomous_partial_download_bytes", 0L).putLong("last_download_bytes", discardedBytes)
                    .putString("last_download_error", "Temporärer Download wegen Abbruch/Zeitende gelöscht").apply()
                update("Temporärer Download gelöscht", "${discardedBytes / (1024L * 1024L)} MB verworfen; nur Checkpoints und Provenienz bleiben erhalten.", prefs.getInt("progress", 5), "running")
                throw error
            }
            val sourceName = catalogCandidate?.source ?: runCatching { java.net.URI(rawUrl).host }.getOrNull().orEmpty().ifBlank { "Direkter Webimport" }
            val detail = "Quelle: $sourceName · Titel: ${catalogCandidate?.title ?: "Direkter Videoimport"} · Fundseite: ${safeDisplayUrl(catalogCandidate?.sourcePage ?: rawUrl)} · Medienadresse: ${safeDisplayUrl(catalogCandidate?.mediaUrl ?: rawUrl)} · HTTP: ${prefs.getString("last_download_http", "unbekannt")} · Antwort-MIME: ${prefs.getString("last_download_mime", "unbekannt")} · finale URL: ${prefs.getString("last_download_final_url", safeDisplayUrl(rawUrl))} · deklariert: ${prefs.getLong("last_download_declared_bytes", -1L)} Bytes · empfangen: ${prefs.getLong("last_download_bytes", 0L)} Bytes · Ausnahme: ${error.javaClass.name} · Format: ${prefs.getString("last_container", "Noch nicht erkannt")} · Fehler: ${error.message ?: error.javaClass.simpleName}"
            saveWebSourceContext(catalogCandidate, rawUrl,
                prefs.getString("last_container", "Noch nicht erkannt") ?: "Noch nicht erkannt",
                prefs.getString("last_mime", "unbekannt") ?: "unbekannt",
                prefs.getLong("last_download_bytes", 0L), detail)
            throw IllegalStateException(detail, error)
        } finally {
            downloaded.delete()
            partial.delete()
        }
    }

    private fun processUserSelectedVideo(uriString: String, testMode: Boolean, catalogCandidate: WebVideoCatalog.Candidate? = null, datasetRole: String = DATASET_ROLE_STANDARD) {
        if (!testMode && catalogCandidate == null) throw IllegalStateException("Eigene Videos dürfen nur im ausdrücklich markierten TESTMODUS verarbeitet werden.")
        update("Eigenes Testvideo wird vorbereitet", "Lokaler Import · Speicher, Akku und Videodatei werden geprüft.", 1, "running")
        checkLocalVideoStorage()

        val uri = android.net.Uri.parse(uriString)
        val clipId = "local_" + System.currentTimeMillis().toString()
        val videoFile = File(cacheDir, "$clipId.animation.mp4")
        var extracted = 0
        var durationMs = 0L
        var mime = contentResolver.getType(uri) ?: "unbekannt"
        var width = "?"
        var height = "?"
        var digest = ""
        var learner: StreamingTemporalLearner? = null
        var modelDelta: TemporalModelDelta? = null
        var validationSamples = ArrayList<TemporalValidationSample>()
        var validationBeforeLoss: Double? = null
        var validationAfterLoss: Double? = null
        var videoFormatProbe = JSONObject()
        var videoFormatSummary = "Videoformat: noch nicht ermittelt"
        try {
            val input = contentResolver.openInputStream(uri)
                ?: throw IllegalStateException("Android konnte das ausgewählte Video nicht öffnen.")
            input.use { source ->
                FileOutputStream(videoFile).use { output ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        if (cancelled.get()) throw InterruptedException("Lokaler Videoimport pausiert")
                        if (SystemClock.elapsedRealtime() >= autonomousDeadlineElapsedRealtime) throw LearningTimeExpiredException()
                        val count = source.read(buffer)
                        if (count < 0) break
                        val importLimit = if (catalogCandidate != null) autonomousMaxVideoBytes else MAX_VIDEO_FILE_BYTES
                        if (videoFile.length() + count > importLimit) {
                            throw IllegalStateException("Das ausgewählte Video überschreitet das zulässige Limit von ${importLimit / (1024L * 1024L)} MB.")
                        }
                        if (filesDir.usableSpace < count.toLong() + 64L * 1024L * 1024L) {
                            throw IllegalStateException("Zu wenig freier Speicher. Eine Reserve von 64 MB bleibt geschützt.")
                        }
                        output.write(buffer, 0, count)
                    }
                    output.fd.sync()
                }
            }
            val fileBytes = videoFile.length()
            if (fileBytes < 1024L) throw IllegalStateException("Ausgewähltes Video ist leer oder unvollständig ($fileBytes Bytes).")
            digest = sha256(videoFile)
            if (datasetRole != DATASET_ROLE_HOLDOUT_BEFORE && datasetRole != DATASET_ROLE_HOLDOUT_AFTER) {
                ZypherTemporalHoldoutProof.assertTrainingAllowed(File(filesDir, "zypher-training"), digest)
            }
            update("Eigenes Video lokal gespeichert", "${fileBytes / 1024} KB · SHA-256 berechnet · Video wird analysiert.", 12, "running")

            val isOgg = detectVideoContainer(videoFile) == "Ogg"
            val theoraFrames = if (isOgg) {
                update("Ogg/Theora wird dekodiert", "Xiph-Softwaredecoder · ARM64 · zeitgestempelte Frame-Aufbereitung.", 14, "running")
                TheoraDecoder.decodeFrames(videoFile, FRAMES_PER_CLIP, 128)
            } else emptyList()
            videoFormatProbe = inspectVideoTechnicalMetadata(videoFile, mime, verifyNativeTheora = false)
            videoFormatProbe.put("fileName", catalogCandidate?.title ?: (uri.lastPathSegment ?: "Lokale Videodatei"))
            if (isOgg && theoraFrames.isNotEmpty()) {
                val first = theoraFrames.first()
                val ogg = videoFormatProbe.optJSONObject("oggAnalysis") ?: JSONObject()
                ogg.put("nativeTheoraDecodeVerified", theoraFrames.size >= 2)
                    .put("nativeTheoraFramesDecoded", theoraFrames.size)
                    .put("nativeTheoraDurationUs", first.durationUs)
                    .put("nativeTheoraWidth", first.sourceWidth)
                    .put("nativeTheoraHeight", first.sourceHeight)
                    .put("nativeTheoraFrameRateNumerator", first.frameRateNumerator)
                    .put("nativeTheoraFrameRateDenominator", first.frameRateDenominator)
                    .put("nativeTheoraDecodeError", if (theoraFrames.size >= 2) "" else "Weniger als zwei Frames dekodiert.")
                videoFormatProbe.put("oggAnalysis", ogg)
                    .put("width", first.sourceWidth)
                    .put("height", first.sourceHeight)
                    .put("durationMs", first.durationUs / 1000L)
                    .put("nativeTheoraFrameRate", first.frameRateNumerator.toString() + "/" + first.frameRateDenominator)
            }
            persistVideoFormatProbe(videoFormatProbe, catalogCandidate, "inspected", digest)
            videoFormatSummary = summarizeVideoFormatProbe(videoFormatProbe)
            val retriever = if (isOgg) null else MediaMetadataRetriever()
            try {
                if (isOgg) {
                    val firstFrame = theoraFrames.first()
                    mime = "video/theora"
                    width = firstFrame.sourceWidth.toString()
                    height = firstFrame.sourceHeight.toString()
                    durationMs = firstFrame.durationUs / 1000L
                } else {
                    retriever!!.setDataSource(videoFile.absolutePath)
                    durationMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
                    mime = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_MIMETYPE) ?: mime
                    width = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH) ?: "?"
                    height = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT) ?: "?"
                    if (durationMs < 250L) {
                        val fallback = readDurationFromMp4(videoFile)
                        durationMs = fallback.first
                        if (mime == "unbekannt") mime = fallback.second
                    }
                    if (durationMs < 250L) {
                        throw IllegalStateException("Lokale MP4-Datei ohne gültige Videodauer: Dauer=${durationMs}ms · MIME=$mime · Auflösung=${width}x$height · Bytes=$fileBytes · SHA-256=$digest")
                    }
                }

                val count = if (isOgg) theoraFrames.size else minOf(FRAMES_PER_CLIP, (durationMs / 250L).toInt().coerceAtLeast(2))
                val options = intArrayOf(
                    MediaMetadataRetriever.OPTION_CLOSEST_SYNC,
                    MediaMetadataRetriever.OPTION_CLOSEST,
                    MediaMetadataRetriever.OPTION_PREVIOUS_SYNC,
                    MediaMetadataRetriever.OPTION_NEXT_SYNC
                )
                val activeLearner = StreamingTemporalLearner(File(filesDir, "zypher-training"))
                learner = activeLearner
                val holdoutEvaluation = datasetRole == DATASET_ROLE_HOLDOUT_BEFORE || datasetRole == DATASET_ROLE_HOLDOUT_AFTER
                val beforeModel = activeLearner.captureSnapshot()
                validationSamples = ArrayList()
                var hasPreviousFrame = false
                var temporalPairIndex = 0
                activeLearner.beginClip()
                try {
                    for (i in 0 until count) {
                        if (cancelled.get()) throw InterruptedException("Lokaler Videoimport pausiert")
                        val timeUs = if (isOgg) theoraFrames.getOrNull(i)?.timestampUs ?: 0L else ((durationMs - 1L).coerceAtLeast(1L) * 1000L * i / (count - 1).coerceAtLeast(1))
                        var bitmap: Bitmap? = if (isOgg) theoraFrames.getOrNull(i)?.bitmap else null
                        if (!isOgg) {
                            for (option in options) {
                                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
                                    try { bitmap = retriever!!.getScaledFrameAtTime(timeUs, option, 128, 128) } catch (_: Exception) {}
                                }
                                if (bitmap == null) {
                                    try { bitmap = retriever!!.getFrameAtTime(timeUs, option) } catch (_: Exception) {}
                                }
                                if (bitmap != null) break
                            }
                        }
                        val original = bitmap ?: continue
                        val scaled = if (original.width > 128 || original.height > 128) {
                            val ratio = minOf(128f / original.width, 128f / original.height)
                            Bitmap.createScaledBitmap(
                                original,
                                (original.width * ratio).toInt().coerceAtLeast(1),
                                (original.height * ratio).toInt().coerceAtLeast(1),
                                true
                            ).also { if (it !== original) original.recycle() }
                        } else original
                        try {
                            // A true unseen-video holdout is evaluation-only: every temporal pair
                            // is withheld from SGD. It is never mixed into the training split.
                            val trainPair = !holdoutEvaluation && (!hasPreviousFrame || (temporalPairIndex + 1) % 5 != 0)
                            val holdout = activeLearner.observeWithHoldout(scaled, trainPair)
                            if (hasPreviousFrame) {
                                if (holdout != null) validationSamples.add(holdout)
                                temporalPairIndex++
                            } else {
                                hasPreviousFrame = true
                            }
                            extracted++
                        } finally {
                            scaled.recycle()
                        }
                        val frameProgress = 15 + ((i + 1) * 70 / count)
                        update(
                            if (holdoutEvaluation) "Unbekanntes Prüfvideo wird ausgewertet" else if (isOgg) "Ogg/Theora wird gelernt" else "Eigenes Video wird gelernt",
                            if (holdoutEvaluation) "$extracted von $count Frames geprüft · kein Trainingsupdate ausgeführt." else "$extracted von $count Frames verarbeitet · ${activeLearner.trainingSteps} Lernschritte.",
                            frameProgress,
                            "running"
                        )
                    }
                } finally {
                    activeLearner.endClip()
                }
                if (extracted < 2) {
                    throw IllegalStateException("Zu wenige Frames aus dem eigenen Video extrahiert: $extracted/$count · Dauer=${durationMs}ms · MIME=$mime · Auflösung=${width}x$height · Bytes=$fileBytes · SHA-256=$digest")
                }
                if (validationSamples.size < 2) {
                    throw IllegalStateException("Zu wenige unabhängige zeitliche Prüfpaare: ${validationSamples.size}. Mindestens zwei werden benötigt.")
                }
                validationBeforeLoss = activeLearner.evaluate(beforeModel, validationSamples)
                val delta = activeLearner.measureChange(beforeModel)
                if (!holdoutEvaluation) activeLearner.save()
                validationAfterLoss = activeLearner.evaluate(activeLearner.captureSnapshot(), validationSamples)
                if (!holdoutEvaluation) {
                    val persistedHash = StreamingTemporalLearner(File(filesDir, "zypher-training")).captureSnapshot().sha256
                    if (persistedHash != delta.afterSha256) {
                        throw IllegalStateException("Gespeicherte Modellgewichte stimmen nicht mit dem trainierten Zustand überein.")
                    }
                }
                modelDelta = delta
            } finally {
                try { retriever?.release() } catch (_: Exception) {}
                theoraFrames.forEach { if (!it.bitmap.isRecycled) runCatching { it.bitmap.recycle() } }
            }

            val activeLearner = learner ?: throw IllegalStateException("Lernmodell wurde nicht initialisiert.")
            if (datasetRole == DATASET_ROLE_HOLDOUT_BEFORE || datasetRole == DATASET_ROLE_HOLDOUT_AFTER) {
                val loss = validationAfterLoss ?: throw IllegalStateException("Holdout-Messung lieferte keinen gültigen Fehlerwert.")
                val phase = if (datasetRole == DATASET_ROLE_HOLDOUT_BEFORE) {
                    ZypherTemporalHoldoutProof.Phase.BEFORE_TRAINING
                } else {
                    ZypherTemporalHoldoutProof.Phase.AFTER_TRAINING
                }
                val report = ZypherTemporalHoldoutProof.record(
                    File(filesDir, "zypher-training"),
                    phase,
                    digest,
                    activeLearner.captureSnapshot().sha256,
                    activeLearner.trainingSteps,
                    validationSamples.size,
                    loss
                )
                val deltaText = if (phase == ZypherTemporalHoldoutProof.Phase.AFTER_TRAINING) {
                    " · MSE vorher ${report.optDouble("temporalPredictionMse") - report.optDouble("deltaMseVsBefore")} → nachher ${report.optDouble("temporalPredictionMse")} · Verbesserung ${if (report.optBoolean("improvedVsBefore")) "JA" else "NEIN"}"
                } else {
                    " · Baseline gespeichert; jetzt auf anderen Videos trainieren und anschließend exakt dieselbe Datei erneut prüfen."
                }
                update(
                    if (phase == ZypherTemporalHoldoutProof.Phase.BEFORE_TRAINING) "Unbekanntes Prüfvideo als Baseline gespeichert" else "Unabhängige Lernprüfung abgeschlossen",
                    "${validationSamples.size} nicht trainierte Frame-Paare · Video-SHA-256 $digest · Modell-SHA-256 ${activeLearner.captureSnapshot().sha256} · zeitlicher Vorhersage-MSE $loss$deltaText · Video wurde nicht zum Training verwendet.",
                    100,
                    "completed"
                )
                return
            }

            val checkpoint = loadStreamingCheckpoint()
            val completed = checkpoint.optJSONArray("completed") ?: JSONArray()
            completed.put(clipId)
            checkpoint.put("completed", completed)
            checkpoint.put("source", "mixed_local_and_anim2code")
            checkpoint.put("pipeline", "zypher-streaming-learning-v0.17")
            val delta = modelDelta ?: throw IllegalStateException("Modelländerung wurde nicht gemessen.")
            checkpoint.put("training_steps", activeLearner.trainingSteps)
            checkpoint.put("model_sha256", delta.afterSha256)
            checkpoint.put("model_sha256_before_last_clip", delta.beforeSha256)
            checkpoint.put("model_changed_parameters_last_clip", delta.changedParameters)
            checkpoint.put("model_parameter_count", delta.parameterCount)
            checkpoint.put("model_delta_l2_last_clip", delta.l2Delta)
            checkpoint.put("gradient_l2_last_clip", activeLearner.lastGradientL2)
            checkpoint.put("gradient_finite_last_clip", activeLearner.lastGradientFinite)
            checkpoint.put("optimizer_updates_last_clip", activeLearner.optimizerUpdates)
            checkpoint.put("training_execution_device", "Android CPU · no GPU training claim")
            checkpoint.put("model_persistence_verified", true)
            checkpoint.put("validation_samples_last_clip", validationSamples.size)
            checkpoint.put("validation_loss_before_last_clip", validationBeforeLoss ?: JSONObject.NULL)
            checkpoint.put("validation_loss_after_last_clip", validationAfterLoss ?: JSONObject.NULL)
            checkpoint.put("validation_improved_last_clip", validationBeforeLoss != null && validationAfterLoss != null && validationAfterLoss < validationBeforeLoss)
            checkpoint.put("last_loss", activeLearner.lastLoss.toDouble())
            checkpoint.put("model_file", "streaming-temporal-model-v001.bin")
            checkpoint.put("model_bytes", activeLearner.modelBytes())
            val records = checkpoint.optJSONArray("records") ?: JSONArray()
            records.put(JSONObject()
                .put("clip_id", clipId)
                .put("source_id", catalogCandidate?.source ?: "user_selected_local")
                .put("source_url", catalogCandidate?.sourcePage ?: uri.toString())
                .put("source_media_url", catalogCandidate?.mediaUrl ?: uri.toString())
                .put("source_title", catalogCandidate?.title ?: "selected-video")
                .put("source_creator", catalogCandidate?.creator ?: "")
                .put("source_uri_scheme", uri.scheme ?: "unknown")
                .put("source_display_name", uri.lastPathSegment ?: "selected-video")
                .put("license", catalogCandidate?.license ?: "USER_SUPPLIED_UNVERIFIED")
                .put("license_source", catalogCandidate?.source ?: "user_selected_test_video")
                .put("test_mode", testMode)
                .put("dataset_role", datasetRole)
                .put("quality_group", if (datasetRole == DATASET_ROLE_QUALITY) QUALITY_GROUP_ID else "")
                .put("quality_cohort", datasetRole == DATASET_ROLE_QUALITY)
                .put("experiment_id", if (datasetRole == DATASET_ROLE_QUALITY) "quality-cohort-2026-12" else "")
                .put("video_sha256", digest)
                .put("video_file_bytes", videoFile.length())
                .put("video_duration_ms", durationMs)
                .put("video_frame_rate", if (isOgg) theoraFrames.first().frameRateNumerator.toString() + "/" + theoraFrames.first().frameRateDenominator else "")
                .put("video_frame_timestamps_us", if (isOgg) JSONArray(theoraFrames.map { it.timestampUs }) else JSONArray())
                .put("video_mime", mime)
                .put("video_container", videoFormatProbe.optString("container", "unbekannt"))
                .put("video_format_summary", videoFormatSummary)
                .put("video_format_probe", videoFormatProbe)
                .put("video_video_codec", videoFormatCodecs(videoFormatProbe, "video"))
                .put("video_audio_codec", videoFormatCodecs(videoFormatProbe, "audio"))
                .put("video_width", width)
                .put("video_height", height)
                .put("frame_count_processed", extracted)
                .put("training_steps_after_clip", activeLearner.trainingSteps)
                .put("model_sha256_before", delta.beforeSha256)
                .put("model_sha256_after", delta.afterSha256)
                .put("model_changed_parameters", delta.changedParameters)
                .put("model_parameter_count", delta.parameterCount)
                .put("model_delta_l2", delta.l2Delta)
                .put("gradient_l2", activeLearner.lastGradientL2)
                .put("gradient_finite", activeLearner.lastGradientFinite)
                .put("optimizer_updates", activeLearner.optimizerUpdates)
                .put("training_execution_device", "Android CPU")
                .put("model_persistence_verified", true)
                .put("validation_samples", validationSamples.size)
                .put("validation_loss_before", validationBeforeLoss ?: JSONObject.NULL)
                .put("validation_loss_after", validationAfterLoss ?: JSONObject.NULL)
                .put("validation_loss_delta", if (validationBeforeLoss != null && validationAfterLoss != null) validationAfterLoss - validationBeforeLoss else JSONObject.NULL)
                .put("validation_improved", validationBeforeLoss != null && validationAfterLoss != null && validationAfterLoss < validationBeforeLoss)
                .put("model_file", "streaming-temporal-model-v001.bin")
                .put("stream_mode", "verified_local_file")
                .put("raw_video_saved", false)
                .put("frames_saved", false)
                .put("split", "train"))
            checkpoint.put("records", records)
            saveStreamingCheckpoint(checkpoint)
            update(
                if (catalogCandidate != null) "Öffentliches Katalogvideo verarbeitet" else "Eigenes Testvideo verarbeitet",
                "$extracted Frames · ${activeLearner.trainingSteps} Lernschritte insgesamt · ${delta.changedParameters}/${delta.parameterCount} Modellparameter verändert · Validierung ${validationSamples.size} Paare: ${validationBeforeLoss ?: "n/a"} → ${validationAfterLoss ?: "n/a"} · $videoFormatSummary · Modellhash und Speicherung geprüft · Modell ${activeLearner.modelBytes()} Bytes · Video und Frames nicht dauerhaft gespeichert.",
                100,
                "completed"
            )
        } finally {
            videoFile.delete()
            File(videoFile.absolutePath + ".part").delete()
        }
    }

    private fun checkLocalVideoStorage() {
        if (filesDir.usableSpace < 64L * 1024L * 1024L) {
            throw IllegalStateException("Weniger als 64 MB freier Speicher. Der lokale Videoimport wird vorsorglich gestoppt.")
        }
        val battery = registerReceiver(null, android.content.IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val level = battery?.getIntExtra("level", -1) ?: -1
        val scale = battery?.getIntExtra("scale", 100) ?: 100
        val percent = if (level >= 0 && scale > 0) level * 100 / scale else 100
        val batteryStatus = battery?.getIntExtra(android.os.BatteryManager.EXTRA_STATUS, -1) ?: -1
        val charging = batteryStatus == android.os.BatteryManager.BATTERY_STATUS_CHARGING ||
            batteryStatus == android.os.BatteryManager.BATTERY_STATUS_FULL
        if (percent in 0..24 && !charging) {
            throw IllegalStateException("Akku unter 25 %. Bitte laden und den lokalen Videoimport erneut starten.")
        }
        val power = getSystemService(POWER_SERVICE) as PowerManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q &&
            power.currentThermalStatus >= PowerManager.THERMAL_STATUS_SEVERE) {
            throw IllegalStateException("Smartphone ist zu heiß. Vor dem lokalen Videoimport bitte abkühlen lassen.")
        }
    }

        private fun listDatasetFiles(): List<String> {
        val result = mutableListOf<String>()
        var next = "https://huggingface.co/api/datasets/$SOURCE_ID/tree/main/data/train?recursive=true&expand=false&limit=1000"
        var pages = 0
        while (next.isNotBlank() && pages++ < 20 && !cancelled.get()) {
            val connection = openPinnedSourceConnection(
                next, 15_000, 30_000,
                mapOf("User-Agent" to "ZypherAI-Android/1.9.14")
            )
            try {
                if (connection.responseCode !in 200..299) throw IllegalStateException("Datensatzliste nicht erreichbar (HTTP ${connection.responseCode}).")
                val array = JSONArray(connection.inputStream.bufferedReader().use { it.readText() })
                for (i in 0 until array.length()) {
                    val item = array.getJSONObject(i)
                    if (item.optString("type") == "file") result.add(item.optString("path"))
                }
                next = connection.getHeaderField("Link")?.split(",")
                    ?.firstOrNull { it.contains("rel=\"next\"") }
                    ?.substringAfter('<')?.substringBefore('>') ?: ""
            } finally { disconnectConnection(connection) }
        }
        if (next.isNotBlank() && !cancelled.get()) {
            throw IllegalStateException("Datensatzliste überschreitet 20 Seiten. Import wird gestoppt, statt einen unvollständigen Datensatz als vollständig zu markieren.")
        }
        return result
    }

    private fun downloadFile(path: String, destination: File): File {
        destination.parentFile?.mkdirs()
        val part = File(destination.absolutePath + ".part")
        val encoded = path.split('/').joinToString("/") { URLEncoder.encode(it, "UTF-8").replace("+", "%20") }
        val url = URL("https://huggingface.co/datasets/$SOURCE_ID/resolve/main/$encoded")
        var offset = if (part.exists()) part.length() else 0L
        val headers = if (offset > 0) mapOf(
            "User-Agent" to "ZypherAI-Android/1.9.6",
            "Range" to "bytes=$offset-"
        ) else mapOf("User-Agent" to "ZypherAI-Android/1.9.6")
        val connection = openPinnedSourceConnection(url.toString(), 20_000, 60_000, headers)
        try {
            val code = connection.responseCode
            if (code !in listOf(200, 206)) throw IllegalStateException("Download fehlgeschlagen (HTTP $code): $path")
            if (code == 200 && offset > 0) { part.delete(); offset = 0 }
            val declaredLength = connection.getHeaderFieldLong("Content-Length", -1L)
            val declaredTotal = if (code == 206) {
                val header = connection.getHeaderField("Content-Range") ?: ""
                Regex("^bytes\\s+\\d+-\\d+/(\\d+)$").find(header)?.groupValues?.getOrNull(1)?.toLongOrNull() ?: -1L
            } else declaredLength
            if (declaredTotal > MAX_VIDEO_FILE_BYTES) {
                part.delete()
                throw IllegalStateException("Video überschreitet das lokale Cache-Limit von 512 MB: $declaredTotal Bytes.")
            }
            var expectedFileLength = declaredLength.takeIf { it >= 0L }
            if (code == 206) {
                val range = connection.getHeaderField("Content-Range")
                    ?: throw IllegalStateException("Fortsetzungsdownload ohne Content-Range-Header: $path")
                val match = Regex("^bytes\\s+(\\d+)-(\\d+)/(\\d+)$").find(range)
                val rangeStart = match?.groupValues?.getOrNull(1)?.toLongOrNull()
                val rangeEnd = match?.groupValues?.getOrNull(2)?.toLongOrNull()
                val totalLength = match?.groupValues?.getOrNull(3)?.toLongOrNull()
                if (rangeStart != offset || rangeEnd == null || totalLength == null || rangeEnd < rangeStart || rangeEnd + 1L != totalLength) {
                    part.delete()
                    throw IllegalStateException("Ungültiger oder unvollständiger Content-Range beim Fortsetzen: erwartet ab Byte $offset bis Dateiende, erhalten $range")
                }
                expectedFileLength = totalLength
            } else if (offset == 0L) {
                expectedFileLength = connection.getHeaderFieldLong("Content-Length", -1L).takeIf { it >= 0L }
            }
            connection.inputStream.use { input ->
                FileOutputStream(part, offset > 0).use { output ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        if (cancelled.get()) throw InterruptedException("Import pausiert")
                        val count = input.read(buffer)
                        if (count < 0) break
                        if (part.length() + count > MAX_VIDEO_FILE_BYTES) {
                            throw IllegalStateException("Video überschreitet das lokale Cache-Limit von 512 MB: $path")
                        }
                        if (filesDir.usableSpace < count.toLong() + 64L * 1024L * 1024L) {
                            throw IllegalStateException("Zu wenig freier Speicher für den lokalen Video-Cache. Mindestens 64 MB Reserve bleiben geschützt.")
                        }
                        output.write(buffer, 0, count)
                    }
                    output.fd.sync()
                }
            }
            if (expectedFileLength != null && part.length() != expectedFileLength) {
                throw IllegalStateException("Download unvollständig: erwartet $expectedFileLength Bytes, lokal ${part.length()} Bytes: $path")
            }
            if (!part.renameTo(destination)) throw IllegalStateException("Temporäre Datei konnte nicht übernommen werden.")
            return destination
        } finally { disconnectConnection(connection) }
    }

    private data class DatasetRights(val license: String, val revision: String)

    /**
     * Read the license from the official Hugging Face dataset card, not from an
     * assumed default. Animation2Code declares CC BY 4.0 at repository level;
     * individual clip metadata files contain provenance but omit the license.
     */
    private fun fetchDatasetRights(): DatasetRights {
        val connection = openPinnedSourceConnection(
            "https://huggingface.co/api/datasets/$SOURCE_ID", 15_000, 30_000,
            mapOf("User-Agent" to "ZypherAI-Android/1.9.7")
        )
        try {
            if (connection.responseCode !in 200..299) {
                throw IllegalStateException("Offizielle Datensatz-Lizenz nicht erreichbar (HTTP ${connection.responseCode}).")
            }
            val info = JSONObject(connection.inputStream.bufferedReader().use { it.readText() })
            val cardData = info.optJSONObject("cardData")
                ?: throw IllegalStateException("Hugging-Face-Datensatzkarte ohne cardData. Trainingsimport bleibt gesperrt.")
            val declared = cardData.optString("license", "").trim().lowercase()
            val license = when (declared) {
                "cc-by-4.0" -> "CC-BY-4.0"
                "cc0-1.0" -> "CC0-1.0"
                else -> throw IllegalStateException(
                    if (declared.isBlank()) "Datensatzkarte enthält keine ausdrückliche Lizenz. Trainingsimport bleibt gesperrt."
                    else "Nicht freigegebene Datensatzlizenz: $declared"
                )
            }
            val revision = info.optString("sha", "").trim()
            if (revision.isBlank()) throw IllegalStateException("Datensatzrevision konnte nicht verifiziert werden.")
            return DatasetRights(license, revision)
        } finally {
            disconnectConnection(connection)
        }
    }

    private fun validateRights(metadata: JSONObject, datasetLicense: String): String {
        val creator = metadata.optString("url")
        if (!creator.startsWith("https://")) throw IllegalStateException("Clip ohne HTTPS-Creator-Provenienz wird blockiert.")
        val clipLicense = metadata.optString("license", "").trim()
        val declared = if (clipLicense.isNotBlank()) clipLicense.uppercase() else datasetLicense
        val license = when (declared) {
            "CC0-1.0", "CC-BY-4.0", "EXPLICIT-COMMERCIAL-TRAINING-PERMISSION" -> declared
            else -> throw IllegalStateException(
                if (clipLicense.isBlank()) "Weder Clip-Metadaten noch offizielle Datensatzkarte weisen eine freigegebene Trainingslizenz aus."
                else "Nicht freigegebene Lizenz: $clipLicense"
            )
        }
        if (metadata.has("ai_training_allowed") && !metadata.optBoolean("ai_training_allowed"))
            throw IllegalStateException("KI-Training für diesen Clip nicht erlaubt.")
        if (metadata.has("commercial_use_allowed") && !metadata.optBoolean("commercial_use_allowed"))
            throw IllegalStateException("Kommerzielle Nutzung für diesen Clip nicht erlaubt.")
        return license
    }

                    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) { val n = input.read(buffer); if (n < 0) break; digest.update(buffer, 0, n) }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

            private fun update(title: String, message: String, progress: Int, status: String) {
        val editor = prefs.edit().putString("title", title).putString("message", message)
            .putInt("progress", progress).putString("status", status)
            .putLong("updated_at", System.currentTimeMillis())
        if (status == "completed" || status == "failed" || status == "paused") {
            editor.putLong("run_finished_elapsed_ms", SystemClock.elapsedRealtime())
        }
        editor.apply()
        activeRunId?.takeIf { UnifiedAutonomousTrainingCoordinator.snapshot(this).runId == it }?.let {
            UnifiedAutonomousTrainingCoordinator.updatePhase(this, title)
        }
        val manager = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        manager.notify(NOTIFICATION_ID, notification(title, message, progress))
    }

    private fun notification(title: String, detail: String, progress: Int): Notification {
        val open = PendingIntent.getActivity(this, 130, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val stop = PendingIntent.getService(this, 131, Intent(this, OnDeviceVideoTrainingService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val builder = if (Build.VERSION.SDK_INT >= 26) Notification.Builder(this, CHANNEL_ID) else Notification.Builder(this)
        return builder.setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle("Zypher AI · $title").setContentText(detail)
            .setStyle(Notification.BigTextStyle().bigText(detail)).setContentIntent(open)
            .setProgress(100, progress.coerceIn(0, 100), false).setOngoing(true)
            .addAction(Notification.Action.Builder(android.R.drawable.ic_media_pause, "Pausieren", stop).build()).build()
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= 26) {
            val channel = NotificationChannel(CHANNEL_ID, "Zypher AI Datenaufbereitung", NotificationManager.IMPORTANCE_LOW)
            (getSystemService(NOTIFICATION_SERVICE) as NotificationManager).createNotificationChannel(channel)
        }
    }

    /**
     * Android 15 limits dataSync foreground services to a cumulative runtime budget.
     * Stop cleanly and preserve the last completed-clip checkpoint when the OS budget expires.
     */
    override fun onTimeout(startId: Int, fgsType: Int) {
        if ((fgsType and ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC) != 0) {
            cancelled.set(true)
            workerThread?.interrupt()
            update(
                "Import pausiert",
                "Android hat das Zeitlimit für den Daten-Synchronisierungsdienst erreicht. Der Checkpoint bleibt erhalten; später fortsetzen.",
                prefs.getInt("progress", 0),
                "paused"
            )
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf(startId)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        const val ACTION_START = "studio.zypher.rendernode.action.START_ON_DEVICE_TRAINING"
        const val ACTION_STOP = "studio.zypher.rendernode.action.STOP_ON_DEVICE_TRAINING"
        const val EXTRA_LOCAL_VIDEO_URI = "studio.zypher.rendernode.extra.LOCAL_VIDEO_URI"
        const val EXTRA_WEB_VIDEO_URL = "studio.zypher.rendernode.extra.WEB_VIDEO_URL"
        const val EXTRA_AUTONOMOUS_CATALOG = "studio.zypher.rendernode.extra.AUTONOMOUS_CATALOG"
        const val EXTRA_ALLOW_MOBILE_DATA = "studio.zypher.rendernode.extra.ALLOW_MOBILE_DATA"
        const val EXTRA_RUN_DURATION_MS = "studio.zypher.rendernode.extra.RUN_DURATION_MS"
        const val DEFAULT_AUTONOMOUS_DURATION_MS = 60L * 60L * 1000L
        const val EXTRA_TEST_MODE = "studio.zypher.rendernode.extra.TEST_MODE"
        const val EXTRA_RUN_ID = "studio.zypher.rendernode.extra.RUN_ID"
        const val EXTRA_NIGHT_RUN = "studio.zypher.rendernode.extra.NIGHT_RUN"
        const val EXTRA_DATASET_ROLE = "studio.zypher.rendernode.extra.DATASET_ROLE"
        const val DATASET_ROLE_STANDARD = "standard_test"
        const val DATASET_ROLE_QUALITY = "quality_test"
        const val DATASET_ROLE_HOLDOUT_BEFORE = "holdout_baseline"
        const val DATASET_ROLE_HOLDOUT_AFTER = "holdout_after"
        private const val QUALITY_GROUP_ID = "high_quality_ai_01"
        private const val SOURCE_ID = "anim2code/dataset"
        private const val MIN_FREE_STORAGE_RESERVE_BYTES = 64L * 1024L * 1024L
        private const val MAX_VIDEO_FILE_BYTES = 512L * 1024L * 1024L
        private const val FRAMES_PER_CLIP = 500
        private const val PREFS = "zypher_ondevice_training"
        private const val CHANNEL_ID = "zypher_ondevice_training"
        private const val NOTIFICATION_ID = 13013
    }
}
