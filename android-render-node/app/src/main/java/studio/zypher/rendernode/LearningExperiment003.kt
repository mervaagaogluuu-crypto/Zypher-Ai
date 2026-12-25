package studio.zypher.rendernode

import android.graphics.Bitmap
import android.graphics.Color
import java.io.File
import kotlin.math.max

/**
 * Experiment 003 tests compositional generalization.
 *
 * The learner sees each object independently: a bright object moves right,
 * and a gray object moves down. It is evaluated only on frames containing
 * both objects simultaneously, with speed pairings never seen together.
 */
internal class LearningExperiment003(private val directory: File) {
    data class Result(
        val trainingSteps: Long,
        val changedParameters: Int,
        val parameterCount: Int,
        val holdoutPairs: Int,
        val baselineMse: Double,
        val beforeMse: Double,
        val afterMse: Double,
        val baselineGainPercent: Double,
        val beforeGainPercent: Double,
        val beforeHash: String,
        val afterHash: String,
        val reloadedHash: String,
        val passed: Boolean
    ) {
        fun asReport(): String = buildString {
            append("LEARNING EXPERIMENT 003 · TWO-OBJECT COMPOSITIONAL GENERALIZATION\n")
            append("Task: 8×8 grid, next-frame prediction with two distinct objects\n")
            append("Training: bright object RIGHT, gray object DOWN · each trained alone · speeds 1 and 2\n")
            append("Holdout: both objects together · unseen joint speed pairs (1,2) and (2,1)\n")
            append("Training steps: ").append(trainingSteps).append("\n")
            append("Changed parameters: ").append(changedParameters).append("/").append(parameterCount).append("\n")
            append("Independent two-object holdout pairs: ").append(holdoutPairs).append("\n")
            append("Persistence baseline MSE: ").append("%.6f".format(java.util.Locale.US, baselineMse)).append("\n")
            append("Model before training MSE: ").append("%.6f".format(java.util.Locale.US, beforeMse)).append("\n")
            append("Model after training MSE: ").append("%.6f".format(java.util.Locale.US, afterMse)).append("\n")
            append("Improvement vs baseline: ").append("%.2f%%".format(java.util.Locale.US, baselineGainPercent)).append("\n")
            append("Improvement vs initial model: ").append("%.2f%%".format(java.util.Locale.US, beforeGainPercent)).append("\n")
            append("Model SHA-256 before: ").append(beforeHash).append("\n")
            append("Model SHA-256 after: ").append(afterHash).append("\n")
            append("Model SHA-256 after reload: ").append(reloadedHash).append("\n")
            append("Checkpoint reload verified: ").append(if (afterHash == reloadedHash) "YES" else "NO").append("\n")
            append("Result: ").append(if (passed) "PASS" else "NOT YET PASSED").append("\n")
            append("Interpretation: compositional prediction on a synthetic two-object grid only; no claim of general video understanding or generation.")
        }
    }

    private val learner = StreamingTemporalLearner(directory)

    fun run(): Result {
        val before = learner.captureSnapshot()
        val holdout = mutableListOf<TemporalValidationSample>()

        // Train each identity and its motion rule separately. No training frame
        // ever contains both objects, so object co-occurrence is fully held out.
        repeat(4) {
            for (objectIndex in 0..1) {
                val (dx, dy) = if (objectIndex == 0) 1 to 0 else 0 to 1
                for (speed in 1..2) {
                    for (startY in 0..7) {
                        for (startX in 0..7) {
                            learner.beginClip()
                            for (step in 0..7) {
                                val x = (startX + dx * speed * step).mod(8)
                                val y = (startY + dy * speed * step).mod(8)
                                val bitmap = singleObjectFrame(x, y, objectIndex == 0)
                                try {
                                    learner.observeWithHoldout(bitmap, true)
                                } finally {
                                    bitmap.recycle()
                                }
                            }
                            learner.endClip()
                        }
                    }
                }
            }
        }

        // Test the two learned motion rules compositionally. Each object starts
        // three cells apart on both axes; these trajectories do not collide.
        // The joint speed pairings (bright 1 / gray 2 and bright 2 / gray 1)
        // were never present in training because training clips had one object.
        for ((brightSpeed, graySpeed) in listOf(1 to 2, 2 to 1)) {
            for (startY in 0..7) {
                for (startX in 0..7) {
                    val grayStartX = (startX + 3).mod(8)
                    val grayStartY = (startY + 3).mod(8)
                    learner.beginClip()
                    for (step in 0..7) {
                        val brightX = (startX + brightSpeed * step).mod(8)
                        val brightY = startY
                        val grayX = grayStartX
                        val grayY = (grayStartY + graySpeed * step).mod(8)
                        check(brightX != grayX || brightY != grayY) {
                            "Synthetic holdout objects unexpectedly collided."
                        }
                        val bitmap = twoObjectFrame(brightX, brightY, grayX, grayY)
                        try {
                            learner.observeWithHoldout(bitmap, false)?.let(holdout::add)
                        } finally {
                            bitmap.recycle()
                        }
                    }
                    learner.endClip()
                }
            }
        }

        require(holdout.isNotEmpty()) { "Independent two-object holdout set is empty." }
        val baseline = persistenceBaselineMse(holdout)
        val beforeLoss = learner.evaluate(before, holdout)
            ?: error("Initial two-object holdout evaluation failed.")
        val afterSnapshot = learner.captureSnapshot()
        val afterLoss = learner.evaluate(afterSnapshot, holdout)
            ?: error("Final two-object holdout evaluation failed.")
        val delta = learner.measureChange(before)
        learner.save()
        val reloadedHash = StreamingTemporalLearner(directory).captureSnapshot().sha256

        val baselineGain = if (baseline > 0.0) (baseline - afterLoss) / baseline * 100.0 else 0.0
        val beforeGain = if (beforeLoss > 0.0) (beforeLoss - afterLoss) / beforeLoss * 100.0 else 0.0
        return Result(
            trainingSteps = learner.trainingSteps,
            changedParameters = delta.changedParameters,
            parameterCount = delta.parameterCount,
            holdoutPairs = holdout.size,
            baselineMse = baseline,
            beforeMse = beforeLoss,
            afterMse = afterLoss,
            baselineGainPercent = baselineGain,
            beforeGainPercent = beforeGain,
            beforeHash = delta.beforeSha256,
            afterHash = delta.afterSha256,
            reloadedHash = reloadedHash,
            passed = delta.changedParameters > 0 &&
                delta.beforeSha256 != delta.afterSha256 &&
                afterLoss < baseline && afterLoss < beforeLoss &&
                reloadedHash == delta.afterSha256
        )
    }

    private fun singleObjectFrame(x: Int, y: Int, bright: Boolean): Bitmap =
        Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888).apply {
            eraseColor(Color.BLACK)
            setPixel(x, y, if (bright) Color.WHITE else Color.rgb(192, 192, 192))
        }

    private fun twoObjectFrame(brightX: Int, brightY: Int, grayX: Int, grayY: Int): Bitmap =
        Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888).apply {
            eraseColor(Color.BLACK)
            setPixel(brightX, brightY, Color.WHITE)
            setPixel(grayX, grayY, Color.rgb(192, 192, 192))
        }

    private fun persistenceBaselineMse(samples: List<TemporalValidationSample>): Double {
        var total = 0.0
        for (sample in samples) {
            var loss = 0.0
            for (index in sample.input.indices) {
                val error = sample.input[index].toDouble() - sample.target[index].toDouble()
                loss += error * error
            }
            total += loss / max(1, sample.input.size)
        }
        return total / samples.size
    }
}
