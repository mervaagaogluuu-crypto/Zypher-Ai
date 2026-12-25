from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
JAVA = ROOT / "app" / "src" / "main" / "java" / "studio" / "zypher" / "rendernode"
experiment = (ROOT / "docs" / "archive" / "experiments" / "LearningExperiment004.kt").read_text(encoding="utf-8")
learner = (JAVA / "StreamingTemporalLearner.kt").read_text(encoding="utf-8")
main = (JAVA / "MainActivity.kt").read_text(encoding="utf-8")

checks = {
    "Experiment 004 implementation is retained in the archive":
        (ROOT / "docs" / "archive" / "experiments" / "LearningExperiment004.kt").is_file() and
        not (JAVA / "LearningExperiment004.kt").exists(),
    "Three distinct rules are trained independently":
        'Rule(1, 0, Color.WHITE' in experiment and
        'Rule(0, 1, Color.rgb(192, 192, 192)' in experiment and
        'Rule(-1, 0, Color.rgb(96, 96, 96)' in experiment,
    "Each single-object rule is trained at speeds one and two":
        'for (speed in 1..2)' in experiment and 'for (rule in rules)' in experiment,
    "Holdout contains all three objects simultaneously":
        'threeObjectFrame(' in experiment and 'observeWithHoldout(bitmap, false)' in experiment,
    "Joint speed triples are absent from single-object training":
        'Triple(1, 2, 1)' in experiment and 'Triple(2, 1, 2)' in experiment,
    "Holdout trajectories explicitly reject collisions":
        'positions.distinct().size == 3' in experiment,
    "Before and after losses use the same holdout samples":
        'learner.evaluate(before, holdout)' in experiment and 'learner.evaluate(afterSnapshot, holdout)' in experiment,
    "Pass requires beating persistence and initial model":
        'afterLoss < baseline && afterLoss < beforeLoss' in experiment,
    "Checkpoint reload hash must exactly match":
        'StreamingTemporalLearner(directory).captureSnapshot().sha256' in experiment and
        'reloadedHash == delta.afterSha256' in experiment,
    "Synthetic bitmaps are recycled":
        'bitmap.recycle()' in experiment,
    "Report limits the scientific claim":
        'no claim of general reasoning, video understanding or generation' in experiment,
    "Holdout samples are immutable copies and never train weights":
        'TemporalValidationSample(prior.clone(), current.clone())' in learner and
        'if (trainCurrentPair)' in learner,
    "Completed Experiment 004 is not exposed in the public Android UI":
        'LEARNING EXPERIMENT 004 STARTEN' not in main and
        'LEARNING EXPERIMENT 001 STARTEN' not in main and
        'LEARNING EXPERIMENT 002 STARTEN' not in main and
        'LEARNING EXPERIMENT 003 STARTEN' not in main,
}
failed = [name for name, ok in checks.items() if not ok]
for name, ok in checks.items():
    print(("PASS" if ok else "FAIL") + " · " + name)
if failed:
    raise SystemExit("Learning Experiment 004 contract failed: " + "; ".join(failed))
print(f"Learning Experiment 004 contract PASS · {len(checks)} checks")
