from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
JAVA = ROOT / "app" / "src" / "main" / "java" / "studio" / "zypher" / "rendernode"
ARCHIVE = ROOT / "docs" / "archive" / "experiments"
SOURCE = (ARCHIVE / "LearningExperiments101To105.kt.txt").read_text(encoding="utf-8")
ARCHIVED_UI = (ARCHIVE / "LearningExperiments101To105Ui.kt.txt").read_text(encoding="utf-8")
MAIN = (JAVA / "MainActivity.kt").read_text(encoding="utf-8")
LEARNER = (JAVA / "StreamingTemporalLearner.kt").read_text(encoding="utf-8")
COORDINATOR = (JAVA / "UnifiedAutonomousTrainingCoordinator.kt").read_text(encoding="utf-8")
SERVICE = (JAVA / "OnDeviceVideoTrainingService.kt").read_text(encoding="utf-8")
MANIFEST = (ROOT / "app" / "src" / "main" / "AndroidManifest.xml").read_text(encoding="utf-8")

checks = {
    "Exactly Experiments 101 through 105 are included":
        "const val FIRST_EXPERIMENT = 101" in SOURCE and
        "const val LAST_EXPERIMENT = 105" in SOURCE and
        "LAST_EXPERIMENT - FIRST_EXPERIMENT + 1" in SOURCE,
    "All five experiments run sequentially":
        "for (experiment in FIRST_EXPERIMENT..LAST_EXPERIMENT)" in SOURCE,
    "The same learner instance and checkpoint are reused":
        "val learner = StreamingTemporalLearner(directory)" in SOURCE and
        "learner.save()" in SOURCE,
    "Missing 007-100 checkpoint aborts instead of silently starting from zero":
        'File(directory, "streaming-temporal-model-v001.bin")' in SOURCE and
        "existingCheckpoint.isFile" in SOURCE and
        "Es wird nicht mit einem neuen Modell begonnen." in SOURCE,
    "Experiment 101 starts from the final 007-100 checkpoint directory":
        'File(filesDir, "zypher-training/experiments/continuous-learning-007-100")' in ARCHIVED_UI,
    "Holdout samples are generated without training":
        "collectHoldout(learner, validationSamples)" in SOURCE and
        "observeWithHoldout(bitmap, false)" in SOURCE,
    "Training samples update the model":
        "observeWithHoldout(bitmap, true)" in SOURCE,
    "Five profiles increase objects, speed, duration and obstacles":
        "101 -> Profile(Family.MIXED_SCENES, 4, 3, 18, 6" in SOURCE and
        "102 -> Profile(Family.TRANSFER, 5, 3, 20, 7" in SOURCE and
        "103 -> Profile(Family.TRANSFER, 5, 4, 22, 8" in SOURCE and
        "104 -> Profile(Family.TRANSFER, 6, 4, 24, 10" in SOURCE and
        "105 -> Profile(Family.FINAL, 6, 4, 26, 12" in SOURCE,
    "Holdout seed namespace is independent of the earlier curriculum":
        "100_000 + experiment * 101 + sampleIndex * 37" in SOURCE and
        "50_021" in SOURCE,
    "Before and after losses use the same held-out pairs":
        "learner.evaluate(stageBefore, heldOut)" in SOURCE and
        "learner.evaluate(afterSnapshot, heldOut)" in SOURCE,
    "Cumulative holdout is retained to monitor forgetting":
        "allValidation.addAll(heldOut)" in SOURCE and
        "cumulativeHoldoutMse" in SOURCE and
        "MAX_CUMULATIVE_HOLDOUT = 384" in SOURCE,
    "Final result checks persistence baseline and checkpoint reload":
        "persistenceBaseline(allValidation)" in SOURCE and
        "aggregateFinal < persistenceMse" in SOURCE and
        "finalSnapshot.sha256 == reloaded.sha256" in SOURCE,
    "A full local report is persisted":
        "continuous-learning-101-105-report.json" in SOURCE,
    "Completed 101-105 runner and UI are preserved in the archive":
        (ARCHIVE / "LearningExperiments101To105.kt.txt").is_file() and
        (ARCHIVE / "LearningExperiments101To105Ui.kt.txt").is_file(),
    "Completed 101-105 runner is excluded from the public APK":
        not (JAVA / "LearningExperiments101To105.kt").exists() and
        "EXPERIMENTE 101–105 STARTEN" not in MAIN and
        "CONTINUOUS LEARNING CHALLENGE 007–100 STARTEN" not in MAIN and
        "UNABHÄNGIGE LERNVALIDIERUNG STARTEN" not in MAIN and
        "continuous-learning-101-105-report.json" in MAIN,
    "One-off streaming test UI is removed while the coordinator retains the registered video service":
        "STREAMING-LERNTEST STARTEN" not in MAIN and
        "OnDeviceVideoTrainingService.ACTION_START" in COORDINATOR and
        "class OnDeviceVideoTrainingService" in SERVICE and
        'android:name=".OnDeviceVideoTrainingService"' in MANIFEST,
    "Scientific limitations remain explicit":
        "Das Modell sieht jeweils nur das vorherige Einzelbild." in SOURCE and
        "Mehrbildgedächtnis" in SOURCE and
        "Videogenerierung" in SOURCE,
}
failed = [name for name, ok in checks.items() if not ok]
for name, ok in checks.items():
    print(("PASS" if ok else "FAIL") + " · " + name)
if failed:
    raise SystemExit("Experiments 101-105 contract failed: " + "; ".join(failed))
print(f"Experiments 101-105 contract PASS · {len(checks)} checks")
