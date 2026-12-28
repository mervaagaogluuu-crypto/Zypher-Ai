package studio.zypher.rendernode

import android.util.AtomicFile
import android.util.Xml
import android.content.Context
import android.app.ActivityManager
import android.os.BatteryManager
import android.os.PowerManager
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.StringReader
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.Locale
import org.xmlpull.v1.XmlPullParser
import java.util.concurrent.ConcurrentHashMap

/**
 * License-gated public research discovery with a local abstract retrieval corpus.
 * It never downloads model weights or executes source code. All network responses are bounded.
 */
object ResearchEngine {
    private const val MAX_RESPONSE_BYTES = 1_500_000
    private const val CONNECT_TIMEOUT_MS = 12_000
    private const val READ_TIMEOUT_MS = 18_000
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
            .put("mode", "metadata_plus_licensed_abstract_corpus")
            .put("candidateCount", candidates.size)
            .put("approvedCount", candidates.count { it.licenseStatus == "APPROVED_FOR_REVIEW" })
            .put("reviewRequiredCount", candidates.count { it.licenseStatus == "REVIEW_REQUIRED" })
            .put("errors", JSONArray(errors))
            .put("candidates", JSONArray().apply { candidates.forEach { put(it.toJson()) } })
            .put("savedPath", savedFile.absolutePath)
            .put("providerDiagnostics", JSONObject(diagnostics.toString()))
    }

    fun discover(filesDir: File, maxPerProvider: Int = 20): Report {
        val limit = maxPerProvider.coerceIn(1, 30)
        val candidates = mutableListOf<Candidate>()
        val errors = mutableListOf<String>()
        // Persist provider pagination so repeated cycles move beyond the same first page.
        val stateFile = File(filesDir, "zypher-research/discovery-state.json")
        stateFile.parentFile?.mkdirs()
        val state = runCatching { JSONObject(stateFile.readText(StandardCharsets.UTF_8)) }.getOrElse { JSONObject() }
        val githubPage = state.optInt("githubPage", 1).coerceIn(1, 60)
        val huggingFaceOffset = state.optInt("huggingFaceOffset", 0).coerceIn(0, 9999)
        val openAlexPage = state.optInt("openAlexPage", 1).coerceIn(1, 2400)
        val arxivOffset = state.optInt("arxivOffset", 0).coerceIn(0, 10000)
        var githubSucceeded = false
        var huggingFaceSucceeded = false
        var openAlexSucceeded = false
        var arxivSucceeded = false
        val providerDiagnostics = JSONObject()

        runCatching { discoverGitHub(limit, githubPage) }
            .onSuccess {
                candidates += it
                githubSucceeded = true
                providerDiagnostics.put("github", JSONObject().put("success", true).put("page", githubPage).put("returned", it.size))
            }
            .onFailure {
                val message = safeError(it)
                errors += "GitHub: $message"
                providerDiagnostics.put("github", JSONObject().put("success", false).put("page", githubPage).put("error", message))
            }
        runCatching { discoverHuggingFace(limit, huggingFaceOffset) }
            .onSuccess {
                candidates += it
                huggingFaceSucceeded = true
                providerDiagnostics.put("huggingface", JSONObject().put("success", true).put("offset", huggingFaceOffset).put("limit", limit).put("returned", it.size))
            }
            .onFailure {
                val message = safeError(it)
                errors += "Hugging Face: $message"
                providerDiagnostics.put("huggingface", JSONObject().put("success", false).put("offset", huggingFaceOffset).put("error", message))
            }
        runCatching { discoverOpenAlex(limit, openAlexPage) }
            .onSuccess {
                candidates += it
                openAlexSucceeded = true
                providerDiagnostics.put("openalex", JSONObject().put("success", true).put("page", openAlexPage).put("returned", it.size))
            }
            .onFailure {
                val message = safeError(it)
                errors += "OpenAlex: $message"
                providerDiagnostics.put("openalex", JSONObject().put("success", false).put("page", openAlexPage).put("error", message))
            }

        runCatching { discoverArxiv(limit, arxivOffset) }
            .onSuccess {
                candidates += it
                arxivSucceeded = true
                providerDiagnostics.put("arxiv", JSONObject().put("success", true).put("offset", arxivOffset).put("returned", it.size))
            }
            .onFailure {
                val message = safeError(it)
                errors += "arXiv: $message"
                providerDiagnostics.put("arxiv", JSONObject().put("success", false).put("offset", arxivOffset).put("error", message))
            }

        val nextState = JSONObject()
            .put("githubPage", if (githubSucceeded) if (githubPage >= 60) 1 else githubPage + 1 else githubPage)
            .put("huggingFaceOffset", if (huggingFaceSucceeded) if (huggingFaceOffset >= 9999) 0 else huggingFaceOffset + limit else huggingFaceOffset)
            .put("openAlexPage", if (openAlexSucceeded) if (openAlexPage >= 2400) 1 else openAlexPage + 1 else openAlexPage)
            .put("arxivOffset", if (arxivSucceeded) if (arxivOffset >= 10000) 0 else arxivOffset + limit else arxivOffset)
            .put("updatedAtEpochMs", System.currentTimeMillis())
            .put("lastProviderDiagnostics", providerDiagnostics)
            .put("lastCandidateCount", candidates.size)
        val stateAtomic = AtomicFile(stateFile)
        var stateStream: java.io.FileOutputStream? = null
        try {
            stateStream = stateAtomic.startWrite()
            stateStream.write(nextState.toString(2).toByteArray(StandardCharsets.UTF_8))
            stateAtomic.finishWrite(stateStream)
        } catch (failure: Throwable) {
            if (stateStream != null) stateAtomic.failWrite(stateStream)
            errors += "Discovery pagination state: ${safeError(failure)}"
        }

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
            .put("mode", "metadata_plus_licensed_abstract_corpus")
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
        providerDiagnostics.put("stateFile", stateFile.absolutePath)
            .put("nextGithubPage", nextState.optInt("githubPage"))
            .put("nextHuggingFaceOffset", nextState.optInt("huggingFaceOffset"))
            .put("nextOpenAlexPage", nextState.optInt("openAlexPage"))
            .put("nextArxivOffset", nextState.optInt("arxivOffset"))
            .put("candidateCountBeforeDeduplication", candidates.size)
            .put("candidateCountAfterDeduplication", unique.size)
        return Report(unique, errors, destination, providerDiagnostics)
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
     * Runs bounded, resumable metadata research on-device. This deliberately does not
     * download model weights, archives, or execute third-party code. Technical signals
     * are extracted from public descriptions/model metadata and are labelled preliminary.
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
        var cycles = 0
        val discoveryDiagnostics = JSONArray()
        var totalProviderCandidates = 0
        var totalKnownProviderCandidates = 0
        var interrupted = false
        var status = "completed"
        require(reportSubdirectory in setOf("reports", "night-internal")) { "Invalid research report destination" }
        val reportDirectory = File(filesDir, "zypher-research/$reportSubdirectory").apply { mkdirs() }
        val reportFile = File(reportDirectory, "research-$startedWall.json")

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
            val summary = JSONArray().apply {
                put(JSONObject().put("point", 1).put("label", "Laufstatus").put("value", finalStatus))
                put(JSONObject().put("point", 2).put("label", "Laufzeit").put("requestedMs", durationMs).put("actualMs", elapsedMs))
                put(JSONObject().put("point", 3).put("label", "Quellen gefunden").put("count", candidates.size))
                put(JSONObject().put("point", 4).put("label", "Quellen geprüft").put("count", candidates.size))
                put(JSONObject().put("point", 5).put("label", "Lizenzprüfung").put("approvedForFurtherReview", approvedCount).put("reviewRequired", reviewCount))
                put(JSONObject().put("point", 6).put("label", "Bereits bekannte Quellen").put("count", knownEncountered.size))
                put(JSONObject().put("point", 7).put("label", "Technische Erkenntnisse").put("signals", JSONArray(technicalSignals)).put("level", "public_metadata_heuristic"))
                put(JSONObject().put("point", 8).put("label", "Wissensarchiv/Modellübernahme")
                    .put("knowledgeRecordsSaved", knowledgeRecordsSaved)
                    .put("trainingExamplesCreated", 0)
                    .put("weightsDownloaded", false)
                    .put("reason", "Lizenzgeprüfte Open-Access-Abstracts werden mit Provenienz lokal archiviert; dies aktualisiert keine neuronalen Modellgewichte."))
                put(JSONObject().put("point", 9).put("label", "Fehler/Unterbrechungen").put("count", errors.size).put("details", JSONArray(errors.toList())))
                put(JSONObject().put("point", 10).put("label", "Speicherung").put("reportSaved", true).put("catalogSaved", true))
            }
            val report = JSONObject()
                .put("schemaVersion", 3)
                .put("engine", "Zypher Research Engine")
                .put("runStartedAtEpochMs", startedWall)
                .put("runEndedAtEpochMs", if (finalStatus == "running") JSONObject.NULL else System.currentTimeMillis())
                .put("actualElapsedMs", elapsedMs)
                .put("requestedDurationMs", durationMs)
                .put("status", finalStatus)
                .put("cyclesCompleted", cycles)
                .put("sourcesFound", candidates.size)
                .put("sourcesReviewed", candidates.size)
                .put("sources", JSONArray().apply { candidates.forEach { put(it.toJson().put("processingStatus", "new_candidate")) } })
                .put("alreadyKnownSources", JSONArray().apply { knownEncountered.values.forEach { put(JSONObject(it.toString()).put("processingStatus", "already_known")) } })
                .put("sourcesAlreadyKnown", knownEncountered.size)
                .put("providerDiagnostics", JSONArray(discoveryDiagnostics.toString()))
                .put("providerCandidatesTotal", totalProviderCandidates)
                .put("providerCandidatesAlreadyKnownTotal", totalKnownProviderCandidates)
                .put("paginationStatePath", File(filesDir, "zypher-research/discovery-state.json").absolutePath)
                .put("sourcesRejected", candidates.count { it.licenseStatus == "REJECTED" })
                .put("sourcesRequiringLicenseReview", reviewCount)
                .put("knowledgeRecordsSaved", knowledgeRecordsSaved)
                .put("knowledgeCorpusPath", File(filesDir, "zypher-research/knowledge-corpus.jsonl").absolutePath)
                .put("tenPointSummary", summary)
                .put("errors", JSONArray(errors.toList()))
                .put("persistence", JSONObject()
                    .put("reportPath", reportFile.absolutePath)
                    .put("catalogPath", File(filesDir, "zypher-research/research-catalog.json").absolutePath)
                    .put("reportSaved", true))
                .put("scopeNote", "Kompakter 10-Punkte-Abschlussbericht. Lizenzgeprüfte OpenAlex-Abstracts werden als lokales Retrieval-Korpus mit Quellenprovenienz gespeichert. Dies trainiert oder aktualisiert keine neuronalen Modellgewichte; technische Signale bleiben heuristisch.")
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
                val result = runCatching { discover(filesDir, 25) }
                result.onSuccess { report ->
                    totalProviderCandidates += report.candidates.size
                    discoveryDiagnostics.put(JSONObject(report.diagnostics.toString()).put("cycle", cycles).put("atEpochMs", System.currentTimeMillis()))
                    report.candidates.forEach { candidate ->
                        val key = "${candidate.provider}:${candidate.id}"
                        if (knownSourceIds.contains(key)) {
                            totalKnownProviderCandidates++
                            knownSourceRecords[key]?.let { knownEncountered.putIfAbsent(key, JSONObject(it.toString())) }
                        } else {
                            reviewed.putIfAbsent(key, candidate)
                            knownSourceIds += key
                            // Persist only clearly licensed, substantive abstracts as a local
                            // retrieval corpus. This is knowledge archival, not model training.
                            if (candidate.licenseStatus == "APPROVED_FOR_REVIEW" &&
                                candidate.provider == "openalex" && candidate.summary.length >= 200) {
                                val corpus = File(filesDir, "zypher-research/knowledge-corpus.jsonl")
                                corpus.parentFile?.mkdirs()
                                val record = JSONObject()
                                    .put("sourceId", candidate.id)
                                    .put("title", candidate.title)
                                    .put("sourceUrl", candidate.url)
                                    .put("license", candidate.license)
                                    .put("attribution", candidate.attribution)
                                    .put("provider", candidate.provider)
                                    .put("abstract", candidate.summary)
                                    .put("capturedAtEpochMs", System.currentTimeMillis())
                                corpus.appendText(record.toString() + "\n", StandardCharsets.UTF_8)
                                knowledgeRecordsSaved++
                            }
                        }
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
            else if (android.os.SystemClock.elapsedRealtime() >= deadline) {
                status = if (knowledgeRecordsSaved > 0) "completed" else "completed_without_learning"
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
            onProgress("Forschung $status · ${reviewed.size} Quellen · Bericht gespeichert", 100)
        }
        return JSONObject(reportFile.readText(StandardCharsets.UTF_8))
    }

    private fun discoverGitHub(limit: Int, page: Int): List<Candidate> {
        // Rotate across distinct research intents before paging deeper within each query.
        // This avoids repeatedly exhausting only the narrow "video generation diffusion transformer" result set.
        // Rotate research across generation, reasoning, speech, multimodality,
        // architecture, efficiency, safety and on-device deployment.
        val queries = listOf(
            "video generation diffusion transformer", "text to video diffusion model",
            "image to video generation", "video diffusion temporal consistency",
            "generative video transformer", "open source video generation",
            "text to image diffusion model", "image generation transformer",
            "image editing inpainting outpainting", "image super resolution upscaling",
            "multimodal large language model", "vision language model",
            "speech recognition automatic speech recognition", "text to speech neural",
            "voice assistant conversational AI", "audio generation speech synthesis",
            "large language model reasoning", "retrieval augmented generation",
            "neural network architecture efficient inference", "on device machine learning mobile",
            "model quantization pruning distillation", "AI agent planning tool use",
            "robotics embodied artificial intelligence", "AI alignment evaluation safety"
        )
        val queryIndex = (page - 1) % queries.size
        val apiPage = (page - 1) / queries.size + 1
        val query = URLEncoder.encode(queries[queryIndex], "UTF-8")
        val json = JSONObject(get("https://api.github.com/search/repositories?q=$query&sort=updated&per_page=$limit&page=$apiPage",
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

    private fun discoverHuggingFace(limit: Int, offset: Int): List<Candidate> {
        val topics = listOf(
            "text-to-video", "image-to-video", "text-to-image", "image-generation",
            "image-editing", "super-resolution", "image-segmentation", "vision-language",
            "text-generation", "conversational", "automatic-speech-recognition",
            "text-to-speech", "audio-generation", "multimodal", "embedding",
            "reranking", "reinforcement-learning", "depth-estimation",
            "video-classification", "optical-flow", "object-detection", "diffusion"
        )
        val pageIndex = offset / limit.coerceAtLeast(1)
        val topic = topics[pageIndex % topics.size]
        val apiOffset = (pageIndex / topics.size) * limit
        val search = URLEncoder.encode(topic, "UTF-8")
        val json = JSONArray(get("https://huggingface.co/api/models?search=$search&sort=lastModified&direction=-1&limit=$limit&offset=$apiOffset"))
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

    /**
     * Discover open-access research papers. Only abstracts carrying an explicit,
     * recognized reuse license enter the local knowledge corpus.
     */
    private fun discoverOpenAlex(limit: Int, page: Int): List<Candidate> {
        val topics = listOf(
            "generative video diffusion models", "text to video generation", "image to video generation",
            "image generation diffusion transformer", "image editing and super resolution",
            "temporal consistency video generation", "multimodal representation learning",
            "large language model reasoning", "transformer neural network architectures",
            "retrieval augmented generation", "AI agents planning and tool use",
            "speech recognition", "neural text to speech", "voice assistants conversational systems",
            "audio generation and understanding", "vision language models",
            "efficient neural network inference", "mobile on device machine learning",
            "model quantization pruning distillation", "reinforcement learning",
            "robotics embodied artificial intelligence", "AI safety robustness evaluation",
            "data efficient machine learning", "continual learning and adaptation"
        )
        val topicIndex = (page - 1) % topics.size
        val apiPage = (page - 1) / topics.size + 1
        val topic = topics[topicIndex]
        val results = mutableListOf<Candidate>()
        run {
            val query = URLEncoder.encode(topic, "UTF-8")
            val address = "https://api.openalex.org/works?search=$query&filter=is_oa:true,has_abstract:true&per-page=${limit.coerceAtMost(25)}&page=$apiPage&select=id,doi,title,publication_year,open_access,best_oa_location,primary_location,authorships,abstract_inverted_index"
            val root = JSONObject(getOpenAlex(address))
            val items = root.optJSONArray("results") ?: JSONArray()
            for (index in 0 until items.length()) {
                val item = items.optJSONObject(index) ?: continue
                val id = item.optString("id")
                val title = item.optString("title")
                val openAccess = item.optJSONObject("open_access")
                val bestLocation = item.optJSONObject("best_oa_location")
                val primaryLocation = item.optJSONObject("primary_location")
                val licenseRaw = sequenceOf(
                    bestLocation?.optString("license").orEmpty(),
                    primaryLocation?.optString("license").orEmpty(),
                    openAccess?.optString("license").orEmpty()
                ).firstOrNull { it.isNotBlank() }.orEmpty().lowercase(Locale.ROOT)
                val license = when (licenseRaw) {
                    "cc-by" -> "CC BY"
                    "cc-by-sa" -> "CC BY-SA"
                    "cc0" -> "CC0"
                    "cc-by-4.0" -> "CC BY 4.0"
                    "cc-by-sa-4.0" -> "CC BY-SA 4.0"
                    "cc-by-3.0" -> "CC BY 3.0"
                    "cc-by-sa-3.0" -> "CC BY-SA 3.0"
                    "cc-by-2.0" -> "CC BY 2.0"
                    "cc-by-sa-2.0" -> "CC BY-SA 2.0"
                    else -> licenseRaw
                }
                val authorships = item.optJSONArray("authorships") ?: JSONArray()
                val authors = (0 until authorships.length()).mapNotNull { authorIndex ->
                    authorships.optJSONObject(authorIndex)?.optJSONObject("author")
                        ?.optString("display_name")?.takeIf { !it.isNullOrBlank() }
                }.distinct().take(20).joinToString("; ")
                val abstractIndex = item.optJSONObject("abstract_inverted_index") ?: continue
                val words = sortedMapOf<Int, String>()
                val keys = abstractIndex.keys()
                while (keys.hasNext()) {
                    val word = keys.next()
                    val positions = abstractIndex.optJSONArray(word) ?: continue
                    for (positionIndex in 0 until positions.length()) {
                        val position = positions.optInt(positionIndex, -1)
                        if (position >= 0) words[position] = word
                    }
                }
                val abstractText = words.values.joinToString(" ").replace(Regex("\\s+"), " ").trim().take(12_000)
                val normalized = license.lowercase(Locale.ROOT)
                val allowed = normalized in approvedLicenses &&
                    !normalized.contains("nc") && !normalized.contains("nd") &&
                    abstractText.length >= 200
                val doi = item.optString("doi")
                val url = doi.takeIf { it.startsWith("https://doi.org/") } ?: id
                if (id.isBlank() || title.isBlank()) continue
                results += Candidate(
                    provider = "openalex",
                    id = id,
                    title = title.take(400),
                    url = url,
                    license = license,
                    licenseStatus = if (allowed) "APPROVED_FOR_REVIEW" else "REVIEW_REQUIRED",
                    updatedAt = item.optString("publication_year"),
                    stars = 0,
                    summary = abstractText,
                    attribution = authors
                )
            }
        }
        return results.distinctBy { it.id }
    }

    /**
     * Discover papers across the same broad AI research map via arXiv.
     * arXiv metadata/abstracts are discovery leads only: absent an explicit
     * reuse license they remain REVIEW_REQUIRED and are not added to training corpus.
     */
    private fun discoverArxiv(limit: Int, offset: Int): List<Candidate> {
        val topics = listOf(
            "video generation", "image generation", "diffusion models",
            "multimodal learning", "large language models", "reasoning",
            "AI agents", "speech recognition", "text to speech",
            "voice assistants", "audio generation", "vision language models",
            "neural architecture", "efficient inference", "mobile machine learning",
            "model compression", "reinforcement learning", "robotics",
            "AI safety", "continual learning", "retrieval augmented generation",
            "video understanding", "image editing", "3D generation"
        )
        val pageIndex = offset / limit.coerceAtLeast(1)
        val topic = topics[pageIndex % topics.size]
        val apiOffset = (pageIndex / topics.size) * limit
        val query = URLEncoder.encode("all:$topic", "UTF-8")
        val address = "https://export.arxiv.org/api/query?search_query=$query&start=$apiOffset&max_results=$limit&sortBy=lastUpdatedDate&sortOrder=descending"
        val parser = Xml.newPullParser()
        parser.setInput(StringReader(get(address)))
        val results = mutableListOf<Candidate>()
        var event = parser.eventType
        var inEntry = false
        var currentTag = ""
        var id = ""
        var title = ""
        var summary = ""
        var updated = ""
        while (event != XmlPullParser.END_DOCUMENT) {
            when (event) {
                XmlPullParser.START_TAG -> {
                    currentTag = parser.name
                    if (currentTag == "entry") {
                        inEntry = true
                        id = ""; title = ""; summary = ""; updated = ""
                    }
                }
                XmlPullParser.TEXT -> if (inEntry) {
                    when (currentTag) {
                        "id" -> id += parser.text
                        "title" -> title += parser.text
                        "summary" -> summary += parser.text
                        "updated" -> updated += parser.text
                    }
                }
                XmlPullParser.END_TAG -> {
                    if (parser.name == "entry" && inEntry) {
                        val cleanId = id.trim()
                        if (cleanId.startsWith("http://arxiv.org/abs/") || cleanId.startsWith("https://arxiv.org/abs/")) {
                            results += Candidate(
                                provider = "arxiv",
                                id = cleanId.substringAfterLast("/"),
                                title = title.replace(Regex("\\s+"), " ").trim().take(400),
                                url = cleanId.replace("http://", "https://"),
                                license = "",
                                licenseStatus = "REVIEW_REQUIRED",
                                updatedAt = updated.trim(),
                                stars = 0,
                                summary = summary.replace(Regex("\\s+"), " ").trim().take(12_000)
                            )
                        }
                        inEntry = false
                    }
                    currentTag = ""
                }
            }
            event = parser.next()
        }
        return results
    }

    private fun getOpenAlex(address: String): String {
        val url = URL(address)
        require(url.protocol == "https" && url.host == "api.openalex.org") { "OpenAlex host is not allowlisted" }
        val connection = (url.openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = CONNECT_TIMEOUT_MS
            readTimeout = READ_TIMEOUT_MS
            setRequestProperty("User-Agent", "Zypher-AI-Research/1.0")
            setRequestProperty("Accept", "application/json")
            instanceFollowRedirects = false
        }
        activeConnections.add(connection)
        try {
            val status = connection.responseCode
            if (status !in 200..299) throw IllegalStateException("OpenAlex HTTP $status")
            val output = ByteArrayOutputStream()
            connection.inputStream.use { input ->
                val buffer = ByteArray(8192)
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    if (output.size() + count > MAX_RESPONSE_BYTES) throw IllegalStateException("OpenAlex response exceeds size limit")
                    output.write(buffer, 0, count)
                }
            }
            return output.toString("UTF-8")
        } finally {
            activeConnections.remove(connection)
            connection.disconnect()
        }
    }

    private fun get(address: String, accept: String = "application/json"): String {
        val url = URL(address)
        require(url.protocol == "https") { "Only HTTPS sources are allowed" }
        require(url.host == "api.github.com" || url.host == "huggingface.co" || url.host == "export.arxiv.org") { "Source host is not allowlisted" }
        val connection = (url.openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = CONNECT_TIMEOUT_MS
            readTimeout = READ_TIMEOUT_MS
            setRequestProperty("Accept", accept)
            setRequestProperty("User-Agent", "Zypher-AI-Research/1.0")
            setRequestProperty("Accept-Encoding", "identity")
            instanceFollowRedirects = false
        }
        activeConnections.add(connection)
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
            activeConnections.remove(connection)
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
