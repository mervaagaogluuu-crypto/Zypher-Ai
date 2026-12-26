package studio.zypher.rendernode

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.util.UUID
import kotlin.math.ln

/** Immutable independent holdout cohorts stored outside every training-data directory. */
internal object ZypherVideoQualityCohorts {
    enum class Phase(val fileName: String) {
        BEFORE_TRAINING("quality-before.json"),
        AFTER_TRAINING("quality-after.json")
    }

    data class ReferencePair(
        val prompt: String,
        val sourceId: String,
        val sourceUrl: String,
        val license: String,
        val referenceFrames: List<File>
    )
    data class EvaluationInput(val pairId: String, val generatedFrames: List<Bitmap>)

    fun create(context: Context, pairs: List<ReferencePair>): String {
        require(pairs.isNotEmpty()) { "Eine Qualitätskohorte benötigt mindestens ein Frame-Paar." }
        require(pairs.all {
            it.prompt.isNotBlank() && it.sourceId.isNotBlank() &&
                it.sourceUrl.startsWith("https://") && it.license.isNotBlank() &&
                it.referenceFrames.size >= 2 && it.referenceFrames.all { frame -> frame.isFile && frame.length() > 0L }
        }) { "Frame-Paare benötigen Prompt, HTTPS-Quelle, Lizenz und mindestens zwei gültige Frames." }

        val cohortId = "cohort-" + UUID.randomUUID().toString()
        val directory = File(root(context), cohortId)
        check(directory.mkdirs()) { "Qualitätskohorte konnte nicht angelegt werden." }
        try {
            val records = JSONArray()
            pairs.forEachIndexed { index, pair ->
                val pairId = "pair-%04d".format(index + 1)
                val frameRecords = JSONArray()
                val frameDirectory = File(directory, pairId).apply { mkdirs() }
                pair.referenceFrames.forEachIndexed { frameIndex, source ->
                    val target = File(frameDirectory, "reference-%04d.bin".format(frameIndex + 1))
                    source.copyTo(target, overwrite = false)
                    frameRecords.put(JSONObject()
                        .put("path", "$pairId/" + target.name)
                        .put("sha256", sha256(target)))
                }
                records.put(JSONObject()
                    .put("pairId", pairId)
                    .put("prompt", pair.prompt)
                    .put("sourceId", pair.sourceId)
                    .put("sourceUrl", pair.sourceUrl)
                    .put("license", pair.license)
                    .put("frames", frameRecords))
            }
            val manifest = JSONObject()
                .put("schemaVersion", 1)
                .put("cohortId", cohortId)
                .put("split", "independent_holdout")
                .put("createdAtEpochMs", System.currentTimeMillis())
                .put("trainingEligible", false)
                .put("pairs", records)
            writeAtomically(File(directory, "cohort.json"), manifest.toString(2))
            return cohortId
        } catch (error: Throwable) {
            directory.deleteRecursively()
            throw error
        }
    }

    fun evaluate(
        context: Context,
        cohortId: String,
        phase: Phase,
        checkpointSha256: String,
        inputs: List<EvaluationInput>
    ): JSONObject {
        require(cohortId.matches(Regex("cohort-[a-f0-9-]{36}"))) { "Ungültige Kohortenkennung." }
        require(checkpointSha256.matches(Regex("(?i)[a-f0-9]{64}"))) { "Checkpoint-SHA-256 fehlt oder ist ungültig." }
        val directory = File(root(context), cohortId)
        val manifestFile = File(directory, "cohort.json")
        check(manifestFile.isFile) { "Unbekannte Qualitätskohorte." }
        val manifest = JSONObject(manifestFile.readText())
        check(manifest.optString("cohortId") == cohortId &&
            manifest.optString("split") == "independent_holdout" &&
            !manifest.optBoolean("trainingEligible", true)) {
            "Kohortenmanifest ist ungültig oder als Trainingsdaten markiert."
        }

        val destination = File(directory, phase.fileName)
        check(!destination.exists()) { "Diese Kohortenphase wurde bereits ausgewertet und ist unveränderlich." }
        val beforeReport = if (phase == Phase.AFTER_TRAINING) {
            val beforeFile = File(directory, Phase.BEFORE_TRAINING.fileName)
            check(beforeFile.isFile) { "Vorher-Messung fehlt; Nachher-Vergleich ist gesperrt." }
            JSONObject(beforeFile.readText())
        } else null

        val pairArray = manifest.getJSONArray("pairs")
        val expectedIds = (0 until pairArray.length()).map { pairArray.getJSONObject(it).getString("pairId") }.toSet()
        check(inputs.map { it.pairId }.toSet() == expectedIds && inputs.size == expectedIds.size) {
            "Die Auswertung muss exakt alle unabhängigen Frame-Paare der Kohorte enthalten."
        }

        val results = JSONArray()
        var maeTotal = 0.0
        var psnrTotal = 0.0
        var temporalTotal = 0.0
        inputs.sortedBy { it.pairId }.forEach { input ->
            val pair = (0 until pairArray.length()).map { pairArray.getJSONObject(it) }
                .first { it.getString("pairId") == input.pairId }
            val frameRecords = pair.getJSONArray("frames")
            check(input.generatedFrames.size == frameRecords.length()) {
                "Frame-Anzahl stimmt für " + input.pairId + " nicht mit der Referenz überein."
            }
            val references = (0 until frameRecords.length()).map { frameIndex ->
                val record = frameRecords.getJSONObject(frameIndex)
                val file = File(directory, record.getString("path"))
                check(file.canonicalPath.startsWith(directory.canonicalPath + File.separator) &&
                    file.isFile && sha256(file).equals(record.getString("sha256"), true)) {
                    "Referenzframe beschädigt oder außerhalb der Kohorte."
                }
                BitmapFactory.decodeFile(file.absolutePath) ?: error("Referenzframe kann nicht dekodiert werden.")
            }
            try {
                val metrics = compare(input.generatedFrames, references)
                maeTotal += metrics.first
                psnrTotal += metrics.second
                temporalTotal += metrics.third
                results.put(JSONObject()
                    .put("pairId", input.pairId)
                    .put("prompt", pair.getString("prompt"))
                    .put("mae", metrics.first)
                    .put("psnrDb", metrics.second)
                    .put("temporalDifferenceMae", metrics.third))
            } finally {
                references.forEach { it.recycle() }
            }
        }

        val referenceDigest = referenceDigest(manifest)
        if (beforeReport != null) {
            check(beforeReport.optString("referenceDigest") == referenceDigest) {
                "Referenzdaten haben sich seit der Vorher-Messung geändert."
            }
        }
        val count = inputs.size
        val meanMae = maeTotal / count
        val meanPsnr = psnrTotal / count
        val meanTemporal = temporalTotal / count
        val report = JSONObject()
            .put("schemaVersion", 1)
            .put("cohortId", cohortId)
            .put("phase", phase.name)
            .put("checkpointSha256", checkpointSha256.lowercase())
            .put("referenceDigest", referenceDigest)
            .put("pairCount", count)
            .put("meanMae", meanMae)
            .put("meanPsnrDb", meanPsnr)
            .put("meanTemporalDifferenceMae", meanTemporal)
            .put("deltaMaeVsBefore", beforeReport?.let { meanMae - it.optDouble("meanMae") })
            .put("deltaPsnrDbVsBefore", beforeReport?.let { meanPsnr - it.optDouble("meanPsnrDb") })
            .put("deltaTemporalDifferenceMaeVsBefore", beforeReport?.let { meanTemporal - it.optDouble("meanTemporalDifferenceMae") })
            .put("metricsAreSemanticPromptScore", false)
            .put("createdAtEpochMs", System.currentTimeMillis())
            .put("pairs", results)
        writeAtomically(destination, report.toString(2))
        return report
    }

