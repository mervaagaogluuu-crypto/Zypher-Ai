package studio.zypher.rendernode

import android.util.AtomicFile
import android.content.Context
import android.app.ActivityManager
import android.os.BatteryManager
import android.os.PowerManager
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.Locale

/**
 * Public-source research and bounded on-device text learning. It never downloads model
 * weights or executes source code. Call discover()/runTimed() from a worker thread.
 */
object ResearchEngine {
    private const val MAX_RESPONSE_BYTES = 1_500_000
    private const val CONNECT_TIMEOUT_MS = 12_000
    private const val READ_TIMEOUT_MS = 18_000
    private val approvedLicenses = setOf(
        "apache-2.0", "mit", "bsd-3-clause", "bsd-2-clause",
        "cc-by-4.0", "cc-by-sa-4.0", "cc0-1.0", "unlicense", "public domain"
    )

    data class Candidate(
        val provider: String,
        val id: String,
        val title: String,
        val url: String,
        val license: String,
        val licenseStatus: String,
        val updatedAt: String,
        val stars: Int,
        val summary: String
    ) {
        fun toJson(): JSONObject = JSONObject()
            .put("provider", provider)
            .put("id", id)
            .put("title", title)
            .put("url", url)
            .put("license", license)
            .put("licenseStatus", licenseStatus)
            .put("updatedAt", updatedAt)
            .put("stars", stars)
            .put("summary", summary)
    }

    data class Report(
        val candidates: List<Candidate>,
        val errors: List<String>,
        val savedFile: File
    ) {
        fun toJson(): JSONObject = JSONObject()
            .put("schemaVersion", 1)
            .put("engine", "Zypher Research Engine")
            .put("mode", "public_source_discovery")
            .put("candidateCount", candidates.size)
            .put("approvedCount", candidates.count { it.licenseStatus == "APPROVED_FOR_REVIEW" })
            .put("reviewRequiredCount", candidates.count { it.licenseStatus == "REVIEW_REQUIRED" })
            .put("errors", JSONArray(errors))
            .put("candidates", JSONArray().apply { candidates.forEach { put(it.toJson()) } })
            .put("savedPath", savedFile.absolutePath)
    }

    fun discover(filesDir: File, maxPerProvider: Int = 20, discoveryCycle: Int = 0): Report {
        val limit = maxPerProvider.coerceIn(1, 30)
        val candidates = mutableListOf<Candidate>()
        val errors = mutableListOf<String>()

        runCatching { discoverGitHub(limit, page = (discoveryCycle % 10) + 1) }
            .onSuccess { candidates += it }
            .onFailure { errors += "GitHub: ${safeError(it)}" }
        runCatching { discoverHuggingFace(limit, sort = if (discoveryCycle % 2 == 0) "lastModified" else "likes") }
            .onSuccess { candidates += it }
            .onFailure { errors += "Hugging Face: ${safeError(it)}" }

        val unique = candidates.distinctBy { "${it.provider}:${it.id}" }
            .sortedWith(compareBy<Candidate> { it.licenseStatus != "APPROVED_FOR_REVIEW" }.thenByDescending { it.stars })
        val directory = File(filesDir, "zypher-research").apply { mkdirs() }
        val destination = File(directory, "research-catalog.json")
        val mergedCatalog = linkedMapOf<String, JSONObject>()
        if (destination.isFile) runCatching {
            val previous = JSONObject(destination.readText(StandardCharsets.UTF_8)).optJSONArray("candidates") ?: JSONArray()
            for (index in 0 until previous.length()) {
                val item = previous.optJSONObject(index) ?: continue
                val key = "${item.optString("provider")}:${item.optString("id")}"
                if (key != ":") mergedCatalog[key] = item
            }
        }
        unique.forEach { candidate ->
            mergedCatalog["${candidate.provider}:${candidate.id}"] = candidate.toJson()
        }
        val atomic = AtomicFile(destination)
        val bytes = JSONObject()
            .put("schemaVersion", 2)
            .put("createdAtEpochMs", System.currentTimeMillis())
            .put("mode", "catalog_with_content_ingestion")
            .put("candidateCount", mergedCatalog.size)
            .put("candidates", JSONArray().apply { mergedCatalog.values.forEach { put(it) } })
            .put("lastScanErrors", JSONArray(errors))
            .toString(2).toByteArray(StandardCharsets.UTF_8)
        var stream: java.io.FileOutputStream? = null
        try {
            stream = atomic.startWrite()
            stream.write(bytes)
            atomic.finishWrite(stream)
        } catch (failure: Throwable) {
            if (stream != null) atomic.failWrite(stream)
            throw failure
        }
        return Report(unique, errors, destination)
    }


