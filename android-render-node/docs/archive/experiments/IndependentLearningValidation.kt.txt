package studio.zypher.rendernode

import android.graphics.Bitmap
import android.graphics.Color
import java.io.File

/**
 * Read-only validation of the persisted on-device learner.
 * A PASS is evidence of synthetic holdout transfer, not proof of general intelligence.
 * This class never trains, saves, or overwrites model parameters.
 */
internal class IndependentLearningValidation(private val trainingDirectory: File) {
    data class Result(
        val sampleCount: Int, val trainingSteps: Long, val modelHashBefore: String,
        val modelHashAfterReload: String, val modelMse: Double,
        val persistenceMse: Double, val zeroMse: Double,
        val beatsPersistence: Boolean, val beatsZero: Boolean,
        val checkpointUnchanged: Boolean, val passed: Boolean
    ) {
        fun asReport(): String = buildString {
            append("INDEPENDENT LEARNING VALIDATION · READ ONLY\n")
            append("Holdout-Paare: $sampleCount\n")
            append("Trainingsschritte (unverändert): $trainingSteps\n")
            append("Modell-MSE: %.6f\n".format(java.util.Locale.US, modelMse))
            append("Persistence-Baseline: %.6f\n".format(java.util.Locale.US, persistenceMse))
            append("Zero-Baseline: %.6f\n".format(java.util.Locale.US, zeroMse))
            append("Modell schlägt Persistence: $beatsPersistence\n")
            append("Modell schlägt Zero-Baseline: $beatsZero\n")
            append("Checkpoint-Hash vorher: $modelHashBefore\n")
            append("Checkpoint-Hash nach Reload: $modelHashAfterReload\n")
            append("Checkpoint unverändert: $checkpointUnchanged\n")
            append("Ergebnis: ${if (passed) "PASS · GENERALISIERUNGSINDIZ" else "NICHT BESTANDEN · KEIN AUSREICHENDER NACHWEIS"}\n")
            append("\nEinordnung: Synthetischer, vom Training getrennter Test auf unbekannten Bewegungssequenzen. ")
            append("Ein PASS belegt nur, dass der aktuelle Checkpoint diese Holdout-Aufgaben besser als beide Baselines löst. ")
            append("Er beweist weder allgemeines Videoverständnis noch mehrsekündiges Gedächtnis, logisches Denken oder Videogenerierung. ")
            append("Der Test verändert und speichert keine Modellparameter.\n")
        }
    }

    fun run(): Result {
        val learner = StreamingTemporalLearner(trainingDirectory)
        val before = learner.captureSnapshot()
        val stepsBefore = learner.trainingSteps
        val samples = buildHoldout(learner)
        check(samples.size >= 32) { "Unabhängiger Holdout ist unvollständig: ${samples.size} Paare." }
        val modelMse = learner.evaluate(before, samples)
            ?: error("Modell-Holdout konnte nicht ausgewertet werden.")
        val persistenceMse = samples.map { sample ->
            sample.input.indices.map { index ->
                val error = sample.input[index] - sample.target[index]
                error * error
            }.average()
        }.average()
        val zeroMse = samples.map { sample -> sample.target.map { value -> value * value }.average() }.average()
        val reloaded = StreamingTemporalLearner(trainingDirectory).captureSnapshot()
        val stepsAfter = StreamingTemporalLearner(trainingDirectory).trainingSteps
        val unchanged = before.sha256 == reloaded.sha256 && stepsBefore == stepsAfter
        val beatsPersistence = modelMse < persistenceMse
        val beatsZero = modelMse < zeroMse
        return Result(samples.size, stepsBefore, before.sha256, reloaded.sha256, modelMse,
            persistenceMse, zeroMse, beatsPersistence, beatsZero, unchanged,
            unchanged && beatsPersistence && beatsZero)
    }

    private fun buildHoldout(learner: StreamingTemporalLearner): List<TemporalValidationSample> {
        val result = mutableListOf<TemporalValidationSample>()
        val directions = listOf(1 to 0, -1 to 0, 0 to 1, 0 to -1)
        directions.forEachIndexed { directionIndex, direction ->
            repeat(12) { sampleIndex ->
                val seed = 10_000 + directionIndex * 997 + sampleIndex * 31
                val startX = (seed * 7 + 3) % 8
                val startY = (seed * 11 + 5) % 8
                learner.beginClip()
                repeat(6) { frame ->
                    val bitmap = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)
                    bitmap.eraseColor(Color.BLACK)
                    val cellX = ((startX + direction.first * frame) % 8 + 8) % 8
                    val cellY = ((startY + direction.second * frame) % 8 + 8) % 8
                    for (py in cellY * 8 until (cellY + 1) * 8) {
                        for (px in cellX * 8 until (cellX + 1) * 8) bitmap.setPixel(px, py, Color.WHITE)
                    }
                    try { learner.observeWithHoldout(bitmap, false)?.let(result::add) }
                    finally { bitmap.recycle() }
                }
                learner.endClip()
            }
        }
        return result
    }
}