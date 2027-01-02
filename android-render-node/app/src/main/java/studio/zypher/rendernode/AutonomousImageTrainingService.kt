package studio.zypher.rendernode

import android.app.Notification
import android.app.NotificationChannel
import android.app.PendingIntent
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.BatteryManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.PushbackInputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

/** Autonomous public-web image ingestion with fail-closed license review and on-device prototype training. */
internal class AutonomousImageTrainingService : Service() {
    private data class ImageDownloadResult(
        val httpStatus: Int,
        val contentType: String,
        val expectedBytes: Long,
        val downloadedBytes: Long,
        val finalUrl: String
    )
    private class SkippedImageException(message: String) : IllegalStateException(message)
    private class HttpImageException(val status: Int, val retryAfterMs: Long?, message: String) : java.io.IOException(message)

    private val cancelled = AtomicBoolean(false)
    @Volatile private var active = false
    private var thread: Thread? = null
    @Volatile private var activeConnection: HttpURLConnection? = null
    @Volatile private var lastNotificationElapsedMs = 0L
    @Volatile private var lastNotificationMessage = ""
    private var wakeLock: PowerManager.WakeLock? = null
    private val publicRequestLock = Any()
    private var lastPublicRequestElapsed = 0L
    private val prefs by lazy { getSharedPreferences(PREFS, MODE_PRIVATE) }

