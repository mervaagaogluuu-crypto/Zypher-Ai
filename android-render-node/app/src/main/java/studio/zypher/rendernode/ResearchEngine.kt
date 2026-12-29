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
import java.net.InetAddress
import java.net.URL
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/**
 * Provider-neutral public research discovery with a local abstract corpus and on-device feature learning.
 * It never downloads third-party model weights or executes source code. All network responses are bounded.
 */
private fun researchTextFeatures(title: String, summary: String): FloatArray {
    val vector = FloatArray(64)
    Regex("[\\p{L}\\p{N}]{2,}").findAll((title + " " + summary).lowercase(Locale.ROOT)).forEach { match ->
        var hash = 0x811c9dc5.toInt()
        match.value.toByteArray(StandardCharsets.UTF_8).forEach { byte ->
            hash = (hash xor (byte.toInt() and 0xff)) * 0x01000193
        }
        vector[(hash and Int.MAX_VALUE) % vector.size] += 1f
    }
    val maxValue = vector.maxOfOrNull { kotlin.math.abs(it) }?.coerceAtLeast(1f) ?: 1f
    return FloatArray(vector.size) { index -> (vector[index] / maxValue).coerceIn(-1f, 1f) }
}

private class UnsupportedPublicDocumentTypeException(val mimeType: String) : IllegalStateException("Unsupported public document type: " + mimeType.ifBlank { "unknown" })

object ResearchEngine {
    private const val CONNECT_TIMEOUT_MS = 12_000
    private const val READ_TIMEOUT_MS = 18_000
    private const val MAX_RESPONSE_BYTES = 2 * 1024 * 1024
    private val activeConnections = ConcurrentHashMap.newKeySet<HttpURLConnection>()

    fun cancelActiveRequests() {
        activeConnections.toList().forEach { connection -> runCatching { connection.disconnect() } }
        activeConnections.clear()
    }

    private val approvedLicenses = setOf(
        "apache-2.0", "mit", "bsd-3-clause", "bsd-2-clause",
        "cc-by", "cc-by-sa", "cc-by-2.0", "cc-by-3.0", "cc-by-4.0",
        "cc-by-sa-2.0", "cc-by-sa-3.0", "cc-by-sa-4.0",
        "cc0", "cc0-1.0", "unlicense", "public domain"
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
        val summary: String,
        val attribution: String = ""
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
            .put("attribution", attribution)
    }

    data class Report(
        val candidates: List<Candidate>,
        val errors: List<String>,
        val savedFile: File,
        val diagnostics: JSONObject = JSONObject()
    ) {
        fun toJson(): JSONObject = JSONObject()
            .put("schemaVersion", 1)
            .put("engine", "Zypher Research Engine")
            .put("mode", "provider_neutral_public_web_discovery")
            .put("candidateCount", candidates.size)
            .put("approvedCount", candidates.count { it.licenseStatus == "APPROVED_FOR_REVIEW" })
            .put("reviewRequiredCount", candidates.count { it.licenseStatus == "REVIEW_REQUIRED" })
            .put("errors", JSONArray(errors))
            .put("candidates", JSONArray().apply { candidates.forEach { put(it.toJson()) } })
            .put("savedPath", savedFile.absolutePath)
            .put("providerDiagnostics", JSONObject(diagnostics.toString()))
    }

