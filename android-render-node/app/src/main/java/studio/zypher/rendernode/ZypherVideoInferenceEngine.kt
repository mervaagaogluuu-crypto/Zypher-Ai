package studio.zypher.rendernode

import android.content.Context
import android.graphics.Bitmap
import android.os.SystemClock
import org.pytorch.executorch.EValue
import org.pytorch.executorch.Module
import org.pytorch.executorch.Tensor
import java.io.File
import kotlin.math.cos
import kotlin.math.sqrt
import kotlin.random.Random

/**
 * Local-only inference path for Zypher's own exported ExecuTorch modules.
 * Expected signatures:
 * conditioner.forward(int64 token_ids [1,L]) -> float condition [1,256]
 * denoiser.forward(float latents [1,4,T,H,W], float32 timestep [1], float condition [1,256])
 *   -> predicted noise [1,4,T,H,W]
 * decoder.forward(float latents [1,4,T,H,W]) -> RGB [1,3,T,H,W], values in [-1,1].
 *
 * A model bundle is not considered usable until these signatures are exercised
 * successfully against real, trained PTE files. This class never calls a network.
 */
internal class ZypherVideoInferenceEngine(private val context: Context) {
    data class Output(val frames: List<Bitmap>, val seed: Long, val elapsedMs: Long)

    fun generate(prompt: String, frameCount: Int, latentHeight: Int, latentWidth: Int,
                 seed: Long, diffusionSteps: Int = 20): Output {
        require(prompt.isNotBlank()) { "Prompt darf nicht leer sein." }
        require(frameCount in 2..16) { "Der erste lokale Inferenzlauf ist auf 2 bis 16 Frames begrenzt." }
        require(latentHeight in 2..32 && latentWidth in 2..32) { "Latent-Auflösung außerhalb des sicheren Testbereichs." }
        require(diffusionSteps in 2..100) { "Ungültige Anzahl Diffusionsschritte." }
        val bundleStatus = ZypherVideoGenerationRuntime.inspect(context)
        check(bundleStatus.ready) { bundleStatus.message }
        ZypherVideoGenerationRuntime.checkDeviceSafety(context)?.let { error(it) }

        val directory = File(context.filesDir, "zypher_video_v001")
        val conditioner = Module.load(File(directory, "conditioner.pte").absolutePath)
        val denoiser = Module.load(File(directory, "denoiser.pte").absolutePath)
        val decoder = Module.load(File(directory, "decoder.pte").absolutePath)
        val started = SystemClock.elapsedRealtime()

        val tokens = tokenize(prompt)
        val condition = conditioner.forward(EValue.from(Tensor.fromBlob(tokens, longArrayOf(1, tokens.size.toLong()))))[0]
            .toTensor()
        val conditionValues = condition.dataAsFloatArray
        require(conditionValues.size == 256 && conditionValues.all { it.isFinite() }) {
            "Conditioner-Ausgabe passt nicht zum v0.1-Modellvertrag."
        }

        val random = Random(seed)
        val latentCount = 4 * frameCount * latentHeight * latentWidth
        var latent = FloatArray(latentCount) { gaussian(random) }
        val shape = longArrayOf(1, 4, frameCount.toLong(), latentHeight.toLong(), latentWidth.toLong())
        val conditionTensor = Tensor.fromBlob(conditionValues, longArrayOf(1, 256))
        val schedule = (diffusionSteps - 1 downTo 0).map { index ->
            (index.toFloat() / (diffusionSteps - 1) * 999f).toInt()
        }

        for (index in schedule.indices) {
            if (index % 2 == 0) {
                ZypherVideoGenerationRuntime.checkDeviceSafety(context)?.let { error(it) }
            }
            val timestep = schedule[index]
            val timeTensor = Tensor.fromBlob(floatArrayOf(timestep.toFloat()), longArrayOf(1))
            val input = Tensor.fromBlob(latent, shape)
            val predictedNoise = denoiser.forward(
                EValue.from(input), EValue.from(timeTensor), EValue.from(conditionTensor)
            )[0].toTensor().dataAsFloatArray
            require(predictedNoise.size == latent.size && predictedNoise.all { it.isFinite() }) {
                "Denoiser-Ausgabe hat eine ungültige Form oder enthält NaN/Inf."
            }
            val alphaNow = alphaBar(timestep)
            val previousTimestep = schedule.getOrNull(index + 1) ?: 0
            val alphaPrevious = if (index == schedule.lastIndex) 1f else alphaBar(previousTimestep)
            val predictedClean = FloatArray(latent.size) { i ->
                (latent[i] - sqrt(1f - alphaNow) * predictedNoise[i]) / sqrt(alphaNow.coerceAtLeast(1e-5f))
            }
            latent = if (index == schedule.lastIndex) predictedClean else FloatArray(latent.size) { i ->
                sqrt(alphaPrevious) * predictedClean[i] + sqrt(1f - alphaPrevious) * predictedNoise[i]
            }
        }

        val decoded = decoder.forward(EValue.from(Tensor.fromBlob(latent, shape)))[0].toTensor()
        val rgb = decoded.dataAsFloatArray
        // v0.1 decoder upsamples time by 2 and each spatial axis by 4.
        val decodedFrameCount = frameCount * 2
        val width = latentWidth * 4
        val height = latentHeight * 4
        val plane = width * height
        val expected = 3 * decodedFrameCount * plane
        require(rgb.size == expected && rgb.all { it.isFinite() }) {
            "Decoder-Ausgabe entspricht nicht dem erwarteten RGB-Layout [1,3,2T,H*4,W*4]."
        }
        val frames = (0 until decodedFrameCount).map { frame ->
            val pixels = IntArray(plane)
            for (pixel in 0 until plane) {
                val r = ((rgb[frame * plane + pixel].coerceIn(-1f, 1f) + 1f) * 127.5f).toInt()
                val g = ((rgb[(decodedFrameCount + frame) * plane + pixel].coerceIn(-1f, 1f) + 1f) * 127.5f).toInt()
                val b = ((rgb[(2 * decodedFrameCount + frame) * plane + pixel].coerceIn(-1f, 1f) + 1f) * 127.5f).toInt()
                pixels[pixel] = (0xff shl 24) or (r shl 16) or (g shl 8) or b
            }
            Bitmap.createBitmap(pixels, width, height, Bitmap.Config.ARGB_8888)
        }
        return Output(frames, seed, SystemClock.elapsedRealtime() - started)
    }

    private fun tokenize(prompt: String): FloatArray {
        val bytes = prompt.toByteArray(Charsets.UTF_8).take(255)
        return FloatArray(bytes.size + 1).also { tokens ->
            tokens[0] = 1f
            bytes.forEachIndexed { index, byte -> tokens[index + 1] = ((byte.toInt() and 0xff) + 2).toFloat() }
        }
    }

    private fun alphaBar(timestep: Int): Float {
        val angle = (timestep.coerceIn(0, 999).toFloat() / 1000f) * (Math.PI.toFloat() / 2f)
        return (cos(angle) * cos(angle)).coerceIn(1e-5f, 1f)
    }

    private fun gaussian(random: Random): Float {
        val u1 = random.nextFloat().coerceAtLeast(1e-7f)
        val u2 = random.nextFloat()
        return sqrt(-2f * kotlin.math.ln(u1)) * cos((2.0 * Math.PI * u2).toFloat())
    }
}
