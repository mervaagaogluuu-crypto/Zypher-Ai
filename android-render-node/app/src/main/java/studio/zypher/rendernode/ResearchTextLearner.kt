package studio.zypher.rendernode

import android.util.AtomicFile
import org.json.JSONArray
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import kotlin.math.exp

/**
 * Small, genuinely trainable on-device text model for public research notes.
 *
 * It is a multi-label bag-of-words classifier, not a language model and not a
 * text-to-video generator. It learns weak technical-topic labels from validated,
 * source-attributed sentences. No remote compute or third-party code is used.
 */
internal class ResearchTextLearner(private val directory: File) {
    companion object {
        private const val MAGIC = 0x5A595432 // ZYT2
        private const val VERSION = 1
        private const val INPUTS = 256
        private val LABELS = listOf("diffusion", "transformer", "temporal", "latent", "flow", "autoregressive")
        private const val RATE = 0.08f
        private const val EPOCHS = 8
    }

    private val weights = FloatArray(INPUTS * LABELS.size)
    private val bias = FloatArray(LABELS.size)
    private var examplesSeen = 0L
    private var trainingSteps = 0L
    private val checkpoint = AtomicFile(File(directory, "research-text-model-v001.bin"))

    init {
        directory.mkdirs()
        load()
    }

    data class Result(
        val acceptedExamples: Int,
        val changedParameters: Int,
        val parameterCount: Int,
        val stepsAdded: Long,
        val beforeHash: String,
        val afterHash: String,
        val reloadHash: String,
        val checkpointBytes: Long,
        val verified: Boolean
    )

    @Synchronized
    fun trainSource(sourceId: String, examples: JSONArray): Result {
        require(sourceId.isNotBlank())
        val usable = mutableListOf<Pair<FloatArray, FloatArray>>()
        for (index in 0 until examples.length()) {
            val item = examples.optJSONObject(index) ?: continue
            if (item.optString("sourceId") != sourceId || item.optInt("schemaVersion") != 1) continue
            val text = item.optString("text").trim()
            val rawLabels = item.optJSONArray("labels") ?: continue
            if (text.length < 45 || rawLabels.length() == 0) continue
            val targets = FloatArray(LABELS.size)
            for (labelIndex in LABELS.indices) {
                for (j in 0 until rawLabels.length()) {
                    if (rawLabels.optString(j) == LABELS[labelIndex]) targets[labelIndex] = 1f
                }
            }
            if (targets.any { it > 0f }) usable += encode(text) to targets
        }
        if (usable.isEmpty()) return Result(0, 0, weights.size + bias.size, 0, hash(), hash(), hash(), fileLength(), false)

        val before = hash()
        val beforeWeights = weights.clone()
        val beforeBias = bias.clone()
        val stepsBefore = trainingSteps
        repeat(EPOCHS) {
            for ((features, targets) in usable) {
                trainExample(features, targets)
                trainingSteps++
            }
        }
        examplesSeen += usable.size
        val after = hash()
        var changed = 0
        for (i in weights.indices) if (weights[i] != beforeWeights[i]) changed++
        for (i in bias.indices) if (bias[i] != beforeBias[i]) changed++
        saveAtomically()
        val reloaded = ResearchTextLearner(directory)
        val reloadHash = reloaded.hash()
        return Result(
            acceptedExamples = usable.size,
            changedParameters = changed,
            parameterCount = weights.size + bias.size,
            stepsAdded = trainingSteps - stepsBefore,
            beforeHash = before,
            afterHash = after,
            reloadHash = reloadHash,
            checkpointBytes = fileLength(),
            verified = changed > 0 && after == reloadHash && before != after && fileLength() > 0
        )
    }

    @Synchronized
    fun status(): Map<String, Any> = mapOf(
        "model" to "weakly_supervised_research_text_classifier_v1",
        "trainingSteps" to trainingSteps,
        "examplesSeen" to examplesSeen,
        "parameterCount" to weights.size + bias.size,
        "checkpointBytes" to fileLength(),
        "checkpointSha256" to hash()
    )

