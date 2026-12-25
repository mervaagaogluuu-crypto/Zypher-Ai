package studio.zypher.rendernode

import android.graphics.Bitmap
import android.graphics.Color
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Runs Experiments 007..100 as one sequential continual-learning challenge.
 *
 * Every stage updates the same StreamingTemporalLearner checkpoint. Each stage
 * has independent trajectories reserved for evaluation, and the checkpoint is
 * atomically persisted between stages. This is a synthetic 8x8 motion task,
 * not a general-reasoning or real-world video-understanding benchmark.
 */
internal class ContinuousLearningChallenge(
    private val directory: File,
    private val onProgress: (completed: Int, total: Int, stage: Int) -> Unit = { _, _, _ -> }
) {
    companion object {
        const val FIRST_EXPERIMENT = 7
        const val LAST_EXPERIMENT = 100
        const val TOTAL_EXPERIMENTS = LAST_EXPERIMENT - FIRST_EXPERIMENT + 1
        private const val SIDE = 8
    }

    data class Result(
        val completedExperiments: Int,
        val totalTrainingSteps: Long,
        val initialMse: Double,
        val finalMse: Double,
        val meanStageGainPercent: Double,
        val initialHash: String,
        val finalHash: String,
        val reloadHash: String,
        val passed: Boolean,
        val stageResults: JSONArray
    ) {
        fun asReport(): String = buildString {
            append("CONTINUOUS LEARNING CHALLENGE · EXPERIMENTS 007–100\n")
            append("Sequenz: 94 Experimente nacheinander · ein gemeinsamer Modell-Checkpoint\n")
            append("Abgeschlossene Experimente: $completedExperiments/$TOTAL_EXPERIMENTS\n")
            append("Kumulierte Trainingsschritte: $totalTrainingSteps\n")
            append("Holdout-MSE vor der gesamten Serie: %.6f\n".format(java.util.Locale.US, initialMse))
            append("Holdout-MSE nach der gesamten Serie: %.6f\n".format(java.util.Locale.US, finalMse))
            append("Mittlere Verbesserung pro Stufe: %.2f%%\n".format(java.util.Locale.US, meanStageGainPercent))
            append("Modell SHA-256 vorher: $initialHash\n")
            append("Modell SHA-256 nachher: $finalHash\n")
            append("Modell SHA-256 nach erneutem Laden: $reloadHash\n")
            append("Checkpoint-Wiederherstellung: ${if (finalHash == reloadHash) "BESTÄTIGT" else "FEHLER"}\n")
            append("Ergebnis: ${if (passed) "PASS" else "NICHT BESTANDEN"}\n")
            append("\nWICHTIGE EINORDNUNG\n")
            append("Alle 93 Stufen trainieren dasselbe kleine 8x8-Bewegungsmodell weiter. ")
            append("Jede Stufe nutzt eigene Holdout-Trajektorien, die nicht trainiert werden. ")
            append("Die Serie prüft kumulatives Lernen und mögliche Vergessenseffekte innerhalb dieser ")
            append("synthetischen Aufgabe. Sie belegt weder allgemeines Denken noch echtes Videoverständnis ")
            append("oder Videogenerierung.\n")
            append("\nSTUFENPROTOKOLL\n")
            for (i in 0 until stageResults.length()) {
                val stage = stageResults.optJSONObject(i) ?: continue
                append("Experiment ").append(stage.optInt("experiment")).append(": ")
                    .append(stage.optString("status")).append(" · MSE ")
                    .append("%.6f".format(java.util.Locale.US, stage.optDouble("afterMse")))
                    .append(" · kumulativ ")
                    .append("%.6f".format(java.util.Locale.US, stage.optDouble("cumulativeHoldoutMse")))
                    .append(" · Hash ").append(stage.optString("modelHash").take(12)).append("…\n")
            }
        }
    }

    private data class Task(val dx: Int, val dy: Int, val speed: Int, val phase: Int, val brightness: Int)

    fun run(): Result {
        directory.mkdirs()
        val learner = StreamingTemporalLearner(directory)
        val initial = learner.captureSnapshot()
        val stages = JSONArray()
        var stepsAtStart = learner.trainingSteps
        var gainTotal = 0.0
        var gainCount = 0
        val allValidation = mutableListOf<TemporalValidationSample>()

        for (experiment in FIRST_EXPERIMENT..LAST_EXPERIMENT) {
            val task = taskFor(experiment)
            val stageBefore = learner.captureSnapshot()
            val trainingSamples = buildTrajectories(task, experiment, holdout = false)
            val validationSamples = buildTrajectories(task, experiment, holdout = true)
            check(trainingSamples.isNotEmpty() && validationSamples.isNotEmpty()) {
                "Experiment $experiment hat keinen vollständigen Trainings-/Holdout-Satz."
            }

            val heldOut = collectHoldout(learner, validationSamples)
            check(heldOut.isNotEmpty()) { "Experiment $experiment: unabhängiger Holdout ist leer." }
            val beforeMse = learner.evaluate(stageBefore, heldOut)
                ?: error("Experiment $experiment: Holdout vor Training nicht auswertbar.")
            trainingSamples.forEach { frames ->
                learner.beginClip()
                frames.forEach { bitmap ->
                    try {
                        learner.observeWithHoldout(bitmap, true)
                    } finally {
                        bitmap.recycle()
                    }
                }
                learner.endClip()
            }

            // Reuse the same immutable validation pairs after training; they never update weights.
            val afterSnapshot = learner.captureSnapshot()
            val afterMse = learner.evaluate(afterSnapshot, heldOut)
                ?: error("Experiment $experiment: Holdout nach Training nicht auswertbar.")
            val gain = if (beforeMse > 0.0) (beforeMse - afterMse) / beforeMse * 100.0 else 0.0
            if (beforeMse > 0.0) {
                gainTotal += gain
                gainCount++
            }
            allValidation.addAll(heldOut)
            val cumulativeHoldoutMse = learner.evaluate(afterSnapshot, allValidation)
                ?: error("Experiment $experiment: kumulativer Holdout nicht auswertbar.")

            learner.save()
            val stageDelta = learner.measureChange(stageBefore)
            stages.put(JSONObject()
                .put("experiment", experiment)
                .put("direction", "${task.dx},${task.dy}")
                .put("speed", task.speed)
                .put("phase", task.phase)
                .put("trainingSteps", learner.trainingSteps - stepsAtStart)
                .put("holdoutPairs", heldOut.size)
                .put("beforeMse", beforeMse)
                .put("afterMse", afterMse)
                .put("cumulativeHoldoutMse", cumulativeHoldoutMse)
                .put("gainPercent", gain)
                .put("changedParameters", stageDelta.changedParameters)
                .put("modelHash", afterSnapshot.sha256)
                .put("status", if (stageDelta.changedParameters > 0 && afterMse.isFinite()) "RECORDED" else "NO_PARAMETER_CHANGE"))
            stepsAtStart = learner.trainingSteps
            onProgress(experiment - FIRST_EXPERIMENT + 1, TOTAL_EXPERIMENTS, experiment)
        }

        val finalSnapshot = learner.captureSnapshot()
        val reloaded = StreamingTemporalLearner(directory).captureSnapshot()
        val aggregateInitial = learner.evaluate(initial, allValidation) ?: Double.NaN
        val aggregateFinal = learner.evaluate(finalSnapshot, allValidation) ?: Double.NaN
        val allStagesChanged = (0 until stages.length()).all {
            stages.optJSONObject(it)?.optInt("changedParameters", 0)?.let { count -> count > 0 } == true
        }
        val passed = stages.length() == TOTAL_EXPERIMENTS &&
            initial.sha256 != finalSnapshot.sha256 &&
            allStagesChanged &&
            finalSnapshot.sha256 == reloaded.sha256 &&
            aggregateFinal.isFinite()
        val report = JSONObject()
            .put("schema", 1)
            .put("completedExperiments", stages.length())
            .put("totalTrainingSteps", learner.trainingSteps)
            .put("initialMse", aggregateInitial)
            .put("finalMse", aggregateFinal)
            .put("meanStageGainPercent", if (gainCount > 0) gainTotal / gainCount else 0.0)
            .put("initialHash", initial.sha256)
            .put("finalHash", finalSnapshot.sha256)
            .put("reloadHash", reloaded.sha256)
            .put("passed", passed)
            .put("stages", stages)
        File(directory, "continuous-learning-007-100-report.json").writeText(report.toString(2))
        return Result(
            stages.length(), learner.trainingSteps, aggregateInitial, aggregateFinal,
            if (gainCount > 0) gainTotal / gainCount else 0.0,
            initial.sha256, finalSnapshot.sha256, reloaded.sha256, passed, stages
        )
    }

    private fun collectHoldout(
        learner: StreamingTemporalLearner,
        trajectories: List<List<Bitmap>>
    ): List<TemporalValidationSample> {
        val samples = mutableListOf<TemporalValidationSample>()
        trajectories.forEach { frames ->
            learner.beginClip()
            frames.forEach { bitmap ->
                try {
                    learner.observeWithHoldout(bitmap, false)?.let(samples::add)
                } finally {
                    bitmap.recycle()
                }
            }
            learner.endClip()
        }
        return samples
    }

    private fun taskFor(experiment: Int): Task {
        val directions = listOf(
            1 to 0, 1 to 1, 0 to 1, -1 to 1,
            -1 to 0, -1 to -1, 0 to -1, 1 to -1
        )
        val ordinal = experiment - FIRST_EXPERIMENT
        val direction = directions[ordinal % directions.size]
        return Task(
            dx = direction.first,
            dy = direction.second,
            speed = ordinal / directions.size % 3 + 1,
            phase = (ordinal * 5 + experiment) % SIDE,
            brightness = 160 + (ordinal * 17 % 96)
        )
    }

    private fun buildTrajectories(
        task: Task,
        experiment: Int,
        holdout: Boolean
    ): List<List<Bitmap>> {
        val trajectories = mutableListOf<List<Bitmap>>()
        val count = if (holdout) 4 else 8
        repeat(count) { index ->
            val startX = if (holdout) (index * 2 + 1 + experiment % 3) % SIDE
                else (index + experiment % SIDE) % SIDE
            val startY = if (holdout) (index * 3 + 2 + experiment % 5) % SIDE
                else (index * 2 + task.phase) % SIDE
            val frames = (0 until 8).map { frameIndex ->
                val x = (startX + task.dx * task.speed * (frameIndex + task.phase)).mod(SIDE)
                val y = (startY + task.dy * task.speed * (frameIndex + task.phase)).mod(SIDE)
                Bitmap.createBitmap(SIDE, SIDE, Bitmap.Config.ARGB_8888).apply {
                    eraseColor(Color.BLACK)
                    setPixel(x, y, Color.rgb(task.brightness, task.brightness, task.brightness))
                }
            }
            trajectories += frames
        }
        return trajectories
    }
}
