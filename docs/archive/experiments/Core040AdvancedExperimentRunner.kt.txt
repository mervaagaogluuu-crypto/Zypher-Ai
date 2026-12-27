package studio.zypher.rendernode

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.BatteryManager
import android.os.Build
import android.os.PowerManager
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.util.Random
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.max
import kotlin.math.min

/**
 * Explicit, resumable synthetic validation suite 106–115.
 *
 * It deliberately uses an isolated copy of the 101–105 continuation checkpoint.
 * The current 64x64 learner is only tested on synthetic frame prediction. Results
 * are not evidence of object understanding or video generation.
 */
internal object Core040AdvancedExperimentRunner {
    private val stages = listOf(
        Stage(106, 10.0, "compositional multi-object motion", 10),
        Stage(107, 15.0, "long-horizon acceleration and reversal", 15),
        Stage(108, 22.5, "partial and prolonged occlusion", 22),
        Stage(109, 33.75, "dense multi-agent interaction", 33),
        Stage(110, 50.63, "camera pan and zoom", 50),
        Stage(111, 75.94, "multi-layer parallax", 75),
        Stage(112, 113.91, "long temporal dependencies", 113),
        Stage(113, 170.86, "held-out distribution shift", 170),
        Stage(114, 256.29, "noise and missing-frame robustness", 256),
        Stage(115, 384.43, "integrated held-out capstone", 384)
    )

    private data class Stage(val id: Int, val multiplier: Double, val challenge: String, val baseUnits: Int)

