package studio.zypher.rendernode

import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * Immutable before/after generalization proof for a video that is never used for training.
 * The same video SHA-256 keys both phases; only model weights may differ.
 */
internal object ZypherTemporalHoldoutProof {
    enum class Phase(val suffix: String) {
        BEFORE_TRAINING("before"),
        AFTER_TRAINING("after")
    }

    fun assertTrainingAllowed(trainingDirectory: File, videoSha256: String) {
        require(videoSha256.matches(Regex("(?i)[a-f0-9]{64}"))) { "Video-SHA-256 ist ungültig." }
        val baseline = File(
            File(trainingDirectory, "independent-holdout-proof"),
            videoSha256.lowercase() + ".before.json"
        )
        check(!baseline.exists()) {
            "Dieses Video ist als unabhängiges Holdout registriert und darf nicht als Trainingsmaterial verwendet werden."
        }
    }

    fun record(
        trainingDirectory: File,
        phase: Phase,
        videoSha256: String,
        modelSha256: String,
        trainingSteps: Long,
        sampleCount: Int,
        predictionMse: Double
    ): JSONObject {
        require(videoSha256.matches(Regex("(?i)[a-f0-9]{64}"))) { "Prüfvideo-SHA-256 ist ungültig." }
        require(modelSha256.matches(Regex("(?i)[a-f0-9]{64}"))) { "Modell-SHA-256 ist ungültig." }
        require(trainingSteps >= 0L && sampleCount >= 2 && predictionMse.isFinite()) {
            "Unvollständige oder ungültige Holdout-Messung."
        }
        val directory = File(trainingDirectory, "independent-holdout-proof").apply { mkdirs() }
        val beforeFile = File(directory, videoSha256.lowercase() + ".before.json")
        val afterFile = File(directory, videoSha256.lowercase() + ".after.json")
        val destination = if (phase == Phase.BEFORE_TRAINING) beforeFile else afterFile
        check(!destination.exists()) { "Diese Holdout-Messphase ist unveränderlich und wurde bereits gespeichert." }

        val before = if (phase == Phase.AFTER_TRAINING) {
            check(beforeFile.isFile) { "Vorher-Baseline fehlt. Zuerst dasselbe unbekannte Prüfvideo als Baseline messen." }
            JSONObject(beforeFile.readText()).also {
                check(it.optString("videoSha256") == videoSha256.lowercase()) { "Prüfvideo stimmt nicht mit der Baseline überein." }
                check(it.optInt("sampleCount") == sampleCount) { "Anzahl der Holdout-Paare hat sich geändert." }
                check(!it.optString("modelSha256").equals(modelSha256, true)) {
                    "Modellhash ist unverändert. Zwischen Baseline und Nachher-Messung wurde kein neues Modell gespeichert."
                }
            }
        } else null

        val report = JSONObject()
            .put("schemaVersion", 1)
            .put("phase", phase.name)
            .put("split", "independent_unseen_video_holdout")
            .put("trainingEligible", false)
            .put("videoSha256", videoSha256.lowercase())
            .put("modelSha256", modelSha256.lowercase())
            .put("trainingSteps", trainingSteps)
            .put("sampleCount", sampleCount)
            .put("temporalPredictionMse", predictionMse)
            .put("deltaMseVsBefore", before?.let { predictionMse - it.optDouble("temporalPredictionMse") })
            .put("improvedVsBefore", before?.let { predictionMse < it.optDouble("temporalPredictionMse") } ?: JSONObject.NULL)
            .put("metricsAreSemanticPromptScore", false)
            .put("createdAtEpochMs", System.currentTimeMillis())

        val temporary = File(directory, destination.name + ".tmp")
        FileOutputStream(temporary).use { output ->
            output.write(report.toString(2).toByteArray(Charsets.UTF_8))
            output.fd.sync()
        }
        try {
            Files.move(temporary.toPath(), destination.toPath(), StandardCopyOption.ATOMIC_MOVE)
        } catch (error: Exception) {
            temporary.delete()
            throw IllegalStateException("Holdout-Bericht konnte nicht atomar gespeichert werden.", error)
        }
        return report
    }
}
