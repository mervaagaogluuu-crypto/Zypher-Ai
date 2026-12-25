package studio.zypher.rendernode

import android.graphics.Bitmap
import android.graphics.Color
import java.io.File
import kotlin.math.max

/**
 * Learning Experiment 001: next-frame prediction for a dot moving one cell right.
 *
 * Training uses rows 0..5. Holdout uses unseen rows 6..7, so the exact test
 * frames and their transitions are never used for gradient updates. The
 * persistence baseline predicts that the dot stays where it was.
 *
 * This is a deliberately small, reproducible capability test, not a video
 * generator or evidence of general visual intelligence.
 */
internal class LearningExperiment001(directory: File) {
    data class Result(
        val trainingSteps: Long,
        val changedParameters: Int,
        val parameterCount: Int,
        val validationPairs: Int,
        val baselineMse: Double,
        val beforeMse: Double,
        val afterMse: Double,
        val improvementVsBaselinePercent: Double,
        val improvementVsBeforePercent: Double,
        val beforeHash: String,
        val afterHash: String,
        val passed: Boolean
    ) {
        fun asReport(): String = buildString {
            append("LEARNING EXPERIMENT 001 · NEXT-FRAME PREDICTION\n")
            append("Task: 8×8 grid, moving point, one-cell right shift\n")
            append("Training rows: 0–5 · Holdout rows: 6–7 (not trained)\n")
            append("Training steps: ").append(trainingSteps).append("\n")
            append("Changed parameters: ").append(changedParameters).append("/").append(parameterCount).append("\n")
            append("Independent holdout pairs: ").append(validationPairs).append("\n")
            append("Baseline (copy previous frame) MSE: ").append("%.6f".format(java.util.Locale.US, baselineMse)).append("\n")
            append("Model before training MSE: ").append("%.6f".format(java.util.Locale.US, beforeMse)).append("\n")
            append("Model after training MSE: ").append("%.6f".format(java.util.Locale.US, afterMse)).append("\n")
            append("Improvement vs baseline: ").append("%.2f%%".format(java.util.Locale.US, improvementVsBaselinePercent)).append("\n")
            append("Improvement vs initial model: ").append("%.2f%%".format(java.util.Locale.US, improvementVsBeforePercent)).append("\n")
            append("Model SHA-256 before: ").append(beforeHash).append("\n")
            append("Model SHA-256 after: ").append(afterHash).append("\n")
            append("Result: ").append(if (passed) "PASS" else "NOT YET PASSED").append("\n")
            append("Interpretation: narrow synthetic motion task only; no claim of general video understanding or generation.")
        }
    }

    private val learner = StreamingTemporalLearner(directory)

    fun run(): Result {
        val before = learner.captureSnapshot()
        val holdout = mutableListOf<TemporalValidationSample>()

        // Train on six rows only. Each training clip is an independent circular
        // trajectory so every source cell in those rows has a known successor.
        repeat(12) {
            for (row in 0..5) {
                for (startColumn in 0..7) {
                    learner.beginClip()
                    for (step in 0..7) {
                        val bitmap = frame(row, (startColumn + step) % 8)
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

        // Holdout rows 6 and 7 are unseen during training. Keep only the tiny
        // 64-value feature pairs in memory; no source frames are persisted.
        for (row in 6..7) {
            for (startColumn in 0..7) {
                learner.beginClip()
                for (step in 0..7) {
                    val bitmap = frame(row, (startColumn + step) % 8)
                    try {
                        learner.observeWithHoldout(bitmap, false)?.let(holdout::add)
                    } finally {
                        bitmap.recycle()
                    }
                }
                learner.endClip()
            }
        }

        require(holdout.isNotEmpty()) { "Independent holdout set is empty." }
        val baseline = persistenceBaselineMse(holdout)
        val beforeLoss = learner.evaluate(before, holdout)
            ?: error("Initial holdout evaluation failed.")
        val afterSnapshot = learner.captureSnapshot()
        val afterLoss = learner.evaluate(afterSnapshot, holdout)
            ?: error("Final holdout evaluation failed.")
        val delta = learner.measureChange(before)
        learner.save()

        val baselineGain = if (baseline > 0.0) (baseline - afterLoss) / baseline * 100.0 else 0.0
        val beforeGain = if (beforeLoss > 0.0) (beforeLoss - afterLoss) / beforeLoss * 100.0 else 0.0
        return Result(
            trainingSteps = learner.trainingSteps,
            changedParameters = delta.changedParameters,
            parameterCount = delta.parameterCount,
            validationPairs = holdout.size,
            baselineMse = baseline,
            beforeMse = beforeLoss,
            afterMse = afterLoss,
            improvementVsBaselinePercent = baselineGain,
            improvementVsBeforePercent = beforeGain,
            beforeHash = delta.beforeSha256,
            afterHash = delta.afterSha256,
            passed = delta.changedParameters > 0 &&
                delta.beforeSha256 != delta.afterSha256 &&
                afterLoss < baseline && afterLoss < beforeLoss
        )
    }

    private fun frame(row: Int, column: Int): Bitmap =
        Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888).apply {
            eraseColor(Color.BLACK)
            setPixel(column, row, Color.WHITE)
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
