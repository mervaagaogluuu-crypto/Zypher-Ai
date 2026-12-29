package studio.zypher.rendernode

import java.io.BufferedInputStream
import java.io.DataInputStream
import java.io.File

/**
 * Read-only lifetime counter derived from the three authoritative on-device model checkpoints.
 * It never constructs a learner, initializes a model, rewrites a checkpoint, or counts optimizer
 * updates separately. A missing model is zero; an unreadable existing checkpoint is reported as
 * unknown instead of silently resetting the user's history.
 */
internal object TrainingStepLedger {
    data class Totals(
        val image: Long?,
        val research: Long?,
        val video: Long?
    ) {
        val total: Long? get() =
            if (image != null && research != null && video != null) image + research + video else null
    }

    private fun readCheckpointSteps(file: File, magic: Int, version: Int): Long? {
        if (!file.exists()) return 0L
        if (!file.isFile || file.length() < 16L) return null
        return runCatching {
            DataInputStream(BufferedInputStream(file.inputStream())).use { input ->
                require(input.readInt() == magic) { "Unexpected model checkpoint magic" }
                require(input.readInt() == version) { "Unsupported model checkpoint version" }
                input.readLong().also { require(it >= 0L) { "Negative training step counter" } }
            }
        }.getOrNull()
    }

    fun read(filesDir: File): Totals {
        val image = readCheckpointSteps(
            File(filesDir, "zypher-training/image-model/zypher-image-reconstruction-v001.bin"),
            0x5A594931, 1
        )
        val research = readCheckpointSteps(
            File(filesDir, "zypher-research/model/research-feature-reconstruction-v001.bin"),
            0x5A594931, 1
        )
        val video = readCheckpointSteps(
            File(filesDir, "zypher-training/streaming-temporal-model-v001.bin"),
            0x5A595031, 1
        )
        return Totals(image, research, video)
    }
}
