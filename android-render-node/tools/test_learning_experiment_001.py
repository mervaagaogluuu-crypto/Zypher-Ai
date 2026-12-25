from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
JAVA = ROOT / "app" / "src" / "main" / "java" / "studio" / "zypher" / "rendernode"
experiment = (ROOT / "docs" / "archive" / "experiments" / "LearningExperiment001.kt.txt").read_text(encoding="utf-8")
learner = (JAVA / "StreamingTemporalLearner.kt").read_text(encoding="utf-8")
main = (JAVA / "MainActivity.kt").read_text(encoding="utf-8")

checks = {
    "Experiment is isolated from autonomous video-training weights":
        'zypher-training/experiments/learning-experiment-001' in main,
    "Training data is restricted to rows 0 through 5":
        'for (row in 0..5)' in experiment,
    "Independent holdout uses unseen rows 6 and 7":
        'for (row in 6..7)' in experiment and 'observeWithHoldout(bitmap, false)' in experiment,
    "Holdout samples use the existing immutable-snapshot evaluator":
        'learner.evaluate(before, holdout)' in experiment and 'learner.evaluate(afterSnapshot, holdout)' in experiment,
    "Persistence baseline copies the previous frame":
        'sample.input[index].toDouble() - sample.target[index].toDouble()' in experiment,
    "Pass requires changed weights and lower loss than baseline and initial model":
        'delta.changedParameters > 0' in experiment and 'afterLoss < baseline && afterLoss < beforeLoss' in experiment,
    "Synthetic frames are recycled and not written as training files":
        'bitmap.recycle()' in experiment and 'FileOutputStream' not in experiment,
    "Archived experiment source remains available for reproducibility":
        (ROOT / "docs" / "archive" / "experiments" / "LearningExperiment001.kt.txt").is_file() and 'LEARNING EXPERIMENT 001 STARTEN' not in main and 'LearningExperiment001(' in main and
        'Zypher Learning Experiment 001' in main,
    "Experiment report explicitly limits its scientific claim":
        'no claim of general video understanding or generation' in experiment,
    "Existing holdout learner uses a cloned input/target pair":
        'TemporalValidationSample(prior.clone(), current.clone())' in learner,
}
failed = [name for name, ok in checks.items() if not ok]
for name, ok in checks.items():
    print(("PASS" if ok else "FAIL") + " · " + name)
if failed:
    raise SystemExit("Learning Experiment 001 contract failed: " + "; ".join(failed))
print(f"Learning Experiment 001 contract PASS · {len(checks)} checks")