    override fun onCreate() {
        super.onCreate()
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= 26) {
            manager.createNotificationChannel(NotificationChannel(CHANNEL, "Zypher Bildlernen", NotificationManager.IMPORTANCE_LOW))
        }
        startForeground(NOTIFICATION_ID, notification("Autonomes Bildlernen wird vorbereitet"))
        val power = getSystemService(Context.POWER_SERVICE) as PowerManager
        wakeLock = power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "ZypherAI:AutonomousImageLearning").apply {
            setReferenceCounted(false)
            // Keep the CPU awake until the selected deadline and any in-flight
            // image finish/cleanup have completed. finally releases this lock.
            acquire()
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            // Ignore stale stop intents from a previous run. Otherwise a delayed
            // ACTION_STOP can immediately cancel the next run after it starts.
            val requestedStopRunId = intent.getStringExtra(EXTRA_RUN_ID)
            val currentRunId = prefs.getString("run_id", "").orEmpty()
            if (!requestedStopRunId.isNullOrBlank() && requestedStopRunId != currentRunId) {
                if (!active) {
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    stopSelf(startId)
                }
                return START_NOT_STICKY
            }
            // Manual cancellation is immediate: abort the active HTTP request and interrupt the worker.
            cancelled.set(true)
            prefs.edit().putString("status", "stopping")
                .putString("phase", "Lauf wird sofort abgebrochen · aktiver Download und Verarbeitung werden beendet")
                .apply()
            activeConnection?.disconnect()
            thread?.takeIf { it.isAlive && it !== Thread.currentThread() }?.interrupt()
            PublicWebMediaCatalog.cancelActiveRequestsFor(thread)
            publishNotification("Bildlernen wird sofort abgebrochen", force = true)
            if (!active) {
                cleanupImageTempFiles()
                val runId = prefs.getString("run_id", "").orEmpty()
                prefs.edit().putString("status", "stopped_partial").putInt("progress", 0)
                    .putString("phase", "Bildlernen gestoppt · temporäre Dateien geprüft · Checkpoints bleiben erhalten.").apply()
                if (runId.isNotBlank()) UnifiedAutonomousTrainingCoordinator.tryFinalizeManual(this, runId)
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf(startId)
            }
            return START_NOT_STICKY
        }
        if (intent?.action == ACTION_START && !active) {
            val runId = intent.getStringExtra(EXTRA_RUN_ID).orEmpty()
            val duration = intent.getLongExtra(EXTRA_DURATION_MS, 60L * 60L * 1000L).coerceIn(5L * 60_000L, 6L * 60L * 60L * 1000L)
            val allowMobile = intent.getBooleanExtra(EXTRA_ALLOW_MOBILE_DATA, false)
            prefs.edit()
                .putLong("service_deadline_epoch_ms", System.currentTimeMillis() + duration)
                .putBoolean("service_allow_mobile_data", allowMobile)
                .apply()
            launchWorker(startId, runId, duration, allowMobile)
        } else if (intent == null && !active) {
            // Android may recreate a killed foreground-service process with a null
            // Intent. Resume the same on-device run only while its original deadline
            // and unified-run ownership are still valid.
            val runId = prefs.getString("run_id", "").orEmpty()
            val status = prefs.getString("status", "idle").orEmpty()
            val remaining = prefs.getLong("service_deadline_epoch_ms", 0L) - System.currentTimeMillis()
            val unified = getSharedPreferences(UnifiedAutonomousTrainingCoordinator.PREFS, MODE_PRIVATE)
            val ownedRun = unified.getString("run_id", "").orEmpty() == runId &&
                !unified.getBoolean("stop_requested", false)
            if (runId.isNotBlank() && status in setOf("starting", "running") && ownedRun && remaining > 0L) {
                launchWorker(startId, runId, remaining,
                    prefs.getBoolean("service_allow_mobile_data", false))
                publishNotification("Bildlernen nach System-Neustart fortgesetzt", force = true)
            } else {
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf(startId)
                return START_NOT_STICKY
            }
        }
        return if (active) START_STICKY else START_NOT_STICKY
    }

    private fun launchWorker(startId: Int, runId: String, duration: Long, allowMobile: Boolean) {
        active = true
        cancelled.set(false)
        thread = Thread({ runWorker(startId, runId, duration, allowMobile) },
            "ZypherAutonomousImageLearning").also { it.start() }
    }

    private fun stopRequested(): Boolean {
        if (cancelled.get()) return true
        val workerState = prefs.getString("status", "idle").orEmpty()
        if (workerState in setOf("stopping", "cancelling")) return true
        val runId = prefs.getString("run_id", "").orEmpty()
        if (runId.isBlank()) return false
        val unified = getSharedPreferences(UnifiedAutonomousTrainingCoordinator.PREFS, MODE_PRIVATE)
        return unified.getString("run_id", "") == runId && unified.getBoolean("stop_requested", false)
    }

    private fun runWorker(startId: Int, runId: String, duration: Long, allowMobile: Boolean) {
        val started = android.os.SystemClock.elapsedRealtime()
        val deadline = started + duration
        val imageDiscoveryTarget = PublicWebMediaCatalog.imageDiscoveryTargetForDuration(duration)
        fun deadlineReached(): Boolean = android.os.SystemClock.elapsedRealtime() >= deadline
        fun imageDiscoveryDeadlineReached(): Boolean =
            PublicWebMediaCatalog.imageDiscoveryShouldStop(
                android.os.SystemClock.elapsedRealtime() - started,
                duration,
                stopRequested()
            )
        val workerThread = Thread.currentThread()
        // Enforce the selected runtime even if a remote server stalls during a blocking read.
        // At the deadline, close only this worker's active public requests; the normal
        // deadline path then records the current source for the next run.
        val deadlineWatcher = Thread({
            while (active && !stopRequested() && !deadlineReached()) {
                try {
                    Thread.sleep((deadline - android.os.SystemClock.elapsedRealtime()).coerceIn(1L, 250L))
                } catch (_: InterruptedException) {
                    return@Thread
                }
            }
            if (active && !stopRequested() && deadlineReached()) {
                activeConnection?.disconnect()
                PublicWebMediaCatalog.cancelActiveRequestsFor(workerThread)
            }
        }, "ZypherImageDeadline")
        deadlineWatcher.isDaemon = true
        deadlineWatcher.start()
        var retryCurrentCandidateAtDeadline = false
        var processed = 0
        var skipped = 0
        var failures = 0
        var totalDownloadedBytes = 0L
        var totalTrainingSteps = 0L
        var totalOptimizerUpdates = 0L
        var imageParameterCount = 0
        var maxChangedParameters = 0
        var trainingEligibleSources = 0
        var licenseReviewOpen = 0
        var licenseRestrictedSources = 0
        var rightsApiCandidatesApprovedAtTrainingGate = 0
        var rightsApiCandidatesReviewOpenAtTrainingGate = 0
        var rightsApiCandidatesRestrictedAtTrainingGate = 0
        var rightsApiCandidatesProcessed = 0
        var archiveFilesDownloaded = 0
        var archiveEntriesInspected = 0
        var archiveEntriesSkipped = 0
        var archiveImagesExtracted = 0
        var archiveImagesTrained = 0
        var archiveExpandedBytes = 0L
        val archiveSkipReasons = linkedMapOf<String, Int>()
        var totalLossBefore = 0.0
        var totalLossAfter = 0.0
        var allCheckpointReloadsVerified = true
        var latestModelHash = ""
        var initialTrainingSteps = 0L
        var initialCheckpointFileSha256 = ""
        val reports = JSONArray()
        val tempDir = File(cacheDir, "zypher-image-ingestion").apply { mkdirs() }
        try {
            tempDir.listFiles()?.forEach { it.delete() }
            prefs.edit().putString("run_id", runId).putString("status", "running")
                .putLong("run_started_elapsed_ms", started).putLong("run_finished_elapsed_ms", 0L)
                .putString("phase", "Öffentliche Bildquellen suchen").putInt("progress", 0)
                .putInt("images_candidates_found", 0).putInt("images_processed", 0)
                .putInt("images_skipped", 0).putInt("images_failed", 0)
                .putBoolean("allow_mobile_data", allowMobile)
                .putString("last_error", "")
                .putInt("run_temp_files_deleted", 0).putLong("run_temp_bytes_freed", 0L)
                .putString("current_image_download_status", "idle")
                .putInt("current_image_download_percent", -1)
                .putLong("current_image_downloaded_bytes", 0L)
                .putLong("current_image_expected_bytes", 0L)
                .putString("current_image_title", "")
                .putInt("current_image_index", 0).putInt("current_image_total", 0)
                .putLong("run_deadline_epoch_ms", System.currentTimeMillis() + duration)
                .putLong("live_training_steps", 0L).putLong("live_optimizer_updates", 0L)
                .putInt("live_parameter_count", 0).putInt("live_changed_parameters", 0)
                .putLong("current_image_training_steps", 0L).putInt("current_image_changed_parameters", 0)
                .putString("latest_report_path", "").putString("latest_report", "")
                .apply()
            publishNotification("Öffentliche Bildquellen werden gesucht", force = true)
            val networkState = networkDiagnostics(allowMobile)
            prefs.edit().putString("network_diagnostics", networkState.toString()).apply()
            check(networkState.optBoolean("allowed", false)) {
                "Bildsuche kann die freigegebene Verbindung nicht als nutzbar erkennen: " +
                    networkState.optString("reason", "Netzwerkstatus unbekannt")
            }
            val battery = (getSystemService(Context.BATTERY_SERVICE) as BatteryManager)
                .getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
            check(battery < 0 || battery >= 20) { "Bildtraining pausiert: Akku unter 20 %." }
            val power = getSystemService(Context.POWER_SERVICE) as PowerManager
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && power.currentThermalStatus >= PowerManager.THERMAL_STATUS_SEVERE) {
                throw IllegalStateException("Bildtraining pausiert: Gerät ist zu heiß.")
            }
            check(filesDir.usableSpace >= 84L * 1024L * 1024L) {
                "Bildtraining pausiert: weniger als 64 MB Speicherreserve plus 20 MB Downloadplatz."
            }
            val engine = OnDeviceImageTrainingEngine(File(filesDir, "zypher-training/image-model"))
            // Report the durable checkpoint state even when this run learns zero images.
            // A zero-step run must not rewrite the model's real lifetime counter as zero.
            initialTrainingSteps = engine.totalTrainingSteps
            totalTrainingSteps = engine.totalTrainingSteps
            totalOptimizerUpdates = engine.totalOptimizerUpdates
            imageParameterCount = engine.captureParameterSnapshot().size
            val imageCheckpointFile = File(filesDir, "zypher-training/image-model/zypher-image-reconstruction-v001.bin")
            initialCheckpointFileSha256 = if (imageCheckpointFile.isFile) sha256(imageCheckpointFile) else ""
            val seen = prefs.getStringSet("seen_image_urls", emptySet()).orEmpty().toMutableSet()
            val learnedImageUrls = prefs.getStringSet("learned_image_urls", emptySet()).orEmpty().toMutableSet()
            val duplicateImageUrls = prefs.getStringSet("duplicate_image_urls", emptySet()).orEmpty().toMutableSet()
            val terminalImageUrls = prefs.getStringSet("terminal_image_urls", emptySet()).orEmpty().toMutableSet()
            val permanentlyExcludedLicenseUrls = prefs.getStringSet("permanently_excluded_image_license_urls", emptySet()).orEmpty().toMutableSet()
            val permanentlyUnavailableImageUrls = prefs.getStringSet("permanently_unavailable_image_urls", emptySet()).orEmpty().toMutableSet()
            val seenHashes = prefs.getStringSet("seen_image_sha256", emptySet()).orEmpty().toMutableSet()
            // Keep rights provenance separate from the content-hash dedupe ledger.
            // A hash is added to seen_image_sha256 only after a successful training update.
            val imageRightsEvidenceByHash = runCatching {
                JSONObject(prefs.getString("image_rights_evidence_by_sha256", "{}").orEmpty())
            }.getOrDefault(JSONObject())
            val initialBootstrapSearchHistoryCount = runCatching {
                val state = JSONObject(File(filesDir, "zypher-sources/public-web-bootstrap-images-state.json")
                    .readText(Charsets.UTF_8))
                state.optJSONArray("searchHistory")?.length() ?: 0
            }.getOrDefault(0)
            // Rights-API diagnostics are run-scoped. Old cached results must not make
            // a new run look as if it queried the registries when it did not.
            PublicWebMediaCatalog.resetImageRightsApiDiagnostics(filesDir)
            PublicWebMediaCatalog.prepareImageRightsApisForRun(filesDir)
            // Discover from the independent thematic public-web query profile.
            // Search indexes supply entry points; the crawler validates every content URL.
            fun imageCandidateKey(page: JSONObject): String {
                val info = page.optJSONArray("imageinfo")?.optJSONObject(0)
                return info?.optString("thumburl").orEmpty().ifBlank { info?.optString("url").orEmpty() }
                    .ifBlank { page.optString("sourcePage") }
            }
            // Legacy seen_image_urls mixed trained, duplicate-content and terminal skips.
            // Only the explicit state sets below may suppress a source before a new download.
            val attemptedUrls = (learnedImageUrls + duplicateImageUrls + terminalImageUrls +
                permanentlyExcludedLicenseUrls + permanentlyUnavailableImageUrls).toMutableSet()
            var pendingCandidatesDiscardedUnlicensed = 0
            val savedPendingCandidates = runCatching {
                val pending = JSONArray(prefs.getString("pending_image_candidates", "[]").orEmpty())
                (0 until pending.length()).mapNotNull { pending.optJSONObject(it) }.filter { candidate ->
                    val info = candidate.optJSONArray("imageinfo")?.optJSONObject(0) ?: JSONObject()
                    val meta = info.optJSONObject("extmetadata") ?: JSONObject()
                    fun value(key: String): String =
                        info.optString(key).takeIf { it.isNotBlank() }
                            ?: meta.optJSONObject(key)?.optString("value").orEmpty()
                    val eligible = PublicWebMediaCatalog.isPendingImageCandidateEligible(
                        value("license").ifBlank { value("LicenseShortName") },
                        value("licenseUrl").ifBlank { value("LicenseUrl") },
                        value("copyrighted").ifBlank { value("Copyrighted") },
                        value("UsageTerms")
                    )
                    if (!eligible) pendingCandidatesDiscardedUnlicensed++
                    eligible
                }.map { candidate ->
                    if (candidate.optString("discoveryOrigin").isBlank()) {
                        candidate.put("discoveryOrigin", "legacy_pending")
                    }
                    candidate.put("resumedFromPreviousRun", true)
                }
            }.getOrDefault(emptyList())
            // Resume interrupted candidates first, but always perform a fresh discovery pass
            // in the same run. A saved queue must never starve page fetching or rights APIs.
            var discovery = PublicWebMediaCatalog.discoverImages(filesDir, maxCandidates = imageDiscoveryTarget,
                excludedMediaUrls = attemptedUrls,
                shouldStop = { imageDiscoveryDeadlineReached() })
            var candidates = PublicWebMediaCatalog.mergeResumedAndDiscoveredImageCandidates(
                savedPendingCandidates, discovery.candidates, imageDiscoveryTarget
            )
            prefs.edit().putString("pending_image_candidates", JSONArray().apply {
                candidates.forEach { put(it) }
            }.toString()).apply()
            var totalCandidatesFound = candidates.size
            var freshPageCandidates = 0
            var rightsApiCandidates = 0
            var cachedCatalogCandidates = 0
            var pendingResumeCandidates = 0
            val sourcePageCandidateCounts = linkedMapOf<String, Int>()
            val candidateProvenanceSamples = JSONArray()
            fun recordCandidateProvenance(batch: List<JSONObject>) {
                batch.forEach { candidate ->
                    if (candidate.optBoolean("resumedFromPreviousRun", false)) pendingResumeCandidates++
                    when (candidate.optString("discoveryOrigin", "legacy_pending")) {
                        "fresh_page" -> freshPageCandidates++
                        "rights_api" -> rightsApiCandidates++
                        "cached_catalog" -> cachedCatalogCandidates++
                    }
                    val sourcePage = candidate.optString("sourcePage").substringBefore('#').trim()
                    if (sourcePage.isNotBlank()) {
                        sourcePageCandidateCounts[sourcePage] = (sourcePageCandidateCounts[sourcePage] ?: 0) + 1
                    }
                    if (candidateProvenanceSamples.length() < 12) {
                        val info = candidate.optJSONArray("imageinfo")?.optJSONObject(0) ?: JSONObject()
                        val mediaUrl = info.optString("url").ifBlank { info.optString("thumburl") }
                        val licenseMeta = info.optJSONObject("extmetadata") ?: JSONObject()
                        candidateProvenanceSamples.put(JSONObject()
                            .put("origin", candidate.optString("discoveryOrigin", "legacy_pending"))
                            .put("title", candidate.optString("title").take(100))
                            .put("sourcePage", sourcePage.take(240))
                            .put("mediaHost", runCatching { java.net.URI(mediaUrl).host }.getOrNull().orEmpty())
                            .put("license", info.optString("license").ifBlank { licenseMeta.optJSONObject("LicenseShortName")?.optString("value").orEmpty() })
                            .put("licenseUrl", info.optString("licenseUrl").ifBlank { licenseMeta.optJSONObject("LicenseUrl")?.optString("value").orEmpty() }))
                    }
                }
            }
            recordCandidateProvenance(candidates)
            var totalDiscoveryPages = discovery.pagesVisited
            var totalDiscoveryPagesAttempted = discovery.pagesAttempted
            var totalDiscoveryLinks = discovery.linksQueued
            var totalRightsApiResultsParsed = discovery.rightsApiResultsParsed
            var totalRightsApiPermissiveResults = discovery.rightsApiPermissiveResults
            var totalRightsApiCandidatesInCrawlResult = discovery.rightsApiCandidatesInCrawlResult
            var totalRightsApiExcludedAlreadyAttempted = discovery.rightsApiExcludedAlreadyAttempted
            var totalRightsApiExcludedRobots = discovery.rightsApiExcludedRobots
            var totalRightsApiEligibleBeforeLimit = discovery.rightsApiEligibleBeforeLimit
            var totalRightsApiReturnedToService = discovery.rightsApiReturnedToService
            var totalRightsApiDroppedByBatchLimit = discovery.rightsApiDroppedByBatchLimit
            var lastFrontierRemaining = discovery.remainingFrontier
            val allDiscoveryErrors = linkedSetOf<String>().apply { addAll(discovery.errors) }
            val allDiscoveryPolicySkips = linkedSetOf<String>().apply { addAll(discovery.policySkips) }
            val allDiscoveryMediaTypeSkips = linkedSetOf<String>().apply { addAll(discovery.mediaTypeSkips) }
            var anyRateLimited = discovery.rateLimited
            fun waitForDiscoveryRetry(delayMs: Long): Boolean {
                val retryDeadline = minOf(deadline, android.os.SystemClock.elapsedRealtime() + delayMs)
                while (!stopRequested() && android.os.SystemClock.elapsedRealtime() < retryDeadline) {
                    val remaining = (retryDeadline - android.os.SystemClock.elapsedRealtime()).coerceAtLeast(1L)
                    try {
                        Thread.sleep(minOf(1_000L, remaining))
                    } catch (_: InterruptedException) {
                        Thread.currentThread().interrupt()
                        return false
                    }
                }
                return !stopRequested() && android.os.SystemClock.elapsedRealtime() < deadline
            }
            while (PublicWebMediaCatalog.shouldContinueImageDiscovery(
                    stopRequested(),
                    deadlineReached(),
                    UnifiedAutonomousTrainingCoordinator.remainingMediaBytes(this, "image")
                ) && !PublicWebMediaCatalog.imageProcessingQuotaReached(
                    processed, skipped, failures, imageDiscoveryTarget
                )) {
                if (candidates.isEmpty()) {
                    if (discovery.bootstrapRequired) {
                        // Wait only when no eligible source page remains. A rate-limited
                        // page is already persisted in cooldown; immediately try the next
                        // eligible frontier entry instead of sleeping or ending the run.
                        if (!waitForDiscoveryRetry(5_000L)) break
                    }
                    discovery = PublicWebMediaCatalog.discoverImages(filesDir, maxCandidates = imageDiscoveryTarget,
                        excludedMediaUrls = attemptedUrls,
                        shouldStop = { imageDiscoveryDeadlineReached() })
                    allDiscoveryErrors.addAll(discovery.errors)
                    allDiscoveryPolicySkips.addAll(discovery.policySkips)
                    allDiscoveryMediaTypeSkips.addAll(discovery.mediaTypeSkips)
                    candidates = discovery.candidates
                    recordCandidateProvenance(candidates)
                    prefs.edit().putString("pending_image_candidates", JSONArray().apply {
                        candidates.forEach { put(it) }
                    }.toString()).apply()
                    totalCandidatesFound += candidates.size
                    totalDiscoveryPages += discovery.pagesVisited
                    totalDiscoveryPagesAttempted += discovery.pagesAttempted
                    totalDiscoveryLinks += discovery.linksQueued
                    totalRightsApiResultsParsed += discovery.rightsApiResultsParsed
                    totalRightsApiPermissiveResults += discovery.rightsApiPermissiveResults
                    totalRightsApiCandidatesInCrawlResult += discovery.rightsApiCandidatesInCrawlResult
                    totalRightsApiExcludedAlreadyAttempted += discovery.rightsApiExcludedAlreadyAttempted
                    totalRightsApiExcludedRobots += discovery.rightsApiExcludedRobots
                    totalRightsApiEligibleBeforeLimit += discovery.rightsApiEligibleBeforeLimit
                    totalRightsApiReturnedToService += discovery.rightsApiReturnedToService
                    totalRightsApiDroppedByBatchLimit += discovery.rightsApiDroppedByBatchLimit
                    lastFrontierRemaining = discovery.remainingFrontier
                    anyRateLimited = anyRateLimited || discovery.rateLimited
                    if (candidates.isEmpty() && discovery.bootstrapRequired) {
                        if (!waitForDiscoveryRetry(5_000L)) break
                        continue
                    }
                    // If only a page was throttled, its URL is now cooled down by the
                    // crawler and the next loop iteration processes another host.
                    // An empty exhausted frontier is not the end of the run: the next
                    // pass asks the persisted search cursor for another query batch.
                }
                val currentCandidates = candidates.toMutableList()
                prefs.edit()
                    .putInt("images_candidates_found", totalCandidatesFound)
                    .putInt("images_discovery_pages_visited", totalDiscoveryPages)
                    .putInt("images_discovery_links_queued", totalDiscoveryLinks)
                    .putInt("images_discovery_frontier_remaining", lastFrontierRemaining)
                    .putString("image_search_provider", "Public web · erweiterbare Suchanbieter")
                    .apply()
                // Discovery diagnostics belong in the dedicated report fields below.
                // Never mix provider/error records into the per-image outcomes array.
                fun publishProgress(index: Int) {
                    val elapsed = (android.os.SystemClock.elapsedRealtime() - started).coerceAtLeast(0L)
                    val percent = ((elapsed * 100L) / duration.coerceAtLeast(1L)).toInt().coerceIn(0, 99)
                    prefs.edit().putInt("progress", percent)
                        .putInt("images_processed", processed).putInt("images_skipped", skipped)
                        .putInt("images_failed", failures).apply()
                }
                var nextCandidateIndex = 0
                var index = 0
                while (index < currentCandidates.size &&
                    !PublicWebMediaCatalog.imageProcessingQuotaReached(
                        processed, skipped, failures, imageDiscoveryTarget
                    )) {
                val page = currentCandidates[index]
                index++
                if (stopRequested() || android.os.SystemClock.elapsedRealtime() >= deadline ||
                    UnifiedAutonomousTrainingCoordinator.remainingMediaBytes(this, "image") <= 0L) break
                nextCandidateIndex = index
                val info = page.optJSONArray("imageinfo")?.optJSONObject(0)
                if (info == null) {
                    attemptedUrls.add(imageCandidateKey(page))
                    skipped++
                    reports.put(JSONObject().put("outcome", "skipped")
                        .put("title", page.optString("title"))
                        .put("sourcePage", page.optString("sourcePage"))
                    .put("discoveryOrigin", page.optString("discoveryOrigin", "legacy_pending"))
                        .put("skipCategory", "missing_media_metadata")
                        .put("downloadStatus", "not_started")
                        .put("mimeType", "unbekannt")
                        .put("resolution", "unbekannt")
                        .put("reason", "Keine abrufbaren Bildinformationen in diesem Treffer"))
                    publishProgress(index)
                    continue
                }
                // Preserve provenance, but permanently exclude a specific media URL when
                // its declared terms explicitly conflict with Zypher's intended use. Unknown
                // or ambiguous metadata remains review-open and is not misrepresented as cleared.
                val meta = info.optJSONObject("extmetadata") ?: JSONObject()
                // Rights-first API candidates expose canonical asset-level fields.
                // Prefer those and fall back to the MediaWiki extmetadata wrapper.
                val license = info.optString("license").takeIf { it.isNotBlank() }
                    ?: meta.optJSONObject("LicenseShortName")?.optString("value").orEmpty()
                val licenseUrl = info.optString("licenseUrl").takeIf { it.isNotBlank() }
                    ?: meta.optJSONObject("LicenseUrl")?.optString("value").orEmpty()
                val creator = info.optString("creator").takeIf { it.isNotBlank() }
                    ?: meta.optJSONObject("Artist")?.optString("value").orEmpty()
                val cleanedLicense = license.stripHtml()
                val cleanedLicenseUrl = licenseUrl.stripHtml()
                val cleanedCreator = creator.stripHtml()
                val normalizedLicenseUrl = cleanedLicenseUrl.replaceFirst(Regex("^http://", RegexOption.IGNORE_CASE), "https://")
                val imageUrl = info.optString("thumburl").ifBlank { info.optString("url") }
                val copyrighted = meta.optJSONObject("Copyrighted")?.optString("value").orEmpty().stripHtml()
                val usageTerms = meta.optJSONObject("UsageTerms")?.optString("value").orEmpty().stripHtml()
                val licenseDecision = PublicWebMediaCatalog.imageLicenseDecision(
                    cleanedLicense, normalizedLicenseUrl, copyrighted, usageTerms
                )
                // This evidence belongs to the exact candidate asset, not its host or repository.
                // It is recorded only after the existing fail-closed gate approves the candidate.
                val currentRightsEvidence = JSONObject()
                    .put("scope", "asset_level")
                    .put("sourcePage", page.optString("sourcePage"))
                    .put("mediaUrl", imageUrl)
                    .put("discoveryOrigin", page.optString("discoveryOrigin", "legacy_pending"))
                    .put("license", cleanedLicense)
                    .put("licenseUrl", normalizedLicenseUrl)
                    .put("licenseDecision", licenseDecision)
                    .put("creator", cleanedCreator)
                    .put("copyrighted", copyrighted)
                    .put("usageTerms", usageTerms)
                if (page.optString("discoveryOrigin") == "rights_api") {
                    when {
                        PublicWebMediaCatalog.isImageLicenseApprovedForTraining(licenseDecision) ->
                            rightsApiCandidatesApprovedAtTrainingGate++
                        licenseDecision == "explicitly_restricted" ->
                            rightsApiCandidatesRestrictedAtTrainingGate++
                        else -> rightsApiCandidatesReviewOpenAtTrainingGate++
                    }
                }
                // Repository-level GitHub licensing is recorded as provenance only.
                // It never substitutes for an asset-specific license grant.
                val repositoryLicenseEvidence = if (licenseDecision == "review_open") {
                    PublicWebMediaCatalog.fetchGitHubRepositoryLicenseEvidence(
                        page.optString("sourcePage").ifBlank { imageUrl },
                        shouldStop = { stopRequested() || deadlineReached() }
                    )
                } else null
                attemptedUrls.add(imageUrl)
                if (licenseDecision == "explicitly_restricted") {
                    permanentlyExcludedLicenseUrls.add(imageUrl)
                    prefs.edit().putStringSet("permanently_excluded_image_license_urls", permanentlyExcludedLicenseUrls).apply()
                    skipped++
                    licenseRestrictedSources++
                    reports.put(JSONObject()
                        .put("outcome", "skipped")
                        .put("title", page.optString("title"))
                        .put("sourcePage", page.optString("sourcePage"))
                    .put("discoveryOrigin", page.optString("discoveryOrigin", "legacy_pending"))
                        .put("mediaUrl", imageUrl)
                        .put("license", cleanedLicense)
                        .put("licenseUrl", normalizedLicenseUrl)
                        .put("usageTerms", usageTerms)
                        .put("copyrighted", copyrighted)
                        .put("licenseReviewStatus", "explicitly_restricted")
                        .put("skipCategory", "license_restricted_permanent")
                        .put("downloadStatus", "not_started")
                        .put("reason", "Explizite Lizenz-/Nutzungsbedingungen schließen Zyphers vorgesehene Nutzung aus; Medien-URL dauerhaft ausgeschlossen"))
                    publishProgress(index)
                    continue
                }
                if (!PublicWebMediaCatalog.isImageLicenseApprovedForTraining(licenseDecision)) {
                    // Unknown, ambiguous and ShareAlike metadata is not training clearance.
                    // Keep the candidate visible for later review, but do not download or train it.
                    skipped++
                    licenseReviewOpen++
                    reports.put(JSONObject()
                        .put("outcome", "skipped")
                        .put("title", page.optString("title"))
                        .put("sourcePage", page.optString("sourcePage"))
                    .put("discoveryOrigin", page.optString("discoveryOrigin", "legacy_pending"))
                        .put("mediaUrl", imageUrl)
                        .put("license", license)
                        .put("licenseUrl", normalizedLicenseUrl)
                        .put("usageTerms", usageTerms)
                        .put("copyrighted", copyrighted)
                        .put("licenseReviewStatus", "open")
                        .put("licenseDecision", licenseDecision)
                        .put("repositoryLicenseEvidence", repositoryLicenseEvidence?.toJson() ?: JSONObject.NULL)
                        .put("skipCategory", "license_review_open")
                        .put("downloadStatus", "not_started")
                        .put("reason", "Lizenz/Nutzungsrechte nicht eindeutig für das Training freigegeben; Quelle bleibt zur Prüfung offen"))
                    publishProgress(index)
                    continue
                }
                // A previously seen URL may have been held only because its earlier
                // page metadata lacked rights. Rights-API candidates have already passed
                // the explicit license gate above; let SHA-256 dedupe below protect
                // genuinely trained content without blocking this improved evidence.
                val alreadyHandled = PublicWebMediaCatalog.isImageUrlAlreadyHandled(
                    imageUrl, learnedImageUrls, duplicateImageUrls, terminalImageUrls
                )
                if (!imageUrl.startsWith("https://") || alreadyHandled) {
                    skipped++
                    reports.put(JSONObject().put("title", page.optString("title"))
                        .put("license", cleanedLicense)
                        .put("licenseShortName", cleanedLicense)
                        .put("licenseUrl", normalizedLicenseUrl)
                        .put("licenseDecision", licenseDecision)
                        .put("licenseReviewStatus", licenseDecision)
                        .put("rightsEvidenceScope", "asset_level")
                        .put("usageTerms", usageTerms)
                        .put("copyrighted", copyrighted)
                        .put("creator", cleanedCreator)
                        .put("outcome", "skipped")
                        .put("sourcePage", page.optString("sourcePage"))
                    .put("discoveryOrigin", page.optString("discoveryOrigin", "legacy_pending"))
                        .put("mediaUrl", imageUrl)
                        .put("mimeType", info.optString("mime", ""))
                        .put("width", info.optInt("thumbwidth", info.optInt("width", 0)))
                        .put("height", info.optInt("thumbheight", info.optInt("height", 0)))
                        .put("resolution", "${info.optInt("thumbwidth", info.optInt("width", 0))}x${info.optInt("thumbheight", info.optInt("height", 0))}")
                        .put("skipCategory", when {
                            !imageUrl.startsWith("https://") -> "invalid_or_non_public_url"
                            imageUrl in learnedImageUrls || imageUrl in duplicateImageUrls -> "duplicate_url"
                            else -> "previous_terminal_skip"
                        })
                        .put("downloadStatus", "not_started")
                        .put("reason", when {
                            !imageUrl.startsWith("https://") -> "Ungültige oder nicht öffentliche Medien-URL"
                            imageUrl in learnedImageUrls -> "Bild-URL wurde bereits erfolgreich gelernt"
                            imageUrl in duplicateImageUrls -> "Bildinhalt wurde bereits anhand SHA-256 erkannt"
                            else -> "Bildquelle wurde zuvor technisch endgültig abgelehnt"
                        }))
                    publishProgress(index)
                    continue
                }
                if (PublicWebMediaCatalog.isDecorativeImageUrl(imageUrl)) {
                    skipped++
                    reports.put(JSONObject().put("outcome", "skipped")
                        .put("title", page.optString("title"))
                        .put("sourcePage", page.optString("sourcePage"))
                    .put("discoveryOrigin", page.optString("discoveryOrigin", "legacy_pending"))
                        .put("mediaUrl", imageUrl)
                        .put("mimeType", info.optString("mime", ""))
                        .put("width", info.optInt("thumbwidth", info.optInt("width", 0)))
                        .put("height", info.optInt("thumbheight", info.optInt("height", 0)))
                        .put("resolution", "${info.optInt("thumbwidth", info.optInt("width", 0))}x${info.optInt("thumbheight", info.optInt("height", 0))}")
                        .put("skipCategory", "decorative_asset")
                        .put("downloadStatus", "not_started")
                        .put("reason", "Dekoratives Status-Badge oder Projekt-Icon, kein Trainingsbild"))
                    publishProgress(index)
                    continue
                }
                val temp = File(tempDir, "image-$index.tmp")
                var imageWidth = 0
                var imageHeight = 0
                var imageMime = info.optString("mime").orEmpty()
                var imageHttpMime = ""
                var imageBytes = 0L
                var imageHttpStatus = 0
                var imageExpectedBytes = info.optLong("size", 0L)
                var imageDownloadStatus = "not_started"
                var imageFinalUrl = imageUrl
                var fallbackBitmap: Bitmap? = null
                try {
                    val imagePhase = "Bild ${processed + skipped + failures + 1} wird vorbereitet"
                    prefs.edit().putString("phase", imagePhase).putString("message", imagePhase)
                        .putString("current_image_title", page.optString("title"))
                        .putInt("current_image_index", processed + skipped + failures + 1)
                        .putInt("current_image_total", totalCandidatesFound)
                        .putLong("current_image_training_steps", 0L)
                        .putInt("current_image_changed_parameters", 0)
                        .putString("current_image_download_status", "downloading")
                        .putInt("current_image_download_percent", 0)
                        .putLong("current_image_downloaded_bytes", 0L)
                        .putLong("current_image_expected_bytes", imageExpectedBytes).apply()
                    UnifiedAutonomousTrainingCoordinator.updatePhase(this, "Bildlernen: $imagePhase")
                    publishNotification(imagePhase, force = true)
                    val perFileLimit = ImageDownloadPolicy.perFileLimitBytes(duration)
                    var lastProgressPercent = -2
                    var lastProgressAt = 0L
                    val localImagePath = info.optString("localFilePath").takeIf { it.isNotBlank() }
                    val download = if (localImagePath != null) {
                        File(localImagePath).copyTo(temp, overwrite = true)
                        ImageDownloadResult(200, info.optString("mime"), temp.length(), temp.length(), imageUrl)
                    } else downloadImage(
                        imageUrl, temp, runId, perFileLimit,
                        expectedMime = info.optString("mime").orEmpty(),
                        shouldStop = { stopRequested() || deadlineReached() },
                        onResponse = { status, mime, expected, finalUrl ->
                            imageHttpStatus = status
                            imageDownloadStatus = when {
                                status !in 200..299 -> "http_error"
                                mime.startsWith("video/", ignoreCase = true) -> "unsupported_media_type"
                                mime.isNotBlank() && mime !in setOf("application/octet-stream", "binary/octet-stream", "application/zip", "application/x-zip-compressed", "application/x-tar", "application/gzip", "application/x-gzip") &&
                                    !mime.startsWith("image/", ignoreCase = true) -> "unsupported_mime"
                                else -> "downloading"
                            }
                            imageMime = mime
                            imageHttpMime = mime
                            imageExpectedBytes = expected
                            imageFinalUrl = finalUrl
                        },
                        onProgress = { downloaded, expected ->
                            imageBytes = downloaded
                            imageExpectedBytes = expected
                            val percent = if (expected > 0L) ((downloaded * 100L) / expected).toInt().coerceIn(0, 100) else -1
                            val now = android.os.SystemClock.elapsedRealtime()
                            if (percent != lastProgressPercent || now - lastProgressAt >= 500L) {
                                lastProgressPercent = percent
                                lastProgressAt = now
                                val detail = if (percent >= 0) "Bilddownload: $percent %" else "Bilddownload: ${downloaded / (1024L * 1024L)} MiB"
                                publishNotification(detail)
                                prefs.edit().putString("current_image_download_status", "downloading")
                                    .putInt("current_image_download_percent", percent)
                                    .putLong("current_image_downloaded_bytes", downloaded)
                                    .putLong("current_image_expected_bytes", expected)
                                    .putString("phase", detail).putString("message", detail).apply()
                            }
                        }
                    )
                    imageBytes = if (localImagePath != null) 0L else download.downloadedBytes
                    imageMime = download.contentType
                    imageHttpMime = download.contentType
                    imageDownloadStatus = "downloaded"
                    // Extracted archive entries already live as local image files. Their provenance URL
                    // intentionally retains the parent .zip URL, so URL-only detection here
                    // would recursively feed each JPEG/PNG back into the archive extractor.
                    val archiveDetected = ImageDownloadPolicy.shouldExtractArchive(
                        localImagePath, imageFinalUrl, imageHttpMime, "",
                        hasArchiveSignature(temp)
                    )
                    if (archiveDetected) {
                        val extracted = ArchiveImageExtractor.extract(
                            temp, tempDir, perFileLimit,
                            shouldStop = { stopRequested() || deadlineReached() }
                        )
                        archiveFilesDownloaded++
                        archiveImagesExtracted += extracted.images.size
                        archiveEntriesInspected += extracted.entriesInspected
                        archiveEntriesSkipped += extracted.entriesSkipped
                        archiveExpandedBytes += extracted.expandedBytes
                        extracted.reasonCounts.forEach { (reason, count) ->
                            archiveSkipReasons[reason] = (archiveSkipReasons[reason] ?: 0) + count
                        }
                        val archiveCandidates = extracted.images.map { entry ->
                            val suffix = java.net.URLEncoder.encode(entry.entryPath, "UTF-8")
                            val entryUrl = "$imageUrl#archive-entry=$suffix"
                            val entryMime = when (entry.entryPath.substringAfterLast('.', "").lowercase(Locale.ROOT)) {
                                "jpg", "jpeg" -> "image/jpeg"
                                "png" -> "image/png"
                                "webp" -> "image/webp"
                                "gif" -> "image/gif"
                                "bmp" -> "image/bmp"
                                "avif" -> "image/avif"
                                "heic", "heif" -> "image/heic"
                                else -> "application/octet-stream"
                            }
                            val entryInfo = JSONObject()
                                .put("url", entryUrl)
                                .put("mime", entryMime)
                                .put("size", entry.bytes)
                                .put("localFilePath", entry.file.absolutePath)
                                .put("extmetadata", meta)
                            JSONObject()
                                .put("title", page.optString("title") + " · " + entry.entryPath)
                                .put("sourcePage", page.optString("sourcePage"))
                    .put("discoveryOrigin", page.optString("discoveryOrigin", "legacy_pending"))
                                .put("archiveSourceUrl", imageUrl)
                                .put("archiveEntryPath", entry.entryPath)
                                .put("imageinfo", JSONArray().put(entryInfo))
                        }
                        currentCandidates.addAll(index, archiveCandidates)
                        totalCandidatesFound += archiveCandidates.size
                        reports.put(JSONObject()
                            .put("outcome", "archive_expanded")
                            .put("title", page.optString("title"))
                            .put("sourcePage", page.optString("sourcePage"))
                    .put("discoveryOrigin", page.optString("discoveryOrigin", "legacy_pending"))
                            .put("mediaUrl", imageUrl)
                            .put("archiveFormat", extracted.format)
                            .put("entriesInspected", extracted.entriesInspected)
                            .put("imagesExtracted", extracted.images.size)
                            .put("entriesSkipped", extracted.entriesSkipped)
                            .put("expandedBytes", extracted.expandedBytes)
                            .put("licenseDecision", licenseDecision)
                            .put("skipReasons", JSONObject(extracted.reasonCounts)))
                        if (archiveCandidates.isEmpty()) skipped++
                        publishProgress(index - 1)
                        continue
                    }
                    prefs.edit().putString("current_image_download_status", "analyzing")
                        .putInt("current_image_download_percent", 100)
                        .putString("phase", "Bild wird analysiert und dekodiert")
                        .putString("message", "Bild wird analysiert und dekodiert").apply()
                    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    BitmapFactory.decodeFile(temp.absolutePath, bounds)
                    imageWidth = bounds.outWidth.coerceAtLeast(0)
                    imageHeight = bounds.outHeight.coerceAtLeast(0)
                    val decoderMime = bounds.outMimeType.orEmpty()
                    if (imageWidth <= 0 || imageHeight <= 0) {
                        fallbackBitmap = decodeImageWithPlatformFallback(temp)
                        if (fallbackBitmap == null) {
                            throw SkippedImageException(
                                "Bildheader nicht dekodierbar; HTTP-MIME: ${imageHttpMime.ifBlank { "unbekannt" }}, " +
                                    "Quell-MIME: ${imageMime.ifBlank { "unbekannt" }}, Decoder-MIME: ${decoderMime.ifBlank { "unbekannt" }}, Bytes: $imageBytes."
                            )
                        }
                        imageWidth = fallbackBitmap.width
                        imageHeight = fallbackBitmap.height
                    }
                    if (decoderMime.isNotBlank()) imageMime = decoderMime
                    if (!PublicWebMediaCatalog.isTrainingImageResolution(imageWidth, imageHeight)) {
                        seen.add(imageUrl)
                        terminalImageUrls.add(imageUrl)
                        prefs.edit().putStringSet("seen_image_urls", seen)
                            .putStringSet("terminal_image_urls", terminalImageUrls).apply()
                        throw SkippedImageException(
                            "Bildauflösung zu gering (${imageWidth}x${imageHeight}); mindestens 256x256 Pixel erforderlich."
                        )
                    }
                    val mediaSha256 = sha256(temp)
                    if (mediaSha256 in seenHashes) {
                        // Hash history means this exact byte content was trained before.
                        // Preserve that fact separately from the rights evidence of this
                        // newly discovered, independently approved source.
                        val priorHashHistory = imageRightsEvidenceByHash.optJSONObject(mediaSha256)
                        // Recover legacy hashes only from a newly checked, exact asset-level
                        // license grant. Keep this separate from learnedUnder: the evidence
                        // proves current rights for these exact bytes, not what was recorded
                        // at the time of the historical training update.
                        val rightsHistory = PublicWebMediaCatalog.recordApprovedDuplicateRightsEvidence(
                            priorHashHistory, currentRightsEvidence
                        )
                        val priorTrainingRightsEvidence = rightsHistory.history.optJSONObject("learnedUnder")
                        val recoveredRightsEvidence = rightsHistory.history.optJSONObject("recoveredRightsEvidence")
                        imageRightsEvidenceByHash.put(mediaSha256, rightsHistory.history)
                        seen.add(imageUrl)
                        duplicateImageUrls.add(imageUrl)
                        prefs.edit().putStringSet("seen_image_urls", seen)
                            .putStringSet("duplicate_image_urls", duplicateImageUrls)
                            .putString("image_rights_evidence_by_sha256", imageRightsEvidenceByHash.toString())
                            .apply()
                        skipped++
                        reports.put(JSONObject().put("outcome", "skipped")
                            .put("title", page.optString("title"))
                            .put("sourcePage", page.optString("sourcePage"))
                    .put("discoveryOrigin", page.optString("discoveryOrigin", "legacy_pending"))
                            .put("mediaUrl", imageUrl)
                            .put("license", cleanedLicense)
                            .put("licenseShortName", cleanedLicense)
                            .put("licenseUrl", normalizedLicenseUrl)
                            .put("licenseDecision", licenseDecision)
                            .put("licenseReviewStatus", licenseDecision)
                            .put("rightsEvidenceScope", "asset_level")
                            .put("creator", cleanedCreator)
                            .put("copyrighted", copyrighted)
                            .put("usageTerms", usageTerms)
                             .put("duplicateContentStatus", rightsHistory.status)
                            .put("previousTrainingRightsEvidence", priorTrainingRightsEvidence ?: JSONObject.NULL)
                            .put("recoveredRightsEvidence", recoveredRightsEvidence ?: JSONObject.NULL)
                            .put("rightsHistoryRecoveredThisRun", rightsHistory.recoveredThisRun)
                            .put("currentDuplicateRightsEvidence", currentRightsEvidence)
                            .put("sha256", mediaSha256)
                            .put("downloadedBytes", imageBytes)
                            .put("archiveEntryBytes", if (page.optString("archiveEntryPath").isNotBlank()) info.optLong("size", 0L) else 0L)
                            .put("mimeType", imageMime)
                            .put("httpMimeType", imageHttpMime)
                            .put("width", imageWidth)
                            .put("height", imageHeight)
                            .put("resolution", "${imageWidth}x${imageHeight}")
                            .put("skipCategory", "duplicate_content")
                            .put("downloadStatus", "downloaded_and_decoded")
                            .put("reason", "Bildinhalt anhand SHA-256 bereits bekannt"))
                        publishProgress(index)
                        continue
                    }
                    val bitmap = fallbackBitmap ?: decodeImageWithPlatformFallback(temp)
                        ?: throw SkippedImageException("Bildformat wird von BitmapFactory und Android ImageDecoder nicht unterstützt oder ist beschädigt (HTTP-MIME: ${imageHttpMime.ifBlank { "unbekannt" }}, Decoder-MIME: $imageMime).")
                    prefs.edit().putString("current_image_download_status", "training")
                        .putString("phase", "Bild wird trainiert · 4 Epochen")
                        .putString("message", "Bild wird trainiert · 4 Epochen").apply()
                    publishNotification("Bild wird trainiert", force = true)
                    try {
                        // This is an additive metadata probe for every accepted image source.
                        // A missing pair never prevents ordinary image training or the next search.
                        val pair = TextToImagePairMetadata.fetchForImage(
                            page.optString("sourcePage"), imageUrl,
                            shouldStop = { stopRequested() }
                        )
                        val imageParameterSnapshot = engine.captureParameterSnapshot()
                        val trainingReport = engine.train(
                            bitmap,
                            epochs = 4,
                            onProgress = { steps, updates, changed, parameterCount ->
                                prefs.edit()
                                    .putLong("live_training_steps", steps)
                                    .putLong("live_optimizer_updates", updates)
                                    .putInt("live_parameter_count", parameterCount)
                                    .putInt("live_changed_parameters", changed)
                                    .putLong("current_image_training_steps", steps)
                                    .putInt("current_image_changed_parameters", changed)
                                    .putString("current_image_download_status", "training")
                                    .putString("phase", "Bildtraining · Schritt $steps · $changed / $parameterCount Parameter geändert")
                                    .putString("message", "Bildtraining · Schritt $steps · $changed / 4160 Parameter geändert")
                                    .apply()
                                publishNotification("Bildtraining · Schritt $steps")
                            },
                            shouldStop = { stopRequested() },
                            pairedPrompt = pair?.prompt
                        ).toJson()
                        trainingReport.put("paired_text_image", pair != null)
                        if (pair != null) trainingReport.put("paired_prompt_sha256", pair.promptSha256)
                        totalTrainingSteps = maxOf(totalTrainingSteps, trainingReport.optLong("training_steps", 0L))
                        totalOptimizerUpdates = maxOf(totalOptimizerUpdates, trainingReport.optLong("optimizer_updates", 0L))
                        imageParameterCount = trainingReport.optInt("parameter_count", imageParameterCount)
                        // The engine report currently double-counts its final epoch delta.
                        // Derive the exact distinct parameters changed for this image from
                        // the before/after snapshots; the live onProgress callback stays untouched.
                        val imageChangedParameters = engine.changedParametersSince(imageParameterSnapshot)
                        maxChangedParameters = maxOf(maxChangedParameters, imageChangedParameters)
                        prefs.edit()
                            .putLong("live_training_steps", totalTrainingSteps)
                            .putLong("live_optimizer_updates", totalOptimizerUpdates)
                            .putInt("live_parameter_count", imageParameterCount)
                            .putInt("live_changed_parameters", imageChangedParameters)
                            .putLong("current_image_training_steps", trainingReport.optLong("training_steps", 0L))
                            .putInt("current_image_changed_parameters", imageChangedParameters)
                            .putString("current_image_download_status", "trained")
                            .putString("phase", "Bild gelernt · ${trainingReport.optLong("training_steps", 0L)} Schritte · $imageChangedParameters Parameter geändert")
                            .putString("message", "Bild gelernt · ${trainingReport.optLong("training_steps", 0L)} Schritte · $imageChangedParameters Parameter geändert")
                            .apply()
                        totalLossBefore += trainingReport.optDouble("loss_before", 0.0)
                        totalLossAfter += trainingReport.optDouble("loss_after", 0.0)
                        allCheckpointReloadsVerified = allCheckpointReloadsVerified &&
                            trainingReport.optBoolean("checkpoint_reload_verified", false)
                        latestModelHash = trainingReport.optString("checkpoint_sha256", latestModelHash)
                        val source = JSONObject()
                            .put("httpStatus", imageHttpStatus)
                            .put("downloadExpectedBytes", imageExpectedBytes)
                            .put("downloadStatus", imageDownloadStatus)
                            .put("finalMediaUrl", imageFinalUrl)
                            .put("pageId", page.optLong("pageid"))
                            .put("title", page.optString("title"))
                            .put("sourcePage", page.optString("sourcePage"))
                    .put("discoveryOrigin", page.optString("discoveryOrigin", "legacy_pending"))
                            .put("mediaUrl", imageUrl)
                            .put("archiveSourceUrl", page.optString("archiveSourceUrl"))
                            .put("archiveEntryPath", page.optString("archiveEntryPath"))
                            .put("license", license)
                            .put("licenseUrl", normalizedLicenseUrl)
                            .put("usageTerms", meta.optJSONObject("UsageTerms")?.optString("value").orEmpty().stripHtml())
                            .put("creator", creator)
                            .put("credit", meta.optJSONObject("Credit")?.optString("value").orEmpty().stripHtml())
                            .put("attributionRequired", meta.optJSONObject("AttributionRequired")?.optString("value").orEmpty())
                            .put("licenseReviewStatus", if (licenseDecision == "permissive_metadata") "permissive_metadata" else "open")
                            .put("licenseDecision", licenseDecision)
                            .put("sha256", mediaSha256)
                            .put("downloadedBytes", imageBytes)
                            .put("mimeType", imageMime)
                            .put("httpMimeType", imageHttpMime)
                            .put("width", imageWidth)
                            .put("height", imageHeight)
                            .put("resolution", "${imageWidth}x${imageHeight}")
                            .put("featureSha256", trainingReport.optString("input_sha256"))
                            .put("pairedTextImage", trainingReport.optBoolean("paired_text_image", false))
                            .put("pairedPromptSha256", trainingReport.optString("paired_prompt_sha256"))
                            .put("training", trainingReport)
                            .put("outcome", "processed")
                        reports.put(source)
                        appendProvenance(source)
                        seen.add(imageUrl)
                        learnedImageUrls.add(imageUrl)
                        seenHashes.add(mediaSha256)
                        imageRightsEvidenceByHash.put(mediaSha256, JSONObject()
                            .put("learnedUnder", currentRightsEvidence)
                            .put("duplicateSources", JSONArray()))
                        prefs.edit().putStringSet("learned_image_urls", learnedImageUrls)
                            .putStringSet("seen_image_urls", seen)
                            .putStringSet("seen_image_sha256", seenHashes)
                            .putString("image_rights_evidence_by_sha256", imageRightsEvidenceByHash.toString())
                            .apply()
                        processed++
                        if (page.optString("discoveryOrigin") == "rights_api") rightsApiCandidatesProcessed++
                        if (page.optString("archiveEntryPath").isNotBlank()) archiveImagesTrained++
                        trainingEligibleSources++
                        if (licenseDecision != "permissive_metadata") licenseReviewOpen++
                        prefs.edit().putInt("images_processed", processed).apply()
                    } finally {
                        bitmap.recycle()
                    }
                } catch (error: Throwable) {
                    if (imageHttpStatus in setOf(401, 403, 404, 410)) {
                        permanentlyUnavailableImageUrls.add(imageUrl)
                        attemptedUrls.add(imageUrl)
                        prefs.edit().putStringSet("permanently_unavailable_image_urls", permanentlyUnavailableImageUrls).apply()
                    }
                    if (error is SkippedImageException) {
                        val terminalSkip = classifyImageSkip(error) in setOf(
                            "low_resolution", "unsupported_format", "unsupported_mime",
                            "decode_failed", "access_denied_or_unavailable", "decorative_image"
                        )
                        if (terminalSkip) {
                            seen.add(imageUrl)
                            terminalImageUrls.add(imageUrl)
                            prefs.edit().putStringSet("seen_image_urls", seen)
                                .putStringSet("terminal_image_urls", terminalImageUrls).apply()
                        }
                    }
                    if (error is SkippedImageException || (error is IllegalStateException && error.message.orEmpty().contains("robots.txt", ignoreCase = true))) {
                        skipped++
                        reports.put(JSONObject().put("outcome", "skipped")
                            .put("title", page.optString("title"))
                            .put("sourcePage", page.optString("sourcePage"))
                    .put("discoveryOrigin", page.optString("discoveryOrigin", "legacy_pending"))
                            .put("mediaUrl", imageUrl)
                            .put("downloadedBytes", imageBytes)
                            .put("downloadExpectedBytes", imageExpectedBytes)
                            .put("httpStatus", imageHttpStatus)
                            .put("downloadStatus", when { imageBytes > 0L -> "downloaded_but_not_usable"; error.message.orEmpty().contains("Badge-Weiterleitung", ignoreCase = true) -> "blocked_before_body"; else -> imageDownloadStatus })
                            .put("finalMediaUrl", imageFinalUrl)
                            .put("decodedMediaUrl", PublicWebMediaCatalog.decodedCamoTargetUrl(imageFinalUrl).orEmpty())
                            .put("mimeType", imageMime)
                            .put("httpMimeType", imageHttpMime)
                            .put("width", imageWidth)
                            .put("height", imageHeight)
                            .put("resolution", if (imageWidth > 0 && imageHeight > 0) "${imageWidth}x${imageHeight}" else "unbekannt")
                            .put("skipCategory", classifyImageSkip(error))
                            .put("reason", error.message ?: "Bildformat oder Quelle nicht verwendbar"))
                    } else if (error is InterruptedException && (stopRequested() || deadlineReached())) {
                        retryCurrentCandidateAtDeadline = deadlineReached() && !stopRequested()
                        reports.put(JSONObject().put("outcome", "not_attempted")
                            .put("title", page.optString("title"))
                            .put("sourcePage", page.optString("sourcePage"))
                    .put("discoveryOrigin", page.optString("discoveryOrigin", "legacy_pending"))
                            .put("mediaUrl", imageUrl)
                            .put("downloadedBytes", imageBytes)
                            .put("downloadStatus", if (imageBytes > 0L) "aborted_partial" else "not_started")
                            .put("reason", if (stopRequested()) "Manueller Abbruch" else "Fünf-Minuten-Limit erreicht; Quelle wird beim nächsten Lauf erneut versucht"))
                    } else if (deadlineReached() && !stopRequested()) {
                        retryCurrentCandidateAtDeadline = true
                        reports.put(JSONObject().put("outcome", "not_attempted")
                            .put("title", page.optString("title"))
                            .put("sourcePage", page.optString("sourcePage"))
                    .put("discoveryOrigin", page.optString("discoveryOrigin", "legacy_pending"))
                            .put("mediaUrl", imageUrl)
                            .put("downloadedBytes", imageBytes)
                            .put("downloadStatus", if (imageBytes > 0L) "aborted_partial" else imageDownloadStatus)
                            .put("reason", "Fünf-Minuten-Limit erreicht; Quelle wird beim nächsten Lauf erneut versucht"))
                    } else {
                        failures++
                        reports.put(JSONObject().put("outcome", "failed")
                            .put("title", page.optString("title"))
                            .put("sourcePage", page.optString("sourcePage"))
                    .put("discoveryOrigin", page.optString("discoveryOrigin", "legacy_pending"))
                            .put("mediaUrl", page.optJSONArray("imageinfo")?.optJSONObject(0)?.let {
                                it.optString("thumburl").ifBlank { it.optString("url") }
                            }.orEmpty())
                            .put("finalMediaUrl", imageFinalUrl)
                            .put("downloadedBytes", imageBytes)
                            .put("downloadExpectedBytes", imageExpectedBytes)
                            .put("httpStatus", imageHttpStatus)
                            .put("downloadStatus", imageDownloadStatus)
                            .put("mimeType", imageMime)
                            .put("httpMimeType", imageHttpMime)
                            .put("width", imageWidth)
                            .put("height", imageHeight)
                            .put("resolution", if (imageWidth > 0 && imageHeight > 0) "${imageWidth}x${imageHeight}" else "unbekannt")
                            .put("errorType", classifyImageFailure(error))
                            .put("decodedMediaUrl", PublicWebMediaCatalog.decodedCamoTargetUrl(imageFinalUrl).orEmpty())
                            .put("errorClass", error.javaClass.name)
                            .put("causeChain", imageErrorCauseChain(error))
                            .put("error", error.message ?: error.javaClass.simpleName))
                    }
                    if (UnifiedAutonomousTrainingCoordinator.remainingMediaBytes(this, "image") <= 0L) break
                } finally {
                    totalDownloadedBytes += imageBytes.coerceAtLeast(0L)
                    fallbackBitmap?.let { if (!it.isRecycled) it.recycle() }
                    val bytesBeforeDelete = temp.length()
                    if (temp.delete()) {
                        prefs.edit()
                            .putInt("run_temp_files_deleted", prefs.getInt("run_temp_files_deleted", 0) + 1)
                            .putLong("run_temp_bytes_freed", prefs.getLong("run_temp_bytes_freed", 0L) + bytesBeforeDelete)
                            .apply()
                    }
                    publishNotification("Bildquelle verarbeitet · nächste Quelle wird gesucht")
                    prefs.edit().putString("current_image_download_status", "cleanup_complete")
                        .putInt("current_image_download_percent", 100)
                        .putInt("images_processed", processed).putInt("images_skipped", skipped).putInt("images_failed", failures)
                        .apply()
                }
                publishProgress(index)
            }
            // Preserve every discovered candidate in the run report, including sources
            // that were not attempted because the deadline, cancellation or storage guard fired.
            val pendingForNextRun = mutableListOf<JSONObject>()
            if (retryCurrentCandidateAtDeadline && nextCandidateIndex > 0) {
                pendingForNextRun += currentCandidates[nextCandidateIndex - 1]
            }
            pendingForNextRun += currentCandidates.drop(nextCandidateIndex)
            for (pendingIndex in nextCandidateIndex until currentCandidates.size) {
                val page = currentCandidates[pendingIndex]
                reports.put(JSONObject().put("outcome", "not_attempted")
                    .put("title", page.optString("title"))
                    .put("sourcePage", page.optString("sourcePage"))
                    .put("discoveryOrigin", page.optString("discoveryOrigin", "legacy_pending"))
                    .put("reason", when {
                        stopRequested() -> "Lauf manuell gestoppt"
                        PublicWebMediaCatalog.imageProcessingQuotaReached(
                            processed, skipped, failures, imageDiscoveryTarget
                        ) -> "Dateilimit erreicht; übrige Quellen bleiben für den nächsten Lauf vorgemerkt"
                        android.os.SystemClock.elapsedRealtime() >= deadline -> "Laufzeitlimit erreicht"
                        else -> "Sicherheits- oder Speichergrenze erreicht"
                    }))
            }
                prefs.edit().putString("pending_image_candidates", JSONArray().apply {
                    pendingForNextRun.forEach { put(it) }
                }.toString()).apply()
                candidates = emptyList()
                // The worker must keep discovering until the configured run deadline.
                // An empty batch is a retry condition, not a successful completion.
                if (currentCandidates.isEmpty() && discovery.pagesVisited == 0 &&
                    discovery.linksQueued == 0 && !discovery.bootstrapRequired) {
                    if (!waitForDiscoveryRetry(1_000L)) break
                }
                continue
            }
            prefs.edit().putStringSet("seen_image_urls", seen).putStringSet("seen_image_sha256", seenHashes)
                .putInt("images_processed", processed).putInt("images_skipped", skipped).putInt("images_failed", failures)
                .apply()
            val elapsedMs = android.os.SystemClock.elapsedRealtime() - started
            val completionReason = when {
                stopRequested() -> "manual_stop"
                PublicWebMediaCatalog.imageProcessingQuotaReached(
                    processed, skipped, failures, imageDiscoveryTarget
                ) -> "processing_limit_reached"
                elapsedMs >= duration -> "time_limit_reached"
                UnifiedAutonomousTrainingCoordinator.remainingMediaBytes(this, "image") <= 0L -> "download_budget_exhausted"
                else -> "source_catalog_exhausted"
            }
            // A deadline reached without processing an image is not a successful
            // learning run. Bootstrap and throttling are reported as distinct outcomes.
            val status = when {
                stopRequested() -> "stopped_partial"
                completionReason == "time_limit_reached" || completionReason == "processing_limit_reached" -> "completed"
                processed > 0 -> "partial"
                discovery.bootstrapRequired -> "blocked_bootstrap_required"
                anyRateLimited -> "partial"
                else -> "completed_without_learning"
            }
            val candidateOutcomesRecorded = (0 until reports.length()).count {
                reports.optJSONObject(it)?.has("outcome") == true
            }
            val notAttemptedSources = (0 until reports.length()).count {
                reports.optJSONObject(it)?.optString("outcome") == "not_attempted"
            }
            // Discovery may resume from a durable catalog. In that case the last
            // crawl result no longer carries the bootstrap provider/query, so read
            // the persisted search cursor to keep the completion diagnostics truthful.
            val bootstrapState = runCatching {
                JSONObject(File(filesDir, "zypher-sources/public-web-bootstrap-images-state.json")
                    .readText(Charsets.UTF_8))
            }.getOrElse { JSONObject() }
            val bootstrapHistory = bootstrapState.optJSONArray("searchHistory") ?: JSONArray()
            val lastBootstrapEntry = bootstrapHistory.optJSONObject((bootstrapHistory.length() - 1).coerceAtLeast(0))
            val providerEntries = bootstrapState.optJSONArray("searchProviders") ?: JSONArray()
            val providerCooldowns = bootstrapState.optJSONObject("providerCooldowns") ?: JSONObject()
            val providerEmptyStreaks = bootstrapState.optJSONObject("providerEmptyStreaks") ?: JSONObject()
            val providerIds = JSONArray()
            val activeProviderCooldowns = JSONObject()
            val nowEpochMs = System.currentTimeMillis()
            var eligibleProviderCount = 0
            for (providerIndex in 0 until providerEntries.length()) {
                val providerId = providerEntries.optJSONObject(providerIndex)?.optString("id").orEmpty()
                if (providerId.isBlank()) continue
                providerIds.put(providerId)
                val cooldownUntil = providerCooldowns.optLong(providerId, 0L)
                if (cooldownUntil > nowEpochMs) {
                    activeProviderCooldowns.put(providerId, cooldownUntil - nowEpochMs)
                } else {
                    eligibleProviderCount++
                }
            }
            val searchProviderRuntime = JSONObject()
                .put("providerPoolSize", providerIds.length())
                .put("eligibleProviderCount", eligibleProviderCount)
                .put("providerIds", providerIds)
                .put("activeCooldownsRemainingMs", activeProviderCooldowns)
                .put("consecutiveEmptyResponses", providerEmptyStreaks)
                .put("queryCursor", bootstrapState.optLong("queryCursor", 0L))
            val cachedBootstrapUrlCount = bootstrapState.optJSONArray("cachedUrls")?.length() ?: 0
            val bootstrapSource = discovery.bootstrapSource.ifBlank {
                bootstrapState.optString("lastEngine", "").ifBlank {
                    lastBootstrapEntry?.optString("provider").orEmpty().ifBlank {
                        if (bootstrapHistory.length() > 0) "Gespeicherte Suchhistorie" else "Persistierter Quellenkatalog"
                    }
                }
            }
            val bootstrapQuery = bootstrapState.optString("lastQuery", "").ifBlank {
                lastBootstrapEntry?.optString("query").orEmpty().ifBlank {
                    if (bootstrapHistory.length() > 0) "Letzte gespeicherte Suchanfrage" else "Keine neue Suchanfrage in diesem Lauf"
                }
            }
            val bootstrapResultCount = bootstrapState.optInt("lastResultCount",
                lastBootstrapEntry?.optInt("resultCount", cachedBootstrapUrlCount) ?: cachedBootstrapUrlCount)
            val bootstrapError = bootstrapState.optString("lastError", "").ifBlank {
                lastBootstrapEntry?.optString("error").orEmpty()
            }
            val searchProviderDiagnostics = JSONObject()
            val runHistoryStart = initialBootstrapSearchHistoryCount.coerceIn(0, bootstrapHistory.length())
            for (historyIndex in runHistoryStart until bootstrapHistory.length()) {
                val entry = bootstrapHistory.optJSONObject(historyIndex) ?: continue
                val provider = entry.optString("provider").ifBlank { "unknown" }
                val stats = searchProviderDiagnostics.optJSONObject(provider) ?: JSONObject()
                val statusName = entry.optString("status").ifBlank { "unknown" }
                stats.put("attempts", stats.optInt("attempts", 0) + 1)
                    .put("results", stats.optInt("results", 0) + entry.optInt("resultCount", 0))
                    .put(statusName, stats.optInt(statusName, 0) + 1)
                searchProviderDiagnostics.put(provider, stats)
            }
            val rightsApiDiagnostics = PublicWebMediaCatalog.imageRightsApiDiagnostics(filesDir)
            val skipReasonCounts = JSONObject()
            val failureTypeCounts = JSONObject()
            val policySkipUrls = linkedSetOf<String>()
            fun addPolicySkipUrl(raw: String) {
                val url = Regex("""https?://[^\s]+""").find(raw)?.value
                    ?.trimEnd('.', ',', ':', ';', ')', ']')
                if (!url.isNullOrBlank()) policySkipUrls += url
            }
            allDiscoveryPolicySkips.forEach(::addPolicySkipUrl)
            for (index in 0 until reports.length()) {
                val item = reports.optJSONObject(index) ?: continue
                if (item.optString("skipCategory") == "robots_disallowed") {
                    addPolicySkipUrl(item.optString("mediaUrl").ifBlank { item.optString("sourcePage") })
                }
            }
            for (index in 0 until reports.length()) {
                val item = reports.optJSONObject(index) ?: continue
                when (item.optString("outcome")) {
                    "skipped" -> {
                        val category = item.optString("skipCategory").ifBlank { "unspecified" }
                        skipReasonCounts.put(category, skipReasonCounts.optInt(category, 0) + 1)
                    }
                    "failed" -> {
                        val category = item.optString("errorType").ifBlank { "unknown" }
                        failureTypeCounts.put(category, failureTypeCounts.optInt(category, 0) + 1)
                    }
                }
            }
            val report = JSONObject().put("runId", runId).put("status", status)
                .put("sourceProvider", "Public web")
                .put("discoveryPagesVisited", totalDiscoveryPages)
                .put("discoveryPagesAttempted", totalDiscoveryPagesAttempted)
                .put("discoveryLinksQueued", totalDiscoveryLinks)
                .put("discoveryFrontierRemaining", lastFrontierRemaining)
                .put("discoveryRateLimited", anyRateLimited)
                .put("discoveryBootstrapRequired", discovery.bootstrapRequired)
                .put("discoveryErrors", JSONArray().apply { allDiscoveryErrors.forEach { put(it) } })
                .put("discoveryPolicySkips", JSONArray().apply { allDiscoveryPolicySkips.forEach { put(it) } })
                .put("discoveryPolicySkipCount", allDiscoveryPolicySkips.size)
                .put("policySkipCount", policySkipUrls.size)
                .put("discoveryMediaTypeSkips", JSONArray().apply { allDiscoveryMediaTypeSkips.forEach { put(it) } })
                .put("discoveryMediaTypeSkipCount", allDiscoveryMediaTypeSkips.size)
                .put("bootstrapSearchHistory", bootstrapHistory)
                .put("searchProviderDiagnostics", searchProviderDiagnostics)
                .put("searchProviderRuntime", searchProviderRuntime)
                .put("imageRightsApiDiagnostics", rightsApiDiagnostics)
                .put("rightsApiCandidatePipeline", JSONObject()
                    .put("apiResultsParsed", totalRightsApiResultsParsed)
                    .put("apiResultsWithPermissiveMetadata", totalRightsApiPermissiveResults)
                    .put("candidatesEnteringDiscoveryFilters", totalRightsApiCandidatesInCrawlResult)
                    .put("excludedBecauseAlreadyAttempted", totalRightsApiExcludedAlreadyAttempted)
                    .put("excludedByRobots", totalRightsApiExcludedRobots)
                    .put("survivedDiscoveryFiltersBeforeBatchLimit", totalRightsApiEligibleBeforeLimit)
                    .put("returnedToTrainingService", totalRightsApiReturnedToService)
                    .put("droppedByBatchLimit", totalRightsApiDroppedByBatchLimit)
                    .put("receivedFromRightsApi", rightsApiCandidates)
                    .put("approvedAtTrainingLicenseGate", rightsApiCandidatesApprovedAtTrainingGate)
                    .put("reviewOpenAtTrainingLicenseGate", rightsApiCandidatesReviewOpenAtTrainingGate)
                    .put("restrictedAtTrainingLicenseGate", rightsApiCandidatesRestrictedAtTrainingGate)
                    .put("successfullyProcessedByTraining", rightsApiCandidatesProcessed))
                .put("allowMobileData", allowMobile)
                .put("networkDiagnostics", networkState)
                .put("bootstrapSource", bootstrapSource)
                .put("bootstrapPage", discovery.bootstrapPage)
                .put("bootstrapQuery", bootstrapQuery)
                .put("bootstrapResultCount", bootstrapResultCount)
                .put("bootstrapHistoryCount", (bootstrapHistory.length() - initialBootstrapSearchHistoryCount).coerceAtLeast(0))
                .put("bootstrapHistoryTotalCount", bootstrapHistory.length())
                .put("bootstrapError", bootstrapError)
                .put("candidatesFound", totalCandidatesFound)
                .put("candidateOutcomesRecorded", candidateOutcomesRecorded)
                .put("notAttemptedSources", notAttemptedSources)
                .put("unclassifiedCandidateCount", (totalCandidatesFound - candidateOutcomesRecorded).coerceAtLeast(0))
                .put("pendingCandidatesDiscardedUnlicensed", pendingCandidatesDiscardedUnlicensed)
                .put("candidateProvenance", JSONObject()
                    .put("freshPageCandidates", freshPageCandidates)
                    .put("rightsApiCandidates", rightsApiCandidates)
                    .put("cachedCatalogCandidates", cachedCatalogCandidates)
                    .put("pendingResumeCandidates", pendingResumeCandidates)
                    .put("distinctSourcePages", sourcePageCandidateCounts.size)
                    .put("maxCandidatesFromOneSourcePage", sourcePageCandidateCounts.values.maxOrNull() ?: 0)
                    .put("samples", candidateProvenanceSamples))
                .put("imagesProcessed", processed).put("imagesSkipped", skipped).put("imagesFailed", failures)
                .put("processingFileLimit", imageDiscoveryTarget)
                .put("processingFileLimitReached", PublicWebMediaCatalog.imageProcessingQuotaReached(
                    processed, skipped, failures, imageDiscoveryTarget
                ))
                .put("downloadedBytes", totalDownloadedBytes)
                .put("archivesDownloaded", archiveFilesDownloaded)
                .put("archiveEntriesInspected", archiveEntriesInspected)
                .put("archiveEntriesSkipped", archiveEntriesSkipped)
                .put("archiveImagesExtracted", archiveImagesExtracted)
                .put("archiveImagesTrained", archiveImagesTrained)
                .put("archiveImagesExtractedBytes", archiveExpandedBytes)
                .put("archiveSkipReasons", JSONObject(archiveSkipReasons))
                .put("trainingEligibleSources", trainingEligibleSources)
                .put("licenseReviewOpen", licenseReviewOpen)
                .put("licenseRestrictedSources", licenseRestrictedSources)
                .put("skipReasonCounts", skipReasonCounts)
                .put("failureTypeCounts", failureTypeCounts)
                .put("discoveryErrorCount", allDiscoveryErrors.size)
                .put("trainingStepsBefore", initialTrainingSteps)
                .put("trainingSteps", totalTrainingSteps)
                .put("trainingStepsAfter", totalTrainingSteps)
                .put("trainingStepsDelta", (totalTrainingSteps - initialTrainingSteps).coerceAtLeast(0L))
                .put("checkpointFileSha256Before", initialCheckpointFileSha256)
                .put("checkpointFileSha256After", runCatching { sha256(File(filesDir, "zypher-training/image-model/zypher-image-reconstruction-v001.bin")) }.getOrDefault(""))
                .put("optimizerUpdates", totalOptimizerUpdates)
                .put("parameterCount", imageParameterCount)
                .put("changedParametersMaxPerImage", maxChangedParameters)
                .put("averageLossBefore", if (processed > 0) totalLossBefore / processed else JSONObject.NULL)
                .put("averageLossAfter", if (processed > 0) totalLossAfter / processed else JSONObject.NULL)
                .put("checkpointReloadVerified", processed > 0 && allCheckpointReloadsVerified)
                .put("modelSha256", latestModelHash)
                .put("elapsedMs", elapsedMs)
                .put("targetDurationMs", duration)
                .put("completionReason", completionReason)
                .put("pendingCandidatesForNextRun", runCatching {
                    JSONArray(prefs.getString("pending_image_candidates", "[]").orEmpty()).length()
                }.getOrDefault(0))
                .put("trainingScope", "CPU reconstruction prototype only; not image generation")
                .put("generationReady", false).put("items", reports)
            val reportFile = File(filesDir, "zypher-training/image-learning-reports/image-$runId.json").apply { parentFile?.mkdirs() }
            reportFile.writeText(report.toString(2))
            val firstImageFailure = (0 until reports.length()).asSequence()
                .mapNotNull { reports.optJSONObject(it) }
                .firstOrNull { it.optString("outcome") == "failed" }
            val diagnosticLastError = firstImageFailure?.optString("error", "Bildverarbeitung fehlgeschlagen").orEmpty()
            prefs.edit().putString("latest_report_path", reportFile.absolutePath)
                .putString("latest_report", report.toString()).putString("status", status)
                .putLong("training_steps_delta", (totalTrainingSteps - initialTrainingSteps).coerceAtLeast(0L))
                .putInt("training_examples_created", processed)
                .putBoolean("training_checkpoint_reload_verified", processed > 0 && allCheckpointReloadsVerified)
                .putString("last_error", diagnosticLastError)
                .putString("phase", if (status == "completed") "Bildlernen abgeschlossen" else if (status == "stopped_partial") "Bildlernen abgebrochen" else status)
                .putInt("progress", 100).apply()
            UnifiedAutonomousTrainingCoordinator.updatePhase(this, "Bildlernen abgeschlossen: $processed Bilder verarbeitet")
        } catch (error: Throwable) {
            val failureMessage = error.message ?: error.javaClass.simpleName
            // Live callbacks may have reported optimizer epochs that were rolled back
            // because the current image never reached its atomic checkpoint commit.
            // Re-read the durable model so the global counter never includes uncommitted work.
            val durableEngine = runCatching {
                OnDeviceImageTrainingEngine(File(filesDir, "zypher-training/image-model"))
            }.getOrNull()
            if (durableEngine != null) {
                totalTrainingSteps = durableEngine.totalTrainingSteps
                totalOptimizerUpdates = durableEngine.totalOptimizerUpdates
                imageParameterCount = runCatching { durableEngine.captureParameterSnapshot().size }
                    .getOrDefault(imageParameterCount)
                prefs.edit()
                    .putLong("live_training_steps", totalTrainingSteps)
                    .putLong("live_optimizer_updates", totalOptimizerUpdates)
                    .putInt("live_parameter_count", durableEngine.captureParameterSnapshot().size)
                    .putInt("live_changed_parameters", 0)
                    .putLong("current_image_training_steps", 0L)
                    .putInt("current_image_changed_parameters", 0)
                    .putString("current_image_download_status", if (stopRequested()) "aborted" else "failed")
                    .putInt("current_image_download_percent", -1)
                    .apply()
            }
            val failureReport = JSONObject()
                .put("runId", runId)
                .put("status", when { stopRequested() -> "stopped_partial"; deadlineReached() -> "completed"; else -> "failed" })
                .put("sourceProvider", "Public web")
                .put("allowMobileData", allowMobile)
                .put("networkDiagnostics", runCatching { JSONObject(prefs.getString("network_diagnostics", "{}").orEmpty()) }.getOrElse { JSONObject() })
                .put("candidatesFound", prefs.getInt("images_candidates_found", 0))
                .put("imagesProcessed", processed).put("imagesSkipped", skipped).put("imagesFailed", failures)
                .put("trainingStepsBefore", initialTrainingSteps)
                .put("trainingSteps", totalTrainingSteps)
                .put("trainingStepsAfter", totalTrainingSteps)
                .put("trainingStepsDelta", (totalTrainingSteps - initialTrainingSteps).coerceAtLeast(0L))
                .put("checkpointFileSha256Before", initialCheckpointFileSha256)
                .put("checkpointFileSha256After", runCatching { sha256(File(filesDir, "zypher-training/image-model/zypher-image-reconstruction-v001.bin")) }.getOrDefault(""))
                .put("optimizerUpdates", totalOptimizerUpdates)
                .put("parameterCount", imageParameterCount)
                .put("changedParametersMaxPerImage", maxChangedParameters)
                .put("checkpointReloadVerified", processed > 0 && allCheckpointReloadsVerified)
                .put("modelSha256", latestModelHash)
                .put("elapsedMs", android.os.SystemClock.elapsedRealtime() - started)
                .put("targetDurationMs", duration)
                .put("completionReason", when { stopRequested() -> "manual_stop"; deadlineReached() -> "time_limit_reached"; else -> "preflight_or_worker_failure" })
                .put("lastError", failureMessage)
                .put("items", reports)
            val failureFile = File(filesDir, "zypher-training/image-learning-reports/image-$runId.json").apply { parentFile?.mkdirs() }
            runCatching { failureFile.writeText(failureReport.toString(2)) }
            prefs.edit().putString("status", when { stopRequested() -> "stopped_partial"; deadlineReached() -> "completed"; else -> "failed" })
                .putString("last_error", if (deadlineReached() && !stopRequested()) "" else failureMessage)
                .putString("latest_report_path", failureFile.absolutePath)
                .putString("latest_report", failureReport.toString()).apply()
        } finally {
            cleanupImageTempFiles()
            prefs.edit()
                .putLong("run_finished_elapsed_ms", android.os.SystemClock.elapsedRealtime())
                .remove("service_deadline_epoch_ms")
                .remove("service_allow_mobile_data")
                .apply()
            active = false
            if (runId.isNotBlank()) UnifiedAutonomousTrainingCoordinator.tryFinalizeManual(this, runId)
            wakeLock?.let { if (it.isHeld) it.release() }
            wakeLock = null
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf(startId)
        }
    }

    private fun cleanupImageTempFiles() {
        val tempDir = File(cacheDir, "zypher-image-ingestion")
        var deletedFiles = 0
        var deletedBytes = 0L
        try {
            val files = tempDir.walkTopDown().filter { it.isFile }.toList()
            deletedFiles = prefs.getInt("run_temp_files_deleted", 0) + files.size
            deletedBytes = prefs.getLong("run_temp_bytes_freed", 0L) + files.sumOf { it.length() }
            val removed = !tempDir.exists() || tempDir.deleteRecursively()
            if (!removed || tempDir.exists()) {
                throw IllegalStateException("Temporäre Bilddateien konnten nicht vollständig gelöscht werden.")
            }
            prefs.edit()
                .putInt("last_cleanup_files", deletedFiles)
                .putLong("last_cleanup_bytes", deletedBytes)
                .putLong("last_cleanup_at", System.currentTimeMillis())
                .putInt("last_cleanup_remaining_files", tempDir.walkTopDown().count { it.isFile })
                .putString("last_cleanup_status", "completed")
                .putString("last_cleanup_error", "")
                .apply()
        } catch (error: Throwable) {
            prefs.edit()
                .putInt("last_cleanup_files", deletedFiles)
                .putLong("last_cleanup_bytes", deletedBytes)
                .putLong("last_cleanup_at", System.currentTimeMillis())
                .putInt("last_cleanup_remaining_files", tempDir.walkTopDown().count { it.isFile })
                .putString("last_cleanup_status", "failed")
                .putString("last_cleanup_error", error.message ?: error.javaClass.simpleName)
                .apply()
        }
    }

    private fun pacePublicRequests(shouldStop: () -> Boolean) {
        val waitMs = synchronized(publicRequestLock) {
            val now = android.os.SystemClock.elapsedRealtime()
            val wait = (lastPublicRequestElapsed + 1_500L - now).coerceAtLeast(0L)
            lastPublicRequestElapsed = now + wait
            wait
        }
        val end = android.os.SystemClock.elapsedRealtime() + waitMs
        while (android.os.SystemClock.elapsedRealtime() < end) {
            if (shouldStop()) throw InterruptedException("Öffentlicher Medienabruf wegen Laufzeitende oder Abbruch gestoppt.")
            Thread.sleep(minOf(250L, (end - android.os.SystemClock.elapsedRealtime()).coerceAtLeast(1L)))
        }
    }

    private fun openPublicMediaConnection(url: String, connectTimeout: Int, readTimeout: Int, shouldStop: () -> Boolean = { stopRequested() }): HttpURLConnection {
        if (shouldStop()) throw InterruptedException("Öffentlicher Medienabruf wegen pausiertem Lernlauf abgebrochen.")
        pacePublicRequests(shouldStop)
        val host = runCatching { java.net.URI(url).host.orEmpty().lowercase(Locale.ROOT) }.getOrDefault("")
        val requestHeaders = if (host == "www.artic.edu" || host == "artic.edu") {
            mapOf("AIC-User-Agent" to "ZAIpher AI (https://github.com/mervaagaogluuu-crypto/Zypher-Ai)")
        } else emptyMap()
        return PublicWebMediaCatalog.openPublicConnection(
            rawUrl = url,
            connectTimeoutMs = connectTimeout,
            readTimeoutMs = readTimeout,
            onConnection = { activeConnection = it },
            shouldStop = shouldStop,
            requestHeaders = requestHeaders
        )
    }

    private fun downloadImage(
        url: String, target: File, runId: String, maxImageBytes: Long, expectedMime: String = "", shouldStop: () -> Boolean,
        onResponse: (Int, String, Long, String) -> Unit = { _, _, _, _ -> },
        onProgress: (Long, Long) -> Unit = { _, _ -> }
    ): ImageDownloadResult {
        var retry = 0
        var timeoutRetries = 0
        while (true) {
            try { return downloadImageAttempt(url, target, runId, maxImageBytes, expectedMime, shouldStop, onResponse, onProgress) }
            catch (error: java.net.SocketTimeoutException) {
                if (timeoutRetries >= 1 || shouldStop()) throw error
                timeoutRetries++
                target.delete()
                val until = android.os.SystemClock.elapsedRealtime() + 1_000L
                while (android.os.SystemClock.elapsedRealtime() < until) {
                    if (shouldStop()) throw InterruptedException("Bildabruf wegen Laufzeitende oder Abbruch vor Timeout-Wiederholung beendet.")
                    Thread.sleep(100L)
                }
            }
            catch (error: HttpImageException) {
                val retryable = error.status == 408 || error.status == 429 || error.status in 500..599
                if (!retryable || retry >= 2 || shouldStop()) throw error
                retry++
                val delayMs = (error.retryAfterMs ?: retry * 2_000L).coerceIn(1_000L, 15_000L)
                val until = android.os.SystemClock.elapsedRealtime() + delayMs
                while (android.os.SystemClock.elapsedRealtime() < until) {
                    if (shouldStop()) throw InterruptedException("Bildabruf wegen Laufzeitende oder Abbruch vor erneutem Versuch beendet.")
                    Thread.sleep(minOf(250L, (until - android.os.SystemClock.elapsedRealtime()).coerceAtLeast(1L)))
                }
            }
        }
    }

    private fun downloadImageAttempt(
        url: String, target: File, runId: String, maxImageBytes: Long, expectedMime: String, shouldStop: () -> Boolean,
        onResponse: (Int, String, Long, String) -> Unit, onProgress: (Long, Long) -> Unit
    ): ImageDownloadResult {
        val connection = openPublicMediaConnection(url, 8_000, 12_000, shouldStop)
        try {
            val code = connection.responseCode
            val finalUrl = connection.url.toString()
            val mime = connection.contentType.orEmpty().substringBefore(';').lowercase(Locale.ROOT)
            val declared = connection.contentLengthLong
            onResponse(code, mime, declared, finalUrl)
            // Redirects are resolved by the pinned public-HTTPS client. Re-check the final target
            // before opening its body: a normal repository image URL can redirect to a Camo badge.
            if (PublicWebMediaCatalog.isDecorativeImageUrl(finalUrl)) {
                throw SkippedImageException("Dekorative Badge-Weiterleitung erkannt; Bildabruf vor dem Download blockiert.")
            }
            if (code in setOf(401, 403, 404, 410, 451)) {
                throw SkippedImageException("Quelle ist öffentlich nicht abrufbar (HTTP $code).")
            }
            if (code !in 200..299) {
                val retryAfter = PublicWebMediaCatalog.retryAfterDelayMs(connection.getHeaderField("Retry-After"))
                throw HttpImageException(code, retryAfter, "Bildquelle antwortet mit HTTP $code ${connection.responseMessage.orEmpty()} (MIME: ${mime.ifBlank { "unbekannt" }}, Retry-After: ${connection.getHeaderField("Retry-After").orEmpty().ifBlank { "nicht angegeben" }}, URL: $finalUrl).")
            }
            val contentDisposition = connection.getHeaderField("Content-Disposition").orEmpty()
            val archiveResource = ImageDownloadPolicy.isArchiveResource(finalUrl, mime, contentDisposition)
            val extension = finalUrl.substringBefore('?').substringAfterLast('.', "").lowercase(Locale.ROOT)
            val sourceMime = expectedMime.substringBefore(";").trim().lowercase(Locale.ROOT)
            val genericMime = mime.isBlank() || mime == "application/octet-stream" || mime == "binary/octet-stream"
            val effectiveMime = if (genericMime && sourceMime.startsWith("image/")) sourceMime else mime
            val unsupportedMime = effectiveMime in setOf("image/svg+xml", "image/tiff", "image/x-icon", "image/vnd.microsoft.icon", "image/jp2")
            if (!archiveResource && (unsupportedMime || extension == "svg")) {
                throw SkippedImageException("Nicht unterstütztes Bildformat: ${effectiveMime.ifBlank { extension }}.")
            }
            val rasterExtensions = setOf("jpg", "jpeg", "png", "gif", "webp", "avif", "bmp", "heic", "heif")
            if (!archiveResource && !genericMime && !effectiveMime.startsWith("image/") && !(genericMime && extension in rasterExtensions)) {
                throw SkippedImageException("Quelle liefert kein unterstütztes Rasterbild (HTTP-MIME: ${mime.ifBlank { "unbekannt" }}, Quell-MIME: ${sourceMime.ifBlank { "unbekannt" }}, URL-Endung: ${extension.ifBlank { "unbekannt" }}).")
            }
            val maxImage = maxImageBytes
            if (declared > maxImage) throw SkippedImageException("Bild überschreitet das konfigurierte Einzeldatei-Limit von ${maxImage / (1024L * 1024L)} MiB.")
            var downloaded = 0L
            onProgress(0L, declared)
            connection.inputStream.use { rawInput ->
                val input = PushbackInputStream(rawInput, 8)
                val signature = ByteArray(8)
                var signatureCount = 0
                while (signatureCount < signature.size) {
                    val count = input.read(signature, signatureCount, signature.size - signatureCount)
                    if (count <= 0) break
                    signatureCount += count
                }
                if (signatureCount > 0) input.unread(signature, 0, signatureCount)
                FileOutputStream(target).use { output ->
                    val buffer = ByteArray(32 * 1024)
                    while (true) {
                        // Manual cancellation is immediate: never read or write another chunk.
                        if (shouldStop()) throw InterruptedException("Bilddownload durch manuellen Abbruch sofort beendet.")
                        val count = input.read(buffer)
                        if (count < 0) break
                        if (downloaded + count > maxImage) throw IllegalStateException("Bild überschreitet das laufzeitabhängige Einzeldatei-Limit von " + (maxImage / (1024L * 1024L)) + " MiB.")
                        if (filesDir.usableSpace < count.toLong() + 64L * 1024L * 1024L) {
                            throw IllegalStateException("Bilddownload pausiert: 64-MB-Speicherreserve bleibt geschützt.")
                        }
                        UnifiedAutonomousTrainingCoordinator.consumeMediaBytes(this, runId, "image", count.toLong())
                        output.write(buffer, 0, count)
                        downloaded += count
                        onProgress(downloaded, declared)
                    }
                    output.fd.sync()
                }
            }
            if (downloaded < 128L) throw IllegalStateException("Bilddatei ist leer oder unvollständig.")
            return ImageDownloadResult(code, mime, declared, downloaded, finalUrl)
        } finally {
            if (activeConnection === connection) activeConnection = null
            PublicWebMediaCatalog.disconnectPublicConnection(connection)
        }
    }

    private fun decodeImageWithPlatformFallback(file: File): Bitmap? {
        BitmapFactory.decodeFile(file.absolutePath)?.let { return it }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return null
        return runCatching {
            ImageDecoder.decodeBitmap(ImageDecoder.createSource(file)) { decoder, _, _ ->
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            }
        }.getOrNull()
    }
    private fun readText(url: String, maxBytes: Int): String {
        val connection = openPublicMediaConnection(url, 8_000, 12_000)
        try {
            if (connection.responseCode !in 200..299) throw IllegalStateException("Öffentliche Quellseite HTTP ${connection.responseCode}")
            val output = java.io.ByteArrayOutputStream()
            connection.inputStream.use { input ->
                val buffer = ByteArray(16 * 1024)
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    if (output.size() + count > maxBytes) throw IllegalStateException("Öffentliche Quellantwort überschreitet das Limit.")
                    output.write(buffer, 0, count)
                }
            }
            return String(output.toByteArray(), Charsets.UTF_8)
        } finally {
            if (activeConnection === connection) activeConnection = null
            PublicWebMediaCatalog.disconnectPublicConnection(connection)
        }
    }

    /**
     * Android may expose a VPN as the active default transport even when its
     * underlying connection is cellular. Inspect the active network first and
     * inspect connected underlying networks when the active transport is VPN.
     */
    @Suppress("DEPRECATION")
    private fun networkDiagnostics(allowMobile: Boolean): JSONObject {
        val manager = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val active = manager.activeNetwork
        val activeCaps = active?.let(manager::getNetworkCapabilities)
        val activeWifi = activeCaps?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
        val activeCellular = activeCaps?.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) == true
        val activeVpn = activeCaps?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true
        val activeHasInternet = activeCaps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
        val connectedCaps = if (activeVpn || active == null) {
            manager.allNetworks.mapNotNull(manager::getNetworkCapabilities)
        } else emptyList()
        val underlyingWifi = connectedCaps.any {
            it.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) &&
                it.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        }
        val underlyingCellular = connectedCaps.any {
            it.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) &&
                it.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        }
        val wifi = activeWifi || underlyingWifi
        val cellular = activeCellular || underlyingCellular
        val allowed = (activeWifi && activeHasInternet) ||
            (activeCellular && allowMobile && activeHasInternet) ||
            (activeVpn && ((allowMobile && underlyingCellular) || underlyingWifi)) ||
            (active == null && (underlyingWifi || (allowMobile && underlyingCellular)))
        val reason = when {
            allowed && (activeWifi || underlyingWifi) -> "WLAN verfügbar"
            allowed && (activeCellular || underlyingCellular) -> "Mobile Daten ausdrücklich freigegeben und verfügbar"
            active == null -> "Android meldet kein aktives Netzwerk"
            activeVpn && !wifi && !cellular -> "VPN aktiv, zugrunde liegendes Netzwerk nicht ermittelbar"
            cellular && !allowMobile -> "Mobile Daten verfügbar, aber nicht freigegeben"
            else -> "Aktives Netzwerk bietet keine freigegebene WLAN- oder Mobilfunkverbindung"
        }
        return JSONObject()
            .put("allowMobileData", allowMobile)
            .put("activeNetworkPresent", active != null)
            .put("activeWifi", activeWifi)
            .put("activeCellular", activeCellular)
            .put("activeVpn", activeVpn)
            .put("activeHasInternet", activeCaps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true)
            .put("activeValidated", activeCaps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true)
            .put("activeNotRestricted", activeCaps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_RESTRICTED) == true)
            .put("activeMetered", manager.isActiveNetworkMetered)
            .put("underlyingWifi", underlyingWifi)
            .put("underlyingCellular", underlyingCellular)
            .put("wifiAvailable", wifi)
            .put("cellularAvailable", cellular)
            .put("connectedNetworkInventory", JSONArray().apply {
                manager.allNetworks.forEach { network ->
                    val caps = manager.getNetworkCapabilities(network) ?: return@forEach
                    put(JSONObject()
                        .put("wifi", caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI))
                        .put("cellular", caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR))
                        .put("vpn", caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN))
                        .put("internet", caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET))
                        .put("validated", caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED))
                        .put("notRestricted", caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_RESTRICTED)))
                }
            })
            .put("allowed", allowed)
            .put("reason", reason)
    }

    private fun classifyImageSkip(error: Throwable): String {
        val message = (error.message ?: "").lowercase(Locale.ROOT)
        return when {
            message.contains("robots.txt") -> "robots_disallowed"
            message.contains("auflösung zu gering") -> "low_resolution"
            message.contains("http 401") || message.contains("http 403") || message.contains("http 404") ||
                message.contains("http 410") || message.contains("http 451") || message.contains("öffentlich nicht abrufbar") -> "access_denied_or_unavailable"
            message.contains("badge-weiterleitung") || message.contains("dekorative bildquelle") -> "decorative_image"
            message.contains("bereits bekannt") -> "duplicate"
            message.contains("archivdatei") || message.contains("archivcontainer") || message.contains("archivformat") -> "unsupported_container"
            message.contains("überschreitet") || message.contains("datei-limit") -> "size_limit"
            message.contains("svg") || message.contains("tiff") || message.contains("icon") -> "unsupported_format"
            message.contains("mime") || message.contains("rasterbild") -> "unsupported_mime"
            message.contains("bildheader") || message.contains("dekodierbar") || message.contains("decoder") -> "decode_failed"
            else -> "not_usable"
        }
    }

    private fun imageErrorCauseChain(error: Throwable): String {
        val parts = mutableListOf<String>()
        var current: Throwable? = error
        var depth = 0
        while (current != null && depth < 5) {
            val detail = current.message.orEmpty().replace(Regex("\\s+"), " ").take(240)
            parts += current.javaClass.name + if (detail.isNotBlank()) ": $detail" else ""
            current = current.cause
            depth++
        }
        return parts.joinToString(" <- ").take(900)
    }
    private fun classifyImageFailure(error: Throwable): String {
        val message = (error.message ?: "").lowercase(Locale.ROOT)
        return when {
            error is SecurityException -> "permission_or_access"
            error is OutOfMemoryError -> "memory"
            error is HttpImageException && error.status == 429 -> "http_rate_limited"
            error is HttpImageException && error.status in 500..599 -> "http_server"
            error is HttpImageException && error.status == 408 -> "http_timeout"
            error is HttpImageException -> "http_client"
            message.contains("http ") || message.contains("http-") -> "http"
            message.contains("timeout") || message.contains("timed out") -> "timeout"
            message.contains("unknownhost") || message.contains("unable to resolve") || message.contains("dns") -> "dns"
            message.contains("bildformat") || message.contains("bildheader") || message.contains("decode") -> "decode"
            message.contains("speicher") || message.contains("storage") -> "storage"
            message.contains("network") || message.contains("netzwerk") || message.contains("connection") -> "network"
            error is java.net.SocketTimeoutException -> "timeout"
            error is java.net.UnknownHostException -> "dns"
            error is java.net.ConnectException -> "connection"
            error is java.io.IOException -> "io"
            else -> error.javaClass.simpleName.ifBlank { "unknown" }
        }
    }

    private fun hasArchiveSignature(file: File): Boolean {
        return runCatching {
            FileInputStream(file).use { input ->
                val bytes = ByteArray(512)
                var count = 0
                while (count < bytes.size) {
                    val read = input.read(bytes, count, bytes.size - count)
                    if (read < 0) break
                    count += read
                }
                ImageDownloadPolicy.isArchiveSignature(bytes, count) ||
                    (count >= 262 && String(bytes, 257, 5, Charsets.US_ASCII) == "ustar")
            }
        }.getOrDefault(false)
    }

    private fun sha256(file: File): String {
        val digest = java.security.MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private fun appendProvenance(item: JSONObject) {
        val file = File(filesDir, "zypher-training/image-learning-sources.jsonl")
        file.parentFile?.mkdirs()
        file.appendText(item.toString() + "\n")
    }

    private fun String.stripHtml(): String = replace(Regex("<[^>]*>"), " ").replace("&nbsp;", " ")
        .replace("&amp;", "&").replace(Regex("\\s+"), " ").trim().take(500)

    @Suppress("DEPRECATION")
    private fun notification(message: String): Notification {
        val builder = if (Build.VERSION.SDK_INT >= 26) Notification.Builder(this, CHANNEL)
            else Notification.Builder(this)
        builder.setContentTitle("Zypher AI · Autonomes Bildlernen")
            .setContentText(message.take(120))
            .setSmallIcon(android.R.drawable.stat_notify_sync)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(Notification.CATEGORY_PROGRESS)
            .setShowWhen(true)
        val deadlineEpoch = prefs.getLong("run_deadline_epoch_ms", 0L)
        if (deadlineEpoch > System.currentTimeMillis()) {
            builder.setWhen(deadlineEpoch).setUsesChronometer(true)
            if (Build.VERSION.SDK_INT >= 24) builder.setChronometerCountDown(true)
        }
        val runId = prefs.getString("run_id", "").orEmpty()
        if (active && runId.isNotBlank() && prefs.getString("status", "") in setOf("starting", "running")) {
            val stopIntent = Intent(this, AutonomousImageTrainingService::class.java)
                .setAction(ACTION_STOP).putExtra(EXTRA_RUN_ID, runId)
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or
                (if (Build.VERSION.SDK_INT >= 23) PendingIntent.FLAG_IMMUTABLE else 0)
            val pendingStop = PendingIntent.getService(this, 13015, stopIntent, flags)
            builder.addAction(android.R.drawable.ic_media_pause, "Abbrechen", pendingStop)
        }
        return builder.build()
    }

    private fun publishNotification(message: String, force: Boolean = false) {
        val now = android.os.SystemClock.elapsedRealtime()
        if (!force && message == lastNotificationMessage && now - lastNotificationElapsedMs < 5_000L) return
        if (!force && now - lastNotificationElapsedMs < 2_000L) return
        lastNotificationMessage = message
        lastNotificationElapsedMs = now
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        manager.notify(NOTIFICATION_ID, notification(message))
    }

    override fun onDestroy() {
        cancelled.set(true)
        activeConnection?.disconnect()
        thread?.takeIf { it.isAlive && it !== Thread.currentThread() }?.interrupt()
        PublicWebMediaCatalog.cancelActiveRequestsFor(thread)
        wakeLock?.let { if (it.isHeld) it.release() }
        wakeLock = null
        stopForeground(STOP_FOREGROUND_REMOVE)
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        const val ACTION_START = "studio.zypher.rendernode.action.IMAGE_TRAINING_START"
        const val ACTION_STOP = "studio.zypher.rendernode.action.IMAGE_TRAINING_STOP"
        const val EXTRA_RUN_ID = "studio.zypher.rendernode.extra.IMAGE_RUN_ID"
        const val EXTRA_DURATION_MS = "studio.zypher.rendernode.extra.IMAGE_DURATION_MS"
        const val EXTRA_ALLOW_MOBILE_DATA = "studio.zypher.rendernode.extra.IMAGE_ALLOW_MOBILE_DATA"
        private const val PREFS = "zypher_autonomous_image_training"
        private const val CHANNEL = "zypher_autonomous_image_training"
        private const val NOTIFICATION_ID = 13014
    }
}
