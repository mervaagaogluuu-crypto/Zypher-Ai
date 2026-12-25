package studio.zypher.rendernode

import android.graphics.Bitmap
import android.graphics.Color
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import kotlin.math.abs

/**
 * Runs Experiments 101..105 as one sequential, progressively harder continuation of the persisted learner.
 *
 * The current learner predicts one frame from the immediately preceding frame.
 * The curriculum therefore increases spatial/compositional scene complexity,
 * motion rules and sequence length, but does NOT claim multi-frame memory.
 */
internal class LearningExperiments101To105(
    private val directory: File,
    private val onProgress: (completed: Int, total: Int, stage: Int) -> Unit = { _, _, _ -> }
) {
    companion object {
        const val FIRST_EXPERIMENT = 101
        const val LAST_EXPERIMENT = 105
        const val TOTAL_EXPERIMENTS = LAST_EXPERIMENT - FIRST_EXPERIMENT + 1
        private const val SIDE = 8
        private const val MAX_CUMULATIVE_HOLDOUT = 384
    }

    private enum class Family {
        BASIC, TWO_OBJECTS, THREE_OBJECTS, TURNING, OBSTACLES,
        PARTIAL_MASKING, INTERACTION, MIXED_SCENES, TRANSFER, FINAL
    }

    private data class Profile(
        val family: Family,
        val objectCount: Int,
        val maxSpeed: Int,
        val frames: Int,
        val obstacleCount: Int,
        val turn: Boolean,
        val interaction: Boolean,
        val partialMask: Boolean
    )

    private data class MovingObject(
        val x: Int,
        val y: Int,
        val dx: Int,
        val dy: Int,
        val speed: Int,
        val brightness: Int
    )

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
            append("CONTINUOUS LEARNING CHALLENGE · EXPERIMENTS 101–105\n")
            append("Sequenz: 5 progressive Stufen · Fortsetzung desselben Modell-Checkpoints\n")
            append("Abgeschlossene Experimente: $completedExperiments/$TOTAL_EXPERIMENTS\n")
            append("Kumulierte Trainingsschritte: $totalTrainingSteps\n")
            append("Holdout-MSE vor der Serie: %.6f\n".format(java.util.Locale.US, initialMse))
            append("Holdout-MSE nach der Serie: %.6f\n".format(java.util.Locale.US, finalMse))
            append("Mittlere Verbesserung pro Stufe: %.2f%%\n".format(java.util.Locale.US, meanStageGainPercent))
            append("Modell SHA-256 vorher: $initialHash\n")
            append("Modell SHA-256 nachher: $finalHash\n")
            append("Modell SHA-256 nach erneutem Laden: $reloadHash\n")
            append("Checkpoint-Wiederherstellung: ${if (finalHash == reloadHash) "BESTÄTIGT" else "FEHLER"}\n")
            append("Ergebnis: ${if (passed) "PASS" else "NICHT BESTANDEN"}\n")
            append("\nWICHTIGE EINORDNUNG\n")
            append("Die Schwierigkeit steigt über Objektzahl, Bewegungsregeln, Richtungswechsel, ")
            append("Hindernisse, partielle Bildmaskierung und kombinierte Szenen. ")
            append("Das Modell sieht jeweils nur das vorherige Einzelbild. ")
            append("Mehrbildgedächtnis, mehrsekündige Verdeckung, allgemeines Denken, ")
            append("reales Videoverständnis und Videogenerierung werden damit nicht belegt.\n")
            append("\nSTUFENPROTOKOLL\n")
            for (i in 0 until stageResults.length()) {
                val stage = stageResults.optJSONObject(i) ?: continue
                append("Experiment ").append(stage.optInt("experiment")).append(" · ")
                    .append(stage.optString("family")).append(" · ")
                    .append(stage.optInt("objects")).append(" Objekte · ")
                    .append(stage.optString("status")).append(" · MSE ")
                    .append("%.6f".format(java.util.Locale.US, stage.optDouble("afterMse")))
                    .append(" · kumulativ ")
                    .append("%.6f".format(java.util.Locale.US, stage.optDouble("cumulativeHoldoutMse")))
                    .append(" · Hash ").append(stage.optString("modelHash").take(12)).append("…\n")
            }
        }
    }

    fun run(): Result {
        val existingCheckpoint = File(directory, "streaming-temporal-model-v001.bin")
        check(existingCheckpoint.isFile && existingCheckpoint.length() > 0L) {
            "Der gespeicherte Checkpoint aus Experiment 007–100 fehlt. Es wird nicht mit einem neuen Modell begonnen."
        }
        directory.mkdirs()
        val learner = StreamingTemporalLearner(directory)
        val initial = learner.captureSnapshot()
        val stages = JSONArray()
        var stepsAtStart = learner.trainingSteps
        var gainTotal = 0.0
        var gainCount = 0
        val allValidation = mutableListOf<TemporalValidationSample>()

        for (experiment in FIRST_EXPERIMENT..LAST_EXPERIMENT) {
            val profile = profileFor(experiment)
            val stageBefore = learner.captureSnapshot()
            val trainingSamples = buildTrajectories(profile, experiment, holdout = false)
            val validationSamples = buildTrajectories(profile, experiment, holdout = true)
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

            val afterSnapshot = learner.captureSnapshot()
            val afterMse = learner.evaluate(afterSnapshot, heldOut)
                ?: error("Experiment $experiment: Holdout nach Training nicht auswertbar.")
            val gain = if (beforeMse > 0.0) (beforeMse - afterMse) / beforeMse * 100.0 else 0.0
            if (beforeMse > 0.0) {
                gainTotal += gain
                gainCount++
            }
            allValidation.addAll(heldOut)
            // Bound cumulative evaluation cost on the phone while retaining samples
            // spread across the entire history, rather than only the newest stages.
            if (allValidation.size > MAX_CUMULATIVE_HOLDOUT) {
                val stride = allValidation.size.toDouble() / MAX_CUMULATIVE_HOLDOUT
                val representative = List(MAX_CUMULATIVE_HOLDOUT) { index ->
                    allValidation[(index * stride).toInt().coerceAtMost(allValidation.lastIndex)]
                }
                allValidation.clear()
                allValidation.addAll(representative)
            }
            val cumulativeHoldoutMse = learner.evaluate(afterSnapshot, allValidation)
                ?: error("Experiment $experiment: kumulativer Holdout nicht auswertbar.")

            learner.save()
            val delta = learner.measureChange(stageBefore)
            stages.put(JSONObject()
                .put("experiment", experiment)
                .put("family", profile.family.name)
                .put("objects", profile.objectCount)
                .put("framesPerClip", profile.frames)
                .put("obstacles", profile.obstacleCount)
                .put("maxSpeed", profile.maxSpeed)
                .put("beforeMse", beforeMse)
                .put("afterMse", afterMse)
                .put("cumulativeHoldoutMse", cumulativeHoldoutMse)
                .put("gainPercent", gain)
                .put("trainingSteps", learner.trainingSteps - stepsAtStart)
                .put("holdoutPairs", heldOut.size)
                .put("changedParameters", delta.changedParameters)
                .put("modelHash", afterSnapshot.sha256)
                .put("status", if (delta.changedParameters > 0 && afterMse.isFinite()) "RECORDED" else "NO_PARAMETER_CHANGE"))
            stepsAtStart = learner.trainingSteps
            onProgress(experiment - FIRST_EXPERIMENT + 1, TOTAL_EXPERIMENTS, experiment)
        }

        val finalSnapshot = learner.captureSnapshot()
        val reloaded = StreamingTemporalLearner(directory).captureSnapshot()
        val aggregateInitial = learner.evaluate(initial, allValidation) ?: Double.NaN
        val aggregateFinal = learner.evaluate(finalSnapshot, allValidation) ?: Double.NaN
        val persistenceMse = persistenceBaseline(allValidation)
        val allStagesChanged = (0 until stages.length()).all {
            stages.optJSONObject(it)?.optInt("changedParameters", 0)?.let { count -> count > 0 } == true
        }
        val passed = stages.length() == TOTAL_EXPERIMENTS &&
            initial.sha256 != finalSnapshot.sha256 &&
            allStagesChanged &&
            finalSnapshot.sha256 == reloaded.sha256 &&
            aggregateFinal.isFinite() &&
            persistenceMse.isFinite() &&
            aggregateFinal < persistenceMse
        val report = JSONObject()
            .put("schema", 2)
            .put("completedExperiments", stages.length())
            .put("totalTrainingSteps", learner.trainingSteps)
            .put("initialMse", aggregateInitial)
            .put("finalMse", aggregateFinal)
            .put("persistenceBaselineMse", persistenceMse)
            .put("meanStageGainPercent", if (gainCount > 0) gainTotal / gainCount else 0.0)
            .put("initialHash", initial.sha256)
            .put("finalHash", finalSnapshot.sha256)
            .put("reloadHash", reloaded.sha256)
            .put("passed", passed)
            .put("stages", stages)
        File(directory, "continuous-learning-101-105-report.json").writeText(report.toString(2))
        return Result(
            stages.length(), learner.trainingSteps, aggregateInitial, aggregateFinal,
            if (gainCount > 0) gainTotal / gainCount else 0.0,
            initial.sha256, finalSnapshot.sha256, reloaded.sha256, passed, stages
        )
    }

    private fun profileFor(experiment: Int): Profile {
        // Every stage raises at least one measurable difficulty dimension.
        // The learner still predicts the next single frame from the previous frame.
        return when (experiment) {
            101 -> Profile(Family.MIXED_SCENES, 4, 3, 18, 6, true, true, true)
            102 -> Profile(Family.TRANSFER, 5, 3, 20, 7, true, true, true)
            103 -> Profile(Family.TRANSFER, 5, 4, 22, 8, true, true, true)
            104 -> Profile(Family.TRANSFER, 6, 4, 24, 10, true, true, true)
            105 -> Profile(Family.FINAL, 6, 4, 26, 12, true, true, true)
            else -> error("Unbekanntes Experiment: $experiment")
        }
    }

    private fun buildTrajectories(
        profile: Profile,
        experiment: Int,
        holdout: Boolean
    ): List<List<Bitmap>> {
        val trajectories = mutableListOf<List<Bitmap>>()
        val count = if (holdout) 4 else 8
        repeat(count) { sampleIndex ->
            val seed = 100_000 + experiment * 101 + sampleIndex * 37 + if (holdout) 50_021 else 0
            val obstacles = obstacleCells(profile.obstacleCount, seed)
            var objects = (0 until profile.objectCount).map { objectIndex ->
                val directions = listOf(
                    1 to 0, 0 to 1, -1 to 0, 0 to -1,
                    1 to 1, -1 to 1, -1 to -1, 1 to -1
                )
                val directionIndex = (seed + objectIndex * 3 + if (holdout) 5 else 0) % directions.size
                val direction = directions[directionIndex]
                val speed = 1 + ((seed / 3 + objectIndex + if (holdout) 1 else 0) % profile.maxSpeed)
                MovingObject(
                    x = (seed + objectIndex * 3 + 1) % SIDE,
                    y = (seed / 2 + objectIndex * 5 + 2) % SIDE,
                    dx = direction.first,
                    dy = direction.second,
                    speed = speed,
                    brightness = (220 - objectIndex * 38).coerceAtLeast(70)
                )
            }
            val frames = mutableListOf<Bitmap>()
            repeat(profile.frames) { frameIndex ->
                frames += renderFrame(objects, obstacles, profile, frameIndex)
                objects = advance(objects, obstacles, profile, frameIndex)
            }
            trajectories += frames
        }
        return trajectories
    }

    private fun advance(
        objects: List<MovingObject>,
        obstacles: Set<Int>,
        profile: Profile,
        frameIndex: Int
    ): List<MovingObject> {
        return objects.mapIndexed { index, current ->
            var dx = current.dx
            var dy = current.dy
            if (profile.turn && frameIndex == profile.frames / 2) {
                val oldDx = dx
                dx = -dy
                dy = oldDx
            }
            if (profile.interaction && objects.size > 1) {
                val nearest = objects.filterIndexed { otherIndex, _ -> otherIndex != index }
                    .minByOrNull { other -> abs(other.x - current.x) + abs(other.y - current.y) }
                if (nearest != null && abs(nearest.x - current.x) + abs(nearest.y - current.y) <= 2) {
                    val oldDx = dx
                    dx = -dy
                    dy = oldDx
                }
            }
            var nextX = (current.x + dx * current.speed).mod(SIDE)
            var nextY = (current.y + dy * current.speed).mod(SIDE)
            if (nextY * SIDE + nextX in obstacles) {
                dx = -dy
                dy = current.dx
                nextX = (current.x + dx * current.speed).mod(SIDE)
                nextY = (current.y + dy * current.speed).mod(SIDE)
                if (nextY * SIDE + nextX in obstacles) {
                    dx = -current.dx
                    dy = -current.dy
                    nextX = (current.x + dx * current.speed).mod(SIDE)
                    nextY = (current.y + dy * current.speed).mod(SIDE)
                }
            }
            current.copy(x = nextX, y = nextY, dx = dx, dy = dy)
        }
    }

    private fun renderFrame(
        objects: List<MovingObject>,
        obstacles: Set<Int>,
        profile: Profile,
        frameIndex: Int
    ): Bitmap = Bitmap.createBitmap(SIDE, SIDE, Bitmap.Config.ARGB_8888).apply {
        eraseColor(Color.BLACK)
        obstacles.forEach { cell ->
            setPixel(cell % SIDE, cell / SIDE, Color.rgb(48, 48, 48))
        }
        objects.forEachIndexed { index, moving ->
            val cell = moving.y * SIDE + moving.x
            if (cell !in obstacles) {
                val maskDimmed = profile.partialMask && ((moving.x + moving.y + frameIndex + index) % 4 == 0)
                val value = if (maskDimmed) moving.brightness / 2 else moving.brightness
                val old = getPixel(moving.x, moving.y)
                val oldValue = Color.red(old)
                val combined = (oldValue + value).coerceAtMost(255)
                setPixel(moving.x, moving.y, Color.rgb(combined, combined, combined))
            }
        }
    }

    private fun obstacleCells(count: Int, seed: Int): Set<Int> {
        if (count == 0) return emptySet()
        return (0 until count).map { index ->
            (seed * 11 + index * 13 + 7).mod(SIDE * SIDE)
        }.toSet()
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

    private fun persistenceBaseline(samples: List<TemporalValidationSample>): Double {
        if (samples.isEmpty()) return Double.NaN
        var total = 0.0
        samples.forEach { sample ->
            var loss = 0.0
            for (index in sample.input.indices) {
                val error = sample.input[index] - sample.target[index]
                loss += error.toDouble() * error.toDouble()
            }
            total += loss / sample.input.size
        }
        return total / samples.size
    }
}