    fun run(context: Context, cancelled: AtomicBoolean, progress: (String) -> Unit): JSONObject {
        val root = File(context.filesDir, "zypher-training/experiments/continuous-learning-106-115")
        check(root.mkdirs() || root.isDirectory) { "Experiment-Verzeichnis kann nicht angelegt werden." }
        val source = File(context.filesDir, "zypher-training/experiments/continuous-learning-007-100/streaming-temporal-model-v001.bin")
        val sourceHash = if (source.isFile) sha256(source) else "missing"
        val checkpoint = File(root, "streaming-temporal-model-v001.bin")
        val runner = File(root, "runner-state.json")
        if (!checkpoint.exists() && source.isFile) source.copyTo(checkpoint, overwrite = false)
        val learner = StreamingTemporalLearner(root)
        val initial = learner.captureSnapshot()
        val previousState = runCatching { if (runner.isFile) JSONObject(runner.readText()) else JSONObject() }.getOrDefault(JSONObject())
        val completedIds = mutableSetOf<Int>()
        val executedIds = mutableSetOf<Int>()
        val passedIds = mutableSetOf<Int>()
        val failedIds = mutableSetOf<Int>()
        val partialIds = mutableSetOf<Int>()
        val reports = JSONArray()

        // Recover persisted results first. Existing FAIL/PARTIAL reports are
        // evidence from the prior run, not permission to repeat the experiment.
        for (stage in stages) {
            val reportFile = File(root, "experiment-${stage.id}.json")
            if (!reportFile.isFile) continue
            val priorReport = runCatching { JSONObject(reportFile.readText()) }.getOrNull() ?: continue
            if (priorReport.optInt("experiment", -1) != stage.id) continue
            reports.put(priorReport)
            executedIds.add(stage.id)
            when (priorReport.optString("status")) {
                "PASS" -> { completedIds.add(stage.id); passedIds.add(stage.id) }
                "FAIL" -> { completedIds.add(stage.id); failedIds.add(stage.id) }
                "PARTIAL" -> partialIds.add(stage.id)
            }
        }
        // Migrate old state files whose completed list contained PASS stages only.
        val legacyCompleted = previousState.optJSONArray("completed")
        if (legacyCompleted != null) {
            for (index in 0 until legacyCompleted.length()) {
                val id = legacyCompleted.optInt(index, -1)
                if (id in stages.map { it.id } && id !in executedIds) completedIds.add(id)
            }
        }
        var suiteStatus = "PASS"
        val battery = (context.getSystemService(Context.BATTERY_SERVICE) as BatteryManager)
            .getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
        val power = context.getSystemService(Context.POWER_SERVICE) as PowerManager
        if (battery in 1..14 || power.isPowerSaveMode) {
            return JSONObject().put("status", "PARTIAL").put("reason", "Battery unter 15 % oder Energiesparmodus aktiv.")
                .put("completedExperimentIds", JSONArray(completedIds.sorted()))
                .put("executedExperimentIds", JSONArray(executedIds.sorted()))
                .put("passedExperimentIds", JSONArray(passedIds.sorted()))
                .put("failedExperimentIds", JSONArray(failedIds.sorted()))
                .put("partialExperimentIds", JSONArray(partialIds.sorted()))
                .put("sourceCheckpointSha256", sourceHash)
        }

        for (stage in stages) {
            if (stage.id in executedIds) continue
            if (failedIds.isNotEmpty()) break
            if (cancelled.get()) { suiteStatus = "PARTIAL"; break }
            val thermal = if (Build.VERSION.SDK_INT >= 29) power.currentThermalStatus else 0
            if (thermal >= PowerManager.THERMAL_STATUS_SEVERE) {
                suiteStatus = "PARTIAL"
                reports.put(JSONObject().put("experiment", stage.id).put("status", "PARTIAL").put("reason", "Thermalzustand SEVERE oder höher"))
                break
            }
            progress("Experiment ${stage.id}/115 · ${stage.challenge}")
            val before = learner.captureSnapshot()
            val stepsBefore = learner.trainingSteps
            val units = max(10, (stage.baseUnits * 2.0).toInt())
            val holdout = ArrayList<TemporalValidationSample>()
            val trainSeed = 0x5A17L + stage.id
            val holdoutSeed = 0x7B31L + stage.id
            val trainRandom = Random(trainSeed)
            val holdoutRandom = Random(holdoutSeed)
            val bitmap = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bitmap)
            val paint = Paint(Paint.ANTI_ALIAS_FLAG)
            learner.beginClip()
            var framesPresented = 0
            // The requested curriculum workload is no longer truncated by an arbitrary
            // per-stage transition cap. Work is checkpointed in small chunks and can be
            // interrupted by cancellation or thermal protection.
            val requestedTransitions = (units * stage.multiplier).toInt().coerceAtLeast(1)
            // N transitions require N+1 frames: the first frame establishes the
            // previous-frame state and is not itself a completed transition.
            val requestedFrames = requestedTransitions + 1
            var deviceStopReason: String? = null
            for (index in 0 until requestedFrames) {
                if (cancelled.get()) break
                drawSyntheticFrame(canvas, paint, trainRandom, stage, index, units)
                learner.observeWithHoldout(bitmap, true)
                framesPresented++
                if (index % 128 == 127) {
                    learner.save()
                    val currentBattery = (context.getSystemService(Context.BATTERY_SERVICE) as BatteryManager)
                        .getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
                    val currentThermal = if (Build.VERSION.SDK_INT >= 29) power.currentThermalStatus else 0
                    val memoryManager = context.getSystemService(Context.ACTIVITY_SERVICE) as android.app.ActivityManager
                    val memoryInfo = android.app.ActivityManager.MemoryInfo().also { memoryManager.getMemoryInfo(it) }
                    deviceStopReason = when {
                        currentBattery in 1..14 || power.isPowerSaveMode -> "Akku unter 15 % oder Energiesparmodus aktiv"
                        currentThermal >= PowerManager.THERMAL_STATUS_SEVERE -> "Thermalzustand SEVERE oder höher"
                        memoryInfo.lowMemory -> "Android meldet niedrigen Arbeitsspeicher"
                        else -> null
                    }
                    if (deviceStopReason != null) {
                        progress("Experiment ${stage.id}: sicher pausiert · $deviceStopReason")
                        break
                    }
                    progress("Experiment ${stage.id}: ${index + 1}/$requestedFrames Frames präsentiert")
                }
            }
            learner.endClip()
            // Training observations intentionally return null; the learner increments
            // trainingSteps exactly once for each valid consecutive-frame pair.
            val transitions = (learner.trainingSteps - stepsBefore).coerceAtLeast(0L).toInt()
            // Independent deterministic holdout sequence. It never updates weights.
            learner.beginClip()
            repeat(min(64, max(12, units / 2))) { index ->
                drawSyntheticFrame(canvas, paint, holdoutRandom, stage, index, units)
                learner.observeWithHoldout(bitmap, false)?.let(holdout::add)
            }
            learner.endClip()
            val afterTraining = learner.captureSnapshot()
            val postLoss = learner.evaluate(afterTraining, holdout)
            val preLoss = learner.evaluate(before, holdout)
            learner.save()
            val reloaded = StreamingTemporalLearner(root).captureSnapshot()
            val delta = learner.measureChange(before)
            val complete = transitions >= requestedTransitions && !cancelled.get() &&
                preLoss != null && postLoss != null && postLoss < preLoss && reloaded.sha256 == afterTraining.sha256
            val status = when {
                complete -> "PASS"
                cancelled.get() || transitions < requestedTransitions -> "PARTIAL"
                else -> "FAIL"
            }
            if (status != "PASS") suiteStatus = if (status == "FAIL") "FAIL" else "PARTIAL"
            val stageReport = JSONObject()
                .put("experiment", stage.id).put("challenge", stage.challenge)
                .put("targetWorkloadMultiplierVs105", stage.multiplier)
                .put("requestedTransitions", requestedTransitions).put("requestedFrames", requestedFrames)
                .put("completedTransitions", transitions).put("framesPresented", framesPresented)
                .put("partialStopReason", deviceStopReason ?: JSONObject.NULL)
                .put("transitionCountBasis", "trainingStepsDelta; observeWithHoldout returns null for successfully trained pairs")
                .put("trainSeed", trainSeed).put("independentHoldoutSeed", holdoutSeed)
                .put("holdoutPairs", holdout.size).put("preTrainingHoldoutMse", preLoss ?: JSONObject.NULL)
                .put("postTrainingHoldoutMse", postLoss ?: JSONObject.NULL)
                .put("trainingStepsDelta", learner.trainingSteps - stepsBefore)
                .put("changedParameters", delta.changedParameters).put("parameterCount", delta.parameterCount)
                .put("parameterL2Delta", delta.l2Delta).put("beforeSha256", delta.beforeSha256)
                .put("afterSha256", delta.afterSha256).put("reloadSha256", reloaded.sha256)
                .put("checkpointReloadVerified", reloaded.sha256 == afterTraining.sha256)
                .put("sourceCheckpointSha256", sourceHash).put("status", status)
                .put("capabilityScope", "synthetic 64x64 frame prediction only; not video generation or semantic understanding")
            reports.put(stageReport)
            executedIds.add(stage.id)
            when (status) {
                "PASS" -> { completedIds.add(stage.id); passedIds.add(stage.id) }
                "FAIL" -> { completedIds.add(stage.id); failedIds.add(stage.id) }
                "PARTIAL" -> partialIds.add(stage.id)
            }
            runner.writeText(
                JSONObject()
                    .put("completed", JSONArray(completedIds.sorted()))
                    .put("executed", JSONArray(executedIds.sorted()))
                    .put("passed", JSONArray(passedIds.sorted()))
                    .put("failed", JSONArray(failedIds.sorted()))
                    .put("partial", JSONArray(partialIds.sorted()))
                    .put("lastExperiment", stage.id)
                    .toString()
            )
            File(root, "experiment-${stage.id}.json").writeText(stageReport.toString(2))
            // PARTIAL is recorded but does not suppress later stage diagnostics.
            // A hard FAIL still stops the dependent curriculum.
            if (status == "FAIL") break
        }
        val finalSnapshot = learner.captureSnapshot()
        suiteStatus = when {
            failedIds.isNotEmpty() -> "FAIL"
            partialIds.isNotEmpty() || completedIds.size < stages.size -> "PARTIAL"
            passedIds.size == stages.size -> "PASS"
            else -> "PARTIAL"
        }
        val suite = JSONObject()
            .put("suite", "zypher-core-040-experiments-106-115")
            .put("status", suiteStatus).put("experiments", reports)
            .put("completedExperimentIds", JSONArray(completedIds.sorted()))
            .put("executedExperimentIds", JSONArray(executedIds.sorted()))
            .put("passedExperimentIds", JSONArray(passedIds.sorted()))
            .put("failedExperimentIds", JSONArray(failedIds.sorted()))
            .put("partialExperimentIds", JSONArray(partialIds.sorted()))
            .put("sourceCheckpointSha256", sourceHash)
            .put("initialIsolatedCheckpointSha256", initial.sha256)
            .put("finalCheckpointSha256", finalSnapshot.sha256)
            .put("finalReloadVerified", StreamingTemporalLearner(root).captureSnapshot().sha256 == finalSnapshot.sha256)
            .put("runnerCheckpointPath", checkpoint.absolutePath)
            .put("startedFrom101To105Continuation", sourceHash != "missing")
            .put("modelScope", "Existing 64x64 synthetic next-frame learner; no semantic/video-generation claim.")
        File(root, "suite-latest.json").writeText(suite.toString(2))
        return suite
    }

    private fun drawSyntheticFrame(canvas: Canvas, paint: Paint, random: Random, stage: Stage, frame: Int, units: Int) {
        canvas.drawColor(Color.BLACK)
        val objects = min(24, 2 + stage.id - 105 + units / 24)
        for (objectIndex in 0 until objects) {
            val temporalFrame = if (stage.id >= 112) frame * 3 else frame
            val phase = temporalFrame * (0.035 + objectIndex * 0.002)
            val cameraPan = if (stage.id >= 110) kotlin.math.sin(frame * 0.025).toFloat() * 7f else 0f
            val zoom = if (stage.id >= 110) 1f + kotlin.math.sin(frame * 0.01).toFloat() * 0.12f else 1f
            val parallax = if (stage.id >= 111) (objectIndex % 3) * 2f else 0f
            val x = (((random.nextFloat() * 48f + kotlin.math.sin(phase).toFloat() * 8f) + 8f - cameraPan + parallax) * zoom).coerceIn(2f, 62f)
            val y = (((random.nextFloat() * 48f + kotlin.math.cos(phase * 0.8).toFloat() * 8f) + 8f) * zoom).coerceIn(2f, 62f)
            val radius = 2f + (objectIndex % 4)
            paint.color = Color.rgb((objectIndex * 67 + frame * 3) % 255, (objectIndex * 37 + 90) % 255, (frame * 11 + 130) % 255)
            if (stage.id >= 108 && objectIndex % 3 == 0 && frame % 5 < 3) continue
            if (stage.id >= 114 && random.nextFloat() < 0.08f) continue
            if (stage.id >= 113 && objectIndex % 2 == 0) paint.alpha = 150 else paint.alpha = 255
            canvas.drawCircle(x, y, radius, paint)
            paint.alpha = 255
        }
    }

    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(8192)
            while (true) { val count = input.read(buffer); if (count <= 0) break; digest.update(buffer, 0, count) }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }
}
