package studio.zypher.rendernode

import java.io.BufferedInputStream
import java.io.DataInputStream
import java.io.File
import org.json.JSONObject

/**
 * Read-only lifetime counter derived from the three authoritative on-device model checkpoints.
 * It never constructs a learner, initializes a model, rewrites a checkpoint, or counts optimizer
 * updates separately. Durable historical reports can recover older counters; if neither a
 * checkpoint nor report evidence is readable, the UI shows a data-check state rather than zero.
 */
internal object TrainingStepLedger {
    data class Totals(
        val image: Long?,
        val research: Long?,
        val video: Long?
    ) {
        val total: Long? get() =
            if (image != null && research != null && video != null) image + research + video else null
    }

    private fun readCheckpointSteps(file: File, magic: Int, version: Int): Long? {
        if (!file.exists()) return 0L
        if (!file.isFile || file.length() < 16L) return null
        return runCatching {
            DataInputStream(BufferedInputStream(file.inputStream())).use { input ->
                require(input.readInt() == magic) { "Unexpected model checkpoint magic" }
                require(input.readInt() == version) { "Unsupported model checkpoint version" }
                input.readLong().also { require(it >= 0L) { "Negative training step counter" } }
            }
        }.getOrNull()
    }

    private fun maxImageReportSteps(filesDir: File): Long {
        val directory = File(filesDir, "zypher-training/image-learning-reports")
        return directory.listFiles()?.asSequence()
            ?.filter { it.isFile && it.extension.equals("json", true) }
            ?.mapNotNull { file ->
                runCatching {
                    val report = JSONObject(file.readText(Charsets.UTF_8))
                    maxOf(report.optLong("trainingSteps", 0L), report.optLong("training_steps", 0L))
                }.getOrNull()
            }?.maxOrNull()?.coerceAtLeast(0L) ?: 0L
    }

    private fun sumResearchReportDeltas(filesDir: File): Long {
        val seenRuns = linkedSetOf<String>()
        var total = 0L
        listOf("reports", "night-internal").forEach { folder ->
            val directory = File(filesDir, "zypher-research/$folder")
            directory.listFiles()?.filter { it.isFile && it.name.startsWith("research-") && it.extension.equals("json", true) }
                ?.forEach { file ->
                    runCatching {
                        val report = JSONObject(file.readText(Charsets.UTF_8))
                        val runId = report.optString("runId").ifBlank { file.name }
                        if (seenRuns.add(runId)) {
                            val delta = report.optJSONObject("researchTraining")?.optLong("trainingStepsDelta", 0L) ?: 0L
                            total += delta.coerceAtLeast(0L)
                        }
                    }
                }
        }
        return total
    }

    private fun readVideoReportSteps(filesDir: File): Long {
        val file = File(filesDir, "zypher-training/streaming-checkpoint.json")
        if (!file.isFile) return 0L
        return runCatching {
            val report = JSONObject(file.readText(Charsets.UTF_8))
            val records = report.optJSONArray("records")
            var maxRecordSteps = 0L
            if (records != null) {
                for (index in 0 until records.length()) {
                    maxRecordSteps = maxOf(maxRecordSteps, records.optJSONObject(index)?.optLong("training_steps_after_clip", 0L) ?: 0L)
                }
            }
            maxOf(report.optLong("training_steps", 0L), maxRecordSteps).coerceAtLeast(0L)
        }.getOrDefault(0L)
    }

    fun read(filesDir: File): Totals {
        val imageFile = File(filesDir, "zypher-training/image-model/zypher-image-reconstruction-v001.bin")
        val researchFile = File(filesDir, "zypher-research/model/research-feature-reconstruction-v001.bin")
        val videoFile = File(filesDir, "zypher-training/streaming-temporal-model-v001.bin")
        // Reports are durable historical evidence too. Use the maximum of each area's
        // checkpoint and its non-duplicated historical report counter/deltas, never their sum.
        val imageHistory = maxImageReportSteps(filesDir)
        val researchHistory = sumResearchReportDeltas(filesDir)
        val videoHistory = readVideoReportSteps(filesDir)
        val image = readCheckpointSteps(imageFile, 0x5A594931, 1)?.let { maxOf(it, imageHistory) }
            ?: imageHistory.takeIf { it > 0L }?.let { it }
            ?: if (!imageFile.exists()) 0L else null
        val research = readCheckpointSteps(researchFile, 0x5A594931, 1)?.let { maxOf(it, researchHistory) }
            ?: researchHistory.takeIf { it > 0L }?.let { it }
            ?: if (!researchFile.exists()) 0L else null
        val video = readCheckpointSteps(videoFile, 0x5A595031, 1)?.let { maxOf(it, videoHistory) }
            ?: videoHistory.takeIf { it > 0L }?.let { it }
            ?: if (!videoFile.exists()) 0L else null
        return Totals(image, research, video)
    }
}
