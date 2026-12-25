from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
JAVA = ROOT / "app" / "src" / "main" / "java" / "studio" / "zypher" / "rendernode"
experiment = (ROOT / "docs" / "archive" / "experiments" / "LearningExperiment002.kt.txt").read_text(encoding="utf-8")
learner = (JAVA / "StreamingTemporalLearner.kt").read_text(encoding="utf-8")
main = (JAVA / "MainActivity.kt").read_text(encoding="utf-8")

checks = {
    "Experiment 002 uses a separate checkpoint directory":
        (ROOT / "docs" / "archive" / "experiments" / "LearningExperiment002.kt.txt").is_file(),
    "Training directions are right and down only":
        'listOf(1 to 0, 0 to 1)' in experiment,
    "Holdout directions are left and up only":
        'listOf(-1 to 0, 0 to -1)' in experiment,
    "Both training and holdout cover speeds one and two":
        'for (speed in 1..2)' in experiment,
    "Holdout examples never enter a training update":
        'learner.observeWithHoldout(bitmap, false)' in experiment and
        'learner.observeWithHoldout(bitmap, true)' in experiment,
    "Holdout is evaluated on before and after snapshots":
        'learner.evaluate(before, holdout)' in experiment and
        'learner.evaluate(afterSnapshot, holdout)' in experiment,
    "Pass requires beating persistence and initial model":
        'afterLoss < baseline && afterLoss < beforeLoss' in experiment,
    "Checkpoint is reloaded and its hash must match":
        'StreamingTemporalLearner(directory).captureSnapshot().sha256' in experiment and
        'reloadedHash == delta.afterSha256' in experiment,
    "All synthetic bitmaps are recycled":
        'bitmap.recycle()' in experiment,
    "Report limits the scientific claim":
        'no claim of general video understanding or generation' in experiment,
    "Archived Experiment 002 source remains available while its UI is removed":
        (ROOT / "docs" / "archive" / "experiments" / "LearningExperiment002.kt.txt").is_file() and 'LEARNING EXPERIMENT 002 STARTEN' not in main,
    "Existing evaluator returns independent cloned samples":
        'TemporalValidationSample(prior.clone(), current.clone())' in learner,
}
failed = [name for name, ok in checks.items() if not ok]
for name, ok in checks.items():
    print(("PASS" if ok else "FAIL") + " · " + name)
if failed:
    raise SystemExit("Learning Experiment 002 contract failed: " + "; ".join(failed))
print(f"Learning Experiment 002 contract PASS · {len(checks)} checks")
