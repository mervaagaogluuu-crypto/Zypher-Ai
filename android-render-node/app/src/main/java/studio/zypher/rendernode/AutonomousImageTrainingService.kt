package studio.zypher.rendernode

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.graphics.BitmapFactory
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.BatteryManager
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
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

/** Autonomous, license-gated Wikimedia Commons image ingestion and CPU prototype training. */
internal class AutonomousImageTrainingService : Service() {
    private val cancelled = AtomicBoolean(false)
    @Volatile private var active = false
    private var thread: Thread? = null
    @Volatile private var activeConnection: HttpURLConnection? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private val commonsRequestLock = Any()
    private var lastCommonsRequestElapsed = 0L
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
            acquire(6L * 60L * 60L * 1000L + 60_000L)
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
            cancelled.set(true)
            activeConnection?.disconnect()
            thread?.interrupt()
            prefs.edit().putString("status", "stopping").apply()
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
            active = true
            cancelled.set(false)
            val runId = intent.getStringExtra(EXTRA_RUN_ID).orEmpty()
            val duration = intent.getLongExtra(EXTRA_DURATION_MS, 60L * 60L * 1000L).coerceIn(60_000L, 6L * 60L * 60L * 1000L)
            val allowMobile = intent.getBooleanExtra(EXTRA_ALLOW_MOBILE_DATA, false)
            thread = Thread({ runWorker(startId, runId, duration, allowMobile) }, "ZypherAutonomousImageLearning").also { it.start() }
        }
        return START_NOT_STICKY
    }

    private fun runWorker(startId: Int, runId: String, duration: Long, allowMobile: Boolean) {
        val started = android.os.SystemClock.elapsedRealtime()
        val deadline = started + duration
        var processed = 0
        var skipped = 0
        var failures = 0
        var totalTrainingSteps = 0L
        var totalOptimizerUpdates = 0L
        var totalLossBefore = 0.0
        var totalLossAfter = 0.0
        var allCheckpointReloadsVerified = true
        var latestModelHash = ""
        val reports = JSONArray()
        val tempDir = File(cacheDir, "zypher-image-ingestion").apply { mkdirs() }
        try {
            tempDir.listFiles()?.forEach { it.delete() }
            prefs.edit().putString("run_id", runId).putString("status", "running")
                .putLong("run_started_elapsed_ms", started).putLong("run_finished_elapsed_ms", 0L)
                .putString("phase", "Wikimedia Commons Bildquellen suchen").putInt("progress", 0).apply()
            check(networkAllowed(allowMobile)) { "Bildsuche benötigt WLAN oder eine ausdrücklich erlaubte mobile Datenverbindung." }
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
            val seen = prefs.getStringSet("seen_image_urls", emptySet()).orEmpty().toMutableSet()
            val seenHashes = prefs.getStringSet("seen_image_sha256", emptySet()).orEmpty().toMutableSet()
            // Search several independent subject cohorts instead of one generic bitmap query.
            // Each cohort is bounded, deduplicated and license-checked before any media bytes are fetched.
            val searchCohorts = listOf(
                "nature",
                "wildlife",
                "architecture",
                "scientific illustration",
                "technology diagram",
                "astronomy"
            )
            val candidatesById = linkedMapOf<Long, JSONObject>()
            for (query in searchCohorts) {
                if (cancelled.get() || android.os.SystemClock.elapsedRealtime() >= deadline) break
                var pageOffset = 0
                while (!cancelled.get() && android.os.SystemClock.elapsedRealtime() < deadline) {
                    val api = "https://commons.wikimedia.org/w/api.php?action=query&generator=search&gsrnamespace=6&gsrlimit=50&gsroffset=$pageOffset&gsrsearch=" +
                        URLEncoder.encode(query, "UTF-8") +
                        "&prop=imageinfo&iiprop=url%7Cextmetadata%7Cmime%7Csize&iiurlwidth=512&format=json"
                    val root = try {
                        JSONObject(readText(api, 6 * 1024 * 1024))
                    } catch (error: Throwable) {
                        failures++
                        reports.put(JSONObject()
                            .put("provider", "Wikimedia Commons")
                            .put("searchQuery", query)
                            .put("pageOffset", pageOffset)
                            .put("error", error.message ?: error.javaClass.simpleName))
                        break
                    }
                    val pages = root.optJSONObject("query")?.optJSONObject("pages") ?: JSONObject()
                    val iterator = pages.keys()
                    while (iterator.hasNext()) {
                        val page = pages.optJSONObject(iterator.next()) ?: continue
                        val pageId = page.optLong("pageid", -1L)
                        if (pageId > 0L) candidatesById.putIfAbsent(pageId, page)
                    }
                    // Continue through every available result page. There is deliberately
                    // no app-level 100-image cap; the run deadline and source pagination
                    // govern discovery, while duplicate IDs are removed above.
                    if (pages.length() < 50) break
                    pageOffset += 50
                }
            }
            val candidates = candidatesById.values.toList()
            prefs.edit().putInt("images_candidates_found", candidates.size)
                .putString("image_search_provider", "Wikimedia Commons · 6 subject cohorts · paginated")
                .apply()
            fun publishProgress(index: Int) {
                val percent = ((index + 1) * 100 / candidates.size.coerceAtLeast(1)).coerceIn(0, 100)
                prefs.edit().putInt("progress", percent)
                    .putInt("images_processed", processed)
                    .putInt("images_skipped", skipped)
                    .putInt("images_failed", failures)
                    .apply()
            }
            for ((index, page) in candidates.withIndex()) {
                if (cancelled.get() || android.os.SystemClock.elapsedRealtime() >= deadline ||
                    UnifiedAutonomousTrainingCoordinator.remainingMediaBytes(this, "image") <= 0L) break
                val info = page.optJSONArray("imageinfo")?.optJSONObject(0)
                if (info == null) { skipped++; publishProgress(index); continue }
                val meta = info.optJSONObject("extmetadata")
                if (meta == null) { skipped++; publishProgress(index); continue }
                val license = meta.optJSONObject("LicenseShortName")?.optString("value").orEmpty().stripHtml()
                val licenseUrl = meta.optJSONObject("LicenseUrl")?.optString("value").orEmpty().stripHtml()
                val normalizedLicense = license.uppercase().replace('−', '-').replace('–', '-')
                    .replace(Regex("\\s+"), " ").trim()
                val restrictive = normalizedLicense.contains("NC") || normalizedLicense.contains("ND") ||
                    normalizedLicense.contains("NON-COMMERCIAL") || normalizedLicense.contains("NO DERIVATIVES")
                val recognizedLicense = normalizedLicense.startsWith("CC0") ||
                    Regex("^CC BY(?:-SA)? (?:1\\.0|2\\.0|2\\.5|3\\.0|4\\.0)(?:\\b|$)").containsMatchIn(normalizedLicense) ||
                    normalizedLicense.contains("PUBLIC DOMAIN")
                val publicDomainVerified = normalizedLicense.contains("PUBLIC DOMAIN") &&
                    meta.optJSONObject("Copyrighted")?.optString("value").orEmpty().equals("False", true)
                val licenseNeedsAttribution = normalizedLicense.startsWith("CC BY")
                val creator = meta.optJSONObject("Artist")?.optString("value").orEmpty().stripHtml()
                val attributionPresent = creator.isNotBlank()
                val normalizedLicenseUrl = licenseUrl.replaceFirst(Regex("^http://", RegexOption.IGNORE_CASE), "https://")
                val licenseVersion = Regex("^CC BY(?:-SA)? (1\\.0|2\\.0|2\\.5|3\\.0|4\\.0)(?:\\b|$)")
                    .find(normalizedLicense)?.groupValues?.get(1)
                val licenseUri = runCatching { java.net.URI(normalizedLicenseUrl) }.getOrNull()
                val licenseScheme = licenseUri?.scheme?.lowercase(Locale.ROOT)
                val licenseHost = licenseUri?.host?.lowercase(Locale.ROOT)
                val licensePath = licenseUri?.path?.trimEnd('/')
                val ccLicenseUrlMatches = when {
                    normalizedLicense.startsWith("CC0") ->
                        licenseScheme == "https" && licenseHost == "creativecommons.org" &&
                            licensePath == "/publicdomain/zero/1.0"
                    normalizedLicense.startsWith("CC BY-SA") ->
                        licenseVersion != null && licenseScheme == "https" && licenseHost == "creativecommons.org" &&
                            licensePath == "/licenses/by-sa/$licenseVersion"
                    normalizedLicense.startsWith("CC BY") ->
                        licenseVersion != null && licenseScheme == "https" && licenseHost == "creativecommons.org" &&
                            licensePath == "/licenses/by/$licenseVersion"
                    else -> false
                }
                val accepted = !restrictive && recognizedLicense &&
                    (ccLicenseUrlMatches || publicDomainVerified) &&
                    (!licenseNeedsAttribution || attributionPresent)
                val imageUrl = info.optString("thumburl").ifBlank { info.optString("url") }
                if (!accepted || !imageUrl.startsWith("https://") || imageUrl in seen) {
                    skipped++
                    reports.put(JSONObject().put("title", page.optString("title"))
                        .put("licenseShortName", license)
                        .put("licenseUrl", normalizedLicenseUrl)
                        .put("copyrighted", meta.optJSONObject("Copyrighted")?.optString("value").orEmpty())
                        .put("creator", creator)
                        .put("reason", when {
                            !recognizedLicense -> "Lizenz nicht eindeutig erkannt"
                            restrictive -> "Nicht-kommerzielle oder nicht-abgeleitete Lizenz ausgeschlossen"
                            !accepted -> "Lizenz-URL oder Public-Domain-Nachweis fehlt"
                            licenseNeedsAttribution && !attributionPresent -> "Für CC BY/CC BY-SA fehlt die erforderliche Urheberangabe"
                            else -> "Quelle bereits bekannt oder ungültige Medien-URL"
                        }))
                    publishProgress(index)
                    continue
                }
                val temp = File(tempDir, "image-$index.tmp")
                try {
                    val imagePhase = "Bild ${index + 1} von ${candidates.size} laden und lokal lernen"
                    prefs.edit().putString("phase", imagePhase).apply()
                    UnifiedAutonomousTrainingCoordinator.updatePhase(this, "Bildlernen: $imagePhase")
                    val perFileLimit = (100L * 1024L * 1024L * duration / (5L * 60_000L))
                        .coerceIn(100L * 1024L * 1024L, 2L * 1024L * 1024L * 1024L)
                    downloadImage(imageUrl, temp, runId, perFileLimit)
                    val mediaSha256 = sha256(temp)
                    if (mediaSha256 in seenHashes) {
                        skipped++
                        publishProgress(index)
                        continue
                    }
                    val bitmap = BitmapFactory.decodeFile(temp.absolutePath) ?: throw IllegalStateException("Bildformat nicht dekodierbar.")
                    try {
                        val trainingReport = engine.train(bitmap, epochs = 4).toJson()
                        totalTrainingSteps = maxOf(totalTrainingSteps, trainingReport.optLong("training_steps", 0L))
                        totalOptimizerUpdates = maxOf(totalOptimizerUpdates, trainingReport.optLong("optimizer_updates", 0L))
                        totalLossBefore += trainingReport.optDouble("loss_before", 0.0)
                        totalLossAfter += trainingReport.optDouble("loss_after", 0.0)
                        allCheckpointReloadsVerified = allCheckpointReloadsVerified &&
                            trainingReport.optBoolean("checkpoint_reload_verified", false)
                        latestModelHash = trainingReport.optString("checkpoint_sha256", latestModelHash)
                        val source = JSONObject()
                            .put("pageId", page.optLong("pageid"))
                            .put("title", page.optString("title"))
                            .put("sourcePage", "https://commons.wikimedia.org/wiki/" + URLEncoder.encode(page.optString("title"), "UTF-8"))
                            .put("mediaUrl", imageUrl)
                            .put("license", license)
                            .put("licenseUrl", normalizedLicenseUrl)
                            .put("usageTerms", meta.optJSONObject("UsageTerms")?.optString("value").orEmpty().stripHtml())
                            .put("creator", creator)
                            .put("credit", meta.optJSONObject("Credit")?.optString("value").orEmpty().stripHtml())
                            .put("attributionRequired", meta.optJSONObject("AttributionRequired")?.optString("value").orEmpty())
                            .put("sha256", mediaSha256)
                            .put("featureSha256", trainingReport.optString("input_sha256"))
                            .put("training", trainingReport)
                        reports.put(source)
                        appendProvenance(source)
                        seen.add(imageUrl)
                        seenHashes.add(mediaSha256)
                        processed++
                    } finally {
                        bitmap.recycle()
                    }
                } catch (error: Throwable) {
                    failures++
                    reports.put(JSONObject().put("title", page.optString("title")).put("error", error.message ?: error.javaClass.simpleName))
                    if (UnifiedAutonomousTrainingCoordinator.remainingMediaBytes(this, "image") <= 0L) break
                } finally {
                    temp.delete()
                }
                publishProgress(index)
            }
            prefs.edit().putStringSet("seen_image_urls", seen).putStringSet("seen_image_sha256", seenHashes)
                .putInt("images_processed", processed).putInt("images_skipped", skipped).putInt("images_failed", failures)
                .apply()
            val elapsedMs = android.os.SystemClock.elapsedRealtime() - started
            val completionReason = when {
                cancelled.get() -> "manual_stop"
                elapsedMs >= duration -> "time_limit_reached"
                UnifiedAutonomousTrainingCoordinator.remainingMediaBytes(this, "image") <= 0L -> "download_budget_exhausted"
                else -> "source_catalog_exhausted"
            }
            // A worker that exits before its requested deadline is partial, even if it
            // produced useful updates. Do not label an exhausted source queue as completed.
            val status = when {
                cancelled.get() -> "paused"
                completionReason == "time_limit_reached" -> "completed"
                processed > 0 -> "partial"
                else -> "completed_without_learning"
            }
            val report = JSONObject().put("runId", runId).put("status", status)
                .put("sourceProvider", "Wikimedia Commons")
                .put("searchCohorts", JSONArray(searchCohorts))
                .put("candidatesFound", candidates.size)
                .put("imagesProcessed", processed).put("imagesSkipped", skipped).put("imagesFailed", failures)
                .put("trainingSteps", totalTrainingSteps)
                .put("optimizerUpdates", totalOptimizerUpdates)
                .put("averageLossBefore", if (processed > 0) totalLossBefore / processed else JSONObject.NULL)
                .put("averageLossAfter", if (processed > 0) totalLossAfter / processed else JSONObject.NULL)
                .put("checkpointReloadVerified", processed > 0 && allCheckpointReloadsVerified)
                .put("modelSha256", latestModelHash)
                .put("elapsedMs", elapsedMs)
                .put("targetDurationMs", duration)
                .put("completionReason", completionReason)
                .put("trainingScope", "CPU reconstruction prototype only; not image generation")
                .put("generationReady", false).put("items", reports)
            val reportFile = File(filesDir, "zypher-training/image-learning-reports/image-$runId.json").apply { parentFile?.mkdirs() }
            reportFile.writeText(report.toString(2))
            prefs.edit().putString("latest_report_path", reportFile.absolutePath)
                .putString("latest_report", report.toString()).putString("status", status)
                .putString("phase", if (status == "completed") "Bildlernen abgeschlossen" else status)
                .putInt("progress", 100).apply()
            UnifiedAutonomousTrainingCoordinator.updatePhase(this, "Bildlernen abgeschlossen: $processed Bilder verarbeitet")
        } catch (error: Throwable) {
            prefs.edit().putString("status", if (cancelled.get()) "paused" else "failed")
                .putString("last_error", error.message ?: error.javaClass.simpleName).apply()
        } finally {
            cleanupImageTempFiles()
            prefs.edit().putLong("run_finished_elapsed_ms", android.os.SystemClock.elapsedRealtime()).apply()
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
            deletedFiles = files.size
            deletedBytes = files.sumOf { it.length() }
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

    private fun paceCommonsRequests() {
        val waitMs = synchronized(commonsRequestLock) {
            val now = android.os.SystemClock.elapsedRealtime()
            val wait = (lastCommonsRequestElapsed + 1_500L - now).coerceAtLeast(0L)
            lastCommonsRequestElapsed = now + wait
            wait
        }
        if (waitMs > 0L) Thread.sleep(waitMs)
    }

    private fun openCommonsConnection(url: String, connectTimeout: Int, readTimeout: Int): HttpURLConnection {
        var attempt = 0
        while (true) {
            if (cancelled.get()) throw InterruptedException("Commons-Anfrage wegen pausiertem Lernlauf abgebrochen.")
            paceCommonsRequests()
            val connection = (URL(url).openConnection() as HttpURLConnection).apply {
                this.connectTimeout = connectTimeout
                this.readTimeout = readTimeout
                instanceFollowRedirects = true
                setRequestProperty("User-Agent", "ZypherAI/1.38 (Android; public media ingestion; https://github.com/mervaagaogluuu-crypto/Zypher-Ai/issues)")
                setRequestProperty("Api-User-Agent", "ZypherAI/1.38 (Android; public media ingestion; https://github.com/mervaagaogluuu-crypto/Zypher-Ai/issues)")
            }
            activeConnection = connection
            val code = try { connection.responseCode } catch (error: Throwable) {
                if (activeConnection === connection) activeConnection = null
                connection.disconnect()
                throw error
            }
            if (code !in setOf(429, 503)) return connection
            val retryAfter = connection.getHeaderField("Retry-After")?.trim()?.toLongOrNull()
            if (activeConnection === connection) activeConnection = null
            connection.disconnect()
            if (attempt >= 3) throw IllegalStateException("Commons-Katalog HTTP $code nach $attempt Wiederholungen; Quelle wird für diesen Lauf zurückgestellt.")
            val waitSeconds = (retryAfter ?: (2L shl attempt)).coerceIn(2L, 30L)
            Thread.sleep(waitSeconds * 1_000L)
            attempt++
        }
    }

    private fun downloadImage(url: String, target: File, runId: String, maxImageBytes: Long) {
        val connection = openCommonsConnection(url, 8_000, 12_000)
        try {
            val code = connection.responseCode
            if (code !in 200..299) throw IllegalStateException("Bildquelle antwortet mit HTTP $code.")
            val finalHost = connection.url.host.orEmpty().lowercase()
            if (finalHost != "wikimedia.org" && !finalHost.endsWith(".wikimedia.org")) {
                throw IllegalStateException("Bildquelle leitete auf einen nicht freigegebenen Host um.")
            }
            val mime = connection.contentType.orEmpty().substringBefore(';').lowercase()
            if (!mime.startsWith("image/")) throw IllegalStateException("Quelle liefert kein Bild ($mime).")
            val declared = connection.contentLengthLong
            val maxImage = maxImageBytes
            if (declared > maxImage) throw IllegalStateException("Bild überschreitet das Dateilimit von 100 MB.")
            connection.inputStream.use { input ->
                FileOutputStream(target).use { output ->
                    val buffer = ByteArray(32 * 1024)
                    while (true) {
                        if (cancelled.get()) throw InterruptedException("Bilddownload abgebrochen.")
                        val count = input.read(buffer)
                        if (count < 0) break
                        if (target.length() + count > maxImage) throw IllegalStateException("Bild überschreitet das laufzeitabhängige Einzeldatei-Limit von " + (maxImage / (1024L * 1024L)) + " MiB.")
                        if (filesDir.usableSpace < count.toLong() + 64L * 1024L * 1024L) {
                            throw IllegalStateException("Bilddownload pausiert: 64-MB-Speicherreserve bleibt geschützt.")
                        }
                        UnifiedAutonomousTrainingCoordinator.consumeMediaBytes(this, runId, "image", count.toLong())
                        output.write(buffer, 0, count)
                    }
                    output.fd.sync()
                }
            }
            if (target.length() < 128L) throw IllegalStateException("Bilddatei ist leer oder unvollständig.")
        } finally {
            if (activeConnection === connection) activeConnection = null
            connection.disconnect()
        }
    }

    private fun readText(url: String, maxBytes: Int): String {
        val connection = openCommonsConnection(url, 8_000, 12_000)
        try {
            if (connection.responseCode !in 200..299) throw IllegalStateException("Commons-Katalog HTTP ${connection.responseCode}")
            val output = java.io.ByteArrayOutputStream()
            connection.inputStream.use { input ->
                val buffer = ByteArray(16 * 1024)
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    if (output.size() + count > maxBytes) throw IllegalStateException("Commons-Katalogantwort überschreitet das Limit.")
                    output.write(buffer, 0, count)
                }
            }
            return String(output.toByteArray(), Charsets.UTF_8)
        } finally {
            if (activeConnection === connection) activeConnection = null
            connection.disconnect()
        }
    }

    private fun networkAllowed(allowMobile: Boolean): Boolean {
        val manager = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val network = manager.activeNetwork ?: return false
        val caps = manager.getNetworkCapabilities(network) ?: return false
        return caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
            (allowMobile && caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR))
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
        return builder.setContentTitle("Zypher AI · Bildtraining").setContentText(message)
            .setSmallIcon(android.R.drawable.stat_notify_sync).setOngoing(true).build()
    }

    override fun onDestroy() {
        cancelled.set(true)
        activeConnection?.disconnect()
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
        private const val MAX_IMAGE_FILE_BYTES = 100L * 1024L * 1024L
    }
}