    /**
     * Converts the last durable running snapshot into an explicit partial report after
     * an app/process restart. This preserves the most recent cycle if Android killed a run.
     */
    fun recoverInterruptedReports(context: Context, filesDir: File) {
        val manager = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val serviceActive = manager.getRunningServices(Int.MAX_VALUE).any {
            it.service.className == ResearchRunService::class.java.name
        }
        if (serviceActive) return
        val directories = listOf("reports", "night-internal")
        directories.forEach { directoryName ->
            val directory = File(filesDir, "zypher-research/$directoryName")
            directory.listFiles()?.filter { it.isFile && it.name.startsWith("research-") && it.extension == "json" }
                ?.forEach { file ->
                    runCatching {
                        val report = JSONObject(file.readText(StandardCharsets.UTF_8))
                        if (report.optString("status") == "running") {
                            val now = System.currentTimeMillis()
                            val started = report.optLong("runStartedAtEpochMs", now)
                            report.put("status", "interrupted_partial")
                                .put("runEndedAtEpochMs", now)
                                .put("actualElapsedMs", (now - started).coerceAtLeast(0L))
                            val errors = report.optJSONArray("errors") ?: JSONArray()
                            errors.put("Android/Prozessunterbrechung erkannt; letzter dauerhaft gespeicherter Forschungsstand wurde als Teilbericht wiederhergestellt.")
                            report.put("errors", errors)
                            val atomic = AtomicFile(file)
                            var stream: java.io.FileOutputStream? = null
                            try {
                                stream = atomic.startWrite()
                                stream.write(report.toString(2).toByteArray(StandardCharsets.UTF_8))
                                atomic.finishWrite(stream)
                            } catch (failure: Throwable) {
                                if (stream != null) atomic.failWrite(stream)
                                throw failure
                            }
                        }
                    }
                }
        }
    }

