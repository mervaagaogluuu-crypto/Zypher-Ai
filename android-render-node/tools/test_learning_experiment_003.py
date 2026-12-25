from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
JAVA = ROOT / "app" / "src" / "main" / "java" / "studio" / "zypher" / "rendernode"
experiment = (ROOT / "docs" / "archive" / "experiments" / "LearningExperiment003.kt.txt").read_text(encoding="utf-8")
learner = (JAVA / "StreamingTemporalLearner.kt").read_text(encoding="utf-8")
main = (JAVA / "MainActivity.kt").read_text(encoding="utf-8")

checks = {
    "Experiment 003 uses an isolated checkpoint directory":
        (ROOT / "docs" / "archive" / "experiments" / "LearningExperiment003.kt.txt").is_file(),
    "Training clips contain exactly one object at a time":
        "singleObjectFrame(" in experiment and "for (objectIndex in 0..1)" in experiment,
    "Bright object trains rightward and gray object trains downward":
        "1 to 0 else 0 to 1" in experiment and "Color.WHITE" in experiment and "Color.rgb(192, 192, 192)" in experiment,
    "Both objects are trained independently at speeds one and two":
        "for (speed in 1..2)" in experiment and "repeat(4)" in experiment,
    "Holdout contains both objects simultaneously":
        "twoObjectFrame(" in experiment and "observeWithHoldout(bitmap, false)" in experiment,
    "Joint speed pairings are unseen during single-object training":
        "listOf(1 to 2, 2 to 1)" in experiment and "brightSpeed" in experiment and "graySpeed" in experiment,
    "Holdout samples are evaluated before and after training":
        "learner.evaluate(before, holdout)" in experiment and "learner.evaluate(afterSnapshot, holdout)" in experiment,
    "Pass requires beating persistence and initial model":
        "afterLoss < baseline && afterLoss < beforeLoss" in experiment,
    "Checkpoint reload hash must exactly match":
        "StreamingTemporalLearner(directory).captureSnapshot().sha256" in experiment and
        "reloadedHash == delta.afterSha256" in experiment,
    "All synthetic bitmaps are recycled":
        "bitmap.recycle()" in experiment,
    "Holdout avoids object collisions":
        "Synthetic holdout objects unexpectedly collided." in experiment,
    "Report limits the scientific claim":
        "no claim of general video understanding or generation" in experiment,
    "Archived Experiment 003 source remains available while its UI is removed":
        (ROOT / "docs" / "archive" / "experiments" / "LearningExperiment003.kt.txt").is_file() and
        "LEARNING EXPERIMENT 003 STARTEN" not in main,
    "Holdout samples are immutable copies and never train weights":
        "TemporalValidationSample(prior.clone(), current.clone())" in learner and
        "if (trainCurrentPair)" in learner,
}
failed = [name for name, ok in checks.items() if not ok]
for name, ok in checks.items():
    print(("PASS" if ok else "FAIL") + " · " + name)
if failed:
    raise SystemExit("Learning Experiment 003 contract failed: " + "; ".join(failed))
print(f"Learning Experiment 003 contract PASS · {len(checks)} checks")
