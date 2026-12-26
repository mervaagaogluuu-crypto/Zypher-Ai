package studio.zypher.rendernode

import android.graphics.Bitmap
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import kotlin.math.sqrt
import kotlin.math.tanh

/**
 * Small on-device proof-of-concept learner.
 *
 * It trains a 64-to-64 temporal luminance predictor from consecutive streamed
 * frames. Only model weights, bias and training metrics are persisted.
 * No frame, video, embedding or per-clip tensor is written to disk.
 *
 * This is a genuine trainable toy model for validating the learning lifecycle,
 * not Zypher's future diffusion/video-generation model.
 */
internal data class TemporalModelSnapshot(
    val sha256: String,
    val parameterL2Norm: Double,
    internal val weights: FloatArray,
    internal val bias: FloatArray
)

internal data class TemporalValidationSample(
    internal val input: FloatArray,
    internal val target: FloatArray
)

internal data class TemporalModelDelta(
    val beforeSha256: String,
    val afterSha256: String,
    val changedParameters: Int,
    val parameterCount: Int,
    val l2Delta: Double
)

internal class StreamingTemporalLearner(private val directory: File) {
    companion object {
        private const val MAGIC = 0x5A595031 // ZYP1
        private const val FORMAT_VERSION = 1
        private const val SIDE = 8
        private const val FEATURES = SIDE * SIDE
        private const val LEARNING_RATE = 0.015f
        private const val WEIGHT_DECAY = 0.0001f
    }

    private val weights = FloatArray(FEATURES * FEATURES)
    private val bias = FloatArray(FEATURES)
    private var previous: FloatArray? = null
    var trainingSteps: Long = 0L
        private set
    var lastLoss: Float = 0f
        private set
    var lastGradientL2: Double = 0.0
        private set
    var lastGradientFinite: Boolean = true
        private set
    var optimizerUpdates: Long = 0L
        private set

    private val modelFile = File(directory, "streaming-temporal-model-v001.bin")

    init {
        directory.mkdirs()
        load()
    }

    fun beginClip() {
        previous = null
    }

    /**
     * Adds a consecutive-frame pair either to training or to a bounded in-memory
     * holdout set. Holdout pairs never update weights.
     */
    fun observeWithHoldout(bitmap: Bitmap, trainCurrentPair: Boolean): TemporalValidationSample? {
        val current = toFeatures(bitmap)
        val prior = previous
        previous = current
        if (prior == null) return null
        if (trainCurrentPair) {
            train(prior, current)
            return null
        }
        return TemporalValidationSample(prior.clone(), current.clone())
    }

    /** Evaluates fixed holdout pairs against an immutable model snapshot or current weights. */
    fun evaluate(snapshot: TemporalModelSnapshot, samples: List<TemporalValidationSample>): Double? {
        if (samples.isEmpty()) return null
        require(snapshot.weights.size == weights.size && snapshot.bias.size == bias.size) {
            "Validierungs-Snapshot passt nicht zur Modellstruktur."
        }
        var totalLoss = 0.0
        for (sample in samples) {
            var loss = 0.0
            for (row in 0 until FEATURES) {
                val base = row * FEATURES
                var activation = snapshot.bias[row]
                for (column in 0 until FEATURES) activation += snapshot.weights[base + column] * sample.input[column]
                val prediction = tanh(activation)
                val error = prediction - sample.target[row]
                loss += error.toDouble() * error.toDouble()
            }
            totalLoss += loss / FEATURES
        }
        return totalLoss / samples.size
    }

    fun endClip() {
        previous = null
    }

    /** Captures a copy of every trainable parameter and a stable content hash. */
    fun captureSnapshot(): TemporalModelSnapshot {
        val weightCopy = weights.clone()
        val biasCopy = bias.clone()
        val digest = MessageDigest.getInstance("SHA-256")
        var squaredNorm = 0.0
        fun add(values: FloatArray) {
            for (value in values) {
                val bits = java.lang.Float.floatToIntBits(value)
                digest.update((bits ushr 24).toByte())
                digest.update((bits ushr 16).toByte())
                digest.update((bits ushr 8).toByte())
                digest.update(bits.toByte())
                squaredNorm += value.toDouble() * value.toDouble()
            }
        }
        add(weightCopy)
        add(biasCopy)
        val hash = digest.digest().joinToString("") { "%02x".format(it) }
        return TemporalModelSnapshot(hash, sqrt(squaredNorm), weightCopy, biasCopy)
    }

    /** Measures actual parameter movement, not merely a counter increment. */
    fun measureChange(before: TemporalModelSnapshot): TemporalModelDelta {
        require(before.weights.size == weights.size && before.bias.size == bias.size) {
            "Modell-Snapshot passt nicht zur aktuellen Parameterstruktur."
        }
        var changed = 0
        var squaredDelta = 0.0
        for (i in weights.indices) {
            val delta = weights[i].toDouble() - before.weights[i].toDouble()
            if (weights[i] != before.weights[i]) changed++
            squaredDelta += delta * delta
        }
        for (i in bias.indices) {
            val delta = bias[i].toDouble() - before.bias[i].toDouble()
            if (bias[i] != before.bias[i]) changed++
            squaredDelta += delta * delta
        }
        val after = captureSnapshot()
        return TemporalModelDelta(
            beforeSha256 = before.sha256,
            afterSha256 = after.sha256,
            changedParameters = changed,
            parameterCount = weights.size + bias.size,
            l2Delta = sqrt(squaredDelta)
        )
    }

