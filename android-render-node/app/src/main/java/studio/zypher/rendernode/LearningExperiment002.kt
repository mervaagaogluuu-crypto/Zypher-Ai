package studio.zypher.rendernode

import android.graphics.Bitmap
import android.graphics.Color
import java.io.File
import kotlin.math.max

/**
 * Experiment 002 tests directional generalization, not merely new coordinates.
 * The model sees right/down trajectories at speeds 1 and 2. Left/up trajectories
 * are generated only after training and are used exclusively for evaluation.
 */
internal class LearningExperiment002(private val directory: File) {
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
            append("LEARNING EXPERIMENT 002 · UNSEEN DIRECTION GENERALIZATION\n")
            append("Task: 8×8 grid, next-frame prediction\n")
            append("Training directions: RIGHT, DOWN · speeds 1 and 2\n")
            append("Holdout directions: LEFT, UP · speeds 1 and 2 (never trained)\n")
            append("Training steps: ").append(trainingSteps).append("\n")
            append("Changed parameters: ").append(changedParameters).append("/").append(parameterCount).append("\n")
            append("Independent directional holdout pairs: ").append(holdoutPairs).append("\n")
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
            append("Interpretation: directional generalization on a synthetic grid only; no claim of general video understanding or generation.")
        }
    }

    private val learner = StreamingTemporalLearner(directory)

    fun run(): Result {
        val before = learner.captureSnapshot()
        val holdout = mutableListOf<TemporalValidationSample>()

        // Train only on right/down directions. Every start cell and both speeds
        // are represented; no left/up frame pair enters a gradient update.
        repeat(4) {
            for ((dx, dy) in listOf(1 to 0, 0 to 1)) {
                for (speed in 1..2) {
                    for (startY in 0..7) {
                        for (startX in 0..7) {
                            learner.beginClip()
                            for (step in 0..7) {
                                val x = (startX + dx * speed * step).mod(8)
                                val y = (startY + dy * speed * step).mod(8)
                                val bitmap = frame(x, y)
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

        // Entire directions are held out. These pairs are created only after
        // training and never passed to observeWithHoldout(..., true).
        for ((dx, dy) in listOf(-1 to 0, 0 to -1)) {
            for (speed in 1..2) {
                for (startY in 0..7) {
                    for (startX in 0..7) {
                        learner.beginClip()
                        for (step in 0..7) {
                            val x = (startX + dx * speed * step).mod(8)
                            val y = (startY + dy * speed * step).mod(8)
                            val bitmap = frame(x, y)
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
        }

        require(holdout.isNotEmpty()) { "Independent directional holdout set is empty." }
        val baseline = persistenceBaselineMse(holdout)
        val beforeLoss = learner.evaluate(before, holdout)
            ?: error("Initial directional holdout evaluation failed.")
        val afterSnapshot = learner.captureSnapshot()
        val afterLoss = learner.evaluate(afterSnapshot, holdout)
            ?: error("Final directional holdout evaluation failed.")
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

    private fun frame(x: Int, y: Int): Bitmap =
        Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888).apply {
            eraseColor(Color.BLACK)
            setPixel(x, y, Color.WHITE)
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
