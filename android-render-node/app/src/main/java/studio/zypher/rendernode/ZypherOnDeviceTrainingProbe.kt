package studio.zypher.rendernode

import android.content.Context
import org.pytorch.executorch.EValue
import org.pytorch.executorch.Tensor
import org.pytorch.executorch.training.SGD
import org.pytorch.executorch.training.TrainingModule
import java.io.File
import java.security.MessageDigest

/**
 * Executes a tiny diagnostic model through ExecuTorch TrainingModule and SGD.
 * A PASS only proves Android forward/backward + optimizer dispatch for this probe.
 * It does not prove video-model training, Vulkan training, or GPU backpropagation.
 */
internal object ZypherOnDeviceTrainingProbe {
    data class Result(
        val status: String,
        val steps: Int,
        val lossBefore: Float,
        val lossAfter: Float,
        val changedParameters: Int,
        val totalParameters: Int,
        val checkpointSha256: String
    )

    fun run(context: Context, steps: Int = 8): Result {
        require(steps in 1..64) { "Probe-Schritte müssen zwischen 1 und 64 liegen." }
        val modelFile = File(context.filesDir, "zypher-training-probe.pte")
        if (!modelFile.isFile || modelFile.length() == 0L) {
            context.assets.open("zypher_training_probe.pte").use { input ->
                modelFile.outputStream().use { output -> input.copyTo(output) }
            }
        }
        check(modelFile.isFile && modelFile.length() > 0L) { "Das ExecuTorch-Trainings-Probe-Modell fehlt." }

        val module = TrainingModule.load(modelFile.absolutePath)
        try {
            val method = "forward_backward"
            val initialParameters = module.namedParameters(method)
            check(initialParameters.isNotEmpty()) { "TrainingModule hat keine benannten Modellparameter geliefert." }
            val optimizer = SGD.create(initialParameters, 0.01)
            val inputs = Tensor.fromBlob(floatArrayOf(0f, 1f, 2f, 3f), longArrayOf(4, 1))
            val targets = Tensor.fromBlob(floatArrayOf(1f, 3f, 5f, 7f), longArrayOf(4, 1))

            fun evaluateLoss(): Float {
                val result = module.executeForwardBackward(method, EValue.from(inputs), EValue.from(targets))
                check(result.isNotEmpty()) { "TrainingGraph lieferte keine Ausgabe." }
                val loss = result[0].toTensor().dataAsFloatArray
                check(loss.size == 1 && loss[0].isFinite()) { "TrainingGraph lieferte einen ungültigen Loss." }
                return loss[0]
            }

            val before = snapshot(initialParameters)
            val lossBefore = evaluateLoss()
            repeat(steps) {
                val outputs = module.executeForwardBackward(method, EValue.from(inputs), EValue.from(targets))
                check(outputs.isNotEmpty()) { "Forward/Backward lieferte keine Loss-Ausgabe." }
                val loss = outputs[0].toTensor().dataAsFloatArray
                check(loss.size == 1 && loss[0].isFinite()) { "Forward/Backward-Loss ist nicht endlich." }
                val gradients = module.namedGradients(method)
                check(gradients.isNotEmpty()) { "TrainingModule hat keine benannten Gradienten geliefert." }
                check(gradients.values.all { tensor -> tensor.dataAsFloatArray.all { it.isFinite() } }) {
                    "Nicht-endliche Gradienten erkannt."
                }
                optimizer.step(gradients)
            }
            val after = snapshot(module.namedParameters(method))
            val changed = before.count { (name, values) ->
                val updated = after[name] ?: return@count false
                values.size == updated.size && values.indices.any { values[it] != updated[it] }
            }
            val lossAfter = evaluateLoss()
            check(changed > 0) { "SGD hat keinen Modellparameter verändert." }
            check(after.values.flatMap { it.asIterable() }.all { it.isFinite() }) {
                "Optimierte Modellparameter enthalten NaN oder Inf."
            }
            return Result(
                status = "diagnostic_training_runtime_passed",
                steps = steps,
                lossBefore = lossBefore,
                lossAfter = lossAfter,
                changedParameters = changed,
                totalParameters = before.size,
                checkpointSha256 = sha256(modelFile)
            )
        } finally {
            module.close()
        }
    }

    private fun snapshot(parameters: Map<String, Tensor>): Map<String, FloatArray> =
        parameters.mapValues { (_, tensor) -> tensor.dataAsFloatArray.copyOf() }

    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(32 * 1024)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }
}