    private fun encode(text: String): FloatArray {
        val vector = FloatArray(INPUTS)
        val tokens = Regex("[\\p{L}\\p{N}]{2,}").findAll(text.lowercase()).map { it.value }.take(160).toList()
        if (tokens.isEmpty()) return vector
        for (token in tokens) {
            val digest = MessageDigest.getInstance("SHA-256").digest(token.toByteArray(StandardCharsets.UTF_8))
            val index = ((digest[0].toInt() and 0xff) shl 8 or (digest[1].toInt() and 0xff)) % INPUTS
            vector[index] += 1f
        }
        val scale = 1f / tokens.size
        for (i in vector.indices) vector[i] *= scale
        return vector
    }

    private fun trainExample(input: FloatArray, targets: FloatArray) {
        for (label in LABELS.indices) {
            val offset = label * INPUTS
            var activation = bias[label]
            for (i in 0 until INPUTS) activation += weights[offset + i] * input[i]
            val prediction = (1.0 / (1.0 + exp(-activation.toDouble()))).toFloat()
            val gradient = prediction - targets[label]
            for (i in 0 until INPUTS) {
                val index = offset + i
                weights[index] -= RATE * (gradient * input[i] + 0.00001f * weights[index])
            }
            bias[label] -= RATE * gradient
        }
    }

    private fun saveAtomically() {
        var stream: java.io.FileOutputStream? = null
        try {
            stream = checkpoint.startWrite()
            val bytes = ByteArrayOutputStream()
            DataOutputStream(bytes).use { output ->
                output.writeInt(MAGIC)
                output.writeInt(VERSION)
                output.writeInt(INPUTS)
                output.writeInt(LABELS.size)
                output.writeLong(trainingSteps)
                output.writeLong(examplesSeen)
                weights.forEach(output::writeFloat)
                bias.forEach(output::writeFloat)
            }
            stream.write(bytes.toByteArray())
            checkpoint.finishWrite(stream)
        } catch (error: Throwable) {
            if (stream != null) checkpoint.failWrite(stream)
            throw IllegalStateException("Research-Textcheckpoint konnte nicht atomar gespeichert werden.", error)
        }
    }

    private fun load() {
        val file = File(directory, "research-text-model-v001.bin")
        if (!file.isFile) return
        try {
            DataInputStream(file.inputStream().buffered()).use { input ->
                require(input.readInt() == MAGIC && input.readInt() == VERSION)
                require(input.readInt() == INPUTS && input.readInt() == LABELS.size)
                trainingSteps = input.readLong().coerceAtLeast(0L)
                examplesSeen = input.readLong().coerceAtLeast(0L)
                for (i in weights.indices) weights[i] = input.readFloat().also { require(it.isFinite()) }
                for (i in bias.indices) bias[i] = input.readFloat().also { require(it.isFinite()) }
                require(input.read() == -1) { "Unerwartete Zusatzdaten im Research-Textcheckpoint." }
            }
        } catch (error: Throwable) {
            weights.fill(0f)
            bias.fill(0f)
            trainingSteps = 0L
            examplesSeen = 0L
            throw IllegalStateException("Research-Textcheckpoint ist beschädigt und wurde nicht als geladen akzeptiert.", error)
        }
    }

    private fun hash(): String {
        val digest = MessageDigest.getInstance("SHA-256")
        fun add(values: FloatArray) {
            for (value in values) {
                val bits = java.lang.Float.floatToIntBits(value)
                digest.update((bits ushr 24).toByte())
                digest.update((bits ushr 16).toByte())
                digest.update((bits ushr 8).toByte())
                digest.update(bits.toByte())
            }
        }
        add(weights)
        add(bias)
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private fun fileLength(): Long = File(directory, "research-text-model-v001.bin").length()
}