    /**
     * Runs bounded, resumable public-source research and weakly-supervised text-model
     * training on-device. It never downloads model weights or executes third-party code.
     * A durable report is written after every discovery cycle and on interruption.
     */
    fun runTimed(
        context: Context,
        filesDir: File,
        durationMs: Long,
        shouldStop: () -> Boolean,
        reportSubdirectory: String = "reports",
        onProgress: (String, Int) -> Unit
    ): JSONObject {
        require(durationMs in 5L * 60_000L..6L * 60L * 60L * 1000L) {
            "Research-Laufzeit muss zwischen 5 Minuten und 6 Stunden liegen."
        }
        val startedWall = System.currentTimeMillis()
        val startedElapsed = android.os.SystemClock.elapsedRealtime()
        val deadline = startedElapsed + durationMs
        val reviewed = linkedMapOf<String, Candidate>()
        val observed = linkedMapOf<String, Candidate>()
        val contentIngestion = linkedMapOf<String, JSONObject>()
        val textLearner = ResearchTextLearner(File(filesDir, "zypher-research/model"))
        var discoveryResultsReceived = 0
        var repeatedObservations = 0
        val errors = linkedSetOf<String>()
        val catalogFile = File(filesDir, "zypher-research/research-catalog.json")
        val pendingCandidates = linkedMapOf<String, Candidate>()
        if (catalogFile.isFile) runCatching {
            val previous = JSONObject(catalogFile.readText(StandardCharsets.UTF_8)).optJSONArray("candidates") ?: JSONArray()
            for (index in 0 until previous.length()) {
                val item = previous.optJSONObject(index) ?: continue
                val candidate = candidateFromJson(item) ?: continue
                pendingCandidates["${candidate.provider}:${candidate.id}"] = candidate
            }
        }
        // A catalog entry is not proof of learning. Keep a separate durable ledger
        // and migrate verified source IDs from existing reports before processing the
        // catalog backlog, so old discoveries are neither lost nor trained twice.
        val knownAtRunStart = pendingCandidates.keys.toSet()
        val learnedSourceIds = linkedSetOf<String>()
        val ledgerFile = File(filesDir, "zypher-research/source-learning-ledger.json")
        if (ledgerFile.isFile) runCatching {
            val ledger = JSONObject(ledgerFile.readText(StandardCharsets.UTF_8)).optJSONArray("learnedSources") ?: JSONArray()
            for (index in 0 until ledger.length()) {
                val item = ledger.optJSONObject(index) ?: continue
                if (item.optString("state") == "CHECKPOINT_VERIFIED") learnedSourceIds += item.optString("sourceId")
            }
        }
        listOf("reports", "night-internal").forEach { folder ->
            File(filesDir, "zypher-research/$folder").listFiles()
                ?.filter { it.isFile && it.name.startsWith("research-") && it.extension == "json" }
                ?.forEach { reportFile ->
                    runCatching {
                        val entries = JSONObject(reportFile.readText(StandardCharsets.UTF_8)).optJSONArray("contentIngestion") ?: JSONArray()
                        for (index in 0 until entries.length()) {
                            val item = entries.optJSONObject(index) ?: continue
                            val sourceId = item.optString("sourceId")
                            if (sourceId.isNotBlank() && item.optString("trainingState") == "TRAINED" &&
                                item.optString("checkpointState") == "CHECKPOINT_VERIFIED" && item.optBoolean("checkpointVerified")) {
                                learnedSourceIds += sourceId
                            }
                        }
                    }
                }
        }
        fun persistLearningLedger(sourceId: String, result: ResearchTextLearner.Result) {
            val existing = runCatching {
                JSONObject(ledgerFile.readText(StandardCharsets.UTF_8)).optJSONArray("learnedSources") ?: JSONArray()
            }.getOrDefault(JSONArray())
            val byId = linkedMapOf<String, JSONObject>()
            for (index in 0 until existing.length()) {
                val item = existing.optJSONObject(index) ?: continue
                val id = item.optString("sourceId")
                if (id.isNotBlank()) byId[id] = item
            }
            byId[sourceId] = JSONObject()
                .put("sourceId", sourceId)
                .put("state", "CHECKPOINT_VERIFIED")
                .put("verifiedAtEpochMs", System.currentTimeMillis())
                .put("checkpointReloadHash", result.reloadHash)
                .put("examplesAccepted", result.acceptedExamples)
                .put("trainingStepsAdded", result.stepsAdded)
            val atomic = AtomicFile(ledgerFile)
            var stream: java.io.FileOutputStream? = null
            try {
                stream = atomic.startWrite()
                stream.write(JSONObject()
                    .put("schemaVersion", 1)
                    .put("learnedSources", JSONArray().apply { byId.values.forEach { put(it) } })
                    .toString(2).toByteArray(StandardCharsets.UTF_8))
                atomic.finishWrite(stream)
            } catch (failure: Throwable) {
                if (stream != null) atomic.failWrite(stream)
                throw failure
            }
        }
        var cycles = 0
        var interrupted = false
        var status = "completed"
        require(reportSubdirectory in setOf("reports", "night-internal")) { "Invalid research report destination" }
        val reportDirectory = File(filesDir, "zypher-research/$reportSubdirectory").apply { mkdirs() }
        val reportFile = File(reportDirectory, "research-$startedWall.json")

        fun persist(finalStatus: String) {
            val candidates = reviewed.values.toList()
            val observedCandidates = observed.values.toList()
            val technical = JSONArray().apply {
                candidates.forEach { candidate ->
                    val text = (candidate.title + " " + candidate.summary).lowercase(Locale.ROOT)
                    val signals = listOf(
                        "diffusion" to listOf("diffusion", "dit", "denoising"),
                        "transformer" to listOf("transformer", "attention", "dit"),
                        "autoregressive" to listOf("autoregressive", "next-token", "next frame"),
                        "latent-space" to listOf("latent", "vae", "autoencoder"),
                        "flow-matching" to listOf("flow matching", "rectified flow"),
                        "temporal-modeling" to listOf("temporal", "motion", "video")
                    ).filter { (_, terms) -> terms.any { text.contains(it) } }.map { it.first }
                    put(JSONObject()
                        .put("sourceId", candidate.id)
                        .put("provider", candidate.provider)
                        .put("technicalSignals", JSONArray(signals))
                        .put("analysisLevel", "public_metadata_heuristic")
                        .put("limitations", "No source-code execution, no weights download, no independent architecture verification."))
                }
            }
            val report = JSONObject()
                .put("schemaVersion", 2)
                .put("engine", "Zypher Research Engine")
                .put("runStartedAtEpochMs", startedWall)
                .put("runEndedAtEpochMs", if (finalStatus == "running") JSONObject.NULL else System.currentTimeMillis())
                .put("actualElapsedMs", android.os.SystemClock.elapsedRealtime() - startedElapsed)
                .put("requestedDurationMs", durationMs)
                .put("status", finalStatus)
                .put("cyclesCompleted", cycles)
                .put("sourcesFound", observedCandidates.size)
                .put("sourcesReviewed", candidates.size)
                .put("sourcesSkippedOrRejected", contentIngestion.values.count { it.optString("state") in setOf("BLOCKED", "SKIPPED", "FAILED") })
                .put("sourcesPreviouslyKnown", knownAtRunStart.size)
                .put("verifiedLearnedSourceIds", JSONArray(learnedSourceIds.sorted()))
                .put("learningLedgerPath", ledgerFile.absolutePath)
                .put("discoveryResultsReceived", discoveryResultsReceived)
                .put("sourcesRepeatedWithinRun", repeatedObservations)
                .put("sourcesRequiringLicenseReview", observedCandidates.count { it.licenseStatus != "APPROVED_FOR_REVIEW" })
                .put("licenseAndProvenance", JSONArray().apply { observedCandidates.forEach { put(it.toJson()) } })
                .put("technicalAnalysis", technical)
                .put("contentIngestion", JSONArray().apply { contentIngestion.values.forEach { put(it) } })
                .put("sourcesContentExtracted", contentIngestion.values.count { it.optString("contentState") == "CONTENT_EXTRACTED" })
                .put("validatedLearningExamples", contentIngestion.values.sumOf { it.optInt("exampleCount", 0) })
                .put("sourcesTrainingBlocked", contentIngestion.values.count { it.optString("trainingState") == "BLOCKED" })
                .put("sourcesLearned", contentIngestion.values.count { it.optString("trainingState") == "TRAINED" && it.optString("checkpointState") == "CHECKPOINT_VERIFIED" && it.optBoolean("checkpointVerified") })
                .put("textModel", JSONObject(textLearner.status()))
                .put("textModelCheckpointVerified", contentIngestion.values.any { it.optString("trainingState") == "TRAINED" } && contentIngestion.values.filter { it.optString("trainingState") == "TRAINED" }.all { it.optString("checkpointState") == "CHECKPOINT_VERIFIED" && it.optBoolean("checkpointVerified") })
                .put("errors", JSONArray(errors.toList()))
                .put("persistence", JSONObject()
                    .put("reportPath", reportFile.absolutePath)
                    .put("catalogPath", File(filesDir, "zypher-research/research-catalog.json").absolutePath)
                    .put("reportSaved", true))
                .put("scopeNote", "Public README/Model-Card content is fetched with strict HTTPS host, timeout and byte limits. Source-attributed weakly-labelled examples train a small on-device multi-label text classifier; its atomic checkpoint is reloaded and SHA-256 verified before a source is counted as learned. This is not a language model or a text-to-video generator. No candidate code or model weights are executed or downloaded.")
            val atomic = AtomicFile(reportFile)
            var stream: java.io.FileOutputStream? = null
            try {
                stream = atomic.startWrite()
                stream.write(report.toString(2).toByteArray(StandardCharsets.UTF_8))
                atomic.finishWrite(stream)
            } catch (failure: Throwable) {
                if (stream != null) atomic.failWrite(stream)
                throw failure
            }
        }

        fun safetyStopReason(): String? {
            if (filesDir.usableSpace < 128L * 1024L * 1024L) return "Weniger als 128 MiB freier Speicher; Forschung zum Schutz der Nutzerdaten gestoppt."
            val manager = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
            val memory = ActivityManager.MemoryInfo().also { manager.getMemoryInfo(it) }
            if (memory.lowMemory || memory.availMem < 192L * 1024L * 1024L) return "Kritischer Arbeitsspeicher; Forschung zum Geräteschutz gestoppt."
            val power = context.getSystemService(Context.POWER_SERVICE) as PowerManager
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q &&
                power.currentThermalStatus >= PowerManager.THERMAL_STATUS_SEVERE) {
                return "Thermalstatus SEVERE oder höher; Forschung zum Geräteschutz gestoppt."
            }
            val batteryIntent = context.registerReceiver(null, android.content.IntentFilter(android.content.Intent.ACTION_BATTERY_CHANGED))
            val level = (context.getSystemService(Context.BATTERY_SERVICE) as BatteryManager)
                .getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
            val state = batteryIntent?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
            val charging = state == BatteryManager.BATTERY_STATUS_CHARGING || state == BatteryManager.BATTERY_STATUS_FULL
            if (level in 0..9 && !charging) return "Akkustand unter 10 %; Forschung zum Geräteschutz gestoppt."
            return null
        }

