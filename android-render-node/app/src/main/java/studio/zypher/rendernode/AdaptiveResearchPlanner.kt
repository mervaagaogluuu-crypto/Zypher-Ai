package studio.zypher.rendernode

import android.util.AtomicFile
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.nio.charset.StandardCharsets
import java.util.Locale

/**
 * Adaptive, on-device research planner.
 *
 * It measures evidence coverage across Zypher's target research areas, identifies the
 * least-supported areas, and writes new targeted questions for the next discovery cycle.
 * This is a transparent metadata/evidence heuristic, not an LLM or an architecture verifier.
 */
internal object AdaptiveResearchPlanner {
    private data class Topic(
        val id: String,
        val label: String,
        val weight: Double,
        val terms: List<String>
    )

    private val topics = listOf(
        Topic("video_generation_architecture", "Video-generation architectures", 1.60,
            listOf("video generation", "video diffusion", "video transformer", "video model", "text to video", "image to video")),
        Topic("temporal_consistency", "Temporal consistency and identity stability", 1.60,
            listOf("temporal consistency", "temporal coherence", "identity consistency", "character consistency", "frame consistency")),
        Topic("motion_conditioning", "Motion conditioning and camera control", 1.45,
            listOf("motion conditioning", "camera control", "motion transfer", "optical flow", "motion guidance")),
        Topic("video_evaluation", "Video quality and evaluation benchmarks", 1.35,
            listOf("video benchmark", "video evaluation", "fvd", "vbench", "human preference", "temporal quality")),
        Topic("image_generation", "Image generation and visual fidelity", 1.25,
            listOf("image generation", "diffusion model", "text to image", "image quality", "visual fidelity")),
        Topic("multimodal_alignment", "Multimodal alignment and conditioning", 1.15,
            listOf("multimodal", "cross modal", "text image alignment", "vision language", "conditioning")),
        Topic("on_device_inference", "On-device inference and mobile optimization", 1.15,
            listOf("on device", "mobile inference", "quantization", "edge inference", "memory efficient", "vulkan")),
        Topic("training_optimization", "Training stability and optimization", 1.05,
            listOf("optimizer", "training stability", "gradient", "learning rate", "fine tuning", "distillation")),
        Topic("dataset_quality", "Dataset quality, curation and provenance", 1.00,
            listOf("dataset curation", "data quality", "data provenance", "deduplication", "video dataset")),
        Topic("safety_robustness", "Robustness and safe generation", 0.85,
            listOf("robustness", "safety evaluation", "content provenance", "watermark", "model evaluation"))
    )

    private val stopWords = setOf(
        "about", "after", "also", "and", "are", "been", "between", "could", "from", "have",
        "into", "more", "most", "other", "over", "research", "some", "such", "than", "that",
        "their", "there", "these", "they", "this", "those", "through", "using", "were", "what",
        "when", "where", "which", "with", "within", "without", "your", "der", "die", "das",
        "den", "dem", "des", "ein", "eine", "einer", "eines", "einem", "einen", "und", "oder",
        "mit", "von", "für", "auf", "aus", "bei", "über", "unter", "nach", "sowie", "durch"
    )

    fun load(filesDir: File): JSONObject {
        val file = File(filesDir, "zypher-research/research-plan.json")
        return runCatching { JSONObject(file.readText(StandardCharsets.UTF_8)) }
            .getOrElse { JSONObject().put("schemaVersion", 1).put("planningMode", "adaptive_evidence_gap_heuristic_v1") }
    }