    private fun compare(generated: List<Bitmap>, reference: List<Bitmap>): Triple<Double, Double, Double> {
        require(generated.size >= 2 && generated.all { !it.isRecycled })
        var absoluteError = 0.0
        var squaredError = 0.0
        var samples = 0L
        var temporalError = 0.0
        var temporalSamples = 0L
        generated.indices.forEach { index ->
            val actual = generated[index]
            val expected = reference[index]
            require(actual.width == expected.width && actual.height == expected.height) {
                "Generierte und unabhängige Referenzframes müssen dieselbe Auflösung haben."
            }
            val a = IntArray(actual.width * actual.height)
            val b = IntArray(expected.width * expected.height)
            actual.getPixels(a, 0, actual.width, 0, 0, actual.width, actual.height)
            expected.getPixels(b, 0, expected.width, 0, 0, expected.width, expected.height)
            for (pixel in a.indices) for (shift in intArrayOf(16, 8, 0)) {
                val delta = kotlin.math.abs(((a[pixel] shr shift) and 255) - ((b[pixel] shr shift) and 255)) / 255.0
                absoluteError += delta
                squaredError += delta * delta
                samples++
            }
            if (index > 0) {
                val previousActual = IntArray(actual.width * actual.height)
                val previousExpected = IntArray(expected.width * expected.height)
                generated[index - 1].getPixels(previousActual, 0, actual.width, 0, 0, actual.width, actual.height)
                reference[index - 1].getPixels(previousExpected, 0, expected.width, 0, 0, expected.width, expected.height)
                for (pixel in a.indices) for (shift in intArrayOf(16, 8, 0)) {
                    val actualMotion = ((a[pixel] shr shift) and 255) - ((previousActual[pixel] shr shift) and 255)
                    val expectedMotion = ((b[pixel] shr shift) and 255) - ((previousExpected[pixel] shr shift) and 255)
                    temporalError += kotlin.math.abs(actualMotion - expectedMotion) / 255.0
                    temporalSamples++
                }
            }
        }
        val mae = absoluteError / samples
        val mse = squaredError / samples
        val psnr = if (mse <= 1e-12) 120.0 else -10.0 * ln(mse) / ln(10.0)
        return Triple(mae, psnr, temporalError / temporalSamples.coerceAtLeast(1))
    }

    private fun referenceDigest(manifest: JSONObject): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val pairs = manifest.getJSONArray("pairs")
        for (i in 0 until pairs.length()) {
            val frames = pairs.getJSONObject(i).getJSONArray("frames")
            for (j in 0 until frames.length()) {
                digest.update(frames.getJSONObject(j).getString("sha256").toByteArray(Charsets.UTF_8))
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private fun root(context: Context) =
        File(context.filesDir, "zypher-video-quality-holdout").apply { mkdirs() }

    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().buffered().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private fun writeAtomically(file: File, content: String) {
        val temporary = File(file.parentFile, file.name + ".tmp")
        temporary.writeText(content)
        check(temporary.renameTo(file)) { "Qualitätsbericht konnte nicht atomar gespeichert werden." }
    }
}