    fun save() {
        directory.mkdirs()
        val temporary = File(modelFile.absolutePath + ".tmp")
        DataOutputStream(BufferedOutputStream(FileOutputStream(temporary))).use { output ->
            output.writeInt(MAGIC)
            output.writeInt(FORMAT_VERSION)
            output.writeLong(trainingSteps)
            output.writeFloat(lastLoss)
            weights.forEach(output::writeFloat)
            bias.forEach(output::writeFloat)
            output.flush()
        }
        try {
            Files.move(
                temporary.toPath(),
                modelFile.toPath(),
                StandardCopyOption.REPLACE_EXISTING,
                StandardCopyOption.ATOMIC_MOVE
            )
        } catch (error: Exception) {
            temporary.delete()
            throw IllegalStateException("Modellgewichte konnten nicht atomar gespeichert werden.", error)
        }
    }

    fun modelBytes(): Long = if (modelFile.isFile) modelFile.length() else 0L

    private fun toFeatures(bitmap: Bitmap): FloatArray {
        val result = FloatArray(FEATURES)
        for (gy in 0 until SIDE) {
            for (gx in 0 until SIDE) {
                val left = gx * bitmap.width / SIDE
                val right = ((gx + 1) * bitmap.width / SIDE).coerceAtLeast(left + 1)
                val top = gy * bitmap.height / SIDE
                val bottom = ((gy + 1) * bitmap.height / SIDE).coerceAtLeast(top + 1)
                var total = 0f
                var samples = 0
                val stepX = ((right - left) / 4).coerceAtLeast(1)
                val stepY = ((bottom - top) / 4).coerceAtLeast(1)
                var y = top
                while (y < bottom) {
                    var x = left
                    while (x < right) {
                        val color = bitmap.getPixel(x.coerceAtMost(bitmap.width - 1), y.coerceAtMost(bitmap.height - 1))
                        val red = (color shr 16) and 0xFF
                        val green = (color shr 8) and 0xFF
                        val blue = color and 0xFF
                        total += (0.2126f * red + 0.7152f * green + 0.0722f * blue) / 127.5f - 1f
                        samples++
                        x += stepX
                    }
                    y += stepY
                }
                result[gy * SIDE + gx] = if (samples > 0) total / samples else 0f
            }
        }
        return result
    }

    private fun train(input: FloatArray, target: FloatArray) {
        var loss = 0f
        var gradientSquaredNorm = 0.0
        var gradientsFinite = true
        for (row in 0 until FEATURES) {
            val base = row * FEATURES
            var activation = bias[row]
            for (column in 0 until FEATURES) activation += weights[base + column] * input[column]
            val prediction = tanh(activation)
            val error = prediction - target[row]
            loss += error * error
            val gradient = (2f / FEATURES) * error * (1f - prediction * prediction)
            for (column in 0 until FEATURES) {
                val index = base + column
                val weightGradient = gradient * input[column] + WEIGHT_DECAY * weights[index]
                gradientsFinite = gradientsFinite && weightGradient.isFinite()
                gradientSquaredNorm += weightGradient.toDouble() * weightGradient.toDouble()
                weights[index] -= LEARNING_RATE * weightGradient
            }
            gradientsFinite = gradientsFinite && gradient.isFinite()
            gradientSquaredNorm += gradient.toDouble() * gradient.toDouble()
            bias[row] -= LEARNING_RATE * gradient
        }
        lastGradientL2 = sqrt(gradientSquaredNorm)
        lastGradientFinite = gradientsFinite && weights.all { it.isFinite() } && bias.all { it.isFinite() }
        check(lastGradientFinite) { "Nicht-endliche Gradienten oder Gewichte; Video-Lernschritt abgebrochen." }
        lastLoss = loss / FEATURES
        trainingSteps++
        optimizerUpdates++
    }

    private fun load() {
        if (!modelFile.isFile) return
        try {
            DataInputStream(BufferedInputStream(modelFile.inputStream())).use { input ->
                if (input.readInt() != MAGIC || input.readInt() != FORMAT_VERSION) return
                trainingSteps = input.readLong().coerceAtLeast(0L)
                optimizerUpdates = trainingSteps
                lastLoss = input.readFloat()
                for (i in weights.indices) weights[i] = input.readFloat()
                for (i in bias.indices) bias[i] = input.readFloat()
            }
        } catch (_: Exception) {
            trainingSteps = 0L
            lastLoss = 0f
            weights.fill(0f)
            bias.fill(0f)
        }
    }
}