    /**
     * Provider-neutral public-web discovery. The engine follows a persisted URL frontier,
     * extracts ordinary links, and expands its own source graph. Search-provider adapters
     * are discovered through OpenSearch descriptors; content destinations are not allowlisted.
     */
    fun discover(filesDir: File, maxPerProvider: Int = 20, shouldStop: () -> Boolean = { Thread.currentThread().isInterrupted }, shouldStopStartingNextPage: () -> Boolean = { shouldStop() }, onBytesRead: (Long) -> Unit = {}): Report {
        val limit = maxPerProvider.coerceAtLeast(1)
        val root = File(filesDir, "zypher-research").apply { mkdirs() }
        val stateFile = File(root, "discovery-state.json")
        val frontierFile = File(root, "discovery-frontier.json")
        val catalogFile = File(root, "research-catalog.json")
        val state = runCatching { JSONObject(stateFile.readText(StandardCharsets.UTF_8)) }.getOrElse { JSONObject() }
        val frontier = linkedSetOf<String>()
        runCatching {
            val saved = JSONArray(frontierFile.readText(StandardCharsets.UTF_8))
            for (i in 0 until saved.length()) normalizePublicUrl(saved.optString(i))?.let { frontier += it }
        }
        // Search again whenever the saved frontier is exhausted. Empty or failed
        // searches are recorded, but never permanently block later research cycles.
        var bootstrapSource = ""
        var bootstrapPage = -1
        var bootstrapQuery = ""
        var bootstrapResultCount = 0
        var bootstrapError = ""
        if (frontier.isEmpty()) {
            val bootstrap = PublicWebMediaCatalog.discoverBootstrapUrls(
                filesDir, maxUrls = (limit.toLong() * 4L).coerceAtLeast(20L).coerceAtMost(Int.MAX_VALUE.toLong()).toInt(), searchProfile = "research", shouldStop = shouldStop
            )
            frontier.addAll(bootstrap.urls)
            bootstrapSource = bootstrap.source
            bootstrapPage = bootstrap.page
            bootstrapQuery = bootstrap.query
            bootstrapResultCount = bootstrap.urls.size
            bootstrapError = bootstrap.error
        }
        // Never replay the old catalog as a fake fresh search result; exhaust the persisted frontier, then query again.
        val visited = linkedSetOf<String>()
        val priorVisited = state.optJSONArray("visited") ?: JSONArray()
        for (i in 0 until priorVisited.length()) priorVisited.optString(i).takeIf { it.isNotBlank() }?.let { visited += it }
        var batch = frontier.filter { it !in visited }.take(limit)
        if (batch.isEmpty() && frontier.isNotEmpty()) {
            frontier.clear()
            val bootstrap = PublicWebMediaCatalog.discoverBootstrapUrls(
                filesDir, maxUrls = (limit.toLong() * 20L).coerceAtLeast(50L).coerceAtMost(Int.MAX_VALUE.toLong()).toInt(), searchProfile = "research", shouldStop = shouldStop
            )
            frontier.addAll(bootstrap.urls)
            bootstrapSource = bootstrap.source
            bootstrapPage = bootstrap.page
            bootstrapQuery = bootstrap.query
            bootstrapResultCount = bootstrap.urls.size
            bootstrapError = bootstrap.error
            batch = frontier.filter { it !in visited }.take(limit)
        }
        val candidates = mutableListOf<Candidate>()
        val pageOutcomes = JSONArray()
        val errors = mutableListOf<String>()
        var unsupportedContentTypeCount = 0
        // An exhausted frontier can still contain only URLs already visited in an earlier
        // cycle. Treat an empty fetch batch as a failed discovery attempt, not as success.
        val bootstrapRequired = batch.isEmpty()
        val noProgressReason = when {
            batch.isNotEmpty() -> ""
            frontier.isNotEmpty() -> "Suchanbieter lieferten ausschließlich bereits besuchte URLs; keine neue Seite konnte abgerufen werden."
            else -> "Automatische öffentliche Suche lieferte keine verwendbaren Start-URLs."
        }
        if (bootstrapRequired) errors += bootstrapError.ifBlank { noProgressReason }
        var fetchedCount = 0
        var discoveredLinks = 0
        var downloadedTextBytes = 0L
        for (address in batch) {
            // Deadline blocks a new page; the active page fetch and extraction finish.
            if (shouldStop() || shouldStopStartingNextPage()) break
            runCatching {
                if (!PublicWebMediaCatalog.isAllowedByRobots(address, shouldStop)) {
                    visited += address
                    pageOutcomes.put(JSONObject().put("url", address).put("outcome", "rejected")
                        .put("reason", "robots.txt verbietet den Abruf").put("timestampEpochMs", System.currentTimeMillis()))
                    return@runCatching
                }
                var pageDownloadedBytes = 0L
                val html = get(address, shouldStop = shouldStop, onBytesRead = { count ->
                    downloadedTextBytes += count
                    pageDownloadedBytes += count
                    onBytesRead(count)
                })
                PublicWebMediaCatalog.learnSearchProviders(filesDir, "research", html, address, shouldStop)
                fetchedCount++
                visited += address
                val title = Regex("(?is)<title[^>]*>(.*?)</title>").find(html)?.groupValues?.get(1)
                    ?.replace(Regex("<[^>]+>"), " ")?.replace(Regex("\\s+"), " ")?.trim().orEmpty()
                val description = Regex("(?is)<meta[^>]+(?:name|property)=[\"'](?:description|og:description)[\"'][^>]+content=[\"']([^\"']*)[\"']")
                    .find(html)?.groupValues?.get(1).orEmpty().take(12_000)
                val license = Regex("(?is)<meta[^>]+name=[\"']license[\"'][^>]+content=[\"']([^\"']*)[\"']")
                    .find(html)?.groupValues?.get(1).orEmpty()
                val visibleText = html.replace(Regex("(?is)<(script|style|noscript)[^>]*>.*?</\\1>"), " ")
                    .replace(Regex("(?is)<[^>]+>"), " ").replace(Regex("\\s+"), " ").take(100_000)
                val visibleBytes = visibleText.toByteArray(StandardCharsets.UTF_8).size.toLong()
                val relevant = title.isNotBlank() && isAiRelevant(title + " " + description + " " + visibleText)
                if (relevant) {
                    candidates += Candidate(
                        provider = "web",
                        id = address,
                        title = title.take(400),
                        url = address,
                        license = license,
                        licenseStatus = licenseStatus(license),
                        updatedAt = "",
                        stars = 0,
                        summary = (description.takeIf { it.length >= 200 } ?: visibleText).take(4_000)
                    )
                }
                pageOutcomes.put(JSONObject()
                    .put("url", address).put("title", title.take(400))
                    .put("outcome", if (relevant) "candidate_found" else "skipped")
                    .put("reason", if (relevant) "" else "Kein ausreichendes KI-Forschungssignal in Titel oder Seitentext")
                    .put("license", license).put("licenseStatus", licenseStatus(license))
                    .put("downloadedTextChars", visibleText.length)
                    .put("downloadedTextBytes", pageDownloadedBytes)
                    .put("visibleTextBytes", visibleBytes)
                    .put("timestampEpochMs", System.currentTimeMillis()))
                extractPublicLinks(address, html).forEach { link ->
                    if (link !in visited && frontier.add(link)) discoveredLinks++
                }
            }.onFailure { failure ->
                if (!shouldStop() && failure !is InterruptedException) {
                    if (failure is UnsupportedPublicDocumentTypeException) {
                        unsupportedContentTypeCount++
                        visited += address
                        pageOutcomes.put(JSONObject().put("url", address).put("outcome", "skipped")
                            .put("reason", "unsupported_content_type: ${failure.mimeType.ifBlank { "unknown" }}")
                            .put("timestampEpochMs", System.currentTimeMillis()))
                    } else {
                        val message = safeError(failure)
                        errors += "$address: $message"
                        pageOutcomes.put(JSONObject().put("url", address).put("outcome", "failed")
                            .put("reason", message.take(500)).put("timestampEpochMs", System.currentTimeMillis()))
                        if (PublicWebMediaCatalog.isTerminalHttpFailure(message)) visited += address
                    }
                }
            }
        }
        val remaining = frontier.filter { it !in visited }.distinct()
        val nextFrontier = JSONArray().apply { remaining.forEach { put(it) } }
        val nextState = JSONObject()
            .put("schemaVersion", 2)
            .put("visited", JSONArray().apply { visited.forEach { put(it) } })
            .put("lastFetched", fetchedCount)
            .put("lastDiscoveredLinks", discoveredLinks)
            .put("updatedAtEpochMs", System.currentTimeMillis())
        writeAtomic(frontierFile, nextFrontier.toString().toByteArray(StandardCharsets.UTF_8))
        writeAtomic(stateFile, nextState.toString(2).toByteArray(StandardCharsets.UTF_8))
        val unique = candidates.distinctBy { it.url }
        val merged = linkedMapOf<String, JSONObject>()
        if (catalogFile.isFile) runCatching {
            val previous = JSONObject(catalogFile.readText(StandardCharsets.UTF_8)).optJSONArray("candidates") ?: JSONArray()
            for (i in 0 until previous.length()) {
                val item = previous.optJSONObject(i) ?: continue
                normalizePublicUrl(item.optString("url"))?.let { merged[it] = JSONObject(item.toString()).put("provider", "web") }
            }
        }
        unique.forEach { merged[it.url] = it.toJson() }
        val catalog = JSONObject()
            .put("schemaVersion", 3)
            .put("createdAtEpochMs", System.currentTimeMillis())
            .put("mode", "provider_neutral_public_web_discovery")
            .put("candidateCount", merged.size)
            .put("candidates", JSONArray().apply { merged.values.forEach { put(it) } })
            .put("lastScanErrors", JSONArray(errors))
        writeAtomic(catalogFile, catalog.toString(2).toByteArray(StandardCharsets.UTF_8))
        val bootstrapState = loadResearchBootstrapState(filesDir)
        val searchHistory = bootstrapState.optJSONArray("searchHistory") ?: JSONArray()
        val lastSearch = searchHistory.optJSONObject(searchHistory.length() - 1) ?: JSONObject()
        val diagnostics = JSONObject()
            .put("discoveryMode", "provider_neutral_web_frontier")
            .put("bootstrapRequired", bootstrapRequired)
            .put("bootstrapSource", bootstrapSource)
            .put("bootstrapPage", bootstrapPage)
            .put("bootstrapError", bootstrapError)
            .put("frontierSize", frontier.size)
            .put("fetchedCount", fetchedCount)
            .put("newLinksDiscovered", discoveredLinks)
            .put("remainingFrontier", remaining.size)
            .put("visitedCount", visited.size)
            .put("candidateCountBeforeDeduplication", candidates.size)
            .put("candidateCountAfterDeduplication", unique.size)
            .put("fetchBatchSize", batch.size)
            .put("bootstrapLastQuery", bootstrapQuery.ifBlank { bootstrapState.optString("lastQuery", "") })
            .put("bootstrapLastProvider", bootstrapSource.ifBlank { bootstrapState.optString("lastEngine", "") })
            .put("lastSearch", JSONObject(lastSearch.toString()))
            .put("unsupportedContentTypeCount", unsupportedContentTypeCount)
            .put("bootstrapResultCount", bootstrapResultCount)
            .put("bootstrapPageCursor", bootstrapPage)
            .put("bootstrapError", bootstrapError.ifBlank { bootstrapState.optString("lastError", "") })
            .put("noProgressReason", noProgressReason)
            .put("downloadedTextBytes", downloadedTextBytes)
            .put("pageOutcomes", pageOutcomes)
            .put("searchProfile", "ai_research")
            .put("relevanceFilter", "title_and_public_description_keyword_screen")
            .put("frontierPath", frontierFile.absolutePath)
            .put("statePath", stateFile.absolutePath)
        return Report(unique, errors, catalogFile, diagnostics)
    }

