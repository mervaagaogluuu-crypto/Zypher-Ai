package studio.zypher.rendernode

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.security.MessageDigest
import kotlin.math.tanh

/**
 * Experiment 005: a shared local spatiotemporal filter predicts reappearance
 * after one opaque frame. Spatial weight sharing permits unseen-row holdout.
 * This is a narrow synthetic test, not a general-purpose memory system.
 */
internal class LearningExperiment005(private val directory: File) {
    private companion object {
        const val SIDE = 8
        const val PIXELS = SIDE * SIDE
        const val RADIUS = 2
        const val PATCH = 5 * 5 * 2
        const val RATE = 0.025f
    }
    private data class Sample(val previous: FloatArray, val hidden: FloatArray, val target: FloatArray)
    data class Result(
        val steps: Int, val changed: Int, val parameters: Int, val holdout: Int,
        val baseline: Double, val before: Double, val after: Double,
        val beforeHash: String, val afterHash: String, val reloadHash: String, val passed: Boolean
    ) {
        fun asReport() = buildString {
            append("LEARNING EXPERIMENT 005 · OCCLUDED MOTION GENERALIZATION\n")
            append("Task: 8×8 grid, two-frame temporal input, predict reappearance after one opaque occlusion frame\n")
            append("Training: horizontal motion in rows 0–5, both directions, one hidden frame\n")
            append("Holdout: independent trajectories in rows 6–7, never used for training\n")
            append("Training steps: $steps\nChanged parameters: $changed/$parameters\n")
            append("Independent holdout trajectories: $holdout\n")
            append("Persistence baseline MSE: %.6f\n".format(java.util.Locale.US, baseline))
            append("Model before MSE: %.6f\n".format(java.util.Locale.US, before))
            append("Model after MSE: %.6f\n".format(java.util.Locale.US, after))
            append("Model SHA-256 before: $beforeHash\nModel SHA-256 after: $afterHash\n")
            append("Model SHA-256 after reload: $reloadHash\n")
            append("Checkpoint reload verified: ${if (afterHash == reloadHash) "YES" else "NO"}\n")
            append("Result: ${if (passed) "PASS" else "NOT YET PASSED"}\n")
            append("Interpretation: one-frame synthetic occlusion only; no claim of general reasoning, real-world object permanence or video understanding.")
        }
    }

    private val weights = FloatArray(PATCH)
    private var bias = 0f
    private var steps = 0
    private val model = File(directory, "experiment-005-spatiotemporal.bin")

    fun run(): Result {
        directory.mkdirs()
        load()
        val beforeWeights = weights.clone()
        val beforeBias = bias
        val beforeHash = hash()
        val training = mutableListOf<Sample>()
        val holdout = mutableListOf<Sample>()
        for (row in 0..7) for (direction in listOf(1, -1)) {
            val priorX = if (direction == 1) 2 else 4
            val nextX = if (direction == 1) 4 else 2
            val sample = Sample(
                frame(priorX, row, false),
                frame(-1, row, true),
                frame(nextX, row, false)
            )
            if (row <= 5) training += sample else holdout += sample
        }
        require(training.isNotEmpty() && holdout.isNotEmpty())
        val baseline = mse(holdout) { _, hidden, _ -> hidden }
        val before = mse(holdout) { previous, hidden, _ -> predict(previous, hidden, beforeWeights, beforeBias) }
        repeat(1800) {
            for (sample in training) train(sample)
        }
        val afterWeights = weights.clone()
        val afterBias = bias
        val after = mse(holdout) { previous, hidden, _ -> predict(previous, hidden, afterWeights, afterBias) }
        var changed = if (bias != beforeBias) 1 else 0
        for (i in weights.indices) if (weights[i] != beforeWeights[i]) changed++
        save()
        val afterHash = hash()
        val restored = LearningExperiment005(directory)
        restored.load()
        val reloadHash = restored.hash()
        return Result(
            steps, changed, weights.size + 1, holdout.size, baseline, before, after,
            beforeHash, afterHash, reloadHash,
            changed > 0 && beforeHash != afterHash && after < baseline && after < before && reloadHash == afterHash
        )
    }

    private fun frame(x: Int, row: Int, wall: Boolean): FloatArray {
        val out = FloatArray(PIXELS) { -1f }
        if (wall) for (y in 0 until SIDE) out[y * SIDE + 3] = 1f
        if (x in 0 until SIDE) out[row * SIDE + x] = 1f
        return out
    }

    private fun patch(previous: FloatArray, hidden: FloatArray, x: Int, y: Int): FloatArray {
        val out = FloatArray(PATCH)
        var index = 0
        for (frame in listOf(previous, hidden)) {
            for (dy in -RADIUS..RADIUS) for (dx in -RADIUS..RADIUS) {
                val sx = (x + dx).coerceIn(0, SIDE - 1)
                val sy = (y + dy).coerceIn(0, SIDE - 1)
                out[index++] = frame[sy * SIDE + sx]
            }
        }
        return out
    }

    private fun predict(previous: FloatArray, hidden: FloatArray, w: FloatArray, b: Float): FloatArray =
        FloatArray(PIXELS) { pixel ->
            val x = pixel % SIDE
            val y = pixel / SIDE
            val p = patch(previous, hidden, x, y)
            var sum = b
            for (i in w.indices) sum += w[i] * p[i]
            tanh(sum)
        }

    private fun train(sample: Sample) {
        for (pixel in 0 until PIXELS) {
            val p = patch(sample.previous, sample.hidden, pixel % SIDE, pixel / SIDE)
            var sum = bias
            for (i in weights.indices) sum += weights[i] * p[i]
            val prediction = tanh(sum)
            val error = prediction - sample.target[pixel]
            val gradient = (2f / PIXELS) * error * (1f - prediction * prediction)
            for (i in weights.indices) weights[i] -= RATE * gradient * p[i]
            bias -= RATE * gradient
        }
        steps++
    }

    private fun mse(
        samples: List<Sample>,
        predictor: (FloatArray, FloatArray, FloatArray) -> FloatArray
    ): Double {
        var total = 0.0
        for (sample in samples) {
            val output = predictor(sample.previous, sample.hidden, sample.target)
            for (i in 0 until PIXELS) {
                val error = output[i] - sample.target[i]
                total += error.toDouble() * error
            }
        }
        return total / (samples.size * PIXELS)
    }

    private fun hash(): String {
        val digest = MessageDigest.getInstance("SHA-256")
        for (value in weights + bias) {
            val bits = java.lang.Float.floatToIntBits(value)
            digest.update((bits ushr 24).toByte()); digest.update((bits ushr 16).toByte())
            digest.update((bits ushr 8).toByte()); digest.update(bits.toByte())
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private fun save() {
        val temp = File(model.absolutePath + ".tmp")
        DataOutputStream(temp.outputStream().buffered()).use { out ->
            out.writeInt(0x5A595035); out.writeInt(steps)
            weights.forEach(out::writeFloat); out.writeFloat(bias)
        }
        check(temp.renameTo(model)) { "Experiment 005 checkpoint could not be committed." }
    }

    internal fun load() {
        if (!model.isFile) return
        DataInputStream(model.inputStream().buffered()).use { input ->
            require(input.readInt() == 0x5A595035) { "Invalid Experiment 005 checkpoint." }
            steps = input.readInt()
            for (i in weights.indices) weights[i] = input.readFloat()
            bias = input.readFloat()
        }
    }
}