    fun update(filesDir: File, currentCandidates: List<ResearchEngine.Candidate>, cycle: Int, diagnostics: JSONObject = JSONObject()): JSONObject {
        val root = File(filesDir, "zypher-research").apply { mkdirs() }
        val catalog = File(root, "research-catalog.json")
        val documents = linkedMapOf<String, String>()
        if (catalog.isFile) runCatching {
            val entries = JSONObject(catalog.readText(StandardCharsets.UTF_8)).optJSONArray("candidates") ?: JSONArray()
            for (index in 0 until entries.length()) {
                val item = entries.optJSONObject(index) ?: continue
                val id = item.optString("id").ifBlank { item.optString("url") }
                if (id.isNotBlank()) documents[id] = (item.optString("title") + " " + item.optString("summary")).lowercase(Locale.ROOT)
            }
        }
        currentCandidates.forEach { documents[it.id] = (it.title + " " + it.summary).lowercase(Locale.ROOT) }
        val allText = documents.values.joinToString(" ")
        val averageCandidateQuality = if (currentCandidates.isEmpty()) 0.5 else currentCandidates.map { candidate ->
            val summaryQuality = (candidate.summary.length.toDouble() / 1_200.0).coerceIn(0.0, 1.0)
            val provenanceQuality = if (candidate.licenseStatus == "APPROVED_FOR_REVIEW") 1.0 else 0.35
            val transportQuality = if (candidate.url.startsWith("https://", true)) 1.0 else 0.0
            summaryQuality * 0.60 + provenanceQuality * 0.25 + transportQuality * 0.15
        }.average().coerceIn(0.0, 1.0)
        val pageOutcomes = diagnostics.optJSONArray("pageOutcomes") ?: JSONArray()
        var failedPages = 0
        var candidatePages = 0
        for (index in 0 until pageOutcomes.length()) {
            when (pageOutcomes.optJSONObject(index)?.optString("outcome")) {
                "failed" -> failedPages++
                "candidate_found" -> candidatePages++
            }
        }
        val failureRate = if (pageOutcomes.length() == 0) 0.0 else failedPages.toDouble() / pageOutcomes.length().toDouble()
        val discoveryStrategy = if (failureRate >= 0.35) "broad_open_access_surveys" else "implementation_and_benchmark_depth"
        val ranked = topics.map { topic ->
            val evidence = topic.terms.sumOf { term -> Regex(Regex.escape(term), RegexOption.IGNORE_CASE).findAll(allText).count() }
            val supportingDocuments = documents.values.count { document -> topic.terms.any { document.contains(it, ignoreCase = true) } }
            val coverage = if (documents.isEmpty()) 0.0 else supportingDocuments.toDouble() / documents.size.toDouble()
            val evidenceStrength = supportingDocuments.toDouble() * (0.5 + averageCandidateQuality)
            val gapScore = topic.weight / (1.0 + evidenceStrength)
            Triple(topic, evidence, coverage) to Pair(gapScore, supportingDocuments)
        }.sortedByDescending { it.second.first }

        val coverageJson = JSONArray().apply {
            ranked.forEach { (entry, score) ->
                val (topic, evidence, coverage) = entry
                put(JSONObject().put("topic", topic.id).put("label", topic.label)
                    .put("evidenceCount", evidence).put("supportingDocuments", score.second)
                    .put("coverageScore", coverage).put("averageCandidateQuality", averageCandidateQuality)
                    .put("priorityWeight", topic.weight).put("gapScore", score.first))
            }
        }
        val selectedTopics = ranked.map { it.first.first }
        val queries = linkedSetOf<String>()
        val researchQuestions = JSONArray()
        selectedTopics.forEach { topic ->
            researchQuestions.put("Welche aktuellen Methoden verbessern ${topic.label.lowercase(Locale.ROOT)} und wie werden sie belastbar evaluiert?")
            queries += "${topic.label} latest methods architecture"
            queries += "${topic.label} benchmark evaluation dataset"
            queries += "${topic.label} ${discoveryStrategy.replace('_', ' ')} open access"
        }

        val recentText = currentCandidates.joinToString(" ") { it.title + " " + it.summary }
        val emergingTerms = Regex("[\\p{L}][\\p{L}0-9-]{4,}")
            .findAll(recentText.lowercase(Locale.ROOT))
            .map { it.value }
            .filter { it !in stopWords }
            .groupingBy { it }.eachCount()
            .entries.filter { it.value >= 2 }
            .sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { it.key })
            .map { it.key }
        emergingTerms.forEach { term ->
            queries += "$term mechanism architecture evaluation"
            queries += "$term video generation open access"
        }

        val gaps = JSONArray().apply {
            selectedTopics.forEach { topic ->
                val row = ranked.first { it.first.first.id == topic.id }.first
                put(JSONObject().put("topic", topic.id).put("label", topic.label)
                    .put("evidenceCount", row.second)
                    .put("reason", "Niedrige Evidenzabdeckung relativ zur Zypher-Priorität"))
            }
        }
        val discoveryFeedback = JSONObject()
            .put("pagesVisited", diagnostics.optInt("fetchedCount", 0))
            .put("candidatePages", candidatePages)
            .put("failedPages", failedPages)
            .put("failureRate", failureRate)
            .put("averageCandidateQuality", averageCandidateQuality)
            .put("strategyForNextCycle", discoveryStrategy)
        val plan = JSONObject()
            .put("schemaVersion", 1)
            .put("planningMode", "adaptive_evidence_gap_heuristic_v1")
            .put("cycle", cycle)
            .put("sourceDocumentsEvaluated", documents.size)
            .put("coverage", coverageJson)
            .put("knowledgeGaps", gaps)
            .put("researchQuestions", researchQuestions)
            .put("emergingTerms", JSONArray(emergingTerms))
            .put("nextQueries", JSONArray(queries))
            .put("discoveryFeedback", discoveryFeedback)
            .put("selectionReason", "Die nächste Suchrunde priorisiert Themen mit hoher Produktrelevanz, geringer Evidenzabdeckung und der gemessenen Qualität der letzten Ergebnisse.")
            .put("limitations", "Transparente Metadaten-Heuristik; keine LLM-basierte semantische Verifikation und keine unabhängige Modellbewertung.")
            .put("updatedAtEpochMs", System.currentTimeMillis())

        val target = File(root, "research-plan.json")
        val atomic = AtomicFile(target)
        var stream: java.io.FileOutputStream? = null
        try {
            stream = atomic.startWrite()
            stream.write(plan.toString(2).toByteArray(StandardCharsets.UTF_8))
            atomic.finishWrite(stream)
        } catch (failure: Throwable) {
            if (stream != null) atomic.failWrite(stream)
            throw failure
        }
        return plan
    }
}