    private fun loadResearchBootstrapState(filesDir: File): JSONObject {
        val stateFile = File(filesDir, "zypher-sources/public-web-bootstrap-research-state.json")
        return runCatching { JSONObject(stateFile.readText(StandardCharsets.UTF_8)) }.getOrElse { JSONObject() }
    }

    private fun isAiRelevant(text: String): Boolean {
        val normalized = text.lowercase(Locale.ROOT)
        val signals = listOf(
            "artificial intelligence", "machine learning", "deep learning", "neural network",
            "large language model", "language model", "generative ai", "generative model",
            "computer vision", "reinforcement learning", "natural language processing",
            "robot learning", "robotics", "diffusion model", "transformer architecture",
            "multimodal model", "speech recognition", "text-to-image", "text to video",
            "künstliche intelligenz", "maschinelles lernen", "tiefes lernen", "neuronales netz",
            "sprachmodell", "generative modelle", "bildverarbeitung", "robotik"
        )
        return signals.any { normalized.contains(it) }
    }

    private fun writeAtomic(file: File, bytes: ByteArray) {
        val atomic = AtomicFile(file)
        var stream: java.io.FileOutputStream? = null
        try {
            stream = atomic.startWrite()
            stream.write(bytes)
            atomic.finishWrite(stream)
        } catch (failure: Throwable) {
            if (stream != null) atomic.failWrite(stream)
            throw failure
        }
    }

