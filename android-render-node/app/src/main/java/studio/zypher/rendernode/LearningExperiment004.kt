package studio.zypher.rendernode

import android.graphics.Bitmap
import android.graphics.Color
import java.io.File
import kotlin.math.max

/**
 * Experiment 004 tests whether three independently learned motion rules can
 * be composed in a simultaneous scene with joint speed combinations withheld.
 */
internal class LearningExperiment004(private val directory: File) {
    private data class Rule(val dx: Int, val dy: Int, val color: Int, val label: String)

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
            append("LEARNING EXPERIMENT 004 · THREE-OBJECT COMPOSITIONAL GENERALIZATION\n")
            append("Task: 8×8 grid, next-frame prediction with three distinct objects\n")
            append("Training: bright RIGHT, gray DOWN, dark-gray LEFT · each trained alone · speeds 1 and 2\n")
            append("Holdout: all three objects together · unseen joint speed triples (1,2,1) and (2,1,2)\n")
            append("Training steps: ").append(trainingSteps).append("\n")
            append("Changed parameters: ").append(changedParameters).append("/").append(parameterCount).append("\n")
            append("Independent three-object holdout pairs: ").append(holdoutPairs).append("\n")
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
            append("Interpretation: compositional prediction on a synthetic three-object grid only; no claim of general reasoning, video understanding or generation.")
        }
    }

    private val learner = StreamingTemporalLearner(directory)
    private val rules = listOf(
        Rule(1, 0, Color.WHITE, "bright RIGHT"),
        Rule(0, 1, Color.rgb(192, 192, 192), "gray DOWN"),
        Rule(-1, 0, Color.rgb(96, 96, 96), "dark-gray LEFT")
    )

    fun run(): Result {
        val before = learner.captureSnapshot()
        val holdout = mutableListOf<TemporalValidationSample>()

        // Each rule is trained alone. No training frame contains co-occurring
        // objects, and all three joint speed combinations remain unseen.
        repeat(4) {
            for (rule in rules) {
                for (speed in 1..2) {
                    for (startY in 0..7) {
                        for (startX in 0..7) {
                            learner.beginClip()
                            for (step in 0..7) {
                                val x = (startX + rule.dx * speed * step).mod(8)
                                val y = (startY + rule.dy * speed * step).mod(8)
                                val bitmap = singleObjectFrame(x, y, rule.color)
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

        // All three objects are evaluated together. Offset starts plus the
        // selected unseen speed triples are checked for collisions explicitly.
        for ((brightSpeed, graySpeed, darkSpeed) in listOf(
            Triple(1, 2, 1),
            Triple(2, 1, 2)
        )) {
            for (startY in 0..7) {
                for (startX in 0..7) {
                    val grayStartX = (startX + 2).mod(8)
                    val grayStartY = (startY + 2).mod(8)
                    val darkStartX = (startX + 5).mod(8)
                    val darkStartY = (startY + 5).mod(8)
                    learner.beginClip()
                    for (step in 0..7) {
                        val brightX = (startX + brightSpeed * step).mod(8)
                        val brightY = startY
                        val grayX = grayStartX
                        val grayY = (grayStartY + graySpeed * step).mod(8)
                        val darkX = (darkStartX - darkSpeed * step).mod(8)
                        val darkY = darkStartY
                        val positions = listOf(brightX to brightY, grayX to grayY, darkX to darkY)
                        check(positions.distinct().size == 3) {
                            "Synthetic holdout objects unexpectedly collided."
                        }
                        val bitmap = threeObjectFrame(
                            brightX, brightY, grayX, grayY, darkX, darkY
                        )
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

        require(holdout.isNotEmpty()) { "Independent three-object holdout set is empty." }
        val baseline = persistenceBaselineMse(holdout)
        val beforeLoss = learner.evaluate(before, holdout)
            ?: error("Initial three-object holdout evaluation failed.")
        val afterSnapshot = learner.captureSnapshot()
        val afterLoss = learner.evaluate(afterSnapshot, holdout)
            ?: error("Final three-object holdout evaluation failed.")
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

    private fun singleObjectFrame(x: Int, y: Int, color: Int): Bitmap =
        Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888).apply {
            eraseColor(Color.BLACK)
            setPixel(x, y, color)
        }

    private fun threeObjectFrame(
        brightX: Int, brightY: Int,
        grayX: Int, grayY: Int,
        darkX: Int, darkY: Int
    ): Bitmap = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888).apply {
        eraseColor(Color.BLACK)
        setPixel(brightX, brightY, Color.WHITE)
        setPixel(grayX, grayY, Color.rgb(192, 192, 192))
        setPixel(darkX, darkY, Color.rgb(96, 96, 96))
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
