package studio.zypher.rendernode

import android.graphics.Bitmap
import android.graphics.Color
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.security.MessageDigest
import kotlin.math.tanh

/**
 * Experiment 005: two-frame temporal input predicts an object's reappearance
 * after a one-frame opaque occlusion. This is a bounded synthetic capability
 * test, not evidence of general object permanence or real-world understanding.
 */
internal class LearningExperiment005(private val directory: File) {
    private companion object {
        const val PIXELS = 64
        const val INPUTS = PIXELS * 2
        const val RATE = 0.035f
    }

    private data class Sample(val input: FloatArray, val target: FloatArray)
    data class Result(
        val steps: Int, val changed: Int, val parameters: Int, val holdout: Int,
        val baseline: Double, val before: Double, val after: Double,
        val beforeHash: String, val afterHash: String, val reloadHash: String,
        val passed: Boolean
    ) {
        fun asReport() = buildString {
            append("LEARNING EXPERIMENT 005 · OCCLUDED MOTION GENERALIZATION\n")
            append("Task: 8×8 grid, two-frame input, predict reappearance after one opaque occlusion frame\n")
            append("Training: horizontal motion in rows 0–5, both directions, one hidden frame\n")
            append("Holdout: independent trajectories in rows 6–7, never used for training\n")
            append("Training steps: $steps\nChanged parameters: $changed/$parameters\n")
            append("Independent holdout pairs: $holdout\n")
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

    private val weights = FloatArray(INPUTS * PIXELS)
    private val bias = FloatArray(PIXELS)
    private var steps = 0
    private val model = File(directory, "experiment-005-two-frame.bin")

    fun run(): Result {
        directory.mkdirs()
        load()
        val beforeWeights = weights.clone()
        val beforeBias = bias.clone()
        val beforeHash = hash()
        val train = mutableListOf<Sample>()
        val holdout = mutableListOf<Sample>()

        // The wall occupies column 3. The object is visible immediately before
        // the wall, hidden in the middle frame, and visible immediately after.
        for (row in 0..7) for (direction in listOf(1, -1)) {
            val priorX = if (direction == 1) 2 else 4
            val nextX = if (direction == 1) 4 else 2
            val prior = frame(priorX, row, wall = false)
            val hidden = frame(-1, row, wall = true)
            val target = frame(nextX, row, wall = false)
            val sample = Sample(prior + hidden, target)
            if (row <= 5) train += sample else holdout += sample
        }
        require(train.isNotEmpty() && holdout.isNotEmpty())
        val baseline = mse(holdout) { it.input.copyOfRange(PIXELS, INPUTS) }
        val before = mse(holdout) { predict(it.input, beforeWeights, beforeBias) }
        repeat(1200) {
            for (sample in train) trainOne(sample)
        }
        val afterWeights = weights.clone()
        val afterBias = bias.clone()
        val after = mse(holdout) { predict(it.input, afterWeights, afterBias) }
        var changed = 0
        for (i in weights.indices) if (weights[i] != beforeWeights[i]) changed++
        for (i in bias.indices) if (bias[i] != beforeBias[i]) changed++
        save()
        val afterHash = hash()
        val reloaded = LearningExperiment005(directory)
        reloaded.load()
        val reloadHash = reloaded.hash()
        return Result(
            steps, changed, weights.size + bias.size, holdout.size,
            baseline, before, after, beforeHash, afterHash, reloadHash,
            changed > 0 && beforeHash != afterHash && after < baseline &&
                after < before && reloadHash == afterHash
        )
    }

    private fun frame(x: Int, row: Int, wall: Boolean): FloatArray {
        val out = FloatArray(PIXELS) { -1f }
        if (wall) for (y in 0 until 8) out[y * 8 + 3] = 1f
        if (x in 0..7) out[row * 8 + x] = 1f
        return out
    }

    private fun predict(input: FloatArray, w: FloatArray, b: FloatArray): FloatArray =
        FloatArray(PIXELS) { row ->
            var sum = b[row]
            val offset = row * INPUTS
            for (i in 0 until INPUTS) sum += w[offset + i] * input[i]
            tanh(sum)
        }

    private fun trainOne(sample: Sample) {
        for (row in 0 until PIXELS) {
            val offset = row * INPUTS
            var sum = bias[row]
            for (i in 0 until INPUTS) sum += weights[offset + i] * sample.input[i]
            val prediction = tanh(sum)
            val error = prediction - sample.target[row]
            val gradient = (2f / PIXELS) * error * (1f - prediction * prediction)
            for (i in 0 until INPUTS) weights[offset + i] -= RATE * gradient * sample.input[i]
            bias[row] -= RATE * gradient
        }
        steps++
    }

    private fun mse(samples: List<Sample>, predictor: (Sample) -> FloatArray): Double {
        var total = 0.0
        for (sample in samples) {
            val output = predictor(sample)
            for (i in 0 until PIXELS) {
                val e = output[i] - sample.target[i]
                total += e.toDouble() * e
            }
        }
        return total / (samples.size * PIXELS)
    }

    private fun hash(): String {
        val digest = MessageDigest.getInstance("SHA-256")
        for (v in weights + bias) {
            val bits = java.lang.Float.floatToIntBits(v)
            digest.update((bits ushr 24).toByte()); digest.update((bits ushr 16).toByte())
            digest.update((bits ushr 8).toByte()); digest.update(bits.toByte())
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private fun save() {
        val temp = File(model.absolutePath + ".tmp")
        DataOutputStream(temp.outputStream().buffered()).use { out ->
            out.writeInt(0x5A595035); out.writeInt(steps)
            weights.forEach(out::writeFloat); bias.forEach(out::writeFloat)
        }
        check(temp.renameTo(model)) { "Experiment 005 checkpoint could not be committed." }
    }

    internal fun load() {
        if (!model.isFile) return
        DataInputStream(model.inputStream().buffered()).use { input ->
            require(input.readInt() == 0x5A595035) { "Invalid Experiment 005 checkpoint." }
            steps = input.readInt()
            for (i in weights.indices) weights[i] = input.readFloat()
            for (i in bias.indices) bias[i] = input.readFloat()
        }
    }
}