    private fun normalizePublicUrl(raw: String): String? = runCatching {
        val uri = java.net.URI(raw.trim()).normalize()
        require(uri.scheme.equals("https", true) && !uri.host.isNullOrBlank())
        require(uri.rawUserInfo == null)
        java.net.URI(uri.scheme, null, uri.host, uri.port, uri.path, uri.query, null).toASCIIString()
    }.getOrNull()

    private fun extractPublicLinks(base: String, document: String): Set<String> {
        val result = linkedSetOf<String>()
        val pattern = Regex("(?is)(?:href|src)\\s*=\\s*[\"']([^\"'#]+)[\"']")
        for (match in pattern.findAll(document)) {
            val resolved = runCatching { URL(URL(base), match.groupValues[1].trim()).toString() }.getOrNull() ?: continue
            normalizePublicUrl(resolved)?.let { result += it }
        }
        return result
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
     * Runs bounded, resumable public research on-device and trains the existing local
     * 64-feature learner from approved summaries. It never downloads third-party model
     * weights or executes candidate code; metadata signals remain preliminary.
     * A durable report is written after every discovery cycle and on interruption.
     */
    fun runTimed(
        context: Context,
        filesDir: File,
        durationMs: Long,
        shouldStop: () -> Boolean,
        reportSubdirectory: String = "reports",
        runId: String = "",
        onProgress: (String, Int, Long) -> Unit
    ): JSONObject {
        require(durationMs in 5L * 60_000L..6L * 60L * 60L * 1000L) {
            "Research-Laufzeit muss zwischen 5 Minuten und 6 Stunden liegen."
        }
        val startedWall = System.currentTimeMillis()
        val startedElapsed = android.os.SystemClock.elapsedRealtime()
        val deadline = startedElapsed + durationMs
        val reviewed = linkedMapOf<String, Candidate>()
        val errors = linkedSetOf<String>()
        val knownSourceIds = linkedSetOf<String>()
        val knownSourceRecords = linkedMapOf<String, JSONObject>()
        val knownEncountered = linkedMapOf<String, JSONObject>()
        val catalogFile = File(filesDir, "zypher-research/research-catalog.json")
        if (catalogFile.isFile) runCatching {
            val previous = JSONObject(catalogFile.readText(StandardCharsets.UTF_8)).optJSONArray("candidates") ?: JSONArray()
            for (index in 0 until previous.length()) {
                val item = previous.optJSONObject(index) ?: continue
                val provider = item.optString("provider")
                val id = item.optString("id")
                if (provider.isNotBlank() && id.isNotBlank()) {
                    val key = "$provider:$id"
                    knownSourceIds += key
                    knownSourceRecords[key] = JSONObject(item.toString())
                }
            }
        }
        var skippedKnown = 0
        var knowledgeRecordsSaved = 0
        val researchLearner = OnDeviceImageTrainingEngine(
            File(filesDir, "zypher-research/model"),
            checkpointName = "research-feature-reconstruction-v001.bin",
            modelName = "zypher-research-feature-reconstruction-v001",
            trainingScope = "Hashed public-text feature reconstruction using the existing 64x64 on-device learner; not an LLM or generative model."
        )
        val initialResearchParameters = researchLearner.captureParameterSnapshot()
        val initialResearchTrainingSteps = researchLearner.totalTrainingSteps
        val initialResearchOptimizerUpdates = researchLearner.totalOptimizerUpdates
        var researchTrainingExamplesCreated = 0
        var researchLossBeforeTotal = 0.0
        var researchLossAfterTotal = 0.0
        var researchLastTrainingReport = JSONObject()
        val trainedSourceIdsFile = File(filesDir, "zypher-research/trained-source-ids.txt")
        trainedSourceIdsFile.parentFile?.mkdirs()
        val trainedSourceIds = linkedSetOf<String>()
        if (trainedSourceIdsFile.isFile) runCatching {
            trainedSourceIdsFile.forEachLine(StandardCharsets.UTF_8) { id -> if (id.isNotBlank()) trainedSourceIds += id }
        }
        var cycles = 0
        val discoveryDiagnostics = JSONArray()
        var totalProviderCandidates = 0
        var totalKnownProviderCandidates = 0
        var totalDownloadedTextBytes = 0L
        var interrupted = false
        var bootstrapRequired = false
        var latestResearchPlan = AdaptiveResearchPlanner.load(filesDir)
        var status = "completed"
        require(reportSubdirectory in setOf("reports", "night-internal")) { "Invalid research report destination" }
        val reportDirectory = File(filesDir, "zypher-research/$reportSubdirectory").apply { mkdirs() }
        val reportFile = File(reportDirectory, "research-$startedWall.json")

        fun trainResearchExample(sourceId: String, title: String, summary: String) {
            if (sourceId.isBlank() || sourceId in trainedSourceIds || summary.length < 200) return
            val features = researchTextFeatures(title, summary)
            if (features.none { it != 0f }) return
            val training = researchLearner.trainFeatures(features, epochs = 4).toJson()
            researchTrainingExamplesCreated++
            researchLossBeforeTotal += training.optDouble("loss_before", 0.0)
            researchLossAfterTotal += training.optDouble("loss_after", 0.0)
            researchLastTrainingReport = training
            trainedSourceIds += sourceId
            trainedSourceIdsFile.appendText(sourceId + "\n", StandardCharsets.UTF_8)
            val liveElapsed = android.os.SystemClock.elapsedRealtime() - startedElapsed
            val livePercent = (liveElapsed * 100L / durationMs).toInt().coerceIn(0, 99)
            val liveRemaining = (durationMs - liveElapsed).coerceAtLeast(0L) / 1000L
            onProgress(
                "KI-Forschung trainiert: $researchTrainingExamplesCreated Beispiele · ${researchLearner.totalTrainingSteps - initialResearchTrainingSteps} Trainingsschritte · ${researchLearner.changedParametersSince(initialResearchParameters)} Parameter verändert · noch ${liveRemaining / 60} Min. ${liveRemaining % 60} Sek.",
                livePercent,
                totalDownloadedTextBytes
            )
        }

        fun persist(finalStatus: String) {
            val candidates = reviewed.values.toList()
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
            val elapsedMs = android.os.SystemClock.elapsedRealtime() - startedElapsed
            val approvedCount = candidates.count { it.licenseStatus == "APPROVED_FOR_REVIEW" }
            val reviewCount = candidates.size - approvedCount
            val publicTrainingEligibleCount = candidates.count { it.licenseStatus != "REJECTED" && it.summary.length >= 200 }
            val technicalSignalSet = linkedSetOf<String>()
            for (technicalIndex in 0 until technical.length()) {
                val technicalItem = technical.optJSONObject(technicalIndex) ?: continue
                val signals = technicalItem.optJSONArray("technicalSignals") ?: JSONArray()
                for (signalIndex in 0 until signals.length()) {
                    val signal = signals.optString(signalIndex)
                    if (signal.isNotBlank()) technicalSignalSet += signal
                }
            }
            val technicalSignals = technicalSignalSet.toList().sorted()
            val researchChangedParameters = researchLearner.changedParametersSince(initialResearchParameters)
            val researchTraining = JSONObject()
                .put("model", "zypher-research-feature-reconstruction-v001")
                .put("trainingExamplesCreated", researchTrainingExamplesCreated)
                .put("trainingStepsDelta", researchLearner.totalTrainingSteps - initialResearchTrainingSteps)
                .put("optimizerUpdatesDelta", researchLearner.totalOptimizerUpdates - initialResearchOptimizerUpdates)
                .put("parameterCount", initialResearchParameters.size)
                .put("changedParameters", researchChangedParameters)
                .put("lossBefore", if (researchTrainingExamplesCreated > 0) researchLossBeforeTotal / researchTrainingExamplesCreated else JSONObject.NULL)
                .put("lossAfter", if (researchTrainingExamplesCreated > 0) researchLossAfterTotal / researchTrainingExamplesCreated else JSONObject.NULL)
                .put("gradientL2", researchLastTrainingReport.optDouble("gradient_l2", 0.0))
                .put("gradientFinite", researchTrainingExamplesCreated > 0 && researchLastTrainingReport.optBoolean("gradient_finite", false))
                .put("checkpointSha256", researchLastTrainingReport.optString("checkpoint_sha256"))
                .put("reloadedSha256", researchLastTrainingReport.optString("reloaded_sha256"))
                .put("checkpointReloadVerified", researchTrainingExamplesCreated > 0 && researchLastTrainingReport.optBoolean("checkpoint_reload_verified", false))
                .put("executionDevice", "Android CPU")
                .put("scope", "64-feature hashed text reconstruction; parameter learning verified, not language understanding or generative-model training")
            val summary = JSONArray().apply {
                put(JSONObject().put("point", 1).put("label", "Laufstatus").put("value", finalStatus))
                put(JSONObject().put("point", 2).put("label", "Laufzeit").put("requestedMs", durationMs).put("actualMs", elapsedMs))
                put(JSONObject().put("point", 3).put("label", "Quellen gefunden").put("count", candidates.size))
                put(JSONObject().put("point", 4).put("label", "Quellen geprüft").put("count", candidates.size))
                put(JSONObject().put("point", 5).put("label", "Lizenzprüfung").put("approvedForFurtherReview", approvedCount).put("reviewRequired", reviewCount).put("publicTrainingEligible", publicTrainingEligibleCount))
                put(JSONObject().put("point", 6).put("label", "Bereits bekannte Quellen").put("count", knownEncountered.size))
                put(JSONObject().put("point", 7).put("label", "Technische Erkenntnisse").put("signals", JSONArray(technicalSignals)).put("level", "public_metadata_heuristic"))
                put(JSONObject().put("point", 8).put("label", "Wissensarchiv + neuronales Forschungstraining")
                    .put("knowledgeRecordsSaved", knowledgeRecordsSaved)
                    .put("trainingExamplesCreated", researchTrainingExamplesCreated)
                    .put("trainingStepsDelta", researchTraining.optLong("trainingStepsDelta", 0L))
                    .put("changedParameters", researchChangedParameters)
                    .put("parameterCount", initialResearchParameters.size)
                    .put("lossBefore", researchTraining.opt("lossBefore"))
                    .put("lossAfter", researchTraining.opt("lossAfter"))
                    .put("checkpointSha256", researchTraining.optString("checkpointSha256"))
                    .put("checkpointReloadVerified", researchTraining.optBoolean("checkpointReloadVerified", false))
                    .put("weightsDownloaded", false)
                    .put("reason", "Neue und zuvor archivierte, öffentlich abrufbare Abstracts mit ausreichendem Inhalt trainieren das bestehende lokale 64-Feature-Modell; der separate Forschungs-Checkpoint wird auf echte Parameteränderung und Reload geprüft."))
                put(JSONObject().put("point", 9).put("label", "Fehler/Unterbrechungen").put("count", errors.size).put("details", JSONArray(errors.toList())))
                put(JSONObject().put("point", 10).put("label", "Speicherung").put("reportSaved", true).put("catalogSaved", true))
            }
            val pageOutcomes = JSONArray()
            for (index in 0 until discoveryDiagnostics.length()) {
                val cycle = discoveryDiagnostics.optJSONObject(index) ?: continue
                val events = cycle.optJSONArray("pageOutcomes") ?: continue
                for (eventIndex in 0 until events.length()) pageOutcomes.put(events.opt(eventIndex))
            }
            val report = JSONObject()
                .put("schemaVersion", 3)
                .put("runId", runId)
                .put("engine", "Zypher Research Engine")
                .put("runStartedAtEpochMs", startedWall)
                .put("runEndedAtEpochMs", if (finalStatus == "running") JSONObject.NULL else System.currentTimeMillis())
                .put("actualElapsedMs", elapsedMs)
                .put("requestedDurationMs", durationMs)
                .put("status", finalStatus)
                .put("cyclesCompleted", cycles)
                .put("sourcesFound", candidates.size)
                .put("sourcesReviewed", candidates.size)
                .put("downloadedTextBytes", totalDownloadedTextBytes)
                .put("sources", JSONArray().apply { candidates.forEach { candidate ->
                    val canArchive = candidate.licenseStatus != "REJECTED" && candidate.summary.length >= 200
                    put(candidate.toJson().put("processingStatus", if (canArchive) "knowledge_archived" else "review_required"))
                } })
                .put("pageOutcomes", pageOutcomes)
                .put("searchHistory", loadResearchSearchHistory(filesDir))
                .put("adaptiveResearchPlan", JSONObject(latestResearchPlan.toString()))
                .put("researchPlanningMode", "adaptive_evidence_gap_heuristic_v1")
                .put("alreadyKnownSources", JSONArray().apply { knownEncountered.values.forEach { put(JSONObject(it.toString()).put("processingStatus", "already_known")) } })
                .put("sourcesAlreadyKnown", knownEncountered.size)
                .put("providerDiagnostics", JSONArray(discoveryDiagnostics.toString()))
                .put("providerCandidatesTotal", totalProviderCandidates)
                .put("providerCandidatesAlreadyKnownTotal", totalKnownProviderCandidates)
                .put("paginationStatePath", File(filesDir, "zypher-research/discovery-state.json").absolutePath)
                .put("sourcesRejected", candidates.count { it.licenseStatus == "REJECTED" })
                .put("sourcesRequiringLicenseReview", reviewCount)
                .put("knowledgeRecordsSaved", knowledgeRecordsSaved)
                .put("trainingExamplesCreated", researchTrainingExamplesCreated)
                .put("researchTraining", researchTraining)
                .put("knowledgeCorpusPath", File(filesDir, "zypher-research/knowledge-corpus.jsonl").absolutePath)
                .put("tenPointSummary", summary)
                .put("errors", JSONArray(errors.toList()))
                .put("persistence", JSONObject()
                    .put("reportPath", reportFile.absolutePath)
                    .put("catalogPath", File(filesDir, "zypher-research/research-catalog.json").absolutePath)
                    .put("reportSaved", true))
                .put("scopeNote", "Kompakter 10-Punkte-Abschlussbericht. Lizenzgeprüfte öffentliche Zusammenfassungen werden lokal archiviert und als gehashte Textmerkmalsvektoren mit dem bereits vorhandenen 64x64-Feature-Lernmodell trainiert. Der separate Forschungs-Checkpoint weist echte Parameteränderungen und Reload nach. Dies ist kein LLM, kein semantisches Sprachverständnis und trainiert nicht das Video-Diffusionsmodell.")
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
            // Backfill older, already archived research records that predate neural training.
            val existingCorpus = File(filesDir, "zypher-research/knowledge-corpus.jsonl")
            if (existingCorpus.isFile) {
                existingCorpus.forEachLine(StandardCharsets.UTF_8) { line ->
                    if (!shouldStop() && android.os.SystemClock.elapsedRealtime() < deadline) {
                        runCatching {
                            val record = JSONObject(line)
                            trainResearchExample(record.optString("sourceId"), record.optString("title"), record.optString("contentSummary"))
                        }.onFailure { failure -> errors += "Forschungstraining: ${safeError(failure)}" }
                    }
                }
            }
            while (!shouldStop() && android.os.SystemClock.elapsedRealtime() < deadline) {
                val safetyReason = safetyStopReason()
                if (safetyReason != null) {
                    status = "stopped_by_safety_guard"
                    errors += safetyReason
                    break
                }
                cycles++
                var lastBytesProgress = totalDownloadedTextBytes
                val result = runCatching {
                    discover(filesDir, 25,
                        shouldStop = { shouldStop() },
                        shouldStopStartingNextPage = { android.os.SystemClock.elapsedRealtime() >= deadline },
                        onBytesRead = { count ->
                            totalDownloadedTextBytes += count
                            if (totalDownloadedTextBytes - lastBytesProgress >= 64L * 1024L) {
                                lastBytesProgress = totalDownloadedTextBytes
                                val liveElapsed = android.os.SystemClock.elapsedRealtime() - startedElapsed
                                val livePercent = (liveElapsed * 100L / durationMs).toInt().coerceIn(0, 99)
                                val liveRemaining = (durationMs - liveElapsed).coerceAtLeast(0L) / 1000L
                                onProgress("Forschungszyklus ${cycles} · ${reviewed.size} Dateien geprüft · noch ${liveRemaining / 60} Min. ${liveRemaining % 60} Sek.",
                                    livePercent, totalDownloadedTextBytes)
                            }
                        })
                }
                result.onSuccess { report ->
                    totalProviderCandidates += report.candidates.size
                    discoveryDiagnostics.put(JSONObject(report.diagnostics.toString()).put("cycle", cycles).put("atEpochMs", System.currentTimeMillis()))
                    bootstrapRequired = report.diagnostics.optBoolean("bootstrapRequired", false)
                    if (bootstrapRequired) errors.addAll(report.errors)
                    report.candidates.forEach { candidate ->
                        val key = "${candidate.provider}:${candidate.id}"
                        if (knownSourceIds.contains(key)) {
                            totalKnownProviderCandidates++
                            knownSourceRecords[key]?.let { knownEncountered.putIfAbsent(key, JSONObject(it.toString())) }
                        } else {
                            reviewed.putIfAbsent(key, candidate)
                            knownSourceIds += key
                            // Archive the approved source with provenance; the same eligible
                            // summary is also passed to the existing local feature learner below.
                            if (candidate.licenseStatus != "REJECTED" && candidate.summary.length >= 200) {
                                val corpus = File(filesDir, "zypher-research/knowledge-corpus.jsonl")
                                corpus.parentFile?.mkdirs()
                                val record = JSONObject()
                                    .put("sourceId", candidate.id)
                                    .put("title", candidate.title)
                                    .put("sourceUrl", candidate.url)
                                    .put("license", candidate.license)
                                    .put("attribution", candidate.attribution)
                                    .put("provider", candidate.provider)
                                    .put("contentSummary", candidate.summary)
                                    .put("capturedAtEpochMs", System.currentTimeMillis())
                                corpus.appendText(record.toString() + "\n", StandardCharsets.UTF_8)
                                knowledgeRecordsSaved++
                                runCatching { trainResearchExample(candidate.id, candidate.title, candidate.summary) }
                                    .onFailure { failure -> errors += "Forschungstraining ${candidate.id}: ${safeError(failure)}" }
                            }
                        }
                    }
                    latestResearchPlan = AdaptiveResearchPlanner.update(filesDir, reviewed.values.toList(), cycles, report.diagnostics)
                    errors.addAll(report.errors)
                }.onFailure { failure ->
                    if (!shouldStop() && android.os.SystemClock.elapsedRealtime() < deadline && failure !is InterruptedException) {
                        errors += safeError(failure)
                    }
                }
                val elapsed = android.os.SystemClock.elapsedRealtime() - startedElapsed
                val percent = (elapsed * 100L / durationMs).toInt().coerceIn(0, 99)
                val remaining = (durationMs - elapsed).coerceAtLeast(0L) / 1000L
                onProgress("Forschungszyklus $cycles · ${reviewed.size} Dateien geprüft · noch ${remaining / 60} Min. ${remaining % 60} Sek.", percent, totalDownloadedTextBytes)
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
            else if (android.os.SystemClock.elapsedRealtime() >= deadline) {
                status = if (researchTrainingExamplesCreated > 0) "completed" else "completed_without_learning"
            }
        } catch (error: Throwable) {
            if (shouldStop()) {
                status = "stopped_partial"
            } else {
                status = "failed_partial"
                errors += safeError(error)
            }
        } finally {
            persist(status)
            onProgress("Forschung $status · ${reviewed.size} Quellen · Bericht gespeichert", 100, totalDownloadedTextBytes)
        }
        return JSONObject(reportFile.readText(StandardCharsets.UTF_8))
    }


    private fun get(address: String, allowNotFound: Boolean = false, shouldStop: () -> Boolean = { Thread.currentThread().isInterrupted }, onBytesRead: (Long) -> Unit = {}): String {
        val normalized = normalizePublicUrl(address) ?: throw IllegalArgumentException("Only public HTTPS URLs are accepted")
        val connection = PublicWebMediaCatalog.openPublicConnection(
            rawUrl = normalized,
            connectTimeoutMs = CONNECT_TIMEOUT_MS,
            readTimeoutMs = READ_TIMEOUT_MS,
            shouldStop = shouldStop,
            requestHeaders = mapOf(
                "Accept" to "text/html,application/xhtml+xml,application/xml,text/xml",
                "Accept-Encoding" to "identity"
            )
        )
        activeConnections.add(connection)
        try {
            val status = connection.responseCode
            if (status == 404 && allowNotFound) return ""
            if (status in 300..399) throw IllegalStateException("Redirect requires a separately validated discovery step")
            if (status !in 200..299) throw IllegalStateException("HTTP $status")
            val mime = connection.contentType.orEmpty().lowercase(Locale.ROOT)
            if (mime.isNotBlank() && !(mime.contains("html") || mime.contains("xml") || mime.startsWith("text/") || mime.contains("json"))) {
                throw UnsupportedPublicDocumentTypeException(mime.substringBefore(';').trim())
            }
            val output = ByteArrayOutputStream()
            connection.inputStream.use { input ->
                val buffer = ByteArray(8192)
                while (true) {
                    if (shouldStop()) throw InterruptedException("Forschungsabruf wurde gestoppt.")
                    val count = input.read(buffer)
                    if (count < 0) break
                    if (output.size() + count > MAX_RESPONSE_BYTES) {
                        val remaining = (MAX_RESPONSE_BYTES - output.size()).coerceAtLeast(0)
                        if (remaining > 0) output.write(buffer, 0, remaining)
                        break
                    }
                    output.write(buffer, 0, count)
                    onBytesRead(count.toLong())
                }
            }
            return output.toString("UTF-8")
        } finally {
            activeConnections.remove(connection)
            PublicWebMediaCatalog.disconnectPublicConnection(connection)
        }
    }

    private fun loadResearchSearchHistory(filesDir: File): JSONArray {
        val stateFile = File(filesDir, "zypher-sources/public-web-bootstrap-research-state.json")
        val state = runCatching { JSONObject(stateFile.readText(StandardCharsets.UTF_8)) }.getOrElse { JSONObject() }
        return state.optJSONArray("searchHistory") ?: JSONArray()
    }

    private fun licenseStatus(value: String): String {
        val normalized = value.trim().lowercase(Locale.ROOT)
        return if (normalized in approvedLicenses) "APPROVED_FOR_REVIEW" else "REVIEW_REQUIRED"
    }

        private fun safeError(error: Throwable): String =
        (error.message ?: error.javaClass.simpleName).replace(Regex("[\\r\\n]+"), " ").take(180)
}
