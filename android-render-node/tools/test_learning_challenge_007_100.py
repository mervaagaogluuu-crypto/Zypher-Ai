from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
JAVA = ROOT / "app" / "src" / "main" / "java" / "studio" / "zypher" / "rendernode"
challenge = (JAVA / "ContinuousLearningChallenge.kt").read_text(encoding="utf-8")
learner = (JAVA / "StreamingTemporalLearner.kt").read_text(encoding="utf-8")
main = (JAVA / "MainActivity.kt").read_text(encoding="utf-8")

checks = {
    "Challenge spans Experiments 007 through 100 inclusively":
        "const val FIRST_EXPERIMENT = 7" in challenge and
        "const val LAST_EXPERIMENT = 100" in challenge and
        "LAST_EXPERIMENT - FIRST_EXPERIMENT + 1" in challenge,
    "All stages run sequentially in one loop":
        "for (experiment in FIRST_EXPERIMENT..LAST_EXPERIMENT)" in challenge,
    "One shared on-device learner is reused across stages":
        "val learner = StreamingTemporalLearner(directory)" in challenge and
        "ContinuousLearningChallenge(" in main,
    "Every stage updates and saves the same model":
        "learner.observeWithHoldout(bitmap, true)" in challenge and
        "learner.save()" in challenge,
    "Independent holdout pairs are collected without training":
        "collectHoldout(learner, validationSamples)" in challenge and
        "observeWithHoldout(bitmap, false)" in challenge and
        "TemporalValidationSample" in learner,
    "Before and after evaluation reuse the same holdout":
        "learner.evaluate(stageBefore, heldOut)" in challenge and
        "learner.evaluate(afterSnapshot, heldOut)" in challenge,
    "Stage metrics and model hashes are recorded":
        '"experiment", experiment' in challenge and
        '"beforeMse", beforeMse' in challenge and
        '"afterMse", afterMse' in challenge and
        '"modelHash", afterSnapshot.sha256' in challenge,
    "Cumulative holdout is re-evaluated to expose forgetting":
        "allValidation.addAll(heldOut)" in challenge and
        '"cumulativeHoldoutMse", cumulativeHoldoutMse' in challenge,
    "Progress reports all completed stages":
        "onProgress(experiment - FIRST_EXPERIMENT + 1, TOTAL_EXPERIMENTS, experiment)" in challenge,
    "Checkpoint is reloaded and hash compared":
        "StreamingTemporalLearner(directory).captureSnapshot()" in challenge and
        "finalSnapshot.sha256 == reloaded.sha256" in challenge,
    "Full report is persisted locally":
        "continuous-learning-007-100-report.json" in challenge,
    "The public UI exposes the single combined challenge":
        "CONTINUOUS LEARNING CHALLENGE 007–100 STARTEN" in main,
    "Completed Experiments 004 and 005 are not exposed":
        "LEARNING EXPERIMENT 004 STARTEN" not in main and
        "LEARNING EXPERIMENT 005 STARTEN" not in main,
    "Scientific claims remain limited to synthetic motion":
        "no claim" not in challenge and
        "belegt weder allgemeines Denken" in challenge,
}
failed = [name for name, ok in checks.items() if not ok]
for name, ok in checks.items():
    print(("PASS" if ok else "FAIL") + " · " + name)
if failed:
    raise SystemExit("Continuous learning challenge contract failed: " + "; ".join(failed))
print(f"Continuous learning challenge contract PASS · {len(checks)} checks")
