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
import kotlin.random.Random

/**
 * First executable, phone-local image-training slice.
 *
 * This is an intentionally small 64-feature reconstruction model used to prove
 * forward/loss/backward/SGD/parameter-delta/checkpoint/reload on Android.
 * It is NOT the final Zypher image-generation architecture and does not unlock
 * image generation. Source pixels are sampled in memory and never persisted.
 */
internal class OnDeviceImageTrainingEngine(
    private val directory: File,
    checkpointName: String = "zypher-image-reconstruction-v001.bin",
    private val modelName: String = "zypher-image-reconstruction-v001",
    private val trainingScope: String = "small reconstruction-training prototype; not a generative image model"
) {
    companion object {
        private const val MAGIC = 0x5A594931 // ZYI1
        private const val VERSION = 1
        private const val SIDE = 8
        private const val FEATURES = SIDE * SIDE
        private const val LEARNING_RATE = 0.025f
        private const val WEIGHT_DECAY = 0.0001f
    }

    data class Report(
        val model: String,
        val status: String,
        val trainingSteps: Long,
        val optimizerUpdates: Long,
        val gradientL2: Double,
        val gradientFinite: Boolean,
        val parameterCount: Int,
        val changedParameters: Int,
        val lossBefore: Double,
        val lossAfter: Double,
        val inputSha256: String,
        val checkpointSha256: String,
        val reloadedSha256: String,
        val checkpointReloadVerified: Boolean,
        val executionDevice: String = "Android CPU",
        val generationReady: Boolean = false,
        val scope: String = "small reconstruction-training prototype; not a generative image model"
    ) {
        fun toJson(): org.json.JSONObject = org.json.JSONObject()
            .put("model", model)
            .put("status", status)
            .put("training_steps", trainingSteps)
            .put("optimizer_updates", optimizerUpdates)
            .put("gradient_l2", gradientL2)
            .put("gradient_finite", gradientFinite)
            .put("parameter_count", parameterCount)
            .put("changed_parameters", changedParameters)
            .put("loss_before", lossBefore)
            .put("loss_after", lossAfter)
            .put("input_sha256", inputSha256)
            .put("checkpoint_sha256", checkpointSha256)
            .put("reloaded_sha256", reloadedSha256)
            .put("checkpoint_reload_verified", checkpointReloadVerified)
            .put("execution_device", executionDevice)
            .put("generation_ready", generationReady)
            .put("scope", scope)
    }

    private val weights = FloatArray(FEATURES * FEATURES)
    private val bias = FloatArray(FEATURES)
    private var trainingSteps = 0L
    private var optimizerUpdates = 0L
    private var lastGradientL2 = 0.0
    private var lastGradientFinite = true
    private val checkpoint = File(directory, checkpointName)

    val totalTrainingSteps: Long get() = trainingSteps
    val totalOptimizerUpdates: Long get() = optimizerUpdates

    fun captureParameterSnapshot(): FloatArray = FloatArray(weights.size + bias.size).also { snapshot ->
        weights.copyInto(snapshot, 0)
        bias.copyInto(snapshot, weights.size)
    }

    fun changedParametersSince(snapshot: FloatArray): Int {
        require(snapshot.size == weights.size + bias.size) { "Parameter-Snapshot passt nicht zur Modellstruktur." }
        var changed = 0
        for (index in weights.indices) if (weights[index] != snapshot[index]) changed++
        for (index in bias.indices) if (bias[index] != snapshot[weights.size + index]) changed++
        return changed
    }

    init {
        directory.mkdirs()
        if (!load()) initialize()
    }

    fun train(
        bitmap: Bitmap,
        epochs: Int = 12,
        onProgress: ((trainingSteps: Long, optimizerUpdates: Long, changedParameters: Int, parameterCount: Int) -> Unit)? = null,
        shouldStop: () -> Boolean = { Thread.currentThread().isInterrupted },
        pairedPrompt: String? = null
    ): Report {
        require(!bitmap.isRecycled && bitmap.width > 0 && bitmap.height > 0) { "Ungültiges Bild." }
        require(epochs in 1..128) { "Epoch-Zahl außerhalb des sicheren Bereichs." }
        val imageFeatures = extractFeatures(bitmap, shouldStop)
        val pairedFeatures = pairedPrompt?.takeIf { it.isNotBlank() }?.let { combineImageAndPromptFeatures(imageFeatures, it) } ?: imageFeatures
        return trainFeatures(pairedFeatures, epochs, onProgress, shouldStop)
    }

    /** Reuses the same existing 64-feature trainable model for non-image feature vectors. */
    fun trainFeatures(
        target: FloatArray,
        epochs: Int = 4,
        onProgress: ((trainingSteps: Long, optimizerUpdates: Long, changedParameters: Int, parameterCount: Int) -> Unit)? = null,
        shouldStop: () -> Boolean = { Thread.currentThread().isInterrupted }
    ): Report {
        require(target.size == FEATURES && target.all { it.isFinite() && it in -1f..1f }) {
            "Trainingsmerkmale müssen aus 64 endlichen Werten im Bereich [-1, 1] bestehen."
        }
        require(epochs in 1..128) { "Epoch-Zahl außerhalb des sicheren Bereichs." }
        val inputHash = sha256(target)
        val beforeHash = modelHash()
        val beforeWeights = weights.clone()
        val beforeBias = bias.clone()
        val beforeLoss = loss(target)
        var changed = 0
        fun checkStop() {
            if (shouldStop()) throw InterruptedException("Bildtraining durch manuellen Abbruch sofort beendet.")
        }
        try {
        repeat(epochs) {
            checkStop()
            val gradients = FloatArray(weights.size + bias.size)
            var cursor = 0
            for (row in 0 until FEATURES) {
                checkStop()
                val base = row * FEATURES
                var activation = bias[row]
                for (column in 0 until FEATURES) activation += weights[base + column] * target[column]
                val prediction = tanh(activation)
                val error = prediction - target[row]
                val derivative = (2f / FEATURES) * error * (1f - prediction * prediction)
                for (column in 0 until FEATURES) {
                    val index = base + column
                    val gradient = derivative * target[column] + WEIGHT_DECAY * weights[index]
                    gradients[cursor++] = gradient
                    weights[index] -= LEARNING_RATE * gradient
                }
                gradients[cursor++] = derivative
                bias[row] -= LEARNING_RATE * derivative
            }
            lastGradientFinite = gradients.all { it.isFinite() } && weights.all { it.isFinite() } && bias.all { it.isFinite() }
            require(lastGradientFinite) { "Nicht-endliche Gradienten oder Gewichte; Training wurde abgebrochen." }
            lastGradientL2 = sqrt(gradients.sumOf { it.toDouble() * it.toDouble() })
            trainingSteps++
            optimizerUpdates++
            changed = 0
            for (index in weights.indices) if (weights[index] != beforeWeights[index]) changed++
            for (index in bias.indices) if (bias[index] != beforeBias[index]) changed++
            onProgress?.invoke(trainingSteps, optimizerUpdates, changed, weights.size + bias.size)
        }
        checkStop()
        val afterHash = modelHash()
        for (i in weights.indices) if (weights[i] != beforeWeights[i]) changed++
        for (i in bias.indices) if (bias[i] != beforeBias[i]) changed++
        require(beforeHash != afterHash) { "Optimizer hat keine nachweisbare Parameteränderung erzeugt." }
        val afterLoss = loss(target)
        checkStop()
        save(inputHash, shouldStop)
        val reloaded = OnDeviceImageTrainingEngine(directory, checkpoint.name, modelName, trainingScope)
        val reloadedHash = reloaded.modelHash()
        val verified = afterHash == reloadedHash && reloaded.trainingSteps == trainingSteps
        require(verified) { "Checkpoint-Wiederherstellung stimmt nicht mit dem trainierten Modell überein." }
        return Report(
            model = modelName,
            status = "cpu_training_step_and_checkpoint_verified",
            trainingSteps = trainingSteps,
            optimizerUpdates = optimizerUpdates,
            gradientL2 = lastGradientL2,
            gradientFinite = lastGradientFinite,
            parameterCount = weights.size + bias.size,
            changedParameters = changed,
            lossBefore = beforeLoss,
            lossAfter = afterLoss,
            inputSha256 = inputHash,
            checkpointSha256 = afterHash,
            reloadedSha256 = reloadedHash,
            checkpointReloadVerified = verified,
            scope = trainingScope
        )
        } catch (error: Throwable) {
            if (error is InterruptedException || shouldStop()) {
                beforeWeights.copyInto(weights)
                beforeBias.copyInto(bias)
            }
            throw error
        }
    }

    private fun initialize() {
        val random = Random(0x5A595048)
        for (i in weights.indices) weights[i] = (random.nextFloat() - 0.5f) * 0.02f
        bias.fill(0f)
    }

    private fun extractFeatures(bitmap: Bitmap, shouldStop: () -> Boolean): FloatArray {
        val result = FloatArray(FEATURES)
        for (gy in 0 until SIDE) for (gx in 0 until SIDE) {
            if (shouldStop()) throw InterruptedException("Bildanalyse durch manuellen Abbruch sofort beendet.")
            val left = gx * bitmap.width / SIDE
            val right = (((gx + 1) * bitmap.width) / SIDE).coerceAtLeast(left + 1)
            val top = gy * bitmap.height / SIDE
            val bottom = (((gy + 1) * bitmap.height) / SIDE).coerceAtLeast(top + 1)
            val stepX = ((right - left) / 8).coerceAtLeast(1)
            val stepY = ((bottom - top) / 8).coerceAtLeast(1)
            var total = 0.0
            var count = 0
            var y = top
            while (y < bottom) {
                var x = left
                while (x < right) {
                    val color = bitmap.getPixel(x.coerceAtMost(bitmap.width - 1), y.coerceAtMost(bitmap.height - 1))
                    val red = (color shr 16) and 255
                    val green = (color shr 8) and 255
                    val blue = color and 255
                    total += (0.2126 * red + 0.7152 * green + 0.0722 * blue) / 127.5 - 1.0
                    count++
                    x += stepX
                }
                y += stepY
            }
            result[gy * SIDE + gx] = if (count == 0) 0f else (total / count).toFloat()
        }
        return result
    }

    private fun loss(target: FloatArray): Double {
        var total = 0.0
        for (row in 0 until FEATURES) {
            val base = row * FEATURES
            var activation = bias[row]
            for (column in 0 until FEATURES) activation += weights[base + column] * target[column]
            val error = tanh(activation) - target[row]
            total += error.toDouble() * error.toDouble()
        }
        return total / FEATURES
    }

    private fun modelHash(): String {
        val digest = MessageDigest.getInstance("SHA-256")
        fun add(values: FloatArray) = values.forEach { value ->
            val bits = java.lang.Float.floatToIntBits(value)
            digest.update((bits ushr 24).toByte())
            digest.update((bits ushr 16).toByte())
            digest.update((bits ushr 8).toByte())
            digest.update(bits.toByte())
        }
        add(weights)
        add(bias)
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private fun sha256(values: FloatArray): String {
        val digest = MessageDigest.getInstance("SHA-256")
        values.forEach { value ->
            val bits = java.lang.Float.floatToIntBits(value)
            digest.update((bits ushr 24).toByte())
            digest.update((bits ushr 16).toByte())
            digest.update((bits ushr 8).toByte())
            digest.update(bits.toByte())
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private fun save(inputHash: String, shouldStop: () -> Boolean) {
        fun checkStop() {
            if (shouldStop()) throw InterruptedException("Checkpoint-Speicherung durch manuellen Abbruch sofort beendet.")
        }
        val temporary = File(checkpoint.absolutePath + ".tmp")
        try {
            DataOutputStream(BufferedOutputStream(FileOutputStream(temporary))).use { output ->
                checkStop()
                output.writeInt(MAGIC)
                output.writeInt(VERSION)
                output.writeLong(trainingSteps)
                output.writeLong(optimizerUpdates)
                output.writeUTF(inputHash)
                weights.forEachIndexed { index, value ->
                    if (index % 64 == 0) checkStop()
                    output.writeFloat(value)
                }
                bias.forEachIndexed { index, value ->
                    if (index % 16 == 0) checkStop()
                    output.writeFloat(value)
                }
                output.flush()
            }
            checkStop()
            Files.move(temporary.toPath(), checkpoint.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        } catch (error: Throwable) {
            temporary.delete()
            throw error
        }
    }

    private fun load(): Boolean {
        if (!checkpoint.isFile) return false
        return runCatching {
            DataInputStream(BufferedInputStream(checkpoint.inputStream())).use { input ->
                require(input.readInt() == MAGIC && input.readInt() == VERSION)
                trainingSteps = input.readLong()
                optimizerUpdates = input.readLong()
                input.readUTF() // provenance hash is retained in the checkpoint
                for (i in weights.indices) weights[i] = input.readFloat()
                for (i in bias.indices) bias[i] = input.readFloat()
                require(weights.all { it.isFinite() } && bias.all { it.isFinite() })
            }
            true
        }.getOrElse {
            checkpoint.delete()
            trainingSteps = 0L
            optimizerUpdates = 0L
            initialize()
            false
        }
    }
}

/** Fuses an image feature vector with a deterministic prompt embedding in the existing shared feature space. */
internal fun combineImageAndPromptFeatures(imageFeatures: FloatArray, prompt: String): FloatArray {
    require(imageFeatures.size == 64 && imageFeatures.all { it.isFinite() && it in -1f..1f })
    val tokens = Regex("[\\p{L}\\p{N}_'-]{2,}").findAll(prompt.lowercase()).map { it.value }.toList()
    require(tokens.isNotEmpty()) { "Prompt enthält keine verwertbaren Begriffe." }
    val textFeatures = FloatArray(64)
    tokens.forEach { token ->
        val hash = MessageDigest.getInstance("SHA-256").digest(token.toByteArray(Charsets.UTF_8))
        val index = (((hash[0].toInt() and 0xff) shl 8) or (hash[1].toInt() and 0xff)) % 64
        val sign = if ((hash[2].toInt() and 1) == 0) 1f else -1f
        textFeatures[index] += sign
    }
    val norm = sqrt(textFeatures.sumOf { it.toDouble() * it.toDouble() }).coerceAtLeast(1.0)
    return FloatArray(64) { index ->
        (imageFeatures[index] * 0.65f + (textFeatures[index] / norm.toFloat()) * 0.35f).coerceIn(-1f, 1f)
    }
}