        try {
            while (!shouldStop() && android.os.SystemClock.elapsedRealtime() < deadline) {
                val safetyReason = safetyStopReason()
                if (safetyReason != null) {
                    status = "stopped_by_safety_guard"
                    errors += safetyReason
                    break
                }
                cycles++
                val result = runCatching { discover(filesDir, 25, discoveryCycle = cycles - 1) }
                result.onSuccess { report ->
                    discoveryResultsReceived += report.candidates.size
                    report.candidates.forEach { candidate ->
                        val key = "${candidate.provider}:${candidate.id}"
                        if (observed.putIfAbsent(key, candidate) != null) repeatedObservations++
                        pendingCandidates[key] = candidate
                    }
                    // Drain the persistent catalog backlog, not only this cycle's
                    // fresh search results. A source is skipped only after a verified
                    // training checkpoint exists, never merely because it was catalogued.
                    pendingCandidates.values.forEach { candidate ->
                        if (shouldStop()) return@forEach
                        val key = "${candidate.provider}:${candidate.id}"
                        if (learnedSourceIds.contains(key) || contentIngestion.containsKey(key) ||
                            candidate.licenseStatus != "APPROVED_FOR_REVIEW" || contentIngestion.size >= 12) return@forEach
                        reviewed[key] = candidate
                        val ingestion = ResearchContentPipeline.extract(candidate.provider, candidate.id, candidate.licenseStatus)
                        if (ingestion.optString("state") == "DATASET_CREATED") {
                            val examples = ingestion.optJSONArray("examples") ?: JSONArray()
                            val training = textLearner.trainSource(key, examples)
                            val stages = ingestion.optJSONArray("stages") ?: JSONArray()
                            stages.put(if (training.verified) "TRAINED" else "FAILED")
                            if (training.verified) stages.put("CHECKPOINT_VERIFIED")
                            ingestion
                                .put("stages", stages)
                                .put("trainingState", if (training.verified) "TRAINED" else "FAILED")
                                .put("checkpointState", if (training.verified) "CHECKPOINT_VERIFIED" else "FAILED")
                                .put("trainingExamplesAccepted", training.acceptedExamples)
                                .put("trainingStepsAdded", training.stepsAdded)
                                .put("changedParameters", training.changedParameters)
                                .put("parameterCount", training.parameterCount)
                                .put("modelHashBefore", training.beforeHash)
                                .put("modelHashAfter", training.afterHash)
                                .put("checkpointReloadHash", training.reloadHash)
                                .put("checkpointBytes", training.checkpointBytes)
                                .put("checkpointVerified", training.verified)
                                .put("trainingReason", if (training.verified) "Validierte Beispiele haben Modellparameter verändert; atomarer Checkpoint wurde neu geladen und SHA-256 stimmt überein." else "Keine verifizierte Parameteränderung oder Checkpoint-Wiederladung; Quelle wird nicht als gelernt gezählt.")
                            ingestion.put("state", if (training.verified) "CHECKPOINT_VERIFIED" else "FAILED")
                            if (training.verified) {
                                learnedSourceIds += key
                                persistLearningLedger(key, training)
                            }
                        }
                        contentIngestion[key] = ingestion
                    }
                    errors.addAll(report.errors)
                }.onFailure { errors += safeError(it) }
                val elapsed = android.os.SystemClock.elapsedRealtime() - startedElapsed
                val percent = (elapsed * 100L / durationMs).toInt().coerceIn(0, 99)
                val remaining = (durationMs - elapsed).coerceAtLeast(0L) / 1000L
                onProgress("Forschungszyklus $cycles · ${reviewed.size} Quellen geprüft · noch ${remaining / 60} Min. ${remaining % 60} Sek.", percent)
                persist("running")
                if (elapsed < durationMs && !shouldStop()) {
                    try {
                        Thread.sleep(minOf(30_000L, durationMs - elapsed))
                    } catch (_: InterruptedException) {
                        interrupted = true
                        status = "interrupted_partial"
                        break
                    }
                }
            }
            if (shouldStop()) status = "stopped_partial"
            else if (interrupted) status = "interrupted_partial"
            else if (android.os.SystemClock.elapsedRealtime() >= deadline) status = "completed"
        } catch (error: Throwable) {
            status = "failed_partial"
            errors += safeError(error)
        } finally {
            persist(status)
            onProgress("Forschung $status · ${reviewed.size} Quellen · Bericht gespeichert", 100)
        }
        return JSONObject(reportFile.readText(StandardCharsets.UTF_8))
    }

    private fun candidateFromJson(item: JSONObject): Candidate? {
        val provider = item.optString("provider")
        val id = item.optString("id")
        if (provider !in setOf("github", "huggingface") || id.isBlank()) return null
        return Candidate(
            provider = provider,
            id = id,
            title = item.optString("title"),
            url = item.optString("url"),
            license = item.optString("license"),
            licenseStatus = item.optString("licenseStatus", "REVIEW_REQUIRED"),
            updatedAt = item.optString("updatedAt"),
            stars = item.optInt("stars"),
            summary = item.optString("summary")
        )
    }

    private fun discoverGitHub(limit: Int, page: Int): List<Candidate> {
        val query = URLEncoder.encode("video generation diffusion transformer", "UTF-8")
        val json = JSONObject(get("https://api.github.com/search/repositories?q=$query&sort=updated&per_page=$limit&page=$page",
            "application/vnd.github+json"))
        val items = json.optJSONArray("items") ?: JSONArray()
        return (0 until items.length()).mapNotNull { index ->
            val item = items.optJSONObject(index) ?: return@mapNotNull null
            val license = item.optJSONObject("license")?.optString("spdx_id", "").orEmpty()
            Candidate(
                provider = "github",
                id = item.optString("full_name"),
                title = item.optString("full_name"),
                url = item.optString("html_url"),
                license = license,
                licenseStatus = licenseStatus(license),
                updatedAt = item.optString("updated_at"),
                stars = item.optInt("stargazers_count"),
                summary = item.optString("description").take(500)
            ).takeIf { it.id.isNotBlank() && isHttpsGitHubUrl(it.url) }
        }
    }

    private fun discoverHuggingFace(limit: Int, sort: String): List<Candidate> {
        val json = JSONArray(get("https://huggingface.co/api/models?pipeline_tag=text-to-video&sort=$sort&direction=-1&limit=$limit"))
        return (0 until json.length()).mapNotNull { index ->
            val item = json.optJSONObject(index) ?: return@mapNotNull null
            val id = item.optString("id")
            val card = item.optJSONObject("cardData")
            val licenseValue = card?.opt("license")
            val license = when (licenseValue) {
                is String -> licenseValue
                is JSONArray -> (0 until licenseValue.length()).joinToString(",") { licenseValue.optString(it) }
                else -> ""
            }
            Candidate(
                provider = "huggingface",
                id = id,
                title = id,
                url = "https://huggingface.co/$id",
                license = license,
                licenseStatus = licenseStatus(license),
                updatedAt = item.optString("lastModified"),
                stars = item.optInt("likes"),
                summary = card?.optString("description", "").orEmpty().take(500)
            ).takeIf { id.isNotBlank() }
        }
    }

    private fun get(address: String, accept: String = "application/json"): String {
        val url = URL(address)
        require(url.protocol == "https") { "Only HTTPS sources are allowed" }
        require(url.host == "api.github.com" || url.host == "huggingface.co") { "Source host is not allowlisted" }
        val connection = (url.openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = CONNECT_TIMEOUT_MS
            readTimeout = READ_TIMEOUT_MS
            setRequestProperty("Accept", accept)
            setRequestProperty("User-Agent", "Zypher-AI-Research/1.0")
            setRequestProperty("Accept-Encoding", "identity")
            instanceFollowRedirects = false
        }
        try {
            val status = connection.responseCode
            if (status !in 200..299) throw IllegalStateException("HTTP $status")
            val declared = connection.contentLengthLong
            if (declared > MAX_RESPONSE_BYTES) throw IllegalStateException("Response exceeds size limit")
            val output = ByteArrayOutputStream()
            connection.inputStream.use { input ->
                val buffer = ByteArray(8192)
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    if (output.size() + count > MAX_RESPONSE_BYTES) {
                        throw IllegalStateException("Response exceeds size limit")
                    }
                    output.write(buffer, 0, count)
                }
            }
            return output.toString("UTF-8")
        } finally {
            connection.disconnect()
        }
    }

    private fun licenseStatus(value: String): String {
        val normalized = value.trim().lowercase(Locale.ROOT)
        return if (normalized in approvedLicenses) "APPROVED_FOR_REVIEW" else "REVIEW_REQUIRED"
    }

    private fun isHttpsGitHubUrl(value: String): Boolean =
        runCatching { URL(value).let { it.protocol == "https" && it.host == "github.com" } }.getOrDefault(false)

    private fun safeError(error: Throwable): String =
        (error.message ?: error.javaClass.simpleName).replace(Regex("[\\r\\n]+"), " ").take(180)
}
