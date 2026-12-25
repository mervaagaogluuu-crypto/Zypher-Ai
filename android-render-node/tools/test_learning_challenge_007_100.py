from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
JAVA = ROOT / "app" / "src" / "main" / "java" / "studio" / "zypher" / "rendernode"
ARCHIVE = ROOT / "docs" / "archive" / "experiments"
challenge = (ARCHIVE / "ContinuousLearningChallenge007100.kt.txt").read_text(encoding="utf-8")
learner = (JAVA / "StreamingTemporalLearner.kt").read_text(encoding="utf-8")
main = (JAVA / "MainActivity.kt").read_text(encoding="utf-8")

checks = {
    "Challenge spans Experiments 007 through 100 inclusively":
        "const val FIRST_EXPERIMENT = 7" in challenge and
        "const val LAST_EXPERIMENT = 100" in challenge and
        "LAST_EXPERIMENT - FIRST_EXPERIMENT + 1" in challenge,
    "All 94 stages run sequentially in one loop":
        "for (experiment in FIRST_EXPERIMENT..LAST_EXPERIMENT)" in challenge,
    "One shared on-device learner is reused across stages":
        "val learner = StreamingTemporalLearner(directory)" in challenge and
        "ContinuousLearningChallenge(" in challenge,
    "Each stage trains and saves the same model checkpoint":
        "learner.observeWithHoldout(bitmap, true)" in challenge and
        "learner.save()" in challenge,
    "Holdout pairs are collected without updating model weights":
        "collectHoldout(learner, validationSamples)" in challenge and
        "observeWithHoldout(bitmap, false)" in challenge and
        "TemporalValidationSample(prior.clone(), current.clone())" in learner,
    "Before and after evaluation reuse identical holdout samples":
        "learner.evaluate(stageBefore, heldOut)" in challenge and
        "learner.evaluate(afterSnapshot, heldOut)" in challenge,
    "Curriculum explicitly defines ten progressively harder families":
        all(name in challenge for name in (
            "BASIC", "TWO_OBJECTS", "THREE_OBJECTS", "TURNING", "OBSTACLES",
            "PARTIAL_MASKING", "INTERACTION", "MIXED_SCENES", "TRANSFER", "FINAL"
        )),
    "Object count and sequence length increase in later bands":
        "in 7..15 -> Profile(Family.BASIC, 1" in challenge and
        "in 16..25 -> Profile(Family.TWO_OBJECTS, 2" in challenge and
        "in 26..35 -> Profile(Family.THREE_OBJECTS, 3" in challenge and
        "else -> Profile(Family.FINAL, 4, 3, 16" in challenge,
    "Later stages introduce turns, obstacles, partial masking and interactions":
        "Family.TURNING, 3, 3, 10" in challenge and
        "Family.OBSTACLES, 3, 3, 10, 3" in challenge and
        "Family.PARTIAL_MASKING, 4, 3, 10, 4" in challenge and
        "Family.INTERACTION, 4, 3, 12, 4, true, true" in challenge,
    "Independent stage holdouts are accumulated to monitor forgetting":
        "allValidation.addAll(heldOut)" in challenge and
        '"cumulativeHoldoutMse", cumulativeHoldoutMse' in challenge and
        "MAX_CUMULATIVE_HOLDOUT = 384" in challenge and
        "representative = List(MAX_CUMULATIVE_HOLDOUT)" in challenge,
    "Persistence baseline is measured on the pooled holdout":
        "persistenceBaseline(allValidation)" in challenge and
        '"persistenceBaselineMse", persistenceMse' in challenge and
        "aggregateFinal < persistenceMse" in challenge,
    "Stage metrics include complexity, losses, parameter movement and hashes":
        '"family", profile.family.name' in challenge and
        '"objects", profile.objectCount' in challenge and
        '"framesPerClip", profile.frames' in challenge and
        '"beforeMse", beforeMse' in challenge and
        '"afterMse", afterMse' in challenge and
        '"changedParameters", delta.changedParameters' in challenge and
        '"modelHash", afterSnapshot.sha256' in challenge,
    "Checkpoint is reloaded and exact hash compared":
        "StreamingTemporalLearner(directory).captureSnapshot()" in challenge and
        "finalSnapshot.sha256 == reloaded.sha256" in challenge,
    "Full report is persisted locally":
        "continuous-learning-007-100-report.json" in challenge,
    "Progress reports completed stage count":
        "onProgress(experiment - FIRST_EXPERIMENT + 1, TOTAL_EXPERIMENTS, experiment)" in challenge,
    "Completed challenge and 101-105 runner UI/source are archived, reports remain visible":
        (ARCHIVE / "CompletedChallengeAndValidationUi.kt.txt").is_file() and
        (ARCHIVE / "LearningExperiments101To105.kt.txt").is_file() and
        (ARCHIVE / "LearningExperiments101To105Ui.kt.txt").is_file() and
        "CONTINUOUS LEARNING CHALLENGE 007–100 STARTEN" not in main and
        "EXPERIMENTE 101–105 STARTEN" not in main and
        "continuous-learning-101-105-report.json" in main,
    "Completed Experiments 004 and 005 are not exposed":
        "LEARNING EXPERIMENT 004 STARTEN" not in main and
        "LEARNING EXPERIMENT 005 STARTEN" not in main,
    "Scientific limits accurately state one-frame input and no temporal memory":
        "Das Modell sieht jeweils nur das vorherige Einzelbild." in challenge and
        "Mehrbildgedächtnis" in challenge and
        "allgemeines Denken" in challenge,
}
failed = [name for name, ok in checks.items() if not ok]
for name, ok in checks.items():
    print(("PASS" if ok else "FAIL") + " · " + name)
if failed:
    raise SystemExit("Continuous learning challenge contract failed: " + "; ".join(failed))
print(f"Continuous learning challenge contract PASS · {len(checks)} checks")
